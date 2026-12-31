package com.alyssis.meshfiles.data.rust

import android.util.Log
import com.alyssis.meshfiles.BuildConfig
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HighlightRange
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchHitItem
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchRequest
import com.alyssis.meshfiles.data.contracts.SearchResultState
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.pairing.PairedNodeFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Call
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class MeshHttpClient {
    private data class CachedDirectory(val entries: List<FileItem>, val etag: String)

    private val directoryCache = object : LinkedHashMap<String, CachedDirectory>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedDirectory>?): Boolean =
            size > 48
    }

    class HttpStatusException(val code: Int, message: String) : IllegalStateException(message)

    val okHttp: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(25, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Archive compress/extract are synchronous endpoints that stay silent until done.
    private val archiveOkHttp: OkHttpClient = okHttp.newBuilder()
        .readTimeout(10, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    fun invalidateCache(nodeId: String) {
        synchronized(directoryCache) {
            directoryCache.keys.removeAll { it.startsWith("$nodeId:") }
        }
    }

    fun ping(baseUrl: String): Long? {
        val t0 = System.nanoTime()
        return runCatching {
            val req = Request.Builder().url("$baseUrl/ping").get().build()
            okHttp.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) (System.nanoTime() - t0) / 1_000_000L else null
            }
        }.getOrNull()
    }

    fun health(address: String, port: Int, token: String): Result<MeshNode> = runCatching {
        val baseUrl = MeshNode.baseUrlFor(address, port)
        val latency = ping(baseUrl)
        val req = Request.Builder()
            .url("$baseUrl/health")
            .header("X-MeshFiles-Token", token)
            .get()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (resp.code == 401) error("Unauthorized: check auth token")
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val o = JSONObject(resp.body?.string().orEmpty())
            val alias = o.optString("alias", address)
            MeshNode(
                id = PairedNodeFactory.nodeId(address, port),
                alias = alias,
                address = address,
                port = port,
                authToken = token,
                isLocal = false,
                isRooted = o.optBoolean("is_rooted", false),
                isOnline = true,
                latencyMs = latency?.toInt(),
                storageUsedBytes = o.optLong("storage_used_bytes", 0L),
                storageTotalBytes = o.optLong("storage_total_bytes", 0L),
                indexCount = o.optInt("index_count", 0),
            )
        }
    }

    fun list(node: MeshNode, path: String, includeHidden: Boolean): Result<List<FileItem>> = runCatching {
        val started = System.nanoTime()
        val cacheKey = "${node.id}:${node.address}:${node.port}:$path:$includeHidden"
        val cached = synchronized(directoryCache) { directoryCache[cacheKey] }
        val url = "${node.baseUrl}/list".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("path", path)
            ?.addQueryParameter("hidden", includeHidden.toString())
            ?.apply { cached?.etag?.let { addQueryParameter("etag", it) } }
            ?.build() ?: error("Invalid peer URL")
        val request = Request.Builder()
            .url(url)
            .header("X-MeshFiles-Token", node.authToken)
            .apply { cached?.etag?.let { header("If-None-Match", it) } }
            .get()
            .build()
        okHttp.newCall(request).execute().use { resp ->
            if (resp.code == 304) {
                if (BuildConfig.DEBUG) {
                    Log.d("MeshFilesBrowse", "remote list ${(System.nanoTime() - started) / 1_000_000} ms status=304 path=$path")
                }
                return@runCatching cached?.entries ?: error("Peer returned 304 without a cached folder")
            }
            if (resp.code == 401) error("Unauthorized token")
            if (!resp.isSuccessful) error("List failed (${resp.code})")
            val root = JSONObject(resp.body?.string().orEmpty())
            val arr = root.optJSONArray("entries") ?: JSONArray()
            val fresh = buildList {
                for (i in 0 until arr.length()) {
                    add(parseEntry(node, arr.getJSONObject(i)))
                }
            }
            val previousByKey = cached?.entries?.associateBy { it.key }.orEmpty()
            val stableEntries = fresh.map { item ->
                previousByKey[item.key]?.takeIf { it == item } ?: item
            }
            val snapshot = CachedDirectory(stableEntries, resp.header("ETag") ?: root.optString("etag"))
            synchronized(directoryCache) {
                if (snapshot.etag.isNotBlank()) directoryCache[cacheKey] = snapshot
            }
            if (BuildConfig.DEBUG) {
                Log.d("MeshFilesBrowse", "remote list ${(System.nanoTime() - started) / 1_000_000} ms status=updated path=$path")
            }
            stableEntries
        }
    }

    fun search(node: MeshNode, request: SearchRequest): SearchResultState {
        return runCatching {
            val mode = when (request.mode) {
                SearchMode.FUZZY -> "fuzzy"
                SearchMode.REGEX -> "regex"
                SearchMode.LITERAL -> "literal"
            }
            val scope = when (request.scope) {
                SearchScope.ALL -> "all"
                SearchScope.DEVICE -> "device"
                SearchScope.FOLDER -> "folder"
            }
            val typeParam = when (request.entryFilter) {
                SearchEntryFilter.ALL -> ""
                SearchEntryFilter.FOLDERS -> "folders"
                SearchEntryFilter.FILES -> "files"
                SearchEntryFilter.IMAGES -> "images"
                SearchEntryFilter.VIDEOS -> "videos"
                SearchEntryFilter.AUDIO -> "audio"
                SearchEntryFilter.DOCS -> "docs"
                SearchEntryFilter.CODE -> "code"
                SearchEntryFilter.ARCHIVES -> "archives"
                SearchEntryFilter.APKS -> "apks"
            }
            val modifiedPreset = when (request.modifiedFilter) {
                SearchModifiedFilter.LAST_24_HOURS -> "last_24_hours"
                SearchModifiedFilter.LAST_7_DAYS -> "last_7_days"
                SearchModifiedFilter.LAST_30_DAYS -> "last_30_days"
                else -> ""
            }
            val beforeMs = request.resolvedBeforeEpochMs()
            val afterMs = request.resolvedAfterEpochMs()
            val url = "${node.baseUrl}/search".toHttpUrlOrNull()?.newBuilder()
                ?.addQueryParameter("q", request.query)
                ?.addQueryParameter("mode", mode)
                ?.addQueryParameter("case", request.caseSensitive.toString())
                ?.addQueryParameter("scope", scope)
                ?.addQueryParameter("path", request.folderPrefix.orEmpty())
                ?.addQueryParameter("type", typeParam)
                ?.apply {
                    if (modifiedPreset.isNotEmpty()) addQueryParameter("modified", modifiedPreset)
                    if (beforeMs != null) addQueryParameter("before", beforeMs.toString())
                    if (afterMs != null) addQueryParameter("after", afterMs.toString())
                    if (request.extensions.isNotEmpty()) addQueryParameter("ext", request.extensions.joinToString(","))
                    if (request.maxDepth != null) addQueryParameter("max_depth", request.maxDepth.toString())
                    if (!request.sort.isNullOrBlank()) addQueryParameter("sort", request.sort)
                    if (request.excludeQuery.isNotBlank()) addQueryParameter("exclude", request.excludeQuery.trim())
                    if (request.excludeExtensions.isNotEmpty()) addQueryParameter("exclude_ext", request.excludeExtensions.joinToString(","))
                    if (request.excludeRules.isNotEmpty()) {
                        val rulesJson = JSONArray().apply {
                            request.excludeRules.forEach { r ->
                                put(JSONObject().put("text", r.text).put("mode", r.apiMode))
                            }
                        }.toString()
                        addQueryParameter("exclude_rules", rulesJson)
                    }
                    if (request.noExtension) addQueryParameter("no_ext", "true")
                    if (request.limit != 200) addQueryParameter("limit", request.limit.toString())
                }
                ?.addQueryParameter("hidden", request.includeHidden.toString())
                ?.build() ?: error("Invalid URL")
            val req = Request.Builder()
                .url(url)
                .header("X-MeshFiles-Token", node.authToken)
                .get()
                .build()
            okHttp.newCall(req).execute().use { resp ->
                if (resp.code == 400) {
                    val body = resp.body?.string().orEmpty()
                    val msg = runCatching { JSONObject(body).optString("error") }.getOrDefault("Invalid regex")
                    return SearchResultState(query = request.query, error = msg)
                }
                if (resp.code == 401) {
                    return SearchResultState(query = request.query, error = "Unauthorized on ${node.alias}")
                }
                if (!resp.isSuccessful) {
                    return SearchResultState(query = request.query, error = "Search error (${resp.code})")
                }
                val root = JSONObject(resp.body?.string().orEmpty())
                val arr = root.optJSONArray("hits") ?: JSONArray()
                val hits = buildList {
                    for (i in 0 until arr.length()) {
                        val h = arr.getJSONObject(i)
                        val entry = parseEntry(node, h.getJSONObject("entry"))
                        val spansArr = h.optJSONArray("highlight_spans") ?: JSONArray()
                        val spans = buildList {
                            for (j in 0 until spansArr.length()) {
                                val s = spansArr.getJSONObject(j)
                                add(HighlightRange(s.getInt("start"), s.getInt("end")))
                            }
                        }
                        add(SearchHitItem(entry, h.optInt("score", 0), spans))
                    }
                }
                SearchResultState(
                    query = request.query,
                    hits = hits,
                    totalMatches = root.optInt("total_matches", hits.size),
                    totalSizeBytes = root.optLong("total_size_bytes", hits.sumOf { it.item.sizeBytes }),
                    durationMs = root.optLong("duration_ms", 0L),
                )
            }
        }.getOrElse { err ->
            SearchResultState(query = request.query, error = err.message ?: "Peer unreachable")
        }
    }

    fun fetchBytes(node: MeshNode, path: String): Result<ByteArray> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder()
            .url("${node.baseUrl}/file?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .get()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Download failed (${resp.code})")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    /**
     * Streams a remote file directly to [destFile] via a sibling `.part` temp file
     * so large videos never load into memory and partial downloads are cleaned up.
     */
    /** Checks whether [path] exists on [node] using `GET /stat`. */
    fun exists(node: MeshNode, path: String): Result<Boolean> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder()
            .url("${node.baseUrl}/stat?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .get()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            when {
                resp.isSuccessful -> true
                resp.code == 404 -> false
                resp.code == 401 -> error("Unauthorized token")
                else -> error("Stat failed (${resp.code})")
            }
        }
    }

    /** Opens a raw streaming GET `/file` response (caller must close it). */
    fun openDownload(node: MeshNode, path: String, onCallCreated: ((Call) -> Unit)? = null): Response {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder()
            .url("${node.baseUrl}/file?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .get()
            .build()
        val call = okHttp.newCall(req)
        onCallCreated?.invoke(call)
        return call.execute()
    }

    fun downloadToFile(
        node: MeshNode,
        path: String,
        destFile: File,
        onProgress: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        onCallCreated: ((Call) -> Unit)? = null,
    ): Result<Long> = runCatching {
        val parent = destFile.parentFile ?: error("Destination has no parent directory")
        if (!parent.exists()) parent.mkdirs()
        val tmp = File(parent, "${destFile.name}.part")
        var copied = 0L
        try {
            openDownload(node, path, onCallCreated).use { resp ->
                if (!resp.isSuccessful) error("Download failed (${resp.code})")
                val body = resp.body ?: error("Empty download response")
                val total = body.contentLength()
                val buf = ByteArray(64 * 1024)
                body.byteStream().use { input ->
                    tmp.outputStream().buffered(64 * 1024).use { output ->
                        while (true) {
                            if (isCancelled()) error("Cancelled")
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            copied += n
                            onProgress?.invoke(copied, total)
                        }
                    }
                }
            }
            if (!tmp.renameTo(destFile)) {
                tmp.inputStream().use { input ->
                    destFile.outputStream().buffered(64 * 1024).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                tmp.delete()
            }
            copied
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /** Streams a local file to `PUT /upload?path=...` in 64 KiB chunks. */
    fun uploadFile(
        node: MeshNode,
        remotePath: String,
        localFile: File,
        onProgress: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        onCallCreated: ((Call) -> Unit)? = null,
    ): Result<Long> = uploadStream(
        node = node,
        remotePath = remotePath,
        contentLength = localFile.length(),
        openStream = { localFile.inputStream() },
        onProgress = onProgress,
        isCancelled = isCancelled,
        onCallCreated = onCallCreated,
    )

    /** Streams an arbitrary InputStream to `PUT /upload?path=...` in 64 KiB chunks. */
    fun uploadStream(
        node: MeshNode,
        remotePath: String,
        contentLength: Long,
        openStream: () -> java.io.InputStream,
        onProgress: ((Long, Long) -> Unit)? = null,
        isCancelled: () -> Boolean = { false },
        onCallCreated: ((Call) -> Unit)? = null,
    ): Result<Long> = runCatching {
        val encoded = URLEncoder.encode(remotePath, "UTF-8")
        var sent = 0L
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength(): Long = contentLength
            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(64 * 1024)
                openStream().use { input ->
                    while (true) {
                        if (isCancelled()) throw java.io.IOException("Cancelled")
                        val n = input.read(buf)
                        if (n <= 0) break
                        sink.write(buf, 0, n)
                        sent += n
                        onProgress?.invoke(sent, contentLength)
                    }
                }
            }
        }
        val req = Request.Builder()
            .url("${node.baseUrl}/upload?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .put(body)
            .build()
        val call = okHttp.newCall(req)
        onCallCreated?.invoke(call)
        call.execute().use { resp ->
            when {
                resp.isSuccessful -> sent
                resp.code == 403 -> error("Destination folder is read-only (403)")
                resp.code == 401 -> error("Unauthorized token")
                else -> error("Upload failed (${resp.code})")
            }
        }
    }

    fun rebuildIndex(node: MeshNode): Result<Unit> = runCatching {
        val req = Request.Builder()
            .url("${node.baseUrl}/index/rebuild")
            .header("X-MeshFiles-Token", node.authToken)
            .post("".toRequestBody(null))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 202) error("Index rebuild failed (${resp.code})")
        }
    }

    fun mkdir(node: MeshNode, path: String): Result<Unit> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder()
            .url("${node.baseUrl}/mkdir?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .post("".toRequestBody(null))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Create folder failed (${resp.code})")
        }
    }

    fun rename(node: MeshNode, fromPath: String, toPath: String): Result<Unit> = runCatching {
        val payload = JSONObject().put("from", fromPath).put("to", toPath).toString()
        val req = Request.Builder()
            .url("${node.baseUrl}/rename")
            .header("X-MeshFiles-Token", node.authToken)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Rename failed (${resp.code})")
        }
    }

    fun copy(node: MeshNode, sourcePath: String, destinationPath: String): Result<Unit> = runCatching {
        val payload = JSONObject().put("from", sourcePath).put("to", destinationPath).toString()
        val req = Request.Builder()
            .url("${node.baseUrl}/copy")
            .header("X-MeshFiles-Token", node.authToken)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Copy failed (${resp.code})")
        }
    }

    fun move(node: MeshNode, sourcePath: String, destinationPath: String): Result<Unit> = runCatching {
        val payload = JSONObject().put("from", sourcePath).put("to", destinationPath).toString()
        val req = Request.Builder()
            .url("${node.baseUrl}/move")
            .header("X-MeshFiles-Token", node.authToken)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Move failed (${resp.code})")
        }
    }

    fun delete(node: MeshNode, path: String): Result<Unit> = runCatching {
        val encoded = URLEncoder.encode(path, "UTF-8")
        val req = Request.Builder()
            .url("${node.baseUrl}/delete?path=$encoded")
            .header("X-MeshFiles-Token", node.authToken)
            .delete()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Delete failed (${resp.code})")
        }
    }

    fun mediaUrl(node: MeshNode, path: String): String {
        val encoded = URLEncoder.encode(path, "UTF-8")
        return "${node.baseUrl}/file?path=$encoded"
    }

    fun thumbnailUrl(node: MeshNode, path: String): String {
        val encoded = URLEncoder.encode(path, "UTF-8")
        return "${node.baseUrl}/thumb?path=$encoded"
    }

    fun archiveOp(node: MeshNode, requestJson: String): Result<String> = runCatching {
        val req = Request.Builder()
            .url("${node.baseUrl}/archive")
            .header("X-MeshFiles-Token", node.authToken)
            .post(requestJson.toRequestBody("application/json".toMediaType()))
            .build()
        archiveOkHttp.newCall(req).execute().use { resp ->
            val bodyStr = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val serverMsg = runCatching { JSONObject(bodyStr).optString("error") }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                throw HttpStatusException(
                    resp.code,
                    serverMsg ?: "Archive operation failed (${resp.code})",
                )
            }
            bodyStr
        }
    }

    fun archiveEntryUrl(node: MeshNode, archivePath: String, innerPath: String): String {
        val a = URLEncoder.encode(archivePath, "UTF-8")
        val i = URLEncoder.encode(innerPath, "UTF-8")
        return "${node.baseUrl}/archive/entry?archive=$a&inner=$i"
    }

    fun fetchArchiveEntryBytes(node: MeshNode, archivePath: String, innerPath: String): Result<ByteArray> = runCatching {
        val req = Request.Builder()
            .url(archiveEntryUrl(node, archivePath, innerPath))
            .header("X-MeshFiles-Token", node.authToken)
            .get()
            .build()
        okHttp.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Archive entry download failed (${resp.code})")
            resp.body?.bytes() ?: ByteArray(0)
        }
    }

    /** Parses one serialized Rust `FileEntry`; shared by remote HTTP and local Rust search. */
    internal fun parseEntry(node: MeshNode, o: JSONObject): FileItem {
        val name = o.getString("name")
        val mime = o.optString("mime_type", "application/octet-stream")
        val kind = o.optString("kind", "file")
        val catStr = o.optString("category", "")
        val category = when (catStr) {
            "images" -> MediaCategory.Images
            "videos" -> MediaCategory.Videos
            "audio" -> MediaCategory.Audio
            "docs" -> MediaCategory.Docs
            "code" -> MediaCategory.Code
            "archives" -> MediaCategory.Archives
            "apks" -> MediaCategory.Apks
            "other" -> MediaCategory.Other
            else -> MediaCategory.fromName(name, mime)
        }
        return FileItem(
            nodeId = node.id,
            nodeAlias = node.alias,
            name = name,
            path = o.getString("path"),
            isDirectory = kind == "directory",
            sizeBytes = o.optLong("size_bytes", 0L),
            sizeKnown = if (o.isNull("size_known")) true else o.optBoolean("size_known", true),
            modifiedEpochMs = o.optLong("modified_epoch_ms", 0L),
            mimeType = mime,
            category = category,
            isHidden = o.optBoolean("hidden", name.startsWith('.')),
            isLocal = false,
            childCount = if (o.isNull("child_count")) null else o.optInt("child_count"),
            cacheTier = CacheTier.NONE,
        )
    }
}
