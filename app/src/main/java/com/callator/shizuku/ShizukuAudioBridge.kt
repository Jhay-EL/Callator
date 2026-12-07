package com.callator.shizuku

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.callator.BuildConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku
import java.io.IOException

enum class ShizukuStatus {
    NOT_INSTALLED,
    NOT_RUNNING,
    PERMISSION_REQUIRED,
    READY
}

/**
 * Manages Shizuku lifecycle, permission checks, and streaming 16kHz PCM audio
 * from [ShizukuAudioUserService] over a ParcelFileDescriptor pipe.
 */
class ShizukuAudioBridge(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _status = MutableStateFlow(computeStatus())
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    private var remoteService: ICallerAudioService? = null
    private var readJob: Job? = null
    private var readPipe: ParcelFileDescriptor? = null
    private var pendingCapture: PendingCapture? = null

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
        .version(3)

    private val binderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshStatus()
    }

    private val binderDeadListener = Shizuku.OnBinderDeadListener {
        remoteService = null
        refreshStatus()
    }

    private val permissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == SHIZUKU_PERMISSION_REQUEST_CODE) {
                refreshStatus()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    pendingCapture?.let { (audioSource, onPcmChunk, onError) ->
                        pendingCapture = null
                        startCapture(audioSource, onPcmChunk, onError)
                    }
                }
            }
        }

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if ((binder == null) || !binder.pingBinder()) {
                pendingCapture?.let { capture ->
                    capture.onError("Shizuku UserService binder died")
                }
                pendingCapture = null
                return
            }
            val service = ICallerAudioService.Stub.asInterface(binder)
            remoteService = service
            pendingCapture?.let { capture ->
                pendingCapture = null
                startStreamWithService(service, capture)
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            remoteService = null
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
        val existing = remoteService
        if ((existing != null) && existing.asBinder().pingBinder()) return
        runCatching {
            Shizuku.bindUserService(userServiceArgs, serviceConnection)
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
        val existing = remoteService
        if ((existing != null) && existing.asBinder().pingBinder()) {
            startStreamWithService(existing, capture)
        } else {
            pendingCapture = capture
            try {
                Shizuku.bindUserService(userServiceArgs, serviceConnection)
            } catch (t: Throwable) {
                pendingCapture = null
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
        readPipe = readEnd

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
            readPipe = null
            capture.onError(error)
            return
        }

        readJob = scope.launch {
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
    }

    fun stopCapture() {
        pendingCapture = null
        readJob?.cancel()
        readJob = null

        readPipe?.let { pfd ->
            try {
                pfd.close()
            } catch (_: IOException) {
            }
        }
        readPipe = null

        try {
            remoteService?.stopCapture()
        } catch (_: Throwable) {
        }
    }

    @Suppress("unused")
    fun release() {
        stopCapture()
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
