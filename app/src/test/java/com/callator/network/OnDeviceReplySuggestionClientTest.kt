package com.callator.network

import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.CachedContext
import com.google.mlkit.genai.prompt.Caches
import com.google.mlkit.genai.prompt.Candidate
import com.google.mlkit.genai.prompt.CreateCachedContextRequest
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.GenerateContentResponse
import com.google.mlkit.genai.prompt.GenerativeModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

class OnDeviceReplySuggestionClientTest {

    @Test
    fun parseFallbackLinesExtractsNonEmptySpokenOptions() {
        val raw = """
            - Abito a Milano e lavoro come sviluppatore Android.
            - Ho cinque anni di esperienza con Kotlin e Jetpack Compose.
            - Extra line that should be capped
        """.trimIndent()

        val parsed = OnDeviceReplySuggestionClient.parseFallbackLines(raw)
        assertEquals(2, parsed.size)
        assertEquals("Abito a Milano e lavoro come sviluppatore Android.", parsed[0].italian)
        assertEquals("", parsed[0].english)
        assertEquals("Ho cinque anni di esperienza con Kotlin e Jetpack Compose.", parsed[1].italian)
    }

    @Test
    fun sharedModelTextParserHandlesPlainJsonAndRejectsEmptyInput() {
        val parsed = ReplyPromptSupport.parseSuggestionsFromModelText(
            """
            Here is your JSON:
            ```json
            {"suggestions":[{"italian":"Mi chiamo Marco.","english":"My name is Marco."}]}
            ```
            """.trimIndent()
        )
        assertEquals(1, parsed.size)
        assertEquals("Mi chiamo Marco.", parsed[0].italian)
        assertEquals("My name is Marco.", parsed[0].english)

        assertTrue(ReplyPromptSupport.parseSuggestionsFromModelText("   ").isEmpty())
    }

    @Test
    fun generateSuggestionsRequiresNonBlankNotepad() = runTest {
        val client = OnDeviceReplySuggestionClient()
        val result = client.generateSuggestions(
            userNotepad = "   ",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Come si chiama?", "What is your name?")
        )
        assertTrue(result is SuggestionResult.Error)
    }

    @Test
    fun translateToEnglishReturnsEmptyForBlankInput() = runTest {
        val client = OnDeviceReplySuggestionClient()
        assertEquals("", client.translateToEnglish("   "))
    }

    @Test
    fun buildCacheablePrefixSeparatesSystemInstructionWhenSupported() {
        val notepad = "Name: Marco\nCity: Milan"
        val system = "System rules"

        val withSys = OnDeviceReplySuggestionClient.buildCacheablePrefix(
            userNotepad = notepad,
            systemPrompt = system,
            supportsSystemInstruction = true
        )
        assertTrue(withSys.contains("USER NOTEPAD"))
        assertTrue(withSys.contains("Name: Marco"))
        assertTrue(!withSys.contains("System rules"))

        val withoutSys = OnDeviceReplySuggestionClient.buildCacheablePrefix(
            userNotepad = notepad,
            systemPrompt = system,
            supportsSystemInstruction = false
        )
        assertTrue(withoutSys.contains("System rules"))
        assertTrue(withoutSys.contains("Name: Marco"))
    }

    @Test
    fun splitTurnsPromptExcludesNotepadContent() {
        val turns = ReplyPromptSupport.buildTurnsPrompt(
            recentTurns = listOf(TranscriptTurnInput("Buongiorno", "Good morning")),
            latestTurn = TranscriptTurnInput("Dove abiti?", "Where do you live?")
        )
        assertTrue(turns.contains("Good morning"))
        assertTrue(turns.contains("Where do you live?"))
        assertTrue(!turns.contains("USER NOTEPAD"))
    }

