package com.music.spotui.video

import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSessionAndStreamFixesTest {

    private class TestResolver : ClipResolver {
        val recent = HashMap<String, ClipState>()
        val resolveCalls = mutableListOf<String>()
        var resolveHandler: suspend (String) -> ClipState? = { null }

        override fun recentAnswer(trackId: String): ClipState? = recent[trackId]

        override suspend fun resolve(
            trackId: String,
            title: String,
            artist: String,
            durationMs: Long,
            requestId: Long,
        ): ClipState? {
            resolveCalls += trackId
            val result = resolveHandler(trackId)
            if (result is ClipState.Ready || result is ClipState.Unavailable) {
                recent[trackId] = result
            }
            return result
        }

        override suspend fun refine(
            ready: ClipState.Ready,
            title: String,
            artist: String,
            durationMs: Long,
        ): ClipState.Ready? = null

        override fun discardRetained(token: String?, requestId: Long?) = Unit

        override fun clearMemory() {
            recent.clear()
        }
    }

    private class TestPlaybackPort : ClipPlaybackPort {
        val preloads = mutableListOf<Triple<String, ClipQuality, Boolean>>()
        val warms = mutableListOf<String>()
        val starts = mutableListOf<String>()
        val invalidated = mutableListOf<String?>()
        val videoModeSwitches = mutableListOf<Boolean>()

        override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) {
            preloads += Triple(videoUrl, quality, fresh)
            onReady()
        }

        override fun warm(ready: ClipState.Ready, quality: ClipQuality, songPositionMs: Long) {
            warms += ready.trackId
        }

        override fun start(
            ready: ClipState.Ready,
            quality: ClipQuality,
            clipSound: Boolean,
            songPositionMs: Long,
            playing: Boolean,
            buffering: Boolean,
        ) {
            starts += ready.trackId
        }

        override fun stop(clearMedia: Boolean) = Unit
        override fun invalidateStreams(videoUrl: String?) { invalidated += videoUrl }
        override fun seekToVideo(videoMs: Long) = Unit
        override fun applyHush(hushed: Boolean) = Unit
        override fun onVideoModeActiveChanged(active: Boolean) { videoModeSwitches += active }
    }

    private fun readyClip(trackId: String) = ClipState.Ready(
        trackId = trackId,
        videoUrl = "https://youtube.com/watch?v=$trackId",
        map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, 180_000L, 0L)), score = 0.95),
        mapComplete = true,
    )

    private fun PlayerMediaSession.setTrack(trackId: String) {
        dispatch(
            MediaIntent.UpdateTrackContext(
                trackKey = trackId,
                activeMediaTrackKey = trackId,
                displayedTrackId = trackId,
                actualTrackId = trackId,
                isYtm = false,
                title = "Title $trackId",
                artist = "Artist $trackId",
                durationMs = 180_000L,
                canvasUrl = null,
                canvasFirstFrameShown = false,
                allowCanvas = true,
            )
        )
    }

    @Test
    fun prepareCompletesPreparationWhenInFlightPrefetchSucceeds() = runBlocking {
        val job = SupervisorJob()
        val resolver = TestResolver()
        val playback = TestPlaybackPort()
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.setTrack("t1")

        val gate = CompletableDeferred<ClipState?>()
        resolver.resolveHandler = { gate.await() }

        // Start background prefetch for t2, then switch to t2 and call Prepare while prefetch is in-flight.
        session.dispatch(MediaIntent.Prefetch("t2", "T2", "A2", 180_000L))
        session.setTrack("t2")
        session.dispatch(MediaIntent.Prepare("t2", "T2", "A2", 180_000L))
        assertEquals(ClipState.Searching, session.state.value.clipState)

        gate.complete(readyClip("t2"))

        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
        assertEquals(listOf("t2"), resolver.resolveCalls)
        assertTrue("t2" in playback.starts)
        job.cancel()
    }

    @Test
    fun prepareResolvesTrackIfInFlightPrefetchIsCancelled() = runBlocking {
        val job = SupervisorJob()
        val resolver = TestResolver()
        val playback = TestPlaybackPort()
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.setTrack("t1")

        val prefetchGate = CompletableDeferred<ClipState?>()
        var calls = 0
        resolver.resolveHandler = { id ->
            calls++
            if (calls == 1) prefetchGate.await() else readyClip(id)
        }

        session.dispatch(MediaIntent.Prefetch("t2", "T2", "A2", 180_000L))
        session.setTrack("t2")
        session.dispatch(MediaIntent.Prepare("t2", "T2", "A2", 180_000L))
        assertEquals(ClipState.Searching, session.state.value.clipState)

        // Policy disables background lookups, cancelling the in-flight prefetch job.
        session.dispatch(MediaIntent.UpdateEnvironment(allowBackgroundLookups = false))
        session.dispatch(MediaIntent.OnEnergyPolicyChanged)

        // Prepare must not stay stuck or leave player unprepared: it completes resolution itself.
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
        assertEquals(listOf("t2", "t2"), resolver.resolveCalls)
        assertTrue("t2" in playback.starts)
        job.cancel()
    }

    @Test
    fun warmStreamErrorRetriesOnceAndDeliversErrorStateWithoutVideoModeExit() = runBlocking {
        val job = SupervisorJob()
        val resolver = TestResolver()
        val playback = TestPlaybackPort()
        val warnings = mutableListOf<String>()
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            onLogWarning = { msg, _ -> warnings += msg },
            initialPreferredMode = PreferredMediaMode.AUDIO,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        assertFalse(session.state.value.clipOn)
        assertEquals(listOf("t1"), playback.warms)

        // First warm() error: invalidates and retries fresh preload, without spurious video-mode exit.
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=t1"))
        assertTrue(playback.preloads.any { it.third })
        assertTrue(playback.videoModeSwitches.isEmpty())

        // Second warm() error: delivers clean failure state and does not emit spurious video-mode exit.
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=t1"))
        assertEquals(ClipState.Idle, session.state.value.clipState)
        assertTrue(playback.videoModeSwitches.isEmpty())
        assertTrue(warnings.isNotEmpty())
        job.cancel()
    }

    @Test
    fun streamPreloadStoreEpochBlocksStalePopulateAndKeepsClipOnListeners() {
        val store = StreamPreloadStore<String, String>(maxCached = 4) { it }
        val url = "https://youtube.com/watch?v=v1"
        val pending = StreamPreloadStore.Pending<() -> Unit>()
        var listenerCalls = 0
        pending.listeners.add { listenerCalls++ }
        store.putPending(url, pending)

        val staleEpoch = store.epochFor(url)

        // Global invalidation while clipOn == true preserves active listeners and bumps epoch.
        store.invalidate(videoUrl = null, keepActiveListeners = true)
        assertTrue(pending.refresh)
        assertEquals(1, pending.listeners.size)
        assertFalse(store.complete(url, staleEpoch, "stale-source"))
        assertNull(store.get(url))

        // Fresh resolve with current epoch succeeds and populates cache.
        val currentEpoch = store.epochFor(url)
        assertTrue(store.complete(url, currentEpoch, "fresh-source"))
        assertEquals("fresh-source", store.get(url))
        pending.listeners.forEach { it() }
        assertEquals(1, listenerCalls)

        // Track switch bumps global epoch so an in-flight resolve from before switch cannot populate cache.
        val preSwitchEpoch = store.epochFor("https://youtube.com/watch?v=v2")
        store.bumpGlobalEpoch()
        assertFalse(store.complete("https://youtube.com/watch?v=v2", preSwitchEpoch, "stale-after-switch"))
        assertNull(store.get("https://youtube.com/watch?v=v2"))

        // Global invalidation when !clipOn clears warm listeners.
        val warmPending = StreamPreloadStore.Pending<() -> Unit>()
        warmPending.listeners.add {}
        store.putPending(url, warmPending)
        store.invalidate(videoUrl = null, keepActiveListeners = false)
        assertTrue(warmPending.listeners.isEmpty())
    }

    @Test
    fun clipWaitDeadlineDoesNotExtendOnRepeatedStartsForSameEpisode() {
        val deadline = ClipWaitDeadline()
        assertTrue(deadline.startOrKeep(nowMs = 1_000L, timeoutMs = 10_000L, episodeKey = "ep1", reason = ClipWaitReason.BUFFERING))
        assertEquals(11_000L, deadline.deadlineMs)
        assertEquals(10_000L, deadline.remainingMs(1_000L))

        // Jitter calls in the same episode must NOT move deadlineMs forward
        assertFalse(deadline.startOrKeep(nowMs = 4_000L, timeoutMs = 10_000L, episodeKey = "ep1", reason = ClipWaitReason.FIRST_FRAME))
        assertEquals(11_000L, deadline.deadlineMs)
        assertEquals(7_000L, deadline.remainingMs(4_000L))
        assertFalse(deadline.isExpired(10_999L))
        assertTrue(deadline.isExpired(11_000L))

        // New episode starts a fresh monotonic deadline
        assertTrue(deadline.startOrKeep(nowMs = 12_000L, timeoutMs = 10_000L, episodeKey = "ep2", reason = ClipWaitReason.STALLED))
        assertEquals(22_000L, deadline.deadlineMs)
        deadline.clear()
        assertFalse(deadline.active)
    }

    @Test
    fun retryBypassesCachedUnavailableAndResolvesWhenReadyAppears() = runBlocking {
        val job = SupervisorJob()
        val resolver = TestResolver()
        val playback = TestPlaybackPort()
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        resolver.recent["t_u"] = ClipState.Unavailable
        session.setTrack("t_u")
        session.dispatch(MediaIntent.Prepare("t_u", "U", "A", 180_000L))
        assertEquals(ClipState.Unavailable, session.state.value.clipState)
        assertEquals(ClipDisplayPhase.AUDIO, session.state.value.displayPhase)

        // Explicit Retry bypasses cached Unavailable and finds the clip
        resolver.resolveHandler = { readyClip("t_u") }
        session.dispatch(MediaIntent.RetryClip)
        assertEquals(listOf("t_u"), resolver.resolveCalls)
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
        job.cancel()
    }

    @Test
    fun switchingToAudioRejectsLatePreloadAndLateErrorFromClipAttempt() = runBlocking {
        val job = SupervisorJob()
        val resolver = TestResolver()
        var pendingPreload: (() -> Unit)? = null
        val playback = object : ClipPlaybackPort {
            val starts = mutableListOf<String>()
            override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) {
                pendingPreload = onReady
            }
            override fun warm(ready: ClipState.Ready, quality: ClipQuality, songPositionMs: Long) = Unit
            override fun start(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long, playing: Boolean, buffering: Boolean) {
                starts += ready.trackId
            }
            override fun stop(clearMedia: Boolean) = Unit
            override fun invalidateStreams(videoUrl: String?) = Unit
            override fun seekToVideo(videoMs: Long) = Unit
            override fun applyHush(hushed: Boolean) = Unit
            override fun onVideoModeActiveChanged(active: Boolean) = Unit
        }
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        resolver.recent["t_x"] = readyClip("t_x")
        session.setTrack("t_x")
        session.dispatch(MediaIntent.Prepare("t_x", "X", "A", 180_000L))
        val oldBinding = session.currentBinding()

        // User selects Audio before preload/error completes
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        pendingPreload?.invoke()
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                trackId = "t_x",
                videoUrl = "https://youtube.com/watch?v=t_x",
                attemptGen = oldBinding.clipAttemptGen,
                quality = oldBinding.quality,
                transitionGen = oldBinding.transitionGen,
            )
        )
        assertEquals(PreferredMediaMode.AUDIO, session.state.value.preferredMode)
        assertFalse(session.state.value.clipOn)
        assertFalse(session.state.value.clipFailed)
        assertEquals(ClipDisplayPhase.AUDIO, session.state.value.displayPhase)
        job.cancel()
    }

    @Test
    fun bug6VerifyTaggedClipAttemptRejectsMismatchedTagsAndCrossQualityCallbacks() {
        val currentBinding = ClipEventBinding(
            transitionGen = 2L,
            trackKey = "t1",
            clipAttemptGen = 10L,
            quality = ClipQuality.P720,
            surfaceGen = 4L,
        )
        val activeAttempt = MusicVideoController.ClipAttempt(
            binding = currentBinding,
            videoUrl = "https://youtube.com/watch?v=v1",
            startedAtMs = 1_000L,
        )
        val staleQualityAttempt = activeAttempt.copy(
            binding = currentBinding.copy(quality = ClipQuality.P480, clipAttemptGen = 9L)
        )
        val staleSurfaceAttempt = activeAttempt.copy(
            binding = currentBinding.copy(surfaceGen = 3L)
        )

        // Null tag, non-attempt tag, stale quality, and stale surface are all dropped
        assertNull(verifyTaggedClipAttempt(activeAttempt, null, currentBinding, 4L, true, requireSurface = true))
        assertNull(verifyTaggedClipAttempt(activeAttempt, "wrong", currentBinding, 4L, true, requireSurface = true))
        assertNull(verifyTaggedClipAttempt(activeAttempt, staleQualityAttempt, currentBinding, 4L, true, requireSurface = false))
        assertNull(verifyTaggedClipAttempt(activeAttempt, staleSurfaceAttempt, currentBinding, 4L, true, requireSurface = true))

        // Active attempt from previous quality while session already moved on is also dropped
        val oldSessionBinding = currentBinding.copy(clipAttemptGen = 11L, quality = ClipQuality.P1080)
        assertNull(verifyTaggedClipAttempt(activeAttempt, activeAttempt, oldSessionBinding, 4L, true, requireSurface = true))

        // Exact immutable match passes
        assertEquals(
            activeAttempt,
            verifyTaggedClipAttempt(activeAttempt, activeAttempt, currentBinding, 4L, true, requireSurface = true),
        )
    }

    @Test
    fun bug8FastBackgroundForegroundStartsLiveResolveAndSupersedesPendingPreload() = runBlocking {
        // 1. PlayerMediaSession: old resolve blocked in flight across background -> foreground must NOT block new resolve.
        val job = SupervisorJob()
        val resolver = TestResolver()
        val playback = TestPlaybackPort()
        val firstGate = CompletableDeferred<ClipState?>()
        var resolveCount = 0
        resolver.resolveHandler = { id ->
            resolveCount++
            if (resolveCount == 1) firstGate.await() else readyClip(id)
        }
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        assertEquals(1, resolver.resolveCalls.size)

        // Rapid background -> foreground while first resolve is still suspended
        session.dispatch(MediaIntent.OnBackground)
        session.dispatch(MediaIntent.OnForeground)
        assertEquals(2, resolver.resolveCalls.size)
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)

        // Completing the stale first resolve must not overwrite active state
        firstGate.complete(null)
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
        job.cancel()

        // 2. StreamPreloadStore: bumpGlobalEpoch clears superseded pending entries so new callers start fresh.
        val store = StreamPreloadStore<String, String>(maxCached = 4) { it }
        val oldEpoch = store.epochFor("v1")
        val oldPending = StreamPreloadStore.Pending<() -> Unit>(epoch = oldEpoch)
        store.putPending("v1", oldPending)
        store.bumpGlobalEpoch()
        assertNull("Superseded pending request must not be reused after backgrounding", store.getPending("v1"))
        assertFalse("Stale completion must not populate cache after global epoch bump", store.complete("v1", oldEpoch, "stale"))
    }
}
