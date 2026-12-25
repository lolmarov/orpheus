package com.music.spotui.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The yt_trace line format: exact, deterministic timing, and nothing private leaks. */
class YtMetadataTraceTest {
    @Test fun elapsedIsDeterministicAndNeverNegative() {
        assertEquals(250L, YtMetadataTrace.elapsedMs(1_000_000_000L, 1_250_000_000L))
        assertEquals(0L, YtMetadataTrace.elapsedMs(5L, 1L))
        assertEquals(0L, YtMetadataTrace.elapsedMs(7L, 7L))
    }

    @Test fun infoLineHasExactPrefixAndFields() {
        val line = YtMetadataTrace.infoLine(
            ref = "t1", op = 3L, elapsedMs = 42L, result = "ok",
            fresh = false, owner = true, audio = 1, video = 0, videoOnly = 5,
        )
        assertEquals(
            "yt_trace: ref=t1 stage=info op=3 elapsedMs=42 result=ok fresh=false owner=true audio=1 video=0 videoOnly=5",
            line,
        )
    }

    @Test fun infoLineMarksReuseAndFailure() {
        val line = YtMetadataTrace.infoLine("t2", 4L, 0L, "IOException", fresh = true, owner = false, audio = 0, video = 0, videoOnly = 0)
        assertTrue(line, line.startsWith("yt_trace: ref=t2 stage=info "))
        assertTrue(line, line.contains("result=IOException"))
        assertTrue(line, line.contains("fresh=true"))
        assertTrue(line, line.contains("owner=false"))
    }

    @Test fun httpLineHasExactFieldsAndOnlyExceptionClass() {
        val ok = YtMetadataTrace.httpLine("t1", 3L, 0, "player", 200, 17L, null)
        assertEquals("yt_trace: ref=t1 stage=http op=3 index=0 endpoint=player status=200 elapsedMs=17 error=none", ok)
        val err = YtMetadataTrace.httpLine("t1", 3L, 1, "other", 0, 5L, "SocketTimeoutException")
        assertEquals("yt_trace: ref=t1 stage=http op=3 index=1 endpoint=other status=0 elapsedMs=5 error=SocketTimeoutException", err)
    }

    @Test fun timingLineCarriesIndexAndDurations() {
        val line = YtMetadataTrace.timingLine("t1", 3L, 0, dnsMs = 5L, connectMs = 8L, tlsMs = 12L, headersMs = 40L)
        assertEquals("yt_trace: ref=t1 stage=http_timing op=3 index=0 dnsMs=5 connectMs=8 tlsMs=12 reused=false headersMs=40", line)
    }

    @Test fun timingLineDistinguishesRequestsSharingAnOp() {
        val first = YtMetadataTrace.timingLine("t1", 3L, 0, dnsMs = 5L, connectMs = 8L, tlsMs = 12L, headersMs = 40L)
        val second = YtMetadataTrace.timingLine("t1", 3L, 1, dnsMs = 6L, connectMs = 9L, tlsMs = 13L, headersMs = 41L)
        assertTrue(first, first.contains(" op=3 index=0 "))
        assertTrue(second, second.contains(" op=3 index=1 "))
        assertTrue("two requests under one op must differ: $first vs $second", first != second)
    }

    @Test fun scopedHttpRestoresPreviousScopeAfterNestedCall() {
        YtMetadataTrace.scopedHttp("outer", 10L) {
            assertEquals("outer", YtMetadataTrace.currentRef())
            assertEquals(10L, YtMetadataTrace.currentOp())
            assertEquals(0, YtMetadataTrace.nextHttpIndex())
            val inner = YtMetadataTrace.scopedHttp("inner", 11L) {
                assertEquals("inner", YtMetadataTrace.currentRef())
                assertEquals(11L, YtMetadataTrace.currentOp())
                assertEquals(0, YtMetadataTrace.nextHttpIndex())
                "inner-result"
            }
            assertEquals("inner-result", inner)
            assertEquals("outer", YtMetadataTrace.currentRef())
            assertEquals(10L, YtMetadataTrace.currentOp())
            assertEquals(1, YtMetadataTrace.nextHttpIndex())
        }
        assertEquals(null, YtMetadataTrace.currentRef())
        assertEquals(null, YtMetadataTrace.currentOp())
        assertEquals(null, YtMetadataTrace.nextHttpIndex())
    }

    @Test fun opsAreUniqueAndIncreasing() {
        val a = YtMetadataTrace.nextOp()
        val b = YtMetadataTrace.nextOp()
        assertTrue("op must increase: $a then $b", b > a)
    }

    @Test fun endpointLabelsAreAllowlistedAndLeakNothing() {
        val allowed = setOf("player", "next", "search", "browse", "other")
        val urls = listOf(
            "https://www.youtube.com/youtubei/v1/player?key=SECRET123&sig=abc",
            "https://music.youtube.com/youtubei/v1/next?prettyPrint=false",
            "https://www.youtube.com/youtubei/v1/search?q=some+title",
            "https://www.youtube.com/youtubei/v1/browse?browseId=UC123",
            "https://rr1---sn-abc.googlevideo.com/videoplayback?id=AbCdEfGhI_1",
            "https://www.youtube.com/watch?v=AbCdEfGhI_1",
        )
        for (u in urls) {
            val label = YtMetadataTrace.endpointLabel(u)
            assertTrue("label '$label' for $u", label in allowed)
            assertFalse("label leaked scheme: $label", label.contains("http"))
            assertFalse("label leaked host: $label", label.contains("googlevideo"))
            assertFalse("label leaked id: $label", label.contains("AbCdEfGhI_1"))
        }
    }

    @Test fun traceLinesNeverContainUrlHostIdCookieOrTitle() {
        // A real-ish player URL carrying a token: only its coarse label may reach the line.
        val url = "https://www.youtube.com/youtubei/v1/player?key=SECRET123&cookie=sp_dc%3Dxyz"
        val label = YtMetadataTrace.endpointLabel(url)
        val lines = listOf(
            YtMetadataTrace.infoLine("t1", 1L, 9L, "ok", fresh = true, owner = true, audio = 2, video = 1, videoOnly = 3),
            YtMetadataTrace.httpLine("t1", 1L, 0, label, 200, 9L, null),
            YtMetadataTrace.timingLine("t1", 1L, 0, 3L, 4L, 5L, 9L),
        )
        for (bad in listOf("SECRET123", "sp_dc", "cookie", "https://", "youtube", "googlevideo", "AbCdEfGhI_1")) {
            for (line in lines) assertFalse("'$bad' leaked in: $line", line.contains(bad))
        }
    }
}
