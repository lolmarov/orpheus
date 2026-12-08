package com.music.spotui.ui.screens

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualExploreState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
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

    @Test
    fun `buildSectionRows covers all search tabs including albums in ALL and PLAYLISTS`() {
        val bucket = ServiceSearchBucket(
            tracks = listOf(
                DualTrackItem("t1", "ytmusic:track:t1", "Track 1", "Artist 1", service = ServiceSource.YTM, playUrl = "ytmusic:track:t1"),
            ),
            videos = listOf(
                VideoClipItem("v1", "Video 1", "Artist 1", "", service = ServiceSource.YTM),
            ),
            albums = listOf(
                DualCardItem("al1", "ytmusic:album:al1", "Album 1", "Artist 1", "", ServiceSource.YTM, MediaKind.ALBUM, artist = "Artist 1"),
            ),
            playlists = listOf(
                DualCardItem("pl1", "ytmusic:playlist:pl1", "Playlist 1", "YTM", "", ServiceSource.YTM, MediaKind.PLAYLIST),
            ),
            artists = listOf(
                DualCardItem("ar1", "ytmusic:artist:ar1", "Artist 1", "Исполнитель", "", ServiceSource.YTM, MediaKind.ARTIST),
            ),
        )

        val all = buildSectionRows(bucket, HubSearchFilter.ALL)
        assertEquals(5, all.size)
        assertTrue(all.any { it is HubSearchEntry.CardEntry && it.card.kind == MediaKind.ALBUM })

        assertEquals(1, buildSectionRows(bucket, HubSearchFilter.TRACKS).size)
        assertEquals(1, buildSectionRows(bucket, HubSearchFilter.VIDEOS).size)
        assertEquals(2, buildSectionRows(bucket, HubSearchFilter.PLAYLISTS).size)
        assertEquals(1, buildSectionRows(bucket, HubSearchFilter.ARTISTS).size)
    }

    @Test
    fun `buildSectionRows ALL deduplicates videoIds already shown in top 6 tracks and shows up to 5 unique videos`() {
        val tracks = (1..7).map { i ->
            val vid = if (i == 1) "u15tEo0wsQI" else "trk$i"
            DualTrackItem(vid, "ytmusic:track:$vid", "Track $i", "Artist", service = ServiceSource.YTM, playUrl = "ytmusic:track:$vid")
        }
        val videos = listOf(
            VideoClipItem("u15tEo0wsQI", "Phantom Liberty", "Dawid Podsiadło", "", service = ServiceSource.YTM),
            VideoClipItem("vid2", "Official Music Video", "Dawid Podsiadło", "", service = ServiceSource.YTM),
            VideoClipItem("vid3", "Cyberpunk 2077 Clip", "Cyberpunk", "", service = ServiceSource.YTM),
            VideoClipItem("vid4", "Clip 4", "Artist", "", service = ServiceSource.YTM),
            VideoClipItem("vid5", "Clip 5", "Artist", "", service = ServiceSource.YTM),
            VideoClipItem("vid6", "Clip 6", "Artist", "", service = ServiceSource.YTM),
            VideoClipItem("vid7", "Clip 7", "Artist", "", service = ServiceSource.YTM),
        )
        val bucket = ServiceSearchBucket(tracks = tracks, videos = videos)

        val allRows = buildSectionRows(bucket, HubSearchFilter.ALL)
        val trackRows = allRows.filterIsInstance<HubSearchEntry.TrackEntry>()
        val videoRows = allRows.filterIsInstance<HubSearchEntry.VideoEntry>()

        assertEquals(6, trackRows.size)
        assertEquals(listOf("vid2", "vid3", "vid4", "vid5", "vid6"), videoRows.map { it.video.videoId })

        // VIDEOS tab still preserves the full unfiltered list including u15tEo0wsQI
        val videosTab = buildSectionRows(bucket, HubSearchFilter.VIDEOS).filterIsInstance<HubSearchEntry.VideoEntry>()
        assertEquals(7, videosTab.size)
        assertEquals("u15tEo0wsQI", videosTab.first().video.videoId)
    }
}
