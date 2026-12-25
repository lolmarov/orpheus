package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the portrait clip overlay: a 4:3 poster used to be squeezed into the video's 16:9
 * frame (letterboxed with empty side edges + a border). Now the poster is its own layer fitted in its
 * own original proportions across the whole available parent area, while the video surface geometry
 * stays tied to the video's own aspect ratio only.
 */
class PortraitClipPosterGeometryTest {
    private val parentW = 360f
    private val parentH = 400f

    @Test
    fun posterKeepsOriginalAspectAndIsNotSqueezedIntoVideoFrame() {
        val video = portraitClipBounds(parentW, parentH, 16f / 9f)
        val poster = portraitPosterBounds(parentW, parentH, 4f / 3f)

        // The video surface stays on the video's own 16:9 aspect.
        assertEquals(16f / 9f, video.width / video.height, 1e-3f)
        // The poster uses its own 4:3 aspect, not the video's.
        assertEquals(4f / 3f, poster.width / poster.height, 1e-3f)
        // The 4:3 poster fills more vertical space than the 16:9 frame would (no empty side bands).
        assertTrue(poster.height > video.height + 1f)
        // It still fits inside the parent and touches at least one parent edge (whole available area).
        assertTrue(poster.width <= parentW + 1e-3f && poster.height <= parentH + 1e-3f)
        assertTrue(poster.width >= parentW - 1e-3f || poster.height >= parentH - 1e-3f)
    }

    @Test
    fun videoGeometryDoesNotDependOnPoster() {
        val video169 = portraitClipBounds(parentW, parentH, 16f / 9f)
        // Changing the poster's ratio must never alter the video bounds.
        for (posterRatio in listOf(4f / 3f, 1f, 9f / 16f, 2.4f)) {
            val poster = portraitPosterBounds(parentW, parentH, posterRatio)
            assertEquals(posterRatio, poster.width / poster.height, 1e-3f)
            val videoAgain = portraitClipBounds(parentW, parentH, 16f / 9f)
            assertEquals(video169.width, videoAgain.width, 1e-3f)
            assertEquals(video169.height, videoAgain.height, 1e-3f)
        }
    }

    @Test
    fun posterHandlesFallbackRatio() {
        // Unknown/invalid poster aspect falls back to a sane 16:9 rather than producing NaN.
        assertEquals(16f / 9f, portraitPosterBounds(parentW, parentH, Float.NaN).let { it.width / it.height }, 1e-3f)
        assertEquals(16f / 9f, portraitPosterBounds(parentW, parentH, 0f).let { it.width / it.height }, 1e-3f)
        // Degenerate parent collapses to zero instead of NaN.
        val empty = portraitPosterBounds(0f, parentH, 4f / 3f)
        assertEquals(0f, empty.width, 0f)
        assertEquals(0f, empty.height, 0f)
    }
}
