package com.callator.audio

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import kotlin.random.Random

class LowSignalEffectControllerTest {

    @Test
    fun fillChoppyStaticFrameProducesNonPeriodicRandomizedDropoutsAndBursts() {
        val state = LowSignalEffectController.ChoppyAudioState()
        val rng = Random(seed = 42)
        val frame = ShortArray(LowSignalEffectController.FRAME_SAMPLES)

        var silentFrames = 0
        var activeFrames = 0
        val runLengths = mutableListOf<Int>()
        var currentRun = 0
        var lastSilent: Boolean? = null

        repeat(120) {
            LowSignalEffectController.fillChoppyStaticFrame(
                out = frame,
                state = state,
                random = rng,
            )
            val isSilent = frame.all { it == 0.toShort() }
            if (isSilent) silentFrames++ else activeFrames++
            if (lastSilent == null || lastSilent == isSilent) {
                currentRun++
            } else {
                runLengths.add(currentRun)
                currentRun = 1
            }
            lastSilent = isSilent
        }
        if (currentRun > 0) runLengths.add(currentRun)

        assertTrue("Expected both static bursts and silent packet drops", (silentFrames > 0) && (activeFrames > 0))
        assertTrue(
            "Expected randomized non-static segment lengths, got $runLengths",
            runLengths.distinct().size >= 3,
        )
    }

    @Test
    fun mutePulseDurationsSpanNaturalRandomizedRanges() {
        val rng = Random(seed = 7)
        val dropouts = List(40) { LowSignalEffectController.nextDropoutDurationMs(rng) }
        val cutIns = List(40) { LowSignalEffectController.nextCutInDurationMs(rng) }

        assertTrue(dropouts.all { it in 60L..619L })
        assertTrue(cutIns.all { it in 45L..379L })
        assertTrue("Expected varied dropout durations", dropouts.distinct().size >= 10)
        assertTrue("Expected varied cut-in durations", cutIns.distinct().size >= 10)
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
