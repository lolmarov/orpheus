package com.music.spotui.data.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackMatcherCatalogAuditTest {

    @Test
    fun enforcesBidirectionalParityAcrossVersionVariants() {
        val variants = listOf(
            "Remix",
            "Live",
            "Acoustic",
            "Demo",
            "VIP",
            "Instrumental",
            "Sped Up",
            "Slowed",
            "Reverb",
            "Extended",
            "Unplugged",
            "A Cappella",
        )
        for (variant in variants) {
            val plain = MatchableTrack("plain", "Midnight City", "M83", durationMs = 243_000L)
            val tagged = MatchableTrack("tagged", "Midnight City ($variant)", "M83", durationMs = 243_000L)

            assertTrue("plain -> tagged ($variant) must be rejected", TrackMatcher.hasDisallowedVariant(plain, tagged))
            assertTrue("tagged ($variant) -> plain must be rejected", TrackMatcher.hasDisallowedVariant(tagged, plain))
            assertNull("plain must not match tagged ($variant)", TrackMatcher.findBestMatch(plain, listOf(tagged)))
            assertNull("tagged ($variant) must not match plain", TrackMatcher.findBestMatch(tagged, listOf(plain)))
            assertEquals(
                "matching variant ($variant) on both sides must pair",
                "tagged",
                TrackMatcher.findBestMatch(tagged, listOf(tagged))?.id,
            )
        }
    }

    @Test
    fun rejectsCrossVariantPairsAndDistinguishingBracketedVersions() {
        val remixA = MatchableTrack("r1", "Midnight City (Eric Prydz Remix)", "M83", durationMs = 260_000L)
        val remixB = MatchableTrack("r2", "Midnight City (Man Without Country Remix)", "M83", durationMs = 260_000L)
        val live = MatchableTrack("l1", "Midnight City (Live)", "M83", durationMs = 260_000L)
        val part1 = MatchableTrack("p1", "Another Brick in the Wall (Part 1)", "Pink Floyd", durationMs = 191_000L)
        val part2 = MatchableTrack("p2", "Another Brick in the Wall (Part 2)", "Pink Floyd", durationMs = 191_000L)

        assertNull(TrackMatcher.findBestMatch(remixA, listOf(remixB, live)))
        assertNull(TrackMatcher.findBestMatch(part1, listOf(part2)))
    }

    @Test
    fun matchesConsistentBracketedAndDashSeparatedSameVariants() {
        val bracketedRemix = MatchableTrack("sp_rmx", "Numb (Tiesto Remix)", "Linkin Park", durationMs = 210_000L)
        val dashedRemix = MatchableTrack("yt_rmx", "Numb - Tiesto Remix", "Linkin Park - Topic", durationMs = 211_000L)

        assertEquals("yt_rmx", TrackMatcher.findBestMatch(bracketedRemix, listOf(dashedRemix))?.id)
        assertEquals("sp_rmx", TrackMatcher.findBestMatch(dashedRemix, listOf(bracketedRemix))?.id)
    }

    @Test
    fun stripsBracketedFeaturesWithoutSwallowingSubsequentVariantBrackets() {
        val srcWithFeatAndRemix = MatchableTrack(
            id = "sp1",
            title = "Stay (feat. Justin Bieber) [Acoustic]",
            artist = "The Kid LAROI, Justin Bieber",
            durationMs = 141_000L,
        )
        val plainTrack = MatchableTrack(
            id = "yt_plain",
            title = "Stay (feat. Justin Bieber)",
            artist = "The Kid LAROI",
            durationMs = 141_000L,
        )
        val acousticTrack = MatchableTrack(
            id = "yt_ac",
            title = "Stay (Acoustic)",
            artist = "The Kid LAROI",
            durationMs = 141_000L,
        )

        assertNull(TrackMatcher.findBestMatch(srcWithFeatAndRemix, listOf(plainTrack)))
        assertEquals("yt_ac", TrackMatcher.findBestMatch(srcWithFeatAndRemix, listOf(plainTrack, acousticTrack))?.id)
    }
}
