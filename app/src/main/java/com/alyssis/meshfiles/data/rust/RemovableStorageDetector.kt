package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import java.io.File

enum class RemovableKind { SD_CARD, USB_STORAGE }

data class RemovableVolume(
    val id: String,
    val label: String,
    val path: String,
    val kind: RemovableKind,
    val usedBytes: Long,
    val totalBytes: Long,
) {
    fun toSharedRoot(enabled: Boolean = true): SharedRootConfig =
        SharedRootConfig(id = id, label = label, path = path, enabled = enabled)
}

/**
 * Detects mounted removable SD cards and USB OTG drives using Android's
 * StorageManager API (no root required when All Files Access is granted).
 */
object RemovableStorageDetector {
    fun detect(context: Context): List<RemovableVolume> {
        val sm = context.getSystemService(StorageManager::class.java) ?: return emptyList()
        val primaryPath = runCatching {
            Environment.getExternalStorageDirectory()?.canonicalPath
        }.getOrNull()

        val found = mutableListOf<RemovableVolume>()
        val seenPaths = HashSet<String>()

        for (volume in sm.storageVolumes) {
            if (!volume.isRemovable) continue
            if (volume.state != Environment.MEDIA_MOUNTED) continue
            val dir = directoryOf(volume) ?: continue
            val canon = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
            if (canon == primaryPath || !seenPaths.add(canon)) continue
            if (!dir.exists() || !dir.isDirectory) continue

            val desc = runCatching { volume.getDescription(context) }.getOrNull().orEmpty().trim()
            val kind = classify(desc, canon)
            val defaultLabel = if (kind == RemovableKind.USB_STORAGE) "USB Storage" else "SD Card"
            val label = desc.takeIf {
                it.isNotBlank() && !it.equals("null", ignoreCase = true)
            } ?: defaultLabel
            val rawKey = (volume.uuid ?: dir.name)
                .lowercase()
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "vol_${found.size}" }
            val prefix = if (kind == RemovableKind.USB_STORAGE) "usb" else "sd"
            val (used, total) = statFsUsage(canon)
            found.add(
                RemovableVolume(
                    id = "${prefix}_$rawKey",
                    label = label,
                    path = canon,
                    kind = kind,
                    usedBytes = used,
                    totalBytes = total,
                ),
            )
        }
        return found
    }

    private fun directoryOf(volume: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            volume.directory?.let { return it }
        }
        // Fallback for API 24-29 where StorageVolume.directory is unavailable.
        val reflected = runCatching {
            val method = volume.javaClass.getMethod("getPath")
            (method.invoke(volume) as? String)?.takeIf { it.isNotBlank() }?.let(::File)
        }.getOrNull()
        return reflected
    }

    private fun classify(description: String, path: String): RemovableKind {
        val hay = "$description $path".lowercase()
        val usbHints = listOf("usb", "otg", "flash", "thumb", "stick", "drive", "ssd", "hdd", "mass")
        return if (usbHints.any { it in hay }) RemovableKind.USB_STORAGE else RemovableKind.SD_CARD
    }

    fun statFsUsage(path: String): Pair<Long, Long> = runCatching {
        val stat = StatFs(path)
        val total = stat.totalBytes
        val avail = stat.availableBytes
        (total - avail).coerceAtLeast(0L) to total.coerceAtLeast(0L)
    }.getOrDefault(0L to 0L)
}
