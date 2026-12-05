package com.mirrorflow.receiver

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.protocol.PairingCredentials
import com.mirrorflow.protocol.PairingInfo
import com.mirrorflow.protocol.Tokens
import com.mirrorflow.protocol.Wire
import com.mirrorflow.receiver.ui.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** What the TV is currently showing. */
sealed class Mode {
    data object Home : Mode()
    data class Mirroring(val deviceName: String, val platform: String) : Mode()
    data class Casting(val deviceName: String) : Mode()
    /** Optional AirPlay receiver mode (airplay build flavour). */
    data class AirPlay(val audioOnly: Boolean) : Mode()
}

/** An AirPlay device started while a MirrorFlow session is on screen; the TV user picks which one to keep. */
data class SessionSwitchRequest(val id: String, val audioOnly: Boolean)

data class NetState(
    val connected: Boolean = false,
    val transport: String = "None",   // Wi-Fi | Ethernet | None
    val ipv4: String? = null,
    val vpn: Boolean = false,
)

data class PairingView(val uri: String, val pin: String, val securityCode: String, val expiresAt: Long, val host: String?, val lockedUntil: Long)

/** Whether the browser portal is verified to be serving on the TV's LAN address. */
sealed class PortalStatus {
    data object Checking : PortalStatus()
    data class Ready(val url: String) : PortalStatus()
    data class Unavailable(val reason: String) : PortalStatus()
}

enum class Decision { AllowOnce, AlwaysAllow, Deny, Timeout }

data class ApprovalRequest(
    val id: String,
    val deviceName: String,
    val platform: String,
    val purpose: String,
    val address: String,
    val viaPortal: Boolean,
    val replacesActive: Boolean,
    internal val future: CompletableFuture<Decision> = CompletableFuture(),
)

data class MirrorStats(
    val fps: Float = 0f, val kbps: Int = 0, val decodeMs: Float = 0f, val dropped: Int = 0,
    val width: Int = 0, val height: Int = 0, val rotation: Int = 0, val decoder: String = "", val rttMs: Int = 0,
    val audio: Boolean = false,
)

/**
 * Central receiver state shared by the foreground service (networking) and the activity (UI).
 */
class ReceiverHub(val context: Context) {
    val settings = ReceiverSettings(context)
    val identity = Identity(context).apply { load(settings.current.receiverName) }
    val history = History(context)
    val files = ReceivedFiles(context)
    val credentials = PairingCredentials()

    private val _mode = MutableStateFlow<Mode>(Mode.Home)
    val mode = _mode.asStateFlow()
    private val _net = MutableStateFlow(NetState())
    val net = _net.asStateFlow()
    private val _pairing = MutableStateFlow<PairingView?>(null)
    val pairing = _pairing.asStateFlow()
    private val _approval = MutableStateFlow<ApprovalRequest?>(null)
    val approval = _approval.asStateFlow()
    private val _stats = MutableStateFlow(MirrorStats())
    val stats: StateFlow<MirrorStats> = _stats
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log = _log.asStateFlow()
    private val _portalStatus = MutableStateFlow<PortalStatus>(PortalStatus.Checking)
    val portalStatus = _portalStatus.asStateFlow()
    @Volatile var portalStartError: String? = null
    /** The Wi-Fi/Ethernet network the QR address belongs to (not the VPN). */
    @Volatile private var lanNetwork: Network? = null
    private val _switch = MutableStateFlow<SessionSwitchRequest?>(null)
    val switchRequest = _switch.asStateFlow()
    private val _serverError = MutableStateFlow<String?>(null)
    val serverError = _serverError.asStateFlow()

    @Volatile var activityVisible = false
    @Volatile var controlPort = Wire.DEFAULT_CONTROL_PORT
    @Volatile var portalPort = Wire.DEFAULT_PORTAL_PORT

    val video = VideoPipeline(this)
    val audio = AudioPipeline(this)
    val cast = CastController(this)

    private val sessions = ConcurrentHashMap.newKeySet<ClientSession>()
    @Volatile var mirrorOwner: ClientSession? = null; private set
    @Volatile var castOwner: ClientSession? = null; private set

    /** Short-lived reconnect tokens: deviceId -> (token, expiresAt ms). */
    private val resumeTokens = ConcurrentHashMap<String, Pair<String, Long>>()

    init {
        credentials.addListener { refreshPairing() }
    }

    // ---- logging -------------------------------------------------------------------------------

    fun log(msg: String) {
        Log.i(TAG, msg)
        val line = "%tT  %s".format(System.currentTimeMillis(), msg)
        _log.value = (listOf(line) + _log.value).take(200)
    }

    fun setServerError(msg: String?) { _serverError.value = msg; msg?.let { log("ERROR: $it") } }

    // ---- network + pairing view ----------------------------------------------------------------

