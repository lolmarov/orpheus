/* SPDX-License-Identifier: GPL-3.0-only
 *
 * The request shape (the WEB_REMIX client, the X-Origin and auth headers) follows InnerTune
 * (https://github.com/z-huang/InnerTune, GPL-3.0, innertube/.../InnerTube.kt). No API key is sent.
 */
package app.myspoti.ytmusic

import app.myspoti.api.account.SignedOut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Official YouTube Music search tab filter `params` tokens (`music.youtube.com/youtubei/v1/search`).
 */
enum class YtmSearchFilter(val params: String?) {
    ALL(null),
    SONGS("EgWKAQIIAWoKEAkQChAFEAMQBA%3D%3D"),
    VIDEOS("EgWKAQIQAWoKEAkQChAFEAMQBA%3D%3D"),
    ALBUMS("EgWKAQIYAWoKEAkQChAFEAMQBA%3D%3D"),
    PLAYLISTS("EgWKAQIoAWoKEAkQChAFEAMQBA%3D%3D"),
    ARTISTS("EgWKAQIgAWoKEAkQChAFEAMQBA%3D%3D"),
}

enum class InnerTubeClient(
    val clientName: String,
    val clientIdHeader: String,
) {
    WEB_REMIX("WEB_REMIX", "67"),
    ANDROID_MUSIC("ANDROID_MUSIC", "21"),
}

/**
 * The web app's own API (`music.youtube.com/youtubei/v1/…`) on the user's session: the cookies of
 * their sign-in ([cookies], read from the host's browser when asked) and the auth header made from
 * them. Only reads (browse, search, the watch-next list): nothing that gets a stream, nothing that
 * changes the account. [clientVersion] is the web app's own, read from the page when it is up.
 */
