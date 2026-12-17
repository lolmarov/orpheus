package com.music.spotui.data.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmAudioResolver

/** Read-through cache for native YouTube streams. Downloads use OfflineCrypto directly. */
@OptIn(UnstableApi::class)
object ExtStreamCache {
    private fun isCachedScheme(uri: Uri): Boolean = uri.scheme == YtmAudioResolver.SCHEME

    // Previous ytm:<id> entries may contain FLAC from another provider. Mixing
    // ranges from two encodings can corrupt a seek, even for the same recording.
    internal fun youtubeKey(videoId: String) = "ytm:native:$videoId"

    private fun cached(context: Context): CacheDataSource.Factory = CacheDataSource.Factory()
        .setCache(SongPlayer.mediaCache(context.applicationContext))
        .setUpstreamDataSourceFactory(OfflineCrypto.Factory(context))
        .setCacheKeyFactory { spec -> youtubeKey(spec.uri.lastPathSegment.orEmpty()) }
        // A cache that fails (full storage) never stops the song: it is read from the network.
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    /** The player's sources: a YouTube song through the cache, anything else as before. */
    class Factory(private val context: Context) : DataSource.Factory {
        private val plain = OfflineCrypto.Factory(context)
        private val viaCache by lazy { cached(context) }
        override fun createDataSource(): DataSource = Routing(plain.createDataSource()) { viaCache.createDataSource() }
    }

    /** Opens [cachedSource] for a YouTube song, [plain] for the rest. */
    private class Routing(private val plain: DataSource, private val cachedSource: () -> DataSource) : DataSource {
        private var cache: DataSource? = null
        private var active: DataSource = plain
        private val listeners = mutableListOf<TransferListener>()

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            plain.addTransferListener(transferListener)
            cache?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val cached = isCachedScheme(dataSpec.uri)
            active = if (cached)
                (cache ?: cachedSource().also { c -> listeners.forEach(c::addTransferListener); cache = c })
            else plain
            val startMs = android.os.SystemClock.elapsedRealtime()
            val len = active.open(dataSpec)
            if (cached) {
                val openMs = android.os.SystemClock.elapsedRealtime() - startMs
                val key = youtubeKey(dataSpec.uri.lastPathSegment.orEmpty())
                app.myspoti.host.android.Logbook.log(
                    "stream-cache: open key=$key pos=${dataSpec.position} len=$len openMs=$openMs",
                )
            }
            return len
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int = active.read(buffer, offset, length)
        override fun getUri(): Uri? = active.uri
        override fun getResponseHeaders(): Map<String, List<String>> = active.responseHeaders
        override fun close() = active.close()
    }

    /** Removes specific cache keys (e.g. `"ytm:<id>"`, `"ext:<id>"`) from ExoPlayer's SimpleCache. */
    fun evict(vararg cacheKeys: String) {
        val c = runCatching { SongPlayer.mediaCache(com.music.spotui.di.Graph.app) }.getOrNull() ?: return
        cacheKeys.filter { it.isNotBlank() }.forEach { runCatching { c.removeResource(it) } }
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
