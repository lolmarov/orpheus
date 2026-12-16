package com.music.spotui.ui.screens

import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.AppMuted

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import app.myspoti.api.RecentEntry
import app.myspoti.api.RecentGroup
import app.myspoti.api.RecentItem
import app.myspoti.api.RecentSection
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.api.groupRecents
import app.myspoti.engine.R
import app.myspoti.host.android.MyspotiRuntime
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.TrackMatcher
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmPlayback
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** Tapping "История" on HubHome always opens the History screen across all account states. */
internal fun historyCardDestination(@Suppress("UNUSED_PARAMETER") account: AccountStatus): String =
    Routes.Recent.route

internal data class ConfirmedHistoryEntry(
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val coverUri: String,
    val playedAtMs: Long?,
    val service: ServiceSource?,
    val contextUri: String? = null,
    val durationMs: Long = 0L,
)

internal data class HistoryLoadResult(
    val entries: List<ConfirmedHistoryEntry>,
    val error: String?,
    val hasMore: Boolean,
)

/** Stable row identity independent of position so appending pages does not recreate rows. */
internal fun historyRowKey(item: ConfirmedHistoryEntry): String =
    "${item.service?.name.orEmpty()}|${item.uri}|${item.playedAtMs ?: 0L}|${item.title}|${item.artist}"

/**
 * Loads and merges history only for connected accounts. Requests `pageSize * pages` rows from
 * each connected service; [HistoryLoadResult.hasMore] is true when either returned a full page.
 */
internal suspend fun loadMergedHistory(
    spotifyConnected: Boolean,
    ytmConnected: Boolean,
    pageSize: Int,
    pages: Int,
    spotifyRecents: suspend (Int) -> List<RecentEntry>,
    ytmHistory: suspend (Int) -> List<Track>,
    localListens: suspend () -> List<ListenHistory.Listen>,
): HistoryLoadResult = coroutineScope {
    val limit = pageSize * pages.coerceAtLeast(1)
    val spDef = async<Result<List<RecentEntry>>> {
        if (!spotifyConnected) Result.success(emptyList())
        else runCatching { spotifyRecents(limit) }
    }
    val ytmDef = async<Result<List<Track>>> {
        if (!ytmConnected) Result.success(emptyList())
        else runCatching { ytmHistory(limit) }
    }
    val localDef = async { runCatching { localListens() }.getOrDefault(emptyList()) }

    val spRes = spDef.await()
    val ytmRes = ytmDef.await()
    val local = localDef.await()
    val merged = mergeConfirmedMusicHistory(
        spotifyRecents = spRes.getOrDefault(emptyList()),
        ytmHistory = ytmRes.getOrDefault(emptyList()),
        localListens = local,
    )
    val err = if (merged.isEmpty() && (spotifyConnected || ytmConnected)) {
        spRes.exceptionOrNull()?.message ?: ytmRes.exceptionOrNull()?.message
    } else null
    val hasMore = (spotifyConnected && spRes.getOrNull()?.size == limit) ||
        (ytmConnected && ytmRes.getOrNull()?.size == limit)
    HistoryLoadResult(merged, err, hasMore)
}

private const val HISTORY_DEDUPE_WINDOW_MS = 10L * 60L * 1000L

private fun canonicalHistoryTrackKey(artist: String, title: String): String {
    val normTitle = TrackMatcher.normalizeTitle(title)
    val normArtist = TrackMatcher.normalizeArtists(artist).firstOrNull().orEmpty()
    return if (normTitle.isBlank() && normArtist.isBlank()) "" else "$normArtist|$normTitle"
}

private fun normalizeHistoryUri(rawKey: String): String {
    val trimmed = rawKey.trim()
    return when {
        trimmed.startsWith("ytmusic:track:") -> "ytmusic:track:" + trimmed.removePrefix("ytmusic:track:").substringBefore('|').trim()
        trimmed.startsWith(YTM_PREFIX) -> "ytmusic:track:" + trimmed.removePrefix(YTM_PREFIX).substringBefore('|').trim()
        else -> trimmed
    }
}

private fun isPodcastOrNonTrack(uri: String, kind: MediaKind?, music: Boolean = true, saved: Boolean = false): Boolean {
    if (!music || saved) return true
    if (uri == YOUR_EPISODES_URI || uri.startsWith("spotify:episode:") || uri.startsWith("episode:") || uri.startsWith("spotify:show:")) {
        return true
    }
    if (kind != null && kind != MediaKind.TRACK) return true
    return false
}

