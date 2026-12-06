package com.callator.network

import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import org.json.JSONObject

data class ReplySuggestion(
    val italian: String,
    val english: String
)

data class TranscriptTurnInput(
    val originalSpeech: String,
    val translatedEnglish: String
)

sealed interface SuggestionResult {
    data class Success(val suggestions: List<ReplySuggestion>) : SuggestionResult
    data class Error(val message: String) : SuggestionResult
    data object Cancelled : SuggestionResult
}

internal object ReplyPromptSupport {
    const val MAX_NOTEPAD_CHARS = 1200
    private const val MAX_RECENT_TURNS = 3
    private const val MAX_HISTORY_TURN_CHARS = 110
    private const val MAX_LATEST_TURN_CHARS = 240

    private val LEADING_BULLET_REGEX = Regex("^([0-9]+[.)]|[-*•])\\s*")
    private val JSON_NOISE_REGEX = Regex("^[\"{}\\[\\],]+|^\"(suggestions|italian|english)\"\\s*:")

    fun buildSystemPrompt(
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED
    ): String {
        val toneRule = when (tone) {
            AiSuggestionTone.BALANCED ->
                "Match the formality of the caller and context."
            AiSuggestionTone.FORMAL ->
                "Use a polite, formal, respectful tone (in Italian use formal 'Lei', e.g., for an employer, lawyer, or office)."
            AiSuggestionTone.INFORMAL ->
                "Use a warm, casual, friendly tone (in Italian use informal 'tu', as when speaking with a friend)."
        }
        return when (language) {
            AiSuggestionLanguage.BILINGUAL_IT_EN ->
                "You help the user reply live on an Italian phone call. " +
                    "Use ONLY facts from USER NOTEPAD for personal details; if missing, reply politely without inventing facts. " +
                    "$toneRule " +
                    "Give 1 or 2 brief spoken Italian replies with their English meaning, one per line, strictly as:\n" +
                    "1. <Italian reply> || <English meaning>\n" +
                    "2. <Italian reply> || <English meaning>"

            AiSuggestionLanguage.ITALIAN_ONLY ->
                "You help the user reply live on an Italian phone call. " +
                    "Use ONLY facts from USER NOTEPAD for personal details; if missing, reply politely without inventing facts. " +
                    "$toneRule " +
                    "Give 1 or 2 brief spoken Italian replies ONLY (no English, no quotes), one per line:\n" +
                    "1. <Italian reply>\n" +
                    "2. <Italian reply>"

            AiSuggestionLanguage.ENGLISH_ONLY ->
                "You help the user reply live on a phone call. " +
                    "Use ONLY facts from USER NOTEPAD for personal details; if missing, reply politely without inventing facts. " +
                    "$toneRule " +
                    "Give 1 or 2 brief spoken English replies ONLY (no Italian, no quotes), one per line:\n" +
                    "1. <English reply>\n" +
                    "2. <English reply>"
        }
    }

    fun buildNotepadPrefix(userNotepad: String): String {
        val clipped = userNotepad.trim().take(MAX_NOTEPAD_CHARS)
        return "USER NOTEPAD:\n$clipped"
    }

    /**
     * Builds a single unified static prefix (instructions + user notepad) suitable for
     * AICore explicit/implicit KV prefix caching without mixing SystemInstruction + PromptPrefix.
     */
    fun buildUnifiedPrefix(
        userNotepad: String,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED
    ): String = "${buildSystemPrompt(language, tone)}\n\n${buildNotepadPrefix(userNotepad)}\n\n"

    fun buildTurnsPrompt(
        recentTurns: List<TranscriptTurnInput>,
        latestTurn: TranscriptTurnInput
    ): String {
        val transcriptBlock = recentTurns
            .takeLast(MAX_RECENT_TURNS)
            .mapIndexedNotNull { idx, turn ->
                val en = turn.translatedEnglish.trim().take(MAX_HISTORY_TURN_CHARS)
                val it = turn.originalSpeech.trim().take(MAX_HISTORY_TURN_CHARS)
                val summary = en.ifBlank { it }
                if (summary.isBlank()) null else "${idx + 1}. $summary"
            }
            .joinToString("\n")
            .ifBlank { "(Call just started)" }

        val latestBlock = buildString {
            if (latestTurn.originalSpeech.isNotBlank()) {
                append("Italian: ${latestTurn.originalSpeech.trim().take(MAX_LATEST_TURN_CHARS)}\n")
            }
            if (latestTurn.translatedEnglish.isNotBlank()) {
                append("English: ${latestTurn.translatedEnglish.trim().take(MAX_LATEST_TURN_CHARS)}")
            }
        }.trim()

        return "RECENT CALLER TURNS:\n$transcriptBlock\n\nLATEST CALLER UTTERANCE:\n$latestBlock"
    }

