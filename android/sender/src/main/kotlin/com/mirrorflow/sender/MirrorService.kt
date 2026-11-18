package com.mirrorflow.sender

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Log
import android.view.Display
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.mirrorflow.protocol.Codec
import com.mirrorflow.protocol.Frame
import com.mirrorflow.protocol.MirrorStart
import com.mirrorflow.sender.ui.MainActivity
import java.nio.ByteBuffer
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/**
 * Screen mirroring: MediaProjection → VirtualDisplay → hardware H.264/HEVC encoder → TLS to every receiver.
 *
 * Runs as a foreground service of type mediaProjection, started only after the user approves the system
 * screen-capture dialog. Nothing is written to storage.
 */
class MirrorService : Service() {
    private lateinit var hub: SenderHub
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var encoder: VideoEncoder? = null
    private var audio: AudioCapture? = null
    private lateinit var bgThread: HandlerThread
    private lateinit var bg: Handler
    private var displayListener: DisplayManager.DisplayListener? = null
    private var lastRotation = -1
    @Volatile private var stopping = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        hub = applicationContext.hub
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        if (projection != null) return START_NOT_STICKY
        val resultCode = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data = intent?.let { IntentCompat.getParcelableExtra(it, EXTRA_DATA, Intent::class.java) }
        val wantAudio = intent?.getBooleanExtra(EXTRA_AUDIO, false) == true && Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

        // Must be in the foreground with type mediaProjection BEFORE getMediaProjection() on Android 14+.
        startInForeground(wantAudio)
        if (resultCode != Activity.RESULT_OK || data == null) { fail("Screen capture permission was not granted."); return START_NOT_STICKY }

