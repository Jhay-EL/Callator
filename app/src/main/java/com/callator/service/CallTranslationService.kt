package com.callator.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.callator.CallatorApplication
import com.callator.R
import com.callator.ui.InCallActivity

/**
 * Keeps caller-only translation and/or call recording active during calls.
 */
class CallTranslationService : Service() {

    private val controller: CallTranslationController
        get() = (application as CallatorApplication).translationController

    private var hasPromotedForeground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_TRANSLATION -> {
                controller.stopTranslation()
                stopSelfIfIdle()
                return START_NOT_STICKY
            }

            ACTION_START_RECORDING -> {
                val fgOk = startForegroundCompat()
                controller.startRecording()
                if (!fgOk) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }

            ACTION_STOP_RECORDING -> {
                controller.stopRecording()
                stopSelfIfIdle()
                return START_NOT_STICKY
            }

            ACTION_STOP_ALL -> {
                controller.finishCallAndSnapshot()
                hasPromotedForeground = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }

            else -> {
                val fgOk = startForegroundCompat()
                controller.startTranslation()
                if (!fgOk) {
                    stopSelf()
                    return START_NOT_STICKY
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (hasPromotedForeground) {
            val state = controller.uiState.value
            if (state.isTranslating) controller.stopTranslation()
            if (state.isRecording) controller.stopRecording()
        }
        hasPromotedForeground = false
        super.onDestroy()
    }

    private fun stopSelfIfIdle() {
        val state = controller.uiState.value
        if (!state.isTranslating && !state.isRecording) {
            hasPromotedForeground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        } else {
            val manager = getSystemService(NotificationManager::class.java)
            manager?.notify(NOTIFICATION_ID, buildNotification())
        }
    }

    private fun startForegroundCompat(): Boolean {
        val notification = buildNotification()
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.isSuccess
        if (promoted) {
            hasPromotedForeground = true
        }
        return promoted
    }

    private fun buildNotification(): Notification {
        val state = controller.uiState.value
        val statusText = when {
            state.isTranslating && state.isRecording -> "Translating caller & recording call..."
            state.isRecording -> "Recording call audio..."
            else -> "Translating caller speech into English..."
        }

        val openIntent = Intent(this, InCallActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val openPending = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, CallTranslationService::class.java).apply {
            action = ACTION_STOP_ALL
        }
        val stopPending = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_callator_notification)
            .setContentTitle("Callator Active Call")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openPending)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopPending)
            .build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Live Call Translation & Recording",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "callator_live_translation"
        private const val NOTIFICATION_ID = 1001
        private const val ACTION_START_TRANSLATION = "com.callator.action.START_TRANSLATION"
        private const val ACTION_STOP_TRANSLATION = "com.callator.action.STOP_TRANSLATION"
        private const val ACTION_START_RECORDING = "com.callator.action.START_RECORDING"
        private const val ACTION_STOP_RECORDING = "com.callator.action.STOP_RECORDING"
        private const val ACTION_STOP_ALL = "com.callator.action.STOP_ALL"

        fun start(context: Context) {
            val app = context.applicationContext as? CallatorApplication
            startForegroundServiceOrFallback(
                context = context,
                action = ACTION_START_TRANSLATION,
                fallback = { app?.translationController?.startTranslation() }
            )
        }

        fun startRecording(context: Context) {
            val app = context.applicationContext as? CallatorApplication
            startForegroundServiceOrFallback(
                context = context,
                action = ACTION_START_RECORDING,
                fallback = { app?.translationController?.startRecording() }
            )
        }

        private fun startForegroundServiceOrFallback(
            context: Context,
            action: String,
            fallback: () -> Unit
        ) {
            val intent = Intent(context, CallTranslationService::class.java).apply {
                this.action = action
            }
            val started = runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.isSuccess
            if (!started) {
                fallback()
            }
        }

        fun stopRecording(context: Context) {
            val app = context.applicationContext as? CallatorApplication
            app?.translationController?.stopRecording()
            val state = app?.translationController?.uiState?.value
            if (state == null || (!state.isTranslating && !state.isRecording)) {
                context.stopService(Intent(context, CallTranslationService::class.java))
            }
        }

        fun startAutoFeaturesIfEnabled(context: Context) {
            val app = context.applicationContext as? CallatorApplication ?: return
            val settings = app.settingsRepository.settings.value
            if (settings.autoStartTranslation) {
                start(context)
            }
            if (settings.autoRecordCalls) {
                startRecording(context)
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext as? CallatorApplication
            app?.translationController?.stopTranslation()
            val state = app?.translationController?.uiState?.value
            if (state == null || (!state.isTranslating && !state.isRecording)) {
                context.stopService(Intent(context, CallTranslationService::class.java))
            }
        }

        fun stopAll(context: Context) {
            context.stopService(Intent(context, CallTranslationService::class.java))
        }
    }
}
