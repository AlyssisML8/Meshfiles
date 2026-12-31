package com.alyssis.meshfiles.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.ManageSearch
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ViewAgenda
import androidx.compose.material.icons.rounded.ViewCompact
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.contracts.CacheTier
import com.alyssis.meshfiles.data.contracts.DateFilterDirection
import com.alyssis.meshfiles.data.contracts.DateFilterUnit
import com.alyssis.meshfiles.data.contracts.ExcludeRule
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HighlightRange
import com.alyssis.meshfiles.data.contracts.IndexProgressUi
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchHitItem
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.data.contracts.SearchSort
import com.alyssis.meshfiles.ui.SearchUiState
import com.alyssis.meshfiles.ui.theme.StatusCached
import com.alyssis.meshfiles.ui.theme.StatusPinned
import com.alyssis.meshfiles.ui.util.FormatUtils
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class SearchPickerAction { COPY, MOVE }

private sealed interface SearchListRow {
    val rowKey: String
    data class DateHeader(val label: String, override val rowKey: String) : SearchListRow
    data class HitRow(val hit: SearchHitItem) : SearchListRow {
        override val rowKey: String get() = hit.item.key
    }
}

private val PRESET_EXT_COLLECTIONS: List<Pair<String, String>> = listOf(
    "Images (jpg, png, webp…)" to "jpg, jpeg, png, webp, gif, heic, avif, dng, svg",
    "Videos (mp4, mkv, mov…)" to "mp4, mkv, webm, mov, avi, 3gp, m4v, ts",
    "Audio (mp3, flac, opus…)" to "mp3, flac, wav, ogg, opus, m4a, aac",
    "Documents (pdf, md, txt…)" to "pdf, txt, md, doc, docx, xls, xlsx, csv, ppt, pptx, epub",
    "Code & config (rs, kt, py…)" to "rs, kt, kts, java, py, js, ts, tsx, json, toml, yaml, yml, sh, html, css",
    "Archives (zip, 7z, tar…)" to "zip, tar, gz, tgz, bz2, xz, 7z, rar, zst",
    "APKs (apk, xapk, aab)" to "apk, xapk, apks, aab",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun SearchScreen(
    state: SearchUiState,
    slotStates: Map<String, CacheTier>,
    recentExtensions: List<String> = listOf("mp4", "zip", "png"),
    rootLabels: Map<String, String> = emptyMap(),
    rootPaths: Map<String, String> = emptyMap(),
    nodeById: (String) -> MeshNode?,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectMode: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onSelectEntryFilter: (SearchEntryFilter) -> Unit,
    onSelectModifiedFilter: (SearchModifiedFilter, Long?, Int?) -> Unit,
    onSetRelativeDateFilter: (DateFilterDirection, Int?, DateFilterUnit) -> Unit = { _, _, _ -> },
    onSetExtensions: (List<String>) -> Unit = {},
    onToggleNoExtension: () -> Unit = {},
    onSetExcludeRules: (List<ExcludeRule>) -> Unit = {},
    onRecordRecentExtension: (String) -> Unit = {},
    onSelectMaxDepth: (Int?) -> Unit,
    onSelectSort: (SearchSort) -> Unit = {},
    onToggleCompactFilters: () -> Unit = {},
    onResetFilters: () -> Unit,
    onNavigateIntoFolder: (FileItem) -> Unit = {},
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
    onCompressSelected: (String, String?) -> Unit,
    onRenameItem: (FileItem, String) -> Unit,
    onShareItem: (FileItem) -> Unit,
    onListFoldersForPicker: suspend (MeshNode, String) -> Result<List<FileItem>>,
    onCreateFolderForPicker: (MeshNode, String, String, (Result<FileItem>) -> Unit) -> Unit,
    onShowMessage: (String) -> Unit,
    onGoToPath: (FileItem) -> Unit,
    onOpenResult: (FileItem, List<FileItem>) -> Unit,
    indexProgress: IndexProgressUi = IndexProgressUi(),
    onReindexLocal: () -> Unit = {},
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
    var pendingDateMillis by remember { mutableStateOf<Long?>(null) }
    var showTimePicker by remember { mutableStateOf(false) }
    var pickerMode by remember { mutableStateOf<SearchPickerAction?>(null) }
    var confirmDeleteOpen by remember { mutableStateOf(false) }
    var confirmPermanentDeleteOpen by remember { mutableStateOf(false) }
    var renameTarget by remember { mutableStateOf<FileItem?>(null) }
    var infoTarget by remember { mutableStateOf<FileItem?>(null) }
    var compressDialogOpen by remember { mutableStateOf(false) }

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
                            text = { Text(stringResource(R.string.mf_send_to_device)) },
                            onClick = {
                                dismiss()
                                if (singleNode != null) onSendSelected()
                                else onShowMessage(context.getString(R.string.mf_single_device_send))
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
                                text = { Text(stringResource(R.string.mf_delete_permanently), color = MaterialTheme.colorScheme.error) },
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
                        val thisDeviceLabel = stringResource(R.string.mf_this_device)
                        val placeholderText = when (state.scope) {
                            SearchScope.ALL -> stringResource(R.string.mf_search_all_devices)
                            SearchScope.DEVICE -> stringResource(
                                R.string.mf_search_device_fmt,
                                state.scopeTargetName.ifBlank { thisDeviceLabel },
                            )
                            SearchScope.FOLDER -> {
                                val target = state.scopeTargetName.ifBlank { stringResource(R.string.mf_folder_word) }
                                stringResource(R.string.mf_search_in_hint, target)
                            }
                        }
                        TextField(
                            value = state.query,
                            onValueChange = onQueryChange,
                            placeholder = {
                                Text(
                                    placeholderText,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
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
                            onClick = { filtersSheetOpen = true },
                            modifier = Modifier.testTag("search_filters_button"),
                        ) {
                            BadgedBox(
                                badge = {
                                    if (state.activeFilterCount > 0) {
                                        Badge { Text(state.activeFilterCount.toString()) }
                                    }
                                },
                            ) {
                                Icon(
                                    Icons.Rounded.Tune,
                                    contentDescription = stringResource(R.string.mf_filters),
                                    tint = if (state.activeFilterCount > 0) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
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
            if (indexProgress.building || indexProgress.lastError != null || indexProgress.truncated) {
                IndexProgressBanner(
                    progress = indexProgress,
                    onReindex = onReindexLocal,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            if (state.hasSearchCriteria) {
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
                    val modeTag = when (state.mode) {
                        SearchMode.REGEX -> stringResource(R.string.mf_mode_regex)
                        SearchMode.LITERAL -> stringResource(R.string.mf_mode_literal)
                        SearchMode.FUZZY -> stringResource(R.string.mf_mode_fuzzy)
                    }
                    Text(
                        text = if (state.caseSensitive) "$modeTag · Aa" else modeTag,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { filtersSheetOpen = true }
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(top = 2.dp))
            }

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

            if (!state.hasSearchCriteria) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(44.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = when (state.entryFilter) {
                            SearchEntryFilter.FOLDERS -> stringResource(R.string.mf_type_to_search_folders)
                            SearchEntryFilter.FILES -> stringResource(R.string.mf_type_to_search_files)
                            else -> stringResource(R.string.mf_type_to_search_all)
                        },
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = stringResource(R.string.mf_type_to_search_tip),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    )
                }
            } else {
                val allItems = remember(state.result.hits) { state.result.hits.map { it.item } }
                val sortByDate = state.sort == SearchSort.MODIFIED_DESC || state.sort == SearchSort.MODIFIED_ASC
                val rows = remember(state.result.hits, sortByDate) {
                    if (!sortByDate) {
                        state.result.hits.map { SearchListRow.HitRow(it) }
                    } else {
                        val out = mutableListOf<SearchListRow>()
                        var prevBucket: String? = null
                        val nowMs = System.currentTimeMillis()
                        for (hit in state.result.hits) {
                            val bucket = dateSectionBucket(context, hit.item.modifiedEpochMs, nowMs)
                            if (bucket != prevBucket) {
                                out.add(SearchListRow.DateHeader(bucket, "hdr_${out.size}_$bucket"))
                                prevBucket = bucket
                            }
                            out.add(SearchListRow.HitRow(hit))
                        }
                        out
                    }
                }

                val resultsListState = rememberLazyListState()
                var pendingScrollTop by remember { mutableStateOf(false) }
                var lastSeenHits by remember { mutableStateOf(state.result.hits) }
                LaunchedEffect(
                    state.query,
                    state.mode,
                    state.caseSensitive,
                    state.scope,
                    state.searchFolderOverride,
                    state.entryFilter,
                    state.modifiedFilter,
                    state.modifiedDateEpochMs,
                    state.modifiedTimeMinutes,
                    state.dateDirection,
                    state.dateAmount,
                    state.dateUnit,
                    state.extensionFilter,
                    state.noExtension,
                    state.excludeQuery,
                    state.excludeExtensionFilter,
                    state.excludeRules,
                    state.maxDepth,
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
                        items(rows, key = { it.rowKey }) { row ->
                            when (row) {
                                is SearchListRow.DateHeader -> {
                                    Text(
                                        text = row.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
                                    )
                                }
                                is SearchListRow.HitRow -> {
                                    val hit = row.hit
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
                                                val parentDisplay = FormatUtils.formatDisplayPath(
                                                    item.path.substringBeforeLast('/', ""),
                                                    rootLabels,
                                                    internalLabel,
                                                )
                                                val deviceTag = if (item.isLocal) thisDeviceLabel else item.nodeAlias
                                                val metaSuffix = when {
                                                    state.sort == SearchSort.SIZE_DESC || state.sort == SearchSort.SIZE_ASC ->
                                                        " · ${FormatUtils.formatBytes(item.sizeBytes)}"
                                                    sortByDate || state.modifiedFilter != SearchModifiedFilter.ANY ->
                                                        " · ${FormatUtils.formatDateOrTime(item.modifiedEpochMs)}"
                                                    else -> ""
                                                }
                                                val fullPath = if (parentDisplay.isEmpty()) deviceTag else parentDisplay
                                                EndAnchoredPathText(
                                                    prefix = if (!item.isLocal && parentDisplay.isNotEmpty()) "$deviceTag · " else "",
                                                    path = fullPath,
                                                    suffix = metaSuffix,
                                                )
                                            }
                                            if (!state.isSelecting && item.isDirectory) {
                                                IconButton(
                                                    onClick = { onNavigateIntoFolder(item) },
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .testTag("search_enter_folder_${item.name}"),
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Rounded.ManageSearch,
                                                        contentDescription = stringResource(R.string.mf_search_inside_cd, item.name),
                                                        tint = MaterialTheme.colorScheme.primary,
                                                        modifier = Modifier.size(20.dp),
                                                    )
                                                }
                                            } else if (!item.isLocal && !item.isDirectory) {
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
                        }
                    }
                    VerticalFastScrollbar(
                        listState = resultsListState,
                        modifier = Modifier.align(Alignment.CenterEnd),
                    )
                }
            }
        }
    }

    if (sortSheetOpen) {
        val sortOptions = listOf(
            stringResource(R.string.mf_sort_relevance) to SearchSort.RELEVANCE,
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
        FiltersSheet(
            state = state,
            recentExtensions = recentExtensions,
            currentHits = state.result.hits,
            onModeChange = onSelectMode,
            onToggleCase = onToggleCase,
            onSelectScope = onSelectScope,
            onSelectDepth = onSelectMaxDepth,
            onSelectEntryFilter = onSelectEntryFilter,
            onSetExtensions = onSetExtensions,
            onToggleNoExtension = onToggleNoExtension,
            onSetRelativeDate = onSetRelativeDateFilter,
            onClearDate = { onSelectModifiedFilter(SearchModifiedFilter.ANY, null, null) },
            onPickExactDate = { filter ->
                pendingDateFilter = filter
                pendingDateMillis = state.modifiedDateEpochMs ?: System.currentTimeMillis()
            },
            onSetExcludeRules = onSetExcludeRules,
            onRecordRecentExtension = onRecordRecentExtension,
            onResetFilters = onResetFilters,
            onDismiss = { filtersSheetOpen = false },
        )
    }

    pendingDateFilter?.let { targetFilter ->
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = pendingDateMillis ?: System.currentTimeMillis(),
        )
        DatePickerDialog(
            onDismissRequest = { pendingDateFilter = null },
            confirmButton = {
                Row {
                    TextButton(
                        onClick = {
                            val picked = datePickerState.selectedDateMillis
                            if (picked != null) {
                                pendingDateMillis = picked
                                showTimePicker = true
                            }
                        },
                        enabled = datePickerState.selectedDateMillis != null,
                    ) {
                        Text(stringResource(R.string.mf_add_time))
                    }
                    TextButton(
                        onClick = {
                            val picked = datePickerState.selectedDateMillis
                            if (picked != null) {
                                onSelectModifiedFilter(targetFilter, picked, null)
                            }
                            pendingDateFilter = null
                        },
                        enabled = datePickerState.selectedDateMillis != null,
                    ) {
                        Text(stringResource(R.string.mf_apply))
                    }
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

    if (showTimePicker) {
        val targetFilter = pendingDateFilter ?: SearchModifiedFilter.AFTER_DATE
        val initHour = (state.modifiedTimeMinutes ?: 0) / 60
        val initMin = (state.modifiedTimeMinutes ?: 0) % 60
        val timeState = rememberTimePickerState(initialHour = initHour, initialMinute = initMin)
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            title = { Text(stringResource(R.string.mf_time_title)) },
            text = {
                Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    TimePicker(state = timeState)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) { Text(stringResource(R.string.mf_cancel)) }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val mins = timeState.hour * 60 + timeState.minute
                        onSelectModifiedFilter(targetFilter, pendingDateMillis, mins)
                        showTimePicker = false
                        pendingDateFilter = null
                    },
                ) { Text(stringResource(R.string.mf_apply)) }
            },
        )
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
        CompressZipDialog(
            defaultName = "$defaultZip.zip",
            onDismiss = { compressDialogOpen = false },
            onConfirm = { name, excludeRegex ->
                onCompressSelected(name, excludeRegex)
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
private fun SearchFiltersSheetContent(
    state: SearchUiState,
    compact: Boolean,
    onToggleCompact: () -> Unit,
    onSelectMode: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onSelectEntryFilter: (SearchEntryFilter) -> Unit,
    onSelectModifiedFilter: (SearchModifiedFilter, Long?, Int?) -> Unit,
    onSetRelativeDateFilter: (DateFilterDirection, Int?, DateFilterUnit) -> Unit,
    onPickExactDate: (SearchModifiedFilter) -> Unit,
    onExtensionFilterChange: (String) -> Unit,
    onToggleNoExtension: () -> Unit,
    onExcludeQueryChange: (String) -> Unit,
    onExcludeExtensionFilterChange: (String) -> Unit,
    onSelectMaxDepth: (Int?) -> Unit,
    onResetFilters: () -> Unit,
) {
    val gap = if (compact) 8.dp else 12.dp
    val searchModes = remember { listOf(SearchMode.REGEX, SearchMode.LITERAL, SearchMode.FUZZY) }
    var amountText by remember(state.dateAmount, state.modifiedFilter) {
        mutableStateOf(state.dateAmount?.toString().orEmpty())
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggleCompact, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = if (compact) Icons.Rounded.ViewAgenda else Icons.Rounded.ViewCompact,
                        contentDescription = if (compact) "Standard filters" else "Compact filters",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = onResetFilters,
                    enabled = state.activeFilterCount > 0,
                    modifier = Modifier.testTag("search_reset_filters"),
                ) {
                    Text(stringResource(R.string.mf_reset_filters))
                }
            }
        }

        // 1. Metric (Regex / Exact / Fuzzy) + Aa toggle
        if (!compact) FilterLabel("Match mode")
        Row(
            modifier = Modifier.fillMaxWidth(),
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

        // 2. Scope + Depth side-by-side (saves a whole row!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            var scopeOpen by remember { mutableStateOf(false) }
            val scopeLabel = stringResource(
                when (state.scope) {
                    SearchScope.ALL -> R.string.mf_scope_all
                    SearchScope.DEVICE -> R.string.mf_scope_device
                    SearchScope.FOLDER -> R.string.mf_scope_folder
                },
            )
            CompactDropdownBox(
                label = if (compact) null else stringResource(R.string.mf_scope),
                value = if (compact) "Scope: $scopeLabel" else scopeLabel,
                expanded = scopeOpen,
                onExpandedChange = { scopeOpen = it },
                modifier = Modifier.weight(1.15f).testTag("search_scope_dropdown"),
            ) {
                SearchScope.entries.forEach { sc ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                stringResource(
                                    when (sc) {
                                        SearchScope.ALL -> R.string.mf_scope_all
                                        SearchScope.DEVICE -> R.string.mf_scope_device
                                        SearchScope.FOLDER -> R.string.mf_scope_folder
                                    },
                                ),
                            )
                        },
                        trailingIcon = if (state.scope == sc) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                        onClick = { scopeOpen = false; onSelectScope(sc) },
                    )
                }
            }

            var depthOpen by remember { mutableStateOf(false) }
            val depthOptions = listOf(
                null to "∞",
                0 to "0",
                1 to "1",
                2 to "2",
                3 to "3",
                5 to "5",
            )
            val depthLabel = if (state.maxDepth == null) "∞" else "${state.maxDepth}"
            CompactDropdownBox(
                label = if (compact) null else stringResource(R.string.mf_depth),
                value = "Depth: $depthLabel",
                expanded = depthOpen,
                onExpandedChange = { depthOpen = it },
                modifier = Modifier.weight(0.85f).testTag("search_depth_dropdown"),
            ) {
                depthOptions.forEach { (d, short) ->
                    DropdownMenuItem(
                        text = { Text(if (d == null) stringResource(R.string.mf_depth_any) else if (d == 0) "0 (Direct)" else "$short deep") },
                        trailingIcon = if (state.maxDepth == d) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                        onClick = { depthOpen = false; onSelectMaxDepth(d) },
                    )
                }
            }
        }

        // 3. Type (Both / Folders / Files) + Extension input + No-ext toggle + Presets icon
        if (!compact) FilterLabel(stringResource(R.string.mf_type))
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
            var presetMenuOpen by remember { mutableStateOf(false) }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = state.extensionFilter,
                    onValueChange = onExtensionFilterChange,
                    label = if (compact) null else ({ Text("Extensions") }),
                    placeholder = { Text(if (compact) "ext: mp3, pdf, rs" else "mp3, pdf, rs…") },
                    singleLine = true,
                    trailingIcon = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.extensionFilter.isNotEmpty()) {
                                IconButton(onClick = { onExtensionFilterChange("") }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Clear", modifier = Modifier.size(16.dp))
                                }
                            }
                            Box {
                                IconButton(onClick = { presetMenuOpen = true }, modifier = Modifier.size(32.dp)) {
                                    Icon(Icons.Rounded.FilterList, contentDescription = "Extension presets", modifier = Modifier.size(18.dp))
                                }
                                DropdownMenu(expanded = presetMenuOpen, onDismissRequest = { presetMenuOpen = false }) {
                                    PRESET_EXT_COLLECTIONS.forEach { (label, exts) ->
                                        DropdownMenuItem(
                                            text = { Text(label) },
                                            onClick = {
                                                presetMenuOpen = false
                                                onExtensionFilterChange(exts)
                                            },
                                        )
                                    }
                                    HorizontalDivider()
                                    DropdownMenuItem(
                                        text = { Text("No extension only") },
                                        trailingIcon = if (state.noExtension) ({ Icon(Icons.Rounded.Check, contentDescription = null) }) else null,
                                        onClick = {
                                            presetMenuOpen = false
                                            onExtensionFilterChange("")
                                            if (!state.noExtension) onToggleNoExtension()
                                        },
                                    )
                                }
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).testTag("search_extension_input"),
                )
                FilterChip(
                    selected = state.noExtension,
                    onClick = onToggleNoExtension,
                    label = { Text("No ext", maxLines = 1) },
                    modifier = Modifier.testTag("search_no_ext_toggle"),
                )
            }
        }

        // 4. Modified date: [Last / Older than] [amount] [unit] + [Calendar exact] + [Presets]
        if (!compact) FilterLabel(stringResource(R.string.mf_modified_date))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            var dirOpen by remember { mutableStateOf(false) }
            CompactDropdownBox(
                label = null,
                value = if (state.dateDirection == DateFilterDirection.LAST) "Last" else "Older",
                expanded = dirOpen,
                onExpandedChange = { dirOpen = it },
                modifier = Modifier.width(86.dp),
            ) {
                DateFilterDirection.entries.forEach { d ->
                    DropdownMenuItem(
                        text = { Text(d.label) },
                        onClick = {
                            dirOpen = false
                            val amt = amountText.toIntOrNull()
                            onSetRelativeDateFilter(d, amt, state.dateUnit)
                        },
                    )
                }
            }

            OutlinedTextField(
                value = amountText,
                onValueChange = { raw ->
                    val digits = raw.filter(Char::isDigit).take(4)
                    amountText = digits
                    onSetRelativeDateFilter(state.dateDirection, digits.toIntOrNull(), state.dateUnit)
                },
                placeholder = { Text("7") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.width(68.dp).testTag("search_date_amount"),
            )

            var unitOpen by remember { mutableStateOf(false) }
            CompactDropdownBox(
                label = null,
                value = state.dateUnit.label,
                expanded = unitOpen,
                onExpandedChange = { unitOpen = it },
                modifier = Modifier.weight(1f),
            ) {
                DateFilterUnit.entries.forEach { u ->
                    DropdownMenuItem(
                        text = { Text(u.label.replaceFirstChar { it.uppercase() }) },
                        onClick = {
                            unitOpen = false
                            onSetRelativeDateFilter(state.dateDirection, amountText.toIntOrNull(), u)
                        },
                    )
                }
            }

            var calMenuOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { calMenuOpen = true }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.CalendarMonth,
                        contentDescription = "Exact date / time",
                        tint = if (state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE ||
                            state.modifiedFilter == SearchModifiedFilter.AFTER_DATE
                        ) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = calMenuOpen, onDismissRequest = { calMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("After date / time…") },
                        onClick = { calMenuOpen = false; onPickExactDate(SearchModifiedFilter.AFTER_DATE) },
                    )
                    DropdownMenuItem(
                        text = { Text("Before date / time…") },
                        onClick = { calMenuOpen = false; onPickExactDate(SearchModifiedFilter.BEFORE_DATE) },
                    )
                }
            }

            var presetDateOpen by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { presetDateOpen = true }, modifier = Modifier.size(36.dp)) {
                    Icon(
                        Icons.Rounded.Schedule,
                        contentDescription = "Date presets",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DropdownMenu(expanded = presetDateOpen, onDismissRequest = { presetDateOpen = false }) {
                    DropdownMenuItem(
                        text = { Text("Any time") },
                        onClick = {
                            presetDateOpen = false
                            amountText = ""
                            onSelectModifiedFilter(SearchModifiedFilter.ANY, null, null)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Last 24 hours") },
                        onClick = {
                            presetDateOpen = false
                            amountText = "24"
                            onSetRelativeDateFilter(DateFilterDirection.LAST, 24, DateFilterUnit.HOURS)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Last 7 days") },
                        onClick = {
                            presetDateOpen = false
                            amountText = "7"
                            onSetRelativeDateFilter(DateFilterDirection.LAST, 7, DateFilterUnit.DAYS)
                        },
                    )
                    DropdownMenuItem(
                        text = { Text("Last 30 days") },
                        onClick = {
                            presetDateOpen = false
                            amountText = "30"
                            onSetRelativeDateFilter(DateFilterDirection.LAST, 30, DateFilterUnit.DAYS)
                        },
                    )
                }
            }
        }
        if ((state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE ||
                state.modifiedFilter == SearchModifiedFilter.AFTER_DATE) &&
            state.modifiedDateEpochMs != null
        ) {
            val base = formatPickerUtcDate(state.modifiedDateEpochMs)
            val tm = state.modifiedTimeMinutes?.let {
                String.format(Locale.US, " %02d:%02d", it / 60, it % 60)
            }.orEmpty()
            Text(
                text = (if (state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE) "Before " else "After ") + base + tm,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        // 5. Exclude (term/regex + extensions)
        if (!compact) FilterLabel("Exclude")
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.excludeQuery,
                onValueChange = onExcludeQueryChange,
                label = if (compact) null else ({ Text("Exclude name") }),
                placeholder = { Text(if (compact) "exclude name" else "temp, cache…") },
                singleLine = true,
                modifier = Modifier.weight(1.2f).testTag("search_exclude_input"),
            )
            OutlinedTextField(
                value = state.excludeExtensionFilter,
                onValueChange = onExcludeExtensionFilterChange,
                label = if (compact) null else ({ Text("Exclude ext") }),
                placeholder = { Text(if (compact) "ex ext: tmp" else "tmp, log") },
                singleLine = true,
                modifier = Modifier.weight(0.8f).testTag("search_exclude_ext_input"),
            )
        }
    }
}

