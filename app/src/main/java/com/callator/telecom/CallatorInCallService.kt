package com.callator.telecom

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import android.telecom.DisconnectCause
import android.telecom.InCallService
import com.callator.CallatorApplication
import com.callator.ui.InCallActivity

/**
 * Replaces the system Phone In-Call UI when Callator holds ROLE_DIALER.
 */
class CallatorInCallService : InCallService() {

    private val callRepository: CallRepository
        get() = (application as CallatorApplication).callRepository

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingIncomingNotificationRunnable: Runnable? = null
    private val notifiedMissedCalls = mutableSetOf<Call>()

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            callRepository.onCallStateChanged(call, state)
            syncCallAlerts(call, state)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            callRepository.onCallDetailsChanged(call)
            syncCallAlerts(call, CallRepository.callStateCompat(call))
        }

        override fun onChildrenChanged(call: Call, children: MutableList<Call>) {
            callRepository.onCallDetailsChanged(call)
        }

        override fun onConferenceableCallsChanged(call: Call, conferenceableCalls: MutableList<Call>) {
            callRepository.onCallDetailsChanged(call)
        }
    }

    override fun onCreate() {
        super.onCreate()
        callRepository.attachInCallService(this)
    }

    override fun onDestroy() {
        cancelPendingIncomingNotification()
        notifiedMissedCalls.clear()
        CallNotificationHelper.cancelAllCallNotifications(this)
        callRepository.attachInCallService(null)
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        call.registerCallback(callCallback)
        callRepository.onCallAdded(call)

        val state = CallRepository.callStateCompat(call)
        if (state == Call.STATE_DISCONNECTED) {
            maybeNotifyMissedCall(call)
            return
        }

        val isIncomingRinging = CallRepository.isRingingCallState(state) ||
            (isIncomingCall(call, state) && (state == Call.STATE_NEW))

        if (isIncomingRinging) {
            val interruptionFilter = getSystemService(NotificationManager::class.java)
                ?.currentInterruptionFilter
                ?: NotificationManager.INTERRUPTION_FILTER_ALL
            if (shouldAutoLaunchIncomingActivity(interruptionFilter)) {
                launchInCallActivity()
                scheduleOrShowIncomingNotification(call)
            } else {
                // When Do Not Disturb / Samsung Modes & Routines is active, avoid waking the
                // screen via direct startActivity(). Let Android's CallStyle fullScreenIntent
                // evaluate DND & Mode contact exceptions natively.
                cancelPendingIncomingNotification()
                CallNotificationHelper.showIncomingCallNotification(this, call)
            }
        } else {
            syncCallAlerts(call, state)
            launchInCallActivity()
        }
    }

    override fun onCallRemoved(call: Call) {
        runCatching { call.unregisterCallback(callCallback) }
        maybeNotifyMissedCall(call)
        notifiedMissedCalls.remove(call)
        cancelPendingIncomingNotification()
        CallNotificationHelper.cancelAllCallNotifications(this)
        callRepository.onCallRemoved(call)
        super.onCallRemoved(call)
    }

    private fun launchInCallActivity() {
        runCatching {
            val intent = Intent(this, InCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    private fun scheduleOrShowIncomingNotification(call: Call) {
        cancelPendingIncomingNotification()
        if (CallNotificationHelper.isInCallUiVisible) {
            CallNotificationHelper.cancelIncomingCallNotification(this)
            return
        }

        val keyguardLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val isInteractive = getSystemService(PowerManager::class.java)?.isInteractive != false

        if (!shouldDeferIncomingHeadsUp(keyguardLocked = keyguardLocked, isInteractive = isInteractive)) {
            CallNotificationHelper.showIncomingCallNotification(this, call)
            return
        }

        // Wait briefly so direct InCallActivity launch doesn't flash a duplicate heads-up popup
        // on top of the active call screen; post heads-up if background launch was suppressed.
        val runnable = Runnable {
            pendingIncomingNotificationRunnable = null
            val latestState = CallRepository.callStateCompat(call)
            val stillIncoming = CallRepository.isRingingCallState(latestState) ||
                (isIncomingCall(call, latestState) && (latestState == Call.STATE_NEW))
            if (CallNotificationHelper.shouldPostIncomingCallNotification(
                    isInCallUiVisible = CallNotificationHelper.isInCallUiVisible,
                    isRinging = stillIncoming,
                )
            ) {
                CallNotificationHelper.showIncomingCallNotification(this, call)
            }
        }
        pendingIncomingNotificationRunnable = runnable
        mainHandler.postDelayed(runnable, INCOMING_HEADS_UP_FALLBACK_DELAY_MS)
    }

    private fun cancelPendingIncomingNotification() {
        pendingIncomingNotificationRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingIncomingNotificationRunnable = null
    }

    private fun syncCallAlerts(call: Call, state: Int) {
        when {
            CallRepository.isRingingCallState(state) -> {
                if (CallNotificationHelper.isInCallUiVisible) {
                    cancelPendingIncomingNotification()
                    CallNotificationHelper.cancelIncomingCallNotification(this)
                } else if (pendingIncomingNotificationRunnable == null) {
                    CallNotificationHelper.showIncomingCallNotification(this, call)
                }
            }

            (state == Call.STATE_DISCONNECTED) || (state == Call.STATE_DISCONNECTING) -> {
                if (state == Call.STATE_DISCONNECTED) {
                    maybeNotifyMissedCall(call)
                }
                cancelPendingIncomingNotification()
                CallNotificationHelper.cancelAllCallNotifications(this)
            }

            else -> {
                if (isIncomingCall(call, state) && (state == Call.STATE_NEW)) {
                    if (CallNotificationHelper.isInCallUiVisible) {
                        cancelPendingIncomingNotification()
                        CallNotificationHelper.cancelIncomingCallNotification(this)
                    } else if (pendingIncomingNotificationRunnable == null) {
                        CallNotificationHelper.showIncomingCallNotification(this, call)
                    }
                } else {
                    cancelPendingIncomingNotification()
                    CallNotificationHelper.syncOngoingCallNotification(
                        this,
                        callRepository.activeCall.value,
                    )
                }
            }
        }
    }

    private fun maybeNotifyMissedCall(call: Call) {
        if (!notifiedMissedCalls.contains(call) && isMissedDisconnectCause(call.details?.disconnectCause?.code)) {
            notifiedMissedCalls.add(call)
            CallNotificationHelper.showMissedCallNotificationFromCall(this, call)
        }
    }

    private fun isIncomingCall(call: Call, state: Int): Boolean {
        return CallRepository.isRingingCallState(state) ||
            ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) &&
                (call.details?.callDirection == Call.Details.DIRECTION_INCOMING))
    }

    @Deprecated("Deprecated in API 34")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        @Suppress("DEPRECATION")
        super.onCallAudioStateChanged(audioState)
        callRepository.onAudioStateChanged(audioState)
    }

    override fun onMuteStateChanged(isMuted: Boolean) {
        super.onMuteStateChanged(isMuted)
        callRepository.onMuteStateChanged(isMuted)
    }

    override fun onCallEndpointChanged(callEndpoint: CallEndpoint) {
        super.onCallEndpointChanged(callEndpoint)
        callRepository.onCallEndpointChanged(callEndpoint)
    }

    override fun onAvailableCallEndpointsChanged(availableEndpoints: List<CallEndpoint>) {
        super.onAvailableCallEndpointsChanged(availableEndpoints)
        callRepository.onAvailableCallEndpointsChanged(availableEndpoints)
    }

    internal companion object {
        private const val INCOMING_HEADS_UP_FALLBACK_DELAY_MS = 250L

        internal fun shouldDeferIncomingHeadsUp(
            keyguardLocked: Boolean,
            isInteractive: Boolean,
        ): Boolean {
            return !keyguardLocked && isInteractive
        }

        internal fun shouldAutoLaunchIncomingActivity(interruptionFilter: Int): Boolean {
            return interruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
        }

        internal fun isMissedDisconnectCause(disconnectCauseCode: Int?): Boolean {
            return disconnectCauseCode == DisconnectCause.MISSED
        }
    }
}
