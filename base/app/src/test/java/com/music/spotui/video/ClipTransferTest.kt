package com.music.spotui.video

import org.junit.Assert.*
import org.junit.Test

class ClipTransferTest {
    @Test fun slowHandshakeAndOneSlowWindowDoNotChangeQuality() {
        val samples = mutableListOf<Long>()
        val t = ClipTransfer("ref", {}, samples::add)
        t.open(0, 0)
        t.headers(4900)
        t.bytes(5000, 65_536)
        t.bytes(5100, 500_000)
        t.end(9000)
        assertTrue(samples.isEmpty())
        t.open(10000, 0)
        t.bytes(11000, 1000)
        repeat(4) { t.bytes(11250 + it * 250L, 25_000) }
        assertEquals(listOf(800_000L), samples)
        val meter = ClipDelivery()
        meter.sample(12000, samples.first())
        assertNull(meter.limit(13000))
        meter.sample(13000, 760_000L)
        assertEquals(800_000L, meter.limit(13000))
        assertNull(meter.limit(45000))
        meter.sample(46000, 700_000)
        assertNull(meter.limit(46000))
        meter.sample(47000, 3_000_000)
        assertEquals(3_000_000L, meter.limit(47000))
    }

    @Test fun constrainOnlyAutomaticVideoWithAKnownBitrateAndARealStall() {
        val streams = listOf(360 to 340_000, 480 to 650_000, 720 to 1_500_000)
        fun pick(auto: Boolean, stalled: Boolean, bps: Long?) =
            fitVideoDelivery(streams, auto, stalled, bps) { it.second }.last().first
        assertEquals(720, pick(false, true, 600_000))
        assertEquals(720, pick(true, false, 600_000))
        assertEquals(720, pick(true, true, null))
        assertEquals(720, pick(true, true, 2_000_000))
        assertEquals(480, pick(true, true, 900_000))
        assertEquals(360, pick(true, true, 100_000))
        assertEquals(listOf(0), fitVideoDelivery(listOf(0), true, true, 123_000) { it })
    }
    @Test fun reportsFirstByteAndActualBytesWithoutLeakingAddresses() {
        val lines = mutableListOf<String>()
        val trace = ClipTransfer("t42", lines::add)
        trace.open(1000, 512000)
        trace.headers(2400)
        trace.bytes(2500, 8192)
        trace.bytes(3100, 4096)
        trace.end(4000)
        assertEquals(2, lines.size)
        assertTrue(lines.first().contains("ref=t42"))
        assertTrue(lines.first().contains("headersMs=1400 firstByteMs=1500"))
        assertTrue(lines.last().contains("bytes=12288 elapsedMs=3000"))
        assertFalse(lines.joinToString().contains("http"))
    }
    @Test fun reopeningDoesNotInheritBytesAndNoBodyIsExplicit() {
        val lines = mutableListOf<String>()
        val trace = ClipTransfer("t7", lines::add)
        trace.open(100, 0)
        trace.bytes(200, 4096)
        trace.end(300)
        trace.open(400, 900)
        trace.end(500)
        assertTrue(lines.last().contains("pos=900"))
        assertTrue(lines.last().contains("bytes=0 elapsedMs=100"))
    }
}
