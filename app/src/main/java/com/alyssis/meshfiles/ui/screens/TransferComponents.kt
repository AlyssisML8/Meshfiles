package com.alyssis.meshfiles.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.contracts.ConflictPolicy
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.TransferConflict
import com.alyssis.meshfiles.data.contracts.TransferProgress
import com.alyssis.meshfiles.ui.util.FormatUtils

@Composable
fun TransferProgressBanner(
    progress: TransferProgress,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        tonalElevation = 6.dp,
        shadowElevation = 4.dp,
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = progress.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val detail = when {
                        progress.active && progress.bytesTotal > 0L ->
                            "${progress.itemsDone}/${progress.itemsTotal} · ${FormatUtils.formatBytes(progress.bytesDone)} / ${FormatUtils.formatBytes(progress.bytesTotal)}"
                        progress.active && progress.itemsTotal > 0 ->
                            "${progress.itemsDone}/${progress.itemsTotal} · ${progress.currentItem}"
                        progress.active ->
                            progress.currentItem
                        progress.cancelled ->
                            "Cancelled (${progress.succeeded} completed)"
                        progress.failed > 0 ->
                            "${progress.succeeded} done, ${progress.skipped} skipped, ${progress.failed} failed"
                        else ->
                            "${progress.succeeded} done" + if (progress.skipped > 0) ", ${progress.skipped} skipped" else ""
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (progress.active) {
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.mf_cancel)) }
                } else {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.mf_dismiss),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (progress.active) {
                if (progress.bytesTotal > 0L) {
                    LinearProgressIndicator(
                        progress = { (progress.bytesDone.toFloat() / progress.bytesTotal.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (progress.itemsTotal > 0) {
                    LinearProgressIndicator(
                        progress = { (progress.itemsDone.toFloat() / progress.itemsTotal.toFloat()).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
fun TransferConflictDialog(
    conflict: TransferConflict,
    onResolve: (ConflictPolicy, Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    var applyAll by remember(conflict) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.mf_file_exists_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    stringResource(R.string.mf_file_exists_body, conflict.itemName, conflict.destinationLabel),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (conflict.isBatch) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { applyAll = !applyAll },
                    ) {
                        Checkbox(checked = applyAll, onCheckedChange = { applyAll = it })
                        Text(stringResource(R.string.mf_apply_remaining), style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextButton(
                        onClick = { onResolve(ConflictPolicy.SKIP, applyAll) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.mf_skip)) }
                    TextButton(
                        onClick = { onResolve(ConflictPolicy.KEEP_BOTH, applyAll) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.mf_keep_both)) }
                    Button(
                        onClick = { onResolve(ConflictPolicy.REPLACE, applyAll) },
                        modifier = Modifier.weight(1f),
                    ) { Text(stringResource(R.string.mf_replace)) }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.mf_cancel_transfer)) }
        },
    )
}

@Composable
fun SendToDeviceDialog(
    title: String,
    nodes: List<MeshNode>,
    onSelectNode: (MeshNode) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (nodes.isEmpty()) {
                    Text(
                        stringResource(R.string.mf_no_online_devices),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    nodes.forEach { target ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onSelectNode(target) }
                                .padding(horizontal = 10.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            val icon = if (target.alias.contains("pc", ignoreCase = true) ||
                                target.alias.contains("laptop", ignoreCase = true)
                            ) Icons.Rounded.Computer else Icons.Rounded.Smartphone
                            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (target.isLocal) stringResource(R.string.mf_this_device) else target.alias,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    if (target.isLocal) stringResource(R.string.mf_internal_storage) else target.address,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) }
        },
    )
}
