package com.music.spotui.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.Playlist
import app.myspoti.host.android.MyspotiRuntime
import app.myspoti.ytmusic.YtmParse
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.CategoryShelf
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.repository.AccountRepository
import com.music.spotui.data.repository.CategoryCatalogPort
import com.music.spotui.data.repository.DualCategoryLoader
import com.music.spotui.data.repository.DualCategoryState
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.di.Graph
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private class DefaultCategoryCatalogPort : CategoryCatalogPort {
    override val spotifyConnected: Boolean
        get() = AccountRepository.status.value.spotifyConnected

    override val ytmConnected: Boolean
        get() = AccountRepository.status.value.ytmConnected

    override val isSpotifyReady: Boolean
        get() = MyspotiRuntime.api.ready.value

    override suspend fun awaitSpotifyReady(timeoutMs: Long): Boolean =
        MyspotiRuntime.api.ready.value ||
            withTimeoutOrNull(timeoutMs) { MyspotiRuntime.api.ready.first { it } } != null

    override suspend fun spotifyCategories(): List<Category> =
        MyspotiRuntime.api.home.categories()

    override suspend fun spotifyCategoryPage(uri: String): BrowsePage? =
        MyspotiRuntime.api.home.category(uri)

    override suspend fun spotifySearchPlaylists(query: String, limit: Int): List<Playlist> =
        MyspotiRuntime.api.search.playlists(query, limit = limit).items

    override suspend fun ytmBrowseSection(browseId: String, params: String?): YtmParse.YtmHomePage? =
        YtmSessionManager.library.browseSection(browseId, params)

    override suspend fun ytmSearchPlaylists(query: String, limit: Int): List<Playlist> =
        YtmSessionManager.metadata.playlists(query, 0, limit).items
}

class CategoryViewModel constructor(private val repository: AppRepository = Graph.repository) : ViewModel() {

    private val _playlists: MutableStateFlow<Response<List<LibraryEntry>>> = MutableStateFlow(Response.Loading())
    val playlists: StateFlow<Response<List<LibraryEntry>>> = _playlists

    private val _shelves: MutableStateFlow<Response<List<CategoryShelf>>> = MutableStateFlow(Response.Loading())
    val shelves: StateFlow<Response<List<CategoryShelf>>> = _shelves

    private val _hubCatalog = MutableStateFlow(DualCategoryState())
    val hubCatalog: StateFlow<DualCategoryState> = _hubCatalog

    private val catalogLoader = DualCategoryLoader(DefaultCategoryCatalogPort(), Dispatchers.IO)
    private var genreKey: String? = null
    @Volatile
    private var hubCatalogKey: String? = null
    private var loadJob: Job? = null
    private var hubCatalogJob: Job? = null

    fun load(genre: String) {
        if (genreKey == genre) return
        genreKey = genre
        loadJob?.cancel()
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            repository.provideCategoryShelves(genre).collect { resp ->
                _shelves.value = resp
                _playlists.value = when (resp) {
                    is Response.Loading -> Response.Loading()
                    is Response.Error -> Response.Error(resp.error)
                    is Response.Success -> Response.Success(
                        resp.data.flatMap { it.entries }.distinctBy { it.uri },
                    )
                }
            }
        }
    }

    fun loadHubCatalog(
        genre: String,
        title: String,
        browseId: String = "",
        params: String = "",
        force: Boolean = false,
    ) {
        val key = "$genre|$title|$browseId|$params"
        if (!force && hubCatalogKey == key && _hubCatalog.value.sections.isNotEmpty()) return
        val keyChanged = hubCatalogKey != key
        hubCatalogKey = key
        hubCatalogJob?.cancel()
        _hubCatalog.value = if (keyChanged) {
            DualCategoryState(loading = true, sections = emptyList())
        } else {
            _hubCatalog.value.copy(loading = true)
        }
        hubCatalogJob = viewModelScope.launch(Dispatchers.IO) {
            val sections = runCatching {
                catalogLoader.load(
                    genre = genre,
                    title = title,
                    browseId = browseId,
                    params = params,
                    exploreState = DualHomeRepository.exploreState.value,
                )
            }.onFailure { if (it is CancellationException) throw it }
                .getOrDefault(emptyList())
            if (hubCatalogKey == key) {
                _hubCatalog.value = DualCategoryState(loading = false, sections = sections)
            }
        }
    }
}
