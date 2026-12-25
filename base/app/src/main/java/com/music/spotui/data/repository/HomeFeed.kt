package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Random
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceArray

internal class LatestGenerationGate {
    private val seq = AtomicLong(0L)

    fun next(): Long = seq.incrementAndGet()

    fun current(): Long = seq.get()

    fun isLatest(token: Long): Boolean = seq.get() == token
}

enum class ServiceSource { SPOTIFY, YTM }

enum class ShelfLayoutKind { CARDS, TRACKS_4ROW, VIDEOS_16_9, MIXED }

/**
 * Mood filter chips displayed at the top of Hub Home (`Всё · Энергия · Фокус · Чилл · В дорогу · Ночной драйв`)
 * for quick moment-based filtering and AI DJ stream launching without leaving Home.
 */
enum class HubHomeMood(
    val id: String,
    val label: String,
    val aiPrompt: String,
    val searchQuery: String,
    val keywords: Set<String>,
    val ytmChipKeywords: Set<String>,
) {
    ALL(
        id = "all",
        label = "Всё",
        aiPrompt = "",
        searchQuery = "",
        keywords = emptySet(),
        ytmChipKeywords = emptySet(),
    ),
    ENERGY(
        id = "energy",
        label = "Энергия",
        aiPrompt = "Энергия — бодрые хиты и драйв",
        searchQuery = "Энергия тренировка хиты",
        keywords = setOf("энерг", "бодр", "трениров", "спорт", "драйв", "танц", "хиты", "workout", "energ", "party", "power", "pump", "hype"),
        ytmChipKeywords = setOf("энерг", "бодр", "energ", "трениров", "workout"),
    ),
    FOCUS(
        id = "focus",
        label = "Фокус",
        aiPrompt = "Фокус — спокойная концентрация и инструментал",
        searchQuery = "Фокус концентрация инструментал",
        keywords = setOf("фокус", "концентр", "работ", "учеб", "инструмент", "пиано", "классик", "focus", "study", "work", "ambient", "lofi", "lo-fi"),
        ytmChipKeywords = setOf("фокус", "focus", "концентр", "работ"),
    ),
    CHILL(
        id = "chill",
        label = "Чилл",
        aiPrompt = "Чилл — спокойный вечерний вайб",
        searchQuery = "Чилл спокойная музыка вечер",
        keywords = setOf("чилл", "расслаб", "спокой", "вечер", "отдых", "релакс", "сон", "акустик", "chill", "relax", "calm", "lounge", "evening", "acoustic"),
        ytmChipKeywords = setOf("расслаб", "чилл", "relax", "chill", "отдых"),
    ),
    COMMUTE(
        id = "commute",
        label = "В дорогу",
        aiPrompt = "В дорогу — мелодичный поток в путь",
        searchQuery = "В дорогу в машину плейлист",
        keywords = setOf("дорог", "путь", "машин", "поездк", "трасс", "commute", "road", "travel", "car", "drive"),
        ytmChipKeywords = setOf("дорог", "commute", "путь", "поездк"),
    ),
    NIGHT_DRIVE(
        id = "night_drive",
        label = "Ночной драйв",
        aiPrompt = "Ночной драйв — тёмный синт, электроника и ночной вайб",
        searchQuery = "Ночной драйв синтвейв электроника",
        keywords = setOf("ноч", "драйв", "синт", "ретро", "электро", "темн", "night", "late night", "midnight", "synth", "dark", "afterhours", "phonk"),
        ytmChipKeywords = setOf("вечер", "танц", "party", "ноч", "драйв"),
    ),
}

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
    val spotifyCategoryUri: String? = null,
    val service: ServiceSource? = null,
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

enum class SpotifyMixLoadState {
    IDLE,
    LOADING,
    READY,
    UNAVAILABLE,
}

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
    val hubActiveMood: HubHomeMood = HubHomeMood.ALL,
    val hubMoodLoading: Boolean = false,
    val hubMoodShelves: List<DualRecSection> = emptyList(),
    val spotifyMixLoadState: SpotifyMixLoadState = SpotifyMixLoadState.IDLE,
    val spotifySectionError: String? = null,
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
    val spotifyCategories: List<MoodItem> = emptyList(),
    val exploreShelves: List<DualRecSection> = emptyList(),
    val spotifyExploreShelves: List<DualRecSection> = emptyList(),
    val ytmMoods: List<MoodItem> = emptyList(),
    val allCategories: List<MoodItem> = emptyList(),
    val dailySixCategories: List<MoodItem> = emptyList(),
    val isPartialCatalog: Boolean = false,
)

data class PersistedDailyCategories(
    val profileId: String,
    val epochDay: Long,
    val selectedIds: List<String>,
    val yesterdayIds: Set<String> = emptySet(),
    val cachedCatalog: List<MoodItem> = emptyList(),
)

interface DailyCategoryCachePort {
    fun load(profileId: String): PersistedDailyCategories?
    fun save(record: PersistedDailyCategories)
}

class InMemoryDailyCategoryCache : DailyCategoryCachePort {
    private val map = ConcurrentHashMap<String, PersistedDailyCategories>()
    override fun load(profileId: String): PersistedDailyCategories? = map[profileId]
    override fun save(record: PersistedDailyCategories) {
        map[record.profileId] = record
    }
}

internal object PrefsDailyCategoryCache : DailyCategoryCachePort {
    private const val PREFS = "hub_daily_categories"
    private const val KEY_PREFIX = "daily6:"
    private val fallback = InMemoryDailyCategoryCache()

    override fun load(profileId: String): PersistedDailyCategories? {
        if (!com.music.spotui.di.Graph.isInitialized) return fallback.load(profileId)
        val raw = runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_PREFIX + profileId, null)
        }.getOrNull() ?: return fallback.load(profileId)
        return runCatching { decodeRecord(raw, profileId) }.getOrNull() ?: fallback.load(profileId)
    }

    override fun save(record: PersistedDailyCategories) {
        fallback.save(record)
        if (!com.music.spotui.di.Graph.isInitialized) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PREFIX + record.profileId, encodeRecord(record))
                .apply()
        }
    }

    private fun encodeRecord(record: PersistedDailyCategories): String {
        val obj = JSONObject()
            .put("profileId", record.profileId)
            .put("epochDay", record.epochDay)
            .put("selectedIds", JSONArray(record.selectedIds))
            .put("yesterdayIds", JSONArray(record.yesterdayIds.toList()))
        val catalogArr = JSONArray()
        record.cachedCatalog.forEach { m ->
            catalogArr.put(
                JSONObject()
                    .put("title", m.title)
                    .put("colorArgb", m.colorArgb)
                    .put("query", m.query)
                    .put("browseId", m.browseId ?: JSONObject.NULL)
                    .put("params", m.params ?: JSONObject.NULL)
                    .put("spotifyCategoryUri", m.spotifyCategoryUri ?: JSONObject.NULL)
                    .put("service", m.service?.name ?: JSONObject.NULL),
            )
        }
        obj.put("cachedCatalog", catalogArr)
        return obj.toString()
    }

    private fun decodeRecord(raw: String, expectedProfileId: String): PersistedDailyCategories {
        val obj = JSONObject(raw)
        val selArr = obj.optJSONArray("selectedIds") ?: JSONArray()
        val yestArr = obj.optJSONArray("yesterdayIds") ?: JSONArray()
        val catArr = obj.optJSONArray("cachedCatalog") ?: JSONArray()
        val selectedIds = (0 until selArr.length()).mapNotNull { selArr.optString(it).takeIf(String::isNotBlank) }
        val yesterdayIds = (0 until yestArr.length()).mapNotNullTo(HashSet()) { yestArr.optString(it).takeIf(String::isNotBlank) }
        val cachedCatalog = (0 until catArr.length()).mapNotNull { idx ->
            val o = catArr.optJSONObject(idx) ?: return@mapNotNull null
            val title = o.optString("title")
            if (title.isBlank()) return@mapNotNull null
            val svcName = o.optString("service").takeIf { it.isNotBlank() && !o.isNull("service") }
            MoodItem(
                title = title,
                colorArgb = o.optLong("colorArgb", 0xFF6B8AFFL),
                query = o.optString("query", title),
                browseId = o.optString("browseId").takeIf { it.isNotBlank() && !o.isNull("browseId") },
                params = o.optString("params").takeIf { it.isNotBlank() && !o.isNull("params") },
                spotifyCategoryUri = o.optString("spotifyCategoryUri").takeIf { it.isNotBlank() && !o.isNull("spotifyCategoryUri") },
                service = svcName?.let { runCatching { ServiceSource.valueOf(it) }.getOrNull() },
            )
        }
        return PersistedDailyCategories(
            profileId = obj.optString("profileId", expectedProfileId),
            epochDay = obj.optLong("epochDay", 0L),
            selectedIds = selectedIds,
            yesterdayIds = yesterdayIds,
            cachedCatalog = cachedCatalog,
        )
    }
}

/**
 * Profile-scoped snapshot of the last verified Spotify Home recommendations/cards.
 * Synthetic fallback cards (`sp-discover-fallback`, `sp-release-fallback`) are strictly excluded
 * on both save and load so a transient failure never poisons the cache.
 */
data class PersistedSpotifyHomeCache(
    val profileId: String,
    val mainRecommendations: List<DualRecCard>,
    val spotifyShelf: List<DualRecCard>,
    val spotifySections: List<DualRecSection>,
    val savedAtMs: Long,
)

interface SpotifyHomeCachePort {
    fun load(profileId: String): PersistedSpotifyHomeCache?
    fun save(record: PersistedSpotifyHomeCache)
    fun clear(profileId: String)
}

class InMemorySpotifyHomeCache : SpotifyHomeCachePort {
    private val map = ConcurrentHashMap<String, PersistedSpotifyHomeCache>()

    override fun load(profileId: String): PersistedSpotifyHomeCache? {
        if (profileId.isBlank()) return null
        val rec = map[profileId] ?: return null
        if (rec.profileId != profileId) return null
        return rec.copy(
            mainRecommendations = rec.mainRecommendations.filterNot(DualHomeMerge::isSyntheticSpotifyFallback),
        )
    }

    override fun save(record: PersistedSpotifyHomeCache) {
        if (record.profileId.isBlank()) return
        val sanitizedRecs = record.mainRecommendations.filter {
            it.service == ServiceSource.SPOTIFY && !DualHomeMerge.isSyntheticSpotifyFallback(it)
        }
        if (sanitizedRecs.isEmpty() && record.spotifyShelf.isEmpty() && record.spotifySections.isEmpty()) return
        map[record.profileId] = record.copy(mainRecommendations = sanitizedRecs)
    }

    override fun clear(profileId: String) {
        if (profileId.isNotBlank()) map.remove(profileId)
    }
}

internal object PrefsSpotifyHomeCache : SpotifyHomeCachePort {
    private const val PREFS = "hub_spotify_home_cache"
    private const val KEY_PREFIX = "sp_home_v1:"
    private const val UNKNOWN_PROFILE_SUFFIX = ":connected-unknown"
    private val fallback = InMemorySpotifyHomeCache()

    private fun canPersistToDisk(profileId: String): Boolean =
        profileId.isNotBlank() && !profileId.endsWith(UNKNOWN_PROFILE_SUFFIX) && com.music.spotui.di.Graph.isInitialized

    override fun load(profileId: String): PersistedSpotifyHomeCache? {
        if (profileId.isBlank()) return null
        fallback.load(profileId)?.let { return it }
        if (!canPersistToDisk(profileId)) return null
        val raw = runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_PREFIX + profileId, null)
        }.getOrNull() ?: return null
        return runCatching { decodeRecord(raw, profileId) }.getOrNull()
    }

    override fun save(record: PersistedSpotifyHomeCache) {
        val sanitizedRecs = record.mainRecommendations.filter {
            it.service == ServiceSource.SPOTIFY && !DualHomeMerge.isSyntheticSpotifyFallback(it)
        }
        if (sanitizedRecs.isEmpty() && record.spotifyShelf.isEmpty() && record.spotifySections.isEmpty()) return
        val clean = record.copy(mainRecommendations = sanitizedRecs)
        fallback.save(clean)
        if (!canPersistToDisk(clean.profileId)) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PREFIX + clean.profileId, encodeRecord(clean))
                .apply()
        }
    }

    override fun clear(profileId: String) {
        fallback.clear(profileId)
        if (!canPersistToDisk(profileId)) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PREFIX + profileId)
                .apply()
        }
    }

    private fun encodeCard(c: DualRecCard): JSONObject = JSONObject()
        .put("id", c.id)
        .put("uri", c.uri)
        .put("title", c.title)
        .put("subtitle", c.subtitle)
        .put("coverUri", c.coverUri)
        .put("service", c.service.name)
        .put("kind", c.kind.name)
        .put("artist", c.artist)
        .put("fallbackColorArgb", c.fallbackColorArgb)

    private fun decodeCard(o: JSONObject): DualRecCard? {
        val id = o.optString("id").trim()
        val uri = o.optString("uri").trim()
        val title = o.optString("title").trim()
        if (id.isBlank() || uri.isBlank() || title.isBlank()) return null
        val svc = runCatching { ServiceSource.valueOf(o.optString("service")) }.getOrNull() ?: return null
        if (svc != ServiceSource.SPOTIFY) return null
        val kind = runCatching { MediaKind.valueOf(o.optString("kind")) }.getOrDefault(MediaKind.PLAYLIST)
        val card = DualRecCard(
            id = id,
            uri = uri,
            title = title,
            subtitle = o.optString("subtitle"),
            coverUri = o.optString("coverUri"),
            service = svc,
            kind = kind,
            artist = o.optString("artist"),
            fallbackColorArgb = o.optLong("fallbackColorArgb", 0xFF122620L),
        )
        return card.takeUnless(DualHomeMerge::isSyntheticSpotifyFallback)
    }

    private fun encodeRecord(record: PersistedSpotifyHomeCache): String {
        val recsArr = JSONArray()
        record.mainRecommendations.forEach { recsArr.put(encodeCard(it)) }
        val shelfArr = JSONArray()
        record.spotifyShelf.forEach { shelfArr.put(encodeCard(it)) }
        val secArr = JSONArray()
        record.spotifySections.forEach { sec ->
            val cardsArr = JSONArray()
            sec.cards.forEach { cardsArr.put(encodeCard(it)) }
            secArr.put(
                JSONObject()
                    .put("id", sec.id)
                    .put("title", sec.title)
                    .put("cards", cardsArr)
                    .put("layoutKind", sec.layoutKind.name)
                    .put("stableKey", sec.stableKey)
                    .put("isDeep", sec.isDeep),
            )
        }
        return JSONObject()
            .put("profileId", record.profileId)
            .put("savedAtMs", record.savedAtMs)
            .put("mainRecommendations", recsArr)
            .put("spotifyShelf", shelfArr)
            .put("spotifySections", secArr)
            .toString()
    }

    private fun decodeRecord(raw: String, expectedProfileId: String): PersistedSpotifyHomeCache? {
        val obj = JSONObject(raw)
        val storedProfile = obj.optString("profileId")
        if (storedProfile != expectedProfileId) return null
        val recsArr = obj.optJSONArray("mainRecommendations") ?: JSONArray()
        val mainRecs = (0 until recsArr.length()).mapNotNull { recsArr.optJSONObject(it)?.let(::decodeCard) }
        val shelfArr = obj.optJSONArray("spotifyShelf") ?: JSONArray()
        val shelf = (0 until shelfArr.length()).mapNotNull { shelfArr.optJSONObject(it)?.let(::decodeCard) }
        val secArr = obj.optJSONArray("spotifySections") ?: JSONArray()
        val sections = (0 until secArr.length()).mapNotNull { idx ->
            val s = secArr.optJSONObject(idx) ?: return@mapNotNull null
            val cardsArr = s.optJSONArray("cards") ?: JSONArray()
            val cards = (0 until cardsArr.length()).mapNotNull { cardsArr.optJSONObject(it)?.let(::decodeCard) }
            val title = s.optString("title").trim()
            val id = s.optString("id").trim()
            if (id.isBlank() || title.isBlank() || cards.isEmpty()) return@mapNotNull null
            DualRecSection(
                id = id,
                title = title,
                service = ServiceSource.SPOTIFY,
                cards = cards,
                layoutKind = runCatching { ShelfLayoutKind.valueOf(s.optString("layoutKind")) }.getOrDefault(ShelfLayoutKind.CARDS),
                stableKey = s.optString("stableKey").ifBlank { DualHomeMerge.sectionStableKey(ServiceSource.SPOTIFY, id, title) },
                isDeep = s.optBoolean("isDeep", false),
            )
        }
        if (mainRecs.isEmpty() && shelf.isEmpty() && sections.isEmpty()) return null
        return PersistedSpotifyHomeCache(
            profileId = storedProfile,
            mainRecommendations = mainRecs,
            spotifyShelf = shelf,
            spotifySections = sections,
            savedAtMs = obj.optLong("savedAtMs", 0L),
        )
    }
}

/**
 * Profile-scoped snapshot of the last verified YouTube Music Home page so cold starts render
 * YTM shelves/cards immediately before network refresh completes.
 */
data class PersistedYtmHomeCache(
    val profileId: String,
    val mainRecommendations: List<DualRecCard>,
    val ytmShelf: List<DualRecCard>,
    val ytmShelves: List<DualRecSection>,
    val ytmListenAgain: List<DualRecCard>,
    val ytmQuickPicks: List<DualTrackItem>,
    val ytmVideos: List<VideoClipItem>,
    val ytmChips: List<YtmParse.YtmChip>,
    val savedAtMs: Long,
)

interface YtmHomeCachePort {
    fun load(profileId: String): PersistedYtmHomeCache?
    fun save(record: PersistedYtmHomeCache)
    fun clear(profileId: String)
}

class InMemoryYtmHomeCache : YtmHomeCachePort {
    private val map = ConcurrentHashMap<String, PersistedYtmHomeCache>()

    override fun load(profileId: String): PersistedYtmHomeCache? =
        if (profileId.isBlank()) null else map[profileId]?.takeIf { it.profileId == profileId }

    override fun save(record: PersistedYtmHomeCache) {
        if (record.profileId.isBlank()) return
        if (record.ytmShelves.isEmpty() && record.ytmShelf.isEmpty() && record.mainRecommendations.isEmpty()) return
        map[record.profileId] = record
    }

    override fun clear(profileId: String) {
        if (profileId.isNotBlank()) map.remove(profileId)
    }
}

internal object PrefsYtmHomeCache : YtmHomeCachePort {
    private const val PREFS = "hub_ytm_home_cache"
    private const val KEY_PREFIX = "yt_home_v1:"
    private const val UNKNOWN_PROFILE_SUFFIX = ":connected-unknown"
    private val fallback = InMemoryYtmHomeCache()

    private fun canPersistToDisk(profileId: String): Boolean =
        profileId.isNotBlank() && !profileId.endsWith(UNKNOWN_PROFILE_SUFFIX) && com.music.spotui.di.Graph.isInitialized

