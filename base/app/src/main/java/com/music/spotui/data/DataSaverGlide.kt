package com.music.spotui.data

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Options
import com.bumptech.glide.load.data.DataFetcher
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.ModelLoader
import com.bumptech.glide.load.model.ModelLoaderFactory
import com.bumptech.glide.load.model.MultiModelLoaderFactory
import com.bumptech.glide.load.model.stream.HttpGlideUrlLoader
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Images under the data saver: Glide still shows what its disk cache holds, and asks
 * the network for nothing (see [DataSaver]).
 */
object DataSaverGlide {
    /** Glide's default is 250 MB; covers are small, so the cache stays at 150 MB. */
    private const val DISK_CACHE_BYTES = 150L * 1024 * 1024
    private const val TIMEOUT_MS = 10_000

    /**
     * Non-secret diagnostic counters by Glide [DataSource] and failure count.
     * Never records URLs, headers, tokens, or account identifiers.
     */
    data class DiagnosticsSnapshot(
        val memoryCache: Long = 0L,
        val dataDiskCache: Long = 0L,
        val resourceDiskCache: Long = 0L,
        val remote: Long = 0L,
        val local: Long = 0L,
        val failures: Long = 0L,
    ) {
        val totalSuccess: Long
            get() = memoryCache + dataDiskCache + resourceDiskCache + remote + local
    }

    private val memoryCacheCount = AtomicLong(0L)
    private val dataDiskCacheCount = AtomicLong(0L)
    private val resourceDiskCacheCount = AtomicLong(0L)
    private val remoteCount = AtomicLong(0L)
    private val localCount = AtomicLong(0L)
    private val failureCount = AtomicLong(0L)

    @Volatile
    internal var onDiagnosticEventForTests: ((DataSource?, Boolean) -> Unit)? = null

    internal val diagnosticsListener: RequestListener<Any> = object : RequestListener<Any> {
        override fun onLoadFailed(
            e: GlideException?,
            model: Any?,
            target: Target<Any>,
            isFirstResource: Boolean,
        ): Boolean {
            recordFailure()
            return false
        }

        override fun onResourceReady(
            resource: Any,
            model: Any,
            target: Target<Any>?,
            dataSource: DataSource,
            isFirstResource: Boolean,
        ): Boolean {
            recordSuccess(dataSource)
            return false
        }
    }

    internal fun recordSuccess(source: DataSource) {
        when (source) {
            DataSource.MEMORY_CACHE -> memoryCacheCount.incrementAndGet()
            DataSource.DATA_DISK_CACHE -> dataDiskCacheCount.incrementAndGet()
            DataSource.RESOURCE_DISK_CACHE -> resourceDiskCacheCount.incrementAndGet()
            DataSource.REMOTE -> remoteCount.incrementAndGet()
            DataSource.LOCAL -> localCount.incrementAndGet()
        }
        onDiagnosticEventForTests?.invoke(source, true)
    }

    internal fun recordFailure() {
        failureCount.incrementAndGet()
        onDiagnosticEventForTests?.invoke(null, false)
    }

    fun diagnostics(): DiagnosticsSnapshot = DiagnosticsSnapshot(
        memoryCache = memoryCacheCount.get(),
        dataDiskCache = dataDiskCacheCount.get(),
        resourceDiskCache = resourceDiskCacheCount.get(),
        remote = remoteCount.get(),
        local = localCount.get(),
        failures = failureCount.get(),
    )

    internal fun resetDiagnosticsForTests() {
        memoryCacheCount.set(0L)
        dataDiskCacheCount.set(0L)
        resourceDiskCacheCount.set(0L)
        remoteCount.set(0L)
        localCount.set(0L)
        failureCount.set(0L)
        onDiagnosticEventForTests = null
    }

    fun install(context: Context) {
        // Before the first Glide.get: no annotation processor here, so the default builder is replaced by hand.
        Glide.init(
            context,
            GlideBuilder()
                .setDiskCache(InternalCacheDiskCacheFactory(context, DISK_CACHE_BYTES))
                .addGlobalRequestListener(diagnosticsListener),
        )
        Glide.get(context).registry.replace(GlideUrl::class.java, InputStream::class.java, Factory())
    }

    /** Detects and trims baked-in 4:3 black letterbox strips on legacy `i.ytimg.com` thumbnails. */
    internal object YtLetterboxTrim {
        private val LEGACY_4_3_YTIMG = Regex("""https?://i\.ytimg\.com/vi(?:_webp)?/[A-Za-z0-9_-]+/(?:hqdefault|sddefault|default)\.(?:jpg|webp)(?:\?.*)?$""", RegexOption.IGNORE_CASE)

        fun isLegacy43YtThumbUrl(url: String): Boolean {
            val lower = url.lowercase()
            if ("sqp=" in lower || "rs=" in lower) return false
            return LEGACY_4_3_YTIMG.matches(url)
        }

