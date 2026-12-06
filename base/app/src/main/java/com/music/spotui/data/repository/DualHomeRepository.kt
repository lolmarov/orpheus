package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.HomeFeed
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.api.Api
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmSessionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ServiceSource { SPOTIFY, YTM }

data class DualRecCard(
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val coverUri: String,
    val service: ServiceSource,
    val kind: MediaKind = MediaKind.PLAYLIST,
    val artist: String = "",
    val fallbackColorArgb: Long = 0xFF1B2430L,
    val playUrl: String = "",
)

data class DualRecentItem(
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val coverUri: String,
    val service: ServiceSource,
    val kind: MediaKind = MediaKind.ALBUM,
    val artist: String = "",
    val playUrl: String = "",
)

data class DualTrackItem(
    val id: String,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val coverUri: String = "",
    val durationMs: Long = 0L,
    val service: ServiceSource,
    val playUrl: String,
    val explicit: Boolean = false,
)

data class ChartTrack(
    val rank: Int,
    val track: DualTrackItem,
)

data class MoodItem(
    val title: String,
    val colorArgb: Long,
    val query: String,
    val browseId: String? = null,
    val params: String? = null,
)

data class VideoClipItem(
    val videoId: String,
    val title: String,
    val subtitle: String,
    val thumbnailUrl: String,
    val durationText: String = "",
    val service: ServiceSource = ServiceSource.YTM,
)

data class DualRecSection(
    val id: String,
    val title: String,
    val service: ServiceSource,
    val cards: List<DualRecCard> = emptyList(),
    val tracks: List<DualTrackItem> = emptyList(),
    val videos: List<VideoClipItem> = emptyList(),
    val isListenAgain: Boolean = false,
    val isQuickPicks: Boolean = false,
)

data class DualHomeState(
    val loading: Boolean = false,
    val spotifyConnected: Boolean = false,
    val ytmConnected: Boolean = false,
    val spotifyLikedCount: Int? = null,
    val ytmLikedCount: Int? = null,
    val lastHistoryTrack: DualTrackItem? = null,
    val mainRecommendations: List<DualRecCard> = emptyList(),
    val spotifyShelf: List<DualRecCard> = emptyList(),
    val ytmShelf: List<DualRecCard> = emptyList(),
    val spotifySections: List<DualRecSection> = emptyList(),
    val ytmShelves: List<DualRecSection> = emptyList(),
    val ytmListenAgain: List<DualRecCard> = emptyList(),
    val ytmContinuation: String? = null,
    val ytmLoadingMore: Boolean = false,
    val recentlyPlayed: List<DualRecentItem> = emptyList(),
    val ytmChips: List<YtmParse.YtmChip> = emptyList(),
    val ytmQuickPicks: List<DualTrackItem> = emptyList(),
    val ytmVideos: List<VideoClipItem> = emptyList(),
)

data class DualExploreState(
    val loading: Boolean = false,
    val spotifyConnected: Boolean = false,
    val ytmConnected: Boolean = false,
    val newReleases: List<DualRecCard> = emptyList(),
    val moods: List<MoodItem> = DualHomeMerge.defaultMoods(),
    val spotifyCharts: List<ChartTrack> = emptyList(),
    val ytmCharts: List<ChartTrack> = emptyList(),
    val videosAndLives: List<VideoClipItem> = emptyList(),
    val ytmExploreSections: List<DualRecSection> = emptyList(),
    val ytmNavButtons: List<MoodItem> = emptyList(),
)

data class DualSamplesState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val items: List<YtmParse.YtmSampleItem> = emptyList(),
    val continuation: String? = null,
    val isFallback: Boolean = false,
)

/**
 * Pure merge and formatting helpers for [DualHomeRepository], kept free of Android dependencies
 * so they can be verified directly in JVM unit tests.
 */
object DualHomeMerge {
    fun defaultMoods(): List<MoodItem> = listOf(
        MoodItem("Фокус", 0xFF6B8AFFL, "Фокус — лёгкая инструментальная музыка"),
        MoodItem("Ночной драйв", 0xFFE6536DL, "Ночной драйв — тёмный синт и электроника"),
        MoodItem("Тренировка", 0xFF1DB954L, "Тренировка — энергичный ритм"),
        MoodItem("Чилл", 0xFFB485F5L, "Чилл — спокойный вечерний вайб"),
        MoodItem("В дорогу", 0xFFD98C5FL, "В дорогу — мелодичный поток"),
        MoodItem("Энергия", 0xFFE5394FL, "Энергия — бодрые хиты"),
        MoodItem("Инди", 0xFF50B8A8L, "Инди — атмосферный инди-рок и синт"),
        MoodItem("Синтвейв", 0xFFD470B8L, "Синтвейв — ретровейв и неон"),
    )

