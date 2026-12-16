package com.music.spotui.data.offline

import app.myspoti.extensions.ExtensionMediaHttp
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer

class DashLiveTest {
    private val mpd = """
        <MPD xmlns="urn:mpeg:dash:schema:mpd:2011"><Period><AdaptationSet><Representation codecs="flac">
        <SegmentTemplate timescale="44100" initialization="https://cdn.example.com/x/0.mp4?a=1&amp;b=2"
          media="https://cdn.example.com/x/${'$'}Number${'$'}.mp4?a=1&amp;b=2" startNumber="1">
          <SegmentTimeline><S d="176128" r="2"/><S d="1024"/></SegmentTimeline></SegmentTemplate>
        </Representation></AdaptationSet></Period></MPD>
    """.trimIndent()

    @Test fun aSegmentTemplateBecomesItsAddressesAndDurations() {
        val p = DashLive.parse(mpd)!!
        assertEquals("https://cdn.example.com/x/0.mp4?a=1&b=2", p.initUrl)
        assertEquals((1..4).map { "https://cdn.example.com/x/$it.mp4?a=1&b=2" }, p.segmentUrls)
        assertEquals(44100L, p.timescale)
        assertArrayEquals(longArrayOf(176128, 176128, 176128, 1024), p.durations)
        assertNull(DashLive.parse("<MPD><BaseURL>https://x/a.flac</BaseURL></MPD>"))
        assertNull(DashLive.parse(mpd.replace("https://cdn.example.com/x/0", "x/0")))
    }

    @Test fun templatesDoNotMixTimelinesAndNumberPaddingIsPreserved() {
        val template = mpd.substringAfter("<SegmentTemplate").substringBefore("</SegmentTemplate>")
        val plan = DashLive.parse(mpd.replace("</Representation>", "<SegmentTemplate$template</SegmentTemplate></Representation>")
            .replace("\$Number\$", "\$Number%05d\$"))!!
        assertEquals(4, plan.segmentUrls.size)
        assertEquals("https://cdn.example.com/x/00001.mp4?a=1&b=2", plan.segmentUrls.first())
        assertNull(DashLive.parse(mpd.replace("r=\"2\"", "r=\"-1\"")))
    }

    @Test fun theIndexListsEverySegmentForSeeking() {
        val b = ByteBuffer.wrap(DashLive.sidx(44100, longArrayOf(10, 20), longArrayOf(300, 400)))
        assertEquals(32 + 24, b.int)
        assertEquals("sidx", String(ByteArray(4).also { b.get(it) }))
        assertEquals(0, b.int)
        assertEquals(1, b.int); assertEquals(44100, b.int); assertEquals(0, b.int); assertEquals(0, b.int)
        assertEquals(0, b.short.toInt()); assertEquals(2, b.short.toInt())
        assertEquals(300, b.int); assertEquals(10, b.int); assertEquals(0x90000000.toInt(), b.int)
        assertEquals(400, b.int); assertEquals(20, b.int)
    }

    @Test fun twoReadersAtDifferentPlacesDoNotFetchTheSameSegmentsAgain() {
        val fetched = ArrayList<String>()
        val live = DashLive(byteArrayOf(), listOf("s1", "s2", "s3"), longArrayOf(4, 4, 4)) { fetched += it; ByteArray(4) }
        val b = ByteArray(1)
        for (i in 0 until 4) { live.read(i.toLong(), b, 0, 1); live.read(8L + i, b, 0, 1) }
        assertEquals(listOf("s1", "s3"), fetched)
    }

    @Test fun theLiveFileReadsAcrossSegmentsAndFromAnyPosition() {
        val segs = mapOf("s1" to ByteArray(5) { (10 + it).toByte() }, "s2" to ByteArray(3) { (20 + it).toByte() })
        val fetched = mutableListOf<String>()
        val live = DashLive(byteArrayOf(1, 2), listOf("s1", "s2"), longArrayOf(5, 3)) { fetched += it; segs.getValue(it) }
        assertEquals(10, live.length)
        val all = ByteArray(10)
        var at = 0L
        while (true) {
            val n = live.read(at, all, at.toInt(), 4)
            if (n < 0) break
            at += n
        }
        assertArrayEquals(byteArrayOf(1, 2, 10, 11, 12, 13, 14, 20, 21, 22), all)
        // A seek into the second segment fetches only it.
        fetched.clear()
        val buf = ByteArray(2)
        assertEquals(2, live.read(8, buf, 0, 2))
        assertArrayEquals(byteArrayOf(21, 22), buf)
        assertEquals(-1, live.read(10, buf, 0, 2))
        assertEquals(emptyList<String>(), fetched) // s2 was the segment read last: still in memory
    }

    @Test fun aSegmentBeingFetchedHoldsNoOtherReadAndIsFetchedOnce() {
        val gate = java.util.concurrent.CountDownLatch(1)
        val fetched = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val live = DashLive(byteArrayOf(1, 2), listOf("s1", "s2"), longArrayOf(2, 2)) { url ->
            fetched += url
            if (url == "s1") gate.await()
            if (url == "s1") byteArrayOf(10, 11) else byteArrayOf(20, 21)
        }
        val warm = Thread { live.warm() }.apply { start() }
        while (fetched.isEmpty()) Thread.sleep(1)
        val waiting = arrayOfNulls<Int>(1)
        val reader = Thread { waiting[0] = live.read(2, ByteArray(2), 0, 2) }.apply { start() }
        // The second segment is read while the first one is still on its way.
        val buf = ByteArray(2)
        assertEquals(2, live.read(4, buf, 0, 2))
        assertArrayEquals(byteArrayOf(20, 21), buf)
        gate.countDown()
        warm.join(5_000); reader.join(5_000)
        assertEquals(2, waiting[0])
        assertEquals(listOf("s1", "s2"), fetched.toList()) // the reader of s1 waited for the warm-up's fetch
    }

