package com.music.spotui.data.repository

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.myspoti.api.MediaKind
import app.myspoti.api.SearchResults
import app.myspoti.api.best
import app.myspoti.api.bestCoverUrl
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmSearchBundle
import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.DoubleLikePref
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class DualCardItem(
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val coverUri: String,
    val service: ServiceSource,
    val kind: MediaKind,
    val artist: String = "",
)

data class ServiceSearchBucket(
    val tracks: List<DualTrackItem> = emptyList(),
    val videos: List<VideoClipItem> = emptyList(),
    val playlists: List<DualCardItem> = emptyList(),
    val artists: List<DualCardItem> = emptyList(),
    val albums: List<DualCardItem> = emptyList(),
) {
    val isEmpty: Boolean
        get() = tracks.isEmpty() && videos.isEmpty() && playlists.isEmpty() && artists.isEmpty() && albums.isEmpty()
}

data class DualSearchResult(
    val spotifyConnected: Boolean = false,
    val ytmConnected: Boolean = false,
    val spotify: ServiceSearchBucket = ServiceSearchBucket(),
    val ytm: ServiceSearchBucket = ServiceSearchBucket(),
    val spotifyFailed: Boolean = false,
    val ytmFailed: Boolean = false,
    val query: String = "",
    val spotifyPending: Boolean = false,
    val ytmPending: Boolean = false,
) {
    val isComplete: Boolean
        get() = !spotifyPending && !ytmPending

    val hasFailure: Boolean
        get() = (spotifyConnected && spotifyFailed) || (ytmConnected && ytmFailed)

    /**
     * Only cache results when every active service finished and succeeded with non-empty data, so
     * progressive partial emissions, network failures, or transient empty answers never stick.
     */
    val isCacheable: Boolean
        get() {
            if (!isComplete) return false
            if (hasFailure) return false
            if (spotifyConnected && spotify.isEmpty) return false
            if (ytmConnected && ytm.isEmpty) return false
            return !spotify.isEmpty || !ytm.isEmpty
        }
}

/**
 * Pure JVM-testable executor for dual-source search and live query suggestions.
 * Uses a single YouTube Music `search` request (tracks + videos + albums + artists + playlists)
 * and preserves per-service failure flags instead of conflating failures with empty results.
 */
