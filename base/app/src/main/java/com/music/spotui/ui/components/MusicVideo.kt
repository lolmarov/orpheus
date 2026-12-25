package com.music.spotui.ui.components

import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import kotlin.math.roundToLong
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.myspoti.engine.R
import com.bumptech.glide.Glide
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode
import com.music.spotui.data.repository.DoubleLikeRequest
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.video.ClipDisplayPhase
import com.music.spotui.video.MediaIntent
import com.music.spotui.video.MediaSessionState
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.delay
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

private class ClipTextureView(context: android.content.Context) : android.view.TextureView(context) {
    private var exoListener: SurfaceTextureListener? = null
    private var currentTexture: android.graphics.SurfaceTexture? = null
    var surfaceGen: Long = 0L
        private set
    var onSurfaceAvailableCallback: ((android.view.TextureView, Long) -> Unit)? = null
    var onSurfaceDestroyedCallback: ((android.view.TextureView, Long) -> Unit)? = null
    var onSurfaceUpdatedCallback: ((android.view.TextureView, Long) -> Unit)? = null

    /** Returns the monotonic surface generation for the currently bound SurfaceTexture (0 if unavailable). */
    fun ensureSurfaceGen(): Long {
        val tex = surfaceTexture
        if (!isAvailable || tex == null) return 0L
        if (tex !== currentTexture || surfaceGen == 0L) {
            currentTexture = tex
            surfaceGen = MusicVideoController.nextSurfaceGen()
        }
        return surfaceGen
    }

    private val delegateListener = object : SurfaceTextureListener {
        override fun onSurfaceTextureAvailable(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
            val gen = if (surface !== currentTexture || surfaceGen == 0L) {
                currentTexture = surface
                MusicVideoController.nextSurfaceGen().also { surfaceGen = it }
            } else {
                surfaceGen
            }
            exoListener?.onSurfaceTextureAvailable(surface, width, height)
            onSurfaceAvailableCallback?.invoke(this@ClipTextureView, gen)
        }

        override fun onSurfaceTextureSizeChanged(surface: android.graphics.SurfaceTexture, width: Int, height: Int) {
            exoListener?.onSurfaceTextureSizeChanged(surface, width, height)
        }

        override fun onSurfaceTextureDestroyed(surface: android.graphics.SurfaceTexture): Boolean {
            val destroyedGen = if (surface === currentTexture) surfaceGen else 0L
            if (surface === currentTexture) {
                currentTexture = null
                surfaceGen = 0L
            }
            if (destroyedGen > 0L) {
                onSurfaceDestroyedCallback?.invoke(this@ClipTextureView, destroyedGen)
            }
            return exoListener?.onSurfaceTextureDestroyed(surface) ?: true
        }

        override fun onSurfaceTextureUpdated(surface: android.graphics.SurfaceTexture) {
            exoListener?.onSurfaceTextureUpdated(surface)
            val gen = if (surface === currentTexture) surfaceGen else 0L
            if (gen > 0L) {
                onSurfaceUpdatedCallback?.invoke(this@ClipTextureView, gen)
            }
        }
    }

    override fun getSurfaceTextureListener(): SurfaceTextureListener? = exoListener

    override fun setSurfaceTextureListener(listener: SurfaceTextureListener?) {
        exoListener = listener
        super.setSurfaceTextureListener(if (listener == null) null else delegateListener)
    }
}

internal data class FittedArtworkBounds(
    val width: Float,
    val height: Float,
    val left: Float,
    val top: Float,
)

/**
 * Pure shared fit-bounds geometry for player artwork and portrait clip poster/video surfaces.
 * Computes `scale = min(maxW / w, maxH / h)` and centers `w * scale x h * scale` with zero crop.
 */
internal object ArtworkBoundsGeometry {
    fun fit(
        maxWidth: Float,
        maxHeight: Float,
        contentWidth: Float,
        contentHeight: Float,
    ): FittedArtworkBounds {
        if (!maxWidth.isFinite() || !maxHeight.isFinite() || maxWidth <= 0f || maxHeight <= 0f) {
            return FittedArtworkBounds(0f, 0f, 0f, 0f)
        }
        val safeW = if (contentWidth.isFinite() && contentWidth > 0f) contentWidth else 1f
        val safeH = if (contentHeight.isFinite() && contentHeight > 0f) contentHeight else 1f
        val scale = minOf(maxWidth / safeW, maxHeight / safeH)
        val fittedW = safeW * scale
        val fittedH = safeH * scale
        return FittedArtworkBounds(
            width = fittedW,
            height = fittedH,
            left = (maxWidth - fittedW) / 2f,
            top = (maxHeight - fittedH) / 2f,
        )
    }

    fun fitAspect(
        maxWidth: Float,
        maxHeight: Float,
        aspectRatio: Float,
    ): FittedArtworkBounds {
        val safeRatio = if (aspectRatio.isFinite() && aspectRatio > 0f) aspectRatio else 1f
        return fit(maxWidth, maxHeight, safeRatio, 1f)
    }
}

/** Bounded in-memory cache of decoded cover dimensions keyed by resolved cover URL (avoids double download). */
internal object ArtworkSizeCache {
    private const val MAX_ENTRIES = 256
    private val map = object : LinkedHashMap<String, Pair<Int, Int>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Int, Int>>?) =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun get(key: String): Pair<Int, Int>? = if (key.isBlank()) null else map[key]

    @Synchronized
    fun put(key: String, width: Int, height: Int) {
        if (key.isBlank() || width <= 0 || height <= 0) return
        map[key] = width to height
    }

    @Synchronized
    fun clear() = map.clear()
}

