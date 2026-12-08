package com.music.spotui.data.preferences

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SettingsBackupTest {
    @Test
    fun `toJson serializes non-secret settings and never exposes secrets`() {
        val snapshot = SettingsBackupSnapshot(
            version = "0.3.2-alpha",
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
        )
        val raw = SettingsBackup.toJson(snapshot)
        assertFalse("apiKey" in raw)
        assertFalse("sk-" in raw)
        assertFalse("connectAndCast" in raw)
        assertFalse("displayRefreshHz" in raw)

        val parsed = Json.parseToJsonElement(raw).jsonObject
        assertEquals("Orpheus", parsed["app"]?.jsonPrimitive?.content)
        assertEquals("0.3.2-alpha", parsed["version"]?.jsonPrimitive?.content)
        assertEquals("WAVE_96", parsed["scrubberStyle"]?.jsonPrimitive?.content)
        assertEquals("MOSAIC_5", parsed["collageStyle"]?.jsonPrimitive?.content)
        assertEquals("deepseek-chat", parsed["ai"]?.jsonObject?.get("modelId")?.jsonPrimitive?.content)
    }
}
