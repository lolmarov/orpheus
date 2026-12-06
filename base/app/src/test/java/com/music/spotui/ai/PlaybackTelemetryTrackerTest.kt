package com.music.spotui.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTelemetryTrackerTest {

    @Test
    fun `listening over 80 percent records passive completion once without double counting`() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        tracker.onPlaybackTick("spotify:track:k1", "k1", "Kavinsky", "Nightcall", 200_000L, true, 0L)
        elapsed += 100_000L
        wall += 100_000L
        tracker.onPlaybackTick("spotify:track:k1", "k1", "Kavinsky", "Nightcall", 200_000L, true, 100_000L)
        assertFalse(memory.isRecentlyPlayed("k1", "Kavinsky", "Nightcall", wall))

        // Reach 85% (170s / 200s) -> immediately commits completion
        elapsed += 70_000L
        wall += 70_000L
        tracker.onPlaybackTick("spotify:track:k1", "k1", "Kavinsky", "Nightcall", 200_000L, true, 170_000L)
        assertTrue(memory.isRecentlyPlayed("k1", "Kavinsky", "Nightcall", wall))
        val wallAt85 = wall
        val scoreAfter85 = memory.artistAffinity("Kavinsky", nowMs = wallAt85)
        assertTrue("Expected positive affinity ($scoreAfter85)", scoreAfter85 > 0.2)

        // Switching to next track after 100% must not double-count the same completion
        elapsed += 30_000L
        wall += 30_000L
        tracker.onPlaybackTick("spotify:track:k2", "k2", "Daft Punk", "Veridis Quo", 300_000L, true, 0L)
        assertEqualsDouble(scoreAfter85, memory.artistAffinity("Kavinsky", nowMs = wallAt85))
    }

    @Test
    fun `explicit skip under 15 seconds records early skip penalty and suppression`() {
        var elapsed = 5_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        tracker.onPlaybackTick("ytmusic:track:bad1", "ytmusic:track:bad1", "Noise Band", "Bad Song", 210_000L, true, 0L)
        elapsed += 6_000L
        wall += 6_000L
        tracker.onUserSkip("ytmusic:track:bad1")

        assertTrue(memory.isSuppressed("ytmusic:track:bad1", "Noise Band", "Bad Song", wall))
        assertTrue(memory.artistAffinity("Noise Band", nowMs = wall) < 0.0)
    }

    @Test
    fun `implicit track change under 15 seconds records early skip`() {
        var elapsed = 10_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        tracker.onPlaybackTick("spotify:track:s1", "s1", "Skip Artist", "Intro", 180_000L, true, 0L)
        elapsed += 8_000L
        wall += 8_000L
        tracker.onPlaybackTick("spotify:track:s2", "s2", "Good Artist", "Next Song", 180_000L, true, 0L)

        assertTrue(memory.isSuppressed("s1", "Skip Artist", "Intro", wall))
        assertTrue(memory.artistAffinity("Skip Artist", nowMs = wall) < 0.0)
    }

    @Test
    fun `seek back or repeat boosts replay affinity and episodes are ignored`() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        // Episode must be ignored
        tracker.onPlaybackTick("spotify:episode:ep1", "ep1", "Podcast Host", "Episode 1", 600_000L, true, 0L, isEpisode = true)
        elapsed += 500_000L
        wall += 500_000L
        tracker.flush()
        assertFalse(memory.isRecentlyPlayed("ep1", "Podcast Host", "Episode 1", wall))

        // Music track with seek-back replay + completion
        tracker.onPlaybackTick("spotify:track:m1", "m1", "Nujabes", "Feather", 180_000L, true, 0L)
        elapsed += 90_000L
        wall += 90_000L
        tracker.onSeek("spotify:track:m1", fromPositionMs = 90_000L, toPositionMs = 5_000L)
        elapsed += 70_000L
        wall += 70_000L
        tracker.onPlaybackTick("spotify:track:m1", "m1", "Nujabes", "Feather", 180_000L, true, 75_000L)

        assertTrue("Expected boosted replay affinity", memory.artistAffinity("Nujabes", nowMs = wall) > 0.45)
    }

    private fun assertEqualsDouble(expected: Double, actual: Double) {
        org.junit.Assert.assertEquals(expected, actual, 1e-6)
    }
}
