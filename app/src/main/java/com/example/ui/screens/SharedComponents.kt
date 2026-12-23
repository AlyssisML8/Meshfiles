package com.example.ui.screens

import androidx.compose.ui.res.stringResource
import com.example.R
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    item.category == MediaCategory.Audio -> Icons.Rounded.MusicNote
    item.category == MediaCategory.Code -> Icons.Rounded.Code
    item.category == MediaCategory.Docs -> Icons.Rounded.Description
    item.category == MediaCategory.Archives -> Icons.Rounded.FolderZip
    item.category == MediaCategory.Apks -> Icons.Rounded.Android
    else -> Icons.Rounded.InsertDriveFile
}

private data class FileBadgeSpec(val icon: ImageVector, val badgeLabel: String?, val tint: Color)

private fun fileBadgeSpec(item: FileItem): FileBadgeSpec {
    val ext = item.name.substringAfterLast('.', "").lowercase()
    return when (item.category) {
        MediaCategory.Images -> FileBadgeSpec(Icons.Rounded.Image, ext.uppercase().take(4).ifEmpty { null }, Color(0xFF00897B))
        MediaCategory.Videos -> FileBadgeSpec(Icons.Rounded.Movie, ext.uppercase().take(4).ifEmpty { null }, Color(0xFFE53935))
        MediaCategory.Audio -> FileBadgeSpec(Icons.Rounded.MusicNote, ext.uppercase().take(4).ifEmpty { "AUD" }, Color(0xFF8E24AA))
        MediaCategory.Apks -> FileBadgeSpec(Icons.Rounded.Android, ext.uppercase().take(4).ifEmpty { "APK" }, Color(0xFF2E7D32))
        MediaCategory.Archives -> FileBadgeSpec(Icons.Rounded.FolderZip, ext.uppercase().take(4).ifEmpty { "ZIP" }, Color(0xFFD97706))
        MediaCategory.Code -> when (ext) {
            "sh", "bash", "zsh", "fish", "ps1" -> FileBadgeSpec(Icons.Rounded.Terminal, ext.uppercase(), Color(0xFF1B8A5A))
            "json", "yaml", "yml", "toml", "xml", "ini", "conf", "properties", "env" ->
                FileBadgeSpec(Icons.Rounded.DataObject, ext.uppercase().take(4), Color(0xFF00838F))
            "rs" -> FileBadgeSpec(Icons.Rounded.Code, "RS", Color(0xFFD84315))
            "kt", "kts" -> FileBadgeSpec(Icons.Rounded.Code, "KT", Color(0xFF6A1B9A))
            "py" -> FileBadgeSpec(Icons.Rounded.Code, "PY", Color(0xFF1565C0))
            "js", "jsx", "mjs", "cjs" -> FileBadgeSpec(Icons.Rounded.Code, ext.uppercase().take(3), Color(0xFFF59E0B))
            "ts", "tsx" -> FileBadgeSpec(Icons.Rounded.Code, ext.uppercase().take(3), Color(0xFF0284C7))
            else -> FileBadgeSpec(Icons.Rounded.Code, ext.uppercase().take(4).ifEmpty { "CODE" }, Color(0xFF3949AB))
        }
        MediaCategory.Docs -> when (ext) {
            "pdf" -> FileBadgeSpec(Icons.Rounded.PictureAsPdf, "PDF", Color(0xFFC62828))
            "csv", "tsv", "xls", "xlsx", "ods" -> FileBadgeSpec(Icons.Rounded.TableChart, ext.uppercase().take(4), Color(0xFF2E7D32))
            "ppt", "pptx", "odp" -> FileBadgeSpec(Icons.Rounded.Slideshow, ext.uppercase().take(4), Color(0xFFEF6C00))
            else -> FileBadgeSpec(Icons.Rounded.Description, ext.uppercase().take(4).ifEmpty { "DOC" }, Color(0xFF1E88E5))
        }
        MediaCategory.Other -> when (ext) {
            "ttf", "otf", "woff", "woff2" -> FileBadgeSpec(Icons.Rounded.FontDownload, ext.uppercase().take(4), Color(0xFF5D4037))
            "db", "sqlite", "sqlite3" -> FileBadgeSpec(Icons.Rounded.Storage, "DB", Color(0xFF00695C))
            "so", "bin", "exe", "dll", "deb", "rpm", "img" -> FileBadgeSpec(Icons.Rounded.Memory, ext.uppercase().take(4), Color(0xFF546E7A))
            else -> FileBadgeSpec(
                Icons.Rounded.InsertDriveFile,
                ext.takeIf { it.isNotEmpty() && it.length <= 4 && !item.name.startsWith('.') }?.uppercase(),
                Color(0xFF607D8B),
            )
        }
    }
}

