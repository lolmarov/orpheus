package com.music.spotui.ui.screens

import com.music.spotui.data.repository.AccountStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioural checks for the production Samples autoplay rules in YtmSamplesScreen.kt:
 * one gate for autoplay, one pause target, stale load cancellation and frame binding.
 */
class SamplePlaybackTest {

    private class FakeSink : SamplePlaybackSink {
        val events = mutableListOf<String>()
        var requestedPlay = false
        var stopCount = 0
        var pauseMainCount = 0

        override fun stopAndClear() {
            stopCount += 1
            requestedPlay = false
            events += "stop"
        }

        override fun setPlayWhenReady(playing: Boolean) {
            requestedPlay = playing
            events += "playWhenReady=$playing"
        }

        override fun pauseMainAudio() {
            pauseMainCount += 1
            events += "pauseMain"
        }
    }

    private fun controller(sink: FakeSink): SamplePlaybackController =
        SamplePlaybackController(sink, onState = {})

    @Test
    fun autoplayRequiresResumedReadyCurrentNotPausedSheetClosedSameAccount() {
        assertTrue(
            canAutoplay(
                resumed = true,
                readyVideoId = "A",
                currentVideoId = "A",
                userPaused = false,
                sheetOpen = false,
                attachedAccountKey = "acc1",
                accountKey = "acc1",
            ),
        )
        assertFalse(canAutoplay(true, "A", "A", false, false, "acc1", "acc2"))
        assertFalse(canAutoplay(false, "A", "A", false, false, "acc1", "acc1"))
        assertFalse(canAutoplay(true, null, "A", false, false, "acc1", "acc1"))
        assertFalse(canAutoplay(true, "B", "A", false, false, "acc1", "acc1"))
        assertFalse(canAutoplay(true, "A", "A", true, false, "acc1", "acc1"))
        assertFalse(canAutoplay(true, "A", "A", false, true, "acc1", "acc1"))
        assertFalse(canAutoplay(true, "A", "A", false, false, null, "acc1"))
    }

    @Test
    fun mainAudioPausesExactlyOneOwner() {
        assertEquals(SampleMainAudioTarget.NONE, sampleMainAudioTarget(songPlaying = false, localActive = false))
        assertEquals(SampleMainAudioTarget.LOCAL_PLAYER, sampleMainAudioTarget(songPlaying = false, localActive = true))
        // SongPlayer.pause already forwards to LocalPlayer, so only SongPlayer is asked.
        assertEquals(SampleMainAudioTarget.SONG_PLAYER, sampleMainAudioTarget(songPlaying = true, localActive = true))
        assertEquals(SampleMainAudioTarget.SONG_PLAYER, sampleMainAudioTarget(songPlaying = true, localActive = false))
    }

    @Test
    fun accountIdentityChangesWithProfileOrConnection() {
        val a = samplesAccountIdentity(AccountStatus(ytmConnected = true, ytmUser = "u1", ytmAccountKey = "k1"))
        val b = samplesAccountIdentity(AccountStatus(ytmConnected = true, ytmUser = "u2", ytmAccountKey = "k2"))
        val off = samplesAccountIdentity(AccountStatus(ytmConnected = false))
        assertTrue(a != b)
        assertTrue(a != off)
    }

    @Test
    fun pauseWhileAwaitingSourceAndLateResultDoesNotStartPlayback() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onPause()
        assertFalse(sink.requestedPlay)

        var attached = false
        val accepted = c.onSourceLoaded(token, "A", hasSource = true) { attached = true }

