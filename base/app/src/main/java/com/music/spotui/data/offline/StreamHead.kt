package com.music.spotui.data.offline

import app.myspoti.extensions.ExtensionMediaHttp
import app.myspoti.host.android.Logbook
import com.music.spotui.extensions.MediaHttp
import java.io.IOException
import java.net.URI

/**
 * The first bytes of the next song an extension streams (an `audio-source` answer with a url),
 * read ahead while the one before plays: the player starts on them at once and asks the rest of
 * the file from where they end (an HTTP range). One song at a time, in memory, dropped once served
 * or stale. Anything unusual (no range support, a short file, an error) leaves no head, and the
 * song opens as before.
 */
internal object StreamHead {
    /** How much is read ahead. */
    const val BYTES = 256 * 1024

    class Head(val key: String, val url: String, val bytes: ByteArray, val total: Long, val until: Long)

    private var slot: Head? = null

    @Synchronized fun put(head: Head) { slot = head }

    /**
     * The head of the song [key] read from [url], given once; null when there is none, it is of
     * another address, or it went stale ([Head.until]).
     */
    @Synchronized fun take(key: String, url: String, now: Long = System.currentTimeMillis()): Head? {
        val h = slot ?: return null
        if (h.key != key) {
            if (now >= h.until) slot = null
            return null
        }
        slot = null
        return h.takeIf { it.url == url && now < it.until }
    }

    /** The total of a `Content-Range: bytes 0-524287/9876543`, or null. */
    fun total(contentRange: String?): Long? =
        contentRange?.takeIf { it.trim().startsWith("bytes 0-") }?.substringAfter('/')?.trim()?.toLongOrNull()

    /**
     * Reads the first [BYTES] of [url] (with the extension's [headers]) and keeps them for the
     * song [key] until [until]. Stops early, keeping nothing, once [active] says the song changed.
     */
    fun fetch(key: String, url: String, headers: Map<String, String>, until: Long, active: () -> Boolean) =
        fetch(
            key, url, headers, until,
            // This overload is the production client (a test supplies its own [open] and so logs
            // nothing). A refused read-ahead of a YT Music song is traced by its alias, so its 403
            // can be told from the one the song's own playback open gets.
            open = { address, sent, fixed ->
                val ref = ytmRef(key)
                if (ref == null) {
                    MediaHttp.open(address, headers = sent, fixed = fixed)
                } else try {
                    MediaHttp.open(address, headers = sent, fixed = fixed).also { o ->
                        Logbook.log("yt_trace: ref=$ref stage=audio_prefetch http=${o.response.code} elapsedMs=${o.elapsedMs}")
                    }
                } catch (e: IOException) {
                    Logbook.log("yt_trace: ref=$ref stage=audio_prefetch err=${e.javaClass.simpleName}")
                    throw e
                }
            },
            active = active,
        )

    /** [open] is the safe client in production; a test supplies its own. */
    internal fun fetch(
        key: String, url: String, headers: Map<String, String>, until: Long,
        open: (url: String, headers: Map<String, String>, fixed: Map<String, String>) -> ExtensionMediaHttp.Opened,
        active: () -> Boolean,
    ) {
        if (!active()) return
        // The safe client: no local address, redirects re-checked, the extension's headers kept on
        // its own host only. The native agent is fixed (see [nativeCdnUserAgent]) so a CDN redirect
        // reaches the same agent the player's real open fixes, instead of okhttp's default.
        open(url, headers, warmupFixedHeaders(url, headers)).use { c ->
            if (c.response.code != 206) return
            val range = c.response.header("Content-Range") ?: return
            if (!range.startsWith("bytes 0-${BYTES - 1}/")) return
            val total = total(range) ?: return
            if (total <= BYTES) return
            readHead(key, url, total, until, c.response.body.byteStream(), active)
        }
    }

    /** The caller owns the stream. Recheck cancellation after the final blocking read. */
    internal fun readHead(
        key: String, url: String, total: Long, until: Long,
        input: java.io.InputStream, active: () -> Boolean,
    ) {
        val buf = ByteArray(BYTES)
        var at = 0
        while (at < BYTES) {
            if (!active()) return
            val n = input.read(buf, at, BYTES - at)
            if (n <= 0) return
            at += n
        }
        synchronized(this) {
            if (active()) put(Head(key, url, buf, total, until))
        }
    }
}

/** The key prefix of a native YT Music stream (`ytm:native:<videoId>[:<format>]`). */
private const val NATIVE_KEY = "ytm:native:"

/** The alias of the YT Music song [key] names; null for a key of another kind. */
private fun ytmRef(key: String): String? =
    if (key.startsWith(NATIVE_KEY)) Logbook.aliasFor(key.removePrefix(NATIVE_KEY).substringBefore(':')) else null

/** A single header line: short and printable, no folding or control characters. */
private const val MAX_UA_CHARS = 512

/** The package prefixes of the native clients whose media addresses googlevideo serves. */
private val NATIVE_UA_PREFIXES = listOf(
    "com.google.android.youtube/",
    "com.google.android.apps.youtube.music/",
    "com.google.android.apps.youtube.vr.oculus/",
    "com.google.ios.youtube/",
    "com.google.visionos.youtube/",
    "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/",
)

/**
 * The User-Agent a warm-up fixes when [url] is a native YouTube media address (an https
 * `…googlevideo.com/videoplayback`, as the native resolver gives) and [headers] holds a native
 * client's agent. It is the same header the player fixes on the real open, so a redirect to
 * another CDN host keeps one agent instead of falling back to okhttp's. Only the agent is
 * relayed: cookies, tokens and other extension headers stay ordinary headers, dropped by
 * `ExtensionMediaHttp` on another host. Null otherwise.
 */
internal fun nativeCdnUserAgent(url: String, headers: Map<String, String>): String? {
    if (!isNativeCdn(url)) return null
    val agent = headers.entries
        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value?.trim()
        ?: return null
    if (agent.isEmpty() || agent.length > MAX_UA_CHARS) return null
    if (agent.any { it < ' ' || it > '~' }) return null
    return agent.takeIf { value -> NATIVE_UA_PREFIXES.any { value.startsWith(it) } }
}

/** The `fixed` headers of a warm-up: its range, and the vetted native agent when [url] allows it. */
internal fun warmupFixedHeaders(url: String, headers: Map<String, String>): Map<String, String> {
    val fixed = linkedMapOf("Range" to "bytes=0-${StreamHead.BYTES - 1}")
    nativeCdnUserAgent(url, headers)?.let { fixed["User-Agent"] = it }
    return fixed
}

/** A googlevideo media address on https, without credentials or a non-default port. */
private fun isNativeCdn(url: String): Boolean = runCatching {
    val uri = URI(url)
    uri.scheme?.equals("https", ignoreCase = true) == true &&
        uri.rawUserInfo == null &&
        (uri.port == -1 || uri.port == 443) &&
        uri.rawPath == "/videoplayback" &&
        uri.host?.lowercase()?.let { it == "googlevideo.com" || it.endsWith(".googlevideo.com") } == true
}.getOrDefault(false)
