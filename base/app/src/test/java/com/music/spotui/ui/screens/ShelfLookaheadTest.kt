package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class ShelfLookaheadTest {
    @Test fun skipsHeadersAndLoadedRowsAndCapsWork() {
        val rows = listOf("a" to listOf("https://1"), "h" to emptyList(),
            "b" to listOf("https://2", "https://2"), "c" to listOf("spotify:image:3"))
        assertEquals(listOf("https://1"), shelfLookahead(rows, emptyList(), 8))
        assertEquals(listOf("https://2", "https://i.scdn.co/image/3"), shelfLookahead(rows, listOf("a", "h"), 8))
        assertEquals(listOf("https://2"), shelfLookahead(rows, listOf("a"), 1))
        assertEquals(emptyList<String>(), shelfLookahead(rows, listOf("c"), 8))
    }
}
