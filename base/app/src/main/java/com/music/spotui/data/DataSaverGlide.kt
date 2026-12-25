package com.music.spotui.data

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.Key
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
        val appCtx = context.applicationContext
        val glideCacheDir = java.io.File(appCtx.cacheDir, com.bumptech.glide.load.engine.cache.DiskCache.Factory.DEFAULT_DISK_CACHE_DIR)
        val resizable = ResizableGlideDiskCache(
            directory = glideCacheDir,
            initialMaxBytes = AppStorage.glideQuotaBytes(appCtx),
            writeAllowed = { AppStorage.canWriteBackgroundCache(appCtx) },
        )
        AppStorage.glideDiskCache = resizable
        Glide.init(
            context,
            GlideBuilder()
                .setDiskCache { resizable }
                .addGlobalRequestListener(diagnosticsListener),
        )
        Glide.get(context).registry.replace(GlideUrl::class.java, InputStream::class.java, Factory())
    }

    /**
     * Conservatively detects and trims confirmed baked-in 4:3 black letterbox strips on legacy
     * `i.ytimg.com` thumbnails only. Never runs on video/Canvas assets, non-4:3 frames, dark
     * artistic covers, or frames containing text/edges/logos inside the bar zone.
     */
    internal object YtLetterboxTrim {
        internal const val CACHE_KEY_VERSION = app.myspoti.api.POSTER_CACHE_KEY_VERSION

        fun isLegacy43YtThumbUrl(url: String): Boolean =
            app.myspoti.api.isLegacyLetterboxedYtimgUrl(url)

        internal fun sourceKeyForUrl(url: String, baseKey: Key): Key =
            if (isLegacy43YtThumbUrl(url)) VersionedTrimKey(baseKey, CACHE_KEY_VERSION) else baseKey

        fun detectLetterboxBounds(width: Int, height: Int, lumaAt: (x: Int, y: Int) -> Int): Pair<Int, Int>? {
            if (width < 48 || height < 48) return null
            val ratio = width.toFloat() / height.toFloat()
            if (ratio < 1.20f || ratio > 1.50f) return null // only 4:3 frames
            val cropH = ((width * 9f) / 16f).toInt().coerceIn(height / 2, height - 2)
            val top = ((height - cropH) / 2).coerceAtLeast(1)
            val bottomStart = top + cropH
            if (top < 6 || height - bottomStart < 6) return null

            // Sample densely across the FULL bar height and edge-to-edge width so any text, logo,
            // watermark, narrower frame (e.g. 1.66:1), or dark textured sky/ground aborts trimming.
            val barScanEnd = (top - 2).coerceAtLeast(4)
            val barRows = buildList {
                var r = 1
                while (r <= barScanEnd) {
                    add(r)
                    r += 2
                }
                if (lastOrNull() != barScanEnd) add(barScanEnd)
            }
            val cols = 24
            var topMaxLuma = 0
            var topMinLuma = 255
            var topSum = 0L
            var bottomMaxLuma = 0
            var bottomMinLuma = 255
            var bottomSum = 0L
            var barSamples = 0
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                for (r in barRows) {
                    val tl = lumaAt(x, r.coerceIn(0, height - 1))
                    val bl = lumaAt(x, (height - 1 - r).coerceIn(0, height - 1))
                    if (tl > 14 || bl > 14) return null
                    topMaxLuma = maxOf(topMaxLuma, tl)
                    topMinLuma = minOf(topMinLuma, tl)
                    topSum += tl
                    bottomMaxLuma = maxOf(bottomMaxLuma, bl)
                    bottomMinLuma = minOf(bottomMinLuma, bl)
                    bottomSum += bl
                    barSamples++
                }
            }
            if (barSamples == 0) return null
            if (topMaxLuma - topMinLuma > 10 || bottomMaxLuma - bottomMinLuma > 10) return null
            if (topSum / barSamples > 6L || bottomSum / barSamples > 6L) return null

            // Confirm inner 16:9 region has genuine visible contrast (never crop dark artistic covers).
            var centerMaxLuma = 0
            var centerMinLuma = 255
            var innerTopEdgeMax = 0
            var innerBottomEdgeMax = 0
            val yStart = (top + 2).coerceIn(0, height - 1)
            val yEnd = (bottomStart - 3).coerceIn(yStart, height - 1)
            for (c in 0 until cols) {
                val x = ((c + 0.5f) * width / cols).toInt().coerceIn(0, width - 1)
                innerTopEdgeMax = maxOf(
                    innerTopEdgeMax,
                    lumaAt(x, (top + 2).coerceIn(0, height - 1)),
                    lumaAt(x, (top + 6).coerceIn(0, height - 1)),
                )
                innerBottomEdgeMax = maxOf(
                    innerBottomEdgeMax,
                    lumaAt(x, (bottomStart - 3).coerceIn(0, height - 1)),
                    lumaAt(x, (bottomStart - 7).coerceIn(0, height - 1)),
                )
                for (stepY in 0..4) {
                    val y = (yStart + (yEnd - yStart) * stepY / 4).coerceIn(0, height - 1)
                    val l = lumaAt(x, y)
                    centerMaxLuma = maxOf(centerMaxLuma, l)
                    centerMinLuma = minOf(centerMinLuma, l)
                }
            }
            val barMax = maxOf(topMaxLuma, bottomMaxLuma)
            if (centerMaxLuma < 40 || centerMaxLuma - barMax < 32) return null
            if (innerTopEdgeMax < 24 && innerBottomEdgeMax < 24 && centerMaxLuma < 64) return null
            return top to bottomStart
        }

        fun trimStreamIfBaked(url: String, stream: InputStream): InputStream {
            if (!isLegacy43YtThumbUrl(url)) return stream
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
            val url = model.toStringUrl()
            val sourceKey = YtLetterboxTrim.sourceKeyForUrl(url, data.sourceKey)
            return ModelLoader.LoadData(sourceKey, data.alternateKeys, Fetcher(url, data.fetcher))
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
                        try {
                            callback.onDataReady(YtLetterboxTrim.trimStreamIfBaked(url, data))
                        } catch (e: Exception) {
                            callback.onLoadFailed(e)
                        }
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

    private class VersionedTrimKey(
        private val inner: Key,
        private val version: String,
    ) : Key {
        private val versionBytes = version.toByteArray(Key.CHARSET)

        override fun updateDiskCacheKey(messageDigest: java.security.MessageDigest) {
            inner.updateDiskCacheKey(messageDigest)
            messageDigest.update(versionBytes)
        }

        override fun equals(other: Any?): Boolean =
            other is VersionedTrimKey && inner == other.inner && version == other.version

        override fun hashCode(): Int = 31 * inner.hashCode() + version.hashCode()
    }
}
