package com.callator.telecom

import android.content.Intent
import android.os.Build
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import com.callator.CallatorApplication
import com.callator.ui.InCallActivity

/**
 * Replaces the system Phone In-Call UI when Callator holds ROLE_DIALER.
 */
class CallatorInCallService : InCallService() {

    private val callRepository: CallRepository
        get() = (application as CallatorApplication).callRepository

    private val settingsRepository
        get() = (application as CallatorApplication).settingsRepository

    private lateinit var ringtonePlayer: CallRingtonePlayer

    private val callCallback = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) {
            callRepository.onCallStateChanged(call, state)
            syncCallAlerts(call, state)
        }

        override fun onDetailsChanged(call: Call, details: Call.Details) {
            callRepository.onCallDetailsChanged(call)
            syncCallAlerts(call, CallRepository.callStateCompat(call))
        }
    }

    override fun onCreate() {
        super.onCreate()
        ringtonePlayer = CallRingtonePlayer(this)
        callRepository.attachInCallService(this)
    }

    override fun onDestroy() {
        ringtonePlayer.stop()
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
            return
        }

        syncCallAlerts(call, state)

        runCatching {
            val intent = Intent(this, InCallActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(intent)
        }
    }

    override fun onSilenceRinger() {
        super.onSilenceRinger()
        ringtonePlayer.stop()
    }

    override fun onCallRemoved(call: Call) {
        runCatching { call.unregisterCallback(callCallback) }
        ringtonePlayer.stop()
        CallNotificationHelper.cancelAllCallNotifications(this)
        callRepository.onCallRemoved(call)
        super.onCallRemoved(call)
    }

    private fun syncCallAlerts(call: Call, state: Int) {
        when {
            CallRepository.isRingingCallState(state) -> {
                ringtonePlayer.startRinging(settingsRepository.settings.value)
                CallNotificationHelper.showIncomingCallNotification(this, call)
            }

            state == Call.STATE_DISCONNECTED || state == Call.STATE_DISCONNECTING -> {
                ringtonePlayer.stop()
                CallNotificationHelper.cancelAllCallNotifications(this)
            }

            else -> {
                ringtonePlayer.stop()
                if (isIncomingCall(call, state) && state == Call.STATE_NEW) {
                    CallNotificationHelper.showIncomingCallNotification(this, call)
                } else {
                    val label = when (state) {
                        Call.STATE_ACTIVE -> "Ongoing call · Tap to open Callator"
                        Call.STATE_HOLDING -> "Call on hold · Tap to open Callator"
                        else -> "Calling... Tap to open Callator"
                    }
                    CallNotificationHelper.showOngoingCallNotification(this, call, label)
                }
            }
        }
    }

    private fun isIncomingCall(call: Call, state: Int): Boolean {
        if (CallRepository.isRingingCallState(state)) return true
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            call.details?.callDirection == Call.Details.DIRECTION_INCOMING
    }

    @Deprecated("Deprecated in API 34")
    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        @Suppress("DEPRECATION")
        super.onCallAudioStateChanged(audioState)
        callRepository.onAudioStateChanged(audioState)
    }
}
