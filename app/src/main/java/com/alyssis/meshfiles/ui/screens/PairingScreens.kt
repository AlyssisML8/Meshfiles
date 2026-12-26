package com.alyssis.meshfiles.ui.screens

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.alyssis.meshfiles.R
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.alyssis.meshfiles.data.contracts.MeshNode
import com.alyssis.meshfiles.data.pairing.ConflictReason
import com.alyssis.meshfiles.data.pairing.HostSource
import com.alyssis.meshfiles.data.pairing.PairingConflict
import com.alyssis.meshfiles.data.pairing.PairingConflictDetector
import com.alyssis.meshfiles.data.pairing.ProbeOutcome
import com.alyssis.meshfiles.data.pairing.QrMatrix
import com.alyssis.meshfiles.ui.LocalPairingUi
import com.alyssis.meshfiles.ui.PairingDraft
import com.alyssis.meshfiles.ui.theme.StatusOnline
import kotlin.math.floor

// ---------------------------------------------------------------------------------------------
// Add device: the three entry points
// ---------------------------------------------------------------------------------------------

@Composable
fun AddDeviceDialog(
    onScanQr: () -> Unit,
    onPasteLink: () -> Unit,
    onManual: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_add_device)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AddDeviceOption(
                    icon = Icons.Rounded.QrCodeScanner,
                    title = stringResource(R.string.mf_scan_qr_title),
                    subtitle = stringResource(R.string.mf_scan_qr_sub),
                    tag = "add_device_scan",
                    onClick = onScanQr,
                )
                AddDeviceOption(
                    icon = Icons.Rounded.ContentPaste,
                    title = stringResource(R.string.mf_paste_link_title),
                    subtitle = stringResource(R.string.mf_paste_link_sub),
                    tag = "add_device_paste",
                    onClick = onPasteLink,
                )
                AddDeviceOption(
                    icon = Icons.Rounded.Keyboard,
                    title = stringResource(R.string.mf_manual_title),
                    subtitle = stringResource(R.string.mf_manual_sub),
                    tag = "add_device_manual",
                    onClick = onManual,
                )
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
    )
}

@Composable
private fun AddDeviceOption(
    icon: ImageVector,
    title: String,
    subtitle: String,
    tag: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** [onSubmit] returns an error message, or null when the link was accepted and the confirmation opened. */
@Composable
fun PastePairingLinkDialog(
    onSubmit: (String) -> String?,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val shownError = error

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_paste_link_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = text,
                    onValueChange = {
                        text = it
                        error = null
                    },
                    label = { Text(stringResource(R.string.mf_pairing_link)) },
                    placeholder = { Text("meshfiles://pair?...") },
                    minLines = 3,
                    maxLines = 5,
                    isError = shownError != null,
                    supportingText = if (shownError != null) ({ Text(shownError) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("pair_link_input"),
                )
                TextButton(
                    onClick = {
                        val pasted = readClipboardText(context)
                        if (pasted != null) {
                            text = pasted
                            error = null
                        } else {
                            error = context.getString(R.string.mf_clipboard_empty)
                        }
                    },
                ) {
                    Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.mf_paste_clipboard))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onSubmit(text)
                    error = result
                    if (result == null) onDismiss()
                },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("pair_link_continue"),
            ) { Text(stringResource(R.string.mf_continue)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
    )
}

private fun readClipboardText(context: Context): String? = runCatching {
    val manager = context.getSystemService(ClipboardManager::class.java)
    manager?.primaryClip
        ?.takeIf { it.itemCount > 0 }
        ?.getItemAt(0)
        ?.coerceToText(context)
        ?.toString()
        ?.takeIf { it.isNotBlank() }
}.getOrNull()

/** [onSubmit] returns an error message, or null when the confirmation was opened. */
@Composable
fun ManualPairingDialog(
    onSubmit: (alias: String, address: String, port: String, token: String) -> String?,
    onDismiss: () -> Unit,
) {
    var address by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("8440") }
    var alias by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_enter_manual_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it.trim(); error = null },
                    label = { Text(stringResource(R.string.mf_magicdns_or_ip)) },
                    placeholder = { Text("100.x.y.z / phone.tail1234.ts.net") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("manual_address_input"),
                )
                OutlinedTextField(
                    value = port,
                    onValueChange = { port = it.filter(Char::isDigit).take(5); error = null },
                    label = { Text(stringResource(R.string.mf_port)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("manual_port_input"),
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it; error = null },
                    label = { Text(stringResource(R.string.mf_name_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("manual_alias_input"),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim(); error = null },
                    label = { Text(stringResource(R.string.mf_auth_token)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("manual_token_input"),
                )
                error?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val result = onSubmit(alias, address, port, token)
                    error = result
                    if (result == null) onDismiss()
                },
                enabled = address.isNotBlank() && port.isNotBlank() && token.isNotBlank(),
                modifier = Modifier.testTag("manual_continue"),
            ) { Text(stringResource(R.string.mf_continue)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) } },
    )
}

