package com.music.spotui.ui.screens

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.bumptech.glide.Glide
import com.bumptech.glide.Priority
import com.bumptech.glide.request.target.Target
import com.music.spotui.data.DataSaver
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.repository.HubLibraryStore
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.CoverTelemetry
import com.music.spotui.ui.components.LIBRARY_GRID_COVER_SIZE
import com.music.spotui.ui.components.LIBRARY_ROW_COVER_SIZE
import com.music.spotui.ui.components.SEARCH_ROW_COVER_SIZE
import com.music.spotui.ui.components.SHELF_CARD_COVER_SIZE
import com.music.spotui.ui.components.buildCoverCropRequest
import com.music.spotui.ui.components.resolveCoverCardUrl
import com.music.spotui.ui.components.resolveCoverTileUrl
import com.music.spotui.ui.components.spotifyImageUrl
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

// Collections are the final block in the LazyColumn. Headers and pinned rows vary by profile.
internal fun coverLookahead(count: Int, grid: Boolean, rows: Int, last: Int, limit: Int): IntRange {
    if (count <= 0 || last < 0 || rows <= 0 || limit <= 0) return IntRange.EMPTY
    val columns = if (grid) 2 else 1
    val header = rows - (count + columns - 1) / columns
    if (header < 0) return IntRange.EMPTY
    val start = ((last + 1 - header) * columns).coerceIn(0, count)
    return start until minOf(start + limit, count)
}

/** Directional lookahead for any keyed list or horizontal row (handles UP/DOWN and skips headers). */
internal fun keyedCoverWindow(
    keys: List<String>,
    visibleKeys: List<Any?>,
    direction: ContextCoverWindow.Direction,
    metered: Boolean,
    ahead: Int = 8,
    behind: Int = 2,
    meteredLimit: Int = 2,
): IntRange {
    if (keys.isEmpty()) return IntRange.EMPTY
    val indexOf = keys.withIndex().associate { it.value to it.index }
    val seen = ContextCoverWindow.visibleIndices(indexOf, visibleKeys) ?: return IntRange.EMPTY
    if (metered) {
        return if (direction == ContextCoverWindow.Direction.DOWN) {
            val s = seen.last + 1
            val e = minOf(s + meteredLimit - 1, keys.lastIndex)
            if (s > e) IntRange.EMPTY else s..e
        } else {
            val s = maxOf(0, seen.first - meteredLimit)
            val e = seen.first - 1
            if (s > e) IntRange.EMPTY else s..e
        }
    }
    val f = if (direction == ContextCoverWindow.Direction.DOWN) behind else ahead
    val b = if (direction == ContextCoverWindow.Direction.DOWN) ahead else behind
    return (seen.first - f).coerceAtLeast(0)..(seen.last + b).coerceAtMost(keys.lastIndex)
}

/** Pure reactivity helper: evaluates whether cover preloading is allowed right now. */
internal fun canPreloadCoversNow(
    dataSaverActive: Boolean,
    isBuffering: Boolean,
    isOnline: Boolean,
): Boolean = !dataSaverActive && !isBuffering && isOnline

