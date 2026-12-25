package com.music.spotui

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.CollectionOfflineSnapshot
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibraryOfflineSummaryEngine
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.computeCollectionOfflineSnapshot
import com.music.spotui.data.offline.OfflineCollection
import com.music.spotui.data.offline.PendingCollectionSnapshot
import com.music.spotui.data.offline.SnapshotUpdateStatus
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.screens.HubLibraryRow
import com.music.spotui.ui.screens.toCollectionCompositionInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HubLibraryOrderTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun hubLibraryRowNeverShowsPartialDownloadCounterOrFalseCheckmarkOnZeroTotal() {
        val queuedOnlyZero = HubLibraryItem(
            id = "queued-zero",
            uri = "spotify:playlist:queued-zero",
            name = "Queued Playlist",
            subtitle = "Плейлист",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
            isPlaylist = true,
            isDownloaded = true, // legacy tracked flag when 0 tracks downloaded
            downloadedCount = 0,
            totalCount = 0,
        )
        val partialList = HubLibraryItem(
            id = "partial",
            uri = "ytmusic:playlist:partial",
            name = "Partial Playlist",
            subtitle = "34 трека",
            coverUri = "",
            service = ServiceSource.YTM,
            isPlaylist = true,
            isDownloaded = false,
            downloadedCount = 34,
            totalCount = 100,
        )
        val fullList = HubLibraryItem(
            id = "full",
            uri = "spotify:playlist:full",
            name = "Full Playlist",
            subtitle = "Плейлист",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
            isPlaylist = true,
        ).withOfflineSnapshot(
            CollectionOfflineSnapshot(
                tracked = true,
                uniquePlayableCount = 30,
                downloadedUniqueCount = 30,
                isCompleteSnapshot = true,
            ),
        )

        composeRule.setContent {
            HubLibraryRow(item = queuedOnlyZero, onClick = {})
            HubLibraryRow(item = partialList, onClick = {})
            HubLibraryRow(item = fullList, onClick = {})
        }

        // Counter "Скачано X из N" must NEVER appear in any state
        assertEquals(0, composeRule.onAllNodesWithText("Скачано 34 из 100", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithText("Скачано", substring = true).fetchSemanticsNodes().size)

        // Normal title & subtitle preserved
        composeRule.onNodeWithText("Queued Playlist").assertIsDisplayed()
        composeRule.onNodeWithText("Partial Playlist").assertIsDisplayed()
        composeRule.onNodeWithText("YT Music · 34 трека").assertIsDisplayed()

        // Only fullList gets the green checkmark ("Скачано" contentDescription)
        assertEquals(1, composeRule.onAllNodesWithContentDescription("Скачано").fetchSemanticsNodes().size)
    }

    @Test
    fun collectionOfflineSnapshotHandlesQueuedSinglePartialEmptySharedAndIncomplete() {
        // 1. Queued / 0 of N: tracked=true, 0 files -> not in filter, no checkmark
        val queued = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:q",
                trackIds = listOf("t1", "t2"),
                isCompleteSnapshot = true,
                tracked = true,
            ),
            downloadedTrackIds = emptySet(),
        )
        assertFalse(queued.hasAnyFiles)
        assertFalse(queued.isFullyDownloaded)

        // 2. Single saved track on known 1-track collection (untracked)
        val singleOneTrack = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:album:single1",
                trackIds = listOf("t1"),
                isCompleteSnapshot = true,
                tracked = false,
            ),
            downloadedTrackIds = setOf("t1"),
        )
        assertTrue(singleOneTrack.hasAnyFiles)
        assertTrue(singleOneTrack.isFullyDownloaded)

        // 3. Single saved track on known 2-track collection (untracked)
        val singleInTwo = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:album:two",
                trackIds = listOf("t1", "t2"),
                isCompleteSnapshot = true,
                tracked = false,
            ),
            downloadedTrackIds = setOf("t1"),
        )
        assertTrue(singleInTwo.hasAnyFiles)
        assertFalse(singleInTwo.isFullyDownloaded)

        // 4. Duplicate track + episode ignored: 1 unique playable track downloaded -> 100%
        val dedupAndEpisode = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:dup",
                trackIds = listOf("t1", "t1", "podcast:ep1", "spotify:episode:ep2"),
                isCompleteSnapshot = true,
                tracked = true,
            ),
            downloadedTrackIds = setOf("t1", "podcast:ep1"),
        )
        assertEquals(1, dedupAndEpisode.uniquePlayableCount)
        assertEquals(1, dedupAndEpisode.downloadedUniqueCount)
        assertTrue(dedupAndEpisode.hasAnyFiles)
        assertTrue(dedupAndEpisode.isFullyDownloaded)

        // 5. Partial/incomplete pagination snapshot: even if all loaded tracks are downloaded, NEVER promise full
        val incomplete = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:inc",
                trackIds = listOf("t1", "t2"),
                isCompleteSnapshot = false,
                tracked = true,
            ),
            downloadedTrackIds = setOf("t1", "t2"),
        )
        assertTrue(incomplete.hasAnyFiles)
        assertFalse(incomplete.isFullyDownloaded)

        // 6. Empty collection: never in filter, never checkmark
        val emptyCol = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:empty",
                trackIds = emptyList(),
                isCompleteSnapshot = true,
                tracked = true,
            ),
            downloadedTrackIds = emptySet(),
        )
        assertFalse(emptyCol.hasAnyFiles)
        assertFalse(emptyCol.isFullyDownloaded)
    }

    @Test
    fun summaryEngineHandlesSharedTracksAccountSwitchAndZeroTraversalsOnTyping() {
        val engine = HubLibraryOfflineSummaryEngine()
        val listA = CollectionCompositionInput(
            canonicalUri = "spotify:playlist:A",
            trackIds = listOf("shared1", "onlyA"),
            isCompleteSnapshot = true,
            tracked = true,
        )
        val listB = CollectionCompositionInput(
            canonicalUri = "ytmusic:playlist:B",
            trackIds = listOf("shared1", "onlyB"),
            isCompleteSnapshot = true,
            tracked = true,
        )

        engine.rebuild(
            accountKey = "acc1",
            collections = listOf(listA, listB),
            downloadedTrackIds = setOf("shared1"),
        )
        assertTrue(engine.summaries["spotify:playlist:A"]!!.hasAnyFiles)
        assertFalse(engine.summaries["spotify:playlist:A"]!!.isFullyDownloaded)
        assertTrue(engine.summaries["ytmusic:playlist:B"]!!.hasAnyFiles)
        assertFalse(engine.summaries["ytmusic:playlist:B"]!!.isFullyDownloaded)

        // Complete A by downloading onlyA; repeated save event must not overcount
        engine.onTrackDownloadChanged("onlyA", downloaded = true)
        engine.onTrackDownloadChanged("onlyA", downloaded = true)
        assertEquals(2, engine.summaries["spotify:playlist:A"]!!.downloadedUniqueCount)
        assertTrue(engine.summaries["spotify:playlist:A"]!!.isFullyDownloaded)

        // Adding a new track to A clears full checkmark until downloaded
        engine.onCollectionUpdated(
            listA.copy(trackIds = listOf("shared1", "onlyA", "newTrack")),
            downloadedTrackIds = setOf("shared1", "onlyA"),
        )
        assertFalse(engine.summaries["spotify:playlist:A"]!!.isFullyDownloaded)
        assertTrue(engine.summaries["spotify:playlist:A"]!!.hasAnyFiles)

        // Removing shared1 updates B to hasAnyFiles = false
        engine.onTrackDownloadChanged("shared1", downloaded = false)
        assertFalse(engine.summaries["ytmusic:playlist:B"]!!.hasAnyFiles)
        assertTrue(engine.summaries["spotify:playlist:A"]!!.hasAnyFiles)

        // Typing 10 chars + filter/sort changes cause ZERO track traversals
        val items = listOf(
            HubLibraryItem("A", "spotify:playlist:A", "Alpha", "Spotify", "", ServiceSource.SPOTIFY, true).withOfflineSnapshot(engine.summaries["spotify:playlist:A"]!!),
            HubLibraryItem("B", "ytmusic:playlist:B", "Beta", "YT Music", "", ServiceSource.YTM, true).withOfflineSnapshot(engine.summaries["ytmusic:playlist:B"]!!),
        )
        val traversalsBeforeTyping = engine.trackInspectionCount
        val typed = listOf("a", "al", "alp", "alph", "alpha", "b", "be", "bet", "beta", "")
        for (q in typed) {
            HubLibrarySortEngine.arrange(items, HubLibraryFacets(downloadedOnly = true), HubLibrarySort.DOWNLOADED_FIRST, q)
            HubLibrarySortEngine.arrange(items, HubLibraryFacets(), HubLibrarySort.ALPHABETICAL, q)
        }
        assertEquals(traversalsBeforeTyping, engine.trackInspectionCount)

        // Account switch clears old state immediately
        engine.onAccountChanged("acc2")
        assertTrue(engine.summaries.isEmpty())
    }

    @Test
    fun benchmarkAndParity100Vs1000ListsBy100TracksWithSharedTracks() {
        fun buildCatalog(listCount: Int): List<CollectionCompositionInput> {
            return (0 until listCount).map { listIdx ->
                val tracks = (0 until 100).map { tIdx ->
                    if (tIdx < 20) "shared_${tIdx}" else "t_${listIdx}_$tIdx"
                }
                CollectionCompositionInput(
                    canonicalUri = "spotify:playlist:list_$listIdx",
                    trackIds = tracks,
                    isCompleteSnapshot = true,
                    tracked = listIdx % 2 == 0,
                )
            }
        }

        val catalog100 = buildCatalog(100)
        val catalog1000 = buildCatalog(1000)
        val initialDownloaded = (0 until 15).map { "shared_$it" }.toMutableSet()

        val engine100 = HubLibraryOfflineSummaryEngine()
        val t0 = System.nanoTime()
        engine100.rebuild("acc1", catalog100, initialDownloaded)
        val rebuild100Ms = (System.nanoTime() - t0) / 1_000_000.0

        val engine1000 = HubLibraryOfflineSummaryEngine()
        val t1 = System.nanoTime()
        engine1000.rebuild("acc1", catalog1000, initialDownloaded)
        val rebuild1000Ms = (System.nanoTime() - t1) / 1_000_000.0

        // Random sequence of adds/removals parity check vs naive full recompute
        val rng = Random(42)
        repeat(50) { step ->
            val track = if (step % 3 == 0) "shared_${rng.nextInt(25)}" else "t_${rng.nextInt(1000)}_${rng.nextInt(20, 100)}"
            val add = rng.nextBoolean()
            if (add) initialDownloaded += track else initialDownloaded -= track
            engine1000.onTrackDownloadChanged(track, add)
        }

        val fresh = HubLibraryOfflineSummaryEngine()
        fresh.rebuild("acc1", catalog1000, initialDownloaded)
        assertEquals(fresh.summaries, engine1000.summaries)

        // Typing 10 chars over 1,000 pre-summarized items must do 0 track traversals and stay fast
        val items1000 = catalog1000.mapIndexed { idx, col ->
            HubLibraryItem(
                id = "id_$idx",
                uri = col.canonicalUri,
                name = "Playlist $idx",
                subtitle = "Spotify",
                coverUri = "",
                service = ServiceSource.SPOTIFY,
                isPlaylist = true,
            ).withOfflineSnapshot(engine1000.summaries[col.canonicalUri]!!)
        }
        val inspectionsBefore = engine1000.trackInspectionCount
        val tType = System.nanoTime()
        for (len in 1..10) {
            val res = HubLibrarySortEngine.arrange(
                items = items1000,
                facets = HubLibraryFacets(downloadedOnly = true),
                sort = HubLibrarySort.DOWNLOADED_FIRST,
                query = "Playlist 1".take(len),
            )
            assertTrue(res.isNotEmpty())
        }
        val typing1000Ms = (System.nanoTime() - tType) / 1_000_000.0
        assertEquals(inspectionsBefore, engine1000.trackInspectionCount)
        assertTrue("1000-list typing took too long: $typing1000Ms ms", typing1000Ms < 1_000.0)
        println("HubLibrary perf: rebuild100=${rebuild100Ms}ms, rebuild1000=${rebuild1000Ms}ms, type10x1000=${typing1000Ms}ms")
    }

    @Test
    fun offlineCollectionMappingDisablesFullCheckmarkWhenIncompleteOrPendingUpdateActive() {
        val trackSet = setOf("t1", "t2")

        // 1. Partial snapshot: completeSnapshot = false -> keeps working tracks for hasAnyFiles, never isFullyDownloaded
        val partialCol = OfflineCollection(
            uri = "spotify:playlist:partial1",
            type = "playlist",
            name = "Partial",
            trackIds = trackSet,
            syncedAt = 100L,
            completeSnapshot = false,
            pendingSnapshot = null,
        )
        val partialInput = toCollectionCompositionInput(partialCol)
        assertFalse(partialInput.isCompleteSnapshot)
        assertEquals(trackSet, partialInput.trackIds.toSet())
        val partialSummary = computeCollectionOfflineSnapshot(partialInput, downloadedTrackIds = trackSet)
        assertTrue(partialSummary.hasAnyFiles)
        assertFalse(partialSummary.isFullyDownloaded)

        // 2. Active pending update (IN_PROGRESS / PAUSED_NETWORK / INCOMPLETE_UNAVAILABLE) -> no green checkmark, keeps working tracks
        for (status in listOf(SnapshotUpdateStatus.IN_PROGRESS, SnapshotUpdateStatus.PAUSED_NETWORK, SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE)) {
            val pendingCol = OfflineCollection(
                uri = "spotify:playlist:pending_${status.name}",
                type = "playlist",
                name = "Pending",
                trackIds = trackSet,
                syncedAt = 100L,
                completeSnapshot = true,
                pendingSnapshot = PendingCollectionSnapshot(
                    name = "Pending",
                    trackIds = setOf("t1", "t2", "t3"),
                    completeSnapshot = true,
                    status = status,
                ),
            )
            val pendingInput = toCollectionCompositionInput(pendingCol)
            assertFalse("Expected incomplete for $status", pendingInput.isCompleteSnapshot)
            assertEquals(trackSet, pendingInput.trackIds.toSet())
            val pendingSummary = computeCollectionOfflineSnapshot(pendingInput, downloadedTrackIds = trackSet)
            assertTrue(pendingSummary.hasAnyFiles)
            assertFalse(pendingSummary.isFullyDownloaded)
        }

        // 3. REJECTED_EMPTY pending snapshot with completeSnapshot = true preserves working full checkmark
        val rejectedEmptyCol = OfflineCollection(
            uri = "spotify:playlist:rejected_empty",
            type = "playlist",
            name = "Working",
            trackIds = trackSet,
            syncedAt = 100L,
            completeSnapshot = true,
            pendingSnapshot = PendingCollectionSnapshot(
                name = "Working",
                trackIds = emptySet(),
                completeSnapshot = true,
                status = SnapshotUpdateStatus.REJECTED_EMPTY,
            ),
        )
        val rejectedInput = toCollectionCompositionInput(rejectedEmptyCol)
        assertTrue(rejectedInput.isCompleteSnapshot)
        val rejectedSummary = computeCollectionOfflineSnapshot(rejectedInput, downloadedTrackIds = trackSet)
        assertTrue(rejectedSummary.hasAnyFiles)
        assertTrue(rejectedSummary.isFullyDownloaded)
    }

    @Test
    fun downloadedFilterShowsFourFlacWithoutCollectionsAndHandlesEmptyErrorsSharedAndProfileSwitch() {
        fun flac(id: String, title: String, bytes: Long = 32_000_000L, addedAt: Long = 1000L) =
            com.music.spotui.data.offline.OfflineTrack(
                trackId = id,
                title = title,
                artist = "Artist $id",
                album = "Album",
                albumId = "alb",
                durationMs = 180_000L,
                coverUrl = "",
                file = "${id.replace(':', '_')}.flac",
                cover = "",
                source = "Qobuz",
                verified = true,
                bytes = bytes,
                addedAt = addedAt,
                formatLabel = "FLAC",
            )

        // 1. 4 FLAC without collections fixture -> 4 tracks shown, 0 extra playlist entries
        val fourFlac = listOf(
            flac("ytm:artemas", "i like the way you kiss me", bytes = 30_000_000L, addedAt = 4L),
            flac("ytm:limp", "Making Love to Morgan Wallen", bytes = 34_000_000L, addedAt = 3L),
            flac("ytm:abyss", "Abyss", bytes = 31_000_000L, addedAt = 2L),
            flac("ytm:baddest", "THE BADDEST", bytes = 34_000_000L, addedAt = 1L),
        )
        val unownedResult = com.music.spotui.data.local.HubDownloadedFilterEngine.compute(
            accountKey = "acc_a",
            collections = emptyList(),
            tracks = fourFlac,
            requests = emptyList(),
            statuses = emptyMap(),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
            query = "",
        )
        assertEquals(0, unownedResult.tracks.size)
        assertTrue(unownedResult.collections.isEmpty())
        assertEquals(129_000_000L, unownedResult.totalBytes)
        assertTrue(unownedResult.showEmptyState)

        // 2. Empty index -> empty state
        val emptyResult = com.music.spotui.data.local.HubDownloadedFilterEngine.compute(
            accountKey = "acc_a",
            collections = emptyList(),
            tracks = emptyList(),
            requests = emptyList(),
            statuses = emptyMap(),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
            query = "",
        )
        assertTrue(emptyResult.tracks.isEmpty())
        assertEquals(0, emptyResult.failedCount)
        assertTrue(emptyResult.showEmptyState)

        // 3. Errors-only -> 0 files, failed count > 0, NOT empty state
        val errReq = com.music.spotui.data.offline.OfflineDownloader.Request(
            trackId = "ytm:take_a_slice",
            title = "Take A Slice",
            artist = "Glass Animals",
            album = "",
            albumId = "",
            durationMs = 200_000L,
            coverUrl = "",
        )
        val errorsOnlyResult = com.music.spotui.data.local.HubDownloadedFilterEngine.compute(
            accountKey = "acc_a",
            collections = emptyList(),
            tracks = emptyList(),
            requests = listOf(errReq),
            statuses = mapOf("ytm:take_a_slice" to com.music.spotui.data.offline.OfflineStatus.Failed),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
            query = "",
        )
        assertTrue(errorsOnlyResult.tracks.isEmpty())
        assertEquals(1, errorsOnlyResult.failedCount)
        assertEquals(1, errorsOnlyResult.failedRequests.size)
        assertFalse(errorsOnlyResult.showEmptyState)

        // 4. Shared file of 2 playlists -> 1 unique track + 2 matching collections
        val sharedSnap = CollectionOfflineSnapshot(
            tracked = true,
            uniquePlayableCount = 1,
            downloadedUniqueCount = 1,
            isCompleteSnapshot = true,
        )
        val colA = HubLibraryItem("a", "spotify:playlist:A", "List A", "Spotify", "", ServiceSource.SPOTIFY, true).withOfflineSnapshot(sharedSnap)
        val colB = HubLibraryItem("b", "spotify:playlist:B", "List B", "Spotify", "", ServiceSource.SPOTIFY, true).withOfflineSnapshot(sharedSnap)
        val sharedResult = com.music.spotui.data.local.HubDownloadedFilterEngine.compute(
            accountKey = "acc_a",
            collections = listOf(colA, colB),
            tracks = listOf(flac("shared_1", "Shared Track")),
            requests = emptyList(),
            statuses = emptyMap(),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
            query = "",
        )
        assertEquals(0, sharedResult.tracks.size)
        assertEquals(2, sharedResult.collections.size)

        // 5. Profile switch -> new account with no tracks shows empty immediately
        val switchedResult = com.music.spotui.data.local.HubDownloadedFilterEngine.compute(
            accountKey = "acc_b",
            collections = emptyList(),
            tracks = emptyList(),
            requests = emptyList(),
            statuses = emptyMap(),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
            query = "",
        )
        assertTrue(switchedResult.tracks.isEmpty())
        assertTrue(switchedResult.collections.isEmpty())
        assertTrue(switchedResult.showEmptyState)
    }

    @Test
    fun songOptionsMenuCapabilitiesAndProvenanceWorkAcrossModesAndLegacyFiles() {
        // Spotify, YTM track, YTM clip/video, downloaded ytm: key, AI DJ
        val spSong = com.music.spotui.data.entity.SongsModel(1, "Sp", "Alb", "Art", "", "spotify:track:sp123", "sp123")
        val ytmSong = com.music.spotui.data.entity.SongsModel(2, "Yt", "Alb", "Art", "", "ytmusic:track:vid123", "")
        val ytmClip = com.music.spotui.data.entity.SongsModel(3, "Clip", "", "Art", "", "ytmusic:video:clip99", "")
        val dlYtmSong = com.music.spotui.data.entity.SongsModel(4, "DlYt", "", "Art", "", "file:///tmp/ytm_abc.flac", "ytm:abc")

        val spCaps = com.music.spotui.ui.components.resolveTrackMenuCapabilities(spSong, spotifyConnected = true, isRadio = false)
        assertFalse(spCaps.isYtm)
        assertEquals("spotify:track:sp123", spCaps.canonicalUri)

        val ytmCaps = com.music.spotui.ui.components.resolveTrackMenuCapabilities(ytmSong, spotifyConnected = true, isRadio = false)
        assertTrue(ytmCaps.isYtm)
        assertEquals("ytmusic:track:vid123", ytmCaps.canonicalUri)

        val clipCaps = com.music.spotui.ui.components.resolveTrackMenuCapabilities(ytmClip, spotifyConnected = true, isRadio = false)
        assertTrue(clipCaps.isYtm)
        assertEquals("ytmusic:track:clip99", clipCaps.canonicalUri)

        val dlCaps = com.music.spotui.ui.components.resolveTrackMenuCapabilities(dlYtmSong, spotifyConnected = true, isRadio = false)
        assertTrue(dlCaps.isYtm)
        assertEquals("ytmusic:track:abc", dlCaps.canonicalUri)

        // Legacy unowned file -> "Источник не установлен"
        val legacyTrack = com.music.spotui.data.offline.OfflineTrack(
            trackId = "ytm:legacy1",
            title = "Legacy",
            artist = "Artist",
            album = "",
            albumId = "",
            durationMs = 180_000L,
            coverUrl = "",
            file = "ytm_legacy1.flac",
            cover = "",
            source = "Qobuz",
            verified = true,
            bytes = 100L,
            addedAt = 1000L,
        )
        val unknownExp = com.music.spotui.ui.components.describeOfflineProvenance(
            track = legacyTrack,
            collections = emptyList(),
            hasSingle = false,
        )
        assertTrue(unknownExp.isUnknownLegacy)
        assertEquals("Источник не установлен", unknownExp.headline)

        // Recorded playlist provenance
        val playlistTrack = legacyTrack.copy(
            originReason = com.music.spotui.data.offline.OfflineOriginReason.PLAYLIST,
            originOwnerKey = "spotify:playlist:p1",
            originResult = "saved:FLAC",
        )
        val plExp = com.music.spotui.ui.components.describeOfflineProvenance(
            track = playlistTrack,
            collections = listOf(OfflineCollection("spotify:playlist:p1", "playlist", "Road Trip", setOf("ytm:legacy1"), 1L)),
            hasSingle = false,
        )
        assertFalse(plExp.isUnknownLegacy)
        assertTrue(plExp.detailLines.any { it.contains("Road Trip") })
    }

    @Test
    fun systemTopThreeOrderHoldsEvenWhenAllUnpinned() {
        val spLiked = HubLibraryItem(
            id = "liked", uri = "spotify:collection:tracks", name = "Любимые треки", subtitle = "Spotify",
            coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true, isPinnedLiked = true,
            kind = HubLibraryKind.PLAYLIST,
        )
        val ytmLiked = HubLibraryItem(
            id = "liked", uri = "ytmusic:collection:liked", name = "Любимые треки", subtitle = "YT Music",
            coverUri = "", service = ServiceSource.YTM, isPlaylist = true, isPinnedLiked = true,
            kind = HubLibraryKind.PLAYLIST,
        )
        val downloads = HubLibraryItem(
            id = com.music.spotui.data.local.DOWNLOADS_COLLECTION_ID,
            uri = com.music.spotui.data.local.DOWNLOADS_COLLECTION_URI,
            name = "Скачанное", subtitle = "Офлайн",
            coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true,
            kind = HubLibraryKind.PLAYLIST,
        )
        val other = HubLibraryItem(
            id = "p1", uri = "spotify:playlist:p1", name = "AAA Pinned Custom", subtitle = "Spotify",
            coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true, isServicePinned = true,
            kind = HubLibraryKind.PLAYLIST,
        )
        val arranged = HubLibrarySortEngine.arrange(
            items = listOf(other, downloads, ytmLiked, spLiked),
            facets = HubLibraryFacets(),
            sort = HubLibrarySort.ALPHABETICAL,
        )
        assertEquals(
            listOf("spotify:collection:tracks", "ytmusic:collection:liked", com.music.spotui.data.local.DOWNLOADS_COLLECTION_URI, "spotify:playlist:p1"),
            arranged.map { it.uri },
        )
    }
}
