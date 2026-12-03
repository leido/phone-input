// SPDX-License-Identifier: GPL-3.0-or-later
//
// The surface and its pointer handling follow NectarLink's TouchpadSurface
// (© Bee / thtbee, GPL-3.0-or-later); the gesture logic itself lives in the
// pure `TouchpadGestureLogic`, fed here with one frame per touch event.
package dev.phoneinput.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.phoneinput.R
import dev.phoneinput.feature.touchpad.PadIntent
import dev.phoneinput.feature.touchpad.PointerFrame
import dev.phoneinput.feature.touchpad.PointerSample
import dev.phoneinput.feature.touchpad.TouchpadGestureLogic
import dev.phoneinput.feature.touchpad.TouchpadParams
import dev.phoneinput.ui.Haptic
import dev.phoneinput.ui.Haptics
import kotlinx.coroutines.CancellationException

/**
 * The touchpad: one finger moves, taps click, two fingers scroll and
 * right-click, double-tap-and-hold drags, three and four fingers do what a
 * Windows precision touchpad does. The whole surface is kept out of the
 * system's back gesture (design §8); with [edgeProtection] the touch area also
 * stays clear of the system gesture strip.
 */
@Composable
fun Pad(
    modifier: Modifier = Modifier,
    sensitivity: Float,
    gestures: Boolean,
    enabled: Boolean,
    haptics: Boolean,
    edgeProtection: Boolean = false,
    shape: Shape = RoundedCornerShape(28.dp),
    bordered: Boolean = true,
    onIntent: (PadIntent) -> Unit = {},
) {
    val view = LocalView.current
    val density = LocalDensity.current.density
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val params = remember(sensitivity, gestures, density, touchSlop) {
        TouchpadParams(touchSlopPx = touchSlop, density = density, sensitivity = sensitivity, gesturesEnabled = gestures)
    }
    var touchPoint by remember { mutableStateOf<Offset?>(null) }
    var dragging by remember { mutableStateOf(false) }
    val currentOnIntent by rememberUpdatedState(onIntent)
    val hapticsOn by rememberUpdatedState(haptics)
    val padDescription = stringResource(R.string.a11y_pad)

    val logic = remember(params) {
        TouchpadGestureLogic(params) { intent ->
            when (intent) {
                is PadIntent.TouchDown -> touchPoint = Offset(intent.x, intent.y)
                is PadIntent.TouchMove -> touchPoint = Offset(intent.x, intent.y)
                PadIntent.TouchUp -> touchPoint = null
                PadIntent.DragBegin -> {
                    dragging = true
                    if (hapticsOn) Haptics.tick(view, Haptic.Heavy)
                }
                PadIntent.DragEnd -> dragging = false
                is PadIntent.Click -> if (hapticsOn) Haptics.tick(view, Haptic.Click)
                is PadIntent.Gesture -> if (hapticsOn) Haptics.tick(view, Haptic.Tick)
                else -> {}
            }
            currentOnIntent(intent)
        }
    }

    val primary = MaterialTheme.colorScheme.primary
    val gesturePadding = WindowInsets.systemGestures.asPaddingValues()
    val layoutDirection = LocalLayoutDirection.current
    val sideInset = if (edgeProtection) {
        maxOf(gesturePadding.calculateLeftPadding(layoutDirection), gesturePadding.calculateRightPadding(layoutDirection))
    } else 0.dp

    Surface(
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = if (bordered) BorderStroke(width = if (dragging) 2.dp else 1.dp, color = if (dragging) primary else MaterialTheme.colorScheme.outlineVariant) else null,
        modifier = modifier,
    ) {
        Box(Modifier.fillMaxSize()) {
            // The touch area: inset from the system gesture strip when asked.
            Box(
                Modifier
                    .fillMaxSize()
                    // Edge swipes that start on the pad are the pad's, never the system's back (design §8.3).
                    .systemGestureExclusion()
                    .padding(horizontal = sideInset)
                    .semantics { contentDescription = padDescription }
                    .pointerInput(params, enabled) {
                        if (!enabled) return@pointerInput
                        try {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                logic.onFrame(frameOf(listOf(down)))
                                down.consume()
                                while (true) {
                                    val event = awaitPointerEvent()
                                    logic.onFrame(frameOf(event.changes))
                                    event.changes.forEach { it.consume() }
                                    if (event.changes.none { it.pressed }) break
                                }
                            }
                        } catch (e: CancellationException) {
                            // The gesture was taken away (the system's edge gesture, or the screen going
                            // away): let go of anything held, and say it was not a normal lift.
                            logic.cancel()
                            currentOnIntent(PadIntent.Cancelled)
                            throw e
                        }
                    },
            )

            touchPoint?.let { pt ->
                val radius = with(LocalDensity.current) { 28.dp.toPx() }
                val dot = with(LocalDensity.current) { 6.dp.toPx() }
                Canvas(Modifier.fillMaxSize()) {
                    drawCircle(color = primary.copy(alpha = 0.22f), radius = radius, center = pt)
                    drawCircle(color = primary.copy(alpha = 0.65f), radius = dot, center = pt)
                }
            }

        }
    }
}

private fun PointerInputChange.toSample() = PointerSample(
    id = id.value.toLong(),
    x = position.x,
    y = position.y,
    previousX = previousPosition.x,
    previousY = previousPosition.y,
    pressed = pressed,
    uptimeMillis = uptimeMillis,
    previousUptimeMillis = previousUptimeMillis,
)

private fun frameOf(changes: List<PointerInputChange>) = PointerFrame(changes.map { it.toSample() })
