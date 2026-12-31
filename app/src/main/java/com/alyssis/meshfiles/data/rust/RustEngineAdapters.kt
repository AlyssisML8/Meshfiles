package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import com.alyssis.meshfiles.BuildConfig
import com.alyssis.meshfiles.data.contracts.CacheSummary
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HighlightRange
import com.alyssis.meshfiles.data.contracts.MediaPrefetcher
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.NodeDiscoveryEngine
import com.alyssis.meshfiles.data.contracts.PinnedFolder
import com.alyssis.meshfiles.data.contracts.PreloadState
import com.alyssis.meshfiles.data.contracts.SearchEngine
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchRequest
import com.alyssis.meshfiles.data.contracts.SearchResultState
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.contracts.ServerController
import com.alyssis.meshfiles.data.contracts.ServerStatus
import com.alyssis.meshfiles.data.contracts.StorageEngine
import com.alyssis.meshfiles.service.MeshServerService
import com.alyssis.meshfiles.service.ShizukuConnector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.io.File

class RealNodeDiscoveryEngine(
    private val prefs: PreferencesStore,
    private val httpClient: MeshHttpClient,
    private val settingsProvider: () -> com.alyssis.meshfiles.data.contracts.AppSettings,
    private val rustLocalServer: RustLocalServer,
) : NodeDiscoveryEngine {

    private companion object {
        const val TAG = "MeshFilesNodes"
    }
    private val _nodes = MutableStateFlow<List<MeshNode>>(emptyList())
    override val nodes: StateFlow<List<MeshNode>> = _nodes.asStateFlow()

    init {
        val local = buildLocalNode()
        _nodes.value = listOf(local) + prefs.loadPeers()
    }

    private fun buildLocalNode(): MeshNode {
        val settings = settingsProvider()
        // Display placeholders only: a missing Rust library must not crash node
        // discovery at startup, so 0 is shown (and the failure logged) here.
        // Every real local operation (list/search/server) still surfaces the
        // Rust error explicitly instead of falling back to Kotlin.
        val (used, total) = runCatching { rustLocalServer.storageStats() }
            .onFailure { Log.w(TAG, "Rust storage stats unavailable; showing 0", it) }
            .getOrDefault(0L to 0L)
        return MeshNode(
            id = "local",
            alias = settings.localAlias,
            address = TailscaleAddress.advertisedHost(settings),
            port = settings.serverPort,
            authToken = settings.serverToken,
            isLocal = true,
            isRooted = false,
            isOnline = true,
            latencyMs = null,
            storageUsedBytes = used,
            storageTotalBytes = total,
            // The Rust standalone index is authoritative; 0 only until it is configured/built
            // (local search itself surfaces the real error when Rust is unavailable).
            indexCount = runCatching { rustLocalServer.indexCount().toInt() }
                .onFailure { Log.w(TAG, "Rust index count unavailable; showing 0", it) }
                .getOrDefault(0),
        )
    }

    override suspend fun refreshAll() = withContext(Dispatchers.IO) {
        val local = buildLocalNode()
        val currentPeers = prefs.loadPeers()
        val updated = currentPeers.map { peer ->
            val probe = httpClient.health(peer.address, peer.port, peer.authToken)
            probe.map { live ->
                live.copy(id = peer.id, alias = peer.alias, isRooted = peer.isRooted || live.isRooted)
            }.getOrElse {
                peer.copy(isOnline = false, latencyMs = null)
            }
        }
        _nodes.value = listOf(local) + updated
    }

    override suspend fun testPeer(address: String, port: Int, authToken: String): Result<MeshNode> =
        withContext(Dispatchers.IO) {
            httpClient.health(address.trim(), port, authToken.trim())
        }

    override suspend fun upsertPeer(node: MeshNode) = withContext(Dispatchers.IO) {
        val liveById = _nodes.value.filter { !it.isLocal }.associateBy { it.id }
        val peers = prefs.loadPeers().map { saved ->
            liveById[saved.id]?.let { live ->
                saved.copy(
                    isOnline = live.isOnline,
                    latencyMs = live.latencyMs,
                    storageUsedBytes = live.storageUsedBytes,
                    storageTotalBytes = live.storageTotalBytes,
                    indexCount = live.indexCount,
                )
            } ?: saved
        }.toMutableList()
        val idx = peers.indexOfFirst { it.id == node.id }
        if (idx >= 0) peers[idx] = node else peers.add(node)
        prefs.savePeers(peers)
        _nodes.value = listOf(buildLocalNode()) + peers
    }

    override suspend fun removePeer(nodeId: String) = withContext(Dispatchers.IO) {
        val liveById = _nodes.value.filter { !it.isLocal }.associateBy { it.id }
        val peers = prefs.loadPeers()
            .filterNot { it.id == nodeId }
            .map { saved ->
                liveById[saved.id]?.let { live ->
                    saved.copy(
                        isOnline = live.isOnline,
                        latencyMs = live.latencyMs,
                        storageUsedBytes = live.storageUsedBytes,
                        storageTotalBytes = live.storageTotalBytes,
                        indexCount = live.indexCount,
                    )
                } ?: saved
            }
        prefs.savePeers(peers)
        _nodes.value = listOf(buildLocalNode()) + peers
    }
}

