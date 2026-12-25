package com.music.spotui.video

import org.junit.Assert.*
import org.junit.Test
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import java.util.concurrent.CancellationException

class PlaybackFallbackTest {
    private val cache = SingleFlightCache<String, StreamInfo>(4, 60_000)
    private val id = "test1234567"
    private val fallback = StreamInfo(0, "test", "test", StreamType.VIDEO_STREAM, id, "test", 0)
    private var quickCalls = 0
    private var fullCalls = 0

    private fun load(force: Boolean, failure: Exception): StreamInfo =
        YtmPlaybackInfo.playback(id, id, force, "test", 1, cache, {
            quickCalls++
            throw failure
        }, { fullCalls++; fallback }, emit = {})

    @Test fun anIncompleteAnswerPaysForFallbackOnlyOnceForAudioAndVideo() {
        repeat(2) { assertSame(fallback, load(false, YtmPlaybackInfo.FastUnavailable("noVideo"))) }
        assertEquals(1, quickCalls)
        assertEquals(1, fullCalls)
    }

    @Test fun aRefreshReplacesTheRejectedEntryForBothReaders() {
        cache.get(id) { StreamInfo(0, "old", "old", StreamType.VIDEO_STREAM, id, "old", 0) }
        assertSame(fallback, load(true, IllegalStateException()))
        assertSame(fallback, load(false, IllegalStateException()))
        assertEquals(0, quickCalls)
        assertEquals(1, fullCalls)
    }

    @Test fun cancellationNeverStartsASecondLookup() {
        assertThrows(CancellationException::class.java) { load(false, CancellationException()) }
        assertEquals(0, fullCalls)
        assertEquals(0, cache.cachedSize)
    }

    @Test fun failureOfAnOwnerDoesNotInterruptANonCancelledWaiter() {
        // A cancelled prefetch must not cancel the foreground consumer of the same ID.
        val ownerStarted = java.util.concurrent.CountDownLatch(1)
        val finish = java.util.concurrent.CountDownLatch(1)
        val bg = Thread {
            runCatching { cache.get(id) {
                ownerStarted.countDown()
                finish.await()
                throw InterruptedException("prefetch cancelled")
            } }
        }
        bg.start()
        assertTrue(ownerStarted.await(3, java.util.concurrent.TimeUnit.SECONDS))
        val fg = java.util.concurrent.FutureTask {
            YtmPlaybackInfo.playback(id, id, false, "ref", 1, cache, { fallback },
                { error("must retry the normal direct path") }, emit = {})
        }
        val waiter = Thread(fg)
        waiter.start()
        try {
            val until = System.nanoTime() + 2_000_000_000L
            while (waiter.state != Thread.State.WAITING && System.nanoTime() < until) Thread.yield()
            assertEquals(Thread.State.WAITING, waiter.state)
        } finally {
            finish.countDown()
        }
        assertSame(fallback, fg.get(3, java.util.concurrent.TimeUnit.SECONDS))
        bg.join(3000)
    }
}
