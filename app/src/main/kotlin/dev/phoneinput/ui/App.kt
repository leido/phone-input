// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.phoneinput.data.CoreStatus
import dev.phoneinput.data.LocalNetwork
import dev.phoneinput.data.Preferences
import dev.phoneinput.data.RemoteRepository
import dev.phoneinput.ui.connect.ConnectScreen
import dev.phoneinput.ui.control.ControlScreen
import dev.phoneinput.ui.settings.SettingsScreen
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable object Connect
@Serializable data class Control(val deviceId: String)
@Serializable object SettingsRoute
@Serializable object HelpRoute
@Serializable object AboutRoute

/**
 * Three screens (design §4). With exactly one PC online, the app opens
 * straight on its pad: the start destination is decided once the core is up.
 */
@Composable
fun App(bridge: RemoteRepository, preferences: Preferences, pairingLinks: Flow<String>) {
    val nav = rememberNavController()
    val status by bridge.status.collectAsStateWithLifecycle()
    val devices by bridge.devices.collectAsStateWithLifecycle()
    val localNetwork = rememberLocalNetworkAccess()

    // Hold the first frame until the core says what's online, so Connect never flashes.
    var start by remember { mutableStateOf<Any?>(null) }
    LaunchedEffect(status, devices) {
        if (start == null && status is CoreStatus.Running) {
            val online = devices.filter { it.online }
            start = if (online.size == 1) Control(online.single().id) else Connect
        }
    }
    val startRoute = start ?: run {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface))
        return
    }

    // Backing out of the pad means "leave me on the list": Connect then stops opening the pad by itself.
    var holdConnect by rememberSaveable { mutableStateOf(false) }

    NavHost(nav, startDestination = startRoute) {
        composable<Connect> {
            ConnectScreen(
                bridge = bridge,
                pairingLinks = pairingLinks,
                localNetwork = localNetwork,
                autoOpen = !holdConnect,
                onOpen = { holdConnect = false; nav.navigate(Control(it)) { launchSingleTop = true } },
                onSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
            )
        }
        composable<Control> { entry ->
            val route = entry.toRoute<Control>()
            ControlScreen(
                pcId = route.deviceId,
                bridge = bridge,
                prefs = preferences,
                localNetwork = localNetwork,
                onLeave = { holdConnect = true; nav.leaveControl() },
                onSettings = { nav.navigate(SettingsRoute) { launchSingleTop = true } },
            )
        }
        composable<SettingsRoute> {
            SettingsScreen(
                preferences,
                onBack = { nav.popBackStack() },
                onHelp = { nav.navigate(HelpRoute) { launchSingleTop = true } },
                onAbout = { nav.navigate(AboutRoute) { launchSingleTop = true } },
            )
        }
        composable<HelpRoute> { dev.phoneinput.ui.settings.HelpScreen(onBack = { nav.popBackStack() }) }
        composable<AboutRoute> { dev.phoneinput.ui.settings.AboutScreen(onBack = { nav.popBackStack() }) }
    }
}

/** Whether this app may talk to the LAN (Android 17+), with the means to ask; refreshed on every resume. */
class LocalNetworkAccess(
    val granted: Boolean,
    /** The system prompt was answered no at least once: asking again does nothing, so offer the settings. */
    val deniedBefore: Boolean,
    val ask: () -> Unit,
    val openSettings: () -> Unit,
)

@Composable
private fun rememberLocalNetworkAccess(): LocalNetworkAccess {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(LocalNetwork.granted(context)) }
    var deniedBefore by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        if (!result) deniedBefore = true
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) granted = LocalNetwork.granted(context) }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Ask once on first launch, as the system prompt; afterwards from the banner.
    LaunchedEffect(Unit) { if (LocalNetwork.needed() && !granted) launcher.launch(LocalNetwork.PERMISSION) }
    val openSettings: () -> Unit = {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
    return LocalNetworkAccess(granted, deniedBefore, ask = { launcher.launch(LocalNetwork.PERMISSION) }, openSettings = openSettings)
}

/** Leaving the control screen: back to the list, or to it fresh when the pad was the start. */
private fun NavHostController.leaveControl() {
    if (!popBackStack()) navigate(Connect) { popUpTo<Control> { inclusive = true } }
}
