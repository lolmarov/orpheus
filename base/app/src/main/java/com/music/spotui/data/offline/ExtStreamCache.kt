package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.ContentMetadata
import com.music.spotui.di.AudioQualityMode
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmAudioResolver

/** Read-through cache for native YouTube streams. Downloads use OfflineCrypto directly. */
@OptIn(UnstableApi::class)
object ExtStreamCache {
    private fun isCachedScheme(uri: Uri): Boolean = uri.scheme == YtmAudioResolver.SCHEME

    // Previous ytm:<id> entries may contain FLAC from another provider. Mixing
    // ranges from two encodings can corrupt a seek, even for the same recording.
    internal fun youtubeKey(videoId: String) = "ytm:native:$videoId"

    /** Format-scoped cache key so bytes of different bitrates/codecs never collide (§ 3.1). */
    internal fun youtubeKey(videoId: String, formatKey: String?): String {
        val cleanFmt = formatKey?.trim()?.takeIf { it.isNotBlank() }
        return if (cleanFmt != null) "ytm:native:$videoId:$cleanFmt" else youtubeKey(videoId)
    }

    /**
     * Resolves a strict format-scoped cache key for [videoId].
     * Returns `null` when neither the URI (`?fmt=`) nor the resolver has pinned a concrete format,
     * so cold-start opens bypass the shared cache instead of writing untagged bytes that could mix
     * across bitrates/codecs.
     */
    internal fun resolveCacheKey(videoId: String, uriFmt: String?, knownFmt: String?): String? {
        if (videoId.isBlank()) return null
        val pinned = uriFmt?.trim()?.takeIf { it.isNotBlank() }
            ?: knownFmt?.trim()?.takeIf { it.isNotBlank() }
            ?: return null
        return "ytm:native:$videoId:$pinned"
    }

    // First open used to bypass the disk cache for the entire track, including its intro.
    // Resolve only the cold case on the player's loader thread. OfflineCrypto shares that
    // resolver's completed result, so the upstream open needs no second catalog request.
    internal fun openKey(videoId: String, uriFmt: String?, knownFmt: String?, cold: () -> String?): String? {
        if (videoId.isBlank()) return null
        return resolveCacheKey(videoId, uriFmt, knownFmt) ?: resolveCacheKey(videoId, null, cold())
    }

    // A cold open resolves here before OfflineCrypto. Preserve its typed refusal on both paths.
    internal fun coldFormat(outcome: com.music.spotui.di.YtmResolveOutcome): String? {
        if (outcome.staleDiscarded || Thread.currentThread().isInterrupted) {
            throw java.io.InterruptedIOException("Playback request superseded")
        }
        if (com.music.spotui.extensions.AudioRoute.streamOrYtmSignIn(outcome) == null) {
            if (outcome.isNetworkFailure) throw java.io.IOException("YT Music transport: ${outcome.failureKind}")
            throw com.music.spotui.extensions.NoAudioException("YT Music audio stream is unavailable")
        }
        return outcome.formatKey
    }

    internal fun recoverBeforeResolve(
        uriFmt: String?, knownFmt: String?, lookup: () -> RecoveredCopy?
    ): RecoveredCopy? = if (uriFmt.isNullOrBlank() && knownFmt.isNullOrBlank()) lookup() else null

    // A cached intro can start playback while the loader reaches the first missing span.
    // Only the default high-quality Opus stream may be pinned this way. OfflineCrypto
    // verifies that the resolved upstream format still matches this key before reading.
    internal fun canStartFromPrefix(
        formatKey: String, position: Long, contiguousBytes: Long, maxKbps: Int?, mode: AudioQualityMode,
    ) = mode == AudioQualityMode.AUTO && position == 0L && formatKey == "itag251" &&
        (maxKbps == null || maxKbps >= 160) && contiguousBytes >= 524_288L

