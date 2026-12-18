package com.music.spotui.ui.components

import android.os.SystemClock
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.repository.DoubleLikePhase
import com.music.spotui.data.repository.DoubleLikePolicy
import com.music.spotui.data.repository.DoubleLikeRequest
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Haptics
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.SpotifyBadge
import com.music.spotui.ui.theme.YouTubeMusicBadge
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Pure screen-space layout math for positioning the floating Double Like capsule
 * 64 dp above the finger/button while clamping horizontally within [edgeMarginPx] of screen edges.
 */
object DoubleLikeOverlayGeometry {
    data class OverlayPosition(
        val pillX: Float,
        val pillY: Float,
        val tailCenterXInPill: Float,
    )

    fun computePosition(
        anchorX: Float,
        anchorY: Float,
        pillWidth: Float,
        pillHeight: Float,
        screenWidth: Float,
        verticalOffsetPx: Float,
        edgeMarginPx: Float,
        topSafePx: Float = edgeMarginPx,
        tailCornerInsetPx: Float = 0f,
    ): OverlayPosition {
        val safeWidth = pillWidth.coerceAtLeast(0f)
        val safeHeight = pillHeight.coerceAtLeast(0f)
        val minX = edgeMarginPx.coerceAtLeast(0f)
        val maxX = (screenWidth - safeWidth - minX).coerceAtLeast(minX)
        val idealX = anchorX - safeWidth / 2f
        val pillX = idealX.coerceIn(minX, maxX)
        val pillY = (anchorY - verticalOffsetPx - safeHeight).coerceAtLeast(topSafePx)
        val inset = tailCornerInsetPx.coerceIn(0f, safeWidth / 2f)
        val tailCenterXInPill = (anchorX - pillX).coerceIn(inset, (safeWidth - inset).coerceAtLeast(inset))
        return OverlayPosition(
            pillX = pillX,
            pillY = pillY,
            tailCenterXInPill = tailCenterXInPill,
        )
    }
}

data class DoubleLikeOverlayState(
    val phase: DoubleLikePhase,
    val anchorWindowX: Float,
    val anchorWindowY: Float,
)

/**
 * Global state holder for the root-level Double Like floating capsule.
 */
object DoubleLikeOverlayController {
    private val _state = MutableStateFlow<DoubleLikeOverlayState?>(null)
    val state: StateFlow<DoubleLikeOverlayState?> = _state

    private var activeJob: Job? = null
    private var lastChargingSessionId = 0L

    fun startOrUpdateCharging(
        progress: Float,
        isUnlike: Boolean,
        anchorWindowX: Float,
        anchorWindowY: Float,
    ) {
        activeJob?.cancel()
        activeJob = null
        _state.value = DoubleLikeOverlayState(
            phase = DoubleLikePhase.Charging(
                progress = progress.coerceIn(0f, 1f),
                isUnlike = isUnlike,
                resolving = false,
            ),
            anchorWindowX = anchorWindowX,
            anchorWindowY = anchorWindowY,
        )
    }

    fun cancelCharging() {
        val cur = _state.value?.phase
        if (cur is DoubleLikePhase.Charging && !cur.resolving) {
            _state.value = null
        }
    }

    fun runDoubleLike(
        request: DoubleLikeRequest,
        anchorWindowX: Float,
        anchorWindowY: Float,
    ) {
        activeJob?.cancel()
        val sessionId = ++lastChargingSessionId
        _state.value = DoubleLikeOverlayState(
            phase = DoubleLikePhase.Charging(
                progress = 1f,
                isUnlike = request.currentlyLiked,
                resolving = true,
            ),
            anchorWindowX = anchorWindowX,
            anchorWindowY = anchorWindowY,
        )
        activeJob = MyspotiRuntime.scope.launch {
            val outcome = runCatching {
                DualCatalogService.performDoubleLike(request)
            }.getOrElse {
                if (it is kotlinx.coroutines.CancellationException) throw it
                DoubleLikePhase.PartialNotFound(
                    request.service,
                    DoubleLikePolicy.partnerOf(request.service),
                    writeFailed = true,
                    isUnlike = request.currentlyLiked,
                )
            }
            if (sessionId != lastChargingSessionId) return@launch
            _state.value = DoubleLikeOverlayState(
                phase = outcome,
                anchorWindowX = anchorWindowX,
                anchorWindowY = anchorWindowY,
            )
            Haptics.confirm()
            val dismissMs = when (outcome) {
                is DoubleLikePhase.DualLiked -> 950L
                is DoubleLikePhase.DualUnliked -> 1150L
                is DoubleLikePhase.PartialNotFound -> 1500L
                is DoubleLikePhase.Charging -> 950L
            }
            delay(dismissMs)
            if (sessionId == lastChargingSessionId) {
                _state.value = null
            }
        }
    }
}

