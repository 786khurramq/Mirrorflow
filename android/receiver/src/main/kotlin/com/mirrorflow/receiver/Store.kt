package com.mirrorflow.receiver

import android.content.Context
import android.os.Build
import android.provider.Settings as SystemSettings
import android.util.Log
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.protocol.SelfSignedIdentity
import com.mirrorflow.protocol.Tokens
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore

const val TAG = "MirrorFlowRx"

/** Receiver preferences. Exposed as a StateFlow so Compose and the server react to changes. */
class ReceiverSettings(context: Context) {
    @Serializable
    data class Values(
        val receiverName: String,
        val receiverId: String,
        val maxShortSide: Int = 1080,          // 720 | 1080 | 1440 | 2160
        val maxFps: Int = 60,                  // 30 | 60
        val maxBitrateMbps: Int = 20,          // 4..40
        val lowLatencyDecoder: Boolean = true,
        val alwaysAsk: Boolean = false,        // false: trusted devices connect without a prompt
        val startOnBoot: Boolean = false,
        val screensaverMinutes: Int = 5,       // 0 = off
        val portalEnabled: Boolean = true,
        val privacyMode: Boolean = false,
        val aspectMode: Int = 0,               // 0 fit, 1 fill, 2 stretch
        val audioEnabled: Boolean = true,
        // ---- Optional AirPlay receiver mode (only used by the "airplay" build flavour) ----
        val airplayEnabled: Boolean = false,
        val airplayName: String = "",           // empty = same as receiverName
        val airplayRequirePin: Boolean = false,
        val airplayAutoStart: Boolean = true,   // start with MirrorFlow and at boot while enabled
        val airplayResolution: String = "1920x1080", // 1280x720 | 1920x1080 | 3840x2160 | auto
        val airplayMaxFps: Int = 60,            // 30 | 60
        val airplayHevc: Int = 0,               // 0 auto, 1 off, 2 on
        val airplayAudio: Boolean = true,       // also accept AirPlay music (audio-only)
    )

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val _values = MutableStateFlow(load(context))
    val values: StateFlow<Values> = _values
    val current get() = _values.value

    private fun load(context: Context): Values {
        prefs.getString("v", null)?.let { s -> runCatching { return json.decodeFromString(Values.serializer(), s) } }
        val name = runCatching { SystemSettings.Global.getString(context.contentResolver, SystemSettings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: Build.MODEL
        return Values(receiverName = name, receiverId = Tokens.random(8)).also { save(it) }
    }

    fun update(block: (Values) -> Values) {
        val v = block(_values.value).let { it.copy(receiverName = it.receiverName.trim().take(40).ifEmpty { Build.MODEL }) }
        _values.value = v
        save(v)
    }

    private fun save(v: Values) = prefs.edit().putString("v", json.encodeToString(Values.serializer(), v)).apply()
}

/** The receiver's TLS identity. A new identity invalidates every trusted device (their pins no longer match). */
class Identity(private val context: Context) {
    private val file = File(context.filesDir, "identity.p12")
    private val prefs = context.getSharedPreferences("identity", Context.MODE_PRIVATE)

    lateinit var keyStore: KeyStore; private set
    lateinit var password: CharArray; private set
    lateinit var fingerprint: String; private set

    fun load(name: String) {
        val pw = prefs.getString("pw", null) ?: Tokens.random(24).also { prefs.edit().putString("pw", it).apply() }
        password = pw.toCharArray()
        val ks = runCatching {
            KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, password) } }
        }.getOrNull() ?: generate(name)
        keyStore = ks
        fingerprint = Fingerprints.sha256(SelfSignedIdentity.certificate(ks))
        Log.i(TAG, "Identity ${Fingerprints.shortCode(fingerprint)}")
    }

    fun regenerate(name: String) { file.delete(); keyStore = generate(name); fingerprint = Fingerprints.sha256(SelfSignedIdentity.certificate(keyStore)) }

    private fun generate(name: String): KeyStore {
        val ks = SelfSignedIdentity.generate(name.replace(Regex("[,=+<>#;\"\\\\]"), " "), password)
        file.outputStream().use { ks.store(it, password) }
        return ks
    }
}

