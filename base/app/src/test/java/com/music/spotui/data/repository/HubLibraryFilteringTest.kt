package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Playlist
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class HubLibraryFilteringTest {
    private class FakeSource : HubLibrarySource {
        var spotifyEntries: List<LibraryEntry> = emptyList()
        var spotifyArtists: List<ArtistsModel> = emptyList()
        var ytmPlaylists: List<Playlist> = emptyList()
        var ytmAlbums: List<Album> = emptyList()
        var ytmArtists: Result<List<Artist>> = Result.success(emptyList())

        override suspend fun fetchSpotifyEntries(
            onPartial: (suspend (List<LibraryEntry>) -> Unit)?,
        ): Result<List<LibraryEntry>> = Result.success(spotifyEntries)

        override suspend fun fetchSpotifyArtists(): Result<List<ArtistsModel>> = Result.success(spotifyArtists)

        override suspend fun fetchYtmPlaylists(): Result<List<Playlist>> = Result.success(ytmPlaylists)

        override suspend fun fetchYtmAlbums(): Result<List<Album>> = Result.success(ytmAlbums)

        override suspend fun fetchYtmArtists(): Result<List<Artist>> = ytmArtists

        override suspend fun resolveOfflineCompositions(
            items: List<HubLibraryItem>,
        ): Map<String, CollectionCompositionInput> = emptyMap()
    }

    @Test
    fun hubLibraryKeepsOnlyExplicitlySavedEntitiesAndSubscribedYtmArtists() = runBlocking {
        val account = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyAccountId = "sp1",
            ytmAccountKey = "ytm1",
        )
        val key = buildLibraryIdentityKey(account)
        val source = FakeSource().apply {
            spotifyEntries = listOf(
                LibraryEntry("folder1", "Folder", "", "", true, folderUri = "spotify:user:me:folder:f1"),
                LibraryEntry("show1", "Show", "", "", false, uri = "spotify:show:show1"),
                LibraryEntry("pl1", "Saved Playlist", "", "", true, uri = "spotify:playlist:pl1"),
                LibraryEntry("al1", "Saved Album", "", "", false, uri = "spotify:album:al1"),
            )
            spotifyArtists = listOf(ArtistsModel("Spotify Artist", "", "spa1"))
            ytmPlaylists = listOf(
                Playlist("ytmusic:playlist:VLgood", "Good Playlist", null, "Me", emptyList(), 3),
                Playlist("ytmusic:artist:UCwrong", "Wrong Kind", null, "Me", emptyList(), 3),
                Playlist("ytmusic:playlist:VLbad:LM", "Liked Music", null, "Me", emptyList(), 3),
            )
            ytmAlbums = listOf(
                Album(
                    uri = "ytmusic:album:good",
                    name = "Good Album",
                    artists = listOf(ArtistRef("uc1", "Artist")),
                    images = emptyList(),
                    type = "album",
                    releaseDate = "2025",
                    trackCount = 5,
                ),
                Album(
                    uri = "ytmusic:playlist:VLwrong",
                    name = "Wrong Kind Album",
                    artists = emptyList(),
                    images = emptyList(),
                    type = "album",
                    releaseDate = "2025",
                    trackCount = 5,
                ),
            )
            ytmArtists = Result.success(
                listOf(Artist(uri = "ytmusic:artist:UCsub1", name = "Subscribed Artist", images = emptyList())),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(source, scope, Dispatchers.Unconfined)
            store.activateAccount(key, account)
            store.refresh(key, account)

            val items = store.state.value.items
            val uris = items.map { it.uri }
            assertTrue("spotify:playlist:pl1" in uris)
            assertTrue("spotify:album:al1" in uris)
            assertTrue("spotify:artist:spa1" in uris)
            assertTrue("ytmusic:playlist:good" in uris)
            assertTrue("ytmusic:album:good" in uris)
            assertTrue("ytmusic:artist:UCsub1" in uris)
            assertFalse(items.any { it.name == "Folder" || it.name == "Show" })
            assertFalse(items.any { it.name == "Wrong Kind" || it.name == "Wrong Kind Album" })
            assertFalse(items.any { it.uri == "ytmusic:playlist:VLbad:LM" })
            assertEquals(9, items.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun subscribedYtmArtistsArePreservedOnRefreshErrorAndClearedOnSuccessfulEmptyResponse() = runBlocking {
        val account = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyAccountId = "sp1",
            ytmAccountKey = "ytm1",
        )
        val key = buildLibraryIdentityKey(account)
        val source = FakeSource().apply {
            spotifyEntries = listOf(
                LibraryEntry("pl1", "Saved Playlist", "", "", true, uri = "spotify:playlist:pl1"),
            )
            ytmArtists = Result.success(
                listOf(Artist(uri = "ytmusic:artist:UCsub", name = "Subscribed Artist", images = emptyList())),
            )
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(source, scope, Dispatchers.Unconfined)
            store.activateAccount(key, account)
            store.refresh(key, account)
            assertTrue(store.state.value.items.any { it.uri == "ytmusic:artist:UCsub" })

            source.ytmArtists = Result.failure(IOException("YTM unavailable"))
            store.refresh(key, account, force = true)

            val afterError = store.state.value
            assertTrue(afterError.ytmFailed)
            assertTrue(
                "Last successful YTM subscriptions must remain on refresh error",
                afterError.items.any { it.kind == HubLibraryKind.ARTIST && it.service == ServiceSource.YTM && it.uri == "ytmusic:artist:UCsub" },
            )
            assertTrue("Spotify data must be preserved", afterError.items.any { it.uri == "spotify:playlist:pl1" })

            source.ytmArtists = Result.success(emptyList())
            store.refresh(key, account, force = true)

            val afterEmptySuccess = store.state.value
            assertFalse(afterEmptySuccess.ytmFailed)
            assertFalse(
                "Successful empty YTM subscriptions response must clear the list",
                afterEmptySuccess.items.any { it.kind == HubLibraryKind.ARTIST && it.service == ServiceSource.YTM },
            )
        } finally {
            scope.cancel()
        }
    }
}