/**
 * Attaches short-tap single-service like + hold-to-double-like (150–550 ms) gesture handling
 * to any ♥ control across Player, Track Lists, Search, and Mini-Player.
 */
fun Modifier.doubleLikeHold(
    enabled: Boolean = true,
    requestProvider: () -> DoubleLikeRequest?,
    onPressedChange: ((Boolean) -> Unit)? = null,
    onSingleTap: () -> Unit,
): Modifier = composed {
    val currentEnabled by rememberUpdatedState(enabled)
    val currentRequestProvider by rememberUpdatedState(requestProvider)
    val currentOnSingleTap by rememberUpdatedState(onSingleTap)
    val currentOnPressedChange by rememberUpdatedState(onPressedChange)
    val scope = rememberCoroutineScope()
    var anchorWindowCenter by remember { mutableStateOf(Offset.Zero) }

    onGloballyPositioned { coords ->
        if (coords.isAttached) {
            anchorWindowCenter = coords.boundsInWindow().center
        }
    }.pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!currentEnabled) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            val downTime = SystemClock.uptimeMillis()
            currentOnPressedChange?.invoke(true)

            try {
                var moved = false
                var releasedEarly = false
                var lastChange = down

                // Phase 1: 0..150 ms — wait to distinguish scroll/tap from hold.
                withTimeoutOrNull(DoubleLikePolicy.HOLD_ACTIVATION_MS) {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: run {
                            releasedEarly = true
                            break
                        }
                        lastChange = change
                        if ((change.position - down.position).getDistance() > slop) {
                            moved = true
                            break
                        }
                        if (!change.pressed) {
                            releasedEarly = true
                            break
                        }
                    }
                }

                if (moved) return@awaitEachGesture
                if (releasedEarly) {
                    if (!lastChange.isConsumed) {
                        lastChange.consume()
                        currentOnSingleTap()
                    }
                    return@awaitEachGesture
                }

                // Phase 2: Held >= 150 ms. Check eligibility (DoubleLikePref.on && both services connected).
                val req = currentRequestProvider()
                val eligible = req != null && DualCatalogService.isDoubleLikeEligible()
                if (!eligible || req == null) {
                    // Hold disabled or single account: never show overlay or trigger double-like.
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > slop) break
                        if (!change.pressed) {
                            val heldMs = SystemClock.uptimeMillis() - downTime
                            if (heldMs < DoubleLikePolicy.HOLD_COMPLETE_MS && !change.isConsumed) {
                                change.consume()
                                currentOnSingleTap()
                            }
                            break
                        }
                    }
                    return@awaitEachGesture
                }

                // Phase 3: Charging (150..550 ms) with floating capsule above finger.
                var chargeJob: Job? = null
                var triggered = false
                try {
                    Haptics.ramp(0.28f)
                    val chargeStart = SystemClock.uptimeMillis()
                    var midHapticSent = false
                    DoubleLikeOverlayController.startOrUpdateCharging(
                        progress = 0f,
                        isUnlike = req.currentlyLiked,
                        anchorWindowX = anchorWindowCenter.x,
                        anchorWindowY = anchorWindowCenter.y,
                    )

                    chargeJob = scope.launch {
                        while (true) {
                            val elapsed = SystemClock.uptimeMillis() - chargeStart
                            val progress = (elapsed.toFloat() / DoubleLikePolicy.HOLD_CHARGE_DURATION_MS).coerceIn(0f, 1f)
                            DoubleLikeOverlayController.startOrUpdateCharging(
                                progress = progress,
                                isUnlike = req.currentlyLiked,
                                anchorWindowX = anchorWindowCenter.x,
                                anchorWindowY = anchorWindowCenter.y,
                            )
                            if (!midHapticSent && progress >= 0.5f) {
                                midHapticSent = true
                                Haptics.ramp(0.55f)
                            }
                            if (elapsed >= DoubleLikePolicy.HOLD_CHARGE_DURATION_MS) {
                                triggered = true
                                Haptics.thud()
                                DoubleLikeOverlayController.runDoubleLike(
                                    request = req,
                                    anchorWindowX = anchorWindowCenter.x,
                                    anchorWindowY = anchorWindowCenter.y,
                                )
                                break
                            }
                            delay(16L)
                        }
                    }

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        change.consume()
                        if (!triggered && (change.position - down.position).getDistance() > slop * 2.5f) {
                            break
                        }
                        if (!change.pressed) {
                            break
                        }
                    }
                } finally {
                    chargeJob?.cancel()
                    if (!triggered) {
                        DoubleLikeOverlayController.cancelCharging()
                    }
                }
            } finally {
                currentOnPressedChange?.invoke(false)
            }
        }
    }
}

