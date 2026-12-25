package com.music.spotui.data.repository

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.SearchResults
import app.myspoti.api.Track
import app.myspoti.ytmusic.YtmParse
import app.myspoti.ytmusic.YtmSearchBundle
import app.myspoti.ytmusic.YtmSearchFilter
import com.music.spotui.di.YtmSessionManager
import com.music.spotui.ui.screens.HubSearchFilter
import com.music.spotui.ui.viewmodel.DualSearchCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class DualCatalogServiceTest {

    private fun track(uri: String, title: String, artist: String) = Track(
        uri = uri,
        name = title,
        durationMs = 180_000L,
        artists = listOf(ArtistRef("artist:1", artist)),
        album = null,
        images = listOf(Image("https://img.example/1.jpg", 600, 600)),
    )

    private fun emptySearchResults() = SearchResults(
        tracks = Page(emptyList(), 0, 0, null),
        artists = Page(emptyList(), 0, 0, null),
        albums = Page(emptyList(), 0, 0, null),
        playlists = Page(emptyList(), 0, 0, null),
    )

    private fun spotifyResults(vararg titles: String) = SearchResults(
        tracks = Page(titles.mapIndexed { idx, t -> track("spotify:track:sp$idx", t, "Spotify Artist") }, 0, titles.size, null),
        artists = Page(listOf(Artist("spotify:artist:a1", "Spotify Artist", emptyList())), 0, 1, null),
        albums = Page(listOf(Album("spotify:album:al1", "Spotify Album", emptyList(), emptyList(), "album", "2024", 10)), 0, 1, null),
        playlists = Page(listOf(Playlist("spotify:playlist:pl1", "Spotify Mix", null, "Spotify", emptyList(), 10)), 0, 1, null),
    )

    private fun ytmBundle(includeVideo: Boolean = true): YtmSearchBundle = YtmSearchBundle(
        results = SearchResults(
            tracks = Page(listOf(track("ytmusic:track:vid11111111", "YTM Song", "YTM Artist")), 0, 1, null),
            artists = Page(listOf(Artist("ytmusic:artist:UC1", "YTM Artist", emptyList())), 0, 1, null),
            albums = Page(listOf(Album("ytmusic:album:MPREb_1", "YTM Album", emptyList(), emptyList(), "album", "2025", 8)), 0, 1, null),
            playlists = Page(listOf(Playlist("ytmusic:playlist:VLPL1", "YTM Playlist", null, "Curator", emptyList(), 8)), 0, 1, null),
        ),
        videos = if (includeVideo) {
            listOf(YtmParse.YtmVideoCard("vidCLIP1111", "YTM Clip", "YTM Artist", "https://img/clip.jpg", "3:40"))
        } else {
            emptyList()
        },
    )

    @Test
    fun `search calls YTM once for both tracks and videos and succeeds cleanly`() = runBlocking {
        val ytmCalls = AtomicInteger(0)
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ -> spotifyResults("SP Song") },
            ytmSearch = { _, _ ->
                ytmCalls.incrementAndGet()
                ytmBundle()
            },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val result = executor.search("test", includeSpotify = true, includeYtm = true)

        assertEquals(1, ytmCalls.get())
        assertFalse(result.hasFailure)
        assertTrue(result.isCacheable)
        assertEquals(listOf("SP Song"), result.spotify.tracks.map { it.title })
        assertEquals(listOf("YTM Song"), result.ytm.tracks.map { it.title })
        assertEquals(listOf("vidCLIP1111"), result.ytm.videos.map { it.videoId })
        assertEquals(listOf("ytmusic:playlist:PL1"), result.ytm.playlists.map { it.uri })
    }

    @Test
    fun `partial failure marks failed service and makes result non-cacheable`() = runBlocking {
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ -> spotifyResults("SP Song") },
            ytmSearch = { _, _ -> throw IOException("network timeout") },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val res = executor.search("rock", includeSpotify = true, includeYtm = true)
        assertTrue(res.spotifyConnected)
        assertTrue(res.ytmConnected)
        assertFalse(res.spotifyFailed)
        assertTrue(res.ytmFailed)
        assertTrue(res.hasFailure)
        assertFalse(res.isCacheable)
        assertEquals(1, res.spotify.tracks.size)
        assertTrue(res.ytm.isEmpty)

        val cache = DualSearchCache()
        cache.put("HUB:true:true", "rock", res)
        assertNull(cache.get("HUB:true:true", "rock"))
    }

    @Test
    fun `empty response from connected service is not cached in DualSearchCache`() = runBlocking {
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ -> spotifyResults("SP Song") },
            ytmSearch = { _, _ -> YtmSearchBundle(emptySearchResults(), emptyList()) },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val res = executor.search("rare", includeSpotify = true, includeYtm = true)
        assertFalse(res.hasFailure)
        assertFalse(res.isCacheable)

        val cache = DualSearchCache()
        cache.put("HUB:true:true", "rare", res)
        assertNull(cache.get("HUB:true:true", "rare"))
    }

    @Test
    fun `YTM-only mode searches YTM without Spotify and isolates cache scope`() = runBlocking {
        val spCalls = AtomicInteger(0)
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ ->
                spCalls.incrementAndGet()
                spotifyResults("Should Not Run")
            },
            ytmSearch = { _, _ -> ytmBundle() },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val ytmOnlyRes = executor.search("electronic", includeSpotify = false, includeYtm = true)
        assertEquals(0, spCalls.get())
        assertFalse(ytmOnlyRes.spotifyConnected)
        assertTrue(ytmOnlyRes.ytmConnected)
        assertTrue(ytmOnlyRes.isCacheable)

        var now = 1_000L
        val cache = DualSearchCache(freshMs = 60_000L, nowMs = { now })
        cache.put("YTM:false:true", "electronic", ytmOnlyRes)
        assertNotNull(cache.get("YTM:false:true", "Electronic"))
        assertNull(cache.get("HUB:true:true", "electronic"))

        now += 61_000L
        assertNull(cache.get("YTM:false:true", "electronic"))
    }

    @Test
    fun `suggestions merges, deduplicates, and tolerates one failing provider`() = runBlocking {
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ -> emptySearchResults() },
            ytmSearch = { _, _ -> YtmSearchBundle(emptySearchResults(), emptyList()) },
            spotifySuggestions = { _, _ -> throw IOException("spotify down") },
            ytmSuggestions = { _, _ -> listOf("daft", "daft punk", "Daft Punk", "daft punk live") },
            buildPlayQuery = { id, _, _ -> id },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val sug = executor.suggestions("daft", limit = 6, includeSpotify = true, includeYtm = true)
        assertEquals(listOf("daft punk", "daft punk live"), sug)
    }

    @Test
    fun `search forwards YTM tab filters, isolates cache by filter, and neutralizes RU geo`() = runBlocking {
        val seenFilters = mutableListOf<YtmSearchFilter>()
        val executor = DualSearchExecutor(
            spotifyReady = { false },
            spotifySearch = { _, _ -> emptySearchResults() },
            ytmSearch = { _, _ -> ytmBundle() },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, _, _ -> id },
            ioDispatcher = Dispatchers.Unconfined,
            ytmFilteredSearch = { _, _, filter ->
                seenFilters += filter
                ytmBundle()
            },
        )

        val allRes = executor.search("Phantom Liberty", includeSpotify = false, includeYtm = true, ytmFilter = HubSearchFilter.ALL.toYtmFilter())
        val tracksRes = executor.search("Phantom Liberty", includeSpotify = false, includeYtm = true, ytmFilter = HubSearchFilter.TRACKS.toYtmFilter())
        val videosRes = executor.search("Phantom Liberty", includeSpotify = false, includeYtm = true, ytmFilter = HubSearchFilter.VIDEOS.toYtmFilter())
        executor.search("Phantom Liberty", includeSpotify = false, includeYtm = true, ytmFilter = HubSearchFilter.PLAYLISTS.toYtmFilter())
        executor.search("Phantom Liberty", includeSpotify = false, includeYtm = true, ytmFilter = HubSearchFilter.ARTISTS.toYtmFilter())

        assertEquals(
            listOf(
                YtmSearchFilter.ALL,
                YtmSearchFilter.SONGS,
                YtmSearchFilter.VIDEOS,
                YtmSearchFilter.PLAYLISTS,
                YtmSearchFilter.ARTISTS,
            ),
            seenFilters,
        )

        val cache = DualSearchCache()
        cache.put("HUB:false:true:ALL", "Phantom Liberty", allRes)
        cache.put("HUB:false:true:SONGS", "Phantom Liberty", tracksRes)
        assertNotNull(cache.get("HUB:false:true:ALL", "phantom liberty"))
        assertNotNull(cache.get("HUB:false:true:SONGS", "phantom liberty"))
        assertNull(cache.get("HUB:false:true:VIDEOS", "phantom liberty"))
        assertTrue(videosRes.isCacheable)

        assertEquals("US", YtmSessionManager.countryForLocale(Locale.Builder().setLanguage("ru").setRegion("RU").build()))
        assertEquals("GB", YtmSessionManager.countryForLocale(Locale.Builder().setLanguage("en").setRegion("GB").build()))
    }

    @Test
    fun `double like matches Phantom Liberty with Dawid Podsiadlo when YTM returns clean track metadata`() = runBlocking {
        val ytmLikes = mutableListOf<Pair<String, Boolean>>()
        val spLikes = mutableListOf<Pair<String, Boolean>>()
        val engine = DoubleLikeEngine(
            likeSpotify = { id, liked -> spLikes += id to liked; true },
            likeYtm = { id, _, _, _, liked -> ytmLikes += id to liked; true },
            fetchSpotifyTrack = { null },
            fetchYtmTrack = { null },
            searchSpotify = { emptyList() },
            searchYtm = { _ ->
                listOf(
                    MatchableTrack("u15tEo0wsQI", "Phantom Liberty", "Dawid Podsiadło, P.T. Adamczyk", durationMs = 235_000L),
                )
            },
        )
        val phase = engine.performDoubleLike(
            DoubleLikeRequest(
                service = ServiceSource.SPOTIFY,
                trackId = "spPhantom1",
                title = "Phantom Liberty",
                artist = "Dawid Podsiadło, P.T. Adamczyk",
                durationMs = 235_000L,
                currentlyLiked = false,
            ),
        )
        assertEquals(DoubleLikePhase.DualLiked, phase)
        assertEquals(listOf("spPhantom1" to true), spLikes)
        assertEquals(listOf("u15tEo0wsQI" to true), ytmLikes)
    }

    @Test
    fun `search waits for Spotify readiness and marks timeout failure non-cacheable while keeping YTM results`() = runBlocking {
        val spCalls = AtomicInteger(0)
        val executor = DualSearchExecutor(
            spotifyReady = { false },
            awaitSpotifyReady = { false },
            spotifySearch = { _, _ ->
                spCalls.incrementAndGet()
                spotifyResults("Late Spotify Song")
            },
            ytmSearch = { _, _ -> ytmBundle() },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val res = executor.search("Phantom Liberty", includeSpotify = true, includeYtm = true)
        assertEquals(0, spCalls.get())
        assertTrue(res.spotifyConnected)
        assertTrue(res.spotifyFailed)
        assertFalse(res.ytmFailed)
        assertFalse(res.isCacheable)
        assertTrue(res.spotify.isEmpty)
        assertEquals(listOf("YTM Song"), res.ytm.tracks.map { it.title })

        val cache = DualSearchCache()
        cache.put("HUB:true:true:ALL", "Phantom Liberty", res)
        assertNull(cache.get("HUB:true:true:ALL", "Phantom Liberty"))
    }

    @Test
    fun `search executes Spotify query when awaitSpotifyReady succeeds and DualSearchCache remove invalidates entry`() = runBlocking {
        val spCalls = AtomicInteger(0)
        val executor = DualSearchExecutor(
            spotifyReady = { false },
            awaitSpotifyReady = { true },
            spotifySearch = { _, _ ->
                spCalls.incrementAndGet()
                spotifyResults("Ready Spotify Song")
            },
            ytmSearch = { _, _ -> ytmBundle() },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.Unconfined,
        )

        val res = executor.search("Phantom Liberty", includeSpotify = true, includeYtm = true)
        assertEquals(1, spCalls.get())
        assertTrue(res.spotifyConnected)
        assertFalse(res.spotifyFailed)
        assertTrue(res.isCacheable)
        assertEquals(listOf("Ready Spotify Song"), res.spotify.tracks.map { it.title })

        val cache = DualSearchCache()
        cache.put("HUB:true:true:ALL", "Phantom Liberty", res)
        cache.put("HUB:false:true:ALL", "Phantom Liberty", res)
        assertNotNull(cache.get("HUB:true:true:ALL", "phantom liberty"))

        cache.remove("HUB:true:true:ALL", "  Phantom Liberty ")
        assertNull(cache.get("HUB:true:true:ALL", "Phantom Liberty"))
        assertNotNull(cache.get("HUB:false:true:ALL", "Phantom Liberty"))
    }

    @Test
    fun `trackIdOf strips both ytmusic track and video prefixes and falls back to ytm id`() {
        val trackSong = com.music.spotui.data.entity.SongsModel(
            id = 1,
            title = "Track",
            album = "",
            singer = "Artist",
            coverUri = "",
            url = "ytmusic:track:vidTrack123|extra",
            spotifyTrackId = "ytm:fallback1",
        )
        val videoSong = trackSong.copy(url = "ytmusic:video:vidClip456|extra")
        val fallbackSong = trackSong.copy(url = "ytmusic:track:", spotifyTrackId = "ytm:vidFallback789")
        val spotifySong = trackSong.copy(url = "spotify:track:sp999", spotifyTrackId = "sp999")

        assertEquals("vidTrack123", DualCatalogService.trackIdOf(trackSong))
        assertEquals("vidClip456", DualCatalogService.trackIdOf(videoSong))
        assertEquals("vidFallback789", DualCatalogService.trackIdOf(fallbackSong))
        assertEquals("sp999", DualCatalogService.trackIdOf(spotifySong))
    }

    @Test
    fun `searchFlow emits fast service immediately as non-cacheable then completes`() = runBlocking {
        val spReleased = java.util.concurrent.CountDownLatch(1)
        val executor = DualSearchExecutor(
            spotifyReady = { true },
            spotifySearch = { _, _ ->
                spReleased.await(5, java.util.concurrent.TimeUnit.SECONDS)
                spotifyResults("Late Spotify")
            },
            ytmSearch = { _, _ -> ytmBundle() },
            spotifySuggestions = { _, _ -> emptyList() },
            ytmSuggestions = { _, _ -> emptyList() },
            buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
            ioDispatcher = Dispatchers.IO,
        )

        val emissions = ArrayList<DualSearchResult>()
        executor.searchFlow("nightwish", includeSpotify = true, includeYtm = true, requestId = 7L).collect { r ->
            emissions += r
            if (!r.isComplete) {
                spReleased.countDown()
            }
        }

        assertEquals(2, emissions.size)
        assertFalse(emissions[0].isComplete)
        assertFalse(emissions[0].isCacheable)
        assertTrue(emissions[0].spotifyPending)
        assertFalse(emissions[0].ytmPending)
        assertEquals(listOf("YTM Song"), emissions[0].ytm.tracks.map { it.title })

        assertTrue(emissions[1].isComplete)
        assertTrue(emissions[1].isCacheable)
        assertFalse(emissions[1].spotifyPending)
        assertFalse(emissions[1].ytmPending)
        assertEquals(listOf("Late Spotify"), emissions[1].spotify.tracks.map { it.title })
        assertEquals(listOf("YTM Song"), emissions[1].ytm.tracks.map { it.title })
    }

    @Test
    fun `searchFlow concurrent simultaneous completions never lose results or emit stale snapshot after complete`() = runBlocking {
        repeat(50) { iteration ->
            val barrier = java.util.concurrent.CyclicBarrier(2)
            val executor = DualSearchExecutor(
                spotifyReady = { true },
                spotifySearch = { _, _ ->
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    spotifyResults("Spotify $iteration")
                },
                ytmSearch = { _, _ ->
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    ytmBundle()
                },
                spotifySuggestions = { _, _ -> emptyList() },
                ytmSuggestions = { _, _ -> emptyList() },
                buildPlayQuery = { id, title, _ -> "spotify:track:$id|$title" },
                ioDispatcher = Dispatchers.Default,
            )

            val emissions = ArrayList<DualSearchResult>()
            executor.searchFlow("race-$iteration", includeSpotify = true, includeYtm = true, requestId = iteration.toLong())
                .collect { emissions += it }

            assertTrue("Iteration $iteration produced no emissions", emissions.isNotEmpty())
            var prevSp = 0
            var prevYt = 0
            var seenComplete = false
            for (e in emissions) {
                assertFalse("Iteration $iteration emitted incomplete snapshot after complete", seenComplete && !e.isComplete)
                assertTrue("Iteration $iteration lost Spotify tracks", e.spotify.tracks.size >= prevSp)
                assertTrue("Iteration $iteration lost YTM tracks", e.ytm.tracks.size >= prevYt)
                prevSp = e.spotify.tracks.size
                prevYt = e.ytm.tracks.size
                if (e.isComplete) seenComplete = true
            }
            val last = emissions.last()
            assertTrue("Iteration $iteration final emission not complete", last.isComplete)
            assertEquals(listOf("Spotify $iteration"), last.spotify.tracks.map { it.title })
            assertEquals(listOf("YTM Song"), last.ytm.tracks.map { it.title })
        }
    }
}
