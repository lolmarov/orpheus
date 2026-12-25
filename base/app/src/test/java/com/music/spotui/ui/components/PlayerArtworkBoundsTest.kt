package com.music.spotui.ui.components

import android.app.Application
import android.appwidget.AppWidgetManager
import android.graphics.Bitmap
import android.widget.ImageView
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.myspoti.engine.R
import com.bumptech.glide.load.Key
import com.music.spotui.data.DataSaverGlide
import com.music.spotui.data.preferences.LyricsKeepAwakePref
import com.music.spotui.data.preferences.PreferredMediaMode
import com.music.spotui.ui.screens.KeepScreenOnForLyrics
import com.music.spotui.video.ClipState
import com.music.spotui.video.MediaSessionState
import com.music.spotui.widget.NowPlayingWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAppWidgetManager
import java.security.MessageDigest

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-port-xxhdpi", application = Application::class)
class PlayerArtworkBoundsTest {

    @get:Rule
    val rule = createComposeRule()

    private class SimpleKey(private val id: String) : Key {
        override fun updateDiskCacheKey(messageDigest: MessageDigest) {
            messageDigest.update(id.toByteArray(Key.CHARSET))
        }
        override fun equals(other: Any?) = other is SimpleKey && other.id == id
        override fun hashCode() = id.hashCode()
    }

    private fun digestOf(key: Key): String {
        val md = MessageDigest.getInstance("SHA-256")
        key.updateDiskCacheKey(md)
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    @Test
    fun fitGeometryMatchesExactExpectedBoundsForAllAspectRatios() {
        val sq = ArtworkBoundsGeometry.fit(346f, 316f, 1000f, 1000f)
        assertEquals(316f, sq.width, 0.1f)
        assertEquals(316f, sq.height, 0.1f)
        assertEquals(15f, sq.left, 0.1f)
        assertEquals(0f, sq.top, 0.1f)

        val wide169 = ArtworkBoundsGeometry.fit(346f, 316f, 1600f, 900f)
        assertEquals(346f, wide169.width, 0.1f)
        assertEquals(194.625f, wide169.height, 0.2f)
        assertEquals(0f, wide169.left, 0.1f)
        assertEquals((316f - 194.625f) / 2f, wide169.top, 0.2f)

        val tall916 = ArtworkBoundsGeometry.fit(346f, 316f, 900f, 1600f)
        assertEquals(177.75f, tall916.width, 0.2f)
        assertEquals(316f, tall916.height, 0.1f)
        assertEquals((346f - 177.75f) / 2f, tall916.left, 0.2f)
        assertEquals(0f, tall916.top, 0.1f)

        val ratio43 = ArtworkBoundsGeometry.fit(346f, 316f, 480f, 360f)
        assertEquals(346f, ratio43.width, 0.1f)
        assertEquals(259.5f, ratio43.height, 0.2f)

        val ratio219 = ArtworkBoundsGeometry.fit(346f, 316f, 2100f, 900f)
        assertEquals(346f, ratio219.width, 0.1f)
        assertEquals(346f * 9f / 21f, ratio219.height, 0.2f)

        // Zero / invalid dimensions never divide by zero or yield NaN
        val zeroContainer = ArtworkBoundsGeometry.fit(0f, 316f, 100f, 100f)
        assertEquals(0f, zeroContainer.width, 0.001f)
        assertEquals(0f, zeroContainer.height, 0.001f)
        val zeroContent = ArtworkBoundsGeometry.fit(346f, 316f, 0f, 0f)
        assertEquals(316f, zeroContent.width, 0.1f)
        assertEquals(316f, zeroContent.height, 0.1f)
        val nanContent = ArtworkBoundsGeometry.fit(346f, 316f, Float.NaN, Float.POSITIVE_INFINITY)
        assertEquals(316f, nanContent.width, 0.1f)
        assertEquals(316f, nanContent.height, 0.1f)

        // Rotation & small screen
        val landscape = ArtworkBoundsGeometry.fit(520f, 240f, 1600f, 900f)
        assertEquals(240f, landscape.height, 0.1f)
        assertEquals(240f * 16f / 9f, landscape.width, 0.2f)
        val small = ArtworkBoundsGeometry.fit(280f, 220f, 1000f, 1000f)
        assertEquals(220f, small.width, 0.1f)
        assertEquals(220f, small.height, 0.1f)
    }

    @Test
    fun allFourEdgeMarkersRemainVisibleAndControlsStayStationaryAcrossAspectRatios() {
        var imgAspect by mutableFloatStateOf(1f)
        var slotW by mutableStateOf(346.dp)
        var slotH by mutableStateOf(316.dp)
        var fontScale by mutableFloatStateOf(1f)
        var controlsTopPx = -1f

        rule.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                Column {
                    BoxWithConstraints(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.size(width = slotW, height = slotH).testTag("slot"),
                    ) {
                        val fitted = ArtworkBoundsGeometry.fitAspect(maxWidth.value, maxHeight.value, imgAspect)
                        Box(
                            modifier = Modifier
                                .size(width = fitted.width.dp, height = fitted.height.dp)
                                .background(Color.DarkGray)
                                .testTag("artwork"),
                        ) {
                            Box(Modifier.align(Alignment.TopCenter).size(4.dp).background(Color.Red).testTag("edge_top"))
                            Box(Modifier.align(Alignment.BottomCenter).size(4.dp).background(Color.Green).testTag("edge_bottom"))
                            Box(Modifier.align(Alignment.CenterStart).size(4.dp).background(Color.Blue).testTag("edge_left"))
                            Box(Modifier.align(Alignment.CenterEnd).size(4.dp).background(Color.Yellow).testTag("edge_right"))
                        }
                    }
                    Box(
                        Modifier
                            .width(346.dp)
                            .height(60.dp)
                            .onGloballyPositioned { controlsTopPx = it.boundsInRoot().top }
                            .testTag("controls"),
                    )
                }
            }
        }

