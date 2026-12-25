package com.music.spotui.ui.components

import androidx.compose.foundation.basicMarquee
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import com.music.spotui.ui.look.rememberReduceMotion

/**
 * Scrolls a one-line title that is wider than its room instead of cutting it with "…": a pause
 * at the start, then a gentle crawl. For the main titles of headers, bars and players, never
 * for the lines of a list.
 *
 * The line keeps the size it had with the ellipsis (the marquee measures the text unbounded but
 * reports the width it was given, and clips inside), so put it AFTER any `clickable` or padding
 * the title already had: the touch target does not grow, shrink or push its neighbours.
 * With "Remove animations" nothing scrolls and the ellipsis stays.
 *
 * @param iterations how many passes before it rests at the start; the players that stay up
 * for the whole song pass [Int.MAX_VALUE], a mini player or a bar scrolls once or twice per title.
 */
@Composable
fun Modifier.titleMarquee(enabled: Boolean = true, iterations: Int = 2): Modifier {
    if (!enabled || rememberReduceMotion()) return this
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (state != Lifecycle.State.RESUMED) return this
    var overflows by remember { mutableStateOf(false) }
    val fade = if (overflows) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val leftEdge = 6.dp.toPx().coerceAtMost(size.width * 0.08f)
                val rightEdge = 12.dp.toPx().coerceAtMost(size.width * 0.12f)
                if (size.width > leftEdge + rightEdge && leftEdge > 0f && rightEdge > 0f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            0f to Color.Transparent,
                            (leftEdge / size.width) to Color.Black,
                            (1f - rightEdge / size.width) to Color.Black,
                            1f to Color.Transparent,
                        ),
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
    } else Modifier
    return this
        .then(fade)
        .layout { measurable, constraints ->
            if (constraints.hasBoundedWidth) {
                val maxW = runCatching { measurable.maxIntrinsicWidth(constraints.maxHeight) }.getOrDefault(0)
                val next = maxW > constraints.maxWidth
                if (overflows != next) overflows = next
            }
            val placeable = measurable.measure(constraints)
            layout(placeable.width, placeable.height) {
                placeable.placeRelative(0, 0)
            }
        }
        .basicMarquee(iterations = iterations, repeatDelayMillis = 2_500, initialDelayMillis = 1_800, velocity = 28.dp)
}