class RealStorageEngine(
    private val rustLocalServer: RustLocalServer,
    private val httpClient: MeshHttpClient,
    private val diskCache: TwoTierDiskCache,
    private val cacheDir: File? = null,
) : StorageEngine {

    private companion object {
        const val TAG = "MeshFilesStorage"
    }

    private fun parseLocalEntry(node: MeshNode, o: JSONObject): FileItem =
        httpClient.parseEntry(node, o).copy(isLocal = true)

    override suspend fun listDirectory(
        node: MeshNode,
        path: String,
        includeHidden: Boolean,
    ): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            if (ShizukuConnector.isRestrictedPath(path) && ShizukuConnector.isReady) {
                return@withContext ShizukuConnector.listDir(node, path, includeHidden)
            }
            // Listed without counts so the folder paints immediately; the
            // ViewModel fills counts afterwards via fillFolderCounts (Rust).
            runCatching {
                val root = JSONObject(rustLocalServer.listLocal(path, includeHidden, withChildCounts = false))
                val arr = root.optJSONArray("entries") ?: JSONArray()
                buildList {
                    for (i in 0 until arr.length()) {
                        add(parseLocalEntry(node, arr.getJSONObject(i)))
                    }
                }
            }
        } else {
            httpClient.list(node, path, includeHidden).map { entries ->
                entries.map { item -> item.copy(cacheTier = diskCache.tierFor(item.key)) }
            }
        }
    }

    override suspend fun fillFolderCounts(
        node: MeshNode,
        items: List<FileItem>,
        includeHidden: Boolean,
    ): Map<String, Int> =
        if (node.isLocal) withContext(Dispatchers.IO) {
            val folders = items.filter { it.isDirectory && it.childCount == null }
            if (folders.isEmpty()) {
                emptyMap()
            } else {
                runCatching {
                    val byPath = rustLocalServer.folderChildCounts(folders.map { it.path }, includeHidden)
                    folders.mapNotNull { item ->
                        byPath[item.path]?.let { item.key to it }
                    }.toMap()
                }.onFailure {
                    Log.w(TAG, "Rust folder counts unavailable; counts stay unset", it)
                }.getOrDefault(emptyMap())
            }
        } else {
            emptyMap()
        }

    override suspend fun fillFolderSizes(
        node: MeshNode,
        items: List<FileItem>,
    ): Map<String, Long> =
        if (node.isLocal && ShizukuConnector.isReady) withContext(Dispatchers.IO) {
            val targets = items.filter {
                it.isDirectory && !it.sizeKnown && ShizukuConnector.isRestrictedPath(it.path)
            }
            if (targets.isEmpty()) return@withContext emptyMap()
            buildMap {
                for (item in targets) {
                    ShizukuConnector.dirSize(item.path)?.let { put(item.key, it) }
                }
            }
        } else {
            emptyMap()
        }

    override suspend fun createFolder(
        node: MeshNode,
        parentPath: String,
        folderName: String,
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            if (ShizukuConnector.isRestrictedPath(parentPath) && ShizukuConnector.isReady) {
                return@withContext ShizukuConnector.mkdir(parentPath, folderName).map {
                    FileItem(
                        nodeId = node.id, nodeAlias = node.alias, name = folderName,
                        path = "$parentPath/$folderName", isDirectory = true, sizeBytes = 0L,
                        modifiedEpochMs = System.currentTimeMillis(), mimeType = "inode/directory",
                        category = com.alyssis.meshfiles.data.contracts.MediaCategory.Other,
                        isHidden = folderName.startsWith('.'), isLocal = true,
                    )
                }
            }
            runCatching {
                parseLocalEntry(node, JSONObject(rustLocalServer.createLocalFolder(parentPath, folderName)))
            }
        } else {
            val target = if (parentPath.isBlank()) folderName else "$parentPath/$folderName"
            httpClient.mkdir(node, target).map {
                FileItem(
                    nodeId = node.id,
                    nodeAlias = node.alias,
                    name = folderName,
                    path = target,
                    isDirectory = true,
                    sizeBytes = 0L,
                    modifiedEpochMs = System.currentTimeMillis(),
                    mimeType = "inode/directory",
                    category = com.alyssis.meshfiles.data.contracts.MediaCategory.Other,
                    isHidden = folderName.startsWith('.'),
                    isLocal = false,
                )
            }
        }
    }

    override suspend fun renameEntry(
        node: MeshNode,
        item: FileItem,
        newName: String,
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            val parent = item.path.substringBeforeLast('/', "")
            val dest = if (parent.isEmpty()) newName else "$parent/$newName"
            if (ShizukuConnector.isRestrictedPath(item.path) && ShizukuConnector.isReady) {
                return@withContext ShizukuConnector.rename(item.path, dest).map {
                    item.copy(name = newName, path = dest)
                }
            }
            runCatching {
                parseLocalEntry(node, JSONObject(rustLocalServer.renameLocal(item.path, dest)))
            }
        } else {
            val parent = item.path.substringBeforeLast('/', "")
            val dest = if (parent.isEmpty()) newName else "$parent/$newName"
            httpClient.rename(node, item.path, dest).map {
                item.copy(name = newName, path = dest)
            }
        }
    }

    override suspend fun copyEntries(
        node: MeshNode,
        items: List<FileItem>,
        destination: String,
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            if (ShizukuConnector.isReady && (ShizukuConnector.isRestrictedPath(destination) ||
                    items.any { ShizukuConnector.isRestrictedPath(it.path) })
            ) {
                return@withContext runCatching {
                    items.forEach { ShizukuConnector.copy(it.path, destination).getOrThrow() }
                    items.size
                }
            }
            runCatching {
                items.forEach { item -> rustLocalServer.copyLocal(item.path, destination) }
                items.size
            }
        } else {
            runCatching {
                items.forEach { item ->
                    httpClient.copy(node, item.path, destination).getOrThrow()
                }
                items.size
            }
        }
    }

    override suspend fun moveEntries(
        node: MeshNode,
        items: List<FileItem>,
        destination: String,
    ): Result<Int> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            if (ShizukuConnector.isReady && (ShizukuConnector.isRestrictedPath(destination) ||
                    items.any { ShizukuConnector.isRestrictedPath(it.path) })
            ) {
                return@withContext runCatching {
                    items.forEach { ShizukuConnector.move(it.path, destination).getOrThrow() }
                    items.size
                }
            }
            runCatching {
                items.forEach { item -> rustLocalServer.moveLocal(item.path, destination) }
                items.size
            }
        } else {
            runCatching {
                items.forEach { item ->
                    httpClient.move(node, item.path, destination).getOrThrow()
                }
                items.size
            }
        }
    }

    override suspend fun deleteEntries(node: MeshNode, items: List<FileItem>): Result<Unit> =
        withContext(Dispatchers.IO) {
            if (node.isLocal) {
                if (ShizukuConnector.isReady && items.any { ShizukuConnector.isRestrictedPath(it.path) }) {
                    return@withContext runCatching {
                        items.forEach { item ->
                            if (ShizukuConnector.isRestrictedPath(item.path)) ShizukuConnector.delete(item.path).getOrThrow()
                            else rustLocalServer.deleteLocal(item.path)
                        }
                    }
                }
                runCatching {
                    items.forEach { rustLocalServer.deleteLocal(it.path) }
                }
            } else {
                runCatching {
                    items.forEach { httpClient.delete(node, it.path).getOrThrow() }
                }
            }
        }

    override suspend fun saveToDownloads(node: MeshNode, items: List<FileItem>): Result<Int> =
        withContext(Dispatchers.IO) {
            runCatching {
                val dlDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
                if (!dlDir.exists()) dlDir.mkdirs()
                var saved = 0
                items.filter { !it.isDirectory }.forEach { item ->
                    val dest = uniqueDestinationFile(dlDir, item.name)
                    val cached = diskCache.getFile(item.key)
                    if (cached != null && cached.isFile) {
                        streamCopyToFile(cached, dest)
                    } else {
                        httpClient.downloadToFile(node, item.path, dest).getOrThrow()
                    }
                    saved++
                }
                saved
            }
        }

    private fun streamCopyToFile(src: File, dest: File) {
        val tmp = File(dest.parentFile, "${dest.name}.part")
        try {
            src.inputStream().use { input ->
                tmp.outputStream().buffered(64 * 1024).use { output ->
                    input.copyTo(output, bufferSize = 64 * 1024)
                }
            }
            if (!tmp.renameTo(dest)) {
                tmp.inputStream().use { input ->
                    dest.outputStream().buffered(64 * 1024).use { output ->
                        input.copyTo(output, bufferSize = 64 * 1024)
                    }
                }
                tmp.delete()
            }
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    private fun uniqueDestinationFile(dir: File, rawName: String): File {
        val safeName = rawName.substringAfterLast('/').ifBlank { "download" }
        var candidate = File(dir, safeName)
        if (!candidate.exists()) return candidate
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var n = 1
        while (candidate.exists()) {
            candidate = File(dir, "$stem ($n)$ext")
            n++
        }
        return candidate
    }

    override fun resolveMediaUrl(node: MeshNode, item: FileItem): String {
        if (node.isLocal) {
            val f = item.absoluteLocalPath?.let { File(it) }
                ?: rustLocalServer.resolveLocalFile(item.path)?.let { File(it) }
            return f?.toURI()?.toString().orEmpty()
        }
        diskCache.getFile(item.key)?.let { return it.toURI().toString() }
        return httpClient.mediaUrl(node, item.path)
    }

    override fun resolveThumbnailUrl(node: MeshNode, item: FileItem): String {
        if (node.isLocal) {
            val f = item.absoluteLocalPath?.let { File(it) }
                ?: rustLocalServer.resolveLocalFile(item.path)?.let { File(it) }
            return f?.toURI()?.toString().orEmpty()
        }
        return httpClient.thumbnailUrl(node, item.path)
    }

    override fun resolveAuthHeaders(node: MeshNode): Map<String, String> =
        if (node.isLocal || node.authToken.isBlank()) emptyMap()
        else mapOf("X-MeshFiles-Token" to node.authToken)

    override suspend fun listArchive(
        node: MeshNode,
        archivePath: String,
        innerPath: String,
        includeHidden: Boolean,
    ): Result<List<FileItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("op", "list")
                .put("archive_path", archivePath)
                .put("inner_path", innerPath)
                .put("include_hidden", includeHidden)
                .toString()
            val raw = if (node.isLocal) rustLocalServer.archiveOp(payload)
            else httpClient.archiveOp(node, payload).getOrThrow()
            val arr = JSONObject(raw).optJSONArray("entries") ?: JSONArray()
            buildList {
                for (i in 0 until arr.length()) {
                    add(httpClient.parseEntry(node, arr.getJSONObject(i)).copy(isLocal = node.isLocal))
                }
            }
        }
    }

    override suspend fun extractArchive(
        node: MeshNode,
        archivePath: String,
        destinationDir: String,
        innerPaths: List<String>?,
        stripPrefix: String?,
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("op", "extract")
                .put("archive_path", archivePath)
                .put("destination_dir", destinationDir)
                .apply {
                    if (!innerPaths.isNullOrEmpty()) {
                        put("inner_paths", JSONArray().apply { innerPaths.forEach { put(it) } })
                    }
                    if (!stripPrefix.isNullOrBlank()) {
                        put("strip_prefix", stripPrefix)
                    }
                }
                .toString()
            val raw = if (node.isLocal) rustLocalServer.archiveOp(payload)
            else httpClient.archiveOp(node, payload).getOrThrow()
            JSONObject(raw).optInt("extracted", 0)
        }
    }

    override suspend fun extractArchiveEntryLocal(
        node: MeshNode,
        archivePath: String,
        innerPath: String,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            if (node.isLocal) {
                val payload = JSONObject()
                    .put("op", "extract_entry")
                    .put("archive_path", archivePath)
                    .put("inner_path", innerPath)
                    .toString()
                val raw = rustLocalServer.archiveOp(payload)
                File(JSONObject(raw).getString("path"))
            } else {
                val bytes = httpClient.fetchArchiveEntryBytes(node, archivePath, innerPath).getOrThrow()
                val shareDir = File(cacheDir ?: File(System.getProperty("java.io.tmpdir")), "archive_share").apply { mkdirs() }
                val safeName = innerPath.substringAfterLast('/').ifBlank { "entry" }
                val out = File(shareDir, safeName)
                out.writeBytes(bytes)
                out
            }
        }
    }

    override suspend fun compressToZip(
        node: MeshNode,
        items: List<FileItem>,
        destinationZip: String,
        excludePaths: List<String>,
        excludeRegex: String?,
        overwrite: Boolean,
    ): Result<FileItem> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject()
                .put("op", "compress")
                .put("sources", JSONArray().apply { items.forEach { put(it.path) } })
                .put("destination_zip", destinationZip)
                .put("overwrite", overwrite)
                .apply {
                    if (excludePaths.isNotEmpty()) {
                        put("exclude_paths", JSONArray().apply { excludePaths.forEach { put(it) } })
                    }
                    if (!excludeRegex.isNullOrBlank()) {
                        put("exclude_regex", excludeRegex.trim())
                    }
                }
                .toString()
            val raw = if (node.isLocal) rustLocalServer.archiveOp(payload)
            else httpClient.archiveOp(node, payload).getOrThrow()
            httpClient.parseEntry(node, JSONObject(raw)).copy(isLocal = node.isLocal)
        }
    }

    override fun resolveArchiveMediaUrl(node: MeshNode, archivePath: String, innerPath: String): String {
        if (node.isLocal) {
            val payload = JSONObject()
                .put("op", "extract_entry")
                .put("archive_path", archivePath)
                .put("inner_path", innerPath)
                .toString()
            return runCatching {
                Uri.fromFile(File(JSONObject(rustLocalServer.archiveOp(payload)).getString("path"))).toString()
            }.onFailure {
                Log.w(TAG, "Failed to extract archive entry $archivePath::$innerPath", it)
            }.getOrDefault("")
        }
        return httpClient.archiveEntryUrl(node, archivePath, innerPath)
    }

    override suspend fun resolveArchiveMediaUrlAsync(
        node: MeshNode,
        archivePath: String,
        innerPath: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        if (node.isLocal) {
            runCatching {
                val payload = JSONObject()
                    .put("op", "extract_entry")
                    .put("archive_path", archivePath)
                    .put("inner_path", innerPath)
                    .toString()
                val path = JSONObject(rustLocalServer.archiveOp(payload)).getString("path")
                val file = File(path)
                check(file.isFile) { "Extracted file missing: $path" }
                Uri.fromFile(file).toString()
            }.onFailure {
                Log.w(TAG, "Failed to extract archive entry $archivePath::$innerPath", it)
            }
        } else {
            runCatching { httpClient.archiveEntryUrl(node, archivePath, innerPath) }
        }
    }
}

