package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AiDjTimingTest {

    private fun frames(ms: Double) =
        AiDjOrbitMath.evaluate(2.0 * kotlin.math.PI * ms / AiDjOrbitMath.PERIOD_MS, 9, false)

    @Test
    fun periodIs20550() {
        assertEquals(20550.0, AiDjOrbitMath.PERIOD_MS, 0.0)
    }

    @Test
    fun firstPoseHoldsForFiveSeconds() {
        assertEquals(frames(0.0), frames(4999.0))
        assertEquals(frames(0.0), frames(5000.0))
    }

    @Test
    fun fanHasMovedHalfwayThroughTurn() {
        assertNotEquals(frames(0.0), frames(5925.0))
    }

    @Test
    fun leaderAtStartIsZero() {
        assertEquals(0, frames(0.0).maxBy { it.zIndex }.coverIndex)
    }

    @Test
    fun leaderAfter6850IsOne() {
        assertEquals(1, frames(6850.0).maxBy { it.zIndex }.coverIndex)
    }

    @Test
    fun secondPoseAlsoHoldsForFiveSeconds() {
        assertEquals(frames(6850.0), frames(11849.0))
    }
}
