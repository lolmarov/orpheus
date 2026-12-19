package com.music.spotui.ui.screens

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okio.Buffer
import okio.Timeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.reflect.KClass

class GatewayPairingTest {
    // Fixtures only; none of these values is a real server, code or token.
    private val pairCode = "fixturePairCode_1234"
    private val link = "https://music.tailnet.ts.net/prefix#$pairCode"
    private val token = "A".repeat(43)
    private val claimFixture = """{"device_token":"$token"}"""

    private fun validTarget(raw: String = link): PairingTarget =
        (GatewayPairing.parse(raw) as PairingInput.Valid).target

    @Test fun parsesCombinedAndSeparatePairingFixtures() {
        val combined = validTarget()
        assertEquals("https://music.tailnet.ts.net/prefix", combined.baseUrl)
        assertEquals("https://music.tailnet.ts.net/prefix/v1/pair/claim", combined.claimUrl)
        assertEquals(pairCode, combined.code)
        assertFalse(combined.toString().contains(pairCode))

        val separate = validTarget("https://music.tailnet.ts.net/prefix\n$pairCode")
        assertEquals(combined.claimUrl, separate.claimUrl)
        assertEquals(combined.code, separate.code)

        assertEquals(
            "https://music.tailnet.ts.net/prefix",
            validTarget("https://Music.Tailnet.TS.NET:443/prefix/#$pairCode").baseUrl,
        )
        assertEquals("https://host.ts.net", validTarget("https://host.ts.net#$pairCode").baseUrl)

        val production = validTarget("https://music.tailnet.ts.net:10000#abcdefghijkl")
        assertEquals("https://music.tailnet.ts.net:10000", production.baseUrl)
        assertEquals("https://music.tailnet.ts.net:10000/v1/pair/claim", production.claimUrl)
        assertEquals("abcdefghijkl", production.code)
        assertEquals(
            "https://music.tailnet.ts.net:10000/prefix/v1/pair/claim",
            validTarget("https://Music.Tailnet.TS.NET:10000/prefix/#$pairCode").claimUrl,
        )
    }

    @Test fun rejectsOwnerAndDjPortsAndMalformedPorts() {
        listOf(
            "https://music.tailnet.ts.net:9443/prefix#$pairCode",
            "https://music.tailnet.ts.net:8443/prefix#$pairCode",
            "https://music.tailnet.ts.net:10001/prefix#$pairCode",
            "https://music.tailnet.ts.net:010000/prefix#$pairCode",
            "https://music.tailnet.ts.net:10000:10000/prefix#$pairCode",
            "https://music.tailnet.ts.net:abc/prefix#$pairCode",
        ).forEach { raw ->
            val result = GatewayPairing.parse(raw)
            assertTrue("Expected invalid port fixture: $raw", result is PairingInput.Invalid && result.reason == PairingError.URL)
        }
    }

    @Test fun rejectsUnsafeUrlsAndBadCodesWithoutEchoingInput() {
        val unsafe = listOf(
            "http://music.tailnet.ts.net/prefix#$pairCode",
            "https://music.tailnet.ts.net.evil.com/prefix#$pairCode",
            "https://ts.net/prefix#$pairCode",
            "https://-bad.ts.net/prefix#$pairCode",
            "https://music.tailnet.ts.net:8443/prefix#$pairCode",
            "https://user:pass@music.tailnet.ts.net/prefix#$pairCode",
            "https://music.tailnet.ts.net/prefix?x=1#$pairCode",
            "https://music.tailnet.ts.net/../secret#$pairCode",
            "https://music.tailnet.ts.net/prefix/%2e%2e/secret#$pairCode",
            "https://music.tailnet.ts.net//prefix#$pairCode",
            "https://music.tailnet.ts.net/prefix\\evil#$pairCode",
            "$link#extra",
        )
        unsafe.forEach { raw ->
            val result = GatewayPairing.parse(raw)
            assertTrue("Expected invalid URL fixture: $raw", result is PairingInput.Invalid && result.reason == PairingError.URL)
        }
        val missingCode = GatewayPairing.parse("https://music.tailnet.ts.net/prefix")
        assertTrue(missingCode is PairingInput.Invalid && missingCode.reason == PairingError.CODE)

        val badCodes = listOf(
            "A".repeat(11),
            "A".repeat(65),
            "bad+code/with=chars",
        )
        badCodes.forEach { code ->
            val raw = "https://music.tailnet.ts.net/prefix#$code"
            val result = GatewayPairing.parse(raw)
            assertTrue("Expected invalid code fixture", result is PairingInput.Invalid && result.reason == PairingError.CODE)
            assertFalse(result.toString().contains(code))
        }

        val leaked = GatewayPairing.parse("https://bad.example/prefix#fixtureSecretCode_1234")
        assertTrue(leaked is PairingInput.Invalid)
        assertFalse(leaked.toString().contains("fixtureSecretCode_1234"))
        assertEquals(PairingError.EMPTY, (GatewayPairing.parse("  \n ") as PairingInput.Invalid).reason)
    }

