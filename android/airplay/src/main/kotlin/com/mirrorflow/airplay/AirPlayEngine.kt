/*
 * MirrorFlow AirPlay engine.
 * Copyright (C) 2026 MirrorFlow contributors
 *
 * This file is part of the MirrorFlow AirPlay module and is licensed under the GNU General Public License,
 * version 3 (see ../../../../../../LICENSE). It drives the UxPlay-based native receiver through the
 * JNI bridge from android-airplay-server (io.github.jqssun.airplay.*, GPL-3.0).
 */
package com.mirrorflow.airplay

import android.content.Context
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.WindowManager
import io.github.jqssun.airplay.bridge.LogListener
import io.github.jqssun.airplay.bridge.NativeBridge
import io.github.jqssun.airplay.bridge.RaopCallbackHandler
import io.github.jqssun.airplay.discovery.MdnsService
import io.github.jqssun.airplay.discovery.NsdServiceManager
import io.github.jqssun.airplay.renderer.AudioRenderer
import io.github.jqssun.airplay.renderer.VideoRenderer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.NetworkInterface
import java.security.SecureRandom

/** User-facing AirPlay options (stored by the receiver app). */
data class AirPlayConfig(
    val name: String,
    val requirePin: Boolean = false,
    /** "1920x1080", "1280x720", "3840x2160" or "auto" (TV resolution, capped by the decoder). */
    val resolution: String = "1920x1080",
    val maxFps: Int = 60,
    /** null = auto (use HEVC when a hardware decoder exists), true/false = forced. */
    val hevc: Boolean? = null,
    /** Allow a second Apple device to take over an active session. */
    val allowTakeover: Boolean = true,
    /** Advertise AirPlay audio (music) in addition to screen mirroring. */
    val audioReceiver: Boolean = true,
)

enum class AirPlayState { Stopped, Starting, Running, Error }

data class AirPlayStatus(
    val state: AirPlayState = AirPlayState.Stopped,
    val error: String? = null,
    val name: String = "",
    val port: Int = 0,
    val advertised: Boolean = false,
    val advertiseError: String? = null,
    val connections: Int = 0,
    val mirroring: Boolean = false,
    val audioOnly: Boolean = false,
    val pin: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val audioCodec: String = "",
    val decoders: String = "",
)

data class AirPlayStats(val fps: Int, val bitrateBps: Long, val codec: String, val frames: Long, val dropped: Long, val jitterUs: Long)

/**
 * Owns one native UxPlay server instance, its mDNS advertisement and the video/audio renderers.
 * Thread-safe; native callbacks arrive on native threads.
 */
class AirPlayEngine(private val context: Context) : RaopCallbackHandler, LogListener {
    private val prefs = context.getSharedPreferences("airplay_engine", Context.MODE_PRIVATE)
    private val audioManager = context.getSystemService(AudioManager::class.java)
    val videoRenderer = VideoRenderer(context)
    private val audioRenderer = AudioRenderer()
    private var nsd: NsdServiceManager? = null
    @Volatile private var handle = 0L
    private val lock = Any()

    private val _status = MutableStateFlow(AirPlayStatus())
    val status: StateFlow<AirPlayStatus> = _status.asStateFlow()
    private val _log = MutableStateFlow<List<String>>(emptyList())
    val log: StateFlow<List<String>> = _log.asStateFlow()

    /** Called when an Apple device starts showing video or playing audio, and when it stops. */
    @Volatile var onSessionChanged: ((active: Boolean, audioOnly: Boolean) -> Unit)? = null

    fun log(msg: String) {
        Log.i(TAG, msg)
        val line = "%tT  %s".format(System.currentTimeMillis(), msg)
        _log.value = (listOf(line) + _log.value).take(300)
    }

    private fun update(block: (AirPlayStatus) -> AirPlayStatus) { _status.value = block(_status.value) }

    // ---- lifecycle ------------------------------------------------------------------------------

