package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.SortField
import com.alyssis.meshfiles.ui.CategoryUiState
import com.alyssis.meshfiles.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun CategoryScreen(
    state: CategoryUiState,
    rootLabels: Map<String, String>,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveMediaUrl: (FileItem) -> String,
    onClose: () -> Unit,
    onSearchInCategory: () -> Unit,
    onToggleGrid: () -> Unit,
    onSetSort: (SortField, Boolean) -> Unit,
    onOpenItem: (FileItem, List<FileItem>) -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDeleteSelected: () -> Unit,
    onDeleteSelectedPermanently: () -> Unit = {},
    onGoToPath: (FileItem) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onInfoItem: (FileItem) -> Unit,
    onLoadMore: () -> Unit = {},
) {
    BackHandler {
        if (state.isSelecting) onClearSelection() else onClose()
    }
    var sortMenuOpen by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmPermanentDelete by remember { mutableStateOf(false) }
    val selectedItems = remember(state.selectedKeys, state.items) {
        state.items.filter { it.key in state.selectedKeys }
    }
    val singleSelected = selectedItems.singleOrNull()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val internalLabel = stringResource(R.string.mf_internal_storage)
    val categoryTitle = stringResource(
        when (state.category) {
            com.alyssis.meshfiles.data.contracts.HomeCategory.IMAGES -> R.string.mf_images
            com.alyssis.meshfiles.data.contracts.HomeCategory.VIDEOS -> R.string.mf_videos
            com.alyssis.meshfiles.data.contracts.HomeCategory.AUDIO -> R.string.mf_audio
            com.alyssis.meshfiles.data.contracts.HomeCategory.APKS -> R.string.mf_apks
        },
    )

    // Scroll back to the top whenever the user changes ordering for this category.
    LaunchedEffect(state.category, state.sortField, state.sortAscending) {
        listState.scrollToItem(0)
        gridState.scrollToItem(0)
    }

    LaunchedEffect(listState, state.items.size, state.hasMore, state.gridView) {
        if (!state.gridView && state.hasMore) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last -> if (last >= state.items.size - 16) onLoadMore() }
        }
    }
    LaunchedEffect(gridState, state.items.size, state.hasMore, state.gridView) {
        if (state.gridView && state.hasMore) {
            snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }
                .collect { last -> if (last >= state.items.size - 24) onLoadMore() }
        }
    }

    Scaffold(
        topBar = {
            if (state.isSelecting) {
                SelectionTopAppBar(
                    selectedItems = selectedItems,
                    selectedCount = state.selectedKeys.size,
                    onClearSelection = onClearSelection,
                    onSelectAll = onSelectAll,
                    selectAllTestTag = "category_select_all",
                    onDelete = { confirmDelete = true },
                    menuItems = { dismiss ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_delete_permanently), color = MaterialTheme.colorScheme.error) },
                            onClick = { dismiss(); confirmPermanentDelete = true },
                        )
                        if (singleSelected != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_go_to_path)) },
                                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                onClick = { dismiss(); onGoToPath(singleSelected) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_open_share)) },
                                onClick = { dismiss(); onShareItem(singleSelected) },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_info)) },
                                onClick = { dismiss(); onInfoItem(singleSelected) },
                            )
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onClose) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back))
                        }
                    },
                    title = {
                        Column {
                            Text(categoryTitle, fontWeight = FontWeight.Bold)
                            if (!state.isLoading) {
                                val countLabel = if (state.totalCount > state.items.size) {
                                    stringResource(R.string.mf_count_of_total, state.items.size, state.totalCount)
                                } else {
                                    "${state.items.size} ${stringResource(if (state.items.size == 1) R.string.mf_item_singular else R.string.mf_item_plural)}"
                                }
                                Text(
                                    countLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onSearchInCategory) {
                            Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.mf_search_category, categoryTitle))
                        }
                        Box {
                            IconButton(onClick = { sortMenuOpen = true }) {
                                Icon(Icons.AutoMirrored.Rounded.Sort, contentDescription = stringResource(R.string.mf_sort))
                            }
                            DropdownMenu(expanded = sortMenuOpen, onDismissRequest = { sortMenuOpen = false }) {
                                listOf(
                                    Triple(stringResource(R.string.mf_sort_newest), SortField.MODIFIED, false),
                                    Triple(stringResource(R.string.mf_sort_oldest), SortField.MODIFIED, true),
                                    Triple(stringResource(R.string.mf_sort_largest), SortField.SIZE, false),
                                    Triple(stringResource(R.string.mf_sort_smallest), SortField.SIZE, true),
                                    Triple(stringResource(R.string.mf_sort_name_az), SortField.NAME, true),
                                ).forEach { (label, field, asc) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = { sortMenuOpen = false; onSetSort(field, asc) },
                                    )
                                }
                            }
                        }
                        IconButton(onClick = onToggleGrid) {
                            Icon(
                                if (state.gridView) Icons.AutoMirrored.Rounded.ViewList else Icons.Rounded.GridView,
                                contentDescription = stringResource(if (state.gridView) R.string.mf_list_view else R.string.mf_grid_view),
                            )
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when {
                state.isLoading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                state.items.isEmpty() -> Column(
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        state.error ?: stringResource(R.string.mf_no_category_found, categoryTitle.lowercase()),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.gridView -> Box(modifier = Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(108.dp),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.items, key = { it.key }) { item ->
                        val selected = item.key in state.selectedKeys
                        val url = when (item.category) {
                            MediaCategory.Images -> resolveThumbnailUrl(item)
                            MediaCategory.Videos, MediaCategory.Audio, MediaCategory.Apks -> resolveMediaUrl(item)
                            else -> ""
                        }
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = { if (state.isSelecting) onToggleSelect(item) else onOpenItem(item, state.items) },
                                    onLongClick = { onToggleSelect(item) },
                                ),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                FileThumbnail(item = item, url = url, headers = emptyMap(), modifier = Modifier.fillMaxSize())
                                if (selected) {
                                    Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = stringResource(R.string.mf_selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(30.dp),
                                    )
                                }
                            }
                        }
                    }
                    if (state.isLoadingMore) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
                VerticalFastScrollbar(gridState = gridState, modifier = Modifier.align(Alignment.CenterEnd))
                }
                else -> Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp), modifier = Modifier.fillMaxSize()) {
                    items(state.items, key = { it.key }) { item ->
                        val selected = item.key in state.selectedKeys
                        val url = when (item.category) {
                            MediaCategory.Images -> resolveThumbnailUrl(item)
                            MediaCategory.Videos, MediaCategory.Audio, MediaCategory.Apks -> resolveMediaUrl(item)
                            else -> ""
                        }
                        Surface(
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                            else MaterialTheme.colorScheme.surface,
                            modifier = Modifier
                                .fillMaxWidth()
                                .combinedClickable(
                                    onClick = { if (state.isSelecting) onToggleSelect(item) else onOpenItem(item, state.items) },
                                    onLongClick = { onToggleSelect(item) },
                                ),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                    if (selected) {
                                        Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                                    } else {
                                        FileThumbnail(item = item, url = url, headers = emptyMap(), modifier = Modifier.fillMaxSize())
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val meta = if (state.sortField == SortField.MODIFIED) {
                                        "${FormatUtils.formatBytes(item.sizeBytes)} · ${FormatUtils.formatDateOrTime(item.modifiedEpochMs)}"
                                    } else {
                                        "${FormatUtils.formatBytes(item.sizeBytes)} · ${FormatUtils.formatDisplayPath(item.path.substringBeforeLast('/', ""), rootLabels, internalLabel)}"
                                    }
                                    Text(
                                        meta,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                    if (state.isLoadingMore) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                            }
                        }
                    }
                }
                VerticalFastScrollbar(listState = listState, modifier = Modifier.align(Alignment.CenterEnd))
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmDeleteDialog(
            count = state.selectedKeys.size,
            canTrash = true,
            onDismiss = { confirmDelete = false },
            onConfirm = {
                confirmDelete = false
                onDeleteSelected()
            },
            onDeletePermanently = {
                confirmDelete = false
                onDeleteSelectedPermanently()
            },
        )
    }

    if (confirmPermanentDelete) {
        ConfirmDeleteDialog(
            count = state.selectedKeys.size,
            canTrash = false,
            onDismiss = { confirmPermanentDelete = false },
            onConfirm = {
                confirmPermanentDelete = false
                onDeleteSelectedPermanently()
            },
        )
    }
}
