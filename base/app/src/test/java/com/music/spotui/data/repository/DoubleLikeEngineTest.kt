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

    @Test
    fun `unlike without partner returns PartialNotFound instead of DualUnliked`() = runBlocking {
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
            searchSpotify = { emptyList() },
            searchYtm = { emptyList() },
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp1",
                title = "Borderline",
                artist = "Tame Impala",
                durationMs = 237_000L,
                currentlyLiked = true,
            ),
        )

        assertEquals(DoubleLikePhase.PartialNotFound(ServiceSource.SPOTIFY, ServiceSource.YTM, isUnlike = true), outcome)
        assertEquals(listOf("sp1" to false), spotifyLikes)
        assertTrue(ytmLikes.isEmpty())
    }

    @Test
    fun `ytm like writes matched candidate metadata, not source track metadata`() = runBlocking {
        val ytmLikes = mutableListOf<List<String>>()

        val engine = DoubleLikeEngine(
            likeSpotify = { _, _ -> true },
            likeYtm = { id, title, artist, _, liked ->
                ytmLikes += listOf(id, title, artist, liked.toString())
                true
            },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { emptyList() },
            searchYtm = { _ ->
                listOf(MatchableTrack("yt_match", "Let It Happen (Official Audio)", "Tame Impala - Topic", durationMs = 466_000L))
            },
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "spOriginal",
                title = "Let It Happen",
                artist = "Tame Impala",
                durationMs = 466_000L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.DualLiked, outcome)
        assertEquals(
            listOf(listOf("yt_match", "Let It Happen (Official Audio)", "Tame Impala - Topic", "true")),
            ytmLikes,
        )
    }

    @Test
    fun `fetches missing album and durationMs before matching and caches resolved metadata`() = runBlocking {
        var fetchCalls = 0
        val ytmLikes = mutableListOf<List<String>>()
        var partnerDurationUsed = 0L

        val engine = DoubleLikeEngine(
            likeSpotify = { _, _ -> true },
            likeYtm = { id, title, artist, durationMs, liked ->
                partnerDurationUsed = durationMs
                ytmLikes += listOf(id, title, artist, liked.toString())
                true
            },
            fetchSpotifyTrack = { id ->
                fetchCalls++
                MatchableTrack(
                    id = id,
                    title = "Hotel California",
                    artist = "Eagles",
                    album = "Hotel California (Live)",
                    durationMs = 432_000L,
                )
            },
            fetchYtmTrack = { null },
            searchSpotify = { emptyList() },
            searchYtm = { _ ->
                listOf(
                    // Studio version without Live tag should be rejected once album="... (Live)" is fetched,
                    // and duration 391s should also fail ±12s against fetched 432s.
                    MatchableTrack("yt_studio", "Hotel California", "Eagles", album = "Hotel California", durationMs = 391_000L),
                    MatchableTrack("yt_live", "Hotel California (Live)", "Eagles", album = "Live", durationMs = 430_000L),
                )
            },
        )

        // Request has title & artist, but missing album & durationMs -> must still fetch before matching!
        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp_live",
                title = "Hotel California",
                artist = "Eagles",
                album = "",
                durationMs = 0L,
                currentlyLiked = false,
            ),
        )

        assertEquals(DoubleLikePhase.DualLiked, outcome)
        assertEquals(1, fetchCalls)
        assertEquals(430_000L, partnerDurationUsed)
        assertEquals(listOf(listOf("yt_live", "Hotel California (Live)", "Eagles", "true")), ytmLikes)

        // Repeating or unliking from partner uses cached metadata without re-fetching source track.
        val secondOutcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp_live",
                title = "Hotel California",
                artist = "Eagles",
                album = "",
                durationMs = 0L,
                currentlyLiked = false,
            ),
        )
        assertEquals(DoubleLikePhase.DualLiked, secondOutcome)
        assertEquals("Resolved metadata must be cached across lookups", 1, fetchCalls)
    }

    @Test
    fun `resolves and caches blank title and artist for inverse partner unlike`() = runBlocking {
        val ytmCalls = mutableListOf<Triple<String, String, Boolean>>()

        val engine = DoubleLikeEngine(
            likeSpotify = { _, _ -> true },
            likeYtm = { id, title, _, _, liked ->
                ytmCalls += Triple(id, title, liked)
                true
            },
            fetchSpotifyTrack = { _ -> null },
            fetchYtmTrack = { id ->
                MatchableTrack(
                    id = id,
                    title = "Resonance",
                    artist = "HOME",
                    album = "Odyssey",
                    durationMs = 212_000L,
                )
            },
            searchSpotify = { _ ->
                listOf(MatchableTrack("sp_res", "Resonance", "HOME", album = "Odyssey", durationMs = 212_000L))
            },
            searchYtm = { emptyList() },
        )

        val liked = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.YTM,
                trackId = "yt_res",
                title = "",
                artist = "",
                durationMs = 0L,
                currentlyLiked = false,
            ),
        )
        assertEquals(DoubleLikePhase.DualLiked, liked)

        // Now unlike from Spotify with blank metadata: inverse cache must supply resolved YTM metadata.
        val unliked = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp_res",
                title = "",
                artist = "",
                durationMs = 0L,
                currentlyLiked = true,
            ),
        )
        assertEquals(DoubleLikePhase.DualUnliked, unliked)
        assertEquals(Triple("yt_res", "Resonance", false), ytmCalls.last())
    }

    @Test
    fun `unlike partner write failure returns PartialNotFound with isUnlike and writeFailed`() = runBlocking {
        val engine = DoubleLikeEngine(
            likeSpotify = { _, _ -> true },
            likeYtm = { _, _, _, _, _ -> false },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { emptyList() },
            searchYtm = { _ ->
                listOf(MatchableTrack("yt1", "Borderline", "Tame Impala", durationMs = 237_000L))
            },
        )

        val outcome = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "sp1",
                title = "Borderline",
                artist = "Tame Impala",
                durationMs = 237_000L,
                currentlyLiked = true,
            ),
        )
        assertEquals(
            DoubleLikePhase.PartialNotFound(
                nativeService = ServiceSource.SPOTIFY,
                partnerService = ServiceSource.YTM,
                writeFailed = true,
                isUnlike = true,
            ),
            outcome,
        )
    }
}
