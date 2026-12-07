package com.callator.network

import java.util.Locale

/**
 * Zero-lag (<1ms) CPU understanding layer wrapping offline IT->EN translation:
 * - Cleans Italian ASR disfluencies/homophones and restores clause punctuation & questions
 * - Fixes literal telephony mistranslations ("Pronto?" -> "Hello?", "Mi dica" -> "How can I help?")
 * - Preserves proper nouns/entities from AI Notes and classifies turns that benefit from Nano
 */
internal object CallTranslationEnhancer {

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FILLER_REGEX = Regex("(?<!\\p{L})(?:ehm|uhm|mmm)(?!\\p{L})", RegexOption.IGNORE_CASE)
    private val REPEATED_WORD_REGEX = Regex(
        "(?<!\\p{L})(\\p{L}{1,12})(?:\\s+\\1){1,3}(?!\\p{L})",
        RegexOption.IGNORE_CASE,
    )
    private val NON_O_REGEX = Regex("(?<!\\p{L})non\\s+o(?!\\p{L})", RegexOption.IGNORE_CASE)
    private val NON_A_VERB_REGEX = Regex(
        "(?<!\\p{L})non\\s+a(?=\\s+(?:capito|fatto|detto|tempo|bisogno|voglia|idea|visto|potuto|avuto|preso|ricevuto|chiamato|sentito)(?!\\p{L}))",
        RegexOption.IGNORE_CASE,
    )
    private val CE_EXIST_REGEX = Regex(
        "(?<!\\p{L})ce\\s+(qualcuno|un|una|uno|qualcosa|nessuno|molto|tempo|posto)(?!\\p{L})",
        RegexOption.IGNORE_CASE,
    )
    private val QUAL_E_REGEX = Regex("(?<!\\p{L})qual'?\\s*e(?!\\p{L})", RegexOption.IGNORE_CASE)

    private val OPENING_GREETING_PAIR_REGEX = Regex(
        "^(pronto|buongiorno|buonasera|salve)\\s+(buongiorno|buonasera|salve|scusi|mi\\s+scusi)(?!\\p{L})",
        RegexOption.IGNORE_CASE,
    )
    private val CLAUSE_BOUNDARY_BEFORE_CHECK_REGEX = Regex(
        "(?<=[\\p{L}0-9])\\s+(?=(?:mi\\s+sente|ci\\s+sei|come\\s+si\\s+chiama|chi\\s+parla|qual\\s+è|a\\s+che\\s+ora|può\\s+ripetere|potrebbe\\s+(?:dirmi|ripetere|confermare))(?!\\p{L}))",
        RegexOption.IGNORE_CASE,
    )

    private val DIRECT_PHONE_QUESTION_PREFIXES = listOf(
        "come si chiama",
        "chi parla",
        "qual è",
        "quanti ",
        "quante ",
        "quando ",
        "dove ",
        "a che ora",
        "perché ",
        "che cosa ",
        "cosa ",
        "posso ",
        "potrei ",
        "può ",
        "potrebbe ",
        "ha capito",
        "ha bisogno",
        "va bene",
        "tutto chiaro",
        "mi sente",
        "ci sei",
        "pronto",
    )

    private val DIRECT_PHONE_QUESTION_PHRASES = listOf(
        "mi sente",
        "come si chiama",
        "chi parla",
        "qual è il suo",
        "a che ora",
        "va bene così",
        "tutto chiaro",
        "ha capito",
    )

    private val FORMAL_OR_AMBIGUOUS_IT_CUES = listOf(
        " lei ",
        " la chiamo",
        " le faccio",
        " le dico",
        " le mando",
        " mi può",
        " potrebbe",
        " vorrei",
        " avrei",
        " sarebbe",
        " senta",
        " riguardo",
    )

