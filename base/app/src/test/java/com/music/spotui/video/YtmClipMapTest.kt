package com.music.spotui.video

import app.myspoti.ytmusic.YtmParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Provider-supplied counterpart segment maps become song→video offsets without any audio download. */
class YtmClipMapTest {

    private fun seg(primary: Long, counterpart: Long, duration: Long) =
        YtmParse.CounterpartSegment(primary, counterpart, duration)

    @Test fun providerMapUsesPairedStartMinusOriginalStart() {
        val map = ytmProviderMap(
            listOf(
                seg(0, 15_000, 50_000),
                seg(50_000, 65_000, 150_000),
            ),
        ) ?: error("expected provider map")
        assertEquals(2, map.segments.size)
        assertEquals(15_000L, map.segments[0].offsetMs)
        assertEquals(15_000L, map.segments[1].offsetMs)
        assertEquals(15_000L, map.toVideo(0))
        assertEquals(64_999L, map.toVideo(49_999))
        assertEquals(65_000L, map.toVideo(50_000))
    }

    @Test fun offsetsMayChangeBetweenSegments() {
        val map = ytmProviderMap(
            listOf(
                seg(0, 0, 60_000),
                seg(60_000, 90_000, 60_000),
            ),
        ) ?: error("expected provider map")
        assertEquals(30_000L, map.toVideo(30_000))
        assertEquals(59_999L, map.toVideo(59_999))
        assertEquals(90_000L, map.toVideo(60_000))
        assertEquals(120_000L, map.toVideo(90_000))
        assertEquals(59_999L, map.toSong(59_999))
        assertEquals(59_999L, map.toSong(60_000))
        assertEquals(60_000L, map.toSong(90_000))
        assertEquals(90_000L, map.toSong(120_000))
        assertEquals(59_999L, map.toSong(61_000))
    }

    @Test fun pairedStartMayPrecedeTheOriginal() {
        val map = ytmProviderMap(listOf(seg(10_000, 0, 50_000)))
            ?: error("expected provider map")
        assertEquals(-10_000L, map.segments.single().offsetMs)
        assertEquals(0L, map.toVideo(10_000))
        assertEquals(10_000L, map.toVideo(20_000))
        assertEquals(10_000L, map.toSong(0))
    }

    @Test fun noMapOrMalformedSegmentsDoNotRouteToTheFastPath() {
        val url = "https://www.youtube.com/watch?v=clip0000001"
        assertNull(ytmProviderReady("ytm:track000001", url, emptyList()))
        assertNull(ytmProviderReady("ytm:track000001", url, listOf(seg(0, 0, 0))))
        assertNull(ytmProviderReady("ytm:track000001", url, listOf(seg(-1, 0, 10_000))))
        assertNull(ytmProviderReady("ytm:track000001", url, listOf(seg(Long.MAX_VALUE, 0, 10_000))))
        assertNull(ytmProviderMap(emptyList()))
    }

    @Test fun providerMapIsCompleteBeforeAnyAudioIsDownloaded() {
        val ready = ytmProviderReady(
            "ytm:track000001",
            "https://www.youtube.com/watch?v=clip0000001",
            listOf(seg(0, 15_000, 50_000)),
        ) ?: error("expected provider-ready state")
        assertTrue(ready.mapComplete)
        assertNull(ready.refinementToken)
        assertEquals("ytm:track000001", ready.trackId)
        assertEquals("https://www.youtube.com/watch?v=clip0000001", ready.videoUrl)
        assertEquals(1, ready.map.segments.size)
        assertEquals(15_000L, ready.map.toVideo(0))
    }
}