@Composable
internal fun WarmLibraryCovers(
    identity: String,
    items: List<HubLibraryItem>? = null,
    grid: Boolean = false,
    list: LazyListState? = null,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sizePx = with(LocalDensity.current) {
        (if (grid) LIBRARY_GRID_COVER_SIZE else LIBRARY_ROW_COVER_SIZE).roundToPx()
    }
    val storeState by HubLibraryStore.state.collectAsState()
    val covers = items ?: storeState.takeIf { it.accountKey == identity }?.items.orEmpty()
    val itemKeys = remember(covers) { covers.map { it.uri } }
    LaunchedEffect(identity, covers, grid, list, lifecycle, context, sizePx) {
        if (covers.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requests = Glide.with(context)
            val targets = mutableMapOf<String, Target<*>>()
            fun clearAll(reason: String) {
                if (targets.isNotEmpty()) {
                    CoverTelemetry.onPreloadCancelled("library", targets.size, reason)
                    targets.values.forEach { requests.clear(it) }
                    targets.clear()
                }
            }
            var anchor = -1
            var heading = ContextCoverWindow.Direction.DOWN
            try {
                snapshotFlow {
                    val allowed = canPreloadCoversNow(DataSaver.active, SongPlayer.isBuffering, NetworkMonitor.online.value)
                    if (!allowed) return@snapshotFlow IntRange.EMPTY
                    val info = list?.layoutInfo
                    if (info == null) {
                        0 until (if (DataSaver.metered) 0 else minOf(5, covers.size))
                    } else {
                        val visibleKeys = info.visibleItemsInfo.map { it.key }
                        val idxMap = itemKeys.withIndex().associate { it.value to it.index }
                        val seen = ContextCoverWindow.visibleIndices(idxMap, visibleKeys)
                        if (seen != null) {
                            ContextCoverWindow.direction(anchor, seen.first)?.let { heading = it }
                            anchor = seen.first
                            keyedCoverWindow(itemKeys, visibleKeys, heading, DataSaver.metered)
                        } else {
                            coverLookahead(covers.size, grid, info.totalItemsCount,
                                info.visibleItemsInfo.lastOrNull()?.index ?: -1, if (DataSaver.metered) 2 else 8)
                        }
                    }
                }.collectLatest { range ->
                    if (range.isEmpty()) {
                        clearAll(if (SongPlayer.isBuffering) "buffering" else if (DataSaver.active) "data_saver" else "out_of_window")
                        return@collectLatest
                    }
                    delay(if (list == null) 900L else 100L)
                    val urls = range.mapNotNull { idx ->
                        covers.getOrNull(idx)?.let { item ->
                            if (grid) resolveCoverCardUrl(item.coverUri, item.uri) else resolveCoverTileUrl(item.coverUri, item.uri)
                        }
                    }.filter { it.startsWith("https://") || it.startsWith("http://") }.toSet()
                    val dropped = targets.keys - urls
                    if (dropped.isNotEmpty()) CoverTelemetry.onPreloadCancelled("library", dropped.size, "out_of_window")
                    for (url in dropped) {
                        targets.remove(url)?.let { requests.clear(it) }
                    }
                    for (url in urls) {
                        targets.getOrPut(url) {
                            CoverTelemetry.onPreloadQueued("library", url, sizePx, "scroll")
                            requests.buildCoverCropRequest(url, sizePx)
                                .priority(Priority.LOW)
                                .listener(CoverTelemetry.preloadListener("library", url, sizePx) {
                                    targets.remove(url)
                                })
                                .preload(sizePx, sizePx)
                        }
                    }
                }
            } finally {
                clearAll("dispose")
            }
        }
    }
}

internal fun com.music.spotui.data.repository.DualRecSection.leadingCovers(): List<String> =
    (cards.asSequence().map { it.coverUri } + videos.asSequence().map { it.thumbnailUrl } +
        tracks.asSequence().map { it.coverUri }).filter { it.isNotBlank() }.distinct().take(4).toList()

internal fun shelfLookahead(
    rows: List<Pair<String, List<String>>>,
    visible: List<Any>,
    limit: Int,
    direction: ContextCoverWindow.Direction = ContextCoverWindow.Direction.DOWN,
): List<String> {
    val slice = if (direction == ContextCoverWindow.Direction.DOWN) {
        val last = rows.indexOfLast { it.first in visible }
        rows.asSequence().drop(last + 1).filter { it.second.isNotEmpty() }.take(if (last < 0) 1 else 2)
    } else {
        val first = rows.indexOfFirst { it.first in visible }
        if (first <= 0) emptySequence()
        else rows.asSequence().take(first).filter { it.second.isNotEmpty() }.toList().takeLast(2).asSequence()
    }
    return slice.flatMap { it.second.asSequence() }
        .mapNotNull { spotifyImageUrl(it) ?: it.takeIf { u -> u.startsWith("http://") || u.startsWith("https://") } }
        .filter { it.startsWith("https://") || it.startsWith("http://") }
        .distinct().take(limit).toList()
}

