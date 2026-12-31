package com.alyssis.meshfiles.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.data.contracts.DateFilterDirection
import com.alyssis.meshfiles.data.contracts.DateFilterUnit
import com.alyssis.meshfiles.data.contracts.ExcludeMatch
import com.alyssis.meshfiles.data.contracts.ExcludeRule
import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.contracts.SearchEntryFilter
import com.alyssis.meshfiles.data.contracts.SearchHitItem
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.SearchModifiedFilter
import com.alyssis.meshfiles.data.contracts.SearchScope
import com.alyssis.meshfiles.ui.SearchUiState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private enum class FilterTab(val labelRes: Int) {
    WHERE(R.string.mf_filter_tab_where),
    TYPE(R.string.mf_filter_tab_type),
    DATE(R.string.mf_filter_tab_date),
    EXCLUDE(R.string.mf_filter_tab_exclude),
}

private enum class AgeMode(val labelRes: Int) {
    ANY(R.string.mf_mod_any),
    NEWER(R.string.mf_age_newer),
    OLDER(R.string.mf_age_older),
}

@Composable
private fun dateUnitLabel(unit: DateFilterUnit): String = stringResource(
    when (unit) {
        DateFilterUnit.HOURS -> R.string.mf_unit_hours
        DateFilterUnit.DAYS -> R.string.mf_unit_days
        DateFilterUnit.WEEKS -> R.string.mf_unit_weeks
        DateFilterUnit.MONTHS -> R.string.mf_unit_months
        DateFilterUnit.YEARS -> R.string.mf_unit_years
    },
)

