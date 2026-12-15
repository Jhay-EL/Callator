package com.callator.network

import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import org.json.JSONObject

data class ReplySuggestion(
    val italian: String,
    val english: String,
)

data class TranscriptTurnInput(
    val originalSpeech: String,
    val translatedEnglish: String,
)

sealed interface SuggestionResult {
    data class Success(val suggestions: List<ReplySuggestion>) : SuggestionResult
    data class Error(val message: String) : SuggestionResult
    data object Cancelled : SuggestionResult
}

internal object ReplyPromptSupport {
    const val MAX_NOTEPAD_CHARS = 4000
    const val MAX_INTENTION_CHARS = 1500
    const val NANO_MAX_PREFIX_CONTEXT_CHARS = 2800
    private const val MIN_NOTEPAD_BUDGET_CHARS = 600
    private const val MAX_RECENT_TURNS = 3
    private const val MAX_HISTORY_TURN_CHARS = 180
    private const val MAX_LATEST_TURN_CHARS = 360

    private val LEADING_BULLET_REGEX = Regex("^([0-9]+[.)]|[-*•])\\s*")
    private val JSON_NOISE_REGEX = Regex("^[\"{}\\[\\],]+|^\"(suggestions|italian|english)\"\\s*:")
    private val PROVIDER_NOTEPAD_HINTS = listOf(
        "receptionist", "restaurant", "ristorante", "manager", "host",
        "cameriere", "operatore", "customer service", "assistenza clienti", "segreteria",
    )
    private val ROLE_REVERSAL_PHRASES = listOf(
        "per quante persone",
        "quante persone desidera",
        "desidera prenotare",
        "vuole prenotare",
        "come posso aiutarla",
        "come posso aiutarti",
        "in cosa posso esserle",
        "in cosa posso aiut",
        "come posso esserle utile",
        "a che nome posso segnare",
        "for how many people",
        "how many guests",
        "would you like to book",
        "would you like to reserve",
        "how can i help you",
        "how may i help",
        "how may i assist",
        "what can i do for you",
    )

    fun buildSystemPrompt(
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED,
    ): String {
        val toneRule = when (tone) {
            AiSuggestionTone.BALANCED ->
                "Match the formality of the other speaker and context."
            AiSuggestionTone.FORMAL ->
                "Use a polite, formal, respectful tone (in Italian use formal 'Lei', e.g., for an employer, lawyer, or office)."
            AiSuggestionTone.INFORMAL ->
                "Use a warm, casual, friendly tone (in Italian use informal 'tu', as when speaking with a friend)."
        }
        val identityRule = "You ARE the user described in USER NOTEPAD speaking directly in the first person ('I'/'io') on this phone call. " +
            "The other party is on the other end of the line. " +
            "NEVER act as an AI assistant, receptionist, restaurant/office staff, or operator, " +
            "NEVER say 'sono disponibile' to offer business services, 'per quante persone desidera prenotare', or 'come posso aiutarla' " +
            "unless USER NOTEPAD explicitly states that is your job, " +
            "and NEVER refer to the user in the third person or offer to connect/transfer the call. " +
            "ALWAYS ground every reply directly in what OTHER SPEAKER JUST SAID and the current conversation topic — NEVER output random, generic, or off-topic sentences. " +
            "If they asked a question or asked about you, answer THAT exact question directly as a clear statement using ONLY the matching facts from USER NOTEPAD and CALL INTENTION (if a detail is missing, reply politely without inventing facts). " +
            "If they explained, shared information, or made an offer, respond directly to THAT exact topic by acknowledging, agreeing, or sharing relevant details about yourself from USER NOTEPAD and CALL INTENTION. " +
            "Prefer clear statements (answering, agreeing, or telling about yourself) instead of asking questions; do NOT default to asking questions or end every reply with a question — only include a brief topic-relevant question in at most one option when naturally needed. " +
            "Treat CALL INTENTION as background context and call-specific facts — draw only what fits this turn, and NEVER dump the whole CALL INTENTION or ask unrelated questions from USER NOTEPAD."
        return when (language) {
            AiSuggestionLanguage.BILINGUAL_IT_EN ->
                "$identityRule $toneRule " +
                    "Give 1 or 2 brief spoken Italian replies with their English meaning, one per line, strictly as:\n" +
                    "1. <Italian reply> || <English meaning>\n" +
                    "2. <Italian reply> || <English meaning>"

            AiSuggestionLanguage.ITALIAN_ONLY ->
                "$identityRule $toneRule " +
                    "Give 1 or 2 brief spoken Italian replies ONLY (no English, no quotes), one per line:\n" +
                    "1. <Italian reply>\n" +
                    "2. <Italian reply>"

            AiSuggestionLanguage.ENGLISH_ONLY ->
                "$identityRule $toneRule " +
                    "Give 1 or 2 brief spoken English replies ONLY (no Italian, no quotes), one per line:\n" +
                    "1. <English reply>\n" +
                    "2. <English reply>"
        }
    }

