// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature

import dev.phoneinput.feature.remote.InputController
import dev.phoneinput.feature.remote.LiveTyping
import dev.phoneinput.feature.remote.RemoteSink
import dev.phoneinput.feature.remote.TextChunker
import dev.phoneinput.feature.remote.TypingState
import dev.phoneinput.feature.remote.typingDiff
import dev.phoneinput.feature.remote.typingEdit
import dev.phoneinput.feature.touchpad.Gestures
import dev.phoneinput.feature.touchpad.MouseButton
import dev.phoneinput.feature.touchpad.PadIntent
import dev.phoneinput.feature.touchpad.ScrollDirection
import dev.phoneinput.feature.touchpad.PointerFrame
import dev.phoneinput.feature.touchpad.PointerSample
import dev.phoneinput.feature.touchpad.TOUCHPAD_REFERENCE_DENSITY
import dev.phoneinput.feature.touchpad.TouchpadBallistics
import dev.phoneinput.feature.touchpad.TouchpadGestureLogic
import dev.phoneinput.feature.touchpad.TouchpadParams
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A sink that records everything, as strings easy to assert on. */
private class RecordingSink : RemoteSink {
    val calls = mutableListOf<String>()
    override fun move(dx: Float, dy: Float) { calls += "move:$dx:$dy" }
    override fun scroll(dx: Float, dy: Float) { calls += "scroll:$dx:$dy" }
    override fun button(button: String, action: String) { calls += "button:$button:$action" }
    override fun text(text: String) { calls += "text:$text" }
    override fun key(key: String, mods: List<String>) { calls += "key:$key:${mods.joinToString("+")}" }
    override fun gesture(name: String) { calls += "gesture:$name" }
}

class TypingDiffTest {
    @Test fun identical() = assertEquals(0 to "", typingDiff("abc", "abc").let { it.backspaces to it.added })

    @Test fun addedAtEnd() {
        val d = typingDiff("hello", "hello world")
        assertEquals(0, d.backspaces)
        assertEquals(" world", d.added)
    }

    @Test fun deletedAtEnd() {
        val d = typingDiff("hello", "hel")
        assertEquals(2, d.backspaces)
        assertEquals("", d.added)
    }

    @Test fun replaced() {
        // "t" is a common prefix: only "eh" is deleted and "he" typed.
        val d = typingDiff("teh", "the")
        assertEquals(2, d.backspaces)
        assertEquals("he", d.added)
    }

    @Test fun neverSplitsAnEmoji() {
        val emoji = "😀" // surrogate pair
        val d = typingDiff("a" + emoji, "a")
        assertEquals(1, d.backspaces) // one code point, not two halves
        assertEquals("", d.added)
    }

    @Test fun appendedEmojiCountsOneCodePoint() {
        val d = typingDiff("", "😀")
        assertEquals(0, d.backspaces)
        assertEquals("😀", d.added)
    }

    @Test fun middleEditBecomesBackspacesAndRetype() {
        // The cursor moved into the middle: everything after the edit is deleted and retyped.
        val d = typingDiff("abcd", "abXd")
        assertEquals(2, d.backspaces)
        assertEquals("Xd", d.added)
    }
}

class CommittedTextTest {
    private fun state(text: String, range: IntRange? = null) =
        TypingState(text, range?.first ?: -1, (range?.last ?: -2) + 1)

    @Test fun noCompositionIsAllText() {
        assertEquals("你好", state("你好").committedText())
    }

    @Test fun composingPinyinIsNotCommitted() {
        assertEquals("", state("nihao", 0..4).committedText())
    }

    @Test fun committedAfterCandidateChosen() {
        val before = state("nihao", 0..4)
        val after = state("你好")
        val e = typingEdit(before, after)
        assertEquals(0, e.backspaces)
        assertEquals("你好", e.added)
    }

    @Test fun shrinkingCompositionSendsNothing() {
        val e = typingEdit(state("niha", 0..3), state("nih", 0..2))
        assertEquals(0, e.backspaces)
        assertEquals("", e.added)
    }

    @Test fun deletingACommittedChar() {
        val e = typingEdit(state("你好"), state("你"))
        assertEquals(1, e.backspaces)
        assertEquals("", e.added)
    }

    @Test fun compositionInMiddleLeavesPrefixAndSuffix() {
        assertEquals("ab", state("anib", 1..2).committedText())
    }

