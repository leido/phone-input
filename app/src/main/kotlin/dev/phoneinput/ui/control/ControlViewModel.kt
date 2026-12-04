// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.ui.control

import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import dev.phoneinput.data.Preferences
import dev.phoneinput.data.PcDevice
import dev.phoneinput.data.RemoteRepository
import dev.phoneinput.data.Settings
import dev.phoneinput.feature.remote.InputController
import dev.phoneinput.feature.remote.KEYS_OUTSIDE_THE_FIELD
import dev.phoneinput.feature.remote.KeyButton
import dev.phoneinput.feature.remote.RemoteAccess
import dev.phoneinput.feature.remote.TypingState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** What the control screen shows and where input goes, for one PC. */
class ControlViewModel(
    private val repo: RemoteRepository,
    private val prefs: Preferences,
    private val pcId: String,
) : ViewModel() {
    val settings: StateFlow<Settings> = prefs.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())
    val device: StateFlow<PcDevice?> = repo.devices
        .map { list -> list.firstOrNull { it.id == pcId } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val access = MutableStateFlow(RemoteAccess.Allowed)
    val keyboardOpen = MutableStateFlow(false)
    private val _mods = MutableStateFlow<List<String>>(emptyList())
    val mods: StateFlow<List<String>> = _mods.asStateFlow()

    val input = InputController(repo.sinkFor(pcId) { access.value = it })

    /** Text goes to the PC as it is typed ([Settings.liveText]). */
    val live: StateFlow<Boolean> = combine(settings, device) { s, d -> s.liveText && d?.online == true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /** The typing field: the buffer to send, or the mirror of what went to the PC (see [live]). */
    val echo = MutableStateFlow(TextFieldValue(""))

    init {
        viewModelScope.launch {
            access.value = repo.check(pcId)
            while (access.value == RemoteAccess.Denied) {
                delay(1_500)
                access.value = repo.check(pcId)
            }
        }
        // The PC dropping or coming back changes what the pad may do: follow it.
        viewModelScope.launch {
            var wasOnline: Boolean? = null
            device.collect { d ->
                val online = d?.online == true
                if (wasOnline != online) {
                    wasOnline = online
                    if (online) {
                        access.value = repo.check(pcId)
                        while (access.value == RemoteAccess.Denied) {
                            delay(1_500)
                            access.value = repo.check(pcId)
                        }
                    } else {
                        access.value = RemoteAccess.Offline
                    }
                }
            }
        }
    }

    override fun onCleared() {
        input.releaseAll()
    }

    // ---- Modifiers and keys ----

    fun toggleMod(mod: String) {
        input.toggleMod(mod)
        _mods.value = input.mods
    }

    fun press(key: KeyButton) {
        val liveNow = live.value
        if (liveNow && !key.isShortcut && (key.key == "left" || key.key == "right") && input.mods.isEmpty()) {
            // Live: ← and → move the PC's cursor one character, as they move the field's.
            val field = echo.value
            val from = if (key.key == "right") field.selection.max else field.selection.min
            val to = input.liveArrow(key.key == "right", from, field.text.length)
            if (to == null) {
                clearEcho()
            } else {
                echo.value = field.copy(selection = TextRange(to))
            }
        } else {
            if (key.isShortcut) input.shortcut(key.key) else input.key(key.key)
            if (liveNow && key.key in KEYS_OUTSIDE_THE_FIELD) clearEcho()
        }
        _mods.value = input.mods
    }

    /** Empties the field; with live typing, the PC's cursor is where the mirror starts again. */
    fun clearEcho() {
        echo.value = TextFieldValue("")
        input.resetLive()
    }

    /**
     * "发送" with live typing off: the whole buffer goes to the PC (design §7.5, buffered typing).
     * Characters the PC must type one key at a time (see [InputController.typedPieces])
     * are paced, as a PC types them no faster than a person would.
     */
    fun sendTyped(text: String) {
        val paste = settings.value.pasteText
        viewModelScope.launch {
            if (paste) {
                // The PC's own paste: every character arrives, however its keyboard layout types.
                runCatching { repo.sendClipboard(pcId, text) }
                    .onSuccess { input.shortcut("paste") }
                    .onFailure { dev.phoneinput.DebugLog.log("clipboard failed: ${it.javaClass.simpleName} ${it.message}") }
                _mods.value = input.mods
            } else {
                val pieces = input.typedPieces(text)
                for ((i, piece) in pieces.withIndex()) {
                    input.sendPiece(piece)
                    _mods.value = input.mods
                    // ASCII goes in bulk and needs no pacing; the one-key-at-a-time characters do.
                    if (i < pieces.lastIndex && piece.length == 1 && piece[0].code > 0x7E) delay(PIECE_DELAY_MS)
                }
            }
        }
    }

    /** A change of the typing field: sent to the PC as it is when typing live. Returns whether the field takes it. */
    fun onTypingChange(after: TextFieldValue): Boolean {
        val result = input.onTypingChange(echo.value.toTypingState(), after.toTypingState(), live = live.value)
        _mods.value = input.mods
        if (!result.asShortcut) echo.value = after
        return !result.asShortcut
    }

    /** Enter on the PC; the field starts again from the line or field that opens. */
    fun sendEnter() {
        input.sendEnter()
        if (live.value) clearEcho()
        _mods.value = input.mods
    }

    fun backspaceOnEmptyField() {
        input.backspaceOnEmptyField()
        _mods.value = input.mods
    }

    fun clearMods() {
        input.clearMods()
        _mods.value = input.mods
    }

    // ---- Panels ----

    fun openKeyboard() {
        keyboardOpen.value = true
    }

    fun closeKeyboard() {
        keyboardOpen.value = false
        clearMods()
    }

    /** Back (the arrow or the system back gesture): close the keyboard and return to the computer list. */
    fun onBack(onLeave: () -> Unit) {
        closeKeyboard()
        onLeave()
    }

    fun wake() = repo.wake(pcId)

    companion object {
        /** Between two one-key-at-a-time characters: a PC's text injection (Linux `wtype`) drops keys sent faster. */
        const val PIECE_DELAY_MS = 25L

        fun factory(repo: RemoteRepository, prefs: Preferences, pcId: String): ViewModelProvider.Factory =
            viewModelFactory { initializer { ControlViewModel(repo, prefs, pcId) } }
    }
}

/** The composition range of a Compose text field value, as [TypingState] sees it. */
fun TextFieldValue.toTypingState(): TypingState {
    val range = composition
    return TypingState(
        text = text,
        compositionStart = range?.min ?: -1,
        compositionEnd = if (range != null) range.max else -1,
        cursor = selection.max,
    )
}
