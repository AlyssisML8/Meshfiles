package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.contracts.CacheTier
import com.example.data.contracts.FileItem
import com.example.data.contracts.HighlightRange
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.data.contracts.SearchEntryFilter
import com.example.data.contracts.SearchMode
import com.example.data.contracts.SearchModifiedFilter
import com.example.data.contracts.SearchScope
import com.example.ui.SearchUiState
import com.example.ui.theme.StatusCached
import com.example.ui.theme.StatusPinned
import com.example.ui.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class SearchPickerAction { COPY, MOVE }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    state: SearchUiState,
    slotStates: Map<String, CacheTier>,
    nodeById: (String) -> MeshNode?,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectMode: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onSelectEntryFilter: (SearchEntryFilter) -> Unit,
    onSelectModifiedFilter: (SearchModifiedFilter, Long?) -> Unit,
    onResetFilters: () -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onToggleSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onSaveSelected: () -> Unit,
    onPreloadSelected: (Boolean) -> Unit,
    onCopySelected: (String) -> Unit,
    onMoveSelected: (String) -> Unit,
    onDeleteSelected: () -> Unit,
    onRenameItem: (FileItem, String) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onListFoldersForPicker: suspend (MeshNode, String) -> Result<List<FileItem>>,
    onCreateFolderForPicker: (MeshNode, String, String, (Result<FileItem>) -> Unit) -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenResult: (FileItem, List<FileItem>) -> Unit,
) {
    BackHandler {
        if (state.isSelecting) onClearSelection() else onClose()
    }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    var filtersSheetOpen by remember { mutableStateOf(false) }
    var pendingDateFilter by remember { mutableStateOf<SearchModifiedFilter?>(null) }
    var pickerMode by remember { mutableStateOf<SearchPickerAction?>(null) }
    var confirmDeleteOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    val searchModes = remember { listOf(SearchMode.REGEX, SearchMode.LITERAL, SearchMode.FUZZY) }

    val selectedItems = remember(state.selectedKeys, state.result.hits) {
        state.result.hits.map { it.item }.filter { it.key in state.selectedKeys }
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
                            onClick = onToggleSelectAll,
                            modifier = Modifier.testTag("search_select_all"),
                        ) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = "Select all")
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onClose, modifier = Modifier.testTag("search_back_button")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Close search")
                        }
                    },
                    title = {
                        TextField(
                            value = state.query,
                            onValueChange = onQueryChange,
                            placeholder = { Text("Search files across mesh…") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(focusRequester)
                                .testTag("search_query_input"),
                        )
                    },
                    actions = {
                        if (state.query.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) {
                                Icon(Icons.Rounded.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (state.isSelecting) {
                val hasRemote = selectedItems.any { !it.isLocal }
                val singleSelected = selectedItems.singleOrNull()
                val singleNode = selectedItems.map { it.nodeId }.distinct().singleOrNull()?.let(nodeById)
                SelectionBottomActionBar(
                    isLocal = !hasRemote,
                    singleSelected = singleSelected,
                    showRename = singleSelected != null && singleSelected.isLocal,
                    showInfo = singleSelected != null,
                    onSave = onSaveSelected,
                    onPreload = { onPreloadSelected(false) },
                    onPin = { onPreloadSelected(true) },
                    onCopy = {
                        if (singleNode != null) pickerMode = SearchPickerAction.COPY
                        else onShowMessage("Select items from a single device to copy")
                    },
                    onMove = {
                        if (singleNode != null) pickerMode = SearchPickerAction.MOVE
                        else onShowMessage("Select items from a single device to move")
                    },
                    onRename = { renameTarget = it },
                    onShare = onShareItem,
                    onInfo = { infoTarget = it },
                    onDelete = { confirmDeleteOpen = true },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Fixed header: SegmentedButton (Regex | Exact | Fuzzy) + compact Aa toggle
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.weight(1f)) {
                    searchModes.forEachIndexed { index, mode ->
                        SegmentedButton(
                            selected = state.mode == mode,
                            onClick = { onSelectMode(mode) },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = searchModes.size),
                            icon = {},
                            label = {
                                Text(
                                    text = mode.label,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            },
                            modifier = Modifier.testTag("search_mode_${mode.name.lowercase()}"),
                        )
                    }
                }
                FilterChip(
                    selected = state.caseSensitive,
                    onClick = onToggleCase,
                    label = { Text("Aa", fontWeight = FontWeight.Bold) },
                    modifier = Modifier.testTag("search_case_toggle"),
                )
            }

            // Results pill + Filters button with active count badge
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = "${FormatUtils.plural(state.result.totalMatches, "result")} · ${state.result.durationMs} ms",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val filterLabel = if (state.activeFilterCount > 0) {
                    "Filters (${state.activeFilterCount})"
                } else {
                    "Filters"
                }
                if (state.activeFilterCount > 0) {
                    FilledTonalButton(
                        onClick = { filtersSheetOpen = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("search_filters_button"),
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(filterLabel, maxLines = 1)
                    }
                } else {
                    OutlinedButton(
                        onClick = { filtersSheetOpen = true },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("search_filters_button"),
                    ) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(filterLabel, maxLines = 1)
                    }
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))

            // Inline structured regex error (never crashes)
            if (state.result.error != null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(
                            state.result.error,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }

            val allItems = remember(state.result.hits) { state.result.hits.map { it.item } }

            // Fresh state per query/filter set: typing or changing a filter
            // restarts the results at the top.
            val resultsListState = remember(
                state.query,
                state.mode,
                state.caseSensitive,
                state.scope,
                state.entryFilter,
                state.modifiedFilter,
                state.modifiedDateEpochMs,
            ) { LazyListState() }

            LazyColumn(
                state = resultsListState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(state.result.hits, key = { it.item.key }) { hit ->
                    val item = hit.item
                    val selected = item.key in state.selectedKeys
                    val tier = if (item.isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                    val rowBg = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    Surface(
                        color = rowBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (state.isSelecting) onToggleSelect(item)
                                    else onOpenResult(item, allItems)
                                },
                                onLongClick = { onToggleSelect(item) },
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier.size(36.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.CheckCircle,
                                        contentDescription = "Selected",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(26.dp),
                                    )
                                } else {
                                    Icon(
                                        imageVector = categoryIcon(item),
                                        contentDescription = null,
                                        tint = if (item.isDirectory) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(26.dp),
                                    )
                                    if (item.category == MediaCategory.Videos && !item.isDirectory) {
                                        VideoPlayBadge()
                                    }
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                val (stem, extension) = splitStemAndExtension(item.name)
                                val stemEnd = stem.length
                                val stemSpans = hit.spans.mapNotNull { range ->
                                    val s = range.start.coerceIn(0, stemEnd)
                                    val e = range.end.coerceIn(s, stemEnd)
                                    if (e > s) HighlightRange(s, e) else null
                                }
                                val extensionSpans = if (extension.isEmpty()) {
                                    emptyList()
                                } else {
                                    hit.spans.mapNotNull { range ->
                                        val s = (maxOf(range.start, stemEnd) - stemEnd)
                                            .coerceIn(0, extension.length)
                                        val e = (minOf(range.end, item.name.length) - stemEnd)
                                            .coerceIn(s, extension.length)
                                        if (e > s) HighlightRange(s, e) else null
                                    }
                                }
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    HighlightedText(
                                        text = stem,
                                        spans = stemSpans,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (extension.isNotEmpty()) {
                                        HighlightedText(text = extension, spans = extensionSpans)
                                    }
                                }
                                Text(
                                    text = "${item.nodeAlias} · ${item.path}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (!item.isLocal && !item.isDirectory) {
                                when (tier) {
                                    CacheTier.PINNED -> Icon(
                                        Icons.Rounded.PushPin,
                                        contentDescription = "Pinned",
                                        tint = StatusPinned,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    CacheTier.TEMP_CACHED -> Icon(
                                        Icons.Rounded.CloudDone,
                                        contentDescription = "Cached",
                                        tint = StatusCached,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    else -> {}
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (filtersSheetOpen) {
        ModalBottomSheet(onDismissRequest = { filtersSheetOpen = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Filters",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(
                        onClick = onResetFilters,
                        enabled = state.activeFilterCount > 0,
                        modifier = Modifier.testTag("search_reset_filters"),
                    ) {
                        Text("Reset filters")
                    }
                }

                FilterSection(title = "Scope") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SearchScope.entries.forEach { scope ->
                            FilterChip(
                                selected = state.scope == scope,
                                onClick = { onSelectScope(scope) },
                                label = { Text(scope.label) },
                                modifier = Modifier.testTag("search_scope_${scope.name.lowercase()}"),
                            )
                        }
                    }
                }

                FilterSection(title = "Entry type") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SearchEntryFilter.entries.forEach { entryFilter ->
                            FilterChip(
                                selected = state.entryFilter == entryFilter,
                                onClick = { onSelectEntryFilter(entryFilter) },
                                label = { Text(entryFilter.label) },
                                modifier = Modifier.testTag("search_entry_${entryFilter.name.lowercase()}"),
                            )
                        }
                    }
                }

                FilterSection(title = "Modified date") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        SearchModifiedFilter.entries.forEach { modFilter ->
                            val isDateChoice = modFilter == SearchModifiedFilter.BEFORE_DATE ||
                                modFilter == SearchModifiedFilter.AFTER_DATE
                            val selected = state.modifiedFilter == modFilter
                            val dateLabel = if (selected && isDateChoice && state.modifiedDateEpochMs != null) {
                                val op = if (modFilter == SearchModifiedFilter.BEFORE_DATE) "<" else ">"
                                "$op ${formatPickerUtcDate(state.modifiedDateEpochMs)}"
                            } else {
                                modFilter.label
                            }
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    if (isDateChoice) {
                                        pendingDateFilter = modFilter
                                    } else {
                                        onSelectModifiedFilter(modFilter, null)
                                    }
                                },
                                leadingIcon = if (isDateChoice) {
                                    {
                                        Icon(
                                            Icons.Rounded.CalendarMonth,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                } else null,
                                label = { Text(dateLabel) },
                                modifier = Modifier.testTag("search_modified_${modFilter.name.lowercase()}"),
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDateFilter?.let { targetFilter ->
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.modifiedDateEpochMs ?: System.currentTimeMillis(),
        )
        DatePickerDialog(
            onDismissRequest = { pendingDateFilter = null },
            confirmButton = {
                TextButton(
                    onClick = {
                        val picked = datePickerState.selectedDateMillis
                        if (picked != null) {
                            onSelectModifiedFilter(targetFilter, picked)
                        }
                        pendingDateFilter = null
                    },
                    enabled = datePickerState.selectedDateMillis != null,
                ) {
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDateFilter = null }) {
                    Text("Cancel")
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    pickerMode?.let { mode ->
        val targetNode = selectedItems.map { it.nodeId }.distinct().singleOrNull()?.let(nodeById)
        if (targetNode != null) {
            val initialFolder = selectedItems.firstOrNull()?.path?.substringBeforeLast('/', "").orEmpty()
            FolderPickerDialog(
                title = if (mode == SearchPickerAction.MOVE) "Move to..." else "Copy to...",
                confirmText = if (mode == SearchPickerAction.MOVE) "Move here" else "Copy here",
                node = targetNode,
                initialPath = initialFolder,
                onListFolders = onListFoldersForPicker,
                onCreateFolder = onCreateFolderForPicker,
                onDismiss = { pickerMode = null },
                onConfirm = { dest ->
                    pickerMode = null
                    if (mode == SearchPickerAction.MOVE) onMoveSelected(dest)
                    else onCopySelected(dest)
                },
            )
        } else {
            pickerMode = null
        }
    }

    if (confirmDeleteOpen && selectedItems.isNotEmpty()) {
        ConfirmDeleteDialog(
            count = selectedItems.size,
            onDismiss = { confirmDeleteOpen = false },
            onConfirm = {
                confirmDeleteOpen = false
                onDeleteSelected()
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
private fun FilterSection(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}

private fun formatPickerUtcDate(utcMillis: Long): String {
    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(utcMillis))
}
