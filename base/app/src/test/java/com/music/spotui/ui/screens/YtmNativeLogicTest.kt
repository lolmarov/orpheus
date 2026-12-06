package com.music.spotui.ui.screens

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmLibrarySnapshot
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.VideoClipItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmNativeLogicTest {

    private fun track(i: Int) = DualTrackItem(
        id = "v$i",
        uri = "ytmusic:track:v$i",
        title = "Song $i",
        artist = "Artist $i",
        service = ServiceSource.YTM,
        playUrl = "ytmusic:track:v$i",
    )

    private fun card(id: String, title: String) = DualRecCard(
        id = id,
        uri = "ytmusic:playlist:$id",
        title = title,
        subtitle = "YouTube Music",
        coverUri = "",
        service = ServiceSource.YTM,
        kind = MediaKind.PLAYLIST,
    )

    @Test
    fun quickPickColumnsChunksIntoFourPerColumnWithoutTruncation() {
        val tracks = (1..10).map(::track)
        val cols = YtmNativeLogic.quickPickColumns(tracks)

        assertEquals(3, cols.size)
        assertEquals(4, cols[0].size)
        assertEquals(4, cols[1].size)
        assertEquals(2, cols[2].size)
        assertEquals("v5", cols[1].first().id)
        assertEquals("v10", cols[2].last().id)
    }

    @Test
    fun dynamicHomeShelvesSkipsDedicatedQuickPicksAndListenAgainWhilePreservingOrder() {
        val qpShelf = DualRecSection(
            id = "qp",
            title = "Быстрый выбор",
            service = ServiceSource.YTM,
            tracks = listOf(track(1)),
            isQuickPicks = true,
        )
        val laShelf = DualRecSection(
            id = "la",
            title = "Послушайте снова",
            service = ServiceSource.YTM,
            cards = listOf(card("la1", "Currents")),
            isListenAgain = true,
        )
        val mixes = DualRecSection(
            id = "mixes",
            title = "Миксы для вас",
            service = ServiceSource.YTM,
            cards = listOf(card("m1", "My Mix 1")),
        )
        val forgotten = DualRecSection(
            id = "forgotten",
            title = "Забытые любимые",
            service = ServiceSource.YTM,
            cards = listOf(card("f1", "OutRun")),
        )

        val state = DualHomeState(
            ytmQuickPicks = listOf(track(1)),
            ytmListenAgain = listOf(card("la1", "Currents")),
            ytmShelves = listOf(qpShelf, laShelf, mixes, forgotten),
        )

        val shown = YtmNativeLogic.dynamicHomeShelves(state)
        assertEquals(listOf("Миксы для вас", "Забытые любимые"), shown.map { it.title })
    }

    @Test
    fun paginationTriggersOnlyNearEndWithTokenAndNotLoading() {
        assertTrue(YtmNativeLogic.shouldLoadMoreHome(lastVisibleIndex = 7, totalItemsCount = 10, continuation = "tok", loadingMore = false))
        assertFalse(YtmNativeLogic.shouldLoadMoreHome(lastVisibleIndex = 3, totalItemsCount = 10, continuation = "tok", loadingMore = false))
        assertFalse(YtmNativeLogic.shouldLoadMoreHome(lastVisibleIndex = 9, totalItemsCount = 10, continuation = null, loadingMore = false))
        assertFalse(YtmNativeLogic.shouldLoadMoreHome(lastVisibleIndex = 9, totalItemsCount = 10, continuation = "tok", loadingMore = true))

        assertTrue(YtmNativeLogic.shouldLoadMoreSamples(currentPage = 7, totalPages = 10, continuation = "tok", loadingMore = false))
        assertFalse(YtmNativeLogic.shouldLoadMoreSamples(currentPage = 5, totalPages = 10, continuation = "tok", loadingMore = false))
    }

    @Test
    fun sortPlaylistsExcludesLikedMusicAndSupportsAllModes() {
        val lm = Playlist("ytmusic:playlist:LM", "Your Likes", null, null, emptyList(), 10)
        val p1 = Playlist("ytmusic:playlist:p1", "Zeta Mix", null, null, emptyList(), 20)
        val p2 = Playlist("ytmusic:playlist:p2", "Alpha Mix", null, null, emptyList(), 15)
        val p3 = Playlist("ytmusic:playlist:p3", "Middle Mix", null, null, emptyList(), 5)
        val all = listOf(lm, p1, p2, p3)

        assertEquals(listOf("Zeta Mix", "Alpha Mix", "Middle Mix"), YtmNativeLogic.sortPlaylists(all, YtmLibrarySort.DEFAULT) { false }.map { it.name })
        assertEquals(listOf("Alpha Mix", "Middle Mix", "Zeta Mix"), YtmNativeLogic.sortPlaylists(all, YtmLibrarySort.TITLE_ASC) { false }.map { it.name })
        assertEquals(listOf("Zeta Mix", "Middle Mix", "Alpha Mix"), YtmNativeLogic.sortPlaylists(all, YtmLibrarySort.TITLE_DESC) { false }.map { it.name })
        assertEquals(
            listOf("Zeta Mix", "Alpha Mix", "Middle Mix"),
            YtmNativeLogic.sortPlaylists(all, YtmLibrarySort.DOWNLOADED_FIRST) { it.uri.endsWith(":p1") }.map { it.name },
        )
    }

    @Test
    fun mergeAndSortAlbumsAndArtistsCombinesSnapshotAndLikedTracks() {
        val snapshot = YtmLibrarySnapshot(
            albums = listOf(
                Album("ytmusic:album:a2", "Dawn FM", listOf(ArtistRef("ytmusic:artist:ar1", "The Weeknd")), emptyList(), "album", "2022", 16),
            ),
            artists = listOf(
                Artist("ytmusic:artist:ar2", "Kavinsky", emptyList()),
            ),
            tracks = listOf(
                Track(
                    uri = "ytmusic:track:v1",
                    name = "Borderline",
                    durationMs = 237_000,
                    artists = listOf(ArtistRef("ytmusic:artist:ar3", "Tame Impala")),
                    album = AlbumRef("ytmusic:album:a1", "Currents", emptyList()),
                    explicit = false,
                ),
                Track(
                    uri = "ytmusic:track:v2",
                    name = "Sacrifice",
                    durationMs = 188_000,
                    artists = listOf(ArtistRef("ytmusic:artist:ar1", "The Weeknd")),
                    album = AlbumRef("ytmusic:album:a2", "Dawn FM", emptyList()),
                    explicit = false,
                ),
            ),
        )

        val albums = YtmNativeLogic.mergeAndSortAlbums(snapshot, YtmLibrarySort.TITLE_ASC) { false }
        assertEquals(listOf("Currents", "Dawn FM"), albums.map { it.name })

        val artists = YtmNativeLogic.mergeAndSortArtists(snapshot, YtmLibrarySort.TITLE_ASC)
        assertEquals(listOf("Kavinsky", "Tame Impala", "The Weeknd"), artists.map { it.name })
    }

    @Test
    fun sampleHelpersBuildValidShareTextAndSongsModel() {
        val sample = YtmParse.YtmSampleItem(
            videoId = "abc123XYZ",
            title = "Starboy (Live)",
            artist = "The Weeknd",
            albumTitle = "Starboy",
            thumbnailUrl = "https://img.example/1.jpg",
            durationText = "3:50",
        )
        val share = YtmNativeLogic.sampleShareText(sample)
        assertTrue(share.contains("Starboy (Live) — The Weeknd"))
        assertTrue(share.contains("https://music.youtube.com/watch?v=abc123XYZ"))

        val model = YtmNativeLogic.sampleToSongsModel(sample)
        assertEquals("ytmusic:track:abc123XYZ", model.url)
        assertEquals("The Weeknd", model.singer)
        assertEquals(230_000, model.durationMs)
    }

    @Test
    fun shelfRenderBlocksRespectsAllShelfLayoutKinds() {
        val clip = VideoClipItem("vid1", "Clip", "Artist", "", "3:10", ServiceSource.YTM)
        val c1 = card("p1", "Playlist")
        val t1 = track(1)

        val videoShelf = DualRecSection(
            id = "v",
            title = "Видеоклипы для вас",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            videos = listOf(clip),
            layoutKind = ShelfLayoutKind.VIDEOS_16_9,
        )
        assertEquals(listOf(ShelfRenderBlock.VIDEOS_16_9), YtmNativeLogic.shelfRenderBlocks(videoShelf))

        val tracks4RowShelf = DualRecSection(
            id = "t",
            title = "Миксы из треков",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            layoutKind = ShelfLayoutKind.TRACKS_4ROW,
        )
        assertEquals(listOf(ShelfRenderBlock.TRACKS_4ROW), YtmNativeLogic.shelfRenderBlocks(tracks4RowShelf))

        val mixedCardsAndVideos = DualRecSection(
            id = "m1",
            title = "Находки дня",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            videos = listOf(clip),
            layoutKind = ShelfLayoutKind.MIXED,
        )
        assertEquals(
            listOf(ShelfRenderBlock.CARDS, ShelfRenderBlock.VIDEOS_16_9),
            YtmNativeLogic.shelfRenderBlocks(mixedCardsAndVideos),
        )

        val mixedCardsAndTracks = DualRecSection(
            id = "m2",
            title = "Находки дня",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            layoutKind = ShelfLayoutKind.MIXED,
        )
        assertEquals(
            listOf(ShelfRenderBlock.CARDS, ShelfRenderBlock.TRACKS_4ROW),
            YtmNativeLogic.shelfRenderBlocks(mixedCardsAndTracks),
        )

        val cardsShelf = DualRecSection(
            id = "c",
            title = "Миксы для вас",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            layoutKind = ShelfLayoutKind.CARDS,
        )
        assertEquals(ShelfLayoutKind.CARDS, cardsShelf.layoutKind)
        assertEquals(listOf(ShelfRenderBlock.CARDS), YtmNativeLogic.shelfRenderBlocks(cardsShelf))
    }

    @Test
    fun flattenMoodCardsDeduplicatesSharedCardsAcrossShelves() {
        val shared = Playlist("ytmusic:playlist:PL_SHARED", "Shared Mood Mix", null, "YTM", emptyList(), 20)
        val unique1 = Playlist("ytmusic:playlist:PL_ONE", "Focus Beat", null, "YTM", emptyList(), 15)
        val unique2 = Album("ytmusic:album:MPRE_TWO", "Night Drive", emptyList(), emptyList(), "album", "2024", 10)
        val shelves = listOf(
            YtmParse.YtmShelf(
                title = "Shelf A",
                playlists = listOf(shared, unique1),
                items = listOf(YtmParse.Item.PlaylistItem(shared), YtmParse.Item.PlaylistItem(unique1)),
            ),
            YtmParse.YtmShelf(
                title = "Shelf B",
                playlists = listOf(shared),
                albums = listOf(unique2),
                items = listOf(YtmParse.Item.PlaylistItem(shared), YtmParse.Item.AlbumItem(unique2)),
            ),
        )

        val flattened = YtmNativeLogic.flattenMoodCards(shelves)
        val keys = flattened.map { it.uri.ifBlank { it.id } }
        assertEquals(3, flattened.size)
        assertEquals(keys.distinct().size, keys.size)
        assertEquals(listOf("Shared Mood Mix", "Focus Beat", "Night Drive"), flattened.map { it.title })
    }

    @Test
    fun sortSongsDeduplicatesRepeatedTrackUrls() {
        val dupA = com.music.spotui.data.entity.SongsModel(
            id = 1,
            title = "Beta Track",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "ytmusic:track:vid1",
        )
        val dupB = dupA.copy(id = 2)
        val other = dupA.copy(id = 3, title = "Alpha Track", url = "ytmusic:track:vid2")

        val sorted = YtmNativeLogic.sortSongs(listOf(dupA, other, dupB), YtmLibrarySort.TITLE_ASC) { false }
        assertEquals(listOf("ytmusic:track:vid2", "ytmusic:track:vid1"), sorted.map { it.url })
    }
}
