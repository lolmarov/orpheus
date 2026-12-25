package app.myspoti.ytmusic

import app.myspoti.web.PageBridge
import app.myspoti.web.PageHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class YtmPageFetchPlayerTest {

    @Test
    fun `fetchAuthenticatedPlayer sends fetchPlayer RPC when signed in and returns null when signed out or unready`() = runBlocking {
        val msgFlow = MutableSharedFlow<String>(extraBufferCapacity = 8)
        val evaluated = mutableListOf<String>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val host = object : PageHost {
            override val messages: Flow<String> = msgFlow
            override val loads: Flow<String> = emptyFlow()
            override suspend fun evaluate(script: String) {
                evaluated += script
                val callMatch = Regex("""MyspotiPage\.call\((\d+),\s*"fetchPlayer"""").find(script)
                if (callMatch != null) {
                    val id = callMatch.groupValues[1]
                    msgFlow.emit("""{"type":"result","id":$id,"ok":true,"value":{"client":"WEB_REMIX","playabilityStatus":{"status":"OK"}}}""")
                }
            }
            override suspend fun navigate(url: String) = Unit
        }

        try {
            val bridge = PageBridge(host, YtmPage.SCRIPT, scope)
            val page = YtmPage(bridge)

            // Not ready -> null without calling evaluate.
            assertNull(page.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-1"))
            assertTrue(evaluated.isEmpty())

            // Ready but signed out -> null.
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":false}""")
            assertNull(page.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-1"))
            assertTrue(evaluated.isEmpty())

            // Signed in and ready -> invokes fetchPlayer with videoId, cpn, sts.
            msgFlow.emit("""{"type":"ready","page":0,"signedIn":true}""")
            val res = page.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-2", sts = 20050L)
            assertNotNull(res)
            assertEquals(1, evaluated.size)
            assertTrue(evaluated[0].contains(""""videoId":"dQw4w9WgXcQ""""))
            assertTrue(evaluated[0].contains(""""cpn":"cpn-2""""))
            assertTrue(evaluated[0].contains(""""sts":20050"""))

            // Invalid videoId -> rejected before calling bridge.
            assertNull(page.fetchAuthenticatedPlayer("bad-id", "cpn-3"))
            assertEquals(1, evaluated.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `ytm-page script reads window __mspPageGen dynamically, reports dataSyncId, and attaches poToken`() {
        val script = YtmPage.SCRIPT
        assertTrue(!script.contains("const gen = window.__mspPageGen;"), "must not capture stale page gen in closure")
        assertTrue(script.contains("page: window.__mspPageGen"), "announce must read live window.__mspPageGen")
        assertTrue(script.contains("dataSyncId: cfg('DATASYNC_ID')"), "announce must expose DATASYNC_ID")
        assertTrue(script.contains("body.serviceIntegrityDimensions = { poToken }"), "fetchPlayer must attach poToken when passed")
        assertTrue(!script.contains("TVHTML5"), "must not send cross-origin TVHTML5 to music.youtube.com")
        assertTrue(script.contains("'X-Goog-Api-Format-Version': '2'"), "must send API format version 2")
        assertTrue(script.contains("drmFamilies"), "must filter DRM formats")
    }

    @Test
    fun `InnerTube fetchAuthenticatedPlayer tries WEB_REMIX first when poToken is present`() = runBlocking {
        val seen = mutableListOf<Triple<String, String?, String?>>()
        val http = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                seen += Triple(req.url.toString(), req.header("X-YouTube-Client-Name"), buf.readUtf8())
                val body = """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"https://rr1.googlevideo.com/videoplayback?a=2"}]}}"""
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, body))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; __Secure-1PAPISID=p1; __Secure-3PAPISID=p3" },
            youtubeCookies = { "CONSENT=YES+1; YSC=xyz" },
            nowSeconds = { 1700000000L },
        )
        val res = api.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-test", sts = 20050L, poToken = "pot123")
        assertNotNull(res)
        assertEquals("WEB_REMIX", (res!!["client"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
        assertEquals(1, seen.size)
        assertTrue(seen[0].first.startsWith("https://music.youtube.com/youtubei/v1/player"))
        assertEquals("67", seen[0].second)
        assertTrue(seen[0].third!!.contains(""""serviceIntegrityDimensions":{"poToken":"pot123"}"""))
    }

    @Test
    fun `InnerTube fetchAuthenticatedPlayer falls back on cookie without SAPISID and skips DRM`() = runBlocking {
        val seen = mutableListOf<Triple<String, String?, String?>>()
        val http = okhttp3.OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                seen += Triple(url, req.header("X-YouTube-Client-Name"), req.header("Authorization"))
                val body = if (url.startsWith("https://www.youtube.com/")) {
                    """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[{"itag":140,"mimeType":"audio/mp4; codecs=\"mp4a.40.2\"","drmFamilies":["WIDEVINE"],"url":"https://rr1.googlevideo.com/videoplayback?a=1"}]}}"""
                } else {
                    """{"playabilityStatus":{"status":"OK"},"videoDetails":{"videoId":"dQw4w9WgXcQ"},"streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"https://rr1.googlevideo.com/videoplayback?a=2"}]}}"""
                }
                okhttp3.Response.Builder()
                    .request(req)
                    .protocol(okhttp3.Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(okhttp3.ResponseBody.create(null, body))
                    .build()
            }
            .build()
        val api = InnerTube(
            http = http,
            cookies = { "SAPISID=abc123; __Secure-1PAPISID=p1; __Secure-3PAPISID=p3" },
            youtubeCookies = { "CONSENT=YES+1; YSC=xyz" },
            nowSeconds = { 1700000000L },
        )
        val res = api.fetchAuthenticatedPlayer("dQw4w9WgXcQ", "cpn-test", sts = 20050L)
        assertNotNull(res)
        assertEquals("WEB_REMIX", (res!!["client"] as? kotlinx.serialization.json.JsonPrimitive)?.content)
        assertEquals(2, seen.size)
        assertTrue(seen[0].first.startsWith("https://www.youtube.com/youtubei/v1/player"))
        assertEquals("7", seen[0].second)
        assertEquals(Ytm.authorizationHeader("SAPISID=abc123; __Secure-1PAPISID=p1; __Secure-3PAPISID=p3", 1700000000L, "https://www.youtube.com"), seen[0].third)
        assertTrue(seen[1].first.startsWith("https://music.youtube.com/youtubei/v1/player"))
        assertEquals("67", seen[1].second)
        assertEquals(Ytm.authorizationHeader("SAPISID=abc123; __Secure-1PAPISID=p1; __Secure-3PAPISID=p3", 1700000000L, Ytm.ORIGIN), seen[1].third)
    }
}
