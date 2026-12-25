package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.AlbumsModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFeedGapRegressionTest {

    private class FakeSpotifyFeedAdapter : SpotifyFeedAdapter {
        override var isReady: Boolean = true
        var onAwaitReady: suspend (Long) -> Boolean = { isReady }
        var onHomeFeed: suspend (String, Int) -> SpotifyHomeFeed? = { _, _ -> null }
        var onMadeForYou: suspend () -> List<Shelf> = { emptyList() }
        var onLikedCount: suspend () -> Int? = { null }
        var onRecents: suspend (Int) -> List<RecentEntry> = { emptyList() }
        var onWhatsNew: suspend (Int) -> List<Album> = { emptyList() }
        var onNewReleases: suspend () -> List<AlbumsModel> = { emptyList() }
        var onCharts: suspend (Int) -> List<Track> = { emptyList() }
        var onCategories: suspend () -> List<Category> = { emptyList() }
        var onCategoryPage: suspend (String) -> BrowsePage? = { null }

        override suspend fun awaitReady(timeoutMs: Long): Boolean = onAwaitReady(timeoutMs)
        override suspend fun homeFeed(facet: String, itemsPerShelf: Int): SpotifyHomeFeed? = onHomeFeed(facet, itemsPerShelf)
        override suspend fun madeForYouShelves(): List<Shelf> = onMadeForYou()
        override suspend fun likedCount(): Int? = onLikedCount()
        override suspend fun recentEntries(limit: Int): List<RecentEntry> = onRecents(limit)
        override suspend fun whatsNewAlbums(limit: Int): List<Album> = onWhatsNew(limit)
        override suspend fun newReleases(): List<AlbumsModel> = onNewReleases()
        override suspend fun chartTracks(limit: Int): List<Track> = onCharts(limit)
        override suspend fun categories(): List<Category> = onCategories()
        override suspend fun categoryPage(uri: String): BrowsePage? = onCategoryPage(uri)
    }

    private class FakeYtmFeedAdapter : YtmFeedAdapter {
        var onHome: suspend (String?) -> YtmParse.YtmHomePage = { YtmParse.YtmHomePage() }
        var onHomeMore: suspend (String) -> YtmParse.YtmHomePage = { YtmParse.YtmHomePage() }
        var onMixedForYou: suspend () -> YtmParse.YtmShelf = { YtmParse.YtmShelf("Миксы для вас") }
        var onLikedCount: suspend () -> Int = { 0 }
        var onHistory: suspend (Int) -> List<Track> = { emptyList() }
        var onExplore: suspend () -> YtmParse.YtmExplorePage = { YtmParse.YtmExplorePage() }
        var onSamples: suspend (String?) -> YtmParse.YtmSamplesPage = { YtmParse.YtmSamplesPage() }

        override suspend fun home(params: String?): YtmParse.YtmHomePage = onHome(params)
        override suspend fun homeMore(continuation: String): YtmParse.YtmHomePage = onHomeMore(continuation)
        override suspend fun mixedForYou(): YtmParse.YtmShelf = onMixedForYou()
        override suspend fun likedCount(): Int = onLikedCount()
        override suspend fun history(limit: Int): List<Track> = onHistory(limit)
        override suspend fun explore(): YtmParse.YtmExplorePage = onExplore()
        override suspend fun samples(continuation: String?): YtmParse.YtmSamplesPage = onSamples(continuation)
    }

    private fun ytmPlaylistItem(id: String, title: String) = YtmParse.Item.PlaylistItem(
        Playlist("ytmusic:playlist:$id", title, null, "YTM", emptyList(), 20),
    )

    @Test
    fun gapD4_loadMoreYtmHomeDropsStaleResultsAfterChipClearOrSwitch() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val chipMoreGate = CompletableDeferred<YtmParse.YtmHomePage>()

        yt.onHome = { params ->
            when (params) {
                "chipA" -> YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Chip A Shelf", listOf(ytmPlaylistItem("ca1", "Chip A Mix")))),
                    continuation = "cont-chip-a",
                )
                "chipB" -> YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Chip B Shelf", listOf(ytmPlaylistItem("cb1", "Chip B Mix")))),
                    continuation = "cont-chip-b",
                )
                else -> YtmParse.YtmHomePage(
                    chips = listOf(
                        YtmParse.YtmChip("Chip A", "FEmusic_home", "chipA", false),
                        YtmParse.YtmChip("Chip B", "FEmusic_home", "chipB", false),
                    ),
                    shelves = listOf(YtmParse.YtmShelf("Home Shelf", listOf(ytmPlaylistItem("h1", "Home Mix")))),
                    continuation = "cont-home",
                )
            }
        }
        yt.onHomeMore = { token ->
            if (token == "cont-chip-a") chipMoreGate.await()
            else YtmParse.YtmHomePage()
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
            dailyCategoryCache = InMemoryDailyCategoryCache(),
        )

        feed.loadHome(ytmChipParams = "chipA")
        val moreJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadMoreYtmHome(forChip = true) }
        assertTrue(feed.homeState.value.ytmLoadingMore)

        // Switch to chipB while chipA's continuation is still in flight
        feed.loadHome(ytmChipParams = "chipB")
        assertFalse(feed.homeState.value.ytmLoadingMore)
        assertEquals("chipB", feed.homeState.value.ytmActiveChipParams)

        // Stale chipA continuation finishes late and must NOT pollute chipB state
        chipMoreGate.complete(
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf("Stale Chip A More", listOf(ytmPlaylistItem("ca2", "Stale Mix")))),
                continuation = "cont-chip-a-2",
            ),
        )
        moreJob.join()

        val stateAfterSwitch = feed.homeState.value
        assertEquals("chipB", stateAfterSwitch.ytmActiveChipParams)
        assertEquals(listOf("Chip B Shelf"), stateAfterSwitch.ytmChipShelves.map { it.title })
        assertEquals("cont-chip-b", stateAfterSwitch.ytmChipContinuation)
        assertFalse(stateAfterSwitch.ytmLoadingMore)

        // Also guard against clearYtmChip() racing with in-flight chip continuation
        val clearGate = CompletableDeferred<YtmParse.YtmHomePage>()
        yt.onHomeMore = { clearGate.await() }
        val clearRaceJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadMoreYtmHome(forChip = true) }
        feed.clearYtmChip()
        clearGate.complete(
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf("Stale Chip B More", listOf(ytmPlaylistItem("cb2", "Stale B")))),
                continuation = "cont-chip-b-2",
            ),
        )
        clearRaceJob.join()
        assertEquals(null, feed.homeState.value.ytmActiveChipParams)
        assertTrue(feed.homeState.value.ytmChipShelves.isEmpty())
        assertFalse(feed.homeState.value.ytmLoadingMore)
    }

    @Test
    fun gapD4_loadMoreYtmHomeDropsStaleResultsAfterMoodSwitch() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val homeMoreGate = CompletableDeferred<YtmParse.YtmHomePage>()

        try {
            yt.onHome = {
                YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Initial Shelf", listOf(ytmPlaylistItem("h1", "Home Mix")))),
                    continuation = "cont-load-1",
                )
            }
            yt.onHomeMore = { token ->
                when (token) {
                    "cont-load-1" -> YtmParse.YtmHomePage(continuation = "cont-load-2")
                    "cont-load-2" -> YtmParse.YtmHomePage(continuation = "cont-1")
                    else -> YtmParse.YtmHomePage()
                }
            }

            val feed = HomeFeed(
                spotify = sp,
                ytm = yt,
                accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true) },
                epochDay = { 20_000L },
                clockMs = { 100_000L },
                ioDispatcher = Dispatchers.Unconfined,
                dailyCategoryCache = InMemoryDailyCategoryCache(),
            )

            feed.loadHome()
            assertEquals("cont-1", feed.homeState.value.ytmContinuation)
            yt.onHomeMore = { token ->
                if (token == "cont-1") homeMoreGate.await() else YtmParse.YtmHomePage()
            }

            val moreJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadMoreYtmHome(forChip = false) }
            assertTrue(feed.homeState.value.ytmLoadingMore)

            // Switch mood while main home pagination is in flight
            feed.selectHubMood(HubHomeMood.ENERGY)
            assertEquals(HubHomeMood.ENERGY, feed.homeState.value.hubActiveMood)
            assertFalse(feed.homeState.value.ytmLoadingMore)

            homeMoreGate.complete(
                YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Stale Deep Shelf", listOf(ytmPlaylistItem("h2", "Stale Deep")))),
                    continuation = "cont-2",
                ),
            )
            withTimeout(5_000L) { moreJob.join() }

            val state = feed.homeState.value
            assertEquals(HubHomeMood.ENERGY, state.hubActiveMood)
            assertEquals(listOf("Initial Shelf"), state.ytmShelves.map { it.title })
            assertEquals("cont-1", state.ytmContinuation)
            assertFalse(state.ytmLoadingMore)
        } finally {
            homeMoreGate.cancel()
        }
    }

    @Test
    fun gapD5_loadExploreDoesNotOverwriteInvalidatedExploreState() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val exploreGate = CompletableDeferred<YtmParse.YtmExplorePage>()
        var accountStatus = AccountStatus(spotifyConnected = false, ytmConnected = true)

        yt.onExplore = { exploreGate.await() }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { accountStatus },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
            dailyCategoryCache = InMemoryDailyCategoryCache(),
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadExplore(force = true) }
        assertTrue(feed.exploreState.value.loading)

        // Invalidate (e.g. account disconnected or session reset) while explore is still in flight
        accountStatus = AccountStatus(spotifyConnected = false, ytmConnected = false)
        feed.invalidate()
        assertFalse(feed.exploreState.value.ytmConnected)
        assertFalse(feed.exploreState.value.loading)

        exploreGate.complete(
            YtmParse.YtmExplorePage(
                sections = listOf(YtmParse.YtmShelf("Stale Explore", listOf(ytmPlaylistItem("e1", "Stale Explore Mix")))),
                moods = listOf(YtmParse.YtmMoodTile("Chill", "FEmusic_moods", "p1", 0xFF112233L)),
            ),
        )
        job.join()

        val after = feed.exploreState.value
        assertFalse(after.loading)
        assertFalse(after.ytmConnected)
        assertTrue(after.ytmExploreSections.isEmpty())
        assertTrue(after.exploreShelves.isEmpty())
        assertTrue(after.ytmMoods.isEmpty())
    }

    @Test
    fun gapD6_buildMainRecommendationsAvoidsSlotCollisionAndPrefersValidCoverArt() {
        val releaseRadar = DualRecCard(
            id = "37i9dQZEVXbRR1",
            uri = "spotify:playlist:37i9dQZEVXbRR1",
            title = "Радар новинок",
            subtitle = "Spotify",
            coverUri = "https://img.example/rr.jpg",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val dailyMixNoCover = DualRecCard(
            id = "37i9dQZF1E35a",
            uri = "spotify:playlist:37i9dQZF1E35a",
            title = "Микс дня 1",
            subtitle = "Spotify",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val dailyMixWithCover = DualRecCard(
            id = "37i9dQZF1E35b",
            uri = "spotify:playlist:37i9dQZF1E35b",
            title = "Микс дня 2",
            subtitle = "Spotify",
            coverUri = "https://img.example/dm2.jpg",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )

        // Discover Weekly absent: slot 3 must NOT steal Release Radar, and must prefer valid cover art
        val recsWithFallbackMix = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = listOf(releaseRadar, dailyMixNoCover, dailyMixWithCover),
            ytmCards = emptyList(),
        )
        assertEquals(2, recsWithFallbackMix.size)
        assertEquals("Микс дня 2", recsWithFallbackMix[0].title)
        assertEquals("https://img.example/dm2.jpg", recsWithFallbackMix[0].coverUri)
        assertEquals("Радар новинок", recsWithFallbackMix[1].title)
        assertEquals("https://img.example/rr.jpg", recsWithFallbackMix[1].coverUri)
        assertEquals(2, recsWithFallbackMix.map { it.uri }.distinct().size)

        // Only Release Radar present: slot 3 uses distinct synthetic fallback, slot 4 keeps Release Radar
        val recsOnlyReleaseRadar = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = listOf(releaseRadar),
            ytmCards = emptyList(),
        )
        assertEquals(2, recsOnlyReleaseRadar.size)
        assertEquals("sp-discover-fallback", recsOnlyReleaseRadar[0].id)
        assertEquals("Радар новинок", recsOnlyReleaseRadar[1].title)
        assertNotEquals(recsOnlyReleaseRadar[0].uri, recsOnlyReleaseRadar[1].uri)

        // Duplicate Discover Weekly entries where first has empty cover and second has valid cover
        val dwEmpty = DualRecCard(
            id = "dw-empty",
            uri = "spotify:playlist:37i9dQZEVXc1",
            title = "Открытия недели",
            subtitle = "Spotify",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val dwCovered = DualRecCard(
            id = "dw-covered",
            uri = "spotify:playlist:37i9dQZEVXc1",
            title = "Открытия недели",
            subtitle = "Spotify",
            coverUri = "https://img.example/dw.jpg",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val recsMergedCover = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = listOf(dwEmpty, dwCovered, releaseRadar),
            ytmCards = emptyList(),
        )
        assertEquals(2, recsMergedCover.size)
        assertEquals("https://img.example/dw.jpg", recsMergedCover[0].coverUri)
        assertEquals("https://img.example/rr.jpg", recsMergedCover[1].coverUri)
        assertEquals(2, recsMergedCover.map { it.uri }.distinct().size)

        // Empty official Spotify cards: both synthetic fallbacks must have distinct IDs and distinct URIs
        val emptyFallbacks = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = emptyList(),
            ytmCards = emptyList(),
        )
        assertEquals(2, emptyFallbacks.size)
        assertEquals(2, emptyFallbacks.map { it.id }.distinct().size)
        assertEquals(2, emptyFallbacks.map { it.uri }.distinct().size)
    }

    @Test
    fun section72_coldStartShowsLoadingThenUnavailableAndLateSpotifyRefreshesWithoutResettingYtm() = runBlocking {
        val spReadyGate = CompletableDeferred<Boolean>()
        var spHomeCalls = 0
        var ytHomeCalls = 0
        val sp = FakeSpotifyFeedAdapter().apply {
            isReady = false
            onAwaitReady = { spReadyGate.await() }
            onMadeForYou = {
                spHomeCalls++
                listOf(
                    Shelf(
                        uri = "spotify:section:mfy",
                        title = "Made For You",
                        items = listOf(
                            app.myspoti.api.MediaCard(
                                uri = "spotify:playlist:37i9dQZEVXcDW1",
                                kind = MediaKind.PLAYLIST,
                                title = "Открытия недели",
                                subtitle = "Spotify",
                                images = listOf(app.myspoti.api.Image("https://img.example/dw.jpg", 640, 640)),
                            ),
                            app.myspoti.api.MediaCard(
                                uri = "spotify:playlist:37i9dQZEVXbRR1",
                                kind = MediaKind.PLAYLIST,
                                title = "Радар новинок",
                                subtitle = "Spotify",
                                images = listOf(app.myspoti.api.Image("https://img.example/rr.jpg", 640, 640)),
                            ),
                        ),
                        total = 2,
                    ),
                )
            }
        }
        val yt = FakeYtmFeedAdapter().apply {
            onHome = {
                ytHomeCalls++
                YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("YTM Fast Shelf", listOf(ytmPlaylistItem("yt1", "Мой супермикс")))),
                    continuation = "yt-cont-1",
                )
            }
            onHomeMore = { token ->
                YtmParse.YtmHomePage(continuation = token)
            }
        }
        val spCache = InMemorySpotifyHomeCache()
        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true, spotifyUser = "alice", ytmUser = "yt-alice") },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
            dailyCategoryCache = InMemoryDailyCategoryCache(),
            spotifyHomeCache = spCache,
        )

        val loadJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadHome() }
        // During cold start, Spotify is explicitly LOADING (never prematurely marked UNAVAILABLE).
        assertEquals(SpotifyMixLoadState.LOADING, feed.homeState.value.spotifyMixLoadState)

        // Spotify session timed out / not ready yet -> transitions to UNAVAILABLE with error message, YTM stays ready.
        spReadyGate.complete(false)
        loadJob.join()
        assertEquals(SpotifyMixLoadState.UNAVAILABLE, feed.homeState.value.spotifyMixLoadState)
        assertTrue(!feed.homeState.value.spotifySectionError.isNullOrBlank())
        assertEquals(1, ytHomeCalls)
        assertEquals(listOf("YTM Fast Shelf"), feed.homeState.value.ytmShelves.map { it.title })

        // Now Spotify becomes ready late: concurrent refresh calls coalesce (single-flight) and leave YTM untouched.
        sp.isReady = true
        sp.onAwaitReady = { true }
        val r1 = launch(start = CoroutineStart.UNDISPATCHED) { feed.refreshSpotifySectionIfMissing() }
        val r2 = launch(start = CoroutineStart.UNDISPATCHED) { feed.refreshSpotifySectionIfMissing() }
        r1.join()
        r2.join()

        assertEquals("Single-flight refresh must call Spotify only once", 1, spHomeCalls)
        assertEquals("Targeted Spotify refresh must NOT re-fetch YTM", 1, ytHomeCalls)
        assertEquals(SpotifyMixLoadState.READY, feed.homeState.value.spotifyMixLoadState)
        assertTrue(DualHomeMerge.hasRealSpotifyMixCards(feed.homeState.value.mainRecommendations))
        assertEquals(listOf("YTM Fast Shelf"), feed.homeState.value.ytmShelves.map { it.title })
        assertEquals("yt-cont-1", feed.homeState.value.ytmContinuation)
        assertTrue(DualHomeMerge.hasRealSpotifyMixCards(spCache.load("sp:alice")!!.mainRecommendations))
    }

    @Test
    fun section72_partialSpotifyResponseAndCrossProfileNeverOverwriteGoodCardsOrLeakCache() = runBlocking {
        var activeUser = "alice"
        var returnEmptySpotify = false
        val sp = FakeSpotifyFeedAdapter().apply {
            isReady = true
            onMadeForYou = {
                if (returnEmptySpotify) emptyList()
                else listOf(
                    Shelf(
                        uri = "spotify:section:mfy",
                        title = "Made For You",
                        items = listOf(
                            app.myspoti.api.MediaCard(
                                uri = "spotify:playlist:37i9dQZEVXcDW_$activeUser",
                                kind = MediaKind.PLAYLIST,
                                title = "Открытия недели",
                                subtitle = "Spotify",
                                images = listOf(app.myspoti.api.Image("https://img.example/dw-$activeUser.jpg", 640, 640)),
                            ),
                            app.myspoti.api.MediaCard(
                                uri = "spotify:playlist:37i9dQZEVXbRR_$activeUser",
                                kind = MediaKind.PLAYLIST,
                                title = "Радар новинок",
                                subtitle = "Spotify",
                                images = listOf(app.myspoti.api.Image("https://img.example/rr-$activeUser.jpg", 640, 640)),
                            ),
                        ),
                        total = 2,
                    ),
                )
            }
        }
        val yt = FakeYtmFeedAdapter()
        val spCache = InMemorySpotifyHomeCache()
        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = false, spotifyUser = activeUser) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
            dailyCategoryCache = InMemoryDailyCategoryCache(),
            spotifyHomeCache = spCache,
        )

        // Alice loads real Discover Weekly & Release Radar.
        feed.loadHome(force = true)
        assertTrue(feed.homeState.value.mainRecommendations.any { it.uri == "spotify:playlist:37i9dQZEVXcDW_alice" })
        assertTrue(feed.homeState.value.mainRecommendations.any { it.uri == "spotify:playlist:37i9dQZEVXbRR_alice" })

        // Partial/empty response for Alice must NEVER overwrite her good cards with sp-*-fallback.
        returnEmptySpotify = true
        feed.loadHome(force = true)
        assertTrue(feed.homeState.value.mainRecommendations.any { it.uri == "spotify:playlist:37i9dQZEVXcDW_alice" })
        assertTrue(feed.homeState.value.mainRecommendations.any { it.uri == "spotify:playlist:37i9dQZEVXbRR_alice" })
        assertFalse(feed.homeState.value.mainRecommendations.any { DualHomeMerge.isSyntheticSpotifyFallback(it) })

        // Switching to Bob (with empty response) must NEVER show Alice's cached cards!
        activeUser = "bob"
        feed.invalidate()
        feed.loadHome(force = true)
        assertFalse(
            "Bob must never see Alice's Spotify cards",
            feed.homeState.value.mainRecommendations.any { it.uri.contains("_alice") },
        )
        assertEquals(SpotifyMixLoadState.UNAVAILABLE, feed.homeState.value.spotifyMixLoadState)
        assertTrue(spCache.load("sp:bob") == null)
    }
}
