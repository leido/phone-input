// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.connect

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.phoneinput.R
import dev.phoneinput.data.CoreStatus
import dev.phoneinput.data.PcDevice
import dev.phoneinput.data.PcLink
import dev.phoneinput.data.RemoteRepository
import dev.phoneinput.data.WakeState
import dev.phoneinput.ui.components.IconAction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** The device list and pairing (design §4.1). Only shown with several PCs or on first use. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ConnectScreen(
    bridge: RemoteRepository,
    pairingLinks: Flow<String>,
    localNetwork: dev.phoneinput.ui.LocalNetworkAccess,
    autoOpen: Boolean,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
) {
    val status by bridge.status.collectAsStateWithLifecycle()
    val devices by bridge.devices.collectAsStateWithLifecycle()
    var link by rememberSaveable { mutableStateOf("") }
    var pairing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var forget by remember { mutableStateOf<PcDevice?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    var awaitOnline by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(devices.isEmpty()) { if (devices.isEmpty()) adding = true }
    val scope = rememberCoroutineScope()
    val failedText = stringResource(R.string.connect_pair_failed, "%s")
    val errTimeout = stringResource(R.string.pair_error_timeout)
    val errNotPairing = stringResource(R.string.pair_error_not_pairing)
    val errUnreachable = stringResource(R.string.pair_error_unreachable)
    val errBadLink = stringResource(R.string.pair_error_bad_link)

    /** Whether the user did anything on this screen since it opened; then it stops opening pads by itself. */
    var acted by rememberSaveable { mutableStateOf(false) }

    // One PC and nothing done here: its pad opens the moment it is online (design §4), whether that is
    // right after launch, after pairing, or after the link dropped while the screen was off.
    LaunchedEffect(awaitOnline, autoOpen, acted, scanning, devices, adding) {
        val online = devices.filter { it.online }
        val wantsOpen = awaitOnline || autoOpen
        if (wantsOpen && !acted && !scanning && (!adding || devices.isEmpty()) && online.size == 1) {
            awaitOnline = false
            acted = true
            onOpen(online.single().id)
        }
    }

    fun pair(text: String) {
        pairing = true
        scope.launch {
            try {
                bridge.pair(text)
                message = null
                awaitOnline = true
            } catch (e: Exception) {
                val reason = when (e) {
                    is app.nectarlink.core.NectarlinkException.Timeout -> errTimeout
                    is app.nectarlink.core.NectarlinkException.NotPairing -> errNotPairing
                    is app.nectarlink.core.NectarlinkException.Offline -> errUnreachable
                    is app.nectarlink.core.NectarlinkException.InvalidPairingLink -> errBadLink
                    else -> e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                }
                message = failedText.format(reason)
            }
            pairing = false
        }
    }
    LaunchedEffect(pairingLinks) { pairingLinks.collect { link = it; pair(it) } }

    if (scanning) {
        QrScanScreen(onLink = { scanning = false; link = it; pair(it) }, onClose = { scanning = false })
        return
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.connect_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            IconAction(Icons.Outlined.Settings, stringResource(R.string.action_settings), onSettings)
        }
        dev.phoneinput.ui.components.LocalNetworkBanner(localNetwork)
        when (val s = status) {
            CoreStatus.Starting -> Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.connect_starting), style = MaterialTheme.typography.bodyMedium)
            }
            is CoreStatus.Failed -> Text(stringResource(R.string.connect_failed, s.reason), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 8.dp))
            CoreStatus.Running -> {}
        }

        if (devices.isEmpty() && status == CoreStatus.Running) {
            Text(stringResource(R.string.connect_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 12.dp))
        }
        for (d in devices) {
            DeviceCard(
                d,
                Modifier.fillMaxWidth().padding(vertical = 5.dp),
                settling = !d.online && bridge.justStarted(),
                onClick = { acted = true; onOpen(d.id) },
                onLongClick = { acted = true; forget = d },
            )
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp)) }

        Spacer(Modifier.weight(1f))

        // Add a computer: a pairing link from the PC's QR code, pasted or opened by a scanner.
        // With PCs paired, the card is folded down to its title until tapped.
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.fillMaxWidth().combinedClickable { acted = true; adding = !adding },
        ) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.connect_add), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (devices.isNotEmpty()) Icon(if (adding) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                }
                if (!adding) return@Column
                Text(stringResource(R.string.connect_add_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                OutlinedTextField(
                    value = link,
                    onValueChange = { acted = true; link = it },
                    label = { Text(stringResource(R.string.connect_pair_link)) },
                    singleLine = true,
                    enabled = !pairing && status == CoreStatus.Running,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { acted = true; scanning = true },
                        enabled = !pairing && status == CoreStatus.Running,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.connect_scan), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Button(
                        onClick = { pair(link) },
                        enabled = !pairing && link.isNotBlank() && status == CoreStatus.Running,
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    ) {
                        if (pairing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                        }
                        Text(if (pairing) stringResource(R.string.connect_pairing) else stringResource(R.string.connect_pair), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Text(
            stringResource(R.string.connect_auto),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        )
    }

    forget?.let { d ->
        AlertDialog(
            onDismissRequest = { forget = null },
            title = { Text(stringResource(R.string.connect_unpair)) },
            text = { Text(stringResource(R.string.connect_unpair_confirm, d.name)) },
            confirmButton = {
                TextButton(onClick = { scope.launch { bridge.unpair(d.id) }; forget = null }) { Text(stringResource(R.string.action_forget)) }
            },
            dismissButton = { TextButton(onClick = { forget = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeviceCard(d: PcDevice, modifier: Modifier = Modifier, settling: Boolean = false, onClick: () -> Unit, onLongClick: () -> Unit) {
    val online = d.online
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (online) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (online) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        modifier = modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            OsIcon(d.os, Modifier.size(44.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(d.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                val sub = buildList {
                    if (d.os.isNotEmpty()) add(d.os.replaceFirstChar { it.uppercase() })
                    (d.link as? PcLink.Online)?.let { add(stringResource(R.string.status_rtt_ms, it.rttMs.toInt())) }
                }
                Text(
                    sub.joinToString(" · ") + if (d.model != null) " · ${d.model}" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.9f),
                    maxLines = 1,
                )
            }
            StatusPill(d, settling)
        }
    }
}

@Composable
private fun StatusPill(d: PcDevice, settling: Boolean) {
    val (text, emphasized) = when {
        d.online -> stringResource(R.string.connect_online) to true
        settling -> stringResource(R.string.connect_connecting) to false
        d.wakeState == WakeState.Waking -> stringResource(R.string.wake_waking, d.name) to false
        d.canWake -> stringResource(R.string.connect_wakeable) to false
        else -> stringResource(R.string.connect_offline) to false
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = if (emphasized) MaterialTheme.colorScheme.primary.copy(alpha = 0.3f) else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (emphasized) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}

@Composable
private fun OsIcon(os: String, modifier: Modifier = Modifier) {
    val icon: ImageVector = Icons.Outlined.DesktopWindows
    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = modifier) {
        Box(contentAlignment = Alignment.Center) { Icon(icon, contentDescription = null) }
    }
}
