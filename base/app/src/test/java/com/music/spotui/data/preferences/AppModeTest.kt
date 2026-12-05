package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class AppModeTest {
    @Test
    fun parseReturnsExpectedModesAndDefaultsToHub() {
        assertEquals(AppMode.HUB, AppMode.parse(null))
        assertEquals(AppMode.HUB, AppMode.parse(""))
        assertEquals(AppMode.HUB, AppMode.parse("UNKNOWN"))
        assertEquals(AppMode.HUB, AppMode.parse("HUB"))
        assertEquals(AppMode.YTM, AppMode.parse("YTM"))
        assertEquals(AppMode.SPOTIFY, AppMode.parse("SPOTIFY"))
        assertEquals(3, AppMode.entries.size)
    }
}