    private val LEADING_READY_REGEX = Regex("^Ready(?!\\p{L})([,.!?])?", RegexOption.IGNORE_CASE)
    private val STANDALONE_TELL_ME_REGEX = Regex("^Tell me(?!\\p{L})([.!])?$", RegexOption.IGNORE_CASE)
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.?!:;])")
    private val SENTENCE_SPLIT_REGEX = Regex("[.?!]+")
    private val GENERIC_NOTE_KEYS = setOf(
        "name", "nome", "role", "ruolo", "city", "città", "citta",
        "company", "azienda", "notes", "note", "profile",
        "profilo", "availability", "disponibilità", "disponibilita",
        "phone", "telefono", "email", "address", "indirizzo", "language",
    )
    private val ENTITY_PHRASE_REGEX = Regex(
        "(?<!\\p{L})[A-ZÀ-ÖÙ-Ü][\\p{L}0-9'’\\-]+(?:\\s+(?:dei|del|della|delle|di|da|in|per|and|of|&|[A-ZÀ-ÖÙ-Ü][\\p{L}0-9'’\\-]+)){0,5}(?!\\p{L})",
    )

    fun normalizeItalianForTranslation(rawItalian: String): String {
        var text = rawItalian.trim().replace(WHITESPACE_REGEX, " ")
        if (text.isEmpty()) return ""

        text = FILLER_REGEX.replace(text, " ")
        text = REPEATED_WORD_REGEX.replace(text, "$1")
        text = text.replace(WHITESPACE_REGEX, " ").trim()
        if (text.isEmpty()) return ""

        text = NON_O_REGEX.replace(text, "non ho")
        text = NON_A_VERB_REGEX.replace(text, "non ha")
        text = CE_EXIST_REGEX.replace(text) { m -> "c'è ${m.groupValues[1]}" }
        text = QUAL_E_REGEX.replace(text, "qual è")

        text = OPENING_GREETING_PAIR_REGEX.replace(text) { m ->
            val first = capitalizeWord(m.groupValues[1])
            val second = m.groupValues[2].lowercase(Locale.ITALIAN)
            "$first, $second"
        }
        text = CLAUSE_BOUNDARY_BEFORE_CHECK_REGEX.replace(text, ". ")

        text = capitalizeSentenceStarts(text)
        text = addQuestionMarkIfNeeded(text)
        return text.replace(SPACE_BEFORE_PUNCT_REGEX, "$1").trim()
    }

    fun polishEnglishPhoneTranslation(
        italianNormalized: String,
        englishRaw: String,
        entityHints: List<String> = emptyList(),
    ): String {
        var out = englishRaw.trim().replace(WHITESPACE_REGEX, " ")
        if (out.isEmpty()) return ""

        val itLower = italianNormalized.lowercase(Locale.ITALIAN).trim()
        val itStripped = itLower.trimEnd('.', '?', '!', ',')

        if ((itStripped == "pronto") || itLower.startsWith("pronto,") || itLower.startsWith("pronto?")) {
            out = LEADING_READY_REGEX.replace(out) { m ->
                "Hello${m.groupValues[1]}"
            }
        }
        if (((itStripped == "mi dica") || (itStripped == "dimmi")) && STANDALONE_TELL_ME_REGEX.matches(out)) {
            out = "How can I help?"
        }

        if (entityHints.isNotEmpty()) {
            out = restoreEntityCasing(out, entityHints)
        }

        out = out.replace(SPACE_BEFORE_PUNCT_REGEX, "$1").trim()
        return capitalizeSentenceStarts(out)
    }

    fun extractEntityHints(contextNote: String): List<String> {
        val trimmed = contextNote.trim()
        if (trimmed.isEmpty()) return emptyList()

        val candidates = linkedSetOf<String>()
        for (rawLine in trimmed.lines()) {
            val line = rawLine.trim().trimStart('-', '*', '•').trim()
            if (line.isEmpty()) continue
            val colonIdx = line.indexOf(':')
            val contentToScan = if (colonIdx in (1..24)) {
                val key = line.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
                if (key in GENERIC_NOTE_KEYS) line.substring(colonIdx + 1).trim() else line
            } else {
                line
            }
            for (match in ENTITY_PHRASE_REGEX.findAll(contentToScan)) {
                val phrase = match.value.trim().trim(',', '.', ';', ':')
                if ((phrase.length >= 3) && (phrase.lowercase(Locale.ROOT) !in GENERIC_NOTE_KEYS)) {
                    candidates.add(phrase)
                }
            }
        }
        return candidates
            .asSequence()
            .sortedByDescending { it.length }
            .take(16)
            .toList()
    }

    fun needsSemanticRefinement(
        italianNormalized: String,
        englishDraft: String,
        entityHints: List<String> = emptyList(),
    ): Boolean {
        val itTrimmed = italianNormalized.trim()
        if (itTrimmed.isEmpty() || englishDraft.isBlank()) return false

        val words = itTrimmed.split(WHITESPACE_REGEX).count { it.isNotBlank() }
        if ((words < 4) && (itTrimmed.length <= 24)) return false

        if (words >= 5) return true

        val paddedLower = " ${itTrimmed.lowercase(Locale.ITALIAN)} "
        return FORMAL_OR_AMBIGUOUS_IT_CUES.any { paddedLower.contains(it) } ||
            entityHints.any { hint ->
                itTrimmed.contains(hint, ignoreCase = true) ||
                    englishDraft.contains(hint, ignoreCase = true)
            } ||
            (itTrimmed.endsWith("?") && (words >= 4))
    }

    private fun restoreEntityCasing(text: String, hints: List<String>): String {
        var result = text
        for (hint in hints) {
            val pattern = Regex("(?<!\\p{L})${Regex.escape(hint)}(?!\\p{L})", RegexOption.IGNORE_CASE)
            result = pattern.replace(result, hint)
        }
        return result
    }

    private fun addQuestionMarkIfNeeded(text: String): String {
        if (text.endsWith("?") || text.endsWith("!") || text.endsWith(".")) {
            return text
        }
        val lastClause = text.split(SENTENCE_SPLIT_REGEX).lastOrNull()?.trim().orEmpty()
        val clauseLower = lastClause.lowercase(Locale.ITALIAN)
        val isQuestion = DIRECT_PHONE_QUESTION_PREFIXES.any { clauseLower.startsWith(it) } ||
            DIRECT_PHONE_QUESTION_PHRASES.any { clauseLower.contains(it) }
        return if (isQuestion) "$text?" else text
    }

    private fun capitalizeSentenceStarts(text: String): String {
        val chars = text.toCharArray()
        var capNext = true
        for (i in chars.indices) {
            val ch = chars[i]
            if (capNext && ch.isLetter()) {
                chars[i] = ch.titlecaseChar()
                capNext = false
            } else if ((ch == '.') || (ch == '?') || (ch == '!')) {
                capNext = true
            } else if (!ch.isWhitespace()) {
                capNext = false
            }
        }
        return String(chars)
    }

    private fun capitalizeWord(word: String): String {
        val lower = word.lowercase(Locale.ITALIAN)
        return if (lower.isEmpty()) lower else lower.replaceFirstChar { it.titlecase(Locale.ITALIAN) }
    }
}
