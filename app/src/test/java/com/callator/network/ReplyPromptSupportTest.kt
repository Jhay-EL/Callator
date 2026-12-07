package com.callator.network

import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPromptSupportTest {

    @Test
    fun buildNotepadPrefixTrimsUserNotes() {
        val prefix = ReplyPromptSupport.buildNotepadPrefix("  Name: Marco  \n  Role: Dev  ")
        assertEquals("USER NOTEPAD:\nName: Marco  \n  Role: Dev", prefix)
    }

    @Test
    fun buildTurnsPromptFormatsRecentTurnsAndLatestTurn() {
        val prompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = listOf(
                TranscriptTurnInput("Pronto?", "Hello?"),
                TranscriptTurnInput("   ", "   ")
            ),
            latestTurn = TranscriptTurnInput(
                originalSpeech = "Quando è disponibile?",
                translatedEnglish = "When are you available?"
            )
        )
        assertTrue(prompt.contains("1. Hello?"))
        assertTrue(prompt.contains("Italian: Quando è disponibile?"))
        assertTrue(prompt.contains("English: When are you available?"))
    }

    @Test
    fun parseSuggestionsCapsAtTwoAndIgnoresMalformedJson() {
        val parsed = ReplyPromptSupport.parseSuggestionsFromModelText(
            """
            {"suggestions":[
              {"italian":"Va bene domani.","english":"Tomorrow works."},
              {"italian":"Preferisco venerdì.","english":"I prefer Friday."},
              {"italian":"Terza opzione.","english":"Third option."}
            ]}
            """.trimIndent()
        )
        assertEquals(2, parsed.size)
        assertEquals("Va bene domani.", parsed[0].italian)
        assertEquals("Preferisco venerdì.", parsed[1].italian)

        assertTrue(ReplyPromptSupport.parseSuggestionsFromModelText("not json at all").isEmpty())
    }

    @Test
    fun buildNotepadPrefixCapsLongNotesForOnDeviceContextBudget() {
        val longNotes = "A".repeat(2000)
        val prefix = ReplyPromptSupport.buildNotepadPrefix(longNotes)
        assertEquals("USER NOTEPAD:\n" + "A".repeat(1200), prefix)
    }

    @Test
    fun buildTurnsPromptKeepsMostRecentThreeTurns() {
        val recent = (1..7).map { idx ->
            TranscriptTurnInput("Turno $idx", "Turn $idx")
        }
        val prompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = recent,
            latestTurn = TranscriptTurnInput("Ultimo?", "Latest?")
        )
        assertTrue(!prompt.contains("Turn 1"))
        assertTrue(!prompt.contains("Turn 4"))
        assertTrue(prompt.contains("Turn 5"))
        assertTrue(prompt.contains("Turn 7"))
    }

    @Test
    fun buildUnifiedPrefixTailorsOutputInstructionsToSelectedLanguage() {
        val bilingual = ReplyPromptSupport.buildUnifiedPrefix("Name: Marco", AiSuggestionLanguage.BILINGUAL_IT_EN)
        assertTrue(bilingual.contains("<Italian reply> || <English meaning>"))
        assertTrue(bilingual.contains("USER NOTEPAD:\nName: Marco"))

        val italianOnly = ReplyPromptSupport.buildUnifiedPrefix("Name: Marco", AiSuggestionLanguage.ITALIAN_ONLY)
        assertTrue(italianOnly.contains("Italian replies ONLY"))
        assertTrue(!italianOnly.contains("||"))

        val englishOnly = ReplyPromptSupport.buildUnifiedPrefix("Name: Marco", AiSuggestionLanguage.ENGLISH_ONLY)
        assertTrue(englishOnly.contains("English replies ONLY"))
        assertTrue(!englishOnly.contains("||"))
    }

    @Test
    fun parseSuggestionsSupportsIncrementalStreamingAndAllLanguageModes() {
        val partialStream = "1. Mi chiamo Marco. || My name is Marco.\n2. Abito a"
        val partialParsed = ReplyPromptSupport.parseSuggestions(
            rawText = partialStream,
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            isFinal = false
        )
        assertEquals(1, partialParsed.size)
        assertEquals("Mi chiamo Marco.", partialParsed[0].italian)
        assertEquals("My name is Marco.", partialParsed[0].english)

        val finalStream = "1. Mi chiamo Marco. || My name is Marco.\n2. Abito a Milano. || I live in Milan."
        val finalParsed = ReplyPromptSupport.parseSuggestions(
            rawText = finalStream,
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            isFinal = true
        )
        assertEquals(2, finalParsed.size)
        assertEquals("Abito a Milano.", finalParsed[1].italian)
        assertEquals("I live in Milan.", finalParsed[1].english)

        val englishOnlyParsed = ReplyPromptSupport.parseSuggestions(
            rawText = "1. My name is Marco.\n2. I live in Milan.",
            language = AiSuggestionLanguage.ENGLISH_ONLY,
            isFinal = true
        )
        assertEquals(2, englishOnlyParsed.size)
        assertEquals("", englishOnlyParsed[0].italian)
        assertEquals("My name is Marco.", englishOnlyParsed[0].english)
    }

    @Test
    fun parseSuggestionsFiltersTruncatedJsonNoise() {
        val truncatedJson = """
            {
              "suggestions": [
                {"italian": "Mi chiamo Marco.",
        """.trimIndent()

        val parsed = ReplyPromptSupport.parseSuggestions(
            rawText = truncatedJson,
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            isFinal = true
        )
        assertTrue(parsed.none { it.italian.contains("suggestions") })
    }

    @Test
    fun buildUnifiedPrefixIncludesSelectedToneBehavior() {
        val formal = ReplyPromptSupport.buildUnifiedPrefix(
            userNotepad = "Name: Marco",
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.FORMAL
        )
        assertTrue(formal.contains("formal 'Lei'"))
        assertTrue(formal.contains("employer, lawyer"))

        val informal = ReplyPromptSupport.buildUnifiedPrefix(
            userNotepad = "Name: Marco",
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.INFORMAL
        )
        assertTrue(informal.contains("informal 'tu'"))
        assertTrue(informal.contains("friend"))

        val balanced = ReplyPromptSupport.buildUnifiedPrefix(
            userNotepad = "Name: Marco",
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED
        )
        assertTrue(balanced.contains("Match the formality"))
    }

    @Test
    fun buildOpeningAndTurnsPromptIncludeAndCapCallIntentionWithoutPollutingPrefix() {
        val longIntention = "calling a doctor to get a medical certificate because I am sick " + "x".repeat(300)
        val opening = ReplyPromptSupport.buildOpeningPrompt(longIntention)
        assertTrue(opening.contains("CALL INTENTION:"))
        assertTrue(opening.contains("Opening sentence before conversation starts"))
        val intentionLine = opening.lines().first { it.startsWith("CALL INTENTION:") }
        assertEquals(
            "CALL INTENTION: ".length + ReplyPromptSupport.MAX_INTENTION_CHARS,
            intentionLine.length
        )

        val noIntentionOpening = ReplyPromptSupport.buildOpeningPrompt("")
        assertTrue(!noIntentionOpening.contains("CALL INTENTION:"))
        assertTrue(noIntentionOpening.contains("Opening sentence before conversation starts"))

        val turnsPrompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Buongiorno, mi dica.", "Good morning, tell me."),
            callIntention = "requesting a medical certificate"
        )
        assertTrue(turnsPrompt.contains("CALL INTENTION: requesting a medical certificate"))
        assertTrue(turnsPrompt.contains("Good morning, tell me."))

        val prefix = ReplyPromptSupport.buildUnifiedPrefix("Name: John Lloyd Malabanan")
        assertTrue(!prefix.contains("requesting a medical certificate"))
    }

    @Test
    fun systemAndOpeningPromptsEnforceFirstPersonAndCallDirection() {
        val system = ReplyPromptSupport.buildSystemPrompt(
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED
        )
        assertTrue(system.contains("first person"))
        assertTrue(system.contains("NEVER act as an AI assistant"))
        assertTrue(system.contains("third person"))

        val outgoing = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "",
            callDirection = CallDirection.OUTGOING
        )
        assertTrue(outgoing.contains("Outgoing call"))

        val incoming = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "",
            callDirection = CallDirection.INCOMING
        )
        assertTrue(incoming.contains("Incoming call"))
    }

    @Test
    fun roleReversalGuardFlagsProviderRepliesOnOutgoingOrIntentionCalls() {
        val managerReply = ReplySuggestion(
            italian = "Sì, sono disponibile. Per quante persone desidera prenotare?",
            english = "Yes, I am available. For how many people would you like to book?"
        )
        assertTrue(
            ReplyPromptSupport.isRoleReversedSuggestion(
                suggestion = managerReply,
                userNotepad = "Name: John Lloyd\nCity: Milan",
                callDirection = CallDirection.OUTGOING,
                callIntention = "Ask for availability and prenotate a seat for 2 persons"
            )
        )

        val callerReply = ReplySuggestion(
            italian = "Buongiorno, vorrei chiedere se avete disponibilità per due persone.",
            english = "Good morning, I would like to ask if you have availability for two people."
        )
        assertTrue(
            !ReplyPromptSupport.isRoleReversedSuggestion(
                suggestion = callerReply,
                userNotepad = "Name: John Lloyd\nCity: Milan",
                callDirection = CallDirection.OUTGOING,
                callIntention = "Ask for availability and prenotate a seat for 2 persons"
            )
        )

        // Do not filter legitimate staff replies if the user's own profile is a restaurant/receptionist.
        assertTrue(
            !ReplyPromptSupport.isRoleReversedSuggestion(
                suggestion = managerReply,
                userNotepad = "Name: Marco\nRole: Restaurant manager",
                callDirection = CallDirection.INCOMING,
                callIntention = "Take table bookings"
            )
        )
    }
}
