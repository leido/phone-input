// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dev.phoneinput.ui.App
import dev.phoneinput.ui.theme.PhoneInputTheme
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** One activity: everything is Compose, edge to edge. */
class MainActivity : ComponentActivity() {
    /** A pairing link arrived (from a QR scanner or the browser); the Connect screen takes it. */
    private val pairingLinks = MutableSharedFlow<String>(extraBufferCapacity = 1)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as PhoneInputApp
        setContent {
            PhoneInputTheme {
                App(bridge = app.bridge, preferences = app.preferences, pairingLinks = pairingLinks)
            }
        }
        intent?.takeIf { it.hasPairingLink() }?.let(::handlePairingLink)

        // Discovery runs full speed only while the app is on screen.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.bridge.setScreenInteractive(true)
                try {
                    awaitCancellation()
                } finally {
                    app.bridge.setScreenInteractive(false)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasPairingLink()) handlePairingLink(intent)
    }

    private fun Intent.hasPairingLink() = data?.scheme == "nectarlink" && data.toString().startsWith("nectarlink://pair")

    private fun handlePairingLink(intent: Intent) {
        intent.data?.toString()?.let { link -> lifecycleScope.launch { pairingLinks.emit(link) } }
    }
}
