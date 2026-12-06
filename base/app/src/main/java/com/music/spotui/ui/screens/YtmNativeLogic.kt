package com.music.spotui.ui.screens

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.ytmusic.YtmLibrarySnapshot
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.DualHomeMerge
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.VideoClipItem

enum class YtmLibrarySort(val label: String) {
    DEFAULT("По умолчанию"),
    TITLE_ASC("А–Я"),
    TITLE_DESC("Я–А"),
    DOWNLOADED_FIRST("Сначала скачанные"),
}

enum class ShelfRenderBlock { CARDS, TRACKS_4ROW, VIDEOS_16_9 }

/**
 * Pure JVM-testable helpers for native YouTube Music Home, Explore, Samples, and Library screens.
 */
object YtmNativeLogic {

    fun shelfRenderBlocks(section: DualRecSection): List<ShelfRenderBlock> = when (section.layoutKind) {
        ShelfLayoutKind.VIDEOS_16_9 -> when {
            section.videos.isNotEmpty() -> listOf(ShelfRenderBlock.VIDEOS_16_9)
            section.cards.isNotEmpty() -> listOf(ShelfRenderBlock.CARDS)
            section.tracks.isNotEmpty() -> listOf(ShelfRenderBlock.TRACKS_4ROW)
            else -> emptyList()
        }
        ShelfLayoutKind.TRACKS_4ROW -> when {
            section.tracks.isNotEmpty() -> listOf(ShelfRenderBlock.TRACKS_4ROW)
            section.cards.isNotEmpty() -> listOf(ShelfRenderBlock.CARDS)
            section.videos.isNotEmpty() -> listOf(ShelfRenderBlock.VIDEOS_16_9)
            else -> emptyList()
        }
        ShelfLayoutKind.MIXED -> buildList {
            if (section.cards.isNotEmpty()) add(ShelfRenderBlock.CARDS)
            if (section.videos.isNotEmpty()) add(ShelfRenderBlock.VIDEOS_16_9)
            if (section.videos.isEmpty() && section.tracks.isNotEmpty()) add(ShelfRenderBlock.TRACKS_4ROW)
        }
        ShelfLayoutKind.CARDS -> when {
            section.cards.isNotEmpty() -> listOf(ShelfRenderBlock.CARDS)
            section.tracks.isNotEmpty() -> listOf(ShelfRenderBlock.TRACKS_4ROW)
            section.videos.isNotEmpty() -> listOf(ShelfRenderBlock.VIDEOS_16_9)
            else -> emptyList()
        }
    }

    fun quickPickColumns(tracks: List<DualTrackItem>, rowsPerColumn: Int = 4): List<List<DualTrackItem>> {
        if (tracks.isEmpty()) return emptyList()
        return tracks.chunked(rowsPerColumn.coerceAtLeast(1))
    }

    fun dynamicHomeShelves(state: DualHomeState): List<DualRecSection> {
        val hasDedicatedQuickPicks = state.ytmQuickPicks.isNotEmpty()
        val hasDedicatedListenAgain = state.ytmListenAgain.isNotEmpty()
        return state.ytmShelves.filter { section ->
            val skipQuick = hasDedicatedQuickPicks && section.isQuickPicks
            val skipListenAgain = hasDedicatedListenAgain && section.isListenAgain
            !skipQuick && !skipListenAgain &&
                (section.cards.isNotEmpty() || section.tracks.isNotEmpty() || section.videos.isNotEmpty())
        }
    }

    fun shouldLoadMoreHome(
        lastVisibleIndex: Int,
        totalItemsCount: Int,
        continuation: String?,
        loadingMore: Boolean,
        thresholdFromEnd: Int = 3,
    ): Boolean {
        if (continuation.isNullOrBlank() || loadingMore || totalItemsCount <= 0) return false
        return lastVisibleIndex >= (totalItemsCount - 1 - thresholdFromEnd).coerceAtLeast(0)
    }

    fun shouldLoadMoreSamples(
        currentPage: Int,
        totalPages: Int,
        continuation: String?,
        loadingMore: Boolean,
        thresholdFromEnd: Int = 2,
    ): Boolean {
        if (continuation.isNullOrBlank() || loadingMore || totalPages <= 0) return false
        return currentPage >= (totalPages - 1 - thresholdFromEnd).coerceAtLeast(0)
    }

    fun sampleShareText(sample: YtmParse.YtmSampleItem): String {
        val url = "https://music.youtube.com/watch?v=${sample.videoId}"
        val header = listOf(sample.title, sample.artist).filter { it.isNotBlank() }.joinToString(" — ")
        return if (header.isNotBlank()) "$header\n$url" else url
    }

    fun sampleToSongsModel(sample: YtmParse.YtmSampleItem): SongsModel = SongsModel(
        id = "ytm:${sample.videoId}".hashCode() and 0x7fffffff,
        title = sample.title,
        album = sample.albumTitle,
        singer = sample.artist.ifBlank { "YouTube Music" },
        coverUri = sample.thumbnailUrl,
        url = "ytmusic:track:${sample.videoId}",
        spotifyTrackId = "",
        explicit = false,
        durationMs = YtmParse.lengthMs(sample.durationText)?.toInt() ?: 0,
    )

