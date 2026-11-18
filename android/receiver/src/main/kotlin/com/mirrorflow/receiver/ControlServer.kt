package com.mirrorflow.receiver

import com.mirrorflow.protocol.Bye
import com.mirrorflow.protocol.CastCommand
import com.mirrorflow.protocol.CastLoad
import com.mirrorflow.protocol.Frame
import com.mirrorflow.protocol.FrameReader
import com.mirrorflow.protocol.FrameWriter
import com.mirrorflow.protocol.Hello
import com.mirrorflow.protocol.MirrorStart
import com.mirrorflow.protocol.MirrorStop
import com.mirrorflow.protocol.Msg
import com.mirrorflow.protocol.PairingCredentials
import com.mirrorflow.protocol.Pending
import com.mirrorflow.protocol.Reject
import com.mirrorflow.protocol.Tls
import com.mirrorflow.protocol.Tokens
import com.mirrorflow.protocol.Welcome
import com.mirrorflow.protocol.Wire
import java.io.EOFException
import java.net.BindException
import java.net.SocketException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/** TLS server for pairing, control, mirroring and cast commands. */
class ControlServer(private val hub: ReceiverHub) {
    @Volatile private var server: SSLServerSocket? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        running = true
        val ss = try {
            Tls.serverSocket(hub.identity.keyStore, hub.identity.password, Wire.DEFAULT_CONTROL_PORT)
        } catch (e: BindException) {
            hub.log("Port ${Wire.DEFAULT_CONTROL_PORT} busy, using a random port")
            Tls.serverSocket(hub.identity.keyStore, hub.identity.password, 0)
        }
        server = ss
        hub.controlPort = ss.localPort
        hub.setServerError(null)
        hub.log("Listening on TLS port ${ss.localPort}")
        thread(name = "mf-accept", isDaemon = true) {
            while (running) {
                try {
                    val s = ss.accept() as SSLSocket
                    s.tcpNoDelay = true
                    s.sendBufferSize = 256 * 1024
                    ClientSession(hub, s).start()
                } catch (e: Exception) {
                    if (running) hub.log("Accept failed: ${e.message}")
                }
            }
        }
    }

    fun stop() {
        running = false
        runCatching { server?.close() }
        server = null
    }
}

class ClientSession(private val hub: ReceiverHub, private val socket: SSLSocket) {
    private lateinit var writer: FrameWriter
    val sessionId: String = Tokens.random(9)
    var deviceId = ""; private set
    var deviceName = "Unknown device"; private set
    var platform = ""; private set
    val address: String = socket.inetAddress?.hostAddress ?: "?"
    @Volatile private var closed = false

    fun start() = thread(name = "mf-session-$sessionId", isDaemon = true) { run() }

    fun send(msg: Msg) {
        if (closed) return
        try { writer.send(msg) } catch (e: Exception) { close(null) }
    }

    fun write(frame: Frame) {
        if (closed) return
        try { writer.write(frame) } catch (e: Exception) { close(null) }
    }

    fun close(reason: String?) {
        if (closed) return
        if (reason != null) runCatching { writer.send(Bye(reason)) }
        closed = true
        runCatching { socket.close() }
    }

    private fun reject(code: String, reason: String) {
        hub.log("Rejected $deviceName ($address): $reason")
        hub.history.record(deviceId.ifEmpty { address }, deviceName, platform, code)
        runCatching { writer.send(Reject(code, reason)) }
        closed = true
        runCatching { socket.close() }
    }

