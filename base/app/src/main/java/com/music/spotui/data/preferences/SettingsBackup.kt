package com.music.spotui.data.preferences

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import app.myspoti.engine.BuildConfig
import app.myspoti.power.EnergySettings
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.ai.AiProvider
import com.music.spotui.ai.ListenBrainzGatewayClient
import com.music.spotui.ai.TasteMemoryStore
import com.music.spotui.data.AppLanguage
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningEvent
import com.music.spotui.data.repository.ServiceSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Snapshot of non-secret Orpheus preferences used for settings backup export.
 * Secret credentials (passwords, OAuth cookies, tokens, BYOK API keys, private URLs) are excluded.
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
    /** Legacy backup field retained for tolerant import of older archives (Scale C is always used). */
    val scrubberStyle: String = "SCALE_C",
    val collageStyle: String,
    val appLanguage: String,
    val aiProvider: String,
    val aiBaseUrl: String,
    val aiModelId: String,
    val miniPlayerStyle: String = MiniPlayerStyle.FROSTED_PILL.name,
    val singleCoverStyle: String = SingleCoverStyle.FULL_BLEED.name,
    val lyricsHumanTranslate: Boolean = true,
    val lyricsAiTranslate: Boolean = true,
    val schemaVersion: Int = SettingsBackup.CURRENT_SCHEMA_VERSION,
    val flacDownloadSource: String = FlacDownloadSource.AUTO.key,
)

/** Full portable v2 backup archive (strictly non-secret; excludes cache & downloaded audio files). */
data class OrpheusBackupArchive(
    val schemaVersion: Int = SettingsBackup.CURRENT_SCHEMA_VERSION,
    val appVersion: String = BuildConfig.VERSION_NAME,
    val exportedAtMs: Long,
    val profileId: String,
    val settings: SettingsBackupSnapshot,
    val pinnedShelves: List<PinnedShelfRef> = emptyList(),
    val hiddenThemes: List<String> = emptyList(),
    val hiddenSongs: List<HiddenSong> = emptyList(),
    val listeningEvents: List<ListeningEvent> = emptyList(),
    val djSignalsJson: String? = null,
    val isLegacySettingsOnly: Boolean = false,
)

/** Preview shown before applying any backup restore so the user can review or cancel. */
data class ImportPreview(
    val schemaVersion: Int,
    val appVersion: String,
    val exportedAtMs: Long?,
    val sourceProfileId: String?,
    val profileMismatch: Boolean,
    val yearsCovered: List<Int>,
    val totalEventsInArchive: Int,
    val newEventsCount: Int,
    val duplicateEventsCount: Int,
    val replacedSettingsSummary: List<String>,
    val includesPinnedShelves: Boolean,
    val includesHiddenThemes: Boolean,
    val includesDjSignals: Boolean,
    val isLegacySettingsOnly: Boolean,
    val partialWarning: String?,
    val archive: OrpheusBackupArchive,
)

sealed class BackupResult<out T> {
    data class Success<T>(val value: T) : BackupResult<T>()
    data object PasswordRequired : BackupResult<Nothing>()
    data object WrongPassword : BackupResult<Nothing>()
    data class CorruptArchive(val reason: String) : BackupResult<Nothing>()
    data class Error(val message: String, val cause: Throwable? = null) : BackupResult<Nothing>()
}

/** Storage abstraction enabling atomic staged restore with rollback and pure JVM testing. */
interface BackupStorageAdapter {
    fun currentProfileId(): String
    fun readSettings(): SettingsBackupSnapshot
    fun writeSettings(snapshot: SettingsBackupSnapshot)
    fun readPinnedShelves(): List<PinnedShelfRef>
    fun writePinnedShelves(shelves: List<PinnedShelfRef>)
    fun readHiddenThemes(): List<String>
    fun writeHiddenThemes(themes: List<String>)
    fun readHiddenSongs(): List<HiddenSong>
    fun writeHiddenSongs(songs: List<HiddenSong>)
    fun readListeningEvents(): List<ListeningEvent>
    fun writeListeningEvents(events: List<ListeningEvent>)
    fun readDjSignalsJson(): String?
    fun writeDjSignalsJson(raw: String?)
    /** Captures adapter-private raw settings state (e.g. unsanitized local AI URL) for rollback. */
    fun captureSettingsRollbackState(): Any? = null
    /** Restores settings during rollback, allowing adapters to restore unsanitized local state. */
    fun rollbackSettings(snapshot: SettingsBackupSnapshot, rollbackState: Any?) {
        writeSettings(snapshot)
    }
    /** Runs [block] directly by default; adapters sharing a store with concurrent writers override to serialize. */
    fun <T> withRestoreLock(block: () -> T): T = block()
}