        bgThread = HandlerThread("mf-mirror").apply { start() }
        bg = Handler(bgThread.looper)
        try {
            val mpm = getSystemService(MediaProjectionManager::class.java)
            val mp = mpm.getMediaProjection(resultCode, data) ?: return fail("Screen capture is not available.").let { START_NOT_STICKY }
            projection = mp
            mp.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { hub.log("Screen capture stopped by the system"); stopSelf() }
                override fun onCapturedContentResize(width: Int, height: Int) { bg.post { restartEncoder("content resized") } }
            }, bg)
            startVideo(mp)
            if (wantAudio) startAudio(mp) else hub.setMirror { it.copy(audio = if (Build.VERSION.SDK_INT < 29) "Needs Android 10+" else "Off") }
            watchRotation()
        } catch (e: Exception) {
            Log.e(TAG, "mirror start", e)
            fail("Couldn't start mirroring: ${e.message}")
        }
        return START_NOT_STICKY
    }

    private fun fail(msg: String) { hub.log(msg); hub.setMirror { MirrorInfo(error = msg) }; stopSelf() }

    private fun startInForeground(audio: Boolean) {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen mirroring", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, MirrorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val names = hub.connected().filter { it.mirrorEnabled }.joinToString { it.welcome?.receiverName ?: it.target.name }
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_logo)
            .setContentTitle("Mirroring your screen")
            .setContentText(if (names.isNotEmpty()) "To $names" else "MirrorFlow")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        var type = 0
        if (Build.VERSION.SDK_INT >= 29) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        if (audio && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    // ---- video ---------------------------------------------------------------------------------

    private data class Plan(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val maxBitrate: Int, val minBitrate: Int,
                            val iFrameSec: Int, val mime: String, val adaptive: Boolean)

    private fun plan(): Plan {
        val prefs = hub.settings.current
        val q = prefs.quality
        val receivers = hub.connected().filter { it.mirrorEnabled }.mapNotNull { it.welcome }
        val rxMaxW = receivers.minOfOrNull { it.maxWidth } ?: 1920
        val rxMaxH = receivers.minOfOrNull { it.maxHeight } ?: 1080
        val rxFps = receivers.minOfOrNull { it.maxFps } ?: 60
        val rxBitrate = receivers.minOfOrNull { it.maxBitrate } ?: 20_000_000
        val short = (if (prefs.resolution > 0) prefs.resolution else q.shortSide).coerceAtMost(rxMaxH)
        val boxW = minOf(short * 16 / 9, rxMaxW); val boxH = short
        val fps = (if (prefs.fps > 0) prefs.fps else q.fps).coerceAtMost(rxFps)
        val useHevc = prefs.hevc && receivers.all { it.hevc } && Encoders.find(MediaFormat.MIMETYPE_VIDEO_HEVC) != null
        val mime = if (useHevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC

        // Fit the phone's current screen into the receiver's box, keeping aspect ratio (portrait stays portrait).
        val (sw, sh) = screenSize()
        // e.g. portrait 1440x3120 into 1920x1080 -> 496x1072; landscape 3120x1440 -> 1920x880.
        val scale = minOf(1f, boxW.toFloat() / sw, boxH.toFloat() / sh)
        var w = align(sw * scale); var h = align(sh * scale)
        val caps = Encoders.find(mime)?.getCapabilitiesForType(mime)?.videoCapabilities
        var guard = 0
        while (caps != null && !runCatching { caps.areSizeAndRateSupported(w, h, fps.toDouble()) }.getOrDefault(true) && guard++ < 10) {
            w = align(w * 0.9f); h = align(h * 0.9f)
        }
        val maxBitrate = minOf(q.bitrateMbps * 1_000_000 * (if (useHevc) 7 else 10) / 10, rxBitrate)
        val pixelsRatio = (w * h).toFloat() / (1920 * 1080)
        val start = (maxBitrate * pixelsRatio.coerceIn(0.35f, 1f)).roundToInt()
        return Plan(w, h, fps, start, maxBitrate, 1_500_000, q.iFrameSec, mime, adaptive = true)
    }

    private fun align(v: Float) = maxOf(64, (v.roundToInt() / 16) * 16)
    private fun align(v: Int) = align(v.toFloat())

    @Suppress("DEPRECATION")
    private fun screenSize(): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= 30) {
            val b = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
            return b.width() to b.height()
        }
        val m = android.util.DisplayMetrics()
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m)
        return m.widthPixels to m.heightPixels
    }

    private fun startVideo(mp: MediaProjection) {
        val p = plan()
        // Announce the stream before the encoder can emit parameter sets, so receivers accept the config.
        hub.broadcastMirrorStart(MirrorStart(p.width, p.height, p.fps, p.bitrate, if (p.mime == MediaFormat.MIMETYPE_VIDEO_HEVC) Codec.HEVC else Codec.H264, hub.settings.current.audio))
        val enc = VideoEncoder(hub, p.mime, p.width, p.height, p.fps, p.bitrate, p.minBitrate, p.maxBitrate, p.iFrameSec)
        encoder = enc
        hub.encoderControl = enc
        val surface = enc.start()
        val dpi = resources.displayMetrics.densityDpi
        display = mp.createVirtualDisplay("MirrorFlow", p.width, p.height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, bg)
        hub.setMirror { MirrorInfo(active = true, width = p.width, height = p.height, fps = p.fps, targetBitrate = p.bitrate, encoder = enc.name,
            codec = if (p.mime == MediaFormat.MIMETYPE_VIDEO_HEVC) "HEVC" else "H.264", audio = it.audio) }
        hub.log("Mirroring ${p.width}x${p.height}@${p.fps} ${p.bitrate / 1000} kbps via ${enc.name}")
    }

    /** Orientation change: new encoder at the new size; the VirtualDisplay is resized and re-pointed (Android 14
     *  forbids creating a second VirtualDisplay from the same projection). */
    private fun restartEncoder(reason: String) {
        if (stopping) return
        val d = display ?: return
        val p = plan()
        val old = encoder
        if (old != null && old.width == p.width && old.height == p.height) return
        hub.log("Re-encoding at ${p.width}x${p.height} ($reason)")
        val enc = VideoEncoder(hub, p.mime, p.width, p.height, p.fps, p.bitrate, p.minBitrate, p.maxBitrate, p.iFrameSec)
        val surface = enc.start()
        d.resize(p.width, p.height, resources.displayMetrics.densityDpi)
        d.surface = surface
        encoder = enc
        hub.encoderControl = enc
        old?.stop()
        hub.setMirror { it.copy(width = p.width, height = p.height, encoder = enc.name) }
    }

    private fun watchRotation() {
        val dm = getSystemService(DisplayManager::class.java)
        lastRotation = dm.getDisplay(Display.DEFAULT_DISPLAY).rotation
        val l = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) {}
            override fun onDisplayRemoved(id: Int) {}
            override fun onDisplayChanged(id: Int) {
                if (id != Display.DEFAULT_DISPLAY) return
                val r = dm.getDisplay(Display.DEFAULT_DISPLAY).rotation
                if ((r % 2) != (lastRotation % 2)) bg.postDelayed({ restartEncoder("rotation") }, 150)
                lastRotation = r
            }
        }
        dm.registerDisplayListener(l, bg)
        displayListener = l
    }

    // ---- audio ---------------------------------------------------------------------------------

    @SuppressLint("MissingPermission", "NewApi")
    private fun startAudio(mp: MediaProjection) {
        try {
            audio = AudioCapture(hub, mp).also { it.start() }
            hub.setMirror { it.copy(audio = "AAC 48 kHz stereo") }
        } catch (e: Exception) {
            hub.log("Phone audio unavailable: ${e.message}")
            hub.setMirror { it.copy(audio = "Unavailable") }
        }
    }

    override fun onDestroy() {
        stopping = true
        displayListener?.let { getSystemService(DisplayManager::class.java).unregisterDisplayListener(it) }
        audio?.stop()
        encoder?.stop()
        runCatching { display?.release() }
        runCatching { projection?.stop() }
        if (::bgThread.isInitialized) bgThread.quitSafely()
        if (::hub.isInitialized) {
            hub.onMirrorStopped()
            hub.setMirror { MirrorInfo(error = it.error) }
            hub.log("Mirroring stopped")
        }
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "mirror"
        private const val NOTIFICATION_ID = 11
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_AUDIO = "audio"
        private const val ACTION_STOP = "com.mirrorflow.sender.STOP_MIRROR"

        fun start(context: Context, resultCode: Int, data: Intent, audio: Boolean) {
            ContextCompat.startForegroundService(context, Intent(context, MirrorService::class.java)
                .putExtra(EXTRA_CODE, resultCode).putExtra(EXTRA_DATA, data).putExtra(EXTRA_AUDIO, audio))
        }

        fun stop(context: Context) { context.stopService(Intent(context, MirrorService::class.java)) }
    }
}