    fun interleaveCards(first: List<DualRecCard>, second: List<DualRecCard>): List<DualRecCard> {
        val out = ArrayList<DualRecCard>(first.size + second.size)
        val max = maxOf(first.size, second.size)
        for (i in 0 until max) {
            if (i < first.size) out += first[i]
            if (i < second.size) out += second[i]
        }
        return out.distinctBy { "${it.service}:${it.uri.ifBlank { it.title }}" }
    }

    fun buildMainRecommendations(
        spotifyConnected: Boolean,
        ytmConnected: Boolean,
        spotifyCards: List<DualRecCard>,
        ytmCards: List<DualRecCard>,
    ): List<DualRecCard> {
        val out = ArrayList<DualRecCard>(4)
        val usedYtm = HashSet<String>()
        val usedSp = HashSet<String>()

        if (ytmConnected) {
            val supermix = ytmCards.firstOrNull {
                val t = it.title.lowercase()
                "supermix" in t || "супермикс" in t
            } ?: ytmCards.firstOrNull()
            if (supermix != null) {
                usedYtm += supermix.id
                out += supermix.copy(
                    title = supermix.title.ifBlank { "Супермикс" },
                    subtitle = supermix.subtitle.ifBlank { "YouTube Music · поток" },
                    fallbackColorArgb = 0xFF2B1822L,
                )
            } else {
                out += DualRecCard(
                    id = "ytm-supermix-fallback",
                    uri = "ytmusic:playlist:RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY",
                    title = "Супермикс",
                    subtitle = "YouTube Music · поток",
                    coverUri = "",
                    service = ServiceSource.YTM,
                    fallbackColorArgb = 0xFF2B1822L,
                )
            }

            val forYou = ytmCards.firstOrNull {
                it.id !in usedYtm && (
                    it.title.contains("для вас", ignoreCase = true) ||
                        it.title.contains("mix", ignoreCase = true) ||
                        it.title.contains("микс", ignoreCase = true) ||
                        it.title.contains("discover", ignoreCase = true)
                    )
            } ?: ytmCards.firstOrNull { it.id !in usedYtm }
            if (forYou != null) {
                usedYtm += forYou.id
                out += forYou.copy(
                    subtitle = forYou.subtitle.ifBlank { "YouTube Music · микс" },
                    fallbackColorArgb = 0xFF221933L,
                )
            } else {
                out += DualRecCard(
                    id = "ytm-recs-fallback",
                    uri = "ytmusic:playlist:LM",
                    title = "Рекомендации для вас",
                    subtitle = "YouTube Music · микс",
                    coverUri = "",
                    service = ServiceSource.YTM,
                    fallbackColorArgb = 0xFF221933L,
                )
            }
        }

        if (spotifyConnected) {
            val discover = spotifyCards.firstOrNull {
                val t = it.title.lowercase()
                "discover" in t || "открытия" in t
            } ?: spotifyCards.firstOrNull()
            if (discover != null) {
                usedSp += discover.id
                out += discover.copy(
                    subtitle = discover.subtitle.ifBlank { "Spotify · каждый пн" },
                    fallbackColorArgb = 0xFF122620L,
                )
            } else {
                out += DualRecCard(
                    id = "sp-discover-fallback",
                    uri = "spotify:collection:tracks",
                    title = "Открытия недели",
                    subtitle = "Spotify · каждый пн",
                    coverUri = "",
                    service = ServiceSource.SPOTIFY,
                    fallbackColorArgb = 0xFF122620L,
                )
            }

            val release = spotifyCards.firstOrNull {
                it.id !in usedSp && (
                    it.title.contains("release", ignoreCase = true) ||
                        it.title.contains("новинк", ignoreCase = true) ||
                        it.title.contains("radar", ignoreCase = true)
                    )
            } ?: spotifyCards.firstOrNull { it.id !in usedSp }
            if (release != null) {
                usedSp += release.id
                out += release.copy(
                    subtitle = release.subtitle.ifBlank { "Spotify · релизы пятницы" },
                    fallbackColorArgb = 0xFF171F36L,
                )
            } else {
                out += DualRecCard(
                    id = "sp-release-fallback",
                    uri = "spotify:collection:tracks",
                    title = "Новинки недели",
                    subtitle = "Spotify · релизы пятницы",
                    coverUri = "",
                    service = ServiceSource.SPOTIFY,
                    fallbackColorArgb = 0xFF171F36L,
                )
            }
        }

        return out
    }