class InnerTube(
    private val http: OkHttpClient,
    private val cookies: suspend () -> String?,
    private val clientVersion: () -> String = { DEFAULT_CLIENT_VERSION },
    private val language: () -> String = { "en" },
    private val country: () -> String = { "US" },
    private val userAgent: String = DESKTOP_USER_AGENT,
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000 },
    private val authUser: () -> String = { "0" },
    private val pageId: () -> String? = { null },
    private val visitorData: () -> String? = { null },
    private val signatureTimestamp: () -> Long? = { null },
    private val youtubeCookies: suspend () -> String? = cookies,
) {
    private fun context(
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        originalUrl: String? = null,
    ) = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", client.clientName)
                when (client) {
                    InnerTubeClient.WEB_REMIX -> {
                        put("clientVersion", clientVersion())
                        visitorData()?.trim()?.takeIf { it.isNotEmpty() }?.let { put("visitorData", it) }
                    }
                    InnerTubeClient.ANDROID_MUSIC -> {
                        put("clientVersion", ANDROID_MUSIC_CLIENT_VERSION)
                        put("androidSdkVersion", ANDROID_SDK_VERSION)
                        put("osName", "Android")
                        put("osVersion", "14")
                    }
                }
                put("hl", language().trim().ifBlank { "en" })
                put("gl", sanitizeCountry(country()))
                if (!originalUrl.isNullOrBlank()) put("originalUrl", originalUrl)
            }
        }
    }

    suspend fun browse(browseId: String, params: String? = null): JsonObject = post("browse", body {
        put("browseId", browseId)
        if (!params.isNullOrBlank()) put("params", params)
    })

    /** True when the current WebView session carries valid signed-in cookies for YouTube Music. */
    suspend fun hasAuthCookies(): Boolean {
        val cookie = cookies()?.takeIf { it.isNotBlank() } ?: return false
        return Ytm.sapisid(cookie) != null
    }

    /** The next page of a list, by the token its previous page gave. */
    suspend fun browseMore(token: String): JsonObject = post("browse", body { put("continuation", token) }, mapOf("ctoken" to token, "continuation" to token, "type" to "next"))

    suspend fun search(
        query: String,
        params: String? = null,
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        sendAuth: Boolean = true,
    ): JsonObject = post(
        "search",
        body(client) {
            put("query", query)
            if (!params.isNullOrBlank()) put("params", params)
        },
        requireAuth = false,
        client = client,
        sendAuth = sendAuth,
    )

    suspend fun search(
        query: String,
        filter: YtmSearchFilter,
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        sendAuth: Boolean = true,
    ): JsonObject = search(query, filter.params, client, sendAuth)

    /** Live autocomplete suggestions for [query] via YouTube Music's `music/get_search_suggestions`. */
    suspend fun searchSuggestions(query: String): JsonObject =
        post("music/get_search_suggestions", body { put("input", query) }, requireAuth = false)

    /** Likes a track or video in the signed-in user's YouTube Music library (`SAPISIDHASH` auth). */
    suspend fun like(videoId: String): JsonObject = post(
        "like/like",
        body { putJsonObject("target") { put("videoId", videoId) } },
    )

    /** Removes a like from a track or video in the signed-in user's YouTube Music library. */
    suspend fun removeLike(videoId: String): JsonObject = post(
        "like/removelike",
        body { putJsonObject("target") { put("videoId", videoId) } },
    )

    /** Creates a YouTube Music playlist and returns its new `playlistId`. */
    suspend fun createPlaylist(
        title: String,
        privacyStatus: String = "PRIVATE",
        videoIds: List<String> = emptyList(),
    ): String {
        val answer = post(
            "playlist/create",
            body {
                put("title", title)
                put("privacyStatus", privacyStatus)
                if (videoIds.isNotEmpty()) {
                    putJsonArray("videoIds") { videoIds.forEach { add(JsonPrimitive(it)) } }
                }
            },
        )
        return answer["playlistId"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw IOException("YouTube Music createPlaylist: missing playlistId")
    }

    /** Adds [videoId] to an existing YouTube Music playlist ([playlistId] with or without `VL` prefix). */
    suspend fun addToPlaylist(playlistId: String, videoId: String): JsonObject =
        addTracksToPlaylist(playlistId, listOf(videoId))

    /** Adds [videoIds] in batch to an existing YouTube Music playlist ([playlistId] with or without `VL` prefix). */
    suspend fun addTracksToPlaylist(playlistId: String, videoIds: List<String>): JsonObject = post(
        "browse/edit_playlist",
        body {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                videoIds.forEach { vid ->
                    addJsonObject {
                        put("action", "ACTION_ADD_VIDEO")
                        put("addedVideoId", vid)
                    }
                }
            }
        },
    )

    /** Removes [videoId] (identified by [setVideoId]) from a YouTube Music playlist. */
    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String): JsonObject = post(
        "browse/edit_playlist",
        body {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_REMOVE_VIDEO")
                    put("removedVideoId", videoId)
                    put("setVideoId", setVideoId)
                }
            }
        },
    )

    /** The watch-next list of a song: its own row first (title, artists, album, length). */
    suspend fun next(videoId: String): JsonObject =
        post(
            "next",
            body {
                put("videoId", videoId)
                put("isAudioOnly", true)
                put("enablePersistentPlaylistPanel", true)
            },
            requireAuth = false,
        )

    /** YouTube Music playback tracking URLs (`videostatsPlaybackUrl` and `videostatsWatchtimeUrl`). */
    data class PlaybackTracking(val playbackUrl: String, val watchtimeUrl: String)

    enum class TrackingPingStatus {
        ACKED,
        AUTH_REJECTED,
        RATE_LIMITED,
        CLIENT_REJECTED,
        SERVER_UNKNOWN,
        NETWORK_UNKNOWN,
        INVALID_URL,
    }

    /** Structured result for `stats/playback` and `stats/watchtime` pings so callers never drop HTTP status. */
    data class TrackingPingResult(
        val status: TrackingPingStatus,
        val httpCode: Int = 0,
        val detail: String = "",
    ) {
        val isAcked: Boolean get() = status == TrackingPingStatus.ACKED
        val isAmbiguous: Boolean
            get() = status == TrackingPingStatus.SERVER_UNKNOWN || status == TrackingPingStatus.NETWORK_UNKNOWN
    }

    /** Concrete classification of a `player` answer for a history tracking session. */
    enum class PlayerTrackingStatus {
        OK,
        INVALID_VIDEO_ID,
        EMPTY_CPN,
        PLAYABILITY_ERROR,
        NO_TRACKING,
        MISSING_PLAYBACK_URL,
        UNSAFE_URL,
        MISSING_WATCHTIME,
    }

    /**
     * Why a `player` answer can or cannot start a tracking session. [playbackUrl] survives a
     * missing watchtime URL (partial answer), so one real playback ping stays possible; nothing
     * is ever synthesized and every URL passed the strict https-youtube check.
     */
    data class PlaybackTrackingResolution(
        val status: PlayerTrackingStatus,
        val playbackUrl: String? = null,
        val watchtimeUrl: String? = null,
        val playability: String = "",
        val httpCode: Int = 0,
        val playabilityReason: String = "",
    ) {
        /** Only a full, safe pair; legacy callers use this. */
        val tracking: PlaybackTracking?
            get() = if (status == PlayerTrackingStatus.OK && playbackUrl != null && watchtimeUrl != null) {
                PlaybackTracking(playbackUrl, watchtimeUrl)
            } else {
                null
            }

        val isPartial: Boolean
            get() = status == PlayerTrackingStatus.MISSING_WATCHTIME && !playbackUrl.isNullOrBlank()
    }

    /**
     * Fetches and classifies the official `player` answer for an authenticated playback session.
     * Never used to fetch streams or fabricate plays; caller must respect pause/history settings.
     */
    private val trackingCache = java.util.concurrent.ConcurrentHashMap<String, CachedTracking>()

    private data class CachedTracking(val tracking: PlaybackTracking, val savedAtMs: Long)

    fun clearTrackingCache() {
        trackingCache.clear()
    }

    private fun cacheTracking(videoId: String, authUser: String, root: JsonObject) {
        val parsed = parsePlaybackTracking(root) ?: return
        val key = "$videoId|${sanitizeAuthUser(authUser)}"
        if (trackingCache.size >= TRACKING_CACHE_MAX) {
            val cutoff = nowSeconds() - TRACKING_CACHE_TTL_SEC
            trackingCache.entries.removeIf { it.value.savedAtMs < cutoff }
            if (trackingCache.size >= TRACKING_CACHE_MAX) trackingCache.clear()
        }
        trackingCache[key] = CachedTracking(parsed, nowSeconds())
    }

    private fun cachedTrackingFor(videoId: String, authUser: String): PlaybackTracking? {
        val key = "$videoId|${sanitizeAuthUser(authUser)}"
        val entry = trackingCache[key] ?: return null
        val age = nowSeconds() - entry.savedAtMs
        return if (age in 0L until TRACKING_CACHE_TTL_SEC) entry.tracking else {
            trackingCache.remove(key, entry)
            null
        }
    }

    suspend fun resolvePlaybackTracking(
        videoId: String,
        cpn: String,
        authUser: String = sanitizeAuthUser(this.authUser()),
        poToken: String? = null,
    ): PlaybackTrackingResolution {
        if (!Ytm.isVideoId(videoId)) return PlaybackTrackingResolution(PlayerTrackingStatus.INVALID_VIDEO_ID)
        if (cpn.isBlank()) return PlaybackTrackingResolution(PlayerTrackingStatus.EMPTY_CPN)
        val sanitizedUser = sanitizeAuthUser(authUser)
        cachedTrackingFor(videoId, sanitizedUser)?.let { hit ->
            return PlaybackTrackingResolution(
                status = PlayerTrackingStatus.OK,
                playbackUrl = hit.playbackUrl,
                watchtimeUrl = hit.watchtimeUrl,
                httpCode = 200,
            )
        }
        val cleanPo = poToken?.trim()?.takeIf { it.isNotEmpty() }
        val (httpCode, answer) = postWithStatus(
            "player",
            body(originalUrl = WATCH_URL + videoId) {
                put("videoId", videoId)
                put("cpn", cpn)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("html5Preference", "HTML5_PREF_WANTS")
                        signatureTimestamp()?.takeIf { it > 0L }?.let { put("signatureTimestamp", it) }
                    }
                }
                if (cleanPo != null) {
                    putJsonObject("serviceIntegrityDimensions") {
                        put("poToken", cleanPo)
                    }
                }
            },
            requireAuth = true,
            authUserOverride = sanitizedUser,
        )
        val primary = classifyPlayerResponse(answer).copy(httpCode = httpCode)
        if (primary.status == PlayerTrackingStatus.OK) {
            primary.tracking?.let { tr ->
                trackingCache["$videoId|$sanitizedUser"] = CachedTracking(tr, nowSeconds())
            }
            return primary
        }
        if (primary.status == PlayerTrackingStatus.PLAYABILITY_ERROR) {
            val tvAnswer = requestTvPlayerRaw(videoId = videoId, cpn = cpn, sts = signatureTimestamp(), authUserOverride = sanitizedUser)
            if (tvAnswer != null) {
                val tvRes = classifyPlayerResponse(tvAnswer).copy(httpCode = 200)
                if (tvRes.status == PlayerTrackingStatus.OK || tvRes.isPartial) {
                    tvRes.tracking?.let { tr ->
                        trackingCache["$videoId|$sanitizedUser"] = CachedTracking(tr, nowSeconds())
                    }
                    return tvRes
                }
            }
        }
        return primary
    }

    /**
     * Fetches official `playbackTracking` endpoints for an authenticated playback session.
     * Never used to fetch streams or fabricate plays; caller must respect pause/history settings.
     */
    suspend fun playbackTracking(
        videoId: String,
        cpn: String,
        authUser: String = sanitizeAuthUser(this.authUser()),
    ): PlaybackTracking? = resolvePlaybackTracking(videoId, cpn, authUser).tracking

    private suspend fun requestTvPlayerRaw(
        videoId: String,
        cpn: String,
        sts: Long?,
        authUserOverride: String,
    ): JsonObject? {
        val cookie = (youtubeCookies()?.takeIf { Ytm.sapisid(it) != null }
            ?: cookies()?.takeIf { Ytm.sapisid(it) != null }) ?: return null
        val authHeader = Ytm.authorizationHeader(cookie, nowSeconds(), YOUTUBE_ORIGIN) ?: return null
        val effectiveSts = sts?.takeIf { it > 0L }
        val gl = sanitizeCountry(country())
        val vData = visitorData()?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedPageId = pageId()?.trim()?.takeIf { it.isNotEmpty() }
        val payload = buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", "TVHTML5")
                    put("clientVersion", TVHTML5_CLIENT_VERSION)
                    put("hl", "en")
                    put("gl", gl)
                    if (vData != null) put("visitorData", vData)
                }
            }
            put("videoId", videoId)
            put("cpn", cpn)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("html5Preference", "HTML5_PREF_WANTS")
                    if (effectiveSts != null) put("signatureTimestamp", effectiveSts)
                }
            }
        }
        val req = Request.Builder()
            .url("$YOUTUBE_ORIGIN/youtubei/v1/player?prettyPrint=false")
            .post(payload.toString().toRequestBody(JSON))
            .header("User-Agent", TVHTML5_USER_AGENT)
            .header("Origin", YOUTUBE_ORIGIN)
            .header("X-Origin", YOUTUBE_ORIGIN)
            .header("Referer", "$YOUTUBE_ORIGIN/tv")
            .header("X-YouTube-Client-Name", "7")
            .header("X-YouTube-Client-Version", TVHTML5_CLIENT_VERSION)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-Goog-AuthUser", sanitizeAuthUser(authUserOverride))
            .header("Cookie", cookie)
            .header("Authorization", authHeader)
            .apply {
                if (resolvedPageId != null) header("X-Goog-PageId", resolvedPageId)
                if (vData != null) header("X-Goog-Visitor-Id", vData)
            }
            .build()
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) return@use null
                    runCatching { json.parseToJsonElement(r.body.string()).jsonObject }.getOrNull()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                null
            }
        }
    }

    /**
     * Fetches an authenticated `/youtubei/v1/player` payload directly via OkHttp using the user's
     * signed-in cookies and `SAPISIDHASH` (no WebView ready wait required).
     *
     * When [requireDirectUrl] is true, tries `TVHTML5` first and only accepts direct non-cipher
     * `url` streams (a `WEB_REMIX` cipher-only answer never qualifies). Otherwise asks the
     * authenticated `WEB_REMIX` first — [poToken] is attached only when given — and only falls back
     * to `TVHTML5` when the signed-in `WEB_REMIX` answer carries no supported format. On a
     * `WEB_REMIX` bot check (read from `playabilityStatus.reason`, whatever the tracking block)
     * the `WEB_REMIX` answer is handed to the caller at once, without asking `TVHTML5` again.
     * If both clients fail, the `WEB_REMIX` answer wins when present, so its reason is kept.
     */
    suspend fun fetchAuthenticatedPlayer(
        videoId: String,
        cpn: String,
        sts: Long? = null,
        poToken: String? = null,
        requireDirectUrl: Boolean = false,
        requireVideo: Boolean = false,
    ): JsonObject? {
        if (!Ytm.isVideoId(videoId) || cpn.isBlank()) return null
        val effectiveSts = sts?.takeIf { it > 0L } ?: signatureTimestamp()?.takeIf { it > 0L }
        val cleanPo = poToken?.trim()?.takeIf { it.isNotEmpty() }
        val gl = sanitizeCountry(country())
        val vData = visitorData()?.trim()?.takeIf { it.isNotEmpty() }
        val resolvedAuthUser = sanitizeAuthUser(authUser())
        val resolvedPageId = pageId()?.trim()?.takeIf { it.isNotEmpty() }

        suspend fun request(
            clientName: String,
            clientVersion: String,
            clientId: String,
            origin: String,
            referer: String,
            ua: String,
            cookieProvider: suspend () -> String?,
            attachPoToken: Boolean,
        ): JsonObject? {
            val cookie = cookieProvider()?.takeIf { Ytm.sapisid(it) != null } ?: return null
            val authHeader = Ytm.authorizationHeader(cookie, nowSeconds(), origin) ?: return null
            val payload = buildJsonObject {
                putJsonObject("context") {
                    putJsonObject("client") {
                        put("clientName", clientName)
                        put("clientVersion", clientVersion)
                        // Force "en" so playabilityStatus.reason diagnostics remain deterministic.
                        put("hl", "en")
                        put("gl", gl)
                        if (vData != null) put("visitorData", vData)
                    }
                }
                put("videoId", videoId)
                put("cpn", cpn)
                put("contentCheckOk", true)
                put("racyCheckOk", true)
                putJsonObject("playbackContext") {
                    putJsonObject("contentPlaybackContext") {
                        put("html5Preference", "HTML5_PREF_WANTS")
                        if (effectiveSts != null) put("signatureTimestamp", effectiveSts)
                    }
                }
                if (attachPoToken && cleanPo != null) {
                    putJsonObject("serviceIntegrityDimensions") {
                        put("poToken", cleanPo)
                    }
                }
            }
            val req = Request.Builder()
                .url("$origin/youtubei/v1/player?prettyPrint=false")
                .post(payload.toString().toRequestBody(JSON))
                .header("User-Agent", ua)
                .header("Origin", origin)
                .header("X-Origin", origin)
                .header("Referer", referer)
                .header("X-YouTube-Client-Name", clientId)
                .header("X-YouTube-Client-Version", clientVersion)
                .header("X-Goog-Api-Format-Version", "2")
                .header("X-Goog-AuthUser", resolvedAuthUser)
                .header("Cookie", cookie)
                .header("Authorization", authHeader)
                .apply {
                    if (resolvedPageId != null) header("X-Goog-PageId", resolvedPageId)
                    if (vData != null) header("X-Goog-Visitor-Id", vData)
                }
                .build()
            return withContext(Dispatchers.IO) {
                try {
                    http.newCall(req).execute().use { r ->
                        if (r.code == 401 || r.code == 403) {
                            return@use buildJsonObject {
                                put("client", clientName)
                                put("httpStatus", r.code.toString())
                                putJsonObject("playabilityStatus") {
                                    put("status", "LOGIN_REQUIRED")
                                    put("reason", "Sign in required")
                                }
                            }
                        }
                        if (!r.isSuccessful) return@use null
                        val parsed = runCatching { json.parseToJsonElement(r.body.string()).jsonObject }.getOrNull()
                            ?: return@use null
                        if (classifyPlayerResponse(parsed).status == PlayerTrackingStatus.OK) {
                            cacheTracking(videoId, resolvedAuthUser, parsed)
                        }
                        sanitizeAuthenticatedPlayer(clientName, parsed)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    null
                }
            }
        }

        suspend fun requestTv() = request(
            clientName = "TVHTML5",
            clientVersion = TVHTML5_CLIENT_VERSION,
            clientId = "7",
            origin = YOUTUBE_ORIGIN,
            referer = "$YOUTUBE_ORIGIN/tv",
            ua = TVHTML5_USER_AGENT,
            cookieProvider = {
                youtubeCookies()?.takeIf { Ytm.sapisid(it) != null }
                    ?: cookies()?.takeIf { Ytm.sapisid(it) != null }
            },
            attachPoToken = false,
        )

        suspend fun requestWebRemix() = request(
            clientName = InnerTubeClient.WEB_REMIX.clientName,
            clientVersion = clientVersion(),
            clientId = InnerTubeClient.WEB_REMIX.clientIdHeader,
            origin = Ytm.ORIGIN,
            referer = Ytm.HOME_URL,
            ua = if (cleanPo != null) WEB_REMIX_POTOKEN_USER_AGENT else userAgent,
            cookieProvider = cookies,
            attachPoToken = true,
        )

        if (requireDirectUrl) {
            // Prefer a direct stream. Preserve explicit bot checks from either client immediately.
            val tv = requestTv()
            if (tv != null) {
                if (hasPlayableStreams(tv, requireDirectUrl = true, requireVideo = requireVideo)) return tv
                if (isBotCheck(tv)) return tv
            }
            val remix = requestWebRemix()
            if (remix != null) {
                if (hasPlayableStreams(remix, requireDirectUrl = true, requireVideo = requireVideo)) return remix
                if (isBotCheck(remix)) return remix
            }
            return remix ?: tv
        }
        val remix = requestWebRemix()
        if (remix != null) {
            if (hasPlayableStreams(remix, requireDirectUrl = false, requireVideo = requireVideo)) return remix
            // A bot check is the reason whatever the tracking block says, not something TV may paper over.
            if (isBotCheck(remix)) return remix
        }
        val tv = requestTv()
        if (tv != null) {
            if (hasPlayableStreams(tv, requireDirectUrl = false, requireVideo = requireVideo)) return tv
            if (isBotCheck(tv)) return tv
        }
        return remix ?: tv
    }

    /** Bot check by `playabilityStatus.reason` alone, independent of the tracking block. */
    private fun isBotCheck(root: JsonObject): Boolean {
        val statusObj = root["playabilityStatus"] as? JsonObject ?: return false
        val reason = (statusObj["reason"] as? JsonPrimitive)?.contentOrNull
        return classifyPlayabilityReason(reason) == "bot_check"
    }

    /**
     * Sends an authenticated YouTube Music `stats/playback` or `stats/watchtime` GET ping
     * and returns a structured HTTP/network outcome without swallowing status codes.
     * Strictly allows HTTPS URLs on `youtube.com` / `*.youtube.com` without embedded credentials.
     */
    suspend fun sendTrackingPingResult(
        baseUrl: String,
        params: Map<String, String>,
        authUser: String = sanitizeAuthUser(this.authUser()),
    ): TrackingPingResult {
        if (!isSafeTrackingUrl(baseUrl)) {
            return TrackingPingResult(TrackingPingStatus.INVALID_URL, -1, "unsafe_url")
        }
        val cookie = cookies()?.takeIf { it.isNotBlank() } ?: throw SignedOut(Ytm.PROVIDER)
        val sapisid = Ytm.sapisid(cookie) ?: throw SignedOut(Ytm.PROVIDER)
        val url = baseUrl.toHttpUrl().newBuilder().apply {
            params.forEach { (k, v) -> setQueryParameter(k, v) }
        }.build()
        val resolvedAuthUser = sanitizeAuthUser(authUser)
        val req = Request.Builder()
            .url(url)
            .get()
            .header("User-Agent", userAgent)
            .header("Origin", Ytm.ORIGIN)
            .header("X-Origin", Ytm.ORIGIN)
            .header("Referer", Ytm.HOME_URL)
            .header("X-YouTube-Client-Name", InnerTubeClient.WEB_REMIX.clientIdHeader)
            .header("X-YouTube-Client-Version", clientVersion())
            .header("X-Goog-AuthUser", resolvedAuthUser)
            .header("Cookie", cookie)
            .header("Authorization", Ytm.authorization(sapisid, nowSeconds()))
            .apply {
                pageId()?.trim()?.takeIf { it.isNotEmpty() }?.let { header("X-Goog-PageId", it) }
            }
            .build()
        return withContext(Dispatchers.IO) {
            try {
                http.newCall(req).execute().use { resp ->
                    classifyTrackingHttpStatus(resp.code)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                TrackingPingResult(TrackingPingStatus.NETWORK_UNKNOWN, 0, e.javaClass.simpleName)
            }
        }
    }

    /**
     * Backward-compatible wrapper returning `-1` for invalid URL, `0` for network failure, or the HTTP status code.
     */
    suspend fun sendTrackingPing(
        baseUrl: String,
        params: Map<String, String>,
        authUser: String = sanitizeAuthUser(this.authUser()),
    ): Int = sendTrackingPingResult(baseUrl, params, authUser).httpCode

    /**
     * The signed-in account as `account/account_menu` shows it: the same name [accountName] reads and
     * the active account's channel id, only when that id is a validated `UC` id of 22 URL-safe
     * characters. The id is read from the active header's own `channelId` / `browseEndpoint.browseId`
     * (never from another account's renderer, never made out of the name), or else from the active
     * `@handle` through `navigation/resolve_url`. A missing, malformed or unsafe id is a null id, not
     * a guess; a failed resolution keeps the name.
     */
    suspend fun accountIdentity(): AccountIdentity {
        val header = menuHeader() ?: return AccountIdentity(null, null)
        val name = headerName(header)
        directChannelId(header)?.let { return AccountIdentity(name, it) }

        val handle = YtmParse.text(header["channelHandle"] as? JsonObject)?.trim().orEmpty()
        if (!isSafeHandle(handle)) return AccountIdentity(name, null)
        val resolved = try {
            post("navigation/resolve_url", body { put("url", CHANNEL_URL + handle) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            // The menu already named the account; a failed resolution only leaves the id unknown.
            null
        }
        return AccountIdentity(name, resolved?.let { resolvedChannelId(it) })
    }

    /** The signed-in account: its handle or display name and its channel id, either possibly null. */
    data class AccountIdentity(val name: String?, val channelId: String?)

    /** The signed-in account's handle or display name from `account/account_menu`, or null. */
    suspend fun accountName(): String? = menuHeader()?.let { headerName(it) }

    private suspend fun menuHeader(): JsonObject? {
        val answer = post("account/account_menu", body { put("deviceTheme", "DEVICE_THEME_SELECTED") })
        return YtmParse.deep(answer, "activeAccountHeaderRenderer").firstOrNull()
    }

    private fun headerName(header: JsonObject): String? =
        YtmParse.text(header["channelHandle"] as? JsonObject)
            ?: YtmParse.text(header["accountName"] as? JsonObject)

    /** An id of the active account from its own header, never an arbitrary id elsewhere. */
    private fun directChannelId(header: JsonObject): String? = listOf(
        (header["channelId"] as? JsonPrimitive)?.contentOrNull,
        (header["browseEndpoint"] as? JsonObject)?.browseId(),
        ((header["navigationEndpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject)?.browseId(),
        ((header["onTap"] as? JsonObject)?.get("browseEndpoint") as? JsonObject)?.browseId(),
    ).mapNotNull { validChannelId(it) }.firstOrNull()

    private fun JsonObject.browseId(): String? = (this["browseId"] as? JsonPrimitive)?.contentOrNull

    private fun resolvedChannelId(answer: JsonObject): String? =
        validChannelId(((answer["endpoint"] as? JsonObject)?.get("browseEndpoint") as? JsonObject)?.browseId())

    private fun validChannelId(raw: String?): String? {
        val id = raw?.trim().orEmpty()
        return id.takeIf { CHANNEL_ID.matches(it) }
    }

    /** Only an `@handle` with no path, query or traversal is worth resolving. */
    private fun isSafeHandle(handle: String): Boolean =
        handle.startsWith("@") && ".." !in handle && CHANNEL_HANDLE.matches(handle)

    private inline fun body(
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        originalUrl: String? = null,
        fill: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject {
        val base = context(client, originalUrl)
        return buildJsonObject { base.forEach { (k, v) -> put(k, v) }; fill() }
    }

    private suspend fun post(
        endpoint: String,
        body: JsonObject,
        query: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        sendAuth: Boolean = true,
        authUserOverride: String? = null,
    ): JsonObject = postWithStatus(endpoint, body, query, requireAuth, client, sendAuth, authUserOverride).second

    private suspend fun postWithStatus(
        endpoint: String,
        body: JsonObject,
        query: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        sendAuth: Boolean = true,
        authUserOverride: String? = null,
    ): Pair<Int, JsonObject> {
        val isAndroid = client == InnerTubeClient.ANDROID_MUSIC
        val attachAuth = sendAuth && !(isAndroid && !requireAuth)
        val cookie = if (!attachAuth) null else cookies()?.takeIf { it.isNotBlank() }
        val sapisid = if (!attachAuth) null else Ytm.sapisid(cookie)
        if (requireAuth && sapisid == null) throw SignedOut(Ytm.PROVIDER)

        fun buildRequest(sendCookie: String?, sendSapisid: String?): Request {
            val builder = Request.Builder()
                .url("${Ytm.ORIGIN}/youtubei/v1/$endpoint".toHttpUrl().newBuilder().addQueryParameter("prettyPrint", "false")
                    .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build())
                .post(body.toString().toRequestBody(JSON))
                .header("User-Agent", if (isAndroid) ANDROID_MUSIC_USER_AGENT else userAgent)
                .header("X-YouTube-Client-Name", client.clientIdHeader)
                .header("X-YouTube-Client-Version", if (isAndroid) ANDROID_MUSIC_CLIENT_VERSION else clientVersion())
            if (!isAndroid) {
                builder.header("Origin", Ytm.ORIGIN)
                    .header("X-Origin", Ytm.ORIGIN)
                    .header("Referer", Ytm.HOME_URL)
                    .header("X-Goog-Api-Format-Version", "2")
                visitorData()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                    builder.header("X-Goog-Visitor-Id", it)
                }
            }
            if (sendCookie != null) builder.header("Cookie", sendCookie)
            if (sendSapisid != null) {
                builder.header("X-Goog-AuthUser", sanitizeAuthUser(authUserOverride ?: authUser()))
                builder.header("Authorization", Ytm.authorization(sendSapisid, nowSeconds()))
                if (!isAndroid) {
                    pageId()?.trim()?.takeIf { it.isNotEmpty() }?.let {
                        builder.header("X-Goog-PageId", it)
                    }
                }
            }
            return builder.build()
        }

        return withContext(Dispatchers.IO) {
            fun execute(req: Request): Pair<Int, String> = http.newCall(req).execute().use { r ->
                val code = r.code
                val text = r.body.string()
                code to text
            }

            var (code, text) = execute(buildRequest(cookie, sapisid))
            if (!requireAuth && (code == 401 || code == 403) && (cookie != null || sapisid != null)) {
                val anon = execute(buildRequest(sendCookie = null, sendSapisid = null))
                code = anon.first
                text = anon.second
            }
            if (code == 401 || code == 403) throw SignedOut(Ytm.PROVIDER)
            if (code !in 200..299) throw IOException("${Ytm.PROVIDER}: $endpoint answered $code")
            val parsed = runCatching { json.parseToJsonElement(text).jsonObject }
                .getOrElse { throw IOException("${Ytm.PROVIDER}: $endpoint answer is not JSON") }
            code to parsed
        }
    }

    companion object {
        /** The web app's version when the page has not said its own yet (it answers older ones too). */
        const val DEFAULT_CLIENT_VERSION = "1.20260401.01.00"
        const val ANDROID_MUSIC_CLIENT_VERSION = "7.21.50"
        const val ANDROID_SDK_VERSION = 34
        const val ANDROID_MUSIC_USER_AGENT = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14) gzip"
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        const val TVHTML5_CLIENT_VERSION = "7.20250923.13.00"
        const val TVHTML5_USER_AGENT = "Mozilla/5.0 (ChromiumStylePlatform) Cobalt/Version"
        const val WEB_REMIX_POTOKEN_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val YOUTUBE_ORIGIN = "https://www.youtube.com"
        private const val TRACKING_CACHE_TTL_SEC = 10 * 60L
        private const val TRACKING_CACHE_MAX = 64

        private fun sanitizeAuthenticatedPlayer(client: String, root: JsonObject): JsonObject = buildJsonObject {
            put("client", client)
            (root["playabilityStatus"] as? JsonObject)?.let { put("playabilityStatus", it) }
            (root["videoDetails"] as? JsonObject)?.let { put("videoDetails", it) }
            (root["playbackTracking"] as? JsonObject)?.let { put("playbackTracking", it) }
            (root["streamingData"] as? JsonObject)?.let { sd ->
                putJsonObject("streamingData") {
                    for ((k, v) in sd) {
                        if (k == "adaptiveFormats" || k == "formats") {
                            val arr = v as? kotlinx.serialization.json.JsonArray
                            if (arr != null) {
                                put(k, kotlinx.serialization.json.JsonArray(arr.filter { el ->
                                    val o = el as? JsonObject ?: return@filter false
                                    val hasDrm = (o["drmFamilies"] as? kotlinx.serialization.json.JsonArray)?.isNotEmpty() == true
                                    val isDrc = (o["isDrc"] as? JsonPrimitive)?.contentOrNull == "true"
                                    !hasDrm && !isDrc
                                }))
                            }
                        } else {
                            put(k, v)
                        }
                    }
                }
            }
        }

        private fun hasPlayableStreams(
            root: JsonObject,
            requireDirectUrl: Boolean = false,
            requireVideo: Boolean = false,
        ): Boolean {
            val status = ((root["playabilityStatus"] as? JsonObject)?.get("status") as? JsonPrimitive)?.contentOrNull
            if (status != "OK") return false
            val sd = root["streamingData"] as? JsonObject ?: return false
            fun hasPlayableIn(key: String): Boolean {
                val arr = sd[key] as? kotlinx.serialization.json.JsonArray ?: return false
                return arr.any { el ->
                    val o = el as? JsonObject ?: return@any false
                    val hasDrm = (o["drmFamilies"] as? kotlinx.serialization.json.JsonArray)?.isNotEmpty() == true
                    val isDrc = (o["isDrc"] as? JsonPrimitive)?.contentOrNull == "true"
                    if (hasDrm || isDrc) return@any false
                    if (requireVideo) {
                        val mime = (o["mimeType"] as? JsonPrimitive)?.contentOrNull.orEmpty()
                        if (!mime.startsWith("video/", ignoreCase = true)) return@any false
                    }
                    val hasDirect = !((o["url"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank())
                    if (requireDirectUrl) {
                        hasDirect
                    } else {
                        hasDirect ||
                            !((o["signatureCipher"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank()) ||
                            !((o["cipher"] as? JsonPrimitive)?.contentOrNull.isNullOrBlank())
                    }
                }
            }
            return hasPlayableIn("adaptiveFormats") || hasPlayableIn("formats")
        }

        /** The page an active `@handle` is resolved through, before its channel id is read. */
        private const val CHANNEL_URL = "https://music.youtube.com/"

        /** Canonical watch page for the validated id; only used as `context.client.originalUrl`. */
        private const val WATCH_URL = "https://music.youtube.com/watch?v="

        /** A YouTube channel id: `UC` and 22 URL-safe characters, nothing else. */
        private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")

        /** An `@handle` that is a single safe path segment. */
        private val CHANNEL_HANDLE = Regex("""^@[\p{L}\p{M}\p{N}._-]{1,60}$""")

        private val AUTH_USER_INDEX = Regex("^[0-9]{1,2}$")

        fun sanitizeAuthUser(raw: String?): String {
            val trimmed = raw?.trim().orEmpty()
            return if (AUTH_USER_INDEX.matches(trimmed)) trimmed else "0"
        }

        fun classifyTrackingHttpStatus(code: Int): TrackingPingResult = when (code) {
            in 200..299 -> TrackingPingResult(TrackingPingStatus.ACKED, code)
            401, 403 -> TrackingPingResult(TrackingPingStatus.AUTH_REJECTED, code, "http_$code")
            429 -> TrackingPingResult(TrackingPingStatus.RATE_LIMITED, code, "http_429")
            in 400..499 -> TrackingPingResult(TrackingPingStatus.CLIENT_REJECTED, code, "http_$code")
            in 500..599 -> TrackingPingResult(TrackingPingStatus.SERVER_UNKNOWN, code, "http_$code")
            else -> TrackingPingResult(TrackingPingStatus.NETWORK_UNKNOWN, code, "http_$code")
        }

        fun isSafeTrackingUrl(raw: String): Boolean = runCatching {
            val u = raw.trim().toHttpUrl()
            val h = u.host.lowercase().trimEnd('.')
            u.isHttps &&
                u.username.isEmpty() &&
                u.password.isEmpty() &&
                (h == "youtube.com" || h.endsWith(".youtube.com"))
        }.getOrDefault(false)

        fun parsePlaybackTracking(root: JsonObject): PlaybackTracking? =
            classifyPlayerResponse(root).tracking

        /**
         * Classifies a `player` answer without inventing data: playability first, then the
         * tracking block, then each URL (missing vs. present-but-unsafe), and finally a partial
         * answer that keeps only a safe playback URL.
         */
        fun classifyPlayerResponse(root: JsonObject): PlaybackTrackingResolution {
            val statusObj = root["playabilityStatus"] as? JsonObject
            val playability = (statusObj?.get("status") as? JsonPrimitive)
                ?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            if (playability != null && !playability.equals("OK", ignoreCase = true)) {
                val rawReason = (statusObj?.get("reason") as? JsonPrimitive)?.contentOrNull.orEmpty()
                return PlaybackTrackingResolution(
                    status = PlayerTrackingStatus.PLAYABILITY_ERROR,
                    playability = playabilityToken(playability),
                    playabilityReason = classifyPlayabilityReason(rawReason),
                )
            }
            val tracking = root["playbackTracking"] as? JsonObject
                ?: return PlaybackTrackingResolution(PlayerTrackingStatus.NO_TRACKING)
            val playback = trackingBaseUrl(tracking, "videostatsPlaybackUrl")
            val watchtime = trackingBaseUrl(tracking, "videostatsWatchtimeUrl")
            if (playback.isNullOrBlank()) return PlaybackTrackingResolution(PlayerTrackingStatus.MISSING_PLAYBACK_URL)
            if (!isSafeTrackingUrl(playback)) return PlaybackTrackingResolution(PlayerTrackingStatus.UNSAFE_URL)
            if (watchtime.isNullOrBlank()) {
                return PlaybackTrackingResolution(PlayerTrackingStatus.MISSING_WATCHTIME, playbackUrl = playback)
            }
            if (!isSafeTrackingUrl(watchtime)) return PlaybackTrackingResolution(PlayerTrackingStatus.UNSAFE_URL)
            return PlaybackTrackingResolution(PlayerTrackingStatus.OK, playback, watchtime)
        }

        /** Stable, anonymized reason token for logs/telemetry (`""` when acceptable). */
        fun playerTrackingReason(resolution: PlaybackTrackingResolution): String = when (resolution.status) {
            PlayerTrackingStatus.OK -> ""
            PlayerTrackingStatus.INVALID_VIDEO_ID -> "invalid_video_id"
            PlayerTrackingStatus.EMPTY_CPN -> "empty_cpn"
            PlayerTrackingStatus.PLAYABILITY_ERROR ->
                if (resolution.playability.isBlank()) "playability_error" else "playability_${resolution.playability}"
            PlayerTrackingStatus.NO_TRACKING -> "no_tracking"
            PlayerTrackingStatus.MISSING_PLAYBACK_URL -> "missing_playback_url"
            PlayerTrackingStatus.UNSAFE_URL -> "unsafe_url"
            PlayerTrackingStatus.MISSING_WATCHTIME -> "watchtime_missing"
        }

        private fun trackingBaseUrl(tracking: JsonObject, key: String): String? =
            ((tracking[key] as? JsonObject)?.get("baseUrl") as? JsonPrimitive)?.contentOrNull

        /**
         * Buckets server playability reason text into safe allowlisted tokens; never logs raw text.
         *
         * Matched as whole words: "age" is in "page", "page" is in "inappropriate", and "bot" is
         * in "both" — a substring match would call a real bot check an age restriction.
         */
        fun classifyPlayabilityReason(raw: String?): String {
            val t = raw?.trim()?.lowercase(Locale.US).orEmpty()
            if (t.isEmpty()) return ""
            fun has(word: String) = Regex("(?<![a-z0-9])${Regex.escape(word)}(?![a-z0-9])").containsMatchIn(t)
            fun hasAny(vararg words: String) = words.any(::has)
            val isBot = hasAny("bot", "robots", "captcha") ||
                hasAny("unusual traffic", "automated queries", "automated requests")
            val isAge = hasAny("age", "aged", "ages") ||
                hasAny("inappropriate", "mature", "explicit content") ||
                hasAny("confirm your age", "age verification", "age-restricted")
            return when {
                // A real bot check wording may mention age; the bot answer wins over an age guess.
                isBot -> "bot_check"
                isAge -> "age_restricted"
                hasAny("page needs to be reloaded", "needs to be reloaded", "reload the page") -> "reload_required"
                hasAny("sign in", "log in", "login", "logged out", "signed out") -> "login_required"
                hasAny("country", "geo", "region", "not available in your") -> "geo_blocked"
                hasAny("private", "unavailable", "removed", "deleted") -> "private_or_unavailable"
                else -> "other"
            }
        }

        private fun playabilityToken(raw: String): String =
            raw.trim().lowercase(Locale.US).replace(Regex("[^a-z0-9]+"), "_").trim('_').take(24)

        private val JSON = "application/json".toMediaType()
        private val json = Json { ignoreUnknownKeys = true }

        /**
         * Normalizes country code (`gl`) and strips geo-restricting `"RU"` to `"US"` so official
         * releases and music videos remain searchable while preserving `hl` UI localization.
         */
        fun sanitizeCountry(raw: String?): String {
            val cc = raw?.trim()?.uppercase().orEmpty()
            return if (cc.length == 2 && cc != "RU") cc else "US"
        }
    }
}