class DualSearchExecutor(
    private val spotifyReady: () -> Boolean,
    private val spotifySearch: suspend (String, Int) -> SearchResults,
    private val ytmSearch: suspend (String, Int) -> YtmSearchBundle,
    private val spotifySuggestions: suspend (String, Int) -> List<String>,
    private val ytmSuggestions: suspend (String, Int) -> List<String>,
    private val buildPlayQuery: (String, String, String) -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val ytmFilteredSearch: (suspend (String, Int, YtmSearchFilter) -> YtmSearchBundle)? = null,
    private val awaitSpotifyReady: suspend (Long) -> Boolean = { spotifyReady() },
    private val ytmFilteredSearchFlow: ((String, Int, YtmSearchFilter) -> kotlinx.coroutines.flow.Flow<app.myspoti.ytmusic.YtmSearchBundleProgress>)? = null,
) {
    private companion object {
        const val SPOTIFY_READY_WAIT_MS = 4_000L
    }

    private fun mapSpotifyBucket(spRes: SearchResults?): ServiceSearchBucket = if (spRes != null) {
        ServiceSearchBucket(
            tracks = spRes.tracks.items.map { t ->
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
                    playUrl = buildPlayQuery(id, t.name, artist),
                    explicit = t.explicit,
                )
            },
            playlists = spRes.playlists.items.map { pl ->
                DualCardItem(
                    id = pl.uri.substringAfterLast(':'),
                    uri = pl.uri,
                    title = pl.name,
                    subtitle = pl.owner?.takeIf { it.isNotBlank() } ?: "Spotify",
                    coverUri = pl.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.SPOTIFY,
                    kind = MediaKind.PLAYLIST,
                )
            },
            artists = spRes.artists.items.map { a ->
                DualCardItem(
                    id = a.uri.substringAfterLast(':'),
                    uri = a.uri,
                    title = a.name,
                    subtitle = "Исполнитель",
                    coverUri = a.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.SPOTIFY,
                    kind = MediaKind.ARTIST,
                )
            },
            albums = spRes.albums.items.map { al ->
                val artist = al.artists.joinToString(", ") { it.name }
                DualCardItem(
                    id = al.uri.substringAfterLast(':'),
                    uri = al.uri,
                    title = al.name,
                    subtitle = artist.ifBlank { "Альбом" },
                    coverUri = al.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.SPOTIFY,
                    kind = MediaKind.ALBUM,
                    artist = artist,
                )
            },
        )
    } else ServiceSearchBucket()

    private fun mapYtmBucket(ytBundle: YtmSearchBundle?): ServiceSearchBucket = if (ytBundle != null) {
        val ytRes = ytBundle.results
        ServiceSearchBucket(
            tracks = ytRes.tracks.items.map { t ->
                val vid = t.uri.substringAfterLast(':')
                val artist = t.artists.joinToString(", ") { it.name }
                DualTrackItem(
                    id = vid,
                    uri = t.uri,
                    title = t.name,
                    artist = artist,
                    album = t.album?.name.orEmpty(),
                    coverUri = t.bestCoverUrl(),
                    durationMs = t.durationMs,
                    service = ServiceSource.YTM,
                    playUrl = t.uri,
                    explicit = t.explicit,
                )
            },
            videos = ytBundle.videos.map { v ->
                VideoClipItem(
                    videoId = v.videoId,
                    title = v.title,
                    subtitle = v.subtitle,
                    thumbnailUrl = v.thumbnailUrl,
                    durationText = v.durationText.orEmpty(),
                    service = ServiceSource.YTM,
                )
            },
            playlists = ytRes.playlists.items.map { pl ->
                val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                DualCardItem(
                    id = cleanId,
                    uri = "ytmusic:playlist:$cleanId",
                    title = pl.name,
                    subtitle = pl.owner?.takeIf { it.isNotBlank() } ?: "YouTube Music",
                    coverUri = pl.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    kind = MediaKind.PLAYLIST,
                )
            },
            artists = ytRes.artists.items.map { a ->
                DualCardItem(
                    id = a.uri.substringAfterLast(':'),
                    uri = a.uri,
                    title = a.name,
                    subtitle = "Исполнитель",
                    coverUri = a.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    kind = MediaKind.ARTIST,
                )
            },
            albums = ytRes.albums.items.map { al ->
                val artist = al.artists.joinToString(", ") { it.name }
                DualCardItem(
                    id = al.uri.substringAfterLast(':'),
                    uri = al.uri,
                    title = al.name,
                    subtitle = artist.ifBlank { "Альбом" },
                    coverUri = al.images.best(200)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    kind = MediaKind.ALBUM,
                    artist = artist,
                )
            },
        )
    } else ServiceSearchBucket()

    /** Progressive search emitting the first useful service/branch immediately without caching partial states. */
    fun searchFlow(
        query: String,
        includeSpotify: Boolean,
        includeYtm: Boolean,
        ytmFilter: YtmSearchFilter = YtmSearchFilter.ALL,
        requestId: Long = 0L,
        onEvent: ((stage: String, metrics: Map<String, String>) -> Unit)? = null,
    ): kotlinx.coroutines.flow.Flow<DualSearchResult> = kotlinx.coroutines.flow.channelFlow {
        val q = query.trim()
        if (q.isBlank()) {
            send(DualSearchResult(spotifyConnected = includeSpotify, ytmConnected = includeYtm, query = q))
            return@channelFlow
        }
        val emitMutex = Mutex()
        var spPending = includeSpotify
        var ytPending = includeYtm
        var spFailed = false
        var ytFailed = false
        var spBucket = ServiceSearchBucket()
        var ytBucket = ServiceSearchBucket()
        fun snapshot() = DualSearchResult(
            spotifyConnected = includeSpotify,
            ytmConnected = includeYtm,
            spotify = spBucket,
            ytm = ytBucket,
            spotifyFailed = spFailed,
            ytmFailed = ytFailed,
            query = q,
            spotifyPending = spPending,
            ytmPending = ytPending,
        )
        suspend fun updateAndEmit(mutate: () -> Unit): DualSearchResult =
            emitMutex.withLock {
                mutate()
                val next = snapshot()
                if (!next.spotify.isEmpty || !next.ytm.isEmpty || next.isComplete) send(next)
                next
            }
        val spJob = if (includeSpotify) launch(ioDispatcher) {
            val t0 = System.nanoTime()
            val ready = spotifyReady() || awaitSpotifyReady(SPOTIFY_READY_WAIT_MS)
            onEvent?.invoke("sp_ready_wait", mapOf("reqId" to requestId.toString(), "dtMs" to ((System.nanoTime() - t0) / 1_000_000L).toString(), "ready" to ready.toString()))
            val outcome = if (!ready) {
                Result.failure(IllegalStateException("Spotify not ready"))
            } else {
                runCatching { spotifySearch(q, 15) }
            }
            val dt = (System.nanoTime() - t0) / 1_000_000L
            val next = updateAndEmit {
                spPending = false
                if (outcome.isSuccess) {
                    spBucket = mapSpotifyBucket(outcome.getOrNull())
                } else {
                    spFailed = true
                }
            }
            onEvent?.invoke("sp_done", mapOf("reqId" to requestId.toString(), "dtMs" to dt.toString(), "ok" to outcome.isSuccess.toString(), "tracks" to next.spotify.tracks.size.toString()))
        } else null
        val ytJob = if (includeYtm) launch(ioDispatcher) {
            val t0 = System.nanoTime()
            try {
                val flow = ytmFilteredSearchFlow?.invoke(q, 15, ytmFilter)
                if (flow != null) {
                    flow.collect { prog ->
                        val next = updateAndEmit {
                            ytBucket = mapYtmBucket(prog.bundle)
                            ytPending = !prog.isComplete
                        }
                        val dt = (System.nanoTime() - t0) / 1_000_000L
                        onEvent?.invoke(
                            if (prog.isComplete) "yt_done" else "yt_partial",
                            mapOf("reqId" to requestId.toString(), "dtMs" to dt.toString(), "branch" to prog.branch, "tracks" to next.ytm.tracks.size.toString(), "videos" to next.ytm.videos.size.toString()),
                        )
                    }
                    emitMutex.withLock {
                        if (ytPending) {
                            ytPending = false
                            val next = snapshot()
                            if (!next.ytm.isEmpty || !next.spotify.isEmpty || next.isComplete) send(next)
                        }
                    }
                } else {
                    val bundle = ytmFilteredSearch?.invoke(q, 15, ytmFilter) ?: ytmSearch(q, 15)
                    val dt = (System.nanoTime() - t0) / 1_000_000L
                    val next = updateAndEmit {
                        ytPending = false
                        ytBucket = mapYtmBucket(bundle)
                    }
                    onEvent?.invoke("yt_done", mapOf("reqId" to requestId.toString(), "dtMs" to dt.toString(), "ok" to "true", "tracks" to next.ytm.tracks.size.toString(), "videos" to next.ytm.videos.size.toString()))
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Throwable) {
                val dt = (System.nanoTime() - t0) / 1_000_000L
                updateAndEmit {
                    ytPending = false
                    ytFailed = true
                }
                onEvent?.invoke("yt_done", mapOf("reqId" to requestId.toString(), "dtMs" to dt.toString(), "ok" to "false"))
            }
        } else null
        spJob?.join()
        ytJob?.join()
    }

    suspend fun search(
        query: String,
        includeSpotify: Boolean,
        includeYtm: Boolean,
        ytmFilter: YtmSearchFilter = YtmSearchFilter.ALL,
    ): DualSearchResult {
        val q = query.trim()
        val ytActive = includeYtm
        if (q.isBlank()) {
            return DualSearchResult(spotifyConnected = includeSpotify, ytmConnected = ytActive)
        }
        return withContext(ioDispatcher) {
            coroutineScope {
                val spDef = if (includeSpotify) {
                    async {
                        if (!spotifyReady() && !awaitSpotifyReady(SPOTIFY_READY_WAIT_MS)) {
                            Result.failure(IllegalStateException("Spotify not ready"))
                        } else {
                            runCatching { spotifySearch(q, 15) }
                        }
                    }
                } else null
                val ytDef = if (ytActive) {
                    async { runCatching { ytmFilteredSearch?.invoke(q, 15, ytmFilter) ?: ytmSearch(q, 15) } }
                } else null

                val spOutcome = spDef?.await()
                val ytOutcome = ytDef?.await()
                val spRes = spOutcome?.getOrNull()
                val ytBundle = ytOutcome?.getOrNull()

                val spBucket = if (spRes != null) {
                    ServiceSearchBucket(
                        tracks = spRes.tracks.items.map { t ->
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
                                playUrl = buildPlayQuery(id, t.name, artist),
                                explicit = t.explicit,
                            )
                        },
                        playlists = spRes.playlists.items.map { pl ->
                            DualCardItem(
                                id = pl.uri.substringAfterLast(':'),
                                uri = pl.uri,
                                title = pl.name,
                                subtitle = pl.owner?.takeIf { it.isNotBlank() } ?: "Spotify",
                                coverUri = pl.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.SPOTIFY,
                                kind = MediaKind.PLAYLIST,
                            )
                        },
                        artists = spRes.artists.items.map { a ->
                            DualCardItem(
                                id = a.uri.substringAfterLast(':'),
                                uri = a.uri,
                                title = a.name,
                                subtitle = "Исполнитель",
                                coverUri = a.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.SPOTIFY,
                                kind = MediaKind.ARTIST,
                            )
                        },
                        albums = spRes.albums.items.map { al ->
                            val artist = al.artists.joinToString(", ") { it.name }
                            DualCardItem(
                                id = al.uri.substringAfterLast(':'),
                                uri = al.uri,
                                title = al.name,
                                subtitle = artist.ifBlank { "Альбом" },
                                coverUri = al.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.SPOTIFY,
                                kind = MediaKind.ALBUM,
                                artist = artist,
                            )
                        },
                    )
                } else ServiceSearchBucket()

                val ytBucket = if (ytBundle != null) {
                    val ytRes = ytBundle.results
                    ServiceSearchBucket(
                        tracks = ytRes.tracks.items.map { t ->
                            val vid = t.uri.substringAfterLast(':')
                            val artist = t.artists.joinToString(", ") { it.name }
                            DualTrackItem(
                                id = vid,
                                uri = t.uri,
                                title = t.name,
                                artist = artist,
                                album = t.album?.name.orEmpty(),
                                coverUri = t.bestCoverUrl(),
                                durationMs = t.durationMs,
                                service = ServiceSource.YTM,
                                playUrl = t.uri,
                                explicit = t.explicit,
                            )
                        },
                        videos = ytBundle.videos.map { v ->
                            VideoClipItem(
                                videoId = v.videoId,
                                title = v.title,
                                subtitle = v.subtitle,
                                thumbnailUrl = v.thumbnailUrl,
                                durationText = v.durationText.orEmpty(),
                                service = ServiceSource.YTM,
                            )
                        },
                        playlists = ytRes.playlists.items.map { pl ->
                            val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                            DualCardItem(
                                id = cleanId,
                                uri = "ytmusic:playlist:$cleanId",
                                title = pl.name,
                                subtitle = pl.owner?.takeIf { it.isNotBlank() } ?: "YouTube Music",
                                coverUri = pl.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.YTM,
                                kind = MediaKind.PLAYLIST,
                            )
                        },
                        artists = ytRes.artists.items.map { a ->
                            DualCardItem(
                                id = a.uri.substringAfterLast(':'),
                                uri = a.uri,
                                title = a.name,
                                subtitle = "Исполнитель",
                                coverUri = a.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.YTM,
                                kind = MediaKind.ARTIST,
                            )
                        },
                        albums = ytRes.albums.items.map { al ->
                            val artist = al.artists.joinToString(", ") { it.name }
                            DualCardItem(
                                id = al.uri.substringAfterLast(':'),
                                uri = al.uri,
                                title = al.name,
                                subtitle = artist.ifBlank { "Альбом" },
                                coverUri = al.images.best(200)?.url.orEmpty(),
                                service = ServiceSource.YTM,
                                kind = MediaKind.ALBUM,
                                artist = artist,
                            )
                        },
                    )
                } else ServiceSearchBucket()

                DualSearchResult(
                    spotifyConnected = includeSpotify,
                    ytmConnected = ytActive,
                    spotify = mapSpotifyBucket(spRes),
                    ytm = mapYtmBucket(ytBundle),
                    spotifyFailed = spOutcome?.isFailure == true,
                    ytmFailed = ytOutcome?.isFailure == true,
                    query = q,
                )
            }
        }
    }

    suspend fun suggestions(
        query: String,
        limit: Int = 8,
        includeSpotify: Boolean,
        includeYtm: Boolean,
    ): List<String> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val spActive = includeSpotify && spotifyReady()
        val ytActive = includeYtm
        if (!spActive && !ytActive) return emptyList()
        return withContext(ioDispatcher) {
            coroutineScope {
                val spDef = if (spActive) {
                    async { runCatching { spotifySuggestions(q, limit) }.getOrDefault(emptyList()) }
                } else null
                val ytDef = if (ytActive) {
                    async { runCatching { ytmSuggestions(q, limit) }.getOrDefault(emptyList()) }
                } else null
                val spList = spDef?.await().orEmpty()
                val ytList = ytDef?.await().orEmpty()
                val merged = ArrayList<String>(spList.size + ytList.size)
                val max = maxOf(spList.size, ytList.size)
                for (i in 0 until max) {
                    if (i < ytList.size) merged += ytList[i]
                    if (i < spList.size) merged += spList[i]
                }
                merged.asSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() && !it.equals(q, ignoreCase = true) }
                    .distinctBy { it.lowercase() }
                    .take(limit)
                    .toList()
            }
        }
    }
}