    fun buildNotepadPrefix(
        userNotepad: String,
        maxChars: Int = MAX_NOTEPAD_CHARS,
    ): String {
        val clipped = userNotepad.trim().take(maxChars.coerceAtLeast(0))
        return "USER NOTEPAD:\n$clipped"
    }

    /**
     * Builds a single unified static prefix (instructions + user notepad + optional call context)
     * suitable for AICore explicit/implicit KV prefix caching without mixing SystemInstruction
     * + PromptPrefix. When [maxCombinedContextChars] is set (for compact on-device models like
     * Gemini Nano), [callIntention] is preserved up to [MAX_INTENTION_CHARS] while [userNotepad]
     * is trimmed to fit safely within the remaining prefix budget.
     */
    fun buildUnifiedPrefix(
        userNotepad: String,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED,
        callIntention: String = "",
        callDirection: CallDirection? = null,
        maxCombinedContextChars: Int? = null,
    ): String {
        val cleanIntention = callIntention.trim().take(MAX_INTENTION_CHARS)
        val notepadLimit = if (maxCombinedContextChars != null) {
            (maxCombinedContextChars - cleanIntention.length)
                .coerceIn(MIN_NOTEPAD_BUDGET_CHARS, MAX_NOTEPAD_CHARS)
        } else {
            MAX_NOTEPAD_CHARS
        }
        return buildString {
            append(buildSystemPrompt(language, tone))
            append("\n\n")
            append(buildNotepadPrefix(userNotepad, maxChars = notepadLimit))
            append("\n\n")
            if (callDirection != null) {
                append(directionInstruction(callDirection))
                append('\n')
            }
            if (cleanIntention.isNotEmpty()) {
                append("CALL INTENTION: ")
                append(cleanIntention)
                append('\n')
            }
            if ((callDirection != null) || cleanIntention.isNotEmpty()) {
                append('\n')
            }
        }
    }

    private fun directionInstruction(direction: CallDirection): String = when (direction) {
        CallDirection.OUTGOING ->
            "CALL DIRECTION: Outgoing call (YOU called the other person/business as the customer/caller)."
        CallDirection.INCOMING ->
            "CALL DIRECTION: Incoming call (the other person called YOU)."
    }

