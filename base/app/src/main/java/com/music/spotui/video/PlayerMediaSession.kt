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
    val clipFailed: Boolean = false,
    val clipLoadingIndicator: Boolean = false,
    val clipTimeoutPrompt: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val clipBuffering: Boolean = false,
    val clipStalled: Boolean = false,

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
     * True iff an official music video clip is actively visible (portrait or fullscreen) while
     * playing (excluding Canvas, previews, pauses, buffering, remote playback, and backgrounded UI).
     */
    val isVisibleOfficialClipPlaying: Boolean
        get() = effectiveIsClip &&
            clipOn &&
            playing &&
            !audioBuffering &&
            !adPlaying &&
            !hasRemoteDevice &&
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
    ) : MediaIntent
    data class ClipPlaybackStateChanged(
        val attemptGen: Long,
        val trackId: String,
        val videoUrl: String,
        val quality: ClipQuality,
        val buffering: Boolean,
        val positionAdvancing: Boolean = true,
    ) : MediaIntent
    data class VideoMetricsChanged(
        val aspectRatio: Float? = null,
        val videoDurationMs: Long? = null,
        val activeHeight: Int? = null,
        val availableHeights: List<Int>? = null,
        val attemptGen: Long? = null,
        val quality: ClipQuality? = null,
    ) : MediaIntent
    data class VideoPlaybackError(
        val trackId: String,
        val videoUrl: String,
        val attemptGen: Long? = null,
        val quality: ClipQuality? = null,
    ) : MediaIntent
    data class SeekClip(val videoMs: Long) : MediaIntent
    data object OnEnergyPolicyChanged : MediaIntent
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
    private val failureCooldownMs: Long = 30_000L,
    private val loadingIndicatorDelayMs: Long = 500L,
    private val stallTimeoutMs: Long = 10_000L,
    private val onPersistPreferredMode: (PreferredMediaMode) -> Unit = {},
    private val onPersistClipQuality: (ClipQuality) -> Unit = {},
    private val onPersistClipSound: (Boolean) -> Unit = {},
    private val onSeekSong: (Long) -> Unit = {},
    private val onHapticClick: () -> Unit = {},
    private val onLogWarning: (String, Throwable?) -> Unit = { _, _ -> },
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
    private val prefetchSequence = AtomicLong()
    private val failedUntil = HashMap<String, Long>()
    private val prefetching = Collections.synchronizedSet(HashSet<String>())
    private val prefetchJobs = ConcurrentHashMap<String, Job>()

    private var prepareJob: Job? = null
    private var refineJob: Job? = null
    private var surfaceIdleJob: Job? = null
    private var overlayTimerJob: Job? = null
    private var canvasCleanGraceJob: Job? = null
    private var canvasCleanGraceTrackId: String = ""
    private var clipWaitJob: Job? = null
    private var clipWaitKey: String = ""

    private var playerScreens = 0
    private var errorRetryUsedFor: String? = null
    private var nextPrepareAt = 0L

    private data class SettledTrack(val trackId: String, val untilMs: Long)
    @Volatile private var settled: SettledTrack? = null
    private var lastReportedClipTrackKey: String = ""
    private var lastReportedClipVisible: Boolean = false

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
            }
            MediaIntent.DetachPlayerScreen -> {
                playerScreens = (playerScreens - 1).coerceAtLeast(0)
                _state.update { it.copy(playerScreenAttached = playerScreens > 0) }
            }
            is MediaIntent.SetSurfaces -> handleSetSurfaces(intent.count)
            MediaIntent.SurfaceAvailable -> handleSurfaceAvailable()
            MediaIntent.OnForeground -> handleOnForeground()
            MediaIntent.OnBackground -> handleOnBackground()
            MediaIntent.ClearSession -> handleClearSession()
            is MediaIntent.SetClipOn -> handleSetClipOn(intent.on, withHaptic = true)
            is MediaIntent.SetHush -> setHushed(intent.on)
            MediaIntent.RetryClip -> handleRetryClip()
            is MediaIntent.FirstFrameRendered -> handleFirstFrameRendered(intent)
            is MediaIntent.ClipPlaybackStateChanged -> handleClipPlaybackStateChanged(intent)
            is MediaIntent.VideoMetricsChanged -> handleVideoMetricsChanged(intent)
            is MediaIntent.VideoPlaybackError -> handleVideoPlaybackError(intent.trackId, intent.videoUrl, intent.attemptGen, intent.quality)
            is MediaIntent.SeekClip -> handleSeekClip(intent.videoMs)
            MediaIntent.OnEnergyPolicyChanged -> handleEnergyPolicyChanged()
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
        if (prev.preferredMode == mode && prev.wantVideo == want && !(want && prev.clipFailed)) {
            if (!want && (prev.clipOn || prev.fullscreen)) {
                setClipOnInternal(false, withHaptic = false)
            }
            return
        }
        val retryingFailed = want && prev.clipFailed
        if (retryingFailed) errorRetryUsedFor = null
        _state.update {
            it.copy(
                preferredMode = mode,
                wantVideo = want,
                fullscreen = if (want) it.fullscreen else false,
                qualityMenuVisible = if (want) it.qualityMenuVisible else false,
                clipFailed = if (retryingFailed) false else it.clipFailed,
                clipLoadingIndicator = if (!want || retryingFailed) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (!want || retryingFailed) false else it.clipTimeoutPrompt,
                clipBuffering = if (!want || retryingFailed) false else it.clipBuffering,
                clipStalled = if (!want || retryingFailed) false else it.clipStalled,
                firstFrameRendered = if (!want || retryingFailed) false else it.firstFrameRendered,
            )
        }
        onPersistPreferredMode(mode)
        if (!want) {
            if (_state.value.clipOn) {
                setClipOnInternal(false, withHaptic = true)
            }
            syncClipWaitTimer()
            syncCanvasCleanGrace()
            scheduleOverlayTimer(reset = false)
            return
        }
        syncCanvasCleanGrace()
        val ready = _state.value.clipState as? ClipState.Ready
        if (ready != null && _state.value.hasVideo && !_state.value.clipOn) {
            if (retryingFailed) playback.invalidateStreams(ready.videoUrl)
            setClipOnInternal(true, withHaptic = true)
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
        if (qualityChanged) errorRetryUsedFor = null
        _state.update {
            it.copy(
                selectedQuality = quality,
                qualityMenuVisible = false,
                clipAttemptGen = nextGen,
                firstFrameRendered = if (qualityChanged) false else it.firstFrameRendered,
                clipLoadingIndicator = if (qualityChanged) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (qualityChanged) false else it.clipTimeoutPrompt,
                clipBuffering = if (qualityChanged) false else it.clipBuffering,
                clipStalled = if (qualityChanged) false else it.clipStalled,
                clipFailed = if (qualityChanged) false else it.clipFailed,
            )
        }
        if (qualityChanged) {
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
        val videoTrackChanged = intent.trackKey != prev.trackKey
        val displayTrackChanged = intent.displayedTrackId != prev.displayedTrackId
        if (!videoTrackChanged &&
            prev.activeMediaTrackKey == intent.activeMediaTrackKey &&
            !displayTrackChanged &&
            prev.actualTrackId == intent.actualTrackId &&
            prev.isYtm == intent.isYtm &&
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
        if ((next.dataSaverActive || !next.musicVideoEnabled || next.hasRemoteDevice) && next.clipOn) {
            setClipOnInternal(false, withHaptic = false)
        } else {
            syncDerivedPlayback()
        }
        syncClipWaitTimer()
    }

    private fun handleSetSurfaces(count: Int) {
        val normalized = count.coerceAtLeast(0)
        val prev = _state.value.surfaces
        if (prev == normalized && normalized > 0) {
            (_state.value.clipState as? ClipState.Ready)?.let(::ensureRefinementIfEligible)
            return
        }
        _state.update { it.copy(surfaces = normalized) }
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        if (normalized > 0) {
            val cur = _state.value
            val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey }
            if (prev == 0 && cur.clipOn && ready != null) {
                startIfEligible(ready)
            } else {
                ready?.let(::ensureRefinementIfEligible)
            }
        } else {
            if (prev > 0 && _state.value.clipOn) {
                setHushed(false)
                playback.stop(clearMedia = false)
            }
            surfaceIdleJob = scope.launch {
                delayFn(surfaceIdleGraceMs)
                if (_state.value.surfaces == 0) refineJob?.cancel()
            }
        }
        syncClipWaitTimer()
    }

    private fun handleSurfaceAvailable() {
        val cur = _state.value
        if (!cur.clipOn || cur.surfaces <= 0 || !cur.appVisible || cur.hasRemoteDevice) return
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf { it.trackId == cur.trackKey } ?: return
        startIfEligible(ready)
    }

    private fun handleSetClipOn(value: Boolean, withHaptic: Boolean) {
        val cur = _state.value
        if (value && cur.clipState !is ClipState.Ready) return
        setClipOnInternal(value, withHaptic = withHaptic, updateWant = true)
    }

    private fun setClipOnInternal(value: Boolean, withHaptic: Boolean, updateWant: Boolean = false) {
        val cur = _state.value
        if (value && cur.clipState !is ClipState.Ready) return
        if (withHaptic) onHapticClick()
        val nextGen = if (value && !cur.clipOn) attemptGenCounter.incrementAndGet() else cur.clipAttemptGen
        _state.update {
            it.copy(
                clipOn = value,
                wantVideo = if (updateWant) value else it.wantVideo,
                fullscreen = if (!value) false else it.fullscreen,
                qualityMenuVisible = if (!value) false else it.qualityMenuVisible,
                clipOverlayVisible = if (value) true else it.clipOverlayVisible,
                clipAttemptGen = nextGen,
                clipFailed = if (value) false else it.clipFailed,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                clipBuffering = false,
                clipStalled = false,
            )
        }
        if (!value) {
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
        if (cur.dataSaverActive || !cur.musicVideoEnabled || !cur.appVisible || !cur.allowBackgroundLookups || trackId.isBlank() || trackId == cur.trackKey) {
            return
        }
        if (settled?.let { it.trackId == trackId && elapsedMs() < it.untilMs } == true) return
        if (resolver.recentAnswer(trackId) != null || elapsedMs() < (failedUntil[trackId] ?: 0L)) return
        if (!prefetching.add(trackId)) return

        val request = -prefetchSequence.incrementAndGet()
        val published = AtomicBoolean(false)
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            if (!_state.value.appVisible || !_state.value.allowBackgroundLookups) return@launch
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

    private fun prepare(trackId: String, title: String, artist: String, durationMs: Long) {
        val cur = _state.value
        if (trackId.isBlank() || !cur.appVisible || cur.dataSaverActive || !cur.musicVideoEnabled) return
        val sameTrack = trackId == cur.trackKey
        val stuckSearching = cur.clipState is ClipState.Searching && prepareJob?.isActive != true
        if (sameTrack && ((!stuckSearching && cur.clipState !is ClipState.Idle) || elapsedMs() < nextPrepareAt)) {
            _state.update { it.copy(title = title, artist = artist, durationMs = durationMs) }
            return
        }

        val request = generation.incrementAndGet()
        if (!sameTrack) {
            resetForTrack(trackId, title, artist, durationMs)
        } else {
            _state.update { it.copy(title = title, artist = artist, durationMs = durationMs) }
        }

        resolver.recentAnswer(trackId)?.let { hit ->
            _state.update { it.copy(clipState = hit) }
            if (hit is ClipState.Ready) {
                playback.preload(hit.videoUrl, _state.value.selectedQuality) {}
                resumeWantedIfReady()
                syncDerivedPlayback()
            }
            return
        }

        val retryAt = failedUntil[trackId] ?: 0L
        if (elapsedMs() < retryAt) {
            nextPrepareAt = retryAt
            _state.update { it.copy(clipState = ClipState.Idle) }
            return
        }

        _state.update { it.copy(clipState = ClipState.Searching) }
        val inFlightPrefetch = prefetchJobs[trackId]

        prepareJob = scope.launch {
            var published = false
            try {
                if (inFlightPrefetch != null) {
                    inFlightPrefetch.join()
                    if (generation.get() != request || _state.value.trackKey != trackId) return@launch
                    val stateAfterPrefetch = _state.value.clipState
                    if (stateAfterPrefetch is ClipState.Ready && stateAfterPrefetch.trackId == trackId) {
                        published = true
                        return@launch
                    }
                    if (stateAfterPrefetch is ClipState.Unavailable) {
                        published = true
                        return@launch
                    }
                    resolver.recentAnswer(trackId)?.let { hit ->
                        _state.update { it.copy(clipState = hit) }
                        published = true
                        if (hit is ClipState.Ready) {
                            playback.preload(hit.videoUrl, _state.value.selectedQuality) {}
                            resumeWantedIfReady()
                            syncDerivedPlayback()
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
                    _state.update { it.copy(clipState = ClipState.Idle) }
                    return@launch
                }
                _state.update { it.copy(clipState = result) }
                published = true
                if (result is ClipState.Ready) {
                    playback.preload(result.videoUrl, _state.value.selectedQuality) {}
                    resumeWantedIfReady()
                    syncDerivedPlayback()
                }
            } catch (t: CancellationException) {
                throw t
            } catch (t: Throwable) {
                if (generation.get() == request) {
                    nextPrepareAt = elapsedMs() + failureCooldownMs
                    markFailed(trackId)
                    _state.update { it.copy(clipState = ClipState.Idle) }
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

        prepareJob?.cancel()
        prefetchJobs.forEach { (id, job) ->
            if (id != trackId || _state.value.trackKey == trackId) job.cancel()
        }
        refineJob?.cancel()
        if (_state.value.clipState is ClipState.Searching) {
            nextPrepareAt = 0L
            _state.update { it.copy(clipState = ClipState.Idle) }
        }
        if (trackId.isNotBlank() && _state.value.trackKey != trackId) {
            generation.incrementAndGet()
            resetForTrack(
                trackId = trackId,
                title = _state.value.title,
                artist = _state.value.artist,
                durationMs = _state.value.durationMs,
            )
        }
    }

    private fun resetForTrack(trackId: String, title: String, artist: String, durationMs: Long) {
        val cur = _state.value
        generation.incrementAndGet()
        val nextAttemptGen = attemptGenCounter.incrementAndGet()
        errorRetryUsedFor = null
        nextPrepareAt = 0L
        prepareJob?.cancel()
        clipWaitJob?.cancel()
        clipWaitJob = null
        clipWaitKey = ""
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
                clipFailed = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                clipBuffering = false,
                clipStalled = false,
                clipState = ClipState.Idle,
            )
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
        } else if (cur.clipState is ClipState.Idle && cur.trackKey.isNotBlank()) {
            prepare(cur.trackKey, cur.title, cur.artist, cur.durationMs)
        } else if (cur.clipOn) {
            (cur.clipState as? ClipState.Ready)?.let(::startIfEligible)
        } else {
            resumeWantedIfReady()
            syncDerivedPlayback()
        }
        syncClipWaitTimer()
    }

    private fun handleOnBackground() {
        _state.update {
            it.copy(
                appVisible = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                clipStalled = false,
            )
        }
        setHushed(false)
        prepareJob?.cancel()
        prefetchJobs.values.forEach { it.cancel() }
        refineJob?.cancel()
        surfaceIdleJob?.cancel()
        surfaceIdleJob = null
        overlayTimerJob?.cancel()
        overlayTimerJob = null
        clipWaitJob?.cancel()
        clipWaitJob = null
        clipWaitKey = ""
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
        overlayTimerJob?.cancel()
        overlayTimerJob = null
        canvasCleanGraceJob?.cancel()
        canvasCleanGraceJob = null
        clipWaitJob?.cancel()
        clipWaitJob = null
        clipWaitKey = ""
        settled = null
        errorRetryUsedFor = null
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
                clipFailed = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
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
        val ready = cur.clipState as? ClipState.Ready ?: return
        if (!cur.hasVideo) return
        errorRetryUsedFor = null
        val nextGen = attemptGenCounter.incrementAndGet()
        playback.invalidateStreams(ready.videoUrl)
        _state.update {
            it.copy(
                preferredMode = PreferredMediaMode.CLIP,
                wantVideo = true,
                clipAttemptGen = nextGen,
                clipFailed = false,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                firstFrameRendered = false,
                clipBuffering = false,
                clipStalled = false,
            )
        }
        onPersistPreferredMode(PreferredMediaMode.CLIP)
        if (cur.clipOn) {
            startIfEligible(ready)
            syncClipWaitTimer()
            scheduleOverlayTimer(reset = true)
        } else {
            setClipOnInternal(true, withHaptic = true, updateWant = true)
        }
    }

    private fun handleFirstFrameRendered(intent: MediaIntent.FirstFrameRendered) {
        val cur = _state.value
        val ready = cur.clipState as? ClipState.Ready ?: return
        if (intent.attemptGen != cur.clipAttemptGen ||
            intent.trackId != cur.trackKey ||
            intent.videoUrl != ready.videoUrl ||
            intent.quality != cur.selectedQuality ||
            !cur.clipOn ||
            cur.surfaces <= 0
        ) {
            return
        }
        _state.update {
            it.copy(
                firstFrameRendered = true,
                clipLoadingIndicator = false,
                clipTimeoutPrompt = false,
                clipBuffering = false,
                clipStalled = false,
            )
        }
        syncClipWaitTimer()
    }

    private fun handleClipPlaybackStateChanged(intent: MediaIntent.ClipPlaybackStateChanged) {
        val cur = _state.value
        val ready = cur.clipState as? ClipState.Ready ?: return
        if (intent.attemptGen != cur.clipAttemptGen ||
            intent.trackId != cur.trackKey ||
            intent.videoUrl != ready.videoUrl ||
            intent.quality != cur.selectedQuality ||
            !cur.clipOn
        ) {
            return
        }
        val stalled = !intent.buffering && !intent.positionAdvancing && cur.firstFrameRendered
        val recovered = !intent.buffering && intent.positionAdvancing && cur.firstFrameRendered
        _state.update {
            it.copy(
                clipBuffering = intent.buffering,
                clipStalled = stalled,
                clipLoadingIndicator = if (recovered) false else it.clipLoadingIndicator,
                clipTimeoutPrompt = if (recovered) false else it.clipTimeoutPrompt,
            )
        }
        syncClipWaitTimer()
    }

    private fun syncClipWaitTimer() {
        val cur = _state.value
        val waiting = cur.clipOn &&
            cur.appVisible &&
            cur.playing &&
            !cur.audioBuffering &&
            cur.surfaces > 0 &&
            !cur.hasRemoteDevice &&
            !cur.adPlaying &&
            !cur.clipFailed &&
            (!cur.firstFrameRendered || cur.clipBuffering || cur.clipStalled)
        if (!waiting) {
            clipWaitJob?.cancel()
            clipWaitJob = null
            clipWaitKey = ""
            if (cur.clipLoadingIndicator || cur.clipTimeoutPrompt) {
                _state.update { it.copy(clipLoadingIndicator = false, clipTimeoutPrompt = false) }
            }
            return
        }
        val key = "${cur.clipAttemptGen}:${cur.trackKey}:${cur.clipBuffering}:${cur.clipStalled}:${cur.firstFrameRendered}"
        if (clipWaitJob?.isActive == true && clipWaitKey == key) return
        clipWaitJob?.cancel()
        clipWaitKey = key
        val expectedGen = cur.clipAttemptGen
        val expectedTrack = cur.trackKey
        clipWaitJob = scope.launch {
            delayFn(loadingIndicatorDelayMs)
            val mid = _state.value
            if (mid.clipAttemptGen != expectedGen || mid.trackKey != expectedTrack || !mid.clipOn || mid.clipFailed) return@launch
            if (!mid.firstFrameRendered || mid.clipBuffering || mid.clipStalled) {
                _state.update { it.copy(clipLoadingIndicator = true) }
            }
            val remaining = (stallTimeoutMs - loadingIndicatorDelayMs).coerceAtLeast(0L)
            if (remaining > 0L) delayFn(remaining)
            val end = _state.value
            if (end.clipAttemptGen != expectedGen || end.trackKey != expectedTrack || !end.clipOn || end.clipFailed) return@launch
            if (end.playing && end.appVisible && !end.audioBuffering && end.surfaces > 0 &&
                !end.hasRemoteDevice && !end.adPlaying &&
                (!end.firstFrameRendered || end.clipBuffering || end.clipStalled)
            ) {
                _state.update { it.copy(clipLoadingIndicator = true, clipTimeoutPrompt = true) }
            }
        }
    }

    private fun handleVideoMetricsChanged(intent: MediaIntent.VideoMetricsChanged) {
        val cur = _state.value
        if (intent.attemptGen != null && intent.attemptGen != cur.clipAttemptGen) return
        if (intent.quality != null && intent.quality != cur.selectedQuality) return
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
    ) {
        val cur = _state.value
        val ready = (cur.clipState as? ClipState.Ready)?.takeIf {
            it.trackId == trackId && it.videoUrl == videoUrl
        } ?: return
        if (trackId != cur.trackKey) return
        if (attemptGen != null && attemptGen != cur.clipAttemptGen) return
        if (quality != null && quality != cur.selectedQuality) return
        playback.invalidateStreams(videoUrl)
        if (errorRetryUsedFor == trackId) {
            clipWaitJob?.cancel()
            clipWaitJob = null
            clipWaitKey = ""
            if (cur.clipOn) {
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
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = false,
                        firstFrameRendered = false,
                        clipBuffering = false,
                        clipStalled = false,
                    )
                }
                scheduleOverlayTimer(reset = false)
                onLogWarning("Video clip failed for $trackId after retry; keeping audio on exact position", null)
            } else {
                nextPrepareAt = elapsedMs() + failureCooldownMs
                markFailed(trackId)
                if (settled?.trackId == trackId) settled = SettledTrack(trackId, nextPrepareAt)
                _state.update {
                    it.copy(
                        clipState = ClipState.Idle,
                        clipFailed = false,
                        clipLoadingIndicator = false,
                        clipTimeoutPrompt = false,
                        firstFrameRendered = false,
                        clipBuffering = false,
                        clipStalled = false,
                    )
                }
                onLogWarning("Video warm stream failed for $trackId after retry", null)
            }
            return
        }
        errorRetryUsedFor = trackId
        val retryGen = attemptGenCounter.incrementAndGet()
        val retryQuality = cur.selectedQuality
        _state.update {
            it.copy(
                clipAttemptGen = retryGen,
                firstFrameRendered = false,
                clipBuffering = true,
                clipStalled = false,
                clipTimeoutPrompt = false,
            )
        }
        playback.preload(videoUrl, retryQuality, fresh = true) {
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
        if (cur.clipOn || cur.hasRemoteDevice || !cur.allowBackgroundLookups || !cur.appVisible || ready.trackId != cur.trackKey) {
            return
        }
        playback.warm(ready, cur.selectedQuality, songPositionProvider())
    }

    private fun startIfEligible(ready: ClipState.Ready) {
        val cur = _state.value
        if (!cur.appVisible || !cur.clipOn || ready.trackId != cur.trackKey || cur.hasRemoteDevice) return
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

    private fun markFailed(trackId: String) {
        val now = elapsedMs()
        failedUntil.values.removeAll { it <= now }
        failedUntil[trackId] = now + failureCooldownMs
    }
}
