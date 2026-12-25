package com.music.spotui.ui.viewmodel

import com.music.spotui.di.Graph
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.DualCatalogService
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

class SearchViewModel constructor(
    private val repository: AppRepository = Graph.repository,
    private val currentSongState: CurrentSongState = Graph.currentSongState,
    private val searchProvider: suspend (String) -> Flow<Response<SearchResults>> = { repository.searchEverything(it) },
    private val dualSearchProvider: suspend (String, Boolean, Boolean, YtmSearchFilter) -> DualSearchResult = DEFAULT_DUAL_SEARCH_PROVIDER,
    private val suggestionProvider: suspend (String, Int, Boolean, Boolean) -> List<String> = { q, limit, sp, yt ->
        DualCatalogService.suggestions(q, limit, includeSpotify = sp, includeYtm = yt)
    },
    private val modeProvider: () -> AppMode = { AppModePref.mode },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val dualSearchFlowProvider: ((String, Boolean, Boolean, YtmSearchFilter, Long) -> Flow<DualSearchResult>)? = null,
    private val onSearchEvent: (stage: String, reqId: Long, metrics: Map<String, String>) -> Unit = { stage, reqId, metrics ->
        runCatching {
            app.myspoti.host.android.Logbook.event(category = "search", stage = stage, transitionId = reqId, metrics = metrics)
        }
    },
) : ViewModel() {

    private val _songs : MutableStateFlow<Response<List<SongsModel>>> = MutableStateFlow(Response.Loading())
    val songs : StateFlow<Response<List<SongsModel>>> = _songs

    private val _results : MutableStateFlow<Response<SearchResults>> = MutableStateFlow(Response.Success(SearchResults()))
    val results : StateFlow<Response<SearchResults>> = _results

    private val _dualResults = MutableStateFlow(DualSearchResult())
    val dualResults: StateFlow<DualSearchResult> = _dualResults

    private val _dualLoading = MutableStateFlow(false)
    val dualLoading: StateFlow<Boolean> = _dualLoading

    private val _dualError = MutableStateFlow(false)
    val dualError: StateFlow<Boolean> = _dualError

    private val _dualSuggestions = MutableStateFlow<List<String>>(emptyList())
    val dualSuggestions: StateFlow<List<String>> = _dualSuggestions

    val likeState = currentSongState.likeState

    val currentSongId: State<Int> get() = currentSongState.songId


    fun updateLikeState(likeState : Boolean){
        currentSongState.updateLikeState(likeState)
    }

    private var searchJob: Job? = null
    private var dualSearchJob: Job? = null
    private var dualSuggestionsJob: Job? = null
    private var suggestionsToken = 0L
    private var dualSearchToken = 0L
    private val _activeRequestId = MutableStateFlow(0L)
    val activeRequestId: StateFlow<Long> = _activeRequestId

    /** What is typed and the chip picked: kept here so they are still there back from a result. */
    var query by androidx.compose.runtime.mutableStateOf("")
    var filter by androidx.compose.runtime.mutableStateOf(com.music.spotui.ui.screens.SearchFilter.Top)
    var hubFilter by androidx.compose.runtime.mutableStateOf(com.music.spotui.ui.screens.HubSearchFilter.ALL)

    /** Runs the last search again (after an error or readiness change), bypassing cached results. */
    fun retry() {
        if (modeProvider() != AppMode.SPOTIFY) {
            searchJob?.cancel()
            dualSearchJob?.cancel()
            dualSuggestionsJob?.cancel()
            val q = query.trim()
            if (q.isNotBlank()) {
                val scope = currentDualScope()
                RecentDualSearches.remove(scope.scopeKey, q)
            }
            searchDual(query, immediate = true)
        } else {
            RecentSearches.remove(query)
            search(query)
        }
    }

    fun selectHubFilter(chip: com.music.spotui.ui.screens.HubSearchFilter) {
        if (hubFilter == chip) return
        hubFilter = chip
        if (modeProvider() != AppMode.SPOTIFY && query.isNotBlank()) {
            dualSearchJob?.cancel()
            dualSuggestionsJob?.cancel()
            searchDual(query, immediate = true)
        }
    }

    init {
        // Start empty — results come from live searches, not the rate-limited
        // personalized top-tracks feed (which returned 429 and blanked the screen).
        _songs.value = Response.Success(emptyList())
    }

    fun updateQueue(songs: List<SongsModel>) = currentSongState.updateQueue(songs)

    /**
     * Start playback of a single search result as a *radio*, the way Spotify does:
     * the queue becomes just this track, then Spotify-recommended tracks (seeded from
     * it) are appended as they load — instead of queuing the rest of the search list
     * (which made playback "just go down the search results"). The append is skipped
     * if the user has since started something else.
     */
    fun startRadioFromSong(song: SongsModel) {
        currentSongState.updateQueue(listOf(song))
        val seed = song.spotifyTrackId
        if (seed.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val recs = repository.provideRecommendations(listOf(seed))
            val current = currentSongState.queue.value
            // Only extend if this radio is still the active queue (user didn't tap away).
            if (current.size == 1 && current.first().id == song.id) {
                val fresh = recs.filter { it.id != song.id }
                if (fresh.isNotEmpty()) currentSongState.updateQueue(current + fresh)
            }
        }
    }

    fun updateSongState(coverUri: String, title: String, singer: String, playingState: Boolean, songId : Int, songIndex : Int = 0, album : String = "") {
        currentSongState.updateSongState(coverUri, title, singer, playingState, songId, songIndex, album)
    }

    fun search(query: String) {
        searchInternal(query, immediate = false)
    }

    /** Confirms a query (IME action, recent, chip, suggestion) bypassing the typing debounce. */
    fun submitSearch(query: String) {
        searchInternal(query, immediate = true)
    }

    private fun searchInternal(query: String, immediate: Boolean) {
        this.query = query
        searchJob?.cancel()
        dualSearchJob?.cancel()
        dualSuggestionsJob?.cancel()
        if (modeProvider() != AppMode.SPOTIFY) {
            searchDual(query, immediate = immediate)
        }
        // Typed again lately (back to a shorter text, a retyped word): the results of then, at once.
        RecentSearches.get(query)?.let { cached ->
            _results.value = Response.Success(cached)
            _songs.value = Response.Success(cached.songs)
            return
        }
        if (modeProvider() != AppMode.SPOTIFY) return
        searchJob = viewModelScope.launch(ioDispatcher) {
            delay(300) // the debounce: a result per pause in typing, not per letter
            var last: SearchResults? = null
            searchProvider(query).collect { result ->
                // While the next results load, the last ones stay on screen.
                val keep = result is Response.Loading && (_results.value as? Response.Success)?.data?.let { it != SearchResults() } == true
                if (!keep) _results.value = result
                if (result is Response.Success) last = result.data
                // Keep the legacy songs flow in sync for any remaining consumers.
                _songs.value = when (result) {
                    is Response.Success -> Response.Success(result.data.songs)
                    is Response.Error -> Response.Error(result.error)
                    is Response.Loading -> Response.Loading()
                }
            }
            // Only a search that ran to its end (not one cut by the next letter, nor an error) is remembered.
            last?.let { RecentSearches.put(query, it) }
        }
    }

    internal data class DualScope(
        val scopeKey: String,
        val includeSpotify: Boolean,
        val includeYtm: Boolean,
        val ytmFilter: YtmSearchFilter,
    )

    private fun currentDualScope(preferred: com.music.spotui.data.repository.ServiceSource? =
        com.music.spotui.data.repository.CrossServiceSearchBridge.peekPreferredServiceForSearch()
    ): DualScope = resolveDualScope(
        mode = modeProvider(),
        hubFilter = hubFilter,
        spotifyConnected = AccountRepository.status.value.spotifyConnected,
        ytmConnected = AccountRepository.status.value.ytmConnected,
        preferred = preferred,
    )

    private fun searchDual(query: String, immediate: Boolean = false) {
        val q = query.trim()
        if (q.isBlank()) {
            suggestionsToken++
            dualSearchToken++
            dualSuggestionsJob?.cancel()
            dualSearchJob?.cancel()
            _dualLoading.value = false
            _dualError.value = false
            _dualResults.value = DualSearchResult()
            _dualSuggestions.value = emptyList()
            return
        }
        val (scopeKey, includeSpotify, includeYtm, ytmFilter) = currentDualScope(
            com.music.spotui.data.repository.CrossServiceSearchBridge.takePreferredServiceForSearch(),
        )
        val ytmEpoch = YtmSessionManager.sessionEpoch
        val clearGen = ytmCacheClearGen
        val reqToken = ++dualSearchToken
        _activeRequestId.value = reqToken
        val startedNs = System.nanoTime()
        onSearchEvent("start", reqToken, mapOf("immediate" to immediate.toString(), "scope" to scopeKey))
        val token = ++suggestionsToken
        dualSuggestionsJob?.cancel()
        dualSuggestionsJob = viewModelScope.launch(ioDispatcher) {
            if (!immediate) delay(180)
            val hits = runCatching {
                suggestionProvider(q, 8, includeSpotify, includeYtm)
            }
                .onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            if (token != suggestionsToken) return@launch
            if (includeYtm && (!YtmSessionManager.isCurrentEpoch(ytmEpoch) || ytmCacheClearGen != clearGen)) return@launch
            _dualSuggestions.value = hits
            onSearchEvent("suggestions_done", reqToken, mapOf("dtMs" to ((System.nanoTime() - startedNs) / 1_000_000L).toString(), "count" to hits.size.toString()))
        }

        RecentDualSearches.get(scopeKey, q)?.let { cached ->
            _dualLoading.value = false
            _dualError.value = false
            _dualResults.value = if (cached.query.isBlank()) cached.copy(query = q) else cached
            onSearchEvent("cache_hit", reqToken, mapOf("dtMs" to ((System.nanoTime() - startedNs) / 1_000_000L).toString()))
            return
        }
        _dualLoading.value = true
        _dualError.value = false
        val streamFlow = dualSearchFlowProvider ?: if (dualSearchProvider === DEFAULT_DUAL_SEARCH_PROVIDER) {
            { qr, sp, yt, f, id -> DualCatalogService.searchFlow(qr, includeSpotify = sp, includeYtm = yt, ytmFilter = f, requestId = id) }
        } else null
        dualSearchJob = viewModelScope.launch(ioDispatcher) {
            if (!immediate) delay(280)
            if (reqToken != dualSearchToken) return@launch
            onSearchEvent("debounce_done", reqToken, mapOf("dtMs" to ((System.nanoTime() - startedNs) / 1_000_000L).toString()))
            if (streamFlow != null) {
                var emittedAny = false
                runCatching {
                    streamFlow(q, includeSpotify, includeYtm, ytmFilter, reqToken).collect { res ->
                        if (reqToken != dualSearchToken) return@collect
                        if (includeYtm && (!YtmSessionManager.isCurrentEpoch(ytmEpoch) || ytmCacheClearGen != clearGen)) {
                            onSearchEvent("stale_dropped", reqToken, mapOf("reason" to "ytm_session_changed"))
                            return@collect
                        }
                        val stamped = if (res.query.isBlank()) res.copy(query = q) else res
                        val hasUsefulData = !stamped.spotify.isEmpty || !stamped.ytm.isEmpty
                        if (hasUsefulData || stamped.isComplete) {
                            emittedAny = true
                            _dualResults.value = stamped
                            _dualError.value = stamped.isComplete && stamped.hasFailure && !hasUsefulData
                            onSearchEvent(
                                if (stamped.isComplete) "complete" else "emit_partial",
                                reqToken,
                                mapOf(
                                    "dtMs" to ((System.nanoTime() - startedNs) / 1_000_000L).toString(),
                                    "spTracks" to stamped.spotify.tracks.size.toString(),
                                    "ytTracks" to stamped.ytm.tracks.size.toString(),
                                    "ytVideos" to stamped.ytm.videos.size.toString(),
                                ),
                            )
                        }
                        _dualLoading.value = !stamped.isComplete
                        if (stamped.isComplete) {
                            RecentDualSearches.put(scopeKey, q, stamped)
                        }
                    }
                }.onFailure {
                    if (it is CancellationException) throw it
                    if (reqToken != dualSearchToken) return@onFailure
                    _dualLoading.value = false
                    if (!emittedAny && (!includeYtm || (YtmSessionManager.isCurrentEpoch(ytmEpoch) && ytmCacheClearGen == clearGen))) {
                        _dualError.value = true
                    }
                }
                if (reqToken == dualSearchToken && _dualLoading.value) {
                    _dualLoading.value = false
                }
            } else {
                runCatching {
                    dualSearchProvider(q, includeSpotify, includeYtm, ytmFilter)
                }
                    .onSuccess { res ->
                        if (reqToken != dualSearchToken) return@onSuccess
                        if (includeYtm && (!YtmSessionManager.isCurrentEpoch(ytmEpoch) || ytmCacheClearGen != clearGen)) {
                            _dualLoading.value = false
                            return@onSuccess
                        }
                        val stamped = if (res.query.isBlank()) res.copy(query = q) else res
                        _dualResults.value = stamped
                        _dualLoading.value = false
                        _dualError.value = stamped.hasFailure && stamped.spotify.isEmpty && stamped.ytm.isEmpty
                        RecentDualSearches.put(scopeKey, q, stamped)
                    }
                    .onFailure {
                        if (it is CancellationException) throw it
                        if (reqToken != dualSearchToken) return@onFailure
                        _dualLoading.value = false
                        if (!includeYtm || (YtmSessionManager.isCurrentEpoch(ytmEpoch) && ytmCacheClearGen == clearGen)) {
                            _dualError.value = true
                        }
                    }
            }
        }
    }

    private object RecentDualSearches {
        private val store = DualSearchCache()

        fun get(scope: String, query: String): DualSearchResult? = store.get(scope, query)
        fun put(scope: String, query: String, results: DualSearchResult) = store.put(scope, query, results)
        fun remove(scope: String, query: String) = store.remove(scope, query)
        fun clearYtm() = store.clearYtm()
        fun clear() = store.clear()
    }

    /** The last searches by their text, for a few minutes; shared by every instance. */
    private object RecentSearches {
        private const val KEEP = 20
        private const val FRESH_MS = 3 * 60_000L
        private val map = object : LinkedHashMap<String, Pair<Long, SearchResults>>(24, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, SearchResults>>) = size > KEEP
        }

        @Synchronized fun get(query: String): SearchResults? =
            map[key(query)]?.takeIf { System.currentTimeMillis() - it.first < FRESH_MS }?.second

        @Synchronized fun put(query: String, results: SearchResults) {
            if (results != SearchResults()) map[key(query)] = System.currentTimeMillis() to results
        }

        @Synchronized fun remove(query: String) {
            map.remove(key(query))
        }

        @Synchronized fun clear() {
            map.clear()
        }

        private fun key(query: String) = query.trim().lowercase()
    }

    companion object {
        @Volatile private var ytmCacheClearGen = 0L

        internal val DEFAULT_DUAL_SEARCH_PROVIDER: suspend (String, Boolean, Boolean, YtmSearchFilter) -> DualSearchResult = { q, sp, yt, filter ->
            DualCatalogService.search(q, includeSpotify = sp, includeYtm = yt, ytmFilter = filter)
        }

        internal fun resolveDualScope(
            mode: AppMode,
            hubFilter: com.music.spotui.ui.screens.HubSearchFilter,
            spotifyConnected: Boolean,
            ytmConnected: Boolean,
            preferred: com.music.spotui.data.repository.ServiceSource?,
        ): DualScope {
            val includeSpotify = mode == AppMode.HUB &&
                hubFilter != com.music.spotui.ui.screens.HubSearchFilter.VIDEOS &&
                (spotifyConnected || preferred == com.music.spotui.data.repository.ServiceSource.SPOTIFY)
            val includeYtm = mode == AppMode.YTM ||
                ytmConnected ||
                (mode == AppMode.HUB && preferred == com.music.spotui.data.repository.ServiceSource.YTM)
            val ytmFilter = hubFilter.toYtmFilter()
            return DualScope(
                scopeKey = "${mode.name}:$includeSpotify:$includeYtm:${ytmFilter.name}",
                includeSpotify = includeSpotify,
                includeYtm = includeYtm,
                ytmFilter = ytmFilter,
            )
        }

        fun clearYtmCache() {
            ytmCacheClearGen++
            RecentDualSearches.clearYtm()
        }

        fun clearCache() {
            RecentDualSearches.clear()
            RecentSearches.clear()
            com.music.spotui.data.repository.CrossServiceSearchBridge.clearPreference()
        }

        internal inline fun <T> runCancellable(block: () -> T): Result<T> =
            runCatching(block).onFailure { if (it is CancellationException) throw it }
    }
}

