package app.myspoti.ytmusic

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InnerTubeStage2Test {

    @Test
    fun `fetchAuthenticatedPlayer with requireDirectUrl tries TVHTML5 first and ignores cipher-only formats`() = runBlocking {
        val seen = mutableListOf<Pair<String, String?>>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seen += url to req.header("X-YouTube-Client-Name")
                val body = if (url.startsWith("https://www.youtube.com/")) {
                    // TVHTML5 returns direct URL
                    """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"https://rr1.googlevideo.com/videoplayback?a=tv"}]}}"""
                } else {
                    // WEB_REMIX returns cipher only
                    """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","signatureCipher":"s=XYZ&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback"}]}}"""
                }
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; __Secure-1PAPISID=p1" },
            youtubeCookies = { "SAPISID=abc123; __Secure-1PAPISID=p1" },
            nowSeconds = { 1_700_000_000L },
        )

        // Even with poToken present, requireDirectUrl=true tries TVHTML5 first.
        val res = api.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-1", sts = 20260L, poToken = "pot123", requireDirectUrl = true)
        assertNotNull(res)
        assertEquals("TVHTML5", (res!!["client"] as? JsonPrimitive)?.contentOrNull)
        assertEquals(1, seen.size)
        assertTrue(seen[0].first.startsWith("https://www.youtube.com/youtubei/v1/player"))
        assertEquals("7", seen[0].second)
    }

    @Test
    fun `fetchAuthenticatedPlayer caches playbackTracking and resolvePlaybackTracking reuses it without network call`() = runBlocking {
        var calls = 0
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls++
                val body = """
                    {
                      "playabilityStatus": {"status": "OK"},
                      "videoDetails": {"videoId": "dQw4w9WgXcQ"},
                      "playbackTracking": {
                        "videostatsPlaybackUrl": {"baseUrl": "https://s.youtube.com/api/stats/playback?cl=1"},
                        "videostatsWatchtimeUrl": {"baseUrl": "https://s.youtube.com/api/stats/watchtime?cl=1"}
                      },
                      "streamingData": {
                        "adaptiveFormats": [
                          {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "url": "https://rr1.googlevideo.com/videoplayback?a=1"}
                        ]
                      }
                    }
                """.trimIndent()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; SID=xyz" },
            nowSeconds = { 1_700_000_000L },
        )

        val player = api.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-1", requireDirectUrl = true)
        assertNotNull(player)
        assertNotNull(player!!["playbackTracking"])
        assertEquals(1, calls)

        // Subsequent resolvePlaybackTracking hits cache — zero extra HTTP calls.
        val tracking = api.resolvePlaybackTracking("dQw4w9WgXcQ", "cpn-2", authUser = "0")
        assertEquals(InnerTube.PlayerTrackingStatus.OK, tracking.status)
        assertEquals("https://s.youtube.com/api/stats/playback?cl=1", tracking.playbackUrl)
        assertEquals("https://s.youtube.com/api/stats/watchtime?cl=1", tracking.watchtimeUrl)
        assertEquals(1, calls)

        // clearTrackingCache forces a fresh call.
        api.clearTrackingCache()
        val tracking2 = api.resolvePlaybackTracking("dQw4w9WgXcQ", "cpn-3", authUser = "0")
        assertEquals(InnerTube.PlayerTrackingStatus.OK, tracking2.status)
        assertEquals(2, calls)
    }

    @Test
    fun `fetchAuthenticatedPlayer with requireDirectUrl keeps every WEB_REMIX field yet returns it when both clients fail`() = runBlocking {
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.startsWith("https://www.youtube.com/")) {
                    """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"This video is unavailable"}}"""
                } else {
                    // WEB_REMIX has tracking, but only cipher-only formats.
                    """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?cl=1"},"videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime?cl=1"}},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","signatureCipher":"s=XYZ&url=https%3A%2F%2Frr1.googlevideo.com%2Fvideoplayback"}]}}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; __Secure-1PAPISID=p1" },
            youtubeCookies = { "SAPISID=abc123; __Secure-1PAPISID=p1" },
            nowSeconds = { 1_700_000_000L },
        )

        val res = api.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-1", poToken = "pot123", requireDirectUrl = true)
        assertNotNull(res)
        assertEquals("WEB_REMIX", (res!!["client"] as? JsonPrimitive)?.contentOrNull)
        assertNotNull(res["playbackTracking"])
        assertNotNull(res["streamingData"])
    }

    @Test
    fun `resolvePlaybackTracking falls back to TVHTML5 on WEB_REMIX UNPLAYABLE and preserves original error when TVHTML5 also fails`() = runBlocking {
        var tvOk = true
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val body = if (url.startsWith("https://music.youtube.com/")) {
                    """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"Sign in to confirm you're not a bot"}}"""
                } else if (tvOk) {
                    """
                    {
                      "playabilityStatus": {"status": "OK"},
                      "playbackTracking": {
                        "videostatsPlaybackUrl": {"baseUrl": "https://s.youtube.com/api/stats/playback?src=tv"},
                        "videostatsWatchtimeUrl": {"baseUrl": "https://s.youtube.com/api/stats/watchtime?src=tv"}
                      }
                    }
                    """.trimIndent()
                } else {
                    """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"private video"}}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; SID=xyz" },
            nowSeconds = { 1_700_000_000L },
        )

        val rescued = api.resolvePlaybackTracking("dQw4w9WgXcQ", "cpn-1", authUser = "0")
        assertEquals(InnerTube.PlayerTrackingStatus.OK, rescued.status)
        assertEquals("https://s.youtube.com/api/stats/playback?src=tv", rescued.playbackUrl)

        api.clearTrackingCache()
        tvOk = false
        val failed = api.resolvePlaybackTracking("dQw4w9WgXcQ", "cpn-2", authUser = "0")
        assertEquals(InnerTube.PlayerTrackingStatus.PLAYABILITY_ERROR, failed.status)
        assertEquals("bot_check", failed.playabilityReason)
    }
}
