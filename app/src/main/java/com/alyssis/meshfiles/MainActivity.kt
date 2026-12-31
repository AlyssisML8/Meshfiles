package com.alyssis.meshfiles

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import com.alyssis.meshfiles.data.contracts.ConflictPolicy
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.pairing.PairingLink
import com.alyssis.meshfiles.ui.AppTab
import com.alyssis.meshfiles.ui.MeshViewModel
import com.alyssis.meshfiles.ui.screens.BrowseScreen
import com.alyssis.meshfiles.ui.screens.CategoryScreen
import com.alyssis.meshfiles.ui.screens.DuplicatesScreen
import com.alyssis.meshfiles.ui.screens.CompressZipDialog
import com.alyssis.meshfiles.ui.screens.ConfirmDeleteDialog
import com.alyssis.meshfiles.ui.screens.FileInfoDialog
import com.alyssis.meshfiles.ui.screens.FolderPickerDialog
import com.alyssis.meshfiles.ui.screens.GalleryViewerScreen
import com.alyssis.meshfiles.ui.screens.HomeScreen
import com.alyssis.meshfiles.ui.screens.OfflineScreen
import com.alyssis.meshfiles.ui.screens.OtherStorageScreen
import com.alyssis.meshfiles.ui.screens.PairingConfirmDialog
import com.alyssis.meshfiles.ui.screens.SearchScreen
import com.alyssis.meshfiles.ui.screens.SettingsPage
import com.alyssis.meshfiles.ui.screens.SettingsScreen
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.ui.screens.SendToDeviceDialog
import com.alyssis.meshfiles.ui.screens.TextInputDialog
import com.alyssis.meshfiles.ui.screens.TransferConflictDialog
import com.alyssis.meshfiles.ui.screens.TrashScreen
import com.alyssis.meshfiles.ui.screens.TransferProgressBanner
import com.alyssis.meshfiles.ui.theme.MeshFilesTheme

class MainActivity : ComponentActivity() {
    // Created here (not inside setContent) so that a meshfiles://pair link can reach it before the first frame.
    private val vm: MeshViewModel by lazy {
        ViewModelProvider(this, MeshViewModel.Factory((application as MeshFilesApp).container))[MeshViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation (rotation, ...) the original intent is delivered again: only a fresh launch handles it.
        if (savedInstanceState == null) {
            handlePairingIntent(intent)
            handleShareIntent(intent)
        }
        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            MeshFilesTheme(dynamicColor = settings.dynamicColor) {
                MeshFilesRoot(vm)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handlePairingIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        vm.onAppResumed()
    }

    private fun handleShareIntent(intent: Intent?) {
        if (intent == null) return
        val uris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND -> {
                val u = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                }
                listOfNotNull(u)
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
                }
            }
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            vm.setPendingShareUris(uris)
            intent.action = Intent.ACTION_MAIN
        }
    }

    /** meshfiles://pair?... opens the confirmation dialog. It never saves anything by itself. */
    private fun handlePairingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!PairingLink.SCHEME.equals(data.scheme, ignoreCase = true)) return
        val error = vm.startPairing(data.toString())
        intent.data = null // consumed
        if (error != null) vm.showMessage(getString(R.string.mf_invalid_pairing_link_fmt, error))
    }
}

