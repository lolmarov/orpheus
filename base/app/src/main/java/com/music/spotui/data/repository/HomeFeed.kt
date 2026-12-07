package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.HomeFeed as SpotifyHomeFeed
import app.myspoti.api.Image
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.RecentEntry
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.api.best
import app.myspoti.api.bestCoverUrl
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.preferences.PinnedShelfRef
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

internal class LatestGenerationGate {
    private val seq = AtomicLong(0L)

    fun next(): Long = seq.incrementAndGet()

    fun isLatest(token: Long): Boolean = seq.get() == token
}

enum class ServiceSource { SPOTIFY, YTM }

enum class ShelfLayoutKind { CARDS, TRACKS_4ROW, VIDEOS_16_9, MIXED }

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
    val layoutKind: ShelfLayoutKind = ShelfLayoutKind.CARDS,
    val stableKey: String = DualHomeMerge.sectionStableKey(service, id, title),
    val isDeep: Boolean = false,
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
    val dailyTodayShelves: List<DualRecSection> = emptyList(),
    val ytmActiveChipParams: String? = null,
    val ytmChipLoading: Boolean = false,
    val ytmChipShelves: List<DualRecSection> = emptyList(),
    val ytmChipQuickPicks: List<DualTrackItem> = emptyList(),
    val ytmChipListenAgain: List<DualRecCard> = emptyList(),
    val ytmChipVideos: List<VideoClipItem> = emptyList(),
    val ytmChipContinuation: String? = null,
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
 * Port for Spotify home, "Made for You", recents, new releases, charts, and liked count.
 */
interface SpotifyFeedAdapter {
    val isReady: Boolean
    suspend fun awaitReady(timeoutMs: Long = 8_000L): Boolean = isReady
    suspend fun homeFeed(facet: String = "", itemsPerShelf: Int = 20): SpotifyHomeFeed?
    suspend fun madeForYouShelves(): List<Shelf>
    suspend fun likedCount(): Int?
    suspend fun recentEntries(limit: Int = 20): List<RecentEntry>
    suspend fun whatsNewAlbums(limit: Int = 20): List<Album>
    suspend fun newReleases(): List<AlbumsModel>
    suspend fun chartTracks(limit: Int = 15): List<Track>
}

/**
 * Port for YouTube Music home (`FEmusic_home`), continuations, `FEmusic_mixed_for_you`,
 * explore/moods, history, samples, and liked count.
 */
interface YtmFeedAdapter {
    suspend fun home(params: String? = null): YtmParse.YtmHomePage
    suspend fun homeMore(continuation: String): YtmParse.YtmHomePage
    suspend fun mixedForYou(): YtmParse.YtmShelf
    suspend fun likedCount(): Int
    suspend fun history(limit: Int = 20): List<Track>
    suspend fun explore(): YtmParse.YtmExplorePage
    suspend fun samples(continuation: String? = null): YtmParse.YtmSamplesPage
}

/**
 * Pure merge, ranking, rotation, and model-conversion rules shared with JVM tests.
 */
object DualHomeMerge {
    private val featSearchPattern = Regex("""\s*[\(\[]\s*(feat|ft)\..*?[\)\]]""", RegexOption.IGNORE_CASE)

    fun buildSpotifyPlayQuery(spotifyTrackId: String, title: String, artist: String): String {
        val searchText = listOf(title.replace(featSearchPattern, "").trim(), artist)
            .filter { it.isNotBlank() }
            .joinToString(" ")
        return if (spotifyTrackId.isBlank()) searchText else "spotify:track:$spotifyTrackId|$searchText"
    }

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

    internal const val TOP_HOME_SHELF_LIMIT = 7
    internal const val MIN_TODAY_ITEMS = 3

    private val whitespaceRegex = Regex("""\s+""")
    private val trailingPunctRegex = Regex("""[.,!?:;—–-]+$""")

    fun sectionStableKey(service: ServiceSource, idOrUri: String, title: String): String {
        val raw = idOrUri.trim().lowercase()
        if (service == ServiceSource.SPOTIFY && (raw.startsWith("spotify:section:") || raw.startsWith("spotify:genre:"))) {
            return raw
        }
        return "${service.name.lowercase()}:${title.trim().lowercase()}"
    }

    /**
     * Normalizes shelf titles for cross-source deduplication and pin matching,
     * collapsing dynamic personalized prefixes like «Только для тебя…», «Made for you…»,
     * «Сделано для тебя…», and «Soundtrack your…».
     */
    fun normalizeShelfTitle(title: String): String {
        val cleaned = title
            .trim()
            .lowercase()
            .replace('ё', 'е')
            .replace(whitespaceRegex, " ")
            .replace(trailingPunctRegex, "")
            .trim()
        if (cleaned.isBlank()) return ""
        return when {
            cleaned.startsWith("только для тебя") -> "только для тебя"
            cleaned.startsWith("сделано для тебя") -> "сделано для тебя"
            cleaned.startsWith("made for you") -> "made for you"
            cleaned.startsWith("soundtrack your") -> "soundtrack your"
            else -> cleaned
        }
    }

    internal fun isPodcastShelfTitle(title: String?): Boolean {
        val t = title.orEmpty().trim().lowercase()
        return "подкаст" in t || "podcast" in t || "любимых шоу" in t || "аудиокниг" in t || "audiobook" in t
    }

    internal fun isPersonalHistoryOrUserShelf(title: String?, uri: String?): Boolean {
        val t = title.orEmpty().trim().lowercase()
        val u = uri.orEmpty().trim().lowercase()
        if (u == "spotify:recents" || "0jq5danm3wgh0gz1mxnu4d" in u) return true
        return t.isBlank() ||
            t == "недавние" ||
            t == "недавно слушали" ||
            t == "recently played" ||
            t == "твои плейлисты" ||
            t == "your playlists" ||
            t == "из вашей библиотеки" ||
            t == "from your library" ||
            t == "для вас" ||
            "добрый" in t && "вечер" in t
    }

    internal fun isOfficialMixCard(c: DualRecCard): Boolean {
        val t = c.title.trim().lowercase()
        val u = c.uri.lowercase()
        if (c.service == ServiceSource.SPOTIFY && u.startsWith("spotify:playlist:37i9dq")) return true
        if (c.service == ServiceSource.YTM && "rdtmak5uy_" in u) return true
        return "супермикс" in t ||
            "supermix" in t ||
            "рекомендации для вас" in t ||
            "discover weekly" in t ||
            "открытия недели" in t ||
            "радар новинок" in t ||
            "release radar" in t ||
            "новинки недели" in t ||
            "микс дня" in t ||
            "daily mix" in t ||
            "на повторе" in t ||
            "on repeat" in t ||
            "daylist" in t ||
            "мой микс" in t ||
            "my mix" in t ||
            "архивный микс" in t ||
            "archive mix" in t ||
            "микс открытий" in t ||
            "discover mix" in t
    }