/** Android-backed [BackupStorageAdapter] reading/writing live Orpheus preferences and profile ledger. */
class AndroidBackupStorageAdapter(private val context: Context) : BackupStorageAdapter {
    private val app = context.applicationContext
    private val hiddenThemesPrefs get() = app.getSharedPreferences(PREF_HIDDEN_THEMES, Context.MODE_PRIVATE)
    private val hiddenSongsPrefs get() = app.getSharedPreferences("HiddenSongs", Context.MODE_PRIVATE)
    private val hubFeedPrefs get() = app.getSharedPreferences("hub_feed_prefs", Context.MODE_PRIVATE)
    private val settingsPrefs get() = app.getSharedPreferences("settings_prefs", Context.MODE_PRIVATE)
    private val djFile get() = File(app.filesDir, TasteMemoryStore.fileNameForProfile(currentProfileId()))

    private fun runOnMain(block: () -> Unit) {
        val mainLooper = Looper.getMainLooper()
        if (mainLooper == null || Looper.myLooper() == mainLooper) {
            block()
        } else {
            Handler(mainLooper).post(block)
        }
    }

    override fun currentProfileId(): String = ListenHistory.currentProfileId()

    override fun readSettings(): SettingsBackupSnapshot = SettingsBackup.capture(app)

    override fun captureSettingsRollbackState(): Any = AiConfigStore.current(app)

    override fun rollbackSettings(snapshot: SettingsBackupSnapshot, rollbackState: Any?) {
        writeSettingsInternal(snapshot, rollbackAiConfig = rollbackState as? AiConfig)
    }

    override fun writeSettings(snapshot: SettingsBackupSnapshot) {
        writeSettingsInternal(snapshot, rollbackAiConfig = null)
    }

    private fun writeSettingsInternal(snapshot: SettingsBackupSnapshot, rollbackAiConfig: AiConfig?) {
        val collageStyle = CollageStyle.parse(snapshot.collageStyle)
        val miniPlayerStyle = MiniPlayerStyle.parse(snapshot.miniPlayerStyle)
        val singleCoverStyle = SingleCoverStyle.parse(snapshot.singleCoverStyle)

        // Persist non-UI SharedPreferences synchronously on the calling (IO) thread.
        EnergySettings.setCanvasEnabled(snapshot.canvasAndClips)
        runCatching { DownloadQuality.valueOf(snapshot.downloadQuality) }.getOrNull()?.let { setDownloadQuality(app, it) }
        runCatching { DownloadSource.valueOf(snapshot.downloadSource) }.getOrNull()?.let { setDownloadSource(app, it) }
        setFlacDownloadSource(app, FlacDownloadSource.of(snapshot.flacDownloadSource))
        setLyricTranslateLang(app, snapshot.lyricTranslateLang)
        setLyricsWordSync(app, snapshot.lyricsWordSync)
        setLyricsExtraSources(app, snapshot.lyricsExtraSources)
        setLyricsHumanTranslate(app, snapshot.lyricsHumanTranslate)
        setLyricsAiTranslate(app, snapshot.lyricsAiTranslate)
        settingsPrefs.edit()
            .putBoolean("double_like_enabled", snapshot.doubleLike)
            .putBoolean("music_video_enabled", snapshot.canvasAndClips)
            .putBoolean("lyrics_large_font", snapshot.lyricsLargeFont)
            .putString("hub_collage_style", collageStyle.name)
            .putString("hub_mini_player_style", miniPlayerStyle.name)
            .putString("hub_single_cover_style", singleCoverStyle.name)
            .commit()

        // Mutate Compose SnapshotState preference holders strictly on the Main thread.
        // AppLanguage.apply() is intentionally NOT called here: it is @MainThread and may recreate
        // the Activity, so callers apply it on Dispatchers.Main only after IO restore succeeds.
        runOnMain {
            DoubleLikePref.set(app, snapshot.doubleLike)
            MusicVideoPref.set(app, snapshot.canvasAndClips)
            LyricsLargeFontPref.set(app, snapshot.lyricsLargeFont)
            CollageStylePref.set(app, collageStyle)
            MiniPlayerStylePref.set(app, miniPlayerStyle)
            SingleCoverStylePref.set(app, singleCoverStyle)
        }

        // On rollback, restore the exact raw AiConfig (including local Ollama/custom URLs).
        // On normal restore, preserve existing on-device API key and only accept safe public URLs.
        val aiToSave = if (rollbackAiConfig != null) {
            rollbackAiConfig
        } else {
            val currentAi = AiConfigStore.current(app)
            val provider = AiProvider.fromId(snapshot.aiProvider.ifBlank { currentAi.provider.id })
            val safeUrl = SettingsBackup.sanitizeExportUrl(snapshot.aiBaseUrl).ifBlank { provider.defaultBaseUrl }
            val modelId = snapshot.aiModelId.ifBlank { provider.defaultModel }
            AiConfig(
                provider = provider,
                baseUrl = safeUrl,
                apiKey = currentAi.apiKey,
                modelId = modelId,
            )
        }
        AiConfigStore.save(app, aiToSave)
    }

