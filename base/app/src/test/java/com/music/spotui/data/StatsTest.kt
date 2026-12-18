package com.music.spotui.data

import app.myspoti.api.Artist
import app.myspoti.api.TimeRange
import app.myspoti.api.TopContent
import com.music.spotui.data.api.TopStats
import com.music.spotui.data.local.ListenHistory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

/** The "your top artist" badge rule and the minutes-per-week chart of the stats screen. */
class StatsTest {
    @Test fun rankPrefersShortestWindowInTopTen() {
        val ranked = mapOf(
            TimeRange.SHORT_TERM to listOf("a", "b", "c"),
            TimeRange.MEDIUM_TERM to listOf("c", "a"),
            TimeRange.LONG_TERM to listOf("c"),
        )
        assertEquals(TimeRange.SHORT_TERM to 3, TopStats.rankOf("c", ranked))
        assertEquals(TimeRange.SHORT_TERM to 1, TopStats.rankOf("a", ranked))
        assertNull(TopStats.rankOf("z", ranked))
    }

    @Test fun rankOutsideTopTenTakesTheBestRank() {
        val filler = (1..30).map { "x$it" }
        val ranked = mapOf(
            TimeRange.SHORT_TERM to filler.take(20) + "a",
            TimeRange.MEDIUM_TERM to filler.take(14) + "a",
            TimeRange.LONG_TERM to filler.take(25) + "a",
        )
        assertEquals(TimeRange.MEDIUM_TERM to 15, TopStats.rankOf("a", ranked))
        assertEquals(TimeRange.LONG_TERM to 1, TopStats.rankOf("b", mapOf(TimeRange.LONG_TERM to listOf("b"))))
    }

    private val utc = TimeZone.getTimeZone("UTC")
    private fun at(y: Int, m: Int, d: Int, h: Int = 12) = Calendar.getInstance(utc).apply {
        clear(); set(y, m - 1, d, h, 0)
    }.timeInMillis
    private fun listen(atMs: Long, minutes: Long) =
        ListenHistory.Listen(atMs, "k", "t", "a", "al", "", minutes * 60_000, ListenHistory.Source.SPOTIFY)

    @Test fun weeklyGroupsByCalendarWeekOldestFirst() {
        // Thursday 2026-10-22; weeks start on Monday: 19 Oct, 12 Oct, 5 Oct.
        val now = at(2026, 10, 22)
        val listens = listOf(
            listen(at(2026, 10, 19, 0), 10),   // Monday 00:00, this week
            listen(at(2026, 10, 21), 5),       // this week
            listen(at(2026, 10, 18, 23), 7),   // Sunday, last week
            listen(at(2026, 10, 5), 3),        // two weeks ago
            listen(at(2026, 9, 1), 99),        // too old
            listen(at(2026, 10, 23), 50),      // after now
        )
        val w = ListenHistory.weekly(listens, 3, now, utc, Calendar.MONDAY)
        assertEquals(listOf(at(2026, 10, 5, 0), at(2026, 10, 12, 0), at(2026, 10, 19, 0)), w.map { it.startMs })
        assertEquals(listOf(3L, 7L, 15L), w.map { it.minutes })
    }

    @Test fun weeklyFollowsTheLocaleFirstDay() {
        val now = at(2026, 10, 22)
        val w = ListenHistory.weekly(listOf(listen(at(2026, 10, 18, 9), 4)), 1, now, utc, Calendar.SUNDAY)
        assertEquals(at(2026, 10, 18, 0), w.single().startMs)
        assertEquals(4L, w.single().minutes)
    }

    @After
    fun resetTopStats() {
        TopStats.resetForTests()
    }

    @Test
    fun audit7_topStatsPartitionsByProfileAndGenerationAndDiscardsLateHttpResponses() = runBlocking {
        TopStats.resetForTests()
        var currentProfile = "user_A"
        val gateA = CompletableDeferred<Unit>()
        val startedA = CompletableDeferred<Unit>()
        val contentA = TopContent(
            artists = listOf(Artist("spotify:artist:A1", "Artist A", emptyList())),
            tracks = emptyList(),
        )
        val contentB = TopContent(
            artists = listOf(Artist("spotify:artist:B1", "Artist B", emptyList())),
            tracks = emptyList(),
        )

        TopStats.profileKeyProvider = { currentProfile }
        TopStats.fetcher = {
            if (currentProfile == "user_A") {
                startedA.complete(Unit)
                gateA.await()
                contentA
            } else {
                contentB
            }
        }

        // 1) Start HTTP request for user_A (suspends in flight).
        val jobA = launch(start = CoroutineStart.UNDISPATCHED) {
            runCatching { TopStats.get(TimeRange.SHORT_TERM) }
        }
        startedA.await()

        // 2) User signs out / switches to user_B before A's HTTP response arrives.
        TopStats.clear()
        currentProfile = "user_B"
        assertNull("Cache must be empty before B's first request", TopStats.cached(TimeRange.SHORT_TERM))

        // 3) Late HTTP response for user_A now arrives: must be discarded, NEVER cached under B!
        gateA.complete(Unit)
        jobA.join()
        assertNull(
            "Late Account A TopStats response must not populate Account B cache",
            TopStats.cached(TimeRange.SHORT_TERM),
        )

        // 4) Account B fetches its own top stats cleanly.
        val bResult = TopStats.get(TimeRange.SHORT_TERM)
        assertEquals(listOf("Artist B"), bResult.artists.map { it.name })
        assertEquals(listOf("Artist B"), TopStats.cached(TimeRange.SHORT_TERM)?.artists?.map { it.name })

        // 5) Even if clear() isn't called, changing profileKey does not leak B's cache into user_C.
        currentProfile = "user_C"
        assertNull(TopStats.cached(TimeRange.SHORT_TERM))
    }
}
