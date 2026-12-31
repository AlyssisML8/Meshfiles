package com.alyssis.meshfiles.data.contracts

import kotlinx.coroutines.flow.StateFlow
import java.io.File

interface NodeDiscoveryEngine {
    val nodes: StateFlow<List<MeshNode>>
    suspend fun refreshAll()
    suspend fun testPeer(address: String, port: Int, authToken: String): Result<MeshNode>
    suspend fun upsertPeer(node: MeshNode)
    suspend fun removePeer(nodeId: String)
}

interface StorageEngine {
    suspend fun listDirectory(node: MeshNode, path: String, includeHidden: Boolean): Result<List<FileItem>>

    /**
     * Local folders are listed without item counts so the list paints immediately; this returns the
     * missing counts as `item.key -> count`. Remote listings already carry counts, so the default is empty.
     */
    suspend fun fillFolderCounts(
        node: MeshNode,
        items: List<FileItem>,
        includeHidden: Boolean,
    ): Map<String, Int> = emptyMap()

    /**
     * Fills unknown directory sizes (e.g. `Android/data` and `Android/obb` via Shizuku)
     * asynchronously as `item.key -> bytes` after the listing paints.
     */
    suspend fun fillFolderSizes(
        node: MeshNode,
        items: List<FileItem>,
    ): Map<String, Long> = emptyMap()
    suspend fun createFolder(node: MeshNode, parentPath: String, folderName: String): Result<FileItem>
    suspend fun renameEntry(node: MeshNode, item: FileItem, newName: String): Result<FileItem>
    suspend fun copyEntries(node: MeshNode, items: List<FileItem>, destination: String): Result<Int>
    suspend fun moveEntries(node: MeshNode, items: List<FileItem>, destination: String): Result<Int>
    suspend fun deleteEntries(node: MeshNode, items: List<FileItem>): Result<Unit>
    suspend fun saveToDownloads(node: MeshNode, items: List<FileItem>): Result<Int>
    fun resolveMediaUrl(node: MeshNode, item: FileItem): String
    fun resolveThumbnailUrl(node: MeshNode, item: FileItem): String
    fun resolveAuthHeaders(node: MeshNode): Map<String, String>
    suspend fun listArchive(node: MeshNode, archivePath: String, innerPath: String, includeHidden: Boolean): Result<List<FileItem>>
    suspend fun extractArchive(node: MeshNode, archivePath: String, destinationDir: String, innerPaths: List<String>? = null, stripPrefix: String? = null): Result<Int>
    suspend fun extractArchiveEntryLocal(node: MeshNode, archivePath: String, innerPath: String): Result<File>
    suspend fun compressToZip(node: MeshNode, items: List<FileItem>, destinationZip: String, excludePaths: List<String> = emptyList(), excludeRegex: String? = null, overwrite: Boolean = false): Result<FileItem>
    fun resolveArchiveMediaUrl(node: MeshNode, archivePath: String, innerPath: String): String
    suspend fun resolveArchiveMediaUrlAsync(
        node: MeshNode,
        archivePath: String,
        innerPath: String,
    ): Result<String> = runCatching { resolveArchiveMediaUrl(node, archivePath, innerPath) }
}

interface SearchEngine {
    suspend fun search(request: SearchRequest, activeNode: MeshNode?, activeFolder: String): SearchResultState
    suspend fun rebuildLocalIndex()
    suspend fun triggerRemoteIndexRebuild(node: MeshNode) {}
}

interface MediaPrefetcher {
    val cacheSummary: StateFlow<CacheSummary>
    val preloadState: StateFlow<PreloadState>
    val slotStates: StateFlow<Map<String, CacheTier>>
    val pinnedFolders: StateFlow<List<PinnedFolder>>

    suspend fun prefetchWindow(node: MeshNode, items: List<FileItem>, activeIndex: Int, radius: Int)
    suspend fun preloadFolder(node: MeshNode, folderPath: String, items: List<FileItem>)
    suspend fun preloadItems(node: MeshNode, items: List<FileItem>, pin: Boolean): Int
    suspend fun togglePin(node: MeshNode, item: FileItem): CacheTier
    suspend fun unpinFolder(folder: PinnedFolder)
    suspend fun refreshPinnedFolder(node: MeshNode, folder: PinnedFolder)
    suspend fun cancelPreload()
    suspend fun clearTemp()
    suspend fun clearAll()
    suspend fun setLimitBytes(limitBytes: Long)
    fun cachedFileFor(key: String): File?
    fun tierFor(key: String): CacheTier
}

interface ServerController {
    val status: StateFlow<ServerStatus>
    fun start()
    fun stop()
    fun regenerateToken(): String
    fun updateStatusFromService(running: Boolean, uptimeSecs: Long, usingRust: Boolean, error: String? = null)
}
