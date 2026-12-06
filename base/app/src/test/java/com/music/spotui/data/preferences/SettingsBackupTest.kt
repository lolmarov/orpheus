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
            version = "0.1.0-alpha",
            doubleLike = true,
            canvasAndClips = true,
            connectAndCast = false,
            downloadQuality = "FLAC",
            downloadSource = "AUTO",
            lyricTranslateLang = "ru",
            lyricsRomanization = true,
            lyricsLargeFont = false,
            lyricsWordSync = true,
            appLanguage = "ru",
            displayRefreshHz = 120,
            aiProvider = "deepseek",
            aiBaseUrl = "https://api.deepseek.com/v1",
            aiModelId = "deepseek-chat",
        )
        val raw = SettingsBackup.toJson(snapshot)
        assertFalse("apiKey" in raw)
        assertFalse("sk-" in raw)

        val parsed = Json.parseToJsonElement(raw).jsonObject
        assertEquals("Orpheus", parsed["app"]?.jsonPrimitive?.content)
        assertEquals("0.1.0-alpha", parsed["version"]?.jsonPrimitive?.content)
        assertEquals("120", parsed["displayRefreshHz"]?.jsonPrimitive?.content)
        assertEquals("deepseek-chat", parsed["ai"]?.jsonObject?.get("modelId")?.jsonPrimitive?.content)
    }
}
