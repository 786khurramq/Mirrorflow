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
}

data class NetState(
    val connected: Boolean = false,
    val transport: String = "None",   // Wi-Fi | Ethernet | None
    val ipv4: String? = null,
    val vpn: Boolean = false,
)

data class PairingView(val uri: String, val pin: String, val securityCode: String, val expiresAt: Long, val host: String?, val lockedUntil: Long)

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
            if (best.ipv4 == null || transport == "Ethernet") best = NetState(true, transport, ip, false)
        }
        _net.value = best.copy(vpn = vpn)
        refreshPairing()
    }

    fun refreshPairing() {
        val snap = credentials.snapshot()
        val host = _net.value.ipv4
        val uri = host?.let {
            PairingInfo(settings.current.receiverName, it, controlPort, portalPort, snap.sessionId, snap.token, identity.fingerprint, snap.expiresAt).toUri()
        } ?: ""
        _pairing.value = PairingView(uri, snap.pin, Fingerprints.shortCode(identity.fingerprint), snap.expiresAt, host, snap.lockedUntil)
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
        if (mirrorOwner != null) { mirrorOwner?.close("Media cast started"); stopMirroring() }
        castOwner = s
        _mode.value = Mode.Casting(name)
        bringToFront()
    }

    fun castEnded() { if (_mode.value is Mode.Casting) _mode.value = Mode.Home }

    fun updateStats(block: (MirrorStats) -> MirrorStats) { _stats.value = block(_stats.value) }

    /** Called from the TV UI: disconnect whoever is mirroring or casting. */
    fun disconnectActive() {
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

    companion object {
        const val APPROVAL_TIMEOUT_SEC = 30
        const val RESUME_TTL_MS = 10 * 60_000L
    }
}