// ---------------------------------------------------------------------------------------------
// Confirmation after scan / paste / deep link / manual entry
// ---------------------------------------------------------------------------------------------

/**
 * Nothing is saved until the user presses the confirm button. An existing peer is only replaced when the
 * button says "Replace"; our own link can never be saved.
 */
@Composable
fun PairingConfirmDialog(
    draft: PairingDraft,
    peers: List<MeshNode>,
    onConfirm: (alias: String) -> Unit,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
) {
    val link = draft.link
    val outcome = draft.outcome
    var alias by remember(link) { mutableStateOf(link.alias) }
    var aliasEdited by remember(link) { mutableStateOf(false) }

    // Prefer the name the device reports itself, unless the user already typed one.
    val detectedAlias = (outcome as? ProbeOutcome.Reachable)?.health?.alias
    LaunchedEffect(detectedAlias) {
        if (detectedAlias != null && !aliasEdited) alias = detectedAlias
    }

    val conflict = remember(link, alias, peers, draft.selfAddresses, draft.selfPort) {
        PairingConflictDetector.detect(link, alias, peers, draft.selfAddresses, draft.selfPort)
    }
    val replacing = conflict is PairingConflict.ExistingPeer
    val offline = outcome is ProbeOutcome.Unreachable
    val canSave = outcome != null &&
        outcome !is ProbeOutcome.Unauthorized &&
        conflict !is PairingConflict.OwnDevice &&
        alias.isNotBlank()
    val confirmLabel = stringResource(
        when {
            replacing && offline -> R.string.mf_replace_offline
            replacing -> R.string.mf_replace
            offline -> R.string.mf_save_offline
            else -> R.string.mf_save
        },
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mf_add_device)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.mf_pair_trust_note),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = alias,
                    onValueChange = {
                        alias = it.take(64)
                        aliasEdited = true
                    },
                    label = { Text(stringResource(R.string.mf_device_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("pair_alias_input"),
                )
                link.host?.let { PairInfoRow(stringResource(R.string.mf_magicdns), it) }
                link.ip?.let { PairInfoRow("IP", it) }
                PairInfoRow(stringResource(R.string.mf_port), link.port.toString())
                ProbeStatus(outcome)
                ConflictNotice(conflict)
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(alias) },
                enabled = canSave,
                modifier = Modifier.testTag("pair_confirm_button"),
            ) { Text(confirmLabel) }
        },
        dismissButton = {
            Row {
                if (outcome is ProbeOutcome.Unreachable || outcome is ProbeOutcome.Unauthorized) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.mf_retry)) }
                }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_cancel)) }
            }
        },
    )
}

