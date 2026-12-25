package com.music.spotui.data.repository

import android.content.Context
import android.content.SharedPreferences
import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.LibraryFilter
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.best
import app.myspoti.host.android.MyspotiRuntime
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.api.ScreenCache
import com.music.spotui.data.entity.ArtistsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.local.CollectionCompositionInput
import com.music.spotui.data.local.CollectionOfflineSnapshot
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibraryOfflineSummaryEngine
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubRecentOpenedStore
import com.music.spotui.data.local.canonicalLibraryCollectionUri
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.downloadKeyOf
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.screens.toCollectionCompositionInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val LOCAL_PLAYLIST_PREFIX = "local-playlist:"
private const val SPOTIFY_READY_TIMEOUT_MS = 30_000L

data class HubLibraryProfilePrefs(
    val pinnedUris: Set<String>? = null,
    val isGrid: Boolean = false,
    val sort: HubLibrarySort = HubLibrarySort.RECENT,
)

data class HubLibraryState(
    val accountKey: String = "",
    val items: List<HubLibraryItem> = emptyList(),
    val cachedCompositions: Map<String, CollectionCompositionInput> = emptyMap(),
    val offlineSummaries: Map<String, CollectionOfflineSnapshot> = emptyMap(),
    val pinnedUris: Set<String> = emptySet(),
    val hasCustomPins: Boolean = false,
    val isGrid: Boolean = false,
    val sort: HubLibrarySort = HubLibrarySort.RECENT,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val hasCatalogData: Boolean = false,
    val spotifyFailed: Boolean = false,
    val ytmFailed: Boolean = false,
    /** Same-account/snapshot available liked songs from a completed YTM library read; null until observed. */
    val ytmLikedAvailableCount: Int? = null,
    val ytmLikedDeclaredCount: Int? = null,
    val ytmLikedExhausted: Boolean = false,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
) {
    /**
     * Formatted YTM Liked count label: shows `"$available / $declared"` only once the full read is
     * exhausted and fewer unique tracks are available than declared; otherwise shows one number.
     */
    fun ytmLikedCountLabel(fallbackDeclared: Int? = null): String? {
        val declared = ytmLikedDeclaredCount ?: fallbackDeclared
        val available = ytmLikedAvailableCount
        return if (ytmLikedExhausted && available != null) {
            available.toString()
        } else {
            (available ?: declared)?.toString()
        }
    }
}

interface HubLibrarySource {
    suspend fun fetchSpotifyEntries(
        onPartial: (suspend (List<LibraryEntry>) -> Unit)? = null,
    ): Result<List<LibraryEntry>>

    suspend fun fetchSpotifyArtists(): Result<List<ArtistsModel>>

    suspend fun fetchYtmPlaylists(): Result<List<Playlist>>

    suspend fun fetchYtmAlbums(): Result<List<Album>>

    suspend fun fetchYtmArtists(): Result<List<Artist>>

    suspend fun resolveOfflineCompositions(
        items: List<HubLibraryItem>,
    ): Map<String, CollectionCompositionInput>

    fun currentTrackedCollections(): Collection<CollectionCompositionInput> = emptyList()

    fun currentDownloadedTrackIds(): Set<String> = emptySet()

    fun lastOpenedAt(uri: String): Long = 0L

    fun loadProfilePrefs(accountKey: String): HubLibraryProfilePrefs = HubLibraryProfilePrefs()

    fun saveProfilePrefs(accountKey: String, prefs: HubLibraryProfilePrefs) {}
}

internal class DefaultHubLibrarySource : HubLibrarySource {
    private var prefs: SharedPreferences? = null

