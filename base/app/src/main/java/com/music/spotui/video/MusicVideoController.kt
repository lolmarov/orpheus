package com.music.spotui.video

import app.myspoti.ytmusic.YtmParse
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.IntState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.power.EnergySettings
import com.music.spotui.data.DataSaver
import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.MusicVideoPref
import com.music.spotui.data.preferences.PlayerPreferences
import com.music.spotui.di.Graph
import com.music.spotui.di.Haptics
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.OfflineSwitchController
import com.music.spotui.di.OutputLag
import com.music.spotui.di.SongPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.stream.VideoStream
import kotlin.math.abs

/**
 * Android / ExoPlayer runtime host for [PlayerMediaSession] and [YouTubeClipResolver].
 *
 * Spotify keeps playing the audio (so plays count, as always); the official video
 * plays muted on top, at the same relative time. Subscribes one-way to [PlayerPreferences]
 * and [MusicVideoPref] flows without cyclic callbacks.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object MusicVideoController {
    private const val TAG = "MusicVideo"
    private data class WarmKey(val source: SourceKey, val sound: Boolean)

    private val app: Context get() = Graph.app
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val prefs by lazy { app.getSharedPreferences("music_video", Context.MODE_PRIVATE) }

    private val resolver: ClipResolver = YouTubeClipResolver(app, scope)

    private val _on = mutableStateOf(false)
    val on: State<Boolean> get() = _on

    private val _fullscreen = mutableStateOf(false)
    val fullscreen: MutableState<Boolean> = object : MutableState<Boolean> {
        override var value: Boolean
            get() = _fullscreen.value
            set(v) { session.dispatch(MediaIntent.SetFullscreen(v)) }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { value = it }
    }

    private val _inPip = mutableStateOf(false)
    val inPip: MutableState<Boolean> = object : MutableState<Boolean> {
        override var value: Boolean
            get() = _inPip.value
            set(v) { session.dispatch(MediaIntent.UpdateUiFlags(inPip = v)) }
        override fun component1() = value
        override fun component2(): (Boolean) -> Unit = { value = it }
    }

    val aspect = mutableFloatStateOf(16f / 9f)

    private val _selectedQuality = mutableStateOf(PlayerPreferences.clipQualityFlow.value)
    val selectedQuality: State<ClipQuality> get() = _selectedQuality

    private val _activeHeight = mutableIntStateOf(0)
    val activeHeight: IntState get() = _activeHeight

    private val _availableHeights = mutableStateOf<List<Int>>(emptyList())
    val availableHeights: State<List<Int>> get() = _availableHeights

    private val _clipSound = mutableStateOf(false)
    val clipSound: State<Boolean> get() = _clipSound

    private val playerState = mutableStateOf<ExoPlayer?>(null)
    private var followerPlayer: ExoPlayer? = null
    @Volatile private var unifiedModeActive: Boolean = false
    @Volatile private var lastSurfaceFrameTimestampNs: Long = -1L
    @Volatile private var lastSurfaceFramePosMs: Long = -1L
    private var unifiedWatchdogJob: Job? = null
    val player: ExoPlayer? get() = playerState.value

    private fun extractAttemptTag(rawTag: Any?): Any? =
        (rawTag as? LocalPlayer.UnifiedClipSpec)?.attemptTag ?: rawTag

    private data class VideoSource(
        val url: String,
        val videoItem: MediaItem,
        val videoFactory: androidx.media3.datasource.DataSource.Factory,
        val videoManifest: androidx.media3.exoplayer.dash.manifest.DashManifest?,
        val durationMs: Long,
        val at: Long,
        val maxHeight: Int,
        val delivery: ClipDelivery,
        val videoBps: Int,
        val deliveryLimited: Boolean,
        val audioItem: MediaItem? = null,
        val audioFactory: androidx.media3.datasource.DataSource.Factory? = null,
        val audioManifest: androidx.media3.exoplayer.dash.manifest.DashManifest? = null,
        val selectedMaxHeight: Int? = null,
        val actualHeight: Int = 0,
        val heights: List<Int> = emptyList(),
    ) {
        val hasAudio: Boolean get() = audioItem != null && audioFactory != null

        fun createTaggedSource(attempt: ClipAttempt, withSound: Boolean): MediaSource {
            val taggedVideoItem = videoItem.buildUpon().setTag(attempt).build()
            val vSource: MediaSource = if (videoManifest != null) {
                DashMediaSource.Factory(videoFactory).setLoadErrorHandlingPolicy(ClipLoadPolicy)
                    .createMediaSource(videoManifest, taggedVideoItem)
            } else {
                ProgressiveMediaSource.Factory(videoFactory).setLoadErrorHandlingPolicy(ClipLoadPolicy)
                    .createMediaSource(taggedVideoItem)
            }
            if (!withSound || audioItem == null || audioFactory == null) return vSource
            val taggedAudioItem = audioItem.buildUpon().setTag(attempt).build()
            val aSource: MediaSource = if (audioManifest != null) {
                DashMediaSource.Factory(audioFactory).setLoadErrorHandlingPolicy(ClipLoadPolicy)
                    .createMediaSource(audioManifest, taggedAudioItem)
            } else {
                ProgressiveMediaSource.Factory(audioFactory).setLoadErrorHandlingPolicy(ClipLoadPolicy)
                    .createMediaSource(taggedAudioItem)
            }
            return MergingMediaSource(true, vSource, aSource)
        }
    }

    // Accessed on Main. The same video may be resolving for two different quality choices.
    private data class SourceKey(val url: String, val quality: ClipQuality, val cap: Int, val nativeYtm: Boolean)
    private fun sourceKey(url: String, quality: ClipQuality) =
        SourceKey(url, quality, EnergySettings.state.value.policy.videoMaxHeight,
            session.state.value.trackKey.startsWith("ytm:"))
    private val streamStore = StreamPreloadStore<SourceKey, VideoSource>(maxCached = 8) { it.url }
    private val hwDecoders = HashMap<String, Boolean>()
    private val hushLock = Mutex()
    private val _firstFrameRendered = mutableStateOf(false)
    val firstFrameRendered: State<Boolean> get() = _firstFrameRendered

    internal data class ClipAttempt(
        val binding: ClipEventBinding,
        val videoUrl: String,
        val startedAtMs: Long,
        val reboundFromSurfaceGen: Long = 0L,
    )

    private val surfaceGenCounter = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastSurfaceUpdateGen = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastSurfaceUpdateAtMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val lastHeartbeatGen = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var lastFrame1AtMs = 0L
    @Volatile private var lastFrame2LoggedGen = -1L
    private val lastHeartbeatAtMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val viewSurfaceGens = java.util.WeakHashMap<android.view.TextureView, Long>()

    private var syncJob: Job? = null
    private val syncWake = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private var boundTextureView: android.view.TextureView? = null
    private var boundSurfaceGen: Long = 0L
    private var boundSurfaceReady = false
    @Volatile private var activeAttempt: ClipAttempt? = null
    private val driftBudget = ClipDriftBudget()
    @Volatile private var warmedFor: WarmKey? = null
    @Volatile private var barrierReleasedAtMs: Long = 0L
    @Volatile private var audioStarving: Boolean = false
    private var activeStartTrackId: String? = null

    fun nextSurfaceGen(): Long = surfaceGenCounter.incrementAndGet()

    private var renderedSerial = 0L

    private fun setFirstFrameRendered(rendered: Boolean) {
        if (_firstFrameRendered.value != rendered) {
            _firstFrameRendered.value = rendered
        }
    }

    private val playbackPort = object : ClipPlaybackPort {
        override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) {
            preloadStream(videoUrl, quality, fresh, then = onReady)
        }

        override fun retryVideo(videoUrl: String, quality: ClipQuality, deliveryBps: Long?, onReady: () -> Unit) {
            // A capacity retry can reuse the same metadata. A refused URL cannot.
            preloadStream(videoUrl, quality, fresh = deliveryBps == null, deliveryBps = deliveryBps, then = onReady)
        }

        override fun warm(ready: ClipState.Ready, quality: ClipQuality, songPositionMs: Long) {
            preloadStream(ready.videoUrl, quality) {
                val s = session.state.value
                if (!s.appVisible || !s.allowBackgroundLookups || s.hasRemoteDevice ||
                    quality != s.selectedQuality || warmedFor == WarmKey(sourceKey(ready.videoUrl, quality), false) ||
                    s.clipOn || ready.trackId != s.trackKey
                ) {
                    return@preloadStream
                }
                val vs = freshSource(ready.videoUrl, quality) ?: return@preloadStream
                val warmBinding = ClipEventBinding(
                    transitionGen = s.transitionGen,
                    trackKey = ready.trackId,
                    clipAttemptGen = s.clipAttemptGen,
                    quality = quality,
                    surfaceGen = boundSurfaceGen.takeIf { boundSurfaceReady } ?: 0L,
                )
                val warmAttempt = ClipAttempt(
                    binding = warmBinding,
                    videoUrl = ready.videoUrl,
                    startedAtMs = SystemClock.elapsedRealtime(),
                )
                val p = ensurePlayer()
                val warmTarget = ready.map.toVideo(songPositionMs + 400 - outputLagMs()).coerceAtLeast(0L)
                activeAttempt = warmAttempt
                p.playWhenReady = false
                if (p.playbackState != Player.STATE_IDLE) p.stop()
                p.setMediaSource(vs.createTaggedSource(warmAttempt, withSound = false))
                p.seekTo(warmTarget)
                p.prepare()
                warmedFor = WarmKey(sourceKey(ready.videoUrl, quality), false)
                session.dispatch(
                    MediaIntent.VideoMetricsChanged(
                        videoDurationMs = vs.durationMs,
                        activeHeight = vs.actualHeight.takeIf { it > 0 },
                        availableHeights = vs.heights.takeIf { it.isNotEmpty() },
                        trackId = warmBinding.trackKey,
                        attemptGen = warmBinding.clipAttemptGen,
                        quality = warmBinding.quality,
                        transitionGen = warmBinding.transitionGen,
                        surfaceGen = warmBinding.surfaceGen.takeIf { it > 0L },
                    )
                )
            }
        }

        override fun isUnifiedLocalPlayer(trackKey: String): Boolean =
            unifiedModeActive && LocalPlayer.isUnifiedClipActiveFor(trackKey)

        override fun start(
            ready: ClipState.Ready,
            quality: ClipQuality,
            clipSound: Boolean,
            songPositionMs: Long,
            playing: Boolean,
            buffering: Boolean,
        ) {
            val s = session.state.value
            if (!s.appVisible || !s.clipOn || ready.trackId != s.trackKey || s.hasRemoteDevice) return
            val t0 = SystemClock.elapsedRealtime()
            val expectedAttemptGen = s.clipAttemptGen
            val expectedTransitionGen = s.transitionGen
            val vs = freshSource(ready.videoUrl, quality)
            if (vs == null) {
                preloadStream(ready.videoUrl, quality) {
                    val cur = session.state.value
                    if (cur.clipOn && !cur.clipFailed && ready.trackId == cur.trackKey &&
                        cur.clipAttemptGen == expectedAttemptGen &&
                        cur.transitionGen == expectedTransitionGen &&
                        cur.selectedQuality == quality
                    ) {
                        start(ready, cur.selectedQuality, cur.clipSound, SongPlayer.getCurrentPosition(), SongPlayer.isPlaying(), SongPlayer.isBuffering)
                    }
                }
                return
            }
            // Pre-prepare ExoPlayer even before TextureView finishes layout so video HTTP open &
            // initial decode overlap with sheet animation; SurfaceAttached adopts it without re-prepare.
            val effectiveSurfaceGen = if (boundSurfaceReady && boundSurfaceGen > 0L && s.activeSurfaceGen == boundSurfaceGen) boundSurfaceGen else 0L
            val startBinding = ClipEventBinding(
                transitionGen = s.transitionGen,
                trackKey = ready.trackId,
                clipAttemptGen = s.clipAttemptGen,
                quality = quality,
                surfaceGen = effectiveSurfaceGen,
            )
            session.dispatch(
                MediaIntent.VideoMetricsChanged(
                    videoDurationMs = vs.durationMs,
                    activeHeight = vs.actualHeight.takeIf { it > 0 },
                    availableHeights = vs.heights.takeIf { it.isNotEmpty() },
                    trackId = startBinding.trackKey,
                    attemptGen = startBinding.clipAttemptGen,
                    quality = startBinding.quality,
                    transitionGen = startBinding.transitionGen,
                    surfaceGen = startBinding.surfaceGen.takeIf { it > 0L },
                )
            )
            val attempt = ClipAttempt(
                binding = startBinding,
                videoUrl = ready.videoUrl,
                startedAtMs = t0,
            )
            // Unified single-ExoPlayer path for YTM audio + YTM clip with constant non-negative offset.
            val ytmVid = LocalPlayer.ytmVideoIdOf(LocalPlayer.current())
            val unifiedOffsetMs = UnifiedClipPolicy.constantOffsetMsOrNull(LocalPlayer.active.value, ytmVid, ready)
            if (unifiedOffsetMs != null) {
                val up = LocalPlayer.exoPlayerForUnifiedAttach(ready.trackId)
                if (up != null) {
                    syncJob?.cancel()
                    followerPlayer?.let { fp ->
                        if (fp.playWhenReady) fp.playWhenReady = false
                        if (fp.playbackState != Player.STATE_IDLE) fp.stop()
                        boundTextureView?.let { runCatching { fp.clearVideoTextureView(it) } }
                    }
                    val streamUri = vs.videoItem.localConfiguration?.uri?.toString().orEmpty()
                    val spec = LocalPlayer.UnifiedClipSpec(
                        trackKey = ready.trackId,
                        videoUrl = ready.videoUrl,
                        videoStreamUrl = streamUri,
                        offsetMs = unifiedOffsetMs,
                        attemptTag = attempt,
                        videoSourceFactory = { vs.createTaggedSource(attempt, withSound = false) },
                    )
                    // Switch TextureView owner BEFORE attaching unified clip so DisposableEffect
                    // does not tear down the surface and drop onRenderedFirstFrame mid-prepare.
                    if (playerState.value !== up) {
                        playerState.value = up
                    }
                    boundTextureView?.let { tv ->
                        if (tv.isAvailable) up.setVideoTextureView(tv)
                    }
                    val attachedUp = LocalPlayer.attachUnifiedClip(spec, videoEnabled = true)
                    if (attachedUp != null) {
                        unifiedModeActive = true
                        activeStartTrackId = ready.trackId
                        activeAttempt = attempt
                        warmedFor = null
                        lastSurfaceFrameTimestampNs = -1L
                        lastSurfaceFramePosMs = -1L
                        startUnifiedWatchdog(attachedUp, attempt)
                        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(ready.videoUrl))} stage=video_unified_attach gen=${startBinding.clipAttemptGen} offsetMs=$unifiedOffsetMs surface=${startBinding.surfaceGen}")
                        session.dispatch(
                            MediaIntent.ClipPlaybackStateChanged(
                                attemptGen = startBinding.clipAttemptGen,
                                trackId = startBinding.trackKey,
                                videoUrl = ready.videoUrl,
                                quality = startBinding.quality,
                                buffering = attachedUp.playbackState == Player.STATE_BUFFERING,
                                positionAdvancing = false,
                                transitionGen = startBinding.transitionGen,
                                surfaceGen = startBinding.surfaceGen.takeIf { it > 0L },
                            )
                        )
                        return
                    }
                }
            } else if (unifiedModeActive) {
                LocalPlayer.detachUnifiedClip(keepAudioPlaying = true)
                unifiedModeActive = false
            }

            val p = ensureFollowerPlayer()
            playerState.value = p
            boundTextureView?.let { tv ->
                if (tv.isAvailable) p.setVideoTextureView(tv)
            }
            val withSound = clipSound && vs.hasAudio && !LocalPlayer.active.value
            val key = WarmKey(sourceKey(ready.videoUrl, quality), withSound)
            val target = ready.map.toVideo((SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0)).coerceAtLeast(0L)
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            val existingTag = extractAttemptTag(p.currentMediaItem?.localConfiguration?.tag) as? ClipAttempt
            val reboundFrom = if (warmedFor == key && p.playbackState != Player.STATE_IDLE &&
                canRebindWarmSurface(existingTag?.binding, startBinding)
            ) existingTag!!.binding.surfaceGen else 0L
            val adopted = warmedFor == key && p.playbackState != Player.STATE_IDLE &&
                (canAdoptWarmedAttempt(existingTag?.binding, startBinding) || reboundFrom > 0L)
            activeAttempt = if (reboundFrom > 0L) attempt.copy(reboundFromSurfaceGen = reboundFrom) else attempt
            if (adopted) {
                Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(ready.videoUrl))} stage=video_adopt gen=${startBinding.clipAttemptGen} surface=${startBinding.surfaceGen}")
                if (p.playbackState == Player.STATE_READY && abs(p.currentPosition - target) > 350L) {
                    p.seekTo(target)
                }
            } else if (warmedFor != key || p.playbackState == Player.STATE_IDLE || existingTag?.binding != startBinding) {
                activeStartTrackId = ready.trackId
                setFirstFrameRendered(false)
                if (p.playbackState != Player.STATE_IDLE) p.stop()
                p.setMediaSource(vs.createTaggedSource(attempt, withSound = withSound))
                p.seekTo(target)
                p.prepare()
                warmedFor = key
            } else if (p.playbackState == Player.STATE_READY && abs(p.currentPosition - target) > 350L) {
                p.seekTo(target)
            }
            p.playWhenReady = s.startBarrierState != StartBarrierState.WAITING && !LocalPlayer.active.value && SongPlayer.isPlaying() && !SongPlayer.isBuffering && session.state.value.surfaces > 0 && boundSurfaceReady && boundSurfaceGen > 0L
            session.dispatch(
                MediaIntent.ClipPlaybackStateChanged(
                    attemptGen = startBinding.clipAttemptGen,
                    trackId = startBinding.trackKey,
                    videoUrl = ready.videoUrl,
                    quality = startBinding.quality,
                    buffering = p.playbackState == Player.STATE_BUFFERING,
                    positionAdvancing = false,
                    transitionGen = startBinding.transitionGen,
                    surfaceGen = startBinding.surfaceGen.takeIf { it > 0L },
                )
            )
            if (effectiveSurfaceGen > 0L) sync(p, ready.map)
        }

        override fun stop(clearMedia: Boolean) {
            syncJob?.cancel()
            unifiedWatchdogJob?.cancel()
            unifiedWatchdogJob = null
            activeAttempt = null
            barrierReleasedAtMs = 0L
            setFirstFrameRendered(false)
            warmedFor = null
            if (unifiedModeActive) {
                if (clearMedia) {
                    LocalPlayer.detachUnifiedClip(keepAudioPlaying = true)
                    unifiedModeActive = false
                    playerState.value = followerPlayer
                    streamStore.bumpGlobalEpoch()
                    activeStartTrackId = null
                } else {
                    // Minimize / Audio toggle: disable video track only — zero reconnects, zero audio glitches.
                    LocalPlayer.setUnifiedVideoTrackEnabled(false)
                }
                return
            }
            if (clearMedia) {
                streamStore.bumpGlobalEpoch()
                activeStartTrackId = null
            }
            followerPlayer?.let { p ->
                if (p.playWhenReady) p.playWhenReady = false
                // Always stop ExoPlayer when surfaces detach so the hardware MediaCodec releases
                // instead of stalling on a PlaceholderSurface; VideoSource stays cached in `streamStore`.
                if (p.playbackState != Player.STATE_IDLE) p.stop()
                if (clearMedia && p.mediaItemCount > 0) {
                    p.clearMediaItems()
                }
            }
        }

        override fun invalidateStreams(videoUrl: String?) {
            streamStore.invalidate(videoUrl, keepActiveListeners = session.state.value.clipOn)
            warmedFor = null
        }

        override fun seekToVideo(videoMs: Long) {
            if (unifiedModeActive) return
            driftBudget.reset()
            followerPlayer?.let { p ->
                if (p.playbackState != Player.STATE_IDLE && p.mediaItemCount > 0) {
                    p.setSeekParameters(SeekParameters.EXACT)
                    p.seekTo(videoMs.coerceAtLeast(0L))
                }
            }
        }

        override fun applyHush(hushed: Boolean) {
            if (unifiedModeActive) return
            followerPlayer?.volume = if (hushed) 1f else 0f
            Logbook.log(if (hushed) "clip sound: the clip is heard, the song plays on unheard" else "clip sound: the song is heard")
            scope.launch(Dispatchers.IO) {
                hushLock.withLock {
                    MyspotiRuntime.spotify.player.setHushed(session.state.value.hushed)
                }
            }
        }

        override fun onVideoModeActiveChanged(active: Boolean) {
            if (active) OfflineSwitchController.switchToOnlineForVideo()
            else OfflineSwitchController.returnFromVideo()
        }

        override fun videoReadyToStart(binding: ClipEventBinding): Boolean {
            val p = player ?: return false
            return p.playbackState == Player.STATE_READY && verifyTaggedClipAttempt(
                activeAttempt, extractAttemptTag(p.currentMediaItem?.localConfiguration?.tag), binding,
                boundSurfaceGen, boundSurfaceReady, requireSurface = true,
            ) != null
        }

        override fun waitingForVideoData(binding: ClipEventBinding): Boolean {
            val p = player ?: return false
            val tag = extractAttemptTag(p.currentMediaItem?.localConfiguration?.tag) as? ClipAttempt ?: return false
            return (tag.binding == binding || canAdoptWarmedAttempt(tag.binding, binding)) &&
                activeAttempt?.binding == binding && boundSurfaceReady &&
                boundSurfaceGen == binding.surfaceGen && p.playbackState == Player.STATE_BUFFERING &&
                p.totalBufferedDuration <= 0L && SystemClock.elapsedRealtime() - tag.startedAtMs >= 3_000L
        }

        override fun prepareBarrierVideo(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {
            // The surface can start the very same attempt before audio becomes ready.
            // Reuse start's tagged player instead of stopping and rebuilding a loading DASH source.
            start(ready, quality, clipSound, songPositionMs, playing = false, buffering = true)
        }

        override fun ownsLocalAudio(trackKey: String): Boolean =
            LocalPlayer.active.value && trackKey.startsWith("ytm:") &&
                LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) == trackKey.removePrefix("ytm:")

        override fun pauseFailedClip(trackKey: String) {
            pauseFailedClip(trackKey, signInRequired = false)
        }

        override fun pauseFailedClip(trackKey: String, signInRequired: Boolean) {
            if (ownsLocalAudio(trackKey)) {
                LocalPlayer.onClipTerminalFailure(trackKey.removePrefix("ytm:"), signInRequired)
            }
        }

        override fun setAudioStartHold(hold: Boolean) {
            LocalPlayer.setClipStartHold(hold)
        }

        override fun releaseBarrierStart(ready: ClipState.Ready, quality: ClipQuality, clipSound: Boolean, songPositionMs: Long) {
            barrierReleasedAtMs = SystemClock.elapsedRealtime()
            if (unifiedModeActive) return
            val p = followerPlayer
            if (p != null && p.playbackState != Player.STATE_IDLE) {
                val target = ready.map.toVideo((songPositionMs - outputLagMs()).coerceAtLeast(0L)).coerceAtLeast(0L)
                if (kotlin.math.abs(p.currentPosition - target) > 350L) {
                    p.seekTo(target)
                }
                p.playWhenReady = true
                syncWake.trySend(Unit)
                sync(p, ready.map)
            } else {
                start(ready, quality, clipSound, songPositionMs, playing = true, buffering = false)
            }
        }

        override fun recreatePlayer() {
            if (unifiedModeActive) {
                LocalPlayer.detachUnifiedClip(keepAudioPlaying = true)
                unifiedModeActive = false
            }
            val old = followerPlayer
            val view = boundTextureView
            val savedGen = boundSurfaceGen
            syncJob?.cancel()
            activeAttempt = null
            barrierReleasedAtMs = 0L
            warmedFor = null
            setFirstFrameRendered(false)
            lastSurfaceUpdateGen.set(0L)
            lastSurfaceUpdateAtMs.set(0L)
            lastHeartbeatGen.set(0L)
            lastHeartbeatAtMs.set(0L)
            if (old != null) {
                runCatching {
                    if (view != null) old.clearVideoTextureView(view)
                    old.release()
                }
            }
            followerPlayer = null
            playerState.value = null
            val np = ensureFollowerPlayer()
            playerState.value = np
            if (view != null) {
                np.setVideoTextureView(view)
                boundSurfaceReady = view.isAvailable && savedGen > 0L
                boundSurfaceGen = if (boundSurfaceReady) savedGen else 0L
            }
        }

        override fun logTelemetry(event: String) {
            Logbook.log("clip_start: $event")
        }
    }

    val session: PlayerMediaSession = PlayerMediaSession(
        resolver = resolver,
        playback = playbackPort,
        scope = scope,
        elapsedMs = { SystemClock.elapsedRealtime() },
        songPositionProvider = { SongPlayer.getCurrentPosition() },
        songDurationProvider = { SongPlayer.getDuration() },
        onPersistPreferredMode = { mode -> PlayerPreferences.setPreferredMode(app, mode) },
        onPersistClipQuality = { quality -> PlayerPreferences.setClipQuality(app, quality) },
        onPersistClipSound = { enabled -> prefs.edit().putBoolean("clip_sound", enabled).apply() },
        onSeekSong = { ms -> SongPlayer.seekTo(ms) },
        onHapticClick = { Haptics.click() },
        onLogWarning = { msg, _ -> Log.w(TAG, msg) },
        onMarkFault = { reason -> Logbook.markFault(reason) },
        onVisibleClipStateChanged = { key, visible -> SongPlayer.onVisibleClipStateChanged(key, visible) },
        initialPreferredMode = PlayerPreferences.preferredModeFlow.value,
        initialClipQuality = PlayerPreferences.clipQualityFlow.value,
        initialClipSound = false,
        initialMusicVideoEnabled = MusicVideoPref.onFlow.value,
    )

    init {
        LocalPlayer.onUnifiedFirstFrame = { p, tag ->
            if (unifiedModeActive) dispatchUnifiedFirstFrame(p, tag)
        }
        LocalPlayer.onUnifiedVideoSize = { videoSize, tag ->
            if (unifiedModeActive) dispatchUnifiedVideoSize(videoSize, tag)
        }
        LocalPlayer.onUnifiedPlaybackState = { p, state, tag ->
            if (unifiedModeActive) dispatchUnifiedPlaybackState(p, state, tag)
        }
        LocalPlayer.onUnifiedVideoError = { tag, error ->
            if (unifiedModeActive) dispatchUnifiedVideoError(tag, error)
        }
        LocalPlayer.onUnifiedTrackCleared = {
            if (unifiedModeActive) {
                unifiedModeActive = false
                activeAttempt = null
                playerState.value = followerPlayer
            }
        }
        scope.launch {
            val savedClipSound = withContext(Dispatchers.IO) { prefs.getBoolean("clip_sound", false) }
            if (savedClipSound) {
                _clipSound.value = true
                session.dispatch(MediaIntent.SetClipSound(true))
            }
        }
        scope.launch {
            session.state.collect { s ->
                _on.value = s.clipOn
                _fullscreen.value = s.fullscreen
                _inPip.value = s.inPip
                aspect.floatValue = s.aspectRatio
                _clipSound.value = s.clipSound
                _selectedQuality.value = s.selectedQuality
                _activeHeight.intValue = s.activeHeight
                _availableHeights.value = s.availableHeights
                setFirstFrameRendered(s.firstFrameRendered)
                if (s.clipOn && s.playing && s.startBarrierState != StartBarrierState.WAITING) {
                    syncWake.trySend(Unit)
                }
            }
        }
        // One-way preference observation (no back-calls from PlayerPreferences/MusicVideoPref)
        scope.launch {
            PlayerPreferences.preferredModeFlow.drop(1).collect { mode ->
                session.dispatch(MediaIntent.SetPreferredMode(mode))
            }
        }
        scope.launch {
            PlayerPreferences.clipQualityFlow.drop(1).collect { quality ->
                session.dispatch(MediaIntent.SelectQuality(quality))
            }
        }
        scope.launch {
            MusicVideoPref.onFlow.drop(1).collect { enabled ->
                session.dispatch(MediaIntent.UpdateEnvironment(musicVideoEnabled = enabled))
            }
        }
        scope.launch(Dispatchers.IO) {
            delay(15_000)
            runCatching { resolver.housekeeping() }
        }
    }

    var surfaces: Int
        get() = session.state.value.surfaces
        set(value) { session.dispatch(MediaIntent.SetSurfaces(value)) }

    private fun dispatchUnifiedFirstFrame(p: ExoPlayer, rawTag: Any) {
        val attempt = verifyTaggedClipAttempt(
            activeAttempt = activeAttempt,
            mediaItemTag = rawTag,
            currentBinding = session.currentBinding(),
            boundSurfaceGen = boundSurfaceGen,
            boundSurfaceReady = boundSurfaceReady,
            requireSurface = true,
        ) ?: return
        val binding = attempt.binding
        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=frame gen=${binding.clipAttemptGen} surface=${binding.surfaceGen} unified=true elapsedMs=${SystemClock.elapsedRealtime() - attempt.startedAtMs} posMs=${p.currentPosition} bufferMs=${p.totalBufferedDuration}")
        renderedSerial++
        lastFrame1AtMs = SystemClock.elapsedRealtime()
        lastFrame2LoggedGen = -1L
        session.dispatch(
            MediaIntent.FirstFrameRendered(
                attemptGen = binding.clipAttemptGen,
                trackId = binding.trackKey,
                videoUrl = attempt.videoUrl,
                quality = binding.quality,
                transitionGen = binding.transitionGen,
                surfaceGen = binding.surfaceGen,
                positionMs = p.currentPosition,
            ),
        )
    }

    private fun dispatchUnifiedVideoSize(videoSize: VideoSize, rawTag: Any) {
        val attempt = verifyTaggedClipAttempt(
            activeAttempt = activeAttempt,
            mediaItemTag = rawTag,
            currentBinding = session.currentBinding(),
            boundSurfaceGen = boundSurfaceGen,
            boundSurfaceReady = boundSurfaceReady,
            requireSurface = false,
        ) ?: return
        val binding = attempt.binding
        if (videoSize.width > 0 && videoSize.height > 0) {
            val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            session.dispatch(
                MediaIntent.VideoMetricsChanged(
                    aspectRatio = ratio,
                    trackId = binding.trackKey,
                    attemptGen = binding.clipAttemptGen,
                    quality = binding.quality,
                    transitionGen = binding.transitionGen,
                    surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                ),
            )
        }
    }

    private fun dispatchUnifiedPlaybackState(p: ExoPlayer, playbackState: Int, rawTag: Any) {
        val attempt = verifyTaggedClipAttempt(
            activeAttempt = activeAttempt,
            mediaItemTag = rawTag,
            currentBinding = session.currentBinding(),
            boundSurfaceGen = boundSurfaceGen,
            boundSurfaceReady = boundSurfaceReady,
            requireSurface = false,
        ) ?: return
        val binding = attempt.binding
        val phase = if (playbackState == Player.STATE_READY) "ready" else "buffering"
        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=video_$phase gen=${binding.clipAttemptGen} unified=true posMs=${p.currentPosition} bufferMs=${p.totalBufferedDuration}")
        session.dispatch(
            MediaIntent.ClipPlaybackStateChanged(
                attemptGen = binding.clipAttemptGen,
                trackId = binding.trackKey,
                videoUrl = attempt.videoUrl,
                quality = binding.quality,
                buffering = playbackState == Player.STATE_BUFFERING,
                positionAdvancing = false,
                transitionGen = binding.transitionGen,
                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
            ),
        )
    }

    private fun dispatchUnifiedVideoError(rawTag: Any, error: PlaybackException) {
        unifiedModeActive = false
        playerState.value = followerPlayer
        val attempt = rawTag as? ClipAttempt ?: activeAttempt ?: return
        val binding = attempt.binding
        val code = ClipLoadPolicy.status(error)
        val kind = when {
            ClipLoadPolicy.expired(code) -> ClipErrorKind.STREAM_EXPIRED
            ClipLoadPolicy.transientNetwork(error) -> ClipErrorKind.NETWORK
            else -> classifyPlaybackError(error)
        }
        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=video_error gen=${binding.clipAttemptGen} unified=true kind=$kind code=${error.errorCode} http=${code ?: 0}")
        activeAttempt = null
        session.dispatch(
            MediaIntent.VideoPlaybackError(
                trackId = binding.trackKey,
                videoUrl = attempt.videoUrl,
                attemptGen = binding.clipAttemptGen,
                quality = binding.quality,
                transitionGen = binding.transitionGen,
                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                errorKind = kind,
                reason = when (kind) {
                    ClipErrorKind.DECODER -> "Ошибка декодера видео"
                    ClipErrorKind.STREAM_EXPIRED -> "Срок действия ссылки истёк"
                    else -> "Не удалось воспроизвести клип"
                },
            ),
        )
    }

    @androidx.annotation.MainThread
    fun ensurePlayerReady(): ExoPlayer =
        LocalPlayer.exoPlayerForUnifiedVideo()?.also { playerState.value = it } ?: ensureFollowerPlayer()

    @androidx.annotation.MainThread
    fun attachSurface(player: ExoPlayer, view: android.view.TextureView) {
        val existing = viewSurfaceGens[view] ?: 0L
        val gen = if (view.isAvailable && existing > 0L) existing else if (view.isAvailable) nextSurfaceGen() else 0L
        attachSurface(player, view, gen)
    }

    @androidx.annotation.MainThread
    fun attachSurface(player: ExoPlayer, view: android.view.TextureView, surfaceGen: Long) {
        val prevView = boundTextureView
        val prevGen = boundSurfaceGen
        boundTextureView = view
        val effectiveGen = if (surfaceGen > 0L) surfaceGen else 0L
        if (effectiveGen > 0L) {
            viewSurfaceGens[view] = effectiveGen
        }
        boundSurfaceGen = effectiveGen
        boundSurfaceReady = effectiveGen > 0L && view.isAvailable
        if (prevView !== view || prevGen != effectiveGen) {
            if (!unifiedModeActive || player !== LocalPlayer.exoPlayerForUnifiedVideo() || !session.state.value.clipOn) {
                activeAttempt = null
            }
            setFirstFrameRendered(false)
            lastSurfaceUpdateGen.set(0L)
            lastSurfaceUpdateAtMs.set(0L)
            lastHeartbeatGen.set(0L)
            lastHeartbeatAtMs.set(0L)
        }
        player.setVideoTextureView(view)
        if (effectiveGen > 0L) {
            session.dispatch(MediaIntent.SurfaceAttached(effectiveGen, available = boundSurfaceReady))
        }
    }

    @androidx.annotation.MainThread
    fun detachSurface(player: ExoPlayer?, view: android.view.TextureView?, decrementSurface: Boolean) {
        detachSurface(player, view, decrementSurface, surfaceGen = view?.let { viewSurfaceGens[it] } ?: 0L)
    }

    @androidx.annotation.MainThread
    fun detachSurface(player: ExoPlayer?, view: android.view.TextureView?, decrementSurface: Boolean, surfaceGen: Long) {
        val remembered = view?.let { viewSurfaceGens.remove(it) } ?: 0L
        val detachedGen = if (surfaceGen > 0L) surfaceGen else remembered
        val isActiveView = boundTextureView === view
        if (isActiveView) {
            boundTextureView = null
            boundSurfaceGen = 0L
            boundSurfaceReady = false
            if (!unifiedModeActive || player !== LocalPlayer.exoPlayerForUnifiedVideo() || !session.state.value.clipOn) {
                activeAttempt = null
            }
            setFirstFrameRendered(false)
            if (player != null && view != null) {
                player.clearVideoTextureView(view)
            }
        }
        // Detaching A when B is already attached only removes A's surfaceGen; B is never cleared or stopped.
        if (detachedGen > 0L) {
            session.dispatch(MediaIntent.SurfaceDetached(detachedGen))
        } else if (decrementSurface && view == null) {
            surfaces--
        }
    }

    @androidx.annotation.MainThread
    fun onSurfaceTextureAvailable(view: android.view.TextureView) {
        onSurfaceTextureAvailable(view, nextSurfaceGen())
    }

    @androidx.annotation.MainThread
    fun onSurfaceTextureAvailable(view: android.view.TextureView, surfaceGen: Long) {
        if (boundTextureView !== view) return
        if (surfaceGen <= 0L) return
        if (boundSurfaceGen == surfaceGen && boundSurfaceReady) return
        viewSurfaceGens[view] = surfaceGen
        boundSurfaceGen = surfaceGen
        boundSurfaceReady = true
        if (!unifiedModeActive || activeAttempt == null) {
            activeAttempt = null
        }
        setFirstFrameRendered(false)
        lastSurfaceUpdateGen.set(0L)
        lastSurfaceUpdateAtMs.set(0L)
        lastHeartbeatGen.set(0L)
        lastHeartbeatAtMs.set(0L)
        session.dispatch(MediaIntent.SurfaceAttached(surfaceGen, available = true))
    }

    @androidx.annotation.MainThread
    fun onSurfaceTextureDestroyed(view: android.view.TextureView, surfaceGen: Long) {
        val remembered = viewSurfaceGens[view] ?: 0L
        if (remembered == surfaceGen) {
            viewSurfaceGens.remove(view)
        }
        if (boundTextureView === view && (boundSurfaceGen == surfaceGen || surfaceGen == 0L)) {
            boundSurfaceGen = 0L
            boundSurfaceReady = false
            activeAttempt = null
            setFirstFrameRendered(false)
        }
        if (surfaceGen > 0L) {
            session.dispatch(MediaIntent.SurfaceDetached(surfaceGen))
        }
    }

    @androidx.annotation.MainThread
    fun onSurfaceTextureUpdated(view: android.view.TextureView, surfaceGen: Long) {
        if (boundTextureView !== view || surfaceGen <= 0L || boundSurfaceGen != surfaceGen || !boundSurfaceReady) return
        val now = SystemClock.elapsedRealtime()
        lastSurfaceUpdateGen.set(surfaceGen)
        lastSurfaceUpdateAtMs.set(now)
        val s = session.state.value
        if (!s.clipOn || !s.playing || s.clipFailed || !s.appVisible) return
        val attempt = activeAttempt ?: return
        if (attempt.binding.surfaceGen != surfaceGen || attempt.binding.trackKey != s.trackKey) return
        val texTs = runCatching { view.surfaceTexture?.timestamp ?: -1L }.getOrDefault(-1L)
        val curPosMs = player?.currentPosition ?: -1L
        val frameMoved = texTs > 0L && (lastSurfaceFrameTimestampNs < 0L || texTs != lastSurfaceFrameTimestampNs) &&
            (lastSurfaceFramePosMs < 0L || curPosMs > lastSurfaceFramePosMs)
        if (texTs > 0L && texTs != lastSurfaceFrameTimestampNs) {
            lastSurfaceFrameTimestampNs = texTs
        }
        if (curPosMs >= 0L) lastSurfaceFramePosMs = curPosMs
        if (lastFrame1AtMs > 0L && lastFrame2LoggedGen != attempt.binding.clipAttemptGen &&
            player?.playWhenReady == true && (frameMoved || texTs <= 0L)
        ) {
            lastFrame2LoggedGen = attempt.binding.clipAttemptGen
            Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=surface_frame_2 gen=${attempt.binding.clipAttemptGen} surface=$surfaceGen dtFromFrame1Ms=${now - lastFrame1AtMs} posMs=$curPosMs texTs=$texTs")
        }
        val isFirstForSurface = lastHeartbeatGen.get() != surfaceGen
        val dueHeartbeat = now - lastHeartbeatAtMs.get() >= 400L
        if (isFirstForSurface || dueHeartbeat) {
            lastHeartbeatGen.set(surfaceGen)
            lastHeartbeatAtMs.set(now)
            val readyPlayer = player?.playbackState == Player.STATE_READY
            session.dispatch(
                MediaIntent.SurfaceFrameUpdated(
                    attemptGen = attempt.binding.clipAttemptGen,
                    trackId = attempt.binding.trackKey,
                    videoUrl = attempt.videoUrl,
                    quality = attempt.binding.quality,
                    surfaceGen = surfaceGen,
                    transitionGen = attempt.binding.transitionGen,
                    atMs = now,
                    confirmFirstFrame = readyPlayer && !s.isFrameConfirmedForCurrentSurface,
                    positionMs = player?.currentPosition ?: -1L,
                )
            )
        }
    }

    val wantVideo: Boolean get() = session.state.value.wantVideo
    val inForeground: Boolean get() = session.state.value.appVisible
    val hasPlayerScreen: Boolean get() = session.state.value.playerScreenAttached

    fun currentQualityLabel(): String = session.state.value.qualityLabel

    fun setQuality(context: Context, quality: ClipQuality) {
        PlayerPreferences.setClipQuality(context, quality)
        session.dispatch(MediaIntent.SelectQuality(quality))
    }

    /** Suppresses and cancels non-essential next-track clip prefetch while active audio is starving. */
    fun setAudioStarving(starving: Boolean) {
        if (audioStarving == starving) return
        audioStarving = starving
        session.dispatch(MediaIntent.SetAudioStarving(starving))
    }

    fun prefetch(trackId: String, title: String, artist: String, durationMs: Long) {
        if (audioStarving) return
        syncRuntimeEnv()
        session.dispatch(MediaIntent.Prefetch(trackId, title, artist, durationMs))
    }

    fun prepare(trackId: String, title: String, artist: String, durationMs: Long) {
        syncRuntimeEnv()
        session.dispatch(MediaIntent.Prepare(trackId, title, artist, durationMs))
    }

    @androidx.annotation.MainThread
    fun attachPlayerScreen() = session.dispatch(MediaIntent.AttachPlayerScreen)

    @androidx.annotation.MainThread
    fun detachPlayerScreen() = session.dispatch(MediaIntent.DetachPlayerScreen)

    fun setOn(value: Boolean) = session.dispatch(MediaIntent.SetClipOn(value))

    fun setClipSound(value: Boolean) = session.dispatch(MediaIntent.SetClipSound(value))

    fun position(): Long = session.clipPositionMs()

    fun duration(): Long = session.clipDurationMs()

    /** Real buffered fraction [0f..1f] from unified LocalPlayer or follower ExoPlayer when known; null otherwise. */
    fun bufferedFraction(): Float? {
        if (unifiedModeActive) return LocalPlayer.bufferedFraction()
        val p = followerPlayer ?: return null
        val d = p.duration
        if (d == androidx.media3.common.C.TIME_UNSET || d <= 0L) return null
        val b = p.bufferedPosition
        return if (b > 0L) (b.toFloat() / d.toFloat()).coerceIn(0f, 1f) else null
    }

    fun seekTo(ms: Long) = session.dispatch(MediaIntent.SeekClip(ms))

    fun onAudioBuffering(buffering: Boolean, trackId: String) {
        syncRuntimeEnv()
        session.dispatch(MediaIntent.OnAudioBuffering(buffering, trackId))
    }

    fun onEnergyPolicyChanged() {
        syncRuntimeEnv()
        session.dispatch(MediaIntent.OnEnergyPolicyChanged)
    }

    /** True iff a fresh LocalPlayer track start should hold audio until the clip's first frame. */
    fun shouldHoldLocalStartForClip(mediaKey: String): Boolean {
        if (mediaKey.isBlank()) return false
        val s = session.state.value
        // A separate edit may take seconds to identify and align. Never pause
        // a known audio-only row for a speculative search.
        if (mediaKey.startsWith("ytm:") &&
            YtmParse.knownVideoType(mediaKey.removePrefix("ytm:")) == "MUSIC_VIDEO_TYPE_ATV" &&
            (s.clipState as? ClipState.Ready)?.trackId != mediaKey) return false
        // Do NOT require s.surfaces > 0 here: the barrier from audio-ready covers late/missing surface too.
        return (s.wantVideo || s.preferredMode == com.music.spotui.data.preferences.PreferredMediaMode.CLIP) &&
            s.appVisible &&
            s.playerScreenAttached &&
            !s.hasRemoteDevice &&
            !s.adPlaying &&
            !s.dataSaverActive &&
            s.musicVideoEnabled &&
            !s.clipFailed &&
            !s.clipResolveFailed
    }

    fun onLocalAudioHoldRequested(mediaKey: String) {
        if (mediaKey.isBlank()) return
        syncRuntimeEnv()
        session.dispatch(MediaIntent.AudioHoldRequested(mediaKey, session.state.value.clipAttemptGen))
    }

    fun registerAudioHold(mediaKey: String) = onLocalAudioHoldRequested(mediaKey)

    fun onLocalAudioReady(mediaKey: String) {
        if (mediaKey.isBlank()) return
        syncRuntimeEnv()
        session.dispatch(MediaIntent.AudioReadyForBarrier(mediaKey, session.state.value.clipAttemptGen))
    }

    fun onPlayIntentChanged(playIntent: Boolean) {
        session.dispatch(MediaIntent.PlayIntentChanged(session.state.value.trackKey, playIntent))
    }

    /** Rejoin only the failed companion clip. A paused or already prepared video is reusable. */
    fun onYtmAudioRetry(mediaKey: String) {
        if (session.state.value.needsVideoRetryOnResume(mediaKey)) session.dispatch(MediaIntent.RetryClip)
    }

    fun clearSession() = session.dispatch(MediaIntent.ClearSession)

    fun onBackground() = session.dispatch(MediaIntent.OnBackground)

    fun onForeground() {
        syncRuntimeEnv()
        val uri = SongPlayer.nowPlaying.value.uri
        val activeKey = if (uri.startsWith("ytmusic:track:")) {
            val vid = uri.removePrefix("ytmusic:track:").substringBefore('|').trim()
            if (vid.isNotBlank()) "ytm:$vid" else SongPlayer.currentTrackId
        } else {
            SongPlayer.currentTrackId
        }
        val cur = session.state.value
        session.dispatch(
            MediaIntent.UpdateTrackContext(
                trackKey = cur.trackKey,
                activeMediaTrackKey = activeKey,
                displayedTrackId = cur.displayedTrackId,
                actualTrackId = cur.actualTrackId,
                isYtm = cur.isYtm,
                title = Graph.currentSongState.title.value.ifBlank { cur.title },
                artist = Graph.currentSongState.singer.value.ifBlank { cur.artist },
                durationMs = SongPlayer.getDuration().takeIf { it > 0 } ?: cur.durationMs,
                canvasUrl = cur.canvasUrl,
                canvasFirstFrameShown = cur.canvasFirstFrameShown,
                allowCanvas = cur.allowCanvas,
                canvasLoading = cur.canvasLoading,
            )
        )
        session.dispatch(MediaIntent.OnForeground)
    }

    fun streamHeaders(url: String): Map<String, String> = YouTubeClipResolver.streamHeaders(url)

    private fun syncRuntimeEnv() {
        val policy = EnergySettings.state.value.policy
        session.dispatch(
            MediaIntent.UpdateEnvironment(
                playing = SongPlayer.isPlaying() || LocalPlayer.isClipStartHeld(),
                audioBuffering = SongPlayer.isBuffering,
                adPlaying = SongPlayer.adPlaying,
                hasRemoteDevice = SongPlayer.activeDevice.value != null,
                dataSaverActive = DataSaver.active,
                meteredNetwork = DataSaver.metered,
                musicVideoEnabled = MusicVideoPref.on,
                allowBackgroundLookups = policy.allowBackgroundLookups,
                policyMaxHeight = policy.videoMaxHeight,
            )
        )
    }

    private fun freshSource(url: String, quality: ClipQuality): VideoSource? {
        val key = sourceKey(url, quality)
        val lifetime = if (key.nativeYtm) 20 * 60_000L else 4 * 3_600_000L
        return streamStore.get(key)?.takeIf {
            SystemClock.elapsedRealtime() - it.at < lifetime &&
                it.maxHeight == key.cap &&
                it.selectedMaxHeight == quality.maxHeight
        }
    }

    private fun preloadStream(
        url: String, quality: ClipQuality, fresh: Boolean = false,
        deliveryBps: Long? = null, then: (() -> Unit)? = null,
    ) {
        if (!fresh && freshSource(url, quality) != null) {
            then?.invoke()
            return
        }
        val key = sourceKey(url, quality)
        val initialEpoch = streamStore.epochFor(url)
        streamStore.getPending(key)?.let { pending ->
            if (then != null) pending.listeners.add(then)
            if (fresh) pending.refresh = true
            return
        }
        val pending = StreamPreloadStore.Pending<() -> Unit>(epoch = initialEpoch)
        if (then != null) pending.listeners.add(then)
        streamStore.putPending(key, pending)
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            var attemptEpoch = streamStore.epochFor(url)
            var needsSignIn = false
            var networkFailure = false
            val vs = try {
                var built: VideoSource?
                do {
                    attemptEpoch = streamStore.epochFor(url)
                    val force = fresh || pending.refresh
                    pending.refresh = false
                    built = withContext(Dispatchers.IO) {
                        runCatching { buildSource(key, force, deliveryBps) }
                            .onFailure { error ->
                                if (error is kotlinx.coroutines.CancellationException) throw error
                                networkFailure = ClipLoadPolicy.transientNetwork(error)
                                needsSignIn = generateSequence(error) { it.cause }.take(8).any {
                                    it is org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
                                }
                                Log.w(TAG, "video stream failed: ${error.javaClass.simpleName}")
                            }
                            .getOrNull()
                    }
                    if (pending.refresh && pending.listeners.isEmpty()) return@launch
                } while (pending.refresh && !needsSignIn)
                built
            } finally {
                streamStore.removePending(key, pending)
            }
            if (vs != null) {
                if (!streamStore.complete(key, attemptEpoch, vs)) return@launch
                Log.i(TAG, "stream ready in ${SystemClock.elapsedRealtime() - t0} ms")
                pending.listeners.toList().forEach { it() }
            } else if (attemptEpoch == streamStore.epochFor(url)) {
                val current = session.state.value
                val ready = current.clipState as? ClipState.Ready ?: return@launch
                if (current.trackKey == ready.trackId && ready.videoUrl == url &&
                    current.selectedQuality == quality && key == sourceKey(url, quality)) {
                    session.dispatch(
                        MediaIntent.VideoPlaybackError(
                            trackId = ready.trackId,
                            videoUrl = url,
                            attemptGen = current.clipAttemptGen,
                            quality = quality,
                            transitionGen = current.transitionGen,
                            surfaceGen = current.activeSurfaceGen.takeIf { it > 0L },
                            errorKind = when {
                                needsSignIn -> ClipErrorKind.SIGN_IN_REQUIRED
                                networkFailure -> ClipErrorKind.NETWORK
                                else -> ClipErrorKind.STREAM_EXPIRED
                            },
                            reason = if (needsSignIn) "YouTube просит подтвердить, что вы не робот" else "Не удалось загрузить поток клипа",
                        )
                    )
                }
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer = ensureFollowerPlayer()

    private fun ensureFollowerPlayer(): ExoPlayer = followerPlayer ?: ExoPlayer.Builder(app)
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Fast initial playback while preserving a deep steady-state buffer for VPN / DASH segments.
                .setBufferDurationsMs(15_000, 45_000, 800, 3_000)
                .setBackBuffer(8_000, true)
                .build()
        )
        .build().also { np ->
            followerPlayer = np
            if (!unifiedModeActive) playerState.value = np
            np.volume = 0f
            np.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onDroppedVideoFrames(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    droppedFrames: Int,
                    elapsedMs: Long,
                ) {
                    Logbook.log("yt_trace: ref=${Logbook.aliasFor(activeAttempt?.videoUrl?.let(YouTubeSource::videoId))} stage=video_dropped count=$droppedFrames intervalMs=$elapsedMs")
                }
            })
            np.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    val attempt = verifyTaggedClipAttempt(
                        activeAttempt = activeAttempt,
                        mediaItemTag = np.currentMediaItem?.localConfiguration?.tag,
                        currentBinding = session.currentBinding(),
                        boundSurfaceGen = boundSurfaceGen,
                        boundSurfaceReady = boundSurfaceReady,
                        requireSurface = true,
                    ) ?: return
                    val binding = attempt.binding
                    Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=frame gen=${binding.clipAttemptGen} surface=${binding.surfaceGen} elapsedMs=${SystemClock.elapsedRealtime() - attempt.startedAtMs} posMs=${np.currentPosition} bufferMs=${np.totalBufferedDuration}")
                    renderedSerial++
                    lastFrame1AtMs = SystemClock.elapsedRealtime()
                    lastFrame2LoggedGen = -1L
                    Log.i(TAG, "first frame ${SystemClock.elapsedRealtime() - attempt.startedAtMs} ms after the switch")
                    session.dispatch(
                        MediaIntent.FirstFrameRendered(
                            attemptGen = binding.clipAttemptGen,
                            trackId = binding.trackKey,
                            videoUrl = attempt.videoUrl,
                            quality = binding.quality,
                            transitionGen = binding.transitionGen,
                            surfaceGen = binding.surfaceGen,
                            positionMs = np.currentPosition,
                        )
                    )
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    val attempt = verifyTaggedClipAttempt(
                        activeAttempt = activeAttempt,
                        mediaItemTag = np.currentMediaItem?.localConfiguration?.tag,
                        currentBinding = session.currentBinding(),
                        boundSurfaceGen = boundSurfaceGen,
                        boundSurfaceReady = boundSurfaceReady,
                        requireSurface = false,
                    ) ?: return
                    val binding = attempt.binding
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                        session.dispatch(
                            MediaIntent.VideoMetricsChanged(
                                aspectRatio = ratio,
                                trackId = binding.trackKey,
                                attemptGen = binding.clipAttemptGen,
                                quality = binding.quality,
                                transitionGen = binding.transitionGen,
                                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                            )
                        )
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val attempt = verifyTaggedClipAttempt(
                        activeAttempt = activeAttempt,
                        mediaItemTag = np.currentMediaItem?.localConfiguration?.tag,
                        currentBinding = session.currentBinding(),
                        boundSurfaceGen = boundSurfaceGen,
                        boundSurfaceReady = boundSurfaceReady,
                        requireSurface = false,
                    ) ?: return
                    val binding = attempt.binding
                    if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY) {
                        val phase = if (playbackState == Player.STATE_READY) "ready" else "buffering"
                        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=video_$phase gen=${binding.clipAttemptGen} posMs=${np.currentPosition} bufferMs=${np.totalBufferedDuration} audioMs=${SongPlayer.getCurrentPosition()}")
                        // BUG-3: STATE_READY alone never claims position advancement; only a real
                        // new SurfaceFrameUpdated heartbeat clears an active stall/wait deadline.
                        session.dispatch(
                            MediaIntent.ClipPlaybackStateChanged(
                                attemptGen = binding.clipAttemptGen,
                                trackId = binding.trackKey,
                                videoUrl = attempt.videoUrl,
                                quality = binding.quality,
                                buffering = playbackState == Player.STATE_BUFFERING,
                                positionAdvancing = false,
                                transitionGen = binding.transitionGen,
                                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                            )
                        )
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val attempt = verifyTaggedClipAttempt(
                        activeAttempt = activeAttempt,
                        mediaItemTag = np.currentMediaItem?.localConfiguration?.tag,
                        currentBinding = session.currentBinding(),
                        boundSurfaceGen = boundSurfaceGen,
                        boundSurfaceReady = boundSurfaceReady,
                        requireSurface = false,
                    ) ?: return
                    val binding = attempt.binding
                    val code = ClipLoadPolicy.status(error)
                    val kind = when {
                        ClipLoadPolicy.expired(code) -> ClipErrorKind.STREAM_EXPIRED
                        ClipLoadPolicy.transientNetwork(error) -> ClipErrorKind.NETWORK
                        else -> classifyPlaybackError(error)
                    }
                    Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=video_error gen=${binding.clipAttemptGen} kind=$kind code=${error.errorCode} http=${code ?: 0}")
                    warmedFor = null
                    activeAttempt = null
                    session.dispatch(
                        MediaIntent.VideoPlaybackError(
                            trackId = binding.trackKey,
                            videoUrl = attempt.videoUrl,
                            attemptGen = binding.clipAttemptGen,
                            quality = binding.quality,
                            transitionGen = binding.transitionGen,
                            surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                            errorKind = kind,
                            reason = when (kind) {
                                ClipErrorKind.DECODER -> "Ошибка декодера видео"
                                ClipErrorKind.STREAM_EXPIRED -> "Срок действия ссылки истёк"
                                else -> "Не удалось воспроизвести клип"
                            },
                        )
                    )
                }
            })
        }

    private fun classifyPlaybackError(error: PlaybackException): ClipErrorKind = when (error.errorCode) {
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> ClipErrorKind.DECODER
        else -> ClipErrorKind.PLAYBACK
    }

    private fun hardwareDecodes(mime: String): Boolean = synchronized(hwDecoders) {
        hwDecoders.getOrPut(mime) {
            if (Build.VERSION.SDK_INT < 29) return@getOrPut false
            runCatching {
                android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
                    !info.isEncoder && info.isHardwareAccelerated && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
                }
            }.getOrDefault(false)
        }
    }

    private fun buildSource(key: SourceKey, fresh: Boolean, deliveryBps: Long?): VideoSource {
        val (url, quality, maxHeight, nativeYtm) = key
        val t0 = SystemClock.elapsedRealtime()
        val info = YouTubeSource.playbackInfo(url, fresh, requireVideo = true)
        Log.i(TAG, "stream info in ${SystemClock.elapsedRealtime() - t0} ms")
        val allStreams = info.videoOnlyStreams.filter { it.height in 1..1080 }
        val streams = allStreams.filter { it.height <= maxHeight }.ifEmpty {
            val lowestHeight = allStreams.minOfOrNull { it.height }
            allStreams.filter { it.height == lowestHeight }
        }
        val heights = streams.map { it.height }.distinct().sortedDescending()
        val chosenCap = quality.maxHeight
        val preferredHeight = if (chosenCap != null) {
            minOf(chosenCap, maxHeight)
        } else {
            val autoStartCap = when {
                deliveryBps != null && deliveryBps in 1L..999_999L -> 360
                deliveryBps == null || deliveryBps < 2_000_000L -> 480
                else -> 720
            }
            minOf(autoStartCap, maxHeight)
        }
        val fits = streams.filter { it.height <= preferredHeight }.ifEmpty {
            streams.filter { it.height == streams.minOf { s -> s.height } }
        }
        val vp9 = hardwareDecodes("video/x-vnd.on2.vp9")
        fun rank(st: VideoStream): Int {
            val c = st.codec.orEmpty()
            return when {
                c.startsWith("avc") && st.format == MediaFormat.MPEG_4 -> 1
                vp9 && (c == "vp9" || c.startsWith("vp09.00")) && st.format == MediaFormat.WEBM -> 2
                else -> 0
            }
        }
        val candidates = fits.filter { rank(it) > 0 }.ifEmpty { fits }
        val v = fitVideoDelivery(candidates, quality == ClipQuality.AUTO, deliveryBps != null, deliveryBps) {
            it.itagItem?.bitrate ?: 0
        }.maxWithOrNull(compareBy({ it.height }, { rank(it) }))
            ?: error("no video stream")
        // BUG-10: Do NOT publish unbound resolution metrics from IO thread. Resolution/height metrics
        // are emitted in warm()/start() strictly after attaching and validating ClipEventBinding.
        Log.i(TAG, "video ${v.height}p ${v.codec}")
        val headers = streamHeaders(v.content)
        val http = if (nativeYtm && !fresh) clipHttpFactory(headers) else DefaultHttpDataSource.Factory()
            .apply { headers["User-Agent"]?.let { setUserAgent(it) } }
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
        val videoRef = Logbook.aliasFor(YouTubeSource.videoId(url))
        Logbook.log("yt_trace: ref=$videoRef stage=video_format height=${v.height} quality=${quality.name} fresh=$fresh")
        val delivery = ClipDelivery()
        val cachedVideoFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(SongPlayer.mediaCache(app))
            .setUpstreamDataSourceFactory {
                http.createDataSource().also { source ->
                    source.addTransferListener(ClipTransfer(videoRef, Logbook::log) { bps ->
                        delivery.sample(SystemClock.elapsedRealtime(), bps)
                    })
                }
            }
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val clipVid = YouTubeSource.videoId(url) ?: url.hashCode().toString()
        val videoClen = Regex("""[?&]clen=(\d+)""").find(v.content)?.groupValues?.get(1).orEmpty()
        val videoCacheKey = "clip_v:$clipVid:${v.height}:${v.codec.orEmpty()}:${v.itagItem?.id ?: v.id}:$videoClen"
        val videoMediaItem = MediaItem.Builder().setUri(v.content).setCustomCacheKey(videoCacheKey).build()
        val item = v.itagItem
        // Single progressive file with its own seek index. A synthetic DASH manifest
        // requires a separate range round trip for the index and subsequent chunks.
        // Keep the previous path on explicit recovery for incompatible containers.
        val videoManifest = if (fresh && item != null) {
            val mpd = org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
                .fromProgressiveStreamingUrl(v.content, item, info.duration)
            DashManifestParser().parse(Uri.parse(v.content), mpd.byteInputStream())
        } else null
        val a = info.audioStreams.filter { it.format == MediaFormat.M4A }.ifEmpty { info.audioStreams }
            .let { list -> list.filter { it.averageBitrate in 1..160 }.maxByOrNull { it.averageBitrate } ?: list.minByOrNull { it.averageBitrate } }
        var audioItem: MediaItem? = null
        var audioFactory: androidx.media3.datasource.DataSource.Factory? = null
        var audioManifest: androidx.media3.exoplayer.dash.manifest.DashManifest? = null
        if (a != null) {
            val h = streamHeaders(a.content)
            val ahttp = DefaultHttpDataSource.Factory()
                .apply { h["User-Agent"]?.let { setUserAgent(it) } }
                .setDefaultRequestProperties(h - "User-Agent")
                .setAllowCrossProtocolRedirects(true)
            val cachedAudioFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(SongPlayer.mediaCache(app))
                .setUpstreamDataSourceFactory(ahttp)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val audioClen = Regex("""[?&]clen=(\d+)""").find(a.content)?.groupValues?.get(1).orEmpty()
            val candidateItem = MediaItem.Builder()
                .setUri(a.content)
                .setCustomCacheKey("clip_a:$clipVid:${a.itagItem?.id ?: a.id}:${a.codec.orEmpty()}:${a.averageBitrate}:$audioClen")
                .build()
            runCatching {
                val ai = a.itagItem
                val parsedManifest = if (ai != null) {
                    val mpd = org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
                        .fromProgressiveStreamingUrl(a.content, ai, info.duration)
                    DashManifestParser().parse(Uri.parse(a.content), mpd.byteInputStream())
                } else null
                audioItem = candidateItem
                audioFactory = cachedAudioFactory
                audioManifest = parsedManifest
            }
        }
        return VideoSource(
            url = url,
            videoItem = videoMediaItem,
            videoFactory = cachedVideoFactory,
            videoManifest = videoManifest,
            durationMs = info.duration * 1000,
            at = SystemClock.elapsedRealtime(),
            maxHeight = maxHeight,
            audioItem = audioItem,
            audioFactory = audioFactory,
            audioManifest = audioManifest,
            selectedMaxHeight = chosenCap,
            actualHeight = v.height,
            delivery = delivery,
            videoBps = v.itagItem?.bitrate ?: 0,
            deliveryLimited = deliveryBps != null,
            heights = heights,
        )
    }

    private fun startUnifiedWatchdog(p: ExoPlayer, attempt: ClipAttempt) {
        unifiedWatchdogJob?.cancel()
        unifiedWatchdogJob = scope.launch {
            var lastTexTs = lastSurfaceFrameTimestampNs
            var lastPos = p.currentPosition
            var lastAdvanceAt = SystemClock.elapsedRealtime()
            var reboundOnce = false
            while (isActive && unifiedModeActive) {
                delay(750L)
                val s = session.state.value
                if (!s.clipOn || !s.appVisible || s.clipFailed) continue
                if (p.playbackState != Player.STATE_READY || !p.playWhenReady) {
                    lastAdvanceAt = SystemClock.elapsedRealtime()
                    continue
                }
                val now = SystemClock.elapsedRealtime()
                val texTs = lastSurfaceFrameTimestampNs
                val pos = p.currentPosition
                if (texTs != lastTexTs && texTs > 0L) {
                    lastTexTs = texTs
                    lastPos = pos
                    lastAdvanceAt = now
                    continue
                }
                if (pos > lastPos + 500L && now - lastAdvanceAt >= 3_500L) {
                    if (!reboundOnce) {
                        reboundOnce = true
                        lastAdvanceAt = now
                        boundTextureView?.let { tv ->
                            if (tv.isAvailable) runCatching { p.setVideoTextureView(tv) }
                        }
                        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=unified_surface_rebind gen=${attempt.binding.clipAttemptGen} posMs=$pos")
                    } else {
                        Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=unified_frozen_abort gen=${attempt.binding.clipAttemptGen} posMs=$pos")
                        val b = attempt.binding
                        session.dispatch(
                            MediaIntent.VideoPlaybackError(
                                trackId = b.trackKey,
                                videoUrl = attempt.videoUrl,
                                attemptGen = b.clipAttemptGen,
                                quality = b.quality,
                                transitionGen = b.transitionGen,
                                surfaceGen = b.surfaceGen,
                                reason = "Видео остановилось",
                            ),
                        )
                        return@launch
                    }
                }
            }
        }
    }

    private fun outputLagMs(): Long {
        if (session.state.value.hushed) return 0L
        return OutputLag.ms()
    }

    private fun sync(p: ExoPlayer, initial: AudioAlign.TimeMap) {
        syncJob?.cancel()
        driftBudget.reset()
        syncJob = scope.launch {
            var bufferingSince = -1L
            fun recoverSilentVideo(bps: Long?): Boolean {
                val attempt = verifyTaggedClipAttempt(
                    activeAttempt, p.currentMediaItem?.localConfiguration?.tag, session.currentBinding(),
                    boundSurfaceGen, boundSurfaceReady, requireSurface = true,
                ) ?: return false
                val b = attempt.binding
                Logbook.log("yt_trace: ref=${Logbook.aliasFor(YouTubeSource.videoId(attempt.videoUrl))} stage=video_recover gen=${b.clipAttemptGen} deliveryBps=${bps ?: -1}")
                p.pause()
                session.dispatch(MediaIntent.VideoPlaybackError(
                    trackId = b.trackKey, videoUrl = attempt.videoUrl, attemptGen = b.clipAttemptGen,
                    quality = b.quality, transitionGen = b.transitionGen, surfaceGen = b.surfaceGen,
                    reason = "Видео отстаёт от звука", deliveryBps = bps,
                ))
                return true
            }
            var lastSeekAt = 0L
            var serialAtSeek = -1L
            var catchingUp = false
            val audioMotion = AudioMotion()
            if (LocalPlayer.active.value) audioMotion.prime(LocalPlayer.position())
            val syncStartedAtMs = SystemClock.elapsedRealtime()
            var loggedVideoPlaySet = false
            var initialReadySynced = false
            var lastObservedVideoPosMs = -1L
            var lastProgressAtMs = SystemClock.elapsedRealtime()
            var frameConfirmedAtMs = 0L
            var frameConfirmedForGen = 0L
            fun setSpeed(target: Float) {
                if (abs(p.playbackParameters.speed - target) >= 0.01f) {
                    p.playbackParameters = PlaybackParameters(target)
                }
            }
            while (isActive && session.state.value.clipOn) {
                val s = session.state.value
                val nowMs = SystemClock.elapsedRealtime()
                val relAt = barrierReleasedAtMs
                val justReleased = relAt > 0L && nowMs - relAt in 0L..500L
                val ready = s.clipState as? ClipState.Ready
                val map = ready?.map ?: initial
                val playing = SongPlayer.isPlaying()
                val eligible = s.startBarrierState != StartBarrierState.WAITING && playing && !SongPlayer.isBuffering && s.appVisible && s.surfaces > 0 && boundSurfaceReady && SongPlayer.activeDevice.value == null
                val waitForLocal = eligible && LocalPlayer.active.value
                if (!waitForLocal) audioMotion.reset()
                val shown = eligible && (!waitForLocal ||
                    justReleased ||
                    audioMotion.advancing(LocalPlayer.position(), nowMs))
                if (p.playWhenReady != shown) {
                    p.playWhenReady = shown
                    if (shown && !loggedVideoPlaySet) {
                        loggedVideoPlaySet = true
                        val b = activeAttempt?.binding
                        val vUrl = activeAttempt?.videoUrl
                        Logbook.log("yt_trace: ref=${Logbook.aliasFor(vUrl?.let(YouTubeSource::videoId))} stage=video_play_set gen=${b?.clipAttemptGen ?: 0L} surface=${b?.surfaceGen ?: 0L} audioMs=${LocalPlayer.position()} videoMs=${p.currentPosition}")
                    }
                }
                val activeKey = activeMediaTrackKey()
                val sounding = shown && s.clipSound && warmedFor?.sound == true &&
                    p.isPlaying && activeKey == s.trackKey && !SongPlayer.adPlaying && !LocalPlayer.active.value
                session.dispatch(MediaIntent.SetHush(sounding))
                p.volume = if (session.state.value.hushed) 1f else 0f
                val rate = if (LocalPlayer.active.value) LocalPlayer.rate() else 1f
                // A held audio clock cannot advance. Keep the delivery watchdog alive during that wait.
                val pairedWait = LocalPlayer.active.value && s.startBarrierState == StartBarrierState.WAITING &&
                    s.appVisible && s.playerScreenAttached && s.playIntent && boundSurfaceReady
                if ((waitForLocal || pairedWait) && p.playbackState == Player.STATE_BUFFERING &&
                    s.selectedQuality == ClipQuality.AUTO && ready != null && !s.clipRetrying
                ) {
                    val now = SystemClock.elapsedRealtime()
                    if (bufferingSince < 0) bufferingSince = now
                    val source = freshSource(ready.videoUrl, s.selectedQuality)
                    if (now - bufferingSince >= 1_500L && source != null && !source.deliveryLimited &&
                        source.heights.any { it < source.actualHeight }
                    ) {
                        val bps = source.delivery.limit(now)
                        if (bps != null && bps < source.videoBps && recoverSilentVideo(bps)) return@launch
                    }
                } else bufferingSince = -1L
                if (!shown) {
                    if (!pairedWait) bufferingSince = -1L
                    driftBudget.reset()
                    initialReadySynced = false
                    lastObservedVideoPosMs = -1L
                    lastProgressAtMs = SystemClock.elapsedRealtime()
                    frameConfirmedAtMs = 0L
                    frameConfirmedForGen = 0L
                    setSpeed(rate)
                    // Use frame-paced polling only during the brief launch wait so Frame 2 follows audio motion quickly.
                    val launchWindow = SystemClock.elapsedRealtime() - syncStartedAtMs < 1_500L
                    val sleepMs = if (waitForLocal) (if (launchWindow) 16L else 50L) else if (pairedWait) 100L else 250L
                    kotlinx.coroutines.withTimeoutOrNull(sleepMs) { syncWake.receive() }
                    continue
                }
                if (p.playbackState == Player.STATE_READY) {
                    val attempt = activeAttempt
                    val binding = attempt?.binding
                    if (p.duration > 0 && binding != null) {
                        session.dispatch(
                            MediaIntent.VideoMetricsChanged(
                                videoDurationMs = p.duration,
                                trackId = binding.trackKey,
                                attemptGen = binding.clipAttemptGen,
                                quality = binding.quality,
                                transitionGen = binding.transitionGen,
                                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                            )
                        )
                    }
                    val target = map.toVideo((SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0)).coerceAtLeast(0L)
                    val now = SystemClock.elapsedRealtime()
                    if (s.isFrameConfirmedForCurrentSurface && s.activeSurfaceGen > 0L) {
                        if (frameConfirmedForGen != s.activeSurfaceGen) {
                            frameConfirmedForGen = s.activeSurfaceGen
                            frameConfirmedAtMs = now
                        }
                    } else {
                        frameConfirmedForGen = 0L
                        frameConfirmedAtMs = 0L
                    }
                    val videoPos = p.currentPosition
                    val posAdvanced = videoPos != lastObservedVideoPosMs
                    if (posAdvanced) {
                        lastObservedVideoPosMs = videoPos
                        lastProgressAtMs = now
                    }
                    val updateGen = lastSurfaceUpdateGen.get()
                    val updateAt = lastSurfaceUpdateAtMs.get()
                    val surfaceFresh = s.activeSurfaceGen > 0L && updateGen == s.activeSurfaceGen && updateAt > 0L && (now - updateAt) < 2_500L
                    val surfaceFrozen = s.isFrameConfirmedForCurrentSurface && s.activeSurfaceGen > 0L && (
                        (updateGen == s.activeSurfaceGen && updateAt > 0L && (now - updateAt) >= 2_500L) ||
                            (updateGen != s.activeSurfaceGen && frameConfirmedAtMs > 0L && (now - frameConfirmedAtMs) >= 2_500L)
                        )
                    val outputHealthy = surfaceFresh || (posAdvanced && !surfaceFrozen)
                    if (outputHealthy && !surfaceFrozen) {
                        if (s.clipStalled && binding != null && attempt != null) {
                            session.dispatch(
                                MediaIntent.ClipPlaybackStateChanged(
                                    attemptGen = binding.clipAttemptGen,
                                    trackId = binding.trackKey,
                                    videoUrl = attempt.videoUrl,
                                    quality = binding.quality,
                                    buffering = false,
                                    positionAdvancing = true,
                                    transitionGen = binding.transitionGen,
                                    surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                                )
                            )
                        }
                    } else if (s.isFrameConfirmedForCurrentSurface && !s.clipStalled && binding != null && attempt != null &&
                        (surfaceFrozen || now - lastProgressAtMs >= 1_500L)
                    ) {
                        session.dispatch(
                            MediaIntent.ClipPlaybackStateChanged(
                                attemptGen = binding.clipAttemptGen,
                                trackId = binding.trackKey,
                                videoUrl = attempt.videoUrl,
                                quality = binding.quality,
                                buffering = false,
                                positionAdvancing = false,
                                transitionGen = binding.transitionGen,
                                surfaceGen = binding.surfaceGen.takeIf { it > 0L },
                            )
                        )
                    }
                    val drift = videoPos - target
                    if (abs(drift) < 120 || !waitForLocal) catchingUp = false
                    val frameAfterSeek = renderedSerial != serialAtSeek ||
                        (updateGen == s.activeSurfaceGen && updateAt > lastSeekAt)
                    val cold = if (waitForLocal && !s.hushed && frameAfterSeek)
                        driftBudget.tick(now, drift, p.totalBufferedDuration) else DriftAction.NORMAL
                    if (cold == DriftAction.RECOVER && recoverSilentVideo(null)) return@launch
                    val decision = if (cold == DriftAction.SEEK) SyncDecision(SyncActionKind.HARD_SEEK, rate)
                    else evaluateClipSync(
                        driftMs = drift,
                        hushed = session.state.value.hushed,
                        playing = playing,
                        rate = rate,
                        nowMs = now,
                        lastSeekAtMs = lastSeekAt,
                        initialReadySynced = initialReadySynced,
                        localAudio = waitForLocal,
                        catchingUp = catchingUp,
                        videoBufferedMs = p.totalBufferedDuration,
                        frameAfterSeek = frameAfterSeek,
                    )
                    initialReadySynced = true
                    when (decision.action) {
                        SyncActionKind.HARD_SEEK -> {
                            lastSeekAt = now
                            serialAtSeek = renderedSerial
                            catchingUp = waitForLocal
                            Logbook.log("clip: ${drift} ms off at ${SongPlayer.getCurrentPosition()} ms of the song, put back")
                            p.setSeekParameters(if (!s.firstFrameRendered) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT)
                            p.seekTo(target)
                            setSpeed(decision.speed)
                        }
                        SyncActionKind.ADJUST_SPEED, SyncActionKind.RESET_SPEED -> setSpeed(decision.speed)
                        SyncActionKind.NONE -> Unit
                    }
                }
                delay(150)
            }
        }
    }

    private fun activeMediaTrackKey(): String {
        val uri = SongPlayer.nowPlaying.value.uri
        if (uri.startsWith("ytmusic:track:")) {
            val vid = uri.removePrefix("ytmusic:track:").substringBefore('|').trim()
            if (vid.isNotBlank()) return "ytm:$vid"
        }
        return SongPlayer.currentTrackId
    }
}

