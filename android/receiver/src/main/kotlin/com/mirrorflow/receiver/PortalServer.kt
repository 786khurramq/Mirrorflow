package com.mirrorflow.receiver

import android.webkit.MimeTypeMap
import com.mirrorflow.protocol.PairingCredentials
import com.mirrorflow.protocol.Tokens
import fi.iki.elonen.NanoHTTPD
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap

/**
 * Local browser portal: upload photos, videos, music and other files to the TV from any phone browser,
 * and control playback. Not a screen-mirroring path (browsers cannot capture and stream a phone's screen).
 *
 * Security model:
 *  - Only clients on private/link-local addresses are served.
 *  - A browser gets a portal session by presenting the single-use QR token (from the URL fragment, which the
 *    browser never sends in a request) AND by being approved on the TV. Sessions expire after 30 minutes idle.
 *  - Apps get a portal token in their Welcome message; it dies with their control session.
 *  - Plain HTTP is used because browsers reject self-signed HTTPS certificates with full-page warnings;
 *    the session token protects against other LAN clients, not against an attacker sniffing the Wi-Fi.
 */
class PortalServer(private val hub: ReceiverHub, port: Int) : NanoHTTPD(port) {
    private data class Grant(val label: String, val sessionId: String?, @Volatile var expiresAt: Long)
    private val grants = ConcurrentHashMap<String, Grant>()
    private val uploadsInProgress = ConcurrentHashMap.newKeySet<String>()

    fun issueToken(sessionId: String, label: String): String {
        val t = Tokens.random(18)
        grants[t] = Grant(label, sessionId, Long.MAX_VALUE)
        return t
    }

    fun revokeForSession(sessionId: String) { grants.entries.removeIf { it.value.sessionId == sessionId } }
    fun revokeAll() = grants.clear()

    private fun grant(session: IHTTPSession): Grant? {
        val token = session.headers["x-mf-token"] ?: session.parameters["k"]?.firstOrNull() ?: return null
        val g = grants[token] ?: return null
        val now = System.currentTimeMillis()
        if (now > g.expiresAt) { grants.remove(token); return null }
        if (g.sessionId == null) g.expiresAt = now + IDLE_MS
        return g
    }

    override fun serve(session: IHTTPSession): Response {
        val remote = runCatching { InetAddress.getByName(session.remoteIpAddress) }.getOrNull()
        if (remote == null || !(remote.isSiteLocalAddress || remote.isLinkLocalAddress || remote.isLoopbackAddress))
            return text(Response.Status.FORBIDDEN, "MirrorFlow portal is only available on the local network.")
        val s = hub.settings.current
        if (!s.portalEnabled || s.privacyMode) return text(Response.Status.FORBIDDEN, "The browser portal is turned off on this TV.")
        return try {
            route(session)
        } catch (e: Exception) {
            hub.log("Portal error: ${e.message}")
            json(Response.Status.INTERNAL_ERROR, """{"error":"${e.message?.replace("\"", "'")}"}""")
        }.apply {
            addHeader("Cache-Control", "no-store")
            addHeader("X-Content-Type-Options", "nosniff")
            addHeader("Referrer-Policy", "no-referrer")
        }
    }

    private fun route(session: IHTTPSession): Response {
        val path = session.uri
        val method = session.method
        if (method == Method.GET && (path == "/" || path == "/index.html")) {
            val html = hub.context.assets.open("portal.html").bufferedReader().readText()
            return newFixedLengthResponse(Response.Status.OK, "text/html; charset=utf-8", html).apply {
                addHeader("Content-Security-Policy", "default-src 'self'; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline'; img-src 'self' data:")
            }
        }
        if (method == Method.POST && path == "/api/session") return createSession(session)
        // Used by the receiver to verify the portal is really serving on its LAN address before showing the QR.
        if (method == Method.GET && path == "/healthz") return text(Response.Status.OK, HEALTH)

        val g = grant(session) ?: return json(Response.Status.UNAUTHORIZED, """{"error":"Session expired. Scan the QR code on the TV again."}""")
        return when {
            method == Method.GET && path == "/api/info" -> json(Response.Status.OK, buildJsonObject {
                put("name", hub.settings.current.receiverName)
                put("files", buildJsonArray {
                    hub.files.items.value.take(30).forEach { add(buildJsonObject { put("id", it.id); put("name", it.name); put("mime", it.mime); put("size", it.size) }) }
                })
            }.toString())
            method == Method.POST && path == "/api/upload" -> upload(session, g)
            method == Method.POST && path == "/api/play" -> {
                val item = hub.files.find(session.parameters["id"]?.firstOrNull() ?: "") ?: return json(Response.Status.NOT_FOUND, """{"error":"Not found"}""")
                hub.cast.playLocal(item); ok()
            }
            method == Method.POST && path == "/api/control" -> {
                val cmd = session.parameters["cmd"]?.firstOrNull() ?: return json(Response.Status.BAD_REQUEST, """{"error":"cmd"}""")
                if (cmd !in setOf("play", "pause", "toggle", "next", "prev", "stop", "fit")) return json(Response.Status.BAD_REQUEST, """{"error":"cmd"}""")
                hub.cast.commandFromNetwork(com.mirrorflow.protocol.CastCommand(cmd, session.parameters["value"]?.firstOrNull()?.toDoubleOrNull()))
                ok()
            }
            method == Method.POST && path == "/api/logout" -> {
                grants.remove(session.headers["x-mf-token"]); ok()
            }
            else -> json(Response.Status.NOT_FOUND, """{"error":"Not found"}""")
        }
    }

