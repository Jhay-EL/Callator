package com.callator.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Records 16kHz 16-bit mono PCM call audio to a playable WAV file.
 * When `mixLocalMic` is true and AudioRecord(MIC) can open during the call,
 * the user's voice is mixed locally into the WAV file while Gemini translation
 * continues receiving only the caller-side Shizuku stream.
 */
class CallRecorder(private val context: Context) {

    private val isRecording = AtomicBoolean(false)
    private val fileLock = Any()
    private val micLock = Any()

    private var outputFile: File? = null
    private var raf: RandomAccessFile? = null
    private var pcmBytesWritten: Long = 0L

    private var micRecord: AudioRecord? = null
    private var micThread: Thread? = null
    private val micBuffer = ByteArrayOutputStream()

    fun start(mixLocalMic: Boolean): String? {
        stop()

        val dir = File(context.filesDir, RECORDINGS_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            return "Unable to create recordings directory"
        }

        val target = File(dir, "call_${System.currentTimeMillis()}.wav")
        val handle = try {
            RandomAccessFile(target, "rw").apply {
                write(buildWavHeader(0L))
            }
        } catch (t: Throwable) {
            return "Failed to open recording file: ${t.message}"
        }

        synchronized(fileLock) {
            outputFile = target
            raf = handle
            pcmBytesWritten = 0L
        }
        isRecording.set(true)

        if (mixLocalMic) {
            startLocalMicBestEffort()
        }
        return null
    }

    fun writeShizukuPcmChunk(callerPcm: ByteArray) {
        if (!isRecording.get() || callerPcm.isEmpty()) return

        val micSlice = drainMicBytes(callerPcm.size)
        val outBytes = if ((micSlice != null) && micSlice.isNotEmpty()) {
            mixPcm16(callerPcm, micSlice)
        } else {
            callerPcm
        }

        synchronized(fileLock) {
            val handle = raf ?: return
            try {
                handle.write(outBytes)
                pcmBytesWritten += outBytes.size
            } catch (_: Throwable) {
            }
        }
    }

    fun stop(): String? {
        isRecording.set(false)
        stopLocalMic()

        var savedPath: String? = null
        synchronized(fileLock) {
            val handle = raf
            val file = outputFile
            if ((handle != null) && (file != null)) {
                try {
                    handle.seek(0)
                    handle.write(buildWavHeader(pcmBytesWritten))
                    handle.close()
                    if (pcmBytesWritten > 0L) {
                        savedPath = file.absolutePath
                    } else {
                        file.delete()
                    }
                } catch (_: Throwable) {
                    runCatching { handle.close() }
                }
            }
            raf = null
            outputFile = null
            pcmBytesWritten = 0L
        }
        return savedPath
    }

    @SuppressLint("MissingPermission")
    private fun startLocalMicBestEffort() {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) return

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, 4096),
            )
        } catch (_: Throwable) {
            null
        } ?: return

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return
        }

        try {
            recorder.startRecording()
        } catch (_: Throwable) {
            recorder.release()
            return
        }

        micRecord = recorder
        val thread = Thread(
            {
                Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                val chunk = ByteArray(640)
                try {
                    while (isRecording.get()) {
                        val read = recorder.read(chunk, 0, chunk.size)
                        if (read > 0) {
                            synchronized(micLock) {
                                if (micBuffer.size() > MAX_MIC_QUEUE_BYTES) {
                                    micBuffer.reset()
                                }
                                micBuffer.write(chunk, 0, read)
                            }
                        } else if (read < 0) {
                            break
                        }
                    }
                } catch (_: Throwable) {
                }
            },
            "CallatorLocalMicMixer",
        ).apply {
            isDaemon = true
        }
        micThread = thread
        thread.start()
    }

    private fun stopLocalMic() {
        micRecord?.let { rec ->
            runCatching {
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
            runCatching { rec.release() }
        }
        micRecord = null
        micThread?.join(300)
        micThread = null
        synchronized(micLock) {
            micBuffer.reset()
        }
    }

    private fun drainMicBytes(requestedBytes: Int): ByteArray? {
        synchronized(micLock) {
            val available = micBuffer.size()
            if (available < 2) return null
            val all = micBuffer.toByteArray()
            val take = minOf(requestedBytes, all.size) and 0x7FFFFFFE // even byte count for 16-bit PCM
            if (take <= 0) return null
            micBuffer.reset()
            if (all.size > take) {
                micBuffer.write(all, take, all.size - take)
            }
            return all.copyOf(take)
        }
    }

    internal companion object {
        const val RECORDINGS_DIR = "call_recordings"
        const val SAMPLE_RATE_HZ = 16_000
        const val CHANNELS = 1
        const val BITS_PER_SAMPLE = 16
        private const val MAX_MIC_QUEUE_BYTES = SAMPLE_RATE_HZ * 2 // 1 second cap

        fun mixPcm16(primary: ByteArray, secondary: ByteArray): ByteArray {
            val out = primary.copyOf()
            val mixSamples = minOf(primary.size, secondary.size) / 2
            for (i in 0 until mixSamples) {
                val idx = i * 2
                val s1 = ((primary[idx].toInt() and 0xFF) or (primary[idx + 1].toInt() shl 8)).toShort().toInt()
                val s2 = ((secondary[idx].toInt() and 0xFF) or (secondary[idx + 1].toInt() shl 8)).toShort().toInt()
                val mixed = (s1 + s2).coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[idx] = (mixed and 0xFF).toByte()
                out[idx + 1] = ((mixed ushr 8) and 0xFF).toByte()
            }
            return out
        }

        fun buildWavHeader(
            pcmDataSize: Long,
            sampleRate: Int = SAMPLE_RATE_HZ,
            channels: Int = CHANNELS,
            bitsPerSample: Int = BITS_PER_SAMPLE,
        ): ByteArray {
            val byteRate = (sampleRate * channels * bitsPerSample) / 8
            val blockAlign = ((channels * bitsPerSample) / 8).toShort()
            val riffChunkSize = (36L + pcmDataSize).toInt()
            val dataSize = pcmDataSize.toInt()

            return ByteBuffer.allocate(44)
                .order(ByteOrder.LITTLE_ENDIAN)
                .apply {
                    put("RIFF".toByteArray(Charsets.US_ASCII))
                    putInt(riffChunkSize)
                    put("WAVE".toByteArray(Charsets.US_ASCII))
                    put("fmt ".toByteArray(Charsets.US_ASCII))
                    putInt(16) // PCM fmt chunk size
                    putShort(1.toShort()) // AudioFormat = 1 (PCM)
                    putShort(channels.toShort())
                    putInt(sampleRate)
                    putInt(byteRate)
                    putShort(blockAlign)
                    putShort(bitsPerSample.toShort())
                    put("data".toByteArray(Charsets.US_ASCII))
                    putInt(dataSize)
                }
                .array()
        }
    }
}
