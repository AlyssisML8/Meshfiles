package com.alyssis.meshfiles

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.di.AppContainer
import com.alyssis.meshfiles.ui.AppTab
import com.alyssis.meshfiles.ui.MeshViewModel
import com.alyssis.meshfiles.ui.screens.BrowseScreen
import com.alyssis.meshfiles.ui.screens.CategoryScreen
import com.alyssis.meshfiles.ui.screens.HomeScreen
import com.alyssis.meshfiles.ui.screens.OtherStorageScreen
import com.alyssis.meshfiles.ui.screens.SearchScreen
import com.alyssis.meshfiles.ui.theme.MeshFilesTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Handles `ACTION_GET_CONTENT` so MeshFiles appears in Android's Files picker sidebar
 * and launches its own UI (search, previews, filters, Tailscale peers) instead of
 * exposing files inside DocumentsUI.
 *
 * Must keep default `standard` launchMode (NOT `singleTask`, which cancels `setResult()`).
 */
class PickerActivity : ComponentActivity() {
    private val container: AppContainer by lazy { (application as MeshFilesApp).container }
    private val vm: MeshViewModel by lazy {
        ViewModelProvider(this, MeshViewModel.Factory(container))[MeshViewModel::class.java]
    }

    private var allowMultiple: Boolean = false
    private var requestedMimeLabel: String? = null
    private var fetchingLabel by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        allowMultiple = intent?.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) == true
        requestedMimeLabel = describeRequestedMime(intent)

        setContent {
            val settings by vm.settings.collectAsStateWithLifecycle()
            MeshFilesTheme(dynamicColor = settings.dynamicColor) {
                PickerRoot(
                    vm = vm,
                    allowMultiple = allowMultiple,
                    requestedMimeLabel = requestedMimeLabel,
                    fetchingLabel = fetchingLabel,
                    onPickItems = ::returnPickedItems,
                    onCancel = {
                        setResult(Activity.RESULT_CANCELED)
                        finish()
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        vm.onAppResumed()
    }

    private fun describeRequestedMime(intent: Intent?): String? {
        if (intent == null) return null
        val extras = intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.filter { it.isNotBlank() }.orEmpty()
        val mimes = if (extras.isNotEmpty()) extras else listOfNotNull(intent.type?.takeIf { it.isNotBlank() })
        if (mimes.isEmpty() || mimes.any { it == "*/*" }) return null
        return when {
            mimes.all { it.startsWith("image/") } -> getString(R.string.mf_pick_image)
            mimes.all { it.startsWith("video/") } -> getString(R.string.mf_pick_video)
            mimes.all { it.startsWith("audio/") } -> getString(R.string.mf_pick_audio)
            else -> getString(R.string.mf_pick_file)
        }
    }

    private fun returnPickedItems(items: List<FileItem>) {
        val files = items.filter { !it.isDirectory }
        if (files.isEmpty()) {
            vm.showMessage(getString(R.string.mf_pick_at_least_one))
            return
        }
        val toReturn = if (allowMultiple) files else listOf(files.first())
        if (fetchingLabel != null) return

        lifecycleScope.launch {
            val resolved = mutableListOf<Pair<String, Uri>>()
            try {
                for (item in toReturn) {
                    fetchingLabel = getString(if (item.isLocal) R.string.mf_pick_preparing else R.string.mf_pick_fetching, item.name)
                    val file = withContext(Dispatchers.IO) { resolveToReadableFile(item) }
                        ?: throw IllegalStateException(getString(R.string.mf_pick_cannot_read, item.name))
                    val uri = FileProvider.getUriForFile(
                        this@PickerActivity,
                        "${packageName}.fileprovider",
                        file,
                    )
                    resolved.add(item.name to uri)
                }
            } catch (t: Throwable) {
                fetchingLabel = null
                vm.showMessage(t.message ?: getString(R.string.mf_pick_share_error))
                return@launch
            }
            fetchingLabel = null

            val resultIntent = Intent().apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (resolved.size == 1) {
                    val (name, uri) = resolved.first()
                    data = uri
                    clipData = ClipData.newUri(contentResolver, name, uri)
                } else {
                    val (firstName, firstUri) = resolved.first()
                    val clip = ClipData.newUri(contentResolver, firstName, firstUri)
                    for (i in 1 until resolved.size) {
                        clip.addItem(ClipData.Item(resolved[i].second))
                    }
                    clipData = clip
                }
            }
            setResult(Activity.RESULT_OK, resultIntent)
            finish()
        }
    }

    private fun resolveToReadableFile(item: FileItem): File? {
        val safeName = item.name.substringAfterLast('/').ifBlank { "file" }
        val stageDir = File(cacheDir, "picker_stage").apply { mkdirs() }

        if (item.isLocal) {
            val localFile = item.absoluteLocalPath?.let(::File)
                ?: container.rustLocalServer.resolveLocalFile(item.path)?.let(::File)
                ?: return null
            if (!localFile.isFile) return null
            return localFile
        }

        // Reuse cached remote file if present, staging a copy with its real filename & extension.
        val cached = container.prefetcher.cachedFileFor(item.key)
        val staged = File(stageDir, safeName)
        if (cached != null && cached.isFile) {
            cached.inputStream().use { input ->
                staged.outputStream().buffered(64 * 1024).use { output -> input.copyTo(output) }
            }
            return staged
        }

        val node = vm.nodeById(item.nodeId) ?: return null
        container.httpClient.downloadToFile(node, item.path, staged).getOrThrow()
        return staged
    }
}

@Composable
private fun PickerRoot(
    vm: MeshViewModel,
    allowMultiple: Boolean,
    requestedMimeLabel: String?,
    fetchingLabel: String?,
    onPickItems: (List<FileItem>) -> Unit,
    onCancel: () -> Unit,
) {
    val activeTab by vm.activeTab.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val nodes by vm.nodes.collectAsStateWithLifecycle()
    val sharedRoots by vm.sharedRoots.collectAsStateWithLifecycle()
    val shortcuts by vm.shortcuts.collectAsStateWithLifecycle()
    val preloadState by vm.preloadState.collectAsStateWithLifecycle()
    val slotStates by vm.slotStates.collectAsStateWithLifecycle()
    val browseState by vm.browse.collectAsStateWithLifecycle()
    val searchState by vm.search.collectAsStateWithLifecycle()
    val otherStorageOpen by vm.otherStorageOpen.collectAsStateWithLifecycle()
    val removableVolumes by vm.removableVolumes.collectAsStateWithLifecycle()
    val categoryStats by vm.categoryStats.collectAsStateWithLifecycle()
    val recentFiles by vm.recentFiles.collectAsStateWithLifecycle()
    val categoryState by vm.category.collectAsStateWithLifecycle()
    val localPairing by vm.localPairing.collectAsStateWithLifecycle()
    val snackbarMsg by vm.snackbar.collectAsStateWithLifecycle()

    val ctx = androidx.compose.ui.platform.LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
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

    val selectedFiles: List<FileItem> = when {
        searchState.open && searchState.isSelecting -> vm.selectedSearchItems().filter { !it.isDirectory }
        categoryState.open && categoryState.isSelecting -> categoryState.items.filter { it.key in categoryState.selectedKeys && !it.isDirectory }
        browseState.isSelecting -> vm.selectedItems().filter { !it.isDirectory }
        else -> emptyList()
    }

    val pickBarVisible = selectedFiles.isNotEmpty()
    val pickSingleOrToggle: (FileItem) -> Unit = { item ->
        if (!item.isDirectory) {
            onPickItems(listOf(item))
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
                            shortcuts = shortcuts,
                            resolveThumbnailUrl = vm::resolveThumbnailUrl,
                            resolveMediaUrl = vm::resolveMediaUrl,
                            onOpenSearchAll = { vm.openSearch(SearchScope.ALL) },
                            onOpenSettings = { vm.showMessage(requestedMimeLabel ?: ctx.getString(R.string.mf_pick_hint_return)) },
                            onOpenCategory = vm::openCategory,
                            rootBrowsingEnabled = settings.rootBrowsingEnabled,
                            onOpenInternalStorage = { vm.openFolder("local", "internal") },
                            onOpenRootStorage = { vm.openFolder("local", "root") },
                            onOpenRemovableVolume = { vol -> vm.openFolder("local", vol.id) },
                            onOpenOtherStorage = { vm.setOtherStorageOpen(true) },
                            trashCount = 0,
                            trashSizeBytes = 0L,
                            onOpenTrash = { vm.showMessage(ctx.getString(R.string.mf_pick_trash_note)) },
                            onOpenShortcut = { vm.openFolder(it.nodeId, it.path) },
                            onOpenRecentFile = pickSingleOrToggle,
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
                        onOpenArchive = { _, _ -> vm.showMessage(ctx.getString(R.string.mf_pick_archive_note)) },
                        onOpenMedia = pickSingleOrToggle,
                        resolveThumbnailUrl = vm::resolveThumbnailUrl,
                        resolveMediaUrl = vm::resolveMediaUrl,
                        resolveAuthHeaders = vm::resolveAuthHeaders,
                        onToggleGrid = vm::toggleGridView,
                        onToggleCompact = { vm.setCompactDensity(!settings.compactDensity) },
                        onToggleShowHidden = { vm.setShowHiddenFiles(!settings.showHiddenFiles) },
                        onOpenSettings = { vm.showMessage(ctx.getString(R.string.mf_pick_settings_note)) },
                        onSetSort = vm::setSort,
                        onToggleSelect = { item ->
                            if (allowMultiple || !item.isDirectory) vm.toggleSelection(item)
                        },
                        onSelectAll = vm::selectAll,
                        onClearSelection = vm::clearSelection,
                        onCreateFolder = vm::createFolder,
                        onDeleteSelected = {},
                        onSaveSelected = {},
                        onPreloadFolder = {},
                        onPreloadSelected = {},
                        onCancelPreload = {},
                        onCopySelected = {},
                        onMoveSelected = {},
                        onRenameSelected = {},
                        onInfoSelected = {},
                        onCompressSelected = {},
                        onExtractArchive = { _, _ -> },
                        onShareItem = pickSingleOrToggle,
                        onRemoveShortcut = vm::removeShortcut,
                    )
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
                        onOpenTailscaleSettings = { vm.showMessage(ctx.getString(R.string.mf_pick_sharing_note)) },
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
                        onOpenItem = { item, _ -> pickSingleOrToggle(item) },
                        onToggleSelect = { if (allowMultiple) vm.toggleCategorySelection(it) else pickSingleOrToggle(it) },
                        onSelectAll = vm::selectAllCategory,
                        onClearSelection = vm::clearCategorySelection,
                        onDeleteSelected = {},
                        onGoToPath = vm::goToItemPath,
                        onShareItem = pickSingleOrToggle,
                        onInfoItem = {},
                        onLoadMore = vm::loadMoreCategory,
                    )
                }

                if (searchState.open) {
                    SearchScreen(
                        state = searchState,
                        slotStates = slotStates,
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
                        onToggleSelect = { item ->
                            if (allowMultiple) vm.toggleSearchSelection(item) else pickSingleOrToggle(item)
                        },
                        onToggleSelectAll = vm::toggleSearchSelectAll,
                        onClearSelection = vm::clearSearchSelection,
                        onSaveSelected = {},
                        onPreloadSelected = {},
                        onCopySelected = {},
                        onMoveSelected = {},
                        onDeleteSelected = {},
                        onCompressSelected = { _, _ -> },
                        onRenameItem = { _, _ -> },
                        onShareItem = pickSingleOrToggle,
                        onListFoldersForPicker = vm::listFoldersForPicker,
                        onCreateFolderForPicker = vm::createFolderForPicker,
                        onShowMessage = vm::showMessage,
                        onGoToPath = vm::goToItemPath,
                        onOpenResult = { item, _ ->
                            if (item.isDirectory) {
                                vm.closeSearch()
                                vm.openFolder(item.nodeId, item.path)
                            } else {
                                pickSingleOrToggle(item)
                            }
                        },
                    )
                }
            }
        }

        // Bottom confirm bar when selecting files (or subtle hint when browsing)
        if (pickBarVisible || requestedMimeLabel != null) {
            Surface(
                tonalElevation = 6.dp,
                shadowElevation = 6.dp,
                shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (pickBarVisible) {
                            stringResource(R.string.mf_pick_ready_fmt, selectedFiles.size, stringResource(if (selectedFiles.size == 1) R.string.mf_file_singular else R.string.mf_file_plural))
                        } else {
                            requestedMimeLabel ?: stringResource(R.string.mf_pick_file)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = onCancel) { Text(stringResource(R.string.mf_cancel)) }
                        if (pickBarVisible) {
                            Button(onClick = { onPickItems(selectedFiles) }) {
                                Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.mf_pick_select))
                            }
                        }
                    }
                }
            }
        }

        if (fetchingLabel != null) {
            Surface(
                color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Text(fetchingLabel, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
}
