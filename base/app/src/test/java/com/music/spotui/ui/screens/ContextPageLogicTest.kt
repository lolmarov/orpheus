package com.music.spotui.ui.screens

import com.music.spotui.data.entity.SongsModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextPageLogicTest {

    @Test
    fun `runRefreshableLoad always resets refreshing on YTM branch success and error`() = runBlocking {
        var refreshing = true
        ContextPageLogic.runRefreshableLoad(
            isYtm = true,
            onYtm = { /* simulates early return after YTM page load */ },
            onSpotify = { throw AssertionError("Spotify path must not run for YTM") },
            onFinish = { refreshing = false },
        )
        assertFalse(refreshing)

        refreshing = true
        runCatching {
            ContextPageLogic.runRefreshableLoad(
                isYtm = true,
                onYtm = { throw IllegalStateException("YTM network error") },
                onSpotify = { },
                onFinish = { refreshing = false },
            )
        }
        assertFalse(refreshing)
    }

    @Test
    fun `single job slot cancels previous collector when reloaded`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val slot = SingleJobSlot()
        val jobs = mutableListOf<Job>()
        val gate = CompletableDeferred<Unit>()

        repeat(3) {
            slot.replace {
                scope.launch { gate.await() }.also { jobs += it }
            }
        }

        assertTrue(jobs[0].isCancelled)
        assertTrue(jobs[1].isCancelled)
        assertTrue(jobs[2].isActive)
        assertEquals(1, jobs.count { it.isActive })

        slot.cancel()
        assertTrue(jobs[2].isCancelled)
        scope.cancel()
    }

    @Test
    fun `filterUniqueRecommendations removes blank ids, seen tracks, and duplicates`() {
        val blank1 = SongsModel(id = 1, title = "Ep 1", album = "", singer = "", coverUri = "", url = "ep:1", spotifyTrackId = "")
        val blank2 = SongsModel(id = 2, title = "Ep 2", album = "", singer = "", coverUri = "", url = "ep:2", spotifyTrackId = "  ")
        val inList = SongsModel(id = 3, title = "In List", album = "", singer = "", coverUri = "", url = "t:in", spotifyTrackId = "id_in")
        val seen = SongsModel(id = 4, title = "Seen", album = "", singer = "", coverUri = "", url = "t:seen", spotifyTrackId = "id_seen")
        val recA1 = SongsModel(id = 5, title = "Rec A", album = "", singer = "", coverUri = "", url = "t:a1", spotifyTrackId = "id_a")
        val recA2 = SongsModel(id = 6, title = "Rec A dup", album = "", singer = "", coverUri = "", url = "t:a2", spotifyTrackId = "id_a")
        val recB = SongsModel(id = 7, title = "Rec B", album = "", singer = "", coverUri = "", url = "t:b", spotifyTrackId = "id_b")

        val filtered = ContextPageLogic.filterUniqueRecommendations(
            candidates = listOf(blank1, blank2, inList, seen, recA1, recA2, recB),
            inListIds = setOf("id_in"),
            seenIds = setOf("id_seen"),
        )

        assertEquals(listOf("id_a", "id_b"), filtered.map { it.spotifyTrackId })
    }
}
