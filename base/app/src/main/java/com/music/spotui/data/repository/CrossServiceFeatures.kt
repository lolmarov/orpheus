package com.music.spotui.data.repository

import android.content.Context
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.ai.AiDjSessionManager
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.isYtmKey
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

/**
 * Coordinates cross-service search navigation from track menus ("Найти клип / открыть в YT Music",
 * "Найти в Spotify") into [com.music.spotui.ui.screens.HubSearchScreen].
 */
object CrossServiceSearchBridge {
    data class CrossSearchRequest(
        val query: String,
        val preferredService: ServiceSource,
        val id: Long = 0L,
    )

    private val nextId = AtomicLong(0L)
    private val pending = AtomicReference<CrossSearchRequest?>(null)
    /** Preferred service of the request just consumed, waiting for its one search. */
    private val consumedPreferred = AtomicReference<ServiceSource?>(null)
    private val _pendingRevision = MutableStateFlow(0L)
    val pendingRevision: StateFlow<Long> = _pendingRevision

    @Volatile
    var lastConsumedRequestId: Long = 0L
        private set

    @Volatile
    var preferredServiceForSession: ServiceSource? = null
        private set

    fun requestSearch(query: String, preferredService: ServiceSource): Long? {
        val clean = query.trim()
        if (clean.isBlank()) return null
        val id = nextId.incrementAndGet()
        consumedPreferred.set(null)
        preferredServiceForSession = preferredService
        pending.set(CrossSearchRequest(clean, preferredService, id = id))
        _pendingRevision.value = id
        return id
    }

    fun hasPendingSearch(): Boolean = pending.get() != null

    fun peekPendingSearchId(): Long? = pending.get()?.id

    fun consumePendingSearch(): CrossSearchRequest? {
        val request = pending.getAndSet(null) ?: return null
        lastConsumedRequestId = request.id
        preferredServiceForSession = null
        consumedPreferred.set(request.preferredService)
        return request
    }

    /** Consumes the pending request only if its ID matches [expectedId]. */
    fun consumePendingSearchIf(expectedId: Long): CrossSearchRequest? {
        while (true) {
            val cur = pending.get() ?: return null
            if (cur.id != expectedId) return null
            if (pending.compareAndSet(cur, null)) {
                lastConsumedRequestId = cur.id
                preferredServiceForSession = null
                consumedPreferred.set(cur.preferredService)
                return cur
            }
        }
    }

    /** The cross-service preference applies to one search only, then it is forgotten. */
    fun takePreferredServiceForSearch(): ServiceSource? = consumedPreferred.getAndSet(null)

    /** The preference still waiting to be used, without consuming it (cache scope lookup). */
    fun peekPreferredServiceForSearch(): ServiceSource? = consumedPreferred.get() ?: preferredServiceForSession

    fun clearPreference() {
        preferredServiceForSession = null
        consumedPreferred.set(null)
    }

    internal fun resetForTests() {
        pending.set(null)
        consumedPreferred.set(null)
        preferredServiceForSession = null
        lastConsumedRequestId = 0L
        _pendingRevision.value = 0L
    }
}

/**
 * Pure JVM-testable builder for "Общий микс любимых (Spotify + YT Music)":
 * independently shuffles both liked collections, deduplicates identical `(title, primaryArtist)`
 * tracks, and interleaves Spotify & YT Music entries.
 */
object CombinedLikedMixBuilder {
    fun build(
        spotifyTracks: List<DualTrackItem>,
        ytmTracks: List<DualTrackItem>,
        random: Random = Random.Default,
        limit: Int = 80,
    ): List<DualTrackItem> {
        val sp = spotifyTracks.filter { it.id.isNotBlank() }.shuffled(random)
        val yt = ytmTracks.filter { it.id.isNotBlank() }.shuffled(random)
        val seen = HashSet<String>()
        val out = ArrayList<DualTrackItem>(minOf(limit, sp.size + yt.size))

        fun tryAdd(item: DualTrackItem): Boolean {
            val normTitle = TrackMatcher.normalizeTitle(item.title)
            val normArtist = TrackMatcher.normalizeArtists(item.artist).firstOrNull().orEmpty()
            val key = if (normTitle.isNotBlank() && normArtist.isNotBlank()) {
                "$normTitle|$normArtist"
            } else {
                "${item.service.name}:${item.id}"
            }
            if (!seen.add(key)) return false
            out += item
            return true
        }

        var iSp = 0
        var iYt = 0
        var pickSpotify = true
        while (out.size < limit && (iSp < sp.size || iYt < yt.size)) {
            if (pickSpotify) {
                while (iSp < sp.size && !tryAdd(sp[iSp++])) { /* skip duplicate */ }
            } else {
                while (iYt < yt.size && !tryAdd(yt[iYt++])) { /* skip duplicate */ }
            }
            pickSpotify = !pickSpotify
            if (iSp >= sp.size && pickSpotify) pickSpotify = false
            if (iYt >= yt.size && !pickSpotify) pickSpotify = true
        }
        return out
    }
}

data class PlaylistTransferProgress(
    val processed: Int,
    val total: Int,
    val matched: Int,
)

data class PlaylistTransferResult(
    val createdUri: String?,
    val totalCount: Int,
    val matchedCount: Int,
    val unmatchedTitles: List<String>,
)

/**
 * Pure JVM-testable playlist transfer engine using [TrackMatcher] to match each source track
 * against the target service and populate a newly created playlist in the original order.
 */
