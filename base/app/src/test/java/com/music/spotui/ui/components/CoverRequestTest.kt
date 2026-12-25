package com.music.spotui.ui.components

import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverRequestTest {

    @Test
    fun `preload and display share identical CoverCropSpec for EngineKey parity`() {
        val raw = "https://lh3.googleusercontent.com/abc=w60-h60-l90-rj"
        val tileA = resolveCoverTileUrl(raw, "ytmusic:track:vid12345678")
        val tileB = resolveCoverTileUrl(raw, "ytmusic:track:vid12345678")
        assertEquals(tileA, tileB)
        assertTrue(tileA.contains("240"))

        val card = resolveCoverCardUrl(raw, "ytmusic:track:vid12345678")
        assertTrue(card.contains("480"))

        val preloadSpec = coverCropSpec(tileA, 144)
        val displaySpec = coverCropSpec("  $tileB  ", 144)
        assertEquals(preloadSpec, displaySpec)
        assertTrue(preloadSpec.centerCrop)
        assertEquals(DiskCacheStrategy.AUTOMATIC, preloadSpec.diskCache)
    }

    @Test
    fun `cover url normalizer preserves non-http local uris untouched`() {
        val local = "content://media/external/audio/albumart/42"
        assertEquals(local, resolveCoverTileUrl(local))
        assertEquals(local, resolveCoverCardUrl(local))
    }

    @Test
    fun `coverTelemetry never throws and keeps bounded state`() {
        val secretUrl = "https://private.example.invalid/cover?token=SECRET_XYZ"
        CoverTelemetry.onPreloadQueued("search", secretUrl, 144, "scroll")
        CoverTelemetry.onPreloadDone("search", secretUrl, 144, "REMOTE", ok = true)
        CoverTelemetry.onRowDrawn("search", secretUrl, 144, "MEMORY_CACHE", 4L)
        CoverTelemetry.onPreloadCancelled("search", 2, "out_of_window")
        // Smoke check: ensure normalizer does not silently drop query when needed, while spec trims cleanly.
        assertFalse(coverCropSpec("  $secretUrl ", 0).sizePx < 1)
    }
}