    fun mergeMoods(ytmMoods: List<YtmParse.YtmMoodTile>): List<MoodItem> {
        val base = defaultMoods()
        if (ytmMoods.isEmpty()) return base
        val seen = base.mapTo(HashSet()) { it.title.lowercase() }
        val extraPalette = longArrayOf(0xFF6B8AFFL, 0xFFE6536DL, 0xFF1DB954L, 0xFFB485F5L, 0xFFD98C5FL, 0xFF50B8A8L)
        val extras = ytmMoods.filter { it.title.lowercase() !in seen }.take(6).mapIndexed { i, m ->
            MoodItem(
                title = m.title,
                colorArgb = m.stripeColorArgb ?: extraPalette[i % extraPalette.size],
                query = m.title,
                browseId = m.browseId,
                params = m.params,
            )
        }
        return base + extras
    }

    internal fun bestCover(images: List<app.myspoti.api.Image>): String =
        images.best(300)?.url ?: images.firstOrNull()?.url.orEmpty()

    internal fun cardToDual(c: MediaCard, colorArgb: Long = 0xFF1B2430L, includeArtists: Boolean = false): DualRecCard? {
        val allowed = if (includeArtists) {
            setOf(MediaKind.PLAYLIST, MediaKind.ALBUM, MediaKind.COLLECTION, MediaKind.ARTIST)
        } else {
            setOf(MediaKind.PLAYLIST, MediaKind.ALBUM, MediaKind.COLLECTION)
        }
        if (c.kind !in allowed) return null
        val id = if (c.kind == MediaKind.COLLECTION) Api.LIKED_SONGS_ID else c.uri.substringAfterLast(':')
        return DualRecCard(
            id = id,
            uri = c.uri,
            title = c.title,
            subtitle = c.subtitle?.takeIf { it.isNotBlank() } ?: "Spotify",
            coverUri = bestCover(c.images),
            service = ServiceSource.SPOTIFY,
            kind = c.kind,
            artist = c.subtitle.orEmpty(),
            fallbackColorArgb = colorArgb,
        )
    }

    internal fun ytmPlaylistToDual(p: Playlist, colorArgb: Long = 0xFF2B1C1BL): DualRecCard {
        val id = p.uri.substringAfterLast(':')
        return DualRecCard(
            id = id,
            uri = p.uri,
            title = p.name,
            subtitle = p.owner?.takeIf { it.isNotBlank() } ?: "YouTube Music",
            coverUri = bestCover(p.images),
            service = ServiceSource.YTM,
            kind = MediaKind.PLAYLIST,
            artist = p.owner.orEmpty(),
            fallbackColorArgb = colorArgb,
        )
    }

    internal fun ytmAlbumToDual(a: Album, colorArgb: Long = 0xFF2A1820L): DualRecCard {
        val id = a.uri.substringAfterLast(':')
        val artist = a.artists.joinToString(", ") { it.name }
        return DualRecCard(
            id = id,
            uri = a.uri,
            title = a.name,
            subtitle = listOfNotNull(artist.takeIf { it.isNotBlank() }, a.type.replaceFirstChar { it.uppercase() }).joinToString(" · "),
            coverUri = bestCover(a.images),
            service = ServiceSource.YTM,
            kind = MediaKind.ALBUM,
            artist = artist,
            fallbackColorArgb = colorArgb,
        )
    }

    internal fun ytmArtistToDual(ar: Artist, colorArgb: Long = 0xFF231D2CL): DualRecCard {
        val id = ar.uri.substringAfterLast(':')
        return DualRecCard(
            id = id,
            uri = ar.uri,
            title = ar.name,
            subtitle = "Исполнитель",
            coverUri = bestCover(ar.images),
            service = ServiceSource.YTM,
            kind = MediaKind.ARTIST,
            artist = ar.name,
            fallbackColorArgb = colorArgb,
        )
    }

    internal fun ytmTrackToDual(t: Track): DualTrackItem {
        val id = t.uri.substringAfterLast(':')
        val artist = t.artists.joinToString(", ") { it.name }
        return DualTrackItem(
            id = id,
            uri = t.uri,
            title = t.name,
            artist = artist,
            album = t.album?.name.orEmpty(),
            coverUri = bestCover(t.album?.images.orEmpty()),
            durationMs = t.durationMs,
            service = ServiceSource.YTM,
            playUrl = t.uri,
            explicit = t.explicit,
        )
    }

    internal fun ytmTrackToRecCard(t: Track, colorArgb: Long = 0xFF20222EL): DualRecCard {
        val dual = ytmTrackToDual(t)
        return DualRecCard(
            id = dual.id,
            uri = dual.uri,
            title = dual.title,
            subtitle = dual.artist.ifBlank { "Трек · YouTube Music" },
            coverUri = dual.coverUri,
            service = ServiceSource.YTM,
            kind = MediaKind.TRACK,
            artist = dual.artist,
            fallbackColorArgb = colorArgb,
            playUrl = dual.playUrl,
        )
    }

