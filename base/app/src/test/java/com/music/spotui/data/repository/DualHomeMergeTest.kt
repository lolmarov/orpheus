package com.music.spotui.data.repository

import app.myspoti.api.MediaKind
import app.myspoti.ytmusic.YtmParse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DualHomeMergeTest {

    private fun spCard(id: String, title: String) = DualRecCard(
        id = id,
        uri = "spotify:playlist:$id",
        title = title,
        subtitle = "Spotify",
        coverUri = "",
        service = ServiceSource.SPOTIFY,
        kind = MediaKind.PLAYLIST,
    )

    private fun ytmCard(id: String, title: String) = DualRecCard(
        id = id,
        uri = "ytmusic:playlist:$id",
        title = title,
        subtitle = "YouTube Music",
        coverUri = "",
        service = ServiceSource.YTM,
        kind = MediaKind.PLAYLIST,
    )

    @Test
    fun buildMainRecommendationsPicksSupermixRecsDiscoverAndReleaseWhenBothConnected() {
        val sp = listOf(spCard("d1", "Daily Mix 1"), spCard("dw", "Discover Weekly"), spCard("rr", "Release Radar"))
        val yt = listOf(ytmCard("m1", "My Mix 1"), ytmCard("sm", "Супермикс"))

        val grid = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyCards = sp,
            ytmCards = yt,
        )

        assertEquals(4, grid.size)
        assertEquals(ServiceSource.YTM, grid[0].service)
        assertEquals("Супермикс", grid[0].title)
        assertEquals(ServiceSource.YTM, grid[1].service)
        assertEquals("My Mix 1", grid[1].title)
        assertEquals(ServiceSource.SPOTIFY, grid[2].service)
        assertEquals("Discover Weekly", grid[2].title)
        assertEquals(ServiceSource.SPOTIFY, grid[3].service)
        assertEquals("Release Radar", grid[3].title)
    }

    @Test
    fun buildMainRecommendationsSingleServiceOnlyReturnsConnectedServiceCards() {
        val sp = listOf(spCard("dw", "Открытия недели"), spCard("rr", "Новинки недели"))
        val grid = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = sp,
            ytmCards = listOf(ytmCard("sm", "Супермикс")),
        )

        assertEquals(2, grid.size)
        assertTrue(grid.all { it.service == ServiceSource.SPOTIFY })
    }

    @Test
    fun interleaveCardsAlternatesServicesAndDeduplicates() {
        val sp = listOf(spCard("1", "S1"), spCard("2", "S2"))
        val yt = listOf(ytmCard("1", "Y1"))
        val merged = DualHomeMerge.interleaveCards(sp, yt)

        assertEquals(listOf("S1", "Y1", "S2"), merged.map { it.title })
    }

    @Test
    fun mergeMoodsKeepsDefaultMoodsAndAddsDistinctYtmMoods() {
        val merged = DualHomeMerge.mergeMoods(
            listOf(
                YtmParse.YtmMoodTile("Фокус", "FEmusic_moods", "p1", null),
                YtmParse.YtmMoodTile("K-Pop", "FEmusic_moods", "p2", 0xFF112233L),
            ),
        )
        assertEquals(DualHomeMerge.defaultMoods().size + 1, merged.size)
        assertEquals("K-Pop", merged.last().title)
    }
}
