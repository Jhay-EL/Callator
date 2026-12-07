package com.callator.telecom

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.core.content.ContextCompat
import com.callator.data.CallDirection
import com.callator.data.CallHistoryStore
import com.callator.data.SavedCallRecord
import com.callator.data.SavedCaption
import com.callator.service.CallTranslationController
import com.callator.service.CallTranslationService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class CallUiStatus {
    RINGING,
    DIALING,
    ACTIVE,
    HOLDING,
    DISCONNECTED
}

data class ActiveCallState(
    val phoneNumber: String,
    val callerName: String?,
    val status: CallUiStatus,
    val connectedAtMillis: Long?,
    val isMuted: Boolean,
    val isSpeakerOn: Boolean,
)

data class RecentCallItem(
    val number: String,
    val name: String?,
    val type: Int,
    val timestampMillis: Long,
    val durationSeconds: Long,
)

class CallRepository(
    private val context: Context,
    private val callHistoryStore: CallHistoryStore,
    private val translationController: CallTranslationController,
) {

    private val _activeCall = MutableStateFlow<ActiveCallState?>(null)
    val activeCall: StateFlow<ActiveCallState?> = _activeCall.asStateFlow()

    private var inCallService: InCallService? = null
    private var currentCall: Call? = null
    private var isMuted: Boolean = false
    private var isSpeakerOn: Boolean = false

    private var currentDirection: CallDirection = CallDirection.INCOMING
    private var callCreatedAtMillis: Long = 0L
    private var hasSavedCurrentCall: Boolean = false
    private var hasActivatedCurrentCall: Boolean = false

    fun attachInCallService(service: InCallService?) {
        inCallService = service
    }

    fun onCallAdded(call: Call) {
        val existing = currentCall
        if ((existing != null) && (existing !== call)) {
            val existingState = callStateCompat(existing)
            if ((existingState != Call.STATE_DISCONNECTED) &&
                (existingState != Call.STATE_DISCONNECTING)
            ) {
                // Keep tracking the primary call rather than hijacking or dropping it.
                return
            }
            finalizeCurrentCall()
        }

        val isNewCall = currentCall !== call
        currentCall = call
        val initialState = callStateCompat(call)
        if (isNewCall) {
            hasSavedCurrentCall = false
            hasActivatedCurrentCall = false
            callCreatedAtMillis = System.currentTimeMillis()
            currentDirection = resolveDirection(call, initialState)
            translationController.startNewCallSession(currentDirection)
        }
        updateCallSnapshot(call, initialState)
        activateCurrentCallIfNeeded(initialState)
    }

    fun onCallDetailsChanged(call: Call) {
        if (call !== currentCall) return
        val state = callStateCompat(call)
        currentDirection = resolveDirection(call, state)
        updateCallSnapshot(call, state)
        activateCurrentCallIfNeeded(state)
    }

    fun onCallStateChanged(call: Call, state: Int) {
        if (call !== currentCall) return
        if (state == Call.STATE_RINGING) {
            currentDirection = CallDirection.INCOMING
        } else if ((state == Call.STATE_DIALING) || (state == Call.STATE_CONNECTING)) {
            currentDirection = CallDirection.OUTGOING
        }

        updateCallSnapshot(call, state)
        activateCurrentCallIfNeeded(state)

        if (state == Call.STATE_DISCONNECTED) {
            finalizeCurrentCall()
        }
    }

    private fun activateCurrentCallIfNeeded(state: Int) {
        if (!shouldActivateOnState(state, hasActivatedCurrentCall)) return
        hasActivatedCurrentCall = true
        translationController.onCallActivated(currentDirection)
        CallTranslationService.startAutoFeaturesIfEnabled(context)
    }

    fun onCallRemoved(call: Call) {
        if (call === currentCall) {
            finalizeCurrentCall()
            currentCall = null
            _activeCall.value = null
        }
    }

    private fun finalizeCurrentCall() {
        if (hasSavedCurrentCall) {
            CallTranslationService.stopAll(context)
            return
        }
        hasSavedCurrentCall = true
        hasActivatedCurrentCall = false

        val (captions, recordingPath, intention) = translationController.finishCallAndSnapshot()
        CallTranslationService.stopAll(context)

        val active = _activeCall.value
        val startedAt = active?.connectedAtMillis ?: callCreatedAtMillis
        val durationSec = if (active?.connectedAtMillis != null) {
            ((System.currentTimeMillis() - active.connectedAtMillis) / 1000L).coerceAtLeast(0L)
        } else {
            0L
        }

        val savedCaptions = captions
            .asSequence()
            .filter { (_, translatedEnglish, originalSpeech) ->
                translatedEnglish.isNotBlank() || originalSpeech.isNotBlank()
            }
            .map { (_, translatedEnglish, originalSpeech, _, timestampMillis) ->
                SavedCaption(
                    translatedEnglish = translatedEnglish.trim(),
                    originalSpeech = originalSpeech.trim(),
                    timestampMillis = timestampMillis,
                )
            }
            .toList()

        callHistoryStore.saveRecord(
            SavedCallRecord(
                phoneNumber = active?.phoneNumber ?: "Unknown",
                callerName = active?.callerName,
                direction = currentDirection,
                startedAtMillis = startedAt,
                durationSeconds = durationSec,
                captions = savedCaptions,
                recordingPath = recordingPath,
                intention = intention,
            ),
        )
    }

    @Suppress("DEPRECATION")
    fun onAudioStateChanged(audioState: CallAudioState) {
        isMuted = audioState.isMuted
        isSpeakerOn = (audioState.route and CallAudioState.ROUTE_SPEAKER) != 0
        _activeCall.value = _activeCall.value?.copy(
            isMuted = isMuted,
            isSpeakerOn = isSpeakerOn,
        )
    }

    fun answerCall() {
        currentCall?.answer(VideoProfile.STATE_AUDIO_ONLY)
    }

    fun disconnectOrRejectCall() {
        val call = currentCall ?: return
        val state = callStateCompat(call)
        if (isRingingCallState(state)) {
            call.reject(false, null)
        } else {
            call.disconnect()
        }
    }

    fun syncIncomingNotificationIfRinging(context: Context) {
        val call = currentCall ?: return
        val state = callStateCompat(call)
        val isRinging = isRingingCallState(state) ||
            ((state == Call.STATE_NEW) && (resolveDirection(call, state) == CallDirection.INCOMING))
        if (CallNotificationHelper.shouldPostIncomingCallNotification(
                isInCallUiVisible = CallNotificationHelper.isInCallUiVisible,
                isRinging = isRinging,
            )
        ) {
            CallNotificationHelper.showIncomingCallNotification(context, call)
        }
    }

    @Suppress("DEPRECATION")
    fun toggleMute() {
        val service = inCallService ?: return
        val nextMuted = !isMuted
        service.setMuted(nextMuted)
        isMuted = nextMuted
        _activeCall.value = _activeCall.value?.copy(isMuted = nextMuted)
    }

    @Suppress("DEPRECATION")
    fun toggleSpeaker() {
        val service = inCallService ?: return
        val nextSpeaker = !isSpeakerOn
        val route = if (nextSpeaker) {
            CallAudioState.ROUTE_SPEAKER
        } else {
            CallAudioState.ROUTE_WIRED_OR_EARPIECE
        }
        service.setAudioRoute(route)
        isSpeakerOn = nextSpeaker
        _activeCall.value = _activeCall.value?.copy(isSpeakerOn = nextSpeaker)
    }

    fun placeOutgoingCall(number: String) {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CALL_PHONE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return

        val telecomManager = context.getSystemService(TelecomManager::class.java) ?: return
        val uri = Uri.fromParts("tel", trimmed, null)
        telecomManager.placeCall(uri, Bundle())
    }

    @SuppressLint("Range")
    fun loadRecentCalls(limit: Int = 40): List<RecentCallItem> {
        val hasPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALL_LOG,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return emptyList()

        val results = mutableListOf<RecentCallItem>()
        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )

        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            null,
            null,
            "${CallLog.Calls.DATE} DESC",
        )?.use { cursor ->
            val numberIdx = cursor.getColumnIndex(CallLog.Calls.NUMBER)
            val nameIdx = cursor.getColumnIndex(CallLog.Calls.CACHED_NAME)
            val typeIdx = cursor.getColumnIndex(CallLog.Calls.TYPE)
            val dateIdx = cursor.getColumnIndex(CallLog.Calls.DATE)
            val durationIdx = cursor.getColumnIndex(CallLog.Calls.DURATION)

            while (cursor.moveToNext() && (results.size < limit)) {
                val number = if (numberIdx >= 0) cursor.getString(numberIdx).orEmpty() else ""
                if (number.isBlank()) continue
                results.add(
                    RecentCallItem(
                        number = number,
                        name = if (nameIdx >= 0) cursor.getString(nameIdx) else null,
                        type = if (typeIdx >= 0) cursor.getInt(typeIdx) else CallLog.Calls.INCOMING_TYPE,
                        timestampMillis = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L,
                        durationSeconds = if (durationIdx >= 0) cursor.getLong(durationIdx) else 0L,
                    ),
                )
            }
        }
        return results
    }

    private fun updateCallSnapshot(call: Call, explicitState: Int = callStateCompat(call)) {
        val details = call.details
        val rawNumber = details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        val displayName = details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                details?.contactDisplayName?.takeIf { it.isNotBlank() }
            } else {
                null
            })
            ?: lookupContactName(rawNumber)

        val status = mapCallUiStatus(explicitState, currentDirection)

        val connectedAt = if (status == CallUiStatus.ACTIVE) {
            _activeCall.value?.connectedAtMillis
                ?: details?.connectTimeMillis?.takeIf { it > 0L }
                ?: System.currentTimeMillis()
        } else {
            _activeCall.value?.connectedAtMillis
        }

        _activeCall.value = ActiveCallState(
            phoneNumber = rawNumber,
            callerName = displayName,
            status = status,
            connectedAtMillis = connectedAt,
            isMuted = isMuted,
            isSpeakerOn = isSpeakerOn,
        )
    }

    private fun lookupContactName(phoneNumber: String): String? {
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasContacts || (phoneNumber == "Unknown")) return null

        val uri = Uri.withAppendedPath(
            ContactsContract.PhoneLookup.CONTENT_FILTER_URI,
            Uri.encode(phoneNumber),
        )
        return try {
            context.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun resolveDirection(call: Call, state: Int): CallDirection {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            call.details?.callDirection?.let { direction ->
                when (direction) {
                    Call.Details.DIRECTION_INCOMING -> return CallDirection.INCOMING
                    Call.Details.DIRECTION_OUTGOING -> return CallDirection.OUTGOING
                    Call.Details.DIRECTION_UNKNOWN -> Unit
                }
            }
        }
        if (isRingingCallState(state)) {
            return CallDirection.INCOMING
        }
        if ((state == Call.STATE_DIALING) || (state == Call.STATE_CONNECTING)) {
            return CallDirection.OUTGOING
        }
        return currentDirection
    }

    internal companion object {
        @Suppress("DEPRECATION")
        internal fun callStateCompat(call: Call): Int {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                call.details?.state ?: Call.STATE_NEW
            } else {
                call.state
            }
        }

        internal fun isRingingCallState(state: Int): Boolean {
            return (state == Call.STATE_RINGING) ||
                ((Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) && (state == Call.STATE_SIMULATED_RINGING))
        }

        internal fun shouldActivateOnState(state: Int, alreadyActivated: Boolean): Boolean {
            return (state == Call.STATE_ACTIVE) && !alreadyActivated
        }

        internal fun mapCallUiStatus(state: Int, direction: CallDirection): CallUiStatus {
            return when {
                isRingingCallState(state) -> CallUiStatus.RINGING
                (state == Call.STATE_DIALING) || (state == Call.STATE_CONNECTING) -> CallUiStatus.DIALING
                state == Call.STATE_ACTIVE -> CallUiStatus.ACTIVE
                state == Call.STATE_HOLDING -> CallUiStatus.HOLDING
                (state == Call.STATE_DISCONNECTED) || (state == Call.STATE_DISCONNECTING) ->
                    CallUiStatus.DISCONNECTED
                direction == CallDirection.INCOMING -> CallUiStatus.RINGING
                else -> CallUiStatus.DIALING
            }
        }
    }
}
