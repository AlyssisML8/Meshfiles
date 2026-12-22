package com.example.ui.screens

import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.example.data.rust.VideoThumbnails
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.example.BuildConfig
import com.example.data.contracts.CacheTier
import com.example.data.contracts.FileItem
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.data.contracts.PinnedShortcut
import com.example.data.contracts.PreloadState
import com.example.data.contracts.SortField
import com.example.ui.BrowseUiState
import com.example.ui.theme.StatusCached
import com.example.ui.theme.StatusPinned
import com.example.ui.util.FormatUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowseScreen(
    node: MeshNode?,
    state: BrowseUiState,
    shortcuts: List<PinnedShortcut>,
    slotStates: Map<String, CacheTier>,
    preloadState: PreloadState,
    compactDensity: Boolean,
    onNavigateBack: () -> Boolean,
    onOpenSearchFolder: () -> Unit,
    onOpenFolder: (String, String) -> Unit,
    onOpenMedia: (FileItem) -> Unit,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveMediaUrl: (FileItem) -> String,
    resolveAuthHeaders: (FileItem) -> Map<String, String>,
    onToggleGrid: () -> Unit,
    onSetSort: (SortField, Boolean) -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onCreateFolder: (String) -> Unit,
    onRenameItem: (FileItem, String) -> Unit,
    onDeleteSelected: () -> Unit,
    onSaveSelected: () -> Unit,
    onPreloadFolder: () -> Unit,
    onPreloadSelected: (Boolean) -> Unit,
    onCancelPreload: () -> Unit,
    onShareItem: (FileItem) -> Unit,
    onAddShortcut: () -> Unit,
    onRemoveShortcut: (String) -> Unit,
) {
    val isLocal = node?.isLocal == true
    var sortSheetOpen by remember { mutableStateOf(false) }
    var overflowExpanded by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    // Fresh state per folder: entering a folder (forward or back) starts at
    // the top instead of inheriting the previous list's scroll offset.
    // A plain refresh keeps the same path, so its scroll position survives.
    val listState = remember(state.activeNodeId, state.currentPath) { LazyListState() }
    val gridState = remember(state.activeNodeId, state.currentPath) { LazyGridState() }

    BackHandler(enabled = state.isSelecting || state.currentPath.isNotEmpty()) {
        onNavigateBack()
    }

    Scaffold(
        topBar = {
            if (state.isSelecting) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onClearSelection) {
                            Icon(Icons.Rounded.Close, contentDescription = "Cancel selection")
                        }
                    },
                    title = {
                        Column {
                            Text(FormatUtils.plural(state.selectedKeys.size, "selected"))
                            val selectedItems = remember(state.selectedKeys, state.entries) {
                                state.entries.filter { it.key in state.selectedKeys }
                            }
                            val selectedFolders = selectedItems.count { it.isDirectory }
                            val selectedFileBytes =
                                selectedItems.filter { !it.isDirectory }.sumOf { it.sizeBytes }
                            val subtitle = when {
                                selectedFolders > 0 && selectedItems.size > selectedFolders ->
                                    "${FormatUtils.formatBytes(selectedFileBytes)} · " +
                                        FormatUtils.plural(selectedFolders, "folder")
                                selectedFolders > 0 ->
                                    FormatUtils.plural(selectedFolders, "folder")
                                else -> FormatUtils.formatBytes(selectedFileBytes)
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onSelectAll,
                            modifier = Modifier.testTag("browse_select_all"),
                        ) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = "Select all")
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        if (state.currentPath.isNotEmpty()) {
                            IconButton(onClick = { onNavigateBack() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Parent folder")
                            }
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = node?.alias ?: "Browse",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = onOpenSearchFolder,
                            modifier = Modifier.testTag("browse_search_button"),
                        ) {
                            Icon(Icons.Rounded.Search, contentDescription = "Search current folder")
                        }
                        if (!isLocal) {
                            IconButton(
                                onClick = onPreloadFolder,
                                modifier = Modifier.testTag("browse_preload_folder"),
                            ) {
                                Icon(Icons.Rounded.CloudDownload, contentDescription = "Preload folder offline")
                            }
                        }
                        IconButton(onClick = onToggleGrid) {
                            Icon(
                                if (state.gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                contentDescription = "Toggle list or grid",
                            )
                        }
                        IconButton(
                            onClick = { sortSheetOpen = true },
                            modifier = Modifier.testTag("browse_sort_button"),
                        ) {
                            Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort by")
                        }
                        Box {
                            IconButton(
                                onClick = { overflowExpanded = true },
                                modifier = Modifier.testTag("browse_overflow_menu"),
                            ) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(
                                expanded = overflowExpanded,
                                onDismissRequest = { overflowExpanded = false },
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Pin folder shortcut") },
                                    leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, contentDescription = null) },
                                    enabled = state.currentPath.isNotEmpty(),
                                    onClick = {
                                        onAddShortcut()
                                        overflowExpanded = false
                                    },
                                    modifier = Modifier.testTag("browse_pin_folder_shortcut"),
                                )
                            }
                        }
                    },
                )
            }
        },
        floatingActionButton = {
            if (!state.isSelecting) {
                FloatingActionButton(
                    onClick = { showNewFolder = true },
                    modifier = Modifier.testTag("browse_new_folder_fab"),
                ) {
                    Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder")
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            BreadcrumbRow(
                prefix = node?.prefix ?: "local",
                path = state.currentPath,
                onSegmentClick = { target ->
                    if (node != null) onOpenFolder(node.id, target)
                },
            )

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
                                "Preloading ${preloadState.itemsDone}/${preloadState.itemsTotal} · ${FormatUtils.formatBytes(preloadState.bytesDone)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            TextButton(onClick = onCancelPreload) { Text("Cancel") }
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
            val isRootView = state.currentPath.isEmpty()
            val countText = if (isRootView) {
                if (shortcuts.isNotEmpty()) {
                    "${FormatUtils.plural(state.entries.size, "storage")} · ${FormatUtils.plural(shortcuts.size, "shortcut")}"
                } else {
                    FormatUtils.plural(state.entries.size, "storage")
                }
            } else {
                FormatUtils.plural(state.entries.size, "item")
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
            if (state.isRefreshing) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    state.isLoading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                    state.entries.isEmpty() && !(isRootView && shortcuts.isNotEmpty()) -> Column(
                        modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Icon(
                            Icons.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            state.error ?: "This folder is empty",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    state.gridView -> LazyVerticalGrid(
                        state = gridState,
                        columns = GridCells.Adaptive(112.dp),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (isRootView && state.entries.isNotEmpty()) {
                            item(
                                key = "header_storage",
                                span = { GridItemSpan(maxLineSpan) },
                                contentType = "section_header",
                            ) {
                                BrowseSectionHeader("Storage", modifier = Modifier.padding(horizontal = 4.dp))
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
                            val selected = state.selectedKeys.contains(item.key)
                            val tier = if (isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                            FileGridTile(
                                item = item,
                                isLocal = isLocal,
                                cacheTier = tier,
                                selected = selected,
                                // Videos carry their media URL (file or peer /file):
                                // the frame is extracted+cached client-side, the
                                // peer /thumb endpoint cannot decode video.
                                thumbnailUrl = when (item.category) {
                                    MediaCategory.Images -> resolveThumbnailUrl(item)
                                    MediaCategory.Videos -> resolveMediaUrl(item)
                                    else -> ""
                                },
                                thumbnailHeaders = if (item.category == MediaCategory.Images ||
                                    item.category == MediaCategory.Videos
                                ) resolveAuthHeaders(item) else emptyMap(),
                                onClick = {
                                    if (state.isSelecting) onToggleSelect(item)
                                    else if (item.isDirectory) onOpenFolder(item.nodeId, item.path)
                                    else onOpenMedia(item)
                                },
                                onLongClick = { onToggleSelect(item) },
                            )
                        }
                        if (isRootView && shortcuts.isNotEmpty()) {
                            item(
                                key = "header_shortcuts",
                                span = { GridItemSpan(maxLineSpan) },
                                contentType = "section_header",
                            ) {
                                BrowseSectionHeader(
                                    "Shortcuts",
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
                    else -> LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(bottom = 88.dp),
                    ) {
                        if (isRootView && state.entries.isNotEmpty()) {
                            item(key = "header_storage", contentType = "section_header") {
                                BrowseSectionHeader(
                                    "Storage",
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
                            val selected = state.selectedKeys.contains(item.key)
                            val tier = if (isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                            FileListRow(
                                item = item,
                                isLocal = isLocal,
                                cacheTier = tier,
                                selected = selected,
                                compact = compactDensity,
                                // Videos carry their media URL (file or peer /file):
                                // the frame is extracted+cached client-side, the
                                // peer /thumb endpoint cannot decode video.
                                thumbnailUrl = when (item.category) {
                                    MediaCategory.Images -> resolveThumbnailUrl(item)
                                    MediaCategory.Videos -> resolveMediaUrl(item)
                                    else -> ""
                                },
                                thumbnailHeaders = if (item.category == MediaCategory.Images ||
                                    item.category == MediaCategory.Videos
                                ) resolveAuthHeaders(item) else emptyMap(),
                                onClick = {
                                    if (state.isSelecting) onToggleSelect(item)
                                    else if (item.isDirectory) onOpenFolder(item.nodeId, item.path)
                                    else onOpenMedia(item)
                                },
                                onLongClick = { onToggleSelect(item) },
                            )
                        }
                        if (isRootView && shortcuts.isNotEmpty()) {
                            item(key = "header_shortcuts", contentType = "section_header") {
                                BrowseSectionHeader(
                                    "Shortcuts",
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
                }
            }
        }
    }

    if (sortSheetOpen) {
        val sortOptions = listOf(
            Triple("Newest first", SortField.MODIFIED, false),
            Triple("Oldest first", SortField.MODIFIED, true),
            Triple("Largest first", SortField.SIZE, false),
            Triple("Smallest first", SortField.SIZE, true),
            Triple("Name (A → Z)", SortField.NAME, true),
            Triple("Name (Z → A)", SortField.NAME, false),
        )
        ModalBottomSheet(onDismissRequest = { sortSheetOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    "Sort by",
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
            title = "New folder",
            initial = "",
            label = "Folder name",
            confirmText = "Create",
            onDismiss = { showNewFolder = false },
            onConfirm = {
                onCreateFolder(it)
                showNewFolder = false
            },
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
                onRenameItem(target, it)
                renameTarget = null
            },
        )
    }

    infoTarget?.let { FileInfoDialog(it, onDismiss = { infoTarget = null }) }
}

@Composable
fun SelectionBottomActionBar(
    isLocal: Boolean,
    singleSelected: FileItem?,
    onSave: () -> Unit,
    onPreload: () -> Unit,
    onPin: () -> Unit,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onRename: (FileItem) -> Unit,
    onShare: (FileItem) -> Unit,
    onInfo: (FileItem) -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        tonalElevation = 3.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (!isLocal) {
                ActionBarButton(Icons.Rounded.Download, "Save", onSave)
                ActionBarButton(Icons.Rounded.CloudDownload, "Preload", onPreload)
                ActionBarButton(Icons.Rounded.PushPin, "Pin", onPin)
            }
            ActionBarButton(Icons.Rounded.ContentCopy, "Copy", onCopy)
            ActionBarButton(Icons.Rounded.DriveFileMove, "Move", onMove)
            if (isLocal && singleSelected != null) {
                ActionBarButton(Icons.Rounded.Edit, "Rename") { onRename(singleSelected) }
            }
            if (singleSelected != null) {
                ActionBarButton(Icons.Rounded.Share, "Share") { onShare(singleSelected) }
                if (isLocal) {
                    ActionBarButton(Icons.Rounded.Info, "Info") { onInfo(singleSelected) }
                }
            }
            ActionBarButton(Icons.Rounded.Delete, "Delete", onDelete)
        }
    }
}

@Composable
private fun ActionBarButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.padding(horizontal = 4.dp),
    ) {
        IconButton(onClick = onClick) {
            Icon(icon, contentDescription = label)
        }
        Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun BreadcrumbRow(
    prefix: String,
    path: String,
    onSegmentClick: (String) -> Unit,
) {
    val segments = remember(path) { path.split('/').filter { it.isNotBlank() } }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, end = 6.dp, top = 2.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { onSegmentClick("") },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                modifier = Modifier.wrapContentWidth(),
            ) {
                Text(
                    prefix,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.wrapContentWidth(),
                )
            }
            segments.forEachIndexed { idx, seg ->
                Icon(
                    Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp).wrapContentWidth(),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val target = segments.take(idx + 1).joinToString("/")
                TextButton(
                    onClick = { onSegmentClick(target) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier = Modifier.wrapContentWidth(),
                ) {
                    Text(
                        seg,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.wrapContentWidth(),
                    )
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
    compact: Boolean,
    thumbnailUrl: String,
    thumbnailHeaders: Map<String, String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    val bg = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
    else MaterialTheme.colorScheme.surface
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
                val subtitle = if (item.isDirectory) {
                    item.childCount?.let { FormatUtils.plural(it, "item") } ?: "Folder"
                } else {
                    "${FormatUtils.formatBytes(item.sizeBytes)} · ${FormatUtils.formatDate(item.modifiedEpochMs)}"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (!isLocal && !item.isDirectory) {
                when (cacheTier) {
                    CacheTier.PINNED -> Icon(
                        Icons.Rounded.PushPin,
                        contentDescription = "Pinned offline",
                        tint = StatusPinned,
                        modifier = Modifier.size(18.dp),
                    )
                    CacheTier.TEMP_CACHED -> Icon(
                        Icons.Rounded.CloudDone,
                        contentDescription = "Cached",
                        tint = StatusCached,
                        modifier = Modifier.size(18.dp),
                    )
                    else -> {}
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
    thumbnailUrl: String,
    thumbnailHeaders: Map<String, String>,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (selected) MaterialTheme.colorScheme.primaryContainer
        else MaterialTheme.colorScheme.surfaceContainer,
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
                        contentDescription = "Pinned",
                        tint = StatusPinned,
                        modifier = Modifier.size(14.dp).align(Alignment.TopEnd),
                    )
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
private fun FileThumbnail(
    item: FileItem,
    url: String,
    headers: Map<String, String>,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // Video frames come from the persistent 320px disk cache (extracted once,
    // deduped + concurrency-capped there). produceState cancellation on
    // leaving composition cancels the pending extraction await.
    val videoThumbFile = if (!item.isDirectory && item.category == MediaCategory.Videos && url.isNotBlank()) {
        produceState<File?>(initialValue = null, item.key, url, headers) {
            val started = SystemClock.elapsedRealtime()
            value = VideoThumbnails.get(context).load(item, url, headers)
            if (BuildConfig.DEBUG) {
                Log.d("MeshFilesBrowse", "video thumbnail ${SystemClock.elapsedRealtime() - started} ms path=${item.path}")
            }
        }.value
    } else null

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Icon(
            imageVector = categoryIcon(item),
            contentDescription = null,
            tint = if (item.isDirectory) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(30.dp),
        )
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
                                    Log.d(
                                        "MeshFilesBrowse",
                                        "thumbnail ${SystemClock.elapsedRealtime() - startedAt} ms path=${item.path}",
                                    )
                                }
                            },
                            onError = { _, _ ->
                                if (BuildConfig.DEBUG) {
                                    Log.d("MeshFilesBrowse", "thumbnail failed path=${item.path}")
                                }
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
            item.category == MediaCategory.Videos && videoThumbFile != null -> {
                AsyncImage(
                    model = videoThumbFile,
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        if (item.category == MediaCategory.Videos && videoThumbFile != null) {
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
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(22.dp),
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
                Text(
                    text = shortcut.path,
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
                    contentDescription = "Remove ${shortcut.label} shortcut",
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
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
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
