package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.MediaCard
import app.myspoti.api.MediaKind
import app.myspoti.api.Playlist
import app.myspoti.api.Shelf
import app.myspoti.api.Track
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
            DualRecSection("sp1", "Персональные подборки", ServiceSource.SPOTIFY, cards = listOf(spCard("p1", "daylist"))),
            DualRecSection("sp2", "Миксы дня", ServiceSource.SPOTIFY, cards = listOf(spCard("d1", "Daily Mix 1"))),
            DualRecSection("sp3", "Новые релизы", ServiceSource.SPOTIFY, cards = listOf(spCard("n1", "Friday"))),
        )
        val ytSections = listOf(
            DualRecSection("yt1", "Видеоклипы для вас", ServiceSource.YTM, videos = listOf(VideoClipItem("v1", "Clip", "Art", "", "")), layoutKind = ShelfLayoutKind.VIDEOS_16_9),
            DualRecSection("yt2", "Миксы из треков", ServiceSource.YTM, tracks = listOf(DualTrackItem("t1", "ytmusic:track:t1", "Song", "Art", service = ServiceSource.YTM, playUrl = "ytmusic:track:t1")), layoutKind = ShelfLayoutKind.TRACKS_4ROW),
            DualRecSection("yt3", "Вы давно не слушали", ServiceSource.YTM, cards = listOf(ytmCard("o1", "Archive"))),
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
}
