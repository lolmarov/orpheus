package com.music.spotui.ai

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ListenBrainzGatewayClientTest {
    @Test
    fun lookupOnlyEnrichesExactMatchesOnLaterPassWithoutBlockingPlayback() = runBlocking {
        val mbid = "11111111-1111-1111-1111-111111111111"
        val transport = FakeTransport { req ->
            when {
                req.url.endsWith("/session") -> GatewayHttpResponse(200, """{"access_token":"tok_abcdefghijklmnopqrstuvwxyz012345","expires_in":3600}""")
                req.url.endsWith("/lookup") -> GatewayHttpResponse(200, """{"recording_mbid":"$mbid","recording_name":"DARE","artist_credit_name":"Gorillaz","release_name":"Demon Days"}""")
                else -> GatewayHttpResponse(200, """{"items":[{"recording_mbid":"$mbid","total_user_count":51}]}""")
            }
        }
        val engine = AiDjEngine(tasteMemory = TasteMemory(), prefetchScope = this,
            listenBrainzClient = ListenBrainzGatewayClient("https://dj.example.org", transport))
        val song = CandidateTrack("one", "spotify:track:one", "DARE", "Gorillaz", "Demon Days",
            service = com.music.spotui.data.repository.ServiceSource.SPOTIFY, playUrl = "play:one")
        val tracks = listOf(song, song.copy(id = "two", title = "DARE (live)"))
        assertEquals(tracks, engine.enrichWithListenBrainzIfEnabled(tracks, true))
        assertEquals(tracks, engine.enrichWithListenBrainzIfEnabled(tracks, false))
        assertTrue("network must not be awaited before playback", transport.requests.isEmpty())
        kotlinx.coroutines.yield()
        val enriched = engine.enrichWithListenBrainzIfEnabled(tracks, false)
        assertEquals(PopularitySource.LISTENBRAINZ, enriched.first().popularitySource)
        assertNull(enriched.last().popularitySignal)
        assertEquals(tracks, engine.enrichWithListenBrainzIfEnabled(tracks, true))
    }

    @Test
    fun rejectsNonPublicGatewayDestinations() {
        for (host in listOf("localhost", "localhost.", "10.1.2.3", "172.20.1.2", "192.168.10.20",
            "127.1", "2130706433", "169.254.1.1", "100.100.100.100", "[::1]", "[fd00::1]", "device.local")) {
            assertNull(host, ListenBrainzGatewayClient.validateHttpsBaseUrl("https://$host"))
        }
        assertEquals("https://dj.example.org:8443", ListenBrainzGatewayClient.validateHttpsBaseUrl("https://dj.example.org:8443/"))
    }

    private class FakeTransport(
        private val handler: (req: GatewayHttpRequest) -> GatewayHttpResponse,
    ) : ListenBrainzHttpTransport {
        val requests = mutableListOf<GatewayHttpRequest>()
        val calls = AtomicInteger(0)

        override suspend fun execute(request: GatewayHttpRequest): GatewayHttpResponse {
            calls.incrementAndGet()
            synchronized(requests) { requests += request }
            return handler(request)
        }
    }

    @Test
    fun `disabled by default when baseUrl is empty or non-HTTPS`() = runBlocking {
        val transport = FakeTransport { GatewayHttpResponse(200, """{"ok":true}""") }

        val disabledDefault = ListenBrainzGatewayClient.disabled()
        assertFalse(disabledDefault.isEnabled)
        assertTrue(disabledDefault.fetchPopularity(listOf("11111111-1111-1111-1111-111111111111")).isEmpty())
        assertNull(disabledDefault.lookupRecording("Taku Iwasaki", "Fiery"))

        val emptyUrl = ListenBrainzGatewayClient(baseUrl = "   ", transport = transport)
        assertFalse(emptyUrl.isEnabled)
        assertTrue(emptyUrl.fetchPopularity(listOf("11111111-1111-1111-1111-111111111111")).isEmpty())

        val plainHttp = ListenBrainzGatewayClient(baseUrl = "http://example.test:8443", transport = transport)
        assertFalse(plainHttp.isEnabled)
        assertTrue(plainHttp.fetchPopularity(listOf("11111111-1111-1111-1111-111111111111")).isEmpty())

        assertEquals("Disabled/non-HTTPS clients must make zero network calls", 0, transport.calls.get())
    }

    @Test
    fun `default OkHttp client strictly disables redirects and uses short timeouts`() {
        val client = ListenBrainzGatewayClient.defaultHttpClient()
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertTrue(client.connectTimeoutMillis in 1_000..10_000)
        assertTrue(client.readTimeoutMillis in 1_000..10_000)
    }

    @Test
    fun `concurrent requests deduplicate single POST v1 session call and keep token only in memory`() = runBlocking {
        val sessionCalls = AtomicInteger(0)
        val popularityCalls = AtomicInteger(0)
        val mbid1 = "11111111-2222-3333-4444-555555555555"
        val mbid2 = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

        val transport = FakeTransport { req ->
            when {
                req.url.endsWith("/v1/session") -> {
                    sessionCalls.incrementAndGet()
                    assertEquals("POST", req.method)
                    assertEquals("", req.body)
                    GatewayHttpResponse(200, """{"access_token":"tok_ephemeral_123456789012345678901234","expires_in":3600}""")
                }
                req.url.endsWith("/v1/popularity") -> {
                    popularityCalls.incrementAndGet()
                    assertEquals("Bearer tok_ephemeral_123456789012345678901234", req.headers["Authorization"])
                    assertEquals("application/json", req.headers["Content-Type"])
                    GatewayHttpResponse(
                        200,
                        """
                        {
                          "items": [
                            {"recording_mbid":"$mbid1","total_user_count":51,"total_listen_count":420},
                            {"recording_mbid":"$mbid2","total_user_count":null,"total_listen_count":null}
                          ]
                        }
                        """.trimIndent(),
                    )
                }
                else -> GatewayHttpResponse(404, """{"error":"not_found"}""")
            }
        }

        val now = 1_700_000_000_000L
        val client = ListenBrainzGatewayClient(
            baseUrl = "https://dj.example.org:8443",
            transport = transport,
            clock = { now },
        )
        assertTrue(client.isEnabled)

        val results = (1..8).map {
            async { client.fetchPopularity(listOf(mbid1, mbid2)) }
        }.awaitAll()

        assertEquals("Concurrent session enrollment must deduplicate to 1 call", 1, sessionCalls.get())
        assertTrue(popularityCalls.get() >= 1)
        val first = results.first()
        assertEquals(51, first[mbid1]?.totalUserCount)
        assertEquals(420, first[mbid1]?.totalListenCount)
        // Missing value must remain null, NEVER coerced to 0
        assertNotNull(first[mbid2])
        assertNull(first[mbid2]?.totalUserCount)
        assertNull(first[mbid2]?.totalListenCount)
    }

    @Test
    fun `retries at most once on 401 and fails silently if still unauthorized`() = runBlocking {
        val sessionCalls = AtomicInteger(0)
        val popCalls = AtomicInteger(0)
        val mbid = "11111111-2222-3333-4444-555555555555"

        val transport = FakeTransport { req ->
            when {
                req.url.endsWith("/v1/session") -> {
                    val n = sessionCalls.incrementAndGet()
                    GatewayHttpResponse(200, """{"access_token":"tok_${n}_abcdefghijklmnopqrstuvwxyz012345","expires_in":3600}""")
                }
                req.url.endsWith("/v1/popularity") -> {
                    val n = popCalls.incrementAndGet()
                    if (n == 1) {
                        GatewayHttpResponse(401, """{"error":"unauthorized"}""")
                    } else {
                        GatewayHttpResponse(200, """{"items":[{"recording_mbid":"$mbid","total_user_count":49,"total_listen_count":100}]}""")
                    }
                }
                else -> GatewayHttpResponse(404, "")
            }
        }

        val client = ListenBrainzGatewayClient(baseUrl = "https://dj.example.org:8443", transport = transport)
        val res = client.fetchPopularity(listOf(mbid))
        assertEquals(49, res[mbid]?.totalUserCount)
        assertEquals(2, sessionCalls.get())
        assertEquals(2, popCalls.get())

        // Always 401 -> stops after max 1 retry (2 attempts total), returns empty without throwing
        val always401Pop = AtomicInteger(0)
        val always401Session = AtomicInteger(0)
        val transport401 = FakeTransport { req ->
            if (req.url.endsWith("/v1/session")) {
                val n = always401Session.incrementAndGet()
                GatewayHttpResponse(200, """{"access_token":"bad_${n}_abcdefghijklmnopqrstuvwxyz012345","expires_in":3600}""")
            } else {
                always401Pop.incrementAndGet()
                GatewayHttpResponse(401, """{"error":"unauthorized"}""")
            }
        }
        val failingClient = ListenBrainzGatewayClient(baseUrl = "https://dj.example.org:8443", transport = transport401)
        assertTrue(failingClient.fetchPopularity(listOf(mbid)).isEmpty())
        assertEquals("Must retry at most once on 401", 2, always401Pop.get())
    }

    @Test
    fun `respects 429 Retry-After and falls back silently on 5xx, 503 lookup_unconfigured, and timeout`() = runBlocking {
        var now = 1_700_000_000_000L
        val mbid = "11111111-2222-3333-4444-555555555555"
        val popCalls = AtomicInteger(0)

        val transport = FakeTransport { req ->
            when {
                req.url.endsWith("/v1/session") ->
                    GatewayHttpResponse(200, """{"access_token":"tok_valid_abcdefghijklmnopqrstuvwxyz0123","expires_in":3600}""")
                req.url.endsWith("/v1/popularity") -> {
                    val n = popCalls.incrementAndGet()
                    if (n == 1) {
                        GatewayHttpResponse(429, """{"error":"shared_limit"}""", mapOf("Retry-After" to "30"))
                    } else {
                        GatewayHttpResponse(200, """{"items":[{"recording_mbid":"$mbid","total_user_count":15,"total_listen_count":40}]}""")
                    }
                }
                req.url.endsWith("/v1/lookup") ->
                    GatewayHttpResponse(503, """{"error":"lookup_unconfigured"}""")
                else -> GatewayHttpResponse(500, "")
            }
        }

        val client = ListenBrainzGatewayClient(
            baseUrl = "https://dj.example.org:8443",
            transport = transport,
            clock = { now },
        )

        // First call hits 429 with Retry-After: 30
        assertTrue(client.fetchPopularity(listOf(mbid)).isEmpty())
        assertEquals(1, popCalls.get())

        // Within 30s cooldown -> short-circuits locally with zero additional network calls
        now += 10_000L
        assertTrue(client.fetchPopularity(listOf(mbid)).isEmpty())
        assertEquals(1, popCalls.get())

        // After Retry-After expires -> succeeds
        now += 25_000L
        assertEquals(15, client.fetchPopularity(listOf(mbid))[mbid]?.totalUserCount)
        assertEquals(2, popCalls.get())

        // Lookup returning 503 lookup_unconfigured -> returns null silently
        assertNull(client.lookupRecording("Taku Iwasaki", "Fiery", "Gachiakuta"))

        // Network IOException / timeout -> returns empty/null silently without throwing
        val ioClient = ListenBrainzGatewayClient(
            baseUrl = "https://dj.example.org:8443",
            transport = FakeTransport { throw IOException("simulated timeout") },
            clock = { now },
        )
        assertTrue(ioClient.fetchPopularity(listOf(mbid)).isEmpty())
        assertNull(ioClient.lookupRecording("M83", "Midnight City"))
    }

    @Test
    fun `concurrent 401 retries reuse freshly rotated session token instead of minting duplicates`() = runBlocking {
        kotlinx.coroutines.withTimeout(5_000L) {
            val sessionCalls = AtomicInteger(0)
            val bothSawTok1 = kotlinx.coroutines.CompletableDeferred<Unit>()
            val hitsOnTok1 = AtomicInteger(0)
            val mbid = "11111111-2222-3333-4444-555555555555"

            val transport = object : ListenBrainzHttpTransport {
                override suspend fun execute(request: GatewayHttpRequest): GatewayHttpResponse {
                    if (request.url.endsWith("/v1/session")) {
                        val n = sessionCalls.incrementAndGet()
                        return GatewayHttpResponse(200, """{"access_token":"tok_${n}_abcdefghijklmnopqrstuvwxyz012345","expires_in":3600}""")
                    }
                    val auth = request.headers["Authorization"].orEmpty()
                    if (auth.contains("tok_1_")) {
                        val count = hitsOnTok1.incrementAndGet()
                        if (count == 2) bothSawTok1.complete(Unit)
                        bothSawTok1.await()
                        return GatewayHttpResponse(401, """{"error":"expired"}""")
                    }
                    return GatewayHttpResponse(
                        200,
                        """{"items":[{"recording_mbid":"$mbid","total_user_count":77,"total_listen_count":500}]}""",
                    )
                }
            }

            val client = ListenBrainzGatewayClient("https://dj.example.org:8443", transport = transport)
            val d1 = async { client.fetchPopularity(listOf(mbid)) }
            val d2 = async { client.fetchPopularity(listOf(mbid)) }
            val results = listOf(d1, d2).awaitAll()

            assertEquals(77, results[0][mbid]?.totalUserCount)
            assertEquals(77, results[1][mbid]?.totalUserCount)
            assertEquals("Concurrent 401 retries must share one refreshed session token (2 total session calls)", 2, sessionCalls.get())
        }
    }

    @Test
    fun `DjPopularity does not negatively cache transient 5xx or timeout failures for 10 minutes`() = runBlocking {
        val mbid = "22222222-2222-2222-2222-222222222222"
        var failNetwork = true
        var now = 1_700_000_000_000L
        val transport = FakeTransport { req ->
            when {
                req.url.endsWith("/v1/session") ->
                    GatewayHttpResponse(200, """{"access_token":"tok_transient_abcdefghijklmnopqrstuvwxyz","expires_in":3600}""")
                failNetwork -> GatewayHttpResponse(500, """{"error":"internal"}""")
                req.url.endsWith("/v1/lookup") ->
                    GatewayHttpResponse(200, """{"recording_mbid":"$mbid","recording_name":"DARE","artist_credit_name":"Gorillaz","release_name":"Demon Days"}""")
                else ->
                    GatewayHttpResponse(200, """{"items":[{"recording_mbid":"$mbid","total_user_count":88}]}""")
            }
        }
        val client = ListenBrainzGatewayClient("https://dj.example.org", transport = transport, clock = { now })
        val popularity = DjPopularity(scope = this, clock = { now }, currentClient = { client })
        val tracks = listOf(
            CandidateTrack(
                id = "t_mbid",
                uri = "spotify:track:t_mbid",
                title = "Known",
                artist = "Band",
                album = "Alb",
                service = com.music.spotui.data.repository.ServiceSource.SPOTIFY,
                playUrl = "play:t_mbid",
                recordingMbid = mbid,
            ),
            CandidateTrack(
                id = "t_lookup",
                uri = "spotify:track:t_lookup",
                title = "DARE",
                artist = "Gorillaz",
                album = "Demon Days",
                service = com.music.spotui.data.repository.ServiceSource.SPOTIFY,
                playUrl = "play:t_lookup",
            ),
        )

        // Pass 1: transient 500 error -> must NOT poison negative cache
        popularity.enrich(tracks, client)
        kotlinx.coroutines.yield()

        // Only 1 second later (well inside 10 min NEGATIVE_TTL_MS), service recovers
        now += 1_000L
        failNetwork = false
        popularity.enrich(tracks, client)
        kotlinx.coroutines.yield()

        val enriched = popularity.enrich(tracks, client)
        assertNotNull("MBID track must be enriched after transient 500 recovery", enriched[0].popularitySignal)
        assertNotNull("Lookup track must be enriched after transient 500 recovery", enriched[1].popularitySignal)
    }
}
