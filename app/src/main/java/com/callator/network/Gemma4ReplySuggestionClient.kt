package com.callator.network

import android.util.Log
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/**
 * Generates contextual AI Reply suggestions on-device using Gemma-4-E2B (`LiteRT-LM`)
 * while enforcing Callator's first-person speaker role guardrails and opening cache.
 */
class Gemma4ReplySuggestionClient(
    private val modelManager: Gemma4AudioModelManager,
    private val preferGpu: Boolean = true,
) {
    private val inferenceMutex = Mutex()
    private val turnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeTurnJob: Job? = null
    private val openingCacheLock = Any()
    private val openingCache = object : LinkedHashMap<OpeningCacheKey, List<ReplySuggestion>>(
        MAX_OPENING_CACHE_ENTRIES + 2,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<OpeningCacheKey, List<ReplySuggestion>>?,
        ): Boolean = size > MAX_OPENING_CACHE_ENTRIES
    }

    private data class OpeningCacheKey(
        val prefixHash: Int,
        val intention: String,
        val callDirection: CallDirection,
        val language: AiSuggestionLanguage,
        val tone: AiSuggestionTone,
    )

    suspend fun generateSuggestions(
        userNotepad: String,
        recentTurns: List<TranscriptTurnInput>,
        latestTurn: TranscriptTurnInput,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED,
        callIntention: String = "",
        callDirection: CallDirection = CallDirection.INCOMING,
        isOpeningTurn: Boolean = false,
        bypassOpeningCache: Boolean = false,
        onPartialSuggestions: (List<ReplySuggestion>) -> Unit = {},
    ): SuggestionResult = withContext(Dispatchers.IO) {
        if (userNotepad.isBlank()) {
            return@withContext SuggestionResult.Error("Add your personal context in AI Notes first.")
        }
        if (!modelManager.isModelAvailableOnDisk()) {
            return@withContext SuggestionResult.Error("Gemma-4-E2B model is not downloaded yet.")
        }

        val cleanIntention = callIntention.trim().take(ReplyPromptSupport.MAX_INTENTION_CHARS)
        val systemPrompt = buildString {
            append(ReplyPromptSupport.buildSystemPrompt(language = language, tone = tone))
            append("\n\n")
            append(ReplyPromptSupport.buildNotepadPrefix(userNotepad))
        }
        val openingKey = if (isOpeningTurn) {
            OpeningCacheKey(
                prefixHash = systemPrompt.hashCode(),
                intention = cleanIntention,
                callDirection = callDirection,
                language = language,
                tone = tone,
            )
        } else {
            null
        }
        if ((openingKey != null) && !bypassOpeningCache) {
            val cachedOpening = synchronized(openingCacheLock) { openingCache[openingKey] }
            if (!cachedOpening.isNullOrEmpty()) {
                return@withContext SuggestionResult.Success(cachedOpening)
            }
        }

        val dynamicTurnsPrompt = if (isOpeningTurn) {
            ReplyPromptSupport.buildOpeningPrompt(
                callIntention = cleanIntention,
                callDirection = callDirection,
            )
        } else {
            ReplyPromptSupport.buildTurnsPrompt(
                recentTurns = recentTurns,
                latestTurn = latestTurn,
                callIntention = cleanIntention,
                callDirection = callDirection,
            )
        }

        val maxOutputTokens = when (language) {
            AiSuggestionLanguage.BILINGUAL_IT_EN ->
                if (isOpeningTurn) MAX_OPENING_TOKENS_BILINGUAL else MAX_TOKENS_BILINGUAL
            AiSuggestionLanguage.ITALIAN_ONLY,
            AiSuggestionLanguage.ENGLISH_ONLY,
            -> if (isOpeningTurn) MAX_OPENING_TOKENS_SINGLE_LANGUAGE else MAX_TOKENS_SINGLE_LANGUAGE
        }

        val filterRoleReversed: (List<ReplySuggestion>) -> List<ReplySuggestion> = { list ->
            val roleSafe = list.filterNot {
                ReplyPromptSupport.isRoleReversedSuggestion(
                    suggestion = it,
                    userNotepad = userNotepad,
                    callDirection = callDirection,
                    callIntention = cleanIntention,
                )
            }
            ReplyPromptSupport.prioritizeDirectStatements(
                suggestions = roleSafe,
                isOpeningTurn = isOpeningTurn,
            )
        }
        val safePartialCallback: (List<ReplySuggestion>) -> Unit = { partialList ->
            val safe = filterRoleReversed(partialList)
            if (safe.isNotEmpty()) {
                onPartialSuggestions(safe)
            }
        }

        inferenceMutex.withLock {
            try {
                val engineResult = modelManager.ensureInitializedAsync(preferGpu).await()
                if (engineResult.isFailure) {
                    return@withLock SuggestionResult.Error(
                        engineResult.exceptionOrNull()?.message ?: "Failed to initialize Gemma-4-E2B",
                    )
                }
                val engine = engineResult.getOrThrow()

                val initialRaw = runConversationTurn(
                    engine = engine,
                    systemPrompt = systemPrompt,
                    userPrompt = dynamicTurnsPrompt,
                    maxOutputTokens = maxOutputTokens,
                    language = language,
                    onPartialSuggestions = safePartialCallback,
                ) ?: return@withLock SuggestionResult.Error("Gemma-4-E2B reply timed out.")

                val safeInitial = filterRoleReversed(initialRaw)
                val finalSuggestions = if (safeInitial.isEmpty() && initialRaw.isNotEmpty()) {
                    val correctionPrompt = buildString {
                        append(dynamicTurnsPrompt)
                        append("\n\nCRITICAL ROLE CORRECTION: Your previous draft answered as the business/staff. ")
                        append("YOU ARE THE FIRST-PERSON SPEAKER ('I'/'io') on this call")
                        if (cleanIntention.isNotBlank()) {
                            append(" (background goal: ")
                            append(cleanIntention)
                            append(')')
                        }
                        append(". Reply directly to OTHER SPEAKER JUST SAID without acting as staff.")
                    }
                    val retried = runConversationTurn(
                        engine = engine,
                        systemPrompt = systemPrompt,
                        userPrompt = correctionPrompt,
                        maxOutputTokens = maxOutputTokens,
                        language = language,
                        onPartialSuggestions = safePartialCallback,
                    )
                    retried?.let { filterRoleReversed(it) } ?: emptyList()
                } else {
                    safeInitial
                }

                if (finalSuggestions.isEmpty()) {
                    SuggestionResult.Error("Gemma-4-E2B returned an empty reply suggestion.")
                } else {
                    if (openingKey != null) {
                        synchronized(openingCacheLock) {
                            openingCache[openingKey] = finalSuggestions
                        }
                    }
                    SuggestionResult.Success(finalSuggestions)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Log.w(TAG, "Gemma-4-E2B reply generation failed", t)
                SuggestionResult.Error(t.message ?: "Gemma-4-E2B reply generation failed")
            }
        }
    }

    private suspend fun runConversationTurn(
        engine: Gemma4EngineHandle,
        systemPrompt: String,
        userPrompt: String,
        maxOutputTokens: Int,
        language: AiSuggestionLanguage,
        onPartialSuggestions: (List<ReplySuggestion>) -> Unit,
    ): List<ReplySuggestion>? {
        activeTurnJob?.join()
        val aborted = AtomicBoolean(false)
        val turnDeferred = turnScope.async {
            val conversation = engine.createConversation(systemPrompt)
            val buffer = StringBuilder()
            var lastEmittedCount = 0
            try {
                streamTurn(
                    flow = conversation.streamTextPrompt(
                        prompt = userPrompt,
                        maxOutputTokens = maxOutputTokens,
                    ),
                    buffer = buffer,
                    language = language,
                    aborted = aborted,
                ) { partial ->
                    if (partial.size >= lastEmittedCount) {
                        lastEmittedCount = partial.size
                        onPartialSuggestions(partial)
                    }
                }
                ReplyPromptSupport.parseSuggestions(
                    rawText = buffer.toString(),
                    language = language,
                    isFinal = true,
                )
            } finally {
                // Close only after streamTextPrompt finishes draining LiteRT-LM's native callbacks.
                runCatching { conversation.close() }
            }
        }
        activeTurnJob = turnDeferred

        return try {
            val suggestions = withTimeoutOrNull(INFERENCE_TIMEOUT_MS.milliseconds) {
                turnDeferred.await()
            }
            if (suggestions == null) {
                aborted.set(true)
            }
            suggestions
        } catch (ce: CancellationException) {
            aborted.set(true)
            throw ce
        }
    }

    private suspend fun streamTurn(
        flow: Flow<String>,
        buffer: StringBuilder,
        language: AiSuggestionLanguage,
        aborted: AtomicBoolean,
        onPartial: (List<ReplySuggestion>) -> Unit,
    ) {
        flow.collect { chunk ->
            if (aborted.get() || chunk.isEmpty()) return@collect
            buffer.append(chunk)
            val partial = ReplyPromptSupport.parseSuggestions(
                rawText = buffer.toString(),
                language = language,
                isFinal = false,
            )
            if (partial.isNotEmpty() && !aborted.get()) {
                onPartial(partial)
            }
        }
    }

    private companion object {
        const val TAG = "Gemma4ReplyClient"
        const val MAX_OPENING_CACHE_ENTRIES = 8
        const val MAX_TOKENS_BILINGUAL = 128
        const val MAX_OPENING_TOKENS_BILINGUAL = 160
        const val MAX_TOKENS_SINGLE_LANGUAGE = 80
        const val MAX_OPENING_TOKENS_SINGLE_LANGUAGE = 96
        const val INFERENCE_TIMEOUT_MS = 12_000L
    }
}
