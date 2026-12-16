package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExtensionAudioLabelTest {

    @Test
    fun `compactDownloadedLabel formats M4A and AAC as AAC`() {
        assertEquals(
            "Скачано · AAC 131 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "track.m4a",
                source = "YouTube Music",
                bitrateKbps = 131,
                downloaded = "Скачано",
            ),
        )
        assertEquals(
            "Downloaded · AAC 256 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "track.aac",
                source = "YouTube Music",
                bitrateKbps = 256,
                downloaded = "Downloaded",
            ),
        )
        assertEquals(
            "Downloaded · AAC",
            ExtensionAudio.compactDownloadedLabel(
                file = "track.m4a",
                source = "YouTube Music",
                downloaded = "Downloaded",
            ),
        )
    }

    @Test
    fun `compactDownloadedLabel formats OGG and VORBIS as Ogg`() {
        assertEquals(
            "Скачано · Ogg 192 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "track.ogg",
                source = "Extension",
                bitrateKbps = 192,
                downloaded = "Скачано",
            ),
        )
        assertEquals(
            "Downloaded · Ogg",
            ExtensionAudio.compactDownloadedLabel(
                file = "track.vorbis",
                source = "Extension",
                downloaded = "Downloaded",
            ),
        )
    }

    @Test
    fun `online providerAbbr and compactStreamLabel never expose QB or Qobuz`() {
        assertNull(ExtensionAudio.providerAbbr("Qobuz"))
        assertNull(ExtensionAudio.providerAbbr("qobuz"))
        assertNull(ExtensionAudio.providerAbbr("QB"))

        assertEquals(
            "FLAC 24/96",
            ExtensionAudio.compactStreamLabel(
                providerName = "Qobuz",
                qualityLabel = "FLAC · 24-bit · 96 kHz",
            ),
        )
        assertEquals(
            "",
            ExtensionAudio.compactStreamLabel(
                providerName = "Qobuz",
                qualityLabel = "Qobuz",
            ),
        )
        assertEquals(
            "",
            ExtensionAudio.compactStreamLabel(
                providerName = "QB",
                qualityLabel = "QB",
            ),
        )
        assertEquals(
            "YT Music · OPUS 131 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "WEBM",
                exoBitrateKbps = 131,
            ),
        )
        assertEquals(
            "Spotify · AAC 160 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "Spotify",
                qualityLabel = "AAC 160 kbit/s",
            ),
        )
    }
}
