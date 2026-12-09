package com.music.spotui.data.api

import app.myspoti.api.BrowsePage
import app.myspoti.api.Image
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Shelf
import com.music.spotui.data.entity.HomeItem
import com.music.spotui.data.entity.HomeSection
import com.music.spotui.data.repository.DualHomeMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApiHomeCompactTest {

    @Test
    fun compactSpotifyHomeSectionsPreservesShortcutsMergesDuplicatesAndFoldsSpotlights() {
        val raw = listOf(
            HomeSection(
                title = "",
                items = listOf(
                    HomeItem.Playlist("Любимые треки", "https://img/liked.jpg", "", "liked"),
                    HomeItem.Playlist("Daily Mix 1", "https://img/dm1.jpg", "", "dm1"),
                ),
            ),
            HomeSection(
                title = "Новые релизы",
                items = listOf(HomeItem.Album("a1", "Alpha", "https://img/a1.jpg", "Artist A")),
            ),
            HomeSection(
                title = "Тем, кому нравится Lotus Juice",
                items = listOf(HomeItem.Playlist("Japan Mix", "https://img/jm.jpg", "Spotify", "jm")),
            ),
            HomeSection(
                title = "Новые релизы",
                items = listOf(
                    HomeItem.Album("a1b", "Alpha", "https://img/a1.jpg", "Artist A"),
                    HomeItem.Album("a2", "Beta", "https://img/a2.jpg", "Artist B"),
                ),
            ),
            HomeSection(
                title = "Похоже на: Shao Dow",
                items = listOf(HomeItem.Playlist("Control", "https://img/ctl.jpg", "TheManBeHisLa", "ctl")),
            ),
            HomeSection(
                title = "Похоже на недавно прослушанное",
                items = listOf(HomeItem.Playlist("Anime Awards", "https://img/an.jpg", "Spotify", "an")),
            ),
            HomeSection(
                title = "Только для тебя",
                items = listOf(
                    HomeItem.Playlist("Открытия недели", "https://img/dw.jpg", "Spotify", "dw"),
                    HomeItem.Playlist("Радар новинок", "https://img/rr.jpg", "Spotify", "rr"),
                ),
            ),
        )

        val compacted = compactSpotifyHomeSections(raw)
        assertEquals("", compacted[0].title)
        assertEquals(2, compacted[0].items.size)

        val titles = compacted.drop(1).map { it.title }
        assertEquals(listOf("Новые релизы", "Похоже на твои вкусы", "Только для тебя"), titles)

        val releases = compacted[1]
        assertEquals(listOf("Alpha", "Beta"), releases.items.map { it.name })

        val spotlights = compacted[2]
        assertEquals(listOf("Japan Mix", "Control", "Anime Awards"), spotlights.items.map { it.name })
    }

    @Test
    fun compactSpotifyHomeSectionsFoldsArbitrarySingleItemShelvesExceptCoreOnes() {
        val raw = listOf(
            HomeSection("Атмосферный инди", listOf(HomeItem.Playlist("Indie One", "https://img/i1.jpg", "Spotify", "i1"))),
            HomeSection("Ночной драйв", listOf(HomeItem.Playlist("Drive One", "https://img/d1.jpg", "Spotify", "d1"))),
            HomeSection(
                title = "Только для тебя, lolMarov",
                items = listOf(HomeItem.Playlist("Радар новинок", "https://img/rr.jpg", "Spotify", "rr")),
            ),
        )
        val compacted = compactSpotifyHomeSections(raw)
        assertEquals(listOf("Похоже на твои вкусы", "Только для тебя, lolMarov"), compacted.map { it.title })
        assertEquals(listOf("Indie One", "Drive One"), compacted[0].items.map { it.name })
    }

    @Test
    fun podcastAndAudiobookCategoriesAndShelvesAreExcludedAcrossLocales() {
        assertTrue(DualHomeMerge.isExcludedExploreCategory("Подкасты", "spotify:page:p1"))
        assertTrue(DualHomeMerge.isExcludedExploreCategory("Аудиокниги", "spotify:page:a1"))
        assertTrue(DualHomeMerge.isExcludedExploreCategory("Podcasts & Shows", "spotify:page:ps"))
        assertTrue(DualHomeMerge.isExcludedExploreCategory("Music", "spotify:genre:podcasts"))
        assertFalse(DualHomeMerge.isExcludedExploreCategory("Инди", "spotify:genre:indie"))

        assertTrue(DualHomeMerge.isPodcastShelfTitle("Новые выпуски подкастов"))
        assertTrue(DualHomeMerge.isPodcastShelfTitle("Audiobooks for you"))
        assertFalse(DualHomeMerge.isPodcastShelfTitle("Только для тебя"))
    }

    @Test
    fun buildSpotifyCategoryShelvesGroupsMadeForYouIntoTitledShelvesAndFiltersPodcasts() {
        val page = BrowsePage(
            uri = "spotify:page:0JQ5DAt0tbjZptfcdMSKl3",
            title = "Для тебя",
            shelves = listOf(
                Shelf(
                    uri = "spotify:section:daily",
                    title = "Миксы дня",
                    items = listOf(
                        MediaCard("spotify:playlist:37i9dQZF1E35a", MediaKind.PLAYLIST, "Микс дня 1", "Spotify", listOf(Image("https://img/dm1.jpg", 300, 300))),
                        MediaCard("spotify:playlist:37i9dQZF1E35b", MediaKind.PLAYLIST, "Микс дня 2", "Spotify", listOf(Image("https://img/dm2.jpg", 300, 300))),
                    ),
                    total = 2,
                ),
                Shelf(
                    uri = "spotify:section:podcasts",
                    title = "Подкасты для тебя",
                    items = listOf(
                        MediaCard("spotify:show:sh1", MediaKind.SHOW, "Podcast", "Host", emptyList()),
                    ),
                    total = 1,
                ),
                Shelf(
                    uri = "spotify:section:repeat",
                    title = "На повторе",
                    items = listOf(
                        MediaCard("spotify:playlist:37i9dQZF1Ep1", MediaKind.PLAYLIST, "На повторе", "Spotify", listOf(Image("https://img/rep.jpg", 300, 300))),
                    ),
                    total = 1,
                ),
                Shelf(
                    uri = "spotify:section:blend",
                    title = "Синтез",
                    items = listOf(
                        MediaCard("spotify:playlist:37i9dQZF1EJb1", MediaKind.PLAYLIST, "Синтез с другом", "Spotify", listOf(Image("https://img/bl.jpg", 300, 300))),
                    ),
                    total = 1,
                ),
            ),
        )

        val shelves = Api.buildSpotifyCategoryShelves(
            page = page,
            allowedKinds = Api.allowedCategoryKinds(podcastsEnabled = false),
            podcastsEnabled = false,
        )
        assertEquals(listOf("Миксы дня", "На повторе", "Синтез"), shelves.map { it.title })
        assertEquals(listOf("Микс дня 1", "Микс дня 2"), shelves[0].entries.map { it.name })
        assertEquals(listOf("На повторе"), shelves[1].entries.map { it.name })
        assertEquals(listOf("Синтез с другом"), shelves[2].entries.map { it.name })
    }
}
