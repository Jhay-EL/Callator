package com.callator.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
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

    /**
     * Builds a 44-byte RIFF/WAVE PCM16 header for the supplied byte payload length.
     */
    fun buildWavHeader(
        pcmDataSize: Long,
        sampleRate: Int = 16_000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val byteRate = (sampleRate * channels * bitsPerSample) / 8
        val blockAlign = ((channels * bitsPerSample) / 8).toShort()
        val riffChunkSize = (36L + pcmDataSize).toInt()
        val dataSize = pcmDataSize.toInt()

        return ByteBuffer.allocate(44)
            .order(ByteOrder.LITTLE_ENDIAN)
            .apply {
                put("RIFF".toByteArray(Charsets.US_ASCII))
                putInt(riffChunkSize)
                put("WAVE".toByteArray(Charsets.US_ASCII))
                put("fmt ".toByteArray(Charsets.US_ASCII))
                putInt(16)
                putShort(1.toShort())
                putShort(channels.toShort())
                putInt(sampleRate)
                putInt(byteRate)
                putShort(blockAlign)
                putShort(bitsPerSample.toShort())
                put("data".toByteArray(Charsets.US_ASCII))
                putInt(dataSize)
            }
            .array()
    }

    /**
     * Wraps 16-bit little-endian mono PCM bytes in a complete 44-byte WAV container.
     */
    fun wrapPcm16AsWav(
        pcmBytes: ByteArray,
        sampleRate: Int = 16_000,
        channels: Int = 1,
        bitsPerSample: Int = 16,
    ): ByteArray {
        val header = buildWavHeader(
            pcmDataSize = pcmBytes.size.toLong(),
            sampleRate = sampleRate,
            channels = channels,
            bitsPerSample = bitsPerSample,
        )
        return ByteArray(header.size + pcmBytes.size).apply {
            System.arraycopy(header, 0, this, 0, header.size)
            System.arraycopy(pcmBytes, 0, this, header.size, pcmBytes.size)
        }
    }
}
