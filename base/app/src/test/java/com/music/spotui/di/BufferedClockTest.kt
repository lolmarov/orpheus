package com.music.spotui.di

import org.junit.Assert.*
import org.junit.Test

class BufferedClockTest {
    @Test fun restartingAtTwentyThreeSecondsKeepsTheIntro() {
        assertTrue(DEFAULT_LOCAL_BUFFER_POLICY.backBufferDurationMs >= 23_619)
        assertEquals(15_000, DEFAULT_LOCAL_BUFFER_POLICY.maxPausedBufferedMs)
    }

    @Test fun readyButSilentAfterPreviousCanRecoverOnlyOncePerTransition() {
        val clock = BufferedClock()
        // 07:30:26 position 0, 70721 already buffered after the seek.
        assertFalse(clock.shouldRecover(9, 0, 70721, 26280))
        assertFalse(clock.shouldRecover(9, 0, 90000, 28280))
        assertTrue(clock.shouldRecover(9, 0, 112000, 29280))
        clock.resetSample()
        assertFalse(clock.shouldRecover(9, 0, 132321, 30280))
        assertFalse(clock.shouldRecover(9, 0, 132321, 35387))
        assertFalse(clock.shouldRecover(10, 0, 20000, 36000))
        assertTrue(clock.shouldRecover(10, 0, 20000, 40000))
    }

    @Test fun seekPauseLowBufferAndRealProgressBreakTheStallWindow() {
        val clock = BufferedClock()
        assertFalse(clock.shouldRecover(1, 20000, 20000, 0))
        assertFalse(clock.shouldRecover(1, 0, 20000, 4000))
        assertFalse(clock.shouldRecover(1, 0, 10, 8000))
        assertFalse(clock.shouldRecover(1, 0, 8000, 12000))
        clock.resetSample()
        assertFalse(clock.shouldRecover(1, 0, 8000, 16000))
        assertFalse(clock.shouldRecover(1, 3000, 8000, 20000))
    }
}
