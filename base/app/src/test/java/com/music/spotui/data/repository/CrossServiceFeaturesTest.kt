package com.music.spotui.data.repository

import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.di.SleepTimerAction
import com.music.spotui.di.SleepTimerFormat
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CrossServiceFeaturesTest {

    @Test
    fun crossServiceSearchBridgeConsumesOnceAndTracksPreference() {
        CrossServiceSearchBridge.resetForTests()
        val id = CrossServiceSearchBridge.requestSearch("  Nujabes Feather  ", ServiceSource.YTM)
        assertTrue(id != null && id > 0L)
        assertEquals(id, CrossServiceSearchBridge.pendingRevision.value)
        assertEquals(id, CrossServiceSearchBridge.peekPendingSearchId())
        assertTrue(CrossServiceSearchBridge.hasPendingSearch())
        assertEquals(ServiceSource.YTM, CrossServiceSearchBridge.preferredServiceForSession)

        // Wrong ID must NOT consume the pending request
        assertNull(CrossServiceSearchBridge.consumePendingSearchIf(id!! + 99L))
        assertTrue(CrossServiceSearchBridge.hasPendingSearch())

        val consumed = CrossServiceSearchBridge.consumePendingSearch()
        assertEquals(CrossServiceSearchBridge.CrossSearchRequest("Nujabes Feather", ServiceSource.YTM, id = id), consumed)
        assertEquals(id, CrossServiceSearchBridge.lastConsumedRequestId)
        assertFalse(CrossServiceSearchBridge.hasPendingSearch())
        assertNull(CrossServiceSearchBridge.consumePendingSearch())
    }

    @Test
    fun crossServiceSearchBridgeGeneratesDistinctIdsAndSingleShotConsumeIf() {
        CrossServiceSearchBridge.resetForTests()
        val id1 = CrossServiceSearchBridge.requestSearch("DEMON'S SHOT", ServiceSource.SPOTIFY)!!
        val id2 = CrossServiceSearchBridge.requestSearch("DEMON'S SHOT", ServiceSource.YTM)!!
        assertTrue(id2 > id1)

        // Stale consumer with id1 cannot steal id2's request
        assertNull(CrossServiceSearchBridge.consumePendingSearchIf(id1))
        val consumed = CrossServiceSearchBridge.consumePendingSearchIf(id2)
        assertEquals(ServiceSource.YTM, consumed?.preferredService)
        assertEquals(id2, consumed?.id)
        // Re-consuming id2 returns null
        assertNull(CrossServiceSearchBridge.consumePendingSearchIf(id2))
        assertNull(CrossServiceSearchBridge.consumePendingSearch())
        assertNull(CrossServiceSearchBridge.requestSearch("   ", ServiceSource.SPOTIFY))
    }

    @Test
    fun crossServicePreferenceIsOneShotAndDoesNotKeepSpotifyInHub() {
        CrossServiceSearchBridge.clearPreference()
        CrossServiceSearchBridge.requestSearch("Nujabes Feather", ServiceSource.SPOTIFY)
        assertEquals(ServiceSource.SPOTIFY, CrossServiceSearchBridge.preferredServiceForSession)

        val consumed = CrossServiceSearchBridge.consumePendingSearch()
        assertEquals("Nujabes Feather", consumed?.query)
        assertNull(CrossServiceSearchBridge.preferredServiceForSession)
        assertEquals(ServiceSource.SPOTIFY, CrossServiceSearchBridge.takePreferredServiceForSearch())
        assertNull(CrossServiceSearchBridge.takePreferredServiceForSearch())

        val scope = com.music.spotui.ui.viewmodel.SearchViewModel.resolveDualScope(
            mode = com.music.spotui.data.preferences.AppMode.HUB,
            hubFilter = com.music.spotui.ui.screens.HubSearchFilter.ALL,
            spotifyConnected = false,
            ytmConnected = false,
            preferred = CrossServiceSearchBridge.peekPreferredServiceForSearch(),
        )
        assertFalse(scope.includeSpotify)
    }

    @Test
    fun combinedLikedMixInterleavesAndDeduplicatesAcrossServices() {
        val sp = listOf(
            DualTrackItem(id = "sp1", uri = "spotify:track:sp1", title = "Numb", artist = "Linkin Park", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp1"),
            DualTrackItem(id = "sp2", uri = "spotify:track:sp2", title = "Starlight", artist = "Muse", service = ServiceSource.SPOTIFY, playUrl = "spotify:track:sp2"),
        )
        val yt = listOf(
            DualTrackItem(id = "yt1", uri = "ytmusic:track:yt1", title = "Numb (Official Video)", artist = "Linkin Park - Topic", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt1"),
            DualTrackItem(id = "yt2", uri = "ytmusic:track:yt2", title = "Genesis", artist = "Justice", service = ServiceSource.YTM, playUrl = "ytmusic:track:yt2"),
        )

        val mix = CombinedLikedMixBuilder.build(sp, yt, random = Random(42))
        // "Numb" is deduplicated across Spotify & YTM -> 3 distinct tracks interleaved
        assertEquals(3, mix.size)
        assertEquals(1, mix.count { it.title.startsWith("Numb") })
        assertTrue(mix.any { it.service == ServiceSource.SPOTIFY })
        assertTrue(mix.any { it.service == ServiceSource.YTM })
    }

    @Test
    fun playlistTransferEnginePreservesOrderFiltersSlopAndReportsProgress() = runBlocking {
        val sources = listOf(
            MatchableTrack("1", "Feather", "Nujabes", durationMs = 175_000L),
            MatchableTrack("2", "Unknown Track", "Nobody", durationMs = 200_000L),
            MatchableTrack("3", "Time", "Hans Zimmer", durationMs = 275_000L),
        )
        val progressEvents = mutableListOf<PlaylistTransferProgress>()
        var createdTitle = ""
        var createdIds = emptyList<String>()

        val result = PlaylistTransferEngine.transfer(
            tracks = sources,
            targetTitle = "My Chill Mix",
            searchTarget = { query ->
                when {
                    "Feather" in query -> listOf(
                        MatchableTrack("bad1", "Feather (Nightcore)", "Nujabes", durationMs = 175_000L),
                        MatchableTrack("yt_feather", "Feather (Official Audio)", "Nujabes - Topic", durationMs = 176_000L),
                    )
                    "Time" in query -> listOf(
                        MatchableTrack("yt_time", "Time", "Hans Zimmer", durationMs = 274_000L),
                    )
                    else -> emptyList()
                }
            },
            createAndPopulate = { title, ids ->
                createdTitle = title
                createdIds = ids
                "ytmusic:playlist:PL999"
            },
            onProgress = { progressEvents += it },
        )

        assertEquals("My Chill Mix", createdTitle)
        assertEquals(listOf("yt_feather", "yt_time"), createdIds)
        assertEquals("ytmusic:playlist:PL999", result.createdUri)
        assertEquals(3, result.totalCount)
        assertEquals(2, result.matchedCount)
        assertEquals(listOf("Unknown Track"), result.unmatchedTitles)
        assertEquals(3, progressEvents.size)
        assertEquals(3, progressEvents.maxOf { it.processed })
    }

    @Test
    fun sleepTimerFormatOutputsMinutesSecondsAndEndOfTrack() {
        val now = 1_000_000L
        assertNull(SleepTimerFormat.formatChipLabel(null, now))
        assertEquals("до конца", SleepTimerFormat.formatChipLabel(-1L, now))
        assertEquals("14м", SleepTimerFormat.formatChipLabel(now + 14 * 60_000L + 25_000L, now))
        assertEquals("45с", SleepTimerFormat.formatChipLabel(now + 44_200L, now))
        assertEquals("0с", SleepTimerFormat.formatChipLabel(now - 500L, now))
    }

    @Test
    fun sleepTimerEvaluateHandlesDeepSleepOverrunEarlyWakeAndActiveFade() {
        val now = 1_000_000L
        val fadeWindow = 10_000L
        assertEquals(SleepTimerAction.None, SleepTimerFormat.evaluate(null, now, fadeWindow, fadeActive = false))
        assertEquals(SleepTimerAction.None, SleepTimerFormat.evaluate(-1L, now, fadeWindow, fadeActive = false))
        // Deep sleep woke up after deadline -> immediate pause
        assertEquals(SleepTimerAction.PauseNow, SleepTimerFormat.evaluate(now - 2_000L, now, fadeWindow, fadeActive = false))
        assertEquals(SleepTimerAction.None, SleepTimerFormat.evaluate(now - 2_000L, now, fadeWindow, fadeActive = true))
        // Within fade window -> fade for remaining time
        assertEquals(SleepTimerAction.FadeNow(4_000L), SleepTimerFormat.evaluate(now + 4_000L, now, fadeWindow, fadeActive = false))
        assertEquals(SleepTimerAction.None, SleepTimerFormat.evaluate(now + 4_000L, now, fadeWindow, fadeActive = true))
        // Before fade window -> reschedule
        assertEquals(
            SleepTimerAction.Reschedule(fadeDelayMs = 20_000L, endDelayMs = 30_000L),
            SleepTimerFormat.evaluate(now + 30_000L, now, fadeWindow, fadeActive = false),
        )
    }

    @Test
    fun offlineStoreSnapshotTracksReturnsDetachedListUnderLock() {
        val previous = OfflineStore.tracks.toMap()
        try {
            OfflineStore.tracks.clear()
            OfflineStore.tracks["sp1"] = OfflineTrack(
                trackId = "sp1",
                title = "Song 1",
                artist = "Artist 1",
                album = "",
                albumId = "",
                durationMs = 120_000L,
                coverUrl = "",
                file = "sp1.flac",
                cover = "",
                source = "Qobuz",
                verified = true,
                bytes = 1024L,
                addedAt = 1L,
            )
            val snap = OfflineStore.snapshotTracks()
            OfflineStore.tracks["sp2"] = OfflineStore.tracks["sp1"]!!.copy(trackId = "sp2", title = "Song 2")
            assertEquals(listOf("sp1"), snap.map { it.trackId })
        } finally {
            OfflineStore.tracks.clear()
            OfflineStore.tracks.putAll(previous)
        }
    }
}
