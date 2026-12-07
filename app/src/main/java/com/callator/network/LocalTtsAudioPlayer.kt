package com.callator.network

import android.content.Context
import android.media.AudioAttributes
import android.speech.tts.TextToSpeech
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional offline spoken English playback controller for translated caller speech.
 * Routes audio to USAGE_VOICE_COMMUNICATION (earpiece / Bluetooth headset) to prevent echo.
 */
class LocalTtsAudioPlayer(
    context: Context,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val enabled = AtomicBoolean(false)

    @Volatile
    private var androidTts: TextToSpeech? = null

    @Volatile
    private var androidTtsReady = false

    fun setEnabled(isEnabled: Boolean) {
        val prev = enabled.getAndSet(isEnabled)
        if (!isEnabled && prev) {
            stopSpeaking()
        }
        if (isEnabled && !prev) {
            warmUpAsync()
        }
    }

    fun warmUpAsync() {
        scope.launch {
            ensureAndroidTts()
        }
    }

    fun speakEnglish(text: String) {
        if (!enabled.get()) return
        val clean = text.trim()
        if (clean.isEmpty()) return

        scope.launch {
            if (!enabled.get()) return@launch
            ensureAndroidTts()
            if (androidTtsReady && enabled.get()) {
                androidTts?.speak(
                    clean,
                    TextToSpeech.QUEUE_FLUSH,
                    null,
                    "callator_tts_${System.nanoTime()}",
                )
            }
        }
    }

    fun stopSpeaking() {
        runCatching { androidTts?.stop() }
    }

    @Suppress("unused")
    fun release() {
        enabled.set(false)
        stopSpeaking()
        runCatching { androidTts?.shutdown() }
        androidTts = null
        androidTtsReady = false
    }

    private fun ensureAndroidTts() {
        if (androidTts != null) return
        synchronized(this) {
            if (androidTts != null) return
            lateinit var ttsInstance: TextToSpeech
            ttsInstance = TextToSpeech(appContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    ttsInstance.language = Locale.US
                    ttsInstance.setSpeechRate(1.08f)
                    ttsInstance.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    androidTtsReady = true
                }
            }
            androidTts = ttsInstance
        }
    }
}
