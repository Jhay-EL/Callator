package com.callator.network

import android.content.Context
import android.util.Log
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

sealed interface ParakeetModelStatus {
    data object Checking : ParakeetModelStatus
    data object NotInstalled : ParakeetModelStatus
    data class Downloading(
        val fileLabel: String,
        val downloadedBytes: Long,
        val totalBytes: Long?,
        val fileIndex: Int,
        val totalFiles: Int,
    ) : ParakeetModelStatus

    data class ReadyOnDisk(val totalSizeBytes: Long) : ParakeetModelStatus
    data class Initializing(val totalSizeBytes: Long) : ParakeetModelStatus
    data class WarmReady(val totalSizeBytes: Long) : ParakeetModelStatus
    data class Error(val message: String) : ParakeetModelStatus
}

interface ParakeetVadHandle : AutoCloseable {
    fun acceptWaveform(samples: FloatArray)
    fun isSpeechDetected(): Boolean
    fun empty(): Boolean
    fun popSegmentSamples(): FloatArray
    fun flush()
    fun reset()
}

interface ParakeetEngineHandle : AutoCloseable {
    val isInitialized: Boolean
    fun transcribe(samples: FloatArray, sampleRate: Int = 16_000): String
    fun createVad(): ParakeetVadHandle
}

private class SherpaVadHandle(
    private val vad: Vad,
) : ParakeetVadHandle {
    override fun acceptWaveform(samples: FloatArray) {
        vad.acceptWaveform(samples)
    }

    override fun isSpeechDetected(): Boolean = vad.isSpeechDetected()

    override fun empty(): Boolean = vad.empty()

    override fun popSegmentSamples(): FloatArray {
        val seg = vad.front()
        vad.pop()
        return seg.samples
    }

    override fun flush() {
        vad.flush()
    }

    override fun reset() {
        vad.reset()
    }

    override fun close() {
        runCatching { vad.release() }
    }
}

private class SherpaParakeetEngineHandle(
    private val recognizer: OfflineRecognizer,
    private val sileroVadModelPath: String,
) : ParakeetEngineHandle {
    @Volatile
    private var open: Boolean = true

    override val isInitialized: Boolean
        get() = open

    override fun transcribe(samples: FloatArray, sampleRate: Int): String {
        if (!open || samples.isEmpty()) return ""
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, sampleRate)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            runCatching { stream.release() }
        }
    }

    override fun createVad(): ParakeetVadHandle {
        val vadConfig = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = sileroVadModelPath,
                threshold = 0.45f,
                minSilenceDuration = 0.38f,
                minSpeechDuration = 0.22f,
                windowSize = ParakeetModelManager.VAD_WINDOW_SAMPLES,
                maxSpeechDuration = 10.0f,
            ),
            sampleRate = ParakeetModelManager.SAMPLE_RATE_HZ,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        )
        return SherpaVadHandle(Vad(assetManager = null, config = vadConfig))
    }

    override fun close() {
        open = false
        runCatching { recognizer.release() }
    }
}

/**
 * Manages downloading, verifying, pre-loading, and warm-retaining NVIDIA Parakeet TDT 0.6B v3
 * (INT8 ONNX, 25 European languages including Italian & English) + Silero VAD via `sherpa-onnx`.
 */