    private val spPalette = longArrayOf(0xFF1B2430L, 0xFF241E2EL, 0xFF172621L, 0xFF122620L, 0xFF171F36L)
    private val ytPalette = longArrayOf(0xFF2B1C1BL, 0xFF1F2033L, 0xFF291B2BL, 0xFF2B1822L, 0xFF221933L)

    fun buildSpotifySections(shelves: List<Shelf>): List<DualRecSection> =
        shelves.mapIndexedNotNull { sIdx, shelf ->
            val cards = shelf.items
                .mapIndexedNotNull { i, item ->
                    cardToDual(item, spPalette[(sIdx + i) % spPalette.size], includeArtists = true)
                }
                .distinctBy { it.uri.ifBlank { it.id } }
            if (cards.isEmpty()) return@mapIndexedNotNull null
            val title = shelf.title?.takeIf { it.isNotBlank() } ?: "Рекомендации Spotify"
            val id = shelf.uri?.takeIf { it.isNotBlank() } ?: "sp-sec-$sIdx-$title"
            DualRecSection(
                id = id,
                title = title,
                service = ServiceSource.SPOTIFY,
                cards = cards,
            )
        }

    fun buildYtmSections(shelves: List<YtmParse.YtmShelf>): List<DualRecSection> =
        shelves.mapIndexedNotNull { sIdx, shelf ->
            val cards = if (shelf.items.isNotEmpty()) {
                shelf.items.mapIndexedNotNull { i, item ->
                    val color = ytPalette[(sIdx + i) % ytPalette.size]
                    when (item) {
                        is YtmParse.Item.PlaylistItem -> ytmPlaylistToDual(item.playlist, color)
                        is YtmParse.Item.AlbumItem -> ytmAlbumToDual(item.album, color)
                        is YtmParse.Item.ArtistItem -> ytmArtistToDual(item.artist, color)
                        is YtmParse.Item.Song -> if (shelf.isListenAgain) ytmTrackToRecCard(item.track, color) else null
                    }
                }
            } else {
                shelf.playlists.mapIndexed { i, p -> ytmPlaylistToDual(p, ytPalette[(sIdx + i) % ytPalette.size]) } +
                    shelf.albums.mapIndexed { i, a -> ytmAlbumToDual(a, ytPalette[(sIdx + i + 1) % ytPalette.size]) } +
                    shelf.artists.mapIndexed { i, ar -> ytmArtistToDual(ar, ytPalette[(sIdx + i + 2) % ytPalette.size]) }
            }.distinctBy { it.uri.ifBlank { it.id } }

            val tracks = shelf.tracks.map(::ytmTrackToDual)
            val videos = shelf.videos.map { v ->
                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
            }
            if (cards.isEmpty() && tracks.isEmpty() && videos.isEmpty()) return@mapIndexedNotNull null
            val title = shelf.title.takeIf { it.isNotBlank() } ?: "Подборки YouTube Music"
            DualRecSection(
                id = "ytm-sec-$sIdx-$title",
                title = title,
                service = ServiceSource.YTM,
                cards = cards,
                tracks = tracks,
                videos = videos,
                isListenAgain = shelf.isListenAgain,
                isQuickPicks = shelf.isQuickPicks,
            )
        }

    fun buildListenAgainCards(shelves: List<YtmParse.YtmShelf>): List<DualRecCard> {
        val listenShelf = shelves.firstOrNull { it.isListenAgain } ?: return emptyList()
        return buildYtmSections(listOf(listenShelf)).firstOrNull()?.cards.orEmpty()
    }

    fun mergeYtmShelves(
        existing: List<DualRecSection>,
        incoming: List<DualRecSection>,
    ): List<DualRecSection> {
        if (incoming.isEmpty()) return existing
        val seenKeys = existing.mapTo(HashSet()) { sectionKey(it) }
        val out = ArrayList<DualRecSection>(existing.size + incoming.size)
        out += existing
        incoming.forEachIndexed { idx, s ->
            val key = sectionKey(s)
            if (seenKeys.add(key)) {
                out += s.copy(id = "ytm-sec-${out.size + idx}-${s.title}")
            }
        }
        return out
    }

    private fun sectionKey(s: DualRecSection): String {
        val firstItem = s.cards.firstOrNull()?.uri
            ?: s.tracks.firstOrNull()?.uri
            ?: s.videos.firstOrNull()?.videoId
            ?: ""
        return "${s.title.trim().lowercase()}:$firstItem"
    }
}

