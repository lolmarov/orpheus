package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AiDjStartupRegressionTest {

    private class GatedLlmClient(
        private val trackIds: List<String>,
        private val onDirectorCall: suspend (callIndex: Int) -> Result<String>,
    ) : LlmClient() {
        val directorCalls = AtomicInteger(0)

        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            if ("verifiedIds" in systemPrompt) {
                val idsJson = trackIds.joinToString(",") { "\"$it\"" }
                return Result.success("""{"verifiedIds":[$idsJson]}""")
            }
            val idx = directorCalls.incrementAndGet()
            return onDirectorCall(idx)
        }
    }

    private class SimpleCatalogGateway(
        private val tracks: List<CandidateTrack>,
    ) : CatalogGateway {
        override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> =
            listOf(DualCardItem("p1", "spotify:playlist:p1", "Wave", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST))

        override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            tracks.take(limit)

        override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> = tracks.take(limit)
        override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>): List<CandidateTrack> = emptyList()
        override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun ytmUpNextTracks(videoId: String, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = LibraryTasteSnapshot()
    }

    private class RecordingBridge : AiDjPlaybackBridge {
        val playedTracks = mutableListOf<Pair<Int, String>>()
        val syncedSizes = mutableListOf<Int>()
        var openPlayerCount = 0
        var stopPlaybackCount = 0
        val messages = mutableListOf<String>()

        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            playedTracks += index to entries[index].track.id
        }

        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {
            syncedSizes += entries.size
        }

        override fun openPlayerUi() {
            openPlayerCount++
        }

        override fun showMessage(message: String) {
            messages += message
        }

        override fun stopPlayback() {
            stopPlaybackCount++
        }
    }

    private val configuredAi = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-live-test",
        modelId = "deepseek-chat",
    )

    private fun validDirectiveJson(queryKey: String = "flow wave"): String =
        """
        {
          "intentMode": "EXPLICIT_THEME",
          "tasteBlend": 0.3,
          "popularityTier": "MAINSTREAM_HITS",
          "energyArc": { "bpmMin": 90, "bpmMax": 160, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
          "retrievalQueries": ["$queryKey"],
          "anchorPicks": [{ "artist": "Artist 1", "title": "Track 1" }],
          "djLine": "Готово"
        }
        """.trimIndent()

    private fun sampleTracks(prefix: String = "t"): List<CandidateTrack> = (1..8).map { i ->
        val service = if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM
        CandidateTrack(
            id = "${prefix}_$i",
            uri = if (service == ServiceSource.SPOTIFY) "spotify:track:${prefix}_$i" else "ytmusic:track:${prefix}_$i",
            title = "Track $i",
            artist = "Artist $i",
            service = service,
            playUrl = if (service == ServiceSource.SPOTIFY) "spotify:track:${prefix}_$i" else "ytmusic:track:${prefix}_$i",
            sourceKind = CandidateSource.PLAYLIST_MINED,
            popularityScore = 0.85,
        )
    }

    private suspend fun waitUntil(timeoutMs: Long = 2_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            delay(10L)
        }
        assertTrue("Condition did not become true within ${timeoutMs}ms", predicate())
    }

    private fun buildController(
        llm: GatedLlmClient,
        scope: CoroutineScope,
        nowProvider: () -> Long = { 1_700_000_000_000L },
        startStageTickMs: Long = 1_000L,
    ): Pair<AiDjSessionController, RecordingBridge> {
        val memory = TasteMemory(clock = nowProvider)
        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = SimpleCatalogGateway(sampleTracks()),
            tasteMemory = memory,
            analysisLookup = { null },
            clock = nowProvider,
            prefetchScope = scope,
        )
        val bridge = RecordingBridge()
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { configuredAi },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
            clock = nowProvider,
            startStageTickMs = startStageTickMs,
        )
        return controller to bridge
    }

    @Test
    fun `double tap launchSubmitPrompt during hung startWave issues only one start request`() = runBlocking {
        val tracks = sampleTracks()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            controller.launchSubmitPrompt("anime wave")
            started.await()
            assertTrue(controller.state.value.starting)
            assertFalse(controller.state.value.startupStage.isNullOrBlank())

            controller.launchSubmitPrompt("anime wave")
            delay(40L)

            assertEquals("Double-tap must not start a second wave", 1, llm.directorCalls.get())

            gate.complete(Unit)
            waitUntil { controller.state.value.active }

            assertEquals(1, llm.directorCalls.get())
            assertFalse(controller.state.value.starting)
            assertEquals(1, bridge.playedTracks.size)
            assertEquals(8, controller.state.value.entries.size)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `double tap togglePlayPause while starting does not launch second wave`() = runBlocking {
        val tracks = sampleTracks()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            controller.togglePlayPause()
            started.await()
            controller.togglePlayPause()
            delay(40L)

            assertEquals("Double-tap Play during startup must not start a second wave", 1, llm.directorCalls.get())

            gate.complete(Unit)
            waitUntil { controller.state.value.active }

            assertEquals(1, bridge.playedTracks.size)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `cancelling hung startPromptSession exits loading state without leaving DJ stuck`() = runBlocking {
        val tracks = sampleTracks()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            val job = launch { controller.startPromptSession("anime wave") }
            started.await()
            waitUntil { controller.state.value.loading && controller.state.value.starting }

            job.cancelAndJoin()

            assertFalse("Cancelled startup must not leave loading stuck true", controller.state.value.loading)
            assertFalse("Cancelled startup must not leave starting stuck true", controller.state.value.starting)
            assertTrue("Cancelled startup should allow retry", controller.state.value.canRetryStart)
            assertEquals(DjSessionPhase.IDLE, controller.state.value.phase)
            assertTrue("Cancelled startup must never play tracks", bridge.playedTracks.isEmpty())
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `cancelStart cancels hung launchSubmitPrompt cleanly without playback or stopPlayback`() = runBlocking {
        val tracks = sampleTracks()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            controller.launchSubmitPrompt("anime wave")
            started.await()
            waitUntil { controller.state.value.starting }

            controller.cancelStart()

            val cancelledState = controller.state.value
            assertFalse(cancelledState.starting)
            assertFalse(cancelledState.loading)
            assertFalse(cancelledState.active)
            assertTrue(cancelledState.startCancelled)
            assertTrue(cancelledState.canRetryStart)
            assertEquals(DjSessionPhase.IDLE, cancelledState.phase)
            assertEquals("Запуск отменён", cancelledState.statusNotice)
            assertEquals(0, bridge.stopPlaybackCount)
            assertTrue(bridge.playedTracks.isEmpty())

            gate.complete(Unit)
            delay(50L)

            assertFalse(controller.state.value.active)
            assertTrue(controller.state.value.entries.isEmpty())
            assertTrue(bridge.playedTracks.isEmpty())
            assertEquals(0, bridge.openPlayerCount)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `late response with old epoch after cancelStart never calls playTrackAt or mutates queue`() = runBlocking {
        val tracks = sampleTracks()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            val lateStart = async { controller.startPromptSession("anime wave") }
            started.await()
            waitUntil { controller.state.value.starting }

            controller.cancelStart()
            assertFalse(controller.state.value.starting)
            assertTrue(controller.state.value.startCancelled)

            gate.complete(Unit)
            val lateResult = lateStart.await()

            assertTrue("Late response with stale epoch must fail as superseded", lateResult.isFailure)
            assertTrue("Stale response must never trigger playTrackAt", bridge.playedTracks.isEmpty())
            assertTrue("Stale response must never sync queue", bridge.syncedSizes.isEmpty())
            assertEquals("Stale response must never open player", 0, bridge.openPlayerCount)
            assertFalse(controller.state.value.active)
            assertTrue(controller.state.value.entries.isEmpty())
            assertTrue(controller.state.value.startCancelled)
            assertTrue(controller.state.value.canRetryStart)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `retryStart after cancelStart launches fresh startWave for same prompt and plays`() = runBlocking {
        val tracks = sampleTracks()
        val startedFirst = CompletableDeferred<Unit>()
        val gateFirst = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) { callIndex ->
            if (callIndex == 1) {
                startedFirst.complete(Unit)
                gateFirst.await()
            }
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildController(llm, scope)

            controller.launchSubmitPrompt("anime wave")
            startedFirst.await()
            controller.cancelStart()
            assertTrue(controller.state.value.canRetryStart)

            controller.retryStart()
            waitUntil { controller.state.value.active }

            val st = controller.state.value
            assertEquals(2, llm.directorCalls.get())
            assertEquals("anime wave", st.prompt)
            assertFalse(st.starting)
            assertFalse(st.loading)
            assertFalse(st.startCancelled)
            assertFalse(st.canRetryStart)
            assertEquals(1, bridge.playedTracks.size)
            assertEquals(8, st.entries.size)
        } finally {
            gateFirst.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `slow startup over 8 seconds exposes elapsed stage and clears on cancel`() = runBlocking {
        val tracks = sampleTracks()
        val nowMs = AtomicLong(1_700_000_000_000L)
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val llm = GatedLlmClient(tracks.map { it.id }) {
            started.complete(Unit)
            gate.await()
            Result.success(validDirectiveJson())
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, _) = buildController(
                llm = llm,
                scope = scope,
                nowProvider = { nowMs.get() },
                startStageTickMs = 15L,
            )

            controller.launchSubmitPrompt("anime wave")
            started.await()
            nowMs.addAndGet(9_000L)
            waitUntil { controller.state.value.isSlowStart }

            val slowState = controller.state.value
            assertTrue(slowState.startElapsedMs >= AiDjSessionController.SLOW_START_THRESHOLD_MS)
            assertTrue(
                "Slow startup stage should include elapsed seconds, got: ${slowState.startupStage}",
                slowState.startupStage?.contains("9 с") == true,
            )

            controller.cancelStart()
            assertFalse(controller.state.value.isSlowStart)
            assertEquals(0L, controller.state.value.startElapsedMs)
            assertNull(controller.state.value.startupStage)
        } finally {
            gate.complete(Unit)
            scope.cancel()
        }
    }
}
