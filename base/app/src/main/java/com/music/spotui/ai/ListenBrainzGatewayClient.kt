package com.music.spotui.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/**
 * HTTP request descriptor for [ListenBrainzHttpTransport].
 * Never logged in production to protect query metadata and session tokens.
 */
data class GatewayHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
)

data class GatewayHttpResponse(
    val statusCode: Int,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
) {
    fun headerIgnoreCase(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

interface ListenBrainzHttpTransport {
    suspend fun execute(request: GatewayHttpRequest): GatewayHttpResponse
}

data class RecordingPopularity(
    val recordingMbid: String,
    val totalUserCount: Int?,
    val totalListenCount: Int?,
)

data class RecordingLookupMatch(
    val recordingMbid: String,
    val recordingName: String = "",
    val artistCreditName: String = "",
    val releaseMbid: String = "",
    val releaseName: String = "",
)

/**
 * Optional read-only HTTPS client for the Orpheus DJ ListenBrainz metadata gateway (`server/dj/app.py`).
 *
 * Security & resilience invariants (`RELEASE.md`, `DJ.md`):
 * - Strictly DISABLED by default when [baseUrl] is empty/unconfigured.
 * - HTTPS only (verifies TLS certificates & hostnames via default platform trust store, disables redirects).
 * - ZERO secrets persisted to disk, SharedPreferences, backup, or logs.
 * - In-memory hourly `/v1/session` enrollment deduplicated concurrently via [sessionMutex].
 * - At most 1 retry on HTTP 401; respects `429 Retry-After` backoff window.
 * - Silent fallback on timeout / 5xx / 401 / 429 / 503 / malformed JSON / unconfigured; never blocks first playback.
 */
class ListenBrainzGatewayClient(
    baseUrl: String = "",
    private val transport: ListenBrainzHttpTransport = OkHttpListenBrainzTransport(defaultHttpClient()),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val normalizedBaseUrl: String? = validateHttpsBaseUrl(baseUrl)
    val isEnabled: Boolean get() = normalizedBaseUrl != null

    private val sessionMutex = Mutex()
    private val stateLock = Any()

    @Volatile
    private var sessionToken: String? = null

    @Volatile
    private var sessionExpiresAtMs: Long = 0L

    @Volatile
    private var blockedUntilMs: Long = 0L

    @Volatile
    private var lookupDisabledUntilMs: Long = 0L

    internal sealed interface LookupOutcome {
        data class Hit(val match: RecordingLookupMatch) : LookupOutcome
        data object NotFound : LookupOutcome
        data object TransientError : LookupOutcome
    }

    suspend fun fetchPopularity(recordingMbids: List<String>): Map<String, RecordingPopularity> =
        fetchPopularityOrNull(recordingMbids).orEmpty()

    internal suspend fun fetchPopularityOrNull(recordingMbids: List<String>): Map<String, RecordingPopularity>? {
        val base = normalizedBaseUrl ?: return null
        if (isRateLimited()) return null

        val validIds = recordingMbids
            .map { it.trim().lowercase(Locale.ROOT) }
            .filter { UUID_RE.matches(it) }
            .distinct()
            .take(MAX_POPULARITY_BATCH)
        if (validIds.isEmpty()) return emptyMap()

        val payload = buildJsonObject {
            put(
                "recording_mbids",
                buildJsonArray { validIds.forEach { add(JsonPrimitive(it)) } },
            )
        }.toString()

        val response = executeAuthenticatedPost("$base/v1/popularity", payload) ?: return null
        if (response.statusCode != 200) return null
        return parsePopularityResponseOrNull(response.body)
    }

    suspend fun lookupRecording(
        artistName: String,
        recordingName: String,
        releaseName: String? = null,
    ): RecordingLookupMatch? =
        (lookupRecordingOutcome(artistName, recordingName, releaseName) as? LookupOutcome.Hit)?.match

    internal suspend fun lookupRecordingOutcome(
        artistName: String,
        recordingName: String,
        releaseName: String? = null,
    ): LookupOutcome {
        val base = normalizedBaseUrl ?: return LookupOutcome.TransientError
        if (isRateLimited() || clock() < lookupDisabledUntilMs) return LookupOutcome.TransientError

        val cleanArtist = artistName.trim().take(MAX_FIELD_LENGTH)
        val cleanRecording = recordingName.trim().take(MAX_FIELD_LENGTH)
        val cleanRelease = releaseName?.trim()?.takeIf { it.isNotEmpty() }?.take(MAX_FIELD_LENGTH)
        if (cleanArtist.isEmpty() || cleanRecording.isEmpty()) return LookupOutcome.NotFound
        val totalLen = cleanArtist.length + cleanRecording.length + (cleanRelease?.length ?: 0)
        if (totalLen > MAX_LOOKUP_TOTAL_LENGTH) return LookupOutcome.NotFound

        val payload = buildJsonObject {
            put("artist_name", cleanArtist)
            put("recording_name", cleanRecording)
            if (cleanRelease != null) put("release_name", cleanRelease)
        }.toString()

        val response = executeAuthenticatedPost("$base/v1/lookup", payload) ?: return LookupOutcome.TransientError
        if (response.statusCode == 503) {
            synchronized(stateLock) {
                lookupDisabledUntilMs = max(lookupDisabledUntilMs, clock() + LOOKUP_UNCONFIGURED_COOLDOWN_MS)
            }
            return LookupOutcome.TransientError
        }
        if (response.statusCode == 404) return LookupOutcome.NotFound
        if (response.statusCode != 200) return LookupOutcome.TransientError
        val root = runCatching { json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
            ?: return LookupOutcome.TransientError
        val match = parseLookupObject(root)
        return if (match != null) LookupOutcome.Hit(match) else LookupOutcome.NotFound
    }

    override fun toString(): String =
        "ListenBrainzGatewayClient(enabled=$isEnabled)"

    private fun isRateLimited(): Boolean = clock() < blockedUntilMs

    private suspend fun executeAuthenticatedPost(url: String, jsonBody: String): GatewayHttpResponse? {
        if (jsonBody.toByteArray(Charsets.UTF_8).size > MAX_REQUEST_BODY_BYTES) return null

        var rejectedToken: String? = null
        for (attempt in 0..1) {
            if (isRateLimited()) return null
            val token = ensureSessionToken(rejectedToken = rejectedToken) ?: return null
            val req = GatewayHttpRequest(
                method = "POST",
                url = url,
                headers = mapOf(
                    "Authorization" to "Bearer $token",
                    "Content-Type" to "application/json",
                    "Accept" to "application/json",
                ),
                body = jsonBody,
            )
            val res = runCatching { transport.execute(req) }.getOrNull() ?: return null
            when (res.statusCode) {
                401 -> {
                    invalidateToken(token)
                    rejectedToken = token
                    if (attempt == 0) continue else return null
                }
                429 -> {
                    applyRetryAfter(res)
                    return null
                }
                else -> return res
            }
        }
        return null
    }

    private suspend fun ensureSessionToken(rejectedToken: String? = null): String? {
        val now = clock()
        val fastCurrent = sessionToken
        if (fastCurrent != null && fastCurrent != rejectedToken && now < sessionExpiresAtMs - SESSION_REFRESH_MARGIN_MS) {
            return fastCurrent
        }
        val base = normalizedBaseUrl ?: return null

        return sessionMutex.withLock {
            val checkNow = clock()
            val current = sessionToken
            if (current != null && current != rejectedToken && checkNow < sessionExpiresAtMs - SESSION_REFRESH_MARGIN_MS) {
                return@withLock current
            }
            if (isRateLimited()) return@withLock null

            val req = GatewayHttpRequest(
                method = "POST",
                url = "$base/v1/session",
                headers = mapOf("Accept" to "application/json"),
                body = "",
            )
            val res = runCatching { transport.execute(req) }.getOrNull() ?: return@withLock null
            if (res.statusCode == 429) {
                applyRetryAfter(res)
                return@withLock null
            }
            if (res.statusCode != 200) return@withLock null

            val root = runCatching { json.parseToJsonElement(res.body) as? JsonObject }.getOrNull()
                ?: return@withLock null
            val token = (root["access_token"] as? JsonPrimitive)?.contentOrNull?.trim()
                ?.takeIf { TOKEN_RE.matches(it) }
                ?: return@withLock null
            val expiresInSec = ((root["expires_in"] as? JsonPrimitive)?.intOrNull ?: DEFAULT_SESSION_TTL_SEC)
                .coerceIn(60, 86_400)

            sessionToken = token
            sessionExpiresAtMs = clock() + expiresInSec * 1_000L
            token
        }
    }

    private fun invalidateToken(expectedToken: String) {
        synchronized(stateLock) {
            if (sessionToken == expectedToken) {
                sessionToken = null
                sessionExpiresAtMs = 0L
            }
        }
    }

    private fun applyRetryAfter(response: GatewayHttpResponse) {
        val raw = response.headerIgnoreCase("Retry-After")?.trim()
        val seconds = raw?.toDoubleOrNull()?.toLong()?.coerceIn(1L, MAX_RETRY_AFTER_SEC)
            ?: DEFAULT_RETRY_AFTER_SEC
        val until = clock() + seconds * 1_000L
        synchronized(stateLock) {
            blockedUntilMs = max(blockedUntilMs, until)
        }
    }

    private fun parsePopularityResponseOrNull(body: String): Map<String, RecordingPopularity>? {
        val root = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        val items = root["items"] as? JsonArray ?: return null
        val out = LinkedHashMap<String, RecordingPopularity>(items.size)
        for (el in items) {
            val obj = el as? JsonObject ?: continue
            val mbid = (obj["recording_mbid"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
                ?.takeIf { UUID_RE.matches(it) } ?: continue
            val users = (obj["total_user_count"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            val listens = (obj["total_listen_count"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
            out[mbid] = RecordingPopularity(
                recordingMbid = mbid,
                totalUserCount = users,
                totalListenCount = listens,
            )
        }
        return out
    }

    private fun parseLookupObject(root: JsonObject): RecordingLookupMatch? {
        val mbid = (root["recording_mbid"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { UUID_RE.matches(it) } ?: return null
        return RecordingLookupMatch(
            recordingMbid = mbid,
            recordingName = (root["recording_name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            artistCreditName = (root["artist_credit_name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            releaseMbid = (root["release_mbid"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
            releaseName = (root["release_name"] as? JsonPrimitive)?.contentOrNull.orEmpty(),
        )
    }

    companion object {
        private const val MAX_REQUEST_BODY_BYTES = 16_384
        private const val MAX_RESPONSE_BODY_BYTES = 262_144
        private const val MAX_POPULARITY_BATCH = 50
        private const val MAX_FIELD_LENGTH = 200
        private const val MAX_LOOKUP_TOTAL_LENGTH = 450
        private const val DEFAULT_SESSION_TTL_SEC = 3600
        private const val SESSION_REFRESH_MARGIN_MS = 60_000L
        private const val DEFAULT_RETRY_AFTER_SEC = 60L
        private const val MAX_RETRY_AFTER_SEC = 3600L
        private const val LOOKUP_UNCONFIGURED_COOLDOWN_MS = 15L * 60_000L

        private val UUID_RE = Regex("^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$", RegexOption.IGNORE_CASE)
        private val TOKEN_RE = Regex("^[A-Za-z0-9_-]{32,100}$")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun disabled(): ListenBrainzGatewayClient = ListenBrainzGatewayClient(baseUrl = "")

        /**
         * Default OkHttp client: HTTPS certificate + hostname verification enabled,
         * redirects strictly disabled, and short timeouts so enrichment never stalls playback.
         */
        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(PublicOnlyDns)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(4, TimeUnit.SECONDS)
            .build()

        internal fun validateHttpsBaseUrl(raw: String): String? {
            val trimmed = raw.trim().trimEnd('/')
            if (trimmed.isEmpty()) return null
            if (!trimmed.startsWith("https://", ignoreCase = true)) return null
            val parsed = trimmed.toHttpUrlOrNull() ?: return null
            if (!parsed.isHttps) return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
            if (parsed.query != null || parsed.fragment != null) return null
            if (parsed.host.isBlank()) return null
            if (isUnsafeHostName(parsed.host)) return null
            return trimmed
        }

        /** True for IP literals (any notation), local names and malformed labels. */
        private fun isUnsafeHostName(rawHost: String): Boolean {
            val normalized = rawHost.trim().trimEnd('.').lowercase(Locale.ROOT)
            if (normalized.isEmpty() || normalized.length > 253) return true
            if (normalized.startsWith("[") || normalized.contains(':') || normalized.contains('%')) return true
            val labels = normalized.split('.')
            if (labels.size < 2) return true
            if (labels.any { it.isEmpty() || it.length > 63 || !DNS_LABEL_RE.matches(it) }) return true
            val tld = labels.last()
            if (tld.all { it.isDigit() } || NO_PUBLIC_DNS_TLDS.contains(tld)) return true
            if (!tld.all { it in 'a'..'z' } && !PUNYCODE_TLD_RE.matches(tld)) return true
            if (labels.any { it.startsWith("xn--") && !PUNYCODE_TLD_RE.matches(it) }) return true
            return false
        }

        internal fun validateResolvedAddresses(addresses: List<InetAddress>): List<InetAddress> {
            if (addresses.isEmpty()) return emptyList()
            return addresses.filter { isPublicAddress(it) }
        }

        private fun isPublicAddress(address: InetAddress): Boolean {
            val bytes = address.address
            if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
                address.isSiteLocalAddress || address.isMulticastAddress
            ) {
                return false
            }
            return if (address is Inet4Address && bytes.size == 4) {
                isPublicIpv4(bytes)
            } else if (address is Inet6Address && bytes.size == 16) {
                isPublicIpv6(bytes)
            } else {
                false
            }
        }

        private fun isPublicIpv4(b: ByteArray): Boolean {
            val a0 = b[0].toInt() and 0xFF
            val a1 = b[1].toInt() and 0xFF
            val a2 = b[2].toInt() and 0xFF
            return when (a0) {
                0 -> false // unspecified / "this" network
                10 -> false // private
                100 -> a1 !in 64..127 // CGNAT 100.64.0.0/10
                127 -> false // loopback
                169 -> a1 != 254 // link-local 169.254.0.0/16
                172 -> a1 !in 16..31 // private 172.16.0.0/12
                192 -> when {
                    a1 == 0 && a2 == 0 -> false // IETF protocol assignments
                    a1 == 0 && a2 == 2 -> false // TEST-NET-1 192.0.2.0/24
                    a1 == 168 -> false // private 192.168.0.0/16
                    a1 == 88 && a2 == 99 -> false // 6to4 relay anycast 192.88.99.0/24
                    else -> true
                }
                198 -> when {
                    a1 == 18 || a1 == 19 -> false // benchmarking 198.18.0.0/15
                    a1 == 51 && a2 == 100 -> false // TEST-NET-2 198.51.100.0/24
                    else -> true
                }
                203 -> !(a1 == 0 && a2 == 113) // TEST-NET-3 203.0.113.0/24
                in 224..255 -> false // multicast, reserved, broadcast
                else -> true
            }
        }

        private fun isPublicIpv6(b: ByteArray): Boolean {
            fun u(i: Int): Int = b[i].toInt() and 0xFF
            // Only globally routable unicast (2000::/3) is acceptable.
            if (u(0) and 0xE0 != 0x20) return false
            // 2001:db8::/32 documentation
            if (u(0) == 0x20 && u(1) == 0x01 && u(2) == 0x0D && u(3) == 0xB8) return false
            // Exclude the special-purpose 2001::/23 block.
            if (u(0) == 0x20 && u(1) == 0x01 && u(2) < 2) return false
            // 2002::/16 6to4 embeds arbitrary IPv4 (possibly private)
            if (u(0) == 0x20 && u(1) == 0x02) return false
            // 3fff::/20 documentation
            if (u(0) == 0x3F && u(1) == 0xFF && u(2) and 0xF0 == 0x00) return false
            return true
        }

        /**
         * DNS resolver for the default OkHttp client: resolves via [Dns.SYSTEM] and only
         * returns globally routable addresses. No connection if the list is empty.
         */
        internal object PublicOnlyDns : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (isUnsafeHostName(hostname)) throw UnknownHostException("Rejected host")
                val all = Dns.SYSTEM.lookup(hostname)
                val safe = validateResolvedAddresses(all)
                if (safe.isEmpty()) throw UnknownHostException("Non-public or empty DNS answer")
                return safe
            }
        }

        private val DNS_LABEL_RE = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
        private val PUNYCODE_TLD_RE = Regex("^xn--[a-z0-9-]{1,59}$")
        private val NO_PUBLIC_DNS_TLDS = setOf(
            "localhost", "local", "localdomain", "internal", "intranet", "lan", "home", "corp",
            "test", "invalid", "example", "arpa",
        )

        internal class OkHttpListenBrainzTransport(
            private val http: OkHttpClient,
        ) : ListenBrainzHttpTransport {
            private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
            private val emptyMediaType = "text/plain; charset=utf-8".toMediaType()

            override suspend fun execute(request: GatewayHttpRequest): GatewayHttpResponse =
                withContext(Dispatchers.IO) {
                    val bodyBytes = request.body.toByteArray(Charsets.UTF_8)
                    val reqBody = if (bodyBytes.isEmpty()) {
                        ByteArray(0).toRequestBody(null)
                    } else {
                        bodyBytes.toRequestBody(
                            if (request.headers["Content-Type"]?.contains("json", ignoreCase = true) == true) {
                                jsonMediaType
                            } else {
                                emptyMediaType
                            },
                        )
                    }
                    val okReq = Request.Builder()
                        .url(request.url)
                        .method(request.method, if (request.method == "GET") null else reqBody)
                        .apply {
                            for ((k, v) in request.headers) {
                                header(k, v)
                            }
                        }
                        .build()

                    suspendCancellableCoroutine { cont ->
                        val call = http.newCall(okReq)
                        cont.invokeOnCancellation { call.cancel() }
                        call.enqueue(
                            object : Callback {
                                override fun onFailure(call: Call, e: IOException) {
                                    if (cont.isActive) cont.resumeWithException(e)
                                }

                                override fun onResponse(call: Call, response: Response) {
                                    response.use { res ->
                                        val source = res.body.source()
                                        val bytes = runCatching {
                                            source.request((MAX_RESPONSE_BODY_BYTES + 1).toLong())
                                            val buf = source.buffer
                                            if (buf.size > MAX_RESPONSE_BODY_BYTES) return@runCatching null
                                            buf.readByteArray()
                                        }.getOrNull()
                                        val text = bytes?.toString(Charsets.UTF_8).orEmpty()
                                        val hdrs = LinkedHashMap<String, String>()
                                        for (i in 0 until res.headers.size) {
                                            hdrs[res.headers.name(i)] = res.headers.value(i)
                                        }
                                        if (cont.isActive) {
                                            cont.resume(GatewayHttpResponse(res.code, text, hdrs))
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
        }
    }
}
