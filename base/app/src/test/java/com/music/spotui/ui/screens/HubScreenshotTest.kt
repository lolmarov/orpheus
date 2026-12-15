package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.github.takahirom.roborazzi.captureRoboImage
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.HubLibraryFacets
import com.music.spotui.data.local.HubLibraryItem
import com.music.spotui.data.local.HubLibraryKind
import com.music.spotui.data.local.HubLibrarySort
import com.music.spotui.data.local.HubLibrarySortEngine
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.repository.ChartTrack
import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.HubHomeMood
import com.music.spotui.data.repository.MoodItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.components.ContextHeaderActions
import com.music.spotui.ui.components.ContextHeaderState
import com.music.spotui.ui.components.HubCinemaPlaylistHeader
import com.music.spotui.ui.theme.Montserrat
import com.music.spotui.ui.theme.OrpheusColors
import com.music.spotui.ui.theme.OrpheusLyreMark
import com.music.spotui.ui.theme.Typography
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Real Jetpack Compose phone screenshots rendered via Roborazzi at 390x844 dp.
 * Run with: `./gradlew :app:testDebugUnitTest --tests '*HubScreenshotTest*'`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class HubScreenshotTest {
    @get:Rule val rule = createComposeRule()

    @Before
    fun setUp() {
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, RuntimeEnvironment.getApplication())
    }

    private fun shoot(name: String, content: @Composable () -> Unit) {
        rule.mainClock.autoAdvance = false
        rule.setContent {
            androidx.compose.material3.MaterialTheme(typography = Typography) {
                androidx.compose.material3.ProvideTextStyle(
                    value = androidx.compose.material3.LocalTextStyle.current.copy(
                        fontFamily = Montserrat,
                        letterSpacing = (-0.2).sp,
                    ),
                    content = content,
                )
            }
        }
        rule.mainClock.advanceTimeBy(500)
        rule.onRoot().captureRoboImage("build/outputs/roborazzi/hub-$name.png")
    }

    @Test
    fun home040() = shoot("home-040") {
        val state = DualHomeState(
            spotifyConnected = true,
            ytmConnected = true,
            spotifyLikedCount = 246,
            ytmLikedCount = 100,
            lastHistoryTrack = DualTrackItem(
                id = "t1", uri = "ytm:1", title = "Make It Bun Dem", artist = "Skrillex",
                service = ServiceSource.YTM, playUrl = "",
            ),
        )
        val recs = listOf(
            DualRecCard("1", "ytmusic:playlist:1", "Мой супермикс", "", "", ServiceSource.YTM, fallbackColorArgb = 0xFF5A1D36),
            DualRecCard("2", "ytmusic:playlist:2", "Рекомендации для вас", "", "", ServiceSource.YTM, fallbackColorArgb = 0xFF28204A),
            DualRecCard("3", "spotify:playlist:3", "Открытия недели", "", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF153B2B),
            DualRecCard("4", "spotify:playlist:4", "Радар новинок", "", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF1E3356),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background)
                .padding(top = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                OrpheusLyreMark(modifier = Modifier.size(26.dp), strokeWidth = 34f)
                Spacer(Modifier.width(8.dp))
                Text("Orpheus", color = OrpheusColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusColors.SurfaceRaised),
                ) {
                    Text("M", color = OrpheusColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            HubHomeMoodChipsRow(selected = HubHomeMood.ALL, onSelect = {})
            HubBentoBlock(
                state = state,
                spotifyConnected = true,
                ytmConnected = true,
                onSpotifyLiked = {},
                onYtmLiked = {},
                onAiDj = {},
                onHistory = {},
                onCombinedLikedMix = {},
            )
            Spacer(Modifier.height(14.dp))
            SectionHeaderRow(title = "Главные рекомендации", actionLabel = null, onAction = {})
            Spacer(Modifier.height(8.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                recs.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        pair.forEach { card ->
                            HubRecCardTile(card = card, modifier = Modifier.weight(1f), onClick = {})
                        }
                    }
                }
            }
        }
    }

    @Test
    fun explore040() = shoot("explore-040") {
        val releases = listOf(
            DualRecCard("r1", "spotify:album:1", "HIT ME HARD", "Billie Eilish", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF1E3356),
            DualRecCard("r2", "ytmusic:album:2", "GNX", "Kendrick Lamar", "", ServiceSource.YTM, fallbackColorArgb = 0xFF3A1D2E),
            DualRecCard("r3", "spotify:album:3", "Hurry Up", "The Weeknd", "", ServiceSource.SPOTIFY, fallbackColorArgb = 0xFF3D2817),
        )
        val moods = listOf(
            MoodItem("Электроника", 0xFF7C3AED, "electronic"),
            MoodItem("Инди-рок", 0xFF059669, "indie"),
            MoodItem("Лоу-фай", 0xFF2563EB, "lofi"),
            MoodItem("Синтвейв", 0xFFDB2777, "synthwave"),
        )
        val charts = listOf(
            ChartTrack(1, DualTrackItem("c1", "sp:1", "Midnight City", "M83", service = ServiceSource.SPOTIFY, playUrl = "")),
            ChartTrack(2, DualTrackItem("c2", "sp:2", "Instant Crush", "Daft Punk, Julian Casablancas", service = ServiceSource.SPOTIFY, playUrl = "")),
            ChartTrack(3, DualTrackItem("c3", "sp:3", "Phantom Liberty", "Dawid Podsiadło", service = ServiceSource.SPOTIFY, playUrl = "")),
            ChartTrack(4, DualTrackItem("c4", "sp:4", "Faint", "Linkin Park", service = ServiceSource.SPOTIFY, playUrl = "")),
            ChartTrack(5, DualTrackItem("c5", "sp:5", "AIZO", "King Gnu", service = ServiceSource.SPOTIFY, playUrl = "")),
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background)
                .padding(top = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            ) {
                Text("Обзор", color = OrpheusColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusColors.SurfaceRaised),
                ) {
                    Text("M", color = OrpheusColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            SectionHeaderRow(title = "Новые релизы", actionLabel = "Все ›", onAction = {})
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            ) {
                releases.forEach { card ->
                    Column(modifier = Modifier.weight(1f)) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(106.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color(card.fallbackColorArgb)),
                        )
                        Spacer(Modifier.height(5.dp))
                        Text(card.title, color = OrpheusColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(card.subtitle, color = OrpheusColors.TextSecondary, fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                Text("Чарты сейчас", color = OrpheusColors.TextPrimary, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                ChartsServiceSwitch(selected = ServiceSource.SPOTIFY, onSelect = {})
            }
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
            Spacer(Modifier.height(12.dp))
            SectionHeaderRow(title = "Настроения и жанры", actionLabel = "Все ›", onAction = {})
            Spacer(Modifier.height(8.dp))
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(horizontal = 20.dp),
            ) {
                moods.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                        pair.forEach { mood ->
                            MoodGenreCard(mood = mood, modifier = Modifier.weight(1f), onClick = {})
                        }
                    }
                }
            }
        }
    }

    @Test
    fun library040() = shoot("library-040") {
        val sampleItems = listOf(
            HubLibraryItem("sp-liked", "spotify:collection:tracks", "Любимые треки", "Spotify", "", ServiceSource.SPOTIFY, isPlaylist = true, isPinnedLiked = true, isDownloaded = true, downloadedCount = 246, totalCount = 246),
            HubLibraryItem("yt-liked", "ytmusic:collection:liked", "Любимые треки", "YT Music", "", ServiceSource.YTM, isPlaylist = true, isPinnedLiked = true, isDownloaded = false, downloadedCount = 34, totalCount = 100),
            HubLibraryItem("pl1", "ytmusic:playlist:1", "Мой супермикс", "Плейлист", "", ServiceSource.YTM, isPlaylist = true, downloadedCount = 2, totalCount = 6),
            HubLibraryItem("pl2", "spotify:playlist:2", "Открытия недели", "Плейлист", "", ServiceSource.SPOTIFY, isPlaylist = true, isDownloaded = true, downloadedCount = 30, totalCount = 30),
            HubLibraryItem("al1", "spotify:album:3", "Random Access Memories", "Daft Punk", "", ServiceSource.SPOTIFY, isPlaylist = false, isDownloaded = true, downloadedCount = 13, totalCount = 13, kind = HubLibraryKind.ALBUM),
            HubLibraryItem("ar1", "ytmusic:artist:4", "M83", "Исполнитель", "", ServiceSource.YTM, isPlaylist = false, kind = HubLibraryKind.ARTIST),
        )
        val visibleItems = HubLibrarySortEngine.arrange(
            items = sampleItems,
            facets = HubLibraryFacets(service = ServiceSource.SPOTIFY, kind = HubLibraryKind.PLAYLIST),
            sort = HubLibrarySort.RECENT,
        )
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(OrpheusColors.Background)
                .padding(top = 18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            ) {
                Text("Медиатека", color = OrpheusColors.TextPrimary, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Icon(Icons.Default.Search, null, tint = OrpheusColors.TextPrimary, modifier = Modifier.padding(end = 14.dp).size(22.dp))
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(34.dp).clip(CircleShape).background(OrpheusColors.SurfaceRaised)) {
                    Text("M", color = OrpheusColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 10.dp),
            ) {
                HubLibFacetPill("Скачанное", active = false, showCheckWhenActive = true, showDropdownArrow = false) {}
                HubLibFacetPill(
                    label = "Spotify",
                    active = true,
                    showCheckWhenActive = false,
                    showDropdownArrow = true,
                    activeBg = OrpheusColors.SpotifyBrand,
                    activeFg = Color(0xFF071A0E),
                ) {}
                HubLibFacetPill("Плейлисты", active = true, showCheckWhenActive = false, showDropdownArrow = true) {}
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                Icon(Icons.Default.SwapVert, null, tint = OrpheusColors.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("Недавние", color = OrpheusColors.TextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Default.KeyboardArrowDown, null, tint = OrpheusColors.TextSecondary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.weight(1f))
                Text("Сбросить", color = OrpheusColors.AccentCoral, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.width(10.dp))
                Text("Найдено ${visibleItems.size}", color = OrpheusColors.TextSecondary, fontSize = 12.sp)
            }
            Spacer(Modifier.height(6.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(OrpheusColors.SurfaceElevated)
                    .border(1.dp, OrpheusColors.AccentCoral.copy(alpha = 0.28f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OrpheusLyreMark(modifier = Modifier.size(18.dp), strokeWidth = 34f)
                    Column {
                        Text("Общий микс любимых", color = OrpheusColors.TextPrimary, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
                        Text("Spotify + YT Music в одной очереди", color = OrpheusColors.TextSecondary, fontSize = 11.5.sp)
                    }
                }
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(30.dp).clip(CircleShape).background(OrpheusColors.AccentCoral)) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color(0xFF200913), modifier = Modifier.size(18.dp))
                }
            }
            visibleItems.forEach { item ->
                HubLibraryRow(item = item, onClick = {})
            }
        }
    }

    @Test
    fun playlistHeader040() = shoot("playlist-040") {
        val songs = List(6) { i ->
            SongsModel(i, "Track ${i + 1}", "Album", "Artist", "", "ytmusic:track:t$i", durationMs = 200_000)
        }
        val page = ContextPageModel(
            uri = "ytmusic:playlist:PL1",
            type = "playlist",
            name = "Мой супермикс",
            coverUri = "",
            ownerName = "@МаркГромов-ъ7к",
            tracks = songs,
        )
        val state = ContextHeaderState.build(
            page = page,
            appMode = AppMode.HUB,
            visibleTrackCount = 6,
            isTrackDownloaded = { it.id < 2 },
            tint = Color(0xFF8B1D3B),
        )
        Column(modifier = Modifier.fillMaxSize().background(OrpheusColors.Background)) {
            HubCinemaPlaylistHeader(state = state, actions = ContextHeaderActions())
        }
    }
}
