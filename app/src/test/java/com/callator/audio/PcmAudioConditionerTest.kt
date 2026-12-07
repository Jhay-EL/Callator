package com.callator.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

class PcmAudioConditionerTest {

    @Test
    fun removesDcOffsetAndLeavesQuietSignalUnvoiced() {
        val conditioner = PcmAudioConditioner()
        // Pure +4000 DC bias (no AC speech oscillation) across multiple frames
        val dcBytes = buildConstantPcm(sampleCount = 640, sampleValue = 4000)
        var last = conditioner.processChunk(dcBytes)
        repeat(8) {
            last = conditioner.processChunk(dcBytes)
        }
        assertFalse(last.isVoiced)
        assertTrue(last.rawFilteredRms < 60.0)
    }

    @Test
    fun liftsQuietCallerVoiceWithoutClippingLoudPeaks() {
        val conditioner = PcmAudioConditioner()
        val quietSine = buildSinePcm(sampleCount = 640, amplitude = 420.0)

        var outputRms = 0.0
        var voicedSeen = false
        repeat(6) {
            val res = conditioner.processChunk(quietSine)
            outputRms = PcmAudioUtils.computePcm16Rms(res.conditionedPcm)
            if (res.isVoiced) voicedSeen = true
        }
        assertTrue(voicedSeen)
        assertTrue("Expected AGC to lift quiet speech RMS above 900, got $outputRms", outputRms > 900.0)

        // Sudden loud peak must stay bounded within PCM16 range without overflow
        val loudSine = buildSinePcm(sampleCount = 640, amplitude = 28000.0)
        val loudRes = conditioner.processChunk(loudSine)
        val peakOut = maxAbsSample(loudRes.conditionedPcm)
        assertTrue(loudRes.isVoiced)
        assertTrue(peakOut <= 32767)
    }

    @Test
    fun reportsRawPeakAndAcceptsSofterVoiceOverBackgroundNoise() {
        val conditioner = PcmAudioConditioner()
        val backgroundNoise = buildSinePcm(sampleCount = 640, amplitude = 240.0, freqHz = 180.0)
        repeat(6) {
            conditioner.processChunk(backgroundNoise)
        }

        // Softer caller voice (360 peak / ~255 RMS) should still exceed bounded noise floor
        val softVoice = buildSinePcm(sampleCount = 640, amplitude = 500.0, freqHz = 420.0)
        val res = conditioner.processChunk(softVoice)
        assertTrue(res.rawPeakAbs >= 450)
        assertTrue("Expected softer speech to trigger isVoiced despite line noise", res.isVoiced)
    }

    private fun buildConstantPcm(sampleCount: Int, sampleValue: Int): ByteArray {
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            out[i * 2] = (sampleValue and 0xFF).toByte()
            out[i * 2 + 1] = ((sampleValue shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun buildSinePcm(sampleCount: Int, amplitude: Double, freqHz: Double = 380.0): ByteArray {
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val s = (sin(2.0 * PI * freqHz * i / 16000.0) * amplitude).roundToInt()
                .coerceIn(-32767, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }

    private fun maxAbsSample(pcm: ByteArray): Int {
        var maxVal = 0
        for (i in 0 until pcm.size / 2) {
            val sample = ((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)).toShort().toInt()
            maxVal = maxOf(maxVal, kotlin.math.abs(sample))
        }
        return maxVal
    }
}
