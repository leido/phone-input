// SPDX-License-Identifier: GPL-3.0-or-later
//
// The bridge to NectarLink's Rust core, following NectarLink's own Core.kt
// (© Bee / thtbee, GPL-3.0-or-later) cut down to what Phone Input uses: the
// node's life, the device list folded from events, remote input, check and wake.
package dev.phoneinput.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import android.net.wifi.WifiManager
import app.nectarlink.core.DeviceInfo
import app.nectarlink.core.DeviceKind
import app.nectarlink.core.Event
import app.nectarlink.core.EventListener
import app.nectarlink.core.FeatureStatus
import app.nectarlink.core.Link
import app.nectarlink.core.NectarlinkException
import app.nectarlink.core.NectarlinkNode
import app.nectarlink.core.NodeOptions
import app.nectarlink.core.PairedDevice
import app.nectarlink.core.PowerLevel
import app.nectarlink.core.initLogging
import dev.phoneinput.BuildConfig
import dev.phoneinput.feature.remote.RemoteAccess
import dev.phoneinput.feature.remote.RemoteSink
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One per app process: owns the NectarLink node and folds its events. */
class CoreBridge(context: Context, private val scope: CoroutineScope) : EventListener, RemoteRepository {
    private val appContext = context.applicationContext
    private val _status = MutableStateFlow<CoreStatus>(CoreStatus.Starting)
    private val _devices = MutableStateFlow<List<PcDevice>>(emptyList())

    @Volatile private var node: NectarlinkNode? = null
    private val started = Job()
    private val wakeTimers = mutableMapOf<String, Job>()

