package com.music.spotui.ui.components

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniPlayerGlowTest {

    @Test
    fun `falls back to dark nocturnal tones when cover is absent`() {
        val (c0, c1, c2) = miniPlayerGlowColors(emptyList(), hasCover = false)
        assertTrue(c0.luminance() < 0.05f)
        assertTrue(c1.luminance() < 0.05f)
        assertTrue(c2.luminance() < 0.05f)
        assertNotEquals(c0, c1)
    }

    @Test
    fun `blends bright cover swatches with deep base to preserve white text contrast`() {
        val brightSwatches = listOf(Color(0xFFFFE57F), Color(0xFF80D8FF), Color(0xFFFF80AB))
        val (c0, c1, c2) = miniPlayerGlowColors(brightSwatches, hasCover = true)

        assertNotEquals(HUB_MINI_PLAYER_BASE, c0)
        assertNotEquals(c0, c1)
        assertNotEquals(c1, c2)
        // Blended toward #0F1016 so luminance stays dark enough for crisp white labels
        assertTrue("c0 luminance=${c0.luminance()}", c0.luminance() < 0.30f)
        assertTrue("c1 luminance=${c1.luminance()}", c1.luminance() < 0.30f)
        assertTrue("c2 luminance=${c2.luminance()}", c2.luminance() < 0.30f)
    }

    @Test
    fun `expands single extracted color cleanly across all three glow slots`() {
        val single = listOf(Color(0xFF1ED760))
        val (c0, c1, c2) = miniPlayerGlowColors(single, hasCover = true)
        assertEquals(c0.red > 0f, true)
        assertTrue(c0.green > c1.green)
        assertTrue(c1.green > c2.green)
    }

    @Test
    fun `glassStageGlowColors preserves vivid swatches unlike dark-blended frosted pill`() {
        val cyan = Color(0xFF0EA5E9)
        val indigo = Color(0xFF4F46E5)
        val (stage0, stage1) = glassStageGlowColors(listOf(cyan, indigo), hasCover = true)
        assertEquals(cyan, stage0)
        assertEquals(indigo, stage1)

        val (pill0, _, _) = miniPlayerGlowColors(listOf(cyan, indigo), hasCover = true)
        assertNotEquals(pill0, stage0)

        val (fallback0, fallback1) = glassStageGlowColors(emptyList(), hasCover = false)
        assertNotEquals(fallback0, fallback1)

        val (single0, single1) = glassStageGlowColors(listOf(cyan), hasCover = true)
        assertEquals(cyan, single0)
        assertEquals(cyan, single1)
    }
}
