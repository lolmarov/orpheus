package com.music.spotui.data.preferences

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The three visual & catalog modes of Orpheus, switched via the center orb in the bottom bar:
 * - [HUB]: unified Orpheus matte nocturnal mode (`#0A0C12`, `#E6536D`)
 * - [YTM]: native dark YouTube Music experience (`#030303`, `#FF0033`)
 * - [SPOTIFY]: classic native Spotify experience (`#121212`, `#1DB954`)
 */
enum class AppMode {
    HUB, YTM, SPOTIFY;

    companion object {
        fun parse(name: String?): AppMode = entries.firstOrNull { it.name == name } ?: HUB
    }
}

object AppModePref {
    private const val PREF = "settings_prefs"
    private const val KEY = "app_mode"

    private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    var mode by mutableStateOf(AppMode.parse(prefs(com.music.spotui.di.Graph.app).getString(KEY, AppMode.HUB.name)))
        private set

    fun set(c: Context, value: AppMode) {
        mode = value
        prefs(c).edit().putString(KEY, value.name).apply()
    }
}
