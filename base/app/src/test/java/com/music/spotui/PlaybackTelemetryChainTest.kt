package com.music.spotui

import com.music.spotui.ai.PlaybackTelemetry
import com.music.spotui.ai.PlaybackTelemetryTracker
import com.music.spotui.ai.TasteMemory
import com.music.spotui.data.local.ListenHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end verification of the PlaybackTelemetryTracker -> TasteMemory chain:
 * skip, seek, repeat, completion, account switch, and private-session privacy.
 */
class PlaybackTelemetryChainTest {

    @Test
    fun explicitEarlySkipSuppressesTrackAndPenalizesArtistWhileLateSkipDoesNot() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        // Track 1: explicit skip after 5s (< 15s) -> suppressed & negative artist affinity
        tracker.onPlaybackTick("ytmusic:track:bad1", "ytmusic:track:bad1", "Bad Artist", "Skip Me", 200_000L, true, 0L)
        elapsed += 5_000L
        wall += 5_000L
        tracker.onUserSkip("ytmusic:track:bad1")

        assertTrue(memory.isSuppressed("ytmusic:track:bad1", "Bad Artist", "Skip Me", wall))
        assertTrue(memory.artistAffinity("Bad Artist", nowMs = wall) < 0.0)

        // Track 2: explicit skip after 100s (50% mid-listen) -> NOT suppressed, positive affinity
        tracker.onPlaybackTick("spotify:track:ok1", "ok1", "Good Artist", "Halfway Song", 200_000L, true, 0L)
        elapsed += 100_000L
        wall += 100_000L
        tracker.onUserSkip("spotify:track:ok1")