@Composable
private fun FilterLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CompactDropdownBox(
    label: String?,
    value: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    menuContent: @Composable () -> Unit,
) {
    Box(modifier = modifier) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onExpandedChange(true) },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = if (label == null) 12.dp else 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (label != null) {
                        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        value,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Icon(Icons.Rounded.ArrowDropDown, contentDescription = null, modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
            menuContent()
        }
    }
}

/**
 * Fits the trailing segments of [path] into the exact available width,
 * prepending `… / ` only when leading segments must be trimmed so the
 * immediate parent folder is always readable.
 */
@Composable
private fun EndAnchoredPathText(
    prefix: String,
    path: String,
    suffix: String,
) {
    val style = MaterialTheme.typography.labelSmall
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxPx = with(density) { maxWidth.toPx() }.toInt().coerceAtLeast(1)
        val display = remember(prefix, path, suffix, maxPx) {
            val full = "$prefix$path$suffix"
            if (measurer.measure(full, style = style, maxLines = 1).size.width <= maxPx) {
                full
            } else {
                val sep = " / "
                val parts = path.split(sep).filter { it.isNotEmpty() }
                if (parts.size <= 1) {
                    full
                } else {
                    var kept = parts.last()
                    var idx = parts.lastIndex - 1
                    var best = "${prefix}…$sep$kept$suffix"
                    while (idx >= 0) {
                        val candidate = "${prefix}…$sep${parts[idx]}$sep$kept$suffix"
                        if (measurer.measure(candidate, style = style, maxLines = 1).size.width <= maxPx) {
                            kept = "${parts[idx]}$sep$kept"
                            best = candidate
                            idx--
                        } else {
                            break
                        }
                    }
                    best
                }
            }
        }
        Text(
            text = display,
            style = style,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun dateSectionBucket(context: android.content.Context, epochMs: Long, nowMs: Long): String {
    if (epochMs <= 0L) return context.getString(R.string.mf_date_unknown)
    val calNow = Calendar.getInstance().apply { timeInMillis = nowMs }
    val calItem = Calendar.getInstance().apply { timeInMillis = epochMs }

    val startOfToday = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val dayMs = 24L * 60L * 60L * 1000L

    return when {
        epochMs >= startOfToday + dayMs -> context.getString(if (epochMs < startOfToday + 2L * dayMs) R.string.mf_date_tomorrow else R.string.mf_date_future)
        nowMs - epochMs in 0L..(60L * 60L * 1000L) -> context.getString(R.string.mf_date_last_hour)
        epochMs >= startOfToday -> context.getString(R.string.mf_date_today)
        epochMs >= startOfToday - dayMs -> context.getString(R.string.mf_date_yesterday)
        epochMs >= startOfToday - 7L * dayMs -> context.getString(R.string.mf_mod_7d)
        epochMs >= startOfToday - 30L * dayMs -> context.getString(R.string.mf_mod_30d)
        calItem.get(Calendar.YEAR) == calNow.get(Calendar.YEAR) -> context.getString(R.string.mf_date_earlier_year)
        else -> calItem.get(Calendar.YEAR).toString()
    }
}

private fun formatPickerUtcDate(utcMillis: Long): String {
    val fmt = SimpleDateFormat("MMM d, yyyy", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(utcMillis))
}
