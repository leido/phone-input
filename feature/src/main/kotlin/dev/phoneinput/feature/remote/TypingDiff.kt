// SPDX-License-Identifier: GPL-3.0-or-later
//
// Derived from NectarLink (© Bee / thtbee), GPL-3.0-or-later:
// android/app/src/main/kotlin/app/nectarlink/android/ui/remote/TypingDiff.kt
package dev.phoneinput.feature.remote

/**
 * What changed in the phone's typing field, as keys for the PC: delete
 * [backspaces] characters at the cursor, then type [added]. The field keeps
 * what was typed so the keyboard can autocorrect and stay on its symbols
 * page; a word it corrects ("teh" to "the") comes out as backspaces and the
 * new word.
 */
data class TypingDiff(val backspaces: Int, val added: String)

/**
 * The diff between [old] and [new]: the longest common prefix stays, the rest
 * of [old] is removed by Backspaces and the rest of [new] is typed.
 * Never splits an emoji (or any character outside the BMP) in two.
 */
fun typingDiff(old: String, new: String): TypingDiff {
    var same = 0
    val shorter = minOf(old.length, new.length)
    while (same < shorter && old[same] == new[same]) same++
    if (same > 0 && Character.isHighSurrogate(old[same - 1]) && same < old.length) same--
    val removed = old.substring(same)
    return TypingDiff(
        backspaces = removed.codePointCount(0, removed.length),
        added = new.substring(same),
    )
}
