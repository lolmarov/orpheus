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
            R.string.settings_scrubber_style_title,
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
}
