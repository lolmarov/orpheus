package com.music.spotui.di

import android.net.Uri
import com.music.spotui.data.local.LocalTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The neighbours a horizontal swipe must show for the local queue: the real previous/next songs of
 * the playing order, never the last Spotify now-playing. Regression for the cover bug where the
 * swipe showed the current song's poster on both sides.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NeighbourTracksTest {

    private fun track(id: Long): LocalTrack = LocalTrack(
        id = id,
        uri = Uri.parse("file:///tmp/$id.mp3"),
        title = "T$id",
        artist = "A$id",
        album = "Al$id",
        durationMs = 1_000L,
        artUri = Uri.EMPTY,
    )

    private val queue = listOf(track(10), track(11), track(12), track(13))

    @Test
    fun middleSongGetsTheActualPreviousAndNextInOrder() {
        val (prev, next) = neighbourTracksAt(queue, 1, LocalRepeat.OFF)
        assertEquals(10L, prev?.id)
        assertEquals(12L, next?.id)
    }

    @Test
    fun endOfQueueWithoutRepeatHasNoNextOrNoPrevious() {
        val (_, nextAtEnd) = neighbourTracksAt(queue, queue.lastIndex, LocalRepeat.OFF)
        assertNull(nextAtEnd)
        val (prevAtStart, _) = neighbourTracksAt(queue, 0, LocalRepeat.OFF)
        assertNull(prevAtStart)
    }

    @Test
    fun repeatAllWrapsAroundTheQueue() {
        val (prevWrap, nextWrap) = neighbourTracksAt(queue, queue.lastIndex, LocalRepeat.ALL)
        assertEquals(12L, prevWrap?.id)
        assertEquals(10L, nextWrap?.id)
        val (prevAtStart, nextAtStart) = neighbourTracksAt(queue, 0, LocalRepeat.ALL)
        assertEquals(13L, prevAtStart?.id)
        assertEquals(11L, nextAtStart?.id)
    }

    @Test
    fun repeatOneOrOnceDoesNotWrapAround() {
        val (_, nextOne) = neighbourTracksAt(queue, queue.lastIndex, LocalRepeat.ONE)
        assertNull(nextOne)
        val (_, nextOnce) = neighbourTracksAt(queue, queue.lastIndex, LocalRepeat.ONCE)
        assertNull(nextOnce)
    }

    @Test
    fun aSingleSongQueueHasNoNeighbours() {
        val single = listOf(track(99))
        val (prev, next) = neighbourTracksAt(single, 0, LocalRepeat.ALL)
        assertNull(prev)
        assertNull(next)
    }

    @Test
    fun anIndexOutsideTheQueueHasNoNeighbours() {
        val (prev, next) = neighbourTracksAt(queue, 7, LocalRepeat.ALL)
        assertNull(prev)
        assertNull(next)
    }
}
