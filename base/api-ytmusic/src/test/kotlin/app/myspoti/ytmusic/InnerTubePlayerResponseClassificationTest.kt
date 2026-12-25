package app.myspoti.ytmusic

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

/**
 * Regression: the `player` answer must be classified concretely instead of collapsing every
 * failure into "no tracking" (that hid playability / cpn / URL problems in 240 ms rejects).
 */
class InnerTubePlayerResponseClassificationTest {

    private fun json(raw: String): JsonObject = Json.parseToJsonElement(raw).jsonObject

    private fun resolutionFor(raw: String): InnerTube.PlaybackTrackingResolution =
        InnerTube.classifyPlayerResponse(json(raw))

    @Test
    fun `invalid video id and blank cpn fail without any network call`() = runBlocking {
        var calls = 0
        val client = OkHttpClient.Builder()
            .addInterceptor {
                calls++
                throw IOException("network must not be touched")
            }
            .build()
        val yt = InnerTube(http = client, cookies = { "SAPISID=abc123; SID=xyz" })

        assertEquals(
            InnerTube.PlayerTrackingStatus.INVALID_VIDEO_ID,
            yt.resolvePlaybackTracking("bad id", "cpn1", "0").status,
        )
        assertEquals(
            InnerTube.PlayerTrackingStatus.EMPTY_CPN,
            yt.resolvePlaybackTracking("dQw4w9WgXcQ", "  ", "0").status,
        )
        assertEquals(0, calls)
        assertEquals("invalid_video_id", InnerTube.playerTrackingReason(yt.resolvePlaybackTracking("", "c", "0")))
        assertEquals("empty_cpn", InnerTube.playerTrackingReason(yt.resolvePlaybackTracking("dQw4w9WgXcQ", "", "0")))
    }

    @Test
    fun `classifies playability no tracking missing playback and unsafe urls`() {
        val unplayable = resolutionFor(
            """
            {"playabilityStatus":{"status":"UNPLAYABLE","reason":"private video"},
             "playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback"}}}
            """.trimIndent(),
        )
        assertEquals(InnerTube.PlayerTrackingStatus.PLAYABILITY_ERROR, unplayable.status)
        assertEquals("unplayable", unplayable.playability)
        assertEquals("playability_unplayable", InnerTube.playerTrackingReason(unplayable))

        val noTracking = resolutionFor("""{"playabilityStatus":{"status":"OK"}}""")
        assertEquals(InnerTube.PlayerTrackingStatus.NO_TRACKING, noTracking.status)
        assertEquals("no_tracking", InnerTube.playerTrackingReason(noTracking))

        val missingPlayback = resolutionFor(
            """
            {"playbackTracking":{"videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime"}}}
            """.trimIndent(),
        )
        assertEquals(InnerTube.PlayerTrackingStatus.MISSING_PLAYBACK_URL, missingPlayback.status)
        assertEquals("missing_playback_url", InnerTube.playerTrackingReason(missingPlayback))

        val unsafe = resolutionFor(
            """
            {"playbackTracking":{
               "videostatsPlaybackUrl":{"baseUrl":"https://evil.example.com/api/stats/playback"},
               "videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime"}}}
            """.trimIndent(),
        )
        assertEquals(InnerTube.PlayerTrackingStatus.UNSAFE_URL, unsafe.status)
        assertEquals("unsafe_url", InnerTube.playerTrackingReason(unsafe))
    }

    @Test
    fun `missing watchtime keeps the safe playback url and never fabricates it`() {
        val partial = resolutionFor(
            """
            {"playabilityStatus":{"status":"OK"},
             "playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?cl=1"}}}
            """.trimIndent(),
        )
        assertEquals(InnerTube.PlayerTrackingStatus.MISSING_WATCHTIME, partial.status)
        assertEquals("https://s.youtube.com/api/stats/playback?cl=1", partial.playbackUrl)
        assertNull(partial.watchtimeUrl)
        assertNull(partial.tracking)
        assertTrue(partial.isPartial)
        assertEquals("watchtime_missing", InnerTube.playerTrackingReason(partial))

        // A present but unsafe watchtime URL must not be accepted as partial either.
        val unsafeWatchtime = resolutionFor(
            """
            {"playbackTracking":{
               "videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback"},
               "videostatsWatchtimeUrl":{"baseUrl":"https://user:pass@s.youtube.com/api/stats/watchtime"}}}
            """.trimIndent(),
        )
        assertEquals(InnerTube.PlayerTrackingStatus.UNSAFE_URL, unsafeWatchtime.status)
    }

    @Test
    fun `full response keeps compatible parsePlaybackTracking`() {
        val root = json(
            """
            {"playabilityStatus":{"status":"OK"},
             "playbackTracking":{
               "videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?cl=1"},
               "videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime?cl=1"}}}
            """.trimIndent(),
        )
        val resolution = InnerTube.classifyPlayerResponse(root)
        assertEquals(InnerTube.PlayerTrackingStatus.OK, resolution.status)
        assertEquals("", InnerTube.playerTrackingReason(resolution))
        val legacy = InnerTube.parsePlaybackTracking(root)
        assertNotNull(legacy)
        assertEquals(resolution.playbackUrl, legacy!!.playbackUrl)
        assertEquals(resolution.watchtimeUrl, legacy.watchtimeUrl)
    }

