// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.control

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import android.app.Activity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.phoneinput.R
import dev.phoneinput.data.Handedness
import dev.phoneinput.data.PcDevice
import dev.phoneinput.data.Preferences
import dev.phoneinput.data.RemoteRepository
import dev.phoneinput.data.Settings
import dev.phoneinput.data.WakeState
import dev.phoneinput.feature.remote.RemoteAccess
import dev.phoneinput.feature.touchpad.PadIntent
import dev.phoneinput.feature.touchpad.ScrollDirection
import dev.phoneinput.ui.Haptic
import dev.phoneinput.ui.Haptics
import dev.phoneinput.ui.KeepScreenOn
import dev.phoneinput.ui.components.Banner
import dev.phoneinput.ui.components.IconAction
import dev.phoneinput.ui.components.Pad
import dev.phoneinput.ui.components.StatusStrip
import dev.phoneinput.ui.rememberTouchedRecently

/**
 * The control screen (design §6, one layout): a status strip with a back
 * arrow, the pad, and a keyboard button over the pad's bottom-right corner
 * that is the only way into the keyboard. While the keyboard is open, the
 * typing field sits above the pad and the key rows under it; back returns to
 * the computer list.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ControlScreen(
    pcId: String,
    bridge: RemoteRepository,
    prefs: Preferences,
    localNetwork: dev.phoneinput.ui.LocalNetworkAccess,
    onLeave: () -> Unit,
    onSettings: () -> Unit,
) {
    val vm: ControlViewModel = viewModel(key = "control-$pcId", factory = ControlViewModel.factory(bridge, prefs, pcId))
    val settings by vm.settings.collectAsStateWithLifecycle()
    val device by vm.device.collectAsStateWithLifecycle()
    val access by vm.access.collectAsStateWithLifecycle()
    val keyboardOpen by vm.keyboardOpen.collectAsStateWithLifecycle()
    val mods by vm.mods.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    // The typing field: a buffer the user sends (buffered typing), or a mirror of what already
    // went to the PC (live typing). Owned by the view model, which moves its cursor with the PC's.
    val typed by vm.echo.collectAsStateWithLifecycle()

    val touched = rememberTouchedRecently()
    val recent = rememberTouchedRecently(timeoutMs = 10_000L) // the strip and ⤡ fade after this (design §6)
    KeepScreenOn(settings.keepAwake && touched)

    DisposableEffect(Unit) {
        onDispose { vm.input.releaseAll() }
    }
    // Live typing: the mirror's base may move whenever the keyboard is closed and the user
    // deals with the PC directly; the field starts empty when it opens again.
    LaunchedEffect(live, keyboardOpen) {
        if (!keyboardOpen) vm.clearEcho()
    }
    // While the pad is alone, the navigation bar is hidden stickily: Android lifts its 200 dp limit
    // on system-gesture exclusion only then, so the whole pad keeps its edges. The keyboard gets
    // the bar back (the IME sits on it).
    val view = LocalView.current
    DisposableEffect(view, keyboardOpen) {
        val window = (view.context as? Activity)?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        if (!keyboardOpen) {
            bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars?.hide(WindowInsetsCompat.Type.navigationBars())
        } else {
            bars?.show(WindowInsetsCompat.Type.navigationBars())
        }
        onDispose { bars?.show(WindowInsetsCompat.Type.navigationBars()) }
    }
    // A back that follows right after the system took a gesture away from the pad was an edge
    // swipe, not "leave": swallow it (the 200 dp limit on gesture exclusion leaves the pad's
    // middle edges to the system, see below).
    var padStolenAt by remember { mutableStateOf(0L) }
    val onBack: () -> Unit = { vm.onBack(onLeave) }
    BackHandler(enabled = true) {
        if (android.os.SystemClock.uptimeMillis() - padStolenAt < BACK_AFTER_STEAL_MS) {
            dev.phoneinput.DebugLog.log("back swallowed after a stolen pad gesture")
        } else {
            onBack()
        }
    }

    val d = device
    if (d == null) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp)) {
            Text(stringResource(R.string.settings_back), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onLeave) { Text(stringResource(R.string.action_switch_computer)) }
        }
        return
    }

    val enabled = d.online && access == RemoteAccess.Allowed && d.acceptsInput
    LaunchedEffect(enabled, d.link, access, d.gestures, d.acceptsInput) {
        dev.phoneinput.DebugLog.log("state online=${d.online} access=$access acceptsInput=${d.acceptsInput} gestures=${d.gestures} -> enabled=$enabled")
    }
    val scrollDirection = if (settings.traditionalScroll) ScrollDirection.Traditional else ScrollDirection.Natural
    val onPadIntent: (PadIntent) -> Unit = { raw ->
        val intent = if (raw is PadIntent.Scroll) {
            val (dx, dy) = scrollDirection.apply(raw.dx, raw.dy)
            PadIntent.Scroll(dx, dy)
        } else {
            raw
        }
        if (intent !is PadIntent.TouchMove && intent !is PadIntent.TouchDown) dev.phoneinput.DebugLog.log("intent $intent")
        if (intent is PadIntent.Cancelled) padStolenAt = android.os.SystemClock.uptimeMillis()
        // A click on the PC moves its cursor or focus to where the field can't follow.
        if (intent is PadIntent.Click || intent is PadIntent.ButtonDown) vm.clearEcho()
        vm.input.onPadIntent(intent)
    }

    // Input focus stays in the field the whole time the keyboard is open (design §7.3).
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var fieldFocused by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(keyboardOpen) {
        if (keyboardOpen) {
            focusRequester.requestFocus()
            keyboard?.show()
        } else {
            keyboard?.hide()
        }
    }
    // The fuse: if focus is ever lost while the IME is up, take it back.
    LaunchedEffect(fieldFocused, imeVisible, keyboardOpen) {
        if (keyboardOpen && !fieldFocused && imeVisible) focusRequester.requestFocus()
    }
    // One state, not two pages: when the IME goes away (its own hide button, mostly), the field
    // and the key rows go with it. The IME takes a moment to come up, so only close once it was seen.
    var imeSeen by remember { mutableStateOf(false) }
    LaunchedEffect(keyboardOpen, imeVisible) {
        if (!keyboardOpen) {
            imeSeen = false
        } else if (imeVisible) {
            imeSeen = true
        } else if (imeSeen) {
            vm.closeKeyboard()
        }
    }

    val stripAlpha by animateFloatAsState(if (recent) 1f else 0.25f, tween(if (recent) 150 else 300), label = "strip")

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val shortScreen = maxHeight < 720.dp
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                // With the bar hidden the home-gesture strip is still the system's: stay above it.
                .windowInsetsPadding(WindowInsets.mandatorySystemGestures)
                // Edge swipes over the pad and the keys are the pad's, not the system's (design §8.3).
                .systemGestureExclusion(),
        ) {
            StatusStrip(
                device = d,
                waitingForApproval = access == RemoteAccess.Denied,
                modifier = Modifier.graphicsLayer { alpha = stripAlpha },
                leading = {
                    IconAction(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.action_back_to_computers), onBack)
                },
                onClick = onLeave,
                onLongClick = onSettings,
            )
            dev.phoneinput.ui.components.LocalNetworkBanner(localNetwork)
            StatusBanner(d, access, onWake = vm::wake, onSwitch = onLeave)
            if (keyboardOpen) {
                dev.phoneinput.ui.components.TypeField(
                    device = d,
                    typed = typed,
                    enabled = enabled,
                    maxLines = if (shortScreen) 3 else 5,
                    focusRequester = focusRequester,
                    onFocusChanged = { fieldFocused = it },
                    onTypingChange = { _, after -> vm.onTypingChange(after) },
                    onSend = {
                        if (live || typed.text.isEmpty()) {
                            // Live: the text is already on the PC; this is Enter.
                            vm.sendEnter()
                        } else {
                            vm.sendTyped(typed.text)
                            vm.clearEcho()
                        }
                    },
                    onBackspaceOnEmpty = vm::backspaceOnEmptyField,
                    live = live,
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(8.dp)) {
                Pad(
                    sensitivity = settings.touchpadSpeed,
                    gestures = d.gestures,
                    enabled = enabled,
                    haptics = settings.haptics,
                    edgeProtection = settings.edgeProtection,
                    modifier = Modifier.fillMaxSize(),
                    onIntent = onPadIntent,
                )
                if (!keyboardOpen) {
                    // The only way into the keyboard (design §6.1): a button over the pad's bottom-right corner.
                    FloatingAction(
                        icon = Icons.Outlined.Keyboard,
                        label = stringResource(R.string.fab_keyboard),
                        container = MaterialTheme.colorScheme.secondaryContainer,
                        content = MaterialTheme.colorScheme.onSecondaryContainer,
                        size = 56.dp,
                        elevated = true,
                        modifier = Modifier.align(if (settings.handedness == Handedness.Left) Alignment.BottomStart else Alignment.BottomEnd).padding(16.dp),
                    ) { vm.openKeyboard() }
                }
            }
            if (keyboardOpen) {
                dev.phoneinput.ui.components.KeyRows(
                    mods = mods,
                    enabled = enabled,
                    handedness = settings.handedness,
                    onToggleMod = vm::toggleMod,
                    onPressKey = vm::press,
                )
            }
        }
    }
}

/** What's wrong, when something is: offline (with Wake), waiting for approval, or a PC too old. */
/** How soon after the system stole a pad gesture a back press counts as that swipe's doing. */
private const val BACK_AFTER_STEAL_MS = 1_000L

