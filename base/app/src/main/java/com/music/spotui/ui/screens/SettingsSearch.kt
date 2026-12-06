package com.music.spotui.ui.screens

import app.myspoti.engine.R

/** One row Settings' search finds: its title, its description (0: none) and where it is ([place]). */
internal class SettingsEntry(val title: Int, val detail: Int, val place: String)

/**
 * Search index across all 6 Orpheus Settings groups (`0`..`5`) and sub-pages (`transitions`).
 * Kept in sync with [SettingsScreen] and [SettingsAiApiScreen].
 */
internal object SettingsSearch {
    const val GROUP_ACCOUNTS = "0"
    const val GROUP_AI = "1"
    const val GROUP_PLAYBACK = "2"
    const val GROUP_DOWNLOADS = "3"
    const val GROUP_SYSTEM = "4"
    const val GROUP_ABOUT = "5"
    const val PLACE_TRANSITIONS = "transitions"
    const val PLACE_STORAGE = "storage"
    const val PLACE_LYRICS = "lyrics"

    const val SUB_AI_API = "ai_api"
    const val SUB_AUDIO = "audio"
    const val SUB_TRANSITIONS = "transitions"
    const val SUB_DOWNLOAD_QUALITY = "download_quality"
    const val SUB_STORAGE = "storage"
    const val SUB_LYRICS = "lyrics"
    const val SUB_SYSTEM = "system"

    fun subScreenForPlace(place: String): String? = when (place) {
        GROUP_AI -> SUB_AI_API
        GROUP_PLAYBACK -> SUB_AUDIO
        PLACE_TRANSITIONS -> SUB_TRANSITIONS
        GROUP_DOWNLOADS -> SUB_DOWNLOAD_QUALITY
        PLACE_STORAGE -> SUB_STORAGE
        PLACE_LYRICS -> SUB_LYRICS
        GROUP_SYSTEM -> SUB_SYSTEM
        else -> null
    }

