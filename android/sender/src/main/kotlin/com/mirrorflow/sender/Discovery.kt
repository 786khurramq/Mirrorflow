package com.mirrorflow.sender

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.mirrorflow.protocol.Fingerprints
import com.mirrorflow.protocol.Wire
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.util.ArrayDeque
import java.util.concurrent.Executors

data class FoundReceiver(
    val serviceName: String,
    val name: String,
    val host: String,
    val port: Int,
    val portalPort: Int,
    val fingerprint: String?,
    val receiverId: String?,
    val model: String?,
    val lastSeen: Long,
)

/** mDNS / DNS-SD discovery of "_mirrorflow._tcp" receivers on the local network. */
class Discovery(private val context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val _found = MutableStateFlow<List<FoundReceiver>>(emptyList())
    val found = _found.asStateFlow()
    private val _status = MutableStateFlow("Idle")
    val status = _status.asStateFlow()
    private var listener: NsdManager.DiscoveryListener? = null
    private var lock: WifiManager.MulticastLock? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var users = 0
    private val executor = Executors.newSingleThreadExecutor()

    /** Reference-counted: every screen that shows receivers calls start/stop. */
    @Synchronized fun start() {
        if (users++ > 0) return
        if (lock == null) lock = (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createMulticastLock("mirrorflow-discovery").apply { setReferenceCounted(false); acquire() }
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) { _status.value = "Searching" }
            override fun onDiscoveryStopped(type: String) { _status.value = "Idle" }
            override fun onStartDiscoveryFailed(type: String, code: Int) { _status.value = "Discovery failed ($code)"; Log.w(TAG, "discovery failed $code") }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(info: NsdServiceInfo) = main.post { enqueue(info) }.let { }
            override fun onServiceLost(info: NsdServiceInfo) = main.post {
                _found.value = _found.value.filterNot { it.serviceName == info.serviceName }
            }.let { }
        }
        listener = l
        runCatching { nsd.discoverServices(Wire.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { _status.value = "Discovery unavailable: ${it.message}" }
    }

    @Synchronized fun stop() {
        if (--users > 0) return
        users = 0
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        lock?.release(); lock = null
    }

    /** Re-run discovery from scratch. */
    @Synchronized fun refresh() {
        if (users == 0) return
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        _found.value = emptyList()
        val u = users; users = 0; start(); users = u
    }

    private fun enqueue(info: NsdServiceInfo) {
        resolveQueue.add(info)
        resolveNext()
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (resolving) return
        val info = resolveQueue.pollFirst() ?: return
        resolving = true
        val cb = object : NsdManager.ResolveListener {
            override fun onResolveFailed(si: NsdServiceInfo, code: Int) = main.post {
                resolving = false
                if (code == NsdManager.FAILURE_ALREADY_ACTIVE) main.postDelayed({ enqueue(si) }, 300)
                resolveNext()
            }.let { }
            override fun onServiceResolved(si: NsdServiceInfo) = main.post { resolving = false; add(si); resolveNext() }.let { }
        }
        // resolveService is deprecated on API 34 in favour of registerServiceInfoCallback, but works on every
        // version we support and is the only API before 34.
        runCatching { nsd.resolveService(info, cb) }.onFailure { resolving = false; resolveNext() }
    }

    private fun add(si: NsdServiceInfo) {
        val host = if (Build.VERSION.SDK_INT >= 34) si.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress ?: si.hostAddresses.firstOrNull()?.hostAddress
        else @Suppress("DEPRECATION") si.host?.hostAddress
        host ?: return
        fun attr(k: String) = si.attributes[k]?.let { String(it, Charsets.UTF_8) }
        val fp = attr("fp")?.lowercase()?.takeIf { Fingerprints.isValid(it) }
        val r = FoundReceiver(si.serviceName, si.serviceName, host, si.port, attr("pp")?.toIntOrNull() ?: 0, fp, attr("id"), attr("md"), System.currentTimeMillis())
        _found.value = (_found.value.filterNot { it.serviceName == r.serviceName || (it.host == r.host && it.port == r.port) } + r).sortedBy { it.name.lowercase() }
    }
}
