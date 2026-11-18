package com.mirrorflow.protocol

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Frames produced by the iOS Swift encoder (ios/Shared/MFProtocol.swift) must decode on the Android receiver. */
class SwiftInteropTest {
    @Test fun decodesFramesEncodedBySwift() {
        val r = FrameReader(javaClass.getResourceAsStream("/swift_frames.bin")!!)
        val hello = (r.read() as Frame.Control).message as Hello
        assertEquals("ios", hello.platform); assertEquals("resume", hello.auth.mode); assertEquals("rt", hello.auth.resumeToken)
        val vc = r.read() as Frame.VideoConfig
        assertEquals(listOf(Codec.H264, 1080, 498, 90, 6), listOf(vc.codec, vc.width, vc.height, vc.rotation, vc.csd.size))
        val vf = r.read() as Frame.VideoFrame
        assertEquals(123456789L, vf.ptsUs); assertTrue(vf.keyFrame); assertEquals(6, vf.data.size)
        val ac = r.read() as Frame.AudioConfig
        assertEquals(44100, ac.sampleRate); assertEquals(2, ac.channels)
        val af = r.read() as Frame.AudioFrame
        assertEquals(777L, af.ptsUs); assertEquals(4, af.data.size)
        assertEquals(Frame.Ping(99), r.read())
        assertEquals(MirrorStart(1080, 498, 60, 8_000_000, Codec.H264, true), (r.read() as Frame.Control).message)
        assertEquals(CastCommand("seek", 1500.0), (r.read() as Frame.Control).message)
    }
}