internal fun shouldKeepClipScreenOn(
    active: Boolean,
    mine: Boolean,
    pip: Boolean,
    playing: Boolean,
): Boolean = active && mine && !pip && playing

internal fun shouldKeepClipScreenOn(
    state: MediaSessionState,
    playerOpen: Boolean = true,
    lyricsOpen: Boolean = state.lyricsVisible,
    queueOpen: Boolean = state.queueVisible,
): Boolean =
    playerOpen &&
        state.appVisible &&
        !state.inPip &&
        !state.hasRemoteDevice &&
        !state.adPlaying &&
        !state.clipFailed &&
        !state.clipTimeoutPrompt &&
        state.displayPhase != ClipDisplayPhase.ERROR &&
        state.playing &&
        state.effectiveIsClip &&
        state.clipOn &&
        (state.showFullscreenOverlay || (!lyricsOpen && !queueOpen))

/**
 * The music video (YouTube, synced to Spotify/YTM by [MusicVideoController]) rendered by
 * ExoPlayer into a TextureView: a normal view, so it scrolls, clips and animates with
 * the rest of the UI. Only the [active] surface receives the frames.
 *
 * Keep-screen-on is owned at the visible Compose container level in [PlayerScreen],
 * never written directly onto the swappable [ClipTextureView].
 */
@Composable
fun VideoSurface(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    fitHeight: Boolean = false,
    fitContainer: Boolean = false,
    onAmbient: ((Color) -> Unit)? = null,
    pip: Boolean = false,
    onTap: (() -> Unit)? = null,
) {
    val rawRatio = MusicVideoController.aspect.floatValue
    val ratio = if (rawRatio.isFinite() && rawRatio > 0f) rawRatio else (16f / 9f)
    var view by remember { mutableStateOf<ClipTextureView?>(null) }
    if (onAmbient != null) ClipAmbientSampler(view, onAmbient)
    // In the picture-in-picture window only its own surface shows the clip; outside it, never that one.
    val mine = pip == MusicVideoController.inPip.value
    val player = MusicVideoController.player ?: if (active && mine) MusicVideoController.ensurePlayerReady() else null
    val currentAttached by rememberUpdatedState(player != null && view != null && active && mine)
    DisposableEffect(player, view, active, mine) {
        val v = view
        val attached = player != null && v != null && active && mine
        val attachedGen = if (attached) v!!.ensureSurfaceGen() else 0L
        if (player != null && v != null && active && mine) {
            MusicVideoController.attachSurface(player, v, attachedGen)
        }
        onDispose {
            val gen = if (v != null && v.surfaceGen > 0L) v.surfaceGen else attachedGen
            MusicVideoController.detachSurface(player, v, decrementSurface = attached, surfaceGen = gen)
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { ctx ->
            ClipTextureView(ctx).also { tv ->
                tv.isOpaque = false
                tv.onSurfaceAvailableCallback = { readyView, surfaceGen ->
                    if (currentAttached) {
                        MusicVideoController.onSurfaceTextureAvailable(readyView, surfaceGen)
                    }
                }
                tv.onSurfaceDestroyedCallback = { destroyedView, surfaceGen ->
                    MusicVideoController.onSurfaceTextureDestroyed(destroyedView, surfaceGen)
                }
                tv.onSurfaceUpdatedCallback = { updatedView, surfaceGen ->
                    if (currentAttached) {
                        MusicVideoController.onSurfaceTextureUpdated(updatedView, surfaceGen)
                    }
                }
                view = tv
            }
        },
        modifier = modifier
            .then(
                when {
                    fitContainer -> Modifier.fillMaxSize()
                    fitHeight -> Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true)
                    else -> Modifier.fillMaxWidth().aspectRatio(ratio)
                }
            )
            .then(
                if (onTap != null) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onTap,
                ) else Modifier
            ),
    )
}

/**
 * 2-position segmented switch `Аудио | Клип` (only shown when the current track has a video).
 */
