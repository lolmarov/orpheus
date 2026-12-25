package com.music.spotui.ui.viewmodel

import android.app.Application
import com.music.spotui.data.api.Api
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.CurrentSongState
import com.music.spotui.ui.repository.AppRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SearchViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun runCancellableRethrowsCancellationAndWrapsRegularFailures() {
        val ok = SearchViewModel.runCancellable { 42 }
        assertEquals(42, ok.getOrNull())

        val failed = SearchViewModel.runCancellable<Int> { throw IOException("network down") }
        assertTrue(failed.isFailure)
        assertTrue(failed.exceptionOrNull() is IOException)

        var rethrown = false
        try {
            SearchViewModel.runCancellable<Int> { throw CancellationException("typing updated") }
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue(rethrown)
    }

    @Test
    fun clearCacheCompletesCleanly() {
        SearchViewModel.clearCache()
    }

    @Test
    fun submitSearchDispatchesImmediatelyAndIgnoresStaleEmissions() = runTest {
        val oldGate = CompletableDeferred<Unit>()
        val events = ArrayList<Pair<String, Long>>()
        val vm = SearchViewModel(
            repository = AppRepository(Api(RuntimeEnvironment.getApplication())),
            currentSongState = CurrentSongState(),
            modeProvider = { AppMode.HUB },
            ioDispatcher = testDispatcher,
            suggestionProvider = { _, _, _, _ -> emptyList() },
            dualSearchFlowProvider = { q, _, _, _, _ ->
                flow {
                    if (q == "old") {
                        oldGate.await()
                        emit(
                            DualSearchResult(
                                query = "old",
                                ytmConnected = true,
                                ytm = ServiceSearchBucket(
                                    tracks = listOf(DualTrackItem("1", "ytmusic:track:11111111111", "Stale", "A", "", "", 0L, ServiceSource.YTM, "")),
                                ),
                            ),
                        )
                    } else {
                        emit(
                            DualSearchResult(
                                query = q,
                                ytmConnected = true,
                                ytm = ServiceSearchBucket(
                                    tracks = listOf(DualTrackItem("2", "ytmusic:track:22222222222", "Fresh", "A", "", "", 0L, ServiceSource.YTM, "")),
                                ),
                            ),
                        )
                    }
                }
            },
            onSearchEvent = { stage, reqId, _ -> events += stage to reqId },
        )

        vm.submitSearch("old")
        val oldReqId = vm.activeRequestId.value
        vm.submitSearch("new")
        val newReqId = vm.activeRequestId.value
        assertTrue(newReqId > oldReqId)
        advanceUntilIdle()
        assertEquals("Fresh", vm.dualResults.value.ytm.tracks.first().title)
        assertFalse(vm.dualLoading.value)

        oldGate.complete(Unit)
        advanceUntilIdle()
        assertEquals("Fresh", vm.dualResults.value.ytm.tracks.first().title)
        assertTrue(events.any { it.first == "complete" && it.second == newReqId })
    }

    @Test
    fun clearYtmCacheRejectsInFlightYtmSearchResults() = runTest {
        val gate = CompletableDeferred<Unit>()
        val vm = SearchViewModel(
            repository = AppRepository(Api(RuntimeEnvironment.getApplication())),
            currentSongState = CurrentSongState(),
            modeProvider = { AppMode.YTM },
            ioDispatcher = testDispatcher,
            suggestionProvider = { _, _, _, _ -> emptyList() },
            dualSearchFlowProvider = { q, _, _, _, _ ->
                flow {
                    gate.await()
                    emit(
                        DualSearchResult(
                            query = q,
                            ytmConnected = true,
                            ytm = ServiceSearchBucket(
                                tracks = listOf(DualTrackItem("3", "ytmusic:track:33333333333", "OldAccount", "A", "", "", 0L, ServiceSource.YTM, "")),
                            ),
                        ),
                    )
                }
            },
        )

        vm.submitSearch("account")
        testScheduler.runCurrent()
        SearchViewModel.clearYtmCache()
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.dualResults.value.ytm.isEmpty)
    }
}