class ParakeetModelManager(
    private val context: Context,
    private val idleReleaseDelay: Duration = DEFAULT_IDLE_RELEASE_DELAY,
    private val engineFactory: (modelDir: File) -> ParakeetEngineHandle = ::createSherpaEngine,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()

    private val _status = MutableStateFlow<ParakeetModelStatus>(ParakeetModelStatus.Checking)
    val status: StateFlow<ParakeetModelStatus> = _status.asStateFlow()

    private var activeEngine: ParakeetEngineHandle? = null
    private var initDeferred: Deferred<Result<ParakeetEngineHandle>>? = null
    private var downloadJob: Job? = null
    private var idleReleaseJob: Job? = null

    val modelDir: File
        get() = File(File(context.filesDir, MODELS_DIR), MODEL_SUBDIR)

    fun isModelAvailableOnDisk(): Boolean {
        val dir = modelDir
        return REQUIRED_FILES.all { (fileName, _, _, minValidBytes) ->
            val file = File(dir, fileName)
            file.isFile && (file.length() >= minValidBytes)
        }
    }

    fun totalModelBytesOnDisk(): Long {
        val dir = modelDir
        return REQUIRED_FILES.sumOf { (fileName) ->
            val file = File(dir, fileName)
            if (file.isFile) file.length() else 0L
        }
    }

    @Suppress("unused")
    fun isEngineWarm(): Boolean = synchronized(stateLock) {
        activeEngine?.isInitialized == true
    }

    fun refreshStatusAsync() {
        scope.launch {
            synchronized(stateLock) {
                if (downloadJob?.isActive == true) return@launch
                if (initDeferred?.isActive == true) {
                    _status.value = ParakeetModelStatus.Initializing(totalModelBytesOnDisk())
                    return@launch
                }
                if (activeEngine?.isInitialized == true) {
                    _status.value = ParakeetModelStatus.WarmReady(totalModelBytesOnDisk())
                    return@launch
                }
            }
            _status.value = if (isModelAvailableOnDisk()) {
                ParakeetModelStatus.ReadyOnDisk(totalModelBytesOnDisk())
            } else {
                ParakeetModelStatus.NotInstalled
            }
        }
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
        val toClose: ParakeetEngineHandle?
        val pendingInit: Deferred<Result<ParakeetEngineHandle>>?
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
            Log.i(TAG, "Unloading Parakeet TDT v3 engine")
            runCatching { toClose.close() }
        }
        refreshStatusAsync()
    }

    fun ensureInitializedAsync(): Deferred<Result<ParakeetEngineHandle>> {
        synchronized(stateLock) {
            idleReleaseJob?.cancel()
            idleReleaseJob = null

            val existing = activeEngine
            if ((existing != null) && existing.isInitialized) {
                _status.value = ParakeetModelStatus.WarmReady(totalModelBytesOnDisk())
                return CompletableDeferred(Result.success(existing))
            }

            val inFlight = initDeferred
            if ((inFlight != null) && inFlight.isActive) {
                return inFlight
            }

            if (!isModelAvailableOnDisk()) {
                return CompletableDeferred(
                    Result.failure(IllegalStateException("Parakeet v3 + Silero VAD model files are not downloaded yet.")),
                )
            }

            val totalBytes = totalModelBytesOnDisk()
            _status.value = ParakeetModelStatus.Initializing(totalBytes)
            val deferred = CompletableDeferred<Result<ParakeetEngineHandle>>()
            initDeferred = deferred

            scope.launch {
                val startMs = System.currentTimeMillis()
                val result = try {
                    val handle = engineFactory(modelDir)
                    Result.success(handle)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Failed to initialize Parakeet TDT v3 engine", t)
                    Result.failure(t)
                }

                synchronized(stateLock) {
                    if (initDeferred === deferred) {
                        initDeferred = null
                    }
                    result.onSuccess { handle ->
                        activeEngine = handle
                        _status.value = ParakeetModelStatus.WarmReady(totalModelBytesOnDisk())
                        Log.i(TAG, "Parakeet TDT v3 + Silero VAD initialized in ${System.currentTimeMillis() - startMs}ms")
                    }.onFailure { err ->
                        _status.value = ParakeetModelStatus.Error(
                            err.message ?: "Failed to initialize Parakeet TDT v3",
                        )
                    }
                }
                deferred.complete(result)
            }

            return deferred
        }
    }

    fun downloadModelsAsync(onAvailable: (() -> Unit)? = null) {
        synchronized(stateLock) {
            if (downloadJob?.isActive == true) return
            downloadJob = scope.launch {
                try {
                    val dir = modelDir.apply { mkdirs() }
                    REQUIRED_FILES.forEachIndexed { idx, spec ->
                        if (!isActive) throw CancellationException()
                        val dest = File(dir, spec.fileName)
                        if (dest.isFile && (dest.length() >= spec.minValidBytes)) {
                            return@forEachIndexed
                        }
                        downloadFileResumable(
                            spec = spec,
                            dest = dest,
                            fileIndex = idx + 1,
                            totalFiles = REQUIRED_FILES.size,
                        )
                    }
                    _status.value = ParakeetModelStatus.ReadyOnDisk(totalModelBytesOnDisk())
                    onAvailable?.invoke()
                } catch (ce: CancellationException) {
                    refreshStatusAsync()
                    throw ce
                } catch (t: Throwable) {
                    Log.w(TAG, "Parakeet model download failed", t)
                    _status.value = ParakeetModelStatus.Error(
                        t.message ?: "Parakeet model download failed",
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        synchronized(stateLock) {
            downloadJob?.cancel()
            downloadJob = null
        }
        refreshStatusAsync()
    }

    fun deleteModels() {
        cancelDownload()
        unloadEngine()
        runCatching { modelDir.deleteRecursively() }
        refreshStatusAsync()
    }

    fun createLiveTranslator(
        onDeviceTranslationManager: OnDeviceTranslationManager,
        gemma4TextTranslator: Gemma4TextTranslator?,
    ): LiveCallTranslator = ParakeetLiveTranslatorClient(
        parakeetModelManager = this,
        onDeviceTranslationManager = onDeviceTranslationManager,
        gemma4TextTranslator = gemma4TextTranslator,
    )

    private fun downloadFileResumable(
        spec: ModelFileSpec,
        dest: File,
        fileIndex: Int,
        totalFiles: Int,
    ) {
        val partFile = File(dest.parentFile, "${spec.fileName}.part")
        var existingBytes = if (partFile.isFile) partFile.length() else 0L
        val connection = openFollowingRedirects(spec.url, resumeFromBytes = existingBytes)
        try {
            val code = connection.responseCode
            val append = (code == HttpURLConnection.HTTP_PARTIAL) && (existingBytes > 0L)
            if ((code != HttpURLConnection.HTTP_OK) && (code != HttpURLConnection.HTTP_PARTIAL)) {
                throw IllegalStateException("Download failed for ${spec.fileName} (HTTP $code)")
            }
            if (!append) {
                existingBytes = 0L
            }
            val contentLen = connection.contentLengthLong
            val totalBytes = if (contentLen > 0L) existingBytes + contentLen else null
            var downloaded = existingBytes
            var lastEmitBytes = downloaded

            _status.value = ParakeetModelStatus.Downloading(
                fileLabel = spec.label,
                downloadedBytes = downloaded,
                totalBytes = totalBytes,
                fileIndex = fileIndex,
                totalFiles = totalFiles,
            )

            connection.inputStream.use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buffer = ByteArray(TRANSFER_BUFFER_BYTES)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if ((downloaded - lastEmitBytes) >= PROGRESS_EMIT_STEP_BYTES) {
                            lastEmitBytes = downloaded
                            _status.value = ParakeetModelStatus.Downloading(
                                fileLabel = spec.label,
                                downloadedBytes = downloaded,
                                totalBytes = totalBytes,
                                fileIndex = fileIndex,
                                totalFiles = totalFiles,
                            )
                        }
                    }
                    output.flush()
                }
            }

            if (partFile.length() < spec.minValidBytes) {
                throw IllegalStateException("Downloaded ${spec.fileName} is smaller than expected.")
            }
            if (dest.exists()) dest.delete()
            if (!partFile.renameTo(dest)) {
                partFile.copyTo(dest, overwrite = true)
                partFile.delete()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun openFollowingRedirects(
        startUrl: String,
        resumeFromBytes: Long,
        maxRedirects: Int = 6,
    ): HttpURLConnection {
        var currentUrl = startUrl
        repeat(maxRedirects) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "Callator-Android/1.0")
                if (resumeFromBytes > 0L) {
                    setRequestProperty("Range", "bytes=$resumeFromBytes-")
                }
            }
            val code = conn.responseCode
            if (code !in (300..399)) {
                return conn
            }
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank()) {
                throw IllegalStateException("Redirect without Location header for $currentUrl")
            }
            currentUrl = URL(URL(currentUrl), location).toString()
        }
        throw IllegalStateException("Too many redirects downloading $startUrl")
    }

    internal data class ModelFileSpec(
        val fileName: String,
        val label: String,
        val url: String,
        val minValidBytes: Long,
    )

    internal companion object {
        const val TAG = "ParakeetModelMgr"
        const val MODELS_DIR = "local_models"
        const val MODEL_SUBDIR = "parakeet_v3_int8"
        const val SAMPLE_RATE_HZ = 16_000
        const val VAD_WINDOW_SAMPLES = 512 // 32 ms @ 16 kHz
        const val TRANSFER_BUFFER_BYTES = 256 * 1024
        const val PROGRESS_EMIT_STEP_BYTES = 2L * 1024L * 1024L
        val DEFAULT_IDLE_RELEASE_DELAY: Duration = 5.minutes

        const val SILERO_VAD_FILE = "silero_vad.onnx"
        const val ENCODER_FILE = "encoder.int8.onnx"
        const val DECODER_FILE = "decoder.int8.onnx"
        const val JOINER_FILE = "joiner.int8.onnx"
        const val TOKENS_FILE = "tokens.txt"

        private const val HF_BASE =
            "https://huggingface.co/csukuangfj/sherpa-onnx-nemo-parakeet-tdt-0.6b-v3-int8/resolve/main"
        private const val SILERO_VAD_URL =
            "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/silero_vad.onnx"

        internal val REQUIRED_FILES = listOf(
            ModelFileSpec(
                fileName = SILERO_VAD_FILE,
                label = "Silero VAD (~2 MB)",
                url = SILERO_VAD_URL,
                minValidBytes = 100_000L,
            ),
            ModelFileSpec(
                fileName = TOKENS_FILE,
                label = "Parakeet Tokens",
                url = "$HF_BASE/$TOKENS_FILE",
                minValidBytes = 10_000L,
            ),
            ModelFileSpec(
                fileName = JOINER_FILE,
                label = "Parakeet Joiner (~6 MB)",
                url = "$HF_BASE/$JOINER_FILE",
                minValidBytes = 500_000L,
            ),
            ModelFileSpec(
                fileName = DECODER_FILE,
                label = "Parakeet Decoder (~11 MB)",
                url = "$HF_BASE/$DECODER_FILE",
                minValidBytes = 1_000_000L,
            ),
            ModelFileSpec(
                fileName = ENCODER_FILE,
                label = "Parakeet Encoder (~620 MB)",
                url = "$HF_BASE/$ENCODER_FILE",
                minValidBytes = 100_000_000L,
            ),
        )

        private fun createSherpaEngine(modelDir: File): ParakeetEngineHandle {
            val encoderPath = File(modelDir, ENCODER_FILE).absolutePath
            val decoderPath = File(modelDir, DECODER_FILE).absolutePath
            val joinerPath = File(modelDir, JOINER_FILE).absolutePath
            val tokensPath = File(modelDir, TOKENS_FILE).absolutePath
            val vadPath = File(modelDir, SILERO_VAD_FILE).absolutePath

            val cpuCores = Runtime.getRuntime().availableProcessors().coerceIn(2, 6)
            val modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = encoderPath,
                    decoder = decoderPath,
                    joiner = joinerPath,
                ),
                tokens = tokensPath,
                numThreads = cpuCores.coerceAtMost(4),
                debug = false,
                provider = "cpu",
                modelType = "nemo_transducer",
            )
            val recognizerConfig = OfflineRecognizerConfig(
                modelConfig = modelConfig,
                decodingMethod = "greedy_search",
            )
            val recognizer = OfflineRecognizer(assetManager = null, config = recognizerConfig)
            return SherpaParakeetEngineHandle(
                recognizer = recognizer,
                sileroVadModelPath = vadPath,
            )
        }
    }
}
