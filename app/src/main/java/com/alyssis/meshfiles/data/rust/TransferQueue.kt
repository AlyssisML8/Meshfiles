package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import com.alyssis.meshfiles.data.contracts.ConflictPolicy
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.TransferConflict
import com.alyssis.meshfiles.data.contracts.TransferKind
import com.alyssis.meshfiles.data.contracts.TransferProgress
import com.alyssis.meshfiles.data.contracts.TransferSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Call
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/**
 * Single sequential transfer queue backing:
 *  - Streaming downloads to Downloads (including whole folders)
 *  - Streaming uploads ("Send to device" & Android share-sheet URIs)
 *  - Device-to-device copy (including whole folders; direct HTTP->HTTP stream when both are remote)
 * Supports live byte/item progress, immediate cancellation, and interactive conflict prompts.
 */
class TransferQueue(
    private val context: Context,
    private val httpClient: MeshHttpClient,
    private val rustLocalServer: RustLocalServer,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeJob: Job? = null
    private val activeCall = AtomicReference<Call?>(null)
    private var conflictDeferred: CompletableDeferred<Pair<ConflictPolicy, Boolean>>? = null

    private val _progress = MutableStateFlow<TransferProgress?>(null)
    val progress: StateFlow<TransferProgress?> = _progress.asStateFlow()

    private val _conflict = MutableStateFlow<TransferConflict?>(null)
    val conflict: StateFlow<TransferConflict?> = _conflict.asStateFlow()

    fun cancel() {
        conflictDeferred?.cancel()
        conflictDeferred = null
        _conflict.value = null
        activeCall.getAndSet(null)?.cancel()
        activeJob?.cancel()
        activeJob = null
        _progress.update { it?.copy(active = false, cancelled = true) }
    }

    fun resolveConflict(policy: ConflictPolicy, applyToAll: Boolean) {
        val d = conflictDeferred ?: return
        conflictDeferred = null
        _conflict.value = null
        d.complete(policy to applyToAll)
    }

    fun dismissProgress() {
        if (_progress.value?.active != true) {
            _progress.value = null
        }
    }

    fun <T> runBatchOperation(
        kind: TransferKind,
        title: String,
        items: List<T>,
        labelOf: (T) -> String,
        sizeOf: (T) -> Long,
        work: suspend (T) -> Unit,
        onFinished: (TransferSummary) -> Unit = {},
    ) {
        val bytesTotal = items.sumOf { sizeOf(it).coerceAtLeast(0L) }
        val trackBytes = bytesTotal > 0L && items.all { sizeOf(it) > 0L }
        startTask(kind, title) {
            var succeeded = 0
            var failed = 0
            var firstErr: String? = null
            var bytesDone = 0L
            updateCounts(items.size, if (trackBytes) bytesTotal else 0L)
            for (item in items) {
                if (!coroutineContext.isActive) break
                val label = labelOf(item)
                emitBytes(label, bytesDone)
                runCatching {
                    work(item)
                    if (trackBytes) bytesDone += sizeOf(item).coerceAtLeast(0L)
                    succeeded++
                }.onFailure { err ->
                    if (err is CancellationException || !coroutineContext.isActive) throw CancellationException()
                    failed++
                    if (firstErr == null) firstErr = err.message ?: "Operation failed"
                }
                val processed = succeeded + failed
                _progress.update {
                    it?.copy(
                        currentItem = label,
                        itemsDone = processed,
                        succeeded = succeeded,
                        skipped = 0,
                        failed = failed,
                        bytesDone = bytesDone,
                    )
                }
            }
            val summary = TransferSummary(
                succeeded = succeeded,
                skipped = 0,
                failed = failed,
                cancelled = !coroutineContext.isActive,
                firstError = firstErr,
            )
            onFinished(summary)
            summary
        }
    }

    fun runSingleOperation(
        kind: TransferKind,
        title: String,
        detail: String,
        work: suspend () -> Int,
        onFinished: (TransferSummary) -> Unit = {},
    ) {
        startTask(kind, title) {
            updateCounts(0, 0L)
            emitItem(detail, 0, 0, 0, 0L)
            val summary = try {
                val count = work()
                TransferSummary(succeeded = count, skipped = 0, failed = 0, cancelled = false)
            } catch (_: CancellationException) {
                TransferSummary(succeeded = 0, skipped = 0, failed = 0, cancelled = true)
            } catch (t: Throwable) {
                TransferSummary(
                    succeeded = 0,
                    skipped = 0,
                    failed = 1,
                    cancelled = false,
                    firstError = t.message ?: "Operation failed",
                )
            }
            onFinished(summary)
            summary
        }
    }

    fun downloadToDownloads(
        srcNode: MeshNode,
        items: List<FileItem>,
        includeHidden: Boolean = false,
        onFinished: (TransferSummary) -> Unit = {},
    ) {
        val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!dlDir.exists()) dlDir.mkdirs()
        startTask(TransferKind.DOWNLOAD, "Saving to Downloads") { batchPolicy ->
            val jobCtx = coroutineContext
            val tasks = expandRemoteItems(srcNode, items, includeHidden)
            var done = 0
            var skipped = 0
            var failed = 0
            var firstErr: String? = null
            var bytesDone = 0L
            val bytesTotal = tasks.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            updateCounts(tasks.size, bytesTotal)

            for (task in tasks) {
                if (!coroutineContext.isActive) break
                val destDir = if (task.relativeDir.isEmpty()) dlDir else File(dlDir, task.relativeDir)
                if (!destDir.exists()) destDir.mkdirs()
                val rawDest = File(destDir, task.name)
                val finalDest = if (rawDest.exists()) {
                    when (batchPolicy.resolve(task.name, "Downloads", tasks.size > 1)) {
                        ConflictPolicy.SKIP -> {
                            skipped++; done++
                            emitItem(task.name, done, skipped, failed, bytesDone)
                            continue
                        }
                        ConflictPolicy.KEEP_BOTH -> uniqueLocalFile(destDir, task.name)
                        ConflictPolicy.REPLACE, ConflictPolicy.ASK -> rawDest
                    }
                } else rawDest

                runCatching {
                    val base = bytesDone
                    httpClient.downloadToFile(
                        node = srcNode,
                        path = task.remotePath,
                        destFile = finalDest,
                        onProgress = { written, _ ->
                            emitBytes(task.name, base + written)
                        },
                        isCancelled = { !jobCtx.isActive },
                        onCallCreated = { activeCall.set(it) },
                    ).getOrThrow()
                    bytesDone += task.sizeBytes.coerceAtLeast(0L)
                    done++
                }.onFailure { err ->
                    if (err is CancellationException || !coroutineContext.isActive) throw CancellationException()
                    failed++
                    if (firstErr == null) firstErr = err.message ?: "Download failed"
                }
                activeCall.set(null)
                emitItem(task.name, done, skipped, failed, bytesDone)
            }
            val summary = TransferSummary(
                succeeded = (done - skipped).coerceAtLeast(0),
                skipped = skipped,
                failed = failed,
                cancelled = !coroutineContext.isActive,
                firstError = firstErr,
            )
            onFinished(summary)
            summary
        }
    }

    fun uploadContentUris(
        destNode: MeshNode,
        destFolder: String,
        uris: List<Uri>,
        onFinished: (TransferSummary) -> Unit = {},
    ) {
        startTask(TransferKind.UPLOAD, "Sending to ${destNode.alias}") { batchPolicy ->
            val jobCtx = coroutineContext
            val cleanDest = destFolder.trim('/')
            var done = 0
            var skipped = 0
            var failed = 0
            var firstErr: String? = null
            var bytesDone = 0L
            val metaList = uris.map { queryUriMeta(it) }
            val bytesTotal = metaList.sumOf { it.second.coerceAtLeast(0L) }
            updateCounts(uris.size, bytesTotal)

            for (i in uris.indices) {
                if (!coroutineContext.isActive) break
                val uri = uris[i]
                val (name, size) = metaList[i]
                val targetName = resolveRemoteConflictName(
                    destNode, cleanDest, name, batchPolicy, uris.size > 1,
                )
                if (targetName == null) {
                    skipped++; done++
                    emitItem(name, done, skipped, failed, bytesDone)
                    continue
                }
                val remotePath = if (cleanDest.isEmpty()) targetName else "$cleanDest/$targetName"
                runCatching {
                    val base = bytesDone
                    httpClient.uploadStream(
                        node = destNode,
                        remotePath = remotePath,
                        contentLength = size,
                        openStream = {
                            context.contentResolver.openInputStream(uri)
                                ?: error("Unable to open $name")
                        },
                        onProgress = { written, _ -> emitBytes(targetName, base + written) },
                        isCancelled = { !jobCtx.isActive },
                        onCallCreated = { activeCall.set(it) },
                    ).getOrThrow()
                    bytesDone += size.coerceAtLeast(0L)
                    done++
                }.onFailure { err ->
                    if (err is CancellationException || !coroutineContext.isActive) throw CancellationException()
                    failed++
                    if (firstErr == null) firstErr = err.message ?: "Upload failed"
                }
                activeCall.set(null)
                emitItem(targetName, done, skipped, failed, bytesDone)
            }
            val summary = TransferSummary(
                succeeded = (done - skipped).coerceAtLeast(0),
                skipped = skipped,
                failed = failed,
                cancelled = !coroutineContext.isActive,
                firstError = firstErr,
            )
            onFinished(summary)
            summary
        }
    }

    fun copyAcrossDevices(
        srcNode: MeshNode,
        dstNode: MeshNode,
        items: List<FileItem>,
        destFolder: String,
        includeHidden: Boolean = false,
        onFinished: (TransferSummary) -> Unit = {},
    ) {
        val kind = when {
            srcNode.isLocal && !dstNode.isLocal -> TransferKind.UPLOAD
            !srcNode.isLocal && dstNode.isLocal -> TransferKind.DOWNLOAD
            else -> TransferKind.COPY_DEVICE
        }
        val title = if (dstNode.isLocal) "Copying to This device" else "Sending to ${dstNode.alias}"
        startTask(kind, title) { batchPolicy ->
            val jobCtx = coroutineContext
            val cleanDest = destFolder.trim('/')
            val expanded = if (srcNode.isLocal) {
                expandLocalItems(items, includeHidden)
            } else {
                expandRemoteItems(srcNode, items, includeHidden)
            }
            var done = 0
            var skipped = 0
            var failed = 0
            var firstErr: String? = null
            var bytesDone = 0L
            val bytesTotal = expanded.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            updateCounts(expanded.size, bytesTotal)
            val createdDirs = HashSet<String>()

            for (task in expanded) {
                if (!coroutineContext.isActive) break
                val targetDir = listOf(cleanDest, task.relativeDir)
                    .filter { it.isNotEmpty() }
                    .joinToString("/")
                val base = bytesDone
                runCatching {
                    if (dstNode.isLocal) {
                        val destRootFs = rustLocalServer.resolveLocalFile(targetDir)
                            ?: run {
                                createLocalFolderPath(targetDir)
                                rustLocalServer.resolveLocalFile(targetDir)
                                    ?: error("Cannot access destination folder")
                            }
                        val dirFile = File(destRootFs)
                        if (!dirFile.exists()) dirFile.mkdirs()
                        val rawDest = File(dirFile, task.name)
                        val finalDest = if (rawDest.exists()) {
                            when (batchPolicy.resolve(task.name, dstNode.alias, expanded.size > 1)) {
                                ConflictPolicy.SKIP -> {
                                    skipped++; done++
                                    emitItem(task.name, done, skipped, failed, bytesDone)
                                    return@runCatching
                                }
                                ConflictPolicy.KEEP_BOTH -> uniqueLocalFile(dirFile, task.name)
                                ConflictPolicy.REPLACE, ConflictPolicy.ASK -> rawDest
                            }
                        } else rawDest
                        if (srcNode.isLocal) {
                            val srcFile = File(task.localAbsPath ?: error("Missing local file"))
                            streamLocalFile(srcFile, finalDest) { w -> emitBytes(task.name, base + w) }
                        } else {
                            httpClient.downloadToFile(
                                node = srcNode,
                                path = task.remotePath,
                                destFile = finalDest,
                                onProgress = { w, _ -> emitBytes(task.name, base + w) },
                                isCancelled = { !jobCtx.isActive },
                                onCallCreated = { activeCall.set(it) },
                            ).getOrThrow()
                        }
                    } else {
                        if (targetDir.isNotEmpty() && createdDirs.add(targetDir)) {
                            httpClient.mkdir(dstNode, targetDir)
                        }
                        val targetName = resolveRemoteConflictName(
                            dstNode, targetDir, task.name, batchPolicy, expanded.size > 1,
                        )
                        if (targetName == null) {
                            skipped++; done++
                            emitItem(task.name, done, skipped, failed, bytesDone)
                            return@runCatching
                        }
                        val dstPath = if (targetDir.isEmpty()) targetName else "$targetDir/$targetName"
                        if (srcNode.isLocal) {
                            val srcFile = File(task.localAbsPath ?: error("Missing local file"))
                            httpClient.uploadFile(
                                node = dstNode,
                                remotePath = dstPath,
                                localFile = srcFile,
                                onProgress = { w, _ -> emitBytes(targetName, base + w) },
                                isCancelled = { !jobCtx.isActive },
                                onCallCreated = { activeCall.set(it) },
                            ).getOrThrow()
                        } else {
                            // Direct remote-to-remote stream (zero intermediate disk usage).
                            httpClient.openDownload(srcNode, task.remotePath) { activeCall.set(it) }.use { resp ->
                                if (!resp.isSuccessful) error("Download failed (${resp.code})")
                                val body = resp.body ?: error("Empty download response")
                                val len = body.contentLength()
                                httpClient.uploadStream(
                                    node = dstNode,
                                    remotePath = dstPath,
                                    contentLength = len,
                                    openStream = { body.byteStream() },
                                    onProgress = { w, _ -> emitBytes(targetName, base + w) },
                                    isCancelled = { !jobCtx.isActive },
                                    onCallCreated = { activeCall.set(it) },
                                ).getOrThrow()
                            }
                        }
                    }
                    bytesDone += task.sizeBytes.coerceAtLeast(0L)
                    done++
                }.onFailure { err ->
                    if (err is CancellationException || !coroutineContext.isActive) throw CancellationException()
                    failed++
                    if (firstErr == null) firstErr = err.message ?: "Transfer failed"
                }
                activeCall.set(null)
                emitItem(task.name, done, skipped, failed, bytesDone)
            }
            val summary = TransferSummary(
                succeeded = (done - skipped).coerceAtLeast(0),
                skipped = skipped,
                failed = failed,
                cancelled = !coroutineContext.isActive,
                firstError = firstErr,
            )
            onFinished(summary)
            summary
        }
    }

    private data class ExpandedItem(
        val name: String,
        val relativeDir: String,
        val remotePath: String,
        val localAbsPath: String?,
        val sizeBytes: Long,
    )

    private inner class BatchConflictState {
        private var remembered: ConflictPolicy? = null
        suspend fun resolve(name: String, destLabel: String, isBatch: Boolean): ConflictPolicy {
            remembered?.let { return it }
            val deferred = CompletableDeferred<Pair<ConflictPolicy, Boolean>>()
            conflictDeferred = deferred
            _conflict.value = TransferConflict(name, destLabel, isBatch)
            val (policy, applyAll) = deferred.await()
            if (applyAll) remembered = policy
            return policy
        }
    }

    private fun startTask(
        kind: TransferKind,
        title: String,
        block: suspend (BatchConflictState) -> TransferSummary,
    ) {
        cancel()
        val id = "tx_${System.currentTimeMillis()}"
        _progress.value = TransferProgress(id = id, kind = kind, title = title, active = true)
        activeJob = scope.launch {
            val policy = BatchConflictState()
            try {
                val summary = block(policy)
                _progress.update {
                    it?.copy(
                        active = false,
                        cancelled = summary.cancelled,
                        succeeded = summary.succeeded,
                        skipped = summary.skipped,
                        failed = summary.failed,
                        error = summary.firstError,
                    )
                }
            } catch (_: CancellationException) {
                _progress.update { it?.copy(active = false, cancelled = true) }
            } catch (t: Throwable) {
                _progress.update { it?.copy(active = false, error = t.message ?: "Transfer failed") }
            } finally {
                activeCall.set(null)
                conflictDeferred = null
                _conflict.value = null
            }
        }
    }

    private fun updateCounts(itemsTotal: Int, bytesTotal: Long) {
        _progress.update { it?.copy(itemsTotal = itemsTotal, bytesTotal = bytesTotal) }
    }

    private fun emitItem(name: String, done: Int, skipped: Int, failed: Int, bytesDone: Long) {
        _progress.update {
            it?.copy(
                currentItem = name,
                itemsDone = done,
                succeeded = (done - skipped).coerceAtLeast(0),
                skipped = skipped,
                failed = failed,
                bytesDone = bytesDone,
            )
        }
    }

    private fun emitBytes(name: String, bytesDone: Long) {
        _progress.update { it?.copy(currentItem = name, bytesDone = bytesDone) }
    }

    private suspend fun resolveRemoteConflictName(
        node: MeshNode,
        folder: String,
        name: String,
        batchPolicy: BatchConflictState,
        isBatch: Boolean,
    ): String? {
        val candidate = if (folder.isEmpty()) name else "$folder/$name"
        val exists = httpClient.exists(node, candidate).getOrDefault(false)
        if (!exists) return name
        return when (batchPolicy.resolve(name, node.alias, isBatch)) {
            ConflictPolicy.SKIP -> null
            ConflictPolicy.REPLACE, ConflictPolicy.ASK -> name
            ConflictPolicy.KEEP_BOTH -> uniqueRemoteName(node, folder, name)
        }
    }

    private fun uniqueRemoteName(node: MeshNode, folder: String, rawName: String): String {
        val (stem, ext) = splitName(rawName)
        var n = 1
        while (n <= 500) {
            val tryName = "$stem ($n)$ext"
            val p = if (folder.isEmpty()) tryName else "$folder/$tryName"
            if (!httpClient.exists(node, p).getOrDefault(false)) return tryName
            n++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    private fun uniqueLocalFile(dir: File, rawName: String): File {
        val (stem, ext) = splitName(rawName)
        var candidate = File(dir, rawName)
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($n)$ext")
            n++
        }
        return candidate
    }

    private fun splitName(name: String): Pair<String, String> {
        val safe = name.substringAfterLast('/').ifBlank { "file" }
        val dot = safe.lastIndexOf('.')
        return if (dot > 0) safe.substring(0, dot) to safe.substring(dot) else safe to ""
    }

    private fun expandRemoteItems(node: MeshNode, items: List<FileItem>, includeHidden: Boolean): List<ExpandedItem> {
        val out = mutableListOf<ExpandedItem>()
        fun walk(item: FileItem, relDir: String) {
            if (!item.isDirectory) {
                out.add(ExpandedItem(item.name, relDir, item.path, null, item.sizeBytes))
                return
            }
            val nextRel = if (relDir.isEmpty()) item.name else "$relDir/${item.name}"
            val children = httpClient.list(node, item.path, includeHidden).getOrNull().orEmpty()
            children.forEach { walk(it, nextRel) }
        }
        items.forEach { walk(it, "") }
        return out
    }

    private fun expandLocalItems(items: List<FileItem>, includeHidden: Boolean): List<ExpandedItem> {
        val out = mutableListOf<ExpandedItem>()
        fun walkFile(file: File, relDir: String) {
            if (!includeHidden && file.name.startsWith('.')) return
            if (file.isFile) {
                out.add(ExpandedItem(file.name, relDir, "", file.absolutePath, file.length()))
            } else if (file.isDirectory) {
                val nextRel = if (relDir.isEmpty()) file.name else "$relDir/${file.name}"
                file.listFiles()?.forEach { walkFile(it, nextRel) }
            }
        }
        items.forEach { item ->
            val path = item.absoluteLocalPath ?: rustLocalServer.resolveLocalFile(item.path) ?: return@forEach
            val f = File(path)
            if (f.isDirectory) {
                val nextRel = item.name
                f.listFiles()?.forEach { walkFile(it, nextRel) }
            } else if (f.isFile) {
                out.add(ExpandedItem(item.name, "", item.path, f.absolutePath, f.length()))
            }
        }
        return out
    }

    private fun createLocalFolderPath(virtualPath: String) {
        val parts = virtualPath.split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return
        var cur = parts[0]
        for (i in 1 until parts.size) {
            runCatching { rustLocalServer.createLocalFolder(cur, parts[i]) }
            cur = "$cur/${parts[i]}"
        }
    }

    private suspend fun streamLocalFile(src: File, dest: File, onWritten: (Long) -> Unit) {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        try {
            var written = 0L
            val buf = ByteArray(64 * 1024)
            src.inputStream().use { input ->
                tmp.outputStream().buffered(64 * 1024).use { output ->
                    while (true) {
                        if (!coroutineContext.isActive) throw CancellationException()
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        written += n
                        onWritten(written)
                    }
                }
            }
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun queryUriMeta(uri: Uri): Pair<String, Long> {
        var name = uri.lastPathSegment?.substringAfterLast('/')?.ifBlank { "shared_file" } ?: "shared_file"
        var size = -1L
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
                ?.use { c ->
                    if (c.moveToFirst()) {
                        val nIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sIdx = c.getColumnIndex(OpenableColumns.SIZE)
                        if (nIdx >= 0) c.getString(nIdx)?.takeIf { it.isNotBlank() }?.let { name = it }
                        if (sIdx >= 0 && !c.isNull(sIdx)) size = c.getLong(sIdx)
                    }
                }
        }
        return name to size
    }
}
