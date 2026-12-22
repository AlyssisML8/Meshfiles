package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.contracts.FileItem
import com.example.data.contracts.HighlightRange
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.ui.theme.StatusOffline
import com.example.ui.theme.StatusOnline
import com.example.ui.util.FormatUtils
import kotlinx.coroutines.launch

@Composable
fun StatusPill(
    label: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = containerColor,
        contentColor = contentColor,
        shape = RoundedCornerShape(50),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

@Composable
fun NodeStatusPill(node: MeshNode, modifier: Modifier = Modifier) {
    when {
        node.isLocal -> StatusPill(
            label = "Local",
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = modifier,
        )
        node.isOnline -> StatusPill(
            label = node.latencyMs?.let { "$it ms" } ?: "Online",
            containerColor = StatusOnline.copy(alpha = 0.16f),
            contentColor = StatusOnline,
            modifier = modifier,
        )
        else -> StatusPill(
            label = "Offline",
            containerColor = StatusOffline.copy(alpha = 0.14f),
            contentColor = StatusOffline,
            modifier = modifier,
        )
    }
}

fun categoryIcon(item: FileItem): ImageVector = when {
    item.isDirectory -> Icons.Rounded.Folder
    item.category == MediaCategory.Images -> Icons.Rounded.Image
    item.category == MediaCategory.Videos -> Icons.Rounded.Movie
    item.category == MediaCategory.Docs -> Icons.Rounded.Description
    item.category == MediaCategory.Archives -> Icons.Rounded.FolderZip
    item.category == MediaCategory.Apks -> Icons.Rounded.Android
    else -> Icons.Rounded.InsertDriveFile
}

/**
 * Splits [name] at its last dot into stem and extension (dot included).
 * No usable extension (no dot, leading-dot dotfile, trailing dot) yields
 * the whole name as stem and an empty extension, so callers ellipsize it
 * as a single text exactly as before.
 */
fun splitStemAndExtension(name: String): Pair<String, String> {
    val dot = name.lastIndexOf('.')
    return if (dot > 0 && dot < name.length - 1) {
        name.substring(0, dot) to name.substring(dot)
    } else {
        name to ""
    }
}

@Composable
fun VideoPlayBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(Color.Black.copy(alpha = 0.55f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.PlayArrow,
            contentDescription = "Video",
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
fun HighlightedText(
    text: String,
    spans: List<HighlightRange>,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
) {
    val highlightBg = MaterialTheme.colorScheme.primaryContainer
    val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
    val annotated = remember(text, spans, highlightBg, highlightFg) {
        buildAnnotatedString {
            append(text)
            spans.forEach { range ->
                val s = range.start.coerceIn(0, text.length)
                val e = range.end.coerceIn(s, text.length)
                if (e > s) {
                    addStyle(
                        SpanStyle(
                            background = highlightBg,
                            color = highlightFg,
                            fontWeight = FontWeight.Bold,
                        ),
                        s,
                        e,
                    )
                }
            }
        }
    }
    Text(
        text = annotated,
        style = MaterialTheme.typography.bodyLarge,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
fun PeerEditorDialog(
    initial: MeshNode?,
    onDismiss: () -> Unit,
    onTest: suspend (String, Int, String) -> Result<MeshNode>,
    onSave: (MeshNode) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var alias by remember { mutableStateOf(initial?.alias ?: "") }
    var prefix by remember { mutableStateOf(initial?.prefix ?: "") }
    var address by remember { mutableStateOf(initial?.address ?: "") }
    var portStr by remember { mutableStateOf((initial?.port ?: 8440).toString()) }
    var token by remember { mutableStateOf(initial?.authToken ?: "") }
    var isRooted by remember { mutableStateOf(initial?.isRooted ?: false) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Add Tailscale peer" else "Edit peer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text("Device alias") },
                    placeholder = { Text("other-phone") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_alias_input"),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = prefix,
                        onValueChange = { prefix = it.take(6).lowercase() },
                        label = { Text("Prefix") },
                        placeholder = { Text("oth") },
                        singleLine = true,
                        modifier = Modifier.weight(0.35f),
                    )
                    OutlinedTextField(
                        value = portStr,
                        onValueChange = { portStr = it.filter(Char::isDigit).take(5) },
                        label = { Text("Port") },
                        singleLine = true,
                        modifier = Modifier.weight(0.65f),
                    )
                }
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.trim() },
                    label = { Text("MagicDNS or Tailscale IP") },
                    placeholder = { Text("100.x.y.z or other-phone.tail1234.ts.net") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_address_input"),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    label = { Text("Shared auth token") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_token_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Rooted Magisk daemon", style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = isRooted, onCheckedChange = { isRooted = it })
                }
                OutlinedButton(
                    onClick = {
                        val port = portStr.toIntOrNull() ?: 8440
                        testing = true
                        testResult = null
                        scope.launch {
                            val res = onTest(address, port, token)
                            testing = false
                            testResult = res.fold(
                                onSuccess = { live ->
                                    if (alias.isBlank()) alias = live.alias
                                    "Connected · ${live.latencyMs ?: 0} ms · ${live.indexCount} indexed"
                                },
                                onFailure = { err -> "Failed: ${err.message}" },
                            )
                        }
                    },
                    enabled = address.isNotBlank() && !testing,
                    modifier = Modifier.fillMaxWidth().testTag("peer_test_button"),
                ) {
                    if (testing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Test pairing")
                }
                testResult?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (msg.startsWith("Connected")) StatusOnline else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            Row {
                if (initial != null && onDelete != null && !initial.isLocal) {
                    TextButton(onClick = { onDelete(initial.id); onDismiss() }) {
                        Text("Remove", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val port = portStr.toIntOrNull() ?: 8440
                    val cleanAlias = alias.trim().ifBlank { address.substringBefore('.') }
                    val cleanPrefix = prefix.trim().ifBlank { cleanAlias.take(3).lowercase() }
                    onSave(
                        MeshNode(
                            id = initial?.id ?: "peer_${System.currentTimeMillis()}",
                            alias = cleanAlias,
                            prefix = cleanPrefix,
                            address = address.trim(),
                            port = port,
                            authToken = token.trim(),
                            isLocal = false,
                            isRooted = isRooted,
                            isOnline = testResult?.startsWith("Connected") == true ||
                                (initial?.isOnline == true),
                        )
                    )
                    onDismiss()
                },
                enabled = address.isNotBlank(),
                modifier = Modifier.testTag("peer_save_button"),
            ) {
                Text("Save")
            }
        },
    )
}

@Composable
fun FileInfoDialog(item: FileItem, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InfoRow("Device", if (item.isLocal) "${item.nodeAlias} (Local)" else item.nodeAlias)
                InfoRow("Path", item.path)
                InfoRow("Type", if (item.isDirectory) "Folder" else item.mimeType)
                InfoRow(
                    "Size",
                    if (item.isDirectory) item.childCount?.let { FormatUtils.plural(it, "item") } ?: "Folder"
                    else FormatUtils.formatBytes(item.sizeBytes),
                )
                InfoRow("Modified", FormatUtils.formatDate(item.modifiedEpochMs))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(68.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
    }
}