    private fun run() {
        var attached = false
        try {
            socket.soTimeout = 15_000
            socket.startHandshake()
            writer = FrameWriter(socket.outputStream)
            val reader = FrameReader(socket.inputStream)
            val hello = (reader.read() as? Frame.Control)?.message as? Hello
                ?: return reject("version", "Expected hello")
            deviceId = hello.deviceId.take(64)
            deviceName = hello.deviceName.take(60).ifBlank { "Unknown device" }
            platform = hello.platform.take(16)
            if (hello.v != Wire.PROTOCOL_VERSION) return reject("version", "Please update MirrorFlow (protocol ${hello.v} ≠ ${Wire.PROTOCOL_VERSION}).")

            val settings = hub.settings.current
            val auth = hello.auth
            var needsApproval = true
            when (auth.mode) {
                "qr" -> when (val r = hub.credentials.verifyQr(auth.session, auth.token)) {
                    is PairingCredentials.Result.Fail -> return reject(r.code, r.reason)
                    PairingCredentials.Result.Ok -> Unit
                }
                "pin" -> when (val r = hub.credentials.verifyPin(auth.pin)) {
                    is PairingCredentials.Result.Fail -> return reject(r.code, r.reason)
                    PairingCredentials.Result.Ok -> Unit
                }
                "trusted" -> {
                    if (!hub.history.isTrusted(deviceId, auth.deviceToken))
                        return reject("revoked", "This TV no longer trusts this device. Pair again with the QR code or PIN.")
                    needsApproval = settings.alwaysAsk
                }
                "resume" -> {
                    if (!hub.checkResumeToken(deviceId, auth.resumeToken))
                        return reject("expired", "Session expired. Reconnect from the MirrorFlow app.")
                    needsApproval = false
                }
                else -> return reject("version", "Unsupported authentication mode")
            }
            if (settings.privacyMode && auth.mode != "resume") needsApproval = true

            var decision = Decision.AllowOnce
            if (needsApproval) {
                writer.send(Pending(ReceiverHub.APPROVAL_TIMEOUT_SEC))
                socket.soTimeout = 0
                decision = hub.requestApproval(deviceName, platform, hello.purpose, address, viaPortal = false)
                when (decision) {
                    Decision.Deny -> return reject("denied", "The connection was declined on the TV.")
                    Decision.Timeout -> return reject("timeout", "Nobody accepted the connection on the TV within ${ReceiverHub.APPROVAL_TIMEOUT_SEC}s.")
                    else -> Unit
                }
            }
            val deviceToken = if (decision == Decision.AlwaysAllow) {
                hub.history.record(deviceId, deviceName, platform, "connected")
                hub.history.trust(deviceId)
            } else {
                hub.history.record(deviceId, deviceName, platform, "connected"); null
            }
            val maxShort = settings.maxShortSide
            writer.send(
                Welcome(
                    receiverName = settings.receiverName,
                    sessionId = sessionId,
                    deviceToken = deviceToken,
                    resumeToken = hub.issueResumeToken(deviceId),
                    portalToken = hub.portal?.issueToken(sessionId, deviceName) ?: "",
                    portalPort = if (settings.portalEnabled && !settings.privacyMode) hub.portalPort else 0,
                    maxWidth = maxShort * 16 / 9, maxHeight = maxShort,
                    maxFps = settings.maxFps,
                    maxBitrate = settings.maxBitrateMbps * 1_000_000,
                    hevc = Decoders.supportsHevc(),
                ),
            )
            hub.attach(this); attached = true
            hub.log("$deviceName connected (${auth.mode}, $address)")
            socket.soTimeout = 20_000 // senders ping every 2 s
            loop(reader)
        } catch (e: SocketTimeoutException) {
            hub.log("$deviceName timed out")
        } catch (e: EOFException) {
        } catch (e: SSLException) {
            if (!closed) hub.log("TLS error from $address: ${e.message}")
        } catch (e: SocketException) {
        } catch (e: Exception) {
            hub.log("Session error ($deviceName): ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            closed = true
            runCatching { socket.close() }
            if (attached) hub.detach(this)
        }
    }

    private fun loop(reader: FrameReader) {
        var lastBytes = 0L
        var lastTick = System.nanoTime()
        while (!closed) {
            val frame = reader.read()
            val isMirror = hub.mirrorOwner === this
            when (frame) {
                is Frame.Control -> handle(frame.message)
                is Frame.VideoConfig -> if (isMirror) hub.video.onConfig(frame)
                is Frame.VideoFrame -> if (isMirror) hub.video.onFrame(frame)
                is Frame.AudioConfig -> if (isMirror && hub.settings.current.audioEnabled) hub.audio.onConfig(frame)
                is Frame.AudioFrame -> if (isMirror && hub.settings.current.audioEnabled) hub.audio.onFrame(frame)
                is Frame.Ping -> write(Frame.Pong(frame.timeNanos))
                is Frame.Pong -> Unit
            }
            if (isMirror) {
                val now = System.nanoTime()
                if (now - lastTick > 1_000_000_000L) {
                    val kbps = ((reader.bytesRead - lastBytes) * 8 / ((now - lastTick) / 1e6)).toInt()
                    lastBytes = reader.bytesRead; lastTick = now
                    hub.video.reportStats(kbps)?.let { send(it) }
                }
            }
        }
    }

    private fun handle(msg: Msg) {
        when (msg) {
            is MirrorStart -> { hub.startMirroring(this); hub.updateStats { it.copy(audio = msg.audio) } }
            MirrorStop -> if (hub.mirrorOwner === this) hub.stopMirroring()
            is CastLoad -> { hub.claimCast(this, deviceName); hub.cast.loadFromNetwork(msg.items, msg.index, msg.startMs, msg.slideshowSec) }
            is CastCommand -> if (hub.castOwner === this) hub.cast.commandFromNetwork(msg)
            is Bye -> close(null)
            else -> Unit
        }
    }
}