    @Test fun theFirstSegmentFetchedAheadIsReadWithoutAnotherFetch() {
        val segs = mapOf("s1" to ByteArray(5) { (10 + it).toByte() }, "s2" to ByteArray(3))
        val fetched = mutableListOf<String>()
        val live = DashLive(byteArrayOf(1, 2), listOf("s1", "s2"), longArrayOf(5, 3)) { fetched += it; segs.getValue(it) }
        live.warm()
        live.warm() // already there: not fetched twice
        assertEquals(listOf("s1"), fetched)
        val buf = ByteArray(5)
        assertEquals(5, live.read(2, buf, 0, 5))
        assertArrayEquals(segs.getValue("s1"), buf)
        assertEquals(listOf("s1"), fetched)
    }

    @Test fun zeroByteSegmentsAreSkippedWithoutFetchingOrLooping() {
        val fetched = mutableListOf<String>()
        val segs = mapOf(
            "s0" to ByteArray(0),
            "s1" to byteArrayOf(10, 11, 12),
            "s2" to ByteArray(0),
            "s3" to ByteArray(0),
            "s4" to byteArrayOf(20, 21),
            "s5" to ByteArray(0),
        )
        val live = DashLive(
            head = byteArrayOf(1, 2),
            segmentUrls = listOf("s0", "s1", "s2", "s3", "s4", "s5"),
            segmentSizes = longArrayOf(0, 3, 0, 0, 2, 0),
        ) { url ->
            fetched += url
            segs.getValue(url)
        }
        assertEquals(7L, live.length)
        live.warm()
        assertEquals(listOf("s1"), fetched)

        val all = ByteArray(7)
        var at = 0L
        var reads = 0
        while (true) {
            reads++
            require(reads <= 20) { "read looped infinitely at $at" }
            val n = live.read(at, all, at.toInt(), 4)
            if (n < 0) break
            require(n > 0) { "read returned 0 before EOF at $at" }
            at += n
        }
        assertEquals(7L, at)
        assertArrayEquals(byteArrayOf(1, 2, 10, 11, 12, 20, 21), all)
        assertEquals(listOf("s1", "s4"), fetched)

        // Seeking directly to the offset shared by s2/s3/s4 reads s4 without fetching empty segments.
        val tail = ByteArray(2)
        assertEquals(2, live.read(5, tail, 0, 2))
        assertArrayEquals(byteArrayOf(20, 21), tail)
        assertEquals(listOf("s1", "s4"), fetched)

        // All-zero segments after head terminate cleanly at EOF.
        val emptyOnly = DashLive(byteArrayOf(9), listOf("e0", "e1"), longArrayOf(0, 0)) {
            error("0-byte segment $it should not be fetched")
        }
        emptyOnly.warm()
        assertEquals(-1, emptyOnly.read(1, ByteArray(4), 0, 4))
    }

    @Test fun sizeHandlesZeroByteAndRangeFallbackResponses() {
        val url = "https://cdn.example.com/seg.mp4"
        fun opened(code: Int, headers: Map<String, String> = emptyMap()): ExtensionMediaHttp.Opened {
            val rb = Response.Builder()
                .request(Request.Builder().url(url).build())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("HTTP $code")
                .body(ByteArray(0).toResponseBody())
            headers.forEach { (k, v) -> rb.header(k, v) }
            return ExtensionMediaHttp.Opened(rb.build(), url.toHttpUrl(), 0, 0L)
        }

        // HEAD 200 with Content-Length: 0 is accepted cleanly instead of failing range GET.
        assertEquals(0L, DashLive.size(url, emptyMap(), "ua") { method, _ ->
            if (method == "HEAD") opened(200, mapOf("Content-Length" to "0"))
            else error("GET range fallback should not be called when HEAD reports 0")
        })

        // HEAD 200 with positive Content-Length.
        assertEquals(1234L, DashLive.size(url, emptyMap(), "ua") { method, _ ->
            if (method == "HEAD") opened(200, mapOf("Content-Length" to "1234", "Content-Type" to "audio/mp4"))
            else error("unexpected $method")
        })

        // HEAD 405 falls back to GET bytes=0-0 -> 206 Content-Range bytes 0-0/4096.
        assertEquals(4096L, DashLive.size(url, emptyMap(), "ua") { method, range ->
            if (method == "HEAD") opened(405)
            else {
                assertEquals("bytes=0-0", range)
                opened(206, mapOf("Content-Range" to "bytes 0-0/4096", "Content-Type" to "audio/mp4"))
            }
        })

        // HEAD 405 -> GET bytes=0-0 returns 416 with bytes */0 for empty chunk.
        assertEquals(0L, DashLive.size(url, emptyMap(), "ua") { method, _ ->
            if (method == "HEAD") opened(405)
            else opened(416, mapOf("Content-Range" to "bytes */0"))
        })

        // HEAD 405 -> GET bytes=0-0 returns 200 with Content-Length: 0 for empty chunk.
        assertEquals(0L, DashLive.size(url, emptyMap(), "ua") { method, _ ->
            if (method == "HEAD") opened(405)
            else opened(200, mapOf("Content-Length" to "0"))
        })

        // text/* error page is rejected.
        try {
            DashLive.size(url, emptyMap(), "ua") { method, _ ->
                if (method == "HEAD") opened(200, mapOf("Content-Length" to "100", "Content-Type" to "text/html"))
                else opened(206, mapOf("Content-Range" to "bytes 0-0/100", "Content-Type" to "text/html"))
            }
            fail("Expected text/* response to be rejected")
        } catch (_: IOException) {
        }
    }
}