@Composable
internal fun WarmShelfCovers(list: LazyListState, rows: List<Pair<String, List<String>>>, screen: String = "home") {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sizePx = with(LocalDensity.current) { SHELF_CARD_COVER_SIZE.roundToPx() }
    LaunchedEffect(list, rows, lifecycle, context, sizePx) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requests = Glide.with(context)
            val targets = mutableMapOf<String, Target<*>>()
            var anchor = -1
            var heading = ContextCoverWindow.Direction.DOWN
            val keyIndex = rows.withIndex().associate { it.value.first to it.index }
            try {
                snapshotFlow {
                    if (!canPreloadCoversNow(DataSaver.active, SongPlayer.isBuffering, NetworkMonitor.online.value)) {
                        emptyList()
                    } else {
                        val visibleKeys = list.layoutInfo.visibleItemsInfo.map { it.key }
                        val seen = ContextCoverWindow.visibleIndices(keyIndex, visibleKeys)
                        if (seen != null) {
                            ContextCoverWindow.direction(anchor, seen.first)?.let { heading = it }
                            anchor = seen.first
                        }
                        shelfLookahead(rows, visibleKeys, if (DataSaver.metered) 2 else 8, heading)
                    }
                }.collectLatest { urls ->
                    if (urls.isNotEmpty()) delay(120)
                    val keep = urls.toSet()
                    val dropped = targets.keys - keep
                    if (dropped.isNotEmpty()) CoverTelemetry.onPreloadCancelled(screen, dropped.size, "out_of_window")
                    for (url in dropped) targets.remove(url)?.let { requests.clear(it) }
                    for (url in urls) {
                        targets.getOrPut(url) {
                            val resolved = resolveCoverCardUrl(url)
                            CoverTelemetry.onPreloadQueued(screen, resolved, sizePx, "scroll")
                            requests.buildCoverCropRequest(resolved, sizePx)
                                .priority(Priority.LOW)
                                .listener(CoverTelemetry.preloadListener(screen, resolved, sizePx) {
                                    targets.remove(url)
                                })
                                .preload(sizePx, sizePx)
                        }
                    }
                }
            } finally {
                targets.values.forEach { requests.clear(it) }
                targets.clear()
            }
        }
    }
}

internal fun rowCoverTargets(
    keys: List<String>, urls: List<String?>, visible: List<Any?>,
    heading: ContextCoverWindow.Direction, metered: Boolean,
): Set<String> = keyedCoverWindow(keys, visible, heading, metered, ahead = 4, behind = 1, meteredLimit = 1)
    .filterNot { keys[it] in visible }
    .mapNotNull { urls.getOrNull(it)?.takeIf { url -> url.startsWith("http") } }
    .toSet()

/**
 * Preloads covers ahead/behind for a horizontal `LazyRow` shelf with matching crop `EngineKey`.
 * [keys] are the very item keys the row passes to `items`, [urls] the very URLs its `DualCoverBox`
 * displays; a key whose cover is blank keeps its `null` slot so windows stay aligned with the row.
 */
@Composable
internal fun WarmRowCovers(
    rowState: LazyListState,
    keys: List<String>,
    urls: List<String?>,
    sizePx: Int,
    screen: String = "shelf_row",
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(rowState, keys, urls, sizePx, lifecycle, context) {
        if (keys.isEmpty() || urls.none { !it.isNullOrBlank() }) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requests = Glide.with(context)
            val targets = mutableMapOf<String, Target<*>>()
            var anchor = -1
            var heading = ContextCoverWindow.Direction.DOWN
            val indexOf = keys.withIndex().associate { it.value to it.index }
            fun clearTargets(reason: String) {
                if (targets.isNotEmpty()) {
                    CoverTelemetry.onPreloadCancelled(screen, targets.size, reason)
                    targets.values.forEach { requests.clear(it) }
                    targets.clear()
                }
            }
            fun skipReason(): String = when {
                SongPlayer.isBuffering -> "buffering"
                DataSaver.active -> "data_saver"
                !NetworkMonitor.online.value -> "offline"
                else -> "out_of_window"
            }
            try {
                snapshotFlow {
                    if (!canPreloadCoversNow(DataSaver.active, SongPlayer.isBuffering, NetworkMonitor.online.value)) {
                        emptySet<String>()
                    } else {
                        val visible = rowState.layoutInfo.visibleItemsInfo.map { it.key }
                        val seen = ContextCoverWindow.visibleIndices(indexOf, visible)
                        if (seen != null) {
                            ContextCoverWindow.direction(anchor, seen.first)?.let { heading = it }
                            anchor = seen.first
                        }
                        rowCoverTargets(keys, urls, visible, heading, DataSaver.metered)
                    }
                }.collectLatest { wanted ->
                    if (wanted.isEmpty()) {
                        clearTargets(skipReason())
                        return@collectLatest
                    }
                    delay(80)
                    // Keep already-visible URLs alive in targets so scrolling an item into view never aborts its in-flight Glide job.
                    val visibleSet = rowState.layoutInfo.visibleItemsInfo.map { it.key }.toSet()
                    val visibleUrls = keys.indices
                        .filter { keys[it] in visibleSet }
                        .mapNotNull { urls.getOrNull(it)?.takeIf { u -> u.startsWith("http") } }
                        .toSet()
                    val dropped = targets.keys - (wanted + visibleUrls)
                    if (dropped.isNotEmpty()) CoverTelemetry.onPreloadCancelled(screen, dropped.size, "out_of_window")
                    for (url in dropped) targets.remove(url)?.let { requests.clear(it) }
                    for (url in wanted) {
                        targets.getOrPut(url) {
                            CoverTelemetry.onPreloadQueued(screen, url, sizePx, "scroll")
                            requests.buildCoverCropRequest(url, sizePx)
                                .priority(Priority.LOW)
                                .listener(CoverTelemetry.preloadListener(screen, url, sizePx) {
                                    targets.remove(url)
                                })
                                .preload(sizePx, sizePx)
                        }
                    }
                }
            } finally {
                clearTargets("dispose")
            }
        }
    }
}