@Composable
fun FileTypeBadge(item: FileItem, modifier: Modifier = Modifier, compact: Boolean = false) {
    val spec = remember(item.name, item.category) { fileBadgeSpec(item) }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(if (compact) 10.dp else 12.dp))
            .background(spec.tint.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = spec.icon,
            contentDescription = null,
            tint = spec.tint,
            modifier = Modifier
                .size(if (compact) 20.dp else 24.dp)
                .padding(bottom = if (spec.badgeLabel != null) 4.dp else 0.dp),
        )
        spec.badgeLabel?.let { label ->
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = spec.tint,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (compact) 2.dp else 3.dp),
            ) {
                Text(
                    text = label,
                    color = Color.White,
                    fontSize = if (compact) 7.sp else 8.sp,
                    lineHeight = if (compact) 8.sp else 9.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                )
            }
        }
    }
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

fun isExplorableArchiveName(name: String): Boolean {
    val lower = name.lowercase()
    return lower.endsWith(".zip") || lower.endsWith(".jar") || lower.endsWith(".cbz") ||
        lower.endsWith(".apk") || lower.endsWith(".xapk") || lower.endsWith(".apks")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionTopAppBar(
    selectedItems: List<FileItem>,
    selectedCount: Int = selectedItems.size,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    selectAllTestTag: String,
    onDelete: (() -> Unit)? = null,
    menuItems: @Composable (dismiss: () -> Unit) -> Unit = {},
) {
    val selectedFolders = selectedItems.count { it.isDirectory }
    val selectedFileBytes = selectedItems.filter { !it.isDirectory }.sumOf { it.sizeBytes }
    val subtitle = when {
        selectedFolders > 0 && selectedItems.size > selectedFolders ->
            "${FormatUtils.formatBytes(selectedFileBytes)} · ${FormatUtils.plural(selectedFolders, "folder")}"
        selectedFolders > 0 ->
            FormatUtils.plural(selectedFolders, "folder")
        else -> FormatUtils.formatBytes(selectedFileBytes)
    }
    var menuOpen by remember { mutableStateOf(false) }

    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClearSelection) {
                Icon(Icons.Rounded.Close, contentDescription = "Cancel selection")
            }
        },
        title = {
            Column {
                Text("$selectedCount selected", maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                onClick = onSelectAll,
                modifier = Modifier.testTag(selectAllTestTag),
            ) {
                Icon(Icons.Rounded.SelectAll, contentDescription = "Select all")
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = "Delete selected")
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "More actions")
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    menuItems { menuOpen = false }
                }
            }
        },
    )
}

