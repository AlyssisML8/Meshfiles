package com.alyssis.meshfiles.data.rust

import android.content.Context
import com.alyssis.meshfiles.data.contracts.CacheSummary
import com.alyssis.meshfiles.data.contracts.CacheTier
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
    private val recordsLock = Any()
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
            val snapshot = synchronized(recordsLock) { records.values.map { it.copy() } }
            val root = JSONObject()
            snapshot.forEach { r ->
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
        val (pinned, fileName) = synchronized(recordsLock) {
            val rec = records[key] ?: return CacheTier.NONE
            rec.pinned to rec.fileName
        }
        val f = File(if (pinned) pinnedDir else tempDir, fileName)
        return if (f.exists()) {
            if (pinned) CacheTier.PINNED else CacheTier.TEMP_CACHED
        } else {
            CacheTier.NONE
        }
    }

    fun getFile(key: String): File? {
        val (pinned, fileName, rec) = synchronized(recordsLock) {
            val r = records[key] ?: return null
            Triple(r.pinned, r.fileName, r)
        }
        val f = File(if (pinned) pinnedDir else tempDir, fileName)
        if (!f.exists()) return null
        synchronized(recordsLock) { rec.lastAccessMs = System.currentTimeMillis() }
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

        val evictedFiles = synchronized(recordsLock) {
            records[key] = Record(
                key = key,
                fileName = fileName,
                sizeBytes = bytes.size.toLong(),
                lastAccessMs = System.currentTimeMillis(),
                pinned = pinned,
            )
            if (!pinned) collectEvictedTempLocked() else emptyList()
        }
        evictedFiles.forEach { File(tempDir, it).delete() }
        saveManifest()
        dst
    }

    suspend fun setPinned(key: String, pinned: Boolean): Boolean = mutex.withLock {
        val (oldPinned, fileName) = synchronized(recordsLock) {
            val rec = records[key] ?: return@withLock false
            if (rec.pinned == pinned) return@withLock true
            rec.pinned to rec.fileName
        }
        val src = File(if (oldPinned) pinnedDir else tempDir, fileName)
        val dst = File(if (pinned) pinnedDir else tempDir, fileName)
        if (src.exists()) src.renameTo(dst)
        val evictedFiles = synchronized(recordsLock) {
            val rec = records[key] ?: return@withLock false
            rec.pinned = pinned
            rec.lastAccessMs = System.currentTimeMillis()
            if (!pinned) collectEvictedTempLocked() else emptyList()
        }
        evictedFiles.forEach { File(tempDir, it).delete() }
        saveManifest()
        true
    }

    suspend fun setLimit(bytes: Long) = mutex.withLock {
        limitBytes = bytes
        val evictedFiles = synchronized(recordsLock) { collectEvictedTempLocked() }
        evictedFiles.forEach { File(tempDir, it).delete() }
        saveManifest()
    }

    suspend fun clearTemp() = mutex.withLock {
        val fileNames = synchronized(recordsLock) {
            val tempKeys = records.values.filter { !it.pinned }.map { it.key }
            tempKeys.mapNotNull { k -> records.remove(k)?.fileName }
        }
        fileNames.forEach { File(tempDir, it).delete() }
        saveManifest()
    }

    suspend fun clearAll() = mutex.withLock {
        val snapshot = synchronized(recordsLock) {
            val list = records.values.map { it.fileName }
            records.clear()
            list
        }
        snapshot.forEach { fileName ->
            File(tempDir, fileName).delete()
            File(pinnedDir, fileName).delete()
        }
        saveManifest()
    }

    fun summary(): CacheSummary {
        var tempB = 0L
        var pinB = 0L
        var tempC = 0
        var pinC = 0
        synchronized(recordsLock) {
            records.values.forEach { rec ->
                if (rec.pinned) {
                    pinB += rec.sizeBytes
                    pinC++
                } else {
                    tempB += rec.sizeBytes
                    tempC++
                }
            }
        }
        return CacheSummary(tempB, pinB, limitBytes, tempC, pinC)
    }

    private fun collectEvictedTempLocked(): List<String> {
        var totalTemp = records.values.filter { !it.pinned }.sumOf { it.sizeBytes }
        if (totalTemp <= limitBytes) return emptyList()
        val candidates = records.values.filter { !it.pinned }.sortedBy { it.lastAccessMs }
        val removed = mutableListOf<String>()
        for (rec in candidates) {
            if (totalTemp <= limitBytes) break
            records.remove(rec.key)
            removed.add(rec.fileName)
            totalTemp = (totalTemp - rec.sizeBytes).coerceAtLeast(0L)
        }
        return removed
    }
}
