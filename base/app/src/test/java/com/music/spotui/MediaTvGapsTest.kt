package com.music.spotui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import app.myspoti.automix.segue.Clock
import app.myspoti.automix.segue.KnotForm
import app.myspoti.automix.segue.LaneSide
import app.myspoti.automix.segue.PulseState
import app.myspoti.automix.segue.SegueFormat
import app.myspoti.automix.segue.SeguePlan
import app.myspoti.automix.segue.SegueUnit
import app.myspoti.automix.segue.Target
import app.myspoti.automix.segue.UnitKind
import com.music.spotui.automix.SegueProcessor
import com.music.spotui.cast.CastChannel
import com.music.spotui.radio.RadioFavoritesStore
import com.music.spotui.radio.RadioStation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class MediaTvGapsTest {
    private fun station(id: String) = RadioStation(
        stationUuid = id,
        name = "Station $id",
        streamUrl = "https://radio.example.com/$id.mp3",
        homepage = "https://radio.example.com",
        favicon = "",
        tags = listOf("jazz"),
        country = "France",
        countryCode = "FR",
        language = "french",
        codec = "MP3",
        bitrateKbps = 128,
        votes = 1,
        clickCount = 1,
        lastCheckOk = true,
    )

    private fun plan(anchorUs: Long, lengthUs: Long = 100_000) = SeguePlan(
        SeguePlan.Origin("t", "t"),
        SeguePlan.Side("a", null, anchorUs, SegueFormat.RATE_NOMINAL),
        SeguePlan.Side("b", null, anchorUs, SegueFormat.RATE_NOMINAL),
        SeguePlan.Span(lengthUs, null, UnitKind.BAR, Clock.ELAPSED),
        SeguePlan.Pulse(PulseState.FREE, null, null),
        listOf(
            SeguePlan.Lane(
                LaneSide.OUTGOING,
                Target.LEVEL,
                SegueUnit.DB,
                listOf(
                    SeguePlan.Knot(0, 0, KnotForm.Step),
                    SeguePlan.Knot(SegueFormat.T_MAX, null, KnotForm.Ramp),
                ),
            ),
        ),
    )

    private fun floats(n: Int, v: Float): ByteBuffer {
        val b = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder())
        repeat(n) { b.putFloat(v) }
        b.flip()
        return b
    }

    @Before
    fun setUp() {
        RadioFavoritesStore.resetForTest()
    }

    @After
    fun tearDown() {
        RadioFavoritesStore.resetForTest()
    }

    @Test
    fun castChannelConcurrentCloseDeliversOnClosedOnce() {
        val closedCount = AtomicInteger(0)
        val channel = CastChannel(
            host = InetAddress.getLoopbackAddress(),
            port = 8009,
            onMessage = { _, _ -> },
            onClosed = { closedCount.incrementAndGet() },
        )
        val threads = 8
        val ready = CountDownLatch(threads)
        val go = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val pool = Executors.newFixedThreadPool(threads)
        try {
            repeat(threads) { idx ->
                pool.execute {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    channel.close(if (idx % 2 == 0) IOException("dropped") else null)
                    done.countDown()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        channel.close(null)
        assertEquals(1, closedCount.get())
    }

    @Test
    fun radioFavoritesStoreConcurrentMutationsAndReadsStayConsistent() {
        val file = File(Files.createTempDirectory("radio-sync").toFile(), "radio_favorites.json")
        RadioFavoritesStore.load(file)
        val workers = 4
        val iterations = 60
        val ready = CountDownLatch(workers)
        val go = CountDownLatch(1)
        val done = CountDownLatch(workers)
        val error = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(workers)
        try {
            repeat(workers) { w ->
                pool.execute {
                    try {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        for (i in 0 until iterations) {
                            val id = "st-${i % 10}"
                            when ((w + i) % 4) {
                                0 -> RadioFavoritesStore.add(station(id), now = 1_000L + i)
                                1 -> RadioFavoritesStore.toggle(station(id))
                                2 -> RadioFavoritesStore.remove(id)
                                else -> {
                                    RadioFavoritesStore.isFavorite(id)
                                    RadioFavoritesStore.list()
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        error.compareAndSet(null, t)
                    } finally {
                        done.countDown()
                    }
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertNull(error.get())

        val inMemoryIds = RadioFavoritesStore.list().map { it.stationUuid }.toSet()
        RadioFavoritesStore.load(file)
        val onDiskIds = RadioFavoritesStore.list().map { it.stationUuid }.toSet()
        assertEquals(inMemoryIds, onDiskIds)
    }

    @OptIn(UnstableApi::class)
    @Test
    fun segueProcessorConcurrentArmReleaseAndQueueInputAreSerialized() {
        val rate = 44_100
        val processor = SegueProcessor().apply {
            configure(AudioProcessor.AudioFormat(rate, 1, C.ENCODING_PCM_FLOAT))
            flush()
        }
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val done = CountDownLatch(2)
        val error = AtomicReference<Throwable?>(null)
        val pool = Executors.newFixedThreadPool(2)
        try {
            pool.execute {
                try {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    repeat(200) { i ->
                        when (i % 3) {
                            0 -> processor.arm(plan(anchorUs = 0L), LaneSide.OUTGOING)
                            1 -> processor.release()
                            else -> processor.disarm()
                        }
                    }
                } catch (t: Throwable) {
                    error.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
            pool.execute {
                try {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    repeat(200) { i ->
                        processor.mark(1_000_000L + i * 1_000L)
                        processor.queueInput(floats(1024, 0.25f))
                        processor.output
                    }
                } catch (t: Throwable) {
                    error.compareAndSet(null, t)
                } finally {
                    done.countDown()
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertNull(error.get())

        // Re-arming after a release must keep the newly armed plan active across subsequent buffers.
        processor.arm(plan(anchorUs = 0L), LaneSide.OUTGOING)
        processor.release()
        processor.arm(plan(anchorUs = 5_000_000L), LaneSide.OUTGOING)
        processor.mark(1_000_000L)
        processor.queueInput(floats(rate, 0.5f))
        processor.output
        assertTrue(processor.isArmed)

        processor.disarm()
        assertFalse(processor.isArmed)
    }
}
