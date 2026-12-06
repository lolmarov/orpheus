package com.music.spotui.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipHushStateTest {

    @Test
    fun `track switch resets hushed state so next song audio is not left muted`() {
        val state = ClipHushState()

        assertTrue(state.transition(on = true, track = "spotify:track:A"))
        assertTrue(state.hushed)
        assertTrue(state.hushWanted)

        // Same track, already hushed -> no-op
        assertFalse(state.transition(on = true, track = "spotify:track:A"))

        // Track switch triggers prepare/onAudioBuffering -> must un-hush
        assertTrue(state.transition(on = false, track = "spotify:track:B"))
        assertFalse(state.hushed)
        assertFalse(state.hushWanted)

        // Repeated un-hush -> no-op
        assertFalse(state.transition(on = false, track = "spotify:track:B"))
    }
}
