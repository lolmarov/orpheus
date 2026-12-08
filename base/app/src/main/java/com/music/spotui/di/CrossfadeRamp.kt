package com.music.spotui.di

/**
 * Timing and volume curve of the real (overlapping) crossfade of [LocalPlayer], kept pure so it
 * is tested off-device. Equal-power: the two gains' squares add up to 1, so the loudness stays
 * level through the overlap.
 */
object CrossfadeRamp {
    /** The overlap for a song of [durationMs] and a setting of [seconds]: never over half the song. */
    fun fadeMs(seconds: Int, durationMs: Long): Long =
        if (seconds <= 0 || durationMs <= 0) 0L else minOf(seconds * 1000L, durationMs / 2)

    /** The fade starts once [remainingMs] of the song is left. */
    fun shouldStart(seconds: Int, durationMs: Long, positionMs: Long): Boolean {
        val fade = fadeMs(seconds, durationMs)
        return fade > 0 && positionMs >= 0 && durationMs - positionMs <= fade
    }

    /** Progress 0..1 of a fade of [fadeMs] when the incoming song is at [incomingPositionMs]. */
    fun progress(incomingPositionMs: Long, fadeMs: Long): Float =
        if (fadeMs <= 0) 1f else (incomingPositionMs.toFloat() / fadeMs).coerceIn(0f, 1f)

    fun incomingGain(t: Float): Float = Math.sin(t.coerceIn(0f, 1f) * Math.PI / 2).toFloat()
    fun outgoingGain(t: Float): Float = Math.cos(t.coerceIn(0f, 1f) * Math.PI / 2).toFloat()
}

/**
 * Pure transition rules shared across Spotify WebView, [LocalPlayer], and cross-engine
 * (`Spotify <-> YTM`) handoffs in Hub's mixed queue.
 */
object EngineTransitionPolicy {
    /** Fade-out duration for an immediate engine handoff (manual skip / track pick between engines). */
    const val ENGINE_SWITCH_FADE_OUT_MS = 400L
    /** Fade-in duration cap for an incoming track after an engine handoff. */
    const val ENGINE_SWITCH_FADE_IN_MS = 700L

    /** Effective crossfade/fade seconds for the active transition mode (`0` when disabled). */
    fun effectiveFadeSeconds(
        automixOn: Boolean,
        crossfadeSeconds: Int,
        spotifyFadeSeconds: Int = 3,
    ): Int = when {
        automixOn -> spotifyFadeSeconds.coerceAtLeast(0)
        crossfadeSeconds > 0 -> crossfadeSeconds.coerceIn(0, 12)
        else -> 0
    }

    /** Whether a cross-engine switch (`Spotify <-> LocalPlayer`) should smoothly fade audio. */
    fun shouldFadeHandoff(
        sameTrack: Boolean,
        wasPlaying: Boolean,
        automixOn: Boolean,
        crossfadeSeconds: Int,
    ): Boolean = !sameTrack && wasPlaying && effectiveFadeSeconds(automixOn, crossfadeSeconds) > 0

    /** Fade-out duration in ms for a manual/cross-engine switch, or `0` if instant. */
    fun handoffFadeOutMs(
        sameTrack: Boolean,
        wasPlaying: Boolean,
        automixOn: Boolean,
        crossfadeSeconds: Int,
    ): Long = if (shouldFadeHandoff(sameTrack, wasPlaying, automixOn, crossfadeSeconds)) ENGINE_SWITCH_FADE_OUT_MS else 0L

    /** Fade-in duration in ms for the incoming engine after a cross-engine switch, or `0` if instant. */
    fun handoffFadeInMs(
        sameTrack: Boolean,
        wasPlaying: Boolean,
        automixOn: Boolean,
        crossfadeSeconds: Int,
    ): Long {
        if (!shouldFadeHandoff(sameTrack, wasPlaying, automixOn, crossfadeSeconds)) return 0L
        val secsMs = effectiveFadeSeconds(automixOn, crossfadeSeconds) * 1000L
        return minOf(secsMs, ENGINE_SWITCH_FADE_IN_MS)
    }
}
