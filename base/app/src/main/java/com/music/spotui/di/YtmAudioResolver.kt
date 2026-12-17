package com.music.spotui.di

import android.net.Uri
import app.myspoti.extensions.AudioStream
import com.music.spotui.data.offline.ExtStreamCache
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
    private val onResolved: (cleanId: String, stream: AudioStream) -> Unit = { _, _ -> },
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

    internal fun updateCached(videoId: String, updated: AudioStream): Boolean {
        val clean = normalizeId(videoId)
        if (clean.isBlank()) return false
        val prev = cache[clean] ?: return false
        cache[clean] = prev.copy(stream = updated)
        return true
    }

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
            result.first?.also {
                cache[cleanId] = CachedStream(it, result.second, clockMs())
                onResolved(cleanId, it)
            }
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

/** Orpheus resolves streaming audio directly from the selected YouTube video. */
object YtmAudioResolver {
    const val SCHEME = "ytmusic"

    private val engine = YtmResolverEngine(
        hasAudioExtension = { false },
        askExtension = { _, _ -> null },
        fetchYoutube = { cleanId, durationMs, forceRefresh ->
            val info = YouTubeSource.info("https://www.youtube.com/watch?v=$cleanId", fresh = forceRefresh)
            val best = info.audioStreams
                .filter { it.content.isNotBlank() }
                .maxByOrNull { stream ->
                    stream.averageBitrate.takeIf { it > 0 } ?: (stream.bitrate / 1000).takeIf { it > 0 } ?: 0
                }
            if (best != null) {
                val kbps = best.averageBitrate.takeIf { it > 0 }
                    ?: (best.bitrate / 1000).takeIf { it > 0 }
                    ?: best.quality?.let { q -> Regex("(\\d{2,4})\\s*(?:kbps|kbit/s)", RegexOption.IGNORE_CASE).find(q)?.groupValues?.get(1)?.toIntOrNull() }
                    ?: best.itagItem?.averageBitrate?.takeIf { it > 0 }
                val codec = resolveCodecName(
                    rawCodec = best.codec,
                    mimeType = best.format?.mimeType,
                    suffix = best.format?.suffix,
                )
                val resolvedMime = best.format?.mimeType ?: when (codec) {
                    "opus" -> "audio/webm"
                    "aac" -> "audio/mp4"
                    "ogg" -> "audio/ogg"
                    else -> null
                }
                val headers = com.music.spotui.video.YouTubeClipResolver.streamHeaders(best.content)
                return@YtmResolverEngine AudioStream(
                    url = best.content,
                    headers = headers,
                    mimeType = resolvedMime,
                    durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
                    providerId = "ytmusic",
                    codec = codec,
                    source = buildYtmSourceLabel(codec = codec, kbps = kbps),
                )
            }
            val muxed = info.videoStreams
                .filter { it.content.isNotBlank() && !it.isVideoOnly }
                .minByOrNull { it.resolution?.filter(Char::isDigit)?.toIntOrNull() ?: Int.MAX_VALUE }
                ?: return@YtmResolverEngine null
            AudioStream(
                url = muxed.content,
                headers = com.music.spotui.video.YouTubeClipResolver.streamHeaders(muxed.content),
                mimeType = muxed.format?.mimeType ?: "video/mp4",
                durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
                providerId = "ytmusic",
                codec = "aac",
                source = "YouTube Music",
            )
        },
        onEvictCache = { cleanId -> ExtStreamCache.evict(ExtStreamCache.youtubeKey(cleanId)) },
        onEvictAllExcept = { keepId ->
            ExtStreamCache.evictAllExcept(
                keepKeys = if (keepId.isNullOrBlank()) emptySet() else setOf(ExtStreamCache.youtubeKey(keepId)),
                prefixes = setOf("ytm:"),
            )
        },
        onResolved = { _, _ ->
            runCatching {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    com.music.spotui.extensions.ExtensionAudio.answers.intValue++
                }
            }
        },
    )

    internal fun resolveCodecName(
        rawCodec: String?,
        mimeType: String?,
        suffix: String? = null,
    ): String? {
        val raw = rawCodec?.lowercase().orEmpty()
        val mime = mimeType?.lowercase().orEmpty()
        val ext = suffix?.lowercase().orEmpty()
        return when {
            "opus" in raw || "opus" in mime || "webm" in mime || ext == "webm" -> "opus"
            "mp4a" in raw || "aac" in raw || "mp4a" in mime || "mp4" in mime || "aac" in mime || ext == "m4a" || ext == "aac" -> "aac"
            "vorbis" in raw || "vorbis" in mime || "ogg" in mime || ext == "ogg" -> "ogg"
            "mp3" in raw || "mpeg" in mime || ext == "mp3" -> "mp3"
            raw.isNotBlank() -> raw.substringBefore('.').takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) }
            else -> ext.takeIf { it.matches(Regex("[a-z0-9.+-]{1,16}")) }
        }
    }

    internal fun buildYtmSourceLabel(codec: String?, kbps: Int?): String {
        val cleanCodec = codec?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        val cleanKbps = kbps?.takeIf { it > 0 }
        return when {
            cleanCodec != null && cleanKbps != null -> "YouTube Music · $cleanCodec $cleanKbps kbit/s"
            cleanKbps != null -> "YouTube Music · $cleanKbps kbit/s"
            cleanCodec != null -> "YouTube Music · $cleanCodec"
            else -> "YouTube Music"
        }
    }

    internal fun enrichWithFormat(
        videoId: String,
        sampleMimeType: String?,
        codecs: String?,
        bitrateBps: Int,
        averageBitrateBps: Int = -1,
    ): Boolean {
        val cleanId = engine.normalizeId(videoId)
        if (cleanId.isBlank()) return false
        val current = engine.streamOf(cleanId) ?: return false
        val currentCodec = current.codec?.takeIf { it.isNotBlank() }
        val formatCodec = resolveCodecName(rawCodec = codecs, mimeType = sampleMimeType)
        val mergedCodec = currentCodec ?: formatCodec
        val existingKbps = current.source?.let {
            Regex("(\\d{2,4})\\s*(?:kbit/s|kbps)", RegexOption.IGNORE_CASE).find(it)?.groupValues?.get(1)?.toIntOrNull()
        }
        val formatKbps = (averageBitrateBps.takeIf { it > 0 } ?: bitrateBps.takeIf { it > 0 })?.div(1000)?.takeIf { it > 0 }
        val mergedKbps = existingKbps ?: formatKbps
        val nextSource = buildYtmSourceLabel(codec = mergedCodec, kbps = mergedKbps)
        val nextMime = current.mimeType ?: sampleMimeType?.takeIf { it.isNotBlank() }
        if (current.codec == mergedCodec && current.source == nextSource && current.mimeType == nextMime) return false
        return engine.updateCached(
            cleanId,
            current.copy(
                codec = mergedCodec,
                mimeType = nextMime,
                source = nextSource,
            ),
        )
    }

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
