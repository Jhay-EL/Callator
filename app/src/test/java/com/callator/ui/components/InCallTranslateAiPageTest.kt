package com.callator.ui.components

import org.junit.Assert.assertEquals
import org.junit.Test

class InCallTranslateAiPageTest {

    @Test
    fun defaultSplitRatioStartsAtExactCenter() {
        assertEquals(0.5f, DEFAULT_SPLIT_RATIO, 0.0001f)
    }

    @Test
    fun clampSplitRatioKeepsBothContainersUsable() {
        assertEquals(MIN_SPLIT_RATIO, clampSplitRatio(0.05f), 0.0001f)
        assertEquals(MAX_SPLIT_RATIO, clampSplitRatio(0.95f), 0.0001f)
        assertEquals(0.62f, clampSplitRatio(0.62f), 0.0001f)
    }

    @Test
    fun snapSplitRatioCentersOnlyWhenReleasedNearCenter() {
        assertEquals(DEFAULT_SPLIT_RATIO, snapSplitRatioIfNearCenter(0.52f), 0.0001f)
        assertEquals(DEFAULT_SPLIT_RATIO, snapSplitRatioIfNearCenter(0.48f), 0.0001f)
        assertEquals(0.68f, snapSplitRatioIfNearCenter(0.68f), 0.0001f)
        assertEquals(0.32f, snapSplitRatioIfNearCenter(0.32f), 0.0001f)
    }

    @Test
    fun tapCyclesCenterToBiggerAiReplyToBiggerTranslationAndBackToCenter() {
        val afterFirstTap = nextSplitRatioOnTap(DEFAULT_SPLIT_RATIO)
        assertEquals(EXPANDED_BOTTOM_SPLIT_RATIO, afterFirstTap, 0.0001f)

        val afterSecondTap = nextSplitRatioOnTap(afterFirstTap)
        assertEquals(EXPANDED_TOP_SPLIT_RATIO, afterSecondTap, 0.0001f)

        val afterThirdTap = nextSplitRatioOnTap(afterSecondTap)
        assertEquals(DEFAULT_SPLIT_RATIO, afterThirdTap, 0.0001f)
    }
}
