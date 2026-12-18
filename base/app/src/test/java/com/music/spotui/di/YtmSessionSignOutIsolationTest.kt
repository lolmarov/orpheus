package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import app.myspoti.api.Album
import app.myspoti.api.ArtistRef
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.RecentItem
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.InnerTube
import app.myspoti.ytmusic.Ytm
import app.myspoti.ytmusic.YtmLibrary
import app.myspoti.ytmusic.YtmParse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import com.music.spotui.data.api.ScreenCache
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HomeFeed
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.SpotifyFeedAdapter
import com.music.spotui.data.repository.YtmFeedAdapter
import com.music.spotui.ui.screens.ContextViewModel
import com.music.spotui.ui.viewmodel.DualSearchCache
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class YtmSessionSignOutIsolationTest {

    private class FakeSpotifyFeedAdapter : SpotifyFeedAdapter {
        override var isReady: Boolean = true
        var onHomeFeed: suspend (String, Int) -> SpotifyHomeFeed? = { _, _ -> null }
        var onMadeForYou: suspend () -> List<Shelf> = { emptyList() }
        var onLikedCount: suspend () -> Int? = { null }
        var onRecents: suspend (Int) -> List<RecentEntry> = { emptyList() }
        var onWhatsNew: suspend (Int) -> List<Album> = { emptyList() }
        var onNewReleases: suspend () -> List<AlbumsModel> = { emptyList() }
        var onCharts: suspend (Int) -> List<Track> = { emptyList() }
        var onCategories: suspend () -> List<Category> = { emptyList() }
        var onCategoryPage: suspend (String) -> BrowsePage? = { null }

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

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
        YtmSessionManager.resetHooksForTests()
        SongPlayer.library.clear()
        ContextViewModel.clearCache()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
        CookieManager.getInstance().removeAllCookies(null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        YtmSessionManager.resetHooksForTests()
        SongPlayer.library.clear()
        ContextViewModel.clearCache()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
        CookieManager.getInstance().removeAllCookies(null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun spTrack(id: String, name: String) = Track(
        uri = "spotify:track:$id",
        name = name,
        durationMs = 200_000L,
        artists = listOf(ArtistRef("spotify:artist:spA1", "Spotify Artist")),
        album = null,
    )

    private fun ytTrack(id: String, name: String) = Track(
        uri = "ytmusic:track:$id",
        name = name,
        durationMs = 190_000L,
        artists = listOf(ArtistRef("ytmusic:artist:UC_A1", "YTM Artist")),
        album = null,
    )

    private fun buildSpotifyAdapter(): FakeSpotifyFeedAdapter = FakeSpotifyFeedAdapter().apply {
        onHomeFeed = { _, _ ->
            SpotifyHomeFeed(
                greeting = "Добрый вечер",
                filters = emptyList(),
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:sp_mixes",
                        title = "Spotify Mixes",
                        items = listOf(
                            MediaCard("spotify:playlist:sp_mix_1", MediaKind.PLAYLIST, "Spotify Mix 1", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:sp_mix_2", MediaKind.PLAYLIST, "Spotify Mix 2", "Spotify", emptyList()),
                        ),
                        total = 2,
                    ),
                ),
            )
        }
        onLikedCount = { 42 }
        onRecents = {
            listOf(
                RecentEntry(RecentItem("spotify:track:sp_recent_1", MediaKind.TRACK, "Spotify Recent", "Spotify Artist", emptyList(), 200_000L)),
            )
        }
        onCategories = { listOf(Category("spotify:page:sp_focus", "Фокус", emptyList(), "#50B8A8")) }
        onCategoryPage = {
            BrowsePage(
                uri = "spotify:page:sp_focus",
                title = "Фокус",
                shelves = listOf(
                    Shelf(
                        uri = "spotify:section:sp_exp_1",
                        title = "Spotify Explore Shelf",
                        items = listOf(
                            MediaCard("spotify:playlist:sp_exp_p1", MediaKind.PLAYLIST, "Focus 1", "Spotify", emptyList()),
                            MediaCard("spotify:playlist:sp_exp_p2", MediaKind.PLAYLIST, "Focus 2", "Spotify", emptyList()),
                        ),
                        total = 2,
                    ),
                ),
            )
        }
        onCharts = { listOf(spTrack("sp_chart_1", "Spotify Chart Song")) }
    }

    private fun ytmHomePage(label: String, playlistId: String, trackId: String, videoId: String) = YtmParse.YtmHomePage(
        chips = listOf(YtmParse.YtmChip("Фокус $label", "FEmusic_home", "chip_$label", false)),
        quickPicks = listOf(ytTrack(trackId, "Quick Pick $label")),
        shelves = listOf(
            YtmParse.YtmShelf(
                title = "$label Mix",
                items = listOf(
                    YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:$playlistId", "$label Playlist", null, "YTM", emptyList(), 12)),
                ),
            ),
        ),
        videos = listOf(YtmParse.YtmVideoCard(videoId, "$label Video", "Artist $label", "https://img/v.jpg", "3:10")),
    )

    @Test
    fun signOutClearsYtmLibraryKeysAndPersistedPrefsWhilePreservingSpotifyKeys() {
        val prefs = app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE)
        prefs.edit().putBoolean("signed_in", true).putString("user_name", "@accountA").commit()
        CookieManager.getInstance().setCookie(Ytm.ORIGIN, "SAPISID=sapisid_account_a")

        YtmSessionManager.init(app)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(YtmSessionManager.signedIn.value)
        assertEquals("@accountA", YtmSessionManager.userName.value)

        SongPlayer.library["ytmusic:track:acctA_1"] = true
        SongPlayer.library["ytmusic:track:acctA_2"] = true
        SongPlayer.library["spotify:track:sp_keep_1"] = true
        SongPlayer.library["spotify:album:sp_keep_album"] = true

        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(YtmSessionManager.signedIn.value)
        assertNull(YtmSessionManager.userName.value)
        assertFalse(prefs.getBoolean("signed_in", true))
        assertNull(prefs.getString("user_name", null))

        // Account A YTM library entries must be removed; Spotify entries must remain untouched.
        assertFalse("ytmusic:track:acctA_1 must be cleared on YTM signOut", "ytmusic:track:acctA_1" in SongPlayer.library)
        assertFalse("ytmusic:track:acctA_2 must be cleared on YTM signOut", "ytmusic:track:acctA_2" in SongPlayer.library)
        assertEquals(true, SongPlayer.library["spotify:track:sp_keep_1"])
        assertEquals(true, SongPlayer.library["spotify:album:sp_keep_album"])

        // Simulated restart must not restore Account A.
        YtmSessionManager.init(app)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(YtmSessionManager.signedIn.value)
        assertNull(YtmSessionManager.userName.value)
    }

    @Test
    fun invalidateAfterYtmSignOutClearsYtmHomeExploreSamplesWhilePreservingSpotify() = runBlocking {
        val sp = buildSpotifyAdapter()
        val yt = FakeYtmFeedAdapter().apply {
            onHome = { ytmHomePage("Account A", "PL_A1", "ytA_qp1", "vidA_1") }
            onLikedCount = { 77 }
            onHistory = { listOf(ytTrack("ytA_hist1", "Account A History")) }
            onExplore = {
                YtmParse.YtmExplorePage(
                    charts = listOf(ytTrack("ytA_chart1", "YTM Chart A")),
                    videos = listOf(YtmParse.YtmVideoCard("vidA_exp1", "YTM Explore Video A", "Artist A", "https://img/a.jpg")),
                    sections = listOf(
                        YtmParse.YtmShelf(
                            title = "Account A Explore",
                            items = listOf(
                                YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:PL_A_EXP", "Exp A", null, "YTM", emptyList(), 10)),
                            ),
                        ),
                    ),
                )
            }
            onSamples = {
                YtmParse.YtmSamplesPage(
                    items = listOf(YtmParse.YtmSampleItem("vidA_sample1", "Sample A", "Artist A")),
                )
            }
        }

        var status = AccountStatus(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyUser = "SpotifyUser",
            ytmUser = "@accountA",
        )
        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { status },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        feed.loadHome()
        feed.loadExplore()
        feed.loadSamples()

        assertTrue(feed.homeState.value.ytmShelves.isNotEmpty())
        assertEquals(77, feed.homeState.value.ytmLikedCount)
        assertTrue(feed.homeState.value.spotifySections.isNotEmpty())
        assertEquals(42, feed.homeState.value.spotifyLikedCount)
        assertTrue(feed.exploreState.value.ytmExploreSections.isNotEmpty())
        assertTrue(feed.exploreState.value.spotifyExploreShelves.isNotEmpty())
        assertTrue(feed.samplesState.value.items.isNotEmpty())

        // User signs out of YTM while keeping Spotify connected.
        status = status.copy(ytmConnected = false, ytmUser = null)
        feed.invalidate()

        val homeAfter = feed.homeState.value
        assertFalse(homeAfter.ytmConnected)
        assertTrue("ytmShelves must be cleared after YTM sign-out", homeAfter.ytmShelves.isEmpty())
        assertTrue("ytmShelf must be cleared after YTM sign-out", homeAfter.ytmShelf.isEmpty())
        assertNull("ytmLikedCount must be cleared after YTM sign-out", homeAfter.ytmLikedCount)
        assertTrue("ytmQuickPicks must be cleared after YTM sign-out", homeAfter.ytmQuickPicks.isEmpty())
        assertTrue("ytmVideos must be cleared after YTM sign-out", homeAfter.ytmVideos.isEmpty())
        assertTrue("ytmChips must be cleared after YTM sign-out", homeAfter.ytmChips.isEmpty())
        assertTrue(homeAfter.mainRecommendations.none { it.service == ServiceSource.YTM })
        assertTrue(homeAfter.recentlyPlayed.none { it.service == ServiceSource.YTM })

        val exploreAfter = feed.exploreState.value
        assertFalse(exploreAfter.ytmConnected)
        assertTrue("ytmExploreSections must be cleared after YTM sign-out", exploreAfter.ytmExploreSections.isEmpty())
        assertTrue("ytmCharts must be cleared after YTM sign-out", exploreAfter.ytmCharts.isEmpty())
        assertTrue("videosAndLives must be cleared after YTM sign-out", exploreAfter.videosAndLives.isEmpty())
        assertTrue("samplesState must be cleared after YTM sign-out", feed.samplesState.value.items.isEmpty())

        // Spotify state must stay completely intact.
        assertTrue(homeAfter.spotifyConnected)
        assertTrue(homeAfter.spotifySections.isNotEmpty())
        assertEquals(42, homeAfter.spotifyLikedCount)
        assertTrue(homeAfter.recentlyPlayed.any { it.service == ServiceSource.SPOTIFY })
        assertTrue(exploreAfter.spotifyConnected)
        assertTrue(exploreAfter.spotifyExploreShelves.isNotEmpty())
        assertTrue(exploreAfter.spotifyCharts.isNotEmpty())
    }

    @Test
    fun lateAccountAResponseDuringSignOutAndSwitchDoesNotRepopulateHomeOrSamples() = runBlocking {
        val sp = buildSpotifyAdapter()
        val homeAGate = CompletableDeferred<Unit>()
        val samplesAGate = CompletableDeferred<Unit>()
        val switchAGate = CompletableDeferred<Unit>()
        var activeAccount = "A"

        val yt = FakeYtmFeedAdapter().apply {
            onHome = {
                when (activeAccount) {
                    "A_SIGNOUT" -> {
                        homeAGate.await()
                        ytmHomePage("Account A Stale", "PL_A_STALE", "ytA_stale", "vidA_stale")
                    }
                    "A_SWITCH" -> {
                        switchAGate.await()
                        ytmHomePage("Account A Delayed", "PL_A_DELAYED", "ytA_delayed", "vidA_delayed")
                    }
                    else -> ytmHomePage("Account B", "PL_B1", "ytB_qp1", "vidB_1")
                }
            }
            onLikedCount = {
                if (activeAccount == "B") 9 else 77
            }
            onSamples = {
                if (activeAccount == "A_SIGNOUT") {
                    samplesAGate.await()
                    YtmParse.YtmSamplesPage(items = listOf(YtmParse.YtmSampleItem("vidA_sample_stale", "Stale A", "Artist A")))
                } else {
                    YtmParse.YtmSamplesPage(items = listOf(YtmParse.YtmSampleItem("vidB_sample1", "Sample B", "Artist B")))
                }
            }
        }

        var status = AccountStatus(spotifyConnected = true, ytmConnected = true, spotifyUser = "SpUser", ytmUser = "@accountA")
        val feed = HomeFeed(
            spotify = sp,
            ytm = yt,
            accounts = { status },
            epochDay = { 20_000L },
            clockMs = { 100_000L },
            ioDispatcher = Dispatchers.Unconfined,
        )

        // 1) Sign-out while Account A requests are in-flight: late A responses must be dropped.
        activeAccount = "A_SIGNOUT"
        val inFlightHomeA = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadHome(force = true) }
        val inFlightSamplesA = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadSamples(force = true) }

        status = status.copy(ytmConnected = false, ytmUser = null)
        feed.invalidate()

        homeAGate.complete(Unit)
        samplesAGate.complete(Unit)
        inFlightHomeA.join()
        inFlightSamplesA.join()

        assertTrue("Late A home response must not repopulate after sign-out", feed.homeState.value.ytmShelves.isEmpty())
        assertNull("Late A likedCount must not repopulate after sign-out", feed.homeState.value.ytmLikedCount)
        assertTrue("Late A samples response must not repopulate after sign-out", feed.samplesState.value.items.isEmpty())

        // 2) Account A -> B switch while Account A loadHome is still in-flight.
        status = status.copy(ytmConnected = true, ytmUser = "@accountA")
        activeAccount = "A_SWITCH"
        val delayedHomeA = launch(start = CoroutineStart.UNDISPATCHED) { feed.loadHome(force = true) }

        // Switch to Account B and load B's home & samples.
        activeAccount = "B"
        status = status.copy(ytmConnected = true, ytmUser = "@accountB")
        feed.invalidate()
        feed.loadHome(force = true)
        feed.loadSamples(force = true)

        assertTrue(feed.homeState.value.ytmShelves.any { it.title == "Account B Mix" })
        assertEquals(9, feed.homeState.value.ytmLikedCount)
        assertEquals(listOf("vidB_sample1"), feed.samplesState.value.items.map { it.videoId })

        // Account A's delayed home response now arrives: must NOT overwrite B or Spotify.
        switchAGate.complete(Unit)
        delayedHomeA.join()

        val finalHome = feed.homeState.value
        assertTrue(finalHome.ytmShelves.any { it.title == "Account B Mix" })
        assertFalse(finalHome.ytmShelves.any { it.title.contains("Account A") })
        assertEquals(9, finalHome.ytmLikedCount)
        assertTrue(finalHome.spotifySections.isNotEmpty())
        assertEquals(42, finalHome.spotifyLikedCount)
    }

    @Test
    fun lateVerifySessionFromAccountARejectedAfterSignOutAndAfterSwitchToBWithRestartCheck() = runBlocking {
        val prefs = app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE)
        val accountARefreshGate = CompletableDeferred<Boolean>()
        val accountBNameGate = CompletableDeferred<String?>()
        var currentCookieSignedIn = true

        YtmSessionManager.signOutAction = {
            currentCookieSignedIn = false
        }
        YtmSessionManager.refreshSignInProvider = { accountARefreshGate.await() }
        YtmSessionManager.accountNameProvider = { "@accountA" }

        // 1) Start session A verification, then signOut BEFORE verifySession completes.
        prefs.edit().putBoolean("signed_in", true).putString("user_name", "@accountA").commit()
        YtmSessionManager.init(app)
        val epochBeforeSignOut = YtmSessionManager.sessionEpoch

        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(YtmSessionManager.sessionEpoch > epochBeforeSignOut)
        assertFalse(YtmSessionManager.signedIn.value)
        assertNull(YtmSessionManager.userName.value)
        assertFalse(AccountRepository.status.value.ytmConnected)

        // Late Account A refreshSignIn now returns true -> must be rejected by epoch guard!
        accountARefreshGate.complete(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Late A verifySession must not restore signedIn after signOut", YtmSessionManager.signedIn.value)
        assertNull("Late A verifySession must not restore userName after signOut", YtmSessionManager.userName.value)
        assertFalse(prefs.getBoolean("signed_in", true))
        assertNull(prefs.getString("user_name", null))

        // 2) Account A -> Account B switch while A's accountName() is still in flight.
        val accountANameGate = CompletableDeferred<String?>()
        var resolveCall = 0
        currentCookieSignedIn = true
        YtmSessionManager.refreshSignInProvider = { currentCookieSignedIn }
        YtmSessionManager.accountNameProvider = {
            resolveCall++
            if (resolveCall == 1) accountANameGate.await() else accountBNameGate.await()
        }

        // Start Account A sign-in (suspends on accountANameGate).
        YtmSessionManager.onSignInFinished(true)
        SongPlayer.library["ytmusic:track:fromA"] = true
        SongPlayer.library["spotify:track:spStillHere"] = true

        // Switch directly to Account B while A's accountName is still suspended.
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Switching A->B must clear Account A's YTM library keys", "ytmusic:track:fromA" in SongPlayer.library)
        assertEquals(true, SongPlayer.library["spotify:track:spStillHere"])

        // Resolve Account B first, then let stale Account A finish late.
        accountBNameGate.complete("@accountB")
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals("@accountB", YtmSessionManager.userName.value)
        assertEquals("@accountB", prefs.getString("user_name", null))

        accountANameGate.complete("@accountA")
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(YtmSessionManager.signedIn.value)
        assertEquals("Late A accountName must not overwrite B", "@accountB", YtmSessionManager.userName.value)
        assertEquals("@accountB", prefs.getString("user_name", null))

        // Simulated restart restores Account B, never Account A.
        YtmSessionManager.init(app)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue(YtmSessionManager.signedIn.value)
        assertEquals("@accountB", YtmSessionManager.userName.value)
    }

    @Test
    fun lateYtmLikeRollbackFromAccountARejectedByEpochAfterSignOutAndSwitch() = runBlocking {
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@accountA" }
        YtmSessionManager.signOutAction = {}

        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val epochA = YtmSessionManager.sessionEpoch
        assertTrue(YtmSessionManager.signedIn.value)

        SongPlayer.library["spotify:track:spKeep"] = true

        // Launch a slow YTM like for Account A that will fail AFTER signOut.
        val likeGate = CompletableDeferred<Unit>()
        val likeJob = launch(start = CoroutineStart.UNDISPATCHED) {
            DualCatalogService.setYtmTrackLikedAwait(
                videoId = "vidA_like11",
                title = "Track A",
                artist = "Artist A",
                liked = true,
                performLike = { _, _ ->
                    likeGate.await()
                    throw IOException("session revoked")
                },
                postMain = { block -> block() },
            )
        }
        assertEquals(true, SongPlayer.library["ytmusic:track:vidA_like11"])

        // User signs out of YTM while the like request is in flight.
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse("ytmusic:track:vidA_like11" in SongPlayer.library)

        // Now A's in-flight like fails -> rollback must NOT re-insert ytmusic:track:vidA_like11!
        likeGate.complete(Unit)
        likeJob.join()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse("Late A like failure must not repopulate SongPlayer.library", "ytmusic:track:vidA_like11" in SongPlayer.library)
        assertFalse(
            "Stale epoch markYtmTrackLikedIfCurrent must be rejected",
            YtmSessionManager.markYtmTrackLikedIfCurrent(epochA, "ytmusic:track:vidA_late22", true),
        )
        assertFalse("ytmusic:track:vidA_late22" in SongPlayer.library)
        assertEquals(true, SongPlayer.library["spotify:track:spKeep"])
    }

    @Test
    fun ytmCacheClearingRemovesOnlyYtmEntriesAcrossSearchContextAndScreenCache() {
        // 1) DualSearchCache.clearYtm() drops YTM/dual results and keeps Spotify-only results.
        val searchCache = DualSearchCache(nowMs = { 1_000L })
        val spOnlyTrack = DualTrackItem("sp1", "spotify:track:sp1", "SP Song", "SP Artist", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp1")
        val ytOnlyTrack = DualTrackItem("yt1", "ytmusic:track:yt1", "YT Song", "YT Artist", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt1")

        searchCache.put(
            "HUB:true:false:ALL",
            "daft punk",
            DualSearchResult(spotifyConnected = true, ytmConnected = false, spotify = ServiceSearchBucket(tracks = listOf(spOnlyTrack))),
        )
        searchCache.put(
            "HUB:true:true:ALL",
            "daft punk",
            DualSearchResult(
                spotifyConnected = true,
                ytmConnected = true,
                spotify = ServiceSearchBucket(tracks = listOf(spOnlyTrack)),
                ytm = ServiceSearchBucket(tracks = listOf(ytOnlyTrack)),
            ),
        )
        searchCache.clearYtm()
        assertTrue(searchCache.get("HUB:true:false:ALL", "daft punk") != null)
        assertNull(searchCache.get("HUB:true:true:ALL", "daft punk"))

        // 2) ContextViewModel.clearYtmCache() removes YTM pages and keeps Spotify pages.
        val spPage = ContextPageModel(uri = "spotify:playlist:spPl1", type = "playlist", name = "SP Playlist", coverUri = "")
        val ytLiked = ContextPageModel(uri = "ytmusic:collection:liked", type = "liked", name = "YTM Liked", coverUri = "")
        val ytPlaylist = ContextPageModel(uri = "ytmusic:playlist:PL_A", type = "playlist", name = "YTM Playlist A", coverUri = "")
        ContextViewModel.putCachedPageForTest("playlist:spPl1", spPage)
        ContextViewModel.putCachedPageForTest("liked-ytm:LM", ytLiked)
        ContextViewModel.putCachedPageForTest("playlist:ytmusic:playlist:PL_A", ytPlaylist)

        ContextViewModel.clearYtmCache()
        assertEquals(spPage, ContextViewModel.cachedPageForTest("playlist:spPl1"))
        assertNull(ContextViewModel.cachedPageForTest("liked-ytm:LM"))
        assertNull(ContextViewModel.cachedPageForTest("playlist:ytmusic:playlist:PL_A"))

        // 3) ScreenCache.clearYtmIn() deletes only YTM page files and preserves Spotify + offline files.
        val tmpDir = File(app.cacheDir, "screen_cache_ytm_test_${System.nanoTime()}").apply { mkdirs() }
        try {
            val spHome = File(tmpDir, "home.json").apply { writeText("{}") }
            val spLiked = File(tmpDir, "liked.json").apply { writeText("[]") }
            val spPageFile = File(tmpDir, "page_spPl1.json").apply { writeText("{}") }
            val offlineFile = File(tmpDir, "offline_page_ytmusic_PL1.json").apply { writeText("{}") }
            val ytPageFile = File(tmpDir, "page_ytmusic_PL_A.json").apply { writeText("{}") }
            val ytAlbumFile = File(tmpDir, "album_page_ytmusic_ALB_A.json").apply { writeText("{}") }

            ScreenCache.clearYtmIn(tmpDir)

            assertTrue(spHome.exists())
            assertTrue(spLiked.exists())
            assertTrue(spPageFile.exists())
            assertTrue(offlineFile.exists())
            assertFalse(ytPageFile.exists())
            assertFalse(ytAlbumFile.exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun signOutAndAccountSwitchInvalidateYtmLibraryCursorsWithoutEagerLazyAccountInit() = runBlocking {
        // 1) Sign-out without touching YtmSessionManager.account must NOT eagerly initialize lazy account/WebView.
        YtmSessionManager.refreshSignInProvider = { false }
        YtmSessionManager.signOutAction = {}
        assertFalse(YtmSessionManager.isAccountInitializedForTests())
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertFalse(
            "YtmSessionManager.signOut() must not eagerly initialize lazy YtmAccount",
            YtmSessionManager.isAccountInitializedForTests(),
        )

        // 2) Active YtmLibrary cursor with same browseId (VLLM) across A -> B switch and late A browseMore response.
        val browseMoreStarted = CompletableDeferred<Unit>()
        val browseMoreRelease = CompletableDeferred<Unit>()
        var activeDataset = "A"
        val rec = okhttp3.Interceptor { chain ->
            val r = chain.request()
            val token = r.url.queryParameter("ctoken")
            val bodyJson = if (token == null) {
                val trackId = if (activeDataset == "A") "vidA_0001" else "vidB_0001"
                """
                {
                  "contents": {
                    "singleColumnBrowseResultsRenderer": {
                      "tabs": [{
                        "tabRenderer": {
                          "content": {
                            "sectionListRenderer": {
                              "contents": [{
                                "musicPlaylistShelfRenderer": {
                                  "contents": [
                                    {
                                      "musicResponsiveListItemRenderer": {
                                        "flexColumns": [{
                                          "musicResponsiveListItemFlexColumnRenderer": {
                                            "text": { "runs": [{ "text": "Song $activeDataset 1", "navigationEndpoint": { "watchEndpoint": { "videoId": "$trackId" } } }] }
                                          }
                                        }, {
                                          "musicResponsiveListItemFlexColumnRenderer": {
                                            "text": { "runs": [{ "text": "Artist $activeDataset" }] }
                                          }
                                        }],
                                        "playlistItemData": { "videoId": "$trackId" }
                                      }
                                    },
                                    {
                                      "continuationItemRenderer": {
                                        "continuationEndpoint": { "continuationCommand": { "token": "NEXT-$activeDataset" } }
                                      }
                                    }
                                  ]
                                }
                              }]
                            }
                          }
                        }
                      }]
                    }
                  }
                }
                """.trimIndent()
            } else {
                if (token == "NEXT-A") {
                    browseMoreStarted.complete(Unit)
                    runBlocking { browseMoreRelease.await() }
                }
                val trackId = if (token == "NEXT-A") "vidA_0002" else "vidB_0002"
                val title = if (token == "NEXT-A") "Song A 2" else "Song B 2"
                """
                {
                  "onResponseReceivedActions": [{
                    "appendContinuationItemsAction": {
                      "continuationItems": [
                        {
                          "musicResponsiveListItemRenderer": {
                            "flexColumns": [{
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "$title", "navigationEndpoint": { "watchEndpoint": { "videoId": "$trackId" } } }] }
                              }
                            }, {
                              "musicResponsiveListItemFlexColumnRenderer": {
                                "text": { "runs": [{ "text": "Artist" }] }
                              }
                            }],
                            "playlistItemData": { "videoId": "$trackId" }
                          }
                        }
                      ]
                    }
                  }]
                }
                """.trimIndent()
            }
            okhttp3.Response.Builder()
                .request(r)
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bodyJson.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val innerTube = InnerTube(
            okhttp3.OkHttpClient.Builder().addInterceptor(rec).build(),
            cookies = { "PREF=x; SAPISID=test; SID=test" },
            clientVersion = { "1.2.3" },
            nowSeconds = { 1_700_000_000L },
        )
        val ytmLib = YtmLibrary(innerTube)
        YtmSessionManager.libraryForTests = ytmLib
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { if (activeDataset == "A") "@accA" else "@accB" }
        YtmSessionManager.accountKeyProvider = { if (activeDataset == "A") "UC_YTM_A" else "UC_YTM_B" }

        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val pageA1 = ytmLib.likedTracks(offset = 0, limit = 1)
        assertEquals(listOf("ytmusic:track:vidA_0001"), pageA1.items.map { it.uri })

        val inFlightA = launch(Dispatchers.IO) {
            ytmLib.likedTracks(offset = 1, limit = 1)
        }
        browseMoreStarted.await()

        // Switch A -> B: YtmSessionManager must invalidate YtmLibrary cursors immediately.
        activeDataset = "B"
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        // Complete late A browseMore response; it must NOT poison B's cursor for VLLM.
        browseMoreRelease.complete(Unit)
        inFlightA.join()

        val pageB = ytmLib.likedTracks(offset = 0, limit = 10)
        assertEquals(
            listOf("ytmusic:track:vidB_0001", "ytmusic:track:vidB_0002"),
            pageB.items.map { it.uri },
        )
        assertFalse(pageB.items.any { it.uri.contains("vidA") })
    }
}
