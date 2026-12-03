// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature.touchpad

/** A mouse button, as the PC's protocol names it. Middle is not offered (design §1.4). */
enum class MouseButton(val wire: String) { Left("left"), Right("right") }

/** Touchpad gestures the PC may offer (`input.gestures`); the names are the protocol's. */
object Gestures {
    const val SEARCH = "search"
    const val NOTIFICATIONS = "notifications"
    const val TASK_VIEW = "task_view"
    const val SHOW_DESKTOP = "show_desktop"
    const val SWITCHER_NEXT = "switcher_next"
    const val SWITCHER_PREVIOUS = "switcher_previous"
    const val SWITCHER_DONE = "switcher_done"
    const val DESKTOP_NEXT = "desktop_next"
    const val DESKTOP_PREVIOUS = "desktop_previous"
    const val ZOOM_IN = "zoom_in"
    const val ZOOM_OUT = "zoom_out"
}

/**
 * What the pad did. [Move], [Scroll], [Click], [ButtonDown], [ButtonUp] and
 * [Gesture] go to the PC; the rest tell the UI what to show (the touch
 * indicator, the drag border) and when to tick.
 */
sealed interface PadIntent {
    data class Move(val dx: Float, val dy: Float) : PadIntent
    data class Scroll(val dx: Float, val dy: Float) : PadIntent
    data class Click(val button: MouseButton) : PadIntent
    data class ButtonDown(val button: MouseButton) : PadIntent
    data class ButtonUp(val button: MouseButton) : PadIntent
    data class Gesture(val name: String) : PadIntent
    data class TouchDown(val x: Float, val y: Float) : PadIntent
    data class TouchMove(val x: Float, val y: Float) : PadIntent
    data object TouchUp : PadIntent
    /** The gesture was taken away mid-way (the system's own edge gesture, mostly). */
    data object Cancelled : PadIntent
    data object DragBegin : PadIntent
    data object DragEnd : PadIntent
}

/**
 * Tuning of the pad, per session. [touchSlopPx] and [density] come from the
 * Compose `ViewConfiguration`/`Density`; [sensitivity] is the user's setting.
 */
class TouchpadParams(
    val touchSlopPx: Float,
    val density: Float,
    val sensitivity: Float = 1f,
    val gesturesEnabled: Boolean = false,
) {
    /** Phone pixels → reference-density (xxhdpi) pixels, so a swipe moves the pointer the same on every phone. */
    val toReference: Float = TOUCHPAD_REFERENCE_DENSITY / density
}

/**
 * Which way two fingers scroll: [Natural] moves the content with the fingers
 * (as a phone's screen does, and a Windows touchpad by default);
 * [Traditional] scrolls like a mouse wheel (fingers up = scroll up).
 */
enum class ScrollDirection {
    Natural,
    Traditional,
    ;

    /** The scroll to send for fingers that moved ([dx], [dy]) wheel notches the natural way. */
    fun apply(dx: Float, dy: Float): Pair<Float, Float> =
        if (this == Natural) dx to dy else -dx to -dy
}

/** Movement in reference-density pixels (xxhdpi), the density the speeds and scroll steps were tuned at. */
const val TOUCHPAD_REFERENCE_DENSITY = 2.625f
