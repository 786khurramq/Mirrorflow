package com.mirrorflow.sender

import android.util.Log
import com.mirrorflow.protocol.Auth
import com.mirrorflow.protocol.Bye
import com.mirrorflow.protocol.CastStatus
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.protocol.Frame
import com.mirrorflow.protocol.FrameReader
import com.mirrorflow.protocol.FrameWriter
import com.mirrorflow.protocol.Hello
import com.mirrorflow.protocol.Msg
import com.mirrorflow.protocol.Pending
import com.mirrorflow.protocol.PinningTrustManager
import com.mirrorflow.protocol.ReceiverStats
import com.mirrorflow.protocol.Reject
import com.mirrorflow.protocol.RequestKeyframe
import com.mirrorflow.protocol.Tls
import com.mirrorflow.protocol.Welcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.EOFException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

data class Target(
    val name: String,
    val host: String,
    val port: Int,
    val fingerprint: String?,          // null = unknown (manual IP), learned by probing
    val qrSession: String? = null,
    val qrToken: String? = null,
)

sealed class ConnState {
    data object Connecting : ConnState()
    data class AwaitingApproval(val timeoutSec: Int) : ConnState()
    data class Connected(val welcome: Welcome) : ConnState()
    data class Reconnecting(val attempt: Int) : ConnState()
    data class Failed(val message: String, val code: String = "") : ConnState()
    data object Closed : ConnState()
}

/**
 * One authenticated TLS connection to a receiver. Owns a send queue so a slow network never blocks the encoder:
 * when the queue grows beyond ~300 ms of video, queued delta frames are dropped and the stream resumes at the
 * next key frame (which is requested immediately).
 */
class ReceiverConnection(private val hub: SenderHub, val target: Target, val purpose: String) {
    private val _state = MutableStateFlow<ConnState>(ConnState.Connecting)
    val state = _state.asStateFlow()
    private val _rx = MutableStateFlow<ReceiverStats?>(null)
    val receiverStats = _rx.asStateFlow()
    private val _cast = MutableStateFlow<CastStatus?>(null)
    val castStatus = _cast.asStateFlow()
    private val _rtt = MutableStateFlow(0)
    val rttMs = _rtt.asStateFlow()

    val key get() = target.fingerprint ?: "${target.host}:${target.port}"
    @Volatile var fingerprint: String? = target.fingerprint; private set
    @Volatile var welcome: Welcome? = null; private set
    @Volatile var mirrorEnabled = purpose == "mirror"
    @Volatile var localAddress: String? = null; private set

    private var socket: SSLSocket? = null
    private var writer: FrameWriter? = null
    private val queue = LinkedBlockingDeque<Frame>()
    @Volatile private var queuedVideoBytes = 0L
    @Volatile private var waitingForKey = false
    @Volatile private var userClosed = false
    @Volatile var congestionEvents = 0; private set
    @Volatile var sentVideoBytes = 0L; private set
    private var resumeToken: String? = null
    private var pin: String? = null

    fun connect(pin: String? = null) {
        this.pin = pin
        thread(name = "mf-conn-${target.host}", isDaemon = true) { runLoop() }
    }

    private fun runLoop() {
        var attempt = 0
        while (!userClosed) {
            val result = runCatching { session(first = attempt == 0) }
            if (userClosed) break
            val err = result.exceptionOrNull()
            val wasConnected = welcome != null
            if (err is FatalReject || !wasConnected) {
                // Pairing failures are reported, not retried.
                if (_state.value !is ConnState.Failed) _state.value = ConnState.Failed(describe(err), (err as? FatalReject)?.code ?: "network")
                break
            }
            // Dropped mid-session: retry with the resume token (no new approval needed).
            attempt++
            if (attempt > 6) { _state.value = ConnState.Failed("Lost connection to ${target.name}. ${describe(err)}"); break }
            _state.value = ConnState.Reconnecting(attempt)
            hub.log("Reconnecting to ${target.name} (attempt $attempt): ${err?.message}")
            Thread.sleep(minOf(8000L, 500L shl attempt))
        }
        if (userClosed) _state.value = ConnState.Closed
        hub.onConnectionEnded(this)
    }

    private class FatalReject(msg: String, val code: String) : Exception(msg)

    private fun session(first: Boolean) {
        val trust = PinningTrustManager(fingerprint)
        val s = try { Tls.connect(target.host, target.port, trust) } catch (e: SSLHandshakeException) {
            if (e.cause is CertificateException || e.message?.contains("identity changed") == true)
                throw FatalReject("${target.name}'s security identity has changed. If the TV was reset, forget it and pair again.", "identity")
            throw e
        }
        socket = s
        fingerprint = trust.seenFingerprint
        localAddress = s.localAddress?.hostAddress
        val w = FrameWriter(s.outputStream); writer = w
        val r = FrameReader(s.inputStream)
        val prefs = hub.settings.current
        val known = hub.settings.known(fingerprint)
        val auth = when {
            !first && resumeToken != null -> Auth("resume", resumeToken = resumeToken)
            target.qrToken != null && first -> Auth("qr", session = target.qrSession, token = target.qrToken)
            known?.deviceToken != null && pin == null -> Auth("trusted", deviceToken = known.deviceToken)
            pin != null -> Auth("pin", pin = pin)
            else -> throw FatalReject("Enter the PIN shown on the TV.", "need_pin")
        }
        w.send(Hello(deviceId = prefs.deviceId, deviceName = prefs.deviceName, platform = "android", purpose = purpose, auth = auth))
        s.soTimeout = 45_000
        while (true) {
            val msg = (r.read() as? Frame.Control)?.message ?: continue
            when (msg) {
                is Pending -> _state.value = ConnState.AwaitingApproval(msg.timeoutSec)
                is Reject -> {
                    if (msg.code == "revoked") fingerprint?.let { hub.settings.dropToken(it) }
                    _state.value = ConnState.Failed(msg.reason, msg.code)
                    throw FatalReject(msg.reason, msg.code)
                }
                is Welcome -> { onWelcome(msg); break }
                else -> Unit
            }
        }
        s.soTimeout = 20_000
        val writerThread = thread(name = "mf-send", isDaemon = true) { sendLoop(w) }
        try {
            while (true) {
                when (val f = r.read()) {
                    is Frame.Control -> onMessage(f.message)
                    is Frame.Pong -> _rtt.value = ((System.nanoTime() - f.timeNanos) / 1_000_000).toInt()
                    is Frame.Ping -> enqueueControl(Frame.Pong(f.timeNanos))
                    else -> Unit
                }
            }
        } finally {
            runCatching { s.close() }
            writerThread.interrupt()
            queue.clear(); queuedVideoBytes = 0
        }
    }

