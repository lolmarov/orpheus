package com.music.spotui.data.repository

import android.app.Application
import android.content.Context
import android.os.Looper
import com.music.spotui.di.Graph
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.components.partialNotFoundUnlikeText
import com.music.spotui.ui.components.partialNotFoundWriteFailedText
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DoubleLikeAndDualCatalogAuditTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
        YtmSessionManager.resetHooksForTests()
        SongPlayer.library.clear()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
        YtmSessionManager.refreshSignInProvider = { true }
        YtmSessionManager.accountNameProvider = { "@auditYtm" }
        YtmSessionManager.signOutAction = {}
        YtmSessionManager.onSignInFinished(true)
        Shadows.shadowOf(Looper.getMainLooper()).idle()
    }

    @After
    fun tearDown() {
        YtmSessionManager.signOut()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        YtmSessionManager.resetHooksForTests()
        SongPlayer.library.clear()
        app.getSharedPreferences("ytm_session", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun setYtmTrackLikedAwaitRecordsTelemetryOnlyAfterConfirmedSuccess() = runBlocking {
        val telemetryCalls = mutableListOf<List<Any>>()
        var backendCalled = false

        val okFail = DualCatalogService.setYtmTrackLikedAwait(
            videoId = "yt_fail_tel",
            title = "Fail Track",
            artist = "Fail Artist",
            liked = true,
            performLike = { _, _ ->
                // Telemetry must not have been recorded before backend confirmation.
                assertTrue("Telemetry must not fire before backend write", telemetryCalls.isEmpty())
                throw IOException("network error")
            },
            postMain = { it() },
            recordTelemetry = { id, artist, title, liked ->
                telemetryCalls += listOf(id, artist, title, liked)
            },
        )
        assertFalse(okFail)
        assertTrue("Telemetry must NOT be recorded when write fails", telemetryCalls.isEmpty())

        val okSuccess = DualCatalogService.setYtmTrackLikedAwait(
            videoId = "yt_ok_tel",
            title = "Ok Track",
            artist = "Ok Artist",
            liked = true,
            performLike = { _, _ ->
                assertTrue("Telemetry must wait until backend write succeeds", telemetryCalls.isEmpty())
                backendCalled = true
            },
            postMain = { it() },
            recordTelemetry = { id, artist, title, liked ->
                telemetryCalls += listOf(id, artist, title, liked)
            },
        )
        assertTrue(okSuccess)
        assertTrue(backendCalled)
        assertEquals(listOf(listOf("yt_ok_tel", "Ok Artist", "Ok Track", true)), telemetryCalls)
    }

    @Test
    fun setYtmTrackLikedAwaitRestoresExactPriorSavedStateOnWriteFailure() = runBlocking {
        // Case 1: Prior saved state was already `true`, re-liking (`liked = true`) fails -> must stay `true`, never blind `!liked` (`false`)!
        val uriTrue = "ytmusic:track:yt_prior_true"
        SongPlayer.library[uriTrue] = true
        val resTrue = DualCatalogService.setYtmTrackLikedAwait(
            videoId = "yt_prior_true",
            liked = true,
            performLike = { _, _ -> throw IOException("503") },
            postMain = { it() },
            recordTelemetry = { _, _, _, _ -> },
        )
        assertFalse(resTrue)
        assertEquals(true, SongPlayer.library[uriTrue])

        // Case 2: Prior saved state was `false`, unliking (`liked = false`) fails -> must stay `false`, never blind `!liked` (`true`)!
        val uriFalse = "ytmusic:track:yt_prior_false"
        SongPlayer.library[uriFalse] = false
        val resFalse = DualCatalogService.setYtmTrackLikedAwait(
            videoId = "yt_prior_false",
            liked = false,
            performLike = { _, _ -> throw IOException("503") },
            postMain = { it() },
            recordTelemetry = { _, _, _, _ -> },
        )
        assertFalse(resFalse)
        assertEquals(false, SongPlayer.library[uriFalse])

        // Case 3: Prior saved state was absent (`null`), liking (`liked = true`) fails -> key must be removed cleanly.
        val uriAbsent = "ytmusic:track:yt_prior_absent"
        assertFalse(uriAbsent in SongPlayer.library)
        val resAbsent = DualCatalogService.setYtmTrackLikedAwait(
            videoId = "yt_prior_absent",
            liked = true,
            performLike = { _, _ -> throw IOException("503") },
            postMain = { it() },
            recordTelemetry = { _, _, _, _ -> },
        )
        assertFalse(resAbsent)
        assertFalse(uriAbsent in SongPlayer.library)
    }

    @Test
    fun partialNotFoundUnlikeCopyUsesRemovalTextInsteadOfLikeAddedText() {
        val enUnlike = partialNotFoundUnlikeText("Spotify", "YTM", isRussian = false)
        assertTrue(enUnlike.contains("removed"))
        assertTrue(enUnlike.contains("YTM"))
        assertFalse(enUnlike.contains("✓"))

        val ruUnlike = partialNotFoundUnlikeText("Spotify", "YTM", isRussian = true)
        assertTrue(ruUnlike.contains("снято"))
        assertTrue(ruUnlike.contains("YTM"))
        assertFalse(ruUnlike.contains("✓"))

        val ruFailUnlike = partialNotFoundWriteFailedText(isUnlike = true, isRussian = true)
        assertTrue(ruFailUnlike.contains("снять"))
        val enFailUnlike = partialNotFoundWriteFailedText(isUnlike = true, isRussian = false)
        assertTrue(enFailUnlike.contains("remove"))
    }
}