data class ServicePlaylistItem(
    val id: String,
    val name: String,
    val trackCount: Int,
    val coverUri: String,
    val service: ServiceSource,
)

/**
 * Unified dual-catalog domain service across Spotify and YouTube Music:
 * - Grouped dual-source search
 * - Service-scoped playlist loading and saving
 * - Explicit hold-to-Double-Like (`TrackMatcher` + `DoubleLikePref`)
 */
object DualCatalogService {
    private val scope get() = MyspotiRuntime.scope
    private val main by lazy { Handler(Looper.getMainLooper()) }

    private val doubleLikeEngine = DoubleLikeEngine(
        likeSpotify = { trackId, liked ->
            SongPlayer.setTrackSavedConfirmed(trackId, liked)
        },
        // Engine passes the matched YTM candidate's own metadata for partner writes (2.03).
        likeYtm = { videoId, title, artist, durationMs, liked ->
            setYtmTrackLikedAwait(videoId, title, artist, durationMs, liked)
        },
        fetchSpotifyTrack = { trackId ->
            val t = runCatching { MyspotiRuntime.api.catalog.track("spotify:track:$trackId") }.getOrNull()
                ?: return@DoubleLikeEngine null
            MatchableTrack(
                id = trackId,
                title = t.name,
                artist = t.artists.joinToString(", ") { it.name },
                album = t.album?.name.orEmpty(),
                durationMs = t.durationMs,
            )
        },
        fetchYtmTrack = { videoId ->
            val t = runCatching { YtmSessionManager.metadata.track("ytmusic:track:$videoId") }.getOrNull()
                ?: return@DoubleLikeEngine null
            MatchableTrack(
                id = videoId,
                title = t.name,
                artist = t.artists.joinToString(", ") { it.name },
                album = t.album?.name.orEmpty(),
                durationMs = t.durationMs,
            )
        },
        searchSpotify = { query -> searchMatchableTracks(ServiceSource.SPOTIFY, query) },
        searchYtm = { query -> searchMatchableTracks(ServiceSource.YTM, query) },
    )

