package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AiDjFastStartTest {

    private class SlowRemoteLlmClient(
        private val delayMs: Long = 8_500L,
        private val onDirectorCall: (suspend (callIndex: Int, userPrompt: String) -> Result<String>)? = null,
    ) : LlmClient() {
        val directorCalls = AtomicInteger(0)
        val verifierCalls = AtomicInteger(0)

        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            if ("verifiedIds" in systemPrompt) {
                verifierCalls.incrementAndGet()
                val ids = Regex(""""id"\s*:\s*"([^"]+)"""").findAll(userPrompt)
                    .map { it.groupValues[1] }
                    .toList()
                val idsJson = ids.joinToString(",") { "\"$it\"" }
                return Result.success("""{"verifiedIds":[$idsJson]}""")
            }
            val idx = directorCalls.incrementAndGet()
            onDirectorCall?.let { return it(idx, userPrompt) }
            if (delayMs > 0L) delay(delayMs)
            return Result.success(
                """
                {
                  "intentMode": "OPEN_FLOW",
                  "tasteBlend": 0.75,
                  "popularityTier": "MAINSTREAM_HITS",
                  "energyArc": { "bpmMin": 90, "bpmMax": 155, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                  "retrievalQueries": ["ai wave $idx"],
                  "anchorPicks": [{ "artist": "Remote Artist $idx", "title": "Remote Song $idx" }],
                  "djLine": "AI волна #$idx готова."
                }
                """.trimIndent(),
            )
        }
    }

    private class HybridFastStartGateway(
        private val offline: List<CandidateTrack> = emptyList(),
        private val cachedPlayable: List<CandidateTrack> = emptyList(),
        private val remoteDelayMs: Long = 8_500L,
        private val libraryDelayMs: Long = 8_500L,
        private val playlistsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val tracksByPlaylist: Map<String, List<CandidateTrack>> = emptyMap(),
        private val albumsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val tracksByAlbum: Map<String, List<CandidateTrack>> = emptyMap(),
        private val tracksByQuery: Map<String, List<CandidateTrack>> = emptyMap(),
    ) : CatalogGateway {
        val remoteCalls = AtomicInteger(0)
        val libraryCalls = AtomicInteger(0)

        override suspend fun offlineTracks(limit: Int): List<CandidateTrack> = offline.take(limit)

        override suspend fun cachedPlayableTracks(limit: Int): List<CandidateTrack> = cachedPlayable.take(limit)

        override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> {
            remoteCalls.incrementAndGet()
            if (remoteDelayMs > 0L) delay(remoteDelayMs)
            val q = query.lowercase()
            return playlistsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> {
            remoteCalls.incrementAndGet()
            if (remoteDelayMs > 0L) delay(remoteDelayMs)
            return tracksByPlaylist[playlistUri]?.take(limit) ?: emptyList()
        }

        override suspend fun searchAlbums(query: String, limit: Int): List<DualCardItem> {
            remoteCalls.incrementAndGet()
            if (remoteDelayMs > 0L) delay(remoteDelayMs)
            val q = query.lowercase()
            return albumsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun albumTracks(albumUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> {
            remoteCalls.incrementAndGet()
            if (remoteDelayMs > 0L) delay(remoteDelayMs)
            return tracksByAlbum[albumUri]?.take(limit) ?: emptyList()
        }

        override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> {
            remoteCalls.incrementAndGet()
            if (remoteDelayMs > 0L) delay(remoteDelayMs)
            val q = query.lowercase()
            return tracksByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot {
            libraryCalls.incrementAndGet()
            if (libraryDelayMs > 0L) delay(libraryDelayMs)
            return LibraryTasteSnapshot()
        }
    }

    private class RecordingBridge : AiDjPlaybackBridge {
        val playedTracks = mutableListOf<Pair<Int, String>>()
        val syncedSizes = mutableListOf<Int>()
        val playPauseStates = mutableListOf<Boolean>()
        var openPlayerCount = 0

        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            playedTracks += index to entries[index].track.id
        }

        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {
            syncedSizes += entries.size
        }

        override fun openPlayerUi() {
            openPlayerCount++
        }

        override fun showMessage(message: String) = Unit

        override fun setPlaying(playing: Boolean) {
            playPauseStates += playing
        }
    }

    private val configuredAi = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-fast-start-test",
        modelId = "deepseek-chat",
    )

    private fun cand(
        id: String,
        artist: String,
        title: String,
        album: String = "",
        service: ServiceSource = ServiceSource.SPOTIFY,
        isOffline: Boolean = false,
        releaseId: String = "",
        confirmedOfficial: Boolean = false,
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        album = album,
        service = service,
        playUrl = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        sourceKind = CandidateSource.TASTE_ISLAND_SEED,
        popularityScore = 0.85,
        playable = true,
        isOfflineAvailable = isOffline,
        releaseId = releaseId,
        isConfirmedOfficialRelease = confirmedOfficial,
    )

    @Test
    fun `open flow with offline and cached tracks starts playback under 1s while remote LLM and catalog stall 8s+`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val localTracks = (1..4).map { i ->
                cand("off_$i", "Offline Artist $i", "Offline Song $i", service = ServiceSource.YTM, isOffline = true)
            }
            val cachedTracks = (1..4).map { i ->
                cand("cached_$i", "Cached Artist $i", "Cached Song $i", service = ServiceSource.SPOTIFY)
            }
            val aiWave2Tracks = (1..8).map { i ->
                cand("ai2_$i", "Remote Artist $i", "Remote Hit $i", service = if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM)
            }

            val wave2Started = CompletableDeferred<Unit>()
            val wave2Gate = CompletableDeferred<Unit>()
            val llm = SlowRemoteLlmClient(delayMs = 8_500L) { _, _ ->
                wave2Started.complete(Unit)
                wave2Gate.await()
                Result.success(
                    """
                    {
                      "intentMode": "OPEN_FLOW",
                      "tasteBlend": 0.75,
                      "popularityTier": "MAINSTREAM_HITS",
                      "energyArc": { "bpmMin": 90, "bpmMax": 155, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["ai wave 2"],
                      "anchorPicks": [{ "artist": "Remote Artist 1", "title": "Remote Hit 1" }],
                      "djLine": "AI волна #2 готова."
                    }
                    """.trimIndent(),
                )
            }
            val gateway = HybridFastStartGateway(
                offline = localTracks,
                cachedPlayable = cachedTracks,
                remoteDelayMs = 0L,
                libraryDelayMs = 8_500L,
                playlistsByQuery = mapOf(
                    "ai wave 2" to listOf(DualCardItem("p2", "spotify:playlist:p2", "AI Wave 2", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                ),
                tracksByPlaylist = mapOf("spotify:playlist:p2" to aiWave2Tracks),
            )
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { configuredAi },
                catalogGateway = gateway,
                tasteMemory = TasteMemory(clock = { nowMs }),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
                librarySyncTimeoutMs = 200L,
            )
            val bridge = RecordingBridge()
            val controller = AiDjSessionController(
                engine = engine,
                configProvider = { configuredAi },
                playbackBridge = bridge,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 8,
                clock = { nowMs },
            )

            val t0 = System.nanoTime()
            val wave = controller.startOpenFlowSession().getOrThrow()
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("Expected fast open-flow start <1000ms, got ${elapsedMs}ms", elapsedMs < 1_000L)
            assertTrue("Wave 1 should use fast local start", wave.usedFastLocalStart)
            assertEquals(8, wave.tracks.size)
            assertEquals(1, bridge.playedTracks.size)
            assertEquals(1, bridge.openPlayerCount)
            assertTrue(controller.state.value.active)
            assertEquals(1, controller.state.value.waveNumber)
            assertTrue(
                "Wave 1 tracks must come from offline/cached pool",
                wave.tracks.all { it.id.startsWith("off_") || it.id.startsWith("cached_") },
            )

            // Wave 2 AI-directed prefetch must already be scheduled immediately in background
            withTimeout(2_000L) { wave2Started.await() }
            assertEquals(1, llm.directorCalls.get())

            // Unblock Wave 2 and verify seamless append without disturbing currently playing track
            wave2Gate.complete(Unit)
            withTimeout(2_000L) {
                while (controller.state.value.entries.none { it.waveNumber == 2 }) {
                    delay(10L)
                }
            }
            val afterWave2 = controller.state.value
            assertEquals(0, afterWave2.currentIndex)
            assertEquals(1, bridge.playedTracks.size)
            assertEquals(2, afterWave2.waveNumber)
            assertTrue(afterWave2.entries.any { it.waveNumber == 2 && it.track.id.startsWith("ai2_") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `strict non-empty prompt honors prompt accurately without jumping to unprompted local hits`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val unpromptedLocal = (1..8).map { i ->
                cand("loc_$i", "Local Pop $i", "Unrelated Local Hit $i", album = "Pop Mix", service = ServiceSource.SPOTIFY, isOffline = true)
            }
            val ostTracks = (1..8).map { i ->
                cand(
                    id = "ost_$i",
                    artist = "Taku Iwasaki",
                    title = "Gachiakuta Theme $i",
                    album = "Gachiakuta Original Soundtrack",
                    service = ServiceSource.SPOTIFY,
                    releaseId = "spotify:album:gach_ost",
                    confirmedOfficial = true,
                )
            }
            val llm = SlowRemoteLlmClient(delayMs = 0L) { _, _ ->
                Result.success(
                    """
                    {
                      "intentMode": "FRANCHISE_OST",
                      "tasteBlend": 0.0,
                      "popularityTier": "BALANCED",
                      "energyArc": { "bpmMin": 75, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["Gachiakuta Original Soundtrack"],
                      "anchorPicks": [{ "artist": "Taku Iwasaki", "title": "Gachiakuta Theme 1" }],
                      "djLine": "Только официальный саундтрек Гачиакута."
                    }
                    """.trimIndent(),
                )
            }
            val gateway = HybridFastStartGateway(
                offline = unpromptedLocal,
                cachedPlayable = unpromptedLocal,
                remoteDelayMs = 0L,
                libraryDelayMs = 8_500L,
                albumsByQuery = mapOf(
                    "gachiakuta" to listOf(
                        DualCardItem(
                            id = "gach_ost",
                            uri = "spotify:album:gach_ost",
                            title = "Gachiakuta Original Soundtrack",
                            subtitle = "Taku Iwasaki",
                            coverUri = "",
                            service = ServiceSource.SPOTIFY,
                            kind = MediaKind.ALBUM,
                        ),
                    ),
                ),
                tracksByAlbum = mapOf("spotify:album:gach_ost" to ostTracks),
            )
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { configuredAi },
                catalogGateway = gateway,
                tasteMemory = TasteMemory(clock = { nowMs }),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
                librarySyncTimeoutMs = 150L,
            )
            val bridge = RecordingBridge()
            val controller = AiDjSessionController(
                engine = engine,
                configProvider = { configuredAi },
                playbackBridge = bridge,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 8,
                clock = { nowMs },
            )

            val t0 = System.nanoTime()
            val wave = controller.startPromptSession("Только ОСТ аниме Гачиакута").getOrThrow()
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("Bounded library sync must prevent 8.5s hang on strict prompt, took ${elapsedMs}ms", elapsedMs < 2_000L)
            assertFalse("Strict prompt must never take Open Flow fast local shortcut", wave.usedFastLocalStart)
            assertEquals(1, llm.directorCalls.get())
            assertTrue(controller.state.value.isStrictQuery)
            assertTrue("Every track must come from requested OST", wave.tracks.all { it.id.startsWith("ost_") })
            assertTrue("Unprompted local tracks must never leak into strict prompt", wave.tracks.none { it.id.startsWith("loc_") })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `epoch cancellation and manual pause during fast-start Wave 2 prefetch stay safe`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val localTracks = (1..8).map { i ->
                cand("fast_$i", "Local Artist $i", "Fast Track $i", service = ServiceSource.SPOTIFY, isOffline = true)
            }
            val wave2Tracks = (1..8).map { i ->
                cand("late_$i", "Late Artist $i", "Late Track $i", service = ServiceSource.YTM)
            }

            // Subcase A: Manual pause during in-flight Wave 2 prefetch preserves PAUSED state and never auto-plays
            val wave2StartedA = CompletableDeferred<Unit>()
            val wave2GateA = CompletableDeferred<Unit>()
            val llmA = SlowRemoteLlmClient(delayMs = 0L) { _, _ ->
                wave2StartedA.complete(Unit)
                wave2GateA.await()
                Result.success(
                    """
                    {
                      "intentMode": "OPEN_FLOW",
                      "tasteBlend": 0.75,
                      "popularityTier": "MAINSTREAM_HITS",
                      "energyArc": { "bpmMin": 90, "bpmMax": 155, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["late wave"],
                      "anchorPicks": [{ "artist": "Late Artist 1", "title": "Late Track 1" }],
                      "djLine": "AI волна #2."
                    }
                    """.trimIndent(),
                )
            }
            val gatewayA = HybridFastStartGateway(
                offline = localTracks,
                remoteDelayMs = 0L,
                libraryDelayMs = 0L,
                playlistsByQuery = mapOf(
                    "late wave" to listOf(DualCardItem("pl_late", "ytmusic:playlist:pl_late", "Late Wave", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
                ),
                tracksByPlaylist = mapOf("ytmusic:playlist:pl_late" to wave2Tracks),
            )
            val bridgeA = RecordingBridge()
            val controllerA = AiDjSessionController(
                engine = AiDjEngine(
                    llmClient = llmA,
                    configProvider = { configuredAi },
                    catalogGateway = gatewayA,
                    tasteMemory = TasteMemory(clock = { nowMs }),
                    analysisLookup = { null },
                    clock = { nowMs },
                    prefetchScope = scope,
                ),
                configProvider = { configuredAi },
                playbackBridge = bridgeA,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 8,
                clock = { nowMs },
            )

            controllerA.startOpenFlowSession().getOrThrow()
            withTimeout(2_000L) { wave2StartedA.await() }
            controllerA.togglePlayPause()
            assertFalse(controllerA.state.value.isPlaying)
            assertEquals(DjSessionPhase.PAUSED, controllerA.state.value.phase)
            val playsBeforeWave2 = bridgeA.playedTracks.size

            wave2GateA.complete(Unit)
            withTimeout(2_000L) {
                while (controllerA.state.value.entries.none { it.waveNumber == 2 }) {
                    delay(10L)
                }
            }
            assertFalse("Pause during fast-start Wave 2 prefetch must survive completion", controllerA.state.value.isPlaying)
            assertEquals(DjSessionPhase.PAUSED, controllerA.state.value.phase)
            assertEquals("Wave 2 background prefetch must never auto-play while paused", playsBeforeWave2, bridgeA.playedTracks.size)

            // Subcase B: Epoch reset during in-flight Wave 2 prefetch discards stale wave completely
            val wave2StartedB = CompletableDeferred<Unit>()
            val wave2GateB = CompletableDeferred<Unit>()
            val llmB = SlowRemoteLlmClient(delayMs = 0L) { _, _ ->
                wave2StartedB.complete(Unit)
                wave2GateB.await()
                Result.success(
                    """
                    {
                      "intentMode": "OPEN_FLOW",
                      "tasteBlend": 0.75,
                      "popularityTier": "MAINSTREAM_HITS",
                      "energyArc": { "bpmMin": 90, "bpmMax": 155, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["late wave"],
                      "anchorPicks": [{ "artist": "Late Artist 1", "title": "Late Track 1" }],
                      "djLine": "Stale Wave 2."
                    }
                    """.trimIndent(),
                )
            }
            val bridgeB = RecordingBridge()
            val controllerB = AiDjSessionController(
                engine = AiDjEngine(
                    llmClient = llmB,
                    configProvider = { configuredAi },
                    catalogGateway = gatewayA,
                    tasteMemory = TasteMemory(clock = { nowMs }),
                    analysisLookup = { null },
                    clock = { nowMs },
                    prefetchScope = scope,
                ),
                configProvider = { configuredAi },
                playbackBridge = bridgeB,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 8,
                clock = { nowMs },
            )

            controllerB.startOpenFlowSession().getOrThrow()
            withTimeout(2_000L) { wave2StartedB.await() }

            controllerB.resetSession()
            assertFalse(controllerB.state.value.active)
            assertTrue(controllerB.state.value.entries.isEmpty())
            val playsAfterReset = bridgeB.playedTracks.size

            wave2GateB.complete(Unit)
            delay(80L)

            assertFalse("Stale Wave 2 after epoch reset must never reactivate session", controllerB.state.value.active)
            assertTrue("Stale Wave 2 after epoch reset must never mutate queue", controllerB.state.value.entries.isEmpty())
            assertEquals("Stale Wave 2 must never invoke playTrackAt", playsAfterReset, bridgeB.playedTracks.size)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `large offline catalog never truncates online spotify and ytm cached candidates across modes`() = runBlocking {
        val offlinePool = (1..48).map { i ->
            cand("off_$i", "Offline Artist $i", "Offline Track $i", service = ServiceSource.SPOTIFY, isOffline = true)
        }
        val interleavedCached = (1..24).flatMap { i ->
            listOf(
                cand("sp_cached_$i", "Spotify Artist $i", "Spotify Cached $i", service = ServiceSource.SPOTIFY, isOffline = false),
                cand("ytm_cached_$i", "YTM Artist $i", "YTM Cached $i", service = ServiceSource.YTM, isOffline = false),
            )
        }
        val gateway = HybridFastStartGateway(
            offline = offlinePool,
            cachedPlayable = interleavedCached,
        )
        val retriever = CandidateRetriever(gateway = gateway, analysisLookup = { null })
        val limit = 24

        // BALANCE: even 50/50 mix of offline and online cached (both Spotify & YTM)
        val balanced = retriever.collectInstantLocalCandidates(offlineOnly = false, limit = limit, mode = DjCharacterMode.BALANCE)
        assertEquals(limit, balanced.size)
        val balOffline = balanced.count { it.id.startsWith("off_") }
        val balSpotify = balanced.count { it.id.startsWith("sp_cached_") }
        val balYtm = balanced.count { it.id.startsWith("ytm_cached_") }
        assertEquals(12, balOffline)
        assertTrue("Expected Spotify cached candidates in BALANCE", balSpotify > 0)
        assertTrue("Expected YTM cached candidates in BALANCE", balYtm > 0)

        // DISCOVERY: favors online cached over offline
        val discovery = retriever.collectInstantLocalCandidates(offlineOnly = false, limit = limit, mode = DjCharacterMode.DISCOVERY)
        assertEquals(limit, discovery.size)
        val discOffline = discovery.count { it.id.startsWith("off_") }
        val discCached = discovery.count { !it.id.startsWith("off_") }
        assertTrue("DISCOVERY should favor online cached ($discCached) over offline ($discOffline)", discCached > discOffline)
        assertTrue(discovery.any { it.id.startsWith("sp_cached_") })
        assertTrue(discovery.any { it.id.startsWith("ytm_cached_") })

        // FAMILIAR: favors offline over online cached while still keeping online candidates
        val familiar = retriever.collectInstantLocalCandidates(offlineOnly = false, limit = limit, mode = DjCharacterMode.FAMILIAR)
        assertEquals(limit, familiar.size)
        val famOffline = familiar.count { it.id.startsWith("off_") }
        val famCached = familiar.count { !it.id.startsWith("off_") }
        assertTrue("FAMILIAR should favor offline ($famOffline) over online cached ($famCached)", famOffline > famCached)
        assertTrue("FAMILIAR must still preserve online cached candidates", famCached > 0)

        // OFFLINE-ONLY: strictly offline tracks
        val offlineOnly = retriever.collectInstantLocalCandidates(offlineOnly = true, limit = limit, mode = DjCharacterMode.DISCOVERY)
        assertEquals(limit, offlineOnly.size)
        assertTrue("offlineOnly must return only offline tracks", offlineOnly.all { it.id.startsWith("off_") })
    }

    @Test
    fun `fast start open flow mixes online cached tracks into wave 1 even when offline catalog exceeds pool limit`() = runBlocking {
        val nowMs = 1_700_000_000_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val largeOffline = (1..40).map { i ->
                cand("off_$i", "Offline Artist $i", "Offline Song $i", service = ServiceSource.SPOTIFY, isOffline = true)
            }
            val onlineCached = (1..20).flatMap { i ->
                listOf(
                    cand("sp_$i", "Spotify Artist $i", "Spotify Hit $i", service = ServiceSource.SPOTIFY, isOffline = false),
                    cand("ytm_$i", "YTM Artist $i", "YTM Hit $i", service = ServiceSource.YTM, isOffline = false),
                )
            }
            val llm = SlowRemoteLlmClient(delayMs = 8_500L)
            val gateway = HybridFastStartGateway(
                offline = largeOffline,
                cachedPlayable = onlineCached,
                remoteDelayMs = 8_500L,
                libraryDelayMs = 8_500L,
            )
            val engine = AiDjEngine(
                llmClient = llm,
                configProvider = { configuredAi },
                catalogGateway = gateway,
                tasteMemory = TasteMemory(clock = { nowMs }),
                analysisLookup = { null },
                clock = { nowMs },
                prefetchScope = scope,
                librarySyncTimeoutMs = 200L,
            )
            val bridge = RecordingBridge()
            val controller = AiDjSessionController(
                engine = engine,
                configProvider = { configuredAi },
                playbackBridge = bridge,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
                mainDispatcher = Dispatchers.Default,
                waveSize = 8,
                clock = { nowMs },
            )

            val t0 = System.nanoTime()
            val wave = controller.startOpenFlowSession().getOrThrow()
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

            assertTrue("Expected fast open-flow start <1000ms, got ${elapsedMs}ms", elapsedMs < 1_000L)
            assertTrue(wave.usedFastLocalStart)
            assertEquals(8, wave.tracks.size)
            assertTrue(
                "Online cached tracks must survive into Wave 1 even when offline.size >= pool limit",
                wave.tracks.any { it.id.startsWith("sp_") || it.id.startsWith("ytm_") },
            )
        } finally {
            scope.cancel()
        }
    }
}
