package com.music.spotui.data.local

import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PinPickerTest {

    private fun item(
        uri: String,
        name: String,
        subtitle: String = "",
        kind: HubLibraryKind = HubLibraryKind.PLAYLIST,
    ) = HubLibraryItem(
        id = uri,
        uri = uri,
        name = name,
        subtitle = subtitle,
        coverUri = "",
        service = if (uri.startsWith("ytmusic:")) ServiceSource.YTM else ServiceSource.SPOTIFY,
        isPlaylist = kind == HubLibraryKind.PLAYLIST,
        kind = kind,
    )

    private val playlist1 = item("spotify:playlist:p1", "Alpha", "Spotify")
    private val album1 = item("spotify:album:a1", "Beta", "Spotify", kind = HubLibraryKind.ALBUM)
    private val artist1 = item("spotify:artist:ar1", "Gamma", "Spotify", kind = HubLibraryKind.ARTIST)
    private val ytmPlaylist = item("ytmusic:playlist:VLzz", "Delta", "YouTube Music")

    @Test
    fun pinnedComeFirstInOriginalOrderWithoutQuery() {
        val items = listOf(playlist1, album1, artist1, ytmPlaylist)
        val result = PinPickerEngine.filter(
            items = items,
            pinnedUris = setOf("spotify:artist:ar1", "spotify:playlist:p1"),
        )

        assertEquals(
            listOf("Alpha", "Gamma", "Beta", "Delta"),
            result.all.map { it.name },
        )
        assertEquals(listOf("Alpha", "Gamma"), result.pinned.map { it.name })
        assertEquals(listOf("Beta", "Delta"), result.others.map { it.name })
        assertFalse(result.hasQueryOrFilter)
        assertFalse(result.isEmpty)
    }

    @Test
    fun canonicalPinsMatchParameterisedUris() {
        val withQuery = item("spotify:playlist:p1?si=abc", "Alpha", "Spotify")
        val result = PinPickerEngine.filter(
            items = listOf(withQuery, album1),
            pinnedUris = setOf("spotify:playlist:p1"),
        )

        assertEquals(listOf("Alpha"), result.pinned.map { it.name })
        assertEquals(listOf("Beta"), result.others.map { it.name })
    }

    @Test
    fun queryMatchesNameAndSubtitleIgnoringCase() {
        val items = listOf(playlist1, album1, artist1, ytmPlaylist)

        val byName = PinPickerEngine.filter(items, emptySet(), query = "ALPH")
        assertEquals(listOf("Alpha"), byName.all.map { it.name })
        assertTrue(byName.hasQueryOrFilter)

        val bySubtitle = PinPickerEngine.filter(items, emptySet(), query = "youtube")
        assertEquals(listOf("Delta"), bySubtitle.all.map { it.name })
    }

    @Test
    fun blankQueryBehavesAsNoQuery() {
        val result = PinPickerEngine.filter(
            items = listOf(playlist1, album1),
            pinnedUris = setOf("spotify:album:a1"),
            query = "   ",
        )

        assertEquals(listOf("Beta", "Alpha"), result.all.map { it.name })
        assertFalse(result.hasQueryOrFilter)
    }

    @Test
    fun filtersLimitKindsAndCombineWithQuery() {
        val items = listOf(playlist1, album1, artist1, ytmPlaylist)

        assertEquals(
            listOf("Alpha", "Delta"),
            PinPickerEngine.filter(items, emptySet(), PinPickerFilter.PLAYLISTS).all.map { it.name },
        )
        assertEquals(
            listOf("Beta"),
            PinPickerEngine.filter(items, emptySet(), PinPickerFilter.ALBUMS).all.map { it.name },
        )
        assertEquals(
            listOf("Gamma"),
            PinPickerEngine.filter(items, emptySet(), PinPickerFilter.ARTISTS).all.map { it.name },
        )
        assertEquals(
            listOf("Beta"),
            PinPickerEngine.filter(items, emptySet(), PinPickerFilter.ALBUMS, "be").all.map { it.name },
        )
        assertEquals(
            items.map { it.name },
            PinPickerEngine.filter(items, emptySet(), PinPickerFilter.ALL).all.map { it.name },
        )
    }

    @Test
    fun queryKeepsOriginalOrderAndDoesNotRegroup() {
        val result = PinPickerEngine.filter(
            items = listOf(album1, playlist1, artist1),
            pinnedUris = setOf("spotify:artist:ar1"),
            query = "a",
        )

        assertEquals(listOf("Beta", "Alpha", "Gamma"), result.all.map { it.name })
        assertTrue(result.pinned.isEmpty())
    }

    @Test
    fun emptyResultIsReported() {
        val result = PinPickerEngine.filter(
            items = listOf(playlist1, album1),
            pinnedUris = emptySet(),
            filter = PinPickerFilter.ARTISTS,
            query = "zzz",
        )

        assertTrue(result.isEmpty)
        assertTrue(result.all.isEmpty())
        assertTrue(result.hasQueryOrFilter)
    }
}
