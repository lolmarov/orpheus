package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
 * Sound-bar / progress scrubber visual style in the Orpheus Hub player (`Настройки → Оформление`):
 * - [WAVE_96]: 96 adaptive loudness bars driven by [com.music.spotui.audio.WaveformEnvelopeStore]
 * - [CLEAN_RAIL]: smooth gradient rail with a white vertical needle and zero top tick marks
 */
enum class ScrubberStyle {
    WAVE_96,
    CLEAN_RAIL;

    companion object {
        fun parse(name: String?): ScrubberStyle = when (name?.trim()?.uppercase()) {
            "CLEAN_RAIL" -> CLEAN_RAIL
            "WAVE_96", "WAVE_64" -> WAVE_96
            else -> WAVE_96
        }
    }
}

/**
 * Playlist / Liked Songs cinema collage header layout in `AppMode.HUB` (`Настройки → Оформление`):
 * - [MOSAIC_5]: Variant A (default) — 5 high-res 600px+ tilted editorial mosaic tiles
 * - [GALLERY_6]: Variant B — 6 high-res 600px+ 3×2 gallery grid
 * - [CLASSIC_3]: Variant C — classic 3 high-res tilted covers
 */
enum class CollageStyle {
    MOSAIC_5,
    GALLERY_6,
    CLASSIC_3;

    companion object {
        fun parse(name: String?): CollageStyle =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: MOSAIC_5
    }
}

/**
 * Hub MiniPlayer visual style in `AppMode.HUB` (`Настройки → Оформление`):
 * - [FROSTED_PILL]: Variant A (default) — 62 dp floating capsule with 18 dp radius, top highlight & inset progress bar
 * - [GLASS_STAGE]: Variant B — 64 dp wide glass panel (radii 18/18/12/12) with top progress edge & minimalist controls
 */
enum class MiniPlayerStyle {
    FROSTED_PILL,
    GLASS_STAGE;

    companion object {
        fun parse(name: String?): MiniPlayerStyle =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: FROSTED_PILL
    }
}

/**
 * Sharp unblurred single-cover playlist/album header layout in `AppMode.HUB` (`Настройки → Оформление`):
 * - [FULL_BLEED]: Variant B (default) — edge-to-edge sharp cover with soft bottom scrim
 * - [CENTERED]: Variant A — large sharp centered square cover on soft tinted backdrop
 */
enum class SingleCoverStyle {
    FULL_BLEED,
    CENTERED;

    companion object {
        fun parse(name: String?): SingleCoverStyle =
            entries.firstOrNull { it.name.equals(name?.trim(), ignoreCase = true) } ?: FULL_BLEED
    }
}

/**
 * Pure continuous geometry and subpixel interpolation math for [WAVE_96] and [CLEAN_RAIL].
 * Keeps scrubber rendering free of discrete bar-index snapping during 60fps playback and dragging.
 */
object ScrubberGeometry {
    const val WAVE_96_BAR_COUNT = 96
    const val WAVE_64_BAR_COUNT = 64
    const val MIN_BAR_HEIGHT_DP = 5f
    const val MAX_BAR_HEIGHT_DP = 28f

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

    fun barHeightDp(index: Int, count: Int = WAVE_96_BAR_COUNT): Int {
        if (count <= 0) return WAVE_64_HEIGHTS_DP[0]
        val mapped = if (count == WAVE_64_HEIGHTS_DP.size) index
        else ((index.toFloat() / count) * WAVE_64_HEIGHTS_DP.size).toInt()
        return WAVE_64_HEIGHTS_DP[mapped.coerceIn(0, WAVE_64_HEIGHTS_DP.lastIndex)]
    }

