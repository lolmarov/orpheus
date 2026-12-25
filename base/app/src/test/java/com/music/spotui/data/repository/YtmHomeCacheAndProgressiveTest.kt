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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmHomeCacheAndProgressiveTest {

    private fun ytmPlaylistItem(id: String, title: String) = YtmParse.Item.PlaylistItem(
        Playlist(
            uri = "ytmusic:playlist:$id",
            name = title,
            description = null,
            owner = "YouTube Music",
            images = emptyList(),
            trackCount = 20,
        ),
    )

    @Test
    fun `loadHome emits YTM Page-1 before Spotify awaitReady and YTM homeMore complete`() = runBlocking {
        val spReadyGate = CompletableDeferred<Boolean>()
        val ytmMoreGate = CompletableDeferred<YtmParse.YtmHomePage>()
        val ytmCache = InMemoryYtmHomeCache()
        val ytmShelf = YtmParse.YtmShelf(
            title = "Мой супермикс",
            items = listOf(ytmPlaylistItem("RDTMAK5uy_supermix", "Мой супермикс")),
        )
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
                    shelves = listOf(ytmShelf),
                    continuation = "tok-2",
                )
                override suspend fun homeMore(continuation: String) = ytmMoreGate.await()
                override suspend fun mixedForYou() = YtmParse.YtmShelf("Миксы для вас")
                override suspend fun likedCount(): Int = 407
                override suspend fun history(limit: Int): List<Track> = emptyList()
                override suspend fun explore() = YtmParse.YtmExplorePage()
                override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
            },
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true, ytmUser = "u1") },
            epochDay = { 20000L },
            ioDispatcher = Dispatchers.Default,
            ytmHomeCache = ytmCache,
        )

        val job = async<Unit> { feed.loadHome(force = true) }
        withTimeout(2_000L) {
            while (feed.homeState.value.ytmShelves.isEmpty()) {
                kotlinx.coroutines.delay(10L)
            }
        }
        assertEquals("Мой супермикс", feed.homeState.value.ytmShelves.first().title)
        assertTrue("YTM cache should be persisted on Page-1", ytmCache.load("yt:u1") != null)
        assertTrue("Spotify should not have finished yet", !spReadyGate.isCompleted)

        ytmMoreGate.complete(YtmParse.YtmHomePage())
        spReadyGate.complete(false)
        job.await()
    }

    @Test
    fun `fresh HomeFeed hydrates YTM shelves from cache immediately`() = runBlocking {
        val ytmCache = InMemoryYtmHomeCache()
        val cachedShelf = DualRecSection(
            id = "s1",
            title = "Мой супермикс",
            service = ServiceSource.YTM,
            cards = listOf(
                DualRecCard(
                    id = "c1",
                    uri = "ytmusic:playlist:c1",
                    title = "Мой супермикс",
                    subtitle = "YT Music",
                    coverUri = "",
                    service = ServiceSource.YTM,
                ),
            ),
        )
        ytmCache.save(
            PersistedYtmHomeCache(
                profileId = "yt:u1",
                mainRecommendations = cachedShelf.cards,
                ytmShelf = cachedShelf.cards,
                ytmShelves = listOf(cachedShelf),
                ytmListenAgain = emptyList(),
                ytmQuickPicks = emptyList(),
                ytmVideos = emptyList(),
                ytmChips = emptyList(),
                savedAtMs = 1L,
            ),
        )
        val homeGate = CompletableDeferred<YtmParse.YtmHomePage>()
        val feed = HomeFeed(
            spotify = object : SpotifyFeedAdapter {
                override val isReady: Boolean = false
                override suspend fun homeFeed(facet: String, itemsPerShelf: Int): SpotifyHomeFeed? = null
                override suspend fun madeForYouShelves(): List<Shelf> = emptyList()
                override suspend fun likedCount(): Int? = null
                override suspend fun recentEntries(limit: Int): List<RecentEntry> = emptyList()
                override suspend fun whatsNewAlbums(limit: Int): List<Album> = emptyList()
                override suspend fun newReleases(): List<AlbumsModel> = emptyList()
                override suspend fun chartTracks(limit: Int): List<Track> = emptyList()
            },
            ytm = object : YtmFeedAdapter {
                override suspend fun home(params: String?) = homeGate.await()
                override suspend fun homeMore(continuation: String) = YtmParse.YtmHomePage()
                override suspend fun mixedForYou() = YtmParse.YtmShelf("Миксы для вас")
                override suspend fun likedCount(): Int = 0
                override suspend fun history(limit: Int): List<Track> = emptyList()
                override suspend fun explore() = YtmParse.YtmExplorePage()
                override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
            },
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true, ytmUser = "u1") },
            epochDay = { 20000L },
            ioDispatcher = Dispatchers.Default,
            ytmHomeCache = ytmCache,
        )

        val job = async<Unit> { feed.loadHome(force = true) }
        withTimeout(1_000L) {
            while (feed.homeState.value.ytmShelves.isEmpty()) {
                kotlinx.coroutines.delay(10L)
            }
        }
        assertEquals("Мой супермикс", feed.homeState.value.ytmShelves.first().title)
        homeGate.complete(YtmParse.YtmHomePage())
        job.await()
    }

    @Test
    fun `Page-1 emission preserves richer cached multi-page YTM shelves and clears loading when Spotify disconnected`() = runBlocking {
        val ytmCache = InMemoryYtmHomeCache()
        val cachedShelves = listOf(
            DualRecSection(
                id = "s1", title = "Мой супермикс", service = ServiceSource.YTM,
                cards = listOf(DualRecCard("c1", "ytmusic:playlist:c1", "Мой супермикс", "YT Music", "", ServiceSource.YTM)),
            ),
            DualRecSection(
                id = "s2", title = "Архивный микс", service = ServiceSource.YTM,
                cards = listOf(DualRecCard("c2", "ytmusic:playlist:c2", "Архивный микс", "YT Music", "", ServiceSource.YTM)),
            ),
        )
        ytmCache.save(
            PersistedYtmHomeCache(
                profileId = "yt:ytm_channel_stable1",
                mainRecommendations = cachedShelves.flatMap { it.cards },
                ytmShelf = cachedShelves.flatMap { it.cards },
                ytmShelves = cachedShelves,
                ytmListenAgain = emptyList(),
                ytmQuickPicks = emptyList(),
                ytmVideos = emptyList(),
                ytmChips = emptyList(),
                savedAtMs = 1L,
            ),
        )
        val ytmMoreGate = CompletableDeferred<YtmParse.YtmHomePage>()
        val feed = HomeFeed(
            spotify = object : SpotifyFeedAdapter {
                override val isReady: Boolean = false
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
                    shelves = listOf(YtmParse.YtmShelf("Мой супермикс", listOf(ytmPlaylistItem("c1", "Мой супермикс")))),
                    continuation = "tok-2",
                )
                override suspend fun homeMore(continuation: String) = ytmMoreGate.await()
                override suspend fun mixedForYou() = YtmParse.YtmShelf("Миксы для вас")
                override suspend fun likedCount(): Int = 407
                override suspend fun history(limit: Int): List<Track> = emptyList()
                override suspend fun explore() = YtmParse.YtmExplorePage()
                override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
            },
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true, ytmUser = "Display Name") },
            epochDay = { 20000L },
            ioDispatcher = Dispatchers.Default,
            ytmHomeCache = ytmCache,
            ytmAccountKeyProvider = { "ytm_channel_stable1" },
        )

        val job = async<Unit> { feed.loadHome(force = true) }
        withTimeout(2_000L) {
            while (feed.homeState.value.ytmShelves.isEmpty() || feed.homeState.value.loading) {
                kotlinx.coroutines.delay(10L)
            }
        }
        assertTrue("Richer cached multi-page shelves must not shrink on Page-1", feed.homeState.value.ytmShelves.size >= 2)
        ytmMoreGate.complete(YtmParse.YtmHomePage())
        job.await()
    }
}
