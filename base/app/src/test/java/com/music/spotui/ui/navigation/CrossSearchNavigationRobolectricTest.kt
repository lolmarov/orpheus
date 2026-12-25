package com.music.spotui.ui.navigation

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.music.spotui.data.api.Api
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.CrossServiceSearchBridge
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HubLibraryState
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.buildLibraryIdentityKey
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.screens.HubLibraryScreen
import com.music.spotui.ui.screens.HubSearchScreen
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * JVM Robolectric counterpart of [CrossSearchNavigationTest] executing directly in
 * `:app:testDebugUnitTest`. Mounts the REAL [HubLibraryScreen], REAL [HubSearchScreen],
 * REAL [SearchViewModel], REAL [MainBottomNavigation], and REAL [CrossServiceSearchBridge].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class CrossSearchNavigationRobolectricTest {

    @get:Rule
    val rule = createComposeRule()

    private val testAccount = AccountStatus(
        spotifyConnected = true,
        ytmConnected = true,
        spotifyUser = "SpotifyTest",
        ytmUser = "YtmTest",
        spotifyAccountId = "sp-test-1",
        ytmAccountKey = "ytm-test-1",
    )

    private val testAccountKey = buildLibraryIdentityKey(testAccount)

    private fun buildLibraryItems(): List<HubLibraryItem> =
        (0 until 40).map { idx ->
            val service = if (idx % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM
            val prefix = if (service == ServiceSource.SPOTIFY) "spotify:playlist:" else "ytmusic:playlist:"
            HubLibraryItem(
                id = "pl-$idx",
                uri = "${prefix}pl-$idx",
                name = "Library Collection $idx",
                subtitle = if (service == ServiceSource.SPOTIFY) "Spotify · Плейлист" else "YT Music · Плейлист",
                coverUri = "",
                service = service,
                isPlaylist = true,
                kind = HubLibraryKind.PLAYLIST,
                lastOpenedAt = (1_000L + (40 - idx) * 10L),
            )
        }

    @Before
    fun setUp() {
        val application = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, application)
        CrossServiceSearchBridge.resetForTests()
        SearchViewModel.clearCache()
        AppModePref.set(application, AppMode.HUB)
    }

    private fun tabNode(label: String) =
        rule.onNode(hasText(label) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab))

    private fun clickTabAt(label: String, fractionX: Float, fractionY: Float) {
        tabNode(label).performTouchInput {
            val x = (width * fractionX).coerceIn(1f, (width - 1f).coerceAtLeast(1f))
            val y = (height * fractionY).coerceIn(1f, (height - 1f).coerceAtLeast(1f))
            click(Offset(x, y))
        }
        rule.waitForIdle()
    }

    @Test
    fun twentyCyclesRealHubLibraryAndHubSearchWithDelayedAsyncPreserveTabScrollAndPlayback() {
        val application = RuntimeEnvironment.getApplication()
        val dispatchedQueries = Collections.synchronizedList(mutableListOf<Triple<String, Boolean, Boolean>>())
        val asyncDeliveries = AtomicInteger(0)
        val keyboardDismissals = AtomicInteger(0)
        val savedScrolls = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())
        val requestStarted = AtomicReference<CompletableDeferred<Unit>?>(null)
        val requestRelease = AtomicReference<CompletableDeferred<Unit>?>(null)

        val searchVm = SearchViewModel(
            repository = AppRepository(Api(application)),
            currentSongState = CurrentSongState(),
            dualSearchProvider = { query, includeSpotify, includeYtm, _ ->
                dispatchedQueries += Triple(query, includeSpotify, includeYtm)
                // Signal the exact request start and hold its response until the test releases it.
                val started = checkNotNull(requestStarted.get()) { "No start signal for $query" }
                val release = checkNotNull(requestRelease.get()) { "No release gate for $query" }
                started.complete(Unit)
                release.await()
                asyncDeliveries.incrementAndGet()
                val track = DualTrackItem(
                    id = "res-${query.hashCode()}",
                    uri = if (includeSpotify) "spotify:track:res-${query.hashCode()}" else "ytmusic:track:res-${query.hashCode()}",
                    title = "Found $query",
                    artist = "Artist",
                    service = if (includeSpotify) ServiceSource.SPOTIFY else ServiceSource.YTM,
                    playUrl = "",
                )
                DualSearchResult(
                    spotifyConnected = true,
                    ytmConnected = true,
                    spotify = if (includeSpotify) ServiceSearchBucket(tracks = listOf(track)) else ServiceSearchBucket(),
                    ytm = if (includeYtm) ServiceSearchBucket(tracks = listOf(track)) else ServiceSearchBucket(),
                )
            },
            suggestionProvider = { _, _, _, _ -> emptyList() },
            modeProvider = { AppMode.HUB },
        )

        val libraryState = HubLibraryState(
            accountKey = testAccountKey,
            items = buildLibraryItems(),
            hasCatalogData = true,
            loading = false,
        )
        val initialNowPlaying = SongPlayer.nowPlaying.value

        lateinit var nav: NavHostController
        lateinit var libraryListState: LazyListState
        lateinit var uiScope: CoroutineScope
        lateinit var homeLabel: String
        lateinit var searchLabel: String
        lateinit var libraryLabel: String

        rule.setContent {
            val localCtx = LocalContext.current
            homeLabel = localCtx.getString(Routes.Home.labelRes)
            searchLabel = localCtx.getString(Routes.Search.labelRes)
            libraryLabel = localCtx.getString(app.myspoti.engine.R.string.nav_library_hub)
            nav = rememberNavController()
            libraryListState = rememberLazyListState()
            uiScope = rememberCoroutineScope()

            Column(Modifier.fillMaxSize()) {
                NavHost(
                    navController = nav,
                    startDestination = Routes.Home.route,
                    modifier = Modifier.weight(1f),
                ) {
                    composable(Routes.Home.route) {
                        Box(Modifier.fillMaxSize().testTag("screen_home")) { Text("Home") }
                    }
                    composable(Routes.Explore.route) {
                        Box(Modifier.fillMaxSize().testTag("screen_explore")) { Text("Explore") }
                    }
                    composable(Routes.Search.route) {
                        HubSearchScreen(
                            navController = nav,
                            searchViewModel = searchVm,
                            accountStatusOverride = testAccount,
                            spotifyReadyOverride = true,
                            autoLoadExplore = false,
                            onKeyboardDismissed = { keyboardDismissals.incrementAndGet() },
                        )
                    }
                    composable(Routes.Library.route) {
                        HubLibraryScreen(
                            navController = nav,
                            externalListState = libraryListState,
                            accountStatusOverride = testAccount,
                            stateOverride = libraryState,
                            autoRefresh = false,
                            onSaveScroll = { idx, off -> savedScrolls += (idx to off) },
                        )
                    }
                }
                MainBottomNavigation(navController = nav)
            }
        }

        rule.waitForIdle()
        tabNode(homeLabel).assertIsSelected()
        tabNode(libraryLabel).assertIsNotSelected()

        // Navigate to real HubLibraryScreen and scroll down to row 18.
        clickTabAt(libraryLabel, 0.5f, 0.5f)
        assertEquals(Routes.Library.route, nav.currentBackStackEntry?.destination?.route)
        tabNode(libraryLabel).assertIsSelected()
        tabNode(searchLabel).assertIsNotSelected()

        rule.runOnIdle {
            uiScope.launch { libraryListState.scrollToItem(18) }
        }
        rule.waitUntil(timeoutMillis = 3_000L) {
            libraryListState.firstVisibleItemIndex >= 15
        }
        rule.waitForIdle()
        val expectedScrollIndex = libraryListState.firstVisibleItemIndex

        val touchPoints = listOf(
            0.50f to 0.50f,
            0.12f to 0.50f,
            0.88f to 0.50f,
            0.50f to 0.15f,
        )

        val hubRoutes = tabRoutesForMode(AppMode.HUB)
        repeat(20) { cycle ->
            val targetService = if (cycle % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM
            val query = "DEMON'S SHOT $cycle"
            val (fx, fy) = touchPoints[cycle % touchPoints.size]
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            requestStarted.set(started)
            requestRelease.set(release)
            val dismissalsBefore = keyboardDismissals.get()

            rule.runOnUiThread {
                val reqId = CrossServiceSearchBridge.requestSearch(query, targetService)
                assertNotNull(reqId)
                nav.navigateTopLevelTab(Routes.Search.route, saveState = true, restoreState = false)
            }
            rule.waitForIdle()
            assertEquals(Routes.Search.route, nav.currentBackStackEntry?.destination?.route)
            tabNode(searchLabel).assertIsSelected()
            tabNode(libraryLabel).assertIsNotSelected()
            assertNull(CrossServiceSearchBridge.consumePendingSearch())
            assertEquals(query, searchVm.query)

            fun hasQueryResult(): Boolean = searchVm.dualResults.value.let { result ->
                (result.spotify.tracks + result.ytm.tracks).any { it.title == "Found $query" }
            }

            // Wait for this exact request to start, and prove its response is still withheld.
            rule.waitUntil(timeoutMillis = 5_000L) {
                started.isCompleted
            }
            assertTrue("Cycle $cycle: dual search request must start", started.isCompleted)
            assertFalse("Cycle $cycle: delayed response must not be delivered before release", hasQueryResult())
            assertTrue("Cycle $cycle: dual search must still be loading while held", searchVm.dualLoading.value)
            assertEquals(cycle, asyncDeliveries.get())

            // Tap real «Медиатека» tab at varying center/edge coordinates BEFORE releasing the response.
            clickTabAt(libraryLabel, fx, fy)

            assertTrue(
                "Cycle $cycle: HubSearchScreen must dismiss keyboard on dispose",
                keyboardDismissals.get() > dismissalsBefore,
            )
            assertEquals(
                "Cycle $cycle ($targetService, tap=$fx,$fy): Library must be selected before delayed response",
                Routes.Library.route,
                nav.currentBackStackEntry?.destination?.route,
            )
            tabNode(libraryLabel).assertIsSelected()
            tabNode(searchLabel).assertIsNotSelected()

            // Now let the response arrive while the user is already on Library.
            release.complete(Unit)
            rule.waitUntil(timeoutMillis = 5_000L) {
                asyncDeliveries.get() == cycle + 1 &&
                    !searchVm.dualLoading.value &&
                    hasQueryResult()
            }
            assertTrue(
                "Cycle $cycle: delayed response must be applied to SearchViewModel",
                hasQueryResult(),
            )
            rule.waitForIdle()

            assertEquals(
                "Cycle $cycle ($targetService, tap=$fx,$fy): Search must NOT replace Library after delayed response",
                Routes.Library.route,
                nav.currentBackStackEntry?.destination?.route,
            )
            assertEquals(
                Routes.Library.route,
                resolveSelectedTabRoute(
                    nav.currentBackStackEntry?.destination?.route,
                    hubRoutes,
                    nav.currentBackStack.value.mapNotNull { it.destination.route },
                ),
            )
            assertFalse(
                "Cycle $cycle: Search must not remain on active back stack beneath Library",
                nav.currentBackStack.value.any { it.destination.route == Routes.Search.route },
            )
            tabNode(libraryLabel).assertIsSelected()
            tabNode(searchLabel).assertIsNotSelected()
            tabNode(homeLabel).assertIsNotSelected()
            assertEquals(
                "Cycle $cycle: Real HubLibraryScreen scroll position must be preserved",
                expectedScrollIndex,
                libraryListState.firstVisibleItemIndex,
            )
            assertEquals(
                "Cycle $cycle: Playback state must remain untouched during cross-service search",
                initialNowPlaying,
                SongPlayer.nowPlaying.value,
            )
        }

        assertEquals(20, asyncDeliveries.get())
        assertEquals(20, dispatchedQueries.size)
        assertTrue(savedScrolls.any { it.first == expectedScrollIndex })

        clickTabAt(homeLabel, 0.85f, 0.50f)
        assertEquals(Routes.Home.route, nav.currentBackStackEntry?.destination?.route)
        tabNode(homeLabel).assertIsSelected()
        tabNode(libraryLabel).assertIsNotSelected()
    }

    @Test
    fun rotationAndStateRestorationWithRealScreensPreserveLibraryWithoutResurrectingSearch() {
        val application = RuntimeEnvironment.getApplication()
        val restorationTester = StateRestorationTester(rule)
        val searchVm = SearchViewModel(
            repository = AppRepository(Api(application)),
            currentSongState = CurrentSongState(),
            dualSearchProvider = { _, _, _, _ -> DualSearchResult(spotifyConnected = true, ytmConnected = true) },
            suggestionProvider = { _, _, _, _ -> emptyList() },
            modeProvider = { AppMode.HUB },
        )
        val libraryState = HubLibraryState(
            accountKey = testAccountKey,
            items = buildLibraryItems(),
            hasCatalogData = true,
            loading = false,
        )

        lateinit var nav: NavHostController
        lateinit var libraryLabel: String
        lateinit var searchLabel: String

        restorationTester.setContent {
            val localCtx = LocalContext.current
            libraryLabel = localCtx.getString(app.myspoti.engine.R.string.nav_library_hub)
            searchLabel = localCtx.getString(Routes.Search.labelRes)
            nav = rememberNavController()

            Column(Modifier.fillMaxSize()) {
                NavHost(
                    navController = nav,
                    startDestination = Routes.Home.route,
                    modifier = Modifier.weight(1f),
                ) {
                    composable(Routes.Home.route) { Box(Modifier.fillMaxSize()) }
                    composable(Routes.Explore.route) { Box(Modifier.fillMaxSize()) }
                    composable(Routes.Search.route) {
                        HubSearchScreen(
                            navController = nav,
                            searchViewModel = searchVm,
                            accountStatusOverride = testAccount,
                            spotifyReadyOverride = true,
                            autoLoadExplore = false,
                        )
                    }
                    composable(Routes.Library.route) {
                        HubLibraryScreen(
                            navController = nav,
                            accountStatusOverride = testAccount,
                            stateOverride = libraryState,
                            autoRefresh = false,
                        )
                    }
                }
                MainBottomNavigation(navController = nav)
            }
        }

        clickTabAt(libraryLabel, 0.5f, 0.5f)
        rule.runOnUiThread {
            CrossServiceSearchBridge.requestSearch("Rotation Test Track", ServiceSource.YTM)
            nav.navigateTopLevelTab(Routes.Search.route, saveState = true, restoreState = false)
        }
        rule.waitForIdle()
        tabNode(searchLabel).assertIsSelected()

        clickTabAt(libraryLabel, 0.2f, 0.5f)
        assertEquals(Routes.Library.route, nav.currentBackStackEntry?.destination?.route)
        tabNode(libraryLabel).assertIsSelected()

        restorationTester.emulateSavedInstanceStateRestore()
        rule.waitForIdle()

        assertEquals(Routes.Library.route, nav.currentBackStackEntry?.destination?.route)
        tabNode(libraryLabel).assertIsSelected()
        tabNode(searchLabel).assertIsNotSelected()
    }

    @Test
    fun hubLibraryShowsRetryBannerWhenCatalogRefreshFails() {
        val libraryState = HubLibraryState(
            accountKey = testAccountKey,
            items = buildLibraryItems().take(4),
            hasCatalogData = true,
            loading = false,
            spotifyFailed = true,
        )
        rule.setContent {
            val nav = rememberNavController()
            HubLibraryScreen(
                navController = nav,
                accountStatusOverride = testAccount,
                stateOverride = libraryState,
                autoRefresh = false,
            )
        }
        rule.waitForIdle()
        rule.onNodeWithText("Не удалось обновить Spotify").assertIsDisplayed()
        rule.onNodeWithText("Повторить").assertIsDisplayed()
    }
}
