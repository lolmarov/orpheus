package com.music.spotui.ai

import app.myspoti.api.MediaKind
import com.music.spotui.data.repository.DualCardItem
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiDjQueueAndTimingAuditTest {

    private fun ytmTrack(id: String, title: String) = DualTrackItem(
        id = id,
        uri = "ytmusic:track:$id",
        title = title,
        artist = "Artist $id",
        service = ServiceSource.YTM,
        playUrl = "ytmusic:track:$id",
        durationMs = 180_000L,
    )

    private class FakeBridge : AiDjPlaybackBridge {
        var activeYtmQueue: List<String> = emptyList()
        var currentPositionMs: Long = 42_000L
        var playCalls = 0
        var syncCalls = 0

        override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
            playCalls++
            val slice = computeUpcomingYtmSlice(entries, index - 1)
            activeYtmQueue = listOf(entries[index].track.id) + slice.map { it.id }
        }

        override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {
            syncCalls++
            val cur = entries.getOrNull(currentIndex) ?: return
            if (cur.track.service == ServiceSource.YTM) {
                val upcoming = computeUpcomingYtmSlice(entries, currentIndex)
                // Preserves current playing item & position while replacing upcoming items!
                activeYtmQueue = listOf(cur.track.id) + upcoming.map { it.id }
            }
        }

        override fun openPlayerUi() {}
        override fun showMessage(message: String) {}
    }

    @Test
    fun `audit 9 deleting B from YTM series A B C updates upcoming slice to C without interrupting A`() {
        val bridge = FakeBridge()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val controller = AiDjSessionController(
            engine = AiDjEngine(
                llmClient = LlmClient(),
                configProvider = { AiConfig() },
                catalogGateway = object : CatalogGateway {
                    override suspend fun searchPlaylists(query: String, limit: Int) = emptyList<DualCardItem>()
                    override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun searchTracks(query: String, limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>) = emptyList<CandidateTrack>()
                    override suspend fun relatedArtistTracks(artistQuery: String, limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun ytmSupermixTracks(limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun ytmUpNextTracks(videoId: String, limit: Int) = emptyList<CandidateTrack>()
                    override suspend fun readLibrarySnapshot() = LibraryTasteSnapshot()
                },
                tasteMemory = TasteMemory(),
                analysisLookup = { null },
                prefetchScope = scope,
            ),
            configProvider = { AiConfig() },
            playbackBridge = bridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
        )

        val a = ytmTrack("vidA", "Track A")
        val b = ytmTrack("vidB", "Track B")
        val c = ytmTrack("vidC", "Track C")
        assertTrue(controller.startStaticMixSession("YTM Mix", listOf(a, b, c)))
        assertEquals(listOf("vidA", "vidB", "vidC"), bridge.activeYtmQueue)
        assertEquals(1, bridge.playCalls)

        // Delete B while A is playing at 42s -> must NOT restart A (playCalls stays 1) and upcoming must become [C]!
        val bUid = controller.state.value.entries[1].uid
        val removed = controller.removeByUidWithUndo(bUid)!!
        assertEquals(1, bridge.playCalls)
        assertEquals(42_000L, bridge.currentPositionMs)
        assertEquals(listOf("vidA", "vidC"), bridge.activeYtmQueue)
        assertEquals(listOf("vidC"), computeUpcomingYtmSlice(controller.state.value.entries, 0).map { it.id })

        // Natural auto-advance from A now lands on C!
        assertTrue(controller.onLocalAutoAdvanced("vidC"))
        assertEquals("vidC", controller.state.value.currentTrack?.id)

        // Reorder test on fresh [A, B, C] -> move C before B -> [A, C, B]
        assertTrue(controller.startStaticMixSession("YTM Mix 2", listOf(a, b, c)))
        val bUid2 = controller.state.value.entries[1].uid
        val cUid2 = controller.state.value.entries[2].uid
        assertTrue(controller.reorderByUid(fromUid = cUid2, targetUid = bUid2, after = false))
        assertEquals(listOf("vidA", "vidC", "vidB"), bridge.activeYtmQueue)
        // Undo/restore works too
        assertTrue(controller.removeByUid(cUid2))
        assertEquals(listOf("vidA", "vidB"), bridge.activeYtmQueue)
        assertTrue(controller.restoreEntry(removed))
        scope.cancel()
    }

    @Test
    fun `audit 10 firstAudioMs measures confirmed audible output separately from command dispatch and handles delay error cancel`() = runBlocking {
        var monoMs = 1_000L
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        fun newController(prefix: String): AiDjSessionController {
        val memory = TasteMemory(clock = { 1_700_000_000_000L })
        val tracks = (1..8).map { i ->
            CandidateTrack(
                id = "${prefix}_$i",
                uri = "ytmusic:track:${prefix}_$i",
                title = "Track $prefix $i",
                artist = "Artist $prefix $i",
                service = ServiceSource.YTM,
                playUrl = "ytmusic:track:${prefix}_$i",
                sourceKind = CandidateSource.PLAYLIST_MINED,
                popularityScore = 0.9,
            )
        }
        val engine = AiDjEngine(
            llmClient = object : LlmClient() {
                override suspend fun chatCompletionJson(config: AiConfig, systemPrompt: String, userPrompt: String) =
                    Result.success("""{"intentMode":"OPEN_FLOW","tasteBlend":0.5,"popularityTier":"MAINSTREAM_HITS","energyArc":{"bpmMin":90,"bpmMax":165,"vocalPolicy":"ANY","dynamicsCurve":"WAVE_PEAKS"},"retrievalQueries":["flow"],"anchorPicks":[],"djLine":"Flow"}""")
            },
            configProvider = { AiConfig(provider = AiProvider.DEEPSEEK, baseUrl = "https://api.deepseek.com/v1", apiKey = "k", modelId = "m") },
            catalogGateway = object : CatalogGateway {
                override suspend fun searchPlaylists(query: String, limit: Int) =
                    listOf(DualCardItem("p1", "ytmusic:playlist:p1", "Flow", "", "", ServiceSource.YTM, MediaKind.PLAYLIST))
                override suspend fun playlistTracks(playlistUri: String, service: ServiceSource, limit: Int) = tracks
                override suspend fun searchTracks(query: String, limit: Int) = emptyList<CandidateTrack>()
                override suspend fun recommendedForPlaylist(playlistUri: String, limit: Int, skipTrackUris: List<String>) = emptyList<CandidateTrack>()
                override suspend fun relatedArtistTracks(artistQuery: String, limit: Int) = emptyList<CandidateTrack>()
                override suspend fun trackRadio(trackUri: String, service: ServiceSource, limit: Int) = emptyList<CandidateTrack>()
                override suspend fun ytmSupermixTracks(limit: Int) = emptyList<CandidateTrack>()
                override suspend fun ytmUpNextTracks(videoId: String, limit: Int) = emptyList<CandidateTrack>()
                override suspend fun readLibrarySnapshot() = LibraryTasteSnapshot()
            },
            tasteMemory = memory,
            analysisLookup = { null },
            clock = { 1_700_000_000_000L },
            prefetchScope = scope,
        )
        val timingBridge = object : AiDjPlaybackBridge {
            override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
                monoMs += 200L
            }
            override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {}
            override fun openPlayerUi() {}
            override fun showMessage(message: String) {}
        }
        return AiDjSessionController(
            engine = engine,
            configProvider = { AiConfig(provider = AiProvider.DEEPSEEK, baseUrl = "https://api.deepseek.com/v1", apiKey = "k", modelId = "m") },
            playbackBridge = timingBridge,
            scope = scope,
            ioDispatcher = Dispatchers.Unconfined,
            mainDispatcher = Dispatchers.Unconfined,
            monotonicClockMs = { monoMs },
            waveSize = 8,
        )
        }
        val controller = newController("a")

        // 1. Command dispatched at t=1200 -> dispatchMs=200, firstAudioMs is STILL null until audible output confirmed!
        controller.startOpenFlowSession().getOrThrow()
        assertEquals(200L, controller.lastStartupTiming()?.dispatchMs)
        assertNull(controller.lastStartupTiming()?.firstAudioMs)

        // 2. Audible output confirmed 750ms later at t=1950 -> firstAudioMs = 950ms (NOT 200ms!).
        monoMs = 1_950L
        val firstTrackId = controller.state.value.currentTrack!!.id
        assertTrue(controller.onPlaybackOutputConfirmed(firstTrackId, ServiceSource.YTM))
        assertEquals(950L, controller.lastStartupTiming()?.firstAudioMs)

        // 3. Duplicate audible callback does not overwrite firstAudioMs.
        monoMs = 3_000L
        controller.onPlaybackOutputConfirmed(firstTrackId, ServiceSource.YTM)
        assertEquals(950L, controller.lastStartupTiming()?.firstAudioMs)

        // 4. Error before audible output clears pending timing without recording fake firstAudioMs.
        monoMs = 4_000L
        val failing = newController("b")
        failing.startOpenFlowSession().getOrThrow()
        assertNull(failing.lastStartupTiming()?.firstAudioMs)
        failing.onPlaybackStartFailed(failing.state.value.currentTrack!!.id, ServiceSource.YTM)
        assertFalse(failing.onPlaybackOutputConfirmed(failing.state.value.currentTrack!!.id, ServiceSource.YTM))
        assertNull(failing.lastStartupTiming()?.firstAudioMs)

        // 5. Cancel/deactivate before audible output never records fake firstAudioMs.
        monoMs = 5_000L
        val cancelled = newController("c")
        cancelled.startOpenFlowSession().getOrThrow()
        val cancelledId = cancelled.state.value.currentTrack!!.id
        cancelled.deactivate()
        assertFalse(cancelled.onPlaybackOutputConfirmed(cancelledId, ServiceSource.YTM))
        assertNull(cancelled.lastStartupTiming()?.firstAudioMs)

        scope.cancel()
    }
}
