package com.music.spotui.video

import com.music.spotui.ai.AiDjSessionController
import com.music.spotui.ai.OrbitalAlbumArt
import com.music.spotui.data.DataSaverGlide
import com.music.spotui.extensions.AudioRoute
import com.music.spotui.extensions.NoAudioException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException

class RegexAndP0SafetyTest {

    @Test
    fun musicVideoMatchInitializesAndMatchesRealTracksWithoutIcuBraceErrors() {
        val birdbrain = listOf(
            MusicVideoMatch.Entry(
                name = "Jamie Paige - BIRDBRAIN (feat. OK Glass / Kasane Teto) {Official Music Video}",
                uploader = "Jamie Paige",
                durationSec = 242,
            ),
        )
        assertEquals(listOf(0), MusicVideoMatch.rank("BIRDBRAIN", "Jamie Paige", 242_000L, birdbrain))

        val phantom = listOf(
            MusicVideoMatch.Entry(
                name = "Dawid Podsiadło - Phantom Liberty (Official Music Video)",
                uploader = "Dawid Podsiadło",
                durationSec = 319,
            ),
        )
        assertEquals(listOf(0), MusicVideoMatch.rank("Phantom Liberty", "Dawid Podsiadło", 319_000L, phantom))
    }

    @Test
    fun allSimpleRegexLiteralsAvoidUnescapedCurlyBracesOutsideQuantifiers() {
        // Android ICU PatternNative rejects unescaped literal '{' or '}' outside character classes
        // and valid quantifiers ({n}, {n,}, {n,m}). Scan all Regex("...") / Regex("""...""") literals.
        val root = generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "app/src/main/java").isDirectory }
            ?: return
        val violations = mutableListOf<String>()
        val simpleRegexCall = Regex("""Regex\("([^"\\]*(?:\\.[^"\\]*)*)"|Regex\(""" + "\"\"\"([^\"]*)\"\"\"")
        val quantifier = Regex("""\{\d+(?:,\d*)?\}""")
        val unicodeProperty = Regex("""\\{1,2}[pP]\{[A-Za-z0-9_=.-]+\}""")

        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" && !it.path.contains("${File.separator}test${File.separator}") }
            .forEach { file ->
                val text = file.readText()
                simpleRegexCall.findAll(text).forEach { m ->
                    val pattern = m.groupValues[1].ifEmpty { m.groupValues[2] }
                    if (pattern.contains('$')) return@forEach // interpolated templates checked dynamically
                    var i = 0
                    var inClass = false
                    while (i < pattern.length) {
                        val propMatch = if (!inClass) unicodeProperty.matchAt(pattern, i) else null
                        if (propMatch != null) {
                            i = propMatch.range.last + 1
                            continue
                        }
                        val c = pattern[i]
                        if (c == '\\') {
                            i += 2
                            continue
                        }
                        if (c == '[' && !inClass) {
                            inClass = true
                            i++
                            continue
                        }
                        if (c == ']' && inClass) {
                            inClass = false
                            i++
                            continue
                        }
                        if (!inClass && (c == '{' || c == '}')) {
                            val qMatch = if (c == '{') quantifier.matchAt(pattern, i) else null
                            if (qMatch != null) {
                                i = qMatch.range.last + 1
                                continue
                            }
                            violations += "${file.name}: unescaped '$c' in regex: $pattern"
                        }
                        i++
                    }
                }
            }
        assertTrue("Found ICU-unsafe regex braces:\n${violations.joinToString("\n")}", violations.isEmpty())
    }

    @Test
    fun ytmAudioRouteErrorsReportYtMusicInsteadOfExtensions() {
        try {
            AudioRoute.openStream<Unit>(
                ask = { null },
                open = { },
                status = { null },
                sourceLabel = "YT Music",
            )
            fail("Expected NoAudioException")
        } catch (e: NoAudioException) {
            assertTrue(e.message.orEmpty().contains("YT Music"))
            assertFalse(e.message.orEmpty().contains("extension"))
        }
    }

    @Test
    fun ytLetterboxTrimDetectsOnlyLegacy43BarsAndPreservesSqpOrNonLetterboxedArt() {
        assertTrue(DataSaverGlide.YtLetterboxTrim.isLegacy43YtThumbUrl("https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg"))
        assertTrue(DataSaverGlide.YtLetterboxTrim.isLegacy43YtThumbUrl("https://i.ytimg.com/vi/abcDEF12345/sddefault.jpg"))
        assertFalse(DataSaverGlide.YtLetterboxTrim.isLegacy43YtThumbUrl("https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg?sqp=-oaymwEcCPYBEIoBSFXyq4qpAw4IARUAAIhCGAFwAcABBg==&rs=123"))
        assertFalse(DataSaverGlide.YtLetterboxTrim.isLegacy43YtThumbUrl("https://lh3.googleusercontent.com/xyz=w600-h600-l90-rj"))

        // 480x360 with black bars top/bottom (12.5%) and bright middle -> detects ~270px crop
        val letterboxed = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(480, 360) { _, y ->
            if (y < 45 || y >= 315) 6 else 180
        }
        assertNotNull(letterboxed)
        assertEquals(45, letterboxed!!.first)
        assertEquals(315, letterboxed.second)

        // Real bright 4:3 image (no dark top/bottom bands) -> never cropped
        assertNull(DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(480, 360) { _, _ -> 140 })

        // Square cover -> never cropped
        assertNull(DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(600, 600) { _, y -> if (y < 60) 0 else 200 })
    }

    @Test
    fun aiDjIdeaMatchesRelatedArtistCoverInsteadOfUnrelatedIndex() {
        val covers = listOf(
            OrbitalAlbumArt("k1", "Flower In A Hurricane", "Justice, Tame Impala", "https://cover/justice"),
            OrbitalAlbumArt("k2", "Miku", "Hatsune Miku, Cuntsniffer", "https://cover/miku"),
        )
        assertEquals("https://cover/miku", AiDjSessionController.matchCoverForArtists(listOf("Hatsune Miku", "Cuntsniffer"), covers))
        assertEquals("", AiDjSessionController.matchCoverForArtists(listOf("Unknown Artist"), covers))
    }
}
