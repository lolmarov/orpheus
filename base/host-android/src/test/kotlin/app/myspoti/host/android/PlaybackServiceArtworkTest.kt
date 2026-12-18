package app.myspoti.host.android

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackServiceArtworkTest {

    private data class FakeArt(val name: String, var recycled: Boolean = false)

    private fun track(
        id: String,
        title: String = "Title $id",
        coverUrl: String? = "https://i.scdn.co/image/$id",
        playing: Boolean = true,
        adStatusActive: Boolean = false,
    ) = NowPlayingInfo(
        id = id,
        title = title,
        artist = "Artist $id",
        album = "Album $id",
        coverUrl = coverUrl,
        durationMs = 200_000L,
        positionMs = 0L,
        playing = playing,
        adStatusActive = adStatusActive,
    )

    private fun newCoordinator(lru: MutableMap<String, FakeArt> = LinkedHashMap()): CoverArtCoordinator<FakeArt> =
        CoverArtCoordinator(
            normalizeUrl = Covers::large,
            isValidArt = { !it.recycled },
            lruGet = { lru[it] },
            lruPut = { url, art -> lru[url] = art },
        )

    @Test
    fun blankTitleWithNonEmptyDifferentTrackIdNeverInheritsPreviousCover() {
        val resolved = MediaSessionCoverLogic.resolveTransientCoverUrl(
            id = "spotify:track:B",
            title = "",
            coverUrl = null,
            lastNonAdTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
        )
        assertNull(
            "Non-empty different track ID with blank title must NEVER inherit track A's cover",
            resolved,
        )
    }

    @Test
    fun blankTitleWithWhitespaceAndDifferentTrackIdNeverInheritsPreviousCover() {
        val resolved = MediaSessionCoverLogic.resolveTransientCoverUrl(
            id = "ytm:B123",
            title = "   ",
            coverUrl = "",
            lastNonAdTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
        )
        assertNull(resolved)
    }

    @Test
    fun sameTrackIdWithMissingCoverPreservesCoverUrl() {
        val resolved = MediaSessionCoverLogic.resolveTransientCoverUrl(
            id = "spotify:track:A",
            title = "",
            coverUrl = null,
            lastNonAdTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
        )
        assertEquals("https://i.scdn.co/image/coverA", resolved)
    }

    @Test
    fun blankIdAndBlankTitlePreservesCoverForTransientGlitch() {
        val resolved = MediaSessionCoverLogic.resolveTransientCoverUrl(
            id = "",
            title = "  ",
            coverUrl = null,
            lastNonAdTrackId = "spotify:track:A",
            lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
        )
        assertEquals("https://i.scdn.co/image/coverA", resolved)
    }

    @Test
    fun adTrackAndAdStatusActiveNeverInheritPreviousSongCover() {
        assertNull(
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = NowPlayingInfo.AD_ID,
                title = "",
                coverUrl = null,
                lastNonAdTrackId = "spotify:track:A",
                lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
            )
        )
        assertNull(
            MediaSessionCoverLogic.resolveTransientCoverUrl(
                id = "spotify:track:A",
                title = "Title A",
                coverUrl = null,
                lastNonAdTrackId = "spotify:track:A",
                lastNonAdCoverUrl = "https://i.scdn.co/image/coverA",
                adStatusActive = true,
            )
        )
    }

    @Test
    fun trackACachedThenTrackBMissesLruPublishesBWithoutStaleArtAndFetchesBOnce() {
        val lru = LinkedHashMap<String, FakeArt>()
        val coord = newCoordinator(lru)
        val artA = FakeArt("bitmapA")
        val artB = FakeArt("bitmapB")
        val fetchRequests = mutableListOf<Pair<String, Long>>()

        // 1. Track A arrives and finishes loading
        val snapA1 = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d00001e02aaaa"))
        assertNull(snapA1.art)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273aaaa", snapA1.fetchUrl)
        fetchRequests += snapA1.fetchUrl!! to snapA1.fetchGeneration
        assertTrue(coord.onFetchCompleted(snapA1.fetchUrl!!, snapA1.fetchGeneration, artA))
        assertEquals(artA, coord.artFor(snapA1.info.coverUrl))

        // 2. Track B (AIZO) arrives and misses LRU -> must immediately publish B with NULL art (never artA!)
        val snapB1 = coord.onTrackState(track("B", title = "AIZO", coverUrl = "https://i.scdn.co/image/ab67616d00001e02bbbb"))
        assertEquals("AIZO", snapB1.info.title)
        assertNull("Cache miss for B must NEVER inherit track A's bitmap", snapB1.art)
        assertNull("Notification/metadata artFor B must also be null during fetch", coord.artFor(snapB1.info.coverUrl))
        assertEquals("https://i.scdn.co/image/ab67616d0000b273bbbb", snapB1.fetchUrl)
        fetchRequests += snapB1.fetchUrl!! to snapB1.fetchGeneration

        // Re-pushing B (e.g. position/buffering update while B is in-flight) must not launch duplicate fetch
        val snapBPositionTick = coord.onTrackState(track("B", title = "AIZO", coverUrl = "https://i.scdn.co/image/ab67616d00001e02bbbb"))
        assertNull(snapBPositionTick.art)
        assertNull(snapBPositionTick.fetchUrl)
        assertEquals(2, fetchRequests.size)

        // 3. B fetch completes -> atomic update publishes B's bitmap
        assertTrue(coord.onFetchCompleted(snapB1.fetchUrl!!, snapB1.fetchGeneration, artB))
        assertEquals(artB, coord.artFor(snapB1.info.coverUrl))
        val snapB2 = coord.onTrackState(track("B", title = "AIZO", coverUrl = "https://i.scdn.co/image/ab67616d00001e02bbbb"))
        assertEquals(artB, snapB2.art)
        assertNull(snapB2.fetchUrl)
    }

    @Test
    fun trackBHitsLruImmediatelyWithoutNetworkRequest() {
        val lru = LinkedHashMap<String, FakeArt>()
        val artB = FakeArt("bitmapB")
        lru["https://i.scdn.co/image/ab67616d0000b273bbbb"] = artB
        val coord = newCoordinator(lru)

        val snapB = coord.onTrackState(track("B", coverUrl = "https://i.scdn.co/image/ab67616d00001e02bbbb"))
        assertEquals(artB, snapB.art)
        assertNull(snapB.fetchUrl)
        assertEquals(artB, coord.artFor(snapB.info.coverUrl))
    }

    @Test
    fun sharedAlbumCoverUrlAcrossDifferentTracksReusesExactConfirmedBitmap() {
        val coord = newCoordinator()
        val sharedArt = FakeArt("sharedAlbum")
        val sharedUrl = "https://i.scdn.co/image/ab67616d0000b273shared"

        val snapA = coord.onTrackState(track("A", coverUrl = sharedUrl))
        assertTrue(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, sharedArt))

        val snapB = coord.onTrackState(track("B", coverUrl = sharedUrl))
        assertEquals(sharedArt, snapB.art)
        assertNull(snapB.fetchUrl)
    }

    @Test
    fun emptyCoverUrlForNewTrackClearsStaleArtImmediately() {
        val coord = newCoordinator()
        val artA = FakeArt("bitmapA")
        val snapA = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        assertTrue(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, artA))

        val snapB = coord.onTrackState(track("B", title = "", coverUrl = ""))
        assertNull(snapB.info.coverUrl)
        assertNull(snapB.art)
        assertNull(snapB.fetchUrl)
        assertNull(coord.loadedCoverArt)
    }

    @Test
    fun sameTrackCoverChangeClearsOldArtAndFetchesNewUrl() {
        val coord = newCoordinator()
        val art1 = FakeArt("art1")
        val art2 = FakeArt("art2")

        val snap1 = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273one"))
        assertTrue(coord.onFetchCompleted(snap1.fetchUrl!!, snap1.fetchGeneration, art1))

        val snap2 = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273two"))
        assertNull(snap2.art)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273two", snap2.fetchUrl)
        assertTrue(coord.onFetchCompleted(snap2.fetchUrl!!, snap2.fetchGeneration, art2))
        assertEquals(art2, coord.artFor(snap2.info.coverUrl))
    }

    @Test
    fun lateCallbackForTrackAAfterSwitchingToCIsIgnored() {
        val lru = LinkedHashMap<String, FakeArt>()
        val coord = newCoordinator(lru)
        val artA = FakeArt("bitmapA")
        val artC = FakeArt("bitmapC")

        val snapA = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        val snapB = coord.onTrackState(track("B", coverUrl = "https://i.scdn.co/image/ab67616d0000b273bbbb"))
        val snapC = coord.onTrackState(track("C", coverUrl = "https://i.scdn.co/image/ab67616d0000b273cccc"))

        assertTrue(snapB.cancelInFlight)
        assertTrue(snapC.cancelInFlight)

        // Late callback for A completes after C is active -> must return false and NOT replace C's state
        assertFalse(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, artA))
        assertNull(coord.loadedCoverArt)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273cccc", coord.requestedCoverUrl)

        // C completes -> accepted
        assertTrue(coord.onFetchCompleted(snapC.fetchUrl!!, snapC.fetchGeneration, artC))
        assertEquals(artC, coord.artFor(snapC.info.coverUrl))
    }

    @Test
    fun fetchFailureForBKeepsMetadataCleanWithNullArtAndNeverRestoresA() {
        val coord = newCoordinator()
        val artA = FakeArt("bitmapA")

        val snapA = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        assertTrue(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, artA))

        val snapB = coord.onTrackState(track("B", coverUrl = "https://i.scdn.co/image/ab67616d0000b273bbbb"))
        assertNull(snapB.art)
        assertFalse(coord.onFetchCompleted(snapB.fetchUrl!!, snapB.fetchGeneration, null))
        assertNull(coord.artFor(snapB.info.coverUrl))
        assertNull(coord.loadedCoverArt)
    }

    @Test
    fun adBreakClearsArtAndReturningToTrackARestoresTrackACover() {
        val coord = newCoordinator()
        val artA = FakeArt("bitmapA")

        val snapA = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        assertTrue(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, artA))

        // Ad break via AD_ID without cover
        val snapAd = coord.onTrackState(track(NowPlayingInfo.AD_ID, title = "Advertisement", coverUrl = null))
        assertNull(snapAd.art)
        assertNull(snapAd.info.coverUrl)

        // Ad break via adStatusActive = true even if musical track id/title carried over
        val snapAdFlag = coord.onTrackState(track("A", title = "Title A", coverUrl = null, playing = false, adStatusActive = true))
        assertNull(snapAdFlag.art)
        assertNull(snapAdFlag.info.coverUrl)
        assertTrue(snapAdFlag.info.makesSound)

        // Return to A (even with transient null cover) -> restores A's cover URL and cached art
        val snapReturnA = coord.onTrackState(track("A", title = "Title A", coverUrl = null))
        assertEquals("https://i.scdn.co/image/ab67616d0000b273aaaa", snapReturnA.info.coverUrl)
        assertEquals(artA, snapReturnA.art)
        assertNull(snapReturnA.fetchUrl)
    }

    @Test
    fun recycledBitmapIsDroppedAndRefetched() {
        val coord = newCoordinator()
        val artA = FakeArt("bitmapA")
        val snapA = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        assertTrue(coord.onFetchCompleted(snapA.fetchUrl!!, snapA.fetchGeneration, artA))

        artA.recycled = true
        val snapNext = coord.onTrackState(track("A", coverUrl = "https://i.scdn.co/image/ab67616d0000b273aaaa"))
        assertNull(snapNext.art)
        assertEquals("https://i.scdn.co/image/ab67616d0000b273aaaa", snapNext.fetchUrl)
    }
}
