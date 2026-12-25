package com.music.spotui.di

import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.preferences.CrossfadePref
import com.music.spotui.cast.CastPlayback
import com.music.spotui.automix.MixPreparation

/**
 * Plays the device's own audio files (Local Files). While it plays, the Spotify engine is
 * paused and SongPlayer routes the controls here (player, mini player, notification);
 * playing anything from Spotify again hands back to the engine.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun indicesToSwapForReplacement(uris: List<String>, currentIndex: Int, oldUri: String): List<Int> =
    uris.indices.filter { i -> i != currentIndex && uris[i] == oldUri }

internal fun shouldResumeAfterError(wasPlaying: Boolean, currentPlayWhenReady: Boolean): Boolean =
    wasPlaying && currentPlayWhenReady

internal fun preserveCatalogKey(replacement: LocalTrack, existingCatalogKey: String?): LocalTrack =
    if (replacement.catalogKey == null && !existingCatalogKey.isNullOrBlank()) {
        replacement.copy(catalogKey = existingCatalogKey)
    } else {
        replacement
    }

/**
 * A READY renderer can stop advancing after a seek even with a full network buffer.
 * Recover once per queue transition. Pauses and seeks discard evidence, not the retry budget.
 */
internal class BufferedClock {
    private var transition = Long.MIN_VALUE
    private var recovered = false
    private var position = -1L
    private var since = 0L

    fun resetSample() { position = -1L }

    fun shouldRecover(id: Long, pos: Long, buffered: Long, now: Long): Boolean {
        if (id != transition) {
            transition = id
            recovered = false
            resetSample()
        }
        if (recovered || buffered < 5_000L || pos < 0L) {
            resetSample()
            return false
        }
        if (pos != position) {
            position = pos
            since = now
            return false
        }
        if (now - since < 3_000L) return false
        recovered = true
        return true
    }
}

internal data class LocalBufferPolicy(
    val minBufferMs: Int = 30_000,
    val maxBufferMs: Int = 60_000,
    val bufferForPlaybackMs: Int = 1_200,
    val bufferForPlaybackAfterRebufferMs: Int = 2_500,
    val backBufferDurationMs: Int = 30_000,
    val maxPausedBufferedMs: Int = 15_000,
    val unmeteredAudioMs: Int = 120_000,
) {
    fun limit(nativeAudio: Boolean, metered: Boolean, allocatedBytes: Int): Int =
        if (nativeAudio && !metered && allocatedBytes < 6 * 1024 * 1024) unmeteredAudioMs else maxBufferMs
}

internal fun shouldContinueLoadingWhilePaused(
    playWhenReady: Boolean,
    bufferedDurationMs: Long,
    maxPausedBufferedMs: Int = 15_000,
): Boolean = playWhenReady || bufferedDurationMs < maxPausedBufferedMs

internal fun resolveLocalContextName(
    explicitContext: String?,
    contextUri: String,
    knownContextName: (String) -> String,
    fallbackLocalFilesTitle: String,
): String {
    val cleanExplicit = explicitContext?.trim().orEmpty()
    if (cleanExplicit.isNotBlank()) return cleanExplicit
    val cleanUri = contextUri.trim()
    if (cleanUri.isNotBlank()) {
        val known = knownContextName(cleanUri).trim()
        if (known.isNotBlank()) return known
        return when {
            cleanUri == "ytmusic:collection:liked" ||
                cleanUri == "ytmusic:liked" ||
                cleanUri.endsWith(":playlist:LM") ||
                cleanUri.endsWith(":playlist:VLLM") -> "Любимые треки · YT Music"
            cleanUri.startsWith("spotify:") && cleanUri.contains(":collection") -> "Любимые треки"
            else -> ""
        }
    }
    return fallbackLocalFilesTitle
}

internal enum class PreviousStepAction { RESTART_CURRENT, GO_PREVIOUS }

internal fun decidePreviousAction(positionMs: Long, thresholdMs: Long = 3_000L): PreviousStepAction =
    if (positionMs >= thresholdMs) PreviousStepAction.RESTART_CURRENT else PreviousStepAction.GO_PREVIOUS

internal val DEFAULT_LOCAL_BUFFER_POLICY = LocalBufferPolicy()

/**
 * The songs before and after [index] in [tracks]: the previous and next in order, the last/first
 * again only when [repeat] is [LocalRepeat.ALL] and the queue has more than one song. Pure, so the
 * swipe's neighbours are tested off-device; null when [index] is outside [tracks].
 */
internal fun neighbourTracksAt(
    tracks: List<LocalTrack>,
    index: Int,
    repeat: Int,
): Pair<LocalTrack?, LocalTrack?> {
    if (index !in tracks.indices) return null to null
    val wrap = repeat == LocalRepeat.ALL && tracks.size > 1
    val prev = tracks.getOrNull(index - 1) ?: if (wrap) tracks.lastOrNull() else null
    val next = tracks.getOrNull(index + 1) ?: if (wrap) tracks.firstOrNull() else null
    return prev to next
}

internal data class YtmPlaybackFailure(val videoId: String, val signInRequired: Boolean) {
    fun canRetry(mediaKey: String, currentId: String?, idle: Boolean): Boolean =
        idle && videoId.isNotBlank() && currentId == videoId && mediaKey == "ytm:$videoId"
}

object LocalPlayer {
    private val _ytmPlaybackFailure = kotlinx.coroutines.flow.MutableStateFlow<YtmPlaybackFailure?>(null)
    internal val ytmPlaybackFailure: kotlinx.coroutines.flow.StateFlow<YtmPlaybackFailure?> = _ytmPlaybackFailure

    /** Local playback is the current source. */
    val active = mutableStateOf(false)
    private val _currentPlaybackUri = mutableStateOf<android.net.Uri?>(null)
    /** Real playback [android.net.Uri] of the item currently loaded in ExoPlayer (YTM, extension, download, or local file). */
    val currentPlaybackUri: androidx.compose.runtime.State<android.net.Uri?> get() = _currentPlaybackUri
    /** The play order, kept in step with the player's items (shuffle reorders it, see [setShuffle]). */
    private val tracks = mutableListOf<LocalTrack>()
    /** The order before shuffle, to go back to. */
    private var unshuffled: List<LocalTrack>? = null
    /**
     * The songs the user queued ("Play next", "Add to queue"), kept right after the current one
     * as Spotify's queue is (see [LocalQueueOrder]); a song leaves it when it starts.
     */
    private val queued: MutableSet<LocalTrack> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    private val isQueued: (LocalTrack) -> Boolean = { it in queued }
    /** The queued song playing now (the player then says it plays from the queue). */
    private var playingQueued: LocalTrack? = null
    /** Where the queue comes from (Local Files, Downloaded…). */
    private var listName: String = ""
    /** The songs of the song radio added after the list (see continueIfLast), and its name. */
    private val radioSongs: MutableSet<LocalTrack> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
    private var radioName: String = ""
    /** Where the song playing comes from, shown in the player: the list, or the song radio that goes on after it. */
    val contextName: String get() = if (current()?.let { it in radioSongs } == true) radioName else listName
    /** The Spotify list the queue was taken from ("" for Local Files, Downloaded list, inactive, or song radio). */
    val contextUri: String get() = if (!active.value || current()?.let { it in radioSongs } == true) "" else listUri
    private var listUri: String = ""
    private var exo: ExoPlayer? = null
    private val errors = StreamErrors()

