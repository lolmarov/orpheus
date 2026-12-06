package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DualHomeMergeTest {

    private fun spCard(id: String, title: String) = DualRecCard(
        id = id,
        uri = "spotify:playlist:$id",
        title = title,
        subtitle = "Spotify",
        coverUri = "",
        service = ServiceSource.SPOTIFY,
        kind = MediaKind.PLAYLIST,
    )

    private fun ytmCard(id: String, title: String) = DualRecCard(
        id = id,
        uri = "ytmusic:playlist:$id",
        title = title,
        subtitle = "YouTube Music",
        coverUri = "",
        service = ServiceSource.YTM,
        kind = MediaKind.PLAYLIST,
    )

    @Test
    fun buildMainRecommendationsPicksSupermixRecsDiscoverAndReleaseWhenBothConnected() {
        val sp = listOf(spCard("d1", "Daily Mix 1"), spCard("dw", "Discover Weekly"), spCard("rr", "Release Radar"))
        val yt = listOf(ytmCard("m1", "My Mix 1"), ytmCard("sm", "Супермикс"))

        val grid = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyCards = sp,
            ytmCards = yt,
        )

        assertEquals(4, grid.size)
        assertEquals(ServiceSource.YTM, grid[0].service)
        assertEquals("Супермикс", grid[0].title)
        assertEquals(ServiceSource.YTM, grid[1].service)
        assertEquals("My Mix 1", grid[1].title)
        assertEquals(ServiceSource.SPOTIFY, grid[2].service)
        assertEquals("Discover Weekly", grid[2].title)
        assertEquals(ServiceSource.SPOTIFY, grid[3].service)
        assertEquals("Release Radar", grid[3].title)
    }

    @Test
    fun buildMainRecommendationsSingleServiceOnlyReturnsConnectedServiceCards() {
        val sp = listOf(spCard("dw", "Открытия недели"), spCard("rr", "Новинки недели"))
        val grid = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = sp,
            ytmCards = listOf(ytmCard("sm", "Супермикс")),
        )

        assertEquals(2, grid.size)
        assertTrue(grid.all { it.service == ServiceSource.SPOTIFY })
    }

    @Test
    fun interleaveCardsAlternatesServicesAndDeduplicates() {
        val sp = listOf(spCard("1", "S1"), spCard("2", "S2"))
        val yt = listOf(ytmCard("1", "Y1"))
        val merged = DualHomeMerge.interleaveCards(sp, yt)

        assertEquals(listOf("S1", "Y1", "S2"), merged.map { it.title })
    }

    @Test
    fun mergeMoodsKeepsDefaultMoodsAndAddsDistinctYtmMoods() {
        val merged = DualHomeMerge.mergeMoods(
            listOf(
                YtmParse.YtmMoodTile("Фокус", "FEmusic_moods", "p1", null),
                YtmParse.YtmMoodTile("K-Pop", "FEmusic_moods", "p2", 0xFF112233L),
            ),
        )
        assertEquals(DualHomeMerge.defaultMoods().size + 1, merged.size)
        assertEquals("K-Pop", merged.last().title)
    }

    @Test
    fun buildSpotifySectionsPreservesNonEmptyCategoriesWithOriginalTitles() {
        val shelves = listOf(
            Shelf(
                uri = "spotify:section:made-for-you",
                title = "Сделано для тебя",
                items = listOf(
                    MediaCard("spotify:playlist:dw", MediaKind.PLAYLIST, "Discover Weekly", "Каждый пн", emptyList()),
                    MediaCard("spotify:artist:ar1", MediaKind.ARTIST, "Tame Impala", "Исполнитель", emptyList()),
                ),
                total = 2,
            ),
            Shelf(
                uri = "spotify:section:empty",
                title = "Пустая полка",
                items = emptyList(),
                total = 0,
            ),
            Shelf(
                uri = "spotify:section:recent",
                title = "Недавно слушали",
                items = listOf(
                    MediaCard("spotify:album:al1", MediaKind.ALBUM, "Currents", "Tame Impala", emptyList()),
                ),
                total = 1,
            ),
        )

        val sections = DualHomeMerge.buildSpotifySections(shelves)
        assertEquals(listOf("Сделано для тебя", "Недавно слушали"), sections.map { it.title })
        assertEquals(listOf("Discover Weekly", "Tame Impala"), sections[0].cards.map { it.title })
        assertEquals(MediaKind.ARTIST, sections[0].cards[1].kind)
        assertEquals(MediaKind.ALBUM, sections[1].cards[0].kind)
    }

    @Test
    fun buildYtmSectionsAndMergePreserveOrderFullQuickPicksAndContinuation() {
        val qpTracks = (1..6).map { i ->
            Track(
                uri = "ytmusic:track:v$i",
                name = "QP $i",
                durationMs = 180_000L,
                artists = listOf(ArtistRef("ytmusic:artist:UC$i", "Artist $i")),
                album = null,
            )
        }
        val listenSong = Track(
            uri = "ytmusic:track:la1",
            name = "Listen Song",
            durationMs = 200_000L,
            artists = listOf(ArtistRef("ytmusic:artist:UCr", "Repeat Artist")),
            album = null,
        )
        val listenAlbum = Album("ytmusic:album:MPRE1", "Repeat Album", emptyList(), emptyList(), "album", null, 0)
        val initialShelves = listOf(
            YtmParse.YtmShelf(
                title = "Послушайте снова",
                albums = listOf(listenAlbum),
                tracks = listOf(listenSong),
                items = listOf(YtmParse.Item.Song(listenSong), YtmParse.Item.AlbumItem(listenAlbum)),
                isListenAgain = true,
            ),
            YtmParse.YtmShelf(
                title = "Быстрый выбор",
                tracks = qpTracks,
                items = qpTracks.map { YtmParse.Item.Song(it) },
                isQuickPicks = true,
            ),
            YtmParse.YtmShelf(
                title = "Любимые артисты",
                artists = listOf(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList())),
                items = listOf(YtmParse.Item.ArtistItem(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList()))),
            ),
        )

        val built = DualHomeMerge.buildYtmSections(initialShelves)
        assertEquals(listOf("Послушайте снова", "Быстрый выбор", "Любимые артисты"), built.map { it.title })
        assertEquals(2, DualHomeMerge.buildListenAgainCards(initialShelves).size)
        assertEquals(6, built[1].tracks.size)
        assertEquals(MediaKind.ARTIST, built[2].cards.single().kind)

        val contShelves = listOf(
            YtmParse.YtmShelf(
                title = "Любимые артисты",
                artists = listOf(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList())),
                items = listOf(YtmParse.Item.ArtistItem(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList()))),
            ),
            YtmParse.YtmShelf(
                title = "Миксы для вас",
                playlists = listOf(Playlist("ytmusic:playlist:RD1", "Supermix", null, "YTM", emptyList(), 0)),
                items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:RD1", "Supermix", null, "YTM", emptyList(), 0))),
            ),
        )
        val merged = DualHomeMerge.mergeYtmShelves(built, DualHomeMerge.buildYtmSections(contShelves))
        assertEquals(listOf("Послушайте снова", "Быстрый выбор", "Любимые артисты", "Миксы для вас"), merged.map { it.title })
    }
}