    override fun readPinnedShelves(): List<PinnedShelfRef> =
        HubFeedStore.parse(hubFeedPrefs.getString("pinned_shelves_v1", null))

    override fun writePinnedShelves(shelves: List<PinnedShelfRef>) {
        HubFeedPrefs.replaceAll(app, shelves)
    }

    override fun readHiddenThemes(): List<String> =
        hiddenThemesPrefs.getStringSet(KEY_HIDDEN_THEMES, emptySet()).orEmpty().sorted()

    override fun writeHiddenThemes(themes: List<String>) {
        hiddenThemesPrefs.edit().putStringSet(KEY_HIDDEN_THEMES, themes.toSet()).apply()
    }

    override fun readHiddenSongs(): List<HiddenSong> {
        val raw = hiddenSongsPrefs.getString("songs", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { idx ->
                val o = arr.optJSONObject(idx) ?: return@mapNotNull null
                val id = o.optString("id").ifBlank { return@mapNotNull null }
                HiddenSong(id, o.optString("title"), o.optString("singer"), o.optString("cover"))
            }
        }.getOrDefault(emptyList())
    }

    override fun writeHiddenSongs(songs: List<HiddenSong>) {
        val arr = JSONArray().also { a ->
            songs.forEach {
                a.put(JSONObject().put("id", it.id).put("title", it.title).put("singer", it.singer).put("cover", it.coverUri))
            }
        }
        hiddenSongsPrefs.edit().putString("songs", arr.toString()).commit()
        runOnMain { HiddenSongs.reload(app) }
    }

    override fun readListeningEvents(): List<ListeningEvent> = ListenHistory.allEvents(includeMigratedLegacy = true)

    override fun writeListeningEvents(events: List<ListeningEvent>) {
        ListenHistory.replaceEvents(events)
    }

    override fun readDjSignalsJson(): String? =
        djFile.takeIf { it.isFile }?.let { runCatching { it.readText(Charsets.UTF_8) }.getOrNull() }

    override fun writeDjSignalsJson(raw: String?) {
        if (raw.isNullOrBlank()) {
            djFile.delete()
            TasteMemoryStore.reloadProfile(currentProfileId())
            return
        }
        val tmp = File(djFile.parentFile, "${djFile.name}.tmp")
        tmp.writeText(raw, Charsets.UTF_8)
        if (!tmp.renameTo(djFile)) {
            djFile.writeText(raw, Charsets.UTF_8)
            tmp.delete()
        }
        TasteMemoryStore.reloadProfile(currentProfileId())
    }

    override fun <T> withRestoreLock(block: () -> T): T = ListenHistory.withHistoryLock(block)

    companion object {
        private const val PREF_HIDDEN_THEMES = "orpheus_hidden_themes"
        private const val KEY_HIDDEN_THEMES = "hidden_themes_v1"
    }
}

object SettingsBackup {
    const val CURRENT_SCHEMA_VERSION = 2
    private const val ENCRYPTED_FORMAT = "orpheus-encrypted-backup"
    private const val ARCHIVE_FORMAT = "orpheus-backup"
    private const val KDF_ALGO = "PBKDF2WithHmacSHA256"
    private const val KDF_ITERATIONS = 120_000
    private const val KEY_BITS = 256
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val GCM_TAG_BITS = 128
    private val ENVELOPE_AAD = "orpheus-backup-v2".toByteArray(Charsets.UTF_8)

    private val prettyJson = Json { prettyPrint = true }
    private val secureRandom = SecureRandom()

    private val SECRET_KEY_TOKENS = listOf(
        "apikey", "api_key", "password", "passwd", "token", "cookie",
        "secret", "authorization", "auth", "session", "credential", "privateurl",
    )

