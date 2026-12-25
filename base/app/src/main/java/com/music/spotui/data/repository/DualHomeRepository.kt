package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.Shelf
import app.myspoti.api.TimeRange
import app.myspoti.api.Track
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.preferences.HubFeedPrefs
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

internal class DefaultSpotifyFeedAdapter : SpotifyFeedAdapter {
    override val isReady: Boolean
        get() = MyspotiRuntime.api.ready.value

    override suspend fun awaitReady(timeoutMs: Long): Boolean =
        MyspotiRuntime.api.ready.value ||
            withTimeoutOrNull(timeoutMs) { MyspotiRuntime.api.ready.first { it } } != null

    override suspend fun homeFeed(facet: String, itemsPerShelf: Int): SpotifyHomeFeed? =
        MyspotiRuntime.api.home.feed(facet, itemsPerShelf)

    override suspend fun madeForYouShelves(): List<Shelf> {
        val cats = runCatching { MyspotiRuntime.api.home.categories() }.getOrDefault(emptyList())
        val matchedUri = cats.firstOrNull {
            "0JQ5DAt0tbjZptfcdMSKl3" in it.uri ||
                it.title.contains("для тебя", ignoreCase = true) ||
                it.title.contains("made for you", ignoreCase = true)
        }?.uri
        val candidates = listOfNotNull(
            matchedUri,
            "spotify:page:0JQ5DAt0tbjZptfcdMSKl3",
            "spotify:genre:0JQ5DAt0tbjZptfcdMSKl3",
        ).distinct()
        return candidates.firstNotNullOfOrNull { uri ->
            runCatching { MyspotiRuntime.api.home.category(uri) }.getOrNull()
                ?.takeIf { it.shelves.isNotEmpty() }
        }?.shelves.orEmpty()
    }

    override suspend fun likedCount(): Int =
        MyspotiRuntime.api.library.likedTracks(0, 1).total

    override suspend fun recentEntries(limit: Int): List<RecentEntry> =
        MyspotiRuntime.api.recents.recentEntries(0, limit).items

    override suspend fun whatsNewAlbums(limit: Int): List<Album> =
        MyspotiRuntime.api.home.whatsNew(0, limit).items

    override suspend fun newReleases(): List<AlbumsModel> =
        Graph.api.newReleases()

    override suspend fun chartTracks(limit: Int): List<Track> {
        val cats = runCatching { MyspotiRuntime.api.home.categories() }.getOrDefault(emptyList())
        val chartsCat = cats.firstOrNull {
            it.title.contains("chart", ignoreCase = true) ||
                it.title.contains("чарт", ignoreCase = true) ||
                it.uri.contains("charts", ignoreCase = true)
        }
        val playlistUri = chartsCat?.let { cat ->
            runCatching {
                MyspotiRuntime.api.home.category(cat.uri).shelves
                    .flatMap { it.items }
                    .firstOrNull { it.kind == MediaKind.PLAYLIST }?.uri
            }.getOrNull()
        } ?: runCatching {
            MyspotiRuntime.api.search.playlists("Top 50 Global", limit = 3).items.firstOrNull()?.uri
        }.getOrNull()

        if (playlistUri != null) {
            val tracks = runCatching { MyspotiRuntime.api.playlists.tracks(playlistUri, 0, limit).items }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) return tracks
        }

        return runCatching {
            MyspotiRuntime.api.users.top(TimeRange.SHORT_TERM, limit).tracks
        }.getOrDefault(emptyList())
    }

    override suspend fun categories(): List<Category> =
        MyspotiRuntime.api.home.categories()

    override suspend fun categoryPage(uri: String): BrowsePage? =
        MyspotiRuntime.api.home.category(uri)

    override suspend fun playlistInfo(uri: String): Playlist? =
        runCatching { MyspotiRuntime.api.playlists.playlist(uri) }.getOrNull()

    override suspend fun playlistFirstTrackCover(uri: String): String? {
        val tracks = runCatching { MyspotiRuntime.api.playlists.tracks(uri, 0, 10).items }.getOrDefault(emptyList())
        return tracks.firstNotNullOfOrNull { track ->
            val imgs = track.album?.images.orEmpty().ifEmpty { track.images }
            DualHomeMerge.bestCover(imgs).takeIf { !DualHomeMerge.isPlaceholderReleaseRadarCover(it) }
        }
    }

    override suspend fun findReleaseRadarPlaylist(): Playlist? {
        fun isReleaseRadar(p: Playlist): Boolean {
            val u = p.uri.lowercase()
            val t = p.name.lowercase()
            val isRadarUri = u.startsWith("spotify:playlist:37i9dqzevx") && !u.startsWith("spotify:playlist:37i9dqzevxc")
            val isRadarTitle = "радар новинок" in t || "release radar" in t
            return isRadarUri || isRadarTitle
        }
        val fromMine = runCatching { MyspotiRuntime.api.playlists.mine() }.getOrDefault(emptyList())
            .firstOrNull(::isReleaseRadar)
        if (fromMine != null) return fromMine
        for (query in listOf("Release Radar", "Радар новинок")) {
            val found = runCatching { MyspotiRuntime.api.search.playlists(query, limit = 6).items }
                .getOrDefault(emptyList())
                .firstOrNull { p ->
                    val u = p.uri.lowercase()
                    u.startsWith("spotify:playlist:37i9dqzevx") && !u.startsWith("spotify:playlist:37i9dqzevxc")
                }
            if (found != null) return found
        }
        return null
    }

    override suspend fun searchPlaylists(query: String, limit: Int): List<Playlist> =
        MyspotiRuntime.api.search.playlists(query, limit = limit).items
}

