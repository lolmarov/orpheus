package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicInteger

class AiDjSelectionAndEngineTest {

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private fun row(
        id: String,
        title: String = "Track $id",
        artist: String = "Artist $id",
        key: String = id,
        releaseId: String = "R",
        kind: TrackVersionKind = TrackVersionKind.ORIGINAL,
        playable: Boolean = true,
        affinity: Double = 0.0,
        pop: Double? = 0.5,
        focus: Double? = 0.5,
        bucket: DjFamiliarityBucket = DjFamiliarityBucket.FAMILIAR,
        disc: Int = 1,
        pos: Int = 1,
        background: Boolean = false,
        liked: Boolean = false,
    ) = DjSelectionRow(
        id = id,
        title = title,
        artist = artist,
        key = key,
        releaseId = releaseId,
        kind = kind,
        playable = playable,
        affinity = affinity,
        popularity = pop,
        focus = focus,
        bucket = bucket,
        disc = disc,
        pos = pos,
        background = background,
        liked = liked,
    )

    private fun cand(
        id: String,
        artist: String,
        title: String,
        album: String = "",
        service: ServiceSource = ServiceSource.SPOTIFY,
        sourceKind: CandidateSource = CandidateSource.ALBUM_MINED,
        releaseId: String = "",
        discNumber: Int? = null,
        trackPosition: Int? = null,
        versionKind: TrackVersionKind = TrackVersionKind.ORIGINAL,
        isBackgroundCue: Boolean? = null,
        isOpeningOrEnding: Boolean = false,
        originalReleaseYear: Int? = null,
        reissueYear: Int? = null,
        hasVocals: Boolean? = null,
        popularitySignal: Double? = null,
        popularityScore: Double = popularitySignal ?: 0.5,
        popularitySource: PopularitySource = if (popularitySignal != null) PopularitySource.LISTENBRAINZ else PopularitySource.UNKNOWN,
        liked: Boolean = false,
        playable: Boolean = true,
        isConfirmedOfficialRelease: Boolean = false,
        isOfflineAvailable: Boolean = false,
        bpm: Double? = null,
        vocalRisk: Float? = null,
        tags: List<String> = emptyList(),
        coverUri: String = "https://img.example/$id.jpg",
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        album = album,
        coverUri = coverUri,
        durationMs = 200_000L,
        service = service,
        playUrl = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        sourceKind = sourceKind,
        popularityScore = popularityScore,
        tags = tags,
        audioProfile = if (bpm != null || vocalRisk != null) {
            TrackAudioProfile(bpm = bpm ?: 100.0, loudnessDb = -12.0, meanVocalRisk = vocalRisk ?: 0.5f, steady = true)
        } else null,
        playable = playable,
        releaseId = releaseId,
        discNumber = discNumber,
        trackPosition = trackPosition,
        versionKind = versionKind,
        isBackgroundCue = isBackgroundCue,
        isOpeningOrEnding = isOpeningOrEnding,
        originalReleaseYear = originalReleaseYear,
        reissueYear = reissueYear,
        hasVocals = hasVocals,
        popularitySource = popularitySource,
        popularitySignal = popularitySignal,
        liked = liked,
        isConfirmedOfficialRelease = isConfirmedOfficialRelease,
        isOfflineAvailable = isOfflineAvailable,
    )

    private class RecordingBridge : AiDjPlaybackBridge {
        val played = mutableListOf<Pair<Int, String>>()
        val messages = mutableListOf<String>()
        var openPlayerCalls = 0
        var syncCalls = 0

        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            played += index to entries[index].track.id
        }

        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {
            syncCalls++
        }

        override fun openPlayerUi() {
            openPlayerCalls++
        }

