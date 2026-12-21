package com.example.data.rust

import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes

/**
 * Fast, Android-free directory reader for local browsing (plain `java.io` / `java.nio`,
 * never SAF or `DocumentFile`; works for any path `MANAGE_EXTERNAL_STORAGE` can reach).
 *
 * Why it is fast on eMMC storage:
 *  - hidden entries are dropped by *name* before any filesystem call is made for them;
 *  - on API 26+ each remaining entry costs exactly ONE `stat` (type + size + mtime together),
 *    versus three separate calls (`isDirectory`, `length`, `lastModified`) with `java.io.File`;
 *  - no per-folder child counting (that was a full extra `readdir` for every subfolder);
 *    callers fill counts lazily with [countChildren] after the list is already on screen;
 *  - no hashing, no MIME sniffing, no content reads.
 */
object LocalDirectoryLister {

    class RawEntry(
        val name: String,
        val isDirectory: Boolean,
        val sizeBytes: Long,
        val modifiedEpochMs: Long,
    ) {
        /** Computed once so sorting never re-lowercases names per comparison. */
        val sortKey: String = name.lowercase()
    }

    /** Folders first, then case-insensitive name. */
    val folderFirstByName: Comparator<RawEntry> = Comparator { a, b ->
        if (a.isDirectory != b.isDirectory) {
            if (a.isDirectory) -1 else 1
        } else {
            a.sortKey.compareTo(b.sortKey)
        }
    }

    /**
     * Reads [dir]'s immediate children, or `null` if it cannot be read (missing / permission).
     * [useNio] must be `Build.VERSION.SDK_INT >= 26` on Android (`java.nio.file` is absent below).
     */
    fun read(dir: File, includeHidden: Boolean, useNio: Boolean): List<RawEntry>? =
        if (useNio) readNio(dir, includeHidden) else readLegacy(dir, includeHidden)

    /** Mtime read the same way [read] reads it, so the two values compare equal. 0 if unreadable. */
    fun modifiedMs(file: File, useNio: Boolean): Long =
        if (useNio) {
            try {
                Files.getLastModifiedTime(file.toPath()).toMillis()
            } catch (_: IOException) {
                0L
            } catch (_: SecurityException) {
                0L
            }
        } else {
            file.lastModified()
        }

    /** Immediate child count via a bare `readdir` (no per-entry stat). `null` if unreadable. */
    fun countChildren(dir: File, useNio: Boolean, includeHidden: Boolean = true): Int? =
        if (useNio) {
            try {
                Files.newDirectoryStream(dir.toPath()).use { stream ->
                    var n = 0
                    for (path in stream) {
                        if (includeHidden || path.fileName?.toString()?.startsWith('.') != true) n++
                    }
                    n
                }
            } catch (_: IOException) {
                null
            } catch (_: DirectoryIteratorException) {
                null
            } catch (_: SecurityException) {
                null
            }
        } else {
            dir.list()?.count { includeHidden || !it.startsWith('.') }
        }

    private fun readNio(dir: File, includeHidden: Boolean): List<RawEntry>? {
        val out = ArrayList<RawEntry>()
        try {
            Files.newDirectoryStream(dir.toPath()).use { stream ->
                for (path in stream) {
                    val name = path.fileName?.toString() ?: continue
                    if (!includeHidden && name.startsWith('.')) continue
                    val attrs = try {
                        Files.readAttributes(path, BasicFileAttributes::class.java)
                    } catch (_: IOException) {
                        null // e.g. a dangling symlink: still show it, as an empty file
                    }
                    out.add(
                        if (attrs == null) {
                            RawEntry(name, false, 0L, 0L)
                        } else {
                            val isDir = attrs.isDirectory
                            RawEntry(
                                name = name,
                                isDirectory = isDir,
                                sizeBytes = if (isDir) 0L else attrs.size(),
                                modifiedEpochMs = attrs.lastModifiedTime().toMillis(),
                            )
                        },
                    )
                }
            }
        } catch (_: IOException) {
            return null
        } catch (_: DirectoryIteratorException) {
            return null
        } catch (_: SecurityException) {
            return null
        }
        return out
    }

    /** API 24-25 fallback: still filters hidden by name first and skips `length()` for folders. */
    private fun readLegacy(dir: File, includeHidden: Boolean): List<RawEntry>? {
        val names = dir.list() ?: return null
        val out = ArrayList<RawEntry>(names.size)
        for (name in names) {
            if (!includeHidden && name.startsWith('.')) continue
            val file = File(dir, name)
            val isDir = file.isDirectory
            out.add(
                RawEntry(
                    name = name,
                    isDirectory = isDir,
                    sizeBytes = if (isDir) 0L else file.length(),
                    modifiedEpochMs = file.lastModified(),
                ),
            )
        }
        return out
    }
}
