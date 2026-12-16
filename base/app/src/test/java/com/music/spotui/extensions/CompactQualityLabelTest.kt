package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactQualityLabelTest {
    @Test fun flac24_441FromStructuredFields() {
        assertEquals(
            "Скачано · FLAC 24/44.1",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.flac",
                source = "Monochrome 24-bit · 44.1 kHz",
                extName = "Monochrome",
                bitDepth = 24,
                sampleRateHz = 44100,
                downloaded = "Скачано",
            ),
        )
    }

    @Test fun flac16_441FromLegacySourceString() {
        assertEquals(
            "Скачано · FLAC 16/44.1",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.flac",
                source = "Monochrome 16-bit · 44.1 kHz",
                downloaded = "Скачано",
            ),
        )
    }

    @Test fun lossyYouTubeMusicKbps() {
        assertEquals(
            "Скачано · AAC 131 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.m4a",
                source = "YouTube Music",
                bitrateKbps = 131,
                downloaded = "Скачано",
            ),
        )
    }

    @Test fun lossyYouTubeMusicEstimatedFromBytes() {
        // 131 kbps * 180s / 8 = ~2,947,500 bytes
        assertEquals(
            "Скачано · AAC 131 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.m4a",
                source = "YouTube Music",
                bytes = 2_947_500L,
                durationMs = 180_000L,
                downloaded = "Скачано",
            ),
        )
    }

    @Test fun downloadedOpusShowsKnownCodec() {
        assertEquals(
            "Скачано · Opus 129 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.opus",
                source = "Qobuz",
                bitrateKbps = 129,
                downloaded = "Скачано",
            ),
        )
    }

    @Test fun streamCompactLabel() {
        assertEquals(
            "MC · FLAC 24/96",
            ExtensionAudio.compactStreamLabel(
                providerName = "Monochrome",
                qualityLabel = "FLAC · 24-bit · 96 kHz",
            ),
        )
    }

    @Test fun streamLossyIncludesCodecAndBitrate() {
        assertEquals(
            "YT Music · OPUS 131 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "WEBM",
                exoBitrateKbps = 131,
            ),
        )
        assertEquals(
            "YT Music · OPUS 128 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "OPUS · YouTube Music · 128 kbit/s",
            ),
        )
        assertEquals(
            "YT Music · AAC 128 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "AAC 128 kbit/s",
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
