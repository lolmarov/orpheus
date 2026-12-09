package com.music.spotui.ui.components

import app.myspoti.engine.R

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Spotify's gesture: swipe a song row sideways to add it to the queue. The row
 * follows the finger over a green strip, ticks once with a vibration when it
 * passes the threshold, adds the song ONCE on release, then springs back.
 */
@Composable
fun SwipeToQueue(
    song: SongsModel,
    modifier: Modifier = Modifier,
    rightOnly: Boolean = false,
    rowBackground: Color = com.music.spotui.ui.theme.AppBackground,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    val maxDrag = threshold * 1.4f
    val offset = remember { Animatable(0f) }
    var armed by remember { mutableStateOf(false) }
    val iconTint = if (com.music.spotui.data.preferences.AppModePref.mode == com.music.spotui.data.preferences.AppMode.HUB) {
        Color.White
    } else {
        Color.Black
    }

    Box(modifier = modifier.fillMaxWidth()) {
        if (offset.value != 0f) {
            Box(
                contentAlignment = if (offset.value > 0) Alignment.CenterStart else Alignment.CenterEnd,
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
                .offset { IntOffset(offset.value.roundToInt(), 0) }
                .background(rowBackground)
                .pointerInput(song.id, song.url, rightOnly) {
                    if (rightOnly) {
                        val slop = viewConfiguration.touchSlop
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            var dragStarted = false
                            var released = false
                            var prevX = down.position.x
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        if (dragStarted) {
                                            released = true
                                            if (armed && com.music.spotui.di.SongPlayer.addToQueue(song)) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    context.getString(R.string.snackbar_added_to_queue),
                                                    android.widget.Toast.LENGTH_SHORT,
                                                ).show()
                                            }
                                            armed = false
                                            scope.launch { offset.animateTo(0f, spring()) }
                                        }
                                        break
                                    }
                                    if (!dragStarted) {
                                        val totalDx = change.position.x - down.position.x
                                        val totalDy = change.position.y - down.position.y
                                        if (abs(totalDy) > slop && abs(totalDy) >= abs(totalDx)) break
                                        if (totalDx < -slop && abs(totalDx) > abs(totalDy)) break
                                        if (totalDx > slop && abs(totalDx) > abs(totalDy)) {
                                            dragStarted = true
                                            change.consume()
                                            val next = (offset.value + (totalDx - slop)).coerceIn(0f, maxDrag)
                                            scope.launch { offset.snapTo(next) }
                                            val nowArmed = next >= threshold
                                            if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                            armed = nowArmed
                                        }
                                    } else {
                                        change.consume()
                                        val dx = change.position.x - prevX
                                        val next = (offset.value + dx).coerceIn(0f, maxDrag)
                                        scope.launch { offset.snapTo(next) }
                                        val nowArmed = next >= threshold
                                        if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                        armed = nowArmed
                                    }
                                    prevX = change.position.x
                                }
                            } finally {
                                if (dragStarted && !released) {
                                    armed = false
                                    scope.launch { offset.animateTo(0f, spring()) }
                                }
                            }
                        }
                    } else {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (armed && com.music.spotui.di.SongPlayer.addToQueue(song)) {
                                    android.widget.Toast.makeText(context, context.getString(R.string.snackbar_added_to_queue), android.widget.Toast.LENGTH_SHORT).show()
                                }
                                armed = false
                                scope.launch { offset.animateTo(0f, spring()) }
                            },
                            onDragCancel = {
                                armed = false
                                scope.launch { offset.animateTo(0f, spring()) }
                            },
                        ) { change, dx ->
                            change.consume()
                            val next = (offset.value + dx).coerceIn(-maxDrag, maxDrag)
                            scope.launch { offset.snapTo(next) }
                            val nowArmed = abs(next) >= threshold
                            if (nowArmed && !armed) haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                            armed = nowArmed
                        }
                    }
                },
        ) { content() }
    }
}
