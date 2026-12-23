package com.example.ui.screens

import android.Manifest
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Link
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.contracts.AppSettings
import com.example.data.contracts.CACHE_LIMIT_STEPS_GB
import com.example.data.contracts.CacheSummary
import com.example.data.contracts.SearchMode
import com.example.data.contracts.ServerStatus
import com.example.data.contracts.SharedRootConfig
import com.example.data.contracts.StartupMode
import com.example.data.pairing.MagicDnsName
import com.example.data.rust.MeshFilesNativeBridge
import com.example.data.rust.TailscaleAddress
import com.example.service.BackgroundKeepAlive
import com.example.service.ShizukuHelper
import com.example.ui.LocalPairingUi
import com.example.ui.util.FormatUtils
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    cacheSummary: CacheSummary,
    serverStatus: ServerStatus,
    sharedRoots: List<SharedRootConfig>,
    localPairing: LocalPairingUi,
    onClose: () -> Unit,
    onOpenOffline: () -> Unit,
    onToggleServer: (Boolean) -> Unit,
    onCopyToken: (String) -> Unit,
    onRegenerateToken: () -> Unit,
    onSetPrefetchWindow: (Int) -> Unit,
    onSetCacheLimitGb: (Float) -> Unit,
    onSetStartupMode: (StartupMode) -> Unit,
    onToggleSharedRoot: (String) -> Unit,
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
    BackHandler { onClose() }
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

    // Warm up the Tailscale IP / MagicDNS lookup so the QR sheet is ready when it is opened.
    LaunchedEffect(Unit) { onRefreshLocalPairing() }

    // Re-detected each time Settings opens, so it reflects whether Tailscale is up right now.
    val reachableHost = remember(settings.localAlias, settings.magicDnsHost, localPairing.detectedTailscaleIp) {
        TailscaleAddress.advertisedHost(settings)
    }

    val cacheStepIndex = remember(settings.cacheLimitGb) {
        CACHE_LIMIT_STEPS_GB.indices.minByOrNull { abs(CACHE_LIMIT_STEPS_GB[it] - settings.cacheLimitGb) } ?: 3
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("settings_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                SectionHeader("Offline & Cache")
                val used = cacheSummary.tempBytes + cacheSummary.pinnedBytes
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
                            Text("Manage cached & pinned files", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${FormatUtils.formatBytes(used)} of ${FormatUtils.formatBytes(cacheSummary.limitBytes)} · ${FormatUtils.plural(cacheSummary.pinnedCount, "pinned file")}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item {
                SectionHeader("Browsing & Defaults")
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        ToggleRow("Compact density", "Fit more files per screen", settings.compactDensity, onSetCompactDensity)
                        ToggleRow("Show hidden files", "Applies to listings, search, and archives", settings.showHiddenFiles, onSetShowHidden)
                        ToggleRow("Dynamic color (Material You)", "Adapt palette to wallpaper on Android 12+", settings.dynamicColor, onSetDynamicColor)
                        ToggleRow(
                            "Root browsing (/)",
                            "Requires su · Safely skips /proc, /sys, /dev during indexing",
                            settings.rootBrowsingEnabled,
                            onSetRootBrowsing,
                        )
                        HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text("Default search mode", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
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
                    }
                }
            }

            item {
                SectionHeader("Remote Sharing & Tailscale")
                Text(
                    "This device",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    var aliasField by remember(settings.localAlias) { mutableStateOf(settings.localAlias) }
                    val changed = aliasField.trim() != settings.localAlias
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = aliasField,
                            onValueChange = { aliasField = it },
                            label = { Text("Device alias") },
                            supportingText = {
                                Text(
                                    if (settings.customLocalAlias) "Custom name"
                                    else "Automatic from Tailscale or device model",
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("settings_alias_input"),
                        )
                        if (changed || settings.customLocalAlias) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (changed) {
                                    Button(
                                        onClick = { onSetDeviceIdentity(aliasField) },
                                        enabled = aliasField.isNotBlank(),
                                        modifier = Modifier.testTag("settings_identity_save"),
                                    ) {
                                        Text("Save")
                                    }
                                }
                                if (settings.customLocalAlias) {
                                    TextButton(onClick = onResetDeviceAlias) {
                                        Text("Reset to auto")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Local Server Card (minimal by default, expandable advanced options)
            item {
                SectionHeader("Local Server")
                var serverOptionsExpanded by remember { mutableStateOf(false) }
                val manualHost = (MagicDnsName.parseUserInput(settings.magicDnsHost) as? MagicDnsName.UserHost.Valid)
                    ?.host
                val detectedIp = localPairing.detectedTailscaleIp
                val detectedHost = localPairing.detectedMagicDnsHost
                val isRefreshing = localPairing.detecting || localPairing.resolvingHost

                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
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
                                Text("Share this device", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                Text(
                                    if (serverStatus.running) "Running · ${FormatUtils.formatUptime(serverStatus.uptimeSecs)}"
                                    else "Stopped",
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
                        val endpointText = if (detectedIp == null && manualHost == null && !localPairing.detecting) {
                            "Tailscale offline · port ${settings.serverPort}"
                        } else {
                            "http://$reachableHost:${settings.serverPort}"
                        }
                        Text(
                            text = endpointText,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (detectedIp == null && manualHost == null && !localPairing.detecting) {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            } else {
                                MaterialTheme.colorScheme.primary
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        serverStatus.lastError?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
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
                                    Icon(
                                        Icons.Rounded.Warning,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Text(
                                        text = if (!hasNotifPerm) {
                                            "Allow notifications so the background service isn't killed"
                                        } else {
                                            "Battery restriction may stop sharing a few minutes after screen-off"
                                        },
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
                                    ) {
                                        Text("Fix")
                                    }
                                }
                            }
                        }
                        FilledTonalButton(
                            onClick = { showPairingQr = true },
                            modifier = Modifier.fillMaxWidth().testTag("settings_show_pairing_qr"),
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Show pairing QR")
                        }

                        HorizontalDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { serverOptionsExpanded = !serverOptionsExpanded }
                                .padding(vertical = 4.dp)
                                .testTag("settings_server_more_options"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("More options", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "Tailscale, MagicDNS, auth token & engine",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Icon(
                                imageVector = if (serverOptionsExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (serverOptionsExpanded) "Hide options" else "Show options",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        AnimatedVisibility(visible = serverOptionsExpanded) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                var editingMagicOverride by remember(settings.magicDnsHost) { mutableStateOf(false) }
                                var magicField by remember(settings.magicDnsHost) { mutableStateOf(settings.magicDnsHost) }
                                var magicError by remember { mutableStateOf<String?>(null) }

                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().testTag("settings_tailscale_status"),
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            when {
                                                manualHost != null -> {
                                                    StatusPill(
                                                        "Manual override",
                                                        MaterialTheme.colorScheme.secondaryContainer,
                                                        MaterialTheme.colorScheme.onSecondaryContainer,
                                                    )
                                                    if (detectedIp == null && !localPairing.detecting) {
                                                        StatusPill(
                                                            "Tailscale offline",
                                                            MaterialTheme.colorScheme.surfaceVariant,
                                                            MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                                localPairing.detecting -> StatusPill(
                                                    "Detecting",
                                                    MaterialTheme.colorScheme.surfaceVariant,
                                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                detectedIp == null -> StatusPill(
                                                    "Tailscale offline",
                                                    MaterialTheme.colorScheme.surfaceVariant,
                                                    MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                                detectedHost != null -> StatusPill(
                                                    "Auto-detected",
                                                    MaterialTheme.colorScheme.tertiaryContainer,
                                                    MaterialTheme.colorScheme.onTertiaryContainer,
                                                )
                                                else -> StatusPill(
                                                    "Using IP",
                                                    MaterialTheme.colorScheme.secondaryContainer,
                                                    MaterialTheme.colorScheme.onSecondaryContainer,
                                                )
                                            }
                                            Spacer(Modifier.weight(1f))
                                            if (isRefreshing) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(18.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                IconButton(
                                                    onClick = onRefreshLocalPairing,
                                                    modifier = Modifier.size(36.dp).testTag("settings_refresh_tailscale"),
                                                ) {
                                                    Icon(Icons.Rounded.Refresh, contentDescription = "Refresh Tailscale detection")
                                                }
                                            }
                                        }
                                        if (manualHost != null) {
                                            ConnectionValue("MagicDNS override", manualHost)
                                        } else {
                                            detectedHost?.let { ConnectionValue("MagicDNS", it) }
                                        }
                                        detectedIp?.let { ConnectionValue("Tailscale IP", it) }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.End,
                                        ) {
                                            TextButton(
                                                onClick = {
                                                    editingMagicOverride = !editingMagicOverride
                                                    magicField = settings.magicDnsHost
                                                    magicError = null
                                                },
                                                modifier = Modifier.testTag("settings_magicdns_override_toggle"),
                                            ) {
                                                Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(if (manualHost == null) "Override" else "Edit override")
                                            }
                                            if (manualHost != null) {
                                                TextButton(
                                                    onClick = {
                                                        magicError = onSetMagicDnsHost("")
                                                        if (magicError == null) {
                                                            magicField = ""
                                                            editingMagicOverride = false
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("settings_magicdns_reset"),
                                                ) {
                                                    Text("Reset to auto")
                                                }
                                            }
                                        }
                                        if (editingMagicOverride) {
                                            OutlinedTextField(
                                                value = magicField,
                                                onValueChange = {
                                                    magicField = it
                                                    magicError = null
                                                },
                                                label = { Text("MagicDNS hostname") },
                                                placeholder = { Text("my-phone.tail1234.ts.net") },
                                                singleLine = true,
                                                isError = magicError != null,
                                                supportingText = {
                                                    magicError?.let { Text(it) }
                                                },
                                                modifier = Modifier.fillMaxWidth().testTag("settings_magicdns_input"),
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End,
                                            ) {
                                                TextButton(
                                                    onClick = {
                                                        magicField = settings.magicDnsHost
                                                        magicError = null
                                                        editingMagicOverride = false
                                                    },
                                                ) {
                                                    Text("Cancel")
                                                }
                                                TextButton(
                                                    onClick = {
                                                        magicError = onSetMagicDnsHost(magicField)
                                                        if (magicError == null) editingMagicOverride = false
                                                    },
                                                    enabled = magicField.trim().isNotEmpty() &&
                                                        magicField.trim() != settings.magicDnsHost,
                                                ) {
                                                    Text("Save")
                                                }
                                            }
                                        }
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Auth token", style = MaterialTheme.typography.labelMedium)
                                        Text(
                                            text = settings.serverToken,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    IconButton(onClick = { onCopyToken(settings.serverToken) }) {
                                        Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy auth token")
                                    }
                                }
                                OutlinedButton(
                                    onClick = onCopyPairingLink,
                                    modifier = Modifier.fillMaxWidth().testTag("settings_copy_pairing_link"),
                                ) {
                                    Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("Copy pairing link")
                                }
                                ToggleRow(
                                    "Keep CPU awake while sharing",
                                    if (hasWakeLockPerm) "Prevents aggressive OEM sleep (uses more battery)"
                                    else "Add WAKE_LOCK permission in AndroidManifest.xml to enable",
                                    settings.keepCpuAwake,
                                    onSetKeepCpuAwake,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = MeshFilesNativeBridge.backendLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.weight(1f),
                                    )
                                    TextButton(
                                        onClick = { confirmRegenerate = true },
                                        modifier = Modifier.testTag("settings_regenerate_token"),
                                    ) {
                                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("Regenerate token")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Cache & Prefetch sliders
            item {
                SectionHeader("Prefetch & Cache")
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Prefetch window size", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text("±${settings.prefetchWindow}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(
                            value = settings.prefetchWindow.toFloat(),
                            onValueChange = { onSetPrefetchWindow(it.roundToInt()) },
                            valueRange = 1f..5f,
                            steps = 3, // Discrete ticks: ±1, ±2, ±3, ±4, ±5
                            modifier = Modifier.testTag("settings_prefetch_slider"),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Cache size limit", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                            Text(
                                FormatUtils.formatGb(CACHE_LIMIT_STEPS_GB[cacheStepIndex]),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        // Smooth slider snapping to 0.5, 1.0, 1.5, 2.0, 3.0, 4.0, 6.0, 8.0 GB without noisy tick dots.
                        Slider(
                            value = cacheStepIndex.toFloat(),
                            onValueChange = { idx ->
                                val clamped = idx.roundToInt().coerceIn(0, CACHE_LIMIT_STEPS_GB.lastIndex)
                                onSetCacheLimitGb(CACHE_LIMIT_STEPS_GB[clamped])
                            },
                            valueRange = 0f..CACHE_LIMIT_STEPS_GB.lastIndex.toFloat(),
                            modifier = Modifier.testTag("settings_cache_slider"),
                        )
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
                        SectionHeader("Shared over Tailscale")
                        Text(
                            "Controls what paired devices can browse and what gets indexed for search.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { showAddRoot = true }) {
                        Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Add")
                    }
                }
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        sharedRoots.forEach { root ->
                            val coveredByInternal = internalEnabled && root.id != "internal" &&
                                internalPath != null && root.path.trimEnd('/').startsWith("$internalPath/")
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(root.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        if (coveredByInternal) "${root.path} · Included in Internal Storage" else root.path,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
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
                }
            }

            // Background Startup Mode
            item {
                SectionHeader("Background Startup Mode")
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        StartupMode.entries.forEach { mode ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = settings.startupMode == mode,
                                    onClick = { onSetStartupMode(mode) },
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(mode.title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(mode.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (mode == StartupMode.ASSISTED) {
                                        Text(
                                            shizukuStatus.summary,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    if (mode == StartupMode.ADVANCED) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(Icons.Rounded.Terminal, contentDescription = null, modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                                            Text(
                                                "Script: magisk/service.d/99-meshfiles.sh",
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
            title = { Text("Regenerate auth token?") },
            text = {
                Text(
                    "Devices already paired with this phone will stop working until you pair them again " +
                        "with a new QR code or link. The new token takes effect right away.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmRegenerate = false
                        onRegenerateToken()
                    },
                ) { Text("Regenerate") }
            },
            dismissButton = { TextButton(onClick = { confirmRegenerate = false }) { Text("Cancel") } },
        )
    }

    if (showAddRoot) {
        var label by remember { mutableStateOf("") }
        var path by remember { mutableStateOf("/storage/emulated/0/") }
        AlertDialog(
            onDismissRequest = { showAddRoot = false },
            title = { Text("Add shared folder") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = label,
                        onValueChange = { label = it },
                        label = { Text("Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = path,
                        onValueChange = { path = it },
                        label = { Text("Absolute path") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            dismissButton = { TextButton(onClick = { showAddRoot = false }) { Text("Cancel") } },
            confirmButton = {
                Button(
                    onClick = {
                        onAddSharedRoot(label, path)
                        showAddRoot = false
                    },
                    enabled = label.isNotBlank() && path.isNotBlank(),
                ) { Text("Add") }
            },
        )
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
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
