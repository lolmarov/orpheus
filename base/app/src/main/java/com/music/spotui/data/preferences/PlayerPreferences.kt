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
 * Pure layout & math for the approved "C · Шкала" player scrubber
 * (`docs/design/player-options/index.html#player`).
 */
data class ScaleTick(val fraction: Float, val major: Boolean)

object ScaleScrubberGeometry {
    // All songs use the same divisions. Only unusually narrow windows need fewer.
    fun buildLayout(trackWidthDp: Float): List<ScaleTick> {
        val width = trackWidthDp.takeIf { it.isFinite() && it > 0f } ?: 320f
        val intervals = (width / 4.5f).toInt().coerceIn(1, 52)
        return List(intervals + 1) { i -> ScaleTick(i.toFloat() / intervals, i % 6 == 0) }
    }

    fun isTickPassed(tickFraction: Float, positionFraction: Float): Boolean {
        val pos = if (positionFraction.isFinite()) positionFraction.coerceIn(0f, 1f) else 0f
        return tickFraction <= pos + 1e-6f
    }

    fun sanitizeBufferFraction(raw: Float?): Float? {
        if (raw == null || !raw.isFinite() || raw <= 0f) return null
        return raw.coerceIn(0f, 1f)
    }

    fun isTickBuffered(tickFraction: Float, bufferedFraction: Float?): Boolean {
        val buf = sanitizeBufferFraction(bufferedFraction) ?: return false
        return tickFraction <= buf + 1e-6f
    }

    fun seekTargetMs(fraction: Float, durationMs: Long): Long {
        if (durationMs <= 0L || !fraction.isFinite()) return 0L
        return (fraction.coerceIn(0f, 1f).toDouble() * durationMs.toDouble()).toLong().coerceIn(0L, durationMs)
    }

    fun formatFloorTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L)) / 1000L
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
    }

    fun bubbleCenterX(fraction: Float, trackWidth: Float, bubbleWidth: Float): Float {
        if (trackWidth <= 0f) return 0f
        val f = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val half = (bubbleWidth * 0.5f).coerceAtMost(trackWidth * 0.5f)
        return (f * trackWidth).coerceIn(half, (trackWidth - half).coerceAtLeast(half))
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