    /**
     * Discrete input (keys, text, buttons, gestures) goes out one request at a
     * time, in order: concurrent control-stream requests could reorder, and a
     * burst of them trips the PC's rate limit. Pointer motion is separate
     * (datagrams, coalesced).
     */
    private val outbound = kotlinx.coroutines.channels.Channel<suspend (NectarlinkNode) -> Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)

    /** mDNS (the PC's address when the pairing link's doesn't work) is multicast, which Wi-Fi filters out unless an app holds this. */
    private var multicastLock: WifiManager.MulticastLock? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    override val status: StateFlow<CoreStatus> = _status.asStateFlow()
    override val devices: StateFlow<List<PcDevice>> = _devices.asStateFlow()

    /** Uptime at which the core became ready: a PC still offline a moment after this is connecting, not away. */
    @Volatile var runningSinceMs: Long = 0
        private set

    override fun justStarted(): Boolean = runningSinceMs != 0L && android.os.SystemClock.uptimeMillis() - runningSinceMs < SETTLING_MS

    init {
        scope.launch(Dispatchers.IO) {
            try {
                startNode()
            } finally {
                started.complete()
            }
        }
        scope.launch(Dispatchers.IO) {
            _devices.onEach { list ->
                dev.phoneinput.DebugLog.log("devices: " + list.joinToString { "${it.name.take(6)}=${it.link}" })
            }.collect { }
        }
        scope.launch(Dispatchers.IO) {
            for (op in outbound) {
                started.join()
                val n = node ?: continue
                try {
                    op(n)
                } catch (e: NectarlinkException) {
                    dev.phoneinput.DebugLog.log("send failed: ${e.javaClass.simpleName} -> ${e.toAccess()}")
                    lastAccess?.invoke(e.toAccess())
                } catch (e: Exception) {
                    dev.phoneinput.DebugLog.log("send threw ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    /** Pointer motion: a REMOTE_CHECK round trip, then a datagram; failures report through [onAccess]. */
    private fun move(pcId: String, x: Float, y: Float, onAccess: (RemoteAccess) -> Unit) {
        scope.launch(Dispatchers.IO) {
            started.join()
            val n = node ?: run { onAccess(RemoteAccess.Offline); return@launch }
            try {
                n.remoteMove(pcId, x, y)
            } catch (e: NectarlinkException) {
                dev.phoneinput.DebugLog.log("move failed: ${e.javaClass.simpleName} -> ${e.toAccess()}")
                onAccess(e.toAccess())
            } catch (e: Exception) {
                dev.phoneinput.DebugLog.log("move threw ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /** Where the last sink wanted failures reported (one control screen at a time). */
    @Volatile private var lastAccess: ((RemoteAccess) -> Unit)? = null

    private fun startNode() {
        try {
            val diagDir = appContext.filesDir.resolve("diag").apply { mkdirs() }
            val dataDir = appContext.noBackupFilesDir.resolve("core").apply { mkdirs() }
            runCatching { initLogging("info,iroh=warn,swarm_discovery=error", diagDir.absolutePath, dataDir.absolutePath, BuildConfig.VERSION_NAME) }
            val interactive = (appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive != false
            val startedNode = NectarlinkNode.start(
                NodeOptions(
                    dataDir = dataDir.absolutePath,
                    device = ownDeviceInfo(),
                    appVersion = BuildConfig.VERSION_NAME,
                    power = PowerLevel.BASIC,
                    awayMode = false,
                    usbOnly = false,
                    downloadsDir = appContext.cacheDir.resolve("received").absolutePath,
                    usbPort = 53319u,
                ),
                StubPlatform(),
                KeystoreKeyProtector(),
                this,
            )
            node = startedNode
            if (!interactive) runCatching { startedNode.setScreenInteractive(false) }
            holdMulticastLock(true)
            watchNetwork()
            // Events start flowing the moment the node starts, so entries may already
            // exist (live link, capabilities): fill in their names, don't replace them.
            val paired = runCatching { startedNode.pairedDevices() }.getOrDefault(emptyList())
            _devices.update { existing ->
                paired.map { p ->
                    val live = existing.firstOrNull { it.id == p.id }
                    if (live == null) p.toPcDevice() else live.copy(name = p.info.name, os = p.info.os, model = p.info.model, pairedAt = p.pairedAt, canWake = p.canWake)
                }.sortedWith(deviceOrder)
            }
            _status.value = CoreStatus.Running
            runningSinceMs = android.os.SystemClock.uptimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: LinkageError) {
            _status.value = CoreStatus.Failed("the core's library didn't load: ${e.message}")
        } catch (e: Exception) {
            _status.value = CoreStatus.Failed(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun ownDeviceInfo(): DeviceInfo = DeviceInfo(
        name = Build.MODEL,
        kind = DeviceKind.PHONE,
        os = "android",
        osVersion = Build.VERSION.RELEASE,
        model = Build.MODEL,
        accent = null,
        screen = null,
        installId = null,
    )

    /** The core is up (or has failed); what depends on a node waits on this. */
    suspend fun whenStarted() = started.join()

    fun shutdown() {
        scope.launch(Dispatchers.IO) {
            started.join()
            node?.let { runCatching { it.shutdown() } }
            holdMulticastLock(false)
            unwatchNetwork()
        }
    }

    private fun holdMulticastLock(hold: Boolean) {
        runCatching {
            val lock = multicastLock ?: (appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
                ?.createMulticastLock("phoneinput-discovery")?.apply { setReferenceCounted(false) }
                ?.also { multicastLock = it }
                ?: return
            if (hold) { if (!lock.isHeld) lock.acquire() } else if (lock.isHeld) lock.release()
        }
    }

    /**
     * Android doesn't let native code watch the network: tell the core when the
     * default network changes (Wi-Fi joined or left, VPN up), so it picks up
     * its new address and dials again. Callbacks come in bursts; tell it once.
     */
    private fun watchNetwork() {
        val manager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = changed()
            override fun onLost(network: Network) = changed()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) changed()
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
    }

    private fun unwatchNetwork() {
        networkCallback?.let { cb ->
            (appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager)?.let { runCatching { it.unregisterNetworkCallback(cb) } }
        }
        networkCallback = null
    }

    @Volatile private var networkChangeJob: Job? = null
    private fun changed() {
        networkChangeJob?.cancel()
        networkChangeJob = scope.launch(Dispatchers.IO) {
            kotlinx.coroutines.delay(300)
            started.join()
            node?.let { runCatching { it.networkChanged() } }
        }
    }

    /** Discovery runs full speed only while the screen is on. */
    fun setScreenInteractive(interactive: Boolean) {
        node?.let { runCatching { it.setScreenInteractive(interactive) } }
    }

    // ---- Events (a core thread; hand off, don't block) ----

    override fun onEvent(event: Event) {
        when (event) {
            is Event.LinkChanged -> {
                dev.phoneinput.DebugLog.log("link ${event.id.take(6)} -> ${event.link}")
                _devices.update { list ->
                    list.updateOrAdd(event.id, { PcDevice(id = event.id, name = event.id.take(6)) }) { it.withLink(event.link) }
                        .sortedWith(deviceOrder)
                }
            }
            is Event.PeerInfoChanged -> _devices.update { list -> list.updateOrAdd(event.id, { PcDevice(id = event.id, name = event.info.name) }) { d ->
                d.copy(name = event.info.name, os = event.info.os, model = event.info.model)
            } }
            is Event.Capabilities -> {
                dev.phoneinput.DebugLog.log("caps ${event.id.take(6)}: " + event.features.filter { it.id.startsWith("input") }.joinToString { "${it.id}=${it.status}" })
                _devices.update { list -> list.updateOrAdd(event.id, { PcDevice(id = event.id, name = event.id.take(6)) }) { d ->
                    d.copy(
                        // The PC's capability matrix names the touchpad/keyboard feature `input.remote`
                        // (the wire capability is `input.inject`; the matrix id is not).
                        gestures = event.features.has("input.gestures"),
                        acceptsInput = event.features.usable("input.remote"),
                    )
                } }
            }
            is Event.WakeInfoChanged -> _devices.update { list -> list.updateOrAdd(event.id, { PcDevice(id = event.id, name = event.id.take(6)) }) { d ->
                d.copy(canWake = event.canWake, wakeState = if (event.canWake) d.wakeState else WakeState.Idle)
            } }
            is Event.Paired -> _devices.update { list ->
                (list.filterNot { it.id == event.device.id } + event.device.toPcDevice()).sortedWith(deviceOrder)
            }
            else -> {}
        }
    }

    // ---- RemoteRepository ----

    override fun sinkFor(pcId: String, onAccess: (RemoteAccess) -> Unit): RemoteSink =
        Sink(pcId, onAccess).also { lastAccess = onAccess }

    override suspend fun check(pcId: String): RemoteAccess {
        started.join()
        val n = node ?: return RemoteAccess.Offline
        return try {
            n.remoteCheck(pcId)
            dev.phoneinput.DebugLog.log("check $pcId -> Allowed")
            RemoteAccess.Allowed
        } catch (e: NectarlinkException) {
            dev.phoneinput.DebugLog.log("check $pcId -> ${e.toAccess()} (${e.javaClass.simpleName})")
            e.toAccess()
        }
    }

    override suspend fun sendClipboard(pcId: String, text: String) {
        started.join()
        val n = node ?: throw NectarlinkException.Offline()
        n.sendClipboard(pcId, text)
        dev.phoneinput.DebugLog.log("clipboard ${text.length} chars ok")
    }

    override fun wake(pcId: String) {
        wakeTimers.remove(pcId)?.cancel()
        _devices.update { list -> list.update(pcId) { it.copy(wakeState = WakeState.Waking) } }
        wakeTimers[pcId] = scope.launch(Dispatchers.IO) {
            started.join()
            val n = node ?: return@launch
            runCatching { n.wake(pcId) }
            repeat(15) {
                delay(4_000)
                val d = _devices.value.firstOrNull { it.id == pcId } ?: return@launch
                if (d.online || d.wakeState != WakeState.Waking) return@launch
                runCatching { n.refresh() }
            }
            _devices.update { list ->
                val d = list.firstOrNull { it.id == pcId }
                if (d != null && !d.online && d.wakeState == WakeState.Waking) list.update(pcId) { it.copy(wakeState = WakeState.TimedOut) } else list
            }
        }
    }

    override suspend fun pair(link: String) {
        started.join()
        val n = node ?: throw IllegalStateException("the core isn't running")
        n.pairingJoin(link.trim())
    }

    override suspend fun unpair(pcId: String) {
        started.join()
        node?.unpair(pcId)
        _devices.update { list -> list.filterNot { it.id == pcId } }
    }

    // ---- The sink ----

    private inner class Sink(private val pcId: String, private val onAccess: (RemoteAccess) -> Unit) : RemoteSink {
        private val moveLock = Any()
        private var pendingDx = 0f
        private var pendingDy = 0f
        private var moveQueued = false

        /** Coalesces 120 Hz touch samples: one datagram per frame with the sum of what came in. */
        override fun move(dx: Float, dy: Float) {
            val queue = synchronized(moveLock) {
                pendingDx += dx
                pendingDy += dy
                if (!moveQueued) { moveQueued = true; true } else false
            }
            if (!queue) return
            scope.launch(Dispatchers.IO) {
                started.join()
                val (x, y) = synchronized(moveLock) {
                    val p = pendingDx to pendingDy
                    pendingDx = 0f
                    pendingDy = 0f
                    moveQueued = false
                    p
                }
                if (x != 0f || y != 0f) move(pcId, x, y, onAccess)
            }
        }

        override fun scroll(dx: Float, dy: Float) = enqueue { it.remoteScroll(pcId, dx, dy, true); dev.phoneinput.DebugLog.log("scroll ok") }
        override fun button(button: String, action: String) = enqueue { it.remoteButton(pcId, button, action); dev.phoneinput.DebugLog.log("button $button $action ok") }
        override fun text(text: String) = enqueue { it.remoteText(pcId, text); dev.phoneinput.DebugLog.log("text ${text.length} chars ok") }
        override fun key(key: String, mods: List<String>) = enqueue { it.remoteKey(pcId, key, mods); dev.phoneinput.DebugLog.log("key $key $mods ok") }
        override fun gesture(name: String) = enqueue { it.remoteGesture(pcId, name); dev.phoneinput.DebugLog.log("gesture $name ok") }

        private fun enqueue(block: suspend (NectarlinkNode) -> Unit) {
            outbound.trySend(block)
        }
    }

    private fun NectarlinkException.toAccess(): RemoteAccess = when (this) {
        is NectarlinkException.Denied -> RemoteAccess.Denied
        is NectarlinkException.Unsupported -> RemoteAccess.Unsupported
        else -> RemoteAccess.Offline
    }
}

/** How long after the core is ready a PC may still be "connecting" rather than "away". */
const val SETTLING_MS = 6_000L

private val deviceOrder: Comparator<PcDevice> = compareByDescending<PcDevice> { it.online }.thenBy { it.pairedAt }

private fun List<PcDevice>.update(id: String, change: (PcDevice) -> PcDevice): List<PcDevice> =
    updateOrAdd(id, null, change)

/** Applies [change] to the device [id]; when it isn't listed yet, [create] makes it (events can precede the list). */
private fun List<PcDevice>.updateOrAdd(id: String, create: (() -> PcDevice)?, change: (PcDevice) -> PcDevice): List<PcDevice> {
    val i = indexOfFirst { it.id == id }
    return if (i < 0) {
        if (create == null) this else this + create().let(change)
    } else {
        toMutableList().also { it[i] = change(it[i]) }
    }
}

private fun List<app.nectarlink.core.Feature>.has(id: String) = any { it.id == id && it.status is FeatureStatus.Available }

/** Available, or usable in a limited form: the PC still takes what it takes. */
private fun List<app.nectarlink.core.Feature>.usable(id: String) = any {
    it.id == id && (it.status is FeatureStatus.Available || it.status is FeatureStatus.Partial)
}

private fun Link.toPcLink(): PcLink = when (this) {
    is Link.Offline -> PcLink.Offline(lastSeen)
    Link.Connecting -> PcLink.Connecting
    is Link.Online -> PcLink.Online(rttMs, relayed, usb, bluetooth)
}

private fun PcDevice.withLink(link: Link): PcDevice {
    val next = link.toPcLink()
    return copy(link = next, wakeState = if (next is PcLink.Online) WakeState.Idle else wakeState)
}

private fun PairedDevice.toPcDevice() = PcDevice(
    id = id,
    name = info.name,
    os = info.os,
    model = info.model,
    pairedAt = pairedAt,
    link = link.toPcLink(),
    canWake = canWake,
)