        assertFalse(memory.isSuppressed("ok1", "Good Artist", "Halfway Song", wall))
        assertTrue(memory.artistAffinity("Good Artist", nowMs = wall) > 0.0)
    }

    @Test
    fun forwardSeekDoesNotFakeCompletionWhileBackwardSeekCountsAsReplay() {
        var elapsed = 2_000L
        var wall = 1_700_000_000_000L
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        // Play 5s and seek forward to 195s / 200s -> must NOT trigger completion!
        tracker.onPlaybackTick("spotify:track:seek1", "seek1", "Seek Artist", "Fast Forward", 200_000L, true, 0L)
        elapsed += 5_000L
        wall += 5_000L
        tracker.onSeek("spotify:track:seek1", fromPositionMs = 5_000L, toPositionMs = 195_000L)
        tracker.onPlaybackTick("spotify:track:seek1", "seek1", "Seek Artist", "Fast Forward", 200_000L, true, 195_000L)
        assertFalse("Forward seek must not falsely complete track", memory.isRecentlyPlayed("seek1", "Seek Artist", "Fast Forward", wall))

        // Pause for 5 minutes -> paused time must NOT accumulate into playedMs
        tracker.onPlaybackTick("spotify:track:seek1", "seek1", "Seek Artist", "Fast Forward", 200_000L, false, 195_000L)
        elapsed += 300_000L
        wall += 300_000L
        tracker.onPlaybackTick("spotify:track:seek1", "seek1", "Seek Artist", "Fast Forward", 200_000L, true, 195_000L)
        assertFalse("Paused time must not complete track", memory.isRecentlyPlayed("seek1", "Seek Artist", "Fast Forward", wall))

        // Track 2: play 80s, seek back 60s (>= 15s), play 90s more -> completes WITH replay boost
        val baseMem = TasteMemory(storageFile = null, clock = { wall })
        val baseTracker = PlaybackTelemetryTracker({ baseMem }, { elapsed }, { wall })
        var e2 = 2_000L
        val repMem = TasteMemory(storageFile = null, clock = { wall })
        val repTracker = PlaybackTelemetryTracker({ repMem }, { e2 }, { wall })

        baseTracker.onPlaybackTick("spotify:track:c1", "c1", "Tycho", "Awake", 200_000L, true, 0L)
        elapsed += 170_000L
        baseTracker.onPlaybackTick("spotify:track:c1", "c1", "Tycho", "Awake", 200_000L, true, 170_000L)

        repTracker.onPlaybackTick("spotify:track:c1", "c1", "Tycho", "Awake", 200_000L, true, 0L)
        e2 += 80_000L
        repTracker.onSeek("spotify:track:c1", fromPositionMs = 80_000L, toPositionMs = 20_000L)
        e2 += 90_000L
        repTracker.onPlaybackTick("spotify:track:c1", "c1", "Tycho", "Awake", 200_000L, true, 110_000L)

        assertTrue(
            "Seek-back replay should yield strictly higher affinity than plain completion",
            repMem.artistAffinity("Tycho", nowMs = wall) > baseMem.artistAffinity("Tycho", nowMs = wall),
        )
    }

    @Test
    fun postCompletionRepeatAddsReplayBoostWithoutDoubleCountingCompletion() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val preReplayMem = TasteMemory(storageFile = null, clock = { wall })
        val postReplayMem = TasteMemory(storageFile = null, clock = { wall })

        // Control: 1 completion + 1 replay committed together at 85%
        var ePre = 1_000L
        val preTracker = PlaybackTelemetryTracker({ preReplayMem }, { ePre }, { wall })
        preTracker.onPlaybackTick("spotify:track:r1", "r1", "Bonobo", "Cirrus", 200_000L, true, 0L)
        ePre += 100_000L
        preTracker.onTrackRepeated("spotify:track:r1")
        ePre += 70_000L
        preTracker.onPlaybackTick("spotify:track:r1", "r1", "Bonobo", "Cirrus", 200_000L, true, 170_000L)
        preTracker.flush()

        // Test: reaches 85% completion FIRST, then repeats once, then flushes
        val postTracker = PlaybackTelemetryTracker({ postReplayMem }, { elapsed }, { wall })
        postTracker.onPlaybackTick("spotify:track:r1", "r1", "Bonobo", "Cirrus", 200_000L, true, 0L)
        elapsed += 170_000L
        postTracker.onPlaybackTick("spotify:track:r1", "r1", "Bonobo", "Cirrus", 200_000L, true, 170_000L)
        postTracker.onTrackRepeated("spotify:track:r1")
        elapsed += 10_000L
        postTracker.flush()

        assertEquals(
            "Post-completion repeat must add replay boost only, not double-count completion",
            preReplayMem.artistAffinity("Bonobo", nowMs = wall),
            postReplayMem.artistAffinity("Bonobo", nowMs = wall),
            1e-6,
        )
    }

    @Test
    fun accountSwitchIsolatesTasteMemoryWithoutCrossAccountLeakage() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val accountA = TasteMemory(storageFile = null, clock = { wall })
        val accountB = TasteMemory(storageFile = null, clock = { wall })
        var activeAccount = accountA

        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { activeAccount },
            elapsedClock = { elapsed },
            wallClock = { wall },
        )

        // Account A plays a track for 100s (not yet committed at 80%)
        tracker.onPlaybackTick("spotify:track:a1", "a1", "AccountA Artist", "Track A", 200_000L, true, 0L)
        elapsed += 100_000L
        wall += 100_000L
        tracker.onPlaybackTick("spotify:track:a1", "a1", "AccountA Artist", "Track A", 200_000L, true, 100_000L)

        // Switch account: flushes in-flight track to Account A, resets tracker, then switches active store to Account B
        tracker.onAccountSwitched(flushPrevious = true)
        activeAccount = accountB

        // Account B plays a different track
        tracker.onPlaybackTick("ytmusic:track:b1", "ytmusic:track:b1", "AccountB Artist", "Track B", 200_000L, true, 0L)
        elapsed += 170_000L
        wall += 170_000L
        tracker.onPlaybackTick("ytmusic:track:b1", "ytmusic:track:b1", "AccountB Artist", "Track B", 200_000L, true, 170_000L)

        assertTrue("Account A should keep its own flushed listen", accountA.artistAffinity("AccountA Artist", nowMs = wall) > 0.0)
        assertEquals("Account A must not receive Account B tracks", 0.0, accountA.artistAffinity("AccountB Artist", nowMs = wall), 1e-6)
        assertEquals("Account B must not receive Account A in-flight tracks", 0.0, accountB.artistAffinity("AccountA Artist", nowMs = wall), 1e-6)
        assertFalse("Account B antiRepeat must not contain Track A", accountB.isRecentlyPlayed("a1", "AccountA Artist", "Track A", wall))
        assertTrue("Account B should record its own Track B", accountB.isRecentlyPlayed("ytmusic:track:b1", "AccountB Artist", "Track B", wall))
    }

    @Test
    fun privateSessionStopsAllTelemetryWritesToTasteMemory() {
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        var privateSession = true
        val memory = TasteMemory(storageFile = null, clock = { wall })
        val tracker = PlaybackTelemetryTracker(
            tasteMemoryProvider = { memory },
            elapsedClock = { elapsed },
            wallClock = { wall },
            isPrivateSession = { privateSession },
        )

        // Full completion, repeat, skip, and explicit like during private session -> ZERO writes
        tracker.onPlaybackTick("spotify:track:p1", "p1", "Secret Artist", "Private Song", 200_000L, true, 0L)
        elapsed += 180_000L
        wall += 180_000L
        tracker.onPlaybackTick("spotify:track:p1", "p1", "Secret Artist", "Private Song", 200_000L, true, 180_000L)
        tracker.onTrackRepeated("spotify:track:p1")
        tracker.onExplicitLike("p1", "Secret Artist", "Private Song", liked = true)
        tracker.flush()

        tracker.onPlaybackTick("ytmusic:track:p2", "ytmusic:track:p2", "Secret Skip", "Private Skip", 200_000L, true, 0L)
        elapsed += 5_000L
        wall += 5_000L
        tracker.onUserSkip("ytmusic:track:p2")

        assertEquals(0.0, memory.artistAffinity("Secret Artist", nowMs = wall), 1e-6)
        assertEquals(0.0, memory.artistAffinity("Secret Skip", nowMs = wall), 1e-6)
        assertFalse(memory.isRecentlyPlayed("p1", "Secret Artist", "Private Song", wall))
        assertFalse(memory.isSuppressed("ytmusic:track:p2", "Secret Skip", "Private Skip", wall))

        // Turning private session OFF resumes normal telemetry cleanly
        privateSession = false
        tracker.onPlaybackTick("spotify:track:n1", "n1", "Public Artist", "Normal Song", 200_000L, true, 0L)
        elapsed += 170_000L
        wall += 170_000L
        tracker.onPlaybackTick("spotify:track:n1", "n1", "Public Artist", "Normal Song", 200_000L, true, 170_000L)

        assertTrue(memory.isRecentlyPlayed("n1", "Public Artist", "Normal Song", wall))
        assertTrue(memory.artistAffinity("Public Artist", nowMs = wall) > 0.2)
    }

    @Test
    fun singletonPlaybackTelemetryRespectsListenHistoryPrivateSessionAndAccountSwitch() {
        val prevPrivate = ListenHistory.privateSession
        var elapsed = 1_000L
        var wall = 1_700_000_000_000L
        val accountA = TasteMemory(storageFile = null, clock = { wall })
        val accountB = TasteMemory(storageFile = null, clock = { wall })
        var active = accountA

        val prevMemProvider = PlaybackTelemetry.tasteMemoryProvider
        val prevElapsed = PlaybackTelemetry.elapsedClock
        val prevWall = PlaybackTelemetry.wallClock
        try {
            PlaybackTelemetry.tasteMemoryProvider = { active }
            PlaybackTelemetry.elapsedClock = { elapsed }
            PlaybackTelemetry.wallClock = { wall }
            PlaybackTelemetry.reset()

            // Start playing in normal mode (not yet at 80%), then turn on ListenHistory.privateSession mid-track
            ListenHistory.privateSession = false
            PlaybackTelemetry.onPlaybackTick("spotify:track:mid1", "mid1", "Mid Artist", "Mid Song", 200_000L, true, 0L)
            elapsed += 60_000L
            wall += 60_000L
            PlaybackTelemetry.onPlaybackTick("spotify:track:mid1", "mid1", "Mid Artist", "Mid Song", 200_000L, true, 60_000L)

            // Private session ON -> must drop in-flight state and block ALL telemetry calls
            ListenHistory.privateSession = true
            elapsed += 120_000L
            wall += 120_000L
            PlaybackTelemetry.onPlaybackTick("spotify:track:mid1", "mid1", "Mid Artist", "Mid Song", 200_000L, true, 180_000L)
            PlaybackTelemetry.onSeek("spotify:track:mid1", fromPositionMs = 180_000L, toPositionMs = 20_000L)
            PlaybackTelemetry.onTrackRepeated("spotify:track:mid1")
            PlaybackTelemetry.onUserSkip("spotify:track:mid1")
            PlaybackTelemetry.onExplicitLike("mid1", "Mid Artist", "Mid Song", liked = true)
            PlaybackTelemetry.flush()

            assertEquals("ListenHistory.privateSession must gate PlaybackTelemetry singleton", 0.0, accountA.artistAffinity("Mid Artist", nowMs = wall), 1e-6)
            assertFalse(accountA.isRecentlyPlayed("mid1", "Mid Artist", "Mid Song", wall))

            // Private session OFF -> Account A plays 100s, switches to Account B via onAccountSwitched(flushPrevious = false)
            ListenHistory.privateSession = false
            PlaybackTelemetry.onPlaybackTick("spotify:track:a2", "a2", "Switched Artist", "Track A2", 200_000L, true, 0L)
            elapsed += 100_000L
            wall += 100_000L
            PlaybackTelemetry.onPlaybackTick("spotify:track:a2", "a2", "Switched Artist", "Track A2", 200_000L, true, 100_000L)
            PlaybackTelemetry.onAccountSwitched(flushPrevious = false)
            active = accountB
            PlaybackTelemetry.flush()

            assertEquals(0.0, accountA.artistAffinity("Switched Artist", nowMs = wall), 1e-6)
            assertEquals(0.0, accountB.artistAffinity("Switched Artist", nowMs = wall), 1e-6)
        } finally {
            ListenHistory.privateSession = prevPrivate
            PlaybackTelemetry.reset()
            PlaybackTelemetry.tasteMemoryProvider = prevMemProvider
            PlaybackTelemetry.elapsedClock = prevElapsed
            PlaybackTelemetry.wallClock = prevWall
        }
    }

    @Test
    fun mainActivityOnStopFlushesOnlyWhenIdleAndServiceStopped() {
        assertFalse(
            "Must NOT flush on screen lock / background when PlaybackService is running",
            app.myspoti.shouldFlushListenOnStop(isChangingConfigurations = false, serviceRunning = true, isPlaying = false),
        )
        assertFalse(
            "Must NOT flush while SongPlayer is playing",
            app.myspoti.shouldFlushListenOnStop(isChangingConfigurations = false, serviceRunning = false, isPlaying = true),
        )
        assertFalse(
            "Must NOT flush during configuration change",
            app.myspoti.shouldFlushListenOnStop(isChangingConfigurations = true, serviceRunning = false, isPlaying = false),
        )
        assertTrue(
            "Should flush when idle, not changing configs, and PlaybackService is stopped",
            app.myspoti.shouldFlushListenOnStop(isChangingConfigurations = false, serviceRunning = false, isPlaying = false),
        )
    }
}
