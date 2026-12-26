package com.alyssis.meshfiles.data.rust

import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.alyssis.meshfiles.data.contracts.FileItem
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Persistent 320px video-frame thumbnail cache (presentation glue, not core
 * storage logic: names/sizes/mtimes come from the Rust listing, and frames
 * are extracted with Android platform APIs because Rust has no video decoder).
 *
 * Extraction order for local videos: MediaStore system thumbnail first
 * (`ContentResolver.loadThumbnail`, milliseconds when indexed), then
 * `MediaMetadataRetriever.getScaledFrameAtTime`. Remote videos go straight
 * to the retriever over the peer `/file` URL (Range reads only). Results are
 * JPEGs on disk keyed by node|path|size|mtime, deduped in flight per key,
 * concurrency-capped (3 local / 2 remote), LRU-trimmed to [MAX_BYTES].
 * Leaving composition cancels the awaiting caller; a cancelled extraction
 * writes nothing (no negative or partial entries beyond a temp file).
 */
class VideoThumbnailCache(
    private val context: Context,
    private val dir: File,
) {
    private val mutexes = ConcurrentHashMap<String, Mutex>()
    private val localPermits = Semaphore(3)
    private val remotePermits = Semaphore(2)

    init {
        dir.mkdirs()
    }

    /** Returns the cached thumbnail file for [item], extracting it once on miss. */
    suspend fun load(item: FileItem, url: String, headers: Map<String, String>): File? {
        if (url.isBlank() || item.isDirectory) return null
        val key = keyFor(item)
        val out = File(dir, "$key.jpg")
        if (out.isFile && out.length() > 0) {
            out.setLastModified(System.currentTimeMillis())
            return out
        }
        val mutex = mutexes.computeIfAbsent(key) { Mutex() }
        try {
            return mutex.withLock {
                if (out.isFile && out.length() > 0) {
                    out
                } else {
                    val permits = if (item.isLocal) localPermits else remotePermits
                    permits.withPermit {
                        withContext(Dispatchers.IO) { extractAndWrite(item, url, headers, out) }
                    }
                }
            }
        } finally {
            mutexes.remove(key, mutex)
        }
    }

    /** Extracts and caches embedded album art for audio files, or null if none. */
    suspend fun loadAudioArt(item: FileItem, url: String, headers: Map<String, String>): File? {
        if (url.isBlank() || item.isDirectory) return null
        val key = "${keyFor(item)}_aud"
        val out = File(dir, "$key.jpg")
        val emptyMarker = File(dir, "$key.none")
        if (out.isFile && out.length() > 0) {
            out.setLastModified(System.currentTimeMillis())
            return out
        }
        if (emptyMarker.isFile) return null
        val mutex = mutexes.computeIfAbsent(key) { Mutex() }
        try {
            return mutex.withLock {
                if (out.isFile && out.length() > 0) return@withLock out
                if (emptyMarker.isFile) return@withLock null
                val permits = if (item.isLocal) localPermits else remotePermits
                permits.withPermit {
                    withContext(Dispatchers.IO) {
                        val bmp = extractAudioArtBitmap(url, headers)
                        if (bmp == null) {
                            runCatching { emptyMarker.createNewFile() }
                            null
                        } else {
                            writeScaledBitmap(bmp, out)
                        }
                    }
                }
            }
        } finally {
            mutexes.remove(key, mutex)
        }
    }

    /** Renders and caches page 1 of a local PDF file (up to 64 MB). */
    suspend fun loadPdfThumb(item: FileItem, fileUriOrPath: String): File? {
        if (!item.isLocal || item.isDirectory || fileUriOrPath.isBlank() || item.sizeBytes > 64L * 1024 * 1024) {
            return null
        }
        val path = if (fileUriOrPath.startsWith("file:")) Uri.parse(fileUriOrPath).path else fileUriOrPath
        if (path.isNullOrBlank()) return null
        val key = "${keyFor(item)}_pdf"
        val out = File(dir, "$key.jpg")
        if (out.isFile && out.length() > 0) {
            out.setLastModified(System.currentTimeMillis())
            return out
        }
        val mutex = mutexes.computeIfAbsent(key) { Mutex() }
        try {
            return mutex.withLock {
                if (out.isFile && out.length() > 0) return@withLock out
                localPermits.withPermit {
                    withContext(Dispatchers.IO) {
                        val bmp = renderPdfFirstPage(File(path)) ?: return@withContext null
                        writeScaledBitmap(bmp, out)
                    }
                }
            }
        } finally {
            mutexes.remove(key, mutex)
        }
    }

    /** Extracts and caches the app icon for a local APK file as a transparent PNG. */
    suspend fun loadApkIcon(item: FileItem, fileUriOrPath: String): File? {
        if (!item.isLocal || item.isDirectory || fileUriOrPath.isBlank()) return null
        if (!item.name.endsWith(".apk", ignoreCase = true)) return null
        val path = if (fileUriOrPath.startsWith("file:")) Uri.parse(fileUriOrPath).path else fileUriOrPath
        if (path.isNullOrBlank()) return null
        val key = "${keyFor(item)}_apk"
        val out = File(dir, "$key.png")
        val emptyMarker = File(dir, "$key.none")
        if (out.isFile && out.length() > 0) {
            out.setLastModified(System.currentTimeMillis())
            return out
        }
        if (emptyMarker.isFile) return null
        val mutex = mutexes.computeIfAbsent(key) { Mutex() }
        try {
            return mutex.withLock {
                if (out.isFile && out.length() > 0) return@withLock out
                if (emptyMarker.isFile) return@withLock null
                localPermits.withPermit {
                    withContext(Dispatchers.IO) {
                        val bmp = extractApkIconBitmap(path)
                        if (bmp == null) {
                            runCatching { emptyMarker.createNewFile() }
                            null
                        } else {
                            writePngBitmap(bmp, out)
                        }
                    }
                }
            }
        } finally {
            mutexes.remove(key, mutex)
        }
    }

    private fun extractApkIconBitmap(path: String): Bitmap? {
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        return try {
            val pm = context.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(path, 0)
            } ?: return null
            val appInfo = pkgInfo.applicationInfo ?: return null
            appInfo.sourceDir = path
            appInfo.publicSourceDir = path
            val drawable = pm.getApplicationIcon(appInfo)
            val size = 192
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(canvas)
            bmp
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun writePngBitmap(bitmap: Bitmap, out: File): File? {
        try {
            currentCoroutineContext().ensureActive()
            dir.mkdirs()
            val tmp = File(dir, "${out.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmp).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                currentCoroutineContext().ensureActive()
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    tmp.delete()
                }
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (_: Exception) {
                tmp.delete()
                return null
            }
            trimCache()
            return out
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun writeScaledBitmap(bitmap: Bitmap, out: File): File? {
        val scaled = scaleDown(bitmap, TARGET_PX)
        try {
            currentCoroutineContext().ensureActive()
            dir.mkdirs()
            val tmp = File(dir, "${out.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmp).use { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                currentCoroutineContext().ensureActive()
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    tmp.delete()
                }
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (_: Exception) {
                tmp.delete()
                return null
            }
            trimCache()
            return out
        } finally {
            scaled.recycle()
            if (scaled !== bitmap) bitmap.recycle()
        }
    }

    private fun extractAudioArtBitmap(url: String, headers: Map<String, String>): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                retriever.setDataSource(url, headers)
            } else {
                val path = if (url.startsWith("file:")) Uri.parse(url).path ?: url else url
                retriever.setDataSource(path)
            }
            val bytes = retriever.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (bounds.outWidth / sample > TARGET_PX * 2 || bounds.outHeight / sample > TARGET_PX * 2) {
                sample *= 2
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun renderPdfFirstPage(file: File): Bitmap? {
        if (!file.isFile || !file.canRead()) return null
        var pfd: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        var page: PdfRenderer.Page? = null
        return try {
            pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(pfd)
            if (renderer.pageCount <= 0) return null
            page = renderer.openPage(0)
            val pw = page.width.coerceAtLeast(1)
            val ph = page.height.coerceAtLeast(1)
            val scale = TARGET_PX.toFloat() / maxOf(pw, ph).toFloat()
            val bmp = Bitmap.createBitmap((pw * scale).toInt().coerceAtLeast(1), (ph * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            Canvas(bmp).drawColor(Color.WHITE)
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            bmp
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { page?.close() }
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
        }
    }

    private suspend fun extractAndWrite(
        item: FileItem,
        url: String,
        headers: Map<String, String>,
        out: File,
    ): File? {
        val bitmap = obtainBitmap(item, url, headers) ?: return null
        val scaled = scaleDown(bitmap, TARGET_PX)
        try {
            currentCoroutineContext().ensureActive()
            dir.mkdirs()
            val tmp = File(dir, "${out.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmp).use { scaled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
                currentCoroutineContext().ensureActive()
                if (!tmp.renameTo(out)) {
                    tmp.copyTo(out, overwrite = true)
                    tmp.delete()
                }
            } catch (e: CancellationException) {
                tmp.delete()
                throw e
            } catch (_: Exception) {
                tmp.delete()
                return null
            }
            trimCache()
            return out
        } finally {
            scaled.recycle()
            if (scaled !== bitmap) bitmap.recycle()
        }
    }

    private fun obtainBitmap(item: FileItem, url: String, headers: Map<String, String>): Bitmap? {
        if (item.isLocal) {
            mediaStoreThumbnail(item, url)?.let { return it }
        }
        val retriever = MediaMetadataRetriever()
        try {
            if (url.startsWith("http://") || url.startsWith("https://")) {
                // Remote `/file` requires the peer token; callers pass it in headers.
                retriever.setDataSource(url, headers)
            } else {
                val path = if (url.startsWith("file:")) Uri.parse(url).path ?: url else url
                retriever.setDataSource(path)
            }
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    TARGET_PX,
                    TARGET_PX,
                )
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } catch (_: Throwable) {
            return null
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
            }
        }
    }

    /** System-generated thumbnail via MediaStore (API 29+), or null when not indexed/unavailable. */
    private fun mediaStoreThumbnail(item: FileItem, url: String): Bitmap? {
        if (Build.VERSION.SDK_INT < 29) return null
        val path = item.absoluteLocalPath
            ?: (if (url.startsWith("file:")) Uri.parse(url).path else null)
            ?: return null
        return try {
            val collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            var uri: Uri? = null
            context.contentResolver.query(
                collection,
                arrayOf(MediaStore.MediaColumns._ID),
                "${MediaStore.MediaColumns.DATA} = ?",
                arrayOf(path),
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                }
            }
            uri?.let {
                context.contentResolver.loadThumbnail(it, android.util.Size(TARGET_PX, TARGET_PX), null)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun scaleDown(bitmap: Bitmap, maxPx: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxPx) return bitmap
        val scale = maxPx.toFloat() / longest.toFloat()
        return Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).toInt().coerceAtLeast(1),
            (bitmap.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

    /** Oldest-first trim to [MAX_BYTES] (access time is refreshed on cache hits). */
    private fun trimCache() {
        try {
            val files = dir.listFiles()?.filter {
                it.isFile && (it.name.endsWith(".jpg") || it.name.endsWith(".png") || it.name.endsWith(".none"))
            } ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_BYTES) return
            for (file in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_BYTES) break
                val len = file.length()
                if (file.delete()) total -= len
            }
        } catch (_: Throwable) {
            // Cache trimming is best-effort; a later write retries it.
        }
    }

    private fun keyFor(item: FileItem): String {
        var hash = 0xcbf29ce484222325uL
        val seed = "${item.nodeId}|${item.path}|${item.sizeBytes}|${item.modifiedEpochMs}"
        for (byte in seed.encodeToByteArray()) {
            hash = hash xor (byte.toInt() and 0xFF).toULong()
            hash *= 0x100000001b3uL
        }
        return hash.toString(16).padStart(16, '0')
    }

    private companion object {
        const val TARGET_PX = 320
        const val JPEG_QUALITY = 85
        const val MAX_BYTES = 192L * 1024 * 1024
    }
}

/** Process-wide shared cache (one semaphore/dedup domain for every tile). */
object VideoThumbnails {
    @Volatile
    private var instance: VideoThumbnailCache? = null

    fun get(context: Context): VideoThumbnailCache {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: VideoThumbnailCache(
                context.applicationContext,
                File(context.applicationContext.cacheDir, "video_thumbs"),
            ).also { instance = it }
        }
    }
}
