package com.music.spotui.ui.screens

import app.myspoti.api.Page
import app.myspoti.api.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Regression for AUDIT-214 2.08: the YTM Library "Песни" filter must page through all liked
 * tracks instead of presenting the first 100 as the complete list.
 */
class YtmLibrarySongsPaginationTest {

    private fun tracks(range: IntRange) = range.map { i ->
        Track(
            uri = "ytmusic:track:vid$i",
            name = "Song $i",
            durationMs = 180_000L,
            artists = emptyList(),
            album = null,
        )
    }

    @Test
    fun `append next page collects beyond 100 liked songs with advancing offset`() {
        val page1 = Page(tracks(1..100), 0, 150, nextOffset = 100)
        val merged1 = appendYtmLikedSongsPage(emptyList(), page1)
        assertEquals(100, merged1.tracks.size)
        assertEquals(100, merged1.nextOffset)

        val page2 = Page(tracks(101..150), 100, 150, nextOffset = null)
        val merged2 = appendYtmLikedSongsPage(merged1.tracks, page2)
        assertEquals(150, merged2.tracks.size)
        assertEquals("Song 150", merged2.tracks.last().name)
        assertNull(merged2.nextOffset)
    }

    @Test
    fun `empty page clears next offset so loading cannot repeat`() {
        val merged = appendYtmLikedSongsPage(emptyList(), Page(emptyList(), 100, 100, nextOffset = 100))
        assertNull(merged.nextOffset)
    }
}
