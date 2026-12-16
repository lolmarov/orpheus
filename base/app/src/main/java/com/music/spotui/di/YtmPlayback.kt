package com.music.spotui.di

import android.net.Uri
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.preferences.OfflineModePref
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecentItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import kotlin.math.absoluteValue

/**
 * Coordinates playback & navigation for dual-source items (Spotify & YouTube Music).
 * Spotify tracks delegate directly to [SongPlayer]; YouTube Music tracks resolve their audio stream
 * via [YouTubeSource] and play through [LocalPlayer] so mini-player, full-player, notification, and
 * lock screen stay unified.
 */
object YtmPlayback {

    fun playDualTrack(track: DualTrackItem, queue: List<DualTrackItem> = listOf(track), contextName: String = "", contextUri: String = "") {
        com.music.spotui.ai.AiDjSessionManager.deactivate()
        if (track.service == ServiceSource.SPOTIFY) {
            val songs = queue.filter { it.service == ServiceSource.SPOTIFY }.map { t ->
                SongsModel(
                    id = t.uri.hashCode() and 0x7fffffff,
                    title = t.title,
                    album = t.album,
                    singer = t.artist,
                    coverUri = t.coverUri,
                    url = t.playUrl,
                    spotifyTrackId = t.id,
                    explicit = t.explicit,
                    durationMs = t.durationMs.toInt(),
                )
            }
            if (!OfflineStore.isOnline(Graph.app) || com.music.spotui.data.DataSaver.active) {
                val pickedSong = songs.firstOrNull { it.spotifyTrackId == track.id } ?: SongsModel(
                    id = track.uri.hashCode() and 0x7fffffff,
                    title = track.title,
                    album = track.album,
                    singer = track.artist,
                    coverUri = track.coverUri,
                    url = track.playUrl,
                    spotifyTrackId = track.id,
                    explicit = track.explicit,
                    durationMs = track.durationMs.toInt(),
                )
                val pickedDl = OfflineStore.forPlayback(pickedSong)
                if (pickedDl == null) {
                    android.widget.Toast.makeText(Graph.app, Graph.app.getString(app.myspoti.engine.R.string.offline_track_not_downloaded), android.widget.Toast.LENGTH_SHORT).show()
                    return
                }
                val localTracks = songs.mapNotNull { OfflineStore.forPlayback(it) }.ifEmpty { listOf(pickedDl) }
                val idx = localTracks.indexOfFirst { it.playbackKey == pickedDl.playbackKey }.coerceAtLeast(0)
                LocalPlayer.play(localTracks.map(OfflineStore::toLocalTrack), idx, shuffle = false, context = contextName, contextUri = contextUri)
                return
            }
            SongPlayer.playSong(track.playUrl, contextUri = contextUri.ifBlank { null }, songs = songs.ifEmpty { null }, alone = contextUri.isBlank())
            return
        }

        val ytmQueue = queue.filter { it.service == ServiceSource.YTM }.ifEmpty { listOf(track) }
        val startIndex = ytmQueue.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
        playYtmQueue(
            tracks = ytmQueue,
            startIndex = startIndex,
            contextName = contextName.ifBlank { "YouTube Music" },
            contextUri = contextUri.ifBlank { track.uri },
        )
    }

    fun playYtmSongs(
        songs: List<SongsModel>,
        startIndex: Int,
        contextName: String,
        contextUri: String,
        preferOffline: Boolean = OfflineModePref.isPreferOffline(contextUri),
        startMs: Long = 0L,
        paused: Boolean = false,
        shuffle: Boolean = false,
    ) {
        com.music.spotui.ai.AiDjSessionManager.deactivate()
        val dual = songs.map { s ->
            val vid = s.url.removePrefix("ytmusic:track:").substringBefore('|')
            val trackUri = "ytmusic:track:$vid"
            DualTrackItem(
                id = vid,
                uri = trackUri,
                title = s.title,
                artist = s.singer,
                album = s.album,
                coverUri = app.myspoti.api.resolveYtmCoverUri(s.coverUri, s.url.ifBlank { trackUri }),
                durationMs = s.durationMs.toLong(),
                service = ServiceSource.YTM,
                playUrl = s.url,
                explicit = s.explicit,
            )
        }
        playYtmQueue(
            tracks = dual,
            startIndex = startIndex.coerceIn(0, (dual.size - 1).coerceAtLeast(0)),
            contextName = contextName,
            contextUri = contextUri,
            preferOffline = preferOffline,
            startMs = startMs,
            paused = paused,
            shuffle = shuffle,
        )
    }

