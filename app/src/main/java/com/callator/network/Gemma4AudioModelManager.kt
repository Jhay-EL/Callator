package com.callator.network

import android.content.Context
import android.net.Uri
import android.util.Log
import com.callator.audio.PcmAudioUtils
import com.callator.shizuku.EdgeGalleryModelCandidate
import com.callator.shizuku.ShizukuAudioBridge
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

sealed interface Gemma4ModelStatus {
    data object Checking : Gemma4ModelStatus
    data class NotDownloaded(
        val edgeGalleryCandidate: EdgeGalleryModelCandidate? = null,
    ) : Gemma4ModelStatus

    data class Transferring(
        val summary: String,
        val transferredBytes: Long,
        val totalBytes: Long?,
    ) : Gemma4ModelStatus

    data class ReadyOnDisk(val modelSizeBytes: Long) : Gemma4ModelStatus
    data class Initializing(val modelSizeBytes: Long) : Gemma4ModelStatus
    data class WarmReady(
        val backendLabel: String,
        val modelSizeBytes: Long,
    ) : Gemma4ModelStatus

    data class Error(
        val message: String,
        val edgeGalleryCandidate: EdgeGalleryModelCandidate? = null,
    ) : Gemma4ModelStatus
}

interface Gemma4ConversationHandle : AutoCloseable {
    fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String>
    fun streamAudioPrompt(
        wavBytes: ByteArray,
        prompt: String,
        maxOutputTokens: Int,
    ): Flow<String> = streamAudioPrompt(wavBytes, prompt)
    fun streamTextPrompt(
        prompt: String,
        maxOutputTokens: Int = Gemma4AudioModelManager.MAX_TURN_OUTPUT_TOKENS,
    ): Flow<String> = emptyFlow()
}

interface Gemma4EngineHandle : AutoCloseable {
    val backendLabel: String
    val isInitialized: Boolean
    fun createConversation(systemInstruction: String): Gemma4ConversationHandle
}

private class LiteRtGemma4ConversationHandle(
    private val conversation: Conversation,
) : Gemma4ConversationHandle {
    override fun streamAudioPrompt(wavBytes: ByteArray, prompt: String): Flow<String> =
        streamAudioPrompt(
            wavBytes = wavBytes,
            prompt = prompt,
            maxOutputTokens = Gemma4AudioModelManager.MAX_TURN_OUTPUT_TOKENS,
        )

    override fun streamAudioPrompt(
        wavBytes: ByteArray,
        prompt: String,
        maxOutputTokens: Int,
    ): Flow<String> {
        val contents = if (prompt.isBlank()) {
            Contents.of(Content.AudioBytes(wavBytes))
        } else {
            Contents.of(
                Content.AudioBytes(wavBytes),
                Content.Text(prompt),
            )
        }
        return conversation.sendMessageAsync(
            contents = contents,
            maxOutputToken = maxOutputTokens,
            thinkingConfig = ThinkingConfig(enableThinking = false),
        ).map { message -> extractVisibleText(message) }
    }

    override fun streamTextPrompt(prompt: String, maxOutputTokens: Int): Flow<String> {
        return conversation.sendMessageAsync(
            contents = Contents.of(Content.Text(prompt)),
            maxOutputToken = maxOutputTokens,
            thinkingConfig = ThinkingConfig(enableThinking = false),
        ).map { message -> extractVisibleText(message) }
    }

    override fun close() {
        runCatching { conversation.close() }
    }

    private fun extractVisibleText(message: Message): String {
        return message.contents.contents
            .filterIsInstance<Content.Text>()
            .joinToString(separator = "") { it.text }
    }
}

private class LiteRtGemma4EngineHandle(
    private val engine: Engine,
    override val backendLabel: String,
) : Gemma4EngineHandle {
    override val isInitialized: Boolean
        get() = engine.isInitialized()

    override fun createConversation(systemInstruction: String): Gemma4ConversationHandle {
        val config = ConversationConfig(
            systemInstruction = Contents.of(systemInstruction),
            samplerConfig = SamplerConfig(
                topK = 1,
                topP = 1.0,
                temperature = 0.0,
            ),
            maxOutputToken = Gemma4AudioModelManager.MAX_TURN_OUTPUT_TOKENS,
        )
        return LiteRtGemma4ConversationHandle(engine.createConversation(config))
    }

    override fun close() {
        runCatching { engine.close() }
    }
}

