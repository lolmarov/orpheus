package com.music.spotui.audio

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import kotlin.math.sin

class WaveformEnvelopeStoreTest {

    @Test
    fun normalizeBarDbResamplesTo96BarsAndPreservesQuietVsLoudContrast() {
        val barDb = FloatArray(32) { i -> if (i < 8) -36f else if (i < 24) -6f else -24f }
        val starts = DoubleArray(32) { i -> i * 4.0 }
        val env = WaveformEnvelopeStore.normalizeBarDb(
            barDb = barDb,
            barStarts = starts,
            durationSec = 128.0,
        )

        assertEquals(WaveformEnvelopeStore.BAR_COUNT, env.size)
        assertTrue(env.all { it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })

        val introAvg = env.slice(0 until 20).average()
        val chorusAvg = env.slice(28 until 68).average()
        val outroAvg = env.slice(76 until 96).average()
        assertTrue("Chorus ($chorusAvg) must be clearly louder than intro ($introAvg)", chorusAvg > introAvg + 0.45)
        assertTrue("Chorus ($chorusAvg) must be clearly louder than outro ($outroAvg)", chorusAvg > outroAvg + 0.25)
    }

    @Test
    fun normalizeBarDbHandlesEmptyAndNanSafely() {
        val empty = WaveformEnvelopeStore.normalizeBarDb(FloatArray(0))
        assertEquals(96, empty.size)
        assertTrue(empty.all { it == WaveformEnvelopeStore.MIN_BAR_LEVEL })

        val withNan = WaveformEnvelopeStore.normalizeBarDb(floatArrayOf(Float.NaN, -12f, Float.POSITIVE_INFINITY, -30f))
        assertEquals(96, withNan.size)
        assertTrue(withNan.all { it.isFinite() && it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })
    }

    @Test
    fun fromPcmReflectsDynamicAmplitudeChangesAcrossSong() {
        val sampleRate = 4000
        val total = sampleRate * 4 // 4 seconds
        val pcm = FloatArray(total) { i ->
            val t = i.toDouble() / sampleRate
            val amp = if (t < 1.5) 0.04 else 0.75
            (amp * sin(2.0 * Math.PI * 220.0 * t)).toFloat()
        }
        val env = WaveformEnvelopeStore.fromPcm(pcm)
        assertEquals(96, env.size)
        val quietPart = env.slice(0 until 30).average()
        val loudPart = env.slice(45 until 90).average()
        assertTrue("Loud PCM region ($loudPart) must exceed quiet region ($quietPart)", loudPart > quietPart + 0.5)
    }

    @Test
    fun normalizeBarDbIsMonotonicWithDecibels() {
        val barDb = FloatArray(96) { i -> -44f + (i / 95f) * 38f }
        val env = WaveformEnvelopeStore.normalizeBarDb(barDb)
        assertEquals(96, env.size)
        for (i in 1 until env.size) {
            assertTrue("Bar $i (${env[i]}) must not drop below bar ${i - 1} (${env[i - 1]})", env[i] >= env[i - 1])
        }
        assertTrue("Loudest bar (${env.last()}) must be well above quietest (${env.first()})", env.last() > env.first() + 0.6f)
    }

    @Test
    fun fromPcmIsMonotonicAcrossAscendingAmplitudeSegments() {
        val sampleRate = 4000
        val segFrames = sampleRate * 2 // 2s per step -> 8s total
        val amps = doubleArrayOf(0.03, 0.10, 0.30, 0.75)
        val pcm = FloatArray(segFrames * amps.size) { idx ->
            val seg = (idx / segFrames).coerceIn(0, amps.lastIndex)
            val t = idx.toDouble() / sampleRate
            (amps[seg] * sin(2.0 * Math.PI * 220.0 * t)).toFloat()
        }
        val env = WaveformEnvelopeStore.fromPcm(pcm)
        val avgs = (0 until 4).map { seg ->
            val from = seg * 24 + 2
            val to = (seg + 1) * 24 - 2
            env.slice(from until to).average()
        }
        for (i in 1 until avgs.size) {
            assertTrue("Segment $i avg (${avgs[i]}) must exceed segment ${i - 1} (${avgs[i - 1]})", avgs[i] > avgs[i - 1] + 0.05)
        }
    }

