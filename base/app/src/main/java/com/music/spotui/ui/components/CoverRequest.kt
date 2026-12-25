package com.music.spotui.ui.components

import android.graphics.drawable.Drawable
import android.os.SystemClock
import androidx.compose.ui.unit.dp
import app.myspoti.api.resolveYtmCoverUri
import app.myspoti.host.android.Logbook
import com.bumptech.glide.Priority
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target

internal val COVER_TILE_MIN_PX = 240
internal val COVER_CARD_MIN_PX = 480
internal val SEARCH_ROW_COVER_SIZE = 48.dp
internal val LIBRARY_ROW_COVER_SIZE = 54.dp
internal val LIBRARY_GRID_COVER_SIZE = 180.dp
internal val SHELF_CARD_COVER_SIZE = 132.dp

/** Pure request descriptor so tests can assert exact Glide EngineKey parity without Android views. */
internal data class CoverCropSpec(
    val url: String,
    val sizePx: Int,
    val centerCrop: Boolean = true,
    val diskCache: DiskCacheStrategy = DiskCacheStrategy.AUTOMATIC,
)

/** Canonical URL normalizer shared by preload and display for list rows (48–54 dp). */
internal fun resolveCoverTileUrl(raw: String, fallbackUri: String = "", minPx: Int = COVER_TILE_MIN_PX): String {
    val normalized = if (raw.startsWith("http", ignoreCase = true) || fallbackUri.isNotBlank()) {
        val candidate = if (fallbackUri.contains("ytmusic:", ignoreCase = true) || raw.contains("googleusercontent.com") || raw.contains("ytimg.com")) {
            resolveYtmCoverUri(raw, fallbackUri, minPx = minPx)
        } else {
            raw
        }
        spotifyImageUrl(candidate) ?: candidate
    } else {
        raw
    }
    return normalized.trim()
}

/** Canonical URL normalizer shared by preload and display for cards/shelves. */
internal fun resolveCoverCardUrl(raw: String, fallbackUri: String = "", minPx: Int = COVER_CARD_MIN_PX): String =
    resolveCoverTileUrl(raw, fallbackUri, minPx = minPx)

internal fun coverCropSpec(url: String, sizePx: Int): CoverCropSpec =
    CoverCropSpec(url = url.trim(), sizePx = sizePx.coerceAtLeast(1))

/**
 * Shared Glide request builder used by BOTH preload (`Priority.LOW`) and visible `GlideImage`
 * (`ContentScale.Crop`). Matching `model`, `override(sizePx, sizePx)`, `optionalCenterCrop()`,
 * and `DiskCacheStrategy.AUTOMATIC` guarantees Glide `EngineKey` hits `MEMORY_CACHE` on scroll.
 */
internal fun RequestManager.buildCoverCropRequest(url: String, sizePx: Int): RequestBuilder<Drawable> {
    val spec = coverCropSpec(url, sizePx)
    return load(spec.url)
        .override(spec.sizePx, spec.sizePx)
        .optionalCenterCrop()
        .diskCacheStrategy(spec.diskCache)
}

internal fun RequestBuilder<Drawable>.applyCoverCropSpec(sizePx: Int): RequestBuilder<Drawable> =
    override(sizePx.coerceAtLeast(1), sizePx.coerceAtLeast(1))
        .optionalCenterCrop()
        .diskCacheStrategy(DiskCacheStrategy.AUTOMATIC)

/**
 * Privacy-safe, bounded diagnostic telemetry for cover preloading and display hits.
 * Keys strictly by opaque integer hash — never logs raw URLs, query strings, or titles.
 */