private val EXT_PRESETS: List<Pair<String, List<String>>> = listOf(
    R.string.mf_images to listOf("jpg", "jpeg", "png", "webp", "gif", "heic", "avif", "dng", "svg"),
    R.string.mf_videos to listOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts"),
    R.string.mf_audio to listOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac"),
    R.string.mf_docs to listOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "epub"),
    R.string.mf_code to listOf("rs", "kt", "kts", "java", "py", "js", "ts", "tsx", "json", "toml", "yaml", "yml", "sh"),
    R.string.mf_archives to listOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst"),
    R.string.mf_apks to listOf("apk", "xapk", "apks", "aab"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FiltersSheet(
    state: SearchUiState,
    recentExtensions: List<String>,
    currentHits: List<SearchHitItem> = emptyList(),
    onModeChange: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onSelectDepth: (Int?) -> Unit,
    onSelectEntryFilter: (SearchEntryFilter) -> Unit,
    onSetExtensions: (List<String>) -> Unit,
    onToggleNoExtension: () -> Unit,
    onSetRelativeDate: (DateFilterDirection, Int?, DateFilterUnit) -> Unit,
    onClearDate: () -> Unit,
    onPickExactDate: (SearchModifiedFilter) -> Unit,
    onSetExcludeRules: (List<ExcludeRule>) -> Unit,
    onRecordRecentExtension: (String) -> Unit,
    onResetFilters: () -> Unit,
    onDismiss: () -> Unit,
) {
    var tab by remember { mutableStateOf(FilterTab.WHERE) }
    var typingAmount by remember { mutableStateOf(false) }

    val ageMode = when {
        state.modifiedFilter == SearchModifiedFilter.RELATIVE && state.dateDirection == DateFilterDirection.LAST -> AgeMode.NEWER
        state.modifiedFilter == SearchModifiedFilter.RELATIVE && state.dateDirection == DateFilterDirection.OLDER_THAN -> AgeMode.OLDER
        state.modifiedFilter == SearchModifiedFilter.LAST_24_HOURS ||
            state.modifiedFilter == SearchModifiedFilter.LAST_7_DAYS ||
            state.modifiedFilter == SearchModifiedFilter.LAST_30_DAYS -> AgeMode.NEWER
        else -> AgeMode.ANY
    }
    val effectiveAmount = (state.dateAmount ?: 7).coerceIn(1, 999)
    val effectiveUnit = state.dateUnit
    val extList = remember(state.extensionFilter) {
        state.extensionFilter.split(',', ' ')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
    val showFolders = state.entryFilter != SearchEntryFilter.FILES
    val showFiles = state.entryFilter != SearchEntryFilter.FOLDERS

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        if (typingAmount) {
            BackHandler { typingAmount = false }
            AmountEntry(
                mode = if (ageMode == AgeMode.ANY) AgeMode.NEWER else ageMode,
                amount = effectiveAmount,
                unit = effectiveUnit,
                onApply = { nextAmt ->
                    val dir = if (ageMode == AgeMode.OLDER) DateFilterDirection.OLDER_THAN else DateFilterDirection.LAST
                    onSetRelativeDate(dir, nextAmt, effectiveUnit)
                },
                onDone = { typingAmount = false },
            )
            return@ModalBottomSheet
        }

        // Compact header: Regex | Exact | Fuzzy + Aa + Reset (always visible, no wasted Match tab)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                listOf(
                    SearchMode.REGEX to stringResource(R.string.mf_mode_regex),
                    SearchMode.LITERAL to stringResource(R.string.mf_mode_literal),
                    SearchMode.FUZZY to stringResource(R.string.mf_mode_fuzzy),
                ).forEach { (m, label) ->
                    ModeTogglePill(label, state.mode == m) { onModeChange(m) }
                }
            }
            Spacer(Modifier.width(6.dp))
            ModeTogglePill("Aa", state.caseSensitive, onToggleCase)
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onResetFilters,
                enabled = state.activeFilterCount > 0,
            ) {
                Text(stringResource(R.string.mf_reset))
            }
        }

        Spacer(Modifier.height(6.dp))

        // Tabs on TOP with truthful summaries (blank when inactive — never lies!)
        Row(modifier = Modifier.fillMaxWidth()) {
            FilterTab.entries.forEach { t ->
                val active = t == tab
                val summary: String? = when (t) {
                    FilterTab.WHERE -> {
                        val scopePart = when (state.scope) {
                            SearchScope.ALL -> null
                            SearchScope.DEVICE -> stringResource(R.string.mf_scope_short_device)
                            SearchScope.FOLDER -> stringResource(R.string.mf_scope_short_folder)
                        }
                        val depthPart = state.maxDepth?.let { "d$it" }
                        listOfNotNull(scopePart, depthPart).joinToString(" · ").takeIf { it.isNotEmpty() }
                    }
                    FilterTab.TYPE -> when {
                        showFolders && !showFiles -> stringResource(R.string.mf_folders)
                        !showFolders && showFiles && extList.isEmpty() && !state.noExtension -> stringResource(R.string.mf_files_pill)
                        extList.size == 1 && !state.noExtension -> ".${extList.first()}"
                        extList.isNotEmpty() && state.noExtension -> stringResource(R.string.mf_exts_plus_none, extList.size)
                        extList.isNotEmpty() -> stringResource(R.string.mf_exts_count, extList.size)
                        state.noExtension -> stringResource(R.string.mf_no_ext_short)
                        else -> null
                    }
                    FilterTab.DATE -> when (state.modifiedFilter) {
                        SearchModifiedFilter.ANY -> null
                        SearchModifiedFilter.LAST_24_HOURS -> "< 24h"
                        SearchModifiedFilter.LAST_7_DAYS -> "< 7d"
                        SearchModifiedFilter.LAST_30_DAYS -> "< 30d"
                        SearchModifiedFilter.RELATIVE -> state.dateAmount?.let { amt ->
                            val dirSign = if (state.dateDirection == DateFilterDirection.OLDER_THAN) ">" else "<"
                            "$dirSign $amt${state.dateUnit.shortLabel}"
                        }
                        SearchModifiedFilter.BEFORE_DATE -> state.modifiedDateEpochMs?.let { "> ${formatShortUtcDate(it)}" }
                        SearchModifiedFilter.AFTER_DATE -> state.modifiedDateEpochMs?.let { "< ${formatShortUtcDate(it)}" }
                    }
                    FilterTab.EXCLUDE -> state.excludeRules.size.takeIf { it > 0 }?.toString()
                }
                val fg = when {
                    active -> MaterialTheme.colorScheme.primary
                    summary != null -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { tab = t },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(t.labelRes),
                        color = fg,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    if (summary != null) {
                        Text(
                            text = summary,
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        Spacer(Modifier.height(14.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(if (active) MaterialTheme.colorScheme.primary else Color.Transparent),
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(320.dp)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        ) {
            when (tab) {
                FilterTab.WHERE -> WhereTab(
                    scope = state.scope,
                    depth = state.maxDepth,
                    onSelectScope = onSelectScope,
                    onSelectDepth = onSelectDepth,
                )
                FilterTab.TYPE -> TypeTab(
                    showFolders = showFolders,
                    showFiles = showFiles,
                    extensions = extList,
                    noExtension = state.noExtension,
                    recentExtensions = recentExtensions,
                    onToggleFolders = {
                        if (showFolders && showFiles) onSelectEntryFilter(SearchEntryFilter.FILES)
                        else if (!showFolders) onSelectEntryFilter(SearchEntryFilter.ALL)
                    },
                    onToggleFiles = {
                        if (showFiles && showFolders) onSelectEntryFilter(SearchEntryFilter.FOLDERS)
                        else if (!showFiles) onSelectEntryFilter(SearchEntryFilter.ALL)
                    },
                    onSetExtensions = onSetExtensions,
                    onToggleNoExtension = onToggleNoExtension,
                    onRecordRecentExtension = onRecordRecentExtension,
                )
                FilterTab.DATE -> DateTab(
                    mode = ageMode,
                    amount = effectiveAmount,
                    unit = effectiveUnit,
                    exactDateMs = state.modifiedDateEpochMs.takeIf {
                        state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE ||
                            state.modifiedFilter == SearchModifiedFilter.AFTER_DATE
                    },
                    exactIsBefore = state.modifiedFilter == SearchModifiedFilter.BEFORE_DATE,
                    exactTimeMinutes = state.modifiedTimeMinutes,
                    onModeChange = { next ->
                        when (next) {
                            AgeMode.ANY -> onClearDate()
                            AgeMode.NEWER -> onSetRelativeDate(DateFilterDirection.LAST, effectiveAmount, effectiveUnit)
                            AgeMode.OLDER -> onSetRelativeDate(DateFilterDirection.OLDER_THAN, effectiveAmount, effectiveUnit)
                        }
                    },
                    onChangeAmountUnit = { amt, u ->
                        val dir = if (ageMode == AgeMode.OLDER) DateFilterDirection.OLDER_THAN else DateFilterDirection.LAST
                        onSetRelativeDate(dir, amt, u)
                    },
                    onTapAmount = { typingAmount = true },
                    onPickExactDate = onPickExactDate,
                    onClearExactDate = onClearDate,
                )
                FilterTab.EXCLUDE -> ExcludeTab(
                    rules = state.excludeRules,
                    hits = currentHits,
                    onSetRules = onSetExcludeRules,
                )
            }
        }
    }
}

@Composable
private fun ModeTogglePill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            maxLines = 1,
        )
    }
}

@Composable
private fun SelectTile(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.height(60.dp),
        shape = RoundedCornerShape(14.dp),
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant),
    ) {
        Column(
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
        }
    }
}