    @Test
    fun `playability reasons are matched as whole words so age, bot and reload never mix`() {
        val classify = InnerTube.Companion::classifyPlayabilityReason
        assertEquals("other", classify("This video is not appropriate on this page"))
        assertEquals("other", classify("This content isn't available — message for the viewer"))
        assertEquals("other", classify("Both versions of this page are gone"))
        assertEquals("private_or_unavailable", classify("This video is unavailable"))
        // A real bot check and a real age restriction are told apart.
        assertEquals("bot_check", classify("Sign in to confirm you're not a bot"))
        assertEquals("bot_check", classify("Login required: unusual traffic from your network"))
        assertEquals("bot_check", classify("Please complete the CAPTCHA"))
        assertEquals("age_restricted", classify("Sign in to confirm your age"))
        assertEquals("age_restricted", classify("This video may be inappropriate for some users"))
        // A bot wording that mentions age stays a bot check.
        assertEquals("bot_check", classify("Sign in to confirm your age. Are you a bot?"))
        assertEquals("reload_required", classify("The page needs to be reloaded"))
        assertEquals("reload_required", classify("Page needs to be reloaded"))
        assertEquals("", classify("  "))
    }

    @Test
    fun `player request carries cpn validated video id and web remix playback context`() = runBlocking {
        var body: JsonObject? = null
        var authHeader: String? = null
        var authUserHeader: String? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                body = Json.parseToJsonElement(
                    Buffer().also { req.body!!.writeTo(it) }.readUtf8(),
                ).jsonObject
                authHeader = req.header("Authorization")
                authUserHeader = req.header("X-Goog-AuthUser")
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """
                        {"playabilityStatus":{"status":"OK"},
                         "playbackTracking":{
                           "videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback"},
                           "videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime"}}}
                        """.trimIndent().toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()
        val yt = InnerTube(http = client, cookies = { "SAPISID=abc123; SID=xyz" }, nowSeconds = { 1_700_000_000L })

        val res = yt.resolvePlaybackTracking("dQw4w9WgXcQ", "ABCDEFGHIJKLMNOP", "2")
        assertEquals(InnerTube.PlayerTrackingStatus.OK, res.status)

        val sent = requireNotNull(body)
        assertEquals("dQw4w9WgXcQ", (sent["videoId"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("ABCDEFGHIJKLMNOP", (sent["cpn"] as kotlinx.serialization.json.JsonPrimitive).content)
        val clientJson = sent["context"]!!.jsonObject["client"]!!.jsonObject
        assertEquals("WEB_REMIX", (clientJson["clientName"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            (clientJson["originalUrl"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        assertEquals(
            "HTML5_PREF_WANTS",
            sent["playbackContext"]!!.jsonObject["contentPlaybackContext"]!!.jsonObject["html5Preference"]!!
                .let { (it as kotlinx.serialization.json.JsonPrimitive).content },
        )
        assertNotNull(authHeader)
        assertTrue(authHeader!!.isNotBlank())
        assertEquals("2", authUserHeader)
        assertFalse(authHeader!!.contains("abc123"))
        assertEquals(200, res.httpCode)
    }

    @Test
    fun `resolvePlaybackTracking sends pageId, visitorData, signatureTimestamp and buckets playability reason`() = runBlocking {
        var sentPageId: String? = null
        var sentVisitorId: String? = null
        var sentBody: JsonObject? = null
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                sentPageId = req.header("X-Goog-PageId")
                sentVisitorId = req.header("X-Goog-Visitor-Id")
                sentBody = Json.parseToJsonElement(Buffer().also { req.body!!.writeTo(it) }.readUtf8()).jsonObject
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(
                        """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you're not a bot — SECRET_TEXT"}}"""
                            .toResponseBody("application/json".toMediaType()),
                    )
                    .build()
            }
            .build()
        val yt = InnerTube(
            http = client,
            cookies = { "SAPISID=abc123; SID=xyz" },
            nowSeconds = { 1_700_000_000L },
            pageId = { "1234567890" },
            visitorData = { "CgtVisitorDataTest" },
            signatureTimestamp = { 20260L },
        )
        val res = yt.resolvePlaybackTracking("dQw4w9WgXcQ", "ABCDEFGHIJKLMNOP", "1")
        assertEquals(200, res.httpCode)
        assertEquals(InnerTube.PlayerTrackingStatus.PLAYABILITY_ERROR, res.status)
        assertEquals("bot_check", res.playabilityReason)
        assertFalse(res.playabilityReason.contains("SECRET_TEXT"))
        assertEquals("1234567890", sentPageId)
        assertEquals("CgtVisitorDataTest", sentVisitorId)
        val body = requireNotNull(sentBody)
        assertEquals(
            "CgtVisitorDataTest",
            (body["context"]!!.jsonObject["client"]!!.jsonObject["visitorData"] as kotlinx.serialization.json.JsonPrimitive).content,
        )
        assertEquals(
            "20260",
            body["playbackContext"]!!.jsonObject["contentPlaybackContext"]!!.jsonObject["signatureTimestamp"]!!
                .let { (it as kotlinx.serialization.json.JsonPrimitive).content },
        )
    }
}
