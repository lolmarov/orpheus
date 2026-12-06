package com.music.spotui.data.repository

import com.music.spotui.ui.components.DoubleLikeOverlayGeometry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleLikeLogicTest {

    private fun createEngine(
        spotifyResults: List<MatchableTrack> = emptyList(),
        ytmResults: List<MatchableTrack> = emptyList(),
        spotifyLikes: MutableList<Pair<String, Boolean>> = mutableListOf(),
        ytmLikes: MutableList<Pair<String, Boolean>> = mutableListOf(),
        spotifySearches: MutableList<String> = mutableListOf(),
        ytmSearches: MutableList<String> = mutableListOf(),
    ): DoubleLikeEngine = DoubleLikeEngine(
        likeSpotify = { id, liked ->
            spotifyLikes += id to liked
            true
        },
        likeYtm = { id, _, _, _, liked ->
            ytmLikes += id to liked
            true
        },
        fetchSpotifyTrack = { id -> MatchableTrack(id, "Borderline", "Tame Impala", durationMs = 237_000L) },
        fetchYtmTrack = { id -> MatchableTrack(id, "Borderline", "Tame Impala", durationMs = 237_000L) },
        searchSpotify = { q ->
            spotifySearches += q
            spotifyResults
        },
        searchYtm = { q ->
            ytmSearches += q
            ytmResults
        },
    )

    @Test
    fun `single tap never touches partner service regardless of DoubleLikePref`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val spSearches = mutableListOf<String>()
        val ytSearches = mutableListOf<String>()
        val engine = createEngine(
            spotifyResults = listOf(MatchableTrack("sp1", "Borderline", "Tame Impala", durationMs = 237_000L)),
            ytmResults = listOf(MatchableTrack("yt1", "Borderline", "Tame Impala", durationMs = 237_000L)),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
            spotifySearches = spSearches,
            ytmSearches = ytSearches,
        )

        engine.toggleSingleLike(ServiceSource.SPOTIFY, "sp1", "Borderline", "Tame Impala", 237_000L, liked = true)
        engine.toggleSingleLike(ServiceSource.SPOTIFY, "sp1", "Borderline", "Tame Impala", 237_000L, liked = false)
        assertEquals(listOf("sp1" to true, "sp1" to false), spLikes)
        assertTrue(ytLikes.isEmpty())
        assertTrue(ytSearches.isEmpty())

        engine.toggleSingleLike(ServiceSource.YTM, "yt1", "Borderline", "Tame Impala", 237_000L, liked = true)
        engine.toggleSingleLike(ServiceSource.YTM, "yt1", "Borderline", "Tame Impala", 237_000L, liked = false)
        assertEquals(listOf("yt1" to true, "yt1" to false), ytLikes)
        assertTrue(spSearches.isEmpty())
        assertEquals(2, spLikes.size)
    }

    @Test
    fun `double like hold policy requires setting enabled and both services connected`() {
        assertFalse(DoubleLikePolicy.canTriggerDoubleLike(doubleLikeEnabled = false, spotifyConnected = true, ytmConnected = true))
        assertFalse(DoubleLikePolicy.canTriggerDoubleLike(doubleLikeEnabled = true, spotifyConnected = true, ytmConnected = false))
        assertFalse(DoubleLikePolicy.canTriggerDoubleLike(doubleLikeEnabled = true, spotifyConnected = false, ytmConnected = true))
        assertFalse(DoubleLikePolicy.canTriggerDoubleLike(doubleLikeEnabled = true, spotifyConnected = false, ytmConnected = false))
        assertTrue(DoubleLikePolicy.canTriggerDoubleLike(doubleLikeEnabled = true, spotifyConnected = true, ytmConnected = true))

        assertEquals(150L, DoubleLikePolicy.HOLD_ACTIVATION_MS)
        assertEquals(550L, DoubleLikePolicy.HOLD_COMPLETE_MS)
        assertEquals(400L, DoubleLikePolicy.HOLD_CHARGE_DURATION_MS)
    }

    @Test
    fun `charging phase models hold progress and resolving state`() {
        val charging = DoubleLikePhase.Charging(progress = 0.5f, isUnlike = false, resolving = false)
        assertEquals(0.5f, charging.progress, 0.0001f)
        assertFalse(charging.isUnlike)
        assertFalse(charging.resolving)

        val resolvingUnlike = DoubleLikePhase.Charging(progress = 1f, isUnlike = true, resolving = true)
        assertTrue(resolvingUnlike.isUnlike)
        assertTrue(resolvingUnlike.resolving)
    }

    @Test
    fun `hold on unliked spotify track likes both spotify and matched ytm track`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val engine = createEngine(
            ytmResults = listOf(
                MatchableTrack("yt_bad", "Borderline (Nightcore)", "Tame Impala", durationMs = 237_000L),
                MatchableTrack("yt_ok", "Borderline (Official Audio)", "Tame Impala - Topic", durationMs = 240_000L),
            ),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp1",
                title = "Borderline",
                artist = "Tame Impala",
                durationMs = 237_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.DualLiked, outcome)
        assertEquals(listOf("sp1" to true), spLikes)
        assertEquals(listOf("yt_ok" to true), ytLikes)
    }

    @Test
    fun `hold on unliked ytm track likes both ytm and matched spotify track`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val engine = createEngine(
            spotifyResults = listOf(
                MatchableTrack("sp_ok", "Let It Happen", "Tame Impala", durationMs = 466_000L),
            ),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.YTM,
                trackId = "ytmusic:track:yt99",
                title = "Let It Happen (Official Audio)",
                artist = "Tame Impala - Topic",
                durationMs = 468_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.DualLiked, outcome)
        assertEquals(listOf("yt99" to true), ytLikes)
        assertEquals(listOf("sp_ok" to true), spLikes)
    }

    @Test
    fun `hold returns partial not found when partner track cannot be matched`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val engine = createEngine(
            ytmResults = listOf(
                MatchableTrack("yt_karaoke", "Borderline (Karaoke)", "Tame Impala", durationMs = 237_000L),
            ),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp1",
                title = "Borderline",
                artist = "Tame Impala",
                durationMs = 237_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.PartialNotFound(ServiceSource.SPOTIFY, ServiceSource.YTM), outcome)
        assertEquals(listOf("sp1" to true), spLikes)
        assertTrue(ytLikes.isEmpty())
    }

    @Test
    fun `hold on already liked track unlikes in both connected services`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val ytSearches = mutableListOf<String>()
        val engine = createEngine(
            ytmResults = listOf(
                MatchableTrack("yt_ok", "Borderline", "Tame Impala", durationMs = 237_000L),
            ),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
            ytmSearches = ytSearches,
        )

        // First double-like populates match cache
        val likedPhase = engine.performDoubleLike(
            DoubleLikeRequest(ServiceSource.SPOTIFY, "sp1", "Borderline", "Tame Impala", durationMs = 237_000L, currentlyLiked = false),
        )
        assertEquals(DoubleLikePhase.DualLiked, likedPhase)

        // Second hold with currentlyLiked = true unlikes both using cached partner ID
        val unlikedPhase = engine.performDoubleLike(
            DoubleLikeRequest(ServiceSource.SPOTIFY, "sp1", "Borderline", "Tame Impala", durationMs = 237_000L, currentlyLiked = true),
        )
        assertEquals(DoubleLikePhase.DualUnliked, unlikedPhase)
        assertEquals(listOf("sp1" to true, "sp1" to false), spLikes)
        assertEquals(listOf("yt_ok" to true, "yt_ok" to false), ytLikes)
        assertEquals(1, ytSearches.size) // No second search needed because partner ID was cached
    }

    @Test
    fun `hold on already liked track without cache searches partner and unlikes both`() = runBlocking {
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val ytLikes = mutableListOf<Pair<String, Boolean>>()
        val engine = createEngine(
            spotifyResults = listOf(MatchableTrack("sp_match", "Resonance", "HOME", durationMs = 212_000L)),
            spotifyLikes = spLikes,
            ytmLikes = ytLikes,
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.YTM,
                trackId = "yt_res",
                title = "Resonance",
                artist = "HOME",
                durationMs = 212_000L,
                currentlyLiked = true,
            ),
        )

        assertEquals(DoubleLikePhase.DualUnliked, outcome)
        assertEquals(listOf("yt_res" to false), ytLikes)
        assertEquals(listOf("sp_match" to false), spLikes)
    }

    @Test
    fun `overlay position clamps horizontally 16dp from right and left edges while tail points at heart`() {
        val screenW = 390f
        val pillW = 250f
        val pillH = 48f
        val edgeMargin = 16f
        val verticalOffset = 64f
        val tailInset = 24f

        // Right-edge track row heart (x = 342 on 390dp screen)
        val rightEdge = DoubleLikeOverlayGeometry.computePosition(
            anchorX = 342f,
            anchorY = 346f,
            pillWidth = pillW,
            pillHeight = pillH,
            screenWidth = screenW,
            verticalOffsetPx = verticalOffset,
            edgeMarginPx = edgeMargin,
            topSafePx = 28f,
            tailCornerInsetPx = tailInset,
        )
        assertEquals(124f, rightEdge.pillX, 0.01f) // 390 - 250 - 16 = 124
        assertTrue(rightEdge.pillX + pillW <= screenW - edgeMargin + 0.01f)
        assertEquals(218f, rightEdge.tailCenterXInPill, 0.01f) // 124 + 218 = 342 (heart center)
        assertEquals(234f, rightEdge.pillY, 0.01f) // 346 - 64 - 48 = 234

        // Left-edge anchor clamps to 16dp
        val leftEdge = DoubleLikeOverlayGeometry.computePosition(
            anchorX = 20f,
            anchorY = 400f,
            pillWidth = pillW,
            pillHeight = pillH,
            screenWidth = screenW,
            verticalOffsetPx = verticalOffset,
            edgeMarginPx = edgeMargin,
            topSafePx = 28f,
            tailCornerInsetPx = tailInset,
        )
        assertEquals(16f, leftEdge.pillX, 0.01f)
        assertEquals(24f, leftEdge.tailCenterXInPill, 0.01f)

        // Center anchor stays centered
        val centered = DoubleLikeOverlayGeometry.computePosition(
            anchorX = 195f,
            anchorY = 600f,
            pillWidth = pillW,
            pillHeight = pillH,
            screenWidth = screenW,
            verticalOffsetPx = verticalOffset,
            edgeMarginPx = edgeMargin,
            topSafePx = 28f,
            tailCornerInsetPx = tailInset,
        )
        assertEquals(70f, centered.pillX, 0.01f)
        assertEquals(125f, centered.tailCenterXInPill, 0.01f)

        // Near top edge clamps safely to topSafePx
        val topClamped = DoubleLikeOverlayGeometry.computePosition(
            anchorX = 195f,
            anchorY = 50f,
            pillWidth = pillW,
            pillHeight = pillH,
            screenWidth = screenW,
            verticalOffsetPx = verticalOffset,
            edgeMarginPx = edgeMargin,
            topSafePx = 28f,
            tailCornerInsetPx = tailInset,
        )
        assertEquals(28f, topClamped.pillY, 0.01f)
    }
}