/**
 * Short-lived LRU search cache for [DualSearchResult] that refuses to cache partial failures
 * or empty responses from a connected service, and isolates entries by mode/service scope.
 */
internal class DualSearchCache(
    private val keep: Int = 20,
    private val freshMs: Long = 3 * 60_000L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) {
    private val map = object : LinkedHashMap<String, Pair<Long, DualSearchResult>>(24, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, DualSearchResult>>) = size > keep
    }

    @Synchronized
    fun get(scope: String, query: String): DualSearchResult? =
        map[cacheKey(scope, query)]?.takeIf { nowMs() - it.first < freshMs }?.second

    @Synchronized
    fun put(scope: String, query: String, results: DualSearchResult) {
        if (!results.isCacheable) return
        val k = cacheKey(scope, query)
        if (k.isBlank()) return
        map[k] = nowMs() to results
    }

    @Synchronized
    fun remove(scope: String, query: String) {
        val k = cacheKey(scope, query)
        if (k.isNotBlank()) map.remove(k)
    }

    /** Removes entries containing YouTube Music results while keeping Spotify-only entries intact. */
    @Synchronized
    fun clearYtm() {
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val res = iter.next().value.second
            if (res.ytmConnected || !res.ytm.isEmpty) {
                iter.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        map.clear()
    }

    private fun cacheKey(scope: String, query: String): String {
        val q = query.trim().lowercase()
        return if (q.isBlank()) "" else "$scope|$q"
    }
}