        rule.waitForIdle()
        val initialControlsTop = controlsTopPx

        val ratios = listOf(1f, 16f / 9f, 9f / 16f, 4f / 3f, 21f / 9f)
        for (r in ratios) {
            imgAspect = r
            rule.waitForIdle()
            val art = rule.onNodeWithTag("artwork").fetchSemanticsNode().boundsInRoot
            val top = rule.onNodeWithTag("edge_top").fetchSemanticsNode().boundsInRoot
            val bottom = rule.onNodeWithTag("edge_bottom").fetchSemanticsNode().boundsInRoot
            val left = rule.onNodeWithTag("edge_left").fetchSemanticsNode().boundsInRoot
            val right = rule.onNodeWithTag("edge_right").fetchSemanticsNode().boundsInRoot
            assertTrue("Top edge clipped for ratio=$r", top.top >= art.top - 0.5f)
            assertTrue("Bottom edge clipped for ratio=$r", bottom.bottom <= art.bottom + 0.5f)
            assertTrue("Left edge clipped for ratio=$r", left.left >= art.left - 0.5f)
            assertTrue("Right edge clipped for ratio=$r", right.right <= art.right + 0.5f)
            assertEquals("Controls jumped vertically for ratio=$r", initialControlsTop, controlsTopPx, 0.5f)
        }

        // Small screen + large font
        slotW = 280.dp
        slotH = 220.dp
        fontScale = 1.6f
        imgAspect = 9f / 16f
        rule.waitForIdle()
        val smallArt = rule.onNodeWithTag("artwork").fetchSemanticsNode().boundsInRoot
        assertTrue(rule.onNodeWithTag("edge_top").fetchSemanticsNode().boundsInRoot.top >= smallArt.top - 0.5f)
        assertTrue(rule.onNodeWithTag("edge_bottom").fetchSemanticsNode().boundsInRoot.bottom <= smallArt.bottom + 0.5f)
        assertTrue(rule.onNodeWithTag("edge_left").fetchSemanticsNode().boundsInRoot.left >= smallArt.left - 0.5f)
        assertTrue(rule.onNodeWithTag("edge_right").fetchSemanticsNode().boundsInRoot.right <= smallArt.right + 0.5f)

