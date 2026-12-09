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
)

/**
 * Pure sorting, filtering, and interleaving engine for Hub Library (Screen 19).
 *
 * Rules from DESIGN.md & Ticket 03:
 * - No local playlists or local files.
 * - Top pinned duo: Liked Spotify & Liked YT Music (when present/matching filter).
 * - Default sort [HubLibrarySort.RECENT] (`Недавние ⇅`): items with `lastOpenedAt > 0` come first
 *   (newest opened/played first), followed by unopened Spotify & YT Music items softly interleaved.
 * - When filter is [HubLibraryFilter.SPOTIFY] or [HubLibraryFilter.YTM], preserves the service's
 *   native order (with pinned items on top for Spotify).
 */
object HubLibrarySortEngine {
    fun arrange(
        items: List<HubLibraryItem>,
        filter: HubLibraryFilter,
        sort: HubLibrarySort,
        query: String = "",
    ): List<HubLibraryItem> {
        val clean = items.filterNot {
            it.id.startsWith("local-playlist:") ||
                it.id == "local-files" ||
                it.id == "live-radio" ||
                it.id == "downloads"
        }

        val filteredByChip = when (filter) {
            HubLibraryFilter.ALL -> clean
            HubLibraryFilter.DOWNLOADED -> clean.filter { it.isDownloaded }
            HubLibraryFilter.SPOTIFY -> clean.filter { it.service == ServiceSource.SPOTIFY }
            HubLibraryFilter.YTM -> clean.filter { it.service == ServiceSource.YTM }
            HubLibraryFilter.PLAYLISTS -> clean.filter { it.kind == HubLibraryKind.PLAYLIST }
            HubLibraryFilter.ALBUMS -> clean.filter { it.kind == HubLibraryKind.ALBUM }
            HubLibraryFilter.ARTISTS -> clean.filter { it.kind == HubLibraryKind.ARTIST }
        }

        val q = query.trim()
        val matching = if (q.isEmpty()) filteredByChip else filteredByChip.filter {
            it.name.contains(q, ignoreCase = true) || it.subtitle.contains(q, ignoreCase = true)
        }

        val pinnedLiked = matching.filter { it.isPinnedLiked }.sortedBy { it.service.ordinal }
        val rest = matching.filterNot { it.isPinnedLiked }

        // Native order when viewing a specific service tab.
        if (filter == HubLibraryFilter.SPOTIFY || filter == HubLibraryFilter.YTM) {
            val nativeOrdered = if (filter == HubLibraryFilter.SPOTIFY) {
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
                val downloaded = sortByRecentAndInterleave(rest.filter { it.isDownloaded })
                val onlineOnly = sortByRecentAndInterleave(rest.filterNot { it.isDownloaded })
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
