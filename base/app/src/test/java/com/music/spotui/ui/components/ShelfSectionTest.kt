package com.music.spotui.ui.components

import androidx.compose.ui.unit.dp
import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.ShelfLayoutKind
import com.music.spotui.data.repository.VideoClipItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShelfSectionTest {

    private fun track(i: Int) = DualTrackItem(
        id = "t$i",
        uri = "ytmusic:track:t$i",
        title = "Track $i",
        artist = "Artist $i",
        service = ServiceSource.YTM,
        playUrl = "ytmusic:track:t$i",
    )

    private fun card(id: String) = DualRecCard(
        id = id,
        uri = "ytmusic:playlist:$id",
        title = "Card $id",
        subtitle = "YouTube Music",
        coverUri = "",
        service = ServiceSource.YTM,
        kind = MediaKind.PLAYLIST,
    )

    private fun clip(id: String) = VideoClipItem(
        videoId = id,
        title = "Clip $id",
        subtitle = "Artist",
        thumbnailUrl = "",
        durationText = "3:10",
        service = ServiceSource.YTM,
    )

    @Test
    fun buildShelfBlocksRespectsPrimaryLayoutKindsAndFallbacks() {
        val c1 = card("p1")
        val t1 = track(1)
        val v1 = clip("vid1")

        val videoSection = DualRecSection(
            id = "v",
            title = "Видеоклипы для вас",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            videos = listOf(v1),
            layoutKind = ShelfLayoutKind.VIDEOS_16_9,
        )
        assertEquals(listOf(ShelfBlock.Videos(listOf(v1))), buildShelfBlocks(videoSection))

        val videoFallbackToCards = videoSection.copy(videos = emptyList())
        assertEquals(listOf(ShelfBlock.Cards(listOf(c1))), buildShelfBlocks(videoFallbackToCards))

        val tracksSection = DualRecSection(
            id = "t",
            title = "Миксы из треков",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = (1..9).map(::track),
            layoutKind = ShelfLayoutKind.TRACKS_4ROW,
        )
        val trackBlocks = buildShelfBlocks(tracksSection)
        assertEquals(1, trackBlocks.size)
        val colBlock = trackBlocks.single() as ShelfBlock.TrackColumns
        assertEquals(3, colBlock.columns.size)
        assertEquals(listOf(4, 4, 1), colBlock.columns.map { it.size })
        assertEquals("t5", colBlock.columns[1].first().id)
        assertEquals("t9", colBlock.columns[2].single().id)

        val cardsSection = DualRecSection(
            id = "c",
            title = "Миксы для вас",
            service = ServiceSource.SPOTIFY,
            cards = listOf(c1),
            tracks = listOf(t1),
            layoutKind = ShelfLayoutKind.CARDS,
        )
        assertEquals(listOf(ShelfBlock.Cards(listOf(c1))), buildShelfBlocks(cardsSection))

        val emptySection = DualRecSection(
            id = "empty",
            title = "Пусто",
            service = ServiceSource.YTM,
            layoutKind = ShelfLayoutKind.CARDS,
        )
        assertTrue(buildShelfBlocks(emptySection).isEmpty())
    }

    @Test
    fun buildShelfBlocksHandlesMixedPrioritizingVideosOverTracks() {
        val c1 = card("p1")
        val t1 = track(1)
        val v1 = clip("vid1")

        val mixedWithVideos = DualRecSection(
            id = "m1",
            title = "Находки дня",
            service = ServiceSource.YTM,
            cards = listOf(c1),
            tracks = listOf(t1),
            videos = listOf(v1),
            layoutKind = ShelfLayoutKind.MIXED,
        )
        assertEquals(
            listOf(ShelfBlock.Cards(listOf(c1)), ShelfBlock.Videos(listOf(v1))),
            buildShelfBlocks(mixedWithVideos),
        )

        val mixedWithTracksOnly = mixedWithVideos.copy(videos = emptyList())
        assertEquals(
            listOf(
                ShelfBlock.Cards(listOf(c1)),
                ShelfBlock.TrackColumns(columns = listOf(listOf(t1)), allTracks = listOf(t1)),
            ),
            buildShelfBlocks(mixedWithTracksOnly),
        )
    }

    @Test
    fun shelfStylePreservesHubAndYtmNativeVisualContracts() {
        val hub = ShelfStyle.HUB.config
        val ytm = ShelfStyle.YTM_NATIVE.config

        assertTrue(hub.showCornerBadge)
        assertFalse(hub.usePagerForTracks)
        assertTrue(hub.circularArtistCards)
        assertFalse(hub.showDownloadBadge)
        assertEquals(14.dp, hub.cardCornerRadius)
        assertEquals(14.dp, hub.videoCornerRadius)
        assertTrue(hub.menuIconBoxSize >= 48.dp)

        assertFalse(ytm.showCornerBadge)
        assertTrue(ytm.usePagerForTracks)
        assertTrue(ytm.circularArtistCards)
        assertTrue(ytm.showDownloadBadge)
        assertEquals(8.dp, ytm.cardCornerRadius)
        assertEquals(8.dp, ytm.videoCornerRadius)
    }

    @Test
    fun shelfSecondaryBlockTitleLabelsVideosAndTracksForMixedShelves() {
        assertEquals("Видеоклипы", shelfSecondaryBlockTitle(ShelfBlock.Videos(listOf(clip("v1")))))
        assertEquals(
            "Треки",
            shelfSecondaryBlockTitle(ShelfBlock.TrackColumns(columns = listOf(listOf(track(1))), allTracks = listOf(track(1)))),
        )
        assertEquals(null, shelfSecondaryBlockTitle(ShelfBlock.Cards(listOf(card("c1")))))
        assertTrue(shelfSecondaryBlockTitle(ShelfBlock.Videos(listOf(clip("v1")))).orEmpty().isNotBlank())
    }

    @Test
    fun shouldShowBlockCornerBadgeShowsBadgesOnlyOnMixedServiceHubRows() {
        val spCard = card("sp1").copy(service = ServiceSource.SPOTIFY, uri = "spotify:playlist:sp1")
        val ytCard = card("yt1")
        val spTrack = track(1).copy(service = ServiceSource.SPOTIFY, uri = "spotify:track:sp1")
        val ytTrack = track(2)
        val ytClip = clip("v1")
        val spClip = clip("v2").copy(service = ServiceSource.SPOTIFY)

        assertFalse(hasMixedServices(listOf(ServiceSource.SPOTIFY, ServiceSource.SPOTIFY)))
        assertFalse(hasMixedServices(listOf(ServiceSource.YTM)))
        assertTrue(hasMixedServices(listOf(ServiceSource.SPOTIFY, ServiceSource.YTM)))

        assertFalse(shouldShowBlockCornerBadge(ShelfStyle.HUB, ShelfBlock.Cards(listOf(spCard))))
        assertFalse(shouldShowBlockCornerBadge(ShelfStyle.HUB, ShelfBlock.Cards(listOf(ytCard))))
        assertTrue(shouldShowBlockCornerBadge(ShelfStyle.HUB, ShelfBlock.Cards(listOf(spCard, ytCard))))

        assertFalse(
            shouldShowBlockCornerBadge(
                ShelfStyle.HUB,
                ShelfBlock.TrackColumns(columns = listOf(listOf(ytTrack)), allTracks = listOf(ytTrack)),
            ),
        )
        assertTrue(
            shouldShowBlockCornerBadge(
                ShelfStyle.HUB,
                ShelfBlock.TrackColumns(columns = listOf(listOf(spTrack, ytTrack)), allTracks = listOf(spTrack, ytTrack)),
            ),
        )

        assertFalse(shouldShowBlockCornerBadge(ShelfStyle.HUB, ShelfBlock.Videos(listOf(ytClip))))
        assertTrue(shouldShowBlockCornerBadge(ShelfStyle.HUB, ShelfBlock.Videos(listOf(ytClip, spClip))))

        assertFalse(shouldShowBlockCornerBadge(ShelfStyle.YTM_NATIVE, ShelfBlock.Cards(listOf(spCard, ytCard))))
    }
}
