/*
 * MirrorFlow AirPlay service. Copyright (C) 2026 MirrorFlow contributors. GPL-3.0 (see module LICENSE).
 */
package com.mirrorflow.airplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.net.Inet4Address

/** Process-wide AirPlay engine and the configuration the service should run with. */
object AirPlay {
    @Volatile private var engineInstance: AirPlayEngine? = null
    fun engine(context: Context): AirPlayEngine =
        engineInstance ?: synchronized(this) { engineInstance ?: AirPlayEngine(context.applicationContext).also { engineInstance = it } }

    /** Supplied by the host app (MirrorFlow receiver settings). */
    @Volatile var configProvider: (() -> AirPlayConfig)? = null
    /** Notification small icon from the host app. */
    @Volatile var notificationIcon: Int = android.R.drawable.ic_menu_share
    /** Activity to open from the notification. */
    @Volatile var launchActivity: Class<*>? = null
}

/**
 * Foreground service hosting the AirPlay receiver. Fully independent of MirrorFlow's own receiver service:
 * starting or stopping one never touches the other. Stopping this service stops the native server and
 * removes its mDNS records, so nothing keeps running when AirPlay is turned off.
 */
class AirPlayService : Service() {
    private lateinit var engine: AirPlayEngine
    private lateinit var worker: HandlerThread
    private lateinit var bg: Handler
    private var wakeLock: PowerManager.WakeLock? = null
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private var lastIp: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        engine = AirPlay.engine(this)
        worker = HandlerThread("mf-airplay").apply { start() }
        bg = Handler(worker.looper)
        foreground()
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mirrorflow:airplay").apply { acquire() }
        watchNetwork()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_RESTART -> bg.post { engine.stop(); startEngine() }
            else -> bg.post { if (!engine.isRunning) startEngine() }
        }
        return START_NOT_STICKY
    }

    private fun startEngine() {
        val config = AirPlay.configProvider?.invoke() ?: AirPlayConfig(name = "MirrorFlow")
        if (!engine.start(config)) {
            // Leave the error visible in the UI, but don't keep a foreground service around for a dead server.
            stopSelf()
        }
    }

    override fun onDestroy() {
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        val done = java.util.concurrent.CountDownLatch(1)
        bg.post { engine.stop(); done.countDown() }
        done.await(3, java.util.concurrent.TimeUnit.SECONDS)
        worker.quitSafely()
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    /** Re-advertise on the new address when the TV changes network (Wi-Fi ↔ Ethernet, DHCP renew). */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        lastIp = currentIp(cm)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { check() }
            override fun onLost(network: Network) { check() }
            override fun onAvailable(network: Network) { check() }
            private fun check() {
                bg.postDelayed({
                    val ip = currentIp(cm)
                    if (ip != lastIp) {
                        engine.log("Network changed (${lastIp ?: "none"} → ${ip ?: "none"}), restarting AirPlay")
                        lastIp = ip
                        engine.stop()
                        if (ip != null) startEngine()
                    }
                }, 1500)
            }
        }
        cm.registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    private fun currentIp(cm: ConnectivityManager): String? =
        cm.getLinkProperties(cm.activeNetwork)?.linkAddresses?.map { it.address }
            ?.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "AirPlay receiver", NotificationManager.IMPORTANCE_LOW))
        val open = AirPlay.launchActivity?.let { PendingIntent.getActivity(this, 0, Intent(this, it), PendingIntent.FLAG_IMMUTABLE) }
        val stop = PendingIntent.getService(this, 1, Intent(this, AirPlayService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(AirPlay.notificationIcon)
            .setContentTitle("AirPlay receiver is on")
            .setContentText("iPhone and iPad can mirror to this TV from Control Centre")
            .apply { if (open != null) setContentIntent(open) }
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .setOngoing(true)
            .build()
        // connectedDevice only: Android 15 forbids starting mediaPlayback foreground services from BOOT_COMPLETED,
        // and AirPlay can auto-start at boot.
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    companion object {
        private const val CHANNEL = "airplay"
        private const val NOTIFICATION_ID = 21
        private const val ACTION_STOP = "com.mirrorflow.airplay.STOP"
        private const val ACTION_RESTART = "com.mirrorflow.airplay.RESTART"

        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, AirPlayService::class.java))
        /** Restart the server: applies new settings and disconnects the current Apple device. */
        fun restart(context: Context) = ContextCompat.startForegroundService(context, Intent(context, AirPlayService::class.java).setAction(ACTION_RESTART))
        fun stop(context: Context) { context.stopService(Intent(context, AirPlayService::class.java)) }
    }
}
