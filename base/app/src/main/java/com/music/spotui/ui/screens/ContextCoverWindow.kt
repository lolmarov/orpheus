package com.music.spotui.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.request.target.Target
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.CoverTelemetry
import com.music.spotui.ui.components.buildCoverCropRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/** The size of a track row's cover: the prefetch decodes the very same size, so the row is a cache hit. */
internal val TRACK_ROW_COVER_SIZE = 48.dp

/** A fling produces a new window every frame; only the one it settles on is fetched. */
private const val SETTLE_MS = 120L

/**
 * Covers of the track rows just past the screen, warmed before the row is composed: ten rows
 * ahead and three behind while the list goes down, the other way round when it goes up.
 * A metered network gets two, the nearest; the data saver, a buffering player and an offline
 * page get none. Rows are matched by their keys, so the service rows at the top of the page
 * (header, search, Blend) do not shift the window. The same URL and size as the row are used
 * ([resolveTrackRowCoverUri], [TRACK_ROW_COVER_SIZE]), at low priority, each URL once.
 */
internal object ContextCoverWindow {
    const val AHEAD = 10
    const val BEHIND = 3
    const val METERED = 2

    enum class Direction { DOWN, UP }

    /** The way the anchor (the first listed row in view) moved; null when it did not. */
    fun direction(previousAnchor: Int, anchor: Int): Direction? = when {
        anchor < 0 -> null
        previousAnchor < 0 -> Direction.DOWN
        anchor == previousAnchor -> null
        anchor > previousAnchor -> Direction.DOWN
        else -> Direction.UP
    }

    /**
     * Listed rows to warm around the visible ones ([first]..[last] as indices of the listed rows).
     * On a metered network only the [METERED] nearest rows on the side the list is going.
     */
    fun window(listedCount: Int, first: Int, last: Int, direction: Direction, metered: Boolean): IntRange {
        if (listedCount <= 0 || first < 0 || last < first) return IntRange.EMPTY
        val from = first.coerceAtMost(listedCount - 1)
        val to = last.coerceIn(from, listedCount - 1)
        if (!metered) {
            val ahead = if (direction == Direction.DOWN) AHEAD else BEHIND
            val behind = if (direction == Direction.DOWN) BEHIND else AHEAD
            return (from - behind).coerceAtLeast(0)..(to + ahead).coerceAtMost(listedCount - 1)
        }
        return if (direction == Direction.DOWN) {
            val start = to + 1
            val end = minOf(start + METERED - 1, listedCount - 1)
            if (start > end) IntRange.EMPTY else start..end
        } else {
            val start = maxOf(0, from - METERED)
            val end = from - 1
            if (start > end) IntRange.EMPTY else start..end
        }
    }

    /** The listed rows in view, as indices of [indexOf]: header and other service keys are skipped. */
    fun visibleIndices(indexOf: Map<String, Int>, visibleKeys: List<Any?>): IntRange? {
        var first = Int.MAX_VALUE
        var last = -1
        for (key in visibleKeys) {
            val i = (key as? String)?.let(indexOf::get) ?: continue
            if (i < first) first = i
            if (i > last) last = i
        }
        return if (last < 0) null else first..last
    }

    /** Cover URLs of a window: rows outside the list and blank URLs dropped, each URL once. */
    fun <T> covers(listed: List<T>, window: IntRange, urlOf: (T) -> String): List<String> {
        if (window.isEmpty()) return emptyList()
        val out = LinkedHashSet<String>(window.last - window.first + 1)
        for (i in window) {
            val row = listed.getOrNull(i) ?: continue
            val url = urlOf(row).trim()
            if (url.isNotEmpty()) out += url
        }
        return out.toList()
    }
}

@Composable
internal fun WarmContextCovers(
    list: LazyListState,
    listed: List<SongsModel>,
    keys: List<String>,
    contextCoverUri: String,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sizePx = with(LocalDensity.current) { TRACK_ROW_COVER_SIZE.roundToPx() }
    val indexOf = remember(keys) { keys.withIndex().associate { it.value to it.index } }
    LaunchedEffect(list, lifecycle, indexOf, listed, contextCoverUri, sizePx) {
        // Nothing is warmed while the screen is not on top: leaving cancels what is running.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requests = Glide.with(appContext)
            val targets = LinkedHashMap<String, Target<*>>()
            fun drop(urls: Collection<String>) {
                for (url in urls) targets.remove(url)?.let { requests.clear(it) }
            }
            try {
                var anchor = -1
                var heading = ContextCoverWindow.Direction.DOWN
                snapshotFlow {
                    val seen = ContextCoverWindow.visibleIndices(indexOf, list.layoutInfo.visibleItemsInfo.map { it.key })
                    val now = seen?.first ?: -1
                    ContextCoverWindow.direction(anchor, now)?.let { heading = it }
                    anchor = now
                    val allowed = listed.isNotEmpty() && !DataSaver.active && !SongPlayer.isBuffering &&
                        NetworkMonitor.online.value
                    if (!allowed || seen == null) IntRange.EMPTY
                    else ContextCoverWindow.window(listed.size, seen.first, seen.last, heading, DataSaver.metered)
                }.collectLatest { range ->
                    if (range.isEmpty()) {
                        // Left the page, went offline or a fling is still going: the old work goes.
                        drop(targets.keys.toList())
                        return@collectLatest
                    }
                    delay(SETTLE_MS)
                    val urls = ContextCoverWindow.covers(listed, range) { song ->
                        resolveTrackRowCoverUri(
                            song.coverUri,
                            song.url,
                            contextCoverUri,
                            minPx = com.music.spotui.ui.components.COVER_TILE_MIN_PX,
                        )
                    }
                    drop(targets.keys - urls.toSet())
                    for (url in urls) {
                        targets.getOrPut(url) {
                            CoverTelemetry.onPreloadQueued("context", url, sizePx, "scroll")
                            requests.buildCoverCropRequest(url, sizePx)
                                .priority(Priority.LOW)
                                .listener(CoverTelemetry.preloadListener("context", url, sizePx) {
                                    targets.remove(url)
                                })
                                .preload(sizePx, sizePx)
                        }
                    }
                }
            } finally {
                drop(targets.keys.toList())
            }
        }
    }
}
