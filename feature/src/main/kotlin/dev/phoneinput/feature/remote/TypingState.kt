// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature.remote

/**
 * What the typing field shows, without Compose: the whole text and, while an
 * IME is composing (pinyin,注音, …), the range it is composing in. `text`
 * includes the composing characters, as `TextFieldValue.text` does.
 */
data class TypingState(
    val text: String,
    val compositionStart: Int = -1,
    val compositionEnd: Int = -1,
    /** Where the field's cursor is (the end of a selection, where typing would go): an index into [text]. */
    val cursor: Int = text.length,
) {
    val composing: Boolean get() = compositionStart >= 0 && compositionEnd > compositionStart

    /**
     * Only the text the user has committed: the composing range is cut out, so
     * the PC never sees the pinyin that is about to be replaced by the chosen
     * candidate. Backspaces sent to the PC for the removed committed text are
     * what a diff of two committed strings produces.
     */
    fun committedText(): String {
        if (!composing) return text
        val start = compositionStart.coerceIn(0, text.length)
        val end = compositionEnd.coerceIn(start, text.length)
        return text.substring(0, start) + text.substring(end)
    }

    companion object {
        val Empty = TypingState("")
    }
}

/**
 * What to send to the PC for one change of the typing field, from [before] to
 * [after]: backspaces, then text. Composing text is left out on both sides.
 */
data class TypingEdit(val backspaces: Int, val added: String)

fun typingEdit(before: TypingState, after: TypingState): TypingEdit {
    val diff = typingDiff(before.committedText(), after.committedText())
    return TypingEdit(diff.backspaces, diff.added)
}
