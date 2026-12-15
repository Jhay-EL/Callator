package com.callator.network

import android.os.DeadObjectException
import android.os.RemoteException
import com.callator.data.AiSuggestionLanguage
import com.callator.data.AiSuggestionTone
import com.callator.data.CallDirection
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.GenerateContentRequest
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerationConfig
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.ModelConfig
import com.google.mlkit.genai.prompt.ModelPreference
import com.google.mlkit.genai.prompt.ModelReleaseStage
import com.google.mlkit.genai.prompt.PromptPrefix
import com.google.mlkit.genai.prompt.SystemInstruction
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.createCachedContextRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

sealed interface OnDeviceAiStatus {
    data object Checking : OnDeviceAiStatus
    data object Available : OnDeviceAiStatus
    data object Downloadable : OnDeviceAiStatus
    data class Downloading(
        val totalBytes: Long?,
        val downloadedBytes: Long,
        val waitingForDeviceConstraints: Boolean = false,
    ) : OnDeviceAiStatus
    data object Unavailable : OnDeviceAiStatus
    data class Error(val message: String) : OnDeviceAiStatus
}

/**
 * Generates reply suggestions completely on-device using Gemini Nano via
 * Android ML Kit GenAI Prompt API (backed by AICore), using explicit/implicit
 * prefix KV-caching and streaming token output for low active-call latency.
 */
