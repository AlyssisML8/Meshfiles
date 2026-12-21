package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.example.data.contracts.ServerStatus
import com.example.data.contracts.SharedRootConfig
import com.example.data.contracts.StartupMode
import com.example.data.rust.MeshFilesNativeBridge
import com.example.data.rust.TailscaleAddress
import com.example.service.ShizukuHelper
import com.example.ui.LocalPairingUi
import com.example.ui.util.FormatUtils
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    serverStatus: ServerStatus,
    sharedRoots: List<SharedRootConfig>,
    localPairing: LocalPairingUi,
    onClose: () -> Unit,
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
    onSetUseMockDemo: (Boolean) -> Unit,
    onSetDeviceIdentity: (alias: String, prefix: String, tailnetDomain: String) -> Unit,
    onRefreshLocalPairing: () -> Unit,
    onCopyPairingLink: () -> Unit,
    onSetMagicDnsHost: (String) -> String?,
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    val shizukuStatus = remember { ShizukuHelper.check(context) }
    var showAddRoot by remember { mutableStateOf(false) }
    var showPairingQr by remember { mutableStateOf(false) }
    var confirmRegenerate by remember { mutableStateOf(false) }

    // Warm up the Tailscale IP / MagicDNS lookup so the QR sheet is ready when it is opened.
    LaunchedEffect(Unit) { onRefreshLocalPairing() }

    // Re-detected each time Settings opens, so it reflects whether Tailscale is up right now.
    val tailscaleIp = remember { TailscaleAddress.detectIPv4() }
    val reachableHost = remember(settings.localAlias, settings.tailnetDomain, tailscaleIp) {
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
            // This device's identity on the mesh
            item {
                SectionHeader("This device")
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    var aliasField by remember(settings.localAlias) { mutableStateOf(settings.localAlias) }
                    var prefixField by remember(settings.localPrefix) { mutableStateOf(settings.localPrefix) }
                    var domainField by remember(settings.tailnetDomain) { mutableStateOf(settings.tailnetDomain) }
                    val changed = aliasField != settings.localAlias ||
                        prefixField != settings.localPrefix ||
                        domainField != settings.tailnetDomain
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = if (tailscaleIp != null) "Tailscale IP: $tailscaleIp"
                            else "Tailscale not detected. Open the Tailscale app and connect.",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = if (tailscaleIp != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.error,
                        )
                        OutlinedTextField(
                            value = aliasField,
                            onValueChange = { aliasField = it },
                            label = { Text("Device alias") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("settings_alias_input"),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = prefixField,
                                onValueChange = { prefixField = it.take(6).lowercase() },
                                label = { Text("Prefix") },
                                singleLine = true,
                                modifier = Modifier.weight(0.35f),
                            )
                            OutlinedTextField(
                                value = domainField,
                                onValueChange = { domainField = it.trim() },
                                label = { Text("Tailnet domain (optional)") },
                                placeholder = { Text("tail1234.ts.net") },
                                singleLine = true,
                                modifier = Modifier.weight(0.65f),
                            )
                        }
                        Text(
                            text = "Leave the tailnet domain empty to be reached by Tailscale IP. " +
                                "If you set it, the alias must match this device's name in Tailscale.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Button(
                            onClick = { onSetDeviceIdentity(aliasField, prefixField, domainField) },
                            enabled = changed && aliasField.isNotBlank(),
                            modifier = Modifier.testTag("settings_identity_save"),
                        ) {
                            Text("Save")
                        }
                    }
                }
            }

            // Local Server Card
            item {
                SectionHeader("Local Server")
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
                                onCheckedChange = onToggleServer,
                                modifier = Modifier.testTag("settings_server_switch"),
                            )
                        }
                        Text(
                            text = "http://$reachableHost:${settings.serverPort}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Core engine: ${MeshFilesNativeBridge.backendLabel}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        serverStatus.lastError?.let { err ->
                            Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        var magicField by remember(settings.magicDnsHost) { mutableStateOf(settings.magicDnsHost) }
                        var magicError by remember { mutableStateOf<String?>(null) }
                        val shownMagicError = magicError
                        OutlinedTextField(
                            value = magicField,
                            onValueChange = {
                                magicField = it
                                magicError = null
                            },
                            label = { Text("MagicDNS hostname (optional)") },
                            placeholder = { Text("my-phone.tail1234.ts.net") },
                            singleLine = true,
                            isError = shownMagicError != null,
                            supportingText = {
                                Text(
                                    shownMagicError
                                        ?: "Put in the pairing link. Leave blank to pair by Tailscale IP, or to detect the name automatically.",
                                )
                            },
                            trailingIcon = {
                                TextButton(
                                    onClick = { magicError = onSetMagicDnsHost(magicField) },
                                    enabled = magicField.trim() != settings.magicDnsHost,
                                ) { Text("Save") }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("settings_magicdns_input"),
                        )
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
                        FilledTonalButton(
                            onClick = { showPairingQr = true },
                            modifier = Modifier.fillMaxWidth().testTag("settings_show_pairing_qr"),
                        ) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Show pairing QR")
                        }
                        OutlinedButton(
                            onClick = onCopyPairingLink,
                            modifier = Modifier.fillMaxWidth().testTag("settings_copy_pairing_link"),
                        ) {
                            Icon(Icons.Rounded.Link, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Copy pairing link")
                        }
                        TextButton(
                            onClick = { confirmRegenerate = true },
                            modifier = Modifier.testTag("settings_regenerate_token"),
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Regenerate token")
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

            // Shared folders
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader("Shared Folders")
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
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        sharedRoots.forEach { root ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(root.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                    Text(
                                        root.path,
                                        style = MaterialTheme.typography.labelSmall,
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

            // Appearance & behavior
            item {
                SectionHeader("Appearance & Behavior")
                ElevatedCard(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        ToggleRow("Compact density", "Fit more files per screen", settings.compactDensity, onSetCompactDensity)
                        ToggleRow("Show hidden files", "Applies to both listings and search", settings.showHiddenFiles, onSetShowHidden)
                        ToggleRow("Dynamic color (Material You)", "Adapt palette to wallpaper on Android 12+", settings.dynamicColor, onSetDynamicColor)
                        ToggleRow("Preview demo peers", "Show sample remote nodes without Tailscale", settings.useMockDemo, onSetUseMockDemo)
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
