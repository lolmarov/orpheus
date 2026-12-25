package app.myspoti.ytmusic

import app.myspoti.web.PageHost
import app.myspoti.web.SessionCookies
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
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

class YtmBootstrapHttpTest {

    @Test
    fun `parseYtcfgHtml extracts nested ytcfg objects and single-pair STS`() {
        val html = """
            <!doctype html><html><head><script>
            ytcfg.set({"LOGGED_IN":true,"INNERTUBE_CLIENT_VERSION":"1.20261201.01.00","HL":"ru","GL":"de","SESSION_INDEX":"2","DELEGATED_SESSION_ID":"10987654321","DATASYNC_ID":"sync123||extra","VISITOR_DATA":"CgtVisData","NESTED":{"a":{"b":"}brace{"}}});
            ytcfg.set("STS", 20455);
            </script></head><body></body></html>
        """.trimIndent()
        val cfg = YtmBootstrapHttp.parseYtcfgHtml(html, fetchedAtMs = 1234L)
        assertNotNull(cfg)
        assertTrue(cfg!!.signedIn)
        assertEquals("1.20261201.01.00", cfg.clientVersion)
        assertEquals("ru", cfg.hl)
        assertEquals("DE", cfg.gl)
        assertEquals("2", cfg.authUser)
        assertEquals("10987654321", cfg.delegatedSessionId)
        assertEquals("sync123||extra", cfg.dataSyncId)
        assertEquals("CgtVisData", cfg.visitorData)
        assertEquals(20455L, cfg.signatureTimestamp)
        assertEquals(1234L, cfg.fetchedAtMs)
        assertEquals("10987654321", cfg.poTokenSessionIdentifier)

        // Priority fallback: dataSyncId prefix before visitorData.
        assertEquals("sync123", cfg.copy(delegatedSessionId = null).poTokenSessionIdentifier)
        assertEquals("CgtVisData", cfg.copy(delegatedSessionId = null, dataSyncId = null).poTokenSessionIdentifier)
    }

    @Test
    fun `parseYtcfgHtml returns null for empty invalid or non-ytm html`() {
        assertNull(YtmBootstrapHttp.parseYtcfgHtml(""))
        assertNull(YtmBootstrapHttp.parseYtcfgHtml("<html><body>no config</body></html>"))
        assertNull(YtmBootstrapHttp.parseYtcfgHtml("""<script>ytcfg.set({"UNRELATED":123});</script>"""))
        assertNull(YtmBootstrapHttp.parseYtcfgHtml("""<script>ytcfg.set({broken json</script>"""))
    }

    @Test
    fun `getOrFetch caches by TTL and refreshes on force or invalidate`() = runBlocking {
        var now = 1_000L
        var calls = 0
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls++
                val body = """<script>ytcfg.set({"LOGGED_IN":true,"INNERTUBE_CLIENT_VERSION":"1.0.$calls","SESSION_INDEX":$calls,"STS":2000$calls});</script>"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()
        val bootstrap = YtmBootstrapHttp(
            http = http,
            cookies = { "SAPISID=abc" },
            ttlMs = 10_000L,
            clockMs = { now },
        )

        val first = bootstrap.getOrFetch()
        assertEquals("1.0.1", first?.clientVersion)
        assertEquals("1", first?.authUser)
        assertEquals(20001L, first?.signatureTimestamp)
        assertEquals(1, calls)

        // Within TTL -> cache hit.
        now = 5_000L
        val cached = bootstrap.getOrFetch()
        assertEquals("1.0.1", cached?.clientVersion)
        assertEquals(1, calls)

        // Force refresh -> refetches.
        val forced = bootstrap.getOrFetch(force = true)
        assertEquals("1.0.2", forced?.clientVersion)
        assertEquals(2, calls)

        // TTL expired -> refetches.
        now = 20_000L
        val expired = bootstrap.getOrFetch()
        assertEquals("1.0.3", expired?.clientVersion)
        assertEquals(3, calls)

        // Invalidate -> clears immediately and refetches.
        bootstrap.invalidate()
        assertNull(bootstrap.current)
        val afterInv = bootstrap.getOrFetch()
        assertEquals("1.0.4", afterInv?.clientVersion)
        assertEquals(4, calls)
    }

    @Test
    fun `invalidate discards stale in-flight bootstrap response`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                started.complete(Unit)
                runBlocking { gate.await() }
                val body = """<script>ytcfg.set({"LOGGED_IN":true,"INNERTUBE_CLIENT_VERSION":"1.0.stale","SESSION_INDEX":"2"});</script>"""
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("text/html".toMediaType()))
                    .build()
            }
            .build()
        val bootstrap = YtmBootstrapHttp(http = http, cookies = { "SAPISID=old" })

        val fetchJob = async(Dispatchers.IO) { bootstrap.getOrFetch() }
        started.await()
        bootstrap.invalidate()
        gate.complete(Unit)

        assertNull(fetchJob.await())
        assertNull(bootstrap.current)
    }

    @Test
    fun `YtmAccount wires bootstrap metadata into InnerTube headers without touching hidden PageHost`() = runBlocking {
        var navigations = 0
        var evaluations = 0
        val seenHeaders = mutableMapOf<String, String?>()
        val http = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val body = if (req.url.encodedPath == "/") {
                    """<script>ytcfg.set({"LOGGED_IN":true,"INNERTUBE_CLIENT_VERSION":"1.20261225.00.00","HL":"ru","GL":"US","SESSION_INDEX":"1","DELEGATED_SESSION_ID":"brand-42","VISITOR_DATA":"vis-99","STS":20500});</script>"""
                } else {
                    seenHeaders["clientVersion"] = req.header("X-YouTube-Client-Version")
                    seenHeaders["authUser"] = req.header("X-Goog-AuthUser")
                    seenHeaders["pageId"] = req.header("X-Goog-PageId")
                    seenHeaders["visitor"] = req.header("X-Goog-Visitor-Id")
                    """{"contents":{}}"""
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

        val fakeHost = object : PageHost {
            override val messages: Flow<String> = emptyFlow()
            override val loads: Flow<String> = emptyFlow()
            override suspend fun evaluate(script: String) { evaluations++ }
            override suspend fun navigate(url: String) { navigations++ }
        }
        val fakeCookies = object : SessionCookies {
            override suspend fun header(url: String): String = "SAPISID=test123; SID=s1"
            override suspend fun clear() = Unit
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val account = YtmAccount(fakeHost, fakeCookies, http, scope)
            val cfg = account.refreshBootstrap()
            assertNotNull(cfg)
            assertEquals("1", account.effectiveAuthUser)
            assertEquals(20500L, account.effectiveSignatureTimestamp)
            assertEquals("brand-42", account.poTokenSessionIdentifier)

            account.api.browse("FEmusic_home")
            assertEquals("1.20261225.00.00", seenHeaders["clientVersion"])
            assertEquals("1", seenHeaders["authUser"])
            assertEquals("brand-42", seenHeaders["pageId"])
            assertEquals("vis-99", seenHeaders["visitor"])
            assertEquals(0, navigations)
            assertEquals(0, evaluations)

            // Sign-out without ever opening the hidden WebView must NOT navigate it.
            account.signOut()
            assertEquals(0, navigations)
            assertFalse(account.signedIn.value)
            assertNull(account.bootstrap.current)
        } finally {
            scope.cancel()
        }
    }
}
