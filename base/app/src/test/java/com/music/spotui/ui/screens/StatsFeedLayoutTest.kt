package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import com.music.spotui.data.local.GenreSource
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.ui.theme.Typography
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
class StatsFeedLayoutTest {

    @get:Rule
    val rule = createComposeRule()

    private val today = LocalDate.of(2026, 12, 13)

    @Before
    fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        val field = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        field.isAccessible = true
        field.set(com.music.spotui.di.Graph, app)
        ListenHistory.privateSession = false
    }

    private fun event(
        id: String,
        day: String,
        hour: Int,
        minutes: Long,
        title: String,
        artist: String,
        album: String = "Album",
        genre: String = "",
    ): ListeningEvent {
        val startMs = LocalDate.parse(day).atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val playedMs = minutes * 60_000L
        return ListeningEvent(
            eventId = id,
            profileId = "user-1",
            trackKey = "spotify:track:$id",
            title = title,
            artist = artist,
            album = album,
            catalog = ListeningCatalog.SPOTIFY,
            startedAtMs = startMs,
            endedAtMs = startMs + playedMs,
            localDate = day,
            startHour = hour,
            zoneId = "UTC",
            durationMs = playedMs,
            playedMs = playedMs,
            completed90 = true,
            genre = genre,
            genreSource = if (genre.isNotBlank()) GenreSource.TRACK_METADATA else GenreSource.NONE,
        )
    }

    private fun render(report: com.music.spotui.data.local.ListeningReport) {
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
    }

    @Test
    fun artistsAndTracksAreSeparateVisibleBlocksWithoutAlbumsOrDiscoveries() {
        val report = ListeningAnalytics.buildReport(
            events = listOf(
                event("e1", "2026-12-13", 21, 30, "Track 1", "Artist 1", "Album 1", "Синт-поп"),
                event("e2", "2026-12-12", 22, 20, "Track 2", "Artist 2", "Album 2"),
                event("e3", "2026-12-11", 20, 10, "Track 3", "Artist 3", "Album 3"),
                event("e4", "2026-12-10", 19, 5, "Track 4", "Artist 4", "Album 4"),
            ),
            period = StatsPeriod.Last7Days,
            today = today,
            profileId = "user-1",
        )
        render(report)

        rule.onNodeWithText("Самый активный день").assertIsDisplayed()
        rule.onNodeWithText("Любимое время").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Жанры"))
        rule.onNodeWithText("Синт-поп").assertIsDisplayed()
        rule.onNodeWithText("Без жанра").assertDoesNotExist()
        rule.onNodeWithText("Жанры указаны для 46% прослушанного времени").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Топ исполнителей"))
        rule.onNodeWithText("Топ исполнителей").assertIsDisplayed()
        rule.onAllNodesWithText("Artist 1")[0].assertIsDisplayed()
        rule.onNodeWithText("Артисты").assertDoesNotExist()
        rule.onNodeWithText("Альбомы").assertDoesNotExist()
        rule.onNodeWithText("Новые для вас артисты").assertDoesNotExist()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Топ треков"))
        rule.onNodeWithText("Топ треков").assertIsDisplayed()
        rule.onNodeWithText("Track 1").assertIsDisplayed()

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Любимое время"))
        rule.onNodeWithText("Любимое время").assertIsDisplayed()
        rule.onNode(
            hasText("21:00 – 22:00") and hasAnyAncestor(hasTestTag("stats_peak_hour")),
        ).assertIsDisplayed()
        rule.onNode(
            hasText("30 мин") and hasAnyAncestor(hasTestTag("stats_peak_hour")),
        ).assertIsDisplayed()
        rule.onNode(
            hasText("13 дек") and hasAnyAncestor(hasTestTag("stats_peak_day")),
        ).assertIsDisplayed()
        rule.onNode(
            hasText("30 мин") and hasAnyAncestor(hasTestTag("stats_peak_day")),
        ).assertIsDisplayed()
    }

    @Test
    fun missingGenresExplainsThatTrackGenreLabelsAreNeeded() {
        val report = ListeningAnalytics.buildReport(
            events = listOf(
                event("u1", "2026-12-13", 21, 10, "Track A", "Artist A"),
            ),
            period = StatsPeriod.Last7Days,
            today = today,
            profileId = "user-1",
        )
        render(report)

        rule.onNode(hasScrollAction()).performScrollToNode(hasText("Жанры"))
        rule.onNodeWithText("Жанры").assertIsDisplayed()
        rule.onNodeWithText("У прослушанных треков пока нет данных о жанре").assertIsDisplayed()
        rule.onNodeWithText("Без жанра").assertDoesNotExist()
    }
}
