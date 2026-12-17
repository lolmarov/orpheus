package com.music.spotui.data.local

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.music.spotui.data.repository.ServiceSource
import java.text.Collator

enum class HubLibraryFilter { ALL, DOWNLOADED, SPOTIFY, YTM, PLAYLISTS, ALBUMS, ARTISTS }

enum class HubLibraryKind { PLAYLIST, ALBUM, ARTIST }

enum class HubLibrarySort { RECENT, BY_SERVICE, ALPHABETICAL, DOWNLOADED_FIRST }

data class HubLibraryFacets(
    val downloadedOnly: Boolean = false,
    val service: ServiceSource? = null,
    val kind: HubLibraryKind? = null,
) {
    val isDefault: Boolean
        get() = !downloadedOnly && service == null && kind == null

    val preservesServiceNativeOrder: Boolean
        get() = service != null && kind == null && !downloadedOnly
}

data class CollectionCompositionInput(
    val canonicalUri: String,
    val trackIds: Collection<String>,
    val isCompleteSnapshot: Boolean = true,
    val tracked: Boolean = false,
)

data class CollectionOfflineSnapshot(
    val tracked: Boolean = false,
    val uniquePlayableCount: Int = 0,
    val downloadedUniqueCount: Int = 0,
    val isCompleteSnapshot: Boolean = false,
    val hasAnyFiles: Boolean = downloadedUniqueCount > 0,
    val isFullyDownloaded: Boolean =
        isCompleteSnapshot && uniquePlayableCount > 0 && downloadedUniqueCount >= uniquePlayableCount,
)

internal fun canonicalLibraryCollectionUri(rawUri: String): String {
    val trimmed = rawUri.trim()
    return when {
        trimmed == "spotify:collection" || (trimmed.startsWith("spotify:") && trimmed.contains(":collection")) -> "spotify:collection:tracks"
        trimmed.startsWith("spotify:playlist:") -> "spotify:playlist:" + trimmed.removePrefix("spotify:playlist:").substringBefore('?')
        trimmed.startsWith("spotify:album:") -> "spotify:album:" + trimmed.removePrefix("spotify:album:").substringBefore('?')
        trimmed == "ytmusic:collection:liked" || trimmed == "ytmusic:playlist:LM" || trimmed == "ytmusic:playlist:VLLM" -> "ytmusic:collection:liked"
        trimmed.startsWith("ytmusic:playlist:") -> "ytmusic:playlist:" + trimmed.removePrefix("ytmusic:playlist:").removePrefix("VL")
        trimmed.startsWith("ytmusic:album:") -> "ytmusic:album:" + trimmed.removePrefix("ytmusic:album:")
        else -> trimmed
    }
}

internal fun isPlayableCollectionTrackKey(key: String): Boolean {
    val trimmed = key.trim()
    return trimmed.isNotEmpty() && !trimmed.startsWith("podcast:") && !trimmed.startsWith("spotify:episode:")
}

internal fun canonicalCollectionTrackKey(rawKey: String): String {
    val trimmed = rawKey.trim()
    return when {
        trimmed.startsWith("spotify:track:") -> trimmed.removePrefix("spotify:track:")
        trimmed.startsWith("ytmusic:track:") -> "ytm:" + trimmed.removePrefix("ytmusic:track:").substringBefore('|')
        else -> trimmed
    }
}

fun computeCollectionOfflineSnapshot(
    composition: CollectionCompositionInput,
    downloadedTrackIds: Set<String>,
): CollectionOfflineSnapshot {
    val uniqueIds = HashSet<String>(composition.trackIds.size)
    var downloaded = 0
    for (raw in composition.trackIds) {
        val key = canonicalCollectionTrackKey(raw)
        if (!isPlayableCollectionTrackKey(key)) continue
        if (uniqueIds.add(key) && key in downloadedTrackIds) {
            downloaded++
        }
    }
    val total = uniqueIds.size
    return CollectionOfflineSnapshot(
        tracked = composition.tracked,
        uniquePlayableCount = total,
        downloadedUniqueCount = downloaded,
        isCompleteSnapshot = composition.isCompleteSnapshot,
        hasAnyFiles = downloaded > 0,
        isFullyDownloaded = composition.isCompleteSnapshot && total > 0 && downloaded >= total,
    )
}

/**
 * Off-UI incremental offline summary engine for Hub Library collections.
 * Maintains an inverted index `trackId -> affected collection URIs` so individual track completions
 * or deletions update only affected collections and typing/filtering/sorting cause zero track traversals.
 */
