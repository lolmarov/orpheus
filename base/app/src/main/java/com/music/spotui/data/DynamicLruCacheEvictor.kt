package com.music.spotui.data

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Runtime-resizable LRU [CacheEvictor] for Media3 `SimpleCache`.
 * Evicts strictly via [Cache.removeSpan] (never deleting files manually) so active locked spans
 * stay safe during playback and are trimmed once released.
 */
@OptIn(UnstableApi::class)
internal class DynamicLruCacheEvictor(
    initialMaxBytes: Long,
    private val writeAllowed: () -> Boolean = { true },
) : CacheEvictor {
    @Volatile var maxBytes: Long = initialMaxBytes.coerceAtLeast(0L)
        private set

    private val leastRecentlyUsed = TreeSet<CacheSpan> { lhs, rhs ->
        val delta = lhs.lastTouchTimestamp - rhs.lastTouchTimestamp
        if (delta == 0L) lhs.compareTo(rhs) else if (delta < 0L) -1 else 1
    }
    private var currentSize = 0L

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    @Synchronized
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (!writeAllowed() || maxBytes == 0L) {
            evictCache(cache, maxBytes = 0L, requiredSpace = 0L)
            return
        }
        val needed = if (length > 0L) length else 0L
        if (needed > 0L) evictCache(cache, maxBytes, needed)
    }

    @Synchronized
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        leastRecentlyUsed.add(span)
        currentSize += span.length
        evictCache(cache, maxBytes, requiredSpace = 0L)
    }

    @Synchronized
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        leastRecentlyUsed.remove(span)
        currentSize = (currentSize - span.length).coerceAtLeast(0L)
    }

    @Synchronized
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Safely resizes the LRU budget at runtime and evicts unlocked oldest spans immediately. */
    @Synchronized
    fun updateMaxBytes(cache: Cache, newMaxBytes: Long): Long {
        maxBytes = newMaxBytes.coerceAtLeast(0L)
        evictCache(cache, maxBytes, requiredSpace = 0L)
        return currentSize
    }

    @Synchronized
    fun indexedBytes(): Long = currentSize

    private fun evictCache(cache: Cache, maxBytes: Long, requiredSpace: Long) {
        if (maxBytes == Long.MAX_VALUE) return
        val limit = (maxBytes - requiredSpace).coerceAtLeast(0L)
        val snapshot = leastRecentlyUsed.toList()
        for (span in snapshot) {
            if (currentSize <= limit) break
            // SimpleCache.removeSpan skips locked spans safely without deleting active playback files.
            runCatching { cache.removeSpan(span) }
        }
    }
}
