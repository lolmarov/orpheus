package com.music.spotui.data.offline

import com.music.spotui.di.OfflineSwitchLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSwitchControllerTest {
    @Test fun nonAudioSingleErrorDoesNotTripBurstButTwoInWindowDo() {
        val burst = NetworkErrorBurst(windowMs = 4_000L, threshold = 2)
        assertFalse(burst.record("apresolve.spotify.com", "net::ERR_CONNECTION_RESET", 1_000L))
        assertTrue(burst.record("gew4-spclient.spotify.com", "net::ERR_CONNECTION_RESET", 2_500L))
    }

    @Test fun singleErrorAfterWindowExpiresDoesNotTrip() {
        val burst = NetworkErrorBurst(windowMs = 4_000L, threshold = 2)
        assertFalse(burst.record("apresolve.spotify.com", "net::ERR_CONNECTION_RESET", 1_000L))
        assertFalse(burst.record("open.spotify.com", "net::ERR_CONNECTION_RESET", 6_500L))
    }

    @Test fun hardOfflineErrorsAreDistinguishedFromTransientResets() {
        val burst = NetworkErrorBurst(windowMs = 4_000L, threshold = 2)
        assertTrue(burst.isHardOfflineError("net::ERR_INTERNET_DISCONNECTED"))
        assertTrue(burst.isHardOfflineError("net::ERR_ADDRESS_UNREACHABLE"))
        assertTrue(burst.isHardOfflineError("net::ERR_NAME_NOT_RESOLVED"))
        assertFalse(burst.isHardOfflineError("net::ERR_CONNECTION_RESET"))
        assertFalse(burst.isHardOfflineError("net::ERR_CONNECTION_CLOSED"))
    }

    @Test fun audioCdnOrDisconnectedErrorTripsImmediately() {
        val burst = NetworkErrorBurst(windowMs = 4_000L, threshold = 2)
        assertTrue(burst.record("audio-fa-tls13.spotifycdn.com", "net::ERR_CONNECTION_RESET", 1_000L))
        assertTrue(burst.record("open.spotify.com", "net::ERR_INTERNET_DISCONNECTED", 1_100L))
    }

    @Test fun localPlayerNeverYieldsWhenOfflineOrAutoOfflineOrEngineBuffering() {
        assertFalse(OfflineSwitchLogic.shouldYieldLocalToEngine(isAutoOffline = true, isEffectivelyOnline = true, isEngineBuffering = false))
        assertFalse(OfflineSwitchLogic.shouldYieldLocalToEngine(isAutoOffline = false, isEffectivelyOnline = false, isEngineBuffering = false))
        assertFalse(OfflineSwitchLogic.shouldYieldLocalToEngine(isAutoOffline = false, isEffectivelyOnline = true, isEngineBuffering = true))
        assertTrue(OfflineSwitchLogic.shouldYieldLocalToEngine(isAutoOffline = false, isEffectivelyOnline = true, isEngineBuffering = false))
    }

    @Test fun switchPositionUsesPendingSeekTargetWhenPresent() {
        assertEquals(56_747L, OfflineSwitchLogic.effectiveSwitchPositionMs(currentPositionMs = 18_000L, seekTargetMs = 56_747L))
        assertEquals(18_000L, OfflineSwitchLogic.effectiveSwitchPositionMs(currentPositionMs = 18_000L, seekTargetMs = null))
        assertEquals(0L, OfflineSwitchLogic.effectiveSwitchPositionMs(currentPositionMs = -500L, seekTargetMs = null))
    }

    @Test fun onlineRestorePolicyRespectsPlaylistToggle() {
        assertTrue(OfflineSwitchLogic.shouldRestoreOnlineAfterTrack(isPreferOffline = false, isOnline = true))
        assertFalse(OfflineSwitchLogic.shouldRestoreOnlineAfterTrack(isPreferOffline = true, isOnline = true))
        assertFalse(OfflineSwitchLogic.shouldRestoreOnlineAfterTrack(isPreferOffline = false, isOnline = false))
    }

    @Test fun restoreOnlineOnTrackSwitchCoversAllEntryPathsSafely() {
        assertTrue(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = true,
                contextUri = "spotify:collection:tracks",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertTrue(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = false,
                contextUri = "spotify:collection:tracks",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertTrue(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = true,
                contextUri = "",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = false,
                contextUri = "",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = false,
                isAutoOffline = true,
                contextUri = "spotify:collection:tracks",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = true,
                contextUri = "spotify:collection:tracks",
                isPreferOffline = true,
                isOnline = true,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = true,
                contextUri = "spotify:collection:tracks",
                isPreferOffline = false,
                isOnline = false,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = false,
                contextUri = com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI,
                isPreferOffline = false,
                isOnline = true,
            ),
        )
        assertFalse(
            OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
                isLocalDownloadedTrack = true,
                isAutoOffline = true,
                contextUri = "orpheus:aidj:live",
                isPreferOffline = false,
                isOnline = true,
            ),
        )
    }

    @Test fun readableCopyVerificationRejectsMissingOrZeroByteFiles() {
        val dir = java.nio.file.Files.createTempDirectory("recovery-copy-test").toFile()
        try {
            val missing = java.io.File(dir, "missing.flac")
            assertFalse(OfflineSwitchLogic.isReadableAudioFile(missing))

            val empty = java.io.File(dir, "empty.flac").apply { createNewFile() }
            assertFalse(OfflineSwitchLogic.isReadableAudioFile(empty))

            val valid = java.io.File(dir, "valid.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
            assertTrue(OfflineSwitchLogic.isReadableAudioFile(valid))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun exactTwentySecondStallBoundaryDoesNotResetOnPolls() {
        val engine = com.music.spotui.di.PlaybackRecoveryEngine()
        engine.startRun(
            accountKey = "acc1",
            contextKey = "ytmusic:playlist:demo",
            contextUri = "ytmusic:playlist:demo",
            contextName = "Demo",
            catalog = com.music.spotui.di.PlaybackCatalog.YTM,
            orderedTracks = listOf(
                com.music.spotui.di.RecoveryTrack("ytm:A", hasReadableLocalCopy = false),
                com.music.spotui.di.RecoveryTrack("ytm:B", hasReadableLocalCopy = true),
            ),
            currentIndex = 0,
            positionMs = 42_000L,
            playIntent = true,
            repeatMode = com.music.spotui.di.LocalRepeat.OFF,
        )

        // Start stall at t = 1_000
        val start = engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true)
        assertTrue(start is com.music.spotui.di.RecoveryDecision.WaitForNetwork)
        // Repeated network probes / polls must NOT reset startedAtElapsedMs
        val mid = engine.evaluateAt(10_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(1_000L, (mid as com.music.spotui.di.RecoveryDecision.WaitForNetwork).startedAtElapsedMs)
        // 19.9s (20_900) -> still waiting with 100ms remaining
        val at19_9 = engine.evaluateAt(20_900L, networkAvailable = false, playbackStalled = true)
        assertTrue(at19_9 is com.music.spotui.di.RecoveryDecision.WaitForNetwork)
        assertEquals(100L, (at19_9 as com.music.spotui.di.RecoveryDecision.WaitForNetwork).remainingMs)
        // 20.0s (21_000) -> exact expiry, advance to next downloaded track in same queue
        val at20_0 = engine.evaluateAt(21_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(com.music.spotui.di.RecoveryDecision.AdvanceToDownloadedIndex(1, "ytm:B", 0L), at20_0)
        // 20.1s (21_100) -> also expired
        val at20_1 = engine.evaluateAt(21_100L, networkAvailable = false, playbackStalled = true)
        assertEquals(com.music.spotui.di.RecoveryDecision.AdvanceToDownloadedIndex(1, "ytm:B", 0L), at20_1)
    }

    @Test fun manualNextOrAccountSwitchOrStaleRunCancelsRecoverySafely() {
        val engine = com.music.spotui.di.PlaybackRecoveryEngine()
        val run1 = engine.startRun(
            accountKey = "acc1",
            contextKey = "ytmusic:playlist:demo",
            contextUri = "ytmusic:playlist:demo",
            contextName = "Demo",
            catalog = com.music.spotui.di.PlaybackCatalog.YTM,
            orderedTracks = listOf(
                com.music.spotui.di.RecoveryTrack("ytm:A", hasReadableLocalCopy = false),
                com.music.spotui.di.RecoveryTrack("ytm:B", hasReadableLocalCopy = false),
            ),
            currentIndex = 0,
            positionMs = 15_000L,
            playIntent = true,
            repeatMode = com.music.spotui.di.LocalRepeat.OFF,
        )

        engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true)
        // Manual Next resets episode for track B
        engine.updateCurrentTrackInRun(currentIndex = 1, trackId = "ytm:B", positionMs = 0L, playIntent = true)
        assertEquals(null, engine.currentEpisode().startedAtElapsedMs)

        // Account switch starts a new run -> stale HTTP callback with run1.runId is rejected
        val run2 = engine.startRun(
            accountKey = "acc2",
            contextKey = "ytmusic:playlist:other",
            contextUri = "ytmusic:playlist:other",
            contextName = "Other",
            catalog = com.music.spotui.di.PlaybackCatalog.YTM,
            orderedTracks = listOf(com.music.spotui.di.RecoveryTrack("ytm:C", hasReadableLocalCopy = false)),
            currentIndex = 0,
            positionMs = 0L,
            playIntent = true,
            repeatMode = com.music.spotui.di.LocalRepeat.OFF,
        )
        assertFalse(engine.isRunCurrent(run1.runId))
        assertTrue(engine.isRunCurrent(run2.runId))
    }

    @Test fun lateNetworkRestoreAfterPausedWithResumeNeverAutoStartsAudio() {
        val engine = com.music.spotui.di.PlaybackRecoveryEngine()
        engine.startRun(
            accountKey = "acc1",
            contextKey = "ytmusic:playlist:solo",
            contextUri = "ytmusic:playlist:solo",
            contextName = "Solo",
            catalog = com.music.spotui.di.PlaybackCatalog.YTM,
            orderedTracks = listOf(com.music.spotui.di.RecoveryTrack("ytm:A", hasReadableLocalCopy = false)),
            currentIndex = 0,
            positionMs = 64_000L,
            playIntent = true,
            repeatMode = com.music.spotui.di.LocalRepeat.OFF,
        )
        engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true)
        val paused = engine.evaluateAt(21_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(
            com.music.spotui.di.RecoveryDecision.PauseWithResume("ytm:A", 64_000L, com.music.spotui.di.RecoveryPauseReason.NO_NETWORK),
            paused,
        )
        engine.markPausedWithResume(64_000L)
        assertEquals(
            com.music.spotui.di.PlaybackRecoveryEngine.RestoreAction.NoneKeepPaused,
            engine.onNetworkRestored(nowMs = 30_000L),
        )
    }

    @Test fun sameTitleForeignDownloadIsRejectedByExactIdLookup() {
        assertFalse(
            com.music.spotui.di.PlaybackOwnershipGuard.hasExactLocalCopy(
                targetTrackId = "ytm:testDriveVid1",
                availableDownloadIds = setOf("spotify:testDriveSameTitleId"),
            ),
        )
    }
}
