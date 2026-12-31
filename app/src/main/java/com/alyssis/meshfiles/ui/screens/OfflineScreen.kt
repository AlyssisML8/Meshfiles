package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.data.contracts.CacheSummary
import com.alyssis.meshfiles.data.contracts.PinnedFolder
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.contracts.PreloadState
import com.alyssis.meshfiles.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineScreen(
    cacheSummary: CacheSummary,
    prefetchWindow: Int,
    preloadState: PreloadState,
    pinnedFolders: List<PinnedFolder>,
    shortcuts: List<PinnedShortcut>,
    onClose: () -> Unit,
    onClearTemp: () -> Unit,
    onClearAll: () -> Unit,
    onCancelPreload: () -> Unit,
    onRefreshFolder: (PinnedFolder) -> Unit,
    onUnpinFolder: (PinnedFolder) -> Unit,
    onOpenShortcut: (PinnedShortcut) -> Unit,
    onRemoveShortcut: (String) -> Unit,
) {
    BackHandler { onClose() }
    val used = cacheSummary.tempBytes + cacheSummary.pinnedBytes
    val ratio = if (cacheSummary.limitBytes > 0) {
        (used.toFloat() / cacheSummary.limitBytes.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back))
                    }
                },
                title = { Text(stringResource(R.string.mf_offline_cache), fontWeight = FontWeight.Bold) },
                actions = {
                    StatusPill(
                        label = stringResource(R.string.mf_window_pill, prefetchWindow),
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(end = 16.dp),
                    )
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(R.string.mf_storage_usage), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${FormatUtils.formatBytes(used)} / ${FormatUtils.formatBytes(cacheSummary.limitBytes)}",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        LinearProgressIndicator(
                            progress = { ratio },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(RoundedCornerShape(4.dp)),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                stringResource(
                                    R.string.mf_temp_lru_fmt,
                                    FormatUtils.formatBytes(cacheSummary.tempBytes),
                                    "${cacheSummary.tempCount} ${stringResource(if (cacheSummary.tempCount == 1) R.string.mf_file_singular else R.string.mf_file_plural)}",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                stringResource(R.string.mf_pinned_fmt, FormatUtils.formatBytes(cacheSummary.pinnedBytes)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            FilledTonalButton(
                                onClick = onClearTemp,
                                modifier = Modifier.weight(1f).testTag("offline_clear_temp"),
                            ) {
                                Icon(Icons.Outlined.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.size(6.dp))
                                Text(stringResource(R.string.mf_clear_temp))
                            }
                            OutlinedButton(
                                onClick = onClearAll,
                                modifier = Modifier.weight(1f).testTag("offline_clear_all"),
                            ) {
                                Text(stringResource(R.string.mf_clear_all))
                            }
                        }
                    }
                }
            }

            if (preloadState.active) {
                item {
                    ElevatedCard(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    stringResource(R.string.mf_preloading_alias, preloadState.nodeAlias),
                                    style = MaterialTheme.typography.titleSmall,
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
                            Text(
                                stringResource(R.string.mf_offline_progress_fmt, preloadState.itemsDone, preloadState.itemsTotal, FormatUtils.formatBytes(preloadState.bytesDone)),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }
            }

            item {
                Text(
                    stringResource(R.string.mf_offline_folders),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            if (pinnedFolders.isEmpty()) {
                item {
                    ElevatedCard(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(
                                stringResource(R.string.mf_offline_folders_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            } else {
                items(pinnedFolders, key = { "${it.nodeId}::${it.path}" }) { folder ->
                    ElevatedCard(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.elevatedCardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Rounded.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(folder.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    stringResource(
                                        R.string.mf_folder_meta_fmt,
                                        folder.nodeAlias,
                                        "${folder.itemCount} ${stringResource(if (folder.itemCount == 1) R.string.mf_item_singular else R.string.mf_item_plural)}",
                                        FormatUtils.formatBytes(folder.sizeBytes),
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { onRefreshFolder(folder) }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_sync_item, folder.label))
                            }
                            IconButton(onClick = { onUnpinFolder(folder) }) {
                                Icon(Icons.Rounded.BookmarkRemove, contentDescription = stringResource(R.string.mf_unpin_item, folder.label))
                            }
                        }
                    }
                }
            }

            if (shortcuts.isNotEmpty()) {
                val localSc = shortcuts.filter { it.nodeId == "local" }
                val remoteSc = shortcuts.filter { it.nodeId != "local" }
                item {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.mf_folder_shortcuts),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (localSc.isNotEmpty()) {
                    item {
                        Text(stringResource(R.string.mf_on_this_device), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(localSc, key = { it.id }) { sc ->
                        OfflineShortcutCard(sc, isRemote = false, onOpen = { onOpenShortcut(sc) }, onRemove = { onRemoveShortcut(sc.id) })
                    }
                }
                if (remoteSc.isNotEmpty()) {
                    item {
                        Text(stringResource(R.string.mf_remote_devices), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(remoteSc, key = { it.id }) { sc ->
                        OfflineShortcutCard(sc, isRemote = true, onOpen = { onOpenShortcut(sc) }, onRemove = { onRemoveShortcut(sc.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineShortcutCard(
    sc: PinnedShortcut,
    isRemote: Boolean,
    onOpen: () -> Unit,
    onRemove: () -> Unit,
) {
    ElevatedCard(
        onClick = onOpen,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (isRemote) Icons.Rounded.Hub else Icons.Rounded.Smartphone,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(sc.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                val internalLabel = stringResource(R.string.mf_internal_storage)
                Text(
                    (if (isRemote) "${sc.nodeAlias} · " else "") + FormatUtils.formatDisplayPath(sc.path, internalLabel = internalLabel),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(Icons.Rounded.BookmarkRemove, contentDescription = stringResource(R.string.mf_remove_shortcut_simple), modifier = Modifier.size(18.dp))
            }
        }
    }
}
