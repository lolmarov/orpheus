package com.music.spotui.ui.components

import com.music.spotui.di.SongPlayer

/**
 * One Canvas player for the whole app: closing and reopening the player screen keeps the
 * clip loaded (and its last frame), instead of building a new player that starts from nothing.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object CanvasPlayer {
    private var exo: androidx.media3.exoplayer.ExoPlayer? = null
    private var url: String? = null
    private var framed: String? = null
    private val firstFrame = mutableListOf<() -> Unit>()

    /**
     * [url] is loaded and ready to draw: its first frame shows as soon as a view is attached,
     * so the player screen opens on the clip instead of the cover.
     */
    fun isReady(url: String) = this.url == url && (framed == url || exo?.playbackState == androidx.media3.common.Player.STATE_READY)

    /**
     * Loads the clip of the song now playing before the player screen opens (called while
     * the mini player is on screen, so only when the app is in use). Main thread.
     */
    fun preload(context: android.content.Context, url: String) { get(context, url) }

    /**
     * Downloads the clip [url] to the media cache on storage, without a player and without
     * keeping anything in memory: the next song's Canvas, so it starts from storage when that
     * song comes (the player still loads it then, but from the phone, not the network).
     */
    suspend fun warm(context: android.content.Context, url: String) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        if (!com.music.spotui.data.AppStorage.canWriteBackgroundCache(context.applicationContext)) return@withContext Result.success(Unit)
        runCatching {
            val source = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(SongPlayer.mediaCache(context.applicationContext))
                .setUpstreamDataSourceFactory(androidx.media3.datasource.DefaultHttpDataSource.Factory())
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                .createDataSource()
            androidx.media3.datasource.cache.CacheWriter(source, androidx.media3.datasource.DataSpec(android.net.Uri.parse(url)), null, null).cache()
        }
    }

    /**
     * Permanently downloads the Canvas clip [url] atomically into [dest] (e.g. `OfflineStore.canvasFile`)
     * so offline playback never loses it to LRU `mediaCache` eviction or cache clearing.
     */
    suspend fun saveForOffline(url: String, dest: java.io.File): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            dest.parentFile?.mkdirs()
            val tmp = java.io.File(dest.parentFile, "${dest.name}.tmp")
            val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
                instanceFollowRedirects = true
            }
            try {
                if (conn.responseCode !in 200..299) return@withContext false
                val ok = conn.inputStream.use { input ->
                    tmp.outputStream().use { out ->
                        val copied = input.copyTo(out)
                        copied > 1_024L
                    }
                }
                if (!ok) {
                    tmp.delete()
                    return@withContext false
                }
                if (dest.exists()) dest.delete()
                if (!tmp.renameTo(dest)) {
                    tmp.copyTo(dest, overwrite = true)
                    tmp.delete()
                }
                true
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    fun get(context: android.content.Context, url: String): androidx.media3.exoplayer.ExoPlayer {
        val player = exo ?: run {
            val httpFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            val cachedHttp = androidx.media3.datasource.cache.CacheDataSource.Factory()
                .setCache(SongPlayer.mediaCache(context.applicationContext))
                .setUpstreamDataSourceFactory(httpFactory)
                .setFlags(androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(
                context.applicationContext,
                cachedHttp,
            )
            androidx.media3.exoplayer.ExoPlayer.Builder(context.applicationContext)
                .setMediaSourceFactory(androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dataSourceFactory))
                .build().apply {
                    repeatMode = androidx.media3.common.Player.REPEAT_MODE_ALL
                    volume = 0f
                    playWhenReady = false
                    addListener(object : androidx.media3.common.Player.Listener {
                        override fun onRenderedFirstFrame() {
                            framed = this@CanvasPlayer.url
                            firstFrame.toList().forEach { it() }
                        }
                    })
                }.also { exo = it }
        }
        if (url != this.url) {
            this.url = url
            framed = null
            player.setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            player.prepare()
        }
        return player
    }

    fun onFirstFrame(listener: () -> Unit): () -> Unit {
        firstFrame += listener
        return { firstFrame -= listener }
    }
}
