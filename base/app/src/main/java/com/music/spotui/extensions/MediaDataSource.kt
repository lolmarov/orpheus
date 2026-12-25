package com.music.spotui.extensions

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.HttpUtil
import app.myspoti.extensions.ExtensionMediaHttp
import java.io.IOException
import java.io.InputStream

/**
 * The player's HTTP data source for an address an extension gave: [MediaHttp] (never a local
 * address, redirects followed by hand and re-checked, the extension's headers dropped on another
 * host) with the same Range / seek behaviour as ExoPlayer's own: a Range header from the
 * position, the bytes skipped when a server answers 200 to a Range, a 416 at the end of the file
 * read as an empty rest. The headers are the data spec's (the extension's included).
 */
internal object MediaRangePolicy {
    /** Use explicit ranges when the native audio length is known. */
    @Volatile var splitAudioFirstPart: Boolean = true
    /** Keep a bounded final byte on continuations, including short tails. */
    @Volatile var splitAudioContinuations: Boolean = true
    /** Keeps 2 MiB video chunks unless toggled for controlled A/B measurements. */
    @Volatile var splitVideoParts: Boolean = true
}

internal fun contentRangeBounds(header: String?): Triple<Long, Long, Long?>? {
    val match = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE).matchEntire(header ?: return null)
        ?: return null
    val start = match.groupValues[1].toLongOrNull() ?: return null
    val end = match.groupValues[2].toLongOrNull() ?: return null
    val total = match.groupValues[3].takeUnless { it == "*" }?.toLongOrNull()
    return Triple(start, end, total)
}

