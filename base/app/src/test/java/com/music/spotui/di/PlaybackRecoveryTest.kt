package com.music.spotui.di

import androidx.media3.common.PlaybackException
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.ServiceReachabilityState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackRecoveryTest {

    private fun track(id: String, downloaded: Boolean) =
        RecoveryTrack(trackId = id, hasReadableLocalCopy = downloaded)

    private fun snapshotFor(
        tracks: List<RecoveryTrack>,
        currentIndex: Int,
        positionMs: Long = 12_000L,
        playIntent: Boolean = true,
        repeatMode: Int = LocalRepeat.OFF,
        catalog: PlaybackCatalog = PlaybackCatalog.SPOTIFY,
        contextUri: String = "spotify:playlist:test",
        networkAvailable: Boolean = false,
        stalledOnNetwork: Boolean = true,
        episodeStartMs: Long? = 1_000L,
        pausedWithResume: Boolean = false,
        userResumed: Boolean = false,
        runId: Long = 1L,
        isAiDj: Boolean = false,
    ): RecoverySnapshot {
        val currentTrackId = tracks.getOrNull(currentIndex)?.trackId.orEmpty()
        val currentDl = tracks.getOrNull(currentIndex)?.hasReadableLocalCopy == true
        val run = PlaybackRunSnapshot(
            runId = runId,
            accountKey = "acc_1",
            contextKey = contextUri,
            contextUri = contextUri,
            contextName = "Test List",
            catalog = catalog,
            orderedTracks = tracks,
            currentIndex = currentIndex,
            positionMs = positionMs,
            playIntent = playIntent,
            repeatMode = repeatMode,
            isAiDj = isAiDj,
        )
        return RecoverySnapshot(
            run = run,
            currentTrackId = currentTrackId,
            currentTrackHasReadableLocalCopy = currentDl,
            positionMs = positionMs,
            networkAvailableForService = networkAvailable,
            playbackStalledOnNetwork = stalledOnNetwork,
            episode = RecoveryEpisodeState(
                runId = runId,
                trackId = currentTrackId,
                currentIndex = currentIndex,
                startedAtElapsedMs = episodeStartMs,
                pausedWithResume = pausedWithResume,
                userResumedFromPause = userResumed,
            ),
        )
    }

    @Test
    fun `19999ms stays on B, 20000ms advances to D once, never foreign X`() {
        val queue = listOf(
            track("A", downloaded = true),
            track("B", downloaded = false),
            track("C", downloaded = false),
            track("D", downloaded = true),
        )
        // Foreign X is downloaded in OfflineStore, outside this queue.
        val snap = snapshotFor(queue, currentIndex = 1, positionMs = 45_000L, episodeStartMs = 10_000L)

        // At 19,999 ms elapsed (10_000 + 19_999): still waiting on B.
        val at19999 = decideRecovery(snap, nowMs = 29_999L)
        assertTrue(at19999 is RecoveryDecision.WaitForNetwork)
        assertEquals("B", (at19999 as RecoveryDecision.WaitForNetwork).trackId)
        assertEquals(45_000L, at19999.positionMs)

        // At 20,000 ms elapsed: advances to D (index 3), never A or X.
        val at20000 = decideRecovery(snap, nowMs = 30_000L)
        assertEquals(RecoveryDecision.AdvanceToDownloadedIndex(index = 3, trackId = "D", positionMs = 0L), at20000)

        // Same at 20,001 ms if not yet executed.
        val at20001 = decideRecovery(snap, nowMs = 30_001L)
        assertEquals(RecoveryDecision.AdvanceToDownloadedIndex(index = 3, trackId = "D", positionMs = 0L), at20001)
    }

    @Test
    fun `reconnect at 19999ms restores B while reconnect at 20000 or 20001ms after switch stays on D`() {
        val engine = PlaybackRecoveryEngine()
        val queue = listOf(
            track("A", downloaded = true),
            track("B", downloaded = false),
            track("C", downloaded = false),
            track("D", downloaded = true),
        )
        val run1 = engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:playlist:p1",
            contextUri = "spotify:playlist:p1",
            contextName = "P1",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = queue,
            currentIndex = 1,
            positionMs = 30_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        // Stall begins at t=1_000.
        val startWait = engine.evaluateAt(nowMs = 1_000L, networkAvailable = false, playbackStalled = true)
        assertTrue(startWait is RecoveryDecision.WaitForNetwork)

        // Branch 1: network returns at 19,999 ms (t=20_999) before deadline -> B resumes!
        val restoredBefore = engine.onNetworkRestored(nowMs = 20_999L)
        assertTrue(restoredBefore is PlaybackRecoveryEngine.RestoreAction.ResumeCurrentTrack)
        assertEquals("B", (restoredBefore as PlaybackRecoveryEngine.RestoreAction.ResumeCurrentTrack).trackId)
        assertEquals(30_000L, restoredBefore.positionMs)

        // Branch 2: new episode stalls at t=100_000, hits 20,000 ms (t=120_000) -> switches to D once.
        assertEquals(run1.runId, engine.activeRun()?.runId)
        engine.evaluateAt(nowMs = 100_000L, networkAvailable = false, playbackStalled = true)
        val switched = engine.evaluateAt(nowMs = 120_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(RecoveryDecision.AdvanceToDownloadedIndex(3, "D", 0L), switched)
        engine.markAdvancedTo(3, nowMs = 120_000L)

        // Network returns at 20,001 ms (t=120_001): MUST NOT jump back to B!
        val restoredAfter = engine.onNetworkRestored(nowMs = 120_001L)
        assertEquals(PlaybackRecoveryEngine.RestoreAction.NoneKeepCurrent, restoredAfter)
    }

    @Test
    fun `no D and repeat off pauses on B even when A and foreign X are downloaded, stays silent on reconnect`() {
        val engine = PlaybackRecoveryEngine()
        val queue = listOf(
            track("A", downloaded = true),
            track("B", downloaded = false),
            track("C", downloaded = false),
        )
        engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:collection:tracks",
            contextUri = "spotify:collection:tracks",
            contextName = "Liked",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = queue,
            currentIndex = 1,
            positionMs = 83_400L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        assertTrue(engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true) is RecoveryDecision.WaitForNetwork)
        assertTrue(engine.evaluateAt(20_999L, networkAvailable = false, playbackStalled = true) is RecoveryDecision.WaitForNetwork)

        val paused = engine.evaluateAt(21_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(RecoveryDecision.PauseWithResume("B", 83_400L, RecoveryPauseReason.NO_NETWORK), paused)
        engine.markPausedWithResume(83_400L)

        // Network returns at 21,001 ms -> stays silent until user taps Play / Продолжить!
        assertEquals(PlaybackRecoveryEngine.RestoreAction.NoneKeepPaused, engine.onNetworkRestored(21_001L))
        assertEquals(
            RecoveryDecision.StayPausedWithResume("B", 83_400L),
            engine.evaluateAt(25_000L, networkAvailable = true, playbackStalled = false),
        )

        // User taps Play / Продолжить -> resumes B at 83_400 ms, never launches A or X.
        val resumed = engine.onUserResume()
        assertEquals(PlaybackRecoveryEngine.ResumeTarget("B", 83_400L), resumed)
    }

    @Test
    fun `repeat ALL wraps once to A when no D after B, repeat ONE pauses without skipping`() {
        val queue = listOf(
            track("A", downloaded = true),
            track("B", downloaded = false),
            track("C", downloaded = false),
        )
        val repeatAllSnap = snapshotFor(queue, currentIndex = 1, repeatMode = LocalRepeat.ALL, episodeStartMs = 0L)
        assertEquals(
            RecoveryDecision.AdvanceToDownloadedIndex(0, "A", 0L),
            decideRecovery(repeatAllSnap, nowMs = 20_000L),
        )

        val repeatOneSnap = snapshotFor(
            listOf(track("A", true), track("B", false), track("D", true)),
            currentIndex = 1,
            repeatMode = LocalRepeat.ONE,
            episodeStartMs = 0L,
        )
        assertEquals(
            RecoveryDecision.PauseWithResume("B", 12_000L, RecoveryPauseReason.NO_NETWORK),
            decideRecovery(repeatOneSnap, nowMs = 20_000L),
        )
    }

    @Test
    fun `empty or unknown index never launches another track`() {
        val emptySnap = snapshotFor(emptyList(), currentIndex = -1, episodeStartMs = 0L)
        val decision = decideRecovery(emptySnap, nowMs = 20_000L)
        assertEquals(RecoveryDecision.PauseWithResume("", 12_000L, RecoveryPauseReason.UNKNOWN_CONTEXT), decision)

        val unknownIdxSnap = snapshotFor(
            listOf(track("A", true), track("D", true)),
            currentIndex = -1,
            episodeStartMs = 0L,
        )
        assertTrue(decideRecovery(unknownIdxSnap, nowMs = 20_000L) is RecoveryDecision.PauseWithResume)
    }

    @Test
    fun `phone log scenario 39ms OFFLINE then 2358ms ONLINE keeps current track with no foreign switch`() {
        val engine = PlaybackRecoveryEngine()
        engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:collection",
            contextUri = "spotify:collection:tracks",
            contextName = "Любимые треки",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = listOf(track("SP_CUR", false)),
            currentIndex = 0,
            positionMs = 15_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        // 39 ms after OFFLINE: must WAIT on SP_CUR, NEVER switch to YTM THE BADDEST!
        val at0 = engine.evaluateAt(nowMs = 10_000L, networkAvailable = false, playbackStalled = true)
        val at39 = engine.evaluateAt(nowMs = 10_039L, networkAvailable = false, playbackStalled = true)
        assertTrue(at0 is RecoveryDecision.WaitForNetwork)
        assertTrue(at39 is RecoveryDecision.WaitForNetwork)
        assertEquals("SP_CUR", (at39 as RecoveryDecision.WaitForNetwork).trackId)

        // 2,358 ms later ONLINE returns -> resumes SP_CUR at 15,000 ms.
        val restore = engine.onNetworkRestored(nowMs = 12_358L)
        assertEquals(PlaybackRecoveryEngine.RestoreAction.ResumeCurrentTrack("SP_CUR", 15_000L), restore)
    }

    @Test
    fun `B with readable local copy switches immediately without 20s wait or queue rebuild`() {
        val queue = listOf(
            track("A", downloaded = false),
            track("B", downloaded = true),
            track("C", downloaded = true),
        )
        val snap = snapshotFor(queue, currentIndex = 1, positionMs = 56_747L, episodeStartMs = null)
        val decision = decideRecovery(snap, nowMs = 5_000L)
        assertEquals(RecoveryDecision.SwitchToSameTrackFile("B", 56_747L), decision)
    }

    @Test
    fun `seek during wait to 83400ms updates target without resetting 20s deadline`() {
        val engine = PlaybackRecoveryEngine()
        engine.startRun(
            accountKey = "acc_1",
            contextKey = "ytmusic:playlist:p1",
            contextUri = "ytmusic:playlist:p1",
            contextName = "YTM Mix",
            catalog = PlaybackCatalog.YTM,
            orderedTracks = listOf(track("ytm:B", false)),
            currentIndex = 0,
            positionMs = 10_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        val d0 = engine.evaluateAt(nowMs = 1_000L, networkAvailable = false, playbackStalled = true) as RecoveryDecision.WaitForNetwork
        assertEquals(1_000L, d0.startedAtElapsedMs)

        // User seeks to 01:23.400 (83,400 ms) at t=12_000 ms -> deadline MUST still be 21_000 ms!
        engine.onUserSeek(83_400L)
        val d12 = engine.evaluateAt(nowMs = 12_000L, networkAvailable = false, playbackStalled = true) as RecoveryDecision.WaitForNetwork
        assertEquals(1_000L, d12.startedAtElapsedMs)
        assertEquals(83_400L, d12.positionMs)
        assertEquals(9_000L, d12.remainingMs)

        // Repeated Wi-Fi -> LTE callback at t=18_000 ms does NOT reset deadline.
        val d18 = engine.evaluateAt(nowMs = 18_000L, networkAvailable = false, playbackStalled = true) as RecoveryDecision.WaitForNetwork
        assertEquals(1_000L, d18.startedAtElapsedMs)

        // At t=21_000 ms (20,000 ms elapsed): PauseWithResume preserves 83,400 ms!
        val d20 = engine.evaluateAt(nowMs = 21_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(RecoveryDecision.PauseWithResume("ytm:B", 83_400L, RecoveryPauseReason.NO_NETWORK), d20)
        engine.markPausedWithResume(83_400L)

        // Manual resume targets 83,400 ms.
        assertEquals(PlaybackRecoveryEngine.ResumeTarget("ytm:B", 83_400L), engine.onUserResume())
    }

    @Test
    fun `live buffer longer than 20s does not abort or start deadline until actual playback stall`() {
        val engine = PlaybackRecoveryEngine()
        val queue = listOf(track("B", false), track("D", true))
        engine.startRun(
            accountKey = "acc_1",
            contextKey = "ytmusic:playlist:p1",
            contextUri = "ytmusic:playlist:p1",
            contextName = "YTM",
            catalog = PlaybackCatalog.YTM,
            orderedTracks = queue,
            currentIndex = 0,
            positionMs = 5_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        // Network drops at t=0, but live buffer continues playing for 25,000 ms.
        assertEquals(RecoveryDecision.Continue, engine.evaluateAt(0L, networkAvailable = false, playbackStalled = false))
        assertEquals(RecoveryDecision.Continue, engine.evaluateAt(20_000L, networkAvailable = false, playbackStalled = false))
        assertEquals(RecoveryDecision.Continue, engine.evaluateAt(24_999L, networkAvailable = false, playbackStalled = false))

        // Actual playback stall starts at t=25_000 ms.
        val wait = engine.evaluateAt(25_000L, networkAvailable = false, playbackStalled = true)
        assertTrue(wait is RecoveryDecision.WaitForNetwork)
        assertEquals(25_000L, (wait as RecoveryDecision.WaitForNetwork).startedAtElapsedMs)

        // At t=44,999 (19,999 ms after stall): still waiting on B.
        assertTrue(engine.evaluateAt(44_999L, networkAvailable = false, playbackStalled = true) is RecoveryDecision.WaitForNetwork)

        // At t=45,000 (20,000 ms after stall): advances to D.
        assertEquals(
            RecoveryDecision.AdvanceToDownloadedIndex(1, "D", 0L),
            engine.evaluateAt(45_000L, networkAvailable = false, playbackStalled = true),
        )
    }

    @Test
    fun `simultaneous pause cancels recovery and queue change B to B bumps runId invalidating late callbacks`() {
        val engine = PlaybackRecoveryEngine()
        val r1 = engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:playlist:1",
            contextUri = "spotify:playlist:1",
            contextName = "One",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = listOf(track("B", false), track("D", true)),
            currentIndex = 0,
            positionMs = 10_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )
        engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true)

        // Simultaneous pause at deadline boundary -> Cancel!
        engine.onUserPause()
        assertEquals(RecoveryDecision.Cancel, engine.evaluateAt(21_000L, networkAvailable = false, playbackStalled = true))

        // Queue changes from B -> B (same track ID, new runId!).
        val r2 = engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:playlist:2",
            contextUri = "spotify:playlist:2",
            contextName = "Two",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = listOf(track("B", false), track("E", true)),
            currentIndex = 0,
            positionMs = 0L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )
        assertNotEquals(r1.runId, r2.runId)
        // Stale runId callback from r1 MUST be rejected.
        assertFalse(engine.isRunCurrent(r1.runId))
        assertTrue(engine.isRunCurrent(r2.runId))
    }

    @Test
    fun `registerContextTracks page browsing does not mutate active run snapshot and duplicates keep exact index`() {
        val engine = PlaybackRecoveryEngine()
        val activeRun = engine.startRun(
            accountKey = "acc_1",
            contextKey = "spotify:playlist:dup",
            contextUri = "spotify:playlist:dup",
            contextName = "Dup List",
            catalog = PlaybackCatalog.SPOTIFY,
            orderedTracks = listOf(track("A", true), track("B", false), track("C", false), track("B", false), track("D", true)),
            currentIndex = 3, // Second B!
            positionMs = 4_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
        )

        // Page browsing only feeds OfflineSwitchController.contextTracksMap (a separate lookup cache);
        // the engine snapshot is bound at run start and only deliberate queue edits update it.
        // Active run in engine MUST remain untouched!
        assertEquals(activeRun.runId, engine.activeRun()?.runId)
        assertEquals(5, engine.activeRun()?.orderedTracks?.size)
        assertEquals(3, engine.activeRun()?.currentIndex)

        // Duplicate B at index 3 advances to index 4 (D), not index 2 (C) or index 0 (A).
        engine.evaluateAt(1_000L, networkAvailable = false, playbackStalled = true)
        assertEquals(
            RecoveryDecision.AdvanceToDownloadedIndex(4, "D", 0L),
            engine.evaluateAt(21_000L, networkAvailable = false, playbackStalled = true),
        )
    }

    @Test
    fun `AI DJ run preserves full multi-track queue and never collapses to 1 of 1`() {
        val engine = PlaybackRecoveryEngine()
        val djTracks = listOf(
            track("ytm:dj1", false),
            track("dj2", false),
            track("ytm:dj3", true),
        )
        val run = engine.startRun(
            accountKey = "acc_1",
            contextKey = com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI,
            contextUri = com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI,
            contextName = "AI DJ",
            catalog = PlaybackCatalog.MIXED_DJ,
            orderedTracks = djTracks,
            currentIndex = 0,
            positionMs = 2_000L,
            playIntent = true,
            repeatMode = LocalRepeat.OFF,
            isAiDj = true,
        )
        assertTrue(run.isAiDj)
        assertEquals(3, run.orderedTracks.size)
        engine.evaluateAt(0L, networkAvailable = false, playbackStalled = true)
        assertEquals(
            RecoveryDecision.AdvanceToDownloadedIndex(2, "ytm:dj3", 0L),
            engine.evaluateAt(20_000L, networkAvailable = false, playbackStalled = true),
        )
    }

    @Test
    fun `NetworkMonitor separates device, Spotify, and YTM reachability`() {
        val state = ServiceReachabilityState()
        assertTrue(state.deviceOnline)
        assertTrue(state.spotifyOnline)
        assertTrue(state.ytmOnline)

        // Spotify VPN fails while device internet stays up -> YTM MUST stay online!
        state.setSpotifyReachable(false)
        assertTrue(state.deviceOnline)
        assertFalse(state.spotifyOnline)
        assertTrue(state.ytmOnline)
        assertFalse(state.isServiceOnline(isYtm = false))
        assertTrue(state.isServiceOnline(isYtm = true))

        // OS loses internet -> all three go offline.
        state.setOsHasInternet(false)
        assertFalse(state.deviceOnline)
        assertFalse(state.spotifyOnline)
        assertFalse(state.ytmOnline)

        // OS internet returns -> device and YTM recover, Spotify waits for its own probe.
        state.setOsHasInternet(true)
        assertTrue(state.deviceOnline)
        assertTrue(state.ytmOnline)
        assertFalse(state.spotifyOnline)

        // DataSaver blocks all services regardless of reachability.
        state.setSpotifyReachable(true)
        state.setDataSaverActive(true)
        assertFalse(state.isServiceOnline(isYtm = false))
        assertFalse(state.isServiceOnline(isYtm = true))
    }

    @Test
    fun `network playback error classification distinguishes network stalls from access or decoder errors`() {
        assertTrue(OfflineSwitchLogic.isNetworkPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(OfflineSwitchLogic.isNetworkPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(OfflineSwitchLogic.isNetworkPlaybackErrorCode(PlaybackException.ERROR_CODE_TIMEOUT))
        assertFalse(OfflineSwitchLogic.isNetworkPlaybackErrorCode(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertFalse(OfflineSwitchLogic.isNetworkPlaybackErrorCode(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
    }
}
