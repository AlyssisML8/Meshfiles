package com.example.di

import android.content.Context
import com.example.data.contracts.AppSettings
import com.example.data.contracts.MediaPrefetcher
import com.example.data.contracts.NodeDiscoveryEngine
import com.example.data.contracts.PinnedShortcut
import com.example.data.contracts.SearchEngine
import com.example.data.contracts.ServerController
import com.example.data.contracts.SharedRootConfig
import com.example.data.contracts.StorageEngine
import com.example.data.rust.LocalStorageEngine
import com.example.data.rust.MeshHttpClient
import com.example.data.rust.PreferencesStore
import com.example.data.rust.RealMediaPrefetcher
import com.example.data.rust.RealNodeDiscoveryEngine
import com.example.data.rust.RealSearchEngine
import com.example.data.rust.RealServerController
import com.example.data.rust.RealStorageEngine
import com.example.data.rust.TwoTierDiskCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    val localStorageEngine = LocalStorageEngine(appContext) { _sharedRoots.value }
    val diskCache = TwoTierDiskCache(
        appContext,
        limitBytes = (_settings.value.cacheLimitGb * 1024f * 1024f * 1024f).toLong(),
    )

    val nodeDiscovery: NodeDiscoveryEngine = RealNodeDiscoveryEngine(
        prefs = prefs,
        localEngine = localStorageEngine,
        httpClient = httpClient,
        settingsProvider = { _settings.value },
    )
    val storageEngine: StorageEngine = RealStorageEngine(
        localEngine = localStorageEngine,
        httpClient = httpClient,
        diskCache = diskCache,
    )
    val searchEngine: SearchEngine = RealSearchEngine(
        localEngine = localStorageEngine,
        httpClient = httpClient,
        nodesProvider = { nodeDiscovery.nodes.value },
        diskCache = diskCache,
    )
    val prefetcher: MediaPrefetcher = RealMediaPrefetcher(
        prefs = prefs,
        diskCache = diskCache,
        httpClient = httpClient,
    )
    val serverController: ServerController = RealServerController(appContext, prefs)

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
