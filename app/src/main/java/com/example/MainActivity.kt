package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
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
import com.example.data.contracts.FileItem
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.SearchScope
import com.example.data.pairing.PairingLink
import com.example.ui.AppTab
import com.example.ui.MeshViewModel
import com.example.ui.screens.BrowseScreen
import com.example.ui.screens.ConfirmDeleteDialog
import com.example.ui.screens.FileInfoDialog
import com.example.ui.screens.FolderPickerDialog
import com.example.ui.screens.GalleryViewerScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.OfflineScreen
import com.example.ui.screens.PairingConfirmDialog
import com.example.ui.screens.SearchScreen
import com.example.ui.screens.SelectionBottomActionBar
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TextInputDialog
import com.example.ui.theme.MeshFilesTheme

class MainActivity : ComponentActivity() {
    // Created here (not inside setContent) so that a meshfiles://pair link can reach it before the first frame.
    private val vm: MeshViewModel by lazy {
        ViewModelProvider(this, MeshViewModel.Factory((application as MeshFilesApp).container))[MeshViewModel::class.java]
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // On recreation (rotation, ...) the original intent is delivered again: only a fresh launch handles it.
        if (savedInstanceState == null) handlePairingIntent(intent)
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
    }

    override fun onResume() {
        super.onResume()
        vm.onAppResumed()
    }

