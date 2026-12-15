package com.music.spotui

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.myspoti.api.ArtistRef
import app.myspoti.api.Category
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualExploreState
import com.music.spotui.data.repository.DualHomeMerge
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HomeFeed
import com.music.spotui.data.repository.InMemoryDailyCategoryCache
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.SpotifyFeedAdapter
import com.music.spotui.data.repository.YtmFeedAdapter
import com.music.spotui.ui.screens.ChartsCardBox
import com.music.spotui.ui.screens.buildOrderedCharts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HubExploreChartsAndCategoriesTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Before
    fun setUpGraph() {
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, RuntimeEnvironment.getApplication())
    }

    private fun makeCharts(count: Int, service: ServiceSource): List<ChartTrack> =
        (1..count).map { rank ->
            ChartTrack(
                rank = rank,
                track = DualTrackItem(
                    id = "${service.name}_$rank",
                    uri = "${if (service == ServiceSource.SPOTIFY) "spotify" else "ytmusic"}:track:${service.name}_$rank",
                    title = "Chart Track $rank",
                    artist = "Artist $rank",
                    service = service,
                    playUrl = "${service.name}:track:$rank",
                ),
            )
        }

    @Test
    fun chartsKeepAll15SpotifyAnd20YtmRowsCollapseTo3AndPlayExactTrackAndFullQueue() {
        val sp15 = buildOrderedCharts(makeCharts(15, ServiceSource.SPOTIFY), ServiceSource.SPOTIFY)
        assertEquals(15, sp15.size)
        val yt20 = buildOrderedCharts(makeCharts(20, ServiceSource.YTM), ServiceSource.YTM)
        assertEquals(20, yt20.size)

        val played = mutableListOf<Pair<ChartTrack, List<DualTrackItem>>>()
        var collapsedScrollCalls = 0

        composeRule.setContent {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                ChartsCardBox(
                    charts = sp15,
                    service = ServiceSource.SPOTIFY,
                    connected = true,
                    loading = false,
                    onConnect = {},
                    onRetry = {},
                    onPlay = { row -> played += row to sp15.map { it.track } },
                    onTrackMenu = {},
                    onCollapse = { collapsedScrollCalls++ },
                )
            }
        }

        // Initially collapsed to 3 rows + "Показать все 15"
        composeRule.onNodeWithText("Chart Track 1").assertIsDisplayed()
        composeRule.onNodeWithText("Chart Track 3").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Chart Track 4").fetchSemanticsNodes().size)
        composeRule.onNodeWithText("Показать все 15").assertIsDisplayed()

        // Starting #1 while collapsed still queues all 15 tracks
        composeRule.onNodeWithText("Chart Track 1").performClick()
        assertEquals(1, played.last().first.rank)
        assertEquals(15, played.last().second.size)
        assertEquals("Chart Track 15", played.last().second.last().title)

        // Expand inline -> shows #12 and #15 (NOT capped at 10!)
        composeRule.onNodeWithText("Показать все 15").performClick()
        composeRule.onNodeWithText("Chart Track 12").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Chart Track 15").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Свернуть").performScrollTo().assertIsDisplayed()

        // Tapping #12 plays #12 with exact index 11 in full 15-track queue
        composeRule.onNodeWithText("Chart Track 12").performScrollTo().performClick()
        assertEquals(12, played.last().first.rank)
        assertEquals("SPOTIFY_12", played.last().first.track.id)
        assertEquals(11, played.last().second.indexOfFirst { it.id == played.last().first.track.id })

        // Collapse triggers onCollapse hook to preserve header position
        composeRule.onNodeWithText("Свернуть").performScrollTo().performClick()
        assertEquals(1, collapsedScrollCalls)
        assertEquals(0, composeRule.onAllNodesWithText("Chart Track 12").fetchSemanticsNodes().size)
    }

    @Test
    fun chartsHideExpandButtonWhenThreeOrFewerRows() {
        val three = buildOrderedCharts(makeCharts(3, ServiceSource.YTM), ServiceSource.YTM)
        composeRule.setContent {
            ChartsCardBox(
                charts = three,
                service = ServiceSource.YTM,
                connected = true,
                loading = false,
                onConnect = {},
                onRetry = {},
                onPlay = {},
                onTrackMenu = {},
            )
        }
        composeRule.onNodeWithText("Chart Track 3").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithText("Показать все", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Свернуть").fetchSemanticsNodes().size)
    }

    @Test
    fun allExploreCategoriesBuildsFromFullCollectionsBefore32TrimAndAliasDictPreservesIndieRock() {
        val spCats = (1..25).map { i ->
            MoodItem("SP Genre $i", 0xFF112233L, "SP Genre $i", spotifyCategoryUri = "spotify:page:sp_$i", service = ServiceSource.SPOTIFY)
        } + listOf(
            MoodItem("Rock", 0xFFAA0000L, "Rock", spotifyCategoryUri = "spotify:page:rock", service = ServiceSource.SPOTIFY),
            MoodItem("Инди-рок", 0xFF00AA00L, "Инди-рок", spotifyCategoryUri = "spotify:page:indie_rock", service = ServiceSource.SPOTIFY),
        )
        val ytMoods = (1..25).map { i ->
            MoodItem("YT Mood $i", 0xFF334455L, "YT Mood $i", browseId = "FEmusic_yt_$i", params = "p_$i", service = ServiceSource.YTM)
        } + listOf(
            MoodItem("Рок", 0xFFBB0000L, "Рок", browseId = "FEmusic_rock", params = "p_rock", service = ServiceSource.YTM),
        )

        val state = DualExploreState(
            moods = (spCats + ytMoods).take(32), // simulates 32-item primary trim
            spotifyCategories = spCats,
            ytmMoods = ytMoods,
            ytmNavButtons = emptyList(),
        )

        val fullCatalog = DualHomeMerge.allExploreCategories(state)
        // 25 SP + 25 YT + 1 merged Rock/Рок + 1 Инди-рок = 52 (> 32!)
        assertEquals(52, fullCatalog.size)

        val rock = fullCatalog.first { it.title == "Рок" || it.title == "Rock" }
        assertEquals("spotify:page:rock", rock.spotifyCategoryUri)
        assertEquals("FEmusic_rock", rock.browseId)
        assertEquals(null, rock.service)

        // "Рок" and "Инди-рок" MUST stay separate!
        assertTrue(fullCatalog.any { it.title == "Инди-рок" && it.spotifyCategoryUri == "spotify:page:indie_rock" })
        assertEquals(2, fullCatalog.count { it.title == "Рок" || it.title == "Rock" || it.title == "Инди-рок" })
    }

    @Test
    fun dailySixIsDeterministicPerProfileAndDayExcludesYesterdayReplacesMissingSlotAndSupportsOfflineFallback() {
        val catalog = (1..16).map { i ->
            MoodItem("Genre $i", 0xFF112233L + i, "Genre $i", spotifyCategoryUri = "spotify:page:g$i", service = ServiceSource.SPOTIFY)
        }
        val cache = InMemoryDailyCategoryCache()

        // Day 100, profile A
        val day100 = DualHomeMerge.selectDailyExploreCategories(
            catalog = catalog,
            profileId = "userA",
            epochDay = 100L,
            cache = cache,
            stillLoading = false,
            isPartialCatalog = false,
        )
        assertEquals(6, day100.size)

        // Restart / refresh / late second-service response on same day keeps exact 6 IDs & order
        val catalogWithYtmLate = catalog.mapIndexed { i, m ->
            if (i < 6) m.copy(browseId = "FEmusic_g${i + 1}", service = null) else m
        } + MoodItem("Extra Late Genre", 0xFF998877L, "Extra Late Genre", browseId = "FEmusic_late", service = ServiceSource.YTM)

        val day100AfterLate = DualHomeMerge.selectDailyExploreCategories(
            catalog = catalogWithYtmLate,
            profileId = "userA",
            epochDay = 100L,
            cache = cache,
            stillLoading = false,
            isPartialCatalog = false,
        )
        assertEquals(day100.map { it.title }, day100AfterLate.map { it.title })

        // Different profile on same day gets different deterministic set (with high probability on 16 items)
        val otherProfileCache = InMemoryDailyCategoryCache()
        val otherProfileDay100 = DualHomeMerge.selectDailyExploreCategories(
            catalog = catalog,
            profileId = "userB",
            epochDay = 100L,
            cache = otherProfileCache,
            stillLoading = false,
            isPartialCatalog = false,
        )
        assertNotEquals(day100.map { it.title }, otherProfileDay100.map { it.title })

        // Offline fallback (empty catalog) returns persisted 6 from cache
        val offlineFallback = DualHomeMerge.selectDailyExploreCategories(
            catalog = emptyList(),
            profileId = "userA",
            epochDay = 100L,
            cache = cache,
            stillLoading = false,
            isPartialCatalog = true,
        )
        assertEquals(day100.map { it.title }, offlineFallback.map { it.title })

        // Permanent removal of slot #2 (index 2) replaces ONLY index 2, keeping 0,1,3,4,5 in place
        val removedTitle = day100[2].title
        val reducedCatalog = catalog.filterNot { it.title == removedTitle }
        val replaced = DualHomeMerge.selectDailyExploreCategories(
            catalog = reducedCatalog,
            profileId = "userA",
            epochDay = 100L,
            cache = cache,
            stillLoading = false,
            isPartialCatalog = false,
        )
        assertEquals(6, replaced.size)
        assertEquals(day100[0].title, replaced[0].title)
        assertEquals(day100[1].title, replaced[1].title)
        assertNotEquals(removedTitle, replaced[2].title)
        assertEquals(day100[3].title, replaced[3].title)
        assertEquals(day100[4].title, replaced[4].title)
        assertEquals(day100[5].title, replaced[5].title)

        // Day 101 excludes Day 100's 6 because catalog has 15 items (>= 12)
        val day101 = DualHomeMerge.selectDailyExploreCategories(
            catalog = reducedCatalog,
            profileId = "userA",
            epochDay = 101L,
            cache = cache,
            stillLoading = false,
            isPartialCatalog = false,
        )
        assertEquals(6, day101.size)
        val day100Set = replaced.mapTo(HashSet()) { it.title }
        assertTrue(day101.none { it.title in day100Set })
    }

    @Test
    fun homeFeedLoadExplorePopulatesFullCatalogAnd20YtmAnd15SpotifyCharts() = runBlocking {
        val sp = object : SpotifyFeedAdapter {
            override val isReady = true
            override suspend fun homeFeed(facet: String, itemsPerShelf: Int) = null
            override suspend fun madeForYouShelves() = emptyList<app.myspoti.api.Shelf>()
            override suspend fun likedCount() = 0
            override suspend fun recentEntries(limit: Int) = emptyList<app.myspoti.api.RecentEntry>()
            override suspend fun whatsNewAlbums(limit: Int) = emptyList<app.myspoti.api.Album>()
            override suspend fun newReleases() = emptyList<com.music.spotui.data.entity.AlbumsModel>()
            override suspend fun chartTracks(limit: Int) = (1..limit).map { i ->
                Track("spotify:track:sp$i", "SP $i", 200_000L, listOf(ArtistRef("spotify:artist:a", "Art")), null)
            }
            override suspend fun categories() = (1..25).map { i ->
                Category("spotify:page:sp$i", "SP Cat $i", emptyList(), "#112233")
            }
        }
        val yt = object : YtmFeedAdapter {
            override suspend fun home(params: String?) = YtmParse.YtmHomePage()
            override suspend fun homeMore(continuation: String) = YtmParse.YtmHomePage()
            override suspend fun mixedForYou() = YtmParse.YtmShelf("Mix")
            override suspend fun likedCount() = 0
            override suspend fun history(limit: Int) = emptyList<Track>()
            override suspend fun explore() = YtmParse.YtmExplorePage(
                charts = (1..25).map { i ->
                    Track("ytmusic:track:yt$i", "YT $i", 200_000L, listOf(ArtistRef("ytmusic:artist:u", "YArt")), null)
                },
                moods = (1..25).map { i ->
                    YtmParse.YtmMoodTile("YT Cat $i", "FEmusic_m$i", "p$i", 0xFF334455L)
                },
            )
            override suspend fun samples(continuation: String?) = YtmParse.YtmSamplesPage()
        }

        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { AccountStatus(spotifyConnected = true, ytmConnected = true, spotifyUser = "spU", ytmUser = "ytU") },
            epochDay = { 10L },
            localEpochDay = { 20_000L },
            dailyCategoryCache = InMemoryDailyCategoryCache(),
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadExplore()
        val state = feed.exploreState.value
        assertEquals(15, state.spotifyCharts.size)
        assertEquals(20, state.ytmCharts.size)
        assertEquals(50, state.allCategories.size)
        assertEquals(6, state.dailySixCategories.size)
        assertFalse(state.isPartialCatalog)
    }
}
