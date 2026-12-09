package com.music.spotui.data.preferences

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.myspoti.power.EnergySettings
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.data.AppLanguage
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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
    val downloadQuality: String,
    val downloadSource: String,
    val lyricTranslateLang: String,
    val lyricsLargeFont: Boolean,
    val lyricsWordSync: Boolean,
    val lyricsExtraSources: Boolean,
    val scrubberStyle: String,
    val collageStyle: String,
    val appLanguage: String,
    val aiProvider: String,
    val aiBaseUrl: String,
    val aiModelId: String,
    val miniPlayerStyle: String = MiniPlayerStyle.FROSTED_PILL.name,
    val singleCoverStyle: String = SingleCoverStyle.FULL_BLEED.name,
    val lyricsHumanTranslate: Boolean = true,
    val lyricsAiTranslate: Boolean = true,
)

object SettingsBackup {
    private val prettyJson = Json { prettyPrint = true }

    fun capture(context: Context): SettingsBackupSnapshot {
        val energy = EnergySettings.state.value
        val ai: AiConfig = AiConfigStore.current(context)
        return SettingsBackupSnapshot(
            version = "0.3.4-alpha",
            doubleLike = DoubleLikePref.on,
            canvasAndClips = energy.canvasEnabled && MusicVideoPref.on,
            downloadQuality = getDownloadQuality(context).name,
            downloadSource = getDownloadSource(context).name,
            lyricTranslateLang = getLyricTranslateLang(context),
            lyricsLargeFont = LyricsLargeFontPref.on,
            lyricsWordSync = isLyricsWordSync(context),
            lyricsExtraSources = isLyricsExtraSources(context),
            scrubberStyle = ScrubberStylePref.style.name,
            collageStyle = CollageStylePref.style.name,
            appLanguage = AppLanguage.current(context),
            aiProvider = ai.provider.id,
            aiBaseUrl = ai.baseUrl,
            aiModelId = ai.modelId,
            miniPlayerStyle = MiniPlayerStylePref.style.name,
            singleCoverStyle = SingleCoverStylePref.style.name,
            lyricsHumanTranslate = isLyricsHumanTranslate(context),
            lyricsAiTranslate = isLyricsAiTranslate(context),
        )
    }

    fun toJson(snapshot: SettingsBackupSnapshot): String = prettyJson.encodeToString(
        kotlinx.serialization.json.JsonObject.serializer(),
        buildJsonObject {
            put("app", "Orpheus")
            put("version", snapshot.version)
            put("doubleLike", snapshot.doubleLike)
            put("canvasAndClips", snapshot.canvasAndClips)
            put("downloadQuality", snapshot.downloadQuality)
            put("downloadSource", snapshot.downloadSource)
            put("lyricTranslateLang", snapshot.lyricTranslateLang)
            put("lyricsLargeFont", snapshot.lyricsLargeFont)
            put("lyricsWordSync", snapshot.lyricsWordSync)
            put("lyricsExtraSources", snapshot.lyricsExtraSources)
            put("lyricsHumanTranslate", snapshot.lyricsHumanTranslate)
            put("lyricsAiTranslate", snapshot.lyricsAiTranslate)
            put("scrubberStyle", snapshot.scrubberStyle)
            put("collageStyle", snapshot.collageStyle)
            put("miniPlayerStyle", snapshot.miniPlayerStyle)
            put("singleCoverStyle", snapshot.singleCoverStyle)
            put("appLanguage", snapshot.appLanguage)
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

    /**
     * Parses a JSON backup exported by Orpheus, falling back to safe defaults for any
     * fields added in newer versions (such as `miniPlayerStyle` and `singleCoverStyle`).
     */
    fun fromJson(raw: String): SettingsBackupSnapshot? = runCatching {
        val root = prettyJson.parseToJsonElement(raw).jsonObject
        val ai = root["ai"]?.jsonObject
        SettingsBackupSnapshot(
            version = root["version"]?.jsonPrimitive?.content ?: "0.3.2-alpha",
            doubleLike = root["doubleLike"]?.jsonPrimitive?.booleanOrNull ?: true,
            canvasAndClips = root["canvasAndClips"]?.jsonPrimitive?.booleanOrNull ?: true,
            downloadQuality = root["downloadQuality"]?.jsonPrimitive?.content ?: DownloadQuality.FLAC.name,
            downloadSource = root["downloadSource"]?.jsonPrimitive?.content ?: DownloadSource.AUTO.name,
            lyricTranslateLang = root["lyricTranslateLang"]?.jsonPrimitive?.content ?: AppLanguage.SYSTEM,
            lyricsLargeFont = root["lyricsLargeFont"]?.jsonPrimitive?.booleanOrNull ?: false,
            lyricsWordSync = root["lyricsWordSync"]?.jsonPrimitive?.booleanOrNull ?: true,
            lyricsExtraSources = root["lyricsExtraSources"]?.jsonPrimitive?.booleanOrNull ?: true,
            scrubberStyle = ScrubberStyle.parse(root["scrubberStyle"]?.jsonPrimitive?.content).name,
            collageStyle = CollageStyle.parse(root["collageStyle"]?.jsonPrimitive?.content).name,
            appLanguage = root["appLanguage"]?.jsonPrimitive?.content ?: AppLanguage.SYSTEM,
            aiProvider = ai?.get("provider")?.jsonPrimitive?.content ?: "",
            aiBaseUrl = ai?.get("baseUrl")?.jsonPrimitive?.content ?: "",
            aiModelId = ai?.get("modelId")?.jsonPrimitive?.content ?: "",
            miniPlayerStyle = MiniPlayerStyle.parse(root["miniPlayerStyle"]?.jsonPrimitive?.content).name,
            singleCoverStyle = SingleCoverStyle.parse(root["singleCoverStyle"]?.jsonPrimitive?.content).name,
            lyricsHumanTranslate = root["lyricsHumanTranslate"]?.jsonPrimitive?.booleanOrNull ?: true,
            lyricsAiTranslate = root["lyricsAiTranslate"]?.jsonPrimitive?.booleanOrNull ?: true,
        )
    }.getOrNull()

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