class OnDeviceReplySuggestionClient(
    private val modelProvider: (() -> GenerativeModel)? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val modelMutex = Mutex()
    private val suggestionMutex = Mutex()
    private val translationMutex = Mutex()

    @Volatile
    private var preferFastNpu: Boolean = true
    @Volatile
    private var cachedModel: GenerativeModel? = null
    @Volatile
    private var cachedTranslationModel: GenerativeModel? = null
    @Volatile
    private var cachedSupportsSystemPrompt: Boolean? = null
    @Volatile
    private var cachedSupportsExplicitCaching: Boolean? = null
    @Volatile
    private var cachedAvailable: Boolean = false
    @Volatile
    private var cachedTranslationAvailable: Boolean = false
    @Volatile
    private var hasWarmedUp: Boolean = false
    @Volatile
    private var activeCacheName: String? = null
    @Volatile
    private var activeCachePrefixHash: Int? = null
    @Volatile
    private var lastWarmupPrefixHash: Int? = null
    @Volatile
    private var cooldownUntilMs: Long = 0L
    @Volatile
    private var consecutiveTimeouts: Int = 0
    private var downloadJob: Job? = null
    private var warmupJob: Job? = null

    private data class OpeningCacheKey(
        val prefixHash: Int,
        val intention: String,
        val callDirection: CallDirection,
        val language: AiSuggestionLanguage,
        val tone: AiSuggestionTone,
    )

    private val openingCacheLock = Any()
    private val openingCache = object : LinkedHashMap<OpeningCacheKey, List<ReplySuggestion>>(
        MAX_OPENING_CACHE_ENTRIES + 2,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<OpeningCacheKey, List<ReplySuggestion>>?,
        ): Boolean = size > MAX_OPENING_CACHE_ENTRIES
    }

    fun setPreferFastNpu(enabled: Boolean) {
        if (preferFastNpu == enabled) return
        preferFastNpu = enabled
        invalidateCachedModel()
        refreshStatusAsync()
    }

    private fun invalidateCachedModel() {
        val previousSuggestion: GenerativeModel?
        val previousTranslation: GenerativeModel?
        val oldCacheName: String?
        synchronized(this) {
            previousSuggestion = cachedModel
            previousTranslation = cachedTranslationModel
            oldCacheName = activeCacheName
            cachedModel = null
            cachedTranslationModel = null
            cachedSupportsSystemPrompt = null
            cachedSupportsExplicitCaching = null
            cachedAvailable = false
            cachedTranslationAvailable = false
            hasWarmedUp = false
            activeCacheName = null
            activeCachePrefixHash = null
            lastWarmupPrefixHash = null
        }
        synchronized(openingCacheLock) {
            openingCache.clear()
        }
        if ((previousSuggestion != null) || (previousTranslation != null)) {
            scope.launch {
                if ((previousSuggestion != null) && (oldCacheName != null)) {
                    runCatching { previousSuggestion.caches.delete(oldCacheName) }
                }
                if (previousSuggestion != null) {
                    runCatching { previousSuggestion.close() }
                }
                if ((previousTranslation != null) && (previousTranslation !== previousSuggestion)) {
                    runCatching { previousTranslation.close() }
                }
            }
        }
    }

    private val _status = MutableStateFlow<OnDeviceAiStatus>(OnDeviceAiStatus.Checking)
    val status: StateFlow<OnDeviceAiStatus> = _status.asStateFlow()

    private suspend fun getOrCreateModel(): GenerativeModel {
        cachedModel?.let { return it }
        return modelMutex.withLock {
            cachedModel?.let { return@withLock it }
            (modelProvider?.invoke() ?: createClientWithPreference()).also { cachedModel = it }
        }
    }

    private suspend fun getOrCreateTranslationModel(): GenerativeModel {
        cachedTranslationModel?.let { return it }
        return modelMutex.withLock {
            cachedTranslationModel?.let { return@withLock it }
            // Dedicated client prevents ON_DEVICE_CONTEXT_NANO caption translation from
            // evicting or contending with the reply suggestion KV prefix cache.
            (modelProvider?.invoke() ?: createClientWithPreference())
                .also { cachedTranslationModel = it }
        }
    }

    private fun invalidateTranslationModel() {
        val previousTranslation: GenerativeModel?
        synchronized(this) {
            previousTranslation = cachedTranslationModel
            cachedTranslationModel = null
            cachedTranslationAvailable = false
        }
        if ((previousTranslation != null) && (previousTranslation !== cachedModel)) {
            scope.launch {
                runCatching { previousTranslation.close() }
            }
        }
    }

    private suspend fun createClientWithPreference(): GenerativeModel {
        val fastClient = if (preferFastNpu) {
            runCatching {
                val fastConfig = GenerationConfig.Builder().apply {
                    modelConfig = ModelConfig.Builder().apply {
                        preference = ModelPreference.FAST
                        releaseStage = ModelReleaseStage.STABLE
                    }.build()
                }.build()
                Generation.getClient(fastConfig)
            }.getOrNull()
        } else {
            null
        }

        return if (fastClient != null) {
            val fastStatus = runCatching {
                withTimeoutOrNull(STATUS_TIMEOUT) { fastClient.checkStatus() }
            }.getOrNull() ?: FeatureStatus.UNAVAILABLE
            if (fastStatus != FeatureStatus.UNAVAILABLE) {
                if (fastStatus == FeatureStatus.AVAILABLE) {
                    cachedAvailable = true
                }
                fastClient
            } else {
                runCatching { fastClient.close() }
                Generation.getClient()
            }
        } else {
            Generation.getClient()
        }
    }

    private suspend fun supportsSystemInstruction(model: GenerativeModel): Boolean {
        cachedSupportsSystemPrompt?.let { return it }
        val supported = runCatching { model.isSystemPromptAvailable() }.getOrDefault(defaultValue = false)
        cachedSupportsSystemPrompt = supported
        return supported
    }

    private suspend fun supportsExplicitCaching(model: GenerativeModel): Boolean {
        cachedSupportsExplicitCaching?.let { return it }
        val supported = runCatching { model.isCachingFeatureAvailable() }.getOrDefault(defaultValue = false)
        cachedSupportsExplicitCaching = supported
        return supported
    }

    private suspend fun ensureExplicitPrefixCacheLocked(
        model: GenerativeModel,
        unifiedPrefix: String,
    ): String? {
        if (!supportsExplicitCaching(model)) return null
        val prefixHash = unifiedPrefix.hashCode()
        val currentName = activeCacheName
        if ((currentName != null) && (activeCachePrefixHash == prefixHash)) {
            return currentName
        }

        if (currentName != null) {
            runCatching { model.caches.delete(currentName) }
            activeCacheName = null
            activeCachePrefixHash = null
        }

        val targetName = "callator_ctx_${prefixHash.toUInt()}"
        val created = runCatching {
            withTimeoutOrNull(CACHE_CREATE_TIMEOUT) {
                model.caches.create(
                    createCachedContextRequest(targetName, PromptPrefix(unifiedPrefix)),
                )
            }
        }.getOrNull()

        return if (created != null) {
            activeCacheName = created.name
            activeCachePrefixHash = prefixHash
            created.name
        } else {
            null
        }
    }

    fun refreshStatusAsync() {
        scope.launch {
            refreshStatus()
        }
    }

    suspend fun refreshStatus(): OnDeviceAiStatus = withContext(Dispatchers.IO) {
        if (downloadJob?.isActive == true) {
            return@withContext _status.value
        }
        if (_status.value !is OnDeviceAiStatus.Available) {
            _status.value = OnDeviceAiStatus.Checking
        }
        val resolved = try {
            when (getOrCreateModel().checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    cachedAvailable = true
                    OnDeviceAiStatus.Available
                }
                FeatureStatus.DOWNLOADABLE -> {
                    cachedAvailable = false
                    OnDeviceAiStatus.Downloadable
                }
                FeatureStatus.DOWNLOADING -> {
                    cachedAvailable = false
                    OnDeviceAiStatus.Downloading(
                        totalBytes = null,
                        downloadedBytes = 0L,
                        waitingForDeviceConstraints = true,
                    )
                }

                else -> {
                    cachedAvailable = false
                    OnDeviceAiStatus.Unavailable
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            cachedAvailable = false
            OnDeviceAiStatus.Error(t.message ?: "Unable to check on-device AICore status")
        }
        _status.value = resolved
        resolved
    }

    suspend fun isAvailableNow(): Boolean = withContext(Dispatchers.IO) {
        if (cachedAvailable) return@withContext true
        try {
            val available = getOrCreateModel().checkStatus() == FeatureStatus.AVAILABLE
            cachedAvailable = available
            if (available && (_status.value !is OnDeviceAiStatus.Available)) {
                _status.value = OnDeviceAiStatus.Available
            }
            available
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
    }

    fun startDownload(forceRestart: Boolean = false) {
        if (downloadJob?.isActive == true) {
            if (!forceRestart) return
            downloadJob?.cancel()
        }
        downloadJob = scope.launch {
            downloadModel()
        }
    }

    suspend fun downloadModel(): OnDeviceAiStatus = withContext(Dispatchers.IO) {
        var stallHintJob: Job? = null
        try {
            val model = getOrCreateModel()
            when (model.checkStatus()) {
                FeatureStatus.AVAILABLE -> {
                    _status.value = OnDeviceAiStatus.Available
                    return@withContext OnDeviceAiStatus.Available
                }

                FeatureStatus.UNAVAILABLE -> {
                    _status.value = OnDeviceAiStatus.Unavailable
                    return@withContext OnDeviceAiStatus.Unavailable
                }
            }

            var knownTotalBytes: Long? = null
            var receivedAnyProgress = false
            var sawTerminalEvent = false
            _status.value = OnDeviceAiStatus.Downloading(totalBytes = null, downloadedBytes = 0L)

            stallHintJob = launch {
                kotlinx.coroutines.delay(12.seconds)
                if (!receivedAnyProgress) {
                    (_status.value as? OnDeviceAiStatus.Downloading)?.let { current ->
                        _status.value = current.copy(waitingForDeviceConstraints = true)
                    }
                }
            }

            model.download().collect { dlStatus ->
                when (dlStatus) {
                    is DownloadStatus.DownloadStarted -> {
                        knownTotalBytes = dlStatus.bytesToDownload
                        _status.value = OnDeviceAiStatus.Downloading(
                            totalBytes = knownTotalBytes,
                            downloadedBytes = 0L,
                        )
                    }

                    is DownloadStatus.DownloadProgress -> {
                        if (dlStatus.totalBytesDownloaded > 0L) {
                            receivedAnyProgress = true
                        }
                        _status.value = OnDeviceAiStatus.Downloading(
                            totalBytes = knownTotalBytes,
                            downloadedBytes = dlStatus.totalBytesDownloaded,
                            waitingForDeviceConstraints = false,
                        )
                    }

                    DownloadStatus.DownloadCompleted -> {
                        sawTerminalEvent = true
                        stallHintJob.cancel()
                        val resolved = when (model.checkStatus()) {
                            FeatureStatus.AVAILABLE -> OnDeviceAiStatus.Available
                            FeatureStatus.DOWNLOADABLE -> OnDeviceAiStatus.Downloadable
                            FeatureStatus.DOWNLOADING -> OnDeviceAiStatus.Downloading(
                                totalBytes = knownTotalBytes,
                                downloadedBytes = knownTotalBytes ?: 0L,
                                waitingForDeviceConstraints = true,
                            )
                            else -> OnDeviceAiStatus.Unavailable
                        }
                        _status.value = resolved
                    }

                    is DownloadStatus.DownloadFailed -> {
                        sawTerminalEvent = true
                        stallHintJob.cancel()
                        _status.value = OnDeviceAiStatus.Error(
                            dlStatus.e.message ?: "Gemini Nano download failed",
                        )
                    }
                }
            }

            stallHintJob.cancel()
            if (!sawTerminalEvent) {
                val postStatus = when (model.checkStatus()) {
                    FeatureStatus.AVAILABLE -> OnDeviceAiStatus.Available
                    FeatureStatus.UNAVAILABLE -> OnDeviceAiStatus.Unavailable
                    FeatureStatus.DOWNLOADABLE -> OnDeviceAiStatus.Error(
                        "AICore deferred the download. Check Wi-Fi/VPN or plug in charger and retry.",
                    )
                    FeatureStatus.DOWNLOADING -> OnDeviceAiStatus.Downloading(
                        totalBytes = knownTotalBytes,
                        downloadedBytes = (_status.value as? OnDeviceAiStatus.Downloading)?.downloadedBytes ?: 0L,
                        waitingForDeviceConstraints = true,
                    )
                    else -> OnDeviceAiStatus.Unavailable
                }
                _status.value = postStatus
            }
            _status.value
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val err = OnDeviceAiStatus.Error(t.message ?: "Gemini Nano download error")
            _status.value = err
            err
        } finally {
            stallHintJob?.cancel()
        }
    }

    /**
     * Pre-warms Gemini Nano in AICore memory and pre-populates the explicit KV prefix cache
     * for [userNotepad], [language], [tone], [callDirection], and [callIntention] before the
     * other speaker finishes talking.
     */
    fun warmupAsync(
        userNotepad: String = "",
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED,
        callIntention: String = "",
        callDirection: CallDirection = CallDirection.INCOMING,
    ) {
        if ((downloadJob?.isActive == true) || suggestionMutex.isLocked) {
            return
        }
        val unifiedPrefix = if (userNotepad.isNotBlank()) {
            ReplyPromptSupport.buildUnifiedPrefix(
                userNotepad = userNotepad,
                language = language,
                tone = tone,
                callIntention = callIntention,
                callDirection = callDirection,
                maxCombinedContextChars = ReplyPromptSupport.NANO_MAX_PREFIX_CONTEXT_CHARS,
            )
        } else {
            ""
        }
        val targetHash = unifiedPrefix.takeIf { it.isNotEmpty() }?.hashCode()
        if (hasWarmedUp && ((targetHash == null) || (lastWarmupPrefixHash == targetHash))) {
            return
        }

        warmupJob?.cancel()
        warmupJob = scope.launch {
            if ((downloadJob?.isActive == true) || suggestionMutex.isLocked) {
                return@launch
            }
            suggestionMutex.withLock {
                if (downloadJob?.isActive == true) return@withLock
                if (hasWarmedUp && ((targetHash == null) || (lastWarmupPrefixHash == targetHash))) {
                    return@withLock
                }
                try {
                    val model = getOrCreateModel()
                    if (!cachedAvailable) {
                        val status = withTimeoutOrNull(STATUS_TIMEOUT) { model.checkStatus() }
                        if (status != FeatureStatus.AVAILABLE) return@withLock
                        cachedAvailable = true
                        _status.value = OnDeviceAiStatus.Available
                    }
                    if (!hasWarmedUp) {
                        withTimeoutOrNull(WARMUP_TIMEOUT) {
                            model.warmup()
                        }
                        hasWarmedUp = true
                    }
                    if (unifiedPrefix.isNotEmpty()) {
                        ensureExplicitPrefixCacheLocked(model, unifiedPrefix)
                        lastWarmupPrefixHash = targetHash
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun buildSuggestionRequest(
        dynamicTurnsPrompt: String,
        unifiedPrefix: String,
        cachedContextName: String?,
        language: AiSuggestionLanguage,
        isOpeningTurn: Boolean = false,
    ): GenerateContentRequest {
        val builder = GenerateContentRequest.Builder(TextPart(dynamicTurnsPrompt))
        if (!cachedContextName.isNullOrBlank()) {
            builder.cachedContextName = cachedContextName
        } else {
            builder.promptPrefix = PromptPrefix(unifiedPrefix)
        }
        builder.temperature = 0.2f
        builder.maxOutputTokens = when (language) {
            AiSuggestionLanguage.BILINGUAL_IT_EN ->
                if (isOpeningTurn) MAX_OPENING_TOKENS_BILINGUAL else MAX_TOKENS_BILINGUAL
            AiSuggestionLanguage.ITALIAN_ONLY,
            AiSuggestionLanguage.ENGLISH_ONLY,
            -> if (isOpeningTurn) MAX_OPENING_TOKENS_SINGLE_LANGUAGE else MAX_TOKENS_SINGLE_LANGUAGE
        }
        builder.candidateCount = 1
        builder.enableThinking = false
        return builder.build()
    }

    suspend fun generateSuggestions(
        userNotepad: String,
        recentTurns: List<TranscriptTurnInput>,
        latestTurn: TranscriptTurnInput,
        language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        tone: AiSuggestionTone = AiSuggestionTone.BALANCED,
        callIntention: String = "",
        callDirection: CallDirection = CallDirection.INCOMING,
        isOpeningTurn: Boolean = false,
        bypassOpeningCache: Boolean = false,
        onPartialSuggestions: (List<ReplySuggestion>) -> Unit = {},
    ): SuggestionResult = withContext(Dispatchers.IO) {
        if (userNotepad.isBlank()) {
            return@withContext SuggestionResult.Error("Add your personal context in AI Notes first.")
        }

        val cleanIntention = callIntention.trim().take(ReplyPromptSupport.MAX_INTENTION_CHARS)
        val unifiedPrefix = ReplyPromptSupport.buildUnifiedPrefix(
            userNotepad = userNotepad,
            language = language,
            tone = tone,
            callIntention = cleanIntention,
            callDirection = callDirection,
            maxCombinedContextChars = ReplyPromptSupport.NANO_MAX_PREFIX_CONTEXT_CHARS,
        )
        val openingKey = if (isOpeningTurn) {
            OpeningCacheKey(
                prefixHash = unifiedPrefix.hashCode(),
                intention = cleanIntention,
                callDirection = callDirection,
                language = language,
                tone = tone,
            )
        } else {
            null
        }
        if ((openingKey != null) && !bypassOpeningCache) {
            val cachedOpening = synchronized(openingCacheLock) { openingCache[openingKey] }
            if (!cachedOpening.isNullOrEmpty()) {
                return@withContext SuggestionResult.Success(cachedOpening)
            }
        }

        if (downloadJob?.isActive == true) {
            return@withContext SuggestionResult.Error("On-device Gemini Nano is downloading via AICore.")
        }

        val remainingCooldown = cooldownUntilMs - System.currentTimeMillis()
        if (remainingCooldown > 0L) {
            return@withContext SuggestionResult.Error(
                "AICore is recovering from a slow response. Tap Suggest again in a moment.",
            )
        }

        // Cancel background warmup immediately so active call suggestion inference proceeds without waiting.
        warmupJob?.cancel()

        suggestionMutex.withLock {
            try {
                val model = getOrCreateModel()
                if (!cachedAvailable) {
                    val status = withTimeoutOrNull(STATUS_TIMEOUT) { model.checkStatus() }
                        ?: return@withLock SuggestionResult.Error(
                            "AICore is temporarily busy. Tap Suggest to retry.",
                        )
                    when (status) {
                        FeatureStatus.AVAILABLE -> {
                            cachedAvailable = true
                            _status.value = OnDeviceAiStatus.Available
                        }

                        FeatureStatus.DOWNLOADABLE -> {
                            _status.value = OnDeviceAiStatus.Downloadable
                            return@withLock SuggestionResult.Error(
                                "On-device Gemini Nano isn't downloaded yet. Open Settings to prepare it.",
                            )
                        }

                        FeatureStatus.DOWNLOADING -> {
                            _status.value = OnDeviceAiStatus.Downloading(totalBytes = null, downloadedBytes = 0L)
                            return@withLock SuggestionResult.Error(
                                "On-device Gemini Nano is still downloading via AICore.",
                            )
                        }

                        else -> {
                            _status.value = OnDeviceAiStatus.Unavailable
                            return@withLock SuggestionResult.Error(
                                "On-device Gemini Nano is unavailable on this device.",
                            )
                        }
                    }
                }

                val dynamicTurnsPrompt = if (isOpeningTurn) {
                    ReplyPromptSupport.buildOpeningPrompt(
                        callIntention = cleanIntention,
                        callDirection = callDirection,
                        includeCallContext = false,
                    )
                } else {
                    ReplyPromptSupport.buildTurnsPrompt(
                        recentTurns = recentTurns,
                        latestTurn = latestTurn,
                        callIntention = cleanIntention,
                        callDirection = callDirection,
                        includeCallContext = false,
                    )
                }
                val cachedContextName = ensureExplicitPrefixCacheLocked(model, unifiedPrefix)
                lastWarmupPrefixHash = unifiedPrefix.hashCode()

                val filterRoleReversed: (List<ReplySuggestion>) -> List<ReplySuggestion> = { list ->
                    val roleSafe = list.filterNot {
                        ReplyPromptSupport.isRoleReversedSuggestion(
                            suggestion = it,
                            userNotepad = userNotepad,
                            callDirection = callDirection,
                            callIntention = cleanIntention,
                        )
                    }
                    ReplyPromptSupport.prioritizeDirectStatements(
                        suggestions = roleSafe,
                        isOpeningTurn = isOpeningTurn,
                    )
                }
                val safePartialCallback: (List<ReplySuggestion>) -> Unit = { partialList ->
                    val safe = filterRoleReversed(partialList)
                    if (safe.isNotEmpty()) {
                        onPartialSuggestions(safe)
                    }
                }

                val streamed = runStreamedInference(
                    model = model,
                    unifiedPrefix = unifiedPrefix,
                    dynamicTurnsPrompt = dynamicTurnsPrompt,
                    cachedContextName = cachedContextName,
                    language = language,
                    isOpeningTurn = isOpeningTurn,
                    onPartialSuggestions = safePartialCallback,
                )

                val initialOutcome = if (streamed.cacheRejected && (cachedContextName != null)) {
                    activeCacheName = null
                    activeCachePrefixHash = null
                    runStreamedInference(
                        model = model,
                        unifiedPrefix = unifiedPrefix,
                        dynamicTurnsPrompt = dynamicTurnsPrompt,
                        cachedContextName = null,
                        language = language,
                        isOpeningTurn = isOpeningTurn,
                        onPartialSuggestions = safePartialCallback,
                    )
                } else {
                    streamed
                }

                val (finalSuggestions, timedOut, _, finalError) = if ((initialOutcome.error == null) && !initialOutcome.timedOut) {
                    val safeSuggestions = filterRoleReversed(initialOutcome.suggestions)
                    if (safeSuggestions.isEmpty() && initialOutcome.suggestions.isNotEmpty()) {
                        val correctionPrompt = buildString {
                            append(dynamicTurnsPrompt)
                            append("\n\nCRITICAL ROLE CORRECTION: Your previous draft answered as the business/staff. ")
                            append("YOU ARE THE FIRST-PERSON SPEAKER ('I'/'io') on this call")
                            if (cleanIntention.isNotBlank()) {
                                append(" (background goal: ")
                                append(cleanIntention)
                                append(')')
                            }
                            append(". Reply directly to OTHER SPEAKER JUST SAID without acting as staff.")
                        }
                        val retried = runStreamedInference(
                            model = model,
                            unifiedPrefix = unifiedPrefix,
                            dynamicTurnsPrompt = correctionPrompt,
                            cachedContextName = cachedContextName,
                            language = language,
                            isOpeningTurn = isOpeningTurn,
                            onPartialSuggestions = safePartialCallback,
                        )
                        if ((retried.error == null) && !retried.timedOut) {
                            retried.copy(suggestions = filterRoleReversed(retried.suggestions))
                        } else {
                            initialOutcome.copy(suggestions = emptyList())
                        }
                    } else {
                        initialOutcome.copy(suggestions = safeSuggestions)
                    }
                } else {
                    initialOutcome.copy(suggestions = filterRoleReversed(initialOutcome.suggestions))
                }

                finalError?.let { throw it }

                if (timedOut) {
                    if (finalSuggestions.isNotEmpty()) {
                        consecutiveTimeouts = 0
                        cooldownUntilMs = 0L
                        hasWarmedUp = true
                        return@withLock SuggestionResult.Success(finalSuggestions)
                    }
                    consecutiveTimeouts++
                    cooldownUntilMs = System.currentTimeMillis() + AICORE_TIMEOUT_COOLDOWN_MS
                    if (consecutiveTimeouts >= 2) {
                        consecutiveTimeouts = 0
                        invalidateCachedModel()
                    }
                    return@withLock SuggestionResult.Error(
                        "AICore took too long to respond. Tap Suggest to retry.",
                    )
                }

                consecutiveTimeouts = 0
                cooldownUntilMs = 0L
                hasWarmedUp = true

                if (finalSuggestions.isEmpty()) {
                    SuggestionResult.Error("On-device AI returned an empty suggestion.")
                } else {
                    if (openingKey != null) {
                        synchronized(openingCacheLock) {
                            openingCache[openingKey] = finalSuggestions
                        }
                    }
                    SuggestionResult.Success(finalSuggestions)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                cachedAvailable = false
                if (isBinderOrServiceFailure(t)) {
                    cooldownUntilMs = System.currentTimeMillis() + AICORE_TIMEOUT_COOLDOWN_MS
                    invalidateCachedModel()
                }
                SuggestionResult.Error(t.message ?: "On-device suggestion failed")
            }
        }
    }

    private data class StreamedOutcome(
        val suggestions: List<ReplySuggestion>,
        val timedOut: Boolean,
        val cacheRejected: Boolean = false,
        val error: Throwable? = null,
    )

    private suspend fun runStreamedInference(
        model: GenerativeModel,
        unifiedPrefix: String,
        dynamicTurnsPrompt: String,
        cachedContextName: String?,
        language: AiSuggestionLanguage,
        isOpeningTurn: Boolean = false,
        onPartialSuggestions: (List<ReplySuggestion>) -> Unit,
    ): StreamedOutcome {
        val request = buildSuggestionRequest(
            dynamicTurnsPrompt = dynamicTurnsPrompt,
            unifiedPrefix = unifiedPrefix,
            cachedContextName = cachedContextName,
            language = language,
            isOpeningTurn = isOpeningTurn,
        )
        val buffer = StringBuilder()
        var lastEmitted = emptyList<ReplySuggestion>()
        var streamError: Throwable? = null

        val completed = withTimeoutOrNull(INFERENCE_TIMEOUT) {
            try {
                model.generateContentStream(request).collect { chunk ->
                    val piece = chunk.candidates.firstOrNull()?.text.orEmpty()
                    if (piece.isNotEmpty()) {
                        buffer.append(piece)
                        val partial = ReplyPromptSupport.parseSuggestions(
                            rawText = buffer.toString(),
                            language = language,
                            isFinal = false,
                        )
                        if (partial.isNotEmpty() && (partial != lastEmitted)) {
                            lastEmitted = partial
                            onPartialSuggestions(partial)
                        }
                    }
                }
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                streamError = t
                false
            }
        }

        val err = streamError
        if (err != null) {
            val isCacheError = (cachedContextName != null) && isCacheRelatedFailure(err)
            return StreamedOutcome(
                suggestions = emptyList(),
                timedOut = false,
                cacheRejected = isCacheError,
                error = if (isCacheError) null else err,
            )
        }

        val rawText = buffer.toString()
        val parsed = ReplyPromptSupport.parseSuggestions(
            rawText = rawText,
            language = language,
            isFinal = true,
        ).ifEmpty {
            parseFallbackLines(rawText, language)
        }

        return StreamedOutcome(
            suggestions = parsed,
            timedOut = completed == null,
        )
    }

    suspend fun translateToEnglish(
        italianText: String,
        contextNote: String = "",
    ): String? = withContext(Dispatchers.IO) {
        val trimmedInput = italianText.trim()
        if (trimmedInput.isEmpty()) return@withContext ""
        if (downloadJob?.isActive == true) return@withContext null
        if (System.currentTimeMillis() < cooldownUntilMs) return@withContext null

        translationMutex.withLock {
            try {
                val model = getOrCreateTranslationModel()
                if (!cachedTranslationAvailable) {
                    val status = withTimeoutOrNull(STATUS_TIMEOUT) { model.checkStatus() }
                    if (status != FeatureStatus.AVAILABLE) {
                        return@withLock null
                    }
                    cachedTranslationAvailable = true
                }

                val baseInstruction = "Translate the caller's Italian speech into accurate, natural English. " +
                    "Output ONLY the English translation without quotes, labels, or explanations."
                val trimmedContext = contextNote.trim()
                val supportsSystemInstruction = supportsSystemInstruction(model)

                val builder = if (supportsSystemInstruction) {
                    GenerateContentRequest.Builder(
                        SystemInstruction(baseInstruction),
                        TextPart(trimmedInput),
                    ).apply {
                        if (trimmedContext.isNotEmpty()) {
                            promptPrefix = PromptPrefix(
                                "Reference context (for names/terms only): ${trimmedContext.take(600)}\n\n",
                            )
                        }
                    }
                } else {
                    val inlinePrefix = buildString {
                        append(baseInstruction)
                        if (trimmedContext.isNotEmpty()) {
                            append("\nReference context (for names/terms only): ")
                            append(trimmedContext.take(600))
                        }
                        append("\n\n")
                    }
                    GenerateContentRequest.Builder(
                        TextPart("Italian: $trimmedInput"),
                    ).apply {
                        promptPrefix = PromptPrefix(inlinePrefix)
                    }
                }
                builder.temperature = 0.1f
                builder.maxOutputTokens = 128
                builder.candidateCount = 1
                builder.enableThinking = false

                val response = withTimeoutOrNull(TRANSLATE_TIMEOUT) {
                    model.generateContent(builder.build())
                } ?: return@withLock null

                response.candidates.firstOrNull()?.text
                    ?.trim()
                    ?.removePrefix("\"")
                    ?.removeSuffix("\"")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (isBinderOrServiceFailure(t)) {
                    invalidateTranslationModel()
                }
                null
            }
        }
    }

    suspend fun tryRefineCallTranslation(
        italianText: String,
        mlKitDraftEnglish: String,
        recentItalianTurns: List<String> = emptyList(),
        contextNote: String = "",
    ): String? = withContext(Dispatchers.IO) {
        val trimmedIt = italianText.trim()
        val trimmedDraft = mlKitDraftEnglish.trim()
        if (trimmedIt.isEmpty() || trimmedDraft.isEmpty()) return@withContext null
        if (downloadJob?.isActive == true) return@withContext null
        if (System.currentTimeMillis() < cooldownUntilMs) return@withContext null
        if (suggestionMutex.isLocked || !translationMutex.tryLock()) return@withContext null

        try {
            val model = getOrCreateTranslationModel()
            if (!cachedTranslationAvailable) {
                val status = withTimeoutOrNull(STATUS_TIMEOUT) { model.checkStatus() }
                if (status != FeatureStatus.AVAILABLE) {
                    return@withContext null
                }
                cachedTranslationAvailable = true
            }

            val baseInstruction = "Refine the draft English translation of an active Italian phone call into accurate, " +
                "natural English using the conversation context. Output ONLY the improved English translation."
            val trimmedContext = contextNote.trim()
            val supportsSystemInstruction = supportsSystemInstruction(model)
            val turnContent = buildString {
                if (recentItalianTurns.isNotEmpty()) {
                    append("Previous caller lines: ")
                    append(recentItalianTurns.takeLast(2).joinToString(" / ") { it.trim().take(120) })
                    append("\n")
                }
                append("Italian: ").append(trimmedIt.take(280)).append("\n")
                append("Draft English: ").append(trimmedDraft.take(280))
            }

            val builder = if (supportsSystemInstruction) {
                GenerateContentRequest.Builder(
                    SystemInstruction(baseInstruction),
                    TextPart(turnContent),
                ).apply {
                    if (trimmedContext.isNotEmpty()) {
                        promptPrefix = PromptPrefix(
                            "Call context (names/terms only): ${trimmedContext.take(600)}\n\n",
                        )
                    }
                }
            } else {
                val inlinePrefix = buildString {
                    append(baseInstruction)
                    if (trimmedContext.isNotEmpty()) {
                        append("\nCall context (names/terms only): ")
                        append(trimmedContext.take(600))
                    }
                    append("\n\n")
                }
                GenerateContentRequest.Builder(
                    TextPart(turnContent),
                ).apply {
                    promptPrefix = PromptPrefix(inlinePrefix)
                }
            }
            builder.temperature = 0.1f
            builder.maxOutputTokens = 72
            builder.candidateCount = 1
            builder.enableThinking = false

            val response = withTimeoutOrNull(REFINE_TIMEOUT) {
                model.generateContent(builder.build())
            } ?: return@withContext null

            val refined = response.candidates.firstOrNull()?.text
                ?.trim()
                ?.removePrefix("\"")
                ?.removeSuffix("\"")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return@withContext null

            // Guard against runaway/meta generations; fall back cleanly to ML Kit draft.
            if (refined.length > ((trimmedDraft.length * 2.5) + 40).toInt()) {
                return@withContext null
            }
            refined
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            if (isBinderOrServiceFailure(t)) {
                invalidateTranslationModel()
            }
            null
        } finally {
            translationMutex.unlock()
        }
    }

    private fun isCacheRelatedFailure(t: Throwable): Boolean {
        val msg = t.message?.lowercase().orEmpty()
        return msg.contains("cache") || msg.contains("context") || msg.contains("not found")
    }

    private fun isBinderOrServiceFailure(t: Throwable): Boolean {
        if ((t is DeadObjectException) || (t is RemoteException)) return true
        val msg = t.message?.lowercase().orEmpty()
        return msg.contains("not responding") ||
            msg.contains("binder") ||
            msg.contains("dead") ||
            msg.contains("ipc") ||
            msg.contains("service") ||
            msg.contains("closed")
    }

    internal companion object {
        private val INFERENCE_TIMEOUT = 8_000.milliseconds
        private val TRANSLATE_TIMEOUT = 4_500.milliseconds
        private val REFINE_TIMEOUT = 3_500.milliseconds
        private val WARMUP_TIMEOUT = 4_000.milliseconds
        private val CACHE_CREATE_TIMEOUT = 2_500.milliseconds
        private val STATUS_TIMEOUT = 3_000.milliseconds
        private const val AICORE_TIMEOUT_COOLDOWN_MS = 2_500L
        private const val MAX_TOKENS_BILINGUAL = 128
        private const val MAX_OPENING_TOKENS_BILINGUAL = 152
        private const val MAX_TOKENS_SINGLE_LANGUAGE = 80
        private const val MAX_OPENING_TOKENS_SINGLE_LANGUAGE = 96
        private const val MAX_OPENING_CACHE_ENTRIES = 12

        internal fun buildCacheablePrefix(
            userNotepad: String,
            systemPrompt: String,
            supportsSystemInstruction: Boolean,
        ): String {
            val notepadPrefix = "${ReplyPromptSupport.buildNotepadPrefix(userNotepad)}\n\n"
            return if (supportsSystemInstruction) {
                notepadPrefix
            } else {
                "$systemPrompt\n\n$notepadPrefix"
            }
        }

        /**
         * Fallback parser in case a compact on-device model replies with plain lines
         * rather than structured lines or JSON.
         */
        internal fun parseFallbackLines(
            rawText: String,
            language: AiSuggestionLanguage = AiSuggestionLanguage.BILINGUAL_IT_EN,
        ): List<ReplySuggestion> = ReplyPromptSupport.parseLineFormattedSuggestions(
            rawText = rawText
                .replace("```json", "")
                .replace("```", "")
                .trim(),
            language = language,
        )
    }
}