/**
 * Unified dual-source home and explore repository combining Spotify (`MyspotiRuntime.api`) and
 * YouTube Music (`YtmSessionManager.library`) in parallel while respecting connected accounts.
 */
object DualHomeRepository {
    private val _homeState = MutableStateFlow(DualHomeState())
    val homeState: StateFlow<DualHomeState> = _homeState

    private val _exploreState = MutableStateFlow(DualExploreState())
    val exploreState: StateFlow<DualExploreState> = _exploreState

    private val _samplesState = MutableStateFlow(DualSamplesState())
    val samplesState: StateFlow<DualSamplesState> = _samplesState

    private val ytmContinuationMutex = Mutex()
    private val samplesMutex = Mutex()

    @Volatile private var homeLoadedAt = 0L
    @Volatile private var exploreLoadedAt = 0L
    @Volatile private var samplesLoadedAt = 0L
    private const val FRESH_MS = 5 * 60_000L

    private fun bestCover(images: List<app.myspoti.api.Image>): String = DualHomeMerge.bestCover(images)

    private fun cardToDual(c: MediaCard, colorArgb: Long = 0xFF1B2430L): DualRecCard? =
        DualHomeMerge.cardToDual(c, colorArgb)

    private fun ytmPlaylistToDual(p: Playlist, colorArgb: Long = 0xFF2B1C1BL): DualRecCard =
        DualHomeMerge.ytmPlaylistToDual(p, colorArgb)

    private fun ytmAlbumToDual(a: Album, colorArgb: Long = 0xFF2A1820L): DualRecCard =
        DualHomeMerge.ytmAlbumToDual(a, colorArgb)

    private fun spotifyTrackToDual(t: Track): DualTrackItem {
        val id = t.uri.substringAfterLast(':')
        val artist = t.artists.joinToString(", ") { it.name }
        return DualTrackItem(
            id = id,
            uri = t.uri,
            title = t.name,
            artist = artist,
            album = t.album?.name.orEmpty(),
            coverUri = bestCover(t.album?.images.orEmpty()),
            durationMs = t.durationMs,
            service = ServiceSource.SPOTIFY,
            playUrl = SongPlayer.buildSpotifyPlayQuery(id, t.name, artist),
            explicit = t.explicit,
        )
    }

    private fun ytmTrackToDual(t: Track): DualTrackItem = DualHomeMerge.ytmTrackToDual(t)

    suspend fun loadHome(force: Boolean = false, ytmChipParams: String? = null) {
        val status = AccountRepository.status.value
        val spConnected = status.spotifyConnected
        val ytConnected = status.ytmConnected
        val current = _homeState.value
        val stale = System.currentTimeMillis() - homeLoadedAt > FRESH_MS
        if (!force && ytmChipParams == null && !stale && current.mainRecommendations.isNotEmpty() &&
            current.spotifyConnected == spConnected && current.ytmConnected == ytConnected
        ) {
            return
        }

        _homeState.value = current.copy(
            loading = true,
            spotifyConnected = spConnected,
            ytmConnected = ytConnected,
        )

        withContext(Dispatchers.IO) {
            coroutineScope {
                val spFeedDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { runCatching { MyspotiRuntime.api.home.feed("", 20) }.getOrNull() }
                } else null

                val spLikedCountDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { runCatching { MyspotiRuntime.api.library.likedTracks(0, 1).total }.getOrNull() }
                } else null

                val spRecentsDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { runCatching { MyspotiRuntime.api.recents.recentEntries(0, 20).items }.getOrDefault(emptyList()) }
                } else null

                val ytmHomeDef = if (ytConnected) {
                    async { runCatching { YtmSessionManager.library.home(ytmChipParams) }.getOrNull() }
                } else null

                val ytmLikedCountDef = if (ytConnected) {
                    async { runCatching { YtmSessionManager.library.likedCount() }.getOrNull() }
                } else null

                val ytmPlaylistsDef = if (ytConnected) {
                    async { runCatching { YtmSessionManager.library.playlists() }.getOrDefault(emptyList()) }
                } else null

                val ytmHistoryDef = if (ytConnected) {
                    async { runCatching { YtmSessionManager.library.history(20) }.getOrDefault(emptyList()) }
                } else null

                val spFeed: HomeFeed? = spFeedDef?.await()
                val spLikedCount = spLikedCountDef?.await()
                val spRecents: List<RecentEntry> = spRecentsDef?.await().orEmpty()
                val ytmHome = ytmHomeDef?.await()
                val ytmLikedCount = ytmLikedCountDef?.await()
                val ytmPlaylists = ytmPlaylistsDef?.await().orEmpty()
                val ytmHistory = ytmHistoryDef?.await().orEmpty()

