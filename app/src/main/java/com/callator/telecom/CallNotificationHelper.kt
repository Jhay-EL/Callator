package com.callator.telecom

import android.annotation.SuppressLint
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

    private const val INCOMING_CHANNEL_ID = "callator_incoming_calls"
    private const val ONGOING_CHANNEL_ID = "callator_ongoing_calls"
    private const val INCOMING_NOTIFICATION_ID = 2001
    private const val ONGOING_NOTIFICATION_ID = 2002

    const val ACTION_ANSWER_CALL = "com.callator.telecom.ACTION_ANSWER_CALL"
    const val ACTION_DECLINE_CALL = "com.callator.telecom.ACTION_DECLINE_CALL"
    const val ACTION_HANGUP_CALL = "com.callator.telecom.ACTION_HANGUP_CALL"

    @Volatile
    var isInCallUiVisible: Boolean = false
        private set

    fun setInCallUiVisible(context: Context, visible: Boolean) {
        isInCallUiVisible = visible
        if (visible) {
            cancelIncomingCallNotification(context)
        }
    }

    internal fun shouldPostIncomingCallNotification(
        isInCallUiVisible: Boolean,
        isRinging: Boolean,
    ): Boolean {
        return isRinging && !isInCallUiVisible
    }

    private data class CallerMeta(
        val number: String,
        val displayName: String,
        val person: Person,
    )

    fun showIncomingCallNotification(context: Context, call: Call) {
        if (isInCallUiVisible) {
            cancelIncomingCallNotification(context)
            return
        }
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureIncomingChannel(manager)
            manager.cancel(ONGOING_NOTIFICATION_ID)

            val (number, displayName, person) = resolveCallerMeta(call)
            val fullScreenPendingIntent = buildInCallPendingIntent(context)
            val answerPendingIntent = buildActionPendingIntent(context, 1, ACTION_ANSWER_CALL)
            val declinePendingIntent = buildActionPendingIntent(context, 2, ACTION_DECLINE_CALL)

            val notificationBuilder = NotificationCompat.Builder(context, INCOMING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_callator_notification)
                .setContentTitle(displayName)
                .setContentText(if (displayName != number) number else "Incoming call")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(fullScreenPendingIntent)
                .setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(
                        person,
                        declinePendingIntent,
                        answerPendingIntent,
                    ),
                )
            if ((Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ||
                manager.canUseFullScreenIntent()
            ) {
                @SuppressLint("FullScreenIntentPolicy")
                notificationBuilder.setFullScreenIntent(fullScreenPendingIntent, true)
            }

            manager.notify(INCOMING_NOTIFICATION_ID, notificationBuilder.build())
        }
    }

    fun showOngoingCallNotification(
        context: Context,
        call: Call,
        statusLabel: String,
    ) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureOngoingChannel(manager)
            manager.cancel(INCOMING_NOTIFICATION_ID)

            val (_, displayName, person) = resolveCallerMeta(call)
            val openPendingIntent = buildInCallPendingIntent(context)
            val hangUpPendingIntent = buildActionPendingIntent(context, 3, ACTION_HANGUP_CALL)

            val notification = NotificationCompat.Builder(context, ONGOING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_callator_notification)
                .setContentTitle(displayName)
                .setContentText(statusLabel)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(openPendingIntent)
                .setStyle(
                    NotificationCompat.CallStyle.forOngoingCall(
                        person,
                        hangUpPendingIntent,
                    ),
                )
                .build()

            manager.notify(ONGOING_NOTIFICATION_ID, notification)
        }
    }

    fun cancelIncomingCallNotification(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(INCOMING_NOTIFICATION_ID)
        }
    }

    fun cancelAllCallNotifications(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(INCOMING_NOTIFICATION_ID)
            manager.cancel(ONGOING_NOTIFICATION_ID)
        }
    }

    private fun resolveCallerMeta(call: Call): CallerMeta {
        val details = call.details
        val number = details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        val displayName = details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                details?.contactDisplayName?.takeIf { it.isNotBlank() }
            } else {
                null
            })
            ?: number
        val person = Person.Builder()
            .setName(displayName)
            .setImportant(true)
            .build()
        return CallerMeta(number = number, displayName = displayName, person = person)
    }

    private fun buildInCallPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, InCallActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_USER_ACTION,
            )
        }
        return PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun buildActionPendingIntent(
        context: Context,
        requestCode: Int,
        action: String,
    ): PendingIntent {
        val intent = Intent(context, CallActionReceiver::class.java).apply {
            this.action = action
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureIncomingChannel(manager: NotificationManager) {
        val channel = NotificationChannel(
            INCOMING_CHANNEL_ID,
            "Incoming Calls",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Incoming phone call alerts"
            // Telecom handles system ringtone/vibration when IN_CALL_SERVICE_RINGING is false.
            setSound(null, null)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureOngoingChannel(manager: NotificationManager) {
        val channel = NotificationChannel(
            ONGOING_CHANNEL_ID,
            "Ongoing Calls",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Ongoing and dialing phone calls"
            setSound(null, null)
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }
}

class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val app = (context.applicationContext as? CallatorApplication) ?: return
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

            CallNotificationHelper.ACTION_DECLINE_CALL,
            CallNotificationHelper.ACTION_HANGUP_CALL,
            -> {
                CallNotificationHelper.cancelAllCallNotifications(context)
                app.callRepository.disconnectOrRejectCall()
            }
        }
    }
}
