package com.music.spotui.ui.screens

import app.myspoti.engine.R

/** One row Settings' search finds: its title, its description (0: none), where it is ([place]), legacy search aliases, and optional scroll anchor [id]. */
internal class SettingsEntry(
    val title: Int,
    val detail: Int,
    val place: String,
    val aliases: List<String> = emptyList(),
    val id: String = "",
)

/**
 * Search index across all 8 Orpheus Settings groups (`0`..`7`) and sub-pages.
 * Kept in sync with [SettingsScreen] and [SettingsAiApiScreen].
 */
internal object SettingsSearch {
    const val GROUP_ACCOUNTS = "0"
    const val GROUP_AI = "1"
    const val GROUP_PLAYBACK = "2"
    const val GROUP_APPEARANCE = "3"
    const val GROUP_DOWNLOADS = "4"
    const val GROUP_LYRICS = "5"
    const val GROUP_SYSTEM = "6"
    const val GROUP_ABOUT = "7"
    const val PLACE_TRANSITIONS = "transitions"
    const val PLACE_APPEARANCE = "appearance"
    const val PLACE_STORAGE = "storage"
    const val PLACE_LYRICS = "lyrics"

    const val SUB_ACCOUNTS = "accounts"
    const val SUB_AI_API = "ai_api"
    const val SUB_AUDIO = "audio"
    const val SUB_TRANSITIONS = "transitions"
    const val SUB_APPEARANCE = "appearance"
    const val SUB_DOWNLOADS = "downloads"
    const val SUB_DOWNLOAD_QUALITY = "download_quality"
    const val SUB_STORAGE = "storage"
    const val SUB_LYRICS = "lyrics"
    const val SUB_SYSTEM = "system"
    const val SUB_ABOUT = "about"

    fun subScreenForPlace(place: String): String? = when (place) {
        GROUP_ACCOUNTS -> SUB_ACCOUNTS
        GROUP_AI -> SUB_AI_API
        GROUP_PLAYBACK -> SUB_AUDIO
        PLACE_TRANSITIONS -> SUB_TRANSITIONS
        GROUP_APPEARANCE, PLACE_APPEARANCE -> SUB_APPEARANCE
        GROUP_DOWNLOADS -> SUB_DOWNLOAD_QUALITY
        PLACE_STORAGE -> SUB_STORAGE
        GROUP_LYRICS, PLACE_LYRICS -> SUB_LYRICS
        GROUP_SYSTEM -> SUB_SYSTEM
        GROUP_ABOUT -> SUB_ABOUT
        else -> null
    }