    val classic: List<SettingsEntry> = listOf(
        // 0: Accounts & Services
        SettingsEntry(R.string.settings_group_accounts, 0, GROUP_ACCOUNTS),
        SettingsEntry(R.string.spotify_account, 0, GROUP_ACCOUNTS),
        SettingsEntry(R.string.ytm_account_title, 0, GROUP_ACCOUNTS),
        SettingsEntry(R.string.settings_double_like_title, R.string.settings_double_like_detail, GROUP_ACCOUNTS),

        // 1: AI Selection (Screen 09)
        SettingsEntry(R.string.settings_group_ai, 0, GROUP_AI),
        SettingsEntry(R.string.settings_ai_api_title, R.string.ai_api_screen_title, GROUP_AI),

        // 2: Playback & Video + AutoMix/Transitions sub-screen
        SettingsEntry(R.string.settings_group_playback_video, 0, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_audio_automix_eq_title, R.string.settings_audio_automix_eq_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_canvas_clips_title, R.string.settings_canvas_clips_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_connect_cast_title, R.string.settings_connect_cast_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.equalizer_title, R.string.equalizer_settings_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_autoplay_title, R.string.settings_autoplay_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.myspoti_shuffle_title, R.string.myspoti_shuffle_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_keep_playing_title, R.string.settings_keep_playing_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_headset_skip_title, R.string.settings_headset_skip_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_transitions_title, R.string.settings_transitions_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_segue, R.string.settings_automix_segue_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_session, R.string.settings_automix_session_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_album_order, R.string.settings_automix_album_order_detail, PLACE_TRANSITIONS),
    ) + (if (com.music.spotui.data.api.Features.PODCASTS) listOf(
        SettingsEntry(R.string.settings_automix_podcasts, R.string.settings_automix_podcasts_detail, PLACE_TRANSITIONS),
    ) else emptyList()) + listOf(
        SettingsEntry(R.string.settings_automix_harmonic, R.string.settings_automix_harmonic_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_eq, R.string.settings_automix_eq_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_show, R.string.settings_automix_show_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_mobile_data, R.string.settings_automix_mobile_data_detail, PLACE_TRANSITIONS),
        SettingsEntry(R.string.settings_automix_cache, 0, PLACE_TRANSITIONS),

        // 3: Downloads & Sources
        SettingsEntry(R.string.settings_group_downloads_sources, 0, GROUP_DOWNLOADS),
        SettingsEntry(R.string.settings_download_quality_row_title, R.string.quality_download_detail, GROUP_DOWNLOADS),
        SettingsEntry(R.string.settings_extensions_sources_title, R.string.extensions_row_detail, GROUP_DOWNLOADS),
        SettingsEntry(R.string.settings_offline_cache_title, R.string.settings_storage_clear_cache, PLACE_STORAGE),
        SettingsEntry(R.string.settings_download_lyrics_title, R.string.settings_download_lyrics_detail, PLACE_STORAGE),
        SettingsEntry(R.string.settings_download_sync_title, R.string.settings_download_sync_detail, PLACE_STORAGE),

        // 4: Appearance & System (scrubber style, lyrics, language, 60/120 Hz, battery)
        SettingsEntry(R.string.settings_group_appearance_system, 0, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_scrubber_style_title, R.string.settings_scrubber_style_detail, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_lyrics_row_title, R.string.settings_lyrics_row_detail, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_translation_title, R.string.lyrics_translation_detail, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_romanization, R.string.settings_lyrics_romanization_detail, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_word_sync_title, 0, PLACE_LYRICS),
        SettingsEntry(R.string.settings_lyrics_keep_awake_title, R.string.settings_lyrics_keep_awake_detail, PLACE_LYRICS),
        SettingsEntry(R.string.settings_language_refresh_title, R.string.settings_refresh_rate_detail, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_item_app_language_title, 0, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_refresh_rate_title, R.string.settings_refresh_rate_detail, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_rotation_title, 0, GROUP_SYSTEM),
        SettingsEntry(R.string.energy_saver_title, R.string.energy_saver_summary, GROUP_SYSTEM),
        SettingsEntry(R.string.data_saver_title, R.string.data_saver_summary, GROUP_SYSTEM),
        SettingsEntry(R.string.background_playback_title, 0, GROUP_SYSTEM),

        // 5: About
        SettingsEntry(R.string.settings_group_about, 0, GROUP_ABOUT),
        SettingsEntry(R.string.settings_about_orpheus_version, R.string.settings_check_update_title, GROUP_ABOUT),
        SettingsEntry(R.string.settings_auto_update_title, R.string.settings_auto_update_detail, GROUP_ABOUT),
        SettingsEntry(R.string.settings_backup_logs_title, R.string.settings_backup_logs_detail, GROUP_ABOUT),
        SettingsEntry(R.string.settings_backup_export_title, R.string.settings_backup_export_detail, GROUP_ABOUT),
        SettingsEntry(R.string.diagnostic_export_title, R.string.diagnostic_export_detail, GROUP_ABOUT),
        SettingsEntry(R.string.restart_player_title, R.string.restart_player_detail, GROUP_ABOUT),
    )

    /** Lower case, without accents, so "lecture" finds "Lecture" and "ecran" finds "écran". */
    fun normalize(text: String): String =
        java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    /** Every word of [query] is in the title or the description. */
    fun matches(query: String, title: String, detail: String): Boolean {
        val words = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val text = normalize("$title $detail")
        return words.all { it in text }
    }

    /** The entries [query] finds, titles first, each title once; [text] reads a string resource. */
    fun search(entries: List<SettingsEntry>, query: String, text: (Int) -> String): List<SettingsEntry> {
        val hits = entries.filter { matches(query, text(it.title), if (it.detail != 0) text(it.detail) else "") }
        val q = normalize(query.trim())
        return hits.sortedBy { if (normalize(text(it.title)).contains(q)) 0 else 1 }.distinctBy { text(it.title) }
    }
}
