package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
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
import com.example.data.contracts.SearchMode
import com.example.data.contracts.SearchScope
import com.example.ui.SearchUiState
import com.example.ui.theme.StatusCached
import com.example.ui.theme.StatusPinned
import com.example.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(
    state: SearchUiState,
    slotStates: Map<String, CacheTier>,
    onClose: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectMode: (SearchMode) -> Unit,
    onToggleCase: () -> Unit,
    onSelectScope: (SearchScope) -> Unit,
    onToggleCategory: (MediaCategory) -> Unit,
    onOpenResult: (FileItem, List<FileItem>) -> Unit,
) {
    BackHandler { onClose() }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Scaffold(
        topBar = {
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
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // Row 1: Match mode + case sensitivity + subtle results/ms pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchMode.entries.forEach { mode ->
                    FilterChip(
                        selected = state.mode == mode,
                        onClick = { onSelectMode(mode) },
                        label = { Text(mode.label, maxLines = 1) },
                        modifier = Modifier.testTag("search_mode_${mode.name.lowercase()}"),
                    )
                }
                FilterChip(
                    selected = state.caseSensitive,
                    onClick = onToggleCase,
                    label = { Text("Aa", fontWeight = FontWeight.Bold) },
                    modifier = Modifier.testTag("search_case_toggle"),
                )
            }

            // Row 2: Scope chips visually separated from Type chips with divider
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchScope.entries.forEach { scope ->
                    FilterChip(
                        selected = state.scope == scope,
                        onClick = { onSelectScope(scope) },
                        label = { Text(scope.label, maxLines = 1) },
                    )
                }
                Box(
                    modifier = Modifier
                        .height(22.dp)
                        .padding(horizontal = 4.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.size(width = 1.dp, height = 22.dp),
                    ) {}
                }
                MediaCategory.entries.forEach { cat ->
                    FilterChip(
                        selected = state.category == cat,
                        onClick = { onToggleCategory(cat) },
                        label = { Text(cat.name, maxLines = 1) },
                    )
                }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 6.dp))

            // Subtle result count & latency pill
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatusPill(
                    label = "${FormatUtils.plural(state.result.totalMatches, "result")} · ${state.result.durationMs} ms",
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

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
                state.category,
            ) { LazyListState() }

            LazyColumn(
                state = resultsListState,
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(state.result.hits, key = { it.item.key }) { hit ->
                    val item = hit.item
                    val tier = if (item.isLocal) CacheTier.NONE else (slotStates[item.key] ?: item.cacheTier)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenResult(item, allItems) }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Box(
                            modifier = Modifier.size(36.dp),
                            contentAlignment = Alignment.Center,
                        ) {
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