    @Test fun parsesValidClaimResponseFixtureAndRejectsMalformedOnes() {
        assertEquals(token, GatewayPairing.parseClaimResponse(claimFixture))
        assertEquals(token, GatewayPairing.parseClaimResponse("""{"device_token":"$token","ignored":true}"""))
        assertEquals("A".repeat(41) + "-_", GatewayPairing.parseClaimResponse("""{"device_token":"${"A".repeat(41)}-_"}"""))

        listOf(
            """{"device_token":"${"A".repeat(42)}"}""",
            """{"device_token":"${"A".repeat(44)}"}""",
            """{"device_token":"${"A".repeat(42)}+"}""",
            """{"device_token":"${"A".repeat(42)}="}""",
            """{"device_token":123}""",
            """{"device_token":null}""",
            """{"token":"$token"}""",
            "[]",
            "not json",
            "",
            """{"device_token":"$token","pad":"${"x".repeat(4096)}"}""",
        ).forEach { body -> assertNull("Expected malformed fixture to fail", GatewayPairing.parseClaimResponse(body)) }
    }

    @Test fun claimPostsOnlyPairCodeToValidatedEndpointAndFailsCleanly(): Unit = runBlocking {
        val forgedFactory = FakeFactory()
        val forged = PairingTarget("https://evil.example", "https://evil.example/v1/pair/claim", pairCode)
        assertNull(GatewayPairing.claim(forged, forgedFactory))
        assertEquals(0, forgedFactory.call.enqueues.get())
        assertTrue(forged.toString().let { !it.contains(pairCode) && !it.contains("evil.example") })

        val factory = FakeFactory()
        val target = validTarget()
        val job = async(Dispatchers.Default) { GatewayPairing.claim(target, factory) }
        assertTrue(factory.call.enqueued.await(2, TimeUnit.SECONDS))

        val request = factory.call.request()
        assertEquals("POST", request.method)
        assertEquals(target.claimUrl, request.url.toString())
        assertEquals("application/json; charset=utf-8", request.body?.contentType().toString())
        assertTrue(request.headers.none { it.first.equals("Authorization", true) || it.first.equals("Cookie", true) })
        val body = Buffer()
        request.body?.writeTo(body)
        assertEquals("""{"pair_code":"$pairCode"}""", body.readUtf8())

        factory.call.fail(IOException("fixture failure"))
        assertNull(job.await())
        assertEquals(1, factory.call.enqueues.get())
        assertEquals(0, factory.call.cancels.get())
    }

    @Test fun cancellingClaimCancelsInFlightCallOnceWithoutRetry(): Unit = runBlocking {
        val factory = FakeFactory()
        val job = launch(Dispatchers.Default) { GatewayPairing.claim(validTarget(), factory) }
        assertTrue(factory.call.enqueued.await(2, TimeUnit.SECONDS))
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(1, factory.call.enqueues.get())
        assertEquals(1, factory.call.cancels.get())
    }

