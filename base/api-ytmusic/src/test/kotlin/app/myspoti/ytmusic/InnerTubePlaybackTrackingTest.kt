package app.myspoti.ytmusic

import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class InnerTubePlaybackTrackingTest {

    @Test
    fun `validates tracking hosts strictly as https youtube without credentials`() {
        assertTrue(InnerTube.isSafeTrackingUrl("https://s.youtube.com/api/stats/playback"))
        assertTrue(InnerTube.isSafeTrackingUrl("https://youtube.com/api/stats/watchtime"))
        assertFalse(InnerTube.isSafeTrackingUrl("http://s.youtube.com/api/stats/playback"))
        assertFalse(InnerTube.isSafeTrackingUrl("https://evil.example.com/api/stats/playback"))
        assertFalse(InnerTube.isSafeTrackingUrl("https://youtube.com.evil.com/api/stats/playback"))
        assertFalse(InnerTube.isSafeTrackingUrl("https://user:pass@s.youtube.com/api/stats/playback"))
        assertFalse(InnerTube.isSafeTrackingUrl("https://youtube.com@evil.com/api/stats/playback"))
    }

    @Test
    fun `parses valid playbackTracking URLs and rejects unsafe hosts`() {
        val validJson = Json.parseToJsonElement(
            """
            {
              "playbackTracking": {
                "videostatsPlaybackUrl": { "baseUrl": "https://s.youtube.com/api/stats/playback?cl=123" },
                "videostatsWatchtimeUrl": { "baseUrl": "https://s.youtube.com/api/stats/watchtime?cl=123" }
              }
            }
            """.trimIndent()
        ).jsonObject
        val parsed = InnerTube.parsePlaybackTracking(validJson)
        assertNotNull(parsed)
        assertEquals("https://s.youtube.com/api/stats/playback?cl=123", parsed!!.playbackUrl)
        assertEquals("https://s.youtube.com/api/stats/watchtime?cl=123", parsed.watchtimeUrl)

        val evilJson = Json.parseToJsonElement(
            """
            {
              "playbackTracking": {
                "videostatsPlaybackUrl": { "baseUrl": "https://evil.example/stats/playback" },
                "videostatsWatchtimeUrl": { "baseUrl": "https://s.youtube.com/api/stats/watchtime" }
              }
            }
            """.trimIndent()
        ).jsonObject
        assertNull(InnerTube.parsePlaybackTracking(evilJson))
    }

    @Test
    fun `sanitizes authUser strictly to short non-negative channel index`() {
        assertEquals("0", InnerTube.sanitizeAuthUser(null))
        assertEquals("0", InnerTube.sanitizeAuthUser(""))
        assertEquals("0", InnerTube.sanitizeAuthUser("-1"))
        assertEquals("0", InnerTube.sanitizeAuthUser("1; evil"))
        assertEquals("0", InnerTube.sanitizeAuthUser("123"))
        assertEquals("0", InnerTube.sanitizeAuthUser("0"))
        assertEquals("1", InnerTube.sanitizeAuthUser(" 1 "))
        assertEquals("12", InnerTube.sanitizeAuthUser("12"))
    }

    @Test
    fun `classifies http tracking status codes accurately`() {
        assertEquals(InnerTube.TrackingPingStatus.ACKED, InnerTube.classifyTrackingHttpStatus(200).status)
        assertEquals(InnerTube.TrackingPingStatus.ACKED, InnerTube.classifyTrackingHttpStatus(204).status)
        assertEquals(InnerTube.TrackingPingStatus.AUTH_REJECTED, InnerTube.classifyTrackingHttpStatus(401).status)
        assertEquals(InnerTube.TrackingPingStatus.AUTH_REJECTED, InnerTube.classifyTrackingHttpStatus(403).status)
        assertEquals(InnerTube.TrackingPingStatus.RATE_LIMITED, InnerTube.classifyTrackingHttpStatus(429).status)
        assertEquals(InnerTube.TrackingPingStatus.CLIENT_REJECTED, InnerTube.classifyTrackingHttpStatus(404).status)
        val s503 = InnerTube.classifyTrackingHttpStatus(503)
        assertEquals(InnerTube.TrackingPingStatus.SERVER_UNKNOWN, s503.status)
        assertTrue(s503.isAmbiguous)
    }

    @Test
    fun `sendTrackingPingResult sends X-Goog-AuthUser and preserves status and IO errors`() = runBlocking {
        val seenAuthUsers = mutableListOf<String?>()
        var nextCode = 204
        var throwIo = false

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                seenAuthUsers += chain.request().header("X-Goog-AuthUser")
                if (throwIo) throw IOException("simulated timeout")
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(nextCode)
                    .message("test")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val yt = InnerTube(
            http = client,
            cookies = { "SAPISID=abc123; SID=xyz" },
            nowSeconds = { 1_700_000_000L },
        )

        val ack = yt.sendTrackingPingResult("https://s.youtube.com/api/stats/playback", mapOf("cpn" to "c1"), authUser = "2")
        assertEquals(InnerTube.TrackingPingStatus.ACKED, ack.status)
        assertEquals(204, ack.httpCode)
        assertEquals("2", seenAuthUsers.last())

        nextCode = 403
        val authErr = yt.sendTrackingPingResult("https://s.youtube.com/api/stats/watchtime", mapOf("cpn" to "c1"), authUser = "1")
        assertEquals(InnerTube.TrackingPingStatus.AUTH_REJECTED, authErr.status)
        assertEquals(403, authErr.httpCode)
        assertEquals("1", seenAuthUsers.last())

        nextCode = 429
        assertEquals(
            InnerTube.TrackingPingStatus.RATE_LIMITED,
            yt.sendTrackingPingResult("https://s.youtube.com/api/stats/watchtime", mapOf("cpn" to "c1")).status,
        )

        nextCode = 502
        val ambiguous = yt.sendTrackingPingResult("https://s.youtube.com/api/stats/watchtime", mapOf("cpn" to "c1"))
        assertEquals(InnerTube.TrackingPingStatus.SERVER_UNKNOWN, ambiguous.status)
        assertTrue(ambiguous.isAmbiguous)

        throwIo = true
        val netErr = yt.sendTrackingPingResult("https://s.youtube.com/api/stats/watchtime", mapOf("cpn" to "c1"))
        assertEquals(InnerTube.TrackingPingStatus.NETWORK_UNKNOWN, netErr.status)
        assertTrue(netErr.isAmbiguous)

        val badUrl = yt.sendTrackingPingResult("https://evil.example/api/stats/playback", mapOf("cpn" to "c1"))
        assertEquals(InnerTube.TrackingPingStatus.INVALID_URL, badUrl.status)
        assertEquals(-1, badUrl.httpCode)
    }

    @Test
    fun `YtmAccount wires YtmPage SESSION_INDEX authUser into InnerTube headers for accounts 0 1 2`() = runBlocking {
        val seenAuthUsers = mutableListOf<String?>()
        val msgFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val fakeHost = object : PageHost {
            override val messages: Flow<String> = msgFlow
            override val loads: Flow<String> = emptyFlow()
            override suspend fun evaluate(script: String) = Unit
            override suspend fun navigate(url: String) = Unit
        }
        val fakeCookies = object : SessionCookies {
            override suspend fun header(url: String): String = "SAPISID=abc123; SID=xyz"
            override suspend fun clear() = Unit
        }
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                seenAuthUsers += chain.request().header("X-Goog-AuthUser")
                val isPlayer = chain.request().url.encodedPath.endsWith("/player")
                val body = if (isPlayer) {
                    """{"playbackTracking":{"videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback"},"videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime"}}}"""
                } else {
                    ""
                }
                val type = if (isPlayer) "application/json" else "text/plain"
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(if (isPlayer) 200 else 204)
                    .message("ok")
                    .body(body.toResponseBody(type.toMediaType()))
                    .build()
            }
            .build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val account = YtmAccount(fakeHost, fakeCookies, client, scope)
            assertNull(account.page.authUser)

            for (idx in listOf("0", "1", "2")) {
                msgFlow.emit("""{"type":"ready","page":0,"signedIn":true,"authUser":"$idx"}""")
                assertEquals(idx, account.page.authUser)
                val tr = account.api.playbackTracking("dQw4w9WgXcQ", "cpn-$idx")
                assertNotNull(tr)
                assertEquals(idx, seenAuthUsers.last())
                val ping = account.api.sendTrackingPingResult(tr!!.playbackUrl, mapOf("cpn" to "cpn-$idx"))
                assertEquals(InnerTube.TrackingPingStatus.ACKED, ping.status)
                assertEquals(idx, seenAuthUsers.last())
            }

            // Numeric SESSION_INDEX is handled cleanly.
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true,"authUser":2}""")
            assertEquals("2", account.page.authUser)

            // Malformed SESSION_INDEX sanitizes to "0".
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true,"authUser":"-1"}""")
            assertEquals("0", account.page.authUser)
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true,"authUser":"1;evil"}""")
            assertEquals("0", account.page.authUser)

            // Missing authUser / sign-out clearInfo falls back to "0".
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true}""")
            assertNull(account.page.authUser)
            account.api.sendTrackingPingResult("https://s.youtube.com/api/stats/playback", mapOf("cpn" to "cpn-def"))
            assertEquals("0", seenAuthUsers.last())

            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true,"authUser":"2"}""")
            assertEquals("2", account.page.authUser)
            account.bridge.clearInfo()
            assertNull(account.page.authUser)
            account.api.sendTrackingPingResult("https://s.youtube.com/api/stats/playback", mapOf("cpn" to "cpn-clr"))
            assertEquals("0", seenAuthUsers.last())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `YtmAccount ensureOpen resets latch on navigate failure and reloads after resetPageOpen`() = runBlocking {
        var navCount = 0
        var failNext = true
        val fakeHost = object : PageHost {
            override val messages: Flow<String> = emptyFlow()
            override val loads: Flow<String> = emptyFlow()
            override suspend fun evaluate(script: String) = Unit
            override suspend fun navigate(url: String) {
                navCount++
                if (failNext) {
                    failNext = false
                    throw IllegalStateException("webview busy")
                }
            }
        }
        val fakeCookies = object : SessionCookies {
            override suspend fun header(url: String): String = ""
            override suspend fun clear() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val account = YtmAccount(fakeHost, fakeCookies, OkHttpClient(), scope)
            val err = runCatching { account.ensureOpen() }.exceptionOrNull()
            assertTrue(err is IllegalStateException)
            assertEquals(1, navCount)

            // Retry after failure must navigate again (latch was cleared in catch).
            account.ensureOpen()
            assertEquals(2, navCount)

            // Subsequent call in same session is idempotent.
            account.ensureOpen()
            assertEquals(2, navCount)

            // Account switch resets latch so next ensureOpen reloads with new cookies.
            account.resetPageOpen()
            account.ensureOpen()
            assertEquals(3, navCount)
        } finally {
            scope.cancel()
        }
    }
}
