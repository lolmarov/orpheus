package com.music.spotui.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.dp

/**
 * Vector Orpheus lyre mark imported directly from `assets/orpheus-logo.svg`.
 * The brand gradient (#FF9052 -> #FF4569 -> #CA24A5) is strictly restricted to the lyre strokes.
 */
@Composable
fun OrpheusLyreMark(
    modifier: Modifier = Modifier.size(24.dp),
    strokeWidth: Float = 28f,
) {
    val paths = remember { buildOrpheusLyrePaths() }
    val brush = remember {
        Brush.linearGradient(
            colorStops = arrayOf(
                0.0f to Color(0xFFFF9052),
                0.48f to Color(0xFFFF4569),
                1.0f to Color(0xFFCA24A5),
            ),
            start = Offset(108f, 104f),
            end = Offset(404f, 408f),
        )
    }
    Canvas(modifier = modifier) {
        val sx = size.width / 512f
        val sy = size.height / 512f
        val stroke = Stroke(width = strokeWidth, cap = StrokeCap.Round, join = StrokeJoin.Round)
        withTransform({ scale(sx, sy, pivot = Offset.Zero) }) {
            for (path in paths) {
                drawPath(path = path, brush = brush, style = stroke)
            }
        }
    }
}

private fun buildOrpheusLyrePaths(): List<Path> = listOf(
    // Outer lyre U-frame
    Path().apply {
        moveTo(164f, 136f)
        cubicTo(164f, 190f, 126f, 238f, 124f, 294f)
        cubicTo(122f, 358f, 174f, 406f, 256f, 406f)
        cubicTo(338f, 406f, 390f, 358f, 388f, 294f)
        cubicTo(386f, 238f, 348f, 190f, 348f, 136f)
    },
    // Left scroll & upper inner rail
    Path().apply {
        moveTo(149f, 162f)
        cubicTo(124f, 164f, 118f, 138f, 130f, 119f)
        cubicTo(144f, 99f, 176f, 103f, 189f, 128f)
        cubicTo(203f, 155f, 193f, 198f, 174f, 236f)
        cubicTo(169f, 246f, 165f, 254f, 163f, 261f)
    },
    // Right scroll & upper inner rail
    Path().apply {
        moveTo(363f, 162f)
        cubicTo(388f, 164f, 394f, 138f, 382f, 119f)
        cubicTo(368f, 99f, 336f, 103f, 323f, 128f)
        cubicTo(309f, 155f, 319f, 198f, 338f, 236f)
        cubicTo(342f, 243f, 344f, 247f, 345f, 249f)
    },
    // Lower inner U-rail
    Path().apply {
        moveTo(162f, 296f)
        cubicTo(164f, 342f, 202f, 372f, 256f, 372f)
        cubicTo(310f, 372f, 348f, 342f, 350f, 288f)
    },
    // Center audio waveform
    Path().apply {
        moveTo(129f, 325f)
        cubicTo(132f, 300f, 150f, 279f, 176f, 277f)
        cubicTo(193f, 275f, 201f, 267f, 207f, 244f)
        cubicTo(214f, 218f, 222f, 218f, 228f, 253f)
        cubicTo(234f, 292f, 240f, 315f, 245f, 294f)
        cubicTo(251f, 257f, 252f, 169f, 256f, 169f)
        cubicTo(260f, 169f, 262f, 264f, 268f, 304f)
        cubicTo(273f, 333f, 280f, 328f, 286f, 286f)
        cubicTo(292f, 240f, 299f, 218f, 305f, 246f)
        cubicTo(311f, 274f, 318f, 290f, 326f, 276f)
        cubicTo(337f, 257f, 349f, 249f, 362f, 256f)
        cubicTo(374f, 262f, 383f, 274f, 387f, 288f)
    },
)

/** Authentic YouTube Music circular icon (red outer disc, white concentric inner ring, white Play triangle). */
@Composable
fun YouTubeMusicBadge(modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val d = size.minDimension
        drawCircle(color = Color(0xFFFF0000))
        drawCircle(
            color = Color.White,
            radius = d * 0.29f,
            style = Stroke(width = (d * 0.058f).coerceAtLeast(1.1f)),
        )
        val tri = Path().apply {
            moveTo(w * 0.43f, h * 0.36f)
            lineTo(w * 0.66f, h * 0.50f)
            lineTo(w * 0.43f, h * 0.64f)
            close()
        }
        drawPath(tri, color = Color.White)
    }
}

/** Compact Spotify badge icon for the floating mode switcher. */
@Composable
fun SpotifyBadge(modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        drawCircle(color = OrpheusColors.SpotifyBrand)
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = w * 0.11f, cap = StrokeCap.Round)
        val p1 = Path().apply {
            moveTo(w * 0.24f, h * 0.37f)
            quadraticTo(w * 0.50f, h * 0.24f, w * 0.76f, h * 0.37f)
        }
        val p2 = Path().apply {
            moveTo(w * 0.28f, h * 0.53f)
            quadraticTo(w * 0.50f, h * 0.43f, w * 0.72f, h * 0.53f)
        }
        val p3 = Path().apply {
            moveTo(w * 0.33f, h * 0.68f)
            quadraticTo(w * 0.50f, h * 0.61f, w * 0.67f, h * 0.68f)
        }
        drawPath(p1, color = OrpheusColors.Background, style = stroke)
        drawPath(p2, color = OrpheusColors.Background, style = stroke)
        drawPath(p3, color = OrpheusColors.Background, style = stroke)
    }
}
