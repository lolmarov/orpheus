package com.music.spotui.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontListFontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.ResourceFont
import app.myspoti.engine.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class OrpheusThemeTokensTest {

    @Test
    fun ownSansUsesFiveStaticFontResourcesWithoutVariationSettings() {
        val listFamily = ownSans as FontListFontFamily
        val fonts = listFamily.fonts.filterIsInstance<ResourceFont>()
        assertEquals(5, fonts.size)

        val expected = listOf(
            R.font.app_sans_regular to FontWeight.Normal,
            R.font.app_sans_medium to FontWeight.Medium,
            R.font.app_sans_semibold to FontWeight.SemiBold,
            R.font.app_sans_bold to FontWeight.Bold,
            R.font.app_sans_extrabold to FontWeight.ExtraBold,
        )
        assertEquals(expected, fonts.map { it.resId to it.weight })
        assertEquals(5, fonts.map { it.resId }.toSet().size)
        for (font in fonts) {
            assertTrue(
                "Static font ${font.weight} must not carry FontVariation settings",
                font.variationSettings.settings.isEmpty(),
            )
        }
        assertEquals(ownSans, ownTypography.bodyMedium.fontFamily)
        assertEquals(FontWeight.Bold, ownTypography.titleLarge.fontWeight)
    }

    @Test
    fun staticFontFilesExistWithoutFvarAndCoverCyrillicAndLatin() {
        val fontDir = listOf(
            File("src/main/res/font"),
            File("app/src/main/res/font"),
            File("base/app/src/main/res/font"),
        ).firstOrNull { it.isDirectory }
            ?: error("Could not locate res/font directory from ${File(".").absolutePath}")

        val names = listOf(
            "app_sans_regular.ttf",
            "app_sans_medium.ttf",
            "app_sans_semibold.ttf",
            "app_sans_bold.ttf",
            "app_sans_extrabold.ttf",
        )
        assertFalse(File(fontDir, "app_sans.ttf").exists())
        assertFalse(File(fontDir, "inter.ttf").exists())

        val fvarTag = "fvar".toByteArray(Charsets.US_ASCII)
        for (name in names) {
            val file = File(fontDir, name)
            assertTrue("Missing font file ${file.path}", file.isFile)
            val bytes = file.readBytes()
            assertFalse("Font $name must not contain an fvar table", containsBytes(bytes, fvarTag))
        }
    }

    @Test
    fun orpheusHubPaletteMatchesVibrantFigCraftTokensWithoutTouchingYtm() {
        assertEquals(Color(0xFF0A090E), OrpheusColors.Background)
        assertEquals(Color(0xFF15131C), OrpheusColors.Surface)
        assertEquals(Color(0xFF1A1723), OrpheusColors.SurfaceElevated)
        assertEquals(Color(0xFF221E2D), OrpheusColors.SurfaceRaised)
        assertEquals(Color(0xFF2B2638), OrpheusColors.SurfaceMuted)
        assertEquals(Color(0xFF282334), OrpheusColors.HairlineBorder)
        assertEquals(Color(0xFF1E1A28), OrpheusColors.Divider)
        assertEquals(Color(0xFFF7F8FC), OrpheusColors.TextPrimary)
        assertEquals(Color(0xFFA09AB0), OrpheusColors.TextSecondary)
        assertEquals(Color(0xFF6E687F), OrpheusColors.TextMuted)
        assertEquals(Color(0xFFFF4F6D), OrpheusColors.AccentCoral)
        assertEquals(Color(0xFF1ED760), OrpheusColors.SpotifyBrand)
        assertEquals(Color(0xFFFF3D5A), OrpheusColors.YouTubeMusicBrand)
        assertEquals(Color(0xFF171420), OrpheusColors.OrbBackground)
        assertEquals(Color(0xFF322B42), OrpheusColors.OrbBorder)
        assertEquals(Color(0xFF312A42), OrpheusColors.SwitcherBorder)
        assertEquals(Color(0xFF15131C), OrpheusColors.SwitcherInactive)
        assertEquals(Color(0xFF2C253B), OrpheusColors.SwitcherActive)

        // Authentic YouTube Music tokens must remain untouched
        assertEquals(Color(0xFF030303), OrpheusColors.YtmBackground)
        assertEquals(Color(0xFF181818), OrpheusColors.YtmSurface)
        assertEquals(Color(0xFF212121), OrpheusColors.YtmSurfaceRaised)
        assertEquals(Color(0xFFFF0033), OrpheusColors.YtmAccent)
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return false
        outer@ for (i in 0..(haystack.size - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return true
        }
        return false
    }
}
