package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class StreamHeaderTest {
    @Test fun onlyNativeMayOverridePlatformAgent() {
        val headers = mapOf("user-agent" to "native")
        assertEquals("native", streamUserAgent(true, headers, "platform"))
        assertEquals("platform", streamUserAgent(false, headers, "platform"))
        assertEquals("platform", streamUserAgent(true, emptyMap(), "platform"))
    }
}
