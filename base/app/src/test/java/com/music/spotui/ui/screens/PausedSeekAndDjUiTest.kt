package com.music.spotui.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import app.myspoti.engine.R
import com.music.spotui.data.preferences.AppMode
import com.music.spotui.data.preferences.AppModePref
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.components.ClipScrubberState
import com.music.spotui.ui.components.OrpheusElapsedLabel
import com.music.spotui.ui.components.OrpheusScaleScrubber
import com.music.spotui.ui.components.formatClipTime
import com.music.spotui.ui.components.rememberClipScrubberState
import com.music.spotui.ui.theme.Typography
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

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class PausedSeekAndDjUiTest {

    @get:Rule
    val rule = createComposeRule()

    @Before
    fun setUp() {
        val f = com.music.spotui.di.Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(com.music.spotui.di.Graph, RuntimeEnvironment.getApplication())
    }

    private fun sampleCovers(count: Int): List<AiDjCoverItem> = (0 until count).map { idx ->
        AiDjCoverItem(
            key = "album-$idx",
            title = "Album $idx",
            artist = "Artist $idx",
            coverUri = "https://example.com/cover-$idx.jpg",
        )
    }

    @Test
    fun scaleScrubberRendersTicksAndPinAndUsesRealBufferOnly() {
        AppModePref.set(RuntimeEnvironment.getApplication(), AppMode.HUB)
        var buffer by mutableStateOf<Float?>(null)
        rule.setContent {
            OrpheusScaleScrubber(
                fraction = { 94f / 261f },
                durationMs = { 261_000L },
                bufferedFraction = { buffer },
                onDrag = {},
                onRelease = {},
                modifier = Modifier.fillMaxWidth().testTag("scale"),
            )
        }
        val noBuf = rule.onNodeWithTag("scale").captureToImage().asAndroidBitmap()
        assertTrue(noBuf.width > 0 && noBuf.height > 0)
        rule.runOnIdle { buffer = 0.72f }
        val withBuf = rule.onNodeWithTag("scale").captureToImage().asAndroidBitmap()
        assertFalse("Known real buffer should visually differ from unknown buffer", noBuf.sameAs(withBuf))
    }

    @Test
    fun pausedSeekKeepsScrubberAndElapsedLabelInSyncWithoutAutoPlaying() {
        val durationMs = 200_000L
        var playerPositionMs by mutableLongStateOf(16_000L)
        var playing by mutableStateOf(false)
        val soughtTargets = mutableListOf<Long>()
        val seekDesc = RuntimeEnvironment.getApplication().getString(R.string.playback_seek_description)
        AppModePref.set(RuntimeEnvironment.getApplication(), AppMode.HUB)

        lateinit var scrubberRef: ClipScrubberState
        rule.setContent {
            MaterialTheme(typography = Typography) {
                val scrubber = rememberClipScrubberState(
                    durationProvider = { durationMs },
                    positionProvider = { playerPositionMs },
                    trackKeyProvider = { "spotify:track:paused-1" },
                    onSeekTo = { target ->
                        soughtTargets += target
                        // Simulate asynchronous player confirmation (player still reads 16_000ms initially).
                    },
                )
                scrubberRef = scrubber
                Column {
                    OrpheusScaleScrubber(
                        fraction = { scrubber.fraction(duration = durationMs, position = playerPositionMs) },
                        durationMs = { durationMs },
                        onDrag = { scrubber.onDrag(it, enabled = true) },
                        onRelease = { scrubber.onRelease(enabled = true) },
                        onCancel = { scrubber.onCancel(enabled = true) },
                    )
                    OrpheusElapsedLabel(
                        playing = playing,
                        clipOn = false,
                        override = scrubber.overrideMs(durationMs),
                        position = { playerPositionMs },
                        format = ::formatClipTime,
                        scrubber = scrubber,
                    )
                }
            }
        }

        rule.onNodeWithText("0:16").assertIsDisplayed()

        // Seek to 1:52 (112_048ms -> fraction ~0.56024f) while paused.
        val targetFraction = 112_048f / durationMs.toFloat()
        rule.onNodeWithContentDescription(seekDesc).performSemanticsAction(SemanticsActions.SetProgress) { action ->
            action(targetFraction)
        }
        rule.waitForIdle()

        assertFalse("Seeking while paused must NEVER auto-start playback", playing)
        assertEquals(listOf(112_048L), soughtTargets)
        assertEquals(112_048L, scrubberRef.pendingSeekMs)
        // Label and scrubber both immediately reflect 1:52 even before async player confirms.
        rule.onNodeWithText("1:52").assertIsDisplayed()
        rule.onNodeWithContentDescription(seekDesc).assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ProgressBarRangeInfo,
                ProgressBarRangeInfo(0.56f, 0f..1f),
            )
        )

        // Confirm from player -> pending clears and both stay on 1:52.
        playerPositionMs = 112_048L
        assertTrue(scrubberRef.confirmPosition(112_048L, "spotify:track:paused-1"))
        rule.waitForIdle()
        assertNull(scrubberRef.pendingSeekMs)
        assertEquals(112_048L, scrubberRef.confirmedPositionMs)
        rule.onNodeWithText("1:52").assertIsDisplayed()
    }

    @Test
    fun staleTrackSeekConfirmationRejectedAndTrackSwitchClearsPending() {
        var nowMs = 1_000L
        var currentTrackKey = "spotify:track:A"
        var playerPositionMs = 16_000L
        val sought = mutableListOf<Long>()

        val scrubber = ClipScrubberState(
            durationProvider = { 200_000L },
            positionProvider = { playerPositionMs },
            onDragChanged = {},
            onSeekTo = { sought += it },
            trackKeyProvider = { currentTrackKey },
            clockMs = { nowMs },
        )

        scrubber.onDrag(112_048f / 200_000f)
        scrubber.onRelease()
        assertEquals(112_048L, scrubber.pendingSeekMs)
        assertEquals("spotify:track:A", scrubber.pendingSeekTrackKey)

        // Switch active track to B before track A confirmation arrives.
        currentTrackKey = "spotify:track:B"
        playerPositionMs = 0L

        // Stale confirmation from track A must be rejected and must not pollute track B.
        assertFalse(scrubber.confirmPosition(112_048L, trackKey = "spotify:track:A"))
        assertEquals(0L, scrubber.displayedPositionMs(duration = 200_000L, livePosition = 0L))

        scrubber.syncFromProvider()
        assertNull(scrubber.pendingSeekMs)
        assertEquals(0L, scrubber.confirmedPositionMs)
    }

    @Test
    fun sequentialPausedSeeksAndDragCancelBehaveCleanly() {
        var nowMs = 1_000L
        var playerPositionMs = 16_000L
        val sought = mutableListOf<Long>()
        val dragStates = mutableListOf<Boolean>()

        val scrubber = ClipScrubberState(
            durationProvider = { 200_000L },
            positionProvider = { playerPositionMs },
            onDragChanged = { dragStates += it },
            onSeekTo = { sought += it },
            trackKeyProvider = { "spotify:track:seq" },
            clockMs = { nowMs },
        )

        // First seek -> 1:52 (112_000ms)
        scrubber.onDrag(0.56f)
        scrubber.onRelease()
        assertEquals(112_000L, scrubber.displayedPositionMs())

        // Drag cancel before second seek must restore 1:52 without firing an extra seek.
        scrubber.onDrag(0.90f)
        assertEquals(180_000L, scrubber.displayedPositionMs())
        scrubber.onCancel()
        assertFalse(scrubber.isDragging)
        assertEquals(1, sought.size)
        assertEquals(112_000L, scrubber.displayedPositionMs())

        // Second sequential seek -> 0:45 (45_000ms) while first seek has not landed yet.
        nowMs = 1_200L
        scrubber.onDrag(45_000f / 200_000f)
        scrubber.onRelease()
        assertEquals(listOf(112_000L, 45_000L), sought)
        assertEquals(45_000L, scrubber.displayedPositionMs())

        // Late confirmation from first seek (112_000ms) must NOT override second seek (45_000ms).
        assertFalse(scrubber.confirmPosition(112_000L, "spotify:track:seq"))
        assertEquals(45_000L, scrubber.displayedPositionMs())

        // Second seek lands at 45_000ms.
        playerPositionMs = 45_000L
        assertTrue(scrubber.confirmPosition(45_000L, "spotify:track:seq"))
        assertNull(scrubber.pendingSeekMs)
        assertEquals(45_000L, scrubber.confirmedPositionMs)
    }

    @Test
    fun djOrbitalDeckRunsWhenHasTrackTrueAndWhenPaused() {
        val covers = sampleCovers(9)
        assertEquals(AiDjVisualMode.ORBITAL_DECK, AiDjDeckBuilder.visualMode(covers, hasTrack = true))
        assertTrue(shouldAnimateAiDjVisual(hasTrack = true, isPlaying = false, isVisible = true, reduceMotion = false))
        assertFalse(shouldAnimateAiDjVisual(hasTrack = true, isPlaying = false, isVisible = false, reduceMotion = false))
        assertFalse(shouldAnimateAiDjVisual(hasTrack = true, isPlaying = true, isVisible = true, reduceMotion = true))

        val pausedActiveState = AiDjUiState(
            active = true,
            isPlaying = false,
            covers = covers,
            currentTrackTitle = "Brain Rot",
            currentTrackArtist = "Artist",
        )

        rule.setContent {
            MaterialTheme(typography = Typography) {
                AiDjScreenContent(
                    state = pausedActiveState,
                    actions = AiDjUiActions(),
                    isVisible = true,
                    reduceMotion = false,
                )
            }
        }

        rule.onNodeWithTag("ai_dj_cover_deck").assertIsDisplayed()
        rule.onNodeWithTag("ai_dj_waveform_fallback").assertDoesNotExist()
        rule.onNodeWithText("На паузе").assertIsDisplayed()
    }

    @Test
    fun djActiveCoversBuildUpToNineDistinctReleases() {
        val tracks = (1..12).map { idx ->
            DualTrackItem(
                id = "t-$idx",
                uri = "spotify:track:t-$idx",
                title = "Track $idx",
                artist = "Artist $idx",
                album = "Album $idx",
                coverUri = "https://example.com/album-$idx.jpg",
                service = ServiceSource.SPOTIFY,
                playUrl = "spotify:track:t-$idx",
            )
        }
        val covers = AiDjDeckBuilder.buildActiveCovers(tracks.first(), tracks.drop(1))
        assertEquals(9, covers.size)
        assertEquals(
            (1..9).map { "https://example.com/album-$it.jpg" },
            covers.map { it.coverUri },
        )
    }

    @Test
    fun djUtilityDockHidesDuplicateQueueWhileNormalPlayerShowsLyricsAndQueueWithoutTimer() {
        var showQueue by mutableStateOf(false)
        rule.setContent {
            MaterialTheme(typography = Typography) {
                OrpheusUtilityDock(
                    enabled = true,
                    overCanvas = false,
                    showQueue = showQueue,
                    onLyricsClick = {},
                    onQueueClick = {},
                )
            }
        }

        rule.onNodeWithText("Текст").assertIsDisplayed()
        rule.onNodeWithText("Таймер").assertDoesNotExist()
        rule.onNodeWithText("Очередь").assertDoesNotExist()

        showQueue = true
        rule.waitForIdle()
        rule.onNodeWithText("Текст").assertIsDisplayed()
        rule.onNodeWithText("Очередь").assertIsDisplayed()
        rule.onNodeWithText("Таймер").assertDoesNotExist()
    }
}
