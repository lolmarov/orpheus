package com.music.spotui.data.preferences

/*
 * Download preferences: availability and quality.
 */

import android.content.Context

// The stored file keeps its first name: renaming it would reset everyone's settings.
private const val PREF = "LosslessPref"
private const val KEY_ENABLED = "enabled"
private const val KEY_SOURCE = "download_source"

/**
 * 96–320 kbit/s instead of FLAC. One key for one choice: the four old keys (hi-res, small, 320,
 * ask-each-time) are read once so an existing install lands on the right side of the new pair
 * instead of silently resetting to FLAC.
 */
private const val KEY_LOSSY = "lossy_range"

// Old keys, kept only to read what the previous version stored.
private const val KEY_HI_RES = "hires_24bit"
private const val KEY_SMALL = "small_aac"
private const val KEY_AAC320 = "aac_320"
private const val KEY_ASK = "ask_each_time"

/** Downloads on. Off: no downloads at all, "Downloaded" becomes Local Files only. */
fun isDownloadsEnabled(context: Context): Boolean = ProfilePrefs.getBoolean(prefs(context), KEY_ENABLED, true)

fun setDownloadsEnabled(context: Context, on: Boolean) = prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_ENABLED), on).apply()

/** True if the user (or legacy migration) explicitly persisted a lossy/lossless preference. */
fun hasExplicitLossyPref(context: Context): Boolean {
    val p = prefs(context)
    return p.contains(ProfilePrefs.key(KEY_LOSSY)) ||
        p.contains(KEY_LOSSY) ||
        p.contains(ProfilePrefs.key(KEY_SMALL)) ||
        p.contains(ProfilePrefs.key(KEY_AAC320)) ||
        p.contains(ProfilePrefs.key(KEY_ASK))
}

/** The 96–320 kbit/s setting. */
fun isLossyDownloads(context: Context): Boolean {
    val p = prefs(context)
    val key = ProfilePrefs.key(KEY_LOSSY)
    if (p.contains(key)) return ProfilePrefs.getBoolean(p, KEY_LOSSY, false)
    // First run after the update: whichever of the old settings was on decides.
    val lossy = ProfilePrefs.getBoolean(p, KEY_SMALL, false) ||
        ProfilePrefs.getBoolean(p, KEY_AAC320, false) ||
        ProfilePrefs.getBoolean(p, KEY_ASK, false)
    p.edit().putBoolean(key, lossy).apply()
    return lossy
}

fun setLossyDownloads(context: Context, on: Boolean) =
    prefs(context).edit().putBoolean(ProfilePrefs.key(KEY_LOSSY), on).apply()

/**
 * Where a download is fetched from. [AUTO] lets the extension try its own order (the best file
 * first); naming one makes it that service or nothing, for the songs of that service only.
 */
enum class DownloadSource(val key: String) {
    AUTO("auto"), QOBUZ("qobuz"), TIDAL("tidal"), DEEZER("deezer");

    companion object {
        fun of(name: String?): DownloadSource = entries.firstOrNull { it.key == name } ?: AUTO
    }
}

fun getDownloadSource(context: Context): DownloadSource =
    DownloadSource.of(prefs(context).getString(KEY_SOURCE, null))

fun setDownloadSource(context: Context, source: DownloadSource) =
    prefs(context).edit().putString(KEY_SOURCE, source.key).apply()

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