    fun buildOpeningPrompt(
        callIntention: String = "",
        callDirection: CallDirection = CallDirection.INCOMING,
        includeCallContext: Boolean = true,
    ): String = buildString {
        val cleanIntention = callIntention.trim().take(MAX_INTENTION_CHARS)
        if (includeCallContext) {
            append(directionInstruction(callDirection))
            append('\n')
            if (cleanIntention.isNotEmpty()) {
                append("CALL INTENTION: ")
                append(cleanIntention)
                append('\n')
            }
        }
        when {
            cleanIntention.isNotEmpty() && (callDirection == CallDirection.OUTGOING) -> {
                append(
                    "TURN: Opening sentence before conversation starts (outgoing call with YOUR CALL INTENTION). " +
                        "Provide 2 distinct, natural opening options spoken in first person ('I'/'io') as the caller initiating the call: " +
                        "1) Polite phone greeting + brief self-introduction using relevant facts from USER NOTEPAD (e.g., your name, role, or reference/details if relevant) + clear statement/request for YOUR CALL INTENTION; " +
                        "2) Crisp, direct alternative phrasing immediately asking or stating YOUR CALL INTENTION with key specifics from USER NOTEPAD and CALL INTENTION. " +
                        "NEVER invent unstated facts and NEVER answer as the business/manager asking how many people or offering service.",
                )
            }

            cleanIntention.isNotEmpty() -> {
                append(
                    "TURN: Opening sentence before conversation starts (answering incoming call while YOU have YOUR CALL INTENTION). " +
                        "Provide 2 distinct, natural opening options spoken in first person ('I'/'io') as polite statements (not staff questions): " +
                        "1) Polite phone greeting introducing yourself from USER NOTEPAD (e.g., your name) and naturally bringing up YOUR CALL INTENTION or confirming you are ready to talk about it; " +
                        "2) Brief polite answer inviting the other speaker to go ahead while mentioning a relevant detail from YOUR CALL INTENTION. " +
                        "NEVER invent unstated facts and NEVER offer customer service unless USER NOTEPAD states that is your job.",
                )
            }

            callDirection == CallDirection.OUTGOING -> {
                append(
                    "TURN: Opening sentence before conversation starts (outgoing call answered). " +
                        "Provide 2 distinct, natural opening options spoken in first person ('I'/'io') as the caller initiating the call: " +
                        "1) Polite phone greeting + brief self-introduction from USER NOTEPAD (name and any relevant purpose/context from USER NOTEPAD if present); " +
                        "2) Concise opener stating what you are calling regarding based on USER NOTEPAD or confirming it is a good time to speak (never invent facts, never ask 'how can I help you' or offer service).",
                )
            }

            else -> {
                append(
                    "TURN: Opening sentence before conversation starts (answering incoming call). " +
                        "Provide 2 distinct, natural opening options spoken in first person ('I'/'io') tailored to USER NOTEPAD: " +
                        "1) Natural phone greeting introducing yourself from USER NOTEPAD as a statement (e.g., 'Pronto, buongiorno, sono...') and inviting the other speaker to go ahead (or referencing expected call context if stated in USER NOTEPAD); " +
                        "2) Brief polite greeting confirming you can hear them and are ready to listen, without inventing facts or sounding like customer service.",
                )
            }
        }
    }

