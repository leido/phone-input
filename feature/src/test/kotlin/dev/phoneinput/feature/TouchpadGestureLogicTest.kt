// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature

import dev.phoneinput.feature.touchpad.Gestures
import dev.phoneinput.feature.touchpad.MouseButton
import dev.phoneinput.feature.touchpad.PadIntent
import dev.phoneinput.feature.touchpad.PointerFrame
import dev.phoneinput.feature.touchpad.PointerSample
import dev.phoneinput.feature.touchpad.TOUCHPAD_REFERENCE_DENSITY
import dev.phoneinput.feature.touchpad.TouchpadGestureLogic
import dev.phoneinput.feature.touchpad.TouchpadParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private data class P(val id: Long, val x: Float, val y: Float)

/**
 * Drives a [TouchpadGestureLogic] with touch events: each [event] is one
 * frame, 16 ms after the previous, with the pointers given at new positions
 * (their previous position is where they last were).
 */
private class Harness(gestures: Boolean = true, sensitivity: Float = 1f) {
    val out = mutableListOf<PadIntent>()
    private val logic = TouchpadGestureLogic(
        TouchpadParams(touchSlopPx = 8f, density = 3f, sensitivity = sensitivity, gesturesEnabled = gestures),
    ) { out += it }

    private var now = 10_000L
    private val last = HashMap<Long, Pair<Float, Float>>()
    private val lastT = HashMap<Long, Long>()

    private fun sample(id: Long, x: Float, y: Float, pressed: Boolean): PointerSample {
        val (px, py) = last[id] ?: (x to y)
        val pt = lastT[id] ?: (now - 16)
        if (pressed) {
            last[id] = x to y
            lastT[id] = now
        }
        return PointerSample(id, x, y, px, py, pressed, now, pt)
    }

    fun event(vararg p: P) {
        now += 16
        logic.onFrame(PointerFrame(p.map { (id, x, y) -> sample(id, x, y, pressed = true) }))
    }

    /** Every pointer lifts where it is. */
    fun up() {
        now += 16
        logic.onFrame(
            PointerFrame(last.map { (id, pos) -> PointerSample(id, pos.first, pos.second, pos.first, pos.second, false, now, now) }),
        )
    }

    /** Passes time without touching. */
    fun passTime(ms: Long) { now += ms }

    fun cancel() = logic.cancel()

    fun tap(x: Float = 100f, y: Float = 100f) { event(P(1, x, y)); up() }

    val clicks get() = out.filterIsInstance<PadIntent.Click>()
    val moves get() = out.filterIsInstance<PadIntent.Move>()
    val scrolls get() = out.filterIsInstance<PadIntent.Scroll>()
    val gesturesSent get() = out.filterIsInstance<PadIntent.Gesture>().map { it.name }
    val downs get() = out.filterIsInstance<PadIntent.ButtonDown>()
    val ups get() = out.filterIsInstance<PadIntent.ButtonUp>()
}

class TouchpadGestureLogicTest {
    @Test fun oneFingerTapClicksLeft() {
        val h = Harness()
        h.tap()
        assertEquals(listOf(MouseButton.Left), h.clicks.map { it.button })
        assertTrue("a tap moves nothing", h.moves.isEmpty())
    }

    @Test fun oneFingerDragMovesAndDoesNotClick() {
        val h = Harness()
        h.event(P(1, 100f, 100f))
        repeat(5) { i -> h.event(P(1, 100f + 20f * (i + 1), 100f)) }
        h.up()
        assertEquals(5, h.moves.size)
        assertTrue(h.moves.all { it.dx > 0 && it.dy == 0f })
        assertTrue(h.clicks.isEmpty())
    }

    @Test fun slowMoveIsAboutThreeQuartersOfTheFinger() {
        val h = Harness()
        h.event(P(1, 100f, 100f))
        h.event(P(1, 120f, 100f))
        val expected = 20f * (TOUCHPAD_REFERENCE_DENSITY / 3f)
        val dx = h.moves.single().dx
        assertTrue("gain between slow and fast: $dx vs $expected", dx > expected * 0.7f && dx < expected * 1.1f)
    }

    @Test fun sensitivityScalesTheMove() {
        val a = Harness(sensitivity = 1f)
        val b = Harness(sensitivity = 2f)
        a.event(P(1, 100f, 100f)); a.event(P(1, 120f, 100f))
        b.event(P(1, 100f, 100f)); b.event(P(1, 120f, 100f))
        assertEquals(a.moves.single().dx * 2f, b.moves.single().dx, 0.001f)
    }

    @Test fun tapThenTapFarApartIsTwoClicksNotADrag() {
        val h = Harness()
        h.tap()
        h.passTime(1_000)
        h.tap()
        assertEquals(2, h.clicks.size)
        assertTrue(h.downs.isEmpty())
    }

