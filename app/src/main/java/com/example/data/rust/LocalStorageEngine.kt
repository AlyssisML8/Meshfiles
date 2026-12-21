package com.example.data.rust

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.webkit.MimeTypeMap
import android.util.Log
import com.example.BuildConfig
import com.example.data.contracts.CacheTier
import com.example.data.contracts.FileItem
import com.example.data.contracts.HighlightRange
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.SearchHitItem
import com.example.data.contracts.SearchMode
import com.example.data.contracts.SearchRequest
import com.example.data.contracts.SearchScope
import com.example.data.contracts.SharedRootConfig
import java.io.File
import java.util.regex.Pattern

/**
 * Direct local filesystem access for the local device (zero loopback HTTP,
 * never tagged as remote or cached).
 */
class LocalStorageEngine(
    private val context: Context,
    private val rootsProvider: () -> List<SharedRootConfig>,
) {
    @Volatile
    private var cachedIndex: List<FileItem> = emptyList()

    /** Folder child counts collected by the last [rebuildIndex]; replaced as a whole, never mutated. */
    @Volatile
    private var folderCounts = FolderCounts()

    private val indexAccessTracker = LocalIndexAccessTracker()

    /** `java.nio.file` (one stat per entry) exists from API 26; older phones use the lean fallback. */
    private val useNio = Build.VERSION.SDK_INT >= 26

    /** The indexed count while [dir] is unchanged since indexing, otherwise a bare `readdir`. */
    private fun folderCount(dir: File, modifiedEpochMs: Long, includeHidden: Boolean): Int? =
        folderCounts.lookup(dir.absolutePath, modifiedEpochMs, includeHidden)
            ?: LocalDirectoryLister.countChildren(dir, useNio, includeHidden)

    fun storageStats(): Pair<Long, Long> {
        val dir = Environment.getExternalStorageDirectory() ?: context.filesDir
        return runCatching {
            val stat = StatFs(dir.absolutePath)
            val total = stat.totalBytes
            val avail = stat.availableBytes
            (total - avail).coerceAtLeast(0L) to total
        }.getOrDefault(0L to 0L)
    }

    fun resolveLocalFile(virtualPath: String): File? {
        val clean = sanitize(virtualPath) ?: return null
        if (clean.isEmpty()) return null
        val slash = clean.indexOf('/')
        val rootId = if (slash == -1) clean else clean.substring(0, slash)
        val rel = if (slash == -1) "" else clean.substring(slash + 1)
        val root = rootsProvider().firstOrNull { it.id == rootId && it.enabled } ?: return null
        val rootFile = File(root.path).canonicalFile
        val target = if (rel.isEmpty()) rootFile else File(rootFile, rel).canonicalFile
        val rootPath = rootFile.path
        val targetPath = target.path
        if (targetPath != rootPath && !targetPath.startsWith("$rootPath${File.separator}")) {
            return null
        }
        return target
    }

    /**
     * Lists one folder with a single filesystem pass (see [LocalDirectoryLister]).
     * With [withChildCounts] = false (browse UI) folders come back with `childCount = null` and the
     * caller fills them afterwards via [countFolderChildren]; the fallback HTTP server keeps `true`
     * so peers still receive counts.
     */
    fun list(
        nodeId: String,
        nodeAlias: String,
        virtualPath: String,
        includeHidden: Boolean,
        withChildCounts: Boolean = true,
    ): Result<List<FileItem>> {
        val started = System.nanoTime()
        val result = runCatching {
            val clean = virtualPath.trim().trim('/')
            if (clean.isEmpty()) {
                return@runCatching rootsProvider().filter { it.enabled }.map { r ->
                    val dir = File(r.path)
                    val modified = LocalDirectoryLister.modifiedMs(dir, useNio)
                    FileItem(
                        nodeId = nodeId,
                        nodeAlias = nodeAlias,
                        name = r.label,
                        path = r.id,
                        isDirectory = true,
                        sizeBytes = 0L,
                        modifiedEpochMs = modified,
                        mimeType = "inode/directory",
                        category = MediaCategory.Other,
                        isHidden = false,
                        isLocal = true,
                        childCount = if (withChildCounts) folderCount(dir, modified, includeHidden) else null,
                        cacheTier = CacheTier.NONE,
                        absoluteLocalPath = dir.absolutePath,
                    )
                }
            }

            val dir = resolveLocalFile(clean) ?: error("Invalid or restricted path: $clean")
            // Only on failure do we pay extra stats, to explain *why* the folder could not be read.
            val raw = LocalDirectoryLister.read(dir, includeHidden, useNio) ?: error(
                when {
                    !dir.exists() -> "Folder not found: $clean"
                    !dir.isDirectory -> "Not a folder: $clean"
                    else -> "Cannot read folder: $clean"
                },
            )
            val base = dir.path
            raw.sortedWith(LocalDirectoryLister.folderFirstByName).map { e ->
                val absolute = "$base${File.separator}${e.name}"
                val mime = if (e.isDirectory) "inode/directory" else guessMime(e.name)
                FileItem(
                    nodeId = nodeId,
                    nodeAlias = nodeAlias,
                    name = e.name,
                    path = "$clean/${e.name}",
                    isDirectory = e.isDirectory,
                    sizeBytes = e.sizeBytes,
                    modifiedEpochMs = e.modifiedEpochMs,
                    mimeType = mime,
                    category = if (e.isDirectory) MediaCategory.Other else MediaCategory.fromName(e.name, mime),
                    isHidden = e.name.startsWith('.'),
                    isLocal = true,
                    childCount = if (e.isDirectory && withChildCounts) {
                        folderCount(File(absolute), e.modifiedEpochMs, includeHidden)
                    } else {
                        null
                    },
                    cacheTier = CacheTier.NONE,
                    absoluteLocalPath = absolute,
                )
            }
        }
        if (BuildConfig.DEBUG) {
            Log.d("MeshFilesBrowse", "local list ${(System.nanoTime() - started) / 1_000_000} ms path=$virtualPath")
        }
        return result
    }

    /**
     * Child counts for folders that were listed without one, as `item.key -> count`.
     * Indexed folders that have not changed cost nothing; the rest take a bare `readdir`
     * (no per-entry stat). Callers batch this off the main thread.
     */
    fun countFolderChildren(items: List<FileItem>, includeHidden: Boolean): Map<String, Int> {
        val out = HashMap<String, Int>()
        for (item in items) {
            if (!item.isDirectory || item.childCount != null) continue
            val path = item.absoluteLocalPath ?: continue
            folderCount(File(path), item.modifiedEpochMs, includeHidden)?.let { out[item.key] = it }
        }
        return out
    }

    fun createFolder(nodeId: String, nodeAlias: String, parentPath: String, folderName: String): Result<FileItem> =
        runCatching {
            val safeName = folderName.trim()
            require(safeName.isNotEmpty() && !safeName.contains('/') && !safeName.contains("..")) {
                "Invalid folder name"
            }
            val cleanParent = parentPath.trim().trim('/')
            val parent = resolveLocalFile(cleanParent) ?: error("Cannot create folder at root")
            val target = File(parent, safeName)
            if (!target.exists() && !target.mkdirs()) error("Unable to create folder")
            toFileItem(nodeId, nodeAlias, target, "$cleanParent/$safeName", safeName.startsWith('.'))
        }

    fun rename(nodeId: String, nodeAlias: String, item: FileItem, newName: String): Result<FileItem> =
        runCatching {
            val safeName = newName.trim()
            require(safeName.isNotEmpty() && !safeName.contains('/') && !safeName.contains("..")) {
                "Invalid name"
            }
            val src = resolveLocalFile(item.path) ?: error("Invalid path")
            val dst = File(src.parentFile ?: error("Missing parent"), safeName)
            if (!src.renameTo(dst)) error("Rename failed")
            val parentVirtual = item.path.substringBeforeLast('/', "")
            val nextVirtual = if (parentVirtual.isEmpty()) safeName else "$parentVirtual/$safeName"
            toFileItem(nodeId, nodeAlias, dst, nextVirtual, safeName.startsWith('.'))
        }

    fun copy(items: List<FileItem>, destinationVirtual: String): Result<Int> = runCatching {
        val destination = resolveLocalFile(destinationVirtual)
            ?: error("Invalid destination")
        require(destination.isDirectory) { "Destination is not a folder" }
        var copied = 0
        items.forEach { item ->
            val src = resolveLocalFile(item.path) ?: error("Invalid source path: ${item.path}")
            val dst = File(destination, src.name)
            if (src.isDirectory) {
                require(!dst.canonicalPath.startsWith(src.canonicalPath + File.separator)) { "Cannot copy folder into itself" }
                src.copyRecursively(dst, overwrite = false)
            } else {
                src.copyTo(dst, overwrite = false)
            }
            copied++
        }
        copied
    }

    fun move(items: List<FileItem>, destinationVirtual: String): Result<Int> = runCatching {
        val destination = resolveLocalFile(destinationVirtual)
            ?: error("Invalid destination")
        require(destination.isDirectory) { "Destination is not a folder" }
        var moved = 0
        items.forEach { item ->
            val src = resolveLocalFile(item.path) ?: error("Invalid source path: ${item.path}")
            val dst = File(destination, src.name)
            require(
                dst.canonicalPath != src.canonicalPath &&
                    !(src.isDirectory && dst.canonicalPath.startsWith(src.canonicalPath + File.separator))
            ) { "Cannot move an item into itself" }
            require(!dst.exists()) { "An item with that name already exists" }
            if (!src.renameTo(dst)) error("Could not move ${item.name}")
            moved++
        }
        moved
    }

    fun delete(items: List<FileItem>): Result<Unit> = runCatching {
        items.forEach { item ->
            val file = resolveLocalFile(item.path) ?: return@forEach
            if (file.isDirectory) file.deleteRecursively() else file.delete()
        }
    }

    @Synchronized
    fun rebuildIndex(nodeId: String, nodeAlias: String, maxEntries: Int = 25000): Int {
        val fullStorageAccess = StorageAccess.isGranted(context)
        val roots = rootsProvider().filter { it.enabled }.mapNotNull { root ->
            runCatching { root.id to File(root.path).canonicalFile }.getOrNull()
        }
        val tree = LocalTreeIndex.walk(roots, maxEntries, useNio)
        folderCounts = tree.counts
        cachedIndex = tree.nodes.map { node ->
            val e = node.entry
            val mime = if (e.isDirectory) "inode/directory" else guessMime(e.name)
            FileItem(
                nodeId = nodeId,
                nodeAlias = nodeAlias,
                name = e.name,
                path = node.virtualPath,
                isDirectory = e.isDirectory,
                sizeBytes = e.sizeBytes,
                modifiedEpochMs = e.modifiedEpochMs,
                mimeType = mime,
                category = if (e.isDirectory) MediaCategory.Other else MediaCategory.fromName(e.name, mime),
                isHidden = e.name.startsWith('.'),
                isLocal = true,
                // null (shown as "Folder") for folders the traversal never read.
                childCount = if (e.isDirectory) {
                    tree.counts.lookup(node.absolutePath, e.modifiedEpochMs, includeHidden = true)
                } else {
                    null
                },
                cacheTier = CacheTier.NONE,
                absoluteLocalPath = node.absolutePath,
            )
        }
        indexAccessTracker.indexBuilt(fullStorageAccess)
        return tree.nodes.size
    }

    @Synchronized
    fun reindexAfterStorageAccessGranted(nodeId: String, nodeAlias: String): Boolean =
        indexAccessTracker.reindexIfAccessGranted(
            accessGranted = StorageAccess.isGranted(context),
            invalidate = {
                cachedIndex = emptyList()
                folderCounts = FolderCounts()
            },
            reindex = { rebuildIndex(nodeId, nodeAlias) },
        )

    fun indexCount(): Int = cachedIndex.size

    fun search(
        nodeId: String,
        nodeAlias: String,
        request: SearchRequest,
        activeFolder: String,
    ): Pair<List<SearchHitItem>, String?> {
        if (cachedIndex.isEmpty()) {
            rebuildIndex(nodeId, nodeAlias)
        }
        val q = request.query.trim()
        val compiledRegex = if (request.mode == SearchMode.REGEX && q.isNotEmpty()) {
            try {
                val flags = if (request.caseSensitive) 0 else Pattern.CASE_INSENSITIVE
                Pattern.compile(q, flags)
            } catch (e: Exception) {
                return emptyList<SearchHitItem>() to (e.message ?: "Invalid regex")
            }
        } else {
            null
        }

        val folderPrefix = if (request.scope == SearchScope.FOLDER) activeFolder.trim('/') else ""
        val hits = mutableListOf<SearchHitItem>()

        for (item in cachedIndex) {
            if (!request.includeHidden && item.isHidden) continue
            if (request.category != null && (item.isDirectory || item.category != request.category)) continue
            if (folderPrefix.isNotEmpty() &&
                item.path != folderPrefix &&
                !item.path.startsWith("$folderPrefix/")
            ) {
                continue
            }
            val resultItem = if (item.isDirectory) {
                item.copy(
                    childCount = item.absoluteLocalPath?.let {
                        folderCounts.lookup(it, item.modifiedEpochMs, request.includeHidden)
                    },
                )
            } else {
                item
            }
            if (q.isEmpty()) {
                hits.add(SearchHitItem(resultItem, 0, emptyList()))
                continue
            }
            val match = matchName(item.name, q, request.mode, request.caseSensitive, compiledRegex)
            if (match != null) {
                hits.add(SearchHitItem(resultItem, match.first, match.second))
            }
        }
        return hits.sortedByDescending { it.score }.take(200) to null
    }

    private fun toFileItem(nodeId: String, nodeAlias: String, file: File, vPath: String, hidden: Boolean): FileItem {
        val isDir = file.isDirectory
        val mime = if (isDir) "inode/directory" else guessMime(file.name)
        return FileItem(
            nodeId = nodeId,
            nodeAlias = nodeAlias,
            name = file.name,
            path = vPath,
            isDirectory = isDir,
            sizeBytes = if (isDir) 0L else file.length(),
            modifiedEpochMs = file.lastModified(),
            mimeType = mime,
            category = MediaCategory.fromName(file.name, mime),
            isHidden = hidden,
            isLocal = true,
            childCount = if (isDir) file.listFiles()?.size else null,
            cacheTier = CacheTier.NONE,
            absoluteLocalPath = file.absolutePath,
        )
    }

    companion object {
        fun sanitize(raw: String): String? {
            if (raw.contains('\u0000') || raw.contains('\\')) return null
            val trimmed = raw.trim().trimStart('/')
            if (trimmed.isEmpty()) return ""
            val parts = trimmed.split('/')
            val out = mutableListOf<String>()
            for (seg in parts) {
                if (seg.isEmpty() || seg == ".") continue
                if (seg == "..") return null
                out.add(seg)
            }
            return out.joinToString("/")
        }

        fun guessMime(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
        }

        fun matchName(
            name: String,
            query: String,
            mode: SearchMode,
            caseSensitive: Boolean,
            regex: Pattern?,
        ): Pair<Int, List<HighlightRange>>? {
            return when (mode) {
                SearchMode.LITERAL -> {
                    val hay = if (caseSensitive) name else name.lowercase()
                    val ndl = if (caseSensitive) query else query.lowercase()
                    val spans = mutableListOf<HighlightRange>()
                    var idx = hay.indexOf(ndl)
                    while (idx >= 0) {
                        spans.add(HighlightRange(idx, idx + ndl.length))
                        idx = hay.indexOf(ndl, idx + ndl.length)
                    }
                    if (spans.isEmpty()) null else (1000 - name.length.coerceAtMost(900)) to spans
                }
                SearchMode.REGEX -> {
                    val re = regex ?: return null
                    val m = re.matcher(name)
                    val spans = mutableListOf<HighlightRange>()
                    while (m.find()) {
                        if (m.end() > m.start()) spans.add(HighlightRange(m.start(), m.end()))
                    }
                    if (spans.isEmpty()) null else (900 - name.length.coerceAtMost(800)) to spans
                }
                SearchMode.FUZZY -> {
                    val hay = if (caseSensitive) name else name.lowercase()
                    val ndl = if (caseSensitive) query else query.lowercase()
                    var qi = 0
                    val indices = mutableListOf<Int>()
                    for (hi in hay.indices) {
                        if (qi < ndl.length && hay[hi] == ndl[qi]) {
                            indices.add(hi)
                            qi++
                        }
                    }
                    if (qi != ndl.length) return null
                    val spans = mutableListOf<HighlightRange>()
                    var start = indices[0]
                    var end = start + 1
                    for (i in 1 until indices.size) {
                        if (indices[i] == end) {
                            end++
                        } else {
                            spans.add(HighlightRange(start, end))
                            start = indices[i]
                            end = start + 1
                        }
                    }
                    spans.add(HighlightRange(start, end))
                    val contiguousBonus = (indices.size - spans.size) * 20
                    (600 + contiguousBonus - name.length.coerceAtMost(400)) to spans
                }
            }
        }
    }
}
