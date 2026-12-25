package com.music.spotui.video

import com.music.spotui.data.preferences.PreferredMediaMode
import org.junit.Assert.*
import org.junit.Test

class YtmResumeModeTest {
    @Test fun retryFollowsSelectedModeAndCurrentItemOnly() {
        val clip = MediaSessionState(
            trackKey = "ytm:recording", clipFailed = true,
            preferredMode = PreferredMediaMode.CLIP, playIntent = true,
            playerScreenAttached = true, appVisible = true,
        )
        assertTrue(clip.needsVideoRetryOnResume("ytm:recording"))
        assertFalse(clip.needsVideoRetryOnResume("ytm:previous"))
        assertFalse(clip.copy(clipFailed = false).needsVideoRetryOnResume("ytm:recording"))
        assertFalse(clip.copy(playIntent = false).needsVideoRetryOnResume("ytm:recording"))
        assertFalse(clip.copy(hasRemoteDevice = true).needsVideoRetryOnResume("ytm:recording"))
        assertFalse(clip.copy(preferredMode = PreferredMediaMode.AUDIO).needsVideoRetryOnResume("ytm:recording"))
        assertFalse(clip.copy(dataSaverActive = true).needsVideoRetryOnResume("ytm:recording"))
    }
}