@Composable
private fun StatusBanner(d: PcDevice, access: RemoteAccess, onWake: () -> Unit, onSwitch: () -> Unit) {
    val pad = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
    when {
        !d.online && d.wakeState == WakeState.TimedOut ->
            Banner(stringResource(R.string.wake_timeout, d.name), pad, action = { TextButton(onClick = onWake) { Text(stringResource(R.string.action_wake)) } })
        !d.online ->
            Banner(stringResource(R.string.banner_offline, d.name), pad, action = {
                if (d.canWake) TextButton(onClick = onWake) { Text(stringResource(R.string.action_wake)) }
            })
        access == RemoteAccess.Denied ->
            Banner(stringResource(R.string.banner_denied_text, d.name), pad, action = { TextButton(onClick = onSwitch) { Text(stringResource(R.string.action_switch_computer)) } })
        access == RemoteAccess.Unsupported ->
            Banner(stringResource(R.string.banner_unsupported, d.name), pad)
    }
}

/** A square button with an icon over the pad: the keyboard button. */
@Composable
private fun FloatingAction(
    icon: ImageVector,
    label: String,
    container: Color,
    content: Color,
    size: Dp,
    modifier: Modifier = Modifier,
    elevated: Boolean = false,
    onClick: () -> Unit,
) {
    val view = LocalView.current
    Surface(
        shape = if (elevated) RoundedCornerShape(16.dp) else CircleShape,
        color = container,
        contentColor = content,
        shadowElevation = if (elevated) 4.dp else 0.dp,
        border = if (elevated) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .size(size)
            .semantics { role = Role.Button; contentDescription = label },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clickable(role = Role.Button) {
                    Haptics.tick(view, Haptic.Tick)
                    onClick()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(size / 2))
        }
    }
}
