package com.mirrorflow.sender

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.mirrorflow.protocol.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

const val TAG = "MirrorFlowTx"

enum class QualityMode(val label: String, val detail: String, val shortSide: Int, val fps: Int, val bitrateMbps: Int, val iFrameSec: Int) {
    Auto("Auto", "Adapts bitrate to your Wi-Fi in real time", 1080, 60, 10, 2),
    Smooth("Smooth / Low latency", "720p, short key-frame interval, lowest delay", 720, 60, 6, 1),
    Balanced("Balanced", "1080p at moderate bitrate", 1080, 60, 10, 2),
    High("High quality", "1080p at high bitrate for sharp text and video", 1080, 60, 20, 2),
}

@Serializable
data class KnownReceiver(
    val fingerprint: String,
    val name: String,
    val host: String,
    val port: Int,
    val portalPort: Int = 0,
    val deviceToken: String? = null,
    val lastConnected: Long = 0,
)

@Serializable
data class SenderPrefs(
    val deviceId: String,
    val deviceName: String,
    val theme: String = "dark",               // dark | light | system
    val quality: QualityMode = QualityMode.Auto,
    val resolution: Int = 0,                  // 0 = from quality mode, else 720 / 1080 / 1440
    val fps: Int = 0,                         // 0 = from quality mode, else 30 / 60
    val hevc: Boolean = false,
    val audio: Boolean = true,
    val keepScreenOn: Boolean = false,
    val known: List<KnownReceiver> = emptyList(),
)

class SenderSettings(context: Context) {
    private val prefs = context.getSharedPreferences("sender", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _v = MutableStateFlow(load(context))
    val values: StateFlow<SenderPrefs> = _v
    val current get() = _v.value

    private fun load(context: Context): SenderPrefs {
        prefs.getString("v", null)?.let { s -> runCatching { return json.decodeFromString(SenderPrefs.serializer(), s) } }
        val name = runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        return SenderPrefs(deviceId = Tokens.random(12), deviceName = name).also { save(it) }
    }

    @Synchronized fun update(block: (SenderPrefs) -> SenderPrefs) { val v = block(_v.value); _v.value = v; save(v) }

    fun known(fp: String?) = fp?.let { f -> current.known.firstOrNull { it.fingerprint == f } }

    fun remember(r: KnownReceiver) = update { p ->
        val old = p.known.firstOrNull { it.fingerprint == r.fingerprint }
        val merged = r.copy(deviceToken = r.deviceToken ?: old?.deviceToken)
        p.copy(known = (listOf(merged) + p.known.filterNot { it.fingerprint == r.fingerprint }).take(20))
    }

    fun forget(fp: String) = update { p -> p.copy(known = p.known.filterNot { it.fingerprint == fp }) }

    fun dropToken(fp: String) = update { p -> p.copy(known = p.known.map { if (it.fingerprint == fp) it.copy(deviceToken = null) else it }) }

    private fun save(v: SenderPrefs) = prefs.edit().putString("v", json.encodeToString(SenderPrefs.serializer(), v)).apply()
}
