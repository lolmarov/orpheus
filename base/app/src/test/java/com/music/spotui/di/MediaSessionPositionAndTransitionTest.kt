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
}
