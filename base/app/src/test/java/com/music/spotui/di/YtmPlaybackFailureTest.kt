package com.music.spotui.di

import org.junit.Assert.*
import org.junit.Test

class YtmPlaybackFailureTest {
    @Test fun onlyRetrySameFailedNativeItemWhileIdle() {
        val failure = YtmPlaybackFailure("selected", signInRequired = true)
        assertTrue(failure.canRetry("ytm:selected", "selected", idle = true))
        assertFalse(failure.canRetry("ytm:stale", "selected", idle = true))
        assertFalse(failure.canRetry("ytm:selected", "new", idle = true))
        assertFalse(failure.canRetry("ytm:selected", null, idle = true))
        assertFalse(failure.canRetry("ytm:selected", "selected", idle = false))
        assertFalse(failure.canRetry("spotify:selected", "selected", idle = true))
    }
}