/**
 * Merges confirmed music listens from Spotify recents, YouTube Music history, and local [ListenHistory]
 * without duplicates, podcasts, or unconfirmed playlist-open events.
 */
internal fun mergeConfirmedMusicHistory(
    spotifyRecents: List<RecentEntry>,
    ytmHistory: List<Track>,
    localListens: List<ListenHistory.Listen>,
): List<ConfirmedHistoryEntry> {
    val timed = ArrayList<ConfirmedHistoryEntry>()

    for (entry in spotifyRecents) {
        val item = entry.item
        if (isPodcastOrNonTrack(item.uri, item.kind, music = entry.music, saved = entry.saved)) continue
        if (item.title.isBlank()) continue
        timed += ConfirmedHistoryEntry(
            uri = normalizeHistoryUri(item.uri),
            title = item.title,
            artist = item.subtitle.orEmpty(),
            album = "",
            coverUri = item.images.best(300)?.url.orEmpty(),
            playedAtMs = item.playedAtMs,
            service = ServiceSource.SPOTIFY,
            durationMs = item.durationMs,
        )
    }

    for (listen in localListens) {
        if (listen.playedMs < ListenHistory.MIN_PLAYED_MS || listen.title.isBlank()) continue
        val rawUri = normalizeHistoryUri(listen.key)
        if (isPodcastOrNonTrack(rawUri, null)) continue
        val svc = when {
            rawUri.startsWith("ytmusic:track:") || listen.source == ListenHistory.Source.YTM -> ServiceSource.YTM
            rawUri.startsWith("spotify:track:") || listen.source == ListenHistory.Source.SPOTIFY -> ServiceSource.SPOTIFY
            else -> null
        }
        val uri = if (svc == ServiceSource.YTM && rawUri.isNotBlank() && !rawUri.startsWith("ytmusic:track:")) {
            "ytmusic:track:${rawUri.substringAfterLast(':').substringBefore('|').trim()}"
        } else rawUri
        timed += ConfirmedHistoryEntry(
            uri = uri,
            title = listen.title,
            artist = listen.artist,
            album = listen.album,
            coverUri = if (svc == ServiceSource.YTM) app.myspoti.api.resolveYtmCoverUri(listen.cover, uri) else listen.cover,
            playedAtMs = listen.atMs,
            service = svc,
        )
    }

    val sortedTimed = timed.sortedByDescending { it.playedAtMs ?: Long.MIN_VALUE }
    val out = ArrayList<ConfirmedHistoryEntry>(sortedTimed.size + ytmHistory.size)
    val zone = ZoneId.systemDefault()

    fun sameTrack(a: ConfirmedHistoryEntry, b: ConfirmedHistoryEntry): Boolean {
        if (a.uri.isNotBlank() && b.uri.isNotBlank() && a.uri == b.uri) return true
        val ka = canonicalHistoryTrackKey(a.artist, a.title)
        val kb = canonicalHistoryTrackKey(b.artist, b.title)
        return ka.isNotBlank() && ka == kb
    }

    fun sameDay(aMs: Long, bMs: Long): Boolean =
        Instant.ofEpochMilli(aMs).atZone(zone).toLocalDate() ==
            Instant.ofEpochMilli(bMs).atZone(zone).toLocalDate()

    for (cand in sortedTimed) {
        val dup = out.any { kept ->
            if (!sameTrack(kept, cand)) return@any false
            val ta = kept.playedAtMs
            val tb = cand.playedAtMs
            when {
                ta != null && tb != null -> abs(ta - tb) <= HISTORY_DEDUPE_WINDOW_MS ||
                    (kept.service == cand.service && sameDay(ta, tb))
                else -> true
            }
        }
        if (!dup) out += cand
    }

    for (track in ytmHistory) {
        val uri = normalizeHistoryUri(track.uri)
        if (track.name.isBlank() || uri.isBlank()) continue
        val artist = track.artists.joinToString(", ") { it.name }
        val cand = ConfirmedHistoryEntry(
            uri = uri,
            title = track.name,
            artist = artist,
            album = track.album?.name.orEmpty(),
            coverUri = app.myspoti.api.resolveYtmCoverUri(track.images.best(300)?.url.orEmpty(), uri),
            playedAtMs = null,
            service = ServiceSource.YTM,
            durationMs = track.durationMs,
        )
        if (out.none { sameTrack(it, cand) }) {
            out += cand
        }
    }

    return out
}

