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
}