    @Test fun englishAutocorrectStillBackspacesAndRetypes() {
        val e = typingEdit(state("teh"), state("the"))
        assertEquals(2, e.backspaces)
        assertEquals("he", e.added)
    }
}

class TextChunkerTest {
    @Test fun shortAsciiIsOneChunk() = assertEquals(listOf("hello"), TextChunker.chunk("hello"))

    @Test fun emptyGivesNothing() = assertEquals(emptyList<String>(), TextChunker.chunk(""))

    @Test fun dropsControlCharacters() = assertEquals(listOf("ab"), TextChunker.chunk("a\nb\t"))

    @Test fun splitsAt256Bytes() {
        val text = "a".repeat(300)
        val chunks = TextChunker.chunk(text)
        assertEquals(2, chunks.size)
        assertEquals(256, chunks[0].length)
        assertEquals(44, chunks[1].length)
    }

    @Test fun neverSplitsAMultiByteCharacter() {
        val text = "你".repeat(100) // 300 bytes
        val chunks = TextChunker.chunk(text)
        // 256 / 3 = 85 characters (255 bytes) fit in the first chunk.
        assertEquals(85, chunks[0].length)
        assertEquals(15, chunks[1].length)
        assertTrue(chunks.all { it.toByteArray(Charsets.UTF_8).size <= 256 })
    }

    @Test fun emojiIsFourBytes() {
        val text = "😀".repeat(70) // 280 bytes
        val chunks = TextChunker.chunk(text)
        assertEquals(2, chunks.size)
        assertEquals(256, chunks[0].toByteArray(Charsets.UTF_8).size) // 64 emoji
        assertEquals(70, chunks.sumOf { it.codePointCount(0, it.length) })
        assertTrue(chunks.all { it.toByteArray(Charsets.UTF_8).size <= 256 })
    }
}

class BallisticsTest {
    @Test fun slowMoveGetsTheSlowGain() {
        val b = TouchpadBallistics()
        // 2 reference px in 20 ms = 0.1 px/ms, under SLOW_PX_PER_MS.
        assertEquals(TouchpadBallistics.SLOW_GAIN, b.gain(2f, 20L), 0.001f)
    }

    @Test fun fastMoveRampsUpToTheFastGain() {
        val b = TouchpadBallistics()
        var g = 0f
        repeat(20) { g = b.gain(200f, 10L) } // 20 px/ms, over FAST_PX_PER_MS, smoothed in
        assertEquals(TouchpadBallistics.FAST_GAIN, g, 0.001f)
    }

    @Test fun gainStaysWithinBounds() {
        val b = TouchpadBallistics()
        var g = 0f
        repeat(50) { g = b.gain(it.toFloat() * 7f, 16L) }
        assertTrue(g >= TouchpadBallistics.SLOW_GAIN && g <= TouchpadBallistics.FAST_GAIN)
    }

    @Test fun resetForgetsSpeed() {
        val b = TouchpadBallistics()
        repeat(20) { b.gain(200f, 10L) }
        b.reset()
        assertEquals(TouchpadBallistics.SLOW_GAIN, b.gain(2f, 20L), 0.001f)
    }

    @Test fun tinyFrameTimeIsClamped() {
        val b = TouchpadBallistics()
        val g = b.gain(2f, 0L)
        assertTrue(g.isFinite())
    }
}

class ScrollDirectionTest {
    @Test fun naturalKeepsTheScroll() {
        assertEquals(0.5f to -2f, ScrollDirection.Natural.apply(0.5f, -2f))
    }

    @Test fun traditionalFlipsBothAxes() {
        assertEquals(-0.5f to 2f, ScrollDirection.Traditional.apply(0.5f, -2f))
    }
}

class InputControllerTest {
    private val sink = RecordingSink()
    private val c = InputController(sink)

    @Test fun modifierLatchesUntilTheNextKey() {
        assertTrue(c.toggleMod("ctrl"))
        assertEquals(listOf("ctrl"), c.mods)
        c.key("c")
        assertEquals(listOf("key:c:ctrl"), sink.calls)
        assertEquals(emptyList<String>(), c.mods)
    }

    @Test fun tappingALatchedModifierAgainUnlatchesIt() {
        c.toggleMod("shift")
        assertTrue(!c.toggleMod("shift"))
        assertEquals(emptyList<String>(), c.mods)
    }

