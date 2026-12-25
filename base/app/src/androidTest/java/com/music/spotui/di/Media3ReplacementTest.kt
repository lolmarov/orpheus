package com.music.spotui.di

import android.app.Instrumentation
import android.net.Uri
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Instrumented probe for [classifyLocalDiscontinuity] against a real Media3 ExoPlayer.
 *
 * The queue holds three entries with the same mediaId (the YouTube Music videoId) so index-only
 * transitions are exercised. A seek inside one entry and a repeat restart stay non-final; a real
 * user move to another entry and a real skip close the outgoing history session exactly once.
 *
 * No network, no audible output (`playWhenReady = false`, `volume = 0f`); the player and copied
 * asset are cleaned up in `finally`. Every ExoPlayer call runs on the main thread, awaits are
 * bounded and off the main thread, and the actual discontinuity reasons are logged as they are.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class Media3ReplacementTest {

    private data class Discontinuity(
        val reason: Int,
        val oldIndex: Int,
        val newIndex: Int,
        val action: DiscontinuityHistoryAction,
    )

    @Test
    fun realSeeksAndQueueMovesReportNonFinalAndExactlyOneFinalEach() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val cacheDir = instrumentation.targetContext.cacheDir
        val copiedFiles = mutableListOf<File>()
        var player: ExoPlayer? = null

        val events = CopyOnWriteArrayList<Discontinuity>()
        val eventLatch = AtomicReference<CountDownLatch?>(null)
        val readyLatch = CountDownLatch(1)

        val listener = object : Player.Listener {
            @Deprecated("Mirrors the callback override used by LocalPlayer.kt.")
            override fun onPositionDiscontinuity(
                old: Player.PositionInfo,
                new: Player.PositionInfo,
                reason: Int,
            ) {
                val action = classifyLocalDiscontinuity(
                    reason = reason,
                    oldMediaItemIndex = old.mediaItemIndex,
                    newMediaItemIndex = new.mediaItemIndex,
                )
                Log.i(
                    TAG,
                    "onPositionDiscontinuity reason=$reason (${reasonName(reason)}) " +
                        "old=${old.mediaItemIndex}@${old.positionMs} " +
                        "new=${new.mediaItemIndex}@${new.positionMs} action=$action",
                )
                events += Discontinuity(
                    reason = reason,
                    oldIndex = old.mediaItemIndex,
                    newIndex = new.mediaItemIndex,
                    action = action,
                )
                eventLatch.get()?.countDown()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                Log.i(TAG, "onPlaybackStateChanged state=$playbackState")
                if (playbackState == Player.STATE_READY) readyLatch.countDown()
            }
        }

        fun awaitEvent(label: String, action: () -> Unit): List<Discontinuity> {
            val before = events.size
            val latch = CountDownLatch(1)
            instrumentation.runOnMainSync {
                eventLatch.set(latch)
                action()
            }
            if (!latch.await(EVENT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                fail("$label produced no position discontinuity; events=${events.drop(before)}")
            }
            instrumentation.runOnMainSync { }
            return events.drop(before)
        }

        try {
            copiedFiles += copyAsset(instrumentation, cacheDir, "tone16.flac", "media3-r8-tone16.flac")
            val file = copiedFiles.single()
            val items = List(3) { mediaItem(file, VIDEO_ID) }

            // Built on the instrumentation main thread, so the player's application looper is main.
            instrumentation.runOnMainSync {
                val exo = ExoPlayer.Builder(instrumentation.targetContext).build()
                player = exo
                exo.volume = 0f
                exo.playWhenReady = false
                exo.addListener(listener)
                exo.setMediaItems(items, 0, 0L)
                exo.prepare()
            }
            if (!readyLatch.await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                fail("ExoPlayer did not reach STATE_READY within ${READY_TIMEOUT_MS}ms; events=$events")
            }
            val positionMs = onMain(instrumentation) { player!!.currentPosition }
            assertTrue("position must be non-negative, was $positionMs", positionMs >= 0L)
            Log.i(TAG, "READY at item 0, positionMs=$positionMs")

            // A real user seek inside the same queue entry keeps the history session open.
            val sameItem = awaitEvent("same-item seek") {
                player!!.seekTo(positionMs + 1_000L)
            }
            assertTrue(
                "an in-place seek must not report a final leaving, got $sameItem",
                sameItem.none { it.action == DiscontinuityHistoryAction.REPORT_FINAL },
            )
            assertTrue(
                "an in-place seek must report a non-final SEEK, got $sameItem",
                sameItem.any {
                    it.reason == Player.DISCONTINUITY_REASON_SEEK &&
                        it.oldIndex == it.newIndex &&
                        it.action == DiscontinuityHistoryAction.REPORT_NON_FINAL
                },
            )

            // A repeat restart of the same entry is the same kind of in-place discontinuity.
            val repeat = awaitEvent("repeat restart") {
                player!!.repeatMode = Player.REPEAT_MODE_ONE
                player!!.seekTo(0L)
            }
            instrumentation.runOnMainSync { player!!.repeatMode = Player.REPEAT_MODE_OFF }
            assertTrue(
                "a repeat restart must not report a final leaving, got $repeat",
                repeat.none { it.action == DiscontinuityHistoryAction.REPORT_FINAL },
            )
            assertTrue(
                "a repeat restart must report a non-final SEEK, got $repeat",
                repeat.any {
                    it.reason == Player.DISCONTINUITY_REASON_SEEK &&
                        it.oldIndex == it.newIndex &&
                        it.action == DiscontinuityHistoryAction.REPORT_NON_FINAL
                },
            )

            // A real user move to the next queue entry with the same mediaId closes the session once.
            val crossItem = awaitEvent("cross-item seek") {
                player!!.seekTo(1, 0L)
            }
            val crossFinals = crossItem.filter { it.action == DiscontinuityHistoryAction.REPORT_FINAL }
            Log.i(TAG, "cross-item phase: events=$crossItem finals=$crossFinals")
            assertEquals(
                "move to another entry with the same mediaId must report exactly one final; " +
                    "observed $crossItem",
                1,
                crossFinals.size,
            )
            if (crossFinals.isNotEmpty()) {
                assertEquals("final report must leave the first item", 0, crossFinals[0].oldIndex)
                assertEquals("final report must arrive on the second item", 1, crossFinals[0].newIndex)
            }

            // A real skip to the following entry also closes exactly one session, between same ids.
            val skip = awaitEvent("seekToNextMediaItem") {
                player!!.seekToNextMediaItem()
            }
            val skipFinals = skip.filter { it.action == DiscontinuityHistoryAction.REPORT_FINAL }
            Log.i(TAG, "skip phase: events=$skip finals=$skipFinals")
            assertEquals(
                "a real skip to another entry must report exactly one final; observed $skip",
                1,
                skipFinals.size,
            )
            if (skipFinals.isNotEmpty()) {
                assertEquals("final report must leave the second item", 1, skipFinals[0].oldIndex)
                assertEquals("final report must arrive on the third item", 2, skipFinals[0].newIndex)
                // seekToNextMediaItem() is an explicit seek on the pinned Media3 version.
                // The queue index changes even though the media IDs are identical.
                assertEquals(Player.DISCONTINUITY_REASON_SEEK, skipFinals.single().reason)
            }
        } finally {
            runCatching {
                instrumentation.runOnMainSync {
                    player?.release()
                }
            }.onFailure { Log.w(TAG, "release failed", it) }
            copiedFiles.forEach { file ->
                if (file.exists() && !file.delete()) Log.w(TAG, "could not delete ${file.name}")
            }
            Log.i(TAG, "cleanup: player released, ${copiedFiles.size} asset file(s) removed")
        }
    }

    @Test
    fun stalledClockRepreparePreservesDuplicateQueueSlotPositionAndUserPause() {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val file = copyAsset(instrument, instrument.targetContext.cacheDir, "tone16.flac", "r9-reprepare.flac")
        val exo = onMain(instrument) { ExoPlayer.Builder(instrument.targetContext).build() }
        val ready = AtomicReference(CountDownLatch(1))
        val transitions = CopyOnWriteArrayList<Int>()
        try {
            onMain(instrument) {
                exo.volume = 0f
                exo.addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == Player.STATE_READY) ready.get().countDown()
                    }
                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        transitions += reason
                    }
                })
                exo.setMediaItems(List(3) { mediaItem(file, VIDEO_ID) }, 1, 200L)
                exo.prepare()
            }
            assertTrue("initial ready", ready.get().await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            val restored = CountDownLatch(1)
            val before = onMain(instrument) {
                transitions.clear()
                val position = exo.currentPosition
                ready.set(restored)
                // Exercise the same calls as the stalled-clock path with a real renderer.
                exo.playWhenReady = true
                exo.stop()
                val retainedIntent = exo.playWhenReady
                exo.prepare()
                exo.pause()
                position to retainedIntent
            }
            assertTrue("recovered ready", restored.await(READY_TIMEOUT_MS, TimeUnit.MILLISECONDS))
            assertTrue("stop must preserve the play intent", before.second)
            assertTrue("nonzero start", before.first > 0L)
            val after = onMain(instrument) {
                Triple(exo.currentMediaItemIndex, exo.currentPosition, exo.playWhenReady)
            }
            assertEquals(1, after.first)
            assertTrue("position changed $before -> $after", kotlin.math.abs(after.second - before.first) < 100L)
            assertEquals(false, after.third)
            assertTrue("unexpected track changes $transitions", transitions.isEmpty())
        } finally {
            onMain(instrument) { exo.release() }
            file.delete()
        }
    }

    /** A common Media3 clock for aligned streams. The video fixture is silent and six seconds long. */
    @Test fun mergedPlaybackSeekAndVideoLossKeepTheAudioPosition() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val dir = inst.targetContext.cacheDir
        val audio = copyAsset(inst, dir, "tone16.flac", "r10-audio.flac")
        val video = copyAsset(inst, dir, "r10-video.mp4", "r10-video.mp4")
        val exo = onMain(inst) { ExoPlayer.Builder(inst.targetContext).build().apply { volume = 0f } }
        val gate = PlaybackStall()
        val stalls = java.util.concurrent.atomic.AtomicInteger()
        val started = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val resumed = CountDownLatch(1)
        val missing = AtomicReference<String>()
        val source = androidx.media3.exoplayer.source.ProgressiveMediaSource.Factory(
            androidx.media3.datasource.DefaultDataSource.Factory(inst.targetContext))
        try {
            onMain(inst) {
                exo.addListener(object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        val moved = events.containsAny(Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_MEDIA_ITEM_TRANSITION)
                        if (gate.update(player.isPlaying,
                            player.playWhenReady && player.playbackState == Player.STATE_BUFFERING, moved)) stalls.incrementAndGet()
                        if (player.isPlaying) started.countDown()
                        if (player.playbackState == Player.STATE_READY && player.currentPosition >= 2000L) {
                            if (player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)) ready.countDown()
                            else resumed.countDown()
                        }
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        missing.set(error.errorCodeName)
                    }
                })
                exo.setMediaSource(androidx.media3.exoplayer.source.MergingMediaSource(
                    true, true, source.createMediaSource(mediaItem(audio, VIDEO_ID)),
                    source.createMediaSource(mediaItem(video, VIDEO_ID))))
                exo.prepare()
                exo.play()
            }
            assertTrue("merged start ${missing.get()}", started.await(20, TimeUnit.SECONDS))
            onMain(inst) {
                assertTrue(exo.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO))
                exo.seekTo(2400L)
            }
            assertTrue("merged seek ${missing.get()}", ready.await(10, TimeUnit.SECONDS))
            val position = onMain(inst) {
                exo.pause()
                val at = exo.currentPosition
                exo.setMediaSource(source.createMediaSource(mediaItem(audio, VIDEO_ID)), at)
                exo.prepare()
                at
            }
            assertTrue("audio fallback ${missing.get()}", resumed.await(10, TimeUnit.SECONDS))
            onMain(inst) {
                assertTrue(kotlin.math.abs(position - exo.currentPosition) < 100)
                assertEquals(false, exo.playWhenReady)
                assertEquals(0, stalls.get())
            }
        } finally {
            onMain(inst) { exo.release() }
            audio.delete()
            video.delete()
        }
    }

    private fun mediaItem(file: File, videoId: String): MediaItem =
        MediaItem.Builder()
            .setUri(Uri.fromFile(file))
            .setMediaId(videoId)
            .build()

    private fun copyAsset(
        instrumentation: Instrumentation,
        cacheDir: File,
        assetName: String,
        targetName: String,
    ): File {
        val target = File(cacheDir, targetName)
        instrumentation.context.assets.open(assetName).use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        Log.i(TAG, "copied asset $assetName -> ${target.name} (${target.length()} bytes)")
        return target
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> onMain(instrumentation: Instrumentation, block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        return result as T
    }

    private fun reasonName(reason: Int): String = when (reason) {
        Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> "AUTO_TRANSITION"
        Player.DISCONTINUITY_REASON_SEEK -> "SEEK"
        Player.DISCONTINUITY_REASON_SKIP -> "SKIP"
        Player.DISCONTINUITY_REASON_REMOVE -> "REMOVE"
        Player.DISCONTINUITY_REASON_INTERNAL -> "INTERNAL"
        else -> "OTHER"
    }

    private companion object {
        const val TAG = "Media3R8"
        const val VIDEO_ID = "r8SameVideoId0001"
        const val READY_TIMEOUT_MS = 20_000L
        const val EVENT_TIMEOUT_MS = 5_000L
    }
}
