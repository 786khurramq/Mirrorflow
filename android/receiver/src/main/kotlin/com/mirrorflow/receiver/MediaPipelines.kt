package com.mirrorflow.receiver

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.view.Surface
import com.mirrorflow.protocol.Codec
import com.mirrorflow.protocol.Frame
import com.mirrorflow.protocol.ReceiverStats
import com.mirrorflow.protocol.RequestKeyframe
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

object Decoders {
    private val list by lazy { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder } }

    fun isHardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated
        else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    /** Picks a hardware decoder for [mime], preferring one that advertises low-latency support. */
    fun pick(mime: String, width: Int, height: Int, preferLowLatency: Boolean): MediaCodecInfo? {
        val candidates = list.filter { info ->
            info.supportedTypes.any { it.equals(mime, true) } && runCatching {
                info.getCapabilitiesForType(mime).videoCapabilities?.isSizeSupported(width, height) != false
            }.getOrDefault(true)
        }
        fun lowLatency(i: MediaCodecInfo) = Build.VERSION.SDK_INT >= 30 &&
            runCatching { i.getCapabilitiesForType(mime).isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) }.getOrDefault(false)
        return candidates.sortedWith(compareByDescending<MediaCodecInfo> { isHardware(it) }
            .thenByDescending { preferLowLatency && lowLatency(it) }).firstOrNull()
    }

    fun supportsHevc() = list.any { i -> isHardware(i) && i.supportedTypes.any { it.equals("video/hevc", true) } }

    fun describe(): List<String> = list.filter { i -> i.supportedTypes.any { it.startsWith("video/") || it.startsWith("audio/mp4a") } }
        .map { "${it.name} ${if (isHardware(it)) "(HW)" else "(SW)"}: ${it.supportedTypes.joinToString()}" }
}

/**
 * Hardware H.264/HEVC decoding straight onto the TV's surface. Frames are rendered as soon as they are
 * decoded (no jitter buffer) for the lowest latency; if the decoder falls behind, frames are dropped and a
 * key frame is requested so the picture recovers cleanly instead of smearing.
 */
class VideoPipeline(private val hub: ReceiverHub) {
    private val lock = Any()
    private var surface: Surface? = null
    private var config: Frame.VideoConfig? = null
    private var codec: MediaCodec? = null
    private var codecName = ""
    @Volatile private var waitingForKey = true
    @Volatile private var generation = 0
    private val inputTimes = ConcurrentHashMap<Long, Long>()

    // stats
    @Volatile private var rendered = 0
    @Volatile private var dropped = 0
    @Volatile private var decodeNanosTotal = 0L
    @Volatile private var decodeSamples = 0
    private var lastKeyRequest = 0L

    fun setSurface(s: Surface?) = synchronized(lock) {
        if (surface === s) return
        surface = s
        reconfigure()
    }

    fun onConfig(c: Frame.VideoConfig) = synchronized(lock) {
        val old = config
        config = c
        hub.updateStats { it.copy(width = c.width, height = c.height, rotation = c.rotation) }
        val sameStream = old != null && old.codec == c.codec && old.width == c.width && old.height == c.height && old.csd.contentEquals(c.csd)
        if (!sameStream || codec == null) reconfigure()
    }

