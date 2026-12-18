package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.compose.rememberNavController
import com.github.takahirom.roborazzi.captureRoboImage
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.ArtistOverviewModel
import com.music.spotui.data.entity.ArtistTrackUi
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ClipVideoType
import com.music.spotui.data.local.CollectionOfflineSnapshot
import com.music.spotui.data.local.EntryContext
import com.music.spotui.data.local.EventKind
import com.music.spotui.data.local.GenreSource
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.preferences.BackupResult
import com.music.spotui.data.preferences.BackupStorageAdapter
import com.music.spotui.data.preferences.HiddenSong
import com.music.spotui.data.preferences.PinnedShelfRef
import com.music.spotui.data.preferences.SettingsBackup
import com.music.spotui.data.preferences.SettingsBackupSnapshot
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualSearchResult
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HubHomeMood
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSearchBucket
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.components.ServiceInlineIcon
import com.music.spotui.ui.components.ShelfSection
import com.music.spotui.ui.components.ShelfStyle
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.Typography
import com.music.spotui.ui.viewmodel.ArtistViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

/**
 * Wave 3 Visual Precision Screenshot Verification Suite for Orpheus Plan Hub.
 * Renders REAL implemented Compose components across 320dp / 360dp / 412dp, fontScale=1.35f,
 * single-service, empty-stats, and archive edge states into `build/outputs/roborazzi/plan-*.png`.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h800dp-port-xxhdpi", application = Application::class)
class PlanVisualScreenshotTest {

    @get:Rule
    val rule = createComposeRule()

    private lateinit var app: Application
    private val today = LocalDate.of(2026, 12, 13)

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, app)
        AppModePref.set(app, AppMode.HUB)
    }

    private fun shoot(
        name: String,
        fontScale: Float = 1.0f,
        pauseClock: Boolean = true,
        afterSetContent: () -> Unit = {},
        content: @Composable () -> Unit,
    ) {
        rule.mainClock.autoAdvance = !pauseClock
        rule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
            ) {
                MaterialTheme(typography = Typography) {
                    ProvideTextStyle(
                        value = LocalTextStyle.current.copy(
                            fontFamily = AppSans,
                            letterSpacing = (-0.2).sp,
                        ),
                        content = content,
                    )
                }
            }
        }
        if (pauseClock) {
            rule.mainClock.advanceTimeBy(600)
        } else {
            rule.waitForIdle()
        }
        afterSetContent()
        if (pauseClock) {
            rule.mainClock.advanceTimeBy(300)
        } else {
            rule.waitForIdle()
        }
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/plan-$name.png")
    }

    // -------------------------------------------------------------------------
    // Shared fixtures
    // -------------------------------------------------------------------------

    private fun sampleHomeState(
        spotifyConnected: Boolean = true,
        ytmConnected: Boolean = true,
        longTitles: Boolean = false,
    ): DualHomeState = DualHomeState(
        spotifyConnected = spotifyConnected,
        ytmConnected = ytmConnected,
        spotifyLikedCount = if (spotifyConnected) 246 else null,
        ytmLikedCount = if (ytmConnected) 54 else null,
        lastHistoryTrack = DualTrackItem(
            id = "t1",
            uri = "spotify:track:t1",
            title = if (longTitles) "Midnight City (Extended Deluxe Edition Remastered)" else "Midnight City",
            artist = if (longTitles) "M83 & Collaborating Orchestra" else "M83",
            coverUri = "https://img.example/cover-1.jpg",
            service = ServiceSource.SPOTIFY,
            playUrl = "spotify:track:t1",
        ),
        mainRecommendations = listOf(
            DualRecCard("1", "spotify:playlist:1", if (longTitles) "Открытия недели для долгих ночных поездок" else "Открытия недели", "", "https://img.example/sp1.jpg", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF153B2B),
            DualRecCard("2", "ytmusic:playlist:2", if (longTitles) "Мой персональный супермикс на каждый день" else "Мой супермикс", "", "https://img.example/yt1.jpg", ServiceSource.YTM, fallbackColorArgb = 0xFF5A1D36),
        ),
    )

    private fun sampleHomeStatsSummary(): HomeStatsSummary {
        val events = listOf(
            statEvent("h1", "2026-12-07", "Midnight City", "M83", minutes = 55),
            statEvent("h2", "2026-12-08", "DARE", "Gorillaz", minutes = 95, catalog = ListeningCatalog.YTM),
            statEvent("h3", "2026-12-09", "A Walk", "Tycho", minutes = 40),
            statEvent("h4", "2026-12-10", "Myth", "Beach House", minutes = 75),
            statEvent("h5", "2026-12-11", "Fiery", "Taku Iwasaki", minutes = 115),
            statEvent("h6", "2026-12-12", "Instant Crush", "Daft Punk", minutes = 183),
            statEvent("h7", "2026-12-13", "Space Song", "Beach House", minutes = 87),
        )
        return computeHomeStatsSummary(events, today = today)!!
    }

    @Composable
    private fun HomePlanComposition(
        state: DualHomeState,
        spotifyConnected: Boolean,
        ytmConnected: Boolean,
        statsSummary: HomeStatsSummary?,
        longTitles: Boolean = false,
    ) {
        val myCats = listOf(
            MoodItem(if (longTitles) "Инди-рок и альтернатива 2010-х" else "Инди-рок", 0xFF123D34, "indie rock"),
            MoodItem(if (longTitles) "Ночной синтвейв и ретровейв" else "Синтвейв", 0xFF541E39, "synthwave"),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .verticalScroll(rememberScrollState())
                .padding(top = 12.dp, bottom = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 8.dp),
            ) {
                OrpheusLyreMark(modifier = Modifier.size(24.dp), strokeWidth = 34f)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Orpheus",
                    color = OrpheusHubColors.TextPrimary,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusHubColors.SurfaceRaised),
                ) {
                    Text("M", color = OrpheusHubColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            HubHomeMoodChipsRow(selected = HubHomeMood.ALL, onSelect = {})
            Spacer(Modifier.height(6.dp))
            HubBentoBlock(
                state = state,
                spotifyConnected = spotifyConnected,
                ytmConnected = ytmConnected,
                onSpotifyLiked = {},
                onYtmLiked = {},
                onAiDj = {},
                onHistory = {},
                onCombinedLikedMix = {},
                mixCovers = listOf(
                    "https://img.example/liked-sp.jpg",
                    "https://img.example/liked-ytm.jpg",
                ),
            )
            Spacer(Modifier.height(14.dp))
            SectionHeaderRow(title = "Главные рекомендации", actionLabel = null, onAction = {})
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
            ) {
                state.mainRecommendations.forEach { card ->
                    HubRecCardTile(card = card, modifier = Modifier.weight(1f), onClick = {})
                }
            }
            Spacer(Modifier.height(14.dp))
            SectionHeaderRow(title = "Мои категории", actionLabel = null, onAction = {})
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
            ) {
                myCats.forEach { mood ->
                    MoodGenreCard(mood = mood, modifier = Modifier.weight(1f), onClick = {})
                }
            }
            if (statsSummary != null) {
                HubHomeStatsRow(
                    summary = statsSummary,
                    onClick = {},
                    modifier = Modifier.padding(top = 14.dp),
                )
            }
        }
    }

    private fun statEvent(
        id: String,
        day: String,
        title: String,
        artist: String,
        album: String = "Album",
        minutes: Long = 10L,
        hour: Int = 21,
        catalog: ListeningCatalog = ListeningCatalog.SPOTIFY,
        offline: Boolean = false,
        genre: String = "Электроника",
        genreSource: GenreSource = if (genre.isNotBlank()) GenreSource.TRACK_METADATA else GenreSource.NONE,
        clipMs: Long = 0L,
        entryContext: EntryContext = EntryContext.HOME,
        completed90: Boolean? = true,
        liked: Boolean = false,
    ): ListeningEvent {
        val startMs = LocalDate.parse(day).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val playedMs = minutes * 60_000L
        return ListeningEvent(
            eventId = id,
            profileId = "user-1",
            kind = EventKind.MUSIC,
            trackKey = "spotify:track:$title-$artist",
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

    private fun richStatsEvents(includePastYears: Boolean = true): List<ListeningEvent> = buildList {
        // 7d (2026-12-07..2026-12-13) totaling 650 min (10 ч 50 мин) with 86 min official clips INSIDE
        add(statEvent("w1", "2026-12-07", "Midnight City", "M83", "Hurry Up, We're Dreaming", minutes = 73, hour = 19, genre = "Синт-поп", entryContext = EntryContext.HOME))
        add(statEvent("w2", "2026-12-08", "DARE", "Gorillaz", "Demon Days", minutes = 69, hour = 21, catalog = ListeningCatalog.YTM, genre = "Электроника", clipMs = 63L * 60_000L, entryContext = EntryContext.LIBRARY))
        add(statEvent("w3", "2026-12-09", "A Walk", "Tycho", "Dive", minutes = 57, hour = 10, genre = "Электроника", entryContext = EntryContext.AI_DJ))
        add(statEvent("w4", "2026-12-10", "Instant Crush", "Daft Punk", "RAM", minutes = 82, hour = 20, genre = "Электроника", entryContext = EntryContext.SEARCH))
        add(statEvent("w5", "2026-12-11", "One More Time", "Daft Punk", "Discovery", minutes = 75, hour = 22, catalog = ListeningCatalog.YTM, genre = "Электроника", clipMs = 17L * 60_000L, entryContext = EntryContext.HOME))
        add(statEvent("w6", "2026-12-12", "Let It Happen", "Tame Impala", "Currents", minutes = 104, hour = 21, catalog = ListeningCatalog.YTM, genre = "Инди", clipMs = 6L * 60_000L, entryContext = EntryContext.ARTIST))
        add(statEvent("w7", "2026-12-11", "Fiery", "Taku Iwasaki", "GACHITRACKS", minutes = 28, hour = 21, genre = "Саундтреки", entryContext = EntryContext.AI_DJ, liked = true))
        add(statEvent("w8", "2026-12-12", "Fiery", "Taku Iwasaki", "GACHITRACKS", minutes = 22, hour = 18, genre = "Саундтреки", entryContext = EntryContext.AI_DJ, liked = true))
        add(statEvent("w9", "2026-12-10", "Myth", "Beach House", "Bloom", minutes = 20, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(statEvent("w10", "2026-12-11", "Myth", "Beach House", "Bloom", minutes = 20, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(statEvent("w11", "2026-12-12", "Myth", "Beach House", "Bloom", minutes = 20, hour = 18, offline = true, genre = "Дрим-поп", entryContext = EntryContext.LIBRARY))
        add(statEvent("w12", "2026-12-13", "Sunset Lover", "Petit Biscuit", "Presence", minutes = 80, hour = 21, offline = true, genre = "Синт-поп", entryContext = EntryContext.AI_DJ))

        // Previous 7d for delta % and genre evolution
        add(statEvent("p1", "2026-12-01", "A Walk", "Tycho", "Dive", minutes = 260, hour = 20, genre = "Электроника"))
        add(statEvent("p2", "2026-12-03", "Midnight City", "M83", "HUWD", minutes = 180, hour = 20, genre = "Синт-поп"))
        add(statEvent("p3", "2026-12-05", "Let It Happen", "Tame Impala", "Currents", minutes = 165, hour = 19, genre = "Инди"))

        // Earlier in 2026 for YTD monthly chart + returns + forgotten favorites
        for (m in 1..11) {
            add(statEvent("m$m", "2026-%02d-15".format(m), "Instant Crush", "Daft Punk", "RAM", minutes = (120 + m * 18).toLong(), hour = 21, genre = "Электроника"))
        }
        add(statEvent("old-myth", "2026-08-01", "Myth", "Beach House", "Bloom", minutes = 12, hour = 18, genre = "Дрим-поп"))
        add(statEvent("ff1", "2026-08-10", "Veridis Quo", "Daft Punk", "Discovery", minutes = 8, liked = true, genre = "Электроника"))
        add(statEvent("ff2", "2026-08-11", "Veridis Quo", "Daft Punk", "Discovery", minutes = 8, liked = true, genre = "Электроника"))
        add(statEvent("ff3", "2026-08-12", "Veridis Quo", "Daft Punk", "Discovery", minutes = 8, liked = true, genre = "Электроника"))

        if (includePastYears) {
            add(statEvent("y25", "2025-06-15", "Instant Crush", "Daft Punk", "RAM", minutes = 21708, genre = "Электроника"))
            add(statEvent("y24", "2024-05-10", "Space Song", "Beach House", "Depression Cherry", minutes = 19144, genre = "Дрим-поп"))
            add(statEvent("y23", "2023-09-20", "Midnight City", "M83", "HUWD", minutes = 16638, genre = "Синт-поп"))
        }
    }

    // -------------------------------------------------------------------------
    // 1. HOME: 360dp, 320dp, 412dp, single-service, empty-stats hidden, fontScale=1.35f
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun home_360dp() = shoot("home-360dp") {
        HomePlanComposition(
            state = sampleHomeState(),
            spotifyConnected = true,
            ytmConnected = true,
            statsSummary = sampleHomeStatsSummary(),
        )
    }

    @Test
    @Config(qualifiers = "w320dp-h740dp-port-xxhdpi")
    fun home_320dp() = shoot("home-320dp") {
        HomePlanComposition(
            state = sampleHomeState(),
            spotifyConnected = true,
            ytmConnected = true,
            statsSummary = sampleHomeStatsSummary(),
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h892dp-port-xxhdpi")
    fun home_412dp() = shoot("home-412dp") {
        HomePlanComposition(
            state = sampleHomeState(),
            spotifyConnected = true,
            ytmConnected = true,
            statsSummary = sampleHomeStatsSummary(),
        )
    }

    @Test
    fun home_single_service() = shoot("home-single-service") {
        HomePlanComposition(
            state = sampleHomeState(spotifyConnected = true, ytmConnected = false),
            spotifyConnected = true,
            ytmConnected = false,
            statsSummary = sampleHomeStatsSummary(),
        )
    }

    @Test
    fun home_empty_stats_hidden() = shoot(
        name = "home-empty-stats",
        afterSetContent = {
            rule.onNodeWithText("Моя неделя").assertDoesNotExist()
        },
    ) {
        val emptySummary = computeHomeStatsSummary(emptyList(), today = today)
        assertNull(emptySummary)
        HomePlanComposition(
            state = sampleHomeState(),
            spotifyConnected = true,
            ytmConnected = true,
            statsSummary = emptySummary,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun home_font135_long_titles() = shoot("home-font135-long", fontScale = 1.35f) {
        HomePlanComposition(
            state = sampleHomeState(longTitles = true),
            spotifyConnected = true,
            ytmConnected = true,
            statsSummary = sampleHomeStatsSummary(),
            longTitles = true,
        )
    }

    // -------------------------------------------------------------------------
    // 2. EXPLORE (Releases -> Charts -> Genres A 6-of-day + Все N ›) + Category + Artist
    // -------------------------------------------------------------------------

    @Composable
    private fun ExplorePlanComposition() {
        val releases = listOf(
            DualRecCard("r1", "spotify:album:1", "HIT ME HARD", "Billie Eilish", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF1E3356),
            DualRecCard("r2", "ytmusic:album:2", "GNX", "Kendrick Lamar", "", ServiceSource.YTM, fallbackColorArgb = 0xFF3A1D2E),
            DualRecCard("r3", "spotify:album:3", "Hurry Up", "The Weeknd", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF3D2817),
        )
        val charts = (1..15).map { rank ->
            val (t, a) = when (rank) {
                1 -> "Midnight City" to "M83"
                2 -> "Instant Crush" to "Daft Punk"
                3 -> "Space Song" to "Beach House"
                else -> "Chart Track $rank" to "Artist $rank"
            }
            ChartTrack(rank, DualTrackItem("c$rank", "sp:$rank", t, a, service = ServiceSource.SPOTIFY, playUrl = ""))
        }
        val dailySix = listOf(
            MoodItem("Электроника", 0xFF33205A, "electronic"),
            MoodItem("Инди-рок", 0xFF123D34, "indie"),
            MoodItem("Лоу-фай", 0xFF172F5B, "lofi"),
            MoodItem("Синтвейв", 0xFF541E39, "synthwave"),
            MoodItem("Фокус", 0xFF45311D, "focus"),
            MoodItem("Экспериментал", 0xFF153848, "rare-unknown"),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .verticalScroll(rememberScrollState())
                .padding(top = 12.dp, bottom = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OrpheusHubSpacing.HorizontalPadding, vertical = 8.dp),
            ) {
                Text("Обзор", color = OrpheusHubColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusHubColors.SurfaceRaised),
                ) {
                    Text("M", color = OrpheusHubColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            SectionHeaderRow(title = "Новые релизы", actionLabel = "Все ›", onAction = {})
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
            ) {
                releases.forEach { card ->
                    Column(modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(98.dp)
                                .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
                                .background(Color(card.fallbackColorArgb)),
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(card.title, color = OrpheusHubColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(card.subtitle, color = OrpheusHubColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            ChartsHeaderRow(selected = ServiceSource.SPOTIFY, onSelect = {})
            ChartsCardBox(
                charts = charts,
                service = ServiceSource.SPOTIFY,
                connected = true,
                loading = false,
                onConnect = {},
                onRetry = {},
                onPlay = {},
                onTrackMenu = {},
            )
            Spacer(Modifier.height(14.dp))
            SectionHeaderRow(
                title = "Настроения и жанры",
                actionLabel = allCategoriesActionLabel(totalCount = 18, isPartialCatalog = false),
                onAction = {},
            )
            Spacer(Modifier.height(8.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap),
                modifier = Modifier.padding(horizontal = OrpheusHubSpacing.HorizontalPadding),
            ) {
                dailySix.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(OrpheusHubSpacing.GenreGridGap), modifier = Modifier.fillMaxWidth()) {
                        pair.forEach { mood ->
                            MoodGenreCard(mood = mood, modifier = Modifier.weight(1f), onClick = {})
                        }
                    }
                }
            }
        }
    }

    @Test
    fun explore_360dp() = shoot("explore-360dp") { ExplorePlanComposition() }

    @Test
    @Config(qualifiers = "w320dp-h840dp-port-xxhdpi")
    fun explore_320dp() = shoot("explore-320dp") { ExplorePlanComposition() }

    @Test
    fun explore_all_categories_360dp() = shoot("explore-all-categories-360dp") {
        val catalog = listOf(
            MoodItem("Электроника", 0xFF33205A, "electronic"),
            MoodItem("Инди-рок", 0xFF123D34, "indie rock"),
            MoodItem("Рок", 0xFF123D34, "rock"),
            MoodItem("Лоу-фай", 0xFF172F5B, "lofi"),
            MoodItem("Синтвейв", 0xFF541E39, "synthwave"),
            MoodItem("Фокус", 0xFF45311D, "focus"),
            MoodItem("Чилл", 0xFF153848, "chill"),
            MoodItem("Джаз", 0xFF45311D, "jazz"),
        )
        HubAllCategoriesView(
            categories = catalog,
            isPartialCatalog = false,
            onBack = {},
            onSelectCategory = {},
        )
    }

    @Composable
    private fun CategoryPlanComposition() {
        val spSection = DualRecSection(
            id = "sp-cat-1",
            title = "Подборки Spotify",
            service = ServiceSource.SPOTIFY,
            cards = listOf(
                DualRecCard("sp1", "spotify:playlist:1", "Mint Electronics", "Spotify", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF1E3356),
                DualRecCard("sp2", "spotify:playlist:2", "Night Pulse", "Spotify", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF33205A),
            ),
        )
        val ytFallback = DualRecSection(
            id = "yt-cat-search-electronic",
            title = "YouTube Music",
            service = ServiceSource.YTM,
            cards = listOf(
                DualRecCard("yt1", "ytmusic:playlist:1", "Synth & Chill Mix", "YT Music", "", ServiceSource.YTM, fallbackColorArgb = 0xFF541E39),
                DualRecCard("yt2", "ytmusic:playlist:2", "Deep Electro", "YT Music", "", ServiceSource.YTM, fallbackColorArgb = 0xFF153848),
            ),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(top = 12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = OrpheusHubSpacing.CompactHorizontalPadding, vertical = 10.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, null, tint = OrpheusHubColors.TextPrimary, modifier = Modifier.size(24.dp))
                Text("Электроника", color = OrpheusHubColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
            CategoryServiceSwitcher(selected = null, onSelect = {})
            Spacer(Modifier.height(6.dp))
            ShelfSection(
                section = spSection,
                style = ShelfStyle.HUB,
                headerAction = { ServiceInlineIcon(service = ServiceSource.SPOTIFY, size = 15.dp) },
                onCardClick = {},
                onTrackClick = {},
                onTrackMenu = {},
                onVideoClick = {},
            )
            Spacer(Modifier.height(8.dp))
            CategoryFallbackBadge(section = ytFallback)
            ShelfSection(
                section = ytFallback,
                style = ShelfStyle.HUB,
                headerAction = { ServiceInlineIcon(service = ServiceSource.YTM, size = 15.dp) },
                onCardClick = {},
                onTrackClick = {},
                onTrackMenu = {},
                onVideoClick = {},
            )
        }
    }

    @Test
    fun category_360dp() = shoot("category-360dp") { CategoryPlanComposition() }

    @Test
    @Config(qualifiers = "w320dp-h740dp-port-xxhdpi")
    fun category_320dp() = shoot("category-320dp") { CategoryPlanComposition() }

    private fun buildArtistHubVmStore(): ViewModelStore {
        val vmStore = ViewModelStore()
        val vm = ArtistViewModel()
        val overview = ArtistOverviewModel(
            id = "m83-id",
            name = "M83",
            verified = true,
            monthlyListeners = 18_420_000L,
            biography = "French electronic music project formed in Antibes.",
            popularReleases = listOf(
                AlbumsModel(1, "M83", "", "Fantasy", "2023-03-17", "album", "sp_fantasy"),
                AlbumsModel(2, "M83", "", "Oceans Niagara", "2023-01-10", "single", "sp_oceans"),
                AlbumsModel(3, "M83", "", "Hurry Up, We're Dreaming", "2011-10-18", "album", "sp_huwd"),
            ),
            topTracks = listOf(
                ArtistTrackUi(SongsModel(1, "Midnight City", "Hurry Up, We're Dreaming", "M83", "", "spotify:track:mc", "mc"), 1_120_000_000L),
                ArtistTrackUi(SongsModel(2, "Outro", "Hurry Up, We're Dreaming", "M83", "", "spotify:track:ou", "ou"), 420_000_000L),
                ArtistTrackUi(SongsModel(3, "Wait", "Hurry Up, We're Dreaming", "M83", "", "spotify:track:wa", "wa"), 380_000_000L),
            ),
        )
        // Populate ViewModel without network I/O using reflection on _overview & loadedOverview
        val ovField = ArtistViewModel::class.java.getDeclaredField("_overview")
        ovField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (ovField.get(vm) as MutableStateFlow<Response<ArtistOverviewModel>>).value = Response.Success(overview)
        val loadedField = ArtistViewModel::class.java.getDeclaredField("loadedOverview")
        loadedField.isAccessible = true
        loadedField.set(vm, "m83-id")

        val storeField = ViewModelStore::class.java.getDeclaredField("map")
        storeField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (storeField.get(vmStore) as MutableMap<String, androidx.lifecycle.ViewModel>)["androidx.lifecycle.ViewModelProvider.DefaultKey:${ArtistViewModel::class.java.canonicalName}"] = vm
        return vmStore
    }

    @Composable
    private fun ArtistHubPlanComposition(vmStore: ViewModelStore) {
        val nav = rememberNavController()
        val owner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore = vmStore
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
            ArtistScreen(navController = nav, artistName = "M83", artistId = "m83-id")
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun artist_hub_360dp() {
        val vmStore = buildArtistHubVmStore()
        shoot("artist-hub-360dp") { ArtistHubPlanComposition(vmStore) }
    }

    @Test
    @Config(qualifiers = "w320dp-h920dp-port-xxhdpi")
    fun artist_hub_320dp() {
        val vmStore = buildArtistHubVmStore()
        shoot("artist-hub-320dp") { ArtistHubPlanComposition(vmStore) }
    }

    // -------------------------------------------------------------------------
    // 3. LIBRARY (REAL HubLibraryOrder filtering) & SEARCH VIDEO/CLIPS FILTER
    // -------------------------------------------------------------------------

    @Test
    fun library_spotify_playlists_real_filter_360dp() = shoot("library-spotify-playlists-360dp") {
        val rawItems = listOf(
            HubLibraryItem(
                id = "sp-liked", uri = "spotify:collection:tracks", name = "Любимые треки", subtitle = "Spotify",
                coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true, isPinnedLiked = true,
                offlineSnapshot = CollectionOfflineSnapshot(tracked = true, uniquePlayableCount = 246, downloadedUniqueCount = 246, isCompleteSnapshot = true),
            ),
            HubLibraryItem(
                id = "yt-liked", uri = "ytmusic:collection:liked", name = "Любимые треки", subtitle = "YT Music",
                coverUri = "", service = ServiceSource.YTM, isPlaylist = true, isPinnedLiked = true,
                offlineSnapshot = CollectionOfflineSnapshot(tracked = true, uniquePlayableCount = 100, downloadedUniqueCount = 34, isCompleteSnapshot = true),
            ),
            HubLibraryItem(
                id = "pl-sp-1", uri = "spotify:playlist:1", name = "Открытия недели", subtitle = "Плейлист",
                coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true,
                offlineSnapshot = CollectionOfflineSnapshot(tracked = true, uniquePlayableCount = 30, downloadedUniqueCount = 30, isCompleteSnapshot = true),
            ),
            HubLibraryItem(
                id = "pl-sp-2", uri = "spotify:playlist:2", name = "Ночной синт", subtitle = "Плейлист",
                coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = true,
                offlineSnapshot = CollectionOfflineSnapshot(tracked = true, uniquePlayableCount = 40, downloadedUniqueCount = 12, isCompleteSnapshot = true),
            ),
            HubLibraryItem(
                id = "al-sp-1", uri = "spotify:album:3", name = "Random Access Memories", subtitle = "Daft Punk",
                coverUri = "", service = ServiceSource.SPOTIFY, isPlaylist = false, kind = HubLibraryKind.ALBUM,
            ),
            HubLibraryItem(
                id = "pl-yt-1", uri = "ytmusic:playlist:4", name = "Мой супермикс", subtitle = "Плейлист",
                coverUri = "", service = ServiceSource.YTM, isPlaylist = true,
            ),
        )
        // REAL HubLibrarySortEngine filtering: Spotify + Playlists -> MUST NOT include Albums or YTM rows!
        val filtered = HubLibrarySortEngine.arrange(
            items = rawItems,
            facets = HubLibraryFacets(service = ServiceSource.SPOTIFY, kind = HubLibraryKind.PLAYLIST),
            sort = HubLibrarySort.RECENT,
        )
        assertTrue(filtered.all { it.service == ServiceSource.SPOTIFY && it.kind == HubLibraryKind.PLAYLIST })
        assertFalse(filtered.any { it.name == "Random Access Memories" })
        assertFalse(filtered.any { it.name == "Мой супермикс" })

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(top = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text("Медиатека", color = OrpheusHubColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Icon(Icons.Default.Search, null, tint = OrpheusHubColors.TextPrimary, modifier = Modifier.padding(end = 14.dp).size(22.dp))
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusHubColors.SurfaceRaised)) {
                    Text("M", color = OrpheusHubColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            ) {
                HubLibFacetPill("Скачанное", active = false, showCheckWhenActive = true, showDropdownArrow = false) {}
                HubLibFacetPill("Spotify", active = true, showCheckWhenActive = false, showDropdownArrow = true, activeBg = OrpheusColors.SpotifyBrand, activeFg = Color(0xFF071A0E)) {}
                HubLibFacetPill("Плейлисты", active = true, showCheckWhenActive = false, showDropdownArrow = true) {}
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            ) {
                Icon(Icons.Default.SwapVert, null, tint = OrpheusHubColors.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Недавние", color = OrpheusHubColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Default.KeyboardArrowDown, null, tint = OrpheusHubColors.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.weight(1f))
                Text("Сбросить", color = OrpheusHubColors.Coral, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp))
                Text("Найдено ${filtered.size}", color = OrpheusHubColors.TextSecondary, style = OrpheusHubTypography.TabularMeta)
            }
            Spacer(Modifier.height(6.dp))
            filtered.forEach { item ->
                HubLibraryRow(item = item, onClick = {})
            }
        }
    }

    @Test
    fun search_videos_filter_360dp() = shoot("search-videos-360dp") {
        val dual = DualSearchResult(
            spotifyConnected = true,
            ytmConnected = true,
            spotify = ServiceSearchBucket(),
            ytm = ServiceSearchBucket(
                videos = listOf(
                    VideoClipItem("v1", "Midnight City", "M83 · Клип", "", "4:04", ServiceSource.YTM),
                    VideoClipItem("v2", "Midnight City · Live", "M83 · Концерт", "", "5:18", ServiceSource.YTM),
                ),
            ),
        )
        val viewState = resolveHubSearchViewState(
            dual = dual,
            activeFilter = HubSearchFilter.VIDEOS,
            spotifyConnected = true,
            ytmConnected = true,
            ytmOnlyNative = false,
            preferredService = null,
            loading = false,
            failed = false,
            isQueryStale = false,
        )
        assertFalse("Spotify section MUST be hidden in Video/Clips filter", viewState.showSpotifySection)
        assertFalse("Spotify quiet footer MUST be hidden in Video/Clips filter", viewState.showSpotifyQuietFooter)
        assertTrue(viewState.showYtmSection)
        assertEquals(2, viewState.ytRows.size)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Text("Поиск", color = OrpheusHubColors.TextSecondary, fontSize = 12.5.sp)
            Spacer(Modifier.height(4.dp))
            Text("Midnight City", color = OrpheusHubColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(HubSearchFilter.ALL, HubSearchFilter.VIDEOS).forEach { chip ->
                    val active = chip == HubSearchFilter.VIDEOS
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .clip(OrpheusHubRadii.FilterPillShape)
                            .background(if (active) OrpheusHubColors.FilterChipActiveBg else OrpheusHubColors.FilterChipInactiveBg)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = chip.label,
                            color = if (active) OrpheusHubColors.FilterChipActiveFg else OrpheusHubColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ServiceInlineIcon(service = ServiceSource.YTM, size = 18.dp)
                Text("YouTube Music", color = OrpheusHubColors.TextPrimary, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.height(10.dp))
            viewState.ytRows.forEach { entry ->
                val v = (entry as HubSearchEntry.VideoEntry).video
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clip(RoundedCornerShape(OrpheusHubRadii.Cover))
                            .background(OrpheusHubColors.SurfaceRaised),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(v.title, color = OrpheusHubColors.TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(v.subtitle, color = OrpheusHubColors.TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(v.durationText, color = OrpheusHubColors.TextSecondary, style = OrpheusHubTypography.TabularMeta)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // 4. AI DJ: Variant C (9 covers), Active OST, Variant B empty waveform, Player return badge
    // -------------------------------------------------------------------------

    private fun sampleDjCovers(): List<AiDjCoverItem> = (0 until 9).map { idx ->
        AiDjCoverItem("alb-$idx", "Album $idx", "Artist $idx", "")
    }

    private fun sampleDjIdeas(): List<AiDjIdeaItem> = listOf(
        AiDjIdeaItem("i1", "ОСТ «Гачиакуты»", "Из любимых саундтреков", "ОСТ Гачиакуты", "", false),
        AiDjIdeaItem("i2", "Французская электроника", "Попробуйте новое", "Французская электроника", "", true),
    )

    @Test
    fun aidj_variant_c_360dp() = shoot("aidj-variant-c-360dp") {
        AiDjScreenContent(
            state = AiDjUiState(
                covers = sampleDjCovers(),
                ideas = sampleDjIdeas(),
                characterMode = AiDjCharacterMode.BALANCE,
            ),
            actions = AiDjUiActions(),
            reduceMotion = true,
        )
    }

    @Test
    fun aidj_active_strict_360dp() = shoot("aidj-active-strict-360dp") {
        AiDjScreenContent(
            state = AiDjUiState(
                active = true,
                isPlaying = true,
                covers = sampleDjCovers().take(3),
                ideas = sampleDjIdeas(),
                characterMode = AiDjCharacterMode.BALANCE,
                currentTrackTitle = "Fiery",
                currentTrackArtist = "Taku Iwasaki",
                prompt = "ОСТ Гачиакуты",
                isStrictQuery = true,
                modeNote = "Характер применится к личной волне после этого OST",
            ),
            actions = AiDjUiActions(),
            reduceMotion = true,
        )
    }

    @Test
    fun aidj_variant_b_empty_360dp() = shoot("aidj-variant-b-empty-360dp") {
        AiDjScreenContent(
            state = AiDjUiState(
                covers = emptyList(),
                ideas = sampleDjIdeas(),
                characterMode = AiDjCharacterMode.BALANCE,
            ),
            actions = AiDjUiActions(),
            reduceMotion = true,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h240dp-port-xxhdpi")
    fun player_dj_return_badge_360dp() = shoot("player-dj-badge-360dp") {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Text("Плеер", color = OrpheusHubColors.TextPrimary, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(14.dp))
            HorizontalDivider(color = OrpheusHubColors.Separator, thickness = 1.dp)
            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Fiery", color = OrpheusHubColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    Text("Taku Iwasaki · Играет", color = OrpheusHubColors.TextSecondary, fontSize = 13.sp)
                }
                PlayerAiDjReturnBadge(enabled = true, onClick = {})
            }
        }
    }

    // -------------------------------------------------------------------------
    // 5. STATS (RecapScreen single-feed): 7d, Clips, Insights, Heatmap/When,
    //    Year, Archive open, Archive empty (strictly absent), 320dp, 412dp, fontScale=1.35f
    // -------------------------------------------------------------------------

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_7d_top_and_genres_360dp() = shoot(
        name = "stats-7d-top-360dp",
        pauseClock = false,
        afterSetContent = {
            // Expand first genre inline to verify genre-detail.png parity too
            rule.onNodeWithText("Электроника").performClick()
            rule.waitForIdle()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_7d_clips_360dp() = shoot(
        name = "stats-7d-clips-360dp",
        pauseClock = false,
        afterSetContent = {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Чаще всего смотрели"))
            rule.waitForIdle()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_7d_insights_360dp() = shoot(
        name = "stats-7d-insights-360dp",
        pauseClock = false,
        afterSetContent = {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Снова часто слушаете"))
            rule.waitForIdle()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_7d_heatmap_when_360dp() = shoot(
        name = "stats-7d-heatmap-when-360dp",
        pauseClock = false,
        afterSetContent = {
            rule.onNode(hasScrollAction()).performScrollToNode(hasText("Повторные прослушивания"))
            rule.waitForIdle()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_year_360dp() = shoot("stats-year-360dp", pauseClock = false) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.YearToDate, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.YearToDate, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    fun stats_archive_open_360dp() = shoot(
        name = "stats-archive-open-360dp",
        pauseClock = false,
        afterSetContent = {
            rule.onNodeWithText("Прошлые годы").assertIsDisplayed().performClick()
            rule.waitForIdle()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.YearToDate, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.YearToDate, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    fun stats_archive_empty_hidden_360dp() = shoot(
        name = "stats-archive-empty-360dp",
        pauseClock = false,
        afterSetContent = {
            rule.onNodeWithText("Прошлые годы").assertDoesNotExist()
        },
    ) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(includePastYears = false), StatsPeriod.Last7Days, today, "user-1")
        assertTrue(report.availablePastYears.isEmpty())
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w320dp-h840dp-port-xxhdpi")
    fun stats_320dp() = shoot("stats-320dp") {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun stats_412dp() = shoot("stats-412dp") {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    @Test
    @Config(qualifiers = "w360dp-h920dp-port-xxhdpi")
    fun stats_font135() = shoot("stats-font135", fontScale = 1.35f) {
        val report = ListeningAnalytics.buildReport(richStatsEvents(true), StatsPeriod.Last7Days, today, "user-1")
        StatsFeedContent(report = report, selectedPeriod = StatsPeriod.Last7Days, today = today, onSelectPeriod = {}, onBack = {})
    }

    // -------------------------------------------------------------------------
    // 6. SETTINGS TRANSFER & IMPORT PREVIEW
    // -------------------------------------------------------------------------

    private class PreviewFakeStorage(private val evs: List<ListeningEvent>) : BackupStorageAdapter {
        private var snap = SettingsBackupSnapshot(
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
        override fun currentProfileId(): String = "user-1"
        override fun readSettings(): SettingsBackupSnapshot = snap
        override fun writeSettings(snapshot: SettingsBackupSnapshot) { snap = snapshot }
        override fun readPinnedShelves(): List<PinnedShelfRef> = listOf(PinnedShelfRef(ServiceSource.SPOTIFY, "s1", "Indie"))
        override fun writePinnedShelves(shelves: List<PinnedShelfRef>) = Unit
        override fun readHiddenThemes(): List<String> = listOf("podcast")
        override fun writeHiddenThemes(themes: List<String>) = Unit
        override fun readHiddenSongs(): List<HiddenSong> = emptyList()
        override fun writeHiddenSongs(songs: List<HiddenSong>) = Unit
        override fun readListeningEvents(): List<ListeningEvent> = evs
        override fun writeListeningEvents(events: List<ListeningEvent>) = Unit
        override fun readDjSignalsJson(): String? = """{"weights":{"electronic":0.9}}"""
        override fun writeDjSignalsJson(raw: String?) = Unit
    }

    @Test
    fun settings_transfer_home_360dp() = shoot("settings-transfer-home-360dp") {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            DataTransferContent(
                step = DataTransferStep.Home,
                exportYearsSummary = "2023–2026 · 29 событий",
                onOpenExport = {},
                onStartImportPicker = {},
                onConfirmExport = {},
                onSubmitPassword = { _, _ -> },
                onConfirmRestore = {},
                onCancelToHome = {},
            )
        }
    }

    @Test
    fun settings_transfer_preview_360dp() = shoot("settings-transfer-preview-360dp") {
        val events = richStatsEvents(includePastYears = true)
        val raw = SettingsBackup.exportToString(PreviewFakeStorage(events), password = null, nowMs = 1_765_600_000_000L)
        val res = SettingsBackup.inspectBackup(raw, null, existingEventIds = setOf("w1", "w2"), currentProfileId = "user-1")
        assertTrue(res is BackupResult.Success)
        val preview = (res as BackupResult.Success).value
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusHubColors.Background)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            DataTransferContent(
                step = DataTransferStep.Preview("Orpheus-2026-12-13.orpheus", preview),
                exportYearsSummary = "2023–2026 · ${events.size} событий",
                onOpenExport = {},
                onStartImportPicker = {},
                onConfirmExport = {},
                onSubmitPassword = { _, _ -> },
                onConfirmRestore = {},
                onCancelToHome = {},
            )
        }
    }

    @Test
    @Config(qualifiers = "ru-w360dp-h1400dp-port-xxhdpi")
    fun settings_downloads_unified_360dp() {
        val tempDir = java.nio.file.Files.createTempDirectory("plan-settings-dl").toFile()
        com.music.spotui.extensions.Extensions.dir = java.io.File(tempDir, "extensions")
        com.music.spotui.extensions.Extensions.packages.clear()
        com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
        val bundledZip = app.assets.open("extensions/dev.mark.lossless.zip").use { it.readBytes() }
        com.music.spotui.extensions.Extensions.ensureBundledExtension(bundledZip, startImmediately = false)
        com.music.spotui.data.preferences.setDownloadQuality(
            app,
            com.music.spotui.data.preferences.DownloadQuality.LOSSY,
        )

        try {
            shoot(
                name = "settings-downloads-360dp",
                pauseClock = false,
                afterSetContent = {
                    rule.onNodeWithText("Скачивание").assertIsDisplayed()
                    rule.onNodeWithText("AAC (низкое качество)", substring = true).assertIsDisplayed()
                    rule.onNodeWithText("Скачивание").performClick()
                    rule.waitForIdle()
                    rule.onNodeWithText("Скачать в AAC").assertIsDisplayed()
                    rule.onNode(hasScrollAction()).performScrollToNode(hasText("Загрузки"))
                    rule.waitForIdle()
                    rule.onNodeWithText("Тест источников").assertIsDisplayed()
                    rule.onNodeWithText("Обновить скачивание").assertIsDisplayed()
                    rule.onNodeWithText("Загрузки").assertIsDisplayed()
                },
            ) {
                SettingsScreen(navController = rememberNavController())
            }
        } finally {
            com.music.spotui.extensions.Extensions.clearLog(
                com.music.spotui.extensions.Extensions.BUNDLED_LOSSLESS_ID,
            )
            com.music.spotui.extensions.Extensions.packages.clear()
            com.music.spotui.extensions.Extensions.update { com.music.spotui.extensions.Registry() }
            tempDir.deleteRecursively()
        }
    }
}
