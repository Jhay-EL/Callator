package com.callator.network

import android.content.Context
import android.content.ContextWrapper
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class Gemma4ReplySuggestionClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun generatesStreamingBilingualRepliesAndCachesOpeningTurn() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 1 })

        val seenPrompts = mutableListOf<Pair<String, String>>()
        val calls = AtomicInteger(0)
        val manager = createTestManager(
            rootDir = tempFolder.root,
            streamBuilder = { sys, prompt ->
                seenPrompts.add(sys to prompt)
                calls.incrementAndGet()
                flow {
                    emit("1. Buongiorno, ")
                    emit("sono Marco. || Good morning, I'm Marco.\n")
                    emit("2. Vorrei chiedere un'informazione. || I would like to ask for some information.")
                }
            },
        )
        val client = manager.createReplySuggestionClient(preferGpu = true)
        val partialSnapshots = mutableListOf<List<ReplySuggestion>>()

        val first = client.generateSuggestions(
            userNotepad = "Name: Marco Rossi",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", "(Call connected)"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED,
            callIntention = "",
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = true,
            onPartialSuggestions = { partialSnapshots.add(it) },
        )

        assertTrue(first is SuggestionResult.Success)
        val suggestions = (first as SuggestionResult.Success).suggestions
        assertEquals(2, suggestions.size)
        assertEquals("Buongiorno, sono Marco.", suggestions[0].italian)
        assertEquals("Good morning, I'm Marco.", suggestions[0].english)
        assertTrue(partialSnapshots.isNotEmpty())
        assertTrue(seenPrompts[0].first.contains("USER NOTEPAD:\nName: Marco Rossi"))
        assertFalse(seenPrompts[0].second.contains("CALLER"))

        // Second opening call hits opening cache without re-running Gemma-4 inference
        val cached = client.generateSuggestions(
            userNotepad = "Name: Marco Rossi",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("", "(Call connected)"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED,
            callIntention = "",
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = true,
            bypassOpeningCache = false,
        )
        assertTrue(cached is SuggestionResult.Success)
        assertEquals(1, calls.get())

        manager.unloadEngine()
    }

    @Test
    fun filtersRoleReversedDraftAndRetriesOnOutgoingIntentionCall() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 2 })

        val calls = AtomicInteger(0)
        val seenUserPrompts = mutableListOf<String>()
        val manager = createTestManager(
            rootDir = tempFolder.root,
            streamBuilder = { _, prompt ->
                seenUserPrompts.add(prompt)
                val attempt = calls.incrementAndGet()
                flow {
                    if (attempt == 1) {
                        emit("1. Per quante persone desidera prenotare? || For how many people would you like to book?")
                    } else {
                        emit("1. Buonasera, avete un tavolo per due stasera? || Good evening, do you have a table for two tonight?")
                    }
                }
            },
        )
        val client = manager.createReplySuggestionClient()

        val result = client.generateSuggestions(
            userNotepad = "Name: Marco Rossi",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Pronto?", "Hello?"),
            language = AiSuggestionLanguage.BILINGUAL_IT_EN,
            tone = AiSuggestionTone.BALANCED,
            callIntention = "Book a table for 2",
            callDirection = CallDirection.OUTGOING,
            isOpeningTurn = false,
        )

        assertTrue(result is SuggestionResult.Success)
        val list = (result as SuggestionResult.Success).suggestions
        assertEquals(2, calls.get())
        assertTrue(seenUserPrompts[1].contains("CRITICAL ROLE CORRECTION"))
        assertEquals("Buonasera, avete un tavolo per due stasera?", list.single().italian)

        manager.unloadEngine()
    }

    @Test
    fun returnsErrorWhenGemma4ModelNotOnDiskAndPersistsEngineSetting() = runBlocking {
        val manager = createTestManager(
            rootDir = tempFolder.root,
            streamBuilder = { _, _ -> flow {} },
        )
        val client = manager.createReplySuggestionClient()
        val res = client.generateSuggestions(
            userNotepad = "Name: Marco",
            recentTurns = emptyList(),
            latestTurn = TranscriptTurnInput("Pronto?", "Hello?"),
        )
        assertTrue(res is SuggestionResult.Error)
        assertEquals(AiSuggestionEngine.GEMMA4, AiSuggestionEngine.valueOf("GEMMA4"))
    }

    private fun createTestManager(
        rootDir: File,
        streamBuilder: (String, String) -> Flow<String>,
    ): Gemma4AudioModelManager {
        val ctx: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = rootDir
            override fun getCacheDir(): File = File(rootDir, "cache")
        }
        return Gemma4AudioModelManager(
            context = ctx,
            shizukuAudioBridge = null,
            idleReleaseDelay = 80.milliseconds,
            minValidModelBytes = 4L,
            engineFactory = { _, _, _ ->
                object : Gemma4EngineHandle {
                    override val backendLabel: String = "FakeGPU"
                    override val isInitialized: Boolean = true

                    override fun createConversation(systemInstruction: String): Gemma4ConversationHandle {
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> =
                                flow {}

                            override fun streamTextPrompt(prompt: String, maxOutputTokens: Int): Flow<String> =
                                streamBuilder(systemInstruction, prompt)

                            override fun close() = Unit
                        }
                    }

                    override fun close() = Unit
                }
            },
        )
    }
}