    @Test fun tapThenHoldAndDragHoldsTheLeftButton() {
        val h = Harness()
        h.tap()
        h.event(P(1, 100f, 100f))
        h.passTime(TouchpadGestureLogic.DRAG_DWELL_MS + 40) // the second touch rests first
        h.event(P(1, 110f, 100f)) // past slop * 0.6: the button goes down
        h.event(P(1, 140f, 100f))
        h.up()
        assertEquals(listOf(MouseButton.Left), h.downs.map { it.button })
        assertEquals(listOf(MouseButton.Left), h.ups.map { it.button })
        assertEquals(1, h.clicks.size) // only the first tap
        assertTrue(h.out.contains(PadIntent.DragBegin) && h.out.contains(PadIntent.DragEnd))
    }

    @Test fun tapThenImmediateSwipeIsAMoveNotADrag() {
        val h = Harness()
        h.tap()
        h.event(P(1, 100f, 100f))
        h.event(P(1, 115f, 100f)) // moving the moment it touched: within the dwell
        h.event(P(1, 150f, 100f))
        h.up()
        assertTrue("no button held", h.downs.isEmpty())
        assertEquals(2, h.moves.size)
        assertEquals(1, h.clicks.size) // only the first tap
    }

    @Test fun tapThenASlowSlideIsAlsoAMove() {
        val h = Harness()
        h.tap()
        h.event(P(1, 100f, 100f))
        h.event(P(1, 103f, 100f)) // 3 px: already more than a resting finger wanders (slop/4 = 2 px)
        h.passTime(500)
        h.event(P(1, 130f, 100f))
        h.up()
        assertTrue("no button held", h.downs.isEmpty())
        assertEquals(2, h.moves.size)
    }

    @Test fun aRestingSecondTouchDragsOnceItMoves() {
        val h = Harness()
        h.tap()
        h.event(P(1, 100f, 100f))
        h.event(P(1, 101f, 100f)) // a pixel of tremor is still resting
        h.passTime(TouchpadGestureLogic.DRAG_DWELL_MS + 40)
        h.event(P(1, 112f, 100f))
        h.up()
        assertEquals(listOf(MouseButton.Left), h.downs.map { it.button })
        assertEquals(listOf(MouseButton.Left), h.ups.map { it.button })
    }

    @Test fun cancelDuringDragReleasesTheButton() {
        val h = Harness()
        h.tap()
        h.event(P(1, 100f, 100f))
        h.passTime(TouchpadGestureLogic.DRAG_DWELL_MS + 40)
        h.event(P(1, 110f, 100f))
        h.cancel()
        assertEquals(listOf(MouseButton.Left), h.ups.map { it.button })
        assertTrue(h.out.contains(PadIntent.DragEnd))
    }

    @Test fun twoFingerTapRightClicks() {
        val h = Harness(gestures = false)
        h.event(P(1, 100f, 100f), P(2, 200f, 100f))
        h.up()
        assertEquals(listOf(MouseButton.Right), h.clicks.map { it.button })
    }

    @Test fun twoFingerDragScrollsWithoutMovingThePointer() {
        val h = Harness(gestures = false)
        h.event(P(1, 100f, 100f), P(2, 200f, 100f))
        repeat(5) { i -> h.event(P(1, 100f, 100f - 10f * (i + 1)), P(2, 200f, 100f - 10f * (i + 1))) }
        h.up()
        assertTrue(h.scrolls.isNotEmpty())
        assertTrue(h.scrolls.all { it.dy > 0 && it.dx == 0f }) // fingers up = content down, as a touchpad
        assertTrue(h.moves.isEmpty())
        assertTrue(h.clicks.isEmpty())
    }

    @Test fun oneFingerLeftAfterTwoTouchedIsAbsorbed() {
        val h = Harness(gestures = false)
        h.event(P(1, 100f, 100f), P(2, 200f, 100f))
        h.event(P(1, 150f, 100f)) // the second finger lifted: the one left does nothing…
        h.up()
        assertTrue(h.moves.isEmpty())
        assertEquals(listOf(MouseButton.Right), h.clicks.map { it.button }) // …and lifting is still the two-finger tap
    }