class HubLibraryOfflineSummaryEngine {
    private var accountKey: String = ""
    private val compositions = HashMap<String, CollectionCompositionInput>()
    private val uniqueTracksByCollection = HashMap<String, Set<String>>()
    private val trackToCollections = HashMap<String, MutableSet<String>>()
    private val downloadedTracks = HashSet<String>()
    private val summaryMap = HashMap<String, CollectionOfflineSnapshot>()

    @Volatile
    var summaries: Map<String, CollectionOfflineSnapshot> = emptyMap()
        private set

    var trackInspectionCount: Long = 0L
        private set

    @Synchronized
    fun onAccountChanged(newAccountKey: String) {
        if (newAccountKey == accountKey) return
        accountKey = newAccountKey
        compositions.clear()
        uniqueTracksByCollection.clear()
        trackToCollections.clear()
        downloadedTracks.clear()
        summaryMap.clear()
        summaries = emptyMap()
    }

    @Synchronized
    fun rebuild(
        accountKey: String,
        collections: Collection<CollectionCompositionInput>,
        downloadedTrackIds: Set<String>,
    ): Map<String, CollectionOfflineSnapshot> {
        this.accountKey = accountKey
        compositions.clear()
        uniqueTracksByCollection.clear()
        trackToCollections.clear()
        downloadedTracks.clear()
        for (raw in downloadedTrackIds) {
            val key = canonicalCollectionTrackKey(raw)
            if (isPlayableCollectionTrackKey(key)) downloadedTracks.add(key)
        }
        summaryMap.clear()

        for (col in collections) {
            indexCollectionLocked(col)
        }
        return publishLocked()
    }

    @Synchronized
    fun onTrackDownloadChanged(trackId: String, downloaded: Boolean): Map<String, CollectionOfflineSnapshot> {
        val key = canonicalCollectionTrackKey(trackId)
        if (!isPlayableCollectionTrackKey(key)) return summaries
        val changed = if (downloaded) downloadedTracks.add(key) else downloadedTracks.remove(key)
        if (!changed) return summaries
        val affected = trackToCollections[key] ?: return summaries
        for (uri in affected) {
            recomputeForUriLocked(uri)
        }
        return publishLocked()
    }

    @Synchronized
    fun onCollectionUpdated(
        composition: CollectionCompositionInput,
        downloadedTrackIds: Set<String>? = null,
    ): Map<String, CollectionOfflineSnapshot> {
        if (downloadedTrackIds != null) {
            downloadedTracks.clear()
            for (raw in downloadedTrackIds) {
                val key = canonicalCollectionTrackKey(raw)
                if (isPlayableCollectionTrackKey(key)) downloadedTracks.add(key)
            }
        }
        val uri = canonicalLibraryCollectionUri(composition.canonicalUri)
        if (uri.isBlank()) return summaries
        removeCollectionLocked(uri)
        indexCollectionLocked(composition)
        return publishLocked()
    }

    @Synchronized
    fun onCollectionRemoved(rawUri: String): Map<String, CollectionOfflineSnapshot> {
        val uri = canonicalLibraryCollectionUri(rawUri)
        if (uri.isBlank()) return summaries
        removeCollectionLocked(uri)
        return publishLocked()
    }

    private fun indexCollectionLocked(raw: CollectionCompositionInput) {
        val uri = canonicalLibraryCollectionUri(raw.canonicalUri)
        if (uri.isBlank()) return
        val normalized = if (uri == raw.canonicalUri) raw else raw.copy(canonicalUri = uri)
        val uniqueIds = HashSet<String>(normalized.trackIds.size)
        var downloaded = 0
        for (rawId in normalized.trackIds) {
            trackInspectionCount++
            val key = canonicalCollectionTrackKey(rawId)
            if (!isPlayableCollectionTrackKey(key)) continue
            if (uniqueIds.add(key)) {
                trackToCollections.getOrPut(key) { HashSet(2) }.add(uri)
                if (key in downloadedTracks) downloaded++
            }
        }
        compositions[uri] = normalized
        uniqueTracksByCollection[uri] = uniqueIds
        summaryMap[uri] = buildSnapshot(normalized, uniqueIds.size, downloaded)
    }

