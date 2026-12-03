// SPDX-License-Identifier: GPL-3.0-or-later
//
// The key rows follow NectarLink's SpecialKeysBar (© Bee / thtbee, GPL-3.0-or-later).
package dev.phoneinput.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.phoneinput.R
import dev.phoneinput.data.Handedness
import dev.phoneinput.feature.remote.ENTER_KEY
import dev.phoneinput.feature.remote.KeyButton
import dev.phoneinput.feature.remote.MODIFIER_KEYS
import dev.phoneinput.feature.remote.SPECIAL_KEYS
import dev.phoneinput.feature.remote.SPECIAL_KEYS_EXTRA
import dev.phoneinput.ui.Haptic
import dev.phoneinput.ui.Haptics

/**
 * Esc/Tab/arrows (page 2 behind ⋯) and the latched modifiers with Enter at
 * the thumb end, right above the IME.
 */
@Composable
fun KeyRows(
    mods: List<String>,
    enabled: Boolean,
    handedness: Handedness,
    onToggleMod: (String) -> Unit,
    onPressKey: (KeyButton) -> Unit,
) {
    var page by rememberSaveable { mutableStateOf(0) }
    val keys = if (page == 0) SPECIAL_KEYS else SPECIAL_KEYS_EXTRA
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (page == 0) {
                Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (k in keys) KeyCap(label = k.label, enabled = enabled, modifier = Modifier.weight(1f).height(40.dp), onClick = { onPressKey(k) })
                }
            } else {
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).height(40.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (k in keys) KeyCap(label = k.label, enabled = enabled, modifier = Modifier.width(56.dp).height(40.dp), onClick = { onPressKey(k) })
                }
            }
            KeyCap(
                label = if (page == 0) "⋯" else "←",
                enabled = enabled,
                selected = page != 0,
                modifier = Modifier.width(48.dp).height(40.dp),
                onClick = { page = if (page == 0) 1 else 0 },
                description = stringResource(R.string.keys_next_page),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // Enter at the thumb end of the row: last for the right hand, first for the left.
            val left = handedness == Handedness.Left
            val order = if (left) MODIFIER_KEYS.reversed() else MODIFIER_KEYS
            val caps = buildList {
                if (left) add(KeyCapSpec.Enter)
                for ((id, label) in order) add(KeyCapSpec.Mod(id, label))
                if (!left) add(KeyCapSpec.Enter)
            }
            for (cap in caps) {
                when (cap) {
                    is KeyCapSpec.Mod -> {
                        val (id, label) = cap.id to cap.label
                        KeyCap(
                            label = label,
                            enabled = enabled,
                            selected = id in mods,
                            modifier = Modifier.weight(1f).height(40.dp),
                            onClick = { onToggleMod(id) },
                            description = if (id in mods) stringResource(R.string.a11y_modifier_latched, label) else label,
                            role = Role.Switch,
                        )
                    }
                    KeyCapSpec.Enter -> KeyCap(
                        label = ENTER_KEY.label,
                        enabled = enabled,
                        modifier = Modifier.weight(1f).height(40.dp),
                        onClick = { onPressKey(ENTER_KEY) },
                    )
                }
            }
        }
    }
}

private sealed interface KeyCapSpec {
    data object Enter : KeyCapSpec
    data class Mod(val id: String, val label: String) : KeyCapSpec
}

/** A key: 40 dp tall, `clickable` (which never takes focus in touch mode), a primary border when latched. */
@Composable
fun KeyCap(
    label: String,
    enabled: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    selected: Boolean = false,
    description: String = label,
    role: Role = Role.Button,
) {
    val view = LocalView.current
    val border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val bg = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface
    val fg = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = MaterialTheme.shapes.small,
        color = bg,
        contentColor = fg,
        border = border,
        modifier = modifier.semantics(mergeDescendants = true) {
            this.role = role
            this.selected = selected
            contentDescription = description
        },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(enabled = enabled, role = role) {
                    Haptics.tick(view, Haptic.Tick)
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
        }
    }
}
