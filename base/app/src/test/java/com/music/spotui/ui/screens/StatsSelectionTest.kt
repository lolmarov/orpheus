package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.data.local.ListeningAnalytics
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.StatsPeriod
import com.music.spotui.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Regression coverage for drilling an annual month down into [StatsPeriod.CustomRange]
 * and climbing back to the year, driven entirely by the existing single-feed stats UI.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class StatsSelectionTest {
    @org.junit.Before
    fun bindApplication() {
        val field = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        field.isAccessible = true
        field.set(com.music.spotui.di.Graph, org.robolectric.RuntimeEnvironment.getApplication())
    }

    @get:Rule
    val rule = createComposeRule()

    private val today = LocalDate.of(2026, 12, 13)

    private fun event(id: String, day: String, minutes: Long, title: String, artist: String): ListeningEvent {
        val startMs = LocalDate.parse(day).atTime(21, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val playedMs = minutes * 60_000L
        return ListeningEvent(
            eventId = id,
            profileId = "user-1",
            trackKey = "spotify:track:$id",
            title = title,
            artist = artist,
            catalog = ListeningCatalog.SPOTIFY,
            startedAtMs = startMs,
            endedAtMs = startMs + playedMs,
            localDate = day,
            startHour = 21,
            zoneId = "UTC",
            durationMs = playedMs,
            playedMs = playedMs,
            completed90 = true,
        )
    }

    private fun events(): List<ListeningEvent> = listOf(
        event("dec", "2026-12-10", 30, "December Track", "Artist A"),
        event("nov", "2026-11-10", 20, "November Track", "Artist A"),
        event("may", "2024-05-10", 60, "May Track", "Artist B"),
    )

    /** Renders the feed and returns a reader for the historically selected period. */
    private fun render(initialPeriod: StatsPeriod): () -> StatsPeriod {
        val period = mutableStateOf(initialPeriod)
        rule.setContent {
            val report = ListeningAnalytics.buildReport(events(), period.value, today, "user-1")
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = period.value,
                    today = today,
                    onSelectPeriod = { period.value = it },
                    onBack = {},
                )
            }
        }
        return { period.value }
    }

    @Test
    fun annualMonthOpensCustomRangeAndBackReturnsToCurrentYear() {
        val period = render(StatsPeriod.YearToDate)

        rule.onNodeWithText("Показать за декабрь").assertIsDisplayed().performClick()
        rule.waitForIdle()

        assertEquals(
            StatsPeriod.CustomRange(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 31)),
            period(),
        )

        rule.onNodeWithText("Назад к году").assertIsDisplayed().performClick()
        rule.waitForIdle()

        assertEquals(StatsPeriod.YearToDate, period())
        rule.onNodeWithText("Показать за декабрь").assertIsDisplayed()
    }

    @Test
    fun archivedYearMonthDrillsDownAndReturnsToThatYearArchive() {
        val period = render(StatsPeriod.PastYear(2024))

        rule.onNodeWithText("Показать за май").assertIsDisplayed().performClick()
        rule.waitForIdle()

        assertEquals(
            StatsPeriod.CustomRange(LocalDate.of(2024, 5, 1), LocalDate.of(2024, 5, 31)),
            period(),
        )

        rule.onNodeWithText("Назад к году").assertIsDisplayed().performClick()
        rule.waitForIdle()

        assertEquals(StatsPeriod.PastYear(2024), period())
        rule.onNodeWithText("2024 ⌄").assertIsDisplayed()
        rule.onNodeWithText("Музыка · Январь — декабрь 2024").assertIsDisplayed()
    }

    @Test
    fun nonAnnualPeriodsDoNotOfferMonthDrillDown() {
        val period = mutableStateOf<StatsPeriod>(StatsPeriod.Last7Days)
        rule.setContent {
            val report = ListeningAnalytics.buildReport(events(), period.value, today, "user-1")
            MaterialTheme(typography = Typography) {
                StatsFeedContent(
                    report = report,
                    selectedPeriod = period.value,
                    today = today,
                    onSelectPeriod = { period.value = it },
                    onBack = {},
                )
            }
        }

        rule.onNodeWithText("7 дней").assertIsDisplayed()
        rule.onNodeWithText("Показать за", substring = true).assertDoesNotExist()
        rule.onNodeWithText("Назад к году").assertDoesNotExist()
    }
}
