package com.music.spotui.data.offline

import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FirstStreamKeyTest {
    @Test fun resolvesOnlyColdItemsAndNeverMixesFormats() {
        var calls = 0
        fun cold(): String { calls++; return "itag251" }
        assertEquals("ytm:native:v:itag140", ExtStreamCache.openKey("v", "itag140", "itag251", ::cold))
        assertEquals("ytm:native:v:itag250", ExtStreamCache.openKey("v", null, "itag250", ::cold))
        assertNull(ExtStreamCache.openKey("", null, null, ::cold))
        assertEquals(0, calls)
        assertEquals("ytm:native:v:itag251", ExtStreamCache.openKey("v", null, null, ::cold))
        assertEquals(1, calls)
        assertNull(ExtStreamCache.openKey("v", null, null) { null })
    }
}
