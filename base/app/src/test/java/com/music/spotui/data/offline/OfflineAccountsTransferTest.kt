package com.music.spotui.data.offline

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CompletableFuture

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OfflineAccountsTransferTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
        OfflineAccounts.resetForTests()
        ProfileCache.clearSession()
        File(app.filesDir, "offline").deleteRecursively()
        File(app.filesDir, "offline-accounts").deleteRecursively()
        File(app.filesDir, "offline-blocked").deleteRecursively()
    }

    @After
    fun tearDown() {
        OfflineAccounts.resetForTests()
        ProfileCache.clearSession()
        File(app.filesDir, "offline").deleteRecursively()
        File(app.filesDir, "offline-accounts").deleteRecursively()
        File(app.filesDir, "offline-blocked").deleteRecursively()
    }

    private fun seedAccountADownloads(): File {
        val live = File(app.filesDir, "offline")
        File(live, "audio").mkdirs()
        File(live, "covers").mkdirs()
        OfflineStore.load(live)
        File(OfflineStore.audioDir, "track_a.flac").writeText("audio-a")
        OfflineStore.add(
            OfflineTrack(
                trackId = "track_a",
                title = "Account A Song",
                artist = "Artist A",
                album = "Album A",
                albumId = "albA",
                durationMs = 180_000L,
                coverUrl = "",
                file = "track_a.flac",
                cover = "",
                source = "Test",
                verified = true,
                bytes = 1234L,
                addedAt = 100L,
            ),
        )
        OfflineCollections.init(app)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:A",
                type = "playlist",
                name = "A Playlist",
                trackIds = setOf("track_a"),
                syncedAt = 1L,
            ),
        )
        File(live, "owner").writeText(OfflineAccounts.keyOf("userA"))
        return live
    }

    private fun <T> runWithMainPumped(block: suspend () -> T): T {
        val future = CompletableFuture<T>()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                future.complete(block())
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        while (!future.isDone) {
            looper.idle()
            Thread.sleep(10)
        }
        return future.get()
    }

    @Test
    fun renameFailureNotClearedKeepsFolderAIntactAndBlocksReadsWritesUntilRetrySucceeds() {
        val live = seedAccountADownloads()
        val keyA = OfflineAccounts.keyOf("userA")
        val keyB = OfflineAccounts.keyOf("userB")

        // Pre-seed a parked folder for userB.
        val parkedB = File(app.filesDir, "offline-accounts/$keyB")
        File(parkedB, "audio").mkdirs()
        File(parkedB, "covers").mkdirs()
        File(parkedB, "audio/track_b.flac").writeText("audio-b")
        val trackBJson = org.json.JSONArray().put(
            OfflineTrack(
                trackId = "track_b",
                title = "Account B Song",
                artist = "Artist B",
                album = "Album B",
                albumId = "albB",
                durationMs = 190_000L,
                coverUrl = "",
                file = "track_b.flac",
                cover = "",
                source = "Test",
                verified = true,
                bytes = 2000L,
                addedAt = 200L,
            ).toJson(),
        ).toString()
        File(parkedB, "index.json").writeText(trackBJson)
        File(parkedB, "owner").writeText(keyB)

        // Simulate rename failure when moving A aside (NOT_CLEARED).
        var allowRename = false
        OfflineAccounts.renameDirForTests = { from, to ->
            if (!allowRename) false else from.renameTo(to)
        }

        val result = runWithMainPumped { OfflineAccounts.claim(app, "userB") }

        assertEquals(OfflineAccounts.ClaimResult.NOT_CLEARED, result)
        assertTrue("OfflineAccounts must block reads/writes after NOT_CLEARED", OfflineAccounts.isBlocked)
        assertNull(OfflineAccounts.confirmedOwnerKey)
        assertTrue(OfflineAccounts.needsConfirmationOrRetry("userB"))

        // Folder A must remain completely intact on disk with A's owner stamp.
        assertEquals(keyA, File(live, "owner").readText().trim())
        assertTrue(File(live, "audio/track_a.flac").isFile)

        // Account B must NEVER see A's tracks or collections in memory, and OfflineStore must not point to live/.
        assertFalse(OfflineStore.isDownloaded("track_a"))
        assertTrue(OfflineStore.tracks.isEmpty())
        assertTrue(OfflineCollections.collections.isEmpty())
        assertFalse(OfflineStore.audioDir.parentFile == live)

        // Now rename succeeds and retry runs -> A is parked, B is restored and confirmed.
        allowRename = true
        val retryResult = runWithMainPumped { OfflineAccounts.claim(app, "userB") }

        assertEquals(OfflineAccounts.ClaimResult.READY, retryResult)
        assertFalse(OfflineAccounts.isBlocked)
        assertEquals(keyB, OfflineAccounts.confirmedOwnerKey)
        assertFalse(OfflineAccounts.needsConfirmationOrRetry("userB"))
        assertTrue(File(app.filesDir, "offline-accounts/$keyA/audio/track_a.flac").isFile)
        assertTrue(OfflineStore.isDownloaded("track_b"))
        assertFalse(OfflineStore.isDownloaded("track_a"))
    }

    @Test
    fun renameFailureNotBroughtBackNeverTreatsTransferFailureAsEmptyProfileB() {
        val live = File(app.filesDir, "offline")
        val keyB = OfflineAccounts.keyOf("userB")
        val parkedB = File(app.filesDir, "offline-accounts/$keyB")
        File(parkedB, "audio").mkdirs()
        File(parkedB, "covers").mkdirs()
        File(parkedB, "audio/track_b.flac").writeText("audio-b")
        File(parkedB, "index.json").writeText(
            org.json.JSONArray().put(
                OfflineTrack(
                    trackId = "track_b",
                    title = "Account B Song",
                    artist = "Artist B",
                    album = "Album B",
                    albumId = "albB",
                    durationMs = 190_000L,
                    coverUrl = "",
                    file = "track_b.flac",
                    cover = "",
                    source = "Test",
                    verified = true,
                    bytes = 2000L,
                    addedAt = 200L,
                ).toJson(),
            ).toString(),
        )
        File(parkedB, "owner").writeText(keyB)

        // Clear succeeds (no live folder), bringing parkedB back fails.
        var failBringBack = true
        OfflineAccounts.renameDirForTests = { from, to ->
            if (failBringBack && from == parkedB) false else from.renameTo(to)
        }

        val failed = runWithMainPumped { OfflineAccounts.claim(app, "userB") }

        assertEquals(OfflineAccounts.ClaimResult.NOT_BROUGHT_BACK, failed)
        assertTrue(OfflineAccounts.isBlocked)
        assertNull(OfflineAccounts.confirmedOwnerKey)
        assertFalse("live/ must not be stamped as empty B on NOT_BROUGHT_BACK", File(live, "owner").exists())
        assertTrue(parkedB.isDirectory)

        // Retry succeeds -> B's parked folder is brought back properly.
        failBringBack = false
        val ok = runWithMainPumped { OfflineAccounts.claim(app, "userB") }

        assertEquals(OfflineAccounts.ClaimResult.READY, ok)
        assertFalse(OfflineAccounts.isBlocked)
        assertEquals(keyB, OfflineAccounts.confirmedOwnerKey)
        assertTrue(OfflineStore.isDownloaded("track_b"))
    }
}
