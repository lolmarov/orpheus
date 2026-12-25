package com.music.spotui.video

import android.os.SystemClock
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.music.spotui.extensions.MediaDataSource

/** Direct YTM clips share the network pool with audio, but use larger bounded reads. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun clipHttpFactory(headers: Map<String, String>): DataSource.Factory =
    DataSource.Factory {
        MediaDataSource(nativeVideo = true).apply {
            headers.forEach { (name, value) -> setRequestProperty(name, value) }
        }
    }

/** One listener per upstream DataSource, never shared by a prefetch and playback. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class ClipTransfer(
    private val ref: String,
    private val emit: (String) -> Unit,
    private val measure: (Long) -> Unit = {},
) : TransferListener {
    private var windowStart = -1L
    private var lastByte = -1L
    private var windowBytes = 0L
    private var start = 0L
    private var pos = 0L
    private var headersMs = -1L
    private var size = 0L

    fun open(now: Long, position: Long) {
        start = now
        pos = position
        headersMs = -1L
        size = 0L
        lastByte = -1L
    }
    fun headers(now: Long) { headersMs = now - start }
    fun bytes(now: Long, count: Int) {
        if (count <= 0) return
        // Count only continuous reads. Exclude handshake, the first chunk, pauses
        // from the loader and time spent playing out of cache.
        if (lastByte < 0 || now - lastByte !in 0L..750L) {
            windowStart = now
            windowBytes = 0L
        } else {
            windowBytes += count
            if (now - windowStart >= 1_000L) {
                measure(windowBytes * 8_000L / (now - windowStart))
                windowStart = now
                windowBytes = 0L
            }
        }
        lastByte = now
        if (size == 0L && count > 0) {
            emit("yt_trace: ref=$ref stage=video_first_byte pos=$pos headersMs=$headersMs firstByteMs=${now - start}")
        }
        size += count
    }
    fun end(now: Long) {
        emit("yt_trace: ref=$ref stage=video_end pos=$pos bytes=$size elapsedMs=${now - start}")
    }

    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        open(SystemClock.elapsedRealtime(), dataSpec.position)
    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        headers(SystemClock.elapsedRealtime())
    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) =
        bytes(SystemClock.elapsedRealtime(), bytesTransferred)
    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) =
        end(SystemClock.elapsedRealtime())
}

/** Per-source, so another track or a concurrent preload cannot lower this video's quality. */
internal class ClipDelivery {
    private var at = -1L
    private var lastBps = 0L
    private var estimate: Long? = null

    @Synchronized fun sample(now: Long, bps: Long) {
        estimate = if (at >= 0 && now - at in 0L..4_000L) maxOf(lastBps, bps) else null
        lastBps = bps
        at = now
    }

    @Synchronized fun limit(now: Long): Long? = estimate?.takeIf { now - at in 0L..8_000L }
}

internal fun <T> fitVideoDelivery(
    streams: List<T>, automatic: Boolean, stalled: Boolean, bps: Long?, bitrate: (T) -> Int,
): List<T> {
    if (!automatic || !stalled || bps == null || bps <= 0) return streams
    val measured = streams.filter { bitrate(it) > 0 }
    if (measured.isEmpty() || measured.maxOf(bitrate) <= bps) return streams
    return measured.filter { bitrate(it) <= bps * 4 / 5 }.ifEmpty { listOf(measured.minBy(bitrate)) }
}

/** A rejected signed URL goes to the session's single refresh instead of reopening it unchanged. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object ClipLoadPolicy : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy() {
    fun status(error: Throwable): Int? =
        generateSequence(error) { it.cause }.take(8)
            .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
            .firstOrNull()?.responseCode

    fun transientNetwork(error: Throwable): Boolean {
        status(error)?.let { return it == 408 || it in 502..504 }
        return generateSequence(error) { it.cause }.take(8).any {
            it is java.net.SocketTimeoutException || it is java.net.UnknownHostException ||
                it is java.net.SocketException || it is java.io.EOFException
        }
    }

    fun expired(code: Int?) = code == 401 || code == 403 || code == 410

    override fun getRetryDelayMsFor(info: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (expired(status(info.exception))) androidx.media3.common.C.TIME_UNSET else super.getRetryDelayMsFor(info)
}
