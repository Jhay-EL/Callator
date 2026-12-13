package com.callator.network

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class ParakeetLiveTranslatorClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun isLikelyAlreadyEnglishDistinguishesItalianAndEnglishCleanly() {
        assertTrue(
            ParakeetLiveTranslatorClient.isLikelyAlreadyEnglish(
                "For any additional information in English, French, German or Spanish, please press two.",
            ),
        )
        assertTrue(
            ParakeetLiveTranslatorClient.isLikelyAlreadyEnglish(
                "Good morning, thank you for calling customer support.",
            ),
        )
        assertFalse(
            ParakeetLiveTranslatorClient.isLikelyAlreadyEnglish(
                "Buongiorno, il gruppo Monte dei Paschi di Siena le dà il benvenuto.",
            ),
        )
        assertFalse(
            ParakeetLiveTranslatorClient.isLikelyAlreadyEnglish(
                "Se desidera parlare con un nostro addetto, digiti il tasto uno.",
            ),
        )
        assertFalse(
            ParakeetLiveTranslatorClient.isLikelyAlreadyEnglish("Pronto?"),
        )
    }

    @Test
    fun sileroVadFinalSegmentTranscribesItalianAndRefinesWithGemma4() = runBlocking {
        seedDummyParakeetFiles(tempFolder.root)
        val ctx: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempFolder.root
            override fun getCacheDir(): File = File(tempFolder.root, "cache")
        }

        val vadSegments = ArrayDeque<FloatArray>()
        var windowsFed = 0
        val manager = ParakeetModelManager(
            context = ctx,
            idleReleaseDelay = 80.milliseconds,
            engineFactory = {
                object : ParakeetEngineHandle {
                    override val isInitialized: Boolean = true
                    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
                        return "Se desidera parlare con un nostro addetto, digiti il tasto uno."
                    }

                    override fun createVad(): ParakeetVadHandle = object : ParakeetVadHandle {
                        override fun acceptWaveform(samples: FloatArray) {
                            windowsFed++
                            if (windowsFed == 10) {
                                vadSegments.addLast(FloatArray(16_000) { 0.1f })
                            }
                        }

                        override fun isSpeechDetected(): Boolean = windowsFed in 1..9
                        override fun empty(): Boolean = vadSegments.isEmpty()
                        override fun popSegmentSamples(): FloatArray = vadSegments.removeFirst()
                        override fun flush() = Unit
                        override fun reset() = Unit
                        override fun close() = Unit
                    }

                    override fun close() = Unit
                }
            },
        )

        val onDeviceMgr = OnDeviceTranslationManager(OnDeviceReplySuggestionClient())
        val client = ParakeetLiveTranslatorClient(
            parakeetModelManager = manager,
            onDeviceTranslationManager = onDeviceMgr,
            fastTranslateOverride = { _, _, _ -> "If you wish to speak with our attendant, type key one." },
            refineTranslateOverride = { _, _, _ -> "If you would like to speak with a representative, press one." },
        )

        val ready = AtomicBoolean(false)
        val updates = mutableListOf<Triple<String, String?, Boolean>>()
        client.connect(
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    if (phase == ConnectionPhase.READY) ready.set(true)
                }

                override fun onInputTranscript(text: String) = Unit
                override fun onOutputTranslation(text: String, isTurnComplete: Boolean) = Unit
                override fun onSegmentUpdate(
                    segmentId: String,
                    originalSpeech: String?,
                    translatedEnglish: String?,
                    isTurnComplete: Boolean,
                    deferTts: Boolean,
                ) {
                    synchronized(updates) {
                        updates.add(Triple(segmentId, translatedEnglish, deferTts))
                    }
                }
            },
        )
        val readyDeadline = System.currentTimeMillis() + 2000L
        while (!ready.get() && (System.currentTimeMillis() < readyDeadline)) delay(10)
        assertTrue(ready.get())

        // Feed 10 * 512 samples (1024 bytes each)
        val pcmChunk = ByteArray(1024) { 0x10 }
        repeat(10) { client.sendPcm16kChunk(pcmChunk) }

        val deadline = System.currentTimeMillis() + 2000L
        while (synchronized(updates) { updates.none { it.second?.contains("representative, press one.") == true } } &&
            (System.currentTimeMillis() < deadline)
        ) {
            delay(10)
        }

        val finalUpdates = synchronized(updates) { updates.toList() }
        assertEquals("Expected single clean emission once utterance completes", 1, finalUpdates.size)
        assertEquals("If you would like to speak with a representative, press one.", finalUpdates.last().second)
        assertFalse(finalUpdates.last().third)

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun englishSpeechPassesThroughDirectlyWithoutItalianTranslation() = runBlocking {
        seedDummyParakeetFiles(tempFolder.root)
        val ctx: Context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = tempFolder.root
            override fun getCacheDir(): File = File(tempFolder.root, "cache")
        }

        val vadSegments = ArrayDeque<FloatArray>()
        var windowsFed = 0
        val fastTranslateCalls = AtomicInteger(0)
        val refineCalls = AtomicInteger(0)

        val manager = ParakeetModelManager(
            context = ctx,
            idleReleaseDelay = 80.milliseconds,
            engineFactory = {
                object : ParakeetEngineHandle {
                    override val isInitialized: Boolean = true
                    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
                        return "For any additional information in English, French, German or Spanish, please press two."
                    }

                    override fun createVad(): ParakeetVadHandle = object : ParakeetVadHandle {
                        override fun acceptWaveform(samples: FloatArray) {
                            windowsFed++
                            if (windowsFed == 10) {
                                vadSegments.addLast(FloatArray(16_000) { 0.1f })
                            }
                        }

                        override fun isSpeechDetected(): Boolean = false
                        override fun empty(): Boolean = vadSegments.isEmpty()
                        override fun popSegmentSamples(): FloatArray = vadSegments.removeFirst()
                        override fun flush() = Unit
                        override fun reset() = Unit
                        override fun close() = Unit
                    }

                    override fun close() = Unit
                }
            },
        )

        val onDeviceMgr = OnDeviceTranslationManager(OnDeviceReplySuggestionClient())
        val client = ParakeetLiveTranslatorClient(
            parakeetModelManager = manager,
            onDeviceTranslationManager = onDeviceMgr,
            fastTranslateOverride = { text, _, _ ->
                fastTranslateCalls.incrementAndGet()
                text
            },
            refineTranslateOverride = { text, _, _ ->
                refineCalls.incrementAndGet()
                text
            },
        )

        val ready = AtomicBoolean(false)
        val received = mutableListOf<String?>()
        client.connect(
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    if (phase == ConnectionPhase.READY) ready.set(true)
                }

                override fun onInputTranscript(text: String) = Unit
                override fun onOutputTranslation(text: String, isTurnComplete: Boolean) = Unit
                override fun onSegmentUpdate(
                    segmentId: String,
                    originalSpeech: String?,
                    translatedEnglish: String?,
                    isTurnComplete: Boolean,
                    deferTts: Boolean,
                ) {
                    if (isTurnComplete) {
                        synchronized(received) { received.add(translatedEnglish) }
                    }
                }
            },
        )
        while (!ready.get()) delay(10)

        val pcmChunk = ByteArray(1024) { 0x10 }
        repeat(10) { client.sendPcm16kChunk(pcmChunk) }

        val deadline = System.currentTimeMillis() + 2000L
        while (synchronized(received) { received.isEmpty() } && (System.currentTimeMillis() < deadline)) {
            delay(10)
        }

        val results = synchronized(received) { received.toList() }
        assertEquals(1, results.size)
        assertEquals(
            "For any additional information in English, French, German or Spanish, please press two.",
            results.first(),
        )
        assertEquals(0, fastTranslateCalls.get())
        assertEquals(0, refineCalls.get())

        client.disconnect()
        manager.unloadEngine()
    }

    private fun seedDummyParakeetFiles(rootDir: File) {
        val dir = File(File(rootDir, ParakeetModelManager.MODELS_DIR), ParakeetModelManager.MODEL_SUBDIR)
            .apply { mkdirs() }
        ParakeetModelManager.REQUIRED_FILES.forEach { spec ->
            // Create sparse/placeholder files satisfying minValidBytes quickly
            java.io.RandomAccessFile(File(dir, spec.fileName), "rw").use { raf ->
                raf.setLength(spec.minValidBytes)
            }
        }
    }
}
