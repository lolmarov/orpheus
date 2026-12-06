package com.music.spotui.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherTest {

    @Test
    fun `matches exact and normalized feat plus brackets within 12s`() {
        val spotify = MatchableTrack(
            id = "sp1",
            title = "Borderline (feat. Kevin Parker) [Single Version]",
            artist = "Tame Impala, Kevin Parker",
            durationMs = 237_000L,
        )
        val ytmTopic = MatchableTrack(
            id = "yt1",
            title = "Borderline (Official Audio)",
            artist = "Tame Impala - Topic",
            durationMs = 248_000L, // +11s, inside ±12s tolerance
        )

        val matched = TrackMatcher.findBestMatch(spotify, listOf(ytmTopic))
        assertNotNull(matched)
        assertEquals("yt1", matched?.id)
    }

    @Test
    fun `matches diacritics and dollar-sign stylization`() {
        val src = MatchableTrack(
            id = "sp2",
            title = "Praise The Lord (Da Shine) (feat. Skepta)",
            artist = "A\$AP Rocky",
            durationMs = 205_000L,
        )
        val cand = MatchableTrack(
            id = "yt2",
            title = "Praise The Lord (Da Shine)",
            artist = "ASAP Rocky",
            durationMs = 206_000L,
        )
        assertEquals("yt2", TrackMatcher.findBestMatch(src, listOf(cand))?.id)
    }

    @Test
    fun `rejects duration drift over 12 seconds`() {
        val src = MatchableTrack("sp1", "Resonance", "HOME", durationMs = 212_000L)
        val tooLong = MatchableTrack("yt_long", "Resonance", "HOME", durationMs = 225_000L) // +13s
        val tooShort = MatchableTrack("yt_short", "Resonance", "HOME", durationMs = 199_000L) // -13s
        val within = MatchableTrack("yt_ok", "Resonance", "HOME", durationMs = 224_000L) // +12s

        assertNull(TrackMatcher.findBestMatch(src, listOf(tooLong, tooShort)))
        assertEquals("yt_ok", TrackMatcher.findBestMatch(src, listOf(tooLong, within, tooShort))?.id)
    }

    @Test
    fun `rejects karaoke cover tribute 8d nightcore slowed and reverb slop`() {
        val src = MatchableTrack("sp1", "Let It Happen", "Tame Impala", durationMs = 466_000L)
        val slop = listOf(
            MatchableTrack("1", "Let It Happen (Karaoke Version)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("2", "Let It Happen (Instrumental Cover)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("3", "Let It Happen (Tribute)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("4", "Let It Happen (8D Audio)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("5", "Let It Happen (Nightcore)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("6", "Let It Happen (Slowed + Reverb)", "Tame Impala", durationMs = 466_000L),
            MatchableTrack("7", "Let It Happen (Acoustic Cover)", "Tame Impala", durationMs = 466_000L),
        )

        assertNull(TrackMatcher.findBestMatch(src, slop))
    }

    @Test
    fun `allows instrumental or slowed when present in source track`() {
        val src = MatchableTrack(
            id = "sp_inst",
            title = "Weight of the World (Instrumental)",
            artist = "Keiichi Okabe",
            durationMs = 344_000L,
        )
        val cand = MatchableTrack(
            id = "yt_inst",
            title = "Weight of the World (Instrumental)",
            artist = "Keiichi Okabe - Topic",
            durationMs = 345_000L,
        )
        val badCover = MatchableTrack(
            id = "yt_cov",
            title = "Weight of the World (Instrumental Cover)",
            artist = "Keiichi Okabe",
            durationMs = 344_000L,
        )

        assertFalse(TrackMatcher.hasDisallowedVariant(src, cand))
        assertTrue(TrackMatcher.hasDisallowedVariant(src, badCover))
        assertEquals("yt_inst", TrackMatcher.findBestMatch(src, listOf(badCover, cand))?.id)
    }

    @Test
    fun `rejects wrong artist and unrelated longer title`() {
        val src = MatchableTrack("sp1", "One", "Metallica", durationMs = 447_000L)
        val wrongTitle = MatchableTrack("yt1", "One Step Closer", "Metallica", durationMs = 447_000L)
        val wrongArtist = MatchableTrack("yt2", "One", "U2", durationMs = 447_000L)

        assertNull(TrackMatcher.findBestMatch(src, listOf(wrongTitle, wrongArtist)))
    }

    @Test
    fun `prefers exact title and closer duration among valid candidates`() {
        val src = MatchableTrack("sp1", "Nightcall", "Kavinsky", durationMs = 258_000L)
        val remasterFar = MatchableTrack("yt_far", "Nightcall (2021 Version)", "Kavinsky", durationMs = 266_000L)
        val exactClose = MatchableTrack("yt_best", "Nightcall", "Kavinsky", durationMs = 259_000L)

        assertEquals("yt_best", TrackMatcher.findBestMatch(src, listOf(remasterFar, exactClose))?.id)
    }
}
