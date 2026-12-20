package com.example.data.rust

import com.example.data.contracts.AppSettings
import com.example.data.contracts.SharedRootConfig
import org.json.JSONArray
import org.json.JSONObject
import uniffi.meshfiles_core.MeshFilesEngine
import java.io.File

/** Common surface of the two interchangeable embedded servers (Rust core / Kotlin fallback). */
interface LocalServerHandle {
    fun start(port: Int)
    fun stop()
}

/**
 * Runs the Rust `meshfiles-core` HTTP server (axum + Everything-style index) through the
 * UniFFI-generated [MeshFilesEngine]. It speaks the same REST protocol as [MeshLocalServer],
 * so peers cannot tell the difference.
 *
 * The Rust side takes a config snapshot at start, so call [reload] when the token, alias,
 * address, port or shared roots change.
 */
class RustLocalServer(
    private val stateDir: File,
    private val settingsProvider: () -> AppSettings,
    private val rootsProvider: () -> List<SharedRootConfig>,
) : LocalServerHandle {

    private var engine: MeshFilesEngine? = null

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
            .put("advertised_address", "${s.localAlias}.${s.tailnetDomain}")
            .put("shared_roots", roots)
            .put("state_dir", stateDir.absolutePath)
            .put("is_rooted", false)
            .toString()
    }

    @Synchronized
    override fun start(port: Int) {
        stateDir.mkdirs()
        val e = engine ?: MeshFilesEngine().also { engine = it }
        // Throws EngineException (e.g. port already in use). Restarting on the same port is safe.
        e.startLocalServer(configJson(port))
    }

    /** Restarts with the latest settings if currently running. */
    @Synchronized
    fun reload() {
        val e = engine ?: return
        if (e.isServerRunning()) {
            e.startLocalServer(configJson())
        }
    }

    @Synchronized
    fun isRunning(): Boolean = engine?.isServerRunning() == true

    /** Triggers a background re-index of the shared roots. */
    @Synchronized
    fun rebuildIndex() {
        engine?.let { if (it.isServerRunning()) it.rebuildIndex() }
    }

    @Synchronized
    override fun stop() {
        engine?.let {
            runCatching { it.stopLocalServer() }
            runCatching { it.close() }
        }
        engine = null
    }
}
