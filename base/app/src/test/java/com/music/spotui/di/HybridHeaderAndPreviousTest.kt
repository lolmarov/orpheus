package com.music.spotui.di

import app.myspoti.extensions.AudioStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridHeaderAndPreviousTest {

    @Test
    fun `resolveLocalContextName preserves Liked Songs and playlist context instead of Local Files`() {
        val known = mapOf(
            "spotify:collection:tracks" to "Любимые треки",
            "spotify:playlist:abc123" to "Night Drive",
            "ytmusic:collection:liked" to "Любимые треки · YT Music",
        )
        val lookup: (String) -> String = { uri -> known[uri].orEmpty() }

        // Flower -> Purple -> Flower in Offline mode: blank explicit context must NOT fall back to "Добавленные файлы".
        assertEquals(
            "Любимые треки",
            resolveLocalContextName(
                explicitContext = null,
                contextUri = "spotify:collection:tracks",
                knownContextName = lookup,
                fallbackLocalFilesTitle = "Добавленные файлы",
            ),
        )
        assertEquals(
            "Любимые треки",
            resolveLocalContextName(
                explicitContext = "   ",
                contextUri = "spotify:user:me:collection",
                knownContextName = { "" },
                fallbackLocalFilesTitle = "Добавленные файлы",
            ),
        )
        assertEquals(
            "Любимые треки · YT Music",
            resolveLocalContextName(
                explicitContext = null,
                contextUri = "ytmusic:collection:liked",
                knownContextName = { "" },
                fallbackLocalFilesTitle = "Добавленные файлы",
            ),
        )
        assertEquals(
            "Night Drive",
            resolveLocalContextName(
                explicitContext = "",
                contextUri = "spotify:playlist:abc123",
                knownContextName = lookup,
                fallbackLocalFilesTitle = "Добавленные файлы",
            ),
        )
        // Only genuinely contextless local files fall back to "Добавленные файлы".
        assertEquals(
            "Добавленные файлы",
            resolveLocalContextName(
                explicitContext = null,
                contextUri = "",
                knownContextName = lookup,
                fallbackLocalFilesTitle = "Добавленные файлы",
            ),
        )
    }

    @Test
    fun `resolveOnlineHeaderContext keeps Liked Songs header when Spotify returns ephemeral order or blank context`() {
        val known = mapOf("spotify:collection:tracks" to "Любимые треки")
        val lookup: (String) -> String = { uri -> known[uri].orEmpty() }

        // Ephemeral context:// URI with blank contextName from ordered hybrid online playback.
        val (uri1, name1) = OnlinePlaybackLogic.resolveOnlineHeaderContext(
            reportedContextUri = "context://spotify:collection:tracks?order=1797461308",
            reportedContextName = "",
            hybridContextUri = "spotify:collection:tracks",
            hybridContextName = "Любимые треки",
            knownContextName = lookup,
        )
        assertEquals("spotify:collection:tracks", uri1)
        assertEquals("Любимые треки", name1)

        // Blank context returned during Flower -> Purple online handoff.
        val (uri2, name2) = OnlinePlaybackLogic.resolveOnlineHeaderContext(
            reportedContextUri = "",
            reportedContextName = null,
            hybridContextUri = "spotify:collection:tracks",
            hybridContextName = "",
            knownContextName = lookup,
        )
        assertEquals("spotify:collection:tracks", uri2)
        assertEquals("Любимые треки", name2)

        // Spotify reports a synthetic playlist URI with blank name while hybrid Liked Songs is active.
        val (uri3, name3) = OnlinePlaybackLogic.resolveOnlineHeaderContext(
            reportedContextUri = "spotify:playlist:ephemeral_order",
            reportedContextName = "",
            hybridContextUri = "spotify:collection:tracks",
            hybridContextName = "Любимые треки",
            knownContextName = lookup,
        )
        assertEquals("spotify:collection:tracks", uri3)
        assertEquals("Любимые треки", name3)

        // User explicitly switched to a different real named playlist -> must not stick to old hybrid context.
        val (uri4, name4) = OnlinePlaybackLogic.resolveOnlineHeaderContext(
            reportedContextUri = "spotify:playlist:real123",
            reportedContextName = "Cyberpunk Radio",
            hybridContextUri = "spotify:collection:tracks",
            hybridContextName = "Любимые треки",
            knownContextName = lookup,
        )
        assertEquals("spotify:playlist:real123", uri4)
        assertEquals("Cyberpunk Radio", name4)
    }

    @Test
    fun `decidePreviousAction and hybrid index transitions handle under 3s and at or after 3s cleanly`() {
        assertEquals(PreviousStepAction.GO_PREVIOUS, decidePreviousAction(0L))
        assertEquals(PreviousStepAction.GO_PREVIOUS, decidePreviousAction(2_999L))
        assertEquals(PreviousStepAction.RESTART_CURRENT, decidePreviousAction(3_000L))
        assertEquals(PreviousStepAction.RESTART_CURRENT, decidePreviousAction(5_000L))

        // Hybrid sequence: Fiery (0) -> City Ruins (1) -> Flower (2) -> Purple (3) -> back to Flower (2)
        assertEquals(2, OfflineSwitchLogic.previousHybridIndex(currentIndex = 3, size = 4, repeatAll = false))
        assertEquals(1, OfflineSwitchLogic.previousHybridIndex(currentIndex = 2, size = 4, repeatAll = false))
        assertEquals(-1, OfflineSwitchLogic.previousHybridIndex(currentIndex = 0, size = 4, repeatAll = false))
        assertEquals(3, OfflineSwitchLogic.previousHybridIndex(currentIndex = 0, size = 4, repeatAll = true))

        assertEquals(3, OfflineSwitchLogic.nextHybridIndex(currentIndex = 2, size = 4, repeatAll = false))
        assertEquals(-1, OfflineSwitchLogic.nextHybridIndex(currentIndex = 3, size = 4, repeatAll = false))
        assertEquals(0, OfflineSwitchLogic.nextHybridIndex(currentIndex = 3, size = 4, repeatAll = true))
    }

    @Test
    fun `paused load control policy avoids unnecessary upstream fetch while keeping playback buffer tuned`() {
        val policy = DEFAULT_LOCAL_BUFFER_POLICY
        assertTrue(policy.minBufferMs in 25_000..35_000)
        assertTrue(policy.maxBufferMs >= 60_000)
        assertTrue(policy.bufferForPlaybackMs in 1_000..1_500)
        assertTrue(policy.bufferForPlaybackAfterRebufferMs in 2_000..3_000)

        // While playing: always allowed to fill up to maxBufferMs.
        assertTrue(shouldContinueLoadingWhilePaused(playWhenReady = true, bufferedDurationMs = 45_000L))
        // While paused with <15s buffered: may finish small initial buffer.
        assertTrue(shouldContinueLoadingWhilePaused(playWhenReady = false, bufferedDurationMs = 4_000L))
        // While paused with >=15s buffered: stop loading so VPN/HTTP stream isn't reopened on pause.
        assertFalse(shouldContinueLoadingWhilePaused(playWhenReady = false, bufferedDurationMs = 15_000L))
        assertFalse(shouldContinueLoadingWhilePaused(playWhenReady = false, bufferedDurationMs = 25_000L))
    }

    @Test
    fun `YtmAudioResolver codec and bitrate fallback exposes clean YT Music quality label`() {
        assertEquals("opus", YtmAudioResolver.resolveCodecName(rawCodec = null, mimeType = "audio/webm", suffix = null))
        assertEquals("aac", YtmAudioResolver.resolveCodecName(rawCodec = "mp4a.40.2", mimeType = "audio/mp4", suffix = null))
        assertEquals("YouTube Music · OPUS 131 kbit/s", YtmAudioResolver.buildYtmSourceLabel("opus", 131))
        assertEquals("YouTube Music · AAC 256 kbit/s", YtmAudioResolver.buildYtmSourceLabel("aac", 256))
        assertEquals("YouTube Music · OPUS", YtmAudioResolver.buildYtmSourceLabel("opus", null))

        // Engine cache enrichment when initial stream header missed codec & bitrate (e.g. A Like Supreme).
        val engine = YtmResolverEngine(
            hasAudioExtension = { false },
            askExtension = { _, _ -> null },
            fetchYoutube = { id, _, _ ->
                AudioStream(
                    url = "https://yt.example/$id",
                    headers = emptyMap(),
                    mimeType = null,
                    durationMs = 220_000L,
                    providerId = "ytmusic",
                    codec = null,
                    source = "YouTube Music",
                )
            },
        )
        val initial = engine.resolveBlocking(YtmTrackRequest("vidSupreme1", title = "A Like Supreme"))
        assertEquals("YouTube Music", initial?.source)

        val updated = engine.updateCached(
            "vidSupreme1",
            initial!!.copy(
                codec = "opus",
                mimeType = "audio/opus",
                source = YtmAudioResolver.buildYtmSourceLabel("opus", 134),
            ),
        )
        assertTrue(updated)
        assertEquals("YouTube Music · OPUS 134 kbit/s", engine.streamOf("vidSupreme1")?.source)
        assertEquals("opus", engine.streamOf("vidSupreme1")?.codec)
    }

    @Test
    fun `findDownloadedInDirection picks nearest downloaded track in step direction for A-B-C-D hybrid queue`() {
        // Queue: A(dl=0), B(online=1), C(online=2), D(dl=3)
        val downloaded = setOf(0, 3)

        // Losing network on B -> Next steps to C(2), which is unavailable -> jumps forward to D(3).
        assertEquals(
            3,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 2,
                direction = +1,
                repeatAll = false,
                isDownloaded = { it in downloaded },
            ),
        )
        // Previous from C(2) steps to B(1), which is unavailable -> jumps backward to A(0).
        assertEquals(
            0,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 1,
                direction = -1,
                repeatAll = false,
                isDownloaded = { it in downloaded },
            ),
        )
        // Direct user selection (direction = 0) of unavailable track never silently jumps to A or D.
        assertNull(
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 1,
                direction = 0,
                repeatAll = true,
                isDownloaded = { it in downloaded },
            ),
        )
        assertEquals(
            OfflineSwitchLogic.HybridSource.UNAVAILABLE_OFFLINE,
            OfflineSwitchLogic.resolveTrackSource(online = false, preferOffline = true, isDownloaded = false),
        )
    }

    @Test
    fun `findDownloadedInDirection respects repeatAll boundaries, duplicates, and empty or invalid inputs`() {
        // repeatAll off vs on at end boundary: [A(dl), B(online), C(online), D(online)]
        assertNull(
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 3,
                direction = +1,
                repeatAll = false,
                isDownloaded = { it == 0 },
            ),
        )
        assertEquals(
            0,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 3,
                direction = +1,
                repeatAll = true,
                isDownloaded = { it == 0 },
            ),
        )

        // repeatAll off vs on at start boundary: [A(online), B(online), C(dl), D(online)]
        assertNull(
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 0,
                direction = -1,
                repeatAll = false,
                isDownloaded = { it == 2 },
            ),
        )
        assertEquals(
            2,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 0,
                direction = -1,
                repeatAll = true,
                isDownloaded = { it == 2 },
            ),
        )

        // Duplicate entries: [A(dl), B(online), A(dl), C(online), D(dl)]
        val dupDownloaded = setOf(0, 2, 4)
        assertEquals(
            2,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 5,
                currentIndex = 1,
                direction = +1,
                repeatAll = false,
                isDownloaded = { it in dupDownloaded },
            ),
        )
        assertEquals(
            2,
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 5,
                currentIndex = 3,
                direction = -1,
                repeatAll = false,
                isDownloaded = { it in dupDownloaded },
            ),
        )

        // Zero downloaded tracks: terminates in one bounded pass (at most size - 1 checks).
        var checks = 0
        assertNull(
            OfflineSwitchLogic.findDownloadedInDirection(
                size = 4,
                currentIndex = 1,
                direction = +1,
                repeatAll = true,
                isDownloaded = {
                    checks++
                    false
                },
            ),
        )
        assertEquals(3, checks)

        // Empty, single-item, and out-of-bounds indices.
        assertNull(OfflineSwitchLogic.findDownloadedInDirection(0, 0, +1, true) { true })
        assertNull(OfflineSwitchLogic.findDownloadedInDirection(1, 0, +1, true) { true })
        assertNull(OfflineSwitchLogic.findDownloadedInDirection(1, 0, -1, true) { true })
        assertNull(OfflineSwitchLogic.findDownloadedInDirection(4, -1, +1, true) { true })
        assertNull(OfflineSwitchLogic.findDownloadedInDirection(4, 4, -1, true) { true })
    }

    @Test
    fun `resolvePreviousCommand enforces 3000ms threshold, double-tap restart-then-prev, and cancels pending Next`() {
        // 2,999 ms -> GO_PREVIOUS (uniformly for Spotify, YTM, local, MediaSession, headset)
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.GO_PREVIOUS, OnlinePlaybackLogic.resolvePreviousCommand(2_999L, pendingSkips = 0))
        // 3,000 ms & 3,001 ms -> SEEK_TO_ZERO (must NOT call api.player.previous())
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.SEEK_TO_ZERO, OnlinePlaybackLogic.resolvePreviousCommand(3_000L, pendingSkips = 0))
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.SEEK_TO_ZERO, OnlinePlaybackLogic.resolvePreviousCommand(3_001L, pendingSkips = 0))

        // Double tap from >= 3_000 ms: 1st tap -> SEEK_TO_ZERO resets position to 0 -> 2nd tap at 0 ms -> GO_PREVIOUS
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.SEEK_TO_ZERO, OnlinePlaybackLogic.resolvePreviousCommand(12_000L, pendingSkips = 0))
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.GO_PREVIOUS, OnlinePlaybackLogic.resolvePreviousCommand(0L, pendingSkips = 0))

        // Pending Next in burst -> CANCEL_PENDING_NEXT regardless of position
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.CANCEL_PENDING_NEXT, OnlinePlaybackLogic.resolvePreviousCommand(15_000L, pendingSkips = 1))
        assertEquals(OnlinePlaybackLogic.PreviousDispatchCommand.CANCEL_PENDING_NEXT, OnlinePlaybackLogic.resolvePreviousCommand(1_000L, pendingSkips = 2))
    }

    @Test
    fun `resolveCardNotification propagates adStatusActive on empty history and A-to-B ad break without leaking cover`() {
        // 1. Cold start with empty history + ad break -> adStatusActive=true, no fake music card, id=AD_ID
        val emptyAd = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = true,
            adLabel = "Реклама",
            incomingId = "",
            incomingTitle = "",
            incomingArtist = "",
            incomingAlbum = "",
            incomingCoverUrl = null,
            incomingDurationMs = 0L,
            incomingPositionMs = 0L,
            incomingPlaying = false,
            incomingBuffering = false,
            incomingLiked = false,
            incomingEpisode = false,
            lastMusicalCard = OnlinePlaybackLogic.MusicalCardSnapshot(),
            lastNonAdCoverTrackId = "",
            lastNonAdCoverUrl = null,
        )
        assertTrue(emptyAd.adStatusActive)
        assertFalse(emptyAd.hasMusicalCard)
        assertEquals(app.myspoti.host.android.NowPlayingInfo.AD_ID, emptyAd.id)

        // 2. Track A -> Ad break -> Track B (no cover yet): A's cover MUST NOT return under B's ID!
        val trackA = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = false,
            adLabel = "Реклама",
            incomingId = "spotify:track:A",
            incomingTitle = "Song A",
            incomingArtist = "Artist A",
            incomingAlbum = "Album A",
            incomingCoverUrl = "https://img/A.jpg",
            incomingDurationMs = 180_000L,
            incomingPositionMs = 90_000L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = true,
            incomingEpisode = false,
            lastMusicalCard = emptyAd.updatedLastCard,
            lastNonAdCoverTrackId = "",
            lastNonAdCoverUrl = null,
        )
        assertFalse(trackA.adStatusActive)
        assertEquals("https://img/A.jpg", trackA.coverUrl)

        val adAfterA = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = true,
            adLabel = "Реклама",
            incomingId = "spotify:ad:1",
            incomingTitle = "Ad",
            incomingArtist = "",
            incomingAlbum = "",
            incomingCoverUrl = null,
            incomingDurationMs = 30_000L,
            incomingPositionMs = 5_000L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = false,
            incomingEpisode = false,
            lastMusicalCard = trackA.updatedLastCard,
            lastNonAdCoverTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://img/A.jpg",
        )
        assertTrue(adAfterA.adStatusActive)
        assertEquals("spotify:track:A", adAfterA.id)

        val trackBWithoutCover = OnlinePlaybackLogic.resolveCardNotification(
            adPlaying = false,
            adLabel = "Реклама",
            incomingId = "spotify:track:B",
            incomingTitle = "Song B",
            incomingArtist = "Artist B",
            incomingAlbum = "Album B",
            incomingCoverUrl = null,
            incomingDurationMs = 200_000L,
            incomingPositionMs = 1_000L,
            incomingPlaying = true,
            incomingBuffering = false,
            incomingLiked = false,
            incomingEpisode = false,
            lastMusicalCard = adAfterA.updatedLastCard,
            lastNonAdCoverTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://img/A.jpg",
        )
        assertFalse(trackBWithoutCover.adStatusActive)
        assertEquals("spotify:track:B", trackBWithoutCover.id)
        assertNull("Track B without cover must never inherit Track A's cover!", trackBWithoutCover.coverUrl)
    }

    @Test
    fun `audit 4 savedFlags map preserves per-URI flags across reordered concurrent requests and duplicates`() = kotlinx.coroutines.runBlocking {
        var backendCalls = 0
        val coalescer = OnlinePlaybackLogic.SavedFlagsCoalescer()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val fetcher: suspend (List<String>) -> List<Boolean> = { distinctUris ->
            backendCalls++
            distinctUris.map { it == "spotify:track:A" }
        }

        val flagsAB = coalescer.resolve(listOf("spotify:track:A", "spotify:track:B"), scope, fetcher)!!
        val flagsBA = coalescer.resolve(listOf("spotify:track:B", "spotify:track:A"), scope, fetcher)!!
        val flagsDup = coalescer.resolve(listOf("spotify:track:B", "spotify:track:A", "spotify:track:B"), scope, fetcher)!!

        assertEquals(listOf(true, false), flagsAB)
        assertEquals(listOf(false, true), flagsBA)
        assertEquals(listOf(false, true, false), flagsDup)
    }
}
