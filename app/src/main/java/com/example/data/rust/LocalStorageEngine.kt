package com.example.data.rust

import android.content.Context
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

    fun list(nodeId: String, nodeAlias: String, virtualPath: String, includeHidden: Boolean): Result<List<FileItem>> {
        val started = System.nanoTime()
        val result = runCatching {
            val clean = virtualPath.trim().trim('/')
            if (clean.isEmpty()) {
                return@runCatching rootsProvider().filter { it.enabled }.map { r ->
                    val dir = File(r.path)
                    FileItem(
                        nodeId = nodeId,
                        nodeAlias = nodeAlias,
                        name = r.label,
                        path = r.id,
                        isDirectory = true,
                        sizeBytes = 0L,
                        modifiedEpochMs = dir.lastModified(),
                        mimeType = "inode/directory",
                        category = MediaCategory.Other,
                        isHidden = false,
                        isLocal = true,
                        childCount = dir.listFiles()?.size,
                        cacheTier = CacheTier.NONE,
                        absoluteLocalPath = dir.absolutePath,
                    )
                }
            }

            val dir = resolveLocalFile(clean) ?: error("Invalid or restricted path: $clean")
            if (!dir.exists()) error("Folder not found: $clean")
            if (!dir.isDirectory) error("Not a folder: $clean")

            val children = dir.listFiles().orEmpty()
            children.mapNotNull { file ->
                val hidden = file.name.startsWith('.')
                if (hidden && !includeHidden) return@mapNotNull null
                toFileItem(nodeId, nodeAlias, file, "$clean/${file.name}", hidden)
            }.sortedWith(compareBy<FileItem> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
        if (BuildConfig.DEBUG) {
            Log.d("MeshFilesBrowse", "local list ${(System.nanoTime() - started) / 1_000_000} ms path=$virtualPath")
        }
        return result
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

    fun rebuildIndex(nodeId: String, nodeAlias: String, maxEntries: Int = 25000): Int {
        val list = mutableListOf<FileItem>()
        for (root in rootsProvider().filter { it.enabled }) {
            val base = runCatching { File(root.path).canonicalFile }.getOrNull() ?: continue
            if (!base.exists() || !base.isDirectory) continue
            val stack = ArrayDeque<Pair<File, String>>()
            stack.add(base to root.id)
            while (stack.isNotEmpty() && list.size < maxEntries) {
                val (dir, vPath) = stack.removeFirst()
                val files = dir.listFiles() ?: continue
                for (f in files) {
                    if (list.size >= maxEntries) break
                    val childVPath = "$vPath/${f.name}"
                    val hidden = f.name.startsWith('.')
                    list.add(toFileItem(nodeId, nodeAlias, f, childVPath, hidden))
                    if (f.isDirectory && !f.name.equals("Android", ignoreCase = true)) {
                        stack.add(f to childVPath)
                    }
                }
            }
        }
        cachedIndex = list
        return list.size
    }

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
            if (q.isEmpty()) {
                hits.add(SearchHitItem(item, 0, emptyList()))
                continue
            }
            val match = matchName(item.name, q, request.mode, request.caseSensitive, compiledRegex)
            if (match != null) {
                hits.add(SearchHitItem(item, match.first, match.second))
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
