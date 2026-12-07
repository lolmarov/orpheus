package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHistoryStoreTest {

    @Test
    fun `add trims, ignores blanks, deduplicates case-insensitively, and keeps newest first`() {
        var list = emptyList<String>()
        list = SearchHistoryStore.add(list, "   ")
        assertTrue(list.isEmpty())

        list = SearchHistoryStore.add(list, "  daft punk ")
        list = SearchHistoryStore.add(list, "justice")
        list = SearchHistoryStore.add(list, "Daft Punk")

        assertEquals(listOf("Daft Punk", "justice"), list)
    }

    @Test
    fun `add respects maxItems limit`() {
        var list = emptyList<String>()
        for (i in 1..25) {
            list = SearchHistoryStore.add(list, "query $i", maxItems = 5)
        }
        assertEquals(5, list.size)
        assertEquals(listOf("query 25", "query 24", "query 23", "query 22", "query 21"), list)
    }

    @Test
    fun `remove deletes single query case-insensitively and clear empties history`() {
        val initial = listOf("ambient", "jazz", "electronic")
        val afterRemove = SearchHistoryStore.remove(initial, "JAZZ")
        assertEquals(listOf("ambient", "electronic"), afterRemove)

        assertTrue(SearchHistoryStore.clear().isEmpty())
    }

    @Test
    fun `serialize and parse round-trip safely and handle malformed input`() {
        val raw = SearchHistoryStore.serialize(listOf("house", "techno"))
        assertEquals(listOf("house", "techno"), SearchHistoryStore.parse(raw))

        assertTrue(SearchHistoryStore.parse(null).isEmpty())
        assertTrue(SearchHistoryStore.parse("not json").isEmpty())
        assertEquals(listOf("alpha", "beta"), SearchHistoryStore.parse("""[" alpha ", "", "ALPHA", "beta"]"""))
    }
}