    private fun isReplayMix(c: DualRecCard): Boolean {
        val t = c.title.lowercase()
        return "риплей" in t || "replay" in t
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
            // Slot 1 (YTM): Strictly «Мой супермикс» (NEVER replace with «Риплей Микс»)
            val supermix = ytmCards.firstOrNull {
                val t = it.title.lowercase()
                ("supermix" in t || "супермикс" in t) && !isReplayMix(it)
            } ?: ytmCards.firstOrNull {
                "rdtmak5uy_kset8disde7lsd4tnjevvrkrtmg7a56sy" in it.uri.lowercase()
            } ?: ytmCards.firstOrNull { isOfficialMixCard(it) && !isReplayMix(it) }
            if (supermix != null) {
                usedYtm += supermix.id
                out += supermix.copy(
                    title = supermix.title.ifBlank { "Мой супермикс" },
                    subtitle = "YT Music · поток",
                    fallbackColorArgb = 0xFF2B1822L,
                )
            } else {
                out += DualRecCard(
                    id = "ytm-supermix-fallback",
                    uri = "ytmusic:playlist:RDTMAK5uy_kset8DisdE7LSD4TNjEVvrKRTmG7a56sY",
                    title = "Мой супермикс",
                    subtitle = "YT Music · поток",
                    coverUri = "",
                    service = ServiceSource.YTM,
                    fallbackColorArgb = 0xFF2B1822L,
                )
            }

            // Slot 2 (YTM): Strictly «Рекомендации для вас» (never «Риплей Микс»)
            val forYou = ytmCards.firstOrNull {
                it.id !in usedYtm && !isReplayMix(it) && (
                    it.title.contains("рекомендации для вас", ignoreCase = true) ||
                        it.title.contains("discover mix", ignoreCase = true) ||
                        it.title.contains("микс открытий", ignoreCase = true) ||
                        it.title.contains("для вас", ignoreCase = true)
                    )
            } ?: ytmCards.firstOrNull {
                it.id !in usedYtm && isOfficialMixCard(it) && !isReplayMix(it)
            }
            if (forYou != null) {
                usedYtm += forYou.id
                out += forYou.copy(
                    subtitle = "YT Music · микс",
                    fallbackColorArgb = 0xFF221933L,
                )
            } else {
                out += DualRecCard(
                    id = "ytm-recs-fallback",
                    uri = "ytmusic:playlist:RDTMAK5uy_nGQKSMIkpr4o9VI_2i56pkGliD6FQRo50",
                    title = "Рекомендации для вас",
                    subtitle = "YT Music · микс",
                    coverUri = "",
                    service = ServiceSource.YTM,
                    fallbackColorArgb = 0xFF221933L,
                )
            }
        }

