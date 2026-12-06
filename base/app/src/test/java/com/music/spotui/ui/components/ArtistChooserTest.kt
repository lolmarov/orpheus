package com.music.spotui.ui.components

import app.myspoti.api.ArtistRef
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtistChooserTest {
    @Test
    fun `artistIdOf preserves ytmusic artist prefix and strips spotify prefix`() {
        assertEquals("ytmusic:artist:UC_ytm_id", ArtistChooser.artistIdOf(ArtistRef("ytmusic:artist:UC_ytm_id", "Daft Punk")))
        assertEquals("sp_id_123", ArtistChooser.artistIdOf(ArtistRef("spotify:artist:sp_id_123", "Daft Punk")))
        assertEquals("", ArtistChooser.artistIdOf(ArtistRef("", "Unknown")))
    }
}
