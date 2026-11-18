package com.mirrorflow.sender

import android.app.Application
import android.content.Context
import android.util.Log
import com.mirrorflow.protocol.Frame
import com.mirrorflow.protocol.MirrorStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class SenderApp : Application() {
    val hub by lazy { SenderHub(this) }
}

val Context.hub: SenderHub get() = (applicationContext as SenderApp).hub

data class MirrorInfo(
    val active: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
    val fps: Int = 0,
    val outFps: Float = 0f,
    val bitrate: Int = 0,
    val targetBitrate: Int = 0,
    val encoder: String = "",
    val codec: String = "H.264",
    val audio: String = "Off",
    val congestion: Int = 0,
    val error: String? = null,
)

/** App-wide state: settings, discovery, receiver connections and the mirroring session. */
class SenderHub(val context: Context) {
    val settings = SenderSettings(context)
    val discovery = Discovery(context)
    val castServer = CastServer(this)

    private val _connections = MutableStateFlow<List<ReceiverConnection>>(emptyList())
    val connections = _connections.asStateFlow()
    private val _primary = MutableStateFlow<ReceiverConnection?>(null)
    /** Receiver used for Media Cast and File Share. */
    val primary = _primary.asStateFlow()
    private val _mirror = MutableStateFlow(MirrorInfo())
    val mirror = _mirror.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log = _log.asStateFlow()

    /** Hand-off between screens: the receiver the user picked (from QR, Nearby or manual entry). */
    @Volatile var pendingTarget: Target? = null

    // Set by MirrorService while it runs.
    @Volatile var encoderControl: EncoderControl? = null
    @Volatile var lastVideoConfig: Frame.VideoConfig? = null
    @Volatile var lastAudioConfig: Frame.AudioConfig? = null
    @Volatile var lastMirrorStart: MirrorStart? = null

    interface EncoderControl {
        fun requestKeyframe()
        val bitrate: Int
    }

    fun log(msg: String) {
        Log.i(TAG, msg)
        _log.value = (listOf("%tT  %s".format(System.currentTimeMillis(), msg)) + _log.value).take(150)
    }

    // ---- connections ---------------------------------------------------------------------------

    fun connect(target: Target, purpose: String, pin: String? = null): ReceiverConnection {
        existing(target)?.let { if (it.state.value is ConnState.Connected) return it; disconnect(it) }
        val c = ReceiverConnection(this, target, purpose)
        _connections.value = _connections.value + c
        c.connect(pin)
        return c
    }

    fun existing(t: Target) = _connections.value.firstOrNull {
        (t.fingerprint != null && it.fingerprint == t.fingerprint) || (it.target.host == t.host && it.target.port == t.port)
    }

    fun select(c: ReceiverConnection) { _primary.value = c }

    fun disconnect(c: ReceiverConnection) {
        c.close()
        remove(c)
    }

    fun disconnectAll() = _connections.value.forEach { disconnect(it) }

    private fun remove(c: ReceiverConnection) {
        _connections.value = _connections.value - c
        if (_primary.value === c) _primary.value = connected().firstOrNull()
        if (connected().none { it.mirrorEnabled } && _mirror.value.active) MirrorService.stop(context)
    }

    fun connected() = _connections.value.filter { it.state.value is ConnState.Connected }

    fun onConnectionReady(c: ReceiverConnection, resumed: Boolean) {
        if (_primary.value == null || _primary.value?.state?.value !is ConnState.Connected) _primary.value = c
        // Joining (or re-joining) an active mirror session: send the stream header, then a key frame.
        val start = lastMirrorStart
        if (_mirror.value.active && start != null && c.mirrorEnabled) {
            c.send(start)
            lastVideoConfig?.let { c.sendStream(it) }
            lastAudioConfig?.let { c.sendStream(it) }
            requestKeyframe()
        }
        if (resumed && castServer.isCastingTo(c)) castServer.resend(c)
    }

    fun onConnectionEnded(c: ReceiverConnection) {
        // Keep failed connections visible (with their error) until the user dismisses them; drop closed ones.
        if (c.state.value is ConnState.Closed) remove(c)
        else if (_primary.value === c) _primary.value = connected().firstOrNull { it !== c }
        if (_mirror.value.active && connected().none { it.mirrorEnabled }) MirrorService.stop(context)
    }

    fun dismiss(c: ReceiverConnection) { c.close(); remove(c) }

    // ---- mirroring fan-out ---------------------------------------------------------------------

    fun requestKeyframe() = encoderControl?.requestKeyframe()

    fun broadcastMirrorStart(m: MirrorStart) {
        lastMirrorStart = m
        connected().filter { it.mirrorEnabled }.forEach { it.send(m) }
    }

    fun broadcastVideoConfig(f: Frame.VideoConfig) { lastVideoConfig = f; connected().forEach { it.sendStream(f) } }
    fun broadcastAudioConfig(f: Frame.AudioConfig) { lastAudioConfig = f; connected().forEach { it.sendStream(f) } }
    fun broadcastAudio(f: Frame.AudioFrame) = connected().forEach { it.sendStream(f) }

    /** Returns false if any receiver was congested (the encoder then lowers its bitrate and sends a key frame). */
    fun broadcastVideo(f: Frame.VideoFrame, bitrate: Int): Boolean {
        var ok = true
        for (c in _connections.value) if (!c.sendVideo(f, bitrate)) ok = false
        return ok
    }

    fun worstRtt(): Int = connected().filter { it.mirrorEnabled }.maxOfOrNull { it.rttMs.value } ?: 0

    fun setMirror(block: (MirrorInfo) -> MirrorInfo) { _mirror.value = block(_mirror.value) }

    fun onMirrorStopped() {
        lastMirrorStart = null; lastVideoConfig = null; lastAudioConfig = null; encoderControl = null
        connected().forEach { it.send(com.mirrorflow.protocol.MirrorStop) }
    }
}