    @Test
    fun cacheRejectsLegacyWf96MagicAndAcceptsWf97() {
        val expected = FloatArray(WaveformEnvelopeStore.BAR_COUNT) { i ->
            (0.14f + (i / 95f) * 0.86f).coerceIn(WaveformEnvelopeStore.MIN_BAR_LEVEL, WaveformEnvelopeStore.MAX_BAR_LEVEL)
        }

        val legacyBytes = ByteArrayOutputStream().apply {
            DataOutputStream(this).use { out ->
                out.writeInt(0x57463936) // Legacy "WF96"
                out.writeInt(expected.size)
                expected.forEach { out.writeFloat(it) }
            }
        }.toByteArray()
        assertNull(WaveformEnvelopeStore.readEnvelopeFromStream(ByteArrayInputStream(legacyBytes)))

        val v97Bytes = ByteArrayOutputStream().also { out ->
            WaveformEnvelopeStore.writeEnvelopeToStream(out, expected)
        }.toByteArray()
        val decoded = WaveformEnvelopeStore.readEnvelopeFromStream(ByteArrayInputStream(v97Bytes))
        assertArrayEquals(expected, decoded!!, 0.0001f)
    }

    @Test
    fun onlyLocalSourcesMayBeDecodedForWaveform() {
        for (scheme in listOf("https", "http", "HTTPS", "myspoti-ext", "ytmusic", null)) {
            assertTrue(!WaveformEnvelopeStore.isLocalDecodableScheme(scheme))
        }
        for (scheme in listOf("file", "content")) {
            assertTrue(WaveformEnvelopeStore.isLocalDecodableScheme(scheme))
        }
    }

    @Test
    fun normalizeTrackKeyTrimsAndFallsBackToSpotifyId() {
        assertEquals("ytmusic:track:abc", WaveformEnvelopeStore.normalizeTrackKey("  ytmusic:track:abc  ", "sp123"))
        assertEquals("spotify:track:sp123", WaveformEnvelopeStore.normalizeTrackKey("   ", "  sp123  "))
        assertEquals("", WaveformEnvelopeStore.normalizeTrackKey("   ", null))
        assertEquals("", WaveformEnvelopeStore.normalizeTrackKey("", "  "))
    }

    @Test
    fun fallbackReasonTracksEmptyKeyOnlineAndLateAutoMixRetryFlow() {
        assertEquals(WaveformEnvelopeStore.FallbackReason.EMPTY_KEY, WaveformEnvelopeStore.lastReason(""))
        assertEquals(WaveformEnvelopeStore.FallbackReason.EMPTY_KEY, WaveformEnvelopeStore.lastReason("   "))

        val key = "test:late-automix-retry:track-1"
        val disk = HashMap<String, FloatArray>()

        // 1. Initial attempt on an online stream with no disk cache and no AutoMix analysis yet.
        val first = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { disk[it] },
            findAutoMixBarDb = { null },
            decodeLocalPcm = { null },
            writeDisk = { k, v -> disk[k] = v },
        )
        assertNull(first)
        assertEquals(
            WaveformEnvelopeStore.FallbackReason.ONLINE_NO_LOCAL_ANALYSIS,
            WaveformEnvelopeStore.lastReason(key),
        )

