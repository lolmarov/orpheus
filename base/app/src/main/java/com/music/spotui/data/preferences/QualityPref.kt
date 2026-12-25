package com.music.spotui.data.preferences

/*
 * Sound quality: what the Web Player streams, and how downloads are saved.
 */

import android.content.Context
import kotlinx.coroutines.launch

private const val PREF = "settings_prefs"
private const val KEY_STREAMING = "streaming_quality"
private const val KEY_CHOSEN = "quality_chosen"
private const val KEY_STREAMING_CELL = "streaming_quality_cellular"
private const val KEY_CANVAS_WIFI = "canvas_wifi_only"
private const val KEY_FLAC_FALLBACK = "flac_fallback_mode"
private const val KEY_FLAC_DOWNLOAD_SOURCE = "flac_download_source"
private const val KEY_WIFI_FLAC_UPGRADE = "wifi_flac_upgrade"
private const val KEY_DOWNLOAD_QUALITY = "download_quality"
private const val KEY_DOWNLOAD_NETWORK_MODE = "download_network_mode"
private const val KEY_YTM_ACCOUNT_PLAYBACK = "ytm_account_playback"

/**
 * The Web Player's own streaming levels (its "Streaming quality" setting): 24, 96 and
 * 160 kbit/s. Only the levels a free account gets; "very_high" (320) is Premium's.
 */
enum class StreamingQuality(val level: String) {
    AUTO("auto"), LOW("low"), NORMAL("normal"), HIGH("high"),
    /** 256 kbit/s: the Web Player gives it to Premium accounts only (offered then, see StreamingQualityPicker). */
    VERY_HIGH("very_high");

    companion object {
        fun of(level: String?): StreamingQuality = entries.firstOrNull { it.level == level } ?: AUTO
    }
}

/**
 * How a downloaded song is saved. Three active tiers plus [OFF]:
 *
 * [FLAC] asks for lossless CD first (falling back to Hi-Res when CD is absent), and falls back to
 * the best compressed copy when no lossless one exists (unless [FlacFallbackMode.SKIP_STRICT]).
 *
 * [MEDIUM] asks the server for 320 kbps (MP3/AAC), falling back to YouTube Music lossy audio
 * without silently substituting FLAC.
 *
 * [LOSSY] saves the best low-bitrate lossy copy directly from YouTube Music.
 */
enum class DownloadQuality {
    OFF, FLAC, MEDIUM, LOSSY;

    companion object {
        /** A quality a file can be saved in ([OFF] is not); null when unknown. */
        fun saved(name: String?): DownloadQuality? = entries.firstOrNull { it.name == name }?.takeIf { it != OFF }
    }
}

/**
 * Policy when FLAC is requested for offline downloads and no verified FLAC is available.
 * Online streaming quality ([StreamingQuality]) remains independent.
 */
enum class FlacFallbackMode(val key: String) {
    /** Default "best available": save the best available compressed copy with its real codec. */
    COMPRESS_FALLBACK("compress_fallback"),
    /** Strict mode: skip tracks when no verified FLAC can be obtained. */
    SKIP_STRICT("skip_strict");

    companion object {
        fun of(key: String?): FlacFallbackMode =
            entries.firstOrNull { it.key == key } ?: COMPRESS_FALLBACK
    }
}

/**
 * Where FLAC downloads are searched (PLAN.MD § 1.1).
 * Kept independently from [DownloadQuality] so switching FLAC -> AAC -> FLAC preserves the choice.
 */
enum class FlacDownloadSource(val key: String) {
    /** Server Orpheus first, then direct phone FLAC search. */
    AUTO("auto"),
    /** Server Orpheus only; never fall back to direct phone search or YTM on outage/unconfigured. */
    SERVER_ONLY("server_only"),
    /** Direct phone search only; zero requests to the sources gateway. */
    PHONE_ONLY("phone_only");

    companion object {
        fun of(key: String?): FlacDownloadSource =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: AUTO
    }
}

/**
 * General network policy for all downloads and background FLAC upgrades.
 */
enum class DownloadNetworkMode(val key: String) {
    ANY("any"),
    WIFI_ONLY("wifi_only");

    companion object {
        fun of(key: String?): DownloadNetworkMode =
            entries.firstOrNull { it.key.equals(key?.trim(), ignoreCase = true) } ?: ANY
    }
}

/**
 * The level for Wi-Fi, or for mobile data ([cellular]), as the official app's two settings.
 * Mobile data follows the Wi-Fi level until it is set on its own.
 */
fun getStreamingQuality(c: Context, cellular: Boolean = false): StreamingQuality {
    // The account's own levels (see ProfilePrefs).
    val wifi = ProfilePrefs.getString(prefs(c), KEY_STREAMING, null)
    return StreamingQuality.of(if (cellular) ProfilePrefs.getString(prefs(c), KEY_STREAMING_CELL, null) ?: wifi else wifi)
}

