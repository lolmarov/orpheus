package com.music.spotui.di

import org.junit.Assert.*
import org.junit.Test

class PlaybackStallTest {
    @Test fun onlyUnmeteredNativeAudioGetsTheLargerWindow() {
        val policy = LocalBufferPolicy()
        assertEquals(120_000, policy.limit(true, false, 2_000_000))
        assertEquals(60_000, policy.limit(true, true, 2_000_000))
        assertEquals(60_000, policy.limit(false, false, 2_000_000))
        assertEquals(60_000, policy.limit(true, false, 6 * 1024 * 1024))
        assertFalse(shouldContinueLoadingWhilePaused(false, 15_000))
    }

    private val gate = PlaybackStall()
    private fun update(playing: Boolean = false, waiting: Boolean = false, moved: Boolean = false) =
        gate.update(playing, waiting, moved)

    @Test fun startupSeekAndReplacementNeverCountAsRunningOut() {
        assertFalse(update(waiting = true))
        update(playing = true)
        assertFalse(update(waiting = true, moved = true))
        assertFalse(gate.starved)
        assertFalse(update(waiting = true))
        update(playing = true)
        assertTrue(update(waiting = true))
        assertFalse(update(waiting = true))
        assertTrue(gate.starved)
        assertFalse(update(waiting = true, moved = true))
        assertFalse(gate.starved)
    }

    @Test fun cachedSeekStillAllowsLaterGenuineStarvation() {
        update(playing = true, moved = true)
        assertTrue(update(waiting = true))
        update(playing = true)
        assertTrue(update(waiting = true))
        update()
        assertFalse(gate.starved)
        assertFalse(update(waiting = true))
    }

    @Test fun fullBufferDrainingWithoutLoadingIsNotASlowNetwork() {
        repeat(30) { gate.sample(it * 1000L, 60000L - it * 1000L, false) }
        assertEquals(1.0, gate.delivery, 0.001)
        repeat(6) { gate.sample(30000L + it * 1000L, 5000L - it * 1000L, true) }
        assertTrue(gate.delivery < 0.85)
        update(waiting = true, moved = true)
        assertEquals(1.0, gate.delivery, 0.001)
    }
}