    fun initPrefs(context: Context) {
        if (prefs != null) return
        prefs = context.applicationContext.getSharedPreferences(PROFILE_PREFS_NAME, Context.MODE_PRIVATE)
    }
    override suspend fun fetchSpotifyEntries(
        onPartial: (suspend (List<LibraryEntry>) -> Unit)?,
    ): Result<List<LibraryEntry>> {
        var latestSuccess: List<LibraryEntry>? = null
        var lastError: Throwable? = null
        try {
            Graph.api.getLibraryRoot().collect { resp ->
                when (resp) {
                    is Response.Loading -> Unit
                    is Response.Success -> {
                        latestSuccess = resp.data
                        onPartial?.invoke(resp.data)
                    }
                    is Response.Error -> {
                        lastError = IllegalStateException(resp.error)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            lastError = t
        }
        return when {
            latestSuccess != null -> Result.success(latestSuccess!!)
            lastError != null -> Result.failure(lastError!!)
            else -> Result.failure(IllegalStateException("Spotify library returned no response"))
        }
    }

    override suspend fun fetchSpotifyArtists(): Result<List<ArtistsModel>> {
        val ready = awaitSpotifyReady()
        if (!ready) {
            return Result.failure(IllegalStateException("Spotify not ready"))
        }
        return runCatchingExceptCancellation {
            val out = ArrayList<ArtistsModel>()
            var offset = 0
            while (true) {
                val page = MyspotiRuntime.api.library.items(
                    filter = LibraryFilter.ARTISTS,
                    offset = offset,
                    limit = 50,
                )
                page.items.filter { it.kind == MediaKind.ARTIST }.forEach {
                    out += ArtistsModel(
                        name = it.name,
                        coverUri = it.images.best(300)?.url.orEmpty(),
                        id = it.uri.substringAfterLast(':'),
                    )
                }
                offset = page.nextOffset ?: break
            }
            out
        }
    }

    private suspend fun awaitSpotifyReady(): Boolean {
        if (MyspotiRuntime.api.ready.value) return true
        if (NetworkMonitor.isInitialized && !NetworkMonitor.online.value) return false
        return withTimeoutOrNull(SPOTIFY_READY_TIMEOUT_MS) {
            MyspotiRuntime.api.ready.first { it }
        } != null
    }

    override suspend fun fetchYtmPlaylists(): Result<List<Playlist>> =
        runCatchingExceptCancellation { YtmSessionManager.library.playlists() }

    override suspend fun fetchYtmAlbums(): Result<List<Album>> =
        runCatchingExceptCancellation { YtmSessionManager.library.albums() }

    override suspend fun fetchYtmArtists(): Result<List<Artist>> =
        runCatchingExceptCancellation { YtmSessionManager.library.subscribedArtists() }

    override suspend fun resolveOfflineCompositions(
        items: List<HubLibraryItem>,
    ): Map<String, CollectionCompositionInput> {
        if (OfflineStore.tracks.isEmpty()) return emptyMap()
        return buildMap {
            items.forEach { item ->
                val canonical = canonicalLibraryCollectionUri(item.uri)
                if (item.kind == HubLibraryKind.ARTIST || OfflineCollections.collections.containsKey(canonical)) {
                    return@forEach
                }
                val input = when {
                    canonical == "spotify:collection:tracks" -> ScreenCache.liked.read()?.let { songs ->
                        CollectionCompositionInput(
                            canonicalUri = canonical,
                            trackIds = songs.map(::downloadKeyOf),
                            isCompleteSnapshot = ScreenCache.likedFullAt() != null,
                            tracked = false,
                        )
                    }
                    item.kind == HubLibraryKind.ALBUM -> ScreenCache.albumPage(item.id).read()?.let { page ->
                        CollectionCompositionInput(
                            canonicalUri = canonical,
                            trackIds = page.tracks.map(::downloadKeyOf),
                            isCompleteSnapshot = page.complete,
                            tracked = false,
                        )
                    }
                    item.kind == HubLibraryKind.PLAYLIST -> ScreenCache.page(item.id).read()?.let { page ->
                        CollectionCompositionInput(
                            canonicalUri = canonical,
                            trackIds = page.tracks.map(::downloadKeyOf),
                            isCompleteSnapshot = page.complete,
                            tracked = false,
                        )
                    }
                    else -> null
                }
                if (input != null) put(canonical, input)
            }
        }
    }

    override fun currentTrackedCollections(): Collection<CollectionCompositionInput> =
        OfflineCollections.collections.values.map(::toCollectionCompositionInput)

    override fun currentDownloadedTrackIds(): Set<String> =
        OfflineStore.tracks.values
            .asSequence()
            .filter { OfflineStore.isFileReadable(it) }
            .map { it.trackId }
            .toHashSet()

    override fun lastOpenedAt(uri: String): Long =
        HubRecentOpenedStore.lastOpenedAt(uri)

    override fun loadProfilePrefs(accountKey: String): HubLibraryProfilePrefs {
        val p = prefs ?: return HubLibraryProfilePrefs(sort = HubRecentOpenedStore.sort)
        if (accountKey.isBlank()) return HubLibraryProfilePrefs(sort = HubRecentOpenedStore.sort)
        val hasCustomPins = p.getBoolean("$KEY_HAS_CUSTOM_PINS$accountKey", false)
        val pins = if (hasCustomPins) {
            p.getStringSet("$KEY_PINS$accountKey", emptySet())?.let { HashSet(it) } ?: emptySet()
        } else {
            null
        }
        val isGrid = p.getBoolean("$KEY_GRID$accountKey", false)
        val sortName = p.getString("$KEY_SORT$accountKey", null)
        val sort = sortName?.let { name ->
            runCatching { HubLibrarySort.valueOf(name) }.getOrNull()
        } ?: HubRecentOpenedStore.sort
        return HubLibraryProfilePrefs(
            pinnedUris = pins,
            isGrid = isGrid,
            sort = sort,
        )
    }

    override fun saveProfilePrefs(accountKey: String, prefs: HubLibraryProfilePrefs) {
        val p = this.prefs ?: return
        if (accountKey.isBlank()) return
        p.edit().apply {
            val pins = prefs.pinnedUris
            if (pins != null) {
                putBoolean("$KEY_HAS_CUSTOM_PINS$accountKey", true)
                putStringSet("$KEY_PINS$accountKey", HashSet(pins))
            } else {
                remove("$KEY_HAS_CUSTOM_PINS$accountKey")
                remove("$KEY_PINS$accountKey")
            }
            putBoolean("$KEY_GRID$accountKey", prefs.isGrid)
            putString("$KEY_SORT$accountKey", prefs.sort.name)
        }.apply()
    }

    companion object {
        private const val PROFILE_PREFS_NAME = "hub_library_profile_prefs"
        private const val KEY_HAS_CUSTOM_PINS = "has_custom_pins:"
        private const val KEY_PINS = "pins:"
        private const val KEY_GRID = "grid:"
        private const val KEY_SORT = "sort:"
    }
}

private inline fun <T> runCatchingExceptCancellation(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (t: Throwable) {
    Result.failure(t)
}

/**
 * Process-scoped store for Hub Library (`Медиатека`), keyed by `accountKey`.
 *
 * - Seeds re-entries synchronously from the retained snapshot so `"Найдено 2"` never flashes.
 * - Refreshes Spotify and YouTube Music sources independently so a failure or slow response in one
 *   service never wipes or blocks the other.
 * - Cancels and discards stale async work when `accountKey` changes and isolates per-account data.
 */
class HubLibraryStoreController(
    private val source: HubLibrarySource,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private class AccountBucket(val accountKey: String) {
        var account: AccountStatus = AccountStatus()
        var spotifyEntries: List<LibraryEntry>? = null
        var spotifyArtists: List<ArtistsModel>? = null
        var ytmPlaylists: List<Playlist>? = null
        var ytmAlbums: List<Album>? = null
        var ytmArtists: List<Artist>? = null
        var items: List<HubLibraryItem> = emptyList()
        var cachedCompositions: Map<String, CollectionCompositionInput> = emptyMap()
        var offlineSummaries: Map<String, CollectionOfflineSnapshot> = emptyMap()
        var lastTrackedCollections: List<CollectionCompositionInput> = emptyList()
        var lastDownloadedTrackIds: Set<String> = emptySet()
        var hasOfflineUpdateFromObserver: Boolean = false
        val summaryEngine = HubLibraryOfflineSummaryEngine()
        var prefsLoaded: Boolean = false
        var customPinnedUris: Set<String>? = null
        var isGrid: Boolean = false
        var sort: HubLibrarySort = HubLibrarySort.RECENT
        var hasCompletedInitialLoad: Boolean = false
        var refreshing: Boolean = false
        var spotifyFailed: Boolean = false
        var ytmFailed: Boolean = false
        /** Available unique liked songs from this account's completed YTM library snapshot. */
        var ytmLikedAvailableCount: Int? = null
        var ytmLikedDeclaredCount: Int? = null
        var ytmLikedExhausted: Boolean = false
        var scrollIndex: Int = 0
        var scrollOffset: Int = 0

        val hasCatalogData: Boolean
            get() = spotifyEntries != null ||
                spotifyArtists != null ||
                ytmPlaylists != null ||
                ytmAlbums != null ||
                ytmArtists != null
    }

    private val lock = Any()
    private val buckets = HashMap<String, AccountBucket>()
    private var activeAccountKey: String = ""
    private var generation: Long = 0L
    private var activeRefreshJob: Job? = null

    private val _state = MutableStateFlow(HubLibraryState())
    val state: StateFlow<HubLibraryState> = _state

    fun activateAccount(accountKey: String, account: AccountStatus): HubLibraryState {
        var jobToCancel: Job? = null
        val snapshot = synchronized(lock) {
            if (activeAccountKey != accountKey) {
                jobToCancel = activeRefreshJob
                activeRefreshJob = null
                generation++
                activeAccountKey = accountKey
            }
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            val accountChangedFlags = bucket.account != account
            bucket.account = account
            if (bucket.items.isEmpty() || accountChangedFlags) {
                bucket.items = buildItems(bucket, account)
            }
            buildStateLocked(bucket).also { _state.value = it }
        }
        jobToCancel?.cancel()
        return snapshot
    }

    suspend fun refresh(
        accountKey: String,
        account: AccountStatus,
        force: Boolean = false,
    ) {
        var jobToCancel: Job? = null
        var joinExisting: Job? = null
        var launchedJob: Job? = null

        synchronized(lock) {
            if (activeAccountKey != accountKey) {
                jobToCancel = activeRefreshJob
                activeRefreshJob = null
                generation++
                activeAccountKey = accountKey
            }
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            bucket.account = account

            val existing = activeRefreshJob
            if (existing != null && existing.isActive && !force) {
                joinExisting = existing
            } else {
                if (existing != null) {
                    jobToCancel = existing
                    activeRefreshJob = null
                }
                val runGeneration = ++generation
                bucket.refreshing = true
                bucket.spotifyFailed = false
                bucket.ytmFailed = false
                if (bucket.items.isEmpty()) {
                    bucket.items = buildItems(bucket, account)
                }
                _state.value = buildStateLocked(bucket)
                launchedJob = scope.launch {
                    executeRefresh(accountKey, account, runGeneration)
                }
                activeRefreshJob = launchedJob
            }
        }

        jobToCancel?.cancel()
        joinExisting?.join()
        launchedJob?.join()
    }

    fun updateOfflineInputs(
        accountKey: String,
        trackedCollections: Collection<CollectionCompositionInput>,
        downloadedTrackIds: Set<String>,
    ): HubLibraryState {
        return synchronized(lock) {
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            bucket.lastTrackedCollections = trackedCollections.toList()
            bucket.lastDownloadedTrackIds = downloadedTrackIds.toSet()
            bucket.hasOfflineUpdateFromObserver = true
            rebuildOfflineSummariesLocked(bucket)
            val snapshot = buildStateLocked(bucket)
            if (activeAccountKey == accountKey) {
                _state.value = snapshot
            }
            snapshot
        }
    }

    fun updateYtmLikedAvailableCount(
        accountKey: String,
        ytmAccountKey: String?,
        count: Int,
        declaredCount: Int? = null,
        exhausted: Boolean = true,
    ): HubLibraryState? = synchronized(lock) {
        if (count < 0 || accountKey.isBlank()) return@synchronized null
        val expectedYtm = ytmAccountKey?.trim().orEmpty()
        if (expectedYtm.isBlank()) return@synchronized null
        val existing = buckets[accountKey]
        if (existing == null && !accountKey.endsWith("|ytm:1:id:$expectedYtm")) {
            return@synchronized null
        }
        val bucket = existing ?: buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
        val currentYtm = bucket.account.ytmAccountKey?.trim().orEmpty()
        if (bucket.hasCompletedInitialLoad && (!bucket.account.ytmConnected || currentYtm.isBlank() || currentYtm != expectedYtm)) {
            return@synchronized null
        }
        if (currentYtm.isNotBlank() && currentYtm != expectedYtm) return@synchronized null
        if (bucket.accountKey != accountKey) return@synchronized null
        bucket.ytmLikedAvailableCount = count
        if (declaredCount != null && declaredCount > 0) bucket.ytmLikedDeclaredCount = declaredCount
        bucket.ytmLikedExhausted = exhausted
        val snapshot = buildStateLocked(bucket)
        if (activeAccountKey == accountKey) _state.value = snapshot
        snapshot
    }

    fun saveScrollPosition(accountKey: String, index: Int, offset: Int) {
        synchronized(lock) {
            val bucket = buckets[accountKey] ?: return
            bucket.scrollIndex = index.coerceAtLeast(0)
            bucket.scrollOffset = offset.coerceAtLeast(0)
            if (activeAccountKey == accountKey) {
                _state.value = _state.value.copy(
                    scrollIndex = bucket.scrollIndex,
                    scrollOffset = bucket.scrollOffset,
                )
            }
        }
    }

    fun togglePin(accountKey: String, rawUri: String): HubLibraryState {
        val canonical = canonicalLibraryCollectionUri(rawUri)
        return synchronized(lock) {
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            val next = LinkedHashSet(effectivePinnedUrisLocked(bucket))
            if (canonical.isNotBlank()) {
                if (!next.add(canonical)) next.remove(canonical)
            }
            bucket.customPinnedUris = next
            saveProfilePrefsLocked(bucket)
            buildStateLocked(bucket).also { snapshot ->
                if (activeAccountKey == accountKey) _state.value = snapshot
            }
        }
    }

    fun setPinned(accountKey: String, rawUri: String, pinned: Boolean): HubLibraryState {
        val canonical = canonicalLibraryCollectionUri(rawUri)
        return synchronized(lock) {
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            val next = LinkedHashSet(effectivePinnedUrisLocked(bucket))
            if (canonical.isNotBlank()) {
                if (pinned) next.add(canonical) else next.remove(canonical)
            }
            bucket.customPinnedUris = next
            saveProfilePrefsLocked(bucket)
            buildStateLocked(bucket).also { snapshot ->
                if (activeAccountKey == accountKey) _state.value = snapshot
            }
        }
    }

    fun setGridMode(accountKey: String, isGrid: Boolean): HubLibraryState {
        return synchronized(lock) {
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            bucket.isGrid = isGrid
            saveProfilePrefsLocked(bucket)
            buildStateLocked(bucket).also { snapshot ->
                if (activeAccountKey == accountKey) _state.value = snapshot
            }
        }
    }

    fun setSort(accountKey: String, sort: HubLibrarySort): HubLibraryState {
        return synchronized(lock) {
            val bucket = buckets.getOrPut(accountKey) { AccountBucket(accountKey) }
            ensurePrefsLoadedLocked(bucket)
            bucket.sort = sort
            saveProfilePrefsLocked(bucket)
            buildStateLocked(bucket).also { snapshot ->
                if (activeAccountKey == accountKey) _state.value = snapshot
            }
        }
    }

    private fun ensurePrefsLoadedLocked(bucket: AccountBucket) {
        if (bucket.prefsLoaded) return
        val loaded = source.loadProfilePrefs(bucket.accountKey)
        bucket.customPinnedUris = loaded.pinnedUris?.let { LinkedHashSet(it) }
        bucket.isGrid = loaded.isGrid
        bucket.sort = loaded.sort
        bucket.prefsLoaded = true
    }

    private fun saveProfilePrefsLocked(bucket: AccountBucket) {
        source.saveProfilePrefs(
            accountKey = bucket.accountKey,
            prefs = HubLibraryProfilePrefs(
                pinnedUris = bucket.customPinnedUris?.let { LinkedHashSet(it) },
                isGrid = bucket.isGrid,
                sort = bucket.sort,
            ),
        )
    }

    private fun effectivePinnedUrisLocked(bucket: AccountBucket): Set<String> {
        val custom = bucket.customPinnedUris
        if (custom != null) return custom
        return bucket.items
            .asSequence()
            .filter { it.isPinnedLiked || it.isSystemDownloads }
            .map { canonicalLibraryCollectionUri(it.uri) }
            .toCollection(LinkedHashSet())
    }

    fun clearAccount(accountKey: String) {
        var jobToCancel: Job? = null
        synchronized(lock) {
            buckets.remove(accountKey)?.summaryEngine?.onAccountChanged("")
            if (activeAccountKey == accountKey) {
                jobToCancel = activeRefreshJob
                activeRefreshJob = null
                generation++
                _state.value = HubLibraryState(accountKey = accountKey)
            }
        }
        jobToCancel?.cancel()
    }

    fun clearOnSignOut(spotify: Boolean = true, ytm: Boolean = true) {
        if (!spotify && !ytm) return
        var jobToCancel: Job? = null
        synchronized(lock) {
            val keysToRemove = buckets.entries
                .filter { (_, bucket) ->
                    (spotify && bucket.account.spotifyConnected) ||
                        (ytm && bucket.account.ytmConnected)
                }
                .map { it.key }
            val affectsActive = activeAccountKey.isNotEmpty() &&
                (keysToRemove.contains(activeAccountKey) || buckets[activeAccountKey] == null)
            if (affectsActive || keysToRemove.isNotEmpty()) {
                jobToCancel = activeRefreshJob
                activeRefreshJob = null
                generation++
            }
            keysToRemove.forEach { key ->
                buckets.remove(key)?.summaryEngine?.onAccountChanged("")
            }
            if (affectsActive) {
                activeAccountKey = ""
                _state.value = HubLibraryState()
            }
        }
        jobToCancel?.cancel()
    }

    fun clear() {
        var jobToCancel: Job? = null
        synchronized(lock) {
            jobToCancel = activeRefreshJob
            activeRefreshJob = null
            generation++
            buckets.values.forEach { it.summaryEngine.onAccountChanged("") }
            buckets.clear()
            activeAccountKey = ""
            _state.value = HubLibraryState()
        }
        jobToCancel?.cancel()
    }

    private suspend fun executeRefresh(
        accountKey: String,
        account: AccountStatus,
        runGeneration: Long,
    ) {
        try {
            supervisorScope {
                if (account.spotifyConnected) {
                    launch(ioDispatcher) {
                        val res = source.fetchSpotifyEntries { partial ->
                            applySpotifyEntries(accountKey, runGeneration, partial)
                        }
                        res.fold(
                            onSuccess = { entries ->
                                applySpotifyEntries(accountKey, runGeneration, entries)
                            },
                            onFailure = {
                                markSourceFailure(accountKey, runGeneration, ServiceSource.SPOTIFY)
                            },
                        )
                    }
                    launch(ioDispatcher) {
                        source.fetchSpotifyArtists().fold(
                            onSuccess = { artists ->
                                applySpotifyArtists(accountKey, runGeneration, artists)
                            },
                            onFailure = {
                                markSourceFailure(accountKey, runGeneration, ServiceSource.SPOTIFY)
                            },
                        )
                    }
                }

                if (account.ytmConnected) {
                    launch(ioDispatcher) {
                        source.fetchYtmPlaylists().fold(
                            onSuccess = { playlists ->
                                applyYtmPlaylists(accountKey, runGeneration, playlists)
                            },
                            onFailure = {
                                markSourceFailure(accountKey, runGeneration, ServiceSource.YTM)
                            },
                        )
                    }
                    launch(ioDispatcher) {
                        source.fetchYtmAlbums().fold(
                            onSuccess = { albums ->
                                applyYtmAlbums(accountKey, runGeneration, albums)
                            },
                            onFailure = {
                                markSourceFailure(accountKey, runGeneration, ServiceSource.YTM)
                            },
                        )
                    }
                    launch(ioDispatcher) {
                        source.fetchYtmArtists().fold(
                            onSuccess = { artists ->
                                applyYtmArtists(accountKey, runGeneration, artists)
                            },
                            onFailure = {
                                markSourceFailure(accountKey, runGeneration, ServiceSource.YTM)
                            },
                        )
                    }
                }
            }

            // Ensure offline compositions are synced even if cached items were already present.
            val currentItems = synchronized(lock) {
                if (!isCurrentLocked(accountKey, runGeneration)) return@synchronized null
                buckets[accountKey]?.items
            }
            if (currentItems != null) {
                resolveAndApplyOfflineCompositions(accountKey, runGeneration, currentItems)
            }
        } finally {
            synchronized(lock) {
                val bucket = buckets[accountKey]
                if (bucket != null) {
                    bucket.refreshing = false
                    if (isCurrentLocked(accountKey, runGeneration)) {
                        bucket.hasCompletedInitialLoad = true
                        _state.value = buildStateLocked(bucket)
                    }
                }
                if (activeAccountKey == accountKey && generation == runGeneration) {
                    activeRefreshJob = null
                }
            }
        }
    }

    private suspend fun applySpotifyEntries(
        accountKey: String,
        runGeneration: Long,
        entries: List<LibraryEntry>,
    ) {
        val itemsForOffline = synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return@synchronized null
            val bucket = buckets[accountKey] ?: return@synchronized null
            if (bucket.spotifyEntries == entries && bucket.items.isNotEmpty()) {
                return@synchronized null
            }
            bucket.spotifyEntries = entries
            bucket.items = buildItems(bucket, bucket.account)
            _state.value = buildStateLocked(bucket)
            bucket.items
        } ?: return
        resolveAndApplyOfflineCompositions(accountKey, runGeneration, itemsForOffline)
    }

    private fun applySpotifyArtists(
        accountKey: String,
        runGeneration: Long,
        artists: List<ArtistsModel>,
    ) {
        synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return
            val bucket = buckets[accountKey] ?: return
            bucket.spotifyArtists = artists
            bucket.items = buildItems(bucket, bucket.account)
            _state.value = buildStateLocked(bucket)
        }
    }

    private suspend fun applyYtmPlaylists(
        accountKey: String,
        runGeneration: Long,
        playlists: List<Playlist>,
    ) {
        val itemsForOffline = synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return@synchronized null
            val bucket = buckets[accountKey] ?: return@synchronized null
            bucket.ytmPlaylists = playlists
            bucket.items = buildItems(bucket, bucket.account)
            _state.value = buildStateLocked(bucket)
            bucket.items
        } ?: return
        resolveAndApplyOfflineCompositions(accountKey, runGeneration, itemsForOffline)
    }

    private suspend fun applyYtmAlbums(
        accountKey: String,
        runGeneration: Long,
        albums: List<Album>,
    ) {
        val itemsForOffline = synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return@synchronized null
            val bucket = buckets[accountKey] ?: return@synchronized null
            bucket.ytmAlbums = albums
            bucket.items = buildItems(bucket, bucket.account)
            _state.value = buildStateLocked(bucket)
            bucket.items
        } ?: return
        resolveAndApplyOfflineCompositions(accountKey, runGeneration, itemsForOffline)
    }

