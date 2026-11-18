package com.mirrorflow.receiver.ext

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlinx.coroutines.flow.StateFlow

/**
 * Optional receiver modes that live outside MirrorFlow's own protocol.
 *
 * The receiver's main code only talks to these interfaces. The implementation is installed by the build
 * flavour: the "airplay" flavour plugs in the GPL-3.0 AirPlay module, the "standard" flavour installs nothing
 * (MirrorFlow behaves exactly as before). See src/airplay and src/standard.
 */
object ReceiverExtensions {
    @Volatile var airPlay: AirPlayExtension? = null
}

/** UI-facing snapshot of the AirPlay receiver (mirrors the engine's status without depending on it). */
data class AirPlayUi(
    val state: State = State.Stopped,
    val error: String? = null,
    val name: String = "",
    val port: Int = 0,
    val advertised: Boolean = false,
    val connections: Int = 0,
    val mirroring: Boolean = false,
    val audioOnly: Boolean = false,
    val pin: String? = null,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val audioCodec: String = "",
    val decoders: String = "",
) {
    enum class State { Stopped, Starting, Running, Error }
    val active get() = mirroring || audioOnly
}

data class AirPlayVideoStats(val fps: Int, val bitrateBps: Long, val codec: String, val dropped: Long, val jitterUs: Long)

interface AirPlayExtension {
    val status: StateFlow<AirPlayUi>
    val log: StateFlow<List<String>>

    /** Start or stop according to the saved settings (enabled + auto-start). */
    fun applySettings(startIfAuto: Boolean)
    fun start()
    fun stop()
    /** Restart the server: applies changed settings and disconnects the current Apple device. */
    fun restart()
    fun videoStats(): AirPlayVideoStats

    /** Full-screen AirPlay video. aspect: 0 fit, 1 fill, 2 stretch. */
    @Composable fun VideoSurface(modifier: Modifier, aspect: Int)
}
