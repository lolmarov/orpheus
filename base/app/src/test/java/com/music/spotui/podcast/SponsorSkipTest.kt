package com.music.spotui.podcast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SponsorSkipTest {

    @Test
    fun consecutiveFailuresAreStrictlyCappedAndNeverLoopIndefinitely() {
        val retry = SponsorLookupRetry(maxConsecutiveFailures = 3, retryMs = 60_000L)
        val uri = "spotify:episode:ep1"
        var attempts = 0
        var now = 1_000L

        // Simulate ticks every 3s across 30 minutes of playback while every SponsorBlock fetch fails.
        repeat(600) {
            if (!retry.shouldSkip(uri, now)) {
                attempts++
                retry.recordFailure(uri, now)
            }
            now += 3_000L
        }

        assertEquals(3, attempts)
        assertEquals(3, retry.failureCount(uri))
        assertTrue(retry.shouldSkip(uri, now + 86_400_000L))
    }

    @Test
    fun successResetsConsecutiveFailureCountAndOtherEpisodesStayIndependent() {
        val retry = SponsorLookupRetry(maxConsecutiveFailures = 3, retryMs = 60_000L)
        val ep1 = "spotify:episode:ep1"
        val ep2 = "spotify:episode:ep2"

        retry.recordFailure(ep1, 1_000L)
        assertTrue(retry.shouldSkip(ep1, 60_999L))
        assertFalse(retry.shouldSkip(ep1, 61_000L))
        assertFalse(retry.shouldSkip(ep2, 1_001L))

        // Recovery clears failure history so a future outage gets a fresh budget.
        retry.recordSuccess(ep1)
        assertEquals(0, retry.failureCount(ep1))
        assertFalse(retry.shouldSkip(ep1, 61_001L))

        // Exhaust ep1 across retries; ep2 remains allowed.
        retry.recordFailure(ep1, 70_000L)
        retry.recordFailure(ep1, 130_000L)
        retry.recordFailure(ep1, 190_000L)
        assertTrue(retry.shouldSkip(ep1, 500_000L))
        assertFalse(retry.shouldSkip(ep2, 500_000L))
    }
}
