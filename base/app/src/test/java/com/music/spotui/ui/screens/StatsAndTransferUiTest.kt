package com.music.spotui.ui.screens

import com.music.spotui.ai.DjGatewayPrefs
import android.app.Application
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.music.spotui.data.local.ClipVideoType
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.local.EventKind
import com.music.spotui.data.local.GenreSource
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.data.preferences.BackupResult
import com.music.spotui.data.preferences.BackupStorageAdapter
import com.music.spotui.data.preferences.FlacFallbackMode
import com.music.spotui.data.preferences.HiddenSong
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.SettingsBackupSnapshot
import com.music.spotui.data.preferences.getFlacFallbackMode
import com.music.spotui.data.preferences.isWifiFlacUpgradeEnabled
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.theme.Typography
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class StatsAndTransferUiTest {

    @get:Rule
    val rule = createComposeRule()

    private val today = LocalDate.of(2026, 12, 13)

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, app)
        ListenHistory.privateSession = false
    }

    private fun event(
        id: String,
        day: String,
        title: String,
        artist: String,
        album: String = "Album",
        minutes: Long = 4L,
        hour: Int = 21,
        catalog: ListeningCatalog = ListeningCatalog.SPOTIFY,
        offline: Boolean = false,
        genre: String = "",
        genreSource: GenreSource = if (genre.isNotBlank()) GenreSource.TRACK_METADATA else GenreSource.NONE,
        clipMs: Long = 0L,
        entryContext: EntryContext = EntryContext.HOME,
        completed90: Boolean? = true,
        liked: Boolean = false,
        trackKey: String = "spotify:track:$title-$artist",
    ): ListeningEvent {
        val startMs = LocalDate.parse(day).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val playedMs = minutes * 60_000L
        return ListeningEvent(
            eventId = id,
            profileId = "user-1",
            kind = EventKind.MUSIC,
            trackKey = trackKey,
            title = title,
            artist = artist,
            album = album,
            catalog = catalog,
            delivery = if (offline) PlaybackDelivery.OFFLINE else PlaybackDelivery.ONLINE,
            offline = offline,
            startedAtMs = startMs,
            endedAtMs = startMs + playedMs,
            localDate = day,
            startHour = hour,
            zoneId = "UTC",
            durationMs = playedMs,
            playedMs = playedMs,
            completed90 = completed90,
            visibleOfficialClipMs = clipMs,
            clipVisible = clipMs > 0L,
            clipVideoType = if (clipMs > 0L) ClipVideoType.OFFICIAL else ClipVideoType.NONE,
            entryContext = entryContext,
            genre = genre,
            genreSource = genreSource,
            liked = liked,
        )
    }

    private fun richEvents(includePastYears: Boolean = true): List<ListeningEvent> = buildList {
        // Current 7d (2026-12-07..2026-12-13)
        add(event("c1", "2026-12-13", "Midnight City", "M83", "Hurry Up", minutes = 30, hour = 21, genre = "Синт-поп", entryContext = EntryContext.HOME))
        add(event("c2", "2026-12-12", "DARE", "Gorillaz", "Demon Days", minutes = 20, hour = 22, catalog = ListeningCatalog.YTM, genre = "Электроника", clipMs = 15 * 60_000L, entryContext = EntryContext.SEARCH))
        add(event("c3", "2026-12-11", "Fiery", "Taku Iwasaki", "GACHITRACKS", minutes = 10, hour = 19, genre = "Саундтреки", entryContext = EntryContext.AI_DJ, liked = true))
        add(event("c4", "2026-12-12", "Fiery", "Taku Iwasaki", "GACHITRACKS", minutes = 10, hour = 20, genre = "Саундтреки", entryContext = EntryContext.AI_DJ, liked = true))
        add(event("c5", "2026-12-10", "Myth", "Beach House", "Bloom", minutes = 8, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(event("c6", "2026-12-11", "Myth", "Beach House", "Bloom", minutes = 8, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(event("c7", "2026-12-12", "Myth", "Beach House", "Bloom", minutes = 8, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(event("c8", "2026-12-13", "Untitled", "Tycho", "Dive", minutes = 6, hour = 21, genre = "", genreSource = GenreSource.NONE))

        // Prior 7d (2026-11-30..2026-12-06) for delta % and genre shift
        add(event("p1", "2026-12-02", "Midnight City", "M83", "Hurry Up", minutes = 50, hour = 20, genre = "Электроника"))
        add(event("p2", "2026-12-03", "DARE", "Gorillaz", "Demon Days", minutes = 20, hour = 20, genre = "Синт-поп"))

        // Old history for returns (>=30d gap) and forgotten favorites (liked, >=3 prior plays, >=60d ago)
        add(event("o1", "2026-08-01", "Myth", "Beach House", "Bloom", minutes = 5, hour = 18, genre = "Дрим-поп"))
        add(event("f1", "2026-08-10", "Veridis Quo", "Daft Punk", "Discovery", minutes = 6, liked = true, genre = "Электроника"))
        add(event("f2", "2026-08-11", "Veridis Quo", "Daft Punk", "Discovery", minutes = 6, liked = true, genre = "Электроника"))
        add(event("f3", "2026-08-12", "Veridis Quo", "Daft Punk", "Discovery", minutes = 6, liked = true, genre = "Электроника"))

        if (includePastYears) {
            add(event("y25", "2025-06-15", "Instant Crush", "Daft Punk", "RAM", minutes = 120, genre = "Электроника"))
            add(event("y24", "2024-05-10", "Space Song", "Beach House", "Depression Cherry", minutes = 90, genre = "Дрим-поп"))
        }
    }

    // -------------------------------------------------------------------------
    // 1. Period selector: strictly 3 chips when no past years, 4 + dropdown when present
    // -------------------------------------------------------------------------

    @Test
    fun periodSelectorShowsStrictlyThreeButtonsWhenNoPastYearsExist() {
        val report = ListeningAnalytics.buildReport(
            events = richEvents(includePastYears = false),
            period = StatsPeriod.Last7Days,
            today = today,
            profileId = "user-1",
        )
        assertTrue(report.availablePastYears.isEmpty())

        rule.setContent {
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = StatsPeriod.Last7Days,
                    today = today,
                    onSelectPeriod = {},
                    onBack = {},
                )
            }
        }

        rule.onNodeWithText("7 дней").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("28 дней").assertIsDisplayed()
        rule.onNodeWithText("За этот год").assertIsDisplayed()
        rule.onNodeWithText("Прошлые годы").assertDoesNotExist()
    }

    @Test
    fun archiveDropdownListsPastYearsNewestFirstAndUpdatesSelectedPeriodLabel() {
        val allEvents = richEvents(includePastYears = true)
        var period by mutableStateOf<StatsPeriod>(StatsPeriod.Last7Days)

        rule.setContent {
            val report = ListeningAnalytics.buildReport(allEvents, period, today, "user-1")
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = period,
                    today = today,
                    onSelectPeriod = { period = it },
                    onBack = {},
                )
            }
        }

        rule.onNodeWithText("Прошлые годы").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("2025").assertIsDisplayed()
        rule.onNodeWithText("2024").assertIsDisplayed()
        rule.onNodeWithText("2 ч").assertIsDisplayed()

        rule.onNodeWithText("2025").performClick()
        rule.waitForIdle()
        assertEquals(StatsPeriod.PastYear(2025), period)
        rule.onNodeWithText("2025 ⌄").assertIsDisplayed()
        rule.onNodeWithText("Музыка · Январь — декабрь 2025").assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 2. Single-feed Stats content: Hero, Genres drill-down, Most Played, Clips, Insights
    // -------------------------------------------------------------------------

    @Test
    fun singleFeedRendersHeroGenresDrillDownClipsAndDynamicInsightsWithoutDoubleCounting() {
        val report = ListeningAnalytics.buildReport(
            events = richEvents(includePastYears = true),
            period = StatsPeriod.Last7Days,
            today = today,
            profileId = "user-1",
        )

        rule.setContent {
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = StatsPeriod.Last7Days,
                    today = today,
                    onSelectPeriod = {},
                    onBack = {},
                )
            }
        }

        // Total music is 100 min = 1 ч 40 мин (15 min DARE clip is INSIDE those 100 min, NOT 115 min!)
        rule.onNodeWithText("1 ч 40 мин").assertIsDisplayed()
        rule.onNodeWithText("Музыка · 7 — 13 декабря").assertIsDisplayed()
        // No format tabs (no separate Видео tab)
        rule.onNodeWithText("Видео").assertDoesNotExist()
        // No Wrapped story cards
        rule.onNodeWithText("Итоги года").assertDoesNotExist()

        // Genres section + inline drill-down
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Жанры"))
        rule.onNodeWithText("Жанры").assertIsDisplayed()
        rule.onNodeWithText("Без жанра").assertDoesNotExist()
        rule.onNodeWithText("Жанры указаны для 94% прослушанного времени").assertIsDisplayed()
        rule.onNodeWithText("Синт-поп").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("stats_genre_tracks_Синт-поп").assertIsDisplayed()

        // Collapse the opened genre so its track list does not duplicate top-list texts.
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Синт-поп"))
        rule.onNodeWithText("Синт-поп").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("stats_genre_tracks_Синт-поп").assertDoesNotExist()

        // Separate always-visible top blocks + Clips right after
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Топ исполнителей"))
        rule.onNodeWithText("Топ исполнителей").assertIsDisplayed()
        rule.onNodeWithText("Альбомы").assertDoesNotExist()
        // Scroll to the artist row itself (heading alone leaves the row below the viewport).
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("M83"))
        rule.onAllNodesWithText("M83")[0].assertIsDisplayed()
        rule.onAllNodesWithText("Прослушиваний · 1")[0].assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Топ треков"))
        rule.onNodeWithText("Топ треков").assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Midnight City"))
        rule.onNodeWithText("Midnight City").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Чаще всего смотрели"))
        rule.onNodeWithText("Клипы · 15 мин из общего времени музыки.").assertIsDisplayed()

        // Dynamic insights
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Как менялся вкус"))
        rule.onNodeWithText("Как менялся вкус").assertIsDisplayed()
        rule.onNodeWithText("Новые для вас артисты").assertDoesNotExist()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Находки ИИ DJ"))
        rule.onNodeWithText("Впервые услышали через DJ").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Снова часто слушаете"))
        rule.onNodeWithText("Снова часто слушаете").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Забытые любимые"))
        rule.onNodeWithText("Veridis Quo").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Когда слушаете"))
        rule.onNodeWithText("Когда слушаете").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Повторные прослушивания"))
        rule.onNodeWithText("Считаем со второго запуска каждой песни за выбранный период.").assertIsDisplayed()
        rule.onNodeWithText("Прослушали хотя бы 90% трека").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Из них офлайн"))
        rule.onNodeWithText("Из них офлайн").assertIsDisplayed()
    }

    @Test
    fun showsEmptyGenreStateWhenZeroVerifiedGenresAndHidesEmptyInsightsAndOmittedDelta() {
        val unverifiedOnly = listOf(
            event("u1", "2026-12-13", "Track A", "Artist A", minutes = 10, genre = "", genreSource = GenreSource.NONE, completed90 = null),
        )
        val report = ListeningAnalytics.buildReport(unverifiedOnly, StatsPeriod.Last7Days, today, "user-1")

        rule.setContent {
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = StatsPeriod.Last7Days,
                    today = today,
                    onSelectPeriod = {},
                    onBack = {},
                )
            }
        }

        rule.onAllNodesWithText("10 мин")[0].assertIsDisplayed()
        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Жанры"))
        rule.onNodeWithText("Жанры").assertIsDisplayed()
        rule.onNodeWithText("У прослушанных треков пока нет данных о жанре").assertIsDisplayed()
        rule.onNodeWithText("Без жанра").assertDoesNotExist()
        rule.onNodeWithText("Чаще всего смотрели").assertDoesNotExist()
        rule.onNodeWithText("Как менялся вкус").assertDoesNotExist()
        rule.onNodeWithText("Находки ИИ DJ").assertDoesNotExist()
        rule.onNodeWithText("Снова часто слушаете").assertDoesNotExist()
        rule.onNodeWithText("Забытые любимые").assertDoesNotExist()
        rule.onNodeWithText("Прослушали хотя бы 90% трека").assertDoesNotExist()
        rule.onNodeWithText("к прошлой неделе", substring = true).assertDoesNotExist()
    }

    @Test
    fun emptyPeriodShowsClearEmptyState() {
        val report = ListeningAnalytics.buildReport(emptyList(), StatsPeriod.Last7Days, today, "user-1")
        rule.setContent {
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = StatsPeriod.Last7Days,
                    today = today,
                    onSelectPeriod = {},
                    onBack = {},
                )
            }
        }

        rule.onNodeWithText("За этот период данных нет.").assertIsDisplayed()
        rule.onNodeWithText("Жанры").assertDoesNotExist()
    }

    // -------------------------------------------------------------------------
    // 3. ProfileScreen Stats entry & empty history explanation
    // -------------------------------------------------------------------------

    @Test
    fun profileStatsEntryShowsEmptyHintAndOpensStats() {
        var openedStats = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                ProfileStatsEntry(
                    hasHistory = false,
                    onOpenStats = { openedStats++ },
                )
            }
        }

        rule.onNodeWithText("Статистика").assertIsDisplayed().performClick()
        assertEquals(1, openedStats)
        rule.onNodeWithText("История пока пуста", substring = true).assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 4. Settings: Home Stats toggle, Private Session, FLAC Fallback, Wi-Fi Upgrade
    // -------------------------------------------------------------------------

    @Test
    fun homeStatsToggleDefaultsTrueAndPersistsToOrpheusHubStatsPrefs() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("orpheus_hub_stats", android.content.Context.MODE_PRIVATE).edit().clear().commit()

        assertTrue("show_home_stats must default to true", HubStatsPrefs.isHomeStatsVisible(ctx))

        var visible by mutableStateOf(HubStatsPrefs.isHomeStatsVisible(ctx))
        var privateOn by mutableStateOf(ListenHistory.privateSession)

        rule.setContent {
            MaterialTheme(typography = Typography) {
                DataAndPrivacyControls(
                    showHomeStats = visible,
                    onShowHomeStatsChange = {
                        visible = it
                        HubStatsPrefs.setHomeStatsVisible(ctx, it)
                    },
                    privateSession = privateOn,
                    onPrivateSessionChange = {
                        privateOn = it
                        ListenHistory.privateSession = it
                    },
                    onOpenTransfer = {},
                )
            }
        }

        rule.onNodeWithText("Показывать «Моя неделя» на Главной").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertFalse(HubStatsPrefs.isHomeStatsVisible(ctx))
        assertFalse(
            ctx.getSharedPreferences("orpheus_hub_stats", android.content.Context.MODE_PRIVATE)
                .getBoolean("show_home_stats", true),
        )

        rule.onNodeWithText("Приватная сессия").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(ListenHistory.privateSession)
    }

    @Test
    fun flacFallbackAndWifiUpgradeSettingsPersistToQualityPref() {
        val ctx = RuntimeEnvironment.getApplication()
        var mode by mutableStateOf(getFlacFallbackMode(ctx))
        var wifiUpgrade by mutableStateOf(isWifiFlacUpgradeEnabled(ctx))

        assertEquals(FlacFallbackMode.COMPRESS_FALLBACK, mode)
        assertFalse(wifiUpgrade)

        rule.setContent {
            MaterialTheme(typography = Typography) {
                FlacFallbackSettingsSection(
                    fallbackMode = mode,
                    onSelectFallbackMode = {
                        mode = it
                        com.music.spotui.data.preferences.setFlacFallbackMode(ctx, it)
                    },
                    wifiFlacUpgrade = wifiUpgrade,
                    onWifiFlacUpgradeChange = {
                        wifiUpgrade = it
                        com.music.spotui.data.preferences.setWifiFlacUpgradeEnabled(ctx, it)
                    },
                )
            }
        }

        rule.onNodeWithText("Если нет FLAC").assertIsDisplayed()
        rule.onNodeWithText("Скачать в AAC").assertIsDisplayed()
        rule.onNodeWithText("Если трек не найден во FLAC, скачать его в AAC (низкое качество).").assertIsDisplayed()
        rule.onAllNodesWithText("Сохранить сжатую копию").assertCountEquals(0)
        rule.onNodeWithText("Пропустить").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals(FlacFallbackMode.SKIP_STRICT, getFlacFallbackMode(ctx))

        rule.onNodeWithText("Улучшать AAC до FLAC").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertTrue(isWifiFlacUpgradeEnabled(ctx))
    }

    @Test
    fun wifiFlacUpgradeDisabledWhenNonFlacQualitySelected() {
        val ctx = RuntimeEnvironment.getApplication()
        com.music.spotui.data.preferences.setWifiFlacUpgradeEnabled(ctx, false)
        var changedToTrue = false

        rule.setContent {
            MaterialTheme(typography = Typography) {
                FlacFallbackSettingsSection(
                    fallbackMode = FlacFallbackMode.COMPRESS_FALLBACK,
                    onSelectFallbackMode = {},
                    wifiFlacUpgrade = false,
                    wifiUpgradeAllowed = false,
                    onWifiFlacUpgradeChange = {
                        if (it) changedToTrue = true
                        com.music.spotui.data.preferences.setWifiFlacUpgradeEnabled(ctx, it)
                    },
                )
            }
        }

        rule.onNodeWithText(
            "Недоступно для среднего и низкого качества. Выберите «Высокое качество» (FLAC), чтобы включить улучшение.",
        ).assertIsDisplayed()
        rule.onNodeWithText("Улучшать AAC до FLAC").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertFalse(changedToTrue)
        assertFalse(isWifiFlacUpgradeEnabled(ctx))
    }

    // -------------------------------------------------------------------------
    // 5. Data Transfer flow: Export notices + Password Import + Preview + Restore/Cancel
    // -------------------------------------------------------------------------

    private class FakeBackupStorage(
        private var profile: String = "user-1",
        private var events: List<ListeningEvent> = emptyList(),
    ) : BackupStorageAdapter {
        var settings = SettingsBackupSnapshot(
            version = "0.4.0-alpha",
            doubleLike = true,
            canvasAndClips = true,
            downloadQuality = "FLAC",
            downloadSource = "AUTO",
            lyricTranslateLang = "system",
            lyricsLargeFont = false,
            lyricsWordSync = true,
            lyricsExtraSources = true,
            scrubberStyle = "WAVE_96",
            collageStyle = "MOSAIC_5",
            appLanguage = "ru",
            aiProvider = "gemini",
            aiBaseUrl = "https://generativelanguage.googleapis.com",
            aiModelId = "gemini-2.5-flash",
        )
        var shelves = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "s1", "Indie"))
        var themes = listOf("podcast")
        var songs = emptyList<HiddenSong>()
        var djJson: String? = """{"weights":{"electronic":0.9}}"""

        override fun currentProfileId(): String = profile
        override fun readSettings(): SettingsBackupSnapshot = settings
        override fun writeSettings(snapshot: SettingsBackupSnapshot) { settings = snapshot }
        override fun readPinnedShelves(): List<PinnedShelfRef> = shelves
        override fun writePinnedShelves(shelves: List<PinnedShelfRef>) { this.shelves = shelves }
        override fun readHiddenThemes(): List<String> = themes
        override fun writeHiddenThemes(themes: List<String>) { this.themes = themes }
        override fun readHiddenSongs(): List<HiddenSong> = songs
        override fun writeHiddenSongs(songs: List<HiddenSong>) { this.songs = songs }
        override fun readListeningEvents(): List<ListeningEvent> = events
        override fun writeListeningEvents(events: List<ListeningEvent>) { this.events = events }
        override fun readDjSignalsJson(): String? = djJson
        override fun writeDjSignalsJson(raw: String?) { djJson = raw }
    }

    @Test
    fun transferExportShowsExclusionNoticeAndEncryptedImportPromptsPasswordThenShowsPreview() {
        val sourceStorage = FakeBackupStorage(events = richEvents(includePastYears = true))
        val targetStorage = FakeBackupStorage(events = listOf(richEvents().first()))
        val encryptedRaw = SettingsBackup.exportToString(sourceStorage, password = "secret-pass".toCharArray(), nowMs = 1_765_600_000_000L)

        var state by mutableStateOf<DataTransferStep>(DataTransferStep.Home)
        var saveCalledWithPassword: String? = null
        var restoredNewEvents: Int? = null

        fun inspectWithPassword(raw: String, filename: String, pwd: String?) {
            val existingIds = targetStorage.readListeningEvents().map { it.eventId }.toSet()
            when (val res = SettingsBackup.inspectBackup(raw, pwd?.toCharArray(), existingIds, targetStorage.currentProfileId())) {
                is BackupResult.PasswordRequired -> state = DataTransferStep.PasswordPrompt(filename, raw, wrongPassword = false)
                is BackupResult.WrongPassword -> state = DataTransferStep.PasswordPrompt(filename, raw, wrongPassword = true)
                is BackupResult.CorruptArchive -> state = DataTransferStep.Feedback(isError = true, message = "Файл повреждён: ${res.reason}")
                is BackupResult.Error -> state = DataTransferStep.Feedback(isError = true, message = res.message)
                is BackupResult.Success -> state = DataTransferStep.Preview(filename, res.value)
            }
        }

        rule.setContent {
            MaterialTheme(typography = Typography) {
                DataTransferContent(
                    step = state,
                    exportYearsSummary = "2024–2026 · 16 событий",
                    onOpenExport = { state = DataTransferStep.Export },
                    onStartImportPicker = { inspectWithPassword(encryptedRaw, "Orpheus-2026-12-13.orpheus", null) },
                    onConfirmExport = { pwd ->
                        saveCalledWithPassword = pwd
                        state = DataTransferStep.Feedback(isError = false, message = "Копия сохранена.")
                    },
                    onSubmitPassword = { prompt, pwd -> inspectWithPassword(prompt.rawPayload, prompt.fileName, pwd) },
                    onConfirmRestore = { preview ->
                        when (val res = SettingsBackup.restoreFromPreview(preview, targetStorage)) {
                            is BackupResult.Success -> {
                                restoredNewEvents = res.value
                                state = DataTransferStep.Feedback(isError = false, message = "Восстановлено. Добавлено событий: ${res.value}.")
                            }
                            is BackupResult.Error -> state = DataTransferStep.Feedback(isError = true, message = res.message)
                            else -> Unit
                        }
                    },
                    onCancelToHome = { state = DataTransferStep.Home },
                )
            }
        }

        // Home step shows transfer.png copy & exclusion notice
        rule.onNodeWithText("Перенос данных").assertIsDisplayed()
        rule.onNodeWithText("Экспорт данных").assertIsDisplayed().performClick()
        rule.waitForIdle()

        // Export step shows pre-save exclusion notice and optional password field
        rule.onNodeWithText("пароли", substring = true, ignoreCase = true).assertIsDisplayed()
        rule.onNodeWithTag("transfer_export_password").performTextInput("my-pass")
        rule.onNodeWithText("Сохранить копию").assertIsDisplayed().performClick()
        rule.waitForIdle()
        assertEquals("my-pass", saveCalledWithPassword)

        // Go back to Home and test encrypted Import -> PasswordRequired -> WrongPassword -> Success -> Preview -> Restore
        rule.onNodeWithText("Назад").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Импорт из файла").assertIsDisplayed().performClick()
        rule.waitForIdle()

        // Wrong password shows error
        rule.onNodeWithTag("transfer_import_password").performTextInput("wrong")
        rule.onNodeWithText("Расшифровать").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Неверный пароль", substring = true).assertIsDisplayed()

        // Correct password opens ImportPreview BEFORE applying
        val beforeCount = targetStorage.readListeningEvents().size
        rule.onNodeWithTag("transfer_import_password").performClick()
        // Re-trigger inspect directly with right password through a fresh prompt or clear+input
        inspectWithPassword(encryptedRaw, "Orpheus-2026-12-13.orpheus", "secret-pass")
        rule.waitForIdle()

        assertEquals("Preview must NOT mutate storage before confirming", beforeCount, targetStorage.readListeningEvents().size)
        rule.onNodeWithText("Orpheus-2026-12-13.orpheus").assertIsDisplayed()
        rule.onNodeWithText("Восстановить").assertIsDisplayed()
        rule.onNodeWithText("Отмена").assertIsDisplayed()
        rule.onNodeWithText("Повторов", substring = true).assertIsDisplayed()

        // Confirm restore applies atomically & deduplicates existing event
        rule.onNodeWithText("Восстановить").performClick()
        rule.waitForIdle()
        assertEquals(sourceStorage.readListeningEvents().size - 1, restoredNewEvents)
        assertEquals(sourceStorage.readListeningEvents().size, targetStorage.readListeningEvents().size)
    }

    @Test
    fun legacyV1BackupPreviewShowsPartialWarningAndCancelLeavesStateUntouched() {
        val legacyJson = SettingsBackup.toJson(
            SettingsBackupSnapshot(
                version = "0.3.6-alpha",
                schemaVersion = 1,
                doubleLike = false,
                canvasAndClips = false,
                downloadQuality = "LOSSY",
                downloadSource = "AUTO",
                lyricTranslateLang = "system",
                lyricsLargeFont = false,
                lyricsWordSync = true,
                lyricsExtraSources = true,
                scrubberStyle = "WAVE_96",
                collageStyle = "MOSAIC_5",
                appLanguage = "ru",
                aiProvider = "",
                aiBaseUrl = "",
                aiModelId = "",
            ),
        )
        val previewRes = SettingsBackup.inspectBackup(legacyJson, null, emptySet(), "user-1")
        assertTrue(previewRes is BackupResult.Success)
        val preview = (previewRes as BackupResult.Success).value
        assertTrue(preview.isLegacySettingsOnly)

        var cancelled = false
        var restored = false
        rule.setContent {
            MaterialTheme(typography = Typography) {
                DataTransferContent(
                    step = DataTransferStep.Preview("old-backup.json", preview),
                    exportYearsSummary = "",
                    onOpenExport = {},
                    onStartImportPicker = {},
                    onConfirmExport = {},
                    onSubmitPassword = { _, _ -> },
                    onConfirmRestore = { restored = true },
                    onCancelToHome = { cancelled = true },
                )
            }
        }

        rule.onNodeWithText("Старый формат копии", substring = true).assertIsDisplayed()
        rule.onNodeWithText("Отмена").performClick()
        assertTrue(cancelled)
        assertFalse(restored)
    }

    @Test
    fun djGatewayPrefsDefaultDisabledAndRejectNonHttpsUrls() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences(DjGatewayPrefs.PREFS_NAME, android.content.Context.MODE_PRIVATE).edit().clear().commit()

        val preset = app.myspoti.engine.BuildConfig.DJ_GATEWAY_URL.trim().trimEnd('/')
        assertFalse("Gateway must be disabled by default", DjGatewayPrefs.isEnabled(ctx))
        assertEquals(preset, DjGatewayPrefs.baseUrl(ctx))
        org.junit.Assert.assertNull("HTTP must be rejected", com.music.spotui.ai.ListenBrainzGatewayClient.validateHttpsBaseUrl("http://example.org"))
        org.junit.Assert.assertNull("URL with credentials must be rejected", com.music.spotui.ai.ListenBrainzGatewayClient.validateHttpsBaseUrl("https://user:pass@example.org"))
        if (DjGatewayPrefs.allowCustom) {
            assertFalse("HTTP must be rejected", DjGatewayPrefs.save(ctx, true, "http://example.org"))
            assertFalse("URL with credentials must be rejected", DjGatewayPrefs.save(ctx, true, "https://user:pass@example.org"))
            assertTrue("Public HTTPS URL is accepted", DjGatewayPrefs.save(ctx, true, "https://dj.example.org"))
            assertEquals("https://dj.example.org", DjGatewayPrefs.baseUrl(ctx))
        } else {
            assertTrue("Preset build keeps compiled gateway URL", DjGatewayPrefs.save(ctx, true, "https://dj.example.org"))
            assertEquals(preset.ifBlank { "" }, DjGatewayPrefs.baseUrl(ctx))
        }
        assertTrue(DjGatewayPrefs.isEnabled(ctx))
        assertEquals(preset.isNotEmpty() || DjGatewayPrefs.allowCustom, DjGatewayPrefs.client.isEnabled)
        assertTrue(DjGatewayPrefs.save(ctx, false, ""))
        assertFalse(DjGatewayPrefs.client.isEnabled)
        assertEquals("", DjGatewayPrefs.resolveUrl("", "https://custom.example.org", allowCustom = false))
        assertEquals("https://dj.example.org", DjGatewayPrefs.resolveUrl(
            "https://dj.example.org/", "https://custom.example.org", allowCustom = true,
        ))
    }

    @Test
    fun narrowWidth300dpRendersAllFourPeriodButtonsCleanly() {
        val report = ListeningAnalytics.buildReport(
            events = richEvents(includePastYears = true),
            period = StatsPeriod.Last28Days,
            today = today,
            profileId = "user-1",
        )

        rule.setContent {
            MaterialTheme(typography = Typography) {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier
                        .width(300.dp),
                ) {
                    StatsFeedContent(
                        report = report,
                        selectedPeriod = StatsPeriod.Last28Days,
                        today = today,
                        onSelectPeriod = {},
                        onBack = {},
                    )
                }
            }
        }

        rule.onNodeWithText("7 дней").assertIsDisplayed()
        rule.onNodeWithText("28 дней").assertIsDisplayed().assertIsSelected()
        rule.onNodeWithText("За этот год").assertIsDisplayed()
        rule.onNodeWithText("Прошлые годы").assertIsDisplayed()
    }

    @Test
    fun periodSelectorStaysSingleRowAt360dpAndWrapsTwoByTwoAt320dp() {
        val report = ListeningAnalytics.buildReport(
            events = richEvents(includePastYears = true),
            period = StatsPeriod.Last7Days,
            today = today,
            profileId = "user-1",
        )
        var viewportWidth by mutableStateOf(360.dp)

        rule.setContent {
            MaterialTheme(typography = Typography) {
                androidx.compose.foundation.layout.Box(
                    modifier = androidx.compose.ui.Modifier.width(viewportWidth),
                ) {
                    StatsFeedContent(
                        report = report,
                        selectedPeriod = StatsPeriod.Last7Days,
                        today = today,
                        onSelectPeriod = {},
                        onBack = {},
                    )
                }
            }
        }

        // At 360dp viewport (320dp inner content width), all 4 buttons share one horizontal row.
        val top7d360 = rule.onNodeWithText("7 дней").getUnclippedBoundsInRoot().top
        val topPast360 = rule.onNodeWithText("Прошлые годы").getUnclippedBoundsInRoot().top
        assertEquals("At 360dp all 4 period pills must stay on 1 row", top7d360.value, topPast360.value, 2f)

        // At 320dp viewport (280dp inner content width), buttons wrap cleanly into 2x2 grid.
        viewportWidth = 320.dp
        rule.waitForIdle()
        val top7d320 = rule.onNodeWithText("7 дней").getUnclippedBoundsInRoot().top
        val topPast320 = rule.onNodeWithText("Прошлые годы").getUnclippedBoundsInRoot().top
        assertTrue("At 320dp Прошлые годы must wrap to second row", topPast320 > top7d320)
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun unifiedDownloadsSettingsTabShowsQualityFallbackSourcesAndHidesExtensions() {
        val ctx = RuntimeEnvironment.getApplication()
        val tempDir = java.nio.file.Files.createTempDirectory("settings-dl-test").toFile()
        com.music.spotui.extensions.Extensions.dir = java.io.File(tempDir, "extensions")
        com.music.spotui.extensions.Extensions.packages.clear()
        com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
        val bundledZip = ctx.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
        com.music.spotui.extensions.Extensions.ensureBundledExtension(bundledZip, startImmediately = false)
        com.music.spotui.extensions.GatewayAuthManager.ensureReadyForCheckOverride = { }

        try {
            com.music.spotui.data.preferences.setDownloadQuality(ctx, com.music.spotui.data.preferences.DownloadQuality.LOSSY)

            rule.setContent {
                MaterialTheme(typography = Typography) {
                    SettingsScreen(navController = androidx.navigation.compose.rememberNavController())
                }
            }
            rule.waitForIdle()

            // Main Settings row shows "Скачивание" + "Низкое качество" with zero extension branding
            rule.onNodeWithText("Скачивание").assertIsDisplayed()
            rule.onNodeWithText("Низкое качество", substring = true).assertIsDisplayed()
            rule.onAllNodesWithText("Расширения", substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("Lossless sources", substring = true).assertCountEquals(0)

            // Open unified Скачивание tab
            rule.onNodeWithText("Скачивание").performClick()
            rule.waitForIdle()

            // Verify no separate Расширения / Источники звука button exists
            rule.onAllNodesWithText("Расширения", substring = true).assertCountEquals(0)
            rule.onAllNodesWithText("Источники звука (Lossless)", substring = true).assertCountEquals(0)

            // Download quality picker
            rule.onNodeWithText("Высокое качество").assertIsDisplayed()
            rule.onNodeWithText("Среднее качество").assertIsDisplayed()
            rule.onNodeWithText("Низкое качество").assertIsDisplayed()
            rule.onNodeWithText("экономия места и трафика", substring = true).assertIsDisplayed()

            // General download network policy picker
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Сеть для скачивания"))
            rule.onNodeWithText("Сеть для скачивания").assertIsDisplayed()
            rule.onNodeWithText("Любая сеть (Wi-Fi и мобильная)").assertIsDisplayed()
            rule.onNodeWithText("Только по Wi-Fi").assertIsDisplayed()

            // FLAC fallback controls
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Скачать в AAC"))
            rule.onNodeWithText("Скачать в AAC").assertIsDisplayed()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Улучшать AAC до FLAC"))
            rule.onNodeWithText("Улучшать AAC до FLAC").assertIsDisplayed()

            // Sources & check card: strict_artist toggle removed, reconnect button present
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Тест источников"))
            rule.onNodeWithText("Источники и проверка").assertIsDisplayed()
            assertEquals(0, rule.onAllNodesWithText("Точное совпадение артиста").fetchSemanticsNodes().size)
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Переподключить"))
            rule.onNodeWithText("Переподключить").assertIsDisplayed()

            rule.onNodeWithText("Тест источников").assertIsDisplayed().performClick()
            rule.waitForIdle()
            assertTrue(
                com.music.spotui.extensions.Extensions.logLines(
                    com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID,
                ).any { it.contains("setting check pressed") },
            )
            com.music.spotui.extensions.Extensions.log(
                com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID,
                "sources: Qobuz: ok | YouTube: ok",
            )
            rule.waitForIdle()
            rule.onNodeWithText("Qobuz: ok", substring = true).assertIsDisplayed()

            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Обновить скачивание"))
            rule.onNodeWithText("Обновить скачивание").assertIsDisplayed()

            // Storage & Downloads shortcuts
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Загрузки"))
            rule.onNodeWithText("Офлайн и кэш").assertIsDisplayed()
            rule.onNodeWithText("Загрузки").assertIsDisplayed()
        } finally {
            com.music.spotui.extensions.GatewayAuthManager.ensureReadyForCheckOverride = null
            com.music.spotui.extensions.Extensions.clearLog(
                com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID,
            )
            com.music.spotui.extensions.Extensions.packages.clear()
            com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun unifiedDownloadsTabShowsRestoreButtonWhenModuleDisabled() {
        val ctx = RuntimeEnvironment.getApplication()
        val tempDir = java.nio.file.Files.createTempDirectory("settings-dl-disabled-test").toFile()
        com.music.spotui.extensions.Extensions.dir = java.io.File(tempDir, "extensions")
        com.music.spotui.extensions.Extensions.packages.clear()
        com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
        val bundledZip = ctx.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
        com.music.spotui.extensions.Extensions.ensureBundledExtension(bundledZip, startImmediately = false)
        val installed = com.music.spotui.extensions.Extensions.registry.value
            .find(com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID)!!
        com.music.spotui.extensions.Extensions.update { r -> r.put(installed.copy(enabled = false)) }

        try {
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    SettingsScreen(navController = androidx.navigation.compose.rememberNavController())
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Скачивание").performClick()
            rule.waitForIdle()

            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Восстановить источники"))
            rule.onNodeWithText("Восстановить источники").assertIsDisplayed()
        } finally {
            com.music.spotui.extensions.Extensions.clearLog(
                com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID,
            )
            com.music.spotui.extensions.Extensions.packages.clear()
            com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun downloadNeedSourceDialogRedirectsToSettingsDownloadsInsteadOfExtensions() {
        val emittedRoutes = mutableListOf<String>()
        val job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            com.music.spotui.ui.components.DownloadAsk.openRoute.collect { emittedRoutes.add(it) }
        }
        com.music.spotui.ui.components.DownloadAsk.needSource = true
        try {
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    com.music.spotui.ui.components.DownloadAskHost()
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Источники загрузки не активны").assertIsDisplayed()
            rule.onAllNodesWithText("Посмотреть расширения").assertCountEquals(0)
            rule.onNodeWithText("Открыть «Скачивание»").assertIsDisplayed().performClick()
            rule.waitForIdle()
            assertEquals(listOf("settings?sub=downloads"), emittedRoutes)
        } finally {
            com.music.spotui.ui.components.DownloadAsk.needSource = false
            job.cancel()
        }
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun playlistOptionsSheetNeverRendersCrossServicePlaylistTransferOption() {
        val ctx = RuntimeEnvironment.getApplication()
        val prevMode = com.music.spotui.data.preferences.AppModePref.mode
        com.music.spotui.data.preferences.AppModePref.set(ctx, com.music.spotui.data.preferences.AppMode.HUB)
        try {
            val sampleTrack = com.music.spotui.data.entity.SongsModel(
                id = 1,
                title = "Nightcall",
                album = "OutRun",
                singer = "Kavinsky",
                coverUri = "",
                url = "spotify:track:abc",
                spotifyTrackId = "abc",
                durationMs = 240_000,
            )
            val spotifyPlaylist = com.music.spotui.data.entity.ContextPageModel(
                uri = "spotify:playlist:pl1",
                type = "playlist",
                name = "Synthwave",
                coverUri = "",
                ownerName = "User",
                tracks = listOf(sampleTrack),
            )
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    com.music.spotui.ui.components.PlaylistOptionsSheet(
                        page = spotifyPlaylist,
                        onDismiss = {},
                        onChanged = {},
                        onEdited = { _, _ -> },
                        onDeleted = {},
                        onProfile = {},
                    )
                }
            }
            rule.waitForIdle()
            rule.onNodeWithText("Synthwave").assertIsDisplayed()
            rule.onAllNodesWithText("Перенести плейлист", substring = true).assertCountEquals(0)
        } finally {
            com.music.spotui.data.preferences.AppModePref.set(ctx, prevMode)
        }
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun backFromStorageOpenedViaDownloadQualitySearchSubReturnsToDownloads() {
        val ctx = RuntimeEnvironment.getApplication()
        val tempDir = java.nio.file.Files.createTempDirectory("settings-back-test").toFile()
        com.music.spotui.extensions.Extensions.dir = java.io.File(tempDir, "extensions")
        com.music.spotui.extensions.Extensions.packages.clear()
        com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
        val bundledZip = ctx.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
        com.music.spotui.extensions.Extensions.ensureBundledExtension(bundledZip, startImmediately = false)

        try {
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    SettingsScreen(
                        navController = androidx.navigation.compose.rememberNavController(),
                        initialSub = SettingsSearch.SUB_DOWNLOAD_QUALITY,
                    )
                }
            }
            rule.waitForIdle()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Офлайн и кэш"))
            rule.onNodeWithText("Офлайн и кэш").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Офлайн и кэш").assertIsDisplayed()

            rule.onNodeWithContentDescription("Назад").performClick()
            rule.waitForIdle()

            // Must return to Downloads (SUB_DOWNLOADS), NOT Settings root ("Настройки")!
            rule.onNodeWithText("Скачивание").assertIsDisplayed()
            rule.onAllNodesWithText("Настройки").assertCountEquals(0)
        } finally {
            com.music.spotui.extensions.Extensions.clearLog(com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID)
            com.music.spotui.extensions.Extensions.packages.clear()
            com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
            tempDir.deleteRecursively()
        }
    }

    @Test
    @Config(qualifiers = "ru-w390dp-h844dp-port-xxhdpi")
    fun downloadSourcesCheckCompletesEvenAt300LineLogCapAndRootSubscribesToLogTick() {
        val ctx = RuntimeEnvironment.getApplication()
        val tempDir = java.nio.file.Files.createTempDirectory("settings-logcap-test").toFile()
        com.music.spotui.extensions.Extensions.dir = java.io.File(tempDir, "extensions")
        com.music.spotui.extensions.Extensions.packages.clear()
        com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
        val bundledZip = ctx.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
        com.music.spotui.extensions.Extensions.ensureBundledExtension(bundledZip, startImmediately = false)

        // Fill ExtensionLog to its 300-line ring-buffer cap with a prior sources result at index 299.
        val id = com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID
        com.music.spotui.extensions.GatewayAuthManager.ensureReadyForCheckOverride = { }
        repeat(299) { i -> com.music.spotui.extensions.Extensions.log(id, "filler line $i") }
        com.music.spotui.extensions.Extensions.log(id, "sources: Qobuz: ok | YouTube: ok")
        assertEquals(300, com.music.spotui.extensions.Extensions.logLines(id).size)

        try {
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    SettingsScreen(navController = androidx.navigation.compose.rememberNavController())
                }
            }
            rule.waitForIdle()

            // BUG-14: Settings root must subscribe to Extensions.logTick so readiness updates immediately.
            assertTrue(
                "SettingsScreen root must collect Extensions.logTick for reactive download readiness",
                com.music.spotui.extensions.Extensions.logTick.subscriptionCount.value > 0,
            )

            // Open Скачивание and run Тест источников when log ring-buffer is already at 300 lines.
            rule.onNodeWithText("Скачивание").performClick()
            rule.waitForIdle()
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Тест источников"))
            rule.onNodeWithText("Тест источников").performClick()
            rule.waitForIdle()
            rule.onNodeWithText("Проверяем источники…").assertIsDisplayed()

            // Simulate check completion (index stays 299 due to 300-line cap, even within same second).
            com.music.spotui.extensions.Extensions.log(id, "sources: Qobuz: ok | YouTube: ok")
            rule.waitForIdle()

            rule.onAllNodesWithText("Проверяем источники…").assertCountEquals(0)
        } finally {
            com.music.spotui.extensions.GatewayAuthManager.ensureReadyForCheckOverride = null
            com.music.spotui.extensions.Extensions.clearLog(id)
            com.music.spotui.extensions.Extensions.packages.clear()
            com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
            tempDir.deleteRecursively()
        }
    }
}
