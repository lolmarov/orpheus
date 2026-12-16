package com.music.spotui.di

import android.app.Application
import android.content.Context
import com.music.spotui.data.api.Api
import com.music.spotui.data.repository.AccountRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SessionActionsGapRegressionTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = RuntimeEnvironment.getApplication()
        val f = Graph::class.java.getDeclaredField("app")
        f.isAccessible = true
        f.set(Graph, app)
    }

    @Test
    fun gapD3_sessionLostClearsSpotifyCachesEvenWhenYtmRemainsConnected() = runBlocking {
        app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("LoggedIn", true)
            .putString("CurrentAccountName", "Spotify User")
            .commit()

        AccountRepository.onYtmStateChanged(true, "YTM User")
        AccountRepository.onSpotifyConnected("Spotify User")

        Api.HomeCache.library = emptyList()
        Api.HomeCache.folders["spotify:folder:1"] = emptyList()
        Api.LikedCache.tracks = emptyList()

        assertTrue(AccountRepository.status.value.spotifyConnected)
        assertTrue(AccountRepository.status.value.ytmConnected)

        SessionActions.sessionLost()

        val afterStatus = AccountRepository.status.value
        assertFalse(afterStatus.spotifyConnected)
        assertTrue(afterStatus.ytmConnected)
        assertEquals("YTM User", afterStatus.ytmUser)

        assertNull(Api.HomeCache.library)
        assertTrue(Api.HomeCache.folders.isEmpty())
        assertNull(Api.LikedCache.tracks)

        val prefs = app.getSharedPreferences("myspoti_prefs", Context.MODE_PRIVATE)
        assertFalse(prefs.getBoolean("LoggedIn", true))
        assertNull(prefs.getString("CurrentAccountName", null))
    }
}
