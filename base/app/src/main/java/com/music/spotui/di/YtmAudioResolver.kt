package com.music.spotui.di

import android.net.Uri
import app.myspoti.extensions.AudioStream
import com.music.spotui.data.offline.ExtStreamCache
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.extensions.Extensions
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal data class YtmTrackRequest(
    val videoId: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val cover: String? = null,
)

/**
 * Core resolver engine for YouTube Music audio streams (JVM-testable).
 *
 * Queries enabled `audio-source` extensions first when metadata is available, falls back cleanly
 * to [fetchYoutube] when extensions return null or throw, and keeps cache invalidation uniform
 * across extension and fallback entries.
 */
internal class YtmResolverEngine(
    private val hasAudioExtension: () -> Boolean,
    private val askExtension: (YtmTrackRequest, ahead: Boolean) -> AudioStream?,
    private val fetchYoutube: (videoId: String, durationMs: Long, forceRefresh: Boolean) -> AudioStream?,
    private val onEvictCache: (cleanId: String) -> Unit = {},
    private val onEvictAllExcept: (keepCleanId: String?) -> Unit = {},
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val extensionLeadMs: Long = 1_500L,
) {
    private companion object {
        const val TTL_MS = 20 * 60_000L
    }

    private data class CachedStream(
        val stream: AudioStream,
        val fromExtension: Boolean,
        val atMs: Long,
    ) {
        fun isFresh(nowMs: Long): Boolean =
            nowMs - atMs < stream.keepMs(TTL_MS)
    }

    private val cache = ConcurrentHashMap<String, CachedStream>()
    private val inFlightLocks = Array(32) { Any() }

    fun normalizeId(raw: String): String =
        raw.removePrefix("ytmusic:track:").substringBefore('|').trim()

    fun streamOf(videoId: String): AudioStream? =
        cache[normalizeId(videoId)]?.stream

    fun invalidate(videoId: String) {
        val clean = normalizeId(videoId)
        if (clean.isNotBlank()) {
            cache.remove(clean)
            onEvictCache(clean)
        }
    }

    fun forgetAll() {
        cache.clear()
        onEvictAllExcept(null)
    }

    fun forgetAllBut(playingVideoId: String?) {
        val clean = playingVideoId?.let(::normalizeId)?.takeIf { it.isNotBlank() }
        // Drop both extension and fallback entries for non-playing tracks so newly enabled/disabled
        // audio-source extensions apply immediately on the next queued track.
        cache.entries.removeIf { (k, _) -> k != clean }
        onEvictAllExcept(clean)
    }

    fun resolveBlocking(
        request: YtmTrackRequest,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
    ): AudioStream? {
        val cleanId = normalizeId(request.videoId)
        if (cleanId.isBlank()) return null
        if (!forceRefresh) {
            cache[cleanId]?.takeIf { it.isFresh(clockMs()) }?.let { return it.stream }
        } else {
            cache.remove(cleanId)
            onEvictCache(cleanId)
        }
        val lock = inFlightLocks[(cleanId.hashCode() and 0x7fffffff) % inFlightLocks.size]
        return synchronized(lock) {
            if (!forceRefresh) {
                cache[cleanId]?.takeIf { it.isFresh(clockMs()) }?.let { return@synchronized it.stream }
            }
            fun nativeStream() = runCatching {
                fetchYoutube(cleanId, request.durationMs, forceRefresh)
            }.getOrNull()?.takeIf { it.url.isNotBlank() }
            fun preferredStream() = runCatching {
                    askExtension(request.copy(videoId = cleanId), ahead)
                }.getOrNull()?.takeIf { it.url.isNotBlank() || !it.manifest.isNullOrBlank() }
            val result = if (hasAudioExtension() && request.title.isNotBlank()) {
                resolvePreferred(::preferredStream, ::nativeStream)
            } else nativeStream() to false
            result.first?.also { cache[cleanId] = CachedStream(it, result.second, clockMs()) }
        }
    }

    private val lookups = kotlinx.coroutines.CoroutineScope(Dispatchers.IO + kotlinx.coroutines.SupervisorJob())

    // Race only address resolution. A failed lookup must not discard a valid slower source.
    private fun resolvePreferred(
        preferred: () -> AudioStream?,
        fallback: () -> AudioStream?,
    ): Pair<AudioStream?, Boolean> = runBlocking {
        val ext = lookups.async { runInterruptible { preferred() } }
        try {
            val early = withTimeoutOrNull(extensionLeadMs) { ext.await() to true }
            if (early != null) return@runBlocking if (early.first != null) early else fallback() to false
            val yt = lookups.async { runInterruptible { fallback() } }
            try {
                val first = select<Pair<AudioStream?, Boolean>> {
                    ext.onAwait { it to true }
                    yt.onAwait { it to false }
                }
                when {
                    first.first != null -> first
                    first.second -> yt.await() to false
                    else -> ext.await() to true
                }
            } finally {
                yt.cancel()
            }
        } finally {
            ext.cancel()
        }
    }
}