    internal suspend fun searchMatchableTracks(service: ServiceSource, query: String): List<MatchableTrack> = when (service) {
        ServiceSource.SPOTIFY -> {
            if (!MyspotiRuntime.api.ready.value) emptyList()
            else runCatching { MyspotiRuntime.api.search.tracks(query, 0, 12).items }
                .getOrDefault(emptyList())
                .map { t ->
                    MatchableTrack(
                        id = t.uri.substringAfterLast(':'),
                        title = t.name,
                        artist = t.artists.joinToString(", ") { it.name },
                        album = t.album?.name.orEmpty(),
                        durationMs = t.durationMs,
                    )
                }
        }
        ServiceSource.YTM -> {
            runCatching { YtmSessionManager.metadata.tracks(query, 0, 12).items }
                .getOrDefault(emptyList())
                .map { t ->
                    MatchableTrack(
                        id = t.uri.substringAfterLast(':'),
                        title = t.name,
                        artist = t.artists.joinToString(", ") { it.name },
                        album = t.album?.name.orEmpty(),
                        durationMs = t.durationMs,
                    )
                }
        }
    }

    fun serviceOf(song: SongsModel): ServiceSource =
        if (song.url.startsWith("ytmusic:") || song.spotifyTrackId.startsWith("ytm:")) ServiceSource.YTM
        else ServiceSource.SPOTIFY

