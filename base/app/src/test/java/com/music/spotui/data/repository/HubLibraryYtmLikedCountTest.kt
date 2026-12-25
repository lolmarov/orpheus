package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.Playlist
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.HubLibraryItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HubLibraryYtmLikedCountTest {
    private class FakeSource(
        var playlists: List<Playlist> = emptyList(),
    ) : HubLibrarySource {
        override suspend fun fetchSpotifyEntries(onPartial: (suspend (List<LibraryEntry>) -> Unit)?): Result<List<LibraryEntry>> =
            Result.success(emptyList())
        override suspend fun fetchSpotifyArtists(): Result<List<ArtistsModel>> = Result.success(emptyList())
        override suspend fun fetchYtmPlaylists(): Result<List<Playlist>> = Result.success(playlists)
        override suspend fun fetchYtmAlbums(): Result<List<Album>> = Result.success(emptyList())
        override suspend fun fetchYtmArtists(): Result<List<Artist>> = Result.success(emptyList())
        override suspend fun resolveOfflineCompositions(items: List<HubLibraryItem>): Map<String, CollectionCompositionInput> = emptyMap()
    }

    @Test
    fun `available liked count is used only for the same connected ytm account`() = runBlocking {
        val account = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyAccountId = "sp1",
            ytmAccountKey = "ytm-a",
        )
        val keyA = buildLibraryIdentityKey(account)
        val keyB = buildLibraryIdentityKey(account.copy(ytmAccountKey = "ytm-b"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(FakeSource(), scope, Dispatchers.Unconfined)
            store.activateAccount(keyA, account)
            store.refresh(keyA, account)

            store.updateYtmLikedAvailableCount(keyA, "ytm-a", 407)!!
            assertEquals(407, store.state.value.ytmLikedAvailableCount)

            assertNull(store.updateYtmLikedAvailableCount(keyA, "ytm-b", 490))
            assertNull(store.updateYtmLikedAvailableCount(keyB, "ytm-a", 490))
            assertNull(store.updateYtmLikedAvailableCount(keyA, null, 490))
            assertNull(store.updateYtmLikedAvailableCount(keyA, "ytm-a", -1))
            assertEquals(407, store.state.value.ytmLikedAvailableCount)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ytm liked music playlists stay excluded in all id forms`() = runBlocking {
        val account = AccountStatus(ytmConnected = true, ytmAccountKey = "ytm-a")
        val key = buildLibraryIdentityKey(account)
        val source = FakeSource(
            playlists = listOf(
                Playlist("ytmusic:playlist:LM", "Liked", null, "Me", emptyList(), 1),
                Playlist("ytmusic:playlist:VLLM", "Liked 2", null, "Me", emptyList(), 1),
                Playlist("ytmusic:playlist:VLbad:LM", "Liked 3", null, "Me", emptyList(), 1),
                Playlist("ytmusic:playlist:VLok", "Real", null, "Me", emptyList(), 1),
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val store = HubLibraryStoreController(source, scope, Dispatchers.Unconfined)
            store.activateAccount(key, account)
            store.refresh(key, account)
            val playlistUris = store.state.value.items.filter { !it.isPinnedLiked && !it.isSystemDownloads }.map { it.uri }
            assertEquals(listOf("ytmusic:playlist:ok"), playlistUris)
        } finally {
            scope.cancel()
        }
    }
}
