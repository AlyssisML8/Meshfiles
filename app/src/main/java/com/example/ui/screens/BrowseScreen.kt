package com.example.ui.screens

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.BookmarkAdd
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
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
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
    allNodes: List<MeshNode>,
    shortcuts: List<PinnedShortcut>,
    state: BrowseUiState,
    slotStates: Map<String, CacheTier>,
    preloadState: PreloadState,
    compactDensity: Boolean,
    onNavigateBack: () -> Boolean,
    onOpenSearchFolder: () -> Unit,
    onOpenFolder: (String, String) -> Unit,
    onOpenMedia: (FileItem) -> Unit,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveAuthHeaders: (FileItem) -> Map<String, String>,
    onToggleGrid: () -> Unit,
    onSetSort: (SortField) -> Unit,
    onSetCommandBarOpen: (Boolean) -> Unit,
    onGoToPath: (String) -> Unit,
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
) {
    val isLocal = node?.isLocal == true
    var sortExpanded by remember { mutableStateOf(false) }
    var showNewFolder by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    var commandText by remember(state.commandBarOpen, state.currentPath, node?.prefix) {
        mutableStateOf(
            if (node != null) "${node.prefix}:/${state.currentPath}" else state.currentPath
        )
    }

    BackHandler(enabled = state.isSelecting || state.commandBarOpen || state.currentPath.isNotEmpty()) {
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
                        Text(FormatUtils.plural(state.selectedKeys.size, "selected"))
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
                        Box {
                            IconButton(onClick = { sortExpanded = true }) {
                                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = "Sort")
                            }
                            DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                                SortField.entries.forEach { field ->
                                    DropdownMenuItem(
                                            text = {
                                                Text(
                                                    if (state.sortField == field) {
                                                        "${field.label} ${if (state.sortAscending) "↑ Ascending" else "↓ Descending"}"
                                                    } else field.label
                                                )
                                            },
                                            leadingIcon = if (state.sortField == field) {
                                                { Icon(Icons.Rounded.CheckCircle, contentDescription = null) }
                                            } else null,
                                        onClick = {
                                            onSetSort(field)
                                            sortExpanded = false
                                        },
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Pin folder shortcut") },
                                    leadingIcon = { Icon(Icons.Rounded.BookmarkAdd, contentDescription = null) },
                                    onClick = {
                                        onAddShortcut()
                                        sortExpanded = false
                                    },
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
            // Breadcrumbs or Fuzzy Go-To Folder command bar
            if (state.commandBarOpen) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(
                        "Open location",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 4.dp, bottom = 4.dp),
                    )
                    OutlinedTextField(
                        value = commandText,
                        onValueChange = { commandText = it },
                        singleLine = true,
                        label = { Text("Go to folder (e.g. e7:/DCIM/Camera)") },
                        trailingIcon = {
                            IconButton(onClick = { onSetCommandBarOpen(false) }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Close command bar")
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { onGoToPath(commandText) }),
                        modifier = Modifier.fillMaxWidth().testTag("goto_command_input"),
                    )
                    val suggestions = remember(commandText, allNodes, state.recentPaths, shortcuts) {
                        val prefixes = allNodes.map { "${it.prefix}:/" }
                        val scPaths = shortcuts.map {
                            val prefix = allNodes.firstOrNull { n -> n.id == it.nodeId }?.prefix ?: "local"
                            "$prefix:/${it.path}"
                        }
                        (prefixes + state.recentPaths + scPaths).distinct().filter {
                            commandText.isBlank() || it.contains(commandText.trim(), ignoreCase = true)
                        }.take(6)
                    }
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        suggestions.forEach { sug ->
                            AssistChip(
                                onClick = {
                                    commandText = sug
                                    onGoToPath(sug)
                                },
                                label = { Text(sug, maxLines = 1) },
                            )
                        }
                    }
                }
            } else {
                BreadcrumbRow(
                    prefix = node?.prefix ?: "local",
                    path = state.currentPath,
                    onSegmentClick = { target ->
                        if (node != null) onOpenFolder(node.id, target)
                    },
                    onEditClick = { onSetCommandBarOpen(true) },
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    FormatUtils.plural(state.entries.size, "item"),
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
                    state.entries.isEmpty() -> Column(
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
                        columns = GridCells.Adaptive(112.dp),
                        contentPadding = PaddingValues(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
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
                                thumbnailUrl = if (item.category == MediaCategory.Images ||
                                    item.category == MediaCategory.Videos
                                ) resolveThumbnailUrl(item) else "",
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
                    }
                    else -> LazyColumn(
                        contentPadding = PaddingValues(bottom = 88.dp),
                    ) {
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
                                thumbnailUrl = if (item.category == MediaCategory.Images ||
                                    item.category == MediaCategory.Videos
                                ) resolveThumbnailUrl(item) else "",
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
                    }
                }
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
    onEditClick: () -> Unit,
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
            ) {
                Text(prefix, fontWeight = FontWeight.SemiBold)
            }
            segments.forEachIndexed { idx, seg ->
                Icon(
                    Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val target = segments.take(idx + 1).joinToString("/")
                TextButton(
                    onClick = { onSegmentClick(target) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(seg, maxLines = 1)
                }
            }
        }
        IconButton(
            onClick = onEditClick,
            modifier = Modifier.testTag("breadcrumb_edit_button"),
        ) {
            Icon(Icons.Rounded.Edit, contentDescription = "Go to path", modifier = Modifier.size(18.dp))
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
                Text(
                    text = item.name,
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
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
    val videoFrame = if (!item.isDirectory && item.category == MediaCategory.Videos && url.isNotBlank()) {
        produceState<android.graphics.Bitmap?>(initialValue = null, item.key, url, headers) {
            val started = SystemClock.elapsedRealtime()
            value = withContext(Dispatchers.IO) {
                val retriever = MediaMetadataRetriever()
                try {
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        retriever.setDataSource(url, headers)
                    } else {
                        val localPath = if (url.startsWith("file:")) Uri.parse(url).path ?: url else url
                        retriever.setDataSource(localPath)
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                        retriever.getScaledFrameAtTime(
                            0,
                            MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            320,
                            320,
                        )
                    } else {
                        retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    }
                } catch (_: Exception) {
                    null
                } finally {
                    retriever.release()
                }
            }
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
            item.category == MediaCategory.Videos && videoFrame != null -> {
                Image(
                    bitmap = videoFrame.asImageBitmap(),
                    contentDescription = item.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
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
