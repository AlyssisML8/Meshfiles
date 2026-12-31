package com.alyssis.meshfiles.service

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Environment
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.webkit.MimeTypeMap
import com.alyssis.meshfiles.BuildConfig
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.shizuku.IShizukuFileService
import com.alyssis.meshfiles.shizuku.ShizukuFileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import rikka.shizuku.Shizuku
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

sealed interface ShizukuState {
    data object NotInstalled : ShizukuState
    data object NotRunning : ShizukuState
    data object NeedsPermission : ShizukuState
    data object Connecting : ShizukuState
    data object Ready : ShizukuState
    data class Error(val message: String) : ShizukuState
}

object ShizukuConnector {
    private const val SHIZUKU_PKG = "moe.shizuku.privileged.api"
    private const val REQ_CODE = 4410

    private val _state = MutableStateFlow<ShizukuState>(ShizukuState.NotInstalled)
    val state: StateFlow<ShizukuState> = _state.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var service: IShizukuFileService? = null
    @Volatile private var initialized = false

    private data class CachedSize(val bytes: Long, val atMs: Long)
    private val dirSizeCache = ConcurrentHashMap<String, CachedSize>()
    private const val DIR_SIZE_TTL_MS = 60_000L

    val isReady: Boolean get() = service != null

    fun clearSizeCache() = dirSizeCache.clear()

