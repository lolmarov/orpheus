package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCoverWindowTest {
    @Test fun aLongVideoBufferCannotHideMissingAudio() {
        assertEquals(null, commonBufferedFraction(null, 0.9f))
        assertEquals(0.3f, commonBufferedFraction(0.3f, 0.9f))
        assertEquals(0.2f, commonBufferedFraction(0.8f, 0.2f))
        assertEquals(0.45f, commonBufferedFraction(1f, 0.45f))
    }

    @Test fun listAndGridSkipHeaderAndAlreadyVisibleRows() {
        // Four header rows, then nine items. The last grid row has one item.
        assertEquals(3..8, coverLookahead(9, false, 13, 6, 8))
        assertEquals(6..8, coverLookahead(9, true, 9, 6, 8))
        assertEquals(0..2, coverLookahead(9, true, 9, 1, 3))
        assertEquals(IntRange.EMPTY, coverLookahead(9, true, 9, 8, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(9, false, 0, -1, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(0, false, 2, 1, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(9, false, 13, 1, 0))
    }

    @Test fun shelfLookaheadSupportsBothDownAndUpDirections() {
        val rows = listOf(
            "r0" to listOf("https://img.example/0.jpg"),
            "r1" to listOf("https://img.example/1.jpg"),
            "r2" to listOf("https://img.example/2.jpg"),
            "r3" to listOf("https://img.example/3.jpg"),
        )
        assertEquals(
            listOf("https://img.example/2.jpg", "https://img.example/3.jpg"),
            shelfLookahead(rows, listOf("r1"), limit = 4, direction = ContextCoverWindow.Direction.DOWN),
        )
        assertEquals(
            listOf("https://img.example/0.jpg", "https://img.example/1.jpg"),
            shelfLookahead(rows, listOf("r2"), limit = 4, direction = ContextCoverWindow.Direction.UP),
        )
    }

    @Test fun canPreloadCoversReactsToBufferingToggleWithoutScrolling() {
        assertFalse(canPreloadCoversNow(dataSaverActive = false, isBuffering = true, isOnline = true))
        assertTrue(canPreloadCoversNow(dataSaverActive = false, isBuffering = false, isOnline = true))
        assertFalse(canPreloadCoversNow(dataSaverActive = true, isBuffering = false, isOnline = true))
        assertFalse(canPreloadCoversNow(dataSaverActive = false, isBuffering = false, isOnline = false))
    }
}