    fun trackIdOf(song: SongsModel): String = when (serviceOf(song)) {
        ServiceSource.YTM -> song.url
            .removePrefix("ytmusic:track:")
            .removePrefix("ytmusic:video:")
            .substringBefore('|')
            .ifBlank { song.spotifyTrackId.removePrefix("ytm:") }
        ServiceSource.SPOTIFY -> song.spotifyTrackId
    }

    fun dualUriOf(song: SongsModel): String {
        val id = trackIdOf(song)
        return when (serviceOf(song)) {
            ServiceSource.YTM -> if (id.isNotBlank()) "ytmusic:track:$id" else ""
            ServiceSource.SPOTIFY -> if (id.isNotBlank()) "spotify:track:$id" else ""
        }
    }

    fun toSongsModel(track: DualTrackItem): SongsModel = when (track.service) {
        ServiceSource.SPOTIFY -> SongsModel(
            id = track.uri.hashCode() and 0x7fffffff,
            title = track.title,
            album = track.album,
            singer = track.artist,
            coverUri = track.coverUri,
            url = track.playUrl.ifBlank { SongPlayer.buildSpotifyPlayQuery(track.id, track.title, track.artist) },
            spotifyTrackId = track.id,
            explicit = track.explicit,
            durationMs = track.durationMs.toInt(),
        )
        ServiceSource.YTM -> SongsModel(
            id = "ytm:${track.id}".hashCode() and 0x7fffffff,
            title = track.title,
            album = track.album,
            singer = track.artist,
            coverUri = app.myspoti.api.resolveYtmCoverUri(track.coverUri, track.uri.ifBlank { "ytmusic:track:${track.id}" }),
            url = "ytmusic:track:${track.id}",
            spotifyTrackId = "",
            explicit = track.explicit,
            durationMs = track.durationMs.toInt(),
        )
    }

