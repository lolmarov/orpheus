package com.music.spotui.ui.screens

import android.app.Application
import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.data.api.Api
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.CrossServiceSearchBridge
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import com.music.spotui.ui.viewmodel.SearchViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HubSearchCatalogAuditTest {

    @Before
    fun setUp() {
        SearchViewModel.clearCache()
        CrossServiceSearchBridge.clearPreference()
        CrossServiceSearchBridge.consumePendingSearch()
    }

    @After
    fun tearDown() {
        SearchViewModel.clearCache()
        CrossServiceSearchBridge.clearPreference()
        CrossServiceSearchBridge.consumePendingSearch()
    }

    @Test
    fun clearsPreferredServiceWhenUserManuallyEditsOrClearsQuery() {
        CrossServiceSearchBridge.requestSearch("Midnight City", ServiceSource.YTM)
        val req = CrossServiceSearchBridge.consumePendingSearch()
        val initialPreferred = req?.preferredService
        assertEquals(ServiceSource.YTM, initialPreferred)

        // Pressing IME search on unchanged query keeps preference.
        assertEquals(
            ServiceSource.YTM,
            nextPreferredServiceOnQueryInput(initialPreferred, "Midnight City", "Midnight City"),
        )

        // Manual edit clears both UI preferredService and CrossServiceSearchBridge preference.
        val afterEdit = nextPreferredServiceOnQueryInput(initialPreferred, "Midnight City", "Midnight")
        assertNull(afterEdit)
        assertNull(CrossServiceSearchBridge.peekPreferredServiceForSearch())

        // Clearing query to blank clears preference too.
        CrossServiceSearchBridge.requestSearch("Another", ServiceSource.SPOTIFY)
        CrossServiceSearchBridge.consumePendingSearch()
        val afterClear = nextPreferredServiceOnQueryInput(ServiceSource.SPOTIFY, "Another", "")
        assertNull(afterClear)
        assertNull(CrossServiceSearchBridge.peekPreferredServiceForSearch())
    }

    @Test
    fun crossServiceDispatchResetsHubFilterWithoutPrematureSearchOnStaleQuery() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val queriesExecuted = mutableListOf<Pair<String, YtmSearchFilter>>()
        val vm = SearchViewModel(
            repository = AppRepository(Api(app)),
            currentSongState = CurrentSongState(),
            dualSearchProvider = { q, _, _, filter ->
                queriesExecuted += q to filter
                DualSearchResult(spotifyConnected = true, ytmConnected = true, ytm = ServiceSearchBucket())
            },
            suggestionProvider = { _, _, _, _ -> emptyList() },
            modeProvider = { AppMode.HUB },
        )

        // Simulate prior search under VIDEOS filter before entering from cross-service menu.
        vm.query = "stale old query"
        vm.hubFilter = HubSearchFilter.VIDEOS

        CrossServiceSearchBridge.requestSearch("new target song", ServiceSource.YTM)
        val crossReq = CrossServiceSearchBridge.consumePendingSearch()
        val resolvedPreferred = dispatchCrossServiceOrResumeSearch(crossReq, vm.query, vm)

        withTimeout(3_000) {
            while (queriesExecuted.isEmpty()) delay(20)
        }
        delay(350)

        assertEquals(ServiceSource.YTM, resolvedPreferred)
        assertEquals(HubSearchFilter.ALL, vm.hubFilter)
        assertEquals(listOf("new target song" to YtmSearchFilter.ALL), queriesExecuted)
    }

    @Test
    fun selectHubFilterDoesNotFireSearchDualWhenQueryIsBlankOrFilterUnchanged() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        val queriesExecuted = mutableListOf<String>()
        val vm = SearchViewModel(
            repository = AppRepository(Api(app)),
            currentSongState = CurrentSongState(),
            dualSearchProvider = { q, _, _, _ ->
                queriesExecuted += q
                DualSearchResult()
            },
            suggestionProvider = { _, _, _, _ -> emptyList() },
            modeProvider = { AppMode.HUB },
        )

        // Blank query: switching filter must not trigger searchDual.
        vm.selectHubFilter(HubSearchFilter.VIDEOS)
        delay(100)
        assertEquals(HubSearchFilter.VIDEOS, vm.hubFilter)
        assertEquals(emptyList<String>(), queriesExecuted)

        // Same filter with non-blank query: unchanged filter must not trigger searchDual.
        vm.query = "Daft Punk"
        vm.selectHubFilter(HubSearchFilter.VIDEOS)
        delay(100)
        assertEquals(emptyList<String>(), queriesExecuted)
    }
}
