package com.music.spotui.data.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class OfflineCanvasStorageTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun canvasFileValidatesSpotifyIdsAndCleansOrphansOnLoad() {
        val dir = tmp.newFolder("offline-canvas")
        OfflineStore.load(dir)

        val valid = OfflineStore.canvasFile("1234567890abcdefghijkl")
        assertNotNull(valid)
        assertTrue(valid!!.name.endsWith(".mp4"))
        assertNull("YTM tracks never store Spotify Canvas", OfflineStore.canvasFile("ytm:dQw4w9WgXcQ"))
        assertNull("Path traversal must be rejected", OfflineStore.canvasFile("../escape"))

        // Write an orphan canvas file and reload with a valid empty index -> orphan must be swept.
        File(dir, "index.json").writeText("""{"tracks":[]}""")
        OfflineStore.canvasDir.mkdirs()
        val orphan = File(OfflineStore.canvasDir, "orphan123.mp4").apply { writeBytes(ByteArray(2048) { 1 }) }
        assertTrue(orphan.isFile)

        OfflineStore.load(dir)
        assertFalse("Orphan Canvas file must be cleaned when index is valid", orphan.exists())
        assertEquals(0L, OfflineStore.totalBytes())
    }
}
