package com.music.spotui.data.api

import app.myspoti.api.Page
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class ApiPagedFetchCatalogAuditTest {

    @Test
    fun fetchAllPagesInOrderContinuesViaNextOffsetWhenTotalCountIsOmitted() = runBlocking {
        val batches = mutableListOf<List<Int>>()
        // Simulates Spotify omitting totalCount: page.total == offset + items.size (50), but nextOffset = 50.
        val first = Page(items = (0 until 50).toList(), offset = 0, total = 50, nextOffset = 50)
        val result = fetchAllPagesInOrder(
            first = first,
            pageSize = 50,
            mapItems = { it.items },
            fetchPage = { offset ->
                when (offset) {
                    50 -> Page(items = (50 until 100).toList(), offset = 50, total = 100, nextOffset = 100)
                    100 -> Page(items = (100 until 125).toList(), offset = 100, total = 125, nextOffset = 125)
                    125 -> Page(items = emptyList(), offset = 125, total = 125, nextOffset = null)
                    else -> error("Unexpected offset $offset")
                }
            },
            onBatch = { batches += it },
        )

        assertEquals((0 until 125).toList(), result)
        assertEquals(listOf(50, 100, 125), batches.map { it.size })
    }

    @Test
    fun fetchAllPagesInOrderContinuesViaNextOffsetWhenTotalIsZeroOrPageHadFilteredRows() = runBlocking {
        val first = Page(items = (0 until 45).toList(), offset = 0, total = 0, nextOffset = 50)
        val result = fetchAllPagesInOrder(
            first = first,
            pageSize = 50,
            mapItems = { it.items },
            fetchPage = { offset ->
                when (offset) {
                    50 -> Page(items = (50 until 80).toList(), offset = 50, total = 0, nextOffset = null)
                    else -> error("Unexpected offset $offset")
                }
            },
        )

        assertEquals((0 until 45).toList() + (50 until 80).toList(), result)
    }

    @Test
    fun fetchAllPagesInOrderStopsOnEmptyPageAndRespectsMaxPagesCap() = runBlocking {
        var calls = 0
        val first = Page(items = (0 until 50).toList(), offset = 0, total = 50, nextOffset = 50)
        val capped = fetchAllPagesInOrder(
            first = first,
            pageSize = 50,
            maxItems = 150,
            maxPages = 2,
            mapItems = { it.items },
            fetchPage = { offset ->
                calls++
                Page(items = (offset until offset + 50).toList(), offset = offset, total = offset + 50, nextOffset = offset + 50)
            },
        )
        assertEquals(1, calls)
        assertEquals(100, capped.size)

        // Empty second page with non-null nextOffset must terminate safely without looping.
        var emptyLoopCalls = 0
        val stoppedOnEmpty = fetchAllPagesInOrder(
            first = Page(items = listOf(1, 2, 3), offset = 0, total = 3, nextOffset = 50),
            pageSize = 50,
            mapItems = { it.items },
            fetchPage = { offset ->
                emptyLoopCalls++
                Page(items = emptyList(), offset = offset, total = 3, nextOffset = offset + 50)
            },
        )
        assertEquals(1, emptyLoopCalls)
        assertEquals(listOf(1, 2, 3), stoppedOnEmpty)
    }

    @Test
    fun fetchAllPagesInOrderStillUsesParallelPagedFetchWhenTotalIsKnown() = runBlocking {
        val total = 120
        val first = Page(items = (0 until 50).toList(), offset = 0, total = total, nextOffset = 50)
        val result = fetchAllPagesInOrder(
            first = first,
            pageSize = 50,
            mapItems = { it.items },
            fetchPage = { offset ->
                val end = minOf(total, offset + 50)
                Page(
                    items = (offset until end).toList(),
                    offset = offset,
                    total = total,
                    nextOffset = end.takeIf { it < total },
                )
            },
        )
        assertEquals((0 until total).toList(), result)
    }
}
