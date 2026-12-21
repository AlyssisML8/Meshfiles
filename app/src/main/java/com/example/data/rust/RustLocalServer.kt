package com.example.data.rust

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
    private val engineProvider: () -> MeshFilesEngine,
    private val stateDir: File,
    private val settingsProvider: () -> AppSettings,
    private val rootsProvider: () -> List<SharedRootConfig>,
) : LocalServerHandle {

    /** Last indexer config handed to Rust; reconfiguring with the same config is a no-op. */
    @Volatile
    private var configuredIndexerJson: String? = null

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
    }

    /** Number of entries in the standalone Rust index. */
    @Synchronized
    fun indexCount(): ULong = engineProvider().indexCount()

    /** Runs a search on the standalone Rust index; returns the `SearchResponse` JSON. */
    @Synchronized
    fun searchLocal(queryJson: String): String = engineProvider().searchLocal(queryJson)

    @Synchronized
    override fun stop() {
        // Stop only the HTTP server; the shared engine/indexer stays alive for local search.
        runCatching { engineProvider().stopLocalServer() }
    }
}
