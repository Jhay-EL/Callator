package com.callator.network

import android.os.ParcelFileDescriptor
import android.util.Log
import com.callator.audio.CallRecorder
import com.callator.audio.PcmAudioConditioner
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.common.audio.AudioSource
import com.google.mlkit.genai.speechrecognition.SpeechRecognition
import com.google.mlkit.genai.speechrecognition.SpeechRecognizer
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerOptions
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerRequest
import com.google.mlkit.genai.speechrecognition.SpeechRecognizerResponse
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

sealed interface OnDeviceLocalStatus {
    data object Checking : OnDeviceLocalStatus
    data class Ready(
        val asrModeLabel: String,
        val translatorLabel: String,
    ) : OnDeviceLocalStatus

    data class Downloadable(val summary: String) : OnDeviceLocalStatus
    data class Downloading(
        val summary: String,
        val totalBytes: Long?,
        val downloadedBytes: Long,
    ) : OnDeviceLocalStatus

    data class Unavailable(val reason: String) : OnDeviceLocalStatus
    data class Error(val message: String) : OnDeviceLocalStatus
}

/**
 * Manages on-device speech recognition (ML Kit GenAI Speech Recognition) and
 * offline text translation (ML Kit Translate IT->EN + Gemini Nano when available).
 */
class OnDeviceTranslationManager(
    private val onDeviceSuggestionClient: OnDeviceReplySuggestionClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var prepareJob: Job? = null
    private var refreshJob: Job? = null

    private val _status = MutableStateFlow<OnDeviceLocalStatus>(OnDeviceLocalStatus.Checking)
    val status: StateFlow<OnDeviceLocalStatus> = _status.asStateFlow()

    @Volatile
    private var cachedMlKitTranslator: Translator? = null

    @Volatile
    private var gemma4TextTranslator: Gemma4TextTranslator? = null

    fun attachGemma4ModelManager(modelManager: Gemma4AudioModelManager) {
        gemma4TextTranslator = Gemma4TextTranslator(modelManager = modelManager, preferGpu = true)
    }

    private val warmedRecognizerLock = Any()

    @Volatile
    private var warmedRecognizer: SpeechRecognizer? = null

    private var warmupJob: Job? = null

    private data class ResolvedAsr(
        val mode: Int,
        val modeLabel: String,
        val featureStatus: Int,
        val recognizer: SpeechRecognizer,
    )

    private fun getOrCreateMlKitTranslator(): Translator {
        cachedMlKitTranslator?.let { return it }
        return synchronized(this) {
            cachedMlKitTranslator ?: Translation.getClient(
                TranslatorOptions.Builder()
                    .setSourceLanguage(TranslateLanguage.ITALIAN)
                    .setTargetLanguage(TranslateLanguage.ENGLISH)
                    .build(),
            ).also { cachedMlKitTranslator = it }
        }
    }

    private fun buildSpeechRecognizer(mode: Int): SpeechRecognizer {
        val options = SpeechRecognizerOptions.Builder().apply {
            locale = Locale.ITALIAN
            preferredMode = mode
        }.build()
        return SpeechRecognition.getClient(options)
    }

    private suspend fun probeAsr(preferBasic: Boolean = false): ResolvedAsr? {
        if (preferBasic) {
            val basic = buildSpeechRecognizer(SpeechRecognizerOptions.Mode.MODE_BASIC)
            val basicStatus = runCatching { basic.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
            if (basicStatus == FeatureStatus.AVAILABLE) {
                return ResolvedAsr(
                    mode = SpeechRecognizerOptions.Mode.MODE_BASIC,
                    modeLabel = "Speech (Basic)",
                    featureStatus = basicStatus,
                    recognizer = basic,
                )
            }
            val advanced = buildSpeechRecognizer(SpeechRecognizerOptions.Mode.MODE_ADVANCED)
            val advStatus = runCatching { advanced.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
            if (advStatus == FeatureStatus.AVAILABLE) {
                runCatching { basic.close() }
                return ResolvedAsr(
                    mode = SpeechRecognizerOptions.Mode.MODE_ADVANCED,
                    modeLabel = "Speech (Advanced)",
                    featureStatus = advStatus,
                    recognizer = advanced,
                )
            }
            if (basicStatus != FeatureStatus.UNAVAILABLE) {
                runCatching { advanced.close() }
                return ResolvedAsr(
                    mode = SpeechRecognizerOptions.Mode.MODE_BASIC,
                    modeLabel = "Speech (Basic)",
                    featureStatus = basicStatus,
                    recognizer = basic,
                )
            }
            runCatching { basic.close() }
            if (advStatus != FeatureStatus.UNAVAILABLE) {
                return ResolvedAsr(
                    mode = SpeechRecognizerOptions.Mode.MODE_ADVANCED,
                    modeLabel = "Speech (Advanced)",
                    featureStatus = advStatus,
                    recognizer = advanced,
                )
            }
            runCatching { advanced.close() }
            return null
        }

        val advanced = buildSpeechRecognizer(SpeechRecognizerOptions.Mode.MODE_ADVANCED)
        val advStatus = runCatching { advanced.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        if (advStatus == FeatureStatus.AVAILABLE) {
            return ResolvedAsr(
                mode = SpeechRecognizerOptions.Mode.MODE_ADVANCED,
                modeLabel = "Speech (Advanced)",
                featureStatus = advStatus,
                recognizer = advanced,
            )
        }

        val basic = buildSpeechRecognizer(SpeechRecognizerOptions.Mode.MODE_BASIC)
        val basicStatus = runCatching { basic.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
        if (basicStatus == FeatureStatus.AVAILABLE) {
            runCatching { advanced.close() }
            return ResolvedAsr(
                mode = SpeechRecognizerOptions.Mode.MODE_BASIC,
                modeLabel = "Speech (Basic)",
                featureStatus = basicStatus,
                recognizer = basic,
            )
        }

        if (advStatus != FeatureStatus.UNAVAILABLE) {
            runCatching { basic.close() }
            return ResolvedAsr(
                mode = SpeechRecognizerOptions.Mode.MODE_ADVANCED,
                modeLabel = "Speech (Advanced)",
                featureStatus = advStatus,
                recognizer = advanced,
            )
        }
        runCatching { advanced.close() }

        if (basicStatus != FeatureStatus.UNAVAILABLE) {
            return ResolvedAsr(
                mode = SpeechRecognizerOptions.Mode.MODE_BASIC,
                modeLabel = "Speech (Basic)",
                featureStatus = basicStatus,
                recognizer = basic,
            )
        }
        runCatching { basic.close() }
        return null
    }

    private suspend fun isMlKitModelsDownloaded(): Boolean {
        return try {
            val manager = RemoteModelManager.getInstance()
            val itModel = TranslateRemoteModel.Builder(TranslateLanguage.ITALIAN).build()
            val enModel = TranslateRemoteModel.Builder(TranslateLanguage.ENGLISH).build()
            manager.isModelDownloaded(itModel).awaitResult() &&
                manager.isModelDownloaded(enModel).awaitResult()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    fun refreshStatusAsync(force: Boolean = false) {
        if (force) {
            prepareJob?.cancel()
            prepareJob = null
            refreshJob?.cancel()
            refreshJob = null
        } else if ((refreshJob?.isActive == true) || (prepareJob?.isActive == true)) {
            return
        }
        refreshJob = scope.launch { refreshStatus(ignoreActivePrepareJob = force) }
    }

    suspend fun refreshStatus(
        ignoreActivePrepareJob: Boolean = false,
    ): OnDeviceLocalStatus = withContext(Dispatchers.IO) {
        if (!ignoreActivePrepareJob && (prepareJob?.isActive == true)) {
            return@withContext _status.value
        }
        if (ignoreActivePrepareJob || (_status.value !is OnDeviceLocalStatus.Ready)) {
            _status.value = OnDeviceLocalStatus.Checking
        }

        val resolved = try {
            val asr = probeAsr()
            val asrStatus = asr?.featureStatus ?: FeatureStatus.UNAVAILABLE
            val asrLabel = asr?.modeLabel ?: "Speech"
            runCatching { asr?.recognizer?.close() }

            val translateDownloaded = isMlKitModelsDownloaded()
            val nanoReady = onDeviceSuggestionClient.isAvailableNow()

            when {
                asr == null -> OnDeviceLocalStatus.Unavailable(
                    "On-device speech recognition is unavailable on this device (requires Google Speech Services / AICore).",
                )

                asrStatus == FeatureStatus.DOWNLOADING -> OnDeviceLocalStatus.Downloading(
                    summary = "Downloading on-device Italian speech model...",
                    totalBytes = null,
                    downloadedBytes = 0L,
                )

                (asrStatus == FeatureStatus.DOWNLOADABLE) || !translateDownloaded -> {
                    val missing = buildList {
                        if (asrStatus == FeatureStatus.DOWNLOADABLE) add("Italian Speech ($asrLabel)")
                        if (!translateDownloaded) add("Offline IT→EN pack (~30 MB)")
                    }.joinToString(" + ")
                    OnDeviceLocalStatus.Downloadable("Ready to download: $missing")
                }

                asrStatus == FeatureStatus.AVAILABLE -> {
                    val translatorLabel = if (nanoReady) {
                        "ML Kit IT→EN + Gemini Nano"
                    } else {
                        "ML Kit IT→EN"
                    }
                    OnDeviceLocalStatus.Ready(
                        asrModeLabel = asrLabel,
                        translatorLabel = translatorLabel,
                    )
                }

                else -> OnDeviceLocalStatus.Unavailable(
                    "On-device speech recognition is currently unavailable.",
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            OnDeviceLocalStatus.Error(t.message ?: "Unable to check on-device models")
        }

        _status.value = resolved
        resolved
    }

    fun prepareModelsAsync(forceRestart: Boolean = false) {
        if (prepareJob?.isActive == true) {
            if (!forceRestart) return
            prepareJob?.cancel()
        }
        prepareJob = scope.launch { prepareModels() }
    }

    suspend fun prepareModels(): OnDeviceLocalStatus = withContext(Dispatchers.IO) {
        try {
            val asr = probeAsr()
            if (asr == null) {
                val unavailable = OnDeviceLocalStatus.Unavailable(
                    "On-device speech recognition is unavailable on this device.",
                )
                _status.value = unavailable
                return@withContext unavailable
            }

            var asrDeferred = false
            try {
                if (asr.featureStatus == FeatureStatus.DOWNLOADABLE) {
                    var totalBytes: Long? = null
                    _status.value = OnDeviceLocalStatus.Downloading(
                        summary = "Downloading ${asr.modeLabel} (Italian)...",
                        totalBytes = null,
                        downloadedBytes = 0L,
                    )
                    asr.recognizer.download().collect { dl ->
                        when (dl) {
                            is DownloadStatus.DownloadStarted -> {
                                totalBytes = dl.bytesToDownload
                                _status.value = OnDeviceLocalStatus.Downloading(
                                    summary = "Downloading ${asr.modeLabel} (Italian)...",
                                    totalBytes = totalBytes,
                                    downloadedBytes = 0L,
                                )
                            }

                            is DownloadStatus.DownloadProgress -> {
                                _status.value = OnDeviceLocalStatus.Downloading(
                                    summary = "Downloading ${asr.modeLabel} (Italian)...",
                                    totalBytes = totalBytes,
                                    downloadedBytes = dl.totalBytesDownloaded,
                                )
                            }

                            DownloadStatus.DownloadCompleted -> Unit
                            is DownloadStatus.DownloadFailed -> {
                                throw dl.e
                            }
                        }
                    }
                    val postAsrStatus = runCatching { asr.recognizer.checkStatus() }
                        .getOrDefault(FeatureStatus.UNAVAILABLE)
                    if (postAsrStatus == FeatureStatus.DOWNLOADABLE) {
                        asrDeferred = true
                    }
                }
            } finally {
                runCatching { asr.recognizer.close() }
            }

            if (!isMlKitModelsDownloaded()) {
                _status.value = OnDeviceLocalStatus.Downloading(
                    summary = "Downloading offline IT→EN translation pack...",
                    totalBytes = null,
                    downloadedBytes = 0L,
                )
                getOrCreateMlKitTranslator()
                    .downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .awaitResult()
            }

            if (asrDeferred) {
                val deferredErr = OnDeviceLocalStatus.Error(
                    "Speech model download was deferred by system services. Check network/Wi-Fi and tap Refresh.",
                )
                _status.value = deferredErr
                deferredErr
            } else {
                refreshStatus(ignoreActivePrepareJob = true)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val err = OnDeviceLocalStatus.Error(t.message ?: "Failed to prepare offline models")
            _status.value = err
            err
        }
    }

    private fun takeWarmedRecognizer(): SpeechRecognizer? {
        return synchronized(warmedRecognizerLock) {
            warmedRecognizer.also { warmedRecognizer = null }
        }
    }

    fun releaseCallWarmup() {
        warmupJob?.cancel()
        warmupJob = null
        takeWarmedRecognizer()?.let { rec ->
            scope.launch { runCatching { rec.close() } }
        }
    }

    internal suspend fun acquireReadyRecognizer(preferBasic: Boolean = false): Result<SpeechRecognizer> {
        if (!preferBasic) {
            takeWarmedRecognizer()?.let { warmed ->
                val warmStatus = runCatching { warmed.checkStatus() }.getOrDefault(FeatureStatus.UNAVAILABLE)
                if (warmStatus == FeatureStatus.AVAILABLE) {
                    Log.i(TAG, "Reusing pre-warmed on-device SpeechRecognizer")
                    return Result.success(warmed)
                }
                runCatching { warmed.close() }
            }
        } else {
            // Release any heavy MODE_ADVANCED warmed recognizer so AICore stays light alongside Gemma-4
            takeWarmedRecognizer()?.let { warmed -> runCatching { warmed.close() } }
        }

        val (_, modeLabel, featureStatus, speechRecognizer) = probeAsr(preferBasic = preferBasic)
            ?: return Result.failure(
                IllegalStateException("On-device speech recognition is unavailable on this device."),
            )
        if (featureStatus == FeatureStatus.AVAILABLE) {
            Log.i(TAG, "Acquired on-device SpeechRecognizer ($modeLabel)")
            return Result.success(speechRecognizer)
        }
        if (featureStatus == FeatureStatus.DOWNLOADABLE) {
            return try {
                speechRecognizer.download().collect { dl ->
                    when (dl) {
                        is DownloadStatus.DownloadFailed -> throw dl.e
                        else -> Unit
                    }
                }
                if (speechRecognizer.checkStatus() == FeatureStatus.AVAILABLE) {
                    Result.success(speechRecognizer)
                } else {
                    runCatching { speechRecognizer.close() }
                    Result.failure(
                        IllegalStateException("On-device speech model download deferred. Open Settings → Live Translation to finish."),
                    )
                }
            } catch (ce: CancellationException) {
                runCatching { speechRecognizer.close() }
                throw ce
            } catch (t: Throwable) {
                runCatching { speechRecognizer.close() }
                Result.failure(t)
            }
        }
        runCatching { speechRecognizer.close() }
        return Result.failure(
            IllegalStateException("On-device speech model is currently downloading. Try again in a moment."),
        )
    }

    internal suspend fun ensureTranslatorReady(): Result<Unit> {
        val mlkitOk = try {
            if (!isMlKitModelsDownloaded()) {
                getOrCreateMlKitTranslator()
                    .downloadModelIfNeeded(DownloadConditions.Builder().build())
                    .awaitResult()
            }
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }

        if (mlkitOk || onDeviceSuggestionClient.isAvailableNow()) {
            return Result.success(Unit)
        }
        return Result.failure(
            IllegalStateException("Offline IT→EN translation model isn't ready. Open Settings → Live Translation to download it."),
        )
    }

    internal suspend fun translatePartialToEnglish(
        italianText: String,
        contextNote: String = "",
        entityHints: List<String> = emptyList(),
    ): String {
        val normalizedIt = CallTranslationEnhancer.normalizeItalianForTranslation(italianText)
        if (normalizedIt.isEmpty()) return ""

        val hints = entityHints.ifEmpty {
            CallTranslationEnhancer.extractEntityHints(contextNote)
        }

        return try {
            val raw = getOrCreateMlKitTranslator().translate(normalizedIt).awaitResult().trim()
            CallTranslationEnhancer.polishEnglishPhoneTranslation(
                italianNormalized = normalizedIt,
                englishRaw = raw,
                entityHints = hints,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            if (contextNote.isNotBlank()) {
                onDeviceSuggestionClient.translateToEnglish(normalizedIt, contextNote)
                    ?.let { raw ->
                        CallTranslationEnhancer.polishEnglishPhoneTranslation(normalizedIt, raw, hints)
                    }.orEmpty()
            } else {
                ""
            }
        }
    }

    internal suspend fun translateFastFinalToEnglish(
        normalizedItalian: String,
        entityHints: List<String> = emptyList(),
        contextNote: String = "",
    ): String {
        if (normalizedItalian.isEmpty()) return ""
        return try {
            val fast = getOrCreateMlKitTranslator().translate(normalizedItalian).awaitResult().trim()
            if (fast.isNotBlank()) {
                CallTranslationEnhancer.polishEnglishPhoneTranslation(
                    italianNormalized = normalizedItalian,
                    englishRaw = fast,
                    entityHints = entityHints,
                )
            } else if (contextNote.isNotBlank()) {
                onDeviceSuggestionClient.translateToEnglish(normalizedItalian, contextNote)
                    ?.let { raw ->
                        CallTranslationEnhancer.polishEnglishPhoneTranslation(
                            italianNormalized = normalizedItalian,
                            englishRaw = raw,
                            entityHints = entityHints,
                        )
                    }.orEmpty()
            } else {
                ""
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val fallback = onDeviceSuggestionClient.translateToEnglish(normalizedItalian, contextNote)
                ?: throw t
            CallTranslationEnhancer.polishEnglishPhoneTranslation(
                italianNormalized = normalizedItalian,
                englishRaw = fallback,
                entityHints = entityHints,
            )
        }
    }

    internal suspend fun tryRefineFinalWithGemma4(
        normalizedItalian: String,
        recentItalianTurns: List<String>,
        entityHints: List<String>,
    ): String? {
        val translator = gemma4TextTranslator ?: return null
        return translator.translateCallTurnToEnglish(
            normalizedItalian = normalizedItalian,
            recentItalianTurns = recentItalianTurns,
            entityHints = entityHints,
        )
    }

    internal suspend fun tryRefineFinalWithNano(
        normalizedItalian: String,
        draftEnglish: String,
        recentItalianTurns: List<String>,
        contextNote: String,
        entityHints: List<String>,
    ): String? {
        val refined = onDeviceSuggestionClient.tryRefineCallTranslation(
            italianText = normalizedItalian,
            mlKitDraftEnglish = draftEnglish,
            recentItalianTurns = recentItalianTurns,
            contextNote = contextNote,
        ) ?: return null
        return CallTranslationEnhancer.polishEnglishPhoneTranslation(
            italianNormalized = normalizedItalian,
            englishRaw = refined,
            entityHints = entityHints,
        )
    }

    fun warmupAsync() {
        if (warmupJob?.isActive == true) return
        warmupJob = scope.launch {
            runCatching {
                if (isMlKitModelsDownloaded()) {
                    // Warm up native ML Kit IT->EN dictionary in background.
                    getOrCreateMlKitTranslator().translate("ciao").awaitResult()
                }
            }
            val alreadyWarmed = synchronized(warmedRecognizerLock) { warmedRecognizer != null }
            if (!alreadyWarmed) {
                runCatching {
                    val asr = probeAsr()
                    if (asr != null) {
                        if (asr.featureStatus == FeatureStatus.AVAILABLE) {
                            var replaced: SpeechRecognizer? = null
                            synchronized(warmedRecognizerLock) {
                                if (warmedRecognizer == null) {
                                    warmedRecognizer = asr.recognizer
                                } else {
                                    replaced = asr.recognizer
                                }
                            }
                            replaced?.let { runCatching { it.close() } }
                            Log.i(TAG, "Pre-warmed SpeechRecognizer (${asr.modeLabel})")
                        } else {
                            runCatching { asr.recognizer.close() }
                        }
                    }
                }
            }
        }
    }

    fun createLiveTranslator(
        preferNanoContext: Boolean = false,
        preferGemma4Text: Boolean = false,
    ): LiveCallTranslator = OnDeviceLiveTranslatorClient(
        manager = this,
        preferNanoContext = preferNanoContext,
        preferGemma4Text = preferGemma4Text,
    )

    private companion object {
        const val TAG = "OnDeviceLiveTrans"
    }
}

/**
 * Fully offline live call translator combining ML Kit GenAI Speech Recognition
 * (fed directly from Shizuku 16kHz PCM via ParcelFileDescriptor pipe) with
 * local ML Kit / Gemini Nano Italian->English translation.
 */
class OnDeviceLiveTranslatorClient(
    private val manager: OnDeviceTranslationManager,
    private val preferNanoContext: Boolean = false,
    private val preferGemma4Text: Boolean = false,
) : LiveCallTranslator {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sessionLock = Any()
    private val audioConditioner = PcmAudioConditioner()

    private val preRollBuffer = ArrayDeque<ByteArray>()
    private var preRollBytes = 0

    private var activeWriteChannel: Channel<ByteArray>? = null
    private var activeSilenceMs = 0L
    private var activeSessionMs = 0L
    private var activeAsrSessionJob: Job? = null
    private var hasOpenedAnyPipe = false
    private var hasLoggedNonSilentAudio = false
    private var consecEmptyPipes = 0
    private var consecutiveAsrErrors = 0

    private data class FinalUtterance(
        val segmentSeq: Long,
        val segmentId: String,
        val italianText: String,
    )

    private data class PendingPartial(
        val segmentSeq: Long,
        val segmentId: String,
        val italianText: String,
    )

    private var translationChannel: Channel<FinalUtterance>? = null
    private var wakeSignal: Channel<Unit>? = null
    private val latestPendingPartial = AtomicReference<PendingPartial?>(null)
    private val utteranceCounter = AtomicLong(0L)
    private val finalizedSeq = AtomicLong(0L)
    private val recentFinalItalianTurns = ArrayDeque<String>()

    private var translationJob: Job? = null
    private var setupJob: Job? = null
    private var recognizer: SpeechRecognizer? = null

    private val isConnected = AtomicBoolean(false)
    private val isReady = AtomicBoolean(false)

    @Volatile
    private var listener: TranslatorListener? = null

    @Volatile
    private var activeContextNote: String = ""

    @Volatile
    private var cachedEntityHints: List<String> = emptyList()

    override fun updateContextNote(contextNote: String) {
        activeContextNote = contextNote
        cachedEntityHints = CallTranslationEnhancer.extractEntityHints(contextNote)
    }

    override fun connect(
        targetLanguageCode: String,
        contextNote: String,
        listener: TranslatorListener,
    ) {
        disconnect()
        audioConditioner.reset()
        hasOpenedAnyPipe = false
        hasLoggedNonSilentAudio = false
        consecEmptyPipes = 0
        consecutiveAsrErrors = 0
        this.listener = listener
        updateContextNote(contextNote)
        isConnected.set(true)
        isReady.set(false)
        Log.i(TAG, "Connecting on-device translator")
        listener.onPhaseChanged(ConnectionPhase.CONNECTING)

        val transChannel = Channel<FinalUtterance>(
            capacity = MAX_PENDING_TRANSLATIONS,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
        val signal = Channel<Unit>(capacity = Channel.CONFLATED)
        translationChannel = transChannel
        wakeSignal = signal
        latestPendingPartial.set(null)
        finalizedSeq.set(0L)
        recentFinalItalianTurns.clear()

        translationJob = scope.launch {
            var lastPartialSeq = -1L
            var lastPartialText = ""
            try {
                while (isConnected.get()) {
                    val nextFinal = transChannel.tryReceive().getOrNull()
                    if (nextFinal != null) {
                        val normalizedIt = CallTranslationEnhancer
                            .normalizeItalianForTranslation(nextFinal.italianText)
                            .ifBlank { nextFinal.italianText.trim() }
                        val hints = cachedEntityHints
                        val fastEnglish = try {
                            manager.translateFastFinalToEnglish(
                                normalizedItalian = normalizedIt,
                                entityHints = hints,
                                contextNote = activeContextNote,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            ""
                        }
                        if (!isConnected.get()) break

                        val recentSnapshot = recentFinalItalianTurns.toList()
                        recentFinalItalianTurns.addLast(normalizedIt)
                        while (recentFinalItalianTurns.size > MAX_RECENT_TURNS_FOR_REFINE) {
                            recentFinalItalianTurns.removeFirst()
                        }

                        val willRefineWithGemma4 = preferGemma4Text && normalizedIt.isNotBlank()
                        val willRefineWithNano = !willRefineWithGemma4 &&
                            preferNanoContext &&
                            CallTranslationEnhancer.needsSemanticRefinement(
                                italianNormalized = normalizedIt,
                                englishDraft = fastEnglish,
                                entityHints = hints,
                            )
                        val willRefine = willRefineWithGemma4 || willRefineWithNano

                        this@OnDeviceLiveTranslatorClient.listener?.onSegmentUpdate(
                            segmentId = nextFinal.segmentId,
                            originalSpeech = normalizedIt,
                            translatedEnglish = fastEnglish.ifBlank { null },
                            isTurnComplete = true,
                            deferTts = willRefine,
                        )

                        if (willRefine) {
                            val contextSnapshot = activeContextNote
                            scope.launch {
                                val refined = try {
                                    if (willRefineWithGemma4) {
                                        manager.tryRefineFinalWithGemma4(
                                            normalizedItalian = normalizedIt,
                                            recentItalianTurns = recentSnapshot,
                                            entityHints = hints,
                                        )
                                    } else {
                                        manager.tryRefineFinalWithNano(
                                            normalizedItalian = normalizedIt,
                                            draftEnglish = fastEnglish,
                                            recentItalianTurns = recentSnapshot,
                                            contextNote = contextSnapshot,
                                            entityHints = hints,
                                        )
                                    }
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (_: Throwable) {
                                    null
                                }
                                if (!isConnected.get()) return@launch
                                val finalAccurate = refined?.takeIf { it.isNotBlank() } ?: fastEnglish
                                this@OnDeviceLiveTranslatorClient.listener?.onSegmentUpdate(
                                    segmentId = nextFinal.segmentId,
                                    originalSpeech = normalizedIt,
                                    translatedEnglish = finalAccurate.ifBlank { null },
                                    isTurnComplete = true,
                                    deferTts = false,
                                )
                            }
                        }
                        continue
                    }

                    val pending = latestPendingPartial.getAndSet(null)
                    if ((pending != null) &&
                        (pending.segmentSeq > finalizedSeq.get()) &&
                        ((pending.segmentSeq != lastPartialSeq) || (pending.italianText != lastPartialText))
                    ) {
                        lastPartialSeq = pending.segmentSeq
                        lastPartialText = pending.italianText
                        val hints = cachedEntityHints
                        val normalizedPartialIt = CallTranslationEnhancer
                            .normalizeItalianForTranslation(pending.italianText)
                            .ifBlank { pending.italianText }
                        val partialEnglish = try {
                            manager.translatePartialToEnglish(
                                italianText = pending.italianText,
                                contextNote = activeContextNote,
                                entityHints = hints,
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            ""
                        }
                        if (isConnected.get() &&
                            partialEnglish.isNotBlank() &&
                            (pending.segmentSeq > finalizedSeq.get())
                        ) {
                            this@OnDeviceLiveTranslatorClient.listener?.onSegmentUpdate(
                                segmentId = pending.segmentId,
                                originalSpeech = normalizedPartialIt,
                                translatedEnglish = partialEnglish,
                                isTurnComplete = false,
                                deferTts = false,
                            )
                        }
                        continue
                    }

                    signal.receive()
                }
            } catch (_: CancellationException) {
                // Expected on disconnect
            } catch (t: Throwable) {
                if (isConnected.compareAndSet(true, false)) {
                    this@OnDeviceLiveTranslatorClient.listener?.onPhaseChanged(
                        ConnectionPhase.ERROR,
                        t.message ?: "Live translator loop failed",
                    )
                }
            }
        }

        setupJob = scope.launch {
            try {
                val recognizerResult = manager.acquireReadyRecognizer(preferBasic = preferGemma4Text)
                if (recognizerResult.isFailure) {
                    val err = recognizerResult.exceptionOrNull()?.message
                        ?: "On-device speech recognition unavailable"
                    if (isConnected.compareAndSet(true, false)) {
                        this@OnDeviceLiveTranslatorClient.listener
                            ?.onPhaseChanged(ConnectionPhase.ERROR, err)
                    }
                    return@launch
                }

                val readyRecognizer = recognizerResult.getOrThrow()
                if (!isConnected.get()) {
                    runCatching { readyRecognizer.close() }
                    return@launch
                }

                val translatorResult = manager.ensureTranslatorReady()
                if (translatorResult.isFailure) {
                    runCatching { readyRecognizer.close() }
                    val err = translatorResult.exceptionOrNull()?.message
                        ?: "Offline translation model unavailable"
                    if (isConnected.compareAndSet(true, false)) {
                        this@OnDeviceLiveTranslatorClient.listener
                            ?.onPhaseChanged(ConnectionPhase.ERROR, err)
                    }
                    return@launch
                }

                if (!isConnected.get()) {
                    runCatching { readyRecognizer.close() }
                    return@launch
                }

                recognizer = readyRecognizer
                isReady.set(true)
                Log.i(TAG, "On-device translator READY")
                this@OnDeviceLiveTranslatorClient.listener?.onPhaseChanged(ConnectionPhase.READY)
            } catch (_: CancellationException) {
                // Expected on disconnect
            } catch (t: Throwable) {
                Log.w(TAG, "On-device translator setup failed", t)
                if (isConnected.compareAndSet(true, false)) {
                    this@OnDeviceLiveTranslatorClient.listener?.onPhaseChanged(
                        ConnectionPhase.ERROR,
                        t.message ?: "Failed to initialize on-device translator",
                    )
                }
            }
        }
    }

    override fun sendPcm16kChunk(pcmBytes: ByteArray) {
        if (!isConnected.get() || !isReady.get() || pcmBytes.isEmpty()) return
        val chunkDurationMs = (pcmBytes.size * 1000L) / BYTES_PER_SECOND
        if (chunkDurationMs <= 0L) return

        val (processedPcm, rawFilteredRms, isVoiced, rawPeakAbs) = audioConditioner.processChunk(pcmBytes)
        if (processedPcm.isEmpty()) return

        if (!hasLoggedNonSilentAudio && (rawPeakAbs > NON_SILENT_SAMPLE_PEAK)) {
            hasLoggedNonSilentAudio = true
            Log.i(
                TAG,
                "First non-silent PCM chunk peak=$rawPeakAbs filteredRms=${rawFilteredRms.toInt()} voiced=$isVoiced",
            )
        }

        var channelToStart: Channel<ByteArray>? = null
        var preRollSnapshot: List<ByteArray> = emptyList()
        var channelToClose: Channel<ByteArray>? = null

        synchronized(sessionLock) {
            if (!isConnected.get() || !isReady.get()) return
            val existingChannel = activeWriteChannel
            if (existingChannel == null) {
                val shouldOpenPipe = when {
                    !hasOpenedAnyPipe -> (rawPeakAbs > NON_SILENT_SAMPLE_PEAK) || isVoiced
                    consecEmptyPipes == 0 -> (rawPeakAbs >= WAKE_PEAK_THRESHOLD) || isVoiced
                    else -> isVoiced || (rawPeakAbs >= WAKE_AFTER_IDLE_PEAK_THRESHOLD)
                }
                if (shouldOpenPipe) {
                    hasOpenedAnyPipe = true
                    val newChannel = Channel<ByteArray>(
                        capacity = MAX_AUDIO_CHUNKS,
                        onBufferOverflow = BufferOverflow.DROP_OLDEST,
                    )
                    activeWriteChannel = newChannel
                    activeSilenceMs = 0L
                    activeSessionMs = chunkDurationMs
                    preRollSnapshot = preRollBuffer.toList()
                    preRollBuffer.clear()
                    preRollBytes = 0
                    channelToStart = newChannel
                } else {
                    appendPreRollLocked(processedPcm)
                }
            } else {
                existingChannel.trySend(processedPcm)
                activeSessionMs += chunkDurationMs
                if (isVoiced || (rawPeakAbs >= HOLD_PEAK_THRESHOLD)) {
                    activeSilenceMs = 0L
                } else {
                    activeSilenceMs += chunkDurationMs
                }

                if ((activeSilenceMs >= SESSION_SILENCE_CLOSE_MS) ||
                    (activeSessionMs >= MAX_SESSION_MS)
                ) {
                    activeWriteChannel = null
                    activeSilenceMs = 0L
                    activeSessionMs = 0L
                    channelToClose = existingChannel
                }
            }
        }

        channelToStart?.let { newChannel ->
            startAsrPipeSession(newChannel, preRollSnapshot, processedPcm)
        }
        channelToClose?.let { closing ->
            closing.trySend(ByteArray(TRAILING_SILENCE_PAD_BYTES))
            closing.close()
        }
    }

    private fun startAsrPipeSession(
        writeChannel: Channel<ByteArray>,
        preRoll: List<ByteArray>,
        firstChunk: ByteArray,
    ) {
        val activeRecognizer = recognizer ?: run {
            writeChannel.close()
            synchronized(sessionLock) {
                if (activeWriteChannel === writeChannel) {
                    activeWriteChannel = null
                }
            }
            return
        }

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (t: Throwable) {
            writeChannel.close()
            synchronized(sessionLock) {
                if (activeWriteChannel === writeChannel) {
                    activeWriteChannel = null
                }
            }
            if (isConnected.compareAndSet(true, false)) {
                listener?.onPhaseChanged(ConnectionPhase.ERROR, t.message ?: "Failed to create audio pipe")
            }
            return
        }

        val readPipe = pipe[0]
        val writePipe = pipe[1]

        val writerJob = scope.launch {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writePipe).use { out ->
                    for (pre in preRoll) {
                        out.write(pre)
                    }
                    out.write(firstChunk)
                    for (chunk in writeChannel) {
                        out.write(chunk)
                    }
                }
            } catch (_: IOException) {
                // Pipe closed by recognizer or disconnect
            } finally {
                writeChannel.close()
                runCatching { writePipe.close() }
            }
        }

        val previousSessionJob = activeAsrSessionJob
        activeAsrSessionJob = scope.launch {
            var currentSeq = utteranceCounter.incrementAndGet()
            var currentSegmentId = "local-$currentSeq"
            var pendingPartial = ""
            var hadSpeechOutput = false
            var pipeErrored = false
            try {
                previousSessionJob?.join()
                if (!isConnected.get()) return@launch
                Log.i(TAG, "Starting ASR pipe session seg=$currentSegmentId preRoll=${preRoll.size}")
                val request = SpeechRecognizerRequest.Builder().apply {
                    audioSource = AudioSource.fromPfd(readPipe, AudioSource.Mode.STREAMING)
                }.build()

                fun submitFinalUtterance(finalText: String) {
                    val seqToFinalize = currentSeq
                    val segmentToFinalize = currentSegmentId
                    markSeqFinalized(seqToFinalize)
                    listener?.onSegmentUpdate(
                        segmentId = segmentToFinalize,
                        originalSpeech = finalText,
                        isTurnComplete = false,
                    )
                    translationChannel?.trySend(
                        FinalUtterance(
                            segmentSeq = seqToFinalize,
                            segmentId = segmentToFinalize,
                            italianText = finalText,
                        ),
                    )
                    wakeSignal?.trySend(Unit)
                    pendingPartial = ""
                    currentSeq = utteranceCounter.incrementAndGet()
                    currentSegmentId = "local-$currentSeq"
                }

                activeRecognizer.startRecognition(request).collect { response ->
                    if (!isConnected.get()) return@collect
                    when (response) {
                        is SpeechRecognizerResponse.PartialTextResponse -> {
                            val text = response.text.trim()
                            if (text.isNotEmpty() && (text != pendingPartial)) {
                                if (!hadSpeechOutput) {
                                    Log.i(TAG, "ASR first partial seg=$currentSegmentId len=${text.length}")
                                }
                                hadSpeechOutput = true
                                consecEmptyPipes = 0
                                consecutiveAsrErrors = 0
                                pendingPartial = text
                                listener?.onSegmentUpdate(
                                    segmentId = currentSegmentId,
                                    originalSpeech = text,
                                    isTurnComplete = false,
                                )
                                if (currentSeq > finalizedSeq.get()) {
                                    latestPendingPartial.set(
                                        PendingPartial(
                                            segmentSeq = currentSeq,
                                            segmentId = currentSegmentId,
                                            italianText = text,
                                        ),
                                    )
                                    wakeSignal?.trySend(Unit)
                                }
                            }
                        }

                        is SpeechRecognizerResponse.FinalTextResponse -> {
                            val text = response.text.trim()
                            if (text.isNotEmpty()) {
                                Log.i(TAG, "ASR final seg=$currentSegmentId len=${text.length}")
                                hadSpeechOutput = true
                                consecEmptyPipes = 0
                                consecutiveAsrErrors = 0
                                submitFinalUtterance(text)
                            }
                        }

                        is SpeechRecognizerResponse.ErrorResponse -> {
                            pipeErrored = true
                            val errCode = response.e.errorCode
                            val errMsg = response.e.message
                            Log.w(TAG, "ASR ErrorResponse seg=$currentSegmentId code=$errCode msg=$errMsg")
                            val isPeerDied = (errCode == 0) ||
                                (errMsg?.contains("binderDied", ignoreCase = true) == true) ||
                                (errMsg?.contains("UNAVAILABLE", ignoreCase = true) == true)
                            if (hadSpeechOutput && pendingPartial.isNotBlank()) {
                                submitFinalUtterance(pendingPartial)
                            } else if (!hadSpeechOutput) {
                                consecutiveAsrErrors++
                                consecEmptyPipes++
                                if (isPeerDied && (consecutiveAsrErrors < MAX_CONSECUTIVE_ASR_ERRORS)) {
                                    // Dead binder handle: close and re-acquire a fresh lightweight MODE_BASIC client
                                    runCatching { activeRecognizer.close() }
                                    if (recognizer === activeRecognizer) {
                                        recognizer = null
                                    }
                                    val fresh = manager.acquireReadyRecognizer(preferBasic = true).getOrNull()
                                    if (isConnected.get() && (fresh != null)) {
                                        recognizer = fresh
                                        Log.i(TAG, "Recovered SpeechRecognizer after binderDied")
                                    }
                                }
                                if (consecutiveAsrErrors >= MAX_CONSECUTIVE_ASR_ERRORS) {
                                    if (isConnected.compareAndSet(true, false)) {
                                        this@OnDeviceLiveTranslatorClient.listener?.onPhaseChanged(
                                            ConnectionPhase.ERROR,
                                            errMsg ?: "Speech recognition error (code $errCode)",
                                        )
                                    }
                                }
                            }
                        }

                        SpeechRecognizerResponse.CompletedResponse -> {
                            if (pendingPartial.isNotBlank()) {
                                hadSpeechOutput = true
                                submitFinalUtterance(pendingPartial)
                            }
                        }
                    }
                }

                if (isConnected.get() && pendingPartial.isNotBlank()) {
                    hadSpeechOutput = true
                    submitFinalUtterance(pendingPartial)
                }
                if (!pipeErrored) {
                    if (hadSpeechOutput) {
                        consecEmptyPipes = 0
                        consecutiveAsrErrors = 0
                    } else {
                        consecEmptyPipes++
                    }
                }
            } catch (_: CancellationException) {
                // Expected on disconnect
            } catch (t: Throwable) {
                Log.w(TAG, "ASR pipe session threw exception", t)
                if (isConnected.compareAndSet(true, false)) {
                    this@OnDeviceLiveTranslatorClient.listener?.onPhaseChanged(
                        ConnectionPhase.ERROR,
                        t.message ?: "Speech recognition failed",
                    )
                }
            } finally {
                synchronized(sessionLock) {
                    if (activeWriteChannel === writeChannel) {
                        activeWriteChannel = null
                        activeSilenceMs = 0L
                        activeSessionMs = 0L
                    }
                }
                writeChannel.close()
                writerJob.cancel()
                runCatching { readPipe.close() }
            }
        }
    }

    override fun disconnect() {
        isConnected.set(false)
        isReady.set(false)
        setupJob?.cancel()
        setupJob = null
        synchronized(sessionLock) {
            activeWriteChannel?.close()
            activeWriteChannel = null
            preRollBuffer.clear()
            preRollBytes = 0
            activeSilenceMs = 0L
            activeSessionMs = 0L
        }
        activeAsrSessionJob?.cancel()
        activeAsrSessionJob = null
        latestPendingPartial.set(null)
        wakeSignal?.close()
        wakeSignal = null
        translationChannel?.close()
        translationChannel = null
        translationJob?.cancel()
        translationJob = null
        val rec = recognizer
        recognizer = null
        listener = null
        if (rec != null) {
            scope.launch {
                runCatching { rec.stopRecognition() }
                runCatching { rec.close() }
            }
        }
    }

    private fun markSeqFinalized(seq: Long) {
        finalizedSeq.updateAndGet { current -> maxOf(current, seq) }
        latestPendingPartial.updateAndGet { current ->
            if ((current != null) && (current.segmentSeq <= seq)) null else current
        }
    }

    private fun appendPreRollLocked(chunk: ByteArray) {
        preRollBuffer.addLast(chunk)
        preRollBytes += chunk.size
        while ((preRollBytes > PRE_ROLL_MAX_BYTES) && preRollBuffer.isNotEmpty()) {
            val removed = preRollBuffer.removeFirst()
            preRollBytes -= removed.size
        }
    }

    private companion object {
        const val TAG = "OnDeviceLiveTrans"
        const val SAMPLE_RATE_HZ = CallRecorder.SAMPLE_RATE_HZ
        const val BYTES_PER_SECOND = SAMPLE_RATE_HZ * 2
        const val PRE_ROLL_MAX_BYTES = (BYTES_PER_SECOND * 500) / 1000
        const val TRAILING_SILENCE_PAD_BYTES = (BYTES_PER_SECOND * 160) / 1000
        const val SESSION_SILENCE_CLOSE_MS = 2200L
        const val MAX_SESSION_MS = 25_000L
        const val MAX_AUDIO_CHUNKS = 256
        const val MAX_PENDING_TRANSLATIONS = 16
        const val MAX_RECENT_TURNS_FOR_REFINE = 2
        const val NON_SILENT_SAMPLE_PEAK = 8
        const val WAKE_PEAK_THRESHOLD = 48
        const val WAKE_AFTER_IDLE_PEAK_THRESHOLD = 160
        const val HOLD_PEAK_THRESHOLD = 140
        const val MAX_CONSECUTIVE_ASR_ERRORS = 3
    }
}

private suspend fun <T> Task<T>.awaitResult(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { result ->
        if (continuation.isActive) continuation.resume(result)
    }
    addOnFailureListener { e ->
        if (continuation.isActive) continuation.resumeWithException(e)
    }
    addOnCanceledListener {
        if (continuation.isActive) continuation.cancel()
    }
}
