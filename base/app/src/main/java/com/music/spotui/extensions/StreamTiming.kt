package com.music.spotui.extensions

import android.os.SystemClock
import app.myspoti.extensions.ExtensionMediaHttp
import app.myspoti.extensions.SafeNet
import app.myspoti.host.android.Logbook
import okhttp3.Call
import okhttp3.Connection
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.Protocol
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

internal fun streamUserAgent(native: Boolean, headers: Map<String, String>, fallback: String?): String? =
    if (native) headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value?.takeIf { it.isNotBlank() } ?: fallback
    else fallback

/** One listener per open, including redirects. No URLs, hosts, addresses or headers in telemetry. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class StreamTiming(
    private val start: Long,
    private val alias: String = "",
    private val attempt: Long = 0L,
    private val role: String = "playback",
    private val reqPos: Long = 0L,
    private val reqLen: Long = -1L,
) : EventListener() {
    private companion object { val sequence = AtomicLong() }
    private val id = sequence.incrementAndGet().toString()
    private var dnsStart = 0L
    private var connectStart = 0L
    private var tlsStart = 0L
    private var dns = 0L
    private var connect = 0L
    private var tls = 0L
    private var reused = false
    private var firstBody = -1L
    private var headerMs = 0L

    val http = ExtensionMediaHttp(transport = ExtensionMediaHttp.Transport { request, timeout ->
        // Keep the shared pool, DNS safeguards, explicit redirects and timeout policy.
        SafeNet.client.newBuilder().eventListener(this)
            .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeout.toLong(), TimeUnit.MILLISECONDS)
            .build().newCall(request).execute()
    })
    override fun dnsStart(call: Call, domainName: String) { dnsStart = SystemClock.elapsedRealtime() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
        dns += SystemClock.elapsedRealtime() - dnsStart
    }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        connectStart = SystemClock.elapsedRealtime()
    }
    override fun secureConnectStart(call: Call) { tlsStart = SystemClock.elapsedRealtime() }
    override fun secureConnectEnd(call: Call, handshake: Handshake?) { tls += SystemClock.elapsedRealtime() - tlsStart }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
        connect += SystemClock.elapsedRealtime() - connectStart
    }
    override fun connectionAcquired(call: Call, connection: Connection) {
        reused = connectStart == 0L
        connectStart = 0L
    }
    fun headers(
        opened: ExtensionMediaHttp.Opened,
        elapsed: Long,
        ranged: Boolean,
        bounds: Triple<Long, Long, Long?>? = null,
    ) {
        headerMs = elapsed
        val metrics = linkedMapOf(
            "op" to id,
            "attempt" to attempt.toString(),
            "role" to role,
            "pos" to reqPos.toString(),
            "reqLen" to reqLen.toString(),
            "dnsMs" to dns.toString(),
            "connectMs" to (connect - tls).coerceAtLeast(0L).toString(),
            "tlsMs" to tls.toString(),
            "reused" to reused.toString(),
            "hops" to opened.redirects.toString(),
            "range" to ranged.toString(),
            "headersMs" to elapsed.toString(),
            "httpCode" to opened.response.code.toString(),
        )
        if (bounds != null) {
            metrics["respStart"] = bounds.first.toString()
            metrics["respEnd"] = bounds.second.toString()
            metrics["respTotal"] = (bounds.third ?: -1L).toString()
        }
        Logbook.event(
            category = "http",
            stage = "headers",
            catalog = "ytm",
            trackIdOrAlias = alias.ifBlank { null },
            metrics = metrics,
        )
    }
    fun firstRead(at: Long) {
        firstBody = at
        Logbook.event(
            category = "http",
            stage = "body",
            catalog = "ytm",
            trackIdOrAlias = alias.ifBlank { null },
            metrics = mapOf(
                "op" to id, "attempt" to attempt.toString(), "role" to role,
                "firstReadMs" to (at - start).toString(), "afterHeadersMs" to (at - start - headerMs).toString(),
            ),
        )
    }
    fun finish(timing: MediaDataSource.OpenTiming) {
        if (firstBody < 0L) return
        Logbook.event(
            category = "http",
            stage = "end",
            catalog = "ytm",
            trackIdOrAlias = alias.ifBlank { null },
            metrics = mapOf(
                "op" to id, "attempt" to attempt.toString(), "role" to role,
                "bytes" to timing.bytesRead.toString(), "maxReadMs" to timing.maxReadGapMs.toString(),
                "elapsedMs" to (SystemClock.elapsedRealtime() - firstBody).toString(),
            ),
        )
    }
}
