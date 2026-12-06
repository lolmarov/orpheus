package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubberLogicTest {

    @Test
    fun scrubberStyleParsesCaseInsensitivelyAndDefaultsToWave64() {
        assertEquals(ScrubberStyle.WAVE_64, ScrubberStyle.parse("WAVE_64"))
        assertEquals(ScrubberStyle.WAVE_64, ScrubberStyle.parse("wave_64"))
        assertEquals(ScrubberStyle.CLEAN_RAIL, ScrubberStyle.parse("CLEAN_RAIL"))
        assertEquals(ScrubberStyle.CLEAN_RAIL, ScrubberStyle.parse("  clean_rail  "))
        assertEquals(ScrubberStyle.WAVE_64, ScrubberStyle.parse(null))
        assertEquals(ScrubberStyle.WAVE_64, ScrubberStyle.parse(""))
        assertEquals(ScrubberStyle.WAVE_64, ScrubberStyle.parse("RIBBON_SPECTRUM"))
    }

    @Test
    fun wave64ProvidesSixtyFourPositiveBarHeights() {
        assertEquals(64, ScrubberGeometry.WAVE_64_BAR_COUNT)
        assertEquals(64, ScrubberGeometry.WAVE_64_HEIGHTS_DP.size)
        for (i in 0 until ScrubberGeometry.WAVE_64_BAR_COUNT) {
            val h = ScrubberGeometry.barHeightDp(i)
            assertTrue("bar $i height $h should be in 6..30 dp", h in 6..30)
        }
    }

    @Test
    fun playheadCenterXInterpolatesContinuouslyWithoutDiscreteSteps() {
        val widthPx = 1000f
        val headWidthPx = 8f
        var prev = -1f
        // Step by 0.002 (< 1/64 = 0.0156) to verify continuous sub-bar motion
        for (step in 0..500) {
            val f = step / 500f
            val x = ScrubberGeometry.playheadCenterX(f, widthPx, headWidthPx)
            assertTrue("x=$x should strictly increase from prev=$prev at f=$f", x > prev)
            prev = x
        }
        assertEquals(headWidthPx * 0.5f, ScrubberGeometry.playheadCenterX(-0.5f, widthPx, headWidthPx), 0.001f)
        assertEquals(widthPx - headWidthPx * 0.5f, ScrubberGeometry.playheadCenterX(1.5f, widthPx, headWidthPx), 0.001f)
        assertEquals(headWidthPx * 0.5f, ScrubberGeometry.playheadCenterX(Float.NaN, widthPx, headWidthPx), 0.001f)
    }

    @Test
    fun barFillFractionInterpolatesSubpixelBetweenZeroAndOne() {
        val barCenterX = 500f
        val barWidthPx = 6f
        val transitionWidthPx = 12f
        val before = ScrubberGeometry.barFillFraction(barCenterX, barWidthPx, playheadX = 490f, transitionWidthPx = transitionWidthPx)
        val entering = ScrubberGeometry.barFillFraction(barCenterX, barWidthPx, playheadX = 497f, transitionWidthPx = transitionWidthPx)
        val midpoint = ScrubberGeometry.barFillFraction(barCenterX, barWidthPx, playheadX = 500f, transitionWidthPx = transitionWidthPx)
        val exiting = ScrubberGeometry.barFillFraction(barCenterX, barWidthPx, playheadX = 503f, transitionWidthPx = transitionWidthPx)
        val after = ScrubberGeometry.barFillFraction(barCenterX, barWidthPx, playheadX = 510f, transitionWidthPx = transitionWidthPx)

        assertEquals(0f, before, 0.001f)
        assertTrue(entering in 0.01f..0.49f)
        assertEquals(0.5f, midpoint, 0.001f)
        assertTrue(exiting in 0.51f..0.99f)
        assertEquals(1f, after, 0.001f)
    }

    @Test
    fun cleanRailFillWidthIsContinuousMonotonicAndMatchesPlayhead() {
        val widthPx = 900f
        val headWidthPx = 9f
        assertEquals(0f, ScrubberGeometry.railFillWidth(0f, widthPx, headWidthPx), 0.001f)
        assertEquals(widthPx, ScrubberGeometry.railFillWidth(1f, widthPx, headWidthPx), 0.001f)

        var prev = 0f
        for (step in 1 until 200) {
            val f = step / 200f
            val fill = ScrubberGeometry.railFillWidth(f, widthPx, headWidthPx)
            val headX = ScrubberGeometry.playheadCenterX(f, widthPx, headWidthPx)
            assertEquals(headX, fill, 0.001f)
            assertTrue("rail fill should strictly increase at f=$f", fill > prev)
            prev = fill
        }
    }
}
