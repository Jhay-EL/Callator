package com.callator.audio

import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Lightweight, stateful telephony PCM16 conditioner optimized for 16 kHz caller audio
 * before streaming ASR:
 * 1) 1-pole ~80 Hz high-pass / DC-blocker removes cellular DC bias and hum.
 * 2) Adaptive noise-floor VAD with hysteresis prevents cutting off soft Italian endings.
 * 3) Soft AGC with peak limiting lifts quiet downlink speech without clipping or boosting idle noise.
 */
class PcmAudioConditioner {

    data class ConditionedChunk(
        val conditionedPcm: ByteArray,
        val rawFilteredRms: Double,
        val isVoiced: Boolean,
        val rawPeakAbs: Int = 0,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as ConditionedChunk

            return conditionedPcm.contentEquals(other.conditionedPcm) &&
                (rawFilteredRms == other.rawFilteredRms) &&
                (isVoiced == other.isVoiced) &&
                (rawPeakAbs == other.rawPeakAbs)
        }

        override fun hashCode(): Int {
            var result = conditionedPcm.contentHashCode()
            result = (31 * result) + rawFilteredRms.hashCode()
            result = (31 * result) + isVoiced.hashCode()
            result = (31 * result) + rawPeakAbs
            return result
        }
    }

    private var prevIn = 0.0
    private var prevOut = 0.0
    private var noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
    private var currentGain = 1.0
    private var wasVoiced = false

    fun reset() {
        prevIn = 0.0
        prevOut = 0.0
        noiseFloorRms = INITIAL_NOISE_FLOOR_RMS
        currentGain = 1.0
        wasVoiced = false
    }

    fun processChunk(pcmBytes: ByteArray): ConditionedChunk {
        val sampleCount = pcmBytes.size / 2
        if (sampleCount == 0) {
            return ConditionedChunk(
                conditionedPcm = ByteArray(0),
                rawFilteredRms = 0.0,
                isVoiced = false,
            )
        }

        val filtered = DoubleArray(sampleCount)
        var sumSq = 0.0
        var peakAbs = 0.0
        var rawPeakAbs = 0

        for (i in 0 until sampleCount) {
            val idx = i * 2
            val rawInt = ((pcmBytes[idx].toInt() and 0xFF) or (pcmBytes[idx + 1].toInt() shl 8))
                .toShort()
                .toInt()
            val absRaw = kotlin.math.abs(rawInt)
            if (absRaw > rawPeakAbs) rawPeakAbs = absRaw
            val rawSample = rawInt.toDouble()
            // 1-pole DC blocker (~80 Hz @ 16 kHz)
            val hp = (rawSample - prevIn) + (DC_BLOCK_ALPHA * prevOut)
            prevIn = rawSample
            prevOut = hp
            filtered[i] = hp
            sumSq += hp * hp
            val absVal = kotlin.math.abs(hp)
            if (absVal > peakAbs) peakAbs = absVal
        }

        val rawRms = sqrt(sumSq / sampleCount)

        if (!wasVoiced || (rawRms < (noiseFloorRms * 1.6))) {
            val clampedSampleNoise = rawRms.coerceAtMost(MAX_NOISE_TRACK_RMS)
            noiseFloorRms = (NOISE_FLOOR_DECAY * noiseFloorRms) + ((1.0 - NOISE_FLOOR_DECAY) * clampedSampleNoise)
        }

        val startThreshold = maxOf(MIN_START_RMS, noiseFloorRms * START_SNR_MULTIPLIER)
        val holdThreshold = maxOf(MIN_HOLD_RMS, noiseFloorRms * HOLD_SNR_MULTIPLIER)
        val isVoiced = if (wasVoiced) rawRms >= holdThreshold else rawRms >= startThreshold
        wasVoiced = isVoiced

        val targetGain = if (isVoiced && (rawRms > 1.0)) {
            val agcDesired = (TARGET_SPEECH_RMS / rawRms).coerceIn(1.0, MAX_GAIN)
            val peakSafeGain = if (peakAbs > 1.0) (SAFE_PEAK_CEILING / peakAbs).coerceAtLeast(1.0) else MAX_GAIN
            minOf(agcDesired, peakSafeGain)
        } else {
            1.0
        }

        val smoothing = when {
            !isVoiced -> GAIN_IDLE_DECAY
            targetGain < currentGain -> GAIN_ATTACK_FAST
            else -> GAIN_RELEASE_SMOOTH
        }
        currentGain += (targetGain - currentGain) * smoothing

        val outBytes = ByteArray(sampleCount * 2)
        val applyGain = currentGain
        for (i in 0 until sampleCount) {
            val scaled = (filtered[i] * applyGain).roundToInt().coerceIn(-32767, 32767)
            val idx = i * 2
            outBytes[idx] = (scaled and 0xFF).toByte()
            outBytes[idx + 1] = ((scaled shr 8) and 0xFF).toByte()
        }

        return ConditionedChunk(
            conditionedPcm = outBytes,
            rawFilteredRms = rawRms,
            isVoiced = isVoiced,
            rawPeakAbs = rawPeakAbs,
        )
    }

    internal companion object {
        const val DC_BLOCK_ALPHA = 0.969
        const val INITIAL_NOISE_FLOOR_RMS = 75.0
        const val MAX_NOISE_TRACK_RMS = 220.0
        const val NOISE_FLOOR_DECAY = 0.92
        const val MIN_START_RMS = 120.0
        const val MIN_HOLD_RMS = 80.0
        const val START_SNR_MULTIPLIER = 2.0
        const val HOLD_SNR_MULTIPLIER = 1.5
        const val TARGET_SPEECH_RMS = 2400.0
        const val MAX_GAIN = 4.2
        const val SAFE_PEAK_CEILING = 29500.0
        const val GAIN_ATTACK_FAST = 0.45
        const val GAIN_RELEASE_SMOOTH = 0.22
        const val GAIN_IDLE_DECAY = 0.14
    }
}
