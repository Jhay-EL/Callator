package com.callator.service

import android.content.Context
import com.callator.audio.CallRecorder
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
import com.callator.network.LiveCallTranslator
import com.callator.network.LocalTtsAudioPlayer
import com.callator.network.OnDeviceReplySuggestionClient
import com.callator.network.OnDeviceTranslationManager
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

data class CaptionEntry(
    val id: String = UUID.randomUUID().toString(),
    val translatedEnglish: String,
    val originalSpeech: String = "",
    val isFinal: Boolean = false,
    val timestampMillis: Long = System.currentTimeMillis()
)

data class SuggestionTurnGroup(
    val id: String,
    val triggerPrompt: String,
    val suggestions: List<ReplySuggestion>,
    val timestampMillis: Long = System.currentTimeMillis()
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
    val callDirection: CallDirection = CallDirection.INCOMING
)

data class CallSessionSnapshot(
    val captions: List<CaptionEntry>,
    val recordingPath: String?,
    val intention: String? = null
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
        onDeviceSuggestionClient
    ),
    private val localTtsAudioPlayer: LocalTtsAudioPlayer? = null
) {
    private val recorder = CallRecorder(context)
    private val suggestionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var activeClient: LiveCallTranslator? = null
    private var suggestionJob: Job? = null
    private var suggestionGenerationSeq: Long = 0L
    private var callSessionId: Long = 0L

    private val _uiState = MutableStateFlow(TranslationUiState())
    val uiState: StateFlow<TranslationUiState> = _uiState.asStateFlow()

    private val lock = Any()
    private var shizukuCaptureActive = false
    private var completedRecordingPath: String? = null
    private var lastAutoSuggestedKey: String? = null
    private var lastOpeningKey: String? = null

    init {
        suggestionScope.launch {
            aiContextRepository.state.drop(1).collect {
                if (settingsRepository.settings.value.aiSuggestionsEnabled) {
                    delay(CONTEXT_WARMUP_DEBOUNCE_MS)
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
            _uiState.value = TranslationUiState(callDirection = direction)
        }
        onDeviceTranslationManager.warmupAsync()
        shizukuAudioBridge?.prewarmService()
        warmupOnDeviceSuggestionsIfNeeded()
        scheduleOpeningSuggestionIfNeeded(debounceMs = 0L)
    }

    fun onCallActivated(direction: CallDirection = _uiState.value.callDirection) {
        synchronized(lock) {
            if (_uiState.value.callDirection != direction) {
                lastOpeningKey = null
                _uiState.value = _uiState.value.copy(callDirection = direction)
            }
        }
        onDeviceTranslationManager.warmupAsync()
        shizukuAudioBridge?.prewarmService()
        warmupOnDeviceSuggestionsIfNeeded()
        scheduleOpeningSuggestionIfNeeded(debounceMs = 0L)
    }

    fun startTranslation() {
        synchronized(lock) {
            if (_uiState.value.isTranslating) return

            val settingsSnapshot = settingsRepository.settings.value
            val audioOption = settingsSnapshot.audioSourceOption
            val translationEngine = settingsSnapshot.translationEngine
            val preferNanoContext = translationEngine == LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO
            val contextNote = resolveTranslationContextNote(settingsSnapshot)
            onDeviceTranslationManager.warmupAsync()
            warmupOnDeviceSuggestionsIfNeeded()
            val client: LiveCallTranslator = onDeviceTranslationManager.createLiveTranslator(
                preferNanoContext = preferNanoContext
            )
            localTtsAudioPlayer?.setEnabled(settingsSnapshot.localTtsPlaybackEnabled)
            activeClient?.disconnect()
            activeClient = client

            _uiState.value = _uiState.value.copy(
                isTranslating = true,
                phase = ConnectionPhase.CONNECTING,
                statusNote = "Preparing ${translationEngine.shortLabel} (${audioOption.label})...",
                errorMessage = null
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
                                    statusNote = "Connecting to ${translationEngine.shortLabel}...",
                                    errorMessage = null
                                )
                            }

                            ConnectionPhase.READY -> {
                                _uiState.value = _uiState.value.copy(
                                    phase = ConnectionPhase.READY,
                                    statusNote = "${translationEngine.shortLabel} listening (${audioOption.name})...",
                                    errorMessage = null
                                )
                                ensureShizukuCaptureRunning(audioOption.audioSource)
                            }

                            ConnectionPhase.DISCONNECTED -> {
                                synchronized(lock) {
                                    _uiState.value = _uiState.value.copy(
                                        isTranslating = false,
                                        phase = ConnectionPhase.DISCONNECTED,
                                        statusNote = null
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
                                        errorMessage = errorMessage ?: "Translation connection error"
                                    )
                                    stopShizukuIfIdleLocked()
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
                        isTurnComplete: Boolean
                    ) {
                        upsertCaptionSegment(
                            segmentId = segmentId,
                            originalSpeech = originalSpeech,
                            translatedEnglish = translatedEnglish,
                            isTurnComplete = isTurnComplete
                        )
                    }
                }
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
                isSuggesting = false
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
                scheduleOpeningSuggestionIfNeeded(debounceMs = 0L)
            }
        }
    }

    fun setCallIntention(
        intention: String,
        presetId: String? = null,
        saveAsPreset: Boolean = false
    ) {
        val cleanIntention = intention.trim().take(ReplyPromptSupport.MAX_INTENTION_CHARS)
        val resolvedPresetId = if (saveAsPreset && cleanIntention.isNotEmpty() && presetId == null) {
            val shortTitle = cleanIntention.lineSequence().firstOrNull().orEmpty().trim().take(36)
            callIntentionRepository?.createIntention(
                title = shortTitle.ifEmpty { "Call Intention" },
                intentionText = cleanIntention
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
                suggestionError = null
            )
        }

        if (cleanIntention.isNotEmpty() && !settingsRepository.settings.value.aiSuggestionsEnabled) {
            settingsRepository.setAiSuggestionsEnabled(true)
            warmupOnDeviceSuggestionsIfNeeded()
        }

        if (!settingsRepository.settings.value.aiSuggestionsEnabled) {
            return
        }

        if (captionsSnapshot.isEmpty()) {
            scheduleOpeningSuggestionIfNeeded(debounceMs = 0L)
        } else {
            scheduleSuggestion(captions = captionsSnapshot, debounceMs = 0L, bypassOpeningCache = false)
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
                    recordingError = err
                )
                return
            }

            _uiState.value = _uiState.value.copy(
                isRecording = true,
                recordingError = null
            )

            ensureShizukuCaptureRunning(audioOption.audioSource)
        }
    }

    fun stopRecording() {
        synchronized(lock) {
            if (!_uiState.value.isRecording) return
            val savedPath = recorder.stop()
            if (savedPath != null) {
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
                    suggestionError = null
                )
            }
        } else {
            warmupOnDeviceSuggestionsIfNeeded()
            val hasCaptions = synchronized(lock) { _uiState.value.captions.isNotEmpty() }
            if (hasCaptions) {
                requestSuggestionNow()
            } else {
                scheduleOpeningSuggestionIfNeeded(debounceMs = 0L)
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
            settingsRepository.setAiSuggestionsEnabled(true)
        }
        scheduleSuggestion(
            captions = snapshotCaptions,
            debounceMs = 0L,
            bypassOpeningCache = snapshotCaptions.isEmpty()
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
            shizukuCaptureActive = false
            shizukuAudioBridge?.stopCapture()

            val captionsSnapshot = _uiState.value.captions
            val intentionSnapshot = _uiState.value.activeIntention.trim().takeIf { it.isNotEmpty() }
            _uiState.value = TranslationUiState()
            return CallSessionSnapshot(
                captions = captionsSnapshot,
                recordingPath = savedPath,
                intention = intentionSnapshot
            )
        }
    }

    private fun warmupOnDeviceSuggestionsIfNeeded() {
        val settings = settingsRepository.settings.value
        if (settings.aiSuggestionsEnabled) {
            onDeviceSuggestionClient.setPreferFastNpu(settings.aiSuggestionEngine == AiSuggestionEngine.NANO_FAST)
            onDeviceSuggestionClient.warmupAsync(
                userNotepad = resolveEffectiveNotepad(),
                language = settings.aiSuggestionLanguage,
                tone = settings.aiSuggestionTone
            )
        }
    }

    internal fun resolveTranslationContextNote(
        settings: com.callator.data.AppSettings = settingsRepository.settings.value
    ): String {
        val useContext = settings.translationEngine == LiveTranslationEngine.ON_DEVICE_CONTEXT_NANO ||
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
        }

        bridge.startCapture(
            audioSource = audioSource,
            onPcmChunk = { chunk ->
                val state = _uiState.value
                if (state.isTranslating && state.phase == ConnectionPhase.READY) {
                    activeClient?.sendPcm16kChunk(chunk)
                }
                if (state.isRecording) {
                    recorder.writeShizukuPcmChunk(chunk)
                }
            },
            onError = { error ->
                synchronized(lock) {
                    shizukuCaptureActive = false
                    val wasRecording = _uiState.value.isRecording
                    if (wasRecording) {
                        val path = recorder.stop()
                        if (path != null) completedRecordingPath = path
                    }
                    activeClient?.disconnect()
                    activeClient = null
                    _uiState.value = _uiState.value.copy(
                        isTranslating = false,
                        isRecording = false,
                        phase = ConnectionPhase.ERROR,
                        statusNote = null,
                        errorMessage = error,
                        recordingError = if (wasRecording) error else _uiState.value.recordingError
                    )
                }
            }
        )
    }

    private fun stopShizukuIfIdleLocked() {
        val state = _uiState.value
        if (!state.isTranslating && !state.isRecording && shizukuCaptureActive) {
            shizukuCaptureActive = false
            shizukuAudioBridge?.stopCapture()
        }
    }

    private fun appendOriginalTranscript(text: String) {
        synchronized(lock) {
            val current = _uiState.value.captions.toMutableList()
            val last = current.lastOrNull()
            if (last != null && !last.isFinal) {
                current[current.lastIndex] = last.copy(
                    originalSpeech = last.originalSpeech + text
                )
            } else {
                current.add(
                    CaptionEntry(
                        translatedEnglish = "",
                        originalSpeech = text,
                        isFinal = false
                    )
                )
            }
            _uiState.value = _uiState.value.copy(captions = current)
        }
    }

    private fun replacePendingOriginalTranscript(text: String) {
        synchronized(lock) {
            val current = _uiState.value.captions.toMutableList()
            val last = current.lastOrNull()
            if (last != null && !last.isFinal) {
                current[current.lastIndex] = last.copy(originalSpeech = text)
            } else {
                current.add(
                    CaptionEntry(
                        translatedEnglish = "",
                        originalSpeech = text,
                        isFinal = false
                    )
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
            if (last != null && !last.isFinal) {
                val combinedTranslation = last.translatedEnglish + text
                if (isTurnComplete && combinedTranslation.isBlank() && last.originalSpeech.isBlank()) {
                    current.removeAt(current.lastIndex)
                } else {
                    current[current.lastIndex] = last.copy(
                        translatedEnglish = combinedTranslation,
                        isFinal = isTurnComplete
                    )
                }
            } else if (text.isNotEmpty()) {
                current.add(
                    CaptionEntry(
                        translatedEnglish = text,
                        isFinal = isTurnComplete
                    )
                )
            }
            _uiState.value = _uiState.value.copy(captions = current)

            val latestCaption = current.lastOrNull()
            val turnKey = latestCaption?.let(::captionKey)
            if (isTurnComplete && latestCaption != null) {
                if (latestCaption.translatedEnglish.isNotBlank()) {
                    localTtsAudioPlayer?.speakEnglish(latestCaption.translatedEnglish)
                }
                if (turnKey != lastAutoSuggestedKey && shouldAutoTrigger(latestCaption)) {
                    lastAutoSuggestedKey = turnKey
                    captionsToSuggest = current
                    isQuestion = latestCaption.translatedEnglish.contains("?") ||
                        latestCaption.originalSpeech.contains("?")
                }
            }
        }

        captionsToSuggest?.let { snapshot ->
            scheduleSuggestion(
                captions = snapshot,
                debounceMs = if (isQuestion) QUESTION_COALESCE_MS else AUTO_SUGGEST_COALESCE_MS
            )
        }
    }

    internal fun upsertCaptionSegment(
        segmentId: String,
        originalSpeech: String? = null,
        translatedEnglish: String? = null,
        isTurnComplete: Boolean = false
    ) {
        var captionsToSuggest: List<CaptionEntry>? = null
        var isQuestion = false

        synchronized(lock) {
            val current = reduceCaptionSegmentUpdate(
                existingCaptions = _uiState.value.captions,
                segmentId = segmentId,
                originalSpeech = originalSpeech,
                translatedEnglish = translatedEnglish,
                isTurnComplete = isTurnComplete
            )
            _uiState.value = _uiState.value.copy(captions = current)

            val updatedEntry = current.firstOrNull { it.id == segmentId }
            val turnKey = updatedEntry?.let(::captionKey)
            if (isTurnComplete && updatedEntry != null) {
                if (updatedEntry.translatedEnglish.isNotBlank()) {
                    localTtsAudioPlayer?.speakEnglish(updatedEntry.translatedEnglish)
                }
                if (turnKey != lastAutoSuggestedKey && shouldAutoTrigger(updatedEntry)) {
                    lastAutoSuggestedKey = turnKey
                    captionsToSuggest = current
                    isQuestion = updatedEntry.translatedEnglish.contains("?") ||
                        updatedEntry.originalSpeech.contains("?")
                }
            }
        }

        captionsToSuggest?.let { snapshot ->
            scheduleSuggestion(
                captions = snapshot,
                debounceMs = if (isQuestion) QUESTION_COALESCE_MS else AUTO_SUGGEST_COALESCE_MS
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
        val words = combined.split(WHITESPACE_REGEX).count { it.isNotBlank() }
        return words >= MIN_AUTO_SUGGEST_WORDS
    }

    private fun currentOpeningKeyLocked(): String {
        val settings = settingsRepository.settings.value
        val profileId = aiContextRepository.state.value.activeProfileId
        val intention = _uiState.value.activeIntention.trim()
        val direction = _uiState.value.callDirection
        return "$profileId|$intention|${direction.name}|${settings.aiSuggestionLanguage.name}|${settings.aiSuggestionTone.name}"
    }

    private fun scheduleOpeningSuggestionIfNeeded(debounceMs: Long = 0L) {
        val captionsSnapshot: List<CaptionEntry>
        synchronized(lock) {
            val settings = settingsRepository.settings.value
            captionsSnapshot = _uiState.value.captions
            if (!settings.aiSuggestionsEnabled || captionsSnapshot.isNotEmpty()) {
                return
            }
            val key = currentOpeningKeyLocked()
            if (lastOpeningKey == key && (_uiState.value.isSuggesting || _uiState.value.suggestions.isNotEmpty())) {
                return
            }
            lastOpeningKey = key
        }
        scheduleSuggestion(
            captions = captionsSnapshot,
            debounceMs = debounceMs,
            bypassOpeningCache = false
        )
    }

    private fun scheduleSuggestion(
        captions: List<CaptionEntry>,
        debounceMs: Long,
        bypassOpeningCache: Boolean = false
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
                suggestionError = null
            )
        }

        val job = suggestionScope.launch {
            try {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val stillValid = synchronized(lock) {
                    sessionSnapshot == callSessionId &&
                        requestSeq == suggestionGenerationSeq &&
                        settingsRepository.settings.value.aiSuggestionsEnabled
                }
                if (!stillValid) return@launch

                executeSuggestionInference(
                    captions = captions,
                    sessionSnapshot = sessionSnapshot,
                    requestSeq = requestSeq,
                    bypassOpeningCache = bypassOpeningCache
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
        bypassOpeningCache: Boolean = false
    ) {
        val settingsSnapshot = settingsRepository.settings.value
        val engine = settingsSnapshot.aiSuggestionEngine
        val language = settingsSnapshot.aiSuggestionLanguage
        val tone = settingsSnapshot.aiSuggestionTone
        onDeviceSuggestionClient.setPreferFastNpu(engine == AiSuggestionEngine.NANO_FAST)
        val sourceLabel = if (engine == AiSuggestionEngine.NANO_FAST) "Nano Fast" else "Nano Full"
        val notepad = resolveEffectiveNotepad()
        val activeIntention = synchronized(lock) { _uiState.value.activeIntention }
        val activeDirection = synchronized(lock) { _uiState.value.callDirection }
        val isOpeningTurn = captions.isEmpty()

        val turns = if (isOpeningTurn) {
            listOf(
                TranscriptTurnInput(
                    originalSpeech = "",
                    translatedEnglish = "(Call just connected; caller has not spoken yet.)"
                )
            )
        } else {
            captions.map {
                TranscriptTurnInput(
                    originalSpeech = it.originalSpeech,
                    translatedEnglish = it.translatedEnglish
                )
            }
        }
        val latest = turns.last()
        val recent = if (turns.size > 1) turns.dropLast(1) else emptyList()
        val groupId = "sug-$requestSeq"
        val triggerPrompt = if (isOpeningTurn) {
            if (activeIntention.isNotBlank()) {
                "Opening · ${activeIntention.take(60)}"
            } else {
                "Call opening"
            }
        } else {
            captions.last().let { lastCaption ->
                lastCaption.translatedEnglish.ifBlank { lastCaption.originalSpeech }
            }.trim().ifBlank { "Caller turn" }
        }

        val result = onDeviceSuggestionClient.generateSuggestions(
            userNotepad = notepad,
            recentTurns = recent,
            latestTurn = latest,
            language = language,
            tone = tone,
            callIntention = activeIntention,
            callDirection = activeDirection,
            isOpeningTurn = isOpeningTurn,
            bypassOpeningCache = bypassOpeningCache,
            onPartialSuggestions = { partial ->
                synchronized(lock) {
                    if (sessionSnapshot == callSessionId &&
                        requestSeq == suggestionGenerationSeq &&
                        settingsRepository.settings.value.aiSuggestionsEnabled
                    ) {
                        _uiState.value = _uiState.value.copy(
                            suggestions = partial,
                            suggestionHistory = upsertSuggestionHistory(
                                existing = _uiState.value.suggestionHistory,
                                groupId = groupId,
                                triggerPrompt = triggerPrompt,
                                suggestions = partial
                            ),
                            suggestionError = null,
                            suggestionSource = sourceLabel
                        )
                    }
                }
            }
        )

        synchronized(lock) {
            if (sessionSnapshot != callSessionId ||
                requestSeq != suggestionGenerationSeq ||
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
                            suggestions = result.suggestions
                        ),
                        suggestionError = null,
                        suggestionSource = sourceLabel
                    )
                }

                is SuggestionResult.Error -> {
                    _uiState.value = _uiState.value.copy(
                        isSuggesting = false,
                        suggestionError = result.message,
                        suggestionSource = sourceLabel
                    )
                }

                SuggestionResult.Cancelled -> {
                    _uiState.value = _uiState.value.copy(isSuggesting = false)
                }
            }
        }
    }

    internal companion object {
        const val MIN_AUTO_SUGGEST_WORDS = 2
        const val AUTO_SUGGEST_COALESCE_MS = 250L
        const val QUESTION_COALESCE_MS = 60L
        const val CONTEXT_WARMUP_DEBOUNCE_MS = 350L
        val WHITESPACE_REGEX = Regex("\\s+")
        const val GENERAL_CONVERSATION_FALLBACK_NOTE =
            "No custom personal details provided yet. Suggest polite, concise, natural spoken replies without inventing personal facts."

        internal fun upsertSuggestionHistory(
            existing: List<SuggestionTurnGroup>,
            groupId: String,
            triggerPrompt: String,
            suggestions: List<ReplySuggestion>
        ): List<SuggestionTurnGroup> {
            val updated = existing.toMutableList()
            val idx = updated.indexOfLast { it.id == groupId }
            if (idx >= 0) {
                updated[idx] = updated[idx].copy(
                    triggerPrompt = triggerPrompt,
                    suggestions = suggestions
                )
            } else {
                val last = updated.lastOrNull()
                if (last != null && last.triggerPrompt == triggerPrompt) {
                    updated[updated.lastIndex] = last.copy(
                        id = groupId,
                        suggestions = suggestions
                    )
                } else {
                    updated.add(
                        SuggestionTurnGroup(
                            id = groupId,
                            triggerPrompt = triggerPrompt,
                            suggestions = suggestions
                        )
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
            isTurnComplete: Boolean = false
        ): List<CaptionEntry> {
            val current = existingCaptions.toMutableList()
            val idx = current.indexOfLast { it.id == segmentId }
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
                        isFinal = nextFinal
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
                            isFinal = isTurnComplete
                        )
                    )
                }
            }
            return current
        }
    }
}