                val spPalette = longArrayOf(0xFF1B2430L, 0xFF241E2EL, 0xFF172621L, 0xFF122620L, 0xFF171F36L)
                val spSections = DualHomeMerge.buildSpotifySections(spFeed?.shelves.orEmpty())
                val spCards = spFeed?.shelves.orEmpty()
                    .flatMap { it.items }
                    .distinctBy { it.uri }
                    .mapIndexedNotNull { idx, c -> cardToDual(c, spPalette[idx % spPalette.size]) }

                val ytPalette = longArrayOf(0xFF2B1C1BL, 0xFF1F2033L, 0xFF291B2BL, 0xFF2B1822L, 0xFF221933L)
                val ytmRawShelves = ytmHome?.shelves.orEmpty()
                val ytmSections = DualHomeMerge.buildYtmSections(ytmRawShelves)
                val ytmListenAgain = DualHomeMerge.buildListenAgainCards(ytmRawShelves)
                val ytHomeCards = ytmRawShelves.flatMapIndexed { sIdx, s ->
                    s.playlists.mapIndexed { i, p -> ytmPlaylistToDual(p, ytPalette[(sIdx + i) % ytPalette.size]) } +
                        s.albums.mapIndexed { i, a -> ytmAlbumToDual(a, ytPalette[(sIdx + i + 1) % ytPalette.size]) }
                }
                val ytFallbackCards = ytmPlaylists
                    .filterNot { it.uri.endsWith(":LM") }
                    .mapIndexed { i, p -> ytmPlaylistToDual(p, ytPalette[i % ytPalette.size]) }
                val ytCards = (ytHomeCards + ytFallbackCards).distinctBy { it.uri }

                val mainRecs = DualHomeMerge.buildMainRecommendations(spConnected, ytConnected, spCards, ytCards)
                val mainUris = mainRecs.mapTo(HashSet()) { it.uri }
                val spotifyShelf = spCards.filter { it.uri !in mainUris }.ifEmpty { spCards }
                val ytmShelf = ytCards.filter { it.uri !in mainUris }.ifEmpty { ytCards }

                val spRecentCards = spRecents.mapNotNull { entry ->
                    val item = entry.item
                    val id = item.uri.substringAfterLast(':')
                    if (item.uri.contains(":collection")) return@mapNotNull null
                    DualRecentItem(
                        id = id,
                        uri = item.uri,
                        title = item.title,
                        subtitle = item.subtitle.orEmpty(),
                        coverUri = bestCover(item.images),
                        service = ServiceSource.SPOTIFY,
                        kind = item.kind,
                        artist = item.subtitle.orEmpty(),
                        playUrl = if (item.kind == MediaKind.TRACK) {
                            SongPlayer.buildSpotifyPlayQuery(id, item.title, item.subtitle.orEmpty())
                        } else "",
                    )
                }.distinctBy { it.uri }

                val ytRecentCards = ytmHistory.map { t ->
                    val dual = ytmTrackToDual(t)
                    DualRecentItem(
                        id = dual.id,
                        uri = dual.uri,
                        title = dual.title,
                        subtitle = dual.artist,
                        coverUri = dual.coverUri,
                        service = ServiceSource.YTM,
                        kind = MediaKind.TRACK,
                        artist = dual.artist,
                        playUrl = dual.playUrl,
                    )
                }

                val mergedRecents = ArrayList<DualRecentItem>()
                val maxRecents = maxOf(spRecentCards.size, ytRecentCards.size)
                for (i in 0 until maxRecents) {
                    if (i < spRecentCards.size) mergedRecents += spRecentCards[i]
                    if (i < ytRecentCards.size) mergedRecents += ytRecentCards[i]
                }

                val lastTrack = spRecents.firstOrNull { it.item.kind == MediaKind.TRACK }?.let { entry ->
                    val item = entry.item
                    val id = item.uri.substringAfterLast(':')
                    val artist = item.subtitle.orEmpty()
                    DualTrackItem(
                        id = id,
                        uri = item.uri,
                        title = item.title,
                        artist = artist,
                        coverUri = bestCover(item.images),
                        durationMs = item.durationMs,
                        service = ServiceSource.SPOTIFY,
                        playUrl = SongPlayer.buildSpotifyPlayQuery(id, item.title, artist),
                    )
                } ?: ytmHistory.firstOrNull()?.let(::ytmTrackToDual)

                val quickPicks = ytmHome?.quickPicks.orEmpty().map(::ytmTrackToDual)
                val ytmVideos = ytmHome?.videos.orEmpty().map { v ->
                    VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                }