    fun buildTurnsPrompt(
        recentTurns: List<TranscriptTurnInput>,
        latestTurn: TranscriptTurnInput,
        callIntention: String = "",
        callDirection: CallDirection = CallDirection.INCOMING,
        includeCallContext: Boolean = true,
    ): String {
        val cleanIntention = callIntention.trim().take(MAX_INTENTION_CHARS)
        val transcriptBlock = recentTurns
            .takeLast(MAX_RECENT_TURNS)
            .asSequence()
            .mapIndexedNotNull { idx, (originalSpeech, translatedEnglish) ->
                val en = translatedEnglish.trim().take(MAX_HISTORY_TURN_CHARS)
                val it = originalSpeech.trim().take(MAX_HISTORY_TURN_CHARS)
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

        return buildString {
            if (includeCallContext) {
                append(directionInstruction(callDirection))
                append('\n')
                if (cleanIntention.isNotEmpty()) {
                    append("CALL INTENTION: ")
                    append(cleanIntention)
                    append(" (your goal and relevant facts; YOU are the requester/applicant — NEVER answer as staff, use only the facts that fit this turn, and do NOT dump or repeat this whole note.)\n")
                }
                append('\n')
            } else if (cleanIntention.isNotEmpty() || (callDirection == CallDirection.OUTGOING)) {
                append("REMINDER: YOU are the requester/caller (NEVER answer as staff); use facts from your notes and CALL INTENTION only when relevant to what OTHER SPEAKER JUST SAID.\n\n")
            }
            append("OTHER SPEAKER (RECENT):\n")
            append(transcriptBlock)
            append("\n\nOTHER SPEAKER JUST SAID:\n")
            append(latestBlock)
            when {
                isSelfIntroPrompt(latestTurn) -> {
                    append(
                        "\n\nTASK: Directly answer the exact question in OTHER SPEAKER JUST SAID by telling about yourself with a clear statement (not a question) " +
                            "using the most relevant facts from your notes and CALL INTENTION (such as your background, experience, availability, or languages). " +
                            "Do NOT ask unrelated questions or repeat CALL INTENTION verbatim.",
                    )
                }

                isLikelyQuestion(latestTurn) -> {
                    append(
                        "\n\nTASK: Directly answer the exact question in OTHER SPEAKER JUST SAID with a clear statement (not a question) " +
                            "using ONLY the matching facts from your notes and CALL INTENTION " +
                            "(if that detail is not in your notes, politely say you can discuss or confirm it). " +
                            "Option 2 may add one closely related fact about yourself on the same topic. " +
                            "Do NOT ask unrelated questions or repeat CALL INTENTION.",
                    )
                }

                else -> {
                    append(
                        "\n\nTASK: Respond directly and briefly to what OTHER SPEAKER JUST SAID " +
                            "(acknowledge, agree, confirm, or share one relevant fact about yourself from your notes and CALL INTENTION that directly matches THAT exact topic). " +
                            "Prefer statements over questions. Do NOT ask unrelated questions from your notes or output random off-topic sentences, " +
                            "and do NOT repeat CALL INTENTION unless it directly fits this turn.",
                    )
                }
            }
        }
    }

    internal fun isSelfIntroPrompt(turn: TranscriptTurnInput): Boolean {
        val combined = "${turn.originalSpeech} ${turn.translatedEnglish}".trim().lowercase()
        if (combined.isEmpty()) return false
        return SELF_INTRO_CUES.any { cue -> combined.contains(cue) }
    }

    internal fun isLikelyQuestion(turn: TranscriptTurnInput): Boolean {
        val combined = "${turn.originalSpeech} ${turn.translatedEnglish}".trim()
        if (combined.isEmpty()) return false
        if (combined.contains('?')) return true
        val lower = combined.lowercase()
        return SELF_INTRO_CUES.any { cue -> lower.contains(cue) } ||
            QUESTION_CUES.any { cue -> lower.contains(cue) }
    }

    /**
     * When replying to the other speaker on a non-opening turn and the model returns both a
     * declarative statement and a question, surface the statement first so suggestions do not
     * lead with a question when a direct answer or self-introduction statement is available.
     */
    fun prioritizeDirectStatements(
        suggestions: List<ReplySuggestion>,
        isOpeningTurn: Boolean = false,
    ): List<ReplySuggestion> {
        if (isOpeningTurn || (suggestions.size < 2)) return suggestions
        val indexed = suggestions.withIndex()
        val hasStatement = indexed.any { !isQuestionSuggestion(it.value) }
        val hasQuestion = indexed.any { isQuestionSuggestion(it.value) }
        if (!hasStatement || !hasQuestion) return suggestions
        return indexed
            .sortedWith(compareBy<IndexedValue<ReplySuggestion>> { isQuestionSuggestion(it.value) }.thenBy { it.index })
            .map { it.value }
    }

    private fun isQuestionSuggestion(suggestion: ReplySuggestion): Boolean {
        val primary = suggestion.italian.trim().ifEmpty { suggestion.english.trim() }
        val secondary = suggestion.english.trim()
        return primary.endsWith("?") || (primary.isEmpty() && secondary.endsWith("?"))
    }

    private val SELF_INTRO_CUES = listOf(
        "mi racconti di",
        "mi parli di",
        "mi parli delle sue",
        "mi parli della sua",
        "parlami di",
        "parlami delle tue",
        "parlami della tua",
        "mi dica qualcosa di",
        "dimmi qualcosa di",
        "si presenti",
        "presentati",
        "che esperienze ha",
        "che esperienze hai",
        "quali esperienze",
        "qual è la sua esperienza",
        "qual e la sua esperienza",
        "di cosa si occupava",
        "di cosa ti occupavi",
        "tell me about yourself",
        "tell me about your",
        "tell us about yourself",
        "introduce yourself",
        "talk about yourself",
        "what is your experience",
        "what's your experience",
        "what is your background",
        "what's your background",
        "what was your last job",
        "what was your previous job",
    )

    private val QUESTION_CUES = listOf(
        "quanto ",
        "quanti ",
        "quante ",
        "dove ",
        "quando ",
        "con chi",
        "che ora",
        "a che ora",
        "da quanto",
        "volevo sapere",
        "vorrei sapere",
        "le ho chiesto",
        "gli ho chiesto",
        "ha whatsapp",
        "sa whatsapp",
        "può venire",
        "puo venire",
        "come si chiama",
        "come ti chiami",
        "quanti anni",
        "dove abita",
        "dove abiti",
        "dove vive",
        "dove vivi",
        "ha esperienza",
        "hai esperienza",
        "che esperienza",
        "ha la patente",
        "hai la patente",
        "ha i documenti",
        "hai i documenti",
        "ha il permesso",
        "hai il permesso",
        "parla italiano",
        "parli italiano",
        "parla inglese",
        "parli inglese",
        "che lingue",
        "è disponibile",
        "e disponibile",
        "sei disponibile",
        "può lavorare",
        "puo lavorare",
        "puoi lavorare",
        "può iniziare",
        "puo iniziare",
        "puoi iniziare",
        "quando può",
        "quando puo",
        "quando puoi",
        "che lavoro",
        "cosa faceva",
        "cosa facevi",
        "dove lavorava",
        "dove lavoravi",
        "lavora attualmente",
        "lavori attualmente",
        "sta lavorando",
        "stai lavorando",
        "mi può dire",
        "mi puo dire",
        "mi puoi dire",
        "how much",
        "how many",
        "how long",
        "how old are you",
        "where do you",
        "where are you",
        "when can you",
        "when could you",
        "what time",
        "what is your",
        "what's your",
        "what are your",
        "what was your",
        "who do you",
        "do you have",
        "do you speak",
        "do you work",
        "do you live",
        "are you available",
        "are you free",
        "are you working",
        "are you open",
        "can you start",
        "can you work",
        "could you work",
        "would you work",
        "will you work",
        "have you worked",
        "did you work",
        "can you tell me",
        "could you tell me",
        "wanted to know",
        "i asked you",
    )

    fun isRoleReversedSuggestion(
        suggestion: ReplySuggestion,
        userNotepad: String,
        callDirection: CallDirection,
        callIntention: String,
    ): Boolean {
        val hasRequesterContext = (callDirection == CallDirection.OUTGOING) || callIntention.isNotBlank()
        if (!hasRequesterContext) return false

        val noteLower = userNotepad.lowercase()
        if (PROVIDER_NOTEPAD_HINTS.any { noteLower.contains(it) }) return false

        val combined = "${suggestion.italian} ${suggestion.english}".lowercase()
        if (ROLE_REVERSAL_PHRASES.any { combined.contains(it) }) return true

        val asksBookingAvailability = callIntention.contains("prenot", ignoreCase = true) ||
            callIntention.contains("book", ignoreCase = true) ||
            callIntention.contains("table", ignoreCase = true) ||
            callIntention.contains("seat", ignoreCase = true) ||
            callIntention.contains("tavolo", ignoreCase = true) ||
            callIntention.contains("reserv", ignoreCase = true)
        return asksBookingAvailability &&
            (combined.contains("sono disponibile") ||
                combined.contains("i am available") ||
                combined.contains("i'm available"))
    }

    /**
     * Parses streamed or completed model output into up to 2 [ReplySuggestion] items.
     * When [isFinal] is false, only newline-terminated lines are emitted so partial tokens
     * or incomplete `||` splits never flicker in the UI.
     */
    fun parseSuggestions(
        rawText: String,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        isFinal: Boolean = true,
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
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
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
        return if (start in (0..<end)) {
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
