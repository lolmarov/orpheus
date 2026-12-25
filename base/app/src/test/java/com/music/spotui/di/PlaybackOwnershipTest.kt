package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackOwnershipTest {

    @Test
    fun passiveSpotifySnapshotDuringYtmPlaybackNeverStealsOwnership() {
        val guard = PlaybackOwnershipGuard()
        val ytmOwner = guard.claim(
            catalog = PlaybackCatalog.YTM,
            queueId = "ytmusic:collection:liked",
            itemIndex = 12,
            trackKey = "ytmusic:track:testdrive12",
            playIntent = true,
        )

        val decision = guard.evaluateSpotifySnapshot(
            mirrorRunning = false,
            isPaused = false,
            isMuted = false,
            isBuffering = false,
            yieldAllowedByNetwork = true,
            inLocalGraceWindow = false,
            sameAsBeforeLocal = false,
            alreadyRepaused = false,
            explicitTransferToThisDevice = false,
        )

        assertEquals(SpotifySnapshotDecision.IGNORE_PASSIVE_OTHER_DEVICE, decision)
        assertEquals(ytmOwner.catalog, guard.current().catalog)
        assertEquals(ytmOwner.trackKey, guard.current().trackKey)
    }

    @Test
    fun explicitSpotifyTransferToThisDeviceAllowsYield() {
        val guard = PlaybackOwnershipGuard()
        guard.claim(
            catalog = PlaybackCatalog.YTM,
            queueId = "ytmusic:collection:liked",
            itemIndex = 12,
            trackKey = "ytmusic:track:testdrive12",
            playIntent = true,
        )

        val decision = guard.evaluateSpotifySnapshot(
            mirrorRunning = false,
            isPaused = false,
            isMuted = false,
            isBuffering = false,
            yieldAllowedByNetwork = true,
            inLocalGraceWindow = false,
            sameAsBeforeLocal = false,
            alreadyRepaused = false,
            explicitTransferToThisDevice = true,
        )

        assertEquals(SpotifySnapshotDecision.YIELD_TO_EXPLICIT_TRANSFER, decision)
    }

    @Test
    fun nextFromIdleAfterTwoErrorsPreparesExactlyOnceAndRespectsPlayIntent() {
        val plan = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 407,
            currentIndex = 11, // item 12/407 (Test Drive)
            isNext = true,
            repeatMode = LocalRepeat.OFF,
            playIntent = true,
            explicitPause = false,
        )
        assertTrue(plan.accepted)
        assertEquals(12, plan.targetIndex) // item 13/407
        assertEquals(0L, plan.targetPositionMs)
        assertTrue("STATE_IDLE requires single prepare()", plan.shouldPrepare)
        assertTrue("play intent preserved", plan.shouldPlay)
    }

    @Test
    fun nextFromIdleAfterExplicitPauseDoesNotAutoStartAudio() {
        val plan = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 10,
            currentIndex = 2,
            isNext = true,
            repeatMode = LocalRepeat.OFF,
            playIntent = true,
            explicitPause = true,
        )
        assertTrue(plan.accepted)
        assertEquals(3, plan.targetIndex)
        assertTrue(plan.shouldPrepare)
        assertFalse("Explicit pause must never auto-start audio", plan.shouldPlay)
    }

    @Test
    fun nextAtEndOfQueueRespectsRepeatMode() {
        val noRepeat = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 3,
            currentIndex = 2,
            isNext = true,
            repeatMode = LocalRepeat.OFF,
            playIntent = true,
            explicitPause = false,
        )
        assertFalse(noRepeat.accepted)
        assertEquals("end_of_queue", noRepeat.reason)

        val repeatAll = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 3,
            currentIndex = 2,
            isNext = true,
            repeatMode = LocalRepeat.ALL,
            playIntent = true,
            explicitPause = false,
        )
        assertTrue(repeatAll.accepted)
        assertEquals(0, repeatAll.targetIndex)
        assertTrue(repeatAll.shouldPrepare)
        assertTrue(repeatAll.shouldPlay)
    }

    @Test
    fun previousFromIdleRestartsOrStepsBackWithPrepare() {
        val restart = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 5,
            currentIndex = 2,
            isNext = false,
            repeatMode = LocalRepeat.OFF,
            playIntent = true,
            explicitPause = false,
            currentPositionMs = 5_000L,
        )
        assertTrue(restart.accepted)
        assertEquals(2, restart.targetIndex)
        assertEquals(0L, restart.targetPositionMs)
        assertTrue(restart.shouldPrepare)

        val stepBack = PlaybackOwnershipGuard.planTransportCommand(
            isIdle = true,
            mediaItemCount = 5,
            currentIndex = 2,
            isNext = false,
            repeatMode = LocalRepeat.OFF,
            playIntent = true,
            explicitPause = false,
            currentPositionMs = 1_200L,
        )
        assertTrue(stepBack.accepted)
        assertEquals(1, stepBack.targetIndex)
        assertTrue(stepBack.shouldPrepare)
    }

    @Test
    fun staleTransitionGenerationIsRejectedAfterNewCommand() {
        val guard = PlaybackOwnershipGuard()
        val first = guard.claim(PlaybackCatalog.YTM, "ytmusic:liked", 0, "ytmusic:track:A", playIntent = true)
        val genAfterUserNext = guard.advanceCommandGen()

        assertFalse(guard.isTransitionCurrent(first.transitionGen))
        assertFalse(guard.updateItem(first.transitionGen, 1, "ytmusic:track:B"))
        assertTrue(guard.isTransitionCurrent(genAfterUserNext))
        assertTrue(guard.updateItem(genAfterUserNext, 1, "ytmusic:track:B"))
    }

    @Test
    fun standaloneSearchResultHasUnknownContextAndNeverBuildsForeignQueue() {
        val engine = PlaybackRecoveryEngine()
        engine.startRun(
            accountKey = "acc1",
            contextKey = "",
            contextUri = "",
            contextName = "",
            catalog = PlaybackCatalog.YTM,
            orderedTracks = listOf(RecoveryTrack("ytm:searchOnly", hasReadableLocalCopy = false)),
            currentIndex = 0,
            positionMs = 14_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
            standaloneSearch = true,
        )
        assertEquals(
            RecoveryDecision.PauseWithResume("ytm:searchOnly", 14_000L, RecoveryPauseReason.UNKNOWN_CONTEXT),
            engine.evaluateAt(nowMs = 20_000L, networkAvailable = false, playbackStalled = true).let {
                // Start stall at 20_000 -> expires at 40_000
                engine.evaluateAt(nowMs = 40_000L, networkAvailable = false, playbackStalled = true)
            },
        )
    }

    @Test
    fun sameTitleForeignDownloadNeverMatchesTargetTrackId() {
        val foreignSpotifyDownloads = setOf("spotify:4uLU6hMCjMI75M1A2tKUQC")
        assertFalse(PlaybackOwnershipGuard.hasExactLocalCopy("ytm:dQw4w9WgXcQ", foreignSpotifyDownloads))
        assertTrue(PlaybackOwnershipGuard.hasExactLocalCopy("ytm:dQw4w9WgXcQ", setOf("ytm:dQw4w9WgXcQ")))
    }
}
