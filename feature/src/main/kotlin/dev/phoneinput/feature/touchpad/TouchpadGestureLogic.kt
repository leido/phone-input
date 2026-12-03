// SPDX-License-Identifier: GPL-3.0-or-later
//
// Derived from NectarLink (© Bee / thtbee), GPL-3.0-or-later:
// android/app/src/main/kotlin/app/nectarlink/android/ui/remote/TouchpadGestures.kt
//
// The Compose pointer-input loop there became a pure state machine here: the UI
// feeds it one [PointerFrame] per touch event (all pointers, with their
// previous positions and times) and it emits [PadIntent]s. Nothing in this
// file touches Android or Compose, so every gesture is unit-tested.
package dev.phoneinput.feature.touchpad

import kotlin.math.abs
import kotlin.math.hypot

/** One pointer as a touch event saw it. Positions are in the pad's pixels. */
data class PointerSample(
    val id: Long,
    val x: Float,
    val y: Float,
    val previousX: Float,
    val previousY: Float,
    val pressed: Boolean,
    val uptimeMillis: Long,
    val previousUptimeMillis: Long,
) {
    val dx: Float get() = x - previousX
    val dy: Float get() = y - previousY
}

/** All pointers of one touch event. */
data class PointerFrame(val samples: List<PointerSample>) {
    val timeMs: Long get() = samples.maxOfOrNull { it.uptimeMillis } ?: 0L
}

/**
 * A laptop touchpad: one finger moves the PC's pointer, a tap clicks, tap
 * then tap-and-hold drags, two fingers scroll and a two-finger tap
 * right-clicks. The drag's second touch must first *rest* — still within
 * [DRAG_REST_SLOP] of where it landed for [DRAG_DWELL_MS] — and a touch that
 * slides before then is a move, so a tap followed by a swipe never drags. With `gesturesEnabled` (the PC offers `input.gestures`) it
 * does what a Windows precision touchpad does too: two fingers pinch to
 * zoom; three fingers up open Task View, down show the desktop, sideways go
 * through the app switcher (the app picked comes up when they lift) and a
 * three-finger tap opens Search; four fingers up and down do the same, side-
 * ways switch virtual desktops, and a four-finger tap opens notifications.
 */