internal class DefaultYtmFeedAdapter : YtmFeedAdapter {
    override suspend fun home(params: String?): YtmParse.YtmHomePage =
        YtmSessionManager.library.home(params)

    override suspend fun homeMore(continuation: String): YtmParse.YtmHomePage =
        YtmSessionManager.library.homeMore(continuation)

    override suspend fun mixedForYou(): YtmParse.YtmShelf =
        YtmSessionManager.library.mixedForYou()

    override suspend fun likedCount(): Int =
        YtmSessionManager.library.likedCount()

    override suspend fun history(limit: Int): List<Track> =
        YtmSessionManager.library.history(limit)

    override suspend fun explore(): YtmParse.YtmExplorePage =
        YtmSessionManager.library.explore()

    override suspend fun samples(continuation: String?): YtmParse.YtmSamplesPage =
        YtmSessionManager.library.samples(continuation)

    override suspend fun searchPlaylists(query: String, limit: Int): List<Playlist> =
        YtmSessionManager.metadata.playlists(query, 0, limit).items
}

internal fun todayRotationSlot(date: LocalDate = LocalDate.now()): Long =
    date.toEpochDay() / 3L

/**
 * Thin singleton application facade delegating dual-source Home, Explore, and Samples
 * orchestration to [HomeFeed] with production Spotify and YouTube Music adapters.
 */
object DualHomeRepository {
    private val feed = HomeFeed(
        spotify = DefaultSpotifyFeedAdapter(),
        ytm = DefaultYtmFeedAdapter(),
        accounts = { AccountRepository.status.value },
        epochDay = { todayRotationSlot() },
        pinnedKeys = { HubFeedPrefs.pinned.value.mapTo(HashSet()) { it.key.trim().lowercase() } },
        pinnedRefs = { HubFeedPrefs.pinned.value },
        ytmSessionEpoch = { YtmSessionManager.sessionEpoch },
        ytmAccountKeyProvider = { YtmSessionManager.accountKey.value },
    )

    val homeState: StateFlow<DualHomeState> get() = feed.homeState
    val exploreState: StateFlow<DualExploreState> get() = feed.exploreState
    val samplesState: StateFlow<DualSamplesState> get() = feed.samplesState

    suspend fun loadHome(force: Boolean = false, ytmChipParams: String? = null) =
        feed.loadHome(force = force, ytmChipParams = ytmChipParams)

    suspend fun refreshSpotifySectionIfMissing(force: Boolean = false): Boolean =
        feed.refreshSpotifySectionIfMissing(force = force)

    fun clearYtmChip() = feed.clearYtmChip()

    suspend fun loadMoreYtmHome(forChip: Boolean = false) =
        feed.loadMoreYtmHome(forChip = forChip)

    suspend fun loadExplore(force: Boolean = false) =
        feed.loadExplore(force = force)

    suspend fun loadSamples(force: Boolean = false) =
        feed.loadSamples(force = force)

    suspend fun loadMoreSamples() =
        feed.loadMoreSamples()

    fun pinnedSections(
        pinnedRefs: List<PinnedShelfRef>,
        state: DualHomeState = homeState.value,
    ): List<DualRecSection> = feed.pinnedSections(pinnedRefs, state)

    fun dailyTodayShelves(
        pinnedRefs: List<PinnedShelfRef>,
        state: DualHomeState = homeState.value,
        maxRows: Int = 10,
    ): List<DualRecSection> = feed.dailyTodayShelves(pinnedRefs, state, maxRows)

    suspend fun selectHubMood(mood: HubHomeMood, force: Boolean = false) =
        feed.selectHubMood(mood, force)

    fun sectionsFor(
        service: ServiceSource,
        state: DualHomeState = homeState.value,
    ): List<DualRecSection> = feed.sectionsFor(service, state)

    fun invalidateYtm() = feed.invalidateYtm()

    fun invalidate() = feed.invalidate()
}
