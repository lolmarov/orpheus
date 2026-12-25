package com.music.spotui.video

import org.junit.Assert.*
import org.junit.Test

class ClipCatchupTest {
    @Test fun repeatedColdSeeksHaveAFiniteBudgetUntilConvergenceOrUserAction() {
        val drift = ClipDriftBudget()
        assertEquals(DriftAction.WAIT, drift.tick(1000, -6000, 1200))
        assertEquals(DriftAction.WAIT, drift.tick(3000, -6100, 1000))
        assertEquals(DriftAction.SEEK, drift.tick(5100, -6200, 1000))
        assertEquals(DriftAction.WAIT, drift.tick(8500, -5900, 1000))
        assertEquals(DriftAction.RECOVER, drift.tick(9300, -5500, 1000))
        assertEquals(DriftAction.NORMAL, drift.tick(9600, -120, 1000))
        assertEquals(DriftAction.NORMAL, drift.tick(9900, -8000, 9000))
        assertEquals(DriftAction.NORMAL, drift.tick(10000, -70000, 1200))
        assertEquals(DriftAction.WAIT, drift.tick(10200, -6000, 1200))
        drift.reset()
        assertEquals(DriftAction.WAIT, drift.tick(25000, -6000, 1200))
    }
    @Test fun remixCanCatchUpWithoutFourSeeks() {
        fun action(drift: Long, elapsed: Long, frame: Boolean, initial: Boolean = true) =
            evaluateClipSync(drift, false, true, 1f, 1000 + elapsed, 1000L,
                initial, localAudio = true, frameAfterSeek = frame)
        assertEquals(SyncActionKind.HARD_SEEK, action(-5122, 0, true, false).action)
        for ((dt, d) in listOf(906L to -507L, 1808L to -476L, 2712L to -602L)) {
            val result = action(d, dt, true)
            assertEquals(SyncActionKind.ADJUST_SPEED, result.action)
            assertTrue(result.speed > 1f)
        }
        assertNotEquals(SyncActionKind.HARD_SEEK, action(2100L, 2400L, false).action)
        assertEquals(SyncActionKind.HARD_SEEK, action(2100L, 2400L, true).action)
        assertEquals(SyncActionKind.RESET_SPEED, action(-20L, 4400L, true).action)
    }

    @Test fun slowFirstFrameAfterSeekDoesNotTriggerAnotherReload() {
        for ((dt, lag) in listOf(2750L to -2762L, 5117L to -2109L, 8300L to -1100L)) {
            val decision = evaluateClipSync(lag, false, true, 1f, 1000 + dt, 1000L,
                initialReadySynced = true, localAudio = true, frameAfterSeek = true, catchingUp = true)
            assertEquals(SyncActionKind.ADJUST_SPEED, decision.action)
            assertTrue(decision.speed > 1f)
        }
        assertEquals(SyncActionKind.HARD_SEEK, evaluateClipSync(-90000, false, true, 1f,
            5000, 1000, true, true, true, catchingUp = true).action)
    }
    @Test fun delayedVideoKeepsLoadingUntilTheSyncTargetIsBuffered() {
        for (lag in listOf(-5600L, -10715L)) {
            val decision = evaluateClipSync(lag, false, true, 1f, 13000, 1000, true, true, true,
                catchingUp = true, videoBufferedMs = 4222)
            assertEquals(SyncActionKind.RESET_SPEED, decision.action)
            assertEquals(SyncActionKind.HARD_SEEK, evaluateClipSync(lag, false, true, 1f, 13000,
                1000, true, true, true, catchingUp = true, videoBufferedMs = 16000).action)
        }
    }

    @Test fun audioMotionPrimeDetectsFirstAdvanceWithoutWastingATick() {
        val motion = AudioMotion()
        motion.prime(0L)
        assertFalse(motion.advancing(0L, 1_000L))
        assertTrue(motion.advancing(16L, 1_016L))
        assertTrue(motion.advancing(16L, 1_100L))
        assertFalse(motion.advancing(16L, 1_600L))
    }