object Encoders {
    private val list by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder } }

    fun isHardware(i: MediaCodecInfo) = if (Build.VERSION.SDK_INT >= 29) i.isHardwareAccelerated
        else !i.name.startsWith("OMX.google.") && !i.name.startsWith("c2.android.")

    fun find(mime: String): MediaCodecInfo? = list.filter { i -> i.supportedTypes.any { it.equals(mime, true) } }
        .sortedByDescending { isHardware(it) }.firstOrNull()

    fun describe(): List<String> = list.filter { i -> i.supportedTypes.any { it.startsWith("video/avc") || it.startsWith("video/hevc") } }
        .map { "${it.name} ${if (isHardware(it)) "(HW)" else "(SW)"}" }
}

/** Surface-input hardware encoder with on-the-fly bitrate adaptation. */
class VideoEncoder(
    private val hub: SenderHub,
    private val mime: String,
    val width: Int, val height: Int,
    private val fps: Int,
    startBitrate: Int,
    private val minBitrate: Int,
    private val maxBitrate: Int,
    private val iFrameSec: Int,
) : SenderHub.EncoderControl {
    private lateinit var codec: MediaCodec
    var name = ""; private set
    @Volatile override var bitrate = startBitrate; private set
    @Volatile private var running = false
    private var csd: ByteArray? = null

    fun start(): android.view.Surface {
        val info = Encoders.find(mime)
        codec = if (info != null) MediaCodec.createByCodecName(info.name) else MediaCodec.createEncoderByType(mime)
        name = codec.name
        val caps = codec.codecInfo.getCapabilitiesForType(mime)
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameSec)
            // Re-send the last frame when the screen is static so late joiners and key-frame requests are served.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (caps.encoderCapabilities.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR))
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
            else setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            if (Build.VERSION.SDK_INT >= 30 && caps.isFeatureSupported("low-latency")) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_LATENCY, 1)
            if (Build.VERSION.SDK_INT >= 29) setInteger(MediaFormat.KEY_MAX_B_FRAMES, 0)
            if (mime == MediaFormat.MIMETYPE_VIDEO_AVC && caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.AVCProfileHigh }) {
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
                setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel42)
            }
        }
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (e: Exception) {
            // Some encoders reject profile/level hints; retry with defaults.
            format.removeKey(MediaFormat.KEY_PROFILE); format.removeKey(MediaFormat.KEY_LEVEL)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        val surface = codec.createInputSurface()
        codec.start()
        running = true
        thread(name = "mf-venc", isDaemon = true) { drain() }
        thread(name = "mf-abr", isDaemon = true) { adapt() }
        return surface
    }

    override fun requestKeyframe() {
        if (!running) return
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    private fun setBitrate(b: Int) {
        val nb = b.coerceIn(minBitrate, maxBitrate)
        if (nb == bitrate) return
        bitrate = nb
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, nb) }) }
        hub.setMirror { it.copy(targetBitrate = nb) }
    }

    @Volatile private var congestedSinceTick = false

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        var frames = 0; var bytes = 0L; var tick = System.nanoTime()
        while (running) {
            val idx = try { codec.dequeueOutputBuffer(info, 50_000) } catch (e: IllegalStateException) { break }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                // Some encoders deliver csd via the output format rather than a CODEC_CONFIG buffer.
                val f = codec.outputFormat
                val parts = listOfNotNull(f.getByteBuffer("csd-0"), f.getByteBuffer("csd-1"), f.getByteBuffer("csd-2"))
                if (parts.isNotEmpty() && csd == null) sendConfig(parts.fold(ByteArray(0)) { acc, b -> acc + b.toBytes() })
                continue
            }
            if (idx < 0) continue
            val buf = codec.getOutputBuffer(idx)
            if (buf != null && info.size > 0) {
                buf.position(info.offset); buf.limit(info.offset + info.size)
                val data = ByteArray(info.size).also { buf.get(it) }
                if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                    sendConfig(data)
                } else {
                    val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                    // Re-send parameter sets with every key frame (a few bytes) so any receiver can start decoding here.
                    if (key) hub.lastVideoConfig?.let { hub.broadcastVideoConfig(it) }
                    if (!hub.broadcastVideo(Frame.VideoFrame(info.presentationTimeUs, key, data), bitrate)) {
                        congestedSinceTick = true
                        requestKeyframe()
                    }
                    frames++; bytes += data.size
                }
            }
            runCatching { codec.releaseOutputBuffer(idx, false) }
            val now = System.nanoTime()
            if (now - tick >= 1_000_000_000L) {
                val secs = (now - tick) / 1e9
                val outFps = (frames / secs).toFloat(); val kbps = (bytes * 8 / secs / 1000).toInt()
                hub.setMirror { it.copy(outFps = outFps, bitrate = kbps * 1000, congestion = hub.connected().sumOf { c -> c.congestionEvents }) }
                frames = 0; bytes = 0; tick = now
            }
        }
    }

    private fun sendConfig(data: ByteArray) {
        csd = data
        hub.broadcastVideoConfig(Frame.VideoConfig(if (mime == MediaFormat.MIMETYPE_VIDEO_HEVC) Codec.HEVC else Codec.H264, width, height, 0, data))
    }

    /** AIMD bitrate control: cut quickly on congestion or rising RTT, recover slowly when the link is clean. */
    private fun adapt() {
        var stableSecs = 0
        var baselineRtt = -1
        while (running) {
            Thread.sleep(1000)
            if (!running) break
            val rtt = hub.worstRtt()
            if (rtt > 0) baselineRtt = if (baselineRtt < 0) rtt else minOf(baselineRtt, rtt)
            val rttRising = baselineRtt > 0 && rtt > baselineRtt + 80
            if (congestedSinceTick || rttRising) {
                setBitrate((bitrate * 0.7).toInt()); stableSecs = 0
            } else if (++stableSecs >= 4) {
                setBitrate((bitrate * 1.08).toInt()); stableSecs = 2
            }
            congestedSinceTick = false
        }
    }

    fun stop() {
        running = false
        runCatching { codec.signalEndOfInputStream() }
        runCatching { codec.stop() }
        runCatching { codec.release() }
    }

    private fun ByteBuffer.toBytes(): ByteArray { val d = duplicate(); d.rewind(); return ByteArray(d.remaining()).also { d.get(it) } }
}

