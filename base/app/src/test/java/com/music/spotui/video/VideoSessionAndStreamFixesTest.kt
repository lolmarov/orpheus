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
}
