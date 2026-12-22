package com.pulse.player.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftDecodeLogicTest {

    @Test
    fun `unsupported decode errors fall back to soft decode`() {
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(4005)) // FORMAT_UNSUPPORTED (VP6F)
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(4004))
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(4001))
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(3003)) // CONTAINER_UNSUPPORTED (RMVB)
    }

    @Test
    fun `decoding failed mid playback does not fall back`() {
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(4003, 0L))
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(4003, 4_999L))
        assertFalse(SoftDecodeLogic.shouldFallbackToSoftDecode(4003, 60_000L))
        // 3003 容器不支持（HEVC/VP6 FLV）任何位置都切，硬解链路进不去
        assertTrue(SoftDecodeLogic.shouldFallbackToSoftDecode(3003, 60_000L))
    }

    @Test
    fun `network and io errors do not fall back`() {
        assertFalse(SoftDecodeLogic.shouldFallbackToSoftDecode(2001)) // IO_NETWORK_CONNECTION_FAILED
        assertFalse(SoftDecodeLogic.shouldFallbackToSoftDecode(1000))
        assertFalse(SoftDecodeLogic.shouldFallbackToSoftDecode(0))
    }

    private fun flvWithVideoTag(codecId: Int, leadingAudioTags: Int = 0): ByteArray {
        val out = mutableListOf<Byte>()
        // FLV header: signature, version, flags, header size=9
        out += listOf('F'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 1, 5, 0, 0, 0, 9)
        out += listOf(0, 0, 0, 0) // PreviousTagSize0
        repeat(leadingAudioTags) {
            out += listOf(8, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0) // audio tag, data size 2
            out += listOf(0xAF.toByte(), 0)
            out += listOf(0, 0, 0, 13)
        }
        out += listOf(9, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0) // video tag, data size 1
        out += ((1 shl 4) or codecId).toByte() // keyframe + codec
        return out.toByteArray()
    }

    @Test
    fun `flv codec id parsed for vp6 and avc`() {
        assertEquals(4, SoftDecodeLogic.flvVideoCodecId(flvWithVideoTag(4)))
        assertEquals(7, SoftDecodeLogic.flvVideoCodecId(flvWithVideoTag(7)))
        assertEquals(4, SoftDecodeLogic.flvVideoCodecId(flvWithVideoTag(4, leadingAudioTags = 2)))
        assertTrue(SoftDecodeLogic.isSoftDecodeOnlyFlvCodec(4))
        assertTrue(SoftDecodeLogic.isSoftDecodeOnlyFlvCodec(5))
        assertFalse(SoftDecodeLogic.isSoftDecodeOnlyFlvCodec(7))
    }

    @Test
    fun `non flv bytes return minus one`() {
        assertEquals(-1, SoftDecodeLogic.flvVideoCodecId(byteArrayOf(0, 1, 2, 3)))
        assertEquals(-1, SoftDecodeLogic.flvVideoCodecId(ByteArray(32)))
    }
}
