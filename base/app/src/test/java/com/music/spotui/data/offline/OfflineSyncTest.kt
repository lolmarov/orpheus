package com.music.spotui.data.offline

import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.OfflineModePref
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class OfflineSyncTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("offline-sync-test").toFile()
        File(tempRoot, "audio").mkdirs()
        File(tempRoot, "covers").mkdirs()
        OfflineStore.load(tempRoot)
    }

    @After
    fun tearDown() {
        OfflineStore.load(Files.createTempDirectory("offline-sync-empty").toFile())
        tempRoot.deleteRecursively()
    }

    private fun seedTrack(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        fileName: String = "${trackId.replace(':', '_')}.flac",
        kind: String = OfflineTrack.KIND_MUSIC,
    ): OfflineTrack {
        File(tempRoot, "audio/$fileName").writeText("audio-bytes")
        return OfflineTrack(
            trackId = trackId,
            title = title,
            artist = artist,
            album = "Test Album",
            albumId = "alb1",
            durationMs = durationMs,
            coverUrl = "https://example.com/cover.jpg",
            file = fileName,
            cover = "",
            source = "Monochrome FLAC",
            verified = true,
            bytes = 1234L,
            addedAt = 1000L,
            kind = kind,
        )
    }

    @Test
    fun `canonicalUri normalizes Spotify and YTM collection URIs consistently`() {
        assertEquals("spotify:collection:tracks", OfflineCollections.canonicalUri("spotify:collection"))
        assertEquals("spotify:collection:tracks", OfflineCollections.canonicalUri("spotify:collection:tracks"))
        assertEquals("spotify:playlist:abc123", OfflineCollections.canonicalUri("spotify:playlist:abc123?si=xyz"))
        assertEquals("spotify:album:alb99", OfflineCollections.canonicalUri("spotify:album:alb99?si=1"))
        assertEquals("ytmusic:collection:liked", OfflineCollections.canonicalUri("ytmusic:collection:liked"))
        assertEquals("ytmusic:collection:liked", OfflineCollections.canonicalUri("ytmusic:playlist:LM"))
        assertEquals("ytmusic:collection:liked", OfflineCollections.canonicalUri("ytmusic:playlist:VLLM"))
        assertEquals("ytmusic:playlist:PL123", OfflineCollections.canonicalUri("ytmusic:playlist:VLPL123"))
        assertEquals("ytmusic:playlist:PL123", OfflineCollections.canonicalUri("ytmusic:playlist:PL123"))
        assertEquals("ytmusic:album:MPREb_123", OfflineCollections.canonicalUri("ytmusic:album:MPREb_123"))

        assertEquals("ytmusic:collection:liked", OfflineModePref.canonicalKey("ytmusic:playlist:VLLM"))
        assertEquals("ytmusic:playlist:PL123", OfflineModePref.canonicalKey("ytmusic:playlist:VLPL123"))
    }

    @Test
    fun `findDownloaded matches across Spotify and YouTube Music by normalized metadata and updates on add and remove`() {
        val spotifyFlac = seedTrack(
            trackId = "spTrack123",
            title = "Blinding Lights (Remastered 2020)",
            artist = "The Weeknd",
            durationMs = 200_000L,
        )
        OfflineStore.add(spotifyFlac)

        val ytmVariant = SongsModel(
            id = 42,
            title = "Blinding Lights (Official Audio)",
            album = "After Hours",
            singer = "The Weeknd - Topic",
            coverUri = "",
            url = "ytmusic:track:ytVid999",
            spotifyTrackId = "",
            durationMs = 202_500, // +2.5s within +-4s window
        )

        val matched = OfflineStore.findDownloaded(ytmVariant)
        assertNotNull(matched)
        assertEquals("spTrack123", matched?.trackId)
        assertTrue(OfflineStore.isDownloaded(ytmVariant))
        assertEquals(OfflineStatus.Done, OfflineStore.statusOf(ytmVariant))

        // Removing the track clears the index so it no longer matches.
        OfflineStore.remove("spTrack123")
        assertNull(OfflineStore.findDownloaded(ytmVariant))
        assertFalse(OfflineStore.isDownloaded(ytmVariant))
    }

    @Test
    fun `findDownloaded rejects tracks outside 4s duration window or with mismatched version tags`() {
        val studio = seedTrack(
            trackId = "ytm:dQw4w9WgXcQ",
            title = "Never Gonna Give You Up",
            artist = "Rick Astley",
            durationMs = 213_000L,
        )
        OfflineStore.add(studio)

        // Exact YTM song matches directly.
        val exactYtm = SongsModel(
            id = 1,
            title = "Never Gonna Give You Up",
            album = "",
            singer = "Rick Astley",
            coverUri = "",
            url = "ytmusic:track:dQw4w9WgXcQ",
            spotifyTrackId = "",
            durationMs = 213_000,
        )
        assertTrue(OfflineStore.isDownloaded(exactYtm))

        // Spotify equivalent within 3s matches across services.
        val spotifyMatch = SongsModel(
            id = 2,
            title = "Never Gonna Give You Up",
            album = "",
            singer = "Rick Astley",
            coverUri = "",
            url = "spotify:track:4PTG3Z6ehGkBFwjybzWkR8",
            spotifyTrackId = "4PTG3Z6ehGkBFwjybzWkR8",
            durationMs = 215_000,
        )
        assertEquals("ytm:dQw4w9WgXcQ", OfflineStore.findDownloaded(spotifyMatch)?.trackId)

        // > 4s delta rejected.
        val tooLong = spotifyMatch.copy(spotifyTrackId = "other1", durationMs = 220_000)
        assertNull(OfflineStore.findDownloaded(tooLong))

        // Remix/Live/Acoustic/Slowed rejected.
        val remix = spotifyMatch.copy(spotifyTrackId = "other2", title = "Never Gonna Give You Up (Remix)")
        val live = spotifyMatch.copy(spotifyTrackId = "other3", title = "Never Gonna Give You Up (Live)")
        val slowed = spotifyMatch.copy(spotifyTrackId = "other4", title = "Never Gonna Give You Up (Slowed)")
        assertNull(OfflineStore.findDownloaded(remix))
        assertNull(OfflineStore.findDownloaded(live))
        assertNull(OfflineStore.findDownloaded(slowed))
    }
}
