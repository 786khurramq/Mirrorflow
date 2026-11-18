package com.mirrorflow.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.net.ssl.SSLHandshakeException
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProtocolTest {
    @Test fun framesRoundTrip() {
        val buf = ByteArrayOutputStream()
        val w = FrameWriter(buf)
        val hello = Hello(deviceId = "d1", deviceName = "Galaxy", platform = "android", purpose = "mirror", auth = Auth("pin", pin = "123456"))
        w.write(Frame.Control(hello))
        w.write(Frame.VideoConfig(Codec.H264, 1920, 1080, 90, byteArrayOf(0, 0, 0, 1, 0x67)))
        w.writeVideo(1234, true, byteArrayOf(9, 0, 0, 0, 1, 0x65, 9), 1, 5)
        w.write(Frame.AudioConfig(48000, 2, byteArrayOf(0x11, 0x90.toByte())))
        w.write(Frame.AudioFrame(55, byteArrayOf(1, 2, 3)))
        w.write(Frame.Ping(42))
        w.send(RequestKeyframe)

        val r = FrameReader(ByteArrayInputStream(buf.toByteArray()))
        assertEquals(hello, (r.read() as Frame.Control).message)
        val vc = r.read() as Frame.VideoConfig
        assertEquals(listOf(1, 1920, 1080, 90, 5), listOf(vc.codec, vc.width, vc.height, vc.rotation, vc.csd.size))
        val vf = r.read() as Frame.VideoFrame
        assertEquals(1234, vf.ptsUs); assertTrue(vf.keyFrame); assertEquals(listOf<Byte>(0, 0, 0, 1, 0x65), vf.data.toList())
        val ac = r.read() as Frame.AudioConfig
        assertEquals(48000, ac.sampleRate); assertEquals(2, ac.channels)
        assertEquals(3, (r.read() as Frame.AudioFrame).data.size)
        assertEquals(Frame.Ping(42), r.read())
        assertEquals(RequestKeyframe, (r.read() as Frame.Control).message)
        assertEquals(buf.size().toLong(), r.bytesRead)
    }

    @Test fun messageJsonUsesTypeDiscriminator() {
        val json = Wire.encode(CastCommand("seek", 1500.0))
        assertTrue(json.contains("\"t\":\"cast.cmd\""), json)
        assertEquals(CastCommand("seek", 1500.0), Wire.decode(json))
        // Unknown fields from newer peers are ignored.
        assertEquals(Bye("x"), Wire.decode("""{"t":"bye","reason":"x","future":1}"""))
    }

    @Test fun pairingUriRoundTrip() {
        val fp = "a".repeat(64)
        val p = PairingInfo("Living Room TV", "192.168.1.40", 47800, 47801, "sess", "tok-_1", fp, 1_900_000_000)
        val uri = p.toUri()
        assertTrue(uri.startsWith("http://192.168.1.40:47801/?mf=1"), uri)
        assertEquals(p, PairingInfo.parse(uri))
        assertEquals(p, PairingInfo.parse(p.toUri(browser = false)))
        // Codes from receiver 1.0/1.1 (fragment form) still parse.
        assertEquals(p, PairingInfo.parse(uri.replace("/?mf=", "/#mf=")))
        assertNull(PairingInfo.parse("https://example.com/"))
        assertNull(PairingInfo.parse("not a url"))
    }

    @Test fun pinLockoutAndRotation() {
        var now = 1000L
        val c = PairingCredentials(maxPinFailures = 3, lockoutSec = 30, clock = { now })
        val pin = c.snapshot().pin
        assertIs<PairingCredentials.Result.Fail>(c.verifyPin("000000x"))
        assertIs<PairingCredentials.Result.Fail>(c.verifyPin("000000y"))
        val locked = c.verifyPin("000000z") as PairingCredentials.Result.Fail
        assertEquals("locked", locked.code)
        assertEquals("locked", (c.verifyPin(c.snapshot().pin) as PairingCredentials.Result.Fail).code)
        now += 31
        val fresh = c.snapshot().pin
        assertTrue(fresh.length == 6)
        assertEquals(PairingCredentials.Result.Ok, c.verifyPin(fresh))
        // PIN rotates after successful use
        if (c.snapshot().pin != fresh) assertIs<PairingCredentials.Result.Fail>(c.verifyPin(fresh))
        assertTrue(pin.all(Char::isDigit))
    }

    @Test fun qrTokenIsSingleUseAndExpires() {
        var now = 0L
        val c = PairingCredentials(qrLifetimeSec = 60, clock = { now })
        val s = c.snapshot()
        assertEquals(PairingCredentials.Result.Ok, c.verifyQr(s.sessionId, s.token))
        assertIs<PairingCredentials.Result.Fail>(c.verifyQr(s.sessionId, s.token))
        val s2 = c.snapshot()
        now += 61
        assertIs<PairingCredentials.Result.Fail>(c.verifyQr(s2.sessionId, s2.token))
    }

    @Test fun tlsPinningAcceptsMatchAndRejectsMismatch() {
        val pw = "pw".toCharArray()
        val ks = SelfSignedIdentity.generate("Test TV", pw)
        val fp = Fingerprints.sha256(SelfSignedIdentity.certificate(ks))
        val server = Tls.serverSocket(ks, pw, 0)
        val port = server.localPort
        thread(isDaemon = true) {
            repeat(2) {
                runCatching {
                    server.accept().use { s ->
                        val r = FrameReader(s.getInputStream()); val w = FrameWriter(s.getOutputStream())
                        val ping = r.read() as Frame.Ping
                        w.write(Frame.Pong(ping.timeNanos))
                    }
                }
            }
        }
        Tls.connect("127.0.0.1", port, PinningTrustManager(fp)).use { s ->
            FrameWriter(s.getOutputStream()).write(Frame.Ping(7))
            assertEquals(Frame.Pong(7), FrameReader(s.getInputStream()).read())
        }
        assertFailsWith<SSLHandshakeException> {
            Tls.connect("127.0.0.1", port, PinningTrustManager("b".repeat(64))).close()
        }
        server.close()
    }
}
