package com.music.spotui.di

import kotlin.math.ceil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioRebufferPolicyTest {

    private val slowLinkRatio = 0.59
    private val tickMs = 100L
    private val stallResumeOverheadMs = 300L

    /**
     * Worst-case silence for one pause on a slow link: refilling the largest allowed rebuffer
     * threshold at the delivery rate, plus the resume overhead. Derived from configured limits only.
     */
    private fun worstCasePauseMs(
        policy: AudioRebufferPolicy = AudioRebufferPolicy(),
        ratio: Double = slowLinkRatio,
        overheadMs: Long = stallResumeOverheadMs,
    ): Long {
        val refillTicks = ceil(policy.maxRebufferMs / (ratio * tickMs)).toLong()
        return overheadMs + refillTicks * tickMs
    }

    @Test
    fun machineLoveProfileReducesStallCountWithoutIncreasingTotalSilence() {
        // Reproduce § 2.1: 11.307s initial buffer and ~5.9s audio delivered per 10s real time.
        val fixed = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 65_500L,
            deliveryRatioAt = { 0.59 },
            adaptive = false,
            stallResumeOverheadMs = 300L,
        )
        val adaptive = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 65_500L,
            deliveryRatioAt = { 0.59 },
            adaptive = true,
            stallResumeOverheadMs = 300L,
        )

        assertTrue("Fixed 2.5s should stall repeatedly (${fixed.stallCount})", fixed.stallCount >= 5)
        assertTrue(
            "Adaptive (${adaptive.stallCount}) must stall fewer times than fixed (${fixed.stallCount})",
            adaptive.stallCount < fixed.stallCount,
        )
        assertTrue(
            "Adaptive total silence (${adaptive.totalSilenceMs}) must stay within one tick of fixed (${fixed.totalSilenceMs})",
            adaptive.totalSilenceMs <= fixed.totalSilenceMs + 100L,
        )
        assertEquals("Fast start delay must stay 0 when initial buffer >= 1.2s", 0L, adaptive.startupDelayMs)
        assertTrue("Adaptive threshold should step up after repeated stalls", adaptive.finalRebufferThresholdMs > 2_500)
        assertTrue(
            "Adaptive threshold must stay within the real configured cap (got ${adaptive.finalRebufferThresholdMs})",
            adaptive.finalRebufferThresholdMs <= AudioRebufferPolicy().maxRebufferMs,
        )
    }

    @Test
    fun briefDipRecoversQuicklyAtBaseThresholdWithoutOverwaiting() {
        val policy = AudioRebufferPolicy()
        val firstThreshold = policy.onStallStarted(nowMs = 5_000L, bufferedMs = 0L)
        assertEquals(2_500, firstThreshold)
        policy.onStallEnded(nowMs = 6_500L)

        // Healthy playback for 30s+ with buffer >= 12s resets threshold back to base.
        policy.onBufferSample(nowMs = 37_000L, bufferedMs = 16_000L, isPlaying = true)
        assertEquals(2_500, policy.currentRebufferThresholdMs())
        assertFalse(policy.isPrefetchThrottled())
    }

    @Test
    fun stableFastChannelHasZeroStallsAndKeepsPrefetchEnabled() {
        val policy = AudioRebufferPolicy()
        val fast = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 1_500L,
            targetPlayedMs = 90_000L,
            deliveryRatioAt = { 3.0 },
            adaptive = true,
            policy = policy,
        )
        assertEquals(0, fast.stallCount)
        assertEquals(0L, fast.totalSilenceMs)
        assertEquals(0L, fast.startupDelayMs)
        assertTrue(policy.shouldAllowPrefetch(bufferedMs = 20_000L, dataSaverActive = false, isPlaying = true, nowMs = 90_000L))
    }

    @Test
    fun completeNoDataTimesOutInsteadOfWaitingForeverOrInventingAudio() {
        val policy = AudioRebufferPolicy(noDataWaitCapMs = 12_000L)
        val result = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 1_500L,
            targetPlayedMs = 30_000L,
            deliveryRatioAt = { 0.0 },
            adaptive = true,
            policy = policy,
        )
        assertTrue("Zero data must trigger bounded timeout", result.timedOut)
        assertEquals(1, result.stallCount)
        assertTrue("Wait capped near 12s (got ${result.longestStallMs})", result.longestStallMs <= 12_500L)
        // A dead link yields no simulated bandwidth: only the pre-buffered 1.5s can ever play.
        assertEquals(1_500L, result.playedMs)
    }

    @Test
    fun prefetchThrottlesOnLowOrShrinkingBufferAndRestoresAfterRecovery() {
        val policy = AudioRebufferPolicy()
        // Low buffer stops prefetch
        assertFalse(policy.shouldAllowPrefetch(bufferedMs = 5_000L, dataSaverActive = false, isPlaying = true, nowMs = 1_000L))
        // Still below resume hysteresis (12s)
        assertFalse(policy.shouldAllowPrefetch(bufferedMs = 10_000L, dataSaverActive = false, isPlaying = true, nowMs = 2_000L))
        // Shrinking trend stops prefetch even above 8s
        val shrinking = AudioRebufferPolicy()
        shrinking.onBufferSample(nowMs = 1_000L, bufferedMs = 14_000L, isPlaying = true)
        shrinking.onBufferSample(nowMs = 2_000L, bufferedMs = 11_000L, isPlaying = true)
        assertFalse(shrinking.shouldAllowPrefetch(bufferedMs = 11_000L, dataSaverActive = false, isPlaying = true, nowMs = 2_000L))
        // Recovery above 12s with positive trend restores prefetch
        shrinking.onBufferSample(nowMs = 3_000L, bufferedMs = 13_000L, isPlaying = true)
        shrinking.onBufferSample(nowMs = 4_000L, bufferedMs = 15_000L, isPlaying = true)
        shrinking.onBufferSample(nowMs = 5_000L, bufferedMs = 17_000L, isPlaying = true)
        shrinking.onBufferSample(nowMs = 6_000L, bufferedMs = 19_000L, isPlaying = true)
        assertTrue(shrinking.shouldAllowPrefetch(bufferedMs = 19_000L, dataSaverActive = false, isPlaying = true, nowMs = 6_000L))
    }

    @Test
    fun repeatedStallsRaiseRebufferThresholdAndThrottlePrefetchWithoutChangingAudioQuality() {
        val policy = AudioRebufferPolicy()
        assertEquals(2_500, policy.onStallStarted(1_000L, 0L))
        policy.onStallEnded(3_000L)
        assertEquals(3_000, policy.onStallStarted(5_000L, 0L))
        policy.onStallEnded(7_000L)
        assertEquals(2, policy.recentStallCount(8_000L))
        assertTrue(policy.isPrefetchThrottled())
        assertFalse(policy.shouldAllowPrefetch(5_000L, dataSaverActive = false, isPlaying = true, nowMs = 8_000L))

        // More stalls in the same window keep raising only the buffer threshold, capped at max.
        policy.onStallStarted(9_000L, 0L)
        policy.onStallEnded(10_000L)
        assertEquals(3_500, policy.onStallStarted(11_000L, 0L))
        assertEquals(3_500, policy.currentRebufferThresholdMs())
    }

    @Test
    fun thresholdForStallCountUsesRealConfiguredCapAndNeverExceedsIt() {
        val policy = AudioRebufferPolicy()
        assertEquals(2_500, policy.thresholdForStallCount(0))
        assertEquals(2_500, policy.thresholdForStallCount(1))
        assertEquals(3_000, policy.thresholdForStallCount(2))
        assertEquals(3_500, policy.thresholdForStallCount(3))
        assertEquals(
            "Threshold must saturate at the configured ${policy.maxRebufferMs}ms, not an older 10s cap",
            policy.maxRebufferMs,
            policy.thresholdForStallCount(40),
        )

        // Live threshold is capped too, however many stalls land in the window.
        var lastThreshold = 0
        for (i in 1..8) {
            lastThreshold = policy.onStallStarted(nowMs = i * 1_000L, bufferedMs = 0L)
            policy.onStallEnded(nowMs = i * 1_000L + 500L)
        }
        assertEquals(policy.maxRebufferMs, lastThreshold)
        assertEquals(policy.maxRebufferMs, policy.currentRebufferThresholdMs())
    }

    @Test
    fun probe60SlowLinkKeepsMaxPauseAndTotalSilenceWithinFixedBaselineUpTo180s() {
        val targets = listOf(65_500L, 90_000L, 120_000L, 180_000L)
        for (target in targets) {
            val policy = AudioRebufferPolicy()
            val pauseLimitMs = worstCasePauseMs(policy)
            val fixed = AudioRebufferPolicy.simulatePlayback(
                initialBufferMs = 11_307L,
                targetPlayedMs = target,
                tickMs = tickMs,
                deliveryRatioAt = { slowLinkRatio },
                adaptive = false,
                policy = AudioRebufferPolicy(),
                stallResumeOverheadMs = stallResumeOverheadMs,
                maxWallMs = 600_000L,
            )
            val adaptive = AudioRebufferPolicy.simulatePlayback(
                initialBufferMs = 11_307L,
                targetPlayedMs = target,
                tickMs = tickMs,
                deliveryRatioAt = { slowLinkRatio },
                adaptive = true,
                policy = policy,
                stallResumeOverheadMs = stallResumeOverheadMs,
                maxWallMs = 600_000L,
            )
            assertTrue(
                "target=${target}ms adaptive longestStallMs=${adaptive.longestStallMs} must be <= ${pauseLimitMs}ms " +
                    "(${policy.maxRebufferMs}ms threshold / ${slowLinkRatio} delivery + ${stallResumeOverheadMs}ms resume)",
                adaptive.longestStallMs <= pauseLimitMs,
            )
            assertTrue(
                "target=${target}ms adaptive totalSilenceMs=${adaptive.totalSilenceMs} must stay within one tick of fixed ${fixed.totalSilenceMs}",
                adaptive.totalSilenceMs <= fixed.totalSilenceMs + tickMs,
            )
            assertTrue(
                "target=${target}ms adaptive threshold must stay capped (got ${adaptive.finalRebufferThresholdMs})",
                adaptive.finalRebufferThresholdMs <= policy.maxRebufferMs,
            )
            assertEquals("Adaptive threshold must not change played progress", target, adaptive.playedMs)
        }
    }

    @Test
    fun stallAdaptationNeverSimulatesExtraBandwidth() {
        // With threshold adaptation pinned off, adaptive and fixed runs must be identical:
        // stalls may never conjure delivery throughput that the link did not provide.
        val pinned = { AudioRebufferPolicy(stepIncrementMs = 0, maxRebufferMs = 2_500) }
        val fixed = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 120_000L,
            tickMs = tickMs,
            deliveryRatioAt = { slowLinkRatio },
            adaptive = false,
            policy = pinned(),
            stallResumeOverheadMs = stallResumeOverheadMs,
            maxWallMs = 600_000L,
        )
        val adaptive = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 120_000L,
            tickMs = tickMs,
            deliveryRatioAt = { slowLinkRatio },
            adaptive = true,
            policy = pinned(),
            stallResumeOverheadMs = stallResumeOverheadMs,
            maxWallMs = 600_000L,
        )

        assertTrue("Scenario must actually stall (${fixed.stallCount})", fixed.stallCount >= 2)
        assertEquals(fixed.stallCount, adaptive.stallCount)
        assertEquals(fixed.totalSilenceMs, adaptive.totalSilenceMs)
        assertEquals(fixed.longestStallMs, adaptive.longestStallMs)
        assertEquals(fixed.playedMs, adaptive.playedMs)
        assertEquals(2_500, adaptive.finalRebufferThresholdMs)
    }

    @Test
    fun conservativeCapBoundsMaxPauseOnSustainedSlowLink() {
        val targets = listOf(65_500L, 120_000L, 180_000L)
        for (target in targets) {
            val fixed = AudioRebufferPolicy.simulatePlayback(
                initialBufferMs = 11_307L,
                targetPlayedMs = target,
                tickMs = tickMs,
                deliveryRatioAt = { slowLinkRatio },
                adaptive = false,
                policy = AudioRebufferPolicy(),
                stallResumeOverheadMs = stallResumeOverheadMs,
                maxWallMs = 600_000L,
            )
            val pureThreshold = AudioRebufferPolicy.simulatePlayback(
                initialBufferMs = 11_307L,
                targetPlayedMs = target,
                tickMs = tickMs,
                deliveryRatioAt = { slowLinkRatio },
                adaptive = true,
                policy = AudioRebufferPolicy(),
                stallResumeOverheadMs = stallResumeOverheadMs,
                maxWallMs = 600_000L,
            )
            val pauseLimitMs = worstCasePauseMs()
            assertTrue(
                "target=${target}ms threshold-only adaptation longest pause must be <= ${pauseLimitMs}ms (got ${pureThreshold.longestStallMs})",
                pureThreshold.longestStallMs <= pauseLimitMs,
            )
            assertTrue(
                "target=${target}ms threshold-only adaptation must stall fewer times than fixed (${pureThreshold.stallCount} >= ${fixed.stallCount})",
                pureThreshold.stallCount < fixed.stallCount,
            )
            // At the real 0.59 delivery ratio, discrete 100ms refill quantization can leave at most
            // 1 extra tick of silence vs fixed 2.5s (e.g. 69.1s vs 69.0s at 120s, matching recheck-ag060/review.md).
            assertTrue(
                "target=${target}ms threshold-only adaptation must stay within 1 simulation tick (${tickMs}ms) of fixed silence (${pureThreshold.totalSilenceMs} > ${fixed.totalSilenceMs + tickMs})",
                pureThreshold.totalSilenceMs <= fixed.totalSilenceMs + tickMs,
            )
            assertTrue(
                "target=${target}ms conservative cap must stay <= ${AudioRebufferPolicy().maxRebufferMs}ms (got ${pureThreshold.finalRebufferThresholdMs})",
                pureThreshold.finalRebufferThresholdMs <= AudioRebufferPolicy().maxRebufferMs,
            )
        }
    }

    @Test
    fun adaptiveThresholdAloneReducesStallsOnSustainedSlowLinkWithoutErrorOrTimeout() {
        val fixed = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 120_000L,
            tickMs = tickMs,
            deliveryRatioAt = { slowLinkRatio },
            adaptive = false,
            policy = AudioRebufferPolicy(),
            stallResumeOverheadMs = stallResumeOverheadMs,
            maxWallMs = 600_000L,
        )
        val adaptive = AudioRebufferPolicy.simulatePlayback(
            initialBufferMs = 11_307L,
            targetPlayedMs = 120_000L,
            tickMs = tickMs,
            deliveryRatioAt = { slowLinkRatio },
            adaptive = true,
            policy = AudioRebufferPolicy(),
            stallResumeOverheadMs = stallResumeOverheadMs,
            maxWallMs = 600_000L,
        )
        assertFalse(adaptive.timedOut)
        assertEquals(120_000L, adaptive.playedMs)
        assertTrue(
            "Adaptive threshold alone must reduce stalls (${adaptive.stallCount} vs ${fixed.stallCount})",
            adaptive.stallCount < fixed.stallCount,
        )
        assertTrue(adaptive.longestStallMs <= worstCasePauseMs())
        assertTrue(adaptive.totalSilenceMs <= fixed.totalSilenceMs + tickMs)
    }
}
