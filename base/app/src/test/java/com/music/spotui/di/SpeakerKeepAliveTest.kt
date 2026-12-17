package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerKeepAliveTest {

    @Test
    fun zeroWriteBackoffSequenceAndBoundedExitAfterMaxConsecutiveZeroWrites() {
        val sleeps = mutableListOf<Long>()
        var timeMs = 1_000L

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { true },
            isPlaying = { true },
            write = {
                timeMs += 2L
                0
            },
            nowMs = { timeMs },
            sleep = { ms -> sleeps += ms },
        )

        assertTrue(result.failed)
        assertTrue(result.stalled)
        assertEquals("stalled_zero_writes", result.stats.failureReason)
        assertEquals(KeepAliveFeederPolicy.MAX_CONSECUTIVE_ZERO_WRITES.toLong(), result.stats.totalWrites)
        assertEquals(KeepAliveFeederPolicy.MAX_CONSECUTIVE_ZERO_WRITES.toLong(), result.stats.zeroWrites)
        assertEquals(KeepAliveFeederPolicy.MAX_CONSECUTIVE_ZERO_WRITES, result.stats.consecutiveZeroWrites)
        assertEquals(2L, result.stats.maxWriteMs)
        // 7 sleeps for 8 consecutive zero writes: 50, 100, 200, 200, 200, 200, 200
        assertEquals(listOf(50L, 100L, 200L, 200L, 200L, 200L, 200L), sleeps)
    }

    @Test
    fun positiveWriteResetsConsecutiveZeroWritesAndBackoff() {
        val writes = ArrayDeque(listOf(0, 0, 1920, 0, 0, -1))
        val sleeps = mutableListOf<Long>()
        var timeMs = 0L

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { true },
            isPlaying = { true },
            write = {
                timeMs += 5L
                writes.removeFirst()
            },
            nowMs = { timeMs },
            sleep = { ms -> sleeps += ms },
        )

        assertTrue(result.failed)
        assertFalse(result.stalled)
        assertEquals("write_error(-1)", result.stats.failureReason)
        assertEquals(6L, result.stats.totalWrites)
        assertEquals(4L, result.stats.zeroWrites)
        assertEquals(2, result.stats.consecutiveZeroWrites)
        assertEquals(listOf(50L, 100L, 50L, 100L), sleeps)
    }

    @Test
    fun negativeWriteExitsImmediatelyWithoutSleep() {
        val sleeps = mutableListOf<Long>()
        var timeMs = 10L

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { true },
            isPlaying = { true },
            write = {
                timeMs += 15L
                -3
            },
            nowMs = { timeMs },
            sleep = { ms -> sleeps += ms },
        )

        assertTrue(result.failed)
        assertFalse(result.stalled)
        assertEquals("write_error(-3)", result.stats.failureReason)
        assertEquals(1L, result.stats.totalWrites)
        assertEquals(0L, result.stats.zeroWrites)
        assertEquals(15L, result.stats.maxWriteMs)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun cancellationOnGenerationMismatchExitsCleanlyWithoutFailure() {
        var active = true
        val sleeps = mutableListOf<Long>()
        var writesCount = 0

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { active },
            isPlaying = { true },
            write = {
                writesCount++
                0
            },
            nowMs = { 100L },
            sleep = { ms ->
                sleeps += ms
                // Simulate stop() incrementing generation during backoff sleep.
                active = false
            },
        )

        assertFalse(result.failed)
        assertFalse(result.stalled)
        assertNull(result.stats.failureReason)
        assertEquals(1, writesCount)
        assertEquals(listOf(50L), sleeps)
    }

    @Test
    fun cancellationAfterWriteExitsCleanlyWithoutSleeping() {
        var active = true
        val sleeps = mutableListOf<Long>()

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { active },
            isPlaying = { true },
            write = {
                // Simulate stop() occurring while write() was in flight.
                active = false
                0
            },
            nowMs = { 100L },
            sleep = { ms -> sleeps += ms },
        )

        assertFalse(result.failed)
        assertFalse(result.stalled)
        assertNull(result.stats.failureReason)
        assertEquals(0L, result.stats.totalWrites)
        assertTrue(sleeps.isEmpty())
    }

    @Test
    fun interruptDuringBackoffSleepExitsCleanly() {
        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { true },
            isPlaying = { true },
            write = { 0 },
            nowMs = { 50L },
            sleep = { throw InterruptedException("stop") },
        )

        // Clear the restored interrupt flag so subsequent tests on this thread are unaffected.
        assertTrue(Thread.interrupted())
        assertFalse(result.failed)
        assertFalse(result.stalled)
        assertNull(result.stats.failureReason)
    }

    @Test
    fun nonPlayingTrackWhileActiveAbortsAsStalled() {
        var playing = true
        var calls = 0

        val result = KeepAliveFeederPolicy.runLoop(
            isActive = { true },
            isPlaying = { playing },
            write = {
                calls++
                playing = false
                9600
            },
            nowMs = { 0L },
            sleep = { },
        )

        assertTrue(result.failed)
        assertTrue(result.stalled)
        assertEquals("not_playing", result.stats.failureReason)
        assertEquals(1, calls)
    }

    @Test
    fun stepHelperTracksMaxWriteDurationAndResetsZeroCount() {
        val stats = KeepAliveFeederPolicy.FeederStats()

        val s1 = KeepAliveFeederPolicy.onWriteResult(stats, written = 0, writeDurationMs = 12L, isActive = true)
        assertTrue(s1.shouldContinue)
        assertFalse(s1.failed)
        assertEquals(50L, s1.sleepMs)
        assertEquals(1, stats.consecutiveZeroWrites)
        assertEquals(12L, stats.maxWriteMs)

        val s2 = KeepAliveFeederPolicy.onWriteResult(stats, written = 4800, writeDurationMs = 45L, isActive = true)
        assertTrue(s2.shouldContinue)
        assertFalse(s2.failed)
        assertEquals(0L, s2.sleepMs)
        assertEquals(0, stats.consecutiveZeroWrites)
        assertEquals(2L, stats.totalWrites)
        assertEquals(1L, stats.zeroWrites)
        assertEquals(45L, stats.maxWriteMs)
    }

    @Test
    fun rapidStopStartIsolatesGenerationsAndPreventsOverlappingFeeders() {
        val coord = KeepAliveCoordinator(retryMs = 10_000L, stallRetryMs = 30_000L)
        coord.setWanted(true)
        assertTrue(coord.canStart(nowMs = 1_000L, hasTrack = false))

        // Start generation 1.
        val gen1 = coord.nextGenerationForStart()
        assertEquals(1, coord.activeFeederCount())
        assertFalse(coord.canStart(nowMs = 1_005L, hasTrack = true))

        // Stop bumps generation before old feeder exits; rapid restart cannot overlap while feeder 1 is still active.
        coord.setWanted(false)
        val stopGen = coord.bumpGenerationOnStop()
        assertTrue(stopGen > gen1)

        coord.setWanted(true)
        assertFalse(
            "Must not spawn overlapping feeder while gen1 feeder is still active",
            coord.canStart(nowMs = 1_010L, hasTrack = false),
        )

        // Old feeder finishes: must NOT own release or record failure because generation changed.
        val gen1OwnsRelease = coord.onFeederFinished(
            gen = gen1,
            sameTrack = false,
            failed = true,
            stalled = true,
            nowMs = 1_020L,
            onOwnedClear = { error("Superseded feeder must not clear active track") },
        )
        assertFalse(gen1OwnsRelease)
        assertEquals(0, coord.activeFeederCount())

        // Now rapid restart is allowed immediately without stall cooldown from superseded gen1.
        assertTrue(coord.canStart(nowMs = 1_021L, hasTrack = false))
    }

    @Test
    fun writeInFlightTrackingAndZeroWriteStallVsErrorCooldown() {
        val coord = KeepAliveCoordinator(retryMs = 10_000L, stallRetryMs = 30_000L)
        coord.setWanted(true)

        val gen1 = coord.nextGenerationForStart()
        coord.onWriteBegin(nowMs = 2_000L)
        assertTrue(coord.isWriteInFlight(nowMs = 2_500L, minDurationMs = 250L))
        coord.onWriteEnd()
        assertFalse(coord.isWriteInFlight(nowMs = 2_500L))

        // Stall failure applies 30s cooldown.
        var cleared = false
        val owns = coord.onFeederFinished(
            gen = gen1,
            sameTrack = true,
            failed = true,
            stalled = true,
            nowMs = 3_000L,
            onOwnedClear = { cleared = true },
        )
        assertTrue(owns)
        assertTrue(cleared)
        assertEquals(0, coord.activeFeederCount())
        assertFalse(coord.canStart(nowMs = 15_000L, hasTrack = false))
        assertTrue(coord.canStart(nowMs = 33_000L, hasTrack = false))

        // Non-stall write error (e.g. ERROR_DEAD_OBJECT) applies shorter 10s cooldown.
        val gen2 = coord.nextGenerationForStart()
        assertTrue(
            coord.onFeederFinished(
                gen = gen2,
                sameTrack = true,
                failed = true,
                stalled = false,
                nowMs = 40_000L,
                onOwnedClear = {},
            )
        )
        assertFalse(coord.canStart(nowMs = 49_999L, hasTrack = false))
        assertTrue(coord.canStart(nowMs = 50_000L, hasTrack = false))
    }

    @Test
    fun escalatingStallBackoffAndOutputRoutingPolicy() {
        val coord = KeepAliveCoordinator(retryMs = 10_000L, stallRetryMs = 30_000L, maxStallRetryMs = 120_000L)
        coord.setWanted(true)

        // Consecutive OS stalls back off 30s -> 60s -> 120s instead of thrashing every 30s.
        val g1 = coord.nextGenerationForStart()
        coord.onFeederFinished(g1, sameTrack = true, failed = true, stalled = true, nowMs = 1_000L, onOwnedClear = {})
        assertFalse(coord.canStart(nowMs = 30_999L, hasTrack = false))
        assertTrue(coord.canStart(nowMs = 31_000L, hasTrack = false))

        val g2 = coord.nextGenerationForStart()
        coord.onFeederFinished(g2, sameTrack = true, failed = true, stalled = true, nowMs = 40_000L, onOwnedClear = {})
        assertFalse(coord.canStart(nowMs = 99_999L, hasTrack = false))
        assertTrue(coord.canStart(nowMs = 100_000L, hasTrack = false))

        val g3 = coord.nextGenerationForStart()
        coord.onFeederFinished(g3, sameTrack = true, failed = true, stalled = true, nowMs = 100_000L, onOwnedClear = {})
        assertFalse(coord.canStart(nowMs = 219_999L, hasTrack = false))
        assertTrue(coord.canStart(nowMs = 220_000L, hasTrack = false))

        coord.resetStallBackoff()
        assertTrue(coord.canStart(nowMs = 220_000L, hasTrack = false))

        // Speaker-only activates keepalive; Bluetooth / wired / USB / BLE stay inactive.
        assertTrue(SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(listOf(2))) // TYPE_BUILTIN_SPEAKER
        assertFalse(SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(listOf(2, 8))) // + TYPE_BLUETOOTH_A2DP
        assertFalse(SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(listOf(2, 26))) // + TYPE_BLE_HEADSET
        assertFalse(SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(listOf(3))) // TYPE_WIRED_HEADSET
        assertFalse(SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(listOf(22))) // TYPE_USB_HEADSET
    }
}