    private fun applyYtmArtists(
        accountKey: String,
        runGeneration: Long,
        artists: List<Artist>,
    ) {
        synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return
            val bucket = buckets[accountKey] ?: return
            bucket.ytmArtists = artists
            bucket.items = buildItems(bucket, bucket.account)
            _state.value = buildStateLocked(bucket)
        }
    }

    private suspend fun resolveAndApplyOfflineCompositions(
        accountKey: String,
        runGeneration: Long,
        items: List<HubLibraryItem>,
    ) {
        val resolved = withContext(ioDispatcher) {
            runCatchingExceptCancellation {
                source.resolveOfflineCompositions(items)
            }.getOrNull()
        } ?: return

        synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return
            val bucket = buckets[accountKey] ?: return
            bucket.cachedCompositions = resolved
            rebuildOfflineSummariesLocked(bucket)
            _state.value = buildStateLocked(bucket)
        }
    }

    private fun markSourceFailure(
        accountKey: String,
        runGeneration: Long,
        service: ServiceSource,
    ) {
        synchronized(lock) {
            if (!isCurrentLocked(accountKey, runGeneration)) return
            val bucket = buckets[accountKey] ?: return
            when (service) {
                ServiceSource.SPOTIFY -> bucket.spotifyFailed = true
                ServiceSource.YTM -> bucket.ytmFailed = true
            }
            _state.value = buildStateLocked(bucket)
        }
    }

    private fun isCurrentLocked(accountKey: String, runGeneration: Long): Boolean =
        activeAccountKey == accountKey && generation == runGeneration

    private fun rebuildOfflineSummariesLocked(bucket: AccountBucket) {
        val tracked = if (bucket.hasOfflineUpdateFromObserver) {
            bucket.lastTrackedCollections
        } else {
            source.currentTrackedCollections().toList()
        }
        val downloadedIds = if (bucket.hasOfflineUpdateFromObserver) {
            bucket.lastDownloadedTrackIds
        } else {
            source.currentDownloadedTrackIds()
        }
        val merged = LinkedHashMap<String, CollectionCompositionInput>(
            bucket.cachedCompositions.size + tracked.size,
        )
        merged.putAll(bucket.cachedCompositions)
        tracked.forEach { col ->
            merged[canonicalLibraryCollectionUri(col.canonicalUri)] = col
        }
        bucket.offlineSummaries = bucket.summaryEngine.rebuild(
            accountKey = bucket.accountKey,
            collections = merged.values,
            downloadedTrackIds = downloadedIds,
        )
    }

    private fun buildStateLocked(bucket: AccountBucket): HubLibraryState {
        ensurePrefsLoadedLocked(bucket)
        val hasAnyService = bucket.account.spotifyConnected || bucket.account.ytmConnected
        val isLoading = hasAnyService && !bucket.hasCompletedInitialLoad && !bucket.hasCatalogData
        return HubLibraryState(
            accountKey = bucket.accountKey,
            items = bucket.items,
            cachedCompositions = bucket.cachedCompositions,
            offlineSummaries = bucket.offlineSummaries,
            pinnedUris = effectivePinnedUrisLocked(bucket),
            hasCustomPins = bucket.customPinnedUris != null,
            isGrid = bucket.isGrid,
            sort = bucket.sort,
            loading = isLoading,
            refreshing = bucket.refreshing,
            hasCatalogData = bucket.hasCatalogData,
            spotifyFailed = bucket.spotifyFailed,
            ytmFailed = bucket.ytmFailed,
            scrollIndex = bucket.scrollIndex,
            scrollOffset = bucket.scrollOffset,
            ytmLikedAvailableCount = bucket.ytmLikedAvailableCount,
            ytmLikedDeclaredCount = bucket.ytmLikedDeclaredCount,
            ytmLikedExhausted = bucket.ytmLikedExhausted,
        )
    }

    private data class ClassifiedSpotifyEntry(val uri: String, val kind: HubLibraryKind)

    private fun classifySpotifyEntry(e: LibraryEntry): ClassifiedSpotifyEntry? {
        if (e.isFolder || e.spotifyId.isBlank()) return null
        if (e.spotifyId == Api.LIKED_SONGS_ID ||
            e.spotifyId == Api.LOCAL_FILES_ID ||
            e.spotifyId == Api.DOWNLOADS_ID ||
            e.spotifyId == Api.EPISODES_ID ||
            e.spotifyId.startsWith(LOCAL_PLAYLIST_PREFIX)
        ) return null
        val rawUri = e.uri.trim()
        if (rawUri.isNotEmpty()) {
            if (rawUri.startsWith("spotify:user:") || rawUri.contains(":folder:")) return null
            val kind = when {
                rawUri.startsWith("spotify:playlist:") -> HubLibraryKind.PLAYLIST
                rawUri.startsWith("spotify:album:") -> HubLibraryKind.ALBUM
                else -> return null
            }
            if (rawUri.substringAfterLast(':').isBlank()) return null
            return ClassifiedSpotifyEntry(rawUri, kind)
        }
        val kind = if (e.isPlaylist) HubLibraryKind.PLAYLIST else HubLibraryKind.ALBUM
        val fallbackUri = if (kind == HubLibraryKind.PLAYLIST) {
            "spotify:playlist:${e.spotifyId}"
        } else {
            "spotify:album:${e.spotifyId}"
        }
        return ClassifiedSpotifyEntry(fallbackUri, kind)
    }

    private fun buildItems(bucket: AccountBucket, account: AccountStatus): List<HubLibraryItem> {
        val out = ArrayList<HubLibraryItem>()
        if (account.spotifyConnected) {
            val likedUri = "spotify:collection:tracks"
            out += HubLibraryItem(
                id = Api.LIKED_SONGS_ID,
                uri = likedUri,
                name = "Любимые треки",
                subtitle = "Spotify",
                coverUri = Api.LIKED_COVER,
                service = ServiceSource.SPOTIFY,
                isPlaylist = true,
                isPinnedLiked = true,
                isDownloaded = false,
                lastOpenedAt = source.lastOpenedAt(likedUri),
            )
        }
        if (account.ytmConnected) {
            val likedYtmUri = "ytmusic:collection:liked"
            out += HubLibraryItem(
                id = "ytm-liked",
                uri = likedYtmUri,
                name = "Любимые треки",
                subtitle = "YT Music",
                coverUri = "",
                service = ServiceSource.YTM,
                isPlaylist = true,
                isPinnedLiked = true,
                isDownloaded = false,
                lastOpenedAt = source.lastOpenedAt(likedYtmUri),
                kind = HubLibraryKind.PLAYLIST,
            )
        }
        val dlTracks = runCatching {
            com.music.spotui.data.offline.OfflineStore.snapshotTracks()
                .distinctBy { it.file.ifBlank { it.trackId } }
        }.getOrDefault(emptyList())
        out += HubLibraryItem(
            id = com.music.spotui.data.local.DOWNLOADS_COLLECTION_ID,
            uri = com.music.spotui.data.local.DOWNLOADS_COLLECTION_URI,
            name = "Скачанное",
            subtitle = "На устройстве",
            coverUri = "",
            service = ServiceSource.SPOTIFY,
            isPlaylist = true,
            isPinnedLiked = false,
            isDownloaded = dlTracks.isNotEmpty(),
            downloadedCount = dlTracks.size,
            totalCount = dlTracks.size,
            lastOpenedAt = source.lastOpenedAt(com.music.spotui.data.local.DOWNLOADS_COLLECTION_URI),
            kind = HubLibraryKind.PLAYLIST,
        )

        if (account.spotifyConnected) {
            bucket.spotifyEntries.orEmpty().forEach { e ->
                val classified = classifySpotifyEntry(e) ?: return@forEach
                val itemUri = classified.uri
                out += HubLibraryItem(
                    id = e.spotifyId,
                    uri = itemUri,
                    name = e.name,
                    subtitle = e.subtitle,
                    coverUri = e.coverUri,
                    service = ServiceSource.SPOTIFY,
                    isPlaylist = classified.kind == HubLibraryKind.PLAYLIST,
                    isPinnedLiked = false,
                    isServicePinned = e.pinned,
                    isDownloaded = false,
                    lastOpenedAt = source.lastOpenedAt(itemUri),
                    artists = e.artists,
                    kind = classified.kind,
                )
            }
            bucket.spotifyArtists.orEmpty().filter { it.id.isNotBlank() }.forEach { a ->
                val itemUri = "spotify:artist:${a.id}"
                out += HubLibraryItem(
                    id = a.id,
                    uri = itemUri,
                    name = a.name,
                    subtitle = "Исполнитель",
                    coverUri = a.coverUri,
                    service = ServiceSource.SPOTIFY,
                    isPlaylist = false,
                    isDownloaded = false,
                    lastOpenedAt = source.lastOpenedAt(itemUri),
                    kind = HubLibraryKind.ARTIST,
                )
            }
        }

        if (account.ytmConnected) {
            bucket.ytmPlaylists.orEmpty().forEach { pl ->
                if (!pl.uri.startsWith("ytmusic:playlist:") ||
                    pl.uri.endsWith(":LM") ||
                    canonicalLibraryCollectionUri(pl.uri) == "ytmusic:collection:liked"
                ) return@forEach
                val cleanId = pl.uri.substringAfterLast(':').removePrefix("VL")
                if (cleanId.isBlank()) return@forEach
                val itemUri = "ytmusic:playlist:$cleanId"
                val ownerClean = pl.owner?.trim()?.takeIf { o ->
                    o.isNotBlank() &&
                        !o.equals("YouTube Music", ignoreCase = true) &&
                        !o.equals("YT Music", ignoreCase = true)
                }
                val sub = listOfNotNull(
                    ownerClean,
                    pl.trackCount.takeIf { it > 0 }?.let { "$it треков" },
                ).joinToString(" · ").ifBlank { "Плейлист" }
                out += HubLibraryItem(
                    id = cleanId,
                    uri = itemUri,
                    name = pl.name,
                    subtitle = sub,
                    coverUri = pl.images.best(250)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    isPlaylist = true,
                    isPinnedLiked = false,
                    isServicePinned = false,
                    isDownloaded = false,
                    lastOpenedAt = source.lastOpenedAt(itemUri),
                    kind = HubLibraryKind.PLAYLIST,
                )
            }
            bucket.ytmAlbums.orEmpty().forEach { al ->
                if (!al.uri.startsWith("ytmusic:album:")) return@forEach
                val cleanId = al.uri.substringAfterLast(':')
                if (cleanId.isBlank()) return@forEach
                val itemUri = "ytmusic:album:$cleanId"
                val artistText = al.artists.joinToString(", ") { it.name }
                out += HubLibraryItem(
                    id = cleanId,
                    uri = itemUri,
                    name = al.name,
                    subtitle = artistText.ifBlank { "Альбом" },
                    coverUri = al.images.best(250)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    isPlaylist = false,
                    isDownloaded = false,
                    lastOpenedAt = source.lastOpenedAt(itemUri),
                    artists = artistText,
                    kind = HubLibraryKind.ALBUM,
                )
            }
            bucket.ytmArtists.orEmpty().forEach { ar ->
                if (!ar.uri.startsWith("ytmusic:artist:")) return@forEach
                val cleanId = ar.uri.substringAfterLast(':')
                if (cleanId.isBlank()) return@forEach
                val itemUri = "ytmusic:artist:$cleanId"
                out += HubLibraryItem(
                    id = cleanId,
                    uri = itemUri,
                    name = ar.name,
                    subtitle = "Исполнитель",
                    coverUri = ar.images.best(250)?.url.orEmpty(),
                    service = ServiceSource.YTM,
                    isPlaylist = false,
                    isDownloaded = false,
                    lastOpenedAt = source.lastOpenedAt(itemUri),
                    kind = HubLibraryKind.ARTIST,
                )
            }
        }

        return out.distinctBy { "${it.service}:${it.kind}:${it.uri}" }
    }
}

