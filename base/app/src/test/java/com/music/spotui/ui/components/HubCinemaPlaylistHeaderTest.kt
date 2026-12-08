package com.music.spotui.ui.components

import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubCinemaPlaylistHeaderTest {

    @Test
    fun formatRuTrackCountHandlesAllRussianPluralForms() {
        assertEquals("0 треков", formatRuTrackCount(0))
        assertEquals("0 треков", formatRuTrackCount(-3))
        assertEquals("1 трек", formatRuTrackCount(1))
        assertEquals("2 трека", formatRuTrackCount(2))
        assertEquals("3 трека", formatRuTrackCount(3))
        assertEquals("4 трека", formatRuTrackCount(4))
        assertEquals("5 треков", formatRuTrackCount(5))
        assertEquals("10 треков", formatRuTrackCount(10))
        assertEquals("11 треков", formatRuTrackCount(11))
        assertEquals("12 треков", formatRuTrackCount(12))
        assertEquals("14 треков", formatRuTrackCount(14))
        assertEquals("20 треков", formatRuTrackCount(20))
        assertEquals("21 трек", formatRuTrackCount(21))
        assertEquals("22 трека", formatRuTrackCount(22))
        assertEquals("25 треков", formatRuTrackCount(25))
        assertEquals("101 трек", formatRuTrackCount(101))
        assertEquals("111 треков", formatRuTrackCount(111))
        assertEquals("112 треков", formatRuTrackCount(112))
        assertEquals("121 трек", formatRuTrackCount(121))
        assertEquals("1 001 трек", formatRuTrackCount(1001))
        assertEquals("1 234 трека", formatRuTrackCount(1234))
    }

    @Test
    fun cinemaBackdropAlphaLowersOpacityBelowAndroid12() {
        assertEquals(0.45f, cinemaBackdropAlpha(26), 0.0001f)
        assertEquals(0.45f, cinemaBackdropAlpha(30), 0.0001f)
        assertEquals(0.68f, cinemaBackdropAlpha(31), 0.0001f)
        assertEquals(0.68f, cinemaBackdropAlpha(35), 0.0001f)
        assertEquals(4, CINEMA_BACKDROP_BLUR_DP)
    }

    @Test
    fun selectCinemaBackdropCoversUpscalesAndPrefersHighResOverSmallThumbnails() {
        val tracks = listOf(
            SongsModel(id = 1, title = "Tiny Google", album = "", singer = "A", coverUri = "https://lh3.googleusercontent.com/t1=w60-h60-l90-rj", url = "ytmusic:track:vid12345678"),
            SongsModel(id = 2, title = "Tiny Custom", album = "", singer = "B", coverUri = "https://cdn.example.com/art=w120-h120", url = "spotify:track:sp2"),
            SongsModel(id = 3, title = "Spotify 300", album = "", singer = "C", coverUri = "https://i.scdn.co/image/ab67616d00001e02deadbeef", url = "spotify:track:sp3"),
            SongsModel(id = 4, title = "Bare YTM", album = "", singer = "D", coverUri = "", url = "ytmusic:track:dQw4w9WgXcQ"),
        )
        val picked = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks)
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/t1=w600-h600-l90-rj",
                "https://i.scdn.co/image/ab67616d0000b273deadbeef",
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            ),
            picked,
        )
        assertFalse(picked.any { it.contains("=w120-h120") })
        assertTrue(picked.none(::isLowResCoverUrl))
    }

    @Test
    fun selectCinemaBackdropCoversSkipsLowResAndUsesUpscaledPageCoverFallback() {
        val mixedRes = listOf(
            SongsModel(id = 1, title = "LowYtDefault", album = "", singer = "A", coverUri = "https://i.ytimg.com/vi/vidLOWRES11/default.jpg", url = "ytmusic:track:vidLOWRES11"),
            SongsModel(id = 2, title = "Sp64Upscaled", album = "", singer = "B", coverUri = "https://i.scdn.co/image/ab67616d00004851abcd", url = "spotify:track:1"),
            SongsModel(id = 3, title = "Sp640", album = "", singer = "C", coverUri = "https://i.scdn.co/image/ab67616d0000b273ef01", url = "spotify:track:2"),
        )
        val fromMixed = selectCinemaBackdropCovers(pageCoverUri = "", tracks = mixedRes)
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67616d0000b273abcd",
                "https://i.scdn.co/image/ab67616d0000b273ef01",
                "https://i.ytimg.com/vi/vidLOWRES11/default.jpg",
            ),
            fromMixed,
        )

        val fallback = selectCinemaBackdropCovers(
            pageCoverUri = "https://lh3.googleusercontent.com/pl=w120-h120-l90-rj",
            tracks = emptyList(),
        )
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
            ),
            fallback,
        )
    }

    @Test
    fun selectCinemaBackdropCoversSupportsMosaic5AndGallery6HighResSets() {
        val tracks = (1..8).map { i ->
            SongsModel(
                id = i,
                title = "Track $i",
                album = "",
                singer = "Artist $i",
                coverUri = "https://lh3.googleusercontent.com/art$i=w60-h60-l90-rj",
                url = "ytmusic:track:vid${10000000 + i}",
            )
        }
        val mosaic5 = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks, targetCount = 5)
        assertEquals(5, mosaic5.size)
        assertEquals(5, mosaic5.distinct().size)
        assertTrue(mosaic5.all { it.contains("=w600-h600") })

        val gallery6 = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks, targetCount = 6)
        assertEquals(6, gallery6.size)
        assertEquals(6, gallery6.distinct().size)
        assertTrue(gallery6.none(::isLowResCoverUrl))
    }
}
