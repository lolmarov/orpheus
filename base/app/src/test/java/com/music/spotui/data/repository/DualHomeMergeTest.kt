package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.BrowsePage
import app.myspoti.api.Category
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.Shelf
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    @Test
    fun buildSpotifySectionsPreservesNonEmptyCategoriesWithOriginalTitles() {
        val shelves = listOf(
            Shelf(
                uri = "spotify:section:made-for-you",
                title = "Сделано для тебя",
                items = listOf(
                    MediaCard("spotify:playlist:dw", MediaKind.PLAYLIST, "Discover Weekly", "Каждый пн", emptyList()),
                    MediaCard("spotify:artist:ar1", MediaKind.ARTIST, "Tame Impala", "Исполнитель", emptyList()),
                ),
                total = 2,
            ),
            Shelf(
                uri = "spotify:section:empty",
                title = "Пустая полка",
                items = emptyList(),
                total = 0,
            ),
            Shelf(
                uri = "spotify:section:recent",
                title = "Недавно слушали",
                items = listOf(
                    MediaCard("spotify:album:al1", MediaKind.ALBUM, "Currents", "Tame Impala", emptyList()),
                ),
                total = 1,
            ),
        )

        val sections = DualHomeMerge.buildSpotifySections(shelves)
        assertEquals(listOf("Сделано для тебя", "Недавно слушали"), sections.map { it.title })
        assertEquals(listOf("Discover Weekly", "Tame Impala"), sections[0].cards.map { it.title })
        assertEquals(MediaKind.ARTIST, sections[0].cards[1].kind)
        assertEquals(MediaKind.ALBUM, sections[1].cards[0].kind)
    }

    @Test
    fun buildYtmSectionsAndMergePreserveOrderFullQuickPicksAndContinuation() {
        val qpTracks = (1..6).map { i ->
            Track(
                uri = "ytmusic:track:v$i",
                name = "QP $i",
                durationMs = 180_000L,
                artists = listOf(ArtistRef("ytmusic:artist:UC$i", "Artist $i")),
                album = null,
            )
        }
        val listenSong = Track(
            uri = "ytmusic:track:la1",
            name = "Listen Song",
            durationMs = 200_000L,
            artists = listOf(ArtistRef("ytmusic:artist:UCr", "Repeat Artist")),
            album = null,
        )
        val listenAlbum = Album("ytmusic:album:MPRE1", "Repeat Album", emptyList(), emptyList(), "album", null, 0)
        val initialShelves = listOf(
            YtmParse.YtmShelf(
                title = "Послушайте снова",
                items = listOf(YtmParse.Item.Song(listenSong), YtmParse.Item.AlbumItem(listenAlbum)),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
                isListenAgain = true,
            ),
            YtmParse.YtmShelf(
                title = "Быстрый выбор",
                items = qpTracks.map { YtmParse.Item.Song(it) },
                layoutHint = YtmParse.ShelfLayoutHint.TRACKS_4ROW,
                isQuickPicks = true,
            ),
            YtmParse.YtmShelf(
                title = "Любимые артисты",
                items = listOf(YtmParse.Item.ArtistItem(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList()))),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
            ),
        )

        val built = DualHomeMerge.buildYtmSections(initialShelves)
        assertEquals(listOf("Послушайте снова", "Быстрый выбор", "Любимые артисты"), built.map { it.title })
        assertEquals(2, DualHomeMerge.buildListenAgainCards(initialShelves).size)
        assertEquals(6, built[1].tracks.size)
        assertEquals(MediaKind.ARTIST, built[2].cards.single().kind)

        val contShelves = listOf(
            YtmParse.YtmShelf(
                title = "Любимые артисты",
                items = listOf(YtmParse.Item.ArtistItem(Artist("ytmusic:artist:UCfav", "Fav Artist", emptyList()))),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
            ),
            YtmParse.YtmShelf(
                title = "Миксы для вас",
                items = listOf(YtmParse.Item.PlaylistItem(Playlist("ytmusic:playlist:RD1", "Supermix", null, "YTM", emptyList(), 0))),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
            ),
        )
        val merged = DualHomeMerge.mergeYtmShelves(built, DualHomeMerge.buildYtmSections(contShelves))
        assertEquals(listOf("Послушайте снова", "Быстрый выбор", "Любимые артисты", "Миксы для вас"), merged.map { it.title })
    }

    @Test
    fun buildMainRecommendationsRejectsUserPlaylistsAndReplayMixOverSupermix() {
        val spCards = listOf(
            DualRecCard(
                id = "everyday",
                uri = "spotify:playlist:0L3fzoI99l3d9ctiUVQRmx",
                title = "EveryDayMix",
                subtitle = "lolMarov",
                coverUri = "",
                service = ServiceSource.SPOTIFY,
            ),
            spCard("37i9dQZEVXc123", "Открытия недели"),
            spCard("37i9dQZEVX999", "Радар новинок"),
        )
        val ytCards = listOf(
            ytmCard("RDTMAK5uy_replay", "Риплей Микс"),
            ytmCard("RDTMAK5uy_super", "Мой супермикс"),
            ytmCard("RDTMAK5uy_disc", "Рекомендации для вас"),
        )

        val recs = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyCards = spCards,
            ytmCards = ytCards,
        )
        assertEquals(listOf("Мой супермикс", "Рекомендации для вас", "Открытия недели", "Радар новинок"), recs.map { it.title })

        // Even when Discover Weekly / Release Radar are missing, EveryDayMix must NEVER leak into main recommendations
        val noOfficialSp = DualHomeMerge.buildMainRecommendations(
            spotifyConnected = true,
            ytmConnected = false,
            spotifyCards = listOf(spCards[0]),
            ytmCards = emptyList(),
        )
        assertTrue(noOfficialSp.none { it.title == "EveryDayMix" })
    }

    @Test
    fun buildSpotifySectionsExcludesPersonalHistoryAndSortsUniversalFirst() {
        val raw = listOf(
            Shelf(
                uri = "spotify:section:genre",
                title = "Мои миксы: жанры",
                items = listOf(MediaCard("spotify:playlist:37i9dQZF1EIx", MediaKind.PLAYLIST, "Indie Mix", "Spotify", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:0JQ5DAnM3wGh0gz1MXnu4d",
                title = "Твои плейлисты",
                items = listOf(MediaCard("spotify:playlist:0L3fzo", MediaKind.PLAYLIST, "EveryDayMix", "lolMarov", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:0JQ5DAUnp4wcj0bCb3wh3S",
                title = "Только для тебя, lolMarov",
                items = listOf(MediaCard("spotify:playlist:37i9dQZEVXc1", MediaKind.PLAYLIST, "Открытия недели", "Spotify", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:wrapped2026",
                title = "Итоги года 2026",
                items = listOf(MediaCard("spotify:playlist:37i9dQZF1Fa1", MediaKind.PLAYLIST, "Твой 2026", "Spotify", emptyList())),
                total = 1,
            ),
        )
        val built = DualHomeMerge.sortSectionsUniversalFirst(
            DualHomeMerge.buildSpotifySections(raw, excludePersonalHistory = true),
        )
        assertEquals(listOf("Только для тебя, lolMarov", "Итоги года 2026", "Мои миксы: жанры"), built.map { it.title })
    }

    @Test
    fun selectDailyTodayShelvesSkipsPinnedAndRotatesAcrossDays() {
        val spSections = listOf(
            DualRecSection("sp1", "Персональные подборки", ServiceSource.SPOTIFY, cards = listOf(spCard("p1", "daylist"), spCard("p2", "mix"), spCard("p3", "blend"))),
            DualRecSection("sp2", "Миксы дня", ServiceSource.SPOTIFY, cards = listOf(spCard("d1", "Daily Mix 1"), spCard("d2", "Daily Mix 2"), spCard("d3", "Daily Mix 3"))),
            DualRecSection("sp3", "Новые релизы", ServiceSource.SPOTIFY, cards = listOf(spCard("n1", "Friday"), spCard("n2", "Release 2"), spCard("n3", "Release 3"))),
        )
        val ytSections = listOf(
            DualRecSection(
                "yt1",
                "Видеоклипы для вас",
                ServiceSource.YTM,
                videos = listOf(
                    VideoClipItem("v1", "Clip 1", "Art", "", ""),
                    VideoClipItem("v2", "Clip 2", "Art", "", ""),
                    VideoClipItem("v3", "Clip 3", "Art", "", ""),
                ),
                layoutKind = ShelfLayoutKind.VIDEOS_16_9,
            ),
            DualRecSection(
                "yt2",
                "Миксы из треков",
                ServiceSource.YTM,
                tracks = listOf(
                    DualTrackItem("t1", "ytmusic:track:t1", "Song 1", "Art", service = ServiceSource.YTM, playUrl = "ytmusic:track:t1"),
                    DualTrackItem("t2", "ytmusic:track:t2", "Song 2", "Art", service = ServiceSource.YTM, playUrl = "ytmusic:track:t2"),
                    DualTrackItem("t3", "ytmusic:track:t3", "Song 3", "Art", service = ServiceSource.YTM, playUrl = "ytmusic:track:t3"),
                ),
                layoutKind = ShelfLayoutKind.TRACKS_4ROW,
            ),
            DualRecSection("yt3", "Вы давно не слушали", ServiceSource.YTM, cards = listOf(ytmCard("o1", "Archive 1"), ytmCard("o2", "Archive 2"), ytmCard("o3", "Archive 3"))),
        )
        val pinnedKeys = setOf(spSections[0].stableKey.lowercase())
        val day1 = DualHomeMerge.selectDailyTodayShelves(spSections, ytSections, pinnedKeys, epochDay = 20000L, maxRows = 4)
        val rotations = (20000L..20005L).map { slot ->
            DualHomeMerge.selectDailyTodayShelves(spSections, ytSections, pinnedKeys, epochDay = slot, maxRows = 4)
                .map { it.title }
        }.distinct()

        assertTrue(day1.none { it.title == "Персональные подборки" })
        assertEquals(4, day1.size)
        assertTrue(rotations.size >= 3)
    }

    @Test
    fun buildYtmSectionsAssignsExactShelfLayoutKindForTracksVideosMixedAndCards() {
        val song = Track(
            uri = "ytmusic:track:s1",
            name = "Trending Song",
            durationMs = 190_000L,
            artists = listOf(ArtistRef("ytmusic:artist:UC1", "Artist 1")),
            album = null,
        )
        val playlist = Playlist("ytmusic:playlist:PL1", "Discover Mix", null, "YTM", emptyList(), 10)
        val video = YtmParse.YtmVideoCard("vid1", "Live Clip", "Artist 1", "https://i.ytimg.com/vi/vid1/hqdefault.jpg", "4:00")

        val shelves = listOf(
            YtmParse.YtmShelf(
                title = "Трендовые треки для вас",
                items = listOf(YtmParse.Item.Song(song)),
                layoutHint = YtmParse.ShelfLayoutHint.TRACKS_4ROW,
            ),
            YtmParse.YtmShelf(
                title = "Видеоклипы для вас",
                items = listOf(YtmParse.Item.Video(video)),
                layoutHint = YtmParse.ShelfLayoutHint.VIDEOS_16_9,
            ),
            YtmParse.YtmShelf(
                title = "Находки дня",
                items = listOf(
                    YtmParse.Item.PlaylistItem(playlist),
                    YtmParse.Item.Song(song),
                    YtmParse.Item.Video(video),
                ),
                layoutHint = YtmParse.ShelfLayoutHint.MIXED,
            ),
            YtmParse.YtmShelf(
                title = "Миксы для вас",
                items = listOf(YtmParse.Item.PlaylistItem(playlist)),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
            ),
        )

        val built = DualHomeMerge.buildYtmSections(shelves)
        assertEquals(4, built.size)
        assertEquals(ShelfLayoutKind.TRACKS_4ROW, built[0].layoutKind)
        assertEquals(ShelfLayoutKind.VIDEOS_16_9, built[1].layoutKind)
        assertEquals(ShelfLayoutKind.MIXED, built[2].layoutKind)
        assertEquals(2, built[2].cards.size)
        assertEquals(1, built[2].videos.size)
        assertEquals(ShelfLayoutKind.CARDS, built[3].layoutKind)
    }

    @Test
    fun buildYtmSectionsTrustsShelfLayoutHintWithoutTitleHeuristics() {
        val playlist = Playlist("ytmusic:playlist:PL1", "Clip Playlist", null, "YTM", emptyList(), 10)
        val video = YtmParse.YtmVideoCard("vid1", "Live Clip", "Artist 1", "https://i.ytimg.com/vi/vid1/hqdefault.jpg", "4:00")

        val shelves = listOf(
            YtmParse.YtmShelf(
                title = "Видеоклипы для вас",
                items = listOf(YtmParse.Item.PlaylistItem(playlist)),
                layoutHint = YtmParse.ShelfLayoutHint.CARDS,
            ),
            YtmParse.YtmShelf(
                title = "Нейтральная полка",
                items = listOf(YtmParse.Item.Video(video), YtmParse.Item.PlaylistItem(playlist)),
                layoutHint = YtmParse.ShelfLayoutHint.VIDEOS_16_9,
            ),
        )

        val built = DualHomeMerge.buildYtmSections(shelves)
        assertEquals(ShelfLayoutKind.CARDS, built[0].layoutKind)
        assertEquals(1, built[0].cards.size)
        assertEquals(ShelfLayoutKind.VIDEOS_16_9, built[1].layoutKind)
        assertTrue(built[1].cards.isEmpty())
        assertEquals(1, built[1].videos.size)
    }

    @Test
    fun mergeYtmShelvesAvoidsIdCollisionAcrossContinuationsWithSameTitle() {
        val initial = listOf(
            DualRecSection("tmp0", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p0", "Mix 0"))),
            DualRecSection("tmp1", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p1", "Mix 1"))),
            DualRecSection("tmp2", "Новинки", ServiceSource.YTM, cards = listOf(ytmCard("p2", "New 2"))),
            DualRecSection("tmp3", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p3", "Mix 3"))),
        )
        val page1 = DualHomeMerge.mergeYtmShelves(emptyList(), initial)

        val cont1 = listOf(
            DualRecSection("tmp4", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p4", "Mix 4"))),
            DualRecSection("tmp5", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p5", "Mix 5"))),
        )
        val merged1 = DualHomeMerge.mergeYtmShelves(page1, cont1)

        val cont2 = listOf(
            DualRecSection("tmp6", "Подборки YouTube Music", ServiceSource.YTM, cards = listOf(ytmCard("p6", "Mix 6"))),
        )
        val merged2 = DualHomeMerge.mergeYtmShelves(merged1, cont2)

        assertEquals(7, merged2.size)
        val ids = merged2.map { it.id }
        assertEquals(ids.distinct().size, ids.size)
    }

    @Test
    fun latestGenerationGateRejectsStaleTokensUnderConcurrentRequests() {
        val gate = LatestGenerationGate()
        val first = gate.next()
        val second = gate.next()

        assertEquals(false, gate.isLatest(first))
        assertTrue(gate.isLatest(second))
    }

    @Test
    fun buildSpotifySectionsMergesDuplicateTitlesAndFoldsSingleCardSpotlightsIntoRichCarousel() {
        val raw = listOf(
            Shelf(
                uri = "spotify:section:spot-1",
                title = "Тем, кому нравится Lotus Juice",
                items = listOf(MediaCard("spotify:playlist:spot1", MediaKind.PLAYLIST, "Japan Hits", "Spotify", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:playlists-1",
                title = "Рекомендуемые станции",
                items = listOf(
                    MediaCard("spotify:playlist:st1", MediaKind.PLAYLIST, "Station 1", "Spotify", emptyList()),
                    MediaCard("spotify:playlist:st2", MediaKind.PLAYLIST, "Station 2", "Spotify", emptyList()),
                ),
                total = 2,
            ),
            Shelf(
                uri = "spotify:section:spot-2",
                title = "Похоже на: Shao Dow",
                items = listOf(MediaCard("spotify:album:spot2", MediaKind.ALBUM, "Control", "TheManBeHisLa", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:playlists-2",
                title = "Рекомендуемые станции",
                items = listOf(
                    MediaCard("spotify:playlist:st2", MediaKind.PLAYLIST, "Station 2", "Spotify", emptyList()),
                    MediaCard("spotify:playlist:st3", MediaKind.PLAYLIST, "Station 3", "Spotify", emptyList()),
                ),
                total = 2,
            ),
            Shelf(
                uri = "spotify:section:spot-3",
                title = "Похоже на недавно прослушанное",
                items = listOf(MediaCard("spotify:playlist:spot3", MediaKind.PLAYLIST, "Anime Winners", "Spotify", emptyList())),
                total = 1,
            ),
        )

        val built = DualHomeMerge.buildSpotifySections(raw, excludePersonalHistory = true)
        assertEquals(listOf("Похоже на твои вкусы", "Рекомендуемые станции"), built.map { it.title })
        assertEquals(listOf("Japan Hits", "Control", "Anime Winners"), built[0].cards.map { it.title })
        assertEquals(listOf("Station 1", "Station 2", "Station 3"), built[1].cards.map { it.title })
    }

    @Test
    fun selectDailyTodayShelvesBalancesServicesPrefersRichShelvesAndIgnoresFilteredAdditions() {
        fun richSp(id: String, title: String) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.SPOTIFY,
            cards = listOf(spCard("${id}a", "A"), spCard("${id}b", "B"), spCard("${id}c", "C")),
        )
        fun richYt(id: String, title: String) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.YTM,
            cards = listOf(ytmCard("${id}a", "YA"), ytmCard("${id}b", "YB"), ytmCard("${id}c", "YC")),
        )

        val spBase = listOf(
            richSp("sp1", "Открытия и новинки"),
            richSp("sp2", "Похоже на твои вкусы"),
            richSp("sp3", "Жанры"),
            DualRecSection("sp-thin", "Одиночная полка", ServiceSource.SPOTIFY, cards = listOf(spCard("only", "One"))),
        )
        val ytBase = listOf(
            richYt("yt1", "Видеоклипы для вас"),
            richYt("yt2", "Находки дня"),
            richYt("yt3", "Новые релизы"),
            DualRecSection("yt-thin", "Тонкая полка", ServiceSource.YTM, cards = listOf(ytmCard("yonly", "YOne"))),
        )

        val picked = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = spBase,
            ytmSections = ytBase,
            pinnedKeys = emptySet(),
            epochDay = 42_000L,
            maxRows = 4,
        )

        assertEquals(4, picked.size)
        assertEquals(2, picked.count { it.service == ServiceSource.YTM })
        assertEquals(2, picked.count { it.service == ServiceSource.SPOTIFY })
        assertTrue(picked.all { it.cards.size >= 3 })

        // Adding a pinned/personal-history shelf must not shift the selected shelves within the same 12h slot.
        val pickedWithExtraExcluded = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = spBase + richSp("sp-pinned", "Закреплённая") + richSp("sp-hist", "Недавние"),
            ytmSections = ytBase,
            pinnedKeys = setOf(DualHomeMerge.sectionStableKey(ServiceSource.SPOTIFY, "sp-pinned", "Закреплённая").lowercase()),
            epochDay = 42_000L,
            maxRows = 4,
        )
        assertEquals(picked.map { it.stableKey }, pickedWithExtraExcluded.map { it.stableKey })
    }

    @Test
    fun buildSpotifySectionsFoldsArbitrarySingleCardJunkShelvesAndTodayBackfillsRichYtm() {
        val raw = listOf(
            Shelf(
                uri = "spotify:section:junk1",
                title = "Электроника и джаз",
                items = listOf(MediaCard("spotify:playlist:j1", MediaKind.PLAYLIST, "Junk 1", "Spotify", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:junk2",
                title = "Утренний кофе",
                items = listOf(MediaCard("spotify:playlist:j2", MediaKind.PLAYLIST, "Junk 2", "Spotify", emptyList())),
                total = 1,
            ),
            Shelf(
                uri = "spotify:section:mfy",
                title = "Только для тебя, lolMarov",
                items = listOf(MediaCard("spotify:playlist:m1", MediaKind.PLAYLIST, "Discover Weekly", "Spotify", emptyList())),
                total = 1,
            ),
        )
        val builtSp = DualHomeMerge.buildSpotifySections(raw, excludePersonalHistory = true)
        assertEquals(listOf("Похоже на твои вкусы", "Только для тебя, lolMarov"), builtSp.map { it.title })
        assertEquals(listOf("Junk 1", "Junk 2"), builtSp[0].cards.map { it.title })

        val richYt = (1..4).map { idx ->
            DualRecSection(
                id = "yt$idx",
                title = "Богатая полка YTM $idx",
                service = ServiceSource.YTM,
                cards = listOf(ytmCard("y${idx}a", "A"), ytmCard("y${idx}b", "B"), ytmCard("y${idx}c", "C")),
            )
        }
        val onlySingleSp = listOf(
            DualRecSection("sp1", "Одиночная полка", ServiceSource.SPOTIFY, cards = listOf(spCard("s1", "One"))),
        )
        val selected = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = onlySingleSp,
            ytmSections = richYt,
            pinnedKeys = emptySet(),
            epochDay = 42_000L,
            maxRows = 4,
        )
        assertEquals(4, selected.size)
        assertTrue(selected.all { it.cards.size >= 3 })
        assertTrue(selected.none { it.title == "Одиночная полка" })
    }

    @Test
    fun selectDailyTodayShelvesVariantASelectsSixTopAndFourDeepWithStrictThreeItemMinimum() {
        fun richSp(id: String, title: String, isDeep: Boolean) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.SPOTIFY,
            cards = listOf(spCard("${id}a", "A"), spCard("${id}b", "B"), spCard("${id}c", "C")),
            isDeep = isDeep,
        )
        fun richYt(id: String, title: String, isDeep: Boolean) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.YTM,
            cards = listOf(ytmCard("${id}a", "YA"), ytmCard("${id}b", "YB"), ytmCard("${id}c", "YC")),
            isDeep = isDeep,
        )

        val spSections = listOf(
            richSp("spotify:section:t1", "Soundtrack your Monday late night", isDeep = false),
            richSp("spotify:section:t2", "Любимые исполнители", isDeep = false),
            richSp("spotify:section:t3", "Рекомендуемые станции", isDeep = false),
            richSp("spotify:section:t4", "Похоже на твои вкусы", isDeep = false),
            DualRecSection("sp-junk-1", "1-card junk", ServiceSource.SPOTIFY, cards = listOf(spCard("j1", "J1")), isDeep = false),
            DualRecSection("sp-junk-2", "2-card junk", ServiceSource.SPOTIFY, cards = listOf(spCard("j2a", "J2a"), spCard("j2b", "J2b")), isDeep = false),
            richSp("spotify:section:d1", "Альбомы с треками", isDeep = true),
            richSp("spotify:section:d2", "Слушать вместе", isDeep = true),
            richSp("spotify:section:d3", "Десятилетия", isDeep = true),
        )
        val ytSections = listOf(
            richYt("yt-t1", "Быстрый выбор", isDeep = false),
            richYt("yt-t2", "Послушать ещё раз", isDeep = false),
            richYt("yt-t3", "Видеоклипы для вас", isDeep = false),
            richYt("yt-t4", "Миксы из треков", isDeep = false),
            DualRecSection("yt-junk-2", "2-video junk", ServiceSource.YTM, videos = listOf(VideoClipItem("v1", "V1", "A", "", ""), VideoClipItem("v2", "V2", "A", "", "")), isDeep = false),
            richYt("yt-d1", "Кавер-версии и ремиксы", isDeep = true),
            richYt("yt-d2", "Новые релизы", isDeep = true),
            richYt("yt-d3", "Забытые хиты", isDeep = true),
        )

        val picked = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = spSections,
            ytmSections = ytSections,
            pinnedKeys = emptySet(),
            epochDay = 42_001L,
            maxRows = 10,
        )

        assertEquals(10, picked.size)
        assertTrue(picked.all { it.cards.size + it.tracks.size + it.videos.size >= 3 })
        assertTrue(picked.none { "junk" in it.title })

        val topHalf = picked.take(6)
        val deepHalf = picked.drop(6)
        assertTrue(topHalf.all { !it.isDeep })
        assertTrue(deepHalf.all { it.isDeep })
        assertEquals(
            listOf(
                ServiceSource.YTM, ServiceSource.SPOTIFY,
                ServiceSource.YTM, ServiceSource.SPOTIFY,
                ServiceSource.YTM, ServiceSource.SPOTIFY,
            ),
            topHalf.map { it.service },
        )
        assertEquals(
            listOf(ServiceSource.YTM, ServiceSource.SPOTIFY, ServiceSource.YTM, ServiceSource.SPOTIFY),
            deepHalf.map { it.service },
        )
        assertEquals(picked.map { it.id }.distinct().size, picked.size)

        // Strict >= 3 threshold: even when total rich shelves < 10, 1-2 item shelves must never be pulled in.
        val sparsePicked = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = listOf(
                richSp("sp-only", "Богатая Spotify", isDeep = false),
                DualRecSection("sp-two", "Две карточки", ServiceSource.SPOTIFY, cards = listOf(spCard("a", "A"), spCard("b", "B"))),
            ),
            ytmSections = listOf(
                richYt("yt-1", "Богатая YTM 1", isDeep = false),
                richYt("yt-2", "Богатая YTM 2", isDeep = false),
                DualRecSection("yt-one", "Одна карточка", ServiceSource.YTM, cards = listOf(ytmCard("y1", "Y1"))),
            ),
            pinnedKeys = emptySet(),
            epochDay = 42_001L,
            maxRows = 10,
        )
        assertEquals(3, sparsePicked.size)
        assertTrue(sparsePicked.all { it.cards.size >= 3 })
    }

    @Test
    fun selectDailyTodayShelvesExcludesPinnedByKeyAndNormalizedTitleAndMergesSpotifyDuplicates() {
        fun richSp(id: String, title: String, cardPrefix: String, isDeep: Boolean = false) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.SPOTIFY,
            cards = listOf(spCard("${cardPrefix}1", "A"), spCard("${cardPrefix}2", "B"), spCard("${cardPrefix}3", "C")),
            isDeep = isDeep,
        )
        fun richYt(id: String, title: String) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.YTM,
            cards = listOf(ytmCard("${id}1", "YA"), ytmCard("${id}2", "YB"), ytmCard("${id}3", "YC")),
        )

        // Merging Home + Made for You shelves with different sectionIds but matching normalized titles
        val homeSp = listOf(
            richSp("spotify:section:home_mfy", "Только для тебя, lolMarov", "hm", isDeep = false),
            richSp("spotify:section:home_st", "Soundtrack your Monday morning", "st", isDeep = false),
        )
        val mfySp = listOf(
            richSp("spotify:section:mfy_tab", "Только для тебя", "mfy", isDeep = true),
            richSp("spotify:section:mfy_new", "Новые релизы", "rel", isDeep = true),
        )
        val mergedSp = DualHomeMerge.mergeSpotifySectionLists(homeSp, mfySp)
        assertEquals(listOf("Только для тебя, lolMarov", "Soundtrack your Monday morning", "Новые релизы"), mergedSp.map { it.title })
        assertEquals(6, mergedSp[0].cards.size)
        assertEquals(false, mergedSp[0].isDeep)

        // Pinning "Только для тебя, lolMarov" with old key + "Soundtrack your Monday morning" + Spotify "Новые релизы"
        // must exclude all matching normalized titles from Spotify, WITHOUT excluding YTM "Новые релизы".
        val pinnedRefs = listOf(
            com.music.spotui.data.preferences.PinnedShelfRef(
                ServiceSource.SPOTIFY,
                "spotify:section:old_mfy_id",
                "Только для тебя, lolMarov",
            ),
            com.music.spotui.data.preferences.PinnedShelfRef(
                ServiceSource.SPOTIFY,
                "spotify:section:old_soundtrack_id",
                "Soundtrack your Monday morning",
            ),
            com.music.spotui.data.preferences.PinnedShelfRef(
                ServiceSource.SPOTIFY,
                "spotify:section:mfy_new",
                "Новые релизы",
            ),
        )

        val candidateSp = listOf(
            richSp("spotify:section:new_mfy_id", "Только для тебя", "x1"),
            richSp("spotify:section:new_mfy_en", "Made for you, lolMarov", "x2"),
            richSp("spotify:section:new_soundtrack_id", "Soundtrack your Monday late night", "x3"),
            richSp("spotify:section:mfy_new_2", "Новые релизы", "x4"),
            richSp("spotify:section:keep_sp", "Любимые исполнители", "x5"),
        )
        val candidateYt = listOf(
            richYt("yt-rel", "Новые релизы"),
            richYt("yt-qp", "Быстрый выбор"),
        )

        val picked = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = candidateSp,
            ytmSections = candidateYt,
            pinnedKeys = pinnedRefs.mapTo(HashSet()) { it.key.lowercase() },
            epochDay = 42_002L,
            maxRows = 10,
            pinnedRefs = pinnedRefs,
        )

        val spTitles = picked.filter { it.service == ServiceSource.SPOTIFY }.map { it.title }
        val ytTitles = picked.filter { it.service == ServiceSource.YTM }.map { it.title }
        assertEquals(listOf("Made for you, lolMarov", "Любимые исполнители"), spTitles)
        assertTrue("Новые релизы" in ytTitles)
        assertTrue(spTitles.none { "только для тебя" in it.lowercase() || "soundtrack your" in it.lowercase() || "новые релизы" in it.lowercase() })
    }

    @Test
    fun mergeExploreMoodsAndCategoriesExcludePodcastsMergeDuplicatesAndRetainBothServices() {
        val spCategories = listOf(
            Category("spotify:page:podcasts", "Подкасты и шоу", emptyList(), "#111111"),
            Category("spotify:page:focus", "Фокус", emptyList(), "#6B8AFF"),
            Category("spotify:page:indie", "Инди", emptyList(), "invalid"),
        )
        val spMoods = DualHomeMerge.buildSpotifyCategoryMoods(spCategories)
        assertEquals(listOf("Фокус", "Инди"), spMoods.map { it.title })
        assertEquals(0xFF6B8AFFL, spMoods[0].colorArgb)
        assertEquals("spotify:page:focus", spMoods[0].spotifyCategoryUri)

        val ytMoods = listOf(
            YtmParse.YtmMoodTile("Фокус", "FEmusic_moods_focus", "p_focus", 0xFF123456L),
            YtmParse.YtmMoodTile("Подкасты", "FEmusic_podcasts", null, null),
            YtmParse.YtmMoodTile("K-Pop", "FEmusic_moods_kpop", "p_kpop", 0xFFAA2244L),
        )
        val ytNavButtons = listOf(
            YtmParse.YtmMoodTile("Новые релизы", "FEmusic_new_releases", null, null),
            YtmParse.YtmMoodTile("Азиатская поп-музыка", "FEmusic_asian_pop", "p_ap", 0xFF334455L),
        )

        val merged = DualHomeMerge.mergeExploreMoods(
            spotifyCategories = spMoods,
            ytmMoods = ytMoods,
            ytmNavButtons = ytNavButtons,
            maxItems = 24,
        )
        assertTrue(merged.none { "подкаст" in it.title.lowercase() })
        assertTrue(merged.none { it.browseId == "FEmusic_new_releases" })

        val focus = merged.first { it.title == "Фокус" }
        assertEquals("FEmusic_moods_focus", focus.browseId)
        assertEquals("spotify:page:focus", focus.spotifyCategoryUri)
        assertEquals(null, focus.service)
        assertTrue(merged.any { it.title == "Инди" && it.service == ServiceSource.SPOTIFY })
        assertTrue(merged.any { it.title == "K-Pop" && it.service == ServiceSource.YTM })
        assertTrue(merged.any { it.title == "Азиатская поп-музыка" })
        assertTrue(merged.size >= 8)

        val allCats = DualHomeMerge.allExploreCategories(
            DualExploreState(
                moods = merged,
                spotifyCategories = spMoods + MoodItem("Джаз", 0xFF445566L, "Джаз", spotifyCategoryUri = "spotify:page:jazz", service = ServiceSource.SPOTIFY),
                ytmNavButtons = ytNavButtons.map { MoodItem(it.title, it.stripeColorArgb ?: 0L, it.title, it.browseId, it.params, service = ServiceSource.YTM) },
            ),
        )
        assertTrue(allCats.any { it.title == "Джаз" })
        assertEquals(allCats.map { it.title.lowercase() }.distinct().size, allCats.size)
    }

    @Test
    fun buildSpotifyExploreCategoryShelvesAndSelectExploreShelvesAlternateRichNonRedundantShelves() {
        fun cards(prefix: String, count: Int = 3) = (1..count).map { i ->
            MediaCard("spotify:playlist:${prefix}_$i", MediaKind.PLAYLIST, "$prefix $i", "Spotify", emptyList())
        }
        val spPages = listOf(
            Category("spotify:page:rock", "Рок", emptyList(), null) to BrowsePage(
                uri = "spotify:page:rock",
                title = "Рок",
                shelves = listOf(Shelf("s1", "Популярные плейлисты", cards("Rock"), 3)),
            ),
            Category("spotify:page:jazz", "Джаз", emptyList(), null) to BrowsePage(
                uri = "spotify:page:jazz",
                title = "Джаз",
                shelves = listOf(Shelf("s2", "Новинки", cards("Jazz"), 3)),
            ),
            Category("spotify:page:focus", "Фокус", emptyList(), null) to BrowsePage(
                uri = "spotify:page:focus",
                title = "Фокус",
                shelves = listOf(
                    Shelf("s3a", "Focus 1", cards("F1", 1), 1),
                    Shelf("s3b", "Focus 2", cards("F2", 2), 2),
                ),
            ),
        )
        val spExploreShelves = DualHomeMerge.buildSpotifyExploreCategoryShelves(spPages)
        assertEquals(listOf("Рок", "Джаз · Новинки", "Фокус"), spExploreShelves.map { it.title })
        assertEquals(3, spExploreShelves[2].cards.size)

        fun ytShelf(id: String, title: String, count: Int = 3) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.YTM,
            cards = (1..count).map { i -> ytmCard("${id}_$i", "$title $i") },
        )
        val ytExploreShelves = listOf(
            ytShelf("y1", "Новые альбомы и синглы"),
            ytShelf("y2", "Тренды недели"),
            ytShelf("y3", "Популярное в мире"),
            ytShelf("y4", "Подборки настроения"),
        )
        val selected = DualHomeMerge.selectExploreShelves(
            spotifyShelves = spExploreShelves,
            ytmShelves = ytExploreShelves,
            maxRows = 6,
        )
        assertEquals(6, selected.size)
        assertEquals(
            listOf(
                ServiceSource.SPOTIFY, ServiceSource.YTM,
                ServiceSource.SPOTIFY, ServiceSource.YTM,
                ServiceSource.SPOTIFY, ServiceSource.YTM,
            ),
            selected.map { it.service },
        )
        // Redundant "Новые альбомы и синглы" is deprioritized behind the 3 non-redundant YTM shelves
        assertTrue(selected.none { it.title == "Новые альбомы и синглы" })
    }

    @Test
    fun itemCountDoesNotDoubleCountSongsAndDailyDiscoveriesStripsDuplicateMainRecommendation() {
        val songs = (1..9).map { i ->
            Track(
                uri = "ytmusic:track:sq$i",
                name = "Song $i",
                durationMs = 180_000L,
                artists = listOf(ArtistRef("ytmusic:artist:UC$i", "Artist $i")),
                album = null,
            )
        }
        val forYouPl = Playlist("ytmusic:playlist:RDTMAK5uy_disc", "Рекомендации для вас", null, "YTM", emptyList(), 30)

        // 9 songs + 1 playlist = 10 unique items (NOT 19)
        val builtRich = DualHomeMerge.buildYtmSections(
            listOf(
                YtmParse.YtmShelf(
                    title = "Находки дня",
                    items = songs.map { YtmParse.Item.Song(it) } + YtmParse.Item.PlaylistItem(forYouPl),
                    layoutHint = YtmParse.ShelfLayoutHint.MIXED,
                ),
            ),
        ).single()
        assertEquals(10, with(DualHomeMerge) { builtRich.itemCount() })

        // 1 song + 1 playlist = 2 unique items (NOT 3), so it must NOT qualify for >= 3 threshold
        val builtTwo = DualHomeMerge.buildYtmSections(
            listOf(
                YtmParse.YtmShelf(
                    title = "Находки дня",
                    items = listOf(YtmParse.Item.Song(songs.first()), YtmParse.Item.PlaylistItem(forYouPl)),
                    layoutHint = YtmParse.ShelfLayoutHint.MIXED,
                ),
            ),
        ).single()
        assertEquals(2, with(DualHomeMerge) { builtTwo.itemCount() })

        // When «Находки дня» has only «Рекомендации для вас» (already in Main Recommendations), drop it from Today
        val loneDup = DualRecSection(
            id = "yt-dd-only-dup",
            title = "Находки дня",
            service = ServiceSource.YTM,
            cards = listOf(ytmCard("RDTMAK5uy_disc", "Рекомендации для вас")),
        )
        val mainRecs = listOf(ytmCard("RDTMAK5uy_disc", "Рекомендации для вас"))
        val todayAfterLoneDup = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = emptyList(),
            ytmSections = listOf(loneDup),
            pinnedKeys = emptySet(),
            epochDay = 100L,
            maxRows = 10,
            mainRecommendations = mainRecs,
        )
        assertTrue(todayAfterLoneDup.isEmpty())

        // When «Находки дня» has 9 square songs + «Рекомендации для вас», strip duplicate and keep 9 songs as CARDS
        val todayRich = DualHomeMerge.selectDailyTodayShelves(
            spotifySections = emptyList(),
            ytmSections = listOf(builtRich),
            pinnedKeys = emptySet(),
            epochDay = 100L,
            maxRows = 10,
            mainRecommendations = mainRecs,
        )
        assertEquals(1, todayRich.size)
        val sanitized = todayRich.single()
        assertEquals(ShelfLayoutKind.CARDS, sanitized.layoutKind)
        assertEquals(9, sanitized.cards.size)
        assertTrue(sanitized.cards.none { it.title == "Рекомендации для вас" })
    }

    @Test
    fun selectExploreShelvesExcludesTodayShelvesAndSupportsTenAlternatingRows() {
        fun spShelf(id: String, title: String) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.SPOTIFY,
            cards = listOf(spCard("${id}1", "A"), spCard("${id}2", "B"), spCard("${id}3", "C")),
        )
        fun ytShelf(id: String, title: String) = DualRecSection(
            id = id,
            title = title,
            service = ServiceSource.YTM,
            cards = listOf(ytmCard("${id}1", "YA"), ytmCard("${id}2", "YB"), ytmCard("${id}3", "YC")),
        )

        val spExplore = (1..6).map { i -> spShelf("sp$i", "SP Genre $i") } + spShelf("sp-dup", "Миксы дня")
        val ytExplore = (1..6).map { i -> ytShelf("yt$i", "YT Discovery $i") } + ytShelf("yt-dup", "Находки дня")
        val today = listOf(
            spShelf("sp-today", "Миксы дня"),
            ytShelf("yt-today", "Находки дня"),
        )

        val selected = DualHomeMerge.selectExploreShelves(
            spotifyShelves = spExplore,
            ytmShelves = ytExplore,
            maxRows = 10,
            excludedShelves = today,
        )
        assertEquals(10, selected.size)
        assertTrue(selected.none { it.title == "Миксы дня" || it.title == "Находки дня" })
        assertEquals(5, selected.count { it.service == ServiceSource.SPOTIFY })
        assertEquals(5, selected.count { it.service == ServiceSource.YTM })
    }

    @Test
    fun mergeDualCardsPreferringCoverUpgradesBlankCoverFromSecondaryCard() {
        val blank = DualRecCard("37i9dQZEVXb1", "spotify:playlist:37i9dQZEVXb1", "Радар новинок", "Spotify", "", ServiceSource.SPOTIFY)
        val withArt = DualRecCard("37i9dQZEVXb1", "spotify:playlist:37i9dQZEVXb1", "Радар новинок", "Spotify", "https://newjams-images.scdn.co/rr.jpg", ServiceSource.SPOTIFY)

        val merged = DualHomeMerge.mergeDualCardsPreferringCover(listOf(blank, withArt))
        assertEquals(1, merged.size)
        assertEquals("https://newjams-images.scdn.co/rr.jpg", merged.single().coverUri)
    }

    @Test
    fun isPlaceholderReleaseRadarCoverDetectsServerSilhouettesAndPreservesValidArtwork() {
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover(""))
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover("https://open.spotifycdn.com/cdn/images/playlist-placeholder.svg"))
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover("https://misc.scdn.co/liked-songs/silhouette.png"))
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover("https://newjams-images.scdn.co/image/ab67647800003f8a/dt/v3/release-radar//en"))
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover("https://mosaic.scdn.co/640/"))
        assertTrue(DualHomeMerge.isPlaceholderReleaseRadarCover("https://newjams-images.scdn.co/image/ab67647800003f8a/dt/v3/release-radar/abc/ru"))

        assertFalse(DualHomeMerge.isPlaceholderReleaseRadarCover("https://newjams-images.scdn.co/rr-info.jpg"))
        assertFalse(DualHomeMerge.isPlaceholderReleaseRadarCover("https://i.scdn.co/image/ab67616d00001e02abcd1234"))
    }

    @Test
    fun prioritizeSpotifyPersonalMixCardsPlacesMadeForYouMixesAheadOfAlbumsAndExcludesMainRecs() {
        val discoverWeekly = spCard("37i9dQZEVXc1", "Открытия недели")
        val albumCard = DualRecCard("alb1", "spotify:album:alb1", "Random Album", "Artist", "", ServiceSource.SPOTIFY, MediaKind.ALBUM)
        val dailyMix1 = spCard("37i9dQZF1E35a", "Микс дня 1")
        val onRepeat = spCard("37i9dQZF1Ep1", "На повторе")
        val daylist = DualRecCard("dl1", "spotify:playlist:37i9dQZF1Eday", "Daylist", "Spotify", "", ServiceSource.SPOTIFY)
        val blend = DualRecCard("bl1", "spotify:playlist:userblend1", "Синтез", "Spotify", "", ServiceSource.SPOTIFY)

        val mfySections = listOf(
            DualRecSection(
                id = "mfy",
                title = "Только для тебя",
                service = ServiceSource.SPOTIFY,
                cards = listOf(dailyMix1, onRepeat, daylist, blend),
            ),
        )
        val allSpCards = listOf(albumCard, discoverWeekly, dailyMix1, onRepeat, daylist, blend)
        val ordered = DualHomeMerge.prioritizeSpotifyPersonalMixCards(
            mfySections = mfySections,
            allSpCards = allSpCards,
            excludedUris = setOf(discoverWeekly.uri),
        )

        assertEquals(
            listOf("Микс дня 1", "На повторе", "Daylist", "Синтез", "Random Album"),
            ordered.map { it.title },
        )
    }

    @Test
    fun todayRotationSlotChangesEveryThreeDaysAndExploreExcludesPersonalBubbleShelves() {
        val d0 = LocalDate.of(2026, 12, 9)
        val slot0 = todayRotationSlot(d0)
        assertEquals(slot0, todayRotationSlot(d0.plusDays(1)))
        assertEquals(slot0, todayRotationSlot(d0.plusDays(2)))
        assertNotEquals(slot0, todayRotationSlot(d0.plusDays(3)))

        val bubble = DualRecSection("yt-la", "Послушать ещё раз", ServiceSource.YTM, cards = listOf(ytmCard("1", "A"), ytmCard("2", "B"), ytmCard("3", "C")))
        val editorial = DualRecSection("yt-ed", "Чарты настроения", ServiceSource.YTM, cards = listOf(ytmCard("4", "D"), ytmCard("5", "E"), ytmCard("6", "F")))
        val picked = DualHomeMerge.selectExploreShelves(
            spotifyShelves = emptyList(),
            ytmShelves = listOf(bubble, editorial),
            maxRows = 6,
            excludedShelves = emptyList(),
        )
        assertEquals(listOf("Чарты настроения"), picked.map { it.title })
    }
}
