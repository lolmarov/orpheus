package com.music.spotui.video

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
    val player: ExoPlayer? get() = playerState.value

    private data class VideoSource(
        val url: String,
        val source: MediaSource,
        val durationMs: Long,
        val at: Long,
        val maxHeight: Int,
        val audio: MediaSource? = null,
        val selectedMaxHeight: Int? = null,
        val actualHeight: Int = 0,
        val heights: List<Int> = emptyList(),
    )

    // Accessed on Main. The same video may be resolving for two different quality choices.
    private data class SourceKey(val url: String, val quality: ClipQuality, val cap: Int)
    private fun sourceKey(url: String, quality: ClipQuality) =
        SourceKey(url, quality, EnergySettings.state.value.policy.videoMaxHeight)
    private val streamStore = StreamPreloadStore<SourceKey, VideoSource>(maxCached = 8) { it.url }
    private val hwDecoders = HashMap<String, Boolean>()
    private val hushLock = Mutex()
    private val _firstFrameRendered = mutableStateOf(false)
    val firstFrameRendered: State<Boolean> get() = _firstFrameRendered

    private data class ClipAttempt(
        val gen: Long,
        val trackId: String,
        val videoUrl: String,
        val quality: ClipQuality,
        val surfaceToken: Any?,
        val startedAtMs: Long,
    )

    private var syncJob: Job? = null
    private var boundTextureView: android.view.TextureView? = null
    private var boundSurfaceReady = false
    @Volatile private var activeAttempt: ClipAttempt? = null
    @Volatile private var warmedFor: WarmKey? = null
    private var activeStartTrackId: String? = null

    private fun setFirstFrameRendered(rendered: Boolean) {
        if (_firstFrameRendered.value != rendered) {
            _firstFrameRendered.value = rendered
        }
    }

    private val playbackPort = object : ClipPlaybackPort {
        override fun preload(videoUrl: String, quality: ClipQuality, fresh: Boolean, onReady: () -> Unit) {
            preloadStream(videoUrl, quality, fresh, onReady)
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
                val p = ensurePlayer()
                val warmTarget = ready.map.toVideo(songPositionMs + 400 - outputLagMs()).coerceAtLeast(0L)
                p.playWhenReady = false
                if (p.playbackState != Player.STATE_IDLE) p.stop()
                p.setMediaSource(vs.source)
                p.seekTo(warmTarget)
                p.prepare()
                warmedFor = WarmKey(sourceKey(ready.videoUrl, quality), false)
                session.dispatch(
                    MediaIntent.VideoMetricsChanged(
                        videoDurationMs = vs.durationMs,
                        activeHeight = vs.actualHeight.takeIf { it > 0 },
                        availableHeights = vs.heights.takeIf { it.isNotEmpty() },
                    )
                )
            }
        }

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
            val vs = freshSource(ready.videoUrl, quality)
            if (vs == null) {
                preloadStream(ready.videoUrl, quality) {
                    val cur = session.state.value
                    if (cur.clipOn && ready.trackId == cur.trackKey) {
                        start(ready, cur.selectedQuality, cur.clipSound, SongPlayer.getCurrentPosition(), SongPlayer.isPlaying(), SongPlayer.isBuffering)
                    }
                }
                return
            }
            session.dispatch(
                MediaIntent.VideoMetricsChanged(
                    videoDurationMs = vs.durationMs,
                    activeHeight = vs.actualHeight.takeIf { it > 0 },
                    availableHeights = vs.heights.takeIf { it.isNotEmpty() },
                )
            )
            val p = ensurePlayer()
            val audioSource = vs.audio
            val withSound = clipSound && audioSource != null && !LocalPlayer.active.value
            val key = WarmKey(sourceKey(ready.videoUrl, quality), withSound)
            val target = ready.map.toVideo((SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0)).coerceAtLeast(0L)
            p.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            activeAttempt = ClipAttempt(
                gen = s.clipAttemptGen,
                trackId = ready.trackId,
                videoUrl = ready.videoUrl,
                quality = quality,
                surfaceToken = boundTextureView,
                startedAtMs = t0,
            )
            if (warmedFor != key || p.playbackState == Player.STATE_IDLE) {
                activeStartTrackId = ready.trackId
                setFirstFrameRendered(false)
                if (p.playbackState != Player.STATE_IDLE) p.stop()
                p.setMediaSource(if (withSound) MergingMediaSource(true, vs.source, audioSource) else vs.source)
                p.seekTo(target)
                p.prepare()
                warmedFor = key
            } else {
                p.seekTo(target)
            }
            p.playWhenReady = SongPlayer.isPlaying() && !SongPlayer.isBuffering && session.state.value.surfaces > 0 && boundSurfaceReady
            session.dispatch(
                MediaIntent.ClipPlaybackStateChanged(
                    attemptGen = s.clipAttemptGen,
                    trackId = ready.trackId,
                    videoUrl = ready.videoUrl,
                    quality = quality,
                    buffering = p.playbackState == Player.STATE_BUFFERING,
                    positionAdvancing = true,
                )
            )
            sync(p, ready.map)
        }

        override fun stop(clearMedia: Boolean) {
            syncJob?.cancel()
            activeAttempt = null
            setFirstFrameRendered(false)
            warmedFor = null
            if (clearMedia) {
                streamStore.bumpGlobalEpoch()
                activeStartTrackId = null
            }
            player?.let { p ->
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
            player?.let { p ->
                if (p.playbackState != Player.STATE_IDLE && p.mediaItemCount > 0) {
                    p.setSeekParameters(SeekParameters.EXACT)
                    p.seekTo(videoMs.coerceAtLeast(0L))
                }
            }
        }

        override fun applyHush(hushed: Boolean) {
            player?.volume = if (hushed) 1f else 0f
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
        onVisibleClipStateChanged = { key, visible -> SongPlayer.onVisibleClipStateChanged(key, visible) },
        initialPreferredMode = PlayerPreferences.preferredModeFlow.value,
        initialClipQuality = PlayerPreferences.clipQualityFlow.value,
        initialClipSound = false,
        initialMusicVideoEnabled = MusicVideoPref.onFlow.value,
    )

    init {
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

    @androidx.annotation.MainThread
    fun ensurePlayerReady(): ExoPlayer = ensurePlayer()

    @androidx.annotation.MainThread
    fun attachSurface(player: ExoPlayer, view: android.view.TextureView) {
        val prevSurfaces = surfaces
        boundTextureView = view
        activeAttempt = activeAttempt?.copy(surfaceToken = view)
        setFirstFrameRendered(false)
        boundSurfaceReady = view.isAvailable
        player.setVideoTextureView(view)
        surfaces++
        if (view.isAvailable && prevSurfaces > 0) {
            session.dispatch(MediaIntent.SurfaceAvailable)
        }
    }

    @androidx.annotation.MainThread
    fun detachSurface(player: ExoPlayer?, view: android.view.TextureView?, decrementSurface: Boolean) {
        if (boundTextureView === view) {
            boundTextureView = null
            boundSurfaceReady = false
            activeAttempt = activeAttempt?.copy(surfaceToken = null)
            setFirstFrameRendered(false)
        }
        if (player != null && view != null) player.clearVideoTextureView(view)
        if (decrementSurface) surfaces--
    }

    @androidx.annotation.MainThread
    fun onSurfaceTextureAvailable(view: android.view.TextureView) {
        if (boundTextureView !== view) return
        if (boundSurfaceReady) return
        boundSurfaceReady = true
        activeAttempt = activeAttempt?.copy(surfaceToken = view)
        session.dispatch(MediaIntent.SurfaceAvailable)
    }

    val wantVideo: Boolean get() = session.state.value.wantVideo
    val inForeground: Boolean get() = session.state.value.appVisible
    val hasPlayerScreen: Boolean get() = session.state.value.playerScreenAttached

    fun currentQualityLabel(): String = session.state.value.qualityLabel

    fun setQuality(context: Context, quality: ClipQuality) {
        PlayerPreferences.setClipQuality(context, quality)
        session.dispatch(MediaIntent.SelectQuality(quality))
    }

    fun prefetch(trackId: String, title: String, artist: String, durationMs: Long) {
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

    fun seekTo(ms: Long) = session.dispatch(MediaIntent.SeekClip(ms))

    fun onAudioBuffering(buffering: Boolean, trackId: String) {
        syncRuntimeEnv()
        session.dispatch(MediaIntent.OnAudioBuffering(buffering, trackId))
    }

    fun onEnergyPolicyChanged() {
        syncRuntimeEnv()
        session.dispatch(MediaIntent.OnEnergyPolicyChanged)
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
                playing = SongPlayer.isPlaying(),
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

    private fun freshSource(url: String, quality: ClipQuality): VideoSource? =
        streamStore.get(sourceKey(url, quality))?.takeIf {
            SystemClock.elapsedRealtime() - it.at < 4 * 3_600_000L &&
                it.maxHeight == EnergySettings.state.value.policy.videoMaxHeight &&
                it.selectedMaxHeight == quality.maxHeight
        }

    private fun preloadStream(url: String, quality: ClipQuality, fresh: Boolean = false, then: (() -> Unit)? = null) {
        if (!fresh && freshSource(url, quality) != null) {
            then?.invoke()
            return
        }
        val key = sourceKey(url, quality)
        streamStore.getPending(key)?.let { pending ->
            if (then != null) pending.listeners.add(then)
            if (fresh) pending.refresh = true
            return
        }
        val pending = StreamPreloadStore.Pending<() -> Unit>()
        if (then != null) pending.listeners.add(then)
        streamStore.putPending(key, pending)
        scope.launch {
            val t0 = SystemClock.elapsedRealtime()
            var attemptEpoch = streamStore.epochFor(url)
            val vs = try {
                var built: VideoSource?
                do {
                    attemptEpoch = streamStore.epochFor(url)
                    val force = fresh || pending.refresh
                    pending.refresh = false
                    built = withContext(Dispatchers.IO) {
                        runCatching { buildSource(url, quality, force, key.cap) }
                            .onFailure { Log.w(TAG, "video stream failed: ${it.message}") }
                            .getOrNull()
                    }
                    if (pending.refresh && pending.listeners.isEmpty()) return@launch
                } while (pending.refresh)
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
                        )
                    )
                }
            }
        }
    }

    private fun ensurePlayer(): ExoPlayer = player ?: ExoPlayer.Builder(app)
        .setLoadControl(
            DefaultLoadControl.Builder()
                // Fast initial playback while preserving a deep steady-state buffer for VPN / DASH segments.
                .setBufferDurationsMs(15_000, 45_000, 500, 1_200)
                .setBackBuffer(8_000, true)
                .build()
        )
        .build().also { np ->
            playerState.value = np
            np.volume = 0f
            np.addListener(object : Player.Listener {
                override fun onRenderedFirstFrame() {
                    val attempt = activeAttempt ?: return
                    if (attempt.surfaceToken !== boundTextureView || !boundSurfaceReady) return
                    Log.i(TAG, "first frame ${SystemClock.elapsedRealtime() - attempt.startedAtMs} ms after the switch")
                    session.dispatch(
                        MediaIntent.FirstFrameRendered(
                            attemptGen = attempt.gen,
                            trackId = attempt.trackId,
                            videoUrl = attempt.videoUrl,
                            quality = attempt.quality,
                        )
                    )
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    val attempt = activeAttempt ?: return
                    if (videoSize.width > 0 && videoSize.height > 0) {
                        val ratio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
                        session.dispatch(
                            MediaIntent.VideoMetricsChanged(
                                aspectRatio = ratio,
                                attemptGen = attempt.gen,
                                quality = attempt.quality,
                            )
                        )
                    }
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    val attempt = activeAttempt ?: return
                    if (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY) {
                        session.dispatch(
                            MediaIntent.ClipPlaybackStateChanged(
                                attemptGen = attempt.gen,
                                trackId = attempt.trackId,
                                videoUrl = attempt.videoUrl,
                                quality = attempt.quality,
                                buffering = playbackState == Player.STATE_BUFFERING,
                                positionAdvancing = true,
                            )
                        )
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    val attempt = activeAttempt ?: return
                    Log.w(TAG, "playback error: ${error.message}")
                    warmedFor = null
                    activeAttempt = null
                    session.dispatch(
                        MediaIntent.VideoPlaybackError(
                            trackId = attempt.trackId,
                            videoUrl = attempt.videoUrl,
                            attemptGen = attempt.gen,
                            quality = attempt.quality,
                        )
                    )
                }
            })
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

    private fun buildSource(url: String, quality: ClipQuality, fresh: Boolean, maxHeight: Int): VideoSource {
        val t0 = SystemClock.elapsedRealtime()
        val info = YouTubeSource.info(url, fresh = fresh)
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
            minOf(720, maxHeight)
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
        val v = fits.filter { rank(it) > 0 }.maxWithOrNull(compareBy({ it.height }, { rank(it) }))
            ?: fits.maxByOrNull { it.height }
            ?: error("no video stream")
        scope.launch(Dispatchers.Main) {
            session.dispatch(MediaIntent.VideoMetricsChanged(activeHeight = v.height, availableHeights = heights))
        }
        Log.i(TAG, "video ${v.height}p ${v.codec}")
        val headers = streamHeaders(v.content)
        val http = DefaultHttpDataSource.Factory()
            .apply { headers["User-Agent"]?.let { setUserAgent(it) } }
            .setDefaultRequestProperties(headers - "User-Agent")
            .setAllowCrossProtocolRedirects(true)
        val cachedVideoFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
            .setCache(SongPlayer.mediaCache(app))
            .setUpstreamDataSourceFactory(http)
            .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val clipVid = YouTubeSource.videoId(url) ?: url.hashCode().toString()
        val videoCacheKey = "clip_v:$clipVid:${v.height}:${v.codec.orEmpty()}"
        val videoMediaItem = MediaItem.Builder().setUri(v.content).setCustomCacheKey(videoCacheKey).build()
        val item = v.itagItem
        val source = if (item != null) {
            val mpd = org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
                .fromProgressiveStreamingUrl(v.content, item, info.duration)
            val manifest = DashManifestParser().parse(Uri.parse(v.content), mpd.byteInputStream())
            DashMediaSource.Factory(cachedVideoFactory).createMediaSource(manifest, videoMediaItem)
        } else {
            ProgressiveMediaSource.Factory(cachedVideoFactory).createMediaSource(videoMediaItem)
        }
        val a = info.audioStreams.filter { it.format == MediaFormat.M4A }.ifEmpty { info.audioStreams }
            .let { list -> list.filter { it.averageBitrate in 1..160 }.maxByOrNull { it.averageBitrate } ?: list.minByOrNull { it.averageBitrate } }
        val audio = a?.let { st ->
            val h = streamHeaders(st.content)
            val ahttp = DefaultHttpDataSource.Factory()
                .apply { h["User-Agent"]?.let { setUserAgent(it) } }
                .setDefaultRequestProperties(h - "User-Agent")
                .setAllowCrossProtocolRedirects(true)
            val cachedAudioFactory = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(SongPlayer.mediaCache(app))
                .setUpstreamDataSourceFactory(ahttp)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val audioMediaItem = MediaItem.Builder()
                .setUri(st.content)
                .setCustomCacheKey("clip_a:$clipVid:${st.averageBitrate}")
                .build()
            runCatching {
                val ai = st.itagItem
                if (ai != null) {
                    val mpd = org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
                        .fromProgressiveStreamingUrl(st.content, ai, info.duration)
                    DashMediaSource.Factory(cachedAudioFactory).createMediaSource(DashManifestParser().parse(Uri.parse(st.content), mpd.byteInputStream()), audioMediaItem)
                } else ProgressiveMediaSource.Factory(cachedAudioFactory).createMediaSource(audioMediaItem)
            }.getOrNull()
        }
        return VideoSource(
            url = url,
            source = source,
            durationMs = info.duration * 1000,
            at = SystemClock.elapsedRealtime(),
            maxHeight = maxHeight,
            audio = audio,
            selectedMaxHeight = chosenCap,
            actualHeight = v.height,
            heights = heights,
        )
    }

    private fun outputLagMs(): Long {
        if (session.state.value.hushed) return 0L
        return OutputLag.ms()
    }

    private fun sync(p: ExoPlayer, initial: AudioAlign.TimeMap) {
        syncJob?.cancel()
        syncJob = scope.launch {
            var lastSeekAt = 0L
            var initialReadySynced = false
            var lastObservedVideoPosMs = -1L
            var lastProgressAtMs = SystemClock.elapsedRealtime()
            fun setSpeed(target: Float) {
                if (abs(p.playbackParameters.speed - target) >= 0.01f) {
                    p.playbackParameters = PlaybackParameters(target)
                }
            }
            while (isActive && session.state.value.clipOn) {
                val s = session.state.value
                val ready = s.clipState as? ClipState.Ready
                val map = ready?.map ?: initial
                val playing = SongPlayer.isPlaying()
                val shown = playing && !SongPlayer.isBuffering && s.appVisible && s.surfaces > 0 && boundSurfaceReady && SongPlayer.activeDevice.value == null
                if (p.playWhenReady != shown) p.playWhenReady = shown
                val activeKey = activeMediaTrackKey()
                val sounding = shown && s.clipSound && warmedFor?.sound == true &&
                    p.isPlaying && activeKey == s.trackKey && !SongPlayer.adPlaying && !LocalPlayer.active.value
                session.dispatch(MediaIntent.SetHush(sounding))
                p.volume = if (session.state.value.hushed) 1f else 0f
                val rate = if (LocalPlayer.active.value) LocalPlayer.rate() else 1f
                if (!shown) {
                    initialReadySynced = false
                    lastObservedVideoPosMs = -1L
                    lastProgressAtMs = SystemClock.elapsedRealtime()
                    setSpeed(rate)
                    delay(500)
                    continue
                }
                if (p.playbackState == Player.STATE_READY) {
                    val attempt = activeAttempt
                    if (p.duration > 0) {
                        session.dispatch(
                            MediaIntent.VideoMetricsChanged(
                                videoDurationMs = p.duration,
                                attemptGen = attempt?.gen,
                                quality = attempt?.quality,
                            )
                        )
                    }
                    val target = map.toVideo((SongPlayer.getCurrentPosition() - outputLagMs()).coerceAtLeast(0)).coerceAtLeast(0L)
                    val now = SystemClock.elapsedRealtime()
                    val videoPos = p.currentPosition
                    if (videoPos != lastObservedVideoPosMs) {
                        lastObservedVideoPosMs = videoPos
                        lastProgressAtMs = now
                        if (s.clipStalled && attempt != null) {
                            session.dispatch(
                                MediaIntent.ClipPlaybackStateChanged(
                                    attemptGen = attempt.gen,
                                    trackId = attempt.trackId,
                                    videoUrl = attempt.videoUrl,
                                    quality = attempt.quality,
                                    buffering = false,
                                    positionAdvancing = true,
                                )
                            )
                        }
                    } else if (s.firstFrameRendered && !s.clipStalled && now - lastProgressAtMs >= 1_500L && attempt != null) {
                        session.dispatch(
                            MediaIntent.ClipPlaybackStateChanged(
                                attemptGen = attempt.gen,
                                trackId = attempt.trackId,
                                videoUrl = attempt.videoUrl,
                                quality = attempt.quality,
                                buffering = false,
                                positionAdvancing = false,
                            )
                        )
                    }
                    val drift = videoPos - target
                    val decision = evaluateClipSync(
                        driftMs = drift,
                        hushed = session.state.value.hushed,
                        playing = playing,
                        rate = rate,
                        nowMs = now,
                        lastSeekAtMs = lastSeekAt,
                        initialReadySynced = initialReadySynced,
                    )
                    initialReadySynced = true
                    when (decision.action) {
                        SyncActionKind.HARD_SEEK -> {
                            lastSeekAt = now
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
): SyncDecision {
    val absDrift = abs(driftMs)
    if (!initialReadySynced && absDrift > 150L) {
        return SyncDecision(SyncActionKind.HARD_SEEK, rate)
    }
    val hardThreshold = if (hushed) 600L else 450L
    val cooldownMs = if (hushed) 2_000L else 800L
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
 * Epoch-guarded stream cache and in-flight listener registry for [MusicVideoController].
 * Prevents stale resolves from populating the cache after track switches or invalidations,
 * and preserves active `clipOn` listeners across global invalidations.
 */
internal class StreamPreloadStore<K : Any, V : Any>(
    private val maxCached: Int = 8,
    private val urlOf: (K) -> String,
) {
    class Pending<L> {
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
        return globalEpoch
    }

    fun get(key: K): V? = sources[key]

    fun getPending(key: K): Pending<() -> Unit>? = waiting[key]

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
    }

    fun complete(key: K, attemptEpoch: Long, value: V?): Boolean {
        if (value == null || attemptEpoch != epochFor(urlOf(key))) return false
        sources[key] = value
        return true
    }
}
