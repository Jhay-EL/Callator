package com.callator.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.random.Random

class LowSignalEffectControllerTest {

    @Test
    fun fillChoppyStaticFrameProducesBothPacketDropsAndStaticEnergy() {
        val burstFrame = ShortArray(LowSignalEffectController.FRAME_SAMPLES)
        LowSignalEffectController.fillChoppyStaticFrame(
            out = burstFrame,
            frameIndex = 0L,
            random = Random(seed = 42),
        )
        assertTrue(burstFrame.any { it != 0.toShort() })

        val dropFrame = ShortArray(LowSignalEffectController.FRAME_SAMPLES) { 999 }
        LowSignalEffectController.fillChoppyStaticFrame(
            out = dropFrame,
            frameIndex = 5L,
            random = Random(seed = 42),
        )
        assertTrue(dropFrame.all { it == 0.toShort() })
    }

    @Test
    fun mutePulseLoopTogglesChoppyDropoutsAndRestoresOriginalMuteState() = runBlocking {
        val controller = LowSignalEffectController(playAudioTrack = false)
        val states = Collections.synchronizedList(mutableListOf<Boolean>())
        var initialMuted = true

        controller.start(
            onSetMuted = { states.add(it) },
            restoreMutedState = { initialMuted },
        )

        delay(420)
        controller.stop(
            restoreMutedState = { initialMuted },
            onSetMuted = { states.add(it) },
        )

        assertTrue("Expected choppy mute toggling while held", states.size >= 3)
        assertTrue("Expected final call to restore pre-hold mute state", states.last())
    }
}
