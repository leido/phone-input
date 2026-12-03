// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.phoneinput.R
import dev.phoneinput.ui.components.IconAction

/** What the pad and the keyboard do, as its own screen (design §11.3). */
@Composable
fun HelpScreen(onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row0 { IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.settings_back), onBack) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Section(stringResource(R.string.help_touchpad_title), stringResource(R.string.help_touchpad_body))
            Section(stringResource(R.string.help_keyboard_title), stringResource(R.string.help_keyboard_body))
            Section(stringResource(R.string.help_paste_title), stringResource(R.string.help_paste_body))
            Section(stringResource(R.string.help_pairing_title), stringResource(R.string.help_pairing_body))
        }
    }
}

@Composable
private fun Section(title: String, body: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider(Modifier.padding(top = 14.dp))
}

@Composable
private fun Row0(content: @Composable () -> Unit) {
    androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { content() }
}

@Suppress("unused")
@Composable
private fun keepRemember() = remember { 0 }