    /** Either the QR credentials (s + k) or the PIN shown on the TV (for a manually typed address). */
    @Serializable private data class SessionReq(val s: String? = null, val k: String? = null, val pin: String? = null, val device: String = "Browser")

    private fun createSession(session: IHTTPSession): Response {
        val body = readBody(session, 4096)
        val req = runCatching { Json { ignoreUnknownKeys = true }.decodeFromString(SessionReq.serializer(), body) }.getOrNull()
            ?: return json(Response.Status.BAD_REQUEST, """{"error":"Bad request"}""")
        val check = if (req.pin != null) hub.credentials.verifyPin(req.pin) else hub.credentials.verifyQr(req.s, req.k)
        when (val r = check) {
            is PairingCredentials.Result.Fail -> return json(Response.Status.UNAUTHORIZED, """{"error":"${r.reason}"}""")
            PairingCredentials.Result.Ok -> Unit
        }
        val label = req.device.take(40).ifBlank { "Browser" }
        val decision = hub.requestApproval(label, "browser", "upload", session.remoteIpAddress, viaPortal = true)
        if (decision != Decision.AllowOnce && decision != Decision.AlwaysAllow)
            return json(Response.Status.FORBIDDEN, """{"error":"${if (decision == Decision.Timeout) "No one accepted on the TV." else "Declined on the TV."}"}""")
        hub.history.record("browser:${session.remoteIpAddress}", label, "browser", "connected")
        val token = Tokens.random(18)
        grants[token] = Grant(label, null, System.currentTimeMillis() + IDLE_MS)
        hub.log("Browser portal session for ${session.remoteIpAddress}")
        return json(Response.Status.OK, buildJsonObject { put("token", token); put("name", hub.settings.current.receiverName) }.toString())
    }

    private fun upload(session: IHTTPSession, g: Grant): Response {
        val length = session.headers["content-length"]?.toLongOrNull() ?: return json(Response.Status.LENGTH_REQUIRED, """{"error":"Length required"}""")
        if (length > MAX_UPLOAD) return json(Response.Status.PAYLOAD_TOO_LARGE, """{"error":"File is larger than 8 GB"}""")
        if (hub.files.dir.usableSpace < length + 200L * 1024 * 1024) return json(Response.Status.PAYLOAD_TOO_LARGE, """{"error":"Not enough free space on the TV"}""")
        val rawName = session.parameters["name"]?.firstOrNull()?.substringAfterLast('/')?.take(120)?.ifBlank { null } ?: "file"
        val mime = session.parameters["mime"]?.firstOrNull()?.takeIf { it.contains('/') }
            ?: MimeTypeMap.getSingleton().getMimeTypeFromExtension(rawName.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"
        val play = session.parameters["play"]?.firstOrNull() == "1"
        val id = Tokens.random(9)
        val target = File(hub.files.dir, id)
        uploadsInProgress += id
        try {
            target.outputStream().buffered(256 * 1024).use { out ->
                val input = session.inputStream
                val buf = ByteArray(256 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) throw IOException("Upload cancelled")
                    out.write(buf, 0, n); left -= n
                }
            }
        } catch (e: IOException) {
            target.delete()
            hub.log("Upload of $rawName stopped: ${e.message}")
            return json(Response.Status.BAD_REQUEST, """{"error":"Upload cancelled"}""")
        } finally { uploadsInProgress -= id }
        val item = ReceivedFiles.Item(id, rawName, mime, length, g.label, System.currentTimeMillis())
        hub.files.add(item)
        hub.log("Received $rawName (${length / 1024} KB) from ${g.label}")
        if (play && (mime.startsWith("image/") || mime.startsWith("video/") || mime.startsWith("audio/"))) hub.cast.playLocal(item)
        return json(Response.Status.OK, buildJsonObject { put("id", id); put("name", rawName); put("mime", mime) }.toString())
    }

    private fun readBody(session: IHTTPSession, max: Int): String {
        val len = (session.headers["content-length"]?.toIntOrNull() ?: 0).coerceAtMost(max)
        val buf = ByteArray(len); var off = 0
        while (off < len) { val n = session.inputStream.read(buf, off, len - off); if (n < 0) break; off += n }
        return String(buf, 0, off, Charsets.UTF_8)
    }

    private fun ok() = json(Response.Status.OK, """{"ok":true}""")
    private fun json(status: Response.Status, body: String) = newFixedLengthResponse(status, "application/json", body)
    private fun text(status: Response.Status, body: String) = newFixedLengthResponse(status, "text/plain; charset=utf-8", body)

    companion object {
        const val IDLE_MS = 30 * 60_000L
        const val MAX_UPLOAD = 8L * 1024 * 1024 * 1024
        const val HEALTH = "mirrorflow-portal"
    }
}
