package com.music.spotui.data.offline

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
}
