package com.music.spotui.di

import app.myspoti.extensions.AudioStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmAudioResolverTest {
    @Test(timeout = 5000)
    fun slowExtensionDoesNotHoldANativeStreamOrReplaceItsCache() {
        val release = java.util.concurrent.CountDownLatch(1)
        val native = stream("https://example.org/native", "youtube")
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { _, _ ->
                release.await()
                stream("https://example.org/slow", "extension")
            },
            fetchYoutube = { _, _, _ -> native },
            extensionLeadMs = 30,
        )
        try {
            assertEquals(native, engine.resolveBlocking(YtmTrackRequest("id", "title")))
        } finally {
            release.countDown()
        }
        assertEquals(native, engine.streamOf("id"))
    }

    @Test(timeout = 5000)
    fun unavailableFallbackDoesNotDiscardLateExtension() {
        val started = java.util.concurrent.CountDownLatch(1)
        val expected = stream("https://example.org/ext", "extension")
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { _, _ -> started.await(); expected },
            fetchYoutube = { _, _, _ -> started.countDown(); null },
            extensionLeadMs = 30,
        )
        assertEquals(expected, engine.resolveBlocking(YtmTrackRequest("id", "title")))
    }

    private fun stream(url: String, provider: String) = AudioStream(
        url = url,
        headers = emptyMap(),
        mimeType = "audio/flac",
        durationMs = 180_000L,
        providerId = provider,
    )

    @Test
    fun `extension has priority over YouTube fallback when enabled and title present`() {
        var youtubeCalled = false
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { req, _ -> stream("https://ext.example/${req.videoId}.flac", "monochrome") },
            fetchYoutube = { _, _, _ ->
                youtubeCalled = true
                stream("https://yt.example/fallback.m4a", "ytmusic")
            },
        )

        val res = engine.resolveBlocking(YtmTrackRequest(videoId = "ytmusic:track:vid1", title = "Song", artist = "Artist"))
        assertEquals("https://ext.example/vid1.flac", res?.url)
        assertEquals("monochrome", res?.providerId)
        assertEquals(false, youtubeCalled)
    }

    @Test
    fun `extension throwing or returning null falls back cleanly to YouTube`() {
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { req, _ ->
                if (req.videoId == "err") throw IllegalStateException("boom") else null
            },
            fetchYoutube = { id, _, _ -> stream("https://yt.example/$id.m4a", "ytmusic") },
        )

        val a = engine.resolveBlocking(YtmTrackRequest(videoId = "err", title = "Broken"))
        val b = engine.resolveBlocking(YtmTrackRequest(videoId = "miss", title = "Missing"))
        assertEquals("https://yt.example/err.m4a", a?.url)
        assertEquals("https://yt.example/miss.m4a", b?.url)
    }

    @Test
    fun `blank title skips extension query and uses YouTube directly`() {
        var extCalled = false
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { _, _ -> extCalled = true; null },
            fetchYoutube = { id, _, _ -> stream("https://yt.example/$id.m4a", "ytmusic") },
        )

        val res = engine.resolveBlocking(YtmTrackRequest(videoId = "vid2", title = ""))
        assertEquals("https://yt.example/vid2.m4a", res?.url)
        assertEquals(false, extCalled)
    }

    @Test
    fun `forgetAllBut clears both extension and fallback entries for non-playing tracks`() {
        var hasExt = false
        val evictedAllExcept = mutableListOf<String?>()
        val engine = YtmResolverEngine(
            hasAudioExtension = { hasExt },
            askExtension = { req, _ -> stream("https://ext.example/${req.videoId}.flac", "monochrome") },
            fetchYoutube = { id, _, _ -> stream("https://yt.example/$id.m4a", "ytmusic") },
            onEvictAllExcept = { evictedAllExcept += it },
        )

        // Pre-warm B and C on YouTube while no extension is active
        assertEquals("ytmusic", engine.resolveBlocking(YtmTrackRequest("B", title = "Song B"))?.providerId)
        assertEquals("ytmusic", engine.resolveBlocking(YtmTrackRequest("C", title = "Song C"))?.providerId)

        // Now user enables an audio-source extension while B is playing
        hasExt = true
        engine.forgetAllBut("ytmusic:track:B")

        assertEquals(listOf("B"), evictedAllExcept)
        assertEquals("https://yt.example/B.m4a", engine.streamOf("B")?.url)
        assertNull("Fallback entry C must be evicted so queue picks up new extension", engine.streamOf("C"))

        val next = engine.resolveBlocking(YtmTrackRequest("C", title = "Song C"))
        assertEquals("monochrome", next?.providerId)
        assertEquals("https://ext.example/C.flac", next?.url)
    }

    @Test
    fun `forceRefresh evicts stream cache and re-resolves fresh stream`() {
        var count = 0
        val evicted = mutableListOf<String>()
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { req, _ ->
                count++
                stream("https://ext.example/${req.videoId}/$count.flac", "monochrome")
            },
            fetchYoutube = { _, _, _ -> null },
            onEvictCache = { evicted += it },
        )

        val first = engine.resolveBlocking(YtmTrackRequest("v1", title = "Track"))
        val cached = engine.resolveBlocking(YtmTrackRequest("v1", title = "Track"))
        val refreshed = engine.resolveBlocking(YtmTrackRequest("v1", title = "Track"), forceRefresh = true)

        assertEquals("https://ext.example/v1/1.flac", first?.url)
        assertEquals("https://ext.example/v1/1.flac", cached?.url)
        assertEquals("https://ext.example/v1/2.flac", refreshed?.url)
        assertTrue(evicted.contains("v1"))
    }

    @Test
    fun `forgetAll drops all entries and notifies cache eviction`() {
        val evictedAll = mutableListOf<String?>()
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { req, _ -> stream("https://ext.example/${req.videoId}.flac", "monochrome") },
            fetchYoutube = { _, _, _ -> null },
            onEvictAllExcept = { evictedAll += it },
        )

        engine.resolveBlocking(YtmTrackRequest("v1", title = "One"))
        engine.resolveBlocking(YtmTrackRequest("v2", title = "Two"))
        engine.forgetAll()

        assertNull(engine.streamOf("v1"))
        assertNull(engine.streamOf("v2"))
        assertEquals(listOf<String?>(null), evictedAll)
    }

    @Test
    fun `extension returning DASH manifest with empty url is accepted without YouTube fallback`() {
        var youtubeCalled = false
        val dash = AudioStream(
            url = "",
            headers = emptyMap(),
            mimeType = "application/dash+xml",
            durationMs = 210_000L,
            manifest = "PFhNTD4=",
            providerId = "tidal-rhy",
            source = "Tidal FLAC",
        )
        val engine = YtmResolverEngine(
            hasAudioExtension = { true },
            askExtension = { _, _ -> dash },
            fetchYoutube = { _, _, _ ->
                youtubeCalled = true
                stream("https://yt.example/fallback.m4a", "ytmusic")
            },
        )

        val res = engine.resolveBlocking(YtmTrackRequest(videoId = "ytmusic:track:dash1", title = "Dash Song", artist = "Artist"))
        assertEquals("", res?.url)
        assertEquals("PFhNTD4=", res?.manifest)
        assertEquals("Tidal FLAC", res?.source)
        assertEquals(false, youtubeCalled)
    }

    @Test
    fun `ytm cache eviction scoped to ytm prefix preserves active spotify ext keys`() {
        val allKeys = listOf("ytm:v1", "ytm:v2", "ext:spActive", "ext:spOld", "other:keep")

        // YtmAudioResolver.forgetAllBut(null) when a Spotify track plays must only drop ytm: keys
        val droppedByYtmResolver = com.music.spotui.data.offline.ExtStreamCache.filterEvictKeys(
            keys = allKeys,
            keepKeys = emptySet(),
            prefixes = setOf("ytm:"),
        )
        assertEquals(listOf("ytm:v1", "ytm:v2"), droppedByYtmResolver)

        // ExtensionAudio.forgetAllBut("spActive") then drops stale ext: and ytm: while keeping ext:spActive
        val droppedByExtensionAudio = com.music.spotui.data.offline.ExtStreamCache.filterEvictKeys(
            keys = allKeys,
            keepKeys = setOf("ext:spActive"),
        )
        assertEquals(listOf("ytm:v1", "ytm:v2", "ext:spOld"), droppedByExtensionAudio)
    }

    @Test
    fun `http 403 refreshes once and succeeds on fresh url`() {
        var calls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, forceRefresh ->
                calls++
                assertTrue("Expected forceRefresh on 403 recovery", forceRefresh)
                stream("https://yt.example/$id/fresh.webm", "ytmusic")
            },
        )

        val outcome = engine.handlePlaybackHttpError(YtmTrackRequest("v403"), httpCode = 403)
        assertEquals(1, calls)
        assertTrue(outcome.refreshed)
        assertEquals("https://yt.example/v403/fresh.webm", outcome.stream?.url)
        assertEquals(ResolveFailureKind.NONE, outcome.failureKind)
    }

    @Test
    fun `repeat http 403 does not loop and isolates single track failure`() {
        var calls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ ->
                calls++
                throw java.io.IOException("HTTP 403 forbidden")
            },
        )

        val first = engine.handlePlaybackHttpError(YtmTrackRequest("v403loop"), httpCode = 403)
        val second = engine.handlePlaybackHttpError(YtmTrackRequest("v403loop"), httpCode = 403)

        assertEquals("403 must refresh at most once per episode", 1, calls)
        assertTrue(first.refreshed)
        assertEquals(false, second.refreshed)
        assertEquals(ResolveFailureKind.HTTP_403, second.failureKind)
        assertTrue(second.isSingleTrackFailure)

        // Confirming playback resets the single-refresh guard for future episodes.
        engine.onPlaybackConfirmed("v403loop")
        assertTrue(engine.canAttemptRefresh("v403loop"))
    }

    @Test
    fun `http 404 is isolated single track failure without refresh or network outage`() {
        var fetchCalled = false
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> fetchCalled = true; null },
        )

        val outcome = engine.handlePlaybackHttpError(YtmTrackRequest("v404"), httpCode = 404)
        assertEquals(false, fetchCalled)
        assertEquals(ResolveFailureKind.HTTP_404, outcome.failureKind)
        assertTrue(outcome.isSingleTrackFailure)
        assertEquals(false, outcome.isNetworkFailure)
    }

    @Test
    fun `timeout and connection reset are classified as network failures`() {
        val timeoutEngine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> throw java.net.SocketTimeoutException("read timed out") },
        )
        val resetEngine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> throw java.net.ConnectException("Connection reset by peer") },
        )

        val t = timeoutEngine.resolveDetailed(YtmTrackRequest("vt"))
        assertEquals(ResolveFailureKind.TIMEOUT, t.failureKind)
        assertTrue(t.isNetworkFailure)
        assertEquals(false, t.isSingleTrackFailure)

        val r = resetEngine.resolveDetailed(YtmTrackRequest("vr"))
        assertEquals(ResolveFailureKind.CONNECTION_RESET, r.failureKind)
        assertTrue(r.isNetworkFailure)
    }

    @Test
    fun `stale response after seek generation bump is discarded`() {
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, _ -> stream("https://yt.example/$id/late.webm", "ytmusic") },
        )
        val oldGen = engine.nextGeneration("vseek")
        // Simulate user seek / track transition bumping generation while old request is in flight.
        engine.nextGeneration("vseek")

        val late = engine.resolveDetailed(YtmTrackRequest("vseek"), expectedGen = oldGen)
        assertTrue(late.staleDiscarded)
        assertNull(late.stream)
        assertNull("Stale response must not pollute cache", engine.streamOf("vseek"))
    }

    @Test
    fun `format scoped cache keys isolate bitrates and respect manual quality`() {
        val highKey = com.music.spotui.data.offline.ExtStreamCache.youtubeKey("abc", "itag251")
        val lowKey = com.music.spotui.data.offline.ExtStreamCache.youtubeKey("abc", "itag249")
        assertTrue(highKey != lowKey)
        assertEquals(
            listOf(highKey, lowKey),
            com.music.spotui.data.offline.ExtStreamCache.filterTrackKeys(
                listOf(highKey, lowKey, "ytm:native:other:itag251", "ext:abc"),
                "abc",
            ),
        )

        val seenMax = mutableListOf<Int?>()
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> null },
            fetchYoutubeWithQuality = { id, _, _, maxKbps ->
                seenMax += maxKbps
                val fmt = if (maxKbps == 64) "itag249" else "itag251"
                stream("https://yt.example/$id/$fmt.webm", "ytmusic") to fmt
            },
        )
        engine.qualityMode = AudioQualityMode.AUTO
        val autoHigh = engine.resolveDetailed(YtmTrackRequest("fmt1"))
        val autoLow = engine.resolveDetailed(YtmTrackRequest("fmt1", maxBitrateKbps = 64))
        assertEquals("itag251", autoHigh.formatKey)
        assertEquals("itag249", autoLow.formatKey)
        assertTrue(autoHigh.stream?.url != autoLow.stream?.url)

        engine.qualityMode = AudioQualityMode.MANUAL
        engine.resolveDetailed(YtmTrackRequest("fmt2", maxBitrateKbps = 64))
        assertEquals(listOf(null, 64, null), seenMax)
    }

    @Test
    fun `cold start cache key resolution bypasses untagged cache and isolates bitrate switch`() {
        // Cold start before format is pinned: must return null so bytes never hit shared untagged key
        assertNull(com.music.spotui.data.offline.ExtStreamCache.resolveCacheKey("vidCold", uriFmt = null, knownFmt = null))
        assertNull(com.music.spotui.data.offline.ExtStreamCache.resolveCacheKey("vidCold", uriFmt = " ", knownFmt = ""))
        // Once resolver resolves format, cache uses strict format-scoped key
        assertEquals(
            "ytm:native:vidCold:itag251",
            com.music.spotui.data.offline.ExtStreamCache.resolveCacheKey("vidCold", uriFmt = null, knownFmt = "itag251"),
        )
        // Explicit URI fmt (e.g. a user-selected format cap) takes precedence and never collides with prior format
        assertEquals(
            "ytm:native:vidCold:itag250",
            com.music.spotui.data.offline.ExtStreamCache.resolveCacheKey("vidCold", uriFmt = "itag250", knownFmt = "itag251"),
        )
    }

    private class FakeHttpException(val code: Int) : java.io.IOException("HTTP $code")

    @Test
    fun `two layer 403 to 403 refreshes exactly once across AudioRoute and YtmResolverEngine`() {
        var resolveCalls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, _ ->
                resolveCalls++
                stream("https://yt.example/$id/attempt-$resolveCalls.webm", "ytmusic")
            },
        )
        val req = YtmTrackRequest("v403two")
        val gen = engine.currentGeneration("v403two")

        val thrown = runCatching {
            com.music.spotui.extensions.AudioRoute.openStream(
                ask = { again -> engine.resolveBlocking(req, forceRefresh = again) },
                onRefused = { code -> engine.handlePlaybackHttpError(req, code, expectedGen = gen).stream },
                open = { throw FakeHttpException(403) },
                status = { t -> (t as? FakeHttpException)?.code },
                sourceLabel = "YT Music",
            )
        }.exceptionOrNull()

        assertTrue("Expected NoAudioException, got $thrown", com.music.spotui.extensions.AudioRoute.isNoAudio(thrown))
        // Layer 2 (LocalPlayer) checking the same failure episode must NOT trigger a second refresh
        assertEquals(false, engine.canAttemptRefresh("v403two"))
        val layer2 = engine.handlePlaybackHttpError(req, 403, expectedGen = gen)
        assertEquals(false, layer2.refreshed)
        assertNull(layer2.stream)
        // Total: 1 initial resolve + 1 single refresh = 2 fetches across BOTH layers
        assertEquals("Initial resolve + single refresh only", 2, resolveCalls)

        // Confirming playback resets the budget for a future episode
        engine.onPlaybackConfirmed("v403two")
        assertTrue(engine.canAttemptRefresh("v403two"))
    }

    @Test
    fun `two layer 404 performs zero refreshes and fails cleanly as single track`() {
        var resolveCalls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, _ ->
                resolveCalls++
                stream("https://yt.example/$id/dead.webm", "ytmusic")
            },
        )
        val req = YtmTrackRequest("v404two")
        val gen = engine.currentGeneration("v404two")
        var lastOutcome: YtmResolveOutcome? = null

        val thrown = runCatching {
            com.music.spotui.extensions.AudioRoute.openStream(
                ask = { again -> engine.resolveBlocking(req, forceRefresh = again) },
                onRefused = { code ->
                    engine.handlePlaybackHttpError(req, code, expectedGen = gen).also { lastOutcome = it }.stream
                },
                open = { throw FakeHttpException(404) },
                status = { t -> (t as? FakeHttpException)?.code },
                sourceLabel = "YT Music",
            )
        }.exceptionOrNull()

        assertTrue(com.music.spotui.extensions.AudioRoute.isNoAudio(thrown))
        assertEquals("404 must NOT trigger any refresh", 1, resolveCalls)
        assertEquals(ResolveFailureKind.HTTP_404, lastOutcome?.failureKind)
        assertEquals(false, lastOutcome?.isNetworkFailure)
        assertTrue(lastOutcome?.isSingleTrackFailure == true)
    }

    @Test
    fun `two layer 403 with empty refresh result fails cleanly without hanging`() {
        var resolveCalls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, forceRefresh ->
                resolveCalls++
                if (forceRefresh) null else stream("https://yt.example/$id/expired.webm", "ytmusic")
            },
        )
        val req = YtmTrackRequest("v403empty")
        val gen = engine.currentGeneration("v403empty")

        val thrown = runCatching {
            com.music.spotui.extensions.AudioRoute.openStream(
                ask = { again -> engine.resolveBlocking(req, forceRefresh = again) },
                onRefused = { code -> engine.handlePlaybackHttpError(req, code, expectedGen = gen).stream },
                open = { throw FakeHttpException(403) },
                status = { t -> (t as? FakeHttpException)?.code },
                sourceLabel = "YT Music",
            )
        }.exceptionOrNull()

        assertTrue(com.music.spotui.extensions.AudioRoute.isNoAudio(thrown))
        assertEquals(2, resolveCalls)
        assertEquals(false, engine.canAttemptRefresh("v403empty"))
    }

    @Test
    fun `two layer 403 with seek or next generation bump discards stale refresh`() {
        var resolveCalls = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, forceRefresh ->
                resolveCalls++
                if (forceRefresh) stream("https://yt.example/$id/stale.webm", "ytmusic")
                else stream("https://yt.example/$id/initial.webm", "ytmusic")
            },
        )
        val req = YtmTrackRequest("v403seek")
        val oldGen = engine.nextGeneration("v403seek")

        val thrown = runCatching {
            com.music.spotui.extensions.AudioRoute.openStream(
                ask = { again -> engine.resolveBlocking(req, forceRefresh = again) },
                onRefused = { code ->
                    // User seeks or hits Next before the 403 refresh starts/completes
                    engine.nextGeneration("v403seek")
                    engine.handlePlaybackHttpError(req, code, expectedGen = oldGen).stream
                },
                open = { throw FakeHttpException(403) },
                status = { t -> (t as? FakeHttpException)?.code },
                sourceLabel = "YT Music",
            )
        }.exceptionOrNull()

        assertTrue(com.music.spotui.extensions.AudioRoute.isNoAudio(thrown))
        assertEquals("Stale 403 after seek/Next must NOT perform wasted refresh", 1, resolveCalls)
    }

    private fun lateCacheBoundary(which: Int) {
        lateinit var engine: YtmResolverEngine
        var notifications = 0
        engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            onResolved = { _, _ -> notifications++ },
            fetchYoutube = { id, _, _ ->
                when (which) {
                    0 -> engine.forgetAll()
                    1 -> engine.forgetAllBut("other")
                    2 -> engine.invalidate(id)
                    3 -> engine.invalidate("other")
                    4 -> engine.forgetAllBut(id)
                }
                stream("https://invalid.example/late", "ytmusic")
            },
        )
        val result = engine.resolveDetailed(YtmTrackRequest("A"), expectedGen = if (which == 0) 0L else null)
        assertEquals("case=$which", which <= 2, result.staleDiscarded)
        assertEquals(if (which > 2) "https://invalid.example/late" else null, result.stream?.url)
        assertEquals(which > 2, engine.streamOf("A") != null)
        assertEquals(if (which > 2) 1 else 0, notifications)
    }

    @Test fun `late resolve is discarded after forgetAll even with expectedGen zero`() = lateCacheBoundary(0)

    @Test fun `late resolve is discarded after forgetAllBut for another track`() = lateCacheBoundary(1)

    @Test fun `late resolve is discarded after invalidate of same track`() = lateCacheBoundary(2)

    @Test fun `late resolve commits after invalidate of another track`() = lateCacheBoundary(3)

    @Test fun `late resolve commits after forgetAllBut keeps current track`() = lateCacheBoundary(4)

    @Test(timeout = 5000)
    fun `invalidate during in-flight resolve does not publish cache format or callback`() {
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        var notifications = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            onResolved = { _, _ -> notifications++ },
            fetchYoutube = { _, _, _ ->
                entered.countDown()
                release.await()
                stream("https://invalid.example/parallel", "ytmusic")
            },
        )
        val outcome = java.util.concurrent.atomic.AtomicReference<YtmResolveOutcome?>()
        val worker = Thread { outcome.set(engine.resolveDetailed(YtmTrackRequest("par"))) }
        worker.start()
        try {
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            engine.invalidate("par")
        } finally {
            release.countDown()
            worker.join(3000)
        }
        val res = outcome.get()!!
        assertTrue(res.staleDiscarded)
        assertNull(res.stream)
        assertNull(res.formatKey)
        assertNull(engine.streamOf("par"))
        assertNull(engine.formatKeyOf("par"))
        assertEquals(0, notifications)
    }

    @Test
    fun `stale updateCached after eviction and replacement is rejected`() {
        var url = "https://yt.example/one"
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> stream(url, "ytmusic") },
        )
        val old = engine.resolveBlocking(YtmTrackRequest("evict"))!!
        engine.invalidate("evict")
        url = "https://yt.example/two"
        val fresh = engine.resolveBlocking(YtmTrackRequest("evict"))!!
        assertEquals(false, engine.updateCached("evict", old.copy(codec = "opus", source = "old")))
        assertEquals(fresh, engine.streamOf("evict"))
    }

    @Test
    fun `playback refresh and recovery never inject a bitrate cap or lower the resolved format`() {
        val seenMax = mutableListOf<Int?>()
        var attempt = 0
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { _, _, _ -> null },
            fetchYoutubeWithQuality = { id, _, _, maxKbps ->
                seenMax += maxKbps
                attempt++
                stream("https://yt.example/$id/attempt-$attempt.webm", "ytmusic") to "itag251"
            },
        )

        val initial = engine.resolveDetailed(YtmTrackRequest("vstall", title = "Song"))
        assertEquals("itag251", initial.formatKey)
        engine.resolveDetailed(YtmTrackRequest("vstall", title = "Song"), forceRefresh = true)
        val recovered = engine.handlePlaybackHttpError(YtmTrackRequest("vstall", title = "Song"), httpCode = 403)

        assertTrue("403 recovery still refreshes once", recovered.refreshed)
        assertEquals("itag251", recovered.formatKey)
        assertEquals(3, seenMax.size)
        assertTrue("Playback refresh/recovery must never inject maxKbps, saw $seenMax", seenMax.all { it == null })
        assertEquals("itag251", engine.requestFormat("vstall", maxKbps = null))
        assertNull("No capped cache identity may be generated", engine.requestFormat("vstall", maxKbps = 64))
        assertNull("No capped stream may be generated", engine.streamOf("vstall", maxBitrateKbps = 64))
    }
}
