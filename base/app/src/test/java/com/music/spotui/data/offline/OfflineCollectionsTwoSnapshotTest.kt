package com.music.spotui.data.offline

import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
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

class OfflineCollectionsTwoSnapshotTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("offline-two-snapshot-test").toFile()
        File(tempRoot, "audio").mkdirs()
        File(tempRoot, "covers").mkdirs()
        OfflineStore.load(tempRoot)
        OfflineCollections.resetForTests()
    }

    @After
    fun tearDown() {
        OfflineCollections.resetForTests()
        OfflineStore.load(Files.createTempDirectory("offline-two-snapshot-empty").toFile())
        tempRoot.deleteRecursively()
    }

    private fun song(id: String, playable: Boolean = true, episode: Boolean = false): SongsModel =
        if (episode) {
            SongsModel(
                id = id.hashCode(),
                title = "Ep $id",
                album = "Show",
                singer = "Host",
                coverUri = "",
                url = "episode:$id",
                spotifyTrackId = "",
                playable = playable,
            )
        } else {
            SongsModel(
                id = id.hashCode(),
                title = "Track $id",
                album = "Album",
                singer = "Artist",
                coverUri = "",
                url = "spotify:track:$id",
                spotifyTrackId = id,
                playable = playable,
            )
        }

    private fun seedDownloaded(trackId: String) {
        val fileName = "${trackId.replace(':', '_')}.flac"
        File(tempRoot, "audio/$fileName").writeText("flac-bytes")
        OfflineStore.add(
            OfflineTrack(
                trackId = trackId,
                title = "Track $trackId",
                artist = "Artist",
                album = "Album",
                albumId = "alb",
                durationMs = 180_000L,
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

    private fun page(uri: String, songs: List<SongsModel>, complete: Boolean = true) = ContextPageModel(
        uri = uri,
        type = "playlist",
        name = "Weekly Mix",
        coverUri = "",
        tracks = songs,
        complete = complete,
    )

    @Test
    fun failedSnapshotPersistenceDoesNotDeletePreviousPlaylistFiles() {
        val uri = "spotify:playlist:save_failure"
        seedDownloaded("old")
        seedDownloaded("new")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "P", trackIds = setOf("old"), syncedAt = 1L),
        )
        OfflineCollections.snapshotSaveForTests = { false }
        val removed = mutableListOf<String>()
        OfflineCollections.syncWithHooks(page(uri, listOf(song("new"))), true, true,
            enqueueBatch = { _, _ -> true }, removeFile = { removed += it })
        assertTrue(removed.isEmpty())
        assertTrue(File(tempRoot, "audio/old.flac").isFile)
    }

    @Test
    fun collectionSummaryDeduplicatesTracksExcludesEpisodesAndUnplayableAndRejectsPartialSnapshot() {
        val uri = "spotify:playlist:pl_summary"
        val songs = listOf(
            song("t1"),
            song("t1"), // duplicate counts once
            song("t2"),
            song("t3", playable = false), // unplayable excluded
            song("ep1", episode = true), // episode excluded
        )

        // Tracked with 0 files -> isDownloaded stays true for sync, summary says no files / not full.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "P", trackIds = setOf("t1", "t2"), syncedAt = 1L, completeSnapshot = true),
        )
        assertTrue(OfflineCollections.isDownloaded(uri))
        val emptySummary = OfflineCollections.summary(uri)
        assertEquals(
            CollectionOfflineSummary(
                tracked = true,
                uniquePlayableCount = 2,
                downloadedUniqueCount = 0,
                isCompleteSnapshot = true,
                hasAnyFiles = false,
                isFullyDownloaded = false,
            ),
            emptySummary,
        )

        // 1 of 2 downloaded -> hasAnyFiles = true, isFullyDownloaded = false.
        seedDownloaded("t1")
        val partialSummary = OfflineCollections.summary(uri)
        assertTrue(partialSummary.hasAnyFiles)
        assertFalse(partialSummary.isFullyDownloaded)
        assertEquals(1, partialSummary.downloadedUniqueCount)

        // 2 of 2 downloaded -> isFullyDownloaded = true.
        seedDownloaded("t2")
        val fullSummary = OfflineCollections.summary(uri)
        assertTrue(fullSummary.hasAnyFiles)
        assertTrue(fullSummary.isFullyDownloaded)
        assertEquals(2, fullSummary.uniquePlayableCount)
        assertEquals(2, fullSummary.downloadedUniqueCount)

        // Unknown / partial pagination CANNOT claim full completion even if all loaded tracks exist.
        val incompletePageSummary = OfflineCollections.summary(uri, knownTracks = songs, completeSnapshot = false)
        assertEquals(2, incompletePageSummary.uniquePlayableCount)
        assertEquals(2, incompletePageSummary.downloadedUniqueCount)
        assertFalse(incompletePageSummary.isCompleteSnapshot)
        assertTrue(incompletePageSummary.hasAnyFiles)
        assertFalse(incompletePageSummary.isFullyDownloaded)

        // Adding a new track clears isFullyDownloaded until downloaded.
        val withNewTrack = OfflineCollections.summary(uri, knownTracks = songs + song("t4"), completeSnapshot = true)
        assertEquals(3, withNewTrack.uniquePlayableCount)
        assertEquals(2, withNewTrack.downloadedUniqueCount)
        assertTrue(withNewTrack.hasAnyFiles)
        assertFalse(withNewTrack.isFullyDownloaded)
    }

    @Test
    fun partialUpdateOfTwoOutOfThirtyKeepsWorkingSnapshotUntilNewTracksFinish() {
        val uri = "spotify:playlist:weekly_2"
        val oldIds = (1..30).map { "old_$it" }
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Weekly", trackIds = oldIds.toSet(), syncedAt = 1L),
        )

        val queued = mutableListOf<List<String>>()
        val removed = mutableListOf<String>()

        // Replace 2 tracks: old_29, old_30 -> new_29, new_30
        val newSongs = (1..28).map { song("old_$it") } + listOf(song("new_29"), song("new_30"))
        OfflineCollections.syncWithHooks(
            page = page(uri, newSongs, complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { batch, _ -> queued += batch.map(::downloadKeyOf); true },
            removeFile = { removed += it },
        )

        // Old working snapshot is intact, 0 files deleted, only 2 new tracks queued.
        assertEquals(oldIds.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertTrue(removed.isEmpty())
        assertEquals(listOf(listOf("new_29", "new_30")), queued)
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)
        assertTrue(OfflineCollections.summary(uri).hasAnyFiles)

        // Finish new_29 and new_30 -> atomic switch happens and ONLY orphaned old_29, old_30 are deleted.
        seedDownloaded("new_29")
        OfflineCollections.onTrackDownloadSettled("new_29", succeeded = true, unavailable = false, removeFile = { removed += it })
        assertTrue(removed.isEmpty()) // still waiting for new_30

        seedDownloaded("new_30")
        OfflineCollections.onTrackDownloadSettled("new_30", succeeded = true, unavailable = false, removeFile = { removed += it })

        assertEquals(newSongs.map(::downloadKeyOf).toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertNull(OfflineCollections.collections[uri]!!.pendingSnapshot)
        assertEquals(setOf("old_29", "old_30"), removed.toSet())
        assertTrue(OfflineCollections.summary(uri).isFullyDownloaded)
    }

    @Test
    fun fullThirtyOfThirtyRotationDownloadsInBatchesAndSwitchesOnlyAfterAllComplete() {
        val uri = "spotify:playlist:discover_30"
        val oldIds = (1..30).map { "old_$it" }
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Discover Weekly", trackIds = oldIds.toSet(), syncedAt = 1L),
        )

        val queuedBatches = mutableListOf<List<String>>()
        val removed = mutableListOf<String>()
        val newSongs = (1..30).map { song("new_$it") }

        OfflineCollections.syncWithHooks(
            page = page(uri, newSongs, complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { batch, _ -> queuedBatches += batch.map(::downloadKeyOf); true },
            removeFile = { removed += it },
        )

        // First batch capped at 20, old 30 files completely untouched.
        assertEquals(1, queuedBatches.size)
        assertEquals(20, queuedBatches[0].size)
        assertEquals(oldIds.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertTrue(removed.isEmpty())
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)

        // Complete batch 1 -> batch 2 (remaining 10) is queued automatically.
        for (id in queuedBatches[0]) {
            seedDownloaded(id)
            OfflineCollections.onTrackDownloadSettled(
                trackId = id,
                succeeded = true,
                unavailable = false,
                allowNetwork = true,
                hasStorageSpace = true,
                enqueueBatch = { batch, _ -> queuedBatches += batch.map(::downloadKeyOf); true },
                removeFile = { removed += it },
            )
        }
        assertEquals(2, queuedBatches.size)
        assertEquals(10, queuedBatches[1].size)
        assertTrue(removed.isEmpty())

        // Complete batch 2 -> atomic switch and old 30 cleaned up.
        for (id in queuedBatches[1]) {
            seedDownloaded(id)
            OfflineCollections.onTrackDownloadSettled(
                trackId = id,
                succeeded = true,
                unavailable = false,
                allowNetwork = true,
                hasStorageSpace = true,
                enqueueBatch = { batch, _ -> queuedBatches += batch.map(::downloadKeyOf); true },
                removeFile = { removed += it },
            )
        }
        assertEquals((1..30).map { "new_$it" }.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertNull(OfflineCollections.collections[uri]!!.pendingSnapshot)
        assertEquals(oldIds.toSet(), removed.toSet())
        assertTrue(OfflineCollections.summary(uri).isFullyDownloaded)
    }

    @Test
    fun emptyResponseNetworkLossLowStorageAndCancelKeepWorkingSnapshotPlayable() {
        val uri = "spotify:playlist:safe_guard"
        val oldIds = listOf("a1", "a2", "a3")
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Safe", trackIds = oldIds.toSet(), syncedAt = 1L),
        )
        val removed = mutableListOf<String>()

        // Empty error response must NEVER delete working snapshot!
        OfflineCollections.syncWithHooks(
            page = page(uri, emptyList(), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertEquals(oldIds.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertTrue(removed.isEmpty())
        assertEquals(SnapshotUpdateStatus.REJECTED_EMPTY, OfflineCollections.collections[uri]!!.pendingSnapshot?.status)

        // Low storage pauses update and keeps old working copy playable without full checkmark.
        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("b1"), song("b2")), complete = true),
            allowNetwork = true,
            hasStorageSpace = false,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertEquals(oldIds.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertTrue(removed.isEmpty())
        assertEquals(SnapshotUpdateStatus.PAUSED_STORAGE, OfflineCollections.collections[uri]!!.pendingSnapshot?.status)
        assertFalse(OfflineCollections.summary(uri).isFullyDownloaded)

        // Network loss pauses update and keeps old working copy playable.
        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("b1"), song("b2")), complete = true),
            allowNetwork = false,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertEquals(SnapshotUpdateStatus.PAUSED_NETWORK, OfflineCollections.collections[uri]!!.pendingSnapshot?.status)
        assertTrue(removed.isEmpty())

        // Cancellation keeps old working copy playable.
        OfflineCollections.markPendingCancelled(uri)
        assertEquals(SnapshotUpdateStatus.CANCELLED, OfflineCollections.collections[uri]!!.pendingSnapshot?.status)
        assertEquals(oldIds.toSet(), OfflineCollections.collections[uri]!!.trackIds)
        assertTrue(removed.isEmpty())
    }

    @Test
    fun orphanDeletionAndRemovePageNeverDeleteStandaloneSavedTracksOrSharedCollectionTracks() {
        val pl1 = "spotify:playlist:pl1"
        val pl2 = "spotify:playlist:pl2"
        listOf("shared_col", "single_saved", "only_pl1", "new_1").forEach(::seedDownloaded)

        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = pl1, type = "playlist", name = "PL1", trackIds = setOf("shared_col", "single_saved", "only_pl1"), syncedAt = 1L),
        )
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = pl2, type = "playlist", name = "PL2", trackIds = setOf("shared_col"), syncedAt = 1L),
        )
        OfflineCollections.seedSingleForTests("single_saved")

        val removedOnSync = mutableListOf<String>()
        OfflineCollections.syncWithHooks(
            page = page(pl1, listOf(song("new_1")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removedOnSync += it },
        )
        // Only "only_pl1" is unreferenced; shared_col and single_saved stay!
        assertEquals(setOf("only_pl1"), removedOnSync.toSet())
        assertTrue(OfflineCollections.isKept("shared_col"))
        assertTrue(OfflineCollections.isKept("single_saved"))

        // Explicit removePage on a playlist containing a standalone saved track MUST preserve the standalone track!
        val pl3 = "spotify:playlist:pl3"
        seedDownloaded("only_pl3")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = pl3, type = "playlist", name = "PL3", trackIds = setOf("single_saved", "shared_col", "only_pl3"), syncedAt = 1L),
        )
        val removedByRemovePage = mutableListOf<String>()
        val count = OfflineCollections.removePageWithHook(
            uri = pl3,
            trackIds = listOf("single_saved", "shared_col", "only_pl3"),
            removeFile = { removedByRemovePage += it },
        )
        assertEquals(1, count)
        assertEquals(setOf("only_pl3"), removedByRemovePage.toSet())
        assertTrue(OfflineCollections.isKept("single_saved"))
        assertTrue(OfflineCollections.isKept("shared_col"))
    }

    @Test
    fun removePageDefersDeletionUntilSnapshotSaveSucceeds() {
        val uri = "spotify:playlist:remove_save_fail"
        seedDownloaded("keep_me")
        seedDownloaded("pending_only")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Remove Fail",
                trackIds = setOf("keep_me"),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Remove Fail",
                    trackIds = setOf("keep_me", "pending_only"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.IN_PROGRESS,
                ),
            ),
        )
        OfflineCollections.snapshotSaveForTests = { false }
        val removed = mutableListOf<String>()
        OfflineCollections.removePageWithHook(uri, emptyList()) { removed += it }
        assertTrue("No files may be deleted when persistence fails", removed.isEmpty())
    }

    @Test
    fun onTrackDownloadSettledWithoutStagedMetadataDoesNotStallInProgress() {
        val uri = "spotify:playlist:restart_batch"
        val oldIds = (1..25).map { "old_$it" }
        val newIds = (1..25).map { "new_$it" }
        oldIds.forEach(::seedDownloaded)
        // Batch 1 (20 tracks) finished downloading after a process restart; stagedSongs is empty!
        newIds.take(20).forEach(::seedDownloaded)

        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Big Rotation",
                trackIds = oldIds.toSet(),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Big Rotation",
                    trackIds = newIds.toSet(),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.IN_PROGRESS,
                    totalBatches = 2,
                    queuedBatchEnd = 20,
                ),
            ),
        )

        // When offline/unable to refresh after restart, pendingSnapshot must transition to PAUSED_NETWORK instead of stalling IN_PROGRESS.
        OfflineCollections.onTrackDownloadSettled(
            trackId = "new_20",
            succeeded = true,
            unavailable = false,
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        assertEquals(
            SnapshotUpdateStatus.PAUSED_NETWORK,
            OfflineCollections.collections[uri]?.pendingSnapshot?.status,
        )
    }

    @Test
    fun onTrackDownloadSettledTriggersRefreshAfterProcessRestartWhenOnline() {
        val uri = "spotify:playlist:restart_batch_online"
        val oldIds = (1..25).map { "old_$it" }
        val newSongs = (1..25).map { song("new_$it") }
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Discover", trackIds = oldIds.toSet(), syncedAt = 1L),
        )

        OfflineCollections.syncWithHooks(
            page = page(uri, newSongs, complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        assertTrue(OfflineCollections.hasStagedStateForTests(uri))

        // Simulate process restart clearing in-memory staged metadata after batch 1 completes.
        OfflineCollections.clearStagedStateForTests()
        (1..20).forEach { seedDownloaded("new_$it") }

        val refreshed = mutableListOf<String>()
        OfflineCollections.onTrackDownloadSettled(
            trackId = "new_20",
            succeeded = true,
            unavailable = false,
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
            refreshMissing = { refreshed += it; true },
        )
        assertEquals(listOf(uri), refreshed)
        assertEquals(SnapshotUpdateStatus.IN_PROGRESS, OfflineCollections.collections[uri]?.pendingSnapshot?.status)

        // When offline, marks PAUSED_NETWORK and does not attempt online refresh.
        val refreshedOffline = mutableListOf<String>()
        OfflineCollections.onTrackDownloadSettled(
            trackId = "new_20",
            succeeded = true,
            unavailable = false,
            allowNetwork = false,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
            refreshMissing = { refreshedOffline += it; true },
        )
        assertTrue(refreshedOffline.isEmpty())
        assertEquals(SnapshotUpdateStatus.PAUSED_NETWORK, OfflineCollections.collections[uri]?.pendingSnapshot?.status)
    }

    @Test
    fun removeClearsStagedStateIncludesPendingOrphansAndPreservesKeptTracks() {
        val uri = "spotify:playlist:remove_staged"
        val otherUri = "spotify:playlist:other_keeps"
        listOf("old_only", "pending_only", "shared_pending", "single_kept").forEach(::seedDownloaded)

        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Staged", trackIds = setOf("old_only", "single_kept"), syncedAt = 1L),
        )
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = otherUri,
                type = "playlist",
                name = "Other",
                trackIds = setOf("other_t"),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Other",
                    trackIds = setOf("other_t", "shared_pending"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.IN_PROGRESS,
                ),
            ),
        )
        OfflineCollections.seedSingleForTests("single_kept")

        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("pending_only"), song("shared_pending"), song("pending_missing")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        assertTrue(OfflineCollections.hasStagedStateForTests(uri))

        val removed = mutableListOf<String>()
        OfflineCollections.removeWithHook(uri) { removed += it }

        assertFalse("remove must clear stagedPages/stagedSongs/activeBatchIds", OfflineCollections.hasStagedStateForTests(uri))
        assertFalse(OfflineCollections.isDownloaded(uri))
        assertEquals(setOf("old_only", "pending_only", "pending_missing"), removed.toSet())
        assertTrue(OfflineCollections.isKept("shared_pending"))
        assertTrue(OfflineCollections.isKept("single_kept"))
    }

    @Test
    fun abortedEnqueueBatchTransitionsPendingOutOfInProgressOnInitialAndFollowUpBatch() {
        val uri = "spotify:playlist:aborted_enqueue"
        val oldIds = listOf("old_1", "old_2")
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Aborted", trackIds = oldIds.toSet(), syncedAt = 1L),
        )

        // Initial batch aborted by downloader -> must NOT stay wedged in IN_PROGRESS
        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("new_1"), song("new_2")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> false },
            removeFile = {},
        )
        val initialStatus = OfflineCollections.collections[uri]?.pendingSnapshot?.status
        assertTrue(
            "Aborted initial enqueue must transition out of IN_PROGRESS, got $initialStatus",
            initialStatus == SnapshotUpdateStatus.CANCELLED || initialStatus == SnapshotUpdateStatus.PAUSED_NETWORK,
        )

        // Follow-up batch (25 tracks: first batch 20 succeeds, second batch 5 aborts) -> must NOT stay wedged in IN_PROGRESS
        val uri2 = "spotify:playlist:aborted_batch2"
        seedDownloaded("base_1")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri2, type = "playlist", name = "Aborted2", trackIds = setOf("base_1"), syncedAt = 1L),
        )
        val twentyFive = (1..25).map { song("b_$it") }
        OfflineCollections.syncWithHooks(
            page = page(uri2, twentyFive, complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        for (i in 1..20) {
            seedDownloaded("b_$i")
            OfflineCollections.onTrackDownloadSettled(
                trackId = "b_$i",
                succeeded = true,
                unavailable = false,
                allowNetwork = true,
                hasStorageSpace = true,
                enqueueBatch = { _, _ -> false },
                removeFile = {},
            )
        }
        val batch2Status = OfflineCollections.collections[uri2]?.pendingSnapshot?.status
        assertTrue(
            "Aborted follow-up batch enqueue must transition out of IN_PROGRESS, got $batch2Status",
            batch2Status == SnapshotUpdateStatus.CANCELLED || batch2Status == SnapshotUpdateStatus.PAUSED_NETWORK,
        )
    }

    @Test
    fun loadCompleteYtmCollectionPaginatesBeyond100AndMarksTruncatedCapIncomplete() = kotlinx.coroutines.runBlocking {
        val uri = "ytmusic:collection:liked"
        val col = OfflineCollection(uri = uri, type = "liked", name = "Liked", trackIds = emptySet(), syncedAt = 1L)
        val allTracks = (1..250).map { i ->
            app.myspoti.api.Track(
                uri = "ytmusic:track:vid_$i",
                name = "Track $i",
                durationMs = 180_000L,
                artists = listOf(app.myspoti.api.ArtistRef("ytmusic:artist:a_$i", "Artist $i")),
                album = null,
            )
        }
        var calls = 0
        val fullPage = OfflineCollections.loadCompleteYtmCollection(col, maxTracks = 2_000, pageSize = 100) { offset, limit ->
            calls++
            val slice = allTracks.drop(offset).take(limit)
            val next = if (offset + slice.size < allTracks.size) offset + slice.size else null
            app.myspoti.api.Page(slice, offset, allTracks.size, next)
        }
        assertEquals(3, calls)
        assertEquals(250, fullPage.tracks.size)
        assertTrue("Exhausted multi-page YTM collection must be marked complete=true", fullPage.complete)

        // When capped before nextOffset becomes null -> complete MUST be false so tracks beyond cap are NEVER deleted as orphans
        val cappedPage = OfflineCollections.loadCompleteYtmCollection(col, maxTracks = 150, pageSize = 100) { offset, limit ->
            val slice = allTracks.drop(offset).take(limit)
            val next = if (offset + slice.size < allTracks.size) offset + slice.size else null
            app.myspoti.api.Page(slice, offset, allTracks.size, next)
        }
        assertEquals(150, cappedPage.tracks.size)
        assertFalse("Truncated/capped YTM collection must have complete=false", cappedPage.complete)

        // Syncing a capped page must NOT delete downloaded tracks 151..250
        val downloadedIds = (1..250).map { "ytm:vid_$it" }
        downloadedIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(col.copy(trackIds = downloadedIds.toSet()))
        val removed = mutableListOf<String>()
        OfflineCollections.syncWithHooks(
            page = cappedPage,
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertTrue("Incomplete capped YTM page must never delete orphans", removed.isEmpty())
        assertEquals(250, OfflineCollections.collections[uri]?.trackIds?.size)
    }

    @Test
    fun acceptIncompleteUpdateRejectsCancelledRejectedEmptyIdleAndIncompletePendingSnapshots() {
        val oldIds = setOf("old_1", "old_2")
        oldIds.forEach(::seedDownloaded)
        seedDownloaded("new_1")

        val disallowedCases = listOf(
            Triple("spotify:playlist:acc_cancelled", SnapshotUpdateStatus.CANCELLED, true),
            Triple("spotify:playlist:acc_rejected_empty", SnapshotUpdateStatus.REJECTED_EMPTY, true),
            Triple("spotify:playlist:acc_idle", SnapshotUpdateStatus.IDLE, true),
            Triple("spotify:playlist:acc_incomplete_page", SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE, false),
        )

        for ((uri, status, pendingComplete) in disallowedCases) {
            OfflineCollections.seedCollectionForTests(
                OfflineCollection(
                    uri = uri,
                    type = "playlist",
                    name = "Guarded",
                    trackIds = oldIds,
                    syncedAt = 1L,
                    completeSnapshot = true,
                    pendingSnapshot = PendingCollectionSnapshot(
                        name = "Guarded New",
                        trackIds = setOf("new_1", "unavail_2"),
                        completeSnapshot = pendingComplete,
                        status = status,
                        unavailableTrackIds = setOf("unavail_2"),
                    ),
                ),
            )
            val removed = mutableListOf<String>()
            OfflineCollections.acceptIncompleteUpdate(uri) { removed += it }

            val after = OfflineCollections.collections[uri]!!
            assertEquals("Working snapshot must remain intact for $status (complete=$pendingComplete)", oldIds, after.trackIds)
            assertTrue("Working snapshot must remain complete for $status", after.completeSnapshot)
            assertNotNull("Pending state must not be cleared on rejected accept for $status", after.pendingSnapshot)
            assertEquals(status, after.pendingSnapshot?.status)
            assertTrue("No files may be removed when acceptIncompleteUpdate is rejected for $status", removed.isEmpty())
        }
    }

    @Test
    fun acceptIncompleteUpdateWithOnlyUnavailableTracksIsNoOpAndPreservesWorkingSnapshot() {
        val uri = "spotify:playlist:only_unavailable"
        val oldIds = setOf("old_1", "old_2")
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Only Unavail", trackIds = oldIds, syncedAt = 1L),
        )

        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("unavail_1"), song("unavail_2")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        val removed = mutableListOf<String>()
        OfflineCollections.onTrackDownloadSettled("unavail_1", succeeded = false, unavailable = true, removeFile = { removed += it })
        OfflineCollections.onTrackDownloadSettled("unavail_2", succeeded = false, unavailable = true, removeFile = { removed += it })

        assertEquals(SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE, OfflineCollections.collections[uri]?.pendingSnapshot?.status)
        assertEquals(oldIds, OfflineCollections.collections[uri]?.trackIds)

        OfflineCollections.acceptIncompleteUpdate(uri) { removed += it }

        val after = OfflineCollections.collections[uri]!!
        assertEquals(oldIds, after.trackIds)
        assertTrue(after.completeSnapshot)
        assertEquals(SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE, after.pendingSnapshot?.status)
        assertTrue(removed.isEmpty())
    }

    @Test
    fun emptyAndPartialRefreshPreserveValidCompleteSnapshotWithoutConsent() {
        val uri = "spotify:playlist:empty_partial_safe"
        val oldIds = setOf("old_1", "old_2")
        oldIds.forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = uri, type = "playlist", name = "Stable", trackIds = oldIds, syncedAt = 1L, completeSnapshot = true),
        )

        val removed = mutableListOf<String>()
        // 1. Partial pagination (complete = false) must never overwrite or clear valid downloaded entries.
        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("old_1")), complete = false),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertEquals(oldIds, OfflineCollections.collections[uri]?.trackIds)
        assertTrue(OfflineCollections.collections[uri]!!.completeSnapshot)
        assertNull(OfflineCollections.collections[uri]?.pendingSnapshot)
        assertTrue(removed.isEmpty())

        // 2. Response with only unplayable/episode rows (empty playable trackIds) must be REJECTED_EMPTY and preserve working snapshot.
        OfflineCollections.syncWithHooks(
            page = page(uri, listOf(song("unplayable", playable = false), song("ep", episode = true)), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = { removed += it },
        )
        assertEquals(oldIds, OfflineCollections.collections[uri]?.trackIds)
        assertTrue(OfflineCollections.collections[uri]!!.completeSnapshot)
        assertEquals(SnapshotUpdateStatus.REJECTED_EMPTY, OfflineCollections.collections[uri]?.pendingSnapshot?.status)
        assertTrue(removed.isEmpty())

        // Calling acceptIncompleteUpdate on REJECTED_EMPTY must remain a no-op.
        OfflineCollections.acceptIncompleteUpdate(uri) { removed += it }
        assertEquals(oldIds, OfflineCollections.collections[uri]?.trackIds)
        assertTrue(removed.isEmpty())
    }

    @Test
    fun explicitConsentAndCancelFlowsHandleOrphansAndCompletenessSafely() {
        // Cancel flow: cancelling an update (directly or via download cancellation) blocks acceptIncompleteUpdate.
        val cancelUri = "spotify:playlist:flow_cancel"
        listOf("c_old_1", "c_old_2", "c_new_1").forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = cancelUri, type = "playlist", name = "Cancel Flow", trackIds = setOf("c_old_1", "c_old_2"), syncedAt = 1L),
        )
        OfflineCollections.syncWithHooks(
            page = page(cancelUri, listOf(song("c_new_1"), song("c_unavail_2")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        OfflineCollections.onDownloadsCancelled(listOf("c_unavail_2"))
        assertEquals(SnapshotUpdateStatus.CANCELLED, OfflineCollections.collections[cancelUri]?.pendingSnapshot?.status)

        val cancelRemoved = mutableListOf<String>()
        OfflineCollections.acceptIncompleteUpdate(cancelUri) { cancelRemoved += it }
        assertEquals(setOf("c_old_1", "c_old_2"), OfflineCollections.collections[cancelUri]?.trackIds)
        assertEquals(SnapshotUpdateStatus.CANCELLED, OfflineCollections.collections[cancelUri]?.pendingSnapshot?.status)
        assertTrue(cancelRemoved.isEmpty())

        // Explicit consent flow: INCOMPLETE_UNAVAILABLE with available track(s) switches only on explicit consent,
        // marks completeSnapshot = false because tracks are missing, and preserves singles/shared tracks.
        val consentUri = "spotify:playlist:flow_consent"
        listOf("old_only", "shared_single", "new_ok").forEach(::seedDownloaded)
        OfflineCollections.seedSingleForTests("shared_single")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(uri = consentUri, type = "playlist", name = "Consent Flow", trackIds = setOf("old_only", "shared_single"), syncedAt = 1L),
        )
        OfflineCollections.syncWithHooks(
            page = page(consentUri, listOf(song("new_ok"), song("new_unavail")), complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> true },
            removeFile = {},
        )
        val consentRemoved = mutableListOf<String>()
        OfflineCollections.onTrackDownloadSettled("new_unavail", succeeded = false, unavailable = true, removeFile = { consentRemoved += it })
        assertEquals(SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE, OfflineCollections.collections[consentUri]?.pendingSnapshot?.status)
        assertEquals(setOf("old_only", "shared_single"), OfflineCollections.collections[consentUri]?.trackIds)
        assertTrue(consentRemoved.isEmpty())

        OfflineCollections.acceptIncompleteUpdate(consentUri) { consentRemoved += it }
        val accepted = OfflineCollections.collections[consentUri]!!
        assertEquals(setOf("new_ok"), accepted.trackIds)
        assertNull(accepted.pendingSnapshot)
        assertFalse("Accepted incomplete update must not claim completeSnapshot=true when tracks were unavailable", accepted.completeSnapshot)
        assertEquals(setOf("old_only"), consentRemoved.toSet())
        assertTrue(OfflineCollections.isKept("shared_single"))
        val summary = OfflineCollections.summary(consentUri)
        assertTrue(summary.hasAnyFiles)
        assertFalse(summary.isFullyDownloaded)
    }

    @Test
    fun acceptIncompleteUpdateAbortsWhenPendingSnapshotIsReplacedOrCancelledMidFlight() {
        val uri = "spotify:playlist:stale_pending_race"
        listOf("old_1", "new_1").forEach(::seedDownloaded)
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Race",
                trackIds = setOf("old_1"),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Race V1",
                    trackIds = setOf("new_1", "unavail_2"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE,
                    unavailableTrackIds = setOf("unavail_2"),
                ),
            ),
        )

        // Case 1: pending becomes CANCELLED after acceptIncompleteUpdate reads it, before commit lock.
        val removedOnCancelRace = mutableListOf<String>()
        OfflineCollections.beforeAcceptCommitForTests = {
            OfflineCollections.beforeAcceptCommitForTests = null
            OfflineCollections.markPendingCancelled(uri)
        }
        OfflineCollections.acceptIncompleteUpdate(uri) { removedOnCancelRace += it }
        assertEquals(setOf("old_1"), OfflineCollections.collections[uri]?.trackIds)
        assertEquals(SnapshotUpdateStatus.CANCELLED, OfflineCollections.collections[uri]?.pendingSnapshot?.status)
        assertTrue(removedOnCancelRace.isEmpty())

        // Case 2: pending is replaced by a newer syncWithHooks update mid-flight.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Race",
                trackIds = setOf("old_1"),
                syncedAt = 1L,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Race V1",
                    trackIds = setOf("new_1", "unavail_2"),
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE,
                    unavailableTrackIds = setOf("unavail_2"),
                ),
            ),
        )
        val removedOnReplaceRace = mutableListOf<String>()
        OfflineCollections.beforeAcceptCommitForTests = {
            OfflineCollections.beforeAcceptCommitForTests = null
            OfflineCollections.syncWithHooks(
                page = page(uri, listOf(song("newer_1"), song("newer_2")), complete = true),
                allowNetwork = true,
                hasStorageSpace = true,
                enqueueBatch = { _, _ -> true },
                removeFile = {},
            )
        }
        OfflineCollections.acceptIncompleteUpdate(uri) { removedOnReplaceRace += it }
        val afterReplace = OfflineCollections.collections[uri]!!
        assertEquals(setOf("old_1"), afterReplace.trackIds)
        assertEquals(setOf("newer_1", "newer_2"), afterReplace.pendingSnapshot?.trackIds)
        assertEquals(SnapshotUpdateStatus.IN_PROGRESS, afterReplace.pendingSnapshot?.status)
        assertTrue(removedOnReplaceRace.isEmpty())
    }

    @Test
    fun stoppingFourOfFivePlaylistKeepsFinishedFilesLinkedWithNoAutoResumeOnRelaunch() {
        val uri = "spotify:playlist:stop_4_of_5"
        val songs = (1..5).map { song("s$it") }
        (1..4).forEach { seedDownloaded("s$it") }
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = uri,
                type = "playlist",
                name = "Five Tracks",
                trackIds = (1..5).map { "s$it" }.toSet(),
                syncedAt = 1L,
                completeSnapshot = true,
            ),
        )

        // User stops the 5th track while 1..4 are already finished
        OfflineCollections.onDownloadsCancelled(listOf("s5"))

        val stoppedCol = OfflineCollections.collections[uri]
        assertNotNull("Stopped incomplete download must keep source playlist link", stoppedCol)
        assertTrue("Collection must be marked stopped", stoppedCol!!.stopped)
        assertEquals(setOf("s1", "s2", "s3", "s4"), stoppedCol.trackIds)
        assertFalse("Stopped collection is not actively synced", OfflineCollections.isDownloaded(uri))
        (1..4).forEach { idx ->
            assertTrue("Finished file s$idx must stay kept by playlist", OfflineCollections.isKept("s$idx"))
        }
        val summary = OfflineCollections.summary(uri)
        assertTrue(summary.hasAnyFiles)
        assertFalse(summary.isFullyDownloaded)
        assertTrue(summary.stopped)

        // Simulate relaunch / network reconnect / sync: MUST NOT auto-resume s5
        var enqueueCalls = 0
        OfflineCollections.syncWithHooks(
            page = page(uri, songs, complete = true),
            allowNetwork = true,
            hasStorageSpace = true,
            enqueueBatch = { _, _ -> enqueueCalls++; true },
            removeFile = {},
            force = false,
        )
        assertEquals("Stopped collection must NOT auto-resume on sync/reconnect", 0, enqueueCalls)

        // Explicit removal deletes all 4 finished files and reports post-disk outcome
        val cancelled = mutableListOf<String>()
        val outcome = kotlinx.coroutines.runBlocking {
            OfflineCollections.removePageVerified(
                uri = uri,
                trackIds = stoppedCol.trackIds,
                cancelDownload = { cancelled += it },
            ) { id ->
                OfflineStore.removeVerified(id)
            }
        }
        assertEquals(4, outcome.deletedCount)
        assertEquals(0, outcome.keptCount)
        assertEquals(0, outcome.failedCount)
        assertNull(OfflineCollections.collections[uri])
        (1..4).forEach { assertNull(OfflineStore.tracks["s$it"]) }
    }

    @Test
    fun playlistRemovalReportsDeletedKeptWithReasonAndFailedCountsAfterDiskCheck() {
        listOf("only_a", "shared_ab", "single_1", "fail_del").forEach(::seedDownloaded)
        OfflineCollections.seedSingleForTests("single_1")
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:pl_a",
                type = "playlist",
                name = "Playlist A",
                trackIds = setOf("only_a", "shared_ab", "single_1", "fail_del"),
                syncedAt = 1L,
            ),
        )
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:playlist:pl_b",
                type = "playlist",
                name = "Playlist B",
                trackIds = setOf("shared_ab"),
                syncedAt = 1L,
            ),
        )

        val cancelled = mutableListOf<String>()
        val outcome = kotlinx.coroutines.runBlocking {
            OfflineCollections.removePageVerified(
                uri = "spotify:playlist:pl_a",
                trackIds = listOf("only_a", "shared_ab", "single_1", "fail_del"),
                cancelDownload = { cancelled += it },
            ) { id ->
                if (id == "fail_del") false else OfflineStore.removeVerified(id)
            }
        }
        assertFalse("kept track shared_ab must not be cancelled", "shared_ab" in cancelled)
        assertFalse("kept single_1 must not be cancelled", "single_1" in cancelled)
        assertEquals(1, outcome.deletedCount)
        assertEquals(2, outcome.keptCount)
        assertEquals(1, outcome.failedCount)
        assertTrue(outcome.keptReasons.any { it.contains("Playlist B") })
        assertTrue(outcome.keptReasons.isNotEmpty())
        assertNull(OfflineStore.tracks["only_a"])
        assertNotNull(OfflineStore.tracks["fail_del"])
        assertNotNull(OfflineStore.tracks["shared_ab"])
        assertNotNull(OfflineStore.tracks["single_1"])
    }

    @Test
    fun isKeptProtectsPhysicalFileViaCrossCatalogAlias() {
        val fileName = "sp_shared_cross.flac"
        File(tempRoot, "audio/$fileName").writeText("flac-bytes")
        OfflineStore.add(
            OfflineTrack(
                trackId = "sp_shared_cross",
                title = "Identical Song",
                artist = "Shared Artist",
                album = "Shared Album",
                albumId = "alb",
                durationMs = 200_000L,
                coverUrl = "",
                file = fileName,
                cover = "",
                source = "Qobuz",
                verified = true,
                bytes = 2048L,
                addedAt = 2000L,
            ),
        )
        val ytmSong = SongsModel(
            id = 42,
            title = "Identical Song",
            album = "Shared Album",
            singer = "Shared Artist",
            coverUri = "",
            url = "ytmusic:track:YTMALIAS001",
            spotifyTrackId = "",
            durationMs = 200_000,
        )
        val match = OfflineStore.lookupDownloaded(ytmSong, verifyReadable = true, allowCrossCatalog = true)
        assertNotNull("Expected cross-catalog match for YTM track", match)
        assertEquals("sp_shared_cross", match!!.track.trackId)

        // Only the YTM playlist holds the alias key; physical Spotify file must stay protected.
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "ytmusic:playlist:VLcross",
                type = "playlist",
                name = "YTM Cross",
                trackIds = setOf("ytm:YTMALIAS001"),
                syncedAt = 1L,
            ),
        )
        assertTrue(OfflineCollections.isKept("sp_shared_cross"))
        assertTrue(OfflineCollections.isKept("ytm:YTMALIAS001"))
    }
}
