package com.callator.telecom

import android.app.NotificationManager
import android.telecom.DisconnectCause
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallNotificationPolicyTest {

    @Test
    fun `incoming notification is suppressed while InCallActivity is visible`() {
        assertFalse(
            CallNotificationHelper.shouldPostIncomingCallNotification(
                isInCallUiVisible = true,
                isRinging = true
            )
        )
        assertFalse(
            CallNotificationHelper.shouldPostIncomingCallNotification(
                isInCallUiVisible = true,
                isRinging = false
            )
        )
    }

    @Test
    fun `incoming notification is allowed only when ringing and InCallActivity is not visible`() {
        assertTrue(
            CallNotificationHelper.shouldPostIncomingCallNotification(
                isInCallUiVisible = false,
                isRinging = true
            )
        )
        assertFalse(
            CallNotificationHelper.shouldPostIncomingCallNotification(
                isInCallUiVisible = false,
                isRinging = false
            )
        )
    }

    @Test
    fun `heads up notification defers only when unlocked and interactive`() {
        assertTrue(
            CallatorInCallService.shouldDeferIncomingHeadsUp(
                keyguardLocked = false,
                isInteractive = true
            )
        )
        assertFalse(
            CallatorInCallService.shouldDeferIncomingHeadsUp(
                keyguardLocked = true,
                isInteractive = true
            )
        )
        assertFalse(
            CallatorInCallService.shouldDeferIncomingHeadsUp(
                keyguardLocked = false,
                isInteractive = false
            )
        )
        assertFalse(
            CallatorInCallService.shouldDeferIncomingHeadsUp(
                keyguardLocked = true,
                isInteractive = false
            )
        )
    }

    @Test
    fun `ongoing notification is active for dialing active and holding calls only`() {
        assertTrue(CallNotificationHelper.shouldPostOngoingCallNotification(CallUiStatus.DIALING))
        assertTrue(CallNotificationHelper.shouldPostOngoingCallNotification(CallUiStatus.ACTIVE))
        assertTrue(CallNotificationHelper.shouldPostOngoingCallNotification(CallUiStatus.HOLDING))
        assertFalse(CallNotificationHelper.shouldPostOngoingCallNotification(CallUiStatus.RINGING))
        assertFalse(CallNotificationHelper.shouldPostOngoingCallNotification(CallUiStatus.DISCONNECTED))
        assertFalse(CallNotificationHelper.shouldPostOngoingCallNotification(null))
    }

    @Test
    fun `ongoing notification snapshot and status subtitle reflect audio states`() {
        val callState = ActiveCallState(
            phoneNumber = "3516734880",
            callerName = null,
            status = CallUiStatus.ACTIVE,
            connectedAtMillis = 123456L,
            isMuted = true,
            isSpeakerOn = true,
            isOnHold = false,
            canHold = true,
            isBluetoothAvailable = false,
            isBluetoothOn = false,
            bluetoothDeviceName = null,
        )
        val snapshot = CallNotificationHelper.buildSnapshotFromState(callState)
        assertEquals("3516734880", snapshot.displayName)
        assertEquals("Ongoing call · Muted · Speaker", CallNotificationHelper.buildOngoingStatusSubtitle(snapshot))
        assertEquals(
            "On hold",
            CallNotificationHelper.buildOngoingStatusSubtitle(snapshot.copy(status = CallUiStatus.HOLDING)),
        )
        assertEquals(
            "Calling...",
            CallNotificationHelper.buildOngoingStatusSubtitle(snapshot.copy(status = CallUiStatus.DIALING)),
        )
    }

    @Test
    fun `auto launch of incoming activity is suppressed when DND or Modes is active`() {
        assertTrue(
            CallatorInCallService.shouldAutoLaunchIncomingActivity(
                NotificationManager.INTERRUPTION_FILTER_ALL,
            ),
        )
        assertFalse(
            CallatorInCallService.shouldAutoLaunchIncomingActivity(
                NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            ),
        )
        assertFalse(
            CallatorInCallService.shouldAutoLaunchIncomingActivity(
                NotificationManager.INTERRUPTION_FILTER_NONE,
            ),
        )
        assertFalse(
            CallatorInCallService.shouldAutoLaunchIncomingActivity(
                NotificationManager.INTERRUPTION_FILTER_ALARMS,
            ),
        )
    }

    @Test
    fun `missed disconnect cause detection only matches MISSED`() {
        assertTrue(CallatorInCallService.isMissedDisconnectCause(DisconnectCause.MISSED))
        assertFalse(CallatorInCallService.isMissedDisconnectCause(DisconnectCause.LOCAL))
        assertFalse(CallatorInCallService.isMissedDisconnectCause(DisconnectCause.REMOTE))
        assertFalse(CallatorInCallService.isMissedDisconnectCause(DisconnectCause.REJECTED))
        assertFalse(CallatorInCallService.isMissedDisconnectCause(null))
    }

    @Test
    fun `missed call notification copy formats single and multiple missed calls`() {
        assertEquals(
            "Missed call" to "Alice",
            CallNotificationHelper.buildMissedCallNotificationCopy(1, "Alice", "+15551234567"),
        )
        assertEquals(
            "Missed call" to "+15551234567",
            CallNotificationHelper.buildMissedCallNotificationCopy(1, null, "+15551234567"),
        )
        assertEquals(
            "Missed call" to "Unknown caller",
            CallNotificationHelper.buildMissedCallNotificationCopy(1, null, null),
        )
        assertEquals(
            "3 missed calls" to "Latest: Alice",
            CallNotificationHelper.buildMissedCallNotificationCopy(3, "Alice", "+15551234567"),
        )
        assertEquals(
            "2 missed calls" to "Latest: +15551234567",
            CallNotificationHelper.buildMissedCallNotificationCopy(2, null, "+15551234567"),
        )
        assertEquals(
            "2 missed calls" to "Tap to view call history",
            CallNotificationHelper.buildMissedCallNotificationCopy(2, null, "Unknown"),
        )
    }
}
