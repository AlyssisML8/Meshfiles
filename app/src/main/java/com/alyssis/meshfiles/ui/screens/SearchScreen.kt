package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HighlightRange
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.contracts.SearchSort
import com.alyssis.meshfiles.ui.SearchUiState
import com.alyssis.meshfiles.ui.theme.StatusCached
import com.alyssis.meshfiles.ui.theme.StatusPinned
import com.alyssis.meshfiles.ui.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class SearchPickerAction { COPY, MOVE }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    state: SearchUiState,
    slotStates: Map<String, CacheTier>,
    rootLabels: Map<String, String> = emptyMap(),
    rootPaths: Map<String, String> = emptyMap(),
    nodeById: (String) -> MeshNode?,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectMode: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onSelectEntryFilter: (SearchEntryFilter) -> Unit,
    onSelectModifiedFilter: (SearchModifiedFilter, Long?) -> Unit,
    onExtensionFilterChange: (String) -> Unit,
    onSelectMaxDepth: (Int?) -> Unit,
    onSelectSort: (SearchSort) -> Unit = {},
    onResetFilters: () -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onToggleSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onSaveSelected: () -> Unit,
    onSendSelected: () -> Unit = {},
    onPreloadSelected: (Boolean) -> Unit,
    onCopySelected: (String) -> Unit,
    onMoveSelected: (String) -> Unit,
    onDeleteSelected: () -> Unit,
    onDeleteSelectedPermanently: () -> Unit = {},
    onCompressSelected: (String) -> Unit,
    onRenameItem: (FileItem, String) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onListFoldersForPicker: suspend (MeshNode, String) -> Result<List<FileItem>>,
    onCreateFolderForPicker: (MeshNode, String, String, (Result<FileItem>) -> Unit) -> Unit,
    onShowMessage: (String) -> Unit,
    onGoToPath: (FileItem) -> Unit,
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
    var sortSheetOpen by remember { mutableStateOf(false) }
    var pendingDateFilter by remember { mutableStateOf<SearchModifiedFilter?>(null) }
    var pickerMode by remember { mutableStateOf<SearchPickerAction?>(null) }
    var confirmDeleteOpen by remember { mutableStateOf(false) }
    var confirmPermanentDeleteOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    var compressDialogOpen by remember { mutableStateOf(false) }
    val searchModes = remember { listOf(SearchMode.REGEX, SearchMode.LITERAL, SearchMode.FUZZY) }

    val context = LocalContext.current
    val internalLabel = stringResource(R.string.mf_internal_storage)
    val thisDeviceLabel = stringResource(R.string.mf_this_device)
    val selectedItems = remember(state.selectedKeys, state.result.hits) {
        state.result.hits.map { it.item }.filter { it.key in state.selectedKeys }
    }

    Scaffold(
        topBar = {
            if (state.isSelecting) {
                val hasRemote = selectedItems.any { !it.isLocal }
                val singleSelected = selectedItems.singleOrNull()
                val singleNode = selectedItems.map { it.nodeId }.distinct().singleOrNull()?.let(nodeById)
                SelectionTopAppBar(
                    selectedItems = selectedItems,
                    selectedCount = state.selectedKeys.size,
                    onClearSelection = onClearSelection,
                    onSelectAll = onToggleSelectAll,
                    selectAllTestTag = "search_select_all",
                    onDelete = { confirmDeleteOpen = true },
                    menuItems = { dismiss ->
                        if (hasRemote) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_save_downloads)) }, onClick = { dismiss(); onSaveSelected() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_preload_temp)) }, onClick = { dismiss(); onPreloadSelected(false) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_pin_offline)) }, onClick = { dismiss(); onPreloadSelected(true) })
                        }
                        DropdownMenuItem(
                            text = { Text("Send to device…") },
                            onClick = {
                                dismiss()
                                if (singleNode != null) onSendSelected()
                                else onShowMessage("Select items from a single device to send")
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_copy_to)) },
                            onClick = {
                                dismiss()
                                if (singleNode != null) pickerMode = SearchPickerAction.COPY
                                else onShowMessage(context.getString(R.string.mf_single_device_copy))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_move_to)) },
                            onClick = {
                                dismiss()
                                if (singleNode != null) pickerMode = SearchPickerAction.MOVE
                                else onShowMessage(context.getString(R.string.mf_single_device_move))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_compress_zip)) },
                            onClick = {
                                dismiss()
                                if (singleNode != null) compressDialogOpen = true
                                else onShowMessage(context.getString(R.string.mf_single_device_compress))
                            },
                        )
                        if (selectedItems.any { it.isLocal && it.path.contains('/') && !it.path.startsWith("root/") && it.path != "root" }) {
                            DropdownMenuItem(
                                text = { Text("Delete permanently", color = MaterialTheme.colorScheme.error) },
                                onClick = { dismiss(); confirmPermanentDeleteOpen = true },
                            )
                        }
                        if (singleSelected != null && singleSelected.isLocal) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_rename)) }, onClick = { dismiss(); renameTarget = singleSelected })
                        }
                        if (singleSelected != null) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_go_to_path)) },
                                leadingIcon = { Icon(Icons.Rounded.FolderOpen, contentDescription = null) },
                                onClick = { dismiss(); onGoToPath(singleSelected) },
                            )
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_open_share)) }, onClick = { dismiss(); onShareItem(singleSelected) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.mf_info)) }, onClick = { dismiss(); infoTarget = singleSelected })
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onClose, modifier = Modifier.testTag("search_back_button")) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_close_search))
                        }
                    },
                    title = {
                        val hintTarget = state.locationLabel.substringAfterLast(" / ").ifBlank {
                            stringResource(R.string.mf_files_word)
                        }
                        TextField(
                            value = state.query,
                            onValueChange = onQueryChange,
                            placeholder = { Text(stringResource(R.string.mf_search_in_hint, hintTarget), maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.mf_clear_search))
                            }
                        }
                        IconButton(
                            onClick = { sortSheetOpen = true },
                            modifier = Modifier.testTag("search_sort_button"),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Sort,
                                contentDescription = stringResource(R.string.mf_sort_by),
                                tint = if (state.sort != SearchSort.RELEVANCE) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.locationLabel.isNotBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 2.dp)
                        .clickable { filtersSheetOpen = true },
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            Icons.Rounded.Folder,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.mf_searching_in, state.locationLabel),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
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
                                    text = stringResource(
                                        when (mode) {
                                            SearchMode.FUZZY -> R.string.mf_mode_fuzzy
                                            SearchMode.REGEX -> R.string.mf_mode_regex
                                            SearchMode.LITERAL -> R.string.mf_mode_literal
                                        },
                                    ),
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
                val resultWord = stringResource(
                    if (state.result.totalMatches == 1) R.string.mf_result_singular else R.string.mf_result_plural,
                )
                StatusPill(
                    label = stringResource(
                        R.string.mf_results_meta,
                        "${state.result.totalMatches} $resultWord",
                        state.result.durationMs,
                    ),
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val filterLabel = if (state.activeFilterCount > 0) {
                    stringResource(R.string.mf_filters_count, state.activeFilterCount)
                } else {
                    stringResource(R.string.mf_filters)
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

            // Single list state + post-result scroll reset so Compose's item-key
            // anchoring never jumps back down when reordering matching search hits.
            val resultsListState = rememberLazyListState()
            var pendingScrollTop by remember { mutableStateOf(false) }
            var lastSeenHits by remember { mutableStateOf(state.result.hits) }
            LaunchedEffect(
                state.query,
                state.mode,
                state.caseSensitive,
                state.scope,
                state.entryFilter,
                state.modifiedFilter,
                state.modifiedDateEpochMs,
                state.extensionFilter,
                state.sort,
            ) {
                pendingScrollTop = true
                resultsListState.scrollToItem(0)
            }
            LaunchedEffect(state.result.hits, state.result.isSearching) {
                if (pendingScrollTop && !state.result.isSearching && state.result.hits !== lastSeenHits) {
                    lastSeenHits = state.result.hits
                    pendingScrollTop = false
                    withFrameNanos { }
                    resultsListState.scrollToItem(0)
                } else if (!state.result.isSearching) {
                    lastSeenHits = state.result.hits
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = resultsListState,
                modifier = Modifier.fillMaxSize(),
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
                                        contentDescription = stringResource(R.string.mf_selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(26.dp),
                                    )
                                } else if (item.isDirectory) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(26.dp),
                                    )
                                } else {
                                    FileTypeBadge(item = item, compact = true, modifier = Modifier.size(36.dp))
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
                                val metaSuffix = when {
                                    state.sort == SearchSort.SIZE_DESC || state.sort == SearchSort.SIZE_ASC ->
                                        " · ${FormatUtils.formatBytes(item.sizeBytes)}"
                                    state.sort == SearchSort.MODIFIED_DESC || state.sort == SearchSort.MODIFIED_ASC ||
                                        state.modifiedFilter != SearchModifiedFilter.ANY ->
                                        " · ${FormatUtils.formatDateOrTime(item.modifiedEpochMs)}"
                                    else -> ""
                                }
                                Text(
                                    text = "${if (item.isLocal) thisDeviceLabel else item.nodeAlias} · ${FormatUtils.formatDisplayPath(item.path, rootLabels, internalLabel)}$metaSuffix",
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
                                        contentDescription = stringResource(R.string.mf_pinned),
                                        tint = StatusPinned,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    CacheTier.TEMP_CACHED -> Icon(
                                        Icons.Rounded.CloudDone,
                                        contentDescription = stringResource(R.string.mf_cached),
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
            VerticalFastScrollbar(
                listState = resultsListState,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
            }
        }
    }

    if (sortSheetOpen) {
        val sortOptions = listOf(
            "Relevance" to SearchSort.RELEVANCE,
            stringResource(R.string.mf_sort_newest) to SearchSort.MODIFIED_DESC,
            stringResource(R.string.mf_sort_oldest) to SearchSort.MODIFIED_ASC,
            stringResource(R.string.mf_sort_largest) to SearchSort.SIZE_DESC,
            stringResource(R.string.mf_sort_smallest) to SearchSort.SIZE_ASC,
            stringResource(R.string.mf_sort_name_az) to SearchSort.NAME_ASC,
            stringResource(R.string.mf_sort_name_za) to SearchSort.NAME_DESC,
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
                sortOptions.forEach { (label, option) ->
                    val active = state.sort == option
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectSort(option)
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
                        stringResource(R.string.mf_filters),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(
                        onClick = onResetFilters,
                        enabled = state.activeFilterCount > 0,
                        modifier = Modifier.testTag("search_reset_filters"),
                    ) {
                        Text(stringResource(R.string.mf_reset_filters))
                    }
                }

                FilterSection(title = stringResource(R.string.mf_scope)) {
                    val scopes = SearchScope.entries
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        scopes.forEachIndexed { idx, scope ->
                            SegmentedButton(
                                selected = state.scope == scope,
                                onClick = { onSelectScope(scope) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = scopes.size),
                                icon = {},
                                label = {
                                    Text(
                                        stringResource(
                                            when (scope) {
                                                SearchScope.ALL -> R.string.mf_scope_all
                                                SearchScope.DEVICE -> R.string.mf_scope_device
                                                SearchScope.FOLDER -> R.string.mf_scope_folder
                                            },
                                        ),
                                        maxLines = 1,
                                    )
                                },
                                modifier = Modifier.testTag("search_scope_${scope.name.lowercase()}"),
                            )
                        }
                    }
                }

                FilterSection(title = stringResource(R.string.mf_type)) {
                    val kindItems = listOf(
                        SearchEntryFilter.ALL to stringResource(R.string.mf_all),
                        SearchEntryFilter.FOLDERS to stringResource(R.string.mf_folders),
                        SearchEntryFilter.FILES to stringResource(R.string.mf_files_pill),
                    )
                    val isFolderOnly = state.entryFilter == SearchEntryFilter.FOLDERS
                    val selectedKindIdx = when (state.entryFilter) {
                        SearchEntryFilter.ALL -> 0
                        SearchEntryFilter.FOLDERS -> 1
                        else -> 2
                    }
                    SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                        kindItems.forEachIndexed { idx, (targetFilter, label) ->
                            SegmentedButton(
                                selected = selectedKindIdx == idx,
                                onClick = { onSelectEntryFilter(targetFilter) },
                                shape = SegmentedButtonDefaults.itemShape(index = idx, count = kindItems.size),
                                icon = {},
                                label = { Text(label, maxLines = 1) },
                                modifier = Modifier.testTag("search_entry_${targetFilter.name.lowercase()}"),
                            )
                        }
                    }

                    if (!isFolderOnly) {
                        val anyCatLabel = stringResource(R.string.mf_any_file_category)
                        val categories = listOf(
                            SearchEntryFilter.FILES to anyCatLabel,
                            SearchEntryFilter.IMAGES to stringResource(R.string.mf_images),
                            SearchEntryFilter.VIDEOS to stringResource(R.string.mf_videos),
                            SearchEntryFilter.AUDIO to stringResource(R.string.mf_audio),
                            SearchEntryFilter.DOCS to stringResource(R.string.mf_docs),
                            SearchEntryFilter.CODE to stringResource(R.string.mf_code),
                            SearchEntryFilter.ARCHIVES to stringResource(R.string.mf_archives),
                            SearchEntryFilter.APKS to stringResource(R.string.mf_apks),
                        )
                        val activeCatLabel = categories.firstOrNull { it.first == state.entryFilter }?.second
                            ?: anyCatLabel
                        var catMenuOpen by remember { mutableStateOf(false) }
                        FilterDropdownField(
                            label = stringResource(R.string.mf_category),
                            valueText = activeCatLabel,
                            expanded = catMenuOpen,
                            onExpandedChange = { catMenuOpen = it },
                            testTag = "search_category_dropdown",
                        ) {
                            categories.forEach { (filter, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        catMenuOpen = false
                                        onSelectEntryFilter(
                                            if (filter == SearchEntryFilter.FILES && state.entryFilter == SearchEntryFilter.ALL) SearchEntryFilter.ALL else filter,
                                        )
                                    },
                                )
                            }
                        }

                        var extMenuOpen by remember { mutableStateOf(false) }
                        val quickExtensions = remember(state.entryFilter) {
                            when (state.entryFilter) {
                                SearchEntryFilter.IMAGES -> listOf("jpg", "png", "webp", "heic", "svg")
                                SearchEntryFilter.VIDEOS -> listOf("mp4", "mkv", "mov", "webm")
                                SearchEntryFilter.AUDIO -> listOf("mp3", "flac", "m4a", "ogg", "opus", "wav")
                                SearchEntryFilter.DOCS -> listOf("pdf", "md", "txt", "docx", "xlsx", "csv")
                                SearchEntryFilter.CODE -> listOf("rs", "kt", "py", "ts", "js", "json", "yaml", "sh")
                                SearchEntryFilter.ARCHIVES -> listOf("zip", "7z", "tar", "gz", "rar")
                                SearchEntryFilter.APKS -> listOf("apk", "xapk", "aab")
                                else -> listOf("mp3", "mp4", "jpg", "png", "pdf", "md", "rs", "kt", "py", "json", "zip", "apk")
                            }
                        }
                        Box(modifier = Modifier.fillMaxWidth()) {
                            OutlinedTextField(
                                value = state.extensionFilter,
                                onValueChange = onExtensionFilterChange,
                                label = { Text(stringResource(R.string.mf_filetype_ext)) },
                                placeholder = { Text("mp3, pdf, rs...") },
                                prefix = { Text(".") },
                                singleLine = true,
                                trailingIcon = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (state.extensionFilter.isNotEmpty()) {
                                            IconButton(onClick = { onExtensionFilterChange("") }) {
                                                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.mf_clear_ext))
                                            }
                                        }
                                        IconButton(onClick = { extMenuOpen = true }) {
                                            Icon(Icons.Rounded.ArrowDropDown, contentDescription = stringResource(R.string.mf_pick_ext))
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth().testTag("search_extension_input"),
                            )
                            DropdownMenu(expanded = extMenuOpen, onDismissRequest = { extMenuOpen = false }) {
                                quickExtensions.forEach { ext ->
                                    DropdownMenuItem(
                                        text = { Text(".$ext") },
                                        onClick = {
                                            extMenuOpen = false
                                            onExtensionFilterChange(ext)
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                FilterSection(title = stringResource(R.string.mf_depth)) {
                    var depthMenuOpen by remember { mutableStateOf(false) }
                    val depthOptions = listOf(
                        null to stringResource(R.string.mf_depth_any),
                        0 to stringResource(R.string.mf_depth_direct),
                        1 to stringResource(R.string.mf_depth_one),
                        2 to stringResource(R.string.mf_depth_many, 2),
                        3 to stringResource(R.string.mf_depth_many, 3),
                        5 to stringResource(R.string.mf_depth_many, 5),
                    )
                    val currentDepthLabel = depthOptions.firstOrNull { it.first == state.maxDepth }?.second
                        ?: stringResource(R.string.mf_depth_many, state.maxDepth ?: 0)
                    FilterDropdownField(
                        label = stringResource(R.string.mf_tree_depth),
                        valueText = currentDepthLabel,
                        expanded = depthMenuOpen,
                        onExpandedChange = { depthMenuOpen = it },
                        testTag = "search_depth_dropdown",
                    ) {
                        depthOptions.forEach { (depthVal, label) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                onClick = {
                                    depthMenuOpen = false
                                    onSelectMaxDepth(depthVal)
                                },
                            )
                        }
                    }
                }

                FilterSection(title = stringResource(R.string.mf_modified_date)) {
                    var modMenuOpen by remember { mutableStateOf(false) }
                    val modLabelOf: @Composable (SearchModifiedFilter) -> String = { f ->
                        stringResource(
                            when (f) {
                                SearchModifiedFilter.ANY -> R.string.mf_mod_any
                                SearchModifiedFilter.LAST_24_HOURS -> R.string.mf_mod_24h
                                SearchModifiedFilter.LAST_7_DAYS -> R.string.mf_mod_7d
                                SearchModifiedFilter.LAST_30_DAYS -> R.string.mf_mod_30d
                                SearchModifiedFilter.BEFORE_DATE -> R.string.mf_mod_before
                                SearchModifiedFilter.AFTER_DATE -> R.string.mf_mod_after
                            },
                        )
                    }
                    val currentModLabel = if (
                        (state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE ||
                            state.modifiedFilter == SearchModifiedFilter.AFTER_DATE) &&
                        state.modifiedDateEpochMs != null
                    ) {
                        val fmtDate = formatPickerUtcDate(state.modifiedDateEpochMs)
                        stringResource(
                            if (state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE) R.string.mf_before_date_fmt
                            else R.string.mf_after_date_fmt,
                            fmtDate,
                        )
                    } else {
                        modLabelOf(state.modifiedFilter)
                    }
                    FilterDropdownField(
                        label = stringResource(R.string.mf_time_range),
                        valueText = currentModLabel,
                        expanded = modMenuOpen,
                        onExpandedChange = { modMenuOpen = it },
                        testTag = "search_modified_dropdown",
                    ) {
                        SearchModifiedFilter.entries.forEach { modFilter ->
                            val isDateChoice = modFilter == SearchModifiedFilter.BEFORE_DATE ||
                                modFilter == SearchModifiedFilter.AFTER_DATE
                            DropdownMenuItem(
                                text = { Text(modLabelOf(modFilter)) },
                                leadingIcon = if (isDateChoice) {
                                    { Icon(Icons.Rounded.CalendarMonth, contentDescription = null) }
                                } else null,
                                onClick = {
                                    modMenuOpen = false
                                    if (isDateChoice) pendingDateFilter = modFilter else onSelectModifiedFilter(modFilter, null)
                                },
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
                    Text(stringResource(R.string.mf_apply))
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDateFilter = null }) {
                    Text(stringResource(R.string.mf_cancel))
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
                title = stringResource(if (mode == SearchPickerAction.MOVE) R.string.mf_move_to_title else R.string.mf_copy_to_title),
                confirmText = stringResource(if (mode == SearchPickerAction.MOVE) R.string.mf_move_here else R.string.mf_copy_here),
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
        val canTrash = selectedItems.all {
            it.isLocal && it.path.contains('/') && it.path != "root" && !it.path.startsWith("root/")
        }
        ConfirmDeleteDialog(
            count = selectedItems.size,
            canTrash = canTrash,
            onDismiss = { confirmDeleteOpen = false },
            onConfirm = {
                confirmDeleteOpen = false
                onDeleteSelected()
            },
            onDeletePermanently = {
                confirmDeleteOpen = false
                onDeleteSelectedPermanently()
            },
        )
    }

    if (confirmPermanentDeleteOpen && selectedItems.isNotEmpty()) {
        ConfirmDeleteDialog(
            count = selectedItems.size,
            canTrash = false,
            onDismiss = { confirmPermanentDeleteOpen = false },
            onConfirm = {
                confirmPermanentDeleteOpen = false
                onDeleteSelectedPermanently()
            },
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
                onRenameItem(target, it)
                renameTarget = null
            },
        )
    }

    if (compressDialogOpen) {
        val defaultZip = selectedItems.singleOrNull()?.name?.substringBeforeLast('.')
            ?.ifBlank { "archive" } ?: "archive"
        TextInputDialog(
            title = stringResource(R.string.mf_compress_title),
            initial = "$defaultZip.zip",
            label = stringResource(R.string.mf_archive_name),
            confirmText = stringResource(R.string.mf_compress),
            onDismiss = { compressDialogOpen = false },
            onConfirm = {
                onCompressSelected(it)
                compressDialogOpen = false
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

@Composable
private fun FilterDropdownField(
    label: String,
    valueText: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    testTag: String,
    menuContent: @Composable () -> Unit,
) {
    Box(modifier = Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable { onExpandedChange(true) }
                .testTag(testTag),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(valueText, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                }
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            menuContent()
        }
    }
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
