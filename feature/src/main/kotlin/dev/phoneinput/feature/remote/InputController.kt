// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature.remote

import dev.phoneinput.feature.touchpad.MouseButton
import dev.phoneinput.feature.touchpad.PadIntent

/** What the PC said when asked whether it takes input from this phone. */
enum class RemoteAccess { Allowed, Denied, Offline, Unsupported }

/**
 * Where input goes: the transport (NectarLink core over QUIC) in the app.
 * Every method is fire-and-forget and safe to call from any thread; the
 * implementation coalesces rapid [move]s and reports failures through its
 * own channel.
 */
interface RemoteSink {
    /** Moves the PC's cursor by `(dx, dy)` logical pixels. */
    fun move(dx: Float, dy: Float)

    /** Scrolls, in wheel notches (`dx` right, `dy` down). */
    fun scroll(dx: Float, dy: Float)

    /** Presses, releases or clicks a mouse button (`"left"`, `"right"`). */
    fun button(button: String, action: String)

    /** Types Unicode text (chunked to the protocol's 256-byte limit by [InputController]). */
    fun text(text: String)

    /** Presses a named key or shortcut, with optional modifiers from `ctrl, alt, shift, win`. */
    fun key(key: String, mods: List<String>)

    /** Sends a touchpad gesture (`task_view`, `switcher_next`…) to a PC that offers `input.gestures`. */
    fun gesture(name: String)
}

/** What one change of the typing field sent to the PC. */
data class TypingResult(val edit: TypingEdit, val asShortcut: Boolean)

/**
 * Keys after which the PC's text or cursor is somewhere the phone's field can't follow:
 * focus changes, jumps within or across lines, and the editing shortcuts.
 */
val KEYS_OUTSIDE_THE_FIELD: Set<String> = setOf(
    "escape", "tab", "up", "down", "home", "end", "page_up", "page_down", "enter",
    "copy", "paste", "cut", "undo", "redo", "select_all", "delete", "task_view",
)

/**
 * Turns what the UI collected into protocol messages, and keeps what must
 * pair up in order: latched modifiers, and a mouse button that is held
 * until it is released — even if the gesture that held it is cancelled.
 */
class InputController(private val sink: RemoteSink) {
    private val latched = LinkedHashSet<String>()

    /** Live typing: what the PC has from the mirror's base (see [LiveTyping]). */
    var pcText: String = ""
        private set

    /** Live typing: where the PC's cursor is in [pcText]. */
    var pcCursor: Int = 0
        private set

    /** Live typing: the field was cleared, so the base is wherever the PC's cursor is now. */
    fun resetLive() {
        pcText = ""
        pcCursor = 0
    }

    /**
     * Live typing: the keys that make the PC's text and cursor match the field's
     * committed text and cursor, sent in order.
     *
     * One change is not made: an IME that takes the text it had just committed back
     * into its composition (Sogou and Baidu re-compose a sentence from its start) shows
     * it as composing, not gone. The PC keeps that text until the composition commits,
     * and only what the commit adds is typed — instead of deleting and retyping it.
     */
    fun sendLive(after: TypingState) {
        val target = after.committedText()
        val recomposing = after.composing &&
            target.length < pcText.length && pcText.startsWith(target) &&
            after.compositionStart == target.length
        if (recomposing) {
            latched.clear()
            return
        }
        val typing = LiveTyping(pcText, target, pcCursor, after.committedCursor())
        for (step in typing.steps) sendStep(step)
        pcText = target
        pcCursor = typing.cursor
        latched.clear()
    }

    private fun sendStep(step: LiveTyping.Step) {
        when (step) {
            is LiveTyping.Step.Backspace -> repeat(step.count) { sink.key("backspace", emptyList()) }
            is LiveTyping.Step.Delete -> repeat(step.count) { sink.key("delete", emptyList()) }
            is LiveTyping.Step.Move -> {
                val key = if (step.right) "right" else "left"
                repeat(step.count) { sink.key(key, emptyList()) }
            }
            is LiveTyping.Step.Type -> for (piece in TextChunker.chunk(step.text)) sink.text(piece)
        }
    }

    /**
     * Live typing: the ← and → keys move the PC's cursor one character, as they move the
     * field's; returns where the field's cursor is now, or `null` when it left the field
     * (the mirror's base must move: the field is cleared).
     */
    fun liveArrow(right: Boolean, cursor: Int, textLength: Int): Int? {
        val target = if (right) cursor + 1 else cursor - 1
        if (target < 0 || target > textLength) return null
        sink.key(if (right) "right" else "left", emptyList())
        pcCursor = target
        return target
    }

    /** Modifiers latched for the next key, in the order they were latched. */
    val mods: List<String> get() = latched.toList()

