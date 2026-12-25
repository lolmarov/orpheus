package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression guard for the player's `qualityCaption` row: while the stream source label is not
 * known yet the row must still occupy the same height, so the title and artist above it never
 * jump when "Поток · OPUS" appears. The reservation must follow the system font scale.
 */
class QualityCaptionGeometryTest {
    @Test fun missingSourceKeepsTheSameReservedHeight() {
        val loading = qualityCaptionRowHeightDp(fontScale = 1f, prefShown = true, hasSource = false)
        val loaded = qualityCaptionRowHeightDp(fontScale = 1f, prefShown = true, hasSource = true)
        assertTrue(loading > 0f)
        assertEquals(loaded, loading, 0f)
    }

    @Test fun reservedHeightScalesWithFontScale() {
        assertEquals(14f, qualityCaptionRowHeightDp(1f, prefShown = true, hasSource = false), 0.001f)
        assertEquals(21f, qualityCaptionRowHeightDp(1.5f, prefShown = true, hasSource = false), 0.001f)
        assertEquals(28f, qualityCaptionRowHeightDp(2f, prefShown = true, hasSource = true), 0.001f)
    }

    @Test fun hiddenPreferenceReservesNoSpace() {
        assertEquals(0f, qualityCaptionRowHeightDp(1f, prefShown = false, hasSource = false), 0f)
        assertEquals(0f, qualityCaptionRowHeightDp(2f, prefShown = false, hasSource = true), 0f)
    }

    @Test fun invalidFontScaleFallsBackToDefault() {
        assertEquals(14f, qualityCaptionRowHeightDp(Float.NaN, prefShown = true, hasSource = false), 0.001f)
        assertEquals(14f, qualityCaptionRowHeightDp(0f, prefShown = true, hasSource = false), 0.001f)
        assertEquals(14f, qualityCaptionRowHeightDp(-1f, prefShown = true, hasSource = false), 0.001f)
    }
}
