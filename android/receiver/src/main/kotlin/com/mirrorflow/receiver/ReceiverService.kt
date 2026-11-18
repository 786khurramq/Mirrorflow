package com.mirrorflow.receiver

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mirrorflow.protocol.Wire
import com.mirrorflow.receiver.ui.MainActivity
import java.net.BindException

class ReceiverApp : Application() {
    val hub: ReceiverHub by lazy { ReceiverHub(this) }

    override fun onCreate() {
        super.onCreate()
        // Installs optional receiver modes for this build flavour (AirPlay in "airplay", nothing in "standard").
        com.mirrorflow.receiver.ext.ExtensionsInstaller.install(this)
    }
}

val Context.hub: ReceiverHub get() = (applicationContext as ReceiverApp).hub

/**
 * Keeps the receiver reachable: TLS control server, browser portal, mDNS advertisement and network monitoring.
 */
class ReceiverService : Service() {
    private lateinit var hub: ReceiverHub
    private var server: ControlServer? = null
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null
    private var advertisedName: String? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val main = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            hub.refreshPairing() // rotates expired QR tokens / PINs
            val name = hub.settings.current.receiverName
            if (name != advertisedName) readvertise()
            main.postDelayed(this, 15_000)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        hub = applicationContext.hub
        startInForeground()
        multicastLock = (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager)
            .createMulticastLock("mirrorflow-mdns").apply { setReferenceCounted(false); acquire() }
        startServers()
        watchNetwork()
        com.mirrorflow.receiver.ext.ReceiverExtensions.airPlay?.applySettings(startIfAuto = true)
        main.post(ticker)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            hub.disconnectAll()
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        unadvertise()
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        server?.stop()
        hub.portal?.stop(); hub.portal = null
        multicastLock?.release()
        hub.log("Receiver stopped")
        super.onDestroy()
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Receiver", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, ReceiverService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_logo)
            .setContentTitle("MirrorFlow is ready")
            .setContentText("Your phone can find this TV on the local network")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .setOngoing(true)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    private fun startServers() {
        try {
            server = ControlServer(hub).also { it.start() }
        } catch (e: Exception) {
            hub.setServerError("Could not start the receiver: ${e.message}")
        }
        hub.portal = try {
            PortalServer(hub, Wire.DEFAULT_PORTAL_PORT).also { it.start(30_000, true) }
        } catch (e: BindException) {
            PortalServer(hub, 0).also { it.start(30_000, true) }
        } catch (e: Exception) {
            hub.portalStartError = "The browser portal could not start: ${e.message}"
            hub.log(hub.portalStartError!!); null
        }
        hub.portal?.let { hub.portalPort = it.listeningPort }
        hub.refreshNetwork()
        hub.checkPortal()
        advertise()
    }

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { changed() }
            override fun onLost(network: Network) { changed() }
            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) { changed() }
            private fun changed() { main.post {
                val before = hub.net.value.ipv4
                hub.refreshNetwork()
                if (before != hub.net.value.ipv4) { hub.log("Network changed: ${hub.net.value.transport} ${hub.net.value.ipv4 ?: "offline"}"); readvertise(); hub.checkPortal() }
            } }
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    // ---- mDNS / NSD ----------------------------------------------------------------------------

    private fun advertise() {
        val s = hub.settings.current
        val info = NsdServiceInfo().apply {
            serviceName = s.receiverName
            serviceType = Wire.SERVICE_TYPE
            port = hub.controlPort
            setAttribute("v", Wire.PROTOCOL_VERSION.toString())
            setAttribute("id", s.receiverId)
            setAttribute("fp", hub.identity.fingerprint)
            setAttribute("pp", hub.portalPort.toString())
            setAttribute("md", Build.MODEL.take(40))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(si: NsdServiceInfo) { hub.log("Advertised as \"${si.serviceName}\" on mDNS") }
            override fun onRegistrationFailed(si: NsdServiceInfo, code: Int) { hub.log("mDNS registration failed ($code). Phones can still connect by QR or IP.") }
            override fun onServiceUnregistered(si: NsdServiceInfo) {}
            override fun onUnregistrationFailed(si: NsdServiceInfo, code: Int) {}
        }
        nsd = getSystemService(NsdManager::class.java)
        runCatching { nsd!!.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onSuccess { nsdListener = listener; advertisedName = s.receiverName }
            .onFailure { hub.log("mDNS unavailable: ${it.message}") }
    }

    private fun unadvertise() {
        nsdListener?.let { l -> runCatching { nsd?.unregisterService(l) } }
        nsdListener = null
    }

    private fun readvertise() { unadvertise(); main.postDelayed({ advertise() }, 500) }

    companion object {
        private const val CHANNEL = "receiver"
        private const val NOTIFICATION_ID = 7
        const val ACTION_STOP = "com.mirrorflow.receiver.STOP"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, ReceiverService::class.java))
        fun stop(context: Context) = context.startService(Intent(context, ReceiverService::class.java).setAction(ACTION_STOP))
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val s = context.hub.settings.current
        if (s.startOnBoot) ReceiverService.start(context)
        else if (s.airplayEnabled && s.airplayAutoStart) com.mirrorflow.receiver.ext.ReceiverExtensions.airPlay?.applySettings(startIfAuto = true)
    }
}
