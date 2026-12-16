package com.music.spotui.ui.screens

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.SongPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueUndoRegressionTest {

    private fun queueItem(uid: String): SongPlayer.QueueItem = SongPlayer.QueueItem(
        song = SongsModel(
            id = uid.hashCode(),
            title = "Track $uid",
            album = "Album",
            singer = "Artist",
            coverUri = "",
            url = "spotify:track:$uid",
        ),
        uri = "spotify:track:$uid",
        uid = uid,
        provider = "spotify",
    )

    @Test
    fun clearInvalidatesPendingUndoGenerationSoStaleRestoreIsRejected() {
        val item = queueItem("u1")
        val token = SongPlayer.QueueUndoToken.Spotify(item, wasQueued = true, sectionIndex = 0, beforeItem = null)
        val undo = QueueUndoLogic.newState(
            seq = 1L,
            generation = 0,
            token = token,
            item = item,
            wasQueued = true,
            sectionIndex = 0,
        )
        assertTrue(QueueUndoLogic.isCurrent(undo, currentGeneration = 0))

        // "Очистить" invalidates the current undo generation and drops the snackbar.
        val clearedGeneration = QueueUndoLogic.invalidate(0)
        assertFalse(QueueUndoLogic.isCurrent(undo, currentGeneration = clearedGeneration))

        val plan = QueueUndoLogic.restore(
            undo = undo,
            currentGeneration = clearedGeneration,
            queued = emptyList(),
            nextUp = emptyList(),
        )
        assertEquals(emptyList<SongPlayer.QueueItem>(), plan.queued)
        assertEquals(emptyList<SongPlayer.QueueItem>(), plan.nextUp)
        assertNull("Stale token must not be restored after clear", plan.tokenToRestore)
    }

    @Test
    fun currentUndoStillRestoresIntoOriginalSection() {
        val item = queueItem("u2")
        val token = SongPlayer.QueueUndoToken.Spotify(item, wasQueued = false, sectionIndex = 1, beforeItem = null)
        val undo = QueueUndoLogic.newState(
            seq = 2L,
            generation = 3,
            token = token,
            item = item,
            wasQueued = false,
            sectionIndex = 1,
        )

        val plan = QueueUndoLogic.restore(
            undo = undo,
            currentGeneration = 3,
            queued = emptyList(),
            nextUp = listOf(queueItem("n1")),
        )
        assertEquals(emptyList<SongPlayer.QueueItem>(), plan.queued)
        assertEquals(listOf("n1", "u2"), plan.nextUp.map { it.uid })
        assertEquals(token, plan.tokenToRestore)
    }
}
