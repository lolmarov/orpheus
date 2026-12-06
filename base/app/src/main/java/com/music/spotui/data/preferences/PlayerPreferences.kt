package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Global persisted media view preference for the Orpheus player:
 * - [AUDIO]: cover art or automatic Canvas loop when available
 * - [CLIP]: synchronized music video (`Аудио | Клип`) whenever the current track has a video
 */
enum class PreferredMediaMode {
    AUDIO,
    CLIP;

    companion object {
        fun parse(name: String?): PreferredMediaMode =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: AUDIO
    }
}

/**
 * Preferred maximum video resolution for music video playback.
 */
enum class ClipQuality(val maxHeight: Int?, val label: String) {
    AUTO(null, "Авто"),
    P1080(1080, "1080p HD"),
    P720(720, "720p HD"),
    P480(480, "480p"),
    P360(360, "360p");

    companion object {
        fun parse(name: String?): ClipQuality =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * Sound-bar / progress scrubber visual style in the Orpheus player (Settings > Appearance & System):
 * - [WAVE_64]: 64 dense micro-bars with continuous subpixel fill and sliding white playhead
 * - [CLEAN_RAIL]: smooth gradient rail with a white vertical needle and zero top tick marks
 */
enum class ScrubberStyle {
    WAVE_64,
    CLEAN_RAIL;

    companion object {
        fun parse(name: String?): ScrubberStyle =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: WAVE_64
    }
}

/**
 * Pure continuous geometry and subpixel interpolation math for [WAVE_64] and [CLEAN_RAIL].
 * Keeps scrubber rendering free of discrete bar-index snapping during 60fps playback and dragging.
 */
object ScrubberGeometry {
    const val WAVE_64_BAR_COUNT = 64

    val WAVE_64_HEIGHTS_DP = intArrayOf(
        10, 15, 19, 22, 18, 13, 9, 7,
        6, 8, 11, 13, 10, 8, 7, 8,
        10, 14, 17, 16, 12, 16, 21, 24,
        21, 15, 11, 14, 20, 26, 28, 24,
        17, 12, 16, 22, 25, 20, 14, 9,
        7, 10, 16, 22, 24, 19, 13, 8,
        11, 18, 24, 27, 23, 17, 12, 15,
        20, 22, 17, 11, 8, 10, 14, 12,
    )

    fun barHeightDp(index: Int, count: Int = WAVE_64_BAR_COUNT): Int {
        if (count <= 0) return WAVE_64_HEIGHTS_DP[0]
        val mapped = if (count == WAVE_64_HEIGHTS_DP.size) index
        else ((index.toFloat() / count) * WAVE_64_HEIGHTS_DP.size).toInt()
        return WAVE_64_HEIGHTS_DP[mapped.coerceIn(0, WAVE_64_HEIGHTS_DP.lastIndex)]
    }

    /** Continuous horizontal center of the playhead/needle in pixels. */
    fun playheadCenterX(fraction: Float, widthPx: Float, headWidthPx: Float): Float {
        if (widthPx <= 0f) return 0f
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val safeHead = headWidthPx.coerceIn(0f, widthPx)
        val travel = (widthPx - safeHead).coerceAtLeast(0f)
        return safeHead * 0.5f + f * travel
    }

    /** Continuous horizontal center of bar [index] across [widthPx]. */
    fun barCenterX(index: Int, count: Int, widthPx: Float, headWidthPx: Float): Float {
        if (count <= 1 || widthPx <= 0f) return widthPx * 0.5f
        val safeHead = headWidthPx.coerceIn(0f, widthPx)
        val travel = (widthPx - safeHead).coerceAtLeast(0f)
        val step = travel / (count - 1).toFloat()
        return safeHead * 0.5f + index.coerceIn(0, count - 1) * step
    }

    /**
     * Subpixel [0f..1f] fill ratio for a single bar as [playheadX] sweeps across it.
     * Avoids abrupt jumps when playback or scrubbing crosses bar centers.
     */
    fun barFillFraction(
        barCenterX: Float,
        barWidthPx: Float,
        playheadX: Float,
        transitionWidthPx: Float = barWidthPx.coerceAtLeast(1f),
    ): Float {
        val span = transitionWidthPx.coerceAtLeast(1f)
        val start = barCenterX - span * 0.5f
        return ((playheadX - start) / span).coerceIn(0f, 1f)
    }

    /** Continuous filled rail width in pixels for [CLEAN_RAIL], aligned with [playheadCenterX]. */
    fun railFillWidth(fraction: Float, widthPx: Float, headWidthPx: Float): Float {
        if (widthPx <= 0f) return 0f
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        if (f <= 0f) return 0f
        if (f >= 1f) return widthPx
        return playheadCenterX(f, widthPx, headWidthPx).coerceIn(0f, widthPx)
    }
}

/**
 * Computed presentation flags for the current track in [PlayerScreen].
 */
data class PlayerMediaUiState(
    val showClipSwitch: Boolean,
    val effectiveIsClip: Boolean,
    val effectiveIsCanvas: Boolean,
    val canvasClean: Boolean,
)

/**
 * Pure state-transition and resolution logic for [PlayerPreferences], covered by unit tests.
 */
object PlayerModeLogic {
    fun computeMediaState(
        preferredMode: PreferredMediaMode,
        hasVideo: Boolean,
        hasCanvas: Boolean,
        canvasAndClipsEnabled: Boolean,
        canvasCleanRequested: Boolean,
    ): PlayerMediaUiState {
        val showClipSwitch = hasVideo
        val effectiveIsClip = (preferredMode == PreferredMediaMode.CLIP) && hasVideo
        val effectiveIsCanvas = !effectiveIsClip && canvasAndClipsEnabled && hasCanvas
        val canvasClean = effectiveIsCanvas && canvasCleanRequested
        return PlayerMediaUiState(
            showClipSwitch = showClipSwitch,
            effectiveIsClip = effectiveIsClip,
            effectiveIsCanvas = effectiveIsCanvas,
            canvasClean = canvasClean,
        )
    }

    fun toggleCanvasClean(effectiveIsCanvas: Boolean, currentCanvasClean: Boolean): Boolean =
        if (effectiveIsCanvas) !currentCanvasClean else false
}

/**
 * Persistent global storage for [PreferredMediaMode] across tracks and app restarts.
 */
object PlayerPreferences {
    private const val PREF = "settings_prefs"
    private const val KEY_MEDIA_MODE = "preferred_media_mode"
    private const val KEY_CLIP_QUALITY = "preferred_clip_quality"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var preferredMode by mutableStateOf(
        PreferredMediaMode.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_MEDIA_MODE, PreferredMediaMode.AUDIO.name)
        )
    )
        private set

