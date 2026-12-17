package com.music.spotui.ui.components

import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.preferences.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextHeaderTest {

    private fun spotifySong(id: Int, trackId: String) = SongsModel(
        id = id,
        title = "Track $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = if (trackId.isNotBlank()) "spotify:track:$trackId" else "",
        spotifyTrackId = trackId,
    )

    private fun ytmSong(id: Int, videoId: String) = SongsModel(
        id = id,
        title = "YTM Track $id",
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "ytmusic:track:$videoId",
        spotifyTrackId = "",
    )

    private fun page(
        uri: String = "spotify:playlist:pl1",
        type: String = "playlist",
        tracks: List<SongsModel> = emptyList(),
        isBlend: Boolean = false,
    ) = ContextPageModel(
        uri = uri,
        type = type,
        name = "Test Context",
        coverUri = "",
        tracks = tracks,
        isBlend = isBlend,
    )

    @Test
    fun buildDeduplicatesDownloadKeysAndComputesOfflineStats() {
        val t1 = spotifySong(1, "sp1")
        val t1Dup = spotifySong(2, "sp1")
        val t2 = ytmSong(3, "vid2")
        val tBlank = spotifySong(4, "")
        val t3 = spotifySong(5, "sp3")
        val ctx = page(tracks = listOf(t1, t1Dup, t2, tBlank, t3))

        val state = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.HUB,
            isTrackDownloaded = { it.spotifyTrackId == "sp1" },
            trackStatus = { key ->
                when (key) {
                    "ytm:vid2" -> OfflineStatus.Unavailable
                    "sp3" -> OfflineStatus.Downloading(0.4f)
                    else -> null
                }
            },
        )

        assertEquals(listOf("sp1", "ytm:vid2", "sp3"), state.downloadKeys)
        assertEquals(3, state.totalDownloadable)
        assertEquals(1, state.downloadedCount)
        assertEquals(1, state.unavailableCount)
        assertTrue(state.downloadBusy)
        assertTrue(state.showDeleteDownloads)
    }

    @Test
    fun buildMarksDownloadNotBusyWhenOnlyDoneOrFailed() {
        val ctx = page(tracks = listOf(spotifySong(1, "sp1"), spotifySong(2, "sp2")))

        val state = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.SPOTIFY,
            listKeptOffline = true,
            isTrackDownloaded = { false },
            trackStatus = { key ->
                if (key == "sp1") OfflineStatus.Failed else OfflineStatus.Done
            },
        )

        assertFalse(state.downloadBusy)
        assertEquals(0, state.downloadedCount)
        // Native headers only show delete-downloads when downloadedCount > 0.
        assertFalse(state.showDeleteDownloads)
    }

    @Test
    fun hubCinemaForbidsShuffleSortAndMoreMenuOnLikedPages() {
        for (likedType in listOf("liked", "liked-artist", "liked-ytm")) {
            val ctx = page(
                uri = if (likedType == "liked-ytm") "ytmusic:collection:liked" else "spotify:collection:tracks",
                type = likedType,
                tracks = listOf(spotifySong(1, "sp1")),
            )

            val state = ContextHeaderState.build(
                page = ctx,
                appMode = AppMode.HUB,
                editableContext = true,
                canMove = true,
                listKeptOffline = true,
            )

            assertTrue("Expected isLiked for $likedType", state.isLiked)
            assertFalse("Cinema must hide shuffle for $likedType", state.showShuffle)
            assertFalse("Cinema must hide sort for $likedType", state.showSort)
            assertFalse("Cinema must hide more menu for $likedType", state.showMoreMenu)
            assertFalse("Cinema must hide save heart for $likedType", state.showSaveHeart)
            assertFalse("Cinema must hide add-songs for $likedType", state.canAddSongs)
            assertFalse("Cinema must hide drag reorder for $likedType", state.showMoveReorder)
            assertTrue("Hub shows delete-downloads when listKeptOffline", state.showDeleteDownloads)
            assertTrue(state.showModePill)
        }
    }

    @Test
    fun hubCinemaPlaylistAndAlbumPermissionRules() {
        val editablePlaylist = page(
            uri = "spotify:playlist:mine",
            type = "playlist",
            tracks = listOf(spotifySong(1, "sp1")),
        )
        val ownState = ContextHeaderState.build(
            page = editablePlaylist,
            appMode = AppMode.HUB,
            editableContext = true,
            ownPlaylist = true,
        )
        assertTrue(ownState.canAddSongs)
        assertTrue(ownState.canSearch)
        assertFalse(ownState.showSaveHeart)
        assertTrue(ownState.showMoreMenu)
        assertFalse(ownState.showShuffle)
        assertFalse(ownState.showSort)

        val blendPlaylist = editablePlaylist.copy(isBlend = true)
        val blendState = ContextHeaderState.build(
            page = blendPlaylist,
            appMode = AppMode.HUB,
            editableContext = true,
            ownPlaylist = false,
        )
        assertFalse(blendState.canAddSongs)
        assertTrue(blendState.showSaveHeart)
        assertTrue(blendState.showMoreMenu)

        val album = page(uri = "ytmusic:album:MPREb_123", type = "album", tracks = listOf(ytmSong(1, "v1")))
        val albumState = ContextHeaderState.build(page = album, appMode = AppMode.HUB)
        assertTrue(albumState.isYtm)
        assertTrue(albumState.showSaveHeart)
        assertTrue(albumState.showMoreMenu)
        assertFalse(albumState.canSearch)
        assertFalse(albumState.canAddSongs)
    }

    @Test
    fun nativeSpotifyAndYtmPreserveShuffleSortMoreMenuAndReorder() {
        val spotifyLiked = page(
            uri = "spotify:collection:tracks",
            type = "liked",
            tracks = listOf(spotifySong(1, "sp1")),
        )
        val likedState = ContextHeaderState.build(
            page = spotifyLiked,
            appMode = AppMode.SPOTIFY,
            visibleTrackCount = 1,
        )
        assertTrue(likedState.showShuffle)
        assertTrue(likedState.showSort)
        assertTrue(likedState.showMoreMenu)
        assertFalse(likedState.showSaveHeart)
        assertTrue(likedState.canSearch)

        val spotifyPlaylist = page(
            uri = "spotify:playlist:123",
            type = "playlist",
            tracks = listOf(spotifySong(1, "sp1")),
        )
        val emptyVisible = ContextHeaderState.build(
            page = spotifyPlaylist,
            appMode = AppMode.SPOTIFY,
            visibleTrackCount = 0,
            canMove = true,
        )
        assertFalse(emptyVisible.canSearch)
        assertFalse(emptyVisible.showSort)
        assertTrue(emptyVisible.showMoveReorder)

        val ytmPlaylist = page(
            uri = "ytmusic:playlist:PL123",
            type = "playlist",
            tracks = listOf(ytmSong(1, "v1")),
        )
        val ytmState = ContextHeaderState.build(
            page = ytmPlaylist,
            appMode = AppMode.YTM,
            canMove = true,
        )
        assertTrue(ytmState.isYtm)
        assertTrue(ytmState.showShuffle)
        assertTrue(ytmState.showSort)
        assertTrue(ytmState.showMoreMenu)
        assertFalse(ytmState.showMoveReorder)
    }
}
