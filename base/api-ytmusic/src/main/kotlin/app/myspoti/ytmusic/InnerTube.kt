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
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException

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
) {
    private fun context() = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", "WEB_REMIX")
                put("clientVersion", clientVersion())
                put("hl", language().trim().ifBlank { "en" })
                put("gl", sanitizeCountry(country()))
            }
        }
    }

    suspend fun browse(browseId: String, params: String? = null): JsonObject = post("browse", body {
        put("browseId", browseId)
        if (!params.isNullOrBlank()) put("params", params)
    })

    /** The next page of a list, by the token its previous page gave. */
    suspend fun browseMore(token: String): JsonObject = post("browse", body { put("continuation", token) }, mapOf("ctoken" to token, "continuation" to token, "type" to "next"))

    suspend fun search(query: String, params: String? = null): JsonObject = post(
        "search",
        body {
            put("query", query)
            if (!params.isNullOrBlank()) put("params", params)
        },
        requireAuth = false,
    )

    suspend fun search(query: String, filter: YtmSearchFilter): JsonObject = search(query, filter.params)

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

    /** Adds [videoId] to an existing YouTube Music playlist ([playlistId] with or without `VL` prefix). */
    suspend fun addToPlaylist(playlistId: String, videoId: String): JsonObject = post(
        "browse/edit_playlist",
        body {
            put("playlistId", playlistId.removePrefix("VL"))
            putJsonArray("actions") {
                addJsonObject {
                    put("action", "ACTION_ADD_VIDEO")
                    put("addedVideoId", videoId)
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
        post("next", body { put("videoId", videoId); put("isAudioOnly", true) }, requireAuth = false)

    /** The signed-in account's handle or display name from `account/account_menu`, or null. */
    suspend fun accountName(): String? {
        val answer = post("account/account_menu", body { put("deviceTheme", "DEVICE_THEME_SELECTED") })
        val header = YtmParse.deep(answer, "activeAccountHeaderRenderer").firstOrNull() ?: return null
        return YtmParse.text(header["channelHandle"] as? JsonObject)
            ?: YtmParse.text(header["accountName"] as? JsonObject)
    }

    private inline fun body(fill: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject {
        val base = context()
        return buildJsonObject { base.forEach { (k, v) -> put(k, v) }; fill() }
    }

    private suspend fun post(
        endpoint: String,
        body: JsonObject,
        query: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
    ): JsonObject {
        val cookie = cookies()?.takeIf { it.isNotBlank() }
        val sapisid = Ytm.sapisid(cookie)
        if (requireAuth && sapisid == null) throw SignedOut(Ytm.PROVIDER)

        fun buildRequest(sendCookie: String?, sendSapisid: String?): Request {
            val builder = Request.Builder()
                .url("${Ytm.ORIGIN}/youtubei/v1/$endpoint".toHttpUrl().newBuilder().addQueryParameter("prettyPrint", "false")
                    .apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build())
                .post(body.toString().toRequestBody(JSON))
                .header("User-Agent", userAgent)
                .header("Origin", Ytm.ORIGIN)
                .header("X-Origin", Ytm.ORIGIN)
                .header("Referer", Ytm.HOME_URL)
                .header("X-YouTube-Client-Name", CLIENT_NAME_NUMBER)
                .header("X-YouTube-Client-Version", clientVersion())
            if (sendCookie != null) builder.header("Cookie", sendCookie)
            if (sendSapisid != null) {
                builder.header("X-Goog-AuthUser", "0")
                builder.header("Authorization", Ytm.authorization(sendSapisid, nowSeconds()))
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
            runCatching { json.parseToJsonElement(text).jsonObject }
                .getOrElse { throw IOException("${Ytm.PROVIDER}: $endpoint answer is not JSON") }
        }
    }

    companion object {
        /** The web app's version when the page has not said its own yet (it answers older ones too). */
        const val DEFAULT_CLIENT_VERSION = "1.20251103.01.00"
        /** WEB_REMIX's number in the client-name header. */
        private const val CLIENT_NAME_NUMBER = "67"
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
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
