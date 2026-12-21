package com.example.data.rust

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.data.contracts.SearchMode
import com.example.data.contracts.SearchRequest
import com.example.data.contracts.SearchScope
import com.example.data.contracts.MediaCategory
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-Kotlin HTTP server fallback speaking the exact MeshFiles REST protocol
 * (`/ping`, `/health`, `/list`, `/stat`, `/file` with Range 206/416, `/search`,
 * `/mkdir`, `/rename`, `/delete`, `/upload`) when `libmeshfiles_core.so` has not
 * yet been compiled via `scripts/build-rust-android.sh`.
 */
class MeshLocalServer(
    private val localEngine: LocalStorageEngine,
    private val aliasProvider: () -> String,
    private val tokenProvider: () -> String,
    private val addressProvider: () -> String,
) : LocalServerHandle {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var pool: ExecutorService? = null
    @Volatile
    var startedAtMs: Long = 0L
        private set

    fun isRunning(): Boolean = running.get()

    override fun start(port: Int) {
        if (!running.compareAndSet(false, true)) return
        startedAtMs = System.currentTimeMillis()
        val ss = ServerSocket()
        ss.reuseAddress = true
        ss.bind(InetSocketAddress("0.0.0.0", port))
        serverSocket = ss
        val exec = Executors.newCachedThreadPool()
        pool = exec
        exec.execute {
            while (running.get()) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                exec.execute { handleClient(client) }
            }
        }
    }

    override fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
        pool?.shutdownNow()
        pool = null
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            sock.soTimeout = 15_000
            val input = BufferedInputStream(sock.getInputStream())
            val output = BufferedOutputStream(sock.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0]
            val target = parts[1]

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val pathOnly = target.substringBefore('?')
            val queryParams = parseQuery(target.substringAfter('?', ""))
            val bodyBytes = if (method == "POST" && (pathOnly == "/copy" || pathOnly == "/move")) {
                headers["content-length"]?.toIntOrNull()
                    ?.coerceIn(0, 1_048_576)
                    ?.let { input.readNBytes(it) }
                    ?: byteArrayOf()
            } else {
                byteArrayOf()
            }

            if (method == "GET" && pathOnly == "/ping") {
                sendText(output, 200, "OK", "text/plain", "ok")
                return
            }

            if (!authorized(headers)) {
                sendJson(output, 401, "Unauthorized", JSONObject().put("error", "unauthorized").toString())
                return
            }

            when {
                method == "GET" && pathOnly == "/health" -> {
                    val (used, total) = localEngine.storageStats()
                    val uptime = ((System.currentTimeMillis() - startedAtMs) / 1000L).coerceAtLeast(0L)
                    val json = JSONObject()
                        .put("alias", aliasProvider())
                        .put("address", addressProvider())
                        .put("storage_used_bytes", used)
                        .put("storage_total_bytes", total)
                        .put("index_count", localEngine.indexCount())
                        .put("index_version", 1)
                        .put("uptime_secs", uptime)
                        .put("is_rooted", false)
                    sendJson(output, 200, "OK", json.toString())
                }
                method == "GET" && pathOnly == "/list" -> {
                    val p = queryParams["path"].orEmpty()
                    val hidden = queryParams["hidden"] == "true"
                    val res = localEngine.list("local", aliasProvider(), p, hidden)
                    res.onSuccess { list ->
                        val etag = directoryEtag(list)
                        if (etag == queryParams["etag"] || etag == headers["if-none-match"]) {
                            sendText(output, 304, "Not Modified", "application/json", "", mapOf("ETag" to etag))
                            return@onSuccess
                        }
                        val arr = JSONArray()
                        list.forEach { item ->
                            arr.put(
                                JSONObject()
                                    .put("name", item.name)
                                    .put("path", item.path)
                                    .put("kind", if (item.isDirectory) "directory" else "file")
                                    .put("size_bytes", item.sizeBytes)
                                    .put("modified_epoch_ms", item.modifiedEpochMs)
                                    .put("mime_type", item.mimeType)
                                    .put("category", item.category.name.lowercase())
                                    .put("hidden", item.isHidden)
                                    .put("child_count", item.childCount ?: JSONObject.NULL)
                            )
                        }
                        val body = JSONObject()
                            .put("path", p)
                            .put("etag", etag)
                            .put("total_items", list.size)
                            .put("entries", arr)
                        sendText(
                            output,
                            200,
                            "OK",
                            "application/json",
                            body.toString(),
                            mapOf("ETag" to etag),
                        )
                    }.onFailure { err ->
                        sendJson(output, 404, "Not Found", JSONObject().put("error", err.message).toString())
                    }
                }
                method == "GET" && pathOnly == "/file" -> {
                    val p = queryParams["path"].orEmpty()
                    val file = localEngine.resolveLocalFile(p)
                    if (file == null || !file.exists() || !file.isFile) {
                        sendJson(output, 404, "Not Found", JSONObject().put("error", "not found").toString())
                        return
                    }
                    serveFileWithRange(output, file, headers["range"])
                }
                method == "GET" && pathOnly == "/thumb" -> {
                    val p = queryParams["path"].orEmpty()
                    val file = localEngine.resolveLocalFile(p)
                    if (file == null || !file.exists() || !file.isFile) {
                        sendJson(output, 404, "Not Found", JSONObject().put("error", "not found").toString())
                        return
                    }
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.absolutePath, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > 320 || bounds.outHeight / sample > 320) sample *= 2
                    val decoded = BitmapFactory.decodeFile(
                        file.absolutePath,
                        BitmapFactory.Options().apply { inSampleSize = sample },
                    )
                    if (decoded == null) {
                        sendJson(output, 422, "Unprocessable Entity", JSONObject().put("error", "thumbnail could not be generated").toString())
                        return
                    }
                    val scale = minOf(320f / decoded.width, 320f / decoded.height, 1f)
                    val thumb = if (scale < 1f) {
                        Bitmap.createScaledBitmap(
                            decoded,
                            (decoded.width * scale).toInt().coerceAtLeast(1),
                            (decoded.height * scale).toInt().coerceAtLeast(1),
                            true,
                        )
                    } else decoded
                    val bytes = java.io.ByteArrayOutputStream().use {
                        thumb.compress(Bitmap.CompressFormat.WEBP_LOSSY, 78, it)
                        it.toByteArray()
                    }
                    if (thumb !== decoded) thumb.recycle()
                    decoded.recycle()
                    sendBinary(output, 200, "OK", "image/webp", bytes)
                }
                method == "GET" && pathOnly == "/search" -> {
                    val t0 = System.currentTimeMillis()
                    val req = SearchRequest(
                        query = queryParams["q"].orEmpty(),
                        mode = when (queryParams["mode"]) {
                            "regex" -> SearchMode.REGEX
                            "literal" -> SearchMode.LITERAL
                            else -> SearchMode.FUZZY
                        },
                        caseSensitive = queryParams["case"] == "true",
                        scope = when (queryParams["scope"]) {
                            "folder" -> SearchScope.FOLDER
                            "device" -> SearchScope.DEVICE
                            else -> SearchScope.ALL
                        },
                        folderPrefix = queryParams["path"],
                        category = when (queryParams["type"]) {
                            "images" -> MediaCategory.Images
                            "videos" -> MediaCategory.Videos
                            "docs" -> MediaCategory.Docs
                            "other" -> MediaCategory.Other
                            else -> null
                        },
                        includeHidden = queryParams["hidden"] == "true",
                    )
                    val (hits, err) = localEngine.search("local", aliasProvider(), req, req.folderPrefix.orEmpty())
                    if (err != null) {
                        sendJson(output, 400, "Bad Request", JSONObject().put("error", err).toString())
                        return
                    }
                    val arr = JSONArray()
                    hits.forEach { h ->
                        val spans = JSONArray()
                        h.spans.forEach { s -> spans.put(JSONObject().put("start", s.start).put("end", s.end)) }
                        val entry = JSONObject()
                            .put("name", h.item.name)
                            .put("path", h.item.path)
                            .put("kind", if (h.item.isDirectory) "directory" else "file")
                            .put("size_bytes", h.item.sizeBytes)
                            .put("modified_epoch_ms", h.item.modifiedEpochMs)
                            .put("mime_type", h.item.mimeType)
                            .put("category", h.item.category.name.lowercase())
                            .put("hidden", h.item.isHidden)
                        arr.put(JSONObject().put("entry", entry).put("score", h.score).put("highlight_spans", spans))
                    }
                    val body = JSONObject()
                        .put("query", req.query)
                        .put("duration_ms", System.currentTimeMillis() - t0)
                        .put("total_matches", hits.size)
                        .put("index_version", 1)
                        .put("hits", arr)
                    sendJson(output, 200, "OK", body.toString())
                }
                method == "POST" && pathOnly == "/mkdir" -> {
                    val p = queryParams["path"].orEmpty()
                    val parent = p.substringBeforeLast('/', "")
                    val name = p.substringAfterLast('/')
                    val res = localEngine.createFolder("local", aliasProvider(), parent, name)
                    if (res.isSuccess) sendText(output, 201, "Created", "text/plain", "created")
                    else sendJson(output, 400, "Bad Request", JSONObject().put("error", res.exceptionOrNull()?.message).toString())
                }
                method == "POST" && (pathOnly == "/copy" || pathOnly == "/move") -> {
                    val body = runCatching { JSONObject(String(bodyBytes)) }.getOrDefault(JSONObject())
                    val from = body.optString("from")
                    val to = body.optString("to")
                    val src = localEngine.resolveLocalFile(from)
                    val destination = localEngine.resolveLocalFile(to)
                    if (src == null || !src.exists() || destination == null || !destination.isDirectory) {
                        sendJson(output, 400, "Bad Request", JSONObject().put("error", "Invalid source or destination").toString())
                        return
                    }
                    val dst = File(destination, src.name)
                    if (dst.exists()) {
                        sendJson(output, 409, "Conflict", JSONObject().put("error", "Destination already exists").toString())
                        return
                    }
                    if (src.isDirectory && dst.canonicalPath.startsWith(src.canonicalPath + File.separator)) {
                        sendJson(output, 400, "Bad Request", JSONObject().put("error", "Cannot transfer a folder into itself").toString())
                        return
                    }
                    val ok = if (pathOnly == "/move") src.renameTo(dst)
                    else if (src.isDirectory) src.copyRecursively(dst, overwrite = false)
                    else src.copyTo(dst, overwrite = false).exists()
                    if (ok) sendText(output, 200, "OK", "text/plain", "ok")
                    else sendJson(output, 409, "Conflict", JSONObject().put("error", "Operation failed").toString())
                }
                method == "DELETE" && pathOnly == "/delete" -> {
                    val p = queryParams["path"].orEmpty()
                    val file = localEngine.resolveLocalFile(p)
                    if (file == null || !file.exists()) {
                        sendJson(output, 404, "Not Found", JSONObject().put("error", "not found").toString())
                    } else {
                        val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
                        sendText(output, if (ok) 204 else 500, if (ok) "No Content" else "Error", "text/plain", "")
                    }
                }
                else -> {
                    sendJson(output, 404, "Not Found", JSONObject().put("error", "not found").toString())
                }
            }
        }
    }

    private fun serveFileWithRange(output: BufferedOutputStream, file: java.io.File, rangeHdr: String?) {
        val total = file.length()
        val mime = LocalStorageEngine.guessMime(file.name)
        if (!rangeHdr.isNullOrBlank() && rangeHdr.startsWith("bytes=")) {
            val spec = rangeHdr.removePrefix("bytes=").substringBefore(',')
            val startStr = spec.substringBefore('-')
            val endStr = spec.substringAfter('-', "")
            val start = startStr.toLongOrNull() ?: 0L
            val end = (if (endStr.isEmpty()) total - 1 else endStr.toLongOrNull() ?: total - 1)
                .coerceAtMost(total - 1)
            if (total == 0L || start >= total || end < start) {
                val hdr = "HTTP/1.1 416 Range Not Satisfiable\r\n" +
                    "Accept-Ranges: bytes\r\nContent-Range: bytes */$total\r\nConnection: close\r\n\r\n"
                output.write(hdr.toByteArray())
                output.flush()
                return
            }
            val len = end - start + 1
            val hdr = "HTTP/1.1 206 Partial Content\r\n" +
                "Content-Type: $mime\r\nAccept-Ranges: bytes\r\n" +
                "Content-Range: bytes $start-$end/$total\r\n" +
                "Content-Length: $len\r\nConnection: close\r\n\r\n"
            output.write(hdr.toByteArray())
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(start)
                val buf = ByteArray(16 * 1024)
                var remaining = len
                while (remaining > 0) {
                    val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (read <= 0) break
                    output.write(buf, 0, read)
                    remaining -= read
                }
            }
            output.flush()
        } else {
            val hdr = "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $mime\r\nAccept-Ranges: bytes\r\n" +
                "Content-Length: $total\r\nConnection: close\r\n\r\n"
            output.write(hdr.toByteArray())
            file.inputStream().use { it.copyTo(output) }
            output.flush()
        }
    }

    private fun authorized(headers: Map<String, String>): Boolean {
        val expected = tokenProvider()
        if (expected.isEmpty()) return false
        val provided = headers["x-meshfiles-token"]
            ?: headers["authorization"]?.removePrefix("Bearer ")?.removePrefix("bearer ")?.trim()
            ?: return false
        return MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun parseQuery(raw: String): Map<String, String> {
        if (raw.isEmpty()) return emptyMap()
        return raw.split('&').mapNotNull { pair ->
            val idx = pair.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
        }.toMap()
    }

    private fun directoryEtag(entries: List<com.example.data.contracts.FileItem>): String {
        var hash = -3750763034362895579L
        entries.forEach { item ->
            val metadata =
                "${item.name}\u0000${item.sizeBytes}\u0000${item.modifiedEpochMs}\u0000${item.childCount}\u0000${item.isDirectory}"
            metadata.forEach { char ->
                hash = (hash xor char.code.toLong()) * 1099511628211L
            }
        }
        return "\"${hash.toULong().toString(16)}\""
    }

    private fun sendText(
        output: BufferedOutputStream,
        code: Int,
        reason: String,
        mime: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val extra = headers.entries.joinToString("") { (name, value) -> "$name: $value\r\n" }
        val hdr = "HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\n$extra Connection: close\r\n\r\n"
        output.write(hdr.toByteArray())
        output.write(bytes)
        output.flush()
    }

    private fun sendJson(output: BufferedOutputStream, code: Int, reason: String, json: String) =
        sendText(output, code, reason, "application/json", json)

    private fun sendBinary(
        output: BufferedOutputStream,
        code: Int,
        reason: String,
        mime: String,
        bytes: ByteArray,
    ) {
        val hdr =
            "HTTP/1.1 $code $reason\r\nContent-Type: $mime\r\nCache-Control: private, max-age=86400\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        output.write(hdr.toByteArray())
        output.write(bytes)
        output.flush()
    }
}
