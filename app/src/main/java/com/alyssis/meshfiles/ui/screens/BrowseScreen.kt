package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import android.os.SystemClock
import android.util.Log
import com.alyssis.meshfiles.data.rust.VideoThumbnails
import java.io.File
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.ViewCompact
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.alyssis.meshfiles.BuildConfig
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.contracts.PreloadState
import com.alyssis.meshfiles.data.contracts.SortField
import com.alyssis.meshfiles.ui.BrowseUiState
import com.alyssis.meshfiles.ui.theme.StatusCached
import com.alyssis.meshfiles.ui.theme.StatusPinned
import com.alyssis.meshfiles.ui.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    node: MeshNode?,
    nodes: List<MeshNode>,
    state: BrowseUiState,
    shortcuts: List<PinnedShortcut>,
    slotStates: Map<String, CacheTier>,
    preloadState: PreloadState,
    compactDensity: Boolean,
    showHiddenFiles: Boolean,
    onSwitchNode: (MeshNode) -> Unit,
    onNavigateBack: () -> Boolean,
    onGoHome: () -> Unit = {},
    onOpenSearchFolder: () -> Unit,
    onRefreshFolder: () -> Unit,
    onOpenFolder: (String, String) -> Unit,
    onOpenArchive: (FileItem, String) -> Unit,
    onOpenMedia: (FileItem) -> Unit,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveMediaUrl: (FileItem) -> String,
    resolveAuthHeaders: (FileItem) -> Map<String, String>,
    onToggleGrid: () -> Unit,
    onToggleCompact: () -> Unit = {},
    onToggleShowHidden: () -> Unit,
    onOpenSettings: () -> Unit,
    onSetSort: (SortField, Boolean) -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onDeleteSelected: () -> Unit,
    onDeleteSelectedPermanently: () -> Unit = {},
    onSaveSelected: () -> Unit,
    onSendSelected: () -> Unit = {},
    onPreloadFolder: () -> Unit,
    onPreloadSelected: (Boolean) -> Unit,
    onCancelPreload: () -> Unit,
    onCopySelected: () -> Unit,
    onMoveSelected: () -> Unit,
    onRenameSelected: (FileItem) -> Unit,
    onInfoSelected: (FileItem) -> Unit,
    onCompressSelected: () -> Unit,
    onExtractArchive: (String, List<String>?) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onRemoveShortcut: (String) -> Unit,
    isFolderShortcut: (nodeId: String, path: String) -> Boolean = { _, _ -> false },
    onToggleShortcut: (nodeId: String, nodeAlias: String, path: String) -> Unit = { _, _, _ -> },
    isPathExcludedFromIndex: (String) -> Boolean = { false },
    onToggleExcludedFromIndex: (String) -> Unit = {},
    onClearPendingScroll: () -> Unit = {},
) {
    val isLocal = node?.isLocal == true
    val haptic = LocalHapticFeedback.current
    val internalLabel = stringResource(R.string.mf_internal_storage)
    var sortSheetOpen by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var deviceMenuOpen by remember { mutableStateOf(false) }
    var overflowMenuOpen by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    val listState = remember(
        state.activeNodeId, state.currentPath, state.archivePath, state.archiveInnerPath,
        state.sortField, state.sortAscending, showHiddenFiles,
    ) { LazyListState() }
    val gridState = remember(
        state.activeNodeId, state.currentPath, state.archivePath, state.archiveInnerPath,
        state.sortField, state.sortAscending, showHiddenFiles,
    ) { LazyGridState() }

    // Scroll & briefly highlight target item from Search -> "Go to path".
    // Split into two LaunchedEffects so clearing pendingScrollToKey never cancels the clear timer!
    var highlightedKey by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.pendingScrollToKey, state.entries) {
        val target = state.pendingScrollToKey ?: return@LaunchedEffect
        val idx = state.entries.indexOfFirst { it.key == target }
        if (idx >= 0) {
            highlightedKey = target
            withFrameNanos { }
            if (state.gridView) gridState.animateScrollToItem(idx) else listState.animateScrollToItem(idx)
            onClearPendingScroll()
        }
    }
    LaunchedEffect(highlightedKey) {
        if (highlightedKey != null) {
            delay(1_600L)
            highlightedKey = null
        }
    }

    // Contextual "Files" jump pill only when a folder has many subfolders and files below the fold.
    val folderCount = remember(state.entries) { state.entries.count { it.isDirectory } }
    val firstFileIndex = remember(state.entries) { state.entries.indexOfFirst { !it.isDirectory } }
    val showJumpToFiles by remember(state.entries, state.gridView, state.isSelecting, state.currentPath, state.isInArchive) {
        derivedStateOf {
            if (state.isSelecting || state.currentPath.isEmpty() || state.isInArchive) return@derivedStateOf false
            if (folderCount < 8 || firstFileIndex < 0) return@derivedStateOf false
            val lastVisible = if (state.gridView) {
                gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            } else {
                listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            }
            firstFileIndex > lastVisible
        }
    }

    BackHandler(enabled = true) {
        onNavigateBack()
    }

    Scaffold(
        topBar = {
            if (state.isSelecting) {
                val selectedItems = remember(state.selectedKeys, state.entries, state.selectedItemsByKey) {
                    state.selectedKeys.mapNotNull { key ->
                        state.selectedItemsByKey[key] ?: state.entries.firstOrNull { it.key == key }
                    }
                }
                val singleSelected = selectedItems.singleOrNull()
                val excludedItems = remember(state.excludedSelectionKeys, state.excludedItemsByKey, state.entries) {
                    state.excludedSelectionKeys.mapNotNull { key ->
                        state.excludedItemsByKey[key] ?: state.entries.firstOrNull { it.key == key }
                    }
                }
                SelectionTopAppBar(
                    selectedItems = selectedItems,
                    excludedItems = excludedItems,
                    selectedCount = state.selectedKeys.size,
                    onClearSelection = onClearSelection,
                    onSelectAll = onSelectAll,
                    selectAllTestTag = "browse_select_all",
                    onDelete = if (state.isInArchive) null else onDeleteSelected,
                    menuItems = { dismiss ->
                        val arc = state.archivePath
                        if (arc != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_extract_selected)) },
                                onClick = { dismiss(); onExtractArchive(arc, selectedItems.map { it.path }) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_extract_all)) },
                                onClick = { dismiss(); onExtractArchive(arc, null) },
                            )
                        } else {
                            if (!isLocal) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_save_downloads)) }, onClick = { dismiss(); onSaveSelected() })
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_preload_temp)) }, onClick = { dismiss(); onPreloadSelected(false) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_pin_offline)) }, onClick = { dismiss(); onPreloadSelected(true) })
                            }
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_send_to_device)) }, onClick = { dismiss(); onSendSelected() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_copy_to)) }, onClick = { dismiss(); onCopySelected() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_move_to)) }, onClick = { dismiss(); onMoveSelected() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_compress_zip)) }, onClick = { dismiss(); onCompressSelected() })
                            if (singleSelected != null && !singleSelected.isDirectory && isExplorableArchiveName(singleSelected.name)) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_explore_contents)) },
                                    onClick = { dismiss(); onClearSelection(); onOpenArchive(singleSelected, "") },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_extract_to)) },
                                    onClick = { dismiss(); onExtractArchive(singleSelected.path, null) },
                                )
                            }
                            if (singleSelected != null && singleSelected.isDirectory && node != null) {
                                HorizontalDivider()
                                val pinned = isFolderShortcut(node.id, singleSelected.path)
                                DropdownMenuItem(
                                    text = { Text(stringResource(if (pinned) R.string.mf_remove_shortcut else R.string.mf_add_shortcut)) },
                                    onClick = {
                                        dismiss()
                                        onToggleShortcut(node.id, node.alias, singleSelected.path)
                                        onClearSelection()
                                    },
                                )
                                if (isLocal && singleSelected.path != "root" && !singleSelected.path.startsWith("root/")) {
                                    val excluded = isPathExcludedFromIndex(singleSelected.path)
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (excluded) R.string.mf_include_in_indexing else R.string.mf_exclude_from_indexing)) },
                                        onClick = {
                                            dismiss()
                                            onToggleExcludedFromIndex(singleSelected.path)
                                            onClearSelection()
                                        },
                                    )
                                }
                            }
                            if (singleSelected != null) {
                                HorizontalDivider()
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_rename)) }, onClick = { dismiss(); onRenameSelected(singleSelected) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_open_share)) }, onClick = { dismiss(); onShareItem(singleSelected) })
                                DropdownMenuItem(text = { Text(stringResource(R.string.mf_info)) }, onClick = { dismiss(); onInfoSelected(singleSelected) })
                            }
                            if (isLocal && state.currentPath != "root" && !state.currentPath.startsWith("root/")) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_delete_permanently), color = MaterialTheme.colorScheme.error) },
                                    onClick = { dismiss(); onDeleteSelectedPermanently() },
                                )
                            }
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(48.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    onClick = { onNavigateBack() },
                                    onLongClick = {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onGoHome()
                                    },
                                )
                                .testTag("browse_back_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowBack,
                                contentDescription = stringResource(
                                    if (state.currentPath.isEmpty() && !state.isInArchive) {
                                        R.string.mf_back_to_home
                                    } else {
                                        R.string.mf_parent_folder
                                    },
                                ),
                            )
                        }
                    },
                    title = {
                        val thisDeviceLabel = stringResource(R.string.mf_this_device)
                        val titleLabel = when {
                            node == null -> stringResource(R.string.mf_browse)
                            node.isLocal -> thisDeviceLabel
                            else -> node.alias
                        }
                        Box {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { deviceMenuOpen = true }
                                    .padding(horizontal = 6.dp, vertical = 4.dp)
                                    .testTag("browse_device_switcher"),
                            ) {
                                Text(
                                    text = titleLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Icon(
                                    Icons.Rounded.ArrowDropDown,
                                    contentDescription = stringResource(R.string.mf_switch_device),
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            DropdownMenu(expanded = deviceMenuOpen, onDismissRequest = { deviceMenuOpen = false }) {
                                nodes.forEach { target ->
                                    val label = if (target.isLocal) thisDeviceLabel else target.alias
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = label,
                                                fontWeight = if (target.id == node?.id) FontWeight.Bold else FontWeight.Normal,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        onClick = {
                                            deviceMenuOpen = false
                                            if (target.id != node?.id) onSwitchNode(target)
                                        },
                                    )
                                }
                            }
                        }
                    },
                    actions = {
                        if (!state.isInArchive) {
                            IconButton(
                                onClick = onOpenSearchFolder,
                                modifier = Modifier.testTag("browse_search_button"),
                            ) {
                                Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.mf_search_folder))
                            }
                        }
                        var viewMenuOpen by remember { mutableStateOf(false) }
                        Box {
                            IconButton(
                                onClick = { viewMenuOpen = true },
                                modifier = Modifier.testTag("browse_view_mode_button"),
                            ) {
                                Icon(
                                    imageVector = when {
                                        state.gridView -> Icons.Rounded.GridView
                                        compactDensity -> Icons.Rounded.ViewCompact
                                        else -> Icons.AutoMirrored.Rounded.ViewList
                                    },
                                    contentDescription = stringResource(R.string.mf_view_mode),
                                )
                            }
                            DropdownMenu(expanded = viewMenuOpen, onDismissRequest = { viewMenuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_list_view)) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.ViewList, contentDescription = null) },
                                    trailingIcon = if (!state.gridView && !compactDensity) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                    onClick = {
                                        viewMenuOpen = false
                                        if (state.gridView) onToggleGrid()
                                        if (compactDensity) onToggleCompact()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_compact_list)) },
                                    leadingIcon = { Icon(Icons.Rounded.ViewCompact, contentDescription = null) },
                                    trailingIcon = if (!state.gridView && compactDensity) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                    onClick = {
                                        viewMenuOpen = false
                                        if (state.gridView) onToggleGrid()
                                        if (!compactDensity) onToggleCompact()
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_grid_view)) },
                                    leadingIcon = { Icon(Icons.Rounded.GridView, contentDescription = null) },
                                    trailingIcon = if (state.gridView) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                    onClick = {
                                        viewMenuOpen = false
                                        if (!state.gridView) onToggleGrid()
                                    },
                                )
                            }
                        }
                        IconButton(
                            onClick = { sortSheetOpen = true },
                            modifier = Modifier.testTag("browse_sort_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.mf_sort_by))
                        }
                        Box {
                            IconButton(onClick = { overflowMenuOpen = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.mf_more_options))
                            }
                            DropdownMenu(expanded = overflowMenuOpen, onDismissRequest = { overflowMenuOpen = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_go_home)) },
                                    leadingIcon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                                    onClick = { overflowMenuOpen = false; onGoHome() },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.mf_show_hidden)) },
                                    trailingIcon = if (showHiddenFiles) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                    onClick = { overflowMenuOpen = false; onToggleShowHidden() },
                                )
                                if (node != null && state.currentPath.isNotEmpty() && !state.isInArchive) {
                                    val pinned = isFolderShortcut(node.id, state.currentPath)
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (pinned) R.string.mf_remove_shortcut else R.string.mf_add_shortcut)) },
                                        onClick = {
                                            overflowMenuOpen = false
                                            onToggleShortcut(node.id, node.alias, state.currentPath)
                                        },
                                    )
                                }
                                if (isLocal && state.currentPath.isNotEmpty() && !state.isInArchive &&
                                    state.currentPath != "root" && !state.currentPath.startsWith("root/")
                                ) {
                                    val excluded = isPathExcludedFromIndex(state.currentPath)
                                    DropdownMenuItem(
                                        text = { Text(stringResource(if (excluded) R.string.mf_include_in_indexing else R.string.mf_exclude_from_indexing)) },
                                        trailingIcon = if (excluded) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                        onClick = {
                                            overflowMenuOpen = false
                                            onToggleExcludedFromIndex(state.currentPath)
                                        },
                                    )
                                }
                                if (!isLocal && !state.isInArchive) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.mf_save_folder_offline)) },
                                        onClick = { overflowMenuOpen = false; onPreloadFolder() },
                                    )
                                }
                                state.archivePath?.let { arc ->
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.mf_extract_all)) },
                                        onClick = { overflowMenuOpen = false; onExtractArchive(arc, null) },
                                    )
                                }
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            if (!state.isSelecting && !state.isInArchive) {
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    AnimatedVisibility(visible = showJumpToFiles) {
                        androidx.compose.material3.SmallFloatingActionButton(
                            onClick = {
                                coroutineScope.launch {
                                    if (firstFileIndex >= 0) {
                                        if (state.gridView) gridState.animateScrollToItem(firstFileIndex)
                                        else listState.animateScrollToItem(firstFileIndex)
                                    }
                                }
                            },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("browse_jump_files_button"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(Icons.Rounded.ArrowDownward, contentDescription = stringResource(R.string.mf_jump_to_files), modifier = Modifier.size(16.dp))
                                Text(stringResource(R.string.mf_files_pill), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                    FloatingActionButton(
                        onClick = { showNewFolder = true },
                        modifier = Modifier.testTag("browse_new_folder_fab"),
                    ) {
                        Icon(Icons.Rounded.CreateNewFolder, contentDescription = stringResource(R.string.mf_new_folder))
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.currentPath.isNotEmpty() || state.isInArchive) {
                BreadcrumbRow(
                    path = state.currentPath,
                    rootLabels = state.rootLabels,
                    archivePath = state.archivePath,
                    archiveInnerPath = state.archiveInnerPath,
                    onSegmentClick = { target ->
                        if (node != null) onOpenFolder(node.id, target)
                    },
                    onArchiveSegmentClick = { inner ->
                        val arc = state.archivePath
                        if (node != null && arc != null) {
                            onOpenArchive(
                                FileItem(
                                    nodeId = node.id, nodeAlias = node.alias,
                                    name = arc.substringAfterLast('/'), path = arc,
                                    isDirectory = false, sizeBytes = 0L, modifiedEpochMs = 0L,
                                    mimeType = "application/zip", category = MediaCategory.Archives,
                                    isHidden = false, isLocal = node.isLocal,
                                ),
                                inner,
                            )
                        }
                    },
                )
            }

            // Remote preload progress banner
            AnimatedVisibility(visible = preloadState.active && !isLocal) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(
                                    R.string.mf_preloading_progress,
                                    preloadState.itemsDone,
                                    preloadState.itemsTotal,
                                    FormatUtils.formatBytes(preloadState.bytesDone),
                                ),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            TextButton(onClick = onCancelPreload) { Text(stringResource(R.string.mf_cancel)) }
                        }
                        LinearProgressIndicator(
                            progress = {
                                if (preloadState.itemsTotal > 0) preloadState.itemsDone.toFloat() / preloadState.itemsTotal
                                else 0f
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            // Folder count bar
            val isRootView = state.currentPath.isEmpty() && !state.isInArchive
            val storageLabel = "${state.entries.size} ${stringResource(if (state.entries.size == 1) R.string.mf_storage_singular else R.string.mf_storage_plural)}"
            val shortcutLabel = "${shortcuts.size} ${stringResource(if (shortcuts.size == 1) R.string.mf_shortcut_singular else R.string.mf_shortcut_plural)}"
            val itemLabel = "${state.entries.size} ${stringResource(if (state.entries.size == 1) R.string.mf_item_singular else R.string.mf_item_plural)}"
            val countText = if (isRootView) {
                if (shortcuts.isNotEmpty()) "$storageLabel · $shortcutLabel" else storageLabel
            } else {
                itemLabel
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    countText,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.error != null) {
                    Text(
                        state.error,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            PullToRefreshBox(
                isRefreshing = state.isRefreshing,
                onRefresh = onRefreshFolder,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            ) {
                when {
                    state.isLoading -> Box(modifier = Modifier.fillMaxSize()) {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    }
                    state.entries.isEmpty() && !(isRootView && shortcuts.isNotEmpty()) -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            state.error ?: stringResource(R.string.mf_folder_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.gridView -> Box(modifier = Modifier.fillMaxSize()) {
                    LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(112.dp),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (isRootView && state.entries.isNotEmpty()) {
                            item(
                                key = "header_storage",
                                span = { GridItemSpan(maxLineSpan) },
                                contentType = "section_header",
                            ) {
                                BrowseSectionHeader(stringResource(R.string.mf_storage), modifier = Modifier.padding(horizontal = 4.dp))
                            }
                        }
                        items(
                            state.entries,
                            key = { it.key },
                            contentType = { item ->
                                when {
                                    item.isDirectory -> "folder"
                                    item.category == MediaCategory.Images -> "image"
                                    item.category == MediaCategory.Videos -> "video"
                                    else -> "file"
                                }
                            },
                        ) { item ->
                            val selected = state.isKeySelected(item.key, item.path, item.nodeId)
                            val tier = if (isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                            FileGridTile(
                                item = item,
                                isLocal = isLocal,
                                cacheTier = tier,
                                selected = selected,
                                highlighted = !selected && highlightedKey == item.key,
                                thumbnailUrl = remember(item.key, item.modifiedEpochMs, state.isInArchive) {
                                    when {
                                        item.isDirectory -> ""
                                        state.isInArchive && item.category == MediaCategory.Videos -> ""
                                        item.category == MediaCategory.Images -> resolveThumbnailUrl(item)
                                        item.category == MediaCategory.Videos ||
                                            item.category == MediaCategory.Audio ||
                                            (item.isLocal && (item.name.endsWith(".pdf", ignoreCase = true) || item.name.endsWith(".apk", ignoreCase = true))) ->
                                            resolveMediaUrl(item)
                                        else -> ""
                                    }
                                },
                                thumbnailHeaders = remember(item.nodeId, item.isDirectory, item.category) {
                                    if (!item.isDirectory && (
                                            item.category == MediaCategory.Images ||
                                            item.category == MediaCategory.Videos ||
                                            item.category == MediaCategory.Audio
                                        )
                                    ) resolveAuthHeaders(item) else emptyMap()
                                },
                                onClick = {
                                    if (state.isSelecting) onToggleSelect(item)
                                    else if (item.isDirectory && !state.isInArchive) onOpenFolder(item.nodeId, item.path)
                                    else onOpenMedia(item)
                                },
                                onLongClick = { onToggleSelect(item) },
                                onOpenArchiveFolder = if (state.isSelecting && item.isDirectory && node != null) {
                                    val arc = state.archivePath
                                    if (state.isInArchive && arc != null) ({
                                        onOpenArchive(
                                            FileItem(
                                                nodeId = node.id, nodeAlias = node.alias,
                                                name = arc.substringAfterLast('/'), path = arc,
                                                isDirectory = false, sizeBytes = 0L, modifiedEpochMs = 0L,
                                                mimeType = "application/zip", category = MediaCategory.Archives,
                                                isHidden = false, isLocal = node.isLocal,
                                            ),
                                            item.path,
                                        )
                                    }) else ({ onOpenFolder(item.nodeId, item.path) })
                                } else null,
                            )
                        }
                        if (isRootView && shortcuts.isNotEmpty()) {
                            item(
                                key = "header_shortcuts",
                                span = { GridItemSpan(maxLineSpan) },
                                contentType = "section_header",
                            ) {
                                BrowseSectionHeader(
                                    stringResource(R.string.mf_shortcuts),
                                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 8.dp),
                                )
                            }
                            items(
                                shortcuts,
                                key = { "sc_${it.id}" },
                                contentType = { "shortcut" },
                            ) { shortcut ->
                                ShortcutGridTile(
                                    shortcut = shortcut,
                                    enabled = !state.isSelecting,
                                    onClick = { onOpenFolder(shortcut.nodeId, shortcut.path) },
                                )
                            }
                        }
                    }
                    VerticalFastScrollbar(
                        gridState = gridState,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                    }
                    else -> Box(modifier = Modifier.fillMaxSize()) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = 88.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        if (isRootView && state.entries.isNotEmpty()) {
                            item(key = "header_storage", contentType = "section_header") {
                                BrowseSectionHeader(
                                    stringResource(R.string.mf_storage),
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                            }
                        }
                        items(
                            state.entries,
                            key = { it.key },
                            contentType = { item ->
                                when {
                                    item.isDirectory -> "folder"
                                    item.category == MediaCategory.Images -> "image"
                                    item.category == MediaCategory.Videos -> "video"
                                    else -> "file"
                                }
                            },
                        ) { item ->
                            val selected = state.isKeySelected(item.key, item.path, item.nodeId)
                            val tier = if (isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                            FileListRow(
                                item = item,
                                isLocal = isLocal,
                                cacheTier = tier,
                                selected = selected,
                                highlighted = !selected && highlightedKey == item.key,
                                compact = compactDensity,
                                sortField = state.sortField,
                                thumbnailUrl = remember(item.key, item.modifiedEpochMs, state.isInArchive) {
                                    when {
                                        item.isDirectory -> ""
                                        state.isInArchive && item.category == MediaCategory.Videos -> ""
                                        item.category == MediaCategory.Images -> resolveThumbnailUrl(item)
                                        item.category == MediaCategory.Videos ||
                                            item.category == MediaCategory.Audio ||
                                            (item.isLocal && (item.name.endsWith(".pdf", ignoreCase = true) || item.name.endsWith(".apk", ignoreCase = true))) ->
                                            resolveMediaUrl(item)
                                        else -> ""
                                    }
                                },
                                thumbnailHeaders = remember(item.nodeId, item.isDirectory, item.category) {
                                    if (!item.isDirectory && (
                                            item.category == MediaCategory.Images ||
                                            item.category == MediaCategory.Videos ||
                                            item.category == MediaCategory.Audio
                                        )
                                    ) resolveAuthHeaders(item) else emptyMap()
                                },
                                onClick = {
                                    if (state.isSelecting) onToggleSelect(item)
                                    else if (item.isDirectory && !state.isInArchive) onOpenFolder(item.nodeId, item.path)
                                    else onOpenMedia(item)
                                },
                                onLongClick = { onToggleSelect(item) },
                                onOpenArchiveFolder = if (state.isSelecting && item.isDirectory && node != null) {
                                    val arc = state.archivePath
                                    if (state.isInArchive && arc != null) ({
                                        onOpenArchive(
                                            FileItem(
                                                nodeId = node.id, nodeAlias = node.alias,
                                                name = arc.substringAfterLast('/'), path = arc,
                                                isDirectory = false, sizeBytes = 0L, modifiedEpochMs = 0L,
                                                mimeType = "application/zip", category = MediaCategory.Archives,
                                                isHidden = false, isLocal = node.isLocal,
                                            ),
                                            item.path,
                                        )
                                    }) else ({ onOpenFolder(item.nodeId, item.path) })
                                } else null,
                            )
                        }
                        if (isRootView && shortcuts.isNotEmpty()) {
                            item(key = "header_shortcuts", contentType = "section_header") {
                                BrowseSectionHeader(
                                    stringResource(R.string.mf_shortcuts),
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp),
                                )
                            }
                            items(
                                shortcuts,
                                key = { "sc_${it.id}" },
                                contentType = { "shortcut" },
                            ) { shortcut ->
                                ShortcutListRow(
                                    shortcut = shortcut,
                                    compact = compactDensity,
                                    enabled = !state.isSelecting,
                                    onClick = { onOpenFolder(shortcut.nodeId, shortcut.path) },
                                    onRemove = { onRemoveShortcut(shortcut.id) },
                                )
                            }
                        }
                    }
                    VerticalFastScrollbar(
                        listState = listState,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                    }
                }
            }
        }
    }

    if (sortSheetOpen) {
        val sortOptions = listOf(
            Triple(stringResource(R.string.mf_sort_newest), SortField.MODIFIED, false),
            Triple(stringResource(R.string.mf_sort_oldest), SortField.MODIFIED, true),
            Triple(stringResource(R.string.mf_sort_largest), SortField.SIZE, false),
            Triple(stringResource(R.string.mf_sort_smallest), SortField.SIZE, true),
            Triple(stringResource(R.string.mf_sort_name_az), SortField.NAME, true),
            Triple(stringResource(R.string.mf_sort_name_za), SortField.NAME, false),
        )
        ModalBottomSheet(onDismissRequest = { sortSheetOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    stringResource(R.string.mf_sort_by),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
                )
                sortOptions.forEach { (label, field, ascending) ->
                    val active = state.sortField == field && state.sortAscending == ascending
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSetSort(field, ascending)
                                sortSheetOpen = false
                            }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        RadioButton(selected = active, onClick = null)
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showNewFolder) {
        TextInputDialog(
            title = stringResource(R.string.mf_new_folder),
            initial = "",
            label = stringResource(R.string.mf_folder_name),
            confirmText = stringResource(R.string.mf_create),
            onDismiss = { showNewFolder = false },
            onConfirm = {
                onCreateFolder(it)
                showNewFolder = false
            },
        )
    }
}

@Composable
private fun BreadcrumbRow(
    path: String,
    rootLabels: Map<String, String>,
    archivePath: String?,
    archiveInnerPath: String,
    onSegmentClick: (String) -> Unit,
    onArchiveSegmentClick: (String) -> Unit,
) {
    val segments = remember(path) { path.split('/').filter { it.isNotBlank() } }
    val arcSegments = remember(archiveInnerPath) { archiveInnerPath.split('/').filter { it.isNotBlank() } }
    val scrollState = rememberScrollState()
    LaunchedEffect(path, archivePath, archiveInnerPath) {
        withFrameNanos { }
        withFrameNanos { }
        scrollState.animateScrollTo(scrollState.maxValue)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 6.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(scrollState),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { onSegmentClick("") }, modifier = Modifier.size(34.dp)) {
                Icon(
                    Icons.Rounded.Storage,
                    contentDescription = stringResource(R.string.mf_all_storage),
                    modifier = Modifier.size(18.dp),
                )
            }
            segments.forEachIndexed { idx, seg ->
                Icon(
                    Icons.Rounded.ChevronRight, contentDescription = null,
                    modifier = Modifier.size(16.dp).wrapContentWidth(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val target = segments.take(idx + 1).joinToString("/")
                val label = if (idx == 0) {
                    when (seg) {
                        "root" -> "/"
                        "internal" -> stringResource(R.string.mf_internal_storage)
                        else -> rootLabels[seg] ?: seg
                    }
                } else seg
                TextButton(
                    onClick = { onSegmentClick(target) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    Text(label, maxLines = 1, softWrap = false, modifier = Modifier.wrapContentWidth())
                }
            }
            if (archivePath != null) {
                Icon(
                    Icons.Rounded.ChevronRight, contentDescription = null,
                    modifier = Modifier.size(16.dp).wrapContentWidth(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(
                    onClick = { onArchiveSegmentClick("") },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    Icon(Icons.Rounded.FolderZip, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(archivePath.substringAfterLast('/'), maxLines = 1, softWrap = false)
                }
                arcSegments.forEachIndexed { idx, seg ->
                    Icon(
                        Icons.Rounded.ChevronRight, contentDescription = null,
                        modifier = Modifier.size(16.dp).wrapContentWidth(),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val target = arcSegments.take(idx + 1).joinToString("/")
                    TextButton(
                        onClick = { onArchiveSegmentClick(target) },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.wrapContentWidth(),
                    ) {
                        Text(seg, maxLines = 1, softWrap = false, modifier = Modifier.wrapContentWidth())
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileListRow(
    item: FileItem,
    isLocal: Boolean,
    cacheTier: CacheTier,
    selected: Boolean,
    highlighted: Boolean = false,
    compact: Boolean,
    sortField: SortField,
    thumbnailUrl: String,
    thumbnailHeaders: Map<String, String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenArchiveFolder: (() -> Unit)? = null,
) {
    val bg = when {
        selected -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
        highlighted -> MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
        else -> MaterialTheme.colorScheme.surface
    }
    val vertPad = if (compact) 7.dp else 12.dp

    Surface(
        color = bg,
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = vertPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier.size(if (compact) 40.dp else 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp),
                    )
                } else {
                    FileThumbnail(item, thumbnailUrl, thumbnailHeaders, Modifier.fillMaxSize())
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                val (stem, extension) = splitStemAndExtension(item.name)
                val nameStyle =
                    if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = stem,
                        style = nameStyle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (extension.isNotEmpty()) {
                        Text(
                            text = extension,
                            style = nameStyle,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                val subtitle: String? = if (item.isDirectory) {
                    when (sortField) {
                        SortField.NAME -> null
                        SortField.SIZE -> FormatUtils.formatBytes(item.sizeBytes)
                        SortField.MODIFIED -> FormatUtils.formatDateOrTime(item.modifiedEpochMs)
                    }
                } else {
                    val dateStr = if (sortField == SortField.MODIFIED) {
                        FormatUtils.formatDateOrTime(item.modifiedEpochMs)
                    } else {
                        FormatUtils.formatDate(item.modifiedEpochMs)
                    }
                    "${FormatUtils.formatBytes(item.sizeBytes)} · $dateStr"
                }
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            if (!isLocal && !item.isDirectory) {
                when (cacheTier) {
                    CacheTier.PINNED -> Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = stringResource(R.string.mf_pinned),
                        tint = StatusPinned,
                        modifier = Modifier.size(18.dp),
                    )
                    CacheTier.TEMP_CACHED -> Icon(
                        Icons.Rounded.CloudDone,
                        contentDescription = stringResource(R.string.mf_cached),
                        tint = StatusCached,
                        modifier = Modifier.size(18.dp),
                    )
                    else -> {}
                }
            }
            if (onOpenArchiveFolder != null) {
                IconButton(
                    onClick = onOpenArchiveFolder,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = stringResource(R.string.mf_open_folder_cd, item.name),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileGridTile(
    item: FileItem,
    isLocal: Boolean,
    cacheTier: CacheTier,
    selected: Boolean,
    highlighted: Boolean = false,
    thumbnailUrl: String,
    thumbnailHeaders: Map<String, String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onOpenArchiveFolder: (() -> Unit)? = null,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = when {
            selected -> MaterialTheme.colorScheme.primaryContainer
            highlighted -> MaterialTheme.colorScheme.tertiaryContainer
            else -> MaterialTheme.colorScheme.surfaceContainer
        },
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(36.dp),
                    )
                } else {
                    FileThumbnail(item, thumbnailUrl, thumbnailHeaders, Modifier.fillMaxSize())
                }
                if (!isLocal && cacheTier == CacheTier.PINNED) {
                    Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = stringResource(R.string.mf_pinned),
                        tint = StatusPinned,
                        modifier = Modifier.size(14.dp).align(Alignment.TopEnd),
                    )
                }
                if (onOpenArchiveFolder != null) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onOpenArchiveFolder),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = stringResource(R.string.mf_open_folder_cd, item.name),
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }

            Text(
                item.name,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun FileThumbnail(
    item: FileItem,
    url: String,
    headers: Map<String, String>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isPdf = !item.isDirectory && item.isLocal && item.name.endsWith(".pdf", ignoreCase = true)
    val isApk = !item.isDirectory && item.isLocal && item.name.endsWith(".apk", ignoreCase = true)
    val extractedThumbFile = if (!item.isDirectory && url.isNotBlank()) {
        when {
            item.category == MediaCategory.Videos ->
                produceState<File?>(initialValue = null, item.key, url, headers) {
                    val started = SystemClock.elapsedRealtime()
                    value = VideoThumbnails.get(context).load(item, url, headers)
                    if (BuildConfig.DEBUG) {
                        Log.d("MeshFilesBrowse", "video thumbnail ${SystemClock.elapsedRealtime() - started} ms path=${item.path}")
                    }
                }.value
            item.category == MediaCategory.Audio ->
                produceState<File?>(initialValue = null, item.key, url, headers) {
                    value = VideoThumbnails.get(context).loadAudioArt(item, url, headers)
                }.value
            isPdf ->
                produceState<File?>(initialValue = null, item.key, url) {
                    value = VideoThumbnails.get(context).loadPdfThumb(item, url)
                }.value
            isApk ->
                produceState<File?>(initialValue = null, item.key, url) {
                    value = VideoThumbnails.get(context).loadApkIcon(item, url)
                }.value
            else -> null
        }
    } else null

    Box(modifier = modifier.clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        if (item.isDirectory) {
            Icon(
                imageVector = Icons.Rounded.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(30.dp),
            )
        } else if (!(isApk && extractedThumbFile != null)) {
            FileTypeBadge(item = item, modifier = Modifier.fillMaxSize())
        }
        when {
            item.category == MediaCategory.Images && !item.isDirectory && url.isNotBlank() -> {
                val request = remember(item.key, item.modifiedEpochMs, url, headers) {
                    var startedAt = 0L
                    ImageRequest.Builder(context)
                        .data(url)
                        .apply { headers.forEach { (key, value) -> addHeader(key, value) } }
                        .memoryCacheKey("${item.key}:${item.modifiedEpochMs}")
                        .diskCacheKey("${item.key}:${item.modifiedEpochMs}")
                        .size(320, 320)
                        .crossfade(false)
                        .listener(
                            onStart = { startedAt = SystemClock.elapsedRealtime() },
                            onSuccess = { _, _ ->
                                if (BuildConfig.DEBUG) {
                                    Log.d("MeshFilesBrowse", "thumbnail ${SystemClock.elapsedRealtime() - startedAt} ms path=${item.path}")
                                }
                            },
                            onError = { _, _ ->
                                if (BuildConfig.DEBUG) Log.d("MeshFilesBrowse", "thumbnail failed path=${item.path}")
                            },
                        )
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            extractedThumbFile != null -> {
                AsyncImage(
                    model = extractedThumbFile,
                    contentDescription = item.name,
                    contentScale = if (isApk) ContentScale.Fit else ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(if (isApk) 2.dp else 0.dp),
                )
            }
        }
        if (item.category == MediaCategory.Videos && extractedThumbFile != null) {
            VideoPlayBadge(modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun BrowseSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.testTag("browse_section_${title.lowercase()}"),
    )
}

@Composable
private fun ShortcutListRow(
    shortcut: PinnedShortcut,
    compact: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val vertPad = if (compact) 7.dp else 11.dp
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("browse_shortcut_${shortcut.id}"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = vertPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                modifier = Modifier.size(if (compact) 40.dp else 44.dp),
            ) {
                val isRemote = shortcut.nodeId != "local"
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = if (isRemote) Icons.Rounded.Hub else Icons.Rounded.Smartphone,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = shortcut.label,
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val internalLabel = stringResource(R.string.mf_internal_storage)
                Text(
                    text = (if (shortcut.nodeId != "local") "${shortcut.nodeAlias} · " else "") +
                        FormatUtils.formatDisplayPath(shortcut.path, internalLabel = internalLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(
                onClick = onRemove,
                enabled = enabled,
            ) {
                Icon(
                    imageVector = Icons.Rounded.BookmarkRemove,
                    contentDescription = stringResource(R.string.mf_remove_shortcut_cd, shortcut.label),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun ShortcutGridTile(
    shortcut: PinnedShortcut,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .testTag("browse_shortcut_${shortcut.id}"),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Folder,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Text(
                text = shortcut.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    label: String,
    confirmText: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                label = { Text(label) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
        confirmButton = {
            Button(
                onClick = { onConfirm(value.trim()) },
                enabled = value.trim().isNotEmpty(),
            ) {
                Text(confirmText)
            }
        },
    )
}
