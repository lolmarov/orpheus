package com.music.spotui.ui.components

import org.junit.Assert.assertEquals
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
        assertEquals(0.36f, cinemaBackdropAlpha(26), 0.0001f)
        assertEquals(0.36f, cinemaBackdropAlpha(30), 0.0001f)
        assertEquals(0.54f, cinemaBackdropAlpha(31), 0.0001f)
        assertEquals(0.54f, cinemaBackdropAlpha(35), 0.0001f)
    }
}
