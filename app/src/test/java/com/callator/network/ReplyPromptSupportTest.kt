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
        val longNotes = "A".repeat(ReplyPromptSupport.MAX_NOTEPAD_CHARS + 500)
        val prefix = ReplyPromptSupport.buildNotepadPrefix(longNotes)
        assertEquals("USER NOTEPAD:\n" + "A".repeat(ReplyPromptSupport.MAX_NOTEPAD_CHARS), prefix)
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
        val longIntention = "calling a doctor to get a medical certificate because I am sick " +
            "x".repeat(ReplyPromptSupport.MAX_INTENTION_CHARS + 100)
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

    @Test
    fun kvCachedUnifiedPrefixSupports1500CharIntentionWithoutTruncatingOrRepeatingPerTurn() {
        assertEquals(1500, ReplyPromptSupport.MAX_INTENTION_CHARS)

        val detailedIntention = ("Ask the municipal office about permesso di soggiorno renewal. " +
            "a".repeat(1500)).take(ReplyPromptSupport.MAX_INTENTION_CHARS)
        assertTrue(detailedIntention.length > 1400)
        assertTrue(detailedIntention.length <= ReplyPromptSupport.MAX_INTENTION_CHARS)

        val longNotepad = "Name: John Lloyd Malabanan\n" + "n".repeat(3500)
        val nanoPrefix = ReplyPromptSupport.buildUnifiedPrefix(
            userNotepad = longNotepad,
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED,
            callIntention = detailedIntention,
            callDirection = CallDirection.OUTGOING,
            maxCombinedContextChars = ReplyPromptSupport.NANO_MAX_PREFIX_CONTEXT_CHARS,
        )

        // Full 1500-char intention is preserved intact in the KV-cached prefix along with direction.
        assertTrue(nanoPrefix.contains("CALL DIRECTION: Outgoing call"))
        assertTrue(nanoPrefix.contains("CALL INTENTION: $detailedIntention"))
        // Notepad is trimmed so combined notepad + intention fits safely inside Nano's budget.
        val notepadSection = nanoPrefix
            .substringAfter("USER NOTEPAD:\n")
            .substringBefore("\n\nCALL DIRECTION:")
        assertTrue(notepadSection.length <= ReplyPromptSupport.NANO_MAX_PREFIX_CONTEXT_CHARS - detailedIntention.length)

        // Dynamic per-turn prompts for Nano omit the duplicated CALL INTENTION body.
        val openingDynamic = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = detailedIntention,
            callDirection = CallDirection.OUTGOING,
            includeCallContext = false,
        )
        assertTrue(!openingDynamic.contains("CALL INTENTION:"))
        assertTrue(!openingDynamic.contains(detailedIntention))
        assertTrue(openingDynamic.contains("Opening sentence before conversation starts"))

        val turnsDynamic = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Mi dica pure.", "Go ahead please."),
            callIntention = detailedIntention,
            callDirection = CallDirection.OUTGOING,
            includeCallContext = false,
        )
        assertTrue(!turnsDynamic.contains(detailedIntention))
        assertTrue(turnsDynamic.contains("REMINDER: YOU are the requester/caller"))
        assertTrue(turnsDynamic.contains("OTHER SPEAKER JUST SAID:"))
    }

    @Test
    fun openingPromptsTailorTwoDistinctOptionsToDirectionNotesAndIntention() {
        val outgoingWithIntention = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "Book a table for 2 tonight at 20:00",
            callDirection = CallDirection.OUTGOING,
        )
        assertTrue(outgoingWithIntention.contains("Provide 2 distinct, natural opening options"))
        assertTrue(outgoingWithIntention.contains("USER NOTEPAD"))
        assertTrue(outgoingWithIntention.contains("YOUR CALL INTENTION"))

        val incomingWithIntention = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "Waiting for callback from the clinic",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(incomingWithIntention.contains("Provide 2 distinct, natural opening options"))
        assertTrue(incomingWithIntention.contains("answering incoming call"))
        assertTrue(incomingWithIntention.contains("YOUR CALL INTENTION"))

        val outgoingNotesOnly = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "",
            callDirection = CallDirection.OUTGOING,
        )
        assertTrue(outgoingNotesOnly.contains("Provide 2 distinct, natural opening options"))
        assertTrue(outgoingNotesOnly.contains("USER NOTEPAD"))

        val incomingNotesOnly = ReplyPromptSupport.buildOpeningPrompt(
            callIntention = "",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(incomingNotesOnly.contains("Provide 2 distinct, natural opening options"))
        assertTrue(incomingNotesOnly.contains("USER NOTEPAD"))
    }

    @Test
    fun buildTurnsPromptAnchorsDirectAnswerForQuestionsAndBriefReactionForStatements() {
        val questionPrompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = listOf(
                TranscriptTurnInput(
                    "Lui ha la malattia di Parkinson.",
                    "He has Parkinson's disease.",
                ),
            ),
            latestTurn = TranscriptTurnInput(
                originalSpeech = "Volevo sapere quanto chiede.",
                translatedEnglish = "I wanted to know how much you are asking for.",
            ),
            callIntention = "Looking for a caregiver job in Milan",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(questionPrompt.contains("TASK: Directly answer the exact question in OTHER SPEAKER JUST SAID"))
        assertTrue(questionPrompt.contains("Do NOT ask unrelated questions or repeat CALL INTENTION"))

        val statementPrompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput(
                originalSpeech = "Lui cammina con due bastoni e fa fisioterapia tre volte alla settimana.",
                translatedEnglish = "He walks with two poles and has physiotherapy three times a week.",
            ),
            callIntention = "Looking for a caregiver job in Milan",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(statementPrompt.contains("TASK: Respond directly and briefly to what OTHER SPEAKER JUST SAID"))
        assertTrue(statementPrompt.contains("Do NOT ask unrelated questions from your notes"))
    }

    @Test
    fun jobAvailabilityReplyIsNotFalselyFlaggedAsRoleReversal() {
        val jobReply = ReplySuggestion(
            italian = "Sono disponibile lunedì alle 10.",
            english = "I am available Monday at 10.",
        )
        assertTrue(
            !ReplyPromptSupport.isRoleReversedSuggestion(
                suggestion = jobReply,
                userNotepad = "Name: John Lloyd\nCity: Milan\nAvailability: Monday morning",
                callDirection = CallDirection.INCOMING,
                callIntention = "Discuss caregiver job availability",
            ),
        )
    }

    @Test
    fun promptsFavorRelevantStatementsAndSelfIntroductionOverAlwaysAskingQuestions() {
        val system = ReplyPromptSupport.buildSystemPrompt()
        assertTrue(system.contains("Prefer clear statements"))
        assertTrue(system.contains("telling about yourself"))
        assertTrue(system.contains("NEVER output random, generic, or off-topic sentences"))
        assertTrue(system.contains("USER NOTEPAD and CALL INTENTION"))

        val selfIntroPrompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput(
                originalSpeech = "Mi parli delle sue esperienze lavorative.",
                translatedEnglish = "Tell me about your work experience.",
            ),
            callIntention = "Goal: Responding to a job offer.",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(ReplyPromptSupport.isSelfIntroPrompt(
            TranscriptTurnInput("Mi parli delle sue esperienze lavorative.", "Tell me about your work experience.")
        ))
        assertTrue(selfIntroPrompt.contains("telling about yourself with a clear statement (not a question)"))
        assertTrue(selfIntroPrompt.contains("your notes and CALL INTENTION"))

        val driverLicenseQuestion = TranscriptTurnInput(
            originalSpeech = "Ha la patente",
            translatedEnglish = "Do you have a driver's license",
        )
        assertTrue(ReplyPromptSupport.isLikelyQuestion(driverLicenseQuestion))
        val questionPrompt = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = driverLicenseQuestion,
            callIntention = "Goal: Responding to a job offer.",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(questionPrompt.contains("with a clear statement (not a question)"))
        assertTrue(questionPrompt.contains("your notes and CALL INTENTION"))

        val jobOfferStatement = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput(
                originalSpeech = "Abbiamo un'offerta di lavoro per pulizie part-time a Milano.",
                translatedEnglish = "We have a part-time cleaning job offer in Milan.",
            ),
            callIntention = "Goal: Responding to a job offer.",
            callDirection = CallDirection.INCOMING,
        )
        assertTrue(jobOfferStatement.contains("share one relevant fact about yourself"))
        assertTrue(jobOfferStatement.contains("Prefer statements over questions"))
    }

    @Test
    fun prioritizeDirectStatementsSurfacesStatementsBeforeQuestionsOnReplyTurns() {
        val question = ReplySuggestion(
            italian = "A che ora inizia il turno?",
            english = "What time does the shift start?",
        )
        val statement = ReplySuggestion(
            italian = "Sì, ho esperienza nelle pulizie e sono disponibile subito.",
            english = "Yes, I have cleaning experience and I am available immediately.",
        )

        val ordered = ReplyPromptSupport.prioritizeDirectStatements(
            suggestions = listOf(question, statement),
            isOpeningTurn = false,
        )
        assertEquals(listOf(statement, question), ordered)

        // Opening turns preserve original order.
        val openingOrdered = ReplyPromptSupport.prioritizeDirectStatements(
            suggestions = listOf(question, statement),
            isOpeningTurn = true,
        )
        assertEquals(listOf(question, statement), openingOrdered)
    }
}
