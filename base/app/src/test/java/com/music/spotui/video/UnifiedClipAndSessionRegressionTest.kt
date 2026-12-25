package com.music.spotui.video

import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedClipAndSessionRegressionTest {

    private class FakeDelay {
        val waits = mutableListOf<Long>()
        val gates = mutableListOf<kotlinx.coroutines.CompletableDeferred<Unit>>()

        suspend fun await(ms: Long) {
            waits += ms
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            gates += gate
            gate.await()
        }

        fun fireLast(expectedMs: Long? = null) {
            val idx = if (expectedMs != null) waits.indexOfLast { it == expectedMs } else gates.lastIndex
            if (idx < 0) return
            waits.removeAt(idx)
            gates.removeAt(idx).complete(Unit)
        }
    }

    private class FakeResolver(
        val readyMap: Map<String, ClipState.Ready> = emptyMap(),
    ) : ClipResolver {
        val resolveCalls = mutableListOf<String>()
        override fun recentAnswer(trackId: String): ClipState? = readyMap[trackId]
        override suspend fun resolve(trackId: String, title: String, artist: String, durationMs: Long, requestId: Long): ClipState? {
            resolveCalls += trackId
            return readyMap[trackId]
        }
        override suspend fun refine(ready: ClipState.Ready, title: String, artist: String, durationMs: Long): ClipState.Ready? = null
        override fun discardRetained(token: String?, requestId: Long?) = Unit
        override fun clearMemory() = Unit
    }

    private class FakePort(var unified: Boolean = false) : ClipPlaybackPort {
        val starts = mutableListOf<Pair<String, ClipQuality>>()
        val stops = mutableListOf<Boolean>()
        val audioHolds = mutableListOf<Boolean>()
        override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) = onReady()
        override fun warm(ready: ClipState.Ready, quality: ClipQuality, songPositionMs: Long) = Unit
        override fun start(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long, playing: Boolean, buffering: Boolean) {
            starts += ready.trackId to quality
        }
        override fun stop(clearMedia: Boolean) { stops += clearMedia }
        override fun invalidateStreams(videoUrl: String?) = Unit
        override fun seekToVideo(videoMs: Long) = Unit
        override fun applyHush(hushed: Boolean) = Unit
        override fun onVideoModeActiveChanged(active: Boolean) = Unit
        override fun setAudioStartHold(hold: Boolean) { audioHolds += hold }
        override fun isUnifiedLocalPlayer(trackKey: String): Boolean = unified && trackKey.startsWith("ytm:")
    }

    private fun readyClip(trackId: String, offsetMs: Long = 0L): ClipState.Ready = ClipState.Ready(
        trackId = trackId,
        videoUrl = "https://www.youtube.com/watch?v=${trackId.removePrefix("ytm:")}",
        map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, Long.MAX_VALUE, offsetMs)), 1.0),
        mapComplete = true,
    )

    @Test
    fun constantOffsetMsOrNullAcceptsOnlyConstantNonNegativeYtmMaps() {
        val sameId = readyClip("ytm:BGpzGu9Yp6Y", offsetMs = 0L)
        assertEquals(0L, UnifiedClipPolicy.constantOffsetMsOrNull(true, "BGpzGu9Yp6Y", sameId))

        val positiveOffset = readyClip("ytm:BGpzGu9Yp6Y", offsetMs = 3_500L)
        assertEquals(3_500L, UnifiedClipPolicy.constantOffsetMsOrNull(true, "BGpzGu9Yp6Y", positiveOffset))

        val negativeOffset = readyClip("ytm:BGpzGu9Yp6Y", offsetMs = -2_000L)
        assertNull(UnifiedClipPolicy.constantOffsetMsOrNull(true, "BGpzGu9Yp6Y", negativeOffset))

        val multiSegment = ClipState.Ready(
            trackId = "ytm:BGpzGu9Yp6Y",
            videoUrl = "https://www.youtube.com/watch?v=BGpzGu9Yp6Y",
            map = AudioAlign.TimeMap(
                listOf(
                    AudioAlign.Segment(0L, 10_000L, 1_000L),
                    AudioAlign.Segment(10_000L, Long.MAX_VALUE, 2_000L),
                ),
                0.95,
            ),
        )
        assertNull(UnifiedClipPolicy.constantOffsetMsOrNull(true, "BGpzGu9Yp6Y", multiSegment))

        // Spotify WebView tracks stay on follower player.
        assertNull(UnifiedClipPolicy.constantOffsetMsOrNull(false, "BGpzGu9Yp6Y", sameId))
        assertNull(UnifiedClipPolicy.constantOffsetMsOrNull(true, "OTHER_ID_01", sameId))
    }

    @Test
    fun makeItBunDemGen8RegressionDoesNotAbortClipOnLateQueueIndex() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val port = FakePort(unified = true)
            val clip = readyClip("ytm:BGpzGu9Yp6Y")
            val resolver = FakeResolver(mapOf(clip.trackId to clip))
            val session = PlayerMediaSession(
                resolver = resolver,
                playback = port,
                scope = scope,
                initialPreferredMode = PreferredMediaMode.CLIP,
                initialMusicVideoEnabled = true,
            )

            session.dispatch(MediaIntent.OnForeground)
            // Previous track occupied queueIndex=0.
            session.dispatch(MediaIntent.UpdateTrackContext("ytm:PREVTRACK1", "ytm:PREVTRACK1", "PREV", "PREV", true, "Prev", "Art", 180_000L, null, false, false, false, queueIndex = 0))
            // New track starts via Prepare (cache hit).
            session.dispatch(MediaIntent.Prepare(clip.trackId, "Make It Bun Dem", "Skrillex", 218_000L))
            val genAfterPrepare = session.state.value.clipAttemptGen
            assertTrue(session.state.value.clipOn)
            assertTrue(session.state.value.clipState is ClipState.Ready)
            val stopsAfterPrepare = port.stops.size

            // 1s later PlayerScreen recomposes and delivers queueIndex=1 for the same new track.
            session.dispatch(MediaIntent.UpdateTrackContext(clip.trackId, clip.trackId, "BGpz", "BGpz", true, "Make It Bun Dem", "Skrillex", 218_000L, null, false, false, false, queueIndex = 1))

            assertEquals("Late queueIndex for new track must NOT bump gen or abort clip", genAfterPrepare, session.state.value.clipAttemptGen)
            assertEquals("Must NOT stop in-flight video on initial queueIndex update", stopsAfterPrepare, port.stops.size)
            assertTrue(session.state.value.clipOn)
            assertTrue(session.state.value.clipState is ClipState.Ready)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun duplicateConsecutiveQueueSlotResetsAndRepreparesClip() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val port = FakePort(unified = true)
            val clip = readyClip("ytm:DUPTRACK001")
            val resolver = FakeResolver(mapOf(clip.trackId to clip))
            val session = PlayerMediaSession(
                resolver = resolver,
                playback = port,
                scope = scope,
                initialPreferredMode = PreferredMediaMode.CLIP,
                initialMusicVideoEnabled = true,
            )

            session.dispatch(MediaIntent.OnForeground)
            session.dispatch(MediaIntent.UpdateTrackContext(clip.trackId, clip.trackId, "DUP", "DUP", true, "Dup", "Art", 200_000L, null, false, false, false, queueIndex = 0))
            session.dispatch(MediaIntent.Prepare(clip.trackId, "Dup", "Art", 200_000L))
            val firstGen = session.state.value.clipAttemptGen
            assertTrue(session.state.value.clipOn)

            // Same trackId in queueIndex=1 -> genuine reset + immediate re-prepare (never stuck Idle).
            session.dispatch(MediaIntent.UpdateTrackContext(clip.trackId, clip.trackId, "DUP", "DUP", true, "Dup", "Art", 200_000L, null, false, false, false, queueIndex = 1))
            assertTrue(session.state.value.clipAttemptGen > firstGen)
            assertTrue(session.state.value.clipState is ClipState.Ready)
            assertTrue(session.state.value.clipOn)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun unifiedModeSkipsManualAudioHoldAndHandlesMinimizeToggleQualitySkipAndPause() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val delay = FakeDelay()
        try {
            val port = FakePort(unified = true)
            val c1 = readyClip("ytm:TRACK000001")
            val c2 = readyClip("ytm:TRACK000002")
            val c3 = readyClip("ytm:TRACK000003")
            val resolver = FakeResolver(mapOf(c1.trackId to c1, c2.trackId to c2, c3.trackId to c3))
            var songPos = 15_000L
            val session = PlayerMediaSession(
                resolver = resolver,
                playback = port,
                scope = scope,
                delayFn = delay::await,
                songPositionProvider = { songPos },
                initialPreferredMode = PreferredMediaMode.CLIP,
                initialMusicVideoEnabled = true,
            )

            session.dispatch(MediaIntent.OnForeground)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
            session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = true))
            session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
            session.dispatch(MediaIntent.Prepare(c1.trackId, "One", "Art", 180_000L))
            val b1 = session.currentBinding()
            session.dispatch(MediaIntent.FirstFrameRendered(b1.clipAttemptGen, c1.trackId, c1.videoUrl, b1.quality, b1.transitionGen, 1L, songPos))

            // Mid-track STATE_BUFFERING in unified mode must NOT call setAudioStartHold(true).
            session.dispatch(MediaIntent.ClipPlaybackStateChanged(b1.clipAttemptGen, c1.trackId, c1.videoUrl, b1.quality, buffering = true, positionAdvancing = false, transitionGen = b1.transitionGen, surfaceGen = 1L))
            assertTrue("Unified ExoPlayer must not acquire manual audio hold", port.audioHolds.none { it })

            // Manual pause never unpauses automatically.
            session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
            session.dispatch(MediaIntent.PlayIntentChanged(c1.trackId, false))
            assertFalse(session.state.value.playing)
            assertFalse(session.state.value.playIntent)

            // Audio <-> Clip toggle stops with clearMedia=false (disables video track only).
            session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
            assertTrue(port.stops.last() == false)
            assertFalse(session.state.value.clipOn)
            session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.CLIP))
            assertTrue(session.state.value.clipOn)

            // Quality switch bumps attemptGen and restarts with new quality.
            val beforeQ = session.state.value.clipAttemptGen
            session.dispatch(MediaIntent.SelectQuality(ClipQuality.P720))
            assertTrue(session.state.value.clipAttemptGen > beforeQ)
            assertEquals(ClipQuality.P720, port.starts.last().second)

            // Rapid skip x3 ends cleanly on c3 and ignores stale c1 frame events.
            session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
            session.dispatch(MediaIntent.PlayIntentChanged(c1.trackId, true))
            session.dispatch(MediaIntent.Prepare(c2.trackId, "Two", "Art", 180_000L))
            session.dispatch(MediaIntent.Prepare(c3.trackId, "Three", "Art", 180_000L))
            assertEquals(c3.trackId, session.state.value.trackKey)
            assertFalse(session.state.value.firstFrameRendered)
            session.dispatch(MediaIntent.FirstFrameRendered(b1.clipAttemptGen, c1.trackId, c1.videoUrl, b1.quality, b1.transitionGen, 1L, 0L))
            assertFalse("Stale event from c1 must not confirm frame on c3", session.state.value.firstFrameRendered)
        } finally {
            scope.cancel()
        }
    }
}