@Composable
private fun WhereTab(
    scope: SearchScope,
    depth: Int?,
    onSelectScope: (SearchScope) -> Unit,
    onSelectDepth: (Int?) -> Unit,
) {
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Triple(SearchScope.ALL, stringResource(R.string.mf_scope_all), Icons.Rounded.Devices),
                Triple(SearchScope.DEVICE, stringResource(R.string.mf_scope_device), Icons.Rounded.Smartphone),
                Triple(SearchScope.FOLDER, stringResource(R.string.mf_scope_folder), Icons.Rounded.FolderOpen),
            ).forEach { (sc, label, icon) ->
                SelectTile(label, icon, scope == sc, Modifier.weight(1f)) { onSelectScope(sc) }
            }
        }
        Spacer(Modifier.height(12.dp))
        val topLabel = stringResource(if (scope == SearchScope.FOLDER) R.string.mf_depth_this_folder else R.string.mf_depth_top_level)
        val levels = listOf(
            0 to topLabel,
            1 to stringResource(R.string.mf_depth_1_down),
            2 to stringResource(R.string.mf_depth_2_down),
            3 to stringResource(R.string.mf_depth_3_down),
            null to stringResource(R.string.mf_depth_everything),
        )
        val picked = levels.indexOfFirst { it.first == depth }.takeIf { it >= 0 } ?: levels.lastIndex
        val colors = MaterialTheme.colorScheme
        levels.forEachIndexed { i, (d, label) ->
            Row(
                modifier = Modifier
                    .padding(start = (i * 12).dp, bottom = 3.dp)
                    .fillMaxWidth()
                    .height(42.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (i <= picked) colors.secondaryContainer.copy(alpha = if (i == picked) 1f else 0.55f) else Color.Transparent)
                    .border(
                        width = if (i == picked) 1.5.dp else 0.dp,
                        color = if (i == picked) colors.primary else Color.Transparent,
                        shape = RoundedCornerShape(8.dp),
                    )
                    .clickable { onSelectDepth(d) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (i == picked) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TypeTab(
    showFolders: Boolean,
    showFiles: Boolean,
    extensions: List<String>,
    noExtension: Boolean,
    recentExtensions: List<String>,
    onToggleFolders: () -> Unit,
    onToggleFiles: () -> Unit,
    onSetExtensions: (List<String>) -> Unit,
    onToggleNoExtension: () -> Unit,
    onRecordRecentExtension: (String) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var presetsOpen by remember { mutableStateOf(false) }

    fun addDraft() {
        val parts = draft.split(',', ' ')
            .map { it.trim().trimStart('.').lowercase() }
            .filter { it.isNotEmpty() }
        if (parts.isNotEmpty()) {
            val next = (extensions + parts).distinct()
            onSetExtensions(next)
            parts.forEach(onRecordRecentExtension)
        }
        draft = ""
    }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SelectTile(stringResource(R.string.mf_folders), Icons.Rounded.Folder, showFolders, Modifier.weight(1f), onToggleFolders)
            SelectTile(stringResource(R.string.mf_files_pill), Icons.Rounded.Description, showFiles, Modifier.weight(1f), onToggleFiles)
        }
        if (!showFiles) return@Column

        if (extensions.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                extensions.forEach { ext ->
                    InputChip(
                        selected = true,
                        onClick = { onSetExtensions(extensions - ext) },
                        label = { Text(".$ext") },
                        trailingIcon = { Icon(Icons.Rounded.Close, stringResource(R.string.mf_remove_item_cd, ext), Modifier.size(16.dp)) },
                    )
                }
            }
        }

        OutlinedTextField(
            value = draft,
            onValueChange = { raw ->
                if (raw.endsWith(" ") || raw.endsWith(",")) {
                    draft = raw.dropLast(1)
                    addDraft()
                } else {
                    draft = raw
                }
            },
            placeholder = { Text(stringResource(R.string.mf_add_ext_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { addDraft() }),
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (draft.isNotBlank()) {
                        IconButton(onClick = { addDraft() }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add_ext_cd), modifier = Modifier.size(18.dp))
                        }
                    }
                    Box {
                        IconButton(onClick = { presetsOpen = true }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Rounded.FilterList, contentDescription = stringResource(R.string.mf_ext_presets_cd), modifier = Modifier.size(18.dp))
                        }
                        DropdownMenu(expanded = presetsOpen, onDismissRequest = { presetsOpen = false }) {
                            EXT_PRESETS.forEach { (labelRes, exts) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(labelRes)) },
                                    onClick = {
                                        presetsOpen = false
                                        onSetExtensions((extensions + exts).distinct())
                                    },
                                )
                            }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            recentExtensions.filter { it !in extensions }.take(4).forEach { ext ->
                FilterChip(
                    selected = false,
                    onClick = { onSetExtensions(extensions + ext) },
                    label = { Text(".$ext") },
                )
            }
            FilterChip(
                selected = noExtension,
                onClick = onToggleNoExtension,
                label = { Text(stringResource(R.string.mf_no_extension)) },
            )
        }
    }
}

