package com.music.spotui.di

import app.myspoti.api.ItemKind
import app.myspoti.api.NowPlaying
import app.myspoti.api.PlayerRestrictions
import app.myspoti.api.PlayerState
import app.myspoti.api.Repeat
import app.myspoti.host.android.MediaSessionCoverLogic
import app.myspoti.host.android.NowPlayingInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaSessionPositionAndTransitionTest {

    private fun state(
        uri: String = "spotify:track:punk",
        durationMs: Long = 200_000L,
        positionMs: Long = 80_911L,
        timestampMs: Long = 1_000_000L,
        isPaused: Boolean = false,
        isBuffering: Boolean = false,
        speed: Double = 1.0,
    ) = PlayerState(
        item = NowPlaying(
            kind = ItemKind.TRACK,
            uri = uri,
            uid = "uid-1",
            name = "PUNK TACTICS",
            artists = emptyList(),
            album = null,
            imageUrl = null,
            durationMs = durationMs,
        ),
        contextUri = "spotify:playlist:1",
        isPaused = isPaused,
        isBuffering = isBuffering,
        positionMs = positionMs,
        timestampMs = timestampMs,
        speed = speed,
        shuffle = false,
        repeat = Repeat.OFF,
        restrictions = PlayerRestrictions(),
    )

    @Test
    fun `resolveOnlinePositionUpdate does not extrapolate while buffering, stalled, or paused`() {
        val baseTs = 1_000_000L
        val nowLater = baseTs + 4_500L

        val buffering = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(positionMs = 80_911L, timestampMs = baseTs, isBuffering = true),
            nowWallMs = nowLater,
            predictedPositionMs = 80_911L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = true,
            soundStalled = false,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = baseTs - 500L,
        )
        assertTrue(buffering.acceptSnapshot)
        assertEquals(80_911L, buffering.reportedPositionMs)

        val stalled = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(positionMs = 119_632L, timestampMs = baseTs, isBuffering = false),
            nowWallMs = nowLater,
            predictedPositionMs = 119_632L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = true,
            soundStalled = true,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = baseTs - 500L,
        )
        assertTrue(stalled.acceptSnapshot)
        assertEquals(119_632L, stalled.reportedPositionMs)

        val paused = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(positionMs = 703L, timestampMs = baseTs, isPaused = true),
            nowWallMs = nowLater,
            predictedPositionMs = 703L,
            wasPlaying = false,
            nowPlaying = false,
            wasBuffering = false,
            nowBuffering = false,
            soundStalled = false,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = baseTs - 500L,
        )
        assertTrue(paused.acceptSnapshot)
        assertEquals(703L, paused.reportedPositionMs)

        val running = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(positionMs = 10_000L, timestampMs = baseTs, isPaused = false, isBuffering = false),
            nowWallMs = baseTs + 1_200L,
            predictedPositionMs = 10_000L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = false,
            soundStalled = false,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = baseTs - 500L,
        )
        assertTrue(running.acceptSnapshot)
        assertEquals(11_200L, running.reportedPositionMs)
    }

    @Test
    fun `resolveOnlinePositionUpdate rejects stale older timestamp on same URI unless seeking`() {
        val stale = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(uri = "spotify:track:punk", positionMs = 80_911L, timestampMs = 999_000L),
            nowWallMs = 1_000_500L,
            predictedPositionMs = 83_843L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = false,
            soundStalled = false,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = 1_000_000L,
        )
        assertFalse(stale.acceptSnapshot)
        assertFalse(stale.applyPosition)
        assertTrue(stale.staleRejected)
        assertNull(stale.rollbackDiagnostic)

        val whileSeeking = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(uri = "spotify:track:punk", positionMs = 80_911L, timestampMs = 999_000L),
            nowWallMs = 1_000_500L,
            predictedPositionMs = 83_843L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = false,
            soundStalled = false,
            seeking = true,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = 1_000_000L,
        )
        assertTrue(whileSeeking.acceptSnapshot)
        assertFalse(whileSeeking.staleRejected)
        assertFalse(whileSeeking.applyPosition)
    }

    @Test
    fun `resolveOnlinePositionUpdate resets baseline on track change`() {
        val changed = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(uri = "spotify:track:alright", positionMs = 703L, timestampMs = 900_000L, isBuffering = true),
            nowWallMs = 1_000_500L,
            predictedPositionMs = 121_245L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = true,
            soundStalled = false,
            seeking = false,
            trackChanged = true,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = 1_000_000L,
        )
        assertTrue(changed.acceptSnapshot)
        assertTrue(changed.applyPosition)
        assertFalse(changed.staleRejected)
        assertEquals(703L, changed.reportedPositionMs)
        assertNull(changed.rollbackDiagnostic)
    }

    @Test
    fun `resolveOnlinePositionUpdate applies genuine newer-timestamp rollback honestly and logs diagnostic`() {
        val rollback = OnlinePlaybackLogic.resolveOnlinePositionUpdate(
            state = state(uri = "spotify:track:punk", positionMs = 80_911L, timestampMs = 1_002_000L, isBuffering = true),
            nowWallMs = 1_002_100L,
            predictedPositionMs = 83_843L,
            wasPlaying = true,
            nowPlaying = true,
            wasBuffering = false,
            nowBuffering = true,
            soundStalled = false,
            seeking = false,
            trackChanged = false,
            lastStateUri = "spotify:track:punk",
            lastStateTimestampMs = 1_000_000L,
        )
        assertTrue(rollback.acceptSnapshot)
        assertTrue(rollback.applyPosition)
        assertFalse(rollback.staleRejected)
        assertEquals(80_911L, rollback.reportedPositionMs)
        val diag = rollback.rollbackDiagnostic
        assertNotNull(diag)
        assertTrue(diag!!.contains("raw=80911"))
        assertTrue(diag.contains("predicted=83843"))
        assertTrue(diag.contains("tsDelta=2000"))
        assertTrue(diag.contains("buf=true"))
        assertTrue(diag.contains("stalled=false"))
    }

    @Test
    fun `shouldSkipListenHistory guards against ads, interruptions, and blank titles`() {
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = true, key = "spotify:track:abc", title = "Song"))
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "spotify:ad", title = "Advertisement"))
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "spotify:ad:123", title = "Ad"))
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "SPOTIFY:INTERRUPTION:xyz", title = "Break"))
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "spotify:track:abc", title = "   "))
        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "spotify:track:abc", title = null))
        assertFalse(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = false, key = "spotify:track:abc", title = "Alright"))
    }

    @Test
    fun `resolveTransientCoverUrl preserves cover on blank or same-track glitches and clears on ad or new track`() {
        val lastId = "spotify:track:punk"
        val lastCover = "https://i.scdn.co/image/cover1"

        // Same non-ad track temporarily missing cover -> preserve previous cover
        assertEquals(
            lastCover,
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = "spotify:track:punk",
                title = "PUNK TACTICS",
                coverUrl = null,
                lastNonAdTrackId = lastId,
                lastNonAdCoverUrl = lastCover,
            ),
        )

        // Blank title transient glitch -> preserve previous cover
        assertEquals(
            lastCover,
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = "",
                title = "   ",
                coverUrl = "",
                lastNonAdTrackId = lastId,
                lastNonAdCoverUrl = lastCover,
            ),
        )

        // Confirmed ad -> do not show previous song's cover
        assertNull(
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = NowPlayingInfo.AD_ID,
                title = "Advertisement",
                coverUrl = null,
                lastNonAdTrackId = lastId,
                lastNonAdCoverUrl = lastCover,
            ),
        )

        // Genuinely new non-ad track with non-blank title and no cover -> null
        assertNull(
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = "spotify:track:alright",
                title = "Alright",
                coverUrl = null,
                lastNonAdTrackId = lastId,
                lastNonAdCoverUrl = lastCover,
            ),
        )
    }

    @Test
    fun `resolveCardNotification preserves musical card across track to ad to empty to next track`() {
        val track1Cover = "https://i.scdn.co/image/track1"
        val track2Cover = "https://i.scdn.co/image/track2"

        // 1. Confirmed musical track playing
        val step1 = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = false,
            adLabel = "Реклама",
            incomingId = "spotify:track:one",
            incomingTitle = "PUNK TACTICS",
            incomingArtist = "Joey Valence & Brae",
            incomingAlbum = "PUNK TACTICS",
            incomingCoverUrl = track1Cover,
            incomingDurationMs = 180_000L,
            incomingPositionMs = 42_000L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = true,
            incomingEpisode = false,
            lastMusicalCard = OnlinePlaybackLogic.MusicalCardSnapshot(),
            lastNonAdCoverTrackId = "",
            lastNonAdCoverUrl = null,
        )
        assertTrue(step1.hasMusicalCard)
        assertFalse(step1.adStatusActive)
        assertEquals("spotify:track:one", step1.id)
        assertEquals("PUNK TACTICS", step1.title)
        assertEquals("Joey Valence & Brae", step1.artist)
        assertEquals(track1Cover, step1.coverUrl)

        // 2. 10s ad arrives -> keep previous musical card, artist, cover, and non-ad identity while signaling adStatusActive
        val step2 = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = true,
            adLabel = "Реклама",
            incomingId = "spotify:track:one",
            incomingTitle = "PUNK TACTICS",
            incomingArtist = "Joey Valence & Brae",
            incomingAlbum = "PUNK TACTICS",
            incomingCoverUrl = track1Cover,
            incomingDurationMs = 180_000L,
            incomingPositionMs = 42_000L,
            incomingPlaying = false,
            incomingBuffering = false,
            incomingLiked = true,
            incomingEpisode = false,
            lastMusicalCard = step1.updatedLastCard,
            lastNonAdCoverTrackId = "spotify:track:one",
            lastNonAdCoverUrl = track1Cover,
        )
        assertTrue(step2.hasMusicalCard)
        assertTrue(step2.adStatusActive)
        assertEquals("spotify:track:one", step2.id)
        assertEquals("PUNK TACTICS", step2.title)
        assertEquals("Joey Valence & Brae", step2.artist)
        assertEquals(track1Cover, step2.coverUrl)
        assertFalse(step2.playing)

        // 3. Empty engine snapshot after ad -> still keep last confirmed musical card intact
        val step3 = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = false,
            adLabel = "Реклама",
            incomingId = "",
            incomingTitle = "",
            incomingArtist = "",
            incomingAlbum = "",
            incomingCoverUrl = null,
            incomingDurationMs = 0L,
            incomingPositionMs = 0L,
            incomingPlaying = false,
            incomingBuffering = true,
            incomingLiked = true,
            incomingEpisode = false,
            lastMusicalCard = step2.updatedLastCard,
            lastNonAdCoverTrackId = "spotify:track:one",
            lastNonAdCoverUrl = track1Cover,
        )
        assertTrue(step3.hasMusicalCard)
        assertFalse(step3.adStatusActive)
        assertEquals("spotify:track:one", step3.id)
        assertEquals("PUNK TACTICS", step3.title)
        assertEquals("Joey Valence & Brae", step3.artist)
        assertEquals(track1Cover, step3.coverUrl)

        // 4. Next confirmed musical track arrives -> replace card with next track
        val step4 = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = false,
            adLabel = "Реклама",
            incomingId = "spotify:track:two",
            incomingTitle = "Alright",
            incomingArtist = "Kendrick Lamar",
            incomingAlbum = "To Pimp a Butterfly",
            incomingCoverUrl = track2Cover,
            incomingDurationMs = 219_000L,
            incomingPositionMs = 500L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = false,
            incomingEpisode = false,
            lastMusicalCard = step3.updatedLastCard,
            lastNonAdCoverTrackId = "spotify:track:one",
            lastNonAdCoverUrl = track1Cover,
        )
        assertTrue(step4.hasMusicalCard)
        assertFalse(step4.adStatusActive)
        assertEquals("spotify:track:two", step4.id)
        assertEquals("Alright", step4.title)
        assertEquals("Kendrick Lamar", step4.artist)
        assertEquals(track2Cover, step4.coverUrl)
        assertTrue(step4.playing)
    }

    @Test
    fun `cold start into ad uses neutral ad status and skips history and saveLastTrack`() {
        val coldAd = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = true,
            adLabel = "Реклама",
            incomingId = "",
            incomingTitle = "",
            incomingArtist = "",
            incomingAlbum = "",
            incomingCoverUrl = null,
            incomingDurationMs = 0L,
            incomingPositionMs = 0L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = false,
            incomingEpisode = false,
            lastMusicalCard = OnlinePlaybackLogic.MusicalCardSnapshot(),
            lastNonAdCoverTrackId = "",
            lastNonAdCoverUrl = null,
        )
        assertFalse(coldAd.hasMusicalCard)
        assertTrue(coldAd.adStatusActive)
        assertEquals(NowPlayingInfo.AD_ID, coldAd.id)
        assertEquals("Реклама", coldAd.title)
        assertEquals("", coldAd.artist)
        assertNull(coldAd.coverUrl)
        assertFalse(coldAd.playing)
        assertFalse(coldAd.updatedLastCard.hasConfirmedTrack)

        assertTrue(OnlinePlaybackLogic.shouldSkipListenHistory(adPlaying = true, key = coldAd.id, title = coldAd.title))
        assertTrue(OnlinePlaybackLogic.shouldSkipSaveLastTrack(adPlaying = true, uri = coldAd.id, title = coldAd.title))
        assertTrue(OnlinePlaybackLogic.shouldSkipSaveLastTrack(adPlaying = false, uri = "", title = "Реклама"))
        assertTrue(OnlinePlaybackLogic.shouldSkipSaveLastTrack(adPlaying = false, uri = "spotify:track:x", title = "   "))
        assertFalse(OnlinePlaybackLogic.shouldSkipSaveLastTrack(adPlaying = false, uri = "spotify:track:x", title = "Alright"))
    }

    @Test
    fun `decidePreviousAction matches 3000ms boundary across all players`() {
        assertEquals(PreviousStepAction.GO_PREVIOUS, decidePreviousAction(2_999L))
        assertEquals(PreviousStepAction.RESTART_CURRENT, decidePreviousAction(3_000L))
        assertEquals(PreviousStepAction.RESTART_CURRENT, decidePreviousAction(3_001L))
    }
}
