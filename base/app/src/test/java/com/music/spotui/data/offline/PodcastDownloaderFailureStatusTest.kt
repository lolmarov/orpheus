package com.music.spotui.data.offline

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.Job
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PodcastDownloaderFailureStatusTest {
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

        root = Files.createTempDirectory("podcast-dl-701").toFile()
        emptyRoot = Files.createTempDirectory("podcast-dl-701-empty").toFile()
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
        if (online) {
            Shadows.shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        Shadows.shadowOf(cm).setNetworkCapabilities(network, caps)
    }

    @Suppress("UNCHECKED_CAST")
    private fun runningJobs(): Map<String, Job> {
        val field = PodcastDownloader::class.java.getDeclaredField("running")
        field.isAccessible = true
        return field.get(PodcastDownloader) as Map<String, Job>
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
            trackId = req.trackId,
            title = req.title,
            artist = req.artist,
            album = req.album,
            albumId = "",
            durationMs = req.durationMs,
            coverUrl = req.coverUrl,
            file = fileName,
            cover = "",
            source = "podcast",
            verified = false,
            bytes = out.length(),
            addedAt = System.currentTimeMillis(),
            kind = OfflineTrack.KIND_PODCAST,
        )
    }

    @Test
    fun networkFailurePublishesFailedStatusAndRetrySucceedsAfterRecovery() {
        val id = "episode:ep_701_network_retry"
        assertTrue("Test setup requires online state", OfflineStore.isOnline(app))

        val attempts = AtomicInteger(0)
        PodcastDownloader.downloadForTests = { req ->
            if (attempts.incrementAndGet() == 1) {
                throw IOException("simulated transient publisher error")
            }
            createDownloadedEpisode(req)
        }

        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(1, attempts.get())
        assertEquals(
            "Failed podcast episode must publish OfflineStatus.Failed instead of staying Queued/Downloading",
            OfflineStatus.Failed,
            OfflineStore.status[id],
        )
        assertEquals(OfflineStatus.Failed, OfflineStore.statusOf(id))
        assertNotNull("Failed request must remain in requests for retry()", PodcastDownloader.requests[id])
        assertFalse(OfflineStore.isDownloaded(id))

        PodcastDownloader.retry(id)
        assertEquals("retry() must re-enqueue the failed episode", 1, PodcastDownloader.activeSummary().remaining)
        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, attempts.get())
        assertTrue("Retried episode should complete after recovery", OfflineStore.isDownloaded(id))
        assertEquals(OfflineStatus.Done, OfflineStore.statusOf(id))
        assertNull("Completed episode must clear transient status", OfflineStore.status[id])
        assertNull("Completed episode must clear requests entry", PodcastDownloader.requests[id])
    }

    @Test
    fun unavailableEpisodePublishesUnavailableStatusAndPreservesRequestForRetry() {
        val id = "episode:ep_701_unavailable"
        assertTrue(OfflineStore.isOnline(app))

        PodcastDownloader.downloadForTests = {
            throw PodcastDownloader.Unavailable(R.string.podcast_download_protected, "passthrough NONE")
        }

        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(
            "Refused podcast episode must publish OfflineStatus.Unavailable instead of staying Queued/Downloading",
            OfflineStatus.Unavailable,
            OfflineStore.status[id],
        )
        assertEquals(OfflineStatus.Unavailable, OfflineStore.statusOf(id))
        assertNotNull("Unavailable request must remain in requests for retry()", PodcastDownloader.requests[id])
        assertFalse(OfflineStore.isDownloaded(id))
    }

    @Test
    fun cancelDuringDownloadDoesNotPublishFailedOrStaleActiveStatus() {
        val id = "episode:ep_701_cancel"
        assertTrue(OfflineStore.isOnline(app))

        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        PodcastDownloader.downloadForTests = {
            entered.countDown()
            proceed.await(5, TimeUnit.SECONDS)
            throw IOException("late failure after cancel")
        }

        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { entered.count == 0L }
        assertEquals(OfflineStatus.Downloading(-1f), OfflineStore.status[id])

        val activeJob = runningJobs()[id]
        assertNotNull(activeJob)
        PodcastDownloader.cancel(id)
        proceed.countDown()

        awaitUntil { activeJob!!.isCompleted && PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertNull("Cancelled episode must not be overwritten with Failed or Downloading", OfflineStore.status[id])
        assertNull("Cancelled episode must be removed from requests", PodcastDownloader.requests[id])
    }

    @Test
    fun offlineFailurePausesInQueuedStateAndResumesAfterNetworkRecovery() {
        val id = "episode:ep_701_offline_pause"
        assertTrue(OfflineStore.isOnline(app))

        val entered = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val attempts = AtomicInteger(0)
        PodcastDownloader.downloadForTests = { req ->
            if (attempts.incrementAndGet() == 1) {
                entered.countDown()
                proceed.await(5, TimeUnit.SECONDS)
                throw IOException("connection dropped")
            }
            createDownloadedEpisode(req)
        }

        PodcastDownloader.enqueue(episodeSong(id))
        awaitUntil { entered.count == 0L }

        val firstJob = runningJobs()[id]
        assertNotNull(firstJob)
        setOnline(false)
        assertFalse(OfflineStore.isOnline(app))
        proceed.countDown()

        awaitUntil { firstJob!!.isCompleted && !runningJobs().containsKey(id) && OfflineStore.status[id] == OfflineStatus.Queued }
        assertEquals(1, PodcastDownloader.activeSummary().remaining)
        assertEquals(OfflineStatus.Queued, OfflineStore.status[id])

        setOnline(true)
        assertTrue(OfflineStore.isOnline(app))
        PodcastDownloader.resumeOnNetworkRestored()

        awaitUntil { PodcastDownloader.activeSummary().remaining == 0 && !runningJobs().containsKey(id) }
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertEquals(2, attempts.get())
        assertTrue(OfflineStore.isDownloaded(id))
        assertEquals(OfflineStatus.Done, OfflineStore.statusOf(id))
        assertNull(OfflineStore.status[id])
        assertNull(PodcastDownloader.requests[id])
    }
}
