package com.alyssis.meshfiles.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.ui.DuplicateGroup
import com.alyssis.meshfiles.ui.DuplicatesUiState
import com.alyssis.meshfiles.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DuplicatesScreen(
    state: DuplicatesUiState,
    rootLabels: Map<String, String>,
    onClose: () -> Unit,
    onScan: () -> Unit,
    onSetMinSize: (Long) -> Unit,
    onToggleSelect: (FileItem) -> Unit,
    onKeepInGroup: (DuplicateGroup, Boolean) -> Unit,
    onSelectAllExtras: (Boolean) -> Unit,
    onDeleteSelected: () -> Unit,
    onGoToPath: (FileItem) -> Unit,
) {
    BackHandler { onClose() }
    val internalLabel = stringResource(R.string.mf_internal_storage)
    var confirmTrash by remember { mutableStateOf(false) }

    val minOptions = remember {
        listOf(
            1L to R.string.mf_dup_min_all,
            100L * 1024L to 0,
            1024L * 1024L to 0,
            10L * 1024L * 1024L to 0,
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back))
                    }
                },
                title = {
                    Column {
                        Text(stringResource(R.string.mf_duplicates), fontWeight = FontWeight.Bold)
                        if (state.hasScanned && !state.isScanning) {
                            Text(
                                stringResource(
                                    R.string.mf_dup_summary,
                                    state.totalGroups,
                                    FormatUtils.formatBytes(state.totalWastedBytes),
                                ),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    if (!state.isScanning && state.hasScanned) {
                        IconButton(onClick = onScan) {
                            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_dup_rescan))
                        }
                    }
                },
            )
        },
        bottomBar = {
            if (state.selectedKeys.isNotEmpty()) {
                Surface(
                    tonalElevation = 4.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(onClick = { confirmTrash = true }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.mf_dup_trash_selected, state.selectedKeys.size))
                        }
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                minOptions.forEach { (bytes, labelRes) ->
                    val label = if (labelRes != 0) stringResource(labelRes)
                    else "≥ ${FormatUtils.formatBytes(bytes)}"
                    FilterChip(
                        selected = state.minSizeBytes == bytes,
                        onClick = { onSetMinSize(bytes) },
                        label = { Text(label) },
                    )
                }
            }

            if (state.groups.isNotEmpty() && !state.isScanning) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = { onSelectAllExtras(true) }) {
                        Text(stringResource(R.string.mf_dup_keep_newest))
                    }
                    TextButton(onClick = { onSelectAllExtras(false) }) {
                        Text(stringResource(R.string.mf_dup_keep_oldest))
                    }
                    Spacer(Modifier.weight(1f))
                    Text(
                        stringResource(R.string.mf_dup_hashed_meta, state.filesHashed, state.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            when {
                state.isScanning -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator()
                        Text(
                            stringResource(R.string.mf_dup_scanning),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                !state.hasScanned -> Column(
                    modifier = Modifier.fillMaxSize().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(64.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                Icons.Rounded.FileCopy,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(30.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(
                        stringResource(R.string.mf_dup_empty_hint),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onScan) {
                        Text(stringResource(R.string.mf_dup_scan))
                    }
                }
                state.error != null -> Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(state.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                }
                state.groups.isEmpty() -> Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.mf_dup_none_found),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 92.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(state.groups, key = { "${it.hash}_${it.sizeBytes}" }) { group ->
                        ElevatedCard(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.elevatedCardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(vertical = 10.dp)) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        stringResource(
                                            R.string.mf_dup_group_meta,
                                            FormatUtils.formatBytes(group.sizeBytes),
                                            group.files.size,
                                            FormatUtils.formatBytes(group.wastedBytes),
                                        ),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    Row {
                                        TextButton(
                                            onClick = { onKeepInGroup(group, true) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) {
                                            Text(stringResource(R.string.mf_dup_keep_newest), style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(
                                            onClick = { onKeepInGroup(group, false) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                        ) {
                                            Text(stringResource(R.string.mf_dup_keep_oldest), style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                group.files.forEach { file ->
                                    val checked = file.key in state.selectedKeys
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onToggleSelect(file) }
                                            .padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(
                                            checked = checked,
                                            onCheckedChange = { onToggleSelect(file) },
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                file.name,
                                                style = MaterialTheme.typography.bodyMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val parentDisp = FormatUtils.formatDisplayPath(
                                                file.path.substringBeforeLast('/', ""),
                                                rootLabels,
                                                internalLabel,
                                            )
                                            Text(
                                                "$parentDisp · ${FormatUtils.formatDateOrTime(file.modifiedEpochMs)}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        IconButton(onClick = { onGoToPath(file) }) {
                                            Icon(
                                                Icons.Rounded.FolderOpen,
                                                contentDescription = stringResource(R.string.mf_go_to_path),
                                                modifier = Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmTrash) {
        ConfirmDeleteDialog(
            count = state.selectedKeys.size,
            canTrash = true,
            onDismiss = { confirmTrash = false },
            onConfirm = {
                confirmTrash = false
                onDeleteSelected()
            },
            onDeletePermanently = {
                confirmTrash = false
                onDeleteSelected()
            },
        )
    }
}
