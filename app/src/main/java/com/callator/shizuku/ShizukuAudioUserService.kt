package com.callator.shizuku

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.annotation.Keep
import androidx.annotation.RequiresApi
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

/**
 * Privileged UserService executed by Shizuku under the ADB shell UID (2000).
 * Aligns AudioRecord's AttributionSource to com.android.shell on API 31+ so
 * AudioFlinger's ValidatedAttributionSourceState accepts Process.myUid() == SHELL_UID.
 */
@Keep
class ShizukuAudioUserService(private val serviceContext: Context?) : ICallerAudioService.Stub() {

    @Keep
    constructor() : this(null)

    private val isCapturing = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var outputStream: ParcelFileDescriptor.AutoCloseOutputStream? = null

    private data class AttributionResolution(
        val context: Context?,
        val debugNote: String,
    )

    @SuppressLint("MissingPermission")
    override fun startCapture(writePipe: ParcelFileDescriptor?, audioSource: Int): String? {
        if (writePipe == null) {
            return "Write pipe is null"
        }

        stopCapture()

        val minBufferBytes = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferBytes <= 0) {
            safeClose(writePipe)
            return "AudioRecord.getMinBufferSize failed ($minBufferBytes)"
        }

        val bufferSizeBytes = maxOf(minBufferBytes, FRAME_BYTES * 8)
        val (attributionContext, debugNote) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            resolveAttributionContext()
        } else {
            AttributionResolution(serviceContext, "pre-S")
        }

        Log.d(TAG, "Starting capture source=$audioSource uid=${Process.myUid()} $debugNote")

        val recorder = try {
            buildAudioRecord(audioSource, bufferSizeBytes, attributionContext)
        } catch (t: Throwable) {
            safeClose(writePipe)
            return "AudioRecord creation failed for source $audioSource ($debugNote): ${t.message}"
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            safeClose(writePipe)
            return "AudioRecord failed to initialize for source $audioSource ($debugNote)"
        }

        val stream = ParcelFileDescriptor.AutoCloseOutputStream(writePipe)
        audioRecord = recorder
        outputStream = stream
        isCapturing.set(true)

        try {
            recorder.startRecording()
        } catch (t: Throwable) {
            isCapturing.set(false)
            cleanupResources()
            return "startRecording failed: ${t.message}"
        }

        val thread = Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
                val buffer = ByteArray(FRAME_BYTES)
                var totalBytes = 0L
                var nonZeroLogged = false
                try {
                    while (isCapturing.get()) {
                        val read = recorder.read(buffer, 0, buffer.size)
                        if (read > 0) {
                            totalBytes += read
                            if (!nonZeroLogged && hasNonZeroSample(buffer, read)) {
                                nonZeroLogged = true
                                Log.i(TAG, "First non-zero PCM packet read ($read bytes, source=$audioSource)")
                            }
                            stream.write(buffer, 0, read)
                        } else if (read < 0) {
                            Log.w(TAG, "AudioRecord.read returned $read for source=$audioSource")
                            break
                        }
                    }
                } catch (_: IOException) {
                    // Expected when the app closes the read end of the pipe.
                } finally {
                    Log.i(
                        TAG,
                        "Capture stopped source=$audioSource totalBytes=$totalBytes nonZero=$nonZeroLogged",
                    )
                    isCapturing.set(false)
                    cleanupResources()
                }
            },
            "ShizukuCallerAudioThread",
        ).apply {
            isDaemon = true
        }
        captureThread = thread
        thread.start()
        return null
    }

    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(
        audioSource: Int,
        bufferSizeBytes: Int,
        attributionContext: Context?,
    ): AudioRecord {
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE_HZ)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val builder = AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSizeBytes)

        if ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) && (attributionContext != null)) {
            builder.setContext(attributionContext)
        }

        return builder.build()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun resolveAttributionContext(): AttributionResolution {
        val base = serviceContext
        if (Process.myUid() != Process.SHELL_UID) {
            return AttributionResolution(base, "uid=${Process.myUid()},ctx=${base?.packageName}")
        }

        val pkgCtxErr = if (base != null) {
            try {
                val shellCtx = base.createPackageContext(SHELL_PACKAGE_NAME, 0)
                if (shellCtx.attributionSource.packageName == SHELL_PACKAGE_NAME) {
                    return AttributionResolution(shellCtx, "pkgCtx=shell")
                }
                "returned:${shellCtx.attributionSource.packageName}"
            } catch (t: Throwable) {
                "${t.javaClass.simpleName}:${t.message}"
            }
        } else {
            "none"
        }

        val shellAttribution = AttributionSource.Builder(Process.myUid())
            .apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    setPid(Process.myPid())
                }
            }
            .setPackageName(SHELL_PACKAGE_NAME)
            .build()

        val wrapper = object : ContextWrapper(base) {
            override fun getPackageName(): String = SHELL_PACKAGE_NAME
            override fun getOpPackageName(): String = SHELL_PACKAGE_NAME
            override fun getDeviceId(): Int =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    DEVICE_ID_DEFAULT
                } else {
                    0
                }
            override fun getAttributionSource(): AttributionSource = shellAttribution
        }

        return AttributionResolution(
            context = wrapper,
            debugNote = "uid=2000,svcNull=${base == null},pkgCtxErr=$pkgCtxErr,wrapped=shell",
        )
    }

    override fun stopCapture() {
        isCapturing.set(false)
        cleanupResources()
        captureThread?.let { thread ->
            if (thread !== Thread.currentThread()) {
                thread.join(500)
            }
        }
        captureThread = null
    }

    override fun destroy() {
        stopCapture()
        exitProcess(0)
    }

    @Synchronized
    private fun cleanupResources() {
        audioRecord?.let { recorder ->
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    recorder.stop()
                }
            } catch (_: IllegalStateException) {
            }
            try {
                recorder.release()
            } catch (_: Throwable) {
            }
        }
        audioRecord = null

        outputStream?.let { stream ->
            try {
                stream.close()
            } catch (_: IOException) {
            }
        }
        outputStream = null
    }

    private fun hasNonZeroSample(buffer: ByteArray, length: Int): Boolean {
        val evenLen = length and 1.inv()
        for (i in 0 until evenLen step 2) {
            val sample = (buffer[i].toInt() and 0xFF) or (buffer[i + 1].toInt() shl 8)
            if (sample != 0) return true
        }
        return false
    }

    private fun safeClose(pfd: ParcelFileDescriptor) {
        try {
            pfd.close()
        } catch (_: IOException) {
        }
    }

    private companion object {
        const val TAG = "ShizukuAudioUserSvc"
        const val SHELL_PACKAGE_NAME = "com.android.shell"
        const val SAMPLE_RATE_HZ = 16_000
        // 20ms at 16kHz, 16-bit mono = 640 bytes
        const val FRAME_BYTES = 640
    }
}