object HubLibraryStore {
    private val defaultSource = DefaultHubLibrarySource()
    private val controller = HubLibraryStoreController(defaultSource)

    val state: StateFlow<HubLibraryState> get() = controller.state

    fun init(context: Context) {
        defaultSource.initPrefs(context)
    }

    fun activateAccount(accountKey: String, account: AccountStatus): HubLibraryState =
        controller.activateAccount(accountKey, account)

    suspend fun refresh(accountKey: String, account: AccountStatus, force: Boolean = false) =
        controller.refresh(accountKey, account, force)

    fun updateOfflineInputs(
        accountKey: String,
        trackedCollections: Collection<CollectionCompositionInput>,
        downloadedTrackIds: Set<String>,
    ): HubLibraryState = controller.updateOfflineInputs(accountKey, trackedCollections, downloadedTrackIds)

    fun saveScrollPosition(accountKey: String, index: Int, offset: Int) =
        controller.saveScrollPosition(accountKey, index, offset)

    fun togglePin(accountKey: String, rawUri: String): HubLibraryState =
        controller.togglePin(accountKey, rawUri)

    fun setPinned(accountKey: String, rawUri: String, pinned: Boolean): HubLibraryState =
        controller.setPinned(accountKey, rawUri, pinned)

    fun setGridMode(accountKey: String, isGrid: Boolean): HubLibraryState =
        controller.setGridMode(accountKey, isGrid)

