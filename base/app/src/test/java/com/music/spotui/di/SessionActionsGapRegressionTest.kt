package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.os.Looper
import app.myspoti.host.android.AccountList
import app.myspoti.host.android.SavedAccount
import com.music.spotui.data.api.Api
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.repository.AccountRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SessionActionsGapRegressionTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
        SessionActions.hostDriverForTests = null
    }

    @After
    fun tearDown() {
        SessionActions.hostDriverForTests = null
        ListenHistory.clearAll()
    }

    @Test
    fun gapD3_sessionLostClearsSpotifyCachesEvenWhenYtmRemainsConnected() = runBlocking {
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("LoggedIn", true)
            .putString("CurrentAccountName", "Spotify User")
            .commit()

        AccountRepository.onYtmStateChanged(true, "YTM User")
        AccountRepository.onSpotifyConnected("Spotify User")

        Api.HomeCache.library = emptyList()
        Api.HomeCache.folders["spotify:folder:1"] = emptyList()
        Api.LikedCache.tracks = emptyList()

        assertTrue(AccountRepository.status.value.spotifyConnected)
        assertTrue(AccountRepository.status.value.ytmConnected)

        SessionActions.sessionLost()

        val afterStatus = AccountRepository.status.value
        assertFalse(afterStatus.spotifyConnected)
        assertTrue(afterStatus.ytmConnected)
        assertEquals("YTM User", afterStatus.ytmUser)

        assertNull(Api.HomeCache.library)
        assertTrue(Api.HomeCache.folders.isEmpty())
        assertNull(Api.LikedCache.tracks)

        val prefs = app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("LoggedIn", true))
        assertNull(prefs.getString("CurrentAccountName", null))
    }

    private fun seedSpotifyAndYtmHistory(dir: File) {
        ListenHistory.initForTest(dir)
        ListenHistory.clearAll()
        ListenHistory.claim("sp_key_A")
        ListenHistory.claimYtm("ytm_channel_A")
        ListenHistory.record(
            ListenHistory.Listen(1_710_000_000_000L, "spotify:track:sp1", "SP Track", "SP Artist", "SP Album", "", 120_000L, ListenHistory.Source.SPOTIFY),
        )
        ListenHistory.recordEvent(
            ListeningEvent(
                eventId = "ev-sp-1",
                profileId = "sp_key_A",
                trackKey = "spotify:track:sp1",
                title = "SP Track",
                artist = "SP Artist",
                catalog = ListeningCatalog.SPOTIFY,
                delivery = PlaybackDelivery.ONLINE,
                startedAtMs = 1_710_000_000_000L,
                endedAtMs = 1_710_000_120_000L,
                localDate = "2026-12-18",
                startHour = 10,
                durationMs = 180_000L,
                playedMs = 120_000L,
            ),
        )
        ListenHistory.record(
            ListenHistory.Listen(1_710_000_200_000L, "ytmusic:track:yt1", "YTM Track", "YTM Artist", "YTM Album", "", 120_000L, ListenHistory.Source.YTM),
        )
        ListenHistory.recordEvent(
            ListeningEvent(
                eventId = "ev-yt-1",
                profileId = "sp_key_A",
                trackKey = "ytmusic:track:yt1",
                title = "YTM Track",
                artist = "YTM Artist",
                catalog = ListeningCatalog.YTM,
                delivery = PlaybackDelivery.ONLINE,
                startedAtMs = 1_710_000_200_000L,
                endedAtMs = 1_710_000_320_000L,
                localDate = "2026-12-18",
                startHour = 10,
                durationMs = 180_000L,
                playedMs = 120_000L,
                serviceOwnerKey = "ytm_channel_A",
            ),
        )
    }

    @Test
    fun audit1_spotifyLogoutAndRemovalNeverDeleteYtmHistoryFilesOrOwnerMarker() {
        val dir = tempFolder.newFolder("audit1_hist")
        seedSpotifyAndYtmHistory(dir)

        val ytmV1 = File(dir, "ytm_listen_history.jsonl")
        val ytmV2 = File(dir, "ytm_listen_events_v2.jsonl")
        val ytmOwner = File(dir, "ytm_listen_history.owner")
        val spV1 = File(dir, "listen_history.jsonl")
        val spV2 = File(dir, "listen_events_v2.jsonl")
        val spOwner = File(dir, "listen_history.owner")

        assertTrue(ytmV1.isFile && ytmV2.isFile && ytmOwner.isFile)
        assertTrue(spV1.isFile && spV2.isFile && spOwner.isFile)

        val removedProfiles = mutableListOf<String>()
        var accountList = AccountList(
            active = "default",
            accounts = listOf(SavedAccount(profile = "default", key = "sp_key_A", name = "Spotify A", usedAt = 100L)),
        )
        SessionActions.hostDriverForTests = object : SessionActions.HostDriver {
            override val multiProfile: Boolean = true
            override val accounts: AccountList get() = accountList
            override fun logout() {}
            override fun switchProfile(profile: String) { accountList = accountList.copy(active = profile) }
            override fun addProfile() {}
            override fun removeProfile(profile: String) { removedProfiles += profile }
            override fun accountChanged() {}
        }

        // 1) Spotify logout clears Spotify v1/v2/owner, NEVER YTM v1/v2/owner.
        SessionActions.logout(app)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(spV1.exists())
        assertFalse(spV2.exists())
        assertFalse(spOwner.exists())
        assertTrue("YTM v1 history must survive Spotify sign-out", ytmV1.isFile)
        assertTrue("YTM v2 history must survive Spotify sign-out", ytmV2.isFile)
        assertTrue("YTM owner marker must survive Spotify sign-out", ytmOwner.isFile)
        assertEquals("ytm_channel_A", ListenHistory.currentYtmAccountKey())
        assertEquals(setOf("YTM Track"), ListenHistory.all().map { it.title }.toSet())
        assertEquals(listOf("ev-yt-1"), ListenHistory.allEvents(includeMigratedLegacy = false).map { it.eventId })

        // 2) Spotify account switch parks Spotify without deleting Spotify or YTM files.
        seedSpotifyAndYtmHistory(dir)
        accountList = AccountList(
            active = "default",
            accounts = listOf(
                SavedAccount(profile = "default", key = "sp_key_A", name = "Spotify A", usedAt = 200L),
                SavedAccount(profile = "p2", key = "sp_key_B", name = "Spotify B", usedAt = 100L),
            ),
        )
        SessionActions.switchAccount(app, "p2")
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(File(dir, "listen-history/sp_key_A.jsonl").isFile)
        assertTrue(File(dir, "listen-history/sp_key_A.v2.jsonl").isFile)
        assertTrue(ytmV1.isFile && ytmV2.isFile && ytmOwner.isFile)

        // 3) Removing inactive Spotify profile deletes only its parked Spotify files, keeping YTM intact.
        SessionActions.removeAccount(app, "default")
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(File(dir, "listen-history/sp_key_A.jsonl").exists())
        assertFalse(File(dir, "listen-history/sp_key_A.v2.jsonl").exists())
        assertTrue(ytmV1.isFile && ytmV2.isFile && ytmOwner.isFile)
        assertTrue("default" in removedProfiles)

        // 4) clearYtm() only clears YTM without wiping Spotify; clearAll() clears both.
        ListenHistory.claim("sp_key_B")
        ListenHistory.record(
            ListenHistory.Listen(1_710_000_400_000L, "spotify:track:sp2", "SP B", "Artist", "Album", "", 120_000L, ListenHistory.Source.SPOTIFY),
        )
        ListenHistory.clearYtm()
        assertFalse(ytmV1.exists() || ytmV2.exists() || ytmOwner.exists())
        assertEquals(listOf("SP B"), ListenHistory.all().map { it.title })

        ListenHistory.clearAll()
        assertTrue(ListenHistory.all().isEmpty())
    }
}
