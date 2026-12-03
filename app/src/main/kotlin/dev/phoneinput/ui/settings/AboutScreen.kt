// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import dev.phoneinput.BuildConfig
import dev.phoneinput.R
import dev.phoneinput.ui.components.IconAction

/**
 * About and open-source licenses (GPL-3.0-or-later §5, §6: the notice, the
 * license texts and where the source is). The texts are bundled as assets.
 */
@Composable
fun AboutScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val notices = remember { context.assets.open("NOTICES.txt").bufferedReader().use { it.readText() } }
    val gpl = remember { context.assets.open("LICENSE-GPL-3.0.txt").bufferedReader().use { it.readText() } }
    val mpl = remember { context.assets.open("LICENSE-MPL-2.0.txt").bufferedReader().use { it.readText() } }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.settings_back), onBack) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(stringResource(R.string.about_title), style = MaterialTheme.typography.headlineSmall)
            Text(stringResource(R.string.settings_about_text, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            TextButton(onClick = { ContextCompat.startActivity(context, android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(SOURCE_URL)), null) }) {
                Text(SOURCE_URL)
            }
            HorizontalDivider()
            Text(notices, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace, modifier = Modifier.padding(vertical = 12.dp))
            HorizontalDivider()
            LicenseText("GNU General Public License, version 3", gpl)
            LicenseText("Mozilla Public License 2.0 (the Rust core)", mpl)
        }
    }
}

@Composable
private fun LicenseText(title: String, text: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
    Text(text, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
    HorizontalDivider(Modifier.padding(top = 14.dp))
}

/** Where the corresponding source of this build lives. */
const val SOURCE_URL = "https://github.com/leido/phone-input"
