package com.music.spotui.ui.screens

import com.music.spotui.data.repository.DualHomeState
import com.music.spotui.data.repository.DualRecCard
import com.music.spotui.data.repository.ServiceSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Mix B («Микс любимых») covers must come from the cached liked songs of the enabled services,
 * never from home recommendation cards, and must stay a stable pair for the session.
 */
class MixCoverTest {

    private fun stateWithRecommendations(
        spotifyConnected: Boolean = true,
        ytmConnected: Boolean = true,
    ) = DualHomeState(
        spotifyConnected = spotifyConnected,
        ytmConnected = ytmConnected,
        spotifyLikedCount = 246,
        ytmLikedCount = 54,
        mainRecommendations = listOf(
            DualRecCard(
                id = "1",
                uri = "spotify:playlist:1",
                title = "Discover",
                subtitle = "",
                coverUri = "https://img.example/recommended-sp.jpg",
                service = ServiceSource.SPOTIFY,
            ),
            DualRecCard(
                id = "2",
                uri = "ytmusic:playlist:2",
                title = "Supermix",
                subtitle = "",
                coverUri = "https://img.example/recommended-yt.jpg",
                service = ServiceSource.YTM,
            ),
        ),
    )

    private fun select(
        state: DualHomeState = stateWithRecommendations(),
        seed: Long = 42L,
        spotifyCovers: List<String> = emptyList(),
        ytmCovers: List<String> = emptyList(),
    ): List<String> = selectSessionMixCovers(
        state = state,
        sessionSeed = seed,
        spotifyLikedCovers = spotifyCovers,
        ytmLikedCovers = ytmCovers,
    )

    @Test
    fun `home recommendation cards alone never become mix covers`() {
        val covers = select()

        assertTrue("Recommendations are not liked tracks", covers.isEmpty())
    }

    @Test
    fun `liked caches give one distinct cover per enabled service`() {
        val covers = select(
            spotifyCovers = listOf(
                "https://img.example/liked-sp-1.jpg",
                "https://img.example/liked-sp-2.jpg",
            ),
            ytmCovers = listOf(
                "https://img.example/liked-ytm-1.jpg",
                "https://img.example/liked-ytm-2.jpg",
            ),
        )

        assertEquals(2, covers.size)
        assertEquals(2, covers.distinct().size)
        assertTrue(covers[0].startsWith("https://img.example/liked-sp-"))
        assertTrue(covers[1].startsWith("https://img.example/liked-ytm-"))
        assertFalse(covers.any { it.contains("recommended") })
    }

    @Test
    fun `disabled service cached covers are ignored`() {
        val covers = select(
            state = stateWithRecommendations(spotifyConnected = false, ytmConnected = true),
            spotifyCovers = listOf("https://img.example/stale-sp-1.jpg", "https://img.example/stale-sp-2.jpg"),
            ytmCovers = listOf("https://img.example/liked-ytm-1.jpg", "https://img.example/liked-ytm-2.jpg"),
        )

        assertEquals(2, covers.size)
        assertTrue(covers.all { it.startsWith("https://img.example/liked-ytm-") })
    }

    @Test
    fun `a single enabled service still needs two distinct covers`() {
        val state = stateWithRecommendations(spotifyConnected = false, ytmConnected = true)

        val one = select(
            state = state,
            ytmCovers = listOf("https://img.example/liked-ytm-1.jpg"),
        )
        val duplicates = select(
            state = state,
            ytmCovers = listOf(
                "https://img.example/liked-ytm-1.jpg",
                "https://img.example/liked-ytm-1.jpg",
            ),
        )
        val pair = select(
            state = state,
            ytmCovers = listOf(
                "https://img.example/liked-ytm-1.jpg",
                "https://img.example/liked-ytm-2.jpg",
            ),
        )

        assertTrue(one.isEmpty())
        assertTrue(duplicates.isEmpty())
        assertEquals(2, pair.distinct().size)
    }

    @Test
    fun `blank and duplicate cached covers are dropped`() {
        val state = stateWithRecommendations(spotifyConnected = true, ytmConnected = false)

        val covers = select(
            state = state,
            spotifyCovers = listOf("", "  ", "https://img.example/one.jpg", "https://img.example/one.jpg", "https://img.example/two.jpg"),
        )

        assertEquals(2, covers.size)
        assertEquals(2, covers.distinct().size)
        assertFalse(covers.any { it.isBlank() })
    }

    @Test
    fun `the same shared cover across services still yields two distinct covers`() {
        val covers = select(
            spotifyCovers = listOf("https://img.example/shared.jpg", "https://img.example/sp-2.jpg"),
            ytmCovers = listOf("https://img.example/shared.jpg", "https://img.example/ytm-2.jpg"),
        )

        assertEquals(2, covers.size)
        assertEquals(2, covers.distinct().size)
    }

    @Test
    fun `the pair is stable for one session seed`() {
        val first = select(
            seed = 2024L,
            spotifyCovers = listOf("https://img.example/sp-1.jpg", "https://img.example/sp-2.jpg"),
            ytmCovers = listOf("https://img.example/ytm-1.jpg", "https://img.example/ytm-2.jpg"),
        )
        val second = select(
            seed = 2024L,
            spotifyCovers = listOf("https://img.example/sp-1.jpg", "https://img.example/sp-2.jpg"),
            ytmCovers = listOf("https://img.example/ytm-1.jpg", "https://img.example/ytm-2.jpg"),
        )

        assertEquals(first, second)
    }
}
