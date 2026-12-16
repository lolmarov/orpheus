package com.music.spotui.di

import android.app.Application
import android.net.Uri
import app.myspoti.extensions.Action
import app.myspoti.extensions.ActionRequest
import app.myspoti.extensions.Manifest
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineCollection
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.offline.PendingCollectionSnapshot
import com.music.spotui.data.offline.SnapshotUpdateStatus
import com.music.spotui.extensions.Extensions
import com.music.spotui.ui.screens.visibleExtensionAsks
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlayerHybridAuditTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("player-hybrid-audit").toFile()
        File(tempRoot, "audio").mkdirs()
        File(tempRoot, "covers").mkdirs()
        OfflineStore.load(tempRoot)
        OfflineCollections.resetForTests()
    }

    @After
    fun tearDown() {
        OfflineCollections.resetForTests()
        OfflineStore.load(Files.createTempDirectory("player-hybrid-empty").toFile())
        tempRoot.deleteRecursively()
    }

    private fun seedTrack(
        trackId: String,
        title: String,
        artist: String,
        album: String,
        durationMs: Long,
    ): OfflineTrack {
        val fileName = "${trackId.replace(':', '_')}.flac"
        File(tempRoot, "audio/$fileName").writeText("audio-bytes")
        val track = OfflineTrack(
            trackId = trackId,
            title = title,
            artist = artist,
            album = album,
            albumId = "alb-$trackId",
            durationMs = durationMs,
            coverUrl = "",
            file = fileName,
            cover = "",
            source = "Monochrome",
            verified = true,
            bytes = 1024L,
            addedAt = 1000L,
        )
        OfflineStore.add(track)
        return track
    }

    @Test
    fun `shouldResumeAfterError never resumes when paused before or during error recovery`() {
        assertFalse(shouldResumeAfterError(wasPlaying = false, currentPlayWhenReady = true))
        assertFalse(shouldResumeAfterError(wasPlaying = false, currentPlayWhenReady = false))
        assertFalse(shouldResumeAfterError(wasPlaying = true, currentPlayWhenReady = false))
        assertTrue(shouldResumeAfterError(wasPlaying = true, currentPlayWhenReady = true))
    }

    @Test
    fun `preserveCatalogKey retains cross-service catalogKey across download replacement`() {
        val replacement = LocalTrack(
            id = -99L,
            uri = Uri.parse("file:///tmp/upgraded.flac"),
            title = "Midnight",
            artist = "Justice",
            album = "Hyperdrama",
            durationMs = 210_000L,
            artUri = Uri.EMPTY,
            catalogKey = null,
        )
        val preserved = preserveCatalogKey(replacement, existingCatalogKey = "ytm:abc123")
        assertEquals("ytm:abc123", preserved.catalogKey)

        val explicit = replacement.copy(catalogKey = "spTrack42")
        assertEquals("spTrack42", preserveCatalogKey(explicit, existingCatalogKey = "ytm:abc123").catalogKey)
        assertNull(preserveCatalogKey(replacement, existingCatalogKey = null).catalogKey)
    }

    @Test
    fun `findDownloaded uses normalized album to disambiguate and rejects untied duration ambiguities`() {
        seedTrack(
            trackId = "spStudio",
            title = "Midnight City",
            artist = "M83",
            album = "Hurry Up, We're Dreaming",
            durationMs = 243_000L,
        )
        seedTrack(
            trackId = "spAlt",
            title = "Midnight City",
            artist = "M83",
            album = "Greatest Hits (Compilation)",
            durationMs = 244_500L,
        )

        // Two candidates within +-4s without matching album: must reject as ambiguous even though durations differ.
        val noAlbumMatch = SongsModel(
            id = 1,
            title = "Midnight City",
            album = "Unknown Release",
            singer = "M83",
            coverUri = "",
            url = "ytmusic:track:ytmMidnight",
            spotifyTrackId = "",
            durationMs = 243_100,
        )
        assertNull(OfflineStore.findDownloaded(noAlbumMatch))

        val blankAlbum = noAlbumMatch.copy(album = "")
        assertNull(OfflineStore.findDownloaded(blankAlbum))

        // Normalized album matches one candidate uniquely (even with edition noise stripped).
        val albumMatch = noAlbumMatch.copy(album = "Hurry Up, We're Dreaming (Remastered)")
        val resolved = OfflineStore.findDownloaded(albumMatch)
        assertNotNull(resolved)
        assertEquals("spStudio", resolved?.trackId)
    }

    @Test
    fun hybridQueueKeepsTheSelectedOccurrenceAcrossMissingFiles() {
        seedTrack("ytm:v1", "One", "Artist", "Alb", 180_000L)
        fun track(id: String, title: String) = DualTrackItem(
            id, "ytmusic:track:$id", title, "Artist", "Alb",
            durationMs = 180_000L, service = ServiceSource.YTM, playUrl = "ytmusic:track:$id",
        )
        val one = track("v1", "One")
        val songs = listOf(one, track("v2", "Two"), one)
        val (mixed, at) = checkNotNull(YtmPlayback.resolveQueue(songs, 2, online = true, preferOffline = true))
        assertEquals(2, at)
        assertEquals(listOf("file", YtmAudioResolver.SCHEME, "file"), mixed.map { it.uri.scheme })
        val (files, offlineAt) = checkNotNull(YtmPlayback.resolveQueue(songs, 2, online = false, preferOffline = false))
        assertEquals(1, offlineAt)
        assertEquals(2, files.size)
        assertNull(YtmPlayback.resolveQueue(songs, 1, online = false, preferOffline = true))
        val (streams, _) = checkNotNull(YtmPlayback.resolveQueue(songs, 0, online = true, preferOffline = false))
        assertTrue(streams.all { it.uri.scheme == YtmAudioResolver.SCHEME })
    }

    @Test
    fun `OfflineSwitchLogic resolveTrackSource treats Spotify and YTM symmetrically`() {
        assertEquals(
            OfflineSwitchLogic.HybridSource.LOCAL_FILE,
            OfflineSwitchLogic.resolveTrackSource(online = true, preferOffline = true, isDownloaded = true),
        )
        assertEquals(
            OfflineSwitchLogic.HybridSource.ONLINE_STREAM,
            OfflineSwitchLogic.resolveTrackSource(online = true, preferOffline = true, isDownloaded = false),
        )
        assertEquals(
            OfflineSwitchLogic.HybridSource.ONLINE_STREAM,
            OfflineSwitchLogic.resolveTrackSource(online = true, preferOffline = false, isDownloaded = true),
        )
        assertEquals(
            OfflineSwitchLogic.HybridSource.LOCAL_FILE,
            OfflineSwitchLogic.resolveTrackSource(online = false, preferOffline = false, isDownloaded = true),
        )
        assertEquals(
            OfflineSwitchLogic.HybridSource.UNAVAILABLE_OFFLINE,
            OfflineSwitchLogic.resolveTrackSource(online = false, preferOffline = true, isDownloaded = false),
        )
    }

    @Test
    fun `OfflineCollections summary isFullyDownloaded accurately gates collection download badges`() {
        val uri = "ytmusic:playlist:PLhybrid"
        seedTrack("ytm:v1", "One", "Artist", "Alb", 180_000L)

        // Registered collection with 2 tracks where only 1 is downloaded -> not fully downloaded.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Hybrid Mix",
                trackIds = setOf("ytm:v1", "ytm:v2"),
                syncedAt = 1000L,
                completeSnapshot = true,
            ),
        )
        assertTrue(OfflineCollections.isDownloaded(uri))
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)
        assertTrue(OfflineCollections.summary(uri).hasAnyFiles)

        // Incomplete snapshot cannot claim full download even when tracked items are on disk.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Hybrid Mix",
                trackIds = setOf("ytm:v1"),
                syncedAt = 1000L,
                completeSnapshot = false,
            ),
        )
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)

        // Complete snapshot with pending update in progress -> not fully downloaded.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Hybrid Mix",
                trackIds = setOf("ytm:v1"),
                syncedAt = 1000L,
                completeSnapshot = true,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Hybrid Mix",
                    trackIds = setOf("ytm:v1", "ytm:v2"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.IN_PROGRESS,
                ),
            ),
        )
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)

        // Complete snapshot with all files present and no pending update -> fully downloaded.
        seedTrack("ytm:v2", "Two", "Artist", "Alb", 180_000L)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Hybrid Mix",
                trackIds = setOf("ytm:v1", "ytm:v2"),
                syncedAt = 1000L,
                completeSnapshot = true,
            ),
        )
        assertTrue(OfflineCollections.summary(uri).isFullyDownloaded)
    }

    @Test
    fun `visibleExtensionAsks hides AUDIO_SOURCE only for bundled download-only extension`() {
        val manifest = Manifest(
            id = Extensions.BUNDLED_LOSSLESS_ID,
            name = "Lossless sources",
            version = "4.3.1",
            author = "Mark",
            actions = listOf(
                ActionRequest(name = Action.AUDIO_SOURCE.key, why = "Legacy audio"),
                ActionRequest(name = Action.DOWNLOAD_SOURCE.key, why = "Downloads"),
                ActionRequest(name = Action.STORAGE.key, why = "Cache"),
            ),
        )
        val bundledVisible = visibleExtensionAsks(Extensions.BUNDLED_LOSSLESS_ID, manifest)
        assertEquals(listOf(Action.DOWNLOAD_SOURCE, Action.STORAGE), bundledVisible.mapNotNull { it.action })

        val otherVisible = visibleExtensionAsks("com.example.other", manifest.copy(id = "com.example.other"))
        assertEquals(listOf(Action.AUDIO_SOURCE, Action.DOWNLOAD_SOURCE, Action.STORAGE), otherVisible.mapNotNull { it.action })
    }
}