    fun dirSize(vpath: String): Long? {
        val svc = service ?: return null
        val clean = vpath.trim('/')
        val hit = dirSizeCache[clean]
        if (hit != null && System.currentTimeMillis() - hit.atMs < DIR_SIZE_TTL_MS) {
            return hit.bytes
        }
        val bytes = runCatching { svc.dirSize(toAbsPath(clean)) }.getOrNull() ?: return null
        if (bytes < 0L) return null
        dirSizeCache[clean] = CachedSize(bytes, System.currentTimeMillis())
        return bytes
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = IShizukuFileService.Stub.asInterface(binder)
            _state.value = ShizukuState.Ready
        }
        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            dirSizeCache.clear()
            _state.value = ShizukuState.NotRunning
        }
    }

    private val onBinderReceived = Shizuku.OnBinderReceivedListener { refresh() }
    private val onBinderDead = Shizuku.OnBinderDeadListener {
        service = null
        dirSizeCache.clear()
        _state.value = if (isInstalled()) ShizukuState.NotRunning else ShizukuState.NotInstalled
    }
    private val onPermResult = Shizuku.OnRequestPermissionResultListener { code, res ->
        if (code == REQ_CODE) {
            if (res == PackageManager.PERMISSION_GRANTED) bind() else _state.value = ShizukuState.NeedsPermission
        }
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        if (!initialized) {
            initialized = true
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
                Shizuku.addBinderDeadListener(onBinderDead)
                Shizuku.addRequestPermissionResultListener(onPermResult)
            }
        }
        refresh()
    }

    fun isInstalled(): Boolean = appContext?.let {
        runCatching { it.packageManager.getPackageInfo(SHIZUKU_PKG, 0); true }.getOrDefault(false)
    } ?: false

    fun refresh() {
        if (!isInstalled()) { _state.value = ShizukuState.NotInstalled; return }
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            service = null; _state.value = ShizukuState.NotRunning; return
        }
        if (service != null) { _state.value = ShizukuState.Ready; return }
        val ok = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (ok) bind() else _state.value = ShizukuState.NeedsPermission
    }

    fun requestPermission() {
        if (!isInstalled()) { _state.value = ShizukuState.NotInstalled; return }
        if (!runCatching { Shizuku.pingBinder() }.getOrDefault(false)) {
            _state.value = ShizukuState.NotRunning; return
        }
        val ok = runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        if (ok) bind() else runCatching { Shizuku.requestPermission(REQ_CODE) }
            .onFailure { _state.value = ShizukuState.Error(it.message ?: "Request failed") }
    }

    private fun bind() {
        val ctx = appContext ?: return
        if (service != null) { _state.value = ShizukuState.Ready; return }
        _state.value = ShizukuState.Connecting
        runCatching {
            val args = Shizuku.UserServiceArgs(ComponentName(ctx.packageName, ShizukuFileService::class.java.name))
                .daemon(false)
                .processNameSuffix("files")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)
            Shizuku.bindUserService(args, connection)
        }.onFailure { _state.value = ShizukuState.Error(it.message ?: "Bind failed") }
    }

    fun isRestrictedPath(vpath: String): Boolean {
        val clean = vpath.trim('/')
        return clean == "internal/Android/data" || clean.startsWith("internal/Android/data/") ||
            clean == "internal/Android/obb" || clean.startsWith("internal/Android/obb/")
    }

    fun toAbsPath(vpath: String): String {
        val base = Environment.getExternalStorageDirectory()?.absolutePath?.trimEnd('/') ?: "/storage/emulated/0"
        val rel = vpath.trim('/').removePrefix("internal/").removePrefix("internal").trimStart('/')
        return if (rel.isEmpty()) base else "$base/$rel"
    }

    fun listDir(node: MeshNode, vpath: String, includeHidden: Boolean): Result<List<FileItem>> = runCatching {
        val svc = service ?: error("Shizuku service not connected")
        val clean = vpath.trim('/')
        val arr = JSONArray(svc.listDir(toAbsPath(clean), includeHidden))
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.getString("name")
                val isDir = o.optBoolean("isDir", false)
                val ext = name.substringAfterLast('.', "").lowercase()
                val mime = if (isDir) "inode/directory"
                else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
                add(
                    FileItem(
                        nodeId = node.id,
                        nodeAlias = node.alias,
                        name = name,
                        path = "$clean/$name",
                        isDirectory = isDir,
                        sizeBytes = if (isDir) 0L else o.optLong("size", 0L),
                        sizeKnown = !isDir,
                        modifiedEpochMs = o.optLong("mtimeMs", 0L),
                        mimeType = mime,
                        category = if (isDir) MediaCategory.Other else MediaCategory.fromName(name, mime),
                        isHidden = o.optBoolean("hidden", name.startsWith('.')),
                        isLocal = true,
                    ),
                )
            }
        }
    }

    fun mkdir(parentVPath: String, name: String): Result<Unit> = runCatching {
        val svc = service ?: error("Shizuku not connected")
        check(svc.mkdir("${toAbsPath(parentVPath)}/$name")) { "Shizuku mkdir failed" }
        dirSizeCache.clear()
    }

    fun rename(fromVPath: String, toVPath: String): Result<Unit> = runCatching {
        val svc = service ?: error("Shizuku not connected")
        check(svc.rename(toAbsPath(fromVPath), toAbsPath(toVPath))) { "Shizuku rename failed" }
        dirSizeCache.clear()
    }

    fun copy(fromVPath: String, destDirVPath: String): Result<Unit> = runCatching {
        val svc = service ?: error("Shizuku not connected")
        val name = fromVPath.trim('/').substringAfterLast('/')
        check(svc.copy(toAbsPath(fromVPath), "${toAbsPath(destDirVPath)}/$name")) { "Shizuku copy failed" }
        dirSizeCache.clear()
    }

    fun move(fromVPath: String, destDirVPath: String): Result<Unit> = runCatching {
        val svc = service ?: error("Shizuku not connected")
        val name = fromVPath.trim('/').substringAfterLast('/')
        check(svc.rename(toAbsPath(fromVPath), "${toAbsPath(destDirVPath)}/$name")) { "Shizuku move failed" }
        dirSizeCache.clear()
    }

    fun delete(vpath: String): Result<Unit> = runCatching {
        val svc = service ?: error("Shizuku not connected")
        check(svc.deletePath(toAbsPath(vpath))) { "Shizuku delete failed" }
        dirSizeCache.clear()
    }

    fun cachedFileIfPresent(item: FileItem): File? {
        val ctx = appContext ?: return null
        val f = stageTarget(ctx, item)
        return f.takeIf { it.isFile && it.length() == item.sizeBytes }
    }

    fun stageToCache(item: FileItem): Result<File> = runCatching {
        val ctx = appContext ?: error("Shizuku uninitialized")
        val svc = service ?: error("Shizuku not connected")
        val dst = stageTarget(ctx, item)
        if (dst.isFile && dst.length() == item.sizeBytes) return@runCatching dst
        val (readFd, writeFd) = ParcelFileDescriptor.createPipe()
        var remoteOk = false
        val worker = thread(name = "shizuku-pipe") {
            remoteOk = runCatching { svc.copyToFd(toAbsPath(item.path), writeFd) }.getOrDefault(false)
            runCatching { writeFd.close() }
        }
        ParcelFileDescriptor.AutoCloseInputStream(readFd).use { input ->
            dst.outputStream().buffered(64 * 1024).use { input.copyTo(it, 64 * 1024) }
        }
        worker.join()
        check(remoteOk) { "Shizuku read failed" }
        dst
    }

    private fun stageTarget(ctx: Context, item: FileItem): File {
        val dir = File(ctx.cacheDir, "shizuku_stage").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256")
            .digest("${item.path}|${item.sizeBytes}|${item.modifiedEpochMs}".toByteArray())
            .joinToString("") { "%02x".format(it) }.take(16)
        val safeName = item.name.substringAfterLast('/').ifBlank { "file" }
        return File(dir, "${key}_$safeName")
    }
}
