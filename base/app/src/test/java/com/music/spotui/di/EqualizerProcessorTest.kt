package com.music.spotui.di

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EqualizerProcessorTest {
    private val rate = 44_100

    private fun processor(tuning: EqTuning?, channels: Int = 2, encoding: Int = C.ENCODING_PCM_16BIT) =
        EqualizerProcessor { tuning }.also {
            it.configure(AudioProcessor.AudioFormat(rate, channels, encoding))
            it.flush()
        }

    private fun sine(hz: Double, amplitude: Double, frames: Int, channels: Int = 2): ShortArray =
        ShortArray(frames * channels) { i -> (amplitude * 32767 * sin(2 * PI * hz * (i / channels) / rate)).roundToInt().toShort() }

    /** Through the processor in buffers of 4096 frames, as the sink hands them. */
    private fun run(p: EqualizerProcessor, input: ShortArray, channels: Int = 2): ShortArray {
        val out = ArrayList<Short>(input.size)
        var at = 0
        while (at < input.size) {
            val n = minOf(4096 * channels, input.size - at)
            val buf = ByteBuffer.allocateDirect(n * 2).order(ByteOrder.nativeOrder())
            for (i in 0 until n) buf.putShort(input[at + i])
            buf.flip()
            p.queueInput(buf)
            assertFalse("all input consumed", buf.hasRemaining())
            val o = p.output
            while (o.hasRemaining()) out += o.short
            at += n
        }
        return out.toShortArray()
    }

    private fun rms(s: ShortArray, from: Int): Double {
        var sum = 0.0
        for (i in from until s.size) sum += s[i].toDouble() * s[i]
        return sqrt(sum / (s.size - from))
    }

    private fun db(ratio: Double) = 20 * log10(ratio)

    private fun noise(n: Int): ShortArray { val r = java.util.Random(7); return ShortArray(n) { (r.nextInt(65536) - 32768).toShort() } }

    @Test fun offIsAnExactCopy() {
        val input = noise(2 * 20_000)
        assertArrayEquals(input, run(processor(null), input))
    }

    @Test fun flatIsAnExactCopy() {
        val input = noise(2 * 20_000)
        assertArrayEquals(input, run(processor(EqTuning(FloatArray(10), 0f)), input))
    }

    @Test fun floatOffIsAnExactCopy() {
        val p = processor(null, encoding = C.ENCODING_PCM_FLOAT)
        val buf = ByteBuffer.allocateDirect(4 * 1000).order(ByteOrder.nativeOrder())
        val r = java.util.Random(3)
        val values = FloatArray(1000) { r.nextFloat() * 2 - 1 }
        values.forEach(buf::putFloat); buf.flip()
        p.queueInput(buf)
        val o = p.output
        val back = FloatArray(1000) { o.float }
        assertArrayEquals(values, back, 0f)
    }

    @Test fun otherEncodingsPassUntouched() {
        val p = EqualizerProcessor { EqTuning(FloatArray(10) { 6f }, 0f) }
        p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_8BIT))
        assertFalse(p.isActive)
        p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_AC3))
        assertFalse(p.isActive)
    }

    private fun run24(p: EqualizerProcessor, input: IntArray, bigEndian: Boolean, channels: Int = 2): IntArray {
        val out = ArrayList<Int>(input.size)
        var at = 0
        while (at < input.size) {
            val n = minOf(4096 * channels, input.size - at)
            val buf = ByteBuffer.allocateDirect(n * 3)
            for (i in 0 until n) {
                val v = input[at + i]
                if (bigEndian) {
                    buf.put(((v ushr 16) and 0xFF).toByte())
                    buf.put(((v ushr 8) and 0xFF).toByte())
                    buf.put((v and 0xFF).toByte())
                } else {
                    buf.put((v and 0xFF).toByte())
                    buf.put(((v ushr 8) and 0xFF).toByte())
                    buf.put(((v ushr 16) and 0xFF).toByte())
                }
            }
            buf.flip()
            p.queueInput(buf)
            assertFalse("all 24-bit input consumed", buf.hasRemaining())
            val o = p.output
            while (o.remaining() >= 3) {
                val v = if (bigEndian) {
                    val b0 = o.get().toInt()
                    val b1 = o.get().toInt() and 0xFF
                    val b2 = o.get().toInt() and 0xFF
                    (b0 shl 16) or (b1 shl 8) or b2
                } else {
                    val b0 = o.get().toInt() and 0xFF
                    val b1 = o.get().toInt() and 0xFF
                    val b2 = o.get().toInt()
                    (b2 shl 16) or (b1 shl 8) or b0
                }
                out += v
            }
            at += n
        }
        return out.toIntArray()
    }

    private fun run32(p: EqualizerProcessor, input: IntArray, channels: Int = 2): IntArray {
        val out = ArrayList<Int>(input.size)
        var at = 0
        while (at < input.size) {
            val n = minOf(4096 * channels, input.size - at)
            val buf = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
            for (i in 0 until n) buf.putInt(input[at + i])
            buf.flip()
            p.queueInput(buf)
            assertFalse("all 32-bit input consumed", buf.hasRemaining())
            val o = p.output.order(ByteOrder.nativeOrder())
            while (o.remaining() >= 4) out += o.int
            at += n
        }
        return out.toIntArray()
    }

    private fun sineInt(hz: Double, amplitude: Double, scale: Double, frames: Int, channels: Int = 2): IntArray =
        IntArray(frames * channels) { i -> (amplitude * scale * sin(2 * PI * hz * (i / channels) / rate)).roundToInt() }

    private fun rmsInt(s: IntArray, from: Int): Double {
        var sum = 0.0
        for (i in from until s.size) sum += s[i].toDouble() * s[i]
        return sqrt(sum / (s.size - from))
    }

    @Test fun pcm24BitLittleEndianWorksAndCopiesWhenOff() {
        val off = processor(null, encoding = C.ENCODING_PCM_24BIT)
        assertTrue(off.isActive)
        val extremes = intArrayOf(8388607, -8388608, 0, 123456, -654321, 1, -1)
        assertArrayEquals(extremes, run24(off, extremes, bigEndian = false))

        val gains = FloatArray(10).also { it[5] = 6f } // 1 kHz
        val atBand = sineInt(1000.0, 0.2, 8388607.0, rate)
        val raised = run24(processor(EqTuning(gains, 0f), encoding = C.ENCODING_PCM_24BIT), atBand, bigEndian = false)
        assertEquals(6.0, db(rmsInt(raised, 2 * 4410) / rmsInt(atBand, 2 * 4410)), 0.3)

        val far = sineInt(125.0, 0.2, 8388607.0, rate)
        val kept = run24(processor(EqTuning(gains, 0f), encoding = C.ENCODING_PCM_24BIT), far, bigEndian = false)
        assertEquals(0.0, db(rmsInt(kept, 2 * 4410) / rmsInt(far, 2 * 4410)), 0.3)
    }

    @Test fun pcm24BitBigEndianWorksAndLimitsPeaks() {
        val off = processor(null, encoding = C.ENCODING_PCM_24BIT_BIG_ENDIAN)
        assertTrue(off.isActive)
        val extremes = intArrayOf(8388607, -8388608, 0, 424242, -424242)
        assertArrayEquals(extremes, run24(off, extremes, bigEndian = true))

        val gains = FloatArray(10).also { it[5] = -6f } // 1 kHz cut
        val atBand = sineInt(1000.0, 0.3, 8388607.0, rate)
        val cut = run24(processor(EqTuning(gains, 0f), encoding = C.ENCODING_PCM_24BIT_BIG_ENDIAN), atBand, bigEndian = true)
        assertEquals(-6.0, db(rmsInt(cut, 2 * 4410) / rmsInt(atBand, 2 * 4410)), 0.3)

        val boost = FloatArray(10) { if (it < 3) 12f else 0f }
        val loud = sineInt(60.0, 0.95, 8388607.0, rate)
        val limited = run24(processor(EqTuning(boost, 0f), encoding = C.ENCODING_PCM_24BIT_BIG_ENDIAN), loud, bigEndian = true)
        val peak = limited.maxOf { abs(it) }
        assertTrue("24-bit BE under ceiling: $peak", peak <= (0.9886 * 8388608).toInt() + 8)
    }

    @Test fun pcm32BitWorksAndScalesPreamp() {
        val off = processor(null, encoding = C.ENCODING_PCM_32BIT)
        assertTrue(off.isActive)
        val extremes = intArrayOf(Int.MAX_VALUE, Int.MIN_VALUE, 0, 1_000_000_000, -1_000_000_000)
        assertArrayEquals(extremes, run32(off, extremes))

        val input = sineInt(440.0, 0.5, Int.MAX_VALUE.toDouble(), rate / 4)
        val halved = run32(processor(EqTuning(FloatArray(10), -6.0206f), encoding = C.ENCODING_PCM_32BIT), input)
        for (i in input.indices) assertEquals(input[i] / 2.0, halved[i].toDouble(), 256.0)

        val gains = FloatArray(10).also { it[5] = 6f }
        val atBand = sineInt(1000.0, 0.2, Int.MAX_VALUE.toDouble(), rate)
        val raised = run32(processor(EqTuning(gains, 0f), encoding = C.ENCODING_PCM_32BIT), atBand)
        assertEquals(6.0, db(rmsInt(raised, 2 * 4410) / rmsInt(atBand, 2 * 4410)), 0.3)
    }

    @Test fun oneBandRaisesItsFrequencyOnly() {
        val gains = FloatArray(10).also { it[5] = 6f } // 1 kHz
        val frames = rate // a second
        val atBand = sine(1000.0, 0.2, frames)
        val raised = run(processor(EqTuning(gains, 0f)), atBand)
        assertEquals(6.0, db(rms(raised, 2 * 4410) / rms(atBand, 2 * 4410)), 0.3)
        // Three octaves below, the bell does next to nothing.
        val far = sine(125.0, 0.2, frames)
        val kept = run(processor(EqTuning(gains, 0f)), far)
        assertEquals(0.0, db(rms(kept, 2 * 4410) / rms(far, 2 * 4410)), 0.3)
    }

    @Test fun shelvesAtTheEnds() {
        val gains = FloatArray(10).also { it[0] = -6f; it[9] = 6f }
        // Below the low shelf's corner, toward its full cut; above the high one's, toward its boost.
        val low = sine(10.0, 0.2, rate)
        val lowDb = db(rms(run(processor(EqTuning(gains, 0f)), low), 2 * 4410) / rms(low, 2 * 4410))
        assertTrue("low shelf $lowDb dB", lowDb in -6.5..-4.0)
        val high = sine(20_000.0, 0.2, rate)
        val highDb = db(rms(run(processor(EqTuning(gains, 0f)), high), 2 * 4410) / rms(high, 2 * 4410))
        assertTrue("high shelf $highDb dB", highDb in 3.0..6.5)
        // In the middle, neither.
        val mid = sine(1000.0, 0.2, rate)
        assertEquals(0.0, db(rms(run(processor(EqTuning(gains, 0f)), mid), 2 * 4410) / rms(mid, 2 * 4410)), 0.3)
    }

    @Test fun preampScalesEverything() {
        val input = sine(440.0, 0.5, rate / 4)
        val out = run(processor(EqTuning(FloatArray(10), -6.0206f)), input)
        // Started on the curve (no glide at the start of a stream): half, to the rounding.
        for (i in input.indices) assertEquals(input[i] / 2.0, out[i].toDouble(), 1.0)
    }

    @Test fun aBoostNearFullScaleIsLimitedNotClipped() {
        val gains = FloatArray(10) { if (it < 3) 12f else 0f }
        val input = sine(60.0, 0.95, rate)
        val out = run(processor(EqTuning(gains, 0f)), input)
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue("under the ceiling: $peak", peak <= (0.9886 * 32768).toInt() + 1)
        // Clipping flattens the tops: runs of the same extreme sample (four times over full scale,
        // a clipped sine sits there over a third of the time: thousands in half a second). A
        // limited one keeps its shape: at most a pair or two equal at each crest, from the rounding
        // to 16 bits (60 crests in half a second at 60 Hz).
        val half = out.copyOfRange(out.size / 2, out.size) // past the filters' own settling
        val top = half.maxOf { abs(it.toInt()) }
        var flat = 0
        for (i in 2 until half.size step 2) if (abs(half[i].toInt()) >= top - 1 && half[i] == half[i - 2]) flat++
        assertTrue("tops kept round ($flat flat)", flat <= 2 * 60)
    }

    @Test fun monoWorks() {
        val gains = FloatArray(10).also { it[5] = -6f }
        val input = sine(1000.0, 0.3, rate / 2, channels = 1)
        val out = run(processor(EqTuning(gains, 0f), channels = 1), input, channels = 1)
        assertEquals(-6.0, db(rms(out, 4410) / rms(input, 4410)), 0.3)
    }

    @Test fun turningOffGlidesThenCopies() {
        var tuning: EqTuning? = EqTuning(FloatArray(10).also { it[5] = 6f }, -3f)
        val p = EqualizerProcessor { tuning }.also { it.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT)); it.flush() }
        run(p, sine(1000.0, 0.2, rate / 4))
        tuning = null
        val input = noise(2 * 20_000)
        val out = run(p, input)
        // A few milliseconds of glide, then the exact copy.
        val tail = 2 * 10_000
        assertArrayEquals(input.copyOfRange(tail, input.size), out.copyOfRange(tail, out.size))
    }

    @Test fun loudnessNormAttenuatesLoudAndBoostsQuietWithoutClipping() {
        var norm = false
        val p = EqualizerProcessor(source = { null }, loudnessNormSource = { norm }).also {
            it.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
            it.flush()
        }
        val probe = sine(1000.0, 0.75, rate)
        assertArrayEquals(probe, run(p, probe))

        norm = true
        p.flush()
        val loudIn = sine(1000.0, 0.75, rate * 2)
        val loudOut = run(p, loudIn)
        val loudInRms = rms(loudIn, loudIn.size / 2)
        val loudOutRms = rms(loudOut, loudOut.size / 2)
        assertTrue("Loud signal ($loudInRms) must be attenuated ($loudOutRms)", loudOutRms < loudInRms * 0.7)
        assertTrue("Loud output peak must stay below clip ceiling", loudOut.maxOf { abs(it.toInt()) } <= 32767)

        p.flush()
        val quietIn = sine(1000.0, 0.05, rate * 3)
        val quietOut = run(p, quietIn)
        val quietInRms = rms(quietIn, (quietIn.size * 2) / 3)
        val quietOutRms = rms(quietOut, (quietOut.size * 2) / 3)
        assertTrue("Quiet signal ($quietInRms) must be boosted ($quietOutRms)", quietOutRms > quietInRms * 1.25)
    }

    @Test fun floatPcmSanitizesNonFiniteSamples() {
        val gains = FloatArray(10).also { it[5] = 6f }
        val p = processor(EqTuning(gains, 0f), channels = 1, encoding = C.ENCODING_PCM_FLOAT)
        val buf = ByteBuffer.allocateDirect(4 * 8).order(ByteOrder.nativeOrder())
        val values = floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, 0.25f, -0.25f, 0.1f, -0.1f, 0f)
        values.forEach(buf::putFloat)
        buf.flip()
        p.queueInput(buf)
        val o = p.output.order(ByteOrder.nativeOrder())
        val out = FloatArray(8) { o.float }
        assertTrue("All EQ output samples must remain finite", out.all { it.isFinite() })
    }
}
