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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerMediaSessionTest {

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
        val pausedFailedClips = mutableListOf<Pair<String, Boolean>>()
        val telemetryEvents = mutableListOf<String>()
        var recreatePlayerCount = 0
        var pendingPreloadCallback: (() -> Unit)? = null
        var autoCompletePreload = true
        var waitingWithoutBytes = false
        var decodable = true
        override fun videoReadyToStart(binding: ClipEventBinding) = decodable
        override fun waitingForVideoData(binding: ClipEventBinding) = waitingWithoutBytes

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

        override fun pauseFailedClip(trackKey: String, signInRequired: Boolean) {
            pausedFailedClips += trackKey to signInRequired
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

    @Test
    fun `state machine transitions smoothly across Audio, Canvas, Clean, Clip, and Fullscreen`() = withSession { session, resolver, playback, _, _, persistedModes, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1", canvasUrl = "https://canvas/t1.mp4", canvasFirstFrame = true)
        session.dispatch(MediaIntent.Prepare("t1", "Title t1", "Artist t1", 180_000L))

        // Audio mode + ready Canvas -> CANVAS, switch pill shown, chrome visible
        var st = session.state.value
        assertEquals(MediaVisualMode.CANVAS, st.visualMode)
        assertTrue(st.showClipSwitch)
        assertTrue(st.effectiveIsCanvas)
        assertFalse(st.effectiveIsClip)
        assertEquals(1f, st.chromeAlphaTarget, 0.001f)
        assertTrue("t1" in playback.warms)

        // Tap Canvas -> CANVAS_CLEAN (chromeAlpha = 0f)
        session.dispatch(MediaIntent.ToggleCanvasClean)
        st = session.state.value
        assertEquals(MediaVisualMode.CANVAS_CLEAN, st.visualMode)
        assertTrue(st.canvasClean)
        assertEquals(0f, st.chromeAlphaTarget, 0.001f)

        // Switch to Clip -> CLIP overrides Clean, activates playback & portrait surface
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.CLIP))
        st = session.state.value
        assertEquals(MediaVisualMode.CLIP, st.visualMode)
        assertTrue(st.effectiveIsClip)
        assertTrue(st.clipOn)
        assertFalse(st.effectiveIsCanvas)
        assertFalse(st.canvasClean)
        assertEquals(1f, st.chromeAlphaTarget, 0.001f)
        assertTrue(st.showPortraitVideoSurface)
        assertEquals(listOf(PreferredMediaMode.CLIP), persistedModes)
        assertEquals(listOf(true), playback.videoModeSwitches)

        // Enter Fullscreen -> FULLSCREEN, portrait surface hides, fullscreen overlay shows
        session.dispatch(MediaIntent.SetFullscreen(true))
        st = session.state.value
        assertEquals(MediaVisualMode.FULLSCREEN, st.visualMode)
        assertTrue(st.showFullscreenOverlay)
        assertFalse(st.showPortraitVideoSurface)

        // Switch back to Audio -> AUDIO / CANVAS, exits fullscreen and stops clip playback
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        st = session.state.value
        assertEquals(MediaVisualMode.CANVAS, st.visualMode)
        assertFalse(st.clipOn)
        assertFalse(st.fullscreen)
        assertEquals(listOf(true, false), playback.videoModeSwitches)
    }

    @Test
    fun `clip preference survives track without video and reactivates on next track with video`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["no_vid"] = ClipState.Unavailable
        resolver.recent["with_vid"] = readyClip("with_vid")

        session.setTrack("no_vid", canvasUrl = "https://canvas/nv.mp4", canvasFirstFrame = true)
        session.dispatch(MediaIntent.Prepare("no_vid", "NoVid", "Artist", 180_000L))
        var st = session.state.value
        assertFalse(st.showClipSwitch)
        assertFalse(st.effectiveIsClip)
        assertFalse(st.clipOn)
        assertEquals(MediaVisualMode.CANVAS, st.visualMode)
        assertEquals(PreferredMediaMode.CLIP, st.preferredMode)

        session.setTrack("with_vid", canvasUrl = "https://canvas/wv.mp4", canvasFirstFrame = true)
        session.dispatch(MediaIntent.Prepare("with_vid", "WithVid", "Artist", 180_000L))
        st = session.state.value
        assertTrue(st.showClipSwitch)
        assertTrue(st.effectiveIsClip)
        assertTrue(st.clipOn)
        assertEquals(MediaVisualMode.CLIP, st.visualMode)
    }

    @Test
    fun `canvas clean grace window holds across canvas loading and resets on timeout or non-canvas track`() = withSession { session, _, _, delays, _, _, _, _ ->
        session.setTrack("c1", canvasUrl = "https://canvas/1.mp4", canvasFirstFrame = true)
        session.dispatch(MediaIntent.ToggleCanvasClean)
        assertTrue(session.state.value.canvasClean)

        // Switching to c2 whose canvas is still loading keeps clean requested during 8000ms grace
        session.setTrack("c2", canvasUrl = null, canvasFirstFrame = false, canvasLoading = true)
        assertTrue(session.state.value.canvasCleanRequested)
        assertTrue(delays.hasWaiter(8_000L))

        // If c2 canvas arrives before timeout, CANVAS_CLEAN resumes seamlessly
        session.setTrack("c2", canvasUrl = "https://canvas/2.mp4", canvasFirstFrame = true, canvasLoading = false)
        assertTrue(session.state.value.canvasClean)
        assertFalse(delays.hasWaiter(8_000L))

        // Switching to c3 loading, then timing out 8000ms resets canvasCleanRequested
        session.setTrack("c3", canvasUrl = null, canvasFirstFrame = false, canvasLoading = true)
        assertTrue(delays.hasWaiter(8_000L))
        delays.trigger(8_000L)
        assertFalse(session.state.value.canvasCleanRequested)
        assertEquals(1f, session.state.value.chromeAlphaTarget, 0.001f)

        // ToggleClean on cover-only track is a no-op
        session.setTrack("cover_only", canvasUrl = null, canvasFirstFrame = false, canvasLoading = false)
        session.dispatch(MediaIntent.ToggleCanvasClean)
        assertFalse(session.state.value.canvasCleanRequested)
    }

    @Test
    fun `overlay auto-hide timers pause on quality menu, drag, or lock and use 3s portrait vs 4s landscape`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        // Portrait starts visible with a 3000ms auto-hide timer
        assertTrue(session.state.value.clipOverlayVisible)
        assertTrue(delays.hasWaiter(3_000L))

        // Opening quality menu pauses auto-hide
        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertTrue(session.state.value.qualityMenuVisible)
        assertFalse(delays.hasWaiter(3_000L))

        // Tapping clip surface while quality menu is open dismisses menu without hiding overlay and restarts 3s timer
        session.dispatch(MediaIntent.TapClipSurface)
        assertFalse(session.state.value.qualityMenuVisible)
        assertTrue(session.state.value.clipOverlayVisible)
        assertTrue(delays.hasWaiter(3_000L))

        // Firing 3000ms hides portrait pill
        delays.trigger(3_000L)
        assertFalse(session.state.value.clipOverlayVisible)

        // Entering fullscreen shows controls with 4000ms timer
        session.dispatch(MediaIntent.SetFullscreen(true))
        assertTrue(session.state.value.clipOverlayVisible)
        assertTrue(delays.hasWaiter(4_000L))

        // Dragging pauses 4s timer; releasing restarts 4s timer
        session.dispatch(MediaIntent.SetOverlayDragging(true))
        assertFalse(delays.hasWaiter(4_000L))
        session.dispatch(MediaIntent.SetOverlayDragging(false))
        assertTrue(delays.hasWaiter(4_000L))

        // Controls locked (e.g. sheet open) pauses 4s timer; unlocking restarts and fires hide
        session.dispatch(MediaIntent.SetOverlayControlsLocked(true))
        assertFalse(delays.hasWaiter(4_000L))
        session.dispatch(MediaIntent.SetOverlayControlsLocked(false))
        delays.trigger(4_000L)
        assertFalse(session.state.value.clipOverlayVisible)
    }

    @Test
    fun `quality selection invalidates streams, persists preference, and updates quality label`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, persistedQualities, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        assertEquals("720p", session.state.value.qualityLabel)
        session.dispatch(MediaIntent.UpdateEnvironment(meteredNetwork = true))
        assertEquals("720p", session.state.value.qualityLabel)

        session.dispatch(MediaIntent.ToggleQualityMenu)
        session.dispatch(MediaIntent.SelectQuality(ClipQuality.P480))

        assertEquals(ClipQuality.P480, session.state.value.selectedQuality)
        assertEquals("480p", session.state.value.qualityLabel)
        assertFalse(session.state.value.qualityMenuVisible)
        assertEquals(listOf(ClipQuality.P480), persistedQualities)
        assertTrue("https://youtube.com/watch?v=v1" in playback.invalidated)
        assertTrue(playback.starts.any { it.second == ClipQuality.P480 })
    }

    @Test
    fun `resolver seam transient failure enforces 30s cooldown and recovers after cooldown`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, setElapsed, _, _, _ ->
        resolver.resolveHandler = { null }
        session.setTrack("t_err")
        session.dispatch(MediaIntent.Prepare("t_err", "Err", "Artist", 180_000L))

        assertEquals(listOf("t_err"), resolver.resolveCalls)
        assertEquals(ClipState.Idle, session.state.value.clipState)

        // Within 30s cooldown: prepare does not re-hit resolver
        setElapsed(10_000L)
        session.dispatch(MediaIntent.Prepare("t_err", "Err", "Artist", 180_000L))
        assertEquals(1, resolver.resolveCalls.size)

        // After 30s cooldown: resolver succeeds and activates clip
        resolver.resolveHandler = { readyClip("t_err") }
        setElapsed(35_000L)
        session.dispatch(MediaIntent.Prepare("t_err", "Err", "Artist", 180_000L))
        assertEquals(2, resolver.resolveCalls.size)
        assertTrue(session.state.value.clipOn)
        assertEquals(MediaVisualMode.CLIP, session.state.value.visualMode)
    }

    @Test
    fun `hush resets safely on track switch, background, and clip sound disable`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        resolver.recent["t2"] = readyClip("t2")

        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetClipSound(true))
        session.dispatch(MediaIntent.SetHush(true))
        assertTrue(session.state.value.hushed)

        // Track switch via OnAudioBuffering must un-hush immediately
        session.dispatch(MediaIntent.OnAudioBuffering(true, "t2"))
        assertFalse(session.state.value.hushed)
        assertEquals(listOf(true, false), playback.hushes)

        // Re-hush on t2, then background must un-hush
        session.setTrack("t2")
        session.dispatch(MediaIntent.OnAudioBuffering(false, "t2"))
        session.dispatch(MediaIntent.Prepare("t2", "T2", "A2", 180_000L))
        session.dispatch(MediaIntent.SetHush(true))
        assertTrue(session.state.value.hushed)

        session.dispatch(MediaIntent.OnBackground)
        assertFalse(session.state.value.hushed)
    }

    @Test
    fun `surface attachment triggers refinement via resolver seam and seek maps time offsets`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, seekedSongs ->
        val initial = readyClip("t1", offsetMs = 5_000L, mapComplete = false)
        val refined = readyClip("t1", offsetMs = 5_200L, mapComplete = true)
        resolver.recent["t1"] = initial
        resolver.refineHandler = { refined }

        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.VideoMetricsChanged(videoDurationMs = 190_000L))

        // Surface attaches -> triggers refinement
        session.dispatch(MediaIntent.SetSurfaces(1))
        assertEquals(listOf("t1"), resolver.refineCalls)
        assertTrue((session.state.value.clipState as ClipState.Ready).mapComplete)

        // Position & seek map using refined TimeMap (+5200ms offset)
        assertEquals(15_200L, session.clipPositionMs())
        assertEquals(190_000L, session.clipDurationMs())

        session.dispatch(MediaIntent.SeekClip(25_200L))
        assertEquals(listOf(20_000L), seekedSongs)
        assertEquals(listOf(25_200L), playback.seeks)
    }

    @Test
    fun `playback error retries once with fresh stream and disables clip on second error`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        assertTrue(session.state.value.clipOn)

        // First error -> fresh preload retry
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1"))
        assertTrue(playback.preloads.any { it.third })
        assertTrue(session.state.value.clipOn)

        // Second error on same track -> stops clip gracefully
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1"))
        assertFalse(session.state.value.clipOn)
    }

    @Test
    fun `quality menu toggles off on second tap and resets when entering or leaving fullscreen`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        assertTrue(session.state.value.clipOn)

        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertTrue(session.state.value.qualityMenuVisible)

        // Second tap on gear toggles menu closed cleanly
        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertFalse(session.state.value.qualityMenuVisible)

        // Re-open in portrait, then enter fullscreen -> menu resets so no duplicate popover renders
        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertTrue(session.state.value.qualityMenuVisible)
        session.dispatch(MediaIntent.SetFullscreen(true))
        assertTrue(session.state.value.fullscreen)
        assertFalse(session.state.value.qualityMenuVisible)

        // Re-open in fullscreen, then exit fullscreen -> menu resets cleanly
        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertTrue(session.state.value.qualityMenuVisible)
        session.dispatch(MediaIntent.SetFullscreen(false))
        assertFalse(session.state.value.fullscreen)
        assertFalse(session.state.value.qualityMenuVisible)

        // Tap outside popover in fullscreen calls DismissQualityMenu and keeps controls visible
        session.dispatch(MediaIntent.SetFullscreen(true))
        session.dispatch(MediaIntent.ToggleQualityMenu)
        assertTrue(session.state.value.qualityMenuVisible)
        session.dispatch(MediaIntent.DismissQualityMenu)
        assertFalse(session.state.value.qualityMenuVisible)
        assertTrue(session.state.value.clipOverlayVisible)
    }

    @Test
    fun `shouldShowQualityPopup mounts strictly on current page outside fullscreen`() {
        assertTrue(shouldShowQualityPopup(isCurrentPage = true, qualityMenuVisible = true, fullscreen = false))
        assertFalse(shouldShowQualityPopup(isCurrentPage = false, qualityMenuVisible = true, fullscreen = false))
        assertFalse(shouldShowQualityPopup(isCurrentPage = true, qualityMenuVisible = true, fullscreen = true))
        assertFalse(shouldShowQualityPopup(isCurrentPage = true, qualityMenuVisible = false, fullscreen = false))
    }

    @Test
    fun `collapsing player pauses clip and reopening re-syncs playback`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.dispatch(MediaIntent.SetClipSound(true))
        session.dispatch(MediaIntent.SetHush(true))

        val startsBeforeCollapse = playback.starts.size
        val stopsBeforeCollapse = playback.stops.size
        assertTrue(session.state.value.clipOn)
        assertTrue(session.state.value.hushed)

        // Collapse player (surfaces: 1 -> 0): pauses video without clearing prepared media and un-hushes
        session.dispatch(MediaIntent.SetSurfaces(0))
        assertEquals(0, session.state.value.surfaces)
        assertTrue(session.state.value.clipOn)
        assertFalse(session.state.value.hushed)
        assertEquals(stopsBeforeCollapse + 1, playback.stops.size)
        assertFalse(playback.stops.last())

        // Reopen player (surfaces: 0 -> 1): forces re-sync/start on active clip
        session.dispatch(MediaIntent.SetSurfaces(1))
        assertEquals(1, session.state.value.surfaces)
        assertEquals(startsBeforeCollapse + 1, playback.starts.size)

        // TextureView SurfaceTextureListener.onSurfaceTextureAvailable: re-syncs again cleanly
        session.dispatch(MediaIntent.SurfaceAvailable)
        assertEquals(startsBeforeCollapse + 2, playback.starts.size)
    }

    @Test
    fun `repeated OnAudioBuffering false does not restart already playing clip`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        val startsBefore = playback.starts.size

        // Repeated false buffering events (e.g. ExoPlayer onEvents on repeat tap) must not restart clip
        session.dispatch(MediaIntent.OnAudioBuffering(false, "t1"))
        session.dispatch(MediaIntent.OnAudioBuffering(false, "t1"))
        assertEquals(startsBefore, playback.starts.size)

        // Real transition true -> false DOES resume clip start
        session.dispatch(MediaIntent.OnAudioBuffering(true, "t1"))
        session.dispatch(MediaIntent.OnAudioBuffering(false, "t1"))
        assertEquals(startsBefore + 1, playback.starts.size)
    }

    @Test
    fun `surface available intent is ignored when no surface or clip inactive`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        val startsBefore = playback.starts.size

        // surfaces == 0 -> SurfaceAvailable must not trigger start
        session.dispatch(MediaIntent.SurfaceAvailable)
        assertEquals(startsBefore, playback.starts.size)

        // Clip turned off with surfaces == 1 -> SurfaceAvailable must not trigger start
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        val startsAfterAudio = playback.starts.size
        session.dispatch(MediaIntent.SurfaceAvailable)
        assertEquals(startsAfterAudio, playback.starts.size)
    }

    @Test
    fun `surface transition 1 to 2 and SurfaceAvailable resyncs active clip`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        val startsAfterPortrait = playback.starts.size

        // Fullscreen surface attaches before portrait surface detaches (surfaces: 1 -> 2)
        session.dispatch(MediaIntent.SetSurfaces(2))
        session.dispatch(MediaIntent.SurfaceAvailable)
        assertEquals(startsAfterPortrait + 1, playback.starts.size)
    }

    @Test
    fun `evaluateClipSync enforces 150ms initial STATE_READY snap and 450ms muted resync with 800ms cooldown`() {
        // Initial STATE_READY snap triggers immediately above 150ms even with 0ms elapsed since lastSeekAt
        val initialSnap = evaluateClipSync(
            driftMs = 180L,
            hushed = false,
            playing = true,
            rate = 1f,
            nowMs = 1_000L,
            lastSeekAtMs = 1_000L,
            initialReadySynced = false,
        )
        assertEquals(SyncActionKind.HARD_SEEK, initialSnap.action)

        val initialOk = evaluateClipSync(
            driftMs = -150L,
            hushed = false,
            playing = true,
            rate = 1f,
            nowMs = 1_000L,
            lastSeekAtMs = 1_000L,
            initialReadySynced = false,
        )
        assertEquals(SyncActionKind.ADJUST_SPEED, initialOk.action)

        // Muted resync: >450ms triggers hard seek after 800ms cooldown; <=800ms uses speed adjustment
        val mutedHard = evaluateClipSync(
            driftMs = 460L,
            hushed = false,
            playing = true,
            rate = 1f,
            nowMs = 2_000L,
            lastSeekAtMs = 1_100L,
            initialReadySynced = true,
        )
        assertEquals(SyncActionKind.HARD_SEEK, mutedHard.action)

        val mutedCooldown = evaluateClipSync(
            driftMs = 500L,
            hushed = false,
            playing = true,
            rate = 1f,
            nowMs = 1_900L,
            lastSeekAtMs = 1_100L,
            initialReadySynced = true,
        )
        assertEquals(SyncActionKind.ADJUST_SPEED, mutedCooldown.action)

        val mutedAtBoundary = evaluateClipSync(
            driftMs = 450L,
            hushed = false,
            playing = true,
            rate = 1f,
            nowMs = 5_000L,
            lastSeekAtMs = 0L,
            initialReadySynced = true,
        )
        assertEquals(SyncActionKind.ADJUST_SPEED, mutedAtBoundary.action)

        // Hushed resync keeps 600ms threshold and 2000ms cooldown
        val hushedNoSeek = evaluateClipSync(
            driftMs = 550L,
            hushed = true,
            playing = true,
            rate = 1f,
            nowMs = 5_000L,
            lastSeekAtMs = 0L,
            initialReadySynced = true,
        )
        assertEquals(SyncActionKind.ADJUST_SPEED, hushedNoSeek.action)
    }

    @Test
    fun `track switch resets previous video aspectRatio back to default 16_9`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1")
        resolver.recent["t2"] = readyClip("t2")

        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.VideoMetricsChanged(aspectRatio = 9f / 16f))
        assertEquals(9f / 16f, session.state.value.aspectRatio, 0.001f)

        session.setTrack("t2")
        assertEquals(
            "Track change must reset aspectRatio instead of keeping previous clip's 9:16",
            16f / 9f,
            session.state.value.aspectRatio,
            0.001f,
        )
    }

    @Test
    fun `double playback error does not allow syncDerivedPlayback to re-enable clip in a loop`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        assertTrue(session.state.value.clipOn)

        // First error -> 1 auto retry
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1"))
        assertTrue(session.state.value.clipOn)

        // Second error -> final failure; subsequent syncDerivedPlayback calls must NOT re-enable clipOn
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1"))
        assertFalse(session.state.value.clipOn)

        session.dispatch(MediaIntent.UpdateEnvironment(audioBuffering = true))
        session.dispatch(MediaIntent.UpdateEnvironment(audioBuffering = false))
        session.dispatch(MediaIntent.OnAudioBuffering(false, "t1"))
        assertFalse(
            "Final clip failure must NOT be re-enabled by syncDerivedPlayback",
            session.state.value.clipOn,
        )
        assertFalse(
            "effectiveIsClip must be false after final failure so Clip button doesn't show active",
            session.state.value.effectiveIsClip,
        )
    }

    @Test
    fun `late first frame, metrics, and error callbacks from old attempt or quality are ignored`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        resolver.recent["t2"] = readyClip("t2", videoUrl = "https://youtube.com/watch?v=v2")

        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        val genA = session.state.value.clipAttemptGen

        // Switch to t2 -> late frame/size/error from t1 must be ignored
        session.setTrack("t2")
        session.dispatch(MediaIntent.Prepare("t2", "T2", "A2", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        val genB = session.state.value.clipAttemptGen

        session.dispatch(MediaIntent.FirstFrameRendered(genA, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO))
        assertFalse(session.state.value.firstFrameRendered)
        session.dispatch(MediaIntent.VideoMetricsChanged(aspectRatio = 4f / 3f, attemptGen = genA, quality = ClipQuality.AUTO))
        assertEquals(16f / 9f, session.state.value.aspectRatio, 0.001f)
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1", attemptGen = genA, quality = ClipQuality.AUTO))
        assertTrue(session.state.value.clipOn)

        // Quality switch bumps attemptGen -> old quality frame ignored, new quality accepted
        session.dispatch(MediaIntent.SelectQuality(ClipQuality.P480))
        val genB480 = session.state.value.clipAttemptGen
        assertTrue(genB480 != genB)
        session.dispatch(MediaIntent.FirstFrameRendered(genB, "t2", "https://youtube.com/watch?v=v2", ClipQuality.AUTO))
        assertFalse(session.state.value.firstFrameRendered)
        session.dispatch(MediaIntent.FirstFrameRendered(genB480, "t2", "https://youtube.com/watch?v=v2", ClipQuality.P480))
        assertTrue(session.state.value.firstFrameRendered)
    }

    @Test
    fun `waiting timer shows spinner at 500ms and retry prompt at 10s without resetting codec or false stall on pause`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SetSurfaces(1))
        val gen = session.state.value.clipAttemptGen
        val stopsBeforeWait = playback.stops.size

        // Infinite BUFFERING: 500ms shows spinner, 10s shows Retry/Audio without stopping codec
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(gen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = true)
        )
        assertTrue(delays.hasWaiter(500L))
        delays.trigger(500L)
        assertTrue(session.state.value.clipLoadingIndicator)
        assertFalse(session.state.value.clipTimeoutPrompt)
        assertTrue(delays.hasWaiter(9_500L))
        delays.trigger(9_500L)
        assertTrue(session.state.value.clipTimeoutPrompt)
        assertEquals("Normal buffering must not restart codec", stopsBeforeWait, playback.stops.size)

        // First frame arrives -> clears both loading indicator and timeout prompt
        session.dispatch(MediaIntent.FirstFrameRendered(gen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO))
        assertFalse(session.state.value.clipLoadingIndicator)
        assertFalse(session.state.value.clipTimeoutPrompt)

        // Stall after frame 1 -> starts wait timer; pausing cancels timer cleanly
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                gen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO,
                buffering = false, positionAdvancing = false,
            )
        )
        assertTrue(session.state.value.clipStalled)
        assertTrue(delays.hasWaiter(500L))
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        assertFalse("Pause must never trigger hang timer", delays.hasWaiter(500L))
        assertFalse(session.state.value.clipLoadingIndicator)
        assertFalse(session.state.value.clipTimeoutPrompt)

        // Resume + background return after double failure must NOT auto-restart failed clip
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1", attemptGen = session.state.value.clipAttemptGen, quality = ClipQuality.AUTO))
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1", attemptGen = session.state.value.clipAttemptGen, quality = ClipQuality.AUTO))
        assertTrue(session.state.value.clipFailed)
        session.dispatch(MediaIntent.OnBackground)
        session.dispatch(MediaIntent.OnForeground)
        assertFalse("Background return must not auto-restart failed clip", session.state.value.clipOn)
        assertTrue(session.state.value.clipFailed)

        // Explicit RetryClip clears error and restarts cleanly
        session.dispatch(MediaIntent.RetryClip)
        assertFalse(session.state.value.clipFailed)
        assertTrue(session.state.value.clipOn)
    }

    @Test
    fun `audio buffering on same track does not cancel searching clip preparation`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        val gate = CompletableDeferred<ClipState?>()
        resolver.resolveHandler = { gate.await() }
        session.setTrack("t_buf")
        session.dispatch(MediaIntent.Prepare("t_buf", "Buf", "Artist", 180_000L))
        assertEquals(ClipState.Searching, session.state.value.clipState)

        // Normal initial audio buffering on the SAME track must NOT cancel video search!
        session.dispatch(MediaIntent.OnAudioBuffering(true, "t_buf"))
        assertEquals(ClipState.Searching, session.state.value.clipState)

        gate.complete(readyClip("t_buf"))
        kotlinx.coroutines.yield()
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
    }

    @Test
    fun pausedFrameAndMedia3ReadyDoNotRequireAnotherTextureUpdateOnPlay() {
        for (readyBeforePlay in listOf(true, false)) withSession(PreferredMediaMode.CLIP) {
                session, resolver, playback, _, _, _, _, _ ->
            val url = "https://youtube.com/watch?v=v1"
            resolver.recent["t1"] = readyClip("t1", videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.setTrack("t1")
            session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
            session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 7L, available = true))
            val b = session.currentBinding()
            session.dispatch(MediaIntent.PlayIntentChanged("t1", false))
            session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
            session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, "t1", url, b.quality, b.transitionGen, 7L))
            fun videoState(ready: Boolean) {
                playback.decodable = ready
                // Media3 delivers READY on a paused preview without a second texture update.
                session.dispatch(MediaIntent.ClipPlaybackStateChanged(
                    b.clipAttemptGen, "t1", url, b.quality, buffering = !ready,
                    positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L,
                ))
            }
            videoState(readyBeforePlay)
            session.dispatch(MediaIntent.PlayIntentChanged("t1", true))
            session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
            session.dispatch(MediaIntent.AudioReadyForBarrier("t1", b.clipAttemptGen))
            if (!readyBeforePlay) {
                assertTrue(playback.barrierReleases.isEmpty())
                videoState(true)
            }
            assertEquals("readyBeforePlay=$readyBeforePlay", 1, playback.barrierReleases.size)
            assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
            assertFalse(playback.audioHolds.lastOrNull() == true)
        }
    }

    @Test
    fun unavailablePlaybackNeedsAnExplicitRetryAndCannotLeaveAudioHeld() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val url = "https://youtube.com/watch?v=v1"
        resolver.recent["t1"] = readyClip("t1", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier("t1", b.clipAttemptGen))
        assertEquals(true, playback.audioHolds.last())
        val refused = MediaIntent.VideoPlaybackError(
            "t1", url, attemptGen = b.clipAttemptGen, quality = b.quality,
            transitionGen = b.transitionGen, surfaceGen = 1L,
            errorKind = ClipErrorKind.UNAVAILABLE, reason = "YouTube требует подтверждения входа"
        )
        session.dispatch(refused)
        assertFalse("A sign-in request is not a stale link", playback.preloads.any { it.third })
        assertTrue(session.state.value.canRetryClip)
        assertEquals(false, playback.audioHolds.last())
        assertFalse(session.state.value.clipRetrying)
        session.dispatch(MediaIntent.RetryClip)
        assertTrue(session.state.value.clipOn)
        assertNotEquals(b.clipAttemptGen, session.currentBinding().clipAttemptGen)
        session.dispatch(refused)
        assertFalse(session.state.value.clipFailed)
    }

    @Test
    fun pausedPreviewIsNotShownAsPlayingBeforeReady() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val url = "https://youtube.com/watch?v=v1"
        resolver.recent["t1"] = readyClip("t1", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))
        val b = session.currentBinding()
        val gen = b.clipAttemptGen
        playback.decodable = false
        session.dispatch(MediaIntent.AudioReadyForBarrier("t1", gen))
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(gen, "t1", url, ClipQuality.AUTO,
            buffering = true, transitionGen = b.transitionGen, surfaceGen = 1L))
        session.dispatch(MediaIntent.FirstFrameRendered(gen, "t1", url, ClipQuality.AUTO, b.transitionGen, 1L))
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertNotEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
        playback.decodable = true
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(gen, "t1", url, ClipQuality.AUTO,
            buffering = false, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 1L))
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
        assertEquals(1, playback.barrierReleases.size)
    }

    @Test
    fun previewDuringBufferingDoesNotReleaseAudioInEitherOrder() {
        for (frameFirst in listOf(false, true)) withSession(
            initialPreferredMode = PreferredMediaMode.CLIP
        ) { session, resolver, playback, delays, _, _, _, _ ->
            val t = "t_sync"
            val url = "https://youtube.com/watch?v=vsync"
            resolver.recent[t] = readyClip(t, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.dispatch(MediaIntent.SetSurfaces(1))
            session.setTrack(t)
            session.dispatch(MediaIntent.Prepare(t, "Sync", "Artist", 180_000L))
            val gen = session.state.value.clipAttemptGen
            val preview = MediaIntent.VideoReadyForBarrier(t, gen, url, ClipQuality.AUTO)
            val audio = MediaIntent.AudioReadyForBarrier(t, gen)
            playback.decodable = false
            session.dispatch(if (frameFirst) preview else audio)
            session.dispatch(if (frameFirst) audio else preview)
            assertTrue(playback.barrierReleases.isEmpty())
            assertTrue(delays.hasWaiter(4_000L))
            assertTrue(playback.audioHolds.last())
            playback.decodable = true
            fun playable(g: Long) = MediaIntent.ClipPlaybackStateChanged(
                g, t, url, ClipQuality.AUTO, buffering = false, positionAdvancing = false
            )
            session.dispatch(playable(gen - 1))
            assertTrue(playback.barrierReleases.isEmpty())
            session.dispatch(playable(gen))
            session.dispatch(playable(gen))
            assertEquals(1, playback.barrierReleases.size)
            assertFalse(playback.audioHolds.last())
            assertFalse(delays.hasWaiter(4_000L))
        }
    }

    @Test
    fun `start barrier releases together when audio ready first then video first frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        resolver.recent["t_sync"] = readyClip("t_sync", videoUrl = "https://youtube.com/watch?v=vsync")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_sync")
        session.dispatch(MediaIntent.Prepare("t_sync", "Sync", "Artist", 180_000L))
        val gen = session.state.value.clipAttemptGen

        setElapsed(600L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_sync", gen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue("Audio should be held until video frame arrives", playback.audioHolds.last() == true)
        assertTrue(delays.hasWaiter(4_000L))
        assertTrue(playback.barrierReleases.isEmpty())

        setElapsed(2_100L)
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_sync", gen, "https://youtube.com/watch?v=vsync", ClipQuality.AUTO))
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertTrue("Audio hold must release once video is ready", playback.audioHolds.last() == false)
        assertFalse("Barrier timeout must cancel on success", delays.hasWaiter(4_000L))
    }

    @Test
    fun `start barrier releases together when video ready first then audio ready`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t_vfirst"] = readyClip("t_vfirst", videoUrl = "https://youtube.com/watch?v=vvf")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_vfirst")
        session.dispatch(MediaIntent.Prepare("t_vfirst", "VFirst", "Artist", 180_000L))
        val gen = session.state.value.clipAttemptGen

        session.dispatch(MediaIntent.VideoReadyForBarrier("t_vfirst", gen, "https://youtube.com/watch?v=vvf", ClipQuality.AUTO))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(playback.barrierReleases.isEmpty())

        session.dispatch(MediaIntent.AudioReadyForBarrier("t_vfirst", gen))
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertTrue("Audio must not be held when video is already ready", playback.audioHolds.isEmpty())
    }

    @Test
    fun `empty video buffer retries once after releasing audio and rejects previous frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        val url = "https://youtube.com/watch?v=vto"
        resolver.recent["t_to"] = readyClip("t_to", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_to")
        session.dispatch(MediaIntent.Prepare("t_to", "TO", "Artist", 180_000L))
        val gen = session.state.value.clipAttemptGen
        playback.waitingWithoutBytes = true
        setElapsed(600L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_to", gen))
        setElapsed(4_600L)
        delays.trigger(4_000L)
        assertFalse(playback.audioHolds.last())
        assertFalse(session.state.value.clipTimeoutPrompt)
        assertEquals(1, playback.preloads.count { it.third })
        val retry = session.state.value.clipAttemptGen
        assertTrue(retry > gen)
        session.dispatch(MediaIntent.FirstFrameRendered(gen, "t_to", url, ClipQuality.AUTO))
        assertFalse(session.state.value.firstFrameRendered)
        session.dispatch(MediaIntent.VideoPlaybackError("t_to", url, attemptGen = retry))
        assertEquals(1, playback.preloads.count { it.third })
        assertTrue(session.state.value.clipFailed)
    }

    @Test
    fun `start barrier times out at 4s releases audio and ignores late frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        resolver.recent["t_to"] = readyClip("t_to", videoUrl = "https://youtube.com/watch?v=vto")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_to")
        session.dispatch(MediaIntent.Prepare("t_to", "TO", "Artist", 180_000L))
        val gen = session.state.value.clipAttemptGen

        setElapsed(600L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_to", gen))
        assertTrue(delays.hasWaiter(4_000L))

        setElapsed(4_600L)
        delays.trigger(4_000L)
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertTrue("Timeout must show Retry Clip prompt", session.state.value.clipTimeoutPrompt)
        assertTrue("Audio hold must be released on timeout", playback.audioHolds.last() == false)
        assertEquals(0, playback.barrierReleases.size)

        // Late frame must NOT trigger another barrier release or restart playback
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_to", gen, "https://youtube.com/watch?v=vto", ClipQuality.AUTO))
        assertEquals(0, playback.barrierReleases.size)
    }

    @Test
    fun `start barrier disarms on pause, track switch, unavailable, surface loss, and skips mid-song switch`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        resolver.recent["t_p"] = readyClip("t_p", videoUrl = "https://youtube.com/watch?v=vp")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_p")
        session.dispatch(MediaIntent.Prepare("t_p", "P", "Artist", 180_000L))
        val genP = session.state.value.clipAttemptGen
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_p", genP))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)

        // Pause during wait -> cancels barrier, late frame must not start
        session.dispatch(MediaIntent.PlayIntentChanged("t_p", false))
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertFalse(delays.hasWaiter(4_000L))
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_p", genP, "https://youtube.com/watch?v=vp", ClipQuality.AUTO))
        assertEquals(0, playback.barrierReleases.size)

        // Unavailable releases immediately without waiting 4s
        session.dispatch(MediaIntent.PlayIntentChanged("t_p", true))
        resolver.resolveHandler = { ClipState.Unavailable }
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
        session.setTrack("t_unavail")
        session.dispatch(MediaIntent.Prepare("t_unavail", "Unavail", "Artist", 180_000L))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertFalse(delays.hasWaiter(4_000L))

        // Surface loss during wait releases hold immediately
        resolver.recent["t_surf"] = readyClip("t_surf", videoUrl = "https://youtube.com/watch?v=vsurf")
        session.setTrack("t_surf")
        session.dispatch(MediaIntent.Prepare("t_surf", "Surf", "Artist", 180_000L))
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_surf", session.state.value.clipAttemptGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        session.dispatch(MediaIntent.SetSurfaces(0))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.last() == false)

        // Late frame from track A after switching to track B is ignored
        session.dispatch(MediaIntent.SetSurfaces(1))
        resolver.recent["t_a"] = readyClip("t_a", videoUrl = "https://youtube.com/watch?v=va")
        resolver.recent["t_b"] = readyClip("t_b", videoUrl = "https://youtube.com/watch?v=vb")
        session.setTrack("t_a")
        session.dispatch(MediaIntent.Prepare("t_a", "A", "Artist", 180_000L))
        val genA = session.state.value.clipAttemptGen
        session.setTrack("t_b")
        session.dispatch(MediaIntent.Prepare("t_b", "B", "Artist", 180_000L))
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_a", genA, "https://youtube.com/watch?v=va", ClipQuality.AUTO))
        assertEquals(0, playback.barrierReleases.size)

        // Mid-song switch AUDIO -> CLIP after audio already started does NOT arm barrier
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        session.setTrack("t_mid")
        session.dispatch(MediaIntent.FirstAudioAdvance("t_mid", 94_000L))
        resolver.recent["t_mid"] = readyClip("t_mid", videoUrl = "https://youtube.com/watch?v=vmid")
        session.dispatch(MediaIntent.Prepare("t_mid", "Mid", "Artist", 180_000L))
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.CLIP))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
    }

    @Test
    fun `frame A then minimize then open B rejects late frame A and accepts frame B`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        assertEquals(ClipDisplayPhase.WAITING_SURFACE, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)

        // Surface A attaches and confirms frame A
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 101L, available = true))
        val bindA = session.currentBinding()
        assertEquals(101L, bindA.surfaceGen)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)

        session.dispatch(
            MediaIntent.FirstFrameRendered(
                attemptGen = bindA.clipAttemptGen,
                trackId = bindA.trackKey,
                videoUrl = "https://youtube.com/watch?v=v1",
                quality = bindA.quality,
                transitionGen = bindA.transitionGen,
                surfaceGen = 101L,
            )
        )
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
        assertFalse(session.state.value.showPoster)

        // Minimize (detach surface A) -> poster returns, WAITING_SURFACE, player stays briefly warm
        val stopsBefore = playback.stops.size
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 101L))
        assertEquals(0, session.state.value.surfaces)
        assertEquals(stopsBefore, playback.stops.size)
        assertFalse(session.state.value.isFrameConfirmedForCurrentSurface)
        assertTrue(session.state.value.showPoster)
        assertEquals(ClipDisplayPhase.WAITING_SURFACE, session.state.value.displayPhase)

        // Open B (attach surface B with surfaceGen 102)
        val startsBeforeB = playback.starts.size
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 102L, available = true))
        assertEquals(startsBeforeB + 1, playback.starts.size)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)

        // Late frame A MUST be rejected and NEVER hide poster on B
        val bindB = session.currentBinding()
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                attemptGen = bindA.clipAttemptGen,
                trackId = bindA.trackKey,
                videoUrl = "https://youtube.com/watch?v=v1",
                quality = bindA.quality,
                transitionGen = bindA.transitionGen,
                surfaceGen = 101L,
            )
        )
        assertFalse("Late frame A must never confirm surface B", session.state.value.isFrameConfirmedForCurrentSurface)
        assertTrue("Poster must stay visible on B until frame B arrives", session.state.value.showPoster)

        // Unbound frame (surfaceGen = null) while surfaceGen 102 is active must also be rejected
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                attemptGen = bindB.clipAttemptGen,
                trackId = bindB.trackKey,
                videoUrl = "https://youtube.com/watch?v=v1",
                quality = bindB.quality,
                transitionGen = bindB.transitionGen,
                surfaceGen = null,
            )
        )
        assertFalse("Unbound frame must never confirm active surface B", session.state.value.isFrameConfirmedForCurrentSurface)

        // Frame B arrives -> hides poster and enters PLAYING
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                attemptGen = bindB.clipAttemptGen,
                trackId = bindB.trackKey,
                videoUrl = "https://youtube.com/watch?v=v1",
                quality = bindB.quality,
                transitionGen = bindB.transitionGen,
                surfaceGen = 102L,
            )
        )
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        assertFalse(session.state.value.showPoster)
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
    }

    @Test
    fun `surface B attached before A detached keeps B alive and repeated detach A is idempotent`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 10L, available = true))
        val bindA = session.currentBinding()
        session.dispatch(
            MediaIntent.FirstFrameRendered(bindA.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, bindA.transitionGen, 10L)
        )
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)

        // B attaches BEFORE A detaches -> active surface switches to B, poster returns immediately
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 20L, available = true))
        assertEquals(2, session.state.value.surfaces)
        assertEquals(20L, session.state.value.activeSurfaceGen)
        assertTrue(session.state.value.showPoster)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)

        val stopsBeforeDetachA = playback.stops.size
        // Detaching A must NOT stop playback or clear B
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 10L))
        assertEquals(1, session.state.value.surfaces)
        assertEquals(20L, session.state.value.activeSurfaceGen)
        assertEquals("Detaching old surface A must not stop B", stopsBeforeDetachA, playback.stops.size)

        // Frame B confirms B
        val bindB = session.currentBinding()
        session.dispatch(
            MediaIntent.FirstFrameRendered(bindB.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, bindB.transitionGen, 20L)
        )
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
        assertFalse(session.state.value.showPoster)

        // Repeated detach A is completely idempotent
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 10L))
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 10L))
        assertEquals(1, session.state.value.surfaces)
        assertEquals(20L, session.state.value.activeSurfaceGen)
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
        assertFalse(session.state.value.showPoster)
        assertEquals(stopsBeforeDetachA, playback.stops.size)
    }

    @Test
    fun `destroy then available on same View uses new surfaceGen and rejects old texture frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        // First SurfaceTexture on View V -> gen 1
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))
        val bind1 = session.currentBinding()
        session.dispatch(
            MediaIntent.FirstFrameRendered(bind1.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, bind1.transitionGen, 1L)
        )
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)

        // SurfaceTexture destroyed -> WAITING_SURFACE, poster visible
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 1L))
        assertEquals(ClipDisplayPhase.WAITING_SURFACE, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)

        // New SurfaceTexture created on the SAME View V -> gen 2 (> 1)
        session.dispatch(MediaIntent.SurfaceTextureAvailable(surfaceGen = 2L))
        assertEquals(2L, session.state.value.activeSurfaceGen)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)

        // Late frame from destroyed gen 1 is rejected
        session.dispatch(
            MediaIntent.FirstFrameRendered(bind1.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, bind1.transitionGen, 1L)
        )
        assertTrue(session.state.value.showPoster)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)

        // Heartbeat / frame update from gen 2 confirms gen 2 cleanly
        val bind2 = session.currentBinding()
        session.dispatch(
            MediaIntent.SurfaceFrameUpdated(
                attemptGen = bind2.clipAttemptGen,
                trackId = "t1",
                videoUrl = "https://youtube.com/watch?v=v1",
                quality = ClipQuality.AUTO,
                surfaceGen = 2L,
                transitionGen = bind2.transitionGen,
                atMs = 2_000L,
                confirmFirstFrame = true,
            )
        )
        assertFalse(session.state.value.showPoster)
        assertEquals(ClipDisplayPhase.PLAYING, session.state.value.displayPhase)
    }

    @Test
    fun `re-attach after minimize triggers fresh start and waits for frame on re-attached surface`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 5L, available = true))
        val startsAfterFirst = playback.starts.size
        session.dispatch(MediaIntent.SurfaceDetached(surfaceGen = 5L))
        assertEquals(ClipDisplayPhase.WAITING_SURFACE, session.state.value.displayPhase)

        // Re-attach same View with new surfaceGen 6 -> restarts and shows poster until frame 6
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 6L, available = true))
        assertEquals(startsAfterFirst + 1, playback.starts.size)
        assertEquals(ClipDisplayPhase.WAITING_FRAME, session.state.value.displayPhase)
        assertTrue(session.state.value.showPoster)
    }

    @Test
    fun `buffering ready buffering jitter without real frames never extends 10s deadline`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, setElapsed, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 7L, available = true))
        val b = session.currentBinding()

        setElapsed(1_000L)
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L)
        )
        // Overlay auto-hide (3000ms) may also be active; assert strictly ONE 500ms wait timer.
        assertEquals(1, delays.activeWaiters.count { it.ms == 500L })
        assertTrue(delays.hasWaiter(500L))

        // Spinner at 500ms
        setElapsed(1_500L)
        delays.trigger(500L)
        assertTrue(session.state.value.showClipLoadingIndicator)
        assertEquals(1, delays.activeWaiters.count { it.ms == 9_500L })
        val originalDeadlineWaiter = delays.activeWaiters.first { it.ms == 9_500L }

        // Jitter: buffering -> ready (no frame!) -> buffering -> ready -> buffering
        setElapsed(4_000L)
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = false, positionAdvancing = true, transitionGen = b.transitionGen, surfaceGen = 7L)
        )
        setElapsed(5_000L)
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L)
        )
        setElapsed(8_000L)
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = false, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L)
        )
        setElapsed(9_000L)
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", "https://youtube.com/watch?v=v1", ClipQuality.AUTO, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L)
        )

        // MUST still be the EXACT original single 9500ms waiter instance — never cancelled, restarted, or extended!
        assertEquals(1, delays.activeWaiters.count { it.ms == 9_500L })
        assertTrue(originalDeadlineWaiter === delays.activeWaiters.first { it.ms == 9_500L })
        setElapsed(11_000L)
        delays.trigger(9_500L)
        assertTrue(session.state.value.clipTimeoutPrompt)
        assertEquals(ClipDisplayPhase.ERROR, session.state.value.displayPhase)
        assertEquals(ClipErrorKind.TIMEOUT, session.state.value.clipErrorKind)
        assertTrue(session.state.value.canRetryClip)
    }

    @Test
    fun `start barrier waits up to 4s even when surface is initially missing`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        resolver.recent["t_nosurf"] = readyClip("t_nosurf", videoUrl = "https://youtube.com/watch?v=vns")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        // Note: NO surface attached yet (surfaces == 0)
        session.setTrack("t_nosurf")
        session.dispatch(MediaIntent.Prepare("t_nosurf", "NoSurf", "Artist", 180_000L))
        val gen = session.state.value.clipAttemptGen

        setElapsed(1_000L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_nosurf", gen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.last() == true)
        assertTrue(delays.hasWaiter(4_000L))

        // Timeout at 4s releases audio hold and surfaces Retry prompt
        setElapsed(5_000L)
        delays.trigger(4_000L)
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.last() == false)
        assertTrue(session.state.value.clipTimeoutPrompt)
        assertEquals(ClipDisplayPhase.ERROR, session.state.value.displayPhase)
    }

    @Test
    fun `automatic YTM metadata failure leaves audio usable without a missing clip error`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.resolveHandler = { null }
        session.setTrack("ytm:nbuCy7jS61Y")
        session.dispatch(MediaIntent.Prepare("ytm:nbuCy7jS61Y", "Track", "Artist", 180_000L))
        assertEquals(ClipState.Idle, session.state.value.clipState)
        assertFalse(session.state.value.clipResolveFailed)
        assertFalse(session.state.value.clipFailed)
        assertFalse(session.state.value.displayPhase == ClipDisplayPhase.ERROR)
    }

    @Test
    fun `retry works when Ready is absent, recreates player on decoder error, and double tap is single-flight`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        // 1. Resolve fails (no ClipState.Ready!) -> ERROR phase with Retry enabled
        val retryGate = CompletableDeferred<ClipState?>()
        var callCount = 0
        resolver.resolveHandler = { id ->
            callCount++
            if (callCount == 1) null else retryGate.await()
        }
        session.setTrack("t_miss")
        session.dispatch(MediaIntent.Prepare("t_miss", "Miss", "Artist", 180_000L))
        assertEquals(ClipState.Idle, session.state.value.clipState)
        assertTrue(session.state.value.clipResolveFailed)
        assertEquals(ClipDisplayPhase.ERROR, session.state.value.displayPhase)
        assertTrue(session.state.value.canRetryClip)

        // 2. Double-tap Retry -> single-flight (only ONE new resolve call!)
        session.dispatch(MediaIntent.RetryClip)
        session.dispatch(MediaIntent.RetryClip)
        assertEquals(2, resolver.resolveCalls.size)
        assertEquals(ClipDisplayPhase.RECOVERING, session.state.value.displayPhase)

        retryGate.complete(readyClip("t_miss", videoUrl = "https://youtube.com/watch?v=vmiss"))
        assertTrue(session.state.value.clipState is ClipState.Ready)
        assertTrue(session.state.value.clipOn)
        assertFalse(session.state.value.clipResolveFailed)

        // 3. Decoder error triggers recreatePlayer()
        val recreatesBefore = playback.recreatePlayerCount
        val b = session.currentBinding()
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                trackId = "t_miss",
                videoUrl = "https://youtube.com/watch?v=vmiss",
                attemptGen = b.clipAttemptGen,
                quality = b.quality,
                transitionGen = b.transitionGen,
                errorKind = ClipErrorKind.DECODER,
                reason = "Decoder init failed",
            )
        )
        assertEquals(recreatesBefore + 1, playback.recreatePlayerCount)
    }

    @Test
    fun `switching to Audio cancels in-flight clip resolve so late response never flips back to Clip`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        val gate = CompletableDeferred<ClipState?>()
        resolver.resolveHandler = { gate.await() }

        session.setTrack("t_cancel")
        session.dispatch(MediaIntent.Prepare("t_cancel", "Cancel", "Artist", 180_000L))
        assertEquals(ClipDisplayPhase.FETCHING, session.state.value.displayPhase)

        // User switches to Audio while clip search is in-flight
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        assertEquals(PreferredMediaMode.AUDIO, session.state.value.preferredMode)
        assertEquals(ClipDisplayPhase.AUDIO, session.state.value.displayPhase)
        assertFalse(session.state.value.clipOn)

        // Late Ready response arrives -> MUST NOT flip back to Clip
        gate.complete(readyClip("t_cancel", videoUrl = "https://youtube.com/watch?v=vcancel"))
        assertEquals(PreferredMediaMode.AUDIO, session.state.value.preferredMode)
        assertFalse(session.state.value.clipOn)
        assertFalse(session.state.value.effectiveIsClip)
        assertEquals(ClipDisplayPhase.AUDIO, session.state.value.displayPhase)
    }

    @Test
    fun `shouldKeepClipScreenOn is strictly true only for visible active portrait or fullscreen clip`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))

        // Active visible portrait clip -> true
        assertTrue(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))
        // Mini-player (playerOpen = false) -> false
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = false))
        // Lyrics / Queue open in portrait -> false
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true, lyricsOpen = true))
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true, queueOpen = true))

        // Fullscreen clip -> true
        session.dispatch(MediaIntent.SetFullscreen(true))
        assertTrue(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))

        // Paused -> false
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))
        assertEquals(ClipDisplayPhase.PAUSED, session.state.value.displayPhase)

        // Background -> false
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
        session.dispatch(MediaIntent.OnBackground)
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))

        // Timeout / Error -> false
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.SetFullscreen(false))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1", b.clipAttemptGen, b.quality, b.transitionGen))
        val b2 = session.currentBinding()
        session.dispatch(MediaIntent.VideoPlaybackError("t1", "https://youtube.com/watch?v=v1", b2.clipAttemptGen, b2.quality, b2.transitionGen))
        assertEquals(ClipDisplayPhase.ERROR, session.state.value.displayPhase)
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))

        // Audio mode -> false
        session.dispatch(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
        assertEquals(ClipDisplayPhase.AUDIO, session.state.value.displayPhase)
        assertFalse(com.music.spotui.ui.components.shouldKeepClipScreenOn(session.state.value, playerOpen = true))
    }

    @Test
    fun `BUG-1 audio hold registered via AudioHoldRequested is released on detach, pause, and unavailable`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setTrack("t1")
        // Hold requested before clip resolves -> barrier arms
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)

        // Detaching last player screen releases hold immediately
        session.dispatch(MediaIntent.DetachPlayerScreen)
        assertEquals(false, playback.audioHolds.lastOrNull())
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)

        // Re-attach + hold + user pause releases hold without flipping playing to true
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        val holdsAtPause = playback.audioHolds.toList()
        session.dispatch(MediaIntent.PlayIntentChanged("t1", playIntent = false))
        assertEquals(holdsAtPause, playback.audioHolds)
        assertFalse(session.state.value.playIntent)

        // Unavailable clip releases hold immediately even if LocalPlayer requested hold
        session.dispatch(MediaIntent.PlayIntentChanged("t1", playIntent = true))
        resolver.recent["t2"] = ClipState.Unavailable
        session.setTrack("t2")
        session.dispatch(MediaIntent.Prepare("t2", "T2", "A2", 180_000L))
        val holdsBefore = playback.audioHolds.size
        session.dispatch(MediaIntent.AudioHoldRequested("t2"))
        assertTrue(playback.audioHolds.size > holdsBefore)
        assertEquals(false, playback.audioHolds.lastOrNull())
    }

    @Test
    fun `BUG-3 real SurfaceFrameUpdated after first frame clears stall deadline while READY alone does not`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, setElapsed, _, _, _ ->
        val url = "https://youtube.com/watch?v=v1"
        resolver.recent["t1"] = readyClip("t1", videoUrl = url)
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 7L, available = true))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, "t1", url, b.quality, b.transitionGen, 7L))

        // Enter buffering -> spinner at 500ms -> 9500ms deadline
        setElapsed(1_000L)
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", url, b.quality, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 7L))
        setElapsed(1_500L)
        delays.trigger(500L)
        val original = delays.activeWaiters.first { it.ms == 9_500L }

        // STATE_READY without frame heartbeat keeps original deadline alive
        setElapsed(4_000L)
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", url, b.quality, buffering = false, positionAdvancing = true, transitionGen = b.transitionGen, surfaceGen = 7L))
        assertTrue(delays.activeWaiters.any { it === original })
        assertTrue(session.state.value.clipStalled)

        // Real new frame heartbeat clears stall & deadline cleanly
        setElapsed(4_500L)
        session.dispatch(MediaIntent.SurfaceFrameUpdated(b.clipAttemptGen, "t1", url, b.quality, surfaceGen = 7L, transitionGen = b.transitionGen, atMs = 4_500L))
        assertFalse(session.state.value.clipStalled)
        assertFalse(session.state.value.clipLoadingIndicator)
        assertFalse(delays.activeWaiters.any { it === original })
    }

    @Test
    fun `BUG-4 WAITING_SURFACE on visible screen with playing audio times out at 10s`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, setElapsed, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setTrack("t1")
        setElapsed(1_000L)
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))

        assertEquals(ClipDisplayPhase.WAITING_SURFACE, session.state.value.displayPhase)
        assertTrue("WAITING_SURFACE must schedule 500ms spinner timer", delays.hasWaiter(500L))
        setElapsed(1_500L)
        delays.trigger(500L)
        assertTrue(session.state.value.clipLoadingIndicator)
        assertTrue("WAITING_SURFACE must schedule remaining 9500ms deadline", delays.hasWaiter(9_500L))
        setElapsed(11_000L)
        delays.trigger(9_500L)
        assertTrue(session.state.value.clipTimeoutPrompt)
        assertEquals(ClipDisplayPhase.ERROR, session.state.value.displayPhase)
        assertEquals(ClipErrorKind.TIMEOUT, session.state.value.clipErrorKind)
    }

    @Test
    fun `BUG-7 fullscreen poster and Retry card visibility match portrait before and after first frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, setElapsed, _, _, _ ->
        val url = "https://youtube.com/watch?v=v1"
        resolver.recent["t1"] = readyClip("t1", videoUrl = url)
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 3L, available = true))
        session.dispatch(MediaIntent.SetFullscreen(true))

        // Before first frame -> poster shown
        assertTrue(
            com.music.spotui.ui.components.shouldShowFullscreenClipPoster(
                session.state.value, showVideo = true, firstFrameRendered = false
            )
        )

        // Confirmed frame playing -> poster hidden, no status card
        val b = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, "t1", url, b.quality, b.transitionGen, 3L))
        assertFalse(
            com.music.spotui.ui.components.shouldShowFullscreenClipPoster(
                session.state.value, showVideo = true, firstFrameRendered = true
            )
        )
        assertFalse(com.music.spotui.ui.components.shouldShowClipStatusCard(session.state.value))

        // Timeout after first frame -> Retry/Audio status card shown in fullscreen
        setElapsed(1_000L)
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "t1", url, b.quality, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 3L))
        setElapsed(1_500L)
        delays.trigger(500L)
        setElapsed(11_000L)
        delays.trigger(9_500L)
        assertTrue(com.music.spotui.ui.components.shouldShowClipStatusCard(session.state.value))
    }

    @Test
    fun `BUG-10 VideoMetricsChanged rejects stale track, attempt, quality, transition, and surface bindings`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        resolver.recent["t1"] = readyClip("t1", videoUrl = "https://youtube.com/watch?v=v1")
        session.setTrack("t1")
        session.dispatch(MediaIntent.Prepare("t1", "T1", "A1", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 5L, available = true))
        val b = session.currentBinding()

        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 360, availableHeights = listOf(360), trackId = "other", attemptGen = b.clipAttemptGen, quality = b.quality, transitionGen = b.transitionGen, surfaceGen = 5L))
        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 360, availableHeights = listOf(360), trackId = b.trackKey, attemptGen = b.clipAttemptGen + 1, quality = b.quality, transitionGen = b.transitionGen, surfaceGen = 5L))
        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 360, availableHeights = listOf(360), trackId = b.trackKey, attemptGen = b.clipAttemptGen, quality = ClipQuality.P360, transitionGen = b.transitionGen, surfaceGen = 5L))
        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 360, availableHeights = listOf(360), trackId = b.trackKey, attemptGen = b.clipAttemptGen, quality = b.quality, transitionGen = b.transitionGen + 1, surfaceGen = 5L))
        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 360, availableHeights = listOf(360), trackId = b.trackKey, attemptGen = b.clipAttemptGen, quality = b.quality, transitionGen = b.transitionGen, surfaceGen = 99L))
        assertEquals(0, session.state.value.activeHeight)
        assertTrue(session.state.value.availableHeights.isEmpty())

        // Exact matching binding succeeds
        session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = 720, availableHeights = listOf(720, 480), trackId = b.trackKey, attemptGen = b.clipAttemptGen, quality = b.quality, transitionGen = b.transitionGen, surfaceGen = 5L))
        assertEquals(720, session.state.value.activeHeight)
        assertEquals(listOf(720, 480), session.state.value.availableHeights)
    }

    @Test
    fun `Logbook fault callback records anonymized clip timeout and decoder errors without IDs or URLs`() = runBlocking {
        val job = SupervisorJob()
        val resolver = FakeClipResolver()
        val playback = FakePlaybackPort()
        val delays = FakeDelay()
        val faults = mutableListOf<String>()
        var now = 1_000L
        val session = PlayerMediaSession(
            resolver = resolver,
            playback = playback,
            scope = CoroutineScope(Dispatchers.Unconfined + job),
            ioDispatcher = Dispatchers.Unconfined,
            elapsedMs = { now },
            delayFn = { delays.await(it) },
            onMarkFault = { faults += it },
            initialPreferredMode = PreferredMediaMode.CLIP,
        )
        val url = "https://youtube.com/watch?v=secretVid123"
        resolver.recent["secretTrack"] = readyClip("secretTrack", videoUrl = url)
        session.dispatch(MediaIntent.OnForeground)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.setTrack("secretTrack")
        session.dispatch(MediaIntent.Prepare("secretTrack", "Secret", "Artist", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))
        val b = session.currentBinding()

        // 10s timeout -> fault recorded without URL or trackId
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, "secretTrack", url, b.quality, buffering = true, positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 1L))
        now = 1_500L
        delays.trigger(500L)
        now = 11_000L
        delays.trigger(9_500L)
        assertTrue(faults.any { it.startsWith("clip_timeout_") })

        // Decoder error -> fault recorded without URL or trackId
        session.dispatch(MediaIntent.VideoPlaybackError("secretTrack", url, b.clipAttemptGen, b.quality, b.transitionGen, 1L, errorKind = ClipErrorKind.DECODER))
        assertTrue("clip_decoder_error" in faults)
        assertTrue(faults.none { "secretTrack" in it || "secretVid123" in it || "http" in it })
        job.cancel()
    }

    @Test
    fun `barrierId survives clipAttemptGen bump and re-entrant AudioHoldRequested is idempotent`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        val url = "https://youtube.com/watch?v=v_idemp"
        resolver.recent["t1"] = readyClip("t1", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t1")

        // First hold arms barrier
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.isEmpty())

        // Re-entrant hold request for same track must NOT disarm or release
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.isEmpty())

        // Prepare activates clip and bumps clipAttemptGen; barrier must remain WAITING
        val genBeforePrepare = session.state.value.clipAttemptGen
        session.dispatch(MediaIntent.Prepare("t1", "T1", "Artist", 180_000L))
        assertTrue(session.state.value.clipAttemptGen > genBeforePrepare)
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)

        // AudioReady with pre-bump attemptGen is still accepted for active WAITING barrier
        setElapsed(2_000L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t1", genBeforePrepare))
        assertTrue(delays.hasWaiter(4_000L))

        // Re-entrant hold request after AudioReady must keep the single 4s timeout alive
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(delays.hasWaiter(4_000L))

        // Trigger 4s timeout -> MUST release hold and show Retry prompt
        setElapsed(6_000L)
        delays.trigger(4_000L)
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(false, playback.audioHolds.lastOrNull())
        assertTrue(session.state.value.clipTimeoutPrompt)

        // Stray AudioHoldRequested after RELEASED must immediately release without re-holding
        val holdsBefore = playback.audioHolds.size
        session.dispatch(MediaIntent.AudioHoldRequested("t1"))
        assertTrue(playback.audioHolds.size > holdsBefore)
        assertEquals(false, playback.audioHolds.lastOrNull())
    }

    @Test
    fun `pending AudioHoldRequested for next track is adopted on UpdateTrackContext and released on Unavailable`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        resolver.recent["t_next"] = readyClip("t_next", videoUrl = "https://youtube.com/watch?v=v_next")
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_old")

        // Hold for t_next arrives while t_old is still active in session
        session.dispatch(MediaIntent.AudioHoldRequested("t_next"))
        assertTrue("Must not release hold for future track", playback.audioHolds.isEmpty())

        // Transition via UpdateTrackContext adopts pending hold cleanly
        session.setTrack("t_next")
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        session.dispatch(MediaIntent.Prepare("t_next", "Next", "Artist", 180_000L))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        setElapsed(2_000L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_next", session.state.value.clipAttemptGen))
        assertTrue(delays.hasWaiter(4_000L))

        // Synchronized success: video arrives -> releases together and cancels timeout
        val b = session.currentBinding()
        session.dispatch(
            MediaIntent.VideoReadyForBarrier("t_next", b.clipAttemptGen, "https://youtube.com/watch?v=v_next", b.quality, b.transitionGen, b.surfaceGen)
        )
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertEquals(false, playback.audioHolds.lastOrNull())
        assertFalse(delays.hasWaiter(4_000L))

        // Pending hold for an Unavailable track releases immediately once track resolves
        resolver.recent["t_unavail"] = ClipState.Unavailable
        session.dispatch(MediaIntent.AudioHoldRequested("t_unavail"))
        val holdsBefore = playback.audioHolds.size
        session.setTrack("t_unavail")
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        session.dispatch(MediaIntent.Prepare("t_unavail", "Unavail", "Artist", 180_000L))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertTrue(playback.audioHolds.size > holdsBefore)
        assertEquals(false, playback.audioHolds.lastOrNull())
    }

    @Test
    fun `explicit pause during barrier releases hold and late frame never re-arms or auto-plays`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val url = "https://youtube.com/watch?v=v_pause"
        resolver.recent["t_p"] = readyClip("t_p", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_p")
        session.dispatch(MediaIntent.AudioHoldRequested("t_p"))
        session.dispatch(MediaIntent.Prepare("t_p", "P", "Artist", 180_000L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_p", b.clipAttemptGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(delays.hasWaiter(4_000L))

        val holdsBeforePause = playback.audioHolds.toList()
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        session.dispatch(MediaIntent.PlayIntentChanged("t_p", false))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertEquals(holdsBeforePause, playback.audioHolds)
        assertFalse(delays.hasWaiter(4_000L))
        assertFalse(session.state.value.playing)

        // Late VideoReadyForBarrier while paused MUST NOT re-arm or start playback
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_p", b.clipAttemptGen, url, b.quality, b.transitionGen, b.surfaceGen))
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertEquals(0, playback.barrierReleases.size)
        assertFalse(session.state.value.playing)
    }

    @Test
    fun `quality switch during barrier keeps 4s timeout and releases audio if new quality stalls`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, setElapsed, _, _, _ ->
        val url = "https://youtube.com/watch?v=v_qual"
        resolver.recent["t_q"] = readyClip("t_q", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_q")
        session.dispatch(MediaIntent.AudioHoldRequested("t_q"))
        session.dispatch(MediaIntent.Prepare("t_q", "Q", "Artist", 180_000L))
        setElapsed(1_000L)
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_q", session.state.value.clipAttemptGen))
        assertTrue(delays.hasWaiter(4_000L))

        // Switch quality mid-barrier -> clipAttemptGen changes, 4s barrier timeout survives
        val genBefore = session.state.value.clipAttemptGen
        session.dispatch(MediaIntent.SelectQuality(ClipQuality.P720))
        assertTrue(session.state.value.clipAttemptGen > genBefore)
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(delays.hasWaiter(4_000L))

        setElapsed(5_000L)
        delays.trigger(4_000L)
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(false, playback.audioHolds.lastOrNull())
        assertTrue(session.state.value.clipTimeoutPrompt)
    }

    @Test
    fun `A to B switch adopts B hold and late frame A never restarts audio or rolls back position`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, seekedSongs ->
        val urlA = "https://youtube.com/watch?v=va"
        val urlB = "https://youtube.com/watch?v=vb"
        resolver.recent["t_a"] = readyClip("t_a", videoUrl = urlA)
        resolver.recent["t_b"] = readyClip("t_b", videoUrl = urlB)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_a")
        session.dispatch(MediaIntent.AudioHoldRequested("t_a"))
        session.dispatch(MediaIntent.Prepare("t_a", "A", "Artist", 180_000L))
        val bA = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_a", bA.clipAttemptGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)

        // Switch A -> B with pending hold for B
        session.dispatch(MediaIntent.AudioHoldRequested("t_b"))
        session.setTrack("t_b")
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        session.dispatch(MediaIntent.Prepare("t_b", "B", "Artist", 180_000L))
        val bB = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_b", bB.clipAttemptGen))
        assertTrue(delays.hasWaiter(4_000L))

        // Late frame A arrives -> completely ignored
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_a", bA.clipAttemptGen, urlA, bA.quality, bA.transitionGen, bA.surfaceGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertEquals(0, playback.barrierReleases.size)
        assertTrue(seekedSongs.isEmpty())

        // Frame B arrives -> synchronized start for B
        session.dispatch(MediaIntent.VideoReadyForBarrier("t_b", bB.clipAttemptGen, urlB, bB.quality, bB.transitionGen, bB.surfaceGen))
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertEquals("t_b", playback.barrierReleases.single().first)
    }

    @Test
    fun `SetAudioStarving suppresses and cancels non-essential next-track clip prefetch`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        val gate = CompletableDeferred<ClipState?>()
        resolver.resolveHandler = { id ->
            if (id == "next_inflight") gate.await() else readyClip(id)
        }
        session.setTrack("current")
        session.dispatch(MediaIntent.Prefetch("next_inflight", "Next", "Artist", 180_000L))
        assertEquals(listOf("next_inflight"), resolver.resolveCalls)

        // Audio starving cancels in-flight next-track prefetch and suppresses new ones
        session.dispatch(MediaIntent.SetAudioStarving(true))
        session.dispatch(MediaIntent.Prefetch("next_blocked", "Blocked", "Artist", 180_000L))
        assertEquals(listOf("next_inflight"), resolver.resolveCalls)

        // Recovery allows prefetch again
        session.dispatch(MediaIntent.SetAudioStarving(false))
        session.dispatch(MediaIntent.Prefetch("next_allowed", "Allowed", "Artist", 180_000L))
        assertEquals(listOf("next_inflight", "next_allowed"), resolver.resolveCalls)
        gate.complete(readyClip("next_inflight"))
    }

    @Test
    fun `VideoPlaybackError during active barrier immediately releases audio hold`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val url = "https://youtube.com/watch?v=v_err"
        resolver.recent["t_err"] = readyClip("t_err", videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SetSurfaces(1))
        session.setTrack("t_err")
        session.dispatch(MediaIntent.AudioHoldRequested("t_err"))
        session.dispatch(MediaIntent.Prepare("t_err", "Err", "Artist", 180_000L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier("t_err", b.clipAttemptGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(delays.hasWaiter(4_000L))

        // First video error during WAITING barrier immediately releases audio hold
        session.dispatch(
            MediaIntent.VideoPlaybackError("t_err", url, b.clipAttemptGen, b.quality, b.transitionGen, b.surfaceGen, errorKind = ClipErrorKind.PLAYBACK)
        )
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertEquals(false, playback.audioHolds.lastOrNull())
        assertFalse(delays.hasWaiter(4_000L))
    }

    @Test fun previousFrameDoesNotConfirmNewQuality() = changeBeforeAudioReady(changeSurface = false)
    @Test fun previousFrameDoesNotConfirmNewSurface() = changeBeforeAudioReady(changeSurface = true)

    @Test
    fun `ytmSync mid-track video buffering holds audio in sync and resumes together when video recovers`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_seek"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L, true))
        val old = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, old.clipAttemptGen))
        session.dispatch(MediaIntent.FirstFrameRendered(old.clipAttemptGen, track, url, old.quality, old.transitionGen, 1L))
        assertFalse(playback.audioHolds.last())
        fun state(buffering: Boolean) = MediaIntent.ClipPlaybackStateChanged(
            old.clipAttemptGen, track, url, old.quality, buffering = buffering,
            positionAdvancing = false, transitionGen = old.transitionGen, surfaceGen = 1L
        )
        session.dispatch(state(true))
        assertTrue("Mid-track video buffering must hold audio in sync", playback.audioHolds.last())
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(session.state.value.clipLoadingIndicator)
        // Simulate LocalPlayer.setClipStartHold(true) setting playing=false while playIntent stays true.
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertTrue(session.state.value.clipLoadingIndicator)
        session.dispatch(state(false))
        assertFalse("Video recovery must release audio hold", playback.audioHolds.last())
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
    }

    @Test
    fun `ytmSync mid-track rebuffer hold escapes on detach, clip off, manual pause, and 2x stall timeout`() {
        // 1) DetachPlayerScreen
        withSession(initialPreferredMode = PreferredMediaMode.CLIP) { session, resolver, playback, _, _, _, _, _ ->
            val track = "ytm:esc1"
            val url = "https://youtube.com/watch?v=ytm_esc1"
            resolver.recent[track] = readyClip(track, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.setRealYtmTrack(track)
            session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
            session.dispatch(MediaIntent.SurfaceAttached(1L, true))
            val b = session.currentBinding()
            session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
            session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))
            session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, track, url, b.quality, true, false, b.transitionGen, 1L))
            assertTrue(playback.audioHolds.last())
            session.dispatch(MediaIntent.DetachPlayerScreen)
            assertFalse(playback.audioHolds.last())
        }
        // 2) SetClipOn(false)
        withSession(initialPreferredMode = PreferredMediaMode.CLIP) { session, resolver, playback, _, _, _, _, _ ->
            val track = "ytm:esc2"
            val url = "https://youtube.com/watch?v=ytm_esc2"
            resolver.recent[track] = readyClip(track, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.setRealYtmTrack(track)
            session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
            session.dispatch(MediaIntent.SurfaceAttached(1L, true))
            val b = session.currentBinding()
            session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
            session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))
            session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, track, url, b.quality, true, false, b.transitionGen, 1L))
            assertTrue(playback.audioHolds.last())
            session.dispatch(MediaIntent.SetClipOn(false))
            assertFalse(playback.audioHolds.last())
        }
        // 3) Manual Pause (PlayIntentChanged(false)) disarms without requesting play
        withSession(initialPreferredMode = PreferredMediaMode.CLIP) { session, resolver, playback, _, _, _, _, _ ->
            val track = "ytm:esc3"
            val url = "https://youtube.com/watch?v=ytm_esc3"
            resolver.recent[track] = readyClip(track, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.setRealYtmTrack(track)
            session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
            session.dispatch(MediaIntent.SurfaceAttached(1L, true))
            val b = session.currentBinding()
            session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
            session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))
            session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, track, url, b.quality, true, false, b.transitionGen, 1L))
            assertTrue(playback.audioHolds.last())
            val holdsBefore = playback.audioHolds.size
            session.dispatch(MediaIntent.PlayIntentChanged(track, false))
            assertEquals("Manual pause must not call setAudioStartHold(false)", holdsBefore, playback.audioHolds.size)
            assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        }
        // 4) 2x stallTimeoutMs -> paired_wait_timeout, clipFailed=true, audio released
        withSession(initialPreferredMode = PreferredMediaMode.CLIP) { session, resolver, playback, delays, setElapsed, _, _, _ ->
            val track = "ytm:esc4"
            val url = "https://youtube.com/watch?v=ytm_esc4"
            resolver.recent[track] = readyClip(track, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.setRealYtmTrack(track)
            session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
            session.dispatch(MediaIntent.SurfaceAttached(1L, true))
            val b = session.currentBinding()
            session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
            session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))
            session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, track, url, b.quality, true, false, b.transitionGen, 1L))
            assertTrue(playback.audioHolds.last())
            session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
            // First 10s deadline keeps waiting for slow recovery.
            setElapsed(1_500L)
            delays.trigger(500L)
            setElapsed(11_000L)
            delays.trigger(9_500L)
            assertFalse(session.state.value.clipFailed)
            // Second 10s deadline fails clip and releases audio hold.
            setElapsed(11_500L)
            delays.trigger(500L)
            setElapsed(21_000L)
            delays.trigger(9_500L)
            assertTrue(session.state.value.clipFailed)
            assertFalse(playback.audioHolds.last())
        }
    }

    private fun PlayerMediaSession.setRealYtmTrack(trackKey: String = "ytm:actual") {
        dispatch(
            MediaIntent.UpdateTrackContext(
                trackKey = trackKey,
                activeMediaTrackKey = trackKey,
                displayedTrackId = trackKey,
                actualTrackId = trackKey,
                isYtm = true,
                title = "Title $trackKey",
                artist = "Artist $trackKey",
                durationMs = 180_000L,
                canvasUrl = null,
                canvasFirstFrameShown = false,
                allowCanvas = true,
                canvasLoading = false,
            )
        )
    }

    @Test
    fun `ytmSync cached audio already playing when sheet opens is never paused by video buffering`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_cached"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.ClipPlaybackStateChanged(b.clipAttemptGen, track, url,
            b.quality, true, false, b.transitionGen, 1L))
        assertTrue("Already-playing audio must not be held on buffering", playback.audioHolds.none { it })
    }

    @Test
    fun `ytmSync second refused video stops instead of releasing audio or warming failed URL`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_refused"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, session.currentBinding().clipAttemptGen))
        repeat(2) {
            val b = session.currentBinding()
            session.dispatch(MediaIntent.VideoPlaybackError(track, url, b.clipAttemptGen, b.quality,
                b.transitionGen, 1L, ClipErrorKind.STREAM_EXPIRED))
        }
        assertFalse(session.state.value.playIntent)
        assertTrue(session.state.value.clipFailed)
        assertEquals(listOf(true), playback.audioHolds)
        session.dispatch(MediaIntent.DetachPlayerScreen)
        assertEquals(listOf(true), playback.audioHolds)
    }

    @Test
    fun `ytmSync two transport failures keep the same song paused and only a fresh frame restarts it`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_net"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, session.currentBinding().clipAttemptGen))
        repeat(2) {
            val b = session.currentBinding()
            session.dispatch(MediaIntent.VideoPlaybackError(track, url, b.clipAttemptGen, b.quality,
                b.transitionGen, 1L, ClipErrorKind.NETWORK))
            assertTrue(playback.audioHolds.last())
            assertFalse(session.state.value.canRetryClip)
        }
        delays.trigger(3_000L)
        val fresh = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(fresh.clipAttemptGen, track, url, fresh.quality, fresh.transitionGen, 1L))
        assertEquals(listOf(true, false), playback.audioHolds)
    }

    @Test
    fun `ytmSync first STREAM_EXPIRED keeps audio held across automatic retry and releases once on new frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_expired"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title $track", "Artist $track", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 1L, available = true))
        val original = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, original.clipAttemptGen))
        assertEquals(true, playback.audioHolds.last())
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                track, url, original.clipAttemptGen, original.quality,
                original.transitionGen, original.surfaceGen,
                errorKind = ClipErrorKind.STREAM_EXPIRED,
            )
        )
        assertEquals(true, playback.audioHolds.last())
        assertFalse(playback.audioHolds.any { !it })
        val retried = session.currentBinding()
        assertNotEquals(original.clipAttemptGen, retried.clipAttemptGen)
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                retried.clipAttemptGen, track, url, retried.quality,
                retried.transitionGen, surfaceGen = 1L,
            )
        )
        assertEquals(false, playback.audioHolds.last())
        assertEquals(1, playback.audioHolds.count { !it })
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                retried.clipAttemptGen, track, url, retried.quality,
                retried.transitionGen, surfaceGen = 1L,
            )
        )
        assertEquals(1, playback.audioHolds.count { !it })
    }

    @Test
    fun `ytmSync slow video releases audio at 4s ceiling and buffering never re-holds audio`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track = "ytm:actual"
        val url = "https://youtube.com/watch?v=ytm_timeout"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "Title", "Artist", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
        assertTrue(playback.audioHolds.last())
        delays.trigger(4_000L)
        assertFalse("Paired clip must release audio at 4s barrier ceiling", playback.audioHolds.last())
        assertTrue(session.state.value.clipTimeoutPrompt)
        fun state(buffering: Boolean) = MediaIntent.ClipPlaybackStateChanged(
            b.clipAttemptGen, track, url, b.quality, buffering = buffering,
            positionAdvancing = false, transitionGen = b.transitionGen, surfaceGen = 1L
        )
        // Before any first frame is confirmed (while clipTimeoutPrompt is active), buffering must NOT re-hold audio.
        session.dispatch(state(true))
        assertFalse("Pre-first-frame buffering after 4s timeout must not re-hold audio", playback.audioHolds.last())
        // Once a frame confirms video playback, mid-track buffering holds audio until recovery or backgrounding.
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))
        assertFalse(playback.audioHolds.last())
        session.dispatch(state(true))
        assertTrue("Confirmed video buffering mid-track must hold audio", playback.audioHolds.last())
        session.dispatch(MediaIntent.OnBackground)
        assertFalse(playback.audioHolds.last())
    }

    /**
     * r13 (AIZO release phone): the paused first frame at 0:00 is already confirmed on the active
     * surface with no active barrier. Pressing Play re-prepares LocalPlayer; its AudioReady at
     * position 0 must release immediately instead of arming a barrier that forgets the shown
     * frame and holds audio for the full timeout while no second frame is ever sent.
     */
    @Test
    fun `audio ready after pause with confirmed zero frame releases at once without new barrier or hold`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val t = "t_r13"
        val url = "https://youtube.com/watch?v=v_r13"
        resolver.recent[t] = readyClip(t, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 91L, available = true))
        session.setTrack(t)
        session.dispatch(MediaIntent.Prepare(t, "R13", "Artist", 180_000L))
        val b = session.currentBinding()
        assertEquals(91L, b.surfaceGen)
        assertTrue(session.state.value.clipOn)

        // Paused preview at 0:00 confirms the frame while no barrier exists (no playback start yet).
        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        session.dispatch(MediaIntent.PlayIntentChanged(t, false))
        session.dispatch(
            MediaIntent.FirstFrameRendered(b.clipAttemptGen, t, url, b.quality, b.transitionGen, 91L)
        )
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        assertEquals(StartBarrierState.INACTIVE, session.state.value.startBarrierState)
        assertEquals(0, playback.barrierReleases.size)

        // Play again from IDLE: LocalPlayer re-prepares and reports AudioReady at position 0.
        session.dispatch(MediaIntent.PlayIntentChanged(t, true))
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
        session.dispatch(MediaIntent.AudioReadyForBarrier(t, b.clipAttemptGen))

        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertTrue("Audio must never be held onto a frame that is already shown", playback.audioHolds.isEmpty())
        assertTrue("An already-shown frame needs no extra video prepare", playback.barrierPrepares.isEmpty())
        assertFalse("The 4 s barrier timeout must not start", delays.hasWaiter(4_000L))
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        assertTrue(session.state.value.audioAudiblyStartedForTrack)

        // Late duplicate frame or repeated AudioReady must never release twice.
        session.dispatch(MediaIntent.VideoReadyForBarrier(t, b.clipAttemptGen, url, b.quality, b.transitionGen, 91L))
        session.dispatch(MediaIntent.AudioReadyForBarrier(t, b.clipAttemptGen))
        assertEquals(1, playback.barrierReleases.size)
        assertTrue(playback.audioHolds.isEmpty())
    }

    /**
     * A confirmed frame is only a barrier peer for its exact surface/quality identity. After a
     * paused first frame is invalidated by a replaced surface (or a quality switch), AudioReady
     * must still arm the barrier and hold audio until a fresh frame on the same attempt arrives.
     */
    @Test
    fun `audio ready never releases a confirmed frame from a replaced surface or quality`() {
        for (change in listOf("surface", "quality")) withSession(
            initialPreferredMode = PreferredMediaMode.CLIP
        ) { session, resolver, playback, delays, _, _, _, _ ->
            val t = "t_r13_$change"
            val url = "https://youtube.com/watch?v=v_r13_$change"
            resolver.recent[t] = readyClip(t, videoUrl = url)
            session.dispatch(MediaIntent.AttachPlayerScreen)
            session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 91L, available = true))
            session.setTrack(t)
            session.dispatch(MediaIntent.Prepare(t, "R13", "Artist", 180_000L))
            val b = session.currentBinding()

            session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
            session.dispatch(MediaIntent.PlayIntentChanged(t, false))
            session.dispatch(
                MediaIntent.FirstFrameRendered(b.clipAttemptGen, t, url, b.quality, b.transitionGen, 91L)
            )
            assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)

            if (change == "surface") {
                session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 92L, available = true))
            } else {
                session.dispatch(MediaIntent.SelectQuality(ClipQuality.P720))
            }
            assertFalse("Old frame must not survive the $change change", session.state.value.isFrameConfirmedForCurrentSurface)

            session.dispatch(MediaIntent.PlayIntentChanged(t, true))
            session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
            val fresh = session.currentBinding()
            session.dispatch(MediaIntent.AudioReadyForBarrier(t, fresh.clipAttemptGen))
            assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
            assertEquals(0, playback.barrierReleases.size)
            assertTrue("Audio must stay held with no frame on the active identity", playback.audioHolds.last())
            assertTrue(delays.hasWaiter(4_000L))

            // A frame on the correct new identity is a valid peer and releases exactly once.
            session.dispatch(
                MediaIntent.FirstFrameRendered(
                    fresh.clipAttemptGen, t, url, fresh.quality, fresh.transitionGen, fresh.surfaceGen,
                )
            )
            assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
            assertEquals(1, playback.barrierReleases.size)
            assertFalse(playback.audioHolds.last())
            assertFalse(delays.hasWaiter(4_000L))
        }
    }

    /**
     * When the tagged player reports buffering, the old surface frame cannot release the barrier:
     * audio stays held until a fresh frame on the same attempt/surface arrives (or the timeout).
     */
    @Test
    fun `audio ready with confirmed frame while buffering still waits for a fresh same attempt frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val t = "t_r13_buf"
        val url = "https://youtube.com/watch?v=v_r13_buf"
        resolver.recent[t] = readyClip(t, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen = 91L, available = true))
        session.setTrack(t)
        session.dispatch(MediaIntent.Prepare(t, "R13Buf", "Artist", 180_000L))
        val b = session.currentBinding()

        session.dispatch(MediaIntent.UpdateEnvironment(playing = false))
        session.dispatch(MediaIntent.PlayIntentChanged(t, false))
        session.dispatch(
            MediaIntent.FirstFrameRendered(b.clipAttemptGen, t, url, b.quality, b.transitionGen, 91L)
        )
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)

        session.dispatch(MediaIntent.PlayIntentChanged(t, true))
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true))
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b.clipAttemptGen, t, url, b.quality, buffering = true, positionAdvancing = false,
                transitionGen = b.transitionGen, surfaceGen = 91L,
            )
        )
        assertTrue(session.state.value.clipBuffering)

        session.dispatch(MediaIntent.AudioReadyForBarrier(t, b.clipAttemptGen))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertEquals(0, playback.barrierReleases.size)
        assertTrue(playback.audioHolds.last())
        assertTrue(delays.hasWaiter(4_000L))

        // A frame bound to a stale surface must never release, even on the same attempt.
        session.dispatch(MediaIntent.VideoReadyForBarrier(t, b.clipAttemptGen, url, b.quality, b.transitionGen, 90L))
        assertEquals(StartBarrierState.WAITING, session.state.value.startBarrierState)
        assertEquals(0, playback.barrierReleases.size)

        // A fresh frame on the same attempt and active surface releases exactly once.
        session.dispatch(MediaIntent.VideoReadyForBarrier(t, b.clipAttemptGen, url, b.quality, b.transitionGen, 91L))
        assertEquals(StartBarrierState.RELEASED, session.state.value.startBarrierState)
        assertEquals(1, playback.barrierReleases.size)
        assertFalse(playback.audioHolds.last())
        assertFalse(delays.hasWaiter(4_000L))
    }

    private fun changeBeforeAudioReady(changeSurface: Boolean) = withSession(PreferredMediaMode.CLIP) {
            session, resolver, playback, delays, _, _, _, _ ->
        val id = "ytm:aaaaaaaaaaa"
        val url = "https://youtube.com/watch?v=aaaaaaaaaaa"
        fun frame() {
            val b = session.currentBinding()
            session.dispatch(MediaIntent.VideoReadyForBarrier(
                id, b.clipAttemptGen, url, b.quality, b.transitionGen, b.surfaceGen,
            ))
            session.dispatch(MediaIntent.FirstFrameRendered(
                attemptGen = b.clipAttemptGen, trackId = id, videoUrl = url,
                quality = b.quality, transitionGen = b.transitionGen, surfaceGen = b.surfaceGen,
            ))
        }

        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(7L, true))
        session.setTrack(id)
        resolver.recent[id] = readyClip(id, videoUrl = url)
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = true))
        session.dispatch(MediaIntent.PlayIntentChanged(id, true))
        session.dispatch(MediaIntent.AudioHoldRequested(id, session.state.value.clipAttemptGen))
        session.dispatch(MediaIntent.Prepare(id, "Title", "Artist", 180_000L))
        frame()
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)
        if (changeSurface) {
            session.dispatch(MediaIntent.SurfaceAttached(8L, true))
            session.dispatch(MediaIntent.SurfaceDetached(7L))
        } else {
            session.dispatch(MediaIntent.SelectQuality(ClipQuality.P720))
        }
        session.dispatch(MediaIntent.UpdateEnvironment(playing = true, audioBuffering = false))
        session.dispatch(MediaIntent.AudioReadyForBarrier(id, session.currentBinding().clipAttemptGen))
        assertFalse(session.state.value.isFrameConfirmedForCurrentSurface)
        assertTrue(playback.barrierReleases.isEmpty())
        assertTrue(delays.hasWaiter(4_000L))
        frame()
        assertEquals(1, playback.barrierReleases.size)
    }

    @Test
    fun `ytmSync cached audio playing when sheet opens is NOT paused before async formats arrive`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:aizo14"
        val url = "https://youtube.com/watch?v=aizo14"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        // Mini-player already started cached audio; PlayerScreen is not attached yet.
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "AIZO", "Artist", 180_000L))
        // User opens PlayerScreen while audio is already playing: audio must keep playing uninterrupted.
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = true))
        session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
        assertTrue("Already-playing audio must never be held on PlayerScreen attach", playback.audioHolds.none { it })
    }

    @Test
    fun `ytmSync same videoId at different queue index resets clip binding and frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        val track = "ytm:dupvid"
        val url = "https://youtube.com/watch?v=dupvid"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
        session.dispatch(MediaIntent.UpdateTrackContext(track, track, track, track, true, "T", "A", 180_000L, null, false, true, false, queueIndex = 0))
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        val first = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(first.clipAttemptGen, track, url, first.quality, first.transitionGen, 1L, positionMs = 0L))
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)

        session.dispatch(MediaIntent.UpdateTrackContext(track, track, track, track, true, "T", "A", 180_000L, null, false, true, false, queueIndex = 2))
        val second = session.currentBinding()
        assertNotEquals("Different queue slot must advance transitionGen", first.transitionGen, second.transitionGen)
        assertFalse("Frame from queue slot 0 must not persist on queue slot 2", session.state.value.isFrameConfirmedForCurrentSurface)
    }

    @Test
    fun `ytmSync seek invalidates confirmed frame and rejects stale position frame`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, _, _, _, _, _ ->
        val track = "ytm:seekpos"
        val url = "https://youtube.com/watch?v=seekpos"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L, positionMs = 1_000L))
        assertTrue(session.state.value.isFrameConfirmedForCurrentSurface)

        session.dispatch(MediaIntent.SeekClip(60_000L))
        assertFalse("Seek must invalidate previous frame confirmation", session.state.value.isFrameConfirmedForCurrentSurface)
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L, positionMs = 1_000L))
        assertFalse("Stale frame at old position must not confirm seek", session.state.value.isFrameConfirmedForCurrentSurface)
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L, positionMs = 60_000L))
        assertTrue("Fresh frame at seek target must confirm", session.state.value.isFrameConfirmedForCurrentSurface)
    }

    @Test
    fun `ytmSync transient surface detach while screen attached waits grace before stopping`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track = "ytm:rotate"
        val url = "https://youtube.com/watch?v=rotate"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        val stopsBefore = playback.stops.size
        session.dispatch(MediaIntent.SurfaceDetached(1L))
        assertEquals("Transient detach must not immediately stop ExoPlayer", stopsBefore, playback.stops.size)
        assertTrue("Transient detach must schedule grace wait", delays.hasWaiter(150L))
        session.dispatch(MediaIntent.SurfaceAttached(2L, available = true))
        assertEquals("Re-attached surface cancels transient stop", stopsBefore, playback.stops.size)
    }

    @Test
    fun `ytmSync sign in refusal stops pair deterministically before and after surface attaches`() {
        for (beforeScreen in listOf(true, false)) withSession(
            initialPreferredMode = PreferredMediaMode.CLIP
        ) { session, resolver, playback, _, _, _, _, _ ->
            val track = "ytm:signin_$beforeScreen"
            val url = "https://youtube.com/watch?v=signin_$beforeScreen"
            resolver.recent[track] = readyClip(track, videoUrl = url)
            session.setRealYtmTrack(track)
            if (!beforeScreen) {
                session.dispatch(MediaIntent.AttachPlayerScreen)
                session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = true))
                session.dispatch(MediaIntent.SurfaceAttached(1L, available = true))
            } else {
                session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = false))
            }
            session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
            val b = session.currentBinding()
            session.dispatch(
                MediaIntent.VideoPlaybackError(
                    trackId = track,
                    videoUrl = url,
                    attemptGen = b.clipAttemptGen,
                    quality = b.quality,
                    transitionGen = b.transitionGen,
                    surfaceGen = b.surfaceGen.takeIf { it > 0L },
                    errorKind = ClipErrorKind.SIGN_IN_REQUIRED,
                    reason = "YouTube просит подтвердить, что вы не робот",
                )
            )
            assertEquals(ClipErrorKind.SIGN_IN_REQUIRED, session.state.value.clipErrorKind)
            assertTrue("Clip must be marked failed with zero retries", session.state.value.clipFailed)
            assertFalse("Refusal must stop pair playIntent (beforeScreen=$beforeScreen)", session.state.value.playIntent)
            assertTrue("Refusal must stop pair playback (beforeScreen=$beforeScreen)", playback.audioHolds.contains(false).not() || !session.state.value.playing)
        }
    }

    @Test
    fun `ytmSync background non-clip probe refusal does not stop ordinary audio`() = withSession(
        initialPreferredMode = PreferredMediaMode.AUDIO
    ) { session, resolver, _, _, _, _, _, _ ->
        val track = "ytm:audio_only"
        val url = "https://youtube.com/watch?v=audio_only"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        val b = session.currentBinding()
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                trackId = track,
                videoUrl = url,
                attemptGen = b.clipAttemptGen,
                quality = b.quality,
                transitionGen = b.transitionGen,
                errorKind = ClipErrorKind.SIGN_IN_REQUIRED,
            )
        )
        assertTrue("Non-clip audio playback must keep playing on background probe refusal", session.state.value.playIntent)
        assertTrue("Non-clip audio playback must stay playing", session.state.value.playing)
    }

    @Test
    fun `ytmSync barrier releases audio at 4s ceiling even before pageSettled`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track = "ytm:unsettled"
        val url = "https://youtube.com/watch?v=unsettled"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.dispatch(MediaIntent.UpdateUiFlags(pageSettled = false))
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
        assertTrue(playback.audioHolds.lastOrNull() == true)
        assertTrue("4s barrier timeout must be armed for paired clip", delays.hasWaiter(4_000L))
        delays.trigger(4_000L)
        assertFalse("Paired clip must release audio after 4s ceiling", playback.audioHolds.lastOrNull() == true)
        assertTrue(session.state.value.clipTimeoutPrompt)
    }

    @Test
    fun `paired clip stuck in clipRetrying fails clip deterministically while audio keeps playing`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track = "ytm:stuck_retry"
        val url = "https://youtube.com/watch?v=stuck_retry"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
        // Trigger a playback error so clipRetrying becomes true (single retry budget consumed).
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                trackId = track,
                videoUrl = url,
                attemptGen = b.clipAttemptGen,
                quality = b.quality,
                transitionGen = b.transitionGen,
                surfaceGen = 1L,
                errorKind = ClipErrorKind.PLAYBACK,
            )
        )
        assertTrue(session.state.value.clipRetrying)
        assertFalse(session.state.value.clipFailed)

        // First wait window while clipRetrying keeps spinner and extends once.
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertFalse("First timeout while retrying extends wait window once", session.state.value.clipFailed)

        // Second wait window MUST terminate clip deterministically while keeping audio playing.
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertTrue("Second timeout while retrying must fail paired clip deterministically", session.state.value.clipFailed)
        assertFalse(session.state.value.clipRetrying)
        assertTrue("Audio playIntent must remain true when clip fails", session.state.value.playIntent)
        assertTrue("Audio playing must remain true when clip fails", session.state.value.playing)
        assertTrue("pauseFailedClip must not stop audio on timeout", playback.pausedFailedClips.isEmpty())
    }

    @Test
    fun `reselecting same quality does not reset pairedWaitTimeouts`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, _, delays, _, _, _, _ ->
        val track = "ytm:same_q"
        val url = "https://youtube.com/watch?v=same_q"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        val b = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track, b.clipAttemptGen))
        session.dispatch(MediaIntent.FirstFrameRendered(b.clipAttemptGen, track, url, b.quality, b.transitionGen, 1L))

        // First buffering stall consumes 1 wait timeout.
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b.clipAttemptGen, track, url, b.quality,
                buffering = true, positionAdvancing = false,
                transitionGen = b.transitionGen, surfaceGen = 1L,
            )
        )
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertFalse(session.state.value.clipFailed)

        // Re-selecting the SAME quality (just closing the menu) MUST NOT reset pairedWaitTimeouts.
        session.dispatch(MediaIntent.SelectQuality(b.quality))
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertTrue("Reselecting same quality must not reset pairedWaitTimeouts", session.state.value.clipFailed)
    }

    @Test
    fun `confirmed playback recovery resets pairedWaitTimeouts for a subsequent stall`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, delays, _, _, _, _ ->
        val track2 = "ytm:recovered"
        val url2 = "https://youtube.com/watch?v=recovered"
        resolver.recent[track2] = readyClip(track2, videoUrl = url2)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track2)
        session.dispatch(MediaIntent.Prepare(track2, "T2", "A", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        val b2 = session.currentBinding()
        session.dispatch(MediaIntent.AudioReadyForBarrier(track2, b2.clipAttemptGen))
        session.dispatch(MediaIntent.FirstFrameRendered(b2.clipAttemptGen, track2, url2, b2.quality, b2.transitionGen, 1L))
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b2.clipAttemptGen, track2, url2, b2.quality,
                buffering = true, positionAdvancing = false,
                transitionGen = b2.transitionGen, surfaceGen = 1L,
            )
        )
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertFalse(session.state.value.clipFailed)

        // Confirmed recovery via SurfaceFrameUpdated + ClipPlaybackStateChanged resets timeout counter.
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b2.clipAttemptGen, track2, url2, b2.quality,
                buffering = false, positionAdvancing = true,
                transitionGen = b2.transitionGen, surfaceGen = 1L,
            )
        )
        session.dispatch(
            MediaIntent.SurfaceFrameUpdated(
                b2.clipAttemptGen, track2, url2, b2.quality,
                transitionGen = b2.transitionGen, surfaceGen = 1L,
                positionMs = 500L, confirmFirstFrame = false,
            )
        )
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b2.clipAttemptGen, track2, url2, b2.quality,
                buffering = false, positionAdvancing = true,
                transitionGen = b2.transitionGen, surfaceGen = 1L,
            )
        )

        // A later stall gets a fresh grace window instead of immediately failing on timeout #1.
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                b2.clipAttemptGen, track2, url2, b2.quality,
                buffering = true, positionAdvancing = false,
                transitionGen = b2.transitionGen, surfaceGen = 1L,
            )
        )
        delays.trigger(500L)
        delays.trigger(9_500L)
        assertFalse("Confirmed recovery must reset pairedWaitTimeouts", session.state.value.clipFailed)
        assertTrue("Buffering after recovery must hold audio in sync", playback.audioHolds.last())
    }

    @Test
    fun `stale expectedSeekVideoMs cleared on retry so rendered first frame is never dropped`() = withSession(
        initialPreferredMode = PreferredMediaMode.CLIP
    ) { session, resolver, playback, _, _, _, _, _ ->
        val track = "ytm:seek_clear"
        val url = "https://youtube.com/watch?v=seek_clear"
        resolver.recent[track] = readyClip(track, videoUrl = url)
        session.dispatch(MediaIntent.AttachPlayerScreen)
        session.setRealYtmTrack(track)
        session.dispatch(MediaIntent.Prepare(track, "T", "A", 180_000L))
        session.dispatch(MediaIntent.SurfaceAttached(1L))
        session.dispatch(MediaIntent.SeekClip(60_000L))
        session.dispatch(MediaIntent.RetryClip)
        val fresh = session.currentBinding()
        session.dispatch(MediaIntent.FirstFrameRendered(fresh.clipAttemptGen, track, url, fresh.quality, fresh.transitionGen, 1L, positionMs = 0L))
        assertTrue("First frame after retry must not be dropped by stale seek target", session.state.value.firstFrameRendered)
        assertFalse(playback.audioHolds.lastOrNull() == true)
    }
}
