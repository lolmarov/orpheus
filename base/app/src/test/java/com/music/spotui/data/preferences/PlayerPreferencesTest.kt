package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerPreferencesTest {

    @Test
    fun `preferred mode parses clip and defaults to audio`() {
        assertEquals(PreferredMediaMode.CLIP, PreferredMediaMode.parse("CLIP"))
        assertEquals(PreferredMediaMode.CLIP, PreferredMediaMode.parse("clip"))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse("AUDIO"))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse(null))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse("UNKNOWN"))
    }

    @Test
    fun `clip quality parses known tiers and defaults to auto`() {
        assertEquals(ClipQuality.AUTO, ClipQuality.parse(null))
        assertEquals(ClipQuality.AUTO, ClipQuality.parse("unknown"))
        assertEquals(ClipQuality.P1080, ClipQuality.parse("p1080"))
        assertEquals(ClipQuality.P720, ClipQuality.parse("P720"))
        assertEquals(ClipQuality.P480, ClipQuality.parse("P480"))
        assertEquals(ClipQuality.P360, ClipQuality.parse("P360"))
    }
}