/** Saves the level for that network and hands the one for the current network to the player. */
fun setStreamingQuality(c: Context, q: StreamingQuality, cellular: Boolean = false) {
    prefs(c).edit().putString(ProfilePrefs.key(if (cellular) KEY_STREAMING_CELL else KEY_STREAMING), q.level).apply()
    applyStreamingQuality(c)
}

/** Gives the current network's level to the Web Player (at start and when the network changes); harmless before it is up. */
fun applyStreamingQuality(c: Context) {
    val runtime = app.myspoti.host.android.MyspotiRuntime
    if (!runtime.isStarted) return
    val q = getStreamingQuality(c, cellular = com.music.spotui.data.DataSaver.metered)
    runtime.scope.launch { runtime.spotify.player.setAudioQuality(q.level) }
}

/** Canvas (the looping videos) only on Wi-Fi: they cost data on every song. */
fun isCanvasWifiOnly(c: Context): Boolean = prefs(c).getBoolean(KEY_CANVAS_WIFI, false)
fun setCanvasWifiOnly(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_CANVAS_WIFI, on).apply()

fun getDownloadQuality(c: Context): DownloadQuality {
    if (!isDownloadsEnabled(c)) return DownloadQuality.OFF
    val stored = ProfilePrefs.getString(prefs(c), KEY_DOWNLOAD_QUALITY, null)
    return when (stored) {
        DownloadQuality.MEDIUM.name -> DownloadQuality.MEDIUM
        DownloadQuality.LOSSY.name -> DownloadQuality.LOSSY
        DownloadQuality.FLAC.name -> DownloadQuality.FLAC
        else -> {
            if (!hasExplicitLossyPref(c)) DownloadQuality.MEDIUM
            else if (isLossyDownloads(c)) DownloadQuality.LOSSY
            else DownloadQuality.FLAC
        }
    }
}

fun setDownloadQuality(c: Context, q: DownloadQuality) {
    setDownloadsEnabled(c, q != DownloadQuality.OFF)
    setLossyDownloads(c, q == DownloadQuality.LOSSY)
    if (q != DownloadQuality.OFF) {
        prefs(c).edit().putString(ProfilePrefs.key(KEY_DOWNLOAD_QUALITY), q.name).apply()
    }
}

/** The quality step of the onboarding was seen (new installs and updates alike). */
fun isQualityChosen(c: Context): Boolean = prefs(c).getBoolean(KEY_CHOSEN, false)
fun setQualityChosen(c: Context) = prefs(c).edit().putBoolean(KEY_CHOSEN, true).apply()

fun getFlacFallbackMode(c: Context): FlacFallbackMode =
    FlacFallbackMode.of(ProfilePrefs.getString(prefs(c), KEY_FLAC_FALLBACK, null))

fun setFlacFallbackMode(c: Context, mode: FlacFallbackMode) =
    prefs(c).edit().putString(ProfilePrefs.key(KEY_FLAC_FALLBACK), mode.key).apply()

fun getFlacDownloadSource(c: Context): FlacDownloadSource =
    FlacDownloadSource.of(ProfilePrefs.getString(prefs(c), KEY_FLAC_DOWNLOAD_SOURCE, null))

fun setFlacDownloadSource(c: Context, source: FlacDownloadSource) =
    prefs(c).edit().putString(ProfilePrefs.key(KEY_FLAC_DOWNLOAD_SOURCE), source.key).apply()

/** Opt-in only: re-upgrade previously compressed copies to FLAC (follows [DownloadNetworkMode]). */
fun isWifiFlacUpgradeEnabled(c: Context): Boolean =
    ProfilePrefs.getBoolean(prefs(c), KEY_WIFI_FLAC_UPGRADE, false)

fun setWifiFlacUpgradeEnabled(c: Context, on: Boolean) =
    prefs(c).edit().putBoolean(ProfilePrefs.key(KEY_WIFI_FLAC_UPGRADE), on).apply()

fun getDownloadNetworkMode(c: Context): DownloadNetworkMode =
    DownloadNetworkMode.of(ProfilePrefs.getString(prefs(c), KEY_DOWNLOAD_NETWORK_MODE, null))

fun setDownloadNetworkMode(c: Context, mode: DownloadNetworkMode) =
    prefs(c).edit().putString(ProfilePrefs.key(KEY_DOWNLOAD_NETWORK_MODE), mode.key).apply()

fun isDownloadWifiOnly(c: Context): Boolean =
    getDownloadNetworkMode(c) == DownloadNetworkMode.WIFI_ONLY

/** Play YouTube songs/clips via the authenticated `music.youtube.com` WebView session (default on when signed in). */
fun isYtmAccountPlaybackEnabled(c: Context): Boolean =
    ProfilePrefs.getBoolean(prefs(c), KEY_YTM_ACCOUNT_PLAYBACK, true)

fun setYtmAccountPlaybackEnabled(c: Context, on: Boolean) =
    prefs(c).edit().putBoolean(ProfilePrefs.key(KEY_YTM_ACCOUNT_PLAYBACK), on).apply()

private fun prefs(c: Context) = c.getSharedPreferences(PREF, Context.MODE_PRIVATE)
