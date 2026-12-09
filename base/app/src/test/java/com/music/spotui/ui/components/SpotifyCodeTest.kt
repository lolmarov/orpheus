package com.music.spotui.ui.components

import com.music.spotui.data.preferences.AppMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpotifyCodeTest {

    @Test
    fun `shouldShowCodeSheet allows only native Spotify mode with spotify uri`() {
        assertTrue(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "spotify:track:abc"))
        assertTrue(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "spotify:playlist:pl1"))
        assertTrue(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "spotify:album:al1"))
        assertTrue(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "spotify:artist:ar1"))

        assertFalse(SpotifyCode.shouldShowCodeSheet(AppMode.HUB, "spotify:track:abc"))
        assertFalse(SpotifyCode.shouldShowCodeSheet(AppMode.YTM, "spotify:track:abc"))
        assertFalse(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "ytmusic:track:dQw4w9WgXcQ"))
        assertFalse(SpotifyCode.shouldShowCodeSheet(AppMode.HUB, "ytmusic:playlist:VLPL123"))
        assertFalse(SpotifyCode.shouldShowCodeSheet(AppMode.SPOTIFY, "https://open.spotify.com/track/abc"))
    }

    @Test
    fun `ShareTarget link formats both Spotify and YT Music URIs`() {
        assertEquals(
            "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
            ShareTarget("spotify:track:4uLU6hMCjMI75M1A2tKUQC", "T").link,
        )
        assertEquals(
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            ShareTarget("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M", "P").link,
        )
        assertEquals(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            ShareTarget("ytmusic:track:dQw4w9WgXcQ|extra", "YTM").link,
        )
        assertEquals(
            "https://music.youtube.com/playlist?list=PL12345",
            ShareTarget("ytmusic:playlist:VLPL12345", "YTM Pl").link,
        )
        assertEquals(
            "https://music.youtube.com/browse/MPREb_123",
            ShareTarget("ytmusic:album:MPREb_123", "YTM Alb").link,
        )
        assertEquals(
            "https://music.youtube.com/channel/UC123",
            ShareTarget("ytmusic:artist:UC123", "YTM Art").link,
        )
        assertEquals(
            "https://music.youtube.com/channel/UC123",
            ShareTarget("https://music.youtube.com/channel/UC123", "YTM Art").link,
        )
    }
}
