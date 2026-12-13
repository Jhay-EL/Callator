package com.callator.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Sentence-complete on-device live call translator combining:
 * 1) Silero VAD (neural sentence/question boundary detection, immune to cellular line hiss)
 * 2) NVIDIA Parakeet TDT 0.6B v3 INT8 (`sherpa-onnx`, 25 languages including Italian & English)
 * 3) Gemma-4-E2B GPU text translation (with instant ML Kit IT->EN fallback) so each finished
 *    question or sentence appears once cleanly without mid-sentence flicker or overwrites.
 */
class ParakeetLiveTranslatorClient(
    private val parakeetModelManager: ParakeetModelManager,
    private val onDeviceTranslationManager: OnDeviceTranslationManager,
    private val gemma4TextTranslator: Gemma4TextTranslator? = null,
    private val fastTranslateOverride: (suspend (String, List<String>, String) -> String)? = null,
    private val refineTranslateOverride: (suspend (String, List<String>, List<String>) -> String?)? = null,
) : LiveCallTranslator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val audioLock = Any()

    // Gentle 1-pole ~80 Hz DC blocker (no AGC pumping so consonants stay crisp for Parakeet)
    private var dcPrevIn = 0f
    private var dcPrevOut = 0f

    // Staging buffer to feed exact 512-sample (32 ms) windows into Silero VAD
    private val vadWindowScratch = FloatArray(ParakeetModelManager.VAD_WINDOW_SAMPLES)
    private var vadWindowFilled = 0

    private val pendingFinals = ArrayDeque<FloatArray>()
    private var workSignal: Channel<Unit>? = null
    private val recentSourceTurns = ArrayDeque<String>()

    private val isConnected = AtomicBoolean(false)
    private val isReady = AtomicBoolean(false)
    private val segmentCounter = AtomicLong(0L)

    private var workerJob: Job? = null

    @Volatile
    private var activeVad: ParakeetVadHandle? = null

    @Volatile
    private var listener: TranslatorListener? = null

    @Volatile
    private var activeContextNote: String = ""

    @Volatile
    private var cachedEntityHints: List<String> = emptyList()

    override fun updateContextNote(contextNote: String) {
        activeContextNote = contextNote
        cachedEntityHints = CallTranslationEnhancer.extractEntityHints(contextNote)
    }

    override fun connect(
        targetLanguageCode: String,
        contextNote: String,
        listener: TranslatorListener,
    ) {
        val previousJob = workerJob
        disconnect()
        synchronized(audioLock) {
            dcPrevIn = 0f
            dcPrevOut = 0f
            vadWindowFilled = 0
            pendingFinals.clear()
            recentSourceTurns.clear()
        }

        this.listener = listener
        updateContextNote(contextNote)

        val signal = Channel<Unit>(capacity = Channel.CONFLATED)
        workSignal = signal
        isConnected.set(true)
        isReady.set(false)
        listener.onPhaseChanged(ConnectionPhase.CONNECTING)

        workerJob = scope.launch {
            var vad: ParakeetVadHandle? = null
            try {
                previousJob?.join()
                if (!isConnected.get()) return@launch

                val engineResult = parakeetModelManager.ensureInitializedAsync().await()
                if (!isConnected.get()) return@launch
                if (engineResult.isFailure) {
                    val err = engineResult.exceptionOrNull()?.message
                        ?: "Failed to initialize Parakeet v3 speech model"
                    if (isConnected.compareAndSet(true, false)) {
                        this@ParakeetLiveTranslatorClient.listener?.onPhaseChanged(
                            ConnectionPhase.ERROR,
                            err,
                        )
                    }
                    return@launch
                }

                val engine = engineResult.getOrThrow()
                vad = engine.createVad()
                activeVad = vad
                isReady.set(true)
                Log.i(TAG, "Parakeet TDT v3 + Silero VAD live translator READY")
                this@ParakeetLiveTranslatorClient.listener?.onPhaseChanged(ConnectionPhase.READY)

                val signalIterator = signal.iterator()
                while (signalIterator.hasNext()) {
                    signalIterator.next()
                    while (isConnected.get()) {
                        val samples = synchronized(audioLock) {
                            if (pendingFinals.isNotEmpty()) pendingFinals.removeFirst() else null
                        } ?: break
                        processCompletedUtterance(engine, samples)
                    }
                    if (!isConnected.get()) break
                }
            } catch (_: CancellationException) {
                // Expected on disconnect
            } catch (t: Throwable) {
                Log.w(TAG, "Parakeet live translator failed", t)
                if (isConnected.compareAndSet(true, false)) {
                    this@ParakeetLiveTranslatorClient.listener?.onPhaseChanged(
                        ConnectionPhase.ERROR,
                        t.message ?: "Parakeet live translation failed",
                    )
                }
            } finally {
                isReady.set(false)
                val toClose = vad ?: activeVad
                if (activeVad === toClose) activeVad = null
                runCatching { toClose?.close() }
            }
        }
    }

    override fun sendPcm16kChunk(pcmBytes: ByteArray) {
        if (!isConnected.get() || !isReady.get() || pcmBytes.isEmpty()) return
        val vad = activeVad ?: return
        val sampleCount = pcmBytes.size / 2
        if (sampleCount <= 0) return

        var shouldWake = false
        synchronized(audioLock) {
            if (!isConnected.get() || !isReady.get() || (activeVad !== vad)) return

            for (i in 0 until sampleCount) {
                val idx = i * 2
                val raw = ((pcmBytes[idx].toInt() and 0xFF) or (pcmBytes[idx + 1].toInt() shl 8))
                    .toShort()
                    .toFloat() / 32768f
                val hp = (raw - dcPrevIn) + (DC_BLOCK_ALPHA * dcPrevOut)
                dcPrevIn = raw
                dcPrevOut = hp

                vadWindowScratch[vadWindowFilled++] = hp.coerceIn(-1f, 1f)
                if (vadWindowFilled == vadWindowScratch.size) {
                    val windowCopy = vadWindowScratch.copyOf()
                    vadWindowFilled = 0
                    vad.acceptWaveform(windowCopy)

                    while (!vad.empty()) {
                        val segSamples = vad.popSegmentSamples()
                        if (segSamples.size >= MIN_SEGMENT_SAMPLES) {
                            while (pendingFinals.size >= MAX_PENDING_FINALS) {
                                pendingFinals.removeFirst()
                            }
                            pendingFinals.addLast(segSamples)
                            shouldWake = true
                        }
                    }
                }
            }
        }

        if (shouldWake) {
            workSignal?.trySend(Unit)
        }
    }

    override fun disconnect() {
        isConnected.set(false)
        isReady.set(false)
        synchronized(audioLock) {
            vadWindowFilled = 0
            pendingFinals.clear()
        }
        workSignal?.close()
        workSignal = null
        workerJob?.cancel()
        listener = null
    }

    private suspend fun processCompletedUtterance(
        engine: ParakeetEngineHandle,
        samples: FloatArray,
    ) {
        if (!isConnected.get() || samples.isEmpty()) return
        val startMs = System.currentTimeMillis()
        val rawTranscript = engine.transcribe(samples, ParakeetModelManager.SAMPLE_RATE_HZ).trim()
        if (rawTranscript.isBlank() || !isConnected.get()) return

        val durationMs = (samples.size * 1000L) / ParakeetModelManager.SAMPLE_RATE_HZ
        val asrMs = System.currentTimeMillis() - startMs
        Log.i(TAG, "Parakeet utterance (${durationMs}ms audio) transcribed in ${asrMs}ms")

        val segmentId = "parakeet-${segmentCounter.incrementAndGet()}"
        val hints = cachedEntityHints
        val alreadyEnglish = isLikelyAlreadyEnglish(rawTranscript)
        val normalizedSource = if (alreadyEnglish) {
            rawTranscript
        } else {
            CallTranslationEnhancer.normalizeItalianForTranslation(rawTranscript).ifBlank { rawTranscript }
        }

        val recentSnapshot = recentSourceTurns.toList()
        recentSourceTurns.addLast(normalizedSource)
        while (recentSourceTurns.size > MAX_RECENT_TURNS) {
            recentSourceTurns.removeFirst()
        }

        val translatedEnglish = if (alreadyEnglish) {
            CallTranslationEnhancer.polishEnglishPhoneTranslation(
                italianNormalized = "",
                englishRaw = rawTranscript,
                entityHints = hints,
            ).ifBlank { rawTranscript }
        } else {
            // Prefer Gemma-4-E2B text translation for highest grammar accuracy; fall back to ML Kit if unavailable
            val gemma4Result = try {
                if (refineTranslateOverride != null) {
                    refineTranslateOverride.invoke(normalizedSource, recentSnapshot, hints)
                } else {
                    gemma4TextTranslator?.translateCallTurnToEnglish(
                        normalizedItalian = normalizedSource,
                        recentItalianTurns = recentSnapshot,
                        entityHints = hints,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }

            gemma4Result?.takeIf { it.isNotBlank() }
                ?: translateFastFallback(normalizedSource, hints, activeContextNote)
        }

        if (!isConnected.get()) return
        listener?.onSegmentUpdate(
            segmentId = segmentId,
            originalSpeech = normalizedSource,
            translatedEnglish = translatedEnglish.ifBlank { normalizedSource },
            isTurnComplete = true,
            deferTts = false,
        )
    }

    private suspend fun translateFastFallback(
        text: String,
        entityHints: List<String>,
        contextNote: String,
    ): String {
        return try {
            fastTranslateOverride?.invoke(text, entityHints, contextNote)
                ?: onDeviceTranslationManager.translateFastFinalToEnglish(
                    normalizedItalian = text,
                    entityHints = entityHints,
                    contextNote = contextNote,
                )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            text
        }
    }

    internal companion object {
        private const val TAG = "ParakeetLiveTrans"
        private const val DC_BLOCK_ALPHA = 0.969f
        private const val MIN_SEGMENT_SAMPLES = 3_520 // 220 ms
        private const val MAX_PENDING_FINALS = 6
        private const val MAX_RECENT_TURNS = 2

        private val WORD_SPLIT_REGEX = Regex("[^\\p{L}]+")
        private val ENGLISH_MARKERS = setOf(
            "the", "and", "for", "with", "please", "press", "information", "english",
            "french", "german", "spanish", "additional", "you", "your", "would", "could",
            "should", "thank", "welcome", "call", "calling", "this", "that", "from", "have",
            "hello", "good", "morning", "afternoon", "evening", "help", "support", "number",
        )
        private val ITALIAN_MARKERS = setOf(
            "il", "lo", "la", "gli", "le", "del", "della", "dei", "delle", "nel", "nella",
            "con", "per", "che", "non", "una", "uno", "sono", "siamo", "buongiorno",
            "buonasera", "grazie", "prego", "digiti", "tasto", "desidera", "nostro", "vostro",
            "parlare", "ascoltare", "gruppo", "benvenuto", "pronto", "chiamo", "vorrei", "posso",
            "modalità", "trattamento", "dati", "personali",
        )

        /**
         * Conservative check to detect pure English utterances transcribed by multilingual
         * Parakeet v3 so they pass straight through without IT->EN re-translation.
         */
        internal fun isLikelyAlreadyEnglish(text: String): Boolean {
            val words = text.lowercase()
                .split(WORD_SPLIT_REGEX)
                .filter { it.isNotEmpty() }
            if (words.size < 2) return false
            var enHits = 0
            var itHits = 0
            for (word in words) {
                if (word in ENGLISH_MARKERS) enHits++
                if (word in ITALIAN_MARKERS) itHits++
            }
            return (enHits >= 2) && (itHits == 0)
        }
    }
}
