package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.ChevronRight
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
import androidx.compose.material3.AssistChip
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
import com.example.data.contracts.FileItem
import com.example.data.contracts.HomeCategory
import com.example.data.contracts.MediaCategory
import com.example.data.contracts.MeshNode
import com.example.data.contracts.PinnedShortcut
import com.example.data.rust.RemovableKind
import com.example.data.rust.RemovableVolume
import com.example.data.rust.StorageAccess
import com.example.ui.util.FormatUtils

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    localNode: MeshNode?,
    remotePeerCount: Int,
    onlinePeerCount: Int,
    removableVolumes: List<RemovableVolume>,
    categoryCounts: Map<HomeCategory, Int>,
    recentFiles: List<FileItem>,
    shortcuts: List<PinnedShortcut>,
    resolveThumbnailUrl: (FileItem) -> String,
    resolveMediaUrl: (FileItem) -> String,
    onOpenSearchAll: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenCategory: (HomeCategory) -> Unit,
    onOpenInternalStorage: () -> Unit,
    onOpenRemovableVolume: (RemovableVolume) -> Unit,
    onOpenOtherStorage: () -> Unit,
    onOpenShortcut: (PinnedShortcut) -> Unit,
    onOpenRecentFile: (FileItem) -> Unit,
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
                        Icon(Icons.Rounded.Search, contentDescription = "Search files")
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.testTag("home_settings_button"),
                    ) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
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
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "All-files access needed"
                                    else "Storage access needed",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                                Text(
                                    "Grant storage access to browse and search your device.",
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
                            ) { Text("Grant") }
                        }
                    }
                }
            }

            // Categories (2x2 Google Files style)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Categories",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        CategoryTile(
                            title = "Images",
                            count = categoryCounts[HomeCategory.IMAGES],
                            icon = Icons.Rounded.Image,
                            accent = Color(0xFF00897B),
                            modifier = Modifier.weight(1f).testTag("home_cat_images"),
                            onClick = { onOpenCategory(HomeCategory.IMAGES) },
                        )
                        CategoryTile(
                            title = "Videos",
                            count = categoryCounts[HomeCategory.VIDEOS],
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
                            title = "Audio",
                            count = categoryCounts[HomeCategory.AUDIO],
                            icon = Icons.Rounded.MusicNote,
                            accent = Color(0xFF8E24AA),
                            modifier = Modifier.weight(1f).testTag("home_cat_audio"),
                            onClick = { onOpenCategory(HomeCategory.AUDIO) },
                        )
                        CategoryTile(
                            title = "APKs",
                            count = categoryCounts[HomeCategory.APKS],
                            icon = Icons.Rounded.Android,
                            accent = Color(0xFF2E7D32),
                            modifier = Modifier.weight(1f).testTag("home_cat_apks"),
                            onClick = { onOpenCategory(HomeCategory.APKS) },
                        )
                    }
                }
            }

            // Compact Recent files strip (only shown when recent files exist)
            if (recentFiles.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Recent",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(recentFiles, key = { it.key }) { item ->
                                val thumbUrl = when {
                                    item.category == MediaCategory.Images -> resolveThumbnailUrl(item)
                                    item.category == MediaCategory.Videos ||
                                        item.category == MediaCategory.Audio ||
                                        (item.isLocal && item.name.endsWith(".pdf", ignoreCase = true)) ->
                                        resolveMediaUrl(item)
                                    else -> ""
                                }
                                Column(
                                    modifier = Modifier
                                        .width(88.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable { onOpenRecentFile(item) },
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    FileThumbnail(
                                        item = item,
                                        url = thumbUrl,
                                        headers = emptyMap(),
                                        modifier = Modifier.size(88.dp),
                                    )
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Storage devices
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Storage",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    val used = localNode?.storageUsedBytes ?: 0L
                    val total = localNode?.storageTotalBytes ?: 0L
                    val ratio = if (total > 0L) (used.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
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
                                        "Internal Storage",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        if (total > 0L) "${FormatUtils.formatBytes(used)} used of ${FormatUtils.formatBytes(total)}"
                                        else "Tap to browse files",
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

                    val sideCards = buildList<@Composable (Modifier) -> Unit> {
                        removableVolumes.forEach { vol ->
                            add { mod ->
                                StorageMiniCard(
                                    title = vol.label,
                                    subtitle = if (vol.totalBytes > 0L) {
                                        "${FormatUtils.formatBytes(vol.usedBytes)} / ${FormatUtils.formatBytes(vol.totalBytes)}"
                                    } else {
                                        if (vol.kind == RemovableKind.USB_STORAGE) "USB drive" else "SD card"
                                    },
                                    icon = if (vol.kind == RemovableKind.USB_STORAGE) Icons.Rounded.Usb else Icons.Rounded.SdStorage,
                                    modifier = mod.testTag("home_vol_${vol.id}"),
                                    onClick = { onOpenRemovableVolume(vol) },
                                )
                            }
                        }
                        add { mod ->
                            StorageMiniCard(
                                title = "Other storage",
                                subtitle = when {
                                    remotePeerCount == 0 -> "Paired devices"
                                    onlinePeerCount > 0 -> "$onlinePeerCount/$remotePeerCount online"
                                    else -> "$remotePeerCount paired · offline"
                                },
                                icon = Icons.Rounded.Hub,
                                modifier = mod.testTag("home_other_storage"),
                                onClick = onOpenOtherStorage,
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
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "Shortcuts",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            shortcuts.forEach { sc ->
                                AssistChip(
                                    onClick = { onOpenShortcut(sc) },
                                    label = { Text(sc.label, maxLines = 1) },
                                    leadingIcon = {
                                        Icon(Icons.Rounded.Folder, contentDescription = null, modifier = Modifier.size(18.dp))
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

@Composable
private fun CategoryTile(
    title: String,
    count: Int?,
    icon: ImageVector,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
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
                    text = count?.let { FormatUtils.plural(it, "item") } ?: "Browse",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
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
