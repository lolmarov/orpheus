package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.myspoti.engine.R
import com.music.spotui.data.api.ProfileCache
import com.music.spotui.ui.components.OrpheusHeader
import com.music.spotui.ui.components.OrpheusProfileAvatar
import com.music.spotui.ui.theme.Typography
import org.junit.Assert.assertEquals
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
class HomeProfileAccessibilityTest {

    @get:Rule
    val rule = createComposeRule()

    private val profileLabel: String
        get() = RuntimeEnvironment.getApplication().getString(R.string.recently_played_user_profile)

    @Before
    fun setUp() {
        ProfileCache.clearSession()
    }

    @Test
    fun profileAvatarWithoutImageExposesProfileButtonSemanticsInsteadOfBareLetter() {
        var clicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                HomeProfileAvatar(
                    avatarUrl = ProfileCache.imageUrl,
                    initial = "A",
                    onClick = { clicks++ },
                )
            }
        }

        val node = rule.onNodeWithContentDescription(profileLabel)
        node.assertIsDisplayed()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        node.performClick()
        assertEquals(1, clicks)

        // The decorative fallback letter must not be the accessibility label.
        rule.onNodeWithText("A").assertDoesNotExist()
    }

    @Test
    fun orpheusHeaderAvatarWithoutImageExposesButtonRoleAndContentDescription() {
        var clicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                OrpheusHeader(
                    title = "Медиатека",
                    avatarUrl = null,
                    initial = "M",
                    onAvatarClick = { clicks++ },
                    applyStatusBarsPadding = false,
                )
            }
        }

        val node = rule.onNodeWithContentDescription(profileLabel)
        node.assertIsDisplayed()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        node.performClick()
        assertEquals(1, clicks)

        rule.onNodeWithText("M").assertDoesNotExist()
    }

    @Test
    fun orpheusProfileAvatarWithoutImageExposesButtonRoleAndContentDescription() {
        var clicks = 0
        rule.setContent {
            MaterialTheme(typography = Typography) {
                OrpheusProfileAvatar(
                    avatarUrl = null,
                    initial = "K",
                    onClick = { clicks++ },
                )
            }
        }

        val node = rule.onNodeWithContentDescription(profileLabel)
        node.assertIsDisplayed()
        node.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        node.performClick()
        assertEquals(1, clicks)

        rule.onNodeWithText("K").assertDoesNotExist()
    }
}
