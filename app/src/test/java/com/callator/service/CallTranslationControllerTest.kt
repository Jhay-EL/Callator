package com.callator.service

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.media.AudioManager
import com.callator.data.AiContextRepository
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AppSettings
import com.callator.data.CallDirection
import com.callator.data.CallIntentionRepository
import com.callator.data.LiveTranslationEngine
import com.callator.data.SettingsRepository
import com.callator.network.Gemma4AudioModelManager
import com.callator.network.Gemma4ConversationHandle
import com.callator.network.Gemma4EngineHandle
import com.callator.network.OnDeviceReplySuggestionClient
import com.callator.network.OnDeviceTranslationManager
import com.callator.network.ReplySuggestion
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
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds

class CallTranslationControllerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun aiReplySuggestionsDefaultToOnInSettings() {
        assertTrue(AppSettings().aiSuggestionsEnabled)
    }

    @Test
    fun partialTranslationUpdatesSameSegmentLiveWhileSpeakerContinues() {
        var captions = emptyList<CaptionEntry>()

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Buongiorno come",
            isTurnComplete = false
        )
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            translatedEnglish = "Good morning how",
            isTurnComplete = false
        )

        assertEquals(1, captions.size)
        assertEquals("Buongiorno come", captions[0].originalSpeech)
        assertEquals("Good morning how", captions[0].translatedEnglish)
        assertFalse(captions[0].isFinal)

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Buongiorno come posso aiutarla",
            isTurnComplete = false
        )
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            translatedEnglish = "Good morning how can I help you",
            isTurnComplete = false
        )

        assertEquals(1, captions.size)
        assertEquals("Buongiorno come posso aiutarla", captions[0].originalSpeech)
        assertEquals("Good morning how can I help you", captions[0].translatedEnglish)
        assertFalse(captions[0].isFinal)
    }

    @Test
    fun overlappingNextUtteranceDoesNotClobberFinalizingPreviousUtterance() {
        var captions = emptyList<CaptionEntry>()

        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Come si chiama?",
            translatedEnglish = "What's your name?",
            isTurnComplete = false
        )
        // Caller immediately starts the next sentence before local-1 finishes finalizing.
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-2",
            originalSpeech = "Dove abita?",
            translatedEnglish = "Where do you live?",
            isTurnComplete = false
        )
        // Finalization of local-1 arrives with null translation fallback -> keeps live partial.
        captions = CallTranslationController.reduceCaptionSegmentUpdate(
            existingCaptions = captions,
            segmentId = "local-1",
            originalSpeech = "Come si chiama?",
            translatedEnglish = null,
            isTurnComplete = true
        )

        assertEquals(2, captions.size)
        assertEquals("What's your name?", captions[0].translatedEnglish)
        assertTrue(captions[0].isFinal)
        assertEquals("Where do you live?", captions[1].translatedEnglish)
        assertFalse(captions[1].isFinal)
    }

    @Test
    fun upsertSuggestionHistoryPreservesTurnsPerQuestionAndUpdatesInPlace() {
        var history = emptyList<SuggestionTurnGroup>()

        // Streaming partial for first question
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-1",
            triggerPrompt = "What is your name?",
            suggestions = listOf(ReplySuggestion("Mi chiamo Marco.", "My name is Marco."))
        )
        // Finalized second option for first question
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-1",
            triggerPrompt = "What is your name?",
            suggestions = listOf(
                ReplySuggestion("Mi chiamo Marco.", "My name is Marco."),
                ReplySuggestion("Sono Marco Rossi.", "I am Marco Rossi.")
            )
        )
        assertEquals(1, history.size)
        assertEquals(2, history[0].suggestions.size)

        // Caller asks a second question -> preserved as a new scrollable turn group
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-2",
            triggerPrompt = "Where do you live?",
            suggestions = listOf(ReplySuggestion("Abito a Milano.", "I live in Milan."))
        )
        assertEquals(2, history.size)
        assertEquals("What is your name?", history[0].triggerPrompt)
        assertEquals("Where do you live?", history[1].triggerPrompt)

        // Manual refresh on the exact same question updates the latest group in place
        history = CallTranslationController.upsertSuggestionHistory(
            existing = history,
            groupId = "sug-3",
            triggerPrompt = "Where do you live?",
            suggestions = listOf(ReplySuggestion("Vivo a Milano centro.", "I live in central Milan."))
        )
        assertEquals(2, history.size)
        assertEquals("sug-3", history[1].id)
        assertEquals("Vivo a Milano centro.", history[1].suggestions[0].italian)
    }

    @Test
    fun setCallIntentionGeneratesOpeningSuggestionPreAnswerAndAvoidsDuplicateOnActivation() = runBlocking {
        val inferenceCount = AtomicInteger(0)
        val seenRequests = mutableListOf<GenerateContentRequest>()
        val fakeModel = createFakeModel(
            streamChunks = listOf(
                "1. Ciao, mi chiamo John Lloyd Malabanan, vorrei richiedere un certificato medico. || Hi, my name is John Lloyd Malabanan, I would like to request a medical certificate."
            ),
            onGenerateRequest = { req ->
                inferenceCount.incrementAndGet()
                seenRequests.add(req)
            }
        )
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context).apply {
            setAiSuggestionsEnabled(false)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json")).apply {
            updateProfileContent(state.value.activeProfileId, "Name: John Lloyd Malabanan")
        }
        val intentionRepo = CallIntentionRepository(File(tempFolder.root, "ai_context/intentions.json"))
        val suggestionClient = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val translationManager = OnDeviceTranslationManager(suggestionClient)

        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            callIntentionRepository = intentionRepo,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = translationManager
        )

        // Call begins in RINGING or DIALING with AI suggestions initially off.
        controller.startNewCallSession()
        assertFalse(settingsRepo.settings.value.aiSuggestionsEnabled)
        assertEquals("", controller.uiState.value.activeIntention)

        // Setting an intention before answering/accepting auto-enables AI Reply and generates opening sentence.
        controller.setCallIntention(
            intention = "calling a doctor to get a medical certificate because im sick",
            saveAsPreset = true
        )

        val deadline = System.currentTimeMillis() + 3000L
        while (controller.uiState.value.suggestions.isEmpty() && System.currentTimeMillis() < deadline) {
            delay(20)
        }

        val stateAfterIntention = controller.uiState.value
        assertTrue(settingsRepo.settings.value.aiSuggestionsEnabled)
        assertEquals(
            "calling a doctor to get a medical certificate because im sick",
            stateAfterIntention.activeIntention
        )
        assertEquals(5, intentionRepo.state.value.presets.size)
        assertEquals(1, stateAfterIntention.suggestions.size)
        assertTrue(stateAfterIntention.suggestions[0].english.contains("medical certificate"))
        assertEquals(1, inferenceCount.get())
        assertTrue(
            seenRequests[0].contents.firstOrNull()?.toString()
                ?.contains("medical certificate") == true ||
                stateAfterIntention.suggestionHistory.firstOrNull()?.triggerPrompt?.startsWith("Opening · ") == true
        )

        // Transitioning RINGING/DIALING -> ACTIVE must NOT redundantly re-run the same opening suggestion.
        controller.onCallActivated()
        delay(80)
        assertEquals(1, inferenceCount.get())

        // Finishing the call captures the intention in the snapshot and resets state for the next call.
        val snapshot = controller.finishCallAndSnapshot()
        assertEquals("calling a doctor to get a medical certificate because im sick", snapshot.intention)
        assertEquals("", controller.uiState.value.activeIntention)
        assertNull(controller.uiState.value.activeIntentionId)
    }

    @Test
    fun startNewCallSessionAutoGeneratesOpeningWhenAiSuggestionsAlreadyEnabled() = runBlocking {
        val inferenceCount = AtomicInteger(0)
        val fakeModel = createFakeModel(
            streamChunks = listOf("1. Buongiorno! || Good morning!"),
            onGenerateRequest = { inferenceCount.incrementAndGet() }
        )
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context).apply {
            setAiSuggestionsEnabled(false)
        }.apply {
            setAiSuggestionsEnabled(true)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json"))
        val suggestionClient = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient)
        )

        controller.startNewCallSession()

        val deadline = System.currentTimeMillis() + 3000L
        while (controller.uiState.value.suggestions.isEmpty() && System.currentTimeMillis() < deadline) {
            delay(20)
        }

        assertEquals(1, inferenceCount.get())
        assertEquals("Buongiorno!", controller.uiState.value.suggestions.first().italian)
    }

    @Test
    fun nanoContextEngineAutomaticallyUsesPopulatedAiNotesWhenToggleIsOff() {
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context).apply {
            setTranslationEngine(LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO)
            setUseAiNotesForTranslation(false)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json")).apply {
            updateProfileContent(state.value.activeProfileId, "Name: John Lloyd\nCity: Milan")
        }
        val suggestionClient = OnDeviceReplySuggestionClient()
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient)
        )

        val resolved = controller.resolveTranslationContextNote()
        assertTrue(resolved.contains("John Lloyd"))

        controller.setAiSuggestionLanguage(AiSuggestionLanguage.ITALIAN_ONLY)
        assertEquals(AiSuggestionLanguage.ITALIAN_ONLY, settingsRepo.settings.value.aiSuggestionLanguage)

        controller.startNewCallSession(CallDirection.OUTGOING)
        assertEquals(CallDirection.OUTGOING, controller.uiState.value.callDirection)
    }

    @Test
    fun phaseTwoRefinementUpdatesCaptionInPlaceWithoutDuplicateSuggestions() = runBlocking {
        val inferenceCount = AtomicInteger(0)
        val fakeModel = createFakeModel(
            streamChunks = listOf("1. Certo, sono disponibile domani. || Sure, I am available tomorrow."),
            onGenerateRequest = { inferenceCount.incrementAndGet() }
        )
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context).apply {
            setAiSuggestionsEnabled(true)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json"))
        val suggestionClient = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient)
        )

        // Phase 1: Instant caption while deferring TTS for accurate Phase 2 refinement
        controller.upsertCaptionSegment(
            segmentId = "local-1",
            originalSpeech = "La chiamo per confermare l'appuntamento di domani.",
            translatedEnglish = "I call her to confirm tomorrow's appointment.",
            isTurnComplete = true,
            deferTts = true
        )

        val deadline = System.currentTimeMillis() + 3000L
        while (inferenceCount.get() == 0 && System.currentTimeMillis() < deadline) {
            delay(20)
        }
        assertEquals(1, inferenceCount.get())
        assertEquals(1, controller.uiState.value.captions.size)

        // Phase 2: Async Nano refinement updates English translation in place and clears deferTts
        controller.upsertCaptionSegment(
            segmentId = "local-1",
            originalSpeech = "La chiamo per confermare l'appuntamento di domani.",
            translatedEnglish = "I'm calling you to confirm tomorrow's appointment.",
            isTurnComplete = true,
            deferTts = false
        )
        delay(250)

        assertEquals(1, controller.uiState.value.captions.size)
        assertEquals(
            "I'm calling you to confirm tomorrow's appointment.",
            controller.uiState.value.captions[0].translatedEnglish
        )
        assertTrue(controller.uiState.value.captions[0].isFinal)
        assertEquals(1, inferenceCount.get())
    }

    @Test
    fun singleWordBackchannelDoesNotAutoTriggerSuggestions() = runBlocking {
        val inferenceCount = AtomicInteger(0)
        val fakeModel = createFakeModel(
            streamChunks = listOf("1. Certo! || Sure!"),
            onGenerateRequest = { inferenceCount.incrementAndGet() }
        )
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context).apply {
            setAiSuggestionsEnabled(true)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json"))
        val suggestionClient = OnDeviceReplySuggestionClient(modelProvider = { fakeModel })
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient)
        )

        controller.upsertCaptionSegment(
            segmentId = "backchannel-1",
            originalSpeech = "Sì",
            translatedEnglish = "Yes",
            isTurnComplete = true,
            deferTts = false
        )
        delay(350)
        assertEquals(0, inferenceCount.get())
    }

    @Test
    fun sustainedSilentChunksSurfaceVoipWarningAndClearWhenAudioArrives() {
        val context = createTestContext(tempFolder.root)
        val settingsRepo = SettingsRepository(context)
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json"))
        val suggestionClient = OnDeviceReplySuggestionClient()
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient),
        )
        controller.setTranslationReadyForTest()

        // 40ms silent PCM16 chunks at 16 kHz = 1280 bytes; 70 chunks = 2800ms (> 2600ms threshold)
        val silentChunk = ByteArray(1280)
        repeat(70) {
            controller.inspectIncomingAudioChunk(
                chunk = silentChunk,
                audioModeOverride = AudioManager.MODE_IN_COMMUNICATION,
            )
        }

        val warning = controller.uiState.value.audioWarning.orEmpty()
        assertTrue("Expected Wi-Fi Calling / VoIP warning, got: $warning", warning.contains("Wi-Fi Calling"))

        // Non-silent PCM sample clears warning immediately
        val nonSilentChunk = ByteArray(1280).apply {
            this[0] = 0x00
            this[1] = 0x04 // sample = 1024
        }
        controller.inspectIncomingAudioChunk(nonSilentChunk)
        assertNull(controller.uiState.value.audioWarning)
    }

    @Test
    fun gemma4InitializesAutomaticallyOnIncomingRingBeforeAnswer() = runBlocking {
        val context = createTestContext(tempFolder.root)
        val modelDir = File(tempFolder.root, Gemma4AudioModelManager.MODELS_DIR).apply { mkdirs() }
        File(modelDir, Gemma4AudioModelManager.MODEL_FILENAME).writeBytes(ByteArray(16) { 7 })

        val initCalls = AtomicInteger(0)
        val engineClosed = AtomicInteger(0)
        val gemma4Manager = Gemma4AudioModelManager(
            context = context,
            shizukuAudioBridge = null,
            idleReleaseDelay = 80.milliseconds,
            minValidModelBytes = 4L,
            engineFactory = { _, _, _ ->
                initCalls.incrementAndGet()
                object : Gemma4EngineHandle {
                    private var alive = true
                    override val backendLabel: String = "FakeGPU"
                    override val isInitialized: Boolean get() = alive
                    override fun createConversation(systemInstruction: String): Gemma4ConversationHandle =
                        throw UnsupportedOperationException()
                    override fun close() {
                        alive = false
                        engineClosed.incrementAndGet()
                    }
                }
            },
        )
        val settingsRepo = SettingsRepository(context).apply {
            setTranslationEngine(LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO)
        }
        val aiContextRepo = AiContextRepository(File(tempFolder.root, "ai_context/profiles.json"))
        val suggestionClient = OnDeviceReplySuggestionClient()
        val controller = CallTranslationController(
            context = context,
            settingsRepository = settingsRepo,
            aiContextRepository = aiContextRepo,
            shizukuAudioBridge = null,
            onDeviceSuggestionClient = suggestionClient,
            onDeviceTranslationManager = OnDeviceTranslationManager(suggestionClient),
            gemma4AudioModelManager = gemma4Manager,
        )

        // Trigger incoming call (ringing — before answer / onCallActivated)
        controller.startNewCallSession(CallDirection.INCOMING)

        val warmDeadline = System.currentTimeMillis() + 3000L
        while (!gemma4Manager.isEngineWarm() && (System.currentTimeMillis() < warmDeadline)) {
            delay(15)
        }
        assertEquals(1, initCalls.get())
        assertTrue("Expected Gemma 4 engine warm before user answers", gemma4Manager.isEngineWarm())

        // Answering reuses already-initialized engine without re-loading
        controller.onCallActivated(CallDirection.INCOMING)
        delay(40)
        assertEquals(1, initCalls.get())

        // Ending call keeps engine warm briefly then closes on idle timeout
        controller.finishCallAndSnapshot()
        assertTrue(gemma4Manager.isEngineWarm())
        val closeDeadline = System.currentTimeMillis() + 2000L
        while ((engineClosed.get() == 0) && (System.currentTimeMillis() < closeDeadline)) {
            delay(15)
        }
        assertEquals(1, engineClosed.get())
    }

    private fun createTestContext(rootDir: File): Context {
        val map = HashMap<String, Any?>()
        val editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) map[key] = value
            }
            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) map[key] = values
            }
            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) map[key] = value
            }
            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) map[key] = value
            }
            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) map[key] = value
            }
            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) map[key] = value
            }
            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) map.remove(key)
            }
            override fun clear(): SharedPreferences.Editor = apply { map.clear() }
            override fun commit(): Boolean = true
            override fun apply() = Unit
        }
        val prefs = object : SharedPreferences {
            override fun getAll(): MutableMap<String, *> = map
            override fun getString(key: String?, defValue: String?): String? =
                (map[key] as? String) ?: defValue
            @Suppress("UNCHECKED_CAST")
            override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
                (map[key] as? MutableSet<String>) ?: defValues
            override fun getInt(key: String?, defValue: Int): Int =
                (map[key] as? Int) ?: defValue
            override fun getLong(key: String?, defValue: Long): Long =
                (map[key] as? Long) ?: defValue
            override fun getFloat(key: String?, defValue: Float): Float =
                (map[key] as? Float) ?: defValue
            override fun getBoolean(key: String?, defValue: Boolean): Boolean =
                (map[key] as? Boolean) ?: defValue
            override fun contains(key: String?): Boolean = map.containsKey(key)
            override fun edit(): SharedPreferences.Editor = editor
            override fun registerOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?
            ) = Unit
            override fun unregisterOnSharedPreferenceChangeListener(
                listener: SharedPreferences.OnSharedPreferenceChangeListener?
            ) = Unit
        }
        return object : ContextWrapper(null) {
            override fun getFilesDir(): File = rootDir
            override fun getCacheDir(): File = File(rootDir, "cache")
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
        }
    }

    private fun createFakeModel(
        streamChunks: List<String>,
        onGenerateRequest: (GenerateContentRequest) -> Unit
    ): GenerativeModel {
        val fakeCaches = Proxy.newProxyInstance(
            Caches::class.java.classLoader,
            arrayOf(Caches::class.java)
        ) { _, method, args ->
            when (method.name) {
                "create" -> {
                    val req = args[0] as CreateCachedContextRequest
                    val ctor = CachedContext::class.java.declaredConstructors.first()
                    ctor.isAccessible = true
                    ctor.newInstance(req.name, null) as CachedContext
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
                "isCachingFeatureAvailable" -> true
                "isSystemPromptAvailable" -> false
                "warmup" -> Unit
                "close" -> Unit
                "generateContentStream" -> {
                    val req = args[0] as GenerateContentRequest
                    onGenerateRequest(req)
                    flow<GenerateContentResponse> {
                        for (chunk in streamChunks) {
                            delay(5)
                            val candCtor = Candidate::class.java.declaredConstructors.first()
                            candCtor.isAccessible = true
                            val candidate = candCtor.newInstance(chunk, null, null) as Candidate
                            val respCtor = GenerateContentResponse::class.java.declaredConstructors.first {
                                it.parameterCount == 3
                            }
                            respCtor.isAccessible = true
                            emit(
                                respCtor.newInstance(
                                    listOf(candidate),
                                    emptyList<Candidate>(),
                                    null
                                ) as GenerateContentResponse
                            )
                        }
                    }
                }
                else -> null
            }
        } as GenerativeModel
    }
}