/** Directional key-based cover preloader for `HubSearchScreen` results; cancels on query/filter change. */
@Composable
internal fun WarmSearchCovers(
    list: LazyListState,
    entries: List<HubSearchEntry>,
    queryKey: String,
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val sizePx = with(LocalDensity.current) { SEARCH_ROW_COVER_SIZE.roundToPx() }
    val entryKeys = remember(entries) { entries.map { it.key } }
    val entryUrls = remember(entries) { entries.map(::resolveSearchEntryCoverUrl) }
    LaunchedEffect(list, queryKey, entryKeys, lifecycle, context, sizePx) {
        if (entryKeys.isEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val requests = Glide.with(context)
            val targets = mutableMapOf<String, Target<*>>()
            var anchor = -1
            var heading = ContextCoverWindow.Direction.DOWN
            val indexOf = entryKeys.withIndex().associate { it.value to it.index }
            try {
                snapshotFlow {
                    if (!canPreloadCoversNow(DataSaver.active, SongPlayer.isBuffering, NetworkMonitor.online.value)) {
                        IntRange.EMPTY
                    } else {
                        val visible = list.layoutInfo.visibleItemsInfo.map { it.key }
                        val seen = ContextCoverWindow.visibleIndices(indexOf, visible)
                        if (seen != null) {
                            ContextCoverWindow.direction(anchor, seen.first)?.let { heading = it }
                            anchor = seen.first
                        }
                        keyedCoverWindow(entryKeys, visible, heading, DataSaver.metered, ahead = 8, behind = 2, meteredLimit = 2)
                    }
                }.collectLatest { range ->
                    if (range.isEmpty()) {
                        if (targets.isNotEmpty()) {
                            CoverTelemetry.onPreloadCancelled("search", targets.size, if (SongPlayer.isBuffering) "buffering" else "out_of_window")
                            targets.values.forEach { requests.clear(it) }
                            targets.clear()
                        }
                        return@collectLatest
                    }
                    delay(80)
                    val wanted = range.mapNotNull { entryUrls.getOrNull(it)?.takeIf { u -> u.startsWith("http") } }.toSet()
                    val dropped = targets.keys - wanted
                    if (dropped.isNotEmpty()) CoverTelemetry.onPreloadCancelled("search", dropped.size, "out_of_window")
                    for (url in dropped) targets.remove(url)?.let { requests.clear(it) }
                    for (url in wanted) {
                        targets.getOrPut(url) {
                            CoverTelemetry.onPreloadQueued("search", url, sizePx, "scroll")
                            requests.buildCoverCropRequest(url, sizePx)
                                .priority(Priority.LOW)
                                .listener(CoverTelemetry.preloadListener("search", url, sizePx) {
                                    targets.remove(url)
                                })
                                .preload(sizePx, sizePx)
                        }
                    }
                }
            } finally {
                if (targets.isNotEmpty()) CoverTelemetry.onPreloadCancelled("search", targets.size, "query_change")
                targets.values.forEach { requests.clear(it) }
                targets.clear()
            }
        }
    }
}

internal fun resolveSearchEntryCoverUrl(entry: HubSearchEntry): String = when (entry) {
    is HubSearchEntry.TrackEntry -> resolveCoverTileUrl(entry.track.coverUri, entry.track.uri)
    is HubSearchEntry.VideoEntry -> resolveCoverTileUrl(entry.video.thumbnailUrl, "ytmusic:video:${entry.video.videoId}")
    is HubSearchEntry.CardEntry -> resolveCoverTileUrl(entry.card.coverUri, entry.card.uri)
}
