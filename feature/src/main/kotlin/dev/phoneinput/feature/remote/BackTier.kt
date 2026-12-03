// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.feature.remote

/** The modifier keys the keyboard panel latches, in display order. */
val MODIFIER_KEYS: List<Pair<String, String>> = listOf(
    "ctrl" to "Ctrl",
    "alt" to "Alt",
    "shift" to "Shift",
    "win" to "Win",
)

/** The first page of special keys: `(protocol key, label)`. */
val SPECIAL_KEYS_PAGE_1: List<Triple<String, String, Boolean>> = listOf(
    Triple("escape", "Esc", false),
    Triple("tab", "Tab", false),
    Triple("left", "←", false),
    Triple("up", "↑", false),
    Triple("down", "↓", false),
    Triple("right", "→", false),
)

/** The second page, behind ⋯: navigation keys and the named shortcuts. */
val SPECIAL_KEYS_PAGE_2: List<Triple<String, String, Boolean>> = listOf(
    Triple("home", "Home", false),
    Triple("end", "End", false),
    Triple("page_up", "PgUp", false),
    Triple("page_down", "PgDn", false),
    Triple("copy", "复制", true),
    Triple("paste", "粘贴", true),
    Triple("delete", "Del", false),
    Triple("undo", "撤销", true),
)

/** A button on the keyboard panel: a named key, or a named shortcut sent without modifiers. */
data class KeyButton(val key: String, val label: String, val isShortcut: Boolean = false)

val SPECIAL_KEYS: List<KeyButton> = SPECIAL_KEYS_PAGE_1.map { (k, l, s) -> KeyButton(k, l, s) }
val SPECIAL_KEYS_EXTRA: List<KeyButton> = SPECIAL_KEYS_PAGE_2.map { (k, l, s) -> KeyButton(k, l, s) }

/** Enter, at the end of the modifier row: the IME greys out its 发送 key while the field is empty. */
val ENTER_KEY = KeyButton("enter", "↵")