    @Test fun canAdoptWarmedAttemptAndVerifyTaggedAcceptsPreSurfaceZeroGen() {
        val warmed = ClipEventBinding(
            transitionGen = 10L,
            trackKey = "ytm:abc",
            clipAttemptGen = 5L,
            quality = com.music.spotui.data.preferences.ClipQuality.AUTO,
            surfaceGen = 0L,
        )
        val bound = warmed.copy(surfaceGen = 7L)
        assertTrue(canAdoptWarmedAttempt(warmed, bound))
        assertFalse(canAdoptWarmedAttempt(bound, bound.copy(surfaceGen = 8L)))
        assertFalse(canAdoptWarmedAttempt(warmed, bound.copy(clipAttemptGen = 6L)))
        assertFalse(canAdoptWarmedAttempt(warmed, bound.copy(trackKey = "ytm:other")))
        assertFalse(canAdoptWarmedAttempt(warmed, bound.copy(quality = com.music.spotui.data.preferences.ClipQuality.P720)))

        val tagged = MusicVideoController.ClipAttempt(warmed, "https://youtube.com/watch?v=abc", 100L)
        val active = MusicVideoController.ClipAttempt(bound, "https://youtube.com/watch?v=abc", 100L)
        assertEquals(active, verifyTaggedClipAttempt(active, tagged, bound, boundSurfaceGen = 7L, boundSurfaceReady = true, requireSurface = true))
        assertNull(verifyTaggedClipAttempt(active, tagged, bound, boundSurfaceGen = 8L, boundSurfaceReady = true, requireSurface = true))
        assertNull(verifyTaggedClipAttempt(active, tagged, bound.copy(clipAttemptGen = 6L), boundSurfaceGen = 7L, boundSurfaceReady = true, requireSurface = true))
    }

    @Test fun canRebindWarmSurfaceAndStreamHeadersCoverNewClients() {
        val prev = ClipEventBinding(
            transitionGen = 10L,
            trackKey = "ytm:abc",
            clipAttemptGen = 5L,
            quality = com.music.spotui.data.preferences.ClipQuality.AUTO,
            surfaceGen = 7L,
        )
        val newer = prev.copy(surfaceGen = 9L)
        assertTrue(canRebindWarmSurface(prev, newer))
        assertFalse(canRebindWarmSurface(prev, prev))
        assertFalse(canRebindWarmSurface(newer, prev))
        assertFalse(canRebindWarmSurface(prev.copy(surfaceGen = 0L), newer))
        assertFalse(canRebindWarmSurface(prev, newer.copy(trackKey = "ytm:other")))

        val tagged = MusicVideoController.ClipAttempt(prev, "https://youtube.com/watch?v=abc", 100L)
        val unrebound = MusicVideoController.ClipAttempt(newer, "https://youtube.com/watch?v=abc", 100L)
        val rebound = unrebound.copy(reboundFromSurfaceGen = 7L)
        assertNull(verifyTaggedClipAttempt(unrebound, tagged, newer, boundSurfaceGen = 9L, boundSurfaceReady = true, requireSurface = true))
        assertEquals(rebound, verifyTaggedClipAttempt(rebound, tagged, newer, boundSurfaceGen = 9L, boundSurfaceReady = true, requireSurface = true))

        assertEquals(
            YtmPlaybackInfo.ANDROID_VR_USER_AGENT,
            YouTubeClipResolver.streamHeaders("https://rr1.googlevideo.com/videoplayback?c=ANDROID_VR&id=1")["User-Agent"],
        )
        assertEquals(
            app.myspoti.ytmusic.InnerTube.TVHTML5_USER_AGENT,
            YouTubeClipResolver.streamHeaders("https://rr1.googlevideo.com/videoplayback?c=TVHTML5&id=1")["User-Agent"],
        )
        assertEquals(
            "https://music.youtube.com/",
            YouTubeClipResolver.streamHeaders("https://rr1.googlevideo.com/videoplayback?c=WEB_REMIX&id=1")["Referer"],
        )
    }
}
