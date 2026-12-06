package com.callator.telecom

import android.app.NotificationManager
import android.media.AudioManager
import com.callator.data.RingtoneMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallRingtonePlayerTest {

    @Test
    fun `shouldPlayAudio respects RingtoneMode, ringerMode, and DND`() {
        assertTrue(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                RingtoneMode.SYSTEM_DEFAULT
            )
        )
        assertTrue(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_PRIORITY,
                RingtoneMode.CUSTOM
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                RingtoneMode.SILENT
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_VIBRATE,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                RingtoneMode.SYSTEM_DEFAULT
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_SILENT,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                RingtoneMode.SYSTEM_DEFAULT
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_NONE,
                RingtoneMode.SYSTEM_DEFAULT
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldPlayAudio(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_ALARMS,
                RingtoneMode.SYSTEM_DEFAULT
            )
        )
    }

    @Test
    fun `shouldVibrate respects vibrateOnRing, ringerMode, and DND`() {
        assertTrue(
            CallRingtonePlayer.shouldVibrate(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                vibrateOnRing = true
            )
        )
        assertTrue(
            CallRingtonePlayer.shouldVibrate(
                AudioManager.RINGER_MODE_VIBRATE,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                vibrateOnRing = true
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldVibrate(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                vibrateOnRing = false
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldVibrate(
                AudioManager.RINGER_MODE_SILENT,
                NotificationManager.INTERRUPTION_FILTER_ALL,
                vibrateOnRing = true
            )
        )
        assertFalse(
            CallRingtonePlayer.shouldVibrate(
                AudioManager.RINGER_MODE_NORMAL,
                NotificationManager.INTERRUPTION_FILTER_NONE,
                vibrateOnRing = true
            )
        )
    }
}