        assertTrue(accepted)
        assertTrue(attached)
        assertFalse("late result after ON_PAUSE must not request playback", sink.requestedPlay)
        assertEquals(listOf("stop", "pauseMain", "playWhenReady=false"), sink.events)
    }

    @Test
    fun resumeWithoutReadySourceDoesNotPlay() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onPageSelected("A", "acc1")
        c.onPause()
        c.onResume()
        assertFalse(sink.requestedPlay)
    }

    @Test
    fun resumeWithReadyCurrentClipStartsOnce() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        val token = c.onPageSelected("A", "acc1")
        c.onPause()
        c.onResume()
        assertFalse(sink.requestedPlay)
        c.onSourceLoaded(token, "A", hasSource = true) {}
        assertTrue(sink.requestedPlay)
        c.onPause()
        assertFalse(sink.requestedPlay)
        c.onResume()
        assertTrue(sink.requestedPlay)
    }

    @Test
    fun selectingBStopsAndClearsPreviousAndRejectsLateA() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val tokenA = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(tokenA, "A", hasSource = true) {}
        assertTrue(sink.requestedPlay)

        val tokenB = c.onPageSelected("B", "acc1")
        assertFalse("old clip must be silenced on switch", sink.requestedPlay)
        val stopsAfterSwitch = sink.stopCount

        // A's late load must not attach or start.
        var attachedA = false
        assertFalse(c.onSourceLoaded(tokenA, "A", hasSource = true) { attachedA = true })
        assertFalse(attachedA)
        assertFalse(sink.requestedPlay)

        c.onSourceLoaded(tokenB, "B", hasSource = true) {}
        assertTrue(sink.requestedPlay)
        assertEquals(stopsAfterSwitch, sink.stopCount)
    }

    @Test
    fun staleFrameFromPreviousClipDoesNotBindToNewClip() {
        val sink = FakeSink()
        var state = SamplePlaybackState()
        val c = SamplePlaybackController(sink, onState = { state = it })
        c.onEnterFeed()
        val tokenA = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(tokenA, "A", hasSource = true) {}
        c.onRenderedFirstFrame("A")
        assertEquals("A", state.firstFrameVideoId)

        // The last frame of A must not be attributed to B after the switch.
        c.onPageSelected("B", "acc1")
        assertNull(state.firstFrameVideoId)
        c.onRenderedFirstFrame("A")
        assertNull(state.firstFrameVideoId)
        c.onRenderedFirstFrame("B")
        assertNull(state.firstFrameVideoId)

        val tokenB = c.onPageSelected("B", "acc1")
        c.onSourceLoaded(tokenB, "B", hasSource = true) {}
        c.onRenderedFirstFrame("A")
        assertNull("late frame from A must not be recorded for B", state.firstFrameVideoId)
        c.onRenderedFirstFrame("B")
        assertEquals("B", state.firstFrameVideoId)
    }

    @Test
    fun sheetOpenPausesAndBlocksAutoplayUntilClosed() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(token, "A", hasSource = true) {}
        assertTrue(sink.requestedPlay)

        c.onSheetChanged(true)
        assertFalse(sink.requestedPlay)
        c.onResume()
        assertFalse(sink.requestedPlay)
        c.onSheetChanged(false)
        // Sheet open marked userPaused, so closing it does not start playback.
        assertFalse(sink.requestedPlay)
    }

    @Test
    fun manualPauseAndPlayToggleSurvivesResume() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(token, "A", hasSource = true) {}
        assertTrue(sink.requestedPlay)

        c.onTogglePlayPause()
        assertFalse(sink.requestedPlay)
        c.onPause()
        c.onResume()
        assertFalse(sink.requestedPlay)

        c.onTogglePlayPause()
        assertTrue(sink.requestedPlay)
    }

    @Test
    fun leavingFeedStopsClearsAndCancelsPendingLoad() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(token, "A", hasSource = true) {}
        c.onLeaveFeed()

        assertFalse(sink.requestedPlay)
        assertTrue(sink.stopCount >= 2)
        assertFalse(c.onSourceLoaded(token, "A", hasSource = true) {})
        assertFalse(c.onSourceLoaded(c.onPageSelected("B", "acc1"), "B", hasSource = true) {})
        assertFalse(sink.requestedPlay)
        // Resume outside the feed must never touch playback.
        c.onResume()
        assertFalse(sink.requestedPlay)
        assertEquals(1, sink.pauseMainCount)
    }

    @Test
    fun accountSwitchStopsClearsAndRejectsOldAccountSource() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onSourceLoaded(token, "A", hasSource = true) {}
        assertTrue(sink.requestedPlay)

        c.onAccountChanged("acc2")
        assertFalse(sink.requestedPlay)
        assertFalse(c.onSourceLoaded(token, "A", hasSource = true) {})
        assertFalse(sink.requestedPlay)
    }

    @Test
    fun playFullSilencesAndIgnoresPendingLoad() {
        val sink = FakeSink()
        val c = controller(sink)
        c.onEnterFeed()
        c.onResume()
        val token = c.onPageSelected("A", "acc1")
        c.onPlayFull()
        assertFalse(sink.requestedPlay)
        assertFalse(c.onSourceLoaded(token, "A", hasSource = true) {})
        c.onResume()
        assertFalse(sink.requestedPlay)
    }
}
