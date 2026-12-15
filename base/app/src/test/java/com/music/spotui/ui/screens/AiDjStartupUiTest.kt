package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.music.spotui.ai.AiDjSessionState
import com.music.spotui.ui.theme.Typography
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class AiDjStartupUiTest {

    @get:Rule
    val rule = createComposeRule()

    @Before
    fun setUp() {
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, RuntimeEnvironment.getApplication())
    }

    @Test
    fun loadingStateShowsCancelInvokesActionAndKeepsPromptInputAccessible() {
        var cancelClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = AiDjUiState(
                        loading = true,
                        startupStage = "Подбираем треки по запросу…",
                    ),
                    actions = AiDjUiActions(onCancelStart = { cancelClicks++ }),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("Подбираем треки по запросу…").assertIsDisplayed()
        rule.onNodeWithText("Отменить").assertIsDisplayed().performClick()
        assertEquals(1, cancelClicks)
        rule.onNodeWithContentDescription("Запрос для DJ").assertIsEnabled()
        rule.onNodeWithText("Сначала").assertIsDisplayed()
    }

    @Test
    fun slowStartupOverEightSecondsShowsStageCancelAndRetry() {
        var cancelClicks = 0
        var retryClicks = 0
        val slowState = AiDjSessionState(
            loading = true,
            starting = true,
            startupStage = "Ждём ответ каталогов · 9 с",
            startElapsedMs = 9_000L,
        ).toUiState()
        assertTrue(slowState.isStarting)
        assertTrue(slowState.isSlowStart)

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = slowState,
                    actions = AiDjUiActions(
                        onCancelStart = { cancelClicks++ },
                        onRetryStart = { retryClicks++ },
                    ),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("Ждём ответ каталогов · 9 с").assertIsDisplayed()
        rule.onNodeWithTag("ai_dj_slow_start_banner").assertIsDisplayed()
        rule.onNodeWithText("Отменить").assertIsDisplayed().performClick()
        rule.onNodeWithText("Повторить").assertIsDisplayed().performClick()
        assertEquals(1, cancelClicks)
        assertEquals(1, retryClicks)
        rule.onNodeWithContentDescription("Запрос для DJ").assertIsEnabled()
    }

    @Test
    fun errorStateShowsRetryControlAndInvokesActionWithoutBlockingControls() {
        var retryClicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = AiDjUiState(errorMessage = "Нет ответа от сервера"),
                    actions = AiDjUiActions(onRetryStart = { retryClicks++ }),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("Нет ответа от сервера").assertIsDisplayed()
        rule.onNodeWithText("Повторить").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
        rule.onNodeWithContentDescription("Запрос для DJ").assertIsEnabled()
    }

    @Test
    fun cancelledStateMapsToUiStateAndShowsRetryButton() {
        var retryClicks = 0
        val uiState = AiDjSessionState(
            startCancelled = true,
            canRetryStart = true,
            statusNotice = "Запуск отменён",
        ).toUiState()
        assertFalse(uiState.isStarting)
        assertTrue(uiState.showRetryAfterStop)

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = uiState,
                    actions = AiDjUiActions(onRetryStart = { retryClicks++ }),
                    reduceMotion = true,
                )
            }
        }

        rule.onNodeWithText("Запуск отменён").assertIsDisplayed()
        rule.onNodeWithText("Повторить").assertIsDisplayed().performClick()
        assertEquals(1, retryClicks)
    }
}