    /** meshfiles://pair?... opens the confirmation dialog. It never saves anything by itself. */
    private fun handlePairingIntent(intent: Intent?) {
        if (intent == null || intent.action != Intent.ACTION_VIEW) return
        val data = intent.data ?: return
        if (!PairingLink.SCHEME.equals(data.scheme, ignoreCase = true)) return
        val error = vm.startPairing(data.toString())
        intent.data = null // consumed
        if (error != null) vm.showMessage("Invalid pairing link: $error")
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
    val snackbarMsg by vm.snackbar.collectAsStateWithLifecycle()
    val pairingDraft by vm.pairing.collectAsStateWithLifecycle()
    val localPairing by vm.localPairing.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    var copyDestinationOpen by remember { mutableStateOf(false) }
    var moveDestinationOpen by remember { mutableStateOf(false) }
    var confirmBrowseDeleteOpen by remember { mutableStateOf(false) }

    LaunchedEffect(snackbarMsg) {
        val msg = snackbarMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        vm.clearSnackbar()
    }

    val activeNode = nodes.firstOrNull { it.id == browseState.activeNodeId } ?: nodes.firstOrNull()
    val isSelectingInBrowse = activeTab == AppTab.BROWSE && browseState.isSelecting

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (isSelectingInBrowse) {
                    val selected = vm.selectedItems()
                    SelectionBottomActionBar(
                        isLocal = activeNode?.isLocal == true,
                        singleSelected = selected.singleOrNull(),
                        onSave = vm::saveSelectedToDownloads,
                        onPreload = { vm.preloadSelected(pin = false) },
                        onPin = { vm.preloadSelected(pin = true) },
                        onCopy = { copyDestinationOpen = true },
                        onMove = { moveDestinationOpen = true },
                        onRename = { renameTarget = it },
                        onShare = { vm.shareItemExternally(context, it) },
                        onInfo = { infoTarget = it },
                        onDelete = { confirmBrowseDeleteOpen = true },
                    )
                } else {
                    NavigationBar {
                        NavigationBarItem(
                            selected = activeTab == AppTab.HOME,
                            onClick = { vm.selectTab(AppTab.HOME) },
                            icon = {
                                Icon(
                                    if (activeTab == AppTab.HOME) Icons.Rounded.Home else Icons.Outlined.Home,
                                    contentDescription = stringResource(R.string.nav_home),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_home)) },
                            modifier = Modifier.testTag("tab_home"),
                        )
                        NavigationBarItem(
                            selected = activeTab == AppTab.BROWSE,
                            onClick = { vm.selectTab(AppTab.BROWSE) },
                            icon = {
                                Icon(
                                    if (activeTab == AppTab.BROWSE) Icons.Rounded.Folder else Icons.Outlined.Folder,
                                    contentDescription = stringResource(R.string.nav_browse),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_browse)) },
                            modifier = Modifier.testTag("tab_browse"),
                        )
                        NavigationBarItem(
                            selected = activeTab == AppTab.OFFLINE,
                            onClick = { vm.selectTab(AppTab.OFFLINE) },
                            icon = {
                                Icon(
                                    if (activeTab == AppTab.OFFLINE) Icons.Rounded.CloudDone else Icons.Outlined.CloudDone,
                                    contentDescription = stringResource(R.string.nav_offline),
                                )
                            },
                            label = { Text(stringResource(R.string.nav_offline)) },
                            modifier = Modifier.testTag("tab_offline"),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Box(modifier = Modifier.padding(innerPadding).fillMaxSize()) {
                when (activeTab) {
                    AppTab.HOME -> HomeScreen(
                        nodes = nodes,
                        shortcuts = shortcuts,
                        cacheSummary = cacheSummary,
                        settings = settings,
                        tailnetName = localPairing.pairing?.link?.host
                            ?.takeIf { it.endsWith(".ts.net") }
                            ?.substringAfter('.'),
                        onOpenSearchAll = { vm.openSearch(SearchScope.ALL) },
                        onOpenSettings = { vm.setSettingsOpen(true) },
                        onRefresh = vm::refreshPeers,
                        onOpenNode = { vm.openFolder(it.id, "") },
                        onOpenShortcut = { vm.openFolder(it.nodeId, it.path) },
                        onOpenOffline = { vm.selectTab(AppTab.OFFLINE) },
                        onTestPeer = vm::testPeer,
                        onUpsertPeer = vm::upsertPeer,
                        onRemovePeer = vm::removePeer,
                        onStartPairing = vm::startPairing,
                        onStartManualPairing = vm::startManualPairing,
                        onShowMessage = vm::showMessage,
                    )
                    AppTab.BROWSE -> BrowseScreen(
                        node = activeNode,
                        state = browseState,
                        shortcuts = shortcuts.filter { it.nodeId == activeNode?.id },
                        slotStates = slotStates,
                        preloadState = preloadState,
                        compactDensity = settings.compactDensity,
                        onNavigateBack = vm::navigateUp,
                        onOpenSearchFolder = { vm.openSearch(SearchScope.FOLDER) },
                        onRefreshFolder = vm::refreshCurrentFolder,
                        onOpenFolder = vm::openFolder,
                        onOpenMedia = { item ->
                            if (item.category == MediaCategory.Images || item.category == MediaCategory.Videos) {
                                vm.openMediaInGallery(item, browseState.entries)
                            } else {
                                vm.shareItemExternally(context, item)
                            }
                        },
                        resolveThumbnailUrl = vm::resolveThumbnailUrl,
                        resolveMediaUrl = vm::resolveMediaUrl,
                        resolveAuthHeaders = vm::resolveAuthHeaders,
                        onToggleGrid = vm::toggleGridView,
                        onSetSort = vm::setSort,
                        onToggleSelect = vm::toggleSelection,
                        onSelectAll = vm::selectAll,
                        onClearSelection = vm::clearSelection,
                        onCreateFolder = vm::createFolder,
                        onDeleteSelected = vm::deleteSelected,
                        onSaveSelected = vm::saveSelectedToDownloads,
                        onPreloadFolder = vm::preloadCurrentFolder,
                        onPreloadSelected = vm::preloadSelected,
                        onCancelPreload = vm::cancelPreload,
                        onShareItem = { vm.shareItemExternally(context, it) },
                        onRemoveShortcut = vm::removeShortcut,
                    )
                    AppTab.OFFLINE -> OfflineScreen(
                        cacheSummary = cacheSummary,
                        prefetchWindow = settings.prefetchWindow,
                        preloadState = preloadState,
                        pinnedFolders = pinnedFolders,
                        shortcuts = shortcuts,
                        onClearTemp = vm::clearTempCache,
                        onClearAll = vm::clearAllCache,
                        onCancelPreload = vm::cancelPreload,
                        onRefreshFolder = vm::refreshPinnedFolder,
                        onUnpinFolder = vm::unpinFolder,
                        onOpenShortcut = { vm.openFolder(it.nodeId, it.path) },
                        onRemoveShortcut = vm::removeShortcut,
                    )
                }
            }
        }

        // Full-screen overlays
        if (searchState.open) {
            SearchScreen(
                state = searchState,
                slotStates = slotStates,
                nodeById = vm::nodeById,
                onClose = vm::closeSearch,
                onQueryChange = vm::updateSearchQuery,
                onSelectMode = vm::setSearchMode,
                onToggleCase = vm::toggleSearchCase,
                onSelectScope = vm::setSearchScope,
                onSelectEntryFilter = vm::setSearchEntryFilter,
                onSelectModifiedFilter = vm::setSearchModifiedFilter,
                onExtensionFilterChange = vm::setSearchExtensionFilter,
                onResetFilters = vm::resetSearchFilters,
                onToggleSelect = vm::toggleSearchSelection,
                onToggleSelectAll = vm::toggleSearchSelectAll,
                onClearSelection = vm::clearSearchSelection,
                onSaveSelected = vm::saveSearchSelectedToDownloads,
                onPreloadSelected = vm::preloadSearchSelected,
                onCopySelected = vm::copySearchSelectedTo,
                onMoveSelected = vm::moveSearchSelectedTo,
                onDeleteSelected = vm::deleteSearchSelected,
                onRenameItem = vm::renameItem,
                onShareItem = { vm.shareItemExternally(context, it) },
                onListFoldersForPicker = vm::listFoldersForPicker,
                onCreateFolderForPicker = vm::createFolderForPicker,
                onShowMessage = vm::showMessage,
                onOpenResult = { item, allItems ->
                    vm.closeSearch()
                    if (item.isDirectory) {
                        vm.openFolder(item.nodeId, item.path)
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
                onPageChanged = vm::onGalleryPageChanged,
                onClose = vm::closeGallery,
                onPreloadFolder = vm::preloadCurrentFolder,
                onTogglePin = vm::togglePinItem,
                onOpenExternally = { vm.shareItemExternally(context, it) },
            )
        }

        if (settingsOpen) {
            SettingsScreen(
                settings = settings,
                serverStatus = serverStatus,
                sharedRoots = sharedRoots,
                localPairing = localPairing,
                onClose = { vm.setSettingsOpen(false) },
                onToggleServer = vm::toggleLocalServer,
                onCopyToken = { vm.copyToken(context, it) },
                onRegenerateToken = vm::regenerateServerToken,
                onSetPrefetchWindow = vm::setPrefetchWindow,
                onSetCacheLimitGb = vm::setCacheLimitGb,
                onSetStartupMode = vm::setStartupMode,
                onToggleSharedRoot = vm::toggleSharedRoot,
                onAddSharedRoot = vm::addSharedRoot,
                onSetCompactDensity = vm::setCompactDensity,
                onSetShowHidden = vm::setShowHiddenFiles,
                onSetDynamicColor = vm::setDynamicColor,
                onSetUseMockDemo = vm::setUseMockDemo,
                onSetRootBrowsing = vm::setRootBrowsing,
                onSetKeepCpuAwake = vm::setKeepCpuAwake,
                onSetDeviceIdentity = vm::setDeviceIdentity,
                onResetDeviceAlias = vm::resetDeviceAliasToAuto,
                onRefreshLocalPairing = vm::refreshLocalPairing,
                onCopyPairingLink = { vm.copyPairingLink(context) },
                onSetMagicDnsHost = vm::setMagicDnsHost,
            )
        }
    }

    // Confirmation for a scanned / pasted / typed / deep-linked device. Lives at the root so it works from any screen.
    pairingDraft?.let { draft ->
        PairingConfirmDialog(
            draft = draft,
            peers = nodes.filter { !it.isLocal && !it.id.startsWith("demo_") },
            onConfirm = vm::confirmPairing,
            onRetry = vm::retryPairing,
            onDismiss = vm::cancelPairing,
        )
    }

    renameTarget?.let { target ->
        TextInputDialog(
            title = "Rename",
            initial = target.name,
            label = "New name",
            confirmText = "Rename",
            onDismiss = { renameTarget = null },
            onConfirm = {
                vm.renameItem(target, it)
                renameTarget = null
            },
        )
    }

    if (copyDestinationOpen && activeNode != null) {
        FolderPickerDialog(
            title = "Copy to...",
            confirmText = "Copy here",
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
            title = "Move to...",
            confirmText = "Move here",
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
        ConfirmDeleteDialog(
            count = browseState.selectedKeys.size,
            onDismiss = { confirmBrowseDeleteOpen = false },
            onConfirm = {
                confirmBrowseDeleteOpen = false
                vm.deleteSelected()
            },
        )
    }

    infoTarget?.let { FileInfoDialog(it, onDismiss = { infoTarget = null }) }
}