/**
 * Reusable ♥ button supporting short-tap single-service like/unlike and long-hold Double Like.
 */
@Composable
fun DoubleLikeHeartButton(
    liked: Boolean,
    requestProvider: () -> DoubleLikeRequest?,
    onSingleTap: () -> Unit,
    modifier: Modifier = Modifier,
    hitSize: Dp = 40.dp,
    heartSize: Dp = 17.dp,
    likedTint: Color = OrpheusColors.AccentCoral,
    unlikedTint: Color = OrpheusColors.TextMuted,
) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.86f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 500f),
        label = "heartPressScale",
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(hitSize)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .doubleLikeHold(
                requestProvider = requestProvider,
                onPressedChange = { pressed = it },
                onSingleTap = onSingleTap,
            ),
    ) {
        HeartGlyph(
            color = if (liked) likedTint else unlikedTint,
            modifier = Modifier.size(heartSize),
        )
    }
}

/**
 * Root-level floating overlay rendered above all screens, LazyColumns, MiniPlayer, and PlayerSheet.
 * Positioned 64 dp above the touched ♥ button and safely clamped 16 dp from screen edges.
 */
@Composable
fun DoubleLikeOverlayHost() {
    val overlayState by DoubleLikeOverlayController.state.collectAsState()
    val state = overlayState ?: return

    val density = LocalDensity.current
    val statusBarTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val verticalOffsetPx = with(density) { 64.dp.toPx() }
    val edgeMarginPx = with(density) { 16.dp.toPx() }
    val topSafePx = statusBarTopPx + with(density) { 12.dp.toPx() }
    val tailCornerInsetPx = with(density) { 24.dp.toPx() }

    var rootWindowOffset by remember { mutableStateOf(Offset.Zero) }
    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords ->
                if (coords.isAttached) {
                    rootWindowOffset = coords.positionInWindow()
                }
            }
            .onSizeChanged { containerSize = it },
    ) {
        val screenWidthPx = containerSize.width.toFloat()
        if (screenWidthPx <= 0f) return@Box

        val anchorLocalX = state.anchorWindowX - rootWindowOffset.x
        val anchorLocalY = state.anchorWindowY - rootWindowOffset.y
        val measuredW = pillSize.width.toFloat().takeIf { it > 0f } ?: with(density) { 250.dp.toPx() }
        val measuredH = pillSize.height.toFloat().takeIf { it > 0f } ?: with(density) { 55.dp.toPx() }
        val pillBodyHeightPx = with(density) { 48.dp.toPx() }

        val pos = DoubleLikeOverlayGeometry.computePosition(
            anchorX = anchorLocalX,
            anchorY = anchorLocalY,
            pillWidth = measuredW,
            pillHeight = measuredH,
            screenWidth = screenWidthPx,
            verticalOffsetPx = verticalOffsetPx,
            edgeMarginPx = edgeMarginPx,
            topSafePx = topSafePx,
            tailCornerInsetPx = tailCornerInsetPx,
        )

        // Subtle coral halo behind the capsule during Charging / DualLiked
        if (state.phase is DoubleLikePhase.Charging || state.phase is DoubleLikePhase.DualLiked) {
            val haloW = with(density) { 160.dp.toPx() }
            val haloH = with(density) { 110.dp.toPx() }
            val haloX = (pos.pillX + measuredW / 2f - haloW / 2f).roundToInt()
            val haloY = (pos.pillY + pillBodyHeightPx / 2f - haloH / 2f).roundToInt()
            Canvas(
                modifier = Modifier
                    .offset { IntOffset(haloX, haloY) }
                    .size(160.dp, 110.dp),
            ) {
                drawOval(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            OrpheusColors.AccentCoral.copy(alpha = 0.25f),
                            Color.Transparent,
                        ),
                        center = Offset(size.width / 2f, size.height / 2f),
                        radius = size.maxDimension / 2f,
                    ),
                )
            }
        }

        // Rising mini-hearts burst on DualLiked
        if (state.phase is DoubleLikePhase.DualLiked) {
            FloatingMiniHearts(
                centerX = pos.pillX + pos.tailCenterXInPill,
                topY = pos.pillY,
            )
        }

        val pillOffsetX = pos.pillX.roundToInt()
        val pillOffsetY = pos.pillY.roundToInt()
        val tailOffsetXInPill = pos.tailCenterXInPill - with(density) { 7.dp.toPx() }

        Column(
            modifier = Modifier
                .offset { IntOffset(pillOffsetX, pillOffsetY) }
                .onSizeChanged { pillSize = it }
                .graphicsLayer { alpha = if (pillSize.width > 0) 1f else 0f },
        ) {
            FloatDoubleLikePill(phase = state.phase)
            Canvas(
                modifier = Modifier
                    .offset { IntOffset(tailOffsetXInPill.roundToInt(), 0) }
                    .size(width = 14.dp, height = 7.dp),
            ) {
                val path = Path().apply {
                    moveTo(0f, 0f)
                    lineTo(size.width, 0f)
                    lineTo(size.width / 2f, size.height)
                    close()
                }
                drawPath(path, color = Color(0xEB181C2A))
            }
        }
    }
}

