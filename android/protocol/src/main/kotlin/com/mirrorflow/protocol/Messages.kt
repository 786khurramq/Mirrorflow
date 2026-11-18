package com.mirrorflow.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

object Wire {
    const val PROTOCOL_VERSION = 1
    /** NSD/Bonjour service type. Android NSD uses "_mirrorflow._tcp", Bonjour "_mirrorflow._tcp.". */
    const val SERVICE_TYPE = "_mirrorflow._tcp"
    const val DEFAULT_CONTROL_PORT = 47800
    const val DEFAULT_PORTAL_PORT = 47801
    const val MAX_FRAME_BYTES = 8 * 1024 * 1024

    val json = Json {
        classDiscriminator = "t"
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(msg: Msg): String = json.encodeToString(Msg.serializer(), msg)
    fun decode(text: String): Msg = json.decodeFromString(Msg.serializer(), text)
}

@Serializable
sealed interface Msg

/** How the sender proves it may connect. Exactly one credential is used per hello. */
@Serializable
data class Auth(
    /** "qr" | "pin" | "trusted" | "resume" */
    val mode: String,
    val session: String? = null,
    val token: String? = null,
    val pin: String? = null,
    val deviceToken: String? = null,
    val resumeToken: String? = null,
)

@Serializable @SerialName("hello")
data class Hello(
    val v: Int = Wire.PROTOCOL_VERSION,
    val deviceId: String,
    val deviceName: String,
    /** "android" | "ios" | "browser" */
    val platform: String,
    /** "mirror" | "cast" | "control" */
    val purpose: String,
    val auth: Auth,
) : Msg

/** Receiver is waiting for the person at the TV to approve. */
@Serializable @SerialName("pending")
data class Pending(val timeoutSec: Int) : Msg

@Serializable @SerialName("welcome")
data class Welcome(
    val receiverName: String,
    val sessionId: String,
    /** Issued only when the TV user chose "Always allow". Stored by the sender, revocable on the TV. */
    val deviceToken: String? = null,
    /** Short-lived token for reconnects and for the iOS broadcast extension. */
    val resumeToken: String,
    val portalToken: String,
    val portalPort: Int,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxFps: Int,
    val maxBitrate: Int,
    val hevc: Boolean,
) : Msg

@Serializable @SerialName("reject")
data class Reject(
    /** "denied" | "timeout" | "bad_pin" | "locked" | "expired" | "busy" | "version" | "revoked" */
    val code: String,
    val reason: String,
) : Msg

@Serializable @SerialName("keyframe")
data object RequestKeyframe : Msg

@Serializable @SerialName("mirror.start")
data class MirrorStart(val width: Int, val height: Int, val fps: Int, val bitrate: Int, val codec: Int, val audio: Boolean) : Msg

@Serializable @SerialName("mirror.stop")
data object MirrorStop : Msg

/** Sent by the receiver about once per second while mirroring. */
@Serializable @SerialName("rstats")
data class ReceiverStats(
    val fps: Float,
    val kbps: Int,
    val decodeMs: Float,
    val dropped: Int,
    val width: Int,
    val height: Int,
    val decoder: String,
) : Msg

@Serializable
data class CastItem(val url: String, val mime: String, val title: String, val sizeBytes: Long = -1)

@Serializable @SerialName("cast.load")
data class CastLoad(val items: List<CastItem>, val index: Int = 0, val startMs: Long = 0, val slideshowSec: Int = 5) : Msg

/** cmd: play, pause, toggle, seek (value=ms), volume (0..1), next, prev, fit (0 fit, 1 fill, 2 stretch), slideshow (seconds, 0 = off), stop, jump (value=index) */
@Serializable @SerialName("cast.cmd")
data class CastCommand(val cmd: String, val value: Double? = null) : Msg

@Serializable @SerialName("cast.status")
data class CastStatus(
    /** idle | loading | playing | paused | ended | error */
    val state: String,
    val index: Int,
    val count: Int,
    val positionMs: Long,
    val durationMs: Long,
    val volume: Float,
    val title: String,
    val error: String? = null,
) : Msg

@Serializable @SerialName("bye")
data class Bye(val reason: String) : Msg
