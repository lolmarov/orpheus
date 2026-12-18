package com.music.spotui.data.offline

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PodcastDownloaderAuditRegressionTest {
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

        root = Files.createTempDirectory("podcast-dl-audit").toFile()
        emptyRoot = Files.createTempDirectory("podcast-dl-audit-empty").toFile()
        File(root, "audio").mkdirs()
        File(root, "covers").mkdirs()
        OfflineStore.load(root)

        PodcastDownloader.downloadForTests = null
        PodcastDownloader.stopAll()
        awaitIdle()
        OfflineStore.status.clear()
        PodcastDownloader.requests.clear()
    }

    @After
    fun tearDown() {
        PodcastDownloader.beforeApplyRestoreForTests = null
        PodcastDownloader.beforeWritePendingForTests = null
        PodcastDownloader.downloadForTests = null
        PodcastDownloader.stopAll()
        awaitIdle()
        OfflineStore.status.clear()
        PodcastDownloader.requests.clear()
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

    @Suppress("UNCHECKED_CAST")
    private fun runningJobs(): Map<String, kotlinx.coroutines.Job> {
        val field = PodcastDownloader::class.java.getDeclaredField("running")
        field.isAccessible = true
        return field.get(PodcastDownloader) as Map<String, kotlinx.coroutines.Job>
    }

    private fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (predicate()) return
            Thread.sleep(10)
        }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    private fun awaitIdle() {
        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && runningJobs().isEmpty() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    private fun episodeSong(id: String, title: String = "Episode $id") = SongsModel(
        id = id.hashCode() and 0x7fffffff,
        title = title,
        album = "Test Show",
        singer = "Test Host",
        coverUri = "",
        url = id,
        durationMs = 1_800_000,
        playable = true,
    )

    private fun createDownloadedEpisode(req: PodcastDownloader.Request): OfflineTrack {
        val fileName = "${PodcastDownloader.safeName(req.trackId)}.mp3"
        val out = File(OfflineStore.audioDir, fileName)
        out.writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x04, 0x00, 0x00))
        return OfflineTrack(
            trackId = req.trackId, title = req.title, artist = req.artist, album = req.album,
            albumId = "", durationMs = req.durationMs, coverUrl = req.coverUrl, file = fileName,
            cover = "", source = "podcast", verified = false, bytes = out.length(),
            addedAt = System.currentTimeMillis(), kind = OfflineTrack.KIND_PODCAST,
        )
    }

    @Test
    fun cancelledEpisodeFinalizationDoesNotIndexOrLeaveFile() {
        val id = "episode:ep_cancel_final"
        val file = File(OfflineStore.audioDir, "${PodcastDownloader.safeName(id)}.mp3")
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)

        PodcastDownloader.downloadForTests = { req ->
            entered.countDown()
            proceed.await(5, TimeUnit.SECONDS)
            createDownloadedEpisode(req)
        }
        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { entered.count == 0L }

        PodcastDownloader.cancel(id)
        proceed.countDown()

        awaitUntil { !file.exists() && !OfflineStore.isDownloaded(id) }
        assertFalse("Cancelled episode must not be indexed", OfflineStore.isDownloaded(id))
        assertFalse("Cancelled episode must not leave its audio file", file.exists())
        assertNull("Cancelled episode must clear status", OfflineStore.status[id])
        assertNull("Cancelled episode must clear requests", PodcastDownloader.requests[id])
    }

    @Test
    fun pauseKeepsActiveJobTrackedAndNetworkRestoreRunsEachEpisodeOnce() {
        val first = "episode:ep_net_first"
        val second = "episode:ep_net_second"
        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val firstAttempts = AtomicInteger(0)
        val secondAttempts = AtomicInteger(0)

        PodcastDownloader.downloadForTests = { req ->
            if (req.trackId == first) {
                if (firstAttempts.incrementAndGet() == 1) {
                    entered.countDown()
                    proceed.await(5, TimeUnit.SECONDS)
                    throw CancellationException("cancelled while waiting for network")
                }
            } else if (req.trackId == second) {
                secondAttempts.incrementAndGet()
            }
            createDownloadedEpisode(req)
        }

        PodcastDownloader.enqueue(episodeSong(first))
        PodcastDownloader.enqueue(episodeSong(second))
        awaitUntil { entered.count == 0L }

        setOnline(false)
        PodcastDownloader.pauseOnNetworkLoss()
        assertTrue(
            "pauseOnNetworkLoss must keep tracking the still-running job until it finishes",
            runningJobs().containsKey(first),
        )

        setOnline(true)
        PodcastDownloader.resumeOnNetworkRestored()
        PodcastDownloader.resumeOnNetworkRestored()
        proceed.countDown()

        awaitUntil { OfflineStore.isDownloaded(first) && OfflineStore.isDownloaded(second) && runningJobs().isEmpty() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("First episode should run once after the cancelled attempt", 2, firstAttempts.get())
        assertEquals("Second episode must run exactly once across repeated restores", 1, secondAttempts.get())
        assertTrue(OfflineStore.isDownloaded(first))
        assertTrue(OfflineStore.isDownloaded(second))
    }

    @Test
    fun retryAfterRestartRebuildsPersistedFailedEpisode() {
        val id = "episode:ep_retry_after_restart"
        val attempts = AtomicInteger(0)
        PodcastDownloader.downloadForTests = { req ->
            if (attempts.incrementAndGet() == 1) throw IOException("temporary failure")
            createDownloadedEpisode(req)
        }

        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, attempts.get())
        assertEquals(OfflineStatus.Failed, OfflineStore.status[id])
        assertNotNull(PodcastDownloader.requests[id])

        // Simulate an app restart: in-memory request state is gone, only persisted metadata remains.
        PodcastDownloader.requests.clear()
        OfflineStore.status.clear()

        val accepted = PodcastDownloader.retry(id)
        assertTrue("retry must rebuild the request from persisted failure metadata", accepted)
        awaitUntil { OfflineStore.isDownloaded(id) && runningJobs().isEmpty() }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, attempts.get())
        assertTrue(OfflineStore.isDownloaded(id))
        assertEquals(OfflineStatus.Done, OfflineStore.statusOf(id))
        assertNull(PodcastDownloader.requests[id])
    }

    @Test
    fun retryWithoutAnyRequestIsHandledVisiblyInsteadOfSilentNoOp() {
        PodcastDownloader.requests.clear()
        val accepted = PodcastDownloader.retry("episode:missing_retry_request")
        assertFalse("retry without metadata must report that nothing was scheduled", accepted)
    }

    @Test
    fun audit12_resumePendingCancelledOnStopAndAccountSwitchBeforeApplying() {
        val epA = "episode:ep_restore_a"
        File(root, "owner").writeText("owner_A")
        val reqA = PodcastDownloader.Request(epA, "Episode A", "Host A", "Show A", "", 120_000L)
        OfflineStore.podcastPendingFile.writeText(org.json.JSONArray().put(reqA.toJson()).toString())

        val readEntered = CountDownLatch(1)
        val allowApply = CountDownLatch(1)
        PodcastDownloader.beforeApplyRestoreForTests = {
            readEntered.countDown()
            allowApply.await(5, TimeUnit.SECONDS)
        }

        // Start restore for Account A; pause between IO read and memory/disk apply.
        PodcastDownloader.resumePending()
        assertTrue(readEntered.await(5, TimeUnit.SECONDS))

        // Switch to Account B and stopAll before restore finishes applying.
        PodcastDownloader.stopAll()
        val rootB = Files.createTempDirectory("podcast-dl-audit-b").toFile()
        try {
            File(rootB, "audio").mkdirs()
            File(rootB, "covers").mkdirs()
            File(rootB, "owner").writeText("owner_B")
            OfflineStore.load(rootB)

            allowApply.countDown()
            Thread.sleep(150)
            Shadows.shadowOf(Looper.getMainLooper()).idle()

            assertFalse("Stale A restore must not repopulate B's pending queue", OfflineStore.podcastPendingFile.exists())
            assertNull("Stale A restore must not populate requests", PodcastDownloader.requests[epA])
            assertNull("Stale A restore must not populate status", OfflineStore.status[epA])
            assertEquals(0, PodcastDownloader.activeSummary().remaining)
        } finally {
            PodcastDownloader.beforeApplyRestoreForTests = null
            OfflineStore.load(root)
            rootB.deleteRecursively()
        }
    }

    @Test
    fun audit13_stalePendingSnapshotCannotOverwriteEmptyQueueAfterCancel() {
        val ep = "episode:ep_stale_snap"
        val enteredWrite = CountDownLatch(1)
        val releaseStaleWrite = CountDownLatch(1)
        val firstSnapshotHeld = java.util.concurrent.atomic.AtomicBoolean(false)

        PodcastDownloader.downloadForTests = { req ->
            // Hold worker so enqueue stays pending while snapshot write is delayed
            Thread.sleep(300)
            createDownloadedEpisode(req)
        }
        PodcastDownloader.beforeWritePendingForTests = { _, items ->
            if (items.isNotEmpty() && firstSnapshotHeld.compareAndSet(false, true)) {
                enteredWrite.countDown()
                releaseStaleWrite.await(5, TimeUnit.SECONDS)
            }
        }

        PodcastDownloader.enqueue(episodeSong(ep))
        assertTrue(enteredWrite.await(5, TimeUnit.SECONDS))

        // Cancel / stopAll writes empty queue [] at a higher revision while rev 1 is still paused.
        PodcastDownloader.stopAll()
        assertEquals("[]", OfflineStore.podcastPendingFile.readText().trim())

        // Release stale rev 1 write; monotonic revision check must discard it so [] remains on disk!
        releaseStaleWrite.countDown()
        Thread.sleep(150)
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals("Stale snapshot must not overwrite empty queue", "[]", OfflineStore.podcastPendingFile.readText().trim())

        // Simulate restart: 0 episodes restored.
        PodcastDownloader.beforeWritePendingForTests = null
        PodcastDownloader.requests.clear()
        OfflineStore.status.clear()
        PodcastDownloader.resumePending()
        Thread.sleep(150)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, PodcastDownloader.activeSummary().remaining)
        assertNull(PodcastDownloader.requests[ep])
    }
}
