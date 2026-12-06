package com.callator.audio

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
}
