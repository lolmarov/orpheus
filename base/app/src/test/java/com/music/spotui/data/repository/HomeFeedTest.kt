package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.ArtistRef
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.Image
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.RecentItem
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.preferences.PinnedShelfRef
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFeedTest {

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
        var onPlaylistInfo: suspend (String) -> Playlist? = { null }
        var onPlaylistFirstTrackCover: suspend (String) -> String? = { null }
        var onFindReleaseRadar: suspend () -> Playlist? = { null }
        var onSearchPlaylists: suspend (String, Int) -> List<Playlist> = { _, _ -> emptyList() }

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
        override suspend fun playlistInfo(uri: String): Playlist? = onPlaylistInfo(uri)
        override suspend fun playlistFirstTrackCover(uri: String): String? = onPlaylistFirstTrackCover(uri)
        override suspend fun findReleaseRadarPlaylist(): Playlist? = onFindReleaseRadar()
        override suspend fun searchPlaylists(query: String, limit: Int): List<Playlist> = onSearchPlaylists(query, limit)
    }

    private class FakeYtmFeedAdapter : YtmFeedAdapter {
        var onHome: suspend (String?) -> YtmParse.YtmHomePage = { YtmParse.YtmHomePage() }
        var onHomeMore: suspend (String) -> YtmParse.YtmHomePage = { YtmParse.YtmHomePage() }
        var onMixedForYou: suspend () -> YtmParse.YtmShelf = { YtmParse.YtmShelf("Миксы для вас") }
        var onLikedCount: suspend () -> Int = { 0 }
        var onHistory: suspend (Int) -> List<Track> = { emptyList() }
        var onExplore: suspend () -> YtmParse.YtmExplorePage = { YtmParse.YtmExplorePage() }
        var onSamples: suspend (String?) -> YtmParse.YtmSamplesPage = { YtmParse.YtmSamplesPage() }
        var onSearchPlaylists: suspend (String, Int) -> List<Playlist> = { _, _ -> emptyList() }

        override suspend fun home(params: String?): YtmParse.YtmHomePage = onHome(params)
        override suspend fun homeMore(continuation: String): YtmParse.YtmHomePage = onHomeMore(continuation)
        override suspend fun mixedForYou(): YtmParse.YtmShelf = onMixedForYou()
        override suspend fun likedCount(): Int = onLikedCount()
        override suspend fun history(limit: Int): List<Track> = onHistory(limit)
        override suspend fun explore(): YtmParse.YtmExplorePage = onExplore()
        override suspend fun samples(continuation: String?): YtmParse.YtmSamplesPage = onSamples(continuation)
        override suspend fun searchPlaylists(query: String, limit: Int): List<Playlist> = onSearchPlaylists(query, limit)
    }

    private fun spTrack(id: String, name: String, artist: String) = Track(
        uri = "spotify:track:$id",
        name = name,
        durationMs = 200_000L,
        artists = listOf(ArtistRef("spotify:artist:a1", artist)),
        album = null,
    )

    private fun ytTrack(id: String, name: String, artist: String) = Track(
        uri = "ytmusic:track:$id",
        name = name,
        durationMs = 190_000L,
        artists = listOf(ArtistRef("ytmusic:artist:UC1", artist)),
        album = null,
    )

    @Test
    fun loadHomeMergesYtmMixedShelfPrefetchesContinuationsAndBuildsRecentsAndDailyToday() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        var currentEpochDay = 20_000L
        var pinned = emptySet<String>()
        var moreCalls = 0

        sp.onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый вечер",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:0JQ5DAnM3wGh0gz1MXnu4d",
                        title = "Твои плейлисты",
                        items = listOf(MediaCard("spotify:playlist:user1", MediaKind.PLAYLIST, "EveryDayMix", "User", emptyList())),
                        total = 1,
                    ),
                    Shelf(
                        uri = "spotify:section:podcasts",
                        title = "Ваши подкасты",
                        items = listOf(MediaCard("spotify:show:s1", MediaKind.SHOW, "Podcast", "Host", emptyList())),
                        total = 1,
                    ),
                    Shelf(
                        uri = "spotify:section:genre",
                        title = "Мои миксы: жанры",
                        items = listOf(
                            MediaCard("spotify:playlist:37i9dQZF1EIx", MediaKind.PLAYLIST, "Indie Mix", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:37i9dQZF1EIy", MediaKind.PLAYLIST, "Rock Mix", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:37i9dQZF1EIz", MediaKind.PLAYLIST, "Synth Mix", "Spotify", emptyList()),
                        ),
                        total = 3,
                    ),
                ),
            )
        }
        sp.onMadeForYou = {
            listOf(
                Shelf(
                    uri = "spotify:section:made-for-you",
                    title = "Только для тебя",
                    items = listOf(
                        MediaCard("spotify:playlist:37i9dQZEVXc1", MediaKind.PLAYLIST, "Открытия недели", "Spotify", emptyList()),
                        MediaCard("spotify:playlist:37i9dQZEVX2", MediaKind.PLAYLIST, "Радар новинок", "Spotify", emptyList()),
                        MediaCard("spotify:playlist:37i9dQZEVX3", MediaKind.PLAYLIST, "Микс дня 1", "Spotify", emptyList()),
                    ),
                    total = 3,
                ),
            )
        }
        sp.onLikedCount = { 42 }
        sp.onRecents = {
            listOf(
                RecentEntry(RecentItem("spotify:collection:tracks", MediaKind.COLLECTION, "Liked Songs", null, emptyList())),
                RecentEntry(RecentItem("spotify:track:spT1", MediaKind.TRACK, "Song (feat. Guest)", "Artist A", emptyList(), 210_000L)),
                RecentEntry(RecentItem("spotify:album:spA1", MediaKind.ALBUM, "Album A", "Artist A", emptyList())),
            )
        }

        val supermixPl = Playlist("ytmusic:playlist:RDTMAK5uy_super", "Мой супермикс", null, "YTM", emptyList(), 50)
        val forYouPl = Playlist("ytmusic:playlist:RDTMAK5uy_disc", "Рекомендации для вас", null, "YTM", emptyList(), 30)
        val replayPl = Playlist("ytmusic:playlist:RDTMAK5uy_rep", "Риплей Микс", null, "YTM", emptyList(), 20)
        val genrePl = Playlist("ytmusic:playlist:PL_N1", "Ночной синт", null, "YTM", emptyList(), 20)
        val genrePl2 = Playlist("ytmusic:playlist:PL_N2", "Дневной синт", null, "YTM", emptyList(), 20)
        val genrePl3 = Playlist("ytmusic:playlist:PL_N3", "Утренний синт", null, "YTM", emptyList(), 20)
        val moodPl = Playlist("ytmusic:playlist:PL_M1", "Фокус микс", null, "YTM", emptyList(), 20)
        val moodPl2 = Playlist("ytmusic:playlist:PL_M2", "Чилл микс", null, "YTM", emptyList(), 20)
        val moodPl3 = Playlist("ytmusic:playlist:PL_M3", "Драйв микс", null, "YTM", emptyList(), 20)

        yt.onHome = {
            YtmParse.YtmHomePage(
                chips = listOf(YtmParse.YtmChip("Расслабиться", "FEmusic_home", "chip=relax", selected = false)),
                quickPicks = listOf(ytTrack("qp1", "Quick 1", "QA")),
                shelves = listOf(
                    YtmParse.YtmShelf(
                        title = "Миксы для вас",
                        items = listOf(YtmParse.Item.PlaylistItem(replayPl), YtmParse.Item.PlaylistItem(forYouPl)),
                    ),
                ),
                videos = listOf(YtmParse.YtmVideoCard("vid1", "Live 1", "Art", "https://img/1.jpg", "3:10")),
                continuation = "cont-1",
            )
        }
        yt.onMixedForYou = {
            YtmParse.YtmShelf(
                title = "Миксы для вас",
                items = listOf(YtmParse.Item.PlaylistItem(supermixPl)),
            )
        }
        yt.onHomeMore = { token ->
            moreCalls++
            when (token) {
                "cont-1" -> YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Новые релизы",
                            items = listOf(
                                YtmParse.Item.PlaylistItem(genrePl),
                                YtmParse.Item.PlaylistItem(genrePl2),
                                YtmParse.Item.PlaylistItem(genrePl3),
                            ),
                        ),
                    ),
                    videos = listOf(YtmParse.YtmVideoCard("vid2", "Live 2", "Art", "https://img/2.jpg", "4:00")),
                    continuation = "cont-2",
                )
                "cont-2" -> YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Подборки настроения",
                            items = listOf(
                                YtmParse.Item.PlaylistItem(moodPl),
                                YtmParse.Item.PlaylistItem(moodPl2),
                                YtmParse.Item.PlaylistItem(moodPl3),
                            ),
                        ),
                    ),
                    continuation = "cont-3",
                )
                else -> error("Should prefetch at most 2 continuation pages")
            }
        }
        yt.onLikedCount = { 77 }
        yt.onHistory = {
            listOf(ytTrack("ytT1", "YT Song", "YT Artist"))
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { currentEpochDay },
            pinnedKeys = { pinned },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        val state = feed.homeState.value

        assertFalse(state.loading)
        assertEquals(2, moreCalls)
        assertEquals("cont-3", state.ytmContinuation)
        assertEquals(42, state.spotifyLikedCount)
        assertEquals(77, state.ytmLikedCount)

        // Strict 4 main recommendations without EveryDayMix or Риплей Микс
        assertEquals(
            listOf("Мой супермикс", "Рекомендации для вас", "Открытия недели", "Радар новинок"),
            state.mainRecommendations.map { it.title },
        )

        // Spotify sections: personal history and podcasts excluded, native home order preserved before Made for You
        assertEquals(listOf("Мои миксы: жанры", "Только для тебя"), state.spotifySections.map { it.title })
        assertFalse(state.spotifySections[0].isDeep)
        assertTrue(state.spotifySections[1].isDeep)

        // YTM sections: mixedForYou merged into «Миксы для вас», plus prefetched shelves
        assertEquals(listOf("Миксы для вас", "Новые релизы", "Подборки настроения"), state.ytmShelves.map { it.title })
        assertTrue(state.ytmShelves.first().cards.any { it.title == "Мой супермикс" })
        assertEquals(listOf("vid1", "vid2"), state.ytmVideos.map { it.videoId })

        // Merged recents exclude :collection and interleave Spotify + YTM
        assertEquals(listOf("spT1", "ytT1", "spA1"), state.recentlyPlayed.map { it.id })
        assertEquals("spT1", state.lastHistoryTrack?.id)
        assertEquals("spotify:track:spT1|Song Artist A", state.lastHistoryTrack?.playUrl)

        // Daily today shelves computed inside HomeFeed and reactive to pinned refs
        assertTrue(state.dailyTodayShelves.isNotEmpty())
        val firstDayTitles = state.dailyTodayShelves.map { it.title }
        val pinSp = state.spotifySections.first()
        val afterPin = feed.dailyTodayShelves(
            listOf(PinnedShelfRef(ServiceSource.SPOTIFY, pinSp.stableKey, pinSp.title)),
        )
        assertTrue(afterPin.none { it.stableKey == pinSp.stableKey })
        assertTrue(firstDayTitles.contains(pinSp.title))

        // Chip reload skips mixedForYou and continuation prefetch, and stays isolated from Hub's main shelves
        val hubYtmBeforeChip = feed.homeState.value.ytmShelves.map { it.title }
        val hubTodayBeforeChip = feed.homeState.value.dailyTodayShelves.map { it.title }
        moreCalls = 0
        yt.onHome = { params ->
            assertEquals("chip=relax", params)
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf(title = "Для отдыха", items = listOf(YtmParse.Item.PlaylistItem(moodPl)))),
                continuation = "chip-cont-1",
            )
        }
        feed.loadHome(force = true, ytmChipParams = "chip=relax")
        assertEquals(0, moreCalls)
        assertEquals("chip=relax", feed.homeState.value.ytmActiveChipParams)
        assertEquals(listOf("Для отдыха"), feed.homeState.value.ytmChipShelves.map { it.title })
        assertEquals("chip-cont-1", feed.homeState.value.ytmChipContinuation)
        assertEquals(hubYtmBeforeChip, feed.homeState.value.ytmShelves.map { it.title })
        assertEquals(hubTodayBeforeChip, feed.homeState.value.dailyTodayShelves.map { it.title })

        feed.clearYtmChip()
        assertNull(feed.homeState.value.ytmActiveChipParams)
        assertTrue(feed.homeState.value.ytmChipShelves.isEmpty())
    }

    @Test
    fun loadHomeLatestGenerationGateDiscardsStaleConcurrentResponse() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val firstGate = CompletableDeferred<Unit>()
        val firstEntered = CompletableDeferred<Unit>()
        var callCount = 0

        yt.onHome = {
            callCount++
            if (callCount == 1) {
                firstEntered.complete(Unit)
                firstGate.await()
                YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Устаревшая полка",
                            items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:PL_OLD", "Old Mix", null, "YTM", emptyList(), 5))),
                        ),
                    ),
                )
            } else {
                YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Актуальная полка",
                            items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:PL_NEW", "New Mix", null, "YTM", emptyList(), 5))),
                        ),
                    ),
                )
            }
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true) },
            epochDay = { 20_000L },
            ioDispatcher = Dispatchers.Default,
        )

        val job1 = launch { feed.loadHome(force = true) }
        firstEntered.await()
        val job2 = launch { feed.loadHome(force = true) }
        job2.join()
        firstGate.complete(Unit)
        job1.join()

        val state = feed.homeState.value
        assertFalse(state.loading)
        assertEquals(listOf("Актуальная полка"), state.ytmShelves.map { it.title })
    }

    @Test
    fun loadHomeResetsLoadingFlagWhenAdaptersThrow() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        sp.onHomeFeed = { _, _ -> throw IllegalStateException("network down") }
        yt.onHome = { throw IllegalStateException("ytm down") }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome(force = true)
        assertFalse(feed.homeState.value.loading)
    }

    @Test
    fun loadMoreYtmHomeAppendsDeduplicatedShelvesAndVideos() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val pl1 = Playlist("ytmusic:playlist:PL1", "Mix 1", null, "YTM", emptyList(), 10)
        val pl2 = Playlist("ytmusic:playlist:PL2", "Mix 2", null, "YTM", emptyList(), 10)
        val pl3 = Playlist("ytmusic:playlist:PL3", "Mix 3", null, "YTM", emptyList(), 10)

        yt.onHome = {
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf("Подборки YouTube Music", items = listOf(YtmParse.Item.PlaylistItem(pl1)))),
                videos = listOf(YtmParse.YtmVideoCard("v1", "Clip 1", "Art", "https://img/1.jpg")),
                continuation = "c1",
            )
        }
        yt.onHomeMore = { token ->
            when (token) {
                "c1" -> YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Подборки YouTube Music", items = listOf(YtmParse.Item.PlaylistItem(pl2)))),
                    continuation = "c2",
                )
                "c2" -> YtmParse.YtmHomePage(continuation = "c3")
                "c3" -> YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf("Подборки YouTube Music", items = listOf(YtmParse.Item.PlaylistItem(pl2))),
                        YtmParse.YtmShelf("Подборки YouTube Music", items = listOf(YtmParse.Item.PlaylistItem(pl3))),
                    ),
                    videos = listOf(
                        YtmParse.YtmVideoCard("v1", "Clip 1", "Art", "https://img/1.jpg"),
                        YtmParse.YtmVideoCard("v2", "Clip 2", "Art", "https://img/2.jpg"),
                    ),
                    continuation = null,
                )
                else -> YtmParse.YtmHomePage()
            }
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true) },
            epochDay = { 20_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        assertEquals("c3", feed.homeState.value.ytmContinuation)

        feed.loadMoreYtmHome()
        val afterMore = feed.homeState.value
        assertFalse(afterMore.ytmLoadingMore)
        assertNull(afterMore.ytmContinuation)
        assertEquals(3, afterMore.ytmShelves.size)
        val ids = afterMore.ytmShelves.map { it.id }
        assertEquals(ids.distinct().size, ids.size)
        assertEquals(listOf("v1", "v2"), afterMore.ytmVideos.map { it.videoId })

        // Calling again with null continuation is a safe no-op
        feed.loadMoreYtmHome()
        assertEquals(3, feed.homeState.value.ytmShelves.size)
    }

    @Test
    fun loadExploreBuildsSpReleaseCardsInterleavesReleasesAndPopulatesCharts() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()

        sp.onWhatsNew = {
            listOf(
                Album(
                    uri = "spotify:album:alb1",
                    name = "WhatsNew Album",
                    artists = listOf(ArtistRef("spotify:artist:a1", "Artist Sp")),
                    images = emptyList(),
                    type = "SINGLE",
                    releaseDate = "2026-12-01",
                    trackCount = 1,
                ),
            )
        }
        sp.onNewReleases = {
            listOf(
                // Duplicate of alb1 should be deduplicated by URI
                AlbumsModel(id = 1, artists = "Artist Sp", coverUri = "", name = "WhatsNew Album", time = "2026", spotifyId = "alb1"),
                AlbumsModel(id = 2, artists = "Artist Sp 2", coverUri = "https://img/sp2.jpg", name = "New Release 2", time = "2026", spotifyId = "alb2"),
            )
        }
        sp.onCharts = {
            listOf(spTrack("c1", "Chart Song (ft. X)", "Chart Artist"))
        }

        yt.onExplore = {
            YtmParse.YtmExplorePage(
                newReleases = listOf(
                    Album("ytmusic:album:MPRE1", "YTM Album", listOf(ArtistRef("ytmusic:artist:UC1", "YT Artist")), emptyList(), "album", "2026", 10),
                ),
                moods = listOf(
                    YtmParse.YtmMoodTile("Synthwave", "FEmusic_moods", "p_synth", 0xFF123456L),
                ),
                charts = listOf(ytTrack("yc1", "YTM Chart 1", "YC Artist")),
                videos = listOf(YtmParse.YtmVideoCard("ev1", "Explore Video", "EV Artist", "https://img/ev1.jpg", "2:45")),
                sections = listOf(
                    YtmParse.YtmShelf(
                        title = "Тренды",
                        items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:PL_TR", "Trending Mix", null, "YTM", emptyList(), 20))),
                    ),
                ),
                navButtons = listOf(YtmParse.YtmMoodTile("Новые релизы", "FEmusic_new_releases", null, null)),
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadExplore()
        val state = feed.exploreState.value

        assertFalse(state.loading)
        assertEquals(listOf("WhatsNew Album", "YTM Album", "New Release 2"), state.newReleases.map { it.title })
        assertEquals("spotify:track:c1|Chart Song Chart Artist", state.spotifyCharts.single().track.playUrl)
        assertEquals("YTM Chart 1", state.ytmCharts.single().track.title)
        assertEquals("Explore Video", state.videosAndLives.single().title)
        assertEquals("Тренды", state.ytmExploreSections.single().title)
        assertEquals("Новые релизы", state.ytmNavButtons.single().title)
        assertTrue(state.moods.any { it.title == "Synthwave" })
    }

    @Test
    fun sectionsForProvidesServiceFallbackWhenSectionsEmptyButShelfNonEmpty() {
        val feed = HomeFeed(
            spotify = FakeSpotifyFeedAdapter(),
            ytm = FakeYtmFeedAdapter(),
            accounts = { AccountStatus() },
            epochDay = { 20_000L },
        )
        val spCard = DualRecCard("1", "spotify:playlist:1", "Mix 1", "Spotify", "", ServiceSource.SPOTIFY)
        val ytCard = DualRecCard("2", "ytmusic:playlist:2", "Mix 2", "YTM", "", ServiceSource.YTM)
        val state = DualHomeState(
            spotifyShelf = listOf(spCard),
            ytmShelf = listOf(ytCard),
        )

        val spSections = feed.sectionsFor(ServiceSource.SPOTIFY, state)
        val ytSections = feed.sectionsFor(ServiceSource.YTM, state)

        assertEquals("Рекомендации Spotify", spSections.single().title)
        assertEquals(listOf(spCard), spSections.single().cards)
        assertEquals("Подборки YouTube Music", ytSections.single().title)
        assertEquals(listOf(ytCard), ytSections.single().cards)
    }

    @Test
    fun loadHomeWaitsForSpotifyReadinessAndPreservesServiceSectionsOnTransientFailure() = runBlocking {
        val sp = FakeSpotifyFeedAdapter().apply { isReady = false }
        val yt = FakeYtmFeedAdapter()
        var spFailNow = false

        val spShelves = listOf(
            Shelf(
                uri = "spotify:section:rel",
                title = "Новые релизы",
                items = listOf(
                    MediaCard("spotify:album:a1", MediaKind.ALBUM, "A1", "Artist 1", emptyList()),
                    MediaCard("spotify:album:a2", MediaKind.ALBUM, "A2", "Artist 2", emptyList()),
                    MediaCard("spotify:album:a3", MediaKind.ALBUM, "A3", "Artist 3", emptyList()),
                ),
                total = 3,
            ),
        )
        sp.onAwaitReady = {
            if (!spFailNow) {
                sp.isReady = true
                true
            } else {
                false
            }
        }
        sp.onHomeFeed = { _, _ ->
            if (spFailNow) null else SpotifyHomeFeed("Добрый вечер", emptyList(), spShelves)
        }
        val ytShelves = listOf(
            YtmParse.YtmShelf(
                title = "Хиты дня",
                items = listOf(
                    YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:y1", "Y1", null, "YTM", emptyList(), 10)),
                    YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:y2", "Y2", null, "YTM", emptyList(), 10)),
                    YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:y3", "Y3", null, "YTM", emptyList(), 10)),
                ),
            ),
        )
        yt.onHome = { YtmParse.YtmHomePage(shelves = ytShelves) }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 42_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Cold start: isReady starts false, awaitReady waits -> both Spotify & YTM arrive
        feed.loadHome()
        assertEquals(listOf("Новые релизы"), feed.homeState.value.spotifySections.map { it.title })
        assertEquals(listOf("Хиты дня"), feed.homeState.value.ytmShelves.map { it.title })

        // Transient Spotify failure must NOT wipe existing spotifySections / Hub mix
        spFailNow = true
        sp.isReady = false
        feed.loadHome(force = true)
        assertEquals(listOf("Новые релизы"), feed.homeState.value.spotifySections.map { it.title })
        assertTrue(feed.homeState.value.dailyTodayShelves.any { it.service == ServiceSource.SPOTIFY })
        assertTrue(feed.homeState.value.dailyTodayShelves.any { it.service == ServiceSource.YTM })

        // Transient YTM empty response must NOT wipe existing ytmShelves
        spFailNow = false
        sp.isReady = true
        yt.onHome = { YtmParse.YtmHomePage() }
        feed.loadHome(force = true)
        assertEquals(listOf("Хиты дня"), feed.homeState.value.ytmShelves.map { it.title })
        assertEquals(listOf("Новые релизы"), feed.homeState.value.spotifySections.map { it.title })
    }

    @Test
    fun loadMoreYtmHomePaginatesChipSeparatelyFromUnfilteredHub() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        yt.onHome = { params ->
            when (params) {
                "workout" -> YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Тренировка", listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:w1", "W1", null, "YTM", emptyList(), 10))))),
                    videos = listOf(YtmParse.YtmVideoCard("vw1", "Workout Vid", "A", "https://img/w1.jpg", "3:00")),
                    continuation = "chip-c1",
                )
                else -> YtmParse.YtmHomePage(
                    shelves = listOf(YtmParse.YtmShelf("Главная полка", listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:h1", "H1", null, "YTM", emptyList(), 10))))),
                )
            }
        }
        yt.onHomeMore = { token ->
            assertEquals("chip-c1", token)
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf("Ещё тренировка", listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:w2", "W2", null, "YTM", emptyList(), 10))))),
                videos = listOf(YtmParse.YtmVideoCard("vw2", "Workout Vid 2", "B", "https://img/w2.jpg", "4:00")),
                continuation = null,
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = false, ytmConnected = true) },
            epochDay = { 20_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        feed.loadHome()
        feed.loadHome(force = true, ytmChipParams = "workout")
        feed.loadMoreYtmHome(forChip = true)

        val st = feed.homeState.value
        assertEquals(listOf("Главная полка"), st.ytmShelves.map { it.title })
        assertTrue(st.ytmVideos.isEmpty())
        assertEquals(listOf("Тренировка", "Ещё тренировка"), st.ytmChipShelves.map { it.title })
        assertEquals(listOf("vw1", "vw2"), st.ytmChipVideos.map { it.videoId })
        assertNull(st.ytmChipContinuation)
    }

    @Test
    fun loadHomePreservesNativeOrderTracksDepthAndSelectsTenRichTodayShelvesWithTitleDedup() = runBlocking {
        fun spShelf(id: String, title: String) = Shelf(
            uri = "spotify:section:$id",
            title = title,
            items = (1..3).map { i ->
                MediaCard("spotify:playlist:${id}_$i", MediaKind.PLAYLIST, "$title $i", "Spotify", emptyList())
            },
            total = 3,
        )
        fun ytShelf(id: String, title: String) = YtmParse.YtmShelf(
            title = title,
            items = (1..3).map { i ->
                YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:${id}_$i", "$title $i", null, "YTM", emptyList(), 10))
            },
        )

        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()

        sp.onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый вечер",
                filters = emptyList(),
                shelves = listOf(
                    spShelf("st", "Soundtrack your Monday late night"),
                    spShelf("artists", "Любимые исполнители"),
                    spShelf("stations", "Рекомендуемые станции"),
                    spShelf("home_mfy", "Только для тебя, lolMarov"),
                ),
            )
        }
        sp.onMadeForYou = {
            listOf(
                // Duplicate of "Только для тебя, lolMarov" with different sectionId must merge into Home position
                spShelf("mfy_dup", "Только для тебя"),
                spShelf("mfy_albums", "Альбомы с треками для вас"),
                spShelf("mfy_together", "Слушать вместе"),
                spShelf("mfy_decades", "Десятилетия"),
            )
        }

        yt.onHome = {
            YtmParse.YtmHomePage(
                shelves = listOf(
                    ytShelf("yt_qp", "Быстрый выбор"),
                    ytShelf("yt_la", "Послушать ещё раз"),
                    ytShelf("yt_vid", "Видеоклипы для вас"),
                    ytShelf("yt_mix", "Миксы из треков"),
                ),
                continuation = "c1",
            )
        }
        yt.onHomeMore = { token ->
            if (token == "c1") {
                YtmParse.YtmHomePage(
                    shelves = listOf(
                        ytShelf("yt_cov", "Кавер-версии и ремиксы"),
                        ytShelf("yt_rel", "Новые релизы"),
                        ytShelf("yt_old", "Забытые хиты"),
                    ),
                    continuation = null,
                )
            } else {
                YtmParse.YtmHomePage()
            }
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 50_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        val state = feed.homeState.value

        // Native Home order preserved before Made for You / YTM continuation
        assertEquals(
            listOf(
                "Soundtrack your Monday late night",
                "Любимые исполнители",
                "Рекомендуемые станции",
                "Только для тебя, lolMarov",
                "Альбомы с треками для вас",
                "Слушать вместе",
                "Десятилетия",
            ),
            state.spotifySections.map { it.title },
        )
        assertEquals(
            listOf(
                "Быстрый выбор",
                "Послушать ещё раз",
                "Видеоклипы для вас",
                "Миксы из треков",
                "Кавер-версии и ремиксы",
                "Новые релизы",
                "Забытые хиты",
            ),
            state.ytmShelves.map { it.title },
        )
        // Duplicate "Только для тебя" cards were merged into Home's "Только для тебя, lolMarov"
        assertEquals(6, state.spotifySections[3].cards.size)

        // Variant A Today: 6 top + 4 deep = 10 shelves
        assertEquals(10, state.dailyTodayShelves.size)
        assertTrue(state.dailyTodayShelves.take(6).all { !it.isDeep })
        assertTrue(state.dailyTodayShelves.drop(6).all { it.isDeep })

        // Pinning "Только для тебя" under an outdated sectionId resolves via normalized title and excludes from Today
        val legacyPin = listOf(
            PinnedShelfRef(ServiceSource.SPOTIFY, "spotify:section:legacy_id", "Только для тебя"),
        )
        val resolvedPins = feed.pinnedSections(legacyPin)
        assertEquals(listOf("Только для тебя, lolMarov"), resolvedPins.map { it.title })
        val todayAfterPin = feed.dailyTodayShelves(legacyPin)
        assertTrue(todayAfterPin.none { "только для тебя" in it.title.lowercase() })
    }

    @Test
    fun loadExploreWaitsForSpotifyLoadsCategoriesBuildsAlternatingShelvesAndPreservesOnPartialFailure() = runBlocking {
        val sp = FakeSpotifyFeedAdapter().apply { isReady = false }
        val yt = FakeYtmFeedAdapter()
        var spFailNow = false
        var ytFailNow = false

        fun spCards(prefix: String) = (1..3).map { i ->
            MediaCard("spotify:playlist:${prefix}_$i", MediaKind.PLAYLIST, "$prefix $i", "Spotify", emptyList())
        }
        fun ytItems(prefix: String) = (1..3).map { i ->
            YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:${prefix}_$i", "$prefix $i", null, "YTM", emptyList(), 20))
        }

        sp.onAwaitReady = {
            if (!spFailNow) {
                sp.isReady = true
                true
            } else {
                false
            }
        }
        sp.onCategories = {
            listOf(
                Category("spotify:page:podcasts", "Подкасты", emptyList(), "#111111"),
                Category("spotify:page:rock", "Рок", emptyList(), "#E6536D"),
                Category("spotify:page:indie", "Инди", emptyList(), "#50B8A8"),
                Category("spotify:page:electro", "Электроника", emptyList(), "#6B8AFF"),
            )
        }
        sp.onCategoryPage = { uri ->
            when (uri) {
                "spotify:page:rock" -> BrowsePage(uri, "Рок", listOf(Shelf("s1", "Популярные плейлисты", spCards("Rock"), 3)))
                "spotify:page:indie" -> BrowsePage(uri, "Инди", listOf(Shelf("s2", "Инди-хиты", spCards("Indie"), 3)))
                "spotify:page:electro" -> BrowsePage(uri, "Электроника", listOf(Shelf("s3", "Новые релизы", spCards("Electro"), 3)))
                else -> null
            }
        }
        sp.onCharts = { listOf(spTrack("sp_c1", "SP Chart", "SP Artist")) }

        yt.onExplore = {
            if (ytFailNow) throw IllegalStateException("ytm down")
            YtmParse.YtmExplorePage(
                moods = listOf(
                    YtmParse.YtmMoodTile("Рок", "FEmusic_moods_cat", "p_rock", 0xFFE6536DL),
                    YtmParse.YtmMoodTile("Хип-хоп", "FEmusic_moods_cat", "p_hiphop", 0xFFD98C5FL),
                ),
                charts = listOf(ytTrack("yt_c1", "YT Chart", "YT Artist")),
                videos = listOf(YtmParse.YtmVideoCard("vid_e1", "Clip Explore", "Art", "https://img/v1.jpg", "3:15")),
                sections = listOf(
                    YtmParse.YtmShelf("Тренды в мире", ytItems("yt_tr")),
                    YtmParse.YtmShelf("Популярные подборки", ytItems("yt_pop")),
                    YtmParse.YtmShelf("Лучшие клипы недели", ytItems("yt_clip")),
                ),
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadExplore()
        val first = feed.exploreState.value
        assertFalse(first.loading)
        assertTrue(first.spotifyCategories.none { "подкаст" in it.title.lowercase() })
        assertEquals(listOf("Рок", "Инди", "Электроника"), first.spotifyCategories.map { it.title })
        val rockMood = first.moods.first { it.title == "Рок" }
        assertEquals("spotify:page:rock", rockMood.spotifyCategoryUri)
        assertEquals("FEmusic_moods_cat", rockMood.browseId)
        assertNull(rockMood.service)
        assertEquals(6, first.exploreShelves.size)
        assertEquals(
            listOf(
                ServiceSource.YTM, ServiceSource.YTM, ServiceSource.YTM,
                ServiceSource.SPOTIFY, ServiceSource.SPOTIFY, ServiceSource.SPOTIFY,
            ),
            first.exploreShelves.map { it.service },
        )

        // Transient Spotify failure must preserve loaded Spotify categories, charts, and shelves
        spFailNow = true
        sp.isReady = false
        feed.loadExplore(force = true)
        val afterSpFail = feed.exploreState.value
        assertEquals(listOf("Рок", "Инди", "Электроника"), afterSpFail.spotifyCategories.map { it.title })
        assertEquals("SP Chart", afterSpFail.spotifyCharts.single().track.title)
        assertEquals(6, afterSpFail.exploreShelves.size)

        // Transient YTM failure must preserve loaded YTM charts, videos, moods, and shelves
        spFailNow = false
        sp.isReady = true
        ytFailNow = true
        feed.loadExplore(force = true)
        val afterYtFail = feed.exploreState.value
        assertEquals("YT Chart", afterYtFail.ytmCharts.single().track.title)
        assertEquals("Clip Explore", afterYtFail.videosAndLives.single().title)
        assertTrue(afterYtFail.moods.any { it.title == "Хип-хоп" })
        assertEquals(6, afterYtFail.exploreShelves.size)
    }

    @Test
    fun loadExplorePublishesYtmAndSpotifyBaseProgressivelyBeforeSlowCategoryPagesAndAllowsRichRows() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val slowGate = CompletableDeferred<Unit>()

        val categories = (1..10).map { i -> Category("spotify:page:cat$i", "Жанр $i", emptyList(), "#E6536D") }
        sp.onCategories = { categories }
        sp.onCharts = { listOf(spTrack("sp_c1", "SP Hit", "SP Artist")) }
        sp.onCategoryPage = { uri ->
            slowGate.await()
            val num = uri.substringAfter("cat")
            BrowsePage(
                uri = uri,
                title = "Жанр $num",
                shelves = listOf(
                    Shelf(
                        uri = "s_$num",
                        title = "Подборка $num",
                        items = (1..3).map { k ->
                            MediaCard("spotify:playlist:${num}_$k", MediaKind.PLAYLIST, "PL $num-$k", "Spotify", emptyList())
                        },
                        total = 3,
                    ),
                ),
            )
        }
        yt.onExplore = {
            YtmParse.YtmExplorePage(
                charts = listOf(ytTrack("yt_c1", "YT Hit", "YT Artist")),
                videos = listOf(YtmParse.YtmVideoCard("vid_1", "Live 1", "Artist", "https://img/v.jpg", "3:00")),
                sections = (1..10).map { i ->
                    YtmParse.YtmShelf(
                        title = "YTM Полка $i",
                        items = (1..3).map { k ->
                            YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:y${i}_$k", "YTM $i-$k", null, "YTM", emptyList(), 10))
                        },
                    )
                },
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadExplore() }
        // Before slow categoryPage calls finish, YTM + Spotify base data are already published while loading == true
        val mid = feed.exploreState.value
        assertTrue(mid.loading)
        assertEquals("YT Hit", mid.ytmCharts.single().track.title)
        assertEquals("SP Hit", mid.spotifyCharts.single().track.title)
        assertEquals(10, mid.spotifyCategories.size)
        assertEquals(10, mid.exploreShelves.size)

        slowGate.complete(Unit)
        job.join()

        val done = feed.exploreState.value
        assertFalse(done.loading)
        assertEquals(20, done.exploreShelves.size)
        assertTrue(done.exploreShelves.size >= 18)
        assertEquals(mid.exploreShelves.map { it.id }, done.exploreShelves.take(10).map { it.id })
    }

    @Test
    fun dualCategoryLoaderLoadsBothServicesWithFallbackSearchAndYtmOnlyMode() = runBlocking {
        val port = object : CategoryCatalogPort {
            override var spotifyConnected: Boolean = true
            override var ytmConnected: Boolean = true
            override var isSpotifyReady: Boolean = true
            override suspend fun spotifyCategoryPage(uri: String): BrowsePage? = when (uri) {
                "spotify:page:rock" -> BrowsePage(
                    uri = uri,
                    title = "Рок",
                    shelves = listOf(
                        Shelf(
                            uri = "spotify:section:r1",
                            title = "Рок-плейлисты",
                            items = listOf(
                                MediaCard("spotify:playlist:sp_r1", MediaKind.PLAYLIST, "Rock Classics", "Spotify", emptyList()),
                                MediaCard("spotify:playlist:sp_r2", MediaKind.PLAYLIST, "Alt Rock", "Spotify", emptyList()),
                            ),
                            total = 2,
                        ),
                    ),
                )
                else -> null
            }

            override suspend fun ytmBrowseSection(browseId: String, params: String?): YtmParse.YtmHomePage? =
                if (browseId == "FEmusic_moods_cat" && params == "p_rock") {
                    YtmParse.YtmHomePage(
                        shelves = listOf(
                            YtmParse.YtmShelf(
                                title = "Рок на YouTube Music",
                                items = listOf(
                                    YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:yt_r1", "Rock Mix", null, "YTM", emptyList(), 25)),
                                ),
                            ),
                        ),
                    )
                } else {
                    null
                }

            override suspend fun spotifySearchPlaylists(query: String, limit: Int): List<Playlist> =
                listOf(Playlist("spotify:playlist:sp_q1", "Focus Search SP", null, "Spotify", emptyList(), 15))

            override suspend fun ytmSearchPlaylists(query: String, limit: Int): List<Playlist> =
                listOf(Playlist("ytmusic:playlist:yt_q1", "Focus Search YTM", null, "YTM", emptyList(), 15))
        }

        val exploreState = DualExploreState(
            moods = listOf(
                MoodItem(
                    title = "Рок",
                    colorArgb = 0xFFE6536DL,
                    query = "Рок",
                    browseId = "FEmusic_moods_cat",
                    params = "p_rock",
                    spotifyCategoryUri = "spotify:page:rock",
                ),
            ),
        )
        val loader = DualCategoryLoader(port, Dispatchers.Unconfined)

        // Direct category resolution from exploreState (even when route only carries title)
        val rockSections = loader.load(genre = "Рок", title = "Рок", exploreState = exploreState)
        assertEquals(listOf(ServiceSource.SPOTIFY, ServiceSource.YTM), rockSections.map { it.service })
        assertEquals("Рок-плейлисты", rockSections[0].title)
        assertEquals("Рок на YouTube Music", rockSections[1].title)

        // Fallback playlist search when neither spotifyCategoryUri nor browseId matches
        val focusSections = loader.load(genre = "Фокус", title = "Фокус", exploreState = exploreState)
        assertEquals(listOf(ServiceSource.SPOTIFY, ServiceSource.YTM), focusSections.map { it.service })
        assertEquals("Focus Search SP", focusSections[0].cards.single().title)
        assertEquals("Focus Search YTM", focusSections[1].cards.single().title)

        // YTM-only mode still works cleanly without Spotify
        port.spotifyConnected = false
        val ytmOnlySections = loader.load(genre = "Фокус", title = "Фокус", exploreState = exploreState)
        assertEquals(listOf(ServiceSource.YTM), ytmOnlySections.map { it.service })
    }

    @Test
    fun loadExploreIsStableWhenNotForcedFetchesTwelveCategoriesExcludesTodayAndYieldsTenShelves() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        var nowMs = 100_000L
        var spCatCalls = 0
        var ytExploreCalls = 0

        fun spCards(prefix: String) = (1..3).map { i ->
            MediaCard("spotify:playlist:${prefix}_$i", MediaKind.PLAYLIST, "$prefix $i", "Spotify", emptyList())
        }
        fun ytItems(prefix: String) = (1..3).map { i ->
            YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:${prefix}_$i", "$prefix $i", null, "YTM", emptyList(), 20))
        }

        val todaySpShelf = Shelf(
            uri = "spotify:section:today_sp",
            title = "Миксы дня",
            items = spCards("TodaySp"),
            total = 3,
        )
        sp.onHomeFeed = { _, _ -> SpotifyHomeFeed("Добрый день", emptyList(), listOf(todaySpShelf)) }
        yt.onHome = {
            YtmParse.YtmHomePage(
                shelves = listOf(YtmParse.YtmShelf("Находки дня", ytItems("TodayYt"))),
            )
        }

        val categories = (1..14).map { i ->
            Category("spotify:page:cat$i", "Жанр $i", emptyList(), "#50B8A8")
        }
        sp.onCategories = {
            spCatCalls++
            listOf(Category("spotify:page:0JQ5DAt0tbjZptfcdMSKl3", "Для тебя", emptyList(), "#111111")) + categories
        }
        sp.onCategoryPage = { uri ->
            val title = if (uri.endsWith("cat1")) "Миксы дня" else "Страница ${uri.substringAfterLast(':')}"
            BrowsePage(uri, title, listOf(Shelf("s_$uri", title, spCards(uri), 3)))
        }
        yt.onExplore = {
            ytExploreCalls++
            YtmParse.YtmExplorePage(
                sections = listOf(
                    YtmParse.YtmShelf("Находки дня", ytItems("DupYt")),
                    YtmParse.YtmShelf("Чарты YouTube Music", ytItems("Y1")),
                    YtmParse.YtmShelf("Топ исполнителей", ytItems("Y2")),
                    YtmParse.YtmShelf("Тренды недели", ytItems("Y3")),
                    YtmParse.YtmShelf("Популярные альбомы", ytItems("Y4")),
                    YtmParse.YtmShelf("Свежие подборки", ytItems("Y5")),
                ),
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { nowMs },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        assertEquals(2, feed.homeState.value.dailyTodayShelves.size)

        feed.loadExplore(force = false)
        assertEquals(1, spCatCalls)
        assertEquals(1, ytExploreCalls)

        val exp1 = feed.exploreState.value
        assertEquals(19, exp1.exploreShelves.size)
        assertTrue(exp1.exploreShelves.size >= 18)
        assertTrue(exp1.exploreShelves.none { it.title == "Миксы дня" || it.title == "Находки дня" })
        assertTrue(exp1.spotifyExploreShelves.size >= 10)

        // Repeated loadExplore(force = false) within freshness window must NOT reload or flicker
        nowMs += 30_000L
        feed.loadExplore(force = false)
        assertEquals(1, spCatCalls)
        assertEquals(1, ytExploreCalls)

        // Pull-to-refresh loadExplore(force = true) DOES reload
        feed.loadExplore(force = true)
        assertEquals(2, spCatCalls)
        assertEquals(2, ytExploreCalls)
    }

    @Test
    fun loadHomeResolvesReleaseRadarCoverViaInfoAndFirstTrackFallback() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val rrUri = "spotify:playlist:37i9dQZEVXbTest1"

        sp.onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый вечер",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:home",
                        title = "Только для тебя",
                        items = listOf(
                            MediaCard("spotify:playlist:37i9dQZEVXc1", MediaKind.PLAYLIST, "Открытия недели", "Spotify", emptyList()),
                            MediaCard(rrUri, MediaKind.PLAYLIST, "Радар новинок", "Spotify", emptyList()),
                        ),
                        total = 2,
                    ),
                ),
            )
        }
        sp.onPlaylistInfo = { uri ->
            assertEquals(rrUri, uri)
            Playlist(
                uri = uri,
                name = "Радар новинок",
                description = null,
                owner = "Spotify",
                images = listOf(Image("https://newjams-images.scdn.co/rr-info.jpg", 640, 640)),
                trackCount = 30,
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = false) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        val rrAfterInfo = feed.homeState.value.mainRecommendations.first { it.uri == rrUri }
        assertEquals("https://newjams-images.scdn.co/rr-info.jpg", rrAfterInfo.coverUri)

        // When playlistInfo also lacks images, fall back to first track cover
        sp.onPlaylistInfo = { uri ->
            Playlist(uri, "Радар новинок", null, "Spotify", emptyList(), 30)
        }
        sp.onPlaylistFirstTrackCover = { uri ->
            assertEquals(rrUri, uri)
            "https://i.scdn.co/image/first-track-cover"
        }
        feed.loadHome(force = true)
        val rrAfterTrack = feed.homeState.value.mainRecommendations.first { it.uri == rrUri }
        assertEquals("https://i.scdn.co/image/first-track-cover", rrAfterTrack.coverUri)
    }

    @Test
    fun loadHomeReplacesReleaseRadarSilhouettePlaceholderPrioritizesMfyMixesRefreshesContentEveryThreeMinAndSelectsMoods() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val rrUri = "spotify:playlist:37i9dQZEVXbSil1"
        var nowMs = 100_000L
        var slot3Day = 6_800L
        var refreshRound = 1

        sp.onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый день",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:albums",
                        title = "Популярные альбомы",
                        items = (1..3).map { i ->
                            MediaCard("spotify:album:a${refreshRound}_$i", MediaKind.ALBUM, "Album r$refreshRound-$i", "Artist", emptyList())
                        },
                        total = 3,
                    ),
                    Shelf(
                        uri = "spotify:section:energy",
                        title = "Энергия и драйв",
                        items = (1..3).map { i ->
                            MediaCard("spotify:playlist:e${refreshRound}_$i", MediaKind.PLAYLIST, "Energy r$refreshRound-$i", "Spotify", emptyList())
                        },
                        total = 3,
                    ),
                ),
            )
        }
        sp.onMadeForYou = {
            listOf(
                Shelf(
                    uri = "spotify:section:mfy",
                    title = "Только для тебя",
                    items = listOf(
                        MediaCard("spotify:playlist:37i9dQZEVXc1", MediaKind.PLAYLIST, "Открытия недели", "Spotify", emptyList()),
                        MediaCard(
                            rrUri,
                            MediaKind.PLAYLIST,
                            "Радар новинок",
                            "Spotify",
                            listOf(Image("https://open.spotifycdn.com/cdn/images/playlist-placeholder.svg", 300, 300)),
                        ),
                        MediaCard("spotify:playlist:37i9dQZF1E35a", MediaKind.PLAYLIST, "Микс дня 1", "Spotify", emptyList()),
                        MediaCard("spotify:playlist:37i9dQZF1Ep1", MediaKind.PLAYLIST, "На повторе", "Spotify", emptyList()),
                        MediaCard("spotify:playlist:37i9dQZF1Eday", MediaKind.PLAYLIST, "Daylist", "Spotify", emptyList()),
                    ),
                    total = 5,
                ),
            )
        }
        sp.onPlaylistInfo = {
            Playlist(
                uri = rrUri,
                name = "Радар новинок",
                description = null,
                owner = "Spotify",
                images = listOf(Image("https://misc.scdn.co/liked-songs/silhouette.png", 640, 640)),
                trackCount = 30,
            )
        }
        sp.onPlaylistFirstTrackCover = { "https://i.scdn.co/image/real-rr-track-cover" }
        sp.onSearchPlaylists = { q, _ ->
            listOf(Playlist("spotify:playlist:sp_mood_1", "Spotify $q Mix", null, "Spotify", emptyList(), 20))
        }

        yt.onHome = { params ->
            when (params) {
                "chip=focus" -> YtmParse.YtmHomePage(
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Для концентрации",
                            items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:yt_focus", "Focus Flow", null, "YTM", emptyList(), 20))),
                        ),
                    ),
                )
                else -> YtmParse.YtmHomePage(
                    chips = listOf(YtmParse.YtmChip("Фокус", "FEmusic_home", "chip=focus", false)),
                    shelves = listOf(
                        YtmParse.YtmShelf(
                            title = "Хиты дня",
                            items = (1..3).map { i ->
                                YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:yh${refreshRound}_$i", "YT Hit r$refreshRound-$i", null, "YTM", emptyList(), 20))
                            },
                        ),
                    ),
                )
            }
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { slot3Day },
            clockMs = { nowMs },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        val s1 = feed.homeState.value

        // Server-side placeholder/silhouette URLs on Release Radar are replaced by real track cover
        assertEquals(
            "https://i.scdn.co/image/real-rr-track-cover",
            s1.mainRecommendations.first { it.uri == rrUri }.coverUri,
        )
        // Personal Spotify mixes are prioritized first in «Ещё от Spotify»
        assertEquals(
            listOf("Микс дня 1", "На повторе", "Daylist"),
            s1.spotifyShelf.take(3).map { it.title },
        )

        val todayTitlesRound1 = s1.dailyTodayShelves.map { it.title }
        assertTrue(s1.dailyTodayShelves.first { it.title == "Популярные альбомы" }.cards.first().title.startsWith("Album r1-"))

        // Within 3-minute FRESH_MS, non-forced loadHome does not refetch
        nowMs += 2 * 60_000L
        refreshRound = 2
        feed.loadHome(force = false)
        assertTrue(feed.homeState.value.dailyTodayShelves.first { it.title == "Популярные альбомы" }.cards.first().title.startsWith("Album r1-"))

        // After > 3 minutes (within same 3-day slot), categories stay the same while inner items update live
        nowMs += 2 * 60_000L
        feed.loadHome(force = false)
        val s2 = feed.homeState.value
        assertEquals(todayTitlesRound1, s2.dailyTodayShelves.map { it.title })
        assertTrue(s2.dailyTodayShelves.first { it.title == "Популярные альбомы" }.cards.first().title.startsWith("Album r2-"))

        // Mood chip selection loads mood shelves without disturbing Today or YTM Home
        feed.selectHubMood(HubHomeMood.FOCUS)
        val moodState = feed.homeState.value
        assertEquals(HubHomeMood.FOCUS, moodState.hubActiveMood)
        assertFalse(moodState.hubMoodLoading)
        assertTrue(moodState.hubMoodShelves.any { it.title == "Для концентрации" })
        assertEquals(todayTitlesRound1, moodState.dailyTodayShelves.map { it.title })

        feed.selectHubMood(HubHomeMood.ALL)
        assertEquals(HubHomeMood.ALL, feed.homeState.value.hubActiveMood)
        assertTrue(feed.homeState.value.hubMoodShelves.isEmpty())
    }

    @Test
    fun loadExploreUsesStableCatUriIdsAndAnchorsWavePublishedShelves() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val slowCatGate = CompletableDeferred<Unit>()

        val categories = (1..6).map { i -> Category("spotify:page:cat$i", "Жанр $i", emptyList(), "#E6536D") }
        sp.onCategories = { categories }
        sp.onCategoryPage = { uri ->
            val num = uri.substringAfter("cat").toInt()
            if (num <= 2) slowCatGate.await()
            BrowsePage(
                uri = uri,
                title = "Жанр $num",
                shelves = listOf(
                    Shelf(
                        uri = "s_$num",
                        title = "Подборка $num",
                        items = (1..3).map { k ->
                            MediaCard("spotify:playlist:${num}_$k", MediaKind.PLAYLIST, "PL $num-$k", "Spotify", emptyList())
                        },
                        total = 3,
                    ),
                ),
            )
        }
        yt.onExplore = {
            YtmParse.YtmExplorePage(
                sections = (1..3).map { i ->
                    YtmParse.YtmShelf(
                        title = "YTM $i",
                        items = (1..3).map { k ->
                            YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:y${i}_$k", "YTM $i-$k", null, "YTM", emptyList(), 10))
                        },
                    )
                },
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val job = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadExplore() }
        val midIds = feed.exploreState.value.exploreShelves.map { it.service to it.id }
        // Wave 1 already has YTM + fast Spotify categories (cat3..cat6)
        assertEquals(7, midIds.size)
        assertEquals(ServiceSource.YTM, midIds.first().first)
        assertTrue(midIds.any { it.second.startsWith("sp-exp-spotify:page:cat3-") })

        slowCatGate.complete(Unit)
        job.join()

        val finalIds = feed.exploreState.value.exploreShelves.map { it.service to it.id }
        assertEquals(9, finalIds.size)
        // Previously published shelves stay anchored on top with identical IDs (no wave-index shift)
        assertEquals(midIds, finalIds.take(midIds.size))
        assertEquals(finalIds.distinct().size, finalIds.size)
    }

    @Test
    fun selectHubMoodAnchorsInstantMatchedTopAndDeduplicatesByServiceAndId() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()

        sp.onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый день",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:focus_home",
                        title = "Фокус и работа",
                        items = (1..3).map { i ->
                            MediaCard("spotify:playlist:fh_$i", MediaKind.PLAYLIST, "Focus Home $i", "Spotify", emptyList())
                        },
                        total = 3,
                    ),
                ),
            )
        }
        sp.onCategories = { listOf(Category("spotify:page:focus", "Фокус", emptyList(), "#50B8A8")) }
        sp.onCategoryPage = {
            BrowsePage(
                uri = "spotify:page:focus",
                title = "Фокус",
                shelves = listOf(
                    // Same id as home section + new section (2+ cards each so spotlight merge doesn't collapse them)
                    Shelf(
                        "spotify:section:focus_home",
                        "Фокус и работа",
                        listOf(
                            MediaCard("spotify:playlist:fh_1", MediaKind.PLAYLIST, "Focus Home 1", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:fh_2", MediaKind.PLAYLIST, "Focus Home 2", "Spotify", emptyList()),
                        ),
                        2,
                    ),
                    Shelf(
                        "spotify:section:focus_deep",
                        "Глубокий фокус",
                        listOf(
                            MediaCard("spotify:playlist:fd_1", MediaKind.PLAYLIST, "Deep Focus 1", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:fd_2", MediaKind.PLAYLIST, "Deep Focus 2", "Spotify", emptyList()),
                        ),
                        2,
                    ),
                ),
            )
        }
        yt.onHome = {
            YtmParse.YtmHomePage(
                chips = listOf(YtmParse.YtmChip("Фокус", "FEmusic_home", "chip=focus", false)),
                shelves = emptyList(),
            )
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true) },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )
        feed.loadHome()

        val slowYtmMood = CompletableDeferred<Unit>()
        yt.onHome = { params ->
            if (params == "chip=focus") slowYtmMood.await()
            YtmParse.YtmHomePage(
                shelves = listOf(
                    YtmParse.YtmShelf(
                        title = "YTM Концентрация",
                        items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:yf_1", "YT Focus", null, "YTM", emptyList(), 10))),
                    ),
                ),
            )
        }

        val moodJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.selectHubMood(HubHomeMood.FOCUS) }
        val instant = feed.homeState.value.hubMoodShelves
        assertTrue(instant.isNotEmpty())
        assertEquals("Фокус и работа", instant.first().title)

        slowYtmMood.complete(Unit)
        moodJob.join()

        val finalShelves = feed.homeState.value.hubMoodShelves
        assertEquals(instant.map { it.service to it.id }, finalShelves.take(instant.size).map { it.service to it.id })
        assertTrue(finalShelves.any { it.title == "Глубокий фокус" })
        assertTrue(finalShelves.any { it.title == "YTM Концентрация" })
        assertEquals(finalShelves.map { it.service to it.id }.distinct().size, finalShelves.size)
    }

    @Test
    fun loadHomeChecksLoadGateAfterReleaseRadarResolutionAndPreservesNewjamsFallback() = runBlocking {
        val sp = FakeSpotifyFeedAdapter()
        val yt = FakeYtmFeedAdapter()
        val rrUri = "spotify:playlist:37i9dQZEVXbNewJams"
        val newjamsUrl = "https://newjams-images.scdn.co/image/ab67647800003f8a/dt/v3/release-radar/abc/ru"
        var nowMs = 100_000L
        var round = 0
        val staleGate = CompletableDeferred<Unit>()

        sp.onHomeFeed = { _, _ ->
            round++
            val curRound = round
            SpotifyHomeFeed(
                greeting = "Добрый вечер",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:mfy",
                        title = "Только для тебя",
                        items = listOf(
                            MediaCard(
                                rrUri,
                                MediaKind.PLAYLIST,
                                "Радар новинок",
                                "Round $curRound",
                                listOf(Image(newjamsUrl, 640, 640)),
                            ),
                            MediaCard("spotify:playlist:37i9dQZEVXc1", MediaKind.PLAYLIST, "Открытия недели", "Round $curRound", emptyList()),
                        ),
                        total = 2,
                    ),
                ),
            )
        }
        sp.onPlaylistInfo = {
            if (round == 1) {
                staleGate.await()
            }
            Playlist(rrUri, "Радар новинок", null, "Spotify", listOf(Image(newjamsUrl, 640, 640)), 30)
        }
        sp.onPlaylistFirstTrackCover = { null }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = false) },
            epochDay = { 20_000L },
            clockMs = { nowMs },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val staleJob = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadHome() }
        nowMs = 200_000L
        feed.loadHome(force = true)
        val afterSecond = feed.homeState.value.mainRecommendations.first { it.uri == rrUri }
        assertEquals("Round 2", feed.homeState.value.spotifySections.first().cards.first { it.uri == rrUri }.subtitle)
        // newjams-images release-radar URL is kept as fallback when playlistFirstTrackCover finds nothing
        assertEquals(newjamsUrl, afterSecond.coverUri)

        // When stale request resumes past resolveReleaseRadarCard, homeLoadGate must drop it
        staleGate.complete(Unit)
        staleJob.join()
        assertEquals("Round 2", feed.homeState.value.spotifySections.first().cards.first { it.uri == rrUri }.subtitle)

        // When playlistFirstTrackCover finds real track artwork, it replaces the newjams release-radar URL
        sp.onPlaylistFirstTrackCover = { "https://i.scdn.co/image/real-track-art" }
        feed.loadHome(force = true)
        assertEquals(
            "https://i.scdn.co/image/real-track-art",
            feed.homeState.value.mainRecommendations.first { it.uri == rrUri }.coverUri,
        )
    }

    @Test
    fun preserveLastGoodSpotifyCardsAndProfileScopedCacheRejectFallbacksAndCrossProfileLeak() {
        val goodDiscover = DualRecCard(
            id = "37i9dQZEVXcREAL1",
            uri = "spotify:playlist:37i9dQZEVXcREAL1",
            title = "Открытия недели",
            subtitle = "Spotify · каждый пн",
            coverUri = "https://i.scdn.co/image/dw-real",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val goodRelease = DualRecCard(
            id = "37i9dQZEVXbREAL2",
            uri = "spotify:playlist:37i9dQZEVXbREAL2",
            title = "Радар новинок",
            subtitle = "Spotify · пятница",
            coverUri = "https://i.scdn.co/image/rr-real",
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
        )
        val discoverFallback = DualRecCard(
            id = "sp-discover-fallback",
            uri = "spotify:fallback:discover-weekly",
            title = "Открытия недели",
            subtitle = "Spotify · каждый пн",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
        )
        val releaseFallback = DualRecCard(
            id = "sp-release-fallback",
            uri = "spotify:fallback:release-radar",
            title = "Радар новинок",
            subtitle = "Spotify · пятница",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
        )

        val preserved = DualHomeMerge.preserveLastGoodSpotifyCards(
            freshMainRecs = listOf(discoverFallback, releaseFallback),
            previousGoodMainRecs = listOf(goodDiscover, goodRelease),
        )
        assertEquals(listOf(goodDiscover.uri, goodRelease.uri), preserved.map { it.uri })
        assertTrue(DualHomeMerge.hasRealSpotifyMixCards(preserved))

        val cache = InMemorySpotifyHomeCache()
        cache.save(
            PersistedSpotifyHomeCache(
                profileId = "sp:alice",
                mainRecommendations = listOf(goodDiscover, discoverFallback, releaseFallback),
                spotifyShelf = emptyList(),
                spotifySections = emptyList(),
                savedAtMs = 1_000L,
            ),
        )
        // Synthetic fallbacks are stripped on save; bob cannot read alice's entry.
        val alice = cache.load("sp:alice")!!
        assertEquals(listOf(goodDiscover.uri), alice.mainRecommendations.map { it.uri })
        assertFalse(alice.mainRecommendations.any { DualHomeMerge.isSyntheticSpotifyFallback(it) })
        assertEquals(null, cache.load("sp:bob"))
    }
}
