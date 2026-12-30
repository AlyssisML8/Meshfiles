package com.alyssis.meshfiles.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material3.InputChip
import androidx.compose.ui.text.input.ImeAction
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MeshNode
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alyssis.meshfiles.R
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.CACHE_LIMIT_STEPS_GB
import com.alyssis.meshfiles.data.contracts.CacheSummary
import com.alyssis.meshfiles.data.contracts.MediaCategory
import com.alyssis.meshfiles.data.contracts.SearchMode
import com.alyssis.meshfiles.data.contracts.ServerStatus
import com.alyssis.meshfiles.data.contracts.SharedRootConfig
import com.alyssis.meshfiles.data.contracts.StartupMode
import com.alyssis.meshfiles.data.pairing.MagicDnsName
import com.alyssis.meshfiles.data.rust.TailscaleAddress
import com.alyssis.meshfiles.service.BackgroundKeepAlive
import com.alyssis.meshfiles.service.ShizukuHelper
import com.alyssis.meshfiles.ui.LocalPairingUi
import com.alyssis.meshfiles.ui.util.FormatUtils
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SettingsPage(val title: String) {
    ROOT("Settings"),
    APPEARANCE("Appearance"),
    BROWSING("Browsing"),
    SEARCHING("Searching"),
    STORAGE("Storage"),
    SHARING("Sharing"),
    ADVANCED("Advanced"),
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    cacheSummary: CacheSummary,
    serverStatus: ServerStatus,
    sharedRoots: List<SharedRootConfig>,
    localPairing: LocalPairingUi,
    rootChecking: Boolean = false,
    rootDeniedDialog: Boolean = false,
    onDismissRootDeniedDialog: () -> Unit = {},
    initialPage: SettingsPage = SettingsPage.ROOT,
    onClose: () -> Unit,
    onOpenOffline: () -> Unit,
    onToggleServer: (Boolean) -> Unit,
    onCopyToken: (String) -> Unit,
    onRegenerateToken: () -> Unit,
    onSetPrefetchWindow: (Int) -> Unit,
    onSetCacheLimitGb: (Float) -> Unit,
    onSetTrashRetentionDays: (Int) -> Unit = {},
    onSetStartupMode: (StartupMode) -> Unit,
    onToggleSharedRoot: (String) -> Unit,
    onToggleSharedRootReadOnly: (String) -> Unit = {},
    onAddSharedRoot: (String, String) -> Unit,
    onUpdateSharedRoot: (id: String, label: String, path: String, readOnly: Boolean) -> Unit = { _, _, _, _ -> },
    onRemoveSharedRoot: (id: String) -> Unit = {},
    onAddExcludedPath: (String) -> Unit = {},
    onRemoveExcludedPath: (String) -> Unit = {},
    onSetCompactDensity: (Boolean) -> Unit,
    onSetShowHidden: (Boolean) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
    localNode: MeshNode? = null,
    rootLabels: Map<String, String> = emptyMap(),
    onListFoldersForPicker: suspend (MeshNode, String) -> Result<List<FileItem>> = { _, _ -> Result.success(emptyList()) },
    onSetRecentCategories: (Set<MediaCategory>) -> Unit = {},
    onSetRecentIncludedExtensions: (List<String>) -> Unit = {},
    onSetRecentExcludedExtensions: (List<String>) -> Unit = {},
    onAddRecentExcludedPath: (String) -> Unit = {},
    onRemoveRecentExcludedPath: (String) -> Unit = {},
    onSetRecentMaxAgeDays: (Int) -> Unit = {},
    onSetDefaultSearchMode: (SearchMode) -> Unit,
    onSetDefaultSearchCaseSensitive: (Boolean) -> Unit = {},
    onSetCompactSearchFilters: (Boolean) -> Unit = {},
    onSetRootBrowsing: (Boolean) -> Unit,
    onSetKeepCpuAwake: (Boolean) -> Unit,
    onSetDeviceIdentity: (alias: String) -> Unit,
    onResetDeviceAlias: () -> Unit,
    onRefreshLocalPairing: () -> Unit,
    onCopyPairingLink: () -> Unit,
    onSetMagicDnsHost: (String) -> String?,
) {
    var page by remember(initialPage) { mutableStateOf(initialPage) }
    val navigateBack: () -> Unit = {
        if (page != SettingsPage.ROOT && initialPage == SettingsPage.ROOT) {
            page = SettingsPage.ROOT
        } else {
            onClose()
        }
    }
    BackHandler { navigateBack() }

    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var bgRevision by remember { mutableIntStateOf(0) }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        bgRevision++
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) bgRevision++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val ignoringBatteryOpt = remember(bgRevision) { BackgroundKeepAlive.isIgnoringBatteryOptimizations(context) }
    val bgRestricted = remember(bgRevision) { BackgroundKeepAlive.isBackgroundRestricted(context) }
    val hasNotifPerm = remember(bgRevision) { BackgroundKeepAlive.hasNotificationPermission(context) }
    val hasWakeLockPerm = remember { BackgroundKeepAlive.hasManifestPermission(context, Manifest.permission.WAKE_LOCK) }
    val shizukuStatus = remember { ShizukuHelper.check(context) }

    var showAddRoot by remember { mutableStateOf(false) }
    var editingRoot by remember { mutableStateOf<SharedRootConfig?>(null) }
    var showAddExclude by remember { mutableStateOf(false) }
    var showAddRecentExclude by remember { mutableStateOf(false) }
    var showEditAlias by remember { mutableStateOf(false) }
    var showEditMagicDns by remember { mutableStateOf(false) }
    var showPairingQr by remember { mutableStateOf(false) }
    var confirmRegenerate by remember { mutableStateOf(false) }

    LaunchedEffect(page) {
        if (page == SettingsPage.SHARING) onRefreshLocalPairing()
    }

    val usedCache = cacheSummary.tempBytes + cacheSummary.pinnedBytes
    val cacheStepIndex = remember(settings.cacheLimitGb) {
        CACHE_LIMIT_STEPS_GB.indices.minByOrNull { abs(CACHE_LIMIT_STEPS_GB[it] - settings.cacheLimitGb) } ?: 3
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = navigateBack, modifier = Modifier.testTag("settings_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back))
                    }
                },
                title = { Text(page.title, fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { innerPadding ->
        when (page) {
            SettingsPage.ROOT -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("General")
                    NavRow(Icons.Rounded.Palette, "Appearance", "Density, dynamic color", "settings_nav_appearance") {
                        page = SettingsPage.APPEARANCE
                    }
                    NavRow(Icons.Rounded.FolderOpen, "Browsing", "Hidden files, Home recent strip", "settings_nav_browsing") {
                        page = SettingsPage.BROWSING
                    }
                    NavRow(
                        Icons.Rounded.Search,
                        "Searching",
                        "${settings.defaultSearchMode.label} default · ${settings.excludedIndexPaths.size} excluded",
                        "settings_nav_searching",
                    ) { page = SettingsPage.SEARCHING }
                    SectionDivider()
                    SectionLabel("Data & network")
                    val trashSub = if (settings.trashRetentionDays <= 0) "never auto-delete" else "trash ${settings.trashRetentionDays}d"
                    NavRow(
                        Icons.Rounded.Storage,
                        "Storage",
                        "${FormatUtils.formatBytes(usedCache)} / ${FormatUtils.formatBytes(cacheSummary.limitBytes)} · $trashSub",
                        "settings_nav_storage",
                    ) { page = SettingsPage.STORAGE }
                    NavRow(
                        Icons.Rounded.Hub,
                        "Sharing",
                        if (serverStatus.running) "Active · port ${settings.serverPort}" else "Off · QR pairing & shared folders",
                        "settings_nav_sharing",
                    ) { page = SettingsPage.SHARING }
                    SectionDivider()
                    SectionLabel("System")
                    NavRow(Icons.Rounded.Build, "Advanced", "Root access, startup mode", "settings_nav_advanced") {
                        page = SettingsPage.ADVANCED
                    }
                }
            }

            SettingsPage.APPEARANCE -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("Display")
                    SwitchRow(
                        title = stringResource(R.string.mf_compact_density),
                        subtitle = stringResource(R.string.mf_compact_density_desc),
                        checked = settings.compactDensity,
                        onCheckedChange = onSetCompactDensity,
                    )
                    SwitchRow(
                        title = stringResource(R.string.mf_dynamic_color),
                        subtitle = stringResource(R.string.mf_dynamic_color_desc),
                        checked = settings.dynamicColor,
                        onCheckedChange = onSetDynamicColor,
                    )
                }
            }

            SettingsPage.BROWSING -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("Files & folders")
                    SwitchRow(
                        title = stringResource(R.string.mf_show_hidden),
                        subtitle = stringResource(R.string.mf_show_hidden_desc),
                        checked = settings.showHiddenFiles,
                        onCheckedChange = onSetShowHidden,
                    )
                    SectionDivider()
                    SectionLabel("Home recent strip")
                    val internalLabel = stringResource(R.string.mf_internal_storage)
                    val recentPresets = remember {
                        listOf(
                            "Images" to listOf("jpg", "jpeg", "png", "webp", "gif", "heic", "avif", "dng", "svg"),
                            "Videos" to listOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts"),
                            "Audio" to listOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac"),
                            "Docs" to listOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "epub"),
                            "Code" to listOf("rs", "kt", "kts", "java", "py", "js", "ts", "tsx", "json", "toml", "yaml", "yml", "sh"),
                            "Archives" to listOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst"),
                            "APKs" to listOf("apk", "xapk", "apks", "aab"),
                        )
                    }
                    var includeDraft by remember { mutableStateOf("") }
                    var excludeExtDraft by remember { mutableStateOf("") }
                    fun commitInclude() {
                        val added = includeDraft.split(',', ' ')
                            .map { it.trim().trimStart('.').lowercase() }
                            .filter { it.isNotEmpty() }
                        if (added.isNotEmpty()) {
                            onSetRecentIncludedExtensions((settings.recentIncludedExtensions + added).distinct())
                        }
                        includeDraft = ""
                    }
                    fun commitExcludeExt() {
                        val added = excludeExtDraft.split(',', ' ')
                            .map { it.trim().trimStart('.').lowercase() }
                            .filter { it.isNotEmpty() }
                        if (added.isNotEmpty()) {
                            onSetRecentExcludedExtensions((settings.recentExcludedExtensions + added).distinct())
                        }
                        excludeExtDraft = ""
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Suggested presets", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            "Tap a preset to add or remove its exact extensions below. Leave included extensions empty to show all file types.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            recentPresets.forEach { (label, exts) ->
                                val allActive = exts.all { it in settings.recentIncludedExtensions }
                                FilterChip(
                                    selected = allActive,
                                    onClick = {
                                        val next = if (allActive) {
                                            settings.recentIncludedExtensions.filterNot { it in exts }
                                        } else {
                                            (settings.recentIncludedExtensions + exts).distinct()
                                        }
                                        onSetRecentIncludedExtensions(next)
                                    },
                                    label = { Text(label) },
                                )
                            }
                        }
                        Text(
                            if (settings.recentIncludedExtensions.isEmpty()) "Included extensions (all allowed)"
                            else "Included extensions (${settings.recentIncludedExtensions.size})",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        if (settings.recentIncludedExtensions.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                settings.recentIncludedExtensions.forEach { ext ->
                                    InputChip(
                                        selected = true,
                                        onClick = { onSetRecentIncludedExtensions(settings.recentIncludedExtensions - ext) },
                                        label = { Text(".$ext") },
                                        trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = "Remove .$ext", modifier = Modifier.size(16.dp)) },
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = includeDraft,
                            onValueChange = { raw ->
                                if (raw.endsWith(" ") || raw.endsWith(",")) {
                                    includeDraft = raw.dropLast(1); commitInclude()
                                } else includeDraft = raw
                            },
                            placeholder = { Text("Add ext (e.g. jpg, pdf, raw)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { commitInclude() }),
                            trailingIcon = {
                                if (includeDraft.isNotBlank()) {
                                    IconButton(onClick = { commitInclude() }) {
                                        Icon(Icons.Rounded.Add, contentDescription = "Add")
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text("Excluded extensions", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        if (settings.recentExcludedExtensions.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                settings.recentExcludedExtensions.forEach { ext ->
                                    InputChip(
                                        selected = true,
                                        onClick = { onSetRecentExcludedExtensions(settings.recentExcludedExtensions - ext) },
                                        label = { Text(".$ext") },
                                        trailingIcon = { Icon(Icons.Rounded.Close, contentDescription = "Remove .$ext", modifier = Modifier.size(16.dp)) },
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = excludeExtDraft,
                            onValueChange = { raw ->
                                if (raw.endsWith(" ") || raw.endsWith(",")) {
                                    excludeExtDraft = raw.dropLast(1); commitExcludeExt()
                                } else excludeExtDraft = raw
                            },
                            placeholder = { Text("Hide ext (e.g. tmp, log, bak)") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { commitExcludeExt() }),
                            trailingIcon = {
                                if (excludeExtDraft.isNotBlank()) {
                                    IconButton(onClick = { commitExcludeExt() }) {
                                        Icon(Icons.Rounded.Add, contentDescription = "Add")
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Excluded folders", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            TextButton(onClick = { showAddRecentExclude = true }, enabled = localNode != null) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Pick folder")
                            }
                        }
                        settings.recentExcludedPaths.forEach { exPath ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    FormatUtils.formatDisplayPath(exPath, rootLabels, internalLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { onRemoveRecentExcludedPath(exPath) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("Lookback window", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        val options = listOf(1 to "1d", 7 to "7d", 14 to "14d", 30 to "30d")
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            options.forEachIndexed { idx, (days, label) ->
                                SegmentedButton(
                                    selected = settings.recentMaxAgeDays == days,
                                    onClick = { onSetRecentMaxAgeDays(days) },
                                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = options.size),
                                    icon = {},
                                    label = { Text(label, maxLines = 1) },
                                )
                            }
                        }
                    }
                }
            }

            SettingsPage.SEARCHING -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("Defaults")
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.mf_default_search_mode), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        val modes = listOf(SearchMode.LITERAL, SearchMode.REGEX, SearchMode.FUZZY)
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { idx, mode ->
                                SegmentedButton(
                                    selected = settings.defaultSearchMode == mode,
                                    onClick = { onSetDefaultSearchMode(mode) },
                                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                                    icon = {},
                                    label = { Text(mode.label, maxLines = 1) },
                                )
                            }
                        }
                    }
                    SwitchRow(
                        title = "Case sensitive by default",
                        subtitle = "Distinguish uppercase and lowercase in searches",
                        checked = settings.defaultSearchCaseSensitive,
                        onCheckedChange = onSetDefaultSearchCaseSensitive,
                    )
                    SectionDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Exclude from indexing", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { showAddExclude = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Add")
                        }
                    }
                    if (settings.excludedIndexPaths.isEmpty()) {
                        Text(
                            "No excluded folders. Skip noisy paths like internal/Android/data.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    } else {
                        val searchInternalLabel = stringResource(R.string.mf_internal_storage)
                        settings.excludedIndexPaths.forEach { exPath ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    FormatUtils.formatDisplayPath(exPath, rootLabels, searchInternalLabel),
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                IconButton(onClick = { onRemoveExcludedPath(exPath) }) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove", tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }

            SettingsPage.STORAGE -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("Offline & cache")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenOffline)
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                            .testTag("settings_offline_card"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.mf_manage_offline), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                "${FormatUtils.formatBytes(usedCache)} / ${FormatUtils.formatBytes(cacheSummary.limitBytes)} · ${cacheSummary.pinnedCount} pinned",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.mf_prefetch_window), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("±${settings.prefetchWindow}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = settings.prefetchWindow.toFloat(),
                            onValueChange = { onSetPrefetchWindow(it.roundToInt()) },
                            valueRange = 1f..5f,
                            steps = 3,
                            modifier = Modifier.testTag("settings_prefetch_slider"),
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.mf_temp_cache_limit), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(FormatUtils.formatGb(CACHE_LIMIT_STEPS_GB[cacheStepIndex]), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = cacheStepIndex.toFloat(),
                            onValueChange = { idx ->
                                onSetCacheLimitGb(CACHE_LIMIT_STEPS_GB[idx.roundToInt().coerceIn(0, CACHE_LIMIT_STEPS_GB.lastIndex)])
                            },
                            valueRange = 0f..CACHE_LIMIT_STEPS_GB.lastIndex.toFloat(),
                            modifier = Modifier.testTag("settings_cache_slider"),
                        )
                    }
                    SectionDivider()
                    SectionLabel("Trash auto-delete")
                    listOf(0 to "Never", 7 to "7 days", 14 to "14 days", 30 to "30 days", 60 to "60 days", 90 to "90 days").forEach { (days, label) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSetTrashRetentionDays(days) }
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.trashRetentionDays == days, onClick = { onSetTrashRetentionDays(days) })
                            Text(label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }

            SettingsPage.SHARING -> {
                val manualHost = (MagicDnsName.parseUserInput(settings.magicDnsHost) as? MagicDnsName.UserHost.Valid)?.host
                val detectedIp = localPairing.detectedTailscaleIp
                val detectedHost = localPairing.detectedMagicDnsHost
                val reachableHost = TailscaleAddress.advertisedHost(settings, detectedHost)
                val isRefreshing = localPairing.detecting || localPairing.resolvingHost

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = if (serverStatus.running) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            stringResource(R.string.mf_share_device),
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = when {
                                                serverStatus.running -> "Running · ${FormatUtils.formatUptime(serverStatus.uptimeSecs)}"
                                                detectedIp == null && manualHost == null && !localPairing.detecting -> "Tailscale offline · port ${settings.serverPort}"
                                                else -> stringResource(R.string.mf_stopped)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Switch(
                                        checked = settings.serverEnabled,
                                        onCheckedChange = { enabled ->
                                            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPerm) {
                                                notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                            }
                                            onToggleServer(enabled)
                                        },
                                        modifier = Modifier.testTag("settings_server_switch"),
                                    )
                                }
                                if (detectedIp != null || manualHost != null || detectedHost != null) {
                                    Text(
                                        text = "http://$reachableHost:${settings.serverPort}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                serverStatus.lastError?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                if (settings.serverEnabled && (!ignoringBatteryOpt || bgRestricted || !hasNotifPerm)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                        Text(
                                            stringResource(if (!hasNotifPerm) R.string.mf_notif_keep_alive else R.string.mf_battery_warning),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.weight(1f),
                                        )
                                        TextButton(
                                            onClick = {
                                                if (!hasNotifPerm && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                                    notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                                } else {
                                                    BackgroundKeepAlive.openBatteryOptimizationFix(context)
                                                }
                                            },
                                        ) { Text(stringResource(R.string.mf_fix)) }
                                    }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilledTonalButton(
                                        onClick = { showPairingQr = true },
                                        modifier = Modifier.weight(1f).testTag("settings_show_pairing_qr"),
                                    ) {
                                        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.mf_show_qr))
                                    }
                                    FilledTonalButton(
                                        onClick = onCopyPairingLink,
                                        modifier = Modifier.weight(1f).testTag("settings_copy_pairing_link"),
                                    ) {
                                        Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.mf_copy_link))
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionLabel("Identity & address")
                        ClickableRow(
                            title = stringResource(R.string.mf_device_name),
                            subtitle = settings.localAlias + if (settings.customLocalAlias) " (custom)" else " (auto)",
                            onClick = { showEditAlias = true },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = when {
                                        manualHost != null -> "Manual MagicDNS"
                                        localPairing.detecting -> "Detecting Tailscale…"
                                        detectedIp == null -> "Tailscale offline"
                                        detectedHost != null -> "MagicDNS connected"
                                        else -> "Connected via IP"
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                val details = buildList {
                                    detectedIp?.let { add(it) }
                                    (manualHost ?: detectedHost)?.let { add(it) }
                                    add("port ${settings.serverPort}")
                                }.joinToString(" · ")
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            if (isRefreshing) {
                                CircularProgressIndicator(modifier = Modifier.padding(12.dp).size(18.dp), strokeWidth = 2.dp)
                            } else {
                                IconButton(onClick = onRefreshLocalPairing) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_refresh_tailscale))
                                }
                            }
                        }
                        ClickableRow(
                            title = "MagicDNS override",
                            subtitle = manualHost ?: "Automatic",
                            onClick = { showEditMagicDns = true },
                        )
                    }

                    item {
                        SectionDivider()
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(R.string.mf_shared_folders),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            TextButton(onClick = { showAddRoot = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.mf_add))
                            }
                        }
                        val internalEnabled = sharedRoots.any { it.id == "internal" && it.enabled }
                        val internalPath = sharedRoots.firstOrNull { it.id == "internal" }?.path?.trimEnd('/')
                        sharedRoots.forEach { root ->
                            val covered = internalEnabled && root.id != "internal" &&
                                internalPath != null && root.path.trimEnd('/').startsWith("$internalPath/")
                            val accessTag = if (!root.enabled) "Off" else if (root.readOnly) "Read-only" else "Read & write"
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { editingRoot = root }
                                    .padding(horizontal = 20.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(root.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = "$accessTag · ${if (covered) "inside Internal Storage" else root.path}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = root.enabled,
                                    onCheckedChange = { onToggleSharedRoot(root.id) },
                                )
                            }
                        }
                    }

                    item {
                        SectionDivider()
                        SectionLabel("Security & power")
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.mf_auth_token), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.mf_hidden_security), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton(onClick = { onCopyToken(settings.serverToken) }) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.mf_copy_auth_token))
                            }
                            TextButton(
                                onClick = { confirmRegenerate = true },
                                modifier = Modifier.testTag("settings_regenerate_token"),
                            ) { Text(stringResource(R.string.mf_regenerate)) }
                        }
                        SwitchRow(
                            title = stringResource(R.string.mf_keep_cpu_awake),
                            subtitle = stringResource(if (hasWakeLockPerm) R.string.mf_wake_lock_desc else R.string.mf_wake_lock_missing),
                            checked = settings.keepCpuAwake,
                            onCheckedChange = onSetKeepCpuAwake,
                        )
                    }
                }
            }

            SettingsPage.ADVANCED -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel("Privileged access")
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                            Text(stringResource(R.string.mf_root_browsing), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(
                                if (rootChecking) stringResource(R.string.mf_root_checking) else stringResource(R.string.mf_root_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (rootChecking) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Switch(checked = settings.rootBrowsingEnabled, onCheckedChange = onSetRootBrowsing)
                        }
                    }
                    Text(
                        stringResource(R.string.mf_root_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                    SectionDivider()
                    SectionLabel(stringResource(R.string.mf_startup_mode))
                    StartupMode.entries.forEach { mode ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSetStartupMode(mode) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = settings.startupMode == mode, onClick = { onSetStartupMode(mode) })
                            Column(modifier = Modifier.weight(1f)) {
                                Text(mode.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(mode.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (mode == StartupMode.ASSISTED) {
                                    Text(shizukuStatus.summary, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                }
                                if (mode == StartupMode.ADVANCED) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text(
                                            "magisk/service.d/99-meshfiles.sh",
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.primary,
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

    if (showEditAlias) {
        var aliasField by remember { mutableStateOf(settings.localAlias) }
        AlertDialog(
            onDismissRequest = { showEditAlias = false },
            title = { Text(stringResource(R.string.mf_device_name)) },
            text = {
                OutlinedTextField(
                    value = aliasField,
                    onValueChange = { aliasField = it },
                    label = { Text(stringResource(R.string.mf_device_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("settings_alias_input"),
                )
            },
            dismissButton = {
                Row {
                    if (settings.customLocalAlias) {
                        TextButton(onClick = { onResetDeviceAlias(); showEditAlias = false }) { Text(stringResource(R.string.mf_reset_auto)) }
                    }
                    TextButton(onClick = { showEditAlias = false }) { Text(stringResource(R.string.mf_cancel)) }
                }
            },
            confirmButton = {
                Button(
                    onClick = { onSetDeviceIdentity(aliasField); showEditAlias = false },
                    enabled = aliasField.isNotBlank(),
                ) { Text(stringResource(R.string.mf_save)) }
            },
        )
    }

    if (showEditMagicDns) {
        var magicField by remember { mutableStateOf(settings.magicDnsHost) }
        var magicError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showEditMagicDns = false },
            title = { Text("MagicDNS override") },
            text = {
                OutlinedTextField(
                    value = magicField,
                    onValueChange = { magicField = it; magicError = null },
                    label = { Text(stringResource(R.string.mf_magicdns_hostname)) },
                    placeholder = { Text("my-phone.tail1234.ts.net") },
                    singleLine = true,
                    isError = magicError != null,
                    supportingText = { magicError?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            dismissButton = {
                Row {
                    if (settings.magicDnsHost.isNotBlank()) {
                        TextButton(onClick = { onSetMagicDnsHost(""); showEditMagicDns = false }) {
                            Text(stringResource(R.string.mf_reset_auto))
                        }
                    }
                    TextButton(onClick = { showEditMagicDns = false }) { Text(stringResource(R.string.mf_cancel)) }
                }
            },
            confirmButton = {
                Button(onClick = {
                    val err = onSetMagicDnsHost(magicField)
                    if (err == null) showEditMagicDns = false else magicError = err
                }) { Text(stringResource(R.string.mf_save)) }
            },
        )
    }

    if (showPairingQr) {
        ShowPairingQrDialog(
            state = localPairing,
            serverRunning = serverStatus.running,
            onRefresh = onRefreshLocalPairing,
            onCopyLink = onCopyPairingLink,
            onDismiss = { showPairingQr = false },
        )
    }

    if (confirmRegenerate) {
        AlertDialog(
            onDismissRequest = { confirmRegenerate = false },
            title = { Text(stringResource(R.string.mf_regen_token_title)) },
            text = { Text(stringResource(R.string.mf_regen_token_body)) },
            confirmButton = {
                Button(onClick = { confirmRegenerate = false; onRegenerateToken() }) { Text(stringResource(R.string.mf_regenerate)) }
            },
            dismissButton = { TextButton(onClick = { confirmRegenerate = false }) { Text(stringResource(R.string.mf_cancel)) } },
        )
    }

    if (rootDeniedDialog) {
        val magiskIntent = remember(context) {
            runCatching { context.packageManager.getLaunchIntentForPackage("com.topjohnwu.magisk") }.getOrNull()
        }
        AlertDialog(
            onDismissRequest = onDismissRootDeniedDialog,
            title = { Text(stringResource(R.string.mf_root_required_title)) },
            text = { Text(stringResource(R.string.mf_root_required_body)) },
            dismissButton = {
                Row {
                    if (magiskIntent != null) {
                        TextButton(
                            onClick = {
                                onDismissRootDeniedDialog()
                                runCatching { context.startActivity(magiskIntent) }
                            },
                        ) { Text(stringResource(R.string.mf_open_magisk)) }
                    }
                    TextButton(onClick = onDismissRootDeniedDialog) { Text(stringResource(R.string.mf_close)) }
                }
            },
            confirmButton = {
                Button(onClick = { onDismissRootDeniedDialog(); onSetRootBrowsing(true) }) {
                    Text(stringResource(R.string.mf_retry))
                }
            },
        )
    }

    if (showAddRoot) {
        var label by remember { mutableStateOf("") }
        var path by remember { mutableStateOf("/storage/emulated/0/") }
        AlertDialog(
            onDismissRequest = { showAddRoot = false },
            title = { Text(stringResource(R.string.mf_add_shared_folder)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text(stringResource(R.string.mf_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text(stringResource(R.string.mf_absolute_path)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
            },
            dismissButton = { TextButton(onClick = { showAddRoot = false }) { Text(stringResource(R.string.mf_cancel)) } },
            confirmButton = {
                Button(
                    onClick = { onAddSharedRoot(label, path); showAddRoot = false },
                    enabled = label.isNotBlank() && path.isNotBlank(),
                ) { Text(stringResource(R.string.mf_add)) }
            },
        )
    }

    editingRoot?.let { root ->
        var label by remember(root.id) { mutableStateOf(root.label) }
        var path by remember(root.id) { mutableStateOf(root.path) }
        var readOnly by remember(root.id) { mutableStateOf(root.readOnly) }
        AlertDialog(
            onDismissRequest = { editingRoot = null },
            title = { Text("Edit shared folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text(stringResource(R.string.mf_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text(stringResource(R.string.mf_absolute_path)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Read-only for peers", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = readOnly, onCheckedChange = { readOnly = it })
                    }
                }
            },
            dismissButton = {
                Row {
                    if (root.id != "internal") {
                        TextButton(
                            onClick = { onRemoveSharedRoot(root.id); editingRoot = null },
                            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        ) { Text(stringResource(R.string.mf_remove)) }
                    }
                    TextButton(onClick = { editingRoot = null }) { Text(stringResource(R.string.mf_cancel)) }
                }
            },
            confirmButton = {
                Button(
                    onClick = { onUpdateSharedRoot(root.id, label, path, readOnly); editingRoot = null },
                    enabled = label.isNotBlank() && path.isNotBlank(),
                ) { Text(stringResource(R.string.mf_save)) }
            },
        )
    }

    if (showAddExclude && localNode != null) {
        FolderPickerDialog(
            title = "Exclude folder from indexing",
            confirmText = "Exclude",
            node = localNode,
            initialPath = "internal",
            onListFolders = onListFoldersForPicker,
            onDismiss = { showAddExclude = false },
            onConfirm = { picked ->
                onAddExcludedPath(picked)
                showAddExclude = false
            },
        )
    }

    if (showAddRecentExclude && localNode != null) {
        FolderPickerDialog(
            title = "Hide folder from Recent",
            confirmText = "Hide",
            node = localNode,
            initialPath = "internal",
            onListFolders = onListFoldersForPicker,
            onDismiss = { showAddRecentExclude = false },
            onConfirm = { picked ->
                onAddRecentExcludedPath(picked)
                showAddRecentExclude = false
            },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
    )
}

@Composable
private fun SectionDivider() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun NavRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ClickableRow(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