/** Android 10+ playback capture of media/game audio (apps can opt out; calls are never captured). */
@SuppressLint("MissingPermission")
@androidx.annotation.RequiresApi(29)
class AudioCapture(private val hub: SenderHub, projection: MediaProjection) {
    private val rate = 48_000
    private val channels = 2
    private val record: AudioRecord
    private val codec: MediaCodec
    @Volatile private var running = false

    init {
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        record = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(maxOf(minBuf, 4096) * 2)
            .setAudioPlaybackCaptureConfig(config).build()
        codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
    }

    fun start() {
        record.startRecording()
        codec.start()
        running = true
        thread(name = "mf-acap", isDaemon = true) { feed() }
        thread(name = "mf-aenc", isDaemon = true) { drain() }
    }

    private fun feed() {
        val pcm = ByteArray(3840) // 20 ms
        val startNs = System.nanoTime()
        while (running) {
            val n = record.read(pcm, 0, pcm.size)
            if (n <= 0) continue
            val idx = try { codec.dequeueInputBuffer(20_000) } catch (e: Exception) { break }
            if (idx < 0) continue
            codec.getInputBuffer(idx)!!.apply { clear(); put(pcm, 0, n) }
            codec.queueInputBuffer(idx, 0, n, (System.nanoTime() - startNs) / 1000, 0)
        }
    }

    private fun drain() {
        val info = MediaCodec.BufferInfo()
        while (running) {
            val idx = try { codec.dequeueOutputBuffer(info, 50_000) } catch (e: Exception) { break }
            if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val asc = codec.outputFormat.getByteBuffer("csd-0")
                if (asc != null) { val b = ByteArray(asc.remaining()); asc.get(b); hub.broadcastAudioConfig(Frame.AudioConfig(rate, channels, b)) }
                continue
            }
            if (idx < 0) continue
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                val b = ByteArray(info.size); codec.getOutputBuffer(idx)!!.apply { position(info.offset); get(b) }
                hub.broadcastAudioConfig(Frame.AudioConfig(rate, channels, b))
            } else if (info.size > 0) {
                val b = ByteArray(info.size); codec.getOutputBuffer(idx)!!.apply { position(info.offset); get(b) }
                hub.broadcastAudio(Frame.AudioFrame(info.presentationTimeUs, b))
            }
            codec.releaseOutputBuffer(idx, false)
        }
    }

    fun stop() {
        running = false
        runCatching { record.stop() }; runCatching { record.release() }
        runCatching { codec.stop() }; runCatching { codec.release() }
    }
}
