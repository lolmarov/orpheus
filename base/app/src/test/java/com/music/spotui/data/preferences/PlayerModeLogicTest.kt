package com.music.spotui.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerModeLogicTest {

    @Test
    fun preferredModeParsesClipAndDefaultsToAudio() {
        assertEquals(PreferredMediaMode.CLIP, PreferredMediaMode.parse("CLIP"))
        assertEquals(PreferredMediaMode.CLIP, PreferredMediaMode.parse("clip"))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse("AUDIO"))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse(null))
        assertEquals(PreferredMediaMode.AUDIO, PreferredMediaMode.parse("UNKNOWN"))
    }

    @Test
    fun clipPreferenceSurvivesTrackWithoutVideoWhileHidingSwitch() {
        val trackWithoutVideo = PlayerModeLogic.computeMediaState(
            preferredMode = PreferredMediaMode.CLIP,
            hasVideo = false,
            hasCanvas = true,
            canvasAndClipsEnabled = true,
            canvasCleanRequested = false,
        )
        assertFalse(trackWithoutVideo.showClipSwitch)
        assertFalse(trackWithoutVideo.effectiveIsClip)
        assertTrue(trackWithoutVideo.effectiveIsCanvas)

        // Switching to a subsequent track with a video automatically activates Clip mode
        val nextTrackWithVideo = PlayerModeLogic.computeMediaState(
            preferredMode = PreferredMediaMode.CLIP,
            hasVideo = true,
            hasCanvas = true,
            canvasAndClipsEnabled = true,
            canvasCleanRequested = false,
        )
        assertTrue(nextTrackWithVideo.showClipSwitch)
        assertTrue(nextTrackWithVideo.effectiveIsClip)
        assertFalse(nextTrackWithVideo.effectiveIsCanvas)
    }

    @Test
    fun audioModePlaysCanvasAutomaticallyWhenEnabledAndAvailable() {
        val state = PlayerModeLogic.computeMediaState(
            preferredMode = PreferredMediaMode.AUDIO,
            hasVideo = true,
            hasCanvas = true,
            canvasAndClipsEnabled = true,
            canvasCleanRequested = false,
        )
        assertTrue(state.showClipSwitch)
        assertFalse(state.effectiveIsClip)
        assertTrue(state.effectiveIsCanvas)
        assertFalse(state.canvasClean)
    }

    @Test
    fun canvasCleanTogglesOnlyWhenCanvasIsActiveAndResetsOtherwise() {
        val entered = PlayerModeLogic.toggleCanvasClean(effectiveIsCanvas = true, currentCanvasClean = false)
        assertTrue(entered)

        val exited = PlayerModeLogic.toggleCanvasClean(effectiveIsCanvas = true, currentCanvasClean = entered)
        assertFalse(exited)

        val onCoverOnly = PlayerModeLogic.toggleCanvasClean(effectiveIsCanvas = false, currentCanvasClean = true)
        assertFalse(onCoverOnly)

        val clipOverridesClean = PlayerModeLogic.computeMediaState(
            preferredMode = PreferredMediaMode.CLIP,
            hasVideo = true,
            hasCanvas = true,
            canvasAndClipsEnabled = true,
            canvasCleanRequested = true,
        )
        assertTrue(clipOverridesClean.effectiveIsClip)
        assertFalse(clipOverridesClean.effectiveIsCanvas)
        assertFalse(clipOverridesClean.canvasClean)
    }
}
