package com.callator.service

import android.content.Context
import android.media.AudioManager
import android.media.MediaRecorder
import android.util.Log
import com.callator.audio.CallRecorder
import com.callator.audio.PcmAudioUtils
import com.callator.data.AiContextRepository
import com.callator.data.AiSuggestionEngine
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallAudioSourceOption
import com.callator.data.CallDirection
import com.callator.data.CallIntentionRepository
import com.callator.data.LiveTranslationEngine
import com.callator.data.SettingsRepository
import com.callator.network.ConnectionPhase
import com.callator.network.Gemma4AudioModelManager
import com.callator.network.Gemma4ReplySuggestionClient
import com.callator.network.Gemma4TextTranslator
import com.callator.network.LiveCallTranslator
import com.callator.network.LocalTtsAudioPlayer
import com.callator.network.OnDeviceLocalStatus
import com.callator.network.OnDeviceReplySuggestionClient
import com.callator.network.OnDeviceTranslationManager
import com.callator.network.ParakeetModelManager
import com.callator.network.ReplyPromptSupport
import com.callator.network.ReplySuggestion
import com.callator.network.SuggestionResult
import com.callator.network.TranscriptTurnInput
import com.callator.network.TranslatorListener
import com.callator.shizuku.ShizukuAudioBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

data class CaptionEntry(
    val id: String = UUID.randomUUID().toString(),
    val translatedEnglish: String,
    val originalSpeech: String = "",
    val isFinal: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis(),
)

data class SuggestionTurnGroup(
    val id: String,
    val triggerPrompt: String,
    val suggestions: List<ReplySuggestion>,
    val timestampMillis: Long = System.currentTimeMillis(),
)

data class TranslationUiState(
    val isTranslating: Boolean = false,
    val isRecording: Boolean = false,
    val phase: ConnectionPhase = ConnectionPhase.DISCONNECTED,
    val statusNote: String? = null,
    val errorMessage: String? = null,
    val recordingError: String? = null,
    val captions: List<CaptionEntry> = emptyList(),
    val suggestions: List<ReplySuggestion> = emptyList(),
    val suggestionHistory: List<SuggestionTurnGroup> = emptyList(),
    val isSuggesting: Boolean = false,
    val suggestionError: String? = null,
    val suggestionSource: String? = null,
    val activeIntention: String = "",
    val activeIntentionId: String? = null,
    val callDirection: CallDirection = CallDirection.INCOMING,
    val audioWarning: String? = null,
)

data class CallSessionSnapshot(
    val captions: List<CaptionEntry>,
    val recordingPath: String?,
    val intention: String? = null,
)

/**
 * Coordinates a single shared Shizuku audio stream and fans out 16kHz PCM chunks
 * to the local on-device Italian->English translator and/or CallRecorder (full call WAV),
 * while triggering on-device Gemini Nano reply suggestions from the user's AI Context Notepad.
 */
