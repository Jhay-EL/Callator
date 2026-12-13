package com.callator.network

import android.util.Log
import com.callator.audio.CallRecorder
import com.callator.audio.PcmAudioConditioner
import com.callator.audio.PcmAudioUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Real-time on-device multimodal live call translator powered by Gemma-4-E2B-it (`LiteRT-LM`).
 *
 * Uses a Growing-Window Live Draft + Grounded Final Commit pipeline:
 * - While the other speaker is still talking, fast English-only growing-window drafts (`0.0s..now`)
 *   update the active caption bubble in place every ~0.9s after the first 1.3s of speech.
 * - On a natural pause (`450ms`) or low-energy clause rollover (`4.0s..5.0s`), a priority 2-step
 *   grounded `ORIGINAL:` + `EN:` pass replaces the draft cleanly with verified grammar and triggers
 *   AI Reply / optional TTS.
 */
class Gemma4LiveTranslatorClient(
    private val modelManager: Gemma4AudioModelManager,
    private val preferGpu: Boolean = true,
) : LiveCallTranslator {

    internal data class ParsedBilingualTurn(
        val italian: String,
        val english: String,
        val isNoSpeech: Boolean,
    )

    private enum class ConversationMode {
        DRAFT,
        FINAL,
    }

    private class FinalAudioClip(
        val pcmBytes: ByteArray,
        val continuesUtterance: Boolean,
    )

    private class DraftAudioClip(
        val pcmBytes: ByteArray,
        val utteranceGeneration: Long,
    )

    private sealed interface InferenceTask {
        data class Final(val clip: FinalAudioClip) : InferenceTask
        data class Draft(val clip: DraftAudioClip) : InferenceTask
    }

    private class ActiveUtteranceState {
        var segmentId: String? = null
        var committedItalian: String = ""
        var committedEnglish: String = ""
        var activeDraftEnglish: String = ""

        fun ensureSegmentId(counter: AtomicLong): String =
            segmentId ?: "gemma4-${counter.incrementAndGet()}".also { segmentId = it }

        fun reset() {
            segmentId = null
            committedItalian = ""
            committedEnglish = ""
            activeDraftEnglish = ""
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val segmentLock = Any()
    private val audioConditioner = PcmAudioConditioner()

    private val preRollBuffer = ArrayDeque<ByteArray>()
    private var preRollBytes = 0
    private val utteranceBuffer = ByteArrayOutputStream()
    private var hasVoicedInBuffer = false
    private var voicedAudioMs = 0L
    private var trailingSilenceMs = 0L
    private var activeClipDurationMs = 0L
    private var lastDraftDurationMs = 0L
    private var currentUtteranceGeneration = 0L

    private val pendingFinalClips = ArrayDeque<FinalAudioClip>()
    private var pendingDraftClip: DraftAudioClip? = null
    private var workSignal: Channel<Unit>? = null

    private val isConnected = AtomicBoolean(false)
    private val isReady = AtomicBoolean(false)
    private val segmentCounter = AtomicLong(0L)

    private var inferenceJob: Job? = null

    @Volatile
    private var activeConversation: Gemma4ConversationHandle? = null

    @Volatile
    private var activeConversationMode: ConversationMode? = null

    @Volatile
    private var conversationUnused: Boolean = false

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
        val previousJob = inferenceJob
        disconnect()
        audioConditioner.reset()
        synchronized(segmentLock) {
            preRollBuffer.clear()
            preRollBytes = 0
            utteranceBuffer.reset()
            hasVoicedInBuffer = false
            voicedAudioMs = 0L
            trailingSilenceMs = 0L
            activeClipDurationMs = 0L
            lastDraftDurationMs = 0L
            currentUtteranceGeneration++
            pendingFinalClips.clear()
            pendingDraftClip = null
        }
        this.listener = listener
        updateContextNote(contextNote)

        val signal = Channel<Unit>(capacity = Channel.CONFLATED)
        workSignal = signal
        isConnected.set(true)
        isReady.set(false)
        listener.onPhaseChanged(ConnectionPhase.CONNECTING)

        val utteranceState = ActiveUtteranceState()

        inferenceJob = scope.launch {
            try {
                previousJob?.join()
                if (!isConnected.get()) return@launch
                val engineResult = modelManager.ensureInitializedAsync(preferGpu).await()
                if (!isConnected.get()) return@launch
                if (engineResult.isFailure) {
                    val err = engineResult.exceptionOrNull()?.message
                        ?: "Failed to initialize Gemma-4-E2B model"
                    if (isConnected.compareAndSet(true, false)) {
                        this@Gemma4LiveTranslatorClient.listener?.onPhaseChanged(
                            ConnectionPhase.ERROR,
                            err,
                        )
                    }
                    return@launch
                }

                val engine = engineResult.getOrThrow()
                if (!isConnected.get()) return@launch

                activeConversation = engine.createConversation(SYSTEM_INSTRUCTION)
                activeConversationMode = ConversationMode.FINAL
                conversationUnused = true
                isReady.set(true)
                Log.i(TAG, "Gemma-4-E2B live translator READY (${engine.backendLabel})")
                this@Gemma4LiveTranslatorClient.listener?.onPhaseChanged(ConnectionPhase.READY)

                val signalIterator = signal.iterator()
                while (signalIterator.hasNext()) {
                    signalIterator.next()
                    while (isConnected.get()) {
                        val task = synchronized(segmentLock) { dequeueNextTaskLocked() } ?: break
                        when (task) {
                            is InferenceTask.Final -> {
                                processFinalAudioClip(
                                    engine = engine,
                                    clip = task.clip,
                                    utteranceState = utteranceState,
                                )
                            }

                            is InferenceTask.Draft -> {
                                processDraftAudioClip(
                                    engine = engine,
                                    clip = task.clip,
                                    utteranceState = utteranceState,
                                )
                            }
                        }
                    }
                    if (!isConnected.get()) break
                }
            } catch (_: CancellationException) {
                // Expected on disconnect
            } catch (t: Throwable) {
                Log.w(TAG, "Gemma-4-E2B translator failed", t)
                if (isConnected.compareAndSet(true, false)) {
                    this@Gemma4LiveTranslatorClient.listener?.onPhaseChanged(
                        ConnectionPhase.ERROR,
                        t.message ?: "Gemma-4-E2B audio processing failed",
                    )
                }
            } finally {
                isReady.set(false)
                val toClose = activeConversation
                activeConversation = null
                activeConversationMode = null
                conversationUnused = false
                runCatching { toClose?.close() }
            }
        }
    }

    override fun sendPcm16kChunk(pcmBytes: ByteArray) {
        if (!isConnected.get() || !isReady.get() || pcmBytes.isEmpty()) return
        val chunkDurationMs = (pcmBytes.size * 1000L) / BYTES_PER_SECOND
        if (chunkDurationMs <= 0L) return

        val (processedPcm, _, isVoiced, rawPeakAbs) = audioConditioner.processChunk(pcmBytes)
        if (processedPcm.isEmpty()) return

        var shouldWakeWorker = false
        synchronized(segmentLock) {
            if (!isConnected.get() || !isReady.get()) return
            if (!hasVoicedInBuffer) {
                if (isVoiced || (rawPeakAbs >= TRIGGER_PEAK_THRESHOLD)) {
                    for (pre in preRollBuffer) {
                        utteranceBuffer.write(pre)
                        activeClipDurationMs += (pre.size * 1000L) / BYTES_PER_SECOND
                    }
                    preRollBuffer.clear()
                    preRollBytes = 0
                    utteranceBuffer.write(processedPcm)
                    hasVoicedInBuffer = true
                    voicedAudioMs += chunkDurationMs
                    activeClipDurationMs += chunkDurationMs
                    trailingSilenceMs = 0L
                } else {
                    appendPreRollLocked(processedPcm)
                }
            } else {
                utteranceBuffer.write(processedPcm)
                activeClipDurationMs += chunkDurationMs
                if (isVoiced) {
                    voicedAudioMs += chunkDurationMs
                    trailingSilenceMs = 0L
                } else {
                    trailingSilenceMs += chunkDurationMs
                }

                val effectivePauseMs = if (activeClipDurationMs >= FAST_PAUSE_MIN_CLIP_MS) {
                    FAST_UTTERANCE_PAUSE_MS
                } else {
                    UTTERANCE_PAUSE_MS
                }
                val pauseFlush = (voicedAudioMs >= MIN_UTTERANCE_MS) &&
                    (trailingSilenceMs >= effectivePauseMs)
                val softRolloverFlush = (voicedAudioMs >= MIN_UTTERANCE_MS) &&
                    (activeClipDurationMs >= SOFT_ROLLOVER_MS) &&
                    (trailingSilenceMs >= SOFT_ROLLOVER_DIP_MS)
                val hardRolloverFlush = activeClipDurationMs >= HARD_ROLLOVER_MS
                val noiseDiscard = (voicedAudioMs < MIN_UTTERANCE_MS) &&
                    (trailingSilenceMs >= UTTERANCE_PAUSE_MS)

                when {
                    pauseFlush -> {
                        val bytes = drainUtteranceLocked(keepOverlapTail = false)
                        enqueueFinalLocked(
                            FinalAudioClip(
                                pcmBytes = bytes,
                                continuesUtterance = false,
                            ),
                        )
                        shouldWakeWorker = true
                    }

                    softRolloverFlush -> {
                        // Silence-dip rollover is already at a word/clause boundary: do not keep a half-word tail
                        val bytes = drainUtteranceLocked(keepOverlapTail = false)
                        enqueueFinalLocked(
                            FinalAudioClip(
                                pcmBytes = bytes,
                                continuesUtterance = true,
                            ),
                        )
                        shouldWakeWorker = true
                    }

                    hardRolloverFlush -> {
                        val bytes = drainUtteranceLocked(keepOverlapTail = true)
                        enqueueFinalLocked(
                            FinalAudioClip(
                                pcmBytes = bytes,
                                continuesUtterance = true,
                            ),
                        )
                        shouldWakeWorker = true
                    }

                    noiseDiscard -> {
                        utteranceBuffer.reset()
                        hasVoicedInBuffer = false
                        voicedAudioMs = 0L
                        trailingSilenceMs = 0L
                        activeClipDurationMs = 0L
                        lastDraftDurationMs = 0L
                        currentUtteranceGeneration++
                        pendingDraftClip = null
                    }

                    else -> {
                        val enoughForFirstDraft = (lastDraftDurationMs == 0L) &&
                            (activeClipDurationMs >= FIRST_DRAFT_TRIGGER_MS) &&
                            (voicedAudioMs >= MIN_DRAFT_VOICED_MS)
                        val enoughForNextDraft = (lastDraftDurationMs > 0L) &&
                            ((activeClipDurationMs - lastDraftDurationMs) >= DRAFT_STEP_MS) &&
                            (activeClipDurationMs < SOFT_ROLLOVER_MS)
                        if ((enoughForFirstDraft || enoughForNextDraft) &&
                            (trailingSilenceMs < DRAFT_SILENCE_SUPPRESS_MS) &&
                            pendingFinalClips.isEmpty()
                        ) {
                            val snapshotBytes = utteranceBuffer.toByteArray()
                            if (snapshotBytes.isNotEmpty()) {
                                pendingDraftClip = DraftAudioClip(
                                    pcmBytes = snapshotBytes,
                                    utteranceGeneration = currentUtteranceGeneration,
                                )
                                lastDraftDurationMs = activeClipDurationMs
                                shouldWakeWorker = true
                            }
                        }
                    }
                }
            }
        }

        if (shouldWakeWorker) {
            workSignal?.trySend(Unit)
        }
    }

    override fun disconnect() {
        isConnected.set(false)
        isReady.set(false)
        synchronized(segmentLock) {
            utteranceBuffer.reset()
            hasVoicedInBuffer = false
            voicedAudioMs = 0L
            trailingSilenceMs = 0L
            activeClipDurationMs = 0L
            lastDraftDurationMs = 0L
            currentUtteranceGeneration++
            preRollBuffer.clear()
            preRollBytes = 0
            pendingFinalClips.clear()
            pendingDraftClip = null
        }
        workSignal?.close()
        workSignal = null
        // LiteRT-LM's native cancelProcess() SIGSEGVs when idle; cancel cooperatively instead
        // and let NonCancellable in-flight turns drain before inferenceJob's finally calls close().
        inferenceJob?.cancel()
        listener = null
    }

    private fun enqueueFinalLocked(clip: FinalAudioClip) {
        pendingDraftClip = null
        while (pendingFinalClips.size >= MAX_QUEUED_CLIPS) {
            pendingFinalClips.removeFirst()
        }
        pendingFinalClips.addLast(clip)
    }

    private fun dequeueNextTaskLocked(): InferenceTask? {
        if (pendingFinalClips.isNotEmpty()) {
            return InferenceTask.Final(pendingFinalClips.removeFirst())
        }
        val draft = pendingDraftClip
        if (draft != null) {
            pendingDraftClip = null
            if (draft.utteranceGeneration == currentUtteranceGeneration) {
                return InferenceTask.Draft(draft)
            }
        }
        return null
    }

    private fun isDraftStillCurrent(utteranceGeneration: Long): Boolean {
        return synchronized(segmentLock) {
            (utteranceGeneration == currentUtteranceGeneration) && pendingFinalClips.isEmpty()
        }
    }

    private fun obtainFreshConversation(
        engine: Gemma4EngineHandle,
        mode: ConversationMode,
    ): Gemma4ConversationHandle {
        val existing = activeConversation
        if ((existing != null) && conversationUnused && (activeConversationMode == mode)) {
            conversationUnused = false
            return existing
        }
        activeConversation = null
        activeConversationMode = null
        conversationUnused = false
        runCatching { existing?.close() }
        val systemInstruction = if (mode == ConversationMode.DRAFT) {
            DRAFT_SYSTEM_INSTRUCTION
        } else {
            SYSTEM_INSTRUCTION
        }
        val created = engine.createConversation(systemInstruction)
        activeConversation = created
        activeConversationMode = mode
        return created
    }

    private fun releaseConversationAfterTurn(conversation: Gemma4ConversationHandle) {
        if (activeConversation === conversation) {
            activeConversation = null
            activeConversationMode = null
            conversationUnused = false
        }
        runCatching { conversation.close() }
    }

    private suspend fun processDraftAudioClip(
        engine: Gemma4EngineHandle,
        clip: DraftAudioClip,
        utteranceState: ActiveUtteranceState,
    ) {
        if (clip.pcmBytes.isEmpty() || !isConnected.get() || !isDraftStillCurrent(clip.utteranceGeneration)) {
            return
        }
        val clipDurationMs = (clip.pcmBytes.size * 1000L) / BYTES_PER_SECOND
        val wavBytes = PcmAudioUtils.wrapPcm16AsWav(clip.pcmBytes)
        val segmentId = utteranceState.ensureSegmentId(segmentCounter)
        val baseIt = utteranceState.committedItalian
        val baseEn = utteranceState.committedEnglish
        val previousDraftEn = utteranceState.activeDraftEnglish
        val hints = cachedEntityHints
        val maxTokens = computeDraftMaxTokens(clipDurationMs)

        val conversation = obtainFreshConversation(engine, ConversationMode.DRAFT)
        val rawResponse = StringBuilder()
        var lastDisplayedEn = mergeSegmentText(baseEn, previousDraftEn)
        var bestDraftEn = previousDraftEn
        val inferenceStartMs = System.currentTimeMillis()

        try {
            withContext(NonCancellable) {
                conversation.streamAudioPrompt(
                    wavBytes = wavBytes,
                    prompt = buildDraftPrompt(),
                    maxOutputTokens = maxTokens,
                ).collect { chunkText ->
                    if (!isConnected.get() || chunkText.isEmpty() || !isDraftStillCurrent(clip.utteranceGeneration)) {
                        return@collect
                    }
                    rawResponse.append(chunkText)
                    val parsedEn = parseDraftResponse(rawResponse.toString()) ?: return@collect
                    if (isLeakedPromptOrContext("", parsedEn, activeContextNote)) return@collect
                    val cleanEn = CallTranslationEnhancer.polishEnglishPhoneTranslation(
                        italianNormalized = "",
                        englishRaw = parsedEn,
                        entityHints = hints,
                    )
                    if (cleanEn.isBlank() || isLikelyHallucination(cleanEn, clipDurationMs)) return@collect

                    val stabilized = stabilizeDraftText(
                        previousDraft = bestDraftEn,
                        candidateDraft = cleanEn,
                    )
                    val mergedEn = mergeSegmentText(baseEn, stabilized)
                    if ((mergedEn != lastDisplayedEn) && (mergedEn.length >= lastDisplayedEn.length)) {
                        lastDisplayedEn = mergedEn
                        bestDraftEn = stabilized
                        listener?.onSegmentUpdate(
                            segmentId = segmentId,
                            originalSpeech = baseIt.ifBlank { null },
                            translatedEnglish = mergedEn,
                            isTurnComplete = false,
                            deferTts = true,
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            releaseConversationAfterTurn(conversation)
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Gemma-4-E2B draft error on $segmentId", t)
            releaseConversationAfterTurn(conversation)
            return
        }

        releaseConversationAfterTurn(conversation)
        val elapsedMs = System.currentTimeMillis() - inferenceStartMs
        Log.i(TAG, "Draft $segmentId (${clipDurationMs}ms audio, maxTok=$maxTokens) decoded in ${elapsedMs}ms")

        if (!isConnected.get() || !isDraftStillCurrent(clip.utteranceGeneration)) return

        val finalDraftRaw = parseDraftResponse(rawResponse.toString()) ?: return
        if (isLeakedPromptOrContext("", finalDraftRaw, activeContextNote)) return
        val cleanDraft = CallTranslationEnhancer.polishEnglishPhoneTranslation(
            italianNormalized = "",
            englishRaw = finalDraftRaw,
            entityHints = hints,
        )
        if (cleanDraft.isBlank() || isLikelyHallucination(cleanDraft, clipDurationMs)) return

        val stabilized = stabilizeDraftText(
            previousDraft = previousDraftEn,
            candidateDraft = cleanDraft,
        )
        utteranceState.activeDraftEnglish = stabilized
        val mergedEn = mergeSegmentText(baseEn, stabilized)
        if (mergedEn != lastDisplayedEn) {
            listener?.onSegmentUpdate(
                segmentId = segmentId,
                originalSpeech = baseIt.ifBlank { null },
                translatedEnglish = mergedEn,
                isTurnComplete = false,
                deferTts = true,
            )
        }
    }

    private suspend fun processFinalAudioClip(
        engine: Gemma4EngineHandle,
        clip: FinalAudioClip,
        utteranceState: ActiveUtteranceState,
    ) {
        val pcmClip = clip.pcmBytes
        if (pcmClip.isEmpty() || !isConnected.get()) return
        val clipDurationMs = (pcmClip.size * 1000L) / BYTES_PER_SECOND
        val wavBytes = PcmAudioUtils.wrapPcm16AsWav(pcmClip)
        val segmentId = utteranceState.ensureSegmentId(segmentCounter)
        val baseIt = utteranceState.committedItalian
        val baseEn = utteranceState.committedEnglish
        val previousDraftEn = utteranceState.activeDraftEnglish
        val displayedBeforeFinal = mergeSegmentText(baseEn, previousDraftEn)
        val hasActiveDraft = previousDraftEn.isNotBlank()

        val conversation = obtainFreshConversation(engine, ConversationMode.FINAL)
        val prompt = buildSegmentPrompt()
        val hints = cachedEntityHints
        val maxTokens = computeFinalMaxTokens(clipDurationMs)

        val rawResponse = StringBuilder()
        var lastEmittedIt = baseIt
        var lastEmittedEn = displayedBeforeFinal
        var emittedPartial = false

        val inferenceStartMs = System.currentTimeMillis()
        try {
            withContext(NonCancellable) {
                conversation.streamAudioPrompt(
                    wavBytes = wavBytes,
                    prompt = prompt,
                    maxOutputTokens = maxTokens,
                ).collect { chunkText ->
                    if (!isConnected.get() || chunkText.isEmpty()) return@collect
                    rawResponse.append(chunkText)
                    val (italian, english, isNoSpeech) = parseBilingualResponse(rawResponse.toString())
                    if (!isNoSpeech && !isLeakedPromptOrContext(italian, english, activeContextNote)) {
                        val normIt = if (italian.isNotBlank()) {
                            CallTranslationEnhancer
                                .normalizeItalianForTranslation(italian)
                                .ifBlank { italian }
                        } else {
                            ""
                        }
                        val cleanEn = if (english.isNotBlank()) {
                            CallTranslationEnhancer.polishEnglishPhoneTranslation(
                                italianNormalized = normIt,
                                englishRaw = english,
                                entityHints = hints,
                            )
                        } else {
                            ""
                        }
                        if (cleanEn.isNotBlank() && isLikelyHallucination(cleanEn, clipDurationMs)) {
                            return@collect
                        }
                        val mergedIt = mergeSegmentText(baseIt, normIt)
                        val mergedEn = mergeSegmentText(baseEn, cleanEn)
                        // Avoid shrinking an already-visible live draft while the grounded final pass streams up to it
                        val allowPartialEn = !hasActiveDraft || (mergedEn.length >= displayedBeforeFinal.length)
                        val effectiveEn = if (allowPartialEn) mergedEn else displayedBeforeFinal
                        if ((mergedIt != lastEmittedIt) || (effectiveEn != lastEmittedEn)) {
                            lastEmittedIt = mergedIt
                            lastEmittedEn = effectiveEn
                            emittedPartial = true
                            listener?.onSegmentUpdate(
                                segmentId = segmentId,
                                originalSpeech = mergedIt.ifBlank { null },
                                translatedEnglish = effectiveEn.ifBlank { null },
                                isTurnComplete = false,
                                deferTts = true,
                            )
                        }
                    }
                }
            }
        } catch (ce: CancellationException) {
            releaseConversationAfterTurn(conversation)
            throw ce
        } catch (t: Throwable) {
            Log.w(TAG, "Gemma-4-E2B inference error on $segmentId", t)
            releaseConversationAfterTurn(conversation)
            return
        }

        releaseConversationAfterTurn(conversation)
        val elapsedMs = System.currentTimeMillis() - inferenceStartMs
        Log.i(TAG, "Turn $segmentId (${clipDurationMs}ms audio, maxTok=$maxTokens) decoded in ${elapsedMs}ms")

        if (!isConnected.get()) return
        val rawText = rawResponse.toString()
        val (parsedIt, parsedEn, isNoSpeech) = parseBilingualResponse(rawText)
        val fallbackPair = if (!isNoSpeech &&
            parsedIt.isBlank() &&
            parsedEn.isBlank()
        ) {
            parseUntaggedBilingualFallback(rawText)
        } else {
            null
        }
        val effectiveRawIt = parsedIt.ifBlank { fallbackPair?.first.orEmpty() }
        val effectiveRawEn = parsedEn.ifBlank { fallbackPair?.second.orEmpty() }
        val finalIt = CallTranslationEnhancer
            .normalizeItalianForTranslation(effectiveRawIt)
            .ifBlank { effectiveRawIt.trim() }
        val finalEn = if (effectiveRawEn.isNotBlank() || finalIt.isNotBlank()) {
            CallTranslationEnhancer.polishEnglishPhoneTranslation(
                italianNormalized = finalIt,
                englishRaw = effectiveRawEn.ifBlank { finalIt },
                entityHints = hints,
            )
        } else {
            ""
        }

        val isEmpty = finalIt.isBlank() && finalEn.isBlank()
        val isLeaked = isLeakedPromptOrContext(effectiveRawIt, effectiveRawEn, activeContextNote)
        val isHallucinated = finalEn.isNotBlank() && isLikelyHallucination(finalEn, clipDurationMs)
        val dropped = isNoSpeech || isEmpty || isLeaked || isHallucinated

        if (dropped) {
            Log.d(
                TAG,
                "Dropped clip $segmentId (noSpeech=$isNoSpeech, empty=$isEmpty, leaked=$isLeaked, hallucinated=$isHallucinated, rawLen=${rawText.length})",
            )
            utteranceState.activeDraftEnglish = ""
            if (previousDraftEn.isNotBlank()) {
                // Preserve already-displayed live draft so the next clause opens a fresh bubble instead of overwriting
                val preservedEn = mergeSegmentText(baseEn, previousDraftEn)
                val finalizeBubble = !clip.continuesUtterance ||
                    endsWithSentencePunctuation(preservedEn) ||
                    (preservedEn.length >= MAX_MERGED_CHARS)
                if (finalizeBubble) {
                    utteranceState.reset()
                } else {
                    utteranceState.committedEnglish = preservedEn
                }
                listener?.onSegmentUpdate(
                    segmentId = segmentId,
                    originalSpeech = baseIt.ifBlank { null },
                    translatedEnglish = preservedEn,
                    isTurnComplete = finalizeBubble,
                    deferTts = !finalizeBubble,
                )
            } else if (emittedPartial && baseEn.isNotBlank()) {
                listener?.onSegmentUpdate(
                    segmentId = segmentId,
                    originalSpeech = baseIt,
                    translatedEnglish = baseEn,
                    isTurnComplete = !clip.continuesUtterance,
                    deferTts = true,
                )
                if (!clip.continuesUtterance) utteranceState.reset()
            } else if (!clip.continuesUtterance && baseEn.isNotBlank()) {
                listener?.onSegmentUpdate(
                    segmentId = segmentId,
                    originalSpeech = baseIt.ifBlank { null },
                    translatedEnglish = baseEn,
                    isTurnComplete = true,
                    deferTts = false,
                )
                utteranceState.reset()
            } else if (!clip.continuesUtterance) {
                utteranceState.reset()
            }
            return
        }

        utteranceState.activeDraftEnglish = ""
        val mergedIt = mergeSegmentText(baseIt, finalIt)
        val mergedEn = mergeSegmentText(baseEn, finalEn)
        val reachedSentenceBoundary = !clip.continuesUtterance ||
            endsWithSentencePunctuation(mergedEn) ||
            (mergedEn.length >= MAX_MERGED_CHARS)

        if (reachedSentenceBoundary) {
            utteranceState.reset()
        } else {
            utteranceState.committedItalian = mergedIt
            utteranceState.committedEnglish = mergedEn
        }

        listener?.onSegmentUpdate(
            segmentId = segmentId,
            originalSpeech = mergedIt.ifBlank { null },
            translatedEnglish = mergedEn.ifBlank { null },
            isTurnComplete = reachedSentenceBoundary,
            deferTts = !reachedSentenceBoundary,
        )
    }

    private fun appendPreRollLocked(chunk: ByteArray) {
        preRollBuffer.addLast(chunk)
        preRollBytes += chunk.size
        while ((preRollBytes > PRE_ROLL_MAX_BYTES) && preRollBuffer.isNotEmpty()) {
            val removed = preRollBuffer.removeFirst()
            preRollBytes -= removed.size
        }
    }

    private fun drainUtteranceLocked(keepOverlapTail: Boolean): ByteArray {
        val bytes = utteranceBuffer.toByteArray()
        utteranceBuffer.reset()
        trailingSilenceMs = 0L
        lastDraftDurationMs = 0L
        currentUtteranceGeneration++
        if (keepOverlapTail && (bytes.size > OVERLAP_TAIL_BYTES)) {
            val startIdx = (bytes.size - OVERLAP_TAIL_BYTES) and 1.inv()
            val tailLen = bytes.size - startIdx
            utteranceBuffer.write(bytes, startIdx, tailLen)
            val tailMs = (tailLen * 1000L) / BYTES_PER_SECOND
            hasVoicedInBuffer = true
            voicedAudioMs = tailMs
            activeClipDurationMs = tailMs
        } else {
            hasVoicedInBuffer = false
            voicedAudioMs = 0L
            activeClipDurationMs = 0L
        }
        return bytes
    }

    internal companion object {
        const val TAG = "Gemma4LiveTrans"
        const val SAMPLE_RATE_HZ = CallRecorder.SAMPLE_RATE_HZ
        const val BYTES_PER_SECOND = SAMPLE_RATE_HZ * 2
        const val PRE_ROLL_MAX_BYTES = (BYTES_PER_SECOND * 320) / 1000
        const val OVERLAP_TAIL_BYTES = (BYTES_PER_SECOND * 280) / 1000
        const val MIN_UTTERANCE_MS = 340L
        const val UTTERANCE_PAUSE_MS = 420L
        const val FAST_PAUSE_MIN_CLIP_MS = 1_800L
        const val FAST_UTTERANCE_PAUSE_MS = 300L
        const val FIRST_DRAFT_TRIGGER_MS = 1_300L
        const val MIN_DRAFT_VOICED_MS = 750L
        const val DRAFT_STEP_MS = 900L
        const val DRAFT_SILENCE_SUPPRESS_MS = 160L
        const val SOFT_ROLLOVER_MS = 5_500L
        const val SOFT_ROLLOVER_DIP_MS = 140L
        const val HARD_ROLLOVER_MS = 7_000L
        const val TRIGGER_PEAK_THRESHOLD = 220
        const val MAX_QUEUED_CLIPS = 4
        const val MAX_MERGED_CHARS = 160

        const val DRAFT_SYSTEM_INSTRUCTION =
            "Translate the OTHER SPEAKER's partial Italian or English phone audio into clean English.\n" +
                "Reply with ONLY one line, or [SILENCE] if no clear speech:\n" +
                "EN: <accurate English so far>\n" +
                "Translate only words clearly heard; never guess unfinished words."

        const val SYSTEM_INSTRUCTION =
            "You are a precise phone-call speech transcriber and translator.\n" +
                "Listen carefully to the OTHER SPEAKER's audio. The speaker may speak Italian, English, or switch between both.\n" +
                "Step 1: Transcribe the exact spoken words on ORIGINAL: in the language actually spoken.\n" +
                "Step 2: Translate accurately into natural English on EN: (if already spoken in English, write that English sentence cleanly on EN:).\n" +
                "Reply with ONLY those 2 lines, or [SILENCE] if only ringtone, hold music, or noise:\n" +
                "ORIGINAL: <exact spoken words>\n" +
                "EN: <accurate English translation>\n" +
                "Never guess unheard words or repeat instructions."

        internal fun buildDraftPrompt(): String =
            "Translate spoken words so far into English."

        internal fun buildSegmentPrompt(): String =
            "Transcribe and translate."

        internal fun computeDraftMaxTokens(clipDurationMs: Long): Int {
            val seconds = (clipDurationMs.coerceAtLeast(300L)) / 1000.0
            return ((seconds * 9.0) + 16.0).roundToInt().coerceIn(28, 80)
        }

        internal fun computeFinalMaxTokens(clipDurationMs: Long): Int {
            val seconds = (clipDurationMs.coerceAtLeast(300L)) / 1000.0
            return ((seconds * 22.0) + 36.0).roundToInt().coerceIn(64, 160)
        }

        internal fun parseUntaggedBilingualFallback(rawText: String): Pair<String, String>? {
            val cleaned = rawText
                .replace("```text", "")
                .replace("```", "")
                .trim()
            if (cleaned.isEmpty() || isSilenceToken(cleaned)) return null
            val lines = cleaned.lineSequence()
                .map { it.trim().removePrefix("- ").removePrefix("* ").replace("**", "").trim() }
                .filter { it.isNotEmpty() && !isSilenceToken(it) }
                .toList()
            if (lines.isEmpty()) return null
            if (PROMPT_ECHO_MARKERS.any { cleaned.lowercase().contains(it) }) return null
            return if (lines.size >= 2) {
                val orig = stripPromptArtifacts(lines.first())
                val en = stripPromptArtifacts(lines.asSequence().drop(1).joinToString(" "))
                if (en.isBlank() && orig.isBlank()) null else orig to en.ifBlank { orig }
            } else {
                val single = parseDraftResponse(cleaned) ?: return null
                "" to single
            }
        }

        internal fun parseDraftResponse(rawText: String): String? {
            val (_, english, isNoSpeech) = parseBilingualResponse(rawText)
            if (isNoSpeech) return null
            if (english.isNotBlank()) return english

            val cleaned = rawText
                .replace("```text", "")
                .replace("```", "")
                .trim()
            if (cleaned.isEmpty() || isSilenceToken(cleaned)) return null
            if (ORIGINAL_PREFIX_REGEX.containsMatchIn(cleaned)) return null

            val singleLine = stripPromptArtifacts(cleaned)
            if (singleLine.isBlank() || isSilenceToken(singleLine)) return null
            if (PROMPT_ECHO_MARKERS.any { singleLine.lowercase().contains(it) }) return null
            return singleLine
        }

        internal fun isLikelyHallucination(text: String, clipDurationMs: Long): Boolean {
            val words = text.trim()
                .split(WHITESPACE_REGEX)
                .asSequence()
                .map(::normalizeOverlapWord)
                .filter { it.isNotEmpty() }
                .toList()
            if (words.isEmpty()) return false

            // 1. Detect impossible speech rate on short clips (hallucinated paragraph from a noise blip)
            if (clipDurationMs in (1L..2_499L)) {
                val clipSeconds = clipDurationMs / 1000.0
                val maxReasonableWords = ((clipSeconds * 5.0) + 8.0).roundToInt()
                if (words.size > maxReasonableWords) {
                    return true
                }
            }

            // 2. Detect single-word stutter loops (>= 5 consecutive identical words)
            var consecutiveSame = 1
            for (i in 1 until words.size) {
                if (words[i] == words[i - 1]) {
                    consecutiveSame++
                    if (consecutiveSame >= 5) return true
                } else {
                    consecutiveSame = 1
                }
            }

            // 3. Detect consecutive repeating 2-word or 3-word phrase loops (e.g. "the bank the bank the bank")
            for (ngramSize in 2..3) {
                if (words.size < (ngramSize * 3)) continue
                for (i in 0..(words.size - (ngramSize * 3))) {
                    val matches = (0 until ngramSize).all { offset ->
                        (words[i + offset] == words[i + ngramSize + offset]) &&
                            (words[i + offset] == words[i + (ngramSize * 2) + offset])
                    }
                    if (matches) return true
                }
            }

            return false
        }

        internal fun stabilizeDraftText(previousDraft: String, candidateDraft: String): String {
            val prev = previousDraft.trim()
            val cand = candidateDraft.trim()
            if (prev.isEmpty()) return cand
            if (cand.isEmpty()) return prev

            val prevWords = prev.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
            val candWords = cand.split(WHITESPACE_REGEX).filter { it.isNotBlank() }
            // Avoid jarring backward flash if a newer growing-window draft transiently truncates the tail
            if ((candWords.size + 2) < prevWords.size) {
                val sharedPrefix = prevWords.zip(candWords).takeWhile { (a, b) ->
                    normalizeOverlapWord(a) == normalizeOverlapWord(b)
                }.size
                if (sharedPrefix < minOf(2, candWords.size)) {
                    return prev
                }
            }
            return cand
        }

        internal fun mergeSegmentText(existing: String, addition: String): String {
            val left = existing.replace('\n', ' ').replace(WHITESPACE_REGEX, " ").trim()
            val right = addition.replace('\n', ' ').replace(WHITESPACE_REGEX, " ").trim()
            if (left.isEmpty()) return right
            if (right.isEmpty()) return left
            if (left.endsWith(right, ignoreCase = true)) return left

            val leftWords = left.split(' ')
            val rightWords = right.split(' ')
            val maxOverlap = minOf(4, leftWords.size, rightWords.size)
            for (overlapCount in maxOverlap downTo 1) {
                val leftTail = leftWords.subList(leftWords.size - overlapCount, leftWords.size)
                val rightHead = rightWords.subList(0, overlapCount)
                val matched = leftTail.indices.all { idx ->
                    (normalizeOverlapWord(leftTail[idx]) == normalizeOverlapWord(rightHead[idx])) &&
                        normalizeOverlapWord(leftTail[idx]).isNotEmpty()
                }
                if (matched) {
                    val remaining = rightWords.asSequence().drop(overlapCount).joinToString(" ").trim()
                    return if (remaining.isEmpty()) left else "$left $remaining"
                }
            }
            return "$left $right"
        }

        private fun normalizeOverlapWord(word: String): String =
            word.lowercase().trim { !it.isLetterOrDigit() }

        private fun endsWithSentencePunctuation(text: String): Boolean =
            text.trimEnd().let { it.endsWith('.') || it.endsWith('?') || it.endsWith('!') }

        private fun stripPromptArtifacts(text: String): String = text
            .replace(PROMPT_ARTIFACT_STRIP_REGEX, "")
            .replace('\n', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()
            .trimEnd(',', ';', ':')
            .trim()

        internal fun isLeakedPromptOrContext(
            italian: String,
            english: String,
            contextNote: String,
        ): Boolean {
            val combined = "$italian $english".trim().lowercase()
            if (combined.isEmpty()) return false
            if (PROMPT_ECHO_MARKERS.any { combined.contains(it) }) {
                return true
            }
            val cleanContext = contextNote.trim()
            if (cleanContext.length >= 24) {
                // Reject lines parroting USER NOTEPAD labels or long personal bio substrings
                if (CONTEXT_LABEL_REGEX.containsMatchIn(combined)) {
                    return true
                }
                val normalizedContext = cleanContext.lowercase().replace(WHITESPACE_REGEX, " ")
                val normIt = italian.trim().lowercase().replace(WHITESPACE_REGEX, " ")
                val normEn = english.trim().lowercase().replace(WHITESPACE_REGEX, " ")
                if (((normEn.length >= 20) && normalizedContext.contains(normEn)) ||
                    ((normIt.length >= 20) && normalizedContext.contains(normIt))
                ) {
                    return true
                }
            }
            return false
        }

        internal fun parseBilingualResponse(rawText: String): ParsedBilingualTurn {
            val cleaned = rawText
                .replace("```text", "")
                .replace("```", "")
                .trim()
            if (cleaned.isEmpty()) {
                return ParsedBilingualTurn(italian = "", english = "", isNoSpeech = false)
            }
            if (isSilenceToken(cleaned)) {
                return ParsedBilingualTurn(italian = "", english = "", isNoSpeech = true)
            }

            // Normalize inline separators like "IT: ... | EN: ..." into separate lines
            val normalizedLines = cleaned
                .replace(INLINE_SECTION_REGEX, "\n$1:")
                .lineSequence()

            var itPart = ""
            var enPart = ""
            var untaggedPreamble = ""
            var hasExplicitEnTag = false
            var mode = 0 // 1 = ORIGINAL/IT, 2 = EN
            for (rawLine in normalizedLines) {
                val line = rawLine.trim()
                    .removePrefix("- ")
                    .removePrefix("* ")
                    .replace("**", "")
                    .trimEnd('|')
                    .trim()
                if (line.isEmpty()) continue
                val origMatch = ORIGINAL_PREFIX_REGEX.find(line)
                val enMatch = ENGLISH_PREFIX_REGEX.find(line)
                when {
                    origMatch != null -> {
                        mode = 1
                        val value = line.substring(origMatch.range.last + 1).trim()
                        if (isSilenceToken(value)) {
                            return ParsedBilingualTurn(italian = "", english = "", isNoSpeech = true)
                        }
                        itPart = if (itPart.isEmpty()) value else "$itPart $value"
                    }

                    enMatch != null -> {
                        mode = 2
                        hasExplicitEnTag = true
                        val value = line.substring(enMatch.range.last + 1).trim()
                        if (isSilenceToken(value)) {
                            return ParsedBilingualTurn(italian = "", english = "", isNoSpeech = true)
                        }
                        enPart = if (enPart.isEmpty()) value else "$enPart $value"
                    }

                    mode == 1 -> {
                        itPart = if (itPart.isEmpty()) line else "$itPart $line"
                    }

                    mode == 2 -> {
                        enPart = if (enPart.isEmpty()) line else "$enPart $line"
                    }

                    else -> {
                        // Save line before EN: only if an explicit EN: line follows (model omitted IT:/ORIGINAL:)
                        untaggedPreamble = if (untaggedPreamble.isEmpty()) line else "$untaggedPreamble $line"
                    }
                }
            }

            if (itPart.isEmpty() && hasExplicitEnTag && untaggedPreamble.isNotBlank()) {
                itPart = untaggedPreamble
            }

            val finalIt = stripPromptArtifacts(itPart)
            val finalEn = stripPromptArtifacts(enPart)
            val noSpeech = isSilenceToken(finalIt) || isSilenceToken(finalEn)
            return ParsedBilingualTurn(
                italian = if (noSpeech) "" else finalIt,
                english = if (noSpeech) "" else finalEn,
                isNoSpeech = noSpeech,
            )
        }

        private fun isSilenceToken(value: String): Boolean {
            val trimmed = value.trim()
            return trimmed.isNotEmpty() && (
                trimmed.contains("[NO_SPEECH]", ignoreCase = true) ||
                    trimmed.equals("NO_SPEECH", ignoreCase = true) ||
                    trimmed.contains("[SILENCE]", ignoreCase = true) ||
                    trimmed.equals("SILENCE", ignoreCase = true)
                )
        }

        private val INLINE_SECTION_REGEX = Regex(
            "\\s*\\|\\s*(IT|ITALIAN|ORIGINAL|SPEECH|TRANSCRIPT|EN|ENGLISH|TRANSLATION):",
            RegexOption.IGNORE_CASE,
        )
        private val ORIGINAL_PREFIX_REGEX = Regex("^(?:IT|ITALIAN|ORIGINAL|SPEECH|TRANSCRIPT)\\s*:", RegexOption.IGNORE_CASE)
        private val ENGLISH_PREFIX_REGEX = Regex("^(?:EN|ENGLISH|TRANSLATION)\\s*:", RegexOption.IGNORE_CASE)
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val PROMPT_ARTIFACT_STRIP_REGEX = Regex(
            "\\b(?:earlier english(?:\\s+context)?|transcribe and translate(?: cleanly)?(?: with accurate spelling)?(?: the other speaker)?(?: accurately)?(?: and translate to english)?|with accurate spelling|transcribe the other speaker|translate spoken words so far(?: into english)?)\\b|(?:^|\\s)(?:Audio|ORIGINAL):",
            RegexOption.IGNORE_CASE,
        )
        private val CONTEXT_LABEL_REGEX = Regex("(city/address|current role|birthday|age:)\\b", RegexOption.IGNORE_CASE)
        private val PROMPT_ECHO_MARKERS = listOf(
            "translate this clip",
            "without repeating earlier turns",
            "earlier english context",
            "other speaker's speech",
            "transcribe the other speaker",
            "translate the other speaker",
            "never guess unheard words",
            "never guess unfinished words",
            "translate spoken words so far",
            "reply with only one line",
            "reply with only 2 lines",
        )
    }
}
