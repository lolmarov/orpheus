package com.music.spotui.ai

import app.myspoti.api.MediaKind
import app.myspoti.api.TimeRange
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.automix.TrackAnalysis
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.api.Api
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MatchableTrack
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.TrackMatcher
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.IOException
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Provenance of a candidate track collected during Stage 2 retrieval.
 */
enum class CandidateSource {
    ANCHOR_RESOLVED,
    ALBUM_MINED,
    PLAYLIST_MINED,
    CHART_MINED,
    RECOMMENDED,
    RELATED_ARTIST,
    RADIO,
    YTM_SUPERMIX,
    YTM_UP_NEXT,
    SEARCH_TRACK,
    TASTE_ISLAND_SEED,
}

/**
 * Provenance of a candidate's popularity signal so heuristics never masquerade as real listener stats.
 */
enum class PopularitySource(val reliabilityRank: Int) {
    LISTENBRAINZ(4),
    CATALOG_RANK(3),
    EDITORIAL_SINGLE(2),
    HEURISTIC(1),
    UNKNOWN(0),
}

/**
 * Lightweight cached audio profile derived from `:automix` [TrackAnalysis].
 */
data class TrackAudioProfile(
    val bpm: Double,
    val loudnessDb: Double,
    val meanVocalRisk: Float,
    val steady: Boolean = true,
)

fun TrackAnalysis.toAudioProfile(): TrackAudioProfile {
    val meanVocal = if (barVocalRisk.isEmpty()) 0.5f else {
        var sum = 0.0
        for (v in barVocalRisk) sum += v
        (sum / barVocalRisk.size).toFloat().coerceIn(0f, 1f)
    }
    return TrackAudioProfile(
        bpm = bpm,
        loudnessDb = loudnessDb,
        meanVocalRisk = meanVocal,
        steady = steady,
    )
}

/**
 * Per-source pagination cursor persisted across waves (`DJ.md` §3, §4).
 */
data class SourceCursor(
    val sourceKey: String,
    val nextOffset: Int = 0,
    val seenPageFingerprints: Set<String> = emptySet(),
    val exhausted: Boolean = false,
    val lastErrorTransient: Boolean = false,
)

/**
 * Persisted cursor & confirmed release snapshot across waves of a session.
 */
data class RetrievalCursorState(
    val sources: Map<String, SourceCursor> = emptyMap(),
    val confirmedReleaseIds: Set<String> = emptySet(),
)

/**
 * Stage 2 / Stage 3 candidate item enriched with source provenance, release/disc/pos evidence,
 * version kind, background/ambient cues, popularity provenance, alternative IDs, and audio profile.
 */
data class CandidateTrack(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUri: String = "",
    val durationMs: Long = 0L,
    val service: ServiceSource,
    val playUrl: String,
    val explicit: Boolean = false,
    val sourceKind: CandidateSource = CandidateSource.SEARCH_TRACK,
    val playlistPosition: Int? = null,
    val popularityScore: Double = 0.5,
    val sourceQuery: String = "",
    val tags: List<String> = emptyList(),
    val audioProfile: TrackAudioProfile? = null,
    val isResolvedAnchor: Boolean = false,
    val playable: Boolean = true,
    val releaseId: String = "",
    val discNumber: Int? = null,
    val trackPosition: Int? = null,
    val versionKind: TrackVersionKind = TrackVersionKind.ORIGINAL,
    val isBackgroundCue: Boolean? = null,
    val isOpeningOrEnding: Boolean = false,
    val originalReleaseYear: Int? = null,
    val reissueYear: Int? = null,
    val hasVocals: Boolean? = null,
    val isrc: String? = null,
    val recordingMbid: String? = null,
    val popularitySource: PopularitySource = PopularitySource.UNKNOWN,
    val popularitySignal: Double? = null,
    val focusScore: Double? = null,
    val liked: Boolean = false,
    val alternativeIds: Set<String> = emptySet(),
    val isConfirmedOfficialRelease: Boolean = false,
    val isOfflineAvailable: Boolean = false,
) {
    fun effectivePopularity(): Double? = popularitySignal

    fun toDualTrackItem(): DualTrackItem = DualTrackItem(
        id = id,
        uri = uri,
        title = title,
        artist = artist,
        album = album,
        coverUri = coverUri,
        durationMs = durationMs,
        service = service,
        playUrl = playUrl,
        explicit = explicit,
    )

    fun toMatchableTrack(): MatchableTrack = MatchableTrack(
        id = id,
        title = title,
        artist = artist,
        album = album,
        durationMs = durationMs,
    )
}

data class RetrievalResult(
    val candidates: List<CandidateTrack>,
    val resolvedAnchorsCount: Int,
    val minedPlaylistsCount: Int,
    val cursorState: RetrievalCursorState = RetrievalCursorState(),
    val confirmedReleaseIds: Set<String> = emptySet(),
    val hadTransientError: Boolean = false,
    val failedServices: Set<ServiceSource> = emptySet(),
)

/**
 * Abstract catalog seam for Stage 2 global retrieval across Spotify and YouTube Music.
 * Implemented by [DefaultCatalogGateway] in production and faked in unit tests.
 */
interface CatalogGateway {
    suspend fun searchPlaylists(query: String, limit: Int = 4): List<DualCardItem>
    suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int = 25): List<CandidateTrack>
    suspend fun playlistTracksPage(
        playlistUri: String,
        service: ServiceSource,
        offset: Int = 0,
        limit: Int = 25,
    ): List<CandidateTrack> = if (offset == 0) playlistTracks(playlistUri, service, limit) else emptyList()

    suspend fun searchAlbums(query: String, limit: Int = 4): List<DualCardItem> = emptyList()
    suspend fun albumTracks(albumUri: String, service: ServiceSource, limit: Int = 40): List<CandidateTrack> = emptyList()
    suspend fun albumTracksPage(
        albumUri: String,
        service: ServiceSource,
        offset: Int = 0,
        limit: Int = 40,
    ): List<CandidateTrack> = if (offset == 0) albumTracks(albumUri, service, limit) else emptyList()

    suspend fun searchTracks(query: String, limit: Int = 12): List<CandidateTrack>
    suspend fun searchTracksPage(
        query: String,
        offset: Int = 0,
        limit: Int = 12,
    ): List<CandidateTrack> = if (offset == 0) searchTracks(query, limit) else emptyList()

    suspend fun chartTracks(limit: Int = 25): List<CandidateTrack> = emptyList()
    suspend fun recommendedForPlaylist(
        playlistUri: String,
        limit: Int = 20,
        skipTrackUris: List<String> = emptyList(),
    ): List<CandidateTrack> = emptyList()
    suspend fun relatedArtistTracks(artistQuery: String, limit: Int = 12): List<CandidateTrack> = emptyList()
    suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int = 15): List<CandidateTrack> = emptyList()
    suspend fun ytmSupermixTracks(limit: Int = 25): List<CandidateTrack> = emptyList()
    suspend fun ytmUpNextTracks(videoId: String, limit: Int = 15): List<CandidateTrack> = emptyList()
    suspend fun offlineTracks(limit: Int = 60): List<CandidateTrack> = emptyList()

    /**
     * Instant in-memory playable candidates (cached Spotify liked tracks, YTM quick picks, etc.)
     * with zero network I/O so Open Flow can start without waiting on external catalogs.
     */
    suspend fun cachedPlayableTracks(limit: Int = 60): List<CandidateTrack> = emptyList()

    suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = LibraryTasteSnapshot()
}

/**
 * Production [CatalogGateway] talking to Spotify (`MyspotiRuntime.api`) and YouTube Music
 * (`YtmSessionManager`) in parallel, respecting whichever service(s) are connected.
 */
class DefaultCatalogGateway : CatalogGateway {
    private val featSearchPattern = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    private fun spotifyConnected(): Boolean =
        AccountRepository.status.value.spotifyConnected && MyspotiRuntime.api.ready.value

    private fun ytmConnected(): Boolean =
        AccountRepository.status.value.ytmConnected && YtmSessionManager.signedIn.value

