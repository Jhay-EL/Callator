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
import android.telecom.CallEndpoint
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.core.content.ContextCompat
import com.callator.audio.LowSignalEffectController
import com.callator.data.CallDirection
import com.callator.data.CallHistoryStore
import com.callator.data.SavedCallRecord
import com.callator.data.SavedCaption
import com.callator.service.CallTranslationController
import com.callator.service.CallTranslationService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executor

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
    val isOnHold: Boolean = false,
    val canHold: Boolean = false,
    val isBluetoothAvailable: Boolean = false,
    val isBluetoothOn: Boolean = false,
    val bluetoothDeviceName: String? = null,
    val isKnownContact: Boolean = false,
    val secondaryCallLabel: String? = null,
    val secondaryCallStatus: CallUiStatus? = null,
    val canSwapCalls: Boolean = false,
    val canMergeCalls: Boolean = false,
    val isConference: Boolean = false,
    val conferenceParticipantCount: Int = 0,
    val isLowSignalActive: Boolean = false,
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
    private val trackedCalls = mutableListOf<Call>()
    private var currentCall: Call? = null
    private var isMuted: Boolean = false
    private var isSpeakerOn: Boolean = false
    private var isBluetoothAvailable: Boolean = false
    private var isBluetoothOn: Boolean = false
    private var bluetoothDeviceName: String? = null
    private var availableEndpoints: List<CallEndpoint> = emptyList()
    private var activeEndpoint: CallEndpoint? = null
    private var usingModernEndpoints: Boolean = false
    private val lowSignalController = LowSignalEffectController()
    private var isLowSignalActive: Boolean = false
    private var preLowSignalMuted: Boolean = false

    private var currentDirection: CallDirection = CallDirection.INCOMING
    private var callCreatedAtMillis: Long = 0L
    private var hasSavedCurrentCall: Boolean = false
    private var hasActivatedCurrentCall: Boolean = false

    fun attachInCallService(service: InCallService?) {
        inCallService = service
        if (service == null) {
            availableEndpoints = emptyList()
            activeEndpoint = null
            usingModernEndpoints = false
        }
    }

    fun onCallAdded(call: Call) {
        if (hasParentConferenceCall(call)) {
            refreshPrimarySnapshot()
            return
        }

        val wasEmpty = trackedCalls.isEmpty()
        if (trackedCalls.none { it === call }) {
            trackedCalls.add(call)
        }

        if (wasEmpty) {
            hasSavedCurrentCall = false
            hasActivatedCurrentCall = false
            callCreatedAtMillis = System.currentTimeMillis()
            val initialState = callStateCompat(call)
            currentDirection = resolveDirection(call, initialState)
            translationController.startNewCallSession(currentDirection)
        }

        val primary = selectPrimaryCall()
        currentCall = primary
        val primaryState = primary?.let(::callStateCompat) ?: Call.STATE_NEW
        if (primary === call) {
            currentDirection = resolveDirection(call, primaryState)
        }
        if (primary != null) {
            updateCallSnapshot(primary, primaryState)
            activateCurrentCallIfNeeded(primaryState)
        }
    }

    fun onCallDetailsChanged(call: Call) {
        if (trackedCalls.none { it === call }) {
            // Conference child details change can still alter participant count on parent call
            refreshPrimarySnapshot()
            return
        }
        val primary = selectPrimaryCall()
        currentCall = primary
        if (call === primary) {
            val state = callStateCompat(call)
            currentDirection = resolveDirection(call, state)
            updateCallSnapshot(call, state)
            activateCurrentCallIfNeeded(state)
        } else {
            refreshPrimarySnapshot()
        }
    }

    fun onCallStateChanged(call: Call, state: Int) {
        if (trackedCalls.none { it === call }) {
            refreshPrimarySnapshot()
            return
        }

        if (state == Call.STATE_RINGING) {
            if (call === currentCall) currentDirection = CallDirection.INCOMING
        } else if ((state == Call.STATE_DIALING) || (state == Call.STATE_CONNECTING)) {
            if (call === currentCall) currentDirection = CallDirection.OUTGOING
        }

        if (state == Call.STATE_DISCONNECTED) {
            trackedCalls.removeAll { it === call }
            if (trackedCalls.isEmpty()) {
                stopLowSignalInternal()
                updateCallSnapshot(call, state)
                finalizeCurrentCall()
                currentCall = null
                CallNotificationHelper.cancelAllCallNotifications(context)
                return
            }
        }

        val primary = selectPrimaryCall()
        currentCall = primary
        if (primary != null) {
            val primaryState = callStateCompat(primary)
            updateCallSnapshot(primary, primaryState)
            activateCurrentCallIfNeeded(primaryState)
        }
    }

    private fun activateCurrentCallIfNeeded(state: Int) {
        if (!shouldActivateOnState(state, hasActivatedCurrentCall)) return
        hasActivatedCurrentCall = true
        translationController.onCallActivated(currentDirection)
        CallTranslationService.startAutoFeaturesIfEnabled(context)
    }

    fun onCallRemoved(call: Call) {
        trackedCalls.removeAll { it === call }
        if (trackedCalls.isEmpty()) {
            stopLowSignalInternal()
            finalizeCurrentCall()
            currentCall = null
            _activeCall.value = null
            isMuted = false
            isSpeakerOn = false
            isBluetoothAvailable = false
            isBluetoothOn = false
            bluetoothDeviceName = null
            CallNotificationHelper.cancelAllCallNotifications(context)
        } else {
            val primary = selectPrimaryCall()
            currentCall = primary
            if (primary != null) {
                updateCallSnapshot(primary, callStateCompat(primary))
            }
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
        if (!isLowSignalActive) {
            isMuted = audioState.isMuted
        }
        if (!usingModernEndpoints) {
            val route = audioState.route
            val mask = audioState.supportedRouteMask
            val btDevices = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { audioState.supportedBluetoothDevices }.getOrNull().orEmpty()
            } else {
                emptyList()
            }
            isSpeakerOn = (route and CallAudioState.ROUTE_SPEAKER) != 0
            isBluetoothOn = (route and CallAudioState.ROUTE_BLUETOOTH) != 0
            isBluetoothAvailable = ((mask and CallAudioState.ROUTE_BLUETOOTH) != 0) || btDevices.isNotEmpty()
            bluetoothDeviceName = if (isBluetoothAvailable) "Bluetooth" else null
        }
        updateAudioFieldsInSnapshot()
    }

    fun onMuteStateChanged(muted: Boolean) {
        if (!isLowSignalActive) {
            isMuted = muted
            updateAudioFieldsInSnapshot()
        }
    }

    fun onCallEndpointChanged(endpoint: CallEndpoint) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        usingModernEndpoints = true
        activeEndpoint = endpoint
        syncEndpointFieldsLocked()
        updateAudioFieldsInSnapshot()
    }

    fun onAvailableCallEndpointsChanged(endpoints: List<CallEndpoint>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        usingModernEndpoints = true
        availableEndpoints = endpoints
        syncEndpointFieldsLocked()
        updateAudioFieldsInSnapshot()
    }

    private fun syncEndpointFieldsLocked() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        val current = activeEndpoint
        val btEndpoints = availableEndpoints.filter { it.endpointType == CallEndpoint.TYPE_BLUETOOTH }
        isBluetoothAvailable = btEndpoints.isNotEmpty()
        isBluetoothOn = current?.endpointType == CallEndpoint.TYPE_BLUETOOTH
        isSpeakerOn = current?.endpointType == CallEndpoint.TYPE_SPEAKER
        bluetoothDeviceName = if (isBluetoothOn) {
            current?.endpointName?.toString()?.takeIf { it.isNotBlank() } ?: "Bluetooth"
        } else {
            btEndpoints.firstOrNull()?.endpointName?.toString()?.takeIf { it.isNotBlank() }
                ?: if (isBluetoothAvailable) "Bluetooth" else null
        }
    }

    private fun updateAudioFieldsInSnapshot() {
        val updated = _activeCall.value?.copy(
            isMuted = isMuted,
            isSpeakerOn = isSpeakerOn,
            isBluetoothAvailable = isBluetoothAvailable,
            isBluetoothOn = isBluetoothOn,
            bluetoothDeviceName = bluetoothDeviceName,
        )
        _activeCall.value = updated
        if ((updated != null) && CallNotificationHelper.shouldPostOngoingCallNotification(updated.status)) {
            CallNotificationHelper.syncOngoingCallNotification(context, updated)
        }
    }

    fun answerCall() {
        val target = trackedCalls.firstOrNull { isRingingCallState(callStateCompat(it)) } ?: currentCall
        target?.answer(VideoProfile.STATE_AUDIO_ONLY)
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

    fun toggleHold() {
        val call = currentCall ?: return
        when (callStateCompat(call)) {
            Call.STATE_HOLDING -> call.unhold()
            Call.STATE_ACTIVE -> call.hold()
        }
    }

    fun addCall(number: String) {
        placeOutgoingCall(number)
    }

    fun mergeCalls() {
        val primary = currentCall ?: return
        val capabilities = primary.details?.callCapabilities ?: 0
        if ((capabilities and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0) {
            primary.mergeConference()
            return
        }
        val other = primary.conferenceableCalls.firstOrNull()
            ?: trackedCalls.firstOrNull { it !== primary }
            ?: return
        primary.conference(other)
    }

    fun swapCalls() {
        val primary = currentCall ?: return
        val capabilities = primary.details?.callCapabilities ?: 0
        if ((capabilities and Call.Details.CAPABILITY_SWAP_CONFERENCE) != 0) {
            primary.swapConference()
            return
        }
        val secondary = trackedCalls.firstOrNull { it !== primary } ?: return
        val primaryState = callStateCompat(primary)
        val secondaryState = callStateCompat(secondary)
        when {
            (primaryState == Call.STATE_ACTIVE) && (secondaryState == Call.STATE_HOLDING) -> {
                primary.hold()
                secondary.unhold()
            }
            (primaryState == Call.STATE_HOLDING) && (secondaryState == Call.STATE_ACTIVE) -> {
                secondary.hold()
                primary.unhold()
            }
            secondaryState == Call.STATE_HOLDING -> secondary.unhold()
            primaryState == Call.STATE_HOLDING -> primary.unhold()
        }
    }

    fun playDtmfTone(digit: Char) {
        currentCall?.playDtmfTone(digit)
    }

    fun stopDtmfTone() {
        currentCall?.stopDtmfTone()
    }

    fun refreshContactStatus() {
        refreshPrimarySnapshot()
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
        updateAudioFieldsInSnapshot()
    }

    @Suppress("DEPRECATION")
    fun toggleSpeaker() {
        val service = inCallService ?: return
        val nextSpeaker = !isSpeakerOn
        if (usingModernEndpoints && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            val targetEndpoint = if (nextSpeaker) {
                availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_SPEAKER }
            } else {
                availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_BLUETOOTH }
                    ?: availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_WIRED_HEADSET }
                    ?: availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_EARPIECE }
            }
            if (targetEndpoint != null) {
                service.requestCallEndpointChange(targetEndpoint, directExecutor) {}
                isSpeakerOn = nextSpeaker
                if (nextSpeaker) isBluetoothOn = false
                updateAudioFieldsInSnapshot()
                return
            }
        }
        val route = if (nextSpeaker) {
            CallAudioState.ROUTE_SPEAKER
        } else if (isBluetoothAvailable) {
            CallAudioState.ROUTE_BLUETOOTH
        } else {
            CallAudioState.ROUTE_WIRED_OR_EARPIECE
        }
        service.setAudioRoute(route)
        isSpeakerOn = nextSpeaker
        if (nextSpeaker) isBluetoothOn = false
        updateAudioFieldsInSnapshot()
    }

    fun setLowSignalActive(active: Boolean) {
        if (active == isLowSignalActive) return
        if (active) {
            preLowSignalMuted = isMuted
            isLowSignalActive = true
            _activeCall.value = _activeCall.value?.copy(isLowSignalActive = true)
            lowSignalController.start(
                onSetMuted = { pulseMuted ->
                    inCallService?.setMuted(pulseMuted)
                },
                restoreMutedState = { preLowSignalMuted },
            )
        } else {
            stopLowSignalInternal()
        }
    }

    private fun stopLowSignalInternal() {
        if (!isLowSignalActive) return
        isLowSignalActive = false
        lowSignalController.stop(
            restoreMutedState = { preLowSignalMuted },
            onSetMuted = { restoredMuted ->
                inCallService?.setMuted(restoredMuted)
                isMuted = restoredMuted
            },
        )
        _activeCall.value = _activeCall.value?.copy(
            isMuted = isMuted,
            isLowSignalActive = false,
        )
    }

    @Suppress("DEPRECATION")
    fun toggleBluetooth() {
        val service = inCallService ?: return
        if (!isBluetoothAvailable) return
        val nextBluetooth = !isBluetoothOn
        if (usingModernEndpoints && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)) {
            val targetEndpoint = if (nextBluetooth) {
                availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_BLUETOOTH }
            } else {
                availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_WIRED_HEADSET }
                    ?: availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_EARPIECE }
                    ?: availableEndpoints.firstOrNull { it.endpointType == CallEndpoint.TYPE_SPEAKER }
            }
            if (targetEndpoint != null) {
                service.requestCallEndpointChange(targetEndpoint, directExecutor) {}
                isBluetoothOn = nextBluetooth
                if (nextBluetooth) isSpeakerOn = false
                updateAudioFieldsInSnapshot()
                return
            }
        }
        val route = if (nextBluetooth) {
            CallAudioState.ROUTE_BLUETOOTH
        } else {
            CallAudioState.ROUTE_WIRED_OR_EARPIECE
        }
        service.setAudioRoute(route)
        isBluetoothOn = nextBluetooth
        if (nextBluetooth) isSpeakerOn = false
        updateAudioFieldsInSnapshot()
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

    private fun hasParentConferenceCall(call: Call): Boolean = call.parent != null

    private fun selectPrimaryCall(): Call? {
        if (trackedCalls.isEmpty()) return null
        return trackedCalls.firstOrNull { callStateCompat(it) == Call.STATE_ACTIVE }
            ?: trackedCalls.firstOrNull {
                val s = callStateCompat(it)
                isRingingCallState(s) || (s == Call.STATE_DIALING) || (s == Call.STATE_CONNECTING)
            }
            ?: trackedCalls.firstOrNull { callStateCompat(it) == Call.STATE_HOLDING }
            ?: trackedCalls.firstOrNull()
    }

    private fun refreshPrimarySnapshot() {
        val primary = currentCall ?: return
        updateCallSnapshot(primary, callStateCompat(primary))
    }

    private fun updateCallSnapshot(call: Call, explicitState: Int = callStateCompat(call)) {
        val details = call.details
        val isConference = (details?.hasProperty(Call.Details.PROPERTY_CONFERENCE) == true) ||
            call.children.isNotEmpty()
        val participantCount = if (isConference) call.children.size.coerceAtLeast(2) else 1

        val rawNumber = if (isConference && call.children.isNotEmpty()) {
            "Conference ($participantCount calls)"
        } else {
            details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: "Unknown"
        }
        val contactMatchName = if (!isConference) {
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                details?.contactDisplayName?.takeIf { it.isNotBlank() }
            } else {
                null
            }) ?: lookupContactName(rawNumber)
        } else {
            null
        }
        val isKnownContact = contactMatchName != null
        val displayName = if (isConference) {
            "Conference Call"
        } else {
            contactMatchName ?: details?.callerDisplayName?.takeIf { it.isNotBlank() }
        }

        val status = mapCallUiStatus(explicitState, currentDirection)
        val capabilities = details?.callCapabilities ?: 0
        val canHold = ((capabilities and Call.Details.CAPABILITY_HOLD) != 0) ||
            ((capabilities and Call.Details.CAPABILITY_SUPPORT_HOLD) != 0)

        val secondary = trackedCalls.firstOrNull { it !== call }
        val secondaryState = secondary?.let(::callStateCompat)
        val secondaryStatus = secondaryState?.let { mapCallUiStatus(it, currentDirection) }
        val secondaryNumber = secondary?.details?.handle?.schemeSpecificPart?.takeIf { it.isNotBlank() }
        val secondaryName = secondary?.details?.callerDisplayName?.takeIf { it.isNotBlank() }
            ?: secondaryNumber?.let(::lookupContactName)
        val secondaryLabel = if (secondary != null) {
            secondaryName ?: secondaryNumber ?: "Second call"
        } else {
            null
        }

        val canMerge = ((capabilities and Call.Details.CAPABILITY_MERGE_CONFERENCE) != 0) ||
            call.conferenceableCalls.isNotEmpty() ||
            ((secondary != null) && (explicitState == Call.STATE_ACTIVE || explicitState == Call.STATE_HOLDING))
        val canSwap = ((capabilities and Call.Details.CAPABILITY_SWAP_CONFERENCE) != 0) ||
            (secondary != null)

        val connectedAt = if (status == CallUiStatus.ACTIVE) {
            _activeCall.value?.connectedAtMillis
                ?: details?.connectTimeMillis?.takeIf { it > 0L }
                ?: System.currentTimeMillis()
        } else {
            _activeCall.value?.connectedAtMillis
        }

        val updated = ActiveCallState(
            phoneNumber = rawNumber,
            callerName = displayName,
            status = status,
            connectedAtMillis = connectedAt,
            isMuted = isMuted,
            isSpeakerOn = isSpeakerOn,
            isOnHold = explicitState == Call.STATE_HOLDING,
            canHold = canHold,
            isBluetoothAvailable = isBluetoothAvailable,
            isBluetoothOn = isBluetoothOn,
            bluetoothDeviceName = bluetoothDeviceName,
            isKnownContact = isKnownContact,
            secondaryCallLabel = secondaryLabel,
            secondaryCallStatus = secondaryStatus,
            canSwapCalls = canSwap,
            canMergeCalls = canMerge,
            isConference = isConference,
            conferenceParticipantCount = participantCount,
            isLowSignalActive = isLowSignalActive,
        )
        _activeCall.value = updated
        if (CallNotificationHelper.shouldPostOngoingCallNotification(updated.status)) {
            CallNotificationHelper.syncOngoingCallNotification(context, updated)
        } else if (updated.status == CallUiStatus.DISCONNECTED) {
            CallNotificationHelper.cancelAllCallNotifications(context)
        }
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

    private val directExecutor = Executor { runnable -> runnable.run() }

    internal companion object {
        internal fun canHoldFromCapabilities(capabilities: Int): Boolean {
            return ((capabilities and Call.Details.CAPABILITY_HOLD) != 0) ||
                ((capabilities and Call.Details.CAPABILITY_SUPPORT_HOLD) != 0)
        }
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