    private fun removeCollectionLocked(uri: String) {
        compositions.remove(uri)
        summaryMap.remove(uri)
        val oldTracks = uniqueTracksByCollection.remove(uri) ?: return
        for (trackId in oldTracks) {
            val holders = trackToCollections[trackId] ?: continue
            holders.remove(uri)
            if (holders.isEmpty()) trackToCollections.remove(trackId)
        }
    }

    private fun recomputeForUriLocked(uri: String) {
        val comp = compositions[uri] ?: return
        val uniqueIds = uniqueTracksByCollection[uri].orEmpty()
        var downloaded = 0
        for (id in uniqueIds) {
            trackInspectionCount++
            if (id in downloadedTracks) downloaded++
        }
        summaryMap[uri] = buildSnapshot(comp, uniqueIds.size, downloaded)
    }

    private fun buildSnapshot(
        comp: CollectionCompositionInput,
        total: Int,
        downloaded: Int,
    ): CollectionOfflineSnapshot = CollectionOfflineSnapshot(
        tracked = comp.tracked,
        uniquePlayableCount = total,
        downloadedUniqueCount = downloaded,
        isCompleteSnapshot = comp.isCompleteSnapshot,
        hasAnyFiles = downloaded > 0,
        isFullyDownloaded = comp.isCompleteSnapshot && total > 0 && downloaded >= total,
    )

    private fun publishLocked(): Map<String, CollectionOfflineSnapshot> {
        val next = HashMap(summaryMap)
        summaries = next
        return next
    }
}

data class HubLibraryItem(
    val id: String,
    val uri: String,
    val name: String,
    val subtitle: String,
    val coverUri: String,
    val service: ServiceSource,
    val isPlaylist: Boolean,
    val isPinnedLiked: Boolean = false,
    val isServicePinned: Boolean = false,
    val isDownloaded: Boolean = false,
    val lastOpenedAt: Long = 0L,
    val artists: String = "",
    val kind: HubLibraryKind = if (isPlaylist) HubLibraryKind.PLAYLIST else HubLibraryKind.ALBUM,
    val downloadedCount: Int = 0,
    val totalCount: Int = 0,
    val offlineSnapshot: CollectionOfflineSnapshot? = null,
) {
    val hasOfflineFiles: Boolean
        get() = offlineSnapshot?.hasAnyFiles ?: (isDownloaded || downloadedCount > 0)

    val isFullyDownloaded: Boolean
        get() = offlineSnapshot?.isFullyDownloaded ?: (totalCount > 0 && downloadedCount >= totalCount)

    fun withOfflineSnapshot(snapshot: CollectionOfflineSnapshot): HubLibraryItem = copy(
        isDownloaded = snapshot.isFullyDownloaded,
        downloadedCount = snapshot.downloadedUniqueCount,
        totalCount = snapshot.uniquePlayableCount,
        offlineSnapshot = snapshot,
    )
}

/**
 * Pure sorting, filtering, and interleaving engine for Hub Library (Screen 19).
 *
 * Rules from DESIGN.md & Ticket 03:
 * - No local playlists or local files.
 * - Top pinned duo: Liked Spotify & Liked YT Music (when present/matching filter).
 * - Default sort [HubLibrarySort.RECENT] (`Недавние ⌄`): items with `lastOpenedAt > 0` come first
 *   (newest opened/played first), followed by unopened Spotify & YT Music items softly interleaved.
 * - When [HubLibraryFacets.preservesServiceNativeOrder] is true (`service != null && kind == null && !downloadedOnly`),
 *   preserves the service's native order (with pinned items on top for Spotify).
 */
object HubLibrarySortEngine {
    fun arrange(
        items: List<HubLibraryItem>,
        filter: HubLibraryFilter,
        sort: HubLibrarySort,
        query: String = "",
    ): List<HubLibraryItem> {
        val facets = when (filter) {
            HubLibraryFilter.ALL -> HubLibraryFacets()
            HubLibraryFilter.DOWNLOADED -> HubLibraryFacets(downloadedOnly = true)
            HubLibraryFilter.SPOTIFY -> HubLibraryFacets(service = ServiceSource.SPOTIFY)
            HubLibraryFilter.YTM -> HubLibraryFacets(service = ServiceSource.YTM)
            HubLibraryFilter.PLAYLISTS -> HubLibraryFacets(kind = HubLibraryKind.PLAYLIST)
            HubLibraryFilter.ALBUMS -> HubLibraryFacets(kind = HubLibraryKind.ALBUM)
            HubLibraryFilter.ARTISTS -> HubLibraryFacets(kind = HubLibraryKind.ARTIST)
        }
        return arrange(items = items, facets = facets, sort = sort, query = query)
    }