        // 2. Late playbackUri / AutoMix analysisReady arrives with barDb -> transitions to AUTOMIX_BAR_DB.
        val analyzed = WaveformEnvelopeStore.normalizeBarDb(floatArrayOf(-30f, -18f, -8f, -20f))
        val second = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { disk[it] },
            findAutoMixBarDb = { analyzed },
            decodeLocalPcm = { null },
            writeDisk = { k, v -> disk[k] = v },
        )
        assertEquals(WaveformEnvelopeStore.FallbackReason.AUTOMIX_BAR_DB, second?.second)
        assertEquals(WaveformEnvelopeStore.FallbackReason.AUTOMIX_BAR_DB, WaveformEnvelopeStore.lastReason(key))
        assertArrayEquals(analyzed, disk[key]!!, 0.0001f)

        // 3. Returning to PlayerScreen hits disk cache first without re-analyzing.
        val third = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { disk[it] },
            findAutoMixBarDb = { error("Should not re-read AutoMix on disk cache hit") },
            decodeLocalPcm = { error("Should not decode on disk cache hit") },
            writeDisk = { _, _ -> },
        )
        assertEquals(WaveformEnvelopeStore.FallbackReason.CACHE_HIT_DISK, third?.second)
        assertEquals(WaveformEnvelopeStore.FallbackReason.CACHE_HIT_DISK, WaveformEnvelopeStore.lastReason(key))
    }

    @Test
    fun fallbackReasonTracksLocalDecodeAndMemoryCacheHit() {
        val localKey = "test:local-decode:track-2"
        val disk = HashMap<String, FloatArray>()
        val decodedEnv = WaveformEnvelopeStore.fromPcm(FloatArray(400) { 0.25f })

        val resolved = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = localKey,
            readDisk = { disk[it] },
            findAutoMixBarDb = { null },
            decodeLocalPcm = { decodedEnv },
            writeDisk = { k, v -> disk[k] = v },
        )
        assertEquals(WaveformEnvelopeStore.FallbackReason.LOCAL_DECODE, resolved?.second)
        assertEquals(WaveformEnvelopeStore.FallbackReason.LOCAL_DECODE, WaveformEnvelopeStore.lastReason(localKey))
        assertArrayEquals(decodedEnv, disk[localKey]!!, 0.0001f)

        WaveformEnvelopeStore.recordReason(localKey, WaveformEnvelopeStore.FallbackReason.CACHE_HIT_MEM)
        assertEquals(WaveformEnvelopeStore.FallbackReason.CACHE_HIT_MEM, WaveformEnvelopeStore.lastReason(localKey))
    }

    @Test
    fun normalizeBarDbAndFromPcmEdgeCasesAreBoundedAndFinite() {
        val singleBar = WaveformEnvelopeStore.normalizeBarDb(floatArrayOf(-12f))
        assertEquals(WaveformEnvelopeStore.BAR_COUNT, singleBar.size)
        assertTrue(singleBar.all { it.isFinite() && it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })

        val flat = WaveformEnvelopeStore.normalizeBarDb(FloatArray(16) { -20f })
        assertEquals(WaveformEnvelopeStore.BAR_COUNT, flat.size)
        assertTrue(flat.all { it.isFinite() && it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })

        // Mismatched barStarts / non-positive durationSec falls back safely to linear sampling.
        val mismatched = WaveformEnvelopeStore.normalizeBarDb(
            barDb = floatArrayOf(-40f, -10f),
            barStarts = doubleArrayOf(0.0),
            durationSec = 0.0,
            targetBars = 1,
        )
        assertEquals(1, mismatched.size)
        assertTrue(mismatched[0] in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL)

        val emptyPcm = WaveformEnvelopeStore.fromPcm(FloatArray(0))
        assertEquals(WaveformEnvelopeStore.BAR_COUNT, emptyPcm.size)
        assertTrue(emptyPcm.all { it == WaveformEnvelopeStore.MIN_BAR_LEVEL })

        val silenceAndNan = WaveformEnvelopeStore.fromPcm(
            samples = floatArrayOf(0f, Float.NaN, Float.NEGATIVE_INFINITY, 0f),
            count = 3,
        )
        assertEquals(WaveformEnvelopeStore.BAR_COUNT, silenceAndNan.size)
        assertTrue(silenceAndNan.all { it.isFinite() && it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })
    }

    @Test
    fun observeAnalysisReadyPicksUpLateEmissionAfterPrefetchedNeighbours() = runBlocking {
        val readyFlow = MutableSharedFlow<String>(extraBufferCapacity = 4)
        val subscribed = CompletableDeferred<Unit>()
        var subscribedCount = 0
        var matchedCount = 0

        val job = launch {
            WaveformEnvelopeStore.observeAnalysisReady(
                candidates = listOf("ytmusic:track:current"),
                analysisReady = readyFlow,
                onSubscribed = {
                    subscribedCount++
                    subscribed.complete(Unit)
                },
                onMatched = { matchedCount++ },
            )
        }

        subscribed.await()
        assertEquals(1, subscribedCount)
        assertEquals(0, matchedCount)

        // Prefetched neighbour tracks must not trigger a false match.
        readyFlow.emit("ytmusic:track:neighbour-1")
        readyFlow.emit("ytmusic:track:neighbour-2")
        kotlinx.coroutines.yield()
        assertTrue("Observer must remain active waiting for current track", job.isActive)
        assertEquals(0, matchedCount)

        // Late analysisReady for the current track wakes the observer without timeout.
        readyFlow.emit("ytmusic:track:current")
        job.join()
        assertEquals(1, matchedCount)
    }

    @Test
    fun coldToWarmWf97AndAutoMixOffToggleKeepsOnlineNoLocalAnalysisAccurate() {
        val key = "test:cold-warm-wf97:track-3"
        val disk = HashMap<String, FloatArray>()
        var autoMixOn = false

        // 1. Cold start with AutoMix off and online-only stream -> ONLINE_NO_LOCAL_ANALYSIS.
        val cold = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { disk[it] },
            findAutoMixBarDb = { if (autoMixOn) WaveformEnvelopeStore.normalizeBarDb(floatArrayOf(-24f, -8f)) else null },
            decodeLocalPcm = { null },
            writeDisk = { k, v -> disk[k] = v },
        )
        assertNull(cold)
        assertEquals(
            WaveformEnvelopeStore.FallbackReason.ONLINE_NO_LOCAL_ANALYSIS,
            WaveformEnvelopeStore.lastReason(key),
        )

        // 2. AutoMix toggled on and analysis arrives -> writes WF97 bytes to disk.
        autoMixOn = true
        val fromAutoMix = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { disk[it] },
            findAutoMixBarDb = { if (autoMixOn) WaveformEnvelopeStore.normalizeBarDb(floatArrayOf(-24f, -8f)) else null },
            decodeLocalPcm = { null },
            writeDisk = { k, v -> disk[k] = v },
        )
        assertEquals(WaveformEnvelopeStore.FallbackReason.AUTOMIX_BAR_DB, fromAutoMix?.second)

        // Verify WF97 round-trip serialization on the written envelope.
        val serialized = ByteArrayOutputStream().also { out ->
            WaveformEnvelopeStore.writeEnvelopeToStream(out, fromAutoMix!!.first)
        }.toByteArray()
        val warmWf97 = WaveformEnvelopeStore.readEnvelopeFromStream(ByteArrayInputStream(serialized))!!
        assertArrayEquals(fromAutoMix!!.first, warmWf97, 0.0001f)

        // 3. Even if AutoMix is later toggled off, warm WF97 disk cache still serves the envelope.
        autoMixOn = false
        val warmHit = WaveformEnvelopeStore.resolveEnvelopeCore(
            trackKey = key,
            readDisk = { warmWf97 },
            findAutoMixBarDb = { null },
            decodeLocalPcm = { null },
            writeDisk = { _, _ -> },
        )
        assertEquals(WaveformEnvelopeStore.FallbackReason.CACHE_HIT_DISK, warmHit?.second)
        assertFalse(warmHit?.first == null)
    }
}