    @Test fun pinchZoomsIn() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 200f, 100f))
        h.event(P(1, 50f, 100f), P(2, 250f, 100f))
        h.up()
        assertTrue(h.gesturesSent.contains(Gestures.ZOOM_IN))
        assertTrue(h.scrolls.isEmpty())
    }

    @Test fun pinchZoomsOut() {
        val h = Harness()
        h.event(P(1, 50f, 100f), P(2, 250f, 100f))
        h.event(P(1, 100f, 100f), P(2, 200f, 100f))
        h.up()
        assertTrue(h.gesturesSent.contains(Gestures.ZOOM_OUT))
    }

    @Test fun threeFingersUpOpensTaskView() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        repeat(4) { i -> h.event(P(1, 100f, 100f - 20f * (i + 1)), P(2, 180f, 100f - 20f * (i + 1)), P(3, 260f, 100f - 20f * (i + 1))) }
        h.up()
        assertEquals(listOf(Gestures.TASK_VIEW), h.gesturesSent)
    }

    @Test fun threeFingersDownShowsTheDesktop() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        repeat(4) { i -> h.event(P(1, 100f, 100f + 20f * (i + 1)), P(2, 180f, 100f + 20f * (i + 1)), P(3, 260f, 100f + 20f * (i + 1))) }
        h.up()
        assertEquals(listOf(Gestures.SHOW_DESKTOP), h.gesturesSent)
    }

    @Test fun threeFingersRightStepsTheSwitcherAndClosesItOnLift() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        repeat(4) { i -> h.event(P(1, 100f + 20f * (i + 1), 100f), P(2, 180f + 20f * (i + 1), 100f), P(3, 260f + 20f * (i + 1), 100f)) }
        repeat(6) { i -> h.event(P(1, 180f + 20f * (i + 1), 100f), P(2, 260f + 20f * (i + 1), 100f), P(3, 340f + 20f * (i + 1), 100f)) }
        h.up()
        val names = h.gesturesSent
        assertEquals(Gestures.SWITCHER_NEXT, names.first())
        assertEquals(Gestures.SWITCHER_DONE, names.last())
        assertTrue("steps once per 90 reference px", names.count { it == Gestures.SWITCHER_NEXT } >= 2)
        assertTrue(names.all { it == Gestures.SWITCHER_NEXT || it == Gestures.SWITCHER_DONE })
    }

    @Test fun threeFingersLeftGoesBackInTheSwitcher() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        repeat(4) { i -> h.event(P(1, 100f - 20f * (i + 1), 100f), P(2, 180f - 20f * (i + 1), 100f), P(3, 260f - 20f * (i + 1), 100f)) }
        h.up()
        assertEquals(Gestures.SWITCHER_PREVIOUS, h.gesturesSent.first())
        assertEquals(Gestures.SWITCHER_DONE, h.gesturesSent.last())
    }

    @Test fun cancelWhileSwitchingClosesTheSwitcher() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        repeat(4) { i -> h.event(P(1, 100f + 20f * (i + 1), 100f), P(2, 180f + 20f * (i + 1), 100f), P(3, 260f + 20f * (i + 1), 100f)) }
        h.cancel()
        assertEquals(Gestures.SWITCHER_DONE, h.gesturesSent.last())
    }

    @Test fun fourFingersSwitchDesktops() {
        val h = Harness()
        h.event(P(1, 60f, 100f), P(2, 140f, 100f), P(3, 220f, 100f), P(4, 300f, 100f))
        repeat(4) { i -> h.event(P(1, 60f - 20f * (i + 1), 100f), P(2, 140f - 20f * (i + 1), 100f), P(3, 220f - 20f * (i + 1), 100f), P(4, 300f - 20f * (i + 1), 100f)) }
        h.up()
        assertEquals(listOf(Gestures.DESKTOP_NEXT), h.gesturesSent)
    }

    @Test fun threeFingerTapSearches() {
        val h = Harness()
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        h.up()
        assertEquals(listOf(Gestures.SEARCH), h.gesturesSent)
    }

    @Test fun fourFingerTapOpensNotifications() {
        val h = Harness()
        h.event(P(1, 60f, 100f), P(2, 140f, 100f), P(3, 220f, 100f), P(4, 300f, 100f))
        h.up()
        assertEquals(listOf(Gestures.NOTIFICATIONS), h.gesturesSent)
    }

    @Test fun withoutGestureSupportThreeFingerTapDoesNothing() {
        val h = Harness(gestures = false)
        h.event(P(1, 100f, 100f), P(2, 180f, 100f), P(3, 260f, 100f))
        h.up()
        assertTrue(h.gesturesSent.isEmpty())
        assertTrue(h.clicks.isEmpty())
    }

    @Test fun touchIndicatorFollowsTheFinger() {
        val h = Harness()
        h.event(P(1, 100f, 100f))
        h.event(P(1, 130f, 120f))
        h.up()
        assertEquals(PadIntent.TouchDown(100f, 100f), h.out.first())
        assertTrue(h.out.contains(PadIntent.TouchMove(130f, 120f)))
        assertEquals(PadIntent.TouchUp, h.out.last())
    }

    @Test fun aSlowTapStillClicks() {
        val h = Harness()
        h.event(P(1, 100f, 100f))
        h.passTime(200)
        h.up()
        assertEquals(1, h.clicks.size)
    }

    @Test fun aLongPressIsNotATap() {
        val h = Harness()
        h.event(P(1, 100f, 100f))
        h.passTime(500)
        h.up()
        assertTrue(h.clicks.isEmpty())
    }
}
