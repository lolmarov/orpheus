package com.music.spotui.data.offline

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * "Приостановить" in Downloads is a pause, not a stop: the queue stays (on disk too), the FLAC
 * upgrade flags stay, and only "Продолжить" (or the real StopAll) ends it.
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class ManualPauseTest {
    private lateinit var root: File
    private lateinit var emptyRoot: File

    private fun request(id: String, upgrade: Boolean = false) = OfflineDownloader.Request(
        trackId = id, title = "Song $id", artist = "Artist", album = "Album", albumId = "alb",
        durationMs = 180_000L, coverUrl = "", quality = "FLAC", flacUpgrade = upgrade,
    )

    private fun sampleTrack(trackId: String, file: String, formatLabel: String) = OfflineTrack(
        trackId = trackId, title = "Song $trackId", artist = "Artist", album = "Album", albumId = "alb",
        durationMs = 180_000L, coverUrl = "", file = file, cover = "", source = "Test", verified = true,
        bytes = 1024L, addedAt = 1_000L, formatLabel = formatLabel,
    )

    private fun queuedIdsOnDisk(): Set<String> = runCatching {
        val a = JSONArray(OfflineStore.pendingFile.readText())
        (0 until a.length()).map { a.getJSONObject(it).getString("id") }.toSet()
    }.getOrDefault(emptySet())

    private fun pauseWithTwoQueuedTracks() {
        // One plain download and one FLAC upgrade of an already downloaded (compressed) song.
        File(OfflineStore.audioDir, "upgrade.m4a").writeText("aac")
        OfflineStore.add(sampleTrack("upgrade", "upgrade.m4a", "AAC"))
        OfflineDownloader.seedPendingForTests(request("keep"))
        OfflineDownloader.seedPendingForTests(request("upgrade", upgrade = true), flacUpgrade = true)
        // The queue as the app leaves it on disk when it stops.
        val saved = JSONArray()
        listOf(request("keep"), request("upgrade", upgrade = true)).forEach { saved.put(it.toJson()) }
        OfflineStore.pendingFile.writeText(saved.toString())
    }

    @Before fun setUp() {
        root = Files.createTempDirectory("manual-pause").toFile()
        emptyRoot = Files.createTempDirectory("manual-pause-empty").toFile()
        File(root, "audio").mkdirs()
        File(root, "covers").mkdirs()
        OfflineStore.load(root)
        OfflineDownloader.clearQueueStateForTests()
    }

    @After fun tearDown() {
        OfflineDownloader.stopAll()
        OfflineDownloader.clearQueueStateForTests()
        OfflineStore.load(emptyRoot)
        root.deleteRecursively()
        emptyRoot.deleteRecursively()
    }

    @Test fun manualPauseKeepsQueueAndFlacUpgradeFlagsOnDisk() {
        pauseWithTwoQueuedTracks()

        OfflineDownloader.pauseManually()

        assertTrue("The screen must offer \"Продолжить\"", OfflineDownloader.isPaused)
        assertEquals(setOf("keep", "upgrade"), OfflineDownloader.pendingKeysForTests())
        assertTrue("A FLAC upgrade target stays queued for its upgrade", OfflineDownloader.needsDownload("upgrade"))
        // The queue file is what resumes after a restart: a pause never empties it.
        Thread.sleep(200)
        assertEquals(setOf("keep", "upgrade"), queuedIdsOnDisk())
    }

    @Test fun manualResumeClearsThePause() {
        pauseWithTwoQueuedTracks()
        OfflineDownloader.pauseManually()

        OfflineDownloader.resumeManually()

        assertFalse(OfflineDownloader.isPaused)
    }

    @Test fun networkRestoredNeverUndoesTheManualPause() {
        pauseWithTwoQueuedTracks()
        OfflineDownloader.pauseManually()

        // Connectivity coming back (or the data saver switching off) must not resume the user's pause.
        OfflineDownloader.resumeOnNetworkRestored()
        Thread.sleep(200)

        assertTrue(OfflineDownloader.isPaused)
        assertEquals(setOf("keep", "upgrade"), OfflineDownloader.pendingKeysForTests())
        assertTrue(OfflineDownloader.needsDownload("upgrade"))
    }

    @Test fun realStopAllStillCancelsTheQueueAndClearsThePause() {
        pauseWithTwoQueuedTracks()
        OfflineDownloader.pauseManually()

        OfflineDownloader.stopAll()

        assertFalse("StopAll is not a pause: it must clear it", OfflineDownloader.isPaused)
        assertTrue(OfflineDownloader.pendingKeysForTests().isEmpty())
        Thread.sleep(200)
        assertTrue("StopAll still empties the queue on disk", queuedIdsOnDisk().isEmpty())
    }
}