@Composable
fun OrpheusMediaSwitchPill(
    isClip: Boolean,
    onSelectAudio: () -> Unit,
    onSelectClip: () -> Unit,
    modifier: Modifier = Modifier,
    clipFailed: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier
            .height(34.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(Color(0xE00D1018))
            .border(1.dp, Color(0xFF2D3347), RoundedCornerShape(17.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(3.dp),
    ) {
        MediaSwitchSegment(
            label = "Аудио",
            active = !isClip,
            onClick = onSelectAudio,
        )
        MediaSwitchSegment(
            label = "Клип",
            active = isClip,
            errorHint = clipFailed && !isClip,
            onClick = onSelectClip,
        )
    }
}

@Composable
private fun MediaSwitchSegment(
    label: String,
    active: Boolean,
    errorHint: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(14.dp))
            .background(if (active) OrpheusColors.AccentCoral else Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp),
    ) {
        Text(
            text = label,
            color = when {
                active -> Color.White
                errorHint -> Color(0xFFFF8A9B)
                else -> Color(0xFFA4AEBF)
            },
            fontSize = 11.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * Shared floating video quality selector popover triggered from the gear icon (`⚙`)
 * in both portrait clip mode and fullscreen clip mode.
 */
@Composable
fun ClipQualityPopover(
    selectedQuality: ClipQuality,
    activeQualityLabel: String,
    availableHeights: List<Int>,
    onSelectQuality: (ClipQuality) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .width(214.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xFA111622))
            .border(1.dp, Color(0xFF2E3650), RoundedCornerShape(18.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) {}
            .padding(vertical = 10.dp, horizontal = 8.dp),
    ) {
        Text(
            text = "КАЧЕСТВО ВИДЕО",
            color = OrpheusColors.TextSecondary,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.6.sp,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
        ClipQuality.entries.forEach { option ->
            val enabled = option.maxHeight == null || availableHeights.isEmpty() || availableHeights.any { it <= option.maxHeight }
            if (!enabled) return@forEach
            val active = option == selectedQuality
            val display = if (option == ClipQuality.AUTO) "Авто ($activeQualityLabel)" else option.label
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (active) OrpheusColors.AccentCoral.copy(alpha = 0.16f) else Color.Transparent)
                    .clickable {
                        onSelectQuality(option)
                        onDismiss()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (active) OrpheusColors.AccentCoral else Color(0xFF2B3246)),
                )
                Text(
                    text = display,
                    color = if (active) OrpheusColors.TextPrimary else Color(0xFFB4BCD0),
                    fontSize = 12.5.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Pure gate ensuring the portrait quality [Popup] mounts only on the active page outside fullscreen. */
internal fun shouldShowQualityPopup(
    isCurrentPage: Boolean,
    qualityMenuVisible: Boolean,
    fullscreen: Boolean,
): Boolean = isCurrentPage && qualityMenuVisible && !fullscreen

/**
 * Shared portrait `16:10` clip frame with tap-to-toggle floating frosted pill `[⚙ <quality> | ⛶]`
 * and [ClipQualityPopover], driven entirely by [MediaSessionState] and [MediaIntent].
 */
internal fun shouldShowClipStatusCard(mediaState: MediaSessionState): Boolean =
    mediaState.clipTimeoutPrompt || mediaState.showClipError

internal fun shouldShowFullscreenClipPoster(
    mediaState: MediaSessionState,
    showVideo: Boolean,
    firstFrameRendered: Boolean,
): Boolean {
    val videoVisible = showVideo && firstFrameRendered && mediaState.isFrameConfirmedForCurrentSurface
    return !videoVisible || mediaState.clipFailed
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ClipPosterBackground(
    posterUrl: String,
    posterFallbackUrl: String,
    mediaState: MediaSessionState,
    modifier: Modifier = Modifier,
    onIntrinsicSize: ((Int, Int) -> Unit)? = null,
) {
    val primaryResolved = remember(posterUrl) {
        if (posterUrl.isBlank()) "" else app.myspoti.host.android.Covers.large(posterUrl)
    }
    val fallbackResolved = remember(posterFallbackUrl) {
        if (posterFallbackUrl.isBlank()) "" else app.myspoti.host.android.Covers.large(posterFallbackUrl)
    }
    var useFallback by remember(primaryResolved, fallbackResolved) { mutableStateOf(false) }
    var bothFailed by remember(primaryResolved, fallbackResolved) { mutableStateOf(false) }
    val activePoster = when {
        bothFailed -> ""
        !useFallback && primaryResolved.isNotBlank() -> primaryResolved
        fallbackResolved.isNotBlank() -> fallbackResolved
        else -> ""
    }
    if (activePoster.isNotBlank()) {
        GlideImage(
            transition = CrossFade,
            model = activePoster,
            requestBuilderTransform = { req ->
                req.addListener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Drawable>,
                        isFirstResource: Boolean,
                    ): Boolean {
                        if (!useFallback && fallbackResolved.isNotBlank() && fallbackResolved != activePoster) {
                            useFallback = true
                        } else {
                            bothFailed = true
                        }
                        return false
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>?,
                        dataSource: DataSource,
                        isFirstResource: Boolean,
                    ): Boolean {
                        val w = resource.intrinsicWidth
                        val h = resource.intrinsicHeight
                        if (w > 0 && h > 0) {
                            ArtworkSizeCache.put(activePoster, w, h)
                            onIntrinsicSize?.invoke(w, h)
                        }
                        return false
                    }
                })
            },
            contentScale = ContentScale.Fit,
            contentDescription = null,
            modifier = modifier.fillMaxSize(),
        )
    } else {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(listOf(Color(0xFF1A2033), Color(0xFF0E121E)))
                )
                .padding(horizontal = 24.dp),
        ) {
            if (mediaState.title.isNotBlank()) {
                Text(
                    text = mediaState.title,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (mediaState.showClipLoadingIndicator ||
                mediaState.displayPhase == ClipDisplayPhase.FETCHING ||
                mediaState.displayPhase == ClipDisplayPhase.WAITING_FRAME ||
                mediaState.displayPhase == ClipDisplayPhase.RECOVERING
            ) {
                CircularProgressIndicator(
                    color = Color.White.copy(alpha = 0.7f),
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun BoxScope.ClipStatusOverlay(
    mediaState: MediaSessionState,
    videoVisible: Boolean,
) {
    // A visible decoded frame may be paused while the other clock is still buffering.
    val waitingOnClock = videoVisible && mediaState.isYtm && mediaState.playIntent &&
        (mediaState.audioBuffering || mediaState.startBarrierState == com.music.spotui.video.StartBarrierState.WAITING)
    if (waitingOnClock || (!videoVisible &&
        (mediaState.showClipLoadingIndicator || mediaState.displayPhase == ClipDisplayPhase.FETCHING))
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color(0xB80D1018)),
        ) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = 2.dp,
                modifier = Modifier.size(20.dp),
            )
        }
    }
    // Slow YTM loads recover automatically. Only surface the reason for a terminal failure.
    if (shouldShowClipStatusCard(mediaState)) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.Center)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xE00D1018))
                .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(16.dp))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text(
                text = mediaState.clipErrorReason?.takeIf { it.isNotBlank() } ?: "Клип не отвечает",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun PortraitClipOverlay(
    mediaState: MediaSessionState,
    showVideo: Boolean,
    onIntent: (MediaIntent) -> Unit,
    modifier: Modifier = Modifier,
    isCurrentPage: Boolean = true,
    coverUri: String = "",
    posterFallbackUrl: String = "",
    firstFrameRendered: Boolean = MusicVideoController.firstFrameRendered.value,
    onAmbient: ((Color) -> Unit)? = null,
) {
    // Poster stays visible until a frame is confirmed on the CURRENT surface (never hidden by a stale surface frame).
    val videoVisible = showVideo && firstFrameRendered && mediaState.isFrameConfirmedForCurrentSurface
    val videoAlpha by animateFloatAsState(
        targetValue = if (videoVisible) 1f else 0f,
        animationSpec = tween(160),
        label = "portraitClipVideoAlpha",
    )
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxSize(),
    ) {
        // Video surface geometry depends only on the video's own aspect ratio, never on the poster.
        val videoBounds = portraitClipBounds(maxWidth.value, maxHeight.value, mediaState.aspectRatio)
        val videoW = videoBounds.width.dp
        val videoH = videoBounds.height.dp
        // The poster lives in its own layer sized by its ORIGINAL aspect (like the audio artwork), so a
        // 4:3 poster is no longer squeezed into the video's 16:9 frame with empty side bands.
        val coverResolved = remember(coverUri) {
            if (coverUri.isBlank()) "" else app.myspoti.host.android.Covers.large(coverUri)
        }
        val fallbackResolved = remember(posterFallbackUrl) {
            if (posterFallbackUrl.isBlank()) "" else app.myspoti.host.android.Covers.large(posterFallbackUrl)
        }
        var posterSize by remember(coverResolved, fallbackResolved) {
            mutableStateOf(ArtworkSizeCache.get(coverResolved) ?: ArtworkSizeCache.get(fallbackResolved))
        }
        val posterRatio = posterSize?.let { (w, h) -> if (w > 0 && h > 0) w.toFloat() / h else Float.NaN } ?: Float.NaN
        val posterBounds = portraitPosterBounds(maxWidth.value, maxHeight.value, posterRatio)
        val posterW = posterBounds.width.dp
        val posterH = posterBounds.height.dp
        // Corner radius tracks each layer's real (smallest) dimension instead of a fixed radius on a
        // mismatched 16:9 box.
        val posterRadius = (minOf(posterW, posterH) * 0.08f).coerceIn(8.dp, 22.dp)
        val videoRadius = (minOf(videoW, videoH) * 0.08f).coerceIn(8.dp, 22.dp)

        // Poster layer drawn FIRST (bottom) so controls / indicators in the video layer stay on top.
        if (videoAlpha < 0.99f) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(width = posterW, height = posterH)
                    .clip(RoundedCornerShape(posterRadius))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onIntent(MediaIntent.TapClipSurface) },
                    ),
            ) {
                ClipPosterBackground(
                    posterUrl = coverUri,
                    posterFallbackUrl = posterFallbackUrl,
                    mediaState = mediaState,
                    onIntrinsicSize = { w, h ->
                        if (w > 0 && h > 0) {
                            val next = w to h
                            if (posterSize != next) posterSize = next
                        }
                    },
                )
            }
        }

        // Video layer: geometry from the video aspect only, no border around the clip.
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = videoW, height = videoH)
                .clip(RoundedCornerShape(videoRadius))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { onIntent(MediaIntent.TapClipSurface) },
                ),
        ) {
            if (showVideo) {
                VideoSurface(
                    fitContainer = true,
                    onAmbient = onAmbient.takeIf { videoVisible && mediaState.isVisibleOfficialClipPlaying },
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            alpha = videoAlpha
                        },
                    onTap = { onIntent(MediaIntent.TapClipSurface) },
                )
            }
            ClipStatusOverlay(
                mediaState = mediaState,
                videoVisible = videoVisible,
            )
            AnimatedVisibility(
                visible = mediaState.clipOverlayVisible || mediaState.qualityMenuVisible,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(12.dp),
            ) {
                Box {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .height(32.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color(0xDC0D1018))
                            .border(1.dp, Color(0x28FFFFFF), RoundedCornerShape(16.dp))
                            .padding(horizontal = 4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onIntent(MediaIntent.ToggleQualityMenu) }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = "Качество видео",
                                tint = OrpheusColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = mediaState.qualityLabel,
                                color = OrpheusColors.TextPrimary,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .width(1.dp)
                                .height(16.dp)
                                .background(Color(0x24FFFFFF)),
                        )
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onIntent(MediaIntent.SetFullscreen(true)) },
                        ) {
                            Icon(
                                imageVector = Icons.Default.Fullscreen,
                                contentDescription = stringResource(R.string.video_fullscreen_enter),
                                tint = OrpheusColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                    if (shouldShowQualityPopup(isCurrentPage = isCurrentPage, qualityMenuVisible = mediaState.qualityMenuVisible, fullscreen = mediaState.fullscreen)) {
                        Popup(
                            alignment = Alignment.BottomEnd,
                            onDismissRequest = { onIntent(MediaIntent.DismissQualityMenu) },
                            properties = PopupProperties(
                                focusable = false,
                                dismissOnClickOutside = false,
                                dismissOnBackPress = true,
                            ),
                        ) {
                            Box(Modifier.padding(bottom = 38.dp)) {
                                ClipQualityPopover(
                                    selectedQuality = mediaState.selectedQuality,
                                    activeQualityLabel = mediaState.qualityLabel,
                                    availableHeights = mediaState.availableHeights,
                                    onSelectQuality = { onIntent(MediaIntent.SelectQuality(it)) },
                                    onDismiss = { onIntent(MediaIntent.DismissQualityMenu) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Stable
class ClipScrubberState(
    private val durationProvider: () -> Long,
    private val positionProvider: () -> Long,
    private val onDragChanged: (Boolean) -> Unit,
    private val onSeekTo: (Long) -> Unit,
    private val trackKeyProvider: () -> String = { "" },
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    companion object {
        internal const val SEEK_SETTLE_TOLERANCE_MS = 1_500L
        internal const val PENDING_SEEK_TIMEOUT_MS = 3_000L
    }

    var isDragging by mutableStateOf(false)
        private set
    var dragValue by mutableFloatStateOf(0f)
        private set
    var pendingSeekMs by mutableStateOf<Long?>(null)
        private set
    var pendingSeekTrackKey by mutableStateOf<String?>(null)
        private set
    var confirmedPositionMs by mutableLongStateOf(positionProvider().coerceAtLeast(0L))
        private set

    private var pendingSeekSetAtMs: Long = 0L
    private var activeTrackKey: String = trackKeyProvider()

    fun displayedPositionMs(
        duration: Long = durationProvider(),
        livePosition: Long = confirmedPositionMs,
    ): Long {
        val safeDur = duration.coerceAtLeast(0L)
        if (isDragging) {
            val dragged = (dragValue.coerceIn(0f, 1f).toDouble() * safeDur.toDouble()).roundToLong()
            return if (safeDur > 0L) dragged.coerceIn(0L, safeDur) else 0L
        }
        val currentKey = trackKeyProvider()
        val pending = pendingSeekMs
        if (pending != null && pendingSeekTrackKey == currentKey) {
            return if (safeDur > 0L) pending.coerceIn(0L, safeDur) else pending.coerceAtLeast(0L)
        }
        val safeLive = livePosition.coerceAtLeast(0L)
        return if (safeDur > 0L) safeLive.coerceIn(0L, safeDur) else safeLive
    }

    fun overrideMs(duration: Long = durationProvider()): Long? {
        val safeDur = duration.coerceAtLeast(0L)
        if (isDragging) {
            val dragged = (dragValue.coerceIn(0f, 1f).toDouble() * safeDur.toDouble()).roundToLong()
            return if (safeDur > 0L) dragged.coerceIn(0L, safeDur) else 0L
        }
        val currentKey = trackKeyProvider()
        val pending = pendingSeekMs
        if (pending != null && pendingSeekTrackKey == currentKey) {
            return if (safeDur > 0L) pending.coerceIn(0L, safeDur) else pending.coerceAtLeast(0L)
        }
        return null
    }

    fun fraction(duration: Long = durationProvider(), position: Long = confirmedPositionMs): Float {
        if (isDragging) return dragValue.coerceIn(0f, 1f)
        // Read confirmedPositionMs so paused Canvas scrubbers invalidate on confirmed syncs.
        val observedConfirmed = confirmedPositionMs
        val live = if (position >= 0L) position else observedConfirmed
        val shown = displayedPositionMs(duration = duration, livePosition = live)
        return if (duration > 0L) (shown.toFloat() / duration).coerceIn(0f, 1f) else 0f
    }

    fun onDrag(value: Float, enabled: Boolean = true) {
        if (!enabled) return
        val clamped = if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
        if (!isDragging) onDragChanged(true)
        isDragging = true
        dragValue = clamped
    }

    fun onRelease(enabled: Boolean = true) {
        if (!enabled) return
        val duration = durationProvider().coerceAtLeast(0L)
        val target = (dragValue.coerceIn(0f, 1f).toDouble() * duration.toDouble()).roundToLong().coerceIn(0L, duration)
        val currentKey = trackKeyProvider()
        activeTrackKey = currentKey
        pendingSeekMs = target
        pendingSeekTrackKey = currentKey
        pendingSeekSetAtMs = clockMs()
        isDragging = false
        onDragChanged(false)
        onSeekTo(target)
    }

    fun onCancel(enabled: Boolean = true) {
        if (!enabled && !isDragging) return
        if (isDragging) {
            isDragging = false
            onDragChanged(false)
        }
    }

    fun confirmPosition(positionMs: Long, trackKey: String = trackKeyProvider()): Boolean {
        val currentKey = trackKeyProvider()
        if (trackKey != currentKey) return false
        val safePos = positionMs.coerceAtLeast(0L)
        if (activeTrackKey != currentKey) {
            activeTrackKey = currentKey
            pendingSeekMs = null
            pendingSeekTrackKey = null
            if (isDragging) {
                isDragging = false
                onDragChanged(false)
            }
            confirmedPositionMs = safePos
            return true
        }
        val pending = pendingSeekMs
        if (pending != null) {
            if (pendingSeekTrackKey != currentKey) {
                pendingSeekMs = null
                pendingSeekTrackKey = null
                confirmedPositionMs = safePos
                return true
            }
            val settled = abs(safePos - pending) <= SEEK_SETTLE_TOLERANCE_MS
            val timedOut = clockMs() - pendingSeekSetAtMs >= PENDING_SEEK_TIMEOUT_MS
            if (settled || timedOut) {
                pendingSeekMs = null
                pendingSeekTrackKey = null
                confirmedPositionMs = safePos
                return true
            }
            return false
        }
        if (confirmedPositionMs != safePos) {
            confirmedPositionMs = safePos
        }
        return true
    }

    fun syncFromProvider() {
        val currentKey = trackKeyProvider()
        val pos = positionProvider().coerceAtLeast(0L)
        if (currentKey != activeTrackKey) {
            activeTrackKey = currentKey
            pendingSeekMs = null
            pendingSeekTrackKey = null
            if (isDragging) {
                isDragging = false
                onDragChanged(false)
            }
            confirmedPositionMs = pos
            return
        }
        confirmPosition(pos, currentKey)
    }
}

@Composable
fun rememberClipScrubberState(
    durationProvider: () -> Long,
    positionProvider: () -> Long,
    onDragChanged: (Boolean) -> Unit = {},
    onSeekTo: (Long) -> Unit,
    trackKeyProvider: () -> String = { "" },
    clockMs: () -> Long = { SystemClock.elapsedRealtime() },
): ClipScrubberState {
    val dur by rememberUpdatedState(durationProvider)
    val pos by rememberUpdatedState(positionProvider)
    val dragCb by rememberUpdatedState(onDragChanged)
    val seekCb by rememberUpdatedState(onSeekTo)
    val keyCb by rememberUpdatedState(trackKeyProvider)
    val clkCb by rememberUpdatedState(clockMs)
    val state = remember {
        ClipScrubberState(
            durationProvider = { dur() },
            positionProvider = { pos() },
            onDragChanged = { dragCb(it) },
            onSeekTo = { seekCb(it) },
            trackKeyProvider = { keyCb() },
            clockMs = { clkCb() },
        )
    }
    val currentTrackKey = trackKeyProvider()
    LaunchedEffect(state, currentTrackKey) {
        state.syncFromProvider()
    }
    return state
}

@Composable
fun OrpheusElapsedLabel(
    playing: Boolean,
    clipOn: Boolean,
    override: Long?,
    position: () -> Long,
    format: (Long) -> String = ::formatClipTime,
    color: Color = OrpheusColors.AccentCoral,
    fontWeight: FontWeight = FontWeight.SemiBold,
    scrubber: ClipScrubberState? = null,
) {
    val at by rememberUpdatedState(position)
    var now by remember { mutableLongStateOf(position()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hasPendingSeek = scrubber?.pendingSeekMs != null
    LaunchedEffect(scrubber, playing, clipOn, hasPendingSeek, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (scrubber != null) {
                    scrubber.syncFromProvider()
                } else {
                    now = at()
                }
                val intervalMs = when {
                    hasPendingSeek -> 100L
                    playing -> 250L
                    else -> 500L
                }
                delay(intervalMs)
            }
        }
    }
    LaunchedEffect(scrubber, override, position) {
        if (scrubber != null) {
            scrubber.syncFromProvider()
        } else if (override == null) {
            now = position()
        }
    }
    val displayedMs = if (scrubber != null) {
        override ?: scrubber.displayedPositionMs()
    } else {
        override ?: now
    }
    Text(
        text = format(displayedMs),
        color = color,
        fontSize = 11.5.sp,
        fontWeight = fontWeight,
    )
}

/**
 * Screen 02 & 03 (v0.3.0): Fullscreen landscape clip overlay in strict Fit geometry.
 * Side controls sit inside black side pillars cleanly separated from video edges,
 * top/bottom scrims sit underneath all chrome so `Аудио | Клип` stays bright,
 * and a gear icon opens [ClipQualityPopover].
 */
@Composable
fun VideoFullscreenOverlay(
    mediaState: MediaSessionState,
    onIntent: (MediaIntent) -> Unit,
    service: ServiceSource = ServiceSource.SPOTIFY,
    liked: Boolean = false,
    onToggleLike: () -> Unit = { SongPlayer.setLiked(!liked) },
    doubleLikeRequestProvider: () -> DoubleLikeRequest? = { null },
    onAddToPlaylist: () -> Unit = {},
    controlsLocked: Boolean = false,
    posterUrl: String = "",
    posterFallbackUrl: String = "",
    showVideo: Boolean = true,
    firstFrameRendered: Boolean = MusicVideoController.firstFrameRendered.value,
) {
    LaunchedEffect(controlsLocked) {
        onIntent(MediaIntent.SetOverlayControlsLocked(controlsLocked))
    }
    DisposableEffect(Unit) {
        onDispose {
            onIntent(MediaIntent.SetOverlayDragging(false))
            onIntent(MediaIntent.SetOverlayControlsLocked(false))
        }
    }

    BackHandler {
        if (mediaState.qualityMenuVisible) onIntent(MediaIntent.DismissQualityMenu)
        else onIntent(MediaIntent.SetFullscreen(false))
    }

    val state = Graph.currentSongState
    val playing = state.playingState.value
    val controlsVisible = mediaState.clipOverlayVisible
    val frame = rememberFrameClock(controlsVisible, fps = if (playing) 60 else 4, allowHighFps = playing)
    val qualityLabel = mediaState.qualityLabel
    val rawVideoRatio = mediaState.aspectRatio
    val videoRatio = if (rawVideoRatio.isFinite() && rawVideoRatio > 0.05f) rawVideoRatio else (16f / 9f)
    val svcLabel = if (service == ServiceSource.YTM) "YouTube Music" else "Spotify"
    val scrubber = rememberClipScrubberState(
        durationProvider = MusicVideoController::duration,
        positionProvider = MusicVideoController::position,
        onDragChanged = { dragging ->
            onIntent(MediaIntent.SetOverlayDragging(dragging))
            if (dragging) onIntent(MediaIntent.TouchOverlayControls)
        },
        onSeekTo = { target -> onIntent(MediaIntent.SeekClip(target)) },
        trackKeyProvider = { mediaState.trackKey.ifBlank { mediaState.activeMediaTrackKey } },
    )

    val qualityOpen by rememberUpdatedState(mediaState.qualityMenuVisible)
    val videoVisible = showVideo && firstFrameRendered && mediaState.isFrameConfirmedForCurrentSurface
    val showPoster = shouldShowFullscreenClipPoster(mediaState, showVideo, firstFrameRendered)
    val posterAlpha by animateFloatAsState(
        targetValue = if (showPoster) 1f else 0f,
        animationSpec = tween(160),
        label = "fullscreenClipPosterAlpha",
    )
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures {
                    if (qualityOpen) onIntent(MediaIntent.DismissQualityMenu)
                    else onIntent(MediaIntent.TapClipSurface)
                }
            },
    ) {
        // BUG-7: Unified poster fallback covers the VideoSurface until a confirmed frame renders
        // (and on failure), matching PortraitClipOverlay.
        if (posterAlpha > 0.01f) {
            ClipPosterBackground(
                posterUrl = posterUrl,
                posterFallbackUrl = posterFallbackUrl,
                mediaState = mediaState,
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .graphicsLayer { alpha = posterAlpha },
            )
        }
        AnimatedVisibility(visible = controlsVisible, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize()) {
                // Scrims drawn FIRST beneath all buttons & pills so nothing is dimmed
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                        .align(Alignment.TopCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color(0xD905070C), Color.Transparent))
                        )
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .align(Alignment.BottomCenter)
                        .background(
                            Brush.verticalGradient(listOf(Color.Transparent, Color(0xE605070C)))
                        )
                )

                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        .displayCutoutPadding()
                        .systemBarsPadding(),
                ) {
                    val renderedVideoW = minOf(maxWidth, maxHeight * videoRatio)
                    val sideZoneW = ((maxWidth - renderedVideoW) / 2f).coerceIn(58.dp, 120.dp)

                    // Left black pillar: [v] Exit fullscreen
                    Box(
                        contentAlignment = Alignment.TopCenter,
                        modifier = Modifier
                            .width(sideZoneW)
                            .fillMaxHeight()
                            .align(Alignment.CenterStart)
                            .padding(top = 16.dp),
                    ) {
                        OverlayCircleButton(
                            onClick = { onIntent(MediaIntent.SetFullscreen(false)) },
                        ) {
                            Icon(
                                imageVector = Icons.Default.KeyboardArrowDown,
                                contentDescription = stringResource(R.string.video_fullscreen_exit),
                                tint = Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }

                    // Right black pillar: [+], [♥] top stack; [⚙], [⛶] bottom stack
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .width(sideZoneW)
                            .fillMaxHeight()
                            .align(Alignment.CenterEnd)
                            .padding(vertical = 16.dp),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OverlayCircleButton(
                                onClick = {
                                    onIntent(MediaIntent.TouchOverlayControls)
                                    onAddToPlaylist()
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = stringResource(R.string.context_menu_add_to_another_playlist),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xEB121622))
                                    .border(1.dp, Color(0x2AFFFFFF), CircleShape)
                                    .doubleLikeHold(
                                        requestProvider = {
                                            onIntent(MediaIntent.TouchOverlayControls)
                                            doubleLikeRequestProvider()
                                        },
                                        onSingleTap = {
                                            onIntent(MediaIntent.TouchOverlayControls)
                                            onToggleLike()
                                        },
                                    ),
                            ) {
                                HeartGlyph(
                                    color = if (liked) OrpheusColors.AccentCoral else OrpheusColors.TextMuted,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            OverlaySquareButton(
                                selected = mediaState.qualityMenuVisible,
                                onClick = { onIntent(MediaIntent.ToggleQualityMenu) },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Качество видео",
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            OverlaySquareButton(
                                onClick = { onIntent(MediaIntent.SetFullscreen(false)) },
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = stringResource(R.string.video_fullscreen_exit),
                                    tint = Color.White,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    // Video safe content area (20dp inset inside rendered video boundaries)
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(
                                start = sideZoneW + 20.dp,
                                end = sideZoneW + 20.dp,
                                top = 16.dp,
                                bottom = 16.dp,
                            ),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
                        ) {
                            Column(modifier = Modifier.weight(1f).padding(end = 14.dp)) {
                                Text(
                                    text = state.title.value,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.titleMarquee(iterations = Int.MAX_VALUE),
                                )
                                Text(
                                    text = "$svcLabel · ${state.singer.value} · $qualityLabel",
                                    color = Color(0xFFCFD6E6),
                                    fontSize = 11.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.titleMarquee(iterations = Int.MAX_VALUE),
                                )
                            }
                            OrpheusMediaSwitchPill(
                                isClip = true,
                                onSelectAudio = {
                                    onIntent(MediaIntent.SetPreferredMode(PreferredMediaMode.AUDIO))
                                },
                                onSelectClip = { onIntent(MediaIntent.TouchOverlayControls) },
                            )
                        }

                        // Center transport
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(26.dp),
                            modifier = Modifier.align(Alignment.Center),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xD80D1018))
                                    .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(16.dp))
                                    .pressable(0.92f) {
                                        onIntent(MediaIntent.TouchOverlayControls)
                                        SongPlayer.previous()
                                    },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_player_skip),
                                    contentDescription = stringResource(R.string.np_content_desc_prev),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp).graphicsLayer { scaleX = -1f },
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(Color.White)
                                    .pressable(0.94f) {
                                        onIntent(MediaIntent.TouchOverlayControls)
                                        if (playing) SongPlayer.pause() else SongPlayer.play()
                                    },
                            ) {
                                PlayPauseIcon(
                                    playing = playing,
                                    contentDescription = if (playing) stringResource(R.string.content_description_pause_button)
                                    else stringResource(R.string.content_description_play_button),
                                    tint = OrpheusColors.Background,
                                    modifier = Modifier.size(24.dp),
                                )
                            }

                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(Color(0xD80D1018))
                                    .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(16.dp))
                                    .pressable(0.92f) {
                                        onIntent(MediaIntent.TouchOverlayControls)
                                        SongPlayer.next()
                                    },
                            ) {
                                Icon(
                                    painterResource(R.drawable.ic_player_skip),
                                    contentDescription = stringResource(R.string.np_content_desc_next),
                                    tint = Color.White,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        // Bottom scrubber strictly inside video boundaries (no 1080p text duplicate!)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.fillMaxWidth().align(Alignment.BottomCenter),
                        ) {
                            val totalDur = MusicVideoController.duration().coerceAtLeast(0L)
                            OrpheusElapsedLabel(
                                playing = playing,
                                clipOn = mediaState.clipOn,
                                override = scrubber.overrideMs(totalDur),
                                position = MusicVideoController::position,
                                format = ::formatClipTime,
                                color = OrpheusColors.AccentCoral,
                                fontWeight = FontWeight.Medium,
                                scrubber = scrubber,
                            )
                            OrpheusScaleScrubber(
                                fraction = {
                                    frame.value
                                    scrubber.fraction(
                                        duration = MusicVideoController.duration(),
                                        position = MusicVideoController.position(),
                                    )
                                },
                                durationMs = { MusicVideoController.duration() },
                                bufferedFraction = {
                                    frame.value
                                    val localAudio = com.music.spotui.di.LocalPlayer.active.value
                                    val audioBuf = when {
                                        !localAudio -> null
                                        com.music.spotui.di.LocalPlayer.isLocalFile() -> 1f
                                        else -> com.music.spotui.di.LocalPlayer.bufferedFraction()
                                    }
                                    val vidBuf = MusicVideoController.bufferedFraction()
                                    when {
                                        localAudio && vidBuf != null ->
                                            if (audioBuf != null) com.music.spotui.ui.screens.commonBufferedFraction(audioBuf, vidBuf) else vidBuf
                                        vidBuf != null -> vidBuf
                                        localAudio && !com.music.spotui.di.LocalPlayer.isLocalFile() -> audioBuf
                                        else -> null
                                    }
                                },
                                trackKey = mediaState.trackKey,
                                onDrag = {
                                    onIntent(MediaIntent.TouchOverlayControls)
                                    scrubber.onDrag(it)
                                },
                                onRelease = { scrubber.onRelease() },
                                onCancel = { scrubber.onCancel() },
                                unplayedColor = Color(0xFF524B5C),
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatClipTime(totalDur),
                                color = Color(0xFFCFD6E6),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }

                    if (mediaState.qualityMenuVisible) {
                        ClipQualityPopover(
                            selectedQuality = mediaState.selectedQuality,
                            activeQualityLabel = mediaState.qualityLabel,
                            availableHeights = mediaState.availableHeights,
                            onSelectQuality = { onIntent(MediaIntent.SelectQuality(it)) },
                            onDismiss = { onIntent(MediaIntent.DismissQualityMenu) },
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = sideZoneW + 12.dp, bottom = 16.dp),
                        )
                    }
                }
            }
        }
        // BUG-7: Drawn above chrome so Retry/Audio stays visible and tappable both while chrome
        // is shown and after fullscreen chrome auto-hides (pre-frame and post-frame stall/timeout).
        ClipStatusOverlay(
            mediaState = mediaState,
            videoVisible = videoVisible,
        )
    }
}

