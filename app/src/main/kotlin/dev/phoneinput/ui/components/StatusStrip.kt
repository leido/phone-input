// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phoneinput.R
import dev.phoneinput.data.PcDevice
import dev.phoneinput.data.WakeState
import dev.phoneinput.ui.Haptic
import dev.phoneinput.ui.Haptics

/** Connection dot + PC name + RTT: the strip above the pad (design §6.1). Tap switches PC, long-press opens settings. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun StatusStrip(
    device: PcDevice,
    waitingForApproval: Boolean,
    modifier: Modifier = Modifier,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    val rtt = device.rttMs
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Surface(
            shape = CircleShape,
            color = if (device.online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(10.dp),
        ) {}
        Spacer(Modifier.width(10.dp))
        Text(device.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        when {
            !device.online && device.wakeState == WakeState.Waking ->
                Text(stringResource(R.string.wake_waking, device.name), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1)
            waitingForApproval ->
                Text(stringResource(R.string.status_waiting_approval), style = MaterialTheme.typography.labelMedium, color = muted, maxLines = 1)
            rtt != null ->
                Text(
                    stringResource(R.string.status_rtt_ms, rtt.toInt()),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (rtt >= 100u) MaterialTheme.colorScheme.error else muted,
                )
        }
        Spacer(Modifier.width(4.dp))
        trailing()
    }
}

/** Android 17's local-network permission, when it isn't granted: nothing on the LAN works without it. */
@Composable
fun LocalNetworkBanner(access: dev.phoneinput.ui.LocalNetworkAccess, modifier: Modifier = Modifier) {
    if (!dev.phoneinput.data.LocalNetwork.needed() || access.granted) return
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(stringResource(dev.phoneinput.R.string.local_network_title), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(dev.phoneinput.R.string.local_network_text), style = MaterialTheme.typography.bodySmall)
                if (access.deniedBefore) {
                    TextButton(onClick = access.openSettings) { Text(stringResource(dev.phoneinput.R.string.local_network_settings)) }
                } else {
                    TextButton(onClick = access.ask) { Text(stringResource(dev.phoneinput.R.string.local_network_allow)) }
                }
            }
        }
    }
}

@Composable
fun IconAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    val view = LocalView.current
    IconButton(onClick = { Haptics.tick(view, Haptic.Tick); onClick() }) {
        Icon(icon, contentDescription = label)
    }
}

/** A message over the pad: offline, denied, unsupported. */
@Composable
fun Banner(text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            action?.invoke()
        }
    }
}
