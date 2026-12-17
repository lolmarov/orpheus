package com.music.spotui.ui.components

import android.app.Application
import app.myspoti.api.ArtistRef
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.account.AccountLibrary
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryOfflineSummaryEngine
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.computeCollectionOfflineSnapshot
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStatus
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.screens.loadAllYtmLikedTracks
import com.music.spotui.ui.screens.ytmLikedHeaderMetaLine
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
class ContextHeaderDownloadSummaryTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("ctx-header-dl-summary").toFile()
        File(tempRoot, "audio").mkdirs()
        File(tempRoot, "covers").mkdirs()
        OfflineStore.load(tempRoot)
        OfflineCollections.resetForTests()
    }

    @After
    fun tearDown() {
        OfflineCollections.resetForTests()
        OfflineStore.load(Files.createTempDirectory("ctx-header-dl-empty").toFile())
        tempRoot.deleteRecursively()
    }

    private fun spotifySong(
        id: Int,
        trackId: String,
        title: String = "Track $id",
        artist: String = "Artist",
        durationMs: Int = 180_000,
    ) = SongsModel(
        id = id,
        title = title,
        album = "Album",
        singer = artist,
        coverUri = "",
        url = if (trackId.isNotBlank()) "spotify:track:$trackId" else "",
        spotifyTrackId = trackId,
        durationMs = durationMs,
    )

    private fun ytmSong(
        id: Int,
        videoId: String,
        title: String = "YTM Track $id",
        artist: String = "Artist",
        durationMs: Int = 180_000,
    ) = SongsModel(
        id = id,
        title = title,
        album = "Album",
        singer = artist,
        coverUri = "",
        url = "ytmusic:track:$videoId",
        spotifyTrackId = "",
        durationMs = durationMs,
    )

    private fun seedRealDownload(
        trackId: String,
        title: String = "Track $trackId",
        artist: String = "Artist",
        durationMs: Long = 180_000L,
    ) {
        val fileName = "${trackId.replace(':', '_')}.flac"
        File(OfflineStore.audioDir, fileName).writeText("flac-bytes")
        OfflineStore.add(
            OfflineTrack(
                trackId = trackId,
                title = title,
                artist = artist,
                album = "Album",
                albumId = "alb1",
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

    private fun page(
        uri: String = "spotify:playlist:pl_summary",
        type: String = "playlist",
        tracks: List<SongsModel>,
        complete: Boolean = true,
    ) = ContextPageModel(
        uri = uri,
        type = type,
        name = "Summary Playlist",
        coverUri = "",
        tracks = tracks,
        complete = complete,
    )

    @Test
    fun zeroOfNPartialFullAndUnavailableCountsExcludeUnavailableFromDownloadedCount() {
        val songs = listOf(
            spotifySong(1, "sp1"),
            spotifySong(2, "sp2"),
            spotifySong(3, "sp3"),
            spotifySong(4, "sp4"),
        )
        val ctx = page(tracks = songs)

        // 0 of N
        val zeroState = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.HUB,
            isTrackDownloaded = { false },
            trackStatus = { OfflineStatus.Unavailable },
        )
        assertEquals(0, zeroState.downloadedCount)
        assertEquals(4, zeroState.unavailableCount)
        assertEquals(4, zeroState.totalDownloadable)
        assertFalse(zeroState.showDeleteDownloads)

        // Partial (1 real file, 2 unavailable, 1 downloading) -> downloadedCount must be 1, NOT 3
        val partialState = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.HUB,
            isTrackDownloaded = { it.spotifyTrackId == "sp1" },
            trackStatus = { key ->
                when (key) {
                    "sp2", "sp3" -> OfflineStatus.Unavailable
                    "sp4" -> OfflineStatus.Downloading(0.5f)
                    else -> null
                }
            },
        )
        assertEquals(1, partialState.downloadedCount)
        assertEquals(2, partialState.unavailableCount)
        assertEquals(4, partialState.totalDownloadable)
        assertTrue(partialState.downloadBusy)
        assertTrue(partialState.showDeleteDownloads)

        // Full (all 4 downloaded)
        val fullState = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.HUB,
            isTrackDownloaded = { true },
            trackStatus = { OfflineStatus.Done },
        )
        assertEquals(4, fullState.downloadedCount)
        assertEquals(0, fullState.unavailableCount)
        assertEquals(4, fullState.totalDownloadable)
        assertFalse(fullState.downloadBusy)
        assertEquals(HubDownloadVisualState.DOWNLOADED, hubDownloadVisualState(false, fullState.downloadedCount, fullState.totalDownloadable, true))
    }

    @Test
    fun missingFileOnDiskIsReconciledAndNotCountedAsDownloaded() {
        seedRealDownload("sp_disk_1")
        seedRealDownload("sp_disk_2")
        val songs = listOf(spotifySong(1, "sp_disk_1"), spotifySong(2, "sp_disk_2"))
        val ctx = page(tracks = songs)

        assertTrue(File(OfflineStore.audioDir, "sp_disk_2.flac").delete())
        val reconciled = OfflineStore.reconcileTracks(listOf("sp_disk_1", "sp_disk_2"))
        assertEquals(1, reconciled)

        val state = ContextHeaderState.build(
            page = ctx,
            appMode = AppMode.HUB,
            isTrackDownloaded = OfflineStore::isDownloaded,
            trackStatus = { OfflineStore.status[it] },
        )
        assertEquals(1, state.downloadedCount)
        assertEquals(2, state.totalDownloadable)
    }

    @Test
    fun crossCatalogCopyCountsInBothContextHeaderAndHubLibraryFilter() {
        // Downloaded from YTM, viewed in Spotify Liked Songs
        seedRealDownload(
            trackId = "ytm:vid_cross_1",
            title = "Blinding Lights",
            artist = "The Weeknd",
            durationMs = 200_000L,
        )
        val spLikedTrack = spotifySong(
            id = 10,
            trackId = "sp_cross_1",
            title = "Blinding Lights (Remastered 2020)",
            artist = "The Weeknd",
            durationMs = 201_000,
        )
        val spOther = spotifySong(20, "sp_missing_2", title = "Other Song", artist = "Other", durationMs = 210_000)
        val likedPage = page(
            uri = "spotify:collection:tracks",
            type = "liked",
            tracks = listOf(spLikedTrack, spOther),
        )

        val headerState = ContextHeaderState.build(
            page = likedPage,
            appMode = AppMode.HUB,
            isTrackDownloaded = OfflineStore::isDownloaded,
            trackStatus = { OfflineStore.status[it] },
        )
        assertEquals(1, headerState.downloadedCount)
        assertEquals(2, headerState.totalDownloadable)

        // After resolving cross-catalog copy, alias-aware keys align HubLibrary filter with ContextHeader
        val downloadedWithAliases = OfflineStore.tracks.keys + OfflineStore.reverseAliasesFor("ytm:vid_cross_1")
        val engine = HubLibraryOfflineSummaryEngine()
        engine.rebuild(
            accountKey = "acc1",
            collections = listOf(
                CollectionCompositionInput(
                    canonicalUri = likedPage.uri,
                    trackIds = likedPage.tracks.map { "spotify:track:${it.spotifyTrackId}" },
                    isCompleteSnapshot = true,
                    tracked = false,
                ),
            ),
            downloadedTrackIds = downloadedWithAliases,
        )
        val snap = engine.summaries[likedPage.uri]!!
        assertEquals(1, snap.downloadedUniqueCount)
        assertTrue(snap.hasAnyFiles)
        assertFalse(snap.isFullyDownloaded)

        val filtered = HubLibrarySortEngine.arrange(
            items = listOf(
                HubLibraryItem(
                    id = "liked",
                    uri = likedPage.uri,
                    name = "Любимые треки",
                    subtitle = "Spotify",
                    coverUri = "",
                    service = ServiceSource.SPOTIFY,
                    isPlaylist = true,
                    isPinnedLiked = true,
                ).withOfflineSnapshot(snap),
            ),
            facets = HubLibraryFacets(downloadedOnly = true),
            sort = HubLibrarySort.RECENT,
        )
        assertEquals(1, filtered.size)

        // Unavailable-only track must NOT be matched by HubLibrary Downloaded filter
        val unavailOnly = computeCollectionOfflineSnapshot(
            CollectionCompositionInput(
                canonicalUri = "spotify:playlist:unavail",
                trackIds = listOf("sp_missing_2"),
                isCompleteSnapshot = true,
                tracked = true,
            ),
            downloadedTrackIds = downloadedWithAliases,
        )
        assertFalse(unavailOnly.hasAnyFiles)
        assertEquals(0, unavailOnly.downloadedUniqueCount)
    }

    @Test
    fun ytmLikedPartialPaginationPreservesIncompleteFlagAndAccurateMetaLine() = runBlocking {
        val allTracks = (1..25).map { i ->
            Track(
                uri = "ytmusic:track:vid_$i",
                name = "Song $i",
                durationMs = 180_000L,
                artists = listOf(ArtistRef("ytmusic:artist:a$i", "Artist $i")),
                album = null,
            )
        }
        val cappedLib = object : AccountLibrary {
            override val provider: String = "ytmusic"
            override suspend fun likedTracks(offset: Int, limit: Int): Page<Track> {
                val slice = allTracks.drop(offset).take(limit)
                val next = if (offset + slice.size < allTracks.size) offset + slice.size else null
                return Page(slice, offset, allTracks.size, next)
            }
            override suspend fun playlists(): List<Playlist> = emptyList()
            override suspend fun playlistTracks(uri: Uri, offset: Int, limit: Int): Page<Track> = Page(emptyList(), offset, 0, null)
            override suspend fun history(limit: Int): List<Track> = emptyList()
        }

        val partial = loadAllYtmLikedTracks(cappedLib, maxTracks = 10)
        assertEquals(10, partial.tracks.size)
        assertEquals(25, partial.totalCount)
        assertFalse("Capped pagination with nextOffset != null must report complete=false", partial.complete)
        val meta = ytmLikedHeaderMetaLine(partial.tracks.size, partial.totalCount, partial.complete)
        assertTrue(meta.contains("10") && meta.contains("25"))

        val full = loadAllYtmLikedTracks(cappedLib, maxTracks = 100)
        assertEquals(25, full.tracks.size)
        assertEquals(25, full.totalCount)
        assertTrue(full.complete)
    }
}
