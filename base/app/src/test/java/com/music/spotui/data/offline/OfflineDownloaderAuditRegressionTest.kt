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

    @Test
    fun musicRetryJsonPersistsAndRestoresNotAnsweringAndExplicitErrorReasons() {
        val cases = listOf(
            Triple("r_timeout", FlacMissReason.TIMEOUT, DownloadErrorReason.TIMEOUT),
            Triple("r_unavail", FlacMissReason.NO_OFFER, DownloadErrorReason.UNAVAILABLE),
            Triple("r_mismatch", FlacMissReason.FILE_REJECTED, DownloadErrorReason.MISMATCH),
            Triple("r_write", FlacMissReason.UNKNOWN, DownloadErrorReason.WRITE_FAILED),
        )
        cases.forEach { (id, missReason, errorReason) ->
            OfflineDownloader.persistRetryForTests(
                request = request(id),
                status = if (errorReason == DownloadErrorReason.UNAVAILABLE) OfflineStatus.Unavailable else OfflineStatus.Failed,
                reason = missReason,
                notAnswering = if (id == "r_timeout") listOf("Qobuz", "Lossless") else emptyList(),
                errorReason = errorReason,
            )
        }

        // Simulate app restart: clear in-memory maps, then resumePending()
        OfflineDownloader.requests.clear()
        OfflineStore.status.clear()
        OfflineStore.notAnswering.clear()
        OfflineStore.missReasons.clear()
        OfflineStore.errorReasons.clear()

        OfflineDownloader.resumePending()

        awaitUntil { OfflineDownloader.requests.size == 4 }
        assertEquals("Qobuz, Lossless", OfflineStore.notAnswering["r_timeout"])
        assertEquals(DownloadErrorReason.TIMEOUT, OfflineStore.errorReasons["r_timeout"])
        assertEquals(DownloadErrorReason.UNAVAILABLE, OfflineStore.errorReasons["r_unavail"])
        assertEquals(DownloadErrorReason.MISMATCH, OfflineStore.errorReasons["r_mismatch"])
        assertEquals(DownloadErrorReason.WRITE_FAILED, OfflineStore.errorReasons["r_write"])
        assertEquals(OfflineStatus.Failed, OfflineStore.status["r_timeout"])
        assertEquals(OfflineStatus.Unavailable, OfflineStore.status["r_unavail"])
    }

    @Test
    fun removeAllVerifiedClearsMusicAndPodcastsRejectsLateCommitAndPreservesOtherProfiles() {
        // Seed existing music track, podcast track, active music commit in-flight, active podcast pending, and another profile
        val existingMusic = sampleTrack("done_m1", "done_m1.flac", "FLAC")
        File(OfflineStore.audioDir, "done_m1.flac").writeText("music-bytes")
        OfflineStore.add(existingMusic)

        val existingPodcast = OfflineTrack(
            trackId = "episode:ep_done",
            title = "Pod Done",
            artist = "Show",
            album = "Show",
            albumId = "",
            durationMs = 600_000L,
            coverUrl = "",
            file = "episode_ep_done.mp3",
            cover = "",
            source = "podcast",
            verified = false,
            bytes = 4096L,
            addedAt = 2_000L,
            kind = OfflineTrack.KIND_PODCAST,
        )
        File(OfflineStore.audioDir, "episode_ep_done.mp3").writeText("pod-bytes")
        OfflineStore.add(existingPodcast)

        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:pl_clear",
                type = "playlist",
                name = "Clear Me",
                trackIds = setOf("done_m1"),
                syncedAt = 1L,
            ),
        )

        // Seed a sibling parked profile directory that MUST NOT be touched
        val otherProfileDir = File(app.filesDir, "offline-accounts/other_profile_hash/audio")
        otherProfileDir.mkdirs()
        val otherProfileFile = File(otherProfileDir, "keep_other.flac").apply { writeText("other-account") }

        // Seed an active podcast download in PodcastDownloader
        val podEntered = CountDownLatch(1)
        val podProceed = CountDownLatch(1)
        PodcastDownloader.downloadForTests = { req ->
            podEntered.countDown()
            podProceed.await(5, TimeUnit.SECONDS)
            existingPodcast.copy(trackId = req.trackId, file = "late_pod.mp3")
        }
        PodcastDownloader.enqueue(
            com.music.spotui.data.entity.SongsModel(
                id = 999,
                title = "Pod In Flight",
                album = "Show",
                singer = "Host",
                coverUri = "",
                url = "episode:ep_flight",
                spotifyTrackId = "",
                playable = true,
            ),
        )
        awaitUntil(timeoutMs = 5_000L) { podEntered.count == 0L }

        // Seed an in-flight music download paused right before commit
        val musicEntered = CountDownLatch(1)
        val musicProceed = CountDownLatch(1)
        val lateFile = File(OfflineStore.audioDir, "late_m2.flac")
        OfflineDownloader.downloadForTests = { req -> trackFor(req, "late_m2.flac") }
        OfflineDownloader.beforeCommitForTests = {
            musicEntered.countDown()
            musicProceed.await(5, TimeUnit.SECONDS)
        }
        OfflineDownloader.seedPendingForTests(request("late_m2"))
        OfflineDownloader.resumeOnNetworkRestored()
        awaitUntil(timeoutMs = 5_000L) { musicEntered.count == 0L }

        // Run removeAllVerified on a background coroutine and let in-flight jobs finish
        var outcome: OfflineDownloader.RemoveAllOutcome? = null
        val removeJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            outcome = OfflineDownloader.removeAllVerified()
        }
        podProceed.countDown()
        musicProceed.countDown()
        awaitUntil(timeoutMs = 5_000L) { removeJob.isCompleted }

        val res = outcome!!
        assertTrue("removeAllVerified should succeed cleanly", res.success)
        assertTrue(res.collectionsCleared)
        assertTrue(res.musicQueueEmpty)
        assertTrue(res.podcastQueueEmpty)
        assertTrue(OfflineStore.tracks.isEmpty())
        assertTrue(OfflineCollections.collections.isEmpty())
        assertTrue(PodcastDownloader.requests.isEmpty())
        assertTrue(OfflineDownloader.requests.isEmpty())
        assertTrue(retryHistory().isEmpty())
        assertFalse("Late music commit must not survive removeAllVerified", lateFile.exists())
        assertTrue("Other profile's downloads must NEVER be deleted", otherProfileFile.isFile)
        assertEquals("other-account", otherProfileFile.readText())
        PodcastDownloader.downloadForTests = null
    }

    @Test
    fun removeAllVerifiedReportsFailureWhenDiskDeleteFails() {
        val stuck = sampleTrack("stuck_1", "stuck_1.flac", "FLAC")
        File(OfflineStore.audioDir, "stuck_1.flac").writeText("locked")
        OfflineStore.add(stuck)

        var outcome: OfflineDownloader.RemoveAllOutcome? = null
        val removeJob = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            outcome = OfflineDownloader.removeAllVerified(deleteFileHook = { f ->
                if (f.name == "stuck_1.flac") false else f.delete()
            })
        }
        awaitUntil(timeoutMs = 5_000L) { removeJob.isCompleted }
        val res = outcome!!
        assertFalse("removeAllVerified must report failure when file delete fails", res.success)
        assertTrue(res.storeResult.failedFiles > 0)
        assertTrue(File(OfflineStore.audioDir, "stuck_1.flac").exists())
    }
}
