package com.music.spotui.ai

import app.myspoti.api.MediaKind
import app.myspoti.api.TimeRange
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.automix.TrackAnalysis
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.automix.AutoMix
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MatchableTrack
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.TrackMatcher
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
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
 * Stage 2 / Stage 3 candidate item enriched with source provenance, popularity signal,
 * and optional `:automix` audio profile.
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
) {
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
)

/**
 * Abstract catalog seam for Stage 2 global retrieval across Spotify and YouTube Music.
 * Implemented by [DefaultCatalogGateway] in production and faked in unit tests.
 */
interface CatalogGateway {
    suspend fun searchPlaylists(query: String, limit: Int = 4): List<DualCardItem>
    suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int = 25): List<CandidateTrack>
    suspend fun searchAlbums(query: String, limit: Int = 4): List<DualCardItem> = emptyList()
    suspend fun albumTracks(albumUri: String, service: ServiceSource, limit: Int = 40): List<CandidateTrack> = emptyList()
    suspend fun searchTracks(query: String, limit: Int = 12): List<CandidateTrack>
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
        popularity: Double = 0.55,
        sourceQuery: String = "",
    ): CandidateTrack {
        val id = uri.substringAfterLast(':')
        val artistLine = artists.joinToString(", ") { it.name }
        val cover = album?.images?.best(300)?.url ?: album?.images?.firstOrNull()?.url.orEmpty()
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
            popularityScore = popularity,
            sourceQuery = sourceQuery,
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
    ): List<CandidateTrack> {
        val rawTracks = when (service) {
            ServiceSource.SPOTIFY -> if (spotifyConnected()) {
                runCatching { MyspotiRuntime.api.playlists.tracks(playlistUri, 0, limit).items }.getOrDefault(emptyList())
            } else emptyList()
            ServiceSource.YTM -> if (ytmConnected()) {
                runCatching { YtmSessionManager.library.playlistTracks(playlistUri, 0, limit).items }.getOrDefault(emptyList())
            } else emptyList()
        }
        return rawTracks.mapIndexed { idx, t ->
            val pop = (0.85 - idx * 0.015).coerceIn(0.45, 0.90)
            t.toCandidate(
                service = service,
                sourceKind = CandidateSource.PLAYLIST_MINED,
                position = idx,
                popularity = pop,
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
    ): List<CandidateTrack> {
        val rawTracks = when (service) {
            ServiceSource.SPOTIFY -> if (spotifyConnected()) {
                runCatching { MyspotiRuntime.api.catalog.albumTracks(albumUri, 0, limit).items }.getOrDefault(emptyList())
            } else emptyList()
            ServiceSource.YTM -> if (ytmConnected()) {
                runCatching { YtmSessionManager.metadata.albumTracks(albumUri, 0, limit).items }.getOrDefault(emptyList())
            } else emptyList()
        }
        return rawTracks.mapIndexed { idx, t ->
            val pop = (0.88 - idx * 0.005).coerceIn(0.65, 0.90)
            t.toCandidate(
                service = service,
                sourceKind = CandidateSource.ALBUM_MINED,
                position = idx,
                popularity = pop,
            )
        }
    }

    override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> = coroutineScope {
        val spDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.search.tracks(query, 0, limit).items }.getOrDefault(emptyList())
                    .mapIndexed { idx, t ->
                        val pop = (0.65 - idx * 0.04).coerceIn(0.20, 0.70)
                        t.toCandidate(ServiceSource.SPOTIFY, CandidateSource.SEARCH_TRACK, idx, pop, query)
                    }
            }
        } else null
        val ytmDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.metadata.tracks(query, 0, limit).items }.getOrDefault(emptyList())
                    .mapIndexed { idx, t ->
                        val pop = (0.62 - idx * 0.04).coerceIn(0.20, 0.68)
                        t.toCandidate(ServiceSource.YTM, CandidateSource.SEARCH_TRACK, idx, pop, query)
                    }
            }
        } else null
        spDef?.await().orEmpty() + ytmDef?.await().orEmpty()
    }

    override suspend fun chartTracks(limit: Int): List<CandidateTrack> {
        val explore = DualHomeRepository.exploreState.value
        val spCharts = explore.spotifyCharts.take(limit).map { ct ->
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
                popularityScore = (0.95 - (ct.rank - 1) * 0.015).coerceIn(0.65, 0.95),
            )
        }
        val ytCharts = explore.ytmCharts.take(limit).map { ct ->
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
                popularityScore = (0.93 - (ct.rank - 1) * 0.015).coerceIn(0.65, 0.93),
            )
        }
        if (spCharts.isNotEmpty() || ytCharts.isNotEmpty()) return spCharts + ytCharts

        if (!ytmConnected()) return emptyList()
        return runCatching { YtmSessionManager.library.explore().charts }.getOrDefault(emptyList())
            .take(limit)
            .mapIndexed { idx, t ->
                t.toCandidate(ServiceSource.YTM, CandidateSource.CHART_MINED, idx, (0.92 - idx * 0.015).coerceIn(0.65, 0.92))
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
            )
        }
    }

    override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> {
        val clean = artistQuery.trim()
        if (clean.isEmpty()) return emptyList()

        if (spotifyConnected()) {
            val artist = runCatching { MyspotiRuntime.api.search.artists(clean, 0, 2).items.firstOrNull() }.getOrNull()
            if (artist != null) {
                val related = runCatching { MyspotiRuntime.api.catalog.relatedArtists(artist.uri) }.getOrDefault(emptyList())
                val out = ArrayList<CandidateTrack>()
                for (rel in related.take(3)) {
                    val top = runCatching { MyspotiRuntime.api.catalog.artistTopTracks(rel.uri) }.getOrDefault(emptyList())
                    top.take(4).forEachIndexed { idx, t ->
                        out += t.toCandidate(
                            service = ServiceSource.SPOTIFY,
                            sourceKind = CandidateSource.RELATED_ARTIST,
                            position = idx,
                            popularity = (0.78 - idx * 0.04).coerceIn(0.52, 0.80),
                        )
                    }
                    if (out.size >= limit) break
                }
                if (out.isNotEmpty()) return out.take(limit)
            }
        }

        if (ytmConnected()) {
            val artist = runCatching { YtmSessionManager.metadata.artists(clean, 0, 2).items.firstOrNull() }.getOrNull()
            if (artist != null) {
                val related = runCatching { YtmSessionManager.metadata.relatedArtists(artist.uri) }.getOrDefault(emptyList())
                val out = ArrayList<CandidateTrack>()
                for (rel in related.take(2)) {
                    val top = runCatching { YtmSessionManager.metadata.artistTopTracks(rel.uri) }.getOrDefault(emptyList())
                    top.take(4).forEachIndexed { idx, t ->
                        out += t.toCandidate(
                            service = ServiceSource.YTM,
                            sourceKind = CandidateSource.RELATED_ARTIST,
                            position = idx,
                            popularity = (0.74 - idx * 0.04).coerceIn(0.50, 0.76),
                        )
                    }
                    if (out.size >= limit) break
                }
                return out.take(limit)
            }
        }
        return emptyList()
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
                )
            }
    }

    override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> {
        if (!ytmConnected()) return emptyList()
        val home = runCatching { YtmSessionManager.library.home() }.getOrNull()
        val supermixPl = home?.shelves.orEmpty()
            .flatMap { it.items }
            .filterIsInstance<YtmParse.Item.PlaylistItem>()
            .map { it.playlist }
            .firstOrNull {
                val n = it.name.lowercase(Locale.ROOT)
                "supermix" in n || "супермикс" in n
            }
        val uri = supermixPl?.uri ?: "ytmusic:playlist:RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY"
        val playlistItems = runCatching { YtmSessionManager.library.playlistTracks(uri, 0, limit).items }
            .getOrDefault(emptyList())
        val fallbackQuick = home?.quickPicks.orEmpty()
        val sourceList = playlistItems.ifEmpty { fallbackQuick }
        return sourceList.take(limit).mapIndexed { idx, t ->
            t.toCandidate(
                service = ServiceSource.YTM,
                sourceKind = CandidateSource.YTM_SUPERMIX,
                position = idx,
                popularity = (0.74 - idx * 0.012).coerceIn(0.48, 0.76),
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
            )
            if (out.size >= limit) break
        }
        return out
    }

    override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = coroutineScope {
        val spLikedDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.library.likedTracks(0, 50).items }.getOrDefault(emptyList())
                    .map { s ->
                        val t = s.track
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                        )
                    }
            }
        } else null

        val spTopDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.users.top(TimeRange.LONG_TERM, 20) }.getOrNull()
            }
        } else null

        val spRecentsDef = if (spotifyConnected()) {
            async {
                runCatching { MyspotiRuntime.api.recents.recentEntries(0, 20).items }.getOrDefault(emptyList())
                    .mapNotNull { entry ->
                        val item = entry.item
                        if (item.kind != MediaKind.TRACK) return@mapNotNull null
                        TasteSeedTrack(
                            id = item.uri.substringAfterLast(':'),
                            uri = item.uri,
                            title = item.title,
                            artist = item.subtitle.orEmpty(),
                            service = ServiceSource.SPOTIFY,
                        )
                    }
            }
        } else null

        val ytmLikedDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.library.likedTracks(0, 50).items }.getOrDefault(emptyList())
                    .map { t ->
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
                            service = ServiceSource.YTM,
                        )
                    }
            }
        } else null

        val ytmHistDef = if (ytmConnected()) {
            async {
                runCatching { YtmSessionManager.library.history(25) }.getOrDefault(emptyList())
                    .map { t ->
                        TasteSeedTrack(
                            id = t.uri.substringAfterLast(':'),
                            uri = t.uri,
                            title = t.name,
                            artist = t.artists.joinToString(", ") { it.name },
                            album = t.album?.name.orEmpty(),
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
}

/**
 * Stage 2 global multi-source candidate collector targeting `40–80` real verified tracks
 * from Spotify & YouTube Music playlists, charts, anchor seeds, and neighbor recommendations.
 */
class CandidateRetriever(
    private val gateway: CatalogGateway,
    private val analysisLookup: (String) -> TrackAudioProfile? = DefaultAnalysisLookup,
) {
    suspend fun retrieve(
        directive: DjDirective,
        tasteContext: TastePromptContext,
        targetPoolSize: Int = DEFAULT_POOL_SIZE,
        userPrompt: String = "",
    ): RetrievalResult = coroutineScope {
        val queries = directive.retrievalQueries.take(5)
        val anchors = directive.anchorPicks.take(6)
        val isFranchiseOst = directive.intentMode == DjIntentMode.FRANCHISE_OST
        val shouldSearchAlbums = isFranchiseOst || isAlbumOrOstContext(userPrompt, queries)
        val subjectTokens = if (isFranchiseOst) extractSubjectTokens(userPrompt, queries) else emptySet()

        // 1. Mine albums (for OST / album prompts), playlists, and tracks in parallel.
        val albumSearchJobs = if (shouldSearchAlbums) {
            queries.take(3).map { q ->
                async { q to runCatching { gateway.searchAlbums(q, limit = 4) }.getOrDefault(emptyList()) }
            }
        } else emptyList()
        val playlistSearchJobs = queries.map { q ->
            async { q to runCatching { gateway.searchPlaylists(q, limit = 4) }.getOrDefault(emptyList()) }
        }
        val directTrackJobs = queries.map { q ->
            async { q to runCatching { gateway.searchTracks(q, limit = 10) }.getOrDefault(emptyList()) }
        }

        // 2. Resolve Stage 1 anchor picks via catalog search.
        val anchorJobs = anchors.map { pick ->
            async {
                val results = runCatching { gateway.searchTracks("${pick.artist} ${pick.title}", limit = 8) }
                    .getOrDefault(emptyList())
                pick to resolveBestAnchor(pick, results)
            }
        }

        // 3. Global charts / Supermix strictly restricted to OPEN_FLOW (never pollutes themes, OSTs, or mood prompts).
        val allowGlobalChartsAndSupermix = directive.intentMode == DjIntentMode.OPEN_FLOW
        val allowTasteIsland = directive.intentMode == DjIntentMode.OPEN_FLOW ||
            (directive.intentMode == DjIntentMode.MOOD_ACTIVITY && hasExplicitPersonalBlendCue(userPrompt) && directive.tasteBlend >= 0.35f)
        val allowRandomRadio = directive.intentMode == DjIntentMode.OPEN_FLOW ||
            directive.intentMode == DjIntentMode.ARTIST_SEED

        val chartJob = if (allowGlobalChartsAndSupermix) {
            async { runCatching { gateway.chartTracks(limit = 20) }.getOrDefault(emptyList()) }
        } else null
        val supermixJob = if (allowGlobalChartsAndSupermix) {
            async { runCatching { gateway.ytmSupermixTracks(limit = 20) }.getOrDefault(emptyList()) }
        } else null

        val albumPairs = albumSearchJobs.awaitAll()
        val candidateAlbums = albumPairs
            .flatMap { (query, albums) ->
                albums.filterNot { isSlopPlaylistTitle(it.title, query) }
                    .map { query to it }
            }
            .distinctBy { it.second.uri }
        val (selectedAlbums, hasSubjectMatchedAlbum) = selectTargetAlbums(
            candidates = candidateAlbums,
            subjectTokens = subjectTokens,
        )

        val minedAlbumJobs = selectedAlbums.map { (query, alb) ->
            async {
                val tags = TasteMemory.inferTagsFromText("${alb.title} ${alb.subtitle} $query")
                val tracks = runCatching { gateway.albumTracks(alb.uri, alb.service, limit = 40) }
                    .getOrDefault(emptyList())
                    .map { t ->
                        t.copy(
                            album = if (t.album.isBlank()) alb.title else t.album,
                            sourceKind = CandidateSource.ALBUM_MINED,
                            sourceQuery = query,
                            tags = (t.tags + tags).distinct(),
                        )
                    }
                alb to tracks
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

        val chosenPlaylists = if (isFranchiseOst && subjectTokens.isNotEmpty()) {
            val subjectPlaylists = rawChosenPlaylists.filter { (_, pl) ->
                matchesSubjectTokens("${pl.title} ${pl.subtitle}", subjectTokens)
            }
            when {
                subjectPlaylists.isNotEmpty() -> subjectPlaylists.take(4)
                hasSubjectMatchedAlbum -> emptyList() // Official OST album found; skip unrelated playlists.
                else -> rawChosenPlaylists.take(3)
            }
        } else {
            rawChosenPlaylists.take(6)
        }

        val minedPlaylistJobs = chosenPlaylists.map { (query, pl) ->
            async {
                val tags = TasteMemory.inferTagsFromText("${pl.title} $query")
                val tracks = runCatching { gateway.playlistTracks(pl.uri, pl.service, limit = 25) }
                    .getOrDefault(emptyList())
                    .map { t ->
                        t.copy(
                            sourceKind = CandidateSource.PLAYLIST_MINED,
                            sourceQuery = query,
                            tags = (t.tags + tags).distinct(),
                        )
                    }
                pl to tracks
            }
        }

        val resolvedAnchors = anchorJobs.awaitAll().mapNotNull { it.second }
        val minedAlbums = minedAlbumJobs.awaitAll()
        val minedPlaylists = minedPlaylistJobs.awaitAll()
        val directTracks = directTrackJobs.awaitAll().flatMap { (q, list) ->
            val tags = TasteMemory.inferTagsFromText(q)
            list.map { it.copy(sourceQuery = q, tags = (it.tags + tags).distinct()) }
        }

        // 4. Neighbor expansion: strictly skip random radio / UpNext / related artists on FRANCHISE_OST & unblended themes/moods.
        val spPlaylists = if (!isFranchiseOst) {
            minedPlaylists.map { it.first }.filter { it.service == ServiceSource.SPOTIFY }.take(2)
        } else emptyList()
        val anchorTracksForRadio = if (allowRandomRadio) resolvedAnchors.take(3) else emptyList()
        val seedArtists = if (!isFranchiseOst && (directive.intentMode == DjIntentMode.ARTIST_SEED || allowTasteIsland)) {
            (resolvedAnchors.map { it.artist.substringBefore(',').trim() } +
                if (allowTasteIsland) tasteContext.activeIsland?.topArtists.orEmpty() else emptyList())
                .filter { it.isNotBlank() }
                .distinct()
                .take(3)
        } else emptyList()

        val recJobs = spPlaylists.map { pl ->
            async { runCatching { gateway.recommendedForPlaylist(pl.uri, limit = 16) }.getOrDefault(emptyList()) }
        }
        val radioJobs = anchorTracksForRadio.map { t ->
            async {
                if (t.service == ServiceSource.YTM) {
                    runCatching { gateway.ytmUpNextTracks(t.id, limit = 14) }.getOrDefault(emptyList())
                } else {
                    runCatching { gateway.trackRadio(t.uri, t.service, limit = 14) }.getOrDefault(emptyList())
                }
            }
        }
        val relatedJobs = seedArtists.map { artist ->
            async { runCatching { gateway.relatedArtistTracks(artist, limit = 10) }.getOrDefault(emptyList()) }
        }

        // 5. Taste Island seed resolution ONLY when explicitly allowed.
        val islandSeedJob = if (allowTasteIsland) {
            val seeds = tasteContext.activeIsland?.seedTracks.orEmpty().take(4)
            async {
                seeds.mapNotNull { pick ->
                    val found = runCatching { gateway.searchTracks("${pick.artist} ${pick.title}", limit = 4) }
                        .getOrDefault(emptyList())
                    resolveBestAnchor(pick, found)?.copy(sourceKind = CandidateSource.TASTE_ISLAND_SEED)
                }
            }
        } else null

        val rawPool = ArrayList<CandidateTrack>(96)
        rawPool += resolvedAnchors
        minedAlbums.forEach { (_, tracks) -> rawPool += tracks }
        minedPlaylists.forEach { (_, tracks) -> rawPool += tracks }
        recJobs.awaitAll().forEach { rawPool += it }
        radioJobs.awaitAll().forEach { rawPool += it }
        relatedJobs.awaitAll().forEach { rawPool += it }
        chartJob?.await()?.let { rawPool += it }
        supermixJob?.await()?.let { rawPool += it }
        islandSeedJob?.await()?.let { rawPool += it }
        rawPool += directTracks

        val merged = deduplicateAndEnrich(rawPool).take(targetPoolSize.coerceIn(40, 80))
        RetrievalResult(
            candidates = merged,
            resolvedAnchorsCount = resolvedAnchors.size,
            minedPlaylistsCount = minedPlaylists.count { it.second.isNotEmpty() } +
                minedAlbums.count { it.second.isNotEmpty() },
        )
    }

    private fun selectTargetAlbums(
        candidates: List<Pair<String, DualCardItem>>,
        subjectTokens: Set<String>,
    ): Pair<List<Pair<String, DualCardItem>>, Boolean> {
        if (candidates.isEmpty()) return emptyList<Pair<String, DualCardItem>>() to false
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
        return if (matched.isNotEmpty()) {
            matched to true
        } else {
            candidates.take(2) to false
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

    private fun deduplicateAndEnrich(pool: List<CandidateTrack>): List<CandidateTrack> {
        val byKey = LinkedHashMap<String, CandidateTrack>()
        val counts = HashMap<String, Int>()
        for (cand in pool) {
            if (cand.title.isBlank() || cand.id.isBlank()) continue
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
                .ifEmpty { "${cand.service.name}:${cand.id}" }
            counts[canonical] = (counts[canonical] ?: 0) + 1
            val prev = byKey[canonical]
            if (prev == null) {
                val profile = cand.audioProfile ?: runCatching { analysisLookup(cand.uri) }.getOrNull()
                byKey[canonical] = cand.copy(audioProfile = profile)
            } else {
                val preferNew = (cand.isResolvedAnchor && !prev.isResolvedAnchor) ||
                    (cand.popularityScore > prev.popularityScore && !prev.isResolvedAnchor)
                val base = if (preferNew) cand else prev
                val mergedTags = (prev.tags + cand.tags).distinct()
                val boostedPop = min(1.0, max(prev.popularityScore, cand.popularityScore) + 0.08)
                byKey[canonical] = base.copy(
                    popularityScore = boostedPop,
                    tags = mergedTags,
                    isResolvedAnchor = prev.isResolvedAnchor || cand.isResolvedAnchor,
                    audioProfile = base.audioProfile ?: prev.audioProfile ?: cand.audioProfile,
                )
            }
        }
        return byKey.entries.map { (key, track) ->
            val extraOccurrences = ((counts[key] ?: 1) - 1).coerceAtLeast(0)
            val pop = min(1.0, track.popularityScore + extraOccurrences * 0.05)
            track.copy(popularityScore = pop)
        }
    }

    companion object {
        const val DEFAULT_POOL_SIZE = 72

        private val PERSONAL_BLEND_CUE_RE = Regex(
            """(?<!\p{L})(мо[йеё]м?\s+вкус\w*|под\s+(?:мой\s+)?вкус|мои\w*\s+лайк\w*|мо[её]го\s+вкус\w*|в\s+мо[её]м\s+дух\w*|из\s+моих\s+трек\w*|на\s+основе\s+моих|my\s+taste|my\s+likes|my\s+library|for\s+me)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val ALBUM_OR_OST_RE = Regex(
            """(?<!\p{L})(ost|ост|осты|саундтрек\w*|soundtrack\w*|альбом\w*|album\w*|score)(?!\p{L})""",
            RegexOption.IGNORE_CASE,
        )

        private val SUBJECT_STOPWORDS = setOf(
            "ost", "ост", "осты", "саундтрек", "саундтреки", "soundtrack", "soundtracks",
            "original", "оригинальный", "музыка", "music", "треки", "трек", "песни", "песня",
            "tracks", "songs", "альбом", "album", "score", "theme", "themes",
            "opening", "openings", "опенинг", "опенинги", "ending", "endings", "эндинг", "эндинги",
            "anime", "аниме", "game", "games", "игр", "игры", "игра", "movie", "film", "фильм", "фильма",
            "series", "сериал", "сериала", "spotify", "youtube", "playlist", "плейлист", "mix", "микс",
            "top", "топ", "best", "лучшие", "лучшее", "hits", "хиты", "популярный", "популярные",
            "из", "для", "под", "the", "and", "from", "for", "of", "in", "on", "vol", "part",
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