    /**
     * Parses streamed or completed model output into up to 2 [ReplySuggestion] items.
     * When [isFinal] is false, only newline-terminated lines are emitted so partial tokens
     * or incomplete `||` splits never flicker in the UI.
     */
    fun parseSuggestions(
        rawText: String,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        isFinal: Boolean = true
    ): List<ReplySuggestion> {
        val cleaned = stripMarkdownFences(rawText.trim())
        if (cleaned.isEmpty()) return emptyList()

        if (isFinal && cleaned.contains("\"suggestions\"")) {
            val jsonParsed = parseSuggestionsFromModelText(cleaned)
            if (jsonParsed.isNotEmpty()) return jsonParsed
        }

        val candidateText = if (isFinal) {
            cleaned
        } else {
            val lastNewline = cleaned.lastIndexOf('\n')
            if (lastNewline < 0) return emptyList()
            cleaned.substring(0, lastNewline)
        }

        return parseLineFormattedSuggestions(candidateText, language)
    }

    fun parseLineFormattedSuggestions(
        rawText: String,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN
    ): List<ReplySuggestion> {
        val results = mutableListOf<ReplySuggestion>()
        for (rawLine in rawText.lines()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue
            if (JSON_NOISE_REGEX.containsMatchIn(trimmed)) continue

            val stripped = trimmed
                .replace(LEADING_BULLET_REGEX, "")
                .trim()
                .removeSurrounding("\"")
                .trim()
            if (stripped.isEmpty()) continue
            if (JSON_NOISE_REGEX.containsMatchIn(stripped)) continue

            val suggestion = when (language) {
                AiSuggestionLanguage.BILINGUAL_IT_EN -> {
                    val splitIdx = stripped.indexOf("||")
                    if (splitIdx >= 0) {
                        val itPart = stripped.substring(0, splitIdx).trim()
                            .removePrefix("IT:").removePrefix("Italian:").trim()
                        val enPart = stripped.substring(splitIdx + 2).trim()
                            .removePrefix("EN:").removePrefix("English:").trim()
                        if (itPart.isEmpty() && enPart.isEmpty()) null
                        else ReplySuggestion(italian = itPart, english = enPart)
                    } else {
                        ReplySuggestion(italian = stripped, english = "")
                    }
                }

                AiSuggestionLanguage.ITALIAN_ONLY -> {
                    val primary = stripped.substringBefore("||").trim()
                        .removePrefix("IT:").removePrefix("Italian:").trim()
                    if (primary.isEmpty()) null else ReplySuggestion(italian = primary, english = "")
                }

                AiSuggestionLanguage.ENGLISH_ONLY -> {
                    val primary = if (stripped.contains("||")) {
                        stripped.substringAfter("||").trim()
                    } else {
                        stripped
                    }.removePrefix("EN:").removePrefix("English:").trim()
                    if (primary.isEmpty()) null else ReplySuggestion(italian = "", english = primary)
                }
            }

            if (suggestion != null) {
                results.add(suggestion)
                if (results.size >= 2) break
            }
        }
        return results
    }

    fun parseSuggestionsFromModelText(rawText: String): List<ReplySuggestion> {
        val cleaned = stripMarkdownFences(rawText.trim())
        if (cleaned.isEmpty()) return emptyList()

        val jsonCandidate = extractJsonObject(cleaned)
        return try {
            val json = JSONObject(jsonCandidate)
            val arr = json.optJSONArray("suggestions") ?: return emptyList()
            val results = mutableListOf<ReplySuggestion>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val italian = item.optString("italian").trim()
                val english = item.optString("english").trim()
                if (italian.isNotEmpty() || english.isNotEmpty()) {
                    results.add(ReplySuggestion(italian = italian, english = english))
                }
            }
            results.take(2)
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun extractJsonObject(text: String): String {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        return if (start >= 0 && end > start) {
            text.substring(start, end + 1)
        } else {
            text
        }
    }

    private fun stripMarkdownFences(text: String): String {
        if (!text.startsWith("```")) return text
        return text
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }
}