    @Test
    fun generateSuggestionsStreamsPartialsAndReusesExplicitPrefixCache() = runTest {
        val createdCaches = CopyOnWriteArrayList<CreateCachedContextRequest>()
        val seenRequests = CopyOnWriteArrayList<GenerateContentRequest>()
        val fakeModel = createFakeGenerativeModel(
            explicitCachingAvailable = true,
            onCreateCache = { req -> createdCaches.add(req) },
            streamChunks = listOf(
                "1. Mi chiamo Marco.",
                " || My name is Marco.\n",
                "2. Abito a Milano. || I live in Milan."
            ),
            onGenerateRequest = { req -> seenRequests.add(req) }
        )

        val client = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val partialSnapshots = mutableListOf<List<ReplySuggestion>>()

        val result = client.generateSuggestions(
            userNotepad = "Name: Marco\nCity: Milan",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Come si chiama?", "What is your name?"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            onPartialSuggestions = { partialSnapshots.add(it) }
        )

        assertTrue(result is SuggestionResult.Success)
        val success = result as SuggestionResult.Success
        assertEquals(2, success.suggestions.size)
        assertEquals("Mi chiamo Marco.", success.suggestions[0].italian)
        assertEquals("My name is Marco.", success.suggestions[0].english)
        assertEquals("Abito a Milano.", success.suggestions[1].italian)

        // Streaming emitted Suggestion #1 before chunk 3 arrived.
        assertEquals(1, partialSnapshots.size)
        assertEquals(1, partialSnapshots[0].size)
        assertEquals("Mi chiamo Marco.", partialSnapshots[0][0].italian)

        // Explicit cache was created with unified prefix and referenced by cachedContextName.
        assertEquals(1, createdCaches.size)
        assertTrue(createdCaches[0].promptPrefix.textString.contains("Name: Marco"))
        assertEquals(1, seenRequests.size)
        assertNotNull(seenRequests[0].cachedContextName)

        // Second inference with identical notes & tone reuses the cached context without recreating it.
        val result2 = client.generateSuggestions(
            userNotepad = "Name: Marco\nCity: Milan",
            recentTurns = listOf(TranscriptTurnInput("Come si chiama?", "What is your name?")),
            latestTurn = TranscriptTurnInput("Dove abita?", "Where do you live?"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED
        )
        assertTrue(result2 is SuggestionResult.Success)
        assertEquals(1, createdCaches.size)

        // Switching tone creates a new cached context with the new tone rule.
        val result3 = client.generateSuggestions(
            userNotepad = "Name: Marco\nCity: Milan",
            recentTurns = listOf(TranscriptTurnInput("Come si chiama?", "What is your name?")),
            latestTurn = TranscriptTurnInput("Dove abita?", "Where do you live?"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.FORMAL
        )
        assertTrue(result3 is SuggestionResult.Success)
        assertEquals(2, createdCaches.size)
        assertTrue(createdCaches[1].promptPrefix.textString.contains("formal 'Lei'"))
    }

    @Test
    fun generateSuggestionsFallsBackToPromptPrefixWhenCachingUnavailable() = runTest {
        val seenRequests = CopyOnWriteArrayList<GenerateContentRequest>()
        val fakeModel = createFakeGenerativeModel(
            explicitCachingAvailable = false,
            streamChunks = listOf("1. My name is Marco."),
            onGenerateRequest = { req -> seenRequests.add(req) }
        )

        val client = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val result = client.generateSuggestions(
            userNotepad = "Name: Marco",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Come si chiama?", "What is your name?"),
            language = AiSuggestionLanguage.ENGLISH_ONLY
        )

        assertTrue(result is SuggestionResult.Success)
        val success = result as SuggestionResult.Success
        assertEquals(1, success.suggestions.size)
        assertEquals("", success.suggestions[0].italian)
        assertEquals("My name is Marco.", success.suggestions[0].english)
        assertEquals(1, seenRequests.size)
        assertTrue(seenRequests[0].cachedContextName == null)
        assertTrue(seenRequests[0].promptPrefix?.textString?.contains("Name: Marco") == true)
    }

    @Test
    fun openingIntentionReusesKvPrefixCacheAndInMemoryOpeningCache() = runTest {
        val createdCaches = CopyOnWriteArrayList<CreateCachedContextRequest>()
        val seenRequests = CopyOnWriteArrayList<GenerateContentRequest>()
        val fakeModel = createFakeGenerativeModel(
            explicitCachingAvailable = true,
            onCreateCache = { req -> createdCaches.add(req) },
            streamChunks = listOf(
                "1. Ciao, mi chiamo John Lloyd Malabanan, vorrei un certificato medico. || Hi, my name is John Lloyd Malabanan, I would like to request a medical certificate."
            ),
            onGenerateRequest = { req -> seenRequests.add(req) }
        )

        val client = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val notepad = "Name: John Lloyd Malabanan"
        val intention1 = "calling a doctor to get a medical certificate because im sick"

        // First opening call creates KV prefix cache once (with intention1 baked into KV cache) and invokes inference once.
        val res1 = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callIntention = intention1,
            isOpeningTurn = true
        )
        assertTrue(res1 is SuggestionResult.Success)
        assertEquals(1, createdCaches.size)
        assertTrue(createdCaches[0].promptPrefix.textString.contains(intention1))
        assertEquals(1, seenRequests.size)

        // Switching to a different intention updates the KV prefix cache cleanly.
        val intention2 = "booking a dentist appointment"
        val res2 = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callIntention = intention2,
            isOpeningTurn = true
        )
        assertTrue(res2 is SuggestionResult.Success)
        assertEquals(2, createdCaches.size)
        assertTrue(createdCaches[1].promptPrefix.textString.contains(intention2))
        assertEquals(2, seenRequests.size)

        // Switching back to intention1 hits the in-memory opening cache (no extra AICore call).
        val res1Cached = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callIntention = intention1,
            isOpeningTurn = true
        )
        assertTrue(res1Cached is SuggestionResult.Success)
        assertEquals(2, createdCaches.size)
        assertEquals(2, seenRequests.size)