    fun setSort(accountKey: String, sort: HubLibrarySort): HubLibraryState =
        controller.setSort(accountKey, sort)

    fun updateYtmLikedAvailableCount(
        accountKey: String,
        ytmAccountKey: String?,
        count: Int,
        declaredCount: Int? = null,
        exhausted: Boolean = true,
    ): HubLibraryState? = controller.updateYtmLikedAvailableCount(
        accountKey = accountKey,
        ytmAccountKey = ytmAccountKey,
        count = count,
        declaredCount = declaredCount,
        exhausted = exhausted,
    )

    fun clearAccount(accountKey: String) = controller.clearAccount(accountKey)

    fun clearOnSignOut(spotify: Boolean = true, ytm: Boolean = true) =
        controller.clearOnSignOut(spotify, ytm)

    fun clear() = controller.clear()
}

/**
 * Builds a stable cache/bucket key for [HubLibraryStore] bound to each service's stable account/channel
 * identity rather than mutable display names. Temporarily blank IDs are isolated in their own
 * `pending-*` namespace so they never collide with ID-bound buckets.
 */
fun buildLibraryIdentityKey(account: AccountStatus): String {
    val spPart = if (!account.spotifyConnected) {
        "sp:0"
    } else {
        val id = account.spotifyAccountId?.trim().orEmpty()
        val name = account.spotifyUser?.trim().orEmpty()
        when {
            id.isNotEmpty() -> "sp:1:id:$id"
            name.isNotEmpty() -> "sp:1:pending-name:$name"
            else -> "sp:1:pending-anon"
        }
    }
    val ytmPart = if (!account.ytmConnected) {
        "ytm:0"
    } else {
        val key = account.ytmAccountKey?.trim().orEmpty()
        val name = account.ytmUser?.trim().orEmpty()
        when {
            key.isNotEmpty() -> "ytm:1:id:$key"
            name.isNotEmpty() -> "ytm:1:pending-name:$name"
            else -> "ytm:1:pending-anon"
        }
    }
    return "$spPart|$ytmPart"
}
