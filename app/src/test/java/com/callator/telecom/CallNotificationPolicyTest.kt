package com.callator.telecom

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
}