    /** The mouse button held down right now, if any. */
    var heldButton: String? = null
        private set

    // ---- Modifiers ----

    /** Latches or unlatches [mod]; returns whether it is latched now. */
    fun toggleMod(mod: String): Boolean {
        if (!latched.add(mod)) latched.remove(mod)
        return mod in latched
    }

    fun clearMods() = latched.clear()

    // ---- Mouse ----

    fun click(button: MouseButton) = sink.button(button.wire, "click")

    /** Presses [button] down; a second press while another is held is ignored (one button at a time). */
    fun buttonDown(button: MouseButton) {
        if (heldButton != null) return
        heldButton = button.wire
        sink.button(button.wire, "down")
    }

    /** Releases [button] if it is the one held. */
    fun buttonUp(button: MouseButton) {
        if (heldButton != button.wire) return
        sink.button(button.wire, "up")
        heldButton = null
    }

    /** Lets go of everything this controller holds: leaving the screen, or losing the PC. */
    fun releaseAll() {
        heldButton?.let { sink.button(it, "up") }
        heldButton = null
        latched.clear()
    }

    // ---- Pad ----

    /** Forwards what the pad did; the UI-only intents are for the UI to handle itself. */
    fun onPadIntent(intent: PadIntent) {
        when (intent) {
            is PadIntent.Move -> sink.move(intent.dx, intent.dy)
            is PadIntent.Scroll -> sink.scroll(intent.dx, intent.dy)
            is PadIntent.Click -> click(intent.button)
            is PadIntent.ButtonDown -> buttonDown(intent.button)
            is PadIntent.ButtonUp -> buttonUp(intent.button)
            is PadIntent.Gesture -> sink.gesture(intent.name)
            else -> {}
        }
    }

    // ---- Keyboard ----

    /**
     * A change of the typing field. Buffered typing (design §7.5): nothing
     * goes to the PC until [sendTyped]. The one exception is a latched
     * modifier plus a single letter or digit, which is a shortcut (`Ctrl+C`):
     * it is sent as a key at once and the field keeps its old text
     * ([TypingResult.asShortcut]).
     *
     * Live typing ([live], the default): the change itself goes to the PC at
     * once, as the keys that make it — Backspaces for what was deleted, then
     * the text added (committed text only: the pinyin an IME is still
     * composing stays here) — and the field is an echo of what was sent.
     */
    fun onTypingChange(before: TypingState, after: TypingState, live: Boolean = false): TypingResult {
        // Judged on the raw text, composing or not: with a Chinese IME, "t" after
        // a latched Ctrl arrives as composing pinyin, and the shortcut must still go out.
        val raw = typingDiff(before.text, after.text)
        val edit = TypingEdit(raw.backspaces, raw.added)
        if (latched.isNotEmpty() && edit.backspaces == 0 && edit.added.length == 1 && edit.added[0].isLetterOrDigit()) {
            sink.key(edit.added.lowercase(), latched.toList())
            latched.clear()
            return TypingResult(edit, asShortcut = true)
        }
        if (live) sendLive(after)
        return TypingResult(edit, asShortcut = false)
    }

    /** The buffered text as the pieces to send (see [TextChunker.typedPieces]); the caller paces them. */
    fun typedPieces(text: String): List<String> = TextChunker.typedPieces(text)

    /** Sends one piece of the buffered text. Latched modifiers don't apply to text. */
    fun sendPiece(piece: String) {
        if (piece.isEmpty()) return
        sink.text(piece)
        latched.clear()
    }

    /**
     * Presses a named key (`esc`, `tab`, `left`…); the latched modifiers go with it and are
     * consumed. [KEYS_OUTSIDE_THE_FIELD] move the PC's cursor to a place the field can't
     * know, or change its text some other way: the field is cleared afterwards, so that
     * the mirror starts again from wherever the PC is ([resetLive]).
     */
    fun key(name: String) {
        sink.key(name, latched.toList())
        latched.clear()
        if (name in KEYS_OUTSIDE_THE_FIELD) resetLive()
    }

    /** A named shortcut (`copy`, `paste`): sent with no modifiers, whatever is latched. */
    fun shortcut(name: String) {
        sink.key(name, emptyList())
        if (name in KEYS_OUTSIDE_THE_FIELD) resetLive()
    }

    /** The IME's Send: Enter with the latched modifiers, then they are consumed. */
    fun sendEnter() {
        sink.key("enter", latched.toList())
        latched.clear()
    }

    /** Backspace on an empty field: delete on the PC. */
    fun backspaceOnEmptyField() {
        sink.key("backspace", latched.toList())
        latched.clear()
    }
}
