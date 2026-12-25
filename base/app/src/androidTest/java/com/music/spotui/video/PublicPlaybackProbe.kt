package com.music.spotui.video

import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import com.music.spotui.extensions.MediaDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.video.PlaceholderSurface

/** Public first bytes by default. Explicit decode=true probes 15 s with muted decoders, no account. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PublicPlaybackProbe {
    @Test fun audioAndVideoShareOnePlayableAnswer() {
        val ids = InstrumentationRegistry.getArguments().getString("publicVideoId").orEmpty().split(",")
        assumeTrue(ids.size <= 10 && ids.all { it.matches(Regex("[A-Za-z0-9_-]{11}")) })
        val errors = mutableListOf<String>()
        ids.forEachIndexed { index, id ->
            try {
                checkTrack(index, id)
            } catch (e: AssertionError) {
                errors.add("#$index ${e.message}")
            } catch (e: Exception) {
                errors.add("#$index ${e.javaClass.simpleName}")
            }
        }
        assertTrue(errors.joinToString(), errors.isEmpty())
    }

    private fun checkTrack(index: Int, id: String) {
        val watch = "https://www.youtube.com/watch?v=$id"
        val start = SystemClock.elapsedRealtime()
        val info = try {
            YouTubeSource.playbackInfo(watch)
        } catch (e: Exception) {
            fail("Metadata failed (${e.javaClass.simpleName})")
            return
        }
        val ready = SystemClock.elapsedRealtime()
        val cached = YouTubeSource.playbackInfo(watch)
        val cacheMs = SystemClock.elapsedRealtime() - ready
        assertTrue("Unexpected cache miss", info === cached)
        val audio = info.audioStreams.maxByOrNull { it.averageBitrate } ?: error("No audio")
        val video = info.videoOnlyStreams.filter { it.height in 1..720 && it.codec.orEmpty().startsWith("avc") }
            .maxByOrNull { it.height } ?: error("No video")
        Log.i("OrpheusProbe", "n=$index metadataMs=${ready - start} cacheMs=$cacheMs audio=${audio.averageBitrate} height=${video.height}")
        if (InstrumentationRegistry.getArguments().getString("decode") == "true") {
            decode(index, start, audio.content, video.content)
            return
        }
        for ((kind, stream) in listOf("audio" to audio.content, "video" to video.content)) {
            val http = factory(stream).createDataSource()
            val before = SystemClock.elapsedRealtime()
            try {
                http.open(DataSpec.Builder().setUri(stream).setLength(4096L).build())
                assertTrue(http.read(ByteArray(4096), 0, 4096) > 0)
                Log.i("OrpheusProbe", "n=$index $kind firstByteMs=${SystemClock.elapsedRealtime() - before}")
            } catch (e: Exception) {
                fail("$kind open failed (${e.javaClass.simpleName}, HTTP ${http.responseCode})")
            } finally {
                http.close()
            }
        }
    }

    private fun factory(url: String): DefaultHttpDataSource.Factory {
        val headers = YouTubeClipResolver.streamHeaders(url)
        return DefaultHttpDataSource.Factory()
            .apply { headers["User-Agent"]?.let { setUserAgent(it) } }
            .setDefaultRequestProperties(headers - "User-Agent")
    }

    // Isolate Media3 + CDN, without UI, on-disk media cache, history or any user playback session.
    private fun decode(index: Int, start: Long, audio: String, video: String) {
        val device = InstrumentationRegistry.getInstrumentation()
        val context = device.targetContext
        val surface = PlaceholderSurface.newInstance(context, false)
        val players = mutableListOf<ExoPlayer>()
        var frameAt = -1L
        var advanceAt = -1L
        var beginAt = -1L
        val stalls = intArrayOf(0, 0)
        fun elapsed() = SystemClock.elapsedRealtime() - start
        try {
            device.runOnMainSync {
                listOf(audio, video).forEachIndexed { i, url ->
                    val control = DefaultLoadControl.Builder()
                        .setBufferDurationsMs(15_000, 45_000, if (i == 0) 1200 else 1500, if (i == 0) 2500 else 3000)
                        .build()
                    val player = ExoPlayer.Builder(context).setLoadControl(control).build()
                    players.add(player)
                    player.volume = 0f
                    if (i == 1) player.setVideoSurface(surface)
                    player.addListener(object : Player.Listener {
                        override fun onRenderedFirstFrame() {
                            if (i == 1 && frameAt < 0) frameAt = elapsed()
                        }
                        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                            val http = generateSequence<Throwable>(error) { it.cause }
                                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
                            Log.i("OrpheusProbe", "n=$index part=$i code=${error.errorCode} http=${http?.responseCode} " +
                                "position=${http?.dataSpec?.position} length=${http?.dataSpec?.length}")
                        }
                        override fun onPlaybackStateChanged(state: Int) {
                            if (beginAt >= 0 && state == Player.STATE_BUFFERING) stalls[i]++
                        }
                    })
                    val source = if (i == 1) clipHttpFactory(YouTubeClipResolver.streamHeaders(url))
                    else DataSource.Factory {
                        MediaDataSource().apply {
                            nativeYtm = true
                            YouTubeClipResolver.streamHeaders(url).forEach { (k, v) -> setRequestProperty(k, v) }
                        }
                    }
                    val measured = DataSource.Factory {
                        source.createDataSource().also { data ->
                            if (i == 1) data.addTransferListener(ClipTransfer("test$index", {
                                Log.i("OrpheusProbe", it)
                            }))
                        }
                    }
                    player.setMediaSource(ProgressiveMediaSource.Factory(measured)
                        .createMediaSource(MediaItem.fromUri(url)))
                    player.prepare()
                }
            }
            var completed = false
            while (!completed && elapsed() < 35_000) {
                var error: Int? = null
                device.runOnMainSync {
                    error = players.firstNotNullOfOrNull { it.playerError?.errorCode }
                    if (beginAt < 0 && frameAt >= 0 && players.all { it.playbackState == Player.STATE_READY }) {
                        beginAt = elapsed()
                        players.forEach { it.play() }
                    }
                    if (advanceAt < 0 && players.first().currentPosition > 0) advanceAt = elapsed()
                    completed = players.all { it.currentPosition >= 15_000 }
                }
                if (error != null) fail("Media3 error $error")
                Thread.sleep(25)
            }
            Log.i("OrpheusProbe", "n=$index frameMs=$frameAt beginMs=$beginAt advancingMs=$advanceAt " +
                "audioStalls=${stalls[0]} videoStalls=${stalls[1]} completed=$completed")
            assertTrue("Decoder startup or playback timed out", completed)
        } finally {
            device.runOnMainSync { players.forEach { it.release() } }
            surface.release()
        }
    }
}