    /**
     * Returns bar height in dp for adaptive 96-bar loudness envelopes (`0f..1f`), falling back
     * smoothly to [barHeightDp] when [envelope] is null/empty.
     */
    fun adaptiveBarHeightDp(
        index: Int,
        count: Int = WAVE_96_BAR_COUNT,
        envelope: FloatArray? = null,
    ): Float {
        if (envelope == null || envelope.isEmpty() || count <= 0) {
            return barHeightDp(index, count).toFloat()
        }
        val pos = if (count == 1 || envelope.size == 1) 0f
        else (index.coerceIn(0, count - 1).toFloat() / (count - 1).toFloat()) * (envelope.size - 1)
        val i0 = pos.toInt().coerceIn(0, envelope.lastIndex)
        val i1 = (i0 + 1).coerceIn(0, envelope.lastIndex)
        val frac = pos - i0
        val amp = (envelope[i0] + (envelope[i1] - envelope[i0]) * frac)
            .let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0.14f }
        return MIN_BAR_HEIGHT_DP + amp * (MAX_BAR_HEIGHT_DP - MIN_BAR_HEIGHT_DP)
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
 * Persistent global storage for [PreferredMediaMode] and [ClipQuality] across tracks and app restarts.
 * Pure preference store + [StateFlow] without cyclic callbacks into video/session controllers.
 */
object PlayerPreferences {
    private const val PREF = "settings_prefs"
    private const val KEY_MEDIA_MODE = "preferred_media_mode"
    private const val KEY_CLIP_QUALITY = "preferred_clip_quality"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private val _preferredModeFlow = MutableStateFlow(
        PreferredMediaMode.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_MEDIA_MODE, PreferredMediaMode.AUDIO.name)
        )
    )
    val preferredModeFlow: StateFlow<PreferredMediaMode> = _preferredModeFlow.asStateFlow()

    var preferredMode by mutableStateOf(_preferredModeFlow.value)
        private set

    private val _clipQualityFlow = MutableStateFlow(
        ClipQuality.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_CLIP_QUALITY, ClipQuality.AUTO.name)
        )
    )
    val clipQualityFlow: StateFlow<ClipQuality> = _clipQualityFlow.asStateFlow()

    var clipQuality by mutableStateOf(_clipQualityFlow.value)
        private set

    fun setPreferredMode(context: Context, mode: PreferredMediaMode) {
        preferredMode = mode
        _preferredModeFlow.value = mode
        prefs(context).edit().putString(KEY_MEDIA_MODE, mode.name).apply()
    }

    fun setClipQuality(context: Context, quality: ClipQuality) {
        clipQuality = quality
        _clipQualityFlow.value = quality
        prefs(context).edit().putString(KEY_CLIP_QUALITY, quality.name).apply()
    }
}

/**
 * Persistent user choice for the player's progress scrubber style ([ScrubberStyle.WAVE_96] or [ScrubberStyle.CLEAN_RAIL]).
 */
object ScrubberStylePref {
    private const val PREF = "settings_prefs"
    private const val KEY_SCRUBBER_STYLE = "player_scrubber_style"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var style by mutableStateOf(
        ScrubberStyle.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_SCRUBBER_STYLE, ScrubberStyle.WAVE_96.name)
        )
    )
        private set

    fun set(context: Context, value: ScrubberStyle) {
        style = value
        prefs(context).edit().putString(KEY_SCRUBBER_STYLE, value.name).apply()
    }
}

/**
 * Persistent user choice for the Hub playlist/liked collage header layout
 * ([CollageStyle.MOSAIC_5] default, [CollageStyle.GALLERY_6], [CollageStyle.CLASSIC_3]).
 */
object CollageStylePref {
    private const val PREF = "settings_prefs"
    private const val KEY_COLLAGE_STYLE = "hub_collage_style"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var style by mutableStateOf(
        CollageStyle.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_COLLAGE_STYLE, CollageStyle.MOSAIC_5.name)
        )
    )
        private set

    fun set(context: Context, value: CollageStyle) {
        style = value
        prefs(context).edit().putString(KEY_COLLAGE_STYLE, value.name).apply()
    }
}

/**
 * Persistent user choice for the Hub MiniPlayer style
 * ([MiniPlayerStyle.FROSTED_PILL] default Variant A, [MiniPlayerStyle.GLASS_STAGE] Variant B).
 */
object MiniPlayerStylePref {
    private const val PREF = "settings_prefs"
    private const val KEY_MINI_PLAYER_STYLE = "hub_mini_player_style"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var style by mutableStateOf(
        MiniPlayerStyle.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_MINI_PLAYER_STYLE, MiniPlayerStyle.FROSTED_PILL.name)
        )
    )
        private set

    fun set(context: Context, value: MiniPlayerStyle) {
        style = value
        prefs(context).edit().putString(KEY_MINI_PLAYER_STYLE, value.name).apply()
    }
}

/**
 * Persistent user choice for the Hub single-cover playlist header style
 * ([SingleCoverStyle.FULL_BLEED] default Variant B, [SingleCoverStyle.CENTERED] Variant A).
 */
object SingleCoverStylePref {
    private const val PREF = "settings_prefs"
    private const val KEY_SINGLE_COVER_STYLE = "hub_single_cover_style"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var style by mutableStateOf(
        SingleCoverStyle.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_SINGLE_COVER_STYLE, SingleCoverStyle.FULL_BLEED.name)
        )
    )
        private set

    fun set(context: Context, value: SingleCoverStyle) {
        style = value
        prefs(context).edit().putString(KEY_SINGLE_COVER_STYLE, value.name).apply()
    }
}