    override fun load(profileId: String): PersistedYtmHomeCache? {
        if (profileId.isBlank()) return null
        fallback.load(profileId)?.let { return it }
        if (!canPersistToDisk(profileId)) return null
        val raw = runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .getString(KEY_PREFIX + profileId, null)
        }.getOrNull() ?: return null
        return runCatching { decodeRecord(raw, profileId) }.getOrNull()
    }

    override fun save(record: PersistedYtmHomeCache) {
        if (record.profileId.isBlank()) return
        if (record.ytmShelves.isEmpty() && record.ytmShelf.isEmpty() && record.mainRecommendations.isEmpty()) return
        fallback.save(record)
        if (!canPersistToDisk(record.profileId)) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_PREFIX + record.profileId, encodeRecord(record))
                .apply()
        }
    }

    override fun clear(profileId: String) {
        fallback.clear(profileId)
        if (!canPersistToDisk(profileId)) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_PREFIX + profileId)
                .apply()
        }
    }

    private fun encodeCard(c: DualRecCard): JSONObject = JSONObject()
        .put("id", c.id).put("uri", c.uri).put("title", c.title)
        .put("subtitle", c.subtitle).put("coverUri", c.coverUri)
        .put("kind", c.kind.name).put("artist", c.artist)
        .put("fallbackColorArgb", c.fallbackColorArgb).put("playUrl", c.playUrl)

    private fun decodeCard(o: JSONObject): DualRecCard? {
        val id = o.optString("id").trim()
        val uri = o.optString("uri").trim()
        val title = o.optString("title").trim()
        if (id.isBlank() || uri.isBlank() || title.isBlank()) return null
        return DualRecCard(
            id = id, uri = uri, title = title,
            subtitle = o.optString("subtitle"),
            coverUri = o.optString("coverUri"),
            service = ServiceSource.YTM,
            kind = runCatching { MediaKind.valueOf(o.optString("kind")) }.getOrDefault(MediaKind.PLAYLIST),
            artist = o.optString("artist"),
            fallbackColorArgb = o.optLong("fallbackColorArgb", 0xFF2B1C24L),
            playUrl = o.optString("playUrl"),
        )
    }

    private fun encodeTrack(t: DualTrackItem): JSONObject = JSONObject()
        .put("id", t.id).put("uri", t.uri).put("title", t.title)
        .put("artist", t.artist).put("album", t.album).put("coverUri", t.coverUri)
        .put("durationMs", t.durationMs).put("playUrl", t.playUrl).put("explicit", t.explicit)

    private fun decodeTrack(o: JSONObject): DualTrackItem? {
        val id = o.optString("id").trim()
        val uri = o.optString("uri").trim()
        val title = o.optString("title").trim()
        if (id.isBlank() || uri.isBlank() || title.isBlank()) return null
        return DualTrackItem(
            id = id, uri = uri, title = title,
            artist = o.optString("artist"), album = o.optString("album"),
            coverUri = o.optString("coverUri"), durationMs = o.optLong("durationMs", 0L),
            service = ServiceSource.YTM, playUrl = o.optString("playUrl"),
            explicit = o.optBoolean("explicit", false),
        )
    }

    private fun encodeVideo(v: VideoClipItem): JSONObject = JSONObject()
        .put("videoId", v.videoId).put("title", v.title).put("subtitle", v.subtitle)
        .put("thumbnailUrl", v.thumbnailUrl).put("durationText", v.durationText)

    private fun decodeVideo(o: JSONObject): VideoClipItem? {
        val id = o.optString("videoId").trim()
        val title = o.optString("title").trim()
        if (id.isBlank() || title.isBlank()) return null
        return VideoClipItem(
            videoId = id, title = title, subtitle = o.optString("subtitle"),
            thumbnailUrl = o.optString("thumbnailUrl"), durationText = o.optString("durationText"),
            service = ServiceSource.YTM,
        )
    }

    private fun encodeRecord(record: PersistedYtmHomeCache): String {
        fun cardsArr(list: List<DualRecCard>) = JSONArray().apply { list.forEach { put(encodeCard(it)) } }
        fun tracksArr(list: List<DualTrackItem>) = JSONArray().apply { list.forEach { put(encodeTrack(it)) } }
        fun videosArr(list: List<VideoClipItem>) = JSONArray().apply { list.forEach { put(encodeVideo(it)) } }
        val secArr = JSONArray().apply {
            record.ytmShelves.forEach { sec ->
                put(
                    JSONObject()
                        .put("id", sec.id).put("title", sec.title)
                        .put("cards", cardsArr(sec.cards))
                        .put("tracks", tracksArr(sec.tracks))
                        .put("videos", videosArr(sec.videos))
                        .put("isListenAgain", sec.isListenAgain)
                        .put("isQuickPicks", sec.isQuickPicks)
                        .put("layoutKind", sec.layoutKind.name)
                        .put("stableKey", sec.stableKey)
                        .put("isDeep", sec.isDeep),
                )
            }
        }
        val chipsArr = JSONArray().apply {
            record.ytmChips.forEach { c ->
                put(JSONObject().put("title", c.title).put("browseId", c.browseId).put("params", c.params ?: JSONObject.NULL).put("selected", c.selected))
            }
        }
        return JSONObject()
            .put("profileId", record.profileId)
            .put("savedAtMs", record.savedAtMs)
            .put("mainRecommendations", cardsArr(record.mainRecommendations))
            .put("ytmShelf", cardsArr(record.ytmShelf))
            .put("ytmShelves", secArr)
            .put("ytmListenAgain", cardsArr(record.ytmListenAgain))
            .put("ytmQuickPicks", tracksArr(record.ytmQuickPicks))
            .put("ytmVideos", videosArr(record.ytmVideos))
            .put("ytmChips", chipsArr)
            .toString()
    }

    private fun decodeRecord(raw: String, expectedProfileId: String): PersistedYtmHomeCache? {
        val obj = JSONObject(raw)
        if (obj.optString("profileId") != expectedProfileId) return null
        fun decodeCards(arr: JSONArray?) = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decodeCard) }
        fun decodeTracks(arr: JSONArray?) = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decodeTrack) }
        fun decodeVideos(arr: JSONArray?) = if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decodeVideo) }
        val secArr = obj.optJSONArray("ytmShelves") ?: JSONArray()
        val shelves = (0 until secArr.length()).mapNotNull { idx ->
            val s = secArr.optJSONObject(idx) ?: return@mapNotNull null
            val id = s.optString("id").trim()
            val title = s.optString("title").trim()
            val cards = decodeCards(s.optJSONArray("cards"))
            val tracks = decodeTracks(s.optJSONArray("tracks"))
            val videos = decodeVideos(s.optJSONArray("videos"))
            if (id.isBlank() || title.isBlank() || (cards.isEmpty() && tracks.isEmpty() && videos.isEmpty())) return@mapNotNull null
            DualRecSection(
                id = id, title = title, service = ServiceSource.YTM,
                cards = cards, tracks = tracks, videos = videos,
                isListenAgain = s.optBoolean("isListenAgain", false),
                isQuickPicks = s.optBoolean("isQuickPicks", false),
                layoutKind = runCatching { ShelfLayoutKind.valueOf(s.optString("layoutKind")) }.getOrDefault(ShelfLayoutKind.CARDS),
                stableKey = s.optString("stableKey").ifBlank { DualHomeMerge.sectionStableKey(ServiceSource.YTM, id, title) },
                isDeep = s.optBoolean("isDeep", false),
            )
        }
        val chipsArr = obj.optJSONArray("ytmChips") ?: JSONArray()
        val chips = (0 until chipsArr.length()).mapNotNull { idx ->
            val c = chipsArr.optJSONObject(idx) ?: return@mapNotNull null
            val title = c.optString("title").trim()
            val browseId = c.optString("browseId").trim()
            if (title.isBlank() || browseId.isBlank()) return@mapNotNull null
            YtmParse.YtmChip(
                title = title, browseId = browseId,
                params = c.optString("params").takeIf { it.isNotBlank() && !c.isNull("params") },
                selected = c.optBoolean("selected", false),
            )
        }
        val mainRecs = decodeCards(obj.optJSONArray("mainRecommendations"))
        val shelf = decodeCards(obj.optJSONArray("ytmShelf"))
        if (shelves.isEmpty() && shelf.isEmpty() && mainRecs.isEmpty()) return null
        return PersistedYtmHomeCache(
            profileId = expectedProfileId,
            mainRecommendations = mainRecs,
            ytmShelf = shelf,
            ytmShelves = shelves,
            ytmListenAgain = decodeCards(obj.optJSONArray("ytmListenAgain")),
            ytmQuickPicks = decodeTracks(obj.optJSONArray("ytmQuickPicks")),
            ytmVideos = decodeVideos(obj.optJSONArray("ytmVideos")),
            ytmChips = chips,
            savedAtMs = obj.optLong("savedAtMs", 0L),
        )
    }
}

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
    suspend fun categories(): List<Category> = emptyList()
    suspend fun categoryPage(uri: String): BrowsePage? = null
    suspend fun playlistInfo(uri: String): Playlist? = null
    suspend fun playlistFirstTrackCover(uri: String): String? = null
    suspend fun findReleaseRadarPlaylist(): Playlist? = null
    suspend fun searchPlaylists(query: String, limit: Int = 12): List<Playlist> = emptyList()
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
    suspend fun searchPlaylists(query: String, limit: Int = 12): List<Playlist> = emptyList()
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
            "повтор за повтором" in t ||
            "repeat rewind" in t ||
            "синтез" in t ||
            "blend" in t ||
            "капсула времени" in t ||
            "time capsule" in t ||
            "daylist" in t ||
            "мой микс" in t ||
            "my mix" in t ||
            "архивный микс" in t ||
            "archive mix" in t ||
            "микс открытий" in t ||
            "discover mix" in t
    }

    internal fun isNewjamsReleaseRadarUrl(coverUri: String?): Boolean {
        val lower = coverUri?.trim()?.lowercase().orEmpty()
        return "newjams-images.scdn.co" in lower && "release-radar" in lower
    }

    /**
     * Detects blank or known Spotify server-side placeholder/silhouette URLs for Release Radar
     * so we fall back to `playlistInfo` or first-track artwork instead of showing a blank silhouette.
     */
    fun isPlaceholderReleaseRadarCover(coverUri: String?): Boolean {
        val raw = coverUri?.trim().orEmpty()
        if (raw.isBlank()) return true
        val lower = raw.lowercase()
        if (lower.startsWith("data:image/")) return true
        if (lower == "spotify:image:" || lower == "spotify:mosaic:") return true
        val placeholderTokens = listOf(
            "placeholder",
            "silhouette",
            "no-image",
            "no_image",
            "noimage",
            "fallback",
            "empty",
            "blank",
            "missing",
            "unpersonalized",
            "anonymous",
            "default-cover",
            "default_cover",
            "default-image",
            "default_image",
            "/default/",
        )
        if (placeholderTokens.any { it in lower }) return true
        if ("misc.scdn.co" in lower || "open.spotifycdn.com/cdn/images/" in lower || "t.scdn.co/images/" in lower) {
            return true
        }
        if (isNewjamsReleaseRadarUrl(raw)) {
            return true
        }
        if ("mosaic.scdn.co" in lower && ("/null" in lower || "/undefined" in lower || lower.substringAfter("mosaic.scdn.co/").substringAfter('/', "").isBlank())) {
            return true
        }
        return false
    }

    /**
     * Orders «Ещё от Spotify» cards so personal Spotify mixes (`isOfficialMixCard` from
     * Made for You + Home sections: Микс дня 1..6, На повторе, Daylist, Синтез, etc.)
     * appear first, ahead of generic albums/artists/stations.
     */
    fun prioritizeSpotifyPersonalMixCards(
        mfySections: List<DualRecSection>,
        allSpCards: List<DualRecCard>,
        excludedUris: Set<String> = emptySet(),
    ): List<DualRecCard> {
        val mfyCards = mfySections.flatMap { it.cards }
        val mfyUris = mfyCards.mapNotNullTo(HashSet()) { c ->
            c.uri.takeIf { it.isNotBlank() } ?: c.id.takeIf { it.isNotBlank() }
        }
        val mfyMixes = ArrayList<DualRecCard>()
        val otherMixes = ArrayList<DualRecCard>()
        val mfyRest = ArrayList<DualRecCard>()
        val homeRest = ArrayList<DualRecCard>()

        allSpCards.forEach { card ->
            val key = card.uri.ifBlank { card.id }
            val fromMfy = key in mfyUris
            val isMix = isOfficialMixCard(card)
            when {
                isMix && fromMfy -> mfyMixes += card
                isMix -> otherMixes += card
                fromMfy -> mfyRest += card
                else -> homeRest += card
            }
        }
        val ordered = mergeDualCardsPreferringCover(mfyMixes + otherMixes + mfyRest + homeRest)
        return ordered.filter { it.uri !in excludedUris }.ifEmpty { ordered }
    }

    private fun isReplayMix(c: DualRecCard): Boolean {
        val t = c.title.lowercase()
        return "риплей" in t || "replay" in t
    }

    private fun hasValidCoverArt(coverUri: String?): Boolean =
        !coverUri.isNullOrBlank() && !isPlaceholderReleaseRadarCover(coverUri)

    private fun firstPreferredCard(
        cards: List<DualRecCard>,
        predicate: (DualRecCard) -> Boolean,
    ): DualRecCard? =
        cards.firstOrNull { predicate(it) && hasValidCoverArt(it.coverUri) }
            ?: cards.firstOrNull(predicate)

    private fun isDiscoverWeeklyCard(c: DualRecCard): Boolean {
        val t = c.title.lowercase()
        val u = c.uri.lowercase()
        return "discover weekly" in t || "открытия недели" in t || ":37i9dqzevxc" in u
    }

    private fun isReleaseRadarCandidate(c: DualRecCard): Boolean {
        if (isDiscoverWeeklyCard(c)) return false
        val t = c.title.lowercase()
        val u = c.uri.lowercase()
        return ":37i9dqzevx" in u ||
            "радар новинок" in t ||
            "release radar" in t ||
            "новинки недели" in t
    }

    private fun isYtmForYouCandidate(c: DualRecCard): Boolean =
        c.title.contains("рекомендации для вас", ignoreCase = true) ||
            c.title.contains("discover mix", ignoreCase = true) ||
            c.title.contains("микс открытий", ignoreCase = true) ||
            c.title.contains("для вас", ignoreCase = true)

    fun isSyntheticSpotifyFallback(card: DualRecCard): Boolean =
        card.service == ServiceSource.SPOTIFY && (
            card.id == "sp-discover-fallback" ||
                card.id == "sp-release-fallback" ||
                card.uri.startsWith("spotify:fallback:")
            )

    fun isReleaseRadarSlotCard(card: DualRecCard): Boolean =
        card.service == ServiceSource.SPOTIFY && (
            card.id == "sp-release-fallback" ||
                card.uri == "spotify:fallback:release-radar" ||
                isReleaseRadarCandidate(card)
            )

    fun isDiscoverWeeklySlotCard(card: DualRecCard): Boolean =
        card.service == ServiceSource.SPOTIFY && (
            card.id == "sp-discover-fallback" ||
                card.uri == "spotify:fallback:discover-weekly" ||
                (!isReleaseRadarSlotCard(card) && (isDiscoverWeeklyCard(card) || isOfficialMixCard(card)))
            )

    fun hasRealSpotifyMixCards(cards: List<DualRecCard>): Boolean =
        cards.any { it.service == ServiceSource.SPOTIFY && !isSyntheticSpotifyFallback(it) }

    /**
     * Merges [freshMainRecs] with [previousGoodMainRecs] from the SAME profile so a partial
     * response or transient Spotify error never replaces real Discover Weekly / Release Radar
     * cards with synthetic fallback placeholders.
     */
    fun preserveLastGoodSpotifyCards(
        freshMainRecs: List<DualRecCard>,
        previousGoodMainRecs: List<DualRecCard>,
    ): List<DualRecCard> {
        val goodSp = previousGoodMainRecs.filter {
            it.service == ServiceSource.SPOTIFY && !isSyntheticSpotifyFallback(it)
        }
        if (goodSp.isEmpty()) return freshMainRecs
        val usedUris = freshMainRecs
            .filterNot(::isSyntheticSpotifyFallback)
            .mapTo(HashSet()) { it.uri }
        val prevDiscover = goodSp.firstOrNull { isDiscoverWeeklySlotCard(it) }
        val prevRelease = goodSp.firstOrNull { isReleaseRadarSlotCard(it) }

        val merged = freshMainRecs.map { card ->
            if (!isSyntheticSpotifyFallback(card)) return@map card
            val replacement = when (card.id) {
                "sp-discover-fallback" -> prevDiscover?.takeIf { it.uri !in usedUris }
                    ?: goodSp.firstOrNull { !isReleaseRadarSlotCard(it) && it.uri !in usedUris }
                "sp-release-fallback" -> prevRelease?.takeIf { it.uri !in usedUris }
                    ?: goodSp.firstOrNull { it.uri !in usedUris }
                else -> null
            }
            if (replacement != null) {
                usedUris += replacement.uri
                replacement
            } else {
                card
            }
        }.toMutableList()

        // Ensure real Spotify cards aren't silently dropped if fresh omitted Spotify slots entirely.
        if (merged.none { it.service == ServiceSource.SPOTIFY }) {
            listOfNotNull(prevDiscover, prevRelease).forEach { card ->
                if (usedUris.add(card.uri)) merged += card
            }
        }
        return merged
    }

    fun buildMainRecommendations(
        spotifyConnected: Boolean,
        ytmConnected: Boolean,
        spotifyCards: List<DualRecCard>,
        ytmCards: List<DualRecCard>,
    ): List<DualRecCard> {
        val out = ArrayList<DualRecCard>(4)
        val dedupedYtm = mergeDualCardsPreferringCover(ytmCards)
        val dedupedSp = mergeDualCardsPreferringCover(spotifyCards)

        val usedYtmIds = HashSet<String>()
        val usedYtmUris = HashSet<String>()
        fun isYtmUsed(c: DualRecCard) =
            (c.id.isNotBlank() && c.id in usedYtmIds) || (c.uri.isNotBlank() && c.uri in usedYtmUris)
        fun markYtmUsed(c: DualRecCard) {
            if (c.id.isNotBlank()) usedYtmIds += c.id
            if (c.uri.isNotBlank()) usedYtmUris += c.uri
        }

        val usedSpIds = HashSet<String>()
        val usedSpUris = HashSet<String>()
        fun isSpUsed(c: DualRecCard) =
            (c.id.isNotBlank() && c.id in usedSpIds) || (c.uri.isNotBlank() && c.uri in usedSpUris)
        fun markSpUsed(c: DualRecCard) {
            if (c.id.isNotBlank()) usedSpIds += c.id
            if (c.uri.isNotBlank()) usedSpUris += c.uri
        }

        if (ytmConnected) {
            // Slot 1 (YTM): Strictly «Мой супермикс» (NEVER replace with «Риплей Микс»)
            val supermix = firstPreferredCard(dedupedYtm) {
                val t = it.title.lowercase()
                ("supermix" in t || "супермикс" in t) && !isReplayMix(it)
            } ?: firstPreferredCard(dedupedYtm) {
                "rdtmak5uy_kset8disde7lsd4tnjevvrkrtmg7a56sy" in it.uri.lowercase()
            } ?: firstPreferredCard(dedupedYtm) {
                isOfficialMixCard(it) && !isReplayMix(it) && !isYtmForYouCandidate(it)
            } ?: firstPreferredCard(dedupedYtm) {
                isOfficialMixCard(it) && !isReplayMix(it)
            }
            if (supermix != null) {
                markYtmUsed(supermix)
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
            val forYou = firstPreferredCard(dedupedYtm) {
                !isYtmUsed(it) && !isReplayMix(it) && isYtmForYouCandidate(it)
            } ?: firstPreferredCard(dedupedYtm) {
                !isYtmUsed(it) && isOfficialMixCard(it) && !isReplayMix(it)
            }
            if (forYou != null) {
                markYtmUsed(forYou)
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
            val officialSp = dedupedSp.filter(::isOfficialMixCard)
            // Slot 3 (Spotify): «Открытия недели» (never steal Release Radar or user playlists)
            val discover = firstPreferredCard(officialSp) { isDiscoverWeeklyCard(it) }
                ?: firstPreferredCard(officialSp) { !isReleaseRadarCandidate(it) }
            if (discover != null) {
                markSpUsed(discover)
                out += discover.copy(
                    subtitle = "Spotify · каждый пн",
                    fallbackColorArgb = 0xFF122620L,
                )
            } else {
                out += DualRecCard(
                    id = "sp-discover-fallback",
                    uri = "spotify:fallback:discover-weekly",
                    title = "Открытия недели",
                    subtitle = "Spotify · каждый пн",
                    coverUri = "",
                    service = ServiceSource.SPOTIFY,
                    fallbackColorArgb = 0xFF122620L,
                )
            }

            // Slot 4 (Spotify): Strictly «Радар новинок» / «Новинки недели»
            val release = firstPreferredCard(officialSp) {
                !isSpUsed(it) && isReleaseRadarCandidate(it)
            } ?: firstPreferredCard(officialSp) { !isSpUsed(it) }
            if (release != null) {
                markSpUsed(release)
                out += release.copy(
                    subtitle = "Spotify · пятница",
                    fallbackColorArgb = 0xFF171F36L,
                )
            } else {
                out += DualRecCard(
                    id = "sp-release-fallback",
                    uri = "spotify:fallback:release-radar",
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

    internal val ytmExploreTopBrowseIds = setOf(
        "FEmusic_new_releases",
        "FEmusic_charts",
        "FEmusic_moods_and_genres",
    )

    internal fun normalizeMoodKey(title: String): String =
        title.trim().lowercase().replace('ё', 'е').replace(whitespaceRegex, " ")

    /**
     * Verifiable alias dictionary for cross-service genre/mood translation merging.
     * Deliberately keeps subgenres distinct (e.g., "Рок"/"rock" vs "Инди-рок"/"indie_rock").
     */
    internal val exploreCategoryAliases: Map<String, String> = mapOf(
        "rock" to "rock",
        "рок" to "rock",
        "indie rock" to "indie_rock",
        "indie-rock" to "indie_rock",
        "инди-рок" to "indie_rock",
        "инди рок" to "indie_rock",
        "indie" to "indie",
        "инди" to "indie",
        "alternative" to "alternative",
        "альтернатива" to "alternative",
        "pop" to "pop",
        "поп" to "pop",
        "поп-музыка" to "pop",
        "pop music" to "pop",
        "hip-hop" to "hip_hop",
        "hip hop" to "hip_hop",
        "хип-хоп" to "hip_hop",
        "хип хоп" to "hip_hop",
        "rap" to "hip_hop",
        "рэп" to "hip_hop",
        "electronic" to "electronic",
        "электроника" to "electronic",
        "dance & electronic" to "electronic",
        "танцевальная и электронная музыка" to "electronic",
        "jazz" to "jazz",
        "джаз" to "jazz",
        "classical" to "classical",
        "классика" to "classical",
        "классическая музыка" to "classical",
        "metal" to "metal",
        "метал" to "metal",
        "металл" to "metal",
        "r&b" to "rnb",
        "rnb" to "rnb",
        "r & b" to "rnb",
        "ар-эн-би" to "rnb",
        "soul" to "soul",
        "соул" to "soul",
        "blues" to "blues",
        "блюз" to "blues",
        "country" to "country",
        "кантри" to "country",
        "folk" to "folk",
        "фолк" to "folk",
        "folk & acoustic" to "folk",
        "фолк и акустика" to "folk",
        "latin" to "latin",
        "латина" to "latin",
        "латиноамериканская музыка" to "latin",
        "k-pop" to "k_pop",
        "kpop" to "k_pop",
        "кей-поп" to "k_pop",
        "anime" to "anime",
        "аниме" to "anime",
        "gaming" to "gaming",
        "игры" to "gaming",
        "для игр" to "gaming",
        "focus" to "focus",
        "фокус" to "focus",
        "концентрация" to "focus",
        "chill" to "chill",
        "чилл" to "chill",
        "расслабиться" to "chill",
        "релакс" to "chill",
        "workout" to "workout",
        "тренировка" to "workout",
        "спорт" to "workout",
        "фитнес" to "workout",
        "party" to "party",
        "вечеринка" to "party",
        "dance" to "dance",
        "танцы" to "dance",
        "танцевальная музыка" to "dance",
        "sleep" to "sleep",
        "сон" to "sleep",
        "для сна" to "sleep",
        "romance" to "romance",
        "романтика" to "romance",
        "commute" to "commute",
        "в дорогу" to "commute",
        "в путь" to "commute",
        "mood" to "mood",
        "настроение" to "mood",
        "sad" to "sad",
        "грусть" to "sad",
        "меланхолия" to "sad",
        "happy" to "happy",
        "радость" to "happy",
        "хорошее настроение" to "happy",
        "soundtrack" to "soundtracks",
        "soundtracks" to "soundtracks",
        "саундтреки" to "soundtracks",
        "tv & movies" to "soundtracks",
        "кино" to "soundtracks",
        "decades" to "decades",
        "десятилетия" to "decades",
        "synthwave" to "synthwave",
        "синтвейв" to "synthwave",
        "punk" to "punk",
        "панк" to "punk",
        "reggae" to "reggae",
        "регги" to "reggae",
        "lo-fi" to "lofi",
        "lofi" to "lofi",
        "лоу-фай" to "lofi",
        "ambient" to "ambient",
        "эмбиент" to "ambient",
        "acoustic" to "acoustic",
        "акустика" to "acoustic",
        "kids & family" to "kids",
        "дети" to "kids",
        "для детей" to "kids",
        "детская музыка" to "kids",
    )

    internal fun canonicalCategoryKey(title: String): String {
        val norm = normalizeMoodKey(title)
        if (norm.isBlank()) return ""
        return exploreCategoryAliases[norm] ?: norm
    }

    internal fun categoryStableId(item: MoodItem): String =
        canonicalCategoryKey(item.title).ifBlank {
            item.spotifyCategoryUri ?: item.browseId ?: item.title.trim().lowercase()
        }

    private fun hasCyrillic(text: String): Boolean =
        text.any { it in '\u0400'..'\u04FF' }

    private fun mergeMoodPair(existing: MoodItem, incoming: MoodItem): MoodItem {
        val preferredTitle = if (hasCyrillic(existing.title) || !hasCyrillic(incoming.title)) {
            existing.title
        } else {
            incoming.title
        }
        val hasYtm = existing.browseId != null || existing.service == ServiceSource.YTM ||
            incoming.browseId != null || incoming.service == ServiceSource.YTM
        val hasSpotify = existing.spotifyCategoryUri != null || existing.service == ServiceSource.SPOTIFY ||
            incoming.spotifyCategoryUri != null || incoming.service == ServiceSource.SPOTIFY
        return existing.copy(
            title = preferredTitle,
            browseId = existing.browseId ?: incoming.browseId,
            params = existing.params ?: incoming.params,
            spotifyCategoryUri = existing.spotifyCategoryUri ?: incoming.spotifyCategoryUri,
            service = if (hasYtm && hasSpotify) null else (existing.service ?: incoming.service),
        )
    }

    private val exploreCategoryPalette = longArrayOf(
        0xFF6B8AFFL, 0xFFE6536DL, 0xFF1DB954L, 0xFFB485F5L,
        0xFFD98C5FL, 0xFF50B8A8L, 0xFFD470B8L, 0xFF5B9BD5L,
    )

    internal fun parseHexColorArgb(hex: String?, fallback: Long): Long {
        val clean = hex?.trim()?.removePrefix("#") ?: return fallback
        if (clean.length != 6 && clean.length != 8) return fallback
        val parsed = clean.toLongOrNull(16) ?: return fallback
        return if (clean.length == 6) 0xFF000000L or parsed else parsed
    }

    internal fun isExcludedExploreCategory(title: String?, uriOrBrowseId: String? = null): Boolean {
        val t = title.orEmpty().trim().lowercase().replace('ё', 'е')
        val u = uriOrBrowseId.orEmpty().trim().lowercase()
        if (t.isBlank()) return true
        if ("podcast" in u || "audiobook" in u || "episode" in u || "show" in u) return true
        if ("подкаст" in t || "podcast" in t || "аудиокниг" in t || "audiobook" in t ||
            "любимых шоу" in t || "подкасты и шоу" in t || "podcasts & shows" in t ||
            "эпизод" in t || "episode" in t || "spoken" in t
        ) {
            return true
        }
        return t == "шоу" || t == "shows" || t == "книги" || t == "books"
    }

    private fun isRedundantTopExploreCategory(title: String?, uriOrBrowseId: String? = null): Boolean {
        val t = title.orEmpty().trim().lowercase().replace('ё', 'е')
        val u = uriOrBrowseId.orEmpty().trim()
        if (u in ytmExploreTopBrowseIds) return true
        if ("0JQ5DAt0tbjZptfcdMSKl3" in u) return true
        return t == "новые релизы" || t == "new releases" ||
            t == "новые альбомы и синглы" || t == "new albums & singles" ||
            t == "чарты" || t == "charts" ||
            t == "настроения и жанры" || t == "moods & genres" ||
            t == "мероприятия" || t == "live events" ||
            t == "для тебя" || t == "made for you" || t == "только для тебя"
    }

    fun buildSpotifyCategoryMoods(categories: List<Category>): List<MoodItem> {
        val seen = HashSet<String>()
        val out = ArrayList<MoodItem>(categories.size)
        categories.forEachIndexed { idx, cat ->
            if (isExcludedExploreCategory(cat.title, cat.uri)) return@forEachIndexed
            val title = cat.title.trim()
            val key = normalizeMoodKey(title)
            if (!seen.add(key)) return@forEachIndexed
            out += MoodItem(
                title = title,
                colorArgb = parseHexColorArgb(cat.color, exploreCategoryPalette[idx % exploreCategoryPalette.size]),
                query = title,
                spotifyCategoryUri = cat.uri,
                service = ServiceSource.SPOTIFY,
            )
        }
        return out
    }

    fun pickTopSpotifyExploreCategories(categories: List<Category>, limit: Int = 12): List<Category> {
        if (limit <= 0) return emptyList()
        val clean = categories.filterNot { isExcludedExploreCategory(it.title, it.uri) }
        val nonRedundant = clean.filterNot { isRedundantTopExploreCategory(it.title, it.uri) }
        return (nonRedundant + clean)
            .distinctBy { it.uri }
            .take(limit)
    }

    fun buildSpotifyExploreCategoryShelves(pages: List<Pair<Category, BrowsePage>>): List<DualRecSection> {
        val out = ArrayList<DualRecSection>()
        pages.forEach { (cat, page) ->
            if (isExcludedExploreCategory(cat.title, cat.uri)) return@forEach
            val catTitle = cat.title.trim()
            val built = buildSpotifySections(page.shelves, excludePersonalHistory = true)
                .filter { it.cards.isNotEmpty() }
            if (built.isEmpty()) return@forEach

            val rich = built.firstOrNull { it.cards.size >= MIN_TODAY_ITEMS }
            val chosen = if (rich != null) {
                val rawTitle = rich.title.trim()
                val lower = rawTitle.lowercase()
                val finalTitle = when {
                    rawTitle.isBlank() || lower == "рекомендации spotify" || lower == "популярные плейлисты" ||
                        lower == "featured playlists" || lower == "плейлисты" || lower == "playlists" -> {
                        if (catTitle.isNotBlank()) catTitle else rawTitle
                    }
                    catTitle.isNotBlank() && !lower.contains(catTitle.lowercase()) &&
                        ("новинк" in lower || "новое" in lower || "популярн" in lower || "лучшее" in lower || "best" in lower) -> {
                        "$catTitle · $rawTitle"
                    }
                    else -> rawTitle
                }
                rich.copy(
                    id = "sp-exp-${cat.uri}-${rich.id}",
                    title = finalTitle,
                    stableKey = sectionStableKey(ServiceSource.SPOTIFY, cat.uri, finalTitle),
                )
            } else {
                val combinedCards = built.flatMap { it.cards }.distinctBy { it.uri.ifBlank { it.id } }
                if (combinedCards.isEmpty()) return@forEach
                val finalTitle = catTitle.ifBlank { built.first().title }
                DualRecSection(
                    id = "sp-exp-${cat.uri}",
                    title = finalTitle,
                    service = ServiceSource.SPOTIFY,
                    cards = combinedCards,
                    layoutKind = ShelfLayoutKind.CARDS,
                    stableKey = sectionStableKey(ServiceSource.SPOTIFY, cat.uri, finalTitle),
                )
            }
            out += chosen
        }
        return out
    }

    fun ytmMoodTilesToMoods(
        ytmMoods: List<YtmParse.YtmMoodTile>,
        ytmNavButtons: List<YtmParse.YtmMoodTile> = emptyList(),
    ): List<MoodItem> {
        val defaultByKey = defaultMoods().associateBy { canonicalCategoryKey(it.title) }
        val ytTiles = (ytmMoods + ytmNavButtons.filterNot { it.browseId in ytmExploreTopBrowseIds })
            .filterNot { isExcludedExploreCategory(it.title, it.browseId) }
            .distinctBy { canonicalCategoryKey(it.title) }
        return ytTiles.mapIndexed { i, m ->
            val key = canonicalCategoryKey(m.title)
            val def = defaultByKey[key]
            MoodItem(
                title = m.title.trim(),
                colorArgb = m.stripeColorArgb ?: def?.colorArgb ?: exploreCategoryPalette[i % exploreCategoryPalette.size],
                query = def?.query ?: m.title.trim(),
                browseId = m.browseId,
                params = m.params,
                service = ServiceSource.YTM,
            )
        }
    }

    fun mergeExploreMoods(
        spotifyCategories: List<MoodItem>,
        ytmMoods: List<YtmParse.YtmMoodTile>,
        ytmNavButtons: List<YtmParse.YtmMoodTile> = emptyList(),
        maxItems: Int = 24,
    ): List<MoodItem> {
        val defaultByKey = defaultMoods().associateBy { canonicalCategoryKey(it.title) }
        val spClean = spotifyCategories
            .filterNot { isExcludedExploreCategory(it.title, it.spotifyCategoryUri) }
            .distinctBy { canonicalCategoryKey(it.title) }

        val ytClean = ytmMoodTilesToMoods(ytmMoods, ytmNavButtons)

        val spEnriched = spClean.map { spItem ->
            val def = defaultByKey[canonicalCategoryKey(spItem.title)]
            if (def != null) spItem.copy(query = def.query) else spItem
        }

        val interleaved = ArrayList<MoodItem>(spEnriched.size + ytClean.size)
        val maxLen = maxOf(spEnriched.size, ytClean.size)
        for (i in 0 until maxLen) {
            if (i < ytClean.size) interleaved += ytClean[i]
            if (i < spEnriched.size) interleaved += spEnriched[i]
        }

        val mergedByKey = LinkedHashMap<String, MoodItem>()
        for (item in interleaved) {
            val key = canonicalCategoryKey(item.title)
            if (key.isBlank()) continue
            val existing = mergedByKey[key]
            mergedByKey[key] = if (existing == null) item else mergeMoodPair(existing, item)
        }

        if (mergedByKey.size < 8) {
            for (def in defaultMoods()) {
                val key = canonicalCategoryKey(def.title)
                if (key !in mergedByKey) {
                    mergedByKey[key] = def
                }
            }
        }
        return mergedByKey.values.take(maxItems.coerceAtLeast(1))
    }

    /**
     * Combines all loaded moods, full YTM mood tiles, Spotify categories, and non-top YTM navigation
     * buttons BEFORE primary `EXPLORE_MAX_MOODS` trimming into a single deduplicated catalog list.
     */
    fun allExploreCategories(state: DualExploreState): List<MoodItem> {
        val merged = LinkedHashMap<String, MoodItem>()
        val candidates = state.spotifyCategories +
            state.ytmMoods +
            state.ytmNavButtons.filterNot { it.browseId in ytmExploreTopBrowseIds } +
            state.moods
        for (item in candidates) {
            if (isExcludedExploreCategory(item.title, item.spotifyCategoryUri ?: item.browseId)) continue
            val key = canonicalCategoryKey(item.title)
            if (key.isBlank()) continue
            val prev = merged[key]
            merged[key] = if (prev == null) item else mergeMoodPair(prev, item)
        }
        return merged.values.toList()
    }

    /**
     * Selects deterministic 6-of-the-day categories seeded by `profileId + epochDay`:
     * - Persists the chosen 6 IDs & order per day so restarts, refreshes, and late second-service
     *   responses keep the same 6 slots in the same order.
     * - Excludes yesterday's 6 when the catalog is large enough.
     * - Replaces only a permanently missing slot when the complete catalog drops a category.
     * - Falls back to cached catalog when offline.
     */
    fun selectDailyExploreCategories(
        catalog: List<MoodItem>,
        profileId: String,
        epochDay: Long,
        cache: DailyCategoryCachePort,
        stillLoading: Boolean,
        isPartialCatalog: Boolean,
    ): List<MoodItem> {
        val catalogById = LinkedHashMap<String, MoodItem>(catalog.size)
        catalog.forEach { item ->
            val id = categoryStableId(item)
            if (id.isNotBlank() && id !in catalogById) {
                catalogById[id] = item
            }
        }
        val stored = cache.load(profileId)

        if (stored != null && stored.epochDay == epochDay && stored.selectedIds.isNotEmpty()) {
            val fallbackById = stored.cachedCatalog.associateBy { categoryStableId(it) }
            if (catalogById.isEmpty()) {
                return stored.selectedIds.mapNotNull { fallbackById[it] }
            }
            val resolvedSlots = ArrayList<MoodItem?>(6)
            var mutated = false
            for (id in stored.selectedIds.take(6)) {
                val fresh = catalogById[id]
                if (fresh != null) {
                    resolvedSlots += fresh
                } else if (stillLoading || isPartialCatalog) {
                    val cached = fallbackById[id]
                    if (cached != null) resolvedSlots += cached else {
                        resolvedSlots += null
                        mutated = true
                    }
                } else {
                    resolvedSlots += null
                    mutated = true
                }
            }
            val targetCount = minOf(6, maxOf(resolvedSlots.count { it != null }, catalogById.size))
            val usedIds = resolvedSlots.mapNotNullTo(HashSet()) { it?.let(::categoryStableId) }
            if (resolvedSlots.any { it == null } || (resolvedSlots.size < targetCount && !stillLoading)) {
                val candidates = deterministicShuffle(catalogById.values.toList(), profileId, epochDay)
                val preferredPool = candidates.filter { categoryStableId(it) !in usedIds && categoryStableId(it) !in stored.yesterdayIds }
                val overflowPool = candidates.filter { categoryStableId(it) !in usedIds && categoryStableId(it) in stored.yesterdayIds }
                val fillIter = (preferredPool + overflowPool).iterator()
                for (i in resolvedSlots.indices) {
                    if (resolvedSlots[i] == null && fillIter.hasNext()) {
                        val pick = fillIter.next()
                        resolvedSlots[i] = pick
                        usedIds += categoryStableId(pick)
                        mutated = true
                    }
                }
                while (resolvedSlots.size < targetCount && fillIter.hasNext()) {
                    val pick = fillIter.next()
                    resolvedSlots += pick
                    usedIds += categoryStableId(pick)
                    mutated = true
                }
            }
            val result = resolvedSlots.filterNotNull()
            val canUpdateCache = mutated || (!stillLoading && !isPartialCatalog && catalogById.size >= stored.cachedCatalog.size)
            if (canUpdateCache) {
                cache.save(
                    stored.copy(
                        selectedIds = result.map(::categoryStableId),
                        cachedCatalog = if (!stillLoading && !isPartialCatalog) catalogById.values.toList() else stored.cachedCatalog,
                    ),
                )
            }
            return result
        }

        val yesterdayIds = if (stored != null && stored.epochDay == epochDay - 1L) {
            stored.selectedIds.toSet()
        } else {
            emptySet()
        }
        val effectiveCatalog = if (catalogById.isNotEmpty()) {
            catalogById.values.toList()
        } else {
            stored?.cachedCatalog.orEmpty()
        }
        if (effectiveCatalog.isEmpty()) return emptyList()

        val shuffled = deterministicShuffle(effectiveCatalog, profileId, epochDay)
        val freshPool = shuffled.filter { categoryStableId(it) !in yesterdayIds }
        val chosen = if (freshPool.size >= 6) {
            freshPool.take(6)
        } else {
            (freshPool + shuffled.filter { categoryStableId(it) in yesterdayIds }).take(6)
        }
        cache.save(
            PersistedDailyCategories(
                profileId = profileId,
                epochDay = epochDay,
                selectedIds = chosen.map(::categoryStableId),
                yesterdayIds = yesterdayIds,
                cachedCatalog = if (catalogById.isNotEmpty()) effectiveCatalog else stored?.cachedCatalog.orEmpty(),
            ),
        )
        return chosen
    }

    private fun deterministicShuffle(
        items: List<MoodItem>,
        profileId: String,
        epochDay: Long,
    ): List<MoodItem> {
        val sorted = items.sortedBy(::categoryStableId)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$profileId|$epochDay".toByteArray(Charsets.UTF_8))
        var seed = 0L
        for (i in 0 until 8) {
            seed = (seed shl 8) or (digest[i].toLong() and 0xFFL)
        }
        val mutable = sorted.toMutableList()
        mutable.shuffle(Random(seed))
        return mutable
    }

    fun interleaveShelves(
        first: List<DualRecSection>,
        second: List<DualRecSection>,
        maxRows: Int = 6,
    ): List<DualRecSection> {
        if (maxRows <= 0) return emptyList()
        val out = ArrayList<DualRecSection>(maxRows)
        val max = maxOf(first.size, second.size)
        for (i in 0 until max) {
            if (i < first.size && out.size < maxRows) out += first[i]
            if (i < second.size && out.size < maxRows) out += second[i]
        }
        return out
    }

    internal fun isPersonalBubbleExploreShelf(title: String?, id: String? = null): Boolean {
        val norm = normalizeShelfTitle(title.orEmpty())
        if (norm.isBlank()) return false
        if (isPersonalHistoryOrUserShelf(title, id)) return true
        return norm == "только для тебя" ||
            norm == "сделано для тебя" ||
            norm == "made for you" ||
            norm == "миксы для вас" ||
            norm == "mixed for you" ||
            norm == "послушать еще раз" ||
            norm == "послушайте снова" ||
            norm == "listen again" ||
            norm == "быстрый выбор" ||
            norm == "quick picks" ||
            norm == "давно не слушали" ||
            norm == "forgotten favorites" ||
            norm == "soundtrack your"
    }

    /**
     * Filters already-loaded Home and Explore shelves/cards for a [HubHomeMood] chip so switching
     * moods on Hub Home feels instant while dedicated mood feeds load in the background.
     */
    fun matchMoodShelves(
        mood: HubHomeMood,
        homeState: DualHomeState,
        exploreState: DualExploreState,
    ): List<DualRecSection> {
        if (mood == HubHomeMood.ALL) return emptyList()
        val pool = (
            homeState.spotifySections +
                homeState.ytmShelves +
                exploreState.exploreShelves +
                exploreState.spotifyExploreShelves
            )
            .distinctBy { it.service to it.stableKey.lowercase() }

        val out = ArrayList<DualRecSection>()
        for (sec in pool) {
            if (isPodcastShelfTitle(sec.title)) continue
            val secTitleMatch = mood.keywords.any { kw -> kw in sec.title.lowercase() }
            if (secTitleMatch && (sec.cards.isNotEmpty() || sec.tracks.isNotEmpty() || sec.videos.isNotEmpty())) {
                out += sec
                continue
            }
            val matchingCards = sec.cards.filter { c ->
                val text = "${c.title} ${c.subtitle}".lowercase()
                mood.keywords.any { kw -> kw in text }
            }
            if (matchingCards.size >= 2) {
                out += sec.copy(
                    id = "mood-${mood.id}-${sec.id}",
                    cards = matchingCards,
                    tracks = emptyList(),
                    videos = emptyList(),
                    layoutKind = ShelfLayoutKind.CARDS,
                )
            }
        }
        return out.take(10)
    }

    /**
     * Selects up to [maxRows] alternating Spotify <-> YouTube Music shelves for Hub Explore below "Клипы и лайвы",
     * excluding shelves already shown in Hub «Сегодня» ([excludedShelves]) and personal Home bubble shelves,
     * preferring rich shelves (`>= 3` items) and non-redundant titles while preserving sparse shelves when total available content is small.
     */
    fun selectExploreShelves(
        spotifyShelves: List<DualRecSection>,
        ytmShelves: List<DualRecSection>,
        maxRows: Int = 6,
        excludedShelves: List<DualRecSection> = emptyList(),
    ): List<DualRecSection> {
        if (maxRows <= 0) return emptyList()

        val excludedKeys = excludedShelves.mapTo(HashSet(excludedShelves.size)) {
            it.service to it.stableKey.trim().lowercase()
        }
        val excludedTitles = excludedShelves.mapNotNullTo(HashSet(excludedShelves.size)) { sec ->
            normalizeShelfTitle(sec.title).takeIf { it.isNotBlank() }?.let { sec.service to it }
        }

        fun dedupeServiceShelves(shelves: List<DualRecSection>): List<DualRecSection> {
            val seen = HashSet<String>()
            return shelves.filter { sec ->
                if (sec.itemCount() == 0) return@filter false
                if (isPodcastShelfTitle(sec.title) || isPersonalBubbleExploreShelf(sec.title, sec.id)) return@filter false
                if ((sec.service to sec.stableKey.trim().lowercase()) in excludedKeys) return@filter false
                val norm = normalizeShelfTitle(sec.title)
                if (norm.isNotBlank() && (sec.service to norm) in excludedTitles) return@filter false
                val key = if (norm.isNotBlank()) norm else sec.stableKey.lowercase()
                seen.add(key)
            }
        }

        val spClean = dedupeServiceShelves(spotifyShelves)
        val ytClean = dedupeServiceShelves(ytmShelves)

        val ytNonRedundant = ytClean.filterNot { isRedundantTopExploreCategory(it.title) }
        val ytRedundant = ytClean.filter { isRedundantTopExploreCategory(it.title) }
        val ytOrdered = ytNonRedundant + ytRedundant

        val spRich = spClean.filter { it.itemCount() >= MIN_TODAY_ITEMS }
        val ytRich = ytOrdered.filter { it.itemCount() >= MIN_TODAY_ITEMS }
        val richOut = interleaveShelves(spRich, ytRich, maxRows)
        if (richOut.size >= minOf(4, maxRows)) return richOut

        val used = richOut.mapTo(HashSet()) { it.service to it.id }
        val spSparse = spClean.filter { (it.service to it.id) !in used }
        val ytSparse = ytOrdered.filter { (it.service to it.id) !in used }
        val sparseNeed = (maxRows - richOut.size).coerceAtLeast(0)
        return (richOut + interleaveShelves(spSparse, ytSparse, sparseNeed)).take(maxRows)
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

    internal fun spotifyPlaylistToDual(p: Playlist, colorArgb: Long = 0xFF1B2430L): DualRecCard {
        val id = p.uri.substringAfterLast(':')
        return DualRecCard(
            id = id,
            uri = p.uri,
            title = p.name,
            subtitle = p.owner?.takeIf { it.isNotBlank() } ?: "Spotify",
            coverUri = bestCover(p.images),
            service = ServiceSource.SPOTIFY,
            kind = MediaKind.PLAYLIST,
            artist = p.owner.orEmpty(),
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
        val cover = t.bestCoverUrl()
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

    internal fun mergeDualCardsPreferringCover(cards: List<DualRecCard>): List<DualRecCard> {
        if (cards.size <= 1) return cards
        val merged = LinkedHashMap<String, DualRecCard>(cards.size)
        cards.forEach { card ->
            val key = card.uri.ifBlank { card.id }
            val prev = merged[key]
            if (prev == null) {
                merged[key] = card
            } else if ((prev.coverUri.isBlank() || isPlaceholderReleaseRadarCover(prev.coverUri)) &&
                !isPlaceholderReleaseRadarCover(card.coverUri)
            ) {
                merged[key] = prev.copy(
                    coverUri = card.coverUri,
                    subtitle = prev.subtitle.ifBlank { card.subtitle },
                )
            }
        }
        return merged.values.toList()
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
            val cards = mergeDualCardsPreferringCover(
                shelf.items
                    .filter { it.kind != MediaKind.SHOW && it.kind != MediaKind.EPISODE }
                    .mapIndexedNotNull { i, item ->
                        cardToDual(item, spPalette[(sIdx + i) % spPalette.size], includeArtists = true)
                    }
                    .filterNot { excludePersonalHistory && it.uri.contains(":collection") },
            )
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
                    cards = mergeDualCardsPreferringCover(prev.cards + cards),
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
        val uniqueSpotlights = mergeDualCardsPreferringCover(spotlightCards)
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
                cards = mergeDualCardsPreferringCover(prev.cards + sec.cards),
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

    internal fun DualRecSection.itemCount(): Int {
        val uniqueMedia = HashSet<String>(cards.size + tracks.size)
        cards.forEach { c ->
            val key = c.uri.ifBlank { c.id }
            if (key.isNotBlank()) uniqueMedia += key
        }
        tracks.forEach { t ->
            val key = t.uri.ifBlank { t.id }
            if (key.isNotBlank()) uniqueMedia += key
        }
        val uniqueVideos = videos.mapTo(HashSet(videos.size)) { it.videoId }
        return uniqueMedia.size + uniqueVideos.size
    }

    internal fun isDailyDiscoveriesTitle(title: String): Boolean {
        val t = normalizeShelfTitle(title)
        return t == "находки дня" || t == "daily discoveries" || t == "today's biggest hits"
    }

    internal fun stripMainRecommendationsFromDailyDiscoveries(
        section: DualRecSection,
        mainRecommendations: List<DualRecCard>,
    ): DualRecSection {
        if (section.service != ServiceSource.YTM || mainRecommendations.isEmpty() || !isDailyDiscoveriesTitle(section.title)) {
            return section
        }
        val ytMainRecs = mainRecommendations.filter { it.service == ServiceSource.YTM }
        if (ytMainRecs.isEmpty()) return section
        val mainUris = ytMainRecs.mapNotNullTo(HashSet()) { it.uri.takeIf(String::isNotBlank) }
        val hasMainForYou = ytMainRecs.any {
            val t = normalizeShelfTitle(it.title)
            "рекомендации для вас" in t || "discover mix" in t || "микс открытий" in t
        }
        val filteredCards = section.cards.filterNot { card ->
            val inMainUris = card.uri.isNotBlank() && card.uri in mainUris
            val isForYouDup = hasMainForYou && card.kind == MediaKind.PLAYLIST && run {
                val t = normalizeShelfTitle(card.title)
                t == "рекомендации для вас" || t == "discover mix" || t == "микс открытий"
            }
            inMainUris || isForYouDup
        }
        if (filteredCards.size == section.cards.size) return section
        val nextLayout = if (
            section.layoutKind == ShelfLayoutKind.MIXED &&
            section.videos.isEmpty() &&
            filteredCards.isNotEmpty() &&
            section.tracks.all { tr -> filteredCards.any { c -> c.uri == tr.uri } }
        ) {
            ShelfLayoutKind.CARDS
        } else {
            section.layoutKind
        }
        return section.copy(cards = filteredCards, layoutKind = nextLayout)
    }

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
     * Rotates the category set deterministically by [epochDay] (3-day slot `toEpochDay() / 3L` in [DualHomeRepository])
     * while refreshing inner shelf contents on each [HomeFeed.loadHome] cycle (`FRESH_MS = 3 min`), backfilling deficits
     * strictly with `>= 3`-item shelves and deduplicating pins by both `(service, stableKey)` and `(service, normalizedTitle)`.
     */
    fun selectDailyTodayShelves(
        spotifySections: List<DualRecSection>,
        ytmSections: List<DualRecSection>,
        pinnedKeys: Set<String>,
        epochDay: Long,
        maxRows: Int = 10,
        pinnedRefs: Collection<PinnedShelfRef> = emptyList(),
        mainRecommendations: List<DualRecCard> = emptyList(),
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
        val sanitizedYtm = if (mainRecommendations.isEmpty()) {
            ytmSections
        } else {
            ytmSections.map { stripMainRecommendationsFromDailyDiscoveries(it, mainRecommendations) }
        }
        val (ytTopRaw, ytDeepRaw) = prepareRichPools(sanitizedYtm) { sec ->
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
    private val localEpochDay: () -> Long = { java.time.LocalDate.now().toEpochDay() },
    private val profileIdProvider: () -> String = {
        accounts().let { "${it.spotifyConnected}:${it.spotifyUser.orEmpty()}|${it.ytmConnected}:${it.ytmUser.orEmpty()}" }
    },
    private val dailyCategoryCache: DailyCategoryCachePort =
        if (com.music.spotui.di.Graph.isInitialized) PrefsDailyCategoryCache else InMemoryDailyCategoryCache(),
    private val ytmSessionEpoch: () -> Long = { 0L },
    private val spotifyHomeCache: SpotifyHomeCachePort =
        if (com.music.spotui.di.Graph.isInitialized) PrefsSpotifyHomeCache else InMemorySpotifyHomeCache(),
    private val ytmHomeCache: YtmHomeCachePort =
        if (com.music.spotui.di.Graph.isInitialized) PrefsYtmHomeCache else InMemoryYtmHomeCache(),
    private val ytmAccountKeyProvider: () -> String? = { null },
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
    private val spotifyRefreshMutex = Mutex()
    private val homeLoadGate = LatestGenerationGate()
    private val exploreLoadGate = LatestGenerationGate()
    private val ytmChipLoadGate = LatestGenerationGate()
    private val ytmHomeMoreGate = LatestGenerationGate()
    private val samplesLoadGate = LatestGenerationGate()
    private val hubMoodLoadGate = LatestGenerationGate()
    private val localYtmEpoch = AtomicLong(0L)
    private val invalidateEpoch = AtomicLong(0L)
    private val exploreWriteLock = Any()
    private val hubMoodCache = ConcurrentHashMap<HubHomeMood, Pair<Long, List<DualRecSection>>>()

    @Volatile private var lastSpotifyProfileId: String? = null
    @Volatile private var lastYtmProfileId: String? = null

    private fun spotifyProfileKey(status: AccountStatus): String {
        if (!status.spotifyConnected) return ""
        val stableId = status.spotifyAccountId?.trim().orEmpty()
        val key = stableId.ifBlank { status.spotifyUser?.trim().orEmpty() }
        return if (key.isNotBlank()) "sp:$key" else "sp:connected-unknown"
    }

    private fun ytmProfileKey(status: AccountStatus): String {
        if (!status.ytmConnected) return ""
        val stable = ytmAccountKeyProvider()?.trim().orEmpty()
        val key = stable.ifBlank { status.ytmUser?.trim().orEmpty() }
        return if (key.isNotBlank()) "yt:$key" else "yt:connected-unknown"
    }

    /**
     * Clears service-specific state when the active profile changes so cached cards from account A
     * are never shown under account B. Hydrates account B's own last-good Spotify cache when present.
     */
    private fun syncProfilesAndHydrateSpotify(status: AccountStatus): String {
        val spKey = spotifyProfileKey(status)
        val ytKey = ytmProfileKey(status)
        val prevSp = lastSpotifyProfileId
        val prevYt = lastYtmProfileId
        if (prevSp != null && prevSp != spKey) {
            clearSpotifyState()
            homeLoadedAt = -1L
        }
        if (prevYt != null && prevYt != ytKey) {
            localYtmEpoch.incrementAndGet()
            clearYtmState()
            homeLoadedAt = -1L
        }
        lastSpotifyProfileId = spKey
        lastYtmProfileId = ytKey

        if (spKey.isNotBlank()) {
            val cur = _homeState.value
            val hasReal = DualHomeMerge.hasRealSpotifyMixCards(cur.mainRecommendations)
            if (!hasReal && cur.spotifySections.isEmpty()) {
                spotifyHomeCache.load(spKey)?.let { cached ->
                    _homeState.update { latest ->
                        val keepYtm = latest.mainRecommendations.filter { it.service != ServiceSource.SPOTIFY }
                        val mergedMain = keepYtm + cached.mainRecommendations
                        latest.copy(
                            spotifyConnected = true,
                            mainRecommendations = mergedMain,
                            spotifyShelf = cached.spotifyShelf.ifEmpty { latest.spotifyShelf },
                            spotifySections = cached.spotifySections.ifEmpty { latest.spotifySections },
                            spotifyMixLoadState = if (DualHomeMerge.hasRealSpotifyMixCards(cached.mainRecommendations)) {
                                SpotifyMixLoadState.READY
                            } else {
                                latest.spotifyMixLoadState
                            },
                            spotifySectionError = null,
                        )
                    }
                }
            }
        }
        if (ytKey.isNotBlank()) {
            val cur = _homeState.value
            if (cur.ytmShelves.isEmpty() && cur.ytmShelf.isEmpty()) {
                ytmHomeCache.load(ytKey)?.let { cached ->
                    _homeState.update { latest ->
                        val keepSp = latest.mainRecommendations.filter { it.service != ServiceSource.YTM }
                        val mergedMain = (cached.mainRecommendations + keepSp).distinctBy { it.uri }
                        val mergedShelves = cached.ytmShelves.ifEmpty { latest.ytmShelves }
                        latest.copy(
                            ytmConnected = true,
                            mainRecommendations = mergedMain,
                            ytmShelf = cached.ytmShelf.ifEmpty { latest.ytmShelf },
                            ytmShelves = mergedShelves,
                            ytmListenAgain = cached.ytmListenAgain.ifEmpty { latest.ytmListenAgain },
                            ytmQuickPicks = cached.ytmQuickPicks.ifEmpty { latest.ytmQuickPicks },
                            ytmVideos = cached.ytmVideos.ifEmpty { latest.ytmVideos },
                            ytmChips = cached.ytmChips.ifEmpty { latest.ytmChips },
                            dailyTodayShelves = DualHomeMerge.selectDailyTodayShelves(
                                spotifySections = latest.spotifySections,
                                ytmSections = mergedShelves,
                                pinnedKeys = pinnedKeys(),
                                epochDay = epochDay(),
                                maxRows = 10,
                                pinnedRefs = pinnedRefs(),
                                mainRecommendations = mergedMain,
                            ),
                        )
                    }
                }
            }
        }
        return spKey
    }

    private fun currentYtmEpoch(): Pair<Long, Long> = localYtmEpoch.get() to ytmSessionEpoch()

    @Volatile private var homeLoadedAt = -1L
    @Volatile private var exploreLoadedAt = -1L
    @Volatile private var samplesLoadedAt = -1L

    private fun likedCountKey(service: ServiceSource): String =
        "${profileIdProvider().ifBlank { "default" }}:${service.name}"

    private fun loadCachedLikedCount(service: ServiceSource): Int? {
        if (!com.music.spotui.di.Graph.isInitialized) return null
        val v = runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences("hub_liked_counts", android.content.Context.MODE_PRIVATE)
                .getInt(likedCountKey(service), -1)
        }.getOrDefault(-1)
        return v.takeIf { it >= 0 }
    }

    private fun saveCachedLikedCount(service: ServiceSource, count: Int) {
        if (count < 0 || !com.music.spotui.di.Graph.isInitialized) return
        runCatching {
            com.music.spotui.di.Graph.app
                .getSharedPreferences("hub_liked_counts", android.content.Context.MODE_PRIVATE)
                .edit()
                .putInt(likedCountKey(service), count)
                .apply()
        }
    }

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
        ytmHomeMoreGate.next()
        _homeState.update {
            it.copy(
                ytmActiveChipParams = null,
                ytmChipLoading = false,
                ytmLoadingMore = false,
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
        ytmHomeMoreGate.next()
        val startYtmEpoch = currentYtmEpoch()
        _homeState.update { it.copy(ytmActiveChipParams = chipParams, ytmChipLoading = true, ytmLoadingMore = false) }
        try {
            val ytmHome = withContext(ioDispatcher) {
                runCatching { ytm.home(chipParams) }.getOrNull()
            }
            if (!ytmChipLoadGate.isLatest(requestToken) || currentYtmEpoch() != startYtmEpoch) return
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
                        ytmConnected = true,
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
            if (ytmChipLoadGate.isLatest(requestToken) && currentYtmEpoch() == startYtmEpoch && _homeState.value.ytmChipLoading) {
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
        val (spProfileKey, ytProfileKey) = withContext(ioDispatcher) {
            val spKey = syncProfilesAndHydrateSpotify(status)
            val ytKey = ytmProfileKey(status)
            val cachedSpCount = loadCachedLikedCount(ServiceSource.SPOTIFY)
            val cachedYtCount = loadCachedLikedCount(ServiceSource.YTM)
            val cur = _homeState.value
            if ((spConnected && cur.spotifyLikedCount == null && cachedSpCount != null) ||
                (ytConnected && cur.ytmLikedCount == null && cachedYtCount != null)
            ) {
                _homeState.update { c ->
                    c.copy(
                        spotifyLikedCount = if (spConnected) (c.spotifyLikedCount ?: cachedSpCount) else null,
                        ytmLikedCount = if (ytConnected) (c.ytmLikedCount ?: cachedYtCount) else null,
                    )
                }
            }
            spKey to ytKey
        }
        val current = _homeState.value
        val stale = homeLoadedAt < 0L || clockMs() - homeLoadedAt > FRESH_MS
        val connectedReady = (!spConnected || (current.spotifySections.isNotEmpty() && DualHomeMerge.hasRealSpotifyMixCards(current.mainRecommendations))) &&
            (!ytConnected || current.ytmShelves.isNotEmpty())
        if (!force && !stale && connectedReady && current.mainRecommendations.isNotEmpty() &&
            current.spotifyConnected == spConnected && current.ytmConnected == ytConnected
        ) {
            return
        }

        val requestToken = homeLoadGate.next()
        ytmHomeMoreGate.next()
        val startInvalidateEpoch = invalidateEpoch.get()
        val startYtmEpoch = currentYtmEpoch()
        val startYtmMoreToken = ytmHomeMoreGate.current()
        val cachedGoodSpForProfile = withContext(ioDispatcher) {
            if (spConnected) spotifyHomeCache.load(spProfileKey) else null
        }
        val prevGoodSpRecs = (current.mainRecommendations + cachedGoodSpForProfile?.mainRecommendations.orEmpty())
            .filter { it.service == ServiceSource.SPOTIFY && !DualHomeMerge.isSyntheticSpotifyFallback(it) }
        val prevHasRealSp = prevGoodSpRecs.isNotEmpty()
        _homeState.update {
            it.copy(
                loading = true,
                spotifyConnected = spConnected,
                ytmConnected = ytConnected,
                spotifyMixLoadState = when {
                    !spConnected -> SpotifyMixLoadState.IDLE
                    prevHasRealSp -> SpotifyMixLoadState.READY
                    else -> SpotifyMixLoadState.LOADING
                },
                spotifySectionError = null,
            )
        }

        try {
            withContext(ioDispatcher) {
                var ytmDoneReady = !ytConnected
                var spDoneReady = !spConnected
                coroutineScope {
                    // Task A: Independent YTM home (Page-1 + continuations + likedCount + cache save).
                    if (ytConnected) {
                        launch {
                            val ytmFirstDef = async { runCatching { ytm.home(null) }.getOrNull() }
                            val ytmMixedForYouDef = async { runCatching { ytm.mixedForYou() }.getOrNull() }
                            val ytmLikedCountDef = async { runCatching { ytm.likedCount() }.getOrNull() }

                            val ytmFirstPage = ytmFirstDef.await()
                            val ytmMixedShelf = ytmMixedForYouDef.await()
                            if (ytmFirstPage != null && homeLoadGate.isLatest(requestToken) &&
                                currentYtmEpoch() == startYtmEpoch && lastYtmProfileId == ytProfileKey
                            ) {
                                val p1Raw = mergeYtmMixedShelf(ytmFirstPage.shelves, ytmMixedShelf)
                                val p1Sections = DualHomeMerge.mergeYtmShelves(
                                    DualHomeMerge.buildYtmSections(p1Raw).mapIndexed { idx, sec ->
                                        if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec
                                    },
                                    emptyList(),
                                )
                                if (p1Sections.isNotEmpty()) {
                                    val p1ListenAgain = DualHomeMerge.buildListenAgainCards(p1Raw)
                                    val p1QuickPicks = ytmFirstPage.quickPicks.map(DualHomeMerge::ytmTrackToDual)
                                    val p1Videos = ytmFirstPage.videos.map { v ->
                                        VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                                    }
                                    val p1Cards = p1Raw.flatMapIndexed { sIdx, s ->
                                        s.items.mapIndexedNotNull { i, item ->
                                            val color = DualHomeMerge.ytPalette[(sIdx + i) % DualHomeMerge.ytPalette.size]
                                            when (item) {
                                                is YtmParse.Item.PlaylistItem -> DualHomeMerge.ytmPlaylistToDual(item.playlist, color)
                                                is YtmParse.Item.AlbumItem -> DualHomeMerge.ytmAlbumToDual(item.album, color)
                                                else -> null
                                            }
                                        }
                                    }.distinctBy { it.uri }
                                    val p1YtmOnlyMain = DualHomeMerge.buildMainRecommendations(false, true, emptyList(), p1Cards)
                                    val p1MainUris = p1YtmOnlyMain.mapTo(HashSet()) { it.uri }
                                    val p1Shelf = p1Cards.filter { it.uri !in p1MainUris }.ifEmpty { p1Cards }
                                    _homeState.update { latestCur ->
                                        if (currentYtmEpoch() != startYtmEpoch || lastYtmProfileId != ytProfileKey) return@update latestCur
                                        val keepSpMain = latestCur.mainRecommendations.filter { it.service == ServiceSource.SPOTIFY }
                                        val mergedMain = p1YtmOnlyMain + keepSpMain
                                        val mergedShelves = if (latestCur.ytmShelves.size > p1Sections.size) {
                                            DualHomeMerge.mergeYtmShelves(p1Sections, latestCur.ytmShelves)
                                        } else {
                                            p1Sections
                                        }
                                        val dailyToday = DualHomeMerge.selectDailyTodayShelves(
                                            spotifySections = latestCur.spotifySections,
                                            ytmSections = mergedShelves,
                                            pinnedKeys = pinnedKeys(),
                                            epochDay = epochDay(),
                                            maxRows = 10,
                                            pinnedRefs = pinnedRefs(),
                                            mainRecommendations = mergedMain,
                                        )
                                        latestCur.copy(
                                            loading = false,
                                            ytmConnected = true,
                                            mainRecommendations = mergedMain,
                                            ytmShelf = p1Shelf,
                                            ytmShelves = mergedShelves,
                                            ytmListenAgain = p1ListenAgain,
                                            ytmContinuation = if (ytmHomeMoreGate.current() == startYtmMoreToken) ytmFirstPage.continuation else latestCur.ytmContinuation,
                                            ytmChips = ytmFirstPage.chips.ifEmpty { latestCur.ytmChips },
                                            ytmQuickPicks = p1QuickPicks,
                                            ytmVideos = p1Videos,
                                            dailyTodayShelves = dailyToday,
                                        )
                                    }
                                    if (ytProfileKey.isNotBlank()) {
                                        ytmHomeCache.save(
                                            PersistedYtmHomeCache(
                                                profileId = ytProfileKey,
                                                mainRecommendations = p1YtmOnlyMain,
                                                ytmShelf = p1Shelf,
                                                ytmShelves = p1Sections,
                                                ytmListenAgain = p1ListenAgain,
                                                ytmQuickPicks = p1QuickPicks,
                                                ytmVideos = p1Videos,
                                                ytmChips = ytmFirstPage.chips,
                                                savedAtMs = clockMs(),
                                            ),
                                        )
                                    }
                                }
                            }

                            val ytmBundle = if (ytmFirstPage != null) {
                                runCatching {
                                    val contShelves = ArrayList<YtmParse.YtmShelf>()
                                    var videos = ytmFirstPage.videos
                                    var nextToken = ytmFirstPage.continuation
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
                                        firstPage = ytmFirstPage,
                                        continuationShelves = contShelves,
                                        allVideos = videos,
                                        nextContinuation = nextToken,
                                    )
                                }.getOrNull()
                            } else null
                            val ytmLikedCount = ytmLikedCountDef.await()
                            if (!homeLoadGate.isLatest(requestToken) || currentYtmEpoch() != startYtmEpoch || lastYtmProfileId != ytProfileKey) {
                                return@launch
                            }
                            val ytmPartialLiked = ytmLikedCount?.also { saveCachedLikedCount(ServiceSource.YTM, it) }
                            val ytmFirstRaw = mergeYtmMixedShelf(ytmBundle?.firstPage?.shelves ?: ytmFirstPage?.shelves.orEmpty(), ytmMixedShelf)
                            val ytmContRaw = ytmBundle?.continuationShelves.orEmpty()
                            val ytmRawShelves = ytmFirstRaw + ytmContRaw
                            val ytmFirstSections = DualHomeMerge.buildYtmSections(ytmFirstRaw)
                                .mapIndexed { idx, sec -> if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec }
                            val ytmContSections = DualHomeMerge.buildYtmSections(ytmContRaw).map { it.copy(isDeep = true) }
                            val freshYtmSections = DualHomeMerge.mergeYtmShelves(ytmFirstSections, ytmContSections)
                            val ytmListenAgain = DualHomeMerge.buildListenAgainCards(ytmRawShelves)
                            val quickPicks = (ytmBundle?.firstPage ?: ytmFirstPage)?.quickPicks.orEmpty().map(DualHomeMerge::ytmTrackToDual)
                            val ytmVideos = (ytmBundle?.allVideos ?: ytmFirstPage?.videos.orEmpty()).map { v ->
                                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                            }
                            val ytCards = ytmRawShelves.flatMapIndexed { sIdx, s ->
                                s.items.mapIndexedNotNull { i, item ->
                                    val color = DualHomeMerge.ytPalette[(sIdx + i) % DualHomeMerge.ytPalette.size]
                                    when (item) {
                                        is YtmParse.Item.PlaylistItem -> DualHomeMerge.ytmPlaylistToDual(item.playlist, color)
                                        is YtmParse.Item.AlbumItem -> DualHomeMerge.ytmAlbumToDual(item.album, color)
                                        else -> null
                                    }
                                }
                            }.distinctBy { it.uri }

                            val ytmFinalShelves = freshYtmSections.ifEmpty { _homeState.value.ytmShelves }
                            ytmDoneReady = ytmFinalShelves.isNotEmpty()
                            val ytmMoreChanged = ytmHomeMoreGate.current() != startYtmMoreToken
                            var dailyForExplore: List<DualRecSection> = emptyList()
                            _homeState.update { latestCur ->
                                if (currentYtmEpoch() != startYtmEpoch || lastYtmProfileId != ytProfileKey) return@update latestCur
                                val keepSpMain = latestCur.mainRecommendations.filter { it.service == ServiceSource.SPOTIFY }
                                val ytmMainOnly = if (ytCards.isNotEmpty()) {
                                    DualHomeMerge.buildMainRecommendations(false, true, emptyList(), ytCards)
                                } else {
                                    latestCur.mainRecommendations.filter { it.service == ServiceSource.YTM }
                                }
                                val mergedMain = ytmMainOnly + keepSpMain
                                val mainUris = mergedMain.mapTo(HashSet()) { it.uri }
                                val ytmShelfNext = if (ytCards.isNotEmpty()) ytCards.filter { it.uri !in mainUris }.ifEmpty { ytCards } else latestCur.ytmShelf
                                val mergedShelves = if (ytmMoreChanged && latestCur.ytmShelves.size > freshYtmSections.size) {
                                    DualHomeMerge.mergeYtmShelves(freshYtmSections, latestCur.ytmShelves)
                                } else {
                                    freshYtmSections.ifEmpty { latestCur.ytmShelves }
                                }
                                val dailyToday = DualHomeMerge.selectDailyTodayShelves(
                                    spotifySections = latestCur.spotifySections,
                                    ytmSections = mergedShelves,
                                    pinnedKeys = pinnedKeys(),
                                    epochDay = epochDay(),
                                    maxRows = 10,
                                    pinnedRefs = pinnedRefs(),
                                    mainRecommendations = mergedMain,
                                )
                                dailyForExplore = dailyToday
                                latestCur.copy(
                                    loading = false,
                                    ytmConnected = true,
                                    ytmLikedCount = ytmPartialLiked ?: latestCur.ytmLikedCount ?: loadCachedLikedCount(ServiceSource.YTM),
                                    mainRecommendations = mergedMain,
                                    ytmShelf = ytmShelfNext,
                                    ytmShelves = mergedShelves,
                                    ytmListenAgain = ytmListenAgain.ifEmpty { latestCur.ytmListenAgain },
                                    ytmQuickPicks = quickPicks.ifEmpty { latestCur.ytmQuickPicks },
                                    ytmVideos = ytmVideos.ifEmpty { latestCur.ytmVideos },
                                    ytmChips = (ytmBundle?.firstPage ?: ytmFirstPage)?.chips?.ifEmpty { latestCur.ytmChips } ?: latestCur.ytmChips,
                                    ytmContinuation = if (!ytmMoreChanged && freshYtmSections.isNotEmpty()) ytmBundle?.nextContinuation else latestCur.ytmContinuation,
                                    ytmLoadingMore = if (ytmMoreChanged) latestCur.ytmLoadingMore else false,
                                    dailyTodayShelves = dailyToday,
                                )
                            }
                            if (ytProfileKey.isNotBlank() && freshYtmSections.isNotEmpty()) {
                                val snapshot = _homeState.value
                                ytmHomeCache.save(
                                    PersistedYtmHomeCache(
                                        profileId = ytProfileKey,
                                        mainRecommendations = snapshot.mainRecommendations.filter { it.service == ServiceSource.YTM },
                                        ytmShelf = snapshot.ytmShelf,
                                        ytmShelves = freshYtmSections,
                                        ytmListenAgain = ytmListenAgain,
                                        ytmQuickPicks = quickPicks,
                                        ytmVideos = ytmVideos,
                                        ytmChips = (ytmBundle?.firstPage ?: ytmFirstPage)?.chips.orEmpty(),
                                        savedAtMs = clockMs(),
                                    ),
                                )
                            }
                            updateExploreExcludedShelves(requestToken, startInvalidateEpoch, dailyForExplore)
                        }
                    }

                    // Task B: Independent YTM history slice.
                    if (ytConnected) {
                        launch {
                            val ytmHistory = runCatching { ytm.history(20) }.getOrDefault(emptyList())
                            if (ytmHistory.isEmpty() || !homeLoadGate.isLatest(requestToken) ||
                                currentYtmEpoch() != startYtmEpoch || lastYtmProfileId != ytProfileKey
                            ) {
                                return@launch
                            }
                            val (partialRecents, partialLast) = mergeRecents(emptyList(), ytmHistory)
                            if (partialRecents.isEmpty() && partialLast == null) return@launch
                            _homeState.update { latestCur ->
                                if (currentYtmEpoch() != startYtmEpoch || lastYtmProfileId != ytProfileKey) return@update latestCur
                                val keepSpRecents = latestCur.recentlyPlayed.filter { it.service != ServiceSource.YTM }
                                val nextLast = if (latestCur.lastHistoryTrack?.service == ServiceSource.SPOTIFY) {
                                    latestCur.lastHistoryTrack
                                } else {
                                    partialLast ?: latestCur.lastHistoryTrack
                                }
                                latestCur.copy(
                                    recentlyPlayed = interleaveRecents(keepSpRecents, partialRecents),
                                    lastHistoryTrack = nextLast,
                                )
                            }
                        }
                    }

                    // Task C: Independent Spotify home slice (never blocks or overwrites YTM state).
                    if (spConnected) {
                        launch {
                            val spReady = spotify.isReady || spotify.awaitReady(8_000L)
                            val spBundle = if (spReady) {
                                coroutineScope {
                                    val feedDef = async { runCatching { spotify.homeFeed("", 20) }.getOrNull() }
                                    val mfyDef = async { runCatching { spotify.madeForYouShelves() }.getOrDefault(emptyList()) }
                                    val likedDef = async { runCatching { spotify.likedCount() }.getOrNull() }
                                    val recentsDef = async { runCatching { spotify.recentEntries(20) }.getOrDefault(emptyList()) }
                                    SpotifyFetchBundle(feedDef.await(), mfyDef.await(), likedDef.await(), recentsDef.await())
                                }
                            } else null
                            if (!homeLoadGate.isLatest(requestToken) || lastSpotifyProfileId != spProfileKey) {
                                return@launch
                            }
                            val latest = _homeState.value
                            val spMfySections = if (spBundle != null) {
                                DualHomeMerge.buildSpotifySections(spBundle.madeForYouShelves, excludePersonalHistory = true)
                                    .map { it.copy(isDeep = true) }
                            } else emptyList()
                            val freshSpSections = if (spBundle != null) {
                                val spHomeSections = DualHomeMerge.buildSpotifySections(spBundle.feed?.shelves.orEmpty(), excludePersonalHistory = true)
                                    .mapIndexed { idx, sec ->
                                        if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec
                                    }
                                DualHomeMerge.mergeSpotifySectionLists(spHomeSections, spMfySections)
                            } else emptyList()
                            val fallbackSpSections = latest.spotifySections.ifEmpty { cachedGoodSpForProfile?.spotifySections.orEmpty() }
                            val preserveSp = freshSpSections.isEmpty() && fallbackSpSections.isNotEmpty()
                            val spSections = if (preserveSp) fallbackSpSections else freshSpSections
                            val spCards = DualHomeMerge.mergeDualCardsPreferringCover(spSections.flatMap { it.cards })
                            val freshSpMainOnly = DualHomeMerge.buildMainRecommendations(true, false, spCards, emptyList())
                            val resolvedSpMain = resolveReleaseRadarCard(
                                mainRecs = freshSpMainOnly,
                                spCards = spCards,
                                previousMainRecs = latest.mainRecommendations + prevGoodSpRecs,
                                canQuerySpotify = spBundle != null,
                            )
                            val safeSpMain = DualHomeMerge.preserveLastGoodSpotifyCards(
                                freshMainRecs = resolvedSpMain,
                                previousGoodMainRecs = latest.mainRecommendations + prevGoodSpRecs,
                            )
                            if (!homeLoadGate.isLatest(requestToken) || lastSpotifyProfileId != spProfileKey) return@launch
                            val resolvedSpReleaseCover = safeSpMain.firstOrNull(::isReleaseRadarCard)
                                ?.takeIf { !DualHomeMerge.isPlaceholderReleaseRadarCover(it.coverUri) }
                            val enrichedSpSections = if (resolvedSpReleaseCover != null) {
                                spSections.map { sec ->
                                    val updatedCards = sec.cards.withResolvedCover(resolvedSpReleaseCover)
                                    if (updatedCards == sec.cards) sec else sec.copy(cards = updatedCards)
                                }
                            } else spSections
                            val enrichedSpCards = if (resolvedSpReleaseCover != null) {
                                DualHomeMerge.mergeDualCardsPreferringCover(spCards + resolvedSpReleaseCover)
                            } else spCards
                            val (freshSpRecents, freshSpLast) = mergeRecents(spBundle?.recents.orEmpty(), emptyList())
                            val hasRealSpMixes = DualHomeMerge.hasRealSpotifyMixCards(safeSpMain)
                            spDoneReady = enrichedSpSections.isNotEmpty() && hasRealSpMixes
                            val resolvedSpLikedCount = run {
                                val fallbackLiked = if (lastSpotifyProfileId == spProfileKey && spProfileKey != "sp:connected-unknown") {
                                    runCatching { com.music.spotui.data.api.Api.LikedCache.tracks?.size?.takeIf { it > 0 } }.getOrNull()
                                } else null
                                val liveOrFallback = spBundle?.likedCount ?: _homeState.value.spotifyLikedCount ?: loadCachedLikedCount(ServiceSource.SPOTIFY) ?: fallbackLiked
                                if (spBundle?.likedCount != null) saveCachedLikedCount(ServiceSource.SPOTIFY, spBundle.likedCount)
                                liveOrFallback
                            }
                            var spotifyShelfSaved: List<DualRecCard> = emptyList()
                            var dailyForExplore: List<DualRecSection> = emptyList()
                            _homeState.update { latestCur ->
                                if (lastSpotifyProfileId != spProfileKey) return@update latestCur
                                val keepYtmMain = latestCur.mainRecommendations.filter { it.service == ServiceSource.YTM }
                                val mergedMain = keepYtmMain + safeSpMain
                                val mainUris = mergedMain.mapTo(HashSet()) { it.uri }
                                val spotifyShelfNext = if (preserveSp) {
                                    latestCur.spotifyShelf.withResolvedCover(resolvedSpReleaseCover)
                                } else {
                                    DualHomeMerge.prioritizeSpotifyPersonalMixCards(
                                        mfySections = spMfySections,
                                        allSpCards = enrichedSpCards,
                                        excludedUris = mainUris,
                                    )
                                }
                                spotifyShelfSaved = spotifyShelfNext
                                val keepYtmRecents = latestCur.recentlyPlayed.filter { it.service != ServiceSource.SPOTIFY }
                                val spRecentsToUse = freshSpRecents.ifEmpty {
                                    latestCur.recentlyPlayed.filter { it.service == ServiceSource.SPOTIFY }
                                }
                                val mergedRecents = interleaveRecents(spRecentsToUse, keepYtmRecents)
                                val dailyToday = DualHomeMerge.selectDailyTodayShelves(
                                    spotifySections = enrichedSpSections,
                                    ytmSections = latestCur.ytmShelves,
                                    pinnedKeys = pinnedKeys(),
                                    epochDay = epochDay(),
                                    maxRows = 10,
                                    pinnedRefs = pinnedRefs(),
                                    mainRecommendations = mergedMain,
                                )
                                dailyForExplore = dailyToday
                                latestCur.copy(
                                    loading = false,
                                    spotifyConnected = true,
                                    spotifyLikedCount = resolvedSpLikedCount,
                                    lastHistoryTrack = freshSpLast ?: latestCur.lastHistoryTrack,
                                    mainRecommendations = mergedMain,
                                    spotifyShelf = spotifyShelfNext,
                                    spotifySections = enrichedSpSections,
                                    recentlyPlayed = mergedRecents,
                                    dailyTodayShelves = dailyToday,
                                    spotifyMixLoadState = if (hasRealSpMixes) SpotifyMixLoadState.READY else SpotifyMixLoadState.UNAVAILABLE,
                                    spotifySectionError = when {
                                        hasRealSpMixes -> null
                                        spBundle == null -> "Spotify ещё не готов. Повторите попытку."
                                        else -> "Подборки Spotify временно недоступны."
                                    },
                                )
                            }
                            if (spProfileKey.isNotBlank() && (hasRealSpMixes || enrichedSpSections.isNotEmpty())) {
                                spotifyHomeCache.save(
                                    PersistedSpotifyHomeCache(
                                        profileId = spProfileKey,
                                        mainRecommendations = safeSpMain.filterNot(DualHomeMerge::isSyntheticSpotifyFallback),
                                        spotifyShelf = spotifyShelfSaved,
                                        spotifySections = enrichedSpSections,
                                        savedAtMs = clockMs(),
                                    ),
                                )
                            }
                            updateExploreExcludedShelves(requestToken, startInvalidateEpoch, dailyForExplore)
                        }
                    }
                }
                if (homeLoadGate.isLatest(requestToken) && ytmDoneReady && spDoneReady) {
                    homeLoadedAt = clockMs()
                }
            }
        } finally {
            if (homeLoadGate.isLatest(requestToken) && _homeState.value.loading) {
                _homeState.update { it.copy(loading = false) }
            }
        }
    }

    private fun updateExploreExcludedShelves(
        requestToken: Long,
        startInvalidateEpoch: Long,
        dailyToday: List<DualRecSection>,
    ) {
        if (dailyToday.isEmpty()) return
        synchronized(exploreWriteLock) {
            if (homeLoadGate.isLatest(requestToken) &&
                invalidateEpoch.get() == startInvalidateEpoch &&
                exploreLoadedAt >= 0L &&
                (_exploreState.value.spotifyExploreShelves.isNotEmpty() || _exploreState.value.ytmExploreSections.isNotEmpty())
            ) {
                _exploreState.update { exp ->
                    exp.copy(
                        exploreShelves = DualHomeMerge.selectExploreShelves(
                            spotifyShelves = exp.spotifyExploreShelves,
                            ytmShelves = exp.ytmExploreSections,
                            maxRows = EXPLORE_MAX_ROWS,
                            excludedShelves = dailyToday,
                        ),
                    )
                }
            }
        }
    }

    /**
     * Single-flight targeted refresh for the Spotify section when Spotify's session becomes ready
     * after YTM has already rendered (or when Discover Weekly / Release Radar fell back).
     * Never resets YTM shelves, chips, continuations, or scroll state.
     */
    suspend fun refreshSpotifySectionIfMissing(force: Boolean = false): Boolean = spotifyRefreshMutex.withLock {
        val status = accounts()
        if (!status.spotifyConnected) return@withLock false
        val (spProfileKey, cachedForProfileInitial) = withContext(ioDispatcher) {
            val spKey = syncProfilesAndHydrateSpotify(status)
            spKey to spotifyHomeCache.load(spKey)
        }
        val before = _homeState.value
        val alreadyComplete = DualHomeMerge.hasRealSpotifyMixCards(before.mainRecommendations) &&
            before.spotifySections.isNotEmpty() &&
            before.spotifyMixLoadState == SpotifyMixLoadState.READY
        if (!force && alreadyComplete) return@withLock false

        val startInvalidateEpoch = invalidateEpoch.get()
        val prevGoodSp = (before.mainRecommendations + cachedForProfileInitial?.mainRecommendations.orEmpty())
            .filter { it.service == ServiceSource.SPOTIFY && !DualHomeMerge.isSyntheticSpotifyFallback(it) }
        val prevHasRealSp = prevGoodSp.isNotEmpty()
        _homeState.update { cur ->
            if (!cur.spotifyConnected) cur
            else cur.copy(
                spotifyMixLoadState = if (prevHasRealSp) SpotifyMixLoadState.READY else SpotifyMixLoadState.LOADING,
                spotifySectionError = null,
            )
        }

        val spBundle = withContext(ioDispatcher) {
            val spReady = spotify.isReady || spotify.awaitReady(8_000L)
            if (!spReady) return@withContext null
            coroutineScope {
                val feedDef = async { runCatching { spotify.homeFeed("", 20) }.getOrNull() }
                val mfyDef = async { runCatching { spotify.madeForYouShelves() }.getOrDefault(emptyList()) }
                val likedDef = async { runCatching { spotify.likedCount() }.getOrNull() }
                val recentsDef = async { runCatching { spotify.recentEntries(20) }.getOrDefault(emptyList()) }
                SpotifyFetchBundle(feedDef.await(), mfyDef.await(), likedDef.await(), recentsDef.await())
            }
        }

        if (invalidateEpoch.get() != startInvalidateEpoch || lastSpotifyProfileId != spProfileKey) {
            return@withLock false
        }

        val latest = _homeState.value
        val cachedForProfile = withContext(ioDispatcher) { spotifyHomeCache.load(spProfileKey) }
        if (spBundle == null) {
            val keepReal = DualHomeMerge.hasRealSpotifyMixCards(latest.mainRecommendations) ||
                DualHomeMerge.hasRealSpotifyMixCards(cachedForProfile?.mainRecommendations.orEmpty())
            _homeState.update { cur ->
                if (lastSpotifyProfileId != spProfileKey) cur
                else cur.copy(
                    spotifyMixLoadState = if (keepReal) SpotifyMixLoadState.READY else SpotifyMixLoadState.UNAVAILABLE,
                    spotifySectionError = if (keepReal) null else "Spotify ещё не готов. Повторите попытку.",
                )
            }
            return@withLock false
        }

        val spMfySections = DualHomeMerge.buildSpotifySections(spBundle.madeForYouShelves, excludePersonalHistory = true)
            .map { it.copy(isDeep = true) }
        val spHomeSections = DualHomeMerge.buildSpotifySections(spBundle.feed?.shelves.orEmpty(), excludePersonalHistory = true)
            .mapIndexed { idx, sec ->
                if (idx >= DualHomeMerge.TOP_HOME_SHELF_LIMIT) sec.copy(isDeep = true) else sec
            }
        val freshSpSections = DualHomeMerge.mergeSpotifySectionLists(spHomeSections, spMfySections)
        val fallbackSpSections = latest.spotifySections.ifEmpty { cachedForProfile?.spotifySections.orEmpty() }
        val preserveSp = freshSpSections.isEmpty() && fallbackSpSections.isNotEmpty()
        val spSections = if (preserveSp) fallbackSpSections else freshSpSections
        val spCards = DualHomeMerge.mergeDualCardsPreferringCover(spSections.flatMap { it.cards })

        val existingYtmMain = latest.mainRecommendations.filter { it.service == ServiceSource.YTM }
        val freshSpMainOnly = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = spCards,
            ytmCards = emptyList(),
        )
        val resolvedSpMain = resolveReleaseRadarCard(
            mainRecs = freshSpMainOnly,
            spCards = spCards,
            previousMainRecs = latest.mainRecommendations + prevGoodSp,
            canQuerySpotify = true,
        )
        val safeSpMain = DualHomeMerge.preserveLastGoodSpotifyCards(
            freshMainRecs = resolvedSpMain,
            previousGoodMainRecs = latest.mainRecommendations + prevGoodSp,
        )
        val mergedMainRecs = existingYtmMain + safeSpMain
        val resolvedSpReleaseCover = safeSpMain.firstOrNull(::isReleaseRadarCard)
            ?.takeIf { !DualHomeMerge.isPlaceholderReleaseRadarCover(it.coverUri) }
        val enrichedSpSections = if (resolvedSpReleaseCover != null) {
            spSections.map { sec ->
                val updated = sec.cards.withResolvedCover(resolvedSpReleaseCover)
                if (updated == sec.cards) sec else sec.copy(cards = updated)
            }
        } else {
            spSections
        }
        val enrichedSpCards = if (resolvedSpReleaseCover != null) {
            DualHomeMerge.mergeDualCardsPreferringCover(spCards + resolvedSpReleaseCover)
        } else {
            spCards
        }
        val mainUris = mergedMainRecs.mapTo(HashSet()) { it.uri }
        val spotifyShelf = if (preserveSp) {
            latest.spotifyShelf.withResolvedCover(resolvedSpReleaseCover)
        } else {
            DualHomeMerge.prioritizeSpotifyPersonalMixCards(
                mfySections = spMfySections,
                allSpCards = enrichedSpCards,
                excludedUris = mainUris,
            )
        }
        val (freshSpRecents, freshSpLast) = mergeRecents(spBundle.recents, emptyList())
        val hasRealSpMixes = DualHomeMerge.hasRealSpotifyMixCards(safeSpMain)
        val resolvedSpLikedCount = withContext(ioDispatcher) {
            if (hasRealSpMixes || enrichedSpSections.isNotEmpty()) {
                spotifyHomeCache.save(
                    PersistedSpotifyHomeCache(
                        profileId = spProfileKey,
                        mainRecommendations = safeSpMain.filterNot(DualHomeMerge::isSyntheticSpotifyFallback),
                        spotifyShelf = spotifyShelf,
                        spotifySections = enrichedSpSections,
                        savedAtMs = clockMs(),
                    ),
                )
            }
            val liked = spBundle.likedCount ?: latest.spotifyLikedCount ?: loadCachedLikedCount(ServiceSource.SPOTIFY)
            if (spBundle.likedCount != null) saveCachedLikedCount(ServiceSource.SPOTIFY, spBundle.likedCount)
            liked
        }

        if (invalidateEpoch.get() != startInvalidateEpoch || lastSpotifyProfileId != spProfileKey) {
            return@withLock false
        }

        _homeState.update { cur ->
            if (lastSpotifyProfileId != spProfileKey) return@update cur
            val keepYtmRecents = cur.recentlyPlayed.filter { it.service != ServiceSource.SPOTIFY }
            val spRecentsToUse = freshSpRecents.ifEmpty {
                cur.recentlyPlayed.filter { it.service == ServiceSource.SPOTIFY }
            }
            val mergedRecents = (spRecentsToUse + keepYtmRecents).distinctBy { it.uri }.take(24)
            val dailyToday = DualHomeMerge.selectDailyTodayShelves(
                spotifySections = enrichedSpSections,
                ytmSections = cur.ytmShelves,
                pinnedKeys = pinnedKeys(),
                epochDay = epochDay(),
                maxRows = 10,
                pinnedRefs = pinnedRefs(),
                mainRecommendations = cur.mainRecommendations.filter { it.service == ServiceSource.YTM } + safeSpMain,
            )
            cur.copy(
                spotifyConnected = true,
                spotifyLikedCount = resolvedSpLikedCount,
                lastHistoryTrack = cur.lastHistoryTrack ?: freshSpLast,
                mainRecommendations = cur.mainRecommendations.filter { it.service == ServiceSource.YTM } + safeSpMain,
                spotifyShelf = spotifyShelf,
                spotifySections = enrichedSpSections,
                recentlyPlayed = mergedRecents,
                dailyTodayShelves = dailyToday,
                spotifyMixLoadState = if (hasRealSpMixes) SpotifyMixLoadState.READY else SpotifyMixLoadState.UNAVAILABLE,
                spotifySectionError = if (hasRealSpMixes) null else "Подборки Spotify временно недоступны.",
            )
        }
        hasRealSpMixes
    }

    suspend fun loadMoreYtmHome(forChip: Boolean = false) {
        ytmContinuationMutex.withLock {
            val current = _homeState.value
            val useChip = forChip && !current.ytmActiveChipParams.isNullOrBlank()
            val token = if (useChip) current.ytmChipContinuation else current.ytmContinuation
            if (!accounts().ytmConnected || !current.ytmConnected || current.ytmLoadingMore || token.isNullOrBlank()) return
            val startChipParams = current.ytmActiveChipParams
            val startMood = current.hubActiveMood
            val startHomeToken = homeLoadGate.current()
            val startChipToken = ytmChipLoadGate.current()
            val startMoodToken = hubMoodLoadGate.current()
            val startInvalidateEpoch = invalidateEpoch.get()
            val moreToken = ytmHomeMoreGate.next()
            val startYtmEpoch = currentYtmEpoch()
            fun isStillValid(state: DualHomeState = _homeState.value): Boolean =
                ytmHomeMoreGate.isLatest(moreToken) &&
                    currentYtmEpoch() == startYtmEpoch &&
                    invalidateEpoch.get() == startInvalidateEpoch &&
                    homeLoadGate.isLatest(startHomeToken) &&
                    ytmChipLoadGate.isLatest(startChipToken) &&
                    hubMoodLoadGate.isLatest(startMoodToken) &&
                    state.ytmActiveChipParams == startChipParams &&
                    state.hubActiveMood == startMood

            _homeState.update { it.copy(ytmLoadingMore = true) }

            try {
                val more = withContext(ioDispatcher) {
                    runCatching { ytm.homeMore(token) }.getOrNull()
                }
                if (!isStillValid()) return
                if (more == null) {
                    _homeState.update { latest ->
                        if (isStillValid(latest)) latest.copy(ytmLoadingMore = false) else latest
                    }
                    return
                }
                val newSections = DualHomeMerge.buildYtmSections(more.shelves)
                    .let { built -> if (useChip) built else built.map { it.copy(isDeep = true) } }
                val moreVideos = more.videos.map { v ->
                    VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                }
                if (useChip) {
                    _homeState.update { latest ->
                        if (!isStillValid(latest)) return@update latest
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
                        if (!isStillValid(latest)) return@update latest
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
            } finally {
                if (isStillValid() && _homeState.value.ytmLoadingMore) {
                    _homeState.update { latest ->
                        if (isStillValid(latest) && latest.ytmLoadingMore) latest.copy(ytmLoadingMore = false) else latest
                    }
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
        val spReadyInState = !spConnected ||
            current.spotifyCategories.isNotEmpty() ||
            current.spotifyCharts.isNotEmpty() ||
            current.newReleases.any { it.service == ServiceSource.SPOTIFY } ||
            current.exploreShelves.any { it.service == ServiceSource.SPOTIFY }
        val ytReadyInState = !ytConnected ||
            current.ytmExploreSections.isNotEmpty() ||
            current.ytmCharts.isNotEmpty() ||
            current.videosAndLives.isNotEmpty() ||
            current.newReleases.any { it.service == ServiceSource.YTM }
        if (!force && !stale && spReadyInState && ytReadyInState &&
            (current.newReleases.isNotEmpty() || current.exploreShelves.isNotEmpty()) &&
            current.spotifyConnected == spConnected && current.ytmConnected == ytConnected
        ) {
            return
        }

        val (requestToken, startInvalidateEpoch) = synchronized(exploreWriteLock) {
            val token = exploreLoadGate.next()
            val epoch = invalidateEpoch.get()
            _exploreState.update {
                it.copy(
                    loading = true,
                    spotifyConnected = spConnected,
                    ytmConnected = ytConnected,
                )
            }
            token to epoch
        }
        val startYtmEpoch = currentYtmEpoch()
        val publishMutex = Mutex()
        val prevSpReleases = current.newReleases.filter { it.service == ServiceSource.SPOTIFY }
        val prevSpShelves = current.spotifyExploreShelves
        val prevYtReleases = current.newReleases.filter { it.service == ServiceSource.YTM }
        val prevYtMoodTiles = current.ytmMoods
            .ifEmpty { current.moods.filter { it.browseId != null && it.service != ServiceSource.SPOTIFY } }
            .map { YtmParse.YtmMoodTile(it.title, it.browseId!!, it.params, it.colorArgb) }

        var curSpReleases = if (spConnected) prevSpReleases else emptyList()
        var curSpCharts = if (spConnected) current.spotifyCharts else emptyList()
        var curSpCategories = if (spConnected) current.spotifyCategories else emptyList()
        var curSpShelves = if (spConnected) prevSpShelves else emptyList()
        var curYtReleases = if (ytConnected) prevYtReleases else emptyList()
        var curYtCharts = if (ytConnected) current.ytmCharts else emptyList()
        var curYtVideos = if (ytConnected) current.videosAndLives else emptyList()
        var curYtSections = if (ytConnected) current.ytmExploreSections else emptyList()
        var curYtNavButtons = if (ytConnected) current.ytmNavButtons else emptyList()
        var curYtMoodTiles = if (ytConnected) prevYtMoodTiles else emptyList()
        var spHasData = false
        var ytHasData = false
        var anchoredExploreShelves = emptyList<DualRecSection>()

        fun isExploreRequestValid(): Boolean =
            exploreLoadGate.isLatest(requestToken) &&
                invalidateEpoch.get() == startInvalidateEpoch &&
                (!ytConnected || currentYtmEpoch() == startYtmEpoch)

        fun publishLocked(stillLoading: Boolean, markLoaded: Boolean = false) {
            if (!isExploreRequestValid()) return
            val newReleases = DualHomeMerge.interleaveCards(curSpReleases, curYtReleases)
            val mergedMoods = DualHomeMerge.mergeExploreMoods(
                spotifyCategories = curSpCategories,
                ytmMoods = curYtMoodTiles,
                ytmNavButtons = curYtNavButtons.mapNotNull { nav ->
                    nav.browseId?.let { bid ->
                        YtmParse.YtmMoodTile(nav.title, bid, nav.params, nav.colorArgb)
                    }
                },
                maxItems = EXPLORE_MAX_MOODS,
            )
            val selected = DualHomeMerge.selectExploreShelves(
                spotifyShelves = curSpShelves,
                ytmShelves = curYtSections,
                maxRows = EXPLORE_MAX_ROWS,
                excludedShelves = _homeState.value.dailyTodayShelves,
            )
            // Keep already-published top shelves anchored in place across progressive waves so the UI never jumps.
            val exploreShelves = if (anchoredExploreShelves.isEmpty()) {
                selected
            } else {
                val selectedByKey = selected.associateBy { it.service to it.id }
                val availableKeys = (curSpShelves + curYtSections).mapTo(HashSet()) { it.service to it.id }
                val kept = anchoredExploreShelves.mapNotNull { prev ->
                    val key = prev.service to prev.id
                    selectedByKey[key] ?: if (stillLoading || key in availableKeys) prev else null
                }
                val keptKeys = kept.mapTo(HashSet()) { it.service to it.id }
                val added = selected.filter { (it.service to it.id) !in keptKeys }
                (kept + added).distinctBy { it.service to it.id }.take(EXPLORE_MAX_ROWS)
            }
            if (exploreShelves.isNotEmpty()) {
                anchoredExploreShelves = exploreShelves
            }
            val fullYtMoods = DualHomeMerge.ytmMoodTilesToMoods(curYtMoodTiles)
            val preCatalogState = DualExploreState(
                moods = emptyList(),
                ytmMoods = fullYtMoods,
                ytmNavButtons = curYtNavButtons,
                spotifyCategories = curSpCategories,
            )
            val allCats = DualHomeMerge.allExploreCategories(preCatalogState)
            val isPartial = (spConnected && !spHasData) || (ytConnected && !ytHasData)
            val dailySix = DualHomeMerge.selectDailyExploreCategories(
                catalog = allCats,
                profileId = profileIdProvider(),
                epochDay = localEpochDay(),
                cache = dailyCategoryCache,
                stillLoading = stillLoading,
                isPartialCatalog = isPartial,
            )
            val nextState = DualExploreState(
                loading = stillLoading,
                spotifyConnected = spConnected,
                ytmConnected = ytConnected,
                newReleases = newReleases,
                moods = mergedMoods,
                spotifyCharts = curSpCharts,
                ytmCharts = curYtCharts,
                videosAndLives = curYtVideos,
                ytmExploreSections = curYtSections,
                ytmNavButtons = curYtNavButtons,
                spotifyCategories = curSpCategories,
                exploreShelves = exploreShelves,
                spotifyExploreShelves = curSpShelves,
                ytmMoods = fullYtMoods,
                allCategories = allCats,
                dailySixCategories = dailySix,
                isPartialCatalog = isPartial,
            )
            synchronized(exploreWriteLock) {
                if (!isExploreRequestValid()) return
                if (markLoaded) {
                    exploreLoadedAt = clockMs()
                }
                _exploreState.value = nextState
            }
        }

        try {
            withContext(ioDispatcher) {
                coroutineScope {
                    if (ytConnected) {
                        launch {
                            val ytmExplore = runCatching { ytm.explore() }.getOrNull()
                            if (!isExploreRequestValid()) return@launch
                            val freshYtReleases = ytmExplore?.newReleases.orEmpty().mapIndexed { i, a ->
                                DualHomeMerge.ytmAlbumToDual(a, if (i % 2 == 0) 0xFF2A1820L else 0xFF1E1B2EL)
                            }
                            val freshYtCharts = ytmExplore?.charts.orEmpty().take(20).mapIndexed { i, t ->
                                ChartTrack(i + 1, DualHomeMerge.ytmTrackToDual(t))
                            }
                            val freshYtVideos = ytmExplore?.videos.orEmpty().map { v ->
                                VideoClipItem(v.videoId, v.title, v.subtitle, v.thumbnailUrl, v.durationText.orEmpty(), ServiceSource.YTM)
                            }
                            val freshYtSections = DualHomeMerge.buildYtmSections(ytmExplore?.sections.orEmpty())
                            val freshYtNavButtons = ytmExplore?.navButtons.orEmpty()
                                .filterNot { DualHomeMerge.isExcludedExploreCategory(it.title, it.browseId) }
                                .map { m ->
                                    MoodItem(
                                        title = m.title,
                                        colorArgb = m.stripeColorArgb ?: 0xFF242B3EL,
                                        query = m.title,
                                        browseId = m.browseId,
                                        params = m.params,
                                        service = ServiceSource.YTM,
                                    )
                                }
                            val freshYtMoodTiles = ytmExplore?.moods.orEmpty()
                                .filterNot { DualHomeMerge.isExcludedExploreCategory(it.title, it.browseId) }
                            val hasYt = freshYtReleases.isNotEmpty() || freshYtCharts.isNotEmpty() ||
                                freshYtVideos.isNotEmpty() || freshYtSections.isNotEmpty() ||
                                freshYtMoodTiles.isNotEmpty() || freshYtNavButtons.isNotEmpty()
                            publishMutex.withLock {
                                if (freshYtReleases.isNotEmpty()) curYtReleases = freshYtReleases
                                if (freshYtCharts.isNotEmpty()) curYtCharts = freshYtCharts
                                if (freshYtVideos.isNotEmpty()) curYtVideos = freshYtVideos
                                if (freshYtSections.isNotEmpty()) curYtSections = freshYtSections
                                if (freshYtNavButtons.isNotEmpty()) curYtNavButtons = freshYtNavButtons
                                if (freshYtMoodTiles.isNotEmpty()) curYtMoodTiles = freshYtMoodTiles
                                ytHasData = hasYt
                                if (hasYt) publishLocked(stillLoading = true)
                            }
                        }
                    }

                    if (spConnected) {
                        launch {
                            val spReady = try {
                                spotify.isReady || spotify.awaitReady(8_000L)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Throwable) {
                                false
                            }
                            if (!spReady || !isExploreRequestValid()) return@launch

                            val (whatsNew, newRel, charts, cats) = coroutineScope {
                                val whatsNewDef = async { runCatching { spotify.whatsNewAlbums(20) }.getOrDefault(emptyList()) }
                                val newRelDef = async { runCatching { spotify.newReleases() }.getOrDefault(emptyList()) }
                                val chartsDef = async {
                                    runCatching { spotify.chartTracks(15) }.getOrDefault(emptyList())
                                        .mapIndexed { idx, t -> ChartTrack(idx + 1, spotifyTrackToDual(t)) }
                                }
                                val categoriesDef = async {
                                    runCatching { spotify.categories() }.getOrDefault(emptyList())
                                        .filterNot { DualHomeMerge.isExcludedExploreCategory(it.title, it.uri) }
                                }
                                SpotifyExploreBase(
                                    whatsNew = whatsNewDef.await(),
                                    newReleases = newRelDef.await(),
                                    charts = chartsDef.await(),
                                    categories = categoriesDef.await(),
                                )
                            }

                            if (!isExploreRequestValid()) return@launch
                            val freshSpReleases = buildSpotifyReleaseCards(whatsNew, newRel)
                            val freshSpCategories = DualHomeMerge.buildSpotifyCategoryMoods(cats)
                            val spBaseOk = freshSpReleases.isNotEmpty() || charts.isNotEmpty() || freshSpCategories.isNotEmpty()
                            publishMutex.withLock {
                                if (freshSpReleases.isNotEmpty()) curSpReleases = freshSpReleases
                                if (charts.isNotEmpty()) curSpCharts = charts
                                if (freshSpCategories.isNotEmpty()) curSpCategories = freshSpCategories
                                if (spBaseOk) {
                                    spHasData = true
                                    publishLocked(stillLoading = true)
                                }
                            }

                            val topCats = DualHomeMerge.pickTopSpotifyExploreCategories(cats, limit = EXPLORE_SPOTIFY_CATEGORIES_LIMIT)
                            if (topCats.isNotEmpty()) {
                                val orderedPages = AtomicReferenceArray<Pair<Category, BrowsePage>?>(topCats.size)
                                val completed = AtomicInteger(0)
                                coroutineScope {
                                    topCats.forEachIndexed { idx, cat ->
                                        launch {
                                            val page = runCatching { spotify.categoryPage(cat.uri) }
                                                .getOrNull()
                                                ?.takeIf { it.shelves.isNotEmpty() }
                                                ?.let { cat to it }
                                            orderedPages.set(idx, page)
                                            val done = completed.incrementAndGet()
                                            if (done % EXPLORE_PROGRESSIVE_WAVE == 0 && done < topCats.size) {
                                                val partialPages = (0 until orderedPages.length()).mapNotNull { orderedPages.get(it) }
                                                val partialShelves = DualHomeMerge.buildSpotifyExploreCategoryShelves(partialPages)
                                                if (partialShelves.isNotEmpty()) {
                                                    publishMutex.withLock {
                                                        curSpShelves = partialShelves
                                                        spHasData = true
                                                        publishLocked(stillLoading = true)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                val finalPages = (0 until orderedPages.length()).mapNotNull { orderedPages.get(it) }
                                val freshSpShelves = DualHomeMerge.buildSpotifyExploreCategoryShelves(finalPages)
                                if (freshSpShelves.isNotEmpty()) {
                                    publishMutex.withLock {
                                        curSpShelves = freshSpShelves
                                        spHasData = true
                                        publishLocked(stillLoading = true)
                                    }
                                }
                            }
                        }
                    }
                }

                publishMutex.withLock {
                    if (!isExploreRequestValid()) return@withLock
                    val spDataOk = !spConnected || spHasData
                    val ytDataOk = !ytConnected || ytHasData
                    publishLocked(stillLoading = false, markLoaded = spDataOk && ytDataOk)
                }
            }
        } finally {
            synchronized(exploreWriteLock) {
                if (isExploreRequestValid() && _exploreState.value.loading) {
                    _exploreState.update { it.copy(loading = false) }
                }
            }
        }
    }

    suspend fun loadSamples(force: Boolean = false) {
        if (!accounts().ytmConnected) return
        samplesMutex.withLock {
            if (!accounts().ytmConnected) return
            val current = _samplesState.value
            val stale = samplesLoadedAt < 0L || clockMs() - samplesLoadedAt > FRESH_MS
            if (!force && !stale && current.items.isNotEmpty()) return
            val samplesToken = samplesLoadGate.next()
            val startYtmEpoch = currentYtmEpoch()
            _samplesState.value = current.copy(loading = true)
            try {
                val page = withContext(ioDispatcher) {
                    runCatching { ytm.samples() }.getOrNull()
                }
                if (!samplesLoadGate.isLatest(samplesToken) || currentYtmEpoch() != startYtmEpoch) return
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
            } finally {
                if (samplesLoadGate.isLatest(samplesToken) && currentYtmEpoch() == startYtmEpoch && _samplesState.value.loading) {
                    _samplesState.value = _samplesState.value.copy(loading = false)
                }
            }
        }
    }

    suspend fun loadMoreSamples() {
        if (!accounts().ytmConnected) return
        samplesMutex.withLock {
            if (!accounts().ytmConnected) return
            val current = _samplesState.value
            val token = current.continuation
            if (current.loadingMore || token.isNullOrBlank()) return
            val samplesToken = samplesLoadGate.next()
            val startYtmEpoch = currentYtmEpoch()
            _samplesState.value = current.copy(loadingMore = true)
            try {
                val page = withContext(ioDispatcher) {
                    runCatching { ytm.samples(token) }.getOrNull()
                }
                if (!samplesLoadGate.isLatest(samplesToken) || currentYtmEpoch() != startYtmEpoch) return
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
            } finally {
                if (samplesLoadGate.isLatest(samplesToken) && currentYtmEpoch() == startYtmEpoch && _samplesState.value.loadingMore) {
                    _samplesState.value = _samplesState.value.copy(loadingMore = false)
                }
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
                DualHomeMerge.stripMainRecommendationsFromDailyDiscoveries(resolved, state.mainRecommendations)
                    .takeIf { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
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
            mainRecommendations = state.mainRecommendations,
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
            .map { DualHomeMerge.stripMainRecommendationsFromDailyDiscoveries(it, state.mainRecommendations) }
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

    private fun isReleaseRadarCard(card: DualRecCard): Boolean {
        if (card.service != ServiceSource.SPOTIFY) return false
        val uri = card.uri.lowercase()
        val title = card.title.lowercase()
        val isDiscoverWeeklyUri = ":37i9dqzevxc" in uri
        if (isDiscoverWeeklyUri) return false
        return ":37i9dqzevx" in uri ||
            "радар новинок" in title ||
            "release radar" in title ||
            "новинки недели" in title
    }

    private fun List<DualRecCard>.withResolvedCover(resolved: DualRecCard?): List<DualRecCard> =
        if (resolved == null) this
        else map { c ->
            if (c.uri == resolved.uri && DualHomeMerge.isPlaceholderReleaseRadarCover(c.coverUri)) {
                c.copy(coverUri = resolved.coverUri)
            } else {
                c
            }
        }

    private suspend fun resolveReleaseRadarCard(
        mainRecs: List<DualRecCard>,
        spCards: List<DualRecCard>,
        previousMainRecs: List<DualRecCard>,
        canQuerySpotify: Boolean,
    ): List<DualRecCard> {
        val idx = mainRecs.indexOfFirst { isReleaseRadarCard(it) }
        if (idx < 0) return mainRecs
        var target = mainRecs[idx]

        if (canQuerySpotify && (target.id == "sp-release-fallback" || !target.uri.startsWith("spotify:playlist:"))) {
            val found = runCatching { spotify.findReleaseRadarPlaylist() }.getOrNull()
            if (found != null) {
                target = DualHomeMerge.spotifyPlaylistToDual(found, 0xFF171F36L).copy(
                    subtitle = "Spotify · пятница",
                )
            }
        }

        if (DualHomeMerge.isPlaceholderReleaseRadarCover(target.coverUri)) {
            var fallbackNewjamsCover = target.coverUri.takeIf { DualHomeMerge.isNewjamsReleaseRadarUrl(it) }.orEmpty()
            val fromCards = spCards.firstOrNull {
                (it.uri == target.uri || isReleaseRadarCard(it)) && !DualHomeMerge.isPlaceholderReleaseRadarCover(it.coverUri)
            }?.coverUri
            var resolvedCover = fromCards.orEmpty()

            if (DualHomeMerge.isPlaceholderReleaseRadarCover(resolvedCover) && canQuerySpotify && target.uri.startsWith("spotify:playlist:")) {
                val info = runCatching { spotify.playlistInfo(target.uri) }.getOrNull()
                if (info != null) {
                    val infoCover = DualHomeMerge.bestCover(info.images)
                    if (!DualHomeMerge.isPlaceholderReleaseRadarCover(infoCover)) {
                        resolvedCover = infoCover
                    } else {
                        if (fallbackNewjamsCover.isBlank() && DualHomeMerge.isNewjamsReleaseRadarUrl(infoCover)) {
                            fallbackNewjamsCover = infoCover
                        }
                        if (target.title == "Радар новинок" && info.name.isNotBlank()) {
                            target = target.copy(title = info.name)
                        }
                    }
                }
            }

            if (DualHomeMerge.isPlaceholderReleaseRadarCover(resolvedCover) && canQuerySpotify && target.uri.startsWith("spotify:playlist:")) {
                val trackCover = runCatching { spotify.playlistFirstTrackCover(target.uri) }.getOrNull().orEmpty()
                if (!DualHomeMerge.isPlaceholderReleaseRadarCover(trackCover)) {
                    resolvedCover = trackCover
                }
            }

            if (DualHomeMerge.isPlaceholderReleaseRadarCover(resolvedCover)) {
                resolvedCover = previousMainRecs.firstOrNull {
                    (it.uri == target.uri || isReleaseRadarCard(it)) && !DualHomeMerge.isPlaceholderReleaseRadarCover(it.coverUri)
                }?.coverUri.orEmpty()
            }

            if (!DualHomeMerge.isPlaceholderReleaseRadarCover(resolvedCover)) {
                target = target.copy(coverUri = resolvedCover)
            } else if (fallbackNewjamsCover.isNotBlank()) {
                // Keep non-empty newjams-images release-radar URL as fallback rather than blanking it out.
                target = target.copy(coverUri = fallbackNewjamsCover)
            } else if (DualHomeMerge.isPlaceholderReleaseRadarCover(target.coverUri)) {
                target = target.copy(coverUri = "")
            }
        }

        if (target == mainRecs[idx]) return mainRecs
        return mainRecs.toMutableList().apply { set(idx, target) }
    }

    suspend fun selectHubMood(mood: HubHomeMood, force: Boolean = false) {
        if (mood == HubHomeMood.ALL) {
            hubMoodLoadGate.next()
            ytmHomeMoreGate.next()
            _homeState.update {
                it.copy(
                    hubActiveMood = HubHomeMood.ALL,
                    hubMoodLoading = false,
                    ytmLoadingMore = false,
                    hubMoodShelves = emptyList(),
                )
            }
            return
        }

        val now = clockMs()
        val cached = hubMoodCache[mood]
        val instantMatched = DualHomeMerge.matchMoodShelves(mood, _homeState.value, _exploreState.value)
        if (!force && cached != null && now - cached.first <= FRESH_MS && cached.second.isNotEmpty()) {
            hubMoodLoadGate.next()
            ytmHomeMoreGate.next()
            _homeState.update {
                it.copy(
                    hubActiveMood = mood,
                    hubMoodLoading = false,
                    ytmLoadingMore = false,
                    hubMoodShelves = cached.second,
                )
            }
            return
        }

        val token = hubMoodLoadGate.next()
        ytmHomeMoreGate.next()
        val startYtmEpoch = currentYtmEpoch()
        _homeState.update {
            it.copy(
                hubActiveMood = mood,
                hubMoodLoading = true,
                ytmLoadingMore = false,
                hubMoodShelves = instantMatched,
            )
        }

        val status = accounts()
        val spConnected = status.spotifyConnected
        val ytConnected = status.ytmConnected
        try {
            val loaded = withContext(ioDispatcher) {
                coroutineScope {
                    val spDef = if (spConnected) {
                        async {
                            val spReady = spotify.isReady || spotify.awaitReady(4_000L)
                            if (!spReady) return@async emptyList()
                            val catUri = _exploreState.value.spotifyCategories
                                .firstOrNull { c -> mood.keywords.any { kw -> kw in c.title.lowercase() } }
                                ?.spotifyCategoryUri
                                ?: runCatching { spotify.categories() }.getOrDefault(emptyList())
                                    .firstOrNull { c -> mood.keywords.any { kw -> kw in c.title.lowercase() } }
                                    ?.uri
                            val fromCat = if (!catUri.isNullOrBlank()) {
                                val page = runCatching { spotify.categoryPage(catUri) }.getOrNull()
                                DualHomeMerge.buildSpotifySections(page?.shelves.orEmpty(), excludePersonalHistory = true)
                                    .filter { it.cards.isNotEmpty() }
                            } else {
                                emptyList()
                            }
                            if (fromCat.isNotEmpty()) return@async fromCat

                            val playlists = runCatching { spotify.searchPlaylists(mood.searchQuery, 12) }.getOrDefault(emptyList())
                            val cards = playlists
                                .filterNot { DualHomeMerge.isExcludedExploreCategory(it.name, it.uri) }
                                .mapIndexed { i, p -> DualHomeMerge.spotifyPlaylistToDual(p, if (i % 2 == 0) 0xFF1B2430L else 0xFF172621L) }
                            if (cards.isEmpty()) emptyList()
                            else listOf(
                                DualRecSection(
                                    id = "hub-mood-sp-${mood.id}",
                                    title = "${mood.label} · Spotify",
                                    service = ServiceSource.SPOTIFY,
                                    cards = cards,
                                    layoutKind = ShelfLayoutKind.CARDS,
                                ),
                            )
                        }
                    } else null

                    val ytDef = if (ytConnected) {
                        async {
                            val matchingChip = _homeState.value.ytmChips.firstOrNull { chip ->
                                val t = chip.title.lowercase()
                                !chip.params.isNullOrBlank() && mood.ytmChipKeywords.any { kw -> kw in t }
                            }
                            val fromChip = if (matchingChip?.params != null) {
                                val page = runCatching { ytm.home(matchingChip.params) }.getOrNull()
                                DualHomeMerge.buildYtmSections(page?.shelves.orEmpty())
                                    .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
                            } else {
                                emptyList()
                            }
                            if (fromChip.isNotEmpty()) return@async fromChip

                            val playlists = runCatching { ytm.searchPlaylists(mood.searchQuery, 12) }.getOrDefault(emptyList())
                            val cards = playlists
                                .filterNot { DualHomeMerge.isExcludedExploreCategory(it.name, it.uri) }
                                .mapIndexed { i, p -> DualHomeMerge.ytmPlaylistToDual(p, if (i % 2 == 0) 0xFF2B1C1BL else 0xFF1F2033L) }
                            if (cards.isEmpty()) emptyList()
                            else listOf(
                                DualRecSection(
                                    id = "hub-mood-ytm-${mood.id}",
                                    title = "${mood.label} · YouTube Music",
                                    service = ServiceSource.YTM,
                                    cards = cards,
                                    layoutKind = ShelfLayoutKind.CARDS,
                                ),
                            )
                        }
                    } else null

                    val spShelves = spDef?.await().orEmpty()
                    val ytShelves = ytDef?.await().orEmpty()
                    val interleaved = DualHomeMerge.interleaveShelves(spShelves, ytShelves, maxRows = 12)
                    val combined = if (instantMatched.isEmpty()) {
                        interleaved
                    } else {
                        val seenIds = instantMatched.mapTo(HashSet()) { it.service to it.id }
                        val seenTitles = instantMatched.mapNotNullTo(HashSet()) { sec ->
                            DualHomeMerge.normalizeShelfTitle(sec.title).takeIf { it.isNotBlank() }?.let { sec.service to it }
                        }
                        val below = interleaved.filter { sec ->
                            val norm = DualHomeMerge.normalizeShelfTitle(sec.title)
                            (sec.service to sec.id) !in seenIds && (norm.isBlank() || (sec.service to norm) !in seenTitles)
                        }
                        instantMatched + below
                    }
                    combined.distinctBy { it.service to it.id }.take(12)
                }
            }
            if (!hubMoodLoadGate.isLatest(token) || (ytConnected && currentYtmEpoch() != startYtmEpoch)) return
            if (loaded.isNotEmpty()) {
                hubMoodCache[mood] = clockMs() to loaded
            }
            _homeState.update { cur ->
                if (cur.hubActiveMood != mood) cur
                else cur.copy(
                    hubMoodLoading = false,
                    hubMoodShelves = loaded.ifEmpty { instantMatched },
                )
            }
        } finally {
            if (hubMoodLoadGate.isLatest(token) && _homeState.value.hubMoodLoading) {
                _homeState.update { it.copy(hubMoodLoading = false) }
            }
        }
    }

    private fun clearYtmState() {
        _homeState.update { cur ->
            cur.copy(
                loading = false,
                ytmConnected = false,
                ytmLikedCount = null,
                lastHistoryTrack = cur.lastHistoryTrack?.takeIf { it.service != ServiceSource.YTM },
                mainRecommendations = cur.mainRecommendations.filter { it.service != ServiceSource.YTM },
                ytmShelf = emptyList(),
                ytmShelves = emptyList(),
                ytmListenAgain = emptyList(),
                ytmContinuation = null,
                ytmLoadingMore = false,
                recentlyPlayed = cur.recentlyPlayed.filter { it.service != ServiceSource.YTM },
                ytmChips = emptyList(),
                ytmQuickPicks = emptyList(),
                ytmVideos = emptyList(),
                dailyTodayShelves = cur.dailyTodayShelves.filter { it.service != ServiceSource.YTM },
                ytmActiveChipParams = null,
                ytmChipLoading = false,
                ytmChipShelves = emptyList(),
                ytmChipQuickPicks = emptyList(),
                ytmChipListenAgain = emptyList(),
                ytmChipVideos = emptyList(),
                ytmChipContinuation = null,
                hubMoodLoading = false,
                hubMoodShelves = cur.hubMoodShelves.filter { it.service != ServiceSource.YTM },
            )
        }
        _exploreState.update { cur ->
            cur.copy(
                loading = false,
                ytmConnected = false,
                newReleases = cur.newReleases.filter { it.service != ServiceSource.YTM },
                moods = cur.moods.filter { it.service != ServiceSource.YTM },
                ytmCharts = emptyList(),
                videosAndLives = emptyList(),
                ytmExploreSections = emptyList(),
                ytmNavButtons = emptyList(),
                exploreShelves = cur.exploreShelves.filter { it.service != ServiceSource.YTM },
                ytmMoods = emptyList(),
                allCategories = cur.allCategories.filter { it.service != ServiceSource.YTM },
                dailySixCategories = cur.dailySixCategories.filter { it.service != ServiceSource.YTM },
            )
        }
        _samplesState.value = DualSamplesState()
    }

    private fun clearSpotifyState() {
        _homeState.update { cur ->
            cur.copy(
                loading = false,
                spotifyConnected = false,
                spotifyLikedCount = null,
                lastHistoryTrack = cur.lastHistoryTrack?.takeIf { it.service != ServiceSource.SPOTIFY },
                mainRecommendations = cur.mainRecommendations.filter { it.service != ServiceSource.SPOTIFY },
                spotifyShelf = emptyList(),
                spotifySections = emptyList(),
                recentlyPlayed = cur.recentlyPlayed.filter { it.service != ServiceSource.SPOTIFY },
                dailyTodayShelves = cur.dailyTodayShelves.filter { it.service != ServiceSource.SPOTIFY },
                hubMoodLoading = false,
                hubMoodShelves = cur.hubMoodShelves.filter { it.service != ServiceSource.SPOTIFY },
                spotifyMixLoadState = SpotifyMixLoadState.IDLE,
                spotifySectionError = null,
            )
        }
        _exploreState.update { cur ->
            cur.copy(
                loading = false,
                spotifyConnected = false,
                newReleases = cur.newReleases.filter { it.service != ServiceSource.SPOTIFY },
                moods = cur.moods.filter { it.service != ServiceSource.SPOTIFY },
                spotifyCharts = emptyList(),
                spotifyCategories = emptyList(),
                exploreShelves = cur.exploreShelves.filter { it.service != ServiceSource.SPOTIFY },
                spotifyExploreShelves = emptyList(),
                allCategories = cur.allCategories.filter { it.service != ServiceSource.SPOTIFY },
                dailySixCategories = cur.dailySixCategories.filter { it.service != ServiceSource.SPOTIFY },
            )
        }
    }

    /**
     * Drops all YouTube Music home, explore, chip, mood, and samples state and advances YTM epoch
     * and load gates so in-flight responses from a previous YTM session are rejected, while keeping
     * Spotify shelves and stats completely intact.
     */
    fun invalidateYtm() {
        synchronized(exploreWriteLock) {
            invalidateEpoch.incrementAndGet()
            localYtmEpoch.incrementAndGet()
            homeLoadedAt = -1L
            exploreLoadedAt = -1L
            samplesLoadedAt = -1L
            hubMoodCache.clear()
            homeLoadGate.next()
            exploreLoadGate.next()
            ytmChipLoadGate.next()
            ytmHomeMoreGate.next()
            samplesLoadGate.next()
            hubMoodLoadGate.next()
            lastYtmProfileId?.takeIf { it.isNotBlank() }?.let { ytmHomeCache.clear(it) }
            clearYtmState()
        }
    }

    fun invalidate() {
        synchronized(exploreWriteLock) {
            invalidateEpoch.incrementAndGet()
            homeLoadedAt = -1L
            exploreLoadedAt = -1L
            samplesLoadedAt = -1L
            hubMoodCache.clear()
            homeLoadGate.next()
            exploreLoadGate.next()
            ytmChipLoadGate.next()
            ytmHomeMoreGate.next()
            samplesLoadGate.next()
            hubMoodLoadGate.next()
            val status = accounts()
            val nextSpKey = spotifyProfileKey(status)
            val nextYtKey = ytmProfileKey(status)
            if (!status.ytmConnected || (lastYtmProfileId != null && lastYtmProfileId != nextYtKey)) {
                localYtmEpoch.incrementAndGet()
                clearYtmState()
            }
            if (!status.spotifyConnected || (lastSpotifyProfileId != null && lastSpotifyProfileId != nextSpKey)) {
                clearSpotifyState()
            }
            lastSpotifyProfileId = nextSpKey
            lastYtmProfileId = nextYtKey
        }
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

    private fun interleaveRecents(
        spRecents: List<DualRecentItem>,
        ytRecents: List<DualRecentItem>,
    ): List<DualRecentItem> {
        val merged = ArrayList<DualRecentItem>(spRecents.size + ytRecents.size)
        val maxSize = maxOf(spRecents.size, ytRecents.size)
        for (i in 0 until maxSize) {
            if (i < spRecents.size) merged += spRecents[i]
            if (i < ytRecents.size) merged += ytRecents[i]
        }
        return merged.distinctBy { it.uri }.take(24)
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

    private data class SpotifyExploreBase(
        val whatsNew: List<Album>,
        val newReleases: List<AlbumsModel>,
        val charts: List<ChartTrack>,
        val categories: List<Category>,
    )

    companion object {
        private const val FRESH_MS = 3 * 60_000L
        internal const val EXPLORE_MAX_ROWS = 20
        private const val EXPLORE_SPOTIFY_CATEGORIES_LIMIT = 16
        private const val EXPLORE_PROGRESSIVE_WAVE = 4
        private const val EXPLORE_MAX_MOODS = 32
    }
}

/**
 * Port for loading a genre/mood catalog screen from both Spotify and YouTube Music.
 */
interface CategoryCatalogPort {
    val spotifyConnected: Boolean
    val ytmConnected: Boolean
    val isSpotifyReady: Boolean
    suspend fun awaitSpotifyReady(timeoutMs: Long = 3_000L): Boolean = isSpotifyReady
    suspend fun spotifyCategories(): List<Category> = emptyList()
    suspend fun spotifyCategoryPage(uri: String): BrowsePage? = null
    suspend fun spotifySearchPlaylists(query: String, limit: Int = 16): List<Playlist> = emptyList()
    suspend fun ytmBrowseSection(browseId: String, params: String? = null): YtmParse.YtmHomePage? = null
    suspend fun ytmSearchPlaylists(query: String, limit: Int = 16): List<Playlist> = emptyList()
}

data class DualCategoryState(
    val loading: Boolean = false,
    val sections: List<DualRecSection> = emptyList(),
)

/**
 * Pure JVM-testable loader resolving category pages and fallback playlist searches across
 * Spotify and YouTube Music into alternating [DualRecSection] shelves.
 */
class DualCategoryLoader(
    private val port: CategoryCatalogPort,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    suspend fun load(
        genre: String,
        title: String,
        browseId: String = "",
        params: String = "",
        exploreState: DualExploreState = DualExploreState(),
    ): List<DualRecSection> {
        val displayTitle = title.trim().ifBlank { genre.trim() }
        val normTitle = DualHomeMerge.normalizeMoodKey(displayTitle)
        val canonicalTitle = DualHomeMerge.canonicalCategoryKey(displayTitle)
        val explicitSpUri = genre.trim().takeIf {
            it.startsWith("spotify:page:") || it.startsWith("spotify:genre:")
        } ?: (exploreState.spotifyCategories + exploreState.allCategories + exploreState.moods)
            .let { list ->
                list.firstOrNull { DualHomeMerge.normalizeMoodKey(it.title) == normTitle && !it.spotifyCategoryUri.isNullOrBlank() }
                    ?: list.firstOrNull { DualHomeMerge.canonicalCategoryKey(it.title) == canonicalTitle && !it.spotifyCategoryUri.isNullOrBlank() }
            }
            ?.spotifyCategoryUri

        val ytMatch = if (browseId.isNotBlank()) {
            browseId.trim() to params.trim().takeIf { it.isNotBlank() }
        } else {
            (exploreState.ytmMoods + exploreState.allCategories + exploreState.moods + exploreState.ytmNavButtons)
                .let { list ->
                    list.firstOrNull { DualHomeMerge.normalizeMoodKey(it.title) == normTitle && !it.browseId.isNullOrBlank() }
                        ?: list.firstOrNull { DualHomeMerge.canonicalCategoryKey(it.title) == canonicalTitle && !it.browseId.isNullOrBlank() }
                }
                ?.let { it.browseId!! to it.params?.takeIf { p -> p.isNotBlank() } }
        }

        val searchTerm = displayTitle.ifBlank { genre.trim() }
        if (searchTerm.isBlank() && explicitSpUri == null && ytMatch == null) return emptyList()

        return withContext(ioDispatcher) {
            coroutineScope {
                val spDef = if (port.spotifyConnected) {
                    async {
                        val spReady = try {
                            port.isSpotifyReady || port.awaitSpotifyReady(3_000L)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            false
                        }
                        if (!spReady) return@async emptyList()

                        val resolvedUri = explicitSpUri ?: runCatching {
                            val spList = port.spotifyCategories()
                            (spList.firstOrNull { DualHomeMerge.normalizeMoodKey(it.title) == normTitle }
                                ?: spList.firstOrNull { DualHomeMerge.canonicalCategoryKey(it.title) == canonicalTitle })
                                ?.uri
                        }.getOrNull()

                        val pageSections = if (!resolvedUri.isNullOrBlank()) {
                            val page = runCatching { port.spotifyCategoryPage(resolvedUri) }.getOrNull()
                            DualHomeMerge.buildSpotifySections(page?.shelves.orEmpty(), excludePersonalHistory = true)
                                .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
                        } else {
                            emptyList()
                        }
                        if (pageSections.isNotEmpty()) return@async pageSections

                        if (searchTerm.isBlank()) return@async emptyList()
                        val playlists = runCatching { port.spotifySearchPlaylists(searchTerm, 16) }.getOrDefault(emptyList())
                        val cards = playlists
                            .filterNot { DualHomeMerge.isExcludedExploreCategory(it.name, it.uri) }
                            .mapIndexed { idx, pl ->
                                DualHomeMerge.spotifyPlaylistToDual(
                                    pl,
                                    if (idx % 2 == 0) 0xFF1B2430L else 0xFF172621L,
                                )
                            }
                            .distinctBy { it.uri.ifBlank { it.id } }
                        if (cards.isEmpty()) emptyList()
                        else listOf(
                            DualRecSection(
                                id = "sp-cat-search-$normTitle",
                                title = "Плейлисты Spotify",
                                service = ServiceSource.SPOTIFY,
                                cards = cards,
                                layoutKind = ShelfLayoutKind.CARDS,
                            ),
                        )
                    }
                } else null

                val ytDef = if (port.ytmConnected) {
                    async {
                        val pageSections = if (ytMatch != null) {
                            val page = runCatching { port.ytmBrowseSection(ytMatch.first, ytMatch.second) }.getOrNull()
                            DualHomeMerge.buildYtmSections(page?.shelves.orEmpty())
                                .filter { it.cards.isNotEmpty() || it.tracks.isNotEmpty() || it.videos.isNotEmpty() }
                        } else {
                            emptyList()
                        }
                        if (pageSections.isNotEmpty()) return@async pageSections

                        if (searchTerm.isBlank()) return@async emptyList()
                        val playlists = runCatching { port.ytmSearchPlaylists(searchTerm, 16) }.getOrDefault(emptyList())
                        val cards = playlists
                            .filterNot { DualHomeMerge.isExcludedExploreCategory(it.name, it.uri) }
                            .mapIndexed { idx, pl ->
                                DualHomeMerge.ytmPlaylistToDual(
                                    pl,
                                    if (idx % 2 == 0) 0xFF2B1C1BL else 0xFF1F2033L,
                                )
                            }
                            .distinctBy { it.uri.ifBlank { it.id } }
                        if (cards.isEmpty()) emptyList()
                        else listOf(
                            DualRecSection(
                                id = "yt-cat-search-$normTitle",
                                title = "Подборки YouTube Music",
                                service = ServiceSource.YTM,
                                cards = cards,
                                layoutKind = ShelfLayoutKind.CARDS,
                            ),
                        )
                    }
                } else null

                val spSections = spDef?.await().orEmpty()
                val ytSections = ytDef?.await().orEmpty()
                DualHomeMerge.interleaveShelves(spSections, ytSections, maxRows = 30)
            }
        }
    }
}