/** Connection history and trusted devices. Device tokens are stored only as SHA-256 hashes. */
class History(context: Context) {
    @Serializable
    data class Device(
        val deviceId: String,
        val name: String,
        val platform: String,
        val firstSeen: Long,
        val lastSeen: Long,
        val connections: Int,
        val trustedTokenHash: String? = null,
        val lastResult: String = "",
    )

    private val prefs = context.getSharedPreferences("history", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(Device.serializer())
    private val _devices = MutableStateFlow(
        prefs.getString("devices", null)?.let { runCatching { Json.decodeFromString(serializer, it) }.getOrNull() } ?: emptyList()
    )
    val devices: StateFlow<List<Device>> = _devices

    @Synchronized fun record(deviceId: String, name: String, platform: String, result: String) {
        val now = System.currentTimeMillis()
        val list = _devices.value.toMutableList()
        val i = list.indexOfFirst { it.deviceId == deviceId }
        val d = if (i >= 0) list[i].copy(name = name, platform = platform, lastSeen = now,
            connections = list[i].connections + if (result == "connected") 1 else 0, lastResult = result)
        else Device(deviceId, name, platform, now, now, if (result == "connected") 1 else 0, null, result)
        if (i >= 0) list[i] = d else list.add(0, d)
        save(list.sortedByDescending { it.lastSeen }.take(50))
    }

    /** Issues a new device token and returns it (the raw token is never stored). */
    @Synchronized fun trust(deviceId: String): String {
        val token = Tokens.random(24)
        save(_devices.value.map { if (it.deviceId == deviceId) it.copy(trustedTokenHash = Fingerprints.sha256(token.toByteArray())) else it })
        return token
    }

    fun isTrusted(deviceId: String, token: String?): Boolean {
        if (token == null) return false
        val hash = _devices.value.firstOrNull { it.deviceId == deviceId }?.trustedTokenHash ?: return false
        return Tokens.constantTimeEquals(hash, Fingerprints.sha256(token.toByteArray()))
    }

    @Synchronized fun revoke(deviceId: String) = save(_devices.value.map { if (it.deviceId == deviceId) it.copy(trustedTokenHash = null) else it })
    @Synchronized fun forget(deviceId: String) = save(_devices.value.filterNot { it.deviceId == deviceId })
    @Synchronized fun revokeAll() = save(_devices.value.map { it.copy(trustedTokenHash = null) })
    @Synchronized fun clear() = save(emptyList())

    private fun save(list: List<Device>) {
        _devices.value = list
        prefs.edit().putString("devices", Json.encodeToString(serializer, list)).apply()
    }
}

/** Files received through the browser portal or the File Share screen of the mobile app. */
class ReceivedFiles(context: Context) {
    @Serializable
    data class Item(val id: String, val name: String, val mime: String, val size: Long, val from: String, val time: Long)

    val dir = File(context.filesDir, "received").apply { mkdirs() }
    private val index = File(dir, ".index.json")
    private val serializer = ListSerializer(Item.serializer())
    private val _items = MutableStateFlow(
        runCatching { Json.decodeFromString(serializer, index.readText()) }.getOrNull()?.filter { file(it).exists() } ?: emptyList()
    )
    val items: StateFlow<List<Item>> = _items

    fun file(item: Item) = File(dir, item.id)
    fun find(id: String) = _items.value.firstOrNull { it.id == id }

    @Synchronized fun add(item: Item) { _items.value = listOf(item) + _items.value; persist() }
    @Synchronized fun delete(id: String) { find(id)?.let { file(it).delete() }; _items.value = _items.value.filterNot { it.id == id }; persist() }
    @Synchronized fun clear() { _items.value.forEach { file(it).delete() }; _items.value = emptyList(); persist() }

    private fun persist() = runCatching { index.writeText(Json.encodeToString(serializer, _items.value)) }
}
