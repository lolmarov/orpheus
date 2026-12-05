package com.music.spotui.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.rememberReduceMotion

/**
 * Three bars dancing on a dark plate, laid over a cover to mark the song that is playing.
 * The plate is a fixed square so only the bars move.
 */
@Composable
fun PlayingBars(modifier: Modifier = Modifier) {
    val reduceMotion = rememberReduceMotion()
    val barHeights = listOf(0.38f, 0.78f, 0.52f).mapIndexed { index, minimum ->
        if (reduceMotion) return@mapIndexed ({ minimum })
        val transition = rememberInfiniteTransition(label = "playing bar $index")
        val height = transition.animateFloat(
            initialValue = minimum,
            targetValue = 1f - (index * 0.12f),
            animationSpec = infiniteRepeatable(
                animation = keyframes {
                    durationMillis = 520 + index * 130
                    minimum at 0
                    1f at (260 + index * 50)
                    minimum at durationMillis
                },
                repeatMode = RepeatMode.Reverse,
            ),
            label = "playing bar height $index",
        )
        ({ height.value })
    }
    Box(
        modifier = modifier
            .size(24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(Color.Black.copy(alpha = 0.52f)),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.height(14.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            barHeights.forEach { height ->
                Box(
                    Modifier
                        .width(3.dp)
                        .height(14.dp)
                        .drawBehind {
                            val barHeight = size.height * height()
                            drawRoundRect(
                                color = Color.White,
                                topLeft = Offset(0f, size.height - barHeight),
                                size = Size(size.width, barHeight),
                                cornerRadius = CornerRadius(2.dp.toPx()),
                            )
                        },
                )
            }
        }
    }
}