/**
 * Lazy audio stream resolver for YouTube Music tracks (`ytmusic://track/<videoId>`).
 *
 * Checks enabled `audio-source` extensions first (e.g. Monochrome / FLAC / lossless providers)
 * using track metadata, and seamlessly falls back to [YouTubeSource] when no extension is
 * installed or none matches the recording.
 */
object YtmAudioResolver {
    const val SCHEME = "ytmusic"

    private val engine = YtmResolverEngine(
        hasAudioExtension = { Extensions.hasAudioSource() },
        askExtension = { req, ahead ->
            val trackInfo = Extensions.trackInfo(
                trackId = "$YTM_PREFIX${req.videoId}",
                title = req.title,
                artist = req.artist,
                album = req.album,
                durationMs = req.durationMs,
                cover = req.cover,
            )
            Extensions.audioBlocking(trackInfo, ahead = ahead)
        },
        fetchYoutube = { cleanId, durationMs, forceRefresh ->
            val info = YouTubeSource.info("https://www.youtube.com/watch?v=$cleanId", fresh = forceRefresh)
            val best = info.audioStreams
                .filter { it.content.isNotBlank() }
                .maxByOrNull { it.averageBitrate }
                ?: return@YtmResolverEngine null
            val kbps = best.averageBitrate.takeIf { it > 0 }
            val rawCodec = best.codec?.lowercase().orEmpty()
            val mime = best.format?.mimeType?.lowercase().orEmpty()
            val suffix = best.format?.suffix?.lowercase().orEmpty()
            val codec = when {
                "opus" in rawCodec || "opus" in mime || suffix == "webm" -> "opus"
                "mp4a" in rawCodec || "aac" in rawCodec || "mp4a" in mime || suffix == "m4a" -> "aac"
                "vorbis" in rawCodec || suffix == "ogg" -> "ogg"
                rawCodec.isNotBlank() -> rawCodec.substringBefore('.').takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) }
                else -> suffix.takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) }
            }
            AudioStream(
                url = best.content,
                headers = emptyMap(),
                mimeType = best.format?.mimeType,
                durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
                providerId = "ytmusic",
                codec = codec,
                source = kbps?.let { "YouTube Music · $it kbit/s" } ?: "YouTube Music",
            )
        },
        onEvictCache = { cleanId -> ExtStreamCache.evict("ytm:$cleanId") },
        onEvictAllExcept = { keepId ->
            ExtStreamCache.evictAllExcept(
                keepKeys = if (keepId.isNullOrBlank()) emptySet() else setOf("ytm:$keepId"),
                prefixes = setOf("ytm:"),
            )
        },
    )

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

    fun streamOf(videoId: String): AudioStream? = engine.streamOf(videoId)

    fun invalidate(videoId: String) = engine.invalidate(videoId)

    fun forgetAll() = engine.forgetAll()

    fun forgetAllBut(playingVideoId: String?) = engine.forgetAllBut(playingVideoId)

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
        val cleanId = videoIdFromUri(uri)
        if (cleanId.isBlank()) return null
        val req = YtmTrackRequest(
            videoId = cleanId,
            title = uri.getQueryParameter("title").orEmpty(),
            artist = uri.getQueryParameter("artist").orEmpty(),
            album = uri.getQueryParameter("album").orEmpty(),
            durationMs = uri.getQueryParameter("duration")?.toLongOrNull() ?: 0L,
            cover = uri.getQueryParameter("cover"),
        )
        return engine.resolveBlocking(req, forceRefresh = forceRefresh, ahead = ahead)
    }
}
