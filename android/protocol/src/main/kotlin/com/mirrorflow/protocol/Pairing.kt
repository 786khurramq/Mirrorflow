package com.mirrorflow.protocol

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate

/**
 * Contents of the receiver's QR code.
 *
 * Encoded as an http URL so the same QR works two ways:
 *  - the MirrorFlow app parses it and pairs natively over TLS;
 *  - a phone camera opens it in the browser, which loads the receiver's upload portal.
 *
 *   http://192.168.1.40:47801/#mf=1&n=Living%20Room&p=47800&s=<session>&k=<token>&f=<sha256>&x=<expiry>
 *
 * The fragment never leaves the phone when opened in a browser (fragments are not sent in HTTP requests),
 * and every credential in it is temporary: the token is single-use and expires with the session.
 * The certificate fingerprint is public by nature; it lets the sender pin the receiver's TLS key.
 */
data class PairingInfo(
    val name: String,
    val host: String,
    val port: Int,
    val portalPort: Int,
    val sessionId: String,
    val token: String,
    val fingerprint: String,
    val expiresAtEpochSec: Long,
) {
    /**
     * [browser] = true: http URL of the receiver's portal, so phone cameras open it in the browser.
     * [browser] = false: app-only mirrorflow:// URI, used while the portal is unavailable (no broken web link).
     * Parameters travel in the query string: some QR scanners and browsers drop #fragments.
     * Both forms are accepted by every MirrorFlow app version (parse() reads fragment or query).
     */
    fun toUri(browser: Boolean = true): String {
        fun e(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val scheme = if (browser) "http" else "mirrorflow"
        return "$scheme://$host:$portalPort/?mf=${Wire.PROTOCOL_VERSION}&n=${e(name)}&p=$port&s=${e(sessionId)}" +
            "&k=${e(token)}&f=$fingerprint&x=$expiresAtEpochSec"
    }

    fun isExpired(nowEpochSec: Long = System.currentTimeMillis() / 1000) = nowEpochSec >= expiresAtEpochSec

    companion object {
        /** Returns null if the text is not a MirrorFlow pairing code. */
        fun parse(text: String): PairingInfo? = runCatching {
            val uri = URI(text.trim())
            if (uri.scheme != "http" && uri.scheme != "https" && uri.scheme != "mirrorflow") return null
            val fragment = uri.rawFragment ?: uri.rawQuery ?: return null
            val params = fragment.split('&').mapNotNull {
                val i = it.indexOf('=')
                if (i <= 0) null else it.substring(0, i) to URLDecoder.decode(it.substring(i + 1), "UTF-8")
            }.toMap()
            if (params["mf"] == null) return null
            val host = uri.host ?: return null
            PairingInfo(
                name = params["n"] ?: host,
                host = host,
                port = params["p"]?.toInt() ?: Wire.DEFAULT_CONTROL_PORT,
                portalPort = if (uri.port > 0) uri.port else Wire.DEFAULT_PORTAL_PORT,
                sessionId = params["s"] ?: return null,
                token = params["k"] ?: return null,
                fingerprint = params["f"]?.lowercase()?.takeIf { Fingerprints.isValid(it) } ?: return null,
                expiresAtEpochSec = params["x"]?.toLong() ?: return null,
            )
        }.getOrNull()
    }
}

object Fingerprints {
    fun sha256(cert: X509Certificate): String = sha256(cert.encoded)

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun isValid(fp: String) = fp.length == 64 && fp.all { it in '0'..'9' || it in 'a'..'f' }

    /** Human-comparable security code shown on both TV and phone, e.g. "3F9A-61C2". */
    fun shortCode(fp: String): String = fp.take(8).uppercase().let { it.substring(0, 4) + "-" + it.substring(4) }
}

object Tokens {
    private val random = SecureRandom()

    fun random(bytes: Int = 16): String {
        val b = ByteArray(bytes).also { random.nextBytes(it) }
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    fun pin(digits: Int = 6): String = (1..digits).joinToString("") { random.nextInt(10).toString() }

    fun constantTimeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        return MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
    }
}

/**
 * Receiver-side pairing credentials: one QR session (single-use token) and one PIN.
 * Both rotate on use, on expiry, and after repeated PIN failures (with a lockout).
 */
class PairingCredentials(
    private val qrLifetimeSec: Long = 300,
    private val pinLifetimeSec: Long = 600,
    private val maxPinFailures: Int = 5,
    private val lockoutSec: Long = 30,
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    data class Snapshot(val sessionId: String, val token: String, val pin: String, val expiresAt: Long, val lockedUntil: Long)

    sealed class Result {
        data object Ok : Result()
        data class Fail(val code: String, val reason: String) : Result()
    }

    private var sessionId = ""
    private var token = ""
    private var qrExpiresAt = 0L
    private var pin = ""
    private var pinExpiresAt = 0L
    private var failures = 0
    private var lockedUntil = 0L
    private val listeners = mutableListOf<(Snapshot) -> Unit>()

    init { rotateQr(); rotatePin() }

    @Synchronized fun snapshot(): Snapshot {
        val now = clock()
        if (now >= qrExpiresAt) rotateQr()
        if (now >= pinExpiresAt) rotatePin()
        return Snapshot(sessionId, token, pin, qrExpiresAt, lockedUntil)
    }

    fun addListener(l: (Snapshot) -> Unit) { synchronized(this) { listeners += l } }

    @Synchronized fun verifyQr(session: String?, presented: String?): Result {
        if (clock() >= qrExpiresAt) { rotateQr(); return Result.Fail("expired", "This QR code has expired. Scan the new code on the TV.") }
        if (!Tokens.constantTimeEquals(session, sessionId) || !Tokens.constantTimeEquals(presented, token))
            return Result.Fail("expired", "This QR code is no longer valid. Scan the code currently on the TV.")
        rotateQr() // single use
        return Result.Ok
    }

    @Synchronized fun verifyPin(presented: String?): Result {
        val now = clock()
        if (now < lockedUntil) return Result.Fail("locked", "Too many wrong PINs. Try again in ${lockedUntil - now}s.")
        if (now >= pinExpiresAt) rotatePin()
        if (!Tokens.constantTimeEquals(presented?.trim(), pin)) {
            failures++
            if (failures >= maxPinFailures) {
                failures = 0
                lockedUntil = now + lockoutSec
                rotatePin()
                return Result.Fail("locked", "Too many wrong PINs. A new PIN will be shown on the TV in ${lockoutSec}s.")
            }
            return Result.Fail("bad_pin", "Incorrect PIN. Check the PIN on the TV screen.")
        }
        failures = 0
        rotatePin()
        return Result.Ok
    }

    @Synchronized fun rotateAll() { rotateQr(); rotatePin() }

    private fun rotateQr() {
        sessionId = Tokens.random(9)
        token = Tokens.random(16)
        qrExpiresAt = clock() + qrLifetimeSec
        notifyListeners()
    }

    private fun rotatePin() {
        pin = Tokens.pin()
        pinExpiresAt = clock() + pinLifetimeSec
        notifyListeners()
    }

    private fun notifyListeners() {
        if (sessionId.isEmpty() || pin.isEmpty()) return
        val snap = Snapshot(sessionId, token, pin, qrExpiresAt, lockedUntil)
        listeners.toList().forEach { it(snap) }
    }
}
