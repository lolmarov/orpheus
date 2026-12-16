package com.music.spotui.ui.screens

import app.myspoti.api.ArtistRef
import app.myspoti.api.MediaKind
import app.myspoti.api.RecentEntry
import app.myspoti.api.RecentItem
import app.myspoti.api.Track
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for AUDIT-214 2.09: YTM history must be paged with a growing limit, and the history
 * loader must only query accounts that are actually connected.
 */
class RecentlyPlayedHistoryPaginationTest {

    private fun ytmTrack(id: String) = Track(
        uri = "ytmusic:track:$id",
        name = "YTM $id",
        durationMs = 180_000L,
        artists = listOf(ArtistRef("ytmusic:artist:a", "Artist")),
        album = null,
    )

    private fun spotifyEntry(id: String) = RecentEntry(
        item = RecentItem(
            uri = "spotify:track:$id",
            kind = MediaKind.TRACK,
            title = "SP $id",
            subtitle = "Artist",
            images = emptyList(),
            playedAtMs = 1_700_000_000_000L,
        ),
        music = true,
    )

    @Test
    fun `history loader skips disconnected accounts and pages connected ytm with limit`() = runBlocking {
        val ytmLimits = mutableListOf<Int>()
        var spotifyCalls = 0

        val res = loadMergedHistory(
            spotifyConnected = false,
            ytmConnected = true,
            pageSize = 50,
            pages = 1,
            spotifyRecents = { limit -> spotifyCalls++; List(limit) { spotifyEntry("$it") } },
            ytmHistory = { limit ->
                ytmLimits += limit
                (1..limit).map { ytmTrack("v$it") }
            },
            localListens = { emptyList() },
        )

        assertEquals(0, spotifyCalls)
        assertEquals(listOf(50), ytmLimits)
        assertEquals(50, res.entries.size)
        assertTrue(res.hasMore)
    }

    @Test
    fun `history loader honours spotify-only account`() = runBlocking {
        val ytmLimits = mutableListOf<Int>()

        val res = loadMergedHistory(
            spotifyConnected = true,
            ytmConnected = false,
            pageSize = 50,
            pages = 1,
            spotifyRecents = { limit -> List(limit) { spotifyEntry("$it") } },
            ytmHistory = { limit -> ytmLimits += limit; emptyList() },
            localListens = { emptyList() },
        )

        assertTrue(ytmLimits.isEmpty())
        assertEquals(50, res.entries.size)
        assertTrue(res.hasMore)
    }

    @Test
    fun `growing pages requests larger limits and stops when exhausted`() = runBlocking {
        val ytmLimits = mutableListOf<Int>()

        val res = loadMergedHistory(
            spotifyConnected = false,
            ytmConnected = true,
            pageSize = 50,
            pages = 2,
            spotifyRecents = { emptyList() },
            ytmHistory = { limit -> ytmLimits += limit; (1..60).map { ytmTrack("v$it") } },
            localListens = { emptyList() },
        )

        assertEquals(listOf(100), ytmLimits)
        assertEquals(60, res.entries.size)
        assertTrue("Fewer than requested limit means no more pages", !res.hasMore)
    }
}