        fun detectLetterboxBounds(width: Int, height: Int, lumaAt: (x: Int, y: Int) -> Int): Pair<Int, Int>? {
            if (width < 48 || height < 48) return null
            val ratio = width.toFloat() / height.toFloat()
            if (ratio < 1.20f || ratio > 1.50f) return null // only 4:3 frames
            // Expected 16:9 picture inside 4:3 frame leaves ~12.5% top/bottom bars.
            val bandH = (height / 10).coerceAtLeast(4)
            val cols = 8
            var topMaxLuma = 0
            var bottomMaxLuma = 0
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                for (r in listOf(1, bandH / 2, bandH - 1)) {
                    topMaxLuma = maxOf(topMaxLuma, lumaAt(x, r.coerceIn(0, height - 1)))
                    bottomMaxLuma = maxOf(bottomMaxLuma, lumaAt(x, (height - 1 - r).coerceIn(0, height - 1)))
                }
            }
            if (topMaxLuma > 24 || bottomMaxLuma > 24) return null
            // Confirm center band actually has visible picture contrast (don't crop solid-black covers).
            var centerMaxLuma = 0
            val yStart = bandH + 2
            val yEnd = height - bandH - 2
            for (stepY in 0..4) {
                val y = (yStart + (yEnd - yStart) * stepY / 4).coerceIn(0, height - 1)
                for (c in 0 until cols) {
                    val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                    centerMaxLuma = maxOf(centerMaxLuma, lumaAt(x, y))
                }
            }
            if (centerMaxLuma < 36) return null
            val cropH = ((width * 9f) / 16f).toInt().coerceIn(height / 2, height - 2)
            val top = ((height - cropH) / 2).coerceAtLeast(1)
            return top to (top + cropH)
        }

        fun trimStreamIfBaked(url: String, stream: InputStream): InputStream {
            val raw = stream.use { it.readBytes() }
            if (raw.isEmpty()) return java.io.ByteArrayInputStream(raw)
            val bmp = runCatching { android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.size) }.getOrNull()
                ?: return java.io.ByteArrayInputStream(raw)
            return try {
                val bounds = detectLetterboxBounds(bmp.width, bmp.height) { x, y ->
                    val px = bmp.getPixel(x, y)
                    maxOf((px shr 16) and 0xFF, (px shr 8) and 0xFF, px and 0xFF)
                } ?: return java.io.ByteArrayInputStream(raw)
                val cropH = (bounds.second - bounds.first).coerceIn(1, bmp.height - bounds.first)
                val cropped = android.graphics.Bitmap.createBitmap(bmp, 0, bounds.first, bmp.width, cropH)
                try {
                    val out = java.io.ByteArrayOutputStream(raw.size)
                    cropped.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                    java.io.ByteArrayInputStream(out.toByteArray())
                } finally {
                    if (cropped !== bmp) cropped.recycle()
                }
            } finally {
                bmp.recycle()
            }
        }
    }

    private class Factory : ModelLoaderFactory<GlideUrl, InputStream> {
        override fun build(multiFactory: MultiModelLoaderFactory): ModelLoader<GlideUrl, InputStream> =
            Loader(HttpGlideUrlLoader())
        override fun teardown() {}
    }

    private class Loader(private val inner: ModelLoader<GlideUrl, InputStream>) : ModelLoader<GlideUrl, InputStream> {
        override fun buildLoadData(model: GlideUrl, width: Int, height: Int, options: Options): ModelLoader.LoadData<InputStream>? {
            // Glide waits 2.5 s to connect and 2.5 s per read, then gives up for good: on a slow
            // mobile network the covers stayed grey. 10 s, as the app's other clients.
            val timed = Options().apply { putAll(options); set(HttpGlideUrlLoader.TIMEOUT, TIMEOUT_MS) }
            val data = inner.buildLoadData(model, width, height, timed) ?: return null
            return ModelLoader.LoadData(data.sourceKey, data.alternateKeys, Fetcher(model.toStringUrl(), data.fetcher))
        }
        override fun handles(model: GlideUrl) = inner.handles(model)
    }

    private class Fetcher(
        private val url: String,
        private val inner: DataFetcher<InputStream>,
    ) : DataFetcher<InputStream> {
        override fun loadData(priority: Priority, callback: DataFetcher.DataCallback<in InputStream>) {
            if (DataSaver.active) {
                callback.onLoadFailed(DataSaver.Blocked())
                return
            }
            if (!YtLetterboxTrim.isLegacy43YtThumbUrl(url)) {
                inner.loadData(priority, callback)
                return
            }
            inner.loadData(
                priority,
                object : DataFetcher.DataCallback<InputStream> {
                    override fun onDataReady(data: InputStream?) {
                        if (data == null) {
                            callback.onDataReady(null)
                            return
                        }
                        callback.onDataReady(runCatching { YtLetterboxTrim.trimStreamIfBaked(url, data) }.getOrNull())
                    }

                    override fun onLoadFailed(e: Exception) = callback.onLoadFailed(e)
                },
            )
        }
        override fun cleanup() = inner.cleanup()
        override fun cancel() = inner.cancel()
        override fun getDataClass(): Class<InputStream> = inner.dataClass
        override fun getDataSource(): DataSource = inner.dataSource
    }
}
