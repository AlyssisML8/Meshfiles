package com.alyssis.meshfiles.shizuku

import android.content.Context
import android.os.Build
import android.os.ParcelFileDescriptor
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.system.exitProcess

class ShizukuFileService() : IShizukuFileService.Stub() {
    @Suppress("UNUSED_PARAMETER")
    constructor(context: Context) : this()

    override fun destroy() = exitProcess(0)

    override fun listDir(absPath: String, includeHidden: Boolean): String {
        val arr = JSONArray()
        val children = File(absPath).listFiles() ?: return arr.toString()
        for (c in children) {
            val hidden = c.name.startsWith('.')
            if (!includeHidden && hidden) continue
            val isDir = c.isDirectory
            arr.put(
                JSONObject()
                    .put("name", c.name)
                    .put("isDir", isDir)
                    .put("size", if (isDir) 0L else c.length())
                    .put("mtimeMs", c.lastModified())
                    .put("hidden", hidden),
            )
        }
        return arr.toString()
    }

    override fun mkdir(absPath: String): Boolean = File(absPath).let { it.isDirectory || it.mkdirs() }

    override fun rename(fromAbs: String, toAbs: String): Boolean {
        val src = File(fromAbs)
        val dst = File(toAbs)
        return src.exists() && !dst.exists() && src.renameTo(dst)
    }

    override fun copy(fromAbs: String, toAbs: String): Boolean = runCatching {
        copyRec(File(fromAbs), File(toAbs))
        true
    }.getOrDefault(false)

    override fun deletePath(absPath: String): Boolean = File(absPath).let { it.exists() && it.deleteRecursively() }

    override fun copyToFd(srcAbs: String, dstFd: ParcelFileDescriptor): Boolean = runCatching {
        val src = File(srcAbs)
        if (!src.isFile) return@runCatching false
        ParcelFileDescriptor.AutoCloseOutputStream(dstFd).use { out ->
            src.inputStream().buffered(64 * 1024).use { it.copyTo(out, 64 * 1024) }
        }
        true
    }.getOrDefault(false)

    override fun copyFromFd(srcFd: ParcelFileDescriptor, dstAbs: String): Boolean = runCatching {
        val dst = File(dstAbs)
        dst.parentFile?.mkdirs()
        ParcelFileDescriptor.AutoCloseInputStream(srcFd).use { input ->
            dst.outputStream().buffered(64 * 1024).use { input.copyTo(it, 64 * 1024) }
        }
        true
    }.getOrDefault(false)

    override fun dirSize(absPath: String): Long {
        val root = File(absPath)
        if (!root.exists() || !root.isDirectory) return -1L
        val maxEntries = 100_000
        var visited = 0
        var total = 0L
        val stack = ArrayDeque<File>()
        val seen = HashSet<String>()
        runCatching { root.canonicalPath }.getOrNull()?.let { seen.add(it) }
        stack.add(root)
        while (stack.isNotEmpty() && visited < maxEntries) {
            val dir = stack.removeLast()
            val children = dir.listFiles() ?: continue
            for (c in children) {
                visited++
                if (visited >= maxEntries) break
                val isSymlink = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching { Files.isSymbolicLink(c.toPath()) }.getOrDefault(false)
                } else {
                    runCatching {
                        c.parentFile?.canonicalPath?.let { p -> c.canonicalPath != "$p/${c.name}" } == true
                    }.getOrDefault(false)
                }
                if (isSymlink) continue
                if (c.isDirectory) {
                    val canon = runCatching { c.canonicalPath }.getOrNull() ?: continue
                    if (seen.add(canon)) stack.add(c)
                } else {
                    total += c.length()
                }
            }
        }
        return total
    }

    private fun copyRec(src: File, dst: File) {
        if (src.isDirectory) {
            dst.mkdirs()
            src.listFiles()?.forEach { copyRec(it, File(dst, it.name)) }
        } else {
            dst.parentFile?.mkdirs()
            src.inputStream().buffered(64 * 1024).use { input ->
                dst.outputStream().buffered(64 * 1024).use { input.copyTo(it, 64 * 1024) }
            }
        }
    }
}
