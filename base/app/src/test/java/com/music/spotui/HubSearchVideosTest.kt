package com.music.spotui

import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.screens.HubSearchFilter
import com.music.spotui.ui.screens.HubSearchSectionMode
import com.music.spotui.ui.screens.resolveHubSearchViewState
import com.music.spotui.ui.screens.shouldAutoRetrySpotifySearch
import com.music.spotui.ui.viewmodel.SearchViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubSearchVideosTest {

    private fun spTrack(id: String) = DualTrackItem(
        id = id,
        uri = "spotify:track:$id",
        title = "Spotify $id",
        artist = "Artist",
        service = ServiceSource.SPOTIFY,
        playUrl = "spotify:track:$id",
    )

    private fun ytVideo(id: String) = VideoClipItem(
        videoId = id,
        title = "Clip $id",
        subtitle = "Artist",
        thumbnailUrl = "",
        service = ServiceSource.YTM,
    )

    @Test
    fun videosFilterExcludesSpotifyCompletelyEvenWithStaleSpotifyResultsOrFailures() {
        val dual = DualSearchResult(
            spotifyConnected = true,
            ytmConnected = true,
            spotify = ServiceSearchBucket(tracks = listOf(spTrack("s1"))),
            ytm = ServiceSearchBucket(videos = listOf(ytVideo("v1"), ytVideo("v2"))),
            spotifyFailed = true,
            ytmFailed = false,
        )

        val state = resolveHubSearchViewState(
            dual = dual,
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = true, // ViewModel sets failed if Spotify failed & both buckets look partial
            isQueryStale = false,
        )

        assertFalse(state.showSpotifySection)
        assertTrue(state.showYtmSection)
        assertFalse(state.showSpotifyQuietFooter)
        assertFalse(state.showYtmQuietFooter)
        assertFalse(state.showAllEmpty)
        assertFalse(state.showTopLevelError)
        assertFalse(state.showYtmConnectPrompt)
        assertEquals(HubSearchSectionMode.YTM_ONLY, state.sectionMode)
        assertEquals(2, state.ytRows.size)
        assertTrue(state.spRows.isEmpty())
    }

    @Test
    fun videosFilterShowsVideoNotFoundWhenYtmHasZeroVideosWithoutSpotifyNoise() {
        val dual = DualSearchResult(
            spotifyConnected = true,
            ytmConnected = true,
            spotify = ServiceSearchBucket(tracks = listOf(spTrack("s1"))),
            ytm = ServiceSearchBucket(tracks = listOf(
                DualTrackItem("yt1", "ytmusic:track:yt1", "Audio Only", "Art", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt1"),
            )),
            spotifyFailed = true, // Spotify error must NOT mask "Видео не найдены"
            ytmFailed = false,
        )

        val state = resolveHubSearchViewState(
            dual = dual,
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = false,
            isQueryStale = false,
        )

        assertFalse(state.showSpotifySection)
        assertTrue(state.showVideosEmpty)
        assertEquals("Видео не найдены", state.emptyTitle)
        assertTrue(state.showSearchEverywhereAction)
        assertFalse(state.showYtmError)
    }

    @Test
    fun videosFilterShowsYtmRetryOnYtmFailureAndConnectPromptWithoutYtmAccount() {
        val failedDual = DualSearchResult(
            spotifyConnected = true,
            ytmConnected = true,
            ytmFailed = true,
        )
        val errState = resolveHubSearchViewState(
            dual = failedDual,
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = true,
            isQueryStale = false,
        )
        assertTrue(errState.showYtmError)
        assertFalse(errState.showSpotifySection)
        assertFalse(errState.showVideosEmpty)

        val noYtmState = resolveHubSearchViewState(
            dual = DualSearchResult(spotifyConnected = true, ytmConnected = false),
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = false,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = false,
            isQueryStale = false,
        )
        assertFalse(noYtmState.showSpotifySection)
        assertTrue(noYtmState.showYtmConnectPrompt)
        assertFalse(noYtmState.showVideosEmpty)
    }

    @Test
    fun switchingBackToAllRestoresBothServicesAndGuardsStaleQueryAndSpotifyAutoRetry() {
        val dual = DualSearchResult(
            spotifyConnected = true,
            ytmConnected = true,
            spotify = ServiceSearchBucket(tracks = listOf(spTrack("s1"))),
            ytm = ServiceSearchBucket(videos = listOf(ytVideo("v1"))),
        )

        val allState = resolveHubSearchViewState(
            dual = dual,
            activeFilter = HubSearchFilter.ALL,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = false,
            isQueryStale = false,
        )
        assertTrue(allState.showSpotifySection)
        assertTrue(allState.showYtmSection)
        assertTrue(allState.bothServices)
        assertEquals(1, allState.spRows.size)
        assertEquals(1, allState.ytRows.size)

        // Stale response from previous query while loading must not show old videos
        val staleWhileLoading = resolveHubSearchViewState(
            dual = dual,
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = true,
            failed = false,
            isQueryStale = true,
        )
        assertTrue(staleWhileLoading.showFullLoading)
        assertTrue(staleWhileLoading.ytRows.isEmpty())

        assertFalse(shouldAutoRetrySpotifySearch(HubSearchFilter.VIDEOS))
        assertTrue(shouldAutoRetrySpotifySearch(HubSearchFilter.ALL))
    }

    @Test
    fun searchViewModelDualScopeExcludesSpotifyWhenVideosFilterActive() {
        val videosScope = SearchViewModel.resolveDualScope(
            mode = AppMode.HUB,
            hubFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            preferred = ServiceSource.SPOTIFY,
        )
        assertFalse("VIDEOS filter must never fire Spotify search", videosScope.includeSpotify)
        assertTrue(videosScope.includeYtm)
        assertEquals(YtmSearchFilter.VIDEOS, videosScope.ytmFilter)

        val allScope = SearchViewModel.resolveDualScope(
            mode = AppMode.HUB,
            hubFilter = HubSearchFilter.ALL,
            spotifyConnected = true,
            ytmConnected = true,
            preferred = null,
        )
        assertTrue(allScope.includeSpotify)
        assertTrue(allScope.includeYtm)
        assertEquals(YtmSearchFilter.ALL, allScope.ytmFilter)
    }
}
