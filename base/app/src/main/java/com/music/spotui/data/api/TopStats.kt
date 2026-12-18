package com.music.spotui.data.api

import app.myspoti.api.TimeRange
import app.myspoti.api.TopContent
import app.myspoti.host.android.MyspotiRuntime
import kotlinx.coroutines.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The account's top artists and tracks as Spotify ranks them (`userTopContent`), per window,
 * kept for half an hour: the stats screen and every artist page's "your top artist" line share
 * one answer instead of asking again on each open.
 */
object TopStats {
    const val LIMIT = 50
    private const val TTL_MS = 30 * 60_000L

    private data class CacheKey(
        val profileKey: String,
        val sessionGeneration: Long,
        val range: TimeRange,
    )

    private val sessionGeneration = AtomicLong(0L)
    private val cache = ConcurrentHashMap<CacheKey, Pair<Long, TopContent>>()

    internal var profileKeyProvider: () -> String = { ProfileCache.id?.takeIf { it.isNotBlank() } ?: "anon" }
    internal var fetcher: suspend (TimeRange) -> TopContent = { MyspotiRuntime.api.users.top(it, LIMIT) }
    internal var clockMs: () -> Long = { System.currentTimeMillis() }

    internal fun resetForTests() {
        profileKeyProvider = { ProfileCache.id?.takeIf { it.isNotBlank() } ?: "anon" }
        fetcher = { MyspotiRuntime.api.users.top(it, LIMIT) }
        clockMs = { System.currentTimeMillis() }
        clear()
    }

    private fun currentProfileKey(): String = profileKeyProvider().trim().ifBlank { "anon" }

    suspend fun get(range: TimeRange, force: Boolean = false): TopContent {
        val gen = sessionGeneration.get()
        val profileKey = currentProfileKey()
        val key = CacheKey(profileKey, gen, range)
        val now = clockMs()
        if (!force) {
            cache[key]?.takeIf { now - it.first < TTL_MS }?.second?.let { return it }
        }
        val fresh = fetcher(range)
        if (sessionGeneration.get() != gen || currentProfileKey() != profileKey) {
            throw CancellationException("TopStats session changed before response completed")
        }
        cache[key] = clockMs() to fresh
        return fresh
    }

    /** What is cached, without asking Spotify. */
    fun cached(range: TimeRange): TopContent? {
        val key = CacheKey(currentProfileKey(), sessionGeneration.get(), range)
        return cache[key]?.takeIf { clockMs() - it.first < TTL_MS }?.second
    }

    /** Forgets every answer (sign-out: they belong to one account). */
    fun clear() {
        sessionGeneration.incrementAndGet()
        cache.clear()
    }

    /**
     * Where an artist ranks in the account's top artists, as the badge on its page says it:
     * the shortest window that has it in its top 10 (the official "top artist this month"
     * comes first), otherwise its best rank in any window. [ranked] holds each window's artist
     * uris, best first. Null when the artist is in none of them.
     */
    fun rankOf(artistUri: String, ranked: Map<TimeRange, List<String>>): Pair<TimeRange, Int>? {
        val ranks = TimeRange.entries.mapNotNull { r ->
            ranked[r]?.indexOf(artistUri)?.takeIf { it >= 0 }?.let { r to it + 1 }
        }
        return ranks.firstOrNull { it.second <= 10 } ?: ranks.minByOrNull { it.second }
    }
}
