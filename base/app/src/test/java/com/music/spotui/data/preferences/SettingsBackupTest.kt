package com.music.spotui.data.preferences

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test

class SettingsBackupTest {
    @Test
    fun `toJson serializes non-secret settings and never exposes secrets`() {
        val snapshot = SettingsBackupSnapshot(
            version = "0.3.4-alpha",
            doubleLike = true,
            canvasAndClips = true,
            downloadQuality = "FLAC",
            downloadSource = "AUTO",
            lyricTranslateLang = "ru",
            lyricsLargeFont = false,
            lyricsWordSync = true,
            lyricsExtraSources = true,
            scrubberStyle = "WAVE_96",
            collageStyle = "MOSAIC_5",
            appLanguage = "ru",
            aiProvider = "deepseek",
            aiBaseUrl = "https://api.deepseek.com/v1",
            aiModelId = "deepseek-chat",
            miniPlayerStyle = "GLASS_STAGE",
            singleCoverStyle = "CENTERED",
        )
        val raw = SettingsBackup.toJson(snapshot)
        assertFalse("apiKey" in raw)
        assertFalse("sk-" in raw)
        assertFalse("connectAndCast" in raw)
        assertFalse("displayRefreshHz" in raw)

        val parsed = Json.parseToJsonElement(raw).jsonObject
        assertEquals("Orpheus", parsed["app"]?.jsonPrimitive?.content)
        assertEquals("0.3.4-alpha", parsed["version"]?.jsonPrimitive?.content)
        assertEquals("WAVE_96", parsed["scrubberStyle"]?.jsonPrimitive?.content)
        assertEquals("MOSAIC_5", parsed["collageStyle"]?.jsonPrimitive?.content)
        assertEquals("GLASS_STAGE", parsed["miniPlayerStyle"]?.jsonPrimitive?.content)
        assertEquals("CENTERED", parsed["singleCoverStyle"]?.jsonPrimitive?.content)
        assertEquals("deepseek-chat", parsed["ai"]?.jsonObject?.get("modelId")?.jsonPrimitive?.content)

        val roundTrip = SettingsBackup.fromJson(raw)
        assertEquals(snapshot, roundTrip)
    }

    @Test
    fun `fromJson remains backward compatible with legacy v0_3_2 backups`() {
        val legacyJson = """
            {
              "app": "Orpheus",
              "version": "0.3.2-alpha",
              "doubleLike": false,
              "canvasAndClips": true,
              "downloadQuality": "FLAC",
              "downloadSource": "AUTO",
              "lyricTranslateLang": "en",
              "lyricsLargeFont": true,
              "lyricsWordSync": false,
              "lyricsExtraSources": true,
              "scrubberStyle": "CLEAN_RAIL",
              "collageStyle": "GALLERY_6",
              "appLanguage": "en",
              "ai": {
                "provider": "openai",
                "baseUrl": "https://api.openai.com/v1",
                "modelId": "gpt-4o-mini"
              }
            }
        """.trimIndent()

        val restored = SettingsBackup.fromJson(legacyJson)
        assertNotNull(restored)
        assertEquals("0.3.2-alpha", restored!!.version)
        assertEquals("CLEAN_RAIL", restored.scrubberStyle)
        assertEquals("GALLERY_6", restored.collageStyle)
        assertEquals(MiniPlayerStyle.FROSTED_PILL.name, restored.miniPlayerStyle)
        assertEquals(SingleCoverStyle.FULL_BLEED.name, restored.singleCoverStyle)
        assertEquals("gpt-4o-mini", restored.aiModelId)
    }
}
