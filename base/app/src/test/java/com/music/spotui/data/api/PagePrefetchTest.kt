package com.music.spotui.data.api

import com.music.spotui.data.entity.LibraryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PagePrefetchTest {

    @Test
    fun emptyScheduleDoesNotSpendTheThrottle() {
        val previous = PagePrefetch.prefetchRunner
        try {
            var scheduled = emptyList<String>()
            PagePrefetch.prefetchRunner = { scheduled = it }
            PagePrefetch.lastRun = 0L

            PagePrefetch.schedule(emptyList())
            assertEquals(0L, PagePrefetch.lastRun)
            assertTrue(scheduled.isEmpty())

            PagePrefetch.schedule(listOf(LibraryEntry(
                spotifyId = "pl1",
                name = "Playlist",
                subtitle = "",
                coverUri = "",
                isPlaylist = true,
                uri = "spotify:playlist:pl1",
            )))
            assertTrue("a non-empty library after an empty one must schedule prefetch", PagePrefetch.lastRun > 0L)
            assertEquals(listOf("pl1"), scheduled)
        } finally {
            PagePrefetch.prefetchRunner = previous
            PagePrefetch.lastRun = 0L
        }
    }
}