    fun capture(context: Context): SettingsBackupSnapshot {
        val energy = EnergySettings.state.value
        val ai: AiConfig = AiConfigStore.current(context)
        return SettingsBackupSnapshot(
            version = BuildConfig.VERSION_NAME,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            doubleLike = DoubleLikePref.on,
            canvasAndClips = energy.canvasEnabled && MusicVideoPref.on,
            downloadQuality = getDownloadQuality(context).name,
            downloadSource = getDownloadSource(context).name,
            lyricTranslateLang = getLyricTranslateLang(context),
            lyricsLargeFont = LyricsLargeFontPref.on,
            lyricsWordSync = isLyricsWordSync(context),
            lyricsExtraSources = isLyricsExtraSources(context),
            scrubberStyle = "SCALE_C",
            collageStyle = CollageStylePref.style.name,
            appLanguage = AppLanguage.current(context),
            aiProvider = ai.provider.id,
            aiBaseUrl = sanitizeExportUrl(ai.baseUrl),
            aiModelId = ai.modelId,
            miniPlayerStyle = MiniPlayerStylePref.style.name,
            singleCoverStyle = SingleCoverStylePref.style.name,
            lyricsHumanTranslate = isLyricsHumanTranslate(context),
            lyricsAiTranslate = isLyricsAiTranslate(context),
            flacDownloadSource = getFlacDownloadSource(context).key,
        )
    }

    /**
     * Strips credentials, query params, non-HTTPS schemes, IP literals (IPv4/IPv6/non-standard),
     * localhost, RFC1918/Tailscale/CGNAT/local/internal hostnames so private URLs never leak into backups.
     */
    fun sanitizeExportUrl(rawUrl: String): String {
        val validated = ListenBrainzGatewayClient.validateHttpsBaseUrl(rawUrl) ?: return ""
        val host = runCatching { URI(validated).host?.lowercase()?.trimEnd('.') }.getOrNull() ?: return ""
        if (host == "ts.net" || host.endsWith(".ts.net")) return ""
        return validated
    }

    /**
     * Applies restored per-app locale on the Main thread only when it differs from the active tag.
     * Prevents calling @MainThread AppLanguage.apply() on IO or recreating the Activity unnecessarily.
     */
    fun applyRestoredLanguageIfChanged(
        context: Context,
        desiredTag: String,
        currentTagProvider: (Context) -> String = AppLanguage::current,
        applier: (Context, String) -> Unit = AppLanguage::apply,
    ): Boolean {
        val desired = desiredTag.trim()
        val current = currentTagProvider(context).trim()
        if (desired == current) return false
        applier(context, desired)
        return true
    }

    /** Strips any secret-looking JSON keys from DJ signals before export. */
    fun sanitizeDjSignalsJson(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        stripSecrets(obj)
        return obj.toString()
    }

    private fun stripSecrets(node: Any?) {
        when (node) {
            is JSONObject -> {
                val keys = node.keys().asSequence().toList()
                for (k in keys) {
                    val lower = k.lowercase()
                    if (SECRET_KEY_TOKENS.any { lower.contains(it) }) {
                        node.remove(k)
                    } else {
                        stripSecrets(node.opt(k))
                    }
                }
            }
            is JSONArray -> {
                for (i in 0 until node.length()) {
                    stripSecrets(node.opt(i))
                }
            }
        }
    }

