package com.callator.audio

import kotlin.math.sqrt

object PcmAudioUtils {
    /**
     * Computes root-mean-square amplitude over 16-bit little-endian mono PCM audio.
     */
    fun computePcm16Rms(pcmBytes: ByteArray): Double {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount == 0) return 0.0
        var sumSq = 0.0
        for (i in 0 until sampleCount) {
            val idx = i * 2
            val sample = ((pcmBytes[idx].toInt() and 0xFF) or (pcmBytes[idx + 1].toInt() shl 8))
                .toShort()
                .toDouble()
            sumSq += sample * sample
        }
        return sqrt(sumSq / sampleCount)
    }
}
