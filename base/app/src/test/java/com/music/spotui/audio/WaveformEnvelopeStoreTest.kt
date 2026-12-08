package com.music.spotui.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun deterministicFallbackVariesAcrossTracksAndStaysInBounds() {
        val a = WaveformEnvelopeStore.deterministicFallback("spotify:track:abc123")
        val b = WaveformEnvelopeStore.deterministicFallback("ytmusic:track:xyz789")
        assertEquals(96, a.size)
        assertEquals(96, b.size)
        assertTrue(a.all { it in WaveformEnvelopeStore.MIN_BAR_LEVEL..WaveformEnvelopeStore.MAX_BAR_LEVEL })
        assertFalse(a.contentEquals(b))
    }
}
