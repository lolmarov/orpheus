package com.music.spotui.data.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalPlayPlanTest {
    @Test fun ytmKeepsOnlineNeighboursAndDuplicatePositions() {
        val songs = listOf("file", "online", "file")
        assertEquals(songs, LocalPlayPlan.ytmQueue(songs, false) { it == "file" })
        assertEquals(listOf("file", "file"), LocalPlayPlan.ytmQueue(songs, true) { it == "file" })
        assertEquals(emptyList<String>(), LocalPlayPlan.ytmQueue(songs, true) { false })
    }

    private val have = setOf("a", "b", "c")
    private fun plan(ordered: List<String>, picked: String, complete: Boolean = true, offline: Boolean = false, saver: Boolean = false) =
        LocalPlayPlan.localIds(ordered, picked, complete, offline, saver) { it in have }

    @Test fun onlineFullyDownloadedListPlaysLocally() =
        assertEquals(listOf("c", "a", "b"), plan(listOf("c", "a", "b", "a"), "a"))

    @Test fun onlinePartlyDownloadedListStreams() = assertNull(plan(listOf("a", "b", "x"), "a"))

    @Test fun onlineListNotFullyLoadedStreams() = assertNull(plan(listOf("a", "b"), "a", complete = false))

    @Test fun onlinePickedSongNotDownloadedStreams() = assertNull(plan(listOf("a", "b", "x"), "x"))

    @Test fun offlinePlaysTheDownloadedSongsOnly() = assertEquals(listOf("a", "b"), plan(listOf("a", "x", "b"), "a", offline = true))

    @Test fun dataSaverPlaysTheDownloadedSongsOnly() = assertEquals(listOf("b", "a"), plan(listOf("b", "x", "a"), "a", saver = true))

    @Test fun offlinePickedSongNotDownloadedIsLeftToTheCaller() = assertNull(plan(listOf("a", "x"), "x", offline = true))

    @Test fun blankIdsAreIgnored() = assertEquals(listOf("a"), plan(listOf("a", ""), "a"))

    @Test fun toggleOnlineWhileOnlineStreams() = assertEquals(
        LocalPlayPlan.ToggleOutcome.OnlineStream,
        LocalPlayPlan.planForToggle(listOf("a", "b", "x"), "a", offline = false, dataSaver = false, preferOffline = false) { it in have },
    )

    @Test fun toggleOfflineWhileOnlineUsesHybrid() = assertEquals(
        LocalPlayPlan.ToggleOutcome.HybridOfflinePreferred,
        LocalPlayPlan.planForToggle(listOf("a", "x", "b"), "a", offline = false, dataSaver = false, preferOffline = true) { it in have },
    )

    @Test fun offlineOverridesOnlineToggleForDownloaded() = assertEquals(
        LocalPlayPlan.ToggleOutcome.OfflineOnly(listOf("a", "b")),
        LocalPlayPlan.planForToggle(listOf("a", "x", "b"), "a", offline = true, dataSaver = false, preferOffline = false) { it in have },
    )

    @Test fun offlineUnavailableForUndownloadedTrack() = assertEquals(
        LocalPlayPlan.ToggleOutcome.UnavailableOffline,
        LocalPlayPlan.planForToggle(listOf("a", "x", "b"), "x", offline = true, dataSaver = false, preferOffline = false) { it in have },
    )
}