@Composable
private fun DateTab(
    mode: AgeMode,
    amount: Int,
    unit: DateFilterUnit,
    exactDateMs: Long?,
    exactIsBefore: Boolean,
    exactTimeMinutes: Int?,
    onModeChange: (AgeMode) -> Unit,
    onChangeAmountUnit: (Int, DateFilterUnit) -> Unit,
    onTapAmount: () -> Unit,
    onPickExactDate: (SearchModifiedFilter) -> Unit,
    onClearExactDate: () -> Unit,
) {
    val off = mode == AgeMode.ANY && exactDateMs == null
    var calMenuOpen by remember { mutableStateOf(false) }

    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (exactDateMs != null) {
                val tm = exactTimeMinutes?.let { String.format(Locale.US, " %02d:%02d", it / 60, it % 60) }.orEmpty()
                Text(
                    text = stringResource(if (exactIsBefore) R.string.mf_older_than_fmt else R.string.mf_newer_than_fmt, formatShortUtcDate(exactDateMs) + tm),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            } else {
                Text(
                    text = stringResource(if (off) R.string.mf_tap_amount_hint else R.string.mf_scroll_or_tap_amount, amount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (exactDateMs != null || mode != AgeMode.ANY) {
                    TextButton(onClick = onClearExactDate) { Text(stringResource(R.string.mf_clear)) }
                }
                Box {
                    IconButton(onClick = { calMenuOpen = true }, modifier = Modifier.size(36.dp)) {
                        Icon(
                            Icons.Rounded.CalendarMonth,
                            contentDescription = stringResource(R.string.mf_exact_datetime_cd),
                            tint = if (exactDateMs != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenu(expanded = calMenuOpen, onDismissRequest = { calMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_after_datetime)) },
                            onClick = { calMenuOpen = false; onPickExactDate(SearchModifiedFilter.AFTER_DATE) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.mf_before_datetime)) },
                            onClick = { calMenuOpen = false; onPickExactDate(SearchModifiedFilter.BEFORE_DATE) },
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Box(contentAlignment = Alignment.Center) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.secondaryContainer),
            )
            Row {
                Wheel(
                    items = AgeMode.entries.map { stringResource(it.labelRes) },
                    selected = mode.ordinal,
                    modifier = Modifier.weight(1.35f),
                ) { onModeChange(AgeMode.entries[it]) }
                Wheel(
                    items = (1..999).map { "$it" },
                    selected = (amount - 1).coerceIn(0, 998),
                    modifier = Modifier.weight(0.75f).alpha(if (off) 0.35f else 1f),
                    onCenterTap = onTapAmount,
                ) { onChangeAmountUnit(it + 1, unit) }
                Wheel(
                    items = DateFilterUnit.entries.map { dateUnitLabel(it) },
                    selected = unit.ordinal,
                    modifier = Modifier.weight(1f).alpha(if (off) 0.35f else 1f),
                ) { onChangeAmountUnit(amount, DateFilterUnit.entries[it]) }
            }
        }
    }
}

private val holdScroll = object : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Wheel(
    items: List<String>,
    selected: Int,
    modifier: Modifier,
    onCenterTap: (() -> Unit)? = null,
    onSelect: (Int) -> Unit,
) {
    val state = rememberLazyListState(selected)
    val current by rememberUpdatedState(selected)
    val select by rememberUpdatedState(onSelect)
    LaunchedEffect(selected) {
        if (!state.isScrollInProgress && state.firstVisibleItemIndex != selected) state.scrollToItem(selected)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress }.collect { moving ->
            if (!moving) {
                val half = (state.layoutInfo.visibleItemsInfo.firstOrNull()?.size ?: 0) / 2
                val index = state.firstVisibleItemIndex + if (state.firstVisibleItemScrollOffset > half) 1 else 0
                if (index != current) select(index.coerceIn(items.indices))
            }
        }
    }
    LazyColumn(
        state = state,
        flingBehavior = rememberSnapFlingBehavior(state),
        contentPadding = PaddingValues(vertical = 84.dp),
        modifier = modifier.height(216.dp).nestedScroll(holdScroll),
    ) {
        items(items.size) { i ->
            val center = i == selected
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .clickable { if (!center) select(i) else onCenterTap?.invoke() },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    items[i],
                    style = if (center) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyLarge,
                    fontWeight = if (center) FontWeight.Bold else FontWeight.Normal,
                    modifier = Modifier.alpha(if (center) 1f else 0.55f),
                )
            }
        }
    }
}

