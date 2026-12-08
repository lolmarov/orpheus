package com.music.spotui.extensions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StreamQualityCacheTest {

    @Test
    fun `normalizeUri strips query and pipe suffixes consistently`() {
        assertEquals(
            "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
            StreamQualityStore.normalizeUri("  spotify:track:4uLU6hMCjMI75M1A2tKUQC?si=abc  "),
        )
        assertEquals(
            "ytmusic:track:dQw4w9WgXcQ",
            StreamQualityStore.normalizeUri("ytmusic:track:dQw4w9WgXcQ|extra"),
        )
        assertEquals(
            "ytmusic:track:dQw4w9WgXcQ",
            StreamQualityStore.normalizeUri("ytmusic://track/dQw4w9WgXcQ?title=Rick&artist=Astley"),
        )
        assertEquals(
            "file:///storage/emulated/0/Music/song.flac",
            StreamQualityStore.normalizeUri("file:///storage/emulated/0/Music/song.flac"),
        )
        assertEquals("", StreamQualityStore.normalizeUri("   "))
    }

    @Test
    fun `caches resolved quality labels across repeated reads and normalized URIs`() {
        val store = StreamQualityStore()

        store.put("spotify:track:t1", "SP · AAC 128 kbit/s")
        store.put("ytmusic://track/v1?title=Test", "YM · OPUS 131 kbit/s")
        store.put("spotify:track:t2", "MC · FLAC 24/44.1")

        assertEquals("SP · AAC 128 kbit/s", store.get("spotify:track:t1"))
        assertEquals("SP · AAC 128 kbit/s", store.get("spotify:track:t1?context=album"))
        assertEquals("YM · OPUS 131 kbit/s", store.get("ytmusic:track:v1"))
        assertEquals("MC · FLAC 24/44.1", store.entries.value["spotify:track:t2"])
    }

    @Test
    fun `ignores blank uri and blank labels`() {
        val store = StreamQualityStore()

        store.put("", "SP · AAC 128 kbit/s")
        store.put("   ", "SP · AAC 128 kbit/s")
        store.put("spotify:track:t1", "   ")

        assertNull(store.get("spotify:track:t1"))
        assertEquals(emptyMap<String, String>(), store.entries.value)
    }

    @Test
    fun `invalidates single uri, prefix, and evicts oldest LRU entry`() {
        val store = StreamQualityStore(maxEntries = 2)

        store.put("spotify:track:1", "SP · AAC 128 kbit/s")
        store.put("ytmusic:track:2", "YM · OPUS 131 kbit/s")
        // Touch spotify:track:1 so ytmusic:track:2 becomes LRU
        assertEquals("SP · AAC 128 kbit/s", store.get("spotify:track:1"))

        store.put("spotify:track:3", "SP · Ogg Vorbis 320 kbit/s")
        assertNull(store.get("ytmusic:track:2"))
        assertEquals("SP · AAC 128 kbit/s", store.get("spotify:track:1"))
        assertEquals("SP · Ogg Vorbis 320 kbit/s", store.get("spotify:track:3"))

        store.invalidatePrefix("spotify:")
        assertNull(store.get("spotify:track:1"))
        assertNull(store.get("spotify:track:3"))
    }

    @Test
    fun `formatSpotifyLabel formats codec and kbps cleanly`() {
        assertEquals(
            "SP · AAC 128 kbit/s",
            StreamQualityStore.formatSpotifyLabel(128_000, "audio/mp4; codecs=\"mp4a.40.2\""),
        )
        assertEquals(
            "SP · Ogg Vorbis 320 kbit/s",
            StreamQualityStore.formatSpotifyLabel(320_000, "audio/ogg; codecs=\"vorbis\""),
        )
        assertEquals(
            "SP · Opus 160 kbit/s",
            StreamQualityStore.formatSpotifyLabel(160_000, "audio/webm; codecs=\"opus\""),
        )
        assertEquals(
            "SP · 96 kbit/s",
            StreamQualityStore.formatSpotifyLabel(96_000, ""),
        )
        assertNull(StreamQualityStore.formatSpotifyLabel(0, "audio/mp4"))
    }
}
