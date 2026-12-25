package com.music.spotui.ui.screens

import app.myspoti.api.ArtistRef
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.account.AccountLibrary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class YtmLikedPaginationTest {

    private class FakePagedLibrary(
        private val tracks: List<Track>,
        private val maxPageSize: Int = 100,
        private val reportedHeaderTotal: Int? = null,
    ) : AccountLibrary {
        override val provider: String = "ytmusic"
        var calls = 0

        override suspend fun likedTracks(offset: Int, limit: Int): Page<Track> {
            calls++
            val takeCount = minOf(limit, maxPageSize)
            val slice = tracks.drop(offset).take(takeCount)
            val next = if (offset + slice.size < tracks.size) offset + slice.size else null
            val total = reportedHeaderTotal ?: if (next != null) tracks.size else offset + slice.size
            return Page(slice, offset, total, next)
        }

        override suspend fun playlists(): List<Playlist> = emptyList()
        override suspend fun playlistTracks(uri: Uri, offset: Int, limit: Int): Page<Track> = Page(emptyList(), offset, 0, null)
        override suspend fun history(limit: Int): List<Track> = emptyList()
    }

    private fun fakeTracks(count: Int): List<Track> = (1..count).map { i ->
        Track(
            uri = "ytmusic:track:vid$i",
            name = "Song $i",
            durationMs = 180_000L,
            artists = listOf(ArtistRef("ytmusic:artist:a$i", "Artist $i")),
            album = null,
        )
    }

    @Test
    fun `loadAllYtmLikedTracks paginates beyond 100 tracks up to 2000`() = runBlocking {
        val lib = FakePagedLibrary(fakeTracks(250), maxPageSize = 100)
        val (loaded, total) = loadAllYtmLikedTracks(lib)
        assertEquals(250, loaded.size)
        assertEquals(250, total)
        assertEquals(3, lib.calls)
    }

    @Test
    fun `loadAllYtmLikedTracks caps at maxTracks and preserves header total when larger`() = runBlocking {
        val lib = FakePagedLibrary(fakeTracks(2500), maxPageSize = 2000, reportedHeaderTotal = 2500)
        val (loaded, total) = loadAllYtmLikedTracks(lib, maxTracks = 2000)
        assertEquals(2000, loaded.size)
        assertEquals(2500, total)
    }

    @Test
    fun `ytmLikedTotalCount avoids off-by-one when header total is absent`() {
        assertEquals(150, ytmLikedTotalCount(loadedCount = 150, pageTotal = 150, hasMore = false))
        assertEquals(2000, ytmLikedTotalCount(loadedCount = 2000, pageTotal = 2001, hasMore = true))
        assertEquals(2450, ytmLikedTotalCount(loadedCount = 2000, pageTotal = 2450, hasMore = true))
    }

    @Test
    fun `ytmLikedDisplayComplete stays false when same-snapshot header expects more than available`() {
        org.junit.Assert.assertFalse(ytmLikedDisplayComplete(loadedCount = 407, rowComplete = true, headerCount = 490))
        org.junit.Assert.assertTrue(ytmLikedDisplayComplete(loadedCount = 407, rowComplete = true, headerCount = 407))
        org.junit.Assert.assertTrue(ytmLikedDisplayComplete(loadedCount = 407, rowComplete = true, headerCount = null))
        org.junit.Assert.assertFalse(ytmLikedDisplayComplete(loadedCount = 407, rowComplete = false, headerCount = null))
        assertEquals("407 треков", ytmLikedHeaderMetaLine(loadedCount = 407, totalCount = 490, complete = false, exhausted = true))
        assertEquals("Загружено 407 из 490", ytmLikedHeaderMetaLine(loadedCount = 407, totalCount = 490, complete = false, exhausted = false))
    }
}
