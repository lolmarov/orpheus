package com.music.spotui.video

import app.myspoti.host.android.Logbook
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Traces every [YouTubeSource.info] call with lines starting exactly `yt_trace:`.
 *
 * One `stage=info` line per call carries the video alias, a unique sequential op, elapsed
 * time, result, whether it was forced fresh, whether this caller ran the load (owner) or
 * reused a cached/in-flight answer (reuse), and the resolved stream counts. Every HTTP
 * request the extractor makes inside that call logs one compact `stage=http` line, and an
 * OkHttp [EventListener] adds one `stage=http_timing` line per such request with the
 * DNS/connect/TLS/first-headers durations.
 *
 * Privacy is structural: lines only ever carry an alias (`t1`), coarse allowlisted endpoint
 * labels, counts, statuses, exception class names and durations. No id, URL, host, IP,
 * cookie, message or title is passed to any builder. The builders are pure so the format
 * and timing are unit-testable; [emit] is the only place that touches [Logbook].
 */
internal object YtMetadataTrace {
    const val PREFIX = "yt_trace:"

    private val opSeq = AtomicLong(0)

    /** A fresh, strictly increasing op id, shared by all info calls. */
    fun nextOp(): Long = opSeq.incrementAndGet()

    /** elapsed in whole milliseconds, floored at 0 (monotonic nanos in, never negative). */
    fun elapsedMs(startNs: Long, endNs: Long): Long = ((endNs - startNs) / 1_000_000L).coerceAtLeast(0L)

    // ---- Endpoint allowlist: coarse labels only, never a raw URL/host -------------------
    private val ENDPOINTS = setOf("player", "next", "search", "browse", "other")

    fun endpointLabel(url: String?): String {
        val u = url?.lowercase().orEmpty()
        val label = when {
            u.contains("/youtubei/v1/player") -> "player"
            u.contains("/youtubei/v1/next") -> "next"
            u.contains("/youtubei/v1/search") -> "search"
            u.contains("/youtubei/v1/browse") -> "browse"
            else -> "other"
        }
        return if (label in ENDPOINTS) label else "other"
    }

    // ---- Pure line builders ------------------------------------------------------------
    fun infoLine(
        ref: String, op: Long, elapsedMs: Long, result: String,
        fresh: Boolean, owner: Boolean, audio: Int, video: Int, videoOnly: Int,
    ): String = buildString {
        append(PREFIX).append(" ref=").append(ref)
        append(" stage=info")
        append(" op=").append(op)
        append(" elapsedMs=").append(elapsedMs)
        append(" result=").append(result)
        append(" fresh=").append(fresh)
        append(" owner=").append(owner)
        append(" audio=").append(audio)
        append(" video=").append(video)
        append(" videoOnly=").append(videoOnly)
    }

    fun httpLine(
        ref: String, op: Long, index: Int, endpoint: String,
        status: Int, elapsedMs: Long, exceptionClass: String?,
    ): String = buildString {
        append(PREFIX).append(" ref=").append(ref)
        append(" stage=http")
        append(" op=").append(op)
        append(" index=").append(index)
        append(" endpoint=").append(endpoint)
        append(" status=").append(status)
        append(" elapsedMs=").append(elapsedMs)
        append(" error=").append(exceptionClass ?: "none")
    }

    fun timingLine(
        ref: String, op: Long, index: Int, dnsMs: Long, connectMs: Long, tlsMs: Long, headersMs: Long,
        reused: Boolean = false,
    ): String =
        buildString {
            append(PREFIX).append(" ref=").append(ref)
            append(" stage=http_timing")
            append(" op=").append(op)
            append(" index=").append(index)
            append(" dnsMs=").append(dnsMs)
            append(" connectMs=").append(connectMs)
            append(" tlsMs=").append(tlsMs)
            append(" reused=").append(reused)
            append(" headersMs=").append(headersMs)
        }

    /** Records [line] through the app log; the only side effect of this object. */
    fun emit(line: String) {
        Logbook.log(line)
    }