    fun refreshNetwork() {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var best = NetState()
        var vpn = false
        for (n: Network in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) { vpn = true; continue }
            val lp: LinkProperties = cm.getLinkProperties(n) ?: continue
            val ip = lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress ?: continue
            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                else -> continue
            }
            // Prefer Ethernet over Wi-Fi when both are up.
            if (best.ipv4 == null || transport == "Ethernet") { best = NetState(true, transport, ip, false); lanNetwork = n }
        }
        _net.value = best.copy(vpn = vpn)
        refreshPairing()
    }

    fun refreshPairing() {
        val snap = credentials.snapshot()
        val host = _net.value.ipv4
        // The QR is a browser link only when the portal is verified to be serving on this address and turned on.
        // Otherwise it is an app-only mirrorflow:// code, so a phone camera never opens a dead web page.
        val s = settings.current
        val browser = _portalStatus.value is PortalStatus.Ready && s.portalEnabled && !s.privacyMode
        val uri = host?.let {
            PairingInfo(s.receiverName, it, controlPort, portalPort, snap.sessionId, snap.token, identity.fingerprint, snap.expiresAt).toUri(browser)
        } ?: ""
        _pairing.value = PairingView(uri, snap.pin, Fingerprints.shortCode(identity.fingerprint), snap.expiresAt, host, snap.lockedUntil)
    }

    /**
     * Verifies the portal by requesting /healthz on the TV's own LAN address (not localhost): proves the server
     * is running and listening on the address the QR code advertises. Runs off the main thread.
     */
    fun checkPortal() {
        val p = portal
        val ip = _net.value.ipv4
        when {
            p == null -> { _portalStatus.value = PortalStatus.Unavailable(portalStartError ?: "The browser portal could not start."); refreshPairing(); return }
            ip == null -> { _portalStatus.value = PortalStatus.Unavailable("Not connected to a network."); refreshPairing(); return }
        }
        _portalStatus.value = PortalStatus.Checking
        val port = portalPort
        Thread {
            fun probe(url: String, network: Network?) = runCatching {
                // A VPN on the TV (e.g. VPN GB) would route this check into the tunnel; bind it to the LAN network.
                val u = java.net.URL(url)
                val c = (network?.openConnection(u) ?: u.openConnection()) as java.net.HttpURLConnection
                c.connectTimeout = 2500; c.readTimeout = 2500; c.useCaches = false
                try { c.responseCode == 200 && c.inputStream.bufferedReader().readText().trim() == PortalServer.HEALTH } finally { c.disconnect() }
            }
            val lan = probe("http://$ip:$port/healthz", lanNetwork)
            // If the VPN forbids even that, loopback still proves the portal is running.
            val running = lan.getOrDefault(false) || probe("http://127.0.0.1:$port/healthz", null).getOrDefault(false)
            if (_net.value.ipv4 != ip) return@Thread // network changed meanwhile; a newer check is running
            if (!lan.getOrDefault(false) && running) log("Portal running; LAN self-check blocked (${lan.exceptionOrNull()?.javaClass?.simpleName}), likely the VPN")
            _portalStatus.value = if (running) PortalStatus.Ready("http://$ip:$port")
            else PortalStatus.Unavailable("not answering at $ip:$port")
            log("Browser portal: ${_portalStatus.value}")
            refreshPairing()
        }.apply { isDaemon = true }.start()
    }

    // ---- approvals -----------------------------------------------------------------------------

    /** Blocks the calling (network) thread until the TV user decides, or 30 s pass. */
    fun requestApproval(deviceName: String, platform: String, purpose: String, address: String, viaPortal: Boolean): Decision {
        val req = synchronized(this) {
            if (_approval.value != null) return Decision.Deny // one prompt at a time
            ApprovalRequest(Tokens.random(6), deviceName, platform, purpose, address, viaPortal,
                replacesActive = _mode.value != Mode.Home).also { _approval.value = it }
        }
        bringToFront()
        return try {
            req.future.get(APPROVAL_TIMEOUT_SEC.toLong(), TimeUnit.SECONDS)
        } catch (_: Exception) {
            Decision.Timeout
        } finally {
            synchronized(this) { if (_approval.value?.id == req.id) _approval.value = null }
        }
    }

    fun decide(id: String, decision: Decision) {
        val req = _approval.value ?: return
        if (req.id == id) req.future.complete(decision)
    }

    /** Brings the TV UI forward if the app is backgrounded (needs "display over other apps" on Android 10+). */
    fun bringToFront() {
        if (activityVisible) return
        val canStart = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)
        if (!canStart) { log("Incoming request while in background; open MirrorFlow on the TV to respond"); return }
        runCatching {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }.onFailure { log("Could not open the receiver UI: ${it.message}") }
    }

    // ---- resume tokens -------------------------------------------------------------------------

    fun issueResumeToken(deviceId: String): String {
        // Reuse a still-valid token so the app and its broadcast extension can share it.
        resumeTokens[deviceId]?.let { (t, exp) ->
            if (System.currentTimeMillis() < exp || sessions.any { it.deviceId == deviceId }) {
                resumeTokens[deviceId] = t to System.currentTimeMillis() + RESUME_TTL_MS
                return t
            }
        }
        val t = Tokens.random(18)
        resumeTokens[deviceId] = t to System.currentTimeMillis() + RESUME_TTL_MS
        return t
    }

    fun checkResumeToken(deviceId: String, token: String?): Boolean {
        val (t, exp) = resumeTokens[deviceId] ?: return false
        // Valid while the device still has a live session (e.g. the iOS app is connected and its broadcast
        // extension opens a second connection) or within 10 minutes of its last disconnect.
        val live = sessions.any { it.deviceId == deviceId }
        return (live || System.currentTimeMillis() < exp) && Tokens.constantTimeEquals(t, token)
    }

    private fun extendResume(deviceId: String) {
        resumeTokens.computeIfPresent(deviceId) { _, (t, _) -> t to System.currentTimeMillis() + RESUME_TTL_MS }
    }

    fun revokeResumeTokens() = resumeTokens.clear()

    // ---- sessions ------------------------------------------------------------------------------

    fun attach(s: ClientSession) { sessions += s }

    fun detach(s: ClientSession) {
        sessions -= s
        extendResume(s.deviceId)
        portal?.revokeForSession(s.sessionId)
        if (mirrorOwner === s) stopMirroring()
        if (castOwner === s) castOwner = null
        log("${s.deviceName} disconnected")
    }

    fun sessionCount() = sessions.size

    fun startMirroring(s: ClientSession) {
        endAirPlayIfActive()
        val previous = mirrorOwner
        if (previous != null && previous !== s) previous.close("Another device started mirroring")
        cast.stopFromNetwork()
        mirrorOwner = s
        _stats.value = MirrorStats()
        _mode.value = Mode.Mirroring(s.deviceName, s.platform)
        log("Mirroring from ${s.deviceName}")
        bringToFront()
    }

    fun stopMirroring() {
        mirrorOwner = null
        video.reset()
        audio.reset()
        if (_mode.value is Mode.Mirroring) _mode.value = Mode.Home
    }

    fun claimCast(s: ClientSession?, name: String) {
        endAirPlayIfActive()
        if (mirrorOwner != null) { mirrorOwner?.close("Media cast started"); stopMirroring() }
        castOwner = s
        _mode.value = Mode.Casting(name)
        bringToFront()
    }

    fun castEnded() { if (_mode.value is Mode.Casting) _mode.value = Mode.Home }

    fun updateStats(block: (MirrorStats) -> MirrorStats) { _stats.value = block(_stats.value) }

    /** Called from the TV UI: disconnect whoever is mirroring or casting. */
    fun disconnectActive() {
        endAirPlayIfActive()
        mirrorOwner?.close("Disconnected on TV")
        stopMirroring()
        cast.stop()
    }

    fun disconnectAll() {
        sessions.toList().forEach { it.close("Receiver stopped") }
        stopMirroring()
        cast.stop()
    }

    var portal: PortalServer? = null

    // ---- optional AirPlay mode ------------------------------------------------------------------

    /** Called by the AirPlay extension (any thread) when an Apple device starts or stops showing content. */
    fun onAirPlaySession(active: Boolean, audioOnly: Boolean) {
        if (!active) {
            _switch.value = null
            if (_mode.value is Mode.AirPlay) _mode.value = Mode.Home
            log("AirPlay session ended")
            return
        }
        val current = _mode.value
        if (current is Mode.Mirroring || current is Mode.Casting) {
            // Two sessions can't share the screen: ask, and keep the current one if nobody answers.
            val req = SessionSwitchRequest(Tokens.random(6), audioOnly)
            _switch.value = req
            bringToFront()
            log("AirPlay request while a MirrorFlow session is active")
            Thread {
                Thread.sleep(ReceiverHub.APPROVAL_TIMEOUT_SEC * 1000L)
                if (_switch.value?.id == req.id) resolveSwitch(req.id, switchToAirPlay = false)
            }.apply { isDaemon = true }.start()
        } else {
            _mode.value = Mode.AirPlay(audioOnly)
            log(if (audioOnly) "AirPlay audio started" else "AirPlay screen mirroring started")
            bringToFront()
        }
    }

    fun resolveSwitch(id: String, switchToAirPlay: Boolean) {
        val req = _switch.value?.takeIf { it.id == id } ?: return
        _switch.value = null
        if (switchToAirPlay) {
            mirrorOwner?.close("The TV switched to AirPlay")
            stopMirroring()
            castOwner?.close("The TV switched to AirPlay")
            cast.stopFromNetwork()
            _mode.value = Mode.AirPlay(req.audioOnly)
            log("Switched to AirPlay")
        } else {
            com.mirrorflow.receiver.ext.ReceiverExtensions.airPlay?.restart() // disconnects the Apple device
            log("Kept the MirrorFlow session; AirPlay device disconnected")
        }
    }

    /** A MirrorFlow session is taking over the screen: disconnect the Apple device, if any. */
    private fun endAirPlayIfActive() {
        if (_mode.value is Mode.AirPlay) {
            com.mirrorflow.receiver.ext.ReceiverExtensions.airPlay?.restart()
            _mode.value = Mode.Home
        }
    }

    companion object {
        const val APPROVAL_TIMEOUT_SEC = 30
        const val RESUME_TTL_MS = 10 * 60_000L
    }
}