object PlaylistTransferEngine {
    suspend fun transfer(
        tracks: List<MatchableTrack>,
        targetTitle: String,
        searchTarget: suspend (String) -> List<MatchableTrack>,
        createAndPopulate: suspend (title: String, matchedIds: List<String>) -> String?,
        onProgress: (PlaylistTransferProgress) -> Unit = {},
    ): PlaylistTransferResult = coroutineScope {
        val total = tracks.size
        if (total == 0) {
            return@coroutineScope PlaylistTransferResult(null, 0, 0, emptyList())
        }
        val gate = Semaphore(4)
        val processed = AtomicInteger(0)
        val matchedCounter = AtomicInteger(0)

        val perTrack = tracks.mapIndexed { idx, source ->
            async {
                gate.withPermit {
                    val primaryArtist = source.artist.substringBefore(",").trim()
                    val query = "${source.title} $primaryArtist".trim()
                    val matchedId = if (query.isNotBlank()) {
                        val candidates = runCatching { searchTarget(query) }.getOrDefault(emptyList())
                        TrackMatcher.findBestMatch(source, candidates)?.id?.takeIf { it.isNotBlank() }
                    } else null
                    val doneCount = processed.incrementAndGet()
                    val curMatched = if (matchedId != null) matchedCounter.incrementAndGet() else matchedCounter.get()
                    onProgress(PlaylistTransferProgress(doneCount, total, curMatched))
                    idx to (source to matchedId)
                }
            }
        }.awaitAll().sortedBy { it.first }

        val matchedIds = perTrack.mapNotNull { it.second.second }.distinct()
        val unmatchedTitles = perTrack.filter { it.second.second == null }.map { it.second.first.title }
        if (matchedIds.isEmpty()) {
            return@coroutineScope PlaylistTransferResult(null, total, 0, unmatchedTitles)
        }
        val createdUri = createAndPopulate(targetTitle.trim().ifBlank { "Orpheus Mix" }, matchedIds)
        PlaylistTransferResult(
            createdUri = createdUri,
            totalCount = total,
            matchedCount = matchedIds.size,
            unmatchedTitles = unmatchedTitles,
        )
    }
}

/**
 * Android entry point for "Общий микс любимых (Spotify + YT Music)".
 */
object CrossServiceFeatures {
    suspend fun startCombinedLikedMix(context: Context): Result<Int> = withContext(Dispatchers.IO) {
        val status = AccountRepository.status.value
        val online = !NetworkMonitor.isInitialized || NetworkMonitor.online.value

        val spDef = async {
            if (!status.spotifyConnected) return@async emptyList()
            val onlineTracks = if (online && MyspotiRuntime.api.ready.value) {
                runCatching {
                    MyspotiRuntime.api.library.likedTracks(0, 60).items.map { item ->
                        val t = item.track
                        val id = t.uri.substringAfterLast(':')
                        val artist = t.artists.joinToString(", ") { it.name }
                        DualTrackItem(
                            id = id,
                            uri = t.uri,
                            title = t.name,
                            artist = artist,
                            album = t.album?.name.orEmpty(),
                            coverUri = t.album?.images?.best(200)?.url.orEmpty(),
                            durationMs = t.durationMs,
                            service = ServiceSource.SPOTIFY,
                            playUrl = SongPlayer.buildSpotifyPlayQuery(id, t.name, artist),
                            explicit = t.explicit,
                        )
                    }
                }.getOrDefault(emptyList())
            } else emptyList()
            onlineTracks.ifEmpty {
                OfflineStore.snapshotTracks()
                    .filter { !it.isEpisode && !isYtmKey(it.trackId) }
                    .take(60)
                    .map { dl ->
                        DualTrackItem(
                            id = dl.trackId,
                            uri = "spotify:track:${dl.trackId}",
                            title = dl.title,
                            artist = dl.artist,
                            album = dl.album,
                            coverUri = dl.coverUrl,
                            durationMs = dl.durationMs,
                            service = ServiceSource.SPOTIFY,
                            playUrl = "spotify:track:${dl.trackId}",
                        )
                    }
            }
        }

        val ytDef = async {
            if (!status.ytmConnected) return@async emptyList()
            val onlineTracks = if (online) {
                runCatching {
                    YtmSessionManager.library.likedTracks(0, 60).items.map { t ->
                        val vid = t.uri.substringAfterLast(':')
                        val uri = "ytmusic:track:$vid"
                        DualTrackItem(
                            id = vid,
                            uri = uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            coverUri = app.myspoti.api.resolveYtmCoverUri(t.images.best(200)?.url.orEmpty(), uri),
                            durationMs = t.durationMs,
                            service = ServiceSource.YTM,
                            playUrl = uri,
                            explicit = t.explicit,
                        )
                    }
                }.getOrDefault(emptyList())
            } else emptyList()
            onlineTracks.ifEmpty {
                OfflineStore.snapshotTracks()
                    .filter { isYtmKey(it.trackId) }
                    .take(60)
                    .map { dl ->
                        val vid = dl.trackId.removePrefix("ytm:")
                        val uri = "ytmusic:track:$vid"
                        DualTrackItem(
                            id = vid,
                            uri = uri,
                            title = dl.title,
                            artist = dl.artist,
                            album = dl.album,
                            coverUri = app.myspoti.api.resolveYtmCoverUri(dl.coverUrl, uri),
                            durationMs = dl.durationMs,
                            service = ServiceSource.YTM,
                            playUrl = uri,
                        )
                    }
            }
        }

        val mix = CombinedLikedMixBuilder.build(spDef.await(), ytDef.await())
        if (mix.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("Нет доступных любимых треков для общего микса"))
        }
        val started = withContext(Dispatchers.Main) {
            AiDjSessionManager.startStaticMixSession("Общий микс любимых", mix)
        }
        if (started) Result.success(mix.size)
        else Result.failure(IllegalStateException("Не удалось запустить общий микс"))
    }
}
