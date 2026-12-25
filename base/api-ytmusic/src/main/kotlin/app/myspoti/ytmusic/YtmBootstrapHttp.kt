/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicLong

/**
 * Configuration snapshot parsed from `ytcfg.set(...)` on `https://music.youtube.com/`,
 * replacing the persistent hidden YTM WebView.
 */
data class YtmBootstrapConfig(
    val signedIn: Boolean = false,
    val clientVersion: String? = null,
    val hl: String? = null,
    val gl: String? = null,
    val authUser: String? = null,
    val delegatedSessionId: String? = null,
    val dataSyncId: String? = null,
    val visitorData: String? = null,
    val signatureTimestamp: Long? = null,
    val fetchedAtMs: Long = 0L,
) {
    /** Session identifier bound to BotGuard GVS `poToken` for the active account/visitor. */
    val poTokenSessionIdentifier: String?
        get() = delegatedSessionId
            ?: dataSyncId?.substringBefore("||")?.trim()?.takeIf { it.isNotEmpty() }
            ?: visitorData
}

/**
 * Lightweight OkHttp bootstrapper that fetches `GET https://music.youtube.com/` with the user's
 * cookies and extracts `ytcfg` metadata without spawning a second permanent WebView renderer.
 */
class YtmBootstrapHttp(
    private val http: OkHttpClient,
    private val cookies: suspend () -> String?,
    private val userAgent: String = InnerTube.DESKTOP_USER_AGENT,
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()
    private val generation = AtomicLong(0L)

    @Volatile private var cached: YtmBootstrapConfig? = null

    val current: YtmBootstrapConfig? get() = cached

    fun invalidate() {
        generation.incrementAndGet()
        cached = null
    }

    suspend fun getOrFetch(force: Boolean = false): YtmBootstrapConfig? {
        val now = clockMs()
        if (!force) {
            val hit = cached
            if (hit != null && now - hit.fetchedAtMs in 0L until ttlMs) {
                return hit
            }
        }
        return mutex.withLock {
            val lockedNow = clockMs()
            if (!force) {
                val hit = cached
                if (hit != null && lockedNow - hit.fetchedAtMs in 0L until ttlMs) {
                    return@withLock hit
                }
            }
            val gen = generation.get()
            val cookieHeader = cookies()?.trim()?.takeIf { it.isNotEmpty() }
            val req = Request.Builder()
                .url(Ytm.HOME_URL)
                .get()
                .header("User-Agent", userAgent)
                .header("Accept", "text/html,application/xhtml+xml")
                .apply {
                    if (cookieHeader != null) header("Cookie", cookieHeader)
                }
                .build()
            val html = withContext(Dispatchers.IO) {
                try {
                    http.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        resp.body.string()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    null
                }
            }
            if (generation.get() != gen) return@withLock null
            if (html.isNullOrBlank()) return@withLock cached
            val parsed = parseYtcfgHtml(html, clockMs())
            if (generation.get() != gen) return@withLock null
            if (parsed != null) {
                cached = parsed
                parsed
            } else {
                cached
            }
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 30 * 60_000L
        private const val MAX_OBJECT_CHARS = 512 * 1024
        private val json = Json { ignoreUnknownKeys = true }
        private val YTCFG_SET_MARKER = Regex("""ytcfg\.set\s*\(""")
        private val SINGLE_PAIR_RE = Regex("""ytcfg\.set\s*\(\s*"([A-Z0-9_]+)"\s*,\s*("([^"\\]|\\.)*"|-?\d+|true|false|null)\s*\)""")
        private val TRACKED_KEYS = setOf(
            "INNERTUBE_CLIENT_VERSION",
            "VISITOR_DATA",
            "STS",
            "SESSION_INDEX",
            "DELEGATED_SESSION_ID",
            "DATASYNC_ID",
            "HL",
            "GL",
            "LOGGED_IN",
        )

        /**
         * Parses all `ytcfg.set({...})` objects (and single-key `ytcfg.set("KEY", value)` calls)
         * from a `music.youtube.com` HTML document. Returns `null` when no tracked keys are found.
         */
        fun parseYtcfgHtml(html: String, fetchedAtMs: Long = 0L): YtmBootstrapConfig? {
            if (html.isBlank()) return null
            val merged = HashMap<String, JsonElement>()
            var searchFrom = 0
            while (searchFrom < html.length) {
                val match = YTCFG_SET_MARKER.find(html, searchFrom) ?: break
                var i = match.range.last + 1
                while (i < html.length && html[i].isWhitespace()) i++
                if (i < html.length && html[i] == '{') {
                    val end = findBalancedBraceEnd(html, i, MAX_OBJECT_CHARS)
                    if (end > i) {
                        val rawJson = html.substring(i, end + 1)
                        val obj = runCatching { json.parseToJsonElement(rawJson).jsonObject }.getOrNull()
                        if (obj != null) {
                            for ((k, v) in obj) {
                                if (k in TRACKED_KEYS) merged[k] = v
                            }
                        }
                        searchFrom = end + 1
                        continue
                    }
                }
                searchFrom = match.range.last + 1
            }

            // Fallback for single-pair calls like ytcfg.set("STS", 20260).
            for (m in SINGLE_PAIR_RE.findAll(html)) {
                val key = m.groupValues[1]
                if (key !in TRACKED_KEYS || key in merged) continue
                val valueEl = runCatching { json.parseToJsonElement(m.groupValues[2]) }.getOrNull()
                if (valueEl != null) merged[key] = valueEl
            }

            if (merged.isEmpty()) return null

            fun str(key: String): String? =
                (merged[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

            val signedIn = (merged["LOGGED_IN"] as? JsonPrimitive)?.let {
                it.booleanOrNull == true || it.contentOrNull.equals("true", ignoreCase = true)
            } ?: false
            val sts = (merged["STS"] as? JsonPrimitive)?.let {
                it.longOrNull ?: it.contentOrNull?.trim()?.toLongOrNull()
            }?.takeIf { it > 0L }
            val authUser = str("SESSION_INDEX")?.let(InnerTube::sanitizeAuthUser)
            val gl = str("GL")?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 }

            return YtmBootstrapConfig(
                signedIn = signedIn,
                clientVersion = str("INNERTUBE_CLIENT_VERSION"),
                hl = str("HL"),
                gl = gl,
                authUser = authUser,
                delegatedSessionId = str("DELEGATED_SESSION_ID"),
                dataSyncId = str("DATASYNC_ID"),
                visitorData = str("VISITOR_DATA"),
                signatureTimestamp = sts,
                fetchedAtMs = fetchedAtMs,
            )
        }

        private fun findBalancedBraceEnd(text: String, start: Int, maxChars: Int): Int {
            var depth = 0
            var inString = false
            var escaped = false
            val limit = minOf(text.length, start + maxChars)
            var i = start
            while (i < limit) {
                val c = text[i]
                if (inString) {
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                } else {
                    when (c) {
                        '"' -> inString = true
                        '{' -> depth++
                        '}' -> {
                            depth--
                            if (depth == 0) return i
                        }
                    }
                }
                i++
            }
            return -1
        }
    }
}
