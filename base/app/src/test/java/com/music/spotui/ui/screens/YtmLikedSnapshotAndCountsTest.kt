package com.music.spotui.ui.screens

import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.ui.components.HubDownloadVisualState
import com.music.spotui.ui.components.buildHubMetaLine
import com.music.spotui.ui.components.hubDownloadVisualState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmLikedSnapshotAndCountsTest {

    @Test
    fun localDownloadedOnlyPageNeverReportsDownloadedComplete() {
        assertNotEquals(
            HubDownloadVisualState.DOWNLOADED,
            hubDownloadVisualState(
                busy = false,
                downloadedCount = 6,
                totalDownloadable = 6,
                listKeptOffline = true,
                completeSnapshot = false,
            ),
        )
        val refreshingPage = ContextPageModel(
            uri = "ytmusic:collection:liked",
            type = "liked-ytm",
            name = "Любимые",
            coverUri = "",
            tracks = emptyList(),
            metaLine = "обновляем список",
            complete = false,
        )
        val refreshingMeta = buildHubMetaLine(refreshingPage, trackCount = 6, downloadedCount = 6)
        assertTrue("expected refreshing meta: $refreshingMeta", refreshingMeta.contains("обновляем список"))
        assertTrue("expected downloaded count: $refreshingMeta", refreshingMeta.contains("6"))

        val offlinePage = refreshingPage.copy(metaLine = "Показаны только скачанные")
        val offlineMeta = buildHubMetaLine(offlinePage, trackCount = 6, downloadedCount = 6)
        assertTrue("expected local-only meta: $offlineMeta", offlineMeta.contains("показаны только скачанные"))
    }

    @Test
    fun exhaustedYtmLikedPaginationKeepsHeaderMismatchVisibleAndUsesAvailableCount() {
        org.junit.Assert.assertFalse(ytmLikedDisplayComplete(loadedCount = 407, rowComplete = true, headerCount = 490))
        assertEquals(407, ytmLikedTotalCount(loadedCount = 407, pageTotal = 490, hasMore = false))
        assertEquals(
            "407 треков",
            ytmLikedHeaderMetaLine(loadedCount = 407, totalCount = 490, complete = false, exhausted = true),
        )
    }
}
