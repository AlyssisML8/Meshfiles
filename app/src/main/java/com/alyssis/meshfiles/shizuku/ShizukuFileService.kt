package com.alyssis.meshfiles.shizuku

import android.content.Context
import android.os.ParcelFileDescriptor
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
