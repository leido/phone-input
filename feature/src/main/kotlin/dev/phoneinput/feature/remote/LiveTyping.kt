// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature.remote

/**
 * Live typing: the phone's field is a mirror of what went to the PC, and every
 * change of it becomes the keys that make the same change there.
 *
 * The mirror has a base: where the PC's cursor was when the field was last
 * cleared. Field position 0 is that base; [pcText] is what the PC has from
 * there, and [pcCursor] where its cursor is in it. The field's committed text
 * is where it should end up. Text the PC had before the base, or edits
 * made on the PC itself (a click, a Tab), are outside the mirror: the field is
 * cleared then, and the base moves to wherever the PC's cursor is.
 *
 * Positions are indices into the field's committed text (composing text left
 * out); arrows, Backspace and Delete are counted in code points, as a PC
 * counts characters.
 */
data class LiveTyping(
    /** What the PC has, from the mirror's base on. */
    val pcText: String,
    /** What the field's committed text is now: what the PC should have. */
    val target: String,
    /** Where the PC's cursor is, in [pcText]. */
    val pcCursor: Int,
    /** Where the field's cursor is, in [target]. */
    val targetCursor: Int,
) {
    /** The keys to send, in order. */
    val steps: List<Step> = plan()

    /** Where the PC's cursor is once they are sent: where the field's cursor is. */
    val cursor: Int = targetCursor.coerceIn(0, target.length)

    sealed class Step {
        /** Backspace [count] times: the cursor goes back with each. */
        data class Backspace(val count: Int) : Step()
        /** Delete [count] times: the cursor stays. */
        data class Delete(val count: Int) : Step()
        /** An arrow [count] times. */
        data class Move(val right: Boolean, val count: Int) : Step()
        /** Type [text]. */
        data class Type(val text: String) : Step()
    }

    private fun plan(): List<Step> {
        val old = pcText
        val new = target
        val from = pcCursor.coerceIn(0, old.length)
        val to = targetCursor.coerceIn(0, new.length)
        // Nothing changed but the cursor: the PC's cursor follows it.
        if (old == new) return moves(old, from, to)
        // A Backspace at the cursor: what was before it is gone, and the cursor came back with it.
        if (to < from && old.removeRange(to, from) == new) return listOf(Step.Backspace(old.codePointCount(to, from)))
        // A Delete at the cursor: what followed is gone, the cursor stays.
        val removed = old.length - new.length
        if (removed > 0 && from + removed <= old.length && old.removeRange(from, from + removed) == new) {
            return listOf(Step.Delete(old.codePointCount(from, from + removed)))
        }
        // Anything else: the common prefix stays, the common suffix stays, the middle is
        // replaced — where the field's cursor now is.
        val prefix = commonPrefix(old, new)
        val suffix = commonSuffix(old, new, prefix)
        val middle = old.substring(prefix, old.length - suffix)
        val typed = new.substring(prefix, new.length - suffix)
        val middleChars = middle.codePointCount(0, middle.length)
        val steps: MutableList<Step> = mutableListOf()
        val middleEndsField = middleChars > 0 && prefix + middle.length == old.length
        if (middleEndsField && from == old.length) {
            // The cursor is at the end and the replaced text ends there too (an autocorrect, a
            // replaced selection): Backspace over it; Delete would reach past the mirror into
            // the PC's own text.
            steps.add(Step.Backspace(middleChars))
        } else {
            steps.addAll(moves(old, from, prefix))
            when {
                middleEndsField -> {
                    // The replaced text ends the field: go after it and Backspace instead.
                    steps.add(Step.Move(right = true, count = middleChars))
                    steps.add(Step.Backspace(middleChars))
                }
                middleChars > 0 -> steps.add(Step.Delete(middleChars))
            }
        }
        if (typed.isNotEmpty()) steps.add(Step.Type(typed))
        // A cursor left elsewhere than after the typed text (the user tapped there): follow it.
        steps.addAll(moves(new, prefix + typed.length, to))
        return steps
    }

    private fun moves(text: String, from: Int, to: Int): List<Step> = when {
        to < from -> listOf(Step.Move(right = false, count = text.codePointCount(to, from)))
        to > from -> listOf(Step.Move(right = true, count = text.codePointCount(from, to)))
        else -> emptyList()
    }

    private fun commonPrefix(old: String, new: String): Int {
        var prefix = 0
        val shorter = minOf(old.length, new.length)
        while (prefix < shorter && old[prefix] == new[prefix]) prefix++
        if (prefix > 0 && prefix < shorter && Character.isHighSurrogate(old[prefix - 1])) prefix--
        return prefix
    }

    private fun commonSuffix(old: String, new: String, prefix: Int): Int {
        var suffix = 0
        while (suffix < minOf(old.length, new.length) - prefix && old[old.length - 1 - suffix] == new[new.length - 1 - suffix]) suffix++
        if (suffix > 0 && suffix < minOf(old.length, new.length) - prefix && Character.isLowSurrogate(old[old.length - suffix])) suffix--
        return suffix
    }
}

/** The cursor as the field's committed text sees it: one inside the composing range is at the range's start. */
fun TypingState.committedCursor(): Int {
    if (!composing) return cursor.coerceIn(0, text.length)
    val start = compositionStart.coerceIn(0, text.length)
    val end = compositionEnd.coerceIn(start, text.length)
    return when {
        cursor <= start -> cursor
        cursor >= end -> cursor - (end - start)
        else -> start
    }
}
