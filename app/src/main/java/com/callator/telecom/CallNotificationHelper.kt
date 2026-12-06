package com.callator.telecom

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.telecom.Call
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.callator.CallatorApplication
import com.callator.R
import com.callator.ui.InCallActivity

/**
 * Posts and clears the high-priority CallStyle incoming-call notification so Android 14+
 * Telecom reliably wakes the lock screen (via fullScreenIntent) or shows an Answer/Decline
 * heads-up banner without risking background activity launch failures.
 */
object CallNotificationHelper {

    private const val CHANNEL_ID = "callator_incoming_calls"
    private const val INCOMING_NOTIFICATION_ID = 2001

    const val ACTION_ANSWER_CALL = "com.callator.telecom.ACTION_ANSWER_CALL"
    const val ACTION_DECLINE_CALL = "com.callator.telecom.ACTION_DECLINE_CALL"

    fun showIncomingCallNotification(context: Context, call: Call) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureChannel(manager)

            val details = call.details
            val number = details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
            val displayName = details?.callerDisplayName?.takeIf { it.isNotBlank() }
                ?: (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    details?.contactDisplayName?.takeIf { it.isNotBlank() }
                } else {
                    null
                })
                ?: number

            val fullScreenIntent = Intent(context, InCallActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_USER_ACTION
                )
            }
            val fullScreenPendingIntent = PendingIntent.getActivity(
                context,
                0,
                fullScreenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val answerIntent = Intent(context, CallActionReceiver::class.java).apply {
                action = ACTION_ANSWER_CALL
            }
            val answerPendingIntent = PendingIntent.getBroadcast(
                context,
                1,
                answerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val declineIntent = Intent(context, CallActionReceiver::class.java).apply {
                action = ACTION_DECLINE_CALL
            }
            val declinePendingIntent = PendingIntent.getBroadcast(
                context,
                2,
                declineIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val caller = Person.Builder()
                .setName(displayName)
                .setImportant(true)
                .build()

            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_callator_notification)
                .setContentTitle(displayName)
                .setContentText(if (displayName != number) number else "Incoming call")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setContentIntent(fullScreenPendingIntent)
                .setFullScreenIntent(fullScreenPendingIntent, true)
                .setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(
                        caller,
                        declinePendingIntent,
                        answerPendingIntent
                    )
                )
                .build()

            manager.notify(INCOMING_NOTIFICATION_ID, notification)
        }
    }

    fun cancelIncomingCallNotification(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(INCOMING_NOTIFICATION_ID)
        }
    }

    private fun ensureChannel(manager: NotificationManager) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Incoming Calls",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Incoming phone call alerts"
                // Telecom handles system ringtone/vibration when IN_CALL_SERVICE_RINGING is false.
                setSound(null, null)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            }
            manager.createNotificationChannel(channel)
        }
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = context.applicationContext as? CallatorApplication ?: return
        when (intent?.action) {
            CallNotificationHelper.ACTION_ANSWER_CALL -> {
                CallNotificationHelper.cancelIncomingCallNotification(context)
                app.callRepository.answerCall()
                runCatching {
                    val uiIntent = Intent(context, InCallActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    }
                    context.startActivity(uiIntent)
                }
            }

            CallNotificationHelper.ACTION_DECLINE_CALL -> {
                CallNotificationHelper.cancelIncomingCallNotification(context)
                app.callRepository.disconnectOrRejectCall()
            }
        }
    }
}
