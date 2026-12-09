package com.music.spotui.di

import android.media.audiofx.DynamicsProcessing
import com.music.spotui.data.preferences.EqualizerPref

/**
 * Abstraction over Android's [DynamicsProcessing] so [SystemEqController] can be unit-tested on
 * the JVM without real audio hardware.
 */
internal interface SystemEqSession {
    fun apply(frequenciesHz: FloatArray, gainsDb: FloatArray, preampDb: Float)
    fun setEnabled(enabled: Boolean)
    fun release()
}

internal interface SystemEqSessionFactory {
    fun create(): SystemEqSession?
}

/**
 * Coordinates the Android 9+ (`minSdk 29`) system 10-band [DynamicsProcessing] effect on the
 * global output mix (`audioSession = 0`) for native Spotify WebView playback (`!LocalPlayer.active.value`).
 *
 * When [LocalPlayer] is active (YouTube Music, extensions, downloads, local files),
 * [EqualizerProcessor] processes PCM directly inside ExoPlayer's audio pipeline, so this
 * controller disables the system effect to prevent double equalization.
 */
internal class SystemEqController(
    private val factory: SystemEqSessionFactory,
    private val log: (String) -> Unit = {},
) {
    private val lock = Any()
    private var session: SystemEqSession? = null
    private var unavailable = false

    val isAttached: Boolean
        get() = synchronized(lock) { session != null }

    var isEnabled: Boolean = false
        private set

    fun shouldBeActive(
        eqEnabled: Boolean,
        localPlayerActive: Boolean,
        tuning: EqTuning?,
        loudnessNorm: Boolean = false,
    ): Boolean = !localPlayerActive && ((eqEnabled && tuning != null && !tuning.flat) || loudnessNorm)

    fun sync(
        eqEnabled: Boolean,
        localPlayerActive: Boolean,
        tuning: EqTuning?,
        loudnessNorm: Boolean = false,
    ) {
        synchronized(lock) {
            if (!eqEnabled && !loudnessNorm) {
                session?.let { s ->
                    runCatching { s.setEnabled(false) }
                    runCatching { s.release() }
                }
                session = null
                unavailable = false
                isEnabled = false
                return
            }
            if (!shouldBeActive(eqEnabled, localPlayerActive, tuning, loudnessNorm)) {
                session?.let { s -> runCatching { s.setEnabled(false) } }
                isEnabled = false
                return
            }
            val activeGains = if (eqEnabled && tuning != null) tuning.gainsDb else FLAT_GAINS
            val activePreamp = (if (eqEnabled && tuning != null) tuning.preampDb else 0f) +
                if (loudnessNorm) SPOTIFY_LOUDNESS_OFFSET_DB else 0f
            if (session == null) {
                if (unavailable) return
                session = runCatching { factory.create() }.getOrNull()
                if (session == null) {
                    unavailable = true
                    isEnabled = false
                    log("system eq: DynamicsProcessing unavailable on output mix")
                    return
                }
                log("system eq: DynamicsProcessing attached (10 bands)")
            }
            val s = session ?: return
            runCatching {
                s.apply(EqBands.FREQUENCIES, activeGains, activePreamp)
                s.setEnabled(true)
                isEnabled = true
            }.onFailure { err ->
                log("system eq: DynamicsProcessing update failed: ${err.javaClass.simpleName}: ${err.message}")
                runCatching { s.release() }
                session = null
                isEnabled = false
            }
        }
    }

    internal companion object {
        private val FLAT_GAINS = FloatArray(EqBands.COUNT)
        /** Gentle lift on Spotify WebView (-14 LUFS) when soft loudness matching is active. */
        const val SPOTIFY_LOUDNESS_OFFSET_DB = 1.5f
    }

    fun release() {
        synchronized(lock) {
            session?.let { s ->
                runCatching { s.setEnabled(false) }
                runCatching { s.release() }
            }
            session = null
            unavailable = false
            isEnabled = false
        }
    }
}

private object DynamicsProcessingSystemEqFactory : SystemEqSessionFactory {
    private const val GLOBAL_OUTPUT_MIX_SESSION = 0

    override fun create(): SystemEqSession? {
        return createWithLimiter(true) ?: createWithLimiter(false)
    }

    private fun createWithLimiter(withLimiter: Boolean): SystemEqSession? = runCatching {
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            2,
            true, EqBands.COUNT,
            false, 0,
            false, 0,
            withLimiter,
        ).setPreferredFrameDuration(10f).build()
        val eq = DynamicsProcessing.Eq(true, true, EqBands.COUNT)
        for (i in 0 until EqBands.COUNT) {
            eq.setBand(i, DynamicsProcessing.EqBand(true, EqBands.FREQUENCIES[i], 0f))
        }
        cfg.setPreEqAllChannelsTo(eq)
        cfg.setInputGainAllChannelsTo(0f)
        if (withLimiter) {
            cfg.setLimiterAllChannelsTo(
                DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -0.1f, 0f),
            )
        }
        val dp = DynamicsProcessing(0, GLOBAL_OUTPUT_MIX_SESSION, cfg)
        dp.enabled = false
        DynamicsProcessingSession(dp)
    }.getOrNull()

    private class DynamicsProcessingSession(private val dp: DynamicsProcessing) : SystemEqSession {
        private val lastGains = FloatArray(EqBands.COUNT) { Float.NaN }
        private var lastPreamp = Float.NaN

        override fun apply(frequenciesHz: FloatArray, gainsDb: FloatArray, preampDb: Float) {
            if (lastPreamp != preampDb) {
                dp.setInputGainAllChannelsTo(preampDb)
                lastPreamp = preampDb
            }
            val count = minOf(frequenciesHz.size, gainsDb.size, EqBands.COUNT)
            for (i in 0 until count) {
                val g = gainsDb[i]
                if (lastGains[i] != g) {
                    dp.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, frequenciesHz[i], g))
                    lastGains[i] = g
                }
            }
        }

        override fun setEnabled(enabled: Boolean) {
            if (dp.enabled != enabled) dp.enabled = enabled
        }

        override fun release() {
            runCatching { dp.enabled = false }
            runCatching { dp.release() }
        }
    }
}

/**
 * Single process-wide bridge synchronizing [EqualizerPref] and [LocalPlayer.active] with
 * Android's system 10-band [DynamicsProcessing] for Spotify WebView audio.
 */
object SystemEqBridge {
    internal val controller = SystemEqController(DynamicsProcessingSystemEqFactory) { line ->
        runCatching { app.myspoti.host.android.Logbook.log(line) }
    }

    fun sync(localActive: Boolean = LocalPlayer.active.value) {
        controller.sync(EqualizerPref.enabled, localActive, Equalizer.current, LoudnessNorm.enabled)
    }

    fun release() {
        controller.release()
    }
}
