package com.alyssis.meshfiles.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.alyssis.meshfiles.BuildConfig
import com.alyssis.meshfiles.R
import androidx.compose.runtime.Immutable
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.CacheSummary
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.CategoryStat
import com.alyssis.meshfiles.data.contracts.DateFilterDirection
import com.alyssis.meshfiles.data.contracts.DateFilterUnit
import com.alyssis.meshfiles.data.contracts.ExcludeRule
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.DEFAULT_SEARCH_EXCLUSIONS
import com.alyssis.meshfiles.data.contracts.HomeCategory
import com.alyssis.meshfiles.data.contracts.IndexProgressUi
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.PinnedFolder
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.contracts.PreloadState
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchRequest
import com.alyssis.meshfiles.data.contracts.SearchResultState
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.contracts.SearchSort
import com.alyssis.meshfiles.data.contracts.ServerStatus
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import com.alyssis.meshfiles.data.contracts.SortField
import com.alyssis.meshfiles.data.contracts.ConflictPolicy
import com.alyssis.meshfiles.data.contracts.StartupMode
import com.alyssis.meshfiles.data.contracts.TransferConflict
import com.alyssis.meshfiles.data.contracts.TransferKind
import com.alyssis.meshfiles.data.contracts.TransferProgress
import com.alyssis.meshfiles.data.contracts.TransferSummary
import com.alyssis.meshfiles.data.contracts.TrashItem
import java.util.UUID
import com.alyssis.meshfiles.data.pairing.LocalPairing
import com.alyssis.meshfiles.data.pairing.LocalPairingBuilder
import com.alyssis.meshfiles.data.pairing.LocalPairingResult
import com.alyssis.meshfiles.data.pairing.MagicDnsName
import com.alyssis.meshfiles.data.pairing.OkHttpHealthFetcher
import com.alyssis.meshfiles.data.pairing.PairedNodeFactory
import com.alyssis.meshfiles.data.pairing.PairingConflict
import com.alyssis.meshfiles.data.pairing.PairingConflictDetector
import com.alyssis.meshfiles.data.pairing.PairingException
import com.alyssis.meshfiles.data.pairing.PairingLink
import com.alyssis.meshfiles.data.pairing.PairingProbe
import com.alyssis.meshfiles.data.pairing.ProbeOutcome
import com.alyssis.meshfiles.data.pairing.ReverseDnsResolver
import com.alyssis.meshfiles.data.rust.RemovableStorageDetector
import com.alyssis.meshfiles.data.rust.RemovableVolume
import com.alyssis.meshfiles.data.rust.TailscaleAddress
import com.alyssis.meshfiles.service.ShizukuConnector
import com.alyssis.meshfiles.di.AppContainer
import com.alyssis.meshfiles.ui.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class AppTab { HOME, BROWSE }

@Immutable
data class BrowseUiState(
    val activeNodeId: String = "local",
    val currentPath: String = "",
    val archivePath: String? = null,
    val archiveInnerPath: String = "",
    val rootLabels: Map<String, String> = emptyMap(),
    val entries: List<FileItem> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val error: String? = null,
    val gridView: Boolean = false,
    val sortField: SortField = SortField.NAME,
    val sortAscending: Boolean = true,
    val selectedKeys: Set<String> = emptySet(),
    /** Selected FileItems remembered across subfolders (regular folders and archives). */
    val selectedItemsByKey: Map<String, FileItem> = emptyMap(),
    /** Descendant keys deselected while inside an ancestor selected folder. */
    val excludedSelectionKeys: Set<String> = emptySet(),
    /** Excluded FileItems remembered across subfolders so header size subtracts them accurately. */
    val excludedItemsByKey: Map<String, FileItem> = emptyMap(),
    val pendingScrollToKey: String? = null,
) {
    val isSelecting: Boolean get() = selectedKeys.isNotEmpty()
    val isInArchive: Boolean get() = archivePath != null

    fun isKeySelected(key: String, itemPath: String, nodeId: String): Boolean {
        if (key in excludedSelectionKeys) return false
        if (key in selectedKeys) return true
        val prefix = "$nodeId::"
        return selectedItemsByKey.values.any { anc ->
            anc.isDirectory && anc.nodeId == nodeId && itemPath.startsWith("${anc.path}/") &&
                !excludedSelectionKeys.any { ex ->
                    ex.startsWith(prefix) && itemPath.startsWith("${ex.removePrefix(prefix)}/")
                }
        }
    }
}

data class SearchUiState(
    val open: Boolean = false,
    val query: String = "",
    val mode: SearchMode = SearchMode.LITERAL,
    val caseSensitive: Boolean = false,
    val scope: SearchScope = SearchScope.ALL,
    val scopeTargetName: String = "all devices",
    val locationLabel: String = "",
    val searchFolderOverride: String? = null,
    val entryFilter: SearchEntryFilter = SearchEntryFilter.ALL,
    val modifiedFilter: SearchModifiedFilter = SearchModifiedFilter.ANY,
    val modifiedDateEpochMs: Long? = null,
    val modifiedTimeMinutes: Int? = null,
    val dateDirection: DateFilterDirection = DateFilterDirection.LAST,
    val dateAmount: Int? = null,
    val dateUnit: DateFilterUnit = DateFilterUnit.DAYS,
    val extensionFilter: String = "",
    val noExtension: Boolean = false,
    val excludeQuery: String = "",
    val excludeExtensionFilter: String = "",
    val excludeRules: List<ExcludeRule> = emptyList(),
    val defaultExcludeRules: List<ExcludeRule> = emptyList(),
    val maxDepth: Int? = null,
    val sort: SearchSort = SearchSort.RELEVANCE,
    val result: SearchResultState = SearchResultState(),
    val selectedKeys: Set<String> = emptySet(),
) {
    val isSelecting: Boolean get() = selectedKeys.isNotEmpty()

    val hasSearchCriteria: Boolean
        get() = query.isNotBlank() ||
            (entryFilter != SearchEntryFilter.ALL &&
                entryFilter != SearchEntryFilter.FOLDERS &&
                entryFilter != SearchEntryFilter.FILES) ||
            modifiedFilter != SearchModifiedFilter.ANY ||
            extensionFilter.isNotBlank() ||
            noExtension ||
            excludeQuery.isNotBlank() ||
            excludeExtensionFilter.isNotBlank() ||
            excludeRules.any { it !in defaultExcludeRules }

    val activeFilterCount: Int
        get() {
            var count = 0
            if (scope != SearchScope.ALL) count++
            if (entryFilter != SearchEntryFilter.ALL) count++
            if (modifiedFilter != SearchModifiedFilter.ANY) count++
            if (extensionFilter.isNotBlank()) count++
            if (noExtension) count++
            if (excludeQuery.isNotBlank()) count++
            if (excludeExtensionFilter.isNotBlank()) count++
            if (excludeRules.any { it !in defaultExcludeRules }) count++
            if (maxDepth != null) count++
            return count
        }
}

@Immutable
data class CategoryUiState(
    val open: Boolean = false,
    val category: HomeCategory = HomeCategory.IMAGES,
    val items: List<FileItem> = emptyList(),
    val totalCount: Int = 0,
    val currentLimit: Int = 200,
    val isLoading: Boolean = false,
    val isLoadingMore: Boolean = false,
    val error: String? = null,
    val gridView: Boolean = false,
    val sortField: SortField = SortField.MODIFIED,
    val sortAscending: Boolean = false,
    val selectedKeys: Set<String> = emptySet(),
) {
    val isSelecting: Boolean get() = selectedKeys.isNotEmpty()
    val hasMore: Boolean get() = items.size < totalCount && currentLimit < 10_000
}

@Immutable
data class DuplicateGroup(
    val hash: String,
    val sizeBytes: Long,
    val wastedBytes: Long,
    val files: List<FileItem>,
)

@Immutable
data class DuplicatesUiState(
    val open: Boolean = false,
    val hasScanned: Boolean = false,
    val isScanning: Boolean = false,
    val minSizeBytes: Long = 1024L * 1024L,
    val groups: List<DuplicateGroup> = emptyList(),
    val totalGroups: Int = 0,
    val totalWastedBytes: Long = 0L,
    val filesHashed: Int = 0,
    val durationMs: Long = 0L,
    val selectedKeys: Set<String> = emptySet(),
    val error: String? = null,
)

@Immutable
data class CompressConflict(
    val nodeId: String,
    val items: List<FileItem>,
    val parentPath: String,
    val archiveName: String,
    val excludedPaths: List<String>,
    val excludeRegex: String?,
    val fromSearch: Boolean,
)

data class GalleryUiState(
    val open: Boolean = false,
    val nodeId: String = "local",
    val archivePath: String? = null,
    val items: List<FileItem> = emptyList(),
    val initialIndex: Int = 0,
    val activeIndex: Int = 0,
)

/** A scanned, pasted or typed pairing link waiting for the user's confirmation. */
@Immutable
data class PairingDraft(
    val link: PairingLink,
    /** Null while `/health` is still being checked. */
    val outcome: ProbeOutcome? = null,
    /** Every address this phone is known by, to recognise our own link. */
    val selfAddresses: List<String> = emptyList(),
    val selfPort: Int = 0,
)

/** What the "Show pairing QR" / "Copy link" actions can use right now. */
@Immutable
data class LocalPairingUi(
    val detecting: Boolean = true,
    /** A reverse-DNS lookup for our MagicDNS name is still running. */
    val resolvingHost: Boolean = false,
    val pairing: LocalPairing? = null,
    val unavailableReason: String? = null,
    val detectedTailscaleIp: String? = null,
    val detectedMagicDnsHost: String? = null,
)

class MeshViewModel(private val container: AppContainer) : ViewModel() {
    private val _activeTab = MutableStateFlow(AppTab.HOME)
    val activeTab: StateFlow<AppTab> = _activeTab.asStateFlow()

    private val _settingsOpen = MutableStateFlow(false)
    val settingsOpen: StateFlow<Boolean> = _settingsOpen.asStateFlow()

    private val _offlineOpen = MutableStateFlow(false)
    val offlineOpen: StateFlow<Boolean> = _offlineOpen.asStateFlow()

    private val _otherStorageOpen = MutableStateFlow(false)
    val otherStorageOpen: StateFlow<Boolean> = _otherStorageOpen.asStateFlow()

    private val _trashOpen = MutableStateFlow(false)
    val trashOpen: StateFlow<Boolean> = _trashOpen.asStateFlow()

    private val _trashItems = MutableStateFlow(container.prefs.loadTrashItems())
    val trashItems: StateFlow<List<TrashItem>> = _trashItems.asStateFlow()

    private val _trashSelectedKeys = MutableStateFlow<Set<String>>(emptySet())
    val trashSelectedKeys: StateFlow<Set<String>> = _trashSelectedKeys.asStateFlow()

    private val _settingsInitialTailscale = MutableStateFlow(false)
    val settingsInitialTailscale: StateFlow<Boolean> = _settingsInitialTailscale.asStateFlow()

    private val _removableVolumes = MutableStateFlow<List<RemovableVolume>>(emptyList())
    val removableVolumes: StateFlow<List<RemovableVolume>> = _removableVolumes.asStateFlow()

    private val _categoryStats = MutableStateFlow<Map<HomeCategory, CategoryStat>>(emptyMap())
    val categoryStats: StateFlow<Map<HomeCategory, CategoryStat>> = _categoryStats.asStateFlow()

    private val _indexProgress = MutableStateFlow(IndexProgressUi())
    val indexProgress: StateFlow<IndexProgressUi> = _indexProgress.asStateFlow()

    private val _rootChecking = MutableStateFlow(false)
    val rootChecking: StateFlow<Boolean> = _rootChecking.asStateFlow()

    private val _rootDeniedDialog = MutableStateFlow(false)
    val rootDeniedDialog: StateFlow<Boolean> = _rootDeniedDialog.asStateFlow()

    private val categorySorts = container.prefs.loadCategorySorts().toMutableMap()

    private val _recentFiles = MutableStateFlow<List<FileItem>>(emptyList())
    val recentFiles: StateFlow<List<FileItem>> = _recentFiles.asStateFlow()

    private val _category = MutableStateFlow(CategoryUiState())
    val category: StateFlow<CategoryUiState> = _category.asStateFlow()

    private val _snackbar = MutableStateFlow<String?>(null)
    val snackbar: StateFlow<String?> = _snackbar.asStateFlow()

    val settings: StateFlow<AppSettings> = container.settings
    val sharedRoots: StateFlow<List<SharedRootConfig>> = container.sharedRoots
    val shortcuts: StateFlow<List<PinnedShortcut>> = container.shortcuts
    val cacheSummary: StateFlow<CacheSummary> = container.prefetcher.cacheSummary
    val preloadState: StateFlow<PreloadState> = container.prefetcher.preloadState
    val slotStates: StateFlow<Map<String, CacheTier>> = container.prefetcher.slotStates
    val pinnedFolders: StateFlow<List<PinnedFolder>> = container.prefetcher.pinnedFolders
    val serverStatus: StateFlow<ServerStatus> = container.serverController.status
    val transferProgress: StateFlow<TransferProgress?> = container.transferQueue.progress
    val transferConflict: StateFlow<TransferConflict?> = container.transferQueue.conflict

    private val _pendingShareUris = MutableStateFlow<List<Uri>>(emptyList())
    val pendingShareUris: StateFlow<List<Uri>> = _pendingShareUris.asStateFlow()

    private val _sendItems = MutableStateFlow<Pair<MeshNode, List<FileItem>>?>(null)
    val sendItems: StateFlow<Pair<MeshNode, List<FileItem>>?> = _sendItems.asStateFlow()

    private val _compressConflict = MutableStateFlow<CompressConflict?>(null)
    val compressConflict: StateFlow<CompressConflict?> = _compressConflict.asStateFlow()

    private val _duplicates = MutableStateFlow(DuplicatesUiState())
    val duplicates: StateFlow<DuplicatesUiState> = _duplicates.asStateFlow()

    val nodes: StateFlow<List<MeshNode>> = container.nodeDiscovery.nodes

    private val _browse = MutableStateFlow(
        BrowseUiState(
            gridView = settings.value.browseGridView,
            sortField = settings.value.browseSortField,
            sortAscending = settings.value.browseSortAscending,
            rootLabels = buildRootLabels(),
        ),
    )
    val browse: StateFlow<BrowseUiState> = _browse.asStateFlow()

    fun buildRootLabels(): Map<String, String> = buildMap {
        put("root", "/")
        put("internal", "Internal Storage")
        sharedRoots.value.forEach { put(it.id, it.label) }
        _removableVolumes.value.forEach { put(it.id, it.label) }
    }

    private val _search = MutableStateFlow(SearchUiState())
    val search: StateFlow<SearchUiState> = _search.asStateFlow()

    private val _gallery = MutableStateFlow(GalleryUiState())
    val gallery: StateFlow<GalleryUiState> = _gallery.asStateFlow()