    fun toJson(snapshot: SettingsBackupSnapshot): String = prettyJson.encodeToString(
        JsonObject.serializer(),
        buildJsonObject {
            put("app", "Orpheus")
            put("schemaVersion", snapshot.schemaVersion)
            put("version", snapshot.version)
            put("doubleLike", snapshot.doubleLike)
            put("canvasAndClips", snapshot.canvasAndClips)
            put("downloadQuality", snapshot.downloadQuality)
            put("downloadSource", snapshot.downloadSource)
            put("flacDownloadSource", FlacDownloadSource.of(snapshot.flacDownloadSource).key)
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
                    put("baseUrl", sanitizeExportUrl(snapshot.aiBaseUrl))
                    put("modelId", snapshot.aiModelId)
                },
            )
        },
    )

    /**
     * Parses a settings JSON backup exported by Orpheus (v1 or v2), falling back to safe defaults
     * for any fields added in newer versions.
     */
    fun fromJson(raw: String): SettingsBackupSnapshot? = runCatching {
        val root = prettyJson.parseToJsonElement(raw).jsonObject
        val settingsNode = root["settings"]?.jsonObject ?: root
        val ai = settingsNode["ai"]?.jsonObject
        val schemaVersion = root["schemaVersion"]?.jsonPrimitive?.intOrNull
            ?: settingsNode["schemaVersion"]?.jsonPrimitive?.intOrNull
            ?: 1
        SettingsBackupSnapshot(
            version = root["appVersion"]?.jsonPrimitive?.content
                ?: settingsNode["version"]?.jsonPrimitive?.content
                ?: "0.3.2-alpha",
            schemaVersion = schemaVersion,
            doubleLike = settingsNode["doubleLike"]?.jsonPrimitive?.booleanOrNull ?: true,
            canvasAndClips = settingsNode["canvasAndClips"]?.jsonPrimitive?.booleanOrNull ?: true,
            downloadQuality = settingsNode["downloadQuality"]?.jsonPrimitive?.content ?: DownloadQuality.FLAC.name,
            downloadSource = settingsNode["downloadSource"]?.jsonPrimitive?.content ?: DownloadSource.AUTO.name,
            lyricTranslateLang = settingsNode["lyricTranslateLang"]?.jsonPrimitive?.content ?: AppLanguage.SYSTEM,
            lyricsLargeFont = settingsNode["lyricsLargeFont"]?.jsonPrimitive?.booleanOrNull ?: false,
            lyricsWordSync = settingsNode["lyricsWordSync"]?.jsonPrimitive?.booleanOrNull ?: true,
            lyricsExtraSources = settingsNode["lyricsExtraSources"]?.jsonPrimitive?.booleanOrNull ?: true,
            scrubberStyle = settingsNode["scrubberStyle"]?.jsonPrimitive?.content ?: "SCALE_C",
            collageStyle = CollageStyle.parse(settingsNode["collageStyle"]?.jsonPrimitive?.content).name,
            appLanguage = settingsNode["appLanguage"]?.jsonPrimitive?.content ?: AppLanguage.SYSTEM,
            aiProvider = ai?.get("provider")?.jsonPrimitive?.content ?: "",
            aiBaseUrl = sanitizeExportUrl(ai?.get("baseUrl")?.jsonPrimitive?.content ?: ""),
            aiModelId = ai?.get("modelId")?.jsonPrimitive?.content ?: "",
            miniPlayerStyle = MiniPlayerStyle.parse(settingsNode["miniPlayerStyle"]?.jsonPrimitive?.content).name,
            singleCoverStyle = SingleCoverStyle.parse(settingsNode["singleCoverStyle"]?.jsonPrimitive?.content).name,
            lyricsHumanTranslate = settingsNode["lyricsHumanTranslate"]?.jsonPrimitive?.booleanOrNull ?: true,
            lyricsAiTranslate = settingsNode["lyricsAiTranslate"]?.jsonPrimitive?.booleanOrNull ?: true,
            flacDownloadSource = FlacDownloadSource.of(settingsNode["flacDownloadSource"]?.jsonPrimitive?.content).key,
        )
    }.getOrNull()

    /** Captures a sanitized, profile-scoped v2 backup archive from [storage]. */
    fun createArchive(
        storage: BackupStorageAdapter,
        nowMs: Long = System.currentTimeMillis(),
    ): OrpheusBackupArchive {
        val profileId = storage.currentProfileId()
        val rawSettings = storage.readSettings()
        val sanitizedSettings = rawSettings.copy(
            version = BuildConfig.VERSION_NAME,
            schemaVersion = CURRENT_SCHEMA_VERSION,
            aiBaseUrl = sanitizeExportUrl(rawSettings.aiBaseUrl),
        )
        val profileEvents = storage.readListeningEvents()
            .filter { it.profileId == profileId }
            .distinctBy { it.eventId }
        return OrpheusBackupArchive(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            appVersion = BuildConfig.VERSION_NAME,
            exportedAtMs = nowMs,
            profileId = profileId,
            settings = sanitizedSettings,
            pinnedShelves = storage.readPinnedShelves(),
            hiddenThemes = storage.readHiddenThemes().distinct(),
            hiddenSongs = storage.readHiddenSongs().distinctBy { it.id },
            listeningEvents = profileEvents,
            djSignalsJson = sanitizeDjSignalsJson(storage.readDjSignalsJson()),
            isLegacySettingsOnly = false,
        )
    }

    fun archiveToJson(archive: OrpheusBackupArchive): String {
        val root = JSONObject().apply {
            put("app", "Orpheus")
            put("format", ARCHIVE_FORMAT)
            put("schemaVersion", archive.schemaVersion)
            put("appVersion", archive.appVersion)
            put("exportedAtMs", archive.exportedAtMs)
            put("profileId", archive.profileId)
            put("settings", JSONObject(toJson(archive.settings)))
            put("pinnedShelves", JSONArray(HubFeedStore.serialize(archive.pinnedShelves)))
            put("hiddenThemes", JSONArray(archive.hiddenThemes))
            put(
                "hiddenSongs",
                JSONArray().apply {
                    archive.hiddenSongs.forEach {
                        put(JSONObject().put("id", it.id).put("title", it.title).put("singer", it.singer).put("cover", it.coverUri))
                    }
                },
            )
            put(
                "listeningEvents",
                JSONArray().apply {
                    archive.listeningEvents.forEach { put(it.toJson()) }
                },
            )
            val safeDj = sanitizeDjSignalsJson(archive.djSignalsJson)
            if (safeDj != null) put("djSignals", JSONObject(safeDj))
        }
        return root.toString(2)
    }

    fun isEncryptedArchive(raw: String): Boolean = runCatching {
        JSONObject(raw).optString("format") == ENCRYPTED_FORMAT
    }.getOrDefault(false)

    /** Portable password-based encryption (PBKDF2WithHmacSHA256 + AES-256-GCM) independent of install keystore. */
    fun encryptArchive(plainJson: String, password: CharArray): String {
        require(password.isNotEmpty()) { "Backup password must not be empty" }
        val salt = ByteArray(SALT_BYTES).also(secureRandom::nextBytes)
        val iv = ByteArray(IV_BYTES).also(secureRandom::nextBytes)
        val key = deriveKey(password, salt, KDF_ITERATIONS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            updateAAD(ENVELOPE_AAD)
        }
        val ciphertext = cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return JSONObject().apply {
            put("app", "Orpheus")
            put("format", ENCRYPTED_FORMAT)
            put("schemaVersion", CURRENT_SCHEMA_VERSION)
            put("kdf", KDF_ALGO)
            put("iterations", KDF_ITERATIONS)
            put("cipher", "AES-256-GCM")
            put("salt", b64.encodeToString(salt))
            put("iv", b64.encodeToString(iv))
            put("ciphertext", b64.encodeToString(ciphertext))
        }.toString(2)
    }

    fun decryptArchive(encryptedJson: String, password: CharArray): BackupResult<String> {
        val obj = runCatching { JSONObject(encryptedJson) }.getOrNull()
            ?: return BackupResult.CorruptArchive("Invalid JSON envelope")
        if (obj.optString("format") != ENCRYPTED_FORMAT) {
            return BackupResult.CorruptArchive("Not an encrypted Orpheus backup")
        }
        val iterations = obj.optInt("iterations", KDF_ITERATIONS)
        if (iterations < 10_000 || iterations > 2_000_000) {
            return BackupResult.CorruptArchive("Invalid KDF iteration count")
        }
        val b64 = Base64.getDecoder()
        val salt = runCatching { b64.decode(obj.getString("salt")) }.getOrNull()
            ?: return BackupResult.CorruptArchive("Corrupt salt")
        val iv = runCatching { b64.decode(obj.getString("iv")) }.getOrNull()
            ?: return BackupResult.CorruptArchive("Corrupt IV")
        val ciphertext = runCatching { b64.decode(obj.getString("ciphertext")) }.getOrNull()
            ?: return BackupResult.CorruptArchive("Corrupt ciphertext")
        if (salt.size < 8 || iv.size != IV_BYTES || ciphertext.size < 16) {
            return BackupResult.CorruptArchive("Truncated encrypted payload")
        }
        return try {
            val key = deriveKey(password, salt, iterations)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                updateAAD(ENVELOPE_AAD)
            }
            val plain = String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            BackupResult.Success(plain)
        } catch (_: AEADBadTagException) {
            BackupResult.WrongPassword
        } catch (t: Throwable) {
            BackupResult.CorruptArchive(t.message ?: "Decryption failed")
        }
    }

    private fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password, salt, iterations, KEY_BITS)
        val factory = SecretKeyFactory.getInstance(KDF_ALGO)
        return try {
            SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        } finally {
            spec.clearPassword()
        }
    }

    /** Exports archive to a serialized string (optionally password-encrypted). */
    fun exportToString(
        storage: BackupStorageAdapter,
        password: CharArray? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val plain = archiveToJson(createArchive(storage, nowMs))
        return if (password != null && password.isNotEmpty()) encryptArchive(plain, password) else plain
    }

    /** Exports archive directly to a user-chosen SAF [Uri] outside the app's private directory. */
    fun exportToUri(
        context: Context,
        uri: Uri,
        password: CharArray? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): BackupResult<Unit> = runCatching {
        val payload = exportToString(AndroidBackupStorageAdapter(context), password, nowMs)
        val out = context.contentResolver.openOutputStream(uri)
            ?: return BackupResult.Error("Unable to open destination URI for writing")
        out.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
        BackupResult.Success(Unit)
    }.getOrElse { BackupResult.Error(it.message ?: "Export failed", it) }

    /** Reads a backup payload from a user-chosen SAF [Uri]. */
    fun readFromUri(context: Context, uri: Uri): BackupResult<String> = runCatching {
        val input = context.contentResolver.openInputStream(uri)
            ?: return BackupResult.Error("Unable to open backup URI for reading")
        val text = input.use { it.readBytes().toString(Charsets.UTF_8) }
        BackupResult.Success(text)
    }.getOrElse { BackupResult.Error(it.message ?: "Read failed", it) }

    /** Validates, optionally decrypts, and builds an [ImportPreview] without modifying any device state. */
    fun inspectBackup(
        raw: String,
        password: CharArray?,
        existingEventIds: Set<String>,
        currentProfileId: String,
    ): BackupResult<ImportPreview> {
        val rootObj = runCatching { JSONObject(raw) }.getOrNull()
            ?: return BackupResult.CorruptArchive("File is not valid JSON")

        val plainRaw = if (rootObj.optString("format") == ENCRYPTED_FORMAT) {
            if (password == null || password.isEmpty()) return BackupResult.PasswordRequired
            when (val dec = decryptArchive(raw, password)) {
                is BackupResult.Success -> dec.value
                is BackupResult.WrongPassword -> return BackupResult.WrongPassword
                is BackupResult.CorruptArchive -> return dec
                is BackupResult.PasswordRequired -> return dec
                is BackupResult.Error -> return dec
            }
        } else {
            raw
        }

        val archive = parseArchive(plainRaw)
            ?: return BackupResult.CorruptArchive("Unrecognized or damaged Orpheus backup archive")

        val uniqueIncoming = archive.listeningEvents.distinctBy { it.eventId }
        val newEvents = uniqueIncoming.count { it.eventId !in existingEventIds }
        val dupEvents = uniqueIncoming.size - newEvents
        val years = uniqueIncoming.mapNotNull { it.localDate.take(4).toIntOrNull() }.distinct().sortedDescending()
        val mismatch = !archive.isLegacySettingsOnly &&
            archive.profileId.isNotBlank() &&
            currentProfileId.isNotBlank() &&
            archive.profileId != currentProfileId

        val replaced = buildList {
            add("Настройки воспроизведения и отображения")
            add("Качество загрузок и язык")
            if (archive.pinnedShelves.isNotEmpty()) add("Мои категории (${archive.pinnedShelves.size})")
            if (archive.hiddenThemes.isNotEmpty()) add("Скрытые темы (${archive.hiddenThemes.size})")
            if (archive.hiddenSongs.isNotEmpty()) add("Скрытые треки (${archive.hiddenSongs.size})")
            if (!archive.djSignalsJson.isNullOrBlank()) add("Предпочтения ИИ DJ")
        }

        val warning = if (archive.isLegacySettingsOnly) {
            "Старый формат копии (схема v${archive.schemaVersion}): содержит только настройки, без истории прослушиваний, категорий и сигналов ИИ DJ."
        } else null

        return BackupResult.Success(
            ImportPreview(
                schemaVersion = archive.schemaVersion,
                appVersion = archive.appVersion,
                exportedAtMs = archive.exportedAtMs.takeIf { it > 0L },
                sourceProfileId = archive.profileId.ifBlank { null },
                profileMismatch = mismatch,
                yearsCovered = years,
                totalEventsInArchive = uniqueIncoming.size,
                newEventsCount = newEvents,
                duplicateEventsCount = dupEvents,
                replacedSettingsSummary = replaced,
                includesPinnedShelves = archive.pinnedShelves.isNotEmpty(),
                includesHiddenThemes = archive.hiddenThemes.isNotEmpty(),
                includesDjSignals = !archive.djSignalsJson.isNullOrBlank(),
                isLegacySettingsOnly = archive.isLegacySettingsOnly,
                partialWarning = warning,
                archive = archive.copy(listeningEvents = uniqueIncoming),
            ),
        )
    }

    /**
     * Atomically applies [preview] into [storage] with idempotent `eventId` deduplication and
     * full staged rollback if any write step fails.
     */
    fun restoreFromPreview(
        preview: ImportPreview,
        storage: BackupStorageAdapter,
    ): BackupResult<Int> = storage.withRestoreLock { restoreFromPreviewLocked(preview, storage) }

    private fun restoreFromPreviewLocked(
        preview: ImportPreview,
        storage: BackupStorageAdapter,
    ): BackupResult<Int> {
        val rollbackSettings = storage.readSettings()
        val rollbackSettingsState = storage.captureSettingsRollbackState()
        val rollbackShelves = storage.readPinnedShelves()
        val rollbackThemes = storage.readHiddenThemes()
        val rollbackSongs = storage.readHiddenSongs()
        val rollbackEvents = storage.readListeningEvents()
        val rollbackDj = storage.readDjSignalsJson()

        val archive = preview.archive
        return try {
            storage.writeSettings(archive.settings)
            if (!archive.isLegacySettingsOnly) {
                storage.writePinnedShelves(archive.pinnedShelves)
                storage.writeHiddenThemes(archive.hiddenThemes)
                storage.writeHiddenSongs(archive.hiddenSongs)

                // Idempotent merge by eventId: existing events preserved, only unseen eventIds appended
                val existingIds = rollbackEvents.map { it.eventId }.toHashSet()
                val targetProfile = storage.currentProfileId()
                val newEvents = archive.listeningEvents
                    .filter { it.eventId.isNotBlank() && existingIds.add(it.eventId) }
                    .map { it.copy(profileId = targetProfile) }
                storage.writeListeningEvents(rollbackEvents + newEvents)

                // A full backup without taste data represents an empty DJ profile.
                storage.writeDjSignalsJson(sanitizeDjSignalsJson(archive.djSignalsJson))
                BackupResult.Success(newEvents.size)
            } else {
                BackupResult.Success(0)
            }
        } catch (t: Throwable) {
            // Roll back EVERY modified store to its pre-restore snapshot, reporting any failed rollback write.
            val rollbackFailed = listOf(
                runCatching { storage.rollbackSettings(rollbackSettings, rollbackSettingsState) },
                runCatching { storage.writePinnedShelves(rollbackShelves) },
                runCatching { storage.writeHiddenThemes(rollbackThemes) },
                runCatching { storage.writeHiddenSongs(rollbackSongs) },
                runCatching { storage.writeListeningEvents(rollbackEvents) },
                runCatching { storage.writeDjSignalsJson(rollbackDj) },
            ).any { it.isFailure }
            if (rollbackFailed) {
                BackupResult.Error("Ошибка восстановления, откат неполный: ${t.message}", t)
            } else {
                BackupResult.Error("Восстановление не удалось, изменение отменено, данные восстановлены: ${t.message}", t)
            }
        }
    }

    private fun parseArchive(raw: String): OrpheusBackupArchive? = runCatching {
        val root = JSONObject(raw)
        if (root.optString("app") != "Orpheus" && !root.has("settings") && !root.has("downloadQuality")) {
            return@runCatching null
        }
        val settings = fromJson(raw) ?: return@runCatching null
        val isV2 = root.optString("format") == ARCHIVE_FORMAT || root.has("listeningEvents") || root.has("pinnedShelves") ||
            root.has("hiddenThemes") || root.has("hiddenSongs")
        if (!isV2) {
            val legacySchema = root.optInt("schemaVersion", 1)
            if (legacySchema > CURRENT_SCHEMA_VERSION) return@runCatching null
            return@runCatching OrpheusBackupArchive(
                schemaVersion = legacySchema,
                appVersion = settings.version,
                exportedAtMs = root.optLong("exportedAtMs", 0L),
                profileId = "",
                settings = settings,
                isLegacySettingsOnly = true,
            )
        }
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion != CURRENT_SCHEMA_VERSION || root.optJSONObject("settings") == null) return@runCatching null
        val shelvesArr = root.optJSONArray("pinnedShelves") ?: return@runCatching null
        val themesArr = root.optJSONArray("hiddenThemes") ?: return@runCatching null
        val songsArr = root.optJSONArray("hiddenSongs") ?: return@runCatching null
        val eventsArr = root.optJSONArray("listeningEvents") ?: return@runCatching null
        val shelves = HubFeedStore.parse(shelvesArr.toString())
        val themes = (0 until themesArr.length()).mapNotNull { themesArr.optString(it).takeIf { s -> s.isNotBlank() } }
        val songs = (0 until songsArr.length()).mapNotNull { idx ->
            val o = songsArr.optJSONObject(idx) ?: return@mapNotNull null
            val id = o.optString("id").ifBlank { return@mapNotNull null }
            HiddenSong(id, o.optString("title"), o.optString("singer"), o.optString("cover"))
        }
        val events = (0 until eventsArr.length()).mapNotNull { idx ->
            eventsArr.optJSONObject(idx)?.let { ListeningEvent.fromJson(it) }
        }
        if (shelves.size != shelvesArr.length() || themes.size != themesArr.length() ||
            songs.size != songsArr.length() || events.size != eventsArr.length()
        ) return@runCatching null
        val djSignals = root.optJSONObject("djSignals")?.let { sanitizeDjSignalsJson(it.toString()) }

        OrpheusBackupArchive(
            schemaVersion = schemaVersion,
            appVersion = root.optString("appVersion", settings.version),
            exportedAtMs = root.optLong("exportedAtMs", 0L),
            profileId = root.optString("profileId", ""),
            settings = settings,
            pinnedShelves = shelves,
            hiddenThemes = themes,
            hiddenSongs = songs,
            listeningEvents = events,
            djSignalsJson = djSignals,
            isLegacySettingsOnly = false,
        )
    }.getOrNull()

    /** Legacy share-sheet export retained for backwards compatibility with existing SettingsScreen callers. */
    fun exportAndShare(context: Context): Boolean = runCatching {
        val outDir = File(context.cacheDir, "backups").apply { mkdirs() }
        val file = File(outDir, "orpheus-settings-backup.json")
        file.writeText(exportToString(AndroidBackupStorageAdapter(context)), Charsets.UTF_8)

        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_SUBJECT, "Orpheus backup")
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}