internal enum class SyncActionKind {
    NONE,
    HARD_SEEK,
    ADJUST_SPEED,
    RESET_SPEED,
}

internal data class SyncDecision(
    val action: SyncActionKind,
    val speed: Float = 1f,
)

internal fun evaluateClipSync(
    driftMs: Long,
    hushed: Boolean,
    playing: Boolean,
    rate: Float,
    nowMs: Long,
    lastSeekAtMs: Long,
    initialReadySynced: Boolean,
    localAudio: Boolean = false,
    frameAfterSeek: Boolean = true,
    catchingUp: Boolean = false,
    videoBufferedMs: Long = Long.MAX_VALUE,
): SyncDecision {
    val absDrift = abs(driftMs)
    // An exact Media3 seek can itself cost half a second on this path. Correct that
    // residual delay by pacing the silent picture instead of discarding it again.
    val pacingLocalVideo = localAudio && !hushed
    if (!frameAfterSeek) return SyncDecision(SyncActionKind.RESET_SPEED, rate)
    // After slow seeks another seek to "now" just moves the target again. Let the
    // silent video catch up once. A large user jump still has to reposition immediately.
    // A cold seek beyond the buffered tail can take longer than the original
    // drift. Keep filling this request rather than restarting it every few seconds.
    // User seeks are delivered separately to seekVideo and large jumps still win.
    if (pacingLocalVideo && playing && driftMs in -15_000L..-4_001L &&
        videoBufferedMs < absDrift + 800L) {
        return SyncDecision(SyncActionKind.RESET_SPEED, rate)
    }
    if (pacingLocalVideo && playing && catchingUp && driftMs in -4000L..-120L) {
        return SyncDecision(SyncActionKind.ADJUST_SPEED, rate * (1f - driftMs / 2500f).coerceAtMost(1.3f))
    }
    if (!initialReadySynced && absDrift > (if (pacingLocalVideo) 800L else 150L)) {
        return SyncDecision(SyncActionKind.HARD_SEEK, rate)
    }
    val hardThreshold = if (pacingLocalVideo) 800L else if (hushed) 600L else 450L
    val cooldownMs = if (hushed || pacingLocalVideo) 2_000L else 800L
    if (absDrift > hardThreshold && nowMs - lastSeekAtMs > cooldownMs) {
        return SyncDecision(SyncActionKind.HARD_SEEK, rate)
    }
    return when {
        hushed && absDrift > 120L ->
            SyncDecision(SyncActionKind.ADJUST_SPEED, rate * (1f - driftMs / 4000f).coerceIn(0.97f, 1.03f))
        hushed ->
            if (absDrift < 50L) SyncDecision(SyncActionKind.RESET_SPEED, rate)
            else SyncDecision(SyncActionKind.NONE)
        playing && absDrift > 120L ->
            SyncDecision(SyncActionKind.ADJUST_SPEED, rate * (1f - driftMs / 2400f).coerceIn(0.92f, 1.08f))
        absDrift < 60L ->
            SyncDecision(SyncActionKind.RESET_SPEED, rate)
        else ->
            SyncDecision(SyncActionKind.NONE)
    }
}

