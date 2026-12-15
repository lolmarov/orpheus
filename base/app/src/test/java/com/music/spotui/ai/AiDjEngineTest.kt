package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AiDjEngineTest {

    private class FakeLlmClient(
        private val responder: (callIndex: Int, systemPrompt: String, userPrompt: String) -> Result<String>,
    ) : LlmClient() {
        val calls = AtomicInteger(0)
        val systemPrompts = mutableListOf<String>()
        val userPrompts = mutableListOf<String>()

        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            val idx = calls.incrementAndGet()
            systemPrompts += systemPrompt
            userPrompts += userPrompt
            return responder(idx, systemPrompt, userPrompt)
        }
    }

    private class FakeCatalogGateway(
        private val playlistsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val tracksByPlaylist: Map<String, List<CandidateTrack>> = emptyMap(),
        private val albumsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val tracksByAlbum: Map<String, List<CandidateTrack>> = emptyMap(),
        private val tracksByQuery: Map<String, List<CandidateTrack>> = emptyMap(),
        private val relatedByArtist: Map<String, List<CandidateTrack>> = emptyMap(),
        private val recommendedByPlaylist: Map<String, List<CandidateTrack>> = emptyMap(),
        private val radioByTrack: Map<String, List<CandidateTrack>> = emptyMap(),
        private val charts: List<CandidateTrack> = emptyList(),
        private val supermix: List<CandidateTrack> = emptyList(),
        private val upNextByVideo: Map<String, List<CandidateTrack>> = emptyMap(),
        private val library: LibraryTasteSnapshot = LibraryTasteSnapshot(),
    ) : CatalogGateway {
        val chartCalls = AtomicInteger(0)
        val supermixCalls = AtomicInteger(0)
        val radioCalls = AtomicInteger(0)
        val upNextCalls = AtomicInteger(0)
        val albumSearchCalls = AtomicInteger(0)

        override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> {
            val q = query.lowercase()
            return playlistsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            tracksByPlaylist[playlistUri]?.take(limit) ?: emptyList()

        override suspend fun searchAlbums(query: String, limit: Int): List<DualCardItem> {
            albumSearchCalls.incrementAndGet()
            val q = query.lowercase()
            return albumsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun albumTracks(albumUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            tracksByAlbum[albumUri]?.take(limit) ?: emptyList()

        override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> {
            val q = query.lowercase()
            val exact = tracksByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value
            if (exact != null) return exact.take(limit)
            return (tracksByAlbum.values.flatten() + tracksByPlaylist.values.flatten())
                .filter { "${it.artist} ${it.title}".lowercase().let { full -> q.split(' ').all { w -> w in full } } }
                .take(limit)
        }

        override suspend fun chartTracks(limit: Int): List<CandidateTrack> {
            chartCalls.incrementAndGet()
            return charts.take(limit)
        }

        override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>): List<CandidateTrack> =
            recommendedByPlaylist[playlistUri]?.take(limit) ?: emptyList()

        override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> =
            relatedByArtist[artistQuery]?.take(limit) ?: emptyList()

        override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> {
            radioCalls.incrementAndGet()
            return radioByTrack[trackUri]?.take(limit) ?: emptyList()
        }

        override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> {
            supermixCalls.incrementAndGet()
            return supermix.take(limit)
        }

        override suspend fun ytmUpNextTracks(videoId: String, limit: Int): List<CandidateTrack> {
            upNextCalls.incrementAndGet()
            return upNextByVideo[videoId]?.take(limit) ?: emptyList()
        }

        override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = library
    }

    private fun track(
        id: String,
        artist: String,
        title: String,
        service: ServiceSource = ServiceSource.SPOTIFY,
        pop: Double = 0.85,
        bpm: Double? = null,
        loudness: Double = -10.0,
        vocalRisk: Float? = null,
        tags: List<String> = emptyList(),
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        service = service,
        playUrl = "play:$id",
        sourceKind = CandidateSource.PLAYLIST_MINED,
        popularityScore = pop,
        tags = tags,
        audioProfile = if (bpm != null || vocalRisk != null) {
            TrackAudioProfile(bpm ?: 110.0, loudness, vocalRisk ?: 0.3f, steady = true)
        } else null,
    )

    private val configuredAi = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-test-key",
        modelId = "deepseek-chat",
    )

    @Test
    fun `anime OST popular prompt enforces EXPLICIT_THEME MAINSTREAM_HITS low tasteBlend and rejects covers`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        // Listener normally loves unrelated pop/rap
        repeat(4) { i ->
            memory.recordPlayback("rap_$i", "Drake", "Gods Plan $i", 190_000L, 200_000L, genreHints = listOf("rap"), atMs = now - 5_000_000L)
        }

        val llm = FakeLlmClient { _, _, _ ->
            Result.success(
                """
                {
                  "intentMode": "EXPLICIT_THEME",
                  "tasteBlend": 0.10,
                  "popularityTier": "MAINSTREAM_HITS",
                  "energyArc": { "bpmMin": 95, "bpmMax": 170, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                  "retrievalQueries": ["Top Anime Openings", "Popular Anime OST"],
                  "anchorPicks": [
                    { "artist": "YOASOBI", "title": "Idol" },
                    { "artist": "LiSA", "title": "Gurenge" },
                    { "artist": "Kenshi Yonezu", "title": "KICK BACK" },
                    { "artist": "TK from Ling tosite sigure", "title": "Unravel" }
                  ],
                  "djLine": "Топовые аниме-хиты и главные опенинги без лишнего шума."
                }
                """.trimIndent(),
            )
        }

        val animePlaylistTracks = listOf(
            track("an_cov", "Cover Guy", "Idol (Acoustic Cover)", pop = 0.95),
            track("an_nc", "Nightcore Lab", "Unravel (Nightcore)", pop = 0.92),
            track("an_low", "Bedroom 3 Kaleki", "Anime Bootleg Remix", pop = 0.12),
            track("an_1", "YOASOBI", "Idol", pop = 0.96, tags = listOf("anime", "ost")),
            track("an_2", "LiSA", "Gurenge", pop = 0.94, tags = listOf("anime", "ost")),
            track("an_3", "Kenshi Yonezu", "KICK BACK", service = ServiceSource.YTM, pop = 0.93, tags = listOf("anime", "ost")),
            track("an_4", "TK from Ling tosite sigure", "Unravel", pop = 0.92, tags = listOf("anime", "ost")),
            track("an_5", "Ado", "New Genesis", pop = 0.90, tags = listOf("anime")),
            track("an_6", "Creepy Nuts", "Bling-Bang-Bang-Born", service = ServiceSource.YTM, pop = 0.95, tags = listOf("anime")),
            track("an_7", "King Gnu", "SPECIALZ", pop = 0.89, tags = listOf("anime")),
            track("an_8", "Official HIGE DANdism", "Cry Baby", pop = 0.88, tags = listOf("anime")),
            track("an_9", "RADWIMPS", "Sparkle", pop = 0.91, tags = listOf("anime", "ost")),
        )

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "Top Anime Openings" to listOf(DualCardItem("pl1", "spotify:playlist:pl1", "Top Anime Openings", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "Popular Anime OST" to listOf(DualCardItem("pl2", "ytmusic:playlist:pl2", "Popular Anime OST", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf(
                "spotify:playlist:pl1" to animePlaylistTracks.take(7),
                "ytmusic:playlist:pl2" to animePlaylistTracks.drop(5),
            ),
        )

        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { now },
        )

        val wave = engine.startWave("ОСТ популярный из аниме").getOrThrow()

        assertEquals(DjIntentMode.EXPLICIT_THEME, wave.directive.intentMode)
        assertEquals(PopularityTier.MAINSTREAM_HITS, wave.directive.popularityTier)
        assertTrue("tasteBlend must be <= 0.25", wave.directive.tasteBlend <= 0.25f)
        assertTrue("Expected 8..10 tracks, got ${wave.tracks.size}", wave.tracks.size in 8..10)
        val ids = wave.tracks.map { it.id }.toSet()
        assertFalse("an_cov" in ids)
        assertFalse("an_nc" in ids)
        assertFalse("an_low" in ids)
        assertFalse("Unrelated personal rap artist leaked", wave.tracks.any { it.artist == "Drake" })
    }

    @Test
    fun `chill work music prompt selects STEADY_FOCUS and filters aggressive vocals`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        val llm = FakeLlmClient { _, _, _ ->
            Result.success(
                """
                {
                  "intentMode": "MOOD_ACTIVITY",
                  "tasteBlend": 0.60,
                  "popularityTier": "BALANCED",
                  "energyArc": { "bpmMin": 74, "bpmMax": 112, "vocalPolicy": "SOFT_VOCALS", "dynamicsCurve": "STEADY_FOCUS" },
                  "retrievalQueries": ["lofi chill beats work focus"],
                  "anchorPicks": [
                    { "artist": "Nujabes", "title": "Feather" },
                    { "artist": "Tycho", "title": "Awake" },
                    { "artist": "Bonobo", "title": "Cirrus" },
                    { "artist": "Khruangbin", "title": "White Gloves" }
                  ],
                  "djLine": "Ровный вайб для спокойной концентрации."
                }
                """.trimIndent(),
            )
        }

        val candidates = listOf(
            track("aggr1", "MetalScreamer", "SCREAM IN THE VOID", pop = 0.95, bpm = 95.0, loudness = -4.0, vocalRisk = 0.95f, tags = listOf("screamo", "metalcore")),
            track("aggr2", "PhonkDrive", "HARD DRIFT", pop = 0.94, bpm = 100.0, loudness = -4.5, vocalRisk = 0.88f, tags = listOf("phonk")),
            track("f1", "Nujabes", "Feather", pop = 0.86, bpm = 90.0, loudness = -13.0, vocalRisk = 0.20f, tags = listOf("lofi", "focus")),
            track("f2", "Tycho", "Awake", pop = 0.85, bpm = 94.0, loudness = -14.0, vocalRisk = 0.05f, tags = listOf("ambient")),
            track("f3", "Bonobo", "Cirrus", pop = 0.84, bpm = 100.0, loudness = -13.5, vocalRisk = 0.10f, tags = listOf("instrumental")),
            track("f4", "Khruangbin", "White Gloves", pop = 0.83, bpm = 86.0, loudness = -14.0, vocalRisk = 0.25f, tags = listOf("chill")),
            track("f5", "Kiasmos", "Blurred", pop = 0.80, bpm = 104.0, loudness = -13.0, vocalRisk = 0.03f, tags = listOf("ambient")),
            track("f6", "Emancipator", "Maps", pop = 0.79, bpm = 92.0, loudness = -14.5, vocalRisk = 0.04f, tags = listOf("chill")),
            track("f7", "Jinsang", "Affection", pop = 0.78, bpm = 82.0, loudness = -15.0, vocalRisk = 0.05f, tags = listOf("lofi")),
            track("f8", "Ólafur Arnalds", "Near Light", pop = 0.81, bpm = 88.0, loudness = -16.0, vocalRisk = 0.02f, tags = listOf("piano")),
        )

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "lofi chill beats work focus" to listOf(DualCardItem("pl_focus", "spotify:playlist:pl_focus", "Lo-Fi Work Focus", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:pl_focus" to candidates),
        )

        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { now },
        )

        val wave = engine.startWave("Вайбовая лёгкая музыка под работу").getOrThrow()
        assertEquals(DynamicsCurve.STEADY_FOCUS, wave.directive.energyArc.dynamicsCurve)
        assertEquals(8, wave.tracks.size)
        assertFalse(wave.tracks.any { it.id == "aggr1" || it.id == "aggr2" })
    }

    @Test
    fun `drive music prompt targets high BPM RAMP_UP`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        val llm = FakeLlmClient { _, _, _ ->
            Result.success(
                """
                {
                  "intentMode": "MOOD_ACTIVITY",
                  "tasteBlend": 0.50,
                  "popularityTier": "MAINSTREAM_HITS",
                  "energyArc": { "bpmMin": 128, "bpmMax": 175, "vocalPolicy": "ANY", "dynamicsCurve": "RAMP_UP" },
                  "retrievalQueries": ["High Energy Drive Electronic"],
                  "anchorPicks": [
                    { "artist": "Kavinsky", "title": "Nightcall" },
                    { "artist": "DVRST", "title": "Close Eyes" },
                    { "artist": "Carpenter Brut", "title": "Turbo Killer" },
                    { "artist": "Pendulum", "title": "Witchcraft" }
                  ],
                  "djLine": "Разгоняем темп и держим драйв."
                }
                """.trimIndent(),
            )
        }

        val driveTracks = listOf(
            track("d168", "Pendulum", "Witchcraft", bpm = 168.0, loudness = -6.0),
            track("d128", "Kavinsky", "Nightcall", bpm = 128.0, loudness = -9.5),
            track("d150", "DVRST", "Close Eyes", bpm = 150.0, loudness = -7.0),
            track("d142", "Carpenter Brut", "Turbo Killer", bpm = 142.0, loudness = -7.5),
            track("d132", "Justice", "Genesis", bpm = 132.0, loudness = -9.0),
            track("d160", "The Prodigy", "Omen", bpm = 160.0, loudness = -6.2),
            track("d136", "Gesaffelstein", "Pursuit", bpm = 136.0, loudness = -8.5),
            track("d155", "Kordhell", "Murder In My Mind", bpm = 155.0, loudness = -6.8),
        )

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "High Energy Drive Electronic" to listOf(DualCardItem("pl_drv", "spotify:playlist:pl_drv", "Drive Hits", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:pl_drv" to driveTracks),
        )

        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { now },
        )

        val wave = engine.startWave("Драйв музыка").getOrThrow()
        assertEquals(DynamicsCurve.RAMP_UP, wave.directive.energyArc.dynamicsCurve)
        assertTrue(wave.directive.energyArc.bpmMin >= 125)
        assertEquals(listOf("d128", "d132", "d136", "d142", "d150", "d155", "d160", "d168"), wave.tracks.map { it.id })
    }

    @Test
    fun `invalid JSON or zero anchors triggers 1 soft retry then safe fallback without crash`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })

        // Case A: First call returns 0 anchors, retry returns valid directive
        val retrySucceedsLlm = FakeLlmClient { idx, _, _ ->
            if (idx == 1) {
                Result.success("""{"intentMode":"EXPLICIT_THEME","tasteBlend":0.1,"popularityTier":"MAINSTREAM_HITS","retrievalQueries":["Top Anime Hits"],"anchorPicks":[]}""")
            } else {
                Result.success("""{"intentMode":"EXPLICIT_THEME","tasteBlend":0.1,"popularityTier":"MAINSTREAM_HITS","energyArc":{"bpmMin":100,"bpmMax":160,"vocalPolicy":"ANY","dynamicsCurve":"WAVE_PEAKS"},"retrievalQueries":["Top Anime Hits"],"anchorPicks":[{"artist":"YOASOBI","title":"Idol"}],"djLine":"Исправленная волна."}""")
            }
        }

        val sampleTracks = (1..9).map { i -> track("t$i", "Artist $i", "Anime Hit $i", pop = 0.90) }
        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf("Top Anime" to listOf(DualCardItem("pl", "spotify:playlist:pl", "Top Anime", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST))),
            tracksByPlaylist = mapOf("spotify:playlist:pl" to sampleTracks),
        )

        val engineA = AiDjEngine(retrySucceedsLlm, { configuredAi }, gateway, memory, { null }, { now })
        val waveA = engineA.startWave("ОСТ популярный из аниме").getOrThrow()
        val stage1CallsA = retrySucceedsLlm.systemPrompts.count { "DjDirective" in it }
        assertEquals("Expected exactly 1 Stage-1 retry", 2, stage1CallsA)
        assertEquals("Expected 2 Stage-1 + 1 Stage-3.5 verifier call", 3, retrySucceedsLlm.calls.get())
        assertFalse(waveA.usedFallback)
        assertTrue(waveA.tracks.size >= 8)

        // Case B: Both calls return invalid JSON -> safe fallback using retrievalQueries without crash (and skips Stage 3.5)
        val alwaysGarbageLlm = FakeLlmClient { _, _, _ ->
            Result.failure(IllegalStateException("Ответ модели не содержит корректный JSON"))
        }
        val engineB = AiDjEngine(alwaysGarbageLlm, { configuredAi }, gateway, TasteMemory(clock = { now }), { null }, { now })
        val waveB = engineB.startWave("ОСТ популярный из аниме").getOrThrow()
        assertEquals("Expected initial + 1 retry (no Stage 3.5 after Stage 1 failure)", 2, alwaysGarbageLlm.calls.get())
        assertTrue(waveB.usedFallback)
        assertEquals(DjIntentMode.EXPLICIT_THEME, waveB.directive.intentMode)
        assertEquals(PopularityTier.MAINSTREAM_HITS, waveB.directive.popularityTier)
        assertTrue(waveB.tracks.size >= 8)
    }

    @Test
    fun `prepareNextWave runs only at 2 tracks remaining deduplicates and shiftWave rotates TasteIslands`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        memory.syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = listOf(
                    TasteSeedTrack("l1", "spotify:track:l1", "Unravel", "TK", genreHints = listOf("anime")),
                    TasteSeedTrack("l2", "spotify:track:l2", "Nightcall", "Kavinsky", genreHints = listOf("synthwave")),
                    TasteSeedTrack("l3", "spotify:track:l3", "Borderline", "Tame Impala", genreHints = listOf("indie")),
                    TasteSeedTrack("l4", "spotify:track:l4", "Feather", "Nujabes", genreHints = listOf("lofi")),
                ),
            ),
            atMs = now,
        )

        val llm = FakeLlmClient { idx, _, _ ->
            Result.success(
                """
                {
                  "intentMode": "OPEN_FLOW",
                  "tasteBlend": 0.85,
                  "popularityTier": "BALANCED",
                  "energyArc": { "bpmMin": 85, "bpmMax": 135, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                  "retrievalQueries": ["mix wave $idx"],
                  "anchorPicks": [{ "artist": "Artist W${idx}A1", "title": "Song W${idx}1" }],
                  "djLine": "Волна #$idx"
                }
                """.trimIndent(),
            )
        }

        val wave1Tracks = (1..9).map { i -> track("w1_$i", "Artist W1_$i", "Song W1_$i", pop = 0.85) }
        val wave2Tracks = (1..9).map { i -> track("w2_$i", "Artist W2_$i", "Song W2_$i", pop = 0.85) }
        val wave3Tracks = (1..9).map { i -> track("w3_$i", "Artist W3_$i", "Song W3_$i", pop = 0.85) }

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "mix wave 1" to listOf(DualCardItem("p1", "spotify:playlist:p1", "Wave 1", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "mix wave 2" to listOf(DualCardItem("p2", "spotify:playlist:p2", "Wave 2", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "mix wave 3" to listOf(DualCardItem("p3", "spotify:playlist:p3", "Wave 3", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf(
                "spotify:playlist:p1" to wave1Tracks,
                "spotify:playlist:p2" to wave2Tracks,
                "spotify:playlist:p3" to wave3Tracks,
            ),
        )

        val engine = AiDjEngine(llm, { configuredAi }, gateway, memory, { null }, { now })
        val firstWave = engine.startWave("").getOrThrow()
        assertEquals(9, firstWave.tracks.size)

        val session = AiDjSessionContext(
            prompt = "",
            lastDirective = firstWave.directive,
            lastWaveTracks = firstWave.tracks,
            islandRotationIndex = 0,
            waveNumber = 1,
        )

        // With 3 tracks remaining (>2), prefetch must not run
        assertNull(engine.prepareNextWave(session, remainingTracksInWave = 3))

        // At 2 tracks remaining, concurrent calls deduplicate into a single LLM request
        val p1 = async { engine.prepareNextWave(session, remainingTracksInWave = 2) }
        val p2 = async { engine.prepareNextWave(session, remainingTracksInWave = 2) }
        val prefetched = p1.await()?.getOrThrow()
        val prefetchedDup = p2.await()?.getOrThrow()
        assertNotNull(prefetched)
        assertEquals(prefetched?.waveId, prefetchedDup?.waveId)
        assertEquals("Concurrent prefetch should invoke LLM only once", 2, llm.calls.get())

        val consumed = engine.consumePrefetchedWave(expectedWaveNumber = 2)
        assertNotNull(consumed)
        assertNotEquals(firstWave.island?.id, consumed?.island?.id)
        assertTrue(consumed!!.tracks.none { it.id in firstWave.tracks.map { t -> t.id }.toSet() })

        // shiftWave advances TasteIsland rotation and produces fresh wave
        val shifted = engine.shiftWave(session).getOrThrow()
        assertNotEquals(firstWave.island?.id, shifted.island?.id)
        assertTrue(shifted.tracks.none { it.id in firstWave.tracks.map { t -> t.id }.toSet() })
    }

    @Test
    fun `unconfigured AiConfig runs honest keyless local flow without calling LLM`() = runBlocking {
        val llm = FakeLlmClient { _, _, _ -> Result.success("{}") }
        val localTracks = (1..8).map { i -> track("loc_$i", "Local Artist $i", "Drive Track $i", pop = 0.85) }
        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "High Energy Drive" to listOf(DualCardItem("pl_loc", "spotify:playlist:pl_loc", "Drive", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:pl_loc" to localTracks),
        )
        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { AiConfig(provider = AiProvider.DEEPSEEK, apiKey = "") },
            catalogGateway = gateway,
            tasteMemory = TasteMemory(),
            analysisLookup = { null },
        )
        val wave = engine.startWave("Драйв музыка").getOrThrow()
        assertEquals("Keyless local mode must make 0 LLM calls", 0, llm.calls.get())
        assertTrue(wave.usedKeylessLocal)
        assertEquals(8, wave.tracks.size)
    }

    @Test
    fun `FRANCHISE_OST retrieves official album tracks, relaxes artist window, and rejects unrelated anime via Stage 3_5`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        memory.syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = (1..5).map { i ->
                    TasteSeedTrack("rap_$i", "spotify:track:rap_$i", "Track $i", "PersonalRapper", genreHints = listOf("rap"))
                },
            ),
            atMs = now,
        )

        val llm = FakeLlmClient { idx, sys, _ ->
            if (idx == 1) {
                Result.success(
                    """
                    {
                      "intentMode": "FRANCHISE_OST",
                      "tasteBlend": 0.0,
                      "popularityTier": "BALANCED",
                      "energyArc": { "bpmMin": 75, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["Gachiakuta Original Soundtrack", "Gachiakuta OST Taku Iwasaki"],
                      "anchorPicks": [],
                      "djLine": "Официальный саундтрек Gachiakuta от Таку Ивасаки."
                    }
                    """.trimIndent(),
                )
            } else {
                assertTrue("Expected Stage 3.5 verifier prompt", "Stage 3.5" in sys)
                Result.success(
                    """
                    {
                      "verifiedIds": ["g_fiery", "g_2", "g_3", "g_4", "g_5", "g_6", "g_7", "g_8", "g_9"]
                    }
                    """.trimIndent(),
                )
            }
        }

        val gachiakutaTracks = listOf(
            track("g_fiery", "Taku Iwasaki", "Fiery", pop = 0.85),
            track("g_2", "Taku Iwasaki", "Rudo's Resolve", pop = 0.78),
            track("g_3", "Taku Iwasaki", "Cleaners District", pop = 0.76),
            track("g_4", "Taku Iwasaki", "Jinki Awakening", pop = 0.75),
            track("g_5", "Taku Iwasaki", "Abyssal Sky", pop = 0.74),
            track("g_6", "Taku Iwasaki", "Trash Beast", service = ServiceSource.YTM, pop = 0.73),
            track("g_7", "Taku Iwasaki", "Watchman Series", pop = 0.72),
            track("g_8", "Taku Iwasaki", "Ground Zero", pop = 0.71),
            track("g_9", "Taku Iwasaki", "Sphere Edge", pop = 0.70),
        )
        val unrelatedNoise = listOf(
            track("jjk", "King Gnu", "SPECIALZ", pop = 0.99),
            track("aot", "SiM", "The Rumbling", pop = 0.98),
            track("tg", "TK from Ling tosite sigure", "Unravel", pop = 0.97),
        )

        val gateway = FakeCatalogGateway(
            albumsByQuery = mapOf(
                "Gachiakuta Original Soundtrack" to listOf(
                    DualCardItem("alb_g", "spotify:album:alb_g", "Gachiakuta (Original Soundtrack)", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM),
                ),
            ),
            tracksByAlbum = mapOf("spotify:album:alb_g" to gachiakutaTracks),
            playlistsByQuery = mapOf(
                "Gachiakuta" to listOf(DualCardItem("pl_noise", "spotify:playlist:pl_noise", "Anime Openings 2025", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:pl_noise" to unrelatedNoise),
            tracksByQuery = mapOf("Gachiakuta" to unrelatedNoise + gachiakutaTracks.take(1)),
            charts = listOf(track("chart1", "Pop Star", "Chart Hit", pop = 0.99)),
            supermix = listOf(track("sup1", "Random Artist", "Supermix Song", pop = 0.99)),
        )

        val engine = AiDjEngine(llm, { configuredAi }, gateway, memory, { null }, { now })
        val wave = engine.startWave("ОСТ Гачиакута").getOrThrow()

        assertEquals(DjIntentMode.FRANCHISE_OST, wave.directive.intentMode)
        // Official confirmed OST album skips redundant Stage 3.5 verifier call (`DJ.md` §3.5)
        assertFalse(wave.usedVerifier)
        assertEquals(1, llm.calls.get())
        assertTrue(gateway.albumSearchCalls.get() > 0)
        assertEquals(0, gateway.chartCalls.get())
        assertEquals(0, gateway.supermixCalls.get())
        assertEquals(0, gateway.radioCalls.get())
        assertEquals(0, gateway.upNextCalls.get())
        assertEquals(9, wave.tracks.size)
        assertTrue("All 9 tracks must come from Gachiakuta OST", wave.tracks.all { it.artist == "Taku Iwasaki" })
        assertFalse(wave.tracks.any { it.id in setOf("jjk", "aot", "tg", "chart1", "sup1") })
    }

    @Test
    fun `narrow FRANCHISE_OST returns honest short wave instead of padding with unrelated anime`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })

        val llm = FakeLlmClient { idx, _, _ ->
            if (idx == 1) {
                Result.success(
                    """
                    {
                      "intentMode": "FRANCHISE_OST",
                      "tasteBlend": 0.0,
                      "popularityTier": "BALANCED",
                      "energyArc": { "bpmMin": 80, "bpmMax": 160, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["Gachiakuta OST"],
                      "anchorPicks": [],
                      "djLine": "Только найденные треки из Gachiakuta."
                    }
                    """.trimIndent(),
                )
            } else {
                Result.success("""{"verifiedIds": ["g1", "g2", "g3", "g4"]}""")
            }
        }

        val mixedCandidates = listOf(
            track("g1", "Taku Iwasaki", "Fiery", pop = 0.85),
            track("g2", "Paledusk", "HUGs", pop = 0.82),
            track("g3", "Mori Calliope", "Let's Just Crash", pop = 0.80),
            track("g4", "Taku Iwasaki", "Rudo", pop = 0.74),
            track("noise1", "King Gnu", "SPECIALZ", pop = 0.99),
            track("noise2", "SiM", "The Rumbling", pop = 0.98),
            track("noise3", "TK", "Unravel", pop = 0.97),
            track("noise4", "YOASOBI", "Idol", pop = 0.99),
            track("noise5", "LiSA", "Gurenge", pop = 0.96),
        )

        val gateway = FakeCatalogGateway(
            tracksByQuery = mapOf("Gachiakuta OST" to mixedCandidates),
        )

        val engine = AiDjEngine(llm, { configuredAi }, gateway, memory, { null }, { now })
        val wave = engine.startWave("ОСТ Гачиакута").getOrThrow()

        assertTrue(wave.usedVerifier)
        assertEquals(listOf("g1", "g2", "g3", "g4"), wave.tracks.map { it.id })
    }

    @Test
    fun `calm vibe prompt blocks charts supermix TasteIsland radio and Stage 3_5 filters jarring tracks`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })
        memory.syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = listOf(
                    TasteSeedTrack("m1", "spotify:track:m1", "Psychosocial", "Slipknot", genreHints = listOf("metal")),
                    TasteSeedTrack("m2", "spotify:track:m2", "Master of Puppets", "Metallica", genreHints = listOf("metal")),
                    TasteSeedTrack("m3", "spotify:track:m3", "Duality", "Slipknot", genreHints = listOf("metal")),
                ),
            ),
            atMs = now,
        )

        val llm = FakeLlmClient { idx, _, _ ->
            if (idx == 1) {
                Result.success(
                    """
                    {
                      "intentMode": "MOOD_ACTIVITY",
                      "tasteBlend": 0.60,
                      "popularityTier": "BALANCED",
                      "energyArc": { "bpmMin": 70, "bpmMax": 112, "vocalPolicy": "SOFT_VOCALS", "dynamicsCurve": "STEADY_FOCUS" },
                      "retrievalQueries": ["calm chill lofi ambient"],
                      "anchorPicks": [{ "artist": "Tycho", "title": "Awake" }],
                      "djLine": "Спокойный ровный вайб."
                    }
                    """.trimIndent(),
                )
            } else {
                Result.success("""{"verifiedIds": ["c1", "c2", "c3", "c4", "c5", "c6", "c7", "c8"]}""")
            }
        }

        val calmPlaylist = listOf(
            track("jarring", "ClubDJ", "BASS PARTY ANTHEM", pop = 0.96, bpm = 110.0, loudness = -7.0, vocalRisk = 0.5f),
            track("c1", "Tycho", "Awake", pop = 0.88, bpm = 94.0, loudness = -14.0, vocalRisk = 0.05f),
            track("c2", "Nujabes", "Feather", pop = 0.87, bpm = 90.0, loudness = -13.0, vocalRisk = 0.25f),
            track("c3", "Bonobo", "Cirrus", pop = 0.86, bpm = 100.0, loudness = -13.5, vocalRisk = 0.10f),
            track("c4", "Khruangbin", "White Gloves", pop = 0.84, bpm = 86.0, loudness = -14.0, vocalRisk = 0.25f),
            track("c5", "Kiasmos", "Blurred", pop = 0.82, bpm = 104.0, loudness = -13.0, vocalRisk = 0.05f),
            track("c6", "Emancipator", "Maps", pop = 0.81, bpm = 92.0, loudness = -14.5, vocalRisk = 0.05f),
            track("c7", "Jinsang", "Affection", pop = 0.80, bpm = 82.0, loudness = -15.0, vocalRisk = 0.05f),
            track("c8", "Ólafur Arnalds", "Near Light", pop = 0.79, bpm = 88.0, loudness = -16.0, vocalRisk = 0.02f),
        )

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "calm chill lofi ambient" to listOf(DualCardItem("pl_calm", "spotify:playlist:pl_calm", "Calm Chill", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:pl_calm" to calmPlaylist),
            charts = listOf(track("chart_bad", "Top Rapper", "Club Banger", pop = 0.99)),
            supermix = listOf(track("sup_bad", "Slipknot", "Psychosocial", pop = 0.99)),
            radioByTrack = mapOf("spotify:track:c1" to listOf(track("rad_bad", "Radio Noise", "Loud Pop", pop = 0.99))),
        )

        val engine = AiDjEngine(llm, { configuredAi }, gateway, memory, { null }, { now })
        val wave = engine.startWave("спокойный вайб").getOrThrow()

        assertTrue(wave.usedVerifier)
        assertEquals(0, gateway.chartCalls.get())
        assertEquals(0, gateway.supermixCalls.get())
        assertEquals(0, gateway.radioCalls.get())
        assertEquals(0, gateway.upNextCalls.get())
        assertEquals(8, wave.tracks.size)
        assertFalse(wave.tracks.any { it.id in setOf("jarring", "chart_bad", "sup_bad", "rad_bad") })
    }

    @Test
    fun `Stage 3_5 verifier failure falls back safely to deterministic WaveScorer`() = runBlocking {
        val now = 1_700_000_000_000L
        val memory = TasteMemory(clock = { now })

        val llm = FakeLlmClient { idx, _, _ ->
            if (idx == 1) {
                Result.success(
                    """
                    {
                      "intentMode": "FRANCHISE_OST",
                      "tasteBlend": 0.0,
                      "popularityTier": "BALANCED",
                      "energyArc": { "bpmMin": 75, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                      "retrievalQueries": ["Gachiakuta Original Soundtrack"],
                      "anchorPicks": [],
                      "djLine": "Gachiakuta OST."
                    }
                    """.trimIndent(),
                )
            } else {
                Result.failure(java.io.IOException("Simulated Stage 3.5 timeout"))
            }
        }

        val gachiakutaTracks = (1..8).map { i ->
            track("g_$i", "Taku Iwasaki", "Gachiakuta Track $i", pop = 0.80)
        }
        val gateway = FakeCatalogGateway(
            albumsByQuery = mapOf(
                "Gachiakuta Original Soundtrack" to listOf(
                    DualCardItem("alb_g", "spotify:album:alb_g", "Gachiakuta (Original Soundtrack)", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM),
                ),
            ),
            tracksByAlbum = mapOf("spotify:album:alb_g" to gachiakutaTracks),
        )

        val engine = AiDjEngine(llm, { configuredAi }, gateway, memory, { null }, { now })
        val wave = engine.startWave("ОСТ Гачиакута").getOrThrow()

        assertFalse(wave.usedVerifier)
        assertEquals(8, wave.tracks.size)
        assertTrue(wave.tracks.all { it.artist == "Taku Iwasaki" })
    }

    @Test
    fun `DirectorPrompt has no JJK AoT bias and DirectorFallback classifies franchise OST accurately`() {
        val sys = DirectorPrompt.systemPrompt()
        assertFalse("Jujutsu" in sys)
        assertFalse("Attack on Titan" in sys)
        assertFalse("Demon Slayer" in sys)
        assertTrue("FRANCHISE_OST" in sys)

        val gachiakuta = DirectorFallback.build("ОСТ Гачиакута", TastePromptContext(), TimeBucket.DAY)
        assertEquals(DjIntentMode.FRANCHISE_OST, gachiakuta.intentMode)
        assertEquals(0.0f, gachiakuta.tasteBlend)
        assertTrue(gachiakuta.retrievalQueries.any { "Гачиакута" in it })
        assertFalse(gachiakuta.retrievalQueries.any { "Top Anime Openings" in it })

        val generalAnime = DirectorFallback.build("ОСТ популярный из аниме", TastePromptContext(), TimeBucket.DAY)
        assertEquals(DjIntentMode.EXPLICIT_THEME, generalAnime.intentMode)
        assertEquals(PopularityTier.MAINSTREAM_HITS, generalAnime.popularityTier)
    }

    @Test
    fun `generateWave rethrows CancellationException instead of swallowing it into Result failure`() = runBlocking {
        val cancellingGateway = object : CatalogGateway {
            override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> =
                throw kotlinx.coroutines.CancellationException("cancelled retrieval")
            override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> = emptyList()
            override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> =
                throw kotlinx.coroutines.CancellationException("cancelled search")
            override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>): List<CandidateTrack> = emptyList()
            override suspend fun relatedArtistTracks(artistQuery: String, limit: Int): List<CandidateTrack> = emptyList()
            override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> = emptyList()
            override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> = emptyList()
            override suspend fun ytmUpNextTracks(videoId: String, limit: Int): List<CandidateTrack> = emptyList()
            override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot =
                throw kotlinx.coroutines.CancellationException("cancelled snapshot")
        }
        val engine = AiDjEngine(
            configProvider = { AiConfig(provider = AiProvider.DEEPSEEK, apiKey = "") },
            catalogGateway = cancellingGateway,
            tasteMemory = TasteMemory(),
            analysisLookup = { null },
        )

        var rethrown = false
        try {
            engine.generateWave(prompt = "chill", syncLibraryIfNeeded = true)
        } catch (_: kotlinx.coroutines.CancellationException) {
            rethrown = true
        }
        assertTrue("generateWave must rethrow CancellationException", rethrown)
    }

    @Test
    fun `invalidatePrefetch cancels underlying prefetchScope async coroutine`() = runBlocking {
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cancelled = kotlinx.coroutines.CompletableDeferred<Boolean>()
        val slowLlm = object : LlmClient() {
            override suspend fun chatCompletionJson(
                config: AiConfig,
                systemPrompt: String,
                userPrompt: String,
            ): Result<String> {
                started.complete(Unit)
                try {
                    kotlinx.coroutines.delay(10_000L)
                    cancelled.complete(false)
                    return Result.failure(java.io.IOException("not cancelled"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    cancelled.complete(true)
                    throw e
                }
            }
        }
        val engine = AiDjEngine(
            llmClient = slowLlm,
            configProvider = { configuredAi },
            catalogGateway = FakeCatalogGateway(),
            tasteMemory = TasteMemory(),
            analysisLookup = { null },
            prefetchScope = this,
        )
        val session = AiDjSessionContext(prompt = "focus", waveNumber = 1)
        val caller = async {
            runCatching { engine.prepareNextWave(session, remainingTracksInWave = 1, force = true) }
        }
        started.await()
        engine.invalidatePrefetch()
        val wasCancelled = kotlinx.coroutines.withTimeoutOrNull(1_500L) { cancelled.await() } ?: false
        caller.cancel()
        assertTrue("invalidatePrefetch must cancel the running prefetchScope.async coroutine", wasCancelled)
    }
}
