package com.music.spotui.data

import app.myspoti.api.Image
import app.myspoti.api.POSTER_CACHE_KEY_VERSION
import app.myspoti.api.isLegacyLetterboxedYtimgUrl
import app.myspoti.api.isVideoOrCanvasMediaUrl
import app.myspoti.api.resolveYtmFullPoster
import com.bumptech.glide.load.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

class YtLetterboxTrimTest {

    private class SimpleKey(private val id: String) : Key {
        override fun updateDiskCacheKey(messageDigest: MessageDigest) {
            messageDigest.update(id.toByteArray(Key.CHARSET))
        }
        override fun equals(other: Any?) = other is SimpleKey && other.id == id
        override fun hashCode() = id.hashCode()
    }

    private fun digestOf(key: Key): String {
        val md = MessageDigest.getInstance("SHA-256")
        key.updateDiskCacheKey(md)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun non43AspectRatiosAreNeverCropped() {
        val pureBarsAndBrightCenter: (Int, Int, Int) -> Int = { h, _, y ->
            if (y < h / 8 || y >= h - h / 8) 0 else 200
        }
        // 1:1 square
        assertNull(DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(600, 600) { x, y -> pureBarsAndBrightCenter(600, x, y) })
        // 16:9 wide
        assertNull(DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(1280, 720) { x, y -> pureBarsAndBrightCenter(720, x, y) })
        // 9:16 portrait
        assertNull(DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(720, 1280) { x, y -> pureBarsAndBrightCenter(1280, x, y) })
    }

    @Test
    fun darkCoverWithEdgeTextOrLogoInBarZoneIsPreserved() {
        val w = 480
        val h = 360
        // Bright text/watermark pixels near top-left edge inside the 45px bar zone
        val withEdgeText = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { x, y ->
            when {
                y in 12..18 && x in 20..90 -> 210 // bright title text in top area
                y < 45 || y >= h - 45 -> 2
                else -> 160
            }
        }
        assertNull("Edge text inside top bar must prevent letterbox cropping", withEdgeText)

        // Bright watermark in bottom-right corner inside the bottom 45px zone
        val withBottomWatermark = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { x, y ->
            when {
                y in (h - 20)..(h - 10) && x in 400..465 -> 180
                y < 45 || y >= h - 45 -> 1
                else -> 160
            }
        }
        assertNull("Watermark inside bottom bar must prevent letterbox cropping", withBottomWatermark)
    }

    @Test
    fun asymmetricSingleBlackBarAndRealBakedBarsHandledConservatively() {
        val w = 480
        val h = 360
        // Only top bar black (e.g. night sky scene, bright ground) -> DO NOT crop
        val onlyTopBlack = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { _, y ->
            if (y < 45) 0 else 180
        }
        assertNull("Asymmetric single black bar must NOT be cropped", onlyTopBlack)

        // True symmetric 4:3 baked letterbox bars with bright 16:9 content -> trims cleanly to 16:9
        val realBars = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { _, y ->
            if (y < 45 || y >= h - 45) 2 else 170
        }
        assertNotNull(realBars)
        assertEquals(45, realBars!!.first)
        assertEquals(315, realBars.second)
    }

    @Test
    fun videoAndCanvasUrlsAreNeverEligibleForThumbnailTrimming() {
        val videoOrCanvasUrls = listOf(
            "https://canvaz.scdn.co/upload/artist/video.mp4",
            "https://rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?id=abc",
            "https://example.com/clip/stream.m3u8",
            "https://example.com/canvas/loop.webm",
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg",
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hq720.jpg",
            "https://lh3.googleusercontent.com/cover=w600-h600-l90-rj",
        )
        for (url in videoOrCanvasUrls) {
            assertFalse("URL must not be trimmed: $url", DataSaverGlide.YtLetterboxTrim.isLegacy43YtThumbUrl(url))
            assertFalse("URL must not be flagged legacy 4:3: $url", isLegacyLetterboxedYtimgUrl(url))
        }
        assertTrue(isVideoOrCanvasMediaUrl("https://canvaz.scdn.co/upload/artist/video.mp4"))
        assertTrue(isVideoOrCanvasMediaUrl("https://rr1.googlevideo.com/videoplayback?itag=18"))
    }

    @Test
    fun cacheKeyUsesVersionedTagOnlyForEligibleLegacy43Urls() {
        val base = SimpleKey("yt-poster")
        val legacy = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        val cleanMaxres = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        val sqpLegacy = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=123&rs=456"

        assertEquals("yt-trim-v3", POSTER_CACHE_KEY_VERSION)
        assertEquals(POSTER_CACHE_KEY_VERSION, DataSaverGlide.YtLetterboxTrim.CACHE_KEY_VERSION)
        assertNotEquals(
            digestOf(base),
            digestOf(DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(legacy, base)),
        )
        assertEquals(
            digestOf(base),
            digestOf(DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(cleanMaxres, base)),
        )
        assertEquals(
            digestOf(base),
            digestOf(DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(sqpLegacy, base)),
        )
    }

    @Test
    fun emptyOrCorruptStreamBytesAndNoBetterVariantFallbackAreHandledSafely() {
        val legacyUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        val emptyOut = DataSaverGlide.YtLetterboxTrim.trimStreamIfBaked(legacyUrl, ByteArrayInputStream(ByteArray(0)))
        assertEquals(0, emptyOut.readBytes().size)

        val corrupt = byteArrayOf(0x01, 0x02, 0x03, 0x04)
        val corruptOut = DataSaverGlide.YtLetterboxTrim.trimStreamIfBaked(legacyUrl, ByteArrayInputStream(corrupt))
        assertTrue(corrupt.contentEquals(corruptOut.readBytes()))

        // When only a video id exists (no better variant), FullPosterModel reports hqdefault + hasNoBetterVariant=true.
        val fallbackPoster = resolveYtmFullPoster(emptyList(), fallbackCoverUri = null, uriOrUrl = "ytmusic:track:dQw4w9WgXcQ")
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", fallbackPoster.primaryUrl)
        assertTrue(fallbackPoster.isLegacyLetterboxed)
        assertTrue(fallbackPoster.hasNoBetterVariant)
        assertEquals(POSTER_CACHE_KEY_VERSION, fallbackPoster.cacheKeyVersion)
    }

    @Test
    fun fullPosterModelPrefersUncropped169OverLegacy43EvenWhen43ReportsLargerArea() {
        val candidates = listOf(
            Image("https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", 640, 480),
            Image("https://lh3.googleusercontent.com/clean=w640-h360-l90-rj", 640, 360),
        )
        val poster = resolveYtmFullPoster(candidates, fallbackCoverUri = null, uriOrUrl = "ytmusic:track:dQw4w9WgXcQ")
        assertEquals("https://lh3.googleusercontent.com/clean=w640-h360-l90-rj", poster.primaryUrl)
        assertFalse(poster.isLegacyLetterboxed)
        assertFalse(poster.hasNoBetterVariant)
        assertEquals(640, poster.width)
        assertEquals(360, poster.height)
    }

    @Test
    fun httpFailureRecordsDiagnosticFailureWithoutCrashingOrReturningFakeImage() {
        DataSaverGlide.resetDiagnosticsForTests()
        var recordedSuccess: Boolean? = null
        DataSaverGlide.onDiagnosticEventForTests = { _, ok -> recordedSuccess = ok }
        try {
            val dummyTarget = object : com.bumptech.glide.request.target.Target<Any> {
                private var req: com.bumptech.glide.request.Request? = null
                override fun onStart() {}
                override fun onStop() {}
                override fun onDestroy() {}
                override fun onLoadStarted(placeholder: android.graphics.drawable.Drawable?) {}
                override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {}
                override fun onResourceReady(resource: Any, transition: com.bumptech.glide.request.transition.Transition<in Any>?) {}
                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {}
                override fun getSize(cb: com.bumptech.glide.request.target.SizeReadyCallback) {}
                override fun removeCallback(cb: com.bumptech.glide.request.target.SizeReadyCallback) {}
                override fun setRequest(request: com.bumptech.glide.request.Request?) { req = request }
                override fun getRequest(): com.bumptech.glide.request.Request? = req
            }
            DataSaverGlide.diagnosticsListener.onLoadFailed(
                com.bumptech.glide.load.engine.GlideException("HTTP 404"),
                "https://i.ytimg.com/vi/missing1234/hqdefault.jpg",
                dummyTarget,
                true,
            )
            assertEquals(false, recordedSuccess)
            assertEquals(1L, DataSaverGlide.diagnostics().failures)
            assertEquals(0L, DataSaverGlide.diagnostics().totalSuccess)
        } finally {
            DataSaverGlide.resetDiagnosticsForTests()
        }
    }
}