    internal fun filterTrackKeys(keys: Iterable<String>, videoId: String): List<String> {
        val base = youtubeKey(videoId)
        val prefix = "$base:"
        return keys.filter { it == base || it.startsWith(prefix) }
    }

    internal data class RecoveredCopy(
        val cacheKey: String,
        val formatKey: String,
        val length: Long,
    )

    private val ITAG_KBPS = mapOf(
        139 to 48,
        140 to 128,
        141 to 256,
        249 to 50,
        250 to 70,
        251 to 160,
    )

    /** Bitrate implied by a persisted format key, or `null` when the key is not safely comparable. */
    internal fun formatBitrateKbps(formatKey: String?): Int? {
        val fmt = formatKey?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        Regex("^itag(\\d+)$").find(fmt)?.groupValues?.get(1)?.toIntOrNull()?.let { itag ->
            ITAG_KBPS[itag]?.let { return it }
        }
        return Regex("^(?:aac|opus|ogg|audio)(\\d{1,4})$").find(fmt)
            ?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Finds a complete, format-scoped copy after a restart using only existing cache keys and
     * Media3 content-length metadata. No URL or secondary index is stored.
     *
     * Safety rules:
     * - an explicitly pinned format (URI `?fmt=` or resolver-known) must match exactly;
     * - [AudioQualityMode.MANUAL] never auto-selects an unknown format;
     * - `?maxKbps=` is never exceeded, even when a higher-bitrate copy exists;
     * - untagged keys, partial files and formats without a comparable bitrate are ignored;
     * - full coverage is confirmed with [isCached] over the whole content length.
     */
    internal fun findCompleteCompatibleCopy(
        keys: Iterable<String>,
        videoId: String,
        uriFmt: String?,
        knownFmt: String?,
        maxKbps: Int?,
        qualityMode: AudioQualityMode,
        contentLength: (String) -> Long,
        isCached: (String, Long, Long) -> Boolean,
    ): RecoveredCopy? {
        if (videoId.isBlank()) return null
        val base = youtubeKey(videoId)
        val prefix = "$base:"
        val keySet = keys.toSet()

        fun complete(key: String, fmt: String): RecoveredCopy? {
            val length = contentLength(key)
            if (length <= 0L || !isCached(key, 0L, length)) return null
            return RecoveredCopy(key, fmt, length)
        }

        val pinned = uriFmt?.trim()?.takeIf { it.isNotBlank() }
            ?: knownFmt?.trim()?.takeIf { it.isNotBlank() }
        if (pinned != null) {
            val key = "$prefix$pinned"
            return if (key in keySet) complete(key, pinned) else null
        }
        if (qualityMode == AudioQualityMode.MANUAL) return null

        val candidates = keySet.asSequence()
            .filter { it.startsWith(prefix) }
            .mapNotNull { key ->
                val fmt = key.removePrefix(prefix)
                val kbps = formatBitrateKbps(fmt) ?: return@mapNotNull null
                complete(key, fmt)?.let { it to kbps }
            }
            .toList()
        if (candidates.isEmpty()) return null
        val eligible = if (maxKbps != null && maxKbps > 0) {
            candidates.filter { it.second <= maxKbps }
        } else candidates
        return eligible.maxWithOrNull(
            compareBy<Pair<RecoveredCopy, Int>>({ it.second }, { it.first.formatKey }),
        )?.first
    }

    private fun cached(context: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(SongPlayer.mediaCache(context.applicationContext))
        .setUpstreamDataSourceFactory(OfflineCrypto.Factory(context))
        .setCacheKeyFactory { spec ->
            spec.key?.takeIf { it.isNotBlank() } ?: run {
                val videoId = spec.uri.lastPathSegment.orEmpty()
                val fmt = spec.uri.getQueryParameter("fmt") ?: YtmAudioResolver.requestFormat(spec.uri)
                resolveCacheKey(videoId, fmt, null) ?: "ytm:uncached:$videoId:${System.nanoTime()}"
            }
        }
        // A cache that fails (full storage) never stops the song: it is read from the network.
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /**
     * Read-only cache source for a verified complete copy. It never writes and has no upstream:
     * a cache miss (eviction race) surfaces as [java.io.IOException] so [Routing] can fall back
     * explicitly instead of fetching bytes under a stale key.
     */
    private fun cacheOnly(context: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(SongPlayer.mediaCache(context.applicationContext))
        .setUpstreamDataSourceFactory { CacheOnlyMiss() }
        .setCacheWriteDataSinkFactory(null)

    private class CacheOnlyMiss : DataSource {
        override fun addTransferListener(transferListener: TransferListener) = Unit
        override fun open(dataSpec: DataSpec): Long =
            throw java.io.IOException("cache-only miss")

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            throw java.io.IOException("cache-only miss")

        override fun getUri(): Uri? = null
        override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()
        override fun close() = Unit
    }

    private fun findCompleteCachedCopy(videoId: String, uri: Uri): RecoveredCopy? {
        val c = runCatching { SongPlayer.mediaCache(com.music.spotui.di.Graph.app) }.getOrNull() ?: return null
        return runCatching {
            findCompleteCompatibleCopy(
                keys = c.keys,
                videoId = videoId,
                uriFmt = uri.getQueryParameter("fmt"),
                knownFmt = YtmAudioResolver.requestFormat(uri),
                maxKbps = uri.getQueryParameter("maxKbps")?.toIntOrNull(),
                qualityMode = YtmAudioResolver.qualityMode,
                contentLength = { key -> ContentMetadata.getContentLength(c.getContentMetadata(key)) },
                isCached = { key, position, length -> c.isCached(key, position, length) },
            )
        }.getOrNull()
    }

    /** The player's sources: a YouTube song through the cache, anything else as before. */
    class Factory(private val context: Context) : DataSource.Factory {
        private val plain = OfflineCrypto.Factory(context)
        private val viaCache by lazy { cached(context) }
        private val viaCacheOnly by lazy { cacheOnly(context) }
        override fun createDataSource(): DataSource =
            Routing(plain.createDataSource(), { viaCache.createDataSource() }, { viaCacheOnly.createDataSource() })
    }

    /** Opens [cachedSource] for a YouTube song, [plain] for the rest. */
    private class Routing(
        private val plain: DataSource,
        private val cachedSource: () -> DataSource,
        private val cacheOnlySource: () -> DataSource,
    ) : DataSource {
        private var cache: DataSource? = null
        private var cacheOnly: DataSource? = null
        private var active: DataSource = plain
        private var cacheOnlySpec: DataSpec? = null
        private var cacheOnlyRead = 0L
        private val listeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            plain.addTransferListener(transferListener)
            cache?.addTransferListener(transferListener)
            cacheOnly?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val isYtm = isCachedScheme(dataSpec.uri)
            val startedAt = android.os.SystemClock.elapsedRealtime()
            cacheOnlySpec = null
            cacheOnlyRead = 0L
            val videoId = if (isYtm) dataSpec.uri.lastPathSegment.orEmpty() else ""
            val uriFmt = if (isYtm) dataSpec.uri.getQueryParameter("fmt") else null
            val knownFmt = if (isYtm) YtmAudioResolver.requestFormat(dataSpec.uri) else null
            val recovered = if (isYtm && videoId.isNotBlank()) recoverBeforeResolve(uriFmt, knownFmt) {
                findCompleteCachedCopy(videoId, dataSpec.uri)?.takeIf { dataSpec.position < it.length }
            } else null
            val prefix = if (recovered == null && videoId.isNotBlank() && uriFmt.isNullOrBlank() &&
                knownFmt.isNullOrBlank() && dataSpec.position == 0L) {
                val k = youtubeKey(videoId, "itag251")
                val bytes = runCatching {
                    SongPlayer.mediaCache(com.music.spotui.di.Graph.app).getCachedLength(k, 0L, Long.MAX_VALUE)
                }.getOrDefault(0L)
                k.takeIf { canStartFromPrefix("itag251", dataSpec.position, bytes,
                    dataSpec.uri.getQueryParameter("maxKbps")?.toIntOrNull(), YtmAudioResolver.qualityMode) }
            } else null
            val scopedKey = prefix ?: if (isYtm && recovered == null) openKey(videoId, uriFmt, knownFmt) {
                coldFormat(YtmAudioResolver.resolveOutcomeBlocking(dataSpec.uri))
                    ?: YtmAudioResolver.requestFormat(dataSpec.uri)
            } else null
            val formatMs = android.os.SystemClock.elapsedRealtime() - startedAt

            val key = scopedKey ?: recovered?.cacheKey
            val useCache = key != null
            val pinnedSpec = when {
                recovered != null -> dataSpec.buildUpon()
                    .setKey(recovered.cacheKey)
                    .setLength(
                        if (dataSpec.length == androidx.media3.common.C.LENGTH_UNSET.toLong()) {
                            (recovered.length - dataSpec.position).coerceAtLeast(0L)
                        } else dataSpec.length,
                    )
                    .build()
                key != null -> dataSpec.buildUpon().setKey(key).build()
                else -> dataSpec
            }
            val fmtLabel = uriFmt?.trim()?.takeIf { it.isNotBlank() }
                ?: knownFmt?.trim()?.takeIf { it.isNotBlank() }
                ?: recovered?.formatKey
                ?: scopedKey?.substringAfterLast(':')
            val fmtSource = when {
                uriFmt?.isNotBlank() == true -> "uri"
                !knownFmt.isNullOrBlank() -> "resolver"
                recovered != null -> "cache"
                prefix != null -> "prefix"
                scopedKey != null -> "resolved"
                else -> "unpinned"
            }
            val cachedLength = if (key != null) {
                runCatching {
                    val c = SongPlayer.mediaCache(com.music.spotui.di.Graph.app)
                    c.getCachedLength(key, pinnedSpec.position, pinnedSpec.length.takeIf { it > 0L } ?: Long.MAX_VALUE)
                }.getOrDefault(0L)
            } else 0L
            val lookupMs = android.os.SystemClock.elapsedRealtime() - startedAt

            var len = 0L
            var cacheSource = "plain"
            if (recovered != null) {
                val only = cacheOnly ?: cacheOnlySource().also { c ->
                    listeners.forEach(c::addTransferListener)
                    cacheOnly = c
                }
                try {
                    active = only
                    len = only.open(pinnedSpec)
                    cacheOnlySpec = pinnedSpec
                    cacheSource = "cache-only"
                } catch (e: java.io.IOException) {
                    // Evicted between metadata verification and open: never reuse that key.
                    runCatching { only.close() }
                    active = plain
                    len = plain.open(pinnedSpec)
                    cacheSource = "plain-race"
                }
            } else if (useCache) {
                active = cache ?: cachedSource().also { c ->
                    listeners.forEach(c::addTransferListener)
                    cache = c
                }
                len = active.open(pinnedSpec)
                cacheSource = "cache"
            } else {
                active = plain
                len = plain.open(dataSpec)
                cacheSource = "plain"
            }

            if (isYtm) {
                val openMs = android.os.SystemClock.elapsedRealtime() - startedAt
                val range = if (pinnedSpec.length != androidx.media3.common.C.LENGTH_UNSET.toLong()) {
                    "${pinnedSpec.position}..${pinnedSpec.position + pinnedSpec.length - 1}"
                } else "${pinnedSpec.position}-"
                val cacheHit = when (cacheSource) {
                    "cache" -> cachedLength > 0L
                    "cache-only" -> true
                    else -> false
                }
                app.myspoti.host.android.Logbook.event(
                    category = "cache",
                    stage = "cache",
                    catalog = "ytm",
                    engine = "local",
                    trackIdOrAlias = videoId,
                    metrics = mapOf(
                        "cacheHit" to cacheHit.toString(),
                        "cacheSource" to cacheSource,
                        "cacheBypassed" to (cacheSource == "plain" || cacheSource == "plain-race").toString(),
                        "cachedLength" to cachedLength.toString(),
                        "cacheKey" to (key ?: "none"),
                        "recovered" to (recovered != null).toString(),
                        "fmt" to (fmtLabel ?: "unpinned"),
                        "fmtSource" to fmtSource,
                        "qualityMode" to YtmAudioResolver.qualityMode.name,
                        "formatMs" to formatMs.toString(),
                        "lookupMs" to lookupMs.toString(),
                        "range" to range,
                        "len" to len.toString(),
                        "openMs" to openMs.toString(),
                    ),
                )
            }
            return len
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val spec = cacheOnlySpec ?: return active.read(buffer, offset, length)
            return try {
                val read = active.read(buffer, offset, length)
                if (read > 0) cacheOnlyRead += read
                read
            } catch (e: java.io.IOException) {
                // Keep the format key as a guard even when bypassing cache writes on eviction.
                runCatching { active.close() }
                cacheOnlySpec = null
                val nextPosition = spec.position + cacheOnlyRead
                val remaining = if (spec.length == androidx.media3.common.C.LENGTH_UNSET.toLong()) {
                    androidx.media3.common.C.LENGTH_UNSET.toLong()
                } else (spec.length - cacheOnlyRead).coerceAtLeast(0L)
                if (remaining == 0L) return -1
                val fallback = spec.buildUpon()
                    .setPosition(nextPosition)
                    .setLength(remaining)
                    .build()
                active = plain
                active.open(fallback)
                val read = active.read(buffer, offset, length)
                if (read > 0) cacheOnlyRead += read
                read
            }
        }

        override fun getUri(): Uri? = active.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
        override fun close() = active.close()
    }

    /** Removes specific cache keys (e.g. `"ytm:<id>"`, `"ext:<id>"`) from ExoPlayer's SimpleCache. */
    fun evict(vararg cacheKeys: String) {
        val c = runCatching { SongPlayer.mediaCache(com.music.spotui.di.Graph.app) }.getOrNull() ?: return
        cacheKeys.filter { it.isNotBlank() }.forEach { runCatching { c.removeResource(it) } }
    }

    /** Removes all format-scoped cache entries for a single YouTube video ID. */
    fun evictTrack(videoId: String) {
        if (videoId.isBlank()) return
        val c = runCatching { SongPlayer.mediaCache(com.music.spotui.di.Graph.app) }.getOrNull() ?: return
        val toDrop = runCatching { filterTrackKeys(c.keys, videoId) }.getOrDefault(emptyList())
        toDrop.forEach { k -> runCatching { c.removeResource(k) } }
    }

    internal fun filterEvictKeys(
        keys: Iterable<String>,
        keepKeys: Set<String>,
        prefixes: Set<String> = setOf("ytm:", "ext:"),
    ): List<String> = keys.filter { key -> prefixes.any { key.startsWith(it) } && key !in keepKeys }

    /** Removes all stream cache entries matching [prefixes] (`ytm:` and `ext:` by default) except those in [keepKeys]. */
    fun evictAllExcept(
        keepKeys: Set<String>,
        prefixes: Set<String> = setOf("ytm:", "ext:"),
    ) {
        val c = runCatching { SongPlayer.mediaCache(com.music.spotui.di.Graph.app) }.getOrNull() ?: return
        val toDrop = runCatching { filterEvictKeys(c.keys, keepKeys, prefixes) }.getOrDefault(emptyList())
        toDrop.forEach { k -> runCatching { c.removeResource(k) } }
    }
}
