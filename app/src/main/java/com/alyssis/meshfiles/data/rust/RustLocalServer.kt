package com.alyssis.meshfiles.data.rust

import android.content.Context
import android.util.Log
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.IndexProgressUi
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import org.json.JSONArray
import org.json.JSONObject
import uniffi.meshfiles_core.MeshFilesEngine
import java.io.File

/**
 * Runs the Rust `meshfiles-core` HTTP server (axum + Everything-style index) through the
 * UniFFI-generated [MeshFilesEngine], and owns the standalone indexer behind local
 * search and file operations.
 *
 * Thread-safety lives inside Rust (`Mutex`/`RwLock` on `MeshFilesEngine`), so only
 * server lifecycle and config-snapshot updates are serialized here rather than blocking
 * local reads/copies behind a single coarse monitor.
 */
class RustLocalServer(
    private val context: Context,
    private val engineProvider: () -> MeshFilesEngine,
    private val stateDir: File,
    private val settingsProvider: () -> AppSettings,
    private val rootsProvider: () -> List<SharedRootConfig>,
) {
    private val serverLifecycleLock = Any()
    private val configLock = Any()

    /** Last indexer config handed to Rust; reconfiguring with the same config is a no-op. */
    @Volatile
    private var configuredIndexerJson: String? = null

    /** Whether the last index rebuild ran with full storage access granted. */
    @Volatile
    private var indexedWithFullAccess: Boolean? = null

    /** Serialized `ServerConfig` for the Rust core. Also used to detect relevant changes. */
    fun configJson(port: Int = settingsProvider().serverPort): String {
        val s = settingsProvider()
        val roots = JSONArray()
        val enabledRoots = rootsProvider().filter { it.enabled }
        enabledRoots.forEach { r ->
            roots.put(JSONObject().put("id", r.id).put("label", r.label).put("path", r.path))
        }
        if (s.rootBrowsingEnabled && enabledRoots.none { it.id == "root" || it.path == "/" }) {
            roots.put(JSONObject().put("id", "root").put("label", "/").put("path", "/"))
        }
        return JSONObject()
            .put("bind_addr", "0.0.0.0")
            .put("port", port)
            .put("auth_token", s.serverToken)
            .put("device_alias", s.localAlias)
            .put("advertised_address", TailscaleAddress.advertisedHost(s))
            .put("shared_roots", roots)
            .put("state_dir", stateDir.absolutePath)
            .put("is_rooted", s.rootBrowsingEnabled)
            .put("allow_root_su", s.rootBrowsingEnabled)
            .put("excluded_paths", JSONArray().apply { s.excludedIndexPaths.forEach { put(it) } })
            .toString()
    }

    /**
     * Serialized `ServerConfig` for the peer-facing HTTP server.
     * Deliberately excludes `/` and disables `su` so local root browsing
     * never exposes system or other apps' private files to paired devices.
     */
    fun serverConfigJson(port: Int = settingsProvider().serverPort): String {
        val s = settingsProvider()
        val roots = JSONArray()
        rootsProvider()
            .filter { it.enabled && it.id != "root" && it.path != "/" }
            .forEach { r ->
                roots.put(
                    JSONObject()
                        .put("id", r.id)
                        .put("label", r.label)
                        .put("path", r.path)
                        .put("read_only", r.readOnly),
                )
            }
        return JSONObject()
            .put("bind_addr", "0.0.0.0")
            .put("port", port)
            .put("auth_token", s.serverToken)
            .put("device_alias", s.localAlias)
            .put("advertised_address", TailscaleAddress.advertisedHost(s))
            .put("shared_roots", roots)
            .put("state_dir", stateDir.absolutePath)
            .put("is_rooted", false)
            .put("allow_root_su", false)
            .put("share_root_with_peers", false)
            .put("excluded_paths", JSONArray().apply { s.excludedIndexPaths.forEach { put(it) } })
            .toString()
    }

    fun start(port: Int) = synchronized(serverLifecycleLock) {
        stateDir.mkdirs()
        // Configure the local indexer first so local root browsing keeps its own config.
        configureIndexer()
        // Throws EngineException (e.g. port already in use). Restarting on the same port is safe.
        engineProvider().startLocalServer(serverConfigJson(port))
    }

    /** Restarts with the latest settings if currently running. */
    fun reload() = synchronized(serverLifecycleLock) {
        if (isRunning()) {
            engineProvider().startLocalServer(serverConfigJson())
        }
    }

    fun isRunning(): Boolean = runCatching { engineProvider().isServerRunning() }.getOrDefault(false)

    /**
     * Ensures the standalone Rust indexer is configured for the current roots/state
     * (loading its snapshot and starting a background rebuild on first/changed
     * config). Works whether or not the HTTP server is running. Throws when the
     * native engine is unavailable — callers surface that, there is no fallback.
     */
    fun configureIndexer() {
        val json = configJson()
        if (json == configuredIndexerJson) return
        synchronized(configLock) {
            if (json == configuredIndexerJson) return
            engineProvider().configureIndexer(json)
            configuredIndexerJson = json
        }
    }

    /** Triggers a background re-index of the shared roots in the standalone indexer. */
    fun rebuildIndex() {
        configureIndexer()
        synchronized(configLock) {
            engineProvider().rebuildIndex()
            indexedWithFullAccess = StorageAccess.isGranted(context)
        }
    }

    /**
     * Re-indexes once when full storage access was granted after the last
     * rebuild ran without it (the app was resumed from system settings).
     * Returns true when a rebuild was started.
     */
    fun reindexAfterStorageAccessGranted(): Boolean {
        if (!StorageAccess.isGranted(context)) return false
        synchronized(configLock) {
            if (indexedWithFullAccess != false) return false
        }
        rebuildIndex()
        return true
    }

    /** Number of entries in the standalone Rust index. */
    fun indexCount(): ULong = engineProvider().indexCount()

    /** Live indexing status from Rust (building, counts, elapsed/last scan ms, truncated, error). */
    fun indexProgress(): IndexProgressUi = runCatching {
        val o = JSONObject(engineProvider().indexStatus())
        IndexProgressUi(
            building = o.optBoolean("building", false),
            entriesFound = o.optLong("entries_found", 0L),
            dirsScanned = o.optLong("dirs_scanned", 0L),
            elapsedMs = o.optLong("elapsed_ms", 0L),
            lastScanMs = o.optLong("last_scan_ms", 0L),
            indexCount = o.optLong("index_count", 0L),
            indexVersion = o.optLong("index_version", 0L),
            truncated = o.optBoolean("truncated", false),
            lastError = o.optString("last_error", "").takeIf { it.isNotBlank() && it != "null" },
        )
    }.getOrDefault(IndexProgressUi())

    /** Runs a search on the standalone Rust index; returns the `SearchResponse` JSON. */
    fun searchLocal(queryJson: String): String = engineProvider().searchLocal(queryJson)

    // -- Local filesystem operations (Rust is the only source of truth) --
    // Every call configures the shared indexer first (a no-op when unchanged)
    // and throws when the native engine is unavailable: there is deliberately
    // no Kotlin fallback for listing, counting or mutating local files.

    /** Lists one local folder in Rust; returns the serialized `ListResponse` JSON. */
    fun listLocal(path: String, includeHidden: Boolean, withChildCounts: Boolean): String {
        configureIndexer()
        return engineProvider().listLocal(path, includeHidden, withChildCounts)
    }

    /** Batch folder child counts from Rust, as virtual path -> count. */
    fun folderChildCounts(paths: List<String>, includeHidden: Boolean): Map<String, Int> {
        configureIndexer()
        val arr = JSONArray()
        paths.forEach { arr.put(it) }
        val obj = JSONObject(engineProvider().folderChildCounts(arr.toString(), includeHidden))
        val out = HashMap<String, Int>()
        obj.keys().forEach { key -> out[key] = obj.getInt(key) }
        return out
    }

    /** Creates a local folder in Rust; returns the serialized `FileEntry` JSON. */
    fun createLocalFolder(parentPath: String, name: String): String {
        configureIndexer()
        return engineProvider().createLocalFolder(parentPath, name)
    }

    /** Renames/moves a local entry in Rust; returns the serialized `FileEntry` JSON. */
    fun renameLocal(from: String, to: String): String {
        configureIndexer()
        return engineProvider().renameLocal(from, to)
    }

    /** Copies one local entry into a folder in Rust; returns the new `FileEntry` JSON. */
    fun copyLocal(from: String, destination: String): String {
        configureIndexer()
        return engineProvider().copyLocal(from, destination)
    }

    /** Moves one local entry into a folder in Rust; returns the moved `FileEntry` JSON. */
    fun moveLocal(from: String, destination: String): String {
        configureIndexer()
        return engineProvider().moveLocal(from, destination)
    }

    /** Deletes one local entry (recursively) in Rust. */
    fun deleteLocal(path: String) {
        configureIndexer()
        engineProvider().deleteLocal(path)
    }

    /**
     * Resolves a virtual path to its confined absolute path in Rust, or null
     * (logged) when Rust refuses it.
     */
    fun resolveLocalFile(virtualPath: String): String? = try {
        configureIndexer()
        engineProvider().resolveLocalPath(virtualPath)
    } catch (e: Throwable) {
        Log.w(TAG, "Rust resolveLocalFile failed for $virtualPath; returning no path", e)
        null
    }

    fun findDuplicates(requestJson: String): String {
        configureIndexer()
        return engineProvider().findDuplicates(requestJson)
    }

    fun archiveOp(requestJson: String): String {
        configureIndexer()
        return engineProvider().archiveOp(requestJson)
    }

    /** Rust-computed `(used, total)` disk bytes for the first shared root. */
    fun storageStats(): Pair<Long, Long> {
        configureIndexer()
        val o = JSONObject(engineProvider().storageStats())
        return o.optLong("used", 0L) to o.optLong("total", 0L)
    }

    fun stop() = synchronized(serverLifecycleLock) {
        // Stop only the HTTP server; the shared engine/indexer stays alive for local search.
        runCatching { engineProvider().stopLocalServer() }
    }

    private companion object {
        const val TAG = "MeshFilesRustLocal"
    }
}
