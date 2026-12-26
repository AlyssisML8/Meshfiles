package com.alyssis.meshfiles.ui.screens

import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.ui.theme.StatusOffline
import com.alyssis.meshfiles.ui.theme.StatusOnline

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtherStorageScreen(
    peers: List<MeshNode>,
    tailnetName: String? = null,
    onClose: () -> Unit,
    onRefresh: () -> Unit,
    onOpenPeer: (MeshNode) -> Unit,
    onOpenTailscaleSettings: () -> Unit,
    onTestPeer: suspend (String, Int, String) -> Result<MeshNode>,
    onUpsertPeer: (MeshNode) -> Unit,
    onRemovePeer: (String) -> Unit,
    onStartPairing: (String) -> String?,
    onStartManualPairing: (alias: String, address: String, port: String, token: String) -> String?,
    onShowMessage: (String) -> Unit,
) {
    BackHandler { onClose() }
    val context = LocalContext.current
    var editingPeer by remember { mutableStateOf<MeshNode?>(null) }
    var showAddDevice by remember { mutableStateOf(false) }
    var showPasteLink by remember { mutableStateOf(false) }
    var showManualEntry by remember { mutableStateOf(false) }
    var showCameraScanner by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = stringResource(R.string.mf_back))
                    }
                },
                title = {
                    Column {
                        Text(stringResource(R.string.mf_other_storage), fontWeight = FontWeight.Bold)
                        if (!tailnetName.isNullOrBlank()) {
                            Text(
                                tailnetName,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = onRefresh, modifier = Modifier.testTag("other_refresh_button")) {
                        Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.mf_refresh_devices))
                    }
                    IconButton(onClick = { showAddDevice = true }, modifier = Modifier.testTag("add_peer_button")) {
                        Icon(Icons.Rounded.Add, contentDescription = stringResource(R.string.mf_add_device))
                    }
                },
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            if (peers.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(64.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Rounded.Hub,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(30.dp),
                                )
                            }
                        }
                        Text(stringResource(R.string.mf_no_paired_devices), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            stringResource(R.string.mf_no_paired_devices_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = { showAddDevice = true }) {
                            Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.mf_pair_device))
                        }
                    }
                }
            } else {
                item {
                    Text(
                        stringResource(R.string.mf_paired_devices_count, peers.count { it.isOnline }, peers.size),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
                items(peers, key = { it.id }) { peer ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpenPeer(peer) }
                            .padding(horizontal = 20.dp, vertical = 12.dp)
                            .testTag("device_card_${peer.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Box {
                            Icon(
                                imageVector = if (peer.alias.contains("pc", ignoreCase = true) ||
                                    peer.alias.contains("laptop", ignoreCase = true)
                                ) Icons.Rounded.Computer else Icons.Rounded.Smartphone,
                                contentDescription = null,
                                tint = if (peer.isOnline) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(28.dp),
                            )
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .align(Alignment.BottomEnd)
                                    .clip(CircleShape)
                                    .background(if (peer.isOnline) StatusOnline else StatusOffline),
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    peer.alias,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (peer.isRooted) {
                                    StatusPill(
                                        stringResource(R.string.mf_root_badge),
                                        MaterialTheme.colorScheme.tertiaryContainer,
                                        MaterialTheme.colorScheme.onTertiaryContainer,
                                    )
                                }
                            }
                            Text(
                                text = if (peer.isOnline) {
                                    peer.latencyMs?.let { "${peer.address} · $it ms" }
                                        ?: "${peer.address} · ${stringResource(R.string.mf_online)}"
                                } else {
                                    "${peer.address} · ${stringResource(R.string.mf_offline)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { editingPeer = peer }) {
                            Icon(Icons.Rounded.Edit, contentDescription = stringResource(R.string.mf_edit_item, peer.alias), modifier = Modifier.size(18.dp))
                        }
                    }
                    HorizontalDivider(modifier = Modifier.padding(start = 62.dp, end = 20.dp))
                }
            }

            item {
                Spacer(Modifier.height(16.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenTailscaleSettings)
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .testTag("other_open_tailscale_settings"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(Icons.Rounded.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.mf_tailscale_settings), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.mf_tailscale_settings_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    editingPeer?.let { peer ->
        PeerEditorDialog(
            initial = peer,
            onDismiss = { editingPeer = null },
            onTest = onTestPeer,
            onSave = onUpsertPeer,
            onDelete = onRemovePeer,
        )
    }
    if (showAddDevice) {
        AddDeviceDialog(
            onScanQr = {
                showAddDevice = false
                GoogleCodeScanner.start(
                    context = context,
                    onResult = { raw ->
                        onStartPairing(raw)?.let { onShowMessage(context.getString(R.string.mf_invalid_qr_fmt, it)) }
                    },
                    onUnavailable = { showCameraScanner = true },
                )
            },
            onPasteLink = { showAddDevice = false; showPasteLink = true },
            onManual = { showAddDevice = false; showManualEntry = true },
            onDismiss = { showAddDevice = false },
        )
    }
    if (showPasteLink) {
        PastePairingLinkDialog(onSubmit = onStartPairing, onDismiss = { showPasteLink = false })
    }
    if (showManualEntry) {
        ManualPairingDialog(onSubmit = onStartManualPairing, onDismiss = { showManualEntry = false })
    }
    if (showCameraScanner) {
        QrScannerDialog(onScanned = onStartPairing, onDismiss = { showCameraScanner = false })
    }
}
