package com.callator.telecom

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.callator.data.AppSettings
import com.callator.data.RingtoneMode

/**
 * Plays incoming call ringtone audio (via USAGE_NOTIFICATION_RINGTONE) and vibration
 * according to user settings, ringer mode, and Do Not Disturb state.
 */
class CallRingtonePlayer(context: Context) {

    private val appContext = context.applicationContext
    private val lock = Any()
    private var activeRingtone: Ringtone? = null
    private var isRingingActive: Boolean = false

    fun startRinging(settings: AppSettings) {
        synchronized(lock) {
            if (isRingingActive) return
            isRingingActive = true

            val audioManager = appContext.getSystemService(AudioManager::class.java)
            val notificationManager = appContext.getSystemService(NotificationManager::class.java)
            val ringerMode = audioManager?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
            val interruptionFilter = notificationManager?.currentInterruptionFilter
                ?: NotificationManager.INTERRUPTION_FILTER_ALL

            if (shouldPlayAudio(ringerMode, interruptionFilter, settings.ringtoneMode)) {
                playToneLocked(resolveRingtoneUri(settings), looping = true)
            }

            if (shouldVibrate(ringerMode, interruptionFilter, settings.vibrateOnRing)) {
                startVibrationLocked()
            }
        }
    }

    fun startPreview(mode: RingtoneMode, customUriString: String): Boolean {
        if (mode == RingtoneMode.SILENT) {
            stop()
            return false
        }
        synchronized(lock) {
            stopLocked()
            val uri = resolveRingtoneUri(mode, customUriString) ?: return false
            playToneLocked(uri, looping = true)
            return activeRingtone != null
        }
    }

    fun stop() {
        synchronized(lock) {
            stopLocked()
        }
    }

    private fun stopLocked() {
        isRingingActive = false
        runCatching { activeRingtone?.stop() }
        activeRingtone = null
        runCatching { getVibrator()?.cancel() }
    }

    private fun playToneLocked(uri: Uri?, looping: Boolean) {
        if (uri == null) return
        val fallbackUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        val ringtone = loadRingtone(uri)
            ?: (if (uri != fallbackUri && fallbackUri != null) loadRingtone(fallbackUri) else null)
            ?: return

        ringtone.audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            ringtone.isLooping = looping
        }
        runCatching {
            ringtone.play()
            activeRingtone = ringtone
        }
    }

    private fun loadRingtone(uri: Uri): Ringtone? {
        return runCatching { RingtoneManager.getRingtone(appContext, uri) }.getOrNull()
    }

    private fun resolveRingtoneUri(settings: AppSettings): Uri? {
        return resolveRingtoneUri(settings.ringtoneMode, settings.customRingtoneUri)
    }

    private fun resolveRingtoneUri(mode: RingtoneMode, customUriString: String): Uri? {
        return when (mode) {
            RingtoneMode.SILENT -> null
            RingtoneMode.SYSTEM_DEFAULT ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            RingtoneMode.CUSTOM -> {
                val parsed = customUriString.trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { runCatching { Uri.parse(it) }.getOrNull() }
                parsed ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun startVibrationLocked() {
        val vibrator = getVibrator() ?: return
        if (!vibrator.hasVibrator()) return
        val effect = VibrationEffect.createWaveform(longArrayOf(0L, 800L, 700L), 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val attrs = VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_RINGTONE)
                .build()
            vibrator.vibrate(effect, attrs)
        } else {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            vibrator.vibrate(effect, attrs)
        }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            appContext.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            appContext.getSystemService(Vibrator::class.java)
        }
    }

    internal companion object {
        fun resolveTitle(context: Context, uri: Uri?): String {
            if (uri == null) return "Silent"
            return runCatching {
                RingtoneManager.getRingtone(context, uri)?.getTitle(context)?.trim()
            }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "Custom Ringtone"
        }

        internal fun shouldPlayAudio(
            ringerMode: Int,
            interruptionFilter: Int,
            ringtoneMode: RingtoneMode
        ): Boolean {
            if (ringtoneMode == RingtoneMode.SILENT) return false
            if (ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
            return interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALARMS
        }

        internal fun shouldVibrate(
            ringerMode: Int,
            interruptionFilter: Int,
            vibrateOnRing: Boolean
        ): Boolean {
            if (!vibrateOnRing) return false
            if (ringerMode == AudioManager.RINGER_MODE_SILENT) return false
            return interruptionFilter != NotificationManager.INTERRUPTION_FILTER_NONE &&
                interruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALARMS
        }
    }
}
