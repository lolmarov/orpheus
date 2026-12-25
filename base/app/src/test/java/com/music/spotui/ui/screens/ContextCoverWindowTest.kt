package com.music.spotui.ui.screens

import com.music.spotui.ui.screens.ContextCoverWindow.Direction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContextCoverWindowTest {

    @Test
    fun `window warms ten rows below and three above going down`() {
        assertEquals(2..22, ContextCoverWindow.window(100, 5, 12, Direction.DOWN, metered = false))
    }

    @Test
    fun `window warms the other way round going up`() {
        assertEquals(0..15, ContextCoverWindow.window(100, 5, 12, Direction.UP, metered = false))
    }

    @Test
    fun `window never reaches past the ends of the list`() {
        assertEquals(0..9, ContextCoverWindow.window(10, 0, 4, Direction.DOWN, metered = false))
        assertEquals(2..9, ContextCoverWindow.window(10, 5, 9, Direction.DOWN, metered = false))
        assertEquals(0..9, ContextCoverWindow.window(10, 5, 9, Direction.UP, metered = false))
    }

    @Test
    fun `metered network warms two rows on the side the list goes`() {
        assertEquals(13..14, ContextCoverWindow.window(100, 5, 12, Direction.DOWN, metered = true))
        assertEquals(3..4, ContextCoverWindow.window(100, 5, 12, Direction.UP, metered = true))
    }

    @Test
    fun `metered window at the end of the list warms nothing new`() {
        assertEquals(IntRange.EMPTY, ContextCoverWindow.window(13, 10, 12, Direction.DOWN, metered = true))
        assertEquals(IntRange.EMPTY, ContextCoverWindow.window(10, 0, 1, Direction.UP, metered = true))
        assertEquals(IntRange.EMPTY, ContextCoverWindow.window(0, 0, 0, Direction.DOWN, metered = false))
    }

    @Test
    fun `visible rows are read by their keys, service rows are skipped`() {
        val keys = listOf("a", "b", "c", "d")
        val indexOf = keys.withIndex().associate { it.value to it.index }
        assertEquals(1..2, ContextCoverWindow.visibleIndices(indexOf, listOf("header", "b", "c", "banner")))
        assertNull(ContextCoverWindow.visibleIndices(indexOf, listOf("header", "banner")))
        assertNull(ContextCoverWindow.visibleIndices(indexOf, emptyList()))
    }

    @Test
    fun `direction follows the anchor row`() {
        assertEquals(Direction.DOWN, ContextCoverWindow.direction(3, 7))
        assertEquals(Direction.UP, ContextCoverWindow.direction(7, 3))
        assertNull(ContextCoverWindow.direction(7, 7))
        assertNull(ContextCoverWindow.direction(-1, -1))
        assertEquals(Direction.DOWN, ContextCoverWindow.direction(-1, 2))
    }

    @Test
    fun `covers keep each row url once and in order`() {
        val urls = listOf("https://i.scdn.co/a", "https://i.scdn.co/b", "https://i.scdn.co/a")
        assertEquals(
            listOf("https://i.scdn.co/a", "https://i.scdn.co/b"),
            ContextCoverWindow.covers(urls, 0..2) { it },
        )
    }

    @Test
    fun `covers skip rows outside the list and blank urls`() {
        val urls = listOf("", "https://i.scdn.co/b")
        assertEquals(listOf("https://i.scdn.co/b"), ContextCoverWindow.covers(urls, 0..5) { it })
        assertEquals(emptyList<String>(), ContextCoverWindow.covers(urls, IntRange.EMPTY) { it })
    }

    @Test
    fun `keyedCoverWindow respects scroll direction, metered cap, and ignores headers`() {
        val keys = (0 until 20).map { "k$it" }
        assertEquals(
            3..15,
            keyedCoverWindow(keys, listOf("header", "k5", "k6", "k7"), Direction.DOWN, metered = false),
        )
        assertEquals(
            0..9,
            keyedCoverWindow(keys, listOf("k5", "k6", "k7"), Direction.UP, metered = false),
        )
        assertEquals(
            8..9,
            keyedCoverWindow(keys, listOf("k5", "k6", "k7"), Direction.DOWN, metered = true),
        )
        assertEquals(
            3..4,
            keyedCoverWindow(keys, listOf("k5", "k6", "k7"), Direction.UP, metered = true),
        )
        assertEquals(
            IntRange.EMPTY,
            keyedCoverWindow(keys, listOf("header", "banner"), Direction.DOWN, metered = false),
        )
    }
}
