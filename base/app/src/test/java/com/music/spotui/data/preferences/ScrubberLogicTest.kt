package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScrubberLogicTest {
    @Test fun rulerIsStableBeforeAndAfterDurationIsKnown() {
        val ticks = ScaleScrubberGeometry.buildLayout(320f)
        assertEquals(53, ticks.size)
        assertEquals(9, ticks.count { it.major })
        assertEquals(0f, ticks.first().fraction, 0f)
        assertEquals(1f, ticks.last().fraction, 0f)
        assertTrue(ticks.zipWithNext().all { (a,b) -> b.fraction > a.fraction })
        assertTrue(ScaleScrubberGeometry.buildLayout(200f).size <= 200f / 4.5f + 1)
        assertEquals(ticks, ScaleScrubberGeometry.buildLayout(Float.NaN))
        for (duration in listOf(63_000L, 261_000L, 14_400_000L)) {
            assertEquals(duration / 2, ScaleScrubberGeometry.seekTargetMs(ticks[26].fraction, duration))
        }
    }

    @Test
    fun position134IsAt94Over261AndFloorsTimeAndKeepsExactSeekTarget() {
        val durationMs = 261_000L
        val posFraction = 94_000f / durationMs.toFloat()
        assertEquals(94f / 261f, posFraction, 0.0001f)
        assertEquals(115.249f, posFraction * 320f, 0.05f)

        val layout = ScaleScrubberGeometry.buildLayout(320f)
        val passedCount = layout.count { ScaleScrubberGeometry.isTickPassed(it.fraction, posFraction) }
        assertEquals(19, passedCount)

        // Dragging to 75% on 4:21: exact seek target 195_750ms, display floored to 3:15
        val targetMs = ScaleScrubberGeometry.seekTargetMs(0.75f, durationMs)
        assertEquals(195_750L, targetMs)
        assertEquals("3:15", ScaleScrubberGeometry.formatFloorTime(targetMs))
        assertEquals("0:00", ScaleScrubberGeometry.formatFloorTime(0L))
        assertEquals("4:21", ScaleScrubberGeometry.formatFloorTime(durationMs))
    }

    @Test
    fun edgesBubbleClampAndZeroDurationAreSafe() {
        assertEquals(29f, ScaleScrubberGeometry.bubbleCenterX(0f, trackWidth = 320f, bubbleWidth = 58f), 0.01f)
        assertEquals(291f, ScaleScrubberGeometry.bubbleCenterX(1f, trackWidth = 320f, bubbleWidth = 58f), 0.01f)
        assertEquals(160f, ScaleScrubberGeometry.bubbleCenterX(0.5f, trackWidth = 320f, bubbleWidth = 58f), 0.01f)
        assertEquals(29f, ScaleScrubberGeometry.bubbleCenterX(Float.NaN, trackWidth = 320f, bubbleWidth = 58f), 0.01f)

        assertEquals(0L, ScaleScrubberGeometry.seekTargetMs(-0.2f, 261_000L))
        assertEquals(261_000L, ScaleScrubberGeometry.seekTargetMs(1.4f, 261_000L))
        assertEquals(0L, ScaleScrubberGeometry.seekTargetMs(0.5f, 0L))
        assertEquals(0L, ScaleScrubberGeometry.seekTargetMs(Float.NaN, 261_000L))

        val zeroLayout = ScaleScrubberGeometry.buildLayout(0f)
        assertTrue(zeroLayout.isNotEmpty())
        assertTrue(zeroLayout.all { it.fraction.isFinite() })
    }

    @Test
    fun bufferHighlightUsesOnlyKnownRealBufferFraction() {
        assertFalse(ScaleScrubberGeometry.isTickBuffered(0.4f, bufferedFraction = null))
        assertFalse(ScaleScrubberGeometry.isTickBuffered(0.4f, bufferedFraction = Float.NaN))
        assertTrue(ScaleScrubberGeometry.isTickBuffered(0.4f, bufferedFraction = 0.6f))
        assertFalse(ScaleScrubberGeometry.isTickBuffered(0.65f, bufferedFraction = 0.6f))
        assertNull(ScaleScrubberGeometry.sanitizeBufferFraction(null))
        assertNull(ScaleScrubberGeometry.sanitizeBufferFraction(Float.NaN))
        assertEquals(0.72f, ScaleScrubberGeometry.sanitizeBufferFraction(0.72f)!!, 0.001f)
    }

    @Test
    fun collageStyleDefaultsToMosaic5AndParsesAllThreeVariants() {
        assertEquals(CollageStyle.MOSAIC_5, CollageStyle.parse(null))
        assertEquals(CollageStyle.MOSAIC_5, CollageStyle.parse(""))
        assertEquals(CollageStyle.MOSAIC_5, CollageStyle.parse("mosaic_5"))
        assertEquals(CollageStyle.GALLERY_6, CollageStyle.parse("GALLERY_6"))
        assertEquals(CollageStyle.CLASSIC_3, CollageStyle.parse("classic_3"))
    }
}
