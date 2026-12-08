package com.music.spotui.di

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossfadeRampTest {
    @Test fun fadeIsNeverOverHalfTheSong() {
        assertEquals(6000L, CrossfadeRamp.fadeMs(6, 200_000))
        assertEquals(5000L, CrossfadeRamp.fadeMs(12, 10_000))
        assertEquals(0L, CrossfadeRamp.fadeMs(0, 200_000))
    }

    @Test fun startsOnlyInTheLastSeconds() {
        assertFalse(CrossfadeRamp.shouldStart(6, 200_000, 100_000))
        assertTrue(CrossfadeRamp.shouldStart(6, 200_000, 194_000))
        assertFalse(CrossfadeRamp.shouldStart(0, 200_000, 199_000))
        assertFalse(CrossfadeRamp.shouldStart(6, 0, 1000))
    }

    @Test fun equalPowerKeepsLoudnessLevel() {
        for (i in 0..10) {
            val t = i / 10f
            val a = CrossfadeRamp.incomingGain(t); val b = CrossfadeRamp.outgoingGain(t)
            assertEquals(1f, a * a + b * b, 1e-4f)
        }
        assertEquals(0f, CrossfadeRamp.incomingGain(0f), 1e-6f)
        assertEquals(1f, CrossfadeRamp.incomingGain(1f), 1e-6f)
        assertEquals(1f, CrossfadeRamp.progress(9999, 5000), 0f)
    }

    @Test fun engineTransitionPolicyRespectsModeAndSameTrack() {
        assertEquals(0, EngineTransitionPolicy.effectiveFadeSeconds(automixOn = false, crossfadeSeconds = 0))
        assertEquals(6, EngineTransitionPolicy.effectiveFadeSeconds(automixOn = false, crossfadeSeconds = 6))
        assertEquals(12, EngineTransitionPolicy.effectiveFadeSeconds(automixOn = false, crossfadeSeconds = 20))
        assertEquals(3, EngineTransitionPolicy.effectiveFadeSeconds(automixOn = true, crossfadeSeconds = 10))

        // Cross-engine switch (Spotify <-> YTM) fades when active and playing a different track
        assertTrue(EngineTransitionPolicy.shouldFadeHandoff(sameTrack = false, wasPlaying = true, automixOn = false, crossfadeSeconds = 6))
        assertEquals(EngineTransitionPolicy.ENGINE_SWITCH_FADE_OUT_MS, EngineTransitionPolicy.handoffFadeOutMs(false, true, false, 6))
        assertEquals(EngineTransitionPolicy.ENGINE_SWITCH_FADE_IN_MS, EngineTransitionPolicy.handoffFadeInMs(false, true, false, 6))

        // AutoMix active uses Spotify fade (3s -> capped at ENGINE_SWITCH_FADE_IN_MS)
        assertTrue(EngineTransitionPolicy.shouldFadeHandoff(sameTrack = false, wasPlaying = true, automixOn = true, crossfadeSeconds = 0))
        assertEquals(EngineTransitionPolicy.ENGINE_SWITCH_FADE_OUT_MS, EngineTransitionPolicy.handoffFadeOutMs(false, true, true, 0))

        // Same-track handoffs (offline switch, late extension, reopen) never fade/overlap
        assertFalse(EngineTransitionPolicy.shouldFadeHandoff(sameTrack = true, wasPlaying = true, automixOn = false, crossfadeSeconds = 6))
        assertEquals(0L, EngineTransitionPolicy.handoffFadeOutMs(true, true, false, 6))
        assertEquals(0L, EngineTransitionPolicy.handoffFadeInMs(true, true, false, 6))

        // Paused or OFF -> instant switch
        assertFalse(EngineTransitionPolicy.shouldFadeHandoff(sameTrack = false, wasPlaying = false, automixOn = false, crossfadeSeconds = 6))
        assertFalse(EngineTransitionPolicy.shouldFadeHandoff(sameTrack = false, wasPlaying = true, automixOn = false, crossfadeSeconds = 0))
    }
}