    fun playVideo(clip: VideoClipItem) {
        com.music.spotui.ai.AiDjSessionManager.deactivate()
        val trackUri = "ytmusic:track:${clip.videoId}"
        val track = DualTrackItem(
            id = clip.videoId,
            uri = trackUri,
            title = clip.title,
            artist = clip.subtitle.ifBlank { "YouTube Music" },
            coverUri = app.myspoti.api.resolveYtmCoverUri(clip.thumbnailUrl, trackUri),
            service = ServiceSource.YTM,
            playUrl = trackUri,
        )
        playYtmQueue(listOf(track), 0, contextName = "YouTube Music", contextUri = track.uri)
    }

    private fun playYtmQueue(
        tracks: List<DualTrackItem>,
        startIndex: Int,
        contextName: String,
        contextUri: String,
        preferOffline: Boolean = OfflineModePref.isPreferOffline(contextUri),
        startMs: Long = 0L,
        paused: Boolean = false,
        shuffle: Boolean = false,
    ) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val picked = tracks[safeIdx]
        val online = OfflineStore.isOnline(Graph.app) && !DataSaver.active
        val allowLocal = !online || preferOffline

        val localTracks: List<LocalTrack>
        val playIdx: Int
        if (!online) {
            val downloadedWithItem = tracks.mapIndexedNotNull { idx, item ->
                val videoId = item.id.removePrefix("ytmusic:track:").substringBefore('|')
                val offlineKey = "$YTM_PREFIX$videoId"
                val dl = OfflineStore.findDownloaded(item.title, item.artist, item.durationMs, offlineKey, item.album)
                    ?.takeIf { OfflineStore.audioFile(it).isFile }
                    ?: return@mapIndexedNotNull null
                idx to OfflineStore.toLocalTrack(dl.forPlayback(offlineKey))
            }
            val pickedPos = downloadedWithItem.indexOfFirst { it.first == safeIdx }
            if (pickedPos < 0) {
                android.widget.Toast.makeText(
                    Graph.app,
                    Graph.app.getString(app.myspoti.engine.R.string.offline_track_not_downloaded),
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                return
            }
            localTracks = downloadedWithItem.map { it.second }
            playIdx = pickedPos
        } else {
            localTracks = tracks.map { item ->
                val videoId = item.id.removePrefix("ytmusic:track:").substringBefore('|')
                val itemCover = app.myspoti.api.resolveYtmCoverUri(
                    item.coverUri,
                    item.playUrl.ifBlank { item.uri.ifBlank { "ytmusic:track:$videoId" } },
                )
                toLocalYtmTrack(
                    videoId = videoId,
                    title = item.title,
                    artist = item.artist,
                    album = item.album,
                    durationMs = item.durationMs,
                    coverUri = itemCover,
                    preferLocal = allowLocal,
                )
            }
            playIdx = safeIdx
        }

        val pickedCover = app.myspoti.api.resolveYtmCoverUri(picked.coverUri, picked.playUrl.ifBlank { picked.uri })
        if (contextUri.isNotBlank()) HubRecentOpenedStore.recordOpened(contextUri)
        Graph.currentSongState.updateSongState(
            coverUri = pickedCover,
            title = picked.title,
            singer = picked.artist,
            playingState = !paused,
            songId = -(picked.id.hashCode().absoluteValue.coerceAtLeast(1)),
            songIndex = playIdx,
            album = picked.album,
        )
        LocalPlayer.play(
            list = localTracks,
            index = playIdx,
            shuffle = shuffle,
            context = contextName,
            contextUri = contextUri,
            startMs = startMs,
            paused = paused,
        )
    }

    internal fun toLocalYtmTrack(
        song: SongsModel,
        preferLocal: Boolean = !OfflineStore.isOnline(Graph.app) || DataSaver.active || OfflineModePref.isPreferOffline(LocalPlayer.contextUri),
    ): LocalTrack {
        val videoId = song.url.removePrefix("ytmusic:track:").substringBefore('|').trim()
        val cover = app.myspoti.api.resolveYtmCoverUri(song.coverUri, song.url.ifBlank { "ytmusic:track:$videoId" })
        return toLocalYtmTrack(
            videoId = videoId,
            title = song.title,
            artist = song.singer,
            album = song.album,
            durationMs = song.durationMs.toLong(),
            coverUri = cover,
            preferLocal = preferLocal,
        )
    }

