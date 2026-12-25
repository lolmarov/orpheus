package com.music.spotui.ui.screens

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.components.SHELF_CARD_COVER_SIZE
import com.music.spotui.ui.components.shelfCardCoverUrls
import com.music.spotui.ui.components.shelfCardItemKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryCoverWindowTest {
    private fun card(idx: Int, service: ServiceSource, uri: String, cover: String, id: String = uri) =
        DualRecCard(
            id = id,
            uri = uri,
            title = "Card $idx",
            subtitle = "",
            coverUri = cover,
            service = service,
            kind = MediaKind.PLAYLIST,
        )

    private fun rowWindow(
        cards: List<DualRecCard>,
        visibleKeys: List<Any?>,
        direction: ContextCoverWindow.Direction,
        metered: Boolean = false,
    ): Set<String?> {
        // Exactly what the row passes to items and what WarmRowCovers receives.
        val keys = cards.mapIndexed(::shelfCardItemKey)
        val urls = shelfCardCoverUrls(cards)
        return rowCoverTargets(keys, urls, visibleKeys, direction, metered)
    }

    @Test fun mixedSpotifyAndYtmWindowSkipsBlankCoverAndKeepsMatchingIds() {
        val cards = listOf(
            card(0, ServiceSource.SPOTIFY, "spotify:playlist:1", "https://img.example/sp0.jpg"),
            card(1, ServiceSource.YTM, "ytmusic:playlist:L1", "https://img.example/yt1.jpg", id = "1"),
            card(2, ServiceSource.SPOTIFY, "spotify:playlist:1", ""), // same id as 0, no cover
            card(3, ServiceSource.YTM, "ytmusic:playlist:1", "https://img.example/yt2.jpg", id = "L1"),
            card(4, ServiceSource.SPOTIFY, "spotify:playlist:2", "https://img.example/sp2.jpg"),
            card(5, ServiceSource.YTM, "ytmusic:playlist:L2", "https://img.example/yt3.jpg"),
            card(6, ServiceSource.SPOTIFY, "spotify:playlist:3", "  "), // blank after trim
            card(7, ServiceSource.YTM, "ytmusic:playlist:L3", "https://img.example/yt4.jpg"),
        )
        val keys = cards.mapIndexed(::shelfCardItemKey)
        // Keys stay unique with matching ids across services and with a cover-less slot.
        assertEquals(keys.size, keys.distinct().size)

        // Neighbours of the first tile going down: the next four, the blank slot is skipped but keeps its place.
        assertEquals(
            setOf("https://img.example/yt1.jpg", "https://img.example/yt2.jpg", "https://img.example/sp2.jpg"),
            rowWindow(cards, listOf(keys[0]), ContextCoverWindow.Direction.DOWN),
        )
        // Going up from the last mixed tile: one behind, four ahead, a blank slot contributes nothing.
        assertEquals(
            setOf("https://img.example/yt3.jpg", "https://img.example/yt4.jpg", "https://img.example/yt2.jpg", "https://img.example/sp2.jpg"),
            rowWindow(cards, listOf(keys[6]), ContextCoverWindow.Direction.UP),
        )
        // Metered: only the single nearest tile past the visible one, never the blank one.
        assertEquals(
            setOf("https://img.example/yt1.jpg"),
            rowWindow(cards, listOf(keys[0]), ContextCoverWindow.Direction.DOWN, metered = true),
        )
        assertEquals(
            setOf("https://img.example/sp2.jpg"),
            rowWindow(cards, listOf(keys[2], keys[3]), ContextCoverWindow.Direction.DOWN, metered = true),
        )
        // A row of only cover-less tiles has nothing to warm, but their keys stay addressable.
        val blankOnly = listOf(cards[2], cards[6])
        val blankKeys = blankOnly.mapIndexed(::shelfCardItemKey)
        assertEquals(blankKeys.size, blankKeys.distinct().size)
        assertEquals(listOf(null, null), shelfCardCoverUrls(blankOnly))
        assertEquals(
            0..1,
            keyedCoverWindow(blankKeys, listOf(blankKeys[0]), ContextCoverWindow.Direction.DOWN, metered = false),
        )
        assertTrue(rowWindow(blankOnly, listOf(blankKeys[0]), ContextCoverWindow.Direction.DOWN).isEmpty())
    }

    @Test fun shelfCardCoverSizeMatchesTheTileCoverBox() {
        // ShelfCardTile and the Explore "New releases" tile both draw DualCoverBox(size(132.dp)).
        for (density in listOf(1f, 2f, 2.625f, 3f, 4f)) {
            val d = Density(density)
            assertEquals(
                with(d) { 132.dp.roundToPx() },
                with(d) { SHELF_CARD_COVER_SIZE.roundToPx() },
            )
        }
    }

    @Test fun aLongVideoBufferCannotHideMissingAudio() {
        assertEquals(null, commonBufferedFraction(null, 0.9f))
        assertEquals(0.3f, commonBufferedFraction(0.3f, 0.9f))
        assertEquals(0.2f, commonBufferedFraction(0.8f, 0.2f))
        assertEquals(0.45f, commonBufferedFraction(1f, 0.45f))
    }

    @Test fun listAndGridSkipHeaderAndAlreadyVisibleRows() {
        // Four header rows, then nine items. The last grid row has one item.
        assertEquals(3..8, coverLookahead(9, false, 13, 6, 8))
        assertEquals(6..8, coverLookahead(9, true, 9, 6, 8))
        assertEquals(0..2, coverLookahead(9, true, 9, 1, 3))
        assertEquals(IntRange.EMPTY, coverLookahead(9, true, 9, 8, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(9, false, 0, -1, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(0, false, 2, 1, 8))
        assertEquals(IntRange.EMPTY, coverLookahead(9, false, 13, 1, 0))
    }

    @Test fun shelfLookaheadSupportsBothDownAndUpDirections() {
        val rows = listOf(
            "r0" to listOf("https://img.example/0.jpg"),
            "r1" to listOf("https://img.example/1.jpg"),
            "r2" to listOf("https://img.example/2.jpg"),
            "r3" to listOf("https://img.example/3.jpg"),
        )
        assertEquals(
            listOf("https://img.example/2.jpg", "https://img.example/3.jpg"),
            shelfLookahead(rows, listOf("r1"), limit = 4, direction = ContextCoverWindow.Direction.DOWN),
        )
        assertEquals(
            listOf("https://img.example/0.jpg", "https://img.example/1.jpg"),
            shelfLookahead(rows, listOf("r2"), limit = 4, direction = ContextCoverWindow.Direction.UP),
        )
    }

    @Test fun canPreloadCoversReactsToBufferingToggleWithoutScrolling() {
        assertFalse(canPreloadCoversNow(dataSaverActive = false, isBuffering = true, isOnline = true))
        assertTrue(canPreloadCoversNow(dataSaverActive = false, isBuffering = false, isOnline = true))
        assertFalse(canPreloadCoversNow(dataSaverActive = true, isBuffering = false, isOnline = true))
        assertFalse(canPreloadCoversNow(dataSaverActive = false, isBuffering = false, isOnline = false))
    }
}
