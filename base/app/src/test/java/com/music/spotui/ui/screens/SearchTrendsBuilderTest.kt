package com.music.spotui.ui.screens

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualExploreState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchTrendsBuilderTest {

    private fun chart(rank: Int, title: String, artist: String, service: ServiceSource) = ChartTrack(
        rank = rank,
        track = DualTrackItem(
            id = "$service-$rank",
            uri = "$service:track:$rank",
            title = title,
            artist = artist,
            service = service,
            playUrl = "$service:track:$rank",
        ),
    )

    @Test
    fun `builds trending from live charts and prioritizes loaded genres without hardcoded personal hints`() {
        val explore = DualExploreState(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyCharts = listOf(chart(1, "Global Hit", "Artist S", ServiceSource.SPOTIFY)),
            ytmCharts = listOf(chart(1, "Viral Clip", "Artist Y", ServiceSource.YTM)),
            ytmNavButtons = listOf(
                MoodItem("Поп", 0xFF112233L, "Поп"),
                MoodItem("Электроника", 0xFF223344L, "Электроника"),
            ),
            moods = listOf(
                MoodItem("Фокус", 0xFF6B8AFFL, "Фокус"),
                MoodItem("Хип-хоп", 0xFF334455L, "Хип-хоп"),
            ),
        )

        val hubDiscovery = SearchTrendsBuilder.build(explore, ytmOnly = false)
        assertEquals(listOf("Viral Clip", "Global Hit"), hubDiscovery.trending.map { it.label })
        assertEquals("Viral Clip Artist Y", hubDiscovery.trending[0].query)
        assertEquals("Поп", hubDiscovery.categories[0].label)
        assertEquals("Электроника", hubDiscovery.categories[1].label)
        assertTrue(hubDiscovery.categories.any { it.label == "Хип-хоп" })

        val ytmDiscovery = SearchTrendsBuilder.build(explore, ytmOnly = true)
        assertEquals(listOf("Viral Clip"), ytmDiscovery.trending.map { it.label })

        val allText = (hubDiscovery.trending + hubDiscovery.categories).joinToString(" ") { it.label }
        assertFalse(allText.contains("Cyberpunk", ignoreCase = true))
        assertFalse(allText.contains("NieR", ignoreCase = true))
        assertFalse(allText.contains("Tame Impala", ignoreCase = true))
    }

    @Test
    fun `falls back to newReleases when charts are empty`() {
        val explore = DualExploreState(
            newReleases = listOf(
                DualRecCard("1", "spotify:album:1", "SP Release", "Album", "", ServiceSource.SPOTIFY, MediaKind.ALBUM, artist = "Artist 1"),
                DualRecCard("2", "ytmusic:album:2", "YTM Release", "Album", "", ServiceSource.YTM, MediaKind.ALBUM, artist = "Artist 2"),
            ),
        )

        val ytmOnly = SearchTrendsBuilder.build(explore, ytmOnly = true)
        assertEquals(listOf("YTM Release"), ytmOnly.trending.map { it.label })
    }
}