    fun start(config: AirPlayConfig): Boolean = synchronized(lock) {
        if (handle != 0L) return true
        update { AirPlayStatus(state = AirPlayState.Starting, name = config.name) }
        try {
            NativeBridge.nativeSetDefaultStreamValues(
                audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 0,
                audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 0,
            )
            val keyFile = context.filesDir.resolve("airplay.pem").absolutePath
            val h = NativeBridge.nativeInit(this, hwAddr(), config.name, keyFile, config.allowTakeover, config.requirePin)
            if (h == 0L) return fail("The AirPlay engine could not initialise.")
            handle = h
            audioRenderer.attachEngine(h)

            val (reqW, reqH) = displaySize(config, clamp = false)
            val hevc = videoRenderer.selectDecoders(reqW, reqH, config.maxFps, config.hevc)
            NativeBridge.nativeSetH265Enabled(h, hevc)
            NativeBridge.nativeSetCodecs(h, true, true)
            // AirPlay "video URL" playback (HLS from apps like YouTube) is not enabled: MirrorFlow focuses on
            // screen mirroring and audio. Senders fall back to screen mirroring.
            NativeBridge.nativeSetHlsEnabled(h, false)
            NativeBridge.nativeSetFeature(h, NativeBridge.FT_MIRROR, true)
            NativeBridge.nativeSetFeature(h, NativeBridge.FT_AUDIO, config.audioReceiver)
            NativeBridge.nativeSetPlist(h, "maxFPS", config.maxFps)
            NativeBridge.nativeSetPlist(h, "overscanned", 0)

            val (w, hh) = displaySize(config, clamp = true)
            videoRenderer.setResolution(w, hh)
            NativeBridge.nativeSetDisplaySize(h, w, hh, config.maxFps)

            val port = NativeBridge.nativeStart(h, PORT)
            if (port < 0) return fail("Port $PORT is in use. Another AirPlay receiver app may be running on this TV.")

            val raopTxt = NativeBridge.nativeGetRaopTxtRecords(h) ?: emptyMap()
            val airplayTxt = NativeBridge.nativeGetAirplayTxtRecords(h) ?: emptyMap()
            val raopName = NativeBridge.nativeGetRaopServiceName(h) ?: config.name
            val serverName = NativeBridge.nativeGetServerName(h) ?: config.name
            val services = buildList {
                if (config.audioReceiver) add(MdnsService(raopName, "_raop._tcp", port, raopTxt))
                add(MdnsService(serverName, "_airplay._tcp", port, airplayTxt))
            }
            nsd = NsdServiceManager(context).apply { acquireMulticastLock(); register(services) }
            val decoders = "AVC ${videoRenderer.selector.avc()?.name ?: "none"}" + if (hevc) " · HEVC on" else " · HEVC off"
            update {
                it.copy(state = AirPlayState.Running, port = port, name = serverName, advertised = true,
                    advertiseError = null, decoders = decoders, error = null)
            }
            log("AirPlay receiver \"$serverName\" listening on port $port (${w}x$hh @ ${config.maxFps} fps, $decoders)")
            true
        } catch (e: UnsatisfiedLinkError) {
            fail("The AirPlay native library is not available for this device's CPU (${Build.SUPPORTED_ABIS.joinToString()}).")
        } catch (e: Exception) {
            fail("AirPlay failed to start: ${e.message}")
        }
    }

    private fun fail(msg: String): Boolean {
        log(msg)
        releaseLocked()
        update { it.copy(state = AirPlayState.Error, error = msg, advertised = false) }
        return false
    }

    fun stop() = synchronized(lock) {
        if (handle == 0L && _status.value.state == AirPlayState.Stopped) return@synchronized
        val wasActive = _status.value.mirroring || _status.value.audioOnly
        releaseLocked()
        update { AirPlayStatus(state = AirPlayState.Stopped, name = it.name) }
        log("AirPlay receiver stopped")
        if (wasActive) onSessionChanged?.invoke(false, false)
    }

    private fun releaseLocked() {
        audioRenderer.detachEngine()
        nsd?.release(); nsd = null
        if (handle != 0L) {
            runCatching { NativeBridge.nativeStop(handle) }
            runCatching { NativeBridge.nativeDestroy(handle) }
            handle = 0L
        }
        videoRenderer.release()
    }

    val isRunning get() = handle != 0L

    // ---- video surface --------------------------------------------------------------------------

    fun setSurface(s: Surface) = videoRenderer.setSurface(s)
    fun clearSurface(s: Surface) = videoRenderer.clearSurface(s)

    fun stats() = AirPlayStats(videoRenderer.fps, videoRenderer.bitrateBps, videoRenderer.codecName,
        videoRenderer.frameCount, videoRenderer.droppedFrames, videoRenderer.framePacingJitterUs)

    // ---- RaopCallbackHandler (native threads) ---------------------------------------------------

    override fun onVideoData(data: ByteArray, ntpTimeNs: Long, isH265: Boolean) = videoRenderer.feedFrame(data, ntpTimeNs, isH265)

    override fun onVideoSize(srcW: Float, srcH: Float, w: Float, h: Float) {
        update { it.copy(pin = null) }
        if (w > 0 && h > 0) {
            videoRenderer.setResolution(w.toInt(), h.toInt())
            val wasActive = _status.value.mirroring
            update { it.copy(videoWidth = w.toInt(), videoHeight = h.toInt(), mirroring = true, audioOnly = false) }
            if (!wasActive) onSessionChanged?.invoke(true, false)
        }
        log("Video ${srcW.toInt()}x${srcH.toInt()} → ${w.toInt()}x${h.toInt()}")
    }

    override fun onMirrorRunning(running: Boolean) {
        if (running) videoRenderer.startSession()
        else {
            videoRenderer.stopSession()
            if (_status.value.mirroring) {
                update { it.copy(mirroring = false) }
                log("Screen mirroring stopped by the sender")
                onSessionChanged?.invoke(false, false)
            }
        }
    }