    fun onFrame(f: Frame.VideoFrame) {
        synchronized(lock) {
            val c = codec ?: run { dropped++; return }
            if (waitingForKey && !f.keyFrame) { dropped++; requestKeyframe(); return }
            try {
                val idx = c.dequeueInputBuffer(15_000)
                if (idx < 0) { dropped++; waitingForKey = true; requestKeyframe(); return }
                val buf = c.getInputBuffer(idx) ?: return
                buf.clear()
                if (f.data.size > buf.capacity()) { c.queueInputBuffer(idx, 0, 0, f.ptsUs, 0); dropped++; waitingForKey = true; requestKeyframe(); return }
                buf.put(f.data)
                inputTimes[f.ptsUs] = System.nanoTime()
                c.queueInputBuffer(idx, 0, f.data.size, f.ptsUs, if (f.keyFrame) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                waitingForKey = false
            } catch (e: Exception) {
                hub.log("Decoder input error: ${e.message}; restarting decoder")
                reconfigure()
            }
        }
    }

    fun reset() = synchronized(lock) {
        config = null
        release()
    }

    /** Called about once per second by the owning session; returns stats to send to the sender. */
    fun reportStats(kbps: Int): ReceiverStats? {
        val fps = rendered.toFloat(); rendered = 0
        val decodeMs = if (decodeSamples > 0) decodeNanosTotal / decodeSamples / 1e6f else 0f
        decodeNanosTotal = 0; decodeSamples = 0
        val c = config ?: return null
        hub.updateStats { it.copy(fps = fps, kbps = kbps, decodeMs = decodeMs, dropped = dropped, decoder = codecName) }
        return ReceiverStats(fps, kbps, decodeMs, dropped, c.width, c.height, codecName)
    }

    private fun requestKeyframe() {
        val now = System.currentTimeMillis()
        if (now - lastKeyRequest < 300) return
        lastKeyRequest = now
        hub.mirrorOwner?.send(RequestKeyframe)
    }

    private fun release() {
        generation++
        codec?.let { c -> runCatching { c.stop() }; runCatching { c.release() } }
        codec = null
        inputTimes.clear()
    }

    private fun reconfigure() {
        release()
        val s = surface ?: return
        val c = config ?: return
        if (!s.isValid) return
        val mime = Codec.mime(c.codec)
        val lowLatency = hub.settings.current.lowLatencyDecoder
        try {
            val info = Decoders.pick(mime, c.width, c.height, lowLatency)
            val dec = if (info != null) MediaCodec.createByCodecName(info.name) else MediaCodec.createDecoderByType(mime)
            val format = MediaFormat.createVideoFormat(mime, c.width, c.height).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(2 * 1024 * 1024, c.width * c.height))
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (lowLatency && Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                // Vendor low-latency hints used by some Amlogic (MINIX) and Tegra (Shield) decoders; ignored elsewhere.
                if (lowLatency) setInteger("vendor.low-latency.enable", 1)
            }
            dec.configure(format, s, null, 0)
            dec.start()
            // Parameter sets go in first as codec config.
            val idx = dec.dequeueInputBuffer(100_000)
            if (idx >= 0) {
                dec.getInputBuffer(idx)!!.apply { clear(); put(c.csd) }
                dec.queueInputBuffer(idx, 0, c.csd.size, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
            }
            codec = dec
            codecName = dec.name
            waitingForKey = true
            hub.log("Decoder ${dec.name} ${c.width}x${c.height} ${if (lowLatency) "low-latency" else ""}")
            startOutput(dec, generation)
            requestKeyframe()
        } catch (e: Exception) {
            hub.log("Could not start decoder for $mime ${c.width}x${c.height}: ${e.message}")
            codec = null
        }
    }

    private fun startOutput(dec: MediaCodec, gen: Int) = thread(name = "mf-vdec-out", isDaemon = true) {
        val info = MediaCodec.BufferInfo()
        while (gen == generation) {
            try {
                val idx = dec.dequeueOutputBuffer(info, 20_000)
                if (idx >= 0) {
                    inputTimes.remove(info.presentationTimeUs)?.let { t ->
                        decodeNanosTotal += System.nanoTime() - t; decodeSamples++
                    }
                    dec.releaseOutputBuffer(idx, true)
                    rendered++
                } else if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    hub.log("Decoder output format: ${dec.outputFormat}")
                }
                if (inputTimes.size > 120) inputTimes.clear()
            } catch (e: IllegalStateException) {
                break // codec released
            } catch (e: Exception) {
                hub.log("Decoder output error: ${e.message}"); break
            }
        }
    }
}

/** AAC decoding to a low-latency AudioTrack, dropping audio if it builds up more than ~200 ms of backlog. */
class AudioPipeline(private val hub: ReceiverHub) {
    private val lock = Any()
    private var codec: MediaCodec? = null
    private var track: AudioTrack? = null
    @Volatile private var generation = 0
    private var config: Frame.AudioConfig? = null
    private var framesWritten = 0L

    fun onConfig(c: Frame.AudioConfig) = synchronized(lock) {
        if (config?.let { it.sampleRate == c.sampleRate && it.channels == c.channels && it.asc.contentEquals(c.asc) } == true && codec != null) return
        config = c
        release()
        try {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, c.sampleRate, c.channels).apply {
                setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(c.asc))
                setInteger(MediaFormat.KEY_IS_ADTS, 0)
            }
            val dec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            dec.configure(format, null, null, 0)
            dec.start()
            val mask = if (c.channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
            val min = AudioTrack.getMinBufferSize(c.sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
            val t = AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(c.sampleRate).setChannelMask(mask).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                .setBufferSizeInBytes(min * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build()
            t.play()
            codec = dec; track = t; framesWritten = 0
            startOutput(dec, t, c, generation)
            hub.log("Audio: AAC ${c.sampleRate} Hz, ${c.channels} ch")
        } catch (e: Exception) {
            hub.log("Audio decoder unavailable: ${e.message}")
            release()
        }
    }

    fun onFrame(f: Frame.AudioFrame) = synchronized(lock) {
        val c = codec ?: return
        try {
            val idx = c.dequeueInputBuffer(5_000)
            if (idx < 0) return
            c.getInputBuffer(idx)!!.apply { clear(); put(f.data) }
            c.queueInputBuffer(idx, 0, f.data.size, f.ptsUs, 0)
        } catch (e: Exception) { /* dropped */ }
    }

    fun reset() = synchronized(lock) { config = null; release() }

    private fun release() {
        generation++
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        track?.let { runCatching { it.pause(); it.flush(); it.release() } }
        codec = null; track = null
    }

    private fun startOutput(dec: MediaCodec, t: AudioTrack, c: Frame.AudioConfig, gen: Int) = thread(name = "mf-adec-out", isDaemon = true) {
        val info = MediaCodec.BufferInfo()
        val bytesPerFrame = 2 * c.channels
        val maxBacklogFrames = c.sampleRate / 5 // 200 ms
        while (gen == generation) {
            try {
                val idx = dec.dequeueOutputBuffer(info, 20_000)
                if (idx < 0) continue
                val buf = dec.getOutputBuffer(idx)
                if (buf != null && info.size > 0) {
                    val backlog = framesWritten - t.playbackHeadPosition.toLong()
                    if (backlog < maxBacklogFrames) {
                        buf.position(info.offset); buf.limit(info.offset + info.size)
                        val n = t.write(buf, info.size, AudioTrack.WRITE_NON_BLOCKING)
                        if (n > 0) framesWritten += n / bytesPerFrame
                    }
                }
                dec.releaseOutputBuffer(idx, false)
            } catch (e: Exception) { break }
        }
    }
}