class RealSearchEngine(
    private val rustLocalServer: RustLocalServer,
    private val httpClient: MeshHttpClient,
    private val nodesProvider: () -> List<MeshNode>,
    private val diskCache: TwoTierDiskCache,
) : SearchEngine {
    /**
     * (Re)builds the standalone Rust index in the background. Failures are logged
     * here (callers such as ViewModel init must not crash) and surface as the
     * error on the next local search — there is no Kotlin index fallback.
     */
    override suspend fun rebuildLocalIndex() = withContext(Dispatchers.IO) {
        runCatching { rustLocalServer.rebuildIndex() }
            .onFailure { Log.e(TAG, "Rust local index rebuild failed; local search will surface this error", it) }
        Unit
    }

    override suspend fun triggerRemoteIndexRebuild(node: MeshNode) = withContext(Dispatchers.IO) {
        if (!node.isLocal && node.isOnline && !node.id.startsWith("demo_")) {
            httpClient.rebuildIndex(node)
        }
        Unit
    }

    /**
     * Local search on the Rust standalone index (works with the HTTP server
     * stopped). Any native/Rust failure is returned as the error string so the
     * UI shows it instead of silently searching a Kotlin index.
     */
    private data class DeviceSearchOutcome(
        val hits: List<com.alyssis.meshfiles.data.contracts.SearchHitItem>,
        val totalMatches: Int,
        val totalSizeBytes: Long,
        val error: String?,
    )

    private fun searchLocalRust(
        node: MeshNode,
        request: SearchRequest,
        activeFolder: String,
    ): DeviceSearchOutcome = try {
        rustLocalServer.configureIndexer()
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
        val folderPrefix = if (request.scope == SearchScope.FOLDER) {
            (request.folderPrefix?.trim('/')?.takeIf { it.isNotEmpty() }
                ?: activeFolder.trim('/').takeIf { it.isNotEmpty() })
        } else {
            null
        }
        val kind = when (request.entryFilter) {
            SearchEntryFilter.FOLDERS -> "directory"
            SearchEntryFilter.FILES -> "file"
            else -> null
        }
        val category = when (request.entryFilter) {
            SearchEntryFilter.IMAGES -> "images"
            SearchEntryFilter.VIDEOS -> "videos"
            SearchEntryFilter.AUDIO -> "audio"
            SearchEntryFilter.DOCS -> "docs"
            SearchEntryFilter.CODE -> "code"
            SearchEntryFilter.ARCHIVES -> "archives"
            SearchEntryFilter.APKS -> "apks"
            else -> null
        }
        val modifiedPreset = when (request.modifiedFilter) {
            SearchModifiedFilter.LAST_24_HOURS -> "last_24_hours"
            SearchModifiedFilter.LAST_7_DAYS -> "last_7_days"
            SearchModifiedFilter.LAST_30_DAYS -> "last_30_days"
            else -> null
        }
        val beforeMs = request.resolvedBeforeEpochMs()
        val afterMs = request.resolvedAfterEpochMs()
        val extArray = JSONArray().apply { request.extensions.forEach { put(it) } }
        val queryJson = JSONObject()
            .put("q", request.query)
            .put("mode", mode)
            .put("case_sensitive", request.caseSensitive)
            .put("scope", scope)
            .put("path_prefix", folderPrefix ?: JSONObject.NULL)
            .put("category", category ?: JSONObject.NULL)
            .put("kind", kind ?: JSONObject.NULL)
            .put("modified_before_ms", beforeMs ?: JSONObject.NULL)
            .put("modified_after_ms", afterMs ?: JSONObject.NULL)
            .put("modified_preset", modifiedPreset ?: JSONObject.NULL)
            .put("extensions", extArray)
            .put("max_depth", request.maxDepth ?: JSONObject.NULL)
            .put("sort", request.sort ?: JSONObject.NULL)
            .put("exclude", request.excludeQuery.trim().takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
            .put("exclude_extensions", JSONArray().apply { request.excludeExtensions.forEach { put(it) } })
            .put(
                "exclude_rules",
                JSONArray().apply {
                    request.excludeRules.forEach { r ->
                        put(JSONObject().put("text", r.text).put("mode", r.apiMode))
                    }
                },
            )
            .put("no_extension", request.noExtension)
            .put("include_hidden", request.includeHidden)
            .put("limit", request.limit.coerceIn(1, 10_000))
            .toString()
        val root = JSONObject(rustLocalServer.searchLocal(queryJson))
        val arr = root.optJSONArray("hits") ?: JSONArray()
        val hits = buildList {
            for (i in 0 until arr.length()) {
                val h = arr.getJSONObject(i)
                val entryObj = h.getJSONObject("entry")
                val item = httpClient.parseEntry(node, entryObj).copy(isLocal = true)
                val spansArr = h.optJSONArray("highlight_spans") ?: JSONArray()
                val spans = buildList {
                    for (j in 0 until spansArr.length()) {
                        val s = spansArr.getJSONObject(j)
                        add(HighlightRange(s.getInt("start"), s.getInt("end")))
                    }
                }
                add(com.alyssis.meshfiles.data.contracts.SearchHitItem(item, h.optInt("score", 0), spans))
            }
        }
        val reportedTotal = root.optInt("total_matches", hits.size)
        val reportedBytes = if (root.has("total_size_bytes")) {
            root.optLong("total_size_bytes", 0L)
        } else {
            hits.filter { !it.item.isDirectory }.sumOf { it.item.sizeBytes }
        }
        if (BuildConfig.DEBUG) {
            Log.d(
                TAG,
                "search q='${request.query}' mode=$mode scope=$scope prefix=$folderPrefix " +
                    "idx=${runCatching { rustLocalServer.indexCount() }.getOrNull()} " +
                    "matches=$reportedTotal hits=${hits.size} excludes=${request.excludeRules.size}",
            )
        }
        DeviceSearchOutcome(hits, reportedTotal, reportedBytes, null)
    } catch (e: Throwable) {
        Log.e(TAG, "Rust local search failed", e)
        DeviceSearchOutcome(
            hits = emptyList(),
            totalMatches = 0,
            totalSizeBytes = 0L,
            error = "Rust local search failed: ${e.message ?: e.javaClass.simpleName} " +
                "(libmeshfiles_core.so / Rust engine required; Kotlin local search was removed)",
        )
    }



    override suspend fun search(
        request: SearchRequest,
        activeNode: MeshNode?,
        activeFolder: String,
    ): SearchResultState = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val allNodes = nodesProvider()
        val targets = when (request.scope) {
            SearchScope.ALL -> allNodes.filter { it.isLocal || it.isOnline }
            SearchScope.DEVICE, SearchScope.FOLDER -> listOfNotNull(activeNode ?: allNodes.firstOrNull { it.isLocal })
        }

        val combined = mutableListOf<com.alyssis.meshfiles.data.contracts.SearchHitItem>()
        var totalMatches = 0
        var totalBytes = 0L
        var firstError: String? = null

        coroutineScope {
            val searches = targets.map { node ->
                async {
                    if (node.isLocal) {
                        searchLocalRust(node, request, activeFolder)
                    } else {
                        val remoteReq = request.copy(
                            folderPrefix = if (request.scope == SearchScope.FOLDER) activeFolder else null,
                        )
                        val res = httpClient.search(node, remoteReq)
                        DeviceSearchOutcome(
                            hits = res.hits.map { h ->
                                h.copy(item = h.item.copy(cacheTier = diskCache.tierFor(h.item.key)))
                            },
                            totalMatches = res.totalMatches,
                            totalSizeBytes = res.totalSizeBytes,
                            error = res.error,
                        )
                    }
                }
            }
            searches.forEach { deferred ->
                val out = deferred.await()
                if (out.error != null && firstError == null) firstError = out.error
                combined.addAll(out.hits)
                totalMatches += out.totalMatches
                totalBytes += out.totalSizeBytes
            }
        }

        val cappedLimit = request.limit.coerceIn(1, 10_000)
        val orderedHits = when (request.sort) {
            "modified_desc" -> combined.sortedWith(
                compareByDescending<com.alyssis.meshfiles.data.contracts.SearchHitItem> { it.item.modifiedEpochMs }
                    .thenBy { it.item.name.lowercase() },
            )
            "modified_asc" -> combined.sortedWith(
                compareBy<com.alyssis.meshfiles.data.contracts.SearchHitItem> { it.item.modifiedEpochMs }
                    .thenBy { it.item.name.lowercase() },
            )
            "size_desc" -> combined.sortedWith(
                compareByDescending<com.alyssis.meshfiles.data.contracts.SearchHitItem> { it.item.sizeBytes }
                    .thenBy { it.item.name.lowercase() },
            )
            "size_asc" -> combined.sortedWith(
                compareBy<com.alyssis.meshfiles.data.contracts.SearchHitItem> { it.item.sizeBytes }
                    .thenBy { it.item.name.lowercase() },
            )
            "name_asc" -> combined.sortedBy { it.item.name.lowercase() }
            "name_desc" -> combined.sortedByDescending { it.item.name.lowercase() }
            else -> combined.sortedByDescending { it.score }
        }.take(cappedLimit)

        SearchResultState(
            query = request.query,
            hits = orderedHits,
            totalMatches = totalMatches.coerceAtLeast(combined.size),
            totalSizeBytes = totalBytes,
            durationMs = (System.currentTimeMillis() - t0).coerceAtLeast(1L),
            error = if (combined.isEmpty()) firstError else null,
        )
    }

    companion object {
        private const val TAG = "MeshFilesSearch"

        /** Per-device hit cap for local Rust search, matching the old Kotlin take(200). */
        private const val LOCAL_SEARCH_LIMIT = 200
    }
}

