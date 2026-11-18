package com.mirrorflow.sender

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.OpenableColumns
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mirrorflow.protocol.CastCommand
import com.mirrorflow.protocol.CastItem
import com.mirrorflow.protocol.CastLoad
import com.mirrorflow.protocol.Tokens
import com.mirrorflow.sender.ui.MainActivity
import fi.iki.elonen.NanoHTTPD
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.concurrent.thread

data class LocalMedia(val uri: Uri, val name: String, val mime: String, val size: Long)

fun Context.describe(uri: Uri): LocalMedia {
    var name = uri.lastPathSegment ?: "file"; var size = -1L
    runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getString(0)?.let { name = it }
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
    }
    return LocalMedia(uri, name, contentResolver.getType(uri) ?: "application/octet-stream", size)
}

/**
 * Serves the selected photos, videos and music from the phone to the TV over the LAN with HTTP range requests,
 * so the TV's own player and hardware decoders handle playback (better quality and battery than mirroring).
 * URLs contain a random per-cast token, and only the receiver's IP address is served.
 */
class CastServer(private val hub: SenderHub) {
    private var server: Server? = null
    @Volatile private var token = ""
    @Volatile private var items: List<LocalMedia> = emptyList()
    @Volatile private var target: ReceiverConnection? = null
    @Volatile private var lastLoad: CastLoad? = null

    private inner class Server : NanoHTTPD(0) {
        override fun serve(session: IHTTPSession): Response {
            val t = target
            if (t == null || session.remoteIpAddress != t.target.host)
                return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "Forbidden")
            val parts = session.uri.trim('/').split('/')
            if (parts.size < 3 || parts[0] != "c" || !Tokens.constantTimeEquals(parts[1], token))
                return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            val item = items.getOrNull(parts[2].toIntOrNull() ?: -1) ?: return newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "Not found")
            return serveItem(session, item)
        }
    }

    private fun serveItem(session: NanoHTTPD.IHTTPSession, item: LocalMedia): NanoHTTPD.Response {
        val afd = hub.context.contentResolver.openAssetFileDescriptor(item.uri, "r")
            ?: return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, "text/plain", "Gone")
        val total = if (afd.length >= 0) afd.length else item.size
        val range = session.headers["range"]?.removePrefix("bytes=")?.split('-')
        val input: InputStream = afd.createInputStream()
        if (total <= 0) return NanoHTTPD.newChunkedResponse(NanoHTTPD.Response.Status.OK, item.mime, input)
        var start = 0L; var end = total - 1
        if (range != null && range.size == 2) {
            start = range[0].toLongOrNull() ?: 0L
            end = range[1].toLongOrNull()?.coerceAtMost(total - 1) ?: (total - 1)
            if (start >= total || start > end) {
                input.close()
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.RANGE_NOT_SATISFIABLE, "text/plain", "").apply { addHeader("Content-Range", "bytes */$total") }
            }
            if (input is FileInputStream) input.channel.position(input.channel.position() + start) else input.skip(start)
        }
        val len = end - start + 1
        val partial = range != null
        return NanoHTTPD.newFixedLengthResponse(if (partial) NanoHTTPD.Response.Status.PARTIAL_CONTENT else NanoHTTPD.Response.Status.OK, item.mime, input, len).apply {
            addHeader("Accept-Ranges", "bytes")
            if (partial) addHeader("Content-Range", "bytes $start-$end/$total")
        }
    }

    @Synchronized private fun ensureServer(): Server = server ?: Server().also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, true); server = it }

    fun isCastingTo(c: ReceiverConnection) = target === c && lastLoad != null

    /** Starts a cast session on [c]. */
    fun cast(c: ReceiverConnection, media: List<LocalMedia>, index: Int, slideshowSec: Int) {
        val s = ensureServer()
        token = Tokens.random(16)
        items = media
        target = c
        val host = c.localAddress ?: throw IOException("No local network address")
        val load = CastLoad(media.mapIndexed { i, m ->
            CastItem("http://$host:${s.listeningPort}/c/$token/$i/${URLEncoder.encode(m.name, "UTF-8").replace("+", "%20")}", m.mime, m.name, m.size)
        }, index, 0, slideshowSec)
        lastLoad = load
        c.send(load)
        CastService.start(hub.context)
        hub.log("Casting ${media.size} item(s) to ${c.target.name}")
    }

    fun resend(c: ReceiverConnection) { lastLoad?.let { c.send(it) } }

    fun command(cmd: String, value: Double? = null) { target?.send(CastCommand(cmd, value)) }

    fun stop() {
        command("stop")
        target = null; lastLoad = null; items = emptyList(); token = ""
        server?.stop(); server = null
        CastService.stop(hub.context)
    }
}