    fun toDualTrack(song: SongsModel): DualTrackItem {
        val svc = serviceOf(song)
        val id = trackIdOf(song)
        val uri = dualUriOf(song)
        return DualTrackItem(
            id = id,
            uri = uri,
            title = song.title,
            artist = song.singer,
            album = song.album,
            coverUri = if (svc == ServiceSource.YTM) app.myspoti.api.resolveYtmCoverUri(song.coverUri, uri) else song.coverUri,
            durationMs = song.durationMs.toLong(),
            service = svc,
            playUrl = song.url.ifBlank { uri },
            explicit = song.explicit,
        )
    }

    fun isDualTrackLiked(track: DualTrackItem): Boolean {
        val uri = if (track.service == ServiceSource.YTM) "ytmusic:track:${track.id}" else "spotify:track:${track.id}"
        return SongPlayer.library[uri] == true
    }

    private val searchExecutor = DualSearchExecutor(
        spotifyReady = { MyspotiRuntime.api.ready.value },
        spotifySearch = { q, limit -> MyspotiRuntime.api.search.all(q, limit = limit) },
        ytmSearch = { q, limit -> YtmSessionManager.metadata.searchAll(q, limit = limit) },
        spotifySuggestions = { q, limit -> MyspotiRuntime.api.search.suggestions(q, limit) },
        ytmSuggestions = { q, limit -> YtmSessionManager.metadata.suggestions(q, limit) },
        buildPlayQuery = { id, title, artist -> SongPlayer.buildSpotifyPlayQuery(id, title, artist) },
        ytmFilteredSearch = { q, limit, filter -> YtmSessionManager.metadata.searchAll(q, limit = limit, filter = filter) },
        awaitSpotifyReady = { timeoutMs -> withTimeoutOrNull(timeoutMs) { MyspotiRuntime.api.ready.first { it } } == true },
        ytmFilteredSearchFlow = { q, limit, filter ->
            YtmSessionManager.metadata.searchAllFlow(q, limit = limit, filter = filter) { stage, dtMs, ok, items, videos ->
                Logbook.event(
                    category = "search",
                    stage = stage,
                    metrics = mapOf(
                        "dtMs" to dtMs.toString(),
                        "ok" to ok.toString(),
                        "items" to items.toString(),
                        "videos" to videos.toString(),
                    ),
                )
            }
        },
    )

    fun searchFlow(
        query: String,
        includeSpotify: Boolean? = null,
        includeYtm: Boolean? = null,
        ytmFilter: YtmSearchFilter = YtmSearchFilter.ALL,
        requestId: Long = 0L,
    ): kotlinx.coroutines.flow.Flow<DualSearchResult> {
        val status = AccountRepository.status.value
        val spUse = includeSpotify ?: status.spotifyConnected
        val ytUse = includeYtm ?: status.ytmConnected
        return searchExecutor.searchFlow(query, includeSpotify = spUse, includeYtm = ytUse, ytmFilter = ytmFilter, requestId = requestId) { stage, metrics ->
            Logbook.event(category = "search", stage = stage, transitionId = requestId, metrics = metrics)
        }
    }

    suspend fun search(
        query: String,
        includeSpotify: Boolean? = null,
        includeYtm: Boolean? = null,
        ytmFilter: YtmSearchFilter = YtmSearchFilter.ALL,
    ): DualSearchResult {
        val status = AccountRepository.status.value
        val spUse = includeSpotify ?: status.spotifyConnected
        val ytUse = includeYtm ?: status.ytmConnected
        return searchExecutor.search(query, includeSpotify = spUse, includeYtm = ytUse, ytmFilter = ytmFilter)
    }

