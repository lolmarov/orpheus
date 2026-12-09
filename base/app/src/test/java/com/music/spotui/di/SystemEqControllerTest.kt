package com.music.spotui.di

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemEqControllerTest {
    private class FakeSession : SystemEqSession {
        var appliedFrequencies: FloatArray? = null
        var appliedGains: FloatArray? = null
        var appliedPreamp: Float? = null
        var active = false
        var released = false
        var applyCount = 0

        override fun apply(frequenciesHz: FloatArray, gainsDb: FloatArray, preampDb: Float) {
            appliedFrequencies = frequenciesHz.copyOf()
            appliedGains = gainsDb.copyOf()
            appliedPreamp = preampDb
            applyCount++
        }

        override fun setEnabled(enabled: Boolean) {
            this.active = enabled
        }

        override fun release() {
            released = true
            active = false
        }
    }

    private class FakeFactory(private val allowCreate: Boolean = true) : SystemEqSessionFactory {
        val sessions = mutableListOf<FakeSession>()
        override fun create(): SystemEqSession? {
            if (!allowCreate) return null
            return FakeSession().also { sessions += it }
        }
    }

    @Test fun attachesAndAppliesExactTenBandsAndPreampForSpotifyWebView() {
        val factory = FakeFactory()
        val controller = SystemEqController(factory)
        val gains = floatArrayOf(4f, 3f, 1f, 0f, -1f, 2f, 3f, 2f, 1f, 0f)
        val tuning = EqTuning(gains, preampDb = -3.5f)

        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = tuning)

        assertTrue(controller.isAttached)
        assertTrue(controller.isEnabled)
        val session = factory.sessions.single()
        assertTrue(session.active)
        assertArrayEquals(EqBands.FREQUENCIES, session.appliedFrequencies!!, 0f)
        assertEquals(10, session.appliedFrequencies!!.size)
        assertArrayEquals(gains, session.appliedGains!!, 0f)
        assertEquals(-3.5f, session.appliedPreamp!!, 0f)
    }

    @Test fun disablesImmediatelyWhenLocalPlayerIsActiveToPreventDoubleEq() {
        val factory = FakeFactory()
        val controller = SystemEqController(factory)
        val tuning = EqTuning(FloatArray(10).also { it[0] = 6f }, preampDb = -4f)

        // Spotify WebView playing -> enabled
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = tuning)
        val session = factory.sessions.single()
        assertTrue(session.active)

        // Switch to LocalPlayer (YTM / FLAC extension / download) -> disabled without releasing
        controller.sync(eqEnabled = true, localPlayerActive = true, tuning = tuning)
        assertFalse(controller.isEnabled)
        assertFalse(session.active)
        assertFalse(session.released)

        // Switch back to Spotify WebView -> re-enabled on the same session
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = tuning)
        assertTrue(controller.isEnabled)
        assertTrue(session.active)
        assertEquals(1, factory.sessions.size)
    }

    @Test fun flatCurveDisablesEffectAndDisablingEqReleasesSession() {
        val factory = FakeFactory()
        val controller = SystemEqController(factory)

        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = EqTuning(FloatArray(10), 0f))
        assertFalse(controller.isAttached)
        assertFalse(controller.isEnabled)

        val nonFlat = EqTuning(FloatArray(10).also { it[5] = 3f }, 0f)
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = nonFlat)
        val session = factory.sessions.single()
        assertTrue(session.active)

        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = EqTuning(FloatArray(10), 0f))
        assertFalse(session.active)
        assertFalse(session.released)

        controller.sync(eqEnabled = false, localPlayerActive = false, tuning = null)
        assertTrue(session.released)
        assertFalse(controller.isAttached)
        assertFalse(controller.isEnabled)
    }

    @Test fun liveSliderChangesUpdateSessionWhenSpotifyActive() {
        val factory = FakeFactory()
        val controller = SystemEqController(factory)

        val t1 = EqTuning(FloatArray(10).also { it[1] = 2f }, -1f)
        val t2 = EqTuning(FloatArray(10).also { it[1] = 5f }, -2.5f)
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = t1)
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = t2)

        val session = factory.sessions.single()
        assertEquals(2, session.applyCount)
        assertEquals(5f, session.appliedGains!![1], 0f)
        assertEquals(-2.5f, session.appliedPreamp!!, 0f)
    }

    @Test fun unavailableHardwareDoesNotCrashOrRetryRepeatedly() {
        val factory = FakeFactory(allowCreate = false)
        val logs = mutableListOf<String>()
        val controller = SystemEqController(factory) { logs += it }
        val tuning = EqTuning(FloatArray(10).also { it[0] = 5f }, -2f)

        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = tuning)
        controller.sync(eqEnabled = true, localPlayerActive = false, tuning = tuning)

        assertFalse(controller.isAttached)
        assertFalse(controller.isEnabled)
        assertEquals(1, logs.size)
    }

    @Test fun loudnessNormActivatesSystemEqEvenWhenEqIsDisabledOrFlat() {
        val factory = FakeFactory()
        val controller = SystemEqController(factory)

        controller.sync(eqEnabled = false, localPlayerActive = false, tuning = null, loudnessNorm = true)
        assertTrue(controller.isAttached)
        assertTrue(controller.isEnabled)
        val session = factory.sessions.single()
        assertTrue(session.active)
        assertArrayEquals(FloatArray(10), session.appliedGains!!, 0f)
        assertEquals(SystemEqController.SPOTIFY_LOUDNESS_OFFSET_DB, session.appliedPreamp!!, 0.001f)

        // Switching to LocalPlayer disables DynamicsProcessing to avoid double normalization
        controller.sync(eqEnabled = false, localPlayerActive = true, tuning = null, loudnessNorm = true)
        assertFalse(controller.isEnabled)
        assertFalse(session.active)
        assertFalse(session.released)

        // Turning loudness norm off when EQ is off releases the session
        controller.sync(eqEnabled = false, localPlayerActive = false, tuning = null, loudnessNorm = false)
        assertTrue(session.released)
        assertFalse(controller.isAttached)
    }
}