    fun sampleToVideoClip(sample: YtmParse.YtmSampleItem): VideoClipItem = VideoClipItem(
        videoId = sample.videoId,
        title = sample.title,
        subtitle = sample.artist,
        thumbnailUrl = sample.thumbnailUrl,
        durationText = sample.durationText.orEmpty(),
        service = ServiceSource.YTM,
    )

    fun sortPlaylists(
        playlists: List<Playlist>,
        sort: YtmLibrarySort,
        isDownloaded: (Playlist) -> Boolean,
    ): List<Playlist> {
        val filtered = playlists.filterNot { it.uri.endsWith(":LM") }
        return when (sort) {
            YtmLibrarySort.DEFAULT -> filtered
            YtmLibrarySort.TITLE_ASC -> filtered.sortedBy { it.name.lowercase() }
            YtmLibrarySort.TITLE_DESC -> filtered.sortedByDescending { it.name.lowercase() }
            YtmLibrarySort.DOWNLOADED_FIRST -> filtered.sortedWith(
                compareByDescending<Playlist> { isDownloaded(it) }.thenBy { it.name.lowercase() },
            )
        }
    }

    fun flattenMoodCards(shelves: List<YtmParse.YtmShelf>): List<DualRecCard> =
        DualHomeMerge.buildYtmSections(shelves)
            .flatMap { it.cards }
            .distinctBy { it.uri.ifBlank { it.id } }

    fun sortSongs(
        songs: List<SongsModel>,
        sort: YtmLibrarySort,
        isDownloaded: (SongsModel) -> Boolean,
    ): List<SongsModel> {
        val unique = songs.distinctBy { it.url }
        return when (sort) {
            YtmLibrarySort.DEFAULT -> unique
            YtmLibrarySort.TITLE_ASC -> unique.sortedBy { it.title.lowercase() }
            YtmLibrarySort.TITLE_DESC -> unique.sortedByDescending { it.title.lowercase() }
            YtmLibrarySort.DOWNLOADED_FIRST -> unique.sortedWith(
                compareByDescending<SongsModel> { isDownloaded(it) }.thenBy { it.title.lowercase() },
            )
        }
    }

    fun mergeAndSortAlbums(
        snapshot: YtmLibrarySnapshot,
        sort: YtmLibrarySort,
        isDownloaded: (Album) -> Boolean,
    ): List<Album> {
        val fromLiked = snapshot.tracks.mapNotNull { t ->
            val ref = t.album ?: return@mapNotNull null
            if (ref.uri.isBlank()) return@mapNotNull null
            Album(
                uri = ref.uri,
                name = ref.name,
                artists = t.artists,
                images = ref.images,
                type = "album",
                releaseDate = null,
                trackCount = 0,
            )
        }
        val merged = (snapshot.albums + fromLiked)
            .filter { it.uri.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.uri }
        return when (sort) {
            YtmLibrarySort.DEFAULT -> merged
            YtmLibrarySort.TITLE_ASC -> merged.sortedBy { it.name.lowercase() }
            YtmLibrarySort.TITLE_DESC -> merged.sortedByDescending { it.name.lowercase() }
            YtmLibrarySort.DOWNLOADED_FIRST -> merged.sortedWith(
                compareByDescending<Album> { isDownloaded(it) }.thenBy { it.name.lowercase() },
            )
        }
    }

    fun mergeAndSortArtists(
        snapshot: YtmLibrarySnapshot,
        sort: YtmLibrarySort,
    ): List<Artist> {
        val fromLiked = snapshot.tracks.flatMap { it.artists }
            .filter { it.uri.isNotBlank() && it.name.isNotBlank() }
            .map { Artist(uri = it.uri, name = it.name, images = emptyList()) }
        val merged = (snapshot.artists + fromLiked)
            .filter { it.uri.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.uri }
        return when (sort) {
            YtmLibrarySort.DEFAULT -> merged
            YtmLibrarySort.TITLE_ASC, YtmLibrarySort.DOWNLOADED_FIRST -> merged.sortedBy { it.name.lowercase() }
            YtmLibrarySort.TITLE_DESC -> merged.sortedByDescending { it.name.lowercase() }
        }
    }

    fun trackToSongsModel(t: Track): SongsModel {
        val vid = t.uri.substringAfterLast(':')
        return SongsModel(
            id = "ytm:$vid".hashCode() and 0x7fffffff,
            title = t.name,
            album = t.album?.name.orEmpty(),
            singer = t.artists.joinToString(", ") { it.name },
            coverUri = t.album?.images?.best(200)?.url.orEmpty(),
            url = "ytmusic:track:$vid",
            spotifyTrackId = "",
            explicit = t.explicit,
            durationMs = t.durationMs.toInt(),
        )
    }
}