class CallTranslationController(
    context: Context,
    private val settingsRepository: SettingsRepository,
    private val aiContextRepository: AiContextRepository,
    private val shizukuAudioBridge: ShizukuAudioBridge? = null,
    private val callIntentionRepository: CallIntentionRepository? = null,
    private val onDeviceSuggestionClient: OnDeviceReplySuggestionClient = OnDeviceReplySuggestionClient(),
    private val onDeviceTranslationManager: OnDeviceTranslationManager = OnDeviceTranslationManager(
        onDeviceSuggestionClient,
    ),
    private val localTtsAudioPlayer: LocalTtsAudioPlayer? = null,
    private val gemma4AudioModelManager: Gemma4AudioModelManager? = null,
    private val gemma4ReplySuggestionClient: Gemma4ReplySuggestionClient? =
        gemma4AudioModelManager?.createReplySuggestionClient(),
    private val parakeetModelManager: ParakeetModelManager? = null,
) {
    private val gemma4TextTranslator: Gemma4TextTranslator? =
        gemma4AudioModelManager?.let { Gemma4TextTranslator(modelManager = it, preferGpu = true) }
    private val recorder = CallRecorder(context)
    private val audioManager = runCatching {
        context.getSystemService(AudioManager::class.java)
    }.getOrNull()
    private val suggestionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeClient: LiveCallTranslator? = null
    private var suggestionJob: Job? = null
    private var suggestionGenerationSeq: Long = 0L
    private var callSessionId: Long = 0L

    private val _uiState = MutableStateFlow(TranslationUiState())
    val uiState: StateFlow<TranslationUiState> = _uiState.asStateFlow()

    private val lock = Any()
    private var shizukuCaptureActive = false
    private var activeCaptureAudioSource = settingsRepository.settings.value.audioSourceOption.audioSource
    private var silentCaptureMs = 0L
    private var hasReceivedAudioSignal = false
    private var triedVoiceCallFallback = false
    private var completedRecordingPath: String? = null
    private var lastAutoSuggestedKey: String? = null
    private var lastOpeningKey: String? = null
    private val spokenTtsSegmentIds = HashSet<String>()

    init {
        suggestionScope.launch {
            aiContextRepository.state.drop(1).collect { (_) ->
                if (settingsRepository.settings.value.aiSuggestionsEnabled) {
                    delay(CONTEXT_WARMUP_DEBOUNCE)
                    warmupOnDeviceSuggestionsIfNeeded()
                }
            }
        }
    }

    fun startNewCallSession(direction: CallDirection = CallDirection.INCOMING) {
        synchronized(lock) {
            callSessionId++
            suggestionGenerationSeq++
            suggestionJob?.cancel()
            suggestionJob = null
            completedRecordingPath = null
            lastAutoSuggestedKey = null
            lastOpeningKey = null
            spokenTtsSegmentIds.clear()
            silentCaptureMs = 0L
            hasReceivedAudioSignal = false
            triedVoiceCallFallback = false
            _uiState.value = TranslationUiState(callDirection = direction)
        }
        val enginePref = settingsRepository.settings.value.translationEngine
        if ((enginePref != LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) &&
            (enginePref != LiveTranslationEngine.ON_DEVICE_PARAKEET_V3)
        ) {
            onDeviceTranslationManager.warmupAsync()
        }
        warmupParakeetEngineIfSelected()
        warmupGemma4EngineIfSelected()
        shizukuAudioBridge?.prewarmService()
        warmupOnDeviceSuggestionsIfNeeded()
        scheduleOpeningSuggestionIfNeeded()
    }

    fun onCallActivated(direction: CallDirection = _uiState.value.callDirection) {
        synchronized(lock) {
            if (_uiState.value.callDirection != direction) {
                lastOpeningKey = null
                _uiState.value = _uiState.value.copy(callDirection = direction)
            }
        }
        val enginePref = settingsRepository.settings.value.translationEngine
        if ((enginePref != LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) &&
            (enginePref != LiveTranslationEngine.ON_DEVICE_PARAKEET_V3)
        ) {
            onDeviceTranslationManager.warmupAsync()
        }
        warmupParakeetEngineIfSelected()
        warmupGemma4EngineIfSelected()
        shizukuAudioBridge?.prewarmService()
        warmupOnDeviceSuggestionsIfNeeded()
        scheduleOpeningSuggestionIfNeeded()
    }

    @Suppress("DeferredResultUnused")
    private fun warmupParakeetEngineIfSelected() {
        val mgr = parakeetModelManager ?: return
        mgr.cancelIdleRelease()
        if ((settingsRepository.settings.value.translationEngine == LiveTranslationEngine.ON_DEVICE_PARAKEET_V3) &&
            mgr.isModelAvailableOnDisk()
        ) {
            mgr.ensureInitializedAsync()
        }
    }

    @Suppress("DeferredResultUnused")
    private fun warmupGemma4EngineIfSelected() {
        val mgr = gemma4AudioModelManager ?: return
        mgr.cancelIdleRelease()
        with(settingsRepository.settings.value) {
            val needsGemma4 = (translationEngine == LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) ||
                (translationEngine == LiveTranslationEngine.ON_DEVICE_PARAKEET_V3) ||
                (aiSuggestionsEnabled && (aiSuggestionEngine == AiSuggestionEngine.GEMMA4))
            if (needsGemma4 && mgr.isModelAvailableOnDisk()) {
                mgr.ensureInitializedAsync(preferGpu = true)
            }
        }
    }

    fun startTranslation() {
        synchronized(lock) {
            if (_uiState.value.isTranslating) return

            val settingsSnapshot = settingsRepository.settings.value
            val audioOption = settingsSnapshot.audioSourceOption
            val translationEngine = settingsSnapshot.translationEngine
            val preferNanoContext = translationEngine == LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO
            val contextNote = resolveTranslationContextNote(settingsSnapshot)
            val gemma4Mgr = gemma4AudioModelManager
            val parakeetMgr = parakeetModelManager
            val useParakeet = (translationEngine == LiveTranslationEngine.ON_DEVICE_PARAKEET_V3) &&
                (parakeetMgr?.isModelAvailableOnDisk() == true)
            val useGemma4 = (translationEngine == LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO) &&
                (gemma4Mgr?.isModelAvailableOnDisk() == true)
            val engineLabel = when {
                useParakeet -> translationEngine.shortLabel
                useGemma4 -> translationEngine.shortLabel
                translationEngine == LiveTranslationEngine.ON_DEVICE_PARAKEET_V3 ->
                    "${LiveTranslationEngine.ON_DEVICE_FAST.shortLabel} (Parakeet not downloaded)"
                translationEngine == LiveTranslationEngine.ON_DEVICE_GEMMA4_AUDIO ->
                    "${LiveTranslationEngine.ON_DEVICE_FAST.shortLabel} (Gemma 4 fallback)"
                else -> translationEngine.shortLabel
            }

            if (!useGemma4 && !useParakeet) {
                onDeviceTranslationManager.warmupAsync()
            }
            warmupOnDeviceSuggestionsIfNeeded()
            val usingHybridGemma4 = useGemma4 &&
                (onDeviceTranslationManager.status.value !is OnDeviceLocalStatus.Unavailable)
            val client: LiveCallTranslator = when {
                useParakeet -> {
                    parakeetMgr.cancelIdleRelease()
                    gemma4Mgr?.takeIf { it.isModelAvailableOnDisk() }?.cancelIdleRelease()
                    parakeetMgr.createLiveTranslator(
                        onDeviceTranslationManager = onDeviceTranslationManager,
                        gemma4TextTranslator = gemma4TextTranslator?.takeIf {
                            gemma4Mgr?.isModelAvailableOnDisk() == true
                        },
                    )
                }

                useGemma4 -> {
                    gemma4Mgr.cancelIdleRelease()
                    onDeviceTranslationManager.attachGemma4ModelManager(gemma4Mgr)
                    if (usingHybridGemma4) {
                        onDeviceTranslationManager.createLiveTranslator(
                            preferNanoContext = false,
                            preferGemma4Text = true,
                        )
                    } else {
                        gemma4Mgr.createLiveTranslator(preferGpu = true)
                    }
                }

                else -> {
                    onDeviceTranslationManager.createLiveTranslator(
                        preferNanoContext = preferNanoContext,
                    )
                }
            }
            localTtsAudioPlayer?.setEnabled(settingsSnapshot.localTtsPlaybackEnabled)
            activeClient?.disconnect()
            activeClient = client
            silentCaptureMs = 0L
            hasReceivedAudioSignal = false
            triedVoiceCallFallback = false

            _uiState.value = _uiState.value.copy(
                isTranslating = true,
                phase = ConnectionPhase.CONNECTING,
                statusNote = "Preparing $engineLabel (${audioOption.label})...",
                errorMessage = null,
                audioWarning = null,
            )

            client.connect(
                targetLanguageCode = "en",
                contextNote = contextNote,
                listener = object : TranslatorListener {
                    override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                        when (phase) {
                            ConnectionPhase.CONNECTING -> {
                                _uiState.value = _uiState.value.copy(
                                    phase = ConnectionPhase.CONNECTING,
                                    statusNote = "Connecting to $engineLabel...",
                                    errorMessage = null,
                                )
                            }

                            ConnectionPhase.READY -> {
                                _uiState.value = _uiState.value.copy(
                                    phase = ConnectionPhase.READY,
                                    statusNote = "$engineLabel listening (${audioOption.name})...",
                                    errorMessage = null,
                                )
                                ensureShizukuCaptureRunning(audioOption.audioSource)
                            }

                            ConnectionPhase.DISCONNECTED -> {
                                synchronized(lock) {
                                    _uiState.value = _uiState.value.copy(
                                        isTranslating = false,
                                        phase = ConnectionPhase.DISCONNECTED,
                                        statusNote = null,
                                    )
                                    stopShizukuIfIdleLocked()
                                }
                            }

                            ConnectionPhase.ERROR -> {
                                val canFallbackToGemmaAudio = usingHybridGemma4 &&
                                    ((errorMessage?.contains("binderDied", ignoreCase = true) == true) ||
                                        (errorMessage?.contains("UNAVAILABLE", ignoreCase = true) == true))
                                if (canFallbackToGemmaAudio) {
                                    Log.w(TAG, "Hybrid ASR unavailable ($errorMessage); falling back to Gemma-4 Audio")
                                    fallbackToPureGemma4Audio(
                                        gemma4Mgr = gemma4Mgr,
                                        audioOption = audioOption,
                                        contextNote = contextNote,
                                    )
                                } else {
                                    synchronized(lock) {
                                        _uiState.value = _uiState.value.copy(
                                            isTranslating = false,
                                            phase = ConnectionPhase.ERROR,
                                            statusNote = null,
                                            errorMessage = errorMessage ?: "Translation connection error",
                                        )
                                        stopShizukuIfIdleLocked()
                                    }
                                }
                            }
                        }
                    }

                    override fun onInputTranscript(text: String) {
                        appendOriginalTranscript(text)
                    }

                    override fun onPendingInputTranscript(text: String) {
                        replacePendingOriginalTranscript(text)
                    }

                    override fun onOutputTranslation(text: String, isTurnComplete: Boolean) {
                        appendEnglishTranslation(text, isTurnComplete)
                    }

                    override fun onSegmentUpdate(
                        segmentId: String,
                        originalSpeech: String?,
                        translatedEnglish: String?,
                        isTurnComplete: Boolean,
                        deferTts: Boolean,
                    ) {
                        upsertCaptionSegment(
                            segmentId = segmentId,
                            originalSpeech = originalSpeech,
                            translatedEnglish = translatedEnglish,
                            isTurnComplete = isTurnComplete,
                            deferTts = deferTts,
                        )
                    }
                },
            )
        }
    }

    private fun fallbackToPureGemma4Audio(
        gemma4Mgr: Gemma4AudioModelManager,
        audioOption: CallAudioSourceOption,
        contextNote: String,
    ) {
        synchronized(lock) {
            activeClient?.disconnect()
            onDeviceTranslationManager.releaseCallWarmup()
            gemma4Mgr.cancelIdleRelease()
            val fallbackClient = gemma4Mgr.createLiveTranslator(preferGpu = true)
            activeClient = fallbackClient
            _uiState.value = _uiState.value.copy(
                isTranslating = true,
                phase = ConnectionPhase.CONNECTING,
                statusNote = "Switching to Gemma 4 Audio (${audioOption.label})...",
                errorMessage = null,
            )
            fallbackClient.connect(
                targetLanguageCode = "en",
                contextNote = contextNote,
                listener = object : TranslatorListener {
                    override fun onPhaseChanged(phase: ConnectionPhase, errorMessage: String?) {
                        when (phase) {
                            ConnectionPhase.CONNECTING -> {
                                _uiState.value = _uiState.value.copy(
                                    phase = ConnectionPhase.CONNECTING,
                                    statusNote = "Connecting Gemma 4 Audio...",
                                    errorMessage = null,
                                )
                            }

                            ConnectionPhase.READY -> {
                                _uiState.value = _uiState.value.copy(
                                    phase = ConnectionPhase.READY,
                                    statusNote = "Gemma 4 Audio listening (${audioOption.name})...",
                                    errorMessage = null,
                                )
                                ensureShizukuCaptureRunning(audioOption.audioSource)
                            }

                            ConnectionPhase.DISCONNECTED -> {
                                synchronized(lock) {
                                    _uiState.value = _uiState.value.copy(
                                        isTranslating = false,
                                        phase = ConnectionPhase.DISCONNECTED,
                                        statusNote = null,
                                    )
                                    stopShizukuIfIdleLocked()
                                }
                            }

                            ConnectionPhase.ERROR -> {
                                synchronized(lock) {
                                    _uiState.value = _uiState.value.copy(
                                        isTranslating = false,
                                        phase = ConnectionPhase.ERROR,
                                        statusNote = null,
                                        errorMessage = errorMessage ?: "Gemma 4 Audio failed",
                                    )
                                    stopShizukuIfIdleLocked()
                                }
                            }
                        }
                    }

                    override fun onInputTranscript(text: String) = appendOriginalTranscript(text)
                    override fun onPendingInputTranscript(text: String) = replacePendingOriginalTranscript(text)
                    override fun onOutputTranslation(text: String, isTurnComplete: Boolean) =
                        appendEnglishTranslation(text, isTurnComplete)

                    override fun onSegmentUpdate(
                        segmentId: String,
                        originalSpeech: String?,
                        translatedEnglish: String?,
                        isTurnComplete: Boolean,
                        deferTts: Boolean,
                    ) {
                        upsertCaptionSegment(
                            segmentId = segmentId,
                            originalSpeech = originalSpeech,
                            translatedEnglish = translatedEnglish,
                            isTurnComplete = isTurnComplete,
                            deferTts = deferTts,
                        )
                    }
                },
            )
        }
    }

    fun stopTranslation() {
        synchronized(lock) {
            callSessionId++
            suggestionGenerationSeq++
            suggestionJob?.cancel()
            suggestionJob = null
            localTtsAudioPlayer?.stopSpeaking()
            activeClient?.disconnect()
            activeClient = null
            _uiState.value = _uiState.value.copy(
                isTranslating = false,
                phase = ConnectionPhase.DISCONNECTED,
                statusNote = null,
                audioWarning = null,
                isSuggesting = false,
            )
            stopShizukuIfIdleLocked()
        }
    }

    fun setLocalTtsPlaybackEnabled(enabled: Boolean) {
        settingsRepository.setLocalTtsPlaybackEnabled(enabled)
        localTtsAudioPlayer?.setEnabled(enabled)
    }

    fun setAiSuggestionEngine(engine: AiSuggestionEngine) {
        settingsRepository.setAiSuggestionEngine(engine)
        onDeviceSuggestionClient.setPreferFastNpu(engine == AiSuggestionEngine.NANO_FAST)
        warmupOnDeviceSuggestionsIfNeeded()
        refreshSuggestionsAfterSettingChange()
    }

    fun setAiSuggestionTone(tone: AiSuggestionTone) {
        settingsRepository.setAiSuggestionTone(tone)
        refreshSuggestionsAfterSettingChange()
    }

    fun setAiSuggestionLanguage(language: AiSuggestionLanguage) {
        settingsRepository.setAiSuggestionLanguage(language)
        refreshSuggestionsAfterSettingChange()
    }

    fun setUseAiNotesForTranslation(enabled: Boolean) {
        settingsRepository.setUseAiNotesForTranslation(enabled)
        activeClient?.updateContextNote(resolveTranslationContextNote(settingsRepository.settings.value))
    }

    fun setTranslationEngine(engine: LiveTranslationEngine) {
        settingsRepository.setTranslationEngine(engine)
        activeClient?.updateContextNote(resolveTranslationContextNote(settingsRepository.settings.value))
    }

    fun selectAiContextProfile(profileId: String) {
        aiContextRepository.selectProfile(profileId)
        activeClient?.updateContextNote(resolveTranslationContextNote(settingsRepository.settings.value))
        refreshSuggestionsAfterSettingChange()
    }

    private fun refreshSuggestionsAfterSettingChange() {
        warmupOnDeviceSuggestionsIfNeeded()
        val hasCaptions: Boolean
        val enabled: Boolean
        synchronized(lock) {
            enabled = settingsRepository.settings.value.aiSuggestionsEnabled
            hasCaptions = _uiState.value.captions.isNotEmpty()
            if (enabled && !hasCaptions) {
                lastOpeningKey = null
            }
        }
        if (enabled) {
            if (hasCaptions) {
                requestSuggestionNow()
            } else {
                scheduleOpeningSuggestionIfNeeded()
            }
        }
    }

    fun setCallIntention(
        intention: String,
        presetId: String? = null,
        saveAsPreset: Boolean = false,
    ) {
        val cleanIntention = intention.trim().take(ReplyPromptSupport.MAX_INTENTION_CHARS)
        val resolvedPresetId = if (saveAsPreset && cleanIntention.isNotEmpty() && (presetId == null)) {
            val shortTitle = cleanIntention.lineSequence().firstOrNull().orEmpty().trim().take(36)
            callIntentionRepository?.createIntention(
                title = shortTitle.ifEmpty { "Call Intention" },
                intentionText = cleanIntention,
            )?.id
        } else {
            presetId
        }

        val captionsSnapshot: List<CaptionEntry>
        synchronized(lock) {
            lastOpeningKey = null
            lastAutoSuggestedKey = null
            captionsSnapshot = _uiState.value.captions
            _uiState.value = _uiState.value.copy(
                activeIntention = cleanIntention,
                activeIntentionId = resolvedPresetId,
                suggestionError = null,
            )
        }

        if (cleanIntention.isNotEmpty() && !settingsRepository.settings.value.aiSuggestionsEnabled) {
            settingsRepository.setAiSuggestionsEnabled(enabled = true)
        }

        if (!settingsRepository.settings.value.aiSuggestionsEnabled) {
            return
        }

        warmupOnDeviceSuggestionsIfNeeded()

        if (captionsSnapshot.isEmpty()) {
            scheduleOpeningSuggestionIfNeeded()
        } else {
            scheduleSuggestion(captions = captionsSnapshot, debounce = Duration.ZERO, bypassOpeningCache = false)
        }
    }

    fun clearCallIntention() {
        setCallIntention(intention = "", presetId = null, saveAsPreset = false)
    }

    fun startRecording() {
        synchronized(lock) {
            if (_uiState.value.isRecording) return
            val audioOption = settingsRepository.settings.value.audioSourceOption
            val mixLocalMic = audioOption == CallAudioSourceOption.VOICE_DOWNLINK
            val err = recorder.start(mixLocalMic = mixLocalMic)
            if (err != null) {
                _uiState.value = _uiState.value.copy(
                    isRecording = false,
                    recordingError = err,
                )
                return
            }

            _uiState.value = _uiState.value.copy(
                isRecording = true,
                recordingError = null,
            )

            ensureShizukuCaptureRunning(audioOption.audioSource)
        }
    }

    fun stopRecording() {
        synchronized(lock) {
            if (!_uiState.value.isRecording) return
            recorder.stop()?.let { savedPath ->
                completedRecordingPath = savedPath
            }
            _uiState.value = _uiState.value.copy(isRecording = false)
            stopShizukuIfIdleLocked()
        }
    }

    fun setAiSuggestionsEnabled(enabled: Boolean) {
        settingsRepository.setAiSuggestionsEnabled(enabled)
        if (!enabled) {
            synchronized(lock) {
                suggestionGenerationSeq++
                suggestionJob?.cancel()
                suggestionJob = null
                lastOpeningKey = null
                _uiState.value = _uiState.value.copy(
                    isSuggesting = false,
                    suggestionError = null,
                )
            }
        } else {
            warmupOnDeviceSuggestionsIfNeeded()
            val hasCaptions = synchronized(lock) { _uiState.value.captions.isNotEmpty() }
            if (hasCaptions) {
                requestSuggestionNow()
            } else {
                scheduleOpeningSuggestionIfNeeded()
            }
        }
    }

    fun requestSuggestionNow() {
        val snapshotCaptions = synchronized(lock) {
            val caps = _uiState.value.captions
            caps.lastOrNull()?.let { lastAutoSuggestedKey = captionKey(it) }
            if (caps.isEmpty()) {
                lastOpeningKey = currentOpeningKeyLocked()
            }
            caps
        }
        if (!settingsRepository.settings.value.aiSuggestionsEnabled) {
            settingsRepository.setAiSuggestionsEnabled(enabled = true)
        }
        scheduleSuggestion(
            captions = snapshotCaptions,
            debounce = Duration.ZERO,
            bypassOpeningCache = snapshotCaptions.isEmpty(),
        )
    }

    fun finishCallAndSnapshot(): CallSessionSnapshot {
        synchronized(lock) {
            callSessionId++
            suggestionGenerationSeq++
            suggestionJob?.cancel()
            suggestionJob = null
            localTtsAudioPlayer?.stopSpeaking()
            activeClient?.disconnect()
            activeClient = null
            val savedPath = if (_uiState.value.isRecording) {
                recorder.stop() ?: completedRecordingPath
            } else {
                completedRecordingPath
            }
            completedRecordingPath = null
            lastAutoSuggestedKey = null
            lastOpeningKey = null
            spokenTtsSegmentIds.clear()
            shizukuCaptureActive = false
            silentCaptureMs = 0L
            hasReceivedAudioSignal = false
            triedVoiceCallFallback = false
            shizukuAudioBridge?.stopCapture()
            onDeviceTranslationManager.releaseCallWarmup()
            gemma4AudioModelManager?.scheduleIdleRelease()
            parakeetModelManager?.scheduleIdleRelease()

            val captionsSnapshot = _uiState.value.captions
            val intentionSnapshot = _uiState.value.activeIntention.trim().takeIf { it.isNotEmpty() }
            _uiState.value = TranslationUiState()
            return CallSessionSnapshot(
                captions = captionsSnapshot,
                recordingPath = savedPath,
                intention = intentionSnapshot,
            )
        }
    }

    @Suppress("DeferredResultUnused")
    private fun warmupOnDeviceSuggestionsIfNeeded() {
        with(settingsRepository.settings.value) {
            if (!aiSuggestionsEnabled) return
            val mgr = gemma4AudioModelManager
            if ((aiSuggestionEngine == AiSuggestionEngine.GEMMA4) && (mgr?.isModelAvailableOnDisk() == true)) {
                mgr.cancelIdleRelease()
                mgr.ensureInitializedAsync(preferGpu = true)
                return
            }
            onDeviceSuggestionClient.setPreferFastNpu(aiSuggestionEngine == AiSuggestionEngine.NANO_FAST)
            with(_uiState.value) {
                onDeviceSuggestionClient.warmupAsync(
                    userNotepad = resolveEffectiveNotepad(),
                    language = aiSuggestionLanguage,
                    tone = aiSuggestionTone,
                    callIntention = activeIntention,
                    callDirection = callDirection,
                )
            }
        }
    }

    internal fun resolveTranslationContextNote(
        settings: com.callator.data.AppSettings = settingsRepository.settings.value,
    ): String {
        val useContext = (settings.translationEngine == LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO) ||
            settings.useAiNotesForTranslation
        if (!useContext) return ""
        val raw = aiContextRepository.getActiveContextText().trim()
        return if (AiContextRepository.hasPopulatedContent(raw)) raw else ""
    }

    internal fun resolveEffectiveNotepad(): String {
        val raw = aiContextRepository.getActiveContextText()
        return if (AiContextRepository.hasPopulatedContent(raw)) {
            raw
        } else {
            GENERAL_CONVERSATION_FALLBACK_NOTE
        }
    }

    private fun ensureShizukuCaptureRunning(audioSource: Int) {
        val bridge = shizukuAudioBridge ?: return
        synchronized(lock) {
            if (shizukuCaptureActive) return
            shizukuCaptureActive = true
            activeCaptureAudioSource = audioSource
        }

        startShizukuBridgeCapture(bridge, audioSource)
    }

    private fun startShizukuBridgeCapture(bridge: ShizukuAudioBridge, audioSource: Int) {
        bridge.startCapture(
            audioSource = audioSource,
            onPcmChunk = { chunk ->
                inspectIncomingAudioChunk(chunk)
                val (isTranslating, isRecording, phase) = _uiState.value
                if (isTranslating && (phase == ConnectionPhase.READY)) {
                    activeClient?.sendPcm16kChunk(chunk)
                }
                if (isRecording) {
                    recorder.writeShizukuPcmChunk(chunk)
                }
            },
        ) { error ->
            synchronized(lock) {
                shizukuCaptureActive = false
                val wasRecording = _uiState.value.isRecording
                if (wasRecording) {
                    recorder.stop()?.let { path -> completedRecordingPath = path }
                }
                activeClient?.disconnect()
                activeClient = null
                _uiState.value = _uiState.value.copy(
                    isTranslating = false,
                    isRecording = false,
                    phase = ConnectionPhase.ERROR,
                    statusNote = null,
                    errorMessage = error,
                    audioWarning = null,
                    recordingError = if (wasRecording) error else _uiState.value.recordingError,
                )
            }
        }
    }

    internal fun setTranslationReadyForTest() {
        synchronized(lock) {
            silentCaptureMs = 0L
            hasReceivedAudioSignal = false
            triedVoiceCallFallback = false
            _uiState.value = _uiState.value.copy(
                isTranslating = true,
                phase = ConnectionPhase.READY,
                audioWarning = null,
            )
        }
    }

    internal fun inspectIncomingAudioChunk(
        chunk: ByteArray,
        audioModeOverride: Int? = null,
    ) {
        val bytesPerSecond = CallRecorder.SAMPLE_RATE_HZ * 2
        val chunkDurationMs = (chunk.size * 1000L) / bytesPerSecond
        if (chunkDurationMs <= 0L) return

        val (peakAbs, _) = PcmAudioUtils.computePcm16Stats(chunk)
        var switchSourceToVoiceCall = false

        synchronized(lock) {
            if (peakAbs > SILENT_PEAK_THRESHOLD) {
                if (!hasReceivedAudioSignal || (_uiState.value.audioWarning != null) || (silentCaptureMs > 0L)) {
                    hasReceivedAudioSignal = true
                    silentCaptureMs = 0L
                    if (_uiState.value.audioWarning != null) {
                        _uiState.value = _uiState.value.copy(audioWarning = null)
                    }
                }
                return
            }

            val state = _uiState.value
            if (!state.isTranslating || (state.phase != ConnectionPhase.READY) || hasReceivedAudioSignal) {
                return
            }

            silentCaptureMs += chunkDurationMs
            if (silentCaptureMs < SILENT_AUDIO_ALERT_MS) return

            val mode = audioModeOverride ?: runCatching { audioManager?.mode }.getOrNull()
            val isVoipMode = mode == AudioManager.MODE_IN_COMMUNICATION
            val canAutoFallbackToVoiceCall = !isVoipMode &&
                !triedVoiceCallFallback &&
                (activeCaptureAudioSource == CallAudioSourceOption.VOICE_DOWNLINK.audioSource) &&
                (shizukuAudioBridge != null)

            if (canAutoFallbackToVoiceCall) {
                triedVoiceCallFallback = true
                silentCaptureMs = 0L
                activeCaptureAudioSource = MediaRecorder.AudioSource.VOICE_CALL
                switchSourceToVoiceCall = true
                _uiState.value = state.copy(
                    audioWarning = "VOICE_DOWNLINK captured silence; switched to VOICE_CALL fallback.",
                )
            } else if (state.audioWarning == null) {
                val warning = if (isVoipMode) {
                    "No caller audio detected — this call is using Wi-Fi Calling / VoIP (voip_rx), which bypasses telephony downlink capture. Disable Wi-Fi Calling for cellular captions."
                } else {
                    "No caller audio detected from VOICE_DOWNLINK. Try switching to VOICE_CALL below or in Settings."
                }
                Log.w(TAG, "Silent capture for ${silentCaptureMs}ms (mode=$mode source=$activeCaptureAudioSource)")
                _uiState.value = state.copy(audioWarning = warning)
            }
        }

        if (switchSourceToVoiceCall) {
            Log.i(TAG, "Auto-switching Shizuku capture from VOICE_DOWNLINK to VOICE_CALL")
            suggestionScope.launch {
                val bridge = shizukuAudioBridge ?: return@launch
                val activeSource = synchronized(lock) {
                    if (!shizukuCaptureActive) return@launch
                    activeCaptureAudioSource
                }
                startShizukuBridgeCapture(bridge, activeSource)
            }
        }
    }

    private fun stopShizukuIfIdleLocked() {
        val (isTranslating, isRecording) = _uiState.value
        if (!isTranslating && !isRecording && shizukuCaptureActive) {
            shizukuCaptureActive = false
            silentCaptureMs = 0L
            hasReceivedAudioSignal = false
            triedVoiceCallFallback = false
            shizukuAudioBridge?.stopCapture()
            onDeviceTranslationManager.releaseCallWarmup()
            gemma4AudioModelManager?.scheduleIdleRelease()
            parakeetModelManager?.scheduleIdleRelease()
        }
    }

    private fun appendOriginalTranscript(text: String) {
        synchronized(lock) {
            val current = _uiState.value.captions.toMutableList()
            val last = current.lastOrNull()
            if ((last != null) && !last.isFinal) {
                current[current.lastIndex] = last.copy(
                    originalSpeech = last.originalSpeech + text,
                )
            } else {
                current.add(
                    CaptionEntry(
                        translatedEnglish = "",
                        originalSpeech = text,
                        isFinal = false,
                    ),
                )
            }
            _uiState.value = _uiState.value.copy(captions = current)
        }
    }

    private fun replacePendingOriginalTranscript(text: String) {
        synchronized(lock) {
            val current = _uiState.value.captions.toMutableList()
            val last = current.lastOrNull()
            if ((last != null) && !last.isFinal) {
                current[current.lastIndex] = last.copy(originalSpeech = text)
            } else {
                current.add(
                    CaptionEntry(
                        translatedEnglish = "",
                        originalSpeech = text,
                        isFinal = false,
                    ),
                )
            }
            _uiState.value = _uiState.value.copy(captions = current)
        }
    }

    private fun appendEnglishTranslation(text: String, isTurnComplete: Boolean) {
        var captionsToSuggest: List<CaptionEntry>? = null
        var isQuestion = false

        synchronized(lock) {
            val current = _uiState.value.captions.toMutableList()
            val last = current.lastOrNull()
            if ((last != null) && !last.isFinal) {
                val combinedTranslation = last.translatedEnglish + text
                if (isTurnComplete && combinedTranslation.isBlank() && last.originalSpeech.isBlank()) {
                    current.removeAt(current.lastIndex)
                } else {
                    current[current.lastIndex] = last.copy(
                        translatedEnglish = combinedTranslation,
                        isFinal = isTurnComplete,
                    )
                }
            } else if (text.isNotEmpty()) {
                current.add(
                    CaptionEntry(
                        translatedEnglish = text,
                        isFinal = isTurnComplete,
                    ),
                )
            }
            _uiState.value = _uiState.value.copy(captions = current)

            val latestCaption = current.lastOrNull()
            val turnKey = latestCaption?.let(::captionKey)
            if (isTurnComplete && (latestCaption != null)) {
                if (latestCaption.translatedEnglish.isNotBlank()) {
                    localTtsAudioPlayer?.speakEnglish(latestCaption.translatedEnglish)
                }
                if ((turnKey != lastAutoSuggestedKey) && shouldAutoTrigger(latestCaption)) {
                    lastAutoSuggestedKey = turnKey
                    captionsToSuggest = current
                    isQuestion = ReplyPromptSupport.isLikelyQuestion(
                        TranscriptTurnInput(
                            originalSpeech = latestCaption.originalSpeech,
                            translatedEnglish = latestCaption.translatedEnglish,
                        ),
                    )
                }
            }
        }

        captionsToSuggest?.let { snapshot ->
            scheduleSuggestion(
                captions = snapshot,
                debounce = if (isQuestion) QUESTION_COALESCE else AUTO_SUGGEST_COALESCE,
            )
        }
    }

    internal fun upsertCaptionSegment(
        segmentId: String,
        originalSpeech: String? = null,
        translatedEnglish: String? = null,
        isTurnComplete: Boolean = false,
        deferTts: Boolean = false,
    ) {
        var captionsToSuggest: List<CaptionEntry>? = null
        var isQuestion = false
        var ttsTextToSpeak: String? = null

        synchronized(lock) {
            val existingBefore = _uiState.value.captions.firstOrNull { (id) -> id == segmentId }
            val wasAlreadyFinal = existingBefore?.isFinal == true

            val current = reduceCaptionSegmentUpdate(
                existingCaptions = _uiState.value.captions,
                segmentId = segmentId,
                originalSpeech = originalSpeech,
                translatedEnglish = translatedEnglish,
                isTurnComplete = isTurnComplete,
            )
            _uiState.value = _uiState.value.copy(captions = current)

            val updatedEntry = current.firstOrNull { (id) -> id == segmentId }
            val turnKey = updatedEntry?.let(::captionKey)
            if (isTurnComplete && (updatedEntry != null)) {
                if (!deferTts &&
                    updatedEntry.translatedEnglish.isNotBlank() &&
                    spokenTtsSegmentIds.add(segmentId)
                ) {
                    ttsTextToSpeak = updatedEntry.translatedEnglish
                }
                if (!wasAlreadyFinal && (turnKey != lastAutoSuggestedKey) && shouldAutoTrigger(updatedEntry)) {
                    lastAutoSuggestedKey = turnKey
                    captionsToSuggest = current
                    isQuestion = ReplyPromptSupport.isLikelyQuestion(
                        TranscriptTurnInput(
                            originalSpeech = updatedEntry.originalSpeech,
                            translatedEnglish = updatedEntry.translatedEnglish,
                        ),
                    )
                }
            }
        }

        ttsTextToSpeak?.let { text ->
            localTtsAudioPlayer?.speakEnglish(text)
        }

        captionsToSuggest?.let { snapshot ->
            scheduleSuggestion(
                captions = snapshot,
                debounce = if (isQuestion) QUESTION_COALESCE else AUTO_SUGGEST_COALESCE,
            )
        }
    }

    private fun captionKey(entry: CaptionEntry): String =
        "${entry.id}|${entry.translatedEnglish.trim()}|${entry.originalSpeech.trim()}"

    private fun shouldAutoTrigger(latest: CaptionEntry?): Boolean {
        if (latest == null) return false
        if (!settingsRepository.settings.value.aiSuggestionsEnabled) return false
        val combined = "${latest.translatedEnglish} ${latest.originalSpeech}".trim()
        if (combined.contains("?")) return true
        val enWords = latest.translatedEnglish.trim().split(WHITESPACE_REGEX).count { it.isNotBlank() }
        val itWords = latest.originalSpeech.trim().split(WHITESPACE_REGEX).count { it.isNotBlank() }
        return maxOf(enWords, itWords) >= MIN_AUTO_SUGGEST_WORDS
    }

    private fun currentOpeningKeyLocked(): String = with(settingsRepository.settings.value) {
        val profileId = aiContextRepository.state.value.activeProfileId
        val notesHash = aiContextRepository.getActiveContextText().hashCode()
        val intention = _uiState.value.activeIntention.trim()
        val direction = _uiState.value.callDirection
        "$profileId|$notesHash|$intention|${direction.name}|${aiSuggestionLanguage.name}|${aiSuggestionTone.name}"
    }

    private fun scheduleOpeningSuggestionIfNeeded() {
        val captionsSnapshot: List<CaptionEntry>
        synchronized(lock) {
            captionsSnapshot = _uiState.value.captions
            if (!settingsRepository.settings.value.aiSuggestionsEnabled || captionsSnapshot.isNotEmpty()) {
                return
            }
            val key = currentOpeningKeyLocked()
            if ((lastOpeningKey == key) && (_uiState.value.isSuggesting || _uiState.value.suggestions.isNotEmpty())) {
                return
            }
            lastOpeningKey = key
        }
        scheduleSuggestion(
            captions = captionsSnapshot,
            debounce = Duration.ZERO,
            bypassOpeningCache = false,
        )
    }

    private fun scheduleSuggestion(
        captions: List<CaptionEntry>,
        debounce: Duration,
        bypassOpeningCache: Boolean = false,
    ) {
        val requestSeq: Long
        val sessionSnapshot: Long
        synchronized(lock) {
            if (!settingsRepository.settings.value.aiSuggestionsEnabled) return
            suggestionJob?.cancel()
            suggestionGenerationSeq++
            requestSeq = suggestionGenerationSeq
            sessionSnapshot = callSessionId
            _uiState.value = _uiState.value.copy(
                isSuggesting = true,
                suggestionError = null,
            )
        }

        val job = suggestionScope.launch {
            try {
                if (debounce > Duration.ZERO) {
                    delay(debounce)
                }
                val stillValid = synchronized(lock) {
                    (sessionSnapshot == callSessionId) &&
                        (requestSeq == suggestionGenerationSeq) &&
                        settingsRepository.settings.value.aiSuggestionsEnabled
                }
                if (!stillValid) return@launch

                executeSuggestionInference(
                    captions = captions,
                    sessionSnapshot = sessionSnapshot,
                    requestSeq = requestSeq,
                    bypassOpeningCache = bypassOpeningCache,
                )
            } catch (_: CancellationException) {
                synchronized(lock) {
                    if (requestSeq == suggestionGenerationSeq) {
                        _uiState.value = _uiState.value.copy(isSuggesting = false)
                    }
                }
            }
        }

        synchronized(lock) {
            if (requestSeq == suggestionGenerationSeq) {
                suggestionJob = job
            } else {
                job.cancel()
            }
        }
    }

    private suspend fun executeSuggestionInference(
        captions: List<CaptionEntry>,
        sessionSnapshot: Long,
        requestSeq: Long,
        bypassOpeningCache: Boolean = false,
    ) {
        val (engine, language, tone) = with(settingsRepository.settings.value) {
            Triple(aiSuggestionEngine, aiSuggestionLanguage, aiSuggestionTone)
        }
        onDeviceSuggestionClient.setPreferFastNpu(engine == AiSuggestionEngine.NANO_FAST)
        val notepad = resolveEffectiveNotepad()
        val activeIntention = synchronized(lock) { _uiState.value.activeIntention }
        val activeDirection = synchronized(lock) { _uiState.value.callDirection }
        val isOpeningTurn = captions.isEmpty()

        val turns = if (isOpeningTurn) {
            listOf(
                TranscriptTurnInput(
                    originalSpeech = "",
                    translatedEnglish = "(Call just connected; other speaker has not spoken yet.)",
                ),
            )
        } else {
            captions.map { (_, translatedEnglish, originalSpeech) ->
                TranscriptTurnInput(
                    originalSpeech = originalSpeech,
                    translatedEnglish = translatedEnglish,
                )
            }
        }
        val latest = turns.last()
        val recent = if (turns.size > 1) turns.dropLast(1) else emptyList()
        val groupId = "sug-$requestSeq"
        val triggerPrompt = if (isOpeningTurn) {
            if (activeIntention.isNotBlank()) {
                val presetTitle = synchronized(lock) { _uiState.value.activeIntentionId }
                    ?.let { id -> callIntentionRepository?.state?.value?.presets?.firstOrNull { (presetId) -> presetId == id }?.title }
                val label = presetTitle?.takeIf { it.isNotBlank() } ?: activeIntention.take(60)
                "Opening · $label"
            } else {
                val activeProfileTitle = aiContextRepository.getActiveProfileTitle().trim()
                val hasCustomNotes = AiContextRepository.hasPopulatedContent(aiContextRepository.getActiveContextText())
                if (hasCustomNotes && activeProfileTitle.isNotBlank()) {
                    "Call opening · $activeProfileTitle"
                } else {
                    "Call opening"
                }
            }
        } else {
            captions.last().let { (_, translatedEnglish, originalSpeech) ->
                translatedEnglish.ifBlank { originalSpeech }
            }.trim().ifBlank { "Caller turn" }
        }

        val emitPartial: (List<ReplySuggestion>, String) -> Unit = { partial, source ->
            synchronized(lock) {
                if ((sessionSnapshot == callSessionId) &&
                    (requestSeq == suggestionGenerationSeq) &&
                    settingsRepository.settings.value.aiSuggestionsEnabled
                ) {
                    _uiState.value = _uiState.value.copy(
                        suggestions = partial,
                        suggestionHistory = upsertSuggestionHistory(
                            existing = _uiState.value.suggestionHistory,
                            groupId = groupId,
                            triggerPrompt = triggerPrompt,
                            suggestions = partial,
                        ),
                        suggestionError = null,
                        suggestionSource = source,
                    )
                }
            }
        }

        val gemma4Ready = (engine == AiSuggestionEngine.GEMMA4) &&
            (gemma4AudioModelManager?.isModelAvailableOnDisk() == true) &&
            (gemma4ReplySuggestionClient != null)

        var sourceLabel = when (engine) {
            AiSuggestionEngine.NANO_FAST -> "Nano Fast"
            AiSuggestionEngine.NANO_FULL -> "Nano Full"
            AiSuggestionEngine.GEMMA4 -> if (gemma4Ready) "Gemma 4 E2B" else "Nano Fast (Gemma 4 fallback)"
        }

        val result = if (gemma4Ready) {
            gemma4AudioModelManager.cancelIdleRelease()
            val gemmaResult = gemma4ReplySuggestionClient.generateSuggestions(
                userNotepad = notepad,
                recentTurns = recent,
                latestTurn = latest,
                language = language,
                tone = tone,
                callIntention = activeIntention,
                callDirection = activeDirection,
                isOpeningTurn = isOpeningTurn,
                bypassOpeningCache = bypassOpeningCache,
            ) { partial -> emitPartial(partial, sourceLabel) }
            if (gemmaResult is SuggestionResult.Error) {
                sourceLabel = "Nano Fast (Gemma 4 fallback)"
                onDeviceSuggestionClient.setPreferFastNpu(enabled = true)
                onDeviceSuggestionClient.generateSuggestions(
                    userNotepad = notepad,
                    recentTurns = recent,
                    latestTurn = latest,
                    language = language,
                    tone = tone,
                    callIntention = activeIntention,
                    callDirection = activeDirection,
                    isOpeningTurn = isOpeningTurn,
                    bypassOpeningCache = bypassOpeningCache,
                ) { partial -> emitPartial(partial, sourceLabel) }
            } else {
                gemmaResult
            }
        } else {
            onDeviceSuggestionClient.generateSuggestions(
                userNotepad = notepad,
                recentTurns = recent,
                latestTurn = latest,
                language = language,
                tone = tone,
                callIntention = activeIntention,
                callDirection = activeDirection,
                isOpeningTurn = isOpeningTurn,
                bypassOpeningCache = bypassOpeningCache,
            ) { partial -> emitPartial(partial, sourceLabel) }
        }

        synchronized(lock) {
            if ((sessionSnapshot != callSessionId) ||
                (requestSeq != suggestionGenerationSeq) ||
                !settingsRepository.settings.value.aiSuggestionsEnabled
            ) {
                return
            }
            when (result) {
                is SuggestionResult.Success -> {
                    _uiState.value = _uiState.value.copy(
                        isSuggesting = false,
                        suggestions = result.suggestions,
                        suggestionHistory = upsertSuggestionHistory(
                            existing = _uiState.value.suggestionHistory,
                            groupId = groupId,
                            triggerPrompt = triggerPrompt,
                            suggestions = result.suggestions,
                        ),
                        suggestionError = null,
                        suggestionSource = sourceLabel,
                    )
                }

                is SuggestionResult.Error -> {
                    _uiState.value = _uiState.value.copy(
                        isSuggesting = false,
                        suggestionError = result.message,
                        suggestionSource = sourceLabel,
                    )
                }

                SuggestionResult.Cancelled -> {
                    _uiState.value = _uiState.value.copy(isSuggesting = false)
                }
            }
        }
    }

    internal companion object {
        const val TAG = "CallTransCtrl"
        const val SILENT_PEAK_THRESHOLD = 12
        const val SILENT_AUDIO_ALERT_MS = 2_600L
        const val MIN_AUTO_SUGGEST_WORDS = 2
        val AUTO_SUGGEST_COALESCE = 250.milliseconds
        val QUESTION_COALESCE = 60.milliseconds
        val CONTEXT_WARMUP_DEBOUNCE = 350.milliseconds
        val WHITESPACE_REGEX = Regex("\\s+")
        const val GENERAL_CONVERSATION_FALLBACK_NOTE =
            "No custom personal details provided yet. Suggest polite, concise, natural spoken replies without inventing personal facts."

        internal fun upsertSuggestionHistory(
            existing: List<SuggestionTurnGroup>,
            groupId: String,
            triggerPrompt: String,
            suggestions: List<ReplySuggestion>,
        ): List<SuggestionTurnGroup> {
            val updated = existing.toMutableList()
            val idx = updated.indexOfLast { (id) -> id == groupId }
            if (idx >= 0) {
                updated[idx] = updated[idx].copy(
                    triggerPrompt = triggerPrompt,
                    suggestions = suggestions,
                )
            } else {
                val last = updated.lastOrNull()
                if ((last != null) && (last.triggerPrompt == triggerPrompt)) {
                    updated[updated.lastIndex] = last.copy(
                        id = groupId,
                        suggestions = suggestions,
                    )
                } else {
                    updated.add(
                        SuggestionTurnGroup(
                            id = groupId,
                            triggerPrompt = triggerPrompt,
                            suggestions = suggestions,
                        ),
                    )
                }
            }
            return updated
        }

        internal fun reduceCaptionSegmentUpdate(
            existingCaptions: List<CaptionEntry>,
            segmentId: String,
            originalSpeech: String? = null,
            translatedEnglish: String? = null,
            isTurnComplete: Boolean = false,
        ): List<CaptionEntry> {
            val current = existingCaptions.toMutableList()
            val idx = current.indexOfLast { (id) -> id == segmentId }
            if (idx >= 0) {
                val existing = current[idx]
                val nextOriginal = originalSpeech ?: existing.originalSpeech
                val nextTranslation = translatedEnglish ?: existing.translatedEnglish
                val nextFinal = existing.isFinal || isTurnComplete
                if (nextFinal && nextOriginal.isBlank() && nextTranslation.isBlank()) {
                    current.removeAt(idx)
                } else {
                    current[idx] = existing.copy(
                        originalSpeech = nextOriginal,
                        translatedEnglish = nextTranslation,
                        isFinal = nextFinal,
                    )
                }
            } else {
                val nextOriginal = originalSpeech.orEmpty()
                val nextTranslation = translatedEnglish.orEmpty()
                if (nextOriginal.isNotBlank() || nextTranslation.isNotBlank()) {
                    current.add(
                        CaptionEntry(
                            id = segmentId,
                            originalSpeech = nextOriginal,
                            translatedEnglish = nextTranslation,
                            isFinal = isTurnComplete,
                        ),
                    )
                }
            }
            return current
        }
    }
}
