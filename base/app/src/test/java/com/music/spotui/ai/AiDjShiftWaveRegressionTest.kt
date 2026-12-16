package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AiDjShiftWaveRegressionTest {

    private class GatedShiftLlmClient(
        private val trackIds: List<String>,
        private val onDirectorCall: suspend (callIndex: Int) -> Result<String>,
    ) : LlmClient() {
        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            if ("verifiedIds" in systemPrompt) {
                val idsJson = trackIds.joinToString(",") { "\"$it\"" }
                return Result.success("""{"verifiedIds":[$idsJson]}""")
            }
            return onDirectorCall(directorCallIndex++)
        }

        private var directorCallIndex = 0
    }

    private class PlaylistGateway(
        private val playlistsByQuery: Map<String, List<DualCardItem>>,
        private val tracksByPlaylist: Map<String, List<CandidateTrack>>,
    ) : CatalogGateway {
        override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> {
            val q = query.lowercase()
            return playlistsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            tracksByPlaylist[playlistUri]?.take(limit) ?: emptyList()

        override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>): List<CandidateTrack> = emptyList()
        override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun ytmUpNextTracks(videoId: String, limit: Int): List<CandidateTrack> = emptyList()
        override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = LibraryTasteSnapshot()
    }

    private class RecordingBridge : AiDjPlaybackBridge {
        val playedTracks = mutableListOf<Pair<Int, String>>()
        val messages = mutableListOf<String>()

        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            playedTracks += index to entries[index].track.id
        }

        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) = Unit

        override fun openPlayerUi() = Unit

        override fun showMessage(message: String) {
            messages += message
        }
    }

    private val configuredAi = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-live-test",
        modelId = "deepseek-chat",
    )

    private fun directiveJson(queryKey: String, djLine: String, waveTag: String): String =
        """
        {
          "intentMode": "OPEN_FLOW",
          "tasteBlend": 0.5,
          "popularityTier": "MAINSTREAM_HITS",
          "energyArc": { "bpmMin": 90, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
          "retrievalQueries": ["$queryKey"],
          "anchorPicks": [{ "artist": "Artist $waveTag 1", "title": "Track $waveTag 1" }],
          "djLine": "$djLine"
        }
        """.trimIndent()

    private fun tracks(prefix: String): List<CandidateTrack> = (1..8).map { i ->
        val service = if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM
        CandidateTrack(
            id = "${prefix}_$i",
            uri = if (service == ServiceSource.SPOTIFY) "spotify:track:${prefix}_$i" else "ytmusic:track:${prefix}_$i",
            title = "Track $prefix $i",
            artist = "Artist $prefix $i",
            service = service,
            playUrl = if (service == ServiceSource.SPOTIFY) "spotify:track:${prefix}_$i" else "ytmusic:track:${prefix}_$i",
            sourceKind = CandidateSource.PLAYLIST_MINED,
            popularityScore = 0.85,
        )
    }

    private fun buildFixture(
        scope: CoroutineScope,
        shiftStarted: CompletableDeferred<Unit>,
        shiftGate: CompletableDeferred<Unit>,
    ): Pair<AiDjSessionController, RecordingBridge> {
        val wave1 = tracks("w1")
        val wave2 = tracks("w2")
        val llm = GatedShiftLlmClient(listOf(wave1, wave2).flatten().map { it.id }) { callIndex ->
            if (callIndex == 0) {
                Result.success(directiveJson("flow wave 1", "Wave 1", "w1"))
            } else {
                shiftStarted.complete(Unit)
                shiftGate.await()
                Result.success(directiveJson("flow wave 2", "Wave 2", "w2"))
            }
        }
        val gateway = PlaylistGateway(
            playlistsByQuery = mapOf(
                "flow wave 1" to listOf(DualCardItem("p1", "spotify:playlist:p1", "Flow 1", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "flow wave 2" to listOf(DualCardItem("p2", "ytmusic:playlist:p2", "Flow 2", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf(
                "spotify:playlist:p1" to wave1,
                "ytmusic:playlist:p2" to wave2,
            ),
        )
        val memory = TasteMemory(clock = { 1_700_000_000_000L })
        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { 1_700_000_000_000L },
            prefetchScope = scope,
        )
        val bridge = RecordingBridge()
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { configuredAi },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
            clock = { 1_700_000_000_000L },
        )
        return controller to bridge
    }

    @Test
    fun `pause during suspended shiftWave is preserved and new wave does not auto-play`() = runBlocking {
        val shiftStarted = CompletableDeferred<Unit>()
        val shiftGate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildFixture(scope, shiftStarted, shiftGate)
            controller.startOpenFlowSession().getOrThrow()
            assertEquals(1, bridge.playedTracks.size)

            val shiftJob = scope.launch { controller.shiftWave() }
            shiftStarted.await()
            assertTrue(controller.state.value.shifting)

            controller.togglePlayPause()
            assertFalse(controller.state.value.isPlaying)
            assertEquals(DjSessionPhase.PAUSED, controller.state.value.phase)
            val playedBeforeCompletion = bridge.playedTracks.toList()

            shiftGate.complete(Unit)
            shiftJob.join()

            val after = controller.state.value
            assertFalse("Pause during shiftWave must survive late wave completion", after.isPlaying)
            assertEquals(DjSessionPhase.PAUSED, after.phase)
            assertFalse(after.shifting)
            assertEquals(
                "Late shiftWave completion must not start playback while paused",
                playedBeforeCompletion,
                bridge.playedTracks,
            )
            assertTrue("New wave should still be prepared for manual start", after.entries.any { it.track.id == "w2_1" })
        } finally {
            shiftGate.complete(Unit)
            scope.cancel()
        }
    }

    @Test
    fun `manual skip during suspended shiftWave is preserved and new wave is appended after selected track`() = runBlocking {
        val shiftStarted = CompletableDeferred<Unit>()
        val shiftGate = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val (controller, bridge) = buildFixture(scope, shiftStarted, shiftGate)
            controller.startOpenFlowSession().getOrThrow()
            val selectedUid = controller.state.value.entries[1].uid

            val shiftJob = scope.launch { controller.shiftWave() }
            shiftStarted.await()
            assertTrue(controller.state.value.shifting)

            controller.playNext()
            assertEquals(1, controller.state.value.currentIndex)
            assertEquals(selectedUid, controller.state.value.currentEntry?.uid)
            val playedAfterManualSkip = bridge.playedTracks.toList()

            shiftGate.complete(Unit)
            shiftJob.join()

            val after = controller.state.value
            assertEquals("Manual selection must not be overwritten by stale shift snapshot", 1, after.currentIndex)
            assertEquals(selectedUid, after.currentEntry?.uid)
            val newWaveIndex = after.entries.indexOfFirst { it.track.id == "w2_1" }
            assertTrue("New wave must be queued after the selected current track", newWaveIndex > after.currentIndex)
            assertEquals(2, after.entries[newWaveIndex].waveNumber)
            assertEquals(
                "Stale shift completion must not dispatch playback over manual skip",
                playedAfterManualSkip,
                bridge.playedTracks,
            )
            assertFalse(after.shifting)
        } finally {
            shiftGate.complete(Unit)
            scope.cancel()
        }
    }
}
