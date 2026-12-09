package com.music.spotui.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackRowCoverTest {

    @Test
    fun `uses track own cover when present`() {
        val resolved = resolveTrackRowCoverUri(
            songCoverUri = "https://i.scdn.co/image/ab67616d0000b273track",
            songUrl = "spotify:track:123",
            contextCoverUri = "https://i.scdn.co/image/ab67616d0000b273album",
        )
        assertEquals("https://i.scdn.co/image/ab67616d0000b273track", resolved)
    }

    @Test
    fun `falls back to album cover when album track has blank coverUri`() {
        val resolved = resolveTrackRowCoverUri(
            songCoverUri = "   ",
            songUrl = "spotify:track:123",
            contextCoverUri = "https://i.scdn.co/image/ab67616d0000b273album",
        )
        assertEquals("https://i.scdn.co/image/ab67616d0000b273album", resolved)
    }

    @Test
    fun `converts spotify image uri fallback and upgrades ytm cover`() {
        val spotifyResolved = resolveTrackRowCoverUri(
            songCoverUri = "",
            songUrl = "spotify:track:123",
            contextCoverUri = "spotify:image:ab67616d0000b273deadbeef",
        )
        assertEquals("https://i.scdn.co/image/ab67616d0000b273deadbeef", spotifyResolved)

        val ytmResolved = resolveTrackRowCoverUri(
            songCoverUri = "",
            songUrl = "ytmusic:track:dQw4w9WgXcQ",
            contextCoverUri = "https://lh3.googleusercontent.com/art=w120-h120-l90-rj",
        )
        assertEquals("https://lh3.googleusercontent.com/art=w600-h600-l90-rj", ytmResolved)
    }
}
