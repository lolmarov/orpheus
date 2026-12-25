package com.music.spotui.video

import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class ClipHushState {
    @Volatile var hushed: Boolean = false
        private set
    private var hushedFor: String = ""
    @Volatile var hushWanted: Boolean = false
        private set

    fun transition(on: Boolean, track: String): Boolean {
        if (on == hushed && (!on || hushedFor == track)) return false
        hushed = on
        hushedFor = if (on) track else ""
        hushWanted = on
        return true
    }
}

/**
 * Narrow playback port isolating ExoPlayer DASH / audio-switch / Spotify-hush side effects
 * from the [PlayerMediaSession] state machine.
 */
interface ClipPlaybackPort {
    fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean = false, onReady: () -> Unit = {})
    fun retryVideo(videoUrl: String, quality: ClipQuality, deliveryBps: Long?, onReady: () -> Unit) =
        preload(videoUrl, quality, fresh = true, onReady = onReady)
    fun warm(ready: ClipState.Ready, quality: ClipQuality, songPositionMs: Long)
    fun start(
        ready: ClipState.Ready,
        quality: ClipQuality,
        clipSound: Boolean,
        songPositionMs: Long,
        playing: Boolean,
        buffering: Boolean,
    )
    fun stop(clearMedia: Boolean)
    fun invalidateStreams(videoUrl: String? = null)
    fun seekToVideo(videoMs: Long)
    fun applyHush(hushed: Boolean)
    fun onVideoModeActiveChanged(active: Boolean)
    fun prepareBarrierVideo(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {}
    fun setAudioStartHold(hold: Boolean) {}
    fun ownsLocalAudio(trackKey: String): Boolean = true
    fun pauseFailedClip(trackKey: String) {}
    fun pauseFailedClip(trackKey: String, signInRequired: Boolean) = pauseFailedClip(trackKey)
    fun releaseBarrierStart(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {}
    fun waitingForVideoData(binding: ClipEventBinding): Boolean = false
    /** A texture can receive a paused preview before the decoder has enough data to play. */
    fun videoReadyToStart(binding: ClipEventBinding): Boolean = true
    fun isUnifiedLocalPlayer(trackKey: String): Boolean = false
    fun recreatePlayer() {}
    fun logTelemetry(event: String) {}
}

enum class StartBarrierState {
    INACTIVE,
    WAITING,
    RELEASED,
}

enum class MediaVisualMode {
    AUDIO,
    CANVAS,
    CANVAS_CLEAN,
    CLIP,
    FULLSCREEN,
}

data class MediaSessionState(
    // Track & environment inputs
    val trackKey: String = "",
    val activeMediaTrackKey: String = "",
    val displayedTrackId: String = "",
    val actualTrackId: String = "",
    val isYtm: Boolean = false,
    val queueIndex: Int = -1,
    val title: String = "",
    val artist: String = "",
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val audioBuffering: Boolean = false,
    val adPlaying: Boolean = false,
    val hasRemoteDevice: Boolean = false,
    val appVisible: Boolean = false,
    val playerScreenAttached: Boolean = false,
    val pageSettled: Boolean = false,
    val lyricsVisible: Boolean = false,
    val queueVisible: Boolean = false,

    // Preferences & policies
    val preferredMode: PreferredMediaMode = PreferredMediaMode.AUDIO,
    val musicVideoEnabled: Boolean = true,
    val dataSaverActive: Boolean = false,
    val meteredNetwork: Boolean = false,
    val allowBackgroundLookups: Boolean = true,
    val policyMaxHeight: Int = 1080,
    val allowCanvas: Boolean = true,
    val selectedQuality: ClipQuality = ClipQuality.AUTO,
    val clipSound: Boolean = false,

    // Canvas state
    val canvasUrl: String? = null,
    val canvasFirstFrameShown: Boolean = false,
    val canvasLoading: Boolean = false,
    val canvasCleanRequested: Boolean = false,

    // Clip resolution & playback state
    val clipState: ClipState = ClipState.Idle,
    val clipOn: Boolean = false,
    val wantVideo: Boolean = false,
    val fullscreen: Boolean = false,
    val inPip: Boolean = false,
    val surfaces: Int = 0,
    val hushed: Boolean = false,
    val aspectRatio: Float = 16f / 9f,
    val videoDurationMs: Long = 0L,
    val activeHeight: Int = 0,
    val availableHeights: List<Int> = emptyList(),
    val clipAttemptGen: Long = 0L,
    val transitionGen: Long = 0L,
    val activeSurfaceGen: Long = 0L,
    val activeSurfaceAvailable: Boolean = false,
    val firstFrameConfirmedSurfaceGen: Long = 0L,
    val clipFailed: Boolean = false,
    val clipResolveFailed: Boolean = false,
    val clipRetrying: Boolean = false,
    val clipErrorKind: ClipErrorKind = ClipErrorKind.NONE,
    val clipErrorReason: String? = null,
    val clipLoadingIndicator: Boolean = false,
    val clipTimeoutPrompt: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val clipBuffering: Boolean = false,
    val clipStalled: Boolean = false,
    val startBarrierState: StartBarrierState = StartBarrierState.INACTIVE,
    val playIntent: Boolean = true,
    val audioAudiblyStartedForTrack: Boolean = false,

    // Shared clip overlay chrome state (portrait pill & fullscreen controls)
    val clipOverlayVisible: Boolean = true,
    val qualityMenuVisible: Boolean = false,
    val overlayDragging: Boolean = false,
    val overlayControlsLocked: Boolean = false,
) {
    val videoMatchesTrack: Boolean
        get() {
            val ready = clipState as? ClipState.Ready ?: return false
            return trackKey.isNotBlank() &&
                ready.trackId == trackKey &&
                (isYtm || actualTrackId == displayedTrackId)
        }

    val hasVideo: Boolean
        get() = videoMatchesTrack && !hasRemoteDevice && !dataSaverActive && musicVideoEnabled

    val showClipSwitch: Boolean
        get() = hasVideo

    val effectiveIsClip: Boolean
        get() = preferredMode == PreferredMediaMode.CLIP && hasVideo && !clipFailed

    val canvasReadyOnScreen: Boolean
        get() = canvasUrl != null && canvasFirstFrameShown

    val effectiveIsCanvas: Boolean
        get() = !effectiveIsClip && allowCanvas && canvasReadyOnScreen

    val canvasClean: Boolean
        get() = effectiveIsCanvas && canvasCleanRequested

    val chromeAlphaTarget: Float
        get() = if (canvasClean) 0f else 1f

    val visualMode: MediaVisualMode
        get() = when {
            effectiveIsClip && fullscreen -> MediaVisualMode.FULLSCREEN
            effectiveIsClip -> MediaVisualMode.CLIP
            canvasClean -> MediaVisualMode.CANVAS_CLEAN
            effectiveIsCanvas -> MediaVisualMode.CANVAS
            else -> MediaVisualMode.AUDIO
        }

    val showPortraitVideoSurface: Boolean
        get() = effectiveIsClip && clipOn && !lyricsVisible && !queueVisible && !fullscreen && pageSettled

    val showFullscreenOverlay: Boolean
        get() = effectiveIsClip && clipOn && fullscreen

    /**
     * True strictly when a rendered frame has been confirmed for the current track, attempt,
     * and active surface generation. Never returns true for a frame from a previous surface.
     */
    val isFrameConfirmedForCurrentSurface: Boolean
        get() = videoMatchesTrack &&
            clipOn &&
            !clipFailed &&
            surfaces > 0 &&
            activeSurfaceAvailable &&
            firstFrameRendered &&
            (activeSurfaceGen == 0L || firstFrameConfirmedSurfaceGen == activeSurfaceGen)

    /** Explicit display phase for Wave 2 `PlayerScreen.kt` (§ 6.2). */
    val displayPhase: ClipDisplayPhase
        get() = deriveClipDisplayPhase(this)

    /** Poster stays visible in clip mode until a frame is confirmed on the CURRENT surface. */
    val showPoster: Boolean
        get() = displayPhase != ClipDisplayPhase.AUDIO && !isFrameConfirmedForCurrentSurface

    val showClipLoadingIndicator: Boolean
        get() = clipLoadingIndicator && !isFrameConfirmedForCurrentSurface && !clipTimeoutPrompt && !clipFailed

    val showClipError: Boolean
        get() = displayPhase == ClipDisplayPhase.ERROR

    val canRetryClip: Boolean
        get() = !hasRemoteDevice &&
            !dataSaverActive &&
            musicVideoEnabled &&
            trackKey.isNotBlank() &&
            (displayPhase == ClipDisplayPhase.ERROR || clipFailed || clipTimeoutPrompt || clipResolveFailed)

    val isRecoveringClip: Boolean
        get() = displayPhase == ClipDisplayPhase.RECOVERING

    val currentBinding: ClipEventBinding
        get() = ClipEventBinding(
            transitionGen = transitionGen,
            trackKey = trackKey,
            clipAttemptGen = clipAttemptGen,
            quality = selectedQuality,
            surfaceGen = activeSurfaceGen,
        )

    /**
     * True iff an official music video clip is actively visible (portrait or fullscreen) while
     * playing (excluding Canvas, previews, pauses, buffering, remote playback, error/timeout, and backgrounded UI).
     */
    val isVisibleOfficialClipPlaying: Boolean
        get() = effectiveIsClip &&
            clipOn &&
            playing &&
            !audioBuffering &&
            !adPlaying &&
            !hasRemoteDevice &&
            !clipFailed &&
            !clipTimeoutPrompt &&
            displayPhase != ClipDisplayPhase.ERROR &&
            appVisible &&
            surfaces > 0 &&
            (showFullscreenOverlay || showPortraitVideoSurface)

    val qualityLabel: String
        get() {
            val h = activeHeight.takeIf { it > 0 }
                ?: selectedQuality.maxHeight
                ?: minOf(720, policyMaxHeight)
            return "${h}p"
        }

    val activeTimeMap: AudioAlign.TimeMap?
        get() = if (clipOn && !hasRemoteDevice) (clipState as? ClipState.Ready)?.map else null
}

sealed interface MediaIntent {
    // Mode & visual transitions
    data class SetPreferredMode(val mode: PreferredMediaMode) : MediaIntent
    data object ToggleCanvasClean : MediaIntent
    data object ExitCanvasClean : MediaIntent
    data class SetFullscreen(val fullscreen: Boolean) : MediaIntent

    // Shared clip overlay controls & timer (portrait + fullscreen)
    data object TapClipSurface : MediaIntent
    data object ToggleQualityMenu : MediaIntent
    data object DismissQualityMenu : MediaIntent
    data object TouchOverlayControls : MediaIntent
    data class SetOverlayDragging(val dragging: Boolean) : MediaIntent
    data class SetOverlayControlsLocked(val locked: Boolean) : MediaIntent
    data class SelectQuality(val quality: ClipQuality) : MediaIntent
    data class SetClipSound(val enabled: Boolean) : MediaIntent

    // Track, Canvas, Playback & Environment updates
    data class UpdateTrackContext(
        val trackKey: String,
        val activeMediaTrackKey: String,
        val displayedTrackId: String,
        val actualTrackId: String,
        val isYtm: Boolean,
        val title: String,
        val artist: String,
        val durationMs: Long,
        val canvasUrl: String?,
        val canvasFirstFrameShown: Boolean,
        val allowCanvas: Boolean,
        val canvasLoading: Boolean = false,
        val queueIndex: Int = -1,
    ) : MediaIntent

    data class UpdateUiFlags(
        val lyricsVisible: Boolean? = null,
        val queueVisible: Boolean? = null,
        val pageSettled: Boolean? = null,
        val inPip: Boolean? = null,
    ) : MediaIntent

    data class UpdateEnvironment(
        val playing: Boolean? = null,
        val audioBuffering: Boolean? = null,
        val adPlaying: Boolean? = null,
        val hasRemoteDevice: Boolean? = null,
        val dataSaverActive: Boolean? = null,
        val meteredNetwork: Boolean? = null,
        val musicVideoEnabled: Boolean? = null,
        val allowBackgroundLookups: Boolean? = null,
        val policyMaxHeight: Int? = null,
    ) : MediaIntent

    // Clip lifecycle
    data class Prepare(val trackId: String, val title: String, val artist: String, val durationMs: Long) : MediaIntent
    data class Prefetch(val trackId: String, val title: String, val artist: String, val durationMs: Long) : MediaIntent
    data class OnAudioBuffering(val buffering: Boolean, val trackId: String) : MediaIntent
    data object AttachPlayerScreen : MediaIntent
    data object DetachPlayerScreen : MediaIntent
    data class SetSurfaces(val count: Int) : MediaIntent
    data class SurfaceAttached(val surfaceGen: Long, val available: Boolean = true) : MediaIntent
    data class SurfaceTextureAvailable(val surfaceGen: Long) : MediaIntent
    data class SurfaceDetached(val surfaceGen: Long) : MediaIntent
    data object SurfaceAvailable : MediaIntent
    data object OnForeground : MediaIntent
    data object OnBackground : MediaIntent
    data object ClearSession : MediaIntent
    data class SetClipOn(val on: Boolean) : MediaIntent
    data class SetHush(val on: Boolean) : MediaIntent

    // Playback engine feedback & timeline
    data object RetryClip : MediaIntent
    data class FirstFrameRendered(
        val attemptGen: Long,
        val trackId: String,
        val videoUrl: String,
        val quality: ClipQuality,
        val transitionGen: Long? = null,
        val surfaceGen: Long? = null,
        val positionMs: Long = -1L,
    ) : MediaIntent
    data class SurfaceFrameUpdated(
        val attemptGen: Long,
        val trackId: String,
        val videoUrl: String,
        val quality: ClipQuality,
        val surfaceGen: Long,
        val transitionGen: Long? = null,
        val atMs: Long = 0L,
        val confirmFirstFrame: Boolean = false,
        val positionMs: Long = -1L,
    ) : MediaIntent
    data class ClipPlaybackStateChanged(
        val attemptGen: Long,
        val trackId: String,
        val videoUrl: String,
        val quality: ClipQuality,
        val buffering: Boolean,
        val positionAdvancing: Boolean = true,
        val transitionGen: Long? = null,
        val surfaceGen: Long? = null,
    ) : MediaIntent
    data class VideoMetricsChanged(
        val aspectRatio: Float? = null,
        val videoDurationMs: Long? = null,
        val activeHeight: Int? = null,
        val availableHeights: List<Int>? = null,
        val trackId: String? = null,
        val attemptGen: Long? = null,
        val quality: ClipQuality? = null,
        val transitionGen: Long? = null,
        val surfaceGen: Long? = null,
    ) : MediaIntent
    data class VideoPlaybackError(
        val trackId: String,
        val videoUrl: String,
        val attemptGen: Long? = null,
        val quality: ClipQuality? = null,
        val transitionGen: Long? = null,
        val surfaceGen: Long? = null,
        val errorKind: ClipErrorKind = ClipErrorKind.PLAYBACK,
        val reason: String? = null,
        val deliveryBps: Long? = null,
    ) : MediaIntent
    data class SeekClip(val videoMs: Long) : MediaIntent
    data object OnEnergyPolicyChanged : MediaIntent
    data class SetAudioStarving(val starving: Boolean) : MediaIntent
    data class AudioHoldRequested(val mediaKey: String, val attemptGen: Long? = null) : MediaIntent
    data class AudioReadyForBarrier(val trackId: String, val attemptGen: Long) : MediaIntent
    data class VideoReadyForBarrier(
        val trackId: String,
        val attemptGen: Long,
        val videoUrl: String,
        val quality: ClipQuality,
        val transitionGen: Long? = null,
        val surfaceGen: Long? = null,
    ) : MediaIntent
    data class PlayIntentChanged(val trackId: String, val playIntent: Boolean) : MediaIntent
    data class FirstAudioAdvance(val trackId: String, val positionMs: Long) : MediaIntent
}

/**
 * Unified state machine for player media modes (`Audio | Canvas | Clip | Clean | Fullscreen`),
 * clip resolution lifecycle behind [ClipResolver], overlay auto-hide timers, quality switching,
 * and safe [ClipHushState] management.
 */
class PlayerMediaSession(
    private val resolver: ClipResolver,
    private val playback: ClipPlaybackPort,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val songPositionProvider: () -> Long = { 0L },
    private val songDurationProvider: () -> Long = { 0L },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val portraitOverlayTimeoutMs: Long = 3_000L,
    private val fullscreenOverlayTimeoutMs: Long = 4_000L,
    private val canvasCleanGraceMs: Long = 8_000L,
    private val surfaceIdleGraceMs: Long = 500L,
    private val transientSurfaceGraceMs: Long = 150L,
    private val failureCooldownMs: Long = 30_000L,
    private val loadingIndicatorDelayMs: Long = 500L,
    private val stallTimeoutMs: Long = 10_000L,
    private val startBarrierTimeoutMs: Long = 4_000L,
    private val onPersistPreferredMode: (PreferredMediaMode) -> Unit = {},
    private val onPersistClipQuality: (ClipQuality) -> Unit = {},
    private val onPersistClipSound: (Boolean) -> Unit = {},
    private val onSeekSong: (Long) -> Unit = {},
    private val onHapticClick: () -> Unit = {},
    private val onLogWarning: (String, Throwable?) -> Unit = { _, _ -> },
    private val onMarkFault: (String) -> Unit = {},
    private val onVisibleClipStateChanged: (trackKey: String, visibleOfficialClipPlaying: Boolean) -> Unit = { _, _ -> },
    initialPreferredMode: PreferredMediaMode = PreferredMediaMode.AUDIO,
    initialClipQuality: ClipQuality = ClipQuality.AUTO,
    initialClipSound: Boolean = false,
    initialMusicVideoEnabled: Boolean = true,
) {
    private val _state = MutableStateFlow(
        MediaSessionState(
            preferredMode = initialPreferredMode,
            selectedQuality = initialClipQuality,
            clipSound = initialClipSound,
            musicVideoEnabled = initialMusicVideoEnabled,
            wantVideo = initialPreferredMode == PreferredMediaMode.CLIP,
        )
    )
    val state: StateFlow<MediaSessionState> = _state.asStateFlow()

    private val hushState = ClipHushState()
    private val generation = AtomicLong()
    private val attemptGenCounter = AtomicLong()
    private val transitionGenCounter = AtomicLong()
    private val prefetchSequence = AtomicLong()
    private val failedUntil = HashMap<String, Long>()
    private val prefetching = Collections.synchronizedSet(HashSet<String>())
    private val prefetchJobs = ConcurrentHashMap<String, Job>()
    // Insertion-ordered attached surface generations -> TextureView availability.
    private val attachedSurfaces = LinkedHashMap<Long, Boolean>()
    private val waitDeadline = ClipWaitDeadline()

    private var prepareJob: Job? = null
    private var refineJob: Job? = null
    private var surfaceIdleJob: Job? = null
    private var transientSurfaceStopJob: Job? = null
    private var expectedSeekVideoMs: Long = -1L
    private var overlayTimerJob: Job? = null
    private var canvasCleanGraceJob: Job? = null
    private var canvasCleanGraceTrackId: String = ""
    private var clipWaitJob: Job? = null
    private val barrierIdCounter = AtomicLong()
    private var barrierTimeoutJob: Job? = null
    private var activeBarrierId: Long = 0L
    private var pendingAudioHoldTrackKey: String? = null
    private var audioStarving: Boolean = false
    /** Unified joint-start barrier: one structure owns audio readiness/hold, exact frame binding, and the shared timeout. */
    private class ClipStartBarrier {
        var trackKey: String = ""
        var audioReady: Boolean = false
        var audioHeld: Boolean = false
        var videoReady: ClipFrameReady? = null
        var startMs: Long = 0L
    }
    private val barrier = ClipStartBarrier()

    private var playerScreens = 0
    private var errorRetryUsedFor: String? = null
    private var networkRetryCount: Int = 0
    private var pairedWaitTimeouts: Int = 0
    private var nextPrepareAt = 0L
    private var retryInFlight = false
    private var retryInFlightTrack = ""
    private var retryInFlightGen = -1L
    private var lastErrorKind: ClipErrorKind = ClipErrorKind.NONE
    // BUG-3: After first frame is confirmed, a wait/stall episode can only be cleared by a real new frame heartbeat.
    private var waitFrameConfirmedAfterStart: Boolean = false
    private var waitStartedAfterFirstFrame: Boolean = false
    // r13: exact identity of the last frame confirmed on a surface. Kept across pause (and barrier
    // disarm) so a re-prepared audio track can release against the frame that is already shown.
    private var confirmedFrame: ClipFrameReady? = null

    private data class SettledTrack(val trackId: String, val untilMs: Long)
    @Volatile private var settled: SettledTrack? = null
    private var lastReportedClipTrackKey: String = ""
    private var lastReportedClipVisible: Boolean = false

    fun currentBinding(): ClipEventBinding = _state.value.currentBinding

    private fun nextWaitEpisodeKey(cur: MediaSessionState): String =
        "${cur.transitionGen}:${cur.trackKey}:${cur.clipAttemptGen}:${cur.selectedQuality}"

    private fun clearWaitState() {
        clipWaitJob?.cancel()
        clipWaitJob = null
        waitDeadline.clear()
        waitFrameConfirmedAfterStart = false
        waitStartedAfterFirstFrame = false
    }

    private fun clearRetryInFlight() {
        retryInFlight = false
        retryInFlightTrack = ""
        retryInFlightGen = -1L
    }

    private fun matchesBinding(
        cur: MediaSessionState,
        trackId: String,
        attemptGen: Long?,
        quality: ClipQuality?,
        transitionGen: Long?,
        surfaceGen: Long?,
        videoUrl: String? = null,
        requireSurface: Boolean = false,
        requireClipOn: Boolean = false,
    ): Boolean {
        if (requireClipOn && !cur.clipOn) return false
        if (trackId != cur.trackKey) return false
        if (attemptGen != null && attemptGen != cur.clipAttemptGen) return false
        if (quality != null && quality != cur.selectedQuality) return false
        if (transitionGen != null && transitionGen != cur.transitionGen) return false
        if (videoUrl != null) {
            val ready = cur.clipState as? ClipState.Ready ?: return false
            if (ready.trackId != trackId || ready.videoUrl != videoUrl) return false
        }
        if (requireSurface) {
            if (cur.surfaces <= 0 || !cur.activeSurfaceAvailable) return false
            if (cur.activeSurfaceGen > 0L) {
                if (surfaceGen == null || surfaceGen <= 0L || surfaceGen != cur.activeSurfaceGen) return false
            } else if (surfaceGen != null && surfaceGen > 0L) {
                return false
            }
        } else if (surfaceGen != null) {
            if (cur.activeSurfaceGen > 0L && surfaceGen != cur.activeSurfaceGen) return false
            if (cur.activeSurfaceGen == 0L && surfaceGen > 0L) return false
        }
        return true
    }

    private fun resolveActiveSurface(): Pair<Long, Boolean> {
        if (attachedSurfaces.isEmpty()) return 0L to false
        val lastAvailable = attachedSurfaces.entries.lastOrNull { it.value }
        return if (lastAvailable != null) {
            lastAvailable.key to true
        } else {
            val last = attachedSurfaces.entries.last()
            last.key to last.value
        }
    }

    fun dispatch(intent: MediaIntent) {
        when (intent) {
            is MediaIntent.SetPreferredMode -> handleSetPreferredMode(intent.mode)
            MediaIntent.ToggleCanvasClean -> handleToggleCanvasClean()
            MediaIntent.ExitCanvasClean -> handleExitCanvasClean()
            is MediaIntent.SetFullscreen -> handleSetFullscreen(intent.fullscreen)
            MediaIntent.TapClipSurface -> handleTapClipSurface()
            MediaIntent.ToggleQualityMenu -> handleToggleQualityMenu()
            MediaIntent.DismissQualityMenu -> handleDismissQualityMenu()
            MediaIntent.TouchOverlayControls -> handleTouchOverlayControls()
            is MediaIntent.SetOverlayDragging -> handleSetOverlayDragging(intent.dragging)
            is MediaIntent.SetOverlayControlsLocked -> handleSetOverlayControlsLocked(intent.locked)
            is MediaIntent.SelectQuality -> handleSelectQuality(intent.quality)
            is MediaIntent.SetClipSound -> handleSetClipSound(intent.enabled)
            is MediaIntent.UpdateTrackContext -> handleUpdateTrackContext(intent)
            is MediaIntent.UpdateUiFlags -> handleUpdateUiFlags(intent)
            is MediaIntent.UpdateEnvironment -> handleUpdateEnvironment(intent)
            is MediaIntent.Prepare -> prepare(intent.trackId, intent.title, intent.artist, intent.durationMs)
            is MediaIntent.Prefetch -> prefetch(intent.trackId, intent.title, intent.artist, intent.durationMs)
            is MediaIntent.OnAudioBuffering -> handleOnAudioBuffering(intent.buffering, intent.trackId)
            MediaIntent.AttachPlayerScreen -> {
                playerScreens++
                _state.update { it.copy(playerScreenAttached = playerScreens > 0) }
                val cur = _state.value
                ensurePairedClipAudioHold(cur, "screen_attached")
            }
            MediaIntent.DetachPlayerScreen -> {
                playerScreens = (playerScreens - 1).coerceAtLeast(0)
                _state.update { it.copy(playerScreenAttached = playerScreens > 0) }
                if (playerScreens == 0) {
                    val hadPending = pendingAudioHoldTrackKey != null
                    pendingAudioHoldTrackKey = null
                    disarmBarrier(reason = "screen_detached", releaseHold = true, forceRelease = hadPending)
                    val curDetach = _state.value
                    if (curDetach.clipOn && curDetach.appVisible && curDetach.playing) {
                        // Replace any shorter surface-detach stop timer (child VideoSurface disposes first).
                        transientSurfaceStopJob?.cancel()
                        val expectedGen = curDetach.clipAttemptGen
                        val expectedTrack = curDetach.trackKey
                        transientSurfaceStopJob = scope.launch {
                            delayFn(MINIMIZE_WARM_HOLD_MS)
                            val after = _state.value
                            if (!after.playerScreenAttached && after.clipOn &&
                                after.clipAttemptGen == expectedGen && after.trackKey == expectedTrack
                            ) {
                                setHushed(false)
                                playback.stop(clearMedia = false)
                            }
                        }
                    } else if (transientSurfaceStopJob?.isActive == true) {
                        transientSurfaceStopJob?.cancel()
                        transientSurfaceStopJob = null
                        if (curDetach.clipOn) {
                            setHushed(false)
                            playback.stop(clearMedia = false)
                        }
                    }
                }
                syncClipWaitTimer()
            }
            is MediaIntent.SetSurfaces -> handleSetSurfaces(intent.count)
            is MediaIntent.SurfaceAttached -> handleSurfaceAttached(intent.surfaceGen, intent.available)
            is MediaIntent.SurfaceTextureAvailable -> handleSurfaceAttached(intent.surfaceGen, available = true)
            is MediaIntent.SurfaceDetached -> handleSurfaceDetached(intent.surfaceGen)
            MediaIntent.SurfaceAvailable -> handleSurfaceAvailable()
            MediaIntent.OnForeground -> handleOnForeground()
            MediaIntent.OnBackground -> handleOnBackground()
            MediaIntent.ClearSession -> handleClearSession()
            is MediaIntent.SetClipOn -> handleSetClipOn(intent.on, withHaptic = true)
            is MediaIntent.SetHush -> setHushed(intent.on)
            MediaIntent.RetryClip -> handleRetryClip()
            is MediaIntent.FirstFrameRendered -> handleFirstFrameRendered(intent)
            is MediaIntent.SurfaceFrameUpdated -> handleSurfaceFrameUpdated(intent)
            is MediaIntent.ClipPlaybackStateChanged -> handleClipPlaybackStateChanged(intent)
            is MediaIntent.VideoMetricsChanged -> handleVideoMetricsChanged(intent)
            is MediaIntent.VideoPlaybackError -> handleVideoPlaybackError(
                trackId = intent.trackId,
                videoUrl = intent.videoUrl,
                attemptGen = intent.attemptGen,
                quality = intent.quality,
                transitionGen = intent.transitionGen,
                surfaceGen = intent.surfaceGen,
                errorKind = intent.errorKind,
                reason = intent.reason,
                deliveryBps = intent.deliveryBps,
            )
            is MediaIntent.SeekClip -> handleSeekClip(intent.videoMs)
            MediaIntent.OnEnergyPolicyChanged -> handleEnergyPolicyChanged()
            is MediaIntent.SetAudioStarving -> handleSetAudioStarving(intent.starving)
            is MediaIntent.AudioHoldRequested -> handleAudioHoldRequested(intent)
            is MediaIntent.AudioReadyForBarrier -> handleAudioReadyForBarrier(intent)
            is MediaIntent.VideoReadyForBarrier -> handleVideoReadyForBarrier(intent)
            is MediaIntent.PlayIntentChanged -> handlePlayIntentChanged(intent)
            is MediaIntent.FirstAudioAdvance -> handleFirstAudioAdvance(intent)
        }
        reportVisibleClipTransition()
    }

    private fun reportVisibleClipTransition() {
        val cur = _state.value
        val visible = cur.isVisibleOfficialClipPlaying
        if (cur.trackKey != lastReportedClipTrackKey || visible != lastReportedClipVisible) {
            lastReportedClipTrackKey = cur.trackKey
            lastReportedClipVisible = visible
            onVisibleClipStateChanged(cur.trackKey, visible)
        }
    }

    fun clipPositionMs(): Long {
        val song = songPositionProvider()
        val map = _state.value.activeTimeMap ?: return song
        val dur = _state.value.videoDurationMs
        return map.toVideo(song).coerceIn(0L, if (dur > 0L) dur else Long.MAX_VALUE)
    }

    fun clipDurationMs(): Long {
        val s = _state.value
        return if (s.activeTimeMap != null && s.videoDurationMs > 0L) s.videoDurationMs else songDurationProvider()
    }

    private fun handleSetPreferredMode(mode: PreferredMediaMode) {
        val want = mode == PreferredMediaMode.CLIP
        val prev = _state.value
        if (prev.preferredMode == mode && prev.wantVideo == want && !(want && (prev.clipFailed || prev.clipResolveFailed))) {
            if (!want && (prev.clipOn || prev.fullscreen)) {
                setClipOnInternal(false, withHaptic = false)
            }
            return
        }
        val retryingFailed = want && (prev.clipFailed || prev.clipResolveFailed)
        if (!want) {
            // Switching to Audio cancels any active clip resolve/attempt immediately so late responses never flip back.
            generation.incrementAndGet()
            val nextAttempt = attemptGenCounter.incrementAndGet()
            val nextTransition = transitionGenCounter.incrementAndGet()
            prepareJob?.cancel()
            prepareJob = null
            refineJob?.cancel()
            refineJob = null
            clearWaitState()
            clearRetryInFlight()
            lastErrorKind = ClipErrorKind.NONE
            errorRetryUsedFor = null; networkRetryCount = 0; pairedWaitTimeouts = 0
            resolver.discardRetained()
            val hadPending = pendingAudioHoldTrackKey != null
            pendingAudioHoldTrackKey = null
            disarmBarrier(reason = "mode_audio", releaseHold = true, forceRelease = hadPending)
            _state.update {
                it.copy(
                    preferredMode = mode,
                    wantVideo = false,
                    fullscreen = false,
                    qualityMenuVisible = false,
                    clipAttemptGen = nextAttempt,
                    transitionGen = nextTransition,
                    clipFailed = false,
                    clipResolveFailed = false,
                    clipRetrying = false,
                    clipErrorKind = ClipErrorKind.NONE,
                    clipErrorReason = null,
                    clipLoadingIndicator = false,
                    clipTimeoutPrompt = false,
                    clipBuffering = false,
                    clipStalled = false,
                    firstFrameRendered = false,
                    firstFrameConfirmedSurfaceGen = 0L,
                    clipState = if (it.clipState is ClipState.Searching) ClipState.Idle else it.clipState,
                )
            }
            onPersistPreferredMode(mode)
            if (prev.clipOn) {
                setClipOnInternal(false, withHaptic = true)
            }
            syncClipWaitTimer()
            syncCanvasCleanGrace()
            scheduleOverlayTimer(reset = false)
            return
        }
        if (retryingFailed) {
            errorRetryUsedFor = null; networkRetryCount = 0; pairedWaitTimeouts = 0
            lastErrorKind = ClipErrorKind.NONE
            clearRetryInFlight()
        }
        val nextTransition = transitionGenCounter.incrementAndGet()
        _state.update {
            it.copy(
                preferredMode = mode,
                wantVideo = true,
                transitionGen = nextTransition,
                clipFailed = if (retryingFailed) false else it.clipFailed,
                clipResolveFailed = if (retryingFailed) false else it.clipResolveFailed,
                clipRetrying = if (retryingFailed) true else it.clipRetrying,
                clipErrorKind = if (retryingFailed) ClipErrorKind.NONE else it.clipErrorKind,
                clipErrorReason = if (retryingFailed) null else it.clipErrorReason,
                clipLoadingIndicator = if (retryingFailed) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (retryingFailed) false else it.clipTimeoutPrompt,
                clipBuffering = if (retryingFailed) false else it.clipBuffering,
                clipStalled = if (retryingFailed) false else it.clipStalled,
                firstFrameRendered = if (retryingFailed) false else it.firstFrameRendered,
                firstFrameConfirmedSurfaceGen = if (retryingFailed) 0L else it.firstFrameConfirmedSurfaceGen,
            )
        }
        onPersistPreferredMode(mode)
        syncCanvasCleanGrace()
        val ready = _state.value.clipState as? ClipState.Ready
        if (ready != null && _state.value.hasVideo && !_state.value.clipOn) {
            if (retryingFailed) playback.invalidateStreams(ready.videoUrl)
            setClipOnInternal(true, withHaptic = true)
        } else if (retryingFailed && ready == null && _state.value.trackKey.isNotBlank()) {
            failedUntil.remove(_state.value.trackKey)
            nextPrepareAt = 0L
            prepare(_state.value.trackKey, _state.value.title, _state.value.artist, _state.value.durationMs, forceRetry = true)
        } else {
            syncDerivedPlayback()
        }
        scheduleOverlayTimer(reset = true)
    }

    private fun handleToggleCanvasClean() {
        val cur = _state.value
        val next = if (cur.effectiveIsCanvas) !cur.canvasCleanRequested else false
        if (next == cur.canvasCleanRequested) return
        _state.update { it.copy(canvasCleanRequested = next) }
        syncCanvasCleanGrace()
    }

    private fun handleExitCanvasClean() {
        if (!_state.value.canvasCleanRequested) return
        canvasCleanGraceJob?.cancel()
        canvasCleanGraceJob = null
        _state.update { it.copy(canvasCleanRequested = false) }
    }

    private fun handleSetFullscreen(fullscreen: Boolean) {
        val cur = _state.value
        val target = fullscreen && cur.effectiveIsClip
        if (cur.fullscreen == target && !cur.qualityMenuVisible) return
        _state.update {
            it.copy(
                fullscreen = target,
                qualityMenuVisible = false,
                clipOverlayVisible = if (target) true else it.clipOverlayVisible,
                overlayDragging = if (target) false else it.overlayDragging,
            )
        }
        scheduleOverlayTimer(reset = true)
    }

    private fun handleTapClipSurface() {
        val cur = _state.value
        if (!cur.effectiveIsClip) return
        if (cur.qualityMenuVisible) {
            handleDismissQualityMenu()
            return
        }
        val nextVisible = !cur.clipOverlayVisible
        _state.update { it.copy(clipOverlayVisible = nextVisible) }
        scheduleOverlayTimer(reset = nextVisible)
    }

    private fun handleToggleQualityMenu() {
        val cur = _state.value
        if (!cur.effectiveIsClip) return
        val next = !cur.qualityMenuVisible
        _state.update {
            it.copy(
                qualityMenuVisible = next,
                clipOverlayVisible = if (next) true else it.clipOverlayVisible,
            )
        }
        scheduleOverlayTimer(reset = !next)
    }

    private fun handleDismissQualityMenu() {
        if (!_state.value.qualityMenuVisible) return
        _state.update { it.copy(qualityMenuVisible = false) }
        scheduleOverlayTimer(reset = true)
    }

    private fun handleTouchOverlayControls() {
        if (!_state.value.effectiveIsClip) return
        if (!_state.value.clipOverlayVisible) {
            _state.update { it.copy(clipOverlayVisible = true) }
        }
        scheduleOverlayTimer(reset = true)
    }

    private fun handleSetOverlayDragging(dragging: Boolean) {
        if (_state.value.overlayDragging == dragging) return
        _state.update {
            it.copy(
                overlayDragging = dragging,
                clipOverlayVisible = if (dragging) true else it.clipOverlayVisible,
            )
        }
        scheduleOverlayTimer(reset = !dragging)
    }

    private fun handleSetOverlayControlsLocked(locked: Boolean) {
        if (_state.value.overlayControlsLocked == locked) return
        _state.update { it.copy(overlayControlsLocked = locked) }
        scheduleOverlayTimer(reset = !locked)
    }

    private fun handleSelectQuality(quality: ClipQuality) {
        val prev = _state.value
        if (prev.selectedQuality == quality && !prev.qualityMenuVisible) return
        val qualityChanged = prev.selectedQuality != quality
        val nextGen = if (qualityChanged) attemptGenCounter.incrementAndGet() else prev.clipAttemptGen
        if (qualityChanged) {
            errorRetryUsedFor = null
            networkRetryCount = 0
            pairedWaitTimeouts = 0
        }
        _state.update {
            it.copy(
                selectedQuality = quality,
                qualityMenuVisible = false,
                clipAttemptGen = nextGen,
                firstFrameRendered = if (qualityChanged) false else it.firstFrameRendered,
                firstFrameConfirmedSurfaceGen = if (qualityChanged) 0L else it.firstFrameConfirmedSurfaceGen,
                clipLoadingIndicator = if (qualityChanged) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (qualityChanged) false else it.clipTimeoutPrompt,
                clipBuffering = if (qualityChanged) false else it.clipBuffering,
                clipStalled = if (qualityChanged) false else it.clipStalled,
                clipFailed = if (qualityChanged) false else it.clipFailed,
                clipResolveFailed = if (qualityChanged) false else it.clipResolveFailed,
                clipErrorKind = if (qualityChanged) ClipErrorKind.NONE else it.clipErrorKind,
                clipErrorReason = if (qualityChanged) null else it.clipErrorReason,
            )
        }
        if (qualityChanged) {
            clearWaitState()
            clearRetryInFlight()
            onPersistClipQuality(quality)
            val ready = _state.value.clipState as? ClipState.Ready
            if (ready != null) {
                playback.invalidateStreams(ready.videoUrl)
                playback.preload(ready.videoUrl, quality, fresh = false) {
                    val cur = _state.value
                    val curReady = cur.clipState as? ClipState.Ready
                    if (cur.clipOn && !cur.clipFailed && cur.clipAttemptGen == nextGen &&
                        cur.selectedQuality == quality && curReady != null && curReady.trackId == cur.trackKey
                    ) {
                        startIfEligible(curReady)
                    }
                }
            }
            syncClipWaitTimer()
        }
        scheduleOverlayTimer(reset = true)
    }

    private fun handleSetClipSound(enabled: Boolean) {
        onHapticClick()
        val changed = _state.value.clipSound != enabled
        _state.update { it.copy(clipSound = enabled) }
        if (changed) onPersistClipSound(enabled)
        if (!enabled) setHushed(false)
        val cur = _state.value
        val ready = cur.clipState as? ClipState.Ready
        if (ready != null && cur.clipOn) {
            startIfEligible(ready)
        }
    }

    private fun handleUpdateTrackContext(intent: MediaIntent.UpdateTrackContext) {
        val prev = _state.value
        val queueSlotChanged = intent.trackKey == prev.trackKey &&
            intent.queueIndex >= 0 && prev.queueIndex >= 0 && intent.queueIndex != prev.queueIndex
        val videoTrackChanged = intent.trackKey != prev.trackKey || queueSlotChanged
        val displayTrackChanged = intent.displayedTrackId != prev.displayedTrackId
        if (!videoTrackChanged &&
            prev.activeMediaTrackKey == intent.activeMediaTrackKey &&
            !displayTrackChanged &&
            prev.actualTrackId == intent.actualTrackId &&
            prev.isYtm == intent.isYtm &&
            prev.queueIndex == intent.queueIndex &&
            prev.title == intent.title &&
            prev.artist == intent.artist &&
            prev.durationMs == intent.durationMs &&
            prev.canvasUrl == intent.canvasUrl &&
            prev.canvasFirstFrameShown == intent.canvasFirstFrameShown &&
            prev.allowCanvas == intent.allowCanvas &&
            prev.canvasLoading == intent.canvasLoading
        ) {
            return
        }
        if (videoTrackChanged) {
            resetForTrack(
                trackId = intent.trackKey,
                title = intent.title,
                artist = intent.artist,
                durationMs = intent.durationMs,
            )
        } else if (displayTrackChanged && prev.hushed) {
            setHushed(false)
        }
        _state.update {
            it.copy(
                trackKey = intent.trackKey,
                activeMediaTrackKey = intent.activeMediaTrackKey,
                displayedTrackId = intent.displayedTrackId,
                actualTrackId = intent.actualTrackId,
                isYtm = intent.isYtm,
                queueIndex = if (intent.queueIndex >= 0) intent.queueIndex else it.queueIndex,
                title = intent.title,
                artist = intent.artist,
                durationMs = intent.durationMs,
                canvasUrl = intent.canvasUrl,
                canvasFirstFrameShown = intent.canvasFirstFrameShown,
                allowCanvas = intent.allowCanvas,
                canvasLoading = intent.canvasLoading,
                clipOverlayVisible = if (videoTrackChanged || displayTrackChanged) true else it.clipOverlayVisible,
                qualityMenuVisible = if (videoTrackChanged || displayTrackChanged) false else it.qualityMenuVisible,
            )
        }
        if (queueSlotChanged && intent.trackKey.isNotBlank() && intent.title.isNotBlank() &&
            _state.value.clipState is ClipState.Idle
        ) {
            prepare(intent.trackKey, intent.title, intent.artist, intent.durationMs)
        }
        syncCanvasCleanGrace()
        syncDerivedPlayback()
        if (videoTrackChanged || displayTrackChanged) scheduleOverlayTimer(reset = true)
    }

    private fun handleUpdateUiFlags(intent: MediaIntent.UpdateUiFlags) {
        val prev = _state.value
        val nextLyrics = intent.lyricsVisible ?: prev.lyricsVisible
        val nextQueue = intent.queueVisible ?: prev.queueVisible
        val nextSettled = intent.pageSettled ?: prev.pageSettled
        val nextPip = intent.inPip ?: prev.inPip
        if (prev.lyricsVisible == nextLyrics &&
            prev.queueVisible == nextQueue &&
            prev.pageSettled == nextSettled &&
            prev.inPip == nextPip
        ) {
            return
        }
        _state.update {
            it.copy(
                lyricsVisible = nextLyrics,
                queueVisible = nextQueue,
                pageSettled = nextSettled,
                inPip = nextPip,
            )
        }
        val cur = _state.value
        if ((nextLyrics || nextQueue) && pairedClip(prev) && !pairedClip(cur)) {
            disarmBarrier(reason = "clip_hidden", releaseHold = true)
        } else if (cur.playing && !pairedClip(prev)) {
            ensurePairedClipAudioHold(cur, "ui_flags")
        }
    }

    private fun handleUpdateEnvironment(intent: MediaIntent.UpdateEnvironment) {
        val prev = _state.value
        val next = prev.copy(
            playing = intent.playing ?: prev.playing,
            audioBuffering = intent.audioBuffering ?: prev.audioBuffering,
            adPlaying = intent.adPlaying ?: prev.adPlaying,
            hasRemoteDevice = intent.hasRemoteDevice ?: prev.hasRemoteDevice,
            dataSaverActive = intent.dataSaverActive ?: prev.dataSaverActive,
            meteredNetwork = intent.meteredNetwork ?: prev.meteredNetwork,
            musicVideoEnabled = intent.musicVideoEnabled ?: prev.musicVideoEnabled,
            allowBackgroundLookups = intent.allowBackgroundLookups ?: prev.allowBackgroundLookups,
            policyMaxHeight = intent.policyMaxHeight ?: prev.policyMaxHeight,
        )
        if (next == prev) return
        _state.value = next
        if (intent.playing == false && !next.playIntent &&
            (next.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld || pendingAudioHoldTrackKey != null)
        ) {
            expectedSeekVideoMs = -1L
            val hadPending = pendingAudioHoldTrackKey != null
            pendingAudioHoldTrackKey = null
            disarmBarrier(reason = "paused", releaseHold = true, forceRelease = hadPending)
        } else if (intent.playing == false) {
            expectedSeekVideoMs = -1L
        }
        val envDisabled = next.dataSaverActive || !next.musicVideoEnabled || next.hasRemoteDevice
        if ((envDisabled || next.adPlaying) &&
            (next.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld || pendingAudioHoldTrackKey != null)
        ) {
            val hadPending = pendingAudioHoldTrackKey != null
            pendingAudioHoldTrackKey = null
            disarmBarrier(reason = "env_disabled", releaseHold = true, forceRelease = hadPending)
        }
        if (envDisabled && next.clipOn) {
            setClipOnInternal(false, withHaptic = false)
        } else {
            syncDerivedPlayback()
        }
        syncClipWaitTimer()
    }

    private fun handleSurfaceAttached(surfaceGen: Long, available: Boolean) {
        if (surfaceGen <= 0L) return
        val prevState = _state.value
        val prevActive = prevState.activeSurfaceGen
        val prevAvail = prevState.activeSurfaceAvailable
        val prevEntry = attachedSurfaces[surfaceGen]
        if (prevEntry == available && prevActive == surfaceGen && prevAvail == available) {
            if (available) {
                (prevState.clipState as? ClipState.Ready)?.let(::ensureRefinementIfEligible)
            }
            return
        }
        // Re-insert so the newest attached surface becomes the tail/primary surface.
        attachedSurfaces.remove(surfaceGen)
        attachedSurfaces[surfaceGen] = available
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        transientSurfaceStopJob?.cancel()
        transientSurfaceStopJob = null
        val (newActive, newAvailable) = resolveActiveSurface()
        val surfaceChanged = newActive != prevActive || newAvailable != prevAvail
        val becameAvailable = newAvailable && (newActive != prevActive || !prevAvail)
        _state.update {
            it.copy(
                surfaces = attachedSurfaces.size,
                activeSurfaceGen = newActive,
                activeSurfaceAvailable = newAvailable,
                firstFrameRendered = if (surfaceChanged) false else it.firstFrameRendered,
                firstFrameConfirmedSurfaceGen = if (surfaceChanged) 0L else it.firstFrameConfirmedSurfaceGen,
                clipStalled = if (surfaceChanged) false else it.clipStalled,
                clipBuffering = if (surfaceChanged) false else it.clipBuffering,
                clipLoadingIndicator = if (surfaceChanged) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (surfaceChanged) false else it.clipTimeoutPrompt,
            )
        }
        if (surfaceChanged) {
            expectedSeekVideoMs = -1L
            clearWaitState()
        }
        val cur = _state.value
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey }
        if (becameAvailable && cur.clipOn && !cur.clipFailed && ready != null) {
            startIfEligible(ready)
        } else if (newAvailable) {
            ready?.let(::ensureRefinementIfEligible)
        }
        syncClipWaitTimer()
    }

    private fun handleSurfaceDetached(surfaceGen: Long) {
        if (surfaceGen <= 0L) return
        // Idempotent: detaching an unknown or already-detached surface is a pure no-op.
        if (!attachedSurfaces.containsKey(surfaceGen)) return
        val prevState = _state.value
        val prevActive = prevState.activeSurfaceGen
        val prevSurfaces = attachedSurfaces.size
        attachedSurfaces.remove(surfaceGen)
        val (newActive, newAvailable) = resolveActiveSurface()
        val wasActive = surfaceGen == prevActive
        val isEmpty = attachedSurfaces.isEmpty()

        surfaceIdleJob?.cancel()
        surfaceIdleJob = null

        _state.update {
            it.copy(
                surfaces = attachedSurfaces.size,
                activeSurfaceGen = newActive,
                activeSurfaceAvailable = newAvailable,
                firstFrameRendered = if (wasActive || isEmpty) false else it.firstFrameRendered,
                firstFrameConfirmedSurfaceGen = if (wasActive || isEmpty) 0L else it.firstFrameConfirmedSurfaceGen,
                clipStalled = if (wasActive || isEmpty) false else it.clipStalled,
                clipBuffering = if (wasActive || isEmpty) false else it.clipBuffering,
                clipLoadingIndicator = if (isEmpty) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (isEmpty) false else it.clipTimeoutPrompt,
            )
        }
        if (isEmpty) {
            expectedSeekVideoMs = -1L
            clearWaitState()
            val curEmpty = _state.value
            if (curEmpty.startBarrierState == StartBarrierState.WAITING && !pairedClipIntent(curEmpty)) {
                disarmBarrier(reason = "surface_lost", releaseHold = true)
            }
            if (prevSurfaces > 0 && curEmpty.clipOn) {
                if (curEmpty.appVisible && curEmpty.playing) {
                    transientSurfaceStopJob?.cancel()
                    val expectedGen = curEmpty.clipAttemptGen
                    val expectedTrack = curEmpty.trackKey
                    val graceMs = if (curEmpty.playerScreenAttached) transientSurfaceGraceMs else MINIMIZE_WARM_HOLD_MS
                    transientSurfaceStopJob = scope.launch {
                        delayFn(graceMs)
                        val after = _state.value
                        if (after.surfaces == 0 && after.clipOn &&
                            after.clipAttemptGen == expectedGen && after.trackKey == expectedTrack
                        ) {
                            setHushed(false)
                            playback.stop(clearMedia = false)
                        }
                    }
                } else {
                    setHushed(false)
                    playback.stop(clearMedia = false)
                }
            }
            surfaceIdleJob = scope.launch {
                delayFn(surfaceIdleGraceMs)
                if (_state.value.surfaces == 0) refineJob?.cancel()
            }
        } else if (wasActive) {
            clearWaitState()
            val cur = _state.value
            val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey }
            if (newAvailable && cur.clipOn && !cur.clipFailed && ready != null) {
                startIfEligible(ready)
            }
        }
        // If !wasActive && !isEmpty (e.g. surface A detached after B was already attached):
        // leave B untouched — do NOT clear B, do NOT stop ExoPlayer, do NOT un-hush!
        syncClipWaitTimer()
    }

    private fun handleSetSurfaces(count: Int) {
        val normalized = count.coerceAtLeast(0)
        if (normalized == 0) {
            val prev = _state.value.surfaces
            attachedSurfaces.clear()
            _state.update {
                it.copy(
                    surfaces = 0,
                    activeSurfaceGen = 0L,
                    activeSurfaceAvailable = false,
                    firstFrameRendered = false,
                    firstFrameConfirmedSurfaceGen = 0L,
                    clipStalled = false,
                    clipBuffering = false,
                    clipLoadingIndicator = false,
                    clipTimeoutPrompt = false,
                )
            }
            clearWaitState()
            surfaceIdleJob?.cancel()
            surfaceIdleJob = null
            if (_state.value.startBarrierState == StartBarrierState.WAITING && !pairedClip(_state.value)) {
                disarmBarrier(reason = "surface_lost", releaseHold = true)
            }
            if (prev > 0 && _state.value.clipOn) {
                setHushed(false)
                playback.stop(clearMedia = false)
            }
            surfaceIdleJob = scope.launch {
                delayFn(surfaceIdleGraceMs)
                if (_state.value.surfaces == 0) refineJob?.cancel()
            }
            syncClipWaitTimer()
            return
        }
        if (attachedSurfaces.isNotEmpty()) {
            (_state.value.clipState as? ClipState.Ready)?.let(::ensureRefinementIfEligible)
            return
        }
        val prev = _state.value.surfaces
        if (prev == normalized) {
            (_state.value.clipState as? ClipState.Ready)?.let(::ensureRefinementIfEligible)
            return
        }
        val surfaceReset = prev == 0
        _state.update {
            it.copy(
                surfaces = normalized,
                activeSurfaceAvailable = true,
                firstFrameRendered = if (surfaceReset) false else it.firstFrameRendered,
                firstFrameConfirmedSurfaceGen = if (surfaceReset) 0L else it.firstFrameConfirmedSurfaceGen,
            )
        }
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        val cur = _state.value
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey }
        if (prev == 0 && cur.clipOn && !cur.clipFailed && ready != null) {
            startIfEligible(ready)
        } else {
            ready?.let(::ensureRefinementIfEligible)
        }
        syncClipWaitTimer()
    }

    private fun handleSurfaceAvailable() {
        val cur = _state.value
        if (!cur.clipOn || cur.surfaces <= 0 || !cur.activeSurfaceAvailable || !cur.appVisible || cur.hasRemoteDevice || cur.clipFailed) return
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey } ?: return
        startIfEligible(ready)
    }

    private fun handleSetClipOn(value: Boolean, withHaptic: Boolean) {
        val cur = _state.value
        if (value && cur.clipState !is ClipState.Ready) return
        if (!value && (cur.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld || pendingAudioHoldTrackKey != null)) {
            val hadPending = pendingAudioHoldTrackKey != null
            pendingAudioHoldTrackKey = null
            disarmBarrier(reason = "clip_off", releaseHold = true, forceRelease = hadPending)
        }
        setClipOnInternal(value, withHaptic = withHaptic, updateWant = true)
    }

    private fun setClipOnInternal(
        value: Boolean,
        withHaptic: Boolean,
        updateWant: Boolean = false,
        bumpAttemptGen: Boolean = true,
    ) {
        val cur = _state.value
        if (value && cur.clipState !is ClipState.Ready) return
        if (withHaptic) onHapticClick()
        val nextGen = if (bumpAttemptGen && value && !cur.clipOn) attemptGenCounter.incrementAndGet() else cur.clipAttemptGen
        clearWaitState()
        _state.update {
            it.copy(
                clipOn = value,
                wantVideo = if (updateWant) value else it.wantVideo,
                fullscreen = if (!value) false else it.fullscreen,
                qualityMenuVisible = if (!value) false else it.qualityMenuVisible,
                clipOverlayVisible = if (value) true else it.clipOverlayVisible,
                clipAttemptGen = nextGen,
                clipFailed = if (value) false else it.clipFailed,
                clipResolveFailed = if (value) false else it.clipResolveFailed,
                clipRetrying = if (!value) false else it.clipRetrying,
                clipErrorKind = if (value) ClipErrorKind.NONE else it.clipErrorKind,
                clipErrorReason = if (value) null else it.clipErrorReason,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = false,
                clipStalled = false,
            )
        }
        if (!value) {
            clearRetryInFlight()
            setHushed(false)
            refineJob?.cancel()
            syncClipWaitTimer()
            playback.stop(clearMedia = false)
            playback.onVideoModeActiveChanged(false)
            scheduleOverlayTimer(reset = false)
            return
        }
        playback.onVideoModeActiveChanged(true)
        val ready = _state.value.clipState as? ClipState.Ready ?: return
        startIfEligible(ready)
        syncClipWaitTimer()
        scheduleOverlayTimer(reset = true)
    }

    private fun syncDerivedPlayback() {
        val cur = _state.value
        if (cur.effectiveIsClip) {
            if (!cur.clipOn) {
                setClipOnInternal(true, withHaptic = false)
            } else if (!cur.audioBuffering) {
                warmIfEligible()
            }
        } else {
            if (cur.clipOn) {
                setClipOnInternal(false, withHaptic = false)
            }
            if (cur.hasVideo && !cur.audioBuffering) {
                warmIfEligible()
            }
        }
    }

    private fun syncCanvasCleanGrace() {
        val cur = _state.value
        if (cur.effectiveIsCanvas) {
            canvasCleanGraceJob?.cancel()
            canvasCleanGraceJob = null
            canvasCleanGraceTrackId = ""
            return
        }
        if (!cur.canvasCleanRequested) {
            canvasCleanGraceJob?.cancel()
            canvasCleanGraceJob = null
            canvasCleanGraceTrackId = ""
            return
        }
        val waitingForCanvas = !cur.effectiveIsClip &&
            cur.allowCanvas &&
            cur.displayedTrackId.isNotBlank() &&
            (cur.canvasLoading || cur.canvasUrl != null)
        if (!waitingForCanvas) {
            canvasCleanGraceJob?.cancel()
            canvasCleanGraceJob = null
            canvasCleanGraceTrackId = ""
            _state.update { it.copy(canvasCleanRequested = false) }
            return
        }
        if (canvasCleanGraceJob?.isActive == true && canvasCleanGraceTrackId == cur.displayedTrackId) {
            return
        }
        canvasCleanGraceJob?.cancel()
        val trackId = cur.displayedTrackId
        canvasCleanGraceTrackId = trackId
        canvasCleanGraceJob = scope.launch {
            delayFn(canvasCleanGraceMs)
            val after = _state.value
            if (!after.effectiveIsCanvas && after.canvasCleanRequested && after.displayedTrackId == trackId) {
                _state.update { it.copy(canvasCleanRequested = false) }
            }
        }
    }

    private fun scheduleOverlayTimer(reset: Boolean) {
        val cur = _state.value
        val shouldAutoHide = cur.effectiveIsClip &&
            cur.clipOn &&
            cur.clipOverlayVisible &&
            !cur.qualityMenuVisible &&
            (!cur.fullscreen || (!cur.overlayDragging && !cur.overlayControlsLocked))
        if (!shouldAutoHide) {
            overlayTimerJob?.cancel()
            overlayTimerJob = null
            return
        }
        if (!reset && overlayTimerJob?.isActive == true) return
        overlayTimerJob?.cancel()
        val timeoutMs = if (cur.fullscreen) fullscreenOverlayTimeoutMs else portraitOverlayTimeoutMs
        overlayTimerJob = scope.launch {
            delayFn(timeoutMs)
            val now = _state.value
            val stillAutoHide = now.effectiveIsClip &&
                now.clipOn &&
                now.clipOverlayVisible &&
                !now.qualityMenuVisible &&
                (!now.fullscreen || (!now.overlayDragging && !now.overlayControlsLocked))
            if (stillAutoHide) {
                _state.update { it.copy(clipOverlayVisible = false) }
            }
        }
    }

    private fun prefetch(trackId: String, title: String, artist: String, durationMs: Long) {
        val cur = _state.value
        if (audioStarving || cur.dataSaverActive || !cur.musicVideoEnabled || !cur.appVisible || !cur.allowBackgroundLookups || trackId.isBlank() || trackId == cur.trackKey) {
            return
        }
        if (settled?.let { it.trackId == trackId && elapsedMs() < it.untilMs } == true) return
        if (resolver.recentAnswer(trackId) != null || elapsedMs() < (failedUntil[trackId] ?: 0L)) return
        if (!prefetching.add(trackId)) return

        val request = -prefetchSequence.incrementAndGet()
        val published = AtomicBoolean(false)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            if (audioStarving || !_state.value.appVisible || !_state.value.allowBackgroundLookups) return@launch
            try {
                val result = withContext(ioDispatcher) {
                    resolver.resolve(trackId, title, artist, durationMs, request)
                }
                settled = SettledTrack(trackId, if (result != null) Long.MAX_VALUE else elapsedMs() + failureCooldownMs)
                if (result == null) markFailed(trackId)
                val latest = _state.value
                if (trackId == latest.trackKey && latest.clipState is ClipState.Searching) {
                    if (result == null) nextPrepareAt = elapsedMs() + failureCooldownMs
                    val nextClip = result ?: ClipState.Idle
                    _state.update { it.copy(clipState = nextClip) }
                    published.set(result != null)
                    if (result is ClipState.Ready) {
                        playback.preload(result.videoUrl, _state.value.selectedQuality) {}
                        resumeWantedIfReady()
                        syncDerivedPlayback()
                    }
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                settled = SettledTrack(trackId, elapsedMs() + failureCooldownMs)
                markFailed(trackId)
                val latest = _state.value
                if (trackId == latest.trackKey && latest.clipState is ClipState.Searching) {
                    nextPrepareAt = elapsedMs() + failureCooldownMs
                    _state.update { it.copy(clipState = ClipState.Idle) }
                }
                onLogWarning("Video prefetch failed: ${t.javaClass.simpleName}", t)
            }
        }
        prefetchJobs[trackId] = job
        job.invokeOnCompletion {
            if (prefetchJobs.remove(trackId, job)) prefetching.remove(trackId)
            if (!published.get()) {
                resolver.discardRetained(requestId = request)
                scope.launch {
                    val latest = _state.value
                    if (latest.trackKey == trackId && latest.clipState is ClipState.Searching && prepareJob?.isActive != true && trackId !in prefetching) {
                        nextPrepareAt = 0L
                        _state.update { it.copy(clipState = ClipState.Idle) }
                    }
                }
            }
        }
        job.start()
    }

    private fun prepare(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        forceRetry: Boolean = false,
    ) {
        val cur = _state.value
        if (trackId.isBlank() || !cur.appVisible || cur.dataSaverActive || !cur.musicVideoEnabled) return
        val sameTrack = trackId == cur.trackKey
        val stuckSearching = cur.clipState is ClipState.Searching && prepareJob?.isActive != true
        if (!forceRetry && sameTrack && ((!stuckSearching && cur.clipState !is ClipState.Idle) || elapsedMs() < nextPrepareAt)) {
            _state.update { it.copy(title = title, artist = artist, durationMs = durationMs) }
            return
        }

        // BUG-2: Reset track state FIRST, then mint the request generation AFTER reset so an uncached
        // first Prepare never discards its own Ready result.
        if (!sameTrack) {
            resetForTrack(trackId, title, artist, durationMs)
        } else {
            _state.update {
                it.copy(
                    title = title,
                    artist = artist,
                    durationMs = durationMs,
                    clipResolveFailed = if (forceRetry) false else it.clipResolveFailed,
                    clipFailed = if (forceRetry) false else it.clipFailed,
                    clipErrorKind = if (forceRetry) ClipErrorKind.NONE else it.clipErrorKind,
                    clipErrorReason = if (forceRetry) null else it.clipErrorReason,
                )
            }
        }
        val request = generation.incrementAndGet()

        if (!forceRetry) {
            resolver.recentAnswer(trackId)?.let { hit ->
                playback.logTelemetry("event=cache_hit mode=${_state.value.preferredMode} ready=${hit is ClipState.Ready} t=${elapsedMs()}")
                _state.update { it.copy(clipState = hit, clipResolveFailed = false, clipRetrying = false) }
                clearRetryInFlight()
                if (hit is ClipState.Ready) {
                    playback.preload(hit.videoUrl, _state.value.selectedQuality) {}
                    resumeWantedIfReady()
                    syncDerivedPlayback()
                } else if (hit is ClipState.Unavailable) {
                    disarmBarrier(reason = "unavailable", releaseHold = true, forceRelease = true)
                }
                return
            }

            val retryAt = failedUntil[trackId] ?: 0L
            if (elapsedMs() < retryAt) {
                nextPrepareAt = retryAt
                _state.update { it.copy(clipState = ClipState.Idle) }
                return
            }
        }

        _state.update { it.copy(clipState = ClipState.Searching) }
        val inFlightPrefetch = if (forceRetry) null else prefetchJobs[trackId]

        prepareJob = scope.launch {
            var published = false
            try {
                if (inFlightPrefetch != null) {
                    inFlightPrefetch.join()
                    if (generation.get() != request || _state.value.trackKey != trackId) return@launch
                    val stateAfterPrefetch = _state.value.clipState
                    if (stateAfterPrefetch is ClipState.Ready && stateAfterPrefetch.trackId == trackId) {
                        published = true
                        clearRetryInFlight()
                        return@launch
                    }
                    if (stateAfterPrefetch is ClipState.Unavailable) {
                        published = true
                        clearRetryInFlight()
                        disarmBarrier(reason = "unavailable", releaseHold = true, forceRelease = true)
                        return@launch
                    }
                    resolver.recentAnswer(trackId)?.let { hit ->
                        _state.update { it.copy(clipState = hit, clipResolveFailed = false, clipRetrying = false) }
                        published = true
                        clearRetryInFlight()
                        if (hit is ClipState.Ready) {
                            playback.preload(hit.videoUrl, _state.value.selectedQuality) {}
                            resumeWantedIfReady()
                            syncDerivedPlayback()
                        } else if (hit is ClipState.Unavailable) {
                            disarmBarrier(reason = "unavailable", releaseHold = true, forceRelease = true)
                        }
                        return@launch
                    }
                    val prefetchRetryAt = failedUntil[trackId] ?: 0L
                    if (elapsedMs() < prefetchRetryAt) {
                        nextPrepareAt = prefetchRetryAt
                        _state.update { it.copy(clipState = ClipState.Idle) }
                        return@launch
                    }
                    _state.update { it.copy(clipState = ClipState.Searching) }
                }
                val result = withContext(ioDispatcher) {
                    resolver.resolve(trackId, title, artist, durationMs, request)
                }
                if (generation.get() != request || _state.value.trackKey != trackId) return@launch
                if (result == null) {
                    nextPrepareAt = elapsedMs() + failureCooldownMs
                    markFailed(trackId)
                    clearRetryInFlight()
                    val showResolveErr = forceRetry || (!trackId.startsWith("ytm:") &&
                        (_state.value.preferredMode == PreferredMediaMode.CLIP || _state.value.wantVideo))
                    _state.update {
                        it.copy(
                            clipState = ClipState.Idle,
                            clipResolveFailed = showResolveErr,
                            clipFailed = if (showResolveErr && forceRetry) true else it.clipFailed,
                            clipRetrying = false,
                            clipErrorKind = if (showResolveErr) ClipErrorKind.RESOLVE_FAILED else it.clipErrorKind,
                            clipErrorReason = if (showResolveErr) "Не удалось получить данные клипа" else it.clipErrorReason,
                        )
                    }
                    disarmBarrier(reason = "resolve_failed", releaseHold = true, forceRelease = true)
                    return@launch
                }
                clearRetryInFlight()
                _state.update {
                    it.copy(
                        clipState = result,
                        clipResolveFailed = false,
                        clipRetrying = false,
                        clipErrorKind = if (result is ClipState.Unavailable) ClipErrorKind.UNAVAILABLE else ClipErrorKind.NONE,
                        clipErrorReason = null,
                    )
                }
                published = true
                playback.logTelemetry("event=resolve_done ready=${result is ClipState.Ready} t=${elapsedMs()}")
                if (result is ClipState.Ready) {
                    playback.preload(result.videoUrl, _state.value.selectedQuality) {}
                    resumeWantedIfReady()
                    syncDerivedPlayback()
                } else if (result is ClipState.Unavailable) {
                    disarmBarrier(reason = "unavailable", releaseHold = true, forceRelease = true)
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (generation.get() == request) {
                    nextPrepareAt = elapsedMs() + failureCooldownMs
                    markFailed(trackId)
                    clearRetryInFlight()
                    val showResolveErr = forceRetry || (!trackId.startsWith("ytm:") &&
                        (_state.value.preferredMode == PreferredMediaMode.CLIP || _state.value.wantVideo))
                    _state.update {
                        it.copy(
                            clipState = ClipState.Idle,
                            clipResolveFailed = showResolveErr,
                            clipFailed = if (showResolveErr && forceRetry) true else it.clipFailed,
                            clipRetrying = false,
                            clipErrorKind = if (showResolveErr) ClipErrorKind.RESOLVE_FAILED else it.clipErrorKind,
                            clipErrorReason = if (showResolveErr) "Не удалось получить данные клипа" else it.clipErrorReason,
                        )
                    }
                    disarmBarrier(reason = "resolve_error", releaseHold = true, forceRelease = true)
                }
                onLogWarning("Video preparation failed: ${t.javaClass.simpleName}", t)
            } finally {
                if (!published) resolver.discardRetained(requestId = request)
            }
        }
    }

    private fun handleOnAudioBuffering(buffering: Boolean, trackId: String) {
        val wasBuffering = _state.value.audioBuffering
        _state.update { it.copy(audioBuffering = buffering) }
        if (!buffering) {
            val cur = _state.value
            val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == trackId }
            if (cur.playing && cur.appVisible && ready != null) {
                if (cur.clipOn) {
                    if (wasBuffering) startIfEligible(ready)
                } else {
                    resumeWantedIfReady()
                    syncDerivedPlayback()
                }
                if (_state.value.clipOn) ensureRefinementIfEligible(ready)
            } else {
                refineJob?.cancel()
            }
            return
        }

        if (trackId.isNotBlank() && _state.value.trackKey != trackId) {
            prepareJob?.cancel()
            prefetchJobs.forEach { (id, job) ->
                if (id != trackId) job.cancel()
            }
            refineJob?.cancel()
            generation.incrementAndGet()
            resetForTrack(
                trackId = trackId,
                title = _state.value.title,
                artist = _state.value.artist,
                durationMs = _state.value.durationMs,
            )
            return
        }
        // Normal initial audio buffering on the same track must NOT cancel clip lookup or reset Searching!
        refineJob?.cancel()
    }

    private fun resetForTrack(trackId: String, title: String, artist: String, durationMs: Long) {
        val cur = _state.value
        generation.incrementAndGet()
        val nextAttemptGen = attemptGenCounter.incrementAndGet()
        val nextTransitionGen = transitionGenCounter.incrementAndGet()
        errorRetryUsedFor = null; networkRetryCount = 0; pairedWaitTimeouts = 0
        lastErrorKind = ClipErrorKind.NONE
        expectedSeekVideoMs = -1L
        transientSurfaceStopJob?.cancel()
        transientSurfaceStopJob = null
        clearRetryInFlight()
        nextPrepareAt = 0L
        prepareJob?.cancel()
        prepareJob = null
        clearWaitState()
        val adoptingPendingHold = pendingAudioHoldTrackKey != null && pendingAudioHoldTrackKey == trackId
        val hadOtherPendingHold = pendingAudioHoldTrackKey != null && pendingAudioHoldTrackKey != trackId
        if (adoptingPendingHold) {
            pendingAudioHoldTrackKey = null
            // Cancel any previous track's barrier timeout/state without releasing the hold owned by `trackId`.
            disarmBarrier(reason = "track_change_adopt", releaseHold = false)
        } else {
            if (hadOtherPendingHold) pendingAudioHoldTrackKey = null
            disarmBarrier(reason = "track_change", releaseHold = true, forceRelease = hadOtherPendingHold)
        }
        prefetchJobs.entries.removeAll { (id, job) ->
            if (id != trackId) {
                job.cancel()
                true
            } else false
        }
        refineJob?.cancel()
        resolver.discardRetained()
        val keepWant = cur.wantVideo || cur.clipOn || (cur.preferredMode == PreferredMediaMode.CLIP)
        if (cur.clipOn) playback.onVideoModeActiveChanged(false)
        setHushed(false)
        playback.stop(clearMedia = true)
        _state.update {
            it.copy(
                trackKey = trackId,
                queueIndex = -1,
                title = title,
                artist = artist,
                durationMs = durationMs,
                wantVideo = keepWant,
                clipOn = false,
                fullscreen = false,
                qualityMenuVisible = false,
                clipOverlayVisible = true,
                aspectRatio = 16f / 9f,
                activeHeight = 0,
                availableHeights = emptyList(),
                videoDurationMs = 0L,
                clipAttemptGen = nextAttemptGen,
                transitionGen = nextTransitionGen,
                clipFailed = false,
                clipResolveFailed = false,
                clipRetrying = false,
                clipErrorKind = ClipErrorKind.NONE,
                clipErrorReason = null,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = false,
                clipStalled = false,
                audioAudiblyStartedForTrack = false,
                startBarrierState = StartBarrierState.INACTIVE,
                clipState = ClipState.Idle,
            )
        }
        if (adoptingPendingHold) {
            adoptPendingAudioHold(trackId)
        }
        scheduleOverlayTimer(reset = false)
    }

    private fun handleOnForeground() {
        _state.update { it.copy(appVisible = true) }
        val cur = _state.value
        val allowed = videoLookupOnResumeAllowed(
            allowAutomatic = cur.allowBackgroundLookups,
            wantVideo = cur.wantVideo || cur.preferredMode == PreferredMediaMode.CLIP,
            videoOn = cur.clipOn,
            playerVisible = playerScreens > 0,
        )
        if (cur.audioBuffering || !allowed || cur.clipFailed) {
            syncClipWaitTimer()
            return
        }
        val actual = cur.activeMediaTrackKey
        if (actual.isNotBlank() && actual != cur.trackKey) {
            prepare(actual, cur.title, cur.artist, songDurationProvider())
        } else if ((cur.clipState is ClipState.Idle || (cur.clipState is ClipState.Searching && prepareJob?.isActive != true)) && cur.trackKey.isNotBlank()) {
            prepare(
                cur.trackKey,
                cur.title,
                cur.artist,
                cur.durationMs,
                forceRetry = cur.clipState is ClipState.Searching,
            )
        } else if (cur.clipOn) {
            (cur.clipState as? ClipState.Ready)?.let(::startIfEligible)
        } else {
            resumeWantedIfReady()
            syncDerivedPlayback()
        }
        syncClipWaitTimer()
    }

    private fun handleOnBackground() {
        clearWaitState()
        clearRetryInFlight()
        _state.update {
            it.copy(
                appVisible = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                clipStalled = false,
                clipRetrying = false,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
            )
        }
        setHushed(false)
        // BUG-8: Bump generation and drop stale in-flight job handles so fast foreground return
        // always starts a fresh live resolve instead of attaching to a superseded request.
        generation.incrementAndGet()
        prepareJob?.cancel()
        prepareJob = null
        prefetchJobs.values.forEach { it.cancel() }
        prefetchJobs.clear()
        prefetching.clear()
        refineJob?.cancel()
        refineJob = null
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        transientSurfaceStopJob?.cancel()
        transientSurfaceStopJob = null
        overlayTimerJob?.cancel()
        overlayTimerJob = null
        val hadPending = pendingAudioHoldTrackKey != null
        pendingAudioHoldTrackKey = null
        disarmBarrier(reason = "background", releaseHold = true, forceRelease = hadPending)
        resolver.discardRetained()
        playback.stop(clearMedia = true)
        if (_state.value.clipState is ClipState.Searching) {
            nextPrepareAt = 0L
            _state.update { it.copy(clipState = ClipState.Idle) }
        }
    }

    private fun handleClearSession() {
        prepareJob?.cancel()
        prefetchJobs.values.forEach { it.cancel() }
        refineJob?.cancel()
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        transientSurfaceStopJob?.cancel()
        transientSurfaceStopJob = null
        overlayTimerJob?.cancel()
        overlayTimerJob = null
        canvasCleanGraceJob?.cancel()
        canvasCleanGraceJob = null
        clearWaitState()
        clearRetryInFlight()
        lastErrorKind = ClipErrorKind.NONE
        val hadPending = pendingAudioHoldTrackKey != null
        pendingAudioHoldTrackKey = null
        disarmBarrier(reason = "clear_session", releaseHold = true, forceRelease = hadPending)
        settled = null
        errorRetryUsedFor = null; networkRetryCount = 0; pairedWaitTimeouts = 0
        failedUntil.clear()
        resolver.clearMemory()
        if (_state.value.clipOn) playback.onVideoModeActiveChanged(false)
        setHushed(false)
        playback.stop(clearMedia = true)
        _state.update {
            it.copy(
                trackKey = "",
                wantVideo = false,
                clipOn = false,
                fullscreen = false,
                qualityMenuVisible = false,
                canvasCleanRequested = false,
                aspectRatio = 16f / 9f,
                activeHeight = 0,
                availableHeights = emptyList(),
                videoDurationMs = 0L,
                clipAttemptGen = attemptGenCounter.incrementAndGet(),
                transitionGen = transitionGenCounter.incrementAndGet(),
                clipFailed = false,
                clipResolveFailed = false,
                clipRetrying = false,
                clipErrorKind = ClipErrorKind.NONE,
                clipErrorReason = null,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = false,
                clipStalled = false,
                clipState = ClipState.Idle,
            )
        }
    }

    private fun handleEnergyPolicyChanged() {
        val cur = _state.value
        playback.invalidateStreams(null)
        if (!cur.allowBackgroundLookups) {
            prefetchJobs.values.forEach { it.cancel() }
        }
        if (cur.clipOn && cur.appVisible) {
            (cur.clipState as? ClipState.Ready)?.let(::startIfEligible)
        } else if (!cur.allowBackgroundLookups) {
            playback.stop(clearMedia = true)
        }
    }

    private fun handleRetryClip() {
        val cur = _state.value
        if (cur.hasRemoteDevice || cur.dataSaverActive || !cur.musicVideoEnabled || cur.trackKey.isBlank()) return
        // Single-flight guard: ignore double taps while a retry attempt is already in progress.
        if (retryInFlight && retryInFlightTrack == cur.trackKey && retryInFlightGen == cur.clipAttemptGen) {
            return
        }
        val needRecreatePlayer = lastErrorKind == ClipErrorKind.DECODER || cur.clipErrorKind == ClipErrorKind.DECODER
        lastErrorKind = ClipErrorKind.NONE
        errorRetryUsedFor = null; networkRetryCount = 0; pairedWaitTimeouts = 0
        expectedSeekVideoMs = -1L
        prepareJob?.cancel()
        prepareJob = null
        refineJob?.cancel()
        refineJob = null
        clearWaitState()
        disarmBarrier(reason = "retry", releaseHold = true)

        val nextGen = attemptGenCounter.incrementAndGet()
        val nextTransition = transitionGenCounter.incrementAndGet()
        retryInFlight = true
        retryInFlightTrack = cur.trackKey
        retryInFlightGen = nextGen

        _state.update {
            it.copy(
                preferredMode = PreferredMediaMode.CLIP,
                wantVideo = true,
                clipAttemptGen = nextGen,
                transitionGen = nextTransition,
                clipFailed = false,
                clipResolveFailed = false,
                clipRetrying = true,
                clipErrorKind = ClipErrorKind.NONE,
                clipErrorReason = null,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = false,
                clipStalled = false,
            )
        }
        onPersistPreferredMode(PreferredMediaMode.CLIP)

        val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey }
        if (ready != null) {
            if (needRecreatePlayer) {
                playback.recreatePlayer()
            }
            playback.invalidateStreams(ready.videoUrl)
            if (cur.clipOn) {
                startIfEligible(ready)
                syncClipWaitTimer()
                scheduleOverlayTimer(reset = true)
            } else {
                // BUG-5: Reuse the single attempt generation minted above so double taps remain single-flight.
                setClipOnInternal(true, withHaptic = true, updateWant = true, bumpAttemptGen = false)
            }
        } else {
            // Works even when ClipState.Ready is absent: clear cooldown/cache miss and re-run search.
            failedUntil.remove(cur.trackKey)
            nextPrepareAt = 0L
            if (settled?.trackId == cur.trackKey) settled = null
            resolver.discardRetained()
            if (needRecreatePlayer) {
                playback.recreatePlayer()
            }
            prepare(cur.trackKey, cur.title, cur.artist, cur.durationMs, forceRetry = true)
            scheduleOverlayTimer(reset = true)
        }
    }

    private fun handleFirstFrameRendered(intent: MediaIntent.FirstFrameRendered) {
        val cur = _state.value
        if (!matchesBinding(
                cur = cur,
                trackId = intent.trackId,
                attemptGen = intent.attemptGen,
                quality = intent.quality,
                transitionGen = intent.transitionGen,
                surfaceGen = intent.surfaceGen,
                videoUrl = intent.videoUrl,
                requireSurface = true,
                requireClipOn = true,
            )
        ) {
            return
        }
        val requiredSeekPos = expectedSeekVideoMs
        if (requiredSeekPos >= 0L && intent.positionMs >= 0L &&
            kotlin.math.abs(intent.positionMs - requiredSeekPos) > 1_500L
        ) {
            return
        }
        expectedSeekVideoMs = -1L
        playback.logTelemetry("event=first_frame gen=${intent.attemptGen} surf=${cur.activeSurfaceGen} posMs=${intent.positionMs} t=${elapsedMs()}")
        confirmedFrame = ClipFrameReady(
            trackKey = intent.trackId,
            attemptGen = intent.attemptGen,
            videoUrl = intent.videoUrl,
            quality = intent.quality,
            transitionGen = intent.transitionGen ?: cur.transitionGen,
            surfaceGen = intent.surfaceGen ?: cur.activeSurfaceGen,
            positionMs = intent.positionMs,
        )
        clearRetryInFlight()
        clearWaitState()
        pairedWaitTimeouts = 0
        networkRetryCount = 0
        _state.update {
            it.copy(
                firstFrameRendered = true,
                firstFrameConfirmedSurfaceGen = cur.activeSurfaceGen,
                clipRetrying = false,
                clipErrorKind = ClipErrorKind.NONE,
                clipErrorReason = null,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                clipBuffering = cur.startBarrierState == StartBarrierState.WAITING &&
                    !playback.videoReadyToStart(cur.currentBinding),
                clipStalled = false,
            )
        }
        if (_state.value.startBarrierState == StartBarrierState.WAITING) {
            handleVideoReadyForBarrier(
                MediaIntent.VideoReadyForBarrier(
                    trackId = intent.trackId,
                    attemptGen = intent.attemptGen,
                    videoUrl = intent.videoUrl,
                    quality = intent.quality,
                    transitionGen = intent.transitionGen,
                    surfaceGen = intent.surfaceGen,
                )
            )
        }
        syncClipWaitTimer()
    }

    private fun handleSurfaceFrameUpdated(intent: MediaIntent.SurfaceFrameUpdated) {
        val cur = _state.value
        if (intent.surfaceGen <= 0L) return
        if (!matchesBinding(
                cur = cur,
                trackId = intent.trackId,
                attemptGen = intent.attemptGen,
                quality = intent.quality,
                transitionGen = intent.transitionGen,
                surfaceGen = intent.surfaceGen,
                videoUrl = intent.videoUrl,
                requireSurface = true,
                requireClipOn = true,
            )
        ) {
            return
        }
        val confirmsNow = intent.confirmFirstFrame && !cur.isFrameConfirmedForCurrentSurface
        if (confirmsNow) {
            handleFirstFrameRendered(MediaIntent.FirstFrameRendered(
                intent.attemptGen, intent.trackId, intent.videoUrl, intent.quality,
                intent.transitionGen, intent.surfaceGen, intent.positionMs,
            ))
            return
        }
        if (cur.isFrameConfirmedForCurrentSurface) {
            val shouldClearWait = !cur.clipBuffering
            if (waitDeadline.active) {
                waitFrameConfirmedAfterStart = true
            }
            val hadStatusFlags = cur.clipStalled || cur.clipRetrying || cur.clipLoadingIndicator || cur.clipTimeoutPrompt
            if (hadStatusFlags || (shouldClearWait && waitDeadline.active)) {
                if (shouldClearWait) {
                    clearWaitState()
                    pairedWaitTimeouts = 0
                    networkRetryCount = 0
                }
                clearRetryInFlight()
                if (hadStatusFlags) {
                    _state.update {
                        it.copy(
                            clipStalled = false,
                            clipRetrying = false,
                            clipLoadingIndicator = if (shouldClearWait) false else it.clipLoadingIndicator,
                            clipTimeoutPrompt = if (shouldClearWait) false else it.clipTimeoutPrompt,
                        )
                    }
                }
            }
        }
    }

    private fun handleClipPlaybackStateChanged(intent: MediaIntent.ClipPlaybackStateChanged) {
        val cur = _state.value
        if (!matchesBinding(
                cur = cur,
                trackId = intent.trackId,
                attemptGen = intent.attemptGen,
                quality = intent.quality,
                transitionGen = intent.transitionGen,
                surfaceGen = intent.surfaceGen,
                videoUrl = intent.videoUrl,
                requireSurface = false,
                requireClipOn = true,
            )
        ) {
            return
        }
        val frameConfirmed = cur.isFrameConfirmedForCurrentSurface
        val enteringOrContinuingWait = intent.buffering || (!intent.positionAdvancing && frameConfirmed)
        if (enteringOrContinuingWait && frameConfirmed) {
            waitStartedAfterFirstFrame = true
            waitFrameConfirmedAfterStart = false
        }
        // BUG-3: After first frame is confirmed, READY / positionAdvancing alone NEVER clears an active
        // stall/wait deadline — only a real new SurfaceFrameUpdated heartbeat clears it!
        val canClearAfterFirstFrame = !frameConfirmed || !waitStartedAfterFirstFrame || waitFrameConfirmedAfterStart
        val stalled = frameConfirmed && (
            (!intent.buffering && !intent.positionAdvancing) ||
                (!intent.buffering && !canClearAfterFirstFrame && (waitDeadline.active || cur.clipStalled || cur.clipBuffering))
            )
        val recovered = !intent.buffering && intent.positionAdvancing && frameConfirmed && canClearAfterFirstFrame
        if (recovered) {
            clearRetryInFlight()
            pairedWaitTimeouts = 0
            networkRetryCount = 0
        }
        _state.update {
            it.copy(
                clipBuffering = intent.buffering,
                clipStalled = stalled,
                clipRetrying = if (recovered) false else it.clipRetrying,
                clipLoadingIndicator = if (recovered) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (recovered) false else it.clipTimeoutPrompt,
            )
        }
        if (intent.buffering && frameConfirmed && cur.playing && !cur.clipTimeoutPrompt && pairedClip(cur)) {
            holdForVideo(_state.value)
        }
        // A paused preview may precede STATE_READY. Revisit only the matching frame,
        // without extending the audio deadline or relying on a second frame callback.
        if (!intent.buffering && cur.startBarrierState == StartBarrierState.WAITING &&
            barrier.audioReady && barrier.videoReady?.matches(cur) == true &&
            playback.videoReadyToStart(cur.currentBinding)
        ) completeBarrierRelease()
        if (recovered) {
            clearWaitState()
        }
        syncClipWaitTimer()
    }

    private fun syncClipWaitTimer() {
        val cur = _state.value
        val waitingForSurface = cur.playerScreenAttached &&
            !cur.lyricsVisible &&
            !cur.queueVisible &&
            cur.pageSettled &&
            (cur.surfaces <= 0 || !cur.activeSurfaceAvailable)
        val waitingWithSurface = cur.surfaces > 0 &&
            cur.activeSurfaceAvailable &&
            (!cur.isFrameConfirmedForCurrentSurface || cur.clipBuffering || cur.clipStalled || cur.clipRetrying)
        val waiting = cur.clipOn &&
            cur.appVisible &&
            (cur.playing || (cur.playIntent && cur.startBarrierState == StartBarrierState.WAITING && barrier.audioHeld)) &&
            !cur.audioBuffering &&
            !cur.hasRemoteDevice &&
            !cur.adPlaying &&
            !cur.clipFailed &&
            !cur.clipTimeoutPrompt &&
            (waitingWithSurface || waitingForSurface)
        if (!waiting) {
            clearWaitState()
            // BUG-9: Stopping/recomputing the wait timer MUST NOT clear clipTimeoutPrompt!
            // Network/environment changes never prove video recovery.
            if (cur.clipLoadingIndicator) {
                _state.update { it.copy(clipLoadingIndicator = false) }
            }
            return
        }
        val reason = when {
            cur.clipRetrying -> ClipWaitReason.RECOVERING
            waitingForSurface -> ClipWaitReason.SURFACE
            !cur.isFrameConfirmedForCurrentSurface -> ClipWaitReason.FIRST_FRAME
            cur.clipBuffering -> ClipWaitReason.BUFFERING
            else -> ClipWaitReason.STALLED
        }
        if (cur.isFrameConfirmedForCurrentSurface && !waitStartedAfterFirstFrame) {
            waitStartedAfterFirstFrame = true
            waitFrameConfirmedAfterStart = false
        }
        val episodeKey = nextWaitEpisodeKey(cur)
        val nowMs = elapsedMs()
        val startedNew = waitDeadline.startOrKeep(nowMs, stallTimeoutMs, episodeKey, reason)
        if (!startedNew) {
            // Same episode: buffering -> ready -> buffering jitter MUST NEVER reset or extend the 10s deadline.
            if (waitDeadline.isExpired(nowMs)) {
                fireWaitTimeout(cur.clipAttemptGen, cur.trackKey)
                return
            }
            if (clipWaitJob?.isActive == true) {
                return
            }
        }
        clipWaitJob?.cancel()
        val expectedGen = cur.clipAttemptGen
        val expectedTrack = cur.trackKey
        val expectedTransition = cur.transitionGen
        val alreadyElapsed = waitDeadline.elapsedSinceStartMs(nowMs)
        val initialSpinnerDelay = (loadingIndicatorDelayMs - alreadyElapsed).coerceAtLeast(0L)
        clipWaitJob = scope.launch {
            if (initialSpinnerDelay > 0L) delayFn(initialSpinnerDelay)
            val mid = _state.value
            if (mid.clipAttemptGen != expectedGen || mid.transitionGen != expectedTransition ||
                mid.trackKey != expectedTrack || !mid.clipOn || mid.clipFailed || !waitDeadline.active ||
                waitDeadline.episodeKey != episodeKey
            ) {
                return@launch
            }
            val midWaitingForSurface = mid.playerScreenAttached && !mid.lyricsVisible && !mid.queueVisible &&
                mid.pageSettled && (mid.surfaces <= 0 || !mid.activeSurfaceAvailable)
            val midWaitingWithSurface = mid.surfaces > 0 && mid.activeSurfaceAvailable &&
                (!mid.isFrameConfirmedForCurrentSurface || mid.clipBuffering || mid.clipStalled || mid.clipRetrying)
            if (midWaitingWithSurface || midWaitingForSurface) {
                _state.update { it.copy(clipLoadingIndicator = true) }
            }
            val elapsedAtMid = waitDeadline.elapsedSinceStartMs(elapsedMs()).coerceAtLeast(loadingIndicatorDelayMs)
            val remaining = (stallTimeoutMs - elapsedAtMid).coerceAtLeast(0L)
            if (remaining > 0L) delayFn(remaining)
            val end = _state.value
            if (end.clipAttemptGen != expectedGen || end.transitionGen != expectedTransition ||
                end.trackKey != expectedTrack || !end.clipOn || end.clipFailed || !waitDeadline.active ||
                waitDeadline.episodeKey != episodeKey
            ) {
                return@launch
            }
            val endWaitingForSurface = end.playerScreenAttached && !end.lyricsVisible && !end.queueVisible &&
                end.pageSettled && (end.surfaces <= 0 || !end.activeSurfaceAvailable)
            val endWaitingWithSurface = end.surfaces > 0 && end.activeSurfaceAvailable &&
                (!end.isFrameConfirmedForCurrentSurface || end.clipBuffering || end.clipStalled || end.clipRetrying)
            if ((end.playing || (end.playIntent && end.startBarrierState == StartBarrierState.WAITING && barrier.audioHeld)) &&
                end.appVisible && !end.audioBuffering &&
                !end.hasRemoteDevice && !end.adPlaying &&
                (endWaitingWithSurface || endWaitingForSurface)
            ) {
                fireWaitTimeout(expectedGen, expectedTrack)
            }
        }
    }

    // A missing surface or a slow decoder needs a different remedy from a stalled HTTP load.
    // Share the existing per-track retry budget with actual player errors.
    private fun retryEmptyFirstFrame(end: MediaSessionState): Boolean {
        val ready = end.clipState as? ClipState.Ready ?: return false
        if (!end.clipOn || !end.appVisible || !end.playIntent || end.hasRemoteDevice ||
            !end.activeSurfaceAvailable || end.isFrameConfirmedForCurrentSurface ||
            end.clipRetrying || errorRetryUsedFor == end.trackKey || ready.trackId != end.trackKey ||
            !playback.waitingForVideoData(currentBinding())) return false
        playback.logTelemetry("event=empty_video_retry gen=${end.clipAttemptGen} t=${elapsedMs()}")
        handleVideoPlaybackError(
            end.trackKey, ready.videoUrl, end.clipAttemptGen, end.selectedQuality, end.transitionGen,
            end.activeSurfaceGen.takeIf { it > 0L }, ClipErrorKind.TIMEOUT,
        )
        return true
    }

    private fun fireWaitTimeout(expectedGen: Long, expectedTrack: String) {
        val end = _state.value
        if (end.clipAttemptGen != expectedGen || end.trackKey != expectedTrack || !end.clipOn || end.clipFailed) return
        val reasonTag = waitDeadline.reason.name.lowercase()
        expectedSeekVideoMs = -1L
        clearWaitState()
        clearRetryInFlight()
        lastErrorKind = ClipErrorKind.TIMEOUT
        onMarkFault("clip_timeout_$reasonTag")
        if (retryEmptyFirstFrame(end)) return
        if (pairedClip(end)) {
            // Do not tear down a slow transfer on the first deadline.
            // A frozen renderer gets a fresh attempt; repeated timeouts stop both clocks deterministically
            // with an inline error message (no popup Retry/Audio buttons).
            if (end.clipStalled && !end.clipBuffering && !end.clipRetrying && errorRetryUsedFor != end.trackKey) {
                val ready = end.clipState as? ClipState.Ready ?: return
                handleVideoPlaybackError(end.trackKey, ready.videoUrl, end.clipAttemptGen, end.selectedQuality,
                    end.transitionGen, end.activeSurfaceGen.takeIf { it > 0L }, ClipErrorKind.TIMEOUT)
            } else if (++pairedWaitTimeouts >= 2) {
                // Keep audio playing autonomously when video repeatedly fails to load.
                disarmBarrier(reason = "paired_wait_timeout", releaseHold = true, forceRelease = true)
                clearWaitState()
                clearRetryInFlight()
                setHushed(false)
                refineJob?.cancel()
                playback.stop(clearMedia = playback.isUnifiedLocalPlayer(end.trackKey))
                playback.onVideoModeActiveChanged(false)
                _state.update {
                    it.copy(
                        clipOn = false,
                        fullscreen = false,
                        qualityMenuVisible = false,
                        clipFailed = true,
                        clipRetrying = false,
                        clipErrorKind = ClipErrorKind.TIMEOUT,
                        clipErrorReason = "Не удалось загрузить клип",
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = false,
                        firstFrameRendered = false,
                        firstFrameConfirmedSurfaceGen = 0L,
                        clipBuffering = false,
                        clipStalled = false,
                    )
                }
                scheduleOverlayTimer(reset = false)
                onLogWarning("Paired video clip timed out after bounded wait; audio continues", null)
            } else {
                _state.update { it.copy(clipLoadingIndicator = true, clipTimeoutPrompt = false) }
                syncClipWaitTimer()
            }
            return
        }
        if (_state.value.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld) {
            disarmBarrier(reason = "wait_timeout", releaseHold = true)
        }
        _state.update {
            it.copy(
                clipLoadingIndicator = false,
                clipTimeoutPrompt = true,
                clipRetrying = false,
                clipErrorKind = ClipErrorKind.TIMEOUT,
                clipErrorReason = "Клип не отвечает",
            )
        }
    }

    private fun handleVideoMetricsChanged(intent: MediaIntent.VideoMetricsChanged) {
        val cur = _state.value
        val hasBindingField = intent.trackId != null ||
            intent.attemptGen != null ||
            intent.quality != null ||
            intent.transitionGen != null ||
            intent.surfaceGen != null
        if (hasBindingField) {
            if (!matchesBinding(
                    cur = cur,
                    trackId = intent.trackId ?: cur.trackKey,
                    attemptGen = intent.attemptGen,
                    quality = intent.quality,
                    transitionGen = intent.transitionGen,
                    surfaceGen = intent.surfaceGen,
                    requireSurface = false,
                    requireClipOn = false,
                )
            ) {
                return
            }
        }
        _state.update {
            it.copy(
                aspectRatio = intent.aspectRatio ?: it.aspectRatio,
                videoDurationMs = intent.videoDurationMs ?: it.videoDurationMs,
                activeHeight = intent.activeHeight ?: it.activeHeight,
                availableHeights = intent.availableHeights ?: it.availableHeights,
            )
        }
    }

    private fun handleVideoPlaybackError(
        trackId: String,
        videoUrl: String,
        attemptGen: Long? = null,
        quality: ClipQuality? = null,
        transitionGen: Long? = null,
        surfaceGen: Long? = null,
        errorKind: ClipErrorKind = ClipErrorKind.PLAYBACK,
        reason: String? = null,
        deliveryBps: Long? = null,
    ) {
        val cur = _state.value
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf {
            it.trackId == trackId && it.videoUrl == videoUrl
        } ?: return
        if (!matchesBinding(
                cur = cur,
                trackId = trackId,
                attemptGen = attemptGen,
                quality = quality,
                transitionGen = transitionGen,
                surfaceGen = surfaceGen,
                videoUrl = videoUrl,
                requireSurface = false,
                requireClipOn = false,
            )
        ) {
            return
        }
        lastErrorKind = errorKind
        playback.invalidateStreams(videoUrl)
        if (errorKind == ClipErrorKind.DECODER) {
            onMarkFault("clip_decoder_error")
            playback.recreatePlayer()
        }
        // An explicit refusal (e.g. sign-in required) cannot be resolved by refreshing a URL.
        val waitForNetwork = errorKind == ClipErrorKind.NETWORK && pairedClip(cur) &&
            errorRetryUsedFor == trackId && networkRetryCount < 3
        val isSignInRefusal = errorKind == ClipErrorKind.SIGN_IN_REQUIRED
        if (isSignInRefusal || errorKind == ClipErrorKind.UNAVAILABLE || (errorRetryUsedFor == trackId && !waitForNetwork)) {
            // In a visible local clip (or on an explicit sign-in refusal for selected clip intent),
            // a definitive failure stops both clocks regardless of whether pageSettled/surface arrived.
            val clipIntent = cur.trackKey.startsWith("ytm:") &&
                (cur.clipOn || cur.wantVideo || cur.preferredMode == PreferredMediaMode.CLIP) &&
                cur.playIntent && cur.appVisible && !cur.adPlaying
            val stopPair = !cur.audioAudiblyStartedForTrack && (pairedClip(cur) || (isSignInRefusal && clipIntent)) && playback.ownsLocalAudio(trackId)
            if (stopPair) {
                pendingAudioHoldTrackKey = null
                barrier.audioHeld = false
                _state.update { it.copy(playing = false, playIntent = false) }
            }
            disarmBarrier(reason = "video_error", releaseHold = !stopPair, forceRelease = !stopPair)
            clearWaitState()
            clearRetryInFlight()
            if (cur.clipOn || (isSignInRefusal && clipIntent)) {
                setHushed(false)
                refineJob?.cancel()
                playback.stop(clearMedia = false)
                playback.onVideoModeActiveChanged(false)
                _state.update {
                    it.copy(
                        clipOn = false,
                        fullscreen = false,
                        qualityMenuVisible = false,
                        clipFailed = true,
                        clipRetrying = false,
                        clipErrorKind = errorKind,
                        clipErrorReason = reason ?: if (isSignInRefusal) "YouTube просит подтвердить, что вы не робот" else "Не удалось воспроизвести клип",
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = false,
                        firstFrameRendered = false,
                        firstFrameConfirmedSurfaceGen = 0L,
                        clipBuffering = false,
                        clipStalled = false,
                    )
                }
                scheduleOverlayTimer(reset = false)
                if (stopPair) playback.pauseFailedClip(trackId, signInRequired = isSignInRefusal)
                onLogWarning("Video clip failed after retry, kind=$errorKind pausedPair=$stopPair", null)
            } else {
                nextPrepareAt = elapsedMs() + failureCooldownMs
                markFailed(trackId)
                if (settled?.trackId == trackId) settled = SettledTrack(trackId, nextPrepareAt)
                _state.update {
                    it.copy(
                        clipState = ClipState.Idle,
                        clipFailed = false,
                        clipRetrying = false,
                        clipErrorKind = errorKind,
                        clipErrorReason = reason,
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = false,
                        firstFrameRendered = false,
                        firstFrameConfirmedSurfaceGen = 0L,
                        clipBuffering = false,
                        clipStalled = false,
                    )
                }
                onLogWarning("Video warm stream failed for $trackId after retry", null)
            }
            return
        }
        if (pairedClip(cur)) {
            barrier.videoReady = null
        } else if (cur.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld) {
            disarmBarrier(reason = "video_error_retrying", releaseHold = true)
        }
        errorRetryUsedFor = trackId
        val retryGen = attemptGenCounter.incrementAndGet()
        val retryQuality = cur.selectedQuality
        _state.update {
            it.copy(
                clipAttemptGen = retryGen,
                clipRetrying = true,
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = true,
                clipStalled = false,
                clipTimeoutPrompt = false,
            )
        }
        if (waitForNetwork) {
            networkRetryCount++
            // Media3 already exhausted its transport retries. Keep both clocks stopped for bounded retries.
            // A new attempt, track, pause or closed player invalidates this delayed restart.
            scope.launch {
                delayFn(3_000L)
                val now = _state.value
                if (now.trackKey == trackId && now.clipAttemptGen == retryGen && now.clipRetrying &&
                    now.selectedQuality == retryQuality && pairedClip(now)
                ) startIfEligible(ready)
            }
            syncClipWaitTimer()
            return
        }
        playback.retryVideo(videoUrl, retryQuality, deliveryBps?.takeIf { retryQuality == ClipQuality.AUTO }) {
            val now = _state.value
            if (now.trackKey == trackId && now.clipAttemptGen == retryGen &&
                now.selectedQuality == retryQuality && !now.clipFailed
            ) {
                if (now.clipOn) startIfEligible(ready)
                else warmIfEligible()
            }
        }
        syncClipWaitTimer()
    }

    private fun handleSeekClip(videoMs: Long) {
        val map = _state.value.activeTimeMap
        val songDuration = songDurationProvider()
        val songTarget = if (map == null) videoMs else map.toSong(videoMs).coerceIn(0L, songDuration)
        confirmedFrame = null
        expectedSeekVideoMs = videoMs.coerceAtLeast(0L)
        _state.update {
            it.copy(
                firstFrameRendered = false,
                firstFrameConfirmedSurfaceGen = 0L,
                clipBuffering = it.clipOn,
            )
        }
        onSeekSong(songTarget)
        if (map != null) {
            playback.seekToVideo(videoMs)
        }
    }

    private fun resumeWantedIfReady() {
        val cur = _state.value
        val wanted = cur.wantVideo || cur.preferredMode == PreferredMediaMode.CLIP
        if (wanted && !cur.clipOn && !cur.clipFailed && !cur.hasRemoteDevice && cur.musicVideoEnabled && !cur.dataSaverActive) {
            if (cur.clipState is ClipState.Ready) {
                setClipOnInternal(true, withHaptic = false)
            }
        }
    }

    private fun warmIfEligible() {
        val cur = _state.value
        val ready = cur.clipState as? ClipState.Ready ?: return
        if (cur.clipOn || cur.clipFailed || cur.hasRemoteDevice || !cur.allowBackgroundLookups || !cur.appVisible || ready.trackId != cur.trackKey) {
            return
        }
        playback.warm(ready, cur.selectedQuality, songPositionProvider())
    }

    private fun startIfEligible(ready: ClipState.Ready) {
        val cur = _state.value
        if (!cur.appVisible || !cur.clipOn || ready.trackId != cur.trackKey || cur.hasRemoteDevice) return
        ensurePairedClipAudioHold(cur, "start_eligible")
        playback.start(
            ready = ready,
            quality = cur.selectedQuality,
            clipSound = cur.clipSound,
            songPositionMs = songPositionProvider(),
            playing = cur.playing,
            buffering = cur.audioBuffering,
        )
        ensureRefinementIfEligible(ready)
    }

    private fun ensureRefinementIfEligible(s: ClipState.Ready) {
        val cur = _state.value
        val current = cur.clipState as? ClipState.Ready ?: return
        if (current.trackId != s.trackId || current.videoUrl != s.videoUrl || current.mapComplete) return
        if (s.mapComplete || !cur.clipOn || !cur.playing || cur.audioBuffering || !cur.appVisible || cur.surfaces <= 0 || cur.hasRemoteDevice || refineJob?.isActive == true) {
            return
        }
        val request = generation.get()
        val title = cur.title
        val artist = cur.artist
        val duration = cur.durationMs
        refineJob = scope.launch {
            val result = resolver.refine(s, title, artist, duration) ?: return@launch
            val latest = _state.value.clipState as? ClipState.Ready
            if (generation.get() == request && latest?.trackId == s.trackId && latest.videoUrl == s.videoUrl) {
                _state.update { it.copy(clipState = result) }
            }
        }
    }

    private fun setHushed(on: Boolean) {
        val trackKey = _state.value.activeMediaTrackKey.ifBlank { _state.value.trackKey }
        if (!hushState.transition(on, trackKey)) return
        _state.update { it.copy(hushed = hushState.hushed) }
        playback.applyHush(hushState.hushWanted)
    }

    private fun canArmBarrier(cur: MediaSessionState): Boolean =
        (cur.wantVideo || cur.preferredMode == PreferredMediaMode.CLIP) &&
            cur.appVisible &&
            cur.playerScreenAttached &&
            cur.playIntent &&
            !cur.hasRemoteDevice &&
            !cur.adPlaying &&
            !cur.dataSaverActive &&
            cur.musicVideoEnabled &&
            !cur.audioAudiblyStartedForTrack &&
            cur.startBarrierState == StartBarrierState.INACTIVE &&
            cur.clipState !is ClipState.Unavailable &&
            !cur.clipFailed &&
            !cur.clipResolveFailed

    private fun handleSetAudioStarving(starving: Boolean) {
        audioStarving = starving
        if (starving) {
            val activeTrack = _state.value.trackKey
            prefetchJobs.entries.removeAll { (id, job) ->
                if (id != activeTrack) {
                    job.cancel()
                    prefetching.remove(id)
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun adoptPendingAudioHold(trackId: String) {
        val cur = _state.value
        if (trackId != cur.trackKey) return
        barrier.audioHeld = true
        barrier.trackKey = trackId
        if (!canArmBarrier(cur)) {
            disarmBarrier(reason = "pending_hold_ineligible", releaseHold = true, forceRelease = true)
            return
        }
        armBarrierIfEligible(trackId)
    }

    private fun armBarrierIfEligible(trackId: String) {
        val cur = _state.value
        if (trackId != cur.trackKey) return
        if (!canArmBarrier(cur)) return
        beginBarrier(cur)
    }

    // Only the visible local YTM player owns both clocks. Spotify, background audio
    // and speculative video matches must not acquire a mid-track audio hold.
    private fun pairedClip(s: MediaSessionState): Boolean =
        s.trackKey.startsWith("ytm:") && s.playIntent && s.appVisible && s.playerScreenAttached &&
            !s.adPlaying && (s.showPortraitVideoSurface || s.showFullscreenOverlay)

    // Visible YTM clip intent before pageSettled/surface has completed layout.
    private fun pairedClipIntent(s: MediaSessionState): Boolean =
        s.trackKey.startsWith("ytm:") && s.playIntent && s.appVisible && s.playerScreenAttached &&
            !s.adPlaying && !s.lyricsVisible && !s.queueVisible &&
            !s.hasRemoteDevice && !s.dataSaverActive && s.musicVideoEnabled &&
            (s.wantVideo || s.preferredMode == PreferredMediaMode.CLIP || s.clipOn) &&
            !s.clipFailed && !s.clipResolveFailed && s.clipState !is ClipState.Unavailable

    private fun ensurePairedClipAudioHold(cur: MediaSessionState, reason: String) {
        if (!pairedClipIntent(cur) || cur.clipState !is ClipState.Ready) return
        if (playback.isUnifiedLocalPlayer(cur.trackKey)) return
        if (cur.isFrameConfirmedForCurrentSurface) return
        if (cur.startBarrierState == StartBarrierState.WAITING || cur.startBarrierState == StartBarrierState.RELEASED) return
        if (!playback.ownsLocalAudio(cur.trackKey)) return
        // Never interrupt audio that is already playing when attaching PlayerScreen or changing UI flags.
        if (cur.playing || cur.audioAudiblyStartedForTrack || songPositionProvider() > 0L) return
        beginBarrier(cur)
        barrier.audioReady = true
        barrier.audioHeld = true
        playback.logTelemetry("event=paired_hold reason=$reason gen=${cur.clipAttemptGen} posMs=${songPositionProvider()}")
        playback.setAudioStartHold(true)
    }

    private fun holdForVideo(cur: MediaSessionState) {
        if (!pairedClip(cur) || cur.startBarrierState == StartBarrierState.WAITING) return
        if (playback.isUnifiedLocalPlayer(cur.trackKey)) return
        // The mini player can start from cache before the sheet attaches. Its initial
        // isPlaying event at 0 ms need not be followed by a FirstAudioAdvance event.
        if (!playback.ownsLocalAudio(cur.trackKey)) return
        if (!cur.audioAudiblyStartedForTrack && cur.startBarrierState != StartBarrierState.RELEASED &&
            songPositionProvider() <= 0L) return
        beginBarrier(cur)
        barrier.audioReady = true
        barrier.audioHeld = true
        playback.logTelemetry("event=paired_buffer gen=${cur.clipAttemptGen} posMs=${songPositionProvider()}")
        playback.setAudioStartHold(true)
    }

    private fun beginBarrier(cur: MediaSessionState) {
        val trackId = cur.trackKey
        val newBarrierId = barrierIdCounter.incrementAndGet()
        activeBarrierId = newBarrierId
        barrier.trackKey = trackId
        barrier.audioReady = false
        // Keep an already confirmed frame for this exact binding: paused first frames satisfy the
        // audio-ready and READY checks without waiting for a second frame.
        barrier.videoReady = confirmedFrame?.takeIf { cur.isFrameConfirmedForCurrentSurface && it.matches(cur) }
        barrier.startMs = elapsedMs()
        _state.update { it.copy(startBarrierState = StartBarrierState.WAITING, clipLoadingIndicator = true, clipTimeoutPrompt = false) }
        playback.logTelemetry("event=barrier_armed barrierId=$newBarrierId gen=${cur.clipAttemptGen} t=${barrier.startMs}")
    }

    private fun handleAudioHoldRequested(intent: MediaIntent.AudioHoldRequested) {
        val cur = _state.value
        if (intent.mediaKey.isNotBlank() && intent.mediaKey != cur.trackKey) {
            // Session has not transitioned to the next track yet: remember the hold so
            // resetForTrack(mediaKey) adopts it cleanly without disarming or re-entering.
            pendingAudioHoldTrackKey = intent.mediaKey
            return
        }
        val effectiveTrack = intent.mediaKey.ifBlank { cur.trackKey }
        // Idempotent & re-entrancy-safe: confirm hold on the active barrier without disarming.
        if (cur.startBarrierState == StartBarrierState.WAITING && barrier.trackKey == effectiveTrack) {
            barrier.audioHeld = true
            return
        }
        if (cur.startBarrierState == StartBarrierState.RELEASED && barrier.trackKey == effectiveTrack) {
            disarmBarrier(reason = "hold_after_release", releaseHold = true, forceRelease = true)
            return
        }
        barrier.audioHeld = true
        barrier.trackKey = effectiveTrack
        if (!canArmBarrier(cur)) {
            disarmBarrier(reason = "hold_ineligible", releaseHold = true, forceRelease = true)
            return
        }
        armBarrierIfEligible(effectiveTrack)
    }

    private fun handleAudioReadyForBarrier(intent: MediaIntent.AudioReadyForBarrier) {
        val cur = _state.value
        if (intent.trackId != cur.trackKey) return
        if (cur.startBarrierState == StartBarrierState.RELEASED) return
        if (cur.startBarrierState == StartBarrierState.INACTIVE && intent.attemptGen != cur.clipAttemptGen) return
        if (cur.startBarrierState == StartBarrierState.INACTIVE) {
            armBarrierIfEligible(intent.trackId)
        }
        if (_state.value.startBarrierState != StartBarrierState.WAITING || barrier.trackKey != intent.trackId) {
            // BUG-1: If LocalPlayer already held audio before the clip became Unavailable/failed/ineligible,
            // release the hold explicitly so playback never remains stuck in silence until manual Play.
            if (barrier.audioHeld || cur.clipState is ClipState.Unavailable || cur.clipFailed || cur.clipResolveFailed) {
                disarmBarrier(reason = "barrier_ineligible_at_audio_ready", releaseHold = true, forceRelease = true)
            }
            return
        }
        barrier.audioReady = true
        playback.logTelemetry("event=audio_ready barrierId=$activeBarrierId gen=${intent.attemptGen} t=${elapsedMs()}")
        // A buffering/stalled tagged player has no valid frame yet; buffering=false re-runs this release path.
        if (!cur.clipBuffering && barrier.videoReady?.matches(_state.value) == true && playback.videoReadyToStart(currentBinding())) {
            completeBarrierRelease()
            return
        }
        if (!barrier.audioHeld) {
            barrier.audioHeld = true
            playback.setAudioStartHold(true)
        }
        val ready = _state.value.clipState as? ClipState.Ready
        if (ready != null && ready.trackId == intent.trackId && barrier.videoReady?.matches(_state.value) != true) {
            playback.prepareBarrierVideo(ready, _state.value.selectedQuality, _state.value.clipSound, songPositionProvider())
        }
        if (_state.value.startBarrierState != StartBarrierState.WAITING) return
        if (barrierTimeoutJob?.isActive != true) {
            val expectedBarrierId = activeBarrierId
            val expectedTrack = intent.trackId
            barrier.startMs = elapsedMs()
            barrierTimeoutJob = scope.launch {
                delayFn(startBarrierTimeoutMs)
                val end = _state.value
                if (end.startBarrierState != StartBarrierState.WAITING ||
                    activeBarrierId != expectedBarrierId ||
                    expectedBarrierId == 0L ||
                    barrier.trackKey != expectedTrack
                ) return@launch
                playback.logTelemetry("event=barrier_timeout barrierId=$expectedBarrierId gen=${end.clipAttemptGen} dt=${elapsedMs() - barrier.startMs}")
                onMarkFault("clip_barrier_timeout")
                expectedSeekVideoMs = -1L
                barrierTimeoutJob = null
                barrierIdCounter.incrementAndGet()
                activeBarrierId = 0L
                barrier.audioReady = false
                barrier.videoReady = null
                _state.update {
                    it.copy(
                        startBarrierState = StartBarrierState.RELEASED,
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = true,
                    )
                }
                if (barrier.audioHeld) {
                    barrier.audioHeld = false
                    playback.setAudioStartHold(false)
                }
                val released = _state.value
                if (released.trackKey == expectedTrack && released.clipAttemptGen == end.clipAttemptGen) {
                    retryEmptyFirstFrame(released)
                }
            }
        }
    }

    private fun handleVideoReadyForBarrier(intent: MediaIntent.VideoReadyForBarrier) {
        val cur = _state.value
        if (!matchesBinding(
                cur = cur,
                trackId = intent.trackId,
                attemptGen = intent.attemptGen,
                quality = intent.quality,
                transitionGen = intent.transitionGen,
                surfaceGen = intent.surfaceGen,
                videoUrl = intent.videoUrl,
                requireSurface = false,
                requireClipOn = false,
            ) || cur.startBarrierState == StartBarrierState.RELEASED
        ) return
        if (cur.startBarrierState == StartBarrierState.INACTIVE) {
            if (!cur.playing) return
            armBarrierIfEligible(intent.trackId)
        }
        if (_state.value.startBarrierState != StartBarrierState.WAITING) return
        val frame = ClipFrameReady(
            intent.trackId, intent.attemptGen, intent.videoUrl, intent.quality,
            intent.transitionGen ?: cur.transitionGen, intent.surfaceGen ?: 0L,
        )
        if (!frame.matches(cur)) return
        barrier.videoReady = frame
        playback.logTelemetry("event=video_frame barrierId=$activeBarrierId gen=${intent.attemptGen} t=${elapsedMs()}")
        if (barrier.audioReady && playback.videoReadyToStart(currentBinding())) {
            completeBarrierRelease()
        }
    }

    private fun completeBarrierRelease() {
        val cur = _state.value
        val ready = cur.clipState as? ClipState.Ready ?: run {
            disarmBarrier(reason = "no_ready_clip", releaseHold = true)
            return
        }
        barrier.videoReady = null
        val releasedBarrierId = activeBarrierId
        barrierTimeoutJob?.cancel()
        barrierTimeoutJob = null
        barrierIdCounter.incrementAndGet()
        activeBarrierId = 0L
        val pos = songPositionProvider()
        val hasConfirmedSurface = cur.surfaces > 0 && cur.activeSurfaceAvailable
        playback.logTelemetry("event=barrier_release barrierId=$releasedBarrierId gen=${cur.clipAttemptGen} dt=${elapsedMs() - barrier.startMs} posMs=$pos")
        _state.update {
            it.copy(
                startBarrierState = StartBarrierState.RELEASED,
                clipBuffering = false,
                clipStalled = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = hasConfirmedSurface,
                firstFrameConfirmedSurfaceGen = if (hasConfirmedSurface) cur.activeSurfaceGen else 0L,
                audioAudiblyStartedForTrack = true,
            )
        }
        clearWaitState()
        playback.releaseBarrierStart(ready, cur.selectedQuality, cur.clipSound, pos)
        // releaseBarrierStart may itself seek and synchronously report BUFFERING.
        if (barrier.audioHeld && _state.value.startBarrierState == StartBarrierState.RELEASED) {
            barrier.audioHeld = false
            playback.setAudioStartHold(false)
        }
    }

    private fun disarmBarrier(reason: String, releaseHold: Boolean, forceRelease: Boolean = false) {
        val hadState = _state.value.startBarrierState == StartBarrierState.WAITING ||
            barrier.audioHeld ||
            barrierTimeoutJob != null ||
            activeBarrierId != 0L
        barrierTimeoutJob?.cancel()
        barrierTimeoutJob = null
        barrierIdCounter.incrementAndGet()
        activeBarrierId = 0L
        barrier.audioReady = false
        barrier.videoReady = null
        if (_state.value.startBarrierState == StartBarrierState.WAITING) {
            barrier.trackKey = ""
            _state.update { it.copy(startBarrierState = StartBarrierState.INACTIVE, clipLoadingIndicator = false) }
        } else if (reason != "hold_after_release" && _state.value.startBarrierState == StartBarrierState.INACTIVE) {
            barrier.trackKey = ""
        }
        if (releaseHold && (barrier.audioHeld || forceRelease)) {
            barrier.audioHeld = false
            playback.setAudioStartHold(false)
        }
        if (hadState) {
            playback.logTelemetry("event=barrier_disarm reason=$reason t=${elapsedMs()}")
        }
    }

    private fun handlePlayIntentChanged(intent: MediaIntent.PlayIntentChanged) {
        if (intent.trackId.isNotBlank() && intent.trackId != _state.value.trackKey) return
        _state.update { it.copy(playIntent = intent.playIntent) }
        val cur = _state.value
        if (intent.playIntent && (cur.clipBuffering || cur.clipRetrying)) {
            if (!cur.audioAudiblyStartedForTrack) {
                ensurePairedClipAudioHold(cur, "play_intent")
            }
            if (cur.clipRetrying && pairedClip(cur)) (cur.clipState as? ClipState.Ready)?.let(::startIfEligible)
        }
        if (!intent.playIntent && (_state.value.startBarrierState == StartBarrierState.WAITING || barrier.audioHeld || pendingAudioHoldTrackKey != null)) {
            // LocalPlayer.pause already clears the hold. A normal release would request play.
            pendingAudioHoldTrackKey = null
            barrier.audioHeld = false
            disarmBarrier(reason = "play_intent_false", releaseHold = false)
        }
    }

    private fun handleFirstAudioAdvance(intent: MediaIntent.FirstAudioAdvance) {
        if (intent.trackId != _state.value.trackKey) return
        if (!_state.value.audioAudiblyStartedForTrack) {
            playback.logTelemetry("event=first_audio_advance posMs=${intent.positionMs} t=${elapsedMs()}")
            _state.update { it.copy(audioAudiblyStartedForTrack = true) }
        }
    }

    private fun markFailed(trackId: String) {
        val now = elapsedMs()
        failedUntil.values.removeAll { it <= now }
        failedUntil[trackId] = now + failureCooldownMs
    }

    private companion object {
        const val MINIMIZE_WARM_HOLD_MS = 12_000L
    }
}