@Composable
private fun OverlayCircleButton(
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(Color(0xEB121622))
            .border(1.dp, Color(0x2AFFFFFF), CircleShape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        content()
    }
}

@Composable
private fun OverlaySquareButton(
    selected: Boolean = false,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) OrpheusColors.AccentCoral else Color(0xEB121622))
            .border(1.dp, Color(0x2AFFFFFF), RoundedCornerShape(12.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
    ) {
        content()
    }
}

fun formatClipTime(durationMs: Long): String {
    val safe = durationMs.coerceAtLeast(0L)
    val minutes = TimeUnit.MILLISECONDS.toMinutes(safe)
    val seconds = TimeUnit.MILLISECONDS.toSeconds(safe) - TimeUnit.MINUTES.toSeconds(minutes)
    return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}

/** What the picture-in-picture window shows: the clip alone, centred on black. */
@Composable
fun PipVideo() {
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        VideoSurface(fitHeight = true, pip = true)
    }
}


internal fun portraitClipBounds(width: Float, height: Float, ratio: Float) =
    ArtworkBoundsGeometry.fitAspect(width, height, ratio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f))

/**
 * Poster geometry for [PortraitClipOverlay]: the poster is drawn as its own layer across the whole
 * available parent area, fitted in its ORIGINAL aspect ratio (like the audio artwork) and NOT squeezed
 * into the video surface's aspect. This is deliberately independent of [portraitClipBounds] so the
 * video surface geometry stays tied to the video's own ratio only.
 */
internal fun portraitPosterBounds(width: Float, height: Float, ratio: Float) =
    ArtworkBoundsGeometry.fitAspect(width, height, ratio.takeIf { it.isFinite() && it > 0f } ?: (16f / 9f))
