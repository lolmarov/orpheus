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
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.util.concurrent.ConcurrentHashMap

internal data class YtmTrackRequest(
    val videoId: String,
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val cover: String? = null,
    val maxBitrateKbps: Int? = null,
)

/** Classified failure kind for YTM stream resolution (§ 3, § 3.1). */
internal enum class ResolveFailureKind {
    NONE,
    HTTP_403,
    HTTP_404,
    TIMEOUT,
    CONNECTION_RESET,
    IO,
    UNKNOWN,

    /** YouTube asks to sign in to confirm the request: an account state, not a track or network fault. */
    SIGN_IN_REQUIRED,
}

/** Structured resolution outcome separating single-track failures from catalog outages. */
internal data class YtmResolveOutcome(
    val stream: AudioStream?,
    val failureKind: ResolveFailureKind = if (stream != null) ResolveFailureKind.NONE else ResolveFailureKind.UNKNOWN,
    val httpCode: Int? = null,
    val refreshed: Boolean = false,
    val fromCache: Boolean = false,
    val staleDiscarded: Boolean = false,
    val formatKey: String? = null,
    val bitrateKbps: Int? = null,
) {
    /** True when the failure belongs to this single track only and must NOT mark YTM offline. */
    val isSingleTrackFailure: Boolean
        get() = failureKind == ResolveFailureKind.HTTP_404 ||
            failureKind == ResolveFailureKind.HTTP_403 ||
            failureKind == ResolveFailureKind.UNKNOWN

    /** True only when the error indicates a genuine network/transport problem. */
    val isNetworkFailure: Boolean
        get() = failureKind == ResolveFailureKind.TIMEOUT ||
            failureKind == ResolveFailureKind.CONNECTION_RESET ||
            failureKind == ResolveFailureKind.IO
}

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
    private val fetchYoutubeWithQuality: ((videoId: String, durationMs: Long, forceRefresh: Boolean, maxBitrateKbps: Int?) -> Pair<AudioStream?, String?>)? = null,
    private val classifyError: (Throwable) -> Pair<ResolveFailureKind, Int?> = ::defaultClassifyError,
) {
    companion object {
        const val TTL_MS = 20 * 60_000L

        internal fun defaultClassifyError(error: Throwable): Pair<ResolveFailureKind, Int?> {
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            // The extractor's typed "confirm you are not a bot" result may arrive wrapped in an
            // IOException: recognize it before the transport checks so the reason is not lost.
            if (causes.any { it is SignInConfirmNotBotException }) {
                return ResolveFailureKind.SIGN_IN_REQUIRED to null
            }
            val http = causes
                .mapNotNull { it as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException }
                .firstOrNull()
            if (http != null) {
                return when (http.responseCode) {
                    403 -> ResolveFailureKind.HTTP_403 to 403
                    404, 410 -> ResolveFailureKind.HTTP_404 to http.responseCode
                    else -> ResolveFailureKind.IO to http.responseCode
                }
            }
            return when {
                causes.any { it is java.net.SocketTimeoutException || it.message.orEmpty().contains("timeout", true) } -> ResolveFailureKind.TIMEOUT to null
                causes.any { it is java.net.ConnectException || it.message.orEmpty().contains("reset", true) } -> ResolveFailureKind.CONNECTION_RESET to null
                causes.any { it is java.io.IOException } -> ResolveFailureKind.IO to null
                else -> ResolveFailureKind.UNKNOWN to null
            }
        }
    }

    private data class CachedStream(
        val stream: AudioStream,
        val fromExtension: Boolean,
        val atMs: Long,
        val formatKey: String? = null,
        val maxBitrateKbps: Int? = null,
    ) {
        fun isFresh(nowMs: Long): Boolean =
            nowMs - atMs < stream.keepMs(TTL_MS)
    }

    private class ResolveTicket(val cleanId: String, val startGen: Long)

    private val cache = ConcurrentHashMap<String, CachedStream>()
    private val formatKeyByTrack = ConcurrentHashMap<String, String>()
    private val refreshedIds = ConcurrentHashMap.newKeySet<String>()
    private val generationByTrack = ConcurrentHashMap<String, Long>()
    private val inFlightLocks = Array(32) { Any() }
    private val ticketMonitor = Any()
    private val liveTickets = HashSet<ResolveTicket>()
    @Volatile var qualityMode: AudioQualityMode = AudioQualityMode.AUTO

    private fun ticketIsLiveLocked(ticket: ResolveTicket): Boolean =
        ticket in liveTickets && (generationByTrack[ticket.cleanId] ?: 0L) == ticket.startGen

    private fun cachedOutcomeLocked(key: String): YtmResolveOutcome? =
        cache[key]?.takeIf { it.isFresh(clockMs()) }?.let { cached ->
            YtmResolveOutcome(
                stream = cached.stream,
                failureKind = ResolveFailureKind.NONE,
                fromCache = true,
                formatKey = cached.formatKey,
            )
        }

    private fun staleOutcome(): YtmResolveOutcome =
        YtmResolveOutcome(null, ResolveFailureKind.NONE, staleDiscarded = true)

    fun normalizeId(raw: String): String =
        raw.removePrefix("ytmusic:track:").substringBefore('|').trim()

    private fun cacheKeyOf(cleanId: String, maxBitrateKbps: Int?): String =
        if (maxBitrateKbps != null && maxBitrateKbps > 0) "$cleanId|max:$maxBitrateKbps" else cleanId

    fun formatKeyOf(videoId: String): String? =
        formatKeyByTrack[normalizeId(videoId)]

    fun requestFormat(videoId: String, maxKbps: Int?): String? {
        val cap = maxKbps.takeIf { qualityMode == AudioQualityMode.AUTO }
        return cache[cacheKeyOf(normalizeId(videoId), cap)]?.takeIf { it.isFresh(clockMs()) }?.formatKey
    }

    /** Advances and returns the request generation for [videoId] (e.g. on seek or track switch). */
    fun nextGeneration(videoId: String): Long {
        val clean = normalizeId(videoId)
        return synchronized(ticketMonitor) {
            generationByTrack.compute(clean) { _, cur -> (cur ?: 0L) + 1L } ?: 1L
        }
    }

    fun currentGeneration(videoId: String): Long =
        synchronized(ticketMonitor) { generationByTrack[normalizeId(videoId)] ?: 0L }

    /** Allows at most ONE forced refresh per failure episode until [onPlaybackConfirmed] or [invalidate]. */
    fun canAttemptRefresh(videoId: String): Boolean =
        normalizeId(videoId).let { it.isNotBlank() && it !in refreshedIds }

    /** Atomically consumes the single forced-refresh budget for [videoId] (returns false if already used). */
    fun consumeRefresh(videoId: String): Boolean =
        normalizeId(videoId).let { it.isNotBlank() && refreshedIds.add(it) }

    /** Clears the single-refresh guard after playback recovers or user retries manually. */
    fun onPlaybackConfirmed(videoId: String) {
        refreshedIds.remove(normalizeId(videoId))
    }

    fun streamOf(videoId: String): AudioStream? {
        val clean = normalizeId(videoId)
        return cache[clean]?.stream ?: cache.entries.firstOrNull { it.key.startsWith("$clean|") }?.value?.stream
    }

    fun streamOf(videoId: String, maxBitrateKbps: Int?): AudioStream? =
        cache[cacheKeyOf(normalizeId(videoId), maxBitrateKbps)]?.stream

    internal fun updateCached(videoId: String, updated: AudioStream): Boolean {
        val clean = normalizeId(videoId)
        if (clean.isBlank()) return false
        return synchronized(ticketMonitor) {
            val prev = cache[clean] ?: return@synchronized false
            // Reject enrichment for a stream that was evicted and replaced by a newer resolve.
            if (prev.stream.url != updated.url) return@synchronized false
            cache[clean] = prev.copy(stream = updated)
            true
        }
    }

    fun invalidate(videoId: String) {
        val clean = normalizeId(videoId)
        if (clean.isBlank()) return
        synchronized(ticketMonitor) {
            liveTickets.removeAll { it.cleanId == clean }
            cache.entries.removeIf { (k, _) -> k == clean || k.startsWith("$clean|") }
            formatKeyByTrack.remove(clean)
            refreshedIds.remove(clean)
        }
        onEvictCache(clean)
    }

    fun forgetAll() {
        synchronized(ticketMonitor) {
            liveTickets.clear()
            cache.clear()
            formatKeyByTrack.clear()
            refreshedIds.clear()
            generationByTrack.clear()
        }
        onEvictAllExcept(null)
    }

    fun forgetAllBut(playingVideoId: String?) {
        val clean = playingVideoId?.let(::normalizeId)?.takeIf { it.isNotBlank() }
        // Drop both extension and fallback entries for non-playing tracks so newly enabled/disabled
        // audio-source extensions apply immediately on the next queued track.
        synchronized(ticketMonitor) {
            liveTickets.removeAll { clean == null || it.cleanId != clean }
            cache.entries.removeIf { (k, _) -> clean == null || (k != clean && !k.startsWith("$clean|")) }
            if (clean == null) formatKeyByTrack.clear() else formatKeyByTrack.keys.removeIf { it != clean }
            if (clean == null) refreshedIds.clear() else refreshedIds.removeIf { it != clean }
        }
        onEvictAllExcept(clean)
    }

    /**
     * Handles an HTTP error during playback (e.g. 403):
     * refreshes the URL AT MOST ONCE per failure episode without looping.
     * Ignores stale errors when [expectedGen] does not match the current generation.
     */
    fun handlePlaybackHttpError(
        request: YtmTrackRequest,
        httpCode: Int,
        expectedGen: Long? = null,
    ): YtmResolveOutcome {
        val cleanId = normalizeId(request.videoId)
        if (cleanId.isBlank()) return YtmResolveOutcome(null, ResolveFailureKind.UNKNOWN, httpCode)
        if (expectedGen != null && expectedGen != currentGeneration(cleanId)) {
            return YtmResolveOutcome(null, ResolveFailureKind.NONE, httpCode, staleDiscarded = true)
        }
        val kind = when (httpCode) {
            403 -> ResolveFailureKind.HTTP_403
            404, 410 -> ResolveFailureKind.HTTP_404
            else -> ResolveFailureKind.IO
        }
        if (httpCode != 403 && httpCode != 401) {
            return YtmResolveOutcome(null, kind, httpCode)
        }
        if (!refreshedIds.add(cleanId)) {
            // Already refreshed once for this failure episode: do NOT loop.
            return YtmResolveOutcome(null, kind, httpCode, refreshed = false)
        }
        val outcome = resolveDetailed(request, forceRefresh = true, expectedGen = expectedGen)
        return outcome.copy(refreshed = true)
    }

    fun resolveBlocking(
        request: YtmTrackRequest,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
    ): AudioStream? = resolveDetailed(request, forceRefresh = forceRefresh, ahead = ahead).stream

    fun resolveDetailed(
        request: YtmTrackRequest,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
        expectedGen: Long? = null,
    ): YtmResolveOutcome {
        val cleanId = normalizeId(request.videoId)
        if (cleanId.isBlank()) return YtmResolveOutcome(null, ResolveFailureKind.UNKNOWN)
        val effectiveMaxKbps = if (qualityMode == AudioQualityMode.AUTO) request.maxBitrateKbps else null
        val key = cacheKeyOf(cleanId, effectiveMaxKbps)
        // Register the live request and snapshot its generation before any waiting, without holding
        // the striped network lock. Invalidation/eviction marks this ticket dead under the same monitor.
        val ticket = synchronized(ticketMonitor) {
            val current = generationByTrack[cleanId] ?: 0L
            if (expectedGen != null && expectedGen != current) return staleOutcome()
            if (!forceRefresh) cachedOutcomeLocked(key)?.let { return it }
            ResolveTicket(cleanId, current).also { ticket ->
                liveTickets.add(ticket)
                if (forceRefresh) cache.remove(key)
            }
        }
        try {
            val evict = forceRefresh && effectiveMaxKbps == null
            if (evict && synchronized(ticketMonitor) { ticketIsLiveLocked(ticket) }) onEvictCache(cleanId)
            val lock = inFlightLocks[(cleanId.hashCode() and 0x7fffffff) % inFlightLocks.size]
            return synchronized(lock) {
                synchronized(ticketMonitor) {
                    if (!ticketIsLiveLocked(ticket)) return staleOutcome()
                    if (!forceRefresh) cachedOutcomeLocked(key)?.let { return it }
                }
                var lastFailure = ResolveFailureKind.UNKNOWN
                var lastHttpCode: Int? = null
                var resolvedFormatKey: String? = null
                fun nativeStream(): AudioStream? = try {
                    val pair = fetchYoutubeWithQuality?.invoke(cleanId, request.durationMs, forceRefresh, effectiveMaxKbps)
                        ?: (fetchYoutube(cleanId, request.durationMs, forceRefresh) to null)
                    resolvedFormatKey = pair.second
                    pair.first?.takeIf { it.url.isNotBlank() }
                } catch (t: Throwable) {
                    val (k, code) = classifyError(t)
                    lastFailure = k
                    lastHttpCode = code
                    null
                }
                fun preferredStream() = runCatching {
                    askExtension(request.copy(videoId = cleanId), ahead)
                }.getOrNull()?.takeIf { it.url.isNotBlank() || !it.manifest.isNullOrBlank() }
                val result = if (hasAudioExtension() && request.title.isNotBlank()) {
                    resolvePreferred(::preferredStream, ::nativeStream)
                } else nativeStream() to false
                // Atomic publication: cache + format key commit only while the ticket is still live.
                val committed: YtmResolveOutcome? = synchronized(ticketMonitor) {
                    if (!ticketIsLiveLocked(ticket)) return@synchronized null
                    val stream = result.first
                    if (stream != null) {
                        val fmt = resolvedFormatKey
                        if (!fmt.isNullOrBlank()) formatKeyByTrack[cleanId] = fmt
                        cache[key] = CachedStream(stream, result.second, clockMs(), formatKey = fmt, maxBitrateKbps = effectiveMaxKbps)
                        YtmResolveOutcome(stream = stream, failureKind = ResolveFailureKind.NONE, formatKey = fmt)
                    } else {
                        YtmResolveOutcome(stream = null, failureKind = lastFailure, httpCode = lastHttpCode)
                    }
                }
                if (committed == null) return@synchronized staleOutcome()
                val stream = committed.stream
                if (stream != null) onResolved(cleanId, stream)
                committed
            }
        } finally {
            synchronized(ticketMonitor) { liveTickets.remove(ticket) }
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

    var qualityMode: AudioQualityMode
        get() = engine.qualityMode
        set(value) { engine.qualityMode = value }

    private fun fetchNativeStream(
        cleanId: String,
        durationMs: Long,
        forceRefresh: Boolean,
        maxBitrateKbps: Int?,
    ): Pair<AudioStream?, String?> {
        val info = YouTubeSource.playbackInfo("https://www.youtube.com/watch?v=$cleanId", fresh = forceRefresh)
        val candidates = info.audioStreams.filter { it.content.isNotBlank() }
        val withKbps = candidates.map { stream ->
            val kbps = stream.averageBitrate.takeIf { it > 0 }
                ?: (stream.bitrate / 1000).takeIf { it > 0 }
                ?: stream.quality?.let { q -> Regex("(\\d{2,4})\\s*(?:kbps|kbit/s)", RegexOption.IGNORE_CASE).find(q)?.groupValues?.get(1)?.toIntOrNull() }
                ?: stream.itagItem?.averageBitrate?.takeIf { it > 0 }
                ?: 0
            stream to kbps
        }
        val bestPair = if (maxBitrateKbps != null && maxBitrateKbps > 0) {
            withKbps.filter { it.second in 1..maxBitrateKbps }.maxByOrNull { it.second }
                ?: withKbps.minByOrNull { if (it.second > 0) it.second else Int.MAX_VALUE }
        } else {
            withKbps.maxByOrNull { it.second }
        }
        if (bestPair != null) {
            val best = bestPair.first
            val kbps = bestPair.second.takeIf { it > 0 }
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
            val fmtKey = best.itagItem?.id?.takeIf { it > 0 }?.let { "itag$it" }
                ?: "${codec ?: "audio"}${kbps ?: 0}"
            val headers = com.music.spotui.video.YouTubeClipResolver.streamHeaders(best.content)
            return AudioStream(
                url = best.content,
                headers = headers,
                mimeType = resolvedMime,
                durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
                providerId = "ytmusic",
                codec = codec,
                source = buildYtmSourceLabel(codec = codec, kbps = kbps),
            ) to fmtKey
        }
        val muxed = info.videoStreams
            .filter { it.content.isNotBlank() && !it.isVideoOnly }
            .minByOrNull { it.resolution?.filter(Char::isDigit)?.toIntOrNull() ?: Int.MAX_VALUE }
            ?: return null to null
        val muxFmt = muxed.itagItem?.id?.takeIf { it > 0 }?.let { "itag$it" } ?: "muxed"
        return AudioStream(
            url = muxed.content,
            headers = com.music.spotui.video.YouTubeClipResolver.streamHeaders(muxed.content),
            mimeType = muxed.format?.mimeType ?: "video/mp4",
            durationMs = durationMs.takeIf { it > 0L } ?: (info.duration * 1000L).takeIf { it > 0L },
            providerId = "ytmusic",
            codec = "aac",
            source = "YouTube Music",
        ) to muxFmt
    }

    private val engine = YtmResolverEngine(
        hasAudioExtension = { false },
        askExtension = { _, _ -> null },
        fetchYoutube = { cleanId, durationMs, forceRefresh ->
            fetchNativeStream(cleanId, durationMs, forceRefresh, maxBitrateKbps = null).first
        },
        fetchYoutubeWithQuality = ::fetchNativeStream,
        onEvictCache = { cleanId -> ExtStreamCache.evictTrack(cleanId) },
        onEvictAllExcept = { keepId ->
            ExtStreamCache.evictAllExcept(
                keepKeys = if (keepId.isNullOrBlank()) emptySet() else setOfNotNull(
                    ExtStreamCache.youtubeKey(keepId),
                    formatKeyOf(keepId)?.let { ExtStreamCache.youtubeKey(keepId, it) },
                ),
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

    internal fun formatKeyOf(videoId: String): String? = engine.formatKeyOf(videoId)

    internal fun requestFormat(uri: Uri): String? =
        engine.requestFormat(videoIdFromUri(uri), uri.getQueryParameter("maxKbps")?.toIntOrNull())

    internal fun canAttemptRefresh(videoId: String): Boolean = engine.canAttemptRefresh(videoId)

    internal fun consumeRefresh(videoId: String): Boolean = engine.consumeRefresh(videoId)

    internal fun onPlaybackConfirmed(videoId: String) = engine.onPlaybackConfirmed(videoId)

    internal fun nextGeneration(videoId: String): Long = engine.nextGeneration(videoId)

    internal fun currentGeneration(videoId: String): Long = engine.currentGeneration(videoId)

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
        maxBitrateKbps: Int? = null,
        fmt: String? = null,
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
            if (maxBitrateKbps != null && maxBitrateKbps > 0) appendQueryParameter("maxKbps", maxBitrateKbps.toString())
            if (!fmt.isNullOrBlank()) appendQueryParameter("fmt", fmt)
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

    internal suspend fun resolveStreamDetailed(
        uri: Uri,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
        expectedGen: Long? = null,
    ): YtmResolveOutcome = withContext(Dispatchers.IO) {
        resolveOutcomeBlocking(uri, forceRefresh, ahead, expectedGen)
    }

    internal fun resolveOutcomeBlocking(
        uri: Uri,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
        expectedGen: Long? = null,
    ): YtmResolveOutcome {
        val cleanId = videoIdFromUri(uri)
        if (cleanId.isBlank()) return YtmResolveOutcome(null, ResolveFailureKind.UNKNOWN)
        val req = YtmTrackRequest(
            videoId = cleanId,
            title = uri.getQueryParameter("title").orEmpty(),
            artist = uri.getQueryParameter("artist").orEmpty(),
            album = uri.getQueryParameter("album").orEmpty(),
            durationMs = uri.getQueryParameter("duration")?.toLongOrNull() ?: 0L,
            cover = uri.getQueryParameter("cover"),
            maxBitrateKbps = uri.getQueryParameter("maxKbps")?.toIntOrNull(),
        )
        return engine.resolveDetailed(req, forceRefresh = forceRefresh, ahead = ahead, expectedGen = expectedGen)
    }

    internal fun handlePlaybackHttpError(uri: Uri, httpCode: Int, expectedGen: Long? = null): YtmResolveOutcome {
        val cleanId = videoIdFromUri(uri)
        val req = YtmTrackRequest(
            videoId = cleanId,
            title = uri.getQueryParameter("title").orEmpty(),
            artist = uri.getQueryParameter("artist").orEmpty(),
            album = uri.getQueryParameter("album").orEmpty(),
            durationMs = uri.getQueryParameter("duration")?.toLongOrNull() ?: 0L,
            cover = uri.getQueryParameter("cover"),
            maxBitrateKbps = uri.getQueryParameter("maxKbps")?.toIntOrNull(),
        )
        return engine.handlePlaybackHttpError(req, httpCode, expectedGen = expectedGen)
    }

    fun resolveStreamBlocking(
        uri: Uri,
        forceRefresh: Boolean = false,
        ahead: Boolean = false,
    ): AudioStream? = resolveOutcomeBlocking(uri, forceRefresh, ahead).stream
}
