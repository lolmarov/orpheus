package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.AlbumsModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AiDjSessionManagerTest {

    private class FakeLlmClient(
        private val responder: (callIndex: Int, systemPrompt: String, userPrompt: String) -> Result<String>,
    ) : LlmClient() {
        val calls = AtomicInteger(0)

        override suspend fun chatCompletionJson(
            config: AiConfig,
            systemPrompt: String,
            userPrompt: String,
        ): Result<String> {
            val idx = calls.incrementAndGet()
            return responder(idx, systemPrompt, userPrompt)
        }
    }

    private class FakeCatalogGateway(
        private val playlistsByQuery: Map<String, List<DualCardItem>> = emptyMap(),
        private val tracksByPlaylist: Map<String, List<CandidateTrack>> = emptyMap(),
    ) : CatalogGateway {
        var playlistCreationAttempted = false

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

    private class RecordingPlaybackBridge : AiDjPlaybackBridge {
        val playedTracks = mutableListOf<Pair<Int, String>>()
        val syncedSizes = mutableListOf<Int>()
        var openPlayerCount = 0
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
    }

    private fun cand(
        id: String,
        artist: String,
        title: String,
        service: ServiceSource = if (id.hashCode() % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM,
    ) = CandidateTrack(
        id = id,
        uri = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        title = title,
        artist = artist,
        service = service,
        playUrl = if (service == ServiceSource.SPOTIFY) "spotify:track:$id" else "ytmusic:track:$id",
        sourceKind = CandidateSource.PLAYLIST_MINED,
        popularityScore = 0.88,
    )

    private val configuredAi = AiConfig(
        provider = AiProvider.DEEPSEEK,
        baseUrl = "https://api.deepseek.com/v1",
        apiKey = "sk-live-test",
        modelId = "deepseek-chat",
    )

    private fun buildFixture(
        nowMs: Long = 1_700_000_000_000L,
        config: AiConfig = configuredAi,
    ): Triple<AiDjSessionController, RecordingPlaybackBridge, FakeLlmClient> {
        val memory = TasteMemory(clock = { nowMs })
        memory.syncLibrarySnapshot(
            LibraryTasteSnapshot(
                spotifyLikedTracks = listOf(
                    TasteSeedTrack("lib1", "spotify:track:lib1", "Unravel", "TK", genreHints = listOf("anime")),
                    TasteSeedTrack("lib2", "spotify:track:lib2", "Nightcall", "Kavinsky", genreHints = listOf("synthwave")),
                    TasteSeedTrack("lib3", "spotify:track:lib3", "Feather", "Nujabes", genreHints = listOf("lofi")),
                    TasteSeedTrack("lib4", "spotify:track:lib4", "Borderline", "Tame Impala", genreHints = listOf("indie")),
                ),
            ),
            atMs = nowMs,
        )

        val llm = FakeLlmClient { idx, _, usr ->
            val promptLine = usr.lineSequence()
                .firstOrNull { it.startsWith("Запрос") }
                ?.lowercase()
                .orEmpty()
            val isAnime = "аниме" in promptLine
            val isDrive = "драйв" in promptLine
            val queryKey = when {
                isAnime -> "anime wave"
                isDrive -> "drive wave"
                else -> "flow wave $idx"
            }
            val djLine = when {
                isAnime -> "Отобрал главные аниме-ОСТы из Spotify и YT Music."
                isDrive -> "Переключаю поток на высокий темп и плотный драйв."
                else -> "Живая волна #$idx под твоё настроение."
            }
            Result.success(
                """
                {
                  "intentMode": "${if (isAnime || isDrive) "EXPLICIT_THEME" else "OPEN_FLOW"}",
                  "tasteBlend": ${if (isAnime) 0.15 else 0.80},
                  "popularityTier": "MAINSTREAM_HITS",
                  "energyArc": { "bpmMin": 90, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                  "retrievalQueries": ["$queryKey"],
                  "anchorPicks": [{ "artist": "Anchor $idx", "title": "Seed $idx" }],
                  "djLine": "$djLine"
                }
                """.trimIndent(),
            )
        }

        val w1 = (1..8).map { i -> cand("w1_$i", "Artist A$i", "Flow One $i", if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM) }
        val w2 = (1..8).map { i -> cand("w2_$i", "Artist B$i", "Flow Two $i", if (i % 2 == 0) ServiceSource.YTM else ServiceSource.SPOTIFY) }
        val anime = (1..8).map { i -> cand("an_$i", "Anime Artist $i", "Opening $i", if (i % 2 == 0) ServiceSource.SPOTIFY else ServiceSource.YTM) }
        val drive = (1..8).map { i -> cand("dr_$i", "Drive Artist $i", "Turbo $i", if (i % 2 == 0) ServiceSource.YTM else ServiceSource.SPOTIFY) }

        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "flow wave 1" to listOf(DualCardItem("p1", "spotify:playlist:p1", "Flow 1", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "flow wave 2" to listOf(DualCardItem("p2", "ytmusic:playlist:p2", "Flow 2", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
                "flow wave 3" to listOf(DualCardItem("p3", "spotify:playlist:p3", "Flow 3", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "anime wave" to listOf(DualCardItem("pa", "spotify:playlist:pa", "Anime", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
                "drive wave" to listOf(DualCardItem("pd", "ytmusic:playlist:pd", "Drive", "", "", ServiceSource.YTM, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf(
                "spotify:playlist:p1" to w1,
                "ytmusic:playlist:p2" to w2,
                "spotify:playlist:p3" to drive,
                "spotify:playlist:pa" to anime,
                "ytmusic:playlist:pd" to drive,
            ),
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { config },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { nowMs },
            prefetchScope = scope,
        )
        val bridge = RecordingPlaybackBridge()
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { config },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
        )
        return Triple(controller, bridge, llm)
    }

    @Test
    fun `unconfigured AI API runs keyless local session with zero LLM calls`() = runBlocking {
        val (controller, bridge, llm) = buildFixture(config = AiConfig(provider = AiProvider.DEEPSEEK, apiKey = ""))
        val wave = controller.startPromptSession("anime wave").getOrThrow()
        assertEquals(0, llm.calls.get())
        assertTrue(wave.usedKeylessLocal)
        assertTrue(controller.state.value.active)
        assertEquals("ЛОКАЛЬНО", controller.state.value.providerLabel)
        assertEquals(1, bridge.openPlayerCount)
    }

    @Test
    fun `startPromptSession and startOpenFlowSession emit ephemeral mixed wave and open player`() = runBlocking {
        val (controller, bridge, _) = buildFixture()
        val wave = controller.startPromptSession("ОСТ популярный из аниме").getOrThrow()

        assertEquals(8, wave.tracks.size)
        val st = controller.state.value
        assertTrue(st.active)
        assertEquals("DEEPSEEK", st.providerLabel)
        assertEquals(0, st.currentIndex)
        assertEquals(8, st.entries.size)
        assertTrue(st.tracks.any { it.service == ServiceSource.SPOTIFY })
        assertTrue(st.tracks.any { it.service == ServiceSource.YTM })
        assertEquals(1, bridge.openPlayerCount)
        assertEquals(0 to st.tracks.first().id, bridge.playedTracks.first())

        val openWave = controller.startOpenFlowSession().getOrThrow()
        assertEquals(8, openWave.tracks.size)
        assertTrue(controller.state.value.active)
        assertEquals(2, bridge.openPlayerCount)
    }

    @Test
    fun `prefetch triggers at 2 tracks remaining and seamlessly appends wave 2 without duplicates`() = runBlocking {
        val (controller, _, llm) = buildFixture()
        controller.startOpenFlowSession().getOrThrow()
        assertEquals(1, llm.calls.get())
        assertEquals(8, controller.state.value.entries.size)

        // Advance to index 4 (3 remaining in wave 1) -> no prefetch yet
        repeat(4) { controller.playNext() }
        assertEquals(4, controller.state.value.currentIndex)
        assertEquals(3, controller.state.value.remainingInCurrentWave)
        assertEquals(8, controller.state.value.entries.size)
        assertEquals(1, llm.calls.get())

        // Advance to index 5 (2 remaining in wave 1) -> prefetch triggers and appends wave 2!
        controller.playNext()
        val afterPrefetch = controller.state.value
        assertEquals(5, afterPrefetch.currentIndex)
        assertEquals(2, afterPrefetch.remainingInCurrentWave)
        assertEquals(16, afterPrefetch.entries.size)
        assertEquals("Живая волна #1 под твоё настроение.", afterPrefetch.djLine)

        // Advancing through end of wave 1 into wave 2 (index 8) seamlessly updates djLine
        repeat(3) { controller.playNext() }
        val inWave2 = controller.state.value
        assertEquals(8, inWave2.currentIndex)
        assertEquals(2, inWave2.entries[8].waveNumber)
        assertEquals("Живая волна #2 под твоё настроение.", inWave2.djLine)
    }

    @Test
    fun `shiftWave rotates TasteIsland and redirectSession rebuilds remaining queue`() = runBlocking {
        val (controller, bridge, _) = buildFixture()
        controller.startOpenFlowSession().getOrThrow()
        val firstWaveFirstId = controller.state.value.currentTrack!!.id
        val firstDjLine = controller.state.value.djLine

        val shifted = controller.shiftWave().getOrThrow()
        val afterShift = controller.state.value
        assertEquals(1, afterShift.islandRotationIndex)
        assertEquals(2, afterShift.waveNumber)
        assertNotEquals(firstDjLine, afterShift.djLine)
        assertNotEquals(firstWaveFirstId, afterShift.currentTrack!!.id)
        assertEquals(shifted.tracks.first().id, afterShift.currentTrack!!.id)
        assertTrue(bridge.messages.any { "переключил волну" in it })

        val redirected = controller.redirectSession("Драйв музыка").getOrThrow()
        val afterRedirect = controller.state.value
        assertEquals("Драйв музыка", afterRedirect.prompt)
        assertEquals(redirected.tracks.first().id, afterRedirect.currentTrack!!.id)
        assertTrue(afterRedirect.djLine.contains("драйв", ignoreCase = true))
        assertTrue(bridge.messages.any { "перестроил поток" in it })
    }

    @Test
    fun `queue operations skip remove reorder and clear work across unified wave`() = runBlocking {
        val (controller, _, _) = buildFixture()
        controller.startPromptSession("ОСТ популярный из аниме").getOrThrow()

        val initialUids = controller.state.value.entries.map { it.uid }
        assertTrue(controller.removeByUid(initialUids[2]))
        assertEquals(7, controller.state.value.entries.size)

        assertTrue(controller.reorderByUid(initialUids[3], initialUids[1], after = false))
        assertEquals(initialUids[3], controller.state.value.entries[1].uid)

        assertTrue(controller.skipToUid(initialUids[4]))
        assertEquals(initialUids[4], controller.state.value.currentEntry?.uid)

        controller.clearUpcoming()
        val curIdx = controller.state.value.currentIndex
        assertEquals(curIdx + 1, controller.state.value.entries.size)

        controller.deactivate()
        assertFalse(controller.state.value.active)
    }

    @Test
    fun `static mix session enqueue and remove with undo restore original position`() = runBlocking {
        val (controller, bridge, llm) = buildFixture()
        val t1 = DualTrackItem(id = "sp1", uri = "spotify:track:sp1", title = "One", artist = "A", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp1")
        val t2 = DualTrackItem(id = "yt2", uri = "ytmusic:track:yt2", title = "Two", artist = "B", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt2")
        val t3 = DualTrackItem(id = "sp3", uri = "spotify:track:sp3", title = "Three", artist = "C", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp3")

        assertTrue(controller.startStaticMixSession("Общий микс любимых", listOf(t1, t2)))
        assertTrue(controller.state.value.active)
        assertTrue(controller.state.value.isStaticMix)
        assertEquals(0, llm.calls.get())
        assertEquals(1, bridge.openPlayerCount)

        assertTrue(controller.enqueueTrack(t3, next = true))
        assertEquals(listOf("sp1", "sp3", "yt2"), controller.state.value.tracks.map { it.id })

        val removed = controller.removeByUidWithUndo(controller.state.value.entries[1].uid)!!
        assertEquals(listOf("sp1", "yt2"), controller.state.value.tracks.map { it.id })

        assertTrue(controller.restoreEntry(removed))
        assertEquals(listOf("sp1", "sp3", "yt2"), controller.state.value.tracks.map { it.id })
    }

    @Test
    fun `hasUpcomingTrack distinguishes static mix end from dynamic AI DJ wave`() = runBlocking {
        val (controller, _, _) = buildFixture()
        val t1 = DualTrackItem(id = "sp1", uri = "spotify:track:sp1", title = "One", artist = "A", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp1")
        val t2 = DualTrackItem(id = "yt2", uri = "ytmusic:track:yt2", title = "Two", artist = "B", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt2")

        assertTrue(controller.startStaticMixSession("Mix", listOf(t1, t2)))
        assertTrue(controller.hasUpcomingTrack())
        controller.playNext()
        assertEquals(1, controller.state.value.currentIndex)
        assertFalse(controller.hasUpcomingTrack())

        controller.startOpenFlowSession().getOrThrow()
        assertTrue(controller.hasUpcomingTrack())
    }

    @Test
    fun `shiftWave resets shifting flag even when LLM throws CancellationException`() = runBlocking {
        val memory = TasteMemory(clock = { 1_700_000_000_000L })
        var cancelNext = false
        val llm = FakeLlmClient { _, _, _ ->
            if (cancelNext) throw CancellationException("cancelled mid-shift")
            Result.success(
                """
                {
                  "intentMode": "OPEN_FLOW",
                  "tasteBlend": 0.5,
                  "popularityTier": "MAINSTREAM_HITS",
                  "energyArc": { "bpmMin": 90, "bpmMax": 165, "vocalPolicy": "ANY", "dynamicsCurve": "WAVE_PEAKS" },
                  "retrievalQueries": ["flow wave 1"],
                  "anchorPicks": [],
                  "djLine": "Wave 1"
                }
                """.trimIndent(),
            )
        }
        val tracks = (1..8).map { i -> cand("c_$i", "Artist $i", "Track $i", ServiceSource.SPOTIFY) }
        val gateway = FakeCatalogGateway(
            playlistsByQuery = mapOf(
                "flow wave 1" to listOf(DualCardItem("p1", "spotify:playlist:p1", "Flow 1", "", "", ServiceSource.SPOTIFY, MediaKind.PLAYLIST)),
            ),
            tracksByPlaylist = mapOf("spotify:playlist:p1" to tracks),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val engine = AiDjEngine(
            llmClient = llm,
            configProvider = { configuredAi },
            catalogGateway = gateway,
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { 1_700_000_000_000L },
            prefetchScope = scope,
        )
        val controller = AiDjSessionController(
            engine = engine,
            configProvider = { configuredAi },
            playbackBridge = RecordingPlaybackBridge(),
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            waveSize = 8,
        )
        controller.startOpenFlowSession().getOrThrow()
        cancelNext = true
        try {
            controller.shiftWave()
        } catch (_: CancellationException) {
        }
        assertFalse(controller.state.value.shifting)
        scope.cancel()
    }

    @Test
    fun `defaultLikedAlbums reads cached Spotify and library albums cleanly without duplicates`() {
        val prevAlbums = Api.HomeCache.albums
        val prevRoot = Api.HomeCache.libraryRoot
        val prevLib = Api.HomeCache.library
        val prevLiked = Api.LikedCache.tracks
        try {
            Api.HomeCache.albums = listOf(
                AlbumsModel(1, "Daft Punk", "https://img/ram.jpg", "Random Access Memories", "2013", "album", "alb_ram"),
            )
            Api.HomeCache.libraryRoot = listOf(
                LibraryEntry("alb_ram", "Random Access Memories", "Альбом", "https://img/ram.jpg", isPlaylist = false, artists = "Daft Punk"),
                LibraryEntry("pl_1", "My Playlist", "Плейлист", "https://img/pl.jpg", isPlaylist = true, artists = ""),
                LibraryEntry("alb_huwd", "Hurry Up, We're Dreaming", "Альбом", "https://img/huwd.jpg", isPlaylist = false, artists = "M83"),
            )
            Api.LikedCache.tracks = listOf(
                SongsModel(10, "Nightcall", "OutRun", "Kavinsky", "https://img/outrun.jpg", "spotify:track:t10", spotifyTrackId = "t10"),
            )

            val albums = AiDjSessionController.defaultLikedAlbums()
            assertTrue(albums.any { it.title == "Random Access Memories" && it.artist == "Daft Punk" })
            assertTrue(albums.any { it.title == "Hurry Up, We're Dreaming" && it.artist == "M83" })
            assertTrue(albums.any { it.title == "OutRun" && it.artist == "Kavinsky" })
            assertFalse(albums.any { it.title == "My Playlist" })
            assertEquals(1, albums.count { it.title == "Random Access Memories" })
        } finally {
            Api.HomeCache.albums = prevAlbums
            Api.HomeCache.libraryRoot = prevRoot
            Api.HomeCache.library = prevLib
            Api.LikedCache.tracks = prevLiked
        }
    }

    @Test
    fun `onEarlyManualSkip rotates islandRotationIndex after two early skips in free flow`() = runBlocking {
        val (controller, _, _) = buildFixture()
        controller.startOpenFlowSession().getOrThrow()
        assertEquals(0, controller.state.value.islandRotationIndex)

        controller.onEarlyManualSkip()
        assertEquals(0, controller.state.value.islandRotationIndex)

        controller.onEarlyManualSkip()
        assertEquals(1, controller.state.value.islandRotationIndex)
    }

    @Test
    fun `early skip streak resets after natural auto-advance or track end callbacks`() = runBlocking {
        val (controller, _, _) = buildFixture()
        controller.startOpenFlowSession().getOrThrow()
        assertEquals(0, controller.state.value.islandRotationIndex)

        // First early skip
        controller.onEarlyManualSkip()
        assertEquals(0, controller.state.value.islandRotationIndex)

        // Track completes naturally via auto-advance -> must reset consecutive early skip streak!
        val nextTrackId = controller.state.value.entries[1].track.id
        assertTrue(controller.onLocalAutoAdvanced(nextTrackId))

        // Another single early skip must NOT rotate island (streak should be 1, not 2!)
        controller.onEarlyManualSkip()
        assertEquals("Streak must reset on natural track completion", 0, controller.state.value.islandRotationIndex)

        // Slice end also resets streak
        assertTrue(controller.onLocalSliceEnded())
        controller.onEarlyManualSkip()
        assertEquals("Streak must reset on slice end", 0, controller.state.value.islandRotationIndex)

        // Manual non-early skip (>=15s) calls resetEarlySkipStreak()
        controller.resetEarlySkipStreak()
        controller.onEarlyManualSkip()
        assertEquals("Explicit resetEarlySkipStreak must reset streak", 0, controller.state.value.islandRotationIndex)
        controller.onEarlyManualSkip()
        assertEquals("Two consecutive early skips without reset still rotate island", 1, controller.state.value.islandRotationIndex)
    }
}
