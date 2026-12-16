package com.music.spotui.ui.viewmodel

import android.app.Application
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.SearchResults
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SearchViewModelAuditTest {

    private fun song(id: Int, title: String) = SongsModel(
        id = id,
        title = title,
        album = "Album",
        singer = "Artist",
        coverUri = "",
        url = "spotify:track:$id",
        spotifyTrackId = id.toString(),
    )

    private fun viewModel(
        searchProvider: (String) -> kotlinx.coroutines.flow.Flow<Response<SearchResults>> = { flowOf(Response.Success(SearchResults())) },
        dualSearchProvider: suspend (String, Boolean, Boolean, app.myspoti.ytmusic.YtmSearchFilter) -> DualSearchResult = { _, _, _, _ -> DualSearchResult() },
        suggestionProvider: suspend (String, Int, Boolean, Boolean) -> List<String> = { _, _, _, _ -> emptyList() },
        mode: AppMode = AppMode.HUB,
    ): SearchViewModel {
        val app = RuntimeEnvironment.getApplication()
        return SearchViewModel(
            repository = AppRepository(Api(app)),
            currentSongState = CurrentSongState(),
            searchProvider = searchProvider,
            dualSearchProvider = dualSearchProvider,
            suggestionProvider = suggestionProvider,
            modeProvider = { mode },
        )
    }

    private suspend fun waitFor(timeoutMs: Long = 4_000, condition: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!condition()) delay(20)
        }
    }

    @Test
    fun spotifyRetryBypassesTheRecentSearchCache() = runBlocking {
        SearchViewModel.clearCache()
        var calls = 0
        val vm = viewModel(
            searchProvider = {
                calls++
                val written = if (calls == 1) song(1, "First") else song(2, "Second")
                flowOf(Response.Success(SearchResults(songs = listOf(written))))
            },
            mode = AppMode.SPOTIFY,
        )
        vm.search("hello")
        waitFor { calls == 1 && (vm.results.value as? Response.Success)?.data?.songs?.firstOrNull()?.title == "First" }
        // Let the finished search reach the recent cache.
        waitFor { calls == 1 }
        delay(80)

        vm.retry()
        waitFor { calls == 2 && (vm.results.value as? Response.Success)?.data?.songs?.firstOrNull()?.title == "Second" }
        assertEquals(2, calls)
    }

    @Test
    fun changingHubFilterCancelsStaleSuggestions() = runBlocking {
        SearchViewModel.clearCache()
        val first = CompletableDeferred<List<String>>()
        val second = CompletableDeferred<List<String>>()
        val started = mutableListOf<String>()
        val vm = viewModel(
            dualSearchProvider = { _, _, _, _ -> DualSearchResult(spotifyConnected = true, ytmConnected = true) },
            suggestionProvider = { query, _, _, _ ->
                val request = synchronized(started) {
                    started += query
                    if (started.size == 1) first else second
                }
                request.await()
            },
            mode = AppMode.HUB,
        )
        vm.search("abc")
        waitFor { synchronized(started) { started.size == 1 } }

        vm.selectHubFilter(com.music.spotui.ui.screens.HubSearchFilter.VIDEOS)
        waitFor { synchronized(started) { started.size >= 2 } }
        second.complete(listOf("new"))
        waitFor { vm.dualSuggestions.value == listOf("new") }

        first.complete(listOf("old"))
        delay(120)
        assertEquals(listOf("new"), vm.dualSuggestions.value)
    }
}
