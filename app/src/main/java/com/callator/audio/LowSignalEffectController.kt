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
import kotlin.time.Duration.Companion.milliseconds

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
                        // Organic cellular uplink dropouts with irregular micro-stutters and occasional deep fades
                        onSetMuted(true)
                        delay(nextDropoutDurationMs().milliseconds)
                        if (!isActive) break
                        onSetMuted(false)
                        delay(nextCutInDurationMs().milliseconds)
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
                .setAudioFormat(buildMonoPcmFormat())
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
        val cadenceState = ChoppyAudioState()
        try {
            track.play()
            while (synchronized(stateLock) { activeTrack === track }) {
                fillChoppyStaticFrame(
                    out = frame,
                    state = cadenceState,
                )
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

    private fun buildMonoPcmFormat(): AudioFormat {
        val encoding = AudioFormat.ENCODING_PCM_16BIT
        val channelMask = AudioFormat.CHANNEL_OUT_MONO
        return AudioFormat.Builder()
            .setEncoding(encoding)
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(channelMask)
            .build()
    }

    internal data class ChoppyAudioState(
        var isDropPhase: Boolean = false,
        var remainingFrames: Int = 0,
        var gainScale: Double = 0.85,
        var hasChirp: Boolean = false,
        var chirpFreqHz: Double = 1_240.0,
        var lpState: Double = 0.0,
        var tonePhase: Double = 0.0,
    )

    internal companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val FRAME_SAMPLES = 320 // 20 ms chunks

        internal fun nextDropoutDurationMs(random: Random = Random.Default): Long {
            return if (random.nextFloat() < 0.20f) {
                random.nextLong(from = 320L, until = 620L)
            } else {
                random.nextLong(from = 60L, until = 260L)
            }
        }

        internal fun nextCutInDurationMs(random: Random = Random.Default): Long {
            return if (random.nextFloat() < 0.20f) {
                random.nextLong(from = 220L, until = 380L)
            } else {
                random.nextLong(from = 45L, until = 190L)
            }
        }

        /**
         * Synthesizes a 20ms mono PCM16 cellular interference frame using randomized burst
         * and packet-drop lengths so weak-signal cutouts sound organic instead of periodic.
         */
        internal fun fillChoppyStaticFrame(
            out: ShortArray,
            state: ChoppyAudioState,
            random: Random = Random.Default,
        ) {
            if (state.remainingFrames <= 0) {
                state.isDropPhase = !state.isDropPhase
                if (state.isDropPhase) {
                    state.remainingFrames = if (random.nextFloat() < 0.16f) {
                        random.nextInt(from = 16, until = 29) // 320–560 ms deep dropout
                    } else {
                        random.nextInt(from = 2, until = 15) // 40–280 ms irregular cutout
                    }
                    state.hasChirp = false
                } else {
                    state.remainingFrames = random.nextInt(from = 1, until = 10) // 20–180 ms crackle burst
                    state.gainScale = 0.45 + (random.nextDouble() * 0.60)
                    state.hasChirp = random.nextFloat() < 0.25f
                    state.chirpFreqHz = 900.0 + (random.nextDouble() * 1_200.0)
                }
            }
            state.remainingFrames--

            if (state.isDropPhase) {
                out.fill(0)
                state.lpState *= 0.5
                return
            }

            val phaseStep = (2.0 * PI * state.chirpFreqHz) / SAMPLE_RATE_HZ
            var lp = state.lpState
            var phase = state.tonePhase
            val amplitude = 14_000.0 * state.gainScale

            for (i in out.indices) {
                val white = (random.nextDouble() * 2.0) - 1.0
                // Band-shape static with 1-pole filter + sharp crackle impulses
                lp = (0.62 * lp) + (0.38 * white)
                val impulse = if (random.nextFloat() < 0.035f) {
                    ((random.nextDouble() * 2.0) - 1.0) * 0.85
                } else {
                    0.0
                }
                val chirp = if (state.hasChirp) {
                    phase += phaseStep
                    sin(phase) * 0.25
                } else {
                    0.0
                }
                val combined = ((lp * 0.45) + (white * 0.25) + impulse + chirp) * amplitude
                out[i] = combined.roundToInt().coerceIn(-32767, 32767).toShort()
            }
            state.lpState = lp
            state.tonePhase = phase
        }
    }
}
