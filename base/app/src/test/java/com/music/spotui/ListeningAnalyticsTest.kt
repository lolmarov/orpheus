package com.music.spotui

import com.music.spotui.data.local.ClipVideoType
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.local.EventKind
import com.music.spotui.data.local.GenreSource
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.ListeningSessionTracker
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.local.PlayedInterval
import com.music.spotui.data.local.PlayedIntervals
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.data.local.classifyLocalPlayback
import com.music.spotui.video.AudioAlign
import com.music.spotui.video.ClipState
import com.music.spotui.video.MediaSessionState
import com.music.spotui.data.preferences.PreferredMediaMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ListeningAnalyticsTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private var seq = 1

    private fun ev(
        id: String = "ev-${seq++}",
        profileId: String = "p1",
        kind: EventKind = EventKind.MUSIC,
        trackKey: String? = null,
        title: String = "T",
        artist: String = "A",
        album: String = "Al",
        genre: String = "pop",
        genreSource: GenreSource = if (genre.isNotBlank() && genre != "unknown") GenreSource.TRACK_METADATA else GenreSource.NONE,
        day: String = "2024-01-10",
        hour: Int = 12,
        mins: Long = 3L,
        entry: EntryContext = EntryContext.SEARCH,
        catalog: ListeningCatalog = ListeningCatalog.SPOTIFY,
        delivery: PlaybackDelivery = PlaybackDelivery.ONLINE,
        offline: Boolean = delivery == PlaybackDelivery.OFFLINE,
        liked: Boolean = false,
        complete: Boolean? = true,
        visible: Boolean = true,
        videoType: ClipVideoType = if (kind == EventKind.CLIP) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
        visibleClipMins: Long = if (kind == EventKind.CLIP && visible && videoType == ClipVideoType.OFFICIAL) mins else 0L,
    ): ListeningEvent {
        val zone = ZoneId.of("UTC")
        val ld = LocalDate.parse(day)
        val startMs = ld.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
        val playedMs = mins * 60_000L
        return ListeningEvent(
            eventId = id,
            profileId = profileId,
            kind = kind,
            trackKey = trackKey ?: "$artist\u0000$title",
            title = title,
            artist = artist,
            artists = listOf(artist),
            album = album,
            catalog = catalog,
            delivery = delivery,
            offline = offline,
            startedAtMs = startMs,
            endedAtMs = startMs + playedMs,
            localDate = day,
            startHour = hour,
            zoneId = "UTC",
            durationMs = playedMs,
            playedMs = playedMs,
            completed90 = complete,
            visibleOfficialClipMs = visibleClipMins * 60_000L,
            clipVisible = visible,
            clipVideoType = videoType,
            entryContext = entry,
            genre = genre,
            genreSource = genreSource,
            liked = liked,
            likedAtMs = if (liked) startMs else null,
        )
    }

    // ── Port of listening.test.cjs ──────────────────────────────────────────────

    @Test
    fun onlyUnambiguousTagsForSameRecordingAndProfileFillMissingGenres() {
        val events = listOf(
            ev(trackKey = "spotify:track:one", genre = "pop"),
            ev(trackKey = "spotify:track:one", genre = ""),
            ev(trackKey = "spotify:track:two", genre = ""),
            ev(trackKey = "spotify:track:two", genre = "rock", profileId = "other"),
            ev(trackKey = "spotify:track:three", genre = "jazz"),
            ev(trackKey = "spotify:track:three", genre = "pop"),
            ev(trackKey = "spotify:track:three", genre = ""),
        )
        val report = ListeningAnalytics.buildReport(
            events, StatsPeriod.Last7Days, today = LocalDate.parse("2024-01-10"), profileId = "p1",
        )
        assertEquals(9L, report.genres.single { it.name == "pop" }.minutes)
        assertEquals(6L, report.genres.single { !it.verified }.minutes)
        assertEquals(18L, report.totalMinutes)
        assertFalse(report.genres.any { it.name == "rock" })
    }

    @Test
    fun measuredWeekCannotBeComparedToLegacyOnlyWeek() {
        val history = listOf(ev(day = "2024-01-03").copy(legacy = true), ev(day = "2024-01-10"))
        val report = ListeningAnalytics.buildReport(history, StatsPeriod.Last7Days, today = LocalDate.parse("2024-01-10"))
        assertNull(report.deltaPercent)
        assertEquals(3L, report.totalMinutes)
    }

    @Test
    fun listeningEmptyInputReturnsEmpty() {
        val out = ListeningAnalytics.analyzeListening(emptyList(), LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertTrue(out.music.isEmpty())
        assertTrue(out.clips.isEmpty())
        assertTrue(out.returns.isEmpty())
        assertTrue(out.discoveries.isEmpty())
    }

    @Test
    fun officialVisibleClipCountsInMusicClipsAndReturns() {
        val events = listOf(
            ev(artist = "Gorillaz", title = "DARE", day = "2023-11-01"),
            ev(kind = EventKind.CLIP, artist = "Gorillaz", title = "DARE", day = "2024-01-10", videoType = ClipVideoType.OFFICIAL, visible = true),
            ev(kind = EventKind.CLIP, artist = "Gorillaz", title = "DARE", day = "2024-01-11", videoType = ClipVideoType.OFFICIAL, visible = true),
            ev(kind = EventKind.CLIP, artist = "Gorillaz", title = "DARE", day = "2024-01-12", videoType = ClipVideoType.OFFICIAL, visible = true),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(
            listOf("2023-11-01", "2024-01-10", "2024-01-11", "2024-01-12"),
            out.music.map { it.localDate },
        )
        assertTrue(out.music.all { it.kind == EventKind.MUSIC })
        assertEquals(3, out.clips.size)
        assertEquals(1, out.returns.size)
        val ret = out.returns.single()
        assertEquals("Gorillaz", ret.artist)
        assertEquals("DARE", ret.title)
        assertEquals(3, ret.count)
        assertEquals(70, ret.gapDays)
        assertEquals(3, ret.distinctDays)
    }

    @Test
    fun audioAndClipOfSameTrackCombineForReturns() {
        val events = listOf(
            ev(artist = "X", title = "H", day = "2023-12-01"),
            ev(artist = "X", title = "H", day = "2024-01-05"),
            ev(kind = EventKind.CLIP, artist = "X", title = "H", day = "2024-01-06"),
            ev(artist = "X", title = "H", day = "2024-01-06"),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(4, out.music.size)
        assertEquals(1, out.clips.size)
        val ret = out.returns.single()
        assertEquals(3, ret.count)
        assertEquals(35, ret.gapDays)
        assertEquals(2, ret.distinctDays)
    }

    @Test
    fun duplicateEventIdsDeduplicateKeepingFirstWithoutMutatingInput() {
        val firstMusic = ev(id = "m1", artist = "D", title = "Dup", day = "2024-01-10", mins = 3)
        val dupMusic = firstMusic.copy(playedMs = 99 * 60_000L) // different payload, same id
        val firstClip = ev(id = "c1", kind = EventKind.CLIP, artist = "D", title = "Dup", day = "2024-01-10")
        val dupClip = firstClip.copy()
        val input = listOf(firstMusic, dupMusic, firstClip, dupClip)
        val snapshot = input.toList()

        val out = ListeningAnalytics.analyzeListening(input, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(snapshot, input)
        assertEquals(2, out.music.size)
        assertEquals(1, out.clips.size)
        assertEquals(1, out.discoveries.size)
        assertEquals("D", out.discoveries.single().artist)
        assertEquals(2, out.discoveries.single().playCount)
    }

    @Test
    fun backgroundCanvasAndHiddenClipsAreExcludedFromMusicAndClips() {
        val events = listOf(
            ev(kind = EventKind.CLIP, artist = "B", title = "BG", day = "2024-01-05", videoType = ClipVideoType.BACKGROUND, visible = true),
            ev(kind = EventKind.CLIP, artist = "B", title = "CANVAS", day = "2024-01-07", videoType = ClipVideoType.CANVAS, visible = true),
            ev(kind = EventKind.CLIP, artist = "B", title = "PREVIEW", day = "2024-01-07", videoType = ClipVideoType.PREVIEW, visible = true),
            ev(kind = EventKind.CLIP, artist = "B", title = "HIDDEN", day = "2024-01-08", videoType = ClipVideoType.OFFICIAL, visible = false),
            ev(kind = EventKind.CLIP, artist = "B", title = "OK", day = "2024-01-09", videoType = ClipVideoType.OFFICIAL, visible = true),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(listOf("OK"), out.music.map { it.title })
        assertEquals(listOf("OK"), out.clips.map { it.title })
        assertEquals(listOf("OK"), out.discoveries.map { it.firstTrackTitle })
    }

    @Test
    fun inclusivePeriodBoundariesAndInvertedRange() {
        val events = listOf(
            ev(artist = "E", title = "Before", day = "2023-12-31"),
            ev(artist = "E", title = "Start", day = "2024-01-01"),
            ev(kind = EventKind.CLIP, artist = "E", title = "LastDay", day = "2024-01-31"),
            ev(artist = "E", title = "After", day = "2024-02-01"),
            ev(kind = EventKind.CLIP, artist = "E", title = "ClipBefore", day = "2023-12-31"),
            ev(kind = EventKind.CLIP, artist = "E", title = "ClipAfter", day = "2024-02-01"),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(6, out.music.size)
        assertEquals(listOf("LastDay"), out.clips.map { it.title })
        assertTrue(out.discoveries.isEmpty())

        val inverted = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-31"), LocalDate.parse("2024-01-01"))
        assertTrue(inverted.music.isEmpty())
        assertTrue(inverted.clips.isEmpty())
    }

    @Test
    fun singleReturnAndSameDayRepeatsDoNotQualifyForReturns() {
        val events = listOf(
            ev(title = "One", day = "2023-11-01"),
            ev(title = "One", day = "2024-01-10"),
            ev(title = "SameDay", day = "2023-11-01"),
            ev(title = "SameDay", day = "2024-01-10"),
            ev(title = "SameDay", day = "2024-01-10"),
            ev(title = "SameDay", day = "2024-01-10"),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertTrue(out.returns.isEmpty())
    }

    @Test
    fun gap29DaysRejectedAndExactly30DaysAccepted() {
        val events = listOf(
            ev(title = "G29", day = "2023-12-03"),
            ev(title = "G30", day = "2023-12-02"),
            ev(title = "G29", day = "2024-01-01"),
            ev(title = "G29", day = "2024-01-02"),
            ev(title = "G29", day = "2024-01-03"),
            ev(title = "G30", day = "2024-01-01"),
            ev(title = "G30", day = "2024-01-02"),
            ev(title = "G30", day = "2024-01-03"),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(1, out.returns.size)
        assertEquals("G30", out.returns.single().title)
        assertEquals(30, out.returns.single().gapDays)
    }

    @Test
    fun gapInsideLongPeriodAndFrequentReturnsSortingAndSparseRejection() {
        val midEvents = listOf(
            ev(title = "Mid", day = "2023-06-01"),
            ev(title = "Mid", day = "2023-12-15"),
            ev(title = "Mid", day = "2023-12-20"),
            ev(title = "Mid", day = "2023-12-21"),
            ev(title = "Mid", day = "2024-01-10"),
        )
        val midOut = ListeningAnalytics.analyzeListening(midEvents, LocalDate.parse("2023-05-01"), LocalDate.parse("2024-01-31"))
        assertEquals(1, midOut.returns.size)
        assertEquals(3, midOut.returns.single().count)
        assertEquals(197, midOut.returns.single().gapDays)

        val freqEvents = listOf(
            ev(title = "Freq", day = "2023-11-01"),
            ev(title = "Freq", day = "2023-11-02"),
            ev(title = "Freq", day = "2023-11-03"),
            ev(title = "Freq", day = "2024-01-02"),
            ev(title = "Freq", day = "2024-01-03"),
            ev(title = "Freq", day = "2024-01-04"),
            ev(title = "Freq", day = "2024-01-05"),
            ev(title = "Freq", day = "2024-01-06"),
            ev(title = "Less", day = "2023-11-01"),
            ev(title = "Less", day = "2024-01-02"),
            ev(title = "Less", day = "2024-01-03"),
            ev(title = "Less", day = "2024-01-04"),
        )
        val freqOut = ListeningAnalytics.analyzeListening(freqEvents, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(listOf("Freq", "Less"), freqOut.returns.map { it.title })
        assertEquals(5, freqOut.returns[0].count)
        assertEquals(60, freqOut.returns[0].gapDays)
        assertEquals(3, freqOut.returns[1].count)
        assertEquals(62, freqOut.returns[1].gapDays)

        // Recent play cancels long gap; sparse plays (>7d window) rejected
        val cancelled = listOf("2023-08-03", "2023-12-31", "2024-01-02", "2024-01-06", "2024-01-07").map { ev(day = it) }
        assertTrue(ListeningAnalytics.analyzeListening(cancelled, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")).returns.isEmpty())
        assertEquals(1, ListeningAnalytics.analyzeListening(cancelled.drop(2), LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-04")).discoveries.single().playCount)

        val sparse = listOf("2023-11-02", "2024-01-01", "2024-01-05", "2024-01-08").map { ev(day = it) }
        assertTrue(ListeningAnalytics.analyzeListening(sparse, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")).returns.isEmpty())
    }

    @Test
    fun discoveriesTrueFirstInHistoryAndSortedByCount() {
        val events = listOf(
            ev(artist = "New1", title = "n1", day = "2024-01-05", entry = EntryContext.AI_DJ),
            ev(artist = "New1", title = "n1b", day = "2024-01-06", entry = EntryContext.PLAYLIST),
            ev(artist = "New2", title = "n2", day = "2024-01-07"),
            ev(artist = "New2", title = "n2", day = "2024-01-08"),
            ev(artist = "New2", title = "n2", day = "2024-01-09"),
            ev(artist = "Old", title = "o", day = "2023-12-01"),
            ev(artist = "Old", title = "o", day = "2024-01-02"),
            ev(artist = "Later", title = "l", day = "2024-02-01"),
        )
        val out = ListeningAnalytics.analyzeListening(events, LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31"))
        assertEquals(listOf("New2", "New1"), out.discoveries.map { it.artist })
        assertEquals(3, out.discoveries[0].playCount)
        assertEquals("2024-01-05", out.discoveries[1].firstDay)
        assertEquals(EntryContext.AI_DJ, out.discoveries[1].entryContext)
    }

    // ── Port of insights.test.cjs ───────────────────────────────────────────────

    @Test
    fun insightsClipsGroupingAndSorting() {
        val events = listOf(
            ev(kind = EventKind.CLIP, title = "C1", artist = "X", mins = 4),
            ev(kind = EventKind.CLIP, title = "C1", artist = "X", mins = 2),
            ev(kind = EventKind.CLIP, title = "C2", artist = "Y", mins = 5),
            ev(kind = EventKind.CLIP, title = "C3", artist = "Z", mins = 1, videoType = ClipVideoType.CANVAS),
            ev(kind = EventKind.CLIP, title = "C4", artist = "W", mins = 1, visible = false),
            ev(kind = EventKind.CLIP, title = "C5", artist = "V", mins = 1, day = "2024-02-01"),
            ev(kind = EventKind.MUSIC, title = "C1", artist = "X", mins = 1, videoType = ClipVideoType.NONE),
        )
        val report = ListeningAnalytics.buildReport(
            events,
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertEquals(2, report.topClips.size)
        assertEquals("C1", report.topClips[0].title)
        assertEquals(2, report.topClips[0].count)
        assertEquals(6L, report.topClips[0].minutes)
        assertEquals("C2", report.topClips[1].title)
        assertEquals(1, report.topClips[1].count)
        assertEquals(5L, report.topClips[1].minutes)
    }

    @Test
    fun insightsGenreTrendIncludesUnknownInDenominatorAndSkipsWithoutPrevious() {
        val current = listOf(
            ev(genre = "pop", mins = 30),
            ev(genre = "rock", mins = 10),
            ev(genre = "unknown", genreSource = GenreSource.NONE, mins = 10),
        )
        val previous = listOf(
            ev(genre = "pop", mins = 10, day = "2023-12-20"),
            ev(genre = "rock", mins = 30, day = "2023-12-21"),
        )
        val report = ListeningAnalytics.buildReport(
            previous + current,
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertFalse(report.genreTrends.any { it.genre == "unknown" || it.genre == "Без жанра" })
        val rock = report.genreTrends.first { it.genre == "rock" }
        val pop = report.genreTrends.first { it.genre == "pop" }
        assertEquals("rock", report.genreTrends[0].genre)
        assertEquals(60.0, pop.nowPercent, 0.01)
        assertEquals(25.0, pop.prevPercent, 0.01)
        assertEquals(20.0, rock.nowPercent, 0.01)
        assertEquals(75.0, rock.prevPercent, 0.01)

        // No previous history -> empty trend & null deltaPercent
        val noPrev = ListeningAnalytics.buildReport(
            listOf(ev(genre = "pop", mins = 10)),
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertTrue(noPrev.genreTrends.isEmpty())
        assertNull(noPrev.deltaPercent)
    }

    @Test
    fun insightsForgottenFavoritesAndAiDjDiscoveries() {
        val forgottenEvents = listOf(
            ev(title = "F", day = "2023-09-01", liked = true),
            ev(title = "F", day = "2023-09-02"),
            ev(title = "F", day = "2023-09-03"),
            ev(title = "F2", day = "2023-09-01"),
            ev(title = "F2", day = "2023-09-02"),
            ev(title = "F2", day = "2023-09-03"),
            ev(title = "Recent", day = "2023-12-20", liked = true),
            ev(title = "Recent", day = "2023-12-21"),
            ev(title = "Recent", day = "2023-12-22"),
            ev(title = "Back", day = "2023-09-01", liked = true),
            ev(title = "Back", day = "2023-09-02"),
            ev(title = "Back", day = "2023-09-03"),
            ev(title = "Back", day = "2024-01-10"),
            ev(title = "LikelyLater", day = "2023-09-01"),
            ev(title = "LikelyLater", day = "2023-09-02"),
            ev(title = "LikelyLater", day = "2024-01-15", liked = true),
        )
        val fReport = ListeningAnalytics.buildReport(
            forgottenEvents,
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertEquals(1, fReport.forgottenFavorites.size)
        assertEquals("F", fReport.forgottenFavorites.single().title)
        assertEquals("2023-09-03", fReport.forgottenFavorites.single().lastPlayedDate)
        assertEquals(3, fReport.forgottenFavorites.single().priorCount)

        val djEvents = listOf(
            ev(title = "N", entry = EntryContext.AI_DJ, day = "2024-01-05", liked = true),
            ev(title = "N", entry = EntryContext.AI_DJ, day = "2024-01-06", liked = true),
            ev(title = "N", entry = EntryContext.PLAYLIST, day = "2024-01-07"),
            ev(title = "L", entry = EntryContext.AI_DJ, day = "2024-01-08", liked = true),
            ev(title = "Same", entry = EntryContext.AI_DJ, day = "2024-01-09"),
            ev(title = "Same", entry = EntryContext.PLAYLIST, day = "2024-01-09"),
            ev(title = "Old", entry = EntryContext.AI_DJ, day = "2023-12-01"),
            ev(title = "Old", entry = EntryContext.AI_DJ, day = "2024-01-10"),
            ev(title = "OutOfPeriod", entry = EntryContext.AI_DJ, day = "2024-02-01", liked = true),
            ev(title = "Prior", entry = EntryContext.SEARCH, day = "2023-12-01"),
            ev(title = "Prior", entry = EntryContext.AI_DJ, day = "2024-01-02"),
            ev(title = "Future", entry = EntryContext.AI_DJ, day = "2024-03-01"),
        )
        val djReport = ListeningAnalytics.buildReport(
            djEvents,
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertEquals(3, djReport.djDiscoveries.newTracks)
        assertEquals(2, djReport.djDiscoveries.liked)
        assertEquals(1, djReport.djDiscoveries.backOnAnotherDay)
    }

    // ── Port of history-demo.test.cjs ───────────────────────────────────────────

    @Test
    fun summarizeBucketsOfflineCompleteUnverifiedGenreAndTieStability() {
        val events = listOf(
            ev(id = "1", day = "2024-05-01", mins = 5, artist = "C", title = "T1", album = "X", catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.OFFLINE, entry = EntryContext.HOME, hour = 1, genre = "", complete = true),
            ev(id = "2", day = "2024-05-01", mins = 5, artist = "A", title = "T2", album = "Y", catalog = ListeningCatalog.YTM, delivery = PlaybackDelivery.ONLINE, entry = EntryContext.SEARCH, hour = 1, genre = "Jazz", complete = false),
            ev(id = "3", day = "2024-05-01", mins = 9, artist = "B", title = "T1", album = "X", catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE, entry = EntryContext.HOME, hour = 1, genre = "", complete = true),
            ev(id = "4", day = "2024-05-01", mins = 1, artist = "B", title = "T2", album = "Y", catalog = ListeningCatalog.YTM, delivery = PlaybackDelivery.OFFLINE, entry = EntryContext.SEARCH, hour = 23, genre = "Jazz", complete = true),
        )
        val report = ListeningAnalytics.buildReport(
            events,
            StatsPeriod.CustomRange(LocalDate.parse("2024-05-01"), LocalDate.parse("2024-05-31")),
            today = LocalDate.parse("2024-05-31"),
        )
        assertEquals(20L, report.totalMinutes)
        assertEquals(4, report.playCount)
        // Offline subset: 5m Spotify offline + 1m YTM offline = 6m, while Spotify total still includes offline (5 + 9 = 14m)
        assertEquals(6L, report.offlineMinutes)
        assertEquals(14L, report.services.first { it.catalog == ListeningCatalog.SPOTIFY }.minutes)
        assertEquals(6L, report.services.first { it.catalog == ListeningCatalog.YTM }.minutes)
        assertEquals(3, report.habits.completed90Count)
        assertEquals(4, report.habits.completed90MeasuredCount)
        // Tie stability: B(10), C(5), A(5)
        assertEquals(listOf("B", "C", "A"), report.topArtists.map { it.name })
        // Genres: "Без жанра" = 14m, "Jazz" = 6m; verified genres exist
        assertTrue(report.hasVerifiedGenres)
        assertEquals(listOf("Без жанра", "Jazz"), report.genres.map { it.name })
        assertEquals(14L, report.genres[0].minutes)
        assertEquals(6L, report.genres[1].minutes)
        // Hour distribution: hour 1 has 19m, hour 23 has 1m
        assertEquals(19L, report.hours[1].minutes)
        assertEquals(1L, report.hours[23].minutes)

        // When no verified genres exist at all -> hasVerifiedGenres = false
        val unverifiedOnly = listOf(
            ev(id = "u1", genre = "Rock", genreSource = GenreSource.LEGACY_UNVERIFIED, mins = 4),
            ev(id = "u2", genre = "", genreSource = GenreSource.NONE, mins = 5),
        )
        val noGenreReport = ListeningAnalytics.buildReport(
            unverifiedOnly,
            StatsPeriod.CustomRange(LocalDate.parse("2024-01-01"), LocalDate.parse("2024-01-31")),
            today = LocalDate.parse("2024-01-31"),
        )
        assertFalse(noGenreReport.hasVerifiedGenres)
    }

    // ── Android-specific: Source classification, 90% intervals, clips, midnight, periods, legacy ──

    @Test
    fun classifyLocalPlaybackSeparatesCatalogAndDelivery() {
        // YTM online (was broken as LOCAL!)
        assertEquals(
            ListeningCatalog.YTM to PlaybackDelivery.ONLINE,
            classifyLocalPlayback(ytmVid = "dQw4w9WgXcQ", spotifyTrackId = "", uriScheme = "ytm-audio", isOfflineFile = false),
        )
        // YTM offline
        assertEquals(
            ListeningCatalog.YTM to PlaybackDelivery.OFFLINE,
            classifyLocalPlayback(ytmVid = "dQw4w9WgXcQ", spotifyTrackId = "", uriScheme = "file", isOfflineFile = true),
        )
        // Spotify offline download (must count in Spotify catalog, offline=true)
        assertEquals(
            ListeningCatalog.SPOTIFY to PlaybackDelivery.OFFLINE,
            classifyLocalPlayback(ytmVid = null, spotifyTrackId = "sp123", uriScheme = "file", isOfflineFile = true),
        )
        // Spotify extension stream
        assertEquals(
            ListeningCatalog.SPOTIFY to PlaybackDelivery.EXTENSION,
            classifyLocalPlayback(ytmVid = null, spotifyTrackId = "sp123", uriScheme = "ext-audio", isOfflineFile = false),
        )
        // Local device file
        assertEquals(
            ListeningCatalog.LOCAL to PlaybackDelivery.LOCAL_FILE,
            classifyLocalPlayback(ytmVid = null, spotifyTrackId = "", uriScheme = "content", isOfflineFile = false),
        )
    }

    @Test
    fun ninetyPercentCompletionMergesIntervalsAndRejectsSeekToEndOrChorusLoop() {
        val duration = 180_000L // 3 min

        // Seeking straight to end: [0..10s] and [170s..180s] -> 20s / 180s = 11% -> false
        assertEquals(
            false,
            PlayedIntervals.isCompleted90(
                listOf(PlayedInterval(0, 10_000), PlayedInterval(170_000, 180_000)),
                duration,
            ),
        )

        // Looping one 30s chorus 6 times -> unique coverage is still 30s / 180s = 16.7% -> false
        val chorusLoops = List(6) { PlayedInterval(60_000, 90_000) }
        assertEquals(30_000L, PlayedIntervals.uniqueCoveredMs(chorusLoops, duration))
        assertEquals(false, PlayedIntervals.isCompleted90(chorusLoops, duration))

        // Playing 90% unique coverage (162s of 180s) -> true
        assertEquals(
            true,
            PlayedIntervals.isCompleted90(
                listOf(PlayedInterval(0, 100_000), PlayedInterval(90_000, 162_000)),
                duration,
            ),
        )

        // Unknown duration -> null (excluded from X/Y denominator)
        assertNull(PlayedIntervals.isCompleted90(listOf(PlayedInterval(0, 50_000)), 0L))
    }

    @Test
    fun clipVisibilityTransitionsAccumulateAtTheirActualTimeAndMatchTrack() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(onRecord = { recorded += it })
        val start = 1_000L
        tracker.onTick(profileId = "u", trackKey = "spotify:track:dare", title = "DARE", artist = "Gorillaz",
            artists = listOf("Gorillaz"), album = "", cover = "", catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE, durationMs = 240_000L, positionMs = 0L,
            isPlaying = true, isBuffering = false, visibleOfficialClip = false,
            elapsedNowMs = start, wallNowMs = start)
        tracker.onClipVisibilityChanged("other", true, start + 60_000L, start + 60_000L)
        tracker.onClipVisibilityChanged("spotify:track:dare", true, start + 120_000L, start + 120_000L)
        tracker.onClipVisibilityChanged("spotify:track:dare", false, start + 180_000L, start + 180_000L)
        tracker.flush(start + 180_000L, start + 180_000L)
        assertEquals(180_000L, recorded.single().playedMs)
        assertEquals(60_000L, recorded.single().visibleOfficialClipMs)
    }

    @Test
    fun clipMinutesFollowPeriodSlicesAndCannotExceedMusic() {
        val event = ev(day = "2024-02-28", hour = 23, mins = 4, kind = EventKind.CLIP).copy(
            slices = listOf(
                com.music.spotui.data.local.TimeSlice("2024-02-28", 23, 120_000L, 120_000L),
                com.music.spotui.data.local.TimeSlice("2024-02-29", 0, 120_000L, 120_000L),
            ),
        )
        fun report(day: LocalDate) = ListeningAnalytics.buildReport(
            listOf(event), StatsPeriod.CustomRange(day, day), today = LocalDate.of(2024, 2, 29))
        assertEquals(120_000L, report(LocalDate.of(2024, 2, 28)).totalClipMs)
        assertEquals(120_000L, report(LocalDate.of(2024, 2, 29)).totalClipMs)
        assertEquals(240_000L, event.copy(visibleOfficialClipMs = 300_000L).effectiveClipMs)
    }
    @Test
    fun audioToClipSwitchKeepsSingleEventIdAndDoesNotDoubleCountOrMultiplyThreshold() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(onRecord = { recorded += it })
        val zone = ZoneId.of("UTC")
        var wall = ZonedDateTime.of(2026, 3, 15, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        var elapsed = 1_000L

        // 20s audio only
        tracker.onTick(
            profileId = "u1", trackKey = "spotify:track:dare", artistId = "a1", title = "DARE",
            artist = "Gorillaz", artists = listOf("Gorillaz"), album = "Demon Days", cover = "",
            catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE,
            durationMs = 240_000L, positionMs = 0L, isPlaying = true, isBuffering = false,
            visibleOfficialClip = false, clipVideoType = ClipVideoType.NONE,
            entryContext = EntryContext.HOME, genre = "Electronic", genreSource = GenreSource.TRACK_METADATA,
            liked = false, isEpisode = false, elapsedNowMs = elapsed, wallNowMs = wall, zoneId = zone,
        )
        elapsed += 20_000L; wall += 20_000L
        // Switch to official visible clip for 15s (total 35s >= 30s threshold!)
        tracker.onTick(
            profileId = "u1", trackKey = "spotify:track:dare", artistId = "a1", title = "DARE",
            artist = "Gorillaz", artists = listOf("Gorillaz"), album = "Demon Days", cover = "",
            catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE,
            durationMs = 240_000L, positionMs = 20_000L, isPlaying = true, isBuffering = false,
            visibleOfficialClip = true, clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.HOME, genre = "Electronic", genreSource = GenreSource.TRACK_METADATA,
            liked = false, isEpisode = false, elapsedNowMs = elapsed, wallNowMs = wall, zoneId = zone,
        )
        elapsed += 15_000L; wall += 15_000L
        // Pause for 10s (must NOT add music or clip time)
        tracker.onTick(
            profileId = "u1", trackKey = "spotify:track:dare", artistId = "a1", title = "DARE",
            artist = "Gorillaz", artists = listOf("Gorillaz"), album = "Demon Days", cover = "",
            catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE,
            durationMs = 240_000L, positionMs = 35_000L, isPlaying = false, isBuffering = false,
            visibleOfficialClip = true, clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.HOME, genre = "Electronic", genreSource = GenreSource.TRACK_METADATA,
            liked = false, isEpisode = false, elapsedNowMs = elapsed, wallNowMs = wall, zoneId = zone,
        )
        elapsed += 10_000L; wall += 10_000L
        tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

        assertEquals(1, recorded.size)
        val e = recorded.single()
        assertEquals(35_000L, e.playedMs) // 20s audio + 15s clip = 35s total (NOT 50s, NOT 45s!)
        assertEquals(15_000L, e.visibleOfficialClipMs)
        assertEquals(ClipVideoType.OFFICIAL, e.clipVideoType)

        // Verify analytics report counts 1 play, 1 clip view, and total music includes clip without doubling
        val report = ListeningAnalytics.buildReport(
            recorded,
            StatsPeriod.Last7Days,
            today = LocalDate.of(2026, 3, 15),
        )
        assertEquals(1, report.playCount)
        assertEquals(35_000L, report.totalPlayedMs)
        assertEquals(15_000L, report.totalClipMs)
        assertEquals(1, report.topClips.size)
        assertEquals(1, report.topClips.single().count)
        assertEquals(0, report.habits.repeatPlays)
    }

    @Test
    fun playerMediaSessionVisibleOfficialClipPlayingExcludesCanvasHiddenPausedAndBuffering() {
        val ready = ClipState.Ready(
            trackId = "t1",
            videoUrl = "https://v",
            map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, 200_000L, 0L)), score = 0.95),
        )
        val base = MediaSessionState(
            trackKey = "t1",
            displayedTrackId = "t1",
            actualTrackId = "t1",
            preferredMode = PreferredMediaMode.CLIP,
            musicVideoEnabled = true,
            clipState = ready,
            clipOn = true,
            playing = true,
            audioBuffering = false,
            appVisible = true,
            surfaces = 1,
            pageSettled = true,
        )
        assertTrue(base.isVisibleOfficialClipPlaying)
        assertTrue(base.copy(fullscreen = true, lyricsVisible = true).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(playing = false).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(audioBuffering = true).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(appVisible = false).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(surfaces = 0).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(lyricsVisible = true).isVisibleOfficialClipPlaying)
        assertFalse(base.copy(preferredMode = PreferredMediaMode.AUDIO, canvasUrl = "https://c", canvasFirstFrameShown = true).isVisibleOfficialClipPlaying)
    }

    @Test
    fun midnightCrossingSplitsMinutesAcrossDatesAndHoursWithSingleStart() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(onRecord = { recorded += it })
        val zone = ZoneId.of("UTC")
        // Starts at 2024-02-28 23:58:00 (leap year eve), plays 4 minutes until 2024-02-29 00:02:00
        var wall = ZonedDateTime.of(2024, 2, 28, 23, 58, 0, 0, zone).toInstant().toEpochMilli()
        var elapsed = 10_000L

        tracker.onTick(
            profileId = "u1", trackKey = "spotify:track:mid", artistId = "a1", title = "Midnight",
            artist = "Band", artists = listOf("Band"), album = "Night", cover = "",
            catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE,
            durationMs = 240_000L, positionMs = 0L, isPlaying = true, isBuffering = false,
            visibleOfficialClip = false, clipVideoType = ClipVideoType.NONE,
            entryContext = EntryContext.LIBRARY, genre = "", genreSource = GenreSource.NONE,
            liked = false, isEpisode = false, elapsedNowMs = elapsed, wallNowMs = wall, zoneId = zone,
        )
        elapsed += 240_000L; wall += 240_000L
        tracker.onTick(
            profileId = "u1", trackKey = "spotify:track:mid", artistId = "a1", title = "Midnight",
            artist = "Band", artists = listOf("Band"), album = "Night", cover = "",
            catalog = ListeningCatalog.SPOTIFY, delivery = PlaybackDelivery.ONLINE,
            durationMs = 240_000L, positionMs = 240_000L, isPlaying = false, isBuffering = false,
            visibleOfficialClip = false, clipVideoType = ClipVideoType.NONE,
            entryContext = EntryContext.LIBRARY, genre = "", genreSource = GenreSource.NONE,
            liked = false, isEpisode = false, elapsedNowMs = elapsed, wallNowMs = wall, zoneId = zone,
        )
        tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

        val e = recorded.single()
        assertEquals("2024-02-28", e.localDate)
        assertEquals(2, e.slices.size)
        assertEquals("2024-02-28", e.slices[0].localDate)
        assertEquals(23, e.slices[0].hour)
        assertEquals(120_000L, e.slices[0].playedMs)
        assertEquals("2024-02-29", e.slices[1].localDate)
        assertEquals(0, e.slices[1].hour)
        assertEquals(120_000L, e.slices[1].playedMs)

        val report = ListeningAnalytics.buildReport(
            recorded,
            StatsPeriod.CustomRange(LocalDate.of(2024, 2, 28), LocalDate.of(2024, 2, 29)),
            today = LocalDate.of(2024, 2, 29),
        )
        assertEquals(1, report.playCount) // 1 start total!
        assertEquals(4L, report.totalMinutes)
        assertEquals(2L, report.dailyMinutes["2024-02-28"])
        assertEquals(2L, report.dailyMinutes["2024-02-29"])
        assertEquals(2L, report.hours[23].minutes)
        assertEquals(2L, report.hours[0].minutes)
    }

    @Test
    fun periodsYtdPastYearAndAvailablePastYearsWithoutZeroFill() {
        val events = listOf(
            ev(id = "y24", day = "2024-02-29", mins = 10, profileId = "p1"),
            ev(id = "y25", day = "2025-03-10", mins = 20, profileId = "p1"),
            ev(id = "y26a", day = "2026-01-15", mins = 30, profileId = "p1"),
            ev(id = "y26b", day = "2026-03-05", mins = 15, profileId = "p1"),
            ev(id = "other", day = "2022-05-01", mins = 50, profileId = "p2"),
        )
        val years = ListeningAnalytics.availablePastYears(events, profileId = "p1", currentYear = 2026)
        assertEquals(listOf(2025, 2024), years.map { it.year })
        assertEquals(listOf(20L, 10L), years.map { it.minutes })

        // Profile with no past years -> empty (no 4th button)
        val noPast = ListeningAnalytics.availablePastYears(
            listOf(ev(id = "only26", day = "2026-03-01", mins = 5, profileId = "p3")),
            profileId = "p3",
            currentYear = 2026,
        )
        assertTrue(noPast.isEmpty())

        // YTD 2026-03-15 -> Jan 1..Mar 15 vs 2025-01-01..2025-03-15
        val ytd = ListeningAnalytics.buildReport(events, StatsPeriod.YearToDate, today = LocalDate.of(2026, 3, 15), profileId = "p1")
        assertEquals(LocalDate.of(2026, 1, 1), ytd.period.from)
        assertEquals(LocalDate.of(2026, 3, 15), ytd.period.to)
        assertEquals(12, ytd.bars.size)
        assertEquals(45L, ytd.totalMinutes)
        assertEquals(20L, ytd.previousPeriodMinutes)
        assertEquals(LocalDate.of(2024, 2, 29), ytd.earliestRecordedDate)

        // PastYear 2024 (leap year)
        val py24 = ListeningAnalytics.buildReport(events, StatsPeriod.PastYear(2024), today = LocalDate.of(2026, 3, 15), profileId = "p1")
        assertEquals(LocalDate.of(2024, 1, 1), py24.period.from)
        assertEquals(LocalDate.of(2024, 12, 31), py24.period.to)
        assertEquals(10L, py24.totalMinutes)
        assertNull(py24.deltaPercent) // 2023 had 0 -> no misleading %
    }

    @Test
    fun legacyMigrationPreservesSumsWithoutReassigningAmbiguousSourcesOrFabricatingMetrics() {
        val dir = tempFolder.newFolder("hist_legacy")
        ListenHistory.initForTest(dir)
        ListenHistory.clear()

        // Record legacy v1 entries (ambiguous LOCAL & DOWNLOAD with local: keys, plus SPOTIFY)
        val t1 = 1_710_000_000_000L
        ListenHistory.record(
            ListenHistory.Listen(t1, "local:42", "Old Song", "Old Artist", "Old Album", "", 180_000L, ListenHistory.Source.LOCAL),
        )
        ListenHistory.record(
            ListenHistory.Listen(t1 + 300_000L, "local:99", "Old DL", "Old Artist", "Old Album", "", 120_000L, ListenHistory.Source.DOWNLOAD),
        )
        ListenHistory.record(
            ListenHistory.Listen(t1 + 600_000L, "spotify:track:sp1", "Sp Song", "Sp Artist", "Sp Album", "", 240_000L, ListenHistory.Source.SPOTIFY),
        )

        val migrated = ListenHistory.allEvents(includeMigratedLegacy = true)
        assertEquals(3, migrated.size)
        val localLegacy = migrated.first { it.title == "Old Song" }
        assertEquals(ListeningCatalog.UNKNOWN_LEGACY, localLegacy.catalog)
        assertNull(localLegacy.completed90)
        assertEquals(0L, localLegacy.visibleOfficialClipMs)
        assertEquals(GenreSource.LEGACY_UNVERIFIED, localLegacy.genreSource)
        assertTrue(localLegacy.legacy)

        val dlLegacy = migrated.first { it.title == "Old DL" }
        assertEquals(ListeningCatalog.UNKNOWN_LEGACY, dlLegacy.catalog)
        assertTrue(dlLegacy.offline)

        val spLegacy = migrated.first { it.title == "Sp Song" }
        assertEquals(ListeningCatalog.SPOTIFY, spLegacy.catalog)

        // Private session blocks recording
        ListenHistory.privateSession = true
        ListenHistory.recordEvent(ev(id = "priv-1", title = "Secret", mins = 4))
        ListenHistory.privateSession = false
        assertFalse(ListenHistory.allEvents().any { it.eventId == "priv-1" })
    }

    @Test
    fun profileSwitchIsolatesEventsAndFlushesBeforeSwitching() {
        val dir = tempFolder.newFolder("hist_profiles")
        ListenHistory.initForTest(dir)
        ListenHistory.clear()

        ListenHistory.claim("profile-A")
        ListenHistory.recordEvent(ev(id = "a1", profileId = "profile-A", title = "Track A", mins = 4))
        assertEquals(listOf("a1"), ListenHistory.allEvents().map { it.eventId })

        ListenHistory.park("profile-A")
        ListenHistory.claim("profile-B")
        assertTrue(ListenHistory.allEvents().isEmpty())
        ListenHistory.recordEvent(ev(id = "b1", profileId = "profile-B", title = "Track B", mins = 5))
        assertEquals(listOf("b1"), ListenHistory.allEvents().map { it.eventId })

        // Switch back to profile-A
        ListenHistory.claim("profile-A")
        assertEquals(listOf("a1"), ListenHistory.allEvents().map { it.eventId })
    }

    @Test
    fun privateSessionMidTrackSkipsAccumulatingListeningAndClipTimeWhilePreservingNonPrivateSegments() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(minPlayedMs = 30_000L, onRecord = { recorded += it })
        var elapsed = 10_000L
        var wall = 1_709_161_200_000L

        // 40s public playback with official clip visible
        tracker.onTick(
            profileId = "p1",
            trackKey = "ytmusic:track:priv_mid",
            title = "Mid Private",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.EXPLORE,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        elapsed += 40_000L
        wall += 40_000L
        tracker.onTick(
            profileId = "p1",
            trackKey = "ytmusic:track:priv_mid",
            title = "Mid Private",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 40_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.EXPLORE,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )

        // Toggle private session ON for 60s
        tracker.privateSession = true
        elapsed += 60_000L
        wall += 60_000L
        tracker.onTick(
            profileId = "p1",
            trackKey = "ytmusic:track:priv_mid",
            title = "Mid Private",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 100_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.EXPLORE,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )

        // Toggle private session OFF for 20s and flush
        tracker.privateSession = false
        elapsed += 20_000L
        wall += 20_000L
        tracker.onTick(
            profileId = "p1",
            trackKey = "ytmusic:track:priv_mid",
            title = "Mid Private",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 120_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            entryContext = EntryContext.EXPLORE,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

        assertEquals(1, recorded.size)
        val ev = recorded.single()
        assertEquals(60_000L, ev.playedMs)
        assertEquals(60_000L, ev.visibleOfficialClipMs)
        assertEquals(60_000L, ev.slices.sumOf { it.playedMs })
        assertEquals(EntryContext.EXPLORE, ev.entryContext)
        assertEquals("Обзор", EntryContext.EXPLORE.label)
    }

    @Test
    fun entryContextResolvePrioritizesExplicitContextUriOverStaleScreenHint() {
        assertEquals(
            EntryContext.PLAYLIST,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "spotify:playlist:abc123",
                screenHint = EntryContext.HOME,
            ),
        )
        assertEquals(
            EntryContext.PLAYLIST,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "ytmusic:album:MPREb_123",
                screenHint = EntryContext.EXPLORE,
            ),
        )
        assertEquals(
            EntryContext.ARTIST,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "spotify:artist:art1",
                screenHint = EntryContext.HOME,
            ),
        )
        assertEquals(
            EntryContext.LIBRARY,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "spotify:user:u1:collection",
                screenHint = EntryContext.EXPLORE,
            ),
        )
        assertEquals(
            EntryContext.SEARCH,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "spotify:search:synthwave",
                screenHint = EntryContext.HOME,
            ),
        )
        // Without explicit contextUri, screenHint still applies cleanly
        assertEquals(
            EntryContext.HOME,
            EntryContext.resolve(
                isAiDj = false,
                contextUri = "",
                screenHint = EntryContext.HOME,
            ),
        )
    }

    @Test
    fun uninterruptedLocalListenAndFinalSpotifySegmentRecordCompleted90() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(minPlayedMs = 30_000L, onRecord = { recorded += it })
        var elapsed = 1_000L
        var wall = 1_709_200_000_000L

        // LocalPlayer/YTM track: start tick at 0ms, no periodic ticks, then track ends -> flush after 175s / 180s (97%)
        tracker.onTick(
            profileId = "p1",
            trackKey = "ytmusic:track:local_full",
            title = "Uninterrupted",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.YTM,
            delivery = PlaybackDelivery.OFFLINE,
            durationMs = 180_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            entryContext = EntryContext.LIBRARY,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        elapsed += 175_000L
        wall += 175_000L
        tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

        assertEquals(1, recorded.size)
        assertEquals("Uninterrupted LocalPlayer listen must record completed90=true", true, recorded[0].completed90)

        // Spotify short track (100s): ticks at 0s, 75s, then plays remaining 20s and switches track -> 95% covered
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:short_sp",
            title = "Short Spotify",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 100_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            entryContext = EntryContext.PLAYLIST,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        elapsed += 75_000L
        wall += 75_000L
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:short_sp",
            title = "Short Spotify",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 100_000L,
            positionMs = 75_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            entryContext = EntryContext.PLAYLIST,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )
        elapsed += 20_000L
        wall += 20_000L
        // Track switches before next 15s tick -> advancePosition=false on old track
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:next_sp",
            title = "Next Song",
            artist = "Artist",
            artists = listOf("Artist"),
            album = "Alb",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 180_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            entryContext = EntryContext.PLAYLIST,
            elapsedNowMs = elapsed,
            wallNowMs = wall,
        )

        assertEquals(2, recorded.size)
        assertEquals("Final segment before track switch must count toward completed90", true, recorded[1].completed90)
    }

    @Test
    fun preExistingYtmEventsUnderDefaultStayVisibleAfterFirstSpotifyLoginWithoutReassigningForeignEvents() {
        val events = listOf(
            ev(
                id = "ytm-before-login",
                profileId = "default",
                trackKey = "ytmusic:track:yt1",
                title = "Pre-login YTM",
                artist = "YTM Artist",
                catalog = ListeningCatalog.YTM,
                mins = 4,
            ),
            ev(
                id = "sp-foreign-default",
                profileId = "default",
                trackKey = "spotify:track:sp_old",
                title = "Unknown Spotify",
                artist = "Foreign Artist",
                catalog = ListeningCatalog.SPOTIFY,
                mins = 9,
            ),
            ev(
                id = "sp-foreign-other",
                profileId = "sp-other",
                trackKey = "spotify:track:sp_other",
                title = "Other Account Spotify",
                artist = "Other Artist",
                catalog = ListeningCatalog.SPOTIFY,
                mins = 7,
            ),
            ev(
                id = "sp-current",
                profileId = "sp-user-1",
                trackKey = "spotify:track:sp_1",
                title = "Current Spotify",
                artist = "Current Artist",
                catalog = ListeningCatalog.SPOTIFY,
                mins = 3,
            ),
        )

        val report = ListeningAnalytics.buildReport(
            events = events,
            period = StatsPeriod.Last7Days,
            today = LocalDate.parse("2024-01-10"),
            profileId = "sp-user-1",
        )

        assertEquals(setOf("Pre-login YTM", "Current Spotify"), report.topTracks.map { it.name }.toSet())
        assertEquals(7L, report.totalMinutes)
    }

    @Test
    fun localDownloadedPodcastEpisodeDoesNotEnterMusicTopsSameAsOnlineEpisode() {
        val storeRoot = tempFolder.newFolder("offline_episode_store")
        java.io.File(storeRoot, "audio").mkdirs()
        java.io.File(storeRoot, "covers").mkdirs()
        com.music.spotui.data.offline.OfflineStore.load(storeRoot)
        try {
            val epId = "episode:ep_local_1"
            java.io.File(com.music.spotui.data.offline.OfflineStore.audioDir, "episode_ep_local_1.mp3").writeText("id3")
            com.music.spotui.data.offline.OfflineStore.add(
                com.music.spotui.data.offline.OfflineTrack(
                    trackId = epId,
                    title = "Downloaded Podcast Episode",
                    artist = "Podcast Host",
                    album = "Podcast Show",
                    albumId = "",
                    durationMs = 1_800_000L,
                    coverUrl = "",
                    file = "episode_ep_local_1.mp3",
                    cover = "",
                    source = "podcast",
                    verified = false,
                    bytes = 128_000L,
                    addedAt = 1_000L,
                    kind = com.music.spotui.data.offline.OfflineTrack.KIND_PODCAST,
                ),
            )
            val localId = com.music.spotui.data.offline.OfflineStore.localIdOf(epId)

            val recorded = mutableListOf<ListeningEvent>()
            val tracker = ListeningSessionTracker(minPlayedMs = 30_000L, onRecord = { recorded += it })
            var elapsed = 1_000L
            var wall = 1_709_161_200_000L

            // Online episode (45s) -> excluded from music events
            tracker.onTick(
                profileId = "p1",
                trackKey = "spotify:episode:ep_online_1",
                title = "Online Podcast Episode",
                artist = "Podcast Host",
                artists = listOf("Podcast Host"),
                album = "Podcast Show",
                cover = "",
                catalog = ListeningCatalog.SPOTIFY,
                delivery = PlaybackDelivery.ONLINE,
                durationMs = 1_800_000L,
                positionMs = 0L,
                isPlaying = true,
                isBuffering = false,
                visibleOfficialClip = false,
                isEpisode = true,
                elapsedNowMs = elapsed,
                wallNowMs = wall,
            )
            elapsed += 45_000L
            wall += 45_000L
            tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

            // Offline downloaded episode played via LocalPlayer ("local:<localId>", song.isEpisode=false)
            tracker.onTick(
                profileId = "p1",
                trackKey = "local:$localId",
                title = "Downloaded Podcast Episode",
                artist = "Podcast Host",
                artists = listOf("Podcast Host"),
                album = "Podcast Show",
                cover = "",
                catalog = ListeningCatalog.LOCAL,
                delivery = PlaybackDelivery.LOCAL_FILE,
                durationMs = 1_800_000L,
                positionMs = 0L,
                isPlaying = true,
                isBuffering = false,
                visibleOfficialClip = false,
                isEpisode = false,
                elapsedNowMs = elapsed,
                wallNowMs = wall,
            )
            elapsed += 45_000L
            wall += 45_000L
            tracker.flush(elapsedNowMs = elapsed, wallNowMs = wall)

            assertTrue("Neither online nor downloaded offline podcast episodes may enter music tops", recorded.isEmpty())
        } finally {
            val empty = tempFolder.newFolder("offline_episode_empty")
            com.music.spotui.data.offline.OfflineStore.load(empty)
        }
    }

    @Test
    fun normalizeVerifiedGenreRejectsPlaceholdersAndAnalyticsMergesCaseInsensitively() {
        assertNull(com.music.spotui.data.local.normalizeVerifiedGenre(""))
        assertNull(com.music.spotui.data.local.normalizeVerifiedGenre("unknown"))
        assertNull(com.music.spotui.data.local.normalizeVerifiedGenre("Без жанра"))
        assertNull(com.music.spotui.data.local.normalizeVerifiedGenre("none"))
        assertEquals("Symphonic Metal", com.music.spotui.data.local.normalizeVerifiedGenre(" Symphonic Metal "))

        assertTrue(GenreSource.TRACK_METADATA.priority > GenreSource.ALBUM_METADATA.priority)
        assertTrue(GenreSource.ALBUM_METADATA.priority > GenreSource.CATALOG_VERIFIED.priority)

        val report = ListeningAnalytics.buildReport(
            events = listOf(
                ev(id = "g1", trackKey = "t1", genre = "Pop", mins = 3L),
                ev(id = "g2", trackKey = "t2", genre = "pop", mins = 2L),
                ev(id = "g3", trackKey = "t3", genre = "Rock", mins = 4L),
            ),
            period = StatsPeriod.Last7Days,
            today = LocalDate.parse("2024-01-10"),
            profileId = "p1",
        )
        assertEquals(2, report.genres.size)
        val popBucket = report.genres.single { it.name.equals("pop", ignoreCase = true) }
        assertEquals(5L, popBucket.minutes)
        assertEquals(2, popBucket.tracks.size)
    }
}