        // Manual refresh (bypassOpeningCache = true) forces fresh inference and re-caches intention1.
        val res1Refreshed = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callIntention = intention1,
            isOpeningTurn = true,
            bypassOpeningCache = true
        )
        assertTrue(res1Refreshed is SuggestionResult.Success)
        assertEquals(3, createdCaches.size)
        assertEquals(3, seenRequests.size)

        // Subsequent conversational turns with intention1 reuse the KV prefix cache with 0 intention re-prefill.
        val turnRes = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Mi dica pure.", "Go ahead please."),
            callIntention = intention1,
            isOpeningTurn = false
        )
        assertTrue(turnRes is SuggestionResult.Success)
        assertEquals(3, createdCaches.size)
        assertEquals(4, seenRequests.size)
    }

    @Test
    fun openingCacheSeparatesOutgoingAndIncomingDirections() = runTest {
        val seenRequests = CopyOnWriteArrayList<GenerateContentRequest>()
        val fakeModel = createFakeGenerativeModel(
            explicitCachingAvailable = true,
            streamChunks = listOf("1. Buongiorno. || Good morning."),
            onGenerateRequest = { req -> seenRequests.add(req) }
        )
        val client = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val notepad = "Name: John Lloyd"

        val outgoing = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = true
        )
        assertTrue(outgoing is SuggestionResult.Success)
        assertEquals(1, seenRequests.size)

        val incoming = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callDirection = CallDirection.INCOMING,
            isOpeningTurn = true
        )
        assertTrue(incoming is SuggestionResult.Success)
        assertEquals(2, seenRequests.size)

        val outgoingCached = client.generateSuggestions(
            userNotepad = notepad,
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = true
        )
        assertTrue(outgoingCached is SuggestionResult.Success)
        assertEquals(2, seenRequests.size)
    }

    @Test
    fun roleReversedRestaurantReplyTriggersCorrectionRetryWithoutLeakingToPartials() = runTest {
        var attempt = 0
        val fakeModel = Proxy.newProxyInstance(
            GenerativeModel::class.java.classLoader,
            arrayOf(GenerativeModel::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "checkStatus" -> FeatureStatus.AVAILABLE
                "isCachingFeatureAvailable" -> false
                "isSystemPromptAvailable" -> false
                "warmup" -> Unit
                "close" -> Unit
                "generateContentStream" -> {
                    attempt++
                    val line = if (attempt == 1) {
                        "1. Sì, sono disponibile. Per quante persone desidera prenotare? || Yes, I am available. For how many people would you like to book?\n"
                    } else {
                        "1. Buongiorno, avete disponibilità per due persone? || Good morning, do you have availability for two people?\n"
                    }
                    flow {
                        emit(newGenerateContentResponse(line))
                    }
                }
                else -> null
            }
        } as GenerativeModel

        val client = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val partialEmissions = mutableListOf<List<ReplySuggestion>>()
        val result = client.generateSuggestions(
            userNotepad = "Name: John Lloyd",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", ""),
            callIntention = "Ask for availability and prenotate a seat for 2 persons",
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = true,
            onPartialSuggestions = { partialEmissions.add(it) }
        )

        assertTrue(result is SuggestionResult.Success)
        val success = result as SuggestionResult.Success
        assertEquals(1, success.suggestions.size)
        assertTrue(success.suggestions[0].italian.contains("disponibilità"))
        assertTrue(partialEmissions.flatten().none { it.italian.contains("desidera prenotare") })
        assertEquals(2, attempt)
    }

    private fun createFakeGenerativeModel(
        explicitCachingAvailable: Boolean,
        streamChunks: List<String>,
        onCreateCache: (CreateCachedContextRequest) -> Unit = {},
        onGenerateRequest: (GenerateContentRequest) -> Unit = {}
    ): GenerativeModel {
        val fakeCaches = Proxy.newProxyInstance(
            Caches::class.java.classLoader,
            arrayOf(Caches::class.java)
        ) { _, method, args ->
            when (method.name) {
                "create" -> {
                    val req = args[0] as CreateCachedContextRequest
                    onCreateCache(req)
                    newCachedContext(req.name)
                }
                "delete" -> true
                "list" -> emptyList<CachedContext>()
                else -> null
            }
        } as Caches

        return Proxy.newProxyInstance(
            GenerativeModel::class.java.classLoader,
            arrayOf(GenerativeModel::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getCaches" -> fakeCaches
                "checkStatus" -> FeatureStatus.AVAILABLE
                "isCachingFeatureAvailable" -> explicitCachingAvailable
                "isSystemPromptAvailable" -> false
                "warmup" -> Unit
                "close" -> Unit
                "generateContentStream" -> {
                    val req = args[0] as GenerateContentRequest
                    onGenerateRequest(req)
                    flow<GenerateContentResponse> {
                        for (chunk in streamChunks) {
                            delay(5)
                            emit(newGenerateContentResponse(chunk))
                        }
                    }
                }
                else -> null
            }
        } as GenerativeModel
    }

    private fun newCachedContext(name: String): CachedContext {
        val ctor = CachedContext::class.java.declaredConstructors.first()
        ctor.isAccessible = true
        return ctor.newInstance(name, null) as CachedContext
    }

    private fun newGenerateContentResponse(text: String): GenerateContentResponse {
        val candCtor = Candidate::class.java.declaredConstructors.first()
        candCtor.isAccessible = true
        val candidate = candCtor.newInstance(text, null, null) as Candidate

        val respCtor = GenerateContentResponse::class.java.declaredConstructors.first {
            it.parameterCount == 3
        }
        respCtor.isAccessible = true
        return respCtor.newInstance(listOf(candidate), emptyList<Candidate>(), null) as GenerateContentResponse
    }
}
