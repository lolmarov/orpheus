package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.AlbumsModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFeedDecoupledSwrTest {

    private fun ytmPlaylistItem(id: String, title: String) = YtmParse.Item.PlaylistItem(
        Playlist(
            uri = "ytmusic:playlist:$id",
            name = title,
            description = null,
            owner = "YouTube Music",
            images = emptyList(),
            trackCount = 15,
        ),
    )

    private fun spCard(id: String, name: String) = app.myspoti.api.MediaCard(
        uri = "spotify:playlist:$id",
        kind = app.myspoti.api.MediaKind.PLAYLIST,
        title = name,
        subtitle = "Spotify",
        images = emptyList(),
    )

    @Test
    fun `YTM continuations likedCount history and cache complete while Spotify awaitReady is blocked`() = runBlocking {
        val spReadyGate = CompletableDeferred<Boolean>()
        val ytmCache = InMemoryYtmHomeCache()
        val feed = HomeFeed(
            spotify = object : SpotifyFeedAdapter {
                override val isReady: Boolean = false
                override suspend fun awaitReady(timeoutMs: Long): Boolean = spReadyGate.await()
                override suspend fun homeFeed(facet: String, itemsPerShelf: Int): SpotifyHomeFeed? = null
                override suspend fun madeForYouShelves(): List<Shelf> = emptyList()
                override suspend fun likedCount(): Int? = null
                override suspend fun recentEntries(limit: Int): List<RecentEntry> = emptyList()
                override suspend fun whatsNewAlbums(limit: Int): List<Album> = emptyList()
                override suspend fun newReleases(): List<AlbumsModel> = emptyList()
                override suspend fun chartTracks(limit: Int): List<Track> = emptyList()
            },
            ytm = object : YtmFeedAdapter {
                override suspend fun home(params: String?) = YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Мой супермикс", listOf(ytmPlaylistItem("p1", "Мой супермикс")))),
                    continuation = "tok-2",
                )
                override suspend fun homeMore(continuation: String) = when (continuation) {
                    "tok-2" -> YtmParse.YtmHomePage(
                        shelves = listOf(YtmParse.YtmShelf("Ещё миксы", listOf(ytmPlaylistItem("p2", "Ещё миксы")))),
                        continuation = "tok-3",
                    )
                    "tok-3" -> YtmParse.YtmHomePage(
                        shelves = listOf(YtmParse.YtmShelf("Подборка 3", listOf(ytmPlaylistItem("p3", "Подборка 3")))),
                        continuation = "tok-4",
                    )
                    else -> YtmParse.YtmHomePage()
                }
                override suspend fun mixedForYou() = YtmParse.YtmShelf("Миксы для вас")
                override suspend fun likedCount(): Int = 407
                override suspend fun history(limit: Int): List<Track> = listOf(
                    Track(
                        uri = "ytmusic:track:hist1234567",
                        name = "Hist Track",
                        artists = listOf(app.myspoti.api.ArtistRef("ytmusic:artist:a1", "Artist")),
                        album = null,
                        durationMs = 180_000L,
                        explicit = false,
                        playable = true,
                    ),
                )
                override suspend fun explore() = YtmParse.YtmExplorePage()
                override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
            },
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true, ytmUser = "u1") },
            epochDay = { 20000L },
            ioDispatcher = Dispatchers.Default,
            ytmHomeCache = ytmCache,
        )

        val job = async { feed.loadHome(force = true) }
        withTimeout(2_500L) {
            while (
                feed.homeState.value.ytmShelves.size < 3 ||
                feed.homeState.value.ytmLikedCount != 407 ||
                feed.homeState.value.recentlyPlayed.isEmpty() ||
                feed.homeState.value.loading
            ) {
                delay(15L)
            }
        }
        assertFalse("Spotify must still be blocked", spReadyGate.isCompleted)
        assertEquals(3, feed.homeState.value.ytmShelves.size)
        assertEquals(407, feed.homeState.value.ytmLikedCount)
        assertEquals("tok-4", feed.homeState.value.ytmContinuation)
        assertTrue("Multi-page YTM cache must be saved before Spotify finishes", (ytmCache.load("yt:u1")?.ytmShelves?.size ?: 0) >= 3)
        assertFalse(feed.homeState.value.loading)

        spReadyGate.complete(false)
        job.await()
    }

    @Test
    fun `late Spotify completion does not clobber YTM shelves or continuations`() = runBlocking {
        val spReadyGate = CompletableDeferred<Boolean>()
        val feed = HomeFeed(
            spotify = object : SpotifyFeedAdapter {
                override val isReady: Boolean = false
                override suspend fun awaitReady(timeoutMs: Long): Boolean = spReadyGate.await()
                override suspend fun homeFeed(facet: String, itemsPerShelf: Int): SpotifyHomeFeed? = SpotifyHomeFeed(
                    greeting = "Hi",
                    filters = emptyList(),
                    shelves = listOf(Shelf("spotify:shelf:discover", "Открытия", listOf(spCard("dw", "Discover Weekly")), 1)),
                )
                override suspend fun madeForYouShelves(): List<Shelf> = emptyList()
                override suspend fun likedCount(): Int = 123
                override suspend fun recentEntries(limit: Int): List<RecentEntry> = emptyList()
                override suspend fun whatsNewAlbums(limit: Int): List<Album> = emptyList()
                override suspend fun newReleases(): List<AlbumsModel> = emptyList()
                override suspend fun chartTracks(limit: Int): List<Track> = emptyList()
            },
            ytm = object : YtmFeedAdapter {
                override suspend fun home(params: String?) = YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("YTM 1", listOf(ytmPlaylistItem("y1", "YTM One")))),
                    continuation = "tok-2",
                )
                override suspend fun homeMore(continuation: String) = YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("YTM 2", listOf(ytmPlaylistItem("y2", "YTM Two")))),
                    continuation = "tok-3",
                )
                override suspend fun mixedForYou() = YtmParse.YtmShelf("Mixes")
                override suspend fun likedCount(): Int = 99
                override suspend fun history(limit: Int): List<Track> = emptyList()
                override suspend fun explore() = YtmParse.YtmExplorePage()
                override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
            },
            accounts = { AccountStatus(spotifyConnected = true, spotifyUser = "sp1", ytmConnected = true, ytmUser = "yt1") },
            epochDay = { 20000L },
            ioDispatcher = Dispatchers.Default,
        )

        val job = async { feed.loadHome(force = true) }
        withTimeout(2_500L) {
            while (feed.homeState.value.ytmShelves.size < 2 || feed.homeState.value.ytmContinuation != "tok-3") {
                delay(15L)
            }
        }
        val ytmBeforeSpotify = feed.homeState.value.ytmShelves
        spReadyGate.complete(true)
        job.await()

        val after = feed.homeState.value
        assertEquals(ytmBeforeSpotify, after.ytmShelves)
        assertEquals("tok-3", after.ytmContinuation)
        assertEquals(99, after.ytmLikedCount)
        assertEquals(123, after.spotifyLikedCount)
        assertTrue(after.spotifySections.isNotEmpty())
        assertTrue(after.mainRecommendations.any { it.service == ServiceSource.SPOTIFY })
        assertTrue(after.mainRecommendations.any { it.service == ServiceSource.YTM })
    }
}
