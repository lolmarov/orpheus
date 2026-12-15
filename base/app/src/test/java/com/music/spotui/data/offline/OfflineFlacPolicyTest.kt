package com.music.spotui.data.offline

import app.myspoti.extensions.DownloadFile
import app.myspoti.extensions.Outcome
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.FlacFallbackMode
import com.music.spotui.extensions.Extensions
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineFlacPolicyTest {
    private fun file(format: String, bits: Int? = null, isrc: Boolean = false) = DownloadFile(
        url = "https://example.com/x.$format",
        manifest = null,
        headers = emptyMap(),
        format = format,
        bitDepth = bits,
        sampleRate = null,
        sizeHint = null,
        provider = "TestProvider",
        isrcMatched = isrc,
    )

    @Test
    fun flacFallbackModeDefaultsToCompressFallbackAndParsesStrict() {
        assertEquals(FlacFallbackMode.COMPRESS_FALLBACK, FlacFallbackMode.of(null))
        assertEquals(FlacFallbackMode.COMPRESS_FALLBACK, FlacFallbackMode.of("unknown"))
        assertEquals(FlacFallbackMode.COMPRESS_FALLBACK, FlacFallbackMode.of("compress_fallback"))
        assertEquals(FlacFallbackMode.SKIP_STRICT, FlacFallbackMode.of("skip_strict"))
    }

    @Test
    fun strictFlacModeRejectsLossyOffersInDownloadFitAndOrder() {
        val offers = listOf(
            listOf(file("m4a"), file("mp3"), file("flac", 16)),
            listOf(file("flac", 24, isrc = true)),
        )

        // Default best-available mode keeps lossy after FLAC.
        assertTrue(OfflineDownloader.downloadFit(DownloadQuality.FLAC, file("m4a"), FlacFallbackMode.COMPRESS_FALLBACK) > 0)
        val fallbackOrder = OfflineDownloader.downloadOrder(DownloadQuality.FLAC, offers, FlacFallbackMode.COMPRESS_FALLBACK)
        assertEquals(listOf("flac", "flac", "m4a", "mp3"), fallbackOrder.map { it.second.format })

        // Strict mode forbids lossy files completely.
        assertEquals(0, OfflineDownloader.downloadFit(DownloadQuality.FLAC, file("m4a"), FlacFallbackMode.SKIP_STRICT))
        assertEquals(0, OfflineDownloader.downloadFit(DownloadQuality.FLAC, file("mp3"), FlacFallbackMode.SKIP_STRICT))
        val strictOrder = OfflineDownloader.downloadOrder(DownloadQuality.FLAC, offers, FlacFallbackMode.SKIP_STRICT)
        assertEquals(listOf("flac", "flac"), strictOrder.map { it.second.format })
    }

    @Test
    fun strictFlacModeBlocksDirectYtmFallbackPath() {
        assertFalse(OfflineDownloader.allowsDirectYtmFallback(DownloadQuality.FLAC, FlacFallbackMode.SKIP_STRICT))
        assertTrue(OfflineDownloader.allowsDirectYtmFallback(DownloadQuality.FLAC, FlacFallbackMode.COMPRESS_FALLBACK))
        assertTrue(OfflineDownloader.allowsDirectYtmFallback(DownloadQuality.LOSSY, FlacFallbackMode.SKIP_STRICT))
    }

    @Test
    fun offlineTrackPersistsRealCodecLabelAndFlacMissReason() {
        val track = OfflineTrack(
            trackId = "ytm:abc123",
            title = "Song",
            artist = "Artist",
            album = "Album",
            albumId = "alb",
            durationMs = 200_000L,
            coverUrl = "",
            file = "ytm_abc123.opus",
            cover = "",
            source = "YouTube Music",
            verified = true,
            bytes = 4_000_000L,
            addedAt = 1_000L,
            formatLabel = "OPUS",
            flacMissReason = FlacMissReason.TIMEOUT,
        )
        val restored = OfflineTrack.fromJson(track.toJson())
        assertEquals("OPUS", restored.formatLabel)
        assertEquals("OPUS", restored.actualCodecLabel)
        assertFalse(restored.isFlac)
        assertEquals(FlacMissReason.TIMEOUT, restored.flacMissReason)

        // Legacy entries without new fields stay compatible and derive real codec from file extension (not hardcoded AAC).
        val legacyMp3 = OfflineTrack.fromJson(JSONObject().put("id", "t1").put("file", "t1.mp3"))
        assertEquals("MP3", legacyMp3.actualCodecLabel)
        assertEquals(FlacMissReason.NONE, legacyMp3.flacMissReason)
        assertFalse(legacyMp3.isFlac)

        val legacyFlac = OfflineTrack.fromJson(JSONObject().put("id", "t2").put("file", "t2.flac"))
        assertEquals("FLAC", legacyFlac.actualCodecLabel)
        assertTrue(legacyFlac.isFlac)

        // Never fake FLAC for lossy mime/container.
        assertEquals("OPUS", OfflineStore.codecLabelFor("webm", "audio/opus"))
        assertEquals("VORBIS", OfflineStore.codecLabelFor("ogg", "audio/vorbis"))
        assertEquals("AAC", OfflineStore.codecLabelFor("m4a", "audio/mp4a-latm"))
        assertEquals("MP3", OfflineStore.codecLabelFor("mp3", "audio/mpeg"))
    }

    @Test
    fun extensionsClassifyDownloadOutcomesDistinguishesNoOfferFileRejectedAndFailures() {
        val noOffer = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.NotFound, Outcome.QualityUnavailable(listOf("small"))),
            hadAnyOffer = false,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = true,
        )
        assertEquals(FlacMissReason.NO_OFFER, noOffer.missReason)
        assertFalse(noOffer.allProvidersRequireAuth)

        val rejected = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.Found),
            hadAnyOffer = true,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = true,
        )
        assertEquals(FlacMissReason.FILE_REJECTED, rejected.missReason)

        val rateLimited = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.RateLimited(5_000L)),
            hadAnyOffer = false,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = true,
        )
        assertEquals(FlacMissReason.RATE_LIMITED, rateLimited.missReason)

        val timeout = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.Network("timeout")),
            hadAnyOffer = false,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = true,
        )
        assertEquals(FlacMissReason.TIMEOUT, timeout.missReason)

        val allAuth = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.SignIn("token expired"), Outcome.SignIn("login")),
            hadAnyOffer = false,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = true,
        )
        assertEquals(FlacMissReason.AUTH_REQUIRED, allAuth.missReason)
        assertTrue(allAuth.allProvidersRequireAuth)

        val offline = Extensions.classifyDownloadOutcomes(
            outcomes = listOf(Outcome.Network("no route")),
            hadAnyOffer = false,
            notAskedReasons = emptyList(),
            hasOnlineNetwork = false,
        )
        assertEquals(FlacMissReason.OFFLINE, offline.missReason)
    }

    @Test
    fun limitedOneRetryOnWorkingNetworkRespectsCancellation() {
        assertTrue(OfflineDownloader.shouldRetryTransient(FlacMissReason.TIMEOUT, priorRetries = 0, networkWorking = true, cancelled = false))
        assertTrue(OfflineDownloader.shouldRetryTransient(FlacMissReason.RATE_LIMITED, priorRetries = 0, networkWorking = true, cancelled = false))
        assertFalse(OfflineDownloader.shouldRetryTransient(FlacMissReason.TIMEOUT, priorRetries = 1, networkWorking = true, cancelled = false))
        assertFalse(OfflineDownloader.shouldRetryTransient(FlacMissReason.TIMEOUT, priorRetries = 0, networkWorking = false, cancelled = false))
        assertFalse(OfflineDownloader.shouldRetryTransient(FlacMissReason.TIMEOUT, priorRetries = 0, networkWorking = true, cancelled = true))
        assertFalse(OfflineDownloader.shouldRetryTransient(FlacMissReason.NO_OFFER, priorRetries = 0, networkWorking = true, cancelled = false))
        assertFalse(OfflineDownloader.shouldRetryTransient(FlacMissReason.AUTH_REQUIRED, priorRetries = 0, networkWorking = true, cancelled = false))
    }

    @Test
    fun massFlacFailureThresholdRequiresThreeDistinctTracksAndDoesNotCountSameTrackRetries() {
        val monitor = FlacHealthMonitor()

        // Same track retried 3 times must NOT trigger mass failure alert.
        repeat(3) { i ->
            val update = monitor.record(
                trackId = "t1",
                savedFile = true,
                isFlac = false,
                codecLabel = "OPUS",
                missReason = FlacMissReason.TIMEOUT,
                networkWorking = true,
                nowMs = 1_000L + i * 1_000L,
            )
            assertNull(update.alert)
            assertFalse(update.shouldPostNotification)
        }
        assertEquals(1, monitor.state().compressedCount)
        assertEquals(mapOf("OPUS" to 1), monitor.state().compressedByCodec)

        // 2nd distinct track technical failure -> still below threshold of 3.
        val second = monitor.record(
            trackId = "t2",
            savedFile = true,
            isFlac = false,
            codecLabel = "AAC",
            missReason = FlacMissReason.FILE_REJECTED,
            networkWorking = true,
            nowMs = 5_000L,
        )
        assertNull(second.alert)

        // 3rd distinct track technical failure -> triggers ONCE even though compressed copies were saved.
        val third = monitor.record(
            trackId = "t3",
            savedFile = true,
            isFlac = false,
            codecLabel = "OPUS",
            missReason = FlacMissReason.RATE_LIMITED,
            networkWorking = true,
            nowMs = 8_000L,
        )
        assertEquals(FlacAlertKind.MASS_TECHNICAL_FAILURE, third.alert?.kind)
        assertTrue(third.shouldPostNotification)
        assertEquals(setOf("t1", "t2", "t3"), third.alert?.affectedTrackIds)

        // 4th failure does NOT spam another notification.
        val fourth = monitor.record(
            trackId = "t4",
            savedFile = false,
            isFlac = false,
            codecLabel = null,
            missReason = FlacMissReason.TIMEOUT,
            networkWorking = true,
            nowMs = 10_000L,
        )
        assertEquals(FlacAlertKind.MASS_TECHNICAL_FAILURE, fourth.alert?.kind)
        assertFalse(fourth.shouldPostNotification)
        assertEquals(3, fourth.summary.compressedCount)
        assertEquals(1, fourth.summary.unavailableCount)
        assertEquals(mapOf("OPUS" to 2, "AAC" to 1), fourth.summary.compressedByCodec)
    }

    @Test
    fun allProvidersAuthRequiredAlertsImmediatelyAndOfflineNeverTriggersSourceFailure() {
        val monitor = FlacHealthMonitor()

        // Offline errors across 5 distinct tracks must NOT trigger mass FLAC failure.
        for (i in 1..5) {
            val res = monitor.record(
                trackId = "off_$i",
                savedFile = false,
                isFlac = false,
                codecLabel = null,
                missReason = FlacMissReason.OFFLINE,
                networkWorking = false,
                nowMs = 1_000L * i,
            )
            assertNull(res.alert)
        }

        // All providers require auth -> immediate alert on first track!
        val authRes = monitor.record(
            trackId = "auth_1",
            savedFile = false,
            isFlac = false,
            codecLabel = null,
            missReason = FlacMissReason.AUTH_REQUIRED,
            allProvidersRequireAuth = true,
            networkWorking = true,
            nowMs = 10_000L,
        )
        assertEquals(FlacAlertKind.AUTH_REQUIRED, authRes.alert?.kind)
        assertTrue(authRes.shouldPostNotification)
    }

    @Test
    fun tenConsecutiveTracksWithoutFlacShowsCautiousWarningAndRecoveryKeepsAffectedTracksUpgradeable() {
        val monitor = FlacHealthMonitor()

        for (i in 1..9) {
            val res = monitor.record(
                trackId = "no_$i",
                savedFile = true,
                isFlac = false,
                codecLabel = "AAC",
                missReason = FlacMissReason.NO_OFFER,
                networkWorking = true,
                nowMs = 1_000L * i,
            )
            assertNull(res.alert)
        }

        val tenth = monitor.record(
            trackId = "no_10",
            savedFile = true,
            isFlac = false,
            codecLabel = "AAC",
            missReason = FlacMissReason.NO_OFFER,
            networkWorking = true,
            nowMs = 10_000L,
        )
        assertNotNull(tenth.alert)
        assertEquals(FlacAlertKind.TEN_CONSECUTIVE_WITHOUT_FLAC, tenth.alert?.kind)
        assertTrue(tenth.alert!!.headline.contains("Последние 10 треков сохранены без FLAC"))
        assertTrue(tenth.shouldPostNotification)

        // When FLAC succeeds on track 11, alert clears (restored = true) while affected tracks remain available for targeted upgrade.
        val recovered = monitor.record(
            trackId = "ok_11",
            savedFile = true,
            isFlac = true,
            codecLabel = "FLAC",
            missReason = FlacMissReason.NONE,
            networkWorking = true,
            nowMs = 11_000L,
        )
        assertNull(recovered.alert)
        assertTrue(recovered.summary.restored)
        assertEquals(1, recovered.summary.flacCount)
        assertEquals(10, recovered.summary.compressedCount)
        assertEquals(10, recovered.summary.affectedTrackIds.size)

        // Strict mode never marks a compressed copy as upgraded FLAC.
        assertFalse(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = false, strictMode = true))
        assertTrue(OfflineDownloader.canMarkAsUpgradedFlac(savedIsFlac = true, strictMode = true))
    }
}
