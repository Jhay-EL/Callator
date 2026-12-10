package com.callator.telecom

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.core.net.toUri
import com.callator.CallatorApplication
import com.callator.R
import com.callator.ui.InCallActivity
import com.callator.ui.MainActivity

/**
 * Posts and clears high-priority CallStyle incoming and ongoing call notifications so Android
 * surfaces lock-screen call controls, the live status-bar in-call chip, and incoming call alerts.
 */
object CallNotificationHelper {

    private const val INCOMING_CHANNEL_ID = "callator_incoming_calls"
    private const val LEGACY_ONGOING_CHANNEL_ID = "callator_ongoing_calls"
    private const val ONGOING_CHANNEL_ID = "callator_ongoing_calls_v2"
    private const val MISSED_CALL_CHANNEL_ID = "callator_missed_calls"
    private const val INCOMING_NOTIFICATION_ID = 2001
    internal const val ONGOING_NOTIFICATION_ID = 2002
    internal const val MISSED_CALL_NOTIFICATION_ID = 2003
    private const val MISSED_DEDUP_WINDOW_MS = 5_000L

    private const val ONGOING_ACCENT_COLOR = 0xFF16A34A.toInt()
    private const val MISSED_ACCENT_COLOR = 0xFFDC2626.toInt()

    const val ACTION_ANSWER_CALL = "com.callator.telecom.ACTION_ANSWER_CALL"
    const val ACTION_DECLINE_CALL = "com.callator.telecom.ACTION_DECLINE_CALL"
    const val ACTION_HANGUP_CALL = "com.callator.telecom.ACTION_HANGUP_CALL"
    const val ACTION_TOGGLE_MUTE = "com.callator.telecom.ACTION_TOGGLE_MUTE"
    const val ACTION_TOGGLE_SPEAKER = "com.callator.telecom.ACTION_TOGGLE_SPEAKER"
    const val ACTION_TOGGLE_HOLD = "com.callator.telecom.ACTION_TOGGLE_HOLD"
    const val ACTION_CALL_BACK_MISSED = "com.callator.telecom.ACTION_CALL_BACK_MISSED"
    const val EXTRA_PHONE_NUMBER = "com.callator.telecom.EXTRA_PHONE_NUMBER"

    internal data class OngoingCallSnapshot(
        val displayName: String,
        val phoneNumber: String,
        val status: CallUiStatus,
        val connectedAtMillis: Long?,
        val isMuted: Boolean,
        val isSpeakerOn: Boolean,
        val isBluetoothOn: Boolean,
        val bluetoothDeviceName: String?,
        val isOnHold: Boolean,
        val canHold: Boolean,
    )

    @Volatile
    var isInCallUiVisible: Boolean = false
        private set

    @Volatile
    internal var currentOngoingSnapshot: OngoingCallSnapshot? = null
        private set

    private val missedCallLock = Any()
    private var localMissedCallCount: Int = 0
    private var lastMissedNumber: String? = null
    private var lastMissedAlertAtMillis: Long = 0L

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

    internal fun shouldPostOngoingCallNotification(status: CallUiStatus?): Boolean {
        return (status == CallUiStatus.DIALING) ||
            (status == CallUiStatus.ACTIVE) ||
            (status == CallUiStatus.HOLDING)
    }

    internal fun buildOngoingStatusSubtitle(snapshot: OngoingCallSnapshot): String {
        val base = when (snapshot.status) {
            CallUiStatus.ACTIVE -> "Ongoing call"
            CallUiStatus.HOLDING -> "On hold"
            CallUiStatus.DIALING -> "Calling..."
            CallUiStatus.RINGING -> "Incoming call"
            CallUiStatus.DISCONNECTED -> "Disconnected"
        }
        if (snapshot.status != CallUiStatus.ACTIVE) return base

        val extras = buildList {
            if (snapshot.isMuted) add("Muted")
            when {
                snapshot.isSpeakerOn -> add("Speaker")
                snapshot.isBluetoothOn -> add(
                    snapshot.bluetoothDeviceName?.takeIf { it.isNotBlank() } ?: "Bluetooth",
                )
            }
        }
        return if (extras.isEmpty()) base else "$base · ${extras.joinToString(" · ")}"
    }