    /** Spec for a merged YTM audio + video source running inside the single audio [ExoPlayer]. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal class UnifiedClipSpec(
        val trackKey: String,
        val videoUrl: String,
        val videoStreamUrl: String,
        val offsetMs: Long,
        val attemptTag: Any,
        val videoSourceFactory: () -> androidx.media3.exoplayer.source.MediaSource,
    )

    @Volatile private var activeUnifiedClip: UnifiedClipSpec? = null
    @Volatile private var unifiedVideoDisabled: Boolean = false
    private var internalMediaSwapInProgress: Boolean = false

    internal var onUnifiedFirstFrame: ((ExoPlayer, Any) -> Unit)? = null
    internal var onUnifiedVideoSize: ((androidx.media3.common.VideoSize, Any) -> Unit)? = null
    internal var onUnifiedPlaybackState: ((ExoPlayer, Int, Any) -> Unit)? = null
    internal var onUnifiedVideoError: ((Any, androidx.media3.common.PlaybackException) -> Unit)? = null
    internal var onUnifiedTrackCleared: (() -> Unit)? = null

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal class UnifiedMediaSourceFactory(
        private val delegate: androidx.media3.exoplayer.source.MediaSource.Factory,
    ) : androidx.media3.exoplayer.source.MediaSource.Factory {
        override fun setDrmSessionManagerProvider(
            drmSessionManagerProvider: androidx.media3.exoplayer.drm.DrmSessionManagerProvider,
        ): androidx.media3.exoplayer.source.MediaSource.Factory {
            delegate.setDrmSessionManagerProvider(drmSessionManagerProvider)
            return this
        }

        override fun setLoadErrorHandlingPolicy(
            loadErrorHandlingPolicy: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy,
        ): androidx.media3.exoplayer.source.MediaSource.Factory {
            delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
            return this
        }

        override fun getSupportedTypes(): IntArray = delegate.supportedTypes

        override fun createMediaSource(mediaItem: MediaItem): androidx.media3.exoplayer.source.MediaSource {
            val spec = mediaItem.localConfiguration?.tag as? UnifiedClipSpec
            // ProgressiveMediaSource ignores tag changes, and MergingMediaSource asks its
            // first child. A different video must rebuild the source, not just its metadata.
            val audioSource = object : androidx.media3.exoplayer.source.WrappingMediaSource(
                delegate.createMediaSource(mediaItem),
            ) {
                override fun canUpdateMediaItem(updated: MediaItem): Boolean =
                    (updated.localConfiguration?.tag as? UnifiedClipSpec) === spec &&
                        super.canUpdateMediaItem(updated)
            }
            if (spec == null) return audioSource
            val rawVideo = spec.videoSourceFactory()
            val alignedVideo = if (spec.offsetMs > 0L) {
                androidx.media3.exoplayer.source.ClippingMediaSource(rawVideo, spec.offsetMs * 1_000L, C.TIME_END_OF_SOURCE)
            } else {
                rawVideo
            }
            // Audio source MUST come first so MediaItem, duration, and timeline stay owned by audio.
            return androidx.media3.exoplayer.source.MergingMediaSource(true, false, audioSource, alignedVideo)
        }
    }

    private val audioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

    /**
     * An extension mirrors the song in the Web Player, unheard: that page asks Android for the audio
     * focus too, and took it from this player (it paused 3 s into every mirror, which ended the
     * mirror). While the mirror lasts this player keeps playing whoever asks; calls and other apps
     * pause it again when it ends.
     */
    @Volatile private var mirrorActive = false
    /** This player answers calls by itself through the audio focus. */
    val holdsFocus: Boolean get() = active.value && !mirrorActive
    fun setMirrorFocus(on: Boolean) {
        mirrorActive = on
        android.os.Handler(android.os.Looper.getMainLooper()).post { exo?.setAudioAttributes(audioAttributes, !on) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    /** Each player's automation stage, set as its renderers are built (see [AudioRenderers]). */
    private val segueStages = java.util.WeakHashMap<ExoPlayer, com.music.spotui.automix.SegueProcessor>()
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object SegueStageHolder {
        var last: Any? = null
    }
    private val transitionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile private var currentTransitionId: Long = 0L
    private var transitionStartedMs = 0L

    private fun traceAudio(player: ExoPlayer, stage: String) {
        if (exo !== player) return
        val uri = player.currentMediaItem?.localConfiguration?.uri ?: return
        if (uri.scheme != YtmAudioResolver.SCHEME) return
        val ref = app.myspoti.host.android.Logbook.aliasFor(YtmAudioResolver.videoIdFromUri(uri))
        val elapsed = android.os.SystemClock.elapsedRealtime() - transitionStartedMs
        app.myspoti.host.android.Logbook.log("yt_trace: ref=$ref stage=$stage tr=$currentTransitionId elapsedMs=$elapsed " +
            "posMs=${player.currentPosition} bufferMs=${player.totalBufferedDuration} held=$clipStartHeld play=${player.playWhenReady} " +
            "episode=${stall.episode} starving=${stall.starved}")
    }
    @Volatile private var bufferingStartedAtMs: Long = 0L
    /** True after an explicit user/system pause; prevents late error/refresh/recovery handlers from auto-starting audio (§ 4). */
    @Volatile private var explicitPause: Boolean = false
    /** Adaptive rebuffer and prefetch throttling. Stalls never replace the playing item. */
    internal val rebufferPolicy = AudioRebufferPolicy()
    private val stall = PlaybackStall()
    @Volatile private var stallFaultLoggedThisEpisode: Boolean = false
    private var prefetchedNextUri: android.net.Uri? = null
    @Volatile private var lastAudioStarving: Boolean = false

    private fun syncAudioStarving(starving: Boolean) {
        if (lastAudioStarving == starving) return
        lastAudioStarving = starving
        com.music.spotui.video.MusicVideoController.setAudioStarving(starving)
    }
    /** Monotonic snapshot of the last observed track/position for § 5.2 outgoing track reporting. */
    private var lastObservedTrack: LocalTrack? = null
    private var lastObservedPosMs: Long = 0L
    private var lastObservedDurMs: Long = 0L
    private var lastObservedActuallyPlaying: Boolean = false
    private var lastLeavingReportedTrack: LocalTrack? = null
    private var lastLeavingReportedAtMs: Long = 0L

    /**
     * Tuned load control for mobile/VPN audio streams:
     * - Buffers 30–60s ahead while playing to absorb VPN throughput dips without stalling.
     * - Starts quickly (~1.2s initial) and adapts rebuffer threshold after repeated stalls (§ 3.1).
     * - Retains a 30s back-buffer for instant scrub/restart.
     * - Stops upstream reads once paused with a healthy buffer so pause never triggers extra network re-opens.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private class AudioStreamLoadControl(
        private val policy: LocalBufferPolicy = DEFAULT_LOCAL_BUFFER_POLICY,
        private val adaptive: AudioRebufferPolicy,
    ) : androidx.media3.exoplayer.DefaultLoadControl(
        androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
        policy.minBufferMs,
        policy.unmeteredAudioMs,
        policy.bufferForPlaybackMs,
        policy.bufferForPlaybackAfterRebufferMs,
        DEFAULT_TARGET_BUFFER_BYTES,
        true,
        policy.backBufferDurationMs,
        true,
    ) {
        private val period = androidx.media3.common.Timeline.Period()
        private val window = androidx.media3.common.Timeline.Window()
        private var reachedLimit = false

        override fun shouldContinueLoading(parameters: androidx.media3.exoplayer.LoadControl.Parameters): Boolean {
            val bufferedMs = parameters.bufferedDurationUs / 1_000L
            if (!shouldContinueLoadingWhilePaused(parameters.playWhenReady, bufferedMs, policy.maxPausedBufferedMs)) {
                return false
            }
            // Avoid refilling continuously at the lower network/memory cap.
            if (bufferedMs < policy.minBufferMs) reachedLimit = false
            if (reachedLimit) return false
            if (bufferedMs >= policy.maxBufferMs) {
                val timeline = parameters.timeline
                val index = timeline.getIndexOfPeriod(parameters.mediaPeriodId.periodUid)
                val native = index != C.INDEX_UNSET && timeline.getWindow(
                    timeline.getPeriod(index, period).windowIndex, window
                ).mediaItem.localConfiguration?.uri?.scheme == YtmAudioResolver.SCHEME
                val limit = policy.limit(native, com.music.spotui.data.DataSaver.metered, allocator.totalBytesAllocated)
                if (bufferedMs >= limit) {
                    reachedLimit = true
                    return false
                }
            }
            return super.shouldContinueLoading(parameters)
        }

        override fun shouldStartPlayback(parameters: androidx.media3.exoplayer.LoadControl.Parameters): Boolean {
            if (!parameters.rebuffering) {
                return super.shouldStartPlayback(parameters)
            }
            val speed = parameters.playbackSpeed.takeIf { it.isFinite() && it > 0f } ?: 1f
            val bufferedMs = (parameters.bufferedDurationUs / 1_000L).coerceAtLeast(0L)
            val neededMs = (adaptive.currentRebufferThresholdMs() * speed).toLong()
                .coerceIn(policy.bufferForPlaybackAfterRebufferMs.toLong(), adaptive.maxRebufferMs.toLong())
            return bufferedMs >= neededMs
        }
    }

    private fun nextTransitionId(reason: String, route: String, posMs: Long = 0L): Long {
        val id = transitionSeq.incrementAndGet()
        currentTransitionId = id
        transitionStartedMs = android.os.SystemClock.elapsedRealtime()
        log("transitionId=$id route=$route engine=local posMs=$posMs bufferedMs=${bufferedAheadMs() ?: 0L} reason=$reason")
        return id
    }

    private fun routeLabelFor(uri: android.net.Uri?): String = when (uri?.scheme) {
        YtmAudioResolver.SCHEME -> "ytm-online"
        com.music.spotui.extensions.ExtensionAudio.SCHEME -> "ext-stream"
        "file" -> "local-file"
        null, "" -> "unknown"
        else -> uri.scheme.orEmpty()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun build(main: Boolean, deck: Boolean = false): ExoPlayer {
        SegueStageHolder.last = null
        return ExoPlayer.Builder(Graph.app, if (deck) DeckRenderers else Renderers)
            // The fading-out copy of a crossfade owns neither the audio focus nor the noisy-audio pause:
            // the main player has them and the fade follows its play state.
            .setAudioAttributes(audioAttributes, main && !mirrorActive)
            .setHandleAudioBecomingNoisy(main)
            .setLoadControl(AudioStreamLoadControl(adaptive = rebufferPolicy))
            // Downloaded songs are encrypted files: the player reads them through the decrypting source.
            // Native YouTube Music streams go through the read-through media cache (see ExtStreamCache).
            .setMediaSourceFactory(
                UnifiedMediaSourceFactory(
                    androidx.media3.exoplayer.source.DefaultMediaSourceFactory(
                        com.music.spotui.data.offline.ExtStreamCache.Factory(Graph.app),
                    ).setLoadErrorHandlingPolicy(NoAudioNotRetried),
                ),
            )
            .build()
            // The speed and the silence skipping of the settings (the fading-out copy too: both are heard).
            .also(::tune)
            .also { p ->
                p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                    override fun onAudioPositionAdvancing(
                        eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                        playoutStartSystemTimeMs: Long,
                    ) {
                        if (eventTime.windowIndex == p.currentMediaItemIndex && eventTime.timeline == p.currentTimeline) {
                            traceAudio(p, "audio_advancing")
                        }
                    }
                })
            }
            .also { p -> (SegueStageHolder.last as? com.music.spotui.automix.SegueProcessor)?.let { segueStages[p] = it }; SegueStageHolder.last = null }
    }

    /**
     * The default renderers, with the equalizer and the spatial stage after it in the audio chain
     * (each player its own, see EqualizerProcessor and SpatialProcessor), ahead of the silence
     * skipping and the speed the sink adds after them. The spatial stage is last of the two: its
     * limiter is what keeps a widened peak under full scale. The segue stage comes first: it passes
     * the audio as it came unless a plan is armed, and it must see the buffers whole to know their place.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private open class AudioRenderers : androidx.media3.exoplayer.DefaultRenderersFactory(Graph.app) {
        override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): androidx.media3.exoplayer.audio.AudioSink {
            val builder = androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(enableFloatOutput)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
            val stage = com.music.spotui.automix.SegueProcessor()
            SegueStageHolder.last = stage
            return com.music.spotui.automix.SegueSink(builder.setAudioProcessors(arrayOf(stage, EqualizerProcessor(), SpatialProcessor())).build(), stage)
        }
    }
    private object Renderers : AudioRenderers()

    /**
     * An AutoMix deck's renderers: its speed is the AudioTrack's own (set while it plays, at once and
     * without a break), not the sink's Sonic, which drains and starts over at each change (a click,
     * heard on some phones) and is heard only after the whole buffer.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object DeckRenderers : AudioRenderers() {
        init { setEnableAudioTrackPlaybackParams(true) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun tune(p: ExoPlayer) {
        val pref = com.music.spotui.data.preferences.EqualizerPref
        if (p.playbackParameters.speed != pref.speed) p.playbackParameters = androidx.media3.common.PlaybackParameters(pref.speed)
        if (p.skipSilenceEnabled != pref.skipSilence) p.skipSilenceEnabled = pref.skipSilence
    }

    /** The speed or the silence skipping changed in the settings: the song playing (and a fade) takes it now. */
    fun applyPlayback() {
        exo?.let(::tune); outgoing?.let(::tune)
        // A deck in a mix takes its own speed again at the next step.
        mix?.lastSpeed = 0f
        log("speed ${rate()}×, skip silences ${if (com.music.spotui.data.preferences.EqualizerPref.skipSilence) "on" else "off"}")
    }

    /** The speed the local player plays at (the settings', 1 by default). */
    fun rate(): Float = com.music.spotui.data.preferences.EqualizerPref.speed

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun player(): ExoPlayer = exo ?: build(true).also { p ->
            mainListener = listenerFor(p).also(p::addListener)
            exo = p
            deckEq = if (com.music.spotui.automix.AutoMix.on && com.music.spotui.automix.AutoMix.djEq) com.music.spotui.automix.DeckEq.attach(p.audioSessionId) else null
            // A new local session takes the repeat the player shows (it started off).
            setRepeatMode(SongPlayer.repeatMode.value)
        }

    /** The main player's listener: it moves to the deck that takes over at an AutoMix (see [takeOver]). */
    private var mainListener: Player.Listener? = null

    internal fun isNetworkPlaybackErrorCode(errorCode: Int): Boolean = when (errorCode) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT -> true
        else -> false
    }

    internal fun allTracksSnapshot(): List<LocalTrack> = tracks.toList()
    internal fun currentIndexInQueue(): Int = exo?.currentMediaItemIndex ?: -1

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun isUnifiedClipActiveFor(trackKey: String): Boolean =
        activeUnifiedClip?.trackKey == trackKey

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun exoPlayerForUnifiedVideo(): ExoPlayer? =
        if (activeUnifiedClip != null && active.value) exo else null

    /**
     * Returns the local [ExoPlayer] eligible to attach a unified clip for [trackKey] even before
     * `activeUnifiedClip` is set (cold attach), without exposing the player for a mismatched track.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun exoPlayerForUnifiedAttach(trackKey: String): ExoPlayer? {
        if (!active.value) return null
        val p = exo ?: return null
        val idx = p.currentMediaItemIndex
        if (idx !in tracks.indices) return null
        if ("ytm:${ytmVideoIdOf(tracks[idx])}" != trackKey) return null
        return p
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun setUnifiedVideoTrackEnabled(enabled: Boolean) {
        unifiedVideoDisabled = !enabled
        val p = exo ?: return
        val curDisabled = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)
        if (curDisabled != !enabled) {
            p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !enabled)
                .build()
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun attachUnifiedClip(spec: UnifiedClipSpec, videoEnabled: Boolean = true): ExoPlayer? {
        if (!active.value) return null
        val p = exo ?: return null
        val idx = p.currentMediaItemIndex
        if (idx !in tracks.indices) return null
        val curTrack = tracks[idx]
        if ("ytm:${ytmVideoIdOf(curTrack)}" != spec.trackKey) return null

        val existing = activeUnifiedClip
        if (existing != null &&
            existing.trackKey == spec.trackKey &&
            existing.videoStreamUrl == spec.videoStreamUrl &&
            existing.offsetMs == spec.offsetMs &&
            p.currentMediaItem?.localConfiguration?.tag is UnifiedClipSpec
        ) {
            // Same merged stream: refresh attemptTag and toggle video track with ZERO seek or reconnect.
            activeUnifiedClip = spec
            clipStartHeld = false
            setUnifiedVideoTrackEnabled(videoEnabled)
            if (!explicitPause && !CastPlayback.active && p.playbackState == Player.STATE_READY && !p.playWhenReady) {
                p.play()
            }
            if (p.playbackState == Player.STATE_READY && !unifiedVideoDisabled) {
                onUnifiedPlaybackState?.invoke(p, Player.STATE_READY, spec.attemptTag)
            }
            return p
        }

        val pos = p.currentPosition.coerceAtLeast(0L)
        val shouldPlay = !explicitPause && !CastPlayback.active && (p.playWhenReady || clipStartHeld)
        clipStartHeld = false
        setUnifiedVideoTrackEnabled(videoEnabled)
        val mergedItem = item(curTrack).buildUpon().setTag(spec).build()
        activeUnifiedClip = spec
        internalMediaSwapInProgress = true
        try {
            p.replaceMediaItem(idx, mergedItem)
            p.seekTo(idx, pos)
            p.prepare()
            if (shouldPlay) p.play() else p.pause()
        } finally {
            internalMediaSwapInProgress = false
        }
        return p
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal fun detachUnifiedClip(keepAudioPlaying: Boolean = true) {
        val hadClip = activeUnifiedClip != null
        activeUnifiedClip = null
        unifiedVideoDisabled = false
        val p = exo ?: return
        runCatching { p.clearVideoSurface() }
        if (hadClip) {
            val curDisabled = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)
            if (!curDisabled) {
                p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                    .build()
            }
        }
        val idx = p.currentMediaItemIndex
        if (active.value && idx in tracks.indices && p.currentMediaItem?.localConfiguration?.tag is UnifiedClipSpec) {
            val pos = p.currentPosition.coerceAtLeast(0L)
            val shouldPlay = keepAudioPlaying && !explicitPause && !CastPlayback.active && p.playWhenReady
            internalMediaSwapInProgress = true
            try {
                p.replaceMediaItem(idx, item(tracks[idx]))
                p.seekTo(idx, pos)
                p.prepare()
                if (shouldPlay) p.play() else p.pause()
            } finally {
                internalMediaSwapInProgress = false
            }
        }
    }

    internal fun replaceCurrentWithLocalFile(replacement: LocalTrack, positionMs: Long, playWhenReady: Boolean): Boolean {
        val p = exo ?: return false
        if (!active.value) return false
        val idx = p.currentMediaItemIndex
        if (idx !in tracks.indices) return false
        val kept = preserveCatalogKey(replacement, tracks[idx].catalogKey)
        tracks[idx] = kept
        p.replaceMediaItem(idx, item(kept))
        p.prepare()
        p.seekTo(idx, positionMs.coerceAtLeast(0L))
        if (playWhenReady) p.play() else p.pause()
        publish()
        return true
    }

    internal fun resumeFromRecovery(positionMs: Long) {
        val p = exo ?: return
        if (!active.value || p.mediaItemCount == 0) return
        val idx = p.currentMediaItemIndex.coerceIn(0, p.mediaItemCount - 1)
        p.seekTo(idx, positionMs.coerceAtLeast(0L))
        p.prepare()
        p.play()
        publish()
    }

    internal fun syncAiDjUpcoming(upcoming: List<LocalTrack>, contextTitle: String) {
        val p = exo ?: return
        if (!active.value || listUri != com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI) return
        val curIdx = p.currentMediaItemIndex
        if (curIdx !in tracks.indices) return
        val currentUpcoming = tracks.drop(curIdx + 1)
        if (currentUpcoming.size == upcoming.size &&
            currentUpcoming.indices.all { i -> currentUpcoming[i].uri == upcoming[i].uri && currentUpcoming[i].id == upcoming[i].id }
        ) {
            return
        }
        arranging = true
        try {
            if (curIdx + 1 < p.mediaItemCount) {
                p.removeMediaItems(curIdx + 1, p.mediaItemCount)
            }
            while (tracks.size > curIdx + 1) {
                tracks.removeAt(tracks.lastIndex)
            }
            if (upcoming.isNotEmpty()) {
                tracks.addAll(upcoming)
                p.addMediaItems(upcoming.map(::item))
            }
            if (contextTitle.isNotBlank()) listName = contextTitle
        } finally {
            arranging = false
        }
        prefetchNext(p)
        publish()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun listenerFor(p: ExoPlayer): Player.Listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            // A seek can report BUFFERING first. Only the complete Media3 batch tells
            // us whether playback actually ran out of data.
            if (exo === p) {
                val moved = events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)
                if (moved) {
                    resetDelivery()
                    rebufferPolicy.reset()
                }
                val waiting = p.playbackState == Player.STATE_BUFFERING && p.playWhenReady && !explicitPause
                if (stall.update(p.isPlaying, waiting, moved)) {
                    val now = android.os.SystemClock.elapsedRealtime()
                    rebufferPolicy.onStallStarted(now, (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L))
                    syncAudioStarving(true)
                    if (rebufferPolicy.recentStallCount(now) >= 2 && !stallFaultLoggedThisEpisode) {
                        stallFaultLoggedThisEpisode = true
                        app.myspoti.host.android.Logbook.markFault("audio_rebuffer_stall")
                    }
                }
            }
            if (events.containsAny(
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_IS_PLAYING_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_POSITION_DISCONTINUITY,
                    Player.EVENT_MEDIA_METADATA_CHANGED,
                    Player.EVENT_PLAYER_ERROR,
                )
            ) {
                publish()
            }
        }
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            if (exo !== p || !com.music.spotui.automix.AutoMix.on || !com.music.spotui.automix.AutoMix.djEq) return
            deckEq?.release()
            deckEq = com.music.spotui.automix.DeckEq.attach(audioSessionId)
            mix?.takeIf { it.deck === p }?.eq = deckEq
        }

        // Each change of what the player does, one line each, so a song that never starts says why.
        override fun onRenderedFirstFrame() {
            if (exo === p) {
                val tag = (p.currentMediaItem?.localConfiguration?.tag as? UnifiedClipSpec)?.attemptTag
                    ?: activeUnifiedClip?.attemptTag
                tag?.let { onUnifiedFirstFrame?.invoke(p, it) }
            }
        }
        override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
            if (exo === p) {
                val tag = (p.currentMediaItem?.localConfiguration?.tag as? UnifiedClipSpec)?.attemptTag
                    ?: activeUnifiedClip?.attemptTag
                tag?.let { onUnifiedVideoSize?.invoke(videoSize, it) }
            }
        }
        override fun onPlaybackStateChanged(state: Int) {
            if (exo === p && state != Player.STATE_IDLE) _ytmPlaybackFailure.value = null
            if (exo === p && !unifiedVideoDisabled && (state == Player.STATE_BUFFERING || state == Player.STATE_READY)) {
                val tag = (p.currentMediaItem?.localConfiguration?.tag as? UnifiedClipSpec)?.attemptTag
                    ?: activeUnifiedClip?.attemptTag
                tag?.let { onUnifiedPlaybackState?.invoke(p, state, it) }
            }
            val route = routeLabelFor(p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri)
            val bufferedMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val reason = when (state) {
                Player.STATE_BUFFERING -> {
                    ahead?.cancel()
                    ahead = null
                    prefetchedNextUri = null
                    if (bufferingStartedAtMs == 0L) bufferingStartedAtMs = nowMs
                    "buffering"
                }
                Player.STATE_READY -> {
                    val waited = if (bufferingStartedAtMs > 0L) nowMs - bufferingStartedAtMs else 0L
                    bufferingStartedAtMs = 0L
                    stallFaultLoggedThisEpisode = false
                    rebufferPolicy.onStallEnded(nowMs)
                    if (waited > 0L) "ready_after_${waited}ms" else "ready"
                }
                Player.STATE_ENDED -> {
                    bufferingStartedAtMs = 0L
                    rebufferPolicy.onStallEnded(nowMs)
                    syncAudioStarving(false)
                    "ended"
                }
                else -> {
                    bufferingStartedAtMs = 0L
                    syncAudioStarving(false)
                    "idle"
                }
            }
            traceAudio(p, "audio_${stateName(state)}")
            log("transitionId=$currentTransitionId route=$route engine=local state=${stateName(state)} positionMs=${p.currentPosition} bufferedMs=$bufferedMs reason=$reason item=${p.currentMediaItemIndex + 1}/${p.mediaItemCount}")
            app.myspoti.host.android.Logbook.event(
                category = "audio",
                stage = "buffer",
                transitionId = currentTransitionId,
                itemIndex = p.currentMediaItemIndex,
                catalog = if (route == "ytm-online") "ytm" else "local",
                engine = "local",
                mode = if (route == "ytm-online") "online" else "offline",
                trackIdOrAlias = playbackKeyOf(current()),
                reason = reason,
                metrics = mapOf(
                    "state" to stateName(state),
                    "posMs" to p.currentPosition.toString(),
                    "bufferedMs" to bufferedMs.toString(),
                    "rebufferThrMs" to rebufferPolicy.currentRebufferThresholdMs().toString(),
                ),
            )
            reportActualProgress(p)
            // Casting: this player keeps the queue only, stopped; the song plays on the device.
            if (CastPlayback.active && state != Player.STATE_IDLE) { p.stop(); return }
            if (state == Player.STATE_BUFFERING && p.playWhenReady) {
                val curTrack = current()
                val curUri = curTrack?.uri
                if (curTrack != null && !curTrack.isRadio &&
                    (curUri?.scheme == YtmAudioResolver.SCHEME || curUri?.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME)
                ) {
                    val isYtm = curUri?.scheme == YtmAudioResolver.SCHEME
                    val online = if (com.music.spotui.data.offline.NetworkMonitor.isInitialized) {
                        com.music.spotui.data.offline.NetworkMonitor.isServiceEffectivelyOnline(isYtm = isYtm)
                    } else {
                        com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app)
                    }
                    if (!online) {
                        OfflineSwitchController.onLocalStreamNetworkStall(curTrack, p.currentPosition, isYtm = isYtm, playWhenReady = true)
                    }
                }
            }
            if (state == Player.STATE_READY) {
                if ((p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri)?.scheme == YtmAudioResolver.SCHEME) {
                    com.music.spotui.data.offline.NetworkMonitor.notifyYtmReachable()
                }
                syncYtmAudioMetadata(p)
                checkLength(p)
                // A tap on a list starts preparation before the player sheet is attached.
                // Recheck at READY only for an unstarted item. The session owns eligibility,
                // hold, timeout and release, including a frame that arrived before audio.
                if (!clipStartHeld && p.playWhenReady && !explicitPause && p.currentPosition == 0L &&
                    p.currentMediaItem?.localConfiguration?.uri?.scheme == YtmAudioResolver.SCHEME) {
                    val video = com.music.spotui.video.MusicVideoController
                    val key = ytmVideoIdOf(current())?.let { "ytm:$it" }
                    if (key != null && video.shouldHoldLocalStartForClip(key)) video.onLocalAudioReady(key)
                } else if (clipStartHeld) {
                    val readyTrack = current()
                    val readyKey = readyTrack?.let { tr -> ytmVideoIdOf(tr)?.let { "ytm:$it" } ?: spotifyId(tr) }.orEmpty()
                    if (readyKey.isNotBlank()) {
                        com.music.spotui.video.MusicVideoController.onLocalAudioReady(readyKey)
                    } else {
                        setClipStartHold(false)
                    }
                }
            }
            // A station's server that closes the stream: a drop like any other, never "the end".
            val station = current()?.takeIf { it.isRadio }
            if (state == Player.STATE_ENDED && station != null) { reconnectRadio(p, station); return }
            if (state == Player.STATE_ENDED && !playAgain(p)) atEnd(p)
        }
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            syncYtmAudioMetadata(p)
        }
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            log("playWhenReady $playWhenReady (${PLAY_WHEN_READY_REASONS.getOrElse(reason - 1) { "reason $reason" }})")
            // A song on repeat paused at its end (see LocalRepeat): it starts again at 0:00.
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM && playAgain(p)) return
            // A pause (or a lost focus) during a fade stops the fading-out song too.
            outgoing?.playWhenReady = playWhenReady
            if (!playWhenReady) mixPaused()
            if (playWhenReady && CastPlayback.active) { p.pause(); CastPlayback.play() }
        }
        // Moves the player makes by itself (not a seek, not a song's end): logged, so a song
        // jumping elsewhere shows where it went and why.
        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (internalMediaSwapInProgress) return
            if (exo === p) bufferedClock.resetSample()
            val outTrack = tracks.getOrNull(old.mediaItemIndex) ?: lastObservedTrack
            val action = classifyLocalDiscontinuity(
                reason = reason,
                oldMediaItemIndex = old.mediaItemIndex,
                newMediaItemIndex = new.mediaItemIndex,
            )
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                if (outTrack != null && action != DiscontinuityHistoryAction.SUPPRESS) {
                    val dur = lastObservedDurMs.takeIf { it > 0L } ?: outTrack.durationMs
                    val isFinal = action == DiscontinuityHistoryAction.REPORT_FINAL
                    SongPlayer.reportLocalTrackLeaving(
                        t = outTrack,
                        finalPositionMs = old.positionMs.coerceAtLeast(0L),
                        durationMs = dur,
                        wasActuallyPlaying = lastObservedActuallyPlaying,
                        isFinal = isFinal,
                    )
                    if (isFinal) {
                        markLeavingReported(outTrack)
                    }
                }
                mixMoved()
                return
            }
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION ||
                reason == Player.DISCONTINUITY_REASON_SKIP ||
                reason == Player.DISCONTINUITY_REASON_REMOVE
            ) {
                if (outTrack != null && action == DiscontinuityHistoryAction.REPORT_FINAL) {
                    val dur = lastObservedDurMs.takeIf { it > 0L } ?: outTrack.durationMs
                    SongPlayer.reportLocalTrackLeaving(
                        t = outTrack,
                        finalPositionMs = old.positionMs.coerceAtLeast(0L),
                        durationMs = dur,
                        wasActuallyPlaying = lastObservedActuallyPlaying,
                        isFinal = true,
                    )
                    markLeavingReported(outTrack)
                }
                if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) return
            }
            log("moved by the player from ${old.positionMs} to ${new.positionMs} ms (reason $reason), item ${new.mediaItemIndex + 1}")
        }
        // The queue grew or shrank: a queue of one song repeated loops it as repeat one does.
        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = applyRepeat(p)
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (exo === p) bufferedClock.resetSample()
            traceAudio(p, if (isPlaying) "audio_play" else "audio_stop")
            log("isPlaying $isPlaying at ${p.currentPosition} ms")
            prefetchNext(p)
            if (isPlaying) {
                errors.played()
                val curTrack = current()
                ytmVideoIdOf(curTrack)?.let(YtmAudioResolver::onPlaybackConfirmed)
                if (curTrack?.uri?.scheme == YtmAudioResolver.SCHEME) {
                    com.music.spotui.data.offline.NetworkMonitor.notifyYtmReachable()
                }
                OfflineSwitchController.onPlaybackResumedAudio(playbackKeyOf(curTrack))
                if (com.music.spotui.ai.AiDjSessionManager.isActiveSession() && curTrack != null) {
                    val curYtm = ytmVideoIdOf(curTrack)
                    val curId = curYtm ?: spotifyId(curTrack)
                    if (curId.isNotBlank()) {
                        com.music.spotui.ai.AiDjSessionManager.onPlaybackOutputConfirmed(
                            curId,
                            if (curYtm != null) com.music.spotui.data.repository.ServiceSource.YTM else com.music.spotui.data.repository.ServiceSource.SPOTIFY,
                        )
                    }
                }
                handler.removeCallbacks(progressTicker)
                handler.postDelayed(progressTicker, PROGRESS_TICK_MS)
            } else {
                handler.removeCallbacks(progressTicker)
            }
            reportActualProgress(p)
            if (isPlaying) tick.run()
            // A station that plays on for a while has its reconnect tries back (see reconnectRadio).
            handler.removeCallbacks(radioSteady)
            if (isPlaying && current()?.isRadio == true) handler.postDelayed(radioSteady, RADIO_STEADY_MS)
        }
        override fun onPlaybackSuppressionReasonChanged(reason: Int) {
            log("suppressed: ${if (reason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "no" else "reason $reason"}")
            reportActualProgress(p)
        }

        // The next song an extension streams is asked for as soon as this one starts: it then
        // starts at once instead of waiting for the extension when this one ends.
        // The last one starting asks what goes on after it (see continueIfLast).
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            if (internalMediaSwapInProgress) {
                _currentPlaybackUri.value = if (active.value) {
                    mediaItem?.localConfiguration?.uri ?: p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri
                } else null
                return
            }
            if (exo === p && activeUnifiedClip != null) {
                activeUnifiedClip = null
                unifiedVideoDisabled = false
                if (p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_VIDEO)) {
                    p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                        .build()
                }
                onUnifiedTrackCleared?.invoke()
            }
            if (exo === p) _ytmPlaybackFailure.value = null
            val prevTrack = tracks.getOrNull(p.previousMediaItemIndex) ?: lastObservedTrack
            val sameIdentity = prevTrack != null && current()?.let { playbackKeyOf(prevTrack) == playbackKeyOf(it) } == true
            if (prevTrack != null && !sameIdentity && !wasLeavingRecentlyReported(prevTrack)) {
                SongPlayer.reportLocalTrackLeaving(
                    t = prevTrack,
                    finalPositionMs = lastObservedPosMs.coerceAtLeast(0L),
                    durationMs = lastObservedDurMs.takeIf { it > 0L } ?: prevTrack.durationMs,
                    wasActuallyPlaying = lastObservedActuallyPlaying,
                    isFinal = true,
                )
                markLeavingReported(prevTrack)
            }
            lastObservedTrack = current()
            lastObservedPosMs = p.currentPosition.coerceAtLeast(0L)
            lastObservedDurMs = p.duration.takeIf { it > 0L } ?: (current()?.durationMs ?: 0L)
            lastObservedActuallyPlaying = p.isPlaying
            val activeUri = mediaItem?.localConfiguration?.uri ?: p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri
            _currentPlaybackUri.value = if (active.value) activeUri else null
            val reasonLabel = when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "auto"
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "seek"
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "playlist"
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "repeat"
                else -> "reason_$reason"
            }
            nextTransitionId(reason = "item_$reasonLabel", route = routeLabelFor(activeUri), posMs = p.currentPosition)
            traceAudio(p, "item_$reasonLabel")
            val newTrack = current()
            if (newTrack != null) {
                OfflineSwitchController.ownership.claim(
                    catalog = if (listUri == com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI) PlaybackCatalog.MIXED_DJ
                        else if (ytmVideoIdOf(newTrack) != null) PlaybackCatalog.YTM
                        else PlaybackCatalog.LOCAL,
                    queueId = listUri.ifBlank { "standalone" },
                    itemIndex = p.currentMediaItemIndex,
                    trackKey = playbackKeyOf(newTrack),
                    playIntent = p.playWhenReady && !explicitPause,
                    explicitPause = explicitPause,
                    standaloneSearch = listUri.isBlank() && tracks.size <= 1,
                )
            }
            bufferingStartedAtMs = 0L
            resetAdaptiveTracking()
            rebufferPolicy.reset()
            syncAudioStarving(false)
            // Anything but the transition the fade itself makes (a skip, a tap in the queue) ends the fade.
            if (!startingFade) endFade()
            planned = null; preparationFailures = 0; planningPair = null; segueWork = null
            // From a station to a song or back: a station's repeat is off (see applyRepeat).
            applyRepeat(p)
            // The song kept from fading out is left behind: the next one fades as usual.
            if (p.currentMediaItemIndex != noFadeFor) noFadeFor = -1
            val prevId = playbackKeyOf(tracks.getOrNull(p.previousMediaItemIndex))
            // A song to play again that the player went past by itself: put back, never followed.
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && wentPastRepeat(p, p.previousMediaItemIndex)) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) startsAtZero(p)
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && OfflineSwitchController.onLocalAutoAdvanced(prevId, playbackKeyOf(current()))) return
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO && com.music.spotui.ai.AiDjSessionManager.isActiveSession()) {
                val curTrack = current()
                val curAiId = ytmVideoIdOf(curTrack) ?: spotifyId(curTrack)
                com.music.spotui.ai.AiDjSessionManager.onLocalAutoAdvanced(curAiId)
            }
            if (skipHidden(p, reason)) return
            prefetchNext(p); continueIfLast(p)
        }

        // A song whose audio an extension did not give or that would not play (audio-source
        // hook) is never skipped silently: asked again once if the stream itself failed,
        // then Spotify plays it, where it was, and goes on; a queue that keeps failing stops.
        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            if (exo === p) {
                val spec = activeUnifiedClip
                if (spec != null) {
                    val curUri = p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri
                    val isLocal = curUri?.scheme == "file" || curUri?.scheme == "content"
                    if (com.music.spotui.video.UnifiedClipPolicy.isUnifiedVideoError(error, spec.videoStreamUrl, isLocal)) {
                        val wasPlaying = !explicitPause && !CastPlayback.active && (p.playWhenReady || active.value)
                        log("unified video error detached cleanly (audio continues): ${error.errorCodeName}")
                        detachUnifiedClip(keepAudioPlaying = wasPlaying)
                        onUnifiedVideoError?.invoke(spec.attemptTag, error)
                        return
                    }
                }
            }
            log("error ${error.errorCodeName}: ${generic(error.cause?.toString() ?: error.message.orEmpty())}")
            val station = current()?.takeIf { it.isRadio }
            if (station != null) { radioError(p, station, error); return }
            val item = p.currentMediaItem?.localConfiguration?.uri ?: return
            if (item.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME) com.music.spotui.extensions.Extensions.noteAttempt(item.lastPathSegment) { it.copy(error = "${error.errorCodeName}: ${error.cause ?: error.message.orEmpty()}") }
            if (item.scheme == YtmAudioResolver.SCHEME) {
                val t = current() ?: return
                val videoId = YtmAudioResolver.videoIdFromUri(item)
                val exactKey = if (videoId.isNotBlank()) "${com.music.spotui.data.offline.YTM_PREFIX}$videoId" else ""
                val noAudio = com.music.spotui.extensions.AudioRoute.isNoAudio(error)
                val httpStatus = generateSequence<Throwable>(error) { it.cause }
                    .take(8)
                    .mapNotNull { it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }
                    .firstOrNull()?.responseCode
                traceAudio(p, "audio_error code=${error.errorCode} http=${httpStatus ?: 0} noAudio=$noAudio")
                val isSingleTrackHttpError = httpStatus == 404 || httpStatus == 410
                val isHttpRefusal = httpStatus == 401 || httpStatus == 403 || isSingleTrackHttpError
                val networkError = !isHttpRefusal && !noAudio && isNetworkPlaybackErrorCode(error.errorCode)
                app.myspoti.host.android.Logbook.markFault("ytm_player_error_${error.errorCodeName}")
                app.myspoti.host.android.Logbook.event(
                    category = "audio",
                    stage = "decoder",
                    transitionId = currentTransitionId,
                    itemIndex = p.currentMediaItemIndex,
                    catalog = "ytm",
                    engine = "local",
                    mode = "online",
                    trackIdOrAlias = videoId,
                    decision = "rejected",
                    reason = error.errorCodeName,
                    metrics = mapOf(
                        "httpCode" to (httpStatus?.toString() ?: "unknown"),
                        "posMs" to p.currentPosition.toString(),
                    ),
                )
                if (com.music.spotui.extensions.AudioRoute.isYtmSignInRequired(error)) {
                    stopFailedYtmAudio(p, videoId, true)
                    return
                }
                val ytmOnline = if (com.music.spotui.data.offline.NetworkMonitor.isInitialized) {
                    com.music.spotui.data.offline.NetworkMonitor.isYtmEffectivelyOnline
                } else {
                    com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app)
                }
                if (networkError && !ytmOnline) {
                    // Network stall on YTM stream: delegate to 20s recovery controller; NEVER fire StreamErrors.SKIP!
                    OfflineSwitchController.onLocalStreamNetworkStall(t, p.currentPosition, isYtm = true, playWhenReady = p.playWhenReady && !explicitPause)
                    return
                }
                val again = errors.alreadyRetried(item.toString())
                val canSingleRefresh = videoId.isNotBlank() && !noAudio && !isSingleTrackHttpError && !again && YtmAudioResolver.canAttemptRefresh(videoId)
                if (canSingleRefresh) {
                    log("${t.title}: ytmusic stream failed (http=${httpStatus ?: "?"}), refreshing URL once")
                    val index = p.currentMediaItemIndex
                    val expectedTransition = OfflineSwitchController.ownership.current().transitionGen
                    val expectedResolveGen = YtmAudioResolver.currentGeneration(videoId)
                    val wasPlayingBeforeError = p.playWhenReady && !explicitPause
                    prefetch.launch {
                        // Unified single 403/401 retry budget shared with OfflineCrypto/AudioRoute.
                        val outcome = if (httpStatus == 401 || httpStatus == 403) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                YtmAudioResolver.handlePlaybackHttpError(item, httpStatus, expectedGen = expectedResolveGen)
                            }
                        } else if (!YtmAudioResolver.consumeRefresh(videoId)) {
                            YtmResolveOutcome(null, ResolveFailureKind.UNKNOWN)
                        } else {
                            YtmAudioResolver.resolveStreamDetailed(
                                item,
                                forceRefresh = true,
                                expectedGen = expectedResolveGen,
                            )
                        }
                        if (outcome.staleDiscarded) return@launch
                        // Only mark YTM unreachable on real transport/network failure — NEVER on single-track 403/404!
                        if (outcome.stream != null) {
                            com.music.spotui.data.offline.NetworkMonitor.notifyYtmReachable()
                        } else if (outcome.isNetworkFailure && networkError) {
                            com.music.spotui.data.offline.NetworkMonitor.notifyYtmUnreachable()
                        }
                        handler.post {
                            if (!OfflineSwitchController.ownership.isTransitionCurrent(expectedTransition)) return@post
                            if (exo !== p || p.currentMediaItemIndex != index ||
                                p.currentMediaItem?.localConfiguration?.uri != item || p.playerError !== error
                            ) return@post
                            if (outcome.failureKind == ResolveFailureKind.SIGN_IN_REQUIRED) {
                                stopFailedYtmAudio(p, videoId, true)
                                return@post
                            }
                            if (outcome.stream == null && outcome.isNetworkFailure) {
                                OfflineSwitchController.onLocalStreamNetworkStall(t, p.currentPosition, isYtm = true, playWhenReady = wasPlayingBeforeError)
                                return@post
                            }
                            if (outcome.stream != null) {
                                // Retain position and respect explicit pause: never undo user's pause!
                                p.prepare()
                                if (wasPlayingBeforeError && !explicitPause) p.play()
                                return@post
                            }
                            // Single-track failure or empty replacement: never leave silently stuck in IDLE.
                            finishUnplayableYtmTrack(p, t, item, videoId, wasPlayingBeforeError)
                        }
                    }
                    return
                }
                if (networkError && !isHttpRefusal && !noAudio) {
                    com.music.spotui.data.offline.NetworkMonitor.notifyYtmUnreachable()
                    OfflineSwitchController.onLocalStreamNetworkStall(t, p.currentPosition, isYtm = true, playWhenReady = p.playWhenReady && !explicitPause)
                    return
                }
                finishUnplayableYtmTrack(p, t, item, videoId, p.playWhenReady && !explicitPause)
                return
            }
            // A file that is gone (a download deleted while the queue played): never left stopped on it.
            if (item.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME && DeletedDownloads.isMissingFile(error.errorCode, error.cause)) return fileGone(p, item)
            val t = current() ?: return
            if (item.scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME) {
                if (SongPlayer.playUnavailableOnSpotify(t, p.currentPosition)) return
                when (errors.failed(item.toString(), p.hasNextMediaItem())) {
                    StreamErrors.Step.SKIP -> {
                        val wasPlaying = p.playWhenReady
                        log("skipped ${t.title}: local file failed to play")
                        android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable_skipped, t.title), android.widget.Toast.LENGTH_SHORT).show()
                        p.seekToNextMediaItem(); p.prepare()
                        if (shouldResumeAfterError(wasPlaying, p.playWhenReady)) p.play()
                    }
                    else -> {
                        log("stopped on ${t.title}: local file failed to play")
                        android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
                    }
                }
                return
            }
            val id = spotifyId(t)
            val extNetworkError = isNetworkPlaybackErrorCode(error.errorCode)
            val deviceOnline = if (com.music.spotui.data.offline.NetworkMonitor.isInitialized) {
                com.music.spotui.data.offline.NetworkMonitor.isEffectivelyOnline
            } else {
                com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app)
            }
            if (extNetworkError && !deviceOnline) {
                // Network stall on extension stream: delegate to 20s recovery controller; NEVER fire StreamErrors.SKIP!
                OfflineSwitchController.onLocalStreamNetworkStall(t, p.currentPosition, isYtm = false, playWhenReady = p.playWhenReady)
                return
            }
            val noAudio = com.music.spotui.extensions.AudioRoute.isNoAudio(error)
            // No extension had it (the data source already asked twice): Spotify, no new ask.
            val again = errors.alreadyRetried(item.toString())
            if (!noAudio && !again) {
                log("${t.title}: the stream failed, the extensions are asked again once")
                val at = p.currentPosition
                val wasPlaying = p.playWhenReady
                prefetch.launch {
                    val resolved = runCatching { com.music.spotui.extensions.ExtensionAudio.resolve(item, again = true) }
                    handler.post {
                        if (resolved.isFailure && (extNetworkError || resolved.exceptionOrNull() is java.io.IOException)) {
                            if (exo === p && p.currentMediaItem?.localConfiguration?.uri == item) {
                                OfflineSwitchController.onLocalStreamNetworkStall(t, at, isYtm = false, playWhenReady = wasPlaying)
                            }
                            return@post
                        }
                        if (exo === p && p.currentMediaItem?.localConfiguration?.uri == item) {
                            val shouldPlay = shouldResumeAfterError(wasPlaying, p.playWhenReady)
                            p.prepare(); p.seekTo(at)
                            if (shouldPlay) p.play()
                        }
                    }
                }
                return
            }
            if (extNetworkError) {
                OfflineSwitchController.onLocalStreamNetworkStall(t, p.currentPosition, isYtm = false, playWhenReady = p.playWhenReady)
                return
            }
            if (SongPlayer.playUnavailableOnSpotify(t, p.currentPosition)) return
            when (errors.failed(item.toString(), p.hasNextMediaItem())) {
                StreamErrors.Step.SKIP -> {
                    val wasPlaying = p.playWhenReady
                    log("skipped ${t.title}: no extension had it and Spotify cannot play it now")
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable_skipped, t.title), android.widget.Toast.LENGTH_SHORT).show()
                    p.seekToNextMediaItem()
                    p.prepare()
                    if (shouldResumeAfterError(wasPlaying, p.playWhenReady)) p.play()
                }
                else -> {
                    log("stopped on ${t.title}: it cannot be played, and the songs after it failed too or none follows")
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * The player's load errors: a song no extension gave usable audio for fails at once (each
     * retry would ask the extensions again, five asks in two seconds were seen); others as usual.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private object NoAudioNotRetried : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
            if (com.music.spotui.extensions.AudioRoute.isNoAudio(info.exception)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }

    private val prefetch = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    private var ahead: kotlinx.coroutines.Job? = null

    private fun finishUnplayableYtmTrack(
        p: ExoPlayer,
        t: LocalTrack,
        item: android.net.Uri,
        videoId: String,
        wasPlaying: Boolean,
    ) {
        if (com.music.spotui.ai.AiDjSessionManager.isActiveSession() && videoId.isNotBlank()) {
            com.music.spotui.ai.AiDjSessionManager.onPlaybackStartFailed(videoId, com.music.spotui.data.repository.ServiceSource.YTM)
        }
        // Never skip the user to another track on a YTM playback error; keep the selected track paused.
        log("stopped on ${t.title}: ytmusic stream unavailable")
        stopFailedYtmAudio(p, videoId, false)
        android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
    }

    internal fun onClipTerminalFailure(videoId: String, signInRequired: Boolean) {
        val p = exo ?: return
        stopFailedYtmAudio(p, videoId, signInRequired)
    }

    /** Terminal YTM failure: STOP only (never skip), keep the failed track visible. */
    private fun stopFailedYtmAudio(p: ExoPlayer, videoId: String, signInRequired: Boolean) {
        if (p !== exo || !active.value || CastPlayback.active) return
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: return
        if (uri.scheme != YtmAudioResolver.SCHEME) return
        if (YtmAudioResolver.videoIdFromUri(uri) != videoId) return
        pause()
        _ytmPlaybackFailure.value = YtmPlaybackFailure(videoId, signInRequired)
        traceAudio(p, "audio_terminal reason=${if (signInRequired) "sign_in" else "unavailable"}")
        publish()
        if (signInRequired) {
            android.widget.Toast.makeText(
                Graph.app,
                "YouTube просит подтвердить, что вы не робот",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun isClipLoadingForPrefetch(): Boolean =
        clipStartHeld || (com.music.spotui.video.MusicVideoController.on.value && !com.music.spotui.video.MusicVideoController.firstFrameRendered.value)

    private fun resetDelivery() {
        stall.reset()
    }

    private fun resetAdaptiveTracking() {
        resetDelivery()
        stallFaultLoggedThisEpisode = false
        prefetchedNextUri = null
    }

    /** Only prepare the next native URL and a bounded prefix. Never download an
     * entire song in competition with the active player or on a metered network. */
    private fun prefetchNext(p: ExoPlayer) {
        if (p !== exo) return
        ahead?.cancel()
        ahead = null
        if (!p.isPlaying) return // onIsPlayingChanged starts it again after a pause or stall
        if (isClipLoadingForPrefetch()) return
        val i = p.nextMediaItemIndex
        if (i == C.INDEX_UNSET) { prefetchedNextUri = null; return }
        val uri = p.getMediaItemAt(i).localConfiguration?.uri ?: return
        if (uri.scheme != YtmAudioResolver.SCHEME) return
        val bufNowMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
        if (!rebufferPolicy.shouldAllowPrefetch(bufNowMs, com.music.spotui.data.DataSaver.active, p.isPlaying, android.os.SystemClock.elapsedRealtime())) {
            return
        }
        val key = YtmAudioResolver.videoIdFromUri(uri)
        if (key.isBlank()) return
        val next2Uri = if (i + 1 < p.mediaItemCount) {
            p.getMediaItemAt(i + 1).localConfiguration?.uri?.takeIf { it.scheme == YtmAudioResolver.SCHEME }
        } else null
        val delayMs = streamWarmupDelayMs(
            com.music.spotui.data.DataSaver.metered,
            com.music.spotui.data.DataSaver.active,
            p.playbackParameters.speed,
        ) ?: return
        prefetchedNextUri = uri
        ahead = prefetch.launch {
            suspend fun hasBuffer() = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                if (exo !== p || !p.isPlaying || com.music.spotui.data.DataSaver.active || isClipLoadingForPrefetch()) return@withContext false
                val bufMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
                val nowMs = android.os.SystemClock.elapsedRealtime()
                if (!rebufferPolicy.shouldAllowPrefetch(bufMs, com.music.spotui.data.DataSaver.active, p.isPlaying, nowMs)) {
                    return@withContext false
                }
                val next = p.nextMediaItemIndex
                next != C.INDEX_UNSET && p.getMediaItemAt(next).localConfiguration?.uri == uri
            }
            kotlinx.coroutines.delay(delayMs)
            if (!hasBuffer()) { prefetchedNextUri = null; return@launch }
            val stream = try {
                kotlinx.coroutines.runInterruptible {
                    YtmAudioResolver.resolveStreamBlocking(uri, forceRefresh = false, ahead = true)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null // Optional warmup must never interrupt the current track.
            } ?: return@launch
            fun canReadAhead() = isActive && canWarmStreamHead(
                com.music.spotui.data.DataSaver.metered, com.music.spotui.data.DataSaver.active,
            )
            if (canReadAhead() && hasBuffer() && stream.manifest == null) {
                runCatching {
                    com.music.spotui.data.offline.StreamHead.fetch(
                        key, stream.url, stream.headers, System.currentTimeMillis() + stream.keepMs(HEAD_KEEP_MS),
                    ) { canReadAhead() }
                }
            }
            // Warm only the metadata/URL of track +2 on unmetered Wi-Fi so rapid multi-skips hit a warm cache.
            if (next2Uri != null && canReadAhead() && hasBuffer()) {
                runCatching {
                    kotlinx.coroutines.runInterruptible {
                        YtmAudioResolver.resolveStreamBlocking(next2Uri, forceRefresh = false, ahead = true)
                    }
                }
            }
        }
    }

    /**
     * The audio-source extensions changed (see SongPlayer.audioSourcesChanged): the next song is
     * asked again ahead, and a song the queue stopped on for want of a source is tried again.
     */
    fun sourcesChanged() {
        val p = exo ?: return
        if (CastPlayback.active) return
        errors.played()
        val item = p.currentMediaItem?.localConfiguration?.uri
        val isRemoteRouted = item?.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME ||
            item?.scheme == YtmAudioResolver.SCHEME
        if (p.playerError != null && isRemoteRouted) {
            log("${current()?.title}: the audio sources changed, asked again")
            p.prepare(); p.play()
        }
        com.music.spotui.automix.AutoMix.sourcesChanged()
        autoMixSettingsChanged()
        prefetchNext(p)
    }

    /**
     * The song playing opened again where it is: its audio is read anew from the answer kept for it
     * (another source was picked for it in the player, see SongPlayer.switchSource). The queue, the
     * shuffle, the repeat and play or pause stay. False: nothing an extension streams plays here.
     */
    fun reopen(): Boolean {
        val p = exo ?: return false
        if (CastPlayback.active || !active.value) return false
        val scheme = p.currentMediaItem?.localConfiguration?.uri?.scheme
        if (scheme != com.music.spotui.extensions.ExtensionAudio.SCHEME && scheme != YtmAudioResolver.SCHEME) return false
        if (outgoing != null) endFade()
        autoMixSettingsChanged()
        val at = p.currentPosition
        log("${current()?.title}: another source picked, opened again at $at ms")
        errors.played()
        p.stop()
        p.seekTo(p.currentMediaItemIndex, at)
        p.prepare()
        return true
    }

    /** The downloads deleted during this session, by file: the song each one is (see [downloadsDeleted]). */
    private val deletedDownloads = HashMap<String, com.music.spotui.data.entity.SongsModel>()

    /** Replaced download files (e.g. compressed -> FLAC upgrade), keyed by old file URI. */
    private val replacedDownloads = HashMap<String, LocalTrack>()

    /**
     * A downloaded file was replaced on disk (e.g., FLAC upgrade): updates queued items pointing at
     * [oldUri] to [replacement] without interrupting the currently playing track's open descriptor.
     * On the main thread.
     */
    fun downloadReplaced(oldUri: String, replacement: LocalTrack) {
        val p = exo ?: return
        if (!active.value || tracks.isEmpty()) return
        val existingKey = tracks.firstOrNull { it.uri.toString() == oldUri && !it.catalogKey.isNullOrBlank() }?.catalogKey
        replacedDownloads[oldUri] = preserveCatalogKey(replacement, existingKey)
        val toSwap = indicesToSwapForReplacement(tracks.map { it.uri.toString() }, p.currentMediaItemIndex, oldUri)
        if (toSwap.isEmpty()) return
        for (i in toSwap) swap(p, i, preserveCatalogKey(replacement, tracks[i].catalogKey))
        log("download replaced while playing: updated ${toSwap.size} queued item(s) to ${replacement.title}")
        prefetchNext(p)
        publish()
    }

    /**
     * Downloads were deleted ([gone]: the song of each file, see OfflineStore.remove, removeAll): the
     * songs of the queue that played from those files play from their source, as the list's songs
     * never downloaded do (the extensions, else Spotify), or are left out offline (see
     * [DeletedDownloads]). The song playing keeps its open file and ends as usual. On the main thread.
     */
    fun downloadsDeleted(gone: Map<String, com.music.spotui.data.entity.SongsModel>) {
        val p = exo ?: return
        if (!active.value || tracks.isEmpty()) return
        deletedDownloads.putAll(gone)
        val cur = p.currentMediaItemIndex
        val plan = DeletedDownloads.plan(tracks.map { t -> gone[t.uri.toString()]?.let { com.music.spotui.data.offline.downloadKeyOf(it).ifBlank { null } } }, cur,
            com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app))
        if (plan.all { it == DeletedDownloads.Fix.KEEP }) return
        var streamed = 0; var dropped = 0; var droppedBefore = 0
        for (i in plan.indices.reversed()) when (plan[i]) {
            DeletedDownloads.Fix.STREAM -> { swap(p, i, com.music.spotui.extensions.ExtensionAudio.localTrack(gone.getValue(tracks[i].uri.toString()))); streamed++ }
            DeletedDownloads.Fix.DROP -> {
                p.removeMediaItem(i)
                val t = tracks.removeAt(i)
                queued -= t; radioSongs -= t
                unshuffled = unshuffled?.filterNot { it === t }
                dropped++; if (i < cur) droppedBefore++
            }
            DeletedDownloads.Fix.KEEP -> Unit
        }
        if (noFadeFor >= 0) noFadeFor -= droppedBefore
        log("downloads deleted while playing: $streamed songs of the queue play from their source, $dropped left out (offline or no id); ${current()?.title} ends from its open file")
        prefetchNext(p); continueIfLast(p)
        publish()
    }

    /** Puts [t] at [index] of the queue in place of the song there (same place in the queue, the shuffle and the radio). */
    private fun swap(p: ExoPlayer, index: Int, t: LocalTrack) {
        val old = tracks[index]
        p.replaceMediaItem(index, item(t))
        tracks[index] = t
        if (queued.remove(old)) queued += t
        if (radioSongs.remove(old)) radioSongs += t
        if (playingQueued === old) playingQueued = t
        unshuffled = unshuffled?.map { if (it === old) t else it }
    }

    /**
     * The file of the song the player is on is gone ([uri]: a download deleted while the queue
     * played, or a file that left the phone): never left stopped there. A deleted download plays
     * from its source (see [downloadsDeleted]); any other file is skipped, the queue stopping only
     * when the songs after it fail too (see StreamErrors).
     */
    private fun fileGone(p: ExoPlayer, uri: android.net.Uri) {
        val i = p.currentMediaItemIndex
        val t = tracks.getOrNull(i) ?: return
        val wasPlaying = p.playWhenReady
        val upgraded = replacedDownloads[uri.toString()]?.let { preserveCatalogKey(it, t.catalogKey) }
        if (upgraded != null) {
            log("${t.title}: its download was upgraded, switching to new file")
            val at = p.currentPosition
            swap(p, i, upgraded)
            p.seekTo(i, at); p.prepare()
            if (shouldResumeAfterError(wasPlaying, p.playWhenReady)) p.play()
            return
        }
        val song = deletedDownloads[uri.toString()]
            ?.takeIf { com.music.spotui.data.offline.downloadKeyOf(it).isNotBlank() && com.music.spotui.data.offline.OfflineStore.isOnline(Graph.app) }
        if (song != null) {
            log("${t.title}: its download was deleted, it plays from its source")
            // From where it was (a seek into a song whose file went reopens it).
            val at = p.currentPosition
            swap(p, i, com.music.spotui.extensions.ExtensionAudio.localTrack(song))
            p.seekTo(i, at); p.prepare()
            if (shouldResumeAfterError(wasPlaying, p.playWhenReady)) p.play()
            return
        }
        // No retry: a file that is not there will not be on a second open.
        errors.alreadyRetried(uri.toString())
        when (errors.failed(uri.toString(), p.hasNextMediaItem())) {
            StreamErrors.Step.SKIP -> {
                log("skipped ${t.title}: its file is gone")
                android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable_skipped, t.title), android.widget.Toast.LENGTH_SHORT).show()
                p.seekToNextMediaItem(); p.prepare()
                if (shouldResumeAfterError(wasPlaying, p.playWhenReady)) p.play()
            }
            else -> {
                log("stopped on ${t.title}: its file is gone, and the songs after it failed too or none follows")
                android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The most a song's start read ahead is kept (less when its address expires sooner). */
    private const val HEAD_KEEP_MS = 10 * 60_000L

    /**
     * [startMs]: where the song at [index] starts (a resume). [continues]: the extensions play the
     * queue, it goes on after its last song as Spotify's does (see continueIfLast). [paused]: the song
     * is put there paused (another source picked for it while it was paused), the user's play starts it.
     */
    fun play(
        list: List<LocalTrack>,
        index: Int,
        shuffle: Boolean = false,
        context: String? = null,
        contextUri: String = "",
        startMs: Long = 0L,
        continues: Boolean = false,
        paused: Boolean = false,
        allowSpotifyQueue: Boolean = true,
    ) {
        if (list.isEmpty()) return
        app.myspoti.host.android.Logbook.newSessionId()
        if (active.value) {
            current()?.let { outgoingTrack ->
                SongPlayer.reportLocalTrackLeaving(
                    t = outgoingTrack,
                    finalPositionMs = lastObservedPosMs.coerceAtLeast(0L),
                    durationMs = lastObservedDurMs.takeIf { it > 0L } ?: outgoingTrack.durationMs,
                    wasActuallyPlaying = lastObservedActuallyPlaying,
                    isFinal = true,
                )
                markLeavingReported(outgoingTrack)
            }
        }
        _ytmPlaybackFailure.value = null
        explicitPause = paused
        resetAdaptiveTracking()
        rebufferPolicy.reset()
        syncAudioStarving(false)
        val pickedTrack = list.getOrNull(index.coerceIn(0, list.lastIndex))
        val pickedSpotify = pickedTrack?.let(::spotifyId).orEmpty()
        val pickedYtm = ytmVideoIdOf(pickedTrack)
        val wasLocalActive = active.value
        val wasLocalPlaying = wasLocalActive && isPlaying()
        val wasSpotifyPlaying = !wasLocalActive && SongPlayer.isPlaying()
        val curLocal = if (wasLocalActive) current() else null
        val sameTrack = when {
            wasLocalActive && curLocal != null ->
                (pickedSpotify.isNotBlank() && spotifyId(curLocal) == pickedSpotify) ||
                    (pickedYtm != null && ytmVideoIdOf(curLocal) == pickedYtm)
            !wasLocalActive -> pickedSpotify.isNotBlank() && pickedSpotify == SongPlayer.currentTrackId
            else -> false
        }
        val automixOn = com.music.spotui.automix.AutoMix.on
        val crossfadeSec = CrossfadePref.seconds
        val fadeOutMs = if (!paused) EngineTransitionPolicy.handoffFadeOutMs(sameTrack, wasLocalPlaying || wasSpotifyPlaying, automixOn, crossfadeSec) else 0L
        val fadeInMs = if (!paused) EngineTransitionPolicy.handoffFadeInMs(sameTrack, wasLocalPlaying || wasSpotifyPlaying, automixOn, crossfadeSec) else 0L
        // Another song picked: repeat once was for the song left.
        val shown = SongPlayer.nowPlaying.value.uri.substringAfterLast(':')
        val picked = pickedSpotify
        if (SongPlayer.repeatMode.value == LocalRepeat.ONCE && (picked.isBlank() || picked != shown)) {
            log("repeat once: cancelled (another song picked), back to off")
            SongPlayer.setRepeatMode(LocalRepeat.OFF)
        }
        SongPlayer.pauseEngineForLocal(fadeOutMs = if (wasSpotifyPlaying) fadeOutMs else 0L)
        if (wasLocalPlaying && fadeOutMs > 0L) {
            endFade()
            detachForFadeOut(fadeOutMs)
        } else {
            cancelHandoffFadeOut()
        }
        forgetRadio(); this.continues = continues
        // A station is a queue of its own: no Spotify songs after it, and its reconnect tries start afresh.
        val isStation = list.singleOrNull()?.isRadio == true
        val isAiDj = contextUri == com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI
        radioRetries = 0; handler.removeCallbacks(radioSteady)
        // Spotify's queued songs (the account's: maybe queued on another device or install) play ONLY in Spotify-compatible queues.
        val allowSpotifyImport = allowSpotifyQueue && QueueSyncRules.isSpotifyCompatibleQueue(
            contextUri = contextUri,
            trackSpotifyIds = list.map(::spotifyIdOf),
            hasYtmTrack = list.any { ytmVideoIdOf(it) != null },
            isStation = isStation,
            isAiDj = isAiDj,
        )
        val (all, fromSpotify) = QueueSync.withSpotifyQueue(
            list = list,
            at = index.coerceIn(0, list.lastIndex),
            contextUri = contextUri,
            allowImport = allowSpotifyImport,
        )
        tracks.clear(); tracks.addAll(all); unshuffled = null
        // An index kept from fading belonged to the list before: this one fades from its first song.
        noFadeFor = -1
        queued.clear(); playingQueued = null; radioSongs.clear()
        queued += fromSpotify
        // Shuffle on: the picked song, then every other song of the list shuffled, those above it
        // too, as Spotify's shuffle does. Shuffling only the songs after the pick left the rest of
        // the list out (B6: 5 to 10 songs of a 40-song playlist queued, the shuffle button picks
        // a random song first). The list's order is kept for shuffle off.
        val start = index.coerceIn(0, list.lastIndex)
        val whole = shuffle && !isStation && all.size > 1
        val order = if (whole) LocalQueueOrder.shuffledWhole(all, start, isQueued) { it.shuffled() } else all
        if (whole) { tracks.clear(); tracks.addAll(order); unshuffled = all.filterNot(isQueued) }
        val resolvedName = resolveLocalContextName(
            explicitContext = context,
            contextUri = contextUri,
            knownContextName = SongPlayer::knownContextName,
            fallbackLocalFilesTitle = Graph.app.getString(app.myspoti.engine.R.string.local_files_title),
        )
        listName = resolvedName
        listUri = contextUri
        if (contextUri.isNotBlank() && resolvedName.isNotBlank()) {
            SongPlayer.registerContextName(contextUri, resolvedName)
        }
        active.value = true
        SystemEqBridge.sync(localActive = true)
        endFade()
        val p = player()
        p.shuffleModeEnabled = false
        // A new session takes the repeat the player shows (changed on a Spotify song meanwhile).
        replaying = null
        repeat = SongPlayer.repeatMode.value
        applyRepeat(p)
        // Paused before it loads: a player left playing by a song before never starts this one.
        clipStartHeld = false
        val pickedMediaKey = pickedYtm?.let { "ytm:$it" } ?: pickedSpotify
        val holdForClip = !paused && !CastPlayback.active && pickedTrack != null &&
            com.music.spotui.video.MusicVideoController.shouldHoldLocalStartForClip(pickedMediaKey)
        if (paused || holdForClip) p.pause()
        nextTransitionId(reason = if (paused) "play_paused" else if (holdForClip) "play_clip_barrier" else "play", route = routeLabelFor(pickedTrack?.uri), posMs = startMs.coerceAtLeast(0L))
        bufferingStartedAtMs = 0L
        // Timed (on the main thread, as Media3 wants): a long list's timeline is built here, the
        // hotspot of a 2.3.0 ANR (an audit asked for the measure before any change to it).
        val built = android.os.SystemClock.elapsedRealtime()
        p.setMediaItems(order.map(::item), if (whole) 0 else start, startMs.coerceAtLeast(0L))
        _currentPlaybackUri.value = p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri
        val took = android.os.SystemClock.elapsedRealtime() - built
        if (took >= 50) log("setMediaItems: ${order.size} songs in $took ms")
        // Publish immediately so UI metadata, artwork, and context header update before ExoPlayer buffers.
        publish()
        p.prepare()
        if (shuffle && !whole && !isStation) setShuffle(true)
        // A tap on a search result often precedes the player sheet. Do not inherit
        // the previous item's paused intent just because no surface is attached yet.
        com.music.spotui.video.MusicVideoController.onPlayIntentChanged(!paused && !CastPlayback.active)
        if (holdForClip && pickedTrack != null) {
            clipStartHeld = true
            com.music.spotui.video.MusicVideoController.registerAudioHold(pickedMediaKey)
            com.music.spotui.video.MusicVideoController.prepare(
                pickedMediaKey, pickedTrack.title, pickedTrack.artist, pickedTrack.durationMs,
            )
            if (fadeInMs > 0L) startHandoffFadeIn(p, fadeInMs) else p.volume = 1f
        } else if (!paused) {
            if (fadeInMs > 0L && !CastPlayback.active) startHandoffFadeIn(p, fadeInMs)
            else p.volume = 1f
            p.play()
        }
        continueIfLast(p)
    }

    /** Back to Spotify: stop and forget the local queue. */
    fun stop(fadeOutMs: Long = 0L, restoreQueue: Boolean = true) {
        if (!active.value) return
        current()?.let { outgoingTrack ->
            SongPlayer.reportLocalTrackLeaving(
                t = outgoingTrack,
                finalPositionMs = position().coerceAtLeast(0L),
                durationMs = duration().takeIf { it > 0L } ?: outgoingTrack.durationMs,
                wasActuallyPlaying = isPlaying(),
                isFinal = true,
            )
            markLeavingReported(outgoingTrack)
        }
        handler.removeCallbacks(progressTicker)
        lastObservedTrack = null
        lastObservedPosMs = 0L
        lastObservedDurMs = 0L
        lastObservedActuallyPlaying = false
        explicitPause = false
        resetAdaptiveTracking()
        rebufferPolicy.reset()
        syncAudioStarving(false)
        OfflineSwitchController.ownership.clear()
        clipStartHeld = false
        activeUnifiedClip = null
        unifiedVideoDisabled = false
        runCatching { exo?.clearVideoSurface() }
        com.music.spotui.video.MusicVideoController.onPlayIntentChanged(false)
        CastPlayback.stop(back = false)
        endFade()
        _ytmPlaybackFailure.value = null
        active.value = false
        _currentPlaybackUri.value = null
        SystemEqBridge.sync(localActive = false)
        listUri = ""; listName = ""
        ahead?.cancel(); ahead = null
        OfflineSwitchController.onLocalStopped()
        com.music.spotui.automix.AutoMix.cancelRequests()
        // A page left muted by an extension's mirror must not stay silent once Spotify plays again.
        SongPlayer.unmuteMirror()
        forgetRadio(); continues = false; deletedDownloads.clear()
        handler.removeCallbacks(radioSteady)
        if (fadeOutMs > 0L && exo?.isPlaying == true && !CastPlayback.active) {
            detachForFadeOut(fadeOutMs)
        } else {
            cancelHandoffFadeOut()
            exo?.let { it.stop(); it.clearMediaItems() }
        }
        tracks.clear(); unshuffled = null
        queued.clear(); playingQueued = null; radioSongs.clear()
        if (restoreQueue) SongPlayer.restoreEngineQueue()
    }


    // ── AutoMix (see com.music.spotui.automix.AutoMix) ──
    // Two decks, no song ever handed from one player to another: the next song is prepared on a
    // second player (the deck) at its entry point, started muted a little before the mix and brought
    // in step with the song playing by nudging its speed (a phase-locked loop on both positions).
    // When the mix starts the deck becomes the main player (queue, listener, audio focus: see
    // [takeOver]) and the old one plays out the mix as the crossfade's outgoing player, then stops.
    // Gains are the players' volumes, the bass swap and filters the decks' DynamicsProcessing: both
    // act on what is heard now. The deck's speed goes back to the song's own after the mix.

    enum class MixState { PREPARING, READY, PREROLL, MIXING, RESTORING }

    private class MixRun(
        var plan: app.myspoti.automix.MixPlan,
        val toIndex: Int,
        val toId: String,
        val deck: ExoPlayer,
        var eq: com.music.spotui.automix.DeckEq?,
        /** Where the deck starts (B's time, ms): the entry point less the muted run-up. */
        var startMs: Long,
        /** A mix for Next: started from A's next downbeat once the deck is ready (see [mixOnSkip]). */
        val skip: Boolean = false,
    ) {
        val createdAt = android.os.SystemClock.uptimeMillis()
        /** The run-up, in the outgoing song's ms: only as long as B has audio before its entry point. */
        val runUpA get() = (plan.entryB * 1000 - startMs) / plan.speedB
        var firstLocked = false
        var moves = 0
        var startedAt = 0L
        var lastTickAt = 0L
        /** The deck's position moved by the speed nudges since its start (ms of B). */
        var corrected = 0.0
        var state = MixState.PREPARING
        var a: ExoPlayer? = null
        var eqA: com.music.spotui.automix.DeckEq? = null
        var lastSpeed = 0f
        val errors = ArrayDeque<Double>()
        var locked = false
        var worstMs = 0.0
        var loggedAt = 0L
        var bufferedHold = false
        var recoveryGainA = 1f
        var recoveryStartedAt = 0L
        /** A data plan's outgoing lanes are armed and the deck's volume up: its automation decides what is heard. */
        var go = false
        private var incomingLevel: app.myspoti.automix.segue.LaneCurve? = null
        /** The incoming song's gain in a data plan at [x] of the window. */
        fun segueGainB(x: Double): Double {
            val p = plan.segue ?: return 1.0
            val c = incomingLevel ?: p.lanes.firstOrNull { it.side == app.myspoti.automix.segue.LaneSide.INCOMING && it.target == app.myspoti.automix.segue.Target.LEVEL }
                ?.let { app.myspoti.automix.segue.LaneCurve(it) }?.also { incomingLevel = it } ?: return 1.0
            val u = x * app.myspoti.automix.segue.SegueFormat.T_MAX
            return if (c.isNull(u)) 0.0 else Math.pow(10.0, c.value(u) / 20)
        }
        /** Progress of the mix from the outgoing song's position (1 once it ended). */
        fun progress(): Double = a?.let {
            if (it.playbackState == Player.STATE_ENDED || it.playbackState == Player.STATE_IDLE) 1.0
            else ((it.currentPosition / 1000.0) - plan.exitA) / plan.length
        } ?: 1.0
    }

    /** The plan for the song playing → the next one, once both are analysed. */
    private class Planned(
        val fromIndex: Int, val toId: String, val plan: app.myspoti.automix.MixPlan,
        val analysisA: app.myspoti.automix.TrackAnalysis? = null,
        val analysisB: app.myspoti.automix.TrackAnalysis? = null,
    ) { val provisional get() = analysisA == null || analysisB == null }
    @Volatile private var planned: Planned? = null
    private var mix: MixRun? = null
    /** The main player's EQ (a deck's once it took over). */
    private var deckEq: com.music.spotui.automix.DeckEq? = null
    private var asking: String? = null
    private var planningPair: Pair<Int, String>? = null
    private var preparationFailures = 0
    private var retryDeckAt = 0L
    private var askedAt = 0L
    /** The analyses for which the policy chose plain playback: no need to ask again every tick. */
    private var noMixFor: Pair<app.myspoti.automix.TrackAnalysis, app.myspoti.automix.TrackAnalysis>? = null

    private const val PREPARE_LEAD_MS = 15_000L
    /**
     * How long a deck takes from play to sound (ms), learned at each start (about a second in, once
     * the AudioTrack's timestamps hold) and kept: the deck is started that much earlier.
     */
    private var startLead = Graph.app.getSharedPreferences("myspoti_prefs", 0).getFloat("automix_start_lead", 120f).toDouble()
    private const val RUN_UP_MS = 2_500L

    /** One AutoMix step (every 200 ms, every 20 ms around a mix). False: no more ticks. */
    private fun mixTick(p: ExoPlayer): Boolean = mixStep(p).also { updateCue() }

    private fun mixStep(p: ExoPlayer): Boolean {
        val m = mix
        if (m != null && m.state >= MixState.MIXING) return mixing(m)
        if (!p.isPlaying) return false
        val next = p.nextMediaItemIndex
        val canMix = next != C.INDEX_UNSET && !LocalRepeat.loopsSong(repeat, p.mediaItemCount) && p.playWhenReady
        if (!canMix) { if (m != null) cancelMix("no next song"); whyNot(null); return true }
        val nextId = p.getMediaItemAt(next).mediaId
        // The next song changed (queue edited): the deck prepared for another one goes.
        if (m != null && (m.toIndex != next || m.toId != nextId)) cancelMix("the next song changed")
        val pos = p.currentPosition
        val run = mix
        if (run != null && !run.skip && run.state < MixState.PREROLL && planned?.provisional == true) upgradePreparedFallback(run, p, next, nextId)
        if (run == null) {
            val plan = planFor(p, next, nextId) ?: return true
            val exitMs = (plan.exitA * 1000).toLong()
            if (preparationFailures < 3 && android.os.SystemClock.uptimeMillis() >= retryDeckAt && pos >= exitMs - RUN_UP_MS - PREPARE_LEAD_MS && pos < exitMs - MixPreparation.MIN_LEAD_MS) prepareDeck(p, next, nextId, plan)
            return true
        }
        val exitMs = (run.plan.exitA * 1000).toLong()
        val startAt = exitMs - run.runUpA - startLead
        when (run.state) {
            MixState.PREPARING -> {
                // A late natural deck replans a future cue; a skip keeps its short overall deadline.
                if (run.skip && android.os.SystemClock.uptimeMillis() - run.createdAt > SKIP_WAIT_MS) {
                    cancelMix("not ready in time for the skip"); p.seekToNextMediaItem()
                } else if (!run.skip && pos > exitMs - MixPreparation.MIN_LEAD_MS) cancelMix("the next song was not ready in time; replanning")
            }
            MixState.READY -> {
                // A skip's deck ready later than its plan: the mix moves to A's next downbeat.
                if (run.skip && pos > startAt + 20) {
                    // Never more than twice: a Next always leaves the song within a few seconds.
                    if (++run.moves > 2) { cancelMix("the skip could not start"); p.seekToNextMediaItem(); return true }
                    run.plan = skipPlan(p, next, pos)
                    com.music.spotui.automix.AutoMix.journal("skip moved: ${run.plan}")
                } else if (!run.skip && pos > exitMs + 250) cancelMix("cue passed before run-up; replanning")
                else {
                    segueGo(run, p, pos, exitMs)
                    if (mix === run && pos >= startAt) startRunUp(run)
                }
            }
            MixState.PREROLL -> {
                lock(run, p, preroll = true)
                segueGo(run, p, pos, exitMs)
                if (mix !== run) return true
                if (run.plan.segue != null) {
                    if (pos >= exitMs) {
                        if (run.go && run.deck.isPlaying) takeOver(run, p)
                        else if (pos > exitMs + 1_500) cancelMix("deck not playing at the cue; replanning")
                    }
                } else if (pos >= exitMs) {
                    val d = run.deck
                    val remaining = (d.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - d.currentPosition
                    if (MixPreparation.readyToTakeOver(d.isPlaying, d.totalBufferedDuration, remaining, run.errors.lastOrNull(), run.plan.synced)) takeOver(run, p)
                    else if (pos > exitMs + 1_500) cancelMix("deck not buffered or aligned at the cue; replanning")
                }
            }
            else -> Unit
        }
        return true
    }

    /**
     * The next AutoMix step: every 20 ms from the deck's readiness (its start and the lock depend on
     * it), 200 ms around the mix, once a second while it is far (the deck is prepared 15 s ahead,
     * and a queue edit is still seen within a second): no 5 wakes a second through a whole song.
     */
    private fun mixTickDelay(p: ExoPlayer): Long {
        mix?.let { return if (it.state >= MixState.READY) 20 else 200 }
        val exit = planned?.takeIf { it.fromIndex == p.currentMediaItemIndex }?.let { (it.plan.exitA * 1000).toLong() }
            ?: p.duration.takeIf { it > 0 } ?: return 200
        return if (exit - p.currentPosition > PREPARE_LEAD_MS + RUN_UP_MS + 3_000) 1_000 else 200
    }

    /** Why the next pair is not mixed, for the screens (see AutoMix.whyNot). */
    private fun whyNot(r: com.music.spotui.automix.AutoMix.Reason?) {
        if (com.music.spotui.automix.AutoMix.pairReason.value != r) com.music.spotui.automix.AutoMix.pairReason.value = r
    }

    /** A podcast episode or an audiobook at either end, with "Mix podcasts" off: the two are not mixed. */
    private fun spoken(a: LocalTrack?, b: LocalTrack?): Boolean =
        !com.music.spotui.automix.AutoMix.mixPodcasts && (a?.speech == true || b?.speech == true)

    /** The plan for this pair: the analysed one, else (once the end is near) a fade on the songs' lengths. */
    private fun planFor(p: ExoPlayer, next: Int, nextId: String): app.myspoti.automix.MixPlan? {
        val cur = p.currentMediaItemIndex
        val a = tracks.getOrNull(cur) ?: return null
        val b = tracks.getOrNull(next) ?: return null
        val pair = cur to nextId
        if (planningPair != pair) {
            planningPair = pair; planned = null; preparationFailures = 0; retryDeckAt = 0; noMixFor = null
        }
        // Policies are checked before a cached plan: a setting must apply immediately.
        if (spoken(a, b)) { planned = null; whyNot(com.music.spotui.automix.AutoMix.Reason.Podcast); return null }
        if (followsOnAlbum(a, b)) { planned = null; whyNot(com.music.spotui.automix.AutoMix.Reason.Album); return null }
        val ahead = "$cur|$nextId|${a.uri}|${b.uri}|${if (next + 1 < p.mediaItemCount) p.getMediaItemAt(next + 1).mediaId else ""}"
        val now = android.os.SystemClock.uptimeMillis()
        if (asking != ahead || now - askedAt >= 5_000) {
            asking = ahead; askedAt = now
            com.music.spotui.automix.AutoMix.request(listOfNotNull(a.uri, b.uri, tracks.getOrNull(next + 1)?.uri)) {
                handler.post {
                    if (active.value && com.music.spotui.automix.AutoMix.on) {
                        cuePair = ""
                        if (exo?.isPlaying == true) { handler.removeCallbacks(tick); handler.post(tick) }
                    }
                }
            }
        }
        val ra = com.music.spotui.automix.AutoMix.analysis(a.uri)
        val rb = com.music.spotui.automix.AutoMix.analysis(b.uri)
        val old = planned?.takeIf { it.fromIndex == cur && it.toId == nextId }
        val enoughLead = old != null && old.plan.exitA * 1000 > p.currentPosition + MixPreparation.MIN_LEAD_MS
        val upgraded = preparationFailures < 2 && old != null && MixPreparation.mayReplacePlan(mix?.state?.let { it >= MixState.PREROLL } == true, old.provisional, ra != null && rb != null)
        if (enoughLead && !upgraded && (old!!.provisional || old.analysisA === ra && old.analysisB === rb)) return old.plan
        val refused = (if (ra == null) com.music.spotui.automix.AutoMix.missing(a.uri) else null) ?: (if (rb == null) com.music.spotui.automix.AutoMix.missing(b.uri) else null)
        whyNot(refused)
        val segue = com.music.spotui.automix.AutoMix.segueActive
        if (segue && ra != null && rb != null && preparationFailures < 2 && noMixFor?.first === ra && noMixFor?.second === rb) return null
        if (ra != null && rb != null && preparationFailures < 2) {
            val earliest = (p.currentPosition + RUN_UP_MS + startLead + 500) / 1000.0
            if (!segueDecided(a, b, ra, rb, earliest)) return null
            choosePlan(ra, rb, earliest).also { if (it == null && segue) { noMixFor = ra to rb; planned = null; whyNot(null); return null } }?.let { plan ->
                planned = Planned(cur, nextId, plan, ra, rb)
                whyNot(null)
                com.music.spotui.automix.AutoMix.journal("plan ${a.title} → ${b.title}: $plan")
                return plan
            }
        }
        val dur = p.duration.takeIf { it > 0 } ?: return null
        if (dur - p.currentPosition > PREPARE_LEAD_MS + RUN_UP_MS + 1000 && preparationFailures < 2) return null
        val settings = com.music.spotui.automix.AutoMix.settings()
        val wantedLength = if (settings.style == app.myspoti.automix.MixPlan.Style.FADE) settings.smoothSec else 6.0
        val exit = maxOf(dur / 1000.0 - wantedLength, (p.currentPosition + MixPreparation.MIN_LEAD_MS + 300) / 1000.0)
        val length = minOf(wantedLength, dur / 1000.0 - exit)
        if (length < 0.35) { planned = null; return null }
        val plan = app.myspoti.automix.MixPlan(app.myspoti.automix.MixPlan.Style.FADE, exit, rb?.contentStart ?: 0.0, length, 1.0, 0, 0.5, 0.1, 1.0, 0.0,
            if (preparationFailures > 0) "fade: recovering a late deck" else "fade: analysis pending")
        planned = Planned(cur, nextId, plan)
        whyNot(refused ?: if (com.music.spotui.automix.AutoMix.frugal()) com.music.spotui.automix.AutoMix.Reason.Frugal else com.music.spotui.automix.AutoMix.Reason.NotAnalyzed)
        com.music.spotui.automix.AutoMix.journal("provisional plan ${a.title} → ${b.title}: $plan")
        return plan
    }

    /** A data plan being worked out away from the main thread: weighing the candidates takes long enough to be felt there. */
    private class SegueWork(val ra: app.myspoti.automix.TrackAnalysis, val rb: app.myspoti.automix.TrackAnalysis) {
        @Volatile var done = false
        var plan: app.myspoti.automix.MixPlan? = null
        var note = ""
    }
    private val segueWorker by lazy { java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "segue-plan").apply { isDaemon = true } } }
    private var segueWork: SegueWork? = null

    /** Whether [choosePlan] has its answer for this pair; asked for the first time, it starts the work. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun segueDecided(a: LocalTrack, b: LocalTrack, ra: app.myspoti.automix.TrackAnalysis, rb: app.myspoti.automix.TrackAnalysis, earliest: Double): Boolean {
        if (!com.music.spotui.automix.AutoMix.segueActive) return true
        segueWork?.takeIf { it.ra === ra && it.rb === rb }?.let { return it.done }
        val album = a.album.trim()
        val sameAlbum = com.music.spotui.automix.AutoMix.albumOrder && album.isNotEmpty() && !album.equals("<unknown>", true) && album.equals(b.album.trim(), true)
        // Its lanes must be armed before the audio chain, ahead of the player, reaches the cue.
        val chainAheadMs = exo?.let { p -> segueStages[p]?.takeIf { it.marked }?.let { (it.positionUs / 1000 - p.currentPosition).coerceAtLeast(0) } } ?: 0L
        val from = earliest + (chainAheadMs + MixPreparation.SEGUE_ARM_LEAD_MS) / 1000.0
        val listener = rate()
        val work = SegueWork(ra, rb)
        segueWork = work
        segueWorker.execute {
            runCatching {
                val sungA = sung(a, ra); val sungB = sung(b, rb)
                val d = com.music.spotui.automix.AutoMix.decide(sungA, sungB, from, sameAlbum, listener)
                val voices = "voices ${if (sungA.voiceKnown) "lyrics" else "estimate"}/${if (sungB.voiceKnown) "lyrics" else "estimate"}"
                work.note = "segue ${d.level} ${d.shape ?: ""} ${d.fingerprint?.take(12) ?: ""} $voices${if (d.attempts.isEmpty()) "" else ": ${d.why}"}"
                work.plan = app.myspoti.automix.segue.SeguePolicy.timing(d)
            }.onFailure { work.note = "segue failed: $it"; work.plan = null }
            work.done = true
        }
        return false
    }

    /**
     * A plan's speed as player parameters. Keeping the pitch costs artefacts on music; a change this small
     * is below what is heard as out of tune, so it goes by resampling alone.
     */
    private fun mixParameters(plan: app.myspoti.automix.MixPlan, speed: Float): androidx.media3.common.PlaybackParameters {
        val tiny = plan.segue != null && kotlin.math.abs(plan.speedB - 1) <= 0.01
        return if (tiny) androidx.media3.common.PlaybackParameters(speed, speed / rate()) else androidx.media3.common.PlaybackParameters(speed)
    }

    /** [analysis] with its voices from the song's timed lyrics, when they are already here. On the plan's thread. */
    private fun sung(t: LocalTrack, analysis: app.myspoti.automix.TrackAnalysis): app.myspoti.automix.TrackAnalysis {
        val lyrics = com.music.spotui.data.api.LyricsApi.known(com.music.spotui.data.api.LyricsApi.Track(spotifyId(t), t.title, t.artist, t.album, t.durationMs)) ?: return analysis.withLearnedVoices()
        val lines = lyrics.lines.map { l ->
            app.myspoti.automix.SungSpans.Line(l.timeMs, l.words?.lastOrNull()?.endMs?.takeIf { it > 0 }, l.text.isNotBlank())
        }
        return app.myspoti.automix.SungSpans.of(lines, analysis.duration)?.let(analysis::withSung) ?: analysis.withLearnedVoices()
    }

    /** The plan for two analysed songs, once [segueDecided]. With the data plans on, null means the policy chose plain playback. */
    private fun choosePlan(ra: app.myspoti.automix.TrackAnalysis, rb: app.myspoti.automix.TrackAnalysis, earliest: Double): app.myspoti.automix.MixPlan? {
        if (!com.music.spotui.automix.AutoMix.segueActive) return com.music.spotui.automix.AutoMix.planAfter(ra, rb, earliest)
        val work = segueWork ?: return null
        segueWork = null
        com.music.spotui.automix.AutoMix.journal(work.note)
        return work.plan
    }

    /**
     * A data plan's last check ahead of its cue: both songs placed and buffered. The outgoing lanes are
     * armed before the audio chain reaches the cue. Refused, the deck goes while the song is still
     * whole, and a late failure falls back on the plain fade as any other deck.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun segueGo(run: MixRun, p: ExoPlayer, pos: Long, exitMs: Long) {
        val plan = run.plan.segue ?: return
        if (run.go) return
        val d = run.deck
        val stageA = segueStages[p]; val stageB = segueStages[d]
        val lead = if (stageA?.marked == true) MixPreparation.chainLeadMs(plan.outgoing.anchorUs, stageA.positionUs) else exitMs - pos
        if (lead > MixPreparation.SEGUE_ARM_LEAD_MS) return
        val remaining = (d.duration.takeIf { it > 0 } ?: Long.MAX_VALUE) - d.currentPosition
        val ready = stageA != null && stageB != null && stageA.marked && stageB.marked &&
            MixPreparation.segueReady(d.playbackState == Player.STATE_READY, d.totalBufferedDuration, remaining,
                MixPreparation.placed(stageA.positionUs, pos), MixPreparation.placed(stageB.positionUs, d.currentPosition),
                if (run.state == MixState.PREROLL && run.plan.synced) run.errors.lastOrNull() else null)
        if (ready) {
            stageA!!.arm(plan, app.myspoti.automix.segue.LaneSide.OUTGOING)
            d.volume = 1f
            run.go = true
            com.music.spotui.automix.AutoMix.journal("segue armed: the chain is $lead ms before the cue and ${stageA.positionUs / 1000 - pos} ms ahead of the player, the cue ${exitMs - pos} ms away")
        } else if (lead < MixPreparation.SEGUE_ARM_MIN_MS) {
            cancelMix("segue not ready $lead ms before the cue (chain ${stageA?.marked}/${stageB?.marked}, buffered ${d.totalBufferedDuration} ms); replanning")
        }
    }

    /** A prepared but silent fallback can still become a real mix when its analysis finishes. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun upgradePreparedFallback(run: MixRun, p: ExoPlayer, next: Int, nextId: String) {
        if (preparationFailures >= 2) return
        val a = tracks.getOrNull(p.currentMediaItemIndex)?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) } ?: return
        val b = tracks.getOrNull(next)?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) } ?: return
        val trackA = tracks.getOrNull(p.currentMediaItemIndex) ?: return
        val trackB = tracks.getOrNull(next) ?: return
        val earliest = (p.currentPosition + RUN_UP_MS + startLead + 500) / 1000.0
        if (!segueDecided(trackA, trackB, a, b, earliest)) return
        // Once per completed analysis pair, including pairs with no future musical cue.
        planned = Planned(p.currentMediaItemIndex, nextId, run.plan, a, b)
        val plan = choosePlan(a, b, earliest)
        if (plan == null) {
            // The policy says no effect: the prepared fade goes too.
            if (com.music.spotui.automix.AutoMix.segueActive) { noMixFor = a to b; cancelMix("no mix for this pair", again = true) }
            return
        }
        run.plan = plan
        plan.segue?.let { s -> run.eq?.neutral(); segueStages[run.deck]?.arm(s, app.myspoti.automix.segue.LaneSide.INCOMING) }
        run.startMs = (plan.entryB * 1000 - minOf(plan.entryB * 1000, RUN_UP_MS * plan.speedB)).toLong().coerceAtLeast(0L)
        run.deck.playbackParameters = mixParameters(plan, (plan.speedB * rate()).toFloat())
        run.lastSpeed = run.deck.playbackParameters.speed
        run.deck.seekTo(run.startMs)
        run.state = if (run.deck.playbackState == Player.STATE_READY) MixState.READY else MixState.PREPARING
        planned = Planned(p.currentMediaItemIndex, nextId, plan, a, b)
        com.music.spotui.automix.AutoMix.journal("analysis ready: prepared fallback upgraded to $plan")
    }

    /**
     * [b] is the song after [a] on their album: by the files' track numbers (the next track, or the
     * first of the next disc); without numbers (streams, downloads), when the album itself is the
     * list and [b] follows [a] in its own order (the shuffle aside). Two songs of one album that do
     * not follow each other there are mixed as any others.
     */
    private fun followsOnAlbum(a: LocalTrack, b: LocalTrack): Boolean {
        // Turned off in the settings: every pair is mixed.
        if (!com.music.spotui.automix.AutoMix.albumOrder) return false
        val x = a.album.trim(); val y = b.album.trim()
        if (x.isEmpty() || x.equals("<unknown>", true) || !x.equals(y, ignoreCase = true)) return false
        if (a.trackNo > 0 && b.trackNo > 0) {
            val da = a.trackNo / 1000; val ta = a.trackNo % 1000; val db = b.trackNo / 1000; val tb = b.trackNo % 1000
            return (db == da && tb == ta + 1) || (db == da + 1 && tb == 1)
        }
        if (!listUri.startsWith("spotify:album:")) return false
        val order = unshuffled ?: tracks
        val i = order.indexOfFirst { it === a }
        return i >= 0 && order.getOrNull(i + 1) === b
    }

    private const val SKIP_WAIT_MS = 2500L
    /** How long a skip waits from the deck's readiness to the mix (the run-up). */
    private const val SKIP_RUN_UP_MS = 600L

    /** The skip mix from A's time [posMs] (ms), on what is analysed of both songs. */
    private fun skipPlan(p: ExoPlayer, next: Int, posMs: Long): app.myspoti.automix.MixPlan {
        val a = tracks.getOrNull(p.currentMediaItemIndex)?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) }
        val b = tracks.getOrNull(next)?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) }
        // A skip may stretch more than a natural mix (12 %): it is short, and B is back to its tempo soon after.
        val s = com.music.spotui.automix.AutoMix.settings().let { app.myspoti.automix.MixPlanner.Settings(maxStretch = maxOf(it.maxStretch, 0.12), lengthBias = it.lengthBias, style = it.style) }
        val lead = (SKIP_RUN_UP_MS + startLead) / 1000.0
        if (com.music.spotui.automix.AutoMix.nextStyle == 2) app.myspoti.automix.MixPlanner.planSkipFull(a, b, posMs / 1000.0, lead, s)?.let { return it }
        return app.myspoti.automix.MixPlanner.planSkip(a, b, posMs / 1000.0, lead, s)
    }

    /**
     * Next with AutoMix on: the next song is prepared on the deck and mixed in from A's next
     * downbeat (a short beat-matched blend, a cut on the beat, or a quick fade). False: a plain skip
     * (nothing to mix into, casting, a mix already playing). A second Next skips at once.
     */
    private fun mixOnSkip(): Boolean {
        val p = exo ?: return false
        if (!com.music.spotui.automix.AutoMix.on || !com.music.spotui.automix.AutoMix.mixOnNext || CastPlayback.active || !p.isPlaying || outgoing != null) return false
        mix?.let { if (it.skip || it.state >= MixState.PREROLL) return false }
        val next = p.nextMediaItemIndex
        if (next == C.INDEX_UNSET || LocalRepeat.loopsSong(repeat, p.mediaItemCount)) return false
        if (spoken(tracks.getOrNull(p.currentMediaItemIndex), tracks.getOrNull(next))) return false
        cancelMix("skip", again = true)
        val plan = skipPlan(p, next, p.currentPosition)
        com.music.spotui.automix.AutoMix.journal("skip: $plan")
        prepareDeck(p, next, p.getMediaItemAt(next).mediaId, plan, skip = true)
        handler.removeCallbacks(tick); handler.post(tick)
        return true
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun prepareDeck(p: ExoPlayer, next: Int, nextId: String, plan: app.myspoti.automix.MixPlan, skip: Boolean = false) {
        val t = tracks.getOrNull(next) ?: return
        val deck = build(false, deck = true)
        deck.volume = 0f
        deck.skipSilenceEnabled = false
        deck.playbackParameters = mixParameters(plan, (plan.speedB * rate()).toFloat())
        val runUpB = minOf(plan.entryB * 1000, (if (skip) SKIP_RUN_UP_MS else RUN_UP_MS) * plan.speedB)
        val start = (plan.entryB * 1000 - runUpB).toLong().coerceAtLeast(0L)
        // A data plan's lanes play in the audio chain, on no effect of the player's session.
        val run = MixRun(plan, next, nextId, deck, (if (plan.segue == null && com.music.spotui.automix.AutoMix.djEq) com.music.spotui.automix.DeckEq.attach(deck.audioSessionId) else null), start, skip)
        plan.segue?.let { segueStages[deck]?.arm(it, app.myspoti.automix.segue.LaneSide.INCOMING) }
        run.eq?.set(app.myspoti.automix.MixPlan.KILL, 0.0)
        run.lastSpeed = deck.playbackParameters.speed
        run.a = p; run.eqA = deckEq
        mix = run
        deck.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                if (mix !== run || run.state >= MixState.MIXING || !com.music.spotui.automix.AutoMix.djEq || run.plan.segue != null) return
                run.eq?.release()
                run.eq = com.music.spotui.automix.DeckEq.attach(audioSessionId)
                run.eq?.set(app.myspoti.automix.MixPlan.KILL, 0.0)
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (mix === run && state == Player.STATE_READY && run.state == MixState.PREPARING) {
                    run.state = MixState.READY
                    com.music.spotui.automix.AutoMix.journal("deck ready on ${t.title} at $start ms")
                }
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (mix === run && run.state < MixState.MIXING) cancelMix("deck error ${error.errorCodeName}")
            }
        })
        deck.setMediaItem(item(t), start)
        deck.prepare()
        com.music.spotui.automix.AutoMix.journal("deck preparing ${t.title} from $start ms")
    }

    private fun startRunUp(run: MixRun) {
        run.state = MixState.PREROLL
        run.errors.clear(); run.locked = false
        run.deck.play()
        run.startedAt = android.os.SystemClock.uptimeMillis()
        com.music.spotui.automix.AutoMix.journal(String.format("run-up started (%.0f ms, start lead %.0f ms)", run.runUpA, startLead))
    }

    /**
     * Keeps the deck on its place in the mix: its position against where the outgoing song's says it
     * should be, corrected by a speed nudge (a seek when far off during the muted run-up).
     */
    private fun lock(run: MixRun, a: ExoPlayer, preroll: Boolean, quiet: Boolean = false) {
        val plan = run.plan
        if (!plan.synced && !preroll) return
        // A cut between tempos too far apart: B's first downbeat on A's is all there is to hold; after
        // it the two run apart anyway (A is gone within two beats), so B is left at its own pace.
        if (!preroll && plan.style == app.myspoti.automix.MixPlan.Style.CUT && plan.restoreSec == 0.0) return
        val d = run.deck
        if (!d.isPlaying) return
        val aPos = a.currentPosition; val bPos = d.currentPosition
        val target = plan.entryB * 1000 + (aPos - plan.exitA * 1000) * plan.speedB
        // Started well before its time (a pause and play moved the outgoing song back): wait for it again.
        // (Started early by the start delay on purpose: up to that much before its start is expected.)
        if (preroll && target < run.startMs - startLead * plan.speedB - 300) { d.pause(); d.seekTo(run.startMs); run.state = MixState.READY; run.errors.clear(); return }
        val err = bPos - target
        // Five readings: a player's position moves in steps of 10–20 ms, three let that noise through.
        run.errors.addLast(err); while (run.errors.size > 5) run.errors.removeFirst()
        val e = run.errors.sorted()[run.errors.size / 2]
        val base = plan.speedB * rate()
        // A second after the start, the deck's distance says how late it sounded: the next starts that much earlier.
        val sinceStart = android.os.SystemClock.uptimeMillis() - run.startedAt
        if (!run.firstLocked && run.startedAt > 0 && sinceStart in 900..1600 && run.errors.size == 3) {
            run.firstLocked = true
            // The correction already made by the speed since the start counts too.
            startLead = (startLead - 0.6 * (e - run.corrected) / plan.speedB).coerceIn(0.0, 500.0)
            Graph.app.getSharedPreferences("myspoti_prefs", 0).edit().putFloat("automix_start_lead", startLead.toFloat()).apply()
        }
        if (preroll && kotlin.math.abs(e) > 400 && run.errors.size == 3) {
            d.seekTo((target + 120).toLong().coerceAtLeast(0L)); run.errors.clear(); return
        }
        run.locked = kotlin.math.abs(e) < 15
        if (!preroll) run.worstMs = maxOf(run.worstMs, kotlin.math.abs(e))
        // Muted: fast and strong. Heard, even low in the mix, gentle: up to 5 % within 300 ms there
        // made B's tempo sway between 1.04 and 1.11 every second over a 9 % stretch (reported as a mess),
        // for gaps of 5–20 ms that are mostly the positions' own noise.
        val dead = if (preroll) 2.0 else 12.0
        val horizon = if (preroll) 300.0 else if (quiet) 800.0 else 2000.0
        val limit = if (preroll) 0.08 else if (quiet) 0.015 else 0.008
        val nudge = if (kotlin.math.abs(e) <= dead) 0.0 else (-e / horizon).coerceIn(-limit, limit)
        val speed = (base * (1 + nudge)).toFloat()
        // What the nudges moved the deck by so far (ms of B), for the start delay learnt above.
        if (run.lastTickAt > 0 && run.lastSpeed > 0) run.corrected += (run.lastSpeed / base - 1) * (android.os.SystemClock.uptimeMillis() - run.lastTickAt) * plan.speedB
        run.lastTickAt = android.os.SystemClock.uptimeMillis()
        if (kotlin.math.abs(speed - run.lastSpeed) > 0.0005f) {
            d.playbackParameters = mixParameters(run.plan, speed)
            run.lastSpeed = speed
        }
        // Once a second in the journal: how far the deck is from its place.
        val now = android.os.SystemClock.uptimeMillis()
        if (now - run.loggedAt >= 1000) {
            run.loggedAt = now
            com.music.spotui.automix.AutoMix.journal(String.format("%s: deck %+.0f ms, speed %.4f", if (preroll) "run-up" else "mix", e, speed))
        }
    }

    /**
     * The mix starts: the deck becomes the main player (the queue around its song, the listener, the
     * audio focus), the old main player plays the mix out as the outgoing one.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun takeOver(run: MixRun, a: ExoPlayer) {
        val d = run.deck
        if (!d.isPlaying || d.playbackState != Player.STATE_READY) return
        if (run.toIndex !in 0 until a.mediaItemCount) return cancelMix("the queue moved")
        if (a.getMediaItemAt(run.toIndex).mediaId != run.toId) return cancelMix("the queue moved")
        val err = run.errors.lastOrNull() ?: 0.0
        val items = (0 until a.mediaItemCount).map(a::getMediaItemAt)
        if (run.toIndex > 0) d.addMediaItems(0, items.subList(0, run.toIndex))
        if (run.toIndex + 1 < items.size) d.addMediaItems(items.subList(run.toIndex + 1, items.size))
        d.repeatMode = a.repeatMode
        d.shuffleModeEnabled = false
        mainListener?.let(a::removeListener)
        // The old player keeps its own song alone: at its end it stops there (with the queue it went
        // on to the next song, the one the deck plays, from 0:00, heard at full volume).
        val own = a.currentMediaItemIndex
        if (own + 1 < a.mediaItemCount) a.removeMediaItems(own + 1, a.mediaItemCount)
        if (own > 0) a.removeMediaItems(0, own)
        a.repeatMode = Player.REPEAT_MODE_OFF
        // The focus moves with the main role: given up by the old player first, so it does not pause.
        a.setAudioAttributes(audioAttributes, false); a.setHandleAudioBecomingNoisy(false)
        d.setAudioAttributes(audioAttributes, !mirrorActive); d.setHandleAudioBecomingNoisy(true)
        val prevTrackId = playbackKeyOf(tracks.getOrNull(a.currentMediaItemIndex))
        mainListener = listenerFor(d).also(d::addListener)
        exo = d
        outgoing = a
        run.eqA = deckEq
        // A later plain plan still needs the main player's EQ.
        deckEq = run.eq ?: if (run.plan.segue != null && com.music.spotui.automix.AutoMix.djEq) com.music.spotui.automix.DeckEq.attach(d.audioSessionId) else null
        run.state = MixState.MIXING
        SongPlayer.onLocalFade(true)
        com.music.spotui.automix.AutoMix.journal(String.format("mix started (%s), deck %+.0f ms from its place%s", run.plan.style, err, if (run.locked) ", locked" else ""))
        // What a transition of the main player does (not the move to 0:00: the deck starts where the plan says).
        if (OfflineSwitchController.onLocalAutoAdvanced(prevTrackId, playbackKeyOf(current()))) {
            endFade()
            return
        }
        if (skipHidden(d, Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)) return
        prefetchNext(d); continueIfLast(d)
        publish()
    }

    /** During and after the mix: gains, EQ, the lock, then the deck's speed and gain back to its own. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun mixing(run: MixRun): Boolean {
        val d = run.deck
        if (exo !== d) { endMix(); return false }
        var plan = run.plan
        val a = run.a
        if (run.state == MixState.MIXING && a != null) {
            if (d.playWhenReady && MixPreparation.preserveOutgoing(d.isPlaying, a.isPlaying)) {
                if (!run.bufferedHold) com.music.spotui.automix.AutoMix.journal("incoming deck buffering: keeping the outgoing song")
                run.bufferedHold = true
                a.volume = (a.volume + 0.04f).coerceAtMost(1f); d.volume = 0f
                run.eqA?.neutral()
                segueStages[a]?.release()
                return true
            }
            if (run.bufferedHold && d.isPlaying) {
                run.bufferedHold = false
                val left = (a.duration.takeIf { it > 0 } ?: a.currentPosition) - a.currentPosition
                if (left > 500 && a.isPlaying) {
                    // Re-enter gently from the audio actually heard; do not chase an obsolete grid after a stall.
                    segueStages[a]?.disarm(); segueStages[d]?.disarm()
                    plan = app.myspoti.automix.MixPlan(app.myspoti.automix.MixPlan.Style.FADE, a.currentPosition / 1000.0,
                        d.currentPosition / 1000.0, minOf(4.0, left / 1000.0), 1.0, 0, 0.5, 0.1, run.plan.matchB, 0.0, "fade: incoming buffer recovered")
                    run.plan = plan; run.lastSpeed = 0f
                    run.recoveryGainA = a.volume; run.recoveryStartedAt = android.os.SystemClock.uptimeMillis()
                    d.playbackParameters = androidx.media3.common.PlaybackParameters(rate())
                    com.music.spotui.automix.AutoMix.journal("incoming deck recovered: gentle fade")
                }
            }
            val x = run.progress()
            val tail = plan.segue?.let { app.myspoti.automix.segue.SegueDeck.tailUs(it) / (plan.length * 1e6) } ?: 0.0
            if (x >= 1.0 + tail || a.playbackState == Player.STATE_ENDED || a.playbackState == Player.STATE_IDLE) {
                // A is gone.
                com.music.spotui.automix.AutoMix.journal(String.format("mix done, largest gap %.0f ms", run.worstMs))
                handler.removeCallbacks(tick)
                outgoing?.let { it.stop(); it.release() }
                outgoing = null
                SongPlayer.onLocalFade(false)
                run.eqA?.release(); run.eqA = null; run.a = null
                // Its lanes end neutral: the song plays on as it came.
                segueStages[d]?.disarm()
                run.state = MixState.RESTORING
            } else if (plan.segue != null) {
                // The lanes play in the audio chain; the players stay at full volume and hold the beat.
                a.volume = 1f; d.volume = 1f
                if (a.isPlaying) lock(run, a, preroll = false, quiet = run.segueGainB(x) < 0.35 || plan.style == app.myspoti.automix.MixPlan.Style.CUT)
                return d.playWhenReady
            } else {
                val lv = plan.levels(x)
                val recovery = if (run.recoveryStartedAt == 0L) 1f else ((android.os.SystemClock.uptimeMillis() - run.recoveryStartedAt) / 400f).coerceIn(0f, 1f)
                a.volume = lv.gainA.toFloat() * (run.recoveryGainA + (1f - run.recoveryGainA) * recovery)
                d.volume = lv.gainB.toFloat()
                if (com.music.spotui.automix.AutoMix.djEq) { run.eqA?.set(lv.lowA, lv.highA); run.eq?.set(lv.lowB, lv.highB) }
                // B low in the mix, or a cut (B whole at once, A out within two beats): corrected fast.
                if (a.isPlaying) lock(run, a, preroll = false, quiet = lv.gainB < 0.35 || plan.style == app.myspoti.automix.MixPlan.Style.CUT)
                // Paused: the ticks start again with the play (onIsPlayingChanged).
                return d.playWhenReady
            }
        }
        // Restoring: the song's own speed and full gain.
        val tB = d.currentPosition / 1000.0
        run.eq?.set(0.0, 0.0)
        d.volume = plan.gainAfter(tB).toFloat()
        val speed = (plan.speedAfter(tB) * rate()).toFloat()
        if (kotlin.math.abs(speed - run.lastSpeed) > 0.0005f) { d.playbackParameters = mixParameters(run.plan, speed); run.lastSpeed = speed }
        if (plan.speedAfter(tB) == 1.0 && plan.gainAfter(tB) >= 0.999) {
            mix = null
            d.volume = 1f
            tune(d)
            com.music.spotui.automix.AutoMix.journal("back to the song's own speed")
            return d.isPlaying
        }
        return true
    }

    /** A pause before the mix: the run-up starts again when the song plays on. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun mixPaused() {
        val run = mix ?: return
        if (run.state == MixState.PREROLL) {
            run.deck.pause(); run.deck.seekTo(run.startMs); run.state = MixState.READY
        }
        if (run.state < MixState.MIXING && run.go) {
            run.go = false; run.deck.volume = 0f
            run.a?.let { segueStages[it]?.release() }
        }
    }

    /** The user moved in the song before the mix: the deck goes (prepared again if the end is still ahead). */
    private fun mixMoved() {
        planned = null; preparationFailures = 0; retryDeckAt = 0; noMixFor = null; segueWork = null
        val run = mix ?: return
        if (run.state < MixState.MIXING) cancelMix("seek", again = true)
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun cancelMix(why: String, again: Boolean = false) {
        val run = mix ?: return
        if (run.state >= MixState.MIXING) return
        mix = null
        planned = null
        if (!again) { preparationFailures++; retryDeckAt = android.os.SystemClock.uptimeMillis() + 500 }
        // Retry a future cue; after two failures a plain fade is prepared instead. Three attempts at most.
        if (run.go) run.a?.let { segueStages[it]?.release() }
        run.eq?.release()
        run.deck.release()
        com.music.spotui.automix.AutoMix.journal("deck dropped: $why")
    }

    /** A user action (skip, seek, stop) during or after the mix: the deck plays on as the song, at its own speed. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun endMix() {
        val run = mix ?: return
        // Before the mix the pair stays open: a seek comes through here first (seekTo → endFade), and
        // marking it dropped (as a failed deck is) left the song to end on a plain fade, no mix and no
        // animation (log 04/11 18:31: two seeks in "Nuit et jour", "deck dropped: stopped", then
        // "crossfade: 2.991s out"). Prepared again from the new place if the end is still ahead.
        if (run.state < MixState.MIXING) return cancelMix("stopped", again = true)
        mix = null
        run.eqA?.release()
        run.eq?.neutral()
        segueStages[run.deck]?.release()
        if (run.plan.segue != null) run.deck.volume = 1f
        if (exo === run.deck) tune(run.deck)
        com.music.spotui.automix.AutoMix.journal("mix ended early")
    }

    /** AutoMix turned on or off in the settings. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun autoMixChanged(on: Boolean) {
        val p = exo ?: return
        if (on && deckEq == null && com.music.spotui.automix.AutoMix.djEq) deckEq = com.music.spotui.automix.DeckEq.attach(p.audioSessionId)
        if (!on) { cancelMix("AutoMix off"); planned = null; updateCue() }
        if (p.isPlaying) { handler.removeCallbacks(tick); handler.post(tick) }
    }

    /** A planner setting changed (length, tempo range): the next mix is planned again unless it already started. */
    fun autoMixSettingsChanged() {
        if (mix?.state?.let { it < MixState.MIXING } == true) cancelMix("settings changed", again = true)
        if (mix == null) {
            planned = null; asking = null; preparationFailures = 0; retryDeckAt = 0; noMixFor = null
            updateCue()
            if (exo?.isPlaying == true) { handler.removeCallbacks(tick); handler.post(tick) }
        }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun autoMixEqChanged() {
        if (!com.music.spotui.automix.AutoMix.djEq) {
            deckEq?.neutral(); mix?.eqA?.neutral(); mix?.eq?.neutral()
        } else {
            exo?.let { if (deckEq == null) deckEq = com.music.spotui.automix.DeckEq.attach(it.audioSessionId) }
            mix?.let { run ->
                if (run.deck === exo) run.eq = deckEq
                else if (run.eq == null) run.eq = com.music.spotui.automix.DeckEq.attach(run.deck.audioSessionId)
                if (run.a !== exo && run.eqA == null) run.a?.let { run.eqA = com.music.spotui.automix.DeckEq.attach(it.audioSessionId) }
            }
        }
    }

    /** For the command line: where the mix stands. */
    fun autoMixState(): String {
        val run = mix
        val p = exo
        return "AutoMix ${if (com.music.spotui.automix.AutoMix.on) "on" else "off"}, " +
            (if (run == null) "no deck" else "deck ${run.state} ${run.plan.style}, progress ${"%.2f".format(run.progress())}") +
            (planned?.let { ", plan ${it.plan}" } ?: "") + (p?.let { ", at ${it.currentPosition} ms of ${it.duration}" } ?: "")
    }

    // ── AutoMix on the screens ──
    // The players mark where the mix sits on the seek bar from the moment it is planned, and pulse
    // with the music around it: on each beat the analysis found, as strong as the bar is loud and
    // heavy in bass (a downbeat more), weighed by what each song's gain lets through of it.

    /**
     * A planned or running mix as the screens show it. Times in ms: the mix on the song going out
     * ([exitMs] to [endMs]) and on the one coming in ([entryMs] to [resumeMs]).
     */
    @androidx.compose.runtime.Immutable
    data class MixCue(
        val exitMs: Long,
        val endMs: Long,
        val entryMs: Long,
        val resumeMs: Long,
        val style: app.myspoti.automix.MixPlan.Style,
        /** The mix is heard (the deck took over); before it, only planned or being prepared. */
        val mixing: Boolean,
        /** A mix for Next rather than at the song's end. */
        val skip: Boolean,
    )

    private val cueState = mutableStateOf<MixCue?>(null)
    /** The mix ahead of the song playing, or running; null with none (AutoMix off, Spotify songs, no next song). */
    val mixCue: androidx.compose.runtime.State<MixCue?> get() = cueState
    /** Both songs' analyses for the pulse, kept with the cue (looked up when the pair changes only). */
    private var cueSongs: Pair<app.myspoti.automix.TrackAnalysis?, app.myspoti.automix.TrackAnalysis?> = null to null
    private var cuePair = ""

    private fun updateCue() {
        val p = exo
        val run = mix?.takeIf { it.state <= MixState.MIXING }
        val plan: app.myspoti.automix.MixPlan?
        val from: Int; val to: Int
        if (p == null || !active.value || !com.music.spotui.automix.AutoMix.on && run == null) { cueState.value = null; return }
        if (run != null) {
            plan = run.plan; to = run.toIndex
            from = if (run.state == MixState.MIXING) (to - 1).coerceAtLeast(0) else p.currentMediaItemIndex
        } else {
            val pl = planned?.takeIf { it.fromIndex == p.currentMediaItemIndex && p.nextMediaItemIndex != C.INDEX_UNSET && it.toId == p.getMediaItemAt(p.nextMediaItemIndex).mediaId }
            plan = pl?.plan; from = p.currentMediaItemIndex; to = p.nextMediaItemIndex
        }
        if (plan == null) { cueState.value = null; return }
        val a = tracks.getOrNull(from); val b = tracks.getOrNull(to)
        val pair = "${a?.uri}|${b?.uri}"
        if (pair != cuePair) {
            cuePair = pair
            cueSongs = a?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) } to b?.let { com.music.spotui.automix.AutoMix.analysis(it.uri) }
        }
        val cue = MixCue(
            (plan.exitA * 1000).toLong(), (plan.endA * 1000).toLong(), (plan.entryB * 1000).toLong(), (plan.resumeB * 1000).toLong(),
            plan.style, run?.state == MixState.MIXING, run?.skip == true,
        )
        if (cueState.value != cue) cueState.value = cue
    }

    /**
     * The mix's pulse now, 0 (still) to 1 (a loud downbeat): read every frame by the players while
     * a [mixCue] shows. It grows in over the 8 s before the mix and follows both songs during it.
     */
    fun mixPulse(): Float {
        val cue = cueState.value ?: return 0f
        val p = exo ?: return 0f
        val (ra, rb) = cueSongs
        if (!cue.mixing) {
            val t = p.currentPosition
            val ahead = ((t - (cue.exitMs - PULSE_LEAD_MS)) / PULSE_LEAD_MS.toFloat()).coerceIn(0f, 1f)
            if (ahead <= 0f) return 0f
            return ahead * ahead * beatPulse(ra, t / 1000.0)
        }
        val run = mix ?: return 0f
        val lv = run.plan.levels(run.progress())
        val pa = run.a?.let { beatPulse(ra, it.currentPosition / 1000.0) } ?: 0f
        val pb = beatPulse(rb, p.currentPosition / 1000.0)
        return (lv.gainA.toFloat() * pa + lv.gainB.toFloat() * pb).coerceIn(0f, 1f)
    }

    private const val PULSE_LEAD_MS = 8_000L
    private val pulseNorms = java.util.WeakHashMap<app.myspoti.automix.TrackAnalysis, FloatArray>()

    /** One song's beat at its time [t] (s): a 25-ms attack, then a decay over a third of the beat. */
    private fun beatPulse(an: app.myspoti.automix.TrackAnalysis?, t: Double): Float {
        // Not analysed (a fade on the lengths): a slow breath, at the pace of a slow song.
        if (an == null || an.beats.isEmpty()) return 0.35f + 0.25f * kotlin.math.sin(t * Math.PI * 2 / 1.6).toFloat()
        val beats = an.beats
        var lo = 0; var hi = beats.size - 1; var i = -1
        while (lo <= hi) { val m = (lo + hi) ushr 1; if (beats[m] <= t) { i = m; lo = m + 1 } else hi = m - 1 }
        if (i < 0) return 0f
        val period = if (i + 1 < beats.size) beats[i + 1] - beats[i] else 60.0 / an.bpm.coerceAtLeast(40.0)
        val dt = t - beats[i]
        if (dt > period * 1.5) return 0f
        val env = if (dt < 0.025) dt / 0.025 else kotlin.math.exp(-(dt - 0.025) / (period / 3))
        val bar = an.barAt(beats[i])
        if (bar < 0) return (0.5 * env).toFloat()
        // The bar's level and bass between the song's quiet and loud bars (10th and 95th percentiles).
        val n = pulseNorms.getOrPut(an) {
            fun range(v: FloatArray): Pair<Float, Float> = v.sorted().let { s -> if (s.isEmpty()) 0f to 1f else s[s.size / 10] to s[(s.size * 95 / 100).coerceAtMost(s.size - 1)] }
            val (l0, l1) = range(an.barDb); val (b0, b1) = range(an.barLowDb)
            floatArrayOf(l0, l1, b0, b1)
        }
        fun norm(v: Float, a: Float, b: Float) = if (b - a < 0.5f) 0.6f else ((v - a) / (b - a)).coerceIn(0f, 1f)
        val loud = 0.5f * norm(an.barDb[bar], n[0], n[1]) + 0.5f * norm(an.barLowDb[bar], n[2], n[3])
        val down = kotlin.math.abs(an.barStarts[bar] - beats[i]) < period / 4
        return ((0.3f + 0.7f * loud) * (if (down) 1f else 0.7f) * env).toFloat()
    }

    // ── Crossfade (real overlap: every song of this player is a local-player one) ──
    // Near the end of a song, a second player takes over its last seconds (fading out) while the
    // main player moves on to the next item at once (fading in). The main player thus sees an
    // ordinary track change: session, notification, queue and play counting are untouched.
    private var outgoing: ExoPlayer? = null
    private var preparingFadePlayer: ExoPlayer? = null
    private var fadeTimeoutRunnable: Runnable? = null
    private var fadeMs = 0L
    private var startingFade = false
    private var preparingFade = false
    /** The item index whose end must not fade (the user sought into its tail, or the fade failed). */
    private var noFadeFor = -1
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    // ── Cross-engine handoff fades (Spotify <-> YTM/LocalPlayer in Hub mixed queues) ──
    private var handoffOutPlayer: ExoPlayer? = null
    private var handoffOutRunnable: Runnable? = null
    private var handoffInStartAt = 0L
    private var handoffInMs = 0L
    private var externalFadeActive = false
    private var externalFadeStartPos = 0L
    private var externalFadeMs = 0L

    private fun cancelHandoffFadeOut() {
        handoffOutRunnable?.let { handler.removeCallbacks(it) }
        handoffOutRunnable = null
        handoffOutPlayer?.let { runCatching { it.stop(); it.release() } }
        handoffOutPlayer = null
    }

    private fun detachForFadeOut(durationMs: Long) {
        cancelHandoffFadeOut()
        val old = exo ?: return
        mainListener?.let(old::removeListener)
        mainListener = null
        deckEq?.release()
        deckEq = null
        exo = null
        old.setAudioAttributes(audioAttributes, false)
        old.setHandleAudioBecomingNoisy(false)
        handoffOutPlayer = old
        val startVol = old.volume.coerceIn(0f, 1f)
        val startedAt = android.os.SystemClock.uptimeMillis()
        val r = object : Runnable {
            override fun run() {
                if (handoffOutPlayer !== old) return
                val t = ((android.os.SystemClock.uptimeMillis() - startedAt).toFloat() / durationMs).coerceIn(0f, 1f)
                old.volume = startVol * CrossfadeRamp.outgoingGain(t)
                if (t >= 1f) {
                    cancelHandoffFadeOut()
                } else {
                    handler.postDelayed(this, 25L)
                }
            }
        }
        handoffOutRunnable = r
        handler.post(r)
    }

    private fun startHandoffFadeIn(p: ExoPlayer, durationMs: Long) {
        p.volume = 0f
        handoffInStartAt = 0L
        handoffInMs = durationMs
        handler.removeCallbacks(tick)
        handler.postDelayed(tick, 20L)
    }

    private val bufferedClock = BufferedClock()
    private const val PROGRESS_TICK_MS = 1_000L

    private fun markLeavingReported(track: LocalTrack) {
        lastLeavingReportedTrack = track
        lastLeavingReportedAtMs = android.os.SystemClock.elapsedRealtime()
    }

    private fun wasLeavingRecentlyReported(track: LocalTrack): Boolean =
        lastLeavingReportedTrack === track &&
            (android.os.SystemClock.elapsedRealtime() - lastLeavingReportedAtMs) < 2_000L

    /** Lightweight background-safe progress & buffer ticker (~1s while playing, decoupled from UI/video). */
    private val progressTicker: Runnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val p = exo ?: return
            if (!active.value) return
            reportActualProgress(p)
            val nowMs = android.os.SystemClock.elapsedRealtime()
            val bufMs = (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
            val watchClock = p.isPlaying && !explicitPause && !clipStartHeld && !CastPlayback.active &&
                mix == null && current()?.uri?.scheme == YtmAudioResolver.SCHEME
            if (!watchClock) bufferedClock.resetSample()
            if (watchClock && bufferedClock.shouldRecover(currentTransitionId, p.currentPosition, bufMs, nowMs)) {
                log("audio_clock_stuck transitionId=$currentTransitionId posMs=${p.currentPosition} bufferedMs=$bufMs recovery=prepare_same_item")
                // Media3 stop() retains the timeline and position. Do not seek, change the queue,
                // or force play: the current playWhenReady and focus policy remain authoritative.
                p.stop()
                if (exo === p && active.value && !explicitPause && !CastPlayback.active &&
                    p.mediaItemCount > 0 && p.playbackState == Player.STATE_IDLE) p.prepare()
                return
            }
            stall.sample(nowMs, bufMs, p.isPlaying && p.isLoading && bufMs < rebufferPolicy.prefetchResumeBufferMs)
            rebufferPolicy.onBufferSample(nowMs, bufMs, isPlaying = p.isPlaying)
            val policyAllowsPrefetch = rebufferPolicy.shouldAllowPrefetch(bufMs, com.music.spotui.data.DataSaver.active, p.isPlaying, nowMs)
            syncAudioStarving(rebufferPolicy.isPrefetchThrottled())
            val allowPrefetch = !isClipLoadingForPrefetch() && policyAllowsPrefetch
            if (!allowPrefetch) {
                if (ahead?.isActive == true) {
                    ahead?.cancel()
                    ahead = null
                    prefetchedNextUri = null
                }
            } else {
                val nextIdx = p.nextMediaItemIndex
                val nextUri = if (nextIdx != C.INDEX_UNSET) p.getMediaItemAt(nextIdx).localConfiguration?.uri else null
                if (nextUri != null && nextUri.scheme == YtmAudioResolver.SCHEME && ahead?.isActive != true && prefetchedNextUri != nextUri) {
                    prefetchNext(p)
                }
            }
            if (p.isPlaying) {
                handler.postDelayed(this, PROGRESS_TICK_MS)
            }
        }
    }

    private fun reportActualProgress(p: ExoPlayer) {
        if (!active.value) return
        val cur = current() ?: return
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L } ?: cur.durationMs
        val actuallyPlaying = p.isPlaying
        val isBuffering = p.playbackState == Player.STATE_BUFFERING
        val suppressed = p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE || clipStartHeld
        lastObservedTrack = cur
        lastObservedPosMs = pos
        lastObservedDurMs = dur
        lastObservedActuallyPlaying = actuallyPlaying
        SongPlayer.reportLocalProgress(
            t = cur,
            actuallyPlaying = actuallyPlaying,
            isBuffering = isBuffering,
            audioSuppressed = suppressed,
            positionMs = pos,
            durationMs = dur,
        )
    }

    private val tick: Runnable = object : Runnable {
        override fun run() {
            handler.removeCallbacks(this)
            val p = exo ?: return
            if (handoffInMs > 0L && outgoing == null && mix == null) {
                if (!p.isPlaying) {
                    if (p.playWhenReady) handler.postDelayed(this, 25L)
                    return
                }
                if (handoffInStartAt == 0L) handoffInStartAt = android.os.SystemClock.uptimeMillis()
                val t = ((android.os.SystemClock.uptimeMillis() - handoffInStartAt).toFloat() / handoffInMs).coerceIn(0f, 1f)
                p.volume = CrossfadeRamp.incomingGain(t)
                if (t >= 1f) {
                    p.volume = 1f
                    handoffInMs = 0L
                    handoffInStartAt = 0L
                } else {
                    handler.postDelayed(this, 25L)
                    return
                }
            }
            if (outgoing != null && mix == null) {
                val t = CrossfadeRamp.progress(p.currentPosition, fadeMs)
                p.volume = CrossfadeRamp.incomingGain(t)
                outgoing?.volume = CrossfadeRamp.outgoingGain(t)
                if (t >= 1f) endFade() else handler.postDelayed(this, 40)
                return
            }
            if (mix != null || (com.music.spotui.automix.AutoMix.on && !CastPlayback.active)) {
                if (mixTick(p)) handler.postDelayed(this, mixTickDelay(p))
                return
            }
            if (!p.isPlaying) return
            if (externalFadeActive) {
                val t = ((p.currentPosition - externalFadeStartPos).toFloat() / externalFadeMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
                p.volume = CrossfadeRamp.outgoingGain(t)
                val remaining = (p.duration - p.currentPosition).coerceAtLeast(0L)
                if (t >= 1f || remaining <= 500L) {
                    externalFadeActive = false
                    if (atEnd(p)) return
                } else {
                    handler.postDelayed(this, 40)
                    return
                }
            }
            val dur = p.duration.takeIf { it > 0 } ?: 0L
            if (!preparingFade && p.currentMediaItemIndex != noFadeFor && canFade(p) &&
                CrossfadeRamp.shouldStart(CrossfadePref.seconds, dur, p.currentPosition)) beginFade(p)
            else if (p.nextMediaItemIndex == C.INDEX_UNSET && !LocalRepeat.loopsSong(repeat, p.mediaItemCount) &&
                !CastPlayback.active && p.playWhenReady && com.music.spotui.ai.AiDjSessionManager.hasNextSpotifyTrack()
            ) {
                val fadeSec = EngineTransitionPolicy.effectiveFadeSeconds(com.music.spotui.automix.AutoMix.on, CrossfadePref.seconds)
                if (fadeSec > 0 && CrossfadeRamp.shouldStart(fadeSec, dur, p.currentPosition)) {
                    externalFadeActive = true
                    externalFadeStartPos = p.currentPosition
                    externalFadeMs = (dur - p.currentPosition).coerceAtLeast(500L)
                    handler.postDelayed(this, 40)
                    return
                }
            }
            handler.postDelayed(this, 200)
        }
    }

    private fun canFade(p: ExoPlayer): Boolean =
        CrossfadePref.seconds > 0 && !LocalRepeat.loopsSong(repeat, p.mediaItemCount) && p.nextMediaItemIndex != C.INDEX_UNSET &&
            p.currentMediaItem != null && p.playWhenReady && !CastPlayback.active

    /** How long a crossfade's copy of the song may take to be ready, on Wi-Fi and on a metered network. */
    private const val FADE_READY_MS = 1_500L
    private const val FADE_READY_METERED_MS = 4_000L

    private fun beginFade(p: ExoPlayer) {
        val item = p.currentMediaItem ?: return
        val index = p.currentMediaItemIndex
        val remaining = (p.duration - p.currentPosition).coerceAtLeast(0)
        val fade = minOf(CrossfadeRamp.fadeMs(CrossfadePref.seconds, p.duration), remaining)
        if (fade < 500) return
        preparingFade = true
        val out = build(false)
        preparingFadePlayer = out
        out.volume = 1f
        // The copy starts a little ahead of the main player: it is heard once it is ready.
        out.setMediaItem(item, p.currentPosition + 300)
        out.addListener(object : Player.Listener {
            private var aligned = false
            override fun onPlaybackStateChanged(state: Int) {
                if (state != Player.STATE_READY || exo == null) return
                val main = exo ?: return
                // Ready later than its lead (an extension's stream opened at an offset can take a
                // second): started there, the copy would play again what was just heard. Moved
                // once to where the main player is, inside what it has loaded, then started.
                if (!aligned && main.currentMediaItemIndex == index && main.currentPosition + 50 > out.currentPosition) {
                    aligned = true
                    out.seekTo(main.currentPosition + 100)
                    return
                }
                out.removeListener(this)
                fadeTimeoutRunnable?.let { handler.removeCallbacks(it) }
                fadeTimeoutRunnable = null
                preparingFade = false
                if (preparingFadePlayer === out) preparingFadePlayer = null
                if (!active.value || main.currentMediaItemIndex != index || !main.playWhenReady || !canFade(main)) return out.release()
                // What is left of the song now, not when the copy was asked for: a longer fade would
                // run past the copy's end, the next song not yet at full volume.
                val length = minOf(fade, (main.duration - main.currentPosition).coerceAtLeast(0))
                if (length < 500) { noFadeFor = index; return out.release() }
                outgoing = out; fadeMs = length
                out.play()
                startingFade = true
                main.volume = 0f
                main.seekToNextMediaItem()
                startingFade = false
                // After the switch, synchronously: the screens' state still shows the song fading out.
                SongPlayer.onLocalFade(true)
                log("crossfade $length ms")
                tick.run()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                // Could not start the copy: this song ends as usual.
                fadeTimeoutRunnable?.let { handler.removeCallbacks(it) }
                fadeTimeoutRunnable = null
                preparingFade = false; noFadeFor = index
                if (preparingFadePlayer === out) preparingFadePlayer = null
                out.release()
            }
        })
        out.prepare()
        // Not ready in time: no fade for this song. The copy is a second connection to the song's
        // stream, seeked: on mobile data it can take longer than 1.5 s, and the fade was then never
        // heard there ("crossfade only works on Wi-Fi", B12). Longer on a metered network (the fade
        // starts later and is shorter, see its length above), and said in the log.
        val ready = if (com.music.spotui.data.DataSaver.metered) FADE_READY_METERED_MS else FADE_READY_MS
        val timeout = Runnable {
            fadeTimeoutRunnable = null
            if (preparingFade && preparingFadePlayer === out && outgoing == null) {
                log("crossfade: the song's second stream not ready in $ready ms, no fade")
                preparingFade = false; noFadeFor = index; preparingFadePlayer = null; out.release()
            }
        }
        fadeTimeoutRunnable = timeout
        handler.postDelayed(timeout, ready)
    }

    /** Ends a fade (done, or interrupted by a skip/seek/stop): the copy goes, the main player is at full volume. */
    private fun endFade() {
        handler.removeCallbacks(tick)
        fadeTimeoutRunnable?.let { handler.removeCallbacks(it) }
        fadeTimeoutRunnable = null
        preparingFade = false
        handoffInMs = 0L
        handoffInStartAt = 0L
        externalFadeActive = false
        preparingFadePlayer?.let { it.stop(); it.release() }
        preparingFadePlayer = null
        outgoing?.let { it.stop(); it.release() }
        if (outgoing != null) SongPlayer.onLocalFade(false)
        outgoing = null
        endMix()
        exo?.let { it.volume = 1f; if (it.isPlaying) handler.postDelayed(tick, 200) }
    }

    /**
     * How far the fade is, 0 (the song going out alone) to 1 (the next one alone); 1 with no fade.
     * Follows the incoming song's own position, as the volumes do: a stall holds it.
     */
    fun fadeProgress(): Float {
        val p = exo ?: return 1f
        mix?.takeIf { it.state == MixState.MIXING }?.let { m -> return m.progress().toFloat().coerceIn(0f, 1f) }
        return if (outgoing == null) 1f else CrossfadeRamp.progress(p.currentPosition, fadeMs)
    }
    /** Where the song fading out is (0 with no fade). */
    fun fadeOutPosition(): Long = outgoing?.currentPosition ?: 0L

    /** A player stopped by an error (idle) is prepared again first: a play alone does nothing there. */
    private fun failedNativeItem(p: ExoPlayer, mediaKey: String): YtmPlaybackFailure? {
        if (!active.value || CastPlayback.active) return null
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: return null
        if (uri.scheme != YtmAudioResolver.SCHEME) return null
        return _ytmPlaybackFailure.value?.takeIf {
            it.canRetry(mediaKey, YtmAudioResolver.videoIdFromUri(uri), p.playbackState == Player.STATE_IDLE)
        }
    }

    fun resume(by: String = "user") {
        explicitPause = false
        com.music.spotui.video.MusicVideoController.onPlayIntentChanged(true)
        OfflineSwitchController.ownership.setPlayIntent(playIntent = true, explicitPause = false)
        OfflineSwitchController.ownership.advanceCommandGen()
        if (CastPlayback.active) return CastPlayback.play()
        if (OfflineSwitchController.onUserResume()) return
        val p = exo ?: return
        if (p.playbackState == Player.STATE_IDLE && p.mediaItemCount > 0) {
            log("resume ($by) after an error: preparing again")
            val retryKey = _ytmPlaybackFailure.value?.let { "ytm:${it.videoId}" }
            if (retryKey != null && failedNativeItem(p, retryKey) != null) {
                _ytmPlaybackFailure.value = null
                traceAudio(p, "audio_retry")
                com.music.spotui.video.MusicVideoController.onYtmAudioRetry(retryKey)
            }
            p.prepare()
        } else ytmVideoIdOf(current())?.let { id ->
            com.music.spotui.video.MusicVideoController.onYtmAudioRetry("ytm:$id")
        }
        if (!clipStartHeld) p.play()
    }
    /** The sleep timer's fade: the player's volume (a crossfade owns it while it runs, the fade then goes on after it). */
    fun setGain(gain: Float) {
        handoffInMs = 0L
        handoffInStartAt = 0L
        if (outgoing == null && mix == null) exo?.volume = gain
    }
    fun pause(by: String = "user") {
        explicitPause = true
        OfflineSwitchController.ownership.setPlayIntent(playIntent = false, explicitPause = true)
        OfflineSwitchController.ownership.advanceCommandGen()
        clipStartHeld = false
        // Keep activeUnifiedClip and its video surface attached across pause/resume so ExoPlayer
        // resumes seamlessly without losing first-frame callbacks or hitting clip_timeout_first_frame.
        com.music.spotui.video.MusicVideoController.onPlayIntentChanged(false)
        OfflineSwitchController.onUserPaused()
        handler.removeCallbacks(progressTicker)
        exo?.let(::reportActualProgress)
        if (CastPlayback.active) CastPlayback.pause() else exo?.pause()
    }
    /** Reuse the initial clip barrier for explicit queue changes. Never hold an in-song seek. */
    private fun playQueuePosition(p: ExoPlayer, index: Int, at: Long, prepare: Boolean, play: Boolean) {
        val video = com.music.spotui.video.MusicVideoController
        val target = tracks.getOrNull(index)
        val videoId = ytmVideoIdOf(target)
        val key = videoId?.let { "ytm:$it" }.orEmpty()
        val waitForFrame = play && !explicitPause && !CastPlayback.active && target != null &&
            index != p.currentMediaItemIndex && target.uri.scheme == YtmAudioResolver.SCHEME &&
            videoId != ytmVideoIdOf(current()) && video.shouldHoldLocalStartForClip(key)
        if (clipStartHeld) {
            clipStartHeld = false
            video.onPlayIntentChanged(false)
        }
        if (waitForFrame) p.pause()
        p.seekTo(index, at)
        if (prepare) p.prepare()
        if (waitForFrame && p.currentMediaItemIndex == index && !explicitPause) {
            clipStartHeld = true
            video.onPlayIntentChanged(true)
            video.registerAudioHold(key)
            video.prepare(key, target.title, target.artist, target.durationMs)
            // A fully cached item can already be ready by the time the hold is registered.
            if (clipStartHeld && p.playbackState == Player.STATE_READY) video.onLocalAudioReady(key)
        } else if (play && !explicitPause) {
            video.onPlayIntentChanged(true)
            p.play()
        }
    }

    fun next(by: String = "user") {
        com.music.spotui.ai.PlaybackTelemetry.onUserSkip()
        OfflineSwitchController.ownership.advanceCommandGen()
        OfflineSwitchController.onUserTransportChange("local-next:$by")
        if (com.music.spotui.ai.AiDjSessionManager.isActiveSession()) {
            endFade()
            cancelOnce("next")
            com.music.spotui.ai.AiDjSessionManager.playNext()
            return
        }
        // In the first half of a crossfade the main player is on the next song already, while the
        // screens (and the ear) are still on the one going out: a skip there went two songs on.
        // It lands on the song coming in, at full volume.
        if (outgoing != null && fadeProgress() < 0.5f) {
            com.music.spotui.extensions.Extensions.skipAsked("forward")
            log("skip during the crossfade: the song coming in plays")
            return endFade()
        }
        val curId = playbackKeyOf(current())
        val nextId = neighbourKeys().second
        if (OfflineSwitchController.onLocalNext(curId, nextId)) {
            endFade()
            cancelOnce("next")
            com.music.spotui.extensions.Extensions.skipAsked("forward")
            return
        }
        if (mixOnSkip()) {
            cancelOnce("next")
            com.music.spotui.extensions.Extensions.skipAsked("forward")
            return
        }
        endFade()
        cancelOnce("next")
        exo?.let {
            val isIdle = it.playbackState == Player.STATE_IDLE
            val plan = PlaybackOwnershipGuard.planTransportCommand(
                isIdle = isIdle,
                mediaItemCount = it.mediaItemCount,
                currentIndex = it.currentMediaItemIndex,
                isNext = true,
                repeatMode = repeat,
                playIntent = (it.playWhenReady || clipStartHeld) && !explicitPause,
                explicitPause = explicitPause,
                currentPositionMs = position(),
            )
            app.myspoti.host.android.Logbook.event(
                category = "ownership",
                stage = "decision",
                transitionId = currentTransitionId,
                itemIndex = plan.targetIndex,
                catalog = if (ytmVideoIdOf(current()) != null) "ytm" else "local",
                engine = "local",
                commandSource = by,
                decision = if (plan.accepted) "accepted" else "rejected",
                reason = plan.reason,
                metrics = mapOf("idle" to isIdle.toString(), "prepare" to plan.shouldPrepare.toString(), "play" to plan.shouldPlay.toString()),
            )
            if (plan.accepted) {
                ytmVideoIdOf(current())?.let(YtmAudioResolver::nextGeneration)
                com.music.spotui.extensions.Extensions.skipAsked("forward")
                playQueuePosition(it, plan.targetIndex, plan.targetPositionMs, plan.shouldPrepare, plan.shouldPlay)
            } else if (atEnd(it)) {
                com.music.spotui.extensions.Extensions.skipAsked("forward")
            }
        }
    }
    fun previous(by: String = "user") {
        endFade()
        cancelOnce("previous")
        OfflineSwitchController.ownership.advanceCommandGen()
        exo?.let {
            val pos = position()
            val action = decidePreviousAction(pos)
            log("transitionId=$currentTransitionId route=${routeLabelFor(current()?.uri)} engine=local previous by=$by posMs=$pos action=$action item=${it.currentMediaItemIndex + 1}/${it.mediaItemCount}")
            if (action == PreviousStepAction.RESTART_CURRENT) {
                com.music.spotui.ai.PlaybackTelemetry.onSeek(fromPositionMs = pos, toPositionMs = 0L)
                seekTo(0)
                if (it.playbackState == Player.STATE_IDLE && it.mediaItemCount > 0) {
                    it.prepare()
                    if (it.playWhenReady && !explicitPause) it.play()
                }
            } else if (com.music.spotui.ai.AiDjSessionManager.isActiveSession()) {
                OfflineSwitchController.onUserTransportChange("local-previous-aidj:$by")
                com.music.spotui.ai.AiDjSessionManager.playPrevious()
            } else {
                OfflineSwitchController.onUserTransportChange("local-previous:$by")
                val curId = playbackKeyOf(current())
                val prevId = neighbourKeys().first
                if (OfflineSwitchController.onLocalPrevious(curId, prevId)) {
                    com.music.spotui.extensions.Extensions.skipAsked("backward")
                    return
                }
                val isIdle = it.playbackState == Player.STATE_IDLE
                val plan = PlaybackOwnershipGuard.planTransportCommand(
                    isIdle = isIdle,
                    mediaItemCount = it.mediaItemCount,
                    currentIndex = it.currentMediaItemIndex,
                    isNext = false,
                    repeatMode = repeat,
                    playIntent = (it.playWhenReady || clipStartHeld) && !explicitPause,
                    explicitPause = explicitPause,
                    currentPositionMs = pos,
                )
                app.myspoti.host.android.Logbook.event(
                    category = "ownership",
                    stage = "decision",
                    transitionId = currentTransitionId,
                    itemIndex = plan.targetIndex,
                    catalog = if (ytmVideoIdOf(current()) != null) "ytm" else "local",
                    engine = "local",
                    commandSource = by,
                    decision = if (plan.accepted) "accepted" else "rejected",
                    reason = plan.reason,
                    metrics = mapOf("idle" to isIdle.toString(), "prepare" to plan.shouldPrepare.toString(), "play" to plan.shouldPlay.toString()),
                )
                if (plan.accepted) {
                    if (plan.targetIndex != it.currentMediaItemIndex) {
                        ytmVideoIdOf(current())?.let(YtmAudioResolver::nextGeneration)
                        com.music.spotui.extensions.Extensions.skipAsked("backward")
                    }
                    playQueuePosition(it, plan.targetIndex, plan.targetPositionMs, plan.shouldPrepare, plan.shouldPlay)
                }
            }
        }
    }
    /** Back to the song before the current one, wherever this one is (a previous asked on another device). */
    fun previousItem(by: String = "remote") {
        endFade()
        cancelOnce("previous")
        OfflineSwitchController.ownership.advanceCommandGen()
        exo?.let {
            val curId = playbackKeyOf(current())
            val prevId = neighbourKeys().first
            if (OfflineSwitchController.onLocalPrevious(curId, prevId)) {
                com.music.spotui.extensions.Extensions.skipAsked("backward")
                return
            }
            if (it.hasPreviousMediaItem()) {
                com.music.spotui.extensions.Extensions.skipAsked("backward")
                val isIdle = it.playbackState == Player.STATE_IDLE
                it.seekToPreviousMediaItem()
                if (isIdle) {
                    it.prepare()
                    if (it.playWhenReady && !explicitPause) it.play()
                }
            }
        }
    }

    /**
     * The songs before and after the current one in the playing order, with repeat: the ones a
     * horizontal swipe shows (their own covers and titles), never [SongPlayer.nowPlaying]'s Spotify
     * neighbours. Repeat one/once never wraps (the song repeats itself, the queue goes on otherwise).
     */
    fun neighbourTracks(): Pair<LocalTrack?, LocalTrack?> {
        val i = exo?.currentMediaItemIndex ?: return null to null
        return neighbourTracksAt(tracks, i, repeat)
    }

    /** The Spotify ids of the songs before and after the current one ("" when none or no id). */
    fun neighbourIds(): Pair<String, String> {
        val (prev, next) = neighbourTracks()
        return spotifyId(prev) to spotifyId(next)
    }

    private fun neighbourKeys(): Pair<String, String> {
        val (prev, next) = neighbourTracks()
        return playbackKeyOf(prev) to playbackKeyOf(next)
    }

    fun seekTo(ms: Long) {
        current()?.let { cur ->
            SongPlayer.reportLocalTrackLeaving(
                t = cur,
                finalPositionMs = position().coerceAtLeast(0L),
                durationMs = duration().takeIf { it > 0L } ?: cur.durationMs,
                wasActuallyPlaying = isPlaying(),
                isFinal = false,
            )
        }
        OfflineSwitchController.onUserSeek(ms)
        com.music.spotui.ai.PlaybackTelemetry.onSeek(fromPositionMs = position(), toPositionMs = ms)
        endFade()
        exo?.let { p ->
            ytmVideoIdOf(current())?.let(YtmAudioResolver::nextGeneration)
            resetDelivery()
            // A seek into the tail of a song is the user's choice: that song then ends as usual.
            if (CrossfadeRamp.shouldStart(CrossfadePref.seconds, duration(), ms)) noFadeFor = p.currentMediaItemIndex
            if (CastPlayback.active) { CastPlayback.seek(ms); p.seekTo(ms); return }
            val known = knownLength()
            // To the song's end: it ended, and plays again as its repeat says (never the next song then).
            if (LocalRepeat.seekEnds(ms, known) && playAgain(p, seekAt = ms)) return
            // Within the length the player knows: Spotify's (or an extension's) is not the audio's.
            val to = LocalRepeat.seekTarget(ms, known)
            if (to != ms) log("seek to $ms ms kept within the audio's $known ms")
            p.seekTo(to)
        }
    }
    /**
     * Shuffle reorders the songs after the current one (and off puts the list's order back),
     * so the queue shown is the order that really plays and can be edited like any list.
     */
    fun setShuffle(on: Boolean) {
        val p = exo ?: return
        if (on == (unshuffled != null) || tracks.isEmpty()) return
        val cur = p.currentMediaItemIndex.coerceIn(0, tracks.lastIndex)
        if (on) {
            unshuffled = tracks.filterNot(isQueued)
            arrange(LocalQueueOrder.shuffled(tracks.toList(), cur, isQueued) { it.shuffled() })
        } else {
            val before = unshuffled.orEmpty()
            unshuffled = null
            arrange(LocalQueueOrder.unshuffled(tracks.toList(), cur, before, isQueued))
        }
    }

    val shuffled get() = unshuffled != null

    /** The songs after the current one, in play order, with their index in the list. */
    fun upcoming(): List<Pair<Int, LocalTrack>> {
        val i = exo?.currentMediaItemIndex ?: return emptyList()
        return (i + 1 until tracks.size).map { it to tracks[it] }
    }

    /** How many of [upcoming] the user queued (they come first). */
    fun queuedCount(): Int = exo?.let { LocalQueueOrder.queuedAfter(tracks, it.currentMediaItemIndex, isQueued) } ?: 0

    /** The Spotify uris of the queued songs after the current one, in order (a device file has none: left out). */
    fun queuedUris(): List<String> {
        val i = exo?.currentMediaItemIndex ?: return emptyList()
        val from = (i + 1).coerceAtMost(tracks.size)
        return tracks.subList(from, (from + queuedCount()).coerceAtMost(tracks.size)).map(::spotifyId).filter { it.isNotBlank() }.map { "spotify:track:$it" }
    }

    /** The current song is one the user queued ("Playing from the queue"). */
    fun fromQueue(): Boolean = playingQueued?.let { it === current() } == true

    /** A tap on the song at [index] of the queue: it plays at once; the songs queued before it stay queued. */
    fun skipTo(index: Int) {
        val p = exo ?: return
        if (index !in tracks.indices) return
        explicitPause = false
        OfflineSwitchController.ownership.advanceCommandGen()
        endFade()
        if (index != p.currentMediaItemIndex) cancelOnce("another song picked in the queue")
        val pickedId = playbackKeyOf(tracks[index])
        if (index != p.currentMediaItemIndex) {
            ytmVideoIdOf(current())?.let(YtmAudioResolver::nextGeneration)
        }
        if (index != p.currentMediaItemIndex && pickedId.isNotBlank() && OfflineSwitchController.onLocalTrackSelected(pickedId)) {
            return
        }
        val (order, at) = LocalQueueOrder.skip(tracks.toList(), p.currentMediaItemIndex, index, isQueued)
        if (order != tracks) arrange(order)
        val wasIdle = p.playbackState == Player.STATE_IDLE
        playQueuePosition(p, at, 0L, prepare = wasIdle, play = true)
    }

    /**
     * Moves the song at [from] before or [after] the one at [target], into [target]'s part of the
     * queue (queued, or the list's songs), as a drag in the queue does.
     */
    fun moveBeside(from: Int, target: Int, after: Boolean) {
        val p = exo ?: return
        val (order, toQueue) = LocalQueueOrder.moveBeside(tracks.toList(), p.currentMediaItemIndex, from, target, after, isQueued) ?: return
        val t = tracks[from]
        if (toQueue) queued += t else queued -= t
        arrange(order)
    }

    /** Moves the song at [from] into the queued songs: first ([target] null), else beside [target]. */
    fun moveIntoQueue(from: Int, target: Int?, after: Boolean) {
        val p = exo ?: return
        if (target != null) return moveBeside(from, target, after)
        val order = LocalQueueOrder.moveToFront(tracks.toList(), p.currentMediaItemIndex, from) ?: return
        queued += tracks[from]
        arrange(order)
    }

    /**
     * "Play next" / "Add to queue": [t] joins the queued songs, first ([next]) or after those
     * queued before it, ahead of the list's own next songs (as in Spotify's queue).
     */
    fun enqueue(t: LocalTrack, next: Boolean) {
        val p = exo ?: return
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += t
        p.addMediaItem(at, item(t))
        tracks.add(at, t)
        publish()
    }

    /**
     * [enqueue] for a whole list, in the list's order: one insertion and one report (a long list
     * added song by song re-published the queue for each). Copies, so a song twice in [list] is two
     * queue rows ([queued] holds items by identity).
     */
    fun enqueueAll(list: List<LocalTrack>, next: Boolean) {
        val p = exo ?: return
        if (list.isEmpty()) return
        val songs = list.map { it.copy() }
        val at = LocalQueueOrder.insertIndex(tracks, p.currentMediaItemIndex, next, isQueued)
        queued += songs
        p.addMediaItems(at, songs.map(::item))
        tracks.addAll(at, songs)
        publish()
    }

    /** "Clear queue": the songs the user queued go; the list's own stay. */
    fun clearQueued() {
        val p = exo ?: return
        for (i in tracks.indices.reversed()) if (i > p.currentMediaItemIndex && tracks[i] in queued) {
            p.removeMediaItem(i); queued -= tracks.removeAt(i)
        }
        publish()
    }

    data class RemovedTrack(val index: Int, val track: LocalTrack, val wasQueued: Boolean)

    fun remove(index: Int) { removeWithUndo(index) }

    fun removeWithUndo(index: Int): RemovedTrack? {
        val p = exo ?: return null
        if (index !in tracks.indices || index == p.currentMediaItemIndex) return null
        p.removeMediaItem(index)
        val t = tracks.removeAt(index)
        val wasQueued = queued.remove(t)
        unshuffled = unshuffled?.filterNot { it === t }
        publish()
        return RemovedTrack(index, t, wasQueued)
    }

    fun restore(removed: RemovedTrack) {
        val p = exo ?: return
        val minIdx = (p.currentMediaItemIndex + 1).coerceAtMost(tracks.size)
        val at = removed.index.coerceIn(minIdx, tracks.size)
        if (removed.wasQueued) queued += removed.track
        p.addMediaItem(at, item(removed.track))
        tracks.add(at, removed.track)
        publish()
    }

    /** Puts the player's items in [target]'s order with moves only, so the current song keeps playing. */
    private fun arrange(target: List<LocalTrack>) {
        val p = exo ?: return
        // The player reports each single move: the queue shown would flicker through half-moved orders.
        arranging = true
        try {
            val cur = p.currentMediaItemIndex
            val playing = tracks.getOrNull(cur)
            val at = target.indexOfFirst { it === playing }
            val moved = target.indices.count { k -> tracks.getOrNull(k) !== target[k] }
            if (moved > FEW_MOVES && playing != null && at >= 0 && target.size == tracks.size && p.mediaItemCount == tracks.size) {
                // A whole list reordered (shuffle on or off): every move rebuilt the player's whole
                // timeline, thousands of them on the main thread for a long list, until the GC held
                // it past the ANR (2.3.0, retraced: setShuffle > arrange > moveMediaItem >
                // PlaylistTimeline). The songs around the one playing go and come back in their
                // new order instead: four changes, the song playing untouched.
                if (cur + 1 < p.mediaItemCount) p.removeMediaItems(cur + 1, p.mediaItemCount)
                if (cur > 0) p.removeMediaItems(0, cur)
                if (at > 0) p.addMediaItems(0, target.subList(0, at).map(::item))
                if (at + 1 < target.size) p.addMediaItems(at + 1, target.subList(at + 1, target.size).map(::item))
                tracks.clear(); tracks.addAll(target)
            } else {
                // A few songs moved (a reorder in the queue): moved one by one, the next song's
                // buffer kept.
                for (k in target.indices) {
                    val j = (k until tracks.size).firstOrNull { tracks[it] === target[k] } ?: continue
                    if (j != k) { p.moveMediaItem(j, k); tracks.add(k, tracks.removeAt(j)) }
                }
            }
        } finally { arranging = false }
        publish()
    }

    /** Up to this many songs out of place, a reorder moves them one by one (see [arrange]). */
    private const val FEW_MOVES = 16

    // ── After the last song ──
    /** The extensions play the queue: it goes on after its last song (files of the device never do). */
    private var continues = false
    /** The song whose song radio was asked, once per last song. */
    private var radioOf: String? = null
    private var radio: kotlinx.coroutines.Job? = null
    /** Its song radio gave nothing: Spotify goes on after it. */
    private var radioEmpty = false
    /** The song ended (or Next) while its song radio was asked: the radio plays as soon as it comes. */
    private var moveOnWhenReady = false

    private fun forgetRadio() { radio?.cancel(); radio = null; radioOf = null; radioEmpty = false; moveOnWhenReady = false }

    /** The Spotify id of a song an extension streams or of a downloaded one, "" for a file of the device. */
    private fun spotifyId(t: LocalTrack?): String = t?.let(::spotifyIdOf).orEmpty()

    private fun playbackKeyOf(t: LocalTrack?): String =
        ytmVideoIdOf(t)?.let { "${com.music.spotui.data.offline.YTM_PREFIX}$it" } ?: spotifyId(t)

    /**
     * The last song of a queue the extensions play started: its song radio (what Spotify's autoplay
     * goes on with) is asked now, in the background, and added after it, each song asked to the
     * extensions when it plays as any other, so the queue goes on as Spotify's would.
     */
    private fun continueIfLast(p: ExoPlayer) {
        if (com.music.spotui.ai.AiDjSessionManager.isActiveSession()) return
        if (p.mediaItemCount == 0 || p.currentMediaItemIndex != p.mediaItemCount - 1) return
        val id = spotifyId(current())
        if (id == radioOf || !com.music.spotui.extensions.AudioRoute.continues(continues, id,
                repeatAll = repeat == LocalRepeat.ALL, autoplay = com.music.spotui.data.preferences.AutoplayPref.on)) return
        forgetRadio(); radioOf = id
        radio = prefetch.launch {
            val songs = runCatching { Graph.api.getRecommendations(listOf(id)) }.getOrDefault(emptyList())
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { radioCame(p, id, songs) }
        }
    }

    private fun radioCame(p: ExoPlayer, id: String, songs: List<com.music.spotui.data.entity.SongsModel>) {
        if (!active.value || radioOf != id) return
        // Repeat all tapped meanwhile: the queue plays again from its first song instead.
        if (repeat == LocalRepeat.ALL) { log("song radio not added: repeat all plays the queue again"); forgetRadio(); return }
        val more = com.music.spotui.extensions.AudioRoute.continuation(songs, tracks.map(::spotifyId))
        if (more.isEmpty()) {
            radioEmpty = true
            if (moveOnWhenReady) spotifyContinues()
            return
        }
        val added = more.map(com.music.spotui.extensions.ExtensionAudio::localTrack).let { if (shuffled) it.shuffled() else it }
        val from = tracks.size
        // Named after the song it goes on from, as Spotify's song radio is.
        radioName = Graph.app.getString(app.myspoti.engine.R.string.song_radio_name, tracks.lastOrNull { spotifyId(it) == id }?.title ?: current()?.title.orEmpty())
        radioSongs += added
        tracks.addAll(added)
        p.addMediaItems(added.map(::item))
        log("queue ended, continuing with ${added.size} songs (song radio)")
        if (moveOnWhenReady) { moveOnWhenReady = false; skipTo(from) } else prefetchNext(p)
        publish()
    }

    /**
     * No song after the current one (it ended, or Next): its song radio plays, now or when it
     * comes, or Spotify goes on when it had none. False: the queue just ends (see AudioRoute.continues).
     */
    private fun atEnd(p: ExoPlayer): Boolean {
        if (OfflineSwitchController.onLocalFinished(playbackKeyOf(current()))) return true
        if (com.music.spotui.ai.AiDjSessionManager.isActiveSession() && com.music.spotui.ai.AiDjSessionManager.onLocalSliceEnded()) return true
        continueIfLast(p)
        if (radioOf == null || radioOf != spotifyId(current())) return false
        if (radioEmpty) spotifyContinues() else moveOnWhenReady = true
        return true
    }

    private fun spotifyContinues() {
        moveOnWhenReady = false
        val t = current() ?: return
        SongPlayer.continueOnSpotify(t, spotifyId(t))
    }

    private fun item(t: LocalTrack) = MediaItem.Builder().setUri(t.uri).setMediaId(t.id.toString())
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setAlbumTitle(t.album)
            .setArtworkUri(android.net.Uri.parse(app.myspoti.api.resolveYtmCoverUri(app.myspoti.host.android.Covers.large(t.artUri.toString()), t.uri.toString()))).setDurationMs(t.durationMs.takeIf { it > 0 }).build()).build()
    /** SongPlayer.repeatMode as this player has it (0 off, 1 the queue, 2 the song for good, 3 the song once; see LocalRepeat). */
    private var repeat = LocalRepeat.OFF

    fun setRepeatMode(mode: Int) {
        repeat = mode
        // Repeat once tapped again, or another mode: its replay to come is cancelled.
        if (mode != LocalRepeat.ONCE) replaying = null
        exo?.let { applyRepeat(it); if (active.value) continueIfLast(it) }
    }

    /** The song whose one replay (repeat once) plays; null: none yet. */
    private var replaying: LocalTrack? = null

    /** The current song plays again at its end (repeat once still to replay it, a one-song queue repeated). */
    fun repeatsCurrent(): Boolean = exo?.let { p ->
        active.value && !CastPlayback.active && LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow()) == LocalRepeat.End.REPLAY
    } == true

    private fun replayedNow(): Boolean = replaying != null && replaying === current()

    /** Manual moves (next, previous, a pick) cancel repeat once: it was for the song left. */
    private fun cancelOnce(why: String) {
        if (repeat != LocalRepeat.ONCE) return
        log("repeat once: cancelled ($why), back to off")
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    /** Repeat once played its song again: off now (the buttons show it), the queue goes on. */
    private fun onceDone() {
        log("repeat once: ${current()?.title} replayed, back to off")
        replaying = null
        SongPlayer.setRepeatMode(LocalRepeat.OFF)
    }

    /**
     * The player went on to the next song by itself ([left]: the item it left, the one before) while that one was
     * to play again: put back on it at 0:00 as its end would (the player's end must never decide
     * past a repeat). After repeat once's replay, going on is right: the mode goes off.
     */
    private fun wentPastRepeat(p: ExoPlayer, left: Int): Boolean {
        val t = tracks.getOrNull(left) ?: return false
        if (CastPlayback.active || !active.value || left == p.currentMediaItemIndex) return false
        when (LocalRepeat.atEnd(repeat, p.mediaItemCount, replaying === t)) {
            LocalRepeat.End.NEXT -> return false
            LocalRepeat.End.ONCE_DONE -> { log("repeat once: ${t.title} replayed, back to off"); replaying = null; SongPlayer.setRepeatMode(LocalRepeat.OFF); return false }
            LocalRepeat.End.REPLAY -> {}
        }
        log("the player went on to item ${p.currentMediaItemIndex + 1} by itself while ${t.title} is to play again: put back on it, not followed")
        replay(p, left, p.currentPosition)
        return true
    }

    /**
     * ExoPlayer repeats a queue of several songs itself; a song that follows itself (repeat one or once, a
     * queue of one song repeated) pauses at its end and is played again by [playAgain].
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun applyRepeat(p: ExoPlayer) {
        // A station or partial hybrid slice never loops internally: slice ends go to OfflineSwitchController.
        val mode = if (current()?.isRadio == true || OfflineSwitchController.isPartialHybridSlice()) LocalRepeat.OFF else repeat
        p.repeatMode = LocalRepeat.playerMode(mode, p.mediaItemCount)
        p.pauseAtEndOfMediaItems = LocalRepeat.loopsSong(mode, p.mediaItemCount)
    }

    /**
     * A song on repeat that reached its end plays again from 0:00, and the Connect mirror's copy
     * plays it anew (a new play, as Spotify's repeat counts one). False: the song does not loop.
     */
    private fun playAgain(p: ExoPlayer, seekAt: Long? = null): Boolean {
        if (CastPlayback.active || !active.value) return false
        val end = LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.NEXT) return false
        // Already played again: the pause at the end and the end of the last song come together.
        if (seekAt == null && p.playWhenReady && p.playbackState != Player.STATE_ENDED) return true
        if (end == LocalRepeat.End.ONCE_DONE) {
            onceDone()
            // A seek to the end: the song ends there now, as with repeat off.
            if (seekAt != null) return false
            if (p.hasNextMediaItem()) { endFade(); p.seekToNextMediaItem(); p.play(); return true }
            // The last song: its end goes on as the queue's end (see atEnd), once the player is there.
            if (p.playbackState == Player.STATE_ENDED) return false
            p.play()
            return true
        }
        if (seekAt != null) log("seek to the end of ${current()?.title} ($seekAt ms): it ended, and plays again")
        replay(p, p.currentMediaItemIndex, seekAt ?: p.currentPosition)
        return true
    }

    /** The song at [index] plays again from 0:00, and the Connect mirror's copy plays it anew (a new play, as Spotify's repeat counts one). */
    private fun replay(p: ExoPlayer, index: Int, endedAt: Long) {
        endFade()
        tracks.getOrNull(index)?.let { cur ->
            SongPlayer.reportLocalTrackLeaving(
                t = cur,
                finalPositionMs = endedAt.coerceAtLeast(0L),
                durationMs = p.duration.takeIf { it > 0L } ?: cur.durationMs,
                wasActuallyPlaying = true,
                isFinal = true,
            )
            markLeavingReported(cur)
        }
        if (repeat == LocalRepeat.ONCE) replaying = tracks.getOrNull(index)
        p.seekTo(index, 0L)
        p.play()
        log("repeat: ${current()?.title} plays again from ${p.currentPosition} ms (it ended at $endedAt ms)")
        com.music.spotui.ai.PlaybackTelemetry.onTrackRepeated()
        ConnectMirror.onLocalRepeat()
    }

    /**
     * A song the player moved to by itself (the next one, or the queue starting again on repeat)
     * starts at 0:00: put back there if the player put it elsewhere. The queue starting again is logged.
     */
    private fun startsAtZero(p: ExoPlayer) {
        val at = p.currentPosition
        if (p.currentMediaItemIndex == 0 && p.mediaItemCount > 1 && repeat == LocalRepeat.ALL)
            log("repeat: the queue plays again from ${current()?.title} at $at ms")
        if (!LocalRepeat.startedLate(at)) return
        log("${current()?.title} started at $at ms, not at its start: moved to 0 ms")
        p.seekTo(0L)
    }
    /** The hidden songs ("Not interested") skipped in a row; a pick by hand starts no run. */
    private var hiddenRun = 0

    /**
     * A hidden song the queue comes to by itself (or right after another one skipped) is skipped;
     * a queue of only hidden songs is gone through once, then the last one plays. True: skipped.
     */
    private fun skipHidden(p: ExoPlayer, reason: Int): Boolean {
        val t = current()
        val hidden = t != null && com.music.spotui.data.preferences.HiddenSongs.isHidden(spotifyIdOf(t))
        val ours = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || (hiddenRun > 0 && reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        if (!hidden || !ours || hiddenRun >= tracks.size || !p.hasNextMediaItem()) { hiddenRun = 0; return false }
        hiddenRun++
        log("skipped ${t?.title}: hidden (not interested)")
        next()
        return true
    }

    /** The Spotify id of [t]: a downloaded song's, or the song an extension streams; "" for episodes, YTM & phone's own files. */
    fun spotifyIdOf(t: LocalTrack): String =
        t.catalogKey?.let { if (com.music.spotui.data.offline.isYtmKey(it)) "" else it }
            ?: com.music.spotui.data.offline.OfflineStore.byLocalId(t.id)
            ?.takeUnless { it.isEpisode || com.music.spotui.data.offline.isYtmKey(it.trackId) }
            ?.trackId
            ?: t.uri.takeIf { it.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME }?.lastPathSegment.orEmpty()

    /** The YouTube Music videoId if [t] is a streamed or downloaded YTM track, or null. */
    fun ytmVideoIdOf(t: LocalTrack?): String? {
        t ?: return null
        t.catalogKey?.let { key ->
            return key.takeIf { com.music.spotui.data.offline.isYtmKey(it) }
                ?.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)
        }
        if (t.uri.scheme == YtmAudioResolver.SCHEME) {
            return YtmAudioResolver.videoIdFromUri(t.uri).takeIf { it.isNotBlank() }
        }
        return com.music.spotui.data.offline.OfflineStore.byLocalId(t.id)
            ?.takeIf { com.music.spotui.data.offline.isYtmKey(it.trackId) }
            ?.trackId?.removePrefix(com.music.spotui.data.offline.YTM_PREFIX)
            ?.takeIf { it.isNotBlank() }
    }

    /**
     * A live stream drops often (a weak connection, the server's own hiccup): reconnected instead
     * of left stopped, a few times with a growing pause between tries. The tries come back only
     * once a reconnect has played [RADIO_STEADY_MS] in a row ([radioSteady]): a stream that starts
     * and drops at once gives up after [RADIO_TRIES] instead of retrying every second for good.
     */
    private var radioRetries = 0
    private const val RADIO_TRIES = 5
    private const val RADIO_STEADY_MS = 30_000L
    private val radioSteady = Runnable { radioRetries = 0 }

    /** The downloaded podcast episode id of [t] (without "episode:" prefix), or null if not an episode. */
    fun episodeIdOf(t: LocalTrack?): String? {
        t ?: return null
        t.catalogKey?.takeIf { it.startsWith("episode:") }?.let { return it.removePrefix("episode:") }
        return com.music.spotui.data.offline.OfflineStore.byLocalId(t.id)
            ?.takeIf { it.isEpisode }
            ?.trackId?.removePrefix("episode:")
            ?.takeIf { it.isNotBlank() }
    }

    /** Only a network failure is worth a reconnect: a stream the player cannot read stays as it is the next time. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun radioError(p: ExoPlayer, t: LocalTrack, error: androidx.media3.common.PlaybackException) {
        val status = (error.cause as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode
        val network = when (error.errorCode) {
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT -> true
            // The station's server busy or restarting (5xx), not a stream that is gone (404).
            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> status != null && status >= 500
            else -> false
        }
        if (network) return reconnectRadio(p, t)
        radioRetries = 0
        log("${t.title}: not reconnected, the stream itself failed (${error.errorCodeName})")
        android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun reconnectRadio(p: ExoPlayer, t: LocalTrack) {
        if (radioRetries >= RADIO_TRIES) {
            radioRetries = 0
            log("${t.title}: gave up reconnecting after repeated failures")
            android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.song_unavailable, t.title), android.widget.Toast.LENGTH_LONG).show()
            return
        }
        radioRetries++
        val delayMs = (1000L shl (radioRetries - 1)).coerceAtMost(16_000L)
        log("${t.title}: stream dropped, reconnecting in ${delayMs}ms (try $radioRetries/$RADIO_TRIES)")
        handler.postDelayed({
            // Paused meanwhile: it reconnects when the user plays it again, not by itself. Loaded
            // again where it is: songs queued after it stay in the player as in [tracks].
            if (exo === p && current() === t && p.playWhenReady) { p.seekTo(p.currentMediaItemIndex, 0L); p.prepare(); p.play() }
        }, delayMs)
    }

    fun isPlaying() = if (CastPlayback.active) CastPlayback.isPlaying() else exo?.isPlaying == true
    /** Waiting for audio (a stream that does not keep up, a seek still loading). */
    fun isBuffering() = if (CastPlayback.active) CastPlayback.isBuffering() else exo?.playbackState == Player.STATE_BUFFERING
    /** For the diagnostic (`status`): whether it is to play, and its state (idle, buffering, ready, ended). */
    fun playWhenReady() = if (CastPlayback.active) CastPlayback.playWhenReady() else exo?.playWhenReady == true
    fun playbackState(): String = if (CastPlayback.active) CastPlayback.state() else exo?.let { stateName(it.playbackState) } ?: "none"
    fun position() = if (CastPlayback.active) CastPlayback.position() else exo?.currentPosition ?: 0L
    fun duration() = exo?.duration?.takeIf { it > 0 } ?: current()?.durationMs ?: 0L
    /** The format the decoder reports for the song playing (its input; Android may resample), or null. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun audioFormat(): androidx.media3.common.Format? {
        if (CastPlayback.active) return null
        val p = exo ?: return null
        val direct = p.audioFormat
        val selected = selectedTrackAudioFormat(p)
        if (direct == null) return selected
        if (selected == null) return direct
        val missingMime = direct.sampleMimeType.isNullOrBlank() && !selected.sampleMimeType.isNullOrBlank()
        val missingBitrate = direct.bitrate <= 0 && direct.averageBitrate <= 0 && (selected.bitrate > 0 || selected.averageBitrate > 0)
        return if (missingMime || missingBitrate) selected else direct
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun selectedTrackAudioFormat(p: ExoPlayer): androidx.media3.common.Format? {
        for (group in p.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO || !group.isSelected) continue
            for (i in 0 until group.length) {
                if (group.isTrackSelected(i)) return group.getTrackFormat(i)
            }
        }
        return null
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun syncYtmAudioMetadata(p: ExoPlayer) {
        if (exo !== p || !active.value) return
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: current()?.uri ?: return
        if (uri.scheme != YtmAudioResolver.SCHEME) return
        val videoId = YtmAudioResolver.videoIdFromUri(uri)
        if (videoId.isBlank()) return
        val fmt = audioFormat() ?: return
        val updated = YtmAudioResolver.enrichWithFormat(
            videoId = videoId,
            sampleMimeType = fmt.sampleMimeType,
            codecs = fmt.codecs,
            bitrateBps = fmt.bitrate,
            averageBitrateBps = fmt.averageBitrate,
        )
        if (updated) {
            runCatching { com.music.spotui.extensions.ExtensionAudio.answers.intValue++ }
        }
    }
    /** Holds audio start on ExoPlayer during a visible Clip-mode start barrier (never touches Spotify Web Player). */
    private var clipStartHeld = false

    fun isClipStartHeld(): Boolean = clipStartHeld

    fun setClipStartHold(hold: Boolean) {
        val p = exo ?: run { clipStartHeld = hold; return }
        if (hold) {
            clipStartHeld = true
            if (p.playWhenReady) p.playWhenReady = false
        } else if (clipStartHeld) {
            clipStartHeld = false
            if (!explicitPause && !CastPlayback.active && active.value && p.mediaItemCount > 0) p.playWhenReady = true
        }
    }

    /** The length the player knows of the audio itself (null: not known), never Spotify's. */
    fun knownLength(): Long? = if (CastPlayback.active) null else exo?.duration?.takeIf { it != C.TIME_UNSET && it > 0 }
    /** How far ahead of the position the song is loaded, ms (null: nothing playing here); read by "Stats for nerds" only. */
    fun bufferedAheadMs(): Long? = if (CastPlayback.active) null else exo?.let { (it.bufferedPosition - it.currentPosition).coerceAtLeast(0L) }
    /** True when the active local ExoPlayer item is a downloaded file on device storage. */
    fun isLocalFile(): Boolean {
        if (CastPlayback.active || !active.value) return false
        val uri = exo?.currentMediaItem?.localConfiguration?.uri ?: return false
        return uri.scheme == "file" || uri.scheme == "content"
    }
    /** Real buffered fraction [0f..1f] for remote streams only; null when local file, Cast, or unknown. */
    fun bufferedFraction(): Float? {
        if (CastPlayback.active || !active.value) return null
        val p = exo ?: return null
        val uri = p.currentMediaItem?.localConfiguration?.uri ?: return null
        val unifiedActive = activeUnifiedClip != null && !unifiedVideoDisabled
        if (!unifiedActive && (uri.scheme == "file" || uri.scheme == "content")) return null
        val d = p.duration
        if (d == C.TIME_UNSET || d <= 0L) return null
        val b = p.bufferedPosition
        return if (b > 0L) (b.toFloat() / d.toFloat()).coerceIn(0f, 1f) else null
    }
    fun current(): LocalTrack? = exo?.currentMediaItemIndex?.let { tracks.getOrNull(it) }
    fun currentQueueIndex(): Int = if (active.value && !CastPlayback.active) exo?.currentMediaItemIndex ?: -1 else -1

    /** Only consume a tag for the media item which owns the current playback tick. */
    fun currentGenre(uri: android.net.Uri): String? {
        val player = exo ?: return null
        if (player.currentMediaItem?.localConfiguration?.uri != uri) return null
        val fromMeta = player.mediaMetadata.genre?.toString()?.trim()?.takeIf { it.isNotBlank() }
        if (fromMeta != null) return fromMeta
        return current()?.takeIf { it.uri == uri }?.genre?.trim()?.takeIf { it.isNotBlank() }
    }

    /**
     * For the diagnostic: what plays (an extension and how it streams, a download, a file), whether
     * its source can seek (a source that cannot plays a seek from the start), its state, and its
     * length against the song's (Spotify's, for a stream or a download).
     */
    fun describe(): String {
        val t = current() ?: return "nothing"
        val p = exo ?: return "no player"
        val id = t.uri.lastPathSegment.orEmpty()
        val what = when {
            t.uri.scheme == YtmAudioResolver.SCHEME -> "ytmusic"
            t.uri.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME ->
                "extension ${com.music.spotui.extensions.ExtensionAudio.providerOf(id) ?: "?"} (${com.music.spotui.extensions.ExtensionAudio.deliveryOf(id) ?: "not answered"})"
            com.music.spotui.data.offline.OfflineStore.byLocalId(t.id) != null -> "download"
            else -> "file"
        }
        val seek = when {
            CastPlayback.active -> "casting"
            p.isCurrentMediaItemSeekable -> "seekable"
            else -> "NOT seekable"
        }
        return "$what, $seek, ${playbackState()}, ${p.duration.takeIf { it > 0 } ?: "unknown"} ms long (song ${t.durationMs} ms)"
    }

    /** The song whose length was compared with its audio's (see [checkLength]). */
    private var lengthChecked: LocalTrack? = null

    /**
     * Once per song, when its audio is ready: an audio longer or shorter than the song (another
     * cut, an intro) puts synced lyrics, timed on Spotify's, off by the difference. Logged only.
     */
    private fun checkLength(p: ExoPlayer) {
        val t = current() ?: return
        if (lengthChecked === t) return
        lengthChecked = t
        // The three lengths, once: the audio's as the player knows it (what seeks and ends go by),
        // the one the extension announced, and Spotify's.
        val audio = p.duration.takeIf { it != C.TIME_UNSET && it > 0 }
        val announced = t.uri.takeIf { it.scheme == com.music.spotui.extensions.ExtensionAudio.SCHEME }?.lastPathSegment
            ?.let(com.music.spotui.extensions.ExtensionAudio::announcedLengthOf)
        log("${t.title}: lengths player ${audio ?: "unknown"} ms, extension ${announced?.let { "$it ms" } ?: "none"}, Spotify ${t.durationMs} ms" +
            if (p.isCurrentMediaItemSeekable) "" else ", NOT seekable")
        audio ?: return
        if (t.durationMs > 0 && kotlin.math.abs(audio - t.durationMs) > LENGTH_GAP_MS)
            log("${t.title}: the audio lasts $audio ms, the song ${t.durationMs} ms (synced lyrics may be off by the difference)")
    }

    private const val LENGTH_GAP_MS = 2_000L

    private fun log(line: String) = app.myspoti.host.android.Logbook.log("local: $line")

    /** An error's text without the addresses it may carry. */
    private fun generic(text: String) = text.replace(Regex("\\b\\w+://\\S+"), "<address>").take(200)

    private fun stateName(state: Int) = when (state) {
        Player.STATE_IDLE -> "idle"; Player.STATE_BUFFERING -> "buffering"
        Player.STATE_READY -> "ready"; Player.STATE_ENDED -> "ended"; else -> "state $state"
    }

    /** Player.PLAY_WHEN_READY_CHANGE_REASON_*, from 1. */
    private val PLAY_WHEN_READY_REASONS = listOf("asked", "audio focus lost", "audio becoming noisy", "remote", "end of item", "suppressed too long")

    // ── Cast (see CastPlayback): this player keeps the queue, the device plays ──

    /** A Cast device takes the songs: this player stops where it was and the device goes on from there. */
    internal fun castStarted() {
        val p = exo ?: return
        endFade()
        val at = p.currentPosition
        val playing = p.playWhenReady
        p.pause(); p.stop()
        log("casting from ${at / 1000} s")
        CastPlayback.follow(current(), at, playing)
        publish()
    }

    /** Back from the Cast device: this player goes on at [atMs], playing if the device was. */
    internal fun castEnded(atMs: Long, playing: Boolean) {
        val p = exo ?: return
        if (!active.value || p.mediaItemCount == 0) return
        log("back from casting at ${atMs / 1000} s")
        p.seekTo(atMs.coerceAtLeast(0))
        p.prepare()
        p.playWhenReady = playing
        publish()
    }

    /** The Cast device finished the song: the next one, as this player's own end would. */
    internal fun castFinished() {
        val p = exo ?: return
        val end = LocalRepeat.atEnd(repeat, p.mediaItemCount, replayedNow())
        if (end == LocalRepeat.End.ONCE_DONE) onceDone()
        when {
            end == LocalRepeat.End.REPLAY -> { if (repeat == LocalRepeat.ONCE) replaying = current(); CastPlayback.replay() }
            p.hasNextMediaItem() -> {
                val before = current()
                p.seekToNextMediaItem()
                // A list of one song on repeat: the same song again.
                if (current() === before) CastPlayback.replay()
            }
            else -> atEnd(p)
        }
    }

    /** The Cast device's state changed (position, play/pause): the screens follow. */
    internal fun castChanged() = publish()

    private var arranging = false

    private fun publish() {
        if (!active.value || arranging) {
            if (!active.value) _currentPlaybackUri.value = null
            return
        }
        _currentPlaybackUri.value = exo?.currentMediaItem?.localConfiguration?.uri ?: current()?.uri
        val t = current() ?: return
        // A queued song that started (or was skipped past) leaves the queue: it plays from there now.
        if (t in queued) playingQueued = t
        exo?.currentMediaItemIndex?.let { cur -> for (i in 0..minOf(cur, tracks.lastIndex)) queued -= tracks[i] }
        if (CastPlayback.active) CastPlayback.follow(t, exo?.currentPosition ?: 0L)
        SongPlayer.onLocalState(t, playWhenReady(), position(), duration())
        SongPlayer.onLocalQueue(t, upcoming(), queuedCount())
        QueueSync.localChanged(queuedUris())
        updateCue()
    }
}

internal fun streamWarmupDelayMs(metered: Boolean, dataSaver: Boolean, speed: Float): Long? = when {
    dataSaver -> null
    metered -> 10_000L
    else -> (1_200L / (speed.takeIf { it.isFinite() && it > 0 } ?: 1f).coerceIn(0.5f, 2f)).toLong()
}

internal fun canWarmStreamHead(metered: Boolean, dataSaver: Boolean) = !metered && !dataSaver