    // ---- Scoped ThreadLocal correlation for the synchronous StreamInfo.getInfo -----------
    private class HttpScope(
        val ref: String,
        val op: Long,
        val attemptId: Long = 0L,
        val qGen: Long = 0L,
        val role: String = "audio",
        val startedAtMs: Long = 0L,
    ) {
        val index = AtomicInteger(0)
    }

    private val scope = ThreadLocal<HttpScope?>()

    /**
     * Runs [block] (the synchronous `StreamInfo.getInfo`) with the current info trace
     * installed on this thread, so [OkDownloader][YouTubeSource]'s HTTP calls made inside
     * it can read the same ref/op. Always removed in `finally`.
     */
    fun <T> scopedHttp(
        ref: String,
        op: Long,
        attemptId: Long = 0L,
        qGen: Long = 0L,
        role: String = "audio",
        startedAtMs: Long = 0L,
        block: () -> T,
    ): T {
        val previous = scope.get()
        scope.set(HttpScope(ref, op, attemptId, qGen, role, startedAtMs))
        try {
            return block()
        } finally {
            if (previous == null) scope.remove() else scope.set(previous)
        }
    }

    fun currentRef(): String? = scope.get()?.ref
    fun currentOp(): Long? = scope.get()?.op
    fun currentAttempt(): app.myspoti.host.android.PlaybackAttempt? = scope.get()?.let {
        if (it.attemptId > 0L) {
            app.myspoti.host.android.PlaybackAttempt(
                attemptId = it.attemptId,
                qGen = it.qGen,
                trackAlias = it.ref,
                role = it.role,
                startedAtMs = it.startedAtMs,
            )
        } else null
    }

    /** Per-call HTTP request index (0-based), or null when no info call is in scope. */
    fun nextHttpIndex(): Int? = scope.get()?.let { it.index.getAndIncrement() }

    /** The request tag carrying ref/op/index to the OkHttp EventListener (no URL or host in it). */
    class RequestTag(val ref: String, val op: Long, val index: Int)

    // ---- OkHttp EventListener: DNS/connect/TLS/first-headers durations ------------------
    private fun sinceOrUnknown(startNs: Long): Long =
        if (startNs < 0L) -1L else elapsedMs(startNs, System.nanoTime())

    /**
     * A per-call listener reporting the coarse phase durations for tagged requests only.
     * It observes timing; it never alters a request, a response or a retry.
     */
    val eventListenerFactory: EventListener.Factory = EventListener.Factory { call: Call ->
        object : EventListener() {
            private var callStartNs = -1L
            private var dnsStartNs = -1L
            private var connectStartNs = -1L
            private var tlsStartNs = -1L
            private var dnsMs = -1L
            private var connectMs = -1L
            private var tlsMs = -1L
            private var headersMs = -1L
            private var reused = false

            override fun callStart(call: Call) { callStartNs = System.nanoTime() }
            override fun dnsStart(call: Call, domainName: String) { dnsStartNs = System.nanoTime() }
            override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
                dnsMs = sinceOrUnknown(dnsStartNs)
            }
            override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
                connectStartNs = System.nanoTime()
            }
            override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
                connectMs = sinceOrUnknown(connectStartNs)
            }
            override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
                reused = connectStartNs < 0L
            }
            override fun secureConnectStart(call: Call) { tlsStartNs = System.nanoTime() }
            override fun secureConnectEnd(call: Call, handshake: Handshake?) { tlsMs = sinceOrUnknown(tlsStartNs) }
            override fun responseHeadersStart(call: Call) { headersMs = sinceOrUnknown(callStartNs) }

            private fun report(call: Call) {
                val tag = call.request().tag(RequestTag::class.java) ?: return
                emit(timingLine(tag.ref, tag.op, tag.index, dnsMs, connectMs, tlsMs, headersMs, reused))
            }
            override fun callEnd(call: Call) = report(call)
            override fun callFailed(call: Call, ioe: IOException) = report(call)
        }
    }
}
