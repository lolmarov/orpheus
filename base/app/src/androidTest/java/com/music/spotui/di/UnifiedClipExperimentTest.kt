package com.music.spotui.di

import android.graphics.SurfaceTexture
import android.net.Uri
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.OptIn
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
@OptIn(UnstableApi::class)
class UnifiedClipExperimentTest {
    @Test
    fun healthyMergedClipRendersFirstFrameSeeksAndKeepsAudioAfterDetach() {
        val audio = asset(AUDIO_ASSET)
        val video = asset(VIDEO_ASSET)
        val rendered = AtomicBoolean(false)
        val error = AtomicReference<PlaybackException>()
        val texture = SurfaceTexture(false)
        val surface = Surface(texture)
        val player = onMain {
            ExoPlayer.Builder(instrumentation.targetContext).build().apply {
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onRenderedFirstFrame() { rendered.set(true) }
                    override fun onPlayerError(e: PlaybackException) { error.set(e) }
                })
                setVideoSurface(surface)
                setMediaSource(
                    MergingMediaSource(
                        true, true, audioSource(audio),
                        progressive(DataSource.Factory { ByteArrayDataSource(video) }, VIDEO_ITEM),
                    ),
                )
                prepare()
                play()
            }
        }
        try {
            await("first frame") { onMain { rendered.get() } }
            assertNull("healthy clip error ${error.get()}", error.get())
            await("advance before seek") { onMain { player.currentPosition >= 300 } }
            onMain { player.seekTo(4_500) }
            await("seek") { onMain { player.currentPosition >= 4_800 } }
            onMain { player.setVideoSurface(null) }
            val base = onMain { player.currentPosition }
            await("detached audio progress") { onMain { player.currentPosition >= base + 300 } }
            onMain {
                assertTrue("audio must keep playing", player.isPlaying)
                assertTrue(player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                assertEquals(0f, player.volume, 0f)
                assertNull("healthy clip error ${error.get()}", error.get())
            }
        } finally {
            runCatching { onMain { player.release() } }
            runCatching { surface.release(); texture.release() }
        }
    }

    @Test
    fun earlyVideoReadErrorRecoversToAudioOnly() = runFailureScenario("early", late = false)
    @Test
    fun lateThrottledVideoReadErrorRecoversToAudioOnly() = runFailureScenario("late", late = true)
    private fun runFailureScenario(label: String, late: Boolean) {
        val audio = asset(AUDIO_ASSET)
        val video = asset(VIDEO_ASSET)
        val released = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val autoTransition = AtomicBoolean(false)
        val error = AtomicReference<PlaybackException>()
        val videoSource = FailingVideoDataSource(
            delegate = ByteArrayDataSource(video),
            throttleMs = if (late) 10 else 0,
            gateBytes = if (late) 150_000 else Long.MAX_VALUE,
            failBytes = if (late) 200_000 else 0,
            released = released,
        )
        val audioOnly = audioSource(audio)
        val player = onMain {
            ExoPlayer.Builder(instrumentation.targetContext).build().apply {
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onPlayerError(e: PlaybackException) { error.set(e); failed.set(true) }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) autoTransition.set(true)
                    }
                })
                setMediaSource(
                    MergingMediaSource(
                        true, true, audioOnly,
                        progressive(DataSource.Factory { videoSource }, VIDEO_ITEM),
                    ),
                )
                prepare()
                play()
            }
        }
        try {
            if (late) {
                await("$label position > 900ms") { onMain { player.currentPosition > 900 } }
                released.set(true)
            }
            await("$label video failure") { onMain { failed.get() } }
            assertTrue("$label must fail in the video source", videoSource.failures > 0)
            val measured = onMain { player.currentPosition }
            val recoveryStart = SystemClock.elapsedRealtime()
            assertTrue("$label failed at $measured ms", !late || measured >= 900)
            onMain {
                error.set(null)
                player.stop()
                player.setMediaSource(audioSource(audio), measured)
                player.prepare()
                player.play()
            }
            await("$label audio-only ready") { onMain { player.playbackState == Player.STATE_READY } }
            onMain {
                android.util.Log.i("UnifiedClip", "$label atMs=$measured recoveryMs=${SystemClock.elapsedRealtime() - recoveryStart} resumedMs=${player.currentPosition}")
                assertEquals("$label position", measured.toDouble(), player.currentPosition.toDouble(), 700.0)
                assertTrue("$label audio selected", player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO))
                assertFalse("$label video selected", player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO))
                assertNull("$label error", error.get())
                assertEquals("$label queue size", 1, player.mediaItemCount)
                assertEquals("$label queue index", 0, player.currentMediaItemIndex)
            }
            await("$label audio-only progress") { onMain { player.currentPosition >= measured + 300 } }
            onMain {
                assertTrue("$label playing", player.isPlaying)
                assertEquals(0f, player.volume, 0f)
                assertEquals(1, player.mediaItemCount)
                assertFalse("$label auto next", autoTransition.get())
                assertNull("$label recovery error", error.get())
            }
        } finally {
            released.set(true)
            runCatching { onMain { player.release() } }
        }
    }

    private fun audioSource(audio: ByteArray) =
        progressive(DataSource.Factory { ByteArrayDataSource(audio) }, AUDIO_ITEM)
    private fun progressive(factory: DataSource.Factory, item: MediaItem) =
        ProgressiveMediaSource.Factory(factory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(0))
            .createMediaSource(item)
    private fun asset(name: String): ByteArray = instrumentation.context.assets.open(name).use { it.readBytes() }
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private fun <T> onMain(block: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(block) }
        return checkNotNull(result).getOrThrow()
    }
    private fun await(label: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (!condition()) {
            if (SystemClock.elapsedRealtime() > deadline) throw AssertionError("Timed out: $label")
            Thread.sleep(20)
        }
    }
    /** Wraps a real [ByteArrayDataSource]; fails the video read path early or mid-playback. */
    private class FailingVideoDataSource(
        private val delegate: DataSource,
        private val throttleMs: Long,
        private val gateBytes: Long,
        private val failBytes: Long,
        private val released: AtomicBoolean,
    ) : DataSource {
        private var bytesRead = 0L
        @Volatile
        var failures = 0
            private set
        override fun addTransferListener(transferListener: TransferListener) =
            delegate.addTransferListener(transferListener)
        override fun open(dataSpec: DataSpec): Long = delegate.open(dataSpec)
        override fun getUri(): Uri? = delegate.getUri()
        override fun close() = delegate.close()
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesRead >= failBytes) {
                failures++
                throw IOException("simulated video read failure after $bytesRead bytes")
            }
            if (throttleMs > 0) Thread.sleep(throttleMs)
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (bytesRead >= gateBytes && !released.get() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(5)
            }
            val count = delegate.read(buffer, offset, length)
            if (count > 0) bytesRead += count
            return count
        }
    }
    private companion object {
        const val AUDIO_ASSET = "r12_audio.m4a"
        const val VIDEO_ASSET = "r12_video.mp4"
        val AUDIO_ITEM = MediaItem.Builder().setUri(Uri.parse("bytearray://r12_audio.m4a")).setMimeType("audio/mp4").build()
        val VIDEO_ITEM = MediaItem.Builder().setUri(Uri.parse("bytearray://r12_video.mp4")).setMimeType("video/mp4").build()
    }
}
