package com.music.spotui

import android.app.Application
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import com.music.spotui.ui.navigation.showRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppRouteTest {

    @Test
    fun resolvePageLinkRouteHandlesValidAndMalformedUrisSafely() {
        assertEquals(playlistRoute("pl123"), resolvePageLinkRoute("spotify:playlist:pl123", podcastsEnabled = false))
        assertEquals(albumRoute("", "", "al456"), resolvePageLinkRoute("spotify:album:al456", podcastsEnabled = false))
        assertEquals(artistRoute("artist", "ar789"), resolvePageLinkRoute("spotify:artist:ar789", podcastsEnabled = false))
        assertEquals(showRoute("sh1"), resolvePageLinkRoute("spotify:show:sh1", podcastsEnabled = true))
        assertEquals(showRoute("ep1"), resolvePageLinkRoute("spotify:episode:ep1", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify:show:sh1", podcastsEnabled = false))
        assertNull(resolvePageLinkRoute("spotify:episode:ep1", podcastsEnabled = false))

        assertNull(resolvePageLinkRoute("", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify:playlist", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify:playlist:", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify:playlist:   ", podcastsEnabled = true))
        assertNull(resolvePageLinkRoute("spotify:unknown:id1", podcastsEnabled = true))
    }
}