@Composable
private fun FloatDoubleLikePill(phase: DoubleLikePhase) {
    val borderColor = when (phase) {
        is DoubleLikePhase.Charging -> OrpheusColors.AccentCoral.copy(alpha = 0.40f)
        is DoubleLikePhase.DualLiked -> Color(0xFF4ADE80).copy(alpha = 0.35f)
        is DoubleLikePhase.PartialNotFound -> Color(0xFFFBBF24).copy(alpha = 0.32f)
        is DoubleLikePhase.DualUnliked -> Color.White.copy(alpha = 0.15f)
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .height(48.dp)
            .widthIn(min = 210.dp, max = 326.dp)
            .shadow(elevation = 16.dp, shape = RoundedCornerShape(24.dp), clip = false)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xEB181C2A))
            .border(1.2.dp, borderColor, RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp),
    ) {
        AnimatedContent(
            targetState = phase,
            contentKey = { p ->
                when (p) {
                    is DoubleLikePhase.Charging -> "charging"
                    is DoubleLikePhase.DualLiked -> "liked"
                    is DoubleLikePhase.PartialNotFound -> "partial"
                    is DoubleLikePhase.DualUnliked -> "unliked"
                }
            },
            transitionSpec = {
                (fadeIn(tween(140)) + scaleIn(tween(160), initialScale = 0.92f)) togetherWith
                    (fadeOut(tween(90)) + scaleOut(tween(90), targetScale = 0.95f))
            },
            label = "doubleLikePillPhase",
        ) { target ->
            when (target) {
                is DoubleLikePhase.Charging -> ChargingPillContent(target)
                is DoubleLikePhase.DualLiked -> DualLikedPillContent()
                is DoubleLikePhase.PartialNotFound -> PartialNotFoundPillContent(target)
                is DoubleLikePhase.DualUnliked -> DualUnlikedPillContent()
            }
        }
    }
}

