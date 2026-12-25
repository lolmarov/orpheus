package com.music.spotui.ui.components

import app.myspoti.engine.R

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Pure monotonic drag calculation in stationary container coordinates. */
internal fun computeSwipeOffset(
    currentX: Float,
    startX: Float,
    rightOnly: Boolean,
    maxDrag: Float,
): Float = (currentX - startX).coerceIn(if (rightOnly) 0f else -maxDrag, maxDrag)

/**
 * Spotify's gesture: swipe a song row sideways to add it to the queue. The gesture
 * detector lives on the OUTER stationary Box while only the INNER content layer
 * translates — preventing local-coordinate feedback oscillation / text jitter.
 */
@Composable
fun SwipeToQueue(
    song: SongsModel,
    modifier: Modifier = Modifier,
    rightOnly: Boolean = false,
    rowBackground: Color = com.music.spotui.ui.theme.AppBackground,
    content: @Composable () -> Unit,
) {
    SwipeToQueueCore(
        songKey = "${song.id}|${song.url}",
        modifier = modifier,
        rightOnly = rightOnly,
        rowBackground = rowBackground,
        onQueue = {
            com.music.spotui.di.SongPlayer.addToQueue(song)
        },
        content = content,
    )
}

@Composable
internal fun SwipeToQueueCore(
    songKey: String,
    modifier: Modifier = Modifier,
    rightOnly: Boolean = false,
    rowBackground: Color = com.music.spotui.ui.theme.AppBackground,
    onQueue: () -> Boolean,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    val maxDrag = threshold * 1.4f
    val animOffset = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var armed by remember { mutableStateOf(false) }
    val displayOffset = if (dragging) dragOffset else animOffset.value
    val iconTint = if (com.music.spotui.data.preferences.AppModePref.mode == com.music.spotui.data.preferences.AppMode.HUB) {
        Color.White
    } else {
        Color.Black
    }

    // Gesture detector stays on the stationary outer Box so coordinates never shift under the finger.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(songKey, rightOnly, threshold, maxDrag) {
                val slop = viewConfiguration.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var dragStarted = false
                    var released = false
                    var triggered = false
                    var startX = down.position.x
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Main)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) {
                                if (dragStarted) {
                                    released = true
                                    val shouldQueue = !triggered && !change.isConsumed && armed
                                    if (shouldQueue) {
                                        triggered = true
                                        if (onQueue()) {
                                            android.widget.Toast.makeText(
                                                context,
                                                context.getString(R.string.snackbar_added_to_queue),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                        }
                                    }
                                    val releaseFrom = dragOffset
                                    armed = false
                                    dragging = false
                                    dragOffset = 0f
                                    settleJob?.cancel()
                                    settleJob = scope.launch {
                                        animOffset.snapTo(releaseFrom)
                                        animOffset.animateTo(0f, spring())
                                    }
                                }
                                break
                            }
                            if (!dragStarted) {
                                if (change.isConsumed) break
                                val totalDx = change.position.x - down.position.x
                                val totalDy = change.position.y - down.position.y
                                if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) break
                                if (rightOnly && totalDx < -slop && abs(totalDx) > abs(totalDy)) break
                                val crossed = if (rightOnly) totalDx > slop else abs(totalDx) > slop
                                if (crossed && abs(totalDx) > abs(totalDy)) {
                                    dragStarted = true
                                    settleJob?.cancel()
                                    startX = change.position.x
                                    dragOffset = 0f
                                    dragging = true
                                    change.consume()
                                }
                            } else {
                                change.consume()
                                val target = computeSwipeOffset(change.position.x, startX, rightOnly, maxDrag)
                                dragOffset = target
                                val nowArmed = if (rightOnly) target >= threshold else abs(target) >= threshold
                                if (nowArmed && !armed) {
                                    haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                }
                                armed = nowArmed
                            }
                        }
                    } finally {
                        if (dragStarted && !released) {
                            val cancelFrom = dragOffset
                            armed = false
                            dragging = false
                            dragOffset = 0f
                            settleJob?.cancel()
                            settleJob = scope.launch {
                                animOffset.snapTo(cancelFrom)
                                animOffset.animateTo(0f, spring())
                            }
                        }
                    }
                }
            },
    ) {
        if (displayOffset != 0f) {
            Box(
                contentAlignment = if (displayOffset > 0f) Alignment.CenterStart else Alignment.CenterEnd,
                modifier = Modifier
                    .matchParentSize()
                    .background(if (armed) com.music.spotui.ui.theme.AppAccent else com.music.spotui.ui.theme.AppAccent.copy(alpha = 0.6f)),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.PlaylistAdd,
                    contentDescription = stringResource(R.string.add_to_queue_action_content_description),
                    tint = iconTint,
                    modifier = Modifier.padding(horizontal = 24.dp).size(26.dp),
                )
            }
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(displayOffset.roundToInt(), 0) }
                .background(rowBackground),
        ) {
            content()
        }
    }
}
