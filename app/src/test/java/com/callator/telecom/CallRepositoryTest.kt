package com.callator.telecom

import android.telecom.Call
import com.callator.data.CallDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRepositoryTest {

    @Test
    fun `incoming call in early state maps to RINGING rather than DIALING`() {
        assertEquals(
            CallUiStatus.RINGING,
            CallRepository.mapCallUiStatus(Call.STATE_NEW, CallDirection.INCOMING)
        )
        assertEquals(
            CallUiStatus.RINGING,
            CallRepository.mapCallUiStatus(Call.STATE_RINGING, CallDirection.INCOMING)
        )
    }

    @Test
    fun `outgoing call in early state maps to DIALING`() {
        assertEquals(
            CallUiStatus.DIALING,
            CallRepository.mapCallUiStatus(Call.STATE_NEW, CallDirection.OUTGOING)
        )
        assertEquals(
            CallUiStatus.DIALING,
            CallRepository.mapCallUiStatus(Call.STATE_DIALING, CallDirection.OUTGOING)
        )
    }

    @Test
    fun `isRingingCallState detects STATE_RINGING`() {
        assertTrue(CallRepository.isRingingCallState(Call.STATE_RINGING))
    }
}
