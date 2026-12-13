package com.callator.network

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * Fast, high-accuracy on-device text translator powered by Gemma-4-E2B (`LiteRT-LM` GPU).
 * Pairs with Google's dedicated telephony `SpeechRecognizer` so ASR accuracy comes from
 * production Conformer speech models while Gemma-4 handles fluent, context-aware IT->EN
 * translation in ~250-400 ms with zero audio-encoder overhead.
 */
class Gemma4TextTranslator(
    private val modelManager: Gemma4AudioModelManager,
    private val preferGpu: Boolean = true,
) {
    private val inferenceMutex = Mutex()
    private val turnScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeTurnJob: Job? = null

    suspend fun translateCallTurnToEnglish(
        normalizedItalian: String,
        recentItalianTurns: List<String> = emptyList(),
        entityHints: List<String> = emptyList(),
    ): String? = withContext(Dispatchers.IO) {
        val source = normalizedItalian.trim()
        if (source.isEmpty()) return@withContext null
        if (!modelManager.isModelAvailableOnDisk()) return@withContext null

        val engineResult = modelManager.ensureInitializedAsync(preferGpu).await()
        if (engineResult.isFailure) return@withContext null
        val engine = engineResult.getOrThrow()

        val userPrompt = buildUserPrompt(
            sourceText = source,
            recentTurns = recentItalianTurns,
            entityHints = entityHints,
        )
        val maxTokens = computeMaxOutputTokens(source)

        inferenceMutex.withLock {
            activeTurnJob?.join()
            val aborted = AtomicBoolean(false)
            val startMs = System.currentTimeMillis()
            val turnDeferred = turnScope.async {
                val conversation = engine.createConversation(SYSTEM_INSTRUCTION)
                val buffer = StringBuilder()
                try {
                    conversation.streamTextPrompt(
                        prompt = userPrompt,
                        maxOutputTokens = maxTokens,
                    ).collect { chunk ->
                        if (aborted.get() || chunk.isEmpty()) return@collect
                        buffer.append(chunk)
                    }
                    buffer.toString()
                } finally {
                    // Close only after LiteRT-LM's native callback finishes draining.
                    runCatching { conversation.close() }
                }
            }
            activeTurnJob = turnDeferred

            val rawOutput = try {
                val result = withTimeoutOrNull(INFERENCE_TIMEOUT_MS.milliseconds) {
                    turnDeferred.await()
                }
                if (result == null) {
                    aborted.set(true)
                    Log.w(TAG, "Gemma-4 text translation timed out after ${INFERENCE_TIMEOUT_MS}ms")
                }
                result
            } catch (ce: CancellationException) {
                aborted.set(true)
                throw ce
            } ?: return@withLock null

            val elapsedMs = System.currentTimeMillis() - startMs
            val cleaned = sanitizeTranslationOutput(rawOutput, source) ?: return@withLock null
            val polished = CallTranslationEnhancer.polishEnglishPhoneTranslation(
                italianNormalized = source,
                englishRaw = cleaned,
                entityHints = entityHints,
            )
            if (polished.isBlank()) return@withLock null
            Log.i(TAG, "Gemma-4 text turn (${source.length} chars, maxTok=$maxTokens) translated in ${elapsedMs}ms")
            polished
        }
    }

    internal companion object {
        private const val TAG = "Gemma4TextTrans"
        private const val INFERENCE_TIMEOUT_MS = 3_500L

        const val SYSTEM_INSTRUCTION =
            "You are a precise Italian-to-English phone call translator.\n" +
                "Translate the speaker's exact words into natural, grammatically accurate English.\n" +
                "Preserve proper nouns, organizations, numbers, and dates accurately.\n" +
                "If the text is already in English, output clean English.\n" +
                "Output ONLY the single-line English translation. Never add commentary, quotes, or extra facts."

        internal fun computeMaxOutputTokens(sourceText: String): Int {
            val words = sourceText.trim().split(WHITESPACE_REGEX).count { it.isNotBlank() }
            return ((words * 2) + 18).coerceIn(24, 96)
        }

        internal fun buildUserPrompt(
            sourceText: String,
            recentTurns: List<String>,
            entityHints: List<String>,
        ): String = buildString {
            val contextLines = recentTurns
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
                .takeLast(2)
            if (contextLines.isNotEmpty()) {
                append("Previous: ")
                append(contextLines.joinToString(" / ").take(180))
                append('\n')
            }
            val cleanHints = entityHints
                .asSequence()
                .map { it.trim() }
                .filter { it.length >= 2 }
                .distinct()
                .take(8)
                .toList()
            if (cleanHints.isNotEmpty()) {
                append("Names/terms: ")
                append(cleanHints.joinToString(", "))
                append('\n')
            }
            append("Translate to English: ")
            append(sourceText.trim())
        }

        internal fun sanitizeTranslationOutput(rawOutput: String, sourceText: String): String? {
            val cleaned = rawOutput
                .replace("```text", "")
                .replace("```", "")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { line ->
                    line.replace(LEADING_LABEL_REGEX, "").trim()
                }
                .firstOrNull { it.isNotEmpty() }
                ?.trim('"', '\'', '“', '”')
                ?.replace(WHITESPACE_REGEX, " ")
                ?.trim()
                ?: return null

            if (cleaned.isEmpty()) return null
            val lower = cleaned.lowercase()
            if (PROMPT_ECHO_MARKERS.any { lower.contains(it) }) return null

            val sourceWords = sourceText.trim().split(WHITESPACE_REGEX).count { it.isNotBlank() }
            val outWords = cleaned.split(WHITESPACE_REGEX).count { it.isNotBlank() }
            val maxAllowedWords = ((sourceWords * 2.5) + 8.0).roundToInt()
            if (outWords > maxAllowedWords) return null

            return cleaned
        }

        private val WHITESPACE_REGEX = Regex("\\s+")
        private val LEADING_LABEL_REGEX = Regex("^(?:EN|ENGLISH|TRANSLATION)\\s*:\\s*", RegexOption.IGNORE_CASE)
        private val PROMPT_ECHO_MARKERS = listOf(
            "translate to english:",
            "output only the single-line",
            "never add commentary",
            "italian-to-english phone call translator",
        )
    }
}