    var clipQuality by mutableStateOf(
        ClipQuality.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_CLIP_QUALITY, ClipQuality.AUTO.name)
        )
    )
        private set

    fun setPreferredMode(context: Context, mode: PreferredMediaMode) {
        preferredMode = mode
        prefs(context).edit().putString(KEY_MEDIA_MODE, mode.name).apply()
        com.music.spotui.video.MusicVideoController.syncPreferredMode(mode)
    }

    fun setClipQuality(context: Context, quality: ClipQuality) {
        clipQuality = quality
        prefs(context).edit().putString(KEY_CLIP_QUALITY, quality.name).apply()
    }

    fun resolveMediaState(
        hasVideo: Boolean,
        hasCanvas: Boolean,
        canvasAndClipsEnabled: Boolean,
        canvasCleanRequested: Boolean,
    ): PlayerMediaUiState = PlayerModeLogic.computeMediaState(
        preferredMode = preferredMode,
        hasVideo = hasVideo,
        hasCanvas = hasCanvas,
        canvasAndClipsEnabled = canvasAndClipsEnabled,
        canvasCleanRequested = canvasCleanRequested,
    )
}

/**
 * Persistent user choice for the player's progress scrubber style ([ScrubberStyle.WAVE_64] or [ScrubberStyle.CLEAN_RAIL]).
 */
object ScrubberStylePref {
    private const val PREF = "settings_prefs"
    private const val KEY_SCRUBBER_STYLE = "player_scrubber_style"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var style by mutableStateOf(
        ScrubberStyle.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_SCRUBBER_STYLE, ScrubberStyle.WAVE_64.name)
        )
    )
        private set

    fun set(context: Context, value: ScrubberStyle) {
        style = value
        prefs(context).edit().putString(KEY_SCRUBBER_STYLE, value.name).apply()
    }
}