    suspend fun suggestions(
        query: String,
        limit: Int = 8,
        includeSpotify: Boolean? = null,
        includeYtm: Boolean? = null,
    ): List<String> {
        val status = AccountRepository.status.value
        val spUse = includeSpotify ?: (status.spotifyConnected && MyspotiRuntime.api.ready.value)
        val ytUse = includeYtm ?: status.ytmConnected
        return searchExecutor.suggestions(query, limit = limit, includeSpotify = spUse, includeYtm = ytUse)
    }

    fun isDoubleLikeEligible(): Boolean {
        val st = AccountRepository.status.value
        return DoubleLikePolicy.canTriggerDoubleLike(
            doubleLikeEnabled = DoubleLikePref.on,
            spotifyConnected = st.spotifyConnected,
            ytmConnected = st.ytmConnected,
        )
    }

    fun resolveNowPlayingRequest(song: SongsModel, currentlyLiked: Boolean): DoubleLikeRequest? {
        val localYtmVid = if (LocalPlayer.active.value && !SongPlayer.routing) {
            LocalPlayer.ytmVideoIdOf(LocalPlayer.current())
        } else null
        val npUri = SongPlayer.nowPlaying.value.uri
        val service: ServiceSource
        val trackId: String
        when {
            localYtmVid != null -> {
                service = ServiceSource.YTM
                trackId = localYtmVid
            }
            song.url.startsWith("ytmusic:track:") -> {
                service = ServiceSource.YTM
                trackId = song.url.removePrefix("ytmusic:track:").substringBefore('|')
            }
            npUri.startsWith("ytmusic:track:") -> {
                service = ServiceSource.YTM
                trackId = npUri.removePrefix("ytmusic:track:").substringBefore('|')
            }
            else -> {
                service = ServiceSource.SPOTIFY
                trackId = song.spotifyTrackId
                    .ifBlank { SongPlayer.currentTrackId }
                    .ifBlank { npUri.removePrefix("spotify:track:").takeIf { npUri.startsWith("spotify:track:") }.orEmpty() }
            }
        }
        val cleanId = DoubleLikePolicy.cleanTrackId(service, trackId)
        if (cleanId.isBlank()) return null
        val durMs = song.durationMs.toLong().takeIf { it > 0L } ?: SongPlayer.getDuration().coerceAtLeast(0L)
        return DoubleLikeRequest(
            service = service,
            trackId = cleanId,
            title = song.title,
            artist = song.singer,
            album = song.album,
            durationMs = durMs,
            currentlyLiked = currentlyLiked,
        )
    }

    /**
     * Likes or unlikes a track ONLY in its native service. Short taps never trigger cross-service
     * Double Like, regardless of [DoubleLikePref.on].
     */
    fun toggleSingleLike(
        service: ServiceSource,
        id: String,
        title: String,
        artist: String,
        durationMs: Long,
        liked: Boolean,
    ) {
        val cleanId = DoubleLikePolicy.cleanTrackId(service, id)
        if (cleanId.isBlank()) return
        when (service) {
            ServiceSource.SPOTIFY -> SongPlayer.setTrackSaved(cleanId, liked)
            ServiceSource.YTM -> setYtmTrackLiked(cleanId, title, artist, durationMs, liked)
        }
    }

    fun toggleTrackLike(
        service: ServiceSource,
        id: String,
        title: String,
        artist: String,
        durationMs: Long,
        liked: Boolean,
    ) = toggleSingleLike(service, id, title, artist, durationMs, liked)

    /**
     * Explicit hold-to-double-like / dual-unlike entry point.
     */
    suspend fun performDoubleLike(request: DoubleLikeRequest): DoubleLikePhase = withContext(Dispatchers.IO) {
        val phase = doubleLikeEngine.performDoubleLike(request)
        Logbook.log("double-like(${request.service}): '${request.title}' -> $phase")
        phase
    }

