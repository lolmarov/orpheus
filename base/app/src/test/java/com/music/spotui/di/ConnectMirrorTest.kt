package com.music.spotui.di

import com.music.spotui.data.local.ClipVideoType
import com.music.spotui.data.local.EventKind
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.local.ListeningSessionTracker
import com.music.spotui.data.local.PlaybackDelivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectMirrorTest {

    @Test
    fun `onWeb and onLocal stop on offline or preferOffline ALWAYS pause buffered Web Player before unmuting`() {
        // Ordering 1: onWeb detects offline/preferOffline while buffered Spotify playback is active.
        val webStop = MirrorRules.planStop(
            pauseRequested = true,
            wantPaused = false,
            webPaused = false,
            playsElsewhere = false,
            pauseSucceeded = true,
        )
        assertTrue(webStop.shouldPausePage)
        assertTrue(webStop.shouldUnmutePage)
        assertTrue(webStop.shouldRestoreQuality)

        // Ordering 2: onLocal detects !eligible (preferOffline/offline) even if wantPaused was briefly true while web state is still playing!
        val localStopWithPlayingWeb = MirrorRules.planStop(
            pauseRequested = true,
            wantPaused = true,
            webPaused = false,
            playsElsewhere = false,
            pauseSucceeded = true,
        )
        assertTrue(localStopWithPlayingWeb.shouldPausePage)
        assertTrue(localStopWithPlayingWeb.shouldUnmutePage)

        // If pause fails while Web Player is still playing locally, NEVER unmute (avoid second audio)!
        val failedPauseStop = MirrorRules.planStop(
            pauseRequested = true,
            wantPaused = false,
            webPaused = false,
            playsElsewhere = false,
            pauseSucceeded = false,
        )
        assertTrue(failedPauseStop.shouldPausePage)
        assertFalse(failedPauseStop.shouldUnmutePage)

        // If another Connect device took playback, NEVER pause that remote device.
        val elsewhereStop = MirrorRules.planStop(
            pauseRequested = true,
            wantPaused = false,
            webPaused = false,
            playsElsewhere = true,
            pauseSucceeded = null,
        )
        assertFalse(elsewhereStop.shouldPausePage)
        assertTrue(elsewhereStop.shouldUnmutePage)

        // PLAN.MD § 5.3: downloaded Spotify files keep local history only and never launch a hidden Web Player.
        val id = "4uLU6hMCjMI75M1A2tKUQC"
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, id, on = false, dataSaver = false, downloads = true, online = true, preferOffline = false))
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, id, on = true, dataSaver = false, downloads = true, online = true, preferOffline = true))
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, id, on = false, dataSaver = false, downloads = true, online = true, preferOffline = true, privateSession = true))
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, id, on = false, dataSaver = true, downloads = true, online = true, preferOffline = true))
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, id, on = false, dataSaver = false, downloads = true, online = false, preferOffline = true))
        assertFalse(MirrorRules.eligible(MirrorRules.Origin.DOWNLOAD, "ytm:dQw4w9WgXcQ", on = false, dataSaver = false, downloads = true, online = true, preferOffline = true))
        // Extension streams keep Connect mirroring intact when allowed.
        assertTrue(MirrorRules.eligible(MirrorRules.Origin.AUDIO_SOURCE, id, on = true, dataSaver = false))
    }

    @Test
    fun `classifyLocalPlayback keeps single catalog attribution for extension and offline audio`() {
        val ytmExt = com.music.spotui.data.local.classifyLocalPlayback(
            ytmVid = "dQw4w9WgXcQ",
            spotifyTrackId = "4uLU6hMCjMI75M1A2tKUQC",
            uriScheme = "ext-audio",
            isOfflineFile = false,
        )
        assertEquals(ListeningCatalog.YTM to PlaybackDelivery.EXTENSION, ytmExt)

        val spExt = com.music.spotui.data.local.classifyLocalPlayback(
            ytmVid = "   ",
            spotifyTrackId = "4uLU6hMCjMI75M1A2tKUQC",
            uriScheme = "ext-audio",
            isOfflineFile = false,
        )
        assertEquals(ListeningCatalog.SPOTIFY to PlaybackDelivery.EXTENSION, spExt)

        val localOnly = com.music.spotui.data.local.classifyLocalPlayback(
            ytmVid = null,
            spotifyTrackId = "",
            uriScheme = "file",
            isOfflineFile = true,
        )
        assertEquals(ListeningCatalog.LOCAL to PlaybackDelivery.LOCAL_FILE, localOnly)
    }

    @Test
    fun `trackListen preserves continuity across online stream to offline file 18s plus 17s without double counting`() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(minPlayedMs = 30_000L, onRecord = { recorded += it })

        // 18s online stream
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:t1",
            title = "Song 1",
            artist = "Artist 1",
            artists = listOf("Artist 1"),
            album = "Album 1",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 1_000L,
            wallNowMs = 100_000L,
        )
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:t1",
            title = "Song 1",
            artist = "Artist 1",
            artists = listOf("Artist 1"),
            album = "Album 1",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.ONLINE,
            durationMs = 200_000L,
            positionMs = 18_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            elapsedNowMs = 19_000L,
            wallNowMs = 118_000L,
        )

        // Transitions to downloaded local file at 18_000 ms for 17 more seconds (official clip visible for last 10s).
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:t1",
            title = "Song 1",
            artist = "Artist 1",
            artists = listOf("Artist 1"),
            album = "Album 1",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.OFFLINE,
            durationMs = 200_000L,
            positionMs = 25_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            elapsedNowMs = 26_000L,
            wallNowMs = 125_000L,
        )
        tracker.onTick(
            profileId = "p1",
            trackKey = "spotify:track:t1",
            title = "Song 1",
            artist = "Artist 1",
            artists = listOf("Artist 1"),
            album = "Album 1",
            cover = "",
            catalog = ListeningCatalog.SPOTIFY,
            delivery = PlaybackDelivery.OFFLINE,
            durationMs = 200_000L,
            positionMs = 35_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = true,
            clipVideoType = ClipVideoType.OFFICIAL,
            elapsedNowMs = 36_000L,
            wallNowMs = 135_000L,
        )
        tracker.flush(elapsedNowMs = 36_000L, wallNowMs = 135_000L)

        assertEquals(1, recorded.size)
        val ev = recorded.single()
        assertEquals(EventKind.MUSIC, ev.kind)
        // 18s + 17s = 35s total (NO double counting of clip time!)
        assertEquals(35_000L, ev.playedMs)
        assertEquals(10_000L, ev.visibleOfficialClipMs)
    }

    @Test
    fun `local downloaded episode is flagged as episode and never recorded into music tops`() {
        val recorded = mutableListOf<ListeningEvent>()
        val tracker = ListeningSessionTracker(minPlayedMs = 30_000L, onRecord = { recorded += it })

        val resolvedLocalEpisodeKey = OnlinePlaybackLogic.resolveLocalPlaybackUri(
            ytmVideoId = null,
            spotifyTrackId = "",
            offlineEpisodeId = "ep42",
            localTrackId = 999L,
        )
        assertEquals("spotify:episode:ep42", resolvedLocalEpisodeKey)

        tracker.onTick(
            profileId = "p1",
            trackKey = resolvedLocalEpisodeKey,
            title = "Podcast Ep 42",
            artist = "Show",
            artists = listOf("Show"),
            album = "Show",
            cover = "",
            catalog = ListeningCatalog.LOCAL,
            delivery = PlaybackDelivery.OFFLINE,
            durationMs = 600_000L,
            positionMs = 0L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            isEpisode = true,
            elapsedNowMs = 1_000L,
            wallNowMs = 100_000L,
        )
        tracker.onTick(
            profileId = "p1",
            trackKey = resolvedLocalEpisodeKey,
            title = "Podcast Ep 42",
            artist = "Show",
            artists = listOf("Show"),
            album = "Show",
            cover = "",
            catalog = ListeningCatalog.LOCAL,
            delivery = PlaybackDelivery.OFFLINE,
            durationMs = 600_000L,
            positionMs = 35_000L,
            isPlaying = true,
            isBuffering = false,
            visibleOfficialClip = false,
            isEpisode = true,
            elapsedNowMs = 36_000L,
            wallNowMs = 135_000L,
        )
        tracker.flush(36_000L, 135_000L)
        assertTrue(recorded.isEmpty())
    }
}
