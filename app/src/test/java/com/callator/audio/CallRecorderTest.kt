package com.callator.audio

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class CallRecorderTest {

    @Test
    fun `buildWavHeader writes valid 44-byte RIFF PCM header`() {
        val header = CallRecorder.buildWavHeader(pcmDataSize = 3200L)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(header.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("fmt ", String(header.copyOfRange(12, 16), Charsets.US_ASCII))
        assertEquals("data", String(header.copyOfRange(36, 40), Charsets.US_ASCII))

        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3236, buf.getInt(4))
        assertEquals(1.toShort(), buf.getShort(20)) // PCM
        assertEquals(1.toShort(), buf.getShort(22)) // Mono
        assertEquals(16000, buf.getInt(24)) // Sample rate
        assertEquals(32000, buf.getInt(28)) // Byte rate
        assertEquals(16.toShort(), buf.getShort(34)) // Bits per sample
        assertEquals(3200, buf.getInt(40)) // Data size
    }

    @Test
    fun `mixPcm16 sums and clamps 16-bit little-endian samples`() {
        val primary = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(1000)
            .putShort(30000)
            .array()
        val secondary = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
            .putShort(500)
            .putShort(10000)
            .array()

        val mixed = CallRecorder.mixPcm16(primary, secondary)
        val out = ByteBuffer.wrap(mixed).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(1500.toShort(), out.getShort(0))
        assertEquals(Short.MAX_VALUE, out.getShort(2))
    }
}
