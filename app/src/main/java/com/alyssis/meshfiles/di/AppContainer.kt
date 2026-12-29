package com.alyssis.meshfiles.di

import android.content.Context
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.MediaPrefetcher
import com.alyssis.meshfiles.data.contracts.NodeDiscoveryEngine
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.contracts.SearchEngine
import com.alyssis.meshfiles.data.contracts.ServerController
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import com.alyssis.meshfiles.data.contracts.StorageEngine
import com.alyssis.meshfiles.data.rust.MeshFilesNativeBridge
import com.alyssis.meshfiles.data.rust.MeshHttpClient
import com.alyssis.meshfiles.data.rust.PreferencesStore
import com.alyssis.meshfiles.data.rust.RealMediaPrefetcher
import com.alyssis.meshfiles.data.rust.RealNodeDiscoveryEngine
import com.alyssis.meshfiles.data.rust.RealSearchEngine
import com.alyssis.meshfiles.data.rust.RealServerController
import com.alyssis.meshfiles.data.rust.RealStorageEngine
import com.alyssis.meshfiles.data.rust.RustLocalServer
import com.alyssis.meshfiles.data.rust.TransferQueue
import com.alyssis.meshfiles.data.rust.TwoTierDiskCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import uniffi.meshfiles_core.MeshFilesEngine
import java.io.File

/**
 * Manual dependency injection container (no Hilt) wiring local storage,
 * OkHttp peer client, two-tier cache, prefetcher, search, and server control.
 */
class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext
    val prefs = PreferencesStore(appContext)

    private val _settings = MutableStateFlow(prefs.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _sharedRoots = MutableStateFlow(prefs.loadSharedRoots())
    val sharedRoots: StateFlow<List<SharedRootConfig>> = _sharedRoots.asStateFlow()

    private val _shortcuts = MutableStateFlow(prefs.loadShortcuts())
    val shortcuts: StateFlow<List<PinnedShortcut>> = _shortcuts.asStateFlow()

    val httpClient = MeshHttpClient()

    /**
     * The one shared Rust engine: local search/indexing, the embedded HTTP
     * server (started by MeshServerService) and every local filesystem
     * operation (list/count/create/rename/copy/move/delete/resolve) all go
     * through it, so there is a single Rust source of truth. Lazy — creating
     * it is what loads libmeshfiles_core.so, and a missing library fails
     * explicitly at first local use instead of falling back to Kotlin.
     */
    val rustEngine: MeshFilesEngine by lazy { MeshFilesNativeBridge.createEngine() }
    val rustLocalServer = RustLocalServer(
        context = appContext,
        engineProvider = { rustEngine },
        stateDir = File(appContext.filesDir, "meshfiles-rust"),
        settingsProvider = { _settings.value },
        rootsProvider = { _sharedRoots.value },
    )
    val diskCache = TwoTierDiskCache(
        appContext,
        limitBytes = (_settings.value.cacheLimitGb * 1024f * 1024f * 1024f).toLong(),
    )

    val nodeDiscovery: NodeDiscoveryEngine = RealNodeDiscoveryEngine(
        prefs = prefs,
        httpClient = httpClient,
        settingsProvider = { _settings.value },
        rustLocalServer = rustLocalServer,
    )
    val storageEngine: StorageEngine = RealStorageEngine(
        rustLocalServer = rustLocalServer,
        httpClient = httpClient,
        diskCache = diskCache,
        cacheDir = appContext.cacheDir,
    )
    val searchEngine: SearchEngine = RealSearchEngine(
        rustLocalServer = rustLocalServer,
        httpClient = httpClient,
        nodesProvider = { nodeDiscovery.nodes.value },
        diskCache = diskCache,
    )
    val transferQueue = TransferQueue(
        context = appContext,
        httpClient = httpClient,
        rustLocalServer = rustLocalServer,
    )
    val prefetcher: MediaPrefetcher = RealMediaPrefetcher(
        prefs = prefs,
        diskCache = diskCache,
        httpClient = httpClient,
    )
    val serverController: ServerController = RealServerController(
        context = appContext,
        settingsFlow = settings,
        updateSettings = ::updateSettings,
        isServerRunning = { rustLocalServer.isRunning() },
    )

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.saveSettings(next)
    }

    fun updateSharedRoots(roots: List<SharedRootConfig>) {
        _sharedRoots.value = roots
        prefs.saveSharedRoots(roots)
    }

    fun addShortcut(shortcut: PinnedShortcut) {
        val next = (listOf(shortcut) + _shortcuts.value.filterNot {
            it.nodeId == shortcut.nodeId && it.path == shortcut.path
        }).take(12)
        _shortcuts.value = next
        prefs.saveShortcuts(next)
    }

    fun removeShortcut(id: String) {
        val next = _shortcuts.value.filterNot { it.id == id }
        _shortcuts.value = next
        prefs.saveShortcuts(next)
    }
}
