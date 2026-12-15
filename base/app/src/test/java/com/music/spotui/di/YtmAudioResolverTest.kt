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
}
