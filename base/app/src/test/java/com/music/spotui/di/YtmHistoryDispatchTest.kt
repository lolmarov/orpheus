package com.music.spotui.di

import app.myspoti.ytmusic.InnerTube
import com.music.spotui.data.local.ListeningCatalog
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

class YtmHistoryDispatchTest {

    private data class SentPing(
        val url: String,
        val params: Map<String, String>,
        val authUser: String,
    )

    private class FakeTransport(
        private val trackingResult: suspend (String, String, String) -> InnerTube.PlaybackTracking? = { _, _, _ ->
            InnerTube.PlaybackTracking(
                playbackUrl = "https://s.youtube.com/api/stats/playback",
                watchtimeUrl = "https://s.youtube.com/api/stats/watchtime",
            )
        },
        private val pingResult: suspend (SentPing) -> InnerTube.TrackingPingResult = {
            InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.ACKED, 204)
        },
    ) : YtmTrackingTransport {
        val trackingCalls: MutableList<Triple<String, String, String>> =
            Collections.synchronizedList(mutableListOf())
        val sentPings: MutableList<SentPing> =
            Collections.synchronizedList(mutableListOf())

        override suspend fun playbackTracking(
            videoId: String,
            cpn: String,
            authUser: String,
        ): InnerTube.PlaybackTracking? {
            trackingCalls += Triple(videoId, cpn, authUser)
            return trackingResult(videoId, cpn, authUser)
        }

        override suspend fun sendTrackingPing(
            baseUrl: String,
            params: Map<String, String>,
            authUser: String,
        ): InnerTube.TrackingPingResult {
            val call = SentPing(baseUrl, params, authUser)
            sentPings += call
            return pingResult(call)
        }
    }

    private fun perm(
        signedIn: Boolean = true,
        online: Boolean = true,
        syncEnabled: Boolean = true,
        privateSession: Boolean = false,
        dataSaver: Boolean = false,
        epoch: Long = 1L,
        accountKey: String = "ytm_channel_aaa",
        authUser: String = "1",
    ) = PermissionSnapshot(
        signedIn = signedIn,
        online = online,
        syncEnabled = syncEnabled,
        privateSession = privateSession,
        dataSaver = dataSaver,
        epoch = epoch,
        accountKey = accountKey,
        authUser = authUser,
    )

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) delay(10L)
        }
    }

    private fun withScope(block: suspend (CoroutineScope) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            block(scope)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun watchtimeQueuedDuringLatePlaybackTrackingIsSerializedAndNeverDropped() = withScope { scope ->
        val trackingStarted = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<InnerTube.PlaybackTracking?>()
        val transport = FakeTransport(
            trackingResult = { _, _, _ ->
                trackingStarted.complete(Unit)
                gate.await()
            },
        )
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm(authUser = "2") },
            scope = scope,
        )

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn1", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn1", 0.0, 30.0, 30.0, isFinal = false),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn1", 30.0, 65.0, 65.0, isFinal = true),
            ),
        )
        withTimeout(3_000L) { trackingStarted.await() }
        assertEquals(1, transport.trackingCalls.size)
        assertEquals("2", transport.trackingCalls[0].third)
        assertTrue("Pings must wait for playbackTracking", transport.sentPings.isEmpty())

        gate.complete(
            InnerTube.PlaybackTracking(
                "https://s.youtube.com/api/stats/playback",
                "https://s.youtube.com/api/stats/watchtime",
            ),
        )
        awaitCondition { transport.sentPings.size == 3 && dispatcher.activeSessionCount() == 0 }

        assertTrue(transport.sentPings[0].url.endsWith("/playback"))
        assertTrue(transport.sentPings[1].url.endsWith("/watchtime"))
        assertEquals("30.0", transport.sentPings[1].params["et"])
        assertTrue(transport.sentPings[2].url.endsWith("/watchtime"))
        assertEquals("1", transport.sentPings[2].params["final"])
        assertTrue(transport.sentPings.all { it.authUser == "2" })
        assertEquals("Finished session must be removed", 0, dispatcher.activeSessionCount())

        val states = dispatcher.snapshotRecords().map { it.state }
        assertTrue(states.contains(DispatchState.CREATED))
        assertTrue(states.contains(DispatchState.SENT))
        assertEquals(3, states.count { it == DispatchState.ACKED })
    }

    @Test
    fun missingTrackingUrlsRejectsAndDropsSessionCleanly() = withScope { scope ->
        val transport = FakeTransport(trackingResult = { _, _, _ -> null })
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm() },
            scope = scope,
        )

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-miss", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-miss", 0.0, 30.0, 30.0, isFinal = true),
            ),
        )
        awaitCondition {
            dispatcher.activeSessionCount() == 0 &&
                dispatcher.snapshotRecords().any { it.state == DispatchState.REJECTED }
        }

        assertTrue(transport.sentPings.isEmpty())
    }

    @Test
    fun authAndRateLimitErrorsTerminateWithoutBlindRetry() = withScope { scope ->
        for (code in listOf(401, 403, 429)) {
            val status = InnerTube.classifyTrackingHttpStatus(code).status
            val transport = FakeTransport(
                pingResult = { InnerTube.TrackingPingResult(status, code, "http_$code") },
            )
            val dispatcher = YtmHistoryDispatcher(
                transportProvider = { transport },
                permissionsProvider = { perm() },
                scope = scope,
            )

            dispatcher.dispatch(
                listOf(
                    YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-$code", 0.0),
                    YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-$code", 0.0, 30.0, 30.0, isFinal = true),
                ),
            )
            awaitCondition {
                dispatcher.activeSessionCount() == 0 &&
                    dispatcher.snapshotRecords().any { it.state == DispatchState.REJECTED && it.httpCode == code }
            }
            assertEquals("HTTP $code must not blindly retry or continue", 1, transport.sentPings.size)
        }
    }

    @Test
    fun server5xxAndTimeoutAreMarkedUnknownAndNeverBlindlyRetried() = withScope { scope ->
        val transport5xx = FakeTransport(
            pingResult = { InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.SERVER_UNKNOWN, 503, "http_503") },
        )
        val dispatcher5xx = YtmHistoryDispatcher(
            transportProvider = { transport5xx },
            permissionsProvider = { perm() },
            scope = scope,
        )
        dispatcher5xx.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-503", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-503", 0.0, 30.0, 30.0, isFinal = true),
            ),
        )
        awaitCondition {
            dispatcher5xx.activeSessionCount() == 0 &&
                dispatcher5xx.snapshotRecords().count { it.state == DispatchState.UNKNOWN } == 2
        }
        assertEquals(2, transport5xx.sentPings.size)

        val hangGate = CompletableDeferred<InnerTube.TrackingPingResult>()
        val transportTimeout = FakeTransport(pingResult = { hangGate.await() })
        val dispatcherTimeout = YtmHistoryDispatcher(
            transportProvider = { transportTimeout },
            permissionsProvider = { perm() },
            scope = scope,
            pingTimeoutMs = 120L,
        )
        dispatcherTimeout.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-to", 0.0),
            ),
        )
        awaitCondition {
            dispatcherTimeout.snapshotRecords().any { it.state == DispatchState.UNKNOWN && it.detail == "timeout" }
        }
        assertEquals(1, transportTimeout.sentPings.size)
        hangGate.cancel()
    }

    @Test
    fun accountSwitchAndPermissionLossCancelInFlightWithoutSendingPing() = withScope { scope ->
        val scenarios = listOf<(PermissionSnapshot) -> PermissionSnapshot>(
            { it.copy(signedIn = false) },
            { it.copy(epoch = it.epoch + 1L) },
            { it.copy(accountKey = "ytm_channel_bbb") },
            { it.copy(authUser = "3") },
            { it.copy(syncEnabled = false) },
            { it.copy(dataSaver = true) },
            { it.copy(privateSession = true) },
            { it.copy(online = false) },
        )

        for ((idx, mutate) in scenarios.withIndex()) {
            val currentPerm = java.util.concurrent.atomic.AtomicReference(perm(epoch = 10L + idx))
            val trackingStarted = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<InnerTube.PlaybackTracking?>()
            val transport = FakeTransport(
                trackingResult = { _, _, _ ->
                    trackingStarted.complete(Unit)
                    gate.await()
                },
            )
            val dispatcher = YtmHistoryDispatcher(
                transportProvider = { transport },
                permissionsProvider = { currentPerm.get() },
                scope = scope,
            )

            dispatcher.dispatch(
                listOf(
                    YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-race-$idx", 0.0),
                    YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-race-$idx", 0.0, 30.0, 30.0, isFinal = true),
                ),
            )
            withTimeout(3_000L) { trackingStarted.await() }
            assertEquals(1, dispatcher.activeSessionCount())

            // Lose permission / switch account BEFORE playbackTracking returns.
            currentPerm.set(mutate(currentPerm.get()))
            gate.complete(
                InnerTube.PlaybackTracking(
                    "https://s.youtube.com/api/stats/playback",
                    "https://s.youtube.com/api/stats/watchtime",
                ),
            )
            awaitCondition { dispatcher.activeSessionCount() == 0 }

            assertTrue("Scenario $idx must send zero pings after losing permission/epoch", transport.sentPings.isEmpty())
        }
    }

    @Test
    fun repeatSongAndYtmToSpotifyTransitionKeepSessionsIsolatedAndClean() = withScope { scope ->
        val transport = FakeTransport()
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm() },
            scope = scope,
        )

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-a", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-a", 0.0, 45.0, 45.0, isFinal = true),
            ),
        )
        awaitCondition { transport.sentPings.size == 2 && dispatcher.activeSessionCount() == 0 }

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-b", 0.0),
                YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-b", 0.0, 20.0, 20.0, isFinal = true),
            ),
        )
        awaitCondition { transport.sentPings.size == 4 && dispatcher.activeSessionCount() == 0 }

        assertEquals("cpn-a", transport.sentPings[0].params["cpn"])
        assertEquals("cpn-a", transport.sentPings[1].params["cpn"])
        assertEquals("cpn-b", transport.sentPings[2].params["cpn"])
        assertEquals("cpn-b", transport.sentPings[3].params["cpn"])

        // Reset clears active sessions immediately.
        dispatcher.dispatch(listOf(YtmHistoryRules.Action.Reset))
        assertEquals(0, dispatcher.activeSessionCount())
    }

    @Test
    fun terminalTelemetryEmitsAnonymizedStatusAndHttpCodeWithoutUrlsOrIds() = withScope { scope ->
        val events = Collections.synchronizedList(mutableListOf<String>())
        val videoId = "dQw4w9WgXcQ"
        val cpn = "secretCpn12345"
        val accountKey = "ytm_channel_secret999"

        val statuses = ArrayDeque(
            listOf(
                InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.ACKED, 204),
                InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.AUTH_REJECTED, 403, "http_403"),
                InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.SERVER_UNKNOWN, 503, "https://s.youtube.com/secret?cpn=$cpn"),
            ),
        )
        val transport = FakeTransport(
            pingResult = { synchronized(statuses) { statuses.removeFirst() } },
        )
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm(accountKey = accountKey, authUser = "2") },
            scope = scope,
            onTerminalEvent = { kind, state, httpCode, reason ->
                events += "${kind.name}:${state.name}:$httpCode:$reason"
            },
        )

        dispatcher.dispatch(
            listOf(
                YtmHistoryRules.Action.StartPlayback(videoId, cpn, 0.0),
                YtmHistoryRules.Action.Watchtime(videoId, cpn, 0.0, 20.0, 20.0, isFinal = true),
            ),
        )
        awaitCondition { events.size == 2 && dispatcher.activeSessionCount() == 0 }
        assertEquals("START_PLAYBACK:ACKED:204:", events[0])
        assertEquals("WATCHTIME:REJECTED:403:http_403", events[1])

        dispatcher.dispatch(listOf(YtmHistoryRules.Action.StartPlayback(videoId, "cpn-503", 0.0)))
        awaitCondition { events.size == 3 }
        assertEquals("START_PLAYBACK:UNKNOWN:503:redacted", events[2])

        val joined = events.joinToString("|")
        assertTrue("Telemetry must not leak videoId", !joined.contains(videoId))
        assertTrue("Telemetry must not leak cpn", !joined.contains(cpn))
        assertTrue("Telemetry must not leak accountKey", !joined.contains(accountKey))
        assertTrue("Telemetry must not leak URLs", !joined.contains("youtube.com") && !joined.contains("http://") && !joined.contains("https://"))
    }

    @Test
    fun enqueueWatchtimeDropsWhenAuthUserChangesAfterStart() = withScope { scope ->
        val currentPerm = java.util.concurrent.atomic.AtomicReference(perm(authUser = "1"))
        val gate = CompletableDeferred<InnerTube.PlaybackTracking?>()
        val started = CompletableDeferred<Unit>()
        val transport = FakeTransport(
            trackingResult = { _, _, _ ->
                started.complete(Unit)
                gate.await()
            },
        )
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { currentPerm.get() },
            scope = scope,
        )

        dispatcher.dispatch(listOf(YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-au", 0.0)))
        withTimeout(3_000L) { started.await() }
        // Switch Google SESSION_INDEX while start is in flight.
        currentPerm.set(perm(authUser = "2"))
        dispatcher.dispatch(listOf(YtmHistoryRules.Action.Watchtime("dQw4w9WgXcQ", "cpn-au", 0.0, 20.0, 20.0, isFinal = true)))
        assertEquals("authUser mismatch must terminate session immediately", 0, dispatcher.activeSessionCount())
        gate.complete(
            InnerTube.PlaybackTracking(
                "https://s.youtube.com/api/stats/playback",
                "https://s.youtube.com/api/stats/watchtime",
            ),
        )
        delay(50L)
        assertTrue("No pings may be sent after authUser switch", transport.sentPings.isEmpty())
    }

    @Test
    fun sessionManagerAuthUserFeedsReadPermissionsAndResetsOnSignOut() {
        try {
            YtmSessionManager.resetHooksForTests()
            YtmHistorySync.onlineProviderForTests = { true }
            for (idx in listOf("0", "1", "2")) {
                YtmSessionManager.updateAuthUser(idx, persist = false)
                assertEquals(idx, YtmSessionManager.authUser.value)
                assertEquals(idx, YtmHistorySync.readPermissions().authUser)
            }
            YtmSessionManager.updateAuthUser("invalid", persist = false)
            assertEquals("0", YtmSessionManager.authUser.value)
            assertEquals("0", YtmHistorySync.readPermissions().authUser)

            YtmSessionManager.updateAuthUser("2", persist = false)
            assertEquals("2", YtmHistorySync.readPermissions().authUser)
            YtmSessionManager.resetSessionFields()
            assertEquals("0", YtmSessionManager.authUser.value)
            assertEquals("0", YtmHistorySync.readPermissions().authUser)
        } finally {
            YtmHistorySync.onlineProviderForTests = null
            YtmSessionManager.resetHooksForTests()
        }
    }

    @Test
    fun sanitizeDispatchTelemetryReasonRedactsUrlsAndHosts() {
        assertEquals("", sanitizeDispatchTelemetryReason(""))
        assertEquals("http_403", sanitizeDispatchTelemetryReason("http_403"))
        assertEquals("sockettimeoutexception", sanitizeDispatchTelemetryReason("SocketTimeoutException"))
        assertEquals("redacted", sanitizeDispatchTelemetryReason("https://s.youtube.com/api/stats/watchtime?cpn=abc"))
        assertEquals("redacted", sanitizeDispatchTelemetryReason("error on youtube.com"))
        assertEquals("redacted", sanitizeDispatchTelemetryReason("google auth fail"))
    }

    @Test
    fun switchToSpotifyDrainsPendingYouTubeHistory() = withScope { scope ->
        val trackingStarted = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<InnerTube.PlaybackTracking?>()
        val transport = FakeTransport(
            trackingResult = { _, _, _ ->
                trackingStarted.complete(Unit)
                gate.await()
            },
        )
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm(authUser = "2") },
            scope = scope,
        )
        val rules = YtmHistoryRules { "cpn-outgoing" }
        for (t in 0L..15L) {
            dispatcher.dispatch(rules.onTick(
                ListeningCatalog.YTM, "aaaaaaaaaaa", true, false, t * 1_000L, 200_000L,
                true, false, false, true, 1_000L + t * 1_000L,
            ))
        }
        withTimeout(3_000L) { trackingStarted.await() }
        dispatcher.dispatch(rules.onTick(
            ListeningCatalog.SPOTIFY, "", true, false, 0L, 200_000L,
            true, false, false, true, 17_000L,
        ))
        gate.complete(InnerTube.PlaybackTracking(
            playbackUrl = "https://s.youtube.com/api/stats/playback",
            watchtimeUrl = "https://s.youtube.com/api/stats/watchtime",
        ))
        awaitCondition { dispatcher.activeSessionCount() == 0 }
        assertEquals(listOf("playback", "watchtime"), transport.sentPings.map { it.url.substringAfterLast('/') })
        assertEquals("1", transport.sentPings.last().params["final"])
    }

    @Test
    fun resolveFailureLogsStageResolveWithRealHttpCodeAndBucketedReason() = withScope { scope ->
        val details = mutableListOf<Triple<String, Int, String>>()
        val transport = object : YtmTrackingTransport {
            override suspend fun playbackTracking(videoId: String, cpn: String, authUser: String): InnerTube.PlaybackTracking? = null
            override suspend fun resolvePlaybackTracking(videoId: String, cpn: String, authUser: String): InnerTube.PlaybackTrackingResolution =
                InnerTube.PlaybackTrackingResolution(
                    status = InnerTube.PlayerTrackingStatus.PLAYABILITY_ERROR,
                    playability = "unplayable",
                    httpCode = 200,
                    playabilityReason = "bot_check",
                )
            override suspend fun sendTrackingPing(baseUrl: String, params: Map<String, String>, authUser: String): InnerTube.TrackingPingResult =
                InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.ACKED, 204)
        }
        val dispatcher = YtmHistoryDispatcher(
            transportProvider = { transport },
            permissionsProvider = { perm() },
            scope = scope,
            onTerminalDetail = { stage, _, _, httpCode, reason, _ ->
                details += Triple(stage, httpCode, reason)
            },
        )
        dispatcher.dispatch(listOf(YtmHistoryRules.Action.StartPlayback("dQw4w9WgXcQ", "cpn-res", 0.0)))
        dispatcher.awaitIdle(3_000L)
        assertEquals(1, details.size)
        assertEquals("resolve", details[0].first)
        assertEquals(200, details[0].second)
        assertEquals("playability_unplayable_bot_check", details[0].third)
    }
}