        if (spotifyConnected) {
            val officialSp = spotifyCards.filter(::isOfficialMixCard)
            // Slot 3 (Spotify): Strictly «Открытия недели» (NEVER user library playlists like EveryDayMix!)
            val discover = officialSp.firstOrNull {
                val t = it.title.lowercase()
                "discover weekly" in t || "открытия недели" in t || ":37i9dqzevxc" in it.uri.lowercase()
            } ?: officialSp.firstOrNull()
            if (discover != null) {
                usedSp += discover.id
                out += discover.copy(
                    subtitle = "Spotify · каждый пн",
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

            // Slot 4 (Spotify): Strictly «Радар новинок» / «Новинки недели»
            val release = officialSp.firstOrNull {
                it.id !in usedSp && (
                    it.title.contains("радар новинок", ignoreCase = true) ||
                        it.title.contains("release radar", ignoreCase = true) ||
                        it.title.contains("новинки недели", ignoreCase = true)
                    )
            } ?: officialSp.firstOrNull { it.id !in usedSp }
            if (release != null) {
                usedSp += release.id
                out += release.copy(
                    subtitle = "Spotify · пятница",
                    fallbackColorArgb = 0xFF171F36L,
                )
            } else {
                out += DualRecCard(
                    id = "sp-release-fallback",
                    uri = "spotify:collection:tracks",
                    title = "Радар новинок",
                    subtitle = "Spotify · пятница",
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

    internal fun bestCover(images: List<Image>): String =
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
        val cover = t.bestCoverUrl().ifBlank {
            if (id.length == 11) "https://i.ytimg.com/vi/$id/hqdefault.jpg" else ""
        }
        return DualTrackItem(
            id = id,
            uri = t.uri,
            title = t.name,
            artist = artist,
            album = t.album?.name.orEmpty(),
            coverUri = cover,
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
    internal val ytPalette = longArrayOf(0xFF2B1C1BL, 0xFF1F2033L, 0xFF291B2BL, 0xFF2B1822L, 0xFF221933L)

    private fun isCoreStandaloneSpotifyTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return t.startsWith("только для тебя") ||
            t.startsWith("сделано для тебя") ||
            t.startsWith("made for you") ||
            t.startsWith("итоги") ||
            t.contains("wrapped") ||
            t.startsWith("мои миксы") ||
            t == "новые релизы" ||
            t == "new releases" ||
            t == "новая музыка"
    }

    fun buildSpotifySections(
        shelves: List<Shelf>,
        excludePersonalHistory: Boolean = false,
    ): List<DualRecSection> {
        val groupedByTitle = LinkedHashMap<String, DualRecSection>()
        shelves.forEachIndexed { sIdx, shelf ->
            val rawTitle = shelf.title.orEmpty().trim()
            if (isPodcastShelfTitle(rawTitle)) return@forEachIndexed
            if (excludePersonalHistory && isPersonalHistoryOrUserShelf(rawTitle, shelf.uri)) return@forEachIndexed
            val cards = shelf.items
                .filter { it.kind != MediaKind.SHOW && it.kind != MediaKind.EPISODE }
                .mapIndexedNotNull { i, item ->
                    cardToDual(item, spPalette[(sIdx + i) % spPalette.size], includeArtists = true)
                }
                .filterNot { excludePersonalHistory && it.uri.contains(":collection") }
                .distinctBy { it.uri.ifBlank { it.id } }
            if (cards.isEmpty()) return@forEachIndexed
            val title = rawTitle.ifBlank { "Рекомендации Spotify" }
            val titleKey = title.lowercase()
            val prev = groupedByTitle[titleKey]
            if (prev == null) {
                val id = shelf.uri?.takeIf { it.isNotBlank() } ?: "sp-sec-$sIdx-$title"
                groupedByTitle[titleKey] = DualRecSection(
                    id = id,
                    title = title,
                    service = ServiceSource.SPOTIFY,
                    cards = cards,
                    layoutKind = ShelfLayoutKind.CARDS,
                    stableKey = sectionStableKey(ServiceSource.SPOTIFY, id, title),
                )
            } else {
                groupedByTitle[titleKey] = prev.copy(
                    cards = (prev.cards + cards).distinctBy { it.uri.ifBlank { it.id } },
                )
            }
        }

        val spotlightCards = ArrayList<DualRecCard>()
        var firstSpotlightIdx = -1
        val kept = ArrayList<DualRecSection>()
        groupedByTitle.values.forEach { sec ->
            if (sec.cards.size == 1 && !isCoreStandaloneSpotifyTitle(sec.title)) {
                if (firstSpotlightIdx < 0) firstSpotlightIdx = kept.size
                spotlightCards += sec.cards
            } else {
                kept += sec
            }
        }
        val uniqueSpotlights = spotlightCards.distinctBy { it.uri.ifBlank { it.id } }
        return if (uniqueSpotlights.size >= 2) {
            val combinedSpotlight = DualRecSection(
                id = "sp-sec-taste-spotlights",
                title = "Похоже на твои вкусы",
                service = ServiceSource.SPOTIFY,
                cards = uniqueSpotlights,
                layoutKind = ShelfLayoutKind.CARDS,
                stableKey = sectionStableKey(ServiceSource.SPOTIFY, "sp-sec-taste-spotlights", "Похоже на твои вкусы"),
            )
            ArrayList<DualRecSection>(kept.size + 1).apply {
                addAll(kept)
                add(firstSpotlightIdx.coerceIn(0, kept.size), combinedSpotlight)
            }
        } else {
            groupedByTitle.values.toList()
        }
    }

    internal fun mergeSpotifySectionLists(
        primary: List<DualRecSection>,
        secondary: List<DualRecSection>,
    ): List<DualRecSection> {
        val merged = LinkedHashMap<String, DualRecSection>()
        (primary + secondary).forEach { sec ->
            val normTitle = normalizeShelfTitle(sec.title)
            val key = if (normTitle.isNotBlank()) "title:$normTitle" else "key:${sec.stableKey.lowercase()}"
            val prev = merged[key]
            merged[key] = if (prev == null) sec else prev.copy(
                cards = (prev.cards + sec.cards).distinctBy { it.uri.ifBlank { it.id } },
            )
        }
        return merged.values.toList()
    }

    fun buildYtmSections(shelves: List<YtmParse.YtmShelf>): List<DualRecSection> =
        shelves.mapIndexedNotNull { sIdx, shelf ->
            val rawTitle = shelf.title.trim()
            val isVideoShelf = shelf.layoutHint == YtmParse.ShelfLayoutHint.VIDEOS_16_9
            val hasCardContainers = shelf.items.any {
                it is YtmParse.Item.PlaylistItem || it is YtmParse.Item.AlbumItem || it is YtmParse.Item.ArtistItem
            }
            val cards = ArrayList<DualRecCard>()
            val tracks = ArrayList<DualTrackItem>()
            val videos = ArrayList<VideoClipItem>()

            shelf.items.forEachIndexed { i, item ->
                val color = ytPalette[(sIdx + i) % ytPalette.size]
                when (item) {
                    is YtmParse.Item.PlaylistItem -> if (!isVideoShelf) cards += ytmPlaylistToDual(item.playlist, color)
                    is YtmParse.Item.AlbumItem -> if (!isVideoShelf) cards += ytmAlbumToDual(item.album, color)
                    is YtmParse.Item.ArtistItem -> if (!isVideoShelf) cards += ytmArtistToDual(item.artist, color)
                    is YtmParse.Item.Song -> {
                        tracks += ytmTrackToDual(item.track)
                        if (!isVideoShelf && (shelf.isListenAgain || (hasCardContainers && !shelf.isQuickPicks))) {
                            cards += ytmTrackToRecCard(item.track, color)
                        }
                    }
                    is YtmParse.Item.Video -> {
                        val v = item.video
                        videos += VideoClipItem(
                            videoId = v.videoId,
                            title = v.title,
                            subtitle = v.subtitle,
                            thumbnailUrl = v.thumbnailUrl,
                            durationText = v.durationText.orEmpty(),
                            service = ServiceSource.YTM,
                        )
                    }
                }
            }

            val distinctCards = cards.distinctBy { it.uri.ifBlank { it.id } }
            val distinctTracks = tracks.distinctBy { it.uri }
            val distinctVideos = videos.distinctBy { it.videoId }
            if (distinctCards.isEmpty() && distinctTracks.isEmpty() && distinctVideos.isEmpty()) {
                return@mapIndexedNotNull null
            }
            val layoutKind = when (shelf.layoutHint) {
                YtmParse.ShelfLayoutHint.CARDS -> ShelfLayoutKind.CARDS
                YtmParse.ShelfLayoutHint.TRACKS_4ROW -> ShelfLayoutKind.TRACKS_4ROW
                YtmParse.ShelfLayoutHint.VIDEOS_16_9 -> ShelfLayoutKind.VIDEOS_16_9
                YtmParse.ShelfLayoutHint.MIXED -> ShelfLayoutKind.MIXED
            }
            val title = rawTitle.ifBlank {
                when (layoutKind) {
                    ShelfLayoutKind.VIDEOS_16_9 -> "Видеоклипы для вас"
                    ShelfLayoutKind.TRACKS_4ROW -> "Треки для вас"
                    else -> "Подборки YouTube Music"
                }
            }
            DualRecSection(
                id = "ytm-sec-$sIdx-$title",
                title = title,
                service = ServiceSource.YTM,
                cards = distinctCards,
                tracks = distinctTracks,
                videos = distinctVideos,
                isListenAgain = shelf.isListenAgain,
                isQuickPicks = shelf.isQuickPicks,
                layoutKind = layoutKind,
                stableKey = sectionStableKey(ServiceSource.YTM, "", title),
            )
        }

    fun spotifyPriority(title: String): Int {
        val t = title.trim().lowercase()
        return when {
            "только для тебя" in t || "made for you" in t || "персональные подборки" in t -> 10
            "миксы дня" in t || "daily mix" in t -> 20
            "новинки" in t || "релизы" in t || "new music" in t || "итоги" in t || "wrapped" in t || "recap" in t -> 30
            "станции" in t || "послушай сегодня" in t || "альбомы с треками" in t || "похоже на твои вкусы" in t -> 40
            "исполнители" in t || "artist" in t -> 50
            "десятилет" in t || "настроен" in t || "mood" in t || "decade" in t || "трениров" in t -> 60
            "жанр" in t || "genre" in t -> 70
            "niche" in t || "нишев" in t -> 85
            else -> 55
        }
    }

    fun ytmPriority(title: String): Int {
        val t = title.trim().lowercase()
        return when {
            "миксы для вас" in t || "mixed for you" in t -> 10
            "находки дня" in t -> 20
            "быстрый выбор" in t || "quick picks" in t -> 25
            "послушать ещё раз" in t || "послушайте снова" in t || "listen again" in t -> 30
            "миксы из треков" in t -> 40
            "видеоклипы" in t || "music videos" in t -> 50
            "recap" in t || "новые релизы" in t || "new releases" in t -> 60
            "альбомы для вас" in t || "плейлисты для вас" in t -> 70
            "давно не слушали" in t || "трендовые" in t || "других пользователей" in t -> 80
            else -> 88
        }
    }

    /** Ranks recommendations strictly from universal/personal hubs to niche genre shelves while preserving dynamic API sections. */
    fun sortSectionsUniversalFirst(sections: List<DualRecSection>): List<DualRecSection> =
        sections.sortedWith(
            compareBy { s ->
                if (s.service == ServiceSource.SPOTIFY) spotifyPriority(s.title) else ytmPriority(s.title)
            },
        )

    private fun DualRecSection.itemCount(): Int = cards.size + tracks.size + videos.size

    private fun stableSlotScore(stableKey: String, slot: Long): Long {
        var h = -3750763034362895579L xor slot
        val normalized = stableKey.trim().lowercase()
        for (i in 0 until normalized.length) {
            h = (h xor normalized[i].code.toLong()) * 1099511628211L
        }
        h = (h xor (h ushr 30)) * -4658895280553007687L
        h = (h xor (h ushr 27)) * -7723592293110705685L
        return h xor (h ushr 31)
    }

    /**
     * Picks up to [maxRows] non-pinned rich shelves (strictly `>= 3` items) for Hub Home's «Сегодня» block
     * using two-tier Variant A selection:
     * - Top tier (first [TOP_HOME_SHELF_LIMIT] shelves from native Home): up to 6 rows (`3 YTM + 3 Spotify` interleaved).
     * - Deep tier (deeper Home shelves, Spotify "Made for You", YTM continuations): up to 4 rows (`2 YTM + 2 Spotify` interleaved).
     * Rotates deterministically by [epochDay] (12h half-day slot in [DualHomeRepository]), backfilling deficits
     * strictly with `>= 3`-item shelves and deduplicating pins by both `(service, stableKey)` and `(service, normalizedTitle)`.
     */
    fun selectDailyTodayShelves(
        spotifySections: List<DualRecSection>,
        ytmSections: List<DualRecSection>,
        pinnedKeys: Set<String>,
        epochDay: Long,
        maxRows: Int = 10,
        pinnedRefs: Collection<PinnedShelfRef> = emptyList(),
    ): List<DualRecSection> {
        if (maxRows <= 0) return emptyList()

        val pinnedKeySet = HashSet<String>(pinnedKeys.size + pinnedRefs.size).apply {
            pinnedKeys.forEach { k ->
                val norm = k.trim().lowercase()
                if (norm.isNotBlank()) add(norm)
            }
            pinnedRefs.forEach { ref ->
                val norm = ref.key.trim().lowercase()
                if (norm.isNotBlank()) add(norm)
            }
        }
        val pinnedServiceKeys = pinnedRefs.mapNotNullTo(HashSet()) { ref ->
            val norm = ref.key.trim().lowercase()
            if (norm.isNotBlank()) ref.service to norm else null
        }
        val pinnedServiceTitles = HashSet<Pair<ServiceSource, String>>().apply {
            pinnedRefs.forEach { ref ->
                val normTitle = normalizeShelfTitle(ref.title)
                if (normTitle.isNotBlank()) add(ref.service to normTitle)
            }
            (spotifySections + ytmSections).forEach { sec ->
                val key = sec.stableKey.trim().lowercase()
                if (key in pinnedKeySet || (sec.service to key) in pinnedServiceKeys) {
                    val normTitle = normalizeShelfTitle(sec.title)
                    if (normTitle.isNotBlank()) add(sec.service to normTitle)
                }
            }
        }

        fun isPinnedSection(sec: DualRecSection): Boolean {
            val key = sec.stableKey.trim().lowercase()
            if (key in pinnedKeySet || (sec.service to key) in pinnedServiceKeys) return true
            val normTitle = normalizeShelfTitle(sec.title)
            return normTitle.isNotBlank() && (sec.service to normTitle) in pinnedServiceTitles
        }

        fun prepareRichPools(
            sections: List<DualRecSection>,
            extraFilter: (DualRecSection) -> Boolean = { true },
        ): Pair<List<DualRecSection>, List<DualRecSection>> {
            val eligible = sections.filter { sec ->
                !isPinnedSection(sec) &&
                    !isPersonalHistoryOrUserShelf(sec.title, sec.id) &&
                    extraFilter(sec) &&
                    sec.itemCount() >= MIN_TODAY_ITEMS
            }
            val seenKeys = HashSet<String>()
            val seenTitles = HashSet<String>()
            val deduped = eligible.filter { sec ->
                val key = sec.stableKey.trim().lowercase()
                val title = normalizeShelfTitle(sec.title)
                val keyNew = seenKeys.add(key)
                val titleNew = title.isBlank() || seenTitles.add(title)
                keyNew && titleNew
            }
            if (deduped.isEmpty()) return emptyList<DualRecSection>() to emptyList()

            val hasExplicitDeep = deduped.any { it.isDeep }
            return if (hasExplicitDeep) {
                deduped.filter { !it.isDeep } to deduped.filter { it.isDeep }
            } else if (deduped.size > TOP_HOME_SHELF_LIMIT) {
                deduped.take(TOP_HOME_SHELF_LIMIT) to deduped.drop(TOP_HOME_SHELF_LIMIT)
            } else {
                deduped to emptyList()
            }
        }

        val (spTopRaw, spDeepRaw) = prepareRichPools(spotifySections)
        val (ytTopRaw, ytDeepRaw) = prepareRichPools(ytmSections) { sec ->
            "миксы для вас" !in sec.title.lowercase()
        }

        val ytTop = ytTopRaw.sortedBy { stableSlotScore("YTM|TOP|${it.stableKey}", epochDay) }
        val spTop = spTopRaw.sortedBy { stableSlotScore("SP|TOP|${it.stableKey}", epochDay) }
        val ytDeep = ytDeepRaw.sortedBy { stableSlotScore("YTM|DEEP|${it.stableKey}", epochDay) }
        val spDeep = spDeepRaw.sortedBy { stableSlotScore("SP|DEEP|${it.stableKey}", epochDay) }

        val topTarget = if (maxRows >= 10) 6 else ((maxRows * 3 + 2) / 5).coerceIn(1, maxRows)
        val deepTarget = (maxRows - topTarget).coerceAtLeast(0)

        val selected = ArrayList<DualRecSection>(maxRows)
        val usedKeys = HashSet<Pair<ServiceSource, String>>()
        val usedTitles = HashSet<Pair<ServiceSource, String>>()

        fun canUse(sec: DualRecSection): Boolean {
            val keyPair = sec.service to sec.stableKey.trim().lowercase()
            if (keyPair in usedKeys) return false
            val title = normalizeShelfTitle(sec.title)
            if (title.isNotBlank() && (sec.service to title) in usedTitles) return false
            return true
        }

        fun markUsed(sec: DualRecSection) {
            usedKeys += sec.service to sec.stableKey.trim().lowercase()
            val title = normalizeShelfTitle(sec.title)
            if (title.isNotBlank()) usedTitles += sec.service to title
        }

        fun pickLayer(
            ytPool: List<DualRecSection>,
            spPool: List<DualRecSection>,
            layerQuota: Int,
        ): List<DualRecSection> {
            if (layerQuota <= 0) return emptyList()
            val ytAvail = ytPool.filter(::canUse)
            val spAvail = spPool.filter(::canUse)
            if (ytAvail.isEmpty() && spAvail.isEmpty()) return emptyList()

            val ytDesired = if (spAvail.isEmpty()) layerQuota else (layerQuota + 1) / 2
            val spDesired = if (ytAvail.isEmpty()) layerQuota else layerQuota - ytDesired

            val ytTake = ytAvail.take(ytDesired).toMutableList()
            val spTake = spAvail.take(spDesired).toMutableList()

            var deficit = layerQuota - (ytTake.size + spTake.size)
            if (deficit > 0) {
                val ytExtra = ytAvail.drop(ytTake.size).take(deficit)
                ytTake += ytExtra
                deficit -= ytExtra.size
            }
            if (deficit > 0) {
                spTake += spAvail.drop(spTake.size).take(deficit)
            }

            val layerOut = ArrayList<DualRecSection>(ytTake.size + spTake.size)
            val n = maxOf(ytTake.size, spTake.size)
            for (i in 0 until n) {
                if (i < ytTake.size) layerOut += ytTake[i]
                if (i < spTake.size) layerOut += spTake[i]
            }
            layerOut.forEach(::markUsed)
            return layerOut
        }

        selected += pickLayer(ytTop, spTop, topTarget)
        selected += pickLayer(ytDeep, spDeep, deepTarget)

        val remaining = maxRows - selected.size
        if (remaining > 0) {
            selected += pickLayer(ytDeep + ytTop, spDeep + spTop, remaining)
        }

        return selected.take(maxRows)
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
        val seenIds = existing.mapTo(HashSet()) { it.id }
        val out = ArrayList<DualRecSection>(existing.size + incoming.size)
        out += existing
        incoming.forEach { s ->
            val key = sectionKey(s)
            if (seenKeys.add(key)) {
                var suffix = out.size
                var candidateId = "ytm-sec-$suffix-${s.title}"
                while (!seenIds.add(candidateId)) {
                    suffix++
                    candidateId = "ytm-sec-$suffix-${s.title}"
                }
                out += s.copy(id = candidateId)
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
 * Deep module orchestrating dual-source Home, Explore, Samples, pagination, racing protection,
 * section ranking, and UI-ready shelf assembly behind [SpotifyFeedAdapter] and [YtmFeedAdapter].
 */
class HomeFeed(
    private val spotify: SpotifyFeedAdapter,
    private val ytm: YtmFeedAdapter,
    private val accounts: () -> AccountStatus,
    private val epochDay: () -> Long,
    private val pinnedKeys: () -> Set<String> = { emptySet() },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pinnedRefs: () -> List<PinnedShelfRef> = { emptyList() },
) {
    private val _homeState = MutableStateFlow(DualHomeState())
    val homeState: StateFlow<DualHomeState> = _homeState

    private val _exploreState = MutableStateFlow(DualExploreState())
    val exploreState: StateFlow<DualExploreState> = _exploreState

    private val _samplesState = MutableStateFlow(DualSamplesState())
    val samplesState: StateFlow<DualSamplesState> = _samplesState

    private data class SpotifyFetchBundle(
        val feed: SpotifyHomeFeed?,
        val madeForYouShelves: List<Shelf>,
        val likedCount: Int?,
        val recents: List<RecentEntry>,
    )

    private data class YtmHomeFetchBundle(
        val firstPage: YtmParse.YtmHomePage,
        val continuationShelves: List<YtmParse.YtmShelf>,
        val allVideos: List<YtmParse.YtmVideoCard>,
        val nextContinuation: String?,
    )

    private val ytmContinuationMutex = Mutex()
    private val samplesMutex = Mutex()
    private val homeLoadGate = LatestGenerationGate()
    private val ytmChipLoadGate = LatestGenerationGate()

    @Volatile private var homeLoadedAt = -1L
    @Volatile private var exploreLoadedAt = -1L
    @Volatile private var samplesLoadedAt = -1L

    private fun spotifyTrackToDual(t: Track): DualTrackItem {
        val id = t.uri.substringAfterLast(':')
        val artist = t.artists.joinToString(", ") { it.name }
        return DualTrackItem(
            id = id,
            uri = t.uri,
            title = t.name,
            artist = artist,
            album = t.album?.name.orEmpty(),
            coverUri = DualHomeMerge.bestCover(t.album?.images.orEmpty()),
            durationMs = t.durationMs,
            service = ServiceSource.SPOTIFY,
            playUrl = DualHomeMerge.buildSpotifyPlayQuery(id, t.name, artist),
            explicit = t.explicit,
        )
    }

    fun clearYtmChip() {
        ytmChipLoadGate.next()
        _homeState.update {
            it.copy(
                ytmActiveChipParams = null,
                ytmChipLoading = false,
                ytmChipShelves = emptyList(),
                ytmChipQuickPicks = emptyList(),
                ytmChipListenAgain = emptyList(),
                ytmChipVideos = emptyList(),
                ytmChipContinuation = null,
            )
        }
    }

    private suspend fun loadYtmChipHome(chipParams: String) {
        val status = accounts()
        if (!status.ytmConnected) return
        val requestToken = ytmChipLoadGate.next()
        _homeState.update { it.copy(ytmActiveChipParams = chipParams, ytmChipLoading = true) }
        try {
            val ytmHome = withContext(ioDispatcher) {
                runCatching { ytm.home(chipParams) }.getOrNull()
            }
            if (!ytmChipLoadGate.isLatest(requestToken)) return
            if (ytmHome == null) {
                _homeState.update { it.copy(ytmChipLoading = false) }
                return
            }
            val chipSections = DualHomeMerge.mergeYtmShelves(
                emptyList(),
                DualHomeMerge.buildYtmSections(ytmHome.shelves),
            )
            val chipQuickPicks = ytmHome.quickPicks.map(DualHomeMerge::ytmTrackToDual)
            val chipListenAgain = DualHomeMerge.buildListenAgainCards(ytmHome.shelves)
            val chipVideos = ytmHome.videos.map { v ->
                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
            }
            _homeState.update { cur ->
                if (cur.ytmActiveChipParams != chipParams) {
                    cur
                } else {
                    cur.copy(
                        ytmChipLoading = false,
                        ytmChips = ytmHome.chips.ifEmpty { cur.ytmChips },
                        ytmChipShelves = chipSections,
                        ytmChipQuickPicks = chipQuickPicks,
                        ytmChipListenAgain = chipListenAgain,
                        ytmChipVideos = chipVideos,
                        ytmChipContinuation = ytmHome.continuation,
                    )
                }
            }
        } finally {
            if (ytmChipLoadGate.isLatest(requestToken) && _homeState.value.ytmChipLoading) {
                _homeState.update { it.copy(ytmChipLoading = false) }
            }
        }
    }

    suspend fun loadHome(force: Boolean = false, ytmChipParams: String? = null) {
        if (!ytmChipParams.isNullOrBlank()) {
            loadYtmChipHome(ytmChipParams)
            return
        }
        val status = accounts()
        val spConnected = status.spotifyConnected
        val ytConnected = status.ytmConnected
        val current = _homeState.value
        val stale = homeLoadedAt < 0L || clockMs() - homeLoadedAt > FRESH_MS
        val connectedReady = (!spConnected || current.spotifySections.isNotEmpty()) &&
            (!ytConnected || current.ytmShelves.isNotEmpty())
        if (!force && !stale && connectedReady && current.mainRecommendations.isNotEmpty() &&
            current.spotifyConnected == spConnected && current.ytmConnected == ytConnected
        ) {
            return
        }

        val requestToken = homeLoadGate.next()
        _homeState.update {
            it.copy(
                loading = true,
                spotifyConnected = spConnected,
                ytmConnected = ytConnected,
            )
        }

        try {
            withContext(ioDispatcher) {
                coroutineScope {
                    val spFetchDef = if (spConnected) {
                        async {
                            val spReady = spotify.isReady || spotify.awaitReady(8_000L)
                            if (!spReady) return@async null
                            coroutineScope {
                                val feedDef = async { runCatching { spotify.homeFeed("", 20) }.getOrNull() }
                                val mfyDef = async { runCatching { spotify.madeForYouShelves() }.getOrDefault(emptyList()) }
                                val likedDef = async { runCatching { spotify.likedCount() }.getOrNull() }
                                val recentsDef = async { runCatching { spotify.recentEntries(20) }.getOrDefault(emptyList()) }
                                SpotifyFetchBundle(feedDef.await(), mfyDef.await(), likedDef.await(), recentsDef.await())
                            }
                        }
                    } else null

                    val ytmHomeDef = if (ytConnected) {
                        async {
                            runCatching {
                                val first = ytm.home(null)
                                val contShelves = ArrayList<YtmParse.YtmShelf>()
                                var videos = first.videos
                                var nextToken = first.continuation
                                var pagesFetched = 0
                                while (pagesFetched < 2) {
                                    val token = nextToken?.takeIf { it.isNotBlank() } ?: break
                                    val more = runCatching { ytm.homeMore(token) }.getOrNull() ?: break
                                    contShelves += more.shelves
                                    videos = (videos + more.videos).distinctBy { it.videoId }
                                    nextToken = more.continuation
                                    pagesFetched++
                                }
                                YtmHomeFetchBundle(
                                    firstPage = first,
                                    continuationShelves = contShelves,
                                    allVideos = videos,
                                    nextContinuation = nextToken,
                                )
                            }.getOrNull()
                        }
                    } else null

                    val ytmMixedForYouDef = if (ytConnected) {
                        async { runCatching { ytm.mixedForYou() }.getOrNull() }
                    } else null

                    val ytmLikedCountDef = if (ytConnected) {
                        async { runCatching { ytm.likedCount() }.getOrNull() }
                    } else null

                    val ytmHistoryDef = if (ytConnected) {
                        async { runCatching { ytm.history(20) }.getOrDefault(emptyList()) }
                    } else null

                    val spBundle = spFetchDef?.await()
                    val spFeed: SpotifyHomeFeed? = spBundle?.feed
                    val spMadeForYouShelves = spBundle?.madeForYouShelves.orEmpty()
                    val spLikedCount = spBundle?.likedCount
                    val spRecents: List<RecentEntry> = spBundle?.recents.orEmpty()
                    val ytmBundle = ytmHomeDef?.await()
                    val ytmHome = ytmBundle?.firstPage
                    val ytmMixedShelf = ytmMixedForYouDef?.await()
                    val ytmLikedCount = ytmLikedCountDef?.await()
                    val ytmHistory = ytmHistoryDef?.await().orEmpty()

                    if (!homeLoadGate.isLatest(requestToken)) return@coroutineScope
                    val latest = _homeState.value

                    val freshSpSections = if (spBundle != null) {
                        val spHomeSections = DualHomeMerge.buildSpotifySections(spFeed?.shelves.orEmpty(), excludePersonalHistory = true)
                            .mapIndexed { idx, sec ->
                                if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec
                            }
                        val spMfySections = DualHomeMerge.buildSpotifySections(spMadeForYouShelves, excludePersonalHistory = true)
                            .map { it.copy(isDeep = true) }
                        DualHomeMerge.mergeSpotifySectionLists(spHomeSections, spMfySections)
                    } else {
                        emptyList()
                    }
                    val preserveSp = spConnected && freshSpSections.isEmpty() && latest.spotifySections.isNotEmpty()
                    val spSections = if (preserveSp) latest.spotifySections else freshSpSections
                    val spCards = spSections
                        .flatMap { it.cards }
                        .distinctBy { it.uri.ifBlank { it.id } }

                    val ytmFirstRaw = mergeYtmMixedShelf(ytmHome?.shelves.orEmpty(), ytmMixedShelf)
                    val ytmContRaw = ytmBundle?.continuationShelves.orEmpty()
                    val ytmRawShelves = ytmFirstRaw + ytmContRaw
                    val ytmFirstSections = DualHomeMerge.buildYtmSections(ytmFirstRaw)
                        .mapIndexed { idx, sec ->
                            if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec
                        }
                    val ytmContSections = DualHomeMerge.buildYtmSections(ytmContRaw)
                        .map { it.copy(isDeep = true) }
                    val freshYtmSections = DualHomeMerge.mergeYtmShelves(ytmFirstSections, ytmContSections)
                    val preserveYtm = ytConnected && freshYtmSections.isEmpty() && latest.ytmShelves.isNotEmpty()
                    val ytmSections = if (preserveYtm) latest.ytmShelves else freshYtmSections
                    val ytmListenAgain = if (preserveYtm) latest.ytmListenAgain else DualHomeMerge.buildListenAgainCards(ytmRawShelves)
                    val quickPicks = if (preserveYtm) latest.ytmQuickPicks else ytmHome?.quickPicks.orEmpty().map(DualHomeMerge::ytmTrackToDual)
                    val ytmVideos = if (preserveYtm) {
                        latest.ytmVideos
                    } else {
                        ytmBundle?.allVideos.orEmpty().map { v ->
                            VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                        }
                    }
                    val ytCards = if (preserveYtm) {
                        latest.ytmShelf
                    } else {
                        ytmRawShelves.flatMapIndexed { sIdx, s ->
                            s.items.mapIndexedNotNull { i, item ->
                                val color = DualHomeMerge.ytPalette[(sIdx + i) % DualHomeMerge.ytPalette.size]
                                when (item) {
                                    is YtmParse.Item.PlaylistItem -> DualHomeMerge.ytmPlaylistToDual(item.playlist, color)
                                    is YtmParse.Item.AlbumItem -> DualHomeMerge.ytmAlbumToDual(item.album, color)
                                    else -> null
                                }
                            }
                        }.distinctBy { it.uri }
                    }

                    val mainRecs = DualHomeMerge.buildMainRecommendations(spConnected, ytConnected, spCards, ytCards)
                    val mainUris = mainRecs.mapTo(HashSet()) { it.uri }
                    val spotifyShelf = if (preserveSp && spCards.isEmpty()) {
                        latest.spotifyShelf
                    } else {
                        spCards.filter { it.uri !in mainUris }.ifEmpty { spCards }
                    }
                    val ytmShelf = if (preserveYtm && ytCards.isEmpty()) {
                        latest.ytmShelf
                    } else {
                        ytCards.filter { it.uri !in mainUris }.ifEmpty { ytCards }
                    }

                    val (freshRecents, freshLastTrack) = mergeRecents(spRecents, ytmHistory)
                    val mergedRecents = if ((preserveSp || preserveYtm) && freshRecents.isEmpty() && latest.recentlyPlayed.isNotEmpty()) {
                        latest.recentlyPlayed
                    } else if (preserveSp && latest.recentlyPlayed.isNotEmpty() && freshRecents.none { it.service == ServiceSource.SPOTIFY }) {
                        val spOld = latest.recentlyPlayed.filter { it.service == ServiceSource.SPOTIFY }
                        (freshRecents + spOld).distinctBy { it.uri }.take(24)
                    } else if (preserveYtm && latest.recentlyPlayed.isNotEmpty() && freshRecents.none { it.service == ServiceSource.YTM }) {
                        val ytOld = latest.recentlyPlayed.filter { it.service == ServiceSource.YTM }
                        (freshRecents + ytOld).distinctBy { it.uri }.take(24)
                    } else {
                        freshRecents
                    }
                    val lastTrack = freshLastTrack ?: latest.lastHistoryTrack

                    val dailyToday = DualHomeMerge.selectDailyTodayShelves(
                        spotifySections = spSections,
                        ytmSections = ytmSections,
                        pinnedKeys = pinnedKeys(),
                        epochDay = epochDay(),
                        maxRows = 10,
                        pinnedRefs = pinnedRefs(),
                    )

                    val allConnectedReady = (!spConnected || spSections.isNotEmpty()) &&
                        (!ytConnected || ytmSections.isNotEmpty())
                    if (allConnectedReady) {
                        homeLoadedAt = clockMs()
                    }
                    _homeState.update { latestCur ->
                        latestCur.copy(
                            loading = false,
                            spotifyConnected = spConnected,
                            ytmConnected = ytConnected,
                            spotifyLikedCount = spLikedCount ?: latestCur.spotifyLikedCount,
                            ytmLikedCount = ytmLikedCount ?: latestCur.ytmLikedCount,
                            lastHistoryTrack = lastTrack,
                            mainRecommendations = mainRecs,
                            spotifyShelf = spotifyShelf,
                            ytmShelf = ytmShelf,
                            spotifySections = spSections,
                            ytmShelves = ytmSections,
                            ytmListenAgain = ytmListenAgain,
                            ytmContinuation = if (preserveYtm) latestCur.ytmContinuation else ytmBundle?.nextContinuation,
                            ytmLoadingMore = false,
                            recentlyPlayed = mergedRecents,
                            ytmChips = if (preserveYtm) latestCur.ytmChips else ytmHome?.chips.orEmpty(),
                            ytmQuickPicks = quickPicks,
                            ytmVideos = ytmVideos,
                            dailyTodayShelves = dailyToday,
                        )
                    }
                }
            }
        } finally {
            if (homeLoadGate.isLatest(requestToken) && _homeState.value.loading) {
                _homeState.update { it.copy(loading = false) }
            }
        }
    }

    suspend fun loadMoreYtmHome(forChip: Boolean = false) {
        ytmContinuationMutex.withLock {
            val current = _homeState.value
            val useChip = forChip && !current.ytmActiveChipParams.isNullOrBlank()
            val token = if (useChip) current.ytmChipContinuation else current.ytmContinuation
            if (!current.ytmConnected || current.ytmLoadingMore || token.isNullOrBlank()) return
            _homeState.update { it.copy(ytmLoadingMore = true) }

            val more = withContext(ioDispatcher) {
                runCatching { ytm.homeMore(token) }.getOrNull()
            }
            if (more == null) {
                _homeState.update { it.copy(ytmLoadingMore = false) }
                return
            }
            val newSections = DualHomeMerge.buildYtmSections(more.shelves)
                .let { built -> if (useChip) built else built.map { it.copy(isDeep = true) } }
            val moreVideos = more.videos.map { v ->
                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
            }
            if (useChip) {
                _homeState.update { latest ->
                    val mergedChipSections = DualHomeMerge.mergeYtmShelves(latest.ytmChipShelves, newSections)
                    val mergedChipVideos = (latest.ytmChipVideos + moreVideos).distinctBy { it.videoId }
                    latest.copy(
                        ytmChipShelves = mergedChipSections,
                        ytmChipVideos = mergedChipVideos,
                        ytmChipContinuation = more.continuation,
                        ytmLoadingMore = false,
                    )
                }
            } else {
                _homeState.update { latest ->
                    val mergedSections = DualHomeMerge.mergeYtmShelves(latest.ytmShelves, newSections)
                    val moreCards = newSections.flatMap { it.cards }
                    val mergedShelf = (latest.ytmShelf + moreCards).distinctBy { it.uri.ifBlank { it.id } }
                    val mergedVideos = (latest.ytmVideos + moreVideos).distinctBy { it.videoId }
                    latest.copy(
                        ytmShelves = mergedSections,
                        ytmShelf = mergedShelf,
                        ytmVideos = mergedVideos,
                        ytmContinuation = more.continuation,
                        ytmLoadingMore = false,
                    )
                }
            }
        }
    }

    suspend fun loadExplore(force: Boolean = false) {
        val status = accounts()
        val spConnected = status.spotifyConnected
        val ytConnected = status.ytmConnected
        val current = _exploreState.value
        val stale = exploreLoadedAt < 0L || clockMs() - exploreLoadedAt > FRESH_MS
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

        try {
            withContext(ioDispatcher) {
                coroutineScope {
                    val spReady = spConnected && spotify.isReady
                    val spWhatsNewDef = if (spReady) {
                        async { runCatching { spotify.whatsNewAlbums(20) }.getOrDefault(emptyList()) }
                    } else null

                    val spNewRelDef = if (spReady) {
                        async { runCatching { spotify.newReleases() }.getOrDefault(emptyList()) }
                    } else null

                    val spChartsDef = if (spReady) {
                        async {
                            runCatching { spotify.chartTracks(15) }.getOrDefault(emptyList())
                                .mapIndexed { idx, t -> ChartTrack(idx + 1, spotifyTrackToDual(t)) }
                        }
                    } else null

                    val ytmExploreDef = if (ytConnected) {
                        async { runCatching { ytm.explore() }.getOrNull() }
                    } else null

                    val spWhatsNew = spWhatsNewDef?.await().orEmpty()
                    val spNewRel = spNewRelDef?.await().orEmpty()
                    val spCharts = spChartsDef?.await().orEmpty()
                    val ytmExplore = ytmExploreDef?.await()

                    val spReleaseCards = buildSpotifyReleaseCards(spWhatsNew, spNewRel)
                    val ytReleaseCards = ytmExplore?.newReleases.orEmpty().mapIndexed { i, a ->
                        DualHomeMerge.ytmAlbumToDual(a, if (i % 2 == 0) 0xFF2A1820L else 0xFF1E1B2EL)
                    }

                    val newReleases = DualHomeMerge.interleaveCards(spReleaseCards, ytReleaseCards)
                    val ytmCharts = ytmExplore?.charts.orEmpty().take(20).mapIndexed { i, t ->
                        ChartTrack(i + 1, DualHomeMerge.ytmTrackToDual(t))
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

                    exploreLoadedAt = clockMs()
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
        } finally {
            if (_exploreState.value.loading) {
                _exploreState.value = _exploreState.value.copy(loading = false)
            }
        }
    }

    suspend fun loadSamples(force: Boolean = false) {
        if (!accounts().ytmConnected) return
        samplesMutex.withLock {
            val current = _samplesState.value
            val stale = samplesLoadedAt < 0L || clockMs() - samplesLoadedAt > FRESH_MS
            if (!force && !stale && current.items.isNotEmpty()) return
            _samplesState.value = current.copy(loading = true)
            val page = withContext(ioDispatcher) {
                runCatching { ytm.samples() }.getOrNull()
            }
            if (page != null) {
                samplesLoadedAt = clockMs()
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
        if (!accounts().ytmConnected) return
        samplesMutex.withLock {
            val current = _samplesState.value
            val token = current.continuation
            if (current.loadingMore || token.isNullOrBlank()) return
            _samplesState.value = current.copy(loadingMore = true)
            val page = withContext(ioDispatcher) {
                runCatching { ytm.samples(token) }.getOrNull()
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

    fun pinnedSections(
        pinnedRefs: List<PinnedShelfRef>,
        state: DualHomeState = _homeState.value,
    ): List<DualRecSection> {
        if (pinnedRefs.isEmpty()) return emptyList()
        val all = state.spotifySections + state.ytmShelves
        val byKey = all.associateBy { "${it.service.name}:${it.stableKey.lowercase()}" }
        val byNormTitle = LinkedHashMap<Pair<ServiceSource, String>, DualRecSection>()
        all.forEach { sec ->
            val norm = DualHomeMerge.normalizeShelfTitle(sec.title)
            if (norm.isNotBlank()) {
                byNormTitle.putIfAbsent(sec.service to norm, sec)
            }
        }
        val usedSectionIds = HashSet<Pair<ServiceSource, String>>()
        return pinnedRefs.mapNotNull { ref ->
            val keyMatch = byKey["${ref.service.name}:${ref.key.trim().lowercase()}"]
            val resolved = keyMatch ?: DualHomeMerge.normalizeShelfTitle(ref.title)
                .takeIf { it.isNotBlank() }
                ?.let { byNormTitle[ref.service to it] }
            if (resolved != null && usedSectionIds.add(resolved.service to resolved.id)) {
                resolved
            } else {
                null
            }
        }
    }

    fun dailyTodayShelves(
        pinnedRefs: List<PinnedShelfRef>,
        state: DualHomeState = _homeState.value,
        maxRows: Int = 10,
    ): List<DualRecSection> {
        val keys = pinnedRefs.mapTo(HashSet()) { it.key.trim().lowercase() }
        return DualHomeMerge.selectDailyTodayShelves(
            spotifySections = state.spotifySections,
            ytmSections = state.ytmShelves,
            pinnedKeys = keys,
            epochDay = epochDay(),
            maxRows = maxRows,
            pinnedRefs = pinnedRefs,
        )
    }

    fun sectionsFor(
        service: ServiceSource,
        state: DualHomeState = _homeState.value,
    ): List<DualRecSection> = when (service) {
        ServiceSource.SPOTIFY -> state.spotifySections
            .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
            .ifEmpty {
                if (state.spotifyShelf.isNotEmpty()) {
                    listOf(
                        DualRecSection(
                            id = "sp-fallback",
                            title = "Рекомендации Spotify",
                            service = ServiceSource.SPOTIFY,
                            cards = state.spotifyShelf,
                        ),
                    )
                } else {
                    emptyList()
                }
            }
        ServiceSource.YTM -> state.ytmShelves
            .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
            .ifEmpty {
                if (state.ytmShelf.isNotEmpty()) {
                    listOf(
                        DualRecSection(
                            id = "ytm-fallback",
                            title = "Подборки YouTube Music",
                            service = ServiceSource.YTM,
                            cards = state.ytmShelf,
                        ),
                    )
                } else {
                    emptyList()
                }
            }
    }

    fun invalidate() {
        homeLoadedAt = -1L
        exploreLoadedAt = -1L
        samplesLoadedAt = -1L
    }

    private fun mergeYtmMixedShelf(
        homeShelvesRaw: List<YtmParse.YtmShelf>,
        ytmMixedShelf: YtmParse.YtmShelf?,
    ): List<YtmParse.YtmShelf> {
        if (ytmMixedShelf == null || ytmMixedShelf.items.none { it is YtmParse.Item.PlaylistItem }) return homeShelvesRaw
        val existingMixedIdx = homeShelvesRaw.indexOfFirst {
            val t = it.title.lowercase()
            "миксы для вас" in t || "mixed for you" in t
        }
        if (existingMixedIdx < 0) return listOf(ytmMixedShelf) + homeShelvesRaw
        val mergedMixed = homeShelvesRaw[existingMixedIdx].copy(
            items = (ytmMixedShelf.items + homeShelvesRaw[existingMixedIdx].items).distinctBy { item ->
                when (item) {
                    is YtmParse.Item.PlaylistItem -> item.playlist.uri
                    is YtmParse.Item.AlbumItem -> item.album.uri
                    is YtmParse.Item.ArtistItem -> item.artist.uri
                    is YtmParse.Item.Song -> item.track.uri
                    is YtmParse.Item.Video -> "ytmusic:video:${item.video.videoId}"
                }
            },
        )
        return homeShelvesRaw.mapIndexed { idx, sh -> if (idx == existingMixedIdx) mergedMixed else sh }
    }

    private fun mergeRecents(
        spRecents: List<RecentEntry>,
        ytmHistory: List<Track>,
    ): Pair<List<DualRecentItem>, DualTrackItem?> {
        val spRecentCards = spRecents.mapNotNull { entry ->
            val item = entry.item
            val id = item.uri.substringAfterLast(':')
            if (item.uri.contains(":collection")) return@mapNotNull null
            DualRecentItem(
                id = id,
                uri = item.uri,
                title = item.title,
                subtitle = item.subtitle.orEmpty(),
                coverUri = DualHomeMerge.bestCover(item.images),
                service = ServiceSource.SPOTIFY,
                kind = item.kind,
                artist = item.subtitle.orEmpty(),
                playUrl = if (item.kind == MediaKind.TRACK) {
                    DualHomeMerge.buildSpotifyPlayQuery(id, item.title, item.subtitle.orEmpty())
                } else "",
            )
        }.distinctBy { it.uri }

        val ytRecentCards = ytmHistory.map { t ->
            val dual = DualHomeMerge.ytmTrackToDual(t)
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

        val mergedRecents = ArrayList<DualRecentItem>(spRecentCards.size + ytRecentCards.size)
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
                coverUri = DualHomeMerge.bestCover(item.images),
                durationMs = item.durationMs,
                service = ServiceSource.SPOTIFY,
                playUrl = DualHomeMerge.buildSpotifyPlayQuery(id, item.title, artist),
            )
        } ?: ytmHistory.firstOrNull()?.let(DualHomeMerge::ytmTrackToDual)

        return mergedRecents.distinctBy { it.uri }.take(24) to lastTrack
    }

    private fun buildSpotifyReleaseCards(
        spWhatsNew: List<Album>,
        spNewRel: List<AlbumsModel>,
    ): List<DualRecCard> = (
        spWhatsNew.map { a ->
            DualRecCard(
                id = a.uri.substringAfterLast(':'),
                uri = a.uri,
                title = a.name,
                subtitle = listOfNotNull(
                    a.artists.joinToString(", ") { it.name }.takeIf { it.isNotBlank() },
                    a.type.lowercase().replaceFirstChar { it.uppercase() },
                ).joinToString(" · "),
                coverUri = DualHomeMerge.bestCover(a.images),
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

    companion object {
        private const val FRESH_MS = 5 * 60_000L
    }
}
