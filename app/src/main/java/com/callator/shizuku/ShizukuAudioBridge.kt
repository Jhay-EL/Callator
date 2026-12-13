package com.callator.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.callator.BuildConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY
}

data class EdgeGalleryModelCandidate(
    val path: String,
    val sizeBytes: Long,
)

/**
 * Manages Shizuku lifecycle, permission checks, and streaming 16kHz PCM audio
 * from [ShizukuAudioUserService] over a ParcelFileDescriptor pipe.
 */
class ShizukuAudioBridge(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(computeStatus())
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private val bridgeLock = Any()
    private var remoteService: ICallerAudioService? = null
    private var isBinding = false
    private var readJob: Job? = null
    private var readPipe: ParcelFileDescriptor? = null
    private var pendingCapture: PendingCapture? = null
    private val pendingServiceWaiters = mutableListOf<CompletableDeferred<ICallerAudioService?>>()

    private data class PendingCapture(
        val audioSource: Int,
        val onPcmChunk: (ByteArray) -> Unit,
        val onError: (String) -> Unit,
    )

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, ShizukuAudioUserService::class.java.name),
    )
        .daemon(false)
        .processNameSuffix("caller_audio")
        .tag("CallatorAudioUserService")
        .debuggable(BuildConfig.DEBUG)
        .version(4)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        synchronized(bridgeLock) {
            remoteService = null
            isBinding = false
        }
        refreshStatus()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                refreshStatus()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    val capture = synchronized(bridgeLock) {
                        pendingCapture.also { pendingCapture = null }
                    }
                    capture?.let { (audioSource, onPcmChunk, onError) ->
                        startCapture(audioSource, onPcmChunk, onError)
                    }
                }
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if ((binder == null) || !binder.pingBinder()) {
                val waiters: List<CompletableDeferred<ICallerAudioService?>>
                val capture = synchronized(bridgeLock) {
                    isBinding = false
                    waiters = pendingServiceWaiters.toList().also { pendingServiceWaiters.clear() }
                    pendingCapture.also { pendingCapture = null }
                }
                waiters.forEach { it.complete(null) }
                capture?.onError("Shizuku UserService binder died")
                return
            }
            val service = ICallerAudioService.Stub.asInterface(binder)
            val waiters: List<CompletableDeferred<ICallerAudioService?>>
            val capture = synchronized(bridgeLock) {
                isBinding = false
                remoteService = service
                waiters = pendingServiceWaiters.toList().also { pendingServiceWaiters.clear() }
                pendingCapture.also { pendingCapture = null }
            }
            waiters.forEach { it.complete(service) }
            capture?.let { startStreamWithService(service, it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            val waiters: List<CompletableDeferred<ICallerAudioService?>>
            synchronized(bridgeLock) {
                remoteService = null
                isBinding = false
                waiters = pendingServiceWaiters.toList().also { pendingServiceWaiters.clear() }
            }
            waiters.forEach { it.complete(null) }
        }
    }

    init {
        Shizuku.addBinderReceivedListenerSticky(binderReceivedListener)
        Shizuku.addBinderDeadListener(binderDeadListener)
        Shizuku.addRequestPermissionResultListener(permissionResultListener)
        refreshStatus()
    }

    fun refreshStatus(): ShizukuStatus {
        val current = computeStatus()
        _status.value = current
        return current
    }

    fun requestPermission() {
        if (!Shizuku.pingBinder()) {
            refreshStatus()
            return
        }
        if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            Shizuku.requestPermission(SHIZUKU_PERMISSION_REQUEST_CODE)
        } else {
            refreshStatus()
        }
    }

    fun prewarmService() {
        if (refreshStatus() != ShizukuStatus.READY) return
        val shouldBind = synchronized(bridgeLock) {
            val existing = remoteService
            val isRemoteAlive = (existing != null) && existing.asBinder().pingBinder()
            val bind = !isRemoteAlive && !isBinding
            if (bind) {
                isBinding = true
            }
            bind
        }
        if (!shouldBind) return
        val started = runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
        }.isSuccess
        if (!started) {
            synchronized(bridgeLock) {
                isBinding = false
            }
        }
    }

    fun startCapture(
        audioSource: Int,
        onPcmChunk: (ByteArray) -> Unit,
        onError: (String) -> Unit,
    ) {
        val notReadyReason = when (refreshStatus()) {
            ShizukuStatus.NOT_INSTALLED -> "Shizuku app is not installed."
            ShizukuStatus.NOT_RUNNING -> "Shizuku service is not running. Start it via Wireless Debugging."
            ShizukuStatus.PERMISSION_REQUIRED -> "Shizuku permission is required for Callator."
            ShizukuStatus.READY -> null
        }
        if (notReadyReason != null) {
            onError(notReadyReason)
            return
        }

        val capture = PendingCapture(audioSource, onPcmChunk, onError)
        var shouldBind = false
        val readyService = synchronized(bridgeLock) {
            val existing = remoteService
            if ((existing != null) && existing.asBinder().pingBinder()) {
                existing
            } else {
                pendingCapture = capture
                if (!isBinding) {
                    isBinding = true
                    shouldBind = true
                }
                null
            }
        }

        if (readyService != null) {
            startStreamWithService(readyService, capture)
            return
        }

        if (shouldBind) {
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (t: Throwable) {
                synchronized(bridgeLock) {
                    isBinding = false
                    pendingCapture = null
                }
                onError("Failed to bind Shizuku UserService: ${t.message}")
            }
        }
    }

    private fun startStreamWithService(service: ICallerAudioService, capture: PendingCapture) {
        stopCapture()

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (t: Throwable) {
            capture.onError("Failed to create audio pipe: ${t.message}")
            return
        }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]
        synchronized(bridgeLock) {
            readPipe = readEnd
        }

        val error = try {
            service.startCapture(writeEnd, capture.audioSource)
        } catch (t: Throwable) {
            "Remote startCapture failed: ${t.message}"
        } finally {
            try {
                writeEnd.close()
            } catch (_: IOException) {
            }
        }

        if (error != null) {
            try {
                readEnd.close()
            } catch (_: IOException) {
            }
            synchronized(bridgeLock) {
                if (readPipe === readEnd) readPipe = null
            }
            capture.onError(error)
            return
        }

        val job = scope.launch {
            val inputStream = ParcelFileDescriptor.AutoCloseInputStream(readEnd)
            val buffer = ByteArray(PCM_CHUNK_BYTES)
            try {
                while (isActive) {
                    val bytesRead = inputStream.read(buffer)
                    if (bytesRead > 0) {
                        capture.onPcmChunk(buffer.copyOf(bytesRead))
                    } else if (bytesRead < 0) {
                        break
                    }
                }
            } catch (_: IOException) {
                // Pipe closed during stopCapture
            } finally {
                try {
                    inputStream.close()
                } catch (_: IOException) {
                }
            }
        }
        synchronized(bridgeLock) {
            readJob = job
        }
    }

    fun stopCapture() {
        val serviceToStop: ICallerAudioService?
        val pipeToClose: ParcelFileDescriptor?
        synchronized(bridgeLock) {
            pendingCapture = null
            readJob?.cancel()
            readJob = null
            pipeToClose = readPipe
            readPipe = null
            serviceToStop = remoteService
        }

        pipeToClose?.let { pfd ->
            try {
                pfd.close()
            } catch (_: IOException) {
            }
        }

        try {
            serviceToStop?.stopCapture()
        } catch (_: Throwable) {
        }
    }

    suspend fun findEdgeGalleryGemma4Model(): EdgeGalleryModelCandidate? = withContext(Dispatchers.IO) {
        val service = awaitReadyService() ?: return@withContext null
        val encoded = runCatching { service.findEdgeGalleryGemma4Model() }.getOrNull() ?: return@withContext null
        val sep = encoded.lastIndexOf('|')
        if (sep <= 0) return@withContext null
        val path = encoded.substring(0, sep)
        val size = encoded.substring(sep + 1).toLongOrNull() ?: return@withContext null
        EdgeGalleryModelCandidate(path = path, sizeBytes = size)
    }

    suspend fun importModelFromPath(
        sourcePath: String,
        destinationFile: File,
        expectedTotalBytes: Long,
        onProgress: (Long, Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val service = awaitReadyService()
            ?: return@withContext Result.failure(IllegalStateException("Shizuku service is not ready"))

        val parent = destinationFile.parentFile
        if ((parent != null) && !parent.exists() && !parent.mkdirs()) {
            return@withContext Result.failure(IOException("Unable to create local model directory"))
        }

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (t: Throwable) {
            return@withContext Result.failure(t)
        }
        val readEnd = pipe[0]
        val writeEnd = pipe[1]

        val startErr = try {
            service.copyFileToPipe(sourcePath, writeEnd)
        } catch (t: Throwable) {
            "Shizuku copyFileToPipe failed: ${t.message}"
        } finally {
            try {
                writeEnd.close()
            } catch (_: IOException) {
            }
        }
        if (startErr != null) {
            try {
                readEnd.close()
            } catch (_: IOException) {
            }
            return@withContext Result.failure(IOException(startErr))
        }

        val partFile = File(destinationFile.parentFile, "${destinationFile.name}.part")
        return@withContext try {
            var copied = 0L
            var lastReported = 0L
            val buffer = ByteArray(256 * 1024)
            ParcelFileDescriptor.AutoCloseInputStream(readEnd).use { input ->
                FileOutputStream(partFile).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if ((copied - lastReported) >= (4L * 1024L * 1024L)) {
                            lastReported = copied
                            onProgress(copied, expectedTotalBytes)
                        }
                    }
                    output.flush()
                }
            }
            onProgress(copied, expectedTotalBytes)
            if ((copied <= 0L) || ((expectedTotalBytes > 0L) && (copied != expectedTotalBytes))) {
                partFile.delete()
                Result.failure(
                    IOException("Incomplete Edge Gallery copy ($copied / $expectedTotalBytes bytes)"),
                )
            } else {
                if (destinationFile.exists()) {
                    destinationFile.delete()
                }
                if (!partFile.renameTo(destinationFile)) {
                    partFile.copyTo(destinationFile, overwrite = true)
                    partFile.delete()
                }
                Result.success(destinationFile)
            }
        } catch (t: Throwable) {
            partFile.delete()
            Result.failure(t)
        }
    }

    private suspend fun awaitReadyService(timeoutMs: Long = 5_000L): ICallerAudioService? {
        if (refreshStatus() != ShizukuStatus.READY) return null
        val waiter = CompletableDeferred<ICallerAudioService?>()
        var shouldBind = false
        synchronized(bridgeLock) {
            val existing = remoteService
            if ((existing != null) && existing.asBinder().pingBinder()) {
                return existing
            }
            pendingServiceWaiters.add(waiter)
            if (!isBinding) {
                isBinding = true
                shouldBind = true
            }
        }
        if (shouldBind) {
            val started = runCatching {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            }.isSuccess
            if (!started) {
                synchronized(bridgeLock) {
                    isBinding = false
                    pendingServiceWaiters.remove(waiter)
                }
                waiter.complete(null)
            }
        }
        val result = withTimeoutOrNull(timeoutMs.milliseconds) { waiter.await() }
        if (result == null) {
            synchronized(bridgeLock) {
                pendingServiceWaiters.remove(waiter)
            }
        }
        return result
    }

    @Suppress("unused")
    fun release() {
        stopCapture()
        synchronized(bridgeLock) {
            isBinding = false
            remoteService = null
        }
        try {
            Shizuku.unbindUserService(userServiceArgs, serviceConnection, true)
        } catch (_: Throwable) {
        }
        Shizuku.removeBinderReceivedListener(binderReceivedListener)
        Shizuku.removeBinderDeadListener(binderDeadListener)
        Shizuku.removeRequestPermissionResultListener(permissionResultListener)
    }

    private fun computeStatus(): ShizukuStatus {
        if (Shizuku.pingBinder()) {
            return if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                ShizukuStatus.READY
            } else {
                ShizukuStatus.PERMISSION_REQUIRED
            }
        }
        return if (isShizukuInstalled()) {
            ShizukuStatus.NOT_RUNNING
        } else {
            ShizukuStatus.NOT_INSTALLED
        }
    }

    private fun isShizukuInstalled(): Boolean {
        return try {
            context.packageManager.getPackageInfo(SHIZUKU_PACKAGE_NAME, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

    private companion object {
        const val SHIZUKU_PACKAGE_NAME = "moe.shizuku.privileged.api"
        const val SHIZUKU_PERMISSION_REQUEST_CODE = 4001
        // 40ms at 16kHz 16-bit mono = 1280 bytes (clean WebSocket frame cadence)
        const val PCM_CHUNK_BYTES = 1280
    }
}