    @Test fun latchedModifierPlusLetterIsAShortcutNotText() {
        c.toggleMod("ctrl")
        val r = c.onTypingChange(TypingState.Empty, TypingState("c"))
        assertTrue(r.asShortcut)
        assertEquals(listOf("key:c:ctrl"), sink.calls)
    }

    @Test fun latchedModifierPlusComposingLetterIsStillAShortcut() {
        c.toggleMod("ctrl")
        // A Chinese IME shows "t" as composing pinyin with candidates; Ctrl+T must go out anyway.
        val r = c.onTypingChange(TypingState.Empty, TypingState("t", 0, 1))
        assertTrue(r.asShortcut)
        assertEquals(listOf("key:t:ctrl"), sink.calls)
    }

    @Test fun latchedModifierPlusExistingBufferKeepsTheBuffer() {
        c.onTypingChange(TypingState.Empty, TypingState("hello"))
        c.toggleMod("ctrl")
        val r = c.onTypingChange(TypingState("hello"), TypingState("hellos"))
        assertTrue(r.asShortcut)
        assertEquals(listOf("key:s:ctrl"), sink.calls)
    }

    @Test fun typingOnlyBuffers() {
        val r = c.onTypingChange(TypingState.Empty, TypingState("c"))
        assertTrue(!r.asShortcut)
        assertTrue("nothing goes out per keystroke", sink.calls.isEmpty())
    }

    @Test fun liveTypingSendsEachChangeAsItHappens() {
        c.onTypingChange(TypingState.Empty, TypingState("hi"), live = true)
        assertEquals(listOf("text:hi"), sink.calls)
        assertEquals(2, c.pcCursor)
        // An autocorrect: "teh" before, "the" after — Backspaces for what went, then the word.
        c.resetLive()
        c.onTypingChange(TypingState.Empty, TypingState("teh"), live = true)
        sink.calls.clear()
        c.onTypingChange(TypingState("teh"), TypingState("the"), live = true)
        assertEquals(listOf("key:backspace:", "key:backspace:", "text:he"), sink.calls)
        assertEquals(3, c.pcCursor)
    }

    @Test fun liveTypingLeavesComposingTextHere() {
        c.onTypingChange(TypingState.Empty, TypingState("n", 0, 1), live = true)
        c.onTypingChange(TypingState("n", 0, 1), TypingState("ni", 0, 2), live = true)
        assertTrue("pinyin while composing goes nowhere", sink.calls.isEmpty())
        sink.calls.clear()
        c.onTypingChange(TypingState("ni", 0, 2), TypingState("你"), live = true)
        assertEquals(listOf("text:你"), sink.calls)
    }

    @Test fun liveTypingStillTakesLatchedModifierAsShortcut() {
        c.toggleMod("ctrl")
        val r = c.onTypingChange(TypingState.Empty, TypingState("c"), live = true)
        assertTrue(r.asShortcut)
        assertEquals(listOf("key:c:ctrl"), sink.calls)
    }

    @Test fun liveTypingSplitsLongTextIntoPiecesOfAtMost256Bytes() {
        val text = "a".repeat(300)
        c.onTypingChange(TypingState.Empty, TypingState(text), live = true)
        assertEquals(listOf("text:" + "a".repeat(256), "text:" + "a".repeat(44)), sink.calls)
    }

    // ---- Live typing: the field as a mirror (LiveTyping) ----

    private fun plan(old: String, new: String, pcCursor: Int = old.length, cursor: Int = new.length) =
        LiveTyping(old, new, pcCursor, cursor)

    @Test fun liveTypingAtTheEndTypes() {
        val p = plan("hell", "hello")
        assertEquals(listOf(LiveTyping.Step.Type("o")), p.steps)
        assertEquals(5, p.cursor)
    }

    @Test fun liveBackspaceIsABackspace() {
        val p = plan("abc", "ab")
        assertEquals(listOf(LiveTyping.Step.Backspace(1)), p.steps)
        assertEquals(2, p.cursor)
        assertEquals(1, (plan("a😀", "a").steps[0] as LiveTyping.Step.Backspace).count)
    }

    @Test fun liveForwardDeleteIsADelete() {
        val p = plan("abc", "bc", pcCursor = 0, cursor = 0)
        assertEquals(listOf(LiveTyping.Step.Delete(1)), p.steps)
        assertEquals(0, p.cursor)
    }

    @Test fun liveAutocorrectBackspacesOverTheWordThenTypes() {
        val p = plan("teh", "the")
        assertEquals(listOf(LiveTyping.Step.Backspace(2), LiveTyping.Step.Type("he")), p.steps)
        assertEquals(3, p.cursor)
    }

