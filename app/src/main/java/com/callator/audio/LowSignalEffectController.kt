package com.callator.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Generates realistic choppy weak-signal audio (packet-drop cutouts + cellular RF static bursts)
 * while the user holds the in-call "Low signal" control.
 */
class LowSignalEffectController(
    private val playAudioTrack: Boolean = true,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    private var audioJob: Job? = null
    private var mutePulseJob: Job? = null
    private var activeTrack: AudioTrack? = null

    fun start(
        onSetMuted: (Boolean) -> Unit,
        restoreMutedState: () -> Boolean,
    ) {
        synchronized(stateLock) {
            if ((audioJob?.isActive == true) || (mutePulseJob?.isActive == true)) return

            mutePulseJob = scope.launch {
                try {
                    while (isActive) {
                        // Irregular cellular uplink dropouts (silent gaps + brief cut-in windows)
                        onSetMuted(true)
                        delay(Random.nextLong(from = 90L, until = 210L))
                        if (!isActive) break
                        onSetMuted(false)
                        delay(Random.nextLong(from = 65L, until = 140L))
                    }
                } catch (_: CancellationException) {
                    // Expected when finger lifts
                } finally {
                    onSetMuted(restoreMutedState())
                }
            }

            if (playAudioTrack) {
                audioJob = scope.launch {
                    runStaticAudioLoop()
                }
            }
        }
    }

    fun stop(restoreMutedState: () -> Boolean, onSetMuted: (Boolean) -> Unit) {
        val jobA: Job?
        val jobB: Job?
        val track: AudioTrack?
        synchronized(stateLock) {
            jobA = audioJob
            jobB = mutePulseJob
            track = activeTrack
            audioJob = null
            mutePulseJob = null
            activeTrack = null
        }
        jobA?.cancel()
        jobB?.cancel()
        runCatching {
            track?.pause()
            track?.flush()
            track?.stop()
            track?.release()
        }
        onSetMuted(restoreMutedState())
    }

    private fun runStaticAudioLoop() {
        val sampleRate = SAMPLE_RATE_HZ
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return

        val bufBytes = maxOf(minBuf, FRAME_SAMPLES * 2)
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(buildMonoPcmFormat(sampleRate))
                .setBufferSizeInBytes(bufBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return

        synchronized(stateLock) {
            if (mutePulseJob?.isActive != true) {
                runCatching { track.release() }
                return
            }
            activeTrack = track
        }

        val frame = ShortArray(FRAME_SAMPLES)
        var frameIdx = 0L
        var lpState = 0.0
        var phase = 0.0
        try {
            track.play()
            while (synchronized(stateLock) { activeTrack === track }) {
                fillChoppyStaticFrame(
                    out = frame,
                    frameIndex = frameIdx++,
                    lpState = lpState,
                    tonePhase = phase,
                ) { nextLp, nextPhase ->
                    lpState = nextLp
                    phase = nextPhase
                }
                val written = track.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING)
                if (written < 0) break
            }
        } catch (_: Throwable) {
            // AudioTrack torn down on stop
        } finally {
            synchronized(stateLock) {
                if (activeTrack === track) {
                    activeTrack = null
                }
            }
            runCatching {
                track.pause()
                track.flush()
                track.stop()
                track.release()
            }
        }
    }

    private fun buildMonoPcmFormat(sampleRate: Int): AudioFormat {
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val channelMask = AudioFormat.CHANNEL_OUT_MONO
        return AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(sampleRate)
            .setChannelMask(channelMask)
            .build()
    }

    internal companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms chunks

        /**
         * Synthesizes a 20ms mono PCM16 cellular interference frame alternating between
         * filtered static/crackle bursts, codec glitch chirps, and abrupt packet-loss silence.
         */
        internal fun fillChoppyStaticFrame(
            out: ShortArray,
            frameIndex: Long,
            lpState: Double = 0.0,
            tonePhase: Double = 0.0,
            random: Random = Random.Default,
            onState: ((nextLp: Double, nextPhase: Double) -> Unit)? = null,
        ) {
            // Pattern cycles irregularly over ~360ms: burst -> packet drop -> burst -> crackle -> drop
            val slot = (frameIndex % 18).toInt()
            val isPacketDrop = (slot in 4..6) || (slot in 13..16)
            if (isPacketDrop) {
                out.fill(0)
                onState?.invoke(lpState * 0.5, tonePhase)
                return
            }

            val isGlitchChirp = (slot == 3) || (slot == 11)
            val chirpFreq = if (slot == 3) 1_180.0 else 1_740.0
            val phaseStep = (2.0 * PI * chirpFreq) / SAMPLE_RATE_HZ
            var lp = lpState
            var phase = tonePhase

            for (i in out.indices) {
                val white = (random.nextDouble() * 2.0) - 1.0
                // Band-shape static with 1-pole filter + sharp crackle impulses
                lp = (0.62 * lp) + (0.38 * white)
                val impulse = if (random.nextFloat() < 0.035f) {
                    ((random.nextDouble() * 2.0) - 1.0) * 0.85
                } else {
                    0.0
                }
                val chirp = if (isGlitchChirp) {
                    phase += phaseStep
                    sin(phase) * 0.28
                } else {
                    0.0
                }
                val combined = ((lp * 0.45) + (white * 0.25) + impulse + chirp) * 14_000.0
                out[i] = combined.roundToInt().coerceIn(-32767, 32767).toShort()
            }
            onState?.invoke(lp, phase)
        }
    }
}