@Composable
private fun MeshFilesRoot(vm: MeshViewModel) {
    val context = LocalContext.current
    val activeTab by vm.activeTab.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nodes by vm.nodes.collectAsStateWithLifecycle()
    val sharedRoots by vm.sharedRoots.collectAsStateWithLifecycle()
    val shortcuts by vm.shortcuts.collectAsStateWithLifecycle()
    val cacheSummary by vm.cacheSummary.collectAsStateWithLifecycle()
    val preloadState by vm.preloadState.collectAsStateWithLifecycle()
    val slotStates by vm.slotStates.collectAsStateWithLifecycle()
    val pinnedFolders by vm.pinnedFolders.collectAsStateWithLifecycle()
    val serverStatus by vm.serverStatus.collectAsStateWithLifecycle()
    val browseState by vm.browse.collectAsStateWithLifecycle()
    val searchState by vm.search.collectAsStateWithLifecycle()
    val galleryState by vm.gallery.collectAsStateWithLifecycle()
    val settingsOpen by vm.settingsOpen.collectAsStateWithLifecycle()
    val settingsInitialTailscale by vm.settingsInitialTailscale.collectAsStateWithLifecycle()
    val otherStorageOpen by vm.otherStorageOpen.collectAsStateWithLifecycle()
    val offlineOpen by vm.offlineOpen.collectAsStateWithLifecycle()
    val trashOpen by vm.trashOpen.collectAsStateWithLifecycle()
    val trashItems by vm.trashItems.collectAsStateWithLifecycle()
    val trashSelectedKeys by vm.trashSelectedKeys.collectAsStateWithLifecycle()
    val removableVolumes by vm.removableVolumes.collectAsStateWithLifecycle()
    val categoryStats by vm.categoryStats.collectAsStateWithLifecycle()
    val indexProgress by vm.indexProgress.collectAsStateWithLifecycle()
    val rootChecking by vm.rootChecking.collectAsStateWithLifecycle()
    val rootDeniedDialog by vm.rootDeniedDialog.collectAsStateWithLifecycle()
    val recentFiles by vm.recentFiles.collectAsStateWithLifecycle()
    val categoryState by vm.category.collectAsStateWithLifecycle()
    val snackbarMsg by vm.snackbar.collectAsStateWithLifecycle()
    val pairingDraft by vm.pairing.collectAsStateWithLifecycle()
    val localPairing by vm.localPairing.collectAsStateWithLifecycle()
    val transferProgress by vm.transferProgress.collectAsStateWithLifecycle()
    val transferConflict by vm.transferConflict.collectAsStateWithLifecycle()
    val pendingShareUris by vm.pendingShareUris.collectAsStateWithLifecycle()
    val sendItemsState by vm.sendItems.collectAsStateWithLifecycle()
    val compressConflict by vm.compressConflict.collectAsStateWithLifecycle()
    val duplicatesState by vm.duplicates.collectAsStateWithLifecycle()
    var sendTargetNode by remember { mutableStateOf<MeshNode?>(null) }
    var shareTargetNode by remember { mutableStateOf<MeshNode?>(null) }

    val snackbarHostState = remember { SnackbarHostState() }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    var copyDestinationOpen by remember { mutableStateOf(false) }
    var moveDestinationOpen by remember { mutableStateOf(false) }
    var confirmBrowseDeleteOpen by remember { mutableStateOf(false) }
    var confirmPermanentBrowseDeleteOpen by remember { mutableStateOf(false) }
    var compressDialogOpen by remember { mutableStateOf(false) }
    var extractDialogTarget by remember { mutableStateOf<Pair<String, List<String>?>?>(null) }

    LaunchedEffect(snackbarMsg) {
        val msg = snackbarMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearSnackbar()
    }

    val activeNode = nodes.firstOrNull { it.id == browseState.activeNodeId } ?: nodes.firstOrNull()
    val rootLabels = remember(sharedRoots, removableVolumes) { vm.buildRootLabels() }
    val rootPaths = remember(sharedRoots, removableVolumes) {
        buildMap {
            put("root", "/")
            sharedRoots.forEach { put(it.id, it.path) }
            removableVolumes.forEach { put(it.id, it.path) }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                when (activeTab) {
                    AppTab.HOME -> {
                        val localNode = nodes.firstOrNull { it.isLocal }
                        val remotePeers = nodes.filter { !it.isLocal }
                        HomeScreen(
                            localNode = localNode,
                            remotePeerCount = remotePeers.size,
                            onlinePeerCount = remotePeers.count { it.isOnline },
                            removableVolumes = removableVolumes,
                            categoryStats = categoryStats,
                            recentFiles = recentFiles,
                            indexProgress = indexProgress,
                            onReindexLocal = vm::rebuildLocalIndexNow,
                            shortcuts = shortcuts,
                            resolveThumbnailUrl = vm::resolveThumbnailUrl,
                            resolveMediaUrl = vm::resolveMediaUrl,
                            onOpenSearchAll = { vm.openSearch(SearchScope.ALL) },
                            onOpenSettings = { vm.setSettingsOpen(true) },
                            onOpenCategory = vm::openCategory,
                            rootBrowsingEnabled = settings.rootBrowsingEnabled,
                            onOpenInternalStorage = { vm.openFolder("local", "internal") },
                            onOpenRootStorage = { vm.openFolder("local", "root") },
                            onOpenRemovableVolume = { vol -> vm.openFolder("local", vol.id) },
                            onOpenOtherStorage = { vm.setOtherStorageOpen(true) },
                            trashCount = trashItems.size,
                            trashSizeBytes = trashItems.filter { !it.isDirectory }.sumOf { it.sizeBytes },
                            onOpenTrash = { vm.setTrashOpen(true) },
                            onOpenDuplicates = vm::openDuplicates,
                            onOpenShortcut = { vm.openFolder(it.nodeId, it.path) },
                            onOpenRecentFile = { item ->
                                val lower = item.name.lowercase()
                                if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz")) {
                                    vm.openArchive(item.nodeId, item.path, "")
                                } else if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
                                    vm.openMediaInGallery(item, recentFiles)
                                } else {
                                    vm.shareItemExternally(context, item)
                                }
                            },
                        )
                    }
                    AppTab.BROWSE -> BrowseScreen(
                        node = activeNode,
                        nodes = nodes,
                        state = browseState,
                        shortcuts = shortcuts.filter { it.nodeId == activeNode?.id },
                        slotStates = slotStates,
                        preloadState = preloadState,
                        compactDensity = settings.compactDensity,
                        showHiddenFiles = settings.showHiddenFiles,
                        onSwitchNode = vm::switchBrowseNode,
                        onNavigateBack = vm::navigateUp,
                        onGoHome = vm::goHome,
                        onOpenSearchFolder = { vm.openSearch(SearchScope.FOLDER) },
                        onRefreshFolder = vm::refreshCurrentFolder,
                        onOpenFolder = vm::openFolder,
                        onOpenArchive = { item, inner -> vm.openArchive(item.nodeId, item.path, inner) },
                        onOpenMedia = { item ->
                            if (browseState.isInArchive) {
                                vm.openArchiveEntry(context, item, browseState.entries)
                            } else {
                                val lower = item.name.lowercase()
                                if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz")) {
                                    vm.openArchive(item.nodeId, item.path, "")
                                } else if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
                                    vm.openMediaInGallery(item, browseState.entries)
                                } else {
                                    vm.shareItemExternally(context, item)
                                }
                            }
                        },
                        resolveThumbnailUrl = vm::resolveThumbnailUrl,
                        resolveMediaUrl = vm::resolveMediaUrl,
                        resolveAuthHeaders = vm::resolveAuthHeaders,
                        onToggleGrid = vm::toggleGridView,
                        onToggleCompact = { vm.setCompactDensity(!settings.compactDensity) },
                        onToggleShowHidden = { vm.setShowHiddenFiles(!settings.showHiddenFiles) },
                        onOpenSettings = { vm.setSettingsOpen(true) },
                        onSetSort = vm::setSort,
                        onToggleSelect = vm::toggleSelection,
                        onSelectAll = vm::selectAll,
                        onClearSelection = vm::clearSelection,
                        onCreateFolder = vm::createFolder,
                        onDeleteSelected = { confirmBrowseDeleteOpen = true },
                        onDeleteSelectedPermanently = { confirmPermanentBrowseDeleteOpen = true },
                        onSaveSelected = vm::saveSelectedToDownloads,
                        onSendSelected = { activeNode?.let { vm.openSendToDevice(it, vm.selectedItems()) } },
                        onPreloadFolder = vm::preloadCurrentFolder,
                        onPreloadSelected = vm::preloadSelected,
                        onCancelPreload = vm::cancelPreload,
                        onCopySelected = { copyDestinationOpen = true },
                        onMoveSelected = { moveDestinationOpen = true },
                        onRenameSelected = { renameTarget = it },
                        onInfoSelected = { infoTarget = it },
                        onCompressSelected = { compressDialogOpen = true },
                        onExtractArchive = { arcPath, innerList -> extractDialogTarget = arcPath to innerList },
                        onShareItem = { vm.shareItemExternally(context, it) },
                        onRemoveShortcut = vm::removeShortcut,
                        isFolderShortcut = vm::isFolderShortcut,
                        onToggleShortcut = vm::toggleFolderShortcut,
                        isPathExcludedFromIndex = vm::isPathExcludedFromIndex,
                        onToggleExcludedFromIndex = vm::toggleExcludedIndexPath,
                        onClearPendingScroll = vm::clearPendingScroll,
                    )
                }
            }
        }

        if (otherStorageOpen) {
            OtherStorageScreen(
                peers = nodes.filter { !it.isLocal },
                tailnetName = localPairing.pairing?.link?.host
                    ?.takeIf { it.endsWith(".ts.net") }
                    ?.substringAfter('.'),
                onClose = { vm.setOtherStorageOpen(false) },
                onRefresh = vm::refreshPeers,
                onOpenPeer = {
                    vm.setOtherStorageOpen(false)
                    vm.openFolder(it.id, "")
                },
                onOpenTailscaleSettings = { vm.setSettingsOpen(true, openTailscaleDirectly = true) },
                onTestPeer = vm::testPeer,
                onUpsertPeer = vm::upsertPeer,
                onRemovePeer = vm::removePeer,
                onStartPairing = vm::startPairing,
                onStartManualPairing = vm::startManualPairing,
                onShowMessage = vm::showMessage,
            )
        }

        if (categoryState.open) {
            CategoryScreen(
                state = categoryState,
                rootLabels = rootLabels,
                resolveThumbnailUrl = vm::resolveThumbnailUrl,
                resolveMediaUrl = vm::resolveMediaUrl,
                onClose = vm::closeCategory,
                onSearchInCategory = { vm.openSearch(SearchScope.DEVICE, categoryState.category.entryFilter) },
                onToggleGrid = vm::toggleCategoryGrid,
                onSetSort = vm::setCategorySort,
                onOpenItem = { item, all ->
                    val lower = item.name.lowercase()
                    if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz")) {
                        vm.closeCategory()
                        vm.openArchive(item.nodeId, item.path, "")
                    } else if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
                        vm.openMediaInGallery(item, all)
                    } else {
                        vm.shareItemExternally(context, item)
                    }
                },
                onToggleSelect = vm::toggleCategorySelection,
                onSelectAll = vm::selectAllCategory,
                onClearSelection = vm::clearCategorySelection,
                onDeleteSelected = { vm.deleteCategorySelected(permanent = false) },
                onDeleteSelectedPermanently = { vm.deleteCategorySelected(permanent = true) },
                onGoToPath = vm::goToItemPath,
                onShareItem = { vm.shareItemExternally(context, it) },
                onInfoItem = { infoTarget = it },
                onLoadMore = vm::loadMoreCategory,
            )
        }

        if (searchState.open) {
            SearchScreen(
                state = searchState,
                slotStates = slotStates,
                indexProgress = indexProgress,
                onReindexLocal = vm::rebuildLocalIndexNow,
                recentExtensions = settings.recentSearchExtensions,
                rootLabels = rootLabels,
                rootPaths = rootPaths,
                nodeById = vm::nodeById,
                onClose = vm::closeSearch,
                onQueryChange = vm::updateSearchQuery,
                onSelectMode = vm::setSearchMode,
                onToggleCase = vm::toggleSearchCase,
                onSelectScope = vm::setSearchScope,
                onSelectEntryFilter = vm::setSearchEntryFilter,
                onSelectModifiedFilter = vm::setSearchModifiedFilter,
                onSetRelativeDateFilter = vm::setSearchRelativeDateFilter,
                onSetExtensions = vm::setSearchExtensions,
                onToggleNoExtension = vm::toggleSearchNoExtension,
                onSetExcludeRules = vm::setSearchExcludeRules,
                onRecordRecentExtension = vm::recordRecentSearchExtension,
                onSelectMaxDepth = vm::setSearchMaxDepth,
                onSelectSort = vm::setSearchSort,
                onToggleCompactFilters = { vm.setCompactSearchFilters(!settings.compactSearchFilters) },
                onResetFilters = vm::resetSearchFilters,
                onNavigateIntoFolder = vm::navigateIntoFolderInSearch,
                onToggleSelect = vm::toggleSearchSelection,
                onToggleSelectAll = vm::toggleSearchSelectAll,
                onClearSelection = vm::clearSearchSelection,
                onSaveSelected = vm::saveSearchSelectedToDownloads,
                onSendSelected = {
                    val items = vm.selectedSearchItems()
                    val node = items.map { it.nodeId }.distinct().singleOrNull()?.let(vm::nodeById)
                    if (node != null) vm.openSendToDevice(node, items)
                },
                onPreloadSelected = vm::preloadSearchSelected,
                onCopySelected = vm::copySearchSelectedTo,
                onMoveSelected = vm::moveSearchSelectedTo,
                onDeleteSelected = { vm.deleteSearchSelected(permanent = false) },
                onDeleteSelectedPermanently = { vm.deleteSearchSelected(permanent = true) },
                onCompressSelected = vm::compressSearchSelectedToZip,
                onRenameItem = vm::renameItem,
                onShareItem = { vm.shareItemExternally(context, it) },
                onListFoldersForPicker = vm::listFoldersForPicker,
                onCreateFolderForPicker = vm::createFolderForPicker,
                onShowMessage = vm::showMessage,
                onGoToPath = vm::goToItemPath,
                onOpenResult = { item, allItems ->
                    val lower = item.name.lowercase()
                    if (item.isDirectory) {
                        vm.closeSearch()
                        vm.openFolder(item.nodeId, item.path)
                    } else if (lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz")) {
                        vm.closeSearch()
                        vm.openArchive(item.nodeId, item.path, "")
                    } else if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
                        vm.openMediaInGallery(item, allItems)
                    } else {
                        vm.shareItemExternally(context, item)
                    }
                },
            )
        }

        if (galleryState.open) {
            val gNode = nodes.firstOrNull { it.id == galleryState.nodeId }
            GalleryViewerScreen(
                state = galleryState,
                node = gNode,
                prefetchWindow = settings.prefetchWindow,
                slotStates = slotStates,
                resolveUrl = vm::resolveMediaUrl,
                resolveHeaders = vm::resolveAuthHeaders,
                resolveArchiveUrl = vm::resolveArchiveMediaUrlAsync,
                onPageChanged = vm::onGalleryPageChanged,
                onClose = vm::closeGallery,
                onPreloadFolder = vm::preloadCurrentFolder,
                onTogglePin = vm::togglePinItem,
                onOpenExternally = { vm.shareItemExternally(context, it) },
                rootPaths = rootPaths,
                rootLabels = rootLabels,
            )
        }

        if (settingsOpen) {
            SettingsScreen(
                settings = settings,
                cacheSummary = cacheSummary,
                serverStatus = serverStatus,
                sharedRoots = sharedRoots,
                localPairing = localPairing,
                rootChecking = rootChecking,
                rootDeniedDialog = rootDeniedDialog,
                onDismissRootDeniedDialog = vm::dismissRootDeniedDialog,
                initialPage = if (settingsInitialTailscale) SettingsPage.SHARING else SettingsPage.ROOT,
                onClose = { vm.setSettingsOpen(false) },
                onOpenOffline = { vm.setOfflineOpen(true) },
                onToggleServer = vm::toggleLocalServer,
                onCopyToken = { vm.copyToken(context, it) },
                onRegenerateToken = vm::regenerateServerToken,
                onSetPrefetchWindow = vm::setPrefetchWindow,
                onSetCacheLimitGb = vm::setCacheLimitGb,
                onSetTrashRetentionDays = vm::setTrashRetentionDays,
                onSetStartupMode = vm::setStartupMode,
                onToggleSharedRoot = vm::toggleSharedRoot,
                onToggleSharedRootReadOnly = vm::toggleSharedRootReadOnly,
                onAddSharedRoot = vm::addSharedRoot,
                onUpdateSharedRoot = vm::updateSharedRoot,
                onRemoveSharedRoot = vm::removeSharedRoot,
                onAddExcludedPath = vm::addExcludedIndexPath,
                onRemoveExcludedPath = vm::removeExcludedIndexPath,
                onSetCompactDensity = vm::setCompactDensity,
                onSetShowHidden = vm::setShowHiddenFiles,
                onSetDynamicColor = vm::setDynamicColor,
                localNode = nodes.firstOrNull { it.isLocal },
                rootLabels = rootLabels,
                onListFoldersForPicker = vm::listFoldersForPicker,
                onSetRecentCategories = vm::setRecentCategories,
                onSetRecentIncludedExtensions = vm::setRecentIncludedExtensions,
                onSetRecentExcludedExtensions = vm::setRecentExcludedExtensions,
                onAddRecentExcludedPath = vm::addRecentExcludedPath,
                onRemoveRecentExcludedPath = vm::removeRecentExcludedPath,
                onSetRecentMaxAgeDays = vm::setRecentMaxAgeDays,
                onSetDefaultSearchMode = vm::setDefaultSearchMode,
                onSetDefaultSearchCaseSensitive = vm::setDefaultSearchCaseSensitive,
                onSetDefaultSearchExclusions = vm::setDefaultSearchExclusions,
                onResetDefaultSearchExclusions = vm::resetDefaultSearchExclusions,
                onSetCompactSearchFilters = vm::setCompactSearchFilters,
                onSetRootBrowsing = vm::setRootBrowsing,
                onSetKeepCpuAwake = vm::setKeepCpuAwake,
                onSetDeviceIdentity = vm::setDeviceIdentity,
                onResetDeviceAlias = vm::resetDeviceAliasToAuto,
                onRefreshLocalPairing = vm::refreshLocalPairing,
                onCopyPairingLink = { vm.copyPairingLink(context) },
                onSetMagicDnsHost = vm::setMagicDnsHost,
            )
        }

        if (duplicatesState.open) {
            DuplicatesScreen(
                state = duplicatesState,
                rootLabels = rootLabels,
                onClose = vm::closeDuplicates,
                onScan = vm::scanDuplicates,
                onSetMinSize = vm::setDuplicatesMinSize,
                onToggleSelect = vm::toggleDuplicateSelection,
                onKeepInGroup = vm::keepOneInDuplicateGroup,
                onSelectAllExtras = vm::selectAllDuplicateExtras,
                onDeleteSelected = vm::deleteSelectedDuplicates,
                onGoToPath = { item ->
                    vm.closeDuplicates()
                    vm.goToItemPath(item)
                },
            )
        }

        if (trashOpen) {
            TrashScreen(
                items = trashItems,
                selectedKeys = trashSelectedKeys,
                rootLabels = rootLabels,
                onClose = { vm.setTrashOpen(false) },
                onToggleSelect = vm::toggleTrashSelection,
                onSelectAll = vm::selectAllTrash,
                onClearSelection = vm::clearTrashSelection,
                onRestoreItems = vm::restoreTrashItems,
                onDeletePermanently = vm::deleteTrashItemsPermanently,
                onEmptyTrash = vm::emptyTrash,
            )
        }

        if (offlineOpen) {
            OfflineScreen(
                cacheSummary = cacheSummary,
                prefetchWindow = settings.prefetchWindow,
                preloadState = preloadState,
                pinnedFolders = pinnedFolders,
                shortcuts = shortcuts,
                onClose = { vm.setOfflineOpen(false) },
                onClearTemp = vm::clearTempCache,
                onClearAll = vm::clearAllCache,
                onCancelPreload = vm::cancelPreload,
                onRefreshFolder = vm::refreshPinnedFolder,
                onUnpinFolder = vm::unpinFolder,
                onOpenShortcut = {
                    vm.setOfflineOpen(false)
                    vm.setSettingsOpen(false)
                    vm.setOtherStorageOpen(false)
                    vm.openFolder(it.nodeId, it.path)
                },
                onRemoveShortcut = vm::removeShortcut,
            )
        }
    }

    pairingDraft?.let { draft ->
        PairingConfirmDialog(
            draft = draft,
            peers = nodes.filter { !it.isLocal },
            onConfirm = vm::confirmPairing,
            onRetry = vm::retryPairing,
            onDismiss = vm::cancelPairing,
        )
    }

    renameTarget?.let { target ->
        TextInputDialog(
            title = stringResource(R.string.mf_rename),
            initial = target.name,
            label = stringResource(R.string.mf_new_name),
            confirmText = stringResource(R.string.mf_rename),
            onDismiss = { renameTarget = null },
            onConfirm = {
                vm.renameItem(target, it)
                renameTarget = null
            },
        )
    }

    if (compressDialogOpen) {
        val defaultZip = vm.selectedItems().singleOrNull()?.name?.substringBeforeLast('.')
            ?.ifBlank { "archive" } ?: "archive"
        CompressZipDialog(
            defaultName = "$defaultZip.zip",
            excludedCount = browseState.excludedSelectionKeys.size,
            onDismiss = { compressDialogOpen = false },
            onConfirm = { name, excludeRegex ->
                vm.compressSelectedToZip(name, excludeRegex)
                compressDialogOpen = false
            },
        )
    }

    extractDialogTarget?.let { (arcPath, innerList) ->
        if (activeNode != null) {
            val defaultDest = browseState.currentPath.ifBlank { arcPath.substringBeforeLast('/', "") }
            val commonPrefix = remember(innerList) {
                if (innerList != null) commonArchiveParent(innerList) else ""
            }
            val showKeepPath = innerList != null && commonPrefix.isNotEmpty()
            var keepArchivePath by remember(arcPath, innerList, commonPrefix) { mutableStateOf(false) }
            FolderPickerDialog(
                title = stringResource(R.string.mf_extract_to),
                confirmText = stringResource(R.string.mf_extract_here),
                node = activeNode,
                initialPath = defaultDest,
                onListFolders = vm::listFoldersForPicker,
                onCreateFolder = vm::createFolderForPicker,
                extraContent = if (showKeepPath) {
                    {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { keepArchivePath = !keepArchivePath },
                        ) {
                            Checkbox(
                                checked = keepArchivePath,
                                onCheckedChange = { keepArchivePath = it },
                            )
                            Text(
                                text = stringResource(R.string.mf_extract_keep_path, commonPrefix),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                } else null,
                onDismiss = { extractDialogTarget = null },
                onConfirm = { dest ->
                    val strip = if (showKeepPath && !keepArchivePath) commonPrefix else null
                    vm.extractArchive(arcPath, dest, innerList, strip)
                    extractDialogTarget = null
                },
            )
        } else {
            extractDialogTarget = null
        }
    }

    if (copyDestinationOpen && activeNode != null) {
        FolderPickerDialog(
            title = stringResource(R.string.mf_copy_to_title),
            confirmText = stringResource(R.string.mf_copy_here),
            node = activeNode,
            initialPath = browseState.currentPath,
            onListFolders = vm::listFoldersForPicker,
            onCreateFolder = vm::createFolderForPicker,
            onDismiss = { copyDestinationOpen = false },
            onConfirm = {
                vm.copySelectedTo(it)
                copyDestinationOpen = false
            },
        )
    }

    if (moveDestinationOpen && activeNode != null) {
        FolderPickerDialog(
            title = stringResource(R.string.mf_move_to_title),
            confirmText = stringResource(R.string.mf_move_here),
            node = activeNode,
            initialPath = browseState.currentPath,
            onListFolders = vm::listFoldersForPicker,
            onCreateFolder = vm::createFolderForPicker,
            onDismiss = { moveDestinationOpen = false },
            onConfirm = {
                vm.moveSelectedTo(it)
                moveDestinationOpen = false
            },
        )
    }

    if (confirmBrowseDeleteOpen) {
        val sel = vm.selectedItems()
        val canTrash = sel.isNotEmpty() && sel.all { vm.canMoveToTrash(it) }
        ConfirmDeleteDialog(
            count = browseState.selectedKeys.size,
            canTrash = canTrash,
            onDismiss = { confirmBrowseDeleteOpen = false },
            onConfirm = {
                confirmBrowseDeleteOpen = false
                vm.deleteSelected(permanent = false)
            },
            onDeletePermanently = {
                confirmBrowseDeleteOpen = false
                vm.deleteSelected(permanent = true)
            },
        )
    }

    if (confirmPermanentBrowseDeleteOpen) {
        ConfirmDeleteDialog(
            count = browseState.selectedKeys.size,
            canTrash = false,
            onDismiss = { confirmPermanentBrowseDeleteOpen = false },
            onConfirm = {
                confirmPermanentBrowseDeleteOpen = false
                vm.deleteSelected(permanent = true)
            },
        )
    }

    transferProgress?.let { prog ->
        Box(modifier = Modifier.fillMaxSize()) {
            TransferProgressBanner(
                progress = prog,
                onCancel = vm::cancelTransfer,
                onDismiss = vm::dismissTransferProgress,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 64.dp),
            )
        }
    }

    transferConflict?.let { conflict ->
        TransferConflictDialog(
            conflict = conflict,
            onResolve = vm::resolveTransferConflict,
            onCancel = vm::cancelTransfer,
        )
    }

    sendItemsState?.let { (srcNode, items) ->
        if (sendTargetNode == null) {
            SendToDeviceDialog(
                title = stringResource(R.string.mf_send_items_to_title, items.size, stringResource(if (items.size == 1) R.string.mf_item_singular else R.string.mf_item_plural)),
                nodes = nodes.filter { it.id != srcNode.id && (it.isLocal || it.isOnline) },
                onSelectNode = { sendTargetNode = it },
                onDismiss = { vm.closeSendToDevice() },
            )
        } else {
            val dstNode = sendTargetNode!!
            FolderPickerDialog(
                title = if (dstNode.isLocal) stringResource(R.string.mf_copy_to_this_device) else stringResource(R.string.mf_send_to_alias, dstNode.alias),
                confirmText = stringResource(if (dstNode.isLocal) R.string.mf_copy_here else R.string.mf_send_here),
                node = dstNode,
                initialPath = "",
                onListFolders = vm::listFoldersForPicker,
                onCreateFolder = vm::createFolderForPicker,
                onDismiss = {
                    sendTargetNode = null
                    vm.closeSendToDevice()
                },
                onConfirm = { destPath ->
                    sendTargetNode = null
                    vm.sendItemsToDevice(srcNode, items, dstNode, destPath)
                },
            )
        }
    }

    if (pendingShareUris.isNotEmpty()) {
        if (shareTargetNode == null) {
            SendToDeviceDialog(
                title = stringResource(R.string.mf_send_shared_to_title, pendingShareUris.size, stringResource(if (pendingShareUris.size == 1) R.string.mf_file_singular else R.string.mf_file_plural)),
                nodes = nodes.filter { !it.isLocal && it.isOnline },
                onSelectNode = { shareTargetNode = it },
                onDismiss = { vm.clearPendingShareUris() },
            )
        } else {
            val dstNode = shareTargetNode!!
            FolderPickerDialog(
                title = stringResource(R.string.mf_send_to_alias, dstNode.alias),
                confirmText = stringResource(R.string.mf_send_here),
                node = dstNode,
                initialPath = "",
                onListFolders = vm::listFoldersForPicker,
                onCreateFolder = vm::createFolderForPicker,
                onDismiss = {
                    shareTargetNode = null
                    vm.clearPendingShareUris()
                },
                onConfirm = { destPath ->
                    val uris = pendingShareUris
                    shareTargetNode = null
                    vm.uploadSharedUrisToDevice(dstNode, destPath, uris)
                },
            )
        }
    }

    compressConflict?.let { conflict ->
        AlertDialog(
            onDismissRequest = vm::dismissCompressConflict,
            title = { Text(stringResource(R.string.mf_archive_exists_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.mf_archive_exists_body, conflict.archiveName),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        TextButton(
                            onClick = { vm.resolveCompressConflict(ConflictPolicy.KEEP_BOTH) },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.mf_keep_both)) }
                        Button(
                            onClick = { vm.resolveCompressConflict(ConflictPolicy.REPLACE) },
                            modifier = Modifier.weight(1f),
                        ) { Text(stringResource(R.string.mf_replace)) }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = vm::dismissCompressConflict) { Text(stringResource(R.string.mf_cancel)) }
            },
        )
    }

    infoTarget?.let {
        FileInfoDialog(
            item = it,
            onDismiss = { infoTarget = null },
            rootPaths = rootPaths,
            rootLabels = rootLabels,
        )
    }
}

private fun commonArchiveParent(paths: List<String>): String {
    val parents = paths.map { it.trim('/').substringBeforeLast('/', "") }
    if (parents.isEmpty()) return ""
    var common = parents.first().split('/').filter { it.isNotEmpty() }
    for (parent in parents.drop(1)) {
        val parts = parent.split('/').filter { it.isNotEmpty() }
        var i = 0
        while (i < common.size && i < parts.size && common[i] == parts[i]) i++
        common = common.take(i)
        if (common.isEmpty()) return ""
    }
    return common.joinToString("/")
}
