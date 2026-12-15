package com.music.spotui.data.offline

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineReplacementTest {
    @Test fun rejectedUpgradePreservesExistingCopyEvenWhenDestinationMatches() {
        val dir = Files.createTempDirectory("offline-replacement").toFile()
        try {
            val old = File(dir, "track.m4a").apply { writeText("old") }
            val staged = File(dir, "track.part").apply { writeText("replacement") }
            assertFalse(OfflineDownloader.installDownloadedFile(staged, old, old, accepted = false))
            assertEquals("old", old.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun failedMovePreservesPreviousCopy() {
        val dir = Files.createTempDirectory("offline-replacement").toFile()
        try {
            val old = File(dir, "track.m4a").apply { writeText("old") }
            val missing = File(dir, "missing.part")
            assertFalse(OfflineDownloader.installDownloadedFile(missing, File(dir, "track.flac"), old, accepted = true))
            assertEquals("old", old.readText())
        } finally { dir.deleteRecursively() }
    }

    @Test fun successfulReplacementKeepsOldCopyUntilIndexCommit() {
        val dir = Files.createTempDirectory("offline-replacement").toFile()
        try {
            val old = File(dir, "track.m4a").apply { writeText("old") }
            val staged = File(dir, "track.part").apply { writeText("new") }
            val destination = File(dir, "track.flac")
            assertTrue(OfflineDownloader.installDownloadedFile(staged, destination, old, accepted = true))
            assertEquals("old", old.readText())
            assertEquals("new", destination.readText())
        } finally { dir.deleteRecursively() }
    }

    private fun sampleTrack(trackId: String, file: String, formatLabel: String) = OfflineTrack(
        trackId = trackId,
        title = "Song $trackId",
        artist = "Artist",
        album = "Album",
        albumId = "alb",
        durationMs = 180_000L,
        coverUrl = "",
        file = file,
        cover = "",
        source = "Test",
        verified = true,
        bytes = 1024L,
        addedAt = 1_000L,
        formatLabel = formatLabel,
    )

    @Test fun storeAddDeletesPreviousFileAfterSuccessfulIndexCommit() {
        val root = Files.createTempDirectory("offline-store-upgrade").toFile()
        val emptyRoot = Files.createTempDirectory("offline-store-empty").toFile()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)

            val oldFile = File(OfflineStore.audioDir, "t1.m4a").apply { writeText("aac-bytes") }
            val newFile = File(OfflineStore.audioDir, "t1.flac").apply { writeText("flac-bytes") }

            OfflineStore.add(sampleTrack("t1", "t1.m4a", "AAC"))
            assertTrue(oldFile.exists())

            OfflineStore.add(sampleTrack("t1", "t1.flac", "FLAC"))
            assertFalse("Replaced compressed file must be deleted after index commit", oldFile.exists())
            assertTrue("New FLAC file must remain on disk", newFile.exists())
            assertEquals("t1.flac", OfflineStore.tracks["t1"]?.file)
        } finally {
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }

    @Test fun storeAddKeepsSameFileAndPreservesPreviousFileWhenIndexWriteFails() {
        val root = Files.createTempDirectory("offline-store-upgrade-fail").toFile()
        val emptyRoot = Files.createTempDirectory("offline-store-empty-fail").toFile()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)

            val oldFile = File(OfflineStore.audioDir, "t2.m4a").apply { writeText("aac-bytes") }
            OfflineStore.add(sampleTrack("t2", "t2.m4a", "AAC"))

            // Re-adding with identical file name must NOT delete the file.
            OfflineStore.add(sampleTrack("t2", "t2.m4a", "AAC"))
            assertTrue("Re-adding same filename must preserve file", oldFile.exists())

            // Simulate writeIndex() failure by making index.json.tmp a directory so FileOutputStream fails.
            val tmpBlocker = File(root, "index.json.tmp")
            tmpBlocker.delete()
            tmpBlocker.mkdirs()

            val newFile = File(OfflineStore.audioDir, "t2.flac").apply { writeText("flac-bytes") }
            OfflineStore.add(sampleTrack("t2", "t2.flac", "FLAC"))
            assertTrue("Old file must stay intact when index write fails", oldFile.exists())
            assertTrue(newFile.exists())
        } finally {
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }

    @Test fun failedFlacUpgradePreservesExistingCompressedCopyState() {
        val root = Files.createTempDirectory("offline-upgrade-status").toFile()
        val emptyRoot = Files.createTempDirectory("offline-upgrade-status-empty").toFile()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)

            val compressedFile = File(OfflineStore.audioDir, "t3.m4a").apply { writeText("aac-bytes") }
            OfflineStore.add(sampleTrack("t3", "t3.m4a", "AAC"))
            OfflineStore.status["t3"] = OfflineStatus.Downloading(0.5f)

            val preservedOnUnavailable = OfflineDownloader.applyFailedOutcomeOnMain(
                trackId = "t3",
                outcome = OfflineStatus.Unavailable,
                missReason = FlacMissReason.NO_OFFER,
                isUpgradeAttempt = true,
            )
            assertTrue(preservedOnUnavailable)
            assertNull("Upgrade failure must not leave Unavailable or Downloading status", OfflineStore.status["t3"])
            assertEquals(OfflineStatus.Done, OfflineStore.statusOf("t3"))
            assertEquals("t3.m4a", OfflineStore.tracks["t3"]?.file)
            assertTrue(compressedFile.exists())
            assertEquals(FlacMissReason.NO_OFFER, OfflineStore.missReasons["t3"])

            // Even without isUpgradeAttempt flag, an already-downloaded track must never be overwritten with Failed.
            OfflineStore.status["t3"] = OfflineStatus.Queued
            val preservedOnFailed = OfflineDownloader.applyFailedOutcomeOnMain(
                trackId = "t3",
                outcome = OfflineStatus.Failed,
                by = listOf("Tidal"),
                missReason = FlacMissReason.TIMEOUT,
                isUpgradeAttempt = false,
            )
            assertTrue(preservedOnFailed)
            assertNull(OfflineStore.status["t3"])
            assertNull(OfflineStore.notAnswering["t3"])
            assertEquals(OfflineStatus.Done, OfflineStore.statusOf("t3"))

            // Brand-new (non-downloaded) track still records Unavailable / Failed normally.
            val preservedNew = OfflineDownloader.applyFailedOutcomeOnMain(
                trackId = "t_brand_new",
                outcome = OfflineStatus.Unavailable,
                missReason = FlacMissReason.NO_OFFER,
                isUpgradeAttempt = false,
            )
            assertFalse(preservedNew)
            assertEquals(OfflineStatus.Unavailable, OfflineStore.status["t_brand_new"])

            // Simplified canMarkAsUpgradedFlac depends strictly on savedIsFlac.
            assertTrue(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = true, strictMode = false))
            assertTrue(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = true, strictMode = true))
            assertFalse(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = false, strictMode = false))
            assertFalse(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = false, strictMode = true))
        } finally {
            OfflineStore.status.clear()
            OfflineStore.notAnswering.clear()
            OfflineStore.missReasons.clear()
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }

    @Test fun storeAddAcquiresFolderLockBeforeMutatingFiles() {
        val root = Files.createTempDirectory("offline-store-folderlock").toFile()
        val emptyRoot = Files.createTempDirectory("offline-store-folderlock-empty").toFile()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)
            File(OfflineStore.audioDir, "t_lock.flac").writeText("flac")

            val enteredMoving = java.util.concurrent.CountDownLatch(1)
            val releaseMoving = java.util.concurrent.CountDownLatch(1)
            val addFinished = java.util.concurrent.CountDownLatch(1)

            val mover = Thread {
                OfflineStore.moving {
                    enteredMoving.countDown()
                    releaseMoving.await(3, java.util.concurrent.TimeUnit.SECONDS)
                }
            }
            val adder = Thread {
                enteredMoving.await(3, java.util.concurrent.TimeUnit.SECONDS)
                OfflineStore.add(sampleTrack("t_lock", "t_lock.flac", "FLAC"))
                addFinished.countDown()
            }
            mover.start()
            adder.start()
            assertTrue(enteredMoving.await(3, java.util.concurrent.TimeUnit.SECONDS))
            // While folderLock is held by moving(), add() must NOT finish!
            val finishedWhileMoving = addFinished.await(150, java.util.concurrent.TimeUnit.MILLISECONDS)
            releaseMoving.countDown()
            mover.join(3_000)
            adder.join(3_000)
            assertFalse("OfflineStore.add() must block on folderLock while moving() holds it", finishedWhileMoving)
            assertTrue("OfflineStore.add() must finish after folderLock is released", addFinished.await(2, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }

    @Test fun storeAddNotifiesLocalPlayerReplacementAndSwapsOnlyNonCurrentQueuedItems() {
        val root = Files.createTempDirectory("offline-store-replace-notify").toFile()
        val emptyRoot = Files.createTempDirectory("offline-store-replace-notify-empty").toFile()
        val notifications = mutableListOf<Pair<String, String>>()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)
            OfflineStore.onReplacedForTests = { oldFile, replacement ->
                notifications += oldFile.name to replacement.file
            }

            File(OfflineStore.audioDir, "up1.m4a").writeText("aac")
            File(OfflineStore.audioDir, "up1.flac").writeText("flac")
            OfflineStore.add(sampleTrack("up1", "up1.m4a", "AAC"))
            assertTrue(notifications.isEmpty())

            OfflineStore.add(sampleTrack("up1", "up1.flac", "FLAC"))
            assertEquals(listOf("up1.m4a" to "up1.flac"), notifications)

            // LocalPlayer swap selection updates upcoming/other queue items without disrupting currentIndex
            val swapIndices = com.music.spotui.di.indicesToSwapForReplacement(
                uris = listOf("file:///audio/up1.m4a", "file:///audio/other.flac", "file:///audio/up1.m4a"),
                currentIndex = 0,
                oldUri = "file:///audio/up1.m4a",
            )
            assertEquals(listOf(2), swapIndices)
        } finally {
            OfflineStore.onReplacedForTests = null
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }

    @Test fun flacUpgradeNeedsDownloadSurvivesNetworkLossAndPrunesSatisfiedNonUpgrades() {
        val root = Files.createTempDirectory("offline-flac-pending").toFile()
        val emptyRoot = Files.createTempDirectory("offline-flac-pending-empty").toFile()
        try {
            File(root, "audio").mkdirs()
            File(root, "covers").mkdirs()
            OfflineStore.load(root)
            OfflineDownloader.clearQueueStateForTests()

            // t_upgrade is downloaded as AAC, queued for FLAC upgrade
            File(OfflineStore.audioDir, "t_upgrade.m4a").writeText("aac")
            OfflineStore.add(sampleTrack("t_upgrade", "t_upgrade.m4a", "AAC"))

            // t_done is already downloaded as AAC (NOT an upgrade) -> should be pruned!
            File(OfflineStore.audioDir, "t_done.m4a").writeText("aac")
            OfflineStore.add(sampleTrack("t_done", "t_done.m4a", "AAC"))

            // t_already_flac is already FLAC even if marked upgrade -> should be pruned!
            File(OfflineStore.audioDir, "t_already_flac.flac").writeText("flac")
            OfflineStore.add(sampleTrack("t_already_flac", "t_already_flac.flac", "FLAC"))

            val reqUpgrade = OfflineDownloader.Request("t_upgrade", "Up", "A", "Alb", "a1", 180_000L, "", "FLAC", flacUpgrade = true)
            val reqDone = OfflineDownloader.Request("t_done", "Done", "A", "Alb", "a1", 180_000L, "", "HIGH", flacUpgrade = false)
            val reqAlreadyFlac = OfflineDownloader.Request("t_already_flac", "Flac", "A", "Alb", "a1", 180_000L, "", "FLAC", flacUpgrade = true)

            OfflineDownloader.seedPendingForTests(reqUpgrade, flacUpgrade = true)
            OfflineDownloader.seedPendingForTests(reqDone, flacUpgrade = false)
            OfflineDownloader.seedPendingForTests(reqAlreadyFlac, flacUpgrade = true)

            assertTrue("Non-FLAC track in flacUpgradeTargets must need download", OfflineDownloader.needsDownload("t_upgrade"))
            assertFalse("Already downloaded non-upgrade track must not need download", OfflineDownloader.needsDownload("t_done"))
            assertFalse("Already FLAC track must not need upgrade download", OfflineDownloader.needsDownload("t_already_flac"))

            // pauseOnNetworkLoss must prune satisfied entries while keeping active FLAC upgrade
            OfflineDownloader.pauseOnNetworkLoss()
            assertEquals(setOf("t_upgrade"), OfflineDownloader.pendingKeysForTests())
        } finally {
            OfflineDownloader.clearQueueStateForTests()
            OfflineStore.load(emptyRoot)
            root.deleteRecursively()
            emptyRoot.deleteRecursively()
        }
    }
}
