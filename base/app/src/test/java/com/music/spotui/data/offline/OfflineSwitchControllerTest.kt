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
}