    val classic: List<SettingsEntry> = listOf(
        // 1: Accounts & Services
        SettingsEntry(
            R.string.settings_group_accounts,
            0,
            GROUP_ACCOUNTS,
            aliases = listOf("аккаунты", "подключения", "spotify", "youtube", "youtube music", "ytm", "ютуб", "вход"),
        ),
        SettingsEntry(R.string.spotify_account, 0, GROUP_ACCOUNTS),
        SettingsEntry(
            R.string.ytm_account_title,
            0,
            GROUP_ACCOUNTS,
            aliases = listOf("youtube", "ytm", "ютуб", "youtube music"),
        ),
        SettingsEntry(R.string.settings_double_like_title, R.string.settings_double_like_detail, GROUP_ACCOUNTS),

        // 2: AI Selection
        SettingsEntry(
            R.string.settings_group_ai,
            0,
            GROUP_AI,
            aliases = listOf("ии dj", "ai dj", "моя волна", "нейросеть", "подбор музыки"),
        ),
        SettingsEntry(
            R.string.settings_ai_api_title,
            R.string.ai_api_screen_title,
            GROUP_AI,
            aliases = listOf("ai", "api", "ии dj", "моя волна", "учитывать лайки", "учитывать историю"),
        ),

        // 3: Playback & Audio + Transitions sub-screen
        SettingsEntry(
            R.string.settings_group_playback_video,
            0,
            GROUP_PLAYBACK,
            aliases = listOf("воспроизведение", "аудио", "плеер", "битрейт", "качество стриминга"),
        ),
        SettingsEntry(R.string.settings_audio_automix_eq_title, R.string.settings_audio_automix_eq_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_canvas_clips_title, R.string.settings_canvas_clips_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.equalizer_title, R.string.equalizer_settings_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_loudness_norm_title, R.string.settings_loudness_norm_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_autoplay_title, R.string.settings_autoplay_detail, GROUP_PLAYBACK),
        SettingsEntry(R.string.settings_keep_playing_title, R.string.settings_keep_playing_detail, GROUP_PLAYBACK),
        SettingsEntry(
            R.string.settings_ytm_account_playback_title,
            R.string.settings_ytm_account_playback_detail,
            GROUP_PLAYBACK,
            aliases = listOf("youtube", "ytm", "ютуб", "youtube music", "аккаунт", "клипы"),
            id = "ytm_account_playback",
        ),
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

        // 4: Appearance (Hub MiniPlayer A/B, Collage 5/6/3, Single Cover B/A)
        SettingsEntry(
            R.string.settings_group_appearance,
            0,
            GROUP_APPEARANCE,
            aliases = listOf("внешний вид", "оформление", "тема", "цвета", "анимации"),
        ),
        SettingsEntry(
            R.string.settings_mini_player_style_title,
            R.string.settings_mini_player_style_detail,
            PLACE_APPEARANCE,
            aliases = listOf("плавающий мини-плеер", "мини-плеер"),
        ),
        SettingsEntry(R.string.settings_collage_style_title, R.string.settings_collage_style_detail, PLACE_APPEARANCE),
        SettingsEntry(R.string.settings_single_cover_style_title, R.string.settings_single_cover_style_detail, PLACE_APPEARANCE),

        // 5: Downloads & Sources
        SettingsEntry(
            R.string.settings_group_downloads_sources,
            R.string.settings_downloads_sources_detail,
            GROUP_DOWNLOADS,
            aliases = listOf("качество и скачивание", "загрузки", "загрузка", "flac", "aac", "lossy", "формат"),
        ),
        SettingsEntry(
            R.string.settings_download_quality_row_title,
            R.string.quality_download_detail,
            GROUP_DOWNLOADS,
            aliases = listOf("качество и скачивание", "aac", "lossy", "flac", "если нет flac", "загрузка по wi-fi"),
        ),
        SettingsEntry(
            R.string.flac_source_mode_title,
            R.string.flac_source_mode_detail,
            GROUP_DOWNLOADS,
            aliases = listOf("источник flac", "источник скачивания", "автоматически", "только сервер", "только телефон", "шлюз"),
        ),
        SettingsEntry(
            R.string.settings_offline_cache_title,
            R.string.settings_storage_clear_cache,
            PLACE_STORAGE,
            aliases = listOf("память", "хранилище", "кеш", "кэш", "очистить кеш", "очистить кэш", "офлайн"),
            id = "storage_clear_cache",
        ),
        SettingsEntry(
            R.string.settings_storage_media_cache,
            R.string.settings_storage_media_cache_detail,
            PLACE_STORAGE,
            aliases = listOf("кеш", "кэш", "медиакеш", "медиакэш", "лимит", "хранилище", "память"),
            id = "media_cache",
        ),
        SettingsEntry(R.string.settings_download_lyrics_title, R.string.settings_download_lyrics_detail, PLACE_STORAGE),
        SettingsEntry(
            R.string.settings_download_sync_title,
            R.string.settings_download_sync_detail,
            PLACE_STORAGE,
            aliases = listOf(
                "синхронизировать скачанные треки со spotify",
                "синхронизация spotify",
                "wrapped",
                "офлайн spotify",
                "только локально",
            ),
        ),
        SettingsEntry(
            R.string.settings_ytm_history_sync_title,
            R.string.settings_ytm_history_sync_detail,
            PLACE_STORAGE,
            aliases = listOf(
                "отправлять прослушивания в историю youtube music",
                "история ytm",
                "история youtube",
                "youtube",
                "ytm",
                "ютуб",
                "recap",
                "watchtime",
                "синхронизация ytm",
                "синхронизация истории",
            ),
            id = "ytm_history_sync",
        ),

        // 6: Lyrics
        SettingsEntry(R.string.settings_group_lyrics, 0, GROUP_LYRICS),
        SettingsEntry(R.string.settings_lyrics_row_title, R.string.settings_lyrics_row_detail, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_translation_title, R.string.lyrics_translation_detail, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_human_translate_title, R.string.lyrics_human_translate_summary, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_ai_translate_title, R.string.lyrics_ai_translate_summary_unconfigured, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_word_sync_title, 0, PLACE_LYRICS),
        SettingsEntry(R.string.lyrics_extra_title, R.string.lyrics_extra_summary, PLACE_LYRICS),
        SettingsEntry(R.string.settings_lyrics_keep_awake_title, R.string.settings_lyrics_keep_awake_detail, PLACE_LYRICS),

        // 7: System (language & power only)
        SettingsEntry(R.string.settings_group_appearance_system, 0, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_language_refresh_title, R.string.settings_system_detail, GROUP_SYSTEM),
        SettingsEntry(R.string.settings_item_app_language_title, 0, GROUP_SYSTEM),
        SettingsEntry(R.string.energy_saver_title, R.string.energy_saver_summary, GROUP_SYSTEM),
        SettingsEntry(R.string.data_saver_title, R.string.data_saver_summary, GROUP_SYSTEM),
        SettingsEntry(R.string.background_playback_title, 0, GROUP_SYSTEM),

        // 8: About
        SettingsEntry(
            R.string.settings_group_about,
            0,
            GROUP_ABOUT,
            aliases = listOf("дополнительно", "версия", "о приложении"),
        ),
        SettingsEntry(R.string.settings_about_orpheus_version, 0, GROUP_ABOUT),
        SettingsEntry(
            R.string.settings_backup_logs_title,
            R.string.settings_backup_logs_detail,
            GROUP_ABOUT,
            aliases = listOf("резервная копия", "бэкап", "перенос данных", "приватная сессия", "конфиденциальность", "история в orpheus"),
        ),
        SettingsEntry(
            R.string.settings_backup_export_title,
            R.string.settings_backup_export_detail,
            GROUP_ABOUT,
            aliases = listOf("резервная копия", "экспорт", "перенос данных", "восстановление"),
        ),
        SettingsEntry(R.string.diagnostic_export_title, R.string.diagnostic_export_detail, GROUP_ABOUT),
        SettingsEntry(R.string.restart_player_title, R.string.restart_player_detail, GROUP_ABOUT),
    )

    /** Lower case, without accents, so "lecture" finds "Lecture" and "ecran" finds "écran". */
    fun normalize(text: String): String =
        java.text.Normalizer.normalize(text.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{Mn}+"), "")

    /** Every word of [query] is in the title, the description, or any alias. */
    fun matches(query: String, title: String, detail: String, aliases: List<String> = emptyList()): Boolean {
        val words = normalize(query).split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return false
        val text = normalize(buildString {
            append(title)
            append(' ')
            append(detail)
            if (aliases.isNotEmpty()) {
                append(' ')
                append(aliases.joinToString(" "))
            }
        })
        return words.all { it in text }
    }

    /** The entries [query] finds, titles first, each title once; [text] reads a string resource. */
    fun search(entries: List<SettingsEntry>, query: String, text: (Int) -> String): List<SettingsEntry> {
        val hits = entries.filter {
            matches(query, text(it.title), if (it.detail != 0) text(it.detail) else "", it.aliases)
        }
        val q = normalize(query.trim())
        return hits.sortedBy { if (normalize(text(it.title)).contains(q)) 0 else 1 }.distinctBy { text(it.title) }
    }
}