/**
 * Manages the Gemma-4-E2B-it `.litertlm` model on disk (import from Edge Gallery / file picker
 * or resumable download), early initialization when a call starts ringing/dialing, and
 * 5-minute warm retention after the call finishes.
 */
class Gemma4AudioModelManager(
    private val context: Context,
    private val shizukuAudioBridge: ShizukuAudioBridge? = null,
    private val idleReleaseDelay: Duration = DEFAULT_IDLE_RELEASE_DELAY,
    private val minValidModelBytes: Long = MIN_VALID_MODEL_BYTES,
    private val engineFactory: (modelFile: File, cacheDir: File, preferGpu: Boolean) -> Gemma4EngineHandle =
        { modelFile, cacheDir, preferGpu -> createLiteRtEngine(modelFile, cacheDir, preferGpu) },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    private val _status = MutableStateFlow<Gemma4ModelStatus>(Gemma4ModelStatus.Checking)
    val status: StateFlow<Gemma4ModelStatus> = _status.asStateFlow()

    private var activeEngine: Gemma4EngineHandle? = null
    private var initDeferred: Deferred<Result<Gemma4EngineHandle>>? = null
    private var transferJob: Job? = null
    private var refreshJob: Job? = null
    private var idleReleaseJob: Job? = null

    val modelFile: File
        get() = File(File(context.filesDir, MODELS_DIR), MODEL_FILENAME)

    private val cacheDir: File
        get() = File(context.cacheDir, CACHE_SUBDIR).apply { mkdirs() }

    fun isModelAvailableOnDisk(): Boolean {
        val f = modelFile
        return f.exists() && f.isFile && (f.length() >= minValidModelBytes)
    }

    fun isEngineWarm(): Boolean = synchronized(stateLock) {
        activeEngine?.isInitialized == true
    }

    fun refreshStatusAsync(force: Boolean = false) {
        synchronized(stateLock) {
            if (transferJob?.isActive == true) return
            if (!force && (refreshJob?.isActive == true)) return
            refreshJob?.cancel()
            refreshJob = scope.launch { refreshStatus() }
        }
    }

    suspend fun refreshStatus(): Gemma4ModelStatus = withContext(Dispatchers.IO) {
        synchronized(stateLock) {
            if (transferJob?.isActive == true) return@withContext _status.value
            val warm = activeEngine
            if ((warm != null) && warm.isInitialized) {
                val warmStatus = Gemma4ModelStatus.WarmReady(
                    backendLabel = warm.backendLabel,
                    modelSizeBytes = modelFile.length(),
                )
                _status.value = warmStatus
                return@withContext warmStatus
            }
            if (initDeferred?.isActive == true) {
                val initStatus = Gemma4ModelStatus.Initializing(modelFile.length())
                _status.value = initStatus
                return@withContext initStatus
            }
        }

        val resolved = if (isModelAvailableOnDisk()) {
            Gemma4ModelStatus.ReadyOnDisk(modelFile.length())
        } else {
            val edgeCandidate = runCatching { shizukuAudioBridge?.findEdgeGalleryGemma4Model() }.getOrNull()
            Gemma4ModelStatus.NotDownloaded(edgeGalleryCandidate = edgeCandidate)
        }
        _status.value = resolved
        resolved
    }

    fun cancelIdleRelease() {
        synchronized(stateLock) {
            idleReleaseJob?.cancel()
            idleReleaseJob = null
        }
    }

    fun scheduleIdleRelease() {
        synchronized(stateLock) {
            if (activeEngine == null) return
            idleReleaseJob?.cancel()
            idleReleaseJob = scope.launch {
                delay(idleReleaseDelay)
                unloadEngine()
            }
        }
    }

    fun unloadEngine() {
        val toClose: Gemma4EngineHandle?
        val pendingInit: Deferred<Result<Gemma4EngineHandle>>?
        synchronized(stateLock) {
            idleReleaseJob?.cancel()
            idleReleaseJob = null
            pendingInit = initDeferred
            initDeferred = null
            toClose = activeEngine
            activeEngine = null
        }
        pendingInit?.cancel()
        if (toClose != null) {
            Log.i(TAG, "Closing Gemma-4-E2B engine (${toClose.backendLabel})")
            runCatching { toClose.close() }
        }
        refreshStatusAsync(force = true)
    }

    fun ensureInitializedAsync(preferGpu: Boolean = true): Deferred<Result<Gemma4EngineHandle>> {
        synchronized(stateLock) {
            idleReleaseJob?.cancel()
            idleReleaseJob = null

            val existing = activeEngine
            if ((existing != null) && existing.isInitialized) {
                _status.value = Gemma4ModelStatus.WarmReady(
                    backendLabel = existing.backendLabel,
                    modelSizeBytes = modelFile.length(),
                )
                return CompletableDeferred(Result.success(existing))
            }

            val inFlight = initDeferred
            if ((inFlight != null) && inFlight.isActive) {
                return inFlight
            }

            if (!isModelAvailableOnDisk()) {
                val missing = IllegalStateException("Gemma-4-E2B model file is not downloaded yet.")
                return CompletableDeferred(Result.failure(missing))
            }

            val fileSize = modelFile.length()
            _status.value = Gemma4ModelStatus.Initializing(fileSize)
            val deferred = CompletableDeferred<Result<Gemma4EngineHandle>>()
            initDeferred = deferred

            scope.launch {
                val startMs = System.currentTimeMillis()
                val result = try {
                    val handle = engineFactory(modelFile, cacheDir, preferGpu)
                    Result.success(handle)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to initialize Gemma-4-E2B engine", t)
                    Result.failure(t)
                }

                synchronized(stateLock) {
                    if (initDeferred === deferred) {
                        initDeferred = null
                    }
                    result.onSuccess { handle ->
                        activeEngine = handle
                        _status.value = Gemma4ModelStatus.WarmReady(
                            backendLabel = handle.backendLabel,
                            modelSizeBytes = modelFile.length(),
                        )
                        val elapsedMs = System.currentTimeMillis() - startMs
                        Log.i(TAG, "Gemma-4-E2B initialized (${handle.backendLabel}) in ${elapsedMs}ms")
                    }.onFailure { err ->
                        _status.value = Gemma4ModelStatus.Error(
                            message = err.message ?: "Failed to initialize Gemma-4-E2B engine",
                        )
                    }
                }
                deferred.complete(result)
            }
            return deferred
        }
    }

    fun importFromEdgeGalleryAsync(onModelAvailable: (() -> Unit)? = null) {
        val bridge = shizukuAudioBridge ?: run {
            _status.value = Gemma4ModelStatus.Error("Shizuku is required to import from Edge Gallery.")
            return
        }
        synchronized(stateLock) {
            if (transferJob?.isActive == true) return
            transferJob = scope.launch {
                try {
                    _status.value = Gemma4ModelStatus.Transferring(
                        summary = "Locating Gemma 4 E2B in Edge Gallery...",
                        transferredBytes = 0L,
                        totalBytes = null,
                    )
                    val candidate = bridge.findEdgeGalleryGemma4Model()
                        ?: throw IOException("No Gemma-4-E2B .litertlm model found in Edge Gallery storage.")

                    _status.value = Gemma4ModelStatus.Transferring(
                        summary = "Importing Gemma 4 E2B from Edge Gallery...",
                        transferredBytes = 0L,
                        totalBytes = candidate.sizeBytes,
                    )

                    val copyRes = bridge.importModelFromPath(
                        sourcePath = candidate.path,
                        destinationFile = modelFile,
                        expectedTotalBytes = candidate.sizeBytes,
                    ) { copied, total ->
                        _status.value = Gemma4ModelStatus.Transferring(
                            summary = "Importing Gemma 4 E2B from Edge Gallery...",
                            transferredBytes = copied,
                            totalBytes = total,
                        )
                    }
                    copyRes.getOrThrow()
                    _status.value = Gemma4ModelStatus.ReadyOnDisk(modelFile.length())
                    onModelAvailable?.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val edgeCandidate = runCatching { bridge.findEdgeGalleryGemma4Model() }.getOrNull()
                    _status.value = Gemma4ModelStatus.Error(
                        message = t.message ?: "Edge Gallery import failed",
                        edgeGalleryCandidate = edgeCandidate,
                    )
                }
            }
        }
    }

    fun importFromUriAsync(uri: Uri, onModelAvailable: (() -> Unit)? = null) {
        synchronized(stateLock) {
            if (transferJob?.isActive == true) return
            transferJob = scope.launch {
                val dest = modelFile
                val partFile = File(dest.parentFile, "${dest.name}.part")
                try {
                    dest.parentFile?.mkdirs()
                    val resolver = context.contentResolver
                    val totalBytes = resolver.openAssetFileDescriptor(uri, "r")?.use { afd ->
                        afd.length.takeIf { it > 0L }
                    }
                    _status.value = Gemma4ModelStatus.Transferring(
                        summary = "Importing Gemma 4 E2B file...",
                        transferredBytes = 0L,
                        totalBytes = totalBytes,
                    )

                    var copied = 0L
                    var lastReport = 0L
                    val buffer = ByteArray(TRANSFER_BUFFER_BYTES)
                    resolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(partFile).use { output ->
                            while (isActive) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                if ((copied - lastReport) >= PROGRESS_EMIT_STEP_BYTES) {
                                    lastReport = copied
                                    _status.value = Gemma4ModelStatus.Transferring(
                                        summary = "Importing Gemma 4 E2B file...",
                                        transferredBytes = copied,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                            output.flush()
                        }
                    } ?: throw IOException("Unable to read selected file")

                    if (copied < MIN_VALID_MODEL_BYTES) {
                        partFile.delete()
                        throw IOException("Selected file is too small to be Gemma-4-E2B ($copied bytes).")
                    }
                    if (dest.exists()) dest.delete()
                    if (!partFile.renameTo(dest)) {
                        partFile.copyTo(dest, overwrite = true)
                        partFile.delete()
                    }
                    _status.value = Gemma4ModelStatus.ReadyOnDisk(dest.length())
                    onModelAvailable?.invoke()
                } catch (ce: CancellationException) {
                    partFile.delete()
                    throw ce
                } catch (t: Throwable) {
                    partFile.delete()
                    val edgeCandidate = runCatching { shizukuAudioBridge?.findEdgeGalleryGemma4Model() }.getOrNull()
                    _status.value = Gemma4ModelStatus.Error(
                        message = t.message ?: "Model file import failed",
                        edgeGalleryCandidate = edgeCandidate,
                    )
                }
            }
        }
    }

    fun downloadModelAsync(onModelAvailable: (() -> Unit)? = null) {
        synchronized(stateLock) {
            if (transferJob?.isActive == true) return
            transferJob = scope.launch {
                val dest = modelFile
                val partFile = File(dest.parentFile, "${dest.name}.part")
                try {
                    dest.parentFile?.mkdirs()
                    val existingBytes = if (partFile.exists()) partFile.length() else 0L
                    _status.value = Gemma4ModelStatus.Transferring(
                        summary = "Connecting to Hugging Face...",
                        transferredBytes = existingBytes,
                        totalBytes = EXPECTED_MODEL_BYTES,
                    )

                    val conn = (URL(MODEL_DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 20_000
                        readTimeout = 30_000
                        instanceFollowRedirects = true
                        if (existingBytes > 0L) {
                            setRequestProperty("Range", "bytes=$existingBytes-")
                        }
                    }

                    val code = conn.responseCode
                    val resuming = (code == HttpURLConnection.HTTP_PARTIAL) && (existingBytes > 0L)
                    if (!resuming && (code != HttpURLConnection.HTTP_OK)) {
                        throw IOException("Download failed with HTTP $code")
                    }

                    val contentLen = conn.contentLengthLong.takeIf { it > 0L }
                    val totalBytes = when {
                        resuming && (contentLen != null) -> existingBytes + contentLen
                        contentLen != null -> contentLen
                        else -> EXPECTED_MODEL_BYTES
                    }

                    var downloaded = if (resuming) existingBytes else 0L
                    var lastReport = downloaded
                    val buf = ByteArray(TRANSFER_BUFFER_BYTES)

                    conn.inputStream.use { input ->
                        FileOutputStream(partFile, resuming).use { output ->
                            while (isActive) {
                                val read = input.read(buf)
                                if (read <= 0) break
                                output.write(buf, 0, read)
                                downloaded += read
                                if ((downloaded - lastReport) >= PROGRESS_EMIT_STEP_BYTES) {
                                    lastReport = downloaded
                                    _status.value = Gemma4ModelStatus.Transferring(
                                        summary = "Downloading Gemma 4 E2B...",
                                        transferredBytes = downloaded,
                                        totalBytes = totalBytes,
                                    )
                                }
                            }
                            output.flush()
                        }
                    }

                    if (downloaded < MIN_VALID_MODEL_BYTES) {
                        throw IOException("Downloaded model incomplete ($downloaded bytes).")
                    }
                    if (dest.exists()) dest.delete()
                    if (!partFile.renameTo(dest)) {
                        partFile.copyTo(dest, overwrite = true)
                        partFile.delete()
                    }
                    _status.value = Gemma4ModelStatus.ReadyOnDisk(dest.length())
                    onModelAvailable?.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    val edgeCandidate = runCatching { shizukuAudioBridge?.findEdgeGalleryGemma4Model() }.getOrNull()
                    _status.value = Gemma4ModelStatus.Error(
                        message = t.message ?: "Model download failed",
                        edgeGalleryCandidate = edgeCandidate,
                    )
                }
            }
        }
    }

    fun cancelTransfer() {
        synchronized(stateLock) {
            transferJob?.cancel()
            transferJob = null
        }
        refreshStatusAsync(force = true)
    }

    fun deleteModel() {
        cancelTransfer()
        unloadEngine()
        val dest = modelFile
        val part = File(dest.parentFile, "${dest.name}.part")
        runCatching { dest.delete() }
        runCatching { part.delete() }
        refreshStatusAsync(force = true)
    }

    fun createLiveTranslator(preferGpu: Boolean = true): LiveCallTranslator =
        Gemma4LiveTranslatorClient(modelManager = this, preferGpu = preferGpu)

    fun createReplySuggestionClient(preferGpu: Boolean = true): Gemma4ReplySuggestionClient =
        Gemma4ReplySuggestionClient(modelManager = this, preferGpu = preferGpu)

    internal companion object {
        const val TAG = "Gemma4ModelMgr"
        const val MODELS_DIR = "local_models"
        const val MODEL_FILENAME = "gemma-4-E2B-it.litertlm"
        const val CACHE_SUBDIR = "gemma4_litert_cache"
        const val MODEL_DOWNLOAD_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
        const val EXPECTED_MODEL_BYTES = 2_588_147_712L
        const val MIN_VALID_MODEL_BYTES = 500L * 1024L * 1024L
        const val TRANSFER_BUFFER_BYTES = 256 * 1024
        const val PROGRESS_EMIT_STEP_BYTES = 4L * 1024L * 1024L
        const val MAX_TURN_OUTPUT_TOKENS = 160
        val DEFAULT_IDLE_RELEASE_DELAY: Duration = 5.minutes

        private fun createLiteRtEngine(
            modelFile: File,
            cacheDir: File,
            preferGpu: Boolean,
        ): Gemma4EngineHandle {
            if (preferGpu) {
                try {
                    val gpuConfig = EngineConfig(
                        modelPath = modelFile.absolutePath,
                        backend = Backend.GPU(),
                        audioBackend = Backend.CPU(),
                        maxNumTokens = 1024,
                        cacheDir = cacheDir.absolutePath,
                    )
                    val engine = Engine(gpuConfig)
                    engine.initialize()
                    warmAudioSubnetwork(engine)
                    return LiteRtGemma4EngineHandle(engine, backendLabel = "GPU + CPU Audio")
                } catch (gpuErr: Throwable) {
                    Log.w(TAG, "GPU init failed for Gemma-4-E2B, falling back to CPU", gpuErr)
                }
            }

            val cpuConfig = EngineConfig(
                modelPath = modelFile.absolutePath,
                backend = Backend.CPU(),
                audioBackend = Backend.CPU(),
                maxNumTokens = 1024,
                cacheDir = cacheDir.absolutePath,
            )
            val cpuEngine = Engine(cpuConfig)
            cpuEngine.initialize()
            warmAudioSubnetwork(cpuEngine)
            return LiteRtGemma4EngineHandle(cpuEngine, backendLabel = "CPU + CPU Audio")
        }

        private fun warmAudioSubnetwork(engine: Engine) {
            runCatching {
                val warmStartMs = System.currentTimeMillis()
                val silentWav = PcmAudioUtils.wrapPcm16AsWav(ByteArray((16_000 * 2) / 5))
                engine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of("Reply OK."),
                        samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 0.0),
                        maxOutputToken = 4,
                    ),
                ).use { conv ->
                    conv.sendMessage(
                        contents = Contents.of(
                            Content.AudioBytes(silentWav),
                            Content.Text("OK"),
                        ),
                        thinkingConfig = ThinkingConfig(enableThinking = false),
                    )
                }
                Log.i(TAG, "Warmed Gemma-4 audio encoder + KV in ${System.currentTimeMillis() - warmStartMs}ms")
            }.onFailure { err ->
                Log.w(TAG, "Audio encoder pre-warm skipped: ${err.message}")
            }
        }
    }
}
