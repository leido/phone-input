// SPDX-License-Identifier: GPL-3.0-or-later
package dev.phoneinput.data

import androidx.compose.runtime.Immutable
import dev.phoneinput.feature.remote.RemoteAccess
import dev.phoneinput.feature.remote.RemoteSink
import kotlinx.coroutines.flow.StateFlow

/** How this phone reaches a PC right now. */
@Immutable
sealed interface PcLink {
    data class Offline(val lastSeen: Long? = null) : PcLink
    data object Connecting : PcLink
    data class Online(val rttMs: UInt, val relayed: Boolean, val usb: Boolean, val bluetooth: Boolean) : PcLink
}

/** Where a Wake-on-LAN request to a PC stands. */
enum class WakeState { Idle, Waking, TimedOut }

/** A paired PC as the UI shows it. */
@Immutable
data class PcDevice(
    val id: String,
    val name: String,
    /** "windows", "macos", "linux", "android". */
    val os: String = "",
    val model: String? = null,
    val pairedAt: Long = 0L,
    val link: PcLink = PcLink.Offline(),
    val canWake: Boolean = false,
    val wakeState: WakeState = WakeState.Idle,
    /** The PC offers `input.gestures` (three/four-finger gestures, pinch to zoom). */
    val gestures: Boolean = false,
    /** The PC offers `input.inject` at all. */
    val acceptsInput: Boolean = true,
) {
    val online: Boolean get() = link is PcLink.Online
    val rttMs: UInt? get() = (link as? PcLink.Online)?.rttMs
}

/** What the core is doing. */
sealed interface CoreStatus {
    data object Starting : CoreStatus
    data object Running : CoreStatus
    data class Failed(val reason: String) : CoreStatus
}

/**
 * Everything the control screen needs from the PC side. Implemented over the
 * NectarLink core; the UI only sees this, so it can be faked in tests.
 */
interface RemoteRepository {
    val status: StateFlow<CoreStatus>
    val devices: StateFlow<List<PcDevice>>

    /** True for the first moments after the core is ready: a PC not yet online is still connecting. */
    fun justStarted(): Boolean = false

    /** A sink that sends input to [pcId]; every failure is reported through [onAccess]. */
    fun sinkFor(pcId: String, onAccess: (RemoteAccess) -> Unit): RemoteSink

    /** Asks the PC whether it takes input from this phone now (and makes it prompt once if not). */
    suspend fun check(pcId: String): RemoteAccess

    /** Puts [text] on the PC's clipboard (the PC must allow this phone's clipboard, as it does by default). */
    suspend fun sendClipboard(pcId: String, text: String)

    /** Sends Wake-on-LAN packets to [pcId] and follows its progress in [devices]. */
    fun wake(pcId: String)

    /** Pairs with the PC whose `nectarlink://pair?…` link this is. */
    suspend fun pair(link: String)

    suspend fun unpair(pcId: String)
}