@Composable
private fun PairInfoRow(label: String, value: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(72.dp),
        )
        Text(
            value,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ProbeStatus(outcome: ProbeOutcome?) {
    when (outcome) {
        null -> Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
            Text(stringResource(R.string.mf_checking_connection), style = MaterialTheme.typography.bodySmall)
        }

        is ProbeOutcome.Reachable -> Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            val name = outcome.health.alias?.let { "$it · " }.orEmpty()
            Text(
                stringResource(R.string.mf_connected_latency, name, outcome.health.latencyMs),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = StatusOnline,
            )
            if (outcome.usedFallback) {
                Text(
                    stringResource(R.string.mf_magicdns_fallback_note),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is ProbeOutcome.Unauthorized -> Text(
            stringResource(R.string.mf_token_rejected_note),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
        )

        is ProbeOutcome.Unreachable -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                stringResource(R.string.mf_cant_reach_title),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.error,
            )
            Text(
                stringResource(R.string.mf_cant_reach_body),
                style = MaterialTheme.typography.bodySmall,
            )
            outcome.attempts.forEach { attempt ->
                Text(
                    "${attempt.address}: ${attempt.reason}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConflictNotice(conflict: PairingConflict?) {
    val message = when (conflict) {
        null -> return
        is PairingConflict.OwnDevice -> stringResource(R.string.mf_conflict_own)
        is PairingConflict.ExistingPeer -> when (conflict.reason) {
            ConflictReason.SAME_ADDRESS ->
                stringResource(R.string.mf_conflict_same_addr, conflict.peer.alias)
            ConflictReason.SAME_ALIAS ->
                stringResource(R.string.mf_conflict_same_alias, conflict.peer.alias, conflict.peer.address)
        }
    }
    val isError = conflict is PairingConflict.OwnDevice
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isError) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Text(
            message,
            style = MaterialTheme.typography.bodySmall,
            color = if (isError) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onTertiaryContainer,
            modifier = Modifier.padding(10.dp),
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Our own QR code
// ---------------------------------------------------------------------------------------------

/**
 * Shows this device's pairing QR. The window is marked secure (no screenshots or screen recording),
 * because the code contains the auth token; use "Copy link" to send it deliberately.
 */
@Composable
fun ShowPairingQrDialog(
    state: LocalPairingUi,
    serverRunning: Boolean,
    onRefresh: () -> Unit,
    onCopyLink: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(Unit) { onRefresh() }
    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text(stringResource(R.string.mf_pair_another_title)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val pairing = state.pairing
                when {
                    pairing != null -> {
                        val uri = pairing.link.toUri()
                        val matrix = remember(uri) { runCatching { QrMatrix.encode(uri) }.getOrNull() }
                        if (matrix != null) {
                            QrCodeImage(
                                matrix = matrix,
                                modifier = Modifier
                                    .widthIn(max = 280.dp)
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp)),
                            )
                        } else {
                            Text(stringResource(R.string.mf_qr_draw_error), color = MaterialTheme.colorScheme.error)
                        }
                        Text(
                            pairing.link.alias,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            pairing.link.host?.let { PairInfoRow(stringResource(R.string.mf_magicdns), it) }
                            pairing.link.ip?.let { PairInfoRow("IP", it) }
                            PairInfoRow(stringResource(R.string.mf_port), pairing.link.port.toString())
                        }
                        HostSourceNote(pairing.hostSource, state.resolvingHost)
                        if (!serverRunning) {
                            Text(
                                stringResource(R.string.mf_server_off_qr_warn),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Text(
                            stringResource(R.string.mf_qr_token_warn),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    state.detecting -> Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        Text(stringResource(R.string.mf_detecting_ts), style = MaterialTheme.typography.bodySmall)
                    }

                    else -> Text(
                        state.unavailableReason ?: stringResource(R.string.mf_pairing_unavailable),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = onCopyLink,
                enabled = state.pairing != null,
                modifier = Modifier.testTag("pair_qr_copy"),
            ) { Text(stringResource(R.string.mf_copy_link)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.mf_close)) } },
    )
}

@Composable
private fun HostSourceNote(source: HostSource, resolving: Boolean) {
    val text = stringResource(
        when {
            source == HostSource.USER_SET -> R.string.mf_host_src_user
            source == HostSource.REVERSE_DNS -> R.string.mf_host_src_ptr
            resolving -> R.string.mf_host_src_resolving
            else -> R.string.mf_host_src_ip_only
        },
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (source == HostSource.NONE && resolving) {
            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.5.dp)
        }
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Black modules on a white background with a [quietModules]-module quiet zone, whatever the app theme.
 * Every module is a whole number of pixels, so edges stay sharp (no smoothing, no blur).
 */
@Composable
fun QrCodeImage(
    matrix: QrMatrix,
    modifier: Modifier = Modifier,
    quietModules: Int = 4,
) {
    val qrCd = stringResource(R.string.mf_qr_cd)
    Canvas(
        modifier = modifier
            .aspectRatio(1f)
            .semantics { contentDescription = qrCd },
    ) {
        val totalModules = matrix.size + 2 * quietModules
        val module = floor(size.minDimension / totalModules).coerceAtLeast(1f)
        val used = module * totalModules
        val originX = floor((size.width - used) / 2f)
        val originY = floor((size.height - used) / 2f)
        drawRect(color = Color.White, size = size)
        for (y in 0 until matrix.size) {
            var x = 0
            while (x < matrix.size) {
                if (matrix.isDark(x, y)) {
                    var end = x + 1
                    while (end < matrix.size && matrix.isDark(end, y)) end++
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(originX + (x + quietModules) * module, originY + (y + quietModules) * module),
                        size = Size((end - x) * module, module),
                    )
                    x = end
                } else {
                    x++
                }
            }
        }
    }
}
