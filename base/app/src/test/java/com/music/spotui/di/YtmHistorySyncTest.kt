package com.music.spotui.di

import com.music.spotui.data.local.ListeningCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YtmHistorySyncTest {

    // ── § 5.2 table reproduction & fixes ──

    @Test
    fun tableCase1_directSwitchWithoutLeavingHookNeverFabricatesFromWallClock() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val a = "dQw4w9WgXcQ"
        val b = "9bZkp7q19f0"

        val startA = rules.onActualProgress(ListeningCatalog.YTM, a, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        assertEquals(1, startA.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().size)

        // Directly B at 0s after 65s without intermediate position or onTrackLeaving -> 0s accounted for A (no guessing!).
        val switchB = rules.onActualProgress(ListeningCatalog.YTM, b, true, false, false, 0L, 200_000L, true, false, false, true, 66_000L)
        val wtA = switchB.filterIsInstance<YtmHistoryRules.Action.Watchtime>().filter { it.videoId == a }
        assertTrue("Without measured outgoing position, rules must not fabricate 65s from wall clock", wtA.isEmpty())
        assertEquals(1, switchB.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().count { it.videoId == b })
    }

    @Test
    fun tableCase1_outgoingTrackLeavingReportsMeasured65SecondsBeforeB() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val a = "dQw4w9WgXcQ"
        val b = "9bZkp7q19f0"

        val startA = rules.onActualProgress(ListeningCatalog.YTM, a, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        assertEquals(1, startA.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().size)

        val leaveA = rules.onTrackLeaving(ListeningCatalog.YTM, a, 65_000L, 200_000L, true, true, false, false, true, 66_000L, isFinal = true)
        val wtA = leaveA.filterIsInstance<YtmHistoryRules.Action.Watchtime>()
        assertEquals(1, wtA.size)
        assertTrue(wtA[0].isFinal)
        assertEquals(a, wtA[0].videoId)
        assertEquals(0.0, wtA[0].startSec, 0.01)
        assertEquals(65.0, wtA[0].endSec, 0.01)

        val startB = rules.onActualProgress(ListeningCatalog.YTM, b, true, false, false, 0L, 200_000L, true, false, false, true, 66_050L)
        assertTrue(startB.filterIsInstance<YtmHistoryRules.Action.Watchtime>().isEmpty())
        assertEquals(1, startB.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().count { it.videoId == b })
    }

    @Test
    fun tableCase2_secondBySecondProgressReports3IntervalsTotaling65Seconds() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val a = "dQw4w9WgXcQ"
        val b = "9bZkp7q19f0"
        val allActions = mutableListOf<YtmHistoryRules.Action>()

        for (sec in 0..65) {
            allActions += rules.onActualProgress(
                ListeningCatalog.YTM, a, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }
        allActions += rules.onActualProgress(
            ListeningCatalog.YTM, b, true, false, false,
            0L, 200_000L, true, false, false, true, 66_050L,
        )

        val startsA = allActions.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().filter { it.videoId == a }
        val wtA = allActions.filterIsInstance<YtmHistoryRules.Action.Watchtime>().filter { it.videoId == a }
        assertEquals(1, startsA.size)
        assertEquals(3, wtA.size)
        assertEquals(65.0, wtA.sumOf { it.endSec - it.startSec }, 0.01)
    }

    @Test
    fun tableCase3_pauseAt65ThenSwitchReports1IntervalTotaling65Seconds() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val a = "dQw4w9WgXcQ"
        val b = "9bZkp7q19f0"

        val a1 = rules.onActualProgress(ListeningCatalog.YTM, a, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        val a2 = rules.onActualProgress(ListeningCatalog.YTM, a, false, false, false, 65_000L, 200_000L, true, false, false, true, 66_000L)
        val a3 = rules.onActualProgress(ListeningCatalog.YTM, b, true, false, false, 0L, 200_000L, true, false, false, true, 67_000L)

        assertEquals(1, a1.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().size)
        val wtA = (a2 + a3).filterIsInstance<YtmHistoryRules.Action.Watchtime>().filter { it.videoId == a }
        assertEquals(1, wtA.size)
        assertEquals(65.0, wtA[0].endSec - wtA[0].startSec, 0.01)
    }

    // ── Audio suppression vs video rebuild ──

    @Test
    fun startupHoldCountsZeroWhileVideoRebuildDuringAudioCountsFull65SecondsOnce() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val a = "dQw4w9WgXcQ"

        // 4 seconds startup hold / audio suppressed -> 0 actions, 0 seconds
        assertTrue(rules.onActualProgress(ListeningCatalog.YTM, a, true, false, true, 0L, 200_000L, true, false, false, true, 1_000L).isEmpty())
        assertTrue(rules.onActualProgress(ListeningCatalog.YTM, a, false, true, false, 0L, 200_000L, true, false, false, true, 5_000L).isEmpty())

        // 65 seconds continuous audio (video rebuilding for 10s does NOT set audio isBuffering = true)
        val actions = mutableListOf<YtmHistoryRules.Action>()
        for (sec in 0..65) {
            actions += rules.onActualProgress(
                ListeningCatalog.YTM, a, actuallyPlaying = true, isBuffering = false, audioSuppressed = false,
                positionMs = sec * 1_000L, durationMs = 200_000L,
                syncEnabled = true, privateSession = false, dataSaver = false, online = true,
                elapsedNowMs = 5_000L + sec * 1_000L,
            )
        }
        actions += rules.onTrackLeaving(ListeningCatalog.YTM, a, 65_000L, 200_000L, true, true, false, false, true, 70_000L)

        assertEquals(1, actions.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().size)
        val wt = actions.filterIsInstance<YtmHistoryRules.Action.Watchtime>()
        assertEquals(65.0, wt.sumOf { it.endSec - it.startSec }, 0.01)
    }

    @Test
    fun preSeekLeavingFlushesBeforeJumpWithoutChangingCpnOrCreditingSkippedTime() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val vid = "dQw4w9WgXcQ"

        val start = rules.onActualProgress(ListeningCatalog.YTM, vid, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        val cpn = start.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single().cpn

        // Close pre-seek segment at 20s (non-final).
        val preSeek = rules.onTrackLeaving(ListeningCatalog.YTM, vid, 20_000L, 200_000L, true, true, false, false, true, 21_000L, isFinal = false)
        val wt1 = preSeek.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        assertEquals(cpn, wt1.cpn)
        assertEquals(false, wt1.isFinal)
        assertEquals(0.0, wt1.startSec, 0.01)
        assertEquals(20.0, wt1.endSec, 0.01)

        // Post-seek tick at 120s starts new segment on SAME cpn without crediting skipped 100s.
        val postSeek = rules.onActualProgress(ListeningCatalog.YTM, vid, true, false, false, 120_000L, 200_000L, true, false, false, true, 21_100L)
        assertTrue(postSeek.isEmpty())

        val end = rules.onTrackLeaving(ListeningCatalog.YTM, vid, 135_000L, 200_000L, true, true, false, false, true, 36_100L, isFinal = true)
        val wt2 = end.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        assertEquals(cpn, wt2.cpn)
        assertEquals(120.0, wt2.startSec, 0.01)
        assertEquals(135.0, wt2.endSec, 0.01)
    }

    @Test
    fun onTrackLeavingRejectsWildJumpAndHonorsGuards() {
        val vid = "dQw4w9WgXcQ"
        val rules = YtmHistoryRules(cpnFactory = { "cpn-guard" })
        rules.onActualProgress(ListeningCatalog.YTM, vid, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        // Only 2s elapsed on wall clock, claimed 120s -> must NOT credit jumped time!
        val jump = rules.onTrackLeaving(ListeningCatalog.YTM, vid, 120_000L, 200_000L, true, true, false, false, true, 3_000L)
        assertTrue(jump.isEmpty())

        // Private session on leaving -> Reset without Watchtime.
        val priv = YtmHistoryRules(cpnFactory = { "cpn-priv" })
        priv.onActualProgress(ListeningCatalog.YTM, vid, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        assertEquals(
            listOf(YtmHistoryRules.Action.Reset),
            priv.onTrackLeaving(ListeningCatalog.YTM, vid, 25_000L, 200_000L, true, true, true, false, true, 26_000L),
        )
    }

    // ── Existing coverage ──

    @Test
    fun reportsRealWatchtimeWithoutDoubleCountingOrSeekingForward() {
        var seq = 0
        val rules = YtmHistoryRules(cpnFactory = { "cpn-${++seq}" })
        val vid = "dQw4w9WgXcQ"

        // 1. Start playing YTM track -> sends StartPlayback once
        val a1 = rules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, false, true, 1_000L)
        assertEquals(1, a1.size)
        assertTrue(a1[0] is YtmHistoryRules.Action.StartPlayback)
        val cpn1 = (a1[0] as YtmHistoryRules.Action.StartPlayback).cpn

        // 2. 31s real continuous playback -> Watchtime [0.0..31.0]
        val a2 = rules.onTick(ListeningCatalog.YTM, vid, true, false, 31_000L, 200_000L, true, false, false, true, 32_000L)
        assertEquals(1, a2.size)
        val wt1 = a2[0] as YtmHistoryRules.Action.Watchtime
        assertEquals(cpn1, wt1.cpn)
        assertEquals(0.0, wt1.startSec, 0.01)
        assertEquals(31.0, wt1.endSec, 0.01)

        // 3. Forward seek 31s -> 120s in 1s wall time does NOT add skipped 89s
        val a3 = rules.onTick(ListeningCatalog.YTM, vid, true, false, 120_000L, 200_000L, true, false, false, true, 33_000L)
        assertTrue("Seek forward must not emit fake watchtime", a3.isEmpty())

        // 4. Pause after 15s -> flushes real [120..135]
        val a4 = rules.onTick(ListeningCatalog.YTM, vid, false, false, 135_000L, 200_000L, true, false, false, true, 48_000L)
        assertEquals(1, a4.size)
        val wt2 = a4[0] as YtmHistoryRules.Action.Watchtime
        assertEquals(120.0, wt2.startSec, 0.01)
        assertEquals(135.0, wt2.endSec, 0.01)

        // 5. Real repeat (back to 0s from >50% duration) starts a NEW cpn session
        val a5 = rules.onTick(ListeningCatalog.YTM, vid, true, false, 500L, 200_000L, true, false, false, true, 50_000L)
        val start2 = a5.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        assertNotEquals(cpn1, start2.cpn)
    }

    @Test
    fun blocksSpotifyTracksPrivateSessionOfflineAndSyncOff() {
        val rules = YtmHistoryRules(cpnFactory = { "cpn-guard" })
        val vid = "dQw4w9WgXcQ"
        assertTrue(rules.onTick(ListeningCatalog.SPOTIFY, vid, true, false, 0L, 200_000L, true, false, false, true, 1_000L).isEmpty())
        assertTrue(rules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, true, false, true, 1_000L).isEmpty())
        assertTrue(rules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, false, false, 1_000L).isEmpty())
        assertTrue(rules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, false, false, false, true, 1_000L).isEmpty())
        assertTrue(rules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, true, true, 1_000L).isEmpty())
    }

    @Test
    fun midPlaybackGuardStopsWithoutFlushingWhileCatalogSwitchFlushesFinal() {
        val vid = "dQw4w9WgXcQ"

        // Toggling privateSession = true mid-playback resets without emitting Watchtime
        val privRules = YtmHistoryRules(cpnFactory = { "cpn-priv" })
        privRules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, false, true, 1_000L)
        privRules.onTick(ListeningCatalog.YTM, vid, true, false, 15_000L, 200_000L, true, false, false, true, 16_000L)
        val privOut = privRules.onTick(ListeningCatalog.YTM, vid, true, false, 20_000L, 200_000L, true, true, false, true, 21_000L)
        assertEquals(listOf(YtmHistoryRules.Action.Reset), privOut)

        // Going offline mid-playback resets without emitting Watchtime
        val offRules = YtmHistoryRules(cpnFactory = { "cpn-off" })
        offRules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, false, true, 1_000L)
        offRules.onTick(ListeningCatalog.YTM, vid, true, false, 15_000L, 200_000L, true, false, false, true, 16_000L)
        val offOut = offRules.onTick(ListeningCatalog.YTM, vid, true, false, 20_000L, 200_000L, true, false, false, false, 21_000L)
        assertEquals(listOf(YtmHistoryRules.Action.Reset), offOut)

        // Switching to Spotify while online flushes final Watchtime without a global cancellation
        val swRules = YtmHistoryRules(cpnFactory = { "cpn-sw" })
        swRules.onTick(ListeningCatalog.YTM, vid, true, false, 0L, 200_000L, true, false, false, true, 1_000L)
        swRules.onTick(ListeningCatalog.YTM, vid, true, false, 15_000L, 200_000L, true, false, false, true, 16_000L)
        val swOut = swRules.onTick(ListeningCatalog.SPOTIFY, "4uLU6hMCjMI75M1A2tKUQC", true, false, 0L, 200_000L, true, false, false, true, 17_000L)
        assertEquals(1, swOut.size)
        val wt = swOut[0] as YtmHistoryRules.Action.Watchtime
        assertTrue(wt.isFinal)
        assertEquals(0.0, wt.startSec, 0.01)
        assertEquals(15.0, wt.endSec, 0.01)
    }

    // ── Seek vs repeat regression (review-ag1220 / ClipRegression + Probe60) ──

    @Test
    fun explicitSeekWithinSameItem() {
        var starts = 0
        val rules = com.music.spotui.di.YtmHistoryRules { "s" + (++starts) }
        val catalog = com.music.spotui.data.local.ListeningCatalog.YTM
        val id = "aaaaaaaaaaa"
        for (sec in 0..120) rules.onTick(catalog, id, true, false, sec * 1000L, 200000L, true, false, false, true, 1000L + sec * 1000L)
        rules.onTrackLeaving(catalog, id, 120000L, 200000L, true, true, false, false, true, 121001L, false)
        rules.onTick(catalog, id, true, false, 1000L, 200000L, true, false, false, true, 121050L)
        assertEquals("Manual seek to 1s must not count as a repeat", 1, starts)
    }

    @Test
    fun probe60ExplicitSeekWithinSameItemWithoutBuffering() {
        val id = "aaaaaaaaaaa"
        for (seekTo in listOf(0L, 1_000L, 3_000L, 10_000L)) {
            var starts = 0
            val rules = YtmHistoryRules { "s${++starts}" }
            val actions = mutableListOf<YtmHistoryRules.Action>()
            for (sec in 0..120) {
                actions += rules.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
            }
            val firstCpn = actions.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single().cpn
            val leave = rules.onTrackLeaving(ListeningCatalog.YTM, id, 120_000L, 200_000L, true, true, false, false, true, 121_001L, isFinal = false)
            assertTrue("leave must be non-final for seekTo=$seekTo", leave.filterIsInstance<YtmHistoryRules.Action.Watchtime>().all { !it.isFinal })

            val next = rules.onTick(ListeningCatalog.YTM, id, true, false, seekTo, 200_000L, true, false, false, true, 121_050L)
            assertEquals("seekTo=${seekTo}ms must keep single StartPlayback", 1, starts)
            assertTrue("seekTo=${seekTo}ms must not emit second StartPlayback: $next", next.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().isEmpty())

            // Play 15s from seekTo and verify new watchtime interval under the SAME cpn.
            val resumed = rules.onTick(ListeningCatalog.YTM, id, true, false, seekTo + 15_000L, 200_000L, true, false, false, true, 136_050L)
            val end = rules.onTrackLeaving(ListeningCatalog.YTM, id, seekTo + 15_000L, 200_000L, true, true, false, false, true, 136_100L, isFinal = true)
            val wt = (resumed + end).filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
            assertEquals("seekTo=${seekTo}ms must preserve cpn", firstCpn, wt.cpn)
            assertEquals("seekTo=${seekTo}ms startSec", seekTo / 1000.0, wt.startSec, 0.01)
            assertEquals("seekTo=${seekTo}ms endSec", (seekTo + 15_000L) / 1000.0, wt.endSec, 0.01)
        }
    }

    @Test
    fun probe60ExplicitSeekWithinSameItemWithBuffering() {
        val id = "aaaaaaaaaaa"
        for (seekTo in listOf(0L, 1_000L, 3_000L, 10_000L)) {
            var starts = 0
            val rules = YtmHistoryRules { "s${++starts}" }
            val actions = mutableListOf<YtmHistoryRules.Action>()
            for (sec in 0..120) {
                actions += rules.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
            }
            val firstCpn = actions.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single().cpn
            rules.onTrackLeaving(ListeningCatalog.YTM, id, 120_000L, 200_000L, true, true, false, false, true, 121_001L, isFinal = false)

            // Intermediate buffering ticks at target position before audio becomes audible again.
            val buf1 = rules.onTick(ListeningCatalog.YTM, id, false, true, seekTo, 200_000L, true, false, false, true, 121_050L)
            val buf2 = rules.onTick(ListeningCatalog.YTM, id, true, true, seekTo, 200_000L, true, false, false, true, 121_550L)
            assertTrue("buffering tick must not emit StartPlayback for seekTo=$seekTo", (buf1 + buf2).filterIsInstance<YtmHistoryRules.Action.StartPlayback>().isEmpty())

            val next = rules.onTick(ListeningCatalog.YTM, id, true, false, seekTo, 200_000L, true, false, false, true, 122_050L)
            assertEquals("seekTo=${seekTo}ms with buffering must keep single StartPlayback", 1, starts)
            assertTrue("seekTo=${seekTo}ms with buffering must not emit second StartPlayback: $next", next.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().isEmpty())

            // Play 15s from seekTo and verify new watchtime interval under the SAME cpn.
            val end = rules.onTrackLeaving(ListeningCatalog.YTM, id, seekTo + 15_000L, 200_000L, true, true, false, false, true, 137_050L, isFinal = true)
            val wt = end.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
            assertEquals("seekTo=${seekTo}ms with buffering must preserve cpn", firstCpn, wt.cpn)
            assertEquals(seekTo / 1000.0, wt.startSec, 0.01)
            assertEquals((seekTo + 15_000L) / 1000.0, wt.endSec, 0.01)
        }
    }

    @Test
    fun realRepeatWithIsFinalAndNaturalWrapStillStartNewCpn() {
        val id = "aaaaaaaaaaa"

        // Case 1: isFinal = true followed by restart at 0s -> new cpn + StartPlayback
        var starts1 = 0
        val r1 = YtmHistoryRules { "f${++starts1}" }
        for (sec in 0..120) {
            r1.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
        }
        val leaveFinal = r1.onTrackLeaving(ListeningCatalog.YTM, id, 125_000L, 200_000L, true, true, false, false, true, 126_001L, isFinal = true)
        assertTrue(leaveFinal.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single().isFinal)
        val restartAfterFinal = r1.onTick(ListeningCatalog.YTM, id, true, false, 500L, 200_000L, true, false, false, true, 126_050L)
        val startAfterFinal = restartAfterFinal.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        assertEquals("f2", startAfterFinal.cpn)

        // Case 2: natural wrap without explicit seek (onTrackLeaving not called) -> new cpn + StartPlayback
        var starts2 = 0
        val r2 = YtmHistoryRules { "w${++starts2}" }
        for (sec in 0..120) {
            r2.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
        }
        val wrap = r2.onTick(ListeningCatalog.YTM, id, true, false, 500L, 200_000L, true, false, false, true, 121_500L)
        val startAfterWrap = wrap.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        assertEquals("w2", startAfterWrap.cpn)

        // Case 3: explicit seek consumed at 10s, then later natural wrap from 120s to 500ms -> new cpn + StartPlayback
        var starts3 = 0
        val r3 = YtmHistoryRules { "c${++starts3}" }
        for (sec in 0..120) {
            r3.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
        }
        r3.onTrackLeaving(ListeningCatalog.YTM, id, 120_000L, 200_000L, true, true, false, false, true, 121_001L, isFinal = false)
        r3.onTick(ListeningCatalog.YTM, id, true, false, 10_000L, 200_000L, true, false, false, true, 121_050L)
        assertEquals(1, starts3)
        // Advance back past 50% duration
        r3.onTick(ListeningCatalog.YTM, id, true, false, 120_000L, 200_000L, true, false, false, true, 231_050L)
        val wrapAfterSeek = r3.onTick(ListeningCatalog.YTM, id, true, false, 500L, 200_000L, true, false, false, true, 232_050L)
        val startAfterConsumedSeek = wrapAfterSeek.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        assertEquals("c2", startAfterConsumedSeek.cpn)
    }

    @Test
    fun backwardSeekResetsHeartbeatBaselineSo31sAfterSeekReportsWatchtime() {
        val id = "aaaaaaaaaaa"
        var starts = 0
        val rules = YtmHistoryRules { "hb${++starts}" }
        for (sec in 0..120) {
            rules.onTick(ListeningCatalog.YTM, id, true, false, sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L)
        }
        rules.onTrackLeaving(ListeningCatalog.YTM, id, 120_000L, 200_000L, true, true, false, false, true, 121_001L, isFinal = false)
        rules.onTick(ListeningCatalog.YTM, id, true, false, 1_000L, 200_000L, true, false, false, true, 121_050L)
        assertEquals(1, starts)

        val hb = rules.onTick(ListeningCatalog.YTM, id, true, false, 32_000L, 200_000L, true, false, false, true, 152_050L)
        val wt = hb.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        assertEquals("hb1", wt.cpn)
        assertEquals(1.0, wt.startSec, 0.01)
        assertEquals(32.0, wt.endSec, 0.01)
    }
}
