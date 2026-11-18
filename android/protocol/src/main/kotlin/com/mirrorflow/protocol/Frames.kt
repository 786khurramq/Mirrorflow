package com.mirrorflow.protocol

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * MirrorFlow wire framing (all integers big-endian):
 *
 *   u8 type | u32 payloadLength | payload
 *
 * See PROTOCOL.md for the payload layouts. One TLS connection carries control JSON,
 * video and audio, so pairing, approval and streaming share one authenticated channel.
 */
object FrameType {
    const val CONTROL: Int = 1
    const val VIDEO_CONFIG: Int = 2
    const val VIDEO_FRAME: Int = 3
    const val AUDIO_CONFIG: Int = 4
    const val AUDIO_FRAME: Int = 5
    const val PING: Int = 6
    const val PONG: Int = 7
}

object Codec {
    const val H264: Int = 1
    const val HEVC: Int = 2
    fun mime(codec: Int): String = if (codec == HEVC) "video/hevc" else "video/avc"
}

sealed class Frame {
    data class Control(val message: Msg) : Frame()

    /** csd = Annex-B parameter sets (SPS/PPS, plus VPS for HEVC). rotation = clockwise degrees the receiver must apply. */
    class VideoConfig(val codec: Int, val width: Int, val height: Int, val rotation: Int, val csd: ByteArray) : Frame() {
        override fun toString() = "VideoConfig(codec=$codec, ${width}x$height, rot=$rotation, csd=${csd.size}B)"
    }

    /** data = one Annex-B access unit. */
    class VideoFrame(val ptsUs: Long, val keyFrame: Boolean, val data: ByteArray) : Frame()

    /** asc = AAC AudioSpecificConfig. */
    class AudioConfig(val sampleRate: Int, val channels: Int, val asc: ByteArray) : Frame()

    /** data = one raw AAC access unit (no ADTS header). */
    class AudioFrame(val ptsUs: Long, val data: ByteArray) : Frame()

    data class Ping(val timeNanos: Long) : Frame()
    data class Pong(val timeNanos: Long) : Frame()
}

class ProtocolException(message: String) : IOException(message)

/** Thread-safe frame writer. Each frame is flushed immediately to keep latency low. */
class FrameWriter(output: OutputStream) {
    private val out = DataOutputStream(output.buffered(64 * 1024))
    private val lock = Any()

    @Volatile var bytesWritten: Long = 0
        private set

    fun write(frame: Frame) {
        when (frame) {
            is Frame.Control -> {
                val bytes = Wire.encode(frame.message).toByteArray(Charsets.UTF_8)
                writeRaw(FrameType.CONTROL, bytes.size) { it.write(bytes) }
            }
            is Frame.VideoConfig -> writeRaw(FrameType.VIDEO_CONFIG, 7 + frame.csd.size) {
                it.writeByte(frame.codec); it.writeShort(frame.width); it.writeShort(frame.height)
                it.writeShort(frame.rotation); it.write(frame.csd)
            }
            is Frame.VideoFrame -> writeVideo(frame.ptsUs, frame.keyFrame, frame.data, 0, frame.data.size)
            is Frame.AudioConfig -> writeRaw(FrameType.AUDIO_CONFIG, 5 + frame.asc.size) {
                it.writeInt(frame.sampleRate); it.writeByte(frame.channels); it.write(frame.asc)
            }
            is Frame.AudioFrame -> writeRaw(FrameType.AUDIO_FRAME, 8 + frame.data.size) {
                it.writeLong(frame.ptsUs); it.write(frame.data)
            }
            is Frame.Ping -> writeRaw(FrameType.PING, 8) { it.writeLong(frame.timeNanos) }
            is Frame.Pong -> writeRaw(FrameType.PONG, 8) { it.writeLong(frame.timeNanos) }
        }
    }

    fun send(message: Msg) = write(Frame.Control(message))

    fun writeVideo(ptsUs: Long, keyFrame: Boolean, data: ByteArray, offset: Int, length: Int) =
        writeRaw(FrameType.VIDEO_FRAME, 9 + length) {
            it.writeLong(ptsUs); it.writeByte(if (keyFrame) 1 else 0); it.write(data, offset, length)
        }

    private inline fun writeRaw(type: Int, length: Int, body: (DataOutputStream) -> Unit) {
        if (length > Wire.MAX_FRAME_BYTES) throw ProtocolException("Frame too large: $length")
        synchronized(lock) {
            out.writeByte(type)
            out.writeInt(length)
            body(out)
            out.flush()
            bytesWritten += 5 + length
        }
    }
}

class FrameReader(input: InputStream) {
    private val inp = DataInputStream(input.buffered(64 * 1024))

    @Volatile var bytesRead: Long = 0
        private set

    /** Blocks for the next frame. Unknown frame types are skipped for forward compatibility. */
    fun read(): Frame {
        while (true) {
            val type = inp.read()
            if (type < 0) throw EOFException("Connection closed")
            val length = inp.readInt()
            if (length < 0 || length > Wire.MAX_FRAME_BYTES) throw ProtocolException("Bad frame length $length")
            bytesRead += 5 + length
            when (type) {
                FrameType.CONTROL -> {
                    val bytes = ByteArray(length).also { inp.readFully(it) }
                    return Frame.Control(Wire.decode(String(bytes, Charsets.UTF_8)))
                }
                FrameType.VIDEO_CONFIG -> {
                    require(length >= 7)
                    val codec = inp.readUnsignedByte(); val w = inp.readUnsignedShort(); val h = inp.readUnsignedShort()
                    val rot = inp.readUnsignedShort()
                    val csd = ByteArray(length - 7).also { inp.readFully(it) }
                    return Frame.VideoConfig(codec, w, h, rot, csd)
                }
                FrameType.VIDEO_FRAME -> {
                    require(length >= 9)
                    val pts = inp.readLong(); val key = inp.readUnsignedByte() and 1 == 1
                    val data = ByteArray(length - 9).also { inp.readFully(it) }
                    return Frame.VideoFrame(pts, key, data)
                }
                FrameType.AUDIO_CONFIG -> {
                    require(length >= 5)
                    val rate = inp.readInt(); val ch = inp.readUnsignedByte()
                    val asc = ByteArray(length - 5).also { inp.readFully(it) }
                    return Frame.AudioConfig(rate, ch, asc)
                }
                FrameType.AUDIO_FRAME -> {
                    require(length >= 8)
                    val pts = inp.readLong()
                    val data = ByteArray(length - 8).also { inp.readFully(it) }
                    return Frame.AudioFrame(pts, data)
                }
                FrameType.PING -> return Frame.Ping(inp.readLong())
                FrameType.PONG -> return Frame.Pong(inp.readLong())
                else -> { var left = length; while (left > 0) { val n = inp.skipBytes(left); if (n <= 0) { inp.readByte(); left-- } else left -= n } }
            }
        }
    }

    private fun require(ok: Boolean) { if (!ok) throw ProtocolException("Truncated frame") }
}