@Composable
fun PeerEditorDialog(
    initial: MeshNode,
    onDismiss: () -> Unit,
    onTest: suspend (String, Int, String) -> Result<MeshNode>,
    onSave: (MeshNode) -> Unit,
    onDelete: ((String) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var alias by remember { mutableStateOf(initial.alias) }
    var address by remember { mutableStateOf(initial.address) }
    var portStr by remember { mutableStateOf(initial.port.toString()) }
    var token by remember { mutableStateOf(initial.authToken) }
    var isRooted by remember { mutableStateOf(initial.isRooted) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit peer") },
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
                OutlinedTextField(
                    value = portStr,
                    onValueChange = { portStr = it.filter(Char::isDigit).take(5) },
                    label = { Text("Port") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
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
                    Text("Test connection")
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
                if (onDelete != null && !initial.isLocal) {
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
                    onSave(
                        initial.copy(
                            alias = cleanAlias,
                            address = address.trim(),
                            port = port,
                            authToken = token.trim(),
                            isRooted = isRooted,
                            isOnline = testResult?.startsWith("Connected") == true || initial.isOnline,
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
                InfoRow(stringResource(R.string.mf_info_device), if (item.isLocal) "${item.nodeAlias} (Local)" else item.nodeAlias)
                InfoRow(stringResource(R.string.mf_info_path), FormatUtils.formatDisplayPath(item.path))
                InfoRow(stringResource(R.string.mf_info_type), if (item.isDirectory) "Folder" else item.mimeType)
                InfoRow(
                    stringResource(R.string.mf_info_size),
                    if (item.isDirectory) item.childCount?.let { FormatUtils.plural(it, "item") } ?: "Folder"
                    else FormatUtils.formatBytes(item.sizeBytes),
                )
                InfoRow(stringResource(R.string.mf_info_modified), FormatUtils.formatDate(item.modifiedEpochMs))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}

@Composable
fun FolderPickerDialog(
    title: String,
    confirmText: String,
    node: MeshNode,
    initialPath: String,
    onListFolders: suspend (MeshNode, String) -> Result<List<FileItem>>,
    onCreateFolder: ((MeshNode, String, String, (Result<FileItem>) -> Unit) -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var currentPath by remember(node.id, initialPath) { mutableStateOf(initialPath.trim('/')) }
    var folders by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var newFolderOpen by remember { mutableStateOf(false) }

    LaunchedEffect(node.id, currentPath, refreshTick) {
        loading = true
        error = null
        onListFolders(node, currentPath)
            .onSuccess { folders = it }
            .onFailure {
                folders = emptyList()
                error = it.message ?: "Unable to load folders"
            }
        loading = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = { currentPath = currentPath.substringBeforeLast('/', "") },
                        enabled = currentPath.isNotEmpty(),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Up")
                    }
                    Text(
                        text = if (currentPath.isEmpty()) node.alias else {
                            val disp = FormatUtils.formatDisplayPath(currentPath)
                            if (disp.startsWith("/")) "${node.alias} $disp" else "${node.alias} / $disp"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    if (onCreateFolder != null && currentPath.isNotEmpty() && !node.id.startsWith("demo_")) {
                        IconButton(
                            onClick = { newFolderOpen = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = "New folder")
                        }
                    }
                }
                HorizontalDivider()
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                ) {
                    when {
                        loading -> CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
                        error != null -> Text(
                            text = error.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.align(Alignment.Center),
                        )
                        folders.isEmpty() -> Text(
                            text = "No subfolders here",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.align(Alignment.Center),
                        )
                        else -> LazyColumn {
                            items(folders, key = { it.key }) { folder ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { currentPath = folder.path }
                                        .padding(horizontal = 4.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Folder,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Text(
                                        text = folder.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Icon(
                                        imageVector = Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            Button(
                onClick = { onConfirm(currentPath) },
                enabled = currentPath.isNotEmpty(),
                modifier = Modifier.testTag("folder_picker_confirm"),
            ) {
                Text(confirmText)
            }
        },
    )

    if (newFolderOpen && onCreateFolder != null) {
        TextInputDialog(
            title = "New folder",
            initial = "",
            label = "Folder name",
            confirmText = "Create",
            onDismiss = { newFolderOpen = false },
            onConfirm = { folderName ->
                newFolderOpen = false
                onCreateFolder(node, currentPath, folderName) { res ->
                    res.onSuccess { created ->
                        currentPath = created.path
                        refreshTick++
                    }.onFailure { err ->
                        error = err.message ?: "Failed to create folder"
                    }
                }
            },
        )
    }
}

@Composable
fun ConfirmDeleteDialog(
    count: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete ${FormatUtils.plural(count, "item")}?") },
        text = {
            Text(
                "This will permanently remove the selected ${if (count == 1) "item" else "items"} from storage.",
            )
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.testTag("confirm_delete_button"),
            ) {
                Text("Delete")
            }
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

@Composable
fun VerticalFastScrollbar(
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    val total = listState.layoutInfo.totalItemsCount
    val visible = listState.layoutInfo.visibleItemsInfo.size
    val first = listState.firstVisibleItemIndex
    val isScrolling = listState.isScrollInProgress
    val scope = rememberCoroutineScope()
    VerticalFastScrollbarCore(
        totalItems = total,
        visibleItems = visible,
        firstVisibleIndex = first,
        isScrolling = isScrolling,
        onScrubTo = { idx -> scope.launch { listState.scrollToItem(idx) } },
        modifier = modifier,
    )
}

@Composable
fun VerticalFastScrollbar(
    gridState: LazyGridState,
    modifier: Modifier = Modifier,
) {
    val total = gridState.layoutInfo.totalItemsCount
    val visible = gridState.layoutInfo.visibleItemsInfo.size
    val first = gridState.firstVisibleItemIndex
    val isScrolling = gridState.isScrollInProgress
    val scope = rememberCoroutineScope()
    VerticalFastScrollbarCore(
        totalItems = total,
        visibleItems = visible,
        firstVisibleIndex = first,
        isScrolling = isScrolling,
        onScrubTo = { idx -> scope.launch { gridState.scrollToItem(idx) } },
        modifier = modifier,
    )
}

@Composable
private fun VerticalFastScrollbarCore(
    totalItems: Int,
    visibleItems: Int,
    firstVisibleIndex: Int,
    isScrolling: Boolean,
    onScrubTo: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (totalItems <= visibleItems || visibleItems <= 0) return
    var isDragging by remember { mutableStateOf(false) }
    var visibleFlag by remember { mutableStateOf(false) }
    LaunchedEffect(isScrolling, isDragging, firstVisibleIndex) {
        if (isScrolling || isDragging) {
            visibleFlag = true
        } else {
            delay(1_200L)
            visibleFlag = false
        }
    }
    val alpha by animateFloatAsState(
        targetValue = if (visibleFlag) 1f else 0f,
        animationSpec = tween(durationMillis = if (visibleFlag) 120 else 320),
        label = "scrollbar_alpha",
    )
    val density = LocalDensity.current

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(24.dp)
            .padding(vertical = 8.dp)
            .alpha(alpha),
    ) {
        val trackHeightPx = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val minThumbPx = with(density) { 36.dp.toPx() }
        val fraction = (visibleItems.toFloat() / totalItems.toFloat()).coerceIn(0.05f, 1f)
        val thumbHeightPx = (trackHeightPx * fraction).coerceIn(minThumbPx, trackHeightPx)
        val scrollablePx = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
        val maxFirstIndex = (totalItems - visibleItems).coerceAtLeast(1)
        val progress = (firstVisibleIndex.toFloat() / maxFirstIndex.toFloat()).coerceIn(0f, 1f)
        val thumbOffsetY = (scrollablePx * progress).roundToInt()

        Box(
            modifier = Modifier
                .fillMaxHeight()
                .width(24.dp)
                .pointerInput(totalItems, visibleItems, scrollablePx) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            val targetFrac = ((offset.y - thumbHeightPx / 2f) / scrollablePx).coerceIn(0f, 1f)
                            onScrubTo((targetFrac * maxFirstIndex).roundToInt().coerceIn(0, totalItems - 1))
                        },
                        onDragEnd = { isDragging = false },
                        onDragCancel = { isDragging = false },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            val targetFrac = ((change.position.y - thumbHeightPx / 2f) / scrollablePx).coerceIn(0f, 1f)
                            onScrubTo((targetFrac * maxFirstIndex).roundToInt().coerceIn(0, totalItems - 1))
                        },
                    )
                },
            contentAlignment = Alignment.TopEnd,
        ) {
            Box(
                modifier = Modifier
                    .padding(end = 3.dp)
                    .offset { IntOffset(0, thumbOffsetY) }
                    .width(if (isDragging) 8.dp else 5.dp)
                    .height(with(density) { thumbHeightPx.toDp() })
                    .clip(RoundedCornerShape(50))
                    .background(
                        if (isDragging) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    ),
            )
        }
    }
}
