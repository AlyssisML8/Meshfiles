package com.alyssis.meshfiles.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Environment
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Check
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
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
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.VpnKey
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
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Warning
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
import androidx.compose.material3.LinearProgressIndicator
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
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HighlightRange
import com.alyssis.meshfiles.data.contracts.IndexProgressUi
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.ui.theme.StatusOffline
import com.alyssis.meshfiles.ui.theme.StatusOnline
import com.alyssis.meshfiles.ui.util.FormatUtils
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
            label = stringResource(R.string.mf_local),
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = modifier,
        )
        node.isOnline -> StatusPill(
            label = node.latencyMs?.let { "$it ms" } ?: stringResource(R.string.mf_online),
            containerColor = StatusOnline.copy(alpha = 0.16f),
            contentColor = StatusOnline,
            modifier = modifier,
        )
        else -> StatusPill(
            label = stringResource(R.string.mf_offline),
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

private data class FileBadgeSpec(
    val bg: Color,
    val fg: Color,
    val icon: ImageVector? = null,
    val monogram: String? = null,
)

private fun fileBadgeSpec(item: FileItem): FileBadgeSpec {
    val lower = item.name.lowercase()
    val ext = lower.substringAfterLast('.', "")
    return when {
        // Explicit high-recognition names first
        lower == "dockerfile" || lower.endsWith(".dockerfile") ->
            FileBadgeSpec(Color(0xFF0DB7ED), Color.White, monogram = "DK")
        lower == "makefile" || lower == "cmakelists.txt" ->
            FileBadgeSpec(Color(0xFF475569), Color.White, icon = Icons.Rounded.Terminal)
        lower == ".gitignore" || lower == ".env" ->
            FileBadgeSpec(Color(0xFF334155), Color(0xFFF8FAFC), monogram = ext.uppercase().ifEmpty { "CFG" })

        // Category & extension specs (bold brand-color monograms OR crisp centered icons)
        item.category == MediaCategory.Images ->
            FileBadgeSpec(Color(0xFF0D9488).copy(alpha = 0.16f), Color(0xFF0F766E), icon = Icons.Rounded.Image)
        item.category == MediaCategory.Videos ->
            FileBadgeSpec(Color(0xFFE11D48).copy(alpha = 0.16f), Color(0xFFBE123C), icon = Icons.Rounded.Movie)
        item.category == MediaCategory.Audio ->
            FileBadgeSpec(Color(0xFF9333EA), Color.White, icon = Icons.Rounded.MusicNote)
        item.category == MediaCategory.Apks ->
            FileBadgeSpec(Color(0xFF16A34A), Color.White, icon = Icons.Rounded.Android)
        item.category == MediaCategory.Archives ->
            FileBadgeSpec(Color(0xFFD97706), Color.White, icon = Icons.Rounded.FolderZip)

        item.category == MediaCategory.Code -> when (ext) {
            "js", "mjs", "cjs" -> FileBadgeSpec(Color(0xFFF7DF1E), Color(0xFF18181B), monogram = "JS")
            "jsx" -> FileBadgeSpec(Color(0xFF0891B2), Color.White, monogram = "JSX")
            "ts" -> FileBadgeSpec(Color(0xFF3178C6), Color.White, monogram = "TS")
            "tsx" -> FileBadgeSpec(Color(0xFF2563EB), Color.White, monogram = "TSX")
            "py" -> FileBadgeSpec(Color(0xFF3776AB), Color(0xFFFFD43B), monogram = "PY")
            "kt", "kts" -> FileBadgeSpec(Color(0xFF7F52FF), Color.White, monogram = "KT")
            "rs" -> FileBadgeSpec(Color(0xFFCE422B), Color.White, monogram = "RS")
            "java" -> FileBadgeSpec(Color(0xFFEA580C), Color.White, monogram = "JV")
            "go" -> FileBadgeSpec(Color(0xFF00ADD8), Color.White, monogram = "GO")
            "c" -> FileBadgeSpec(Color(0xFF00599C), Color.White, monogram = "C")
            "cpp", "cc", "cxx" -> FileBadgeSpec(Color(0xFF004482), Color.White, monogram = "C++")
            "h", "hpp" -> FileBadgeSpec(Color(0xFF6366F1), Color.White, monogram = ".H")
            "cs" -> FileBadgeSpec(Color(0xFF6D28D9), Color.White, monogram = "C#")
            "rb" -> FileBadgeSpec(Color(0xFFCC342D), Color.White, monogram = "RB")
            "php" -> FileBadgeSpec(Color(0xFF777BB4), Color.White, monogram = "PHP")
            "swift" -> FileBadgeSpec(Color(0xFFF05138), Color.White, monogram = "SW")
            "dart" -> FileBadgeSpec(Color(0xFF0175C2), Color.White, monogram = "DT")
            "html", "htm" -> FileBadgeSpec(Color(0xFFE34F26), Color.White, monogram = "HTML")
            "css", "scss", "sass", "less" -> FileBadgeSpec(Color(0xFF264DE4), Color.White, monogram = "CSS")
            "json" -> FileBadgeSpec(Color(0xFF1F2937), Color(0xFFFBBF24), monogram = "{ }")
            "xml", "svg" -> FileBadgeSpec(Color(0xFFEA580C), Color.White, icon = Icons.Rounded.Code)
            "yaml", "yml" -> FileBadgeSpec(Color(0xFFCB171E), Color.White, monogram = "YML")
            "toml" -> FileBadgeSpec(Color(0xFF7C3AED), Color.White, monogram = "TML")
            "ini", "conf", "properties", "env", "gradle" ->
                FileBadgeSpec(Color(0xFF475569), Color.White, monogram = ext.uppercase().take(3))
            "sql" -> FileBadgeSpec(Color(0xFF0D9488), Color.White, monogram = "SQL")
            "sh", "bash", "zsh", "fish", "ps1" ->
                FileBadgeSpec(Color(0xFF18181B), Color(0xFF4ADE80), icon = Icons.Rounded.Terminal)
            else -> FileBadgeSpec(Color(0xFF3949AB), Color.White, icon = Icons.Rounded.Code)
        }

        item.category == MediaCategory.Docs -> when (ext) {
            "pdf" -> FileBadgeSpec(Color(0xFFDC2626), Color.White, monogram = "PDF")
            "csv", "tsv" -> FileBadgeSpec(Color(0xFF15803D), Color.White, monogram = ext.uppercase())
            "xls", "xlsx", "ods" -> FileBadgeSpec(Color(0xFF16A34A), Color.White, icon = Icons.Rounded.TableChart)
            "ppt", "pptx", "odp" -> FileBadgeSpec(Color(0xFFEA580C), Color.White, icon = Icons.Rounded.Slideshow)
            "doc", "docx", "odt", "rtf" -> FileBadgeSpec(Color(0xFF2563EB), Color.White, monogram = "DOC")
            "md", "markdown" -> FileBadgeSpec(Color(0xFF1E293B), Color(0xFFE2E8F0), monogram = "MD")
            "epub", "mobi" -> FileBadgeSpec(Color(0xFFB45309), Color.White, icon = Icons.Rounded.MenuBook)
            "txt", "log", "rst", "org" -> FileBadgeSpec(Color(0xFF64748B), Color.White, monogram = ext.uppercase().take(3))
            else -> FileBadgeSpec(Color(0xFF2563EB), Color.White, icon = Icons.Rounded.Description)
        }

        else -> when (ext) {
            "ttf", "otf", "woff", "woff2" ->
                FileBadgeSpec(Color(0xFF78350F), Color.White, icon = Icons.Rounded.TextFields)
            "db", "sqlite", "sqlite3" ->
                FileBadgeSpec(Color(0xFF0F766E), Color.White, icon = Icons.Rounded.Storage)
            "pem", "crt", "cer", "key", "p12", "jks", "keystore" ->
                FileBadgeSpec(Color(0xFFB45309), Color.White, icon = Icons.Rounded.VpnKey)
            "so", "bin", "exe", "dll", "deb", "rpm", "img", "elf" ->
                FileBadgeSpec(Color(0xFF475569), Color.White, icon = Icons.Rounded.Memory)
            else -> FileBadgeSpec(
                Color(0xFF607D8B).copy(alpha = 0.16f),
                Color(0xFF455A64),
                icon = Icons.Rounded.InsertDriveFile,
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
            .background(spec.bg),
        contentAlignment = Alignment.Center,
    ) {
        when {
            spec.monogram != null -> {
                val len = spec.monogram.length
                val sizeSp = when {
                    compact && len >= 4 -> 9.sp
                    compact && len == 3 -> 10.sp
                    compact -> 12.sp
                    len >= 4 -> 10.sp
                    len == 3 -> 11.sp
                    else -> 14.sp
                }
                Text(
                    text = spec.monogram,
                    color = spec.fg,
                    fontSize = sizeSp,
                    lineHeight = sizeSp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            spec.icon != null -> {
                Icon(
                    imageVector = spec.icon,
                    contentDescription = null,
                    tint = spec.fg,
                    modifier = Modifier.size(if (compact) 22.dp else 26.dp),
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
            contentDescription = stringResource(R.string.mf_video_cd),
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
    excludedItems: List<FileItem> = emptyList(),
    selectedCount: Int = selectedItems.size,
    onClearSelection: () -> Unit,
    onSelectAll: () -> Unit,
    selectAllTestTag: String,
    onDelete: (() -> Unit)? = null,
    menuItems: @Composable (dismiss: () -> Unit) -> Unit = {},
) {
    val (effectiveItems, excludedBytes, excludedCount) = remember(selectedItems, excludedItems) {
        val selectedDirs = selectedItems.filter { it.isDirectory }
        val effective = selectedItems.filterNot { item ->
            selectedDirs.any { dir ->
                dir !== item &&
                    dir.nodeId == item.nodeId &&
                    item.path.startsWith("${dir.path}/")
            }
        }
        val activeDirs = effective.filter { it.isDirectory }
        val exDirs = excludedItems.filter { it.isDirectory }
        val effectiveExcluded = excludedItems.filter { ex ->
            activeDirs.any { dir -> dir.nodeId == ex.nodeId && ex.path.startsWith("${dir.path}/") } &&
                exDirs.none { ed -> ed !== ex && ed.nodeId == ex.nodeId && ex.path.startsWith("${ed.path}/") }
        }
        Triple(effective, effectiveExcluded.sumOf { it.sizeBytes }, effectiveExcluded.size)
    }
    val selectedFolders = effectiveItems.count { it.isDirectory }
    val selectedFiles = effectiveItems.size - selectedFolders
    val totalBytes = (effectiveItems.filter { it.sizeKnown }.sumOf { it.sizeBytes } - excludedBytes).coerceAtLeast(0L)
    val folderWord = stringResource(if (selectedFolders == 1) R.string.mf_folder_singular else R.string.mf_folder_plural)
    val fileWord = stringResource(if (selectedFiles == 1) R.string.mf_file_singular else R.string.mf_file_plural)
    val exSuffix = if (excludedCount > 0) stringResource(R.string.mf_excluded_count_suffix, excludedCount) else ""
    val subtitle = when {
        selectedFolders > 0 && selectedFiles > 0 ->
            "${FormatUtils.formatBytes(totalBytes)} · $selectedFiles $fileWord, $selectedFolders $folderWord$exSuffix"
        selectedFolders > 0 && (totalBytes > 0L || excludedBytes > 0L) ->
            "${FormatUtils.formatBytes(totalBytes)} · $selectedFolders $folderWord$exSuffix"
        selectedFolders > 0 ->
            "$selectedFolders $folderWord$exSuffix"
        else ->
            FormatUtils.formatBytes(totalBytes)
    }
    var menuOpen by remember { mutableStateOf(false) }

    TopAppBar(
        navigationIcon = {
            IconButton(onClick = onClearSelection) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.mf_cancel_selection))
            }
        },
        title = {
            Column {
                Text(stringResource(R.string.mf_selected_count, selectedCount), maxLines = 1, overflow = TextOverflow.Ellipsis)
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
                Icon(Icons.Rounded.SelectAll, contentDescription = stringResource(R.string.mf_select_all))
            }
            if (onDelete != null) {
                IconButton(onClick = onDelete) {
                    Icon(Icons.Rounded.Delete, contentDescription = stringResource(R.string.mf_delete_selected))
                }
            }
            Box {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = stringResource(R.string.mf_more_actions))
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var alias by remember { mutableStateOf(initial.alias) }
    var address by remember { mutableStateOf(initial.address) }
    var portStr by remember { mutableStateOf(initial.port.toString()) }
    var token by remember { mutableStateOf(initial.authToken) }
    var isRooted by remember { mutableStateOf(initial.isRooted) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<String?>(null) }

    var testOk by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_edit_peer)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    label = { Text(stringResource(R.string.mf_device_alias)) },
                    placeholder = { Text("other-phone") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_alias_input"),
                )
                OutlinedTextField(
                    value = portStr,
                    onValueChange = { portStr = it.filter(Char::isDigit).take(5) },
                    label = { Text(stringResource(R.string.mf_port)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.trim() },
                    label = { Text(stringResource(R.string.mf_magicdns_or_ip)) },
                    placeholder = { Text("100.x.y.z / other-phone.tail1234.ts.net") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_address_input"),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    label = { Text(stringResource(R.string.mf_shared_auth_token)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("peer_token_input"),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(stringResource(R.string.mf_rooted_magisk_daemon), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = isRooted, onCheckedChange = { isRooted = it })
                }
                OutlinedButton(
                    onClick = {
                        val port = portStr.toIntOrNull() ?: 8440
                        testing = true
                        testResult = null
                        testOk = false
                        scope.launch {
                            val res = onTest(address, port, token)
                            testing = false
                            testResult = res.fold(
                                onSuccess = { live ->
                                    testOk = true
                                    if (alias.isBlank()) alias = live.alias
                                    context.getString(R.string.mf_connected_stats, live.latencyMs ?: 0, live.indexCount)
                                },
                                onFailure = { err ->
                                    context.getString(R.string.mf_failed_fmt, err.message.orEmpty())
                                },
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
                    Text(stringResource(R.string.mf_test_connection))
                }
                testResult?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (testOk) StatusOnline else MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            Row {
                if (onDelete != null && !initial.isLocal) {
                    TextButton(onClick = { onDelete(initial.id); onDismiss() }) {
                        Text(stringResource(R.string.mf_remove), color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) }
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
                            isOnline = testOk || initial.isOnline,
                        )
                    )
                    onDismiss()
                },
                enabled = address.isNotBlank(),
                modifier = Modifier.testTag("peer_save_button"),
            ) {
                Text(stringResource(R.string.mf_save))
            }
        },
    )
}

private fun resolveRealLocalPath(rawPath: String, rootPaths: Map<String, String>): String {
    val clean = rawPath.trim('/')
    if (clean.isEmpty()) return "/"
    val segs = clean.split('/')
    val first = segs[0]
    val rest = segs.drop(1).joinToString("/")
    val base = when {
        first == "root" -> "/"
        rootPaths.containsKey(first) -> rootPaths[first]!!.trimEnd('/')
        first == "internal" -> Environment.getExternalStorageDirectory()?.absolutePath?.trimEnd('/')
            ?: "/storage/emulated/0"
        else -> return rawPath
    }
    return if (base == "/") {
        if (rest.isEmpty()) "/" else "/$rest"
    } else {
        if (rest.isEmpty()) base else "$base/$rest"
    }
}

@Composable
fun FileInfoDialog(
    item: FileItem,
    onDismiss: () -> Unit,
    rootPaths: Map<String, String> = emptyMap(),
    rootLabels: Map<String, String> = emptyMap(),
) {
    val context = LocalContext.current
    val internalLabel = stringResource(R.string.mf_internal_storage)
    val rootStorageLabel = "${stringResource(R.string.mf_root_storage)} (/)"
    val realPath = remember(item.isLocal, item.path, item.absoluteLocalPath, rootPaths, internalLabel) {
        if (item.isLocal) {
            item.absoluteLocalPath
                ?.takeIf { it.isNotBlank() && !it.contains("/root_cache/") }
                ?: resolveRealLocalPath(item.path, rootPaths)
        } else {
            FormatUtils.formatDisplayPath(item.path, rootLabels, internalLabel)
        }
    }
    val displayPath = realPath
    val copyTarget = realPath
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800L)
            copied = false
        }
    }

    val thisDeviceLabel = stringResource(R.string.mf_this_device)
    val rootId = remember(item.path) { item.path.trim('/').substringBefore('/') }
    val storageVolumeLabel = when {
        !item.isLocal -> null
        rootId == "root" -> rootStorageLabel
        rootId == "internal" -> internalLabel
        rootId.isNotEmpty() -> rootLabels[rootId] ?: rootId
        else -> null
    }
    val deviceValue = when {
        !item.isLocal -> item.nodeAlias
        storageVolumeLabel != null -> "$thisDeviceLabel · $storageVolumeLabel"
        else -> thisDeviceLabel
    }
    val typeValue = if (item.isDirectory) stringResource(R.string.mf_folder_word) else item.mimeType
    val sizeValue = if (item.isDirectory) {
        item.childCount?.let { count ->
            val word = stringResource(if (count == 1) R.string.mf_item_singular else R.string.mf_item_plural)
            "$count $word"
        } ?: stringResource(R.string.mf_folder_word)
    } else {
        FormatUtils.formatBytesDetailed(item.sizeBytes)
    }
    val modifiedValue = remember(item.modifiedEpochMs) { FormatUtils.formatDateTime(item.modifiedEpochMs) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (item.isDirectory) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.size(44.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(24.dp),
                            )
                        }
                    }
                } else {
                    FileTypeBadge(item = item, modifier = Modifier.size(44.dp))
                }
                SelectionContainer(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
        text = {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        InfoRow(stringResource(R.string.mf_info_device), deviceValue)
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        InfoRow(stringResource(R.string.mf_info_path), displayPath)
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        InfoRow(stringResource(R.string.mf_info_type), typeValue)
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        InfoRow(stringResource(R.string.mf_info_size), sizeValue)
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                            modifier = Modifier.padding(horizontal = 14.dp),
                        )
                        InfoRow(stringResource(R.string.mf_info_modified), modifiedValue)
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val cm = context.getSystemService(ClipboardManager::class.java)
                    cm?.setPrimaryClip(ClipData.newPlainText("path", copyTarget))
                    copied = true
                },
            ) {
                Icon(
                    imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(if (copied) R.string.mf_copied else R.string.mf_copy_path))
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.mf_close))
            }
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
    extraContent: (@Composable () -> Unit)? = null,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var currentPath by remember(node.id, initialPath) { mutableStateOf(initialPath.trim('/')) }
    var folders by remember { mutableStateOf<List<FileItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var newFolderOpen by remember { mutableStateOf(false) }
    val internalLabel = stringResource(R.string.mf_internal_storage)
    val nodeDisplayName = if (node.isLocal) stringResource(R.string.mf_this_device) else node.alias
    val loadErrFallback = stringResource(R.string.mf_unable_load_folders)
    val errFallbackCreate = stringResource(R.string.mf_create_folder_failed)

    LaunchedEffect(node.id, currentPath, refreshTick) {
        loading = true
        error = null
        onListFolders(node, currentPath)
            .onSuccess { folders = it }
            .onFailure {
                folders = emptyList()
                error = it.message ?: loadErrFallback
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
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_up))
                    }
                    Text(
                        text = if (currentPath.isEmpty()) nodeDisplayName else {
                            val disp = FormatUtils.formatDisplayPath(currentPath, internalLabel = internalLabel)
                            if (disp.startsWith("/")) "$nodeDisplayName $disp" else "$nodeDisplayName / $disp"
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
                            Icon(Icons.Rounded.CreateNewFolder, contentDescription = stringResource(R.string.mf_new_folder))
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
                            text = stringResource(R.string.mf_no_subfolders),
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
                if (extraContent != null) {
                    HorizontalDivider()
                    extraContent()
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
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
            title = stringResource(R.string.mf_new_folder),
            initial = "",
            label = stringResource(R.string.mf_folder_name),
            confirmText = stringResource(R.string.mf_create),
            onDismiss = { newFolderOpen = false },
            onConfirm = { folderName ->
                newFolderOpen = false
                onCreateFolder(node, currentPath, folderName) { res ->
                    res.onSuccess { created ->
                        currentPath = created.path
                        refreshTick++
                    }.onFailure { err ->
                        error = err.message ?: run { errFallbackCreate }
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
    canTrash: Boolean = false,
    onDeletePermanently: (() -> Unit)? = null,
) {
    val itemWord = stringResource(if (count == 1) R.string.mf_item_singular else R.string.mf_item_plural)
    val offerTrash = canTrash && onDeletePermanently != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(if (offerTrash) R.string.mf_trash_confirm_title else R.string.mf_delete_perm_confirm_title, count, itemWord),
            )
        },
        text = {
            Text(
                stringResource(when { offerTrash -> R.string.mf_trash_confirm_body; count == 1 -> R.string.mf_delete_perm_confirm_body_one; else -> R.string.mf_delete_perm_confirm_body_many }),
            )
        },
        dismissButton = {
            Row {
                if (offerTrash) {
                    TextButton(onClick = onDeletePermanently!!) {
                        Text(stringResource(R.string.mf_delete_permanently), color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) }
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = if (offerTrash) {
                    ButtonDefaults.buttonColors()
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                },
                modifier = Modifier.testTag("confirm_delete_button"),
            ) {
                Text(stringResource(if (offerTrash) R.string.mf_move_to_trash else R.string.mf_delete))
            }
        },
    )
}

@Composable
private fun InfoRow(label: String, value: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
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

@Composable
fun CompressZipDialog(
    defaultName: String,
    excludedCount: Int = 0,
    onDismiss: () -> Unit,
    onConfirm: (archiveName: String, excludeRegex: String?) -> Unit,
) {
    var archiveName by remember { mutableStateOf(defaultName) }
    var excludeRegex by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_compress_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = archiveName,
                    onValueChange = { archiveName = it },
                    label = { Text(stringResource(R.string.mf_archive_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = excludeRegex,
                    onValueChange = { excludeRegex = it },
                    label = { Text(stringResource(R.string.mf_compress_exclude_regex)) },
                    placeholder = { Text("\\.(tmp|log)$") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (excludedCount > 0) {
                    Text(
                        text = stringResource(R.string.mf_compress_excluded_hint, excludedCount, stringResource(if (excludedCount == 1) R.string.mf_item_singular else R.string.mf_item_plural)),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
        confirmButton = {
            Button(
                onClick = {
                    onConfirm(
                        archiveName.trim(),
                        excludeRegex.trim().takeIf { it.isNotEmpty() },
                    )
                },
                enabled = archiveName.trim().isNotEmpty(),
            ) {
                Text(stringResource(R.string.mf_compress))
            }
        },
    )
}


@Composable
fun IndexProgressBanner(
    progress: IndexProgressUi,
    onReindex: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!progress.building && progress.lastError == null && !progress.truncated) return
    val isError = progress.lastError != null
    val container = when {
        isError -> MaterialTheme.colorScheme.errorContainer
        progress.truncated -> MaterialTheme.colorScheme.tertiaryContainer
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val content = when {
        isError -> MaterialTheme.colorScheme.onErrorContainer
        progress.truncated -> MaterialTheme.colorScheme.onTertiaryContainer
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = container,
        modifier = modifier.fillMaxWidth().testTag("index_progress_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = if (isError || progress.truncated) Icons.Rounded.Warning else Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(18.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            progress.building -> stringResource(R.string.mf_index_building)
                            isError -> stringResource(R.string.mf_index_error, progress.lastError.orEmpty())
                            else -> stringResource(R.string.mf_index_truncated, progress.indexCount)
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = content,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (progress.building) {
                        val elapsed = FormatUtils.formatUptime(progress.elapsedMs / 1000L)
                        Text(
                            text = stringResource(
                                if (progress.elapsedMs >= 1000L) R.string.mf_index_progress_meta_time else R.string.mf_index_progress_meta,
                                progress.entriesFound,
                                progress.dirsScanned,
                                elapsed,
                            ),
                            style = MaterialTheme.typography.labelSmall,
                            color = content.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!progress.building) {
                    TextButton(onClick = onReindex) {
                        Text(stringResource(R.string.mf_reindex), color = content)
                    }
                }
            }
            if (progress.building) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)),
                )
            }
        }
    }
}
