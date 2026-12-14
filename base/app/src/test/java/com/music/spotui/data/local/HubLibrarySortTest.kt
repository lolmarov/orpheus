package com.music.spotui.data.local

import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HubLibrarySortTest {

    private fun likedSp() = HubLibraryItem(
        id = "liked-songs",
        uri = "spotify:collection:tracks",
        name = "Любимые треки",
        subtitle = "Spotify",
        coverUri = "",
        service = ServiceSource.SPOTIFY,
        isPlaylist = true,
        isPinnedLiked = true,
        isDownloaded = true,
    )

    private fun likedYtm() = HubLibraryItem(
        id = "ytm-liked",
        uri = "ytmusic:collection:liked",
        name = "Любимые треки",
        subtitle = "YT Music",
        coverUri = "",
        service = ServiceSource.YTM,
        isPlaylist = true,
        isPinnedLiked = true,
        isDownloaded = false,
    )

    private fun item(
        id: String,
        name: String,
        service: ServiceSource,
        lastOpenedAt: Long = 0L,
        isPinned: Boolean = false,
        isDownloaded: Boolean = false,
    ) = HubLibraryItem(
        id = id,
        uri = "${if (service == ServiceSource.SPOTIFY) "spotify" else "ytmusic"}:playlist:$id",
        name = name,
        subtitle = if (service == ServiceSource.SPOTIFY) "Spotify" else "YT Music",
        coverUri = "",
        service = service,
        isPlaylist = true,
        isPinnedLiked = false,
        isServicePinned = isPinned,
        isDownloaded = isDownloaded,
        lastOpenedAt = lastOpenedAt,
    )

    @Test
    fun recentSortPrioritizesLastOpenedThenInterleavesUnopenedAndKeepsLikedDuoPinned() {
        val sp1 = item("sp1", "Spotify One", ServiceSource.SPOTIFY, lastOpenedAt = 100L)
        val sp2 = item("sp2", "Spotify Two", ServiceSource.SPOTIFY, lastOpenedAt = 0L)
        val sp3 = item("sp3", "Spotify Three", ServiceSource.SPOTIFY, lastOpenedAt = 0L)
        val yt1 = item("yt1", "YTM One", ServiceSource.YTM, lastOpenedAt = 200L)
        val yt2 = item("yt2", "YTM Two", ServiceSource.YTM, lastOpenedAt = 0L)
        val local = item("local-playlist:123", "Local", ServiceSource.SPOTIFY)

        val arranged = HubLibrarySortEngine.arrange(
            items = listOf(sp1, sp2, sp3, yt1, yt2, likedYtm(), likedSp(), local),
            filter = HubLibraryFilter.ALL,
            sort = HubLibrarySort.RECENT,
        )

        assertFalse(arranged.any { it.id.startsWith("local-playlist:") })
        assertEquals(
            listOf("liked-songs", "ytm-liked", "yt1", "sp1", "sp2", "yt2", "sp3"),
            arranged.map { it.id },
        )
    }

    @Test
    fun serviceChipsPreserveNativeOrderIncludingSpotifyPinned() {
        val spPinned = item("spPin", "Pinned SP", ServiceSource.SPOTIFY, lastOpenedAt = 10L, isPinned = true)
        val spRegular = item("spReg", "Regular SP", ServiceSource.SPOTIFY, lastOpenedAt = 999L, isPinned = false)
        val yt = item("yt1", "YTM List", ServiceSource.YTM, lastOpenedAt = 500L)

        val spOnly = HubLibrarySortEngine.arrange(
            items = listOf(likedSp(), spRegular, spPinned, yt),
            filter = HubLibraryFilter.SPOTIFY,
            sort = HubLibrarySort.RECENT,
        )
        assertEquals(listOf("liked-songs", "spPin", "spReg"), spOnly.map { it.id })

        val ytOnly = HubLibrarySortEngine.arrange(
            items = listOf(likedSp(), likedYtm(), spRegular, yt),
            filter = HubLibraryFilter.YTM,
            sort = HubLibrarySort.ALPHABETICAL,
        )
        assertEquals(listOf("ytm-liked", "yt1"), ytOnly.map { it.id })
    }

    @Test
    fun downloadedFilterAndSortWorkCorrectly() {
        val dSp = item("d1", "Downloaded Mix", ServiceSource.SPOTIFY, isDownloaded = true, lastOpenedAt = 50L)
        val oSp = item("o1", "Online Mix", ServiceSource.SPOTIFY, isDownloaded = false, lastOpenedAt = 999L)
        val dYt = item("d2", "YTM Offline", ServiceSource.YTM, isDownloaded = true, lastOpenedAt = 0L)

        val downloadedOnly = HubLibrarySortEngine.arrange(
            items = listOf(likedSp(), likedYtm(), dSp, oSp, dYt),
            filter = HubLibraryFilter.DOWNLOADED,
            sort = HubLibrarySort.RECENT,
        )
        assertEquals(listOf("liked-songs", "d1", "d2"), downloadedOnly.map { it.id })

        val downloadedFirst = HubLibrarySortEngine.arrange(
            items = listOf(likedSp(), oSp, dSp, dYt),
            filter = HubLibraryFilter.ALL,
            sort = HubLibrarySort.DOWNLOADED_FIRST,
        )
        assertEquals(listOf("liked-songs", "d1", "d2", "o1"), downloadedFirst.map { it.id })
    }

    @Test
    fun alphabeticalAndByServiceSortsKeepLikedDuoPinned() {
        val zSp = item("z", "Zebra", ServiceSource.SPOTIFY)
        val aYt = item("a", "Alpha", ServiceSource.YTM)

        val alpha = HubLibrarySortEngine.arrange(
            items = listOf(zSp, aYt, likedSp(), likedYtm()),
            filter = HubLibraryFilter.ALL,
            sort = HubLibrarySort.ALPHABETICAL,
        )
        assertEquals(listOf("liked-songs", "ytm-liked", "a", "z"), alpha.map { it.id })

        val bySvc = HubLibrarySortEngine.arrange(
            items = listOf(aYt, zSp, likedSp(), likedYtm()),
            filter = HubLibraryFilter.ALL,
            sort = HubLibrarySort.BY_SERVICE,
        )
        assertEquals(listOf("liked-songs", "ytm-liked", "z", "a"), bySvc.map { it.id })
    }

    @Test
    fun kindFiltersSeparatePlaylistsAlbumsAndArtists() {
        val pl = item("pl1", "My Playlist", ServiceSource.SPOTIFY)
        val al = item("al1", "My Album", ServiceSource.YTM).copy(isPlaylist = false, kind = HubLibraryKind.ALBUM)
        val ar = item("ar1", "My Artist", ServiceSource.SPOTIFY).copy(isPlaylist = false, kind = HubLibraryKind.ARTIST)
        val all = listOf(likedSp(), pl, al, ar)

        assertEquals(
            listOf("liked-songs", "pl1"),
            HubLibrarySortEngine.arrange(all, HubLibraryFilter.PLAYLISTS, HubLibrarySort.RECENT).map { it.id },
        )
        assertEquals(
            listOf("al1"),
            HubLibrarySortEngine.arrange(all, HubLibraryFilter.ALBUMS, HubLibrarySort.RECENT).map { it.id },
        )
        assertEquals(
            listOf("ar1"),
            HubLibrarySortEngine.arrange(all, HubLibraryFilter.ARTISTS, HubLibrarySort.RECENT).map { it.id },
        )
    }

    @Test
    fun combinableFacetsFilterByServiceKindDownloadedAndReset() {
        val spPl = item("spPl", "Spotify Playlist", ServiceSource.SPOTIFY, lastOpenedAt = 10L, isDownloaded = false)
        val spPlDl = item("spPlDl", "Spotify Offline Playlist", ServiceSource.SPOTIFY, lastOpenedAt = 20L, isDownloaded = true)
        val spAlb = item("spAlb", "Spotify Album", ServiceSource.SPOTIFY, isDownloaded = true)
            .copy(isPlaylist = false, kind = HubLibraryKind.ALBUM)
        val ytPlDl = item("ytPlDl", "YTM Offline Playlist", ServiceSource.YTM, isDownloaded = true)
        val ytAlbDl = item("ytAlbDl", "YTM Partial Album", ServiceSource.YTM, isDownloaded = false)
            .copy(isPlaylist = false, kind = HubLibraryKind.ALBUM, downloadedCount = 3, totalCount = 10)
        val ytArt = item("ytArt", "YTM Artist", ServiceSource.YTM)
            .copy(isPlaylist = false, kind = HubLibraryKind.ARTIST)
        val all = listOf(likedSp(), likedYtm(), spPl, spPlDl, spAlb, ytPlDl, ytAlbDl, ytArt)

        // SPOTIFY + PLAYLIST
        assertEquals(
            listOf("liked-songs", "spPlDl", "spPl"),
            HubLibrarySortEngine.arrange(
                all,
                HubLibraryFacets(service = ServiceSource.SPOTIFY, kind = HubLibraryKind.PLAYLIST),
                HubLibrarySort.RECENT,
            ).map { it.id },
        )

        // YTM + DOWNLOADED (includes partial download with downloadedCount > 0)
        assertEquals(
            listOf("ytPlDl", "ytAlbDl"),
            HubLibrarySortEngine.arrange(
                all,
                HubLibraryFacets(downloadedOnly = true, service = ServiceSource.YTM),
                HubLibrarySort.RECENT,
            ).map { it.id },
        )

        // downloadedOnly + kind = ALBUM
        assertEquals(
            listOf("spAlb", "ytAlbDl"),
            HubLibrarySortEngine.arrange(
                all,
                HubLibraryFacets(downloadedOnly = true, kind = HubLibraryKind.ALBUM),
                HubLibrarySort.RECENT,
            ).map { it.id },
        )

        // Service-only preserves native order, while adding kind/downloadedOnly uses active sort
        val spPinned = item("spPin", "Pinned SP", ServiceSource.SPOTIFY, lastOpenedAt = 1L, isPinned = true)
        val spOpened = item("spOpen", "Opened SP", ServiceSource.SPOTIFY, lastOpenedAt = 500L, isPinned = false)
        assertEquals(
            listOf("spPin", "spOpen"),
            HubLibrarySortEngine.arrange(
                listOf(spOpened, spPinned),
                HubLibraryFacets(service = ServiceSource.SPOTIFY),
                HubLibrarySort.RECENT,
            ).map { it.id },
        )
        assertEquals(
            listOf("spOpen", "spPin"),
            HubLibrarySortEngine.arrange(
                listOf(spOpened, spPinned),
                HubLibraryFacets(service = ServiceSource.SPOTIFY, kind = HubLibraryKind.PLAYLIST),
                HubLibrarySort.RECENT,
            ).map { it.id },
        )

        // Reset facets restores full list
        val reset = HubLibrarySortEngine.arrange(all, HubLibraryFacets(), HubLibrarySort.RECENT)
        assertEquals(all.size, reset.size)
    }
}
