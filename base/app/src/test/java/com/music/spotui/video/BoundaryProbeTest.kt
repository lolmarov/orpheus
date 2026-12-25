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

class BoundaryProbeTest {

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
        var callback: ((Boolean)->Unit)? = null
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
            callback?.invoke(hold)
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
                isYtm = true,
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
    // Same order as LocalPlayer.play() and onPlaybackStateChanged(READY).
    @Test fun cachedBeforeAudioReady() = runCase(false,false)
    @Test fun cachedButPreviousTrackStillInSession() = runCase(true,false)
    @Test fun cachedWithBufferingFlag() = runCase(false,true)
    private fun runCase(oldTrack: Boolean, buffering: Boolean) = withSession(PreferredMediaMode.CLIP) { s,r,p,d,t,_,_,_ ->
        val url="https://youtube.com/watch?v=v1"
        s.dispatch(MediaIntent.AttachPlayerScreen)
        s.dispatch(MediaIntent.SetSurfaces(1))
        s.setTrack(if (oldTrack) "old" else "t1")
        s.dispatch(MediaIntent.UpdateEnvironment(playing=true,audioBuffering=buffering))
        r.recent["t1"]=readyClip("t1",videoUrl=url)
        var held=true
        var playWhenReady=false
        fun register() = s.dispatch(MediaIntent.AudioHoldRequested("t1",s.state.value.clipAttemptGen))
        // Reproduce LocalPlayer.setClipStartHold for active local item, no user pause, no cast.
        p.callback = { hold ->
            if (hold) {
                held=true
                register()
                if(playWhenReady) playWhenReady=false
            } else if(held) {
                held=false
                playWhenReady=true
            }
        }
        fun info(tag:String) = println("prev=$oldTrack buf=$buffering $tag gen="+s.state.value.clipAttemptGen+" state="+s.state.value.startBarrierState+" clip="+s.state.value.clipState.javaClass.simpleName+" held="+held+" pwr="+playWhenReady+" waiters="+d.activeWaiters.map{it.ms}+" callbacks="+p.audioHolds)
        register()
        info("registered")
        s.dispatch(MediaIntent.PlayIntentChanged(s.state.value.trackKey,true))
        s.dispatch(MediaIntent.Prepare("t1","T","A",180_000L))
        s.dispatch(MediaIntent.UpdateEnvironment(playing=true,audioBuffering=false))
        if(held) s.dispatch(MediaIntent.AudioReadyForBarrier("t1",s.state.value.clipAttemptGen))
        info("post-audio")
        if (d.hasWaiter(500L)) { t(1500L); d.trigger(500L) }
        if (d.hasWaiter(3000L)) { t(4000L); d.trigger(3000L) }
        t(5000L)
        if (d.hasWaiter(4000L)) d.trigger(4000L)
        info("4s")
        val okAtFour = playWhenReady
        t(11000L)
        if (d.hasWaiter(9500L)) d.trigger(9500L)
        info("10s")
        assertTrue("Audio has to start after 4s even without a frame",okAtFour)
    }
}