    @Test fun liveTapMovesThePcCursor() {
        val p = plan("abc", "abc", pcCursor = 3, cursor = 1)
        assertEquals(listOf(LiveTyping.Step.Move(right = false, count = 2)), p.steps)
        assertEquals(1, p.cursor)
    }

    @Test fun liveTypingInTheMiddleMovesDeletesAndTypes() {
        // "abc" with the PC's cursor after "a"; the user typed "X" there.
        val p = plan("abc", "aXbc", pcCursor = 1, cursor = 2)
        assertEquals(listOf(LiveTyping.Step.Type("X")), p.steps)
        assertEquals(2, p.cursor)
    }

    @Test fun liveReplacingASelectionBackspacesFromTheEnd() {
        // "abc", "bc" selected (cursor at its end), "d" typed.
        val p = plan("abc", "ad", pcCursor = 3, cursor = 2)
        assertEquals(listOf(LiveTyping.Step.Backspace(2), LiveTyping.Step.Type("d")), p.steps)
    }

    @Test fun liveReplacingInTheMiddleWhenTheCursorWasElsewhere() {
        // PC cursor at the end of "abc"; the user tapped after "a" and the IME replaced "b" with "xy".
        val p = plan("abc", "axy c".replace(" ", ""), pcCursor = 3, cursor = 3)
        assertEquals(listOf(LiveTyping.Step.Move(right = false, count = 2), LiveTyping.Step.Delete(1), LiveTyping.Step.Type("xy")), p.steps)
    }

    @Test fun liveComposingStaysHereAndTheCommitArrivesWhole() {
        // "abc" committed, "nih" composing at the end: nothing goes out.
        // Typing "nih" after "abc" sends nothing; the candidate then adds to what the PC has.
        c.onTypingChange(TypingState.Empty, TypingState("abc"), live = true)
        c.onTypingChange(TypingState("abc"), TypingState("abcnih", 3, 6, cursor = 6), live = true)
        c.onTypingChange(TypingState("abcnih", 3, 6, cursor = 6), TypingState("abcni", 3, 5, cursor = 5), live = true)
        assertEquals(listOf("text:abc"), sink.calls)
        c.onTypingChange(TypingState("abcni", 3, 5, cursor = 5), TypingState("abc你好", cursor = 5), live = true)
        assertEquals(listOf("text:abc", "text:你好"), sink.calls)
        assertEquals("abc你好", c.pcText)
        assertEquals(5, c.pcCursor)
    }

    @Test fun liveImeRecomposingCommittedTextKeepsItOnThePc() {
        // "你好" is committed; the IME then takes it back into a composition of "你好世界".
        c.onTypingChange(TypingState.Empty, TypingState("你好"), live = true)
        sink.calls.clear()
        c.onTypingChange(TypingState("你好"), TypingState("你好世界", 0, 4, cursor = 4), live = true)
        assertTrue("nothing deleted while the IME re-composes", sink.calls.isEmpty())
        assertEquals("你好", c.pcText)
        // The commit types only what was added.
        c.onTypingChange(TypingState("你好世界", 0, 4, cursor = 4), TypingState("你好世界", cursor = 4), live = true)
        assertEquals(listOf("text:世界"), sink.calls)
        assertEquals("你好世界", c.pcText)
        // Taking "世界" back to compose it, then cancelling it: nothing, then its deletion.
        c.onTypingChange(TypingState("你好世界"), TypingState("你好世界", 2, 4, cursor = 4), live = true)
        assertEquals(listOf("text:世界"), sink.calls)
        c.onTypingChange(TypingState("你好世界", 2, 4, cursor = 4), TypingState("你好", cursor = 2), live = true)
        assertEquals(listOf("text:世界", "key:backspace:", "key:backspace:"), sink.calls)
        assertEquals("你好", c.pcText)
    }

    @Test fun liveNoChangeSendsNothing() {
        assertTrue(plan("abc", "abc").steps.isEmpty())
    }

    @Test fun sendTypedSendsAsciiAsOnePieceAndClearsModifiers() {
        c.toggleMod("ctrl")
        c.onTypingChange(TypingState.Empty, TypingState("hello"))
        for (piece in c.typedPieces("hello")) c.sendPiece(piece)
        assertEquals(listOf("text:hello"), sink.calls)
        assertEquals(emptyList<String>(), c.mods)
    }