        // Landscape rotation
        slotW = 520.dp
        slotH = 200.dp
        imgAspect = 16f / 9f
        rule.waitForIdle()
        val rotArt = rule.onNodeWithTag("artwork").fetchSemanticsNode().boundsInRoot
        assertTrue(rotArt.height > 0f && rotArt.width > rotArt.height)
    }

    @Test
    fun genuine43DarkSkyAndGroundArtisticCoverIsNotCroppedByLetterboxTrim() {
        val w = 480
        val h = 360
        val bounds = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { x, y ->
            when {
                y < 45 -> 16 + ((x + y) % 7) // dark textured sky 16..22
                y >= h - 45 -> 14 + ((x * 3 + y) % 7) // dark textured ground 14..20
                y in 120..240 -> 190
                else -> 45
            }
        }
        assertNull("Genuine dark 4:3 artistic cover must NOT be letterbox-cropped", bounds)
    }

    @Test
    fun narrower166BarsDoNotStripNeededPicturePixelsAt169Boundary() {
        val w = 480
        val h = 360
        val bounds = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { _, y ->
            when {
                y < 36 || y >= h - 36 -> 2
                y in 36..44 || y in (h - 45)..(h - 37) -> 110
                else -> 180
            }
        }
        assertNull("Must not crop at 16:9 when rows inside 45px bar zone contain real picture", bounds)
    }

    @Test
    fun baked43LetterboxWithPureBlackTopAndBottomBarsStillTrimsTo169() {
        val w = 480
        val h = 360
        val bounds = DataSaverGlide.YtLetterboxTrim.detectLetterboxBounds(w, h) { _, y ->
            if (y < 45 || y >= h - 45) 2 else 170
        }
        assertNotNull("True baked 4:3 letterbox bars must trim cleanly to 16:9", bounds)
        assertEquals(45, bounds!!.first)
        assertEquals(315, bounds.second)
    }

    @Test
    fun letterboxTrimCacheKeyIsVersionedOnlyForLegacy43YtUrls() {
        val base = SimpleKey("raw")
        val legacyUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg"
        val wideUrl = "https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg"
        val spotifyUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"

        val legacyKey = DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(legacyUrl, base)
        val wideKey = DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(wideUrl, base)
        val spotifyKey = DataSaverGlide.YtLetterboxTrim.sourceKeyForUrl(spotifyUrl, base)

        assertNotEquals("Legacy 4:3 ytimg cache key must be versioned", digestOf(base), digestOf(legacyKey))
        assertEquals("Clean wide maxresdefault must keep base cache key", digestOf(base), digestOf(wideKey))
        assertEquals("Spotify cover must keep base cache key", digestOf(base), digestOf(spotifyKey))
        assertEquals(app.myspoti.api.POSTER_CACHE_KEY_VERSION, DataSaverGlide.YtLetterboxTrim.CACHE_KEY_VERSION)
    }

    @Test
    fun unifiedFullPosterModelMatchesAcrossAudioClipLoadingAndClipErrorStates() {
        val candidates = listOf(
            app.myspoti.api.Image("https://i.ytimg.com/vi/dQw4w9WgXcQ/sddefault.jpg", 640, 480),
            app.myspoti.api.Image("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", 1280, 720),
        )
        val audioPoster = app.myspoti.api.resolveYtmFullPoster(candidates, null, "ytmusic:track:dQw4w9WgXcQ")
        val clipLoadingPoster = app.myspoti.api.resolveYtmFullPoster(candidates, null, "ytmusic:track:dQw4w9WgXcQ")
        val clipErrorPoster = app.myspoti.api.resolveYtmFullPoster(candidates, null, "ytmusic:track:dQw4w9WgXcQ")

        assertEquals(audioPoster, clipLoadingPoster)
        assertEquals(audioPoster, clipErrorPoster)
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", audioPoster.primaryUrl)
        assertFalse(audioPoster.isLegacyLetterboxed)
        assertFalse(audioPoster.hasNoBetterVariant)
        assertEquals(16f / 9f, audioPoster.aspectRatio!!, 0.01f)
    }

    @Test
    fun keepScreenOnActivatesImmediatelyForAlreadyPlayingClipAndSurvivesLyricsDispose() {
        com.music.spotui.di.Graph::class.java.getDeclaredField("app").apply { isAccessible = true }.set(null, RuntimeEnvironment.getApplication())
        LyricsKeepAwakePref.set(RuntimeEnvironment.getApplication(), true)
        val playingClip = MediaSessionState(
            trackKey = "ytm:demon",
            displayedTrackId = "demon",
            actualTrackId = "demon",
            isYtm = true,
            playing = true,
            appVisible = true,
            preferredMode = PreferredMediaMode.CLIP,
            musicVideoEnabled = true,
            clipState = ClipState.Ready(
                trackId = "ytm:demon",
                videoUrl = "https://youtube.com/watch?v=demon",
                map = com.music.spotui.video.AudioAlign.TimeMap(
                    listOf(com.music.spotui.video.AudioAlign.Segment(0L, 180_000L, 0L)),
                    score = 0.95,
                ),
                mapComplete = true,
            ),
            clipOn = true,
            pageSettled = true,
        )
        var state by mutableStateOf(playingClip)
        var playerOpen by mutableStateOf(true)
        var lyricsActive by mutableStateOf(false)
        lateinit var hostView: android.view.View

        rule.setContent {
            hostView = LocalView.current
            val keepAwake = shouldKeepClipScreenOn(state, playerOpen = playerOpen)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (keepAwake) Modifier.keepScreenOn() else Modifier),
            ) {
                KeepScreenOnForLyrics(active = lyricsActive)
            }
        }

        // Starts from ALREADY-PLAYING clip: must hold screen on after first layout WITHOUT new Play
        rule.waitForIdle()
        assertTrue("Host view must hold keepScreenOn for already-playing clip", hostView.keepScreenOn)

        // Opening and disposing LyricsScreen must NOT clear clip's keepScreenOn!
        lyricsActive = true
        rule.waitForIdle()
        assertTrue(hostView.keepScreenOn)
        lyricsActive = false
        rule.waitForIdle()
        assertTrue("Disposing LyricsScreen must NOT clear clip keepScreenOn", hostView.keepScreenOn)

        // Closing player sheet releases keepScreenOn even while composition remains mounted
        playerOpen = false
        rule.waitForIdle()
        assertFalse(hostView.keepScreenOn)

        // Reopening restores keepScreenOn without pressing Play
        playerOpen = true
        rule.waitForIdle()
        assertTrue(hostView.keepScreenOn)

        // Entering fullscreen keeps screen on
        state = state.copy(fullscreen = true)
        rule.waitForIdle()
        assertTrue(hostView.keepScreenOn)

        // Pause, error, timeout, background, PiP, remote, ad, audio switch each release keepScreenOn
        for (offState in listOf(
            state.copy(playing = false),
            state.copy(clipFailed = true),
            state.copy(clipTimeoutPrompt = true),
            state.copy(appVisible = false),
            state.copy(inPip = true),
            state.copy(hasRemoteDevice = true),
            state.copy(adPlaying = true),
            state.copy(preferredMode = PreferredMediaMode.AUDIO),
        )) {
            state = offState
            rule.waitForIdle()
            assertFalse("Expected keepScreenOn released for $offState", hostView.keepScreenOn)
        }
    }

    @Test
    fun widgetHandlesAdStatusActiveAndNeverLeaksTrackACoverOntoTrackB() {
        val context = RuntimeEnvironment.getApplication()
        val manager = AppWidgetManager.getInstance(context)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            ShadowAppWidgetManager.reset()
            NowPlayingWidget.resetForTest()
            NowPlayingWidget.coverScope = scope
            NowPlayingWidget.coverDecoder = { _, url ->
                if (url.contains("coverA")) Bitmap.createBitmap(6, 6, Bitmap.Config.ARGB_8888) else null
            }

            val widgetId = shadowOf(manager).createWidget(NowPlayingWidget::class.java, R.layout.widget_now_playing)
            NowPlayingWidget.show(context, "Track A", "Artist A", "file:///coverA.jpg", playing = true)
            assertTrue(NowPlayingWidget.hasCachedCoverForTest("file:///coverA.jpg"))

            // Switch to Track B whose cover is missing -> must NOT keep Track A's cached cover
            NowPlayingWidget.show(context, "Track B", "Artist B", null, playing = true)
            assertFalse(NowPlayingWidget.hasCachedCoverForTest("file:///coverA.jpg"))
            val coverAfterB = shadowOf(manager).getViewFor(widgetId).findViewById<ImageView>(R.id.widget_cover).drawable
            assertNotEquals(6, coverAfterB.intrinsicWidth)

            // Ad status active with blank title -> shows localized ad_playing label
            NowPlayingWidget.show(context, "", "", null, playing = false, adStatusActive = true)
            val adTitle = shadowOf(manager).getViewFor(widgetId).findViewById<TextView>(R.id.widget_title).text.toString()
            assertEquals(context.getString(R.string.ad_playing), adTitle)
        } finally {
            scope.cancel()
            NowPlayingWidget.resetForTest()
        }
    }
}
