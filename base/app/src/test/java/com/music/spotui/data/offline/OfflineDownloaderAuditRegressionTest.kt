package com.music.spotui.data.offline

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.di.Graph
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import org.json.JSONArray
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
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class OfflineDownloaderAuditRegressionTest {
    private lateinit var app: Application
    private lateinit var root: File
    private lateinit var emptyRoot: File

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val graphApp = Graph::class.java.getDeclaredField("app")
        graphApp.isAccessible = true
        graphApp.set(Graph, app)
        setOnline(true)

        root = Files.createTempDirectory("offline-dl-audit").toFile()
        emptyRoot = Files.createTempDirectory("offline-dl-audit-empty").toFile()
        File(root, "audio").mkdirs()
        File(root, "covers").mkdirs()
        OfflineStore.load(root)

        OfflineDownloader.downloadForTests = null
        OfflineDownloader.beforeCommitForTests = null
        OfflineDownloader.stopAll()
        OfflineDownloader.clearQueueStateForTests()
        OfflineStore.status.clear()
        OfflineStore.missReasons.clear()
        OfflineDownloader.requests.clear()
        retryHistory().clear()
    }

    @After
    fun tearDown() {
        OfflineDownloader.downloadForTests = null
        OfflineDownloader.beforeCommitForTests = null
        OfflineDownloader.stopAll()
        OfflineDownloader.clearQueueStateForTests()
        OfflineStore.status.clear()
        OfflineStore.missReasons.clear()
        OfflineDownloader.requests.clear()
        retryHistory().clear()
        setOnline(true)
        OfflineStore.load(emptyRoot)
        root.deleteRecursively()
        emptyRoot.deleteRecursively()
    }

    private fun setOnline(online: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        if (cm.activeNetwork == null) {
            Shadows.shadowOf(cm).setActiveNetworkInfo(
                org.robolectric.shadows.ShadowNetworkInfo.newInstance(
                    android.net.NetworkInfo.DetailedState.CONNECTED,
                    ConnectivityManager.TYPE_WIFI, 0, true, true,
                ),
            )
        }
        val network = checkNotNull(cm.activeNetwork)
        val caps = ShadowNetworkCapabilities.newInstance()
        if (online) Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        Shadows.shadowOf(cm).setNetworkCapabilities(network, caps)
    }

    private fun awaitUntil(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun request(id: String, upgrade: Boolean = false) = OfflineDownloader.Request(
        trackId = id, title = "Song $id", artist = "Artist", album = "Album", albumId = "alb",
        durationMs = 180_000L, coverUrl = "", quality = "FLAC", flacUpgrade = upgrade,
    )

    private fun sampleTrack(trackId: String, file: String, formatLabel: String) = OfflineTrack(
        trackId = trackId, title = "Song $trackId", artist = "Artist", album = "Album", albumId = "alb",
        durationMs = 180_000L, coverUrl = "", file = file, cover = "", source = "Test", verified = true,
        bytes = 1024L, addedAt = 1_000L, formatLabel = formatLabel,
    )

    private fun trackFor(req: OfflineDownloader.Request, fileName: String): OfflineTrack {
        val out = File(OfflineStore.audioDir, fileName)
        out.writeText("new-audio")
        return OfflineTrack(
            trackId = req.trackId, title = req.title, artist = req.artist, album = req.album,
            albumId = req.albumId, durationMs = req.durationMs, coverUrl = req.coverUrl,
            file = fileName, cover = "", source = "Test", verified = true,
            bytes = out.length(), addedAt = System.currentTimeMillis(), formatLabel = "FLAC",
        )
    }

    private fun lockField(owner: Any, name: String): Any {
        val field = owner::class.java.getDeclaredField(name)
        field.isAccessible = true
        return field.get(owner)!!
    }

    @Suppress("UNCHECKED_CAST")
    private fun retryHistory(): MutableMap<String, OfflineDownloader.Request> =
        lockField(OfflineDownloader, "retryHistory") as ConcurrentHashMap<String, OfflineDownloader.Request>

    @Suppress("UNCHECKED_CAST")
    private fun seedNetworkFailure(id: String) {
        val recent = lockField(OfflineDownloader, "recentNetworkFailures") as
            MutableMap<String, Pair<Long, OfflineDownloader.Request>>
        val failed = request(id)
        recent[id] = System.nanoTime() / 1_000_000L to failed
        OfflineStore.status[id] = OfflineStatus.Failed
        OfflineDownloader.requests[id] = failed
    }

    @Test
    fun onlyUncancelledFailuresReturnWhenNetworkLossIsDetectedLate() {
        listOf("single", "batch", "keep").forEach(::seedNetworkFailure)
        OfflineDownloader.cancel("single")
        OfflineDownloader.cancelMany(listOf("batch"))
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        OfflineDownloader.pauseOnNetworkLoss()
        assertEquals(setOf("keep"), OfflineDownloader.pendingKeysForTests())
    }

    @Test
    fun switchingProfileDoesNotRequeueAnOldNetworkFailure() {
        seedNetworkFailure("account_a")
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            OfflineDownloader.forgetSession()
        }
        awaitUntil { job.isCompleted }
        assertFalse(job.isCancelled)
        OfflineDownloader.pauseOnNetworkLoss()
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())
    }

    @Test
    fun stopAllAlsoForgetsRecentlyFailedRequests() {
        seedNetworkFailure("stopped")
        OfflineDownloader.stopAll()
        OfflineDownloader.pauseOnNetworkLoss()
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())
    }

    @Test
    fun ytmFallbackPicksLowestBitrateForLossyAndHighestForHighQuality() {
        val bitrates = listOf(256, 48, 128)
        assertEquals(1, OfflineDownloader.pickYtmStreamIndex(bitrates, lossy = true))
        assertEquals(0, OfflineDownloader.pickYtmStreamIndex(bitrates, lossy = false))
        assertNull(OfflineDownloader.pickYtmStreamIndex(emptyList(), lossy = true))
        // Unknown zero-bitrate entries must not win over real ones.
        assertEquals(1, OfflineDownloader.pickYtmStreamIndex(listOf(0, 48), lossy = true))
        assertEquals(1, OfflineDownloader.pickYtmStreamIndex(listOf(0, 48), lossy = false))
        assertEquals(1, OfflineDownloader.pickYtmStreamIndex(listOf(0, 48, 256), lossy = true))
        assertEquals(2, OfflineDownloader.pickYtmStreamIndex(listOf(0, 48, 256), lossy = false))
    }

    @Test
    fun cancelledFinalizationDoesNotIndexTrackOrLeaveNewFile() {
        val id = "track_cancel_final"
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val out = File(OfflineStore.audioDir, "$id.flac")

        OfflineDownloader.downloadForTests = { req -> trackFor(req, "$id.flac") }
        OfflineDownloader.beforeCommitForTests = {
            entered.countDown()
            proceed.await(5, TimeUnit.SECONDS)
        }
        OfflineDownloader.seedPendingForTests(request(id))
        OfflineDownloader.resumeOnNetworkRestored()

        awaitUntil(timeoutMs = 5_000L) { entered.count == 0L }
        assertTrue("Finalization should have staged the new file", out.exists())

        OfflineDownloader.cancel(id)
        proceed.countDown()

        awaitUntil { !out.exists() && !OfflineStore.isDownloaded(id) }
        assertNull("Cancelled track must not enter OfflineStore.tracks", OfflineStore.tracks[id])
        assertFalse("Cancelled finalization must delete its new audio file", out.exists())
        assertNull("Cancelled track must not keep a status", OfflineStore.status[id])
        assertNull("Cancelled track must be removed from requests", OfflineDownloader.requests[id])
    }

    @Test
    fun cancelledUpgradeFinalizationPreservesPreviousDownload() {
        val id = "track_cancel_upgrade"
        val old = File(OfflineStore.audioDir, "$id.m4a").apply { writeText("old-aac") }
        OfflineStore.add(sampleTrack(id, "$id.m4a", "AAC"))
        val newFile = File(OfflineStore.audioDir, "$id-new.flac")
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)

        OfflineDownloader.downloadForTests = { req -> trackFor(req, "$id-new.flac") }
        OfflineDownloader.beforeCommitForTests = {
            entered.countDown()
            proceed.await(5, TimeUnit.SECONDS)
        }
        OfflineDownloader.seedPendingForTests(request(id, upgrade = true), flacUpgrade = true)
        OfflineDownloader.resumeOnNetworkRestored()

        awaitUntil(timeoutMs = 5_000L) { entered.count == 0L }
        assertTrue(newFile.exists())

        OfflineDownloader.cancel(id)
        proceed.countDown()

        awaitUntil { !newFile.exists() }
        assertEquals("Old downloaded copy must stay indexed", "$id.m4a", OfflineStore.tracks[id]?.file)
        assertTrue("Old audio file must stay on disk", old.exists())
        assertFalse("Aborted upgrade must remove its staged FLAC", newFile.exists())
        assertEquals(OfflineStatus.Done, OfflineStore.statusOf(id))
    }

    @Test
    fun stopAllPersistsEmptyQueueBeforeReturningEvenWhenWriteIsBlocked() {
        val lock = lockField(OfflineDownloader, "pendingWriteLock")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            synchronized(lock) {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }.apply { isDaemon = true; start() }
        assertTrue(held.await(5, TimeUnit.SECONDS))

        val req = request("queued_stop")
        OfflineDownloader.seedPendingForTests(req)
        OfflineStore.pendingFile.writeText(JSONArray().put(req.toJson()).toString())

        val stopped = CountDownLatch(1)
        val stopper = Thread {
            OfflineDownloader.stopAll()
            stopped.countDown()
        }.apply { isDaemon = true; start() }

        assertFalse(
            "stopAll must wait for the empty pending.json write before returning",
            stopped.await(250, TimeUnit.MILLISECONDS),
        )
        release.countDown()
        holder.join(3_000)
        stopper.join(3_000)
        assertTrue(stopped.await(1, TimeUnit.SECONDS))
        assertEquals(0, JSONArray(OfflineStore.pendingFile.readText()).length())
    }

    @Test
    fun cancelPersistsRemainingQueueSynchronously() {
        val lock = lockField(OfflineDownloader, "pendingWriteLock")
        val held = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder = Thread {
            synchronized(lock) {
                held.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }.apply { isDaemon = true; start() }
        assertTrue(held.await(5, TimeUnit.SECONDS))

        val a = request("cancel_a")
        val b = request("cancel_b")
        OfflineDownloader.seedPendingForTests(a)
        OfflineDownloader.seedPendingForTests(b)
        OfflineStore.pendingFile.writeText(JSONArray().put(a.toJson()).put(b.toJson()).toString())

        val done = CountDownLatch(1)
        val canceller = Thread {
            OfflineDownloader.cancel("cancel_a")
            done.countDown()
        }.apply { isDaemon = true; start() }

        assertFalse(
            "cancel must write the updated queue before returning",
            done.await(250, TimeUnit.MILLISECONDS),
        )
        release.countDown()
        holder.join(3_000)
        canceller.join(3_000)
        assertTrue(done.await(1, TimeUnit.SECONDS))
        val ids = JSONArray(OfflineStore.pendingFile.readText()).let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("id") }.toSet()
        }
        assertEquals(setOf("cancel_b"), ids)
    }

    @Test
    fun resumePendingRestoresSavedQueueAndCancelPersistsAcrossRestart() {
        OfflineDownloader.pauseManually()
        OfflineStore.pendingFile.writeText(JSONArray().put(request("queued").toJson()).toString())
        OfflineDownloader.resumePending()
        awaitUntil { "queued" in OfflineDownloader.pendingKeysForTests() }
        OfflineDownloader.cancel("queued")
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())
        assertEquals(0, JSONArray(OfflineStore.pendingFile.readText()).length())
    }

    @Test
    fun retryAfterRestartRebuildsUpgradeFromPersistedTrackMetadata() {
        val id = "retry_persisted_upgrade"
        val old = File(OfflineStore.audioDir, "$id.m4a").apply { writeText("old-aac") }
        OfflineStore.add(sampleTrack(id, "$id.m4a", "AAC"))
        OfflineDownloader.requests.clear()
        retryHistory().clear()

        val started = CountDownLatch(1)
        OfflineDownloader.downloadForTests = {
            started.countDown()
            awaitCancellation()
        }

        val accepted = OfflineDownloader.retry(id)
        assertTrue("retry should rebuild a request from the downloaded track", accepted)
        awaitUntil(timeoutMs = 5_000L) { started.count == 0L }
        assertTrue(OfflineDownloader.pendingKeysForTests().contains(id))
        assertTrue(old.exists())
    }

    @Test
    fun retryWithoutAnyRequestIsHandledVisiblyInsteadOfSilentNoOp() {
        OfflineDownloader.requests.clear()
        retryHistory().clear()
        val accepted = OfflineDownloader.retry("missing_retry_request_id")
        assertFalse("retry without metadata must report that nothing was scheduled", accepted)
    }
}
