package com.music.spotui.data.preferences

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.myspoti.power.EnergySettings
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.data.AppLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

/**
 * Snapshot of non-secret Orpheus preferences used for settings backup export.
 * Secret credentials (OAuth cookies, BYOK API keys) are intentionally excluded.
 */
data class SettingsBackupSnapshot(
    val version: String,
    val doubleLike: Boolean,
    val canvasAndClips: Boolean,
    val connectAndCast: Boolean,
    val downloadQuality: String,
    val downloadSource: String,
    val lyricTranslateLang: String,
    val lyricsRomanization: Boolean,
    val lyricsLargeFont: Boolean,
    val lyricsWordSync: Boolean,
    val appLanguage: String,
    val displayRefreshHz: Int,
    val aiProvider: String,
    val aiBaseUrl: String,
    val aiModelId: String,
)

object SettingsBackup {
    private val prettyJson = Json { prettyPrint = true }

    fun capture(context: Context): SettingsBackupSnapshot {
        val energy = EnergySettings.state.value
        val ai: AiConfig = AiConfigStore.current(context)
        return SettingsBackupSnapshot(
            version = "0.1.0-alpha",
            doubleLike = DoubleLikePref.on,
            canvasAndClips = energy.canvasEnabled && MusicVideoPref.on,
            connectAndCast = ConnectAndCastPref.on,
            downloadQuality = getDownloadQuality(context).name,
            downloadSource = getDownloadSource(context).name,
            lyricTranslateLang = getLyricTranslateLang(context),
            lyricsRomanization = LyricsRomanizationPref.on,
            lyricsLargeFont = LyricsLargeFontPref.on,
            lyricsWordSync = isLyricsWordSync(context),
            appLanguage = AppLanguage.current(context),
            displayRefreshHz = DisplayRefreshRatePref.hzInt,
            aiProvider = ai.provider.id,
            aiBaseUrl = ai.baseUrl,
            aiModelId = ai.modelId,
        )
    }

    fun toJson(snapshot: SettingsBackupSnapshot): String = prettyJson.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("app", "Orpheus")
            put("version", snapshot.version)
            put("doubleLike", snapshot.doubleLike)
            put("canvasAndClips", snapshot.canvasAndClips)
            put("connectAndCast", snapshot.connectAndCast)
            put("downloadQuality", snapshot.downloadQuality)
            put("downloadSource", snapshot.downloadSource)
            put("lyricTranslateLang", snapshot.lyricTranslateLang)
            put("lyricsRomanization", snapshot.lyricsRomanization)
            put("lyricsLargeFont", snapshot.lyricsLargeFont)
            put("lyricsWordSync", snapshot.lyricsWordSync)
            put("appLanguage", snapshot.appLanguage)
            put("displayRefreshHz", snapshot.displayRefreshHz)
            put(
                "ai",
                buildJsonObject {
                    put("provider", snapshot.aiProvider)
                    put("baseUrl", snapshot.aiBaseUrl)
                    put("modelId", snapshot.aiModelId)
                },
            )
        },
    )

    fun exportAndShare(context: Context): Boolean = runCatching {
        val outDir = File(context.cacheDir, "backups").apply { mkdirs() }
        val file = File(outDir, "orpheus-settings-backup.json")
        file.writeText(toJson(capture(context)), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_SUBJECT, "Orpheus settings backup")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
