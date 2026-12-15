package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamWarmupTest {
    @Test fun `data saver turns warmup off even when metered`() {
        assertNull(streamWarmupDelayMs(metered = false, dataSaver = true, speed = 1f))
        assertNull(streamWarmupDelayMs(metered = true, dataSaver = true, speed = 1f))
    }

    @Test fun `metered connection waits ten seconds`() {
        assertEquals(10_000L, streamWarmupDelayMs(metered = true, dataSaver = false, speed = 1f))
    }

    @Test fun `unmetered normal connection waits one and a half seconds`() {
        assertEquals(1_500L, streamWarmupDelayMs(metered = false, dataSaver = false, speed = 1f))
    }

    @Test fun `double speed halves the wait`() {
        assertEquals(750L, streamWarmupDelayMs(metered = false, dataSaver = false, speed = 2f))
    }

    @Test fun `zero speed falls back to normal wait`() {
        assertEquals(1_500L, streamWarmupDelayMs(metered = false, dataSaver = false, speed = 0f))
    }

    @Test fun `stream head can only warm when unmetered and no data saver`() {
        assertTrue(canWarmStreamHead(metered = false, dataSaver = false))
        assertFalse(canWarmStreamHead(metered = true, dataSaver = false))
        assertFalse(canWarmStreamHead(metered = false, dataSaver = true))
        assertFalse(canWarmStreamHead(metered = true, dataSaver = true))
    }
}