class RealMediaPrefetcher(
    private val prefs: PreferencesStore,
    private val diskCache: TwoTierDiskCache,
    private val httpClient: MeshHttpClient,
) : MediaPrefetcher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var windowJob: Job? = null
    private var preloadJob: Job? = null

    private val _cacheSummary = MutableStateFlow(diskCache.summary())
    override val cacheSummary: StateFlow<CacheSummary> = _cacheSummary.asStateFlow()

    private val _preloadState = MutableStateFlow(PreloadState())
    override val preloadState: StateFlow<PreloadState> = _preloadState.asStateFlow()

    private val _slotStates = MutableStateFlow<Map<String, CacheTier>>(emptyMap())
    override val slotStates: StateFlow<Map<String, CacheTier>> = _slotStates.asStateFlow()

    private val _pinnedFolders = MutableStateFlow(prefs.loadPinnedFolders())
    override val pinnedFolders: StateFlow<List<PinnedFolder>> = _pinnedFolders.asStateFlow()

    override suspend fun prefetchWindow(
        node: MeshNode,
        items: List<FileItem>,
        activeIndex: Int,
        radius: Int,
    ) {
        if (node.isLocal || items.isEmpty()) return
        windowJob?.cancel()
        val clamped = radius.coerceIn(1, 5)
        val order = buildList {
            for (d in 1..clamped) {
                if (activeIndex + d < items.size) add(activeIndex + d)
                if (activeIndex - d >= 0) add(activeIndex - d)
            }
        }
        windowJob = scope.launch {
            for (idx in order) {
                val item = items[idx]
                if (item.isDirectory) continue
                val existing = diskCache.tierFor(item.key)
                if (existing != CacheTier.NONE) {
                    _slotStates.update { it + (item.key to existing) }
                    continue
                }
                _slotStates.update { it + (item.key to CacheTier.LOADING) }
                try {
                    val bytes = httpClient.fetchBytes(node, item.path).getOrNull()
                    if (bytes != null) {
                        diskCache.put(item.key, bytes, pinned = false)
                        _slotStates.update { it + (item.key to CacheTier.TEMP_CACHED) }
                        _cacheSummary.value = diskCache.summary()
                    } else {
                        _slotStates.update { it + (item.key to CacheTier.NONE) }
                    }
                } catch (_: CancellationException) {
                    _slotStates.update { it + (item.key to CacheTier.NONE) }
                    break
                }
            }
        }
    }

    override suspend fun preloadFolder(node: MeshNode, folderPath: String, items: List<FileItem>) {
        if (node.isLocal) return
        val files = items.filter { !it.isDirectory }
        if (files.isEmpty()) return
        preloadJob?.cancel()
        preloadJob = scope.launch {
            val totalBytes = files.sumOf { it.sizeBytes }
            _preloadState.value = PreloadState(
                taskId = "preload_${System.currentTimeMillis()}",
                nodeAlias = node.alias,
                folderPath = folderPath,
                itemsTotal = files.size,
                bytesTotal = totalBytes,
                active = true,
            )
            var done = 0
            var bytesDone = 0L
            var errors = 0
            for (item in files) {
                try {
                    val existing = diskCache.tierFor(item.key)
                    if (existing == CacheTier.NONE) {
                        val bytes = httpClient.fetchBytes(node, item.path).getOrThrow()
                        diskCache.put(item.key, bytes, pinned = true)
                        _slotStates.update { it + (item.key to CacheTier.PINNED) }
                    } else if (existing == CacheTier.TEMP_CACHED) {
                        diskCache.setPinned(item.key, true)
                        _slotStates.update { it + (item.key to CacheTier.PINNED) }
                    }
                    done++
                    bytesDone += item.sizeBytes
                } catch (_: CancellationException) {
                    _preloadState.update { it.copy(active = false, cancelled = true) }
                    return@launch
                } catch (_: Exception) {
                    errors++
                }
                _preloadState.update {
                    it.copy(itemsDone = done, bytesDone = bytesDone, errors = errors)
                }
                _cacheSummary.value = diskCache.summary()
            }
            val label = folderPath.substringAfterLast('/').ifBlank { node.alias }
            val pinned = PinnedFolder(
                nodeId = node.id,
                nodeAlias = node.alias,
                path = folderPath,
                label = label,
                itemCount = done,
                sizeBytes = bytesDone,
                syncedAtEpochMs = System.currentTimeMillis(),
            )
            val next = (listOf(pinned) + _pinnedFolders.value.filterNot {
                it.nodeId == node.id && it.path == folderPath
            })
            _pinnedFolders.value = next
            prefs.savePinnedFolders(next)
            _preloadState.update { it.copy(active = false) }
        }
    }

    override suspend fun preloadItems(node: MeshNode, items: List<FileItem>, pin: Boolean): Int {
        if (node.isLocal) return 0
        return withContext(Dispatchers.IO) {
            var count = 0
            items.filter { !it.isDirectory }.forEach { item ->
                _slotStates.update { it + (item.key to CacheTier.LOADING) }
                val existing = diskCache.tierFor(item.key)
                if (existing != CacheTier.NONE) {
                    if (pin && existing != CacheTier.PINNED) diskCache.setPinned(item.key, true)
                    val tier = if (pin) CacheTier.PINNED else existing
                    _slotStates.update { it + (item.key to tier) }
                    count++
                    return@forEach
                }
                val bytes = httpClient.fetchBytes(node, item.path).getOrNull()
                if (bytes != null) {
                    diskCache.put(item.key, bytes, pinned = pin)
                    _slotStates.update {
                        it + (item.key to if (pin) CacheTier.PINNED else CacheTier.TEMP_CACHED)
                    }
                    count++
                } else {
                    _slotStates.update { it + (item.key to CacheTier.NONE) }
                }
            }
            _cacheSummary.value = diskCache.summary()
            count
        }
    }

    override suspend fun togglePin(node: MeshNode, item: FileItem): CacheTier =
        withContext(Dispatchers.IO) {
            if (node.isLocal) return@withContext CacheTier.NONE
            val cur = diskCache.tierFor(item.key)
            val next = when (cur) {
                CacheTier.PINNED -> {
                    diskCache.setPinned(item.key, false)
                    CacheTier.TEMP_CACHED
                }
                CacheTier.TEMP_CACHED -> {
                    diskCache.setPinned(item.key, true)
                    CacheTier.PINNED
                }
                else -> {
                    val bytes = httpClient.fetchBytes(node, item.path).getOrNull()
                    if (bytes != null) {
                        diskCache.put(item.key, bytes, pinned = true)
                        CacheTier.PINNED
                    } else CacheTier.NONE
                }
            }
            _slotStates.update { it + (item.key to next) }
            _cacheSummary.value = diskCache.summary()
            next
        }

    override suspend fun unpinFolder(folder: PinnedFolder) {
        val next = _pinnedFolders.value.filterNot {
            it.nodeId == folder.nodeId && it.path == folder.path
        }
        _pinnedFolders.value = next
        prefs.savePinnedFolders(next)
    }

    override suspend fun refreshPinnedFolder(node: MeshNode, folder: PinnedFolder) {
        val entries = httpClient.list(node, folder.path, includeHidden = false).getOrNull() ?: return
        preloadFolder(node, folder.path, entries)
    }

    override suspend fun cancelPreload() {
        preloadJob?.cancel()
        _preloadState.update { it.copy(active = false, cancelled = true) }
    }

    override suspend fun clearTemp() {
        diskCache.clearTemp()
        _slotStates.update { map -> map.filterValues { it == CacheTier.PINNED } }
        _cacheSummary.value = diskCache.summary()
    }

    override suspend fun clearAll() {
        diskCache.clearAll()
        _slotStates.value = emptyMap()
        _pinnedFolders.value = emptyList()
        prefs.savePinnedFolders(emptyList())
        _cacheSummary.value = diskCache.summary()
    }

    override suspend fun setLimitBytes(limitBytes: Long) {
        diskCache.setLimit(limitBytes)
        _cacheSummary.value = diskCache.summary()
    }

    override fun cachedFileFor(key: String): File? = diskCache.getFile(key)
    override fun tierFor(key: String): CacheTier = diskCache.tierFor(key)
}