    @Test fun typedPiecesPutsEveryNonAsciiCharacterOnItsOwn() {
        assertEquals(listOf("你", "好", "world", "😀", "！"), c.typedPieces("你好world😀！"))
        assertEquals(listOf("ab", "你", "cd"), c.typedPieces("ab你cd"))
    }

    @Test fun typedPiecesChunksLongAsciiRuns() {
        val pieces = c.typedPieces("a".repeat(300))
        assertEquals(listOf(256, 44), pieces.map { it.length })
    }

    @Test fun typedPiecesDropsControlCharacters() {
        assertEquals(listOf("a", "你"), c.typedPieces("a\n你\u0000"))
    }

    @Test fun liveArrowsMoveThePcCursorAndReportLeavingTheField() {
        c.onTypingChange(TypingState.Empty, TypingState("abc"), live = true)
        sink.calls.clear()
        assertEquals(2, c.liveArrow(right = false, cursor = 3, textLength = 3))
        assertEquals(2, c.pcCursor)
        assertEquals(listOf("key:left:"), sink.calls)
        assertNull(c.liveArrow(right = true, cursor = 3, textLength = 3))
    }

    @Test fun liveKeysThatLeaveTheFieldResetTheBase() {
        c.onTypingChange(TypingState.Empty, TypingState("abc"), live = true)
        c.key("tab")
        assertEquals(0, c.pcCursor)
        c.onTypingChange(TypingState.Empty, TypingState("abc"), live = true)
        c.key("left")
        assertEquals(3, c.pcCursor)
        c.shortcut("paste")
        assertEquals(0, c.pcCursor)
    }

    @Test fun latchedModifierPlusTwoLettersStaysInTheBuffer() {
        c.toggleMod("ctrl")
        val r = c.onTypingChange(TypingState.Empty, TypingState("cc"))
        assertTrue(!r.asShortcut)
        assertTrue(sink.calls.isEmpty())
    }

    @Test fun editingTheBufferSendsNothing() {
        c.onTypingChange(TypingState("abc"), TypingState("a"))
        c.onTypingChange(TypingState("a"), TypingState("a"))
        assertTrue(sink.calls.isEmpty())
    }

    @Test fun composingTextIsJustBuffered() {
        val r = c.onTypingChange(TypingState("nih", 0, 3), TypingState("ni", 0, 2))
        assertTrue(!r.asShortcut)
        assertTrue(sink.calls.isEmpty())
    }

    @Test fun longAsciiIsSentInOrderedChunks() {
        for (piece in c.typedPieces("a".repeat(300))) c.sendPiece(piece)
        assertEquals(listOf("text:" + "a".repeat(256), "text:" + "a".repeat(44)), sink.calls)
    }

    @Test fun namedShortcutsIgnoreLatchedModifiers() {
        c.toggleMod("ctrl")
        c.shortcut("copy")
        assertEquals(listOf("key:copy:"), sink.calls)
    }

    @Test fun heldButtonPairsDownWithUp() {
        c.buttonDown(MouseButton.Left)
        c.buttonDown(MouseButton.Right) // ignored: one at a time
        assertEquals(listOf("button:left:down"), sink.calls)
        c.buttonUp(MouseButton.Right) // not the held one: nothing
        c.buttonUp(MouseButton.Left)
        assertEquals(listOf("button:left:down", "button:left:up"), sink.calls)
        assertEquals(null, c.heldButton)
    }

    @Test fun releaseAllLetsGoOfButtonAndModifiers() {
        c.toggleMod("ctrl")
        c.buttonDown(MouseButton.Left)
        c.releaseAll()
        assertEquals(listOf("button:left:down", "button:left:up"), sink.calls)
        assertEquals(emptyList<String>(), c.mods)
    }

    @Test fun padIntentsReachTheSink() {
        c.onPadIntent(PadIntent.Move(1f, 2f))
        c.onPadIntent(PadIntent.Scroll(0f, 1f))
        c.onPadIntent(PadIntent.Click(MouseButton.Left))
        c.onPadIntent(PadIntent.Gesture(Gestures.TASK_VIEW))
        c.onPadIntent(PadIntent.TouchDown(0f, 0f)) // UI-only: nothing goes out
        c.onPadIntent(PadIntent.Cancelled)
        assertEquals(
            listOf("move:1.0:2.0", "scroll:0.0:1.0", "button:left:click", "gesture:task_view"),
            sink.calls,
        )
    }
}
