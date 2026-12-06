package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Test

class CompactQualityLabelTest {
    @Test fun flac24_441FromStructuredFields() {
        assertEquals(
            "MC · FLAC 24/44.1",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.flac",
                source = "Monochrome 24-bit · 44.1 kHz",
                extName = "Monochrome",
                bitDepth = 24,
                sampleRateHz = 44100,
            ),
        )
    }

    @Test fun flac16_441FromLegacySourceString() {
        assertEquals(
            "MC · FLAC 16/44.1",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.flac",
                source = "Monochrome 16-bit · 44.1 kHz",
            ),
        )
    }

    @Test fun lossyYouTubeMusicKbps() {
        assertEquals(
            "YM · 131 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.m4a",
                source = "YouTube Music",
                bitrateKbps = 131,
            ),
        )
    }

    @Test fun lossyYouTubeMusicEstimatedFromBytes() {
        // 131 kbps * 180s / 8 = ~2,947,500 bytes
        assertEquals(
            "YM · 131 kbit/s",
            ExtensionAudio.compactDownloadedLabel(
                file = "abc.m4a",
                source = "YouTube Music",
                bytes = 2_947_500L,
                durationMs = 180_000L,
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
            "YM · OPUS 131 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "WEBM",
                exoBitrateKbps = 131,
            ),
        )
        assertEquals(
            "YM · OPUS 128 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "OPUS · YouTube Music · 128 kbit/s",
            ),
        )
        assertEquals(
            "YM · AAC 128 kbit/s",
            ExtensionAudio.compactStreamLabel(
                providerName = "YouTube Music",
                qualityLabel = "AAC 128 kbit/s",
            ),
        )
    }
}
