package com.music.spotui.data.api

import app.myspoti.api.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class PodcastGateTest {

    @Test
    fun `podcasts feature is disabled and category kinds exclude shows, episodes, audiobooks, and chapters`() {
        assertFalse(Features.PODCASTS)

        val disabledKinds = Api.allowedCategoryKinds(podcastsEnabled = false)
        assertEquals(setOf(MediaKind.PLAYLIST, MediaKind.ALBUM), disabledKinds)

        val enabledKinds = Api.allowedCategoryKinds(podcastsEnabled = true)
        assertEquals(
            setOf(
                MediaKind.PLAYLIST,
                MediaKind.ALBUM,
                MediaKind.SHOW,
                MediaKind.EPISODE,
                MediaKind.AUDIOBOOK,
                MediaKind.CHAPTER,
            ),
            enabledKinds,
        )
    }

    @Test
    fun `search status is not suppressed by podcast results when podcasts feature is disabled`() {
        assertFalse(
            Api.hasVisibleSearchPodcasts(
                podcastsEnabled = false,
                shows = listOf("show1"),
                episodes = listOf("ep1"),
            ),
        )
        assertFalse(
            Api.hasVisibleSearchPodcasts(
                podcastsEnabled = true,
                shows = emptyList<String>(),
                episodes = emptyList<String>(),
            ),
        )
    }
}
