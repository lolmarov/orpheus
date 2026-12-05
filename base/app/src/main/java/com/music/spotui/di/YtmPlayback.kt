package com.music.spotui.di

import android.net.Uri
import android.widget.Toast
import androidx.navigation.NavController
import app.myspoti.api.MediaKind
import app.myspoti.engine.R
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecentItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.absoluteValue

/**
 * Coordinates playback & navigation for dual-source items (Spotify & YouTube Music).
 * Spotify tracks delegate directly to [SongPlayer]; YouTube Music tracks resolve their audio stream
 * via [YouTubeSource] and play through [LocalPlayer] so mini-player, full-player, notification, and
 * lock screen stay unified.
 */
object YtmPlayback {

    fun playDualTrack(track: DualTrackItem, queue: List<DualTrackItem> = listOf(track), contextName: String = "", contextUri: String = "") {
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
        val picked = tracks[startIndex.coerceIn(0, tracks.lastIndex)]
        if (contextUri.isNotBlank()) HubRecentOpenedStore.recordOpened(contextUri)
        Graph.currentSongState.updateSongState(
            coverUri = picked.coverUri,
            title = picked.title,
            singer = picked.artist,
            playingState = true,
            songId = -(picked.id.hashCode().absoluteValue.coerceAtLeast(1)),
            songIndex = startIndex,
            album = picked.album,
        )
        AppScope.launch(Dispatchers.IO) {
            val resolved = tracks.take(20).mapNotNull { item ->
                val videoId = item.id.removePrefix("ytmusic:track:")
                val streamUrl = runCatching {
                    val info = YouTubeSource.info("https://www.youtube.com/watch?v=$videoId")
                    info.audioStreams.maxByOrNull { it.averageBitrate }?.content
                }.getOrNull()
                if (streamUrl.isNullOrBlank()) null
                else LocalTrack(
                    id = -(videoId.hashCode().toLong().absoluteValue.coerceAtLeast(10_000L)),
                    uri = Uri.parse(streamUrl),
                    title = item.title,
                    artist = item.artist.ifBlank { "YouTube Music" },
                    album = item.album,
                    durationMs = item.durationMs,
                    artUri = Uri.parse(item.coverUri),
                    trackNo = 0,
                )
            }
            withContext(Dispatchers.Main) {
                if (resolved.isEmpty()) {
                    Toast.makeText(Graph.app, Graph.app.getString(R.string.page_load_failed), Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val targetIdx = resolved.indexOfFirst {
                    it.id == -(picked.id.hashCode().toLong().absoluteValue.coerceAtLeast(10_000L))
                }.coerceAtLeast(0)
                LocalPlayer.play(
                    list = resolved,
                    index = targetIdx,
                    shuffle = false,
                    context = contextName,
                    contextUri = contextUri,
                )
            }
        }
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
                MediaKind.ARTIST -> navController.navigate(artistRoute(card.title, card.id))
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

    private val AppScope = app.myspoti.host.android.MyspotiRuntime.scope
}
