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
) {
    private fun context(client: InnerTubeClient = InnerTubeClient.WEB_REMIX) = buildJsonObject {
        putJsonObject("context") {
            putJsonObject("client") {
                put("clientName", client.clientName)
                when (client) {
                    InnerTubeClient.WEB_REMIX -> put("clientVersion", clientVersion())
                    InnerTubeClient.ANDROID_MUSIC -> {
                        put("clientVersion", ANDROID_MUSIC_CLIENT_VERSION)
                        put("androidSdkVersion", ANDROID_SDK_VERSION)
                        put("osName", "Android")
                        put("osVersion", "14")
                    }
                }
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
        post("next", body { put("videoId", videoId); put("isAudioOnly", true) }, requireAuth = false)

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
        fill: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ): JsonObject {
        val base = context(client)
        return buildJsonObject { base.forEach { (k, v) -> put(k, v) }; fill() }
    }

    private suspend fun post(
        endpoint: String,
        body: JsonObject,
        query: Map<String, String> = emptyMap(),
        requireAuth: Boolean = true,
        client: InnerTubeClient = InnerTubeClient.WEB_REMIX,
        sendAuth: Boolean = true,
    ): JsonObject {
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
            }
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
        const val ANDROID_MUSIC_CLIENT_VERSION = "7.21.50"
        const val ANDROID_SDK_VERSION = 34
        const val ANDROID_MUSIC_USER_AGENT = "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14) gzip"
        const val DESKTOP_USER_AGENT = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"

        /** The page an active `@handle` is resolved through, before its channel id is read. */
        private const val CHANNEL_URL = "https://music.youtube.com/"

        /** A YouTube channel id: `UC` and 22 URL-safe characters, nothing else. */
        private val CHANNEL_ID = Regex("^UC[A-Za-z0-9_-]{22}$")

        /** An `@handle` that is a single safe path segment. */
        private val CHANNEL_HANDLE = Regex("""^@[\p{L}\p{M}\p{N}._-]{1,60}$""")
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