/**
 * BUG-6: Pure callback guard verifying that the MediaItem's immutable [ClipAttempt] tag matches
 * both the active controller attempt and the current session [ClipEventBinding].
 */
internal fun verifyTaggedClipAttempt(
    activeAttempt: MusicVideoController.ClipAttempt?,
    mediaItemTag: Any?,
    currentBinding: ClipEventBinding,
    boundSurfaceGen: Long,
    boundSurfaceReady: Boolean,
    requireSurface: Boolean,
): MusicVideoController.ClipAttempt? {
    val active = activeAttempt ?: return null
    val tagged = mediaItemTag as? MusicVideoController.ClipAttempt ?: return null
    val bindingMatches = tagged.binding == active.binding ||
        canAdoptWarmedAttempt(tagged.binding, active.binding) ||
        (active.reboundFromSurfaceGen > 0L && tagged.binding.surfaceGen == active.reboundFromSurfaceGen &&
            canRebindWarmSurface(tagged.binding, active.binding))
    if (!bindingMatches || tagged.videoUrl != active.videoUrl) return null
    if (requireSurface && (active.binding.surfaceGen <= 0L || active.binding.surfaceGen != boundSurfaceGen || !boundSurfaceReady)) {
        return null
    }
    if (!active.binding.matches(currentBinding, requireSurface = requireSurface)) return null
    return active
}