                homeLoadedAt = System.currentTimeMillis()
                _homeState.value = DualHomeState(
                    loading = false,
                    spotifyConnected = spConnected,
                    ytmConnected = ytConnected,
                    spotifyLikedCount = spLikedCount ?: current.spotifyLikedCount,
                    ytmLikedCount = ytmLikedCount ?: current.ytmLikedCount,
                    lastHistoryTrack = lastTrack,
                    mainRecommendations = mainRecs,
                    spotifyShelf = spotifyShelf,
                    ytmShelf = ytmShelf,
                    spotifySections = spSections,
                    ytmShelves = ytmSections,
                    ytmListenAgain = ytmListenAgain,
                    ytmContinuation = ytmHome?.continuation,
                    ytmLoadingMore = false,
                    recentlyPlayed = mergedRecents.distinctBy { it.uri }.take(24),
                    ytmChips = ytmHome?.chips.orEmpty(),
                    ytmQuickPicks = quickPicks,
                    ytmVideos = ytmVideos,
                )
            }
        }
    }

    suspend fun loadMoreYtmHome() {
        ytmContinuationMutex.withLock {
            val current = _homeState.value
            val token = current.ytmContinuation
            if (!current.ytmConnected || current.ytmLoadingMore || token.isNullOrBlank()) return
            _homeState.value = current.copy(ytmLoadingMore = true)

            val more = withContext(Dispatchers.IO) {
                runCatching { YtmSessionManager.library.homeMore(token) }.getOrNull()
            }
            val latest = _homeState.value
            if (more == null) {
                _homeState.value = latest.copy(ytmLoadingMore = false)
                return
            }
            val newSections = DualHomeMerge.buildYtmSections(more.shelves)
            val mergedSections = DualHomeMerge.mergeYtmShelves(latest.ytmShelves, newSections)
            val moreCards = newSections.flatMap { it.cards }
            val mergedShelf = (latest.ytmShelf + moreCards).distinctBy { it.uri.ifBlank { it.id } }
            val moreVideos = more.videos.map { v ->
                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
            }
            val mergedVideos = (latest.ytmVideos + moreVideos).distinctBy { it.videoId }
            _homeState.value = latest.copy(
                ytmShelves = mergedSections,
                ytmShelf = mergedShelf,
                ytmVideos = mergedVideos,
                ytmContinuation = more.continuation,
                ytmLoadingMore = false,
            )
        }
    }

    suspend fun loadExplore(force: Boolean = false) {
        val status = AccountRepository.status.value
        val spConnected = status.spotifyConnected
        val ytConnected = status.ytmConnected
        val current = _exploreState.value
        val stale = System.currentTimeMillis() - exploreLoadedAt > FRESH_MS
        if (!force && !stale && current.newReleases.isNotEmpty() &&
            current.spotifyConnected == spConnected && current.ytmConnected == ytConnected
        ) {
            return
        }

        _exploreState.value = current.copy(
            loading = true,
            spotifyConnected = spConnected,
            ytmConnected = ytConnected,
        )

        withContext(Dispatchers.IO) {
            coroutineScope {
                val spWhatsNewDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { runCatching { MyspotiRuntime.api.home.whatsNew(0, 20).items }.getOrDefault(emptyList()) }
                } else null

                val spNewRelDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { runCatching { Graph.api.newReleases() }.getOrDefault(emptyList()) }
                } else null

                val spChartsDef = if (spConnected && MyspotiRuntime.api.ready.value) {
                    async { loadSpotifyCharts() }
                } else null

                val ytmExploreDef = if (ytConnected) {
                    async { runCatching { YtmSessionManager.library.explore() }.getOrNull() }
                } else null

                val spWhatsNew = spWhatsNewDef?.await().orEmpty()
                val spNewRel = spNewRelDef?.await().orEmpty()
                val spCharts = spChartsDef?.await().orEmpty()
                val ytmExplore = ytmExploreDef?.await()

                val spReleaseCards = (
                    spWhatsNew.map { a ->
                        DualRecCard(
                            id = a.uri.substringAfterLast(':'),
                            uri = a.uri,
                            title = a.name,
                            subtitle = listOfNotNull(
                                a.artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() },
                                a.type.lowercase().replaceFirstChar { it.uppercase() },
                            ).joinToString(" · "),
                            coverUri = bestCover(a.images),
                            service = ServiceSource.SPOTIFY,
                            kind = MediaKind.ALBUM,
                            artist = a.artists.joinToString(", ") { it.name },
                            fallbackColorArgb = 0xFF1E1A30L,
                        )
                    } + spNewRel.map { a ->
                        DualRecCard(
                            id = a.spotifyId,
                            uri = "spotify:album:${a.spotifyId}",
                            title = a.name,
                            subtitle = listOfNotNull(a.artists.takeIf { it.isNotBlank() }, "Альбом").joinToString(" · "),
                            coverUri = a.coverUri,
                            service = ServiceSource.SPOTIFY,
                            kind = MediaKind.ALBUM,
                            artist = a.artists,
                            fallbackColorArgb = 0xFF152522L,
                        )
                    }
                    ).distinctBy { it.uri }

                val ytReleaseCards = ytmExplore?.newReleases.orEmpty().mapIndexed { i, a ->
                    ytmAlbumToDual(a, if (i % 2 == 0) 0xFF2A1820L else 0xFF1E1B2EL)
                }

                val newReleases = DualHomeMerge.interleaveCards(spReleaseCards, ytReleaseCards)
                val ytmCharts = ytmExplore?.charts.orEmpty().take(20).mapIndexed { i, t ->
                    ChartTrack(i + 1, ytmTrackToDual(t))
                }
                val videos = ytmExplore?.videos.orEmpty().map { v ->
                    VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                }

                val ytmExploreSections = DualHomeMerge.buildYtmSections(ytmExplore?.sections.orEmpty())
                val ytmNavButtons = ytmExplore?.navButtons.orEmpty().map { m ->
                    MoodItem(
                        title = m.title,
                        colorArgb = m.stripeColorArgb ?: 0xFF242B3EL,
                        query = m.title,
                        browseId = m.browseId,
                        params = m.params,
                    )
                }

                exploreLoadedAt = System.currentTimeMillis()
                _exploreState.value = DualExploreState(
                    loading = false,
                    spotifyConnected = spConnected,
                    ytmConnected = ytConnected,
                    newReleases = newReleases,
                    moods = DualHomeMerge.mergeMoods(ytmExplore?.moods.orEmpty()),
                    spotifyCharts = spCharts,
                    ytmCharts = ytmCharts,
                    videosAndLives = videos,
                    ytmExploreSections = ytmExploreSections,
                    ytmNavButtons = ytmNavButtons,
                )
            }
        }
    }

    suspend fun loadSamples(force: Boolean = false) {
        if (!AccountRepository.status.value.ytmConnected) return
        samplesMutex.withLock {
            val current = _samplesState.value
            val stale = System.currentTimeMillis() - samplesLoadedAt > FRESH_MS
            if (!force && !stale && current.items.isNotEmpty()) return
            _samplesState.value = current.copy(loading = true)
            val page = withContext(Dispatchers.IO) {
                runCatching { YtmSessionManager.library.samples() }.getOrNull()
            }
            if (page != null) {
                samplesLoadedAt = System.currentTimeMillis()
                _samplesState.value = DualSamplesState(
                    loading = false,
                    loadingMore = false,
                    items = page.items,
                    continuation = page.continuation,
                    isFallback = page.isFallback,
                )
            } else {
                _samplesState.value = _samplesState.value.copy(loading = false)
            }
        }
    }

    suspend fun loadMoreSamples() {
        if (!AccountRepository.status.value.ytmConnected) return
        samplesMutex.withLock {
            val current = _samplesState.value
            val token = current.continuation
            if (current.loadingMore || token.isNullOrBlank()) return
            _samplesState.value = current.copy(loadingMore = true)
            val page = withContext(Dispatchers.IO) {
                runCatching { YtmSessionManager.library.samples(token) }.getOrNull()
            }
            val latest = _samplesState.value
            if (page != null) {
                _samplesState.value = latest.copy(
                    loadingMore = false,
                    items = (latest.items + page.items).distinctBy { it.videoId },
                    continuation = page.continuation,
                )
            } else {
                _samplesState.value = latest.copy(loadingMore = false)
            }
        }
    }

    private suspend fun loadSpotifyCharts(): List<ChartTrack> {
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
            val tracks = runCatching { MyspotiRuntime.api.playlists.tracks(playlistUri, 0, 15).items }.getOrDefault(emptyList())
            if (tracks.isNotEmpty()) {
                return tracks.mapIndexed { idx, t -> ChartTrack(idx + 1, spotifyTrackToDual(t)) }
            }
        }

        val topFallback = runCatching {
            MyspotiRuntime.api.users.top(app.myspoti.api.TimeRange.SHORT_TERM, 15).tracks
        }.getOrDefault(emptyList())
        return topFallback.mapIndexed { idx, t -> ChartTrack(idx + 1, spotifyTrackToDual(t)) }
    }

    fun invalidate() {
        homeLoadedAt = 0L
        exploreLoadedAt = 0L
        samplesLoadedAt = 0L
    }
}
