package com.music.spotui.ui.viewmodel

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SearchViewModelTest {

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
}