class TouchpadGestureLogic(
    private val params: TouchpadParams,
    private val emit: (PadIntent) -> Unit,
) {
    private var lastSingleTapTime = NO_TAP

    private var inGesture = false
    private var downTime = 0L
    private var maxPointers = 1
    private var totalMoved = 0f
    private var scrollAccumX = 0f
    private var scrollAccumY = 0f
    private var isDragHold = false
    private var dragArmed = false
    private var dragStarted = false
    private val ballistics = TouchpadBallistics()

    // Two fingers: scroll, or pinch once they spread or close.
    private var pinching = false
    private var twoDecided = false
    private var spreadAtStart = -1f
    private var lastSpread = -1f
    private var zoomAccum = 0f
    private var twoMoved = 0f

    // Three or four fingers: one swipe each, or the app switcher.
    private var multiDx = 0f
    private var multiDy = 0f
    private var swiped = false
    private var switcherOpen = false
    private var switcherAccum = 0f

    /** Whether a left button is held (a drag in progress), for the UI's border. */
    val dragging: Boolean get() = dragStarted

    /**
     * One touch event. The first pressed sample starts a gesture; a frame
     * with no pressed pointer ends it. Frames with pointers the pad doesn't
     * act on (one finger after two touched) are simply absorbed.
     */
    fun onFrame(frame: PointerFrame) {
        val pressed = frame.samples.filter { it.pressed }
        if (!inGesture) {
            if (pressed.isEmpty()) return
            begin(pressed.first(), frame.timeMs)
        }
        if (pressed.isEmpty()) {
            end(frame.timeMs)
            return
        }
        process(pressed, frame.timeMs)
    }

    /**
     * The gesture was cancelled midway (the screen went away, the settings
     * changed): let go of anything held, so it doesn't stay held on the PC.
     */
    fun cancel() {
        if (!inGesture) return
        if (dragStarted) {
            emit(PadIntent.ButtonUp(MouseButton.Left))
            emit(PadIntent.DragEnd)
        }
        if (switcherOpen) emit(PadIntent.Gesture(Gestures.SWITCHER_DONE))
        emit(PadIntent.TouchUp)
        inGesture = false
        dragStarted = false
        dragArmed = false
        switcherOpen = false
    }

    private fun begin(first: PointerSample, now: Long) {
        inGesture = true
        downTime = now
        maxPointers = 1
        totalMoved = 0f
        scrollAccumX = 0f
        scrollAccumY = 0f
        isDragHold = lastSingleTapTime != NO_TAP && now - lastSingleTapTime <= DOUBLE_TAP_WINDOW_MS
        dragArmed = false
        dragStarted = false
        ballistics.reset()
        pinching = false
        twoDecided = false
        spreadAtStart = -1f
        lastSpread = -1f
        zoomAccum = 0f
        twoMoved = 0f
        multiDx = 0f
        multiDy = 0f
        swiped = false
        switcherOpen = false
        switcherAccum = 0f
        emit(PadIntent.TouchDown(first.x, first.y))
    }

    private fun process(pressed: List<PointerSample>, now: Long) {
        val pressedCount = pressed.size
        val first = pressed.first()
        val slop = params.touchSlopPx
        val toRef = params.toReference

        if (pressedCount > maxPointers) {
            maxPointers = pressedCount
            if (dragStarted) {
                emit(PadIntent.ButtonUp(MouseButton.Left))
                dragStarted = false
                emit(PadIntent.DragEnd)
            }
            isDragHold = false
        }

        if (pressedCount == 1 && maxPointers == 1) {
            emit(PadIntent.TouchMove(first.x, first.y))
            val dist = hypot(first.dx, first.dy)
            totalMoved += dist

            if (isDragHold && !dragStarted) {
                if (!dragArmed) {
                    if (now - downTime >= DRAG_DWELL_MS) {
                        // Rested still long enough (it would have been cancelled below otherwise):
                        // from now on, moving drags.
                        dragArmed = true
                    } else if (totalMoved > slop * DRAG_REST_SLOP) {
                        // It slid before it had rested: a swipe after a tap, not a drag.
                        isDragHold = false
                    }
                }
                if (dragArmed && totalMoved > slop * 0.6f) {
                    dragStarted = true
                    emit(PadIntent.DragBegin)
                    emit(PadIntent.ButtonDown(MouseButton.Left))
                }
            }

            if (dist > 0f) {
                val dtMs = first.uptimeMillis - first.previousUptimeMillis
                val gain = ballistics.gain(dist * toRef, dtMs)
                emit(
                    PadIntent.Move(
                        dx = first.dx * toRef * gain * params.sensitivity,
                        dy = first.dy * toRef * gain * params.sensitivity,
                    ),
                )
            }
            return
        }

        if (pressedCount < 2) return // one finger left after two touched: nothing until they lift

        emit(PadIntent.TouchMove(first.x, first.y))
        var avgDx = 0f
        var avgDy = 0f
        var cx = 0f
        var cy = 0f
        for (c in pressed) {
            avgDx += c.dx
            avgDy += c.dy
            cx += c.x
            cy += c.y
        }
        avgDx /= pressedCount
        avgDy /= pressedCount
        cx /= pressedCount
        cy /= pressedCount
        totalMoved += hypot(avgDx, avgDy)

        val gestures = params.gesturesEnabled
        if (gestures && maxPointers >= 3) {
            // Three or four fingers never scroll.
            multiDx += avgDx * toRef
            multiDy += avgDy * toRef
            if (switcherOpen) {
                switcherAccum += avgDx * toRef
                while (switcherAccum >= SWITCHER_STEP_PX) {
                    emit(PadIntent.Gesture(Gestures.SWITCHER_NEXT))
                    switcherAccum -= SWITCHER_STEP_PX
                }
                while (switcherAccum <= -SWITCHER_STEP_PX) {
                    emit(PadIntent.Gesture(Gestures.SWITCHER_PREVIOUS))
                    switcherAccum += SWITCHER_STEP_PX
                }
            } else if (!swiped) {
                if (abs(multiDy) >= SWIPE_PX && abs(multiDy) > abs(multiDx)) {
                    emit(PadIntent.Gesture(if (multiDy < 0) Gestures.TASK_VIEW else Gestures.SHOW_DESKTOP))
                    swiped = true
                } else if (abs(multiDx) >= SWIPE_PX) {
                    if (maxPointers >= 4) {
                        // The desktops follow the fingers, as on a touchpad.
                        emit(PadIntent.Gesture(if (multiDx < 0) Gestures.DESKTOP_NEXT else Gestures.DESKTOP_PREVIOUS))
                        swiped = true
                    } else {
                        emit(PadIntent.Gesture(if (multiDx > 0) Gestures.SWITCHER_NEXT else Gestures.SWITCHER_PREVIOUS))
                        switcherOpen = true
                        switcherAccum = 0f
                    }
                }
            }
            return
        }

        if (gestures && pressedCount == 2) {
            var spread = 0f
            for (c in pressed) spread += hypot(c.x - cx, c.y - cy)
            spread = spread / pressedCount * toRef
            if (spreadAtStart < 0f) {
                spreadAtStart = spread
                lastSpread = spread
            }
            twoMoved += hypot(avgDx, avgDy) * toRef
            if (!twoDecided) {
                if (abs(spread - spreadAtStart) > slop * toRef * 1.5f) {
                    pinching = true
                    twoDecided = true
                } else if (twoMoved > slop * toRef) {
                    twoDecided = true
                }
            }
            if (pinching) {
                zoomAccum += spread - lastSpread
                lastSpread = spread
                while (zoomAccum >= ZOOM_STEP_PX) {
                    emit(PadIntent.Gesture(Gestures.ZOOM_IN))
                    zoomAccum -= ZOOM_STEP_PX
                }
                while (zoomAccum <= -ZOOM_STEP_PX) {
                    emit(PadIntent.Gesture(Gestures.ZOOM_OUT))
                    zoomAccum += ZOOM_STEP_PX
                }
                return
            }
            lastSpread = spread
            if (!twoDecided) return
        }

        scrollAccumX += avgDx * toRef
        scrollAccumY += avgDy * toRef
        if (abs(scrollAccumX) >= SCROLL_STEP_PX || abs(scrollAccumY) >= SCROLL_STEP_PX) {
            val notchesX = -(scrollAccumX / SCROLL_NOTCH_X_PX)
            val notchesY = -(scrollAccumY / SCROLL_NOTCH_Y_PX)
            scrollAccumX = 0f
            scrollAccumY = 0f
            emit(PadIntent.Scroll(dx = notchesX, dy = notchesY))
        }
    }

    private fun end(now: Long) {
        inGesture = false
        emit(PadIntent.TouchUp)
        if (switcherOpen) emit(PadIntent.Gesture(Gestures.SWITCHER_DONE))
        val elapsed = now - downTime
        val slop = params.touchSlopPx
        if (dragStarted) {
            emit(PadIntent.ButtonUp(MouseButton.Left))
            emit(PadIntent.DragEnd)
            lastSingleTapTime = NO_TAP
        } else if (elapsed <= TAP_TIMEOUT_MS && totalMoved <= slop * 1.5f) {
            when {
                maxPointers == 1 -> {
                    lastSingleTapTime = now
                    emit(PadIntent.Click(MouseButton.Left))
                }
                maxPointers == 2 -> {
                    lastSingleTapTime = NO_TAP
                    emit(PadIntent.Click(MouseButton.Right))
                }
                params.gesturesEnabled && maxPointers == 3 -> {
                    lastSingleTapTime = NO_TAP
                    emit(PadIntent.Gesture(Gestures.SEARCH))
                }
                params.gesturesEnabled && maxPointers >= 4 -> {
                    lastSingleTapTime = NO_TAP
                    emit(PadIntent.Gesture(Gestures.NOTIFICATIONS))
                }
                else -> lastSingleTapTime = NO_TAP
            }
        } else {
            lastSingleTapTime = NO_TAP
        }
        dragStarted = false
        switcherOpen = false
    }

    companion object {
        /** How far (reference px) three or four fingers travel before a swipe counts. */
        const val SWIPE_PX = 60f

        /** How far three fingers travel sideways to move the app switcher one app on. */
        const val SWITCHER_STEP_PX = 90f

        /** How much two fingers spread or close (reference px) for one zoom step. */
        const val ZOOM_STEP_PX = 40f

        /** How far (reference px) two fingers travel before a scroll notch goes out, and the notches per pixel. */
        const val SCROLL_STEP_PX = 18f
        const val SCROLL_NOTCH_X_PX = 48f
        const val SCROLL_NOTCH_Y_PX = 36f

        /** A tap is shorter than this and moved less than 1.5× the touch slop. */
        const val TAP_TIMEOUT_MS = 240L

        /**
         * A second touch starting this soon after a tap may hold the button for
         * a drag. Deliberately short: a tap followed by a swipe is two
         * gestures unless they come as a double tap would.
         */
        const val DOUBLE_TAP_WINDOW_MS = 150L

        /** …if it rests at least this long before moving; one that slides sooner is a move. */
        const val DRAG_DWELL_MS = 120L

        /** How far (as a fraction of the touch slop) the resting touch may wander while it rests. */
        const val DRAG_REST_SLOP = 0.25f

        private const val NO_TAP = -1L
    }
}
