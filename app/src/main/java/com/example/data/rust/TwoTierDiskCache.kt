package com.example.data.rust

import android.content.Context
import com.example.data.contracts.CacheSummary
import com.example.data.contracts.CacheTier
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class TwoTierDiskCache(
    context: Context,
    @Volatile var limitBytes: Long = 2L * 1024 * 1024 * 1024,
) {
    private data class Record(
        val key: String,
        val fileName: String,
        val sizeBytes: Long,
        var lastAccessMs: Long,
        var pinned: Boolean,
    )

    private val baseDir = File(context.cacheDir, "meshfiles_cache")
    private val tempDir = File(baseDir, "temp").apply { mkdirs() }
    private val pinnedDir = File(baseDir, "pinned").apply { mkdirs() }
    private val manifestFile = File(baseDir, "manifest.json")
    private val mutex = Mutex()
    private val records = mutableMapOf<String, Record>()

    init {
        loadManifest()
    }

    private fun loadManifest() {
        if (!manifestFile.exists()) return
        runCatching {
            val root = JSONObject(manifestFile.readText())
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val o = root.getJSONObject(k)
                records[k] = Record(
                    key = k,
                    fileName = o.getString("fileName"),
                    sizeBytes = o.optLong("sizeBytes", 0L),
                    lastAccessMs = o.optLong("lastAccessMs", 0L),
                    pinned = o.optBoolean("pinned", false),
                )
            }
        }
    }

    private fun saveManifest() {
        runCatching {
            val root = JSONObject()
            records.values.forEach { r ->
                root.put(
                    r.key,
                    JSONObject().apply {
                        put("fileName", r.fileName)
                        put("sizeBytes", r.sizeBytes)
                        put("lastAccessMs", r.lastAccessMs)
                        put("pinned", r.pinned)
                    },
                )
            }
            val tmp = File(baseDir, "manifest.tmp")
            tmp.writeText(root.toString())
            tmp.renameTo(manifestFile)
        }
    }

    private fun hashKey(key: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun tierFor(key: String): CacheTier {
        val rec = records[key] ?: return CacheTier.NONE
        val f = File(if (rec.pinned) pinnedDir else tempDir, rec.fileName)
        return if (f.exists()) {
            if (rec.pinned) CacheTier.PINNED else CacheTier.TEMP_CACHED
        } else {
            CacheTier.NONE
        }
    }

    fun getFile(key: String): File? {
        val rec = records[key] ?: return null
        val f = File(if (rec.pinned) pinnedDir else tempDir, rec.fileName)
        if (!f.exists()) return null
        rec.lastAccessMs = System.currentTimeMillis()
        return f
    }

    suspend fun put(key: String, bytes: ByteArray, pinned: Boolean): File = mutex.withLock {
        val fileName = hashKey(key)
        val dstDir = if (pinned) pinnedDir else tempDir
        val dst = File(dstDir, fileName)
        val tmp = File(dstDir, "$fileName.tmp")
        tmp.writeBytes(bytes)
        tmp.renameTo(dst)

        val other = File(if (pinned) tempDir else pinnedDir, fileName)
        if (other.exists()) other.delete()

        records[key] = Record(
            key = key,
            fileName = fileName,
            sizeBytes = bytes.size.toLong(),
            lastAccessMs = System.currentTimeMillis(),
            pinned = pinned,
        )
        if (!pinned) evictTempLocked()
        saveManifest()
        dst
    }

    suspend fun setPinned(key: String, pinned: Boolean): Boolean = mutex.withLock {
        val rec = records[key] ?: return@withLock false
        if (rec.pinned == pinned) return@withLock true
        val src = File(if (rec.pinned) pinnedDir else tempDir, rec.fileName)
        val dst = File(if (pinned) pinnedDir else tempDir, rec.fileName)
        if (src.exists()) src.renameTo(dst)
        rec.pinned = pinned
        rec.lastAccessMs = System.currentTimeMillis()
        if (!pinned) evictTempLocked()
        saveManifest()
        true
    }

    suspend fun setLimit(bytes: Long) = mutex.withLock {
        limitBytes = bytes
        evictTempLocked()
        saveManifest()
    }

    suspend fun clearTemp() = mutex.withLock {
        val tempKeys = records.values.filter { !it.pinned }.map { it.key }
        tempKeys.forEach { k ->
            val rec = records.remove(k) ?: return@forEach
            File(tempDir, rec.fileName).delete()
        }
        saveManifest()
    }

    suspend fun clearAll() = mutex.withLock {
        records.values.forEach { rec ->
            File(tempDir, rec.fileName).delete()
            File(pinnedDir, rec.fileName).delete()
        }
        records.clear()
        saveManifest()
    }

    fun summary(): CacheSummary {
        var tempB = 0L
        var pinB = 0L
        var tempC = 0
        var pinC = 0
        records.values.forEach { rec ->
            if (rec.pinned) {
                pinB += rec.sizeBytes
                pinC++
            } else {
                tempB += rec.sizeBytes
                tempC++
            }
        }
        return CacheSummary(tempB, pinB, limitBytes, tempC, pinC)
    }

    private fun evictTempLocked() {
        var totalTemp = records.values.filter { !it.pinned }.sumOf { it.sizeBytes }
        if (totalTemp <= limitBytes) return
        val candidates = records.values.filter { !it.pinned }.sortedBy { it.lastAccessMs }
        for (rec in candidates) {
            if (totalTemp <= limitBytes) break
            records.remove(rec.key)
            File(tempDir, rec.fileName).delete()
            totalTemp = (totalTemp - rec.sizeBytes).coerceAtLeast(0L)
        }
    }
}
