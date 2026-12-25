package com.music.spotui.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.myspoti.engine.R
import com.music.spotui.data.preferences.ScaleScrubberGeometry
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Approved "C · Шкала" player scrubber (`docs/design/player-options/index.html#player`).
 *
 * - Ruler ticks: 2 dp wide, 9 dp minor / 19 dp major, stable across track changes.
 * - Real buffer tint (`#9C8FA1`) is drawn ONLY when [bufferedFraction] returns a known non-null value.
 * - Smooth continuous white pin (3×29 dp idle → 5×37 dp while dragging) with 2 dp dark halo.
 * - Floating white time bubble above the finger while dragging, clamped inside track bounds.
 * - Unified gesture: single seek on release, zero seeks on cancel or track change mid-drag.
 */
@Composable
fun OrpheusScaleScrubber(
    fraction: () -> Float,
    durationMs: () -> Long,
    onDrag: (Float) -> Unit,
    onRelease: () -> Unit,
    modifier: Modifier = Modifier,
    onCancel: () -> Unit = {},
    bufferedFraction: () -> Float? = { null },
    trackKey: Any? = null,
    enabled: Boolean = true,
    playedColor: Color = Color(0xFFFF7586),
    bufferedColor: Color = Color(0xFFD6CEE0),
    headColor: Color = Color.White,
    unplayedColor: Color = Color(0xFF3B3545),
    haloColor: Color = Color(0xFF19151F),
    mixZone: () -> ClosedFloatingPointRange<Float>? = { null },
) {
    val density = LocalDensity.current
    var widthPx by remember { mutableFloatStateOf(1f) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val currentFraction by rememberUpdatedState(fraction)
    val currentDurationMs by rememberUpdatedState(durationMs)
    val currentBuffer by rememberUpdatedState(bufferedFraction)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnRelease by rememberUpdatedState(onRelease)
    val currentOnCancel by rememberUpdatedState(onCancel)

    // Cancel any in-flight drag when the track changes so releasing cannot seek the new track.
    LaunchedEffect(trackKey) {
        if (isDragging) {
            isDragging = false
            currentOnCancel()
        }
    }

    val pinWidthDp by animateDpAsState(
        targetValue = if (isDragging) 5.dp else 3.dp,
        animationSpec = tween(durationMillis = 150),
        label = "scalePinWidth",
    )
    val pinHeightDp by animateDpAsState(
        targetValue = if (isDragging) 37.dp else 29.dp,
        animationSpec = tween(durationMillis = 150),
        label = "scalePinHeight",
    )
    val bubbleAlpha by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
        label = "scaleBubbleAlpha",
    )
    val bubbleLiftDp by animateDpAsState(
        targetValue = if (isDragging) 0.dp else 6.dp,
        animationSpec = tween(durationMillis = 140),
        label = "scaleBubbleLift",
    )

    val trackWidthDp = remember(widthPx, density) { with(density) { widthPx.toDp().value } }
    val ticks = remember(trackWidthDp) { ScaleScrubberGeometry.buildLayout(trackWidthDp) }

    val seekDescription = stringResource(R.string.playback_seek_description)
    val semanticProgress = remember {
        derivedStateOf {
            val raw = if (isDragging) dragFraction else currentFraction()
            if (raw.isFinite()) (raw.coerceIn(0f, 1f) * 100f).roundToInt() / 100f else 0f
        }
    }
    val semanticStateText = remember {
        derivedStateOf {
            val d = currentDurationMs().coerceAtLeast(0L)
            if (d <= 0L) "0:00"
            else {
                val f = if (isDragging) dragFraction else currentFraction()
                val cur = ScaleScrubberGeometry.seekTargetMs(f, d)
                "${ScaleScrubberGeometry.formatFloorTime(cur)} / ${ScaleScrubberGeometry.formatFloorTime(d)}"
            }
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .onSizeChanged { widthPx = it.width.toFloat().coerceAtLeast(1f) }
            .semantics {
                contentDescription = seekDescription
                stateDescription = semanticStateText.value
                progressBarRangeInfo = ProgressBarRangeInfo(semanticProgress.value, 0f..1f)
                setProgress { requested ->
                    if (!enabled || !requested.isFinite()) return@setProgress false
                    val clamped = requested.coerceIn(0f, 1f)
                    currentOnDrag(clamped)
                    currentOnRelease()
                    true
                }
            }
            .pointerInput(enabled, trackKey) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Main)
                    val startFrac = (down.position.x / widthPx).coerceIn(0f, 1f)
                    down.consume()
                    isDragging = true
                    dragFraction = startFrac
                    currentOnDrag(startFrac)
                    val pointerId = down.id
                    var finished = false
                    try {
                        while (!finished) {
                            val event = awaitPointerEvent(pass = PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == pointerId }
                            if (change == null) {
                                // Pointer vanished without up -> cancel safely without seeking.
                                isDragging = false
                                currentOnCancel()
                                finished = true
                                break
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                val endFrac = (change.position.x / widthPx).coerceIn(0f, 1f)
                                change.consume()
                                dragFraction = endFrac
                                currentOnDrag(endFrac)
                                isDragging = false
                                currentOnRelease()
                                finished = true
                            } else if (change.isConsumed || !change.pressed) {
                                isDragging = false
                                currentOnCancel()
                                finished = true
                            } else {
                                if (abs(change.position.x - change.previousPosition.x) > 0f) {
                                    val moveFrac = (change.position.x / widthPx).coerceIn(0f, 1f)
                                    dragFraction = moveFrac
                                    currentOnDrag(moveFrac)
                                }
                                change.consume()
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        if (isDragging) {
                            isDragging = false
                            currentOnCancel()
                        }
                        throw e
                    }
                }
            },
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(),
        ) {
            val w = size.width
            val cy = size.height * 0.5f
            val rawPos = if (isDragging) dragFraction else currentFraction()
            val pos = if (rawPos.isFinite()) rawPos.coerceIn(0f, 1f) else 0f
            val realBuf = ScaleScrubberGeometry.sanitizeBufferFraction(currentBuffer())
            val zone = mixZone()

            val tickW = 2.dp.toPx().coerceAtMost(2.5f * density.density)
            val minorH = 9.dp.toPx()
            val majorH = 19.dp.toPx()
            val tickRadius = CornerRadius(tickW * 0.5f, tickW * 0.5f)
            val usableW = (w - tickW).coerceAtLeast(1f)

            for (tick in ticks) {
                val h = if (tick.major) majorH else minorH
                val x = (tick.fraction * usableW).coerceIn(0f, (w - tickW).coerceAtLeast(0f))
                val inMix = zone != null && tick.fraction in zone
                val color = when {
                    ScaleScrubberGeometry.isTickPassed(tick.fraction, pos) -> playedColor
                    inMix -> playedColor.copy(alpha = 0.52f)
                    ScaleScrubberGeometry.isTickBuffered(tick.fraction, realBuf) -> bufferedColor
                    else -> unplayedColor
                }
                drawRoundRect(
                    color = color,
                    topLeft = Offset(x, cy - h * 0.5f),
                    size = Size(tickW, h),
                    cornerRadius = tickRadius,
                )
            }

            val pinW = pinWidthDp.toPx()
            val pinH = pinHeightDp.toPx()
            val halo = 2.dp.toPx()
            val pinCenterX = (pos * w).coerceIn(pinW * 0.5f, (w - pinW * 0.5f).coerceAtLeast(pinW * 0.5f))
            val pinLeft = (pinCenterX - pinW * 0.5f).coerceIn(0f, (w - pinW).coerceAtLeast(0f))

            // Dark halo matching mockup `.c .pin { box-shadow: 0 0 0 2px #19151f }`
            drawRoundRect(
                color = haloColor,
                topLeft = Offset(pinLeft - halo, cy - pinH * 0.5f - halo),
                size = Size(pinW + halo * 2f, pinH + halo * 2f),
                cornerRadius = CornerRadius((pinW + halo * 2f) * 0.5f, (pinW + halo * 2f) * 0.5f),
            )
            drawRoundRect(
                color = headColor,
                topLeft = Offset(pinLeft, cy - pinH * 0.5f),
                size = Size(pinW, pinH),
                cornerRadius = CornerRadius(pinW * 0.5f, pinW * 0.5f),
            )
        }

        // Floating white drag time bubble above the ruler, clamped strictly inside track bounds.
        if (bubbleAlpha > 0.01f) {
            val bubbleW = with(density) { 64.dp.toPx() }
            val centerPx = ScaleScrubberGeometry.bubbleCenterX(dragFraction, widthPx, bubbleW)
            val offsetX = (centerPx - widthPx * 0.5f).roundToInt()
            val previewMs = ScaleScrubberGeometry.seekTargetMs(dragFraction, currentDurationMs().coerceAtLeast(0L))
            val label = ScaleScrubberGeometry.formatFloorTime(previewMs)
            val offsetY = with(density) { (-38.dp + bubbleLiftDp).roundToPx() }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.Center)
                    .offset { IntOffset(offsetX, offsetY) }
                    .graphicsLayer { alpha = bubbleAlpha }
                    .shadow(8.dp, RoundedCornerShape(9.dp))
                    .defaultMinSize(minWidth = 58.dp, minHeight = 31.dp)
                    .background(Color.White, RoundedCornerShape(9.dp))
                    .padding(horizontal = 8.dp),
            ) {
                Text(
                    text = label,
                    color = Color(0xFF19131A),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
        }
    }
}
