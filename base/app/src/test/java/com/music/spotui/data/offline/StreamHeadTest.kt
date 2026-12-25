package com.music.spotui.data.offline

import app.myspoti.extensions.ExtensionMediaHttp
import com.music.spotui.extensions.streamUserAgent
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamHeadTest {
    private fun head(key: String, url: String = "https://cdn.example.com/$key.flac", until: Long = 1_000) =
        StreamHead.Head(key, url, ByteArray(4), 100, until)

    @Test fun cancellationDuringLastReadCannotOverwriteTheNextSong() {
        val next = head("next")
        StreamHead.put(next)
        val data = ByteArray(StreamHead.BYTES + 1)
        val input = data.inputStream()
        StreamHead.readHead("old", "url", data.size.toLong(), 1000, input) {
            input.available() == data.size
        }
        assertEquals(1, input.available())
        assertSame(next, StreamHead.take("next", next.url, now = 1))
        assertNull(StreamHead.take("old", "url", now = 1))
    }

    @Test fun headReadIsBoundedAndStopsWhenNetworkBecomesMetered() {
        val data = ByteArray(StreamHead.BYTES * 2)
        val input = data.inputStream()
        StreamHead.readHead("song", "url", data.size.toLong(), 1000, input) { true }
        assertEquals(StreamHead.BYTES, input.available())
        assertEquals(StreamHead.BYTES, StreamHead.take("song", "url", now = 1)?.bytes?.size)
        val changed = object : java.io.ByteArrayInputStream(data) {
            override fun read(b: ByteArray, off: Int, len: Int) = super.read(b, off, minOf(len, 1024))
        }
        StreamHead.readHead("other", "url", data.size.toLong(), 1000, changed) {
            changed.available() == data.size
        }
        assertEquals(data.size - 1024, changed.available())
        assertNull(StreamHead.take("other", "url", now = 1))
    }

    @Test fun aHeadIsServedOnceToItsSongAndAddress() {
        val h = head("a")
        StreamHead.put(h)
        assertNull(StreamHead.take("b", "https://cdn.example.com/b.flac", now = 10))
        assertSame(h, StreamHead.take("a", "https://cdn.example.com/a.flac", now = 10))
        assertNull(StreamHead.take("a", "https://cdn.example.com/a.flac", now = 10))
    }

    @Test fun aStaleOrMovedHeadIsDropped() {
        StreamHead.put(head("a"))
        // The song got another address (asked again): the head is of the old one.
        assertNull(StreamHead.take("a", "https://cdn.example.com/other.flac", now = 10))
        assertNull(StreamHead.take("a", "https://cdn.example.com/a.flac", now = 10))
        StreamHead.put(head("a", until = 100))
        assertNull(StreamHead.take("a", "https://cdn.example.com/a.flac", now = 100))
        StreamHead.put(head("a", until = 100))
        assertNull(StreamHead.take("b", "https://cdn.example.com/b.flac", now = 200))
        assertNull(StreamHead.take("a", "https://cdn.example.com/a.flac", now = 50))
    }

    @Test fun theTotalIsReadFromTheRange() {
        assertEquals(9_876_543L, StreamHead.total("bytes 0-524287/9876543"))
        assertNull(StreamHead.total("bytes 0-524287/*"))
        assertNull(StreamHead.total("bytes 10-20/30"))
        assertNull(StreamHead.total(null))
    }

    @Test fun theWarmupFixesTheSameAgentTheRealOpenUses() {
        val headers = mapOf("User-Agent" to ANDROID_UA)
        assertEquals(ANDROID_UA, nativeCdnUserAgent(CDN_URL, headers))
        // MediaDataSource's own choice for a native open, so the warmup and the real request agree.
        assertEquals(
            streamUserAgent(native = true, headers = headers, fallback = null),
            nativeCdnUserAgent(CDN_URL, headers),
        )
        assertEquals(
            mapOf("Range" to "bytes=0-${StreamHead.BYTES - 1}", "User-Agent" to ANDROID_UA),
            warmupFixedHeaders(CDN_URL, headers),
        )
    }

    @Test fun aRedirectToAnotherHostKeepsTheFixedAgent() {
        // ExtensionMediaHttp drops the extension's headers on another host but keeps `fixed`
        // (ExtensionMediaHttpTest.dropsTheExtensionsHeadersOnAnotherHostOrPort): the warmup now
        // reaches the CDN with the agent MediaDataSource would send on the real open, not okhttp's.
        val fixed = warmupFixedHeaders(CDN_URL, mapOf("user-agent" to "  $ANDROID_UA  "))
        assertEquals(ANDROID_UA, fixed["User-Agent"])
    }

    @Test fun theWarmupFetchesWithTheNativeAgentFixedAndKeepsTheHead() {
        var sent: Map<String, String>? = null
        var fixed: Map<String, String>? = null
        val body = ByteArray(StreamHead.BYTES + 1)
        val opened = opened(CDN_URL, 206, body, mapOf("Content-Range" to "bytes 0-${StreamHead.BYTES - 1}/${body.size}"))
        StreamHead.fetch(
            key = "abc",
            url = CDN_URL,
            headers = mapOf("User-Agent" to ANDROID_UA, "Cookie" to "SAPISID=SECRET"),
            until = 1_000,
            active = { true },
            open = { url, headers, fixedHeaders ->
                assertEquals(CDN_URL, url)
                sent = headers
                fixed = fixedHeaders
                opened
            },
        )
        assertEquals(ANDROID_UA, fixed!!["User-Agent"])
        assertEquals("bytes=0-${StreamHead.BYTES - 1}", fixed!!["Range"])
        assertFalse(fixed!!.containsKey("Cookie"))
        assertEquals("SAPISID=SECRET", sent!!["Cookie"])
        val head = StreamHead.take("abc", CDN_URL, now = 1)!!
        assertEquals(StreamHead.BYTES, head.bytes.size)
        assertEquals(body.size.toLong(), head.total)
    }

    private fun opened(
        url: String,
        code: Int,
        body: ByteArray,
        headers: Map<String, String>,
    ): ExtensionMediaHttp.Opened {
        val httpUrl = url.toHttpUrl()
        val builder = Response.Builder()
            .request(Request.Builder().url(httpUrl).build())
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody(null))
        headers.forEach { (name, value) -> builder.header(name, value) }
        return ExtensionMediaHttp.Opened(builder.build(), httpUrl, 0, 1L)
    }

    @Test fun everyVettedNativeClientAgentIsKept() {
        listOf(
            ANDROID_UA,
            "com.google.android.apps.youtube.music/7.21.50 (Linux; U; Android 14) gzip",
            "com.google.ios.youtube/21.03.2 (iPhone16,2; U; CPU iOS 18_7_2 like Mac OS X; en_US)",
            "com.google.visionos.youtube/1.02 (RealityDevice14,1; U; CPU visionOS 25_6_0 like Mac OS X; en_US)",
        ).forEach { ua -> assertEquals(ua, nativeCdnUserAgent(CDN_URL, mapOf("User-Agent" to ua))) }
    }

    @Test fun anArbitraryOrBrowserAgentIsNeverFixed() {
        listOf(
            "Orpheus-Extension/1 (demo)",
            "okhttp/4.12.0",
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Mobile Safari/537.36",
        ).forEach { ua ->
            assertNull(ua, nativeCdnUserAgent(CDN_URL, mapOf("User-Agent" to ua)))
            assertEquals(setOf("Range"), warmupFixedHeaders(CDN_URL, mapOf("User-Agent" to ua)).keys)
        }
    }

    @Test fun onlyTheAgentIsFixedNeverCookiesOrCredentials() {
        val fixed = warmupFixedHeaders(
            CDN_URL,
            mapOf(
                "User-Agent" to ANDROID_UA,
                "Cookie" to "SAPISID=SECRET",
                "Authorization" to "Bearer SECRET",
                "X-Goog-Visitor-Id" to "SECRET",
            ),
        )
        assertEquals(setOf("Range", "User-Agent"), fixed.keys)
        assertEquals("bytes=0-${StreamHead.BYTES - 1}", fixed["Range"])
        assertEquals(ANDROID_UA, fixed["User-Agent"])
        assertTrue(fixed.values.none { it.contains("SECRET") })
    }

    @Test fun onlyAVerifiedNativeCdnAddressMarksTheAgent() {
        val headers = mapOf("User-Agent" to ANDROID_UA)
        listOf(
            "https://cdn.example.com/videoplayback?id=abc",
            "https://googlevideo.com.evil.example/videoplayback?id=abc",
            "https://notgooglevideo.com/videoplayback?id=abc",
            "http://rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?id=abc",
            "https://rr1---sn-4g5e6nsz.googlevideo.com/watch?id=abc",
            "https://user:pass@rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?id=abc",
            "not a url",
        ).forEach { url -> assertNull(url, nativeCdnUserAgent(url, headers)) }
        assertEquals(
            "googlevideo.com",
            ANDROID_UA,
            nativeCdnUserAgent("https://googlevideo.com/videoplayback?id=abc", headers),
        )
    }

    @Test fun aMalformedAgentIsNeverFixed() {
        listOf(
            "   ",
            ANDROID_UA + "\r\nCookie: SAPISID=SECRET",
            ANDROID_UA + "\u0000",
            "com.google.android.youtube/" + "a".repeat(500),
        ).forEach { ua -> assertNull(nativeCdnUserAgent(CDN_URL, mapOf("User-Agent" to ua))) }
    }

    private companion object {
        const val ANDROID_UA =
            "com.google.android.youtube/21.03.36 (Linux; U; Android 15; en_US) gzip"
        const val CDN_URL =
            "https://rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?expire=1&id=abc&itag=251"
    }
}