/** Keeps the phone's media server alive while the TV streams from it, even with the screen off. */
class CastService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") { applicationContext.hub.castServer.stop(); stopSelf(); return START_NOT_STICKY }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("cast", "Media cast", NotificationManager.IMPORTANCE_LOW))
        val n: Notification = Notification.Builder(this, "cast")
            .setSmallIcon(R.drawable.ic_logo).setContentTitle("Casting to your TV")
            .setContentText("Keep MirrorFlow running while the TV plays your media")
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, "Stop",
                PendingIntent.getService(this, 1, Intent(this, CastService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)).build())
            .setOngoing(true).build()
        ServiceCompat.startForeground(this, 12, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE else 0)
        return START_NOT_STICKY
    }

    companion object {
        fun start(c: Context) = ContextCompat.startForegroundService(c, Intent(c, CastService::class.java))
        fun stop(c: Context) = c.stopService(Intent(c, CastService::class.java))
    }
}

/** File Share: uploads to the receiver's portal using the portal token from the control session. */
class FileUpload(private val hub: SenderHub, private val c: ReceiverConnection, private val file: LocalMedia, private val play: Boolean,
                 private val onProgress: (Long, Long) -> Unit, private val onDone: (String?) -> Unit) {
    @Volatile private var conn: HttpURLConnection? = null
    @Volatile private var cancelled = false

    fun start() = thread(name = "mf-upload", isDaemon = true) {
        val w = c.welcome
        val result = runCatching {
            if (w == null || w.portalPort == 0) error("File sharing is turned off on this TV (browser portal disabled or privacy mode).")
            val url = URL("http://${c.target.host}:${w.portalPort}/api/upload?name=${enc(file.name)}&mime=${enc(file.mime)}&play=${if (play) 1 else 0}")
            val size = file.size.takeIf { it >= 0 } ?: error("Unknown file size")
            val http = (url.openConnection() as HttpURLConnection).also { conn = it }
            http.requestMethod = "POST"; http.doOutput = true
            http.setFixedLengthStreamingMode(size)
            http.setRequestProperty("X-MF-Token", w.portalToken)
            http.setRequestProperty("Content-Type", "application/octet-stream")
            http.connectTimeout = 5000; http.readTimeout = 60_000
            hub.context.contentResolver.openInputStream(file.uri)!!.use { input ->
                http.outputStream.use { out ->
                    val buf = ByteArray(256 * 1024); var sent = 0L; var lastReport = 0L
                    while (!cancelled) {
                        val n = input.read(buf); if (n < 0) break
                        out.write(buf, 0, n); sent += n
                        val now = System.currentTimeMillis()
                        if (now - lastReport > 150) { onProgress(sent, size); lastReport = now }
                    }
                    if (cancelled) throw IOException("Cancelled")
                    onProgress(sent, size)
                }
            }
            val code = http.responseCode
            if (code != 200) error(http.errorStream?.bufferedReader()?.readText()?.substringAfter("\"error\":\"")?.substringBefore('"') ?: "HTTP $code")
        }
        conn?.disconnect()
        onDone(result.exceptionOrNull()?.let { if (cancelled) "Cancelled" else it.message ?: "Upload failed" })
    }

    fun cancel() { cancelled = true; runCatching { conn?.disconnect() } }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
}
