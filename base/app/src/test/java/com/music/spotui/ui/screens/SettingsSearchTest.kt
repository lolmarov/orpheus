package com.music.spotui.ui.screens

import app.myspoti.engine.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchTest {
    @Test fun wordsMatchWithoutCaseOrAccents() {
        assertTrue(SettingsSearch.matches("ecran", "Garder l'écran allumé", ""))
        assertTrue(SettingsSearch.matches("image  IMAGE", "Image dans l'image", "Quitter l'app"))
        assertTrue(SettingsSearch.matches("pip window", "Picture-in-picture", "keeps it in a small window, pip"))
        assertFalse(SettingsSearch.matches("lyrics video", "Music videos", "Clips in the player"))
        assertFalse(SettingsSearch.matches("   ", "Anything", ""))
    }

    @Test fun titlesComeFirstAndOnce() {
        val text = mapOf(1 to "Lyrics", 2 to "Shows the words", 3 to "Video", 4 to "No lyrics while a video plays", 5 to "Lyrics")
        val entries = listOf(SettingsEntry(3, 4, "Display"), SettingsEntry(1, 2, "Lyrics"), SettingsEntry(5, 0, "Root"))
        val hits = SettingsSearch.search(entries, "lyrics") { text.getValue(it) }
        assertEquals(listOf(1, 3), hits.map { it.title })
    }

    @Test fun everyPlaceIsReachable() {
        val namedPlaces = setOf(
            SettingsSearch.PLACE_TRANSITIONS,
            SettingsSearch.PLACE_APPEARANCE,
            SettingsSearch.PLACE_STORAGE,
            SettingsSearch.PLACE_LYRICS,
        )
        assertTrue(SettingsSearch.classic.all { it.place in namedPlaces || it.place.toIntOrNull() in 0..7 })
    }

    @Test fun storageAppearanceAndLyricsEntriesRouteToTheirOwnSubScreens() {
        val storageIds = setOf(
            R.string.settings_offline_cache_title,
            R.string.settings_download_lyrics_title,
            R.string.settings_download_sync_title,
        )
        val appearanceIds = setOf(
            R.string.settings_mini_player_style_title,
            R.string.settings_collage_style_title,
            R.string.settings_single_cover_style_title,
        )
        val lyricsIds = setOf(
            R.string.settings_lyrics_row_title,
            R.string.lyrics_translation_title,
            R.string.lyrics_human_translate_title,
            R.string.lyrics_ai_translate_title,
            R.string.lyrics_word_sync_title,
            R.string.lyrics_extra_title,
            R.string.settings_lyrics_keep_awake_title,
        )

        val byTitle = SettingsSearch.classic.associateBy { it.title }
        storageIds.forEach { id ->
            val entry = byTitle.getValue(id)
            assertEquals(SettingsSearch.PLACE_STORAGE, entry.place)
            assertEquals(SettingsSearch.SUB_STORAGE, SettingsSearch.subScreenForPlace(entry.place))
        }
        appearanceIds.forEach { id ->
            val entry = byTitle.getValue(id)
            assertEquals(SettingsSearch.PLACE_APPEARANCE, entry.place)
            assertEquals(SettingsSearch.SUB_APPEARANCE, SettingsSearch.subScreenForPlace(entry.place))
        }
        lyricsIds.forEach { id ->
            val entry = byTitle.getValue(id)
            assertEquals(SettingsSearch.PLACE_LYRICS, entry.place)
            assertEquals(SettingsSearch.SUB_LYRICS, SettingsSearch.subScreenForPlace(entry.place))
        }
        assertEquals(SettingsSearch.SUB_ACCOUNTS, SettingsSearch.subScreenForPlace(SettingsSearch.GROUP_ACCOUNTS))
        assertEquals(SettingsSearch.SUB_DOWNLOAD_QUALITY, SettingsSearch.subScreenForPlace(SettingsSearch.GROUP_DOWNLOADS))
        assertEquals(SettingsSearch.SUB_SYSTEM, SettingsSearch.subScreenForPlace(SettingsSearch.GROUP_SYSTEM))
        assertEquals(SettingsSearch.SUB_ABOUT, SettingsSearch.subScreenForPlace(SettingsSearch.GROUP_ABOUT))
    }

    @Test fun removedLegacyAndCutOptionsAreAbsentFromIndex() {
        val titles = SettingsSearch.classic.map { it.title }.toSet()
        assertFalse(R.string.settings_amoled_theme in titles)
        assertFalse(R.string.settings_dynamic_color_title in titles)
        assertFalse(R.string.settings_solid_nav_title in titles)
        assertFalse(R.string.settings_hide_dj_title in titles)
        assertFalse(R.string.settings_player_source_title in titles)
        assertFalse(R.string.settings_player_lyrics_card_title in titles)
        // Ticket 06 cuts:
        assertFalse(R.string.hidden_songs_title in titles)
        assertFalse(R.string.live_radio_settings_title in titles)
        assertFalse(R.string.settings_headset_skip_title in titles)
        assertFalse(R.string.myspoti_shuffle_title in titles)
        assertFalse(R.string.settings_connect_cast_title in titles)
        assertFalse(R.string.lyrics_romanization in titles)
        assertFalse(R.string.settings_refresh_rate_title in titles)
        assertFalse(R.string.settings_rotation_title in titles)
        // Ticket 04 cuts:
        assertFalse(R.string.settings_auto_update_title in titles)
        assertFalse(R.string.settings_check_update_title in titles)
        assertEquals(0, SettingsSearch.classic.first { it.title == R.string.settings_about_orpheus_version }.detail)

        assertTrue(R.string.settings_double_like_title in titles)
        assertTrue(R.string.settings_ai_api_title in titles)
        assertTrue(R.string.settings_canvas_clips_title in titles)
        assertTrue(R.string.settings_mini_player_style_title in titles)
        assertTrue(R.string.settings_collage_style_title in titles)
        assertTrue(R.string.settings_single_cover_style_title in titles)
        assertTrue(R.string.lyrics_extra_title in titles)
    }

    @Test fun legacyAliasesRouteToCurrentRows() {
        val text = mapOf(
            R.string.settings_group_accounts to "Аккаунты и сервисы",
            R.string.spotify_account to "Spotify",
            R.string.ytm_account_title to "YouTube Music",
            R.string.settings_double_like_title to "Двойной лайк",
            R.string.settings_double_like_detail to "",
            R.string.settings_group_ai to "ИИ-подбор",
            R.string.settings_ai_api_title to "ИИ DJ",
            R.string.ai_api_screen_title to "",
            R.string.settings_group_playback_video to "Воспроизведение и аудио",
            R.string.settings_group_appearance to "Оформление",
            R.string.settings_mini_player_style_title to "Стиль мини-плеера",
            R.string.settings_mini_player_style_detail to "",
            R.string.settings_group_downloads_sources to "Скачивание",
            R.string.settings_downloads_sources_detail to "",
            R.string.settings_download_quality_row_title to "Качество скачивания",
            R.string.quality_download_detail to "",
            R.string.flac_source_mode_title to "Источник скачивания",
            R.string.flac_source_mode_detail to "",
            R.string.settings_offline_cache_title to "Офлайн и кэш",
            R.string.settings_storage_clear_cache to "",
            R.string.settings_download_lyrics_title to "Скачивать тексты",
            R.string.settings_download_lyrics_detail to "",
            R.string.settings_download_sync_title to "Скачанные треки Spotify (только локально)",
            R.string.settings_download_sync_detail to "",
            R.string.settings_ytm_history_sync_title to "Отправлять прослушивания в историю YouTube Music",
            R.string.settings_ytm_history_sync_detail to "",
            R.string.settings_group_about to "О приложении",
            R.string.settings_backup_logs_title to "Резервная копия и логи",
            R.string.settings_backup_logs_detail to "",
            R.string.settings_backup_export_title to "Экспорт резервной копии",
            R.string.settings_backup_export_detail to "",
        )
        val lookup: (Int) -> String = { id -> text[id] ?: "str_$id" }

        val legacySpotifySync = SettingsSearch.search(SettingsSearch.classic, "синхронизировать скачанные треки со spotify", lookup)
        assertEquals(R.string.settings_download_sync_title, legacySpotifySync.first().title)
        assertEquals(SettingsSearch.SUB_STORAGE, SettingsSearch.subScreenForPlace(legacySpotifySync.first().place))

        val ytmRecap = SettingsSearch.search(SettingsSearch.classic, "recap", lookup)
        assertEquals(R.string.settings_ytm_history_sync_title, ytmRecap.first().title)
        assertEquals(SettingsSearch.SUB_STORAGE, SettingsSearch.subScreenForPlace(ytmRecap.first().place))

        val flacSource = SettingsSearch.search(SettingsSearch.classic, "только сервер", lookup)
        assertEquals(R.string.flac_source_mode_title, flacSource.first().title)
        assertEquals(SettingsSearch.SUB_DOWNLOAD_QUALITY, SettingsSearch.subScreenForPlace(flacSource.first().place))

        val aacAlias = SettingsSearch.search(SettingsSearch.classic, "aac", lookup)
        assertTrue(aacAlias.any { it.title == R.string.settings_group_downloads_sources || it.title == R.string.settings_download_quality_row_title })

        val appearanceAlias = SettingsSearch.search(SettingsSearch.classic, "внешний вид", lookup)
        assertEquals(R.string.settings_group_appearance, appearanceAlias.first().title)

        val privacyAlias = SettingsSearch.search(SettingsSearch.classic, "приватная сессия", lookup)
        assertTrue(privacyAlias.any { it.title == R.string.settings_backup_logs_title })
    }

    @Test fun matchesRespectsAliasesAcrossMultipleWords() {
        assertTrue(
            SettingsSearch.matches(
                query = "только локально spotify",
                title = "Скачанные треки Spotify",
                detail = "",
                aliases = listOf("только локально"),
            ),
        )
        assertFalse(
            SettingsSearch.matches(
                query = "только сервер",
                title = "Скачанные треки Spotify",
                detail = "",
                aliases = listOf("только локально"),
            ),
        )
    }

    @Test fun youtubeYtmAndCacheAliasesFindAccountPlaybackAndStorageEntries() {
        val lookup: (Int) -> String = { id -> "str_$id" }
        for (q in listOf("youtube", "ytm", "ютуб")) {
            val hits = SettingsSearch.search(SettingsSearch.classic, q, lookup)
            assertTrue("expected ytm_account_playback for '$q'", hits.any { it.id == "ytm_account_playback" })
            assertTrue("expected ytm_history_sync for '$q'", hits.any { it.id == "ytm_history_sync" })
        }
        for (q in listOf("кеш", "кэш")) {
            val hits = SettingsSearch.search(SettingsSearch.classic, q, lookup)
            assertTrue("expected media_cache for '$q'", hits.any { it.id == "media_cache" })
        }
    }
}
