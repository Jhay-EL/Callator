package com.callator.network

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class Gemma4TextTranslatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun translatesItalianCallTurnUsingTextOnlyGemma4AndClosesConversation() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 3 })

        var seenSystem = ""
        var seenPrompt = ""
        var seenMaxTokens = 0
        val closedCount = AtomicInteger(0)

        val ctx: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempFolder.root
            override fun getCacheDir(): File = File(tempFolder.root, "cache")
        }
        val manager = Gemma4AudioModelManager(
            context = ctx,
            shizukuAudioBridge = null,
            idleReleaseDelay = 80.milliseconds,
            minValidModelBytes = 4L,
            engineFactory = { _, _, _ ->
                object : Gemma4EngineHandle {
                    override val backendLabel: String = "FakeGPU"
                    override val isInitialized: Boolean = true
                    override fun createConversation(systemInstruction: String): Gemma4ConversationHandle {
                        seenSystem = systemInstruction
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> = emptyFlow()

                            override fun streamTextPrompt(prompt: String, maxOutputTokens: Int): Flow<String> {
                                seenPrompt = prompt
                                seenMaxTokens = maxOutputTokens
                                return flow {
                                    emit("EN: \"If you would like to speak with a representative, ")
                                    emit("press one.\"")
                                }
                            }

                            override fun close() {
                                closedCount.incrementAndGet()
                            }
                        }
                    }

                    override fun close() = Unit
                }
            },
        )

        val translator = Gemma4TextTranslator(modelManager = manager, preferGpu = true)
        val translated = translator.translateCallTurnToEnglish(
            normalizedItalian = "Se desidera parlare con un nostro addetto, digiti il tasto uno.",
            recentItalianTurns = listOf("Buongiorno, il gruppo Monte dei Paschi di Siena le dà il benvenuto."),
            entityHints = listOf("Monte dei Paschi di Siena"),
        )

        assertEquals("If you would like to speak with a representative, press one.", translated)
        assertEquals(Gemma4TextTranslator.SYSTEM_INSTRUCTION, seenSystem)
        assertTrue(seenPrompt.contains("Previous: Buongiorno"))
        assertTrue(seenPrompt.contains("Names/terms: Monte dei Paschi di Siena"))
        assertTrue(seenPrompt.contains("Translate to English: Se desidera parlare"))
        assertTrue("Expected compact dynamic token cap, got $seenMaxTokens", seenMaxTokens in 24..64)
        assertEquals(1, closedCount.get())

        manager.unloadEngine()
    }

    @Test
    fun sanitizeTranslationOutputRejectsPromptEchoAndHallucinatedRamble() {
        assertNull(
            Gemma4TextTranslator.sanitizeTranslationOutput(
                rawOutput = "Translate to English: Buongiorno",
                sourceText = "Buongiorno",
            ),
        )
        assertNull(
            Gemma4TextTranslator.sanitizeTranslationOutput(
                rawOutput = "Good morning thank you very much for calling our customer service center please stay on the line while we connect you",
                sourceText = "Buongiorno.",
            ),
        )
        val clean = Gemma4TextTranslator.sanitizeTranslationOutput(
            rawOutput = "```text\nEnglish: \"Good morning, the Monte dei Paschi di Siena group welcomes you.\"\n```",
            sourceText = "Buongiorno, il gruppo Monte dei Paschi di Siena le dà il benvenuto.",
        )
        assertEquals("Good morning, the Monte dei Paschi di Siena group welcomes you.", clean)
        assertFalse(clean!!.contains("English:"))
    }
}