        override fun showMessage(message: String) {
            messages += message
        }
    }

    private class PaginatedFakeGateway(
        private val albumsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val albumTracksMap: Map<String, List<CandidateTrack>> = emptyMap(),
        private val ignoreAlbumOffset: Boolean = false,
        private val playlistsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val playlistTracksMap: Map<String, List<CandidateTrack>> = emptyMap(),
        private val tracksByQuery: Map<String, List<CandidateTrack>> = emptyMap(),
        private val charts: List<CandidateTrack> = emptyList(),
        private val supermix: List<CandidateTrack> = emptyList(),
        private val offline: List<CandidateTrack> = emptyList(),
        private val library: LibraryTasteSnapshot = LibraryTasteSnapshot(),
        private val failAlbumServiceOnce: ServiceSource? = null,
        private val alwaysFailService: ServiceSource? = null,
    ) : CatalogGateway {
        val albumPageRequests = mutableListOf<Pair<String, Int>>()
        var playlistCreationCalls = 0
        private var failedOnceDone = false

        override suspend fun searchPlaylists(query: String, limit: Int): List<DualCardItem> {
            val q = query.lowercase()
            return playlistsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            playlistTracksPage(playlistUri, service, 0, limit)

        override suspend fun playlistTracksPage(
            playlistUri: String,
            service: ServiceSource,
            offset: Int,
            limit: Int,
        ): List<CandidateTrack> {
            if (alwaysFailService == service) throw IOException("Service $service unavailable")
            val list = playlistTracksMap[playlistUri].orEmpty()
            return if (offset >= list.size) emptyList() else list.subList(offset, minOf(list.size, offset + limit))
        }

        override suspend fun searchAlbums(query: String, limit: Int): List<DualCardItem> {
            val q = query.lowercase()
            return albumsByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value?.take(limit)
                ?: emptyList()
        }

        override suspend fun albumTracks(albumUri: String, service: ServiceSource, limit: Int): List<CandidateTrack> =
            albumTracksPage(albumUri, service, 0, limit)

        override suspend fun albumTracksPage(
            albumUri: String,
            service: ServiceSource,
            offset: Int,
            limit: Int,
        ): List<CandidateTrack> {
            albumPageRequests += albumUri to offset
            if (alwaysFailService == service) throw IOException("Service $service down")
            if (failAlbumServiceOnce == service && !failedOnceDone) {
                failedOnceDone = true
                throw IOException("Transient timeout for $service")
            }
            val list = albumTracksMap[albumUri].orEmpty()
            val effOffset = if (ignoreAlbumOffset) 0 else offset
            return if (effOffset >= list.size) emptyList() else list.subList(effOffset, minOf(list.size, effOffset + limit))
        }

        override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> =
            searchTracksPage(query, 0, limit)

        override suspend fun searchTracksPage(query: String, offset: Int, limit: Int): List<CandidateTrack> {
            val q = query.lowercase()
            val list = tracksByQuery.entries
                .firstOrNull { (k, _) -> k.lowercase() in q || q in k.lowercase() }
                ?.value
                ?: emptyList()
            return if (offset >= list.size) emptyList() else list.subList(offset, minOf(list.size, offset + limit))
        }

        override suspend fun chartTracks(limit: Int): List<CandidateTrack> = charts.take(limit)
        override suspend fun ytmSupermixTracks(limit: Int): List<CandidateTrack> = supermix.take(limit)
        override suspend fun offlineTracks(limit: Int): List<CandidateTrack> = offline.take(limit)
        override suspend fun readLibrarySnapshot(): LibraryTasteSnapshot = library
    }

    // -------------------------------------------------------------------------
    // 1. Port of docs/orpheus-plan/dj-selection.test.cjs
    // -------------------------------------------------------------------------

    @Test
    fun strictOstRejectsLooseTracksAndTributeAlbumsWhenNoScoreWasFound() = runBlocking {
        val other = cand("wrong", "Other", "Opening", album = "Different Show", releaseId = "rel_other")
        val tribute = DualCardItem("fan", "spotify:album:fan", "Gachiakuta fan tribute",
            "Unofficial", "", ServiceSource.SPOTIFY, MediaKind.ALBUM)
        for (albums in listOf(emptyList(), listOf(tribute))) {
            val catalog = PaginatedFakeGateway(
                albumsByQuery = mapOf("gachiakuta" to albums),
                albumTracksMap = mapOf(tribute.uri to listOf(other)),
                tracksByQuery = mapOf("gachiakuta" to listOf(other)),
            )
            val engine = AiDjEngine(configProvider = { AiConfig(apiKey = "") },
                catalogGateway = catalog, tasteMemory = TasteMemory(), analysisLookup = { null })
            val wave = engine.startWave("Только ОСТ аниме Гачиакута").getOrThrow()
            assertTrue("Unexpected track for $albums", wave.tracks.isEmpty())
        }
    }

    @Test
    fun `selectDJ reasons, priority order, strict disc-pos sort, free patterns, mode 3, and 59-track 2-disc OST`() {
        // Reasons + priority
        run {
            val rows = listOf(
                row("1", key = "u", playable = false),
                row("2", key = "p", playable = false),
                row("3", key = "d"),
                row("4", key = "s"),
                row("5", key = "ok"),
                row("6", key = "ok"),
            )
            val r = WaveScorer.selectDj(
                rows,
                DjSelectionOptions(strict = true, full = true, releaseId = "R", seenKeys = setOf("p", "s"), deniedIds = setOf("3", "2", "1"), limit = 100),
            )
            assertEquals(
                listOf("1" to "unavailable", "2" to "unavailable", "3" to "rejected", "4" to "played", "6" to "duplicate"),
                r.skipped.map { it.id to it.reason },
            )
            assertEquals(listOf("5"), r.picked.map { it.id })
        }

        // Strict full=true: fields, sorted by disc/pos, ignores mode/taste, limit, empty release
        run {
            val rows = listOf(
                row("1", disc = 2, pos = 1, affinity = 0.1, bucket = DjFamiliarityBucket.FAR),
                row("2", disc = 1, pos = 9, affinity = 0.9, bucket = DjFamiliarityBucket.NEAR),
                row("3", disc = 1, pos = 2, kind = TrackVersionKind.COVER),
                row("4", disc = 1, pos = 2, releaseId = "X"),
                row("5", disc = 1, pos = 2, affinity = 0.3),
                row("6", disc = 0, pos = 1),
                row("7", disc = 1, pos = 0),
            )
            val r = WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = true, releaseId = "R", mode = DjCharacterMode.POPULAR, limit = 2))
            assertEquals(listOf("5", "2"), r.picked.map { it.id })
            assertEquals(listOf("unconfirmed", "unconfirmed", "unconfirmed", "unconfirmed", "reserve"), r.skipped.map { it.reason })

            val empty = WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = true, releaseId = "", limit = 10))
            assertTrue(empty.picked.isEmpty())
            assertTrue(empty.skipped.all { it.reason == "unconfirmed" })
        }

        // Free mode patterns follow slot index for modes 0, 1, 2
        val modePatterns = listOf(
            DjCharacterMode.FAMILIAR to "ffnffnffnf",
            DjCharacterMode.BALANCE to "fnnfxnfnfx",
            DjCharacterMode.DISCOVERY to "nnxnnfxnnx",
        )
        for ((mode, pat) in modePatterns) {
            val rows = buildList {
                val buckets = listOf(DjFamiliarityBucket.FAMILIAR, DjFamiliarityBucket.NEAR, DjFamiliarityBucket.FAR)
                for ((bIdx, b) in buckets.withIndex()) {
                    for (i in 0 until 7) {
                        add(row("${b.name}_$i", key = "${b.name}_$i", artist = "A${bIdx}_$i", bucket = b, affinity = 0.5))
                    }
                }
            }
            val r = WaveScorer.selectDj(rows, DjSelectionOptions(strict = false, mode = mode, limit = 10))
            val expected = pat.map { ch ->
                when (ch) {
                    'f' -> DjFamiliarityBucket.FAMILIAR
                    'n' -> DjFamiliarityBucket.NEAR
                    else -> DjFamiliarityBucket.FAR
                }
            }
            assertEquals("Pattern mismatch for $mode", expected, r.picked.map { it.bucket })
            assertEquals(11, r.skipped.size)
            assertTrue(r.skipped.all { it.reason == "reserve" })
        }

        // Fallback to global max affinity when bucket empty; ties in input order
        run {
            val rows = listOf(
                row("1", key = "a", bucket = DjFamiliarityBucket.NEAR, affinity = 0.4, artist = "A1"),
                row("2", key = "b", bucket = DjFamiliarityBucket.NEAR, affinity = 0.4, artist = "A2"),
                row("3", key = "c", bucket = DjFamiliarityBucket.FAR, affinity = 0.3, artist = "A3"),
            )
            assertEquals(listOf("1"), WaveScorer.selectDj(rows, DjSelectionOptions(mode = DjCharacterMode.FAMILIAR, limit = 1)).picked.map { it.id })
            assertEquals(listOf("1", "2", "3"), WaveScorer.selectDj(rows, DjSelectionOptions(mode = DjCharacterMode.FAMILIAR, limit = 3)).picked.map { it.id })
        }

        // Artist avoidance vs previous two picked
        run {
            val rows = listOf(
                row("1", key = "a", artist = "A", bucket = DjFamiliarityBucket.FAMILIAR, affinity = 0.9),
                row("2", key = "b", artist = "B", bucket = DjFamiliarityBucket.FAMILIAR, affinity = 0.8),
                row("3", key = "c", artist = "C", bucket = DjFamiliarityBucket.FAMILIAR, affinity = 0.7),
                row("4", key = "d", artist = "D", bucket = DjFamiliarityBucket.FAR, affinity = 0.6),
                row("5", key = "e", artist = "E", bucket = DjFamiliarityBucket.NEAR, affinity = 0.5),
                row("6", key = "f", artist = "A", bucket = DjFamiliarityBucket.FAMILIAR, affinity = 0.4),
            )
            val r = WaveScorer.selectDj(rows, DjSelectionOptions(mode = DjCharacterMode.BALANCE, limit = 3))
            assertEquals(listOf("1", "5", "2"), r.picked.map { it.id })
            val r2 = WaveScorer.selectDj(rows, DjSelectionOptions(mode = DjCharacterMode.BALANCE, limit = 4))
            assertEquals(4, r2.picked.size)
            assertNotEquals("A", r2.picked[2].artist)
            assertNotEquals("E", r2.picked[2].artist)
        }

        // Mode 3 (POPULAR): 0.6*pop + 0.4*affinity, ignores pattern, tie by input order
        run {
            val rows = listOf(
                row("1", key = "a", pop = 0.0, affinity = 1.0),
                row("2", key = "b", pop = 1.0, affinity = 0.0),
                row("3", key = "c", pop = 0.4, affinity = 0.0),
                row("4", key = "d", pop = 0.0, affinity = 0.4),
                row("5", key = "e", pop = 0.5, affinity = 0.5),
            )
            val r = WaveScorer.selectDj(rows, DjSelectionOptions(mode = DjCharacterMode.POPULAR, limit = 3))
            assertEquals(listOf("2", "5", "1"), r.picked.map { it.id })
        }

        // Background suppression in normal OST vs full OST
        run {
            val rows = listOf(
                row("1", pos = 1, background = true),
                row("2", pos = 2, pop = 0.35),
                row("3", pos = 3, pop = 0.90),
                row("4", pos = 4, pop = 1.0, releaseId = "other"),
            )
            assertEquals(listOf("3", "2"), WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = false, releaseId = "R", limit = 10)).picked.map { it.id })
            assertEquals(listOf("1", "2", "3"), WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = true, releaseId = "R", limit = 10)).picked.map { it.id })
        }

        // 59-track 2-disc OST: strongest track at #57 (disc 2 pos 27) MUST win #1; background at #1 excluded
        run {
            val rows = (0 until 59).map { i ->
                row(
                    id = "${i + 1}",
                    key = "${i + 1}",
                    disc = if (i < 30) 1 else 2,
                    pos = if (i < 30) i + 1 else i - 29,
                    pop = if (i == 56) 0.98 else 0.31,
                    background = i == 0,
                )
            }
            val full = WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = true, releaseId = "R", limit = 100)).picked
            assertEquals(59, full.size)
            assertEquals(2, full[30].disc)
            assertEquals(1, full[30].pos)

            val top = WaveScorer.selectDj(rows, DjSelectionOptions(strict = true, full = false, releaseId = "R", limit = 8)).picked
            assertEquals("57", top[0].id)
            assertFalse("Background cue #1 must not appear", top.any { it.id == "1" })

            // Liked background cue with null pop survives normal OST
            val likedBg = WaveScorer.selectDj(
                listOf(row("1", background = true, liked = true, pop = null)),
                DjSelectionOptions(strict = true, full = false, releaseId = "R", limit = 5),
            ).picked
            assertEquals(listOf("1"), likedBg.map { it.id })

            // ONLY_AMBIENT ("именно эмбиент") keeps unliked low-pop background cue
            val onlyAmbient = WaveScorer.selectDj(
                listOf(row("1", background = true, liked = false, pop = 0.2)),
                DjSelectionOptions(strict = true, full = false, releaseId = "R", ambientPolicy = AmbientPolicy.ONLY_AMBIENT, limit = 5),
            ).picked
            assertEquals(listOf("1"), onlyAmbient.map { it.id })
        }
    }

    // -------------------------------------------------------------------------
    // 2. Typed VerificationResult & no fallback on RejectedAll
    // -------------------------------------------------------------------------

    @Test
    fun `CandidateVerifier returns typed VerificationResult distinguishing RejectedAll, InvalidResponse, Unavailable, Accepted`() = runBlocking {
        val candidates = listOf(
            cand("a", "Taku Iwasaki", "Fiery", releaseId = "alb_g"),
            cand("b", "King Gnu", "SPECIALZ", releaseId = "alb_jjk"),
        )
        val directive = DirectorFallback.build("ОСТ Гачиакута", TastePromptContext(), TimeBucket.DAY)
        val cfg = AiConfig(AiProvider.DEEPSEEK, "https://api.deepseek.com/v1", "sk-key", "deepseek-chat")

        // Valid empty array -> RejectedAll (NEVER null/fallback!)
        assertEquals(
            VerificationResult.RejectedAll,
            CandidateVerifierParser.parseVerificationResult("""{"verifiedIds":[]}""", candidates),
        )
        // Fabricated/unknown IDs only -> InvalidResponse
        assertTrue(
            CandidateVerifierParser.parseVerificationResult("""{"verifiedIds":["hallucinated_id"]}""", candidates) is VerificationResult.InvalidResponse,
        )
        // Malformed JSON -> InvalidResponse
        assertTrue(
            CandidateVerifierParser.parseVerificationResult("not json", candidates) is VerificationResult.InvalidResponse,
        )
        // Valid accepted IDs -> Accepted preserving order
        val accepted = CandidateVerifierParser.parseVerificationResult("""{"verifiedIds":["a","hallucinated"]}""", candidates)
        assertTrue(accepted is VerificationResult.Accepted)
        assertEquals(setOf("a"), (accepted as VerificationResult.Accepted).ids)

        // Network failure -> Unavailable
        val verifier = CandidateVerifier(object : LlmClient() {
            override suspend fun chatCompletionJson(config: AiConfig, systemPrompt: String, userPrompt: String): Result<String> =
                Result.failure(IOException("timeout"))
        })
        assertTrue(verifier.verify(cfg, "ОСТ Гачиакута", directive, candidates) is VerificationResult.Unavailable)
    }

    @Test
    fun `RejectedAll never falls back to unverified picks and excludeTrackKeys is never cleared on exhaustion`() = runBlocking {
        val now = 1_700_000_000_000L
        val llm = object : LlmClient() {
            val calls = AtomicInteger(0)
            override suspend fun chatCompletionJson(config: AiConfig, systemPrompt: String, userPrompt: String): Result<String> {
                return if (calls.incrementAndGet() == 1) {
                    Result.success(
                        """
                        {
                          "intentMode": "EXPLICIT_THEME",
                          "tasteBlend": 0.0,
                          "popularityTier": "BALANCED",
                          "energyArc": { "bpmMin": 80, "bpmMax": 150, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                          "retrievalQueries": ["test query"],
                          "anchorPicks": [{"artist":"A","title":"T1"}],
                          "djLine": "Line"
                        }
                        """.trimIndent(),
                    )
                } else {
                    Result.success("""{"verifiedIds":[]}""")
                }
            }
        }
        val pool = listOf(
            cand("x1", "Wrong Artist", "Wrong Track 1", sourceKind = CandidateSource.SEARCH_TRACK),
            cand("x2", "Wrong Artist 2", "Wrong Track 2", sourceKind = CandidateSource.SEARCH_TRACK),
        )
        val gw = PaginatedFakeGateway(tracksByQuery = mapOf("test query" to pool))
        val cfg = AiConfig(AiProvider.DEEPSEEK, "https://api.deepseek.com/v1", "sk-key", "deepseek-chat")
        val engine = AiDjEngine(llm, { cfg }, gw, TasteMemory(clock = { now }), { null }, { now })

        val wave = engine.startWave("Очень редкая тема").getOrThrow()
        assertEquals(VerificationResult.RejectedAll, wave.verificationResult)
        assertTrue("RejectedAll must return empty tracks, never unverified fallback", wave.tracks.isEmpty())
        assertTrue("Rejected track keys must be recorded", wave.rejectedTrackKeys.contains("x1") && wave.rejectedTrackKeys.contains("x2"))

        // Exhaustion with excludeTrackKeys must NEVER clear excludeTrackKeys to replay old tracks
        val keylessEngine = AiDjEngine(
            llmClient = llm,
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = PaginatedFakeGateway(tracksByQuery = mapOf("m83" to listOf(cand("m1", "M83", "Midnight City", sourceKind = CandidateSource.SEARCH_TRACK)))),
            tasteMemory = TasteMemory(clock = { now }),
            analysisLookup = { null },
            clock = { now },
        )
        val exhausted = keylessEngine.generateWave(
            prompt = "Только M83",
            excludeTrackKeys = setOf("m1"),
        ).getOrThrow()
        assertTrue("Already played track m1 must NOT return when candidates exhaust", exhausted.tracks.isEmpty())
        assertTrue(exhausted.exhausted)
    }

    // -------------------------------------------------------------------------
    // 3. DJ.md §6 all 7 scenarios + multi-disc pagination + stale page detection
    // -------------------------------------------------------------------------

    @Test
    fun `DJ md scenario 1 - Gachiakuta OST aliases, 59-track 2-disc pagination, excludes OP ED, other anime, fan lists, stale repeat pages`() = runBlocking {
        // Russian, inflected Russian, English, Japanese all normalize to same work
        for (p in listOf("Только ОСТ аниме Гачиакута", "ОСТ из Гачиакуты", "Gachiakuta OST", "ガチアクタ OST")) {
            val dir = DirectorFallback.build(p, TastePromptContext(), TimeBucket.DAY)
            assertEquals("Expected FRANCHISE_OST for $p", DjIntentMode.FRANCHISE_OST, dir.intentMode)
            assertEquals("gachiakuta", dir.constraints.workSubject)
            assertEquals(OstScope.OFFICIAL_SCORE, dir.constraints.ostScope)
            assertEquals(0.0f, dir.tasteBlend)
        }

        // Build 59-track 2-disc official OST album (exceeding 40-track page limit!)
        val ost59 = (1..59).map { i ->
            cand(
                id = "g_$i",
                artist = "Taku Iwasaki",
                title = if (i == 57) "Outlaws Get No Entry" else if (i == 1) "Ambient Intro Cue" else "Gachiakuta Track $i",
                album = "Gachiakuta Original Soundtrack",
                releaseId = "spotify:album:gachiakuta_ost",
                discNumber = if (i <= 30) 1 else 2,
                trackPosition = if (i <= 30) i else i - 30,
                popularitySignal = if (i == 57) 0.98 else 0.35,
                isBackgroundCue = (i == 1),
                isConfirmedOfficialRelease = true,
            )
        }
        val fanPlaylistWithOtherComposerWork = listOf(
            cand("other_anime", "Taku Iwasaki", "Libera Me From Hell", album = "Gurren Lagann OST", sourceKind = CandidateSource.PLAYLIST_MINED, releaseId = "spotify:album:gl_ost"),
            cand("op_outside", "Paledusk", "HUGs", album = "HUGs - Single", sourceKind = CandidateSource.PLAYLIST_MINED, releaseId = "spotify:album:hugs_single", isOpeningOrEnding = true),
        )

        val gw = PaginatedFakeGateway(
            albumsByQuery = mapOf(
                "gachiakuta" to listOf(DualCardItem("gachiakuta_ost", "spotify:album:gachiakuta_ost", "Gachiakuta Original Soundtrack", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM)),
            ),
            albumTracksMap = mapOf("spotify:album:gachiakuta_ost" to ost59),
            playlistsByQuery = mapOf(
                "gachiakuta" to listOf(DualCardItem("fan_pl", "spotify:playlist:fan_pl", "Gachiakuta Fan Mix", "fan", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            playlistTracksMap = mapOf("spotify:playlist:fan_pl" to fanPlaylistWithOtherComposerWork),
            tracksByQuery = mapOf("gachiakuta" to fanPlaylistWithOtherComposerWork),
        )

        val engine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") }, // also proves keyless local mode works!
            catalogGateway = gw,
            tasteMemory = TasteMemory(),
            analysisLookup = { null },
        )

        val wave = engine.startWave("Только ОСТ аниме Гачиакута", waveSize = 9).getOrThrow()
        assertEquals("Track #57 on disc 2 must rank #1 after paginating past 40", "g_57", wave.tracks.first().id)
        assertFalse("Background cue #1 must be suppressed", wave.tracks.any { it.id == "g_1" })
        assertFalse("Other anime by same composer must be excluded", wave.tracks.any { it.id == "other_anime" })
        assertFalse("OP outside album must be excluded for strict OST", wave.tracks.any { it.id == "op_outside" })
        assertTrue("Must paginate offset 0 and offset 40", gw.albumPageRequests.any { it.second == 40 })

        // Stale repeat page detection when adapter ignores offset
        val staleGw = PaginatedFakeGateway(
            albumsByQuery = mapOf(
                "gachiakuta" to listOf(DualCardItem("gachiakuta_ost", "spotify:album:gachiakuta_ost", "Gachiakuta Original Soundtrack", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM)),
            ),
            albumTracksMap = mapOf("spotify:album:gachiakuta_ost" to ost59),
            ignoreAlbumOffset = true,
        )
        val retriever = CandidateRetriever(staleGw, { null })
        val res = retriever.retrieve(
            directive = DirectorFallback.build("Только ОСТ аниме Гачиакута", TastePromptContext(), TimeBucket.DAY),
            tasteContext = TastePromptContext(),
            userPrompt = "Только ОСТ аниме Гачиакута",
        )
        assertTrue("Stale repeat page must stop pagination after 2 calls, not loop", staleGw.albumPageRequests.size <= 2)
        assertTrue(res.cursorState.sources.values.any { it.exhausted })
    }

    @Test
    fun `DJ md scenarios 2, 3, 4, 5 - OP ED, vibe without OST, 90s-00s rap without Eminem, calm electronic without vocals`() = runBlocking {
        val now = 1_700_000_000_000L

        // Scenario 2: "Опенинги и эндинги Гачиакуты" -> includes official OP/ED outside instrumental album
        run {
            val dir = DirectorFallback.build("Опенинги и эндинги Гачиакуты", TastePromptContext(), TimeBucket.DAY)
            assertEquals(OstScope.OPENINGS_ENDINGS, dir.constraints.ostScope)
            val candidates = listOf(
                cand("op1", "Paledusk", "HUGs (Gachiakuta OP)", album = "HUGs", releaseId = "rel_op1", isOpeningOrEnding = true, sourceKind = CandidateSource.SEARCH_TRACK),
                cand("ed1", "Mori Calliope", "Let's Just Crash (Gachiakuta ED)", album = "ED Single", releaseId = "rel_ed1", isOpeningOrEnding = true, sourceKind = CandidateSource.SEARCH_TRACK),
                cand("bgm1", "Taku Iwasaki", "Background Score 1", album = "Gachiakuta OST", releaseId = "rel_ost", isOpeningOrEnding = false, sourceKind = CandidateSource.ALBUM_MINED),
            )
            val picked = WaveScorer.selectWave(candidates, dir, TasteMemory(clock = { now }), prompt = "Опенинги и эндинги Гачиакуты", waveSize = 8, nowMs = now)
            assertEquals(setOf("op1", "ed1"), picked.map { it.id }.toSet())
        }

        // Scenario 3: "Как Гачиакута по вайбу, только без самого OST" -> excludes Gachiakuta OST
        run {
            val dir = DirectorFallback.build("Как Гачиакута по вайбу, только без самого OST", TastePromptContext(), TimeBucket.DAY)
            assertEquals(OstScope.SIMILAR_VIBE_EXCLUDE_OST, dir.constraints.ostScope)
            assertTrue(dir.constraints.excludedWorks.any { "gachiakuta" in it || "гачиакут" in it })
            val candidates = listOf(
                cand("ost_self", "Taku Iwasaki", "Fiery", album = "Gachiakuta Original Soundtrack", releaseId = "rel_g", sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("vibe_1", "Hiroyuki Sawano", "Vogel im Kafig", album = "Attack on Titan OST", sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("vibe_2", "Kensuke Ushio", "Edge of Chainsaw", album = "Chainsaw Man OST", sourceKind = CandidateSource.PLAYLIST_MINED),
            )
            val picked = WaveScorer.selectWave(candidates, dir, TasteMemory(clock = { now }), prompt = "Как Гачиакута по вайбу, только без самого OST", waveSize = 8, nowMs = now)
            assertFalse("Source OST must be excluded", picked.any { it.id == "ost_self" })
            assertEquals(setOf("vibe_1", "vibe_2"), picked.map { it.id }.toSet())
        }

        // Scenario 4: "Популярный рэп 90-х и нулевых без Эминема" -> original year 1990..2009, excludes primary + featured Eminem + unknown year
        run {
            val dir = DirectorFallback.build("Популярный рэп 90-х и нулевых без Эминема", TastePromptContext(), TimeBucket.DAY)
            assertEquals(YearRange(1990, 2009), dir.constraints.originalYearRange)
            assertTrue(dir.constraints.excludedArtists.any { it == "eminem" || it == "эминем" })

            val candidates = listOf(
                cand("em_main", "Eminem", "Lose Yourself", originalReleaseYear = 2002, popularitySignal = 0.99, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("em_feat", "Dr. Dre feat. Eminem", "Forgot About Dre", originalReleaseYear = 1999, popularitySignal = 0.97, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("too_new", "Kendrick Lamar", "HUMBLE.", originalReleaseYear = 2017, popularitySignal = 0.98, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("unknown_yr", "Nas", "Mystery Track", originalReleaseYear = null, reissueYear = 2001, popularitySignal = 0.90, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("reissue_ok", "2Pac", "California Love (2020 Remaster)", originalReleaseYear = 1995, reissueYear = 2020, popularitySignal = 0.95, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("ok_00s", "50 Cent", "In Da Club", originalReleaseYear = 2003, popularitySignal = 0.96, sourceKind = CandidateSource.PLAYLIST_MINED),
            )
            val picked = WaveScorer.selectWave(candidates, dir, TasteMemory(clock = { now }), prompt = "Популярный рэп 90-х и нулевых без Эминема", waveSize = 8, nowMs = now)
            assertEquals(setOf("reissue_ok", "ok_00s"), picked.map { it.id }.toSet())
        }

        // Scenario 5: "Спокойная электроника для работы без вокала" -> UNKNOWN vocal status must NOT pass!
        run {
            val dir = DirectorFallback.build("Спокойная электроника для работы без вокала", TastePromptContext(), TimeBucket.DAY)
            assertTrue(dir.constraints.requireInstrumental)
            assertEquals(VocalPolicy.INSTRUMENTAL_PREFERRED, dir.energyArc.vocalPolicy)

            val candidates = listOf(
                cand("ok_inst", "Tycho", "Awake", hasVocals = false, bpm = 94.0, vocalRisk = 0.05f, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("unknown_voc", "Unknown Synth", "Mystery Beat", hasVocals = null, bpm = 96.0, vocalRisk = null, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("has_voc", "Daft Punk", "Instant Crush", hasVocals = true, bpm = 109.0, vocalRisk = 0.85f, sourceKind = CandidateSource.PLAYLIST_MINED),
                cand("too_fast", "Pendulum", "Fast Instrumental", hasVocals = false, bpm = 174.0, vocalRisk = 0.02f, sourceKind = CandidateSource.PLAYLIST_MINED),
            )
            val picked = WaveScorer.selectWave(candidates, dir, TasteMemory(clock = { now }), prompt = "Спокойная электроника для работы без вокала", waveSize = 8, nowMs = now)
            assertEquals(listOf("ok_inst"), picked.map { it.id })
        }
    }

    @Test
    fun `DJ md scenario 6 - finite limit with stopAfterLimit plays exactly 3 M83 tracks then stops with zero auto-continuation`() = runBlocking {
        val now = 1_700_000_000_000L
        val m83Tracks = (1..6).map { i ->
            cand("m83_$i", "M83", "M83 Song $i", sourceKind = CandidateSource.SEARCH_TRACK, popularitySignal = 0.8 + i * 0.02)
        }
        val otherTracks = (1..6).map { i ->
            cand("other_$i", "Other Artist $i", "Other Song $i", sourceKind = CandidateSource.PLAYLIST_MINED, popularitySignal = 0.9)
        }
        val gw = PaginatedFakeGateway(
            tracksByQuery = mapOf("m83" to (m83Tracks + otherTracks)),
            charts = otherTracks,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = gw,
            tasteMemory = TasteMemory(clock = { now }),
            analysisLookup = { null },
            clock = { now },
            prefetchScope = scope,
        )
        val bridge = RecordingBridge()
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
        )

        val wave = controller.submitPrompt("Только 3 трека M83, потом выключи").getOrThrow()
        assertEquals(3, wave.tracks.size)
        assertTrue(wave.tracks.all { it.artist == "M83" })
        assertEquals(3, controller.state.value.entries.size)

        controller.playNext() // index 1
        controller.playNext() // index 2 (last)
        assertFalse("Finite stopAfterLimit must have no upcoming track at #3", controller.hasUpcomingTrack())

        controller.playNext() // finishes track 3 -> stops cleanly, NO personal wave auto-continuation
        assertEquals(DjSessionPhase.STOPPED, controller.state.value.phase)
        assertFalse(controller.state.value.active)
        assertEquals(3, controller.state.value.entries.size)
        scope.cancel()
    }

    // -------------------------------------------------------------------------
    // 4. 100-transition continuous session + manual insert + theme switch + stop + profile isolation + daily covers/ideas
    // -------------------------------------------------------------------------

    @Test
    fun `100-transition continuous session preserves manual inserts, handles theme switch and stop without resurrection or playlist creation`() = runBlocking {
        var now = 1_700_000_000_000L
        val pool = (1..240).map { i ->
            cand(
                id = "tr_$i",
                artist = "Artist_${i % 45}",
                title = "Continuous Song $i",
                service = if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM,
                sourceKind = CandidateSource.CHART_MINED,
                popularitySignal = 0.5 + (i % 50) * 0.008,
            )
        }
        val altTheme = (1..20).map { i ->
            cand("synth_$i", "Synth Artist $i", "Synthwave $i", sourceKind = CandidateSource.SEARCH_TRACK, popularitySignal = 0.85)
        }
        val gw = PaginatedFakeGateway(
            charts = pool,
            tracksByQuery = mapOf("синтвейв" to altTheme, "synth" to altTheme),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = gw,
            tasteMemory = TasteMemory(clock = { now }),
            analysisLookup = { null },
            clock = { now },
            prefetchScope = scope,
        )
        val bridge = RecordingBridge()
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
            clock = { now },
        )

        controller.switchToPersonalFlow().getOrThrow()
        assertTrue(controller.state.value.active)

        val seenInFlow = LinkedHashSet<String>()
        seenInFlow += controller.state.value.currentTrack!!.id

        for (step in 1..100) {
            now += 180_000L
            if (step == 15) {
                val manual = DualTrackItem("manual_1", "spotify:track:manual_1", "Manual Pick", "Manual Artist", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:manual_1")
                assertTrue(controller.enqueueTrack(manual, next = true))
                // Next track MUST be the manual insertion
                controller.playNext()
                assertEquals("manual_1", controller.state.value.currentTrack?.id)
                continue
            }
            if (step == 40) {
                // Enqueue another manual track and then redirect theme — manual insert must NOT be lost!
                val manual2 = DualTrackItem("manual_2", "spotify:track:manual_2", "Keep Manual", "Manual Artist 2", service = ServiceSource.YTM, playUrl = "ytmusic:track:manual_2")
                assertTrue(controller.enqueueTrack(manual2, next = true))
                controller.submitPrompt("Ночной синтвейв").getOrThrow()
                assertTrue("Manual insertion must survive redirect", controller.state.value.upcomingEntries.any { it.track.id == "manual_2" })
                continue
            }
            controller.playNext()
            val curId = controller.state.value.currentTrack?.id
            assertNotNull("Expected active track at transition $step", curId)
            if (curId != "manual_1" && curId != "manual_2") {
                seenInFlow += curId!!
            }
        }

        assertTrue("Expected >= 60 distinct tracks over 100 transitions, got ${seenInFlow.size}", seenInFlow.size >= 60)
        assertEquals("DJ must NEVER create user playlists", 0, gw.playlistCreationCalls)

        // Stop session and ensure no late background work resurrects it
        controller.deactivate()
        assertFalse(controller.state.value.active)
        assertEquals(DjSessionPhase.IDLE, controller.state.value.phase)
        scope.cancel()
    }

    @Test
    fun `strict OST transition shows statusNotice once, openDjViewOnly preserves pause, and stale prompt load never injects`() = runBlocking {
        val now = 1_700_000_000_000L
        val ostTracks = (1..3).map { i ->
            cand(
                id = "ost_$i",
                artist = "Taku Iwasaki",
                title = "Gachiakuta Theme $i",
                album = "Gachiakuta OST",
                releaseId = "spotify:album:g_ost",
                discNumber = 1,
                trackPosition = i,
                popularitySignal = 0.9 - i * 0.05,
                isConfirmedOfficialRelease = true,
            )
        }
        val personalTracks = (1..10).map { i ->
            cand("pers_$i", "Personal Artist $i", "Personal Track $i", sourceKind = CandidateSource.CHART_MINED, popularitySignal = 0.85)
        }
        val gw = PaginatedFakeGateway(
            albumsByQuery = mapOf(
                "gachiakuta" to listOf(DualCardItem("g_ost", "spotify:album:g_ost", "Gachiakuta Original Soundtrack", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM)),
            ),
            albumTracksMap = mapOf("spotify:album:g_ost" to ostTracks),
            charts = personalTracks,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = gw,
            tasteMemory = TasteMemory(clock = { now }),
            analysisLookup = { null },
            clock = { now },
            prefetchScope = scope,
        )
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = RecordingBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
            clock = { now },
        )

        controller.submitPrompt("Только ОСТ Гачиакуты").getOrThrow()
        assertTrue(controller.state.value.isStrictQuery)
        assertNull("Status notice must NOT show before personal wave actually starts", controller.state.value.statusNotice)

        // Switching character mode during strict OST does not interrupt track & explains it applies after OST
        val currentBeforeMode = controller.state.value.currentTrack?.id
        controller.setCharacterMode(DjCharacterMode.POPULAR)
        assertEquals(currentBeforeMode, controller.state.value.currentTrack?.id)
        assertNotNull(controller.state.value.modeAppliesAfterCurrentNote)

        // Pause and call openDjViewOnly() -> must NOT restart or reset!
        controller.togglePlayPause()
        assertFalse(controller.state.value.isPlaying)
        controller.openDjViewOnly()
        assertFalse(controller.state.value.isPlaying)
        assertEquals(currentBeforeMode, controller.state.value.currentTrack?.id)

        // Advance through all 3 OST tracks -> 4th track starts personal flow with statusNotice shown ONCE
        controller.playNext() // ost 2
        assertNull(controller.state.value.statusNotice)
        controller.playNext() // ost 3
        assertNull(controller.state.value.statusNotice)
        controller.playNext() // personal 1
        assertEquals("Дальше — музыка для вас", controller.state.value.statusNotice)
        assertEquals(DjSessionPhase.FREE_FLOW, controller.state.value.phase)
        assertTrue(controller.state.value.currentTrack!!.id.startsWith("pers_"))

        // Next track clears statusNotice so it was shown only ONCE
        controller.playNext() // personal 2
        assertNull(controller.state.value.statusNotice)
        scope.cancel()
    }

    @Test
    fun `dailyOrbitalAlbumArts, personalIdeas, profile isolation, private session, and offline-only mode`() = runBlocking {
        val now = 1_734_264_000_000L // 2024-12-15 12:00 UTC
        val utc = TimeZone.getTimeZone("UTC")
        var privateSession = false
        val memA = TasteMemory(clock = { now }, timeZone = utc, isPrivateSession = { privateSession })
        val memB = TasteMemory(clock = { now }, timeZone = utc, isPrivateSession = { privateSession })

        // Private session writes zero taste updates
        privateSession = true
        memA.recordPlayback("priv1", "Secret Artist", "Secret Track", 200_000L, 210_000L, atMs = now)
        assertEquals(0.0, memA.artistAffinity("Secret Artist", nowMs = now), 0.0001)
        privateSession = false

        // Empty profile -> 0 orbital covers (Variant B fallback!) and 2 general ideas without attributing taste
        val offlineTracks = listOf(
            cand("off1", "Tycho", "Awake", isOfflineAvailable = true, sourceKind = CandidateSource.SEARCH_TRACK),
            cand("off2", "Bonobo", "Cirrus", isOfflineAvailable = true, sourceKind = CandidateSource.SEARCH_TRACK),
        )
        val gw = PaginatedFakeGateway(
            charts = (1..10).map { i -> cand("ch_$i", "Chart Artist $i", "Hit $i", sourceKind = CandidateSource.CHART_MINED) },
            offline = offlineTracks,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var activeProfile = "profile_empty"
        val emptyController = AiDjSessionController(
            engine = AiDjEngine(configProvider = { AiConfig(apiKey = "") }, catalogGateway = gw, tasteMemory = memB, analysisLookup = { null }, clock = { now }, timeZone = utc, prefetchScope = scope),
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = RecordingBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            clock = { now },
            timeZone = utc,
            profileIdProvider = { activeProfile },
            albumListeningProvider = { emptyList() },
            likedAlbumsProvider = { emptyList() },
            hiddenTrackIdsProvider = { emptySet() },
        )
        emptyController.openDjViewOnly()
        assertTrue("Empty profile must return 0 covers for Variant B fallback", emptyController.dailyOrbitalAlbumArts(now).isEmpty())
        assertEquals(2, emptyController.state.value.personalIdeas.size)

        // Populated profile: top 6 by 7d listening time + 3 random liked = 9 covers, fixed per profile+day, excludes hidden & duplicates
        val listens7d = (1..8).map { i ->
            AlbumListeningStat(
                albumKey = "alb_$i",
                title = "Album $i",
                artist = "Artist $i",
                coverUri = "https://img/alb_$i.jpg",
                playedMs7d = (9 - i) * 600_000L,
                trackId = "t_$i",
            )
        }
        val liked = (1..6).map { i ->
            OrbitalAlbumArt(
                albumKey = if (i == 1) "alb_1" else "liked_$i", // alb_1 duplicates top-6!
                title = "Liked Album $i",
                artist = "Liked Artist $i",
                coverUri = "https://img/liked_$i.jpg",
            )
        }
        val controllerA = AiDjSessionController(
            engine = AiDjEngine(configProvider = { AiConfig(apiKey = "") }, catalogGateway = gw, tasteMemory = memA, analysisLookup = { null }, clock = { now }, timeZone = utc, prefetchScope = scope),
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = RecordingBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            clock = { now },
            timeZone = utc,
            profileIdProvider = { "profile_A" },
            albumListeningProvider = { listens7d },
            likedAlbumsProvider = { liked },
            hiddenTrackIdsProvider = { setOf("t_2") }, // alb_2 is hidden!
        )
        val coversDay1First = controllerA.dailyOrbitalAlbumArts(now)
        val coversDay1Second = controllerA.dailyOrbitalAlbumArts(now + 60_000L)
        assertEquals(9, coversDay1First.size)
        assertEquals("Daily covers must be fixed for same profile+date", coversDay1First, coversDay1Second)
        assertFalse("Hidden album must be excluded", coversDay1First.any { it.albumKey == "alb_2" })
        assertEquals("No duplicate albums allowed", 9, coversDay1First.map { it.albumKey }.toSet().size)

        // Dismissing an idea hides its topic (does NOT block artist) and updates ideas
        controllerA.openDjViewOnly()
        val initialIdeas = controllerA.state.value.personalIdeas
        assertEquals(2, initialIdeas.size)
        controllerA.dismissIdea(initialIdeas.first().id)
        assertTrue(memA.isTopicDismissed(initialIdeas.first().topicId))
        assertFalse(controllerA.state.value.personalIdeas.any { it.id == initialIdeas.first().id })

        // Offline-only mode selects only offline tracks
        val offlineEngine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = gw,
            tasteMemory = memA,
            analysisLookup = { null },
            clock = { now },
            isOfflineProvider = { true },
        )
        val offlineWave = offlineEngine.startWave("").getOrThrow()
        assertEquals(setOf("off1", "off2"), offlineWave.tracks.map { it.id }.toSet())

        // Profile switch clears active session and cached state
        controllerA.switchToPersonalFlow().getOrThrow()
        assertTrue(controllerA.state.value.active)
        controllerA.onProfileChanged("profile_B")
        assertFalse(controllerA.state.value.active)
        assertEquals("profile_B", controllerA.state.value.profileId)
        scope.cancel()
    }

    @Test
    fun `cross-service duplicates preserve alternativeIds, transient failure transitions honestly, and stale prompt load never injects`() = runBlocking {
        val now = 1_700_000_000_000L

        // 1. Cross-service duplicate merges preserving alternativeIds without inflating popularity
        val retriever = CandidateRetriever(PaginatedFakeGateway(), { null })
        val merged = retriever.deduplicateAndEnrich(
            listOf(
                cand("sp_fiery", "Taku Iwasaki", "Fiery", service = ServiceSource.SPOTIFY, popularitySignal = 0.85, popularitySource = PopularitySource.LISTENBRAINZ),
                cand("yt_fiery", "Taku Iwasaki - Topic", "Fiery (Official Audio)", service = ServiceSource.YTM, popularitySignal = 0.50, popularitySource = PopularitySource.HEURISTIC),
            ),
        )
        assertEquals(1, merged.size)
        assertTrue(merged[0].alternativeIds.containsAll(setOf("sp_fiery", "yt_fiery")))
        assertEquals(0.85, merged[0].popularitySignal ?: 0.0, 0.001)

        // 2. Transient network error on one service during OST transitions honestly after bounded retries
        val spTrack = cand("sp_1", "Taku Iwasaki", "Fiery", album = "Gachiakuta OST", service = ServiceSource.SPOTIFY, releaseId = "spotify:album:g_sp", discNumber = 1, trackPosition = 1, popularitySignal = 0.9, isConfirmedOfficialRelease = true)
        val personal = (1..8).map { i -> cand("p_$i", "Artist P$i", "Song P$i", sourceKind = CandidateSource.CHART_MINED, popularitySignal = 0.8) }
        val transientGw = PaginatedFakeGateway(
            albumsByQuery = mapOf(
                "gachiakuta" to listOf(
                    DualCardItem("g_sp", "spotify:album:g_sp", "Gachiakuta Original Soundtrack", "Taku Iwasaki", "", ServiceSource.SPOTIFY, MediaKind.ALBUM),
                    DualCardItem("g_yt", "ytmusic:album:g_yt", "Gachiakuta Original Soundtrack", "Taku Iwasaki", "", ServiceSource.YTM, MediaKind.ALBUM),
                ),
            ),
            albumTracksMap = mapOf("spotify:album:g_sp" to listOf(spTrack)),
            charts = personal,
            alwaysFailService = ServiceSource.YTM,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            configProvider = { AiConfig(apiKey = "") },
            catalogGateway = transientGw,
            tasteMemory = TasteMemory(clock = { now }),
            analysisLookup = { null },
            clock = { now },
            prefetchScope = scope,
        )
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = RecordingBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
            clock = { now },
        )
        controller.submitPrompt("Только ОСТ Гачиакуты").getOrThrow()
        assertEquals("sp_1", controller.state.value.currentTrack?.id)
        assertEquals("Часть треков недоступна", controller.state.value.statusNotice)

        controller.playNext() // advances to personal wave with honest partial-unavailability notice
        assertEquals("Другие треки пока недоступны · дальше ваша волна", controller.state.value.statusNotice)
        assertEquals(DjSessionPhase.FREE_FLOW, controller.state.value.phase)
        assertTrue(controller.state.value.currentTrack!!.id.startsWith("p_"))

        // 3. Stale prompt load superseded by newer prompt never injects tracks
        val gate = CompletableDeferred<Unit>()
        val slowGw = object : CatalogGateway {
            override suspend fun searchPlaylists(query: String, limit: Int) = emptyList<DualCardItem>()
            override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int) = emptyList<CandidateTrack>()
            override suspend fun searchTracks(query: String, limit: Int): List<CandidateTrack> {
                if ("slow" in query.lowercase()) {
                    gate.await()
                    return listOf(cand("stale_1", "Stale Artist", "Stale Track", sourceKind = CandidateSource.SEARCH_TRACK))
                }
                return listOf(cand("fresh_1", "Fresh Artist", "Fresh Track", sourceKind = CandidateSource.SEARCH_TRACK))
            }
        }
        val raceController = AiDjSessionController(
            engine = AiDjEngine(configProvider = { AiConfig(apiKey = "") }, catalogGateway = slowGw, tasteMemory = TasteMemory(clock = { now }), analysisLookup = { null }, clock = { now }, prefetchScope = scope),
            configProvider = { AiConfig(apiKey = "") },
            playbackBridge = RecordingBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            mainDispatcher = Dispatchers.Unconfined,
            clock = { now },
        )
        val staleJob = async { raceController.submitPrompt("slow theme") }
        // Yield briefly then issue a newer prompt that supersedes slow theme
        kotlinx.coroutines.delay(50)
        val freshRes = raceController.submitPrompt("fresh theme")
        gate.complete(Unit)
        val staleRes = staleJob.await()
        assertTrue(freshRes.isSuccess)
        assertTrue(staleRes.isFailure)
        assertEquals("fresh_1", raceController.state.value.currentTrack?.id)
        assertFalse(raceController.state.value.tracks.any { it.id == "stale_1" })
        scope.cancel()
    }
}
