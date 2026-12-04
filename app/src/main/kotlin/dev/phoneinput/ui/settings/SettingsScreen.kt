// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.phoneinput.BuildConfig
import dev.phoneinput.R
import dev.phoneinput.data.Handedness
import dev.phoneinput.data.Preferences
import dev.phoneinput.ui.components.IconAction
import kotlinx.coroutines.launch

/** Speed, handedness, haptics, keep-awake, edge protection, hints (design §8.5, §10). */
@Composable
fun SettingsScreen(prefs: Preferences, onBack: () -> Unit, onHelp: () -> Unit, onAbout: () -> Unit) {
    val settings by prefs.settings.collectAsStateWithLifecycle(initialValue = dev.phoneinput.data.Settings())
    val scope = rememberCoroutineScope()
    var speedLabel by remember { mutableStateOf<Float?>(null) }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.settings_back), onBack)
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.headlineSmall)
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            // Speed: a slider with the value next to it; the pad's sensitivity (0.5× – 2.5×).
            val speed = speedLabel ?: settings.touchpadSpeed
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.settings_touchpad_speed), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.value_times, "%.1f".format(speed)), style = MaterialTheme.typography.labelLarge)
            }
            Slider(
                value = speed,
                onValueChange = { speedLabel = it },
                onValueChangeFinished = { speedLabel?.let { v -> scope.launch { prefs.setSpeed(v) } }; speedLabel = null },
                valueRange = 0.5f..2.5f,
                steps = 19,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 0.dp),
            )
            HorizontalDivider()

            SwitchRow(stringResource(R.string.settings_traditional_scroll), stringResource(R.string.settings_traditional_scroll_desc), settings.traditionalScroll) { scope.launch { prefs.setTraditionalScroll(it) } }
            SwitchRow(stringResource(R.string.settings_live_text), stringResource(R.string.settings_live_text_desc), settings.liveText) { scope.launch { prefs.setLiveText(it) } }
            if (!settings.liveText) {
                SwitchRow(stringResource(R.string.settings_paste_text), stringResource(R.string.settings_paste_text_desc), settings.pasteText) { scope.launch { prefs.setPasteText(it) } }
            }
            SwitchRow(stringResource(R.string.settings_haptics), null, settings.haptics) { scope.launch { prefs.setHaptics(it) } }
            SwitchRow(
                stringResource(R.string.settings_keep_awake),
                stringResource(R.string.settings_keep_awake_desc),
                settings.keepAwake,
            ) { scope.launch { prefs.setKeepAwake(it) } }
            SwitchRow(
                stringResource(R.string.settings_edge_protection),
                stringResource(R.string.settings_edge_protection_desc),
                settings.edgeProtection,
            ) { scope.launch { prefs.setEdgeProtection(it) } }
            HorizontalDivider()

            // Handedness: two text buttons.
            Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.settings_handedness), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.settings_handedness_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val chosen = MaterialTheme.colorScheme.secondaryContainer
                TextButton(onClick = { scope.launch { prefs.setHandedness(Handedness.Right) } }, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(containerColor = if (settings.handedness == Handedness.Right) chosen else androidx.compose.ui.graphics.Color.Transparent)) {
                    Text(stringResource(R.string.settings_handedness_right))
                }
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = { scope.launch { prefs.setHandedness(Handedness.Left) } }, colors = androidx.compose.material3.ButtonDefaults.textButtonColors(containerColor = if (settings.handedness == Handedness.Left) chosen else androidx.compose.ui.graphics.Color.Transparent)) {
                    Text(stringResource(R.string.settings_handedness_left))
                }
            }
            HorizontalDivider()

            HorizontalDivider()
            HorizontalDivider()
            // Help and the licenses are screens of their own.
            LinkRow(stringResource(R.string.help_title)) { onHelp() }
            LinkRow(stringResource(R.string.about_title)) { onAbout() }
            HorizontalDivider()
            Text(
                stringResource(R.string.settings_about_text, BuildConfig.VERSION_NAME),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 12.dp),
            )
        }
    }
}

@Composable
private fun LinkRow(title: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onClick() }.padding(vertical = 4.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        androidx.compose.material3.Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
    }
}

@Composable
private fun SwitchRow(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange, modifier = Modifier.semantics { role = Role.Switch })
    }
}
