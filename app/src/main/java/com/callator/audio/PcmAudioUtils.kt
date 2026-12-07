package com.callator.audio

import kotlin.math.abs
import kotlin.math.sqrt

data class PcmAudioStats(
    val peakAbs: Int,
    val rms: Double,
)

object PcmAudioUtils {
    /**
     * Computes peak absolute amplitude and RMS over 16-bit little-endian mono PCM audio.
     */
    fun computePcm16Stats(pcmBytes: ByteArray): PcmAudioStats {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount == 0) return PcmAudioStats(peakAbs = 0, rms = 0.0)
        var sumSq = 0.0
        var peakAbs = 0
        for (i in 0 until sampleCount) {
            val idx = i * 2
            val sample = ((pcmBytes[idx].toInt() and 0xFF) or (pcmBytes[idx + 1].toInt() shl 8))
                .toShort()
                .toInt()
            val absSample = abs(sample)
            if (absSample > peakAbs) peakAbs = absSample
            val sampleDouble = sample.toDouble()
            sumSq += sampleDouble * sampleDouble
        }
        return PcmAudioStats(
            peakAbs = peakAbs,
            rms = sqrt(sumSq / sampleCount),
        )
    }

    /**
     * Computes root-mean-square amplitude over 16-bit little-endian mono PCM audio.
     */
    fun computePcm16Rms(pcmBytes: ByteArray): Double = computePcm16Stats(pcmBytes).rms
}
