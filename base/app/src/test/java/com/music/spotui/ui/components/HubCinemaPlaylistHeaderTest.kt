package com.music.spotui.ui.components

import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HubCinemaPlaylistHeaderTest {

    @Test
    fun formatRuTrackCountHandlesAllRussianPluralForms() {
        assertEquals("0 треков", formatRuTrackCount(0))
        assertEquals("0 треков", formatRuTrackCount(-3))
        assertEquals("1 трек", formatRuTrackCount(1))
        assertEquals("2 трека", formatRuTrackCount(2))
        assertEquals("3 трека", formatRuTrackCount(3))
        assertEquals("4 трека", formatRuTrackCount(4))
        assertEquals("5 треков", formatRuTrackCount(5))
        assertEquals("10 треков", formatRuTrackCount(10))
        assertEquals("11 треков", formatRuTrackCount(11))
        assertEquals("12 треков", formatRuTrackCount(12))
        assertEquals("14 треков", formatRuTrackCount(14))
        assertEquals("20 треков", formatRuTrackCount(20))
        assertEquals("21 трек", formatRuTrackCount(21))
        assertEquals("22 трека", formatRuTrackCount(22))
        assertEquals("25 треков", formatRuTrackCount(25))
        assertEquals("101 трек", formatRuTrackCount(101))
        assertEquals("111 треков", formatRuTrackCount(111))
        assertEquals("112 треков", formatRuTrackCount(112))
        assertEquals("121 трек", formatRuTrackCount(121))
        assertEquals("1 001 трек", formatRuTrackCount(1001))
        assertEquals("1 234 трека", formatRuTrackCount(1234))
    }

    @Test
    fun cinemaBackdropAlphaLowersOpacityBelowAndroid12() {
        assertEquals(0.45f, cinemaBackdropAlpha(26), 0.0001f)
        assertEquals(0.45f, cinemaBackdropAlpha(30), 0.0001f)
        assertEquals(0.68f, cinemaBackdropAlpha(31), 0.0001f)
        assertEquals(0.68f, cinemaBackdropAlpha(35), 0.0001f)
        assertEquals(4, CINEMA_BACKDROP_BLUR_DP)
    }

    @Test
    fun selectCinemaBackdropCoversUpscalesAndPrefersHighResOverSmallThumbnails() {
        val tracks = listOf(
            SongsModel(id = 1, title = "Tiny Google", album = "", singer = "A", coverUri = "https://lh3.googleusercontent.com/t1=w60-h60-l90-rj", url = "ytmusic:track:vid12345678"),
            SongsModel(id = 2, title = "Tiny Custom", album = "", singer = "B", coverUri = "https://cdn.example.com/art=w120-h120", url = "spotify:track:sp2"),
            SongsModel(id = 3, title = "Spotify 300", album = "", singer = "C", coverUri = "https://i.scdn.co/image/ab67616d00001e02deadbeef", url = "spotify:track:sp3"),
            SongsModel(id = 4, title = "Bare YTM", album = "", singer = "D", coverUri = "", url = "ytmusic:track:dQw4w9WgXcQ"),
        )
        val picked = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks)
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/t1=w600-h600-l90-rj",
                "https://i.scdn.co/image/ab67616d0000b273deadbeef",
                "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg",
            ),
            picked,
        )
        assertFalse(picked.any { it.contains("=w120-h120") })
        assertTrue(picked.none(::isLowResCoverUrl))
    }

    @Test
    fun selectCinemaBackdropCoversSkipsLowResAndUsesUpscaledPageCoverFallback() {
        val mixedRes = listOf(
            SongsModel(id = 1, title = "LowYtDefault", album = "", singer = "A", coverUri = "https://i.ytimg.com/vi/vidLOWRES11/default.jpg", url = "ytmusic:track:vidLOWRES11"),
            SongsModel(id = 2, title = "Sp64Upscaled", album = "", singer = "B", coverUri = "https://i.scdn.co/image/ab67616d00004851abcd", url = "spotify:track:1"),
            SongsModel(id = 3, title = "Sp640", album = "", singer = "C", coverUri = "https://i.scdn.co/image/ab67616d0000b273ef01", url = "spotify:track:2"),
        )
        val fromMixed = selectCinemaBackdropCovers(pageCoverUri = "", tracks = mixedRes)
        assertEquals(
            listOf(
                "https://i.scdn.co/image/ab67616d0000b273abcd",
                "https://i.scdn.co/image/ab67616d0000b273ef01",
                "https://i.ytimg.com/vi/vidLOWRES11/default.jpg",
            ),
            fromMixed,
        )

        val fallback = selectCinemaBackdropCovers(
            pageCoverUri = "https://lh3.googleusercontent.com/pl=w120-h120-l90-rj",
            tracks = emptyList(),
        )
        assertEquals(
            listOf(
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
                "https://lh3.googleusercontent.com/pl=w600-h600-l90-rj",
            ),
            fallback,
        )
    }

    @Test
    fun selectCinemaBackdropCoversSupportsMosaic5AndGallery6HighResSets() {
        val tracks = (1..8).map { i ->
            SongsModel(
                id = i,
                title = "Track $i",
                album = "",
                singer = "Artist $i",
                coverUri = "https://lh3.googleusercontent.com/art$i=w60-h60-l90-rj",
                url = "ytmusic:track:vid${10000000 + i}",
            )
        }
        val mosaic5 = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks, targetCount = 5)
        assertEquals(5, mosaic5.size)
        assertEquals(5, mosaic5.distinct().size)
        assertTrue(mosaic5.all { it.contains("=w600-h600") })

        val gallery6 = selectCinemaBackdropCovers(pageCoverUri = "", tracks = tracks, targetCount = 6)
        assertEquals(6, gallery6.size)
        assertEquals(6, gallery6.distinct().size)
        assertTrue(gallery6.none(::isLowResCoverUrl))
    }

    @Test
    fun shouldUseSingleCoverHeroAcceptsOriginalPlaylistAndAlbumCoversOnly() {
        val originalPlaylist = ContextPageModel(
            uri = "ytmusic:playlist:PL123",
            type = "playlist",
            name = "Night Drive",
            coverUri = "https://lh3.googleusercontent.com/custom-cover=w600-h600-l90-rj",
        )
        assertTrue(shouldUseSingleCoverHero(originalPlaylist))

        val spotifyImageUriPlaylist = ContextPageModel(
            uri = "spotify:playlist:sp123",
            type = "playlist",
            name = "Custom Cover",
            coverUri = "spotify:image:ab67706f00000002deadbeef",
        )
        assertTrue(shouldUseSingleCoverHero(spotifyImageUriPlaylist))

        val album = ContextPageModel(
            uri = "spotify:album:alb1",
            type = "album",
            name = "Phantom Liberty",
            coverUri = "https://i.scdn.co/image/ab67616d0000b27312345678",
        )
        assertTrue(shouldUseSingleCoverHero(album))

        // Auto-generated Spotify mosaic URLs and spotify:mosaic URIs must stay on collage mode
        assertFalse(
            shouldUseSingleCoverHero(
                originalPlaylist.copy(coverUri = "https://mosaic.scdn.co/640/abcd1234"),
            ),
        )
        assertFalse(
            shouldUseSingleCoverHero(
                originalPlaylist.copy(coverUri = "spotify:mosaic:a:b:c:d"),
            ),
        )
        // Blank cover stays on collage mode
        assertFalse(shouldUseSingleCoverHero(originalPlaylist.copy(coverUri = "   ")))
        // Liked Songs / Liked Artist / Liked YTM must NEVER use single-cover hero even if coverUri is present
        for (likedType in listOf("liked", "liked-artist", "liked-ytm")) {
            assertFalse(
                "Expected false for likedType=$likedType",
                shouldUseSingleCoverHero(originalPlaylist.copy(type = likedType)),
            )
        }
        assertFalse(
            shouldUseSingleCoverHero(
                originalPlaylist.copy(uri = "spotify:collection:tracks", type = "playlist"),
            ),
        )
    }

    @Test
    fun buildHubMetaLineRendersSingleAuthorAndTrackCountWithoutDuplication() {
        val playlist = ContextPageModel(
            uri = "ytmusic:playlist:PL1",
            type = "playlist",
            name = "Mix",
            coverUri = "",
            ownerName = "@МаркГромов-ъ7к",
            metaLine = "32 треков",
        )
        assertEquals(
            "@МаркГромов-ъ7к · 32 трека",
            buildHubMetaLine(playlist, trackCount = 32, downloadedCount = 0),
        )
        assertEquals(
            "@МаркГромов-ъ7к · 32 трека · скачано 5",
            buildHubMetaLine(playlist, trackCount = 32, downloadedCount = 5),
        )

        val liked = ContextPageModel(
            uri = "ytmusic:collection:liked",
            type = "liked-ytm",
            name = "Любимые треки",
            coverUri = "",
            metaLine = "100 треков",
        )
        assertEquals("100 треков", buildHubMetaLine(liked, trackCount = 100, downloadedCount = 0))

        val incompleteLiked = ContextPageModel(
            uri = "ytmusic:collection:liked",
            type = "liked",
            name = "Любимые треки · YT Music",
            coverUri = "",
            ownerName = "@User",
            metaLine = "407 / 490",
            complete = false,
        )
        assertEquals(
            "@User · 407 / 490",
            buildHubMetaLine(incompleteLiked, trackCount = 407, downloadedCount = 0),
        )
        assertEquals(
            "407 / 490 · скачано 12",
            buildHubMetaLine(incompleteLiked.copy(ownerName = ""), trackCount = 407, downloadedCount = 12),
        )

        val album = ContextPageModel(
            uri = "spotify:album:a1",
            type = "album",
            name = "OST",
            coverUri = "https://i.scdn.co/image/abc",
            ownerName = "Dawid Podsiadło",
            metaLine = "Альбом • 2023",
        )
        assertEquals(
            "Dawid Podsiadło · 12 треков · Альбом • 2023",
            buildHubMetaLine(album, trackCount = 12, downloadedCount = 0),
        )
        assertEquals(
            "Dawid Podsiadło · 12 треков · скачано 4 · Альбом • 2023",
            buildHubMetaLine(album, trackCount = 12, downloadedCount = 4),
        )
    }

    @Test
    fun hubDownloadVisualStateDistinguishesBusyDownloadedAndIdle() {
        assertEquals(
            HubDownloadVisualState.BUSY,
            hubDownloadVisualState(busy = true, downloadedCount = 10, totalDownloadable = 10, listKeptOffline = true),
        )
        // 0/0 -> IDLE even when listKeptOffline = true
        assertEquals(
            HubDownloadVisualState.IDLE,
            hubDownloadVisualState(busy = false, downloadedCount = 0, totalDownloadable = 0, listKeptOffline = true),
        )
        // 0/10 -> IDLE
        assertEquals(
            HubDownloadVisualState.IDLE,
            hubDownloadVisualState(busy = false, downloadedCount = 0, totalDownloadable = 10, listKeptOffline = true),
        )
        // 4/10 -> IDLE even when listKeptOffline = true
        assertEquals(
            HubDownloadVisualState.IDLE,
            hubDownloadVisualState(busy = false, downloadedCount = 4, totalDownloadable = 10, listKeptOffline = true),
        )
        assertEquals(
            HubDownloadVisualState.IDLE,
            hubDownloadVisualState(busy = false, downloadedCount = 4, totalDownloadable = 10, listKeptOffline = false),
        )
        // 10/10 fully known -> DOWNLOADED
        assertEquals(
            HubDownloadVisualState.DOWNLOADED,
            hubDownloadVisualState(busy = false, downloadedCount = 10, totalDownloadable = 10, listKeptOffline = false, completeSnapshot = true),
        )
        assertEquals(
            HubDownloadVisualState.DOWNLOADED,
            hubDownloadVisualState(busy = false, downloadedCount = 10, totalDownloadable = 10, listKeptOffline = true, completeSnapshot = true),
        )
        // 10/10 + hasMore (completeSnapshot = false) -> IDLE
        assertEquals(
            HubDownloadVisualState.IDLE,
            hubDownloadVisualState(busy = false, downloadedCount = 10, totalDownloadable = 10, listKeptOffline = true, completeSnapshot = false),
        )
    }

    @Test
    fun computeHubActionBarSizingNeverOverflowsNarrow360To390Screens() {
        for (screenWidth in listOf(360f, 390f)) {
            val availableWidth = screenWidth - 32f // 16 dp horizontal padding each side
            for (toolCount in 1..6) {
                val sizing = computeHubActionBarSizing(availableWidthDp = availableWidth, toolCount = toolCount)
                assertTrue(sizing.playSizeDp in 42..44)
                assertTrue(sizing.toolSizeDp in 24..32)
                assertTrue(sizing.gapDp in 3..5)
                val pillWidth = 90f + sizing.pillHorizontalPadDp * 4f
                val toolsWidth = toolCount * sizing.toolSizeDp + (toolCount - 1) * sizing.gapDp
                val totalUsed = sizing.playSizeDp + (sizing.gapDp + 2) + toolsWidth + 6f + pillWidth
                assertTrue(
                    "Overflow for screen=$screenWidth toolCount=$toolCount: $totalUsed > $availableWidth",
                    totalUsed <= availableWidth,
                )
            }
        }
    }

    @Test
    fun computeHubTouchExpandDpGuaranteesAtLeast48DpHitTargets() {
        for (size in listOf(24, 26, 28, 30, 32, 38, 42, 44)) {
            val expand = computeHubTouchExpandDp(size)
            val totalHitDp = size + expand * 2f
            assertTrue("Hit target $totalHitDp < 48 dp for size=$size", totalHitDp >= 48f)
        }
        assertEquals(0f, computeHubTouchExpandDp(48), 0.001f)
        assertEquals(0f, computeHubTouchExpandDp(56), 0.001f)
    }
}