@Composable
private fun ChargingPillContent(phase: DoubleLikePhase.Charging) {
    val infinite = rememberInfiniteTransition(label = "resolvingPulse")
    val pulse by infinite.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(420, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulseScale",
    )
    val ringScale = if (phase.resolving) pulse else 1f

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        SpotifyBadge(modifier = Modifier.size(22.dp))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .graphicsLayer {
                    scaleX = ringScale
                    scaleY = ringScale
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackStroke = 2.5.dp.toPx()
                val arcStroke = 3.dp.toPx()
                val inset = arcStroke / 2f
                val arcSize = Size(size.width - arcStroke, size.height - arcStroke)
                drawArc(
                    color = Color(0xFF2D354C),
                    startAngle = 0f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = trackStroke, cap = StrokeCap.Round),
                )
                drawArc(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            OrpheusColors.SpotifyBrand,
                            OrpheusColors.AccentCoral,
                            OrpheusColors.YtmAccent,
                        ),
                    ),
                    startAngle = -90f,
                    sweepAngle = 360f * phase.progress.coerceIn(0f, 1f),
                    useCenter = false,
                    topLeft = Offset(inset, inset),
                    size = arcSize,
                    style = Stroke(width = arcStroke, cap = StrokeCap.Round),
                )
            }
            if (phase.isUnlike) {
                OutlinedHeartIcon(
                    color = Color(0xFF8C95AA),
                    modifier = Modifier.size(13.dp),
                )
            } else {
                HeartGlyph(
                    color = OrpheusColors.AccentCoral,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        YouTubeMusicBadge(modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun DualLikedPillContent() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        SpotifyBadge(modifier = Modifier.size(22.dp))
        GreenCheckGlyph(modifier = Modifier.size(10.dp))
        Text(
            text = "Spotify",
            color = OrpheusColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Spacer(Modifier.width(2.dp))
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(20.dp)
                .background(Color.White.copy(alpha = 0.14f)),
        )
        Spacer(Modifier.width(2.dp))
        YouTubeMusicBadge(modifier = Modifier.size(22.dp))
        GreenCheckGlyph(modifier = Modifier.size(10.dp))
        Text(
            text = "YTM",
            color = OrpheusColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Spacer(Modifier.width(2.dp))
        Text(
            text = "♥×2",
            color = OrpheusColors.AccentCoral,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun PartialNotFoundPillContent(phase: DoubleLikePhase.PartialNotFound) {
    val activeLocale = androidx.core.os.ConfigurationCompat.getLocales(
        androidx.compose.ui.platform.LocalConfiguration.current
    )[0] ?: androidx.compose.ui.text.intl.Locale.current.platformLocale
    val isRu = activeLocale.language.equals("ru", ignoreCase = true)
    if (phase.writeFailed) {
        Text(
            text = partialNotFoundWriteFailedText(phase.isUnlike, isRu),
            color = Color(0xFFFBBF24),
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        return
    }
    val nativeLabel = serviceDisplayName(phase.nativeService)
    val partnerLabel = serviceDisplayName(phase.partnerService)
    val labelText = if (phase.isUnlike) {
        partialNotFoundUnlikeText(nativeLabel, partnerLabel, isRu)
    } else {
        stringResource(R.string.double_like_partial_not_found, nativeLabel, partnerLabel)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        ServiceInlineIcon(service = phase.nativeService, size = 22.dp)
        if (phase.isUnlike) {
            OutlinedHeartIcon(
                color = Color(0xFF8C95AA),
                modifier = Modifier.size(13.dp),
            )
        } else {
            GreenCheckGlyph(modifier = Modifier.size(10.dp))
        }
        Text(
            text = labelText,
            color = if (phase.isUnlike) Color(0xFFC8D0E4) else Color(0xFFE2E8F4),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal fun partialNotFoundWriteFailedText(isUnlike: Boolean, isRussian: Boolean): String = when {
    isUnlike && isRussian -> "Не удалось снять лайк в обоих сервисах"
    isUnlike -> "Couldn't remove like in both services"
    isRussian -> "Не удалось подтвердить изменение в обоих сервисах"
    else -> "Couldn't confirm change in both services"
}

internal fun partialNotFoundUnlikeText(nativeLabel: String, partnerLabel: String, isRussian: Boolean): String =
    if (isRussian) "$nativeLabel: снято · не найдено в $partnerLabel"
    else "$nativeLabel removed · not found in $partnerLabel"

@Composable
private fun DualUnlikedPillContent() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        OutlinedHeartIcon(
            color = Color(0xFF8C95AA),
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = stringResource(R.string.double_like_unliked_both),
            color = Color(0xFFC8D0E4),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FloatingMiniHearts(centerX: Float, topY: Float) {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        progress.snapTo(0f)
        progress.animateTo(1f, tween(durationMillis = 850, easing = LinearEasing))
    }
    val density = LocalDensity.current
    val p = progress.value
    val alpha = (1f - ((p - 0.55f) / 0.45f).coerceIn(0f, 1f)).coerceIn(0f, 1f)

    data class HeartParticle(val dxDp: Float, val baseRiseDp: Float, val maxRiseDp: Float, val sizeDp: Float, val color: Color)
    val particles = remember {
        listOf(
            HeartParticle(-22f, 8f, 34f, 9f, Color(0xFF1DB954)),
            HeartParticle(14f, 12f, 42f, 10.5f, Color(0xFFFF0033)),
            HeartParticle(-2f, 4f, 28f, 8.5f, OrpheusColors.AccentCoral),
        )
    }

    particles.forEach { pt ->
        val xPx = centerX + with(density) { pt.dxDp.dp.toPx() }
        val riseDp = pt.baseRiseDp + (pt.maxRiseDp - pt.baseRiseDp) * p
        val yPx = topY - with(density) { riseDp.dp.toPx() }
        HeartGlyph(
            color = pt.color.copy(alpha = alpha * 0.9f),
            modifier = Modifier
                .offset { IntOffset(xPx.roundToInt(), yPx.roundToInt()) }
                .size(pt.sizeDp.dp),
        )
    }
}

@Composable
private fun GreenCheckGlyph(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val path = Path().apply {
            moveTo(size.width * 0.10f, size.height * 0.54f)
            lineTo(size.width * 0.40f, size.height * 0.84f)
            lineTo(size.width * 0.92f, size.height * 0.20f)
        }
        drawPath(
            path = path,
            color = Color(0xFF4ADE80),
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun OutlinedHeartIcon(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.50f, h * 0.90f)
            cubicTo(w * 0.12f, h * 0.62f, w * 0.04f, h * 0.36f, w * 0.04f, h * 0.30f)
            cubicTo(w * 0.04f, h * 0.14f, w * 0.16f, h * 0.05f, w * 0.30f, h * 0.05f)
            cubicTo(w * 0.40f, h * 0.05f, w * 0.47f, h * 0.11f, w * 0.50f, h * 0.19f)
            cubicTo(w * 0.53f, h * 0.11f, w * 0.60f, h * 0.05f, w * 0.70f, h * 0.05f)
            cubicTo(w * 0.84f, h * 0.05f, w * 0.96f, h * 0.14f, w * 0.96f, h * 0.30f)
            cubicTo(w * 0.96f, h * 0.36f, w * 0.88f, h * 0.62f, w * 0.50f, h * 0.90f)
            close()
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

private fun serviceDisplayName(service: ServiceSource): String = when (service) {
    ServiceSource.SPOTIFY -> "Spotify"
    ServiceSource.YTM -> "YTM"
}
