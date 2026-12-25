package com.music.spotui.di

import androidx.media3.common.Player
import com.music.spotui.data.local.ListeningCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class LocalPlayerDiscontinuityTest {

    private fun localPlayerSource(): String {
        val candidates = listOf(
            File("src/main/java/com/music/spotui/di/LocalPlayer.kt"),
            File("app/src/main/java/com/music/spotui/di/LocalPlayer.kt"),
            File("base/app/src/main/java/com/music/spotui/di/LocalPlayer.kt"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate LocalPlayer.kt from ${File(".").absolutePath}")
        return file.readText()
    }

    private fun extractFunctionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        require(start >= 0) { "Signature not found: $signature" }
        val openBrace = source.indexOf('{', start)
        require(openBrace >= 0) { "Opening brace not found for: $signature" }
        var depth = 0
        for (i in openBrace until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(start, i + 1)
                }
            }
        }
        error("Closing brace not found for: $signature")
    }

    private fun classify(reason: Int, oldIndex: Int, newIndex: Int) =
        classifyLocalDiscontinuity(
            reason = reason,
            oldMediaItemIndex = oldIndex,
            newMediaItemIndex = newIndex,
        )

    @Test
    fun scenario1_userSeekWithinOneTrackKeepsCpnAndCreditsOnlyAudibleTime() {
        val id = "aaaaaaaaaaa"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "seek${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        // A user seek inside the same queue entry does not leave the track.
        assertEquals(
            DiscontinuityHistoryAction.REPORT_NON_FINAL,
            classify(Player.DISCONTINUITY_REASON_SEEK, 0, 0),
        )

        for (sec in 0..20) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }
        // Forward seek 20s -> 120s
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 20_000L, 200_000L, true, true, false, false, true, 21_050L, isFinal = false)
        emitted += rules.onActualProgress(ListeningCatalog.YTM, id, true, false, false, 120_000L, 200_000L, true, false, false, true, 21_100L)
        for (sec in 121..130) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 21_100L + (sec - 120) * 1_000L,
            )
        }
        // Backward seek 130s -> 5s
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 130_000L, 200_000L, true, true, false, false, true, 31_150L, isFinal = false)
        emitted += rules.onActualProgress(ListeningCatalog.YTM, id, true, false, false, 5_000L, 200_000L, true, false, false, true, 31_200L)
        for (sec in 6..15) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 31_200L + (sec - 5) * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 15_000L, 200_000L, true, true, false, false, true, 41_250L, isFinal = true)

        assertEquals("both user seeks stay on the same cpn", 1, seq.get())
        val total = emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>().sumOf { it.endSec - it.startSec }
        assertEquals("skipped time must not be credited", 40.0, total, 0.01)
    }

    @Test
    fun scenario2_userSeekToAnotherQueueEntryReportsFinalAndMintsNewCpn() {
        val id = "aaaaaaaaaaa"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "jump${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        assertEquals(
            DiscontinuityHistoryAction.REPORT_FINAL,
            classify(Player.DISCONTINUITY_REASON_SEEK, 0, 1),
        )

        for (sec in 0..20) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }
        val firstStart = emitted.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        val leaving = rules.onTrackLeaving(
            ListeningCatalog.YTM, id, 20_000L, 200_000L,
            true, true, false, false, true, 21_000L, isFinal = true,
        )
        val finalWatch = leaving.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        assertTrue(finalWatch.isFinal)
        assertEquals(firstStart.cpn, finalWatch.cpn)
        assertEquals(20.0, finalWatch.endSec, 0.01)

        val next = rules.onActualProgress(
            ListeningCatalog.YTM, id, true, false, false,
            0L, 200_000L, true, false, false, true, 21_100L,
        )
        val secondStart = next.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()
        assertNotEquals("the new queue entry cannot reuse the closed cpn", firstStart.cpn, secondStart.cpn)
        assertEquals(2, seq.get())
    }

    @Test
    fun scenario3_repeatingTheSameTrackKeepsOneCpnAndCountsOnlyAudibleTime() {
        val id = "aaaaaaaaaaa"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "repeat${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        // Repeat / restart at the same queue index is an in-place seek.
        assertEquals(
            DiscontinuityHistoryAction.REPORT_NON_FINAL,
            classify(Player.DISCONTINUITY_REASON_SEEK, 0, 0),
        )

        for (sec in 0..20) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(
            ListeningCatalog.YTM, id, 20_000L, 200_000L,
            true, true, false, false, true, 21_050L, isFinal = false,
        )
        emitted += rules.onActualProgress(
            ListeningCatalog.YTM, id, true, false, false,
            0L, 200_000L, true, false, false, true, 21_100L,
        )
        for (sec in 1..10) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 21_100L + sec * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(
            ListeningCatalog.YTM, id, 10_000L, 200_000L,
            true, true, false, false, true, 32_150L, isFinal = true,
        )

        assertEquals("a repeat must not split the cpn", 1, seq.get())
        assertEquals(
            30.0,
            emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>().sumOf { it.endSec - it.startSec },
            0.01,
        )
        assertEquals(1, emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>().count { it.isFinal })
    }

    @Test
    fun scenario4_bufferingAndNetworkRecoveryCountOnlyAudibleTime() {
        val id = "bbbbbbbbbbb"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "net${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        for (sec in 0..15) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }
        // Buffering stall (online) pauses segment without counting stall duration.
        emitted += rules.onActualProgress(
            ListeningCatalog.YTM, id, true, true, false,
            15_000L, 200_000L, true, false, false, true, 19_000L,
        )
        // Resume online playback at the stalled position (15s) first, matching real ExoPlayer STATE_READY.
        for (sec in 15..25) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, true, false, false,
                sec * 1_000L, 200_000L, true, false, false, true, 20_000L + (sec - 15) * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 25_000L, 200_000L, true, true, false, false, true, 30_100L, isFinal = true)
        assertEquals(1, seq.get())
        assertEquals(25.0, emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>().sumOf { it.endSec - it.startSec }, 0.01)

        // Going offline resets session cleanly; network recovery starts fresh without retroactive replay.
        val offlineSeq = AtomicInteger(0)
        val netRules = YtmHistoryRules { "rec${offlineSeq.incrementAndGet()}" }
        netRules.onActualProgress(ListeningCatalog.YTM, id, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        val dropped = netRules.onActualProgress(ListeningCatalog.YTM, id, true, false, false, 10_000L, 200_000L, true, false, false, false, 11_000L)
        assertEquals(listOf(YtmHistoryRules.Action.Reset), dropped)
        val recovered = netRules.onActualProgress(ListeningCatalog.YTM, id, true, false, false, 10_000L, 200_000L, true, false, false, true, 20_000L)
        assertEquals(1, recovered.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().size)
        assertEquals(2, offlineSeq.get())
    }

    @Test
    fun scenario5_audioToClipToggleDoesNotSplitCpnOrDoubleCount() {
        val id = "ccccccccccc"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "clip${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        // Audio-only 0..20s, video surface toggled on/off while audio continues uninterrupted to 60s.
        for (sec in 0..60) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, actuallyPlaying = true, isBuffering = false, audioSuppressed = false,
                positionMs = sec * 1_000L, durationMs = 200_000L,
                syncEnabled = true, privateSession = false, dataSaver = false, online = true,
                elapsedNowMs = 1_000L + sec * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 60_000L, 200_000L, true, true, false, false, true, 61_100L, isFinal = true)

        assertEquals(1, seq.get())
        assertEquals(60.0, emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>().sumOf { it.endSec - it.startSec }, 0.01)
    }

    @Test
    fun scenario6_realQueueTransitionBetweenIdenticalConsecutiveTracksStillMintsSecondCpn() {
        val id = "aaaaaaaaaaa"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "q${seq.incrementAndGet()}" }

        // Even with the same videoId on idx 0 and idx 1, every real leaving discontinuity emits REPORT_FINAL.
        for (reason in listOf(
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_SKIP,
            Player.DISCONTINUITY_REASON_SEEK,
            Player.DISCONTINUITY_REASON_REMOVE,
        )) {
            assertEquals(
                "reason=$reason must close track 1 on idx 0 -> idx 1",
                DiscontinuityHistoryAction.REPORT_FINAL,
                classify(reason, 0, 1),
            )
        }

        val firstStart = rules.onTick(
            ListeningCatalog.YTM, id, true, false,
            0L, 200_000L, true, false, false, true, 1_000L,
        ).filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()

        for (sec in 1..65) {
            rules.onTick(
                ListeningCatalog.YTM, id, true, false,
                sec * 1_000L, 200_000L, true, false, false, true, 1_000L + sec * 1_000L,
            )
        }

        val leave = rules.onTrackLeaving(
            ListeningCatalog.YTM, id, 65_000L, 200_000L,
            true, true, false, false, true, 66_001L, isFinal = true,
        )
        assertTrue(leave.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single().isFinal)

        val secondStart = rules.onTick(
            ListeningCatalog.YTM, id, true, false,
            0L, 200_000L, true, false, false, true, 66_100L,
        ).filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single()

        assertEquals(2, seq.get())
        assertNotEquals(firstStart.cpn, secondStart.cpn)
    }

    @Test
    fun scenario7_trackAndServiceSwitchClosesYtmWithoutPollutingSpotify() {
        val ytmA = "aaaaaaaaaaa"
        val ytmB = "ddddddddddd"
        val spotifyId = "4uLU6hMCjMI75M1A2tKUQC"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "sw${seq.incrementAndGet()}" }

        val s1 = rules.onActualProgress(ListeningCatalog.YTM, ytmA, true, false, false, 0L, 200_000L, true, false, false, true, 1_000L)
        rules.onActualProgress(ListeningCatalog.YTM, ytmA, true, false, false, 18_000L, 200_000L, true, false, false, true, 19_000L)
        val s2 = rules.onActualProgress(ListeningCatalog.YTM, ytmB, true, false, false, 0L, 200_000L, true, false, false, true, 19_200L)
        val cpnA = s1.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single().cpn
        val wtA = s2.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        val cpnB = s2.filterIsInstance<YtmHistoryRules.Action.StartPlayback>().single().cpn
        assertEquals(cpnA, wtA.cpn)
        assertTrue(wtA.isFinal)
        assertEquals(18.0, wtA.endSec, 0.01)
        assertNotEquals(cpnA, cpnB)

        // Switching from YTM to Spotify flushes final YTM interval without cancelling the pending sends.
        rules.onActualProgress(ListeningCatalog.YTM, ytmB, true, false, false, 22_000L, 200_000L, true, false, false, true, 41_200L)
        val toSpotify = rules.onActualProgress(ListeningCatalog.SPOTIFY, spotifyId, true, false, false, 0L, 200_000L, true, false, false, true, 41_500L)
        val wtB = toSpotify.filterIsInstance<YtmHistoryRules.Action.Watchtime>().single()
        assertEquals(cpnB, wtB.cpn)
        assertTrue(wtB.isFinal)
        assertEquals(22.0, wtB.endSec, 0.01)
        assertEquals(listOf(wtB), toSpotify)
    }

    @Test
    fun scenario8_lockedScreenBackgroundTickerReportsPeriodicWatchtimeWithSingleCpn() {
        val id = "eeeeeeeeeee"
        val seq = AtomicInteger(0)
        val rules = YtmHistoryRules { "bg${seq.incrementAndGet()}" }
        val emitted = mutableListOf<YtmHistoryRules.Action>()

        // Simulate 1s background progressTicker ticks for 95s while screen is locked (no UI/video involvement).
        for (sec in 0..95) {
            emitted += rules.onActualProgress(
                ListeningCatalog.YTM, id, actuallyPlaying = true, isBuffering = false, audioSuppressed = false,
                positionMs = sec * 1_000L, durationMs = 200_000L,
                syncEnabled = true, privateSession = false, dataSaver = false, online = true,
                elapsedNowMs = 1_000L + sec * 1_000L,
            )
        }
        emitted += rules.onTrackLeaving(ListeningCatalog.YTM, id, 95_000L, 200_000L, true, true, false, false, true, 96_050L, isFinal = true)

        assertEquals(1, seq.get())
        val watchtimes = emitted.filterIsInstance<YtmHistoryRules.Action.Watchtime>()
        assertEquals(4, watchtimes.size) // 30s, 60s, 90s heartbeats + final 5s
        assertEquals(95.0, watchtimes.sumOf { it.endSec - it.startSec }, 0.01)
    }

    @Test
    fun scenario9_classifierReportsFinalOnlyWhenTheSourceTrackLeaves() {
        // A transition, skip or removal closes the source track at any index pair.
        for (reason in listOf(
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION,
            Player.DISCONTINUITY_REASON_SKIP,
            Player.DISCONTINUITY_REASON_REMOVE,
        )) {
            assertEquals("in-place reason=$reason", DiscontinuityHistoryAction.REPORT_FINAL, classify(reason, 2, 2))
            assertEquals("cross-index reason=$reason", DiscontinuityHistoryAction.REPORT_FINAL, classify(reason, 2, 3))
        }

        // A seek keeps the current session on the same entry and closes it on another entry.
        assertEquals(DiscontinuityHistoryAction.REPORT_NON_FINAL, classify(Player.DISCONTINUITY_REASON_SEEK, 2, 2))
        assertEquals(DiscontinuityHistoryAction.REPORT_FINAL, classify(Player.DISCONTINUITY_REASON_SEEK, 2, 3))

        // Discontinuities that are not a leaving transition are hushed.
        assertEquals(DiscontinuityHistoryAction.SUPPRESS, classify(Player.DISCONTINUITY_REASON_INTERNAL, 2, 2))
        assertEquals(DiscontinuityHistoryAction.SUPPRESS, classify(Player.DISCONTINUITY_REASON_INTERNAL, 2, 3))
    }

    @Test
    fun localPlayer_onPositionDiscontinuityUsesTheClassifierWithoutASwapGuard() {
        val body = extractFunctionBody(
            localPlayerSource(),
            "override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int)",
        )
        assertTrue(
            "LocalPlayer.onPositionDiscontinuity must classify the discontinuity",
            body.contains("classifyLocalDiscontinuity"),
        )
        assertFalse(
            "the removed bitrate swap guard must not survive in the callback",
            body.contains("BitrateSwapGuard"),
        )
        assertFalse(
            "the removed swap flag must not survive in the callback",
            body.contains("swappingBitrate"),
        )
        assertFalse(
            "the removed swap guard flag must not survive in the callback",
            body.contains("swapGuardMatchesOld"),
        )
    }

    @Test
    fun localPlayer_setClipStartHoldMustNotReregisterAudioHold() {
        val body = extractFunctionBody(
            localPlayerSource(),
            "fun setClipStartHold(hold: Boolean)",
        )
        assertFalse(
            "LocalPlayer.setClipStartHold is a downstream actuator and must not re-entrantly call registerAudioHold",
            body.contains("registerAudioHold"),
        )
    }
}