@UnstableApi
internal class MediaDataSource(
    private val nativeVideo: Boolean = false,
    internal var httpOpener: ((url: String, headers: Map<String, String>, fixed: Map<String, String>, timeoutMs: Int) -> ExtensionMediaHttp.Opened)? = null,
    private val clockMs: () -> Long = { android.os.SystemClock.elapsedRealtime() },
) : BaseDataSource(true), HttpDataSource {
    /** Monotonic timing breakdown for the most recent [open] and subsequent [read] calls. */
    data class OpenTiming(
        val openMs: Long,
        val ttfbMs: Long,
        val skipBytesMs: Long,
        val httpCode: Int,
        val range: String,
        val contentLength: Long,
        @Volatile var bytesRead: Long = 0L,
        @Volatile var maxReadGapMs: Long = 0L,
    )

    // Set by OfflineCrypto for our own native YouTube pipeline. Video mode is native too, so it
    // keeps the same headers and stream timing. Initialized from the constructor; a caller may
    // still set it explicitly, as the video probe does.
    var nativeYtm = nativeVideo
    // Stream typical songs over one bounded request. A new connection every 512 KiB
    // caused long waits and repeat HTTP 403 responses during uninterrupted playback.
    internal var audioPartBytes = 8L * 1024 * 1024
    var splitAudioFirstPart: Boolean = MediaRangePolicy.splitAudioFirstPart
    var splitAudioContinuations: Boolean = MediaRangePolicy.splitAudioContinuations
    var trackAlias: String = ""
    var attemptId: Long = 0L
    var streamRole: String = if (nativeVideo) "video" else "playback"
    var onContinuationRefused: ((pos: Long, httpCode: Int) -> DataSpec?)? = null
    private var continuationRefreshUsed = false
    private var timing: StreamTiming? = null
    private val props = HttpDataSource.RequestProperties()
    private var opened: ExtensionMediaHttp.Opened? = null
    private var input: InputStream? = null
    private var spec: DataSpec? = null
    private var started = false
    private var toRead = C.LENGTH_UNSET.toLong()
    private var skip = 0L
    private var code = -1
    @Volatile var lastTiming: OpenTiming? = null
        private set

    private var nextPart: DataSpec? = null

    override fun open(dataSpec: DataSpec): Long {
        continuationRefreshUsed = false
        return openPart(dataSpec, allowRange = nativeYtm)
    }

    private fun openPart(dataSpec: DataSpec, allowRange: Boolean): Long {
        nextPart = null
        lastTiming = null
        spec = dataSpec
        toRead = 0; skip = 0
        transferInitializing(dataSpec)
        val openStartMs = clockMs()
        val fixed = LinkedHashMap<String, String>()
        val total = if (allowRange && dataSpec.uri.isHierarchical)
            dataSpec.uri.getQueryParameter("clen")?.toLongOrNull() else null
        val end = when {
            nativeVideo && MediaRangePolicy.splitVideoParts ->
                boundedRangeEnd(dataSpec.position, dataSpec.length, total, 2L * 1024 * 1024)
            !nativeVideo && splitAudioFirstPart && splitAudioContinuations ->
                boundedRangeEnd(dataSpec.position, dataSpec.length, total, audioPartBytes)
            !nativeVideo && splitAudioFirstPart && !splitAudioContinuations ->
                nativeRangeEnd(dataSpec.position, dataSpec.length, total)
            else -> null
        }
        val rangeHeader = if (end != null) {
            "bytes=${dataSpec.position}-$end".also { fixed["Range"] = it }
        } else if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            ("bytes=${dataSpec.position}-" + if (dataSpec.length != C.LENGTH_UNSET.toLong()) (dataSpec.position + dataSpec.length - 1).toString() else "").also {
                fixed["Range"] = it
            }
        } else "full"
        val streamHeaders = props.snapshot + dataSpec.httpRequestHeaders
        val customOpener = httpOpener
        val trace = if (nativeYtm && customOpener == null) {
            StreamTiming(openStartMs, trackAlias, attemptId, streamRole, dataSpec.position, dataSpec.length)
        } else null
        timing = trace
        val preferred = streamUserAgent(nativeYtm, streamHeaders, System.getProperty("http.agent"))
        preferred?.let { fixed["User-Agent"] = it }
        val o = try {
            if (customOpener != null) {
                customOpener(dataSpec.uri.toString(), streamHeaders, fixed, TIMEOUT_MS)
            } else {
                (trace?.http ?: MediaHttp.http).open(dataSpec.uri.toString(), headers = streamHeaders, fixed = fixed, timeoutMs = TIMEOUT_MS)
            }
        } catch (e: IOException) {
            val failMs = clockMs() - openStartMs
            lastTiming = OpenTiming(failMs, -1L, 0L, -1, rangeHeader, -1L)
            if (customOpener == null) {
                app.myspoti.host.android.Logbook.event(
                    category = "http",
                    stage = "connect",
                    trackIdOrAlias = trackAlias.ifBlank { null },
                    reason = e.javaClass.simpleName,
                    metrics = mapOf("openMs" to failMs.toString(), "httpCode" to "unknown", "range" to rangeHeader, "role" to streamRole),
                )
            }
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        val ttfbMs = clockMs() - openStartMs
        val bounds = contentRangeBounds(o.response.header("Content-Range"))
        trace?.headers(o, ttfbMs, rangeHeader != "full", bounds)
        opened = o
        val r = o.response
        code = r.code
        if (end != null && total != null) {
            // HTTP 200 means the origin ignored Range. Consume that response as usual.
            // A 416 or a part the origin did not honour retries once without our split range,
            // audio and video alike; the retry never asks for a part again.
            if (code == 416 || (code == 206 && !isExactPart(r.header("Content-Range"), dataSpec.position, end, total))) {
                closeResponse()
                return openPart(dataSpec, allowRange = false)
            }
            if (code == 206 && end + 1 < total) nextPart = dataSpec.subrange(end + 1 - dataSpec.position)
        } else if (code == 206 && (bounds == null || bounds.first != dataSpec.position)) {
            // Never splice bytes from a 206 without an explicit Content-Range matching dataSpec.position.
            closeResponse()
            throw HttpDataSource.HttpDataSourceException(
                "Unexpected Content-Range start ${bounds?.first} != ${dataSpec.position}",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        if (dataSpec.position > 0L && code in 201..299 && code != 206) {
            closeResponse()
            throw HttpDataSource.HttpDataSourceException(
                "Unverified response status $code for ranged position ${dataSpec.position}",
                dataSpec,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                HttpDataSource.HttpDataSourceException.TYPE_OPEN,
            )
        }
        if (code !in 200..299) {
            val message = r.message
            val headers = r.headers.toMultimap()
            // At the very end of the file: nothing left to read, not an error.
            if (code == 416 && dataSpec.position == HttpUtil.getDocumentSize(r.header("Content-Range"))) {
                closeResponse()
                started = true
                lastTiming = OpenTiming(ttfbMs, ttfbMs, 0L, code, rangeHeader, 0L)
                transferStarted(dataSpec)
                return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else 0
            }
            val body = runCatching { r.peekBody(4096).bytes() }.getOrDefault(ByteArray(0))
            closeResponse()
            lastTiming = OpenTiming(ttfbMs, ttfbMs, 0L, code, rangeHeader, -1L)
            if (customOpener == null) {
                app.myspoti.host.android.Logbook.event(
                    category = "http",
                    stage = "ttfb",
                    trackIdOrAlias = trackAlias.ifBlank { null },
                    reason = "http_error",
                    metrics = mapOf("httpCode" to code.toString(), "ttfbMs" to ttfbMs.toString(), "range" to rangeHeader, "role" to streamRole),
                )
            }
            throw HttpDataSource.InvalidResponseCodeException(code, message, null, headers, dataSpec, body)
        }
        skip = if (code == 200 && dataSpec.position != 0L) dataSpec.position else 0L
        toRead = if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else {
            val length = HttpUtil.getContentLength(r.header("Content-Length"), r.header("Content-Range"))
            if (length != C.LENGTH_UNSET.toLong()) length - skip else C.LENGTH_UNSET.toLong()
        }
        if (code == 206 && end != null) toRead = end + 1 - dataSpec.position
        input = r.body.byteStream()
        started = true
        transferStarted(dataSpec)
        val skipStartMs = clockMs()
        try { skipBytes() } catch (e: IOException) {
            closeResponse()
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, dataSpec, HttpDataSource.HttpDataSourceException.TYPE_OPEN)
        }
        val nowMs = clockMs()
        lastTiming = OpenTiming(
            openMs = nowMs - openStartMs,
            ttfbMs = ttfbMs,
            skipBytesMs = nowMs - skipStartMs,
            httpCode = code,
            range = rangeHeader,
            contentLength = toRead,
        )
        // CacheDataSource must see the whole logical length, not an artificial chunk boundary.
        return if (nextPart != null && total != null) total - dataSpec.position else toRead
    }

    private fun skipBytes() {
        val s = input ?: return
        val junk = ByteArray(4096)
        while (skip > 0) {
            val n = s.read(junk, 0, minOf(skip, junk.size.toLong()).toInt())
            if (n < 0) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            skip -= n
            bytesTransferred(n)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (toRead == 0L) {
            val continuation = nextPart ?: return C.RESULT_END_OF_INPUT
            close()
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            // Audio caps only the first request (when Variant A is enabled). Video caps every
            // continuation too when enabled. If a continuation is refused (401/403/404/410),
            // refresh ONCE via [onContinuationRefused] instead of retrying the dead URL via Media3.
            val keepRange = nativeVideo || (nativeYtm && splitAudioFirstPart && splitAudioContinuations)
            try {
                openPart(continuation, allowRange = keepRange)
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                val status = e.responseCode
                if (status !in REFUSED_STATUSES || continuationRefreshUsed) throw e
                val hook = onContinuationRefused ?: throw e
                val replacement = hook(continuation.position, status) ?: throw e
                continuationRefreshUsed = true
                openPart(replacement, allowRange = keepRange)
            }
            if (toRead == 0L) return C.RESULT_END_OF_INPUT
        }
        val s = input ?: return C.RESULT_END_OF_INPUT
        val want = if (toRead == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), toRead).toInt()
        val readingAt = clockMs()
        val n = try {
            s.read(buffer, offset, want)
        } catch (e: IOException) {
            throw HttpDataSource.HttpDataSourceException.createForIOException(e, spec!!, HttpDataSource.HttpDataSourceException.TYPE_READ)
        }
        if (n < 0 && nativeYtm && toRead > 0) throw java.io.EOFException("Incomplete media response")
        if (n < 0) return C.RESULT_END_OF_INPUT
        val nowMs = clockMs()
        lastTiming?.let { t ->
            if (t.bytesRead == 0L && n > 0) timing?.firstRead(nowMs)
            t.bytesRead += n
            val gap = nowMs - readingAt
            if (gap > t.maxReadGapMs) t.maxReadGapMs = gap
            if (gap >= READ_GAP_LOG_MS && httpOpener == null) {
                app.myspoti.host.android.Logbook.event(
                    category = "http",
                    stage = "bytes",
                    reason = "read_gap",
                    metrics = mapOf("gapMs" to gap.toString(), "bytes" to t.bytesRead.toString(), "httpCode" to code.toString()),
                )
            }
        }
        if (toRead != C.LENGTH_UNSET.toLong()) toRead -= n
        bytesTransferred(n)
        return n
    }

    override fun close() {
        if (started) lastTiming?.let { timing?.finish(it) }
        timing = null
        nextPart = null
        closeResponse()
        if (started) { started = false; transferEnded() }
    }

    private fun closeResponse() {
        runCatching { input?.close() }
        runCatching { opened?.close() }
        input = null; opened = null
    }

    override fun getUri(): Uri? = opened?.url?.toString()?.let(Uri::parse) ?: spec?.uri

    override fun getResponseCode(): Int = code
    override fun getResponseHeaders(): Map<String, List<String>> = opened?.response?.headers?.toMultimap().orEmpty()
    override fun setRequestProperty(name: String, value: String) = props.set(name, value)
    override fun clearRequestProperty(name: String) = props.remove(name)
    override fun clearAllRequestProperties() = props.clear()

    /** What opens the data source above. */
    class Factory : DataSource.Factory {
        override fun createDataSource(): DataSource = MediaDataSource()
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
        const val READ_GAP_LOG_MS = 500L
        val REFUSED_STATUSES = setOf(401, 403, 404, 410)
    }
}

// Limit the first wait and the bytes discarded when the user skips. Leave Media3's
// bounded reads (cache gaps), unknown lengths and short tails untouched.
internal fun nativeRangeEnd(start: Long, length: Long, size: Long?): Long? =
    rangeEnd(start, length, size, part = 512L * 1024)

// Video uses bigger parts: 2 MiB, on the first request and on every continuation, so a slow
// origin is reopened a quarter as often. Same rules as audio otherwise.
internal fun videoRangeEnd(start: Long, length: Long, size: Long?): Long? =
    rangeEnd(start, length, size, part = 2L * 1024 * 1024)

// Bounds every open-ended request (including small files and tails) to [part] bytes so
// googlevideo.com never receives an unbounded GET that can trigger ~2 KB/s throttling.
internal fun boundedRangeEnd(start: Long, length: Long, size: Long?, part: Long): Long? {
    if (length != -1L || size == null || start < 0L || size <= start || part <= 0L) return null
    val remaining = size - start
    return if (remaining <= part) size - 1 else start + part - 1
}

private fun rangeEnd(start: Long, length: Long, size: Long?, part: Long): Long? {
    if (length != -1L || size == null || start < 0L || size <= start || size - start <= part) return null
    // size - start > part keeps the end inside [start, size), so it cannot overflow.
    return start + part - 1
}

internal fun isExactPart(header: String?, start: Long, end: Long, size: Long): Boolean =
    header?.trim().equals("bytes $start-$end/$size", ignoreCase = true)
