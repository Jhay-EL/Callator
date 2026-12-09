package com.callator.telecom

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat

/**
 * Keeps Callator's ongoing CallStyle notification promoted as a `phoneCall` foreground service so
 * Android surfaces the live top status-bar in-call chip and lock-screen call controls reliably.
 */
class OngoingCallService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        val notification = CallNotificationHelper.buildOngoingCallNotification(this)
        val promoted = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    CallNotificationHelper.ONGOING_NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL,
                )
            } else {
                startForeground(CallNotificationHelper.ONGOING_NOTIFICATION_ID, notification)
            }
        }.isSuccess
        isRunning = promoted

        // If the call already ended before onStartCommand ran, tear down right after startForeground
        // so Android never raises ForegroundServiceDidNotStartInTimeException.
        if (CallNotificationHelper.currentOngoingSnapshot == null) {
            isRunning = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_OR_UPDATE = "com.callator.telecom.OngoingCallService.START_OR_UPDATE"
        const val ACTION_STOP = "com.callator.telecom.OngoingCallService.STOP"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun startOrUpdate(context: Context) {
            val intent = Intent(context, OngoingCallService::class.java).apply {
                action = ACTION_START_OR_UPDATE
            }
            if (isRunning) {
                context.startService(intent)
            } else {
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context) {
            if (!isRunning) {
                runCatching { context.stopService(Intent(context, OngoingCallService::class.java)) }
                return
            }
            val intent = Intent(context, OngoingCallService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.startService(intent) }
                .onFailure { context.stopService(Intent(context, OngoingCallService::class.java)) }
        }
    }
}
