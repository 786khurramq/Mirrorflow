package com.mirrorflow.sender

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class Check(val title: String, val status: Status, val detail: String) {
    enum class Status { Ok, Warn, Fail, Info }
}

/** Local network checks that explain the usual reasons a phone can't find or stream to a TV. */
object Diagnostics {
    data class LocalNet(val ip: String?, val prefix: Int, val wifi: Boolean, val ethernet: Boolean, val cellularOnly: Boolean,
                        val vpn: Boolean, val linkMbps: Int, val rssi: Int?)

    @Suppress("DEPRECATION")
    fun localNet(context: Context): LocalNet {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        var ip: String? = null; var prefix = 24; var wifi = false; var eth = false; var vpn = false; var cell = false
        for (n in cm.allNetworks) {
            val caps = cm.getNetworkCapabilities(n) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) vpn = true
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) cell = true
            val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val isEth = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            if (!isWifi && !isEth) continue
            wifi = wifi || isWifi; eth = eth || isEth
            cm.getLinkProperties(n)?.linkAddresses?.firstOrNull { it.address is Inet4Address }?.let { ip = it.address.hostAddress; prefix = it.prefixLength }
        }
        val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val info = runCatching { wm.connectionInfo }.getOrNull()
        return LocalNet(ip, prefix, wifi, eth, cell && !wifi && !eth, vpn, info?.linkSpeed ?: -1, info?.rssi?.takeIf { wifi })
    }

    fun sameSubnet(a: String, b: String, prefix: Int): Boolean = runCatching {
        val x = InetAddress.getByName(a).address; val y = InetAddress.getByName(b).address
        val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
        val xi = ((x[0].toInt() and 255) shl 24) or ((x[1].toInt() and 255) shl 16) or ((x[2].toInt() and 255) shl 8) or (x[3].toInt() and 255)
        val yi = ((y[0].toInt() and 255) shl 24) or ((y[1].toInt() and 255) shl 16) or ((y[2].toInt() and 255) shl 8) or (y[3].toInt() and 255)
        (xi and mask) == (yi and mask)
    }.getOrDefault(true)

    fun tcpConnectMs(host: String, port: Int): Int? = runCatching {
        Socket().use { s -> val t = System.nanoTime(); s.connect(InetSocketAddress(host, port), 2500); ((System.nanoTime() - t) / 1_000_000).toInt() }
    }.getOrNull()

    /** Blocking; call off the main thread. */
    fun run(context: Context, hub: SenderHub): List<Check> {
        val out = mutableListOf<Check>()
        val n = localNet(context)
        out += when {
            n.ip != null && n.wifi -> Check("Wi-Fi", Check.Status.Ok, "Connected · ${n.ip}/${n.prefix}" + (if (n.linkMbps > 0) " · link ${n.linkMbps} Mbps" else "") + (n.rssi?.let { " · signal $it dBm" } ?: ""))
            n.ip != null && n.ethernet -> Check("Network", Check.Status.Ok, "Ethernet · ${n.ip}")
            n.cellularOnly -> Check("Wi-Fi", Check.Status.Fail, "You're on mobile data. Connect to the same Wi-Fi network as the TV.")
            else -> Check("Wi-Fi", Check.Status.Fail, "Not connected to a local network.")
        }
        if (n.rssi != null && n.rssi < -72) out += Check("Signal strength", Check.Status.Warn, "Weak Wi-Fi (${n.rssi} dBm). Move closer to the router or use 5 GHz for smooth mirroring.")
        if (n.linkMbps in 1..119) out += Check("Link speed", Check.Status.Warn, "${n.linkMbps} Mbps link. Use Smooth or Balanced quality, or 5 GHz Wi-Fi.")
        if (n.vpn) out += Check("VPN", Check.Status.Warn, "A VPN is active. Many VPNs block local network traffic: allow LAN access or pause the VPN.")

        val found = hub.discovery.found.value
        out += if (found.isNotEmpty()) Check("Receiver discovery (mDNS)", Check.Status.Ok, "${found.size} receiver(s) found: ${found.joinToString { it.name }}")
        else Check("Receiver discovery (mDNS)", Check.Status.Warn, "No receivers found yet. Open MirrorFlow Receiver on the TV. If it still doesn't appear, your router may block multicast (common on mesh, guest and \"AP isolation\" networks): use the QR code or enter the TV's IP address.")

        val targets = (hub.connected().map { it.target.name to it.target.host } + found.map { it.name to it.host } +
            hub.settings.current.known.map { it.name to it.host }).distinctBy { it.second }.take(4)
        for ((name, host) in targets) {
            if (n.ip != null && !sameSubnet(n.ip, host, n.prefix))
                out += Check("$name subnet", Check.Status.Warn, "$host is on a different subnet from this phone (${n.ip}/${n.prefix}). Routers often block casting between subnets or bands.")
            val port = found.firstOrNull { it.host == host }?.port ?: hub.settings.current.known.firstOrNull { it.host == host }?.port ?: 47800
            val ms = tcpConnectMs(host, port)
            out += if (ms != null) Check("Reach $name", Check.Status.Ok, "$host:$port answered in $ms ms")
            else Check("Reach $name", Check.Status.Fail, "$host:$port did not answer. Check that the receiver is open, both devices are on the same network, and the router has no client/AP isolation.")
        }
        for (c in hub.connected()) {
            val rtt = c.rttMs.value
            out += Check("Round trip to ${c.target.name}", when { rtt == 0 -> Check.Status.Info; rtt < 30 -> Check.Status.Ok; rtt < 80 -> Check.Status.Warn; else -> Check.Status.Fail },
                if (rtt == 0) "Measuring…" else "$rtt ms" + if (rtt >= 80) ". High latency: try Smooth mode, 5 GHz Wi-Fi or Ethernet for the TV." else "")
        }
        out += Check("Video encoders", Check.Status.Info, Encoders.describe().joinToString("\n").ifEmpty { "None found" })
        out += Check("Internet", Check.Status.Info, "Not required. MirrorFlow works entirely on your local network, with no cloud and no account.")
        return out
    }
}
