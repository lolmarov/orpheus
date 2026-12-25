package com.music.spotui.ui.components

import org.junit.Assert.*
import org.junit.Test

class VideoBarsTest {
    @Test fun originalAspectIsIndependentOfPosterAndFrameContent() {
        for (ratio in listOf(16f / 9f, 4f / 3f, 1f, 9f / 16f, 2.4f)) {
            val fit = portraitClipBounds(360f, 400f, ratio)
            assertEquals(ratio, fit.width / fit.height, .001f)
            assertTrue(fit.width <= 360.01f && fit.height <= 400.01f)
            assertTrue(fit.width > 359.99f || fit.height > 399.99f)
        }
        assertEquals(202.5f, portraitClipBounds(360f, 400f, Float.NaN).height, .001f)
    }

    @Test fun darkBarsDoNotDimTheAmbientColorOrFlashBlack() {
        val pink = 0xffc04080.toInt()
        assertEquals(pink, clipAmbientRgb(intArrayOf(0, pink, pink, 0)))
        assertNull(clipAmbientRgb(intArrayOf(0, 0x080808)))
    }
}
