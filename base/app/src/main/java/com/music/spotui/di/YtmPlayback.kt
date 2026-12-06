package com.music.spotui.di

import android.net.Uri
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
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

    fun playYtmSongs(songs: List<SongsModel>, startIndex: Int, contextName: String, contextUri: String) {
        com.music.spotui.ai.AiDjSessionManager.deactivate()
        val dual = songs.map { s ->
            val vid = s.url.removePrefix("ytmusic:track:").substringBefore('|')
            DualTrackItem(
                id = vid,
                uri = "ytmusic:track:$vid",
                title = s.title,
                artist = s.singer,
                album = s.album,
                coverUri = s.coverUri,
                durationMs = s.durationMs.toLong(),
                service = ServiceSource.YTM,
                playUrl = s.url,
                explicit = s.explicit,
            )
        }
        playYtmQueue(dual, startIndex.coerceIn(0, (dual.size - 1).coerceAtLeast(0)), contextName, contextUri)
    }

    fun playVideo(clip: VideoClipItem) {
        com.music.spotui.ai.AiDjSessionManager.deactivate()
        val track = DualTrackItem(
            id = clip.videoId,
            uri = "ytmusic:track:${clip.videoId}",
            title = clip.title,
            artist = clip.subtitle.ifBlank { "YouTube Music" },
            coverUri = clip.thumbnailUrl,
            service = ServiceSource.YTM,
            playUrl = "ytmusic:track:${clip.videoId}",
        )
        playYtmQueue(listOf(track), 0, contextName = "YouTube Music", contextUri = track.uri)
    }

    private fun playYtmQueue(
        tracks: List<DualTrackItem>,
        startIndex: Int,
        contextName: String,
        contextUri: String,
    ) {
        if (tracks.isEmpty()) return
        val safeIdx = startIndex.coerceIn(0, tracks.lastIndex)
        val picked = tracks[safeIdx]
        if (contextUri.isNotBlank()) HubRecentOpenedStore.recordOpened(contextUri)
        Graph.currentSongState.updateSongState(
            coverUri = picked.coverUri,
            title = picked.title,
            singer = picked.artist,
            playingState = true,
            songId = -(picked.id.hashCode().absoluteValue.coerceAtLeast(1)),
            songIndex = safeIdx,
            album = picked.album,
        )
        val localTracks = tracks.map { item ->
            val videoId = item.id.removePrefix("ytmusic:track:").substringBefore('|')
            val offlineKey = "$YTM_PREFIX$videoId"
            val downloaded = OfflineStore.tracks[offlineKey]?.takeIf { OfflineStore.audioFile(it).isFile }
            val uri = downloaded?.let { Uri.fromFile(OfflineStore.audioFile(it)) } ?: YtmAudioResolver.uri(
                videoId = videoId,
                title = item.title,
                artist = item.artist,
                album = item.album,
                durationMs = item.durationMs,
                cover = item.coverUri,
            )
            val artUri = downloaded?.let { OfflineStore.coverFile(it)?.let(Uri::fromFile) } ?: Uri.parse(item.coverUri)
            LocalTrack(
                id = OfflineStore.localIdOf(offlineKey),
                uri = uri,
                title = item.title,
                artist = item.artist.ifBlank { "YouTube Music" },
                album = item.album,
                durationMs = item.durationMs,
                artUri = artUri,
                trackNo = 0,
            )
        }
        LocalPlayer.play(
            list = localTracks,
            index = safeIdx,
            shuffle = false,
            context = contextName,
            contextUri = contextUri,
        )
    }

    fun openRecCard(navController: NavController, card: DualRecCard) {
        if (card.uri.isNotBlank()) HubRecentOpenedStore.recordOpened(card.uri)
        when {
            card.service == ServiceSource.SPOTIFY -> when (card.kind) {
                MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, card.id))
                MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, card.id))
                MediaKind.COLLECTION -> navController.navigate(Routes.Liked.route)
                else -> if (card.id.isNotBlank() && card.id != "liked-songs") {
                    navController.navigate(playlistRoute(card.id, card.title))
                } else {
                    navController.navigate(Routes.Liked.route)
                }
            }
            card.service == ServiceSource.YTM -> when (card.kind) {
                MediaKind.ALBUM -> navController.navigate(albumRoute(card.title, card.artist, "ytmusic:album:${card.id}"))
                MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, "ytmusic:artist:${card.id.removePrefix("ytmusic:artist:")}"))
                MediaKind.TRACK -> playDualTrack(
                    DualTrackItem(
                        id = card.id,
                        uri = card.uri,
                        title = card.title,
                        artist = card.artist,
                        coverUri = card.coverUri,
                        service = ServiceSource.YTM,
                        playUrl = card.playUrl.ifBlank { card.uri },
                    ),
                )
                else -> {
                    val cleanId = card.id.removePrefix("VL")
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