    override fun onAudioFormat(ct: Int, spf: Int, usingScreen: Boolean) {
        update { it.copy(pin = null) }
        audioRenderer.start()
        audioRenderer.setFormat(ct, spf)
        update { it.copy(audioCodec = audioRenderer.codecLabel) }
        if (!usingScreen && !_status.value.mirroring && !_status.value.audioOnly) {
            update { it.copy(audioOnly = true) }
            onSessionChanged?.invoke(true, true)
        }
        log("Audio ${audioRenderer.codecLabel} (${if (usingScreen) "with screen" else "audio only"})")
    }

    override fun onAudioTeardown() {}

    override fun onConnectionInit() {
        update { it.copy(connections = it.connections + 1) }
        log("Apple device connected (${_status.value.connections})")
    }

    override fun onConnectionDestroy() {
        val left = (_status.value.connections - 1).coerceAtLeast(0)
        val wasActive = _status.value.mirroring || _status.value.audioOnly
        update { it.copy(connections = left) }
        if (left == 0) {
            audioRenderer.stop()
            update { it.copy(mirroring = false, audioOnly = false, pin = null, audioCodec = "") }
            if (wasActive) onSessionChanged?.invoke(false, false)
        }
        log("Apple device disconnected ($left)")
    }

    override fun onConnectionReset(reason: Int) { log("Connection reset ($reason)") }

    override fun onDisplayPin(pin: String) {
        update { it.copy(pin = pin) }
        log("PIN requested by the Apple device")
    }

    override fun onClientVolume(db: Float) {
        // AirPlay volume: -30..0 dB, -144 = mute. Applied as gain on the receiver's own stream.
        val gain = if (db <= -144f) 0f else Math.pow(10.0, db / 20.0).toFloat().coerceIn(0f, 1f)
        audioRenderer.setClientGain(gain)
    }

    override fun onClientVolumeQuery(): Float = 0f
    override fun onMetadata(data: ByteArray) {}
    override fun onCoverArt(data: ByteArray) {}
    override fun onProgress(start: Long, curr: Long, end: Long) {}
    override fun onDacpId(dacpId: String, activeRemote: String) {}
    override fun onVideoPlay(location: String, startPositionSeconds: Float) {}
    override fun onVideoScrub(positionSeconds: Float) {}
    override fun onVideoRate(rate: Float) {}
    override fun onVideoStop() {}
    override fun onVideoSessionPoll() {}

    override fun onLog(msg: String) {
        val line = "%tT  %s".format(System.currentTimeMillis(), msg.trimEnd())
        _log.value = (listOf(line) + _log.value).take(300)
    }

    // ---- helpers --------------------------------------------------------------------------------

    @Suppress("DEPRECATION")
    private fun displaySize(config: AirPlayConfig, clamp: Boolean): Pair<Int, Int> {
        val (w, h) = when (config.resolution) {
            "auto" -> {
                val wm = context.getSystemService(WindowManager::class.java)
                val m = android.util.DisplayMetrics().also { wm.defaultDisplay.getRealMetrics(it) }
                val landscape = context.resources.configuration.orientation != Configuration.ORIENTATION_PORTRAIT
                if (landscape) maxOf(m.widthPixels, m.heightPixels) to minOf(m.widthPixels, m.heightPixels)
                else minOf(m.widthPixels, m.heightPixels) to maxOf(m.widthPixels, m.heightPixels)
            }
            else -> config.resolution.split("x").let { (it.getOrNull(0)?.toIntOrNull() ?: 1920) to (it.getOrNull(1)?.toIntOrNull() ?: 1080) }
        }
        if (!clamp) return w to h
        val (maxW, maxH) = videoRenderer.maxResolution()
        return w.coerceAtMost(maxW) to h.coerceAtMost(maxH)
    }

    /** AirPlay identifies receivers by a MAC-style ID. Android 10+ hides the real MAC, so use a stable random one. */
    private fun hwAddr(): ByteArray {
        runCatching {
            for (iface in NetworkInterface.getNetworkInterfaces()) {
                if (iface.name.startsWith("wlan") || iface.name.startsWith("eth")) {
                    val mac = iface.hardwareAddress
                    if (usable(mac)) return mac!!
                }
            }
        }
        prefs.getString("mac", null)?.split(":")?.mapNotNull { it.toIntOrNull(16)?.toByte() }?.toByteArray()
            ?.takeIf { usable(it) }?.let { return it }
        val mac = ByteArray(6).also { SecureRandom().nextBytes(it) }
        mac[0] = ((mac[0].toInt() and 0xFC) or 0x02).toByte() // locally administered, unicast
        prefs.edit().putString("mac", mac.joinToString(":") { "%02x".format(it) }).apply()
        return mac
    }

    private fun usable(mac: ByteArray?) = mac != null && mac.size == 6 && mac.any { it != 0.toByte() } &&
        !(mac[0] == 0x02.toByte() && mac.drop(1).all { it == 0.toByte() })

    companion object {
        private const val TAG = "MirrorFlowAirPlay"
        /** AirPlay's standard port. MirrorFlow's own receiver uses 47800/47801, so there is no clash. */
        const val PORT = 7000
    }
}
