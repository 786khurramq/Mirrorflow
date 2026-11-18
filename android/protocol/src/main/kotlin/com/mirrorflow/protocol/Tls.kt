package com.mirrorflow.protocol

import java.math.BigInteger
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * TLS for the control/stream channel.
 *
 * Receivers have a self-signed P-256 certificate generated on first launch. Senders do not use CA
 * validation; instead they pin the certificate's SHA-256 fingerprint:
 *  - QR pairing: the fingerprint comes from the QR code (fully authenticated);
 *  - mDNS/manual + PIN: trust-on-first-use, with a security code shown on TV and phone to compare;
 *  - later connections: the stored fingerprint must match, otherwise the connection is refused.
 */
class PinningTrustManager(private val expected: String?) : X509TrustManager {
    @Volatile var seenFingerprint: String? = null
        private set

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("No server certificate")
        val fp = Fingerprints.sha256(leaf)
        seenFingerprint = fp
        if (expected != null && !Tokens.constantTimeEquals(expected.lowercase(), fp))
            throw CertificateException("Receiver identity changed (expected ${Fingerprints.shortCode(expected)}, got ${Fingerprints.shortCode(fp)})")
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
        throw CertificateException("Client certificates are not used")

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}

object Tls {
    private val PROTOCOLS = arrayOf("TLSv1.3", "TLSv1.2")

    fun connect(host: String, port: Int, trust: PinningTrustManager, timeoutMs: Int = 5000): SSLSocket {
        val ctx = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        val raw = Socket()
        try {
            raw.tcpNoDelay = true
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            val ssl = ctx.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            ssl.enabledProtocols = PROTOCOLS.filter { it in ssl.supportedProtocols }.toTypedArray()
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            ssl.soTimeout = 0
            return ssl
        } catch (t: Throwable) {
            runCatching { raw.close() }
            throw t
        }
    }

    fun serverSocket(keyStore: KeyStore, password: CharArray, port: Int): SSLServerSocket {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keyStore, password) }
        val ctx = SSLContext.getInstance("TLS").apply { init(kmf.keyManagers, null, SecureRandom()) }
        val ss = ctx.serverSocketFactory.createServerSocket() as SSLServerSocket
        ss.reuseAddress = true
        ss.bind(InetSocketAddress(port), 8)
        ss.enabledProtocols = PROTOCOLS.filter { it in ss.supportedProtocols }.toTypedArray()
        ss.needClientAuth = false
        return ss
    }
}

/** Generates the receiver's self-signed identity. Requires BouncyCastle (bcpkix) on the classpath. */
object SelfSignedIdentity {
    const val ALIAS = "mirrorflow"

    fun generate(commonName: String, password: CharArray): KeyStore {
        val kpg = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }
        val kp = kpg.generateKeyPair()
        val name = org.bouncycastle.asn1.x500.X500Name("CN=$commonName,O=MirrorFlow Receiver")
        val now = System.currentTimeMillis()
        val builder = org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder(
            name, BigInteger(64, SecureRandom()).abs().add(BigInteger.ONE),
            Date(now - 86_400_000L), Date(now + 3650L * 86_400_000L), name, kp.public,
        )
        val signer = org.bouncycastle.operator.jcajce.JcaContentSignerBuilder("SHA256withECDSA").build(kp.private)
        val cert = org.bouncycastle.cert.jcajce.JcaX509CertificateConverter().getCertificate(builder.build(signer))
        return KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(ALIAS, kp.private, password, arrayOf(cert))
        }
    }

    fun certificate(ks: KeyStore): X509Certificate = ks.getCertificate(ALIAS) as X509Certificate
}