    private fun onWelcome(msg: Welcome) {
        val firstWelcome = welcome == null
        welcome = msg
        resumeToken = msg.resumeToken
        pin = null
        fingerprint?.let { fp ->
            hub.settings.remember(KnownReceiver(fp, msg.receiverName, target.host, target.port, msg.portalPort, msg.deviceToken, System.currentTimeMillis()))
        }
        _state.value = ConnState.Connected(msg)
        hub.log("Connected to ${msg.receiverName} (${if (firstWelcome) "new session" else "resumed"})")
        hub.onConnectionReady(this, resumed = !firstWelcome)
    }

    private fun onMessage(msg: Msg) {
        when (msg) {
            RequestKeyframe -> hub.requestKeyframe()
            is ReceiverStats -> _rx.value = msg
            is CastStatus -> _cast.value = msg
            is Bye -> { hub.log("${target.name}: ${msg.reason}"); userClosed = true; _state.value = ConnState.Failed(msg.reason, "bye"); runCatching { socket?.close() } }
            else -> Unit
        }
    }

    private fun sendLoop(w: FrameWriter) {
        var lastPing = 0L
        try {
            while (!Thread.currentThread().isInterrupted) {
                val f = queue.pollFirst(500, TimeUnit.MILLISECONDS)
                val now = System.nanoTime()
                if (now - lastPing > 2_000_000_000L) { w.write(Frame.Ping(now)); lastPing = now }
                if (f == null) continue
                if (f is Frame.VideoFrame) { synchronized(queue) { queuedVideoBytes -= f.data.size }; sentVideoBytes += f.data.size }
                w.write(f)
            }
        } catch (_: InterruptedException) {
        } catch (e: Exception) {
            runCatching { socket?.close() }
        }
    }

    fun send(msg: Msg) = enqueueControl(Frame.Control(msg))

    private fun enqueueControl(f: Frame) { if (_state.value is ConnState.Connected) queue.addFirst(f) }

    /** Called from the encoder thread. Returns false if congestion forced a drop. */
    fun sendVideo(f: Frame.VideoFrame, bitrate: Int): Boolean {
        if (_state.value !is ConnState.Connected || !mirrorEnabled) return true
        synchronized(queue) {
            if (waitingForKey && !f.keyFrame) return true
            val limit = maxOf(200_000L, bitrate / 8L * 300 / 1000) // ~300 ms of video
            if (queuedVideoBytes + f.data.size > limit && !f.keyFrame) {
                // Congested: drop every queued delta frame and wait for a fresh key frame.
                val it = queue.iterator()
                while (it.hasNext()) { val q = it.next(); if (q is Frame.VideoFrame) { queuedVideoBytes -= q.data.size; it.remove() } }
                waitingForKey = true
                congestionEvents++
                return false
            }
            waitingForKey = false
            queuedVideoBytes += f.data.size
            queue.addLast(f)
        }
        return true
    }

    /** Config, audio and other ordered stream frames. */
    fun sendStream(f: Frame) {
        if (_state.value !is ConnState.Connected || !mirrorEnabled) return
        if (f is Frame.AudioFrame && queue.size > 200) return
        queue.addLast(f)
    }

    fun close() {
        userClosed = true
        runCatching { writer?.send(Bye("Disconnected by phone")) }
        runCatching { socket?.close() }
        _state.value = ConnState.Closed
    }

    private fun describe(e: Throwable?): String = when (e) {
        null -> "Connection closed."
        is FatalReject -> e.message ?: "Rejected"
        is ConnectException -> "Couldn't reach ${target.host}:${target.port}. Make sure MirrorFlow Receiver is open on the TV and both devices are on the same network (no guest Wi-Fi or VPN)."
        is NoRouteToHostException, is UnknownHostException -> "No route to ${target.host}. The TV may be on a different network or subnet."
        is SocketTimeoutException -> "${target.name} stopped responding. Weak Wi-Fi, a firewall or client isolation on the router can cause this."
        is EOFException -> "${target.name} closed the connection."
        is SSLHandshakeException -> "Secure connection failed: ${e.message}"
        else -> e.message ?: e.javaClass.simpleName
    }.also { Log.w(TAG, "connection: $it", e) }

    companion object {
        /** Connects only far enough to read the receiver's certificate fingerprint (for manual IP pairing). */
        fun probeFingerprint(host: String, port: Int): Result<String> = runCatching {
            val trust = PinningTrustManager(null)
            Tls.connect(host, port, trust, 4000).close()
            trust.seenFingerprint ?: error("No certificate")
        }

        fun shortCode(fp: String?) = fp?.let { Fingerprints.shortCode(it) } ?: "—"
    }
}
