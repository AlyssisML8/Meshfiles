package com.alyssis.meshfiles.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.RestoreFromTrash
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import com.alyssis.meshfiles.data.contracts.TrashItem
import com.alyssis.meshfiles.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TrashScreen(
    items: List<TrashItem>,
    selectedKeys: Set<String>,
    rootLabels: Map<String, String>,
    onClose: () -> Unit,
    onToggleSelect: (TrashItem) -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreItems: (List<TrashItem>) -> Unit,
    onDeletePermanently: (List<TrashItem>) -> Unit,
    onEmptyTrash: () -> Unit,
) {
    val isSelecting = selectedKeys.isNotEmpty()
    val selectedItems = remember(items, selectedKeys) {
        items.filter { it.key in selectedKeys }
    }
    val totalSize = remember(items) { items.filter { !it.isDirectory }.sumOf { it.sizeBytes } }
    val internalLabel = stringResource(R.string.mf_internal_storage)

    var confirmEmpty by remember { mutableStateOf(false) }
    var confirmDeleteList by remember { mutableStateOf<List<TrashItem>?>(null) }

    BackHandler {
        if (isSelecting) onClearSelection() else onClose()
    }

    Scaffold(
        topBar = {
            if (isSelecting) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onClearSelection) {
                            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.mf_cancel_selection))
                        }
                    },
                    title = {
                        val selBytes = selectedItems.filter { !it.isDirectory }.sumOf { it.sizeBytes }
                        Column {
                            Text(stringResource(R.string.mf_selected_count, selectedItems.size), maxLines = 1)
                            if (selBytes > 0L) {
                                Text(
                                    FormatUtils.formatBytes(selBytes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onSelectAll) {
                            Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.mf_select_all))
                        }
                        IconButton(onClick = { onRestoreItems(selectedItems) }) {
                            Icon(Icons.Rounded.RestoreFromTrash, contentDescription = stringResource(R.string.mf_restore))
                        }
                        IconButton(onClick = { confirmDeleteList = selectedItems }) {
                            Icon(
                                Icons.Rounded.DeleteForever,
                                contentDescription = stringResource(R.string.mf_delete_permanently),
                                tint = MaterialTheme.colorScheme.error,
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
                            Text(stringResource(R.string.mf_trash), fontWeight = FontWeight.Bold)
                            val sub = when {
                                items.isEmpty() -> stringResource(R.string.mf_empty)
                                totalSize > 0L -> "${FormatUtils.plural(items.size, "item")} · ${FormatUtils.formatBytes(totalSize)}"
                                else -> FormatUtils.plural(items.size, "item")
                            }
                            Text(
                                sub,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    actions = {
                        if (items.isNotEmpty()) {
                            TextButton(onClick = { confirmEmpty = true }) {
                                Text(stringResource(R.string.mf_empty_action), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    },
                )
            }
        },
    ) { innerPadding ->
        if (items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(30.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    stringResource(R.string.mf_trash_empty_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.mf_trash_empty_body),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(bottom = 24.dp),
            ) {
                items(items, key = { it.key }) { item ->
                    val selected = item.key in selectedKeys
                    var menuOpen by remember { mutableStateOf(false) }
                    val bg = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    } else {
                        MaterialTheme.colorScheme.surface
                    }
                    Surface(
                        color = bg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (isSelecting) onToggleSelect(item) else menuOpen = true
                                },
                                onLongClick = { onToggleSelect(item) },
                            ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                                when {
                                    selected -> Icon(
                                        Icons.Rounded.CheckCircle,
                                        contentDescription = stringResource(R.string.mf_selected),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp),
                                    )
                                    item.isDirectory -> Icon(
                                        Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(30.dp),
                                    )
                                    else -> FileTypeBadge(
                                        item = FileItem(
                                            nodeId = "local",
                                            nodeAlias = "This device",
                                            name = item.name,
                                            path = item.trashPath,
                                            isDirectory = false,
                                            sizeBytes = item.sizeBytes,
                                            modifiedEpochMs = item.modifiedEpochMs,
                                            mimeType = item.mimeType,
                                            category = item.category,
                                            isHidden = false,
                                            isLocal = true,
                                        ),
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val origDisplay = FormatUtils.formatDisplayPath(
                                    item.originalParentPath,
                                    rootLabels,
                                    internalLabel,
                                )
                                val sizePart = if (item.isDirectory) stringResource(R.string.mf_folder_word) else FormatUtils.formatBytes(item.sizeBytes)
                                Text(
                                    text = stringResource(R.string.mf_deleted_meta_fmt, sizePart, FormatUtils.formatDateOrTime(item.deletedAtEpochMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                                if (origDisplay.isNotEmpty()) {
                                    Text(
                                        text = origDisplay,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (!isSelecting) {
                                Box {
                                    IconButton(onClick = { menuOpen = true }) {
                                        Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.mf_more_actions))
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.mf_restore)) },
                                            leadingIcon = { Icon(Icons.Rounded.RestoreFromTrash, contentDescription = null) },
                                            onClick = {
                                                menuOpen = false
                                                onRestoreItems(listOf(item))
                                            },
                                        )
                                        DropdownMenuItem(
                                            text = { Text(stringResource(R.string.mf_delete_permanently), color = MaterialTheme.colorScheme.error) },
                                            leadingIcon = {
                                                Icon(
                                                    Icons.Rounded.DeleteForever,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.error,
                                                )
                                            },
                                            onClick = {
                                                menuOpen = false
                                                confirmDeleteList = listOf(item)
                                            },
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

    confirmDeleteList?.let { targets ->
        ConfirmDeleteDialog(
            count = targets.size,
            canTrash = false,
            onDismiss = { confirmDeleteList = null },
            onConfirm = {
                confirmDeleteList = null
                onDeletePermanently(targets)
            },
        )
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text(stringResource(R.string.mf_empty_trash_title)) },
            text = {
                Text(
                    stringResource(R.string.mf_empty_trash_body, items.size, stringResource(if (items.size == 1) R.string.mf_item_singular else R.string.mf_item_plural)),
                )
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) {
                    Text(stringResource(R.string.mf_cancel))
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmEmpty = false
                        onEmptyTrash()
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(stringResource(R.string.mf_empty_trash_confirm))
                }
            },
        )
    }
}
