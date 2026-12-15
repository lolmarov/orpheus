package com.music.spotui.data.repository

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleLikeEngineTest {
    @Test fun rejectsForeignTrackUris() {
        assertEquals("", DoubleLikePolicy.cleanTrackId(ServiceSource.SPOTIFY, "ytmusic:track:abc"))
        assertEquals("", DoubleLikePolicy.cleanTrackId(ServiceSource.YTM, "spotify:track:abc"))
    }

    @Test
    fun `ytm double like suspends on spotify like until confirmed true and returns DualLiked`() = runBlocking {
        val spotifyEntered = CompletableDeferred<Unit>()
        val spotifyConfirmed = CompletableDeferred<Boolean>()
        val spotifyLikes = mutableListOf<Pair<String, Boolean>>()
        val ytmLikes = mutableListOf<Pair<String, Boolean>>()

        val engine = DoubleLikeEngine(
            likeSpotify = { id, liked ->
                spotifyLikes += id to liked
                spotifyEntered.complete(Unit)
                spotifyConfirmed.await()
            },
            likeYtm = { id, _, _, _, liked ->
                ytmLikes += id to liked
                true
            },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { _ ->
                listOf(MatchableTrack("sp_match", "Let It Happen", "Tame Impala", durationMs = 466_000L))
            },
            searchYtm = { emptyList() },
        )

        val outcome = async {
            engine.performDoubleLike(
                DoubleLikeRequest(
                    service = ServiceSource.YTM,
                    trackId = "ytmusic:track:yt99",
                    title = "Let It Happen",
                    artist = "Tame Impala",
                    durationMs = 466_000L,
                    currentlyLiked = false,
                ),
            )
        }

        kotlinx.coroutines.withTimeout(3000) { spotifyEntered.await() }
        assertFalse("Must stay suspended until Spotify confirms the like", outcome.isCompleted)
        assertEquals(listOf("yt99" to true), ytmLikes)
        assertEquals(listOf("sp_match" to true), spotifyLikes)

        spotifyConfirmed.complete(true)
        assertEquals(DoubleLikePhase.DualLiked, outcome.await())
        assertEquals(listOf("yt99" to true), ytmLikes)
        assertEquals(listOf("sp_match" to true), spotifyLikes)
    }

    @Test
    fun `spotify rejected does not return DualLiked or remove the YTM like`() = runBlocking {
        val spotifyLikes = mutableListOf<Pair<String, Boolean>>()
        val ytmLikes = mutableListOf<Pair<String, Boolean>>()

        val engine = DoubleLikeEngine(
            likeSpotify = { id, liked ->
                spotifyLikes += id to liked
                false
            },
            likeYtm = { id, _, _, _, liked ->
                ytmLikes += id to liked
                true
            },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { _ ->
                listOf(MatchableTrack("sp_match", "Let It Happen", "Tame Impala", durationMs = 466_000L))
            },
            searchYtm = { emptyList() },
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.YTM,
                trackId = "ytmusic:track:yt99",
                title = "Let It Happen",
                artist = "Tame Impala",
                durationMs = 466_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.PartialNotFound(ServiceSource.YTM, ServiceSource.SPOTIFY, writeFailed = true), outcome)
        assertEquals(listOf("sp_match" to true), spotifyLikes)
        assertEquals("Original YTM like must remain untouched", listOf("yt99" to true), ytmLikes)
        assertTrue("No unlike may be issued after Spotify rejection", ytmLikes.none { !it.second })
        assertTrue("No unlike may be issued after Spotify rejection", spotifyLikes.none { !it.second })
    }

    @Test
    fun `unmatched partner is not submitted to spotify like`() = runBlocking {
        val spotifyLikes = mutableListOf<Pair<String, Boolean>>()
        val ytmLikes = mutableListOf<Pair<String, Boolean>>()

        val engine = DoubleLikeEngine(
            likeSpotify = { id, liked ->
                spotifyLikes += id to liked
                true
            },
            likeYtm = { id, _, _, _, liked ->
                ytmLikes += id to liked
                true
            },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { _ ->
                listOf(
                    MatchableTrack("sp_karaoke", "Let It Happen (Karaoke Version)", "Tame Impala", durationMs = 466_000L),
                    MatchableTrack("sp_wrong", "Let It Happen", "Some Cover Band", durationMs = 466_000L),
                )
            },
            searchYtm = { emptyList() },
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.YTM,
                trackId = "ytmusic:track:yt99",
                title = "Let It Happen",
                artist = "Tame Impala",
                durationMs = 466_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.PartialNotFound(ServiceSource.YTM, ServiceSource.SPOTIFY), outcome)
        assertEquals(listOf("yt99" to true), ytmLikes)
        assertTrue("Unmatched candidate must never be liked on Spotify", spotifyLikes.isEmpty())
    }
}