    internal suspend fun setYtmTrackLikedAwait(
        videoId: String,
        title: String = "",
        artist: String = "",
        durationMs: Long = 0L,
        liked: Boolean,
        performLike: suspend (String, Boolean) -> Unit = { id, on ->
            if (on) YtmSessionManager.library.like(id)
            else YtmSessionManager.library.removeLike(id)
        },
        postMain: (() -> Unit) -> Unit = { block -> main.post(block) },
        recordTelemetry: (videoId: String, artist: String, title: String, liked: Boolean) -> Unit = { id, art, t, on ->
            com.music.spotui.ai.PlaybackTelemetry.onExplicitLike(id, art, t, on)
        },
    ): Boolean {
        val cleanId = DoubleLikePolicy.cleanTrackId(ServiceSource.YTM, videoId)
        if (cleanId.isBlank()) return false
        val epoch = YtmSessionManager.sessionEpoch
        if (!YtmSessionManager.signedIn.value) return false
        val uri = "ytmusic:track:$cleanId"
        val hadPriorKey = java.util.concurrent.atomic.AtomicBoolean(false)
        val priorSaved = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)
        postMain {
            if (YtmSessionManager.isCurrentEpoch(epoch) && YtmSessionManager.signedIn.value) {
                hadPriorKey.set(SongPlayer.library.containsKey(uri))
                priorSaved.set(SongPlayer.library[uri])
                SongPlayer.library[uri] = liked
                if (SongPlayer.nowPlaying.value.uri == uri || LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) == cleanId) {
                    SongPlayer.updateCurrentLikeVisual(liked)
                }
            }
        }
        val ok = runCatching {
            performLike(cleanId, liked)
        }.onFailure {
            Logbook.log("ytmusic: like($cleanId, $liked) failed: ${it.message}")
        }.isSuccess
        if (!YtmSessionManager.isCurrentEpoch(epoch) || !YtmSessionManager.signedIn.value) return false
        if (ok) {
            recordTelemetry(cleanId, artist, title, liked)
        } else {
            postMain {
                if (YtmSessionManager.isCurrentEpoch(epoch) && YtmSessionManager.signedIn.value) {
                    val saved = priorSaved.get()
                    if (hadPriorKey.get() && saved != null) {
                        SongPlayer.library[uri] = saved
                    } else {
                        SongPlayer.library.remove(uri)
                    }
                    if (SongPlayer.nowPlaying.value.uri == uri || LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) == cleanId) {
                        SongPlayer.updateCurrentLikeVisual(saved ?: false)
                    }
                }
            }
        }
        return ok
    }

    fun setYtmTrackLiked(
        videoId: String,
        title: String = "",
        artist: String = "",
        durationMs: Long = 0L,
        liked: Boolean,
    ) {
        val cleanId = DoubleLikePolicy.cleanTrackId(ServiceSource.YTM, videoId)
        if (cleanId.isBlank()) return
        scope.launch(Dispatchers.IO) {
            setYtmTrackLikedAwait(cleanId, title, artist, durationMs, liked)
        }
    }

    suspend fun loadPlaylistsForService(service: ServiceSource): List<ServicePlaylistItem> = withContext(Dispatchers.IO) {
        when (service) {
            ServiceSource.SPOTIFY -> runCatching { EditablePlaylists.loadWithCovers() }
                .getOrDefault(emptyList())
                .map { ServicePlaylistItem(it.id, it.name, it.trackCount, it.imageUrl.orEmpty(), ServiceSource.SPOTIFY) }
            ServiceSource.YTM -> runCatching { YtmSessionManager.library.playlists() }
                .getOrDefault(emptyList())
                .filterNot { it.uri.endsWith(":LM") }
                .map { pl ->
                    val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                    ServicePlaylistItem(cleanId, pl.name, pl.trackCount, pl.images.best(160)?.url.orEmpty(), ServiceSource.YTM)
                }
        }
    }

    fun addTrackToServicePlaylist(
        context: Context,
        service: ServiceSource,
        playlistId: String,
        song: SongsModel,
        onDone: (Boolean) -> Unit,
    ) {
        val trackId = trackIdOf(song)
        if (playlistId.isBlank() || trackId.isBlank()) {
            onDone(false)
            return
        }
        when (service) {
            ServiceSource.SPOTIFY -> SpotifySync.addTrackToPlaylist(context, playlistId, trackId, onDone)
            ServiceSource.YTM -> scope.launch(Dispatchers.IO) {
                val epoch = YtmSessionManager.sessionEpoch
                if (!YtmSessionManager.signedIn.value) {
                    withContext(Dispatchers.Main) { onDone(false) }
                    return@launch
                }
                val ok = runCatching { YtmSessionManager.library.addToPlaylist(playlistId, trackId) }.isSuccess
                val valid = ok && YtmSessionManager.isCurrentEpoch(epoch) && YtmSessionManager.signedIn.value
                withContext(Dispatchers.Main) { onDone(valid) }
            }
        }
    }
}
