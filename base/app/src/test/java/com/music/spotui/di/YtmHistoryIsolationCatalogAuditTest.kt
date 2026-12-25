package com.music.spotui.di

import android.app.Application
import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class YtmHistoryIsolationCatalogAuditTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private lateinit var app: Application
    private lateinit var historyDir: File

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
        historyDir = tempFolder.newFolder("listen_hist_ytm")
        ListenHistory.initForTest(historyDir)
        ListenHistory.clear()
        YtmSessionManager.resetHooksForTests()
        YtmSessionManager.signOutAction = {}
        SongPlayer.library.clear()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
        CookieManager.getInstance().removeAllCookies(null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        YtmSessionManager.resetHooksForTests()
        ListenHistory.clear()
        SongPlayer.library.clear()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
        CookieManager.getInstance().removeAllCookies(null)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun ytmListen(id: String, title: String, atMs: Long = 1_710_000_000_000L) = ListenHistory.Listen(
        atMs = atMs,
        key = "ytmusic:track:$id",
        title = title,
        artist = "YTM Artist",
        album = "YTM Album",
        cover = "",
        playedMs = 120_000L,
        source = ListenHistory.Source.YTM,
    )

    private fun spotifyListen(id: String, title: String, atMs: Long = 1_710_000_100_000L) = ListenHistory.Listen(
        atMs = atMs,
        key = "spotify:track:$id",
        title = title,
        artist = "Spotify Artist",
        album = "Spotify Album",
        cover = "",
        playedMs = 180_000L,
        source = ListenHistory.Source.SPOTIFY,
    )

    private fun localListen(id: String, title: String, atMs: Long = 1_710_000_200_000L) = ListenHistory.Listen(
        atMs = atMs,
        key = "local:$id",
        title = title,
        artist = "Local Artist",
        album = "Local Album",
        cover = "",
        playedMs = 90_000L,
        source = ListenHistory.Source.LOCAL,
    )

    private fun v2Event(id: String, key: String, title: String, catalog: ListeningCatalog) = ListeningEvent(
        eventId = id,
        profileId = ListenHistory.currentProfileId(),
        trackKey = key,
        title = title,
        artist = "Artist",
        catalog = catalog,
        delivery = if (catalog == ListeningCatalog.LOCAL) PlaybackDelivery.LOCAL_FILE else PlaybackDelivery.ONLINE,
        startedAtMs = 1_710_000_000_000L,
        endedAtMs = 1_710_000_120_000L,
        localDate = "2026-12-16",
        startHour = 12,
        durationMs = 180_000L,
        playedMs = 120_000L,
    )

    @Test
    fun ytmHistoryScopedUnderImmutableAccountKeySurvivesMutableUserNameRename() = runBlocking {
        var displayName = "Alice"
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountKeyProvider = { "UC_IMMUTABLE_ALICE" }
        YtmSessionManager.accountNameProvider = { displayName }

        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val expectedKey = YtmSessionManager.stableAccountKey("UC_IMMUTABLE_ALICE")
        assertEquals(expectedKey, YtmSessionManager.accountKey.value)
        assertEquals(expectedKey, ListenHistory.currentYtmAccountKey())
        assertNotEquals("Alice", ListenHistory.currentYtmAccountKey())
        assertEquals("Alice", YtmSessionManager.userName.value)

        ListenHistory.record(ytmListen("yt_alice_1", "Alice YTM Track"))
        ListenHistory.recordEvent(v2Event("ev_yt_alice", "ytmusic:track:yt_alice_1", "Alice YTM Track", ListeningCatalog.YTM))

        // User renames mutable display name on the same immutable YTM account.
        displayName = "Alice Renamed"
        val epochBefore = YtmSessionManager.sessionEpoch
        assertTrue(YtmSessionManager.refreshSession())
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Alice Renamed", YtmSessionManager.userName.value)
        assertEquals(expectedKey, YtmSessionManager.accountKey.value)
        assertEquals(expectedKey, ListenHistory.currentYtmAccountKey())
        assertEquals("Display-name rename must not bump YTM sessionEpoch", epochBefore, YtmSessionManager.sessionEpoch)
        assertTrue(ListenHistory.all().any { it.title == "Alice YTM Track" })
        assertTrue(ListenHistory.allEvents().any { it.eventId == "ev_yt_alice" })
    }

    @Test
    fun ytmSignOutClearsYtmHistoryAndStatsWithoutWipingSpotifyOrLocalHistory() {
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountKeyProvider = { "UC_ACC_A" }
        YtmSessionManager.accountNameProvider = { "@accA" }

        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        ListenHistory.record(ytmListen("yt_a1", "YTM Song A"))
        ListenHistory.record(spotifyListen("sp_1", "Spotify Song"))
        ListenHistory.record(localListen("loc_1", "Local Song"))
        ListenHistory.recordEvent(v2Event("ev_yt_a1", "ytmusic:track:yt_a1", "YTM Song A", ListeningCatalog.YTM))
        ListenHistory.recordEvent(v2Event("ev_sp_1", "spotify:track:sp_1", "Spotify Song", ListeningCatalog.SPOTIFY))

        assertEquals(5, ListenHistory.all().size)
        assertTrue(ListenHistory.recap(0L).bySource.containsKey(ListenHistory.Source.YTM))

        // Sign out of YTM only.
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertFalse(YtmSessionManager.signedIn.value)
        assertNull(YtmSessionManager.accountKey.value)
        assertNull(ListenHistory.currentYtmAccountKey())

        val remainingListens = ListenHistory.all()
        assertTrue("YTM listens must be cleared/parked on YTM signOut", remainingListens.none { it.source == ListenHistory.Source.YTM })
        assertEquals(setOf("Spotify Song", "Local Song"), remainingListens.map { it.title }.toSet())

        val remainingEvents = ListenHistory.allEvents()
        assertTrue(remainingEvents.none { it.catalog == ListeningCatalog.YTM })
        assertTrue(remainingEvents.any { it.eventId == "ev_sp_1" })

        val recap = ListenHistory.recap(0L)
        assertNull(recap.bySource[ListenHistory.Source.YTM])
        assertEquals(5L, recap.bySource[ListenHistory.Source.SPOTIFY])
        assertEquals(1L, recap.bySource[ListenHistory.Source.LOCAL])
    }

    @Test
    fun ytmAccountSwitchIsolatesAccountAAndAccountBWhileRestoringOnSwitchBack() {
        var currentId = "UC_ACC_A"
        var currentName = "@accA"
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountKeyProvider = { currentId }
        YtmSessionManager.accountNameProvider = { currentName }

        // Account A signs in and plays tracks.
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        ListenHistory.record(ytmListen("yt_a1", "YTM A Track"))
        ListenHistory.record(spotifyListen("sp_keep", "Spotify Keep"))

        // Switch to Account B.
        currentId = "UC_ACC_B"
        currentName = "@accB"
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val duringB = ListenHistory.all()
        assertTrue("Account B must not see Account A YTM history", duringB.none { it.title == "YTM A Track" })
        assertTrue("Spotify history must stay intact across YTM switch", duringB.any { it.title == "Spotify Keep" })

        ListenHistory.record(ytmListen("yt_b1", "YTM B Track"))
        assertTrue(ListenHistory.all().any { it.title == "YTM B Track" })

        // Switch back to Account A -> Account A's YTM history returns and B's is isolated away.
        currentId = "UC_ACC_A"
        currentName = "@accA"
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val backToA = ListenHistory.all()
        assertTrue(backToA.any { it.title == "YTM A Track" })
        assertFalse(backToA.any { it.title == "YTM B Track" })
        assertTrue(backToA.any { it.title == "Spotify Keep" })
    }

    @Test
    fun identicalDisplayNamesWithoutChannelIdCannotRestoreAnotherSessionsHistory() = runBlocking {
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "Common Name" }
        YtmSessionManager.onSignInFinished(true)
        assertTrue(YtmSessionManager.refreshSession())
        ListenHistory.record(ytmListen("A", "A Song"))
        ListenHistory.recordEvent(v2Event("A", "ytmusic:track:A", "A Song", ListeningCatalog.YTM))
        assertTrue(ListenHistory.all().any { it.title == "A Song" })
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        YtmSessionManager.onSignInFinished(true)
        assertTrue(YtmSessionManager.refreshSession())
        assertFalse(ListenHistory.all().any { it.title == "A Song" })
        assertFalse(ListenHistory.allEvents().any { it.eventId == "A" })
    }

    @Test
    fun renamedChannelRestoresHistoryAfterLogoutAndLateIdentityResolution() = runBlocking {
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@original" }
        YtmSessionManager.accountKeyProvider = { "UC_unchanged_channel" }
        YtmSessionManager.onSignInFinished(true)
        assertTrue(YtmSessionManager.refreshSession())
        ListenHistory.record(ytmListen("before", "Before"))
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        YtmSessionManager.accountNameProvider = { "@renamed" }
        YtmSessionManager.accountKeyProvider = { null }
        YtmSessionManager.onSignInFinished(true)
        assertTrue(YtmSessionManager.refreshSession())
        assertFalse(ListenHistory.all().any { it.title == "Before" })
        ListenHistory.record(ytmListen("after", "After"))
        YtmSessionManager.accountKeyProvider = { "UC_unchanged_channel" }
        assertTrue(YtmSessionManager.refreshSession())
        assertEquals(listOf("After", "Before").sorted(), ListenHistory.all().map { it.title }.sorted())
        assertEquals(YtmSessionManager.stableAccountKey("UC_unchanged_channel"), ListenHistory.currentYtmAccountKey())
    }

    private fun legacyNameKey(name: String): String {
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(name.toByteArray())
        return "ytm_" + hash.take(12).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun legacyDisplayNameEqualToAnotherChannelIdCannotClaimItsHistory() = runBlocking {
        val channel = "UC" + "X".repeat(22)
        val old = legacyNameKey(channel)
        ListenHistory.claimYtm(old)
        ListenHistory.record(ytmListen("old", "Different account"))
        ListenHistory.parkYtm(old)
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@new" }
        YtmSessionManager.accountKeyProvider = { channel }
        YtmSessionManager.onSignInFinished(true)
        assertTrue(YtmSessionManager.refreshSession())
        assertFalse(ListenHistory.all().any { it.title == "Different account" })
        assertTrue(File(historyDir, "listen-history/ytm-$old.jsonl").exists())
    }

    @Test
    fun upgradeKeepsActiveHistoryUntilTheChannelIsVerified() = runBlocking {
        val old = legacyNameKey("@active")
        ListenHistory.claimYtm(old)
        ListenHistory.record(ytmListen("existing", "Before update"))
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit()
            .putBoolean("signed_in", true).putString("user_name", "@active")
            .putString("account_key", old).commit()
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@active" }
        YtmSessionManager.accountKeyProvider = { null }
        YtmSessionManager.init(app)
        assertTrue(YtmSessionManager.refreshSession())
        assertNull(ListenHistory.currentYtmAccountKey())
        assertTrue(ListenHistory.all().any { it.title == "Before update" })
        val channel = "UC" + "A".repeat(22)
        YtmSessionManager.accountKeyProvider = { channel }
        assertTrue(YtmSessionManager.refreshSession())
        assertEquals(YtmSessionManager.stableAccountKey(channel), ListenHistory.currentYtmAccountKey())
        assertTrue(ListenHistory.all().any { it.title == "Before update" })
    }

    @Test
    fun legacyNameHashDoesNotUnlockParkedHistory() = runBlocking {
        val legacyKey = legacyNameKey("@shared")
        ListenHistory.claimYtm(legacyKey)
        ListenHistory.record(ytmListen("old", "Old account"))
        ListenHistory.parkYtm(legacyKey)
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit()
            .putBoolean("signed_in", true).putString("user_name", "@shared")
            .putString("account_key", legacyKey).commit()
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@shared" }
        YtmSessionManager.accountKeyProvider = { null }
        YtmSessionManager.init(app)
        assertTrue(YtmSessionManager.refreshSession())
        assertFalse(ListenHistory.all().any { it.title == "Old account" })
        assertTrue(File(historyDir, "listen-history/ytm-$legacyKey.jsonl").exists())
    }

    @Test
    fun extractsLegacyYtmEntriesFromSharedLedgerOnYtmClearWithoutTouchingSpotifyOrLocal() {
        val sharedFile = File(historyDir, "listen_history.jsonl")
        fun row(key: String, title: String, src: String) = JSONObject()
            .put("at", 1_710_000_000_000L)
            .put("key", key)
            .put("title", title)
            .put("artist", "Artist")
            .put("album", "Album")
            .put("cover", "")
            .put("ms", 120_000L)
            .put("src", src)
            .put("artists", JSONArray(listOf("Artist")))
            .toString()

        sharedFile.writeText(
            listOf(
                row("spotify:track:sp1", "Shared Spotify", "SPOTIFY"),
                row("ytmusic:track:yt1", "Legacy Shared YTM", "YTM"),
                row("local:loc1", "Shared Local", "LOCAL"),
            ).joinToString("\n") + "\n",
        )
        // Re-init so ListenHistory loads the pre-existing legacy shared file.
        ListenHistory.initForTest(historyDir)
        assertEquals(3, ListenHistory.all().size)

        ListenHistory.clearYtm()
        val after = ListenHistory.all()
        assertEquals(setOf("Shared Spotify", "Shared Local"), after.map { it.title }.toSet())
    }

    @Test
    fun audit2_delayedYtmFinalizationAcrossAccountSwitchNeverLandsInBOrDoubleRecordsOnReturn() = runBlocking {
        var currentId = "UC_ACC_A"
        var currentName = "@accA"
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountKeyProvider = { currentId }
        YtmSessionManager.accountNameProvider = { currentName }

        // Sign into YTM Account A.
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val keyA = YtmSessionManager.stableAccountKey("UC_ACC_A")
        assertEquals(keyA, ListenHistory.currentYtmAccountKey())

        // Simulate playback on Account A via ListeningSessionTracker (> 30s).
        val tracker = com.music.spotui.data.local.ListeningSessionTracker(
            minPlayedMs = 30_000L,
            onRecord = { ev -> ListenHistory.recordEvent(ev) },
        )
        var elapsed = 1_000L
        var wall = 1_710_000_000_000L
        tracker.onTick(
            profileId = ListenHistory.currentProfileId(),
            trackKey = "ytmusic:track:yt_delayed_a",
            title = "Delayed A Song",
            artist = "Artist A",
            artists = listOf("Artist A"),
            album = "Album A",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 180_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        elapsed += 45_000L
        wall += 45_000L
        tracker.onTick(
            profileId = ListenHistory.currentProfileId(),
            trackKey = "ytmusic:track:yt_delayed_a",
            title = "Delayed A Song",
            artist = "Artist A",
            artists = listOf("Artist A"),
            album = "Album A",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 180_000L,
            positionMs = 45_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        // Capture a stale/delayed event created under A before switching to B, AND flush A before switch.
        val lateEventsFromA = mutableListOf<ListeningEvent>()
        val staleTracker = com.music.spotui.data.local.ListeningSessionTracker(
            minPlayedMs = 30_000L,
            onRecord = { ev -> lateEventsFromA += ev },
        )
        staleTracker.onTick(
            profileId = ListenHistory.currentProfileId(),
            trackKey = "ytmusic:track:yt_late_a",
            title = "Late A Event",
            artist = "Artist A",
            artists = listOf("Artist A"),
            album = "Album A",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 180_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 1_000L,
            wallNowMs = 1_710_000_000_000L,
        )
        staleTracker.onTick(
            profileId = ListenHistory.currentProfileId(),
            trackKey = "ytmusic:track:yt_late_a",
            title = "Late A Event",
            artist = "Artist A",
            artists = listOf("Artist A"),
            album = "Album A",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 180_000L,
            positionMs = 40_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 41_000L,
            wallNowMs = 1_710_000_040_000L,
        )
        staleTracker.flush(41_000L, 1_710_000_040_000L)
        assertEquals(1, lateEventsFromA.size)
        assertEquals(keyA, lateEventsFromA[0].serviceOwnerKey)

        // Flush tracker into A before switching, then switch to Account B.
        tracker.flush(elapsed, wall)
        currentId = "UC_ACC_B"
        currentName = "@accB"
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val keyB = YtmSessionManager.stableAccountKey("UC_ACC_B")
        assertEquals(keyB, ListenHistory.currentYtmAccountKey())
        assertTrue(ListenHistory.allEvents().none { it.title == "Delayed A Song" })

        // Now deliver the late Account A event while B is active -> MUST be rejected!
        ListenHistory.recordEvent(lateEventsFromA[0])
        assertTrue(
            "Late Account A event must never land in Account B history",
            ListenHistory.allEvents().none { it.eventId == lateEventsFromA[0].eventId || it.title == "Late A Event" },
        )

        // Switch back to Account A -> Delayed A Song recorded exactly once, and repeating recordEvent does not duplicate.
        currentId = "UC_ACC_A"
        currentName = "@accA"
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        val backEvents = ListenHistory.allEvents().filter { it.title == "Delayed A Song" }
        assertEquals("Returning to Account A must keep single record without double-recording", 1, backEvents.size)
        ListenHistory.recordEvent(backEvents[0])
        assertEquals(1, ListenHistory.allEvents().count { it.title == "Delayed A Song" })
    }

    @Test
    fun singleCatalogAttributionPreventsCrossCatalogDuplicationOnMismatchedCatalogHint() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = com.music.spotui.data.local.ListeningSessionTracker(
            minPlayedMs = 30_000L,
            onRecord = { ev -> recorded += ev },
            ytmOwnerProvider = { "ytm_channel_test" },
        )
        // Spotify key passed with YTM catalog hint -> stays attributed solely to SPOTIFY.
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
            title = "Liked In Both",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Album",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.EXTENSION,
            durationMs = 200_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 1_000L,
            wallNowMs = 1_710_000_000_000L,
        )
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
            title = "Liked In Both",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Album",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.EXTENSION,
            durationMs = 200_000L,
            positionMs = 40_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 41_000L,
            wallNowMs = 1_710_000_040_000L,
        )
        tracker.flush(41_000L, 1_710_000_040_000L)
        assertEquals(1, recorded.size)
        assertEquals(ListeningCatalog.SPOTIFY, recorded[0].catalog)
        assertEquals("p1", recorded[0].serviceOwnerKey)
    }
}