    fun arrange(
        items: List<HubLibraryItem>,
        facets: HubLibraryFacets,
        sort: HubLibrarySort,
        query: String = "",
    ): List<HubLibraryItem> {
        val clean = items.filterNot {
            it.id.startsWith("local-playlist:") ||
                it.id == "local-files" ||
                it.id == "live-radio" ||
                it.id == "downloads"
        }

        val filteredByFacets = clean.filter { item ->
            (!facets.downloadedOnly || item.hasOfflineFiles) &&
                (facets.service == null || item.service == facets.service) &&
                (facets.kind == null || item.kind == facets.kind)
        }

        val q = query.trim()
        val matching = if (q.isEmpty()) filteredByFacets else filteredByFacets.filter {
            it.name.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true)
        }

        val pinnedLiked = matching.filter { it.isPinnedLiked }.sortedBy { it.service.ordinal }
        val rest = matching.filterNot { it.isPinnedLiked }

        // Native order when viewing a specific service tab with no type/offline narrowing.
        if (facets.preservesServiceNativeOrder) {
            val nativeOrdered = if (facets.service == ServiceSource.SPOTIFY) {
                rest.sortedBy { !it.isServicePinned }
            } else {
                rest
            }
            return pinnedLiked + nativeOrdered
        }

        val collator = Collator.getInstance().apply { strength = Collator.PRIMARY }
        val sortedRest = when (sort) {
            HubLibrarySort.RECENT -> sortByRecentAndInterleave(rest)
            HubLibrarySort.BY_SERVICE -> {
                val sp = rest.filter { it.service == ServiceSource.SPOTIFY }.sortedBy { !it.isServicePinned }
                val yt = rest.filter { it.service == ServiceSource.YTM }
                sp + yt
            }
            HubLibrarySort.ALPHABETICAL -> rest.sortedWith { a, b -> collator.compare(a.name, b.name) }
            HubLibrarySort.DOWNLOADED_FIRST -> {
                val downloaded = sortByRecentAndInterleave(rest.filter { it.hasOfflineFiles })
                val onlineOnly = sortByRecentAndInterleave(rest.filterNot { it.hasOfflineFiles })
                downloaded + onlineOnly
            }
        }
        return pinnedLiked + sortedRest
    }

    private fun sortByRecentAndInterleave(list: List<HubLibraryItem>): List<HubLibraryItem> {
        val opened = list.filter { it.lastOpenedAt > 0L }.sortedByDescending { it.lastOpenedAt }
        val unopened = list.filter { it.lastOpenedAt <= 0L }
        val sp = unopened.filter { it.service == ServiceSource.SPOTIFY }
        val yt = unopened.filter { it.service == ServiceSource.YTM }
        val interleaved = ArrayList<HubLibraryItem>(unopened.size)
        val max = maxOf(sp.size, yt.size)
        for (i in 0 until max) {
            if (i < sp.size) interleaved += sp[i]
            if (i < yt.size) interleaved += yt[i]
        }
        return opened + interleaved
    }
}

/**
 * Persists `lastOpenedAt` timestamps and chosen [HubLibrarySort] for Hub Library (Screen 19).
 */
object HubRecentOpenedStore {
    private const val PREFS = "hub_library_order"
    private const val KEY_SORT = "sort"
    private const val PREFIX_OPENED = "opened:"

    private var prefs: SharedPreferences? = null

    var sort by mutableStateOf(HubLibrarySort.RECENT)
        private set

    var version by mutableStateOf(0)
        private set

    fun init(context: Context) {
        if (prefs != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs = p
        sort = runCatching { HubLibrarySort.valueOf(p.getString(KEY_SORT, null) ?: "") }
            .getOrDefault(HubLibrarySort.RECENT)
    }

    fun chooseSort(next: HubLibrarySort) {
        sort = next
        prefs?.edit()?.putString(KEY_SORT, next.name)?.apply()
        version++
    }

    fun recordOpened(uri: String, atMs: Long = System.currentTimeMillis()) {
        if (uri.isBlank()) return
        prefs?.edit()?.putLong(PREFIX_OPENED + uri, atMs)?.apply()
        version++
    }

    fun lastOpenedAt(uri: String): Long {
        if (uri.isBlank()) return 0L
        return prefs?.getLong(PREFIX_OPENED + uri, 0L) ?: 0L
    }
}
