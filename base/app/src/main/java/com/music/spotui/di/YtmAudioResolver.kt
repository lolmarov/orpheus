package com.music.spotui.di

import android.net.Uri
import app.myspoti.extensions.AudioStream
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.extensions.Extensions
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Lazy audio stream resolver for YouTube Music tracks (`ytmusic://track/<videoId>`).
 *
 * Checks enabled `audio-source` extensions first (e.g. Monochrome / FLAC / lossless providers)
 * using track metadata, and seamlessly falls back to [YouTubeSource] when no extension is
 * installed or none matches the recording.
 */
object YtmAudioResolver {
    const val SCHEME = "ytmusic"
    private const val TTL_MS = 20 * 60_000L

    private data class CachedStream(
        val stream: AudioStream,
        val fromExtension: Boolean,
        val atMs: Long = System.currentTimeMillis(),
    ) {
        fun isFresh(nowMs: Long = System.currentTimeMillis()): Boolean =
            nowMs - atMs < stream.keepMs(TTL_MS)
    }

    private val cache = ConcurrentHashMap<String, CachedStream>()
    private val inFlightLocks = ConcurrentHashMap<String, Any>()

    fun uri(
        videoId: String,
        title: String = "",
        artist: String = "",
        album: String = "",
        durationMs: Long = 0L,
        cover: String = "",
    ): Uri = Uri.Builder()
        .scheme(SCHEME)
        .authority("track")
        .appendPath(videoId)
        .apply {
            if (title.isNotBlank()) appendQueryParameter("title", title)
            if (artist.isNotBlank()) appendQueryParameter("artist", artist)
            if (album.isNotBlank()) appendQueryParameter("album", album)
            if (durationMs > 0L) appendQueryParameter("duration", durationMs.toString())
            if (cover.isNotBlank()) appendQueryParameter("cover", cover)
        }
        .build()

    fun videoIdFromUri(uri: Uri?): String =
        uri?.takeIf { it.scheme == SCHEME }?.lastPathSegment.orEmpty()

    fun streamOf(videoId: String): AudioStream? =
        cache[videoId.removePrefix("ytmusic:track:").substringBefore('|').trim()]?.stream

    fun invalidate(videoId: String) {
        if (videoId.isNotBlank()) cache.remove(videoId)
    }

    fun forgetAll() = cache.clear()

    fun forgetAllBut(playingVideoId: String?) {
        val clean = playingVideoId?.removePrefix("ytmusic:track:")?.substringBefore('|')?.trim()
        cache.entries.removeIf { (k, v) -> v.fromExtension && k != clean }
    }

    suspend fun resolve(videoId: String, forceRefresh: Boolean = false): String? =
        withContext(Dispatchers.IO) { resolveBlocking(videoId, forceRefresh) }

    suspend fun resolveStream(uri: Uri, forceRefresh: Boolean = false, ahead: Boolean = false): AudioStream? =
        withContext(Dispatchers.IO) { resolveStreamBlocking(uri, forceRefresh, ahead) }

    fun resolveBlocking(videoId: String, forceRefresh: Boolean = false): String? =
        resolveStreamBlocking(uri(videoId), forceRefresh = forceRefresh, ahead = false)?.url?.takeIf { it.isNotBlank() }

    fun resolveStreamBlocking(
        uri: Uri,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
    ): AudioStream? {
        val cleanId = videoIdFromUri(uri).removePrefix("ytmusic:track:").substringBefore('|').trim()
        if (cleanId.isBlank()) return null
        if (!forceRefresh) {
            cache[cleanId]?.takeIf { it.isFresh() }?.let { return it.stream }
        } else {
            cache.remove(cleanId)
        }
        val lock = inFlightLocks.computeIfAbsent(cleanId) { Any() }
        return synchronized(lock) {
            if (!forceRefresh) {
                cache[cleanId]?.takeIf { it.isFresh() }?.let { return@synchronized it.stream }
            }
            val title = uri.getQueryParameter("title").orEmpty()
            val artist = uri.getQueryParameter("artist").orEmpty()
            val album = uri.getQueryParameter("album").orEmpty()
            val durationMs = uri.getQueryParameter("duration")?.toLongOrNull() ?: 0L
            val cover = uri.getQueryParameter("cover")

            if (Extensions.hasAudioSource() && title.isNotBlank()) {
                val trackInfo = Extensions.trackInfo(
                    trackId = "$YTM_PREFIX$cleanId",
                    title = title,
                    artist = artist,
                    album = album,
                    durationMs = durationMs,
                    cover = cover,
                )
                val extStream = runCatching { Extensions.audioBlocking(trackInfo, ahead = ahead) }.getOrNull()
                if (extStream != null) {
                    cache[cleanId] = CachedStream(extStream, fromExtension = true)
                    return@synchronized extStream
                }
            }

            val ytStream = runCatching {
                val info = YouTubeSource.info("https://www.youtube.com/watch?v=$cleanId", fresh = forceRefresh)
                val best = info.audioStreams
                    .filter { it.content.isNotBlank() }
                    .maxByOrNull { it.averageBitrate }
                    ?: return@runCatching null
                val kbps = best.averageBitrate.takeIf { it > 0 }
                val codec = best.format?.suffix?.lowercase()?.takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) }
                AudioStream(
                    url = best.content,
                    headers = emptyMap(),
                    mimeType = best.format?.mimeType,
                    durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
                    providerId = "ytmusic",
                    codec = codec,
                    source = kbps?.let { "YouTube Music · $it kbit/s" } ?: "YouTube Music",
                )
            }.getOrNull()

            if (ytStream != null) {
                cache[cleanId] = CachedStream(ytStream, fromExtension = false)
            }
            ytStream
        }
    }
}
