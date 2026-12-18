package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import app.myspoti.engine.R
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.theme.Typography
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class SleepTimerEntryTest {

    @get:Rule
    val rule = createComposeRule()

    private val sleepTimerLabel: String
        get() = RuntimeEnvironment.getApplication().getString(R.string.np_content_desc_sleep_timer)

    private val moreOptionsLabel: String
        get() = RuntimeEnvironment.getApplication().getString(R.string.content_description_context_menu)

    @Test
    fun playerUtilityDockShowsLyricsAndQueueWithoutStandaloneTimerAndHidesQueueInDj() {
        var showQueue by mutableStateOf(true)
        var lyricsClicks = 0
        var queueClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                OrpheusUtilityDock(
                    enabled = true,
                    overCanvas = false,
                    showQueue = showQueue,
                    onLyricsClick = { lyricsClicks++ },
                    onQueueClick = { queueClicks++ },
                )
            }
        }

        rule.onNodeWithText("Текст").assertIsDisplayed().performClick()
        rule.onNodeWithText("Очередь").assertIsDisplayed().performClick()
        rule.onNodeWithText("Таймер").assertDoesNotExist()
        assertEquals(1, lyricsClicks)
        assertEquals(1, queueClicks)

        showQueue = false
        rule.waitForIdle()
        rule.onNodeWithText("Текст").assertIsDisplayed()
        rule.onNodeWithText("Очередь").assertDoesNotExist()
        rule.onNodeWithText("Таймер").assertDoesNotExist()
    }

    @Test
    fun playerHeaderShowsMoreOptionsMenuButtonOpeningOptionsSheet() {
        var moreClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                OrpheusPlayerHeader(
                    navController = rememberNavController(),
                    np = SongPlayer.NowPlaying(contextName = "Album", uri = "spotify:track:123"),
                    service = ServiceSource.SPOTIFY,
                    fallbackName = "Album",
                    overCanvas = false,
                    sleepTimerActive = true,
                    onMoreClick = { moreClicks++ },
                )
            }
        }

        rule.onNodeWithContentDescription(moreOptionsLabel).assertIsDisplayed().performClick()
        assertEquals(1, moreClicks)
    }

    @Test
    fun queueSleepTimerButtonShowsTriggerWhenInactiveAndCountdownWhenActive() {
        var inactiveClicks = 0
        var activeClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                Column {
                    QueueSleepTimerButton(
                        sleepTimerLabel = null,
                        onClick = { inactiveClicks++ },
                    )
                    QueueSleepTimerButton(
                        sleepTimerLabel = "до конца",
                        onClick = { activeClicks++ },
                    )
                }
            }
        }

        val inactiveNode = rule.onNodeWithContentDescription(sleepTimerLabel)
        inactiveNode.assertIsDisplayed()
        inactiveNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        inactiveNode.performClick()
        assertEquals(1, inactiveClicks)

        val activeNode = rule.onNodeWithContentDescription("$sleepTimerLabel: до конца")
        activeNode.assertIsDisplayed()
        activeNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        rule.onNodeWithText("до конца").assertIsDisplayed()
        activeNode.performClick()
        assertEquals(1, activeClicks)
    }

    @Test
    fun rememberSleepTimerLabelFormatsActiveTimerAndNull() {
        rule.setContent {
            MaterialTheme(typography = Typography) {
                val inactive = rememberSleepTimerLabel(sleepEndsAt = null)
                val endOfTrack = rememberSleepTimerLabel(sleepEndsAt = -1L)
                val fifteenMin = rememberSleepTimerLabel(
                    sleepEndsAt = 10_000L + 15 * 60_000L,
                    nowElapsedProvider = { 10_000L },
                )
                Text(text = listOf(inactive ?: "off", endOfTrack ?: "off", fifteenMin ?: "off").joinToString("|"))
            }
        }

        rule.onNodeWithText("off|до конца|15м").assertIsDisplayed()
    }
}
