package com.music.spotui.data.offline

import app.myspoti.extensions.Outcome
import com.music.spotui.data.preferences.DownloadQuality
import com.music.spotui.data.preferences.FlacFallbackMode
import com.music.spotui.extensions.Extensions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchFlacOutage500Test {
    private fun req(i: Int, ytm: Boolean = i % 2 == 0) = OfflineDownloader.Request(
        trackId = if (ytm) "ytm:vid_$i" else "sp_track_$i",
        title = "Track $i",
        artist = "Artist $i",
        album = "Album",
        albumId = "alb_1",
        durationMs = 200_000L,
        coverUrl = "",
        quality = DownloadQuality.FLAC.name,
    )

    @Test
    fun fiveHundredTrackBatchWithOutageNeverSilentlyDowngradesToAacAndProducesOneBanner() {
        val tracker = FlacOutageBatchTracker()
        var flacDownloaded = 0
        var silentAacDowngrades = 0

        // Simulate 500-track batch: 50 tracks rescued by independent FLAC (Qobuz),
        // 450 tracks hit FLAC server outage (SERVER_DOWN / TIMEOUT / RATE_LIMITED / SESSION_EXPIRED).
        val outageReasons = listOf(
            FlacMissReason.SERVER_DOWN,
            FlacMissReason.TIMEOUT,
            FlacMissReason.RATE_LIMITED,
            FlacMissReason.NETWORK_ERROR,
            FlacMissReason.SESSION_EXPIRED,
        )

        for (i in 1..500) {
            val r = req(i)
            val rescuedByIndependentFlac = i <= 50
            if (rescuedByIndependentFlac) {
                flacDownloaded++
                tracker.onTrackSucceeded(r.trackId)
                continue
            }
            val reason = outageReasons[i % outageReasons.size]
            val decision = OfflineDownloader.decideFlacFallback(
                quality = DownloadQuality.FLAC,
                fallbackMode = FlacFallbackMode.COMPRESS_FALLBACK,
                missReason = reason,
                hadOutageSignal = true,
                allowLossyOverride = r.allowLossyOverride,
            )
            if (decision == FlacFallbackDecision.ALLOW_LOSSY_FALLBACK) {
                silentAacDowngrades++
            } else {
                assertEquals(FlacFallbackDecision.PARK_FOR_OUTAGE, decision)
                tracker.park(r, reason, strictMode = false, nowMs = 10_000L + i)
            }
        }

        assertEquals(50, flacDownloaded)
        assertEquals("Outage must NEVER cause silent AAC downgrade", 0, silentAacDowngrades)

        val banner = tracker.state.value
        assertNotNull(banner)
        assertEquals(450, banner!!.count)
        assertEquals(
            "Не удалось проверить FLAC для 450 треков. Остальные продолжают скачиваться",
            banner.bannerMessage,
        )
        assertTrue(banner.canDownloadLossy)

        // User taps «Повторить позже» -> banner clears, tracks wait for FLAC recovery
        val deferred = tracker.scheduleRetryLater()
        assertEquals(450, deferred)
        assertNull(tracker.state.value)
        assertEquals(450, tracker.deferredRetryCount())

        // Once FLAC recovers, deferred tracks are drained with allowLossyOverride=false
        val recoveredReqs = tracker.drainRetryOnRecovery()
        assertEquals(450, recoveredReqs.size)
        assertTrue(recoveredReqs.none { it.allowLossyOverride })
        assertEquals(0, tracker.deferredRetryCount())
    }

    @Test
    fun explicitDownloadAsLossyWorksInNormalModeAndIsBlockedInStrictFlacMode() {
        // Normal mode: explicit user action converts parked tracks to AAC/Opus
        val normalTracker = FlacOutageBatchTracker()
        for (i in 1..12) {
            normalTracker.park(req(i), FlacMissReason.SERVER_DOWN, strictMode = false)
        }
        assertTrue(normalTracker.state.value!!.canDownloadLossy)
        val lossyReqs = normalTracker.takeParkedForLossyFallback(currentStrictMode = false)
        assertEquals(12, lossyReqs.size)
        assertTrue(lossyReqs.all { it.allowLossyOverride })
        assertNull(normalTracker.state.value)

        // Confirm explicit override allows lossy fallback ONLY in normal mode
        assertEquals(
            FlacFallbackDecision.ALLOW_LOSSY_FALLBACK,
            OfflineDownloader.decideFlacFallback(
                quality = DownloadQuality.FLAC,
                fallbackMode = FlacFallbackMode.COMPRESS_FALLBACK,
                missReason = FlacMissReason.SERVER_DOWN,
                hadOutageSignal = true,
                allowLossyOverride = true,
            ),
        )

        // Strict FLAC-only mode: «Скачать в AAC/Opus» MUST NOT be offered or executed
        val strictTracker = FlacOutageBatchTracker()
        for (i in 1..12) {
            strictTracker.park(req(i), FlacMissReason.SERVER_DOWN, strictMode = true)
        }
        assertFalse(strictTracker.state.value!!.canDownloadLossy)
        assertTrue(strictTracker.takeParkedForLossyFallback(currentStrictMode = true).isEmpty())
        assertEquals(12, strictTracker.state.value!!.count)
        assertEquals(
            FlacFallbackDecision.PARK_FOR_OUTAGE,
            OfflineDownloader.decideFlacFallback(
                quality = DownloadQuality.FLAC,
                fallbackMode = FlacFallbackMode.SKIP_STRICT,
                missReason = FlacMissReason.SERVER_DOWN,
                hadOutageSignal = true,
                allowLossyOverride = true,
            ),
        )
    }

    @Test
    fun confirmedFlacAbsenceAllowsNormalFallbackAndSkipsInStrictMode() {
        val absenceReasons = listOf(
            FlacMissReason.NO_OFFER,
            FlacMissReason.NOT_FOUND,
            FlacMissReason.VERSION_MISMATCH,
            FlacMissReason.DOWNLOAD_FORBIDDEN,
            FlacMissReason.FILE_REJECTED,
        )
        for (reason in absenceReasons) {
            assertTrue("Expected confirmed absence: $reason", reason.isConfirmedFlacAbsence)
            assertFalse("Expected non-outage: $reason", reason.isOutage)
            assertEquals(
                FlacFallbackDecision.ALLOW_LOSSY_FALLBACK,
                OfflineDownloader.decideFlacFallback(
                    quality = DownloadQuality.FLAC,
                    fallbackMode = FlacFallbackMode.COMPRESS_FALLBACK,
                    missReason = reason,
                    hadOutageSignal = false,
                ),
            )
            assertEquals(
                FlacFallbackDecision.SKIP_STRICT,
                OfflineDownloader.decideFlacFallback(
                    quality = DownloadQuality.FLAC,
                    fallbackMode = FlacFallbackMode.SKIP_STRICT,
                    missReason = reason,
                    hadOutageSignal = false,
                ),
            )
        }
    }

    @Test
    fun unifiedErrorTaxonomyMapsExtension460OutcomesCleanly() {
        assertEquals(
            FlacMissReason.DEVICE_REVOKED,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.SignIn("gateway: device_revoked (403)")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.SESSION_EXPIRED,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.SignIn("gateway: session_expired (401)")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.SERVER_DOWN,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.ServerDown(detail = "gateway: service_unavailable (503)")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.NETWORK_ERROR,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.Network("gateway: network_error")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.DOWNLOAD_FORBIDDEN,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.QualityUnavailable(listOf("small"), "FLAC unavailable (download_forbidden); skipped")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.VERSION_MISMATCH,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.QualityUnavailable(listOf("small"), "FLAC unavailable (version_mismatch); skipped")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.NOT_FOUND,
            Extensions.classifyDownloadOutcomes(
                listOf(Outcome.QualityUnavailable(listOf("small"), "FLAC unavailable (not_found); skipped")),
                hadAnyOffer = false,
                notAskedReasons = emptyList(),
                hasOnlineNetwork = true,
            ).missReason,
        )
        // Cooldown reason strings preserve exact outage reason rather than flattening to TIMEOUT
        assertEquals(
            FlacMissReason.SERVER_DOWN,
            Extensions.classifyDownloadOutcomes(
                emptyList(),
                hadAnyOffer = false,
                notAskedReasons = listOf("other.ext set aside: server-down"),
                hasOnlineNetwork = true,
            ).missReason,
        )
        assertEquals(
            FlacMissReason.RATE_LIMITED,
            Extensions.classifyDownloadOutcomes(
                emptyList(),
                hadAnyOffer = false,
                notAskedReasons = listOf("other.ext set aside: rate-limited"),
                hasOnlineNetwork = true,
            ).missReason,
        )
    }

    @Test
    fun writeFailedDiskFullIsClassifiedAsDiskErrorAndOutageTrackerRecoveryWorksOnEmptyQueue() {
        val enospc = OfflineDownloader.WriteFailedException("ENOSPC: No space left on device")
        assertEquals(FlacMissReason.DISK_ERROR, OfflineDownloader.classifyThrowableMissReason(enospc, online = true))
        assertEquals(
            DownloadErrorReason.DISK_ERROR,
            OfflineDownloader.inferErrorReason(enospc, FlacMissReason.DISK_ERROR, OfflineStatus.Failed),
        )

        // Park tracks, tap "Повторить позже" when queue is otherwise empty, then drain on recovery signal
        val tracker = FlacOutageBatchTracker()
        tracker.park(req(1), FlacMissReason.SERVER_DOWN, strictMode = false)
        tracker.park(req(2), FlacMissReason.RATE_LIMITED, strictMode = false)
        assertEquals(2, tracker.scheduleRetryLater())
        assertNull(tracker.state.value)
        assertEquals(2, tracker.deferredRetryCount())
        val recovered = tracker.drainRetryOnRecovery()
        assertEquals(listOf("sp_track_1", "ytm:vid_2"), recovered.map { it.trackId })
        assertEquals(0, tracker.deferredRetryCount())
    }
}
