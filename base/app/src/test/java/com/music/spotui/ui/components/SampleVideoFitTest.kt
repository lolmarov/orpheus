package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Geometry for the Samples TextureView: ExoPlayer reports coded size plus
 * `pixelWidthHeightRatio`; the view must be sized to that display aspect and contained inside
 * the screen without stretching or cropping.
 */
class SampleVideoFitTest {
    @Test fun aspectUsesPixelWidthHeightRatio() {
        assertEquals(16f / 9f, SampleVideoGeometry.aspectRatio(1920, 1080, 1f)!!, 0.0001f)
        // Anamorphic 720x480 with PAR 4:3 displays as 2:1.
        assertEquals(2f, SampleVideoGeometry.aspectRatio(720, 480, 4f / 3f)!!, 0.0001f)
    }

    @Test fun invalidVideoSizeGivesNoAspect() {
        assertNull(SampleVideoGeometry.aspectRatio(0, 480, 1f))
        assertNull(SampleVideoGeometry.aspectRatio(720, 0, 1f))
        assertNull(SampleVideoGeometry.aspectRatio(720, 480, 0f))
        assertNull(SampleVideoGeometry.aspectRatio(720, 480, Float.NaN))
        assertNull(SampleVideoGeometry.aspectRatio(720, 480, -1f))
    }

    @Test fun wideVideoUsesFullWidthWhenHeightAllows() {
        val fit = SampleVideoGeometry.fitContain(400f, 800f, 16f / 9f)
        assertEquals(400f, fit.width, 0.01f)
        assertEquals(225f, fit.height, 0.01f)
    }

    @Test fun heightLimitedVideoFitsWithoutCropping() {
        val fit = SampleVideoGeometry.fitContain(400f, 200f, 16f / 9f)
        assertEquals(200f, fit.height, 0.01f)
        assertEquals(200f * 16f / 9f, fit.width, 0.01f)
        assertTrue(fit.width <= 400f)
    }

    @Test fun tallVideoKeepsItsAspectInsideTheSlot() {
        val fit = SampleVideoGeometry.fitContain(400f, 800f, 9f / 16f)
        assertEquals(400f, fit.width, 0.01f)
        assertEquals(400f / (9f / 16f), fit.height, 0.01f)
        assertEquals(9f / 16f, fit.width / fit.height, 0.0001f)
        assertTrue(fit.height <= 800f)
    }

    @Test fun invalidContainerYieldsZeroSize() {
        val fit = SampleVideoGeometry.fitContain(0f, 800f, 16f / 9f)
        assertEquals(0f, fit.width, 0f)
        assertEquals(0f, fit.height, 0f)
    }
}
