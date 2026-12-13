package com.callator.network

import android.content.Context
import android.content.ContextWrapper
import kotlinx.coroutines.delay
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.time.Duration.Companion.milliseconds

class Gemma4LiveTranslatorClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseBilingualResponseExtractsStreamingAndFinalFieldsAndDetectsNoSpeech() {
        val partial = Gemma4LiveTranslatorClient.parseBilingualResponse("IT: Buongiorno\nEN: Good")
        assertFalse(partial.isNoSpeech)
        assertEquals("Buongiorno", partial.italian)
        assertEquals("Good", partial.english)

        val full = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "```text\nEN: Good morning, would you like to book?\nIT: Buongiorno, desidera prenotare?\n```",
        )
        assertFalse(full.isNoSpeech)
        assertEquals("Buongiorno, desidera prenotare?", full.italian)
        assertEquals("Good morning, would you like to book?", full.english)

        val inlinePipe = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "IT: Digiti il tasto tre. | EN: Press three.",
        )
        assertFalse(inlinePipe.isNoSpeech)
        assertEquals("Digiti il tasto tre.", inlinePipe.italian)
        assertEquals("Press three.", inlinePipe.english)

        val noSpeech = Gemma4LiveTranslatorClient.parseBilingualResponse("EN: [NO_SPEECH]\nIT:")
        assertTrue(noSpeech.isNoSpeech)

        val silence = Gemma4LiveTranslatorClient.parseBilingualResponse("IT: [SILENCE]\nEN: [SILENCE]")
        assertTrue(silence.isNoSpeech)

        val markdownTagged = Gemma4LiveTranslatorClient.parseBilingualResponse("**IT:** Pronto?\n**EN:** Hello?")
        assertFalse(markdownTagged.isNoSpeech)
        assertEquals("Pronto?", markdownTagged.italian)
        assertEquals("Hello?", markdownTagged.english)

        val originalTag = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "ORIGINAL: Thank you for calling.\nEN: Thank you for calling.",
        )
        assertFalse(originalTag.isNoSpeech)
        assertEquals("Thank you for calling.", originalTag.italian)
        assertEquals("Thank you for calling.", originalTag.english)

        val omittedFirstTag = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "Digiti il tasto uno.\nEN: Press one.",
        )
        assertFalse(omittedFirstTag.isNoSpeech)
        assertEquals("Digiti il tasto uno.", omittedFirstTag.italian)
        assertEquals("Press one.", omittedFirstTag.english)

        val untaggedProse = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "Please translate this clip cleanly without repeating earlier turns.",
        )
        assertFalse(untaggedProse.isNoSpeech)
        assertEquals("", untaggedProse.italian)
        assertEquals("", untaggedProse.english)
    }

    @Test
    fun buildSegmentPromptExcludesUserBioAndSuppressesLeakedBioOrPromptEcho() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 4 })

        val seenPrompts = mutableListOf<String>()
        val callCount = AtomicInteger(0)
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { _, prompt ->
                seenPrompts.add(prompt)
                val idx = callCount.incrementAndGet()
                flow {
                    when (idx) {
                        1 -> emit("Service at a remittance center for nearly 7 years.")
                        2 -> emit("IT: Servizio.\nEN: Service at a remittance center for nearly 7 years.")
                        else -> emit("IT: Come si chiama?\nEN: What is your name?")
                    }
                }
            },
        )

        val client = manager.createLiveTranslator(preferGpu = true)
        val updates = mutableListOf<Pair<String?, String?>>()
        val completed = AtomicInteger(0)
        val ready = AtomicBoolean(false)
        val personalBio = "Name: John Lloyd Malabanan. City/Address: Via Carlo Valvassori Peroni 84, 20131 Milano. " +
            "Age: 27. Birthday: July 8, 1999. Current Role: Customer Service at a remittance center for nearly 7 years."

        client.connect(
            contextNote = personalBio,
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
                    updates.add(originalSpeech to translatedEnglish)
                    if (isTurnComplete) completed.incrementAndGet()
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2200.0)
        val silent40ms = ByteArray(1280)
        repeat(3) {
            repeat(12) { client.sendPcm16kChunk(voiced40ms) }
            repeat(22) { client.sendPcm16kChunk(silent40ms) }
            delay(40)
        }

        val deadline = System.currentTimeMillis() + 3000L
        while (completed.get() < 1 && (System.currentTimeMillis() < deadline)) {
            delay(15)
        }

        assertEquals(3, seenPrompts.size)
        assertTrue(seenPrompts.none { it.contains("John Lloyd") || it.contains("remittance") })
        assertEquals(1, completed.get())
        assertTrue(updates.none { (_, en) -> en?.contains("remittance", ignoreCase = true) == true })
        assertEquals("What is your name?", updates.last().second)

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun disconnectWaitsForActiveStreamDrainBeforeClosingConversation() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 5 })

        val closeCalledWhileStreaming = AtomicBoolean(false)
        val inStream = AtomicBoolean(false)
        val closedAfterStream = AtomicBoolean(false)
        val outputEmissions = AtomicInteger(0)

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
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> = flow {
                                inStream.set(true)
                                try {
                                    emit("IT: Buongiorno\nEN: Good ")
                                    delay(140)
                                    emit("morning")
                                } finally {
                                    inStream.set(false)
                                }
                            }

                            override fun close() {
                                if (inStream.get()) {
                                    closeCalledWhileStreaming.set(true)
                                }
                                closedAfterStream.set(true)
                            }
                        }
                    }

                    override fun close() = Unit
                }
            },
        )

        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        client.connect(
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    if (phase == ConnectionPhase.READY) ready.set(true)
                }

                override fun onInputTranscript(text: String) = Unit
                override fun onOutputTranslation(text: String, isTurnComplete: Boolean) {
                    outputEmissions.incrementAndGet()
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2200.0)
        val silent40ms = ByteArray(1280)
        repeat(12) { client.sendPcm16kChunk(voiced40ms) }
        repeat(22) { client.sendPcm16kChunk(silent40ms) }
        val streamStartDeadline = System.currentTimeMillis() + 2000L
        while (!inStream.get() && (System.currentTimeMillis() < streamStartDeadline)) {
            delay(10)
        }
        assertTrue(inStream.get())

        client.disconnect()
        val emissionsAtDisconnect = outputEmissions.get()
        assertFalse("disconnect() must not close active conversation mid-stream", closedAfterStream.get())

        val closeDeadline = System.currentTimeMillis() + 2000L
        while (!closedAfterStream.get() && (System.currentTimeMillis() < closeDeadline)) {
            delay(10)
        }
        assertFalse("Conversation must never be closed concurrently while streamAudioPrompt is active", closeCalledWhileStreaming.get())
        assertTrue(closedAfterStream.get())
        assertEquals(emissionsAtDisconnect, outputEmissions.get())
        manager.unloadEngine()
    }

    @Test
    fun disconnectWhileIdleClosesConversationWithoutErrorAndAllowsReconnect() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 5 })

        val createdCount = AtomicInteger(0)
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
                        createdCount.incrementAndGet()
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> = flow {}

                            override fun close() {
                                closedCount.incrementAndGet()
                            }
                        }
                    }

                    override fun close() = Unit
                }
            },
        )

        val client = manager.createLiveTranslator()
        repeat(2) { iteration ->
            val ready = AtomicBoolean(false)
            client.connect(
                listener = object : TranslatorListener {
                    override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                        if (phase == ConnectionPhase.READY) ready.set(true)
                    }

                    override fun onInputTranscript(text: String) = Unit
                    override fun onOutputTranslation(text: String, isTurnComplete: Boolean) = Unit
                },
            )
            val readyDeadline = System.currentTimeMillis() + 2000L
            while (!ready.get() && (System.currentTimeMillis() < readyDeadline)) delay(10)
            assertTrue(ready.get())

            // Disconnect before any audio is processed (mimics quick self-call/busy disconnect)
            client.disconnect()
            val closeDeadline = System.currentTimeMillis() + 2000L
            while ((closedCount.get() < iteration + 1) && (System.currentTimeMillis() < closeDeadline)) {
                delay(10)
            }
            assertEquals(iteration + 1, createdCount.get())
            assertEquals(iteration + 1, closedCount.get())
        }
        manager.unloadEngine()
    }

    @Test
    fun streamsUtteranceWavToFakeEngineAndEmitsBilingualTurn() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 1 })

        val seenWavs = mutableListOf<ByteArray>()
        val conversationCreatedCount = AtomicInteger(0)
        val engineClosed = AtomicBoolean(false)

        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = { conversationCreatedCount.incrementAndGet() },
            onEngineClose = { engineClosed.set(true) },
            streamBuilder = { wavBytes, _ ->
                seenWavs.add(wavBytes)
                flow {
                    emit("IT: Buongiorno come sta?\n")
                    delay(10)
                    emit("EN: Good morning, how are you?")
                }
            },
        )

        val client = manager.createLiveTranslator(preferGpu = true)
        val phases = mutableListOf<ConnectionPhase>()
        val updates = mutableListOf<Triple<String?, String?, Boolean>>()
        val ready = AtomicBoolean(false)

        client.connect(
            contextNote = "Booking restaurant",
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    phases.add(phase)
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
                    updates.add(Triple(originalSpeech, translatedEnglish, isTurnComplete))
                }
            },
        )

        val readyDeadline = System.currentTimeMillis() + 3000L
        while (!ready.get() && (System.currentTimeMillis() < readyDeadline)) {
            delay(15)
        }
        assertTrue("Expected Gemma4LiveTranslatorClient READY", ready.get())

        // 1. Silence alone should not trigger inference
        val silent40ms = ByteArray(1280)
        repeat(10) { client.sendPcm16kChunk(silent40ms) }
        delay(80)
        assertEquals(0, seenWavs.size)

        // 2. Voiced Italian utterance (> 320ms) followed by 800ms pause flushes one WAV clip
        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2200.0)
        repeat(12) { client.sendPcm16kChunk(voiced40ms) }
        repeat(22) { client.sendPcm16kChunk(silent40ms) }

        val resultDeadline = System.currentTimeMillis() + 3000L
        while (updates.none { (_, _, complete) -> complete } && (System.currentTimeMillis() < resultDeadline)) {
            delay(15)
        }

        assertEquals(1, seenWavs.size)
        assertEquals("RIFF", String(seenWavs[0].copyOfRange(0, 4), Charsets.US_ASCII))
        assertEquals("WAVE", String(seenWavs[0].copyOfRange(8, 12), Charsets.US_ASCII))

        val finalUpdate = updates.last { (_, _, complete) -> complete }
        assertEquals("Buongiorno come sta?", finalUpdate.first)
        assertEquals("Good morning, how are you?", finalUpdate.second)

        client.disconnect()

        // Verify idle release closes engine cleanly after delay
        manager.scheduleIdleRelease()
        val closeDeadline = System.currentTimeMillis() + 2000L
        while (!engineClosed.get() && (System.currentTimeMillis() < closeDeadline)) {
            delay(15)
        }
        assertTrue(engineClosed.get())
    }

    @Test
    fun resetsConversationAfterFiveTurns() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 2 })

        val conversationCount = AtomicInteger(0)
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = { conversationCount.incrementAndGet() },
            onEngineClose = {},
            streamBuilder = { _, _ ->
                flow {
                    emit("IT: Sì grazie.\nEN: Yes, thank you.")
                }
            },
        )

        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val completedTurns = AtomicInteger(0)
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
                    if (isTurnComplete) completedTurns.incrementAndGet()
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2000.0)
        val silent40ms = ByteArray(1280)
        repeat(6) {
            repeat(10) { client.sendPcm16kChunk(voiced40ms) }
            repeat(22) { client.sendPcm16kChunk(silent40ms) }
            delay(40)
        }

        val deadline = System.currentTimeMillis() + 3000L
        while ((completedTurns.get() < 6) && (System.currentTimeMillis() < deadline)) {
            delay(15)
        }

        assertEquals(6, completedTurns.get())
        assertTrue("Expected fresh Conversation per turn to prevent KV exhaustion, got ${conversationCount.get()}", conversationCount.get() >= 2)
        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun continuousSpeechFlushesSubSentenceAtMaxClipWindow() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 3 })

        val seenClipSizes = mutableListOf<Int>()
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { wavBytes, _ ->
                seenClipSizes.add(wavBytes.size)
                flow { emit("EN: Continuing speech.\nIT: Discorso continuo.") }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        client.connect(
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    if (phase == ConnectionPhase.READY) ready.set(true)
                }

                override fun onInputTranscript(text: String) = Unit
                override fun onOutputTranslation(text: String, isTurnComplete: Boolean) = Unit
            },
        )
        while (!ready.get()) delay(10)

        // Feed 5.2s (130 * 40ms) of uninterrupted voiced audio with ZERO pause -> should flush at 5.0s
        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2000.0)
        repeat(130) { client.sendPcm16kChunk(voiced40ms) }

        val deadline = System.currentTimeMillis() + 2000L
        while (seenClipSizes.isEmpty() && (System.currentTimeMillis() < deadline)) {
            delay(15)
        }
        assertTrue("Expected continuous speech to flush by 5.0s without waiting for sentence pause", seenClipSizes.isNotEmpty())
        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun buildSegmentPromptAndParserExcludeEarlierEnglishAndAudioLabels() {
        val prompt = Gemma4LiveTranslatorClient.buildSegmentPrompt()
        assertFalse(prompt.contains("earlier english", ignoreCase = true))
        assertFalse(prompt.contains("Audio:", ignoreCase = true))

        val cleaned = Gemma4LiveTranslatorClient.parseBilingualResponse(
            "IT: Buongiorno, il gruppo Monte dei Paschi Audio:\n" +
                "EN: Good morning, the Monte dei Paschi group, earlier English",
        )
        assertFalse(cleaned.isNoSpeech)
        assertEquals("Buongiorno, il gruppo Monte dei Paschi", cleaned.italian)
        assertEquals("Good morning, the Monte dei Paschi group", cleaned.english)

        assertEquals(
            "Good morning, the Monte dei Paschi di Siena welcomes you.",
            Gemma4LiveTranslatorClient.mergeSegmentText(
                existing = "Good morning, the Monte dei Paschi",
                addition = "Monte dei Paschi di Siena\nwelcomes you.",
            ),
        )
    }

    @Test
    fun continuousSpeechMergesSubChunksIntoSingleCaptionSegment() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 6 })

        val clipSeq = AtomicInteger(0)
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { _, prompt ->
                if (prompt == Gemma4LiveTranslatorClient.buildDraftPrompt()) {
                    flow { emit("EN: Good morning, the Monte") }
                } else {
                    val idx = clipSeq.incrementAndGet()
                    flow {
                        if (idx == 1) {
                            emit("IT: Buongiorno, il gruppo Monte dei Paschi\nEN: Good morning, the Monte dei Paschi")
                        } else {
                            emit("IT: Monte dei Paschi di Siena le dà il benvenuto.\nEN: Monte dei Paschi di Siena welcomes you.")
                        }
                    }
                }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val events = mutableListOf<Triple<String, String?, Boolean>>()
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
                    events.add(Triple(segmentId, translatedEnglish, isTurnComplete))
                }
            },
        )
        while (!ready.get()) delay(10)

        // Feed >7.0s uninterrupted speech to trigger continuesUtterance=true, then pause to finish
        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2000.0)
        val silent40ms = ByteArray(1280)
        repeat(180) { client.sendPcm16kChunk(voiced40ms) }
        repeat(22) { client.sendPcm16kChunk(silent40ms) }

        val deadline = System.currentTimeMillis() + 3000L
        while (events.none { (_, _, complete) -> complete } && (System.currentTimeMillis() < deadline)) {
            delay(15)
        }

        val finalEvent = events.last { (_, _, complete) -> complete }
        val distinctIds = events.map { (id, _, _) -> id }.distinct()
        assertEquals(1, distinctIds.size)
        assertEquals(
            "Good morning, the Monte dei Paschi di Siena welcomes you.",
            finalEvent.second,
        )

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun streamingDraftAppearsBeforeSentenceEndsAndFinalReplacesCleanly() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 7 })

        val seenCalls = mutableListOf<Triple<String, String, Int>>() // (systemInstruction, prompt, maxTokens)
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
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> =
                                streamAudioPrompt(wavBytes, prompt, Gemma4AudioModelManager.MAX_TURN_OUTPUT_TOKENS)

                            override fun streamAudioPrompt(
                                wavBytes: ByteArray,
                                prompt: String,
                                maxOutputTokens: Int,
                            ): Flow<String> {
                                synchronized(seenCalls) {
                                    seenCalls.add(Triple(systemInstruction, prompt, maxOutputTokens))
                                }
                                return flow {
                                    if (prompt == Gemma4LiveTranslatorClient.buildDraftPrompt()) {
                                        emit("EN: Good morning, I am calling")
                                    } else {
                                        emit("ORIGINAL: Buongiorno, chiamo per l'appuntamento.\nEN: Good morning, I am calling about the appointment.")
                                    }
                                }
                            }

                            override fun close() = Unit
                        }
                    }

                    override fun close() = Unit
                }
            },
        )

        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val events = mutableListOf<Triple<String, String?, Boolean>>()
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
                    synchronized(events) {
                        events.add(Triple(segmentId, translatedEnglish, isTurnComplete))
                    }
                }
            },
        )
        while (!ready.get()) delay(10)

        // Feed 1.4s voiced audio with NO pause -> live draft must emit while speaker is still talking
        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2100.0)
        val silent40ms = ByteArray(1280)
        repeat(36) { client.sendPcm16kChunk(voiced40ms) }

        val draftDeadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.isEmpty() } && (System.currentTimeMillis() < draftDeadline)) {
            delay(10)
        }
        val draftSnapshot = synchronized(events) { events.toList() }
        assertTrue("Expected live draft before speaker paused", draftSnapshot.isNotEmpty())
        assertFalse(draftSnapshot.last().third)
        assertEquals("Good morning, I am calling", draftSnapshot.last().second)

        // Continue speaking 0.8s then pause 520ms -> grounded final pass replaces draft in-place
        repeat(20) { client.sendPcm16kChunk(voiced40ms) }
        repeat(14) { client.sendPcm16kChunk(silent40ms) }

        val finalDeadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.none { it.third } } && (System.currentTimeMillis() < finalDeadline)) {
            delay(10)
        }

        val allEvents = synchronized(events) { events.toList() }
        val finalEvent = allEvents.last { it.third }
        assertEquals(draftSnapshot.first().first, finalEvent.first)
        assertEquals("Good morning, I am calling about the appointment.", finalEvent.second)

        val recordedCalls = synchronized(seenCalls) { seenCalls.toList() }
        val draftCall = recordedCalls.first { (_, prompt, _) -> prompt == Gemma4LiveTranslatorClient.buildDraftPrompt() }
        val finalCall = recordedCalls.last { (_, prompt, _) -> prompt == Gemma4LiveTranslatorClient.buildSegmentPrompt() }
        assertEquals(Gemma4LiveTranslatorClient.DRAFT_SYSTEM_INSTRUCTION, draftCall.first)
        assertEquals(Gemma4LiveTranslatorClient.SYSTEM_INSTRUCTION, finalCall.first)
        assertTrue("Expected draft maxOutputTokens < final maxOutputTokens", draftCall.third < finalCall.third)

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun finalCommitPreemptsStaleDrafts() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 8 })

        val draftStarted = AtomicBoolean(false)
        val allowDraftFinish = AtomicBoolean(false)
        val executedPrompts = mutableListOf<String>()

        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { _, prompt ->
                synchronized(executedPrompts) { executedPrompts.add(prompt) }
                flow {
                    if (prompt == Gemma4LiveTranslatorClient.buildDraftPrompt()) {
                        draftStarted.set(true)
                        while (!allowDraftFinish.get()) delay(10)
                        emit("EN: Stale draft")
                    } else {
                        emit("ORIGINAL: Grazie mille.\nEN: Thank you very much.")
                    }
                }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val completed = AtomicBoolean(false)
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
                    if (isTurnComplete) completed.set(true)
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2100.0)
        val silent40ms = ByteArray(1280)
        // Trigger Draft #1
        repeat(36) { client.sendPcm16kChunk(voiced40ms) }
        val startDeadline = System.currentTimeMillis() + 2000L
        while (!draftStarted.get() && (System.currentTimeMillis() < startDeadline)) delay(10)
        assertTrue(draftStarted.get())

        // While Draft #1 is busy, speak enough to overwrite Draft #2, then pause to enqueue Final
        repeat(26) { client.sendPcm16kChunk(voiced40ms) }
        repeat(14) { client.sendPcm16kChunk(silent40ms) }
        allowDraftFinish.set(true)

        val doneDeadline = System.currentTimeMillis() + 2000L
        while (!completed.get() && (System.currentTimeMillis() < doneDeadline)) delay(10)
        assertTrue(completed.get())

        val prompts = synchronized(executedPrompts) { executedPrompts.toList() }
        assertEquals(
            listOf(
                Gemma4LiveTranslatorClient.buildDraftPrompt(),
                Gemma4LiveTranslatorClient.buildSegmentPrompt(),
            ),
            prompts,
        )

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun softRolloverCutsOnLowEnergyDipBeforeHardCeiling() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 9 })

        val finalClipDurationsMs = mutableListOf<Long>()
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { wavBytes, prompt ->
                if (prompt == Gemma4LiveTranslatorClient.buildSegmentPrompt()) {
                    val pcmBytes = (wavBytes.size - 44).coerceAtLeast(0)
                    val durationMs = (pcmBytes * 1000L) / Gemma4LiveTranslatorClient.BYTES_PER_SECOND
                    synchronized(finalClipDurationsMs) { finalClipDurationsMs.add(durationMs) }
                    flow { emit("ORIGINAL: Prima parte della frase\nEN: First part of the sentence") }
                } else {
                    flow { emit("EN: First part") }
                }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        client.connect(
            listener = object : TranslatorListener {
                override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                    if (phase == ConnectionPhase.READY) ready.set(true)
                }

                override fun onInputTranscript(text: String) = Unit
                override fun onOutputTranslation(text: String, isTurnComplete: Boolean) = Unit
            },
        )
        while (!ready.get()) delay(10)

        // Feed 5.6s voiced (140 * 40ms) + 160ms micro-dip (4 * 40ms) -> soft rollover before 7.0s ceiling!
        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2100.0)
        val silent40ms = ByteArray(1280)
        repeat(140) { client.sendPcm16kChunk(voiced40ms) }
        repeat(4) { client.sendPcm16kChunk(silent40ms) }

        val deadline = System.currentTimeMillis() + 2000L
        while (synchronized(finalClipDurationsMs) { finalClipDurationsMs.isEmpty() } &&
            (System.currentTimeMillis() < deadline)
        ) {
            delay(10)
        }

        val durations = synchronized(finalClipDurationsMs) { finalClipDurationsMs.toList() }
        assertEquals(1, durations.size)
        assertTrue(
            "Expected soft rollover between 5500ms and 6200ms, got ${durations[0]}ms",
            durations[0] in 5_500L..6_200L,
        )

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun hallucinationFilterRejectsLoopingAndOverlongOutputsOnShortClips() {
        assertTrue(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "Thank you very much for calling our customer service center please hold the line right now",
                clipDurationMs = 800L,
            ),
        )
        assertTrue(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "the bank the bank the bank",
                clipDurationMs = 2_500L,
            ),
        )
        assertTrue(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "yes yes yes yes yes",
                clipDurationMs = 2_500L,
            ),
        )
        assertFalse(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "Good morning, how can I help you today?",
                clipDurationMs = 2_000L,
            ),
        )
        assertFalse(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "two two two",
                clipDurationMs = 1_200L,
            ),
        )
        assertFalse(
            Gemma4LiveTranslatorClient.isLikelyHallucination(
                text = "For information of the bank press one, for details of the account press two, for help of the operator press three.",
                clipDurationMs = 4_800L,
            ),
        )
    }

    @Test
    fun droppedFinalPreservesDraftAndNextSentenceOpensNewSegmentForBackreading() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 10 })

        val draftSeq = AtomicInteger(0)
        val finalSeq = AtomicInteger(0)
        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { _, prompt ->
                if (prompt == Gemma4LiveTranslatorClient.buildDraftPrompt()) {
                    val idx = draftSeq.incrementAndGet()
                    flow {
                        if (idx == 1) {
                            emit("EN: Welcome to Monte dei Paschi.")
                        } else {
                            emit("EN: Press one for customer support.")
                        }
                    }
                } else {
                    val idx = finalSeq.incrementAndGet()
                    flow {
                        if (idx == 1) {
                            // Simulate a dropped/empty Final pass after Draft #1 already showed a complete sentence
                            emit("[SILENCE]")
                        } else {
                            emit("ORIGINAL: Prema uno per il supporto.\nEN: Press one for customer support.")
                        }
                    }
                }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val events = mutableListOf<Triple<String, String?, Boolean>>()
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
                    synchronized(events) {
                        events.add(Triple(segmentId, translatedEnglish, isTurnComplete))
                    }
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2100.0)
        val silent40ms = ByteArray(1280)

        // Utterance 1: draft appears, then pause triggers Final #1 which returns [SILENCE]
        repeat(36) { client.sendPcm16kChunk(voiced40ms) }
        val draft1Deadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.isEmpty() } && (System.currentTimeMillis() < draft1Deadline)) delay(10)
        repeat(14) { client.sendPcm16kChunk(silent40ms) }
        val final1Deadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.none { it.third } } && (System.currentTimeMillis() < final1Deadline)) delay(10)

        // Utterance 2: must open a NEW segmentId instead of overwriting segment 1
        repeat(36) { client.sendPcm16kChunk(voiced40ms) }
        repeat(14) { client.sendPcm16kChunk(silent40ms) }
        val final2Deadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.count { it.third } < 2 } && (System.currentTimeMillis() < final2Deadline)) delay(10)

        val finals = synchronized(events) { events.filter { it.third } }
        assertEquals(2, finals.size)
        assertTrue("Expected distinct segment IDs for backreading", finals[0].first != finals[1].first)
        assertEquals("Welcome to Monte dei Paschi.", finals[0].second)
        assertEquals("Press one for customer support.", finals[1].second)

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun finalTurnAcceptsUntaggedEnglishFallbackInsteadOfDroppingLastWords() = runBlocking {
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 11 })

        val manager = createTestManager(
            rootDir = tempFolder.root,
            onCreateConversation = {},
            onEngineClose = {},
            streamBuilder = { _, prompt ->
                if (prompt == Gemma4LiveTranslatorClient.buildDraftPrompt()) {
                    flow { emit("EN: If you want to speak with our representative") }
                } else {
                    // Simulate Gemma-4 omitting ORIGINAL:/EN: tags on the complete Final turn
                    flow { emit("If you want to speak with our representative, press one.") }
                }
            },
        )
        val client = manager.createLiveTranslator()
        val ready = AtomicBoolean(false)
        val events = mutableListOf<Triple<String, String?, Boolean>>()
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
                    synchronized(events) {
                        events.add(Triple(segmentId, translatedEnglish, isTurnComplete))
                    }
                }
            },
        )
        while (!ready.get()) delay(10)

        val voiced40ms = buildSinePcm(sampleCount = 640, amplitude = 2100.0)
        val silent40ms = ByteArray(1280)
        repeat(36) { client.sendPcm16kChunk(voiced40ms) }
        repeat(14) { client.sendPcm16kChunk(silent40ms) }

        val deadline = System.currentTimeMillis() + 2000L
        while (synchronized(events) { events.none { it.third } } && (System.currentTimeMillis() < deadline)) {
            delay(10)
        }
        val finalEvent = synchronized(events) { events.last { it.third } }
        assertEquals("If you want to speak with our representative, press one.", finalEvent.second)

        val splitTwoLine = Gemma4LiveTranslatorClient.parseUntaggedBilingualFallback(
            "Se desidera parlare con un nostro addetto, digiti il tasto uno.\n" +
                "If you want to speak with our representative, press one.",
        )
        assertEquals(
            "Se desidera parlare con un nostro addetto, digiti il tasto uno." to
                "If you want to speak with our representative, press one.",
            splitTwoLine,
        )

        client.disconnect()
        manager.unloadEngine()
    }

    @Test
    fun draftStabilizerPreventsBackwardFlicker() {
        val kept = Gemma4LiveTranslatorClient.stabilizeDraftText(
            previousDraft = "Good morning, I am calling about the appointment",
            candidateDraft = "Hello there",
        )
        assertEquals("Good morning, I am calling about the appointment", kept)

        val extended = Gemma4LiveTranslatorClient.stabilizeDraftText(
            previousDraft = "Good morning, I am calling",
            candidateDraft = "Good morning, I am calling about the bank transfer",
        )
        assertEquals("Good morning, I am calling about the bank transfer", extended)
    }

    private fun createTestManager(
        rootDir: File,
        onCreateConversation: () -> Unit,
        onEngineClose: () -> Unit,
        streamBuilder: (ByteArray, String) -> Flow<String>,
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
                    private var open = true
                    override val backendLabel: String = "FakeGPU"
                    override val isInitialized: Boolean
                        get() = open

                    override fun createConversation(systemInstruction: String): Gemma4ConversationHandle {
                        onCreateConversation()
                        return object : Gemma4ConversationHandle {
                            override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> =
                                streamBuilder(wavBytes, prompt)

                            override fun close() = Unit
                        }
                    }

                    override fun close() {
                        open = false
                        onEngineClose()
                    }
                }
            },
        )
    }

    private fun buildSinePcm(sampleCount: Int, amplitude: Double, freqHz: Double = 380.0): ByteArray {
        val out = ByteArray(sampleCount * 2)
        for (i in 0 until sampleCount) {
            val s = (sin(2.0 * PI * freqHz * i / 16000.0) * amplitude).roundToInt()
                .coerceIn(-32767, 32767)
            out[i * 2] = (s and 0xFF).toByte()
            out[i * 2 + 1] = ((s shr 8) and 0xFF).toByte()
        }
        return out
    }
}