    internal fun buildSnapshotFromState(callState: ActiveCallState): OngoingCallSnapshot {
        val displayName = callState.callerName?.takeIf { it.isNotBlank() }
            ?: callState.phoneNumber.takeIf { it.isNotBlank() }
            ?: "Ongoing call"
        return OngoingCallSnapshot(
            displayName = displayName,
            phoneNumber = callState.phoneNumber,
            status = callState.status,
            connectedAtMillis = callState.connectedAtMillis,
            isMuted = callState.isMuted,
            isSpeakerOn = callState.isSpeakerOn,
            isBluetoothOn = callState.isBluetoothOn,
            bluetoothDeviceName = callState.bluetoothDeviceName,
            isOnHold = callState.isOnHold,
            canHold = callState.canHold,
        )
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
            stopOngoingCallNotification(context)

            val (number, displayName, person) = resolveCallerMeta(call)
            val fullScreenPendingIntent = buildInCallPendingIntent(context)
            val answerPendingIntent = buildActionPendingIntent(context, 1, ACTION_ANSWER_CALL)
            val declinePendingIntent = buildActionPendingIntent(context, 2, ACTION_DECLINE_CALL)

            val notificationBuilder = NotificationCompat.Builder(context, INCOMING_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_call_ongoing)
                .setContentTitle(displayName)
                .setContentText(if (displayName != number) number else "Incoming call")
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOngoing(true)
                .setAutoCancel(false)
                .setOnlyAlertOnce(true)
                .setContentIntent(fullScreenPendingIntent)
                .addPerson(person)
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

    fun syncOngoingCallNotification(context: Context, callState: ActiveCallState?) {
        if ((callState == null) || !shouldPostOngoingCallNotification(callState.status)) {
            stopOngoingCallNotification(context)
            return
        }

        val snapshot = buildSnapshotFromState(callState)
        currentOngoingSnapshot = snapshot

        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureOngoingChannel(manager)
            manager.cancel(INCOMING_NOTIFICATION_ID)

            if (OngoingCallService.isRunning) {
                manager.notify(ONGOING_NOTIFICATION_ID, buildOngoingCallNotification(context, snapshot))
            } else {
                val fgsStarted = runCatching {
                    OngoingCallService.startOrUpdate(context)
                }.isSuccess
                if (!fgsStarted) {
                    manager.notify(ONGOING_NOTIFICATION_ID, buildOngoingCallNotification(context, snapshot))
                }
            }
        }
    }

    internal fun buildOngoingCallNotification(
        context: Context,
        explicitSnapshot: OngoingCallSnapshot? = currentOngoingSnapshot,
    ): Notification {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager != null) {
            ensureOngoingChannel(manager)
        }

        val snapshot = explicitSnapshot ?: OngoingCallSnapshot(
            displayName = "Ongoing call",
            phoneNumber = "",
            status = CallUiStatus.ACTIVE,
            connectedAtMillis = System.currentTimeMillis(),
            isMuted = false,
            isSpeakerOn = false,
            isBluetoothOn = false,
            bluetoothDeviceName = null,
            isOnHold = false,
            canHold = false,
        )

        val person = Person.Builder()
            .setName(snapshot.displayName)
            .setImportant(true)
            .build()
        val openPendingIntent = buildInCallPendingIntent(context)
        val hangUpPendingIntent = buildActionPendingIntent(context, 3, ACTION_HANGUP_CALL)
        val mutePendingIntent = buildActionPendingIntent(context, 4, ACTION_TOGGLE_MUTE)
        val speakerPendingIntent = buildActionPendingIntent(context, 5, ACTION_TOGGLE_SPEAKER)