/**
 * Epoch-guarded stream cache and in-flight listener registry for [MusicVideoController].
 * Prevents stale resolves from populating the cache after track switches or invalidations,
 * preserves active `clipOn` listeners across global invalidations, and ensures fast
 * background->foreground returns never attach to a superseded in-flight request (BUG-8).
 */
internal class StreamPreloadStore<K : Any, V : Any>(
    private val maxCached: Int = 8,
    private val urlOf: (K) -> String,
) {
    class Pending<L>(val epoch: Long = 0L) {
        val listeners = mutableListOf<L>()
        var refresh = false
    }

    private val sources = object : LinkedHashMap<K, V>(maxCached, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > maxCached
    }
    private val waiting = HashMap<K, Pending<() -> Unit>>()
    private var globalEpoch = 0L
    private val urlEpochs = HashMap<String, Long>()

    fun epochFor(url: String): Long = globalEpoch + (urlEpochs[url] ?: 0L)

    fun bumpGlobalEpoch(): Long {
        globalEpoch++
        // BUG-8: Mark old pending entries superseded and clear map so a fast foreground return starts a live request.
        waiting.values.forEach {
            it.refresh = true
            it.listeners.clear()
        }
        waiting.clear()
        return globalEpoch
    }

    fun get(key: K): V? = sources[key]

    fun getPending(key: K): Pending<() -> Unit>? {
        val pending = waiting[key] ?: return null
        return if (pending.epoch == epochFor(urlOf(key))) pending else null
    }

    fun putPending(key: K, pending: Pending<() -> Unit>) {
        waiting[key] = pending
    }

    fun removePending(key: K, pending: Pending<() -> Unit>) {
        if (waiting[key] === pending) waiting.remove(key)
    }

    fun invalidate(videoUrl: String?, keepActiveListeners: Boolean) {
        if (videoUrl == null) {
            globalEpoch++
            sources.clear()
        } else {
            urlEpochs[videoUrl] = (urlEpochs[videoUrl] ?: 0L) + 1L
            sources.keys.removeAll { urlOf(it) == videoUrl }
        }
        waiting.forEach { (key, pending) ->
            if (videoUrl == null || urlOf(key) == videoUrl) {
                pending.refresh = true
                if (videoUrl == null && !keepActiveListeners) pending.listeners.clear()
            }
        }
        if (videoUrl == null && !keepActiveListeners) {
            waiting.clear()
        }
    }

    fun complete(key: K, attemptEpoch: Long, value: V?): Boolean {
        if (value == null || attemptEpoch != epochFor(urlOf(key))) return false
        sources[key] = value
        return true
    }
}


/** Local ExoPlayer can report isPlaying before its audio clock actually begins to move. */
internal class AudioMotion {
    private var position = -1L
    private var movedAt = -1L

    fun reset() {
        position = -1L
        movedAt = -1L
    }

    /** Seeds the baseline position at barrier release so the very first advance is detected immediately. */
    fun prime(initialPosition: Long) {
        position = initialPosition
        movedAt = -1L
    }

    fun advancing(pos: Long, now: Long): Boolean {
        val delta = pos - position
        if (position < 0 || delta !in 0L..1_500L) movedAt = -1L
        else if (delta > 0L) movedAt = now
        position = pos
        return movedAt >= 0L && now - movedAt < 450L
    }
}

internal fun MediaSessionState.needsVideoRetryOnResume(mediaKey: String): Boolean =
    trackKey == mediaKey && playIntent && appVisible && playerScreenAttached &&
        preferredMode == com.music.spotui.data.preferences.PreferredMediaMode.CLIP &&
        canRetryClip && !clipRetrying