internal object CoverTelemetry {
    private const val MAX_TRACKED = 192
    private val lock = Any()
    internal var clockMs: () -> Long = {
        runCatching { SystemClock.elapsedRealtime() }.getOrElse { System.currentTimeMillis() }
    }
    private val preloadStarted = object : LinkedHashMap<Int, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Long>?) = size > MAX_TRACKED
    }
    private val preloadFinished = object : LinkedHashMap<Int, Pair<Long, String>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Pair<Long, String>>?) = size > MAX_TRACKED
    }

    private fun slotHash(url: String, sizePx: Int): Int = (url.hashCode() * 31) xor sizePx

    fun onPreloadQueued(screen: String, url: String, sizePx: Int, reason: String) {
        val now = clockMs()
        val hash = slotHash(url, sizePx)
        synchronized(lock) { preloadStarted[hash] = now }
        runCatching {
            Logbook.event(
                category = "cover",
                stage = "preload_queued",
                metrics = mapOf("screen" to screen, "slot" to Integer.toHexString(hash), "px" to sizePx.toString(), "reason" to reason),
            )
        }
    }

    fun onPreloadCancelled(screen: String, count: Int, reason: String) {
        if (count <= 0) return
        runCatching {
            Logbook.event(
                category = "cover",
                stage = "preload_cancelled",
                metrics = mapOf("screen" to screen, "count" to count.toString(), "reason" to reason),
            )
        }
    }

    fun onPreloadDone(screen: String, url: String, sizePx: Int, source: String, ok: Boolean) {
        val now = clockMs()
        val hash = slotHash(url, sizePx)
        val dt = synchronized(lock) {
            val started = preloadStarted[hash]
            if (ok) preloadFinished[hash] = now to source
            if (started != null) (now - started).coerceAtLeast(0L) else -1L
        }
        runCatching {
            Logbook.event(
                category = "cover",
                stage = "preload_done",
                metrics = mapOf(
                    "screen" to screen,
                    "slot" to Integer.toHexString(hash),
                    "px" to sizePx.toString(),
                    "dtMs" to dt.toString(),
                    "source" to source,
                    "ok" to ok.toString(),
                ),
            )
        }
    }

    fun onRowDrawn(screen: String, url: String, sizePx: Int, source: String, dtFromAttachMs: Long) {
        val hash = slotHash(url, sizePx)
        val now = clockMs()
        val leadMs = synchronized(lock) {
            preloadFinished[hash]?.first?.let { (now - it).coerceAtLeast(0L) } ?: -1L
        }
        runCatching {
            Logbook.event(
                category = "cover",
                stage = "row_drawn",
                metrics = mapOf(
                    "screen" to screen,
                    "slot" to Integer.toHexString(hash),
                    "px" to sizePx.toString(),
                    "source" to source,
                    "preloaded" to (leadMs >= 0L).toString(),
                    "leadMs" to leadMs.toString(),
                    "dtMs" to dtFromAttachMs.toString(),
                ),
            )
        }
    }

    fun preloadListener(
        screen: String,
        url: String,
        sizePx: Int,
        onFailed: (() -> Unit)? = null,
    ): RequestListener<Drawable> =
        object : RequestListener<Drawable> {
            override fun onLoadFailed(
                e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean,
            ): Boolean {
                onPreloadDone(screen, url, sizePx, "FAILED", ok = false)
                onFailed?.invoke()
                return false
            }

            override fun onResourceReady(
                resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean,
            ): Boolean {
                onPreloadDone(screen, url, sizePx, dataSource.name, ok = true)
                return false
            }
        }

    /** Classifies a GlideException into a bounded retryable/terminal bucket (never logs raw URLs). */
    fun isTransientFailure(e: GlideException?): Boolean {
        if (e == null) return true
        val rootCauses = e.rootCauses
        if (rootCauses.any { it is com.music.spotui.data.DataSaver.Blocked }) return false
        val msg = (listOfNotNull(e.message) + rootCauses.mapNotNull { it.message }).joinToString(" ").lowercase()
        if ("404" in msg || "410" in msg || "decode" in msg || "invalid image" in msg || "malformed" in msg) return false
        return true
    }
}

/**
 * Tracks bounded retry state for visible cover composables (1 automatic retry on transient failure
 * while the row remains mounted, cancelled automatically on key/URL change).
 */
internal class CoverRetryPolicy(private val maxAutoRetries: Int = 1) {
    private val attempts = mutableMapOf<String, Int>()

    fun shouldRetry(key: String, transient: Boolean): Boolean {
        if (!transient) return false
        val count = attempts[key] ?: 0
        if (count >= maxAutoRetries) return false
        attempts[key] = count + 1
        return true
    }

    fun clear(key: String) {
        attempts.remove(key)
    }

    fun retainOnly(keys: Set<String>) {
        attempts.keys.retainAll(keys)
    }

    fun clearAll() {
        attempts.clear()
    }
}