    // --- Pairing ---
    private data class TailscaleSnapshot(
        val ip: String?,
        val ptrHost: String?,
        val detecting: Boolean,
        val resolving: Boolean,
    )

    private val tailscaleSnapshot = MutableStateFlow(TailscaleSnapshot(null, null, detecting = true, resolving = false))
    private val reverseDns = ReverseDnsResolver()
    private val pairingProbe by lazy { PairingProbe(OkHttpHealthFetcher(container.httpClient.okHttp)) }
    private var lastPtr: Pair<String, String>? = null
    private var localPairingJob: Job? = null
    private var pairingJob: Job? = null

    private val _pairing = MutableStateFlow<PairingDraft?>(null)
    val pairing: StateFlow<PairingDraft?> = _pairing.asStateFlow()

    val localPairing: StateFlow<LocalPairingUi> = combine(container.settings, tailscaleSnapshot) { s, t ->
        if (t.detecting) {
            LocalPairingUi(
                detecting = true,
                detectedTailscaleIp = t.ip,
                detectedMagicDnsHost = t.ptrHost,
            )
        } else {
            when (val r = LocalPairingBuilder.build(s.localAlias, s.magicDnsHost, t.ptrHost, t.ip, s.serverPort, s.serverToken)) {
                is LocalPairingResult.Ready -> LocalPairingUi(
                    detecting = false,
                    resolvingHost = t.resolving,
                    pairing = r.pairing,
                    detectedTailscaleIp = t.ip,
                    detectedMagicDnsHost = t.ptrHost,
                )
                is LocalPairingResult.Unavailable -> LocalPairingUi(
                    detecting = false,
                    resolvingHost = t.resolving,
                    unavailableReason = r.reason,
                    detectedTailscaleIp = t.ip,
                    detectedMagicDnsHost = t.ptrHost,
                )
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, LocalPairingUi())

    private var homeInsightsJob: Job? = null
    private var indexPollJob: Job? = null
    private var searchJob: Job? = null
    private var searchFollowUpJob: Job? = null
    private var lastAutoRebuildMs: Long = 0L
    private val directoryCache = object : LinkedHashMap<String, List<FileItem>>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<FileItem>>?): Boolean =
            size > 48
    }
    private var directoryRequestId = 0L

    init {
        refreshLocalPairing()
        refreshRemovableStorage()
        pruneExpiredTrash()
        viewModelScope.launch {
            val shouldStartServer = withContext(Dispatchers.IO) {
                settings.value.serverEnabled && !container.rustLocalServer.isRunning()
            }
            if (shouldStartServer) {
                container.serverController.start()
            } else {
                container.searchEngine.rebuildLocalIndex()
            }
            container.nodeDiscovery.refreshAll()
            pollIndexProgress()
            refreshHomeInsights(waitForIndex = true)
            loadDirectory("local", "")
        }
    }

    fun rebuildLocalIndexNow() {
        lastAutoRebuildMs = SystemClock.elapsedRealtime()
        viewModelScope.launch {
            container.searchEngine.rebuildLocalIndex()
            pollIndexProgress()
        }
    }

    private fun pollIndexProgress() {
        indexPollJob?.cancel()
        indexPollJob = viewModelScope.launch {
            var wasBuilding = false
            repeat(240) { step ->
                val prog = withContext(Dispatchers.IO) {
                    container.rustLocalServer.indexProgress()
                }
                _indexProgress.value = prog
                if (prog.building) {
                    wasBuilding = true
                } else {
                    if (wasBuilding) {
                        loadHomeInsightsOnce()
                        if (_search.value.open && _search.value.hasSearchCriteria) {
                            runSearch()
                        }
                        val b = _browse.value
                        if (b.activeNodeId == "local" && b.archivePath == null &&
                            b.entries.any { it.isDirectory && !it.sizeKnown }
                        ) {
                            invalidateCacheFor("local")
                            loadDirectory("local", b.currentPath)
                        }
                    }
                    return@launch
                }
                delay(if (step < 40) 250L else 500L)
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _activeTab.value = tab
    }

    fun setSettingsOpen(open: Boolean, openTailscaleDirectly: Boolean = false) {
        _settingsInitialTailscale.value = open && openTailscaleDirectly
        _settingsOpen.value = open
    }

    fun setOtherStorageOpen(open: Boolean) {
        _otherStorageOpen.value = open
    }

    fun setOfflineOpen(open: Boolean) {
        _offlineOpen.value = open
    }

    fun setTrashOpen(open: Boolean) {
        _trashOpen.value = open
        if (!open) _trashSelectedKeys.value = emptySet()
    }

    fun toggleTrashSelection(item: TrashItem) {
        _trashSelectedKeys.update { keys ->
            if (item.key in keys) keys - item.key else keys + item.key
        }
    }

    fun selectAllTrash() {
        _trashSelectedKeys.value = _trashItems.value.map { it.key }.toSet()
    }

    fun openDuplicates() {
        _duplicates.update { it.copy(open = true) }
    }

    fun closeDuplicates() {
        _duplicates.update { it.copy(open = false, selectedKeys = emptySet()) }
    }

    fun setDuplicatesMinSize(minSizeBytes: Long) {
        _duplicates.update { it.copy(minSizeBytes = minSizeBytes) }
        if (_duplicates.value.hasScanned) scanDuplicates()
    }

    fun scanDuplicates() {
        val local = nodeById("local") ?: return
        val minBytes = _duplicates.value.minSizeBytes
        val includeHidden = settings.value.showHiddenFiles
        viewModelScope.launch {
            _duplicates.update { it.copy(isScanning = true, error = null, selectedKeys = emptySet()) }
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val reqJson = org.json.JSONObject()
                        .put("min_size_bytes", minBytes)
                        .put("include_hidden", includeHidden)
                        .put("max_groups", 200)
                        .toString()
                    val root = org.json.JSONObject(container.rustLocalServer.findDuplicates(reqJson))
                    val groupsArr = root.optJSONArray("groups") ?: org.json.JSONArray()
                    val groups = buildList {
                        for (i in 0 until groupsArr.length()) {
                            val g = groupsArr.getJSONObject(i)
                            val filesArr = g.optJSONArray("files") ?: org.json.JSONArray()
                            val files = buildList {
                                for (j in 0 until filesArr.length()) {
                                    add(container.httpClient.parseEntry(local, filesArr.getJSONObject(j)).copy(isLocal = true))
                                }
                            }
                            add(
                                DuplicateGroup(
                                    hash = g.getString("hash"),
                                    sizeBytes = g.optLong("size_bytes", 0L),
                                    wastedBytes = g.optLong("wasted_bytes", 0L),
                                    files = files,
                                ),
                            )
                        }
                    }
                    Triple(
                        groups,
                        Triple(root.optInt("total_groups", groups.size), root.optLong("total_wasted_bytes", 0L), root.optInt("files_hashed", 0)),
                        root.optLong("duration_ms", 0L),
                    )
                }
            }
            result.onSuccess { (groups, meta, durationMs) ->
                _duplicates.update {
                    it.copy(
                        hasScanned = true,
                        isScanning = false,
                        groups = groups,
                        totalGroups = meta.first,
                        totalWastedBytes = meta.second,
                        filesHashed = meta.third,
                        durationMs = durationMs,
                        error = null,
                    )
                }
            }.onFailure { err ->
                _duplicates.update {
                    it.copy(hasScanned = true, isScanning = false, error = err.message ?: "Scan failed")
                }
            }
        }
    }

    fun toggleDuplicateSelection(item: FileItem) {
        _duplicates.update { s ->
            val next = if (item.key in s.selectedKeys) s.selectedKeys - item.key else s.selectedKeys + item.key
            s.copy(selectedKeys = next)
        }
    }

    fun keepOneInDuplicateGroup(group: DuplicateGroup, keepNewest: Boolean) {
        val sorted = if (keepNewest) {
            group.files.sortedByDescending { it.modifiedEpochMs }
        } else {
            group.files.sortedBy { it.modifiedEpochMs }
        }
        val groupKeys = group.files.map { it.key }.toSet()
        val extras = sorted.drop(1).map { it.key }.toSet()
        _duplicates.update { s -> s.copy(selectedKeys = (s.selectedKeys - groupKeys) + extras) }
    }

    fun selectAllDuplicateExtras(keepNewest: Boolean) {
        val selected = buildSet {
            for (group in _duplicates.value.groups) {
                val sorted = if (keepNewest) {
                    group.files.sortedByDescending { it.modifiedEpochMs }
                } else {
                    group.files.sortedBy { it.modifiedEpochMs }
                }
                sorted.drop(1).forEach { add(it.key) }
            }
        }
        _duplicates.update { it.copy(selectedKeys = selected) }
    }

    fun deleteSelectedDuplicates() {
        val st = _duplicates.value
        val items = st.groups.flatMap { it.files }.filter { it.key in st.selectedKeys }
        if (items.isEmpty()) return
        _duplicates.update { it.copy(selectedKeys = emptySet()) }
        container.transferQueue.runBatchOperation(
            kind = TransferKind.TRASH,
            title = "Moving ${FormatUtils.plural(items.size, "item")} to Trash",
            items = items,
            labelOf = { it.name },
            sizeOf = { it.sizeBytes },
            work = { item ->
                if (canMoveToTrash(item)) moveOneToTrash(item)
                else container.storageEngine.deleteEntries(nodeById("local") ?: error("local missing"), listOf(item)).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor("local")
                refreshHomeInsights()
                scanDuplicates()
                showMessage(formatTransferSummary("Moved to Trash", summary))
            },
        )
    }

    fun clearTrashSelection() {
        _trashSelectedKeys.value = emptySet()
    }

    fun canMoveToTrash(item: FileItem): Boolean {
        if (!item.isLocal) return false
        val clean = item.path.trim('/')
        if (!clean.contains('/')) return false
        if (clean == "root" || clean.startsWith("root/")) return false
        if (clean.split('/').any { it == TRASH_DIR_NAME }) return false
        return true
    }

    private fun saveTrashList(next: List<TrashItem>) {
        _trashItems.value = next
        container.prefs.saveTrashItems(next)
    }

    private val preparedTrashRoots = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    private fun moveOneToTrash(item: FileItem) {
        val clean = item.path.trim('/')
        val rootId = clean.substringBefore('/')
        val parentPath = clean.substringBeforeLast('/', "")
        val trashRootPath = "$rootId/$TRASH_DIR_NAME"
        val entryId = "${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
        val trashDirPath = "$trashRootPath/$entryId"
        val trashPath = "$trashDirPath/${item.name}"

        if (preparedTrashRoots.add(rootId)) {
            container.rustLocalServer.createLocalFolder(rootId, TRASH_DIR_NAME)
            container.rustLocalServer.resolveLocalFile(trashRootPath)?.let { absDir ->
                runCatching { File(absDir, ".nomedia").createNewFile() }
            }
        }
        container.rustLocalServer.createLocalFolder(trashRootPath, entryId)
        container.rustLocalServer.renameLocal(clean, trashPath)

        val record = TrashItem(
            id = entryId,
            rootId = rootId,
            originalPath = clean,
            originalParentPath = parentPath,
            trashPath = trashPath,
            trashDirPath = trashDirPath,
            name = item.name,
            isDirectory = item.isDirectory,
            sizeBytes = item.sizeBytes,
            mimeType = item.mimeType,
            category = item.category,
            deletedAtEpochMs = System.currentTimeMillis(),
            modifiedEpochMs = item.modifiedEpochMs,
        )
        saveTrashList(listOf(record) + _trashItems.value)
    }

    private fun ensureLocalFolderPath(virtualPath: String) {
        val parts = virtualPath.trim('/').split('/').filter { it.isNotEmpty() }
        if (parts.size < 2) return
        var cur = parts[0]
        for (i in 1 until parts.size) {
            val next = "$cur/${parts[i]}"
            if (container.rustLocalServer.resolveLocalFile(next) == null) {
                container.rustLocalServer.createLocalFolder(cur, parts[i])
            }
            cur = next
        }
    }

    private fun uniqueRestorePath(parentPath: String, rawName: String): String {
        val existingNames = runCatching {
            val raw = org.json.JSONObject(container.rustLocalServer.listLocal(parentPath, true, false))
            val arr = raw.optJSONArray("entries") ?: org.json.JSONArray()
            buildSet {
                for (i in 0 until arr.length()) add(arr.getJSONObject(i).getString("name"))
            }
        }.getOrDefault(emptySet())
        if (rawName !in existingNames) return "$parentPath/$rawName"
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ""
        var n = 1
        while (n <= 500) {
            val candidate = "$stem ($n)$ext"
            if (candidate !in existingNames) return "$parentPath/$candidate"
            n++
        }
        return "$parentPath/${stem}_${System.currentTimeMillis()}$ext"
    }

