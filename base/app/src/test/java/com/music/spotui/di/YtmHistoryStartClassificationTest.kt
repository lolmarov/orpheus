package com.music.spotui.di

import app.myspoti.ytmusic.InnerTube
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * Regression for the 5/5 START rejects: every `player` answer must surface a concrete,
 * anonymized reason, and a partial answer (playback only) must send exactly one real
 * playback ping, state the missing watchtime, and close the session without fake data.
 */
class YtmHistoryStartClassificationTest {

    private data class SentPing(val url: String, val params: Map<String, String>, val authUser: String)

    private class FakeTransport(
        private val resolve: suspend (String, String, String) -> InnerTube.PlaybackTrackingResolution = { _, _, _ -> full() },
        private val ping: suspend (SentPing) -> InnerTube.TrackingPingResult = { acked() },
    ) : YtmTrackingTransport {
        val sentPings: MutableList<SentPing> = Collections.synchronizedList(mutableListOf())

        override suspend fun playbackTracking(
            videoId: String,
            cpn: String,
            authUser: String,
        ): InnerTube.PlaybackTracking? = resolve(videoId, cpn, authUser).tracking

        override suspend fun resolvePlaybackTracking(
            videoId: String,
            cpn: String,
            authUser: String,
        ): InnerTube.PlaybackTrackingResolution = resolve(videoId, cpn, authUser)

        override suspend fun sendTrackingPing(
            baseUrl: String,
            params: Map<String, String>,
            authUser: String,
        ): InnerTube.TrackingPingResult {
            val sent = SentPing(baseUrl, params, authUser)
            sentPings += sent
            return ping(sent)
        }
    }

    private fun perm() = PermissionSnapshot(
        signedIn = true,
        online = true,
        syncEnabled = true,
        privateSession = false,
        dataSaver = false,
        epoch = 1L,
        accountKey = "ytm_channel_aaa",
        authUser = "1",
    )

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(10L)
        }
    }

    @Test
    fun missingWatchtimeSendsSinglePlaybackAndClosesSessionWithoutFakeWatchtime() = withScope { scope ->
        val events = Collections.synchronizedList(mutableListOf<String>())
        val transport = FakeTransport(resolve = { _, _, _ -> partial() })
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm() },
            scope = scope,
            onTerminalEvent = { kind, state, httpCode, reason ->
                events += "${kind.name}:${state.name}:$httpCode:$reason"
            },
        )

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-partial-1", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-partial-1", 0.0, 30.0, 30.0, isFinal = true),
            ),
        )
        awaitCondition { events.size == 1 && dispatcher.activeSessionCount() == 0 }

        assertEquals(listOf("START_PLAYBACK:ACKED:204:watchtime_missing"), events.toList())
        assertEquals("exactly one real playback ping", 1, transport.sentPings.size)
        val ping = transport.sentPings.single()
        assertTrue(ping.url.endsWith("/stats/playback"))
        assertEquals("cpn-partial-1", ping.params["cpn"])
        assertEquals("dQw4w9WgXcQ", ping.params["docid"])
        val partialRecord = dispatcher.snapshotRecords().last { it.kind == DispatchKind.START_PLAYBACK }
        assertEquals(DispatchState.ACKED, partialRecord.state)
        assertEquals("watchtime_missing", partialRecord.detail)
        assertTrue(
            "no watchtime ping may be fabricated",
            dispatcher.snapshotRecords().none { it.kind == DispatchKind.WATCHTIME && it.state == DispatchState.ACKED },
        )
    }

    @Test
    fun startRejectionsExposeConcreteAnonymizedReasons() = withScope { scope ->
        val cases = linkedMapOf(
            "cpn-invalid" to (invalidId() to "invalid_video_id"),
            "cpn-empty" to (emptyCpn() to "empty_cpn"),
            "cpn-playability" to (playability() to "playability_unplayable"),
            "cpn-no-tracking" to (noTracking() to "no_tracking"),
            "cpn-no-playback" to (missingPlayback() to "missing_playback_url"),
            "cpn-unsafe" to (unsafe() to "unsafe_url"),
        )
        for ((cpn, spec) in cases) {
            val (resolution, expected) = spec
            val events = Collections.synchronizedList(mutableListOf<String>())
            val transport = FakeTransport(resolve = { _, _, _ -> resolution })
            val dispatcher = YtmHistoryDispatcher(
                transportProvider = { transport },
                permissionsProvider = { perm() },
                scope = scope,
                onTerminalEvent = { kind, state, _, reason -> events += "${kind.name}:${state.name}:$reason" },
            )
            dispatcher.dispatch(listOf(YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", cpn, 0.0)))
            awaitCondition { events.size == 1 && dispatcher.activeSessionCount() == 0 }
            assertEquals("cpn=$cpn", "START_PLAYBACK:REJECTED:$expected", events.single())
            assertTrue("no ping on rejected start ($cpn)", transport.sentPings.isEmpty())
            val joined = events.joinToString("|") + dispatcher.snapshotRecords().joinToString("|") { it.detail }
            assertTrue("reason must not leak ids/urls ($cpn)", !joined.contains("youtube.com") && !joined.contains("dQw4w9WgXcQ"))
        }
    }

    @Test
    fun startTrackingTimeoutIsReportedAsTimeout() = withScope { scope ->
        val never = CompletableDeferred<InnerTube.PlaybackTrackingResolution>()
        val events = Collections.synchronizedList(mutableListOf<String>())
        val transport = FakeTransport(resolve = { _, _, _ -> never.await() })
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm() },
            scope = scope,
            trackingTimeoutMs = 50L,
            onTerminalEvent = { kind, state, _, reason -> events += "${kind.name}:${state.name}:$reason" },
        )
        dispatcher.dispatch(listOf(YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-timeout", 0.0)))
        awaitCondition { events.size == 1 && dispatcher.activeSessionCount() == 0 }
        assertEquals(listOf("START_PLAYBACK:REJECTED:timeout"), events.toList())
        assertTrue(transport.sentPings.isEmpty())
    }

}

private fun full() = InnerTube.PlaybackTrackingResolution(
    status = InnerTube.PlayerTrackingStatus.OK,
    playbackUrl = "https://s.youtube.com/api/stats/playback",
    watchtimeUrl = "https://s.youtube.com/api/stats/watchtime",
)

private fun partial() = InnerTube.PlaybackTrackingResolution(
    status = InnerTube.PlayerTrackingStatus.MISSING_WATCHTIME,
    playbackUrl = "https://s.youtube.com/api/stats/playback",
)

private fun invalidId() = InnerTube.PlaybackTrackingResolution(InnerTube.PlayerTrackingStatus.INVALID_VIDEO_ID)

private fun emptyCpn() = InnerTube.PlaybackTrackingResolution(InnerTube.PlayerTrackingStatus.EMPTY_CPN)

private fun playability() = InnerTube.PlaybackTrackingResolution(
    status = InnerTube.PlayerTrackingStatus.PLAYABILITY_ERROR,
    playability = "UNPLAYABLE",
)

private fun noTracking() = InnerTube.PlaybackTrackingResolution(InnerTube.PlayerTrackingStatus.NO_TRACKING)

private fun missingPlayback() = InnerTube.PlaybackTrackingResolution(
    status = InnerTube.PlayerTrackingStatus.MISSING_PLAYBACK_URL,
)

private fun unsafe() = InnerTube.PlaybackTrackingResolution(InnerTube.PlayerTrackingStatus.UNSAFE_URL)

private fun acked() = InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.ACKED, 204)
