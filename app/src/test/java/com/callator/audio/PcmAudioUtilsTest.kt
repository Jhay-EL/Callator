package com.callator.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PcmAudioUtilsTest {

    @Test
    fun computePcm16RmsReturnsZeroForEmptyAndSilentBuffers() {
        assertEquals(0.0, PcmAudioUtils.computePcm16Rms(ByteArray(0)), 0.001)
        assertEquals(0.0, PcmAudioUtils.computePcm16Rms(ByteArray(32)), 0.001)
        assertEquals(0.0, PcmAudioUtils.computePcm16Rms(ByteArray(1)), 0.001)
    }

    @Test
    fun computePcm16RmsHandlesLittleEndianPositiveAndNegativeSamples() {
        // Two 16-bit LE samples: +1000 (0x03E8 -> E8, 03) and -1000 (0xFC18 -> 18, FC)
        val pcm = byteArrayOf(0xE8.toByte(), 0x03, 0x18, 0xFC.toByte())
        assertEquals(1000.0, PcmAudioUtils.computePcm16Rms(pcm), 0.01)
    }

    @Test
    fun wrapPcm16AsWavPrependsValidRiffWaveHeader() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val wav = PcmAudioUtils.wrapPcm16AsWav(pcm)
        assertEquals(48, wav.size)
        assertEquals("RIFF", String(wav.copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(wav.copyOfRange(8, 12), Charsets.US_ASCII))
        assertEquals("fmt ", String(wav.copyOfRange(12, 16), Charsets.US_ASCII))
        assertEquals("data", String(wav.copyOfRange(36, 40), Charsets.US_ASCII))
        assertArrayEquals(CallRecorder.buildWavHeader(4L), wav.copyOfRange(0, 44))
        assertArrayEquals(pcm, wav.copyOfRange(44, 48))
    }
}
