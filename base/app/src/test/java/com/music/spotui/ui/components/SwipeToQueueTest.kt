package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SwipeToQueueTest {

    @Test
    fun monotonicRightDragIncreasesWithoutBackwardsJitter() {
        val maxDrag = 288f * 1.4f
        val startX = 100f
        var prev = -1f
        for (x in listOf(100f, 140f, 180f, 220f, 260f, 300f, 360f, 420f)) {
            val offset = computeSwipeOffset(x, startX, rightOnly = true, maxDrag = maxDrag)
            assertTrue("Offset regressed at x=$x: prev=$prev cur=$offset", offset >= prev)
            prev = offset
        }
        // Holding still keeps exact same offset.
        assertEquals(prev, computeSwipeOffset(420f, startX, rightOnly = true, maxDrag = maxDrag), 0.001f)
        // Left drag in rightOnly mode clamps cleanly to 0.
        assertEquals(0f, computeSwipeOffset(40f, startX, rightOnly = true, maxDrag = maxDrag), 0.001f)
    }

    @Test
    fun bidirectionalDragClampsToMaxDrag() {
        val maxDrag = 400f
        assertEquals(-400f, computeSwipeOffset(-500f, 100f, rightOnly = false, maxDrag = maxDrag), 0.001f)
        assertEquals(400f, computeSwipeOffset(900f, 100f, rightOnly = false, maxDrag = maxDrag), 0.001f)
    }
}