    private fun toLocalYtmTrack(
        videoId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
        coverUri: String,
        preferLocal: Boolean,
    ): LocalTrack {
        val offlineKey = "$YTM_PREFIX$videoId"
        val downloaded = if (preferLocal) {
            OfflineStore.findDownloaded(title, artist, durationMs, offlineKey, album)
                ?.takeIf { OfflineStore.audioFile(it).isFile }
        } else null
        if (downloaded != null) return OfflineStore.toLocalTrack(downloaded.forPlayback(offlineKey))
        return LocalTrack(
            id = OfflineStore.localIdOf(offlineKey),
            uri = YtmAudioResolver.uri(
                videoId = videoId,
                title = title,
                artist = artist,
                album = album,
                durationMs = durationMs,
                cover = coverUri,
            ),
            title = title,
            artist = artist.ifBlank { "YouTube Music" },
            album = album,
            durationMs = durationMs,
            artUri = Uri.parse(coverUri),
            trackNo = 0,
        )
    }

    fun openRecCard(navController: NavController, card: DualRecCard) {
        if (card.uri.isNotBlank()) HubRecentOpenedStore.recordOpened(card.uri)
        when {
            card.service == ServiceSource.SPOTIFY -> when (card.kind) {
                MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, card.id))
                MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, card.id))
                MediaKind.COLLECTION -> navController.navigate(Routes.Liked.route)
                MediaKind.TRACK -> {
                    val cleanId = card.id.removePrefix("spotify:track:").trim()
                    val uri = card.uri.ifBlank { "spotify:track:$cleanId" }
                    val playUrl = card.playUrl.ifBlank {
                        SongPlayer.buildSpotifyPlayQuery(cleanId, card.title, card.artist)
                    }
                    playDualTrack(
                        DualTrackItem(
                            id = cleanId,
                            uri = uri,
                            title = card.title,
                            artist = card.artist,
                            coverUri = card.coverUri,
                            service = ServiceSource.SPOTIFY,
                            playUrl = playUrl,
                        ),
                    )
                }
                else -> if (card.id.isNotBlank() && card.id != "liked-songs") {
                    navController.navigate(playlistRoute(card.id, card.title))
                } else {
                    navController.navigate(Routes.Liked.route)
                }
            }
            card.service == ServiceSource.YTM -> when (card.kind) {
                MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, "ytmusic:album:${card.id.removePrefix("ytmusic:album:")}"))
                MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, "ytmusic:artist:${card.id.removePrefix("ytmusic:artist:")}"))
                MediaKind.TRACK -> playDualTrack(
                    DualTrackItem(
                        id = card.id.removePrefix("ytmusic:track:").substringBefore('|').trim(),
                        uri = card.uri,
                        title = card.title,
                        artist = card.artist,
                        coverUri = app.myspoti.api.resolveYtmCoverUri(card.coverUri, card.playUrl.ifBlank { card.uri.ifBlank { card.id } }),
                        service = ServiceSource.YTM,
                        playUrl = card.playUrl.ifBlank { card.uri },
                    ),
                )
                else -> {
                    val cleanId = card.id.removePrefix("ytmusic:playlist:").removePrefix("VL")
                    if (cleanId == "LM") navController.navigate(Routes.LikedYtm.route)
                    else navController.navigate(playlistRoute("ytmusic:playlist:$cleanId", card.title))
                }
            }
        }
    }

    fun openRecentItem(navController: NavController, item: DualRecentItem) {
        if (item.uri.isNotBlank()) HubRecentOpenedStore.recordOpened(item.uri)
        if (item.kind == MediaKind.TRACK && item.playUrl.isNotBlank()) {
            playDualTrack(
                DualTrackItem(
                    id = item.id,
                    uri = item.uri,
                    title = item.title,
                    artist = item.artist.ifBlank { item.subtitle },
                    coverUri = item.coverUri,
                    service = item.service,
                    playUrl = item.playUrl,
                ),
            )
            return
        }
        openRecCard(
            navController,
            DualRecCard(
                id = item.id,
                uri = item.uri,
                title = item.title,
                subtitle = item.subtitle,
                coverUri = item.coverUri,
                service = item.service,
                kind = item.kind,
                artist = item.artist,
                playUrl = item.playUrl,
            ),
        )
    }
}
