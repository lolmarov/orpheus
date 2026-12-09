package com.music.spotui.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
    fun deterministicFallbackIsCalmLoadingProfileWithinBounds() {
        val a = WaveformEnvelopeStore.deterministicFallback("spotify:track:abc123")
        val b = WaveformEnvelopeStore.deterministicFallback("ytmusic:track:xyz789")
        assertEquals(96, a.size)
        assertEquals(96, b.size)
        assertTrue(a.all { it in 0.26f..0.34f })
        assertTrue(b.all { it in 0.26f..0.34f })
        assertArrayEquals(a, b, 0.0001f)
    }
}
