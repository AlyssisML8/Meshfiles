package com.example.data.rust

import java.io.File

/**
 * Android-free, single-pass traversal behind the local search index. Each folder is read once;
 * its child count falls out of that same read and is kept in [FolderCounts], so browsing can
 * show it later without reading the folder again.
 */
object LocalTreeIndex {

    class Node(
        val virtualPath: String,
        val absolutePath: String,
        val entry: LocalDirectoryLister.RawEntry,
    )

    class Tree(val nodes: List<Node>, val counts: FolderCounts)

    private class Pending(val dir: File, val virtualPath: String, val modifiedEpochMs: Long)

    /**
     * Breadth-first walk of [roots] (virtual root id to canonical folder), capped at [maxEntries]
     * nodes. A count is recorded only for folders that were read completely. Folders that are
     * unreadable, still queued when the cap is hit, or named `Android` (never descended) get none.
     * [read] must include hidden entries, because counts include them.
     */
    fun walk(
        roots: List<Pair<String, File>>,
        maxEntries: Int,
        useNio: Boolean,
        read: (File) -> List<LocalDirectoryLister.RawEntry>? = {
            LocalDirectoryLister.read(it, includeHidden = true, useNio = useNio)
        },
    ): Tree {
        val nodes = ArrayList<Node>()
        val stamps = HashMap<String, FolderCounts.Stamp>()
        for ((rootId, rootDir) in roots) {
            val queue = ArrayDeque<Pending>()
            // The mtime is always taken BEFORE the folder is read: a change during the read
            // then shows up as a mismatch later instead of being trusted.
            queue.add(Pending(rootDir, rootId, LocalDirectoryLister.modifiedMs(rootDir, useNio)))
            while (queue.isNotEmpty() && nodes.size < maxEntries) {
                val pending = queue.removeFirst()
                val children = read(pending.dir) ?: continue
                // The whole folder was read, so this is exact even if the cap stops the loop below.
                stamps[pending.dir.absolutePath] = FolderCounts.Stamp(
                    pending.modifiedEpochMs,
                    visibleCount = children.count { !it.name.startsWith('.') },
                    totalCount = children.size,
                )
                for (child in children) {
                    if (nodes.size >= maxEntries) break
                    val file = File(pending.dir, child.name)
                    val virtualPath = "${pending.virtualPath}/${child.name}"
                    nodes.add(Node(virtualPath, file.absolutePath, child))
                    if (child.isDirectory && !child.name.equals("Android", ignoreCase = true)) {
                        queue.add(Pending(file, virtualPath, child.modifiedEpochMs))
                    }
                }
            }
        }
        return Tree(nodes, FolderCounts(stamps))
    }
}

/** Read-only `absolute folder path -> (folder mtime, visible and total child counts)`. */
class FolderCounts(private val stamps: Map<String, Stamp> = emptyMap()) {

    class Stamp(val modifiedEpochMs: Long, val visibleCount: Int, val totalCount: Int)

    /** The stored count, only if the folder's mtime still equals the one seen when counting. */
    fun lookup(absolutePath: String, modifiedEpochMs: Long, includeHidden: Boolean = true): Int? =
        stamps[absolutePath]
            ?.takeIf { modifiedEpochMs != 0L && it.modifiedEpochMs == modifiedEpochMs }
            ?.let { if (includeHidden) it.totalCount else it.visibleCount }
}

internal class LocalIndexAccessTracker {
    private var indexedWithFullAccess: Boolean? = null

    @Synchronized
    fun indexBuilt(withFullAccess: Boolean) {
        indexedWithFullAccess = withFullAccess
    }

    fun reindexIfAccessGranted(
        accessGranted: Boolean,
        invalidate: () -> Unit,
        reindex: () -> Unit,
    ): Boolean {
        if (!accessGranted || synchronized(this) { indexedWithFullAccess != false }) return false
        invalidate()
        reindex()
        return true
    }
}