@Composable
private fun AmountEntry(
    mode: AgeMode,
    amount: Int,
    unit: DateFilterUnit,
    onApply: (Int) -> Unit,
    onDone: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var value by remember {
        mutableStateOf(TextFieldValue("$amount", TextRange(0, "$amount".length)))
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
        modifier = Modifier.fillMaxWidth().imePadding().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(mode.labelRes), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            TextButton(onClick = onDone) { Text(stringResource(R.string.mf_done)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(
                value = value,
                onValueChange = { v ->
                    if (v.text.length <= 3 && v.text.all(Char::isDigit)) {
                        value = v
                        v.text.toIntOrNull()?.takeIf { it > 0 }?.let(onApply)
                    }
                },
                textStyle = MaterialTheme.typography.displaySmall.copy(
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    textAlign = TextAlign.Center,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                singleLine = true,
                modifier = Modifier
                    .width(132.dp)
                    .focusRequester(focus)
                    .background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(12.dp))
                    .padding(vertical = 12.dp),
            )
            Text(dateUnitLabel(unit), modifier = Modifier.padding(start = 14.dp), style = MaterialTheme.typography.titleLarge)
        }
        Spacer(Modifier.height(20.dp))
    }
}

private val QUICK_EXCLUDE_PRESETS: List<Pair<String, ExcludeMatch>> = listOf(
    ".tmp" to ExcludeMatch.EXTENSION,
    ".log" to ExcludeMatch.EXTENSION,
    ".bak" to ExcludeMatch.EXTENSION,
    "build" to ExcludeMatch.NAME,
    "cache" to ExcludeMatch.NAME,
    "node_modules" to ExcludeMatch.NAME,
    ".git" to ExcludeMatch.NAME,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExcludeTab(
    rules: List<ExcludeRule>,
    hits: List<SearchHitItem>,
    onSetRules: (List<ExcludeRule>) -> Unit,
) {
    var draft by remember { mutableStateOf("") }
    var editingRule by remember { mutableStateOf<ExcludeRule?>(null) }

    fun addRule(raw: String, forcedMatch: ExcludeMatch? = null) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val isFolderHint = trimmed.endsWith("/")
        val clean = trimmed.trim('/')
        if (clean.isEmpty()) return
        val match = forcedMatch ?: when {
            isFolderHint -> ExcludeMatch.NAME
            clean.startsWith(".") && clean.length > 1 -> ExcludeMatch.EXTENSION
            else -> ExcludeMatch.NAME
        }
        if (rules.none { it.text.equals(clean, ignoreCase = true) && it.match == match }) {
            onSetRules(rules + ExcludeRule(clean, match))
        }
    }

    fun commitDraft() {
        draft.split(',', ' ')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { addRule(it) }
        draft = ""
    }

    val activeKeys = remember(rules) { rules.map { it.text.lowercase() }.toSet() }

    val topResultExts = remember(hits, activeKeys) {
        hits.asSequence()
            .map { it.item }
            .filter { !it.isDirectory }
            .mapNotNull { item ->
                item.name.substringAfterLast('.', "")
                    .lowercase()
                    .takeIf { ext -> ext.isNotEmpty() && ".$ext" !in activeKeys && ext !in activeKeys }
            }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(4)
    }

    val topResultFolders = remember(hits, activeKeys) {
        hits.asSequence()
            .map { it.item.path.substringBeforeLast('/', "").substringAfterLast('/') }
            .filter { seg -> seg.isNotEmpty() && seg.lowercase() !in activeKeys }
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .take(4)
    }

    Column(
        modifier = Modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (rules.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                rules.forEach { rule ->
                    Box {
                        InputChip(
                            selected = true,
                            onClick = { editingRule = rule },
                            leadingIcon = {
                                Icon(
                                    imageVector = if (rule.match == ExcludeMatch.EXTENSION) {
                                        Icons.Rounded.Description
                                    } else {
                                        Icons.Rounded.Folder
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = {
                                val suffix = when (rule.match) {
                                    ExcludeMatch.EXTENSION -> stringResource(R.string.mf_suffix_ext)
                                    ExcludeMatch.BOTH -> stringResource(R.string.mf_suffix_both)
                                    ExcludeMatch.NAME -> ""
                                }
                                Text("${rule.text}$suffix", maxLines = 1)
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.mf_remove_item_cd, rule.text),
                                    modifier = Modifier
                                        .size(16.dp)
                                        .clickable { onSetRules(rules - rule) },
                                )
                            },
                        )
                        DropdownMenu(
                            expanded = editingRule == rule,
                            onDismissRequest = { editingRule = null },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_exclude_mode_ext_fmt, rule.text)) },
                                onClick = {
                                    editingRule = null
                                    onSetRules(rules.map { if (it == rule) it.copy(match = ExcludeMatch.EXTENSION) else it })
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_exclude_mode_name_fmt, rule.text)) },
                                onClick = {
                                    editingRule = null
                                    onSetRules(rules.map { if (it == rule) it.copy(match = ExcludeMatch.NAME) else it })
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.mf_exclude_mode_both)) },
                                onClick = {
                                    editingRule = null
                                    onSetRules(rules.map { if (it == rule) it.copy(match = ExcludeMatch.BOTH) else it })
                                },
                            )
                        }
                    }
                }
            }
        }

        OutlinedTextField(
            value = draft,
            onValueChange = { raw ->
                if (raw.endsWith(" ") || raw.endsWith(",")) {
                    draft = raw.dropLast(1)
                    commitDraft()
                } else {
                    draft = raw
                }
            },
            placeholder = { Text(stringResource(R.string.mf_exclude_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { commitDraft() }),
            trailingIcon = {
                if (draft.isNotBlank()) {
                    IconButton(onClick = { commitDraft() }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add_exclude_cd), modifier = Modifier.size(18.dp))
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )

        if (topResultExts.isNotEmpty() || topResultFolders.isNotEmpty()) {
            Text(
                stringResource(R.string.mf_exclude_from_results),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                topResultExts.forEach { (ext, count) ->
                    FilterChip(
                        selected = false,
                        onClick = { addRule(".$ext", ExcludeMatch.EXTENSION) },
                        label = { Text(".$ext ($count)") },
                    )
                }
                topResultFolders.forEach { (folder, count) ->
                    FilterChip(
                        selected = false,
                        onClick = { addRule(folder, ExcludeMatch.NAME) },
                        leadingIcon = {
                            Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(15.dp))
                        },
                        label = { Text("$folder/ ($count)") },
                    )
                }
            }
        }

        Text(
            stringResource(R.string.mf_exclude_quick_presets),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            QUICK_EXCLUDE_PRESETS.forEach { (preset, match) ->
                val isSelected = rules.any { it.text.equals(preset, ignoreCase = true) && it.match == match }
                FilterChip(
                    selected = isSelected,
                    onClick = {
                        if (isSelected) {
                            onSetRules(rules.filterNot { it.text.equals(preset, ignoreCase = true) && it.match == match })
                        } else {
                            addRule(preset, match)
                        }
                    },
                    label = { Text(if (match == ExcludeMatch.NAME) "$preset/" else preset) },
                )
            }
        }
    }
}

private fun formatShortUtcDate(utcMillis: Long): String {
    val fmt = SimpleDateFormat("MMM d", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(utcMillis))
}
