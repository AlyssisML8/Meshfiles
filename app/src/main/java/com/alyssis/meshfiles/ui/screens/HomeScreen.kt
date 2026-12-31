package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.SdStorage
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alyssis.meshfiles.data.contracts.CategoryStat
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.HomeCategory
import com.alyssis.meshfiles.data.contracts.IndexProgressUi
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.contracts.PinnedShortcut
import com.alyssis.meshfiles.data.rust.RemovableKind
import com.alyssis.meshfiles.data.rust.RemovableVolume
import com.alyssis.meshfiles.data.rust.StorageAccess
import com.alyssis.meshfiles.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    localNode: MeshNode?,
    remotePeerCount: Int,
    onlinePeerCount: Int,
    removableVolumes: List<RemovableVolume>,
    categoryStats: Map<HomeCategory, CategoryStat>,
    recentFiles: List<FileItem>,
    shortcuts: List<PinnedShortcut>,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveMediaUrl: (FileItem) -> String,
    onOpenSearchAll: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCategory: (HomeCategory) -> Unit,
    rootBrowsingEnabled: Boolean = false,
    onOpenInternalStorage: () -> Unit,
    onOpenRootStorage: () -> Unit = {},
    onOpenRemovableVolume: (RemovableVolume) -> Unit,
    onOpenOtherStorage: () -> Unit,
    trashCount: Int = 0,
    trashSizeBytes: Long = 0L,
    onOpenTrash: () -> Unit = {},
    onOpenDuplicates: () -> Unit = {},
    onOpenShortcut: (PinnedShortcut) -> Unit,
    onOpenRecentFile: (FileItem) -> Unit,
    indexProgress: IndexProgressUi = IndexProgressUi(),
    onReindexLocal: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var permissionRevision by remember { mutableIntStateOf(0) }
    val readPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { permissionRevision++ }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRevision++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val hasStorageAccess = remember(permissionRevision) { StorageAccess.isGranted(context) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("MeshFiles", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(
                        onClick = onOpenSearchAll,
                        modifier = Modifier.testTag("home_search_button"),
                    ) {
                        Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.mf_search_files))
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("home_settings_button"),
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.mf_settings))
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!hasStorageAccess) {
                item {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(
                                Icons.Rounded.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) stringResource(R.string.mf_all_files_needed)
                                    else stringResource(R.string.mf_storage_access_needed),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    stringResource(R.string.mf_storage_access_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                        val intent = Intent(
                                            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                            Uri.parse("package:${context.packageName}"),
                                        )
                                        runCatching { context.startActivity(intent) }
                                    } else {
                                        readPermissionLauncher.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
                                    }
                                },
                                modifier = Modifier.testTag("grant_storage_button"),
                            ) { Text(stringResource(R.string.mf_grant)) }
                        }
                    }
                }
            }

            if (indexProgress.building || indexProgress.lastError != null || indexProgress.truncated) {
                item {
                    IndexProgressBanner(
                        progress = indexProgress,
                        onReindex = onReindexLocal,
                    )
                }
            }

            // Compact Recent files strip (only shown when recent files exist)
            if (recentFiles.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.mf_recent),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(recentFiles, key = { it.key }) { item ->
                                val thumbUrl = when {
                                    item.category == MediaCategory.Images -> resolveThumbnailUrl(item)
                                    item.category == MediaCategory.Videos ||
                                        item.category == MediaCategory.Audio ||
                                        (item.isLocal && (item.name.endsWith(".pdf", ignoreCase = true) || item.name.endsWith(".apk", ignoreCase = true))) ->
                                        resolveMediaUrl(item)
                                    else -> ""
                                }
                                Column(
                                    modifier = Modifier
                                        .width(92.dp)
                                        .clickable { onOpenRecentFile(item) },
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    FileThumbnail(
                                        item = item,
                                        url = thumbUrl,
                                        headers = emptyMap(),
                                        modifier = Modifier
                                            .size(92.dp)
                                            .clip(RoundedCornerShape(14.dp)),
                                    )
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 2.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Categories (2x2 Google Files style)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.mf_categories),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CategoryTile(
                            title = stringResource(R.string.mf_images),
                            stat = categoryStats[HomeCategory.IMAGES],
                            icon = Icons.Rounded.Image,
                            accent = Color(0xFF00897B),
                            modifier = Modifier.weight(1f).testTag("home_cat_images"),
                            onClick = { onOpenCategory(HomeCategory.IMAGES) },
                        )
                        CategoryTile(
                            title = stringResource(R.string.mf_videos),
                            stat = categoryStats[HomeCategory.VIDEOS],
                            icon = Icons.Rounded.Movie,
                            accent = Color(0xFFE53935),
                            modifier = Modifier.weight(1f).testTag("home_cat_videos"),
                            onClick = { onOpenCategory(HomeCategory.VIDEOS) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CategoryTile(
                            title = stringResource(R.string.mf_audio),
                            stat = categoryStats[HomeCategory.AUDIO],
                            icon = Icons.Rounded.MusicNote,
                            accent = Color(0xFF8E24AA),
                            modifier = Modifier.weight(1f).testTag("home_cat_audio"),
                            onClick = { onOpenCategory(HomeCategory.AUDIO) },
                        )
                        CategoryTile(
                            title = stringResource(R.string.mf_apks),
                            stat = categoryStats[HomeCategory.APKS],
                            icon = Icons.Rounded.Android,
                            accent = Color(0xFF2E7D32),
                            modifier = Modifier.weight(1f).testTag("home_cat_apks"),
                            onClick = { onOpenCategory(HomeCategory.APKS) },
                        )
                    }
                }
            }

            // Storage devices
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        stringResource(R.string.mf_storage),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val used = localNode?.storageUsedBytes ?: 0L
                    val total = localNode?.storageTotalBytes ?: 0L
                    val ratio = if (total > 0L) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    if (rootBrowsingEnabled) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            ElevatedCard(
                                onClick = onOpenInternalStorage,
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.elevatedCardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .testTag("home_internal_storage"),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Rounded.Smartphone,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        stringResource(R.string.mf_internal_storage),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        if (total > 0L) {
                                            stringResource(
                                                R.string.mf_storage_used_short,
                                                FormatUtils.formatBytes(used),
                                                FormatUtils.formatBytes(total),
                                            )
                                        } else {
                                            stringResource(R.string.mf_tap_to_browse)
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (total > 0L) {
                                        LinearProgressIndicator(
                                            progress = { ratio },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(4.dp)),
                                        )
                                    }
                                }
                            }
                            ElevatedCard(
                                onClick = onOpenRootStorage,
                                shape = RoundedCornerShape(20.dp),
                                colors = CardDefaults.elevatedCardColors(
                                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                                    .testTag("home_root_storage"),
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(12.dp),
                                        color = MaterialTheme.colorScheme.tertiaryContainer,
                                        modifier = Modifier.size(38.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Rounded.AdminPanelSettings,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                    Text(
                                        "${stringResource(R.string.mf_root_storage)} (/)",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        stringResource(R.string.mf_system_files),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else {
                        ElevatedCard(
                            onClick = onOpenInternalStorage,
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth().testTag("home_internal_storage"),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(44.dp),
                                    ) {
                                        Icon(
                                            Icons.Rounded.Smartphone,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(10.dp),
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            stringResource(R.string.mf_internal_storage),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            if (total > 0L) {
                                                stringResource(
                                                    R.string.mf_storage_used_of,
                                                    FormatUtils.formatBytes(used),
                                                    FormatUtils.formatBytes(total),
                                                )
                                            } else {
                                                stringResource(R.string.mf_tap_to_browse)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(
                                        Icons.Rounded.ChevronRight,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (total > 0L) {
                                    LinearProgressIndicator(
                                        progress = { ratio },
                                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(4.dp)),
                                    )
                                }
                            }
                        }
                    }

                    val sideCards = buildList<@Composable (Modifier) -> Unit> {
                        removableVolumes.forEach { vol ->
                            add { mod ->
                                StorageMiniCard(
                                    title = vol.label,
                                    subtitle = if (vol.totalBytes > 0L) {
                                        "${FormatUtils.formatBytes(vol.usedBytes)} / ${FormatUtils.formatBytes(vol.totalBytes)}"
                                    } else {
                                        if (vol.kind == RemovableKind.USB_STORAGE) stringResource(R.string.mf_usb_drive) else stringResource(R.string.mf_sd_card)
                                    },
                                    icon = if (vol.kind == RemovableKind.USB_STORAGE) Icons.Rounded.Usb else Icons.Rounded.SdStorage,
                                    modifier = mod.testTag("home_vol_${vol.id}"),
                                    onClick = { onOpenRemovableVolume(vol) },
                                )
                            }
                        }
                        add { mod ->
                            StorageMiniCard(
                                title = stringResource(R.string.mf_other_storage),
                                subtitle = when {
                                    remotePeerCount == 0 -> stringResource(R.string.mf_paired_devices)
                                    onlinePeerCount > 0 -> stringResource(
                                        R.string.mf_peers_online_count,
                                        onlinePeerCount,
                                        remotePeerCount,
                                    )
                                    else -> stringResource(R.string.mf_peers_paired_offline, remotePeerCount)
                                },
                                icon = Icons.Rounded.Hub,
                                modifier = mod.testTag("home_other_storage"),
                                onClick = onOpenOtherStorage,
                            )
                        }
                        add { mod ->
                            StorageMiniCard(
                                title = stringResource(R.string.mf_trash),
                                subtitle = when {
                                    trashCount == 0 -> stringResource(R.string.mf_empty)
                                    trashSizeBytes > 0L -> "${FormatUtils.formatBytes(trashSizeBytes)} · $trashCount"
                                    else -> FormatUtils.plural(trashCount, "item")
                                },
                                icon = Icons.Rounded.DeleteOutline,
                                modifier = mod.testTag("home_trash"),
                                onClick = onOpenTrash,
                            )
                        }
                        add { mod ->
                            StorageMiniCard(
                                title = stringResource(R.string.mf_duplicates),
                                subtitle = stringResource(R.string.mf_duplicates_sub),
                                icon = Icons.Rounded.FileCopy,
                                modifier = mod.testTag("home_duplicates"),
                                onClick = onOpenDuplicates,
                            )
                        }
                    }
                    sideCards.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            pair[0](Modifier.weight(1f))
                            if (pair.size > 1) {
                                pair[1](Modifier.weight(1f))
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }

            if (shortcuts.isNotEmpty()) {
                val localShortcuts = shortcuts.filter { it.nodeId == "local" }
                val remoteShortcuts = shortcuts.filter { it.nodeId != "local" }
                item {
                    val internalLabel = stringResource(R.string.mf_internal_storage)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(R.string.mf_shortcuts),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (localShortcuts.isNotEmpty()) {
                            if (remoteShortcuts.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.mf_on_this_device),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HomeShortcutsCard(
                                shortcuts = localShortcuts,
                                internalLabel = internalLabel,
                                isRemote = false,
                                onOpenShortcut = onOpenShortcut,
                            )
                        }
                        if (remoteShortcuts.isNotEmpty()) {
                            if (localShortcuts.isNotEmpty()) {
                                Text(
                                    stringResource(R.string.mf_remote_devices),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            HomeShortcutsCard(
                                shortcuts = remoteShortcuts,
                                internalLabel = internalLabel,
                                isRemote = true,
                                onOpenShortcut = onOpenShortcut,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CategoryTile(
    title: String,
    stat: CategoryStat?,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val subtitle = when {
        stat == null -> stringResource(R.string.mf_browse)
        stat.sizeBytes > 0L -> "${FormatUtils.formatBytes(stat.sizeBytes)} · ${stat.count}"
        else -> "${stat.count} ${stringResource(if (stat.count == 1) R.string.mf_item_singular else R.string.mf_item_plural)}"
    }
    ElevatedCard(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StorageMiniCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    ElevatedCard(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(38.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}


@Composable
private fun HomeShortcutsCard(
    shortcuts: List<PinnedShortcut>,
    internalLabel: String,
    isRemote: Boolean,
    onOpenShortcut: (PinnedShortcut) -> Unit,
) {
    ElevatedCard(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            shortcuts.forEachIndexed { index, sc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenShortcut(sc) }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = if (isRemote) MaterialTheme.colorScheme.secondaryContainer
                        else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f),
                        modifier = Modifier.size(36.dp),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = if (isRemote) Icons.Rounded.Hub else Icons.Rounded.Folder,
                                contentDescription = null,
                                tint = if (isRemote) MaterialTheme.colorScheme.onSecondaryContainer
                                else MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = sc.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val disp = FormatUtils.formatDisplayPath(sc.path, internalLabel = internalLabel)
                        Text(
                            text = if (isRemote) "${sc.nodeAlias} · $disp" else disp,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (index < shortcuts.lastIndex) {
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                        modifier = Modifier.padding(start = 62.dp, end = 14.dp),
                    )
                }
            }
        }
    }
}