        val builder = NotificationCompat.Builder(context, ONGOING_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_call_ongoing)
            .setContentTitle(snapshot.displayName)
            .setContentText(buildOngoingStatusSubtitle(snapshot))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setColor(ONGOING_ACCENT_COLOR)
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
            .addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(
                        context,
                        if (snapshot.isMuted) R.drawable.ic_call_mic_off else R.drawable.ic_call_mic,
                    ),
                    if (snapshot.isMuted) "Unmute" else "Mute",
                    mutePendingIntent,
                ).build(),
            )
            .addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(context, R.drawable.ic_call_speaker),
                    if (snapshot.isSpeakerOn) "Speaker On" else "Speaker",
                    speakerPendingIntent,
                ).build(),
            )

        if (snapshot.canHold) {
            val holdPendingIntent = buildActionPendingIntent(context, 6, ACTION_TOGGLE_HOLD)
            builder.addAction(
                NotificationCompat.Action.Builder(
                    IconCompat.createWithResource(
                        context,
                        if (snapshot.isOnHold) R.drawable.ic_call_play else R.drawable.ic_call_pause,
                    ),
                    if (snapshot.isOnHold) "Resume" else "Hold",
                    holdPendingIntent,
                ).build(),
            )
        }

        val connectTime = snapshot.connectedAtMillis
        if ((snapshot.status == CallUiStatus.ACTIVE) && (connectTime != null) && (connectTime > 0L)) {
            builder
                .setWhen(connectTime)
                .setShowWhen(true)
                .setUsesChronometer(true)
        } else {
            builder
                .setWhen(System.currentTimeMillis())
                .setShowWhen(false)
                .setUsesChronometer(false)
        }

        return builder.build()
    }

    fun stopOngoingCallNotification(context: Context) {
        currentOngoingSnapshot = null
        runCatching { OngoingCallService.stop(context) }
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(ONGOING_NOTIFICATION_ID)
        }
    }

    fun cancelIncomingCallNotification(context: Context) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(INCOMING_NOTIFICATION_ID)
        }
    }

    fun cancelAllCallNotifications(context: Context) {
        stopOngoingCallNotification(context)
        cancelIncomingCallNotification(context)
    }

    fun showMissedCallNotificationFromCall(context: Context, call: Call) {
        val meta = resolveCallerMeta(call)
        val rawNumber = meta.number.takeIf { it.isNotBlank() && (it != "Unknown") }
        val explicitName = meta.displayName.takeIf { it.isNotBlank() && (it != meta.number) && (it != "Unknown") }
        val resolvedName = explicitName ?: rawNumber?.let { lookupContactDisplayName(context, it) }
        val nextCount = synchronized(missedCallLock) {
            localMissedCallCount += 1
            localMissedCallCount
        }
        postMissedCallNotification(
            context = context,
            count = nextCount,
            phoneNumber = rawNumber,
            displayName = resolvedName,
            fromTelecomBroadcast = false,
        )
    }

    fun showMissedCallNotification(
        context: Context,
        count: Int,
        phoneNumber: String?,
    ) {
        if (count <= 0) {
            cancelMissedCallNotification(context)
            return
        }
        val cleanedNumber = phoneNumber?.trim()?.takeIf { it.isNotEmpty() && (it != "Unknown") }
        val resolvedName = cleanedNumber?.let { lookupContactDisplayName(context, it) }
        synchronized(missedCallLock) {
            localMissedCallCount = count
        }
        postMissedCallNotification(
            context = context,
            count = count,
            phoneNumber = cleanedNumber,
            displayName = resolvedName,
            fromTelecomBroadcast = true,
        )
    }

    fun cancelMissedCallNotification(context: Context) {
        synchronized(missedCallLock) {
            localMissedCallCount = 0
            lastMissedNumber = null
            lastMissedAlertAtMillis = 0L
        }
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            manager.cancel(MISSED_CALL_NOTIFICATION_ID)
        }
    }

    fun clearMissedCallsInTelecom(context: Context) {
        cancelMissedCallNotification(context)
        if (!DefaultDialerHelper.isDefaultDialer(context)) return
        runCatching {
            val telecomManager = context.getSystemService(TelecomManager::class.java) ?: return
            @SuppressLint("MissingPermission")
            telecomManager.cancelMissedCallsNotification()
        }
    }

    internal fun buildMissedCallNotificationCopy(
        count: Int,
        displayName: String?,
        phoneNumber: String?,
    ): Pair<String, String> {
        val cleanName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        val cleanNumber = phoneNumber?.trim()?.takeIf { it.isNotEmpty() && (it != "Unknown") }
        val callerLabel = cleanName ?: cleanNumber ?: "Unknown caller"
        return if (count <= 1) {
            "Missed call" to callerLabel
        } else {
            val subtitle = if ((cleanName != null) || (cleanNumber != null)) {
                "Latest: $callerLabel"
            } else {
                "Tap to view call history"
            }
            "$count missed calls" to subtitle
        }
    }

    private fun postMissedCallNotification(
        context: Context,
        count: Int,
        phoneNumber: String?,
        displayName: String?,
        fromTelecomBroadcast: Boolean,
    ) {
        runCatching {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureMissedCallChannel(manager)

            val now = System.currentTimeMillis()
            val suppressDuplicateAlert = synchronized(missedCallLock) {
                val isRecentDuplicate = fromTelecomBroadcast &&
                    (lastMissedAlertAtMillis > 0L) &&
                    ((now - lastMissedAlertAtMillis) <= MISSED_DEDUP_WINDOW_MS) &&
                    (lastMissedNumber == phoneNumber)
                if (!isRecentDuplicate) {
                    lastMissedAlertAtMillis = now
                    lastMissedNumber = phoneNumber
                }
                isRecentDuplicate
            }

            val (title, text) = buildMissedCallNotificationCopy(
                count = count,
                displayName = displayName,
                phoneNumber = phoneNumber,
            )
            val openRecentsIntent = Intent(context, MainActivity::class.java).apply {
                action = MainActivity.ACTION_OPEN_RECENTS
                putExtra(MainActivity.EXTRA_OPEN_RECENTS, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val contentPendingIntent = PendingIntent.getActivity(
                context,
                10,
                openRecentsIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val builder = NotificationCompat.Builder(context, MISSED_CALL_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_missed_call)
                .setContentTitle(title)
                .setContentText(text)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setColor(MISSED_ACCENT_COLOR)
                .setAutoCancel(true)
                .setShowWhen(true)
                .setWhen(now)
                .setNumber(count.coerceAtLeast(1))
                .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
                .setContentIntent(contentPendingIntent)
                .setSilent(suppressDuplicateAlert)

            if (phoneNumber != null) {
                val person = Person.Builder()
                    .setName(displayName ?: phoneNumber)
                    .setUri("tel:$phoneNumber")
                    .build()
                builder.addPerson(person)

                val callBackIntent = Intent(context, CallActionReceiver::class.java).apply {
                    action = ACTION_CALL_BACK_MISSED
                    putExtra(EXTRA_PHONE_NUMBER, phoneNumber)
                }
                val callBackPendingIntent = PendingIntent.getBroadcast(
                    context,
                    11,
                    callBackIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(
                    R.drawable.ic_call_ongoing,
                    "Call back",
                    callBackPendingIntent,
                )

                val smsIntent = Intent(Intent.ACTION_SENDTO, "smsto:$phoneNumber".toUri()).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val smsPendingIntent = PendingIntent.getActivity(
                    context,
                    12,
                    smsIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
                builder.addAction(
                    android.R.drawable.ic_dialog_email,
                    "Message",
                    smsPendingIntent,
                )
            }

            manager.notify(MISSED_CALL_NOTIFICATION_ID, builder.build())
        }
    }

    private fun lookupContactDisplayName(context: Context, phoneNumber: String): String? {
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts) return null

        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber),
        )
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
            }
        }.getOrNull()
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
        val personBuilder = Person.Builder()
            .setName(displayName)
            .setImportant(true)
        if (number != "Unknown") {
            personBuilder.setUri("tel:$number")
        }
        val person = personBuilder.build()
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
            setSound(null, null)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureOngoingChannel(manager: NotificationManager) {
        runCatching { manager.deleteNotificationChannel(LEGACY_ONGOING_CHANNEL_ID) }
        val channel = NotificationChannel(
            ONGOING_CHANNEL_ID,
            "Ongoing Calls",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Status bar in-call indicator and lock screen call controls"
            setSound(null, null)
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureMissedCallChannel(manager: NotificationManager) {
        val channel = NotificationChannel(
            MISSED_CALL_CHANNEL_ID,
            "Missed Calls",
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            description = "Notifications for missed phone calls"
            setShowBadge(true)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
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

            CallNotificationHelper.ACTION_TOGGLE_MUTE -> {
                app.callRepository.toggleMute()
            }

            CallNotificationHelper.ACTION_TOGGLE_SPEAKER -> {
                app.callRepository.toggleSpeaker()
            }

            CallNotificationHelper.ACTION_TOGGLE_HOLD -> {
                app.callRepository.toggleHold()
            }

            CallNotificationHelper.ACTION_CALL_BACK_MISSED -> {
                val number = intent.getStringExtra(CallNotificationHelper.EXTRA_PHONE_NUMBER)
                CallNotificationHelper.clearMissedCallsInTelecom(context)
                if (!number.isNullOrBlank()) {
                    app.callRepository.placeOutgoingCall(number)
                }
            }
        }
    }
}
