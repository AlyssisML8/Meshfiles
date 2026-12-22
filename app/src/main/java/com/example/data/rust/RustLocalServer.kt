package com.example.data.rust

import android.content.Context
import android.util.Log
import com.example.data.contracts.AppSettings
import com.example.data.contracts.SharedRootConfig
import org.json.JSONArray
import org.json.JSONObject
import uniffi.meshfiles_core.MeshFilesEngine
import java.io.File

/** Common surface of the embedded servers. */
interface LocalServerHandle {
    fun start(port: Int)
    fun stop()
}

/**
 * Runs the Rust `meshfiles-core` HTTP server (axum + Everything-style index) through the
 * UniFFI-generated [MeshFilesEngine], and owns the standalone indexer behind local
 * search. The same shared engine instance serves both: starting the server reuses
 * the indexer's index, and stopping the server leaves the indexer alive.
 *
 * The Rust side takes a config snapshot for indexing/serving, so call [reload] (or
 * [configureIndexer], which runs automatically when the config changes) when the
 * token, alias, address, port or shared roots change.
 */
class RustLocalServer(
    private val context: Context,
    private val engineProvider: () -> MeshFilesEngine,
    private val stateDir: File,
    private val settingsProvider: () -> AppSettings,
    private val rootsProvider: () -> List<SharedRootConfig>,
) : LocalServerHandle {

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
        rootsProvider().filter { it.enabled }.forEach { r ->
            roots.put(
                JSONObject()
                    .put("id", r.id)
                    .put("label", r.label)
                    .put("path", r.path)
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
            .toString()
    }

    @Synchronized
    override fun start(port: Int) {
        stateDir.mkdirs()
        val json = configJson(port)
        // Throws EngineException (e.g. port already in use). Restarting on the same port is safe.
        engineProvider().startLocalServer(json)
        configuredIndexerJson = json
    }

    /** Restarts with the latest settings if currently running. */
    @Synchronized
    fun reload() {
        if (isRunning()) {
            val json = configJson()
            engineProvider().startLocalServer(json)
            configuredIndexerJson = json
        }
    }

    @Synchronized
    fun isRunning(): Boolean = runCatching { engineProvider().isServerRunning() }.getOrDefault(false)

    /**
     * Ensures the standalone Rust indexer is configured for the current roots/state
     * (loading its snapshot and starting a background rebuild on first/changed
     * config). Works whether or not the HTTP server is running. Throws when the
     * native engine is unavailable — callers surface that, there is no fallback.
     */
    @Synchronized
    fun configureIndexer() {
        val json = configJson()
        if (json == configuredIndexerJson) return
        engineProvider().configureIndexer(json)
        configuredIndexerJson = json
    }

    /** Triggers a background re-index of the shared roots in the standalone indexer. */
    @Synchronized
    fun rebuildIndex() {
        configureIndexer()
        engineProvider().rebuildIndex()
        indexedWithFullAccess = StorageAccess.isGranted(context)
    }

    /**
     * Re-indexes once when full storage access was granted after the last
     * rebuild ran without it (the app was resumed from system settings).
     * Returns true when a rebuild was started.
     */
    fun reindexAfterStorageAccessGranted(): Boolean {
        if (!StorageAccess.isGranted(context)) return false
        synchronized(this) {
            if (indexedWithFullAccess != false) return false
            rebuildIndex()
            return true
        }
    }

    /** Number of entries in the standalone Rust index. */
    @Synchronized
    fun indexCount(): ULong = engineProvider().indexCount()

    /** Runs a search on the standalone Rust index; returns the `SearchResponse` JSON. */
    @Synchronized
    fun searchLocal(queryJson: String): String = engineProvider().searchLocal(queryJson)

    // -- Local filesystem operations (Rust is the only source of truth) --
    // Every call configures the shared indexer first (a no-op when unchanged)
    // and throws when the native engine is unavailable: there is deliberately
    // no Kotlin fallback for listing, counting or mutating local files.

    /** Lists one local folder in Rust; returns the serialized `ListResponse` JSON. */
    @Synchronized
    fun listLocal(path: String, includeHidden: Boolean, withChildCounts: Boolean): String {
        configureIndexer()
        return engineProvider().listLocal(path, includeHidden, withChildCounts)
    }

    /** Batch folder child counts from Rust, as virtual path -> count. */
    @Synchronized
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
    @Synchronized
    fun createLocalFolder(parentPath: String, name: String): String {
        configureIndexer()
        return engineProvider().createLocalFolder(parentPath, name)
    }

    /** Renames/moves a local entry in Rust; returns the serialized `FileEntry` JSON. */
    @Synchronized
    fun renameLocal(from: String, to: String): String {
        configureIndexer()
        return engineProvider().renameLocal(from, to)
    }

    /** Copies one local entry into a folder in Rust; returns the new `FileEntry` JSON. */
    @Synchronized
    fun copyLocal(from: String, destination: String): String {
        configureIndexer()
        return engineProvider().copyLocal(from, destination)
    }

    /** Moves one local entry into a folder in Rust; returns the moved `FileEntry` JSON. */
    @Synchronized
    fun moveLocal(from: String, destination: String): String {
        configureIndexer()
        return engineProvider().moveLocal(from, destination)
    }

    /** Deletes one local entry (recursively) in Rust. */
    @Synchronized
    fun deleteLocal(path: String) {
        configureIndexer()
        engineProvider().deleteLocal(path)
    }

    /**
     * Resolves a virtual path to its confined absolute path in Rust, or null
     * (logged) when Rust refuses it. Used only as a fallback for media/share
     * URLs; callers keep the absolute path Rust-listed entries already carry.
     */
    fun resolveLocalFile(virtualPath: String): String? = try {
        synchronized(this) {
            configureIndexer()
            engineProvider().resolveLocalPath(virtualPath)
        }
    } catch (e: Throwable) {
        Log.w(TAG, "Rust resolveLocalFile failed for $virtualPath; returning no path", e)
        null
    }

    /** Rust-computed `(used, total)` disk bytes for the first shared root. */
    @Synchronized
    fun storageStats(): Pair<Long, Long> {
        configureIndexer()
        val o = JSONObject(engineProvider().storageStats())
        return o.optLong("used", 0L) to o.optLong("total", 0L)
    }

    @Synchronized
    override fun stop() {
        // Stop only the HTTP server; the shared engine/indexer stays alive for local search.
        runCatching { engineProvider().stopLocalServer() }
    }

    private companion object {
        const val TAG = "MeshFilesRustLocal"
    }
}
