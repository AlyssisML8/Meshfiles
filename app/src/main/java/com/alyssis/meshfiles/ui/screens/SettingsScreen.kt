package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.alyssis.meshfiles.data.contracts.AppSettings
import com.alyssis.meshfiles.data.contracts.CACHE_LIMIT_STEPS_GB
import com.alyssis.meshfiles.data.contracts.CacheSummary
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
    APPEARANCE("Appearance & browsing"),
    STORAGE_CACHE("Storage & cache"),
    TAILSCALE("Tailscale & sharing"),
    ADVANCED("Advanced & root"),
}

@OptIn(ExperimentalMaterial3Api::class)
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
    onSetStartupMode: (StartupMode) -> Unit,
    onToggleSharedRoot: (String) -> Unit,
    onToggleSharedRootReadOnly: (String) -> Unit = {},
    onAddSharedRoot: (String, String) -> Unit,
    onSetCompactDensity: (Boolean) -> Unit,
    onSetShowHidden: (Boolean) -> Unit,
    onSetDynamicColor: (Boolean) -> Unit,
    onSetDefaultSearchMode: (SearchMode) -> Unit,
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
    var showPairingQr by remember { mutableStateOf(false) }
    var confirmRegenerate by remember { mutableStateOf(false) }

    LaunchedEffect(page) {
        if (page == SettingsPage.TAILSCALE) onRefreshLocalPairing()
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
                title = { Text(stringResource(when (page) { SettingsPage.ROOT -> R.string.mf_settings; SettingsPage.APPEARANCE -> R.string.mf_settings_appearance; SettingsPage.STORAGE_CACHE -> R.string.mf_settings_storage; SettingsPage.TAILSCALE -> R.string.mf_settings_tailscale; SettingsPage.ADVANCED -> R.string.mf_settings_advanced }), fontWeight = FontWeight.Bold) },
            )
        },
    ) { innerPadding ->
        when (page) {
            SettingsPage.ROOT -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                item {
                    SettingsMenuRow(
                        icon = Icons.Rounded.Palette,
                        title = stringResource(R.string.mf_settings_appearance),
                        subtitle = stringResource(R.string.mf_settings_appearance_desc),
                        tag = "settings_nav_appearance",
                        onClick = { page = SettingsPage.APPEARANCE },
                    )
                    SettingsMenuRow(
                        icon = Icons.Rounded.CloudDone,
                        title = stringResource(R.string.mf_settings_storage),
                        subtitle = stringResource(
                            R.string.mf_settings_cache_sub,
                            FormatUtils.formatBytes(usedCache),
                            FormatUtils.formatBytes(cacheSummary.limitBytes),
                            settings.prefetchWindow,
                        ),
                        tag = "settings_nav_storage",
                        onClick = { page = SettingsPage.STORAGE_CACHE },
                    )
                    SettingsMenuRow(
                        icon = Icons.Rounded.Hub,
                        title = stringResource(R.string.mf_settings_tailscale),
                        subtitle = if (serverStatus.running) {
                            stringResource(R.string.mf_settings_sharing_on, settings.serverPort)
                        } else {
                            stringResource(R.string.mf_settings_sharing_off)
                        },
                        tag = "settings_nav_tailscale",
                        onClick = { page = SettingsPage.TAILSCALE },
                    )
                    SettingsMenuRow(
                        icon = Icons.Rounded.AdminPanelSettings,
                        title = stringResource(R.string.mf_settings_advanced),
                        subtitle = stringResource(
                            if (settings.rootBrowsingEnabled) R.string.mf_root_enabled_summary
                            else R.string.mf_root_disabled_summary,
                        ),
                        tag = "settings_nav_advanced",
                        onClick = { page = SettingsPage.ADVANCED },
                    )
                }
            }

            SettingsPage.APPEARANCE -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    ElevatedCard(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            ToggleRow(stringResource(R.string.mf_compact_density), stringResource(R.string.mf_compact_density_desc), settings.compactDensity, onSetCompactDensity)
                            ToggleRow(stringResource(R.string.mf_show_hidden), stringResource(R.string.mf_show_hidden_desc), settings.showHiddenFiles, onSetShowHidden)
                            ToggleRow(stringResource(R.string.mf_dynamic_color), stringResource(R.string.mf_dynamic_color_desc), settings.dynamicColor, onSetDynamicColor)
                            HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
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
                                            label = {
                                                Text(
                                                    stringResource(
                                                        when (mode) {
                                                            SearchMode.FUZZY -> R.string.mf_mode_fuzzy
                                                            SearchMode.REGEX -> R.string.mf_mode_regex
                                                            SearchMode.LITERAL -> R.string.mf_mode_literal
                                                        },
                                                    ),
                                                    maxLines = 1,
                                                )
                                            },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SettingsPage.STORAGE_CACHE -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    ElevatedCard(
                        onClick = onOpenOffline,
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth().testTag("settings_offline_card"),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Rounded.CloudDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.mf_manage_offline), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    "${FormatUtils.formatBytes(usedCache)} / ${FormatUtils.formatBytes(cacheSummary.limitBytes)} · ${cacheSummary.pinnedCount} ${stringResource(if (cacheSummary.pinnedCount == 1) R.string.mf_pinned_file_singular else R.string.mf_pinned_file_plural)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                item {
                    SectionHeader(stringResource(R.string.mf_cache_limits))
                    ElevatedCard(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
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
                    }
                }
            }

            SettingsPage.TAILSCALE -> {
                val reachableHost = TailscaleAddress.advertisedHost(settings)
                val manualHost = (MagicDnsName.parseUserInput(settings.magicDnsHost) as? MagicDnsName.UserHost.Valid)?.host
                val detectedIp = localPairing.detectedTailscaleIp
                val detectedHost = localPairing.detectedMagicDnsHost
                val isRefreshing = localPairing.detecting || localPairing.resolvingHost

                LazyColumn(
                    modifier = Modifier.fillMaxSize().padding(innerPadding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item {
                        ElevatedCard(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(stringResource(R.string.mf_share_device), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            if (serverStatus.running) {
                                                stringResource(R.string.mf_running_uptime, FormatUtils.formatUptime(serverStatus.uptimeSecs))
                                            } else {
                                                stringResource(R.string.mf_stopped)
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
                                Text(
                                    text = if (detectedIp == null && manualHost == null && !localPairing.detecting) {
                                        stringResource(R.string.mf_tailscale_offline_port, settings.serverPort)
                                    } else {
                                        "http://$reachableHost:${settings.serverPort}"
                                    },
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                    color = if (detectedIp == null && manualHost == null && !localPairing.detecting) {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    } else MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                serverStatus.lastError?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                if (settings.serverEnabled && (!ignoringBatteryOpt || bgRestricted || !hasNotifPerm)) {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(Icons.Rounded.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.onErrorContainer, modifier = Modifier.size(18.dp))
                                            Text(
                                                stringResource(
                                                    if (!hasNotifPerm) R.string.mf_notif_keep_alive
                                                    else R.string.mf_battery_warning,
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onErrorContainer,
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
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    FilledTonalButton(
                                        onClick = { showPairingQr = true },
                                        modifier = Modifier.weight(1f).testTag("settings_show_pairing_qr"),
                                    ) {
                                        Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.mf_show_qr))
                                    }
                                    OutlinedButton(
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
                        SectionHeader(stringResource(R.string.mf_identity_connection))
                        var aliasField by remember(settings.localAlias) { mutableStateOf(settings.localAlias) }
                        var editingOverride by remember(settings.magicDnsHost) { mutableStateOf(false) }
                        var magicField by remember(settings.magicDnsHost) { mutableStateOf(settings.magicDnsHost) }
                        var magicError by remember { mutableStateOf<String?>(null) }
                        val aliasChanged = aliasField.trim() != settings.localAlias

                        ElevatedCard(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedTextField(
                                    value = aliasField,
                                    onValueChange = { aliasField = it },
                                    label = { Text(stringResource(R.string.mf_device_name)) },
                                    supportingText = {
                                        Text(
                                            stringResource(
                                                if (settings.customLocalAlias) R.string.mf_custom_name
                                                else R.string.mf_auto_phone_model,
                                            ),
                                        )
                                    },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth().testTag("settings_alias_input"),
                                )
                                if (aliasChanged || settings.customLocalAlias) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (aliasChanged) {
                                            Button(
                                                onClick = { onSetDeviceIdentity(aliasField) },
                                                enabled = aliasField.isNotBlank(),
                                            ) { Text(stringResource(R.string.mf_save)) }
                                        }
                                        if (settings.customLocalAlias) {
                                            TextButton(onClick = onResetDeviceAlias) { Text(stringResource(R.string.mf_reset_auto)) }
                                        }
                                    }
                                }
                                HorizontalDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    when {
                                        manualHost != null -> StatusPill(stringResource(R.string.mf_status_manual_magicdns), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                                        localPairing.detecting -> StatusPill(stringResource(R.string.mf_status_detecting), MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                        detectedIp == null -> StatusPill(stringResource(R.string.mf_status_tailscale_offline), MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
                                        detectedHost != null -> StatusPill(stringResource(R.string.mf_status_magicdns_detected), MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                                        else -> StatusPill(stringResource(R.string.mf_status_connected_ip), MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.onSecondaryContainer)
                                    }
                                    if (isRefreshing) {
                                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                                    } else {
                                        IconButton(onClick = onRefreshLocalPairing, modifier = Modifier.size(34.dp)) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_refresh_tailscale))
                                        }
                                    }
                                }
                                detectedIp?.let { ConnectionValue(stringResource(R.string.mf_tailscale_ip), it) }
                                if (manualHost != null) {
                                    ConnectionValue(stringResource(R.string.mf_magicdns_override), manualHost)
                                } else {
                                    detectedHost?.let { ConnectionValue(stringResource(R.string.mf_magicdns), it) }
                                }
                                ConnectionValue(stringResource(R.string.mf_port), settings.serverPort.toString())

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    TextButton(
                                        onClick = {
                                            editingOverride = !editingOverride
                                            magicField = settings.magicDnsHost
                                            magicError = null
                                        },
                                    ) {
                                        Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(stringResource(if (manualHost == null) R.string.mf_set_hostname else R.string.mf_edit_hostname))
                                    }
                                    if (manualHost != null) {
                                        TextButton(
                                            onClick = {
                                                magicError = onSetMagicDnsHost("")
                                                if (magicError == null) { magicField = ""; editingOverride = false }
                                            },
                                        ) { Text(stringResource(R.string.mf_reset_auto)) }
                                    }
                                }
                                if (editingOverride) {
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
                                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = { editingOverride = false; magicField = settings.magicDnsHost; magicError = null }) { Text(stringResource(R.string.mf_cancel)) }
                                        TextButton(
                                            onClick = {
                                                magicError = onSetMagicDnsHost(magicField)
                                                if (magicError == null) editingOverride = false
                                            },
                                            enabled = magicField.trim().isNotEmpty(),
                                        ) { Text(stringResource(R.string.mf_save)) }
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionHeader(stringResource(R.string.mf_security))
                        ElevatedCard(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.mf_auth_token), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        stringResource(R.string.mf_hidden_security),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                IconButton(onClick = { onCopyToken(settings.serverToken) }) {
                                    Icon(Icons.Rounded.ContentCopy, contentDescription = stringResource(R.string.mf_copy_auth_token))
                                }
                                OutlinedButton(
                                    onClick = { confirmRegenerate = true },
                                    modifier = Modifier.testTag("settings_regenerate_token"),
                                ) {
                                    Text(stringResource(R.string.mf_regenerate))
                                }
                            }
                        }
                    }

                    item {
                        val internalEnabled = sharedRoots.any { it.id == "internal" && it.enabled }
                        val internalPath = sharedRoots.firstOrNull { it.id == "internal" }?.path?.trimEnd('/')
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                SectionHeader(stringResource(R.string.mf_shared_folders))
                                Text(
                                    stringResource(R.string.mf_shared_folders_desc),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            TextButton(onClick = { showAddRoot = true }) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(stringResource(R.string.mf_add))
                            }
                        }
                        ElevatedCard(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) {
                            Column(modifier = Modifier.padding(vertical = 4.dp)) {
                                sharedRoots.forEach { root ->
                                    val coveredByInternal = internalEnabled && root.id != "internal" &&
                                        internalPath != null && root.path.trimEnd('/').startsWith("$internalPath/")
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(root.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                            Text(
                                                if (coveredByInternal) stringResource(R.string.mf_included_in_internal, root.path) else root.path,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            if (root.enabled) {
                                                StatusPill(
                                                    label = if (root.readOnly) "Read-only" else "Read & write",
                                                    containerColor = if (root.readOnly) {
                                                        MaterialTheme.colorScheme.tertiaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.surfaceVariant
                                                    },
                                                    contentColor = if (root.readOnly) {
                                                        MaterialTheme.colorScheme.onTertiaryContainer
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier
                                                        .padding(top = 4.dp)
                                                        .clickable { onToggleSharedRootReadOnly(root.id) },
                                                )
                                            }
                                        }
                                        Switch(
                                            checked = root.enabled,
                                            onCheckedChange = { onToggleSharedRoot(root.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item {
                        SectionHeader(stringResource(R.string.mf_background_power))
                        ElevatedCard(
                            shape = RoundedCornerShape(22.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.padding(vertical = 6.dp)) {
                                ToggleRow(
                                    stringResource(R.string.mf_keep_cpu_awake),
                                    stringResource(
                                        if (hasWakeLockPerm) R.string.mf_wake_lock_desc
                                        else R.string.mf_wake_lock_missing,
                                    ),
                                    settings.keepCpuAwake,
                                    onSetKeepCpuAwake,
                                )
                                HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                                Text(
                                    stringResource(R.string.mf_startup_mode),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                                )
                                StartupMode.entries.forEach { mode ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        RadioButton(selected = settings.startupMode == mode, onClick = { onSetStartupMode(mode) })
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                stringResource(
                                                    when (mode) {
                                                        StartupMode.STANDARD -> R.string.mf_startup_standard_title
                                                        StartupMode.ASSISTED -> R.string.mf_startup_assisted_title
                                                        StartupMode.ADVANCED -> R.string.mf_startup_advanced_title
                                                    },
                                                ),
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                stringResource(
                                                    when (mode) {
                                                        StartupMode.STANDARD -> R.string.mf_startup_standard_sub
                                                        StartupMode.ASSISTED -> R.string.mf_startup_assisted_sub
                                                        StartupMode.ADVANCED -> R.string.mf_startup_advanced_sub
                                                    },
                                                ),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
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
            }

            SettingsPage.ADVANCED -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    ElevatedCard(
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.padding(vertical = 4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.mf_root_browsing), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        if (rootChecking) stringResource(R.string.mf_root_checking)
                                        else stringResource(R.string.mf_root_desc),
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
                        }
                    }
                }
                item {
                    Text(
                        stringResource(R.string.mf_root_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
        }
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
                    TextButton(onClick = onDismissRootDeniedDialog) {
                        Text(stringResource(R.string.mf_close))
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDismissRootDeniedDialog()
                        onSetRootBrowsing(true)
                    },
                ) { Text(stringResource(R.string.mf_retry)) }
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
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text(stringResource(R.string.mf_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text(stringResource(R.string.mf_absolute_path)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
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
}

@Composable
private fun SettingsMenuRow(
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
            .padding(horizontal = 20.dp, vertical = 16.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(bottom = 6.dp),
    )
}

@Composable
private fun ConnectionValue(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