private val Background: Color get() = com.music.spotui.ui.theme.AppBackground
private val Subtle: androidx.compose.ui.graphics.Color get() = AppMuted
/** The pill and chevron greys of Spotify's own page. */
private val ChipIdle: androidx.compose.ui.graphics.Color get() = tone(0xFF282828)
private val ChevronRing = Color(0xFF8A8A8A)

/** Rows per request: what the Web Player asks for its own list page. */
private const val PAGE = 50

/** The Liked Songs collection's uri, the row Spotify badges with a heart. */
private const val LIKED_URI = "spotify:collection:tracks"

/** The saved-episodes collection: a podcast context whose page is the app's own Episodes screen. */
private const val YOUR_EPISODES_URI = "spotify:collection:your-episodes"

/**
 * "Récents", from Spotify's own list for the account (see [app.myspoti.api.Recents]): the plays of
 * every device, grouped by context the way the official page groups them — one row per album,
 * playlist, artist or show, dated, with the plays behind an expand chevron.
 */
@Composable
fun RecentlyPlayedScreen(navController: NavController) {
    val account by AccountRepository.status.collectAsState()
    val accountKey = listOf(account.spotifyConnected, account.spotifyUser, account.ytmConnected, account.ytmUser)
    var history by remember(accountKey) { mutableStateOf<List<ConfirmedHistoryEntry>?>(null) }
    var failure by remember(accountKey) { mutableStateOf<String?>(null) }
    var pages by remember(accountKey) { mutableStateOf(1) }
    var hasMore by remember(accountKey) { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(accountKey, pages) {
        failure = null
        hasMore = false
        val result = withContext(Dispatchers.IO) {
            loadMergedHistory(
                spotifyConnected = account.spotifyConnected,
                ytmConnected = account.ytmConnected,
                pageSize = PAGE,
                pages = pages,
                spotifyRecents = { limit -> MyspotiRuntime.api.recents.recentEntries(0, limit).items },
                ytmHistory = { limit -> YtmSessionManager.library.history(limit) },
                localListens = { ListenHistory.all() },
            )
        }
        history = result.entries
        failure = result.error
        hasMore = result.hasMore
    }

    val dayBuckets = remember(history) {
        val list = history.orEmpty()
        val zone = ZoneId.systemDefault()
        val grouped = LinkedHashMap<Long?, MutableList<ConfirmedHistoryEntry>>()
        for (entry in list) {
            val dayMs = entry.playedAtMs?.let {
                Instant.ofEpochMilli(it).atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            }
            grouped.getOrPut(dayMs) { ArrayList() }.add(entry)
        }
        grouped.entries.toList()
    }

    Column(Modifier.fillMaxSize().background(Background).statusBarsPadding()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.accessibility_navigate_back),
                tint = AppText,
                modifier = Modifier.wideClickable(horizontal = 8.dp, vertical = 10.dp) { navController.popBackStack() }
                    .size(40.dp).padding(8.dp),
            )
            Text(
                stringResource(R.string.recents_title),
                fontWeight = FontWeight.Bold, color = AppText, fontSize = 24.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 4.dp),
            )
        }
        when {
            history == null -> com.music.spotui.ui.components.SkeletonList(count = 9)
            history!!.isEmpty() && failure != null -> Text(
                stringResource(R.string.recently_played_failed, failure.orEmpty()),
                color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(20.dp),
            )
            dayBuckets.isEmpty() -> Text(
                stringResource(R.string.recently_played_empty),
                color = Subtle, fontSize = 14.sp, modifier = Modifier.padding(20.dp),
            )
            else -> LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = com.music.spotui.ui.components.bottomBarsSpace()),
            ) {
                dayBuckets.forEach { (dayMs, rows) ->
                    item(key = "day:${dayMs ?: "ytm"}") {
                        if (dayMs != null) DayHeader(dayMs)
                        else Text(
                            "Недавно в YT Music",
                            color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
                        )
                    }
                    itemsIndexed(
                        rows,
                        key = { _, item -> historyRowKey(item) },
                    ) { _, item ->
                        HistoryTrackRow(
                            item = item,
                            showServiceBadge = account.spotifyConnected && account.ytmConnected,
                            modifier = Modifier.animateItem(),
                            onClick = { playHistoryEntry(item) },
                        )
                    }
                }
                if (hasMore) {
                    item(key = "history-load-more") {
                        LaunchedEffect(hasMore, history?.size) {
                            if (hasMore) pages += 1
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                        ) {
                            androidx.compose.material3.CircularProgressIndicator(
                                color = AppText, strokeWidth = 2.dp, modifier = Modifier.size(22.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun playHistoryEntry(item: ConfirmedHistoryEntry) {
    when {
        item.service == ServiceSource.YTM || item.uri.startsWith("ytmusic:track:") -> {
            val vid = item.uri.removePrefix("ytmusic:track:").substringBefore('|').trim()
            if (vid.isBlank()) return
            YtmPlayback.playDualTrack(
                DualTrackItem(
                    id = vid,
                    uri = "ytmusic:track:$vid",
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    coverUri = item.coverUri,
                    durationMs = item.durationMs,
                    service = ServiceSource.YTM,
                    playUrl = "ytmusic:track:$vid",
                ),
            )
        }
        item.uri.startsWith("spotify:track:") -> {
            SongPlayer.playSong(item.uri, contextUri = item.contextUri)
        }
        else -> {
            val trackId = item.uri.substringAfterLast(':')
            val dl = OfflineStore.tracks[trackId] ?: OfflineStore.tracks[item.uri]
            if (dl != null) {
                LocalPlayer.play(listOf(OfflineStore.toLocalTrack(dl)), 0, shuffle = false, context = item.title, contextUri = item.uri)
            } else if (item.uri.isNotBlank()) {
                SongPlayer.playSong(item.uri, contextUri = item.contextUri)
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun HistoryTrackRow(
    item: ConfirmedHistoryEntry,
    showServiceBadge: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 7.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = item.coverUri,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)),
        )
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(item.title, color = AppText, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (item.artist.isNotBlank()) {
                Text(item.artist, color = Subtle, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (showServiceBadge && item.service != null) {
            Box(Modifier.padding(start = 8.dp)) {
                ServiceInlineIcon(service = item.service, size = 16.dp)
            }
        }
    }
}

@Composable
private fun DayHeader(dayMs: Long?) {
    Text(
        dayLabel(dayMs),
        color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 6.dp),
    )
}

@Composable
private fun Pill(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (selected) AppText else ChipIdle)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    ) {
        Text(
            label,
            color = if (selected) Color.Black else AppText,
            fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1,
        )
    }
}

/**
 * One context of the list: its cover, its count, its type and creators, and the round chevron
 * that expands it in place. The row itself opens the context, as in the official app.
 */
@Composable
private fun GroupRow(group: RecentGroup, expanded: Boolean, onToggle: () -> Unit, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val artist = group.context.kind == MediaKind.ARTIST
    val rotation by animateFloatAsState(if (expanded) 180f else 0f, label = "recentChevron")
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        RecentCover(group.context, 56.dp)
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            // A context the server could not name (a withdrawn album) still reads: its count is
            // the only thing left to title the row with, and Spotify then drops the subtitle
            // line instead of repeating the count there.
            val count = countLabel(group.count, group.saved)
            Text(
                group.context.title.ifBlank { count },
                color = AppText, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (group.context.title.isNotBlank()) {
                Text(
                    groupSubtitle(group),
                    color = Subtle, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            Modifier.padding(start = 8.dp).size(28.dp).clip(CircleShape)
                .border(1.dp, ChevronRing, CircleShape)
                .clickable(onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Filled.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.recents_collapse else R.string.recents_expand,
                ),
                tint = AppText,
                modifier = Modifier.size(18.dp).rotate(rotation),
            )
        }
    }
}

/** A play of an expanded context: tapping it plays that track with the context as its queue. */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun PlayRow(item: RecentItem, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().clickable(onClick = onClick)
            .padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
    ) {
        GlideImage(
            transition = CrossFade,
            model = item.images.best(300)?.url.orEmpty(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(40.dp).clip(RoundedCornerShape(3.dp)),
        )
        Column(Modifier.padding(start = 12.dp).weight(1f)) {
            Text(item.title, color = AppText, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            item.subtitle?.let {
                Text(it, color = Subtle, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * The context's artwork. Artists are round, everything else is a square with the page's corners;
 * Liked Songs carries the heart badge Spotify draws over its cover.
 */
@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RecentCover(context: RecentItem, size: Dp) {
    Box(Modifier.size(size)) {
        GlideImage(
            transition = CrossFade,
            model = context.images.best(300)?.url.orEmpty(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(size).clip(
                if (context.kind == MediaKind.ARTIST) CircleShape else RoundedCornerShape(4.dp),
            ),
        )
        if (context.uri == LIKED_URI || context.kind == MediaKind.COLLECTION) {
            Box(
                Modifier.align(Alignment.BottomStart).size(22.dp).clip(RoundedCornerShape(6.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF8E7CFF), Color(0xFFC9B8FF)))),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = stringResource(R.string.collection_liked_songs_title),
                    tint = AppText,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
    }
}

/** "[N] titres lus • [Type] • [creators]", with Spotify's own wording for saved rows. */
@Composable
private fun groupSubtitle(group: RecentGroup): String {
    val parts = buildList {
        add(countLabel(group.count, group.saved))
        add(group.context.typeLabel?.takeIf { it.isNotBlank() } ?: kindLabel(group.context.kind))
        // Liked Songs and artists show no creator line on Spotify's own rows.
        if (!group.saved && group.context.kind != MediaKind.ARTIST) group.context.subtitle?.let { add(it) }
    }
    return parts.filter { it.isNotBlank() }.joinToString(" • ")
}

@Composable
private fun countLabel(count: Int, saved: Boolean): String = when {
    saved && count == 1 -> stringResource(R.string.recents_saved_one)
    saved -> stringResource(R.string.recents_saved_many, count)
    count == 1 -> stringResource(R.string.recents_played_one)
    else -> stringResource(R.string.recents_played_many, count)
}

@Composable
private fun dayLabel(dayMs: Long?): String {
    if (dayMs == null) return ""
    val date = Instant.ofEpochMilli(dayMs).atZone(ZoneId.systemDefault()).toLocalDate()
    val today = LocalDate.now()
    return when (date) {
        today -> stringResource(R.string.recents_today)
        today.minusDays(1) -> stringResource(R.string.recents_yesterday)
        // Older days print as the official page does: day and short month, in the phone's language.
        else -> {
            val activeLocale = androidx.core.os.ConfigurationCompat.getLocales(androidx.compose.ui.platform.LocalConfiguration.current)[0]
                ?: androidx.compose.ui.text.intl.Locale.current.platformLocale
            date.format(DateTimeFormatter.ofPattern("d MMM", activeLocale))
        }
    }
}

@Composable
private fun kindLabel(kind: MediaKind): String = when (kind) {
    MediaKind.PLAYLIST -> stringResource(R.string.assisted_curation_search_playlist)
    MediaKind.ALBUM -> stringResource(R.string.album_type_album)
    MediaKind.ARTIST -> stringResource(R.string.artist_subtitle)
    MediaKind.SHOW -> stringResource(R.string.ad_category_title_podcasts)
    MediaKind.EPISODE -> stringResource(R.string.your_episodes_title)
    else -> ""
}

/** The uri a play row hands the player: episodes are queued by id, tracks by their own uri. */
private fun playUri(item: RecentItem): String =
    if (item.kind == MediaKind.EPISODE) "episode:" + item.uri.substringAfterLast(':') else item.uri

/**
 * Opens the context the row stands for. Liked Songs and Your Episodes are collections with their
 * own pages, the rest go to their playlist, album, artist or show page; a lone track (a row with
 * no context) plays.
 */
private fun openContext(context: RecentItem, navController: NavController) {
    val id = context.uri.substringAfterLast(':')
    when {
        context.uri == LIKED_URI || context.kind == MediaKind.COLLECTION -> navController.navigate(Routes.Liked.route)
        context.uri == YOUR_EPISODES_URI -> navController.navigate(Routes.Episodes.route)
        context.kind == MediaKind.PLAYLIST -> navController.navigate(playlistRoute(id, context.title))
        context.kind == MediaKind.ALBUM -> navController.navigate(albumRoute(context.title, context.subtitle.orEmpty(), id))
        context.kind == MediaKind.ARTIST -> navController.navigate(artistRoute(context.title, id))
        context.kind == MediaKind.SHOW -> navController.navigate(showRoute(id, context.title))
        context.kind == MediaKind.TRACK || context.kind == MediaKind.EPISODE ->
            SongPlayer.playSong(playUri(context), contextUri = null)
        else -> Unit
    }
}
