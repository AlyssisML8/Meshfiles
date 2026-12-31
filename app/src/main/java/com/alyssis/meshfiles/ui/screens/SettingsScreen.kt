package com.alyssis.meshfiles.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.alyssis.meshfiles.data.contracts.ExcludeMatch
import com.alyssis.meshfiles.data.contracts.ExcludeRule
import com.alyssis.meshfiles.data.contracts.FileItem
import com.alyssis.meshfiles.data.contracts.MeshNode
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Folder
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alyssis.meshfiles.service.ShizukuConnector
import com.alyssis.meshfiles.service.ShizukuHelper
import com.alyssis.meshfiles.service.ShizukuState
import com.alyssis.meshfiles.ui.LocalPairingUi
import com.alyssis.meshfiles.ui.util.FormatUtils
import kotlin.math.abs
import kotlin.math.roundToInt

enum class SettingsPage(val titleRes: Int) {
    ROOT(R.string.mf_settings),
    APPEARANCE(R.string.mf_settings_page_appearance),
    BROWSING(R.string.mf_settings_page_browsing),
    SEARCHING(R.string.mf_settings_page_searching),
    STORAGE(R.string.mf_settings_page_storage),
    SHARING(R.string.mf_settings_page_sharing),
    ADVANCED(R.string.mf_settings_page_advanced),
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
    onSetDefaultSearchExclusions: (List<ExcludeRule>) -> Unit = {},
    onResetDefaultSearchExclusions: () -> Unit = {},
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
                title = { Text(stringResource(page.titleRes), fontWeight = FontWeight.SemiBold) },
            )
        },
    ) { innerPadding ->
        when (page) {
            SettingsPage.ROOT -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel(stringResource(R.string.mf_settings_sec_general))
                    NavRow(Icons.Rounded.Palette, stringResource(R.string.mf_settings_page_appearance), stringResource(R.string.mf_settings_sub_appearance), "settings_nav_appearance") {
                        page = SettingsPage.APPEARANCE
                    }
                    NavRow(Icons.Rounded.FolderOpen, stringResource(R.string.mf_settings_page_browsing), stringResource(R.string.mf_settings_sub_browsing), "settings_nav_browsing") {
                        page = SettingsPage.BROWSING
                    }
                    NavRow(
                        Icons.Rounded.Search,
                        stringResource(R.string.mf_settings_page_searching),
                        stringResource(R.string.mf_settings_sub_searching, stringResource(when (settings.defaultSearchMode) { SearchMode.FUZZY -> R.string.mf_mode_fuzzy; SearchMode.REGEX -> R.string.mf_mode_regex; SearchMode.LITERAL -> R.string.mf_mode_literal }), settings.excludedIndexPaths.size),
                        "settings_nav_searching",
                    ) { page = SettingsPage.SEARCHING }
                    SectionDivider()
                    SectionLabel(stringResource(R.string.mf_settings_sec_data_network))
                    val trashSub = if (settings.trashRetentionDays <= 0) stringResource(R.string.mf_settings_trash_never) else stringResource(R.string.mf_settings_trash_days, settings.trashRetentionDays)
                    NavRow(
                        Icons.Rounded.Storage,
                        stringResource(R.string.mf_settings_page_storage),
                        "${FormatUtils.formatBytes(usedCache)} / ${FormatUtils.formatBytes(cacheSummary.limitBytes)} · $trashSub",
                        "settings_nav_storage",
                    ) { page = SettingsPage.STORAGE }
                    NavRow(
                        Icons.Rounded.Hub,
                        stringResource(R.string.mf_settings_page_sharing),
                        if (serverStatus.running) stringResource(R.string.mf_settings_sharing_active, settings.serverPort) else stringResource(R.string.mf_settings_sharing_inactive),
                        "settings_nav_sharing",
                    ) { page = SettingsPage.SHARING }
                    SectionDivider()
                    SectionLabel(stringResource(R.string.mf_settings_sec_system))
                    NavRow(Icons.Rounded.Build, stringResource(R.string.mf_settings_page_advanced), stringResource(R.string.mf_settings_sub_advanced), "settings_nav_advanced") {
                        page = SettingsPage.ADVANCED
                    }
                }
            }

            SettingsPage.APPEARANCE -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SectionLabel(stringResource(R.string.mf_settings_sec_display))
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
                    SectionLabel(stringResource(R.string.mf_settings_sec_files_folders))
                    SwitchRow(
                        title = stringResource(R.string.mf_show_hidden),
                        subtitle = stringResource(R.string.mf_show_hidden_desc),
                        checked = settings.showHiddenFiles,
                        onCheckedChange = onSetShowHidden,
                    )
                    SectionDivider()
                    SectionLabel(stringResource(R.string.mf_settings_sec_recent_strip))
                    val internalLabel = stringResource(R.string.mf_internal_storage)
                    val recentPresets = remember {
                        listOf(
                            R.string.mf_images to listOf("jpg", "jpeg", "png", "webp", "gif", "heic", "avif", "dng", "svg"),
                            R.string.mf_videos to listOf("mp4", "mkv", "webm", "mov", "avi", "3gp", "m4v", "ts"),
                            R.string.mf_audio to listOf("mp3", "flac", "wav", "ogg", "opus", "m4a", "aac"),
                            R.string.mf_docs to listOf("pdf", "txt", "md", "doc", "docx", "xls", "xlsx", "csv", "ppt", "pptx", "epub"),
                            R.string.mf_code to listOf("rs", "kt", "kts", "java", "py", "js", "ts", "tsx", "json", "toml", "yaml", "yml", "sh"),
                            R.string.mf_archives to listOf("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst"),
                            R.string.mf_apks to listOf("apk", "xapk", "apks", "aab"),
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
                        Text(stringResource(R.string.mf_recent_presets), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text(
                            stringResource(R.string.mf_recent_presets_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            recentPresets.forEach { (labelRes, exts) ->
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
                                    label = { Text(stringResource(labelRes)) },
                                )
                            }
                        }
                        Text(
                            if (settings.recentIncludedExtensions.isEmpty()) stringResource(R.string.mf_recent_inc_all)
                            else stringResource(R.string.mf_recent_inc_count, settings.recentIncludedExtensions.size),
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
                            placeholder = { Text(stringResource(R.string.mf_recent_add_ext_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { commitInclude() }),
                            trailingIcon = {
                                if (includeDraft.isNotBlank()) {
                                    IconButton(onClick = { commitInclude() }) {
                                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add))
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(stringResource(R.string.mf_recent_exc_ext), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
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
                            placeholder = { Text(stringResource(R.string.mf_recent_hide_ext_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { commitExcludeExt() }),
                            trailingIcon = {
                                if (excludeExtDraft.isNotBlank()) {
                                    IconButton(onClick = { commitExcludeExt() }) {
                                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add))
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
                            Text(stringResource(R.string.mf_recent_exc_folders), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            TextButton(onClick = { showAddRecentExclude = true }, enabled = localNode != null) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.mf_pick_folder))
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
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.mf_remove), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(stringResource(R.string.mf_lookback_window), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        val options = listOf(1, 7, 14, 30).map { it to stringResource(R.string.mf_days_short_fmt, it) }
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
                    SectionLabel(stringResource(R.string.mf_settings_sec_defaults))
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
                                    label = { Text(stringResource(when (mode) { SearchMode.FUZZY -> R.string.mf_mode_fuzzy; SearchMode.REGEX -> R.string.mf_mode_regex; SearchMode.LITERAL -> R.string.mf_mode_literal }), maxLines = 1) },
                                )
                            }
                        }
                    }
                    SwitchRow(
                        title = stringResource(R.string.mf_case_sensitive_default),
                        subtitle = stringResource(R.string.mf_case_sensitive_default_desc),
                        checked = settings.defaultSearchCaseSensitive,
                        onCheckedChange = onSetDefaultSearchCaseSensitive,
                    )
                    SectionDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.mf_default_search_exclusions),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        TextButton(onClick = onResetDefaultSearchExclusions) {
                            Text(stringResource(R.string.mf_reset))
                        }
                    }
                    Text(
                        stringResource(R.string.mf_default_search_exclusions_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                    )
                    var defaultExDraft by remember { mutableStateOf("") }
                    var editingDefaultRule by remember { mutableStateOf<ExcludeRule?>(null) }
                    fun commitDefaultRule() {
                        val parts = defaultExDraft.split(',', ' ').map { it.trim() }.filter { it.isNotEmpty() }
                        var next = settings.defaultSearchExclusions
                        for (raw in parts) {
                            val isFolder = raw.endsWith("/")
                            val clean = raw.trim('/')
                            if (clean.isEmpty()) continue
                            val match = when {
                                isFolder -> ExcludeMatch.NAME
                                clean.startsWith(".") && clean.length > 1 &&
                                    !clean.equals(".git", ignoreCase = true) &&
                                    !clean.equals(".thumbnails", ignoreCase = true) -> ExcludeMatch.EXTENSION
                                else -> ExcludeMatch.NAME
                            }
                            if (next.none { it.text.equals(clean, ignoreCase = true) && it.match == match }) {
                                next = next + ExcludeRule(clean, match)
                            }
                        }
                        if (next != settings.defaultSearchExclusions) onSetDefaultSearchExclusions(next)
                        defaultExDraft = ""
                    }
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (settings.defaultSearchExclusions.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                settings.defaultSearchExclusions.forEach { rule ->
                                    Box {
                                        InputChip(
                                            selected = true,
                                            onClick = { editingDefaultRule = rule },
                                            leadingIcon = {
                                                Icon(
                                                    imageVector = if (rule.match == ExcludeMatch.EXTENSION) {
                                                        Icons.Rounded.Description
                                                    } else {
                                                        Icons.Rounded.Folder
                                                    },
                                                    contentDescription = null,
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            },
                                            label = {
                                                val suffix = when (rule.match) {
                                                    ExcludeMatch.EXTENSION -> stringResource(R.string.mf_suffix_ext)
                                                    ExcludeMatch.BOTH -> stringResource(R.string.mf_suffix_both)
                                                    ExcludeMatch.NAME -> ""
                                                }
                                                Text("${rule.text}$suffix", maxLines = 1)
                                            },
                                            trailingIcon = {
                                                Icon(
                                                    Icons.Rounded.Close,
                                                    contentDescription = stringResource(R.string.mf_remove_item_cd, rule.text),
                                                    modifier = Modifier
                                                        .size(16.dp)
                                                        .clickable {
                                                            onSetDefaultSearchExclusions(settings.defaultSearchExclusions - rule)
                                                        },
                                                )
                                            },
                                        )
                                        DropdownMenu(
                                            expanded = editingDefaultRule == rule,
                                            onDismissRequest = { editingDefaultRule = null },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.mf_exclude_mode_ext_fmt, rule.text)) },
                                                onClick = {
                                                    editingDefaultRule = null
                                                    onSetDefaultSearchExclusions(
                                                        settings.defaultSearchExclusions.map {
                                                            if (it == rule) it.copy(match = ExcludeMatch.EXTENSION) else it
                                                        },
                                                    )
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.mf_exclude_mode_name_fmt, rule.text)) },
                                                onClick = {
                                                    editingDefaultRule = null
                                                    onSetDefaultSearchExclusions(
                                                        settings.defaultSearchExclusions.map {
                                                            if (it == rule) it.copy(match = ExcludeMatch.NAME) else it
                                                        },
                                                    )
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text(stringResource(R.string.mf_exclude_mode_both)) },
                                                onClick = {
                                                    editingDefaultRule = null
                                                    onSetDefaultSearchExclusions(
                                                        settings.defaultSearchExclusions.map {
                                                            if (it == rule) it.copy(match = ExcludeMatch.BOTH) else it
                                                        },
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        OutlinedTextField(
                            value = defaultExDraft,
                            onValueChange = { raw ->
                                if (raw.endsWith(" ") || raw.endsWith(",")) {
                                    defaultExDraft = raw.dropLast(1)
                                    commitDefaultRule()
                                } else {
                                    defaultExDraft = raw
                                }
                            },
                            placeholder = { Text(stringResource(R.string.mf_exclude_hint)) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { commitDefaultRule() }),
                            trailingIcon = {
                                if (defaultExDraft.isNotBlank()) {
                                    IconButton(onClick = { commitDefaultRule() }) {
                                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add))
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    SectionDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(R.string.mf_exclude_from_indexing), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        TextButton(onClick = { showAddExclude = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(stringResource(R.string.mf_add))
                        }
                    }
                    if (settings.excludedIndexPaths.isEmpty()) {
                        Text(
                            stringResource(R.string.mf_no_excluded_folders),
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
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = stringResource(R.string.mf_remove), tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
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
                    SectionLabel(stringResource(R.string.mf_settings_sec_offline_cache))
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
                                stringResource(R.string.mf_cache_pinned_summary, FormatUtils.formatBytes(usedCache), FormatUtils.formatBytes(cacheSummary.limitBytes), cacheSummary.pinnedCount),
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
                    SectionLabel(stringResource(R.string.mf_settings_sec_trash_auto))
                    listOf(0 to stringResource(R.string.mf_never), 7 to stringResource(R.string.mf_days_fmt, 7), 14 to stringResource(R.string.mf_days_fmt, 14), 30 to stringResource(R.string.mf_days_fmt, 30), 60 to stringResource(R.string.mf_days_fmt, 60), 90 to stringResource(R.string.mf_days_fmt, 90)).forEach { (days, label) ->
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
                                                serverStatus.running -> stringResource(R.string.mf_running_uptime, FormatUtils.formatUptime(serverStatus.uptimeSecs))
                                                detectedIp == null && manualHost == null && !localPairing.detecting -> stringResource(R.string.mf_tailscale_offline_port, settings.serverPort)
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
                        SectionLabel(stringResource(R.string.mf_settings_sec_identity_addr))
                        ClickableRow(
                            title = stringResource(R.string.mf_device_name),
                            subtitle = settings.localAlias + stringResource(if (settings.customLocalAlias) R.string.mf_alias_custom_suffix else R.string.mf_alias_auto_suffix),
                            onClick = { showEditAlias = true },
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = when {
                                        manualHost != null -> stringResource(R.string.mf_status_manual_magicdns)
                                        localPairing.detecting -> stringResource(R.string.mf_status_detecting)
                                        detectedIp == null -> stringResource(R.string.mf_status_tailscale_offline)
                                        detectedHost != null -> stringResource(R.string.mf_status_magicdns_detected)
                                        else -> stringResource(R.string.mf_status_connected_ip)
                                    },
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                )
                                val details = buildList {
                                    detectedIp?.let { add(it) }
                                    (manualHost ?: detectedHost)?.let { add(it) }
                                    add(context.getString(R.string.mf_port_fmt, settings.serverPort))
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
                            title = stringResource(R.string.mf_magicdns_override),
                            subtitle = manualHost ?: stringResource(R.string.mf_automatic),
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
                            val accessTag = stringResource(when { !root.enabled -> R.string.mf_off; root.readOnly -> R.string.mf_read_only; else -> R.string.mf_read_write })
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
                                        text = "$accessTag · ${if (covered) stringResource(R.string.mf_inside_internal) else root.path}",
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
                        SectionLabel(stringResource(R.string.mf_settings_sec_security_power))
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
                    SectionLabel(stringResource(R.string.mf_settings_sec_privileged))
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
                    val shizukuState by ShizukuConnector.state.collectAsStateWithLifecycle()
                    LaunchedEffect(page) {
                        if (page == SettingsPage.ADVANCED) ShizukuConnector.refresh()
                    }
                    val shizukuSub = when (val st = shizukuState) {
                        ShizukuState.NotInstalled -> stringResource(R.string.mf_shizuku_not_installed)
                        ShizukuState.NotRunning -> stringResource(R.string.mf_shizuku_not_running)
                        ShizukuState.NeedsPermission -> stringResource(R.string.mf_shizuku_needs_perm)
                        ShizukuState.Connecting -> stringResource(R.string.mf_shizuku_connecting)
                        ShizukuState.Ready -> stringResource(R.string.mf_shizuku_ready)
                        is ShizukuState.Error -> stringResource(R.string.mf_shizuku_error_fmt, st.message)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(stringResource(R.string.mf_shizuku_title), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                            Text(shizukuSub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (shizukuState is ShizukuState.NeedsPermission || shizukuState is ShizukuState.Error) {
                            TextButton(onClick = { ShizukuConnector.requestPermission() }) {
                                Text(stringResource(R.string.mf_shizuku_authorize))
                            }
                        } else if (shizukuState is ShizukuState.NotRunning) {
                            IconButton(onClick = { ShizukuConnector.refresh() }) {
                                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_retry))
                            }
                        }
                    }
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
                                Text(stringResource(when (mode) { StartupMode.STANDARD -> R.string.mf_startup_standard_title; StartupMode.ASSISTED -> R.string.mf_startup_assisted_title; StartupMode.ADVANCED -> R.string.mf_startup_advanced_title }), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                                Text(stringResource(when (mode) { StartupMode.STANDARD -> R.string.mf_startup_standard_sub; StartupMode.ASSISTED -> R.string.mf_startup_assisted_sub; StartupMode.ADVANCED -> R.string.mf_startup_advanced_sub }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            title = { Text(stringResource(R.string.mf_magicdns_override)) },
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
            title = { Text(stringResource(R.string.mf_edit_shared_folder)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = label, onValueChange = { label = it }, label = { Text(stringResource(R.string.mf_label)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = path, onValueChange = { path = it }, label = { Text(stringResource(R.string.mf_absolute_path)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(stringResource(R.string.mf_read_only_peers), style = MaterialTheme.typography.bodyMedium)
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
            title = stringResource(R.string.mf_exclude_folder_title),
            confirmText = stringResource(R.string.mf_exclude_action),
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
            title = stringResource(R.string.mf_hide_folder_recent_title),
            confirmText = stringResource(R.string.mf_hide_action),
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
