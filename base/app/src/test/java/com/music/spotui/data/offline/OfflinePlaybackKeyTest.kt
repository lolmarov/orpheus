package com.music.spotui.data.offline

import org.junit.Assert.*
import org.junit.Test

class OfflinePlaybackKeyTest {
    private val saved = OfflineTrack(
        trackId = "ytm:flower", title = "Flower", artist = "Justice", album = "",
        albumId = "", durationMs = 224000, coverUrl = "", file = "song.m4a",
        cover = "", source = "YM", verified = true, bytes = 5000, addedAt = 1,
    )

    @Test fun spotifyQueueKeepsFirstEntryWhenFileIsFromYouTube() {
        val first = saved.forPlayback("spFlower")
        val second = saved.copy(trackId = "spPurple")
        val queue = listOf(first, second)
        assertEquals(0, queue.indexOfFirst { it.playbackKey == "spFlower" })
        assertEquals("spFlower", queue[queue.indexOf(second) - 1].playbackKey)
        assertEquals("ytm:flower", first.trackId)
        assertEquals(saved.file, first.file)
        assertNull(saved.catalogKey)
    }

    @Test fun reverseLookupAlsoPreservesRequestedCatalog() {
        val spotify = saved.copy(trackId = "spFlower")
        val fromYtm = spotify.forPlayback("ytm:flower")
        assertEquals("ytm:flower", fromYtm.playbackKey)
        assertEquals("spFlower", fromYtm.trackId)
        assertSame(spotify, spotify.forPlayback(""))
        assertSame(saved, saved.forPlayback(saved.trackId))
    }
}
