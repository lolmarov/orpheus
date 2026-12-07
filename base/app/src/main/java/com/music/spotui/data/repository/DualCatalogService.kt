package com.music.spotui.data.repository

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.myspoti.api.MediaKind
import app.myspoti.api.best
import app.myspoti.api.bestCoverUrl
import app.myspoti.host.android.Logbook
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.SpotifySync
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.DoubleLikePref
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
)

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
    private val scope = MyspotiRuntime.scope
    private val main = Handler(Looper.getMainLooper())

    private val doubleLikeEngine = DoubleLikeEngine(
        likeSpotify = { trackId, liked ->
            main.post { SongPlayer.setTrackSaved(trackId, liked) }
            true
        },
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
        searchSpotify = { query ->
            if (!MyspotiRuntime.api.ready.value) return@DoubleLikeEngine emptyList()
            runCatching { MyspotiRuntime.api.search.tracks(query, 0, 12).items }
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
        },
        searchYtm = { query ->
            if (!YtmSessionManager.signedIn.value) return@DoubleLikeEngine emptyList()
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
        },
    )

    fun serviceOf(song: SongsModel): ServiceSource =
        if (song.url.startsWith("ytmusic:") || song.spotifyTrackId.startsWith("ytm:")) ServiceSource.YTM
        else ServiceSource.SPOTIFY

    fun trackIdOf(song: SongsModel): String = when (serviceOf(song)) {
        ServiceSource.YTM -> song.url.removePrefix("ytmusic:track:").substringBefore('|')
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
            coverUri = track.coverUri,
            url = "ytmusic:track:${track.id}",
            spotifyTrackId = "",
            explicit = track.explicit,
            durationMs = track.durationMs.toInt(),
        )
    }

    fun isDualTrackLiked(track: DualTrackItem): Boolean {
        val uri = if (track.service == ServiceSource.YTM) "ytmusic:track:${track.id}" else "spotify:track:${track.id}"
        return SongPlayer.library[uri] == true
    }

    suspend fun search(query: String): DualSearchResult {
        val q = query.trim()
        val status = AccountRepository.status.value
        val spConnected = status.spotifyConnected && MyspotiRuntime.api.ready.value
        val ytmConnected = status.ytmConnected
        if (q.isBlank()) {
            return DualSearchResult(spotifyConnected = spConnected, ytmConnected = ytmConnected)
        }
        return withContext(Dispatchers.IO) {
            coroutineScope {
                val spDef = if (spConnected) {
                    async { runCatching { MyspotiRuntime.api.search.all(q, limit = 15) }.getOrNull() }
                } else null
                val ytDef = if (ytmConnected) {
                    async { runCatching { YtmSessionManager.metadata.all(q, limit = 15) }.getOrNull() }
                } else null
                val ytVideosDef = if (ytmConnected) {
                    async { runCatching { YtmSessionManager.library.searchVideos(q) }.getOrDefault(emptyList()) }
                } else null

                val spRes = spDef?.await()
                val ytRes = ytDef?.await()
                val ytVideos = ytVideosDef?.await().orEmpty()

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
                                playUrl = SongPlayer.buildSpotifyPlayQuery(id, t.name, artist),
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

                val ytBucket = if (ytRes != null) {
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
                                coverUri = t.bestCoverUrl(200),
                                durationMs = t.durationMs,
                                service = ServiceSource.YTM,
                                playUrl = t.uri,
                                explicit = t.explicit,
                            )
                        },
                        videos = ytVideos.map { v ->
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
                    spotifyConnected = spConnected,
                    ytmConnected = ytmConnected,
                    spotify = spBucket,
                    ytm = ytBucket,
                )
            }
        }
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

    private suspend fun setYtmTrackLikedAwait(
        videoId: String,
        title: String = "",
        artist: String = "",
        durationMs: Long = 0L,
        liked: Boolean,
    ): Boolean {
        val cleanId = DoubleLikePolicy.cleanTrackId(ServiceSource.YTM, videoId)
        if (cleanId.isBlank()) return false
        com.music.spotui.ai.PlaybackTelemetry.onExplicitLike(cleanId, artist, title, liked)
        val uri = "ytmusic:track:$cleanId"
        main.post {
            SongPlayer.library[uri] = liked
            if (SongPlayer.nowPlaying.value.uri == uri || LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) == cleanId) {
                SongPlayer.updateCurrentLikeVisual(liked)
            }
        }
        val ok = runCatching {
            if (liked) YtmSessionManager.library.like(cleanId)
            else YtmSessionManager.library.removeLike(cleanId)
        }.onFailure {
            Logbook.log("ytmusic: like($cleanId, $liked) failed: ${it.message}")
        }.isSuccess
        if (!ok) {
            main.post {
                SongPlayer.library[uri] = !liked
                if (SongPlayer.nowPlaying.value.uri == uri || LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) == cleanId) {
                    SongPlayer.updateCurrentLikeVisual(!liked)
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
                val ok = runCatching { YtmSessionManager.library.addToPlaylist(playlistId, trackId) }.isSuccess
                withContext(Dispatchers.Main) { onDone(ok) }
            }
        }
    }
}
