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

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var preferredMode by mutableStateOf(
        PreferredMediaMode.parse(
            prefs(com.music.spotui.di.Graph.app).getString(KEY_MEDIA_MODE, PreferredMediaMode.AUDIO.name)
        )
    )
        private set

    fun setPreferredMode(context: Context, mode: PreferredMediaMode) {
        preferredMode = mode
        prefs(context).edit().putString(KEY_MEDIA_MODE, mode.name).apply()
        com.music.spotui.video.MusicVideoController.syncPreferredMode(mode)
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
