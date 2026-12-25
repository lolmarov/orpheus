package com.music.spotui.ui.screens

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.height
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.EventKind
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.PlaybackDelivery
import com.music.spotui.data.offline.OfflineCollection
import com.music.spotui.data.offline.OfflineCollections
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualRecSection
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.VideoClipItem
import com.music.spotui.ui.theme.AppSans
import com.music.spotui.ui.theme.OrpheusHubColors
import com.music.spotui.ui.theme.OrpheusHubRadii
import com.music.spotui.ui.theme.OrpheusHubSpacing
import com.music.spotui.ui.theme.OrpheusHubTypography
import com.music.spotui.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class HubHomeExploreArtistTest {
    @Test
    fun onlySyntheticSpotifyMixIdsRequireReload() {
        val missing = DualRecCard("sp-release-fallback", "spotify:collection:tracks", "Radar", "", "", ServiceSource.SPOTIFY)
        assertTrue(missing.isMissingSpotifyMix())
        assertTrue(missing.copy(id = "sp-discover-fallback").isMissingSpotifyMix())
        assertFalse(missing.copy(id = "real", uri = "spotify:playlist:real").isMissingSpotifyMix())
        assertFalse(missing.copy(service = ServiceSource.YTM).isMissingSpotifyMix())
    }


    @get:Rule
    val rule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, app)
        app.getSharedPreferences(HOME_STATS_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
    }

    // -------------------------------------------------------------------------
    // 1. OrpheusTheme (§6 Material, Radii, Spacing, Typography & tnum)
    // -------------------------------------------------------------------------

    @Test
    fun orpheusThemeMatchesPlanSection6SurfaceHierarchyRadiiSpacingAndTabularNumerals() {
        assertEquals(Color(0xFF0A090E), OrpheusHubColors.Background)
        assertEquals(Color(0xFF14121B), OrpheusHubColors.Surface)
        assertEquals(Color(0xFF211E28), OrpheusHubColors.SurfaceRaised)
        assertEquals(Color(0xFFFF657E), OrpheusHubColors.Coral)
        assertEquals(Color(0xFFFF9B79), OrpheusHubColors.Peach)
        assertEquals(Color(0xFF101D18), OrpheusHubColors.SpotifyLikedBg)
        assertEquals(Color(0xFF4CDE8E), OrpheusHubColors.SpotifyLikedAccent)
        assertEquals(Color(0xFF23151B), OrpheusHubColors.YtmLikedBg)
        assertEquals(Color(0xFFFF6487), OrpheusHubColors.YtmLikedAccent)
        assertEquals(Color(0xFFF7EEF2), OrpheusHubColors.MixPlayTriangle)

        assertTrue(OrpheusHubRadii.Cover in 8.dp..10.dp)
        assertTrue(OrpheusHubRadii.Action in 12.dp..14.dp)
        assertEquals(13.dp, OrpheusHubRadii.GenreTile)
        assertTrue(OrpheusHubSpacing.HorizontalPadding in 16.dp..20.dp)
        assertTrue(OrpheusHubSpacing.MinTouchTarget >= 48.dp)

        assertEquals("tnum", OrpheusHubTypography.TabularStat.fontFeatureSettings)
        assertEquals("tnum", OrpheusHubTypography.TabularMeta.fontFeatureSettings)
        assertEquals(AppSans, OrpheusHubTypography.SectionTitle.fontFamily)
    }

    // -------------------------------------------------------------------------
    // 2. HubHomeScreen (Bento AI DJ door, Mix B, Compact Home Stats Row)
    // -------------------------------------------------------------------------

    @Test
    fun hubBentoAiDjDoorHasNoSeparatePlayButtonAndMixBAdaptsSubtitleAndCovers() {
        var aiDjClicks = 0
        var mixClicks = 0
        val state = DualHomeState(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyLikedCount = 246,
            ytmLikedCount = 54,
            lastHistoryTrack = DualTrackItem(
                id = "t1",
                uri = "spotify:track:1",
                title = "Midnight City",
                artist = "M83",
                coverUri = "https://img.example/cover-sp.jpg",
                service = ServiceSource.SPOTIFY,
                playUrl = "spotify:track:1",
            ),
            mainRecommendations = listOf(
                DualRecCard("1", "spotify:playlist:1", "Discover", "", "https://img.example/sp1.jpg", ServiceSource.SPOTIFY),
                DualRecCard("2", "ytmusic:playlist:2", "Supermix", "", "https://img.example/yt1.jpg", ServiceSource.YTM),
            ),
        )

        // Deterministic stable pair per session seed, built only from cached liked covers
        val likedSpCovers = listOf(
            "https://img.example/liked-sp-1.jpg",
            "https://img.example/liked-sp-2.jpg",
        )
        val likedYtmCovers = listOf(
            "https://img.example/liked-ytm-1.jpg",
            "https://img.example/liked-ytm-2.jpg",
        )
        val pairA = selectSessionMixCovers(
            state = state,
            sessionSeed = 42L,
            spotifyLikedCovers = likedSpCovers,
            ytmLikedCovers = likedYtmCovers,
        )
        val pairB = selectSessionMixCovers(
            state = state,
            sessionSeed = 42L,
            spotifyLikedCovers = likedSpCovers,
            ytmLikedCovers = likedYtmCovers,
        )
        assertEquals(pairA, pairB)
        assertEquals(2, pairA.size)
        assertEquals(2, pairA.distinct().size)
        assertTrue(pairA[0] in likedSpCovers)
        assertTrue(pairA[1] in likedYtmCovers)
        assertFalse(pairA.any { it == "https://img.example/cover-sp.jpg" })
        assertFalse(pairA.any { it == "https://img.example/sp1.jpg" })

        // Fallback when no liked caches exist
        assertTrue(selectSessionMixCovers(DualHomeState(), sessionSeed = 42L).isEmpty())

        // Service-adapted Mix B subtitle
        assertEquals("Spotify + YouTube Music", likedMixSubtitle(spotifyConnected = true, ytmConnected = true))
        assertEquals("Spotify", likedMixSubtitle(spotifyConnected = true, ytmConnected = false))
        assertEquals("YouTube Music", likedMixSubtitle(spotifyConnected = false, ytmConnected = true))

        rule.setContent {
            MaterialTheme(typography = Typography) {
                HubBentoBlock(
                    state = state,
                    spotifyConnected = true,
                    ytmConnected = true,
                    onSpotifyLiked = {},
                    onYtmLiked = {},
                    onAiDj = { aiDjClicks++ },
                    onHistory = {},
                    onCombinedLikedMix = { mixClicks++ },
                )
            }
        }

        rule.onNodeWithText("ИИ DJ").assertIsDisplayed()
        rule.onNodeWithText("Волна и запросы").assertIsDisplayed()
        // Separate play button must NOT exist on the AI DJ door card or coral circle on Mix B
        assertEquals(0, rule.onAllNodesWithTag("ai_dj_card_play_button").fetchSemanticsNodes().size)
        assertEquals(0, rule.onAllNodesWithTag("mix_coral_circle_play").fetchSemanticsNodes().size)

        rule.onNodeWithTag("hub_ai_dj_door_card").performClick()
        assertEquals(1, aiDjClicks)

        rule.onNodeWithText("Микс любимых").assertIsDisplayed()
        rule.onNodeWithText("Spotify + YouTube Music").assertIsDisplayed()
        rule.onNodeWithTag("hub_mix_b_card").performClick()
        assertEquals(1, mixClicks)
    }

    @Test
    fun compactHomeStatsRowHidesWhenEmptyOrPrefDisabledAndShowsSevenDayDurationWhenEnabled() {
        val today = LocalDate.of(2026, 12, 13)
        val events = listOf(
            ListeningEvent(
                eventId = "e1",
                profileId = "default",
                kind = EventKind.MUSIC,
                trackKey = "spotify:track:1",
                title = "Midnight City",
                artist = "M83",
                catalog = ListeningCatalog.SPOTIFY,
                delivery = PlaybackDelivery.ONLINE,
                startedAtMs = 1_700_000_000_000L,
                endedAtMs = 1_700_000_000_000L + 650L * 60_000L,
                localDate = today.toString(),
                startHour = 18,
                playedMs = 650L * 60_000L, // 10 ч 50 мин
            ),
        )

        // Default pref is true
        assertTrue(isHomeStatsRowEnabled(app))
        // Empty history produces null summary -> row hidden
        assertNull(computeHomeStatsSummary(emptyList(), today = today))

        val summary = computeHomeStatsSummary(events, today = today)
        assertNotNull(summary)
        assertEquals("10 ч 50 мин за 7 дней", summary!!.subtitle)
        assertEquals(7, summary.dailyBarFractions.size)
        // No listening on a day => neutral mark, never a fabricated bar.
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f, 0f, 1f), summary.dailyBarFractions)
        assertEquals(listOf(0L, 0L, 0L, 0L, 0L, 0L, 650L), summary.dailyMinutes)

        // Pref toggle off hides the row completely
        app.getSharedPreferences(HOME_STATS_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(HOME_STATS_SHOW_KEY, false)
            .commit()
        assertFalse(isHomeStatsRowEnabled(app))

        var recapClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                HubHomeStatsRow(
                    summary = summary,
                    onClick = { recapClicks++ },
                )
            }
        }
        rule.onNodeWithText("Моя неделя").assertIsDisplayed()
        rule.onNodeWithText("10 ч 50 мин за 7 дней").assertIsDisplayed()
        assertEquals(1, rule.onAllNodesWithTag("hub_week_day_0_empty", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(1, rule.onAllNodesWithTag("hub_week_day_6", useUnmergedTree = true).fetchSemanticsNodes().size)
        rule.onNodeWithTag("hub_home_stats_row").performClick()
        assertEquals(1, recapClicks)
    }

    // -------------------------------------------------------------------------
    // 3. HubExploreScreen (Genres Variant A, daily 6, All Categories + search)
    // -------------------------------------------------------------------------

    @Test
    fun homeStatsEntryStillOpensWhileSummaryIsUnavailable() {
        var opened = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                HubHomeStatsRow(summary = null, onClick = { opened++ })
            }
        }
        rule.onNodeWithText("Статистика").assertIsDisplayed()
        rule.onNodeWithTag("hub_home_stats_row").performClick()
        assertEquals(1, opened)
    }

    @Test
    fun genresVariantAMapsKnownGlyphsAndUnknownFallbackAndDropsGlyphOnLargeFontScale() {
        val elec = resolveGenreVisual("Электроника")
        assertEquals(GenreGlyphKind.EQUALIZER, elec.glyphKind)
        assertEquals(Color(0xFF33205A), elec.background)
        assertEquals(Color(0xFFC197FF), elec.accent)

        val indie = resolveGenreVisual("Инди-рок")
        assertEquals(GenreGlyphKind.GUITAR, indie.glyphKind)
        assertEquals(Color(0xFF123D34), indie.background)

        val unknown1 = resolveGenreVisual("Редкий экспериментальный поджанр")
        val unknown2 = resolveGenreVisual("Редкий экспериментальный поджанр")
        assertEquals(GenreGlyphKind.CALM_WAVES, unknown1.glyphKind)
        assertEquals(unknown1.background, unknown2.background)
        assertEquals(unknown1.accent, unknown2.accent)

        // Action label hides count on partial catalog
        assertEquals("Все 18 ›", allCategoriesActionLabel(totalCount = 18, isPartialCatalog = false))
        assertEquals("Все ›", allCategoriesActionLabel(totalCount = 9, isPartialCatalog = true))
        assertEquals("Все ›", allCategoriesActionLabel(totalCount = 0, isPartialCatalog = false))

        // Large fontScale >= 1.3f drops decorative glyph
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 2f, fontScale = 1.4f)) {
                MaterialTheme(typography = Typography) {
                    MoodGenreCard(
                        mood = MoodItem("Электроника и длинное название", 0xFF33205AL, "electronic"),
                        onClick = {},
                    )
                }
            }
        }
        rule.onNodeWithText("Электроника и длинное название").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("genre_tile_glyph").fetchSemanticsNodes().size)
    }

    @Test
    fun moodGenreCardKeepsElektronikaSingleLineAt360dpAnd320dpAndChartsHeaderStacksAt320dp() {
        rule.setContent {
            MaterialTheme(typography = Typography) {
                Column {
                    // 360dp viewport -> 2 columns with 20dp side padding & 10dp gap = 155dp tile
                    Box(modifier = Modifier.width(155.dp)) {
                        MoodGenreCard(
                            mood = MoodItem("Электроника", 0xFF33205AL, "electronic"),
                            onClick = {},
                        )
                    }
                    // 320dp viewport -> 2 columns with 20dp side padding & 10dp gap = 135dp tile
                    Box(modifier = Modifier.width(135.dp)) {
                        MoodGenreCard(
                            mood = MoodItem("Электроника ", 0xFF33205AL, "electronic"),
                            onClick = {},
                        )
                    }
                    Box(modifier = Modifier.width(320.dp)) {
                        ChartsHeaderRow(selected = ServiceSource.SPOTIFY, onSelect = {})
                    }
                    Box(modifier = Modifier.width(360.dp)) {
                        ChartsHeaderRow(selected = ServiceSource.SPOTIFY, onSelect = {})
                    }
                }
            }
        }
        val b360 = rule.onNodeWithText("Электроника", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Expected single-line height <= 24dp at 360dp, got ${b360.height}", b360.height <= 24.dp)

        val b320 = rule.onNodeWithText("Электроника ", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Expected single-line height <= 24dp at 320dp, got ${b320.height}", b320.height <= 24.dp)

        rule.onNodeWithTag("charts_header_stacked").assertIsDisplayed()
        rule.onNodeWithTag("charts_header_inline").assertIsDisplayed()
    }

    @Test
    fun allCategoriesSearchSheetFiltersDeduplicatedCatalogAndTriggersSelection() {
        val catalog = listOf(
            MoodItem("Электроника", 0xFF33205AL, "electronic"),
            MoodItem("Инди-рок", 0xFF123D34L, "indie rock"),
            MoodItem("Рок", 0xFF123D34L, "rock"),
            MoodItem("Синтвейв", 0xFF541E39L, "synthwave"),
        )
        assertEquals(2, filterAllCategories(catalog, "рок").size)
        assertEquals(listOf("Синтвейв"), filterAllCategories(catalog, "синт").map { it.title })

        var picked: MoodItem? = null
        rule.setContent {
            MaterialTheme(typography = Typography) {
                HubAllCategoriesView(
                    categories = catalog,
                    isPartialCatalog = false,
                    onBack = {},
                    onSelectCategory = { picked = it },
                )
            }
        }
        rule.onNodeWithText("Все категории").assertIsDisplayed()
        rule.onNodeWithTag("all_categories_search_input").performTextInput("Синт")
        rule.onNodeWithText("Синтвейв").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithText("Электроника").fetchSemanticsNodes().size)
        rule.onNodeWithText("Синтвейв").performClick()
        assertEquals("Синтвейв", picked?.title)
    }

    // -------------------------------------------------------------------------
    // 4. CategoryScreen (Switcher only when both, fallback label, error vs empty)
    // -------------------------------------------------------------------------

    @Test
    fun categoryCatalogShowsSwitcherOnlyWhenBothServicesPresentAndLabelsFallbackSearch() {
        val spSection = DualRecSection(
            id = "sp-curated-1",
            title = "Электроника Spotify",
            service = ServiceSource.SPOTIFY,
            cards = listOf(DualRecCard("sp1", "spotify:playlist:1", "Electro Mix", "", "", ServiceSource.SPOTIFY)),
        )
        val ytFallbackSection = DualRecSection(
            id = "yt-cat-search-электроника",
            title = "Подборки YouTube Music",
            service = ServiceSource.YTM,
            cards = listOf(DualRecCard("yt1", "ytmusic:playlist:1", "Synth Mix", "", "", ServiceSource.YTM)),
        )

        assertTrue(isFallbackSearchSection(ytFallbackSection))
        assertFalse(isFallbackSearchSection(spSection))

        val bothUi = resolveCategoryCatalogUi(
            sections = listOf(spSection, ytFallbackSection),
            selectedService = null,
            loading = false,
            hasConnectedService = true,
            isOffline = false,
            hadError = false,
        )
        assertTrue(bothUi.showServiceSwitcher)
        assertEquals(CategoryLoadKind.CONTENT, bothUi.kind)

        val singleUi = resolveCategoryCatalogUi(
            sections = listOf(spSection),
            selectedService = null,
            loading = false,
            hasConnectedService = true,
            isOffline = false,
            hadError = false,
        )
        assertFalse(singleUi.showServiceSwitcher)

        val errorUi = resolveCategoryCatalogUi(
            sections = emptyList(),
            selectedService = null,
            loading = false,
            hasConnectedService = true,
            isOffline = true,
            hadError = true,
        )
        assertEquals(CategoryLoadKind.ERROR, errorUi.kind)

        val emptyUi = resolveCategoryCatalogUi(
            sections = emptyList(),
            selectedService = null,
            loading = false,
            hasConnectedService = true,
            isOffline = false,
            hadError = false,
        )
        assertEquals(CategoryLoadKind.EMPTY, emptyUi.kind)

        // Verify fallback label renders in Compose UI
        rule.setContent {
            MaterialTheme(typography = Typography) {
                Column {
                    CategoryServiceSwitcher(
                        selected = null,
                        onSelect = {},
                    )
                    CategoryFallbackBadge(section = ytFallbackSection)
                }
            }
        }
        rule.onNodeWithText("Все").assertIsDisplayed()
        rule.onNodeWithText("Spotify").assertIsDisplayed()
        rule.onNodeWithText("YT Music").assertIsDisplayed()
        rule.onNodeWithText("Плейлисты по запросу").assertIsDisplayed()
    }

    // -------------------------------------------------------------------------
    // 5. ArtistScreen (New Releases merge + sort, anti-homonym, YTM visibility)
    // -------------------------------------------------------------------------

    @Test
    fun artistReleasesSortByActualDateMergeCrossServiceAndBlockHomonymArtists() {
        val spReleases = listOf(
            AlbumsModel(1, "M83", "sp-cover-1", "Hurry Up, We're Dreaming", "2011-10-18", "album", "sp_huwd"),
            AlbumsModel(2, "M83", "sp-cover-2", "Fantasy", "2023-03-17", "album", "sp_fantasy"),
            AlbumsModel(3, "M83", "sp-cover-3", "Oceans Niagara", "2023-01-10", "single", "sp_oceans"),
        )
        val ytReleases = listOf(
            AlbumsModel(10, "M83", "yt-cover-2", "Fantasy (Deluxe)", "2023-03-17", "album", "ytmusic:album:yt_fantasy"),
            AlbumsModel(11, "M83", "yt-cover-4", "Oceans Niagara", "2023-01-10", "single", "ytmusic:album:yt_oceans"),
            AlbumsModel(12, "M83", "yt-cover-5", "Earth to Sea", "2023-06-01", "single", "ytmusic:album:yt_earth"),
        )

        assertTrue(
            isLikelySameArtist(
                primaryName = "M83",
                primaryReleases = spReleases,
                primaryTrackTitles = listOf("Midnight City"),
                candidateName = "M83",
                candidateReleases = ytReleases,
                candidateTrackTitles = listOf("Midnight City", "Outro"),
            ),
        )

        // Homonym artist with completely unrelated discography MUST NOT be merged
        val homonymReleases = listOf(
            AlbumsModel(99, "M83", "other-cover", "Unrelated Industrial Album", "2024-01-01", "album", "ytmusic:album:homonym"),
        )
        assertFalse(
            isLikelySameArtist(
                primaryName = "M83",
                primaryReleases = spReleases,
                primaryTrackTitles = listOf("Midnight City"),
                candidateName = "M83",
                candidateReleases = homonymReleases,
                candidateTrackTitles = listOf("Completely Different Song"),
            ),
        )

        val merged = mergeAndSortArtistReleases(
            spotifyReleases = spReleases,
            ytmReleases = ytReleases,
            sameArtistConfirmed = true,
            primaryService = ServiceSource.SPOTIFY,
        )
        // Sorted strictly by actual release date descending: 2023-06-01, 2023-03-17, 2023-01-10, 2011-10-18
        assertEquals(
            listOf("Earth to Sea", "Fantasy", "Oceans Niagara", "Hurry Up, We're Dreaming"),
            merged.map { it.title },
        )
        // Merged single row has combined subtitle without version picker
        val fantasy = merged.first { it.title == "Fantasy" }
        assertEquals("Альбом · Spotify и YT Music", fantasy.subtitle)
        assertEquals(setOf(ServiceSource.SPOTIFY, ServiceSource.YTM), fantasy.services)

        val oceans = merged.first { it.title == "Oceans Niagara" }
        assertEquals("Сингл · Spotify и YT Music", oceans.subtitle)

        // When homonym is NOT confirmed, cross-service releases are excluded
        val unmerged = mergeAndSortArtistReleases(
            spotifyReleases = spReleases,
            ytmReleases = homonymReleases,
            sameArtistConfirmed = false,
            primaryService = ServiceSource.SPOTIFY,
        )
        assertFalse(unmerged.any { it.title == "Unrelated Industrial Album" })
    }

    @Test
    fun artistYtmCapabilitiesHideSpotifyTopBadgeExposeYtmSubscribeAndFilterClips() {
        val ytmCaps = ArtistActionCapabilities.resolve(
            isYtm = true,
            spotifyConnected = true,
            ytmConnected = true,
        )
        assertFalse(ytmCaps.canShowSpotifyTopBadge)
        assertTrue(ytmCaps.canUseYtmSubscribeStatus)
        assertTrue(ytmCaps.canLoadYtmLikedTracks)

        val spCaps = ArtistActionCapabilities.resolve(
            isYtm = false,
            spotifyConnected = true,
            ytmConnected = true,
        )
        assertTrue(spCaps.canShowSpotifyTopBadge)
        assertTrue(spCaps.canFollowSpotify)

        // YTM liked tracks filter matches artist without pulling unrelated artists
        val ytmLiked = listOf(
            SongsModel(1, "Midnight City", "HUWD", "M83", "", "ytmusic:track:v1"),
            SongsModel(2, "Instant Crush", "RAM", "Daft Punk", "", "ytmusic:track:v2"),
        )
        val matched = filterYtmLikedTracksByArtist(ytmLiked, artistName = "M83")
        assertEquals(listOf("Midnight City"), matched.map { it.title })

        // Official clips & live performances filter
        val rawVideos = listOf(
            VideoClipItem("v1", "M83 - Midnight City (Official Video)", "M83", "https://img/1.jpg", "4:04"),
            VideoClipItem("v2", "Midnight City (Live at Coachella)", "M83", "https://img/2.jpg", "5:18"),
            VideoClipItem("v3", "Unrelated Artist Video", "Someone Else", "https://img/3.jpg", "3:10"),
        )
        val clips = filterArtistClips("M83", rawVideos)
        assertEquals(2, clips.size)
        assertEquals("YT Music · Официальный клип", clips[0].badgeSubtitle)
        assertEquals("YT Music · Выступление", clips[1].badgeSubtitle)
    }

    @Test
    fun homeStatsSummaryRespectsProfileIdAndBentoHidesFalseDownloadedBadgeOnZeroFiles() {
        val today = LocalDate.of(2026, 12, 13)
        val otherProfileEvents = listOf(
            ListeningEvent(
                eventId = "other-1",
                profileId = "profile-other",
                kind = EventKind.MUSIC,
                trackKey = "spotify:track:1",
                title = "Midnight City",
                artist = "M83",
                catalog = ListeningCatalog.SPOTIFY,
                delivery = PlaybackDelivery.ONLINE,
                startedAtMs = 1_700_000_000_000L,
                endedAtMs = 1_700_000_000_000L + 120L * 60_000L,
                localDate = today.toString(),
                startHour = 18,
                playedMs = 120L * 60_000L,
            ),
        )
        assertNull(computeHomeStatsSummary(otherProfileEvents, today = today, profileId = "profile-active"))
        assertNotNull(computeHomeStatsSummary(otherProfileEvents, today = today, profileId = "profile-other"))
        val yt = otherProfileEvents.single().copy(
            catalog = com.music.spotui.data.local.ListeningCatalog.YTM,
            serviceOwnerKey = "ytm_channel_current",
        )
        assertEquals(120L, computeHomeStatsSummary(
            listOf(yt), today, "profile-active", "ytm_channel_current",
        )?.totalMinutes)
        assertNull(computeHomeStatsSummary(listOf(yt), today, "profile-active", "ytm_channel_other"))

        OfflineCollections.resetForTests()
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "spotify:collection:tracks",
                type = "liked",
                name = "Любимые треки",
                trackIds = setOf("sp_missing_1", "sp_missing_2"),
                syncedAt = 1L,
                completeSnapshot = true,
            ),
        )
        OfflineCollections.seedCollectionForTests(
            OfflineCollection(
                uri = "ytmusic:collection:liked",
                type = "liked",
                name = "Любимые треки",
                trackIds = setOf("ytm:missing_1"),
                syncedAt = 1L,
                completeSnapshot = true,
            ),
        )
        try {
            rule.setContent {
                MaterialTheme(typography = Typography) {
                    HubBentoBlock(
                        state = DualHomeState(spotifyConnected = true, ytmConnected = true),
                        spotifyConnected = true,
                        ytmConnected = true,
                        onSpotifyLiked = {},
                        onYtmLiked = {},
                        onAiDj = {},
                        onHistory = {},
                    )
                }
            }
            val desc = app.getString(R.string.download_badge_downloaded_content_description)
            assertEquals(0, rule.onAllNodesWithContentDescription(desc).fetchSemanticsNodes().size)
        } finally {
            OfflineCollections.resetForTests()
        }
    }

    @Test
    fun chartsCardBoxShowsEmptyStateWhenSelectedServiceHasNoMatchingCharts() {
        val ytmOnlyCharts = listOf(
            ChartTrack(
                rank = 1,
                track = DualTrackItem(
                    id = "yt1",
                    uri = "ytmusic:track:yt1",
                    title = "YTM Hit",
                    artist = "YTM Artist",
                    service = ServiceSource.YTM,
                    playUrl = "ytmusic:track:yt1",
                ),
            ),
        )
        rule.setContent {
            MaterialTheme(typography = Typography) {
                ChartsCardBox(
                    charts = ytmOnlyCharts,
                    service = ServiceSource.SPOTIFY,
                    connected = true,
                    loading = false,
                    onConnect = {},
                    onRetry = {},
                    onPlay = {},
                    onTrackMenu = {},
                )
            }
        }
        rule.onNodeWithText("Чарты сейчас недоступны").assertIsDisplayed()
    }
}
