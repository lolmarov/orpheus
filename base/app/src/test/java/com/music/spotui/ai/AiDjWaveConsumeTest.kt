package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AiDjWaveConsumeTest {

    private class GatedLlmClient(
        private val onCall: suspend (callIndex: Int, userPrompt: String) -> Result<String>,
    ) : LlmClient() {
        val calls = AtomicInteger(0)

        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            val idx = calls.incrementAndGet()
            return onCall(idx, userPrompt)
        }
    }

    private class StubCatalogGateway(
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
        val playedIndices = mutableListOf<Int>()
        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            playedIndices += index
        }
        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) = Unit
        override fun openPlayerUi() = Unit
        override fun showMessage(message: String) = Unit
    }

    private fun cand(id: String, idx: Int): CandidateTrack = CandidateTrack(
        id = id,
        uri = if (idx % 2 == 0) "spotify:track:$id" else "ytmusic:track:$id",
        title = "Track $id",
        artist = "Artist $id",
        service = if (idx % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM,
        playUrl = if (idx % 2 == 0) "spotify:track:$id" else "ytmusic:track:$id",
        sourceKind = CandidateSource.PLAYLIST_MINED,
        popularityScore = 0.85,
    )

    private fun directiveJson(queryKey: String, djLine: String): String =
        """
        {
          "intentMode": "OPEN_FLOW",
          "tasteBlend": 0.75,
          "popularityTier": "MAINSTREAM_HITS",
          "energyArc": { "bpmMin": 90, "bpmMax": 155, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
          "retrievalQueries": ["$queryKey"],
          "anchorPicks": [{ "artist": "Anchor", "title": "Seed" }],
          "djLine": "$djLine"
        }
        """.trimIndent()

    private val testConfig = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-test",
        modelId = "deepseek-chat",
    )

    private fun seedMemory(nowMs: Long): TasteMemory = TasteMemory(clock = { nowMs }).apply {
        syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = listOf(
                    TasteSeedTrack("seed1", "spotify:track:seed1", "Seed 1", "Seed Artist"),
                    TasteSeedTrack("seed2", "spotify:track:seed2", "Seed 2", "Seed Artist 2"),
                ),
            ),
            atMs = nowMs,
        )
    }

    private fun buildGateway(): StubCatalogGateway {
        val w1 = (1..4).map { i -> cand("w1_$i", i) }
        val w2 = (1..4).map { i -> cand("w2_$i", i) }
        val w3 = (1..4).map { i -> cand("w3_$i", i) }
        return StubCatalogGateway(
            playlistsByQuery = mapOf(
                "wave 1" to listOf(DualCardItem("p1", "spotify:playlist:p1", "Wave 1", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "wave 2" to listOf(DualCardItem("p2", "ytmusic:playlist:p2", "Wave 2", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
                "wave 3" to listOf(DualCardItem("p3", "spotify:playlist:p3", "Wave 3", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf(
                "spotify:playlist:p1" to w1,
                "ytmusic:playlist:p2" to w2,
                "spotify:playlist:p3" to w3,
            ),
        )
    }

    @Test
    fun `consumePrefetchedWave returns prepared wave once and never re-consumes`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val llm = GatedLlmClient { idx, _ -> Result.success(directiveJson("wave $idx", "Line $idx")) }
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { testConfig },
                catalogGateway = buildGateway(),
                tasteMemory = seedMemory(nowMs),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
            )
            val session = AiDjSessionContext(
                prompt = "",
                waveNumber = 1,
                islandRotationIndex = 0,
                allSessionTrackKeys = emptySet(),
                rejectedTrackKeys = emptySet(),
            )

            val res = engine.prepareNextWave(session, remainingTracksInWave = 1, force = false, waveSize = 4, prefetchThreshold = 2)
            assertNotNull(res?.getOrNull())

            val firstConsume = engine.consumePrefetchedWave(expectedWaveNumber = 2)
            val secondConsume = engine.consumePrefetchedWave(expectedWaveNumber = 2)
            assertNotNull(firstConsume)
            assertNull(secondConsume)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `advancing past wave end while wave 2 prefetch is in flight appends wave 2 only once`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val wave2Started = CompletableDeferred<Unit>()
            val wave2Gate = CompletableDeferred<Unit>()
            val llm = GatedLlmClient { idx, _ ->
                if (idx == 2) {
                    wave2Started.complete(Unit)
                    wave2Gate.await()
                }
                Result.success(directiveJson("wave $idx", "Wave $idx"))
            }
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { testConfig },
                catalogGateway = buildGateway(),
                tasteMemory = seedMemory(nowMs),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
            )
            val controller = AiDjSessionController(
                engine = engine,
                configProvider = { testConfig },
                playbackBridge = RecordingBridge(),
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 4,
            )

            controller.startOpenFlowSession().getOrThrow()
            assertEquals(4, controller.state.value.entries.size)

            // Index 1 -> remaining = 2 (<= threshold) triggers wave 2 prefetch in background
            controller.playNext()
            withTimeout(5_000L) { wave2Started.await() }

            // Reach end of wave 1 and call playNext() while wave 2 prefetch is still running
            controller.playNext() // index 2
            controller.playNext() // index 3
            controller.playNext() // end of wave 1 -> ensureAndAdvanceAtEnd awaits active prefetch

            wave2Gate.complete(Unit)
            withTimeout(5_000L) {
                while (controller.state.value.currentIndex < 4) {
                    delay(10L)
                }
            }

            val st = controller.state.value
            assertEquals(4, st.currentIndex)
            assertEquals(2, st.entries[4].waveNumber)
            assertEquals(4, st.entries.count { it.waveNumber == 2 })
            assertEquals(8, st.entries.size)
            assertEquals(8, st.entries.map { it.track.id }.distinct().size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `setCharacterMode in FREE_FLOW cancels in-flight prefetch and resets prefetchTargetWave`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val wave2Started = CompletableDeferred<Unit>()
            val wave2Gate = CompletableDeferred<Unit>()
            val cancelledCount = AtomicInteger(0)
            val llm = GatedLlmClient { idx, _ ->
                if (idx == 2) {
                    wave2Started.complete(Unit)
                    try {
                        wave2Gate.await()
                    } catch (e: CancellationException) {
                        cancelledCount.incrementAndGet()
                        throw e
                    }
                }
                Result.success(directiveJson("wave $idx", "Wave $idx"))
            }
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { testConfig },
                catalogGateway = buildGateway(),
                tasteMemory = seedMemory(nowMs),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
            )
            val controller = AiDjSessionController(
                engine = engine,
                configProvider = { testConfig },
                playbackBridge = RecordingBridge(),
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 4,
            )

            controller.setCharacterMode(DjCharacterMode.FAMILIAR)
            controller.startOpenFlowSession().getOrThrow()

            // Trigger wave 2 prefetch in FAMILIAR mode and wait until LLM call #2 is suspended
            controller.playNext()
            withTimeout(5_000L) { wave2Started.await() }

            // Switch character mode while wave 2 prefetch is in flight; cancellation must unblock & discard it
            controller.setCharacterMode(DjCharacterMode.DISCOVERY)

            withTimeout(5_000L) {
                while (cancelledCount.get() == 0) {
                    delay(10L)
                }
            }
            delay(50L)

            // Stale FAMILIAR-mode wave 2 must never be appended
            assertEquals(DjCharacterMode.DISCOVERY, controller.state.value.characterMode)
            assertEquals(4, controller.state.value.entries.size)
            assertTrue(controller.state.value.entries.none { it.waveNumber == 2 })

            // Advancing to end of wave 1 still fetches wave 2 (proving prefetchTargetWave was reset)
            controller.playNext() // index 2
            controller.playNext() // index 3
            controller.playNext() // end of wave 1 -> fetch fresh wave 2
            withTimeout(5_000L) {
                while (controller.state.value.entries.size < 8) {
                    delay(10L)
                }
            }

            assertEquals(8, controller.state.value.entries.size)
            assertEquals(4, controller.state.value.entries.count { it.waveNumber == 2 })
        } finally {
            scope.cancel()
        }
    }
}