    @Test fun dedicatedHttpClientHasNoRedirectsRetriesCookiesOrAddedInterceptors() {
        val client = GatewayPairing.http
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertFalse(client.retryOnConnectionFailure)
        assertEquals(CookieJar.NO_COOKIES, client.cookieJar)
        assertTrue(client.interceptors.isEmpty())
        assertTrue(client.networkInterceptors.isEmpty())
        assertTrue(client.callTimeoutMillis in 1..30_000)
        assertTrue(client.connectTimeoutMillis in 1..30_000)
        assertTrue(client.readTimeoutMillis in 1..30_000)
        assertTrue(client.writeTimeoutMillis in 1..30_000)
    }

    @Test fun publicAutoGatewayUrlValidatorRejectsHttpPrivateIpsTailscaleIpsAndPort9443() {
        val valid = listOf(
            "https://sources.example.com",
            "https://sources.example.com/",
            "https://sources.example.com:443/api",
            "https://sources.example.com:10000/v1",
            "https://music.example.ts.net",
        )
        valid.forEach { url ->
            assertTrue("Expected valid public gateway URL: $url", com.music.spotui.extensions.GatewayAuthClient.validatePublicGatewayUrl(url) != null)
        }
        val invalid = listOf(
            "",
            "http://sources.example.com",
            "https://sources.example.com:9443",
            "https://127.0.0.1",
            "https://localhost",
            "https://10.0.0.5",
            "https://172.16.0.10",
            "https://192.168.1.50",
            "https://100.64.0.1",
            "https://100.127.255.254",
            "https://[::1]",
            "https://user:pass@sources.example.com",
            "https://sources.example.com?token=abc",
            "https://sources.example.com#frag",
            "https://sources.example.com/../secret",
            "https://service.local",
            "https://127.1",
            "https://10.1",
            "https://0x7f.0.0.1",
            "https://0177.0.0.1",
            "https://127.0.0.1.",
            "https://localhost.",
            "https://srv.local.",
            "https://sources.example.com:",
            "https://sources.example.com/\"quote",
        )
        invalid.forEach { url ->
            assertNull("Expected rejected gateway URL: $url", com.music.spotui.extensions.GatewayAuthClient.validatePublicGatewayUrl(url))
        }
    }

    private class FakeFactory : Call.Factory {
        val call = FakeCall()
        override fun newCall(request: Request): Call = call.also { it.captured = request }
    }

    private class FakeCall : Call {
        val enqueued = CountDownLatch(1)
        val enqueues = AtomicInteger()
        val cancels = AtomicInteger()
        private val delivered = AtomicBoolean()
        private val cancelledFlag = AtomicBoolean()
        @Volatile private var callback: Callback? = null
        @Volatile var captured: Request = Request.Builder().url("https://fixture.ts.net/").build()

        override fun request() = captured
        override fun enqueue(responseCallback: Callback) {
            callback = responseCallback
            enqueues.incrementAndGet()
            enqueued.countDown()
        }

        override fun execute(): Response = error("Fake transport only supports enqueue")
        override fun cancel() {
            cancels.incrementAndGet()
            cancelledFlag.set(true)
            if (delivered.compareAndSet(false, true)) callback?.onFailure(this, IOException("cancelled"))
        }

        override fun isExecuted() = enqueues.get() > 0
        override fun isCanceled() = cancelledFlag.get()
        override fun timeout() = Timeout()
        public override fun clone(): Call = FakeCall()
        override fun addEventListener(eventListener: EventListener) = Unit
        override fun <T : Any> tag(type: KClass<T>): T? = tag(type.java)
        override fun <T> tag(type: Class<out T>): T? = null
        override fun <T : Any> tag(type: KClass<T>, computeIfAbsent: () -> T): T = computeIfAbsent()
        override fun <T : Any> tag(type: Class<T>, computeIfAbsent: () -> T): T = computeIfAbsent()

        fun fail(failure: IOException) {
            if (delivered.compareAndSet(false, true)) callback!!.onFailure(this, failure)
        }
    }
}