    fun restoreTrashItems(items: List<TrashItem>) {
        if (items.isEmpty()) return
        clearTrashSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.RESTORE,
            title = "Restoring ${FormatUtils.plural(items.size, "item")}",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { t ->
                ensureLocalFolderPath(t.originalParentPath)
                val targetPath = uniqueRestorePath(t.originalParentPath, t.name)
                container.rustLocalServer.renameLocal(t.trashPath, targetPath)
                runCatching { container.rustLocalServer.deleteLocal(t.trashDirPath) }
                saveTrashList(_trashItems.value.filterNot { it.id == t.id })
            },
            onFinished = { summary ->
                invalidateCacheFor("local")
                reloadCurrentFolder()
                refreshHomeInsights()
                showMessage(formatTransferSummary("Restored", summary))
            },
        )
    }

    fun deleteTrashItemsPermanently(items: List<TrashItem>) {
        if (items.isEmpty()) return
        clearTrashSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.DELETE,
            title = "Deleting ${FormatUtils.plural(items.size, "item")} permanently",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { t ->
                runCatching { container.rustLocalServer.deleteLocal(t.trashDirPath) }
                    .onFailure { err ->
                        val msg = err.message.orEmpty()
                        if (!msg.contains("not found", ignoreCase = true) && !msg.contains("No such file", ignoreCase = true)) {
                            throw err
                        }
                    }
                saveTrashList(_trashItems.value.filterNot { it.id == t.id })
            },
            onFinished = { summary ->
                invalidateCacheFor("local")
                showMessage(formatTransferSummary("Deleted permanently", summary))
            },
        )
    }

    fun emptyTrash() {
        val all = _trashItems.value
        if (all.isEmpty()) return
        deleteTrashItemsPermanently(all)
    }

    fun refreshRemovableStorage() {
        viewModelScope.launch {
            val vols = withContext(Dispatchers.IO) {
                RemovableStorageDetector.detect(container.appContext)
            }
            _removableVolumes.value = vols
            // Register newly mounted SD/USB roots so Rust can browse and search them.
            val current = sharedRoots.value
            val knownPaths = current.map { it.path.trimEnd('/') }.toSet()
            val added = vols.filter { it.path.trimEnd('/') !in knownPaths }.map { it.toSharedRoot(enabled = true) }
            if (added.isNotEmpty()) {
                container.updateSharedRoots(current + added)
                container.searchEngine.rebuildLocalIndex()
                refreshHomeInsights(waitForIndex = true)
            }
        }
    }

    fun refreshHomeInsights(waitForIndex: Boolean = false) {
        homeInsightsJob?.cancel()
        homeInsightsJob = viewModelScope.launch {
            val initialCount = withContext(Dispatchers.IO) {
                runCatching { container.rustLocalServer.indexCount() }.getOrDefault(0uL)
            }
            if (initialCount > 0uL || !waitForIndex) {
                loadHomeInsightsOnce()
            }
            if (!waitForIndex) return@launch
            var lastCount = initialCount
            // Poll while the Rust snapshot loads and the background scan completes.
            repeat(40) { step ->
                delay(if (step < 10) 250L else 500L)
                val curCount = withContext(Dispatchers.IO) {
                    runCatching { container.rustLocalServer.indexCount() }.getOrDefault(lastCount)
                }
                if (curCount != lastCount && curCount > 0uL) {
                    lastCount = curCount
                    loadHomeInsightsOnce()
                }
            }
            if (lastCount == 0uL) {
                loadHomeInsightsOnce()
            }
        }
    }

    private suspend fun loadHomeInsightsOnce() {
        val local = nodeById("local") ?: return
        val includeHidden = settings.value.showHiddenFiles
        val stats = mutableMapOf<HomeCategory, CategoryStat>()
        val defaultEx = settings.value.defaultSearchExclusions
        for (cat in HomeCategory.entries) {
            val res = container.searchEngine.search(
                SearchRequest(
                    query = "",
                    mode = SearchMode.LITERAL,
                    scope = SearchScope.DEVICE,
                    nodeId = local.id,
                    entryFilter = cat.entryFilter,
                    excludeRules = defaultEx,
                    includeHidden = includeHidden,
                    limit = 1,
                ),
                local,
                "",
            )
            if (res.error == null) {
                stats[cat] = CategoryStat(count = res.totalMatches, sizeBytes = res.totalSizeBytes)
            }
        }
        _categoryStats.value = stats

        val st = settings.value
        val maxAgeDays = st.recentMaxAgeDays.coerceIn(1, 365)
        val excludedPaths = st.recentExcludedPaths.map { it.trim('/') }.filter { it.isNotEmpty() }
        val recentRes = container.searchEngine.search(
            SearchRequest(
                query = "",
                mode = SearchMode.LITERAL,
                scope = SearchScope.DEVICE,
                nodeId = local.id,
                entryFilter = SearchEntryFilter.FILES,
                extensions = st.recentIncludedExtensions,
                excludeExtensions = st.recentExcludedExtensions,
                excludeRules = defaultEx,
                modifiedFilter = SearchModifiedFilter.RELATIVE,
                dateDirection = com.alyssis.meshfiles.data.contracts.DateFilterDirection.LAST,
                dateAmount = maxAgeDays,
                dateUnit = com.alyssis.meshfiles.data.contracts.DateFilterUnit.DAYS,
                sort = "modified_desc",
                includeHidden = includeHidden,
                limit = if (excludedPaths.isEmpty()) 20 else 80,
            ),
            local,
            "",
        )
        if (recentRes.error == null) {
            _recentFiles.value = recentRes.hits
                .map { it.item }
                .filter { item ->
                    !item.isDirectory &&
                        excludedPaths.none { ex -> item.path == ex || item.path.startsWith("$ex/") }
                }
                .sortedByDescending { it.modifiedEpochMs }
                .take(10)
        }
    }

    fun openCategory(category: HomeCategory) {
        val (savedField, savedAsc) = categorySorts[category] ?: (SortField.MODIFIED to false)
        _category.value = CategoryUiState(
            open = true,
            category = category,
            gridView = category == HomeCategory.IMAGES || category == HomeCategory.VIDEOS,
            sortField = savedField,
            sortAscending = savedAsc,
            currentLimit = 200,
            isLoading = true,
        )
        reloadCategory()
    }

    fun loadMoreCategory() {
        val current = _category.value
        if (!current.open || current.isLoading || current.isLoadingMore || !current.hasMore) return
        val nextLimit = when {
            current.currentLimit < 1_000 -> 1_000
            current.currentLimit < 3_000 -> 3_000
            else -> 10_000
        }
        reloadCategory(limitOverride = nextLimit, appendMode = true)
    }

    fun closeCategory() {
        _category.update { it.copy(open = false, selectedKeys = emptySet()) }
    }

    fun toggleCategoryGrid() {
        _category.update { it.copy(gridView = !it.gridView) }
    }

    fun setCategorySort(field: SortField, ascending: Boolean) {
        val cat = _category.value.category
        categorySorts[cat] = field to ascending
        container.prefs.saveCategorySorts(categorySorts)
        _category.update { c ->
            c.copy(
                sortField = field,
                sortAscending = ascending,
                items = applySort(c.items, field, ascending),
            )
        }
        reloadCategory()
    }

    fun toggleCategorySelection(item: FileItem) {
        _category.update { c ->
            val next = if (item.key in c.selectedKeys) c.selectedKeys - item.key else c.selectedKeys + item.key
            c.copy(selectedKeys = next)
        }
    }

    fun selectAllCategory() {
        _category.update { c -> c.copy(selectedKeys = c.items.map { it.key }.toSet()) }
    }

    fun clearCategorySelection() {
        _category.update { it.copy(selectedKeys = emptySet()) }
    }

    fun deleteCategorySelected(permanent: Boolean = false) {
        val c = _category.value
        val items = c.items.filter { it.key in c.selectedKeys }
        val local = nodeById("local") ?: return
        if (items.isEmpty()) return
        clearCategorySelection()
        val useTrash = !permanent && items.all { canMoveToTrash(it) }
        container.transferQueue.runBatchOperation(
            kind = if (useTrash) TransferKind.TRASH else TransferKind.DELETE,
            title = if (useTrash) "Moving ${FormatUtils.plural(items.size, "item")} to Trash"
            else "Deleting ${FormatUtils.plural(items.size, "item")} permanently",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                if (useTrash) moveOneToTrash(item)
                else container.storageEngine.deleteEntries(local, listOf(item)).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(local.id)
                reloadCategory()
                refreshHomeInsights()
                showMessage(formatTransferSummary(if (useTrash) "Moved to Trash" else "Deleted", summary))
            },
        )
    }

    fun reloadCategory(limitOverride: Int? = null, appendMode: Boolean = false) {
        val current = _category.value
        val local = nodeById("local") ?: return
        val reqLimit = (limitOverride ?: current.currentLimit).coerceIn(200, 10_000)
        val sortParam = when (current.sortField) {
            SortField.MODIFIED -> if (current.sortAscending) "modified_asc" else "modified_desc"
            SortField.SIZE -> if (current.sortAscending) "size_asc" else "size_desc"
            SortField.NAME -> if (current.sortAscending) "name_asc" else "name_desc"
        }
        viewModelScope.launch {
            _category.update {
                if (appendMode) it.copy(isLoadingMore = true, error = null)
                else it.copy(isLoading = true, error = null)
            }
            val res = container.searchEngine.search(
                SearchRequest(
                    query = "",
                    mode = SearchMode.LITERAL,
                    scope = SearchScope.DEVICE,
                    nodeId = local.id,
                    entryFilter = current.category.entryFilter,
                    excludeRules = settings.value.defaultSearchExclusions,
                    sort = sortParam,
                    limit = reqLimit,
                    includeHidden = settings.value.showHiddenFiles,
                ),
                local,
                "",
            )
            val ordered = applySort(res.hits.map { it.item }, current.sortField, current.sortAscending)
            _category.update { c ->
                if (!c.open || c.category != current.category) c
                else c.copy(
                    items = ordered,
                    totalCount = res.totalMatches.coerceAtLeast(ordered.size),
                    currentLimit = reqLimit,
                    isLoading = false,
                    isLoadingMore = false,
                    error = res.error,
                )
            }
        }
    }

    fun clearSnackbar() {
        _snackbar.value = null
    }

    fun showMessage(msg: String) {
        _snackbar.value = msg
    }

    fun nodeById(id: String): MeshNode? = nodes.value.firstOrNull { it.id == id }

    fun activeNode(): MeshNode? = nodeById(_browse.value.activeNodeId) ?: nodes.value.firstOrNull()

    fun refreshPeers() {
        viewModelScope.launch {
            container.nodeDiscovery.refreshAll()
            showMessage("Mesh status refreshed")
        }
    }

    private suspend fun triggerThrottledLocalRebuild(minIntervalMs: Long = 3_000L): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - lastAutoRebuildMs < minIntervalMs) return false
        lastAutoRebuildMs = now
        container.searchEngine.rebuildLocalIndex()
        pollIndexProgress()
        return true
    }

    fun onAppResumed() {
        refreshRemovableStorage()
        pruneExpiredTrash()
        val local = nodes.value.firstOrNull { it.isLocal } ?: return
        viewModelScope.launch {
            refreshHomeInsights(waitForIndex = true)
            val grantedReindex = withContext(Dispatchers.IO) {
                container.rustLocalServer.reindexAfterStorageAccessGranted()
            }
            if (grantedReindex) {
                lastAutoRebuildMs = SystemClock.elapsedRealtime()
                container.nodeDiscovery.refreshAll()
            } else {
                triggerThrottledLocalRebuild(3_000L)
            }
            val current = _browse.value
            invalidateCacheFor(local.id)
            if (current.activeNodeId != local.id) {
                invalidateCacheFor(current.activeNodeId)
                nodeById(current.activeNodeId)?.let { active ->
                    container.searchEngine.triggerRemoteIndexRebuild(active)
                }
            }
            val activeArchive = current.archivePath
            if (activeArchive != null) {
                refreshArchiveInPlace(current.activeNodeId, activeArchive, current.archiveInnerPath)
            } else {
                loadDirectory(current.activeNodeId, current.currentPath)
            }
            if (_search.value.open) {
                runSearch()
                scheduleSearchFollowUpRefresh()
            }
        }
    }

    suspend fun testPeer(address: String, port: Int, token: String): Result<MeshNode> =
        container.nodeDiscovery.testPeer(address, port, token)

    fun upsertPeer(node: MeshNode) {
        viewModelScope.launch {
            container.nodeDiscovery.upsertPeer(node)
            showMessage("Saved ${node.alias}")
        }
    }

    fun removePeer(nodeId: String) {
        viewModelScope.launch {
            container.nodeDiscovery.removePeer(nodeId)
            if (_browse.value.activeNodeId == nodeId) {
                openFolder("local", "")
            }
            showMessage("Peer removed")
        }
    }

    fun openFolder(nodeId: String, path: String) {
        _activeTab.value = AppTab.BROWSE
        _browse.update {
            val keepSelection = it.activeNodeId == nodeId && !it.isInArchive
            it.copy(
                selectedKeys = if (keepSelection) it.selectedKeys else emptySet(),
                selectedItemsByKey = if (keepSelection) it.selectedItemsByKey else emptyMap(),
                excludedSelectionKeys = if (keepSelection) it.excludedSelectionKeys else emptySet(),
                excludedItemsByKey = if (keepSelection) it.excludedItemsByKey else emptyMap(),
                archivePath = null,
                archiveInnerPath = "",
            )
        }
        viewModelScope.launch { loadDirectory(nodeId, path) }
    }

    fun goHome() {
        _browse.update {
            it.copy(
                selectedKeys = emptySet(),
                selectedItemsByKey = emptyMap(),
                excludedSelectionKeys = emptySet(),
                excludedItemsByKey = emptyMap(),
                archivePath = null,
                archiveInnerPath = "",
            )
        }
        _activeTab.value = AppTab.HOME
    }

    fun switchBrowseNode(node: MeshNode) = openFolder(node.id, "")

    fun openArchive(nodeId: String, archivePath: String, innerPath: String = "") {
        val node = nodeById(nodeId) ?: return
        val cleanInner = innerPath.trim('/')
        _activeTab.value = AppTab.BROWSE
        _browse.update {
            val sameArchive = it.activeNodeId == nodeId && it.archivePath == archivePath
            it.copy(
                activeNodeId = nodeId,
                archivePath = archivePath,
                archiveInnerPath = cleanInner,
                selectedKeys = if (sameArchive) it.selectedKeys else emptySet(),
                selectedItemsByKey = if (sameArchive) it.selectedItemsByKey else emptyMap(),
                excludedSelectionKeys = if (sameArchive) it.excludedSelectionKeys else emptySet(),
                excludedItemsByKey = if (sameArchive) it.excludedItemsByKey else emptyMap(),
                isLoading = true,
                error = null,
            )
        }
        viewModelScope.launch {
            container.storageEngine.listArchive(node, archivePath, cleanInner, settings.value.showHiddenFiles)
                .onSuccess { entries ->
                    _browse.update { state ->
                        state.copy(
                            entries = applySort(entries, state.sortField, state.sortAscending),
                            isLoading = false,
                            error = null,
                        )
                    }
                }
                .onFailure { err ->
                    _browse.update {
                        it.copy(isLoading = false, error = err.message ?: "Unable to read archive")
                    }
                }
        }
    }

    /** Silently revalidates an open archive view without resetting scroll, selection, or archive state. */
    private suspend fun refreshArchiveInPlace(nodeId: String, archivePath: String, innerPath: String) {
        val node = nodeById(nodeId) ?: return
        val cleanInner = innerPath.trim('/')
        container.storageEngine.listArchive(node, archivePath, cleanInner, settings.value.showHiddenFiles)
            .onSuccess { entries ->
                _browse.update { state ->
                    if (state.activeNodeId != nodeId || state.archivePath != archivePath || state.archiveInnerPath != cleanInner) {
                        state
                    } else {
                        val sorted = applySort(entries, state.sortField, state.sortAscending)
                        if (state.entries == sorted) state else state.copy(entries = sorted, error = null)
                    }
                }
            }
            .onFailure {
                // Only leave the archive view if it can no longer be read (e.g. deleted externally).
                val current = _browse.value
                if (current.activeNodeId == nodeId && current.archivePath == archivePath) {
                    loadDirectory(nodeId, current.currentPath)
                }
            }
    }

    fun reloadCurrentFolder() {
        val b = _browse.value
        val arc = b.archivePath
        if (arc != null) openArchive(b.activeNodeId, arc, b.archiveInnerPath)
        else viewModelScope.launch { loadDirectory(b.activeNodeId, b.currentPath) }
    }

    fun refreshCurrentFolder() {
        val b = _browse.value
        val arc = b.archivePath
        if (arc != null) {
            openArchive(b.activeNodeId, arc, b.archiveInnerPath)
            return
        }
        val node = nodeById(b.activeNodeId) ?: return
        viewModelScope.launch {
            invalidateCacheFor(node.id)
            if (node.isLocal) {
                ShizukuConnector.clearSizeCache()
                lastAutoRebuildMs = SystemClock.elapsedRealtime()
                container.searchEngine.rebuildLocalIndex()
                pollIndexProgress()
            } else {
                container.searchEngine.triggerRemoteIndexRebuild(node)
            }
            loadDirectory(b.activeNodeId, b.currentPath, forceRefresh = true)
            if (_search.value.open) runSearch()
        }
    }

    private var folderCountJob: Job? = null
    private var folderSizeJob: Job? = null

    private suspend fun loadDirectory(nodeId: String, path: String, forceRefresh: Boolean = false) {
        folderCountJob?.cancel()
        val node = nodeById(nodeId) ?: return
        val clean = path.trim('/')
        val includeHidden = settings.value.showHiddenFiles
        val cacheKey = "$nodeId::$clean::$includeHidden"
        val requestId = ++directoryRequestId
        val cached = synchronized(directoryCache) { directoryCache[cacheKey] }
        val paintStarted = System.nanoTime()
        val labels = if (node.isLocal) buildRootLabels() else emptyMap()
        _browse.update {
            it.copy(
                activeNodeId = nodeId,
                currentPath = clean,
                archivePath = null,
                archiveInnerPath = "",
                rootLabels = labels,
                entries = cached?.let { list -> applySort(list, it.sortField, it.sortAscending) } ?: it.entries,
                isLoading = cached == null,
                isRefreshing = forceRefresh || (cached != null && !node.isLocal),
                error = null,
            )
        }
        if (cached != null && BuildConfig.DEBUG) {
            Log.d("MeshFilesBrowse", "cached paint ready ${(System.nanoTime() - paintStarted) / 1_000_000} ms path=$clean")
        }
        val refreshStarted = System.nanoTime()
        val res = container.storageEngine.listDirectory(node, clean, includeHidden)

        if (requestId != directoryRequestId) return
        res.onSuccess { list ->
            if (!node.isLocal && !node.id.startsWith("demo_") && BuildConfig.DEBUG) {
                val outcome = if (cached != null && cached == list) "unchanged" else "updated"
                Log.d(
                    "MeshFilesBrowse",
                    "remote revalidation ${(System.nanoTime() - refreshStarted) / 1_000_000} ms outcome=$outcome path=$clean",
                )
            }
            // Local folders arrive without item counts (that would cost a readdir each). Reuse the
            // previous count while the folder's mtime is unchanged, then fill the rest in the background.
            val withCounts = if (node.isLocal) carryOverFolderCounts(cached, list) else list
            val merged = mergeDirectoryEntries(cached, withCounts)
            synchronized(directoryCache) { directoryCache[cacheKey] = merged }
            _browse.update { state ->
                if (requestId != directoryRequestId) return@update state
                state.copy(
                    entries = if (cached != null && cached == merged) state.entries
                    else applySort(merged, state.sortField, state.sortAscending),
                    isLoading = false,
                    isRefreshing = false,
                    error = null,
                )
            }
            if (node.isLocal && clean != "root" && !clean.startsWith("root/")) {
                fillLocalFolderCounts(node, cacheKey, requestId, merged, includeHidden)
            }
            if (node.isLocal && (clean == "internal/Android" ||
                    clean.startsWith("internal/Android/data") ||
                    clean.startsWith("internal/Android/obb"))
            ) {
                fillLocalFolderSizes(node, cacheKey, requestId, merged)
            }
        }.onFailure { err ->
            _browse.update { state ->
                if (requestId != directoryRequestId) return@update state
                state.copy(
                    isLoading = false,
                    isRefreshing = false,
                    error = err.message ?: "Unable to refresh folder",
                )
            }
        }
    }

    private fun carryOverFolderCounts(previous: List<FileItem>?, fresh: List<FileItem>): List<FileItem> {
        if (previous.isNullOrEmpty()) return fresh
        val old = previous.associateBy { it.key }
        return fresh.map { item ->
            if (!item.isDirectory || item.childCount != null) {
                item
            } else {
                old[item.key]
                    ?.takeIf { it.childCount != null && it.modifiedEpochMs == item.modifiedEpochMs }
                    ?.let { item.copy(childCount = it.childCount) }
                    ?: item
            }
        }
    }

    /** Fills missing folder item counts in small batches after the list is already on screen. */
    private fun fillLocalFolderCounts(
        node: MeshNode,
        cacheKey: String,
        requestId: Long,
        entries: List<FileItem>,
        includeHidden: Boolean,
    ) {
        val pending = entries.filter { it.isDirectory && it.childCount == null }
        if (pending.isEmpty()) return
        folderCountJob = viewModelScope.launch {
            val started = System.nanoTime()
            var filled = 0
            for (batch in pending.chunked(24)) {
                if (requestId != directoryRequestId) return@launch // user already moved on
                val counts = container.storageEngine.fillFolderCounts(node, batch, includeHidden)
                if (counts.isEmpty()) continue
                filled += counts.size
                fun List<FileItem>.withCounts() =
                    map { e -> counts[e.key]?.let { e.copy(childCount = it) } ?: e }
                _browse.update { s ->
                    if (requestId != directoryRequestId) s else s.copy(entries = s.entries.withCounts())
                }
                synchronized(directoryCache) {
                    directoryCache[cacheKey]?.let { directoryCache[cacheKey] = it.withCounts() }
                }
            }
            if (BuildConfig.DEBUG) {
                Log.d("MeshFilesBrowse", "folder counts filled $filled in ${(System.nanoTime() - started) / 1_000_000} ms path=${cacheKey.substringAfter("::")}")
            }
        }
    }

    /** Fills unknown Shizuku directory sizes (`Android/data` & `Android/obb`) asynchronously. */
    private fun fillLocalFolderSizes(
        node: MeshNode,
        cacheKey: String,
        requestId: Long,
        entries: List<FileItem>,
    ) {
        val pending = entries.filter { it.isDirectory && !it.sizeKnown }
        if (pending.isEmpty()) return
        folderSizeJob?.cancel()
        folderSizeJob = viewModelScope.launch {
            val sizes = container.storageEngine.fillFolderSizes(node, pending)
            if (sizes.isEmpty() || requestId != directoryRequestId) return@launch
            fun List<FileItem>.withSizes() =
                map { e -> sizes[e.key]?.let { e.copy(sizeBytes = it, sizeKnown = true) } ?: e }
            _browse.update { s ->
                if (requestId != directoryRequestId) s
                else {
                    val updated = s.entries.withSizes()
                    s.copy(
                        entries = if (s.sortField == SortField.SIZE) {
                            applySort(updated, s.sortField, s.sortAscending)
                        } else updated,
                    )
                }
            }
            synchronized(directoryCache) {
                directoryCache[cacheKey]?.let { directoryCache[cacheKey] = it.withSizes() }
            }
        }
    }

    private fun mergeDirectoryEntries(previous: List<FileItem>?, updated: List<FileItem>): List<FileItem> {
        if (previous == null || previous.isEmpty()) return updated
        val oldByKey = previous.associateBy { it.key }
        val merged = updated.map { item -> oldByKey[item.key]?.takeIf { it == item } ?: item }
        return if (previous == merged) previous else merged
    }

    fun navigateUp(): Boolean {
        val b = _browse.value
        if (b.isSelecting) {
            clearSelection()
            return true
        }
        val arc = b.archivePath
        if (arc != null) {
            if (b.archiveInnerPath.isNotEmpty()) {
                val parentInner = b.archiveInnerPath.substringBeforeLast('/', "")
                openArchive(b.activeNodeId, arc, parentInner)
            } else {
                openFolder(b.activeNodeId, b.currentPath)
            }
            return true
        }
        if (b.currentPath.isEmpty()) {
            _activeTab.value = AppTab.HOME
            return true
        }
        val parent = b.currentPath.substringBeforeLast('/', "")
        openFolder(b.activeNodeId, parent)
        return true
    }

    fun toggleGridView() {
        val next = !_browse.value.gridView
        _browse.update { it.copy(gridView = next) }
        container.updateSettings { it.copy(browseGridView = next) }
    }

    fun setSort(field: SortField, ascending: Boolean) {
        container.updateSettings { it.copy(browseSortField = field, browseSortAscending = ascending) }
        _browse.update { b ->
            if (b.sortField == field && b.sortAscending == ascending) b
            else b.copy(
                sortField = field,
                sortAscending = ascending,
                entries = applySort(b.entries, field, ascending),
            )
        }
    }

    fun extractArchive(
        archivePath: String,
        destinationDir: String,
        innerPaths: List<String>? = null,
        stripPrefix: String? = null,
    ) {
        val node = activeNode() ?: return
        val arcName = archivePath.substringAfterLast('/')
        val detail = if (!innerPaths.isNullOrEmpty()) {
            "Extracting ${FormatUtils.plural(innerPaths.size, "item")} from $arcName…"
        } else {
            "Extracting $arcName…"
        }
        clearSelection()
        container.transferQueue.runSingleOperation(
            kind = TransferKind.EXTRACT,
            title = "Extracting $arcName",
            detail = detail,
            work = {
                container.storageEngine.extractArchive(node, archivePath, destinationDir, innerPaths, stripPrefix)
                    .getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                if (_browse.value.archivePath == null) reloadCurrentFolder()
                showMessage(formatTransferSummary("Extracted", summary))
            },
        )
    }

    fun compressSelectedToZip(archiveName: String, excludeRegex: String? = null) {
        val node = activeNode() ?: return
        val items = selectedItems()
        if (items.isEmpty() || _browse.value.isInArchive) return
        val excludedPaths = _browse.value.excludedSelectionKeys
            .filter { it.startsWith("${node.id}::") }
            .map { it.removePrefix("${node.id}::") }
        val cleanName = archiveName.trim().let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }
        // Place the archive in the common parent of selected items (not inside a selected
        // folder the user navigated into to exclude subfolders).
        val parent = commonParentOfItems(items).ifBlank { _browse.value.currentPath }
        if (parent.isBlank()) {
            showMessage("Open a folder before creating an archive")
            return
        }
        clearSelection()
        executeCompress(
            node = node,
            items = items,
            parentPath = parent,
            archiveName = cleanName,
            excludedPaths = excludedPaths,
            excludeRegex = excludeRegex,
            fromSearch = false,
            overwrite = false,
        )
    }

    fun compressSearchSelectedToZip(archiveName: String, excludeRegex: String? = null) {
        val items = selectedSearchItems()
        val node = items.map { it.nodeId }.distinct().singleOrNull()?.let(::nodeById) ?: return
        val firstParent = commonParentOfItems(items)
            .ifBlank { items.firstOrNull()?.path?.substringBeforeLast('/', "").orEmpty() }
        if (firstParent.isBlank()) {
            showMessage("Cannot compress root items directly")
            return
        }
        val cleanName = archiveName.trim().let { if (it.endsWith(".zip", ignoreCase = true)) it else "$it.zip" }
        clearSearchSelection()
        executeCompress(
            node = node,
            items = items,
            parentPath = firstParent,
            archiveName = cleanName,
            excludedPaths = emptyList(),
            excludeRegex = excludeRegex,
            fromSearch = true,
            overwrite = false,
        )
    }

    fun dismissCompressConflict() {
        _compressConflict.value = null
    }

    fun resolveCompressConflict(policy: ConflictPolicy) {
        val req = _compressConflict.value ?: return
        _compressConflict.value = null
        val node = nodeById(req.nodeId) ?: return
        when (policy) {
            ConflictPolicy.REPLACE -> executeCompress(
                node = node,
                items = req.items,
                parentPath = req.parentPath,
                archiveName = req.archiveName,
                excludedPaths = req.excludedPaths,
                excludeRegex = req.excludeRegex,
                fromSearch = req.fromSearch,
                overwrite = true,
            )
            ConflictPolicy.KEEP_BOTH -> viewModelScope.launch {
                val uniqueName = pickUniqueZipName(node, req.parentPath, req.archiveName)
                executeCompress(
                    node = node,
                    items = req.items,
                    parentPath = req.parentPath,
                    archiveName = uniqueName,
                    excludedPaths = req.excludedPaths,
                    excludeRegex = req.excludeRegex,
                    fromSearch = req.fromSearch,
                    overwrite = false,
                )
            }
            ConflictPolicy.SKIP, ConflictPolicy.ASK -> Unit
        }
    }

    private fun executeCompress(
        node: MeshNode,
        items: List<FileItem>,
        parentPath: String,
        archiveName: String,
        excludedPaths: List<String>,
        excludeRegex: String?,
        fromSearch: Boolean,
        overwrite: Boolean,
    ) {
        val destZip = "$parentPath/$archiveName"
        var conflictHit = false
        container.transferQueue.runSingleOperation(
            kind = TransferKind.COMPRESS,
            title = "Compressing to $archiveName",
            detail = "${FormatUtils.plural(items.size, "item")}…",
            work = {
                val res = container.storageEngine.compressToZip(
                    node, items, destZip, excludedPaths, excludeRegex, overwrite,
                )
                val err = res.exceptionOrNull()
                if (err != null && !overwrite && isArchiveConflictError(err)) {
                    conflictHit = true
                    0
                } else {
                    res.getOrThrow()
                    items.size
                }
            },
            onFinished = { summary ->
                if (conflictHit) {
                    _compressConflict.value = CompressConflict(
                        nodeId = node.id,
                        items = items,
                        parentPath = parentPath,
                        archiveName = archiveName,
                        excludedPaths = excludedPaths,
                        excludeRegex = excludeRegex,
                        fromSearch = fromSearch,
                    )
                    return@runSingleOperation
                }
                invalidateCacheFor(node.id)
                if (fromSearch) runSearch() else reloadCurrentFolder()
                showMessage(
                    if (summary.failed > 0) summary.firstError ?: "Compression failed"
                    else if (overwrite) "Replaced $archiveName"
                    else "Created $archiveName",
                )
            },
        )
    }

    private fun isArchiveConflictError(t: Throwable): Boolean {
        if (t is com.alyssis.meshfiles.data.rust.MeshHttpClient.HttpStatusException && t.code == 409) {
            return true
        }
        val msg = t.message.orEmpty()
        return msg.contains("already exists", ignoreCase = true)
    }

    private fun commonParentOfItems(items: List<FileItem>): String {
        val parents = items.map { it.path.trim('/').substringBeforeLast('/', "") }
            .filter { it.isNotEmpty() }
        if (parents.isEmpty()) return ""
        var common = parents.first().split('/').filter { it.isNotEmpty() }
        for (p in parents.drop(1)) {
            val parts = p.split('/').filter { it.isNotEmpty() }
            var i = 0
            while (i < common.size && i < parts.size && common[i] == parts[i]) i++
            common = common.take(i)
            if (common.isEmpty()) return ""
        }
        return common.joinToString("/")
    }

    private suspend fun pickUniqueZipName(node: MeshNode, parentPath: String, rawName: String): String {
        val existing = container.storageEngine.listDirectory(node, parentPath, includeHidden = true)
            .getOrNull()
            ?.map { it.name.lowercase() }
            ?.toSet()
            .orEmpty()
        if (rawName.lowercase() !in existing) return rawName
        val dot = rawName.lastIndexOf('.')
        val stem = if (dot > 0) rawName.substring(0, dot) else rawName
        val ext = if (dot > 0) rawName.substring(dot) else ".zip"
        var n = 1
        while (n <= 500) {
            val candidate = "$stem ($n)$ext"
            if (candidate.lowercase() !in existing) return candidate
            n++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    fun openArchiveEntry(context: Context, item: FileItem, fromList: List<FileItem>) {
        val arc = _browse.value.archivePath ?: return
        if (item.isDirectory) {
            openArchive(item.nodeId, arc, item.path)
            return
        }
        if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
            val mediaItems = fromList.filter {
                !it.isDirectory && (it.category == MediaCategory.Images || it.category == MediaCategory.Videos)
            }
            val list = if (mediaItems.isEmpty()) listOf(item) else mediaItems
            val idx = list.indexOfFirst { it.key == item.key }.coerceAtLeast(0)
            _gallery.value = GalleryUiState(
                open = true,
                nodeId = item.nodeId,
                archivePath = arc,
                items = list,
                initialIndex = idx,
                activeIndex = idx,
            )
            onGalleryPageChanged(idx)
            return
        }
        val node = nodeById(item.nodeId) ?: return
        viewModelScope.launch {
            container.storageEngine.extractArchiveEntryLocal(node, arc, item.path)
                .onSuccess { file -> openLocalFileExternally(context, file, item.mimeType, item.name) }
                .onFailure { showMessage(it.message ?: "Unable to open archive entry") }
        }
    }

    fun toggleSelection(item: FileItem) {
        _browse.update { b ->
            val hasSelectedAncestor = b.selectedItemsByKey.values.any { anc ->
                anc.isDirectory && anc.nodeId == item.nodeId && item.path.startsWith("${anc.path}/")
            }
            if (hasSelectedAncestor) {
                val removingEx = item.key in b.excludedSelectionKeys
                val nextEx = if (removingEx) {
                    b.excludedSelectionKeys - item.key
                } else {
                    b.excludedSelectionKeys + item.key
                }
                val nextExItems = if (removingEx) {
                    b.excludedItemsByKey - item.key
                } else {
                    // Absorbing descendants of a newly excluded folder keeps subtraction clean.
                    val pruned = if (item.isDirectory) {
                        b.excludedItemsByKey.filterNot { (k, _) ->
                            k.startsWith("${item.nodeId}::${item.path}/")
                        }
                    } else b.excludedItemsByKey
                    pruned + (item.key to item)
                }
                val nextExKeys = if (!removingEx && item.isDirectory) {
                    nextEx.filterNot { ex -> ex.startsWith("${item.nodeId}::${item.path}/") }.toSet()
                } else nextEx
                return@update b.copy(
                    excludedSelectionKeys = nextExKeys,
                    excludedItemsByKey = nextExItems,
                )
            }

            val removing = b.selectedKeys.contains(item.key)
            if (removing) {
                val nextEx = b.excludedSelectionKeys.filterNot { ex ->
                    ex.startsWith("${item.nodeId}::${item.path}/")
                }.toSet()
                val nextExItems = b.excludedItemsByKey.filterKeys { it in nextEx }
                b.copy(
                    selectedKeys = b.selectedKeys - item.key,
                    selectedItemsByKey = b.selectedItemsByKey - item.key,
                    excludedSelectionKeys = nextEx,
                    excludedItemsByKey = nextExItems,
                )
            } else {
                // Selecting a folder absorbs any previously selected descendants inside it.
                val absorbedKeys = if (item.isDirectory) {
                    b.selectedItemsByKey.values
                        .filter { it.nodeId == item.nodeId && it.path.startsWith("${item.path}/") }
                        .map { it.key }
                        .toSet()
                } else emptySet()
                val nextEx = if (item.isDirectory) {
                    b.excludedSelectionKeys.filterNot { ex ->
                        ex == item.key || ex.startsWith("${item.nodeId}::${item.path}/")
                    }.toSet()
                } else b.excludedSelectionKeys
                val nextExItems = b.excludedItemsByKey.filterKeys { it in nextEx }
                b.copy(
                    selectedKeys = (b.selectedKeys - absorbedKeys) + item.key,
                    selectedItemsByKey = (b.selectedItemsByKey - absorbedKeys) + (item.key to item),
                    excludedSelectionKeys = nextEx,
                    excludedItemsByKey = nextExItems,
                )
            }
        }
    }

    fun selectAll() {
        _browse.update { b ->
            val currentKeys = b.entries.map { it.key }.toSet()
            b.copy(
                selectedKeys = b.selectedKeys + currentKeys,
                selectedItemsByKey = b.selectedItemsByKey + b.entries.associateBy { it.key },
                excludedSelectionKeys = b.excludedSelectionKeys - currentKeys,
                excludedItemsByKey = b.excludedItemsByKey - currentKeys,
            )
        }
    }

    fun clearSelection() {
        _browse.update {
            it.copy(
                selectedKeys = emptySet(),
                selectedItemsByKey = emptyMap(),
                excludedSelectionKeys = emptySet(),
                excludedItemsByKey = emptyMap(),
            )
        }
    }

    fun clearPendingScroll() {
        _browse.update { it.copy(pendingScrollToKey = null) }
    }

    fun goToItemPath(item: FileItem) {
        val parent = item.path.substringBeforeLast('/', "")
        closeSearch()
        closeCategory()
        _activeTab.value = AppTab.BROWSE
        _browse.update {
            it.copy(
                selectedKeys = emptySet(),
                selectedItemsByKey = emptyMap(),
                excludedSelectionKeys = emptySet(),
                excludedItemsByKey = emptyMap(),
                archivePath = null,
                archiveInnerPath = "",
                pendingScrollToKey = item.key,
            )
        }
        viewModelScope.launch { loadDirectory(item.nodeId, parent) }
    }

    fun selectedItems(): List<FileItem> {
        val b = _browse.value
        return b.selectedKeys.mapNotNull { key ->
            b.selectedItemsByKey[key] ?: b.entries.firstOrNull { it.key == key }
        }
    }

    private fun invalidateCacheFor(nodeId: String) {
        synchronized(directoryCache) {
            directoryCache.keys.removeAll { it.startsWith("${nodeId}::") }
        }
        container.httpClient.invalidateCache(nodeId)
    }

    fun createFolder(name: String) {
        val node = activeNode() ?: return
        val parent = _browse.value.currentPath
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        viewModelScope.launch {
            container.storageEngine.createFolder(node, parent, name)
                .onSuccess {
                    invalidateCacheFor(node.id)
                    showMessage("Created folder $name")
                    loadDirectory(node.id, parent)
                    if (_search.value.open) runSearch()
                }
                .onFailure { showMessage(it.message ?: "Failed to create folder") }
        }
    }

    fun renameItem(item: FileItem, newName: String) {
        val node = nodeById(item.nodeId) ?: return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        viewModelScope.launch {
            container.storageEngine.renameEntry(node, item, newName)
                .onSuccess {
                    invalidateCacheFor(node.id)
                    clearSelection()
                    clearSearchSelection()
                    showMessage("Renamed to $newName")
                    reloadCurrentFolder()
                    if (_search.value.open) runSearch()
                }
                .onFailure { showMessage(it.message ?: "Rename failed") }
        }
    }

    fun deleteSelected(permanent: Boolean = false) {
        val items = selectedItems()
        if (items.isEmpty()) return
        val node = activeNode() ?: return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        val useTrash = !permanent && items.all { canMoveToTrash(it) }
        clearSelection()
        container.transferQueue.runBatchOperation(
            kind = if (useTrash) TransferKind.TRASH else TransferKind.DELETE,
            title = if (useTrash) "Moving ${FormatUtils.plural(items.size, "item")} to Trash"
            else "Deleting ${FormatUtils.plural(items.size, "item")} permanently",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                if (useTrash) moveOneToTrash(item)
                else container.storageEngine.deleteEntries(node, listOf(item)).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                reloadCurrentFolder()
                if (_search.value.open) runSearch()
                if (node.isLocal) refreshHomeInsights()
                showMessage(formatTransferSummary(if (useTrash) "Moved to Trash" else "Deleted", summary))
            },
        )
    }

    fun copySelectedTo(destination: String) {
        val items = selectedItems()
        val node = activeNode() ?: return
        val dest = destination.trim('/')
        if (items.isEmpty() || dest.isBlank()) return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        clearSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.COPY,
            title = "Copying ${FormatUtils.plural(items.size, "item")}",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                container.storageEngine.copyEntries(node, listOf(item), dest).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                reloadCurrentFolder()
                if (_search.value.open) runSearch()
                if (node.isLocal) refreshHomeInsights()
                showMessage(formatTransferSummary("Copied", summary))
            },
        )
    }

    fun moveSelectedTo(destination: String) {
        val items = selectedItems()
        val node = activeNode() ?: return
        val dest = destination.trim('/')
        if (items.isEmpty() || dest.isBlank()) return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        clearSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.MOVE,
            title = "Moving ${FormatUtils.plural(items.size, "item")}",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                container.storageEngine.moveEntries(node, listOf(item), dest).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                reloadCurrentFolder()
                if (_search.value.open) runSearch()
                if (node.isLocal) refreshHomeInsights()
                showMessage(formatTransferSummary("Moved", summary))
            },
        )
    }

    fun saveSelectedToDownloads() {
        val items = selectedItems()
        val node = activeNode() ?: return
        if (node.isLocal || items.isEmpty()) return
        if (node.id.startsWith("demo_")) {
            showMessage("Preview mode: configure a real peer to download")
            return
        }
        clearSelection()
        container.transferQueue.downloadToDownloads(
            srcNode = node,
            items = items,
            includeHidden = settings.value.showHiddenFiles,
        ) { summary ->
            showMessage(formatTransferSummary("Saved to Downloads", summary))
        }
    }

    fun cancelTransfer() = container.transferQueue.cancel()

    fun resolveTransferConflict(policy: ConflictPolicy, applyToAll: Boolean) =
        container.transferQueue.resolveConflict(policy, applyToAll)

    fun dismissTransferProgress() = container.transferQueue.dismissProgress()

    fun setPendingShareUris(uris: List<Uri>) {
        if (uris.isNotEmpty()) _pendingShareUris.value = uris
    }

    fun clearPendingShareUris() {
        _pendingShareUris.value = emptyList()
    }

    fun openSendToDevice(srcNode: MeshNode, items: List<FileItem>) {
        if (items.isEmpty()) return
        val targets = nodes.value.filter { it.id != srcNode.id && (it.isLocal || it.isOnline) }
        if (targets.isEmpty()) {
            showMessage("No other online devices available. Pair a device under Other storage.")
            return
        }
        _sendItems.value = srcNode to items
    }

    fun closeSendToDevice() {
        _sendItems.value = null
    }

    fun sendItemsToDevice(srcNode: MeshNode, items: List<FileItem>, dstNode: MeshNode, destFolder: String) {
        if (items.isEmpty()) return
        clearSelection()
        clearSearchSelection()
        _sendItems.value = null
        container.transferQueue.copyAcrossDevices(
            srcNode = srcNode,
            dstNode = dstNode,
            items = items,
            destFolder = destFolder,
            includeHidden = settings.value.showHiddenFiles,
        ) { summary ->
            invalidateCacheFor(dstNode.id)
            if (dstNode.isLocal) {
                viewModelScope.launch { container.searchEngine.rebuildLocalIndex() }
            }
            if (_browse.value.activeNodeId == dstNode.id) {
                reloadCurrentFolder()
            }
            showMessage(formatTransferSummary(if (dstNode.isLocal) "Copied" else "Sent to ${dstNode.alias}", summary))
        }
    }

    fun uploadSharedUrisToDevice(dstNode: MeshNode, destFolder: String, uris: List<Uri>) {
        if (uris.isEmpty()) return
        clearPendingShareUris()
        container.transferQueue.uploadContentUris(
            destNode = dstNode,
            destFolder = destFolder,
            uris = uris,
        ) { summary ->
            invalidateCacheFor(dstNode.id)
            if (_browse.value.activeNodeId == dstNode.id) {
                reloadCurrentFolder()
            }
            showMessage(formatTransferSummary("Sent to ${dstNode.alias}", summary))
        }
    }

    private fun formatTransferSummary(verb: String, s: TransferSummary): String = when {
        s.cancelled -> "Transfer cancelled (${s.succeeded} completed)"
        s.succeeded == 0 && s.failed > 0 -> s.firstError ?: "Transfer failed"
        s.failed > 0 -> "$verb: ${s.succeeded} done, ${s.skipped} skipped, ${s.failed} failed"
        s.skipped > 0 -> "$verb: ${s.succeeded} done, ${s.skipped} skipped"
        else -> "$verb: ${FormatUtils.plural(s.succeeded, "file")}"
    }

    fun preloadCurrentFolder() {
        val node = activeNode() ?: return
        if (node.isLocal) return
        val path = _browse.value.currentPath
        val items = _browse.value.entries
        val files = items.filter { !it.isDirectory }
        if (files.isEmpty()) {
            showMessage("No direct files in this folder to save offline")
            return
        }
        viewModelScope.launch {
            container.prefetcher.preloadFolder(node, path, files)
            showMessage("Saving ${FormatUtils.plural(files.size, "file")} offline…")
        }
    }

    fun preloadSelected(pin: Boolean) {
        val node = activeNode() ?: return
        val items = selectedItems()
        if (node.isLocal || items.isEmpty()) return
        viewModelScope.launch {
            val files = items.filter { !it.isDirectory }
            val folders = items.filter { it.isDirectory }
            var saved = 0
            if (files.isNotEmpty()) {
                saved += container.prefetcher.preloadItems(node, files, pin = pin)
            }
            for (folder in folders) {
                val entries = container.storageEngine.listDirectory(node, folder.path, settings.value.showHiddenFiles)
                    .getOrNull().orEmpty()
                val folderFiles = entries.filter { !it.isDirectory }
                if (folderFiles.isNotEmpty()) {
                    if (pin) {
                        container.prefetcher.preloadFolder(node, folder.path, folderFiles)
                        saved += folderFiles.size
                    } else {
                        saved += container.prefetcher.preloadItems(node, folderFiles, pin = false)
                    }
                }
            }
            clearSelection()
            showMessage(
                when {
                    saved == 0 -> "No files found to ${if (pin) "pin" else "preload"}"
                    pin -> "Pinned ${FormatUtils.plural(saved, "file")} offline"
                    else -> "Preloaded ${FormatUtils.plural(saved, "file")} to temp cache"
                },
            )
        }
    }

    fun togglePinItem(item: FileItem) {
        val node = nodeById(item.nodeId) ?: return
        if (node.isLocal) return
        if (node.id.startsWith("demo_")) {
            showMessage("Preview mode: pin requires a live peer")
            return
        }
        viewModelScope.launch {
            val tier = container.prefetcher.togglePin(node, item)
            showMessage(if (tier == CacheTier.PINNED) "Pinned offline" else "Unpinned")
        }
    }

    fun cancelPreload() {
        viewModelScope.launch { container.prefetcher.cancelPreload() }
    }

    fun unpinFolder(folder: PinnedFolder) {
        viewModelScope.launch {
            container.prefetcher.unpinFolder(folder)
            showMessage("Removed ${folder.label} from offline folders")
        }
    }

    fun refreshPinnedFolder(folder: PinnedFolder) {
        val node = nodeById(folder.nodeId) ?: return
        viewModelScope.launch { container.prefetcher.refreshPinnedFolder(node, folder) }
    }

    fun clearTempCache() {
        viewModelScope.launch {
            container.prefetcher.clearTemp()
            showMessage("Temporary cache cleared")
        }
    }

    fun clearAllCache() {
        viewModelScope.launch {
            container.prefetcher.clearAll()
            showMessage("All cached and pinned items cleared")
        }
    }

    fun removeShortcut(id: String) = container.removeShortcut(id)

    fun isFolderShortcut(nodeId: String, path: String): Boolean {
        val clean = path.trim('/')
        return shortcuts.value.any { it.nodeId == nodeId && it.path.trim('/') == clean }
    }

    fun toggleFolderShortcut(nodeId: String, nodeAlias: String, path: String) {
        val clean = path.trim('/')
        if (clean.isEmpty()) return
        val existing = shortcuts.value.firstOrNull { it.nodeId == nodeId && it.path.trim('/') == clean }
        if (existing != null) {
            container.removeShortcut(existing.id)
            showMessage("Removed from shortcuts")
        } else {
            val labels = buildRootLabels()
            val label = when {
                clean == "root" -> "/"
                clean.contains('/') -> clean.substringAfterLast('/').ifBlank { "/" }
                else -> labels[clean] ?: if (clean == "internal") "Internal Storage" else clean
            }
            val id = "sc_${nodeId}_${clean.hashCode()}"
            container.addShortcut(
                PinnedShortcut(
                    id = id,
                    nodeId = nodeId,
                    nodeAlias = nodeAlias,
                    label = label,
                    path = clean,
                ),
            )
            showMessage("Added $label to shortcuts")
        }
    }

    // --- Search ---
    private fun displayNodeLabel(node: MeshNode?): String =
        if (node == null || node.isLocal) container.appContext.getString(R.string.mf_this_device)
        else node.alias

    fun formatPathDisplay(node: MeshNode?, path: String): String {
        val clean = path.trim('/')
        val nodeName = displayNodeLabel(node)
        if (clean.isEmpty()) return nodeName
        val labels = if (node?.isLocal == true) buildRootLabels() else emptyMap()
        val formatted = FormatUtils.formatDisplayPath(clean, labels)
        return if (formatted.startsWith("/")) "$nodeName $formatted" else "$nodeName / $formatted"
    }

    private fun computeSearchTargetName(scope: SearchScope, folderOverride: String? = null): String {
        val node = activeNode()
        val curPath = (folderOverride ?: _browse.value.currentPath).trim('/')
        return when (scope) {
            SearchScope.ALL -> "all devices"
            SearchScope.DEVICE -> if (node == null || node.isLocal) "this device" else node.alias
            SearchScope.FOLDER -> when {
                curPath.isEmpty() -> if (node == null || node.isLocal) "this device" else node.alias
                curPath == "root" -> "/"
                !curPath.contains('/') -> buildRootLabels()[curPath] ?: curPath
                else -> curPath.substringAfterLast('/')
            }
        }
    }

    private fun computeSearchLocationLabel(scope: SearchScope, folderOverride: String? = null): String {
        val node = activeNode()
        val curPath = folderOverride ?: _browse.value.currentPath
        return when (scope) {
            SearchScope.ALL -> container.appContext.getString(R.string.mf_all_online_devices)
            SearchScope.DEVICE -> displayNodeLabel(node)
            SearchScope.FOLDER -> formatPathDisplay(node, curPath)
        }
    }

    fun openSearch(defaultScope: SearchScope, presetEntryFilter: SearchEntryFilter = SearchEntryFilter.ALL) {
        val st = settings.value
        _search.value = SearchUiState(
            open = true,
            mode = st.defaultSearchMode,
            caseSensitive = st.defaultSearchCaseSensitive,
            scope = defaultScope,
            scopeTargetName = computeSearchTargetName(defaultScope),
            entryFilter = presetEntryFilter,
            searchFolderOverride = null,
            locationLabel = computeSearchLocationLabel(defaultScope),
            excludeRules = st.defaultSearchExclusions,
            defaultExcludeRules = st.defaultSearchExclusions,
        )
        runSearch()
        viewModelScope.launch {
            val cur = _browse.value.currentPath
            val isRoot = cur == "root" || cur.startsWith("root/")
            val localCount = withContext(Dispatchers.IO) {
                runCatching { container.rustLocalServer.indexCount() }.getOrDefault(0uL)
            }
            if (!isRoot) triggerThrottledLocalRebuild(2_000L)
            val peersToRefresh = when (defaultScope) {
                SearchScope.ALL -> nodes.value.filter { !it.isLocal && it.isOnline }
                SearchScope.DEVICE, SearchScope.FOLDER -> listOfNotNull(
                    activeNode()?.takeIf { !it.isLocal && it.isOnline },
                )
            }
            peersToRefresh.forEach { container.searchEngine.triggerRemoteIndexRebuild(it) }
            if (peersToRefresh.isNotEmpty() || (!isRoot && localCount == 0uL)) {
                scheduleSearchFollowUpRefresh()
            }
        }
    }

    private fun scheduleSearchFollowUpRefresh() {
        searchFollowUpJob?.cancel()
        searchFollowUpJob = viewModelScope.launch {
            delay(850)
            if (_search.value.open && !_search.value.isSelecting) {
                runSearch()
            }
        }
    }

    fun closeSearch() {
        searchJob?.cancel()
        searchFollowUpJob?.cancel()
        _search.update { it.copy(open = false) }
    }

    fun updateSearchQuery(q: String) {
        _search.update { it.copy(query = q) }
        runSearch()
    }

    fun setSearchMode(mode: SearchMode) {
        _search.update { it.copy(mode = mode) }
        container.updateSettings { it.copy(defaultSearchMode = mode) }
        runSearch()
    }

    fun toggleSearchCase() {
        val next = !_search.value.caseSensitive
        _search.update { it.copy(caseSensitive = next) }
        container.updateSettings { it.copy(defaultSearchCaseSensitive = next) }
        runSearch()
    }

    fun setSearchScope(scope: SearchScope) {
        _search.update {
            val override = if (scope == SearchScope.FOLDER) it.searchFolderOverride else null
            it.copy(
                scope = scope,
                scopeTargetName = computeSearchTargetName(scope, override),
                searchFolderOverride = override,
                locationLabel = computeSearchLocationLabel(scope, override),
            )
        }
        runSearch()
    }

    fun navigateIntoFolderInSearch(item: FileItem) {
        if (!item.isDirectory) return
        val node = nodeById(item.nodeId)
        val leafName = item.path.trim('/').substringAfterLast('/').ifBlank { item.name }
        _search.update {
            it.copy(
                scope = SearchScope.FOLDER,
                scopeTargetName = leafName,
                searchFolderOverride = item.path,
                locationLabel = formatPathDisplay(node, item.path),
                selectedKeys = emptySet(),
            )
        }
        runSearch()
    }

    fun setSearchEntryFilter(filter: SearchEntryFilter) {
        _search.update {
            val clearExt = filter == SearchEntryFilter.FOLDERS
            it.copy(
                entryFilter = filter,
                extensionFilter = if (clearExt) "" else it.extensionFilter,
                noExtension = if (clearExt) false else it.noExtension,
            )
        }
        runSearch()
    }

    fun setSearchModifiedFilter(
        filter: SearchModifiedFilter,
        dateEpochMs: Long? = null,
        timeMinutes: Int? = null,
    ) {
        _search.update {
            it.copy(
                modifiedFilter = filter,
                modifiedDateEpochMs = when (filter) {
                    SearchModifiedFilter.BEFORE_DATE, SearchModifiedFilter.AFTER_DATE -> dateEpochMs
                    else -> null
                },
                modifiedTimeMinutes = when (filter) {
                    SearchModifiedFilter.BEFORE_DATE, SearchModifiedFilter.AFTER_DATE -> timeMinutes
                    else -> null
                },
                dateAmount = if (filter == SearchModifiedFilter.RELATIVE) it.dateAmount ?: 7 else null,
            )
        }
        runSearch()
    }

    fun setSearchRelativeDateFilter(direction: DateFilterDirection, amount: Int?, unit: DateFilterUnit) {
        _search.update {
            val validAmt = amount?.takeIf { a -> a > 0 }
            it.copy(
                modifiedFilter = if (validAmt != null) SearchModifiedFilter.RELATIVE else SearchModifiedFilter.ANY,
                dateDirection = direction,
                dateAmount = validAmt,
                dateUnit = unit,
                modifiedDateEpochMs = null,
                modifiedTimeMinutes = null,
            )
        }
        runSearch()
    }

    fun setSearchExtensionFilter(ext: String) {
        _search.update { it.copy(extensionFilter = ext) }
        runSearch()
    }

    fun toggleSearchNoExtension() {
        _search.update {
            val next = !it.noExtension
            it.copy(
                noExtension = next,
                entryFilter = if (next && it.entryFilter == SearchEntryFilter.FOLDERS) SearchEntryFilter.FILES else it.entryFilter,
            )
        }
        runSearch()
    }

    fun setSearchExcludeQuery(raw: String) {
        _search.update { it.copy(excludeQuery = raw) }
        runSearch()
    }

    fun setSearchExcludeExtensionFilter(raw: String) {
        _search.update { it.copy(excludeExtensionFilter = raw) }
        runSearch()
    }

    fun setSearchExcludeRules(rules: List<ExcludeRule>) {
        _search.update { it.copy(excludeRules = rules) }
        runSearch()
    }

    fun setSearchExtensions(exts: List<String>) {
        _search.update { it.copy(extensionFilter = exts.joinToString(", ")) }
        runSearch()
    }

    fun recordRecentSearchExtension(rawExt: String) {
        val ext = rawExt.trim().trimStart('.').lowercase()
        if (ext.isEmpty()) return
        container.updateSettings { s ->
            val next = (listOf(ext) + s.recentSearchExtensions.filterNot { it == ext }).take(8)
            s.copy(recentSearchExtensions = next)
        }
    }

    fun setSearchMaxDepth(depth: Int?) {
        _search.update { it.copy(maxDepth = depth) }
        runSearch()
    }

    fun setSearchSort(sort: SearchSort) {
        _search.update { it.copy(sort = sort) }
        runSearch()
    }

    fun resetSearchFilters() {
        _search.update {
            it.copy(
                scope = SearchScope.ALL,
                scopeTargetName = computeSearchTargetName(SearchScope.ALL),
                searchFolderOverride = null,
                locationLabel = computeSearchLocationLabel(SearchScope.ALL),
                entryFilter = SearchEntryFilter.ALL,
                modifiedFilter = SearchModifiedFilter.ANY,
                modifiedDateEpochMs = null,
                modifiedTimeMinutes = null,
                dateDirection = DateFilterDirection.LAST,
                dateAmount = null,
                dateUnit = DateFilterUnit.DAYS,
                extensionFilter = "",
                noExtension = false,
                excludeQuery = "",
                excludeExtensionFilter = "",
                excludeRules = it.defaultExcludeRules,
                maxDepth = null,
            )
        }
        runSearch()
    }

    fun toggleSearchSelection(item: FileItem) {
        _search.update { s ->
            val next = if (item.key in s.selectedKeys) s.selectedKeys - item.key else s.selectedKeys + item.key
            s.copy(selectedKeys = next)
        }
    }

    fun toggleSearchSelectAll() {
        _search.update { s ->
            val hitKeys = s.result.hits.map { it.item.key }.toSet()
            val next = if (hitKeys.isNotEmpty() && s.selectedKeys.containsAll(hitKeys)) {
                emptySet()
            } else {
                hitKeys
            }
            s.copy(selectedKeys = next)
        }
    }

    fun clearSearchSelection() {
        _search.update { it.copy(selectedKeys = emptySet()) }
    }

    fun selectedSearchItems(): List<FileItem> {
        val keys = _search.value.selectedKeys
        return _search.value.result.hits.map { it.item }.filter { it.key in keys }
    }

    suspend fun listFoldersForPicker(node: MeshNode, path: String): Result<List<FileItem>> {
        val clean = path.trim('/')
        val includeHidden = settings.value.showHiddenFiles
        return container.storageEngine.listDirectory(node, clean, includeHidden).map { entries ->
            entries.filter { it.isDirectory }.sortedBy { it.name.lowercase() }
        }
    }

    fun createFolderForPicker(node: MeshNode, parentPath: String, name: String, onDone: (Result<FileItem>) -> Unit) {
        if (node.id.startsWith("demo_")) {
            onDone(Result.failure(IllegalStateException("Demo peer is read-only")))
            return
        }
        viewModelScope.launch {
            val res = container.storageEngine.createFolder(node, parentPath, name)
            res.onSuccess {
                invalidateCacheFor(node.id)
                if (_browse.value.activeNodeId == node.id && _browse.value.currentPath == parentPath.trim('/')) {
                    reloadCurrentFolder()
                }
            }
            onDone(res)
        }
    }

    fun deleteSearchSelected(permanent: Boolean = false) {
        val items = selectedSearchItems()
        if (items.isEmpty()) return
        if (items.any { it.nodeId.startsWith("demo_") }) {
            showMessage("Demo peer is read-only")
            return
        }
        val allTrashable = !permanent && items.all { canMoveToTrash(it) }
        val affectedNodeIds = items.map { it.nodeId }.distinct()
        clearSearchSelection()
        container.transferQueue.runBatchOperation(
            kind = if (allTrashable) TransferKind.TRASH else TransferKind.DELETE,
            title = if (allTrashable) "Moving ${FormatUtils.plural(items.size, "item")} to Trash"
            else "Deleting ${FormatUtils.plural(items.size, "item")} permanently",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                if (!permanent && canMoveToTrash(item)) {
                    moveOneToTrash(item)
                } else {
                    val node = nodeById(item.nodeId) ?: error("Device not found")
                    container.storageEngine.deleteEntries(node, listOf(item)).getOrThrow()
                }
            },
            onFinished = { summary ->
                affectedNodeIds.forEach { invalidateCacheFor(it) }
                reloadCurrentFolder()
                runSearch()
                if (affectedNodeIds.contains("local")) refreshHomeInsights()
                showMessage(formatTransferSummary(if (allTrashable) "Moved to Trash" else "Deleted", summary))
            },
        )
    }

    fun copySearchSelectedTo(destination: String) {
        val items = selectedSearchItems()
        val dest = destination.trim('/')
        if (items.isEmpty() || dest.isBlank()) return
        val nodeIds = items.map { it.nodeId }.distinct()
        if (nodeIds.size != 1) {
            showMessage("Select items from a single device to copy")
            return
        }
        val node = nodeById(nodeIds.single()) ?: return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        clearSearchSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.COPY,
            title = "Copying ${FormatUtils.plural(items.size, "item")}",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                container.storageEngine.copyEntries(node, listOf(item), dest).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                reloadCurrentFolder()
                runSearch()
                if (node.isLocal) refreshHomeInsights()
                showMessage(formatTransferSummary("Copied", summary))
            },
        )
    }

    fun moveSearchSelectedTo(destination: String) {
        val items = selectedSearchItems()
        val dest = destination.trim('/')
        if (items.isEmpty() || dest.isBlank()) return
        val nodeIds = items.map { it.nodeId }.distinct()
        if (nodeIds.size != 1) {
            showMessage("Select items from a single device to move")
            return
        }
        val node = nodeById(nodeIds.single()) ?: return
        if (node.id.startsWith("demo_")) {
            showMessage("Demo peer is read-only")
            return
        }
        clearSearchSelection()
        container.transferQueue.runBatchOperation(
            kind = TransferKind.MOVE,
            title = "Moving ${FormatUtils.plural(items.size, "item")}",
            items = items,
            labelOf = { it.name },
            sizeOf = { if (it.isDirectory) 0L else it.sizeBytes },
            work = { item ->
                container.storageEngine.moveEntries(node, listOf(item), dest).getOrThrow()
            },
            onFinished = { summary ->
                invalidateCacheFor(node.id)
                reloadCurrentFolder()
                runSearch()
                if (node.isLocal) refreshHomeInsights()
                showMessage(formatTransferSummary("Moved", summary))
            },
        )
    }

    fun saveSearchSelectedToDownloads() {
        val remoteItems = selectedSearchItems().filter { !it.isLocal }
        if (remoteItems.isEmpty()) return
        if (remoteItems.any { it.nodeId.startsWith("demo_") }) {
            showMessage("Preview mode: configure a real peer to download")
            return
        }
        val grouped = remoteItems.groupBy { it.nodeId }
        if (grouped.size == 1) {
            val (nodeId, group) = grouped.entries.first()
            val node = nodeById(nodeId) ?: return
            clearSearchSelection()
            container.transferQueue.downloadToDownloads(
                srcNode = node,
                items = group,
                includeHidden = settings.value.showHiddenFiles,
            ) { summary ->
                showMessage(formatTransferSummary("Saved to Downloads", summary))
            }
            return
        }
        showMessage("Select items from a single device to save to Downloads")
    }

    fun preloadSearchSelected(pin: Boolean) {
        val remoteItems = selectedSearchItems().filter { !it.isLocal }
        if (remoteItems.isEmpty()) return
        if (remoteItems.any { it.nodeId.startsWith("demo_") }) {
            showMessage("Preview mode: connect a live peer to cache files")
            return
        }
        viewModelScope.launch {
            remoteItems.groupBy { it.nodeId }.forEach { (nodeId, group) ->
                val node = nodeById(nodeId) ?: return@forEach
                container.prefetcher.preloadItems(node, group, pin = pin)
            }
            clearSearchSelection()
            showMessage(if (pin) "Pinned offline" else "Preloaded to temp cache")
        }
    }

    private fun runSearch() {
        searchJob?.cancel()
        val s0 = _search.value
        // Stop listing all files when there is no search query and no narrowing filter.
        if (!s0.hasSearchCriteria) {
            _search.update {
                it.copy(
                    result = SearchResultState(query = s0.query),
                    selectedKeys = emptySet(),
                )
            }
            return
        }
        searchJob = viewModelScope.launch {
            val folderPrefix = if (s0.scope == SearchScope.FOLDER) {
                s0.searchFolderOverride ?: _browse.value.currentPath
            } else {
                _browse.value.currentPath
            }
            val isRootLive = s0.scope == SearchScope.FOLDER &&
                (folderPrefix == "root" || folderPrefix.startsWith("root/"))
            delay(if (isRootLive) 250 else 80)
            val s = _search.value
            if (!s.hasSearchCriteria) {
                _search.update { it.copy(result = SearchResultState(query = s.query), selectedKeys = emptySet()) }
                return@launch
            }
            val activePrefix = if (s.scope == SearchScope.FOLDER) {
                s.searchFolderOverride ?: _browse.value.currentPath
            } else {
                _browse.value.currentPath
            }
            val node = activeNode()
            val req = SearchRequest(
                query = s.query,
                mode = s.mode,
                caseSensitive = s.caseSensitive,
                scope = s.scope,
                nodeId = node?.id,
                folderPrefix = activePrefix,
                entryFilter = s.entryFilter,
                modifiedFilter = s.modifiedFilter,
                modifiedDateEpochMs = s.modifiedDateEpochMs,
                modifiedTimeMinutes = s.modifiedTimeMinutes,
                dateDirection = s.dateDirection,
                dateAmount = s.dateAmount,
                dateUnit = s.dateUnit,
                extensions = SearchRequest.parseExtensionFilter(s.extensionFilter),
                excludeQuery = s.excludeQuery,
                excludeExtensions = SearchRequest.parseExtensionFilter(s.excludeExtensionFilter),
                excludeRules = s.excludeRules,
                noExtension = s.noExtension,
                maxDepth = s.maxDepth,
                sort = s.sort.apiValue,
                includeHidden = settings.value.showHiddenFiles,
            )
            _search.update { it.copy(result = it.result.copy(isSearching = true)) }
            val result = container.searchEngine.search(req, node, activePrefix)
            val validKeys = result.hits.mapTo(HashSet()) { it.item.key }
            _search.update { state ->
                state.copy(
                    result = result.copy(isSearching = false),
                    selectedKeys = state.selectedKeys.intersect(validKeys),
                )
            }
        }
    }

    // --- Gallery ---
    fun openMediaInGallery(item: FileItem, fromList: List<FileItem>) {
        val mediaItems = fromList.filter {
            !it.isDirectory && (it.category == MediaCategory.Images || it.category == MediaCategory.Videos)
        }
        val list = if (mediaItems.isEmpty()) listOf(item) else mediaItems
        val idx = list.indexOfFirst { it.key == item.key }.coerceAtLeast(0)
        _gallery.value = GalleryUiState(
            open = true,
            nodeId = item.nodeId,
            items = list,
            initialIndex = idx,
            activeIndex = idx,
        )
        onGalleryPageChanged(idx)
    }

    fun closeGallery() {
        _gallery.update { it.copy(open = false) }
    }

    fun onGalleryPageChanged(index: Int) {
        val g = _gallery.value
        if (index !in g.items.indices) return
        _gallery.update { it.copy(activeIndex = index) }
        val node = nodeById(g.nodeId) ?: return
        if (!node.isLocal && !node.id.startsWith("demo_")) {
            viewModelScope.launch {
                container.prefetcher.prefetchWindow(node, g.items, index, settings.value.prefetchWindow)
            }
        }
    }

    fun resolveMediaUrl(item: FileItem): String {
        val node = nodeById(item.nodeId) ?: return ""
        val arc = if (_gallery.value.open) _gallery.value.archivePath else _browse.value.archivePath
        if (arc != null) return container.storageEngine.resolveArchiveMediaUrl(node, arc, item.path)
        return container.storageEngine.resolveMediaUrl(node, item)
    }

    suspend fun resolveArchiveMediaUrlAsync(item: FileItem): Result<String> {
        val node = nodeById(item.nodeId)
            ?: return Result.failure(IllegalStateException("Device not found"))
        val arc = (if (_gallery.value.open) _gallery.value.archivePath else _browse.value.archivePath)
            ?: return Result.failure(IllegalStateException("Archive is not open"))
        return container.storageEngine.resolveArchiveMediaUrlAsync(node, arc, item.path)
    }

    fun resolveThumbnailUrl(item: FileItem): String {
        val node = nodeById(item.nodeId) ?: return ""
        val arc = _browse.value.archivePath
        if (arc != null) return container.storageEngine.resolveArchiveMediaUrl(node, arc, item.path)
        return container.storageEngine.resolveThumbnailUrl(node, item)
    }

    fun resolveAuthHeaders(item: FileItem): Map<String, String> {
        val node = nodeById(item.nodeId) ?: return emptyMap()
        return container.storageEngine.resolveAuthHeaders(node)
    }

    fun shareItemExternally(context: Context, item: FileItem) {
        val arc = _browse.value.archivePath
        if (arc != null) {
            val node = nodeById(item.nodeId) ?: return
            viewModelScope.launch {
                container.storageEngine.extractArchiveEntryLocal(node, arc, item.path)
                    .onSuccess { f -> openLocalFileExternally(context, f, item.mimeType, item.name) }
                    .onFailure { showMessage("Unable to open archive entry") }
            }
            return
        }
        val file: File? = if (item.isLocal) {
            item.absoluteLocalPath?.let { File(it) }
                ?: container.rustLocalServer.resolveLocalFile(item.path)?.let { File(it) }
        } else {
            container.prefetcher.cachedFileFor(item.key)
        }
        if (file == null || !file.exists()) {
            showMessage("Download or cache the file first to open externally")
            return
        }
        openLocalFileExternally(context, file, item.mimeType, item.name)
    }

    private fun stageFileWithNameIfNeeded(context: Context, file: File, displayName: String): File {
        // Remote TwoTierDiskCache stores files under SHA-256 names with no extension,
        // which prevents target apps from detecting the file type. Stage a named copy.
        val cacheBase = File(context.cacheDir, "meshfiles_cache")
        val insideHashCache = runCatching { file.canonicalPath.startsWith(cacheBase.canonicalPath) }.getOrDefault(false)
        if (!insideHashCache && file.name.contains('.')) return file
        val safeName = displayName.substringAfterLast('/').ifBlank { file.name }
        if (safeName == file.name && !insideHashCache) return file
        return runCatching {
            val stageDir = File(context.cacheDir, "share_stage").apply { mkdirs() }
            val staged = File(stageDir, safeName)
            if (staged.exists()) staged.delete()
            file.inputStream().use { input ->
                staged.outputStream().buffered(64 * 1024).use { output -> input.copyTo(output) }
            }
            staged
        }.getOrDefault(file)
    }

    private fun resolveShareMime(displayName: String, rawMime: String): String {
        val clean = rawMime.trim().lowercase()
        if (clean.isNotEmpty() && clean != "application/octet-stream" && !clean.startsWith("inode/")) {
            return clean
        }
        val ext = displayName.substringAfterLast('.', "").lowercase()
        if (ext.isNotEmpty()) {
            android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)?.let { return it }
        }
        return "*/*"
    }

    private fun openLocalFileExternally(context: Context, file: File, mimeType: String, displayName: String) {
        val target = stageFileWithNameIfNeeded(context, file, displayName)
        val uri = try {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", target)
        } catch (e: IllegalArgumentException) {
            Log.e("MeshFilesShare", "FileProvider rejected path: ${target.absolutePath}", e)
            showMessage("Cannot share this storage location yet (missing file_paths.xml entry)")
            return
        }
        val resolvedMime = resolveShareMime(displayName, mimeType)
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, resolvedMime)
                clipData = ClipData.newRawUri(displayName, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Open $displayName").apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(chooser)
        }.onFailure {
            showMessage("No app available to open this file")
        }
    }

    // --- Settings & Server ---
    fun toggleLocalServer(enabled: Boolean) {
        if (enabled) container.serverController.start() else container.serverController.stop()
        container.updateSettings { it.copy(serverEnabled = enabled) }
    }

    fun regenerateServerToken() {
        container.serverController.regenerateToken()
        showMessage("New auth token is active. Paired devices must pair again.")
    }

    fun copyToken(context: Context, token: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("MeshFiles Token", token))
        showMessage("Auth token copied")
    }

    // --- Pairing: this device's own link ---

    /**
     * Re-detects the Tailscale IP and, unless the user set a hostname, looks up our `*.ts.net` name.
     * The link is usable immediately (IP only); the name is added when the lookup answers, so opening
     * the QR sheet never waits for DNS.
     */
    fun refreshLocalPairing() {
        localPairingJob?.cancel()
        localPairingJob = viewModelScope.launch {
            tailscaleSnapshot.value = tailscaleSnapshot.value.copy(detecting = true, resolving = false)
            val ip = withContext(Dispatchers.IO) { TailscaleAddress.detectIPv4() }
            val userHost = (MagicDnsName.parseUserInput(settings.value.magicDnsHost) as? MagicDnsName.UserHost.Valid)?.host
            val lookupNeeded = ip != null && userHost == null
            val known = lastPtr?.takeIf { it.first == ip }?.second
            tailscaleSnapshot.value = TailscaleSnapshot(ip, known, detecting = false, resolving = lookupNeeded)
            applyAutomaticTailscaleAlias(userHost ?: known)
            if (ip != null && lookupNeeded) {
                val host = withContext(Dispatchers.IO) { reverseDns.resolveTsNet(ip) }
                if (host != null) lastPtr = ip to host
                tailscaleSnapshot.value = TailscaleSnapshot(ip, host, detecting = false, resolving = false)
                applyAutomaticTailscaleAlias(host)
            }
        }
    }

    private suspend fun applyAutomaticTailscaleAlias(resolvedHost: String?) {
        if (settings.value.customLocalAlias) return
        // Prefer the phone's own model/device name; only fall back to Tailscale if blank.
        val phoneAlias = TailscaleAddress.rawPhoneAlias(container.appContext)
        val preferred = phoneAlias ?: TailscaleAddress.aliasFromMagicDns(resolvedHost) ?: return
        if (preferred != settings.value.localAlias) {
            container.updateSettings { it.copy(localAlias = preferred) }
            container.nodeDiscovery.refreshAll()
        }
    }

    /** Returns an error message to show next to the field, or null when saved. */
    fun setMagicDnsHost(raw: String): String? = when (val parsed = MagicDnsName.parseUserInput(raw)) {
        is MagicDnsName.UserHost.Invalid -> parsed.message
        is MagicDnsName.UserHost.Cleared -> {
            container.updateSettings { it.copy(magicDnsHost = "") }
            refreshLocalPairing()
            showMessage("MagicDNS override cleared. Automatic detection restored.")
            null
        }
        is MagicDnsName.UserHost.Valid -> {
            container.updateSettings { it.copy(magicDnsHost = parsed.host) }
            refreshLocalPairing()
            showMessage("MagicDNS hostname saved")
            null
        }
    }

    fun copyPairingLink(context: Context) {
        val ui = localPairing.value
        val link = ui.pairing?.link
        if (link == null) {
            showMessage(ui.unavailableReason ?: "Still detecting the Tailscale address, try again in a moment")
            return
        }
        val cm = context.getSystemService(ClipboardManager::class.java)
        val clip = ClipData.newPlainText("MeshFiles pairing link", link.toUri())
        // Ask Android 13+ not to show the token in the clipboard preview.
        clip.description.extras = android.os.PersistableBundle().apply {
            putBoolean("android.content.extra.IS_SENSITIVE", true)
        }
        cm.setPrimaryClip(clip)
        showMessage("Pairing link copied. It contains your auth token, so only share it with devices you trust.")
    }

    // --- Pairing: adding another device ---

    /** Parses a scanned, pasted or deep-linked URI. Returns an error message, or null when the confirmation was opened. */
    fun startPairing(raw: String): String? {
        val link = try {
            PairingLink.parse(raw)
        } catch (e: PairingException) {
            return e.error.message
        }
        beginPairing(link)
        return null
    }

    /** Manual entry goes through the same validation and confirmation as a link. */
    fun startManualPairing(alias: String, address: String, portText: String, token: String): String? {
        val target = address.trim()
        val port = portText.trim().toIntOrNull() ?: return "Port must be a number from 1 to 65535"
        val isIp = PairingLink.isIpAddress(target)
        return try {
            beginPairing(
                PairingLink.create(
                    alias = alias.trim().ifEmpty { target }.take(64),
                    host = if (isIp) null else target,
                    ip = if (isIp) target else null,
                    port = port,
                    token = token,
                ),
            )
            null
        } catch (e: PairingException) {
            e.error.message
        }
    }

    private fun beginPairing(link: PairingLink) {
        pairingJob?.cancel()
        _pairing.value = PairingDraft(link, selfPort = settings.value.serverPort)
        pairingJob = viewModelScope.launch {
            val (outcome, self) = withContext(Dispatchers.IO) {
                pairingProbe.probe(link) to selfAddresses()
            }
            _pairing.update { d -> if (d != null && d.link == link) d.copy(outcome = outcome, selfAddresses = self) else d }
        }
    }

    private fun selfAddresses(): List<String> = listOfNotNull(
        TailscaleAddress.detectIPv4(),
        settings.value.magicDnsHost.ifBlank { null },
        lastPtr?.second,
        nodeById("local")?.address,
    ).distinct()

    fun retryPairing() {
        _pairing.value?.link?.let { beginPairing(it) }
    }

    fun cancelPairing() {
        pairingJob?.cancel()
        _pairing.value = null
    }

    /** Saves the pending device. Replaces an existing peer only if the conflict check says so; the UI has asked about it. */
    fun confirmPairing(alias: String) {
        val draft = _pairing.value ?: return
        val outcome = draft.outcome ?: return
        if (outcome is ProbeOutcome.Unauthorized) return
        val peers = container.nodeDiscovery.nodes.value.filter { !it.isLocal && !it.id.startsWith("demo_") }
        val conflict = PairingConflictDetector.detect(draft.link, alias, peers, draft.selfAddresses, draft.selfPort)
        if (conflict is PairingConflict.OwnDevice) return
        val replacing = (conflict as? PairingConflict.ExistingPeer)?.peer
        val node = PairedNodeFactory.build(draft.link, alias, outcome, replacing)
        _pairing.value = null
        viewModelScope.launch {
            container.nodeDiscovery.upsertPeer(node)
            showMessage(if (replacing != null) "Updated ${node.alias}" else "Added ${node.alias}")
        }
    }

    fun setPrefetchWindow(radius: Int) {
        container.updateSettings { it.copy(prefetchWindow = radius.coerceIn(1, 5)) }
    }

    fun setCacheLimitGb(gb: Float) {
        container.updateSettings { it.copy(cacheLimitGb = gb) }
        viewModelScope.launch {
            container.prefetcher.setLimitBytes((gb * 1024f * 1024f * 1024f).toLong())
        }
    }

    fun setStartupMode(mode: StartupMode) {
        container.updateSettings { it.copy(startupMode = mode) }
    }

    fun setCompactDensity(enabled: Boolean) = container.updateSettings { it.copy(compactDensity = enabled) }

    fun setShowHiddenFiles(enabled: Boolean) {
        container.updateSettings { it.copy(showHiddenFiles = enabled) }
        reloadCurrentFolder()
    }

    fun setDynamicColor(enabled: Boolean) = container.updateSettings { it.copy(dynamicColor = enabled) }

    /** Saves this device's own alias (marking it as customized so auto Tailscale updates don't overwrite it). */
    fun setDeviceIdentity(alias: String) {
        val cleanAlias = alias.trim()
        if (cleanAlias.isEmpty()) return
        container.updateSettings {
            it.copy(localAlias = cleanAlias, customLocalAlias = true)
        }
        viewModelScope.launch { container.nodeDiscovery.refreshAll() }
        showMessage("Device name saved")
    }

    fun resetDeviceAliasToAuto() {
        val userHost = (MagicDnsName.parseUserInput(settings.value.magicDnsHost) as? MagicDnsName.UserHost.Valid)?.host
        val phoneAlias = TailscaleAddress.rawPhoneAlias(container.appContext)
        val tsAlias = TailscaleAddress.aliasFromMagicDns(userHost ?: lastPtr?.second)
        val fallback = phoneAlias ?: tsAlias ?: TailscaleAddress.defaultAlias(container.appContext)
        container.updateSettings {
            it.copy(localAlias = fallback, customLocalAlias = false)
        }
        viewModelScope.launch { container.nodeDiscovery.refreshAll() }
        refreshLocalPairing()
        showMessage("Device name reset to automatic")
    }

    fun setDefaultSearchMode(mode: SearchMode) {
        container.updateSettings { it.copy(defaultSearchMode = mode) }
    }

    fun setDefaultSearchCaseSensitive(enabled: Boolean) {
        container.updateSettings { it.copy(defaultSearchCaseSensitive = enabled) }
    }

    fun setDefaultSearchExclusions(rules: List<ExcludeRule>) {
        container.updateSettings { it.copy(defaultSearchExclusions = rules) }
        refreshHomeInsights()
    }

    fun resetDefaultSearchExclusions() {
        container.updateSettings { it.copy(defaultSearchExclusions = DEFAULT_SEARCH_EXCLUSIONS) }
        refreshHomeInsights()
    }

    fun dismissRootDeniedDialog() {
        _rootDeniedDialog.value = false
    }

    fun setRootBrowsing(enabled: Boolean) {
        if (!enabled) {
            container.updateSettings { it.copy(rootBrowsingEnabled = false) }
            viewModelScope.launch {
                invalidateCacheFor("local")
                container.searchEngine.rebuildLocalIndex()
                container.nodeDiscovery.refreshAll()
                val cur = _browse.value
                if (cur.activeNodeId == "local" && (cur.currentPath == "root" || cur.currentPath.startsWith("root/"))) {
                    openFolder("local", "")
                } else if (cur.activeNodeId == "local") {
                    reloadCurrentFolder()
                }
            }
            showMessage(container.appContext.getString(R.string.mf_root_disabled_toast))
            return
        }
        if (_rootChecking.value) return
        viewModelScope.launch {
            _rootChecking.value = true
            val hasRoot = withContext(Dispatchers.IO) { checkRootAvailable() }
            _rootChecking.value = false
            if (!hasRoot) {
                container.updateSettings { it.copy(rootBrowsingEnabled = false) }
                _rootDeniedDialog.value = true
                showMessage(container.appContext.getString(R.string.mf_root_denied_toast))
                return@launch
            }
            container.updateSettings { it.copy(rootBrowsingEnabled = true) }
            invalidateCacheFor("local")
            container.searchEngine.rebuildLocalIndex()
            container.nodeDiscovery.refreshAll()
            if (_browse.value.activeNodeId == "local") reloadCurrentFolder()
            showMessage(container.appContext.getString(R.string.mf_root_enabled_toast))
        }
    }

    private fun checkRootAvailable(): Boolean {
        for (cmd in listOf(arrayOf("su", "-c", "id"), arrayOf("su", "--mount-master", "-c", "id"))) {
            val ok = runCatching {
                val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
                val finished = proc.waitFor(5L, java.util.concurrent.TimeUnit.SECONDS)
                if (!finished) {
                    proc.destroyForcibly()
                    false
                } else {
                    val out = proc.inputStream.bufferedReader().readText()
                    proc.exitValue() == 0 && out.contains("uid=0")
                }
            }.getOrDefault(false)
            if (ok) return true
        }
        return false
    }

    fun setKeepCpuAwake(enabled: Boolean) {
        container.updateSettings { it.copy(keepCpuAwake = enabled) }
    }

    fun toggleSharedRoot(id: String) {
        val next = sharedRoots.value.map { if (it.id == id) it.copy(enabled = !it.enabled) else it }
        container.updateSharedRoots(next)
        viewModelScope.launch { container.searchEngine.rebuildLocalIndex() }
    }

    fun toggleSharedRootReadOnly(id: String) {
        val next = sharedRoots.value.map { if (it.id == id) it.copy(readOnly = !it.readOnly) else it }
        container.updateSharedRoots(next)
    }

    fun addSharedRoot(label: String, path: String) {
        val cleanLabel = label.trim()
        val cleanPath = path.trim()
        if (cleanLabel.isEmpty() || cleanPath.isEmpty()) return
        val baseId = cleanLabel.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifBlank { "root" }
        val existingIds = sharedRoots.value.map { it.id }.toSet()
        var id = baseId
        var n = 2
        while (id in existingIds) { id = "${baseId}_$n"; n++ }
        container.updateSharedRoots(sharedRoots.value + SharedRootConfig(id, cleanLabel, cleanPath, true))
        viewModelScope.launch { container.searchEngine.rebuildLocalIndex() }
        showMessage("Added shared folder $cleanLabel")
    }

    fun updateSharedRoot(id: String, label: String, path: String, readOnly: Boolean) {
        val cleanLabel = label.trim()
        val cleanPath = path.trim()
        if (cleanLabel.isEmpty() || cleanPath.isEmpty()) return
        val next = sharedRoots.value.map {
            if (it.id == id) it.copy(label = cleanLabel, path = cleanPath, readOnly = readOnly) else it
        }
        container.updateSharedRoots(next)
        viewModelScope.launch { container.searchEngine.rebuildLocalIndex() }
        showMessage("Updated $cleanLabel")
    }

    fun removeSharedRoot(id: String) {
        val target = sharedRoots.value.firstOrNull { it.id == id } ?: return
        val next = sharedRoots.value.filterNot { it.id == id }
        container.updateSharedRoots(next)
        viewModelScope.launch { container.searchEngine.rebuildLocalIndex() }
        showMessage("Removed ${target.label}")
    }

    fun setTrashRetentionDays(days: Int) {
        container.updateSettings { it.copy(trashRetentionDays = days.coerceAtLeast(0)) }
        pruneExpiredTrash()
    }

    fun pruneExpiredTrash() {
        val days = settings.value.trashRetentionDays
        if (days <= 0) return
        val cutoff = System.currentTimeMillis() - days.toLong() * 24L * 60L * 60L * 1000L
        val expired = _trashItems.value.filter { it.deletedAtEpochMs in 1..cutoff }
        if (expired.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val remaining = _trashItems.value.toMutableList()
            expired.forEach { t ->
                runCatching { container.rustLocalServer.deleteLocal(t.trashDirPath) }
                remaining.removeAll { it.id == t.id }
            }
            saveTrashList(remaining)
        }
    }

    fun addExcludedIndexPath(path: String) {
        val clean = path.trim().trimEnd('/')
        if (clean.isEmpty()) return
        val cur = settings.value.excludedIndexPaths
        if (clean in cur) return
        container.updateSettings { it.copy(excludedIndexPaths = cur + clean) }
        viewModelScope.launch {
            container.searchEngine.rebuildLocalIndex()
            refreshHomeInsights(waitForIndex = true)
        }
        showMessage("Excluded from indexing")
    }

    fun isPathExcludedFromIndex(path: String): Boolean {
        val clean = path.trim().trimEnd('/')
        return settings.value.excludedIndexPaths.any { it.trim().trimEnd('/') == clean }
    }

    fun toggleExcludedIndexPath(path: String) {
        val clean = path.trim().trimEnd('/')
        if (clean.isEmpty()) return
        if (isPathExcludedFromIndex(clean)) {
            removeExcludedIndexPath(clean)
            showMessage("Included in indexing")
        } else {
            addExcludedIndexPath(clean)
        }
    }

    fun removeExcludedIndexPath(path: String) {
        val next = settings.value.excludedIndexPaths.filterNot { it == path }
        container.updateSettings { it.copy(excludedIndexPaths = next) }
        viewModelScope.launch {
            container.searchEngine.rebuildLocalIndex()
            refreshHomeInsights(waitForIndex = true)
        }
    }

    fun setRecentCategories(categories: Set<MediaCategory>) {
        container.updateSettings { it.copy(recentCategories = categories) }
        refreshHomeInsights()
    }

    fun setRecentIncludedExtensions(exts: List<String>) {
        val clean = exts.map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.distinct()
        container.updateSettings { it.copy(recentIncludedExtensions = clean) }
        refreshHomeInsights()
    }

    fun setRecentExcludedExtensions(exts: List<String>) {
        val clean = exts.map { it.trim().trimStart('.').lowercase() }.filter { it.isNotEmpty() }.distinct()
        container.updateSettings { it.copy(recentExcludedExtensions = clean) }
        refreshHomeInsights()
    }

    fun addRecentExcludedPath(path: String) {
        val clean = path.trim().trim('/')
        if (clean.isEmpty() || clean in settings.value.recentExcludedPaths) return
        container.updateSettings { it.copy(recentExcludedPaths = it.recentExcludedPaths + clean) }
        refreshHomeInsights()
    }

    fun removeRecentExcludedPath(path: String) {
        container.updateSettings { it.copy(recentExcludedPaths = it.recentExcludedPaths.filterNot { p -> p == path }) }
        refreshHomeInsights()
    }

    fun setRecentMaxAgeDays(days: Int) {
        container.updateSettings { it.copy(recentMaxAgeDays = days.coerceIn(1, 365)) }
        refreshHomeInsights()
    }

    fun setCompactSearchFilters(enabled: Boolean) {
        container.updateSettings { it.copy(compactSearchFilters = enabled) }
    }

    private fun applySort(items: List<FileItem>, field: SortField, asc: Boolean): List<FileItem> {
        val cmp = when (field) {
            SortField.NAME -> compareBy<FileItem> { it.name.lowercase() }
            SortField.MODIFIED -> compareBy { it.modifiedEpochMs }
            SortField.SIZE -> compareBy<FileItem> { it.sizeBytes }
        }
        val ordered = if (asc) items.sortedWith(cmp) else items.sortedWith(cmp.reversed())
        return ordered.sortedByDescending { it.isDirectory }
    }

    override fun onCleared() {
        super.onCleared()
        reverseDns.close()
    }

    companion object {
        const val TRASH_DIR_NAME = ".MeshFilesTrash"
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
            MeshViewModel(container) as T
    }
}