    private fun spotifyPlayUrl(id: String, title: String, artist: String): String {
        val searchText = listOf(title.replace(featSearchPattern, "").trim(), artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        return if (id.isBlank()) searchText else "spotify:track:$id|$searchText"
    }

    private fun Track.toCandidate(
        service: ServiceSource,
        sourceKind: CandidateSource,
        position: Int? = null,
        popularity: Double = 0.50,
        popularitySignal: Double? = null,
        popularitySource: PopularitySource = PopularitySource.UNKNOWN,
        sourceQuery: String = "",
        releaseId: String = "",
        discNumber: Int? = null,
        trackPosition: Int? = null,
    ): CandidateTrack {
        val id = uri.substringAfterLast(':')
        val artistLine = artists.joinToString(", ") { it.name }
        val cover = album?.images?.best(300)?.url
            ?: album?.images?.firstOrNull()?.url
            ?: images.best(300)?.url
            ?: images.firstOrNull()?.url.orEmpty()
        val resolvedRelease = releaseId.ifBlank { album?.uri.orEmpty() }
        val facts = app.myspoti.api.TrackFactsCache.get(uri)
        return CandidateTrack(
            id = id,
            uri = uri,
            title = name,
            artist = artistLine,
            album = album?.name.orEmpty(),
            coverUri = cover,
            durationMs = durationMs,
            service = service,
            playUrl = if (service == ServiceSource.SPOTIFY) spotifyPlayUrl(id, name, artistLine) else uri,
            explicit = explicit,
            sourceKind = sourceKind,
            playlistPosition = position,
            popularityScore = facts?.popularity ?: popularity,
            sourceQuery = sourceQuery,
            playable = playable,
            releaseId = resolvedRelease,
            discNumber = facts?.disc ?: discNumber,
            trackPosition = facts?.position ?: trackPosition,
            versionKind = inferVersionKind(name, album?.name.orEmpty()),
            popularitySource = if (facts?.popularity != null) PopularitySource.CATALOG_RANK else popularitySource,
            popularitySignal = facts?.popularity ?: popularitySignal,
            originalReleaseYear = facts?.originalYear,
            hasVocals = facts?.hasVocals,
            isBackgroundCue = facts?.backgroundCue,
            recordingMbid = facts?.recordingMbid,
        )
    }

    override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> = coroutineScope {
        val spDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.search.playlists(query, 0, limit).items }.getOrDefault(emptyList())
                    .map { pl ->
                        DualCardItem(
                            id = pl.uri.substringAfterLast(':'),
                            uri = pl.uri,
                            title = pl.name,
                            subtitle = pl.owner.orEmpty(),
                            coverUri = pl.images.best(200)?.url.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                            kind = MediaKind.PLAYLIST,
                        )
                    }
            }
        } else null

        val ytmDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.metadata.playlists(query, 0, limit).items }.getOrDefault(emptyList())
                    .map { pl ->
                        val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                        DualCardItem(
                            id = cleanId,
                            uri = "ytmusic:playlist:$cleanId",
                            title = pl.name,
                            subtitle = pl.owner.orEmpty(),
                            coverUri = pl.images.best(200)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                            kind = MediaKind.PLAYLIST,
                        )
                    }
            }
        } else null

        val sp = spDef?.await().orEmpty()
        val yt = ytmDef?.await().orEmpty()
        val out = ArrayList<DualCardItem>(sp.size + yt.size)
        val maxLen = max(sp.size, yt.size)
        for (i in 0 until maxLen) {
            if (i < sp.size) out += sp[i]
            if (i < yt.size) out += yt[i]
        }
        out
    }

    override suspend fun playlistTracks(
        playlistUri: String,
        service: ServiceSource,
        limit: Int,
    ): List<CandidateTrack> = playlistTracksPage(playlistUri, service, 0, limit)

    override suspend fun playlistTracksPage(
        playlistUri: String,
        service: ServiceSource,
        offset: Int,
        limit: Int,
    ): List<CandidateTrack> {
        val rawTracks = when (service) {
            ServiceSource.SPOTIFY -> if (spotifyConnected()) {
                MyspotiRuntime.api.playlists.tracks(playlistUri, offset, limit).items
            } else emptyList()
            ServiceSource.YTM -> if (ytmConnected()) {
                YtmSessionManager.library.playlistTracks(playlistUri, offset, limit).items
            } else emptyList()
        }
        return rawTracks.mapIndexed { idx, t ->
            val pop = (0.82 - (offset + idx) * 0.01).coerceIn(0.45, 0.85)
            t.toCandidate(
                service = service,
                sourceKind = CandidateSource.PLAYLIST_MINED,
                position = offset + idx,
                popularity = pop,
                popularitySignal = null,
                popularitySource = PopularitySource.HEURISTIC,
            )
        }
    }

    override suspend fun searchAlbums(query: String, limit: Int): List<DualCardItem> = coroutineScope {
        val spDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.search.albums(query, 0, limit).items }.getOrDefault(emptyList())
                    .map { alb ->
                        DualCardItem(
                            id = alb.uri.substringAfterLast(':'),
                            uri = alb.uri,
                            title = alb.name,
                            subtitle = alb.artists.joinToString(", ") { it.name },
                            coverUri = alb.images.best(200)?.url.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                            kind = MediaKind.ALBUM,
                        )
                    }
            }
        } else null

        val ytmDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.metadata.albums(query, 0, limit).items }.getOrDefault(emptyList())
                    .map { alb ->
                        val cleanId = alb.uri.substringAfterLast(':')
                        DualCardItem(
                            id = cleanId,
                            uri = if (alb.uri.startsWith("ytmusic:")) alb.uri else "ytmusic:album:$cleanId",
                            title = alb.name,
                            subtitle = alb.artists.joinToString(", ") { it.name },
                            coverUri = alb.images.best(200)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                            kind = MediaKind.ALBUM,
                        )
                    }
            }
        } else null

        val sp = spDef?.await().orEmpty()
        val yt = ytmDef?.await().orEmpty()
        val out = ArrayList<DualCardItem>(sp.size + yt.size)
        val maxLen = max(sp.size, yt.size)
        for (i in 0 until maxLen) {
            if (i < sp.size) out += sp[i]
            if (i < yt.size) out += yt[i]
        }
        out
    }

    override suspend fun albumTracks(
        albumUri: String,
        service: ServiceSource,
        limit: Int,
    ): List<CandidateTrack> = albumTracksPage(albumUri, service, 0, limit)

    override suspend fun albumTracksPage(
        albumUri: String,
        service: ServiceSource,
        offset: Int,
        limit: Int,
    ): List<CandidateTrack> {
        val rawTracks = when (service) {
            ServiceSource.SPOTIFY -> if (spotifyConnected()) {
                MyspotiRuntime.api.catalog.albumTracks(albumUri, offset, limit).items
            } else emptyList()
            ServiceSource.YTM -> if (ytmConnected()) {
                YtmSessionManager.metadata.albumTracks(albumUri, offset, limit).items
            } else emptyList()
        }
        // Track position in an album does NOT imply popularity (`DJ.md`: no 0.88 - idx * 0.005 decay!).
        return rawTracks.mapIndexed { idx, t ->
            t.toCandidate(
                service = service,
                sourceKind = CandidateSource.ALBUM_MINED,
                position = offset + idx,
                popularity = 0.50,
                popularitySignal = null,
                popularitySource = PopularitySource.UNKNOWN,
                releaseId = albumUri,
                discNumber = 1,
                trackPosition = offset + idx + 1,
            )
        }
    }

    override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> =
        searchTracksPage(query, 0, limit)

    override suspend fun searchTracksPage(query: String, offset: Int, limit: Int): List<CandidateTrack> = coroutineScope {
        val spDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.search.tracks(query, offset, limit).items }.getOrDefault(emptyList())
                    .mapIndexed { idx, t ->
                        val pop = (0.65 - idx * 0.04).coerceIn(0.20, 0.70)
                        t.toCandidate(
                            service = ServiceSource.SPOTIFY,
                            sourceKind = CandidateSource.SEARCH_TRACK,
                            position = offset + idx,
                            popularity = pop,
                            popularitySignal = null,
                            popularitySource = PopularitySource.HEURISTIC,
                            sourceQuery = query,
                        )
                    }
            }
        } else null
        val ytmDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.metadata.tracks(query, offset, limit).items }.getOrDefault(emptyList())
                    .mapIndexed { idx, t ->
                        val pop = (0.62 - idx * 0.04).coerceIn(0.20, 0.68)
                        t.toCandidate(
                            service = ServiceSource.YTM,
                            sourceKind = CandidateSource.SEARCH_TRACK,
                            position = offset + idx,
                            popularity = pop,
                            popularitySignal = null,
                            popularitySource = PopularitySource.HEURISTIC,
                            sourceQuery = query,
                        )
                    }
            }
        } else null
        spDef?.await().orEmpty() + ytmDef?.await().orEmpty()
    }

    override suspend fun chartTracks(limit: Int): List<CandidateTrack> {
        val explore = DualHomeRepository.exploreState.value
        val spCharts = explore.spotifyCharts.take(limit).map { ct ->
            val pop = (0.95 - (ct.rank - 1) * 0.015).coerceIn(0.65, 0.95)
            CandidateTrack(
                id = ct.track.id,
                uri = ct.track.uri,
                title = ct.track.title,
                artist = ct.track.artist,
                album = ct.track.album,
                coverUri = ct.track.coverUri,
                durationMs = ct.track.durationMs,
                service = ServiceSource.SPOTIFY,
                playUrl = ct.track.playUrl,
                explicit = ct.track.explicit,
                sourceKind = CandidateSource.CHART_MINED,
                playlistPosition = ct.rank - 1,
                popularityScore = pop,
                popularitySignal = pop,
                popularitySource = PopularitySource.CATALOG_RANK,
            )
        }
        val ytCharts = explore.ytmCharts.take(limit).map { ct ->
            val pop = (0.93 - (ct.rank - 1) * 0.015).coerceIn(0.65, 0.93)
            CandidateTrack(
                id = ct.track.id,
                uri = ct.track.uri,
                title = ct.track.title,
                artist = ct.track.artist,
                album = ct.track.album,
                coverUri = ct.track.coverUri,
                durationMs = ct.track.durationMs,
                service = ServiceSource.YTM,
                playUrl = ct.track.playUrl,
                explicit = ct.track.explicit,
                sourceKind = CandidateSource.CHART_MINED,
                playlistPosition = ct.rank - 1,
                popularityScore = pop,
                popularitySignal = pop,
                popularitySource = PopularitySource.CATALOG_RANK,
            )
        }
        if (spCharts.isNotEmpty() || ytCharts.isNotEmpty()) return spCharts + ytCharts

        if (!ytmConnected()) return emptyList()
        return runCatching { YtmSessionManager.library.explore().charts }.getOrDefault(emptyList())
            .take(limit)
            .mapIndexed { idx, t ->
                val pop = (0.92 - idx * 0.015).coerceIn(0.65, 0.92)
                t.toCandidate(
                    service = ServiceSource.YTM,
                    sourceKind = CandidateSource.CHART_MINED,
                    position = idx,
                    popularity = pop,
                    popularitySignal = pop,
                    popularitySource = PopularitySource.CATALOG_RANK,
                )
            }
    }

    override suspend fun recommendedForPlaylist(
        playlistUri: String,
        limit: Int,
        skipTrackUris: List<String>,
    ): List<CandidateTrack> {
        if (!spotifyConnected() || !playlistUri.startsWith("spotify:playlist:")) return emptyList()
        return runCatching {
            MyspotiRuntime.api.playlists.recommended(playlistUri, limit, skipTrackUris)
        }.getOrDefault(emptyList()).mapIndexed { idx, t ->
            t.toCandidate(
                service = ServiceSource.SPOTIFY,
                sourceKind = CandidateSource.RECOMMENDED,
                position = idx,
                popularity = (0.76 - idx * 0.012).coerceIn(0.50, 0.80),
                popularitySource = PopularitySource.HEURISTIC,
            )
        }
    }

    override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> = coroutineScope {
        val clean = artistQuery.trim()
        if (clean.isEmpty()) return@coroutineScope emptyList()

        if (spotifyConnected()) {
            val artist = runCatching {
                withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                    MyspotiRuntime.api.search.artists(clean, 0, 2).items.firstOrNull()
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (artist != null) {
                val related = runCatching {
                    withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                        MyspotiRuntime.api.catalog.relatedArtists(artist.uri)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                val out = related.take(3).map { rel ->
                    async {
                        runCatching {
                            withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                                MyspotiRuntime.api.catalog.artistTopTracks(rel.uri)
                            }
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                            .take(4)
                            .mapIndexed { idx, t ->
                                t.toCandidate(
                                    service = ServiceSource.SPOTIFY,
                                    sourceKind = CandidateSource.RELATED_ARTIST,
                                    position = idx,
                                    popularity = (0.78 - idx * 0.04).coerceIn(0.52, 0.80),
                                    popularitySource = PopularitySource.HEURISTIC,
                                )
                            }
                    }
                }.awaitAll().flatten()
                if (out.isNotEmpty()) return@coroutineScope out.take(limit)
            }
        }

        if (ytmConnected()) {
            val artist = runCatching {
                withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                    YtmSessionManager.metadata.artists(clean, 0, 2).items.firstOrNull()
                }
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            if (artist != null) {
                val related = runCatching {
                    withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                        YtmSessionManager.metadata.relatedArtists(artist.uri)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                val out = related.take(2).map { rel ->
                    async {
                        runCatching {
                            withTimeoutOrNull(NEIGHBOR_CALL_TIMEOUT_MS) {
                                YtmSessionManager.metadata.artistTopTracks(rel.uri)
                            }
                        }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                            .take(4)
                            .mapIndexed { idx, t ->
                                t.toCandidate(
                                    service = ServiceSource.YTM,
                                    sourceKind = CandidateSource.RELATED_ARTIST,
                                    position = idx,
                                    popularity = (0.74 - idx * 0.04).coerceIn(0.50, 0.76),
                                    popularitySource = PopularitySource.HEURISTIC,
                                )
                            }
                    }
                }.awaitAll().flatten()
                return@coroutineScope out.take(limit)
            }
        }
        emptyList()
    }

    override suspend fun trackRadio(
        trackUri: String,
        service: ServiceSource,
        limit: Int,
    ): List<CandidateTrack> {
        if (service != ServiceSource.SPOTIFY || !spotifyConnected()) return emptyList()
        val radioPlaylist = runCatching { MyspotiRuntime.api.extras.radio(trackUri) }.getOrNull() ?: return emptyList()
        return runCatching { MyspotiRuntime.api.playlists.tracks(radioPlaylist, 0, limit).items }
            .getOrDefault(emptyList())
            .mapIndexed { idx, t ->
                t.toCandidate(
                    service = ServiceSource.SPOTIFY,
                    sourceKind = CandidateSource.RADIO,
                    position = idx,
                    popularity = (0.75 - idx * 0.012).coerceIn(0.48, 0.78),
                    popularitySource = PopularitySource.HEURISTIC,
                )
            }
    }

    override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> {
        if (!ytmConnected()) return emptyList()
        val cachedHome = runCatching { DualHomeRepository.homeState.value }.getOrNull()
        val cachedSupermixUri = cachedHome?.let { state ->
            (state.ytmShelf + state.ytmShelves.flatMap { it.cards })
                .firstOrNull { card ->
                    card.kind == MediaKind.PLAYLIST &&
                        card.uri.isNotBlank() &&
                        card.title.lowercase(Locale.ROOT).let { "supermix" in it || "супермикс" in it }
                }?.uri
        }
        val uri = cachedSupermixUri ?: "ytmusic:playlist:RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY"
        val playlistItems = runCatching {
            withTimeoutOrNull(CATALOG_CALL_TIMEOUT_MS) {
                YtmSessionManager.library.playlistTracks(uri, 0, limit).items
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
        if (playlistItems.isNotEmpty()) {
            return playlistItems.take(limit).mapIndexed { idx, t ->
                t.toCandidate(
                    service = ServiceSource.YTM,
                    sourceKind = CandidateSource.YTM_SUPERMIX,
                    position = idx,
                    popularity = (0.74 - idx * 0.012).coerceIn(0.48, 0.76),
                    popularitySource = PopularitySource.HEURISTIC,
                )
            }
        }
        val cachedQuick = cachedHome?.ytmQuickPicks.orEmpty()
        if (cachedQuick.isNotEmpty()) {
            return cachedQuick.take(limit).mapIndexed { idx, t ->
                CandidateTrack(
                    id = t.id,
                    uri = t.uri,
                    title = t.title,
                    artist = t.artist,
                    album = t.album,
                    coverUri = t.coverUri,
                    durationMs = t.durationMs,
                    service = ServiceSource.YTM,
                    playUrl = t.playUrl.ifBlank { t.uri },
                    explicit = t.explicit,
                    sourceKind = CandidateSource.YTM_SUPERMIX,
                    playlistPosition = idx,
                    popularityScore = (0.74 - idx * 0.012).coerceIn(0.48, 0.76),
                    popularitySource = PopularitySource.HEURISTIC,
                    versionKind = inferVersionKind(t.title, t.album),
                )
            }
        }
        val home = runCatching {
            withTimeoutOrNull(CATALOG_CALL_TIMEOUT_MS) { YtmSessionManager.library.home() }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        val fallbackQuick = home?.quickPicks.orEmpty()
        return fallbackQuick.take(limit).mapIndexed { idx, t ->
            t.toCandidate(
                service = ServiceSource.YTM,
                sourceKind = CandidateSource.YTM_SUPERMIX,
                position = idx,
                popularity = (0.74 - idx * 0.012).coerceIn(0.48, 0.76),
                popularitySource = PopularitySource.HEURISTIC,
            )
        }
    }

    override suspend fun ytmUpNextTracks(videoId: String, limit: Int): List<CandidateTrack> {
        if (!ytmConnected() || videoId.isBlank()) return emptyList()
        val cleanId = videoId.removePrefix("ytmusic:track:").substringBefore('|')
        val nextJson = runCatching { YtmSessionManager.api.next(cleanId) }.getOrNull() ?: return emptyList()
        val panels = YtmParse.deep(nextJson, "playlistPanelVideoRenderer")
        val out = ArrayList<CandidateTrack>(min(limit, panels.size))
        for ((idx, r) in panels.withIndex()) {
            val vid = (r["videoId"] as? JsonPrimitive)?.contentOrNull ?: continue
            if (vid == cleanId) continue
            val title = YtmParse.text(r["title"] as? JsonObject) ?: continue
            val byline = r["longBylineText"] as? JsonObject
            val bylineRuns = (byline?.get("runs") as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val artist = bylineRuns.firstOrNull()?.let { (it["text"] as? JsonPrimitive)?.contentOrNull }.orEmpty()
            val durationMs = YtmParse.lengthMs(YtmParse.text(r["lengthText"] as? JsonObject)) ?: 0L
            val imgs = YtmParse.images(r["thumbnail"] as? JsonObject)
            val cover = imgs.best(300)?.url ?: imgs.firstOrNull()?.url.orEmpty()
            out += CandidateTrack(
                id = vid,
                uri = "ytmusic:track:$vid",
                title = title,
                artist = artist,
                coverUri = cover,
                durationMs = durationMs,
                service = ServiceSource.YTM,
                playUrl = "ytmusic:track:$vid",
                sourceKind = CandidateSource.YTM_UP_NEXT,
                playlistPosition = idx,
                popularityScore = (0.72 - idx * 0.015).coerceIn(0.45, 0.75),
                popularitySource = PopularitySource.HEURISTIC,
            )
            if (out.size >= limit) break
        }
        return out
    }

    override suspend fun offlineTracks(limit: Int): List<CandidateTrack> {
        return runCatching {
            OfflineStore.tracks.values
                .asSequence()
                .filter { OfflineStore.audioFile(it).isFile }
                .take(limit)
                .map { t ->
                    val isYtm = t.trackId.startsWith(YTM_PREFIX)
                    val cleanId = if (isYtm) t.trackId.removePrefix(YTM_PREFIX) else t.trackId
                    val service = if (isYtm) ServiceSource.YTM else ServiceSource.SPOTIFY
                    val uri = if (isYtm) "ytmusic:track:$cleanId" else "spotify:track:$cleanId"
                    CandidateTrack(
                        id = cleanId,
                        uri = uri,
                        title = t.title,
                        artist = t.artist,
                        album = t.album,
                        coverUri = OfflineStore.coverFile(t)?.toURI()?.toString().orEmpty(),
                        durationMs = t.durationMs,
                        service = service,
                        playUrl = uri,
                        sourceKind = CandidateSource.TASTE_ISLAND_SEED,
                        popularityScore = 0.78,
                        playable = true,
                        isOfflineAvailable = true,
                        versionKind = inferVersionKind(t.title, t.album),
                    )
                }
                .toList()
        }.getOrDefault(emptyList())
    }

    override suspend fun cachedPlayableTracks(limit: Int): List<CandidateTrack> {
        if (limit <= 0) return emptyList()
        val spCached = runCatching {
            if (!spotifyConnected()) return@runCatching emptyList()
            Api.LikedCache.tracks.orEmpty()
                .asSequence()
                .filter { it.playable && it.title.isNotBlank() }
                .mapNotNull { s ->
                    val id = s.spotifyTrackId.trim().ifBlank {
                        if (s.url.startsWith("spotify:track:")) {
                            s.url.removePrefix("spotify:track:").substringBefore('|').trim()
                        } else ""
                    }
                    if (id.isBlank() || ':' in id) return@mapNotNull null
                    val uri = "spotify:track:$id"
                    CandidateTrack(
                        id = id,
                        uri = uri,
                        title = s.title,
                        artist = s.singer,
                        album = s.album,
                        coverUri = s.coverUri,
                        durationMs = s.durationMs.toLong().coerceAtLeast(0L),
                        service = ServiceSource.SPOTIFY,
                        playUrl = spotifyPlayUrl(id, s.title, s.singer),
                        explicit = s.explicit,
                        sourceKind = CandidateSource.TASTE_ISLAND_SEED,
                        popularityScore = 0.72,
                        playable = true,
                        liked = true,
                        versionKind = inferVersionKind(s.title, s.album),
                    )
                }
                .take(limit)
                .toList()
        }.getOrDefault(emptyList())

        val ytmCached = runCatching {
            if (!ytmConnected()) return@runCatching emptyList()
            val home = DualHomeRepository.homeState.value
            val items = buildList {
                addAll(home.ytmQuickPicks)
                addAll(home.ytmChipQuickPicks)
                home.ytmShelves.forEach { addAll(it.tracks) }
                home.lastHistoryTrack?.takeIf { it.service == ServiceSource.YTM }?.let { add(it) }
            }
            items.asSequence()
                .filter { it.id.isNotBlank() && it.title.isNotBlank() }
                .distinctBy { it.uri }
                .map { t ->
                    val uri = t.uri.ifBlank { "ytmusic:track:${t.id}" }
                    CandidateTrack(
                        id = t.id,
                        uri = uri,
                        title = t.title,
                        artist = t.artist,
                        album = t.album,
                        coverUri = t.coverUri,
                        durationMs = t.durationMs,
                        service = ServiceSource.YTM,
                        playUrl = t.playUrl.ifBlank { uri },
                        explicit = t.explicit,
                        sourceKind = CandidateSource.TASTE_ISLAND_SEED,
                        popularityScore = 0.70,
                        playable = true,
                        versionKind = inferVersionKind(t.title, t.album),
                    )
                }
                .take(limit)
                .toList()
        }.getOrDefault(emptyList())

        if (spCached.isEmpty() && ytmCached.isEmpty()) return emptyList()
        val out = ArrayList<CandidateTrack>(min(limit, spCached.size + ytmCached.size))
        val seenUris = HashSet<String>()
        val maxLen = max(spCached.size, ytmCached.size)
        for (i in 0 until maxLen) {
            if (out.size >= limit) break
            if (i < spCached.size && seenUris.add(spCached[i].uri)) out += spCached[i]
            if (out.size >= limit) break
            if (i < ytmCached.size && seenUris.add(ytmCached[i].uri)) out += ytmCached[i]
        }
        return out
    }

    override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = coroutineScope {
        val spLikedDef = if (spotifyConnected()) {
            async {
                runCatching {
                    withTimeoutOrNull(LIBRARY_PART_TIMEOUT_MS) {
                        MyspotiRuntime.api.library.likedTracks(0, 50).items
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                    .map { s ->
                        val t = s.track
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            coverUri = t.album?.images?.best(300)?.url ?: t.album?.images?.firstOrNull()?.url.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                        )
                    }
            }
        } else null

        val spTopDef = if (spotifyConnected()) {
            async {
                runCatching {
                    withTimeoutOrNull(LIBRARY_PART_TIMEOUT_MS) {
                        MyspotiRuntime.api.users.top(TimeRange.LONG_TERM, 20)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            }
        } else null

        val spRecentsDef = if (spotifyConnected()) {
            async {
                runCatching {
                    withTimeoutOrNull(LIBRARY_PART_TIMEOUT_MS) {
                        MyspotiRuntime.api.recents.recentEntries(0, 20).items
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                    .mapNotNull { entry ->
                        val item = entry.item
                        if (item.kind != MediaKind.TRACK) return@mapNotNull null
                        TasteSeedTrack(
                            id = item.uri.substringAfterLast(':'),
                            uri = item.uri,
                            title = item.title,
                            artist = item.subtitle.orEmpty(),
                            coverUri = item.images.best(300)?.url ?: item.images.firstOrNull()?.url.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                        )
                    }
            }
        } else null

        val ytmLikedDef = if (ytmConnected()) {
            async {
                runCatching {
                    withTimeoutOrNull(LIBRARY_PART_TIMEOUT_MS) {
                        YtmSessionManager.library.likedTracks(0, 50).items
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                    .map { t ->
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            coverUri = t.album?.images?.best(300)?.url ?: t.images.best(300)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                        )
                    }
            }
        } else null

        val ytmHistDef = if (ytmConnected()) {
            async {
                runCatching {
                    withTimeoutOrNull(LIBRARY_PART_TIMEOUT_MS) {
                        YtmSessionManager.library.history(25)
                    }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull().orEmpty()
                    .map { t ->
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            coverUri = t.album?.images?.best(300)?.url ?: t.images.best(300)?.url.orEmpty(),
                            service = ServiceSource.YTM,
                        )
                    }
            }
        } else null

        val spTop = spTopDef?.await()
        val topArtists = spTop?.artists?.map { it.name }.orEmpty()
        val spTopTracks = spTop?.tracks.orEmpty().map { t ->
            TasteSeedTrack(
                id = t.uri.substringAfterLast(':'),
                uri = t.uri,
                title = t.name,
                artist = t.artists.joinToString(", ") { it.name },
                album = t.album?.name.orEmpty(),
                coverUri = t.album?.images?.best(300)?.url.orEmpty(),
                service = ServiceSource.SPOTIFY,
            )
        }

        LibraryTasteSnapshot(
            spotifyLikedTracks = spLikedDef?.await().orEmpty(),
            ytmLikedTracks = ytmLikedDef?.await().orEmpty(),
            topArtists = topArtists,
            recentTracks = (spTopTracks + spRecentsDef?.await().orEmpty() + ytmHistDef?.await().orEmpty())
                .distinctBy { it.uri },
        )
    }

    companion object {
        private const val CATALOG_CALL_TIMEOUT_MS = 4_500L
        private const val NEIGHBOR_CALL_TIMEOUT_MS = 3_000L
        private const val LIBRARY_PART_TIMEOUT_MS = 2_000L
        internal fun inferVersionKind(title: String, album: String = ""): TrackVersionKind {
            val text = TrackMatcher.fold("$title $album")
            return when {
                Regex("""\bkaraok[eé]\b|(?<!\p{L})караоке(?!\p{L})""").containsMatchIn(text) -> TrackVersionKind.KARAOKE
                Regex("""\bcover(?:ed|s)?\b|(?<!\p{L})кавер(?!\p{L})|\btribute\b""").containsMatchIn(text) -> TrackVersionKind.COVER
                Regex("""\bsped\s*up\b|\bnightcore\b""").containsMatchIn(text) -> TrackVersionKind.SPED_UP
                Regex("""\bslowed\b""").containsMatchIn(text) -> TrackVersionKind.SLOWED
                Regex("""\b(remix|bootleg|mashup)\b|(?<!\p{L})ремикс(?!\p{L})""").containsMatchIn(text) -> TrackVersionKind.REMIX
                Regex("""\blive\b|\bconcert\b|(?<!\p{L})концерт(?!\p{L})""").containsMatchIn(text) -> TrackVersionKind.LIVE
                else -> TrackVersionKind.ORIGINAL
            }
        }
    }
}

/**
 * Stage 2 global multi-source candidate collector with cursor-based pagination,
 * stale repeat-page detection, multi-disc album retrieval, strict official-release boundaries,
 * cross-service deduplication preserving alternative IDs, and offline-only support.
 */
class CandidateRetriever(
    private val gateway: CatalogGateway,
    private val analysisLookup: (String) -> TrackAudioProfile? = DefaultAnalysisLookup,
    private val primaryCallTimeoutMs: Long = PRIMARY_CALL_TIMEOUT_MS,
    private val neighborCallTimeoutMs: Long = NEIGHBOR_CALL_TIMEOUT_MS,
) {
    /**
     * Collects immediately playable local/cached tracks (offline files + in-memory cached Spotify/YTM
     * seeds) with zero remote network round-trips so Open Flow can emit Wave 1 in <1s.
     *
     * Interleaves offline and online cached pools by [mode] BEFORE deduplication and `.take(limit)`
     * so large offline catalogs (`>= limit`) never truncate online Spotify/YTM cached candidates.
     */
    suspend fun collectInstantLocalCandidates(
        offlineOnly: Boolean = false,
        limit: Int = DEFAULT_POOL_SIZE,
        mode: DjCharacterMode = DjCharacterMode.BALANCE,
    ): List<CandidateTrack> = coroutineScope {
        if (limit <= 0) return@coroutineScope emptyList()
        val fetchLimit = limit.coerceAtLeast(32)
        val offlineDef = async {
            safeCatalogCall(INSTANT_LOCAL_TIMEOUT_MS, emptyList()) {
                gateway.offlineTracks(limit = fetchLimit)
            }.map { it.copy(isOfflineAvailable = true) }
        }
        val cachedDef = if (!offlineOnly) {
            async {
                safeCatalogCall(INSTANT_LOCAL_TIMEOUT_MS, emptyList()) {
                    gateway.cachedPlayableTracks(limit = fetchLimit)
                }
            }
        } else null

        val offline = offlineDef.await()
        val cached = cachedDef?.await().orEmpty()
        if (offline.isEmpty() && cached.isEmpty()) return@coroutineScope emptyList()
        if (offlineOnly || cached.isEmpty()) return@coroutineScope deduplicateAndEnrich(offline).take(limit)
        if (offline.isEmpty()) return@coroutineScope deduplicateAndEnrich(cached).take(limit)

        val mixed = interleaveByMode(offline = offline, cached = cached, mode = mode)
        deduplicateAndEnrich(mixed).take(limit)
    }

    private fun interleaveByMode(
        offline: List<CandidateTrack>,
        cached: List<CandidateTrack>,
        mode: DjCharacterMode,
    ): List<CandidateTrack> {
        val (offlineBurst, cachedBurst) = when (mode) {
            DjCharacterMode.DISCOVERY -> 1 to 2
            DjCharacterMode.FAMILIAR -> 2 to 1
            DjCharacterMode.BALANCE, DjCharacterMode.POPULAR -> 1 to 1
        }
        val out = ArrayList<CandidateTrack>(offline.size + cached.size)
        var oi = 0
        var ci = 0
        while (oi < offline.size || ci < cached.size) {
            if (mode == DjCharacterMode.DISCOVERY) {
                repeat(cachedBurst) { if (ci < cached.size) out += cached[ci++] }
                repeat(offlineBurst) { if (oi < offline.size) out += offline[oi++] }
            } else {
                repeat(offlineBurst) { if (oi < offline.size) out += offline[oi++] }
                repeat(cachedBurst) { if (ci < cached.size) out += cached[ci++] }
            }
        }
        return out
    }

    private suspend inline fun <T> safeCatalogCall(
        timeoutMs: Long,
        default: T,
        crossinline block: suspend () -> T,
    ): T = try {
        withTimeoutOrNull(timeoutMs) { block() } ?: default
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        default
    }

    private suspend inline fun <T> safeCatalogResult(
        timeoutMs: Long,
        crossinline block: suspend () -> T,
    ): Result<T> = try {
        val value = withTimeoutOrNull(timeoutMs) { block() }
        if (value != null) {
            Result.success(value)
        } else {
            Result.failure(IOException("Catalog request timed out after ${timeoutMs}ms"))
        }
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Result.failure(t)
    }

    suspend fun retrieve(
        directive: DjDirective,
        tasteContext: TastePromptContext,
        targetPoolSize: Int = DEFAULT_POOL_SIZE,
        userPrompt: String = "",
        cursorState: RetrievalCursorState = RetrievalCursorState(),
        offlineOnly: Boolean = false,
    ): RetrievalResult = coroutineScope {
        if (offlineOnly) {
            val offline = safeCatalogCall(INSTANT_LOCAL_TIMEOUT_MS, emptyList()) {
                gateway.offlineTracks(limit = targetPoolSize.coerceAtLeast(40))
            }.map { it.copy(isOfflineAvailable = true) }
            val merged = deduplicateAndEnrich(offline)
            return@coroutineScope RetrievalResult(
                candidates = merged,
                resolvedAnchorsCount = 0,
                minedPlaylistsCount = 0,
                cursorState = cursorState,
            )
        }

        val updatedCursors = LinkedHashMap<String, SourceCursor>(cursorState.sources)
        val confirmedReleaseIds = LinkedHashSet<String>(cursorState.confirmedReleaseIds)
        val failedServices = LinkedHashSet<ServiceSource>()
        var hadTransientError = false

        val constraints = directive.constraints
        val queries = directive.retrievalQueries.take(5)
        val anchors = directive.anchorPicks.take(6)
        val isFranchiseOst = directive.intentMode == DjIntentMode.FRANCHISE_OST
        val isStrictOfficialScore = isFranchiseOst && constraints.ostScope == OstScope.OFFICIAL_SCORE
        val isOpEdScope = constraints.ostScope == OstScope.OPENINGS_ENDINGS
        val shouldSearchAlbums = isFranchiseOst || isAlbumOrOstContext(userPrompt, queries)
        val subjectTokens = if (isFranchiseOst) {
            (extractSubjectTokens(userPrompt, queries) + constraints.workAliases).filter { it.length >= 2 }.toSet()
        } else {
            emptySet()
        }

        // 1. Mine albums (for OST / album prompts), playlists, and tracks in parallel.
        val albumSearchJobs = if (shouldSearchAlbums && !isOpEdScope) {
            queries.take(3).map { q ->
                async {
                    q to safeCatalogCall(primaryCallTimeoutMs, emptyList()) {
                        gateway.searchAlbums(q, limit = 4)
                    }
                }
            }
        } else emptyList()

        val playlistSearchJobs = if (!isStrictOfficialScore) {
            queries.map { q ->
                async {
                    q to safeCatalogCall(primaryCallTimeoutMs, emptyList()) {
                        gateway.searchPlaylists(q, limit = 4)
                    }
                }
            }
        } else emptyList()

        val directTrackJobs = queries.map { q ->
            val srcKey = "search:$q"
            val prevCursor = updatedCursors[srcKey]
            async {
                if (prevCursor?.exhausted == true) {
                    Triple(q, emptyList<CandidateTrack>(), prevCursor)
                } else {
                    val offset = prevCursor?.nextOffset ?: 0
                    val res = safeCatalogResult(primaryCallTimeoutMs) {
                        gateway.searchTracksPage(q, offset = offset, limit = 12)
                    }
                    val items = res.getOrNull()
                    if (items == null) {
                        val transient = res.exceptionOrNull() is IOException
                        Triple(
                            q,
                            emptyList(),
                            (prevCursor ?: SourceCursor(srcKey)).copy(lastErrorTransient = transient),
                        )
                    } else {
                        val fp = pageFingerprint(items)
                        val staleRepeat = items.isNotEmpty() && fp in (prevCursor?.seenPageFingerprints ?: emptySet())
                        val nextCursor = SourceCursor(
                            sourceKey = srcKey,
                            nextOffset = if (staleRepeat || items.isEmpty()) offset else offset + items.size,
                            seenPageFingerprints = (prevCursor?.seenPageFingerprints ?: emptySet()) + if (fp.isNotEmpty()) setOf(fp) else emptySet(),
                            exhausted = items.isEmpty() || staleRepeat || items.size < 12,
                            lastErrorTransient = false,
                        )
                        Triple(q, if (staleRepeat) emptyList() else items, nextCursor)
                    }
                }
            }
        }

        // 2. Resolve Stage 1 anchor picks via catalog search.
        val anchorJobs = anchors.map { pick ->
            async {
                val results = safeCatalogCall(primaryCallTimeoutMs, emptyList()) {
                    gateway.searchTracks("${pick.artist} ${pick.title}", limit = 8)
                }
                pick to resolveBestAnchor(pick, results)
            }
        }

        // 3. Global charts / Supermix strictly restricted to OPEN_FLOW; Taste Island seeds run in parallel here.
        val allowGlobalChartsAndSupermix = directive.intentMode == DjIntentMode.OPEN_FLOW
        val allowTasteIsland = directive.intentMode == DjIntentMode.OPEN_FLOW ||
            (directive.intentMode == DjIntentMode.MOOD_ACTIVITY && hasExplicitPersonalBlendCue(userPrompt) && directive.tasteBlend >= 0.35f)
        val allowRandomRadio = directive.intentMode == DjIntentMode.OPEN_FLOW ||
            (directive.intentMode == DjIntentMode.ARTIST_SEED && !constraints.strictOnly)

        val chartJob = if (allowGlobalChartsAndSupermix) {
            async {
                safeCatalogCall(primaryCallTimeoutMs, emptyList()) { gateway.chartTracks(limit = 250) }
            }
        } else null
        val supermixJob = if (allowGlobalChartsAndSupermix) {
            async {
                safeCatalogCall(primaryCallTimeoutMs, emptyList()) { gateway.ytmSupermixTracks(limit = 60) }
            }
        } else null
        val islandSeedJobs = if (allowTasteIsland) {
            tasteContext.activeIsland?.seedTracks.orEmpty().take(4).map { pick ->
                async {
                    val found = safeCatalogCall(primaryCallTimeoutMs, emptyList()) {
                        gateway.searchTracks("${pick.artist} ${pick.title}", limit = 4)
                    }
                    resolveBestAnchor(pick, found)?.copy(sourceKind = CandidateSource.TASTE_ISLAND_SEED)
                }
            }
        } else emptyList()

        val albumPairs = albumSearchJobs.awaitAll()
        val candidateAlbums = albumPairs
            .flatMap { (query, albums) ->
                albums.filterNot { isSlopPlaylistTitle(it.title, query) }
                    .map { query to it }
            }
            .distinctBy { it.second.uri }
        val (selectedAlbums, hasSubjectMatchedAlbum) = selectTargetAlbums(
            candidates = candidateAlbums,
            subjectTokens = if (isStrictOfficialScore) constraints.workAliases.ifEmpty { subjectTokens } else subjectTokens,
            strictSubjectMatch = isStrictOfficialScore,
        )

        // Multi-disc / full-album pagination across all pages with stale repeat-page detection!
        val minedAlbumJobs = selectedAlbums.map { (query, alb) ->
            async {
                val srcKey = "album:${alb.service.name}:${alb.uri}"
                val tags = TasteMemory.inferTagsFromText("${alb.title} ${alb.subtitle} $query")
                val collected = ArrayList<CandidateTrack>()
                val seenFp = LinkedHashSet<String>(updatedCursors[srcKey]?.seenPageFingerprints ?: emptySet())
                val seenIds = HashSet<String>()
                var offset = 0
                var exhausted = false
                var transientErr = false
                var pagesFetched = 0

                while (!exhausted && pagesFetched < MAX_ALBUM_PAGES) {
                    val pageRes = safeCatalogResult(primaryCallTimeoutMs) {
                        gateway.albumTracksPage(alb.uri, alb.service, offset = offset, limit = ALBUM_PAGE_SIZE)
                    }
                    val page = pageRes.getOrNull()
                    if (page == null) {
                        transientErr = true
                        break
                    }
                    pagesFetched++
                    if (page.isEmpty()) {
                        exhausted = true
                        break
                    }
                    val fp = pageFingerprint(page)
                    val newItems = page.filter { seenIds.add(it.id) }
                    if (fp in seenFp || newItems.isEmpty()) {
                        // Adapter ignored offset and repeated a prior page: mark exhausted immediately.
                        exhausted = true
                        break
                    }
                    seenFp += fp
                    collected += newItems.mapIndexed { idx, t ->
                        t.copy(
                            album = if (t.album.isBlank()) alb.title else t.album,
                            releaseId = if (t.releaseId.isBlank()) alb.uri else t.releaseId,
                            discNumber = t.discNumber ?: 1,
                            trackPosition = t.trackPosition ?: (offset + idx + 1),
                            sourceKind = CandidateSource.ALBUM_MINED,
                            sourceQuery = query,
                            tags = (t.tags + tags).distinct(),
                            isConfirmedOfficialRelease = t.isConfirmedOfficialRelease || hasSubjectMatchedAlbum,
                        )
                    }
                    offset += page.size
                    if (page.size < ALBUM_PAGE_SIZE) {
                        exhausted = true
                    }
                }
                val cursor = SourceCursor(
                    sourceKey = srcKey,
                    nextOffset = offset,
                    seenPageFingerprints = seenFp,
                    exhausted = exhausted,
                    lastErrorTransient = transientErr,
                )
                Triple(alb, collected, cursor)
            }
        }

        val playlistPairs = playlistSearchJobs.awaitAll()
        val rawChosenPlaylists = playlistPairs
            .flatMap { (query, lists) ->
                lists.filterNot { isSlopPlaylistTitle(it.title, query) }
                    .take(2)
                    .map { query to it }
            }
            .distinctBy { it.second.uri }

        val chosenPlaylists = when {
            isStrictOfficialScore -> emptyList() // Never mine unconfirmed fan playlists for strict OST!
            isFranchiseOst && subjectTokens.isNotEmpty() -> {
                rawChosenPlaylists.filter { (_, pl) ->
                    matchesSubjectTokens("${pl.title} ${pl.subtitle}", subjectTokens)
                }.take(4)
            }
            else -> rawChosenPlaylists.take(6)
        }

        val minedPlaylistJobs = chosenPlaylists.map { (query, pl) ->
            val srcKey = "playlist:${pl.service.name}:${pl.uri}"
            val prev = updatedCursors[srcKey]
            async {
                if (prev?.exhausted == true) {
                    Triple(pl, emptyList<CandidateTrack>(), prev)
                } else {
                    val offset = prev?.nextOffset ?: 0
                    val tags = TasteMemory.inferTagsFromText("${pl.title} $query")
                    val res = safeCatalogResult(primaryCallTimeoutMs) {
                        gateway.playlistTracksPage(pl.uri, pl.service, offset = offset, limit = PLAYLIST_PAGE_SIZE)
                    }
                    val page = res.getOrNull()
                    if (page == null) {
                        val cursor = (prev ?: SourceCursor(srcKey)).copy(lastErrorTransient = true)
                        Triple(pl, emptyList(), cursor)
                    } else {
                        val fp = pageFingerprint(page)
                        val staleRepeat = page.isNotEmpty() && fp in (prev?.seenPageFingerprints ?: emptySet())
                        val nextCursor = SourceCursor(
                            sourceKey = srcKey,
                            nextOffset = if (staleRepeat || page.isEmpty()) offset else offset + page.size,
                            seenPageFingerprints = (prev?.seenPageFingerprints ?: emptySet()) + if (fp.isNotEmpty()) setOf(fp) else emptySet(),
                            exhausted = page.isEmpty() || staleRepeat || page.size < PLAYLIST_PAGE_SIZE,
                            lastErrorTransient = false,
                        )
                        val tracks = if (staleRepeat) emptyList() else page.map { t ->
                            t.copy(
                                sourceKind = CandidateSource.PLAYLIST_MINED,
                                sourceQuery = query,
                                tags = (t.tags + tags).distinct(),
                            )
                        }
                        Triple(pl, tracks, nextCursor)
                    }
                }
            }
        }

        val resolvedAnchors = anchorJobs.awaitAll().mapNotNull { it.second }
        val minedAlbums = minedAlbumJobs.awaitAll()
        val minedPlaylists = minedPlaylistJobs.awaitAll()
        val directTrackResults = directTrackJobs.awaitAll()

        for ((alb, tracks, cursor) in minedAlbums) {
            updatedCursors[cursor.sourceKey] = cursor
            if (cursor.lastErrorTransient) {
                hadTransientError = true
                failedServices += alb.service
            }
            if (tracks.isNotEmpty() && hasSubjectMatchedAlbum) {
                confirmedReleaseIds += alb.uri
                tracks.forEach { if (it.releaseId.isNotBlank()) confirmedReleaseIds += it.releaseId }
            }
        }
        for ((pl, _, cursor) in minedPlaylists) {
            updatedCursors[cursor.sourceKey] = cursor
            if (cursor.lastErrorTransient) {
                hadTransientError = true
                failedServices += pl.service
            }
        }
        val directTracks = ArrayList<CandidateTrack>()
        for ((q, list, cursor) in directTrackResults) {
            updatedCursors[cursor.sourceKey] = cursor
            if (cursor.lastErrorTransient) hadTransientError = true
            // When strict official OST album is confirmed, skip unconfirmed generic track searches.
            if (isStrictOfficialScore && hasSubjectMatchedAlbum) continue
            val tags = TasteMemory.inferTagsFromText(q)
            list.forEach { directTracks += it.copy(sourceQuery = q, tags = (it.tags + tags).distinct()) }
        }

        // 4. Neighbor expansion (bounded timeouts): strictly skip random radio / UpNext / related artists on FRANCHISE_OST & strict queries.
        val spPlaylists = if (!isFranchiseOst && !constraints.strictOnly) {
            minedPlaylists.map { it.first }.filter { it.service == ServiceSource.SPOTIFY }.take(2)
        } else emptyList()
        val anchorTracksForRadio = if (allowRandomRadio) resolvedAnchors.take(3) else emptyList()
        val seedArtists = if (!isFranchiseOst && !constraints.strictOnly && (directive.intentMode == DjIntentMode.ARTIST_SEED || allowTasteIsland)) {
            (resolvedAnchors.map { it.artist.substringBefore(',').trim() } +
                if (allowTasteIsland) tasteContext.activeIsland?.topArtists.orEmpty() else emptyList())
                .filter { it.isNotBlank() }
                .distinct()
                .take(3)
        } else emptyList()

        val recJobs = spPlaylists.map { pl ->
            async {
                safeCatalogCall(neighborCallTimeoutMs, emptyList()) {
                    gateway.recommendedForPlaylist(pl.uri, limit = 16)
                }
            }
        }
        val radioJobs = anchorTracksForRadio.map { t ->
            async {
                safeCatalogCall(neighborCallTimeoutMs, emptyList()) {
                    if (t.service == ServiceSource.YTM) {
                        gateway.ytmUpNextTracks(t.id, limit = 14)
                    } else {
                        gateway.trackRadio(t.uri, t.service, limit = 14)
                    }
                }
            }
        }
        val relatedJobs = seedArtists.map { artist ->
            async {
                safeCatalogCall(neighborCallTimeoutMs, emptyList()) {
                    gateway.relatedArtistTracks(artist, limit = 10)
                }
            }
        }

        val rawPool = ArrayList<CandidateTrack>(128)
        rawPool += resolvedAnchors
        minedAlbums.forEach { (_, tracks, _) -> rawPool += tracks }
        minedPlaylists.forEach { (_, tracks, _) -> rawPool += tracks }
        recJobs.awaitAll().forEach { rawPool += it }
        radioJobs.awaitAll().forEach { rawPool += it }
        relatedJobs.awaitAll().forEach { rawPool += it }
        chartJob?.await()?.let { rawPool += it }
        supermixJob?.await()?.let { rawPool += it }
        islandSeedJobs.awaitAll().filterNotNull().forEach { rawPool += it }
        rawPool += directTracks

        val deduped = deduplicateAndEnrich(rawPool)
        val merged = if (isStrictOfficialScore) {
            deduped.take(MAX_STRICT_OST_POOL)
        } else if (directive.intentMode == DjIntentMode.OPEN_FLOW) {
            deduped.take(max(targetPoolSize, 120))
        } else {
            deduped.take(targetPoolSize.coerceIn(40, 120))
        }

        val nextCursorState = RetrievalCursorState(
            sources = updatedCursors,
            confirmedReleaseIds = confirmedReleaseIds,
        )

        RetrievalResult(
            candidates = merged,
            resolvedAnchorsCount = resolvedAnchors.size,
            minedPlaylistsCount = minedPlaylists.count { it.second.isNotEmpty() } +
                minedAlbums.count { it.second.isNotEmpty() },
            cursorState = nextCursorState,
            confirmedReleaseIds = confirmedReleaseIds,
            hadTransientError = hadTransientError,
            failedServices = failedServices,
        )
    }

    private fun pageFingerprint(items: List<CandidateTrack>): String =
        items.joinToString("|") { it.id.ifBlank { it.uri } }

    private fun selectTargetAlbums(
        candidates: List<Pair<String, DualCardItem>>,
        subjectTokens: Set<String>,
        strictSubjectMatch: Boolean = false,
    ): Pair<List<Pair<String, DualCardItem>>, Boolean> {
        if (candidates.isEmpty()) return emptyList<Pair<String, DualCardItem>>() to false
        if (strictSubjectMatch) {
            val names = subjectTokens.map { TrackMatcher.fold(it).trim() }.filter { it.length >= 2 }
            val matched = candidates.filter { (_, album) ->
                val title = TrackMatcher.fold(album.title)
                names.any { title.contains(it) } && !UNOFFICIAL_SCORE.containsMatchIn(title) &&
                    SCORE_MARKER.containsMatchIn(title)
            }.take(4)
            return matched to matched.isNotEmpty()
        }
        if (subjectTokens.isEmpty()) return candidates.take(4) to false

        val scored = candidates.map { pair ->
            val text = TrackMatcher.fold("${pair.second.title} ${pair.second.subtitle}")
            val hits = subjectTokens.count { token -> token in text }
            pair to hits
        }
        val matched = scored.filter { it.second > 0 }
            .sortedByDescending { it.second }
            .map { it.first }
            .take(4)
        return when {
            matched.isNotEmpty() -> matched to true
            strictSubjectMatch -> emptyList<Pair<String, DualCardItem>>() to false
            else -> candidates.take(2) to false
        }
    }

    private fun matchesSubjectTokens(text: String, subjectTokens: Set<String>): Boolean {
        if (subjectTokens.isEmpty()) return true
        val folded = TrackMatcher.fold(text)
        return subjectTokens.any { it in folded }
    }

    private fun resolveBestAnchor(pick: AnchorPick, candidates: List<CandidateTrack>): CandidateTrack? {
        if (candidates.isEmpty()) return null
        val seed = MatchableTrack(id = "anchor", title = pick.title, artist = pick.artist)
        val strictMatch = TrackMatcher.findBestMatch(seed, candidates.map { it.toMatchableTrack() })
        val matched = strictMatch?.let { m -> candidates.firstOrNull { it.id == m.id } }
            ?: candidates.firstOrNull { cand ->
                !WaveScorer.isSlopTrack(cand, "${pick.artist} ${pick.title}", listOf(pick)) &&
                    softMatchesAnchor(pick, cand)
            }
        return matched?.copy(
            sourceKind = CandidateSource.ANCHOR_RESOLVED,
            popularityScore = max(matched.popularityScore, 0.86),
            isResolvedAnchor = true,
        )
    }

    private fun softMatchesAnchor(pick: AnchorPick, cand: CandidateTrack): Boolean {
        val pickTitle = TrackMatcher.normalizeTitle(pick.title)
        val candTitle = TrackMatcher.normalizeTitle(cand.title)
        val pickArtist = TrackMatcher.normalizeArtists(pick.artist).firstOrNull().orEmpty()
        val candArtists = TrackMatcher.normalizeArtists(cand.artist)
        val titleHit = pickTitle.isNotBlank() && (candTitle == pickTitle || pickTitle in candTitle || candTitle in pickTitle)
        val artistHit = pickArtist.isNotBlank() && (candArtists.any { pickArtist in it || it in pickArtist } || pickArtist in candTitle)
        return titleHit && artistHit
    }

    private fun isSlopPlaylistTitle(title: String, query: String): Boolean {
        val q = query.lowercase(Locale.ROOT)
        val t = title.lowercase(Locale.ROOT)
        val badTerms = listOf("karaoke", "караоке", "nightcore", "8d audio", "slowed", "sped up", "tribute")
        return badTerms.any { term -> term in t && term !in q }
    }

    internal fun deduplicateAndEnrich(pool: List<CandidateTrack>): List<CandidateTrack> {
        val byKey = LinkedHashMap<String, CandidateTrack>()
        for (cand in pool) {
            if (cand.title.isBlank() || cand.id.isBlank()) continue
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
                .ifEmpty { "${cand.service.name}:${cand.id}" }
            val prev = byKey[canonical]
            if (prev == null) {
                val profile = cand.audioProfile ?: runCatching { analysisLookup(cand.uri) }.getOrNull()
                byKey[canonical] = cand.copy(
                    audioProfile = profile,
                    alternativeIds = (cand.alternativeIds + setOf(cand.id, cand.uri)).filter { it.isNotBlank() }.toSet(),
                )
            } else {
                // Keep single most reliable popularity signal (NEVER sum fan playlist occurrences!).
                val preferNew = (cand.isConfirmedOfficialRelease && !prev.isConfirmedOfficialRelease) ||
                    (cand.isResolvedAnchor && !prev.isResolvedAnchor && !prev.isConfirmedOfficialRelease) ||
                    (cand.popularitySource.reliabilityRank > prev.popularitySource.reliabilityRank)
                val base = if (preferNew) cand else prev
                val bestPopSource = if (cand.popularitySource.reliabilityRank > prev.popularitySource.reliabilityRank) {
                    cand.popularitySource
                } else {
                    prev.popularitySource
                }
                val bestPopSignal = when {
                    cand.popularitySource.reliabilityRank > prev.popularitySource.reliabilityRank -> cand.popularitySignal
                    prev.popularitySource.reliabilityRank > cand.popularitySource.reliabilityRank -> prev.popularitySignal
                    else -> prev.popularitySignal ?: cand.popularitySignal
                }
                val bestPopScore = bestPopSignal ?: max(prev.popularityScore, cand.popularityScore)
                val mergedAltIds = (prev.alternativeIds + cand.alternativeIds + setOf(prev.id, prev.uri, cand.id, cand.uri))
                    .filter { it.isNotBlank() }
                    .toSet()

                byKey[canonical] = base.copy(
                    popularityScore = bestPopScore,
                    popularitySignal = bestPopSignal,
                    popularitySource = bestPopSource,
                    tags = (prev.tags + cand.tags).distinct(),
                    isResolvedAnchor = prev.isResolvedAnchor || cand.isResolvedAnchor,
                    isConfirmedOfficialRelease = prev.isConfirmedOfficialRelease || cand.isConfirmedOfficialRelease,
                    isOfflineAvailable = prev.isOfflineAvailable || cand.isOfflineAvailable,
                    liked = prev.liked || cand.liked,
                    releaseId = base.releaseId.ifBlank { prev.releaseId.ifBlank { cand.releaseId } },
                    discNumber = base.discNumber ?: prev.discNumber ?: cand.discNumber,
                    trackPosition = base.trackPosition ?: prev.trackPosition ?: cand.trackPosition,
                    originalReleaseYear = base.originalReleaseYear ?: prev.originalReleaseYear ?: cand.originalReleaseYear,
                    hasVocals = base.hasVocals ?: prev.hasVocals ?: cand.hasVocals,
                    isBackgroundCue = base.isBackgroundCue ?: prev.isBackgroundCue ?: cand.isBackgroundCue,
                    recordingMbid = base.recordingMbid ?: prev.recordingMbid ?: cand.recordingMbid,
                    isrc = base.isrc ?: prev.isrc ?: cand.isrc,
                    alternativeIds = mergedAltIds,
                    audioProfile = base.audioProfile ?: prev.audioProfile ?: cand.audioProfile,
                )
            }
        }
        return byKey.values.toList()
    }

    companion object {
        const val DEFAULT_POOL_SIZE = 72
        private const val ALBUM_PAGE_SIZE = 40
        private const val PLAYLIST_PAGE_SIZE = 25
        private const val MAX_ALBUM_PAGES = 6
        private const val MAX_STRICT_OST_POOL = 240
        internal const val PRIMARY_CALL_TIMEOUT_MS = 6_000L
        internal const val NEIGHBOR_CALL_TIMEOUT_MS = 3_500L
        internal const val INSTANT_LOCAL_TIMEOUT_MS = 400L

        private val PERSONAL_BLEND_CUE_RE = Regex(
            """(?<!\p{L})(мо[йеё]м?\s+вкус\w*|под\s+(?:мой\s+)?вкус|мои\w*\s+лайк\w*|мо[её]го\s+вкус\w*|в\s+мо[её]м\s+дух\w*|из\s+моих\s+трек\w*|на\s+основе\s+моих|my\s+taste|my\s+likes|my\s+library|for\s+me)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val ALBUM_OR_OST_RE = Regex(
            """(?<!\p{L})(ost|ост|осты|саундтрек\w*|soundtrack\w*|альбом\w*|album\w*|score)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val UNOFFICIAL_SCORE = Regex("""(?i)\b(fan|fanmade|tribute|unofficial|covers?|remix|karaoke|inspired|кавер|ремикс|трибьют)\b""")
        private val SCORE_MARKER = Regex("""(?i)\b(ost|ост|soundtracks?|score|саундтрек|original sound track)\b|サウンドトラック""")

        private val SUBJECT_STOPWORDS = setOf(
            "ost", "ост", "осты", "саундтрек", "саундтреки", "soundtrack", "soundtracks",
            "original", "оригинальный", "музыка", "music", "треки", "трек", "песни", "песня",
            "tracks", "songs", "альбом", "album", "score", "theme", "themes",
            "opening", "openings", "опенинг", "опенинги", "ending", "endings", "эндинг", "эндинги",
            "anime", "аниме", "game", "games", "игр", "игры", "игра", "movie", "film", "фильм", "фильма",
            "series", "сериал", "сериала", "spotify", "youtube", "playlist", "плейлист", "mix", "микс",
            "top", "топ", "best", "лучшие", "лучшее", "hits", "хиты", "популярный", "популярные",
            "из", "для", "под", "the", "and", "from", "for", "of", "in", "on", "vol", "part",
            "только", "целиком", "порядку", "весь", "потом", "выключи",
        )

        fun hasExplicitPersonalBlendCue(prompt: String): Boolean =
            prompt.isNotBlank() && PERSONAL_BLEND_CUE_RE.containsMatchIn(prompt)

        fun isAlbumOrOstContext(prompt: String, queries: List<String>): Boolean =
            ALBUM_OR_OST_RE.containsMatchIn(prompt) || queries.any { ALBUM_OR_OST_RE.containsMatchIn(it) }

        fun extractSubjectTokens(prompt: String, queries: List<String>): Set<String> =
            (listOf(prompt) + queries)
                .flatMap { TrackMatcher.normalizeTitle(it).split(' ') }
                .map { it.trim() }
                .filter { it.length >= 2 && it !in SUBJECT_STOPWORDS }
                .toSet()

        val DefaultAnalysisLookup: (String) -> TrackAudioProfile? = { uri ->
            runCatching {
                AutoMix.analysis(android.net.Uri.parse(uri))?.toAudioProfile()
            }.getOrNull()
        }
    }
}
