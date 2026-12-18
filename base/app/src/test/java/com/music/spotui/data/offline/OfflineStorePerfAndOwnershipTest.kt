package com.music.spotui.data.offline

import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.MatchableTrack
import com.music.spotui.data.repository.TrackMatcher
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

class OfflineStorePerfAndOwnershipTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("offline-perf-ownership").toFile()
        File(tempRoot, "audio").mkdirs()
        File(tempRoot, "covers").mkdirs()
        OfflineStore.load(tempRoot)
        OfflineCollections.resetForTests()
    }

    @After
    fun tearDown() {
        OfflineCollections.resetForTests()
        OfflineStore.load(Files.createTempDirectory("offline-perf-empty").toFile())
        tempRoot.deleteRecursively()
    }

    private fun seedTrack(
        trackId: String,
        title: String = "Title $trackId",
        artist: String = "Artist $trackId",
        durationMs: Long = 180_000L,
    ) {
        val fileName = "${trackId.replace(':', '_')}.flac"
        File(OfflineStore.audioDir, fileName).writeText("flac-bytes")
        OfflineStore.add(
            OfflineTrack(
                trackId = trackId,
                title = title,
                artist = artist,
                album = "Album $trackId",
                albumId = "alb_$trackId",
                durationMs = durationMs,
                coverUrl = "",
                file = fileName,
                cover = "",
                source = "Test",
                verified = true,
                bytes = 1024L,
                addedAt = 1000L,
            ),
        )
    }

    private fun song(id: String, title: String = "Title $id", artist: String = "Artist $id") = SongsModel(
        id = id.hashCode(),
        title = title,
        album = "Album $id",
        singer = artist,
        coverUri = "",
        url = "spotify:track:$id",
        spotifyTrackId = id,
        durationMs = 180_000,
    )

    @Test
    fun offlineStoreVersionCountersAndIndexedLookupFor1127TracksAreFast() {
        val v0 = OfflineStore.tracksVersion
        for (i in 1..1127) {
            seedTrack(
                trackId = "sp_$i",
                title = "Track Number $i (Remastered 2020)",
                artist = "Artist ${i % 50}",
                durationMs = 180_000L + (i % 10) * 1000L,
            )
        }
        val vAfterAdd = OfflineStore.tracksVersion
        assertTrue("tracksVersion must advance on add", vAfterAdd > v0)

        val sv0 = OfflineStore.statusVersion
        OfflineStore.setStatus("sp_miss_1", OfflineStatus.Unavailable)
        OfflineStore.setStatus("sp_miss_2", OfflineStatus.Downloading(0.5f))
        assertTrue("statusVersion must advance on status mutation", OfflineStore.statusVersion > sv0)

        val queries = (1..1127).map { i ->
            SongsModel(
                id = i,
                title = "Track Number $i (Official Audio)",
                album = "Album sp_$i",
                singer = "Artist ${i % 50} - Topic",
                coverUri = "",
                url = "ytmusic:track:ytm_$i",
                spotifyTrackId = "",
                durationMs = 180_000 + (i % 10) * 1000,
            )
        }

        val startNs = System.nanoTime()
        var matched = 0
        for (q in queries) {
            if (OfflineStore.findDownloaded(q) != null) matched++
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertEquals(1127, matched)
        assertTrue("Indexed lookup across 1,127 tracks took too long: ${elapsedMs}ms", elapsedMs < 2_000.0)
    }

    @Test
    fun trackMatcherNormalizes1127TracksWithoutInlineRegexAllocation() {
        val tracks = (1..1127).map { i ->
            MatchableTrack(
                id = "t_$i",
                title = "Some Song $i (feat. Guest $i) [2021 Remastered]",
                artist = "Main Artist ${i % 40} & Feature - Topic",
                album = "Deluxe Album",
                durationMs = 200_000L,
            )
        }
        val startNs = System.nanoTime()
        var nonEmpty = 0
        for (t in tracks) {
            val nt = TrackMatcher.normalizeTitle(t.title)
            val na = TrackMatcher.normalizeArtists(t.artist)
            if (nt.isNotBlank() && na.isNotEmpty()) nonEmpty++
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        assertEquals(1127, nonEmpty)
        assertTrue("TrackMatcher normalization over 1,127 tracks took ${elapsedMs}ms", elapsedMs < 1_500.0)

        // Verify source file has no inline Regex(...) inside helper methods
        val sourceFile = File("base/app/src/main/java/com/music/spotui/data/repository/TrackMatcher.kt")
        if (sourceFile.isFile) {
            val content = sourceFile.readText()
            val bodyAfterConsts = content.substringAfter("internal fun fold(")
            assertFalse("TrackMatcher methods must not allocate inline Regex(...)", bodyAfterConsts.contains("Regex("))
        }
    }

    @Test
    fun singlePlusTwoCollectionsRemovalPreservesSingleAndSharedTracks() {
        listOf("single_1", "shared_ab", "only_a", "only_b").forEach { seedTrack(it) }
        OfflineCollections.seedSingleForTests("single_1")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:A",
                type = "playlist",
                name = "Playlist A",
                trackIds = setOf("single_1", "shared_ab", "only_a"),
                syncedAt = 1L,
            ),
        )
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:B",
                type = "playlist",
                name = "Playlist B",
                trackIds = setOf("shared_ab", "only_b"),
                syncedAt = 1L,
            ),
        )

        val deletedFromA = mutableListOf<String>()
        val countA = OfflineCollections.removePageWithHook(
            uri = "spotify:playlist:A",
            trackIds = listOf("single_1", "shared_ab", "only_a"),
            removeFile = { id ->
                deletedFromA += id
                OfflineStore.remove(id)
            },
        )
        assertEquals(1, countA)
        assertEquals(listOf("only_a"), deletedFromA)
        assertNull(OfflineStore.tracks["only_a"])
        assertNotNull(OfflineStore.tracks["single_1"])
        assertNotNull(OfflineStore.tracks["shared_ab"])
        assertNotNull(OfflineStore.tracks["only_b"])
        assertTrue(OfflineCollections.isKept("single_1"))
        assertTrue(OfflineCollections.isKept("shared_ab"))
        assertFalse(OfflineCollections.isDownloaded("spotify:playlist:A"))
        assertTrue(OfflineCollections.isDownloaded("spotify:playlist:B"))

        // Summary of B remains full (2/2)
        val summaryB = OfflineCollections.summary("spotify:playlist:B")
        assertTrue(summaryB.tracked)
        assertEquals(2, summaryB.downloadedUniqueCount)
        assertTrue(summaryB.isFullyDownloaded)
    }

    @Test
    fun cancelledSyncAndInitialDownloadCancellationDoNotAutoRequeueOrLeaveBogusBadge() {
        val uri = "spotify:playlist:cancel_check"
        seedTrack("t_done")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Cancel Test",
                trackIds = setOf("t_done", "t_missing"),
                syncedAt = 1L,
            ),
        )

        // Cancelling an uncompleted initial collection download clears the collection record
        OfflineCollections.onDownloadsCancelled(listOf("t_missing"))
        assertFalse(OfflineCollections.isDownloaded(uri))
        assertFalse(OfflineCollections.summary(uri).tracked)

        // Cancelling a pending sync update keeps working snapshot and does not auto-requeue on next sync()
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Cancel Test",
                trackIds = setOf("t_done"),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Cancel Test",
                    trackIds = setOf("t_done", "t_new"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.CANCELLED,
                ),
            ),
        )
        var enqueueCalls = 0
        OfflineCollections.syncWithHooks(
            page = ContextPageModel(
                uri = uri,
                type = "playlist",
                name = "Cancel Test",
                coverUri = "",
                tracks = listOf(song("t_done"), song("t_new")),
                complete = true,
            ),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> enqueueCalls++; true },
            removeFile = {},
        )
        assertEquals(0, enqueueCalls)
    }

    @Test
    fun exactOwnedCopyVsCrossCatalogMatchAreSeparatedAndNeverDeletedByFuzzyMetadata() {
        // Seed a YTM downloaded track ("Artemas - i like the way you kiss me")
        seedTrack(
            trackId = "ytm:vid_artemas",
            title = "i like the way you kiss me",
            artist = "Artemas",
            durationMs = 142_000L,
        )
        val ytmSong = SongsModel(
            id = 1,
            title = "i like the way you kiss me",
            album = "Album ytm:vid_artemas",
            singer = "Artemas",
            coverUri = "",
            url = "ytmusic:track:vid_artemas",
            spotifyTrackId = "",
            durationMs = 142_000,
        )
        val spSong = SongsModel(
            id = 2,
            title = "i like the way you kiss me",
            album = "Different Album",
            singer = "Artemas",
            coverUri = "",
            url = "spotify:track:sp_artemas",
            spotifyTrackId = "sp_artemas",
            durationMs = 143_000,
        )

        // Exact owned copy matches ONLY YTM song, NOT Spotify song
        assertNotNull(OfflineStore.findExactDownloaded(ytmSong, verifyReadable = true))
        assertNull(OfflineStore.findExactDownloaded(spSong, verifyReadable = true))

        val ytmLookup = OfflineStore.lookupDownloaded(ytmSong, verifyReadable = true)
        assertEquals(OfflineMatchKind.EXACT_OWNED, ytmLookup?.kind)
        val spLookup = OfflineStore.lookupDownloaded(spSong, verifyReadable = true)
        assertEquals(OfflineMatchKind.CROSS_CATALOG_METADATA, spLookup?.kind)

        // Deleting Spotify Liked Songs MUST delete 0 files and keep YTM file intact
        val deleted = mutableListOf<String>()
        val removedCount = OfflineCollections.removePageWithHook(
            uri = "spotify:collection:tracks",
            trackIds = listOf("sp_artemas"),
            removeFile = { id ->
                deleted += id
                OfflineStore.remove(id)
            },
        )
        assertEquals(0, removedCount)
        assertTrue(deleted.isEmpty())
        assertNotNull(OfflineStore.tracks["ytm:vid_artemas"])
        assertTrue(File(OfflineStore.audioDir, "ytm_vid_artemas.flac").isFile)

        // Unreadable / 0-byte file fails readability check off UI thread
        File(OfflineStore.audioDir, "ytm_vid_artemas.flac").writeBytes(ByteArray(0))
        assertFalse(OfflineStore.isFileReadable(OfflineStore.tracks["ytm:vid_artemas"]!!))
        assertNull(OfflineStore.findExactDownloaded(ytmSong, verifyReadable = true))
    }

    @Test
    fun provenanceAndAnonymizedEventLogExcludeUrlsAndTokens() {
        val track = OfflineTrack(
            trackId = "sp_prov",
            title = "Provenance Track",
            artist = "Artist",
            album = "Album",
            albumId = "alb",
            durationMs = 180_000L,
            coverUrl = "",
            file = "sp_prov.flac",
            cover = "",
            source = "Qobuz",
            verified = true,
            bytes = 2048L,
            addedAt = 5_000L,
            originReason = OfflineOriginReason.PLAYLIST,
            originOwnerKey = "spotify:playlist:pl_123",
            originResult = "saved:FLAC",
        )
        File(OfflineStore.audioDir, "sp_prov.flac").writeText("flac-bytes")
        OfflineStore.add(track)
        val parsed = OfflineTrack.fromJson(track.toJson())
        assertEquals(OfflineOriginReason.PLAYLIST, parsed.originReason)
        assertEquals("spotify:playlist:pl_123", parsed.originOwnerKey)
        assertEquals("saved:FLAC", parsed.originResult)

        // Even if someone accidentally passes a URL/token into ownerKey or result, event log strips secrets
        OfflineStore.recordEvent(
            action = "commit",
            trackId = "sp_prov",
            originReason = OfflineOriginReason.SINGLE,
            ownerKey = "https://secret.example.com/path?token=Bearer12345",
            result = "saved:FLAC",
        )
        val events = OfflineStore.recentEvents()
        assertTrue(events.isNotEmpty())
        val last = events.last()
        assertFalse(last.ownerAlias.contains("http"))
        assertFalse(last.ownerAlias.contains("Bearer12345"))
        assertFalse(last.trackAlias.contains("http"))
    }
}