class RealServerController(
    private val context: Context,
    private val settingsFlow: StateFlow<AppSettings>,
    private val updateSettings: ((AppSettings) -> AppSettings) -> Unit,
    private val isServerRunning: () -> Boolean,
) : ServerController {
    private val initial = settingsFlow.value
    private val _status = MutableStateFlow(
        ServerStatus(
            running = isServerRunning(),
            port = initial.serverPort,
            advertisedHost = TailscaleAddress.advertisedHost(initial),
            authToken = initial.serverToken,
            usingRustNative = MeshFilesNativeBridge.isNativeLoaded,
        )
    )
    override val status: StateFlow<ServerStatus> = _status.asStateFlow()

    override fun start() {
        updateSettings { it.copy(serverEnabled = true) }
        val s = settingsFlow.value
        MeshServerService.start(context)
        _status.update {
            it.copy(
                running = isServerRunning(),
                port = s.serverPort,
                authToken = s.serverToken,
                advertisedHost = TailscaleAddress.advertisedHost(s),
                lastError = null,
            )
        }
    }

    override fun stop() {
        updateSettings { it.copy(serverEnabled = false) }
        MeshServerService.stop(context)
        _status.update { it.copy(running = false, uptimeSecs = 0L) }
    }

    override fun regenerateToken(): String {
        val newToken = PreferencesStore.generateToken()
        updateSettings { it.copy(serverToken = newToken) }
        _status.update { it.copy(authToken = newToken) }
        return newToken
    }

    override fun updateStatusFromService(
        running: Boolean,
        uptimeSecs: Long,
        usingRust: Boolean,
        error: String?,
    ) {
        _status.update {
            it.copy(running = running, uptimeSecs = uptimeSecs, usingRustNative = usingRust, lastError = error)
        }
    }
}
