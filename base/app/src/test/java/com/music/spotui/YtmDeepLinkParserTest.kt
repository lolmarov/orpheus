package com.music.spotui

import android.app.Application
import app.myspoti.DeepLinkAction
import app.myspoti.DeepLinkTarget
import app.myspoti.parseDeepLink
import app.myspoti.resolveDeepLinkAction
import com.music.spotui.data.repository.AccountStatus
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.ui.navigation.Routes
import com.music.spotui.ui.navigation.albumRoute
import com.music.spotui.ui.navigation.artistRoute
import com.music.spotui.ui.navigation.playlistRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class YtmDeepLinkParserTest {

    @Test
    fun parsesYtmAndYoutubeTrackUrls() {
        val urls = listOf(
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ&list=RDAMVMdQw4w9WgXcQ&si=abc123",
            "https://youtube.com/watch?v=dQw4w9WgXcQ",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42",
            "https://m.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://youtu.be/dQw4w9WgXcQ?si=shareToken",
            "http://youtu.be/dQw4w9WgXcQ",
        )
        for (url in urls) {
            val parsed = parseDeepLink(url)
            assertEquals("Failed for $url", DeepLinkTarget(ServiceSource.YTM, "track", "dQw4w9WgXcQ", "ytmusic:track:dQw4w9WgXcQ"), parsed)
        }
    }

    @Test
    fun parsesYtmAndYoutubePlaylistUrls() {
        val musicPl = parseDeepLink("https://music.youtube.com/playlist?list=PL1234567890abcdef")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "playlist", "PL1234567890abcdef", "ytmusic:playlist:PL1234567890abcdef"),
            musicPl,
        )

        val ytPl = parseDeepLink("https://www.youtube.com/playlist?list=VLPLxyz_987&si=foo")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "playlist", "PLxyz_987", "ytmusic:playlist:PLxyz_987"),
            ytPl,
        )

        val watchListOnly = parseDeepLink("https://music.youtube.com/watch?list=RDCLAK5uy_test123")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "playlist", "RDCLAK5uy_test123", "ytmusic:playlist:RDCLAK5uy_test123"),
            watchListOnly,
        )

        val browseVl = parseDeepLink("https://music.youtube.com/browse/VLPLhello_42")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "playlist", "PLhello_42", "ytmusic:playlist:PLhello_42"),
            browseVl,
        )
    }

    @Test
    fun parsesYtmAlbumAndArtistUrls() {
        val album = parseDeepLink("https://music.youtube.com/browse/MPREb_abc123XYZ")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "album", "MPREb_abc123XYZ", "ytmusic:album:MPREb_abc123XYZ"),
            album,
        )

        val artistChannel = parseDeepLink("https://music.youtube.com/channel/UC1234567890abcdef?si=abc")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "artist", "UC1234567890abcdef", "ytmusic:artist:UC1234567890abcdef"),
            artistChannel,
        )

        val artistBrowse = parseDeepLink("https://music.youtube.com/browse/UC9876543210fedcba")
        assertEquals(
            DeepLinkTarget(ServiceSource.YTM, "artist", "UC9876543210fedcba", "ytmusic:artist:UC9876543210fedcba"),
            artistBrowse,
        )
    }

    @Test
    fun preservesSpotifyDeepLinkParsing() {
        val spTrack = parseDeepLink("https://open.spotify.com/intl-ru/track/4cOdK2wGLETKBW3PvgPWqT?si=123")
        assertEquals(
            DeepLinkTarget(ServiceSource.SPOTIFY, "track", "4cOdK2wGLETKBW3PvgPWqT", "spotify:track:4cOdK2wGLETKBW3PvgPWqT"),
            spTrack,
        )

        val spAlbum = parseDeepLink("https://open.spotify.com/album/4cOdK2wGLETKBW3PvgPWqT")
        assertEquals(
            DeepLinkTarget(ServiceSource.SPOTIFY, "album", "4cOdK2wGLETKBW3PvgPWqT", "spotify:album:4cOdK2wGLETKBW3PvgPWqT"),
            spAlbum,
        )
    }

    @Test
    fun rejectsUnsupportedUrlsSoBrowserFallbackIsPreserved() {
        val unsupported = listOf(
            "https://music.youtube.com/",
            "https://music.youtube.com/explore",
            "https://music.youtube.com/search?q=kavinsky",
            "https://music.youtube.com/browse/FEmusic_explore",
            "https://youtube.com/shorts/abc12345678",
            "https://youtube.com/@somechannel",
            "https://youtu.be/",
            "https://music.youtube.com/watch?v=short",
            "https://example.com/watch?v=dQw4w9WgXcQ",
            "not a url",
            "",
        )
        for (url in unsupported) {
            assertNull("Expected null for unsupported URL: $url", parseDeepLink(url))
        }
    }

    @Test
    fun resolvesDeepLinkActionAcrossAccountStatesAndBrowserFallback() {
        val ytmTrack = parseDeepLink("https://music.youtube.com/watch?v=dQw4w9WgXcQ")!!
        val ytmPlaylist = parseDeepLink("https://music.youtube.com/playlist?list=PL12345")!!
        val spTrack = parseDeepLink("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT")!!

        // No-account state: defer deep link until user signs in
        val noAccount = AccountStatus(spotifyConnected = false, ytmConnected = false)
        assertEquals(
            DeepLinkAction.DeferUntilSignedIn(ytmTrack),
            resolveDeepLinkAction("https://music.youtube.com/watch?v=dQw4w9WgXcQ", noAccount, podcastsEnabled = false),
        )
        assertEquals(
            DeepLinkAction.DeferUntilSignedIn(ytmPlaylist),
            resolveDeepLinkAction("https://music.youtube.com/playlist?list=PL12345", noAccount, podcastsEnabled = false),
        )

        // YTM-only state: YTM track plays, YTM playlist opens page, Spotify link asks to connect Spotify
        val ytmOnly = AccountStatus(spotifyConnected = false, ytmConnected = true)
        assertEquals(
            DeepLinkAction.PlayYtmTrack("dQw4w9WgXcQ"),
            resolveDeepLinkAction("https://music.youtube.com/watch?v=dQw4w9WgXcQ", ytmOnly, podcastsEnabled = false),
        )
        assertEquals(
            DeepLinkAction.OpenPage("ytmusic:playlist:PL12345"),
            resolveDeepLinkAction("https://music.youtube.com/playlist?list=PL12345", ytmOnly, podcastsEnabled = false),
        )
        assertEquals(
            DeepLinkAction.RequireService(ServiceSource.SPOTIFY, spTrack),
            resolveDeepLinkAction("https://open.spotify.com/track/4cOdK2wGLETKBW3PvgPWqT", ytmOnly, podcastsEnabled = false),
        )

        // Spotify-only state: YTM browse page requires YTM account, unsupported URL falls back to browser
        val spotifyOnly = AccountStatus(spotifyConnected = true, ytmConnected = false)
        assertEquals(
            DeepLinkAction.RequireService(ServiceSource.YTM, ytmPlaylist),
            resolveDeepLinkAction("https://music.youtube.com/playlist?list=PL12345", spotifyOnly, podcastsEnabled = false),
        )
        assertEquals(
            DeepLinkAction.OpenInBrowser("https://music.youtube.com/explore"),
            resolveDeepLinkAction("https://music.youtube.com/explore", spotifyOnly, podcastsEnabled = false),
        )
        assertEquals(
            DeepLinkAction.OpenInBrowser("https://music.youtube.com/explore"),
            resolveDeepLinkAction("https://music.youtube.com/explore", noAccount, podcastsEnabled = false),
        )
    }

    @Test
    fun resolvePageLinkRoutePreservesYtmUrisAndMapsLikedMusic() {
        assertEquals(
            playlistRoute("ytmusic:playlist:PL12345"),
            resolvePageLinkRoute("ytmusic:playlist:PL12345", podcastsEnabled = false),
        )
        assertEquals(
            Routes.LikedYtm.route,
            resolvePageLinkRoute("ytmusic:playlist:LM", podcastsEnabled = false),
        )
        assertEquals(
            albumRoute("", "", "ytmusic:album:MPREb_abc123"),
            resolvePageLinkRoute("ytmusic:album:MPREb_abc123", podcastsEnabled = false),
        )
        assertEquals(
            artistRoute("artist", "ytmusic:artist:UC12345"),
            resolvePageLinkRoute("ytmusic:artist:UC12345", podcastsEnabled = false),
        )
        assertTrue(
            resolvePageLinkRoute("spotify:playlist:pl123", podcastsEnabled = false) == playlistRoute("pl123"),
        )
    }
}
