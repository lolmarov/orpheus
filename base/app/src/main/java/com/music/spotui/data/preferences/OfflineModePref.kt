package com.music.spotui.data.preferences

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf

/**
 * Per-playlist playback preference: Online vs Offline.
 *
 * Completely independent from actual network availability: losing connectivity never
 * overwrites this preference, and toggling Offline while online still lets Canvas,
 * lyrics, and non-downloaded tracks load online.
 */
object OfflineModePref {
    private const val PREFS_NAME = "playlist_offline_mode"
    private lateinit var prefs: SharedPreferences
    private val cache = mutableStateMapOf<String, Boolean>()

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.all.forEach { (k, v) -> if (v is Boolean) cache[k] = v }
    }

    internal fun canonicalKey(contextUri: String): String {
        val trimmed = contextUri.trim()
        return when {
            trimmed.startsWith("spotify:") && trimmed.contains(":collection") -> "spotify:collection"
            trimmed == "ytmusic:collection:liked" || trimmed == "ytmusic:playlist:LM" || trimmed == "ytmusic:playlist:VLLM" -> "ytmusic:collection:liked"
            trimmed.startsWith("ytmusic:playlist:") -> "ytmusic:playlist:" + trimmed.removePrefix("ytmusic:playlist:").removePrefix("VL")
            else -> trimmed
        }
    }

    fun isPreferOffline(contextUri: String): Boolean {
        val key = canonicalKey(contextUri)
        if (key.isBlank()) return false
        return cache[key] ?: (if (::prefs.isInitialized) prefs.getBoolean(key, false) else false)
    }

    fun setPreferOffline(contextUri: String, preferOffline: Boolean) {
        val key = canonicalKey(contextUri)
        if (key.isBlank()) return
        cache[key] = preferOffline
        if (::prefs.isInitialized) {
            prefs.edit().putBoolean(key, preferOffline).apply()
        }
    }

    fun clearAll() {
        cache.clear()
        if (::prefs.isInitialized) {
            prefs.edit().clear().apply()
        }
    }
}
