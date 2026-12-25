package com.music.spotui.video

import org.junit.Assert.*
import org.junit.Test

class AudioMotionTest {
    @Test fun videoWaitsForMovementAndStopsChasingAStuckClock() {
        val gate = AudioMotion()
        assertFalse(gate.advancing(0, 0))
        assertFalse(gate.advancing(0, 500))
        assertTrue(gate.advancing(650, 650))
        assertTrue(gate.advancing(650, 800))
        assertFalse(gate.advancing(650, 1250))
        assertTrue(gate.advancing(700, 1400))
        assertFalse(gate.advancing(0, 1550))
        assertFalse(gate.advancing(23000, 1700))
        assertTrue(gate.advancing(23150, 1850))
        gate.reset()
        assertFalse(gate.advancing(24000, 2300))
    }
}
