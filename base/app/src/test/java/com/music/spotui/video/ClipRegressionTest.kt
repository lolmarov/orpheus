package com.music.spotui.video

import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode
import com.music.spotui.ui.components.shouldShowQualityPopup
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipRegressionTest {

    private class FakeDelay {
        data class Waiter(val ms: Long, val gate: CompletableDeferred<Unit> = CompletableDeferred())
        val activeWaiters = mutableListOf<Waiter>()

        suspend fun await(ms: Long) {
            val w = Waiter(ms)
            activeWaiters += w
            try {
                w.gate.await()
            } finally {
                activeWaiters.remove(w)
            }
        }

        fun trigger(expectedMs: Long? = null) {
            val w = (if (expectedMs != null) activeWaiters.firstOrNull { it.ms == expectedMs } else null)
                ?: activeWaiters.firstOrNull()
                ?: error("Expected an active delay waiter${expectedMs?.let { " ($it ms)" } ?: ""}")
            if (expectedMs != null) assertEquals(expectedMs, w.ms)
            w.gate.complete(Unit)
        }

        fun hasWaiter(ms: Long): Boolean = activeWaiters.any { it.ms == ms }
    }

    private class FakeClipResolver : ClipResolver {
        val recent = HashMap<String, ClipState>()
        val resolveCalls = mutableListOf<String>()
        val refineCalls = mutableListOf<String>()
        val discarded = mutableListOf<Pair<String?, Long?>>()
        var clearMemoryCount = 0

        var resolveHandler: suspend (String) -> ClipState? = { null }
        var refineHandler: suspend (ClipState.Ready) -> ClipState.Ready? = { null }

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
        ): ClipState.Ready? {
            refineCalls += ready.trackId
            return refineHandler(ready)
        }

        override fun discardRetained(token: String?, requestId: Long?) {
            discarded += token to requestId
        }

        override fun clearMemory() {
            clearMemoryCount++
            recent.clear()
        }
    }

    private class FakePlaybackPort : ClipPlaybackPort {
        val preloads = mutableListOf<Triple<String, ClipQuality, Boolean>>()
        val warms = mutableListOf<String>()
        val starts = mutableListOf<Triple<String, ClipQuality, Boolean>>()
        val stops = mutableListOf<Boolean>()
        val invalidated = mutableListOf<String?>()
        val seeks = mutableListOf<Long>()
        val hushes = mutableListOf<Boolean>()
        val videoModeSwitches = mutableListOf<Boolean>()
        val barrierPrepares = mutableListOf<Triple<String, ClipQuality, Long>>()
        val audioHolds = mutableListOf<Boolean>()
        val barrierReleases = mutableListOf<Triple<String, ClipQuality, Long>>()
        val telemetryEvents = mutableListOf<String>()
        var recreatePlayerCount = 0
        var pendingPreloadCallback: (() -> Unit)? = null
        var autoCompletePreload = true

        override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) {
            preloads += Triple(videoUrl, quality, fresh)
            if (autoCompletePreload) onReady() else pendingPreloadCallback = onReady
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
            starts += Triple(ready.trackId, quality, clipSound)
        }

        override fun stop(clearMedia: Boolean) {
            stops += clearMedia
        }

        override fun invalidateStreams(videoUrl: String?) {
            invalidated += videoUrl
        }

        override fun seekToVideo(videoMs: Long) {
            seeks += videoMs
        }

        override fun applyHush(hushed: Boolean) {
            hushes += hushed
        }

        override fun onVideoModeActiveChanged(active: Boolean) {
            videoModeSwitches += active
        }

        override fun prepareBarrierVideo(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {
            barrierPrepares += Triple(ready.trackId, quality, songPositionMs)
        }

        override fun setAudioStartHold(hold: Boolean) {
            audioHolds += hold
        }

        override fun releaseBarrierStart(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {
            barrierReleases += Triple(ready.trackId, quality, songPositionMs)
        }

        override fun recreatePlayer() {
            recreatePlayerCount++
        }

        override fun logTelemetry(event: String) {
            telemetryEvents += event
        }
    }

    private fun readyClip(
        trackId: String,
        videoUrl: String = "https://youtube.com/watch?v=$trackId",
        offsetMs: Long = 0L,
        mapComplete: Boolean = false,
    ) = ClipState.Ready(
        trackId = trackId,
        videoUrl = videoUrl,
        map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, 200_000L, offsetMs)), score = 0.95),
        mapComplete = mapComplete,
    )

    private fun withSession(
        initialPreferredMode: PreferredMediaMode = PreferredMediaMode.AUDIO,
        initialClipQuality: ClipQuality = ClipQuality.AUTO,
        block: suspend (
            session: PlayerMediaSession,
            resolver: FakeClipResolver,
            playback: FakePlaybackPort,
            delays: FakeDelay,
            setElapsed: (Long) -> Unit,
            persistedModes: MutableList<PreferredMediaMode>,
            persistedQualities: MutableList<ClipQuality>,
            seekedSongs: MutableList<Long>,
        ) -> Unit,
    ) = runBlocking {
        val job = SupervisorJob()
        val resolver = FakeClipResolver()
        val playback = FakePlaybackPort()
        val delays = FakeDelay()
        var nowElapsed = 1_000L
        val persistedModes = mutableListOf<PreferredMediaMode>()
        val persistedQualities = mutableListOf<ClipQuality>()
        val seekedSongs = mutableListOf<Long>()
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            elapsedMs = { nowElapsed },
            songPositionProvider = { 10_000L },
            songDurationProvider = { 180_000L },
            delayFn = { ms -> delays.await(ms) },
            onPersistPreferredMode = { persistedModes += it },
            onPersistClipQuality = { persistedQualities += it },
            onSeekSong = { seekedSongs += it },
            initialPreferredMode = initialPreferredMode,
            initialClipQuality = initialClipQuality,
        )
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = true))
        try {
            block(
                session,
                resolver,
                playback,
                delays,
                { nowElapsed = it },
                persistedModes,
                persistedQualities,
                seekedSongs,
            )
        } finally {
            job.cancel()
        }
    }

    private fun PlayerMediaSession.setTrack(
        trackId: String,
        canvasUrl: String? = null,
        canvasFirstFrame: Boolean = false,
        allowCanvas: Boolean = true,
        canvasLoading: Boolean = false,
    ) {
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
                canvasUrl = canvasUrl,
                canvasFirstFrameShown = canvasFirstFrame,
                allowCanvas = allowCanvas,
                canvasLoading = canvasLoading,
            )
        )
    }

    @Test fun afterFrame() = withSession(PreferredMediaMode.CLIP) { s,r,p,d,t,_,_,_ ->
        val url="https://youtube.com/watch?v=v1"
        r.recent["t1"]=readyClip("t1",videoUrl=url)
        s.setTrack("t1")
        s.dispatch(MediaIntent.Prepare("t1","T","A",180_000L))
        s.dispatch(MediaIntent.SurfaceAttached(surfaceGen=7L,available=true))
        val b=s.currentBinding()
        s.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen,"t1",url,b.quality,transitionGen=b.transitionGen,surfaceGen=7L))
        fun state(wait:Boolean) = s.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen,"t1",url,b.quality,buffering=wait,positionAdvancing=!wait,transitionGen=b.transitionGen,surfaceGen=7L))
        state(true)
        t(1500L)
        d.trigger(500L)
        val original=d.activeWaiters.first{it.ms==9500L}
        t(4500L)
        state(false)
        t(5000L)
        state(true)
        val keptDeadline=d.activeWaiters.any{it===original}
        println("jitter after first frame: hasFrame="+s.state.value.isFrameConfirmedForCurrentSurface+" originalDeadlineAlive="+d.activeWaiters.any{it===original}+" newWaiters="+d.activeWaiters.map{it.ms})
        if(d.hasWaiter(500L)) d.trigger(500L)
        if(d.hasWaiter(9500L)) d.trigger(9500L)
        println("prompt before network change="+s.state.value.clipTimeoutPrompt)
        s.dispatch(MediaIntent.UpdateEnvironment(meteredNetwork=true))
        println("prompt after network change="+s.state.value.clipTimeoutPrompt)
        assertTrue("READY without frame must keep original deadline", keptDeadline)
    }

    @Test fun unavailable() = withSession(PreferredMediaMode.CLIP) { s,r,p,d,_,_,_,_ ->
        s.dispatch(MediaIntent.AttachPlayerScreen)
        s.dispatch(MediaIntent.SetSurfaces(1))
        r.resolveHandler={ ClipState.Unavailable }
        s.setTrack("t1")
        s.dispatch(MediaIntent.Prepare("t1","T","A",180_000L))
        s.dispatch(MediaIntent.AudioReadyForBarrier("t1",s.state.value.clipAttemptGen))
        assertTrue("Controller must release initial LocalPlayer hold or schedule a timeout",p.audioHolds.lastOrNull()==false || d.hasWaiter(4000L))
        println("unavailable after hold by LocalPlayer: holdCallbacks="+p.audioHolds+" timeout="+d.hasWaiter(4000L)+" barrier="+s.state.value.startBarrierState)
    }

    @Test fun prepareFresh() = withSession(PreferredMediaMode.CLIP) { s,r,p,d,_,_,_,_ ->
        r.resolveHandler={ readyClip(it) }
        s.dispatch(MediaIntent.Prepare("other","T","A",180_000L))
        assertTrue("Resolver returned Ready but session still Searching",s.state.value.clipState is ClipState.Ready)
        println("prepare uncached: calls="+r.resolveCalls+" state="+s.state.value.clipState.javaClass.simpleName)
    }

    @Test fun retryTwice() = withSession(PreferredMediaMode.CLIP) { s,r,p,d,_,_,_,_ ->
        val url="https://youtube.com/watch?v=v1"
        r.recent["t1"]=readyClip("t1",videoUrl=url)
        s.setTrack("t1")
        s.dispatch(MediaIntent.Prepare("t1","T","A",180_000L))
        s.dispatch(MediaIntent.SetSurfaces(1))
        repeat(2){s.dispatch(MediaIntent.VideoPlaybackError("t1",url,attemptGen=s.state.value.clipAttemptGen,quality=ClipQuality.AUTO))}
        println("failure="+s.state.value.clipFailed)
        s.dispatch(MediaIntent.RetryClip)
        val firstGen=s.state.value.clipAttemptGen
        val firstCalls=p.starts.size
        repeat(1){s.dispatch(MediaIntent.RetryClip);println("retry "+it+" gen="+s.state.value.clipAttemptGen+" starts="+p.starts.size+" preloads="+p.preloads.size+" invalidated="+p.invalidated.size)}

        assertEquals("Extra playback start after second Retry", firstCalls,p.starts.size)
        assertEquals(firstGen,s.state.value.clipAttemptGen)
    }

    @Test fun timeoutPrompt() = withSession(PreferredMediaMode.CLIP) { s,r,p,d,t,_,_,_ ->
        val url="https://youtube.com/watch?v=v1"
        r.recent["t1"]=readyClip("t1",videoUrl=url)
        s.setTrack("t1")
        s.dispatch(MediaIntent.Prepare("t1","T","A",180_000L))
        s.dispatch(MediaIntent.SurfaceAttached(surfaceGen=7L,available=true))
        val b=s.currentBinding()
        s.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen,"t1",url,b.quality,buffering=true,positionAdvancing=false,transitionGen=b.transitionGen,surfaceGen=7L))
        t(1500L)
        d.trigger(500L)
        t(11000L)
        d.trigger(9500L)
        assertTrue(s.state.value.clipTimeoutPrompt)
        s.dispatch(MediaIntent.UpdateEnvironment(meteredNetwork=true))
        assertTrue("Changing network must not clear Retry before a frame", s.state.value.clipTimeoutPrompt)
    }
}
