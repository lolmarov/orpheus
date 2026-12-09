package com.music.spotui.data.api

import android.util.Log
import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiConfigStore
import com.music.spotui.ai.LlmClient
import com.music.spotui.data.DataSaver
import com.music.spotui.di.Graph
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Translates lyric lines with a 3-tier pipeline:
 * 1. Human translations (LyricsTranslate, Genius Translations, Amalgama-lab) when strictly 1:1 aligned;
 * 2. Contextual single-shot AI translation via [AiConfigStore] + [LlmClient];
 * 3. Machine fallback chain: Google Translate (POST) -> Google Mirror (clients5) -> Yandex -> Bing -> MyMemory;
 * backed by a disk cache in `cacheDir/lyrics_tr_v2/`.
 */
object LyricTranslate {
    private const val TAG = "LyricTranslate"
    private const val COOLDOWN_MS = 60_000L
    private const val BING_TOKEN_TTL_MS = 8 * 60_000L
    private const val CACHE_DIR_NAME = "lyrics_tr_v2"
    private const val CACHE_MAX_FILES = 300
    private const val CACHE_MAX_AGE_MS = 30L * 24 * 3_600_000L
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    enum class TranslationTier {
        SOURCE,
        HUMAN,
        AI,
        MACHINE,
    }

    data class Result(
        val lines: List<String>,
        val sourceLanguage: String?,
        val provider: String? = null,
        val tier: TranslationTier = TranslationTier.MACHINE,
    )

    internal data class ChunkResponse(
        val text: String,
        val sourceLanguage: String?,
        val rateLimitedOrBlocked: Boolean = false,
    )

    internal interface Provider {
        val name: String
        val maxChunkChars: Int
        val maxChunkLines: Int
        fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt
    }

    internal sealed interface ChunkAttempt {
        data class Success(val text: String, val sourceLanguage: String?) : ChunkAttempt
        data class Failure(val cooldown: Boolean = true, val reason: String = "") : ChunkAttempt
    }

    private val cooldowns = ConcurrentHashMap<String, Long>()
    private val bingLock = Any()

    @Volatile
    private var cachedBingAuth: BingAuth? = null

    private data class BingAuth(
        val ig: String,
        val key: String,
        val token: String,
        val fetchedAtMs: Long,
    )

    fun detectLanguage(lines: List<String>, targetLang: String): String? {
        val sample = lines.asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && it != "♪" }
            .take(3)
            .toList()
        if (sample.isEmpty()) return null
        return translateLinesWithProviders(
            lines = sample,
            targetLang = targetLang,
            providers = defaultProviders,
            cooldowns = cooldowns,
        )?.sourceLanguage
    }

    fun translateLines(lines: List<String>, targetLang: String): Result? =
        translateLinesWithProviders(
            lines = lines,
            targetLang = targetLang,
            providers = defaultProviders,
            cooldowns = cooldowns,
        )

    /**
     * Full 3-tier lyrics translation with disk caching in `cacheDir/lyrics_tr_v2/`:
     * 1. Human translation ([HumanLyricsTranslate]) if [humanEnabled] and strictly 1:1 aligned;
     * 2. Contextual AI translation via [LlmClient] if [aiEnabled] and [aiConfig] is configured;
     * 3. Machine fallback ([translateLines]).
     */
    suspend fun translateTrackLyrics(
        lines: List<String>,
        targetLang: String,
        title: String = "",
        artist: String = "",
        humanEnabled: Boolean = true,
        aiEnabled: Boolean = true,
        aiConfig: AiConfig? = null,
        llmClient: LlmClient = LlmClient.shared,
        cacheDir: File? = defaultCacheDir(),
        humanTranslator: suspend (List<String>, String, String, String) -> HumanLyricsTranslate.HumanResult? = { l, t, a, lang ->
            HumanLyricsTranslate.translate(l, t, a, lang)
        },
        machineTranslator: (List<String>, String) -> Result? = { l, lang -> translateLines(l, lang) },
    ): Result? {
        if (lines.isEmpty()) return Result(emptyList(), null, null, TranslationTier.MACHINE)
        val hasPayload = lines.any { val t = it.trim(); t.isNotEmpty() && t != "♪" }
        if (!hasPayload) return Result(lines.map { "" }, null, null, TranslationTier.MACHINE)

        val resolvedAi = aiConfig ?: currentAiConfigSafe()
        val useAi = aiEnabled && resolvedAi != null && resolvedAi.isConfigured
        val cacheKey = buildTrackCacheKey(
            targetLang = targetLang,
            title = title,
            artist = artist,
            lines = lines,
            humanEnabled = humanEnabled,
            useAi = useAi,
            aiModelId = resolvedAi?.modelId,
        )
        readTrackCache(cacheDir, cacheKey, lines.size)?.let { cached ->
            logInfo("cache hit (${cached.tier}) for '$title'")
            return cached
        }

        val result: Result? = withContext(Dispatchers.IO) {
            if (humanEnabled && title.isNotBlank()) {
                val human = runCatching { humanTranslator(lines, title, artist, targetLang) }.getOrNull()
                if (human != null && human.lines.size == lines.size) {
                    return@withContext Result(
                        lines = human.lines,
                        sourceLanguage = human.sourceLanguage,
                        provider = human.provider,
                        tier = TranslationTier.HUMAN,
                    )
                }
            }

            if (useAi) {
                val aiResult = translateWithAi(
                    lines = lines,
                    targetLang = targetLang,
                    title = title,
                    artist = artist,
                    config = resolvedAi,
                    llmClient = llmClient,
                )
                if (aiResult != null) return@withContext aiResult
            }

            machineTranslator(lines, targetLang)
        }

        if (result != null && result.lines.size == lines.size) {
            writeTrackCache(cacheDir, cacheKey, result)
        }
        return result
    }

    /** Returns a cached translation from `lyrics_tr_v2/` if present, without touching the network. */
    fun readCachedTrackTranslation(
        lines: List<String>,
        targetLang: String,
        title: String = "",
        artist: String = "",
        humanEnabled: Boolean = true,
        aiEnabled: Boolean = true,
        aiConfig: AiConfig? = null,
        cacheDir: File? = defaultCacheDir(),
    ): Result? {
        if (lines.isEmpty()) return null
        val resolvedAi = aiConfig ?: currentAiConfigSafe()
        val useAi = aiEnabled && resolvedAi != null && resolvedAi.isConfigured
        val cacheKey = buildTrackCacheKey(
            targetLang = targetLang,
            title = title,
            artist = artist,
            lines = lines,
            humanEnabled = humanEnabled,
            useAi = useAi,
            aiModelId = resolvedAi?.modelId,
        )
        return readTrackCache(cacheDir, cacheKey, lines.size)
    }

    // ── Contextual AI Translation (LlmClient) ────────────────────────────────────────────────

    internal suspend fun translateWithAi(
        lines: List<String>,
        targetLang: String,
        title: String,
        artist: String,
        config: AiConfig,
        llmClient: LlmClient = LlmClient.shared,
    ): Result? {
        if (!config.isConfigured) return null
        if (runCatching { DataSaver.check() }.isFailure) return null

        val idx = ArrayList<Int>()
        val payload = ArrayList<String>()
        lines.forEachIndexed { i, line ->
            val t = line.trim()
            if (t.isNotEmpty() && t != "♪") {
                idx.add(i)
                payload.add(t)
            }
        }
        if (payload.isEmpty()) return Result(lines.map { "" }, null, config.modelId, TranslationTier.AI)

        val systemPrompt = buildAiSystemPrompt(targetLang)
        val userPrompt = buildAiUserPrompt(payload, targetLang, title, artist)
        val rawJson = llmClient.chatCompletionJson(config, systemPrompt, userPrompt).getOrElse { err ->
            logWarn("AI translation failed (${err.message}); falling back to machine")
            return null
        }
        val parsed = parseAiTranslationResponse(rawJson, payload.size)
        if (parsed == null) {
            logWarn("AI translation line-count or JSON mismatch (expected ${payload.size}); falling back")
            return null
        }

        val out = MutableList(lines.size) { "" }
        idx.forEachIndexed { j, lineIdx ->
            out[lineIdx] = parsed.lines[j]
        }
        logInfo("translated ${payload.size} lines via AI (${config.modelId})")
        return Result(
            lines = out,
            sourceLanguage = parsed.sourceLanguage,
            provider = config.modelId,
            tier = TranslationTier.AI,
        )
    }

    internal fun buildAiSystemPrompt(targetLang: String): String {
        val lang = translatorTag(targetLang)
        val extraRussianHint = if (lang == "ru") {
            " For Russian, use natural informal \"ты\" (singular you) rather than formal \"вы\" unless the song explicitly addresses a group."
        } else {
            ""
        }
        return "You are a literary song lyrics translator. Translate the song lyrics into language '$lang', " +
            "preserving emotional tone, context, metaphors, slang, and natural phrasing.$extraRussianHint " +
            "Translate strictly line-by-line 1:1: never merge, split, omit, reorder, or add lines, and do not add commentary. " +
            "Return ONLY a valid JSON object: {\"sourceLanguage\":\"<iso-639-1>\",\"lines\":[\"<translated line 0>\", ...]} " +
            "where \"lines\" has the exact same length as the input."
    }

    internal fun buildAiUserPrompt(
        payload: List<String>,
        targetLang: String,
        title: String,
        artist: String,
    ): String = JSONObject().apply {
        if (title.isNotBlank()) put("title", title)
        if (artist.isNotBlank()) put("artist", artist)
        put("targetLanguage", translatorTag(targetLang))
        put("expectedCount", payload.size)
        put(
            "lines",
            JSONArray().also { arr ->
                payload.forEachIndexed { i, text ->
                    arr.put(JSONObject().put("i", i).put("text", text))
                }
            },
        )
    }.toString()

    internal data class AiParsed(val lines: List<String>, val sourceLanguage: String?)

    internal fun parseAiTranslationResponse(rawJson: String, expectedCount: Int): AiParsed? = runCatching {
        val root = JSONObject(rawJson)
        val arr = root.optJSONArray("lines") ?: root.optJSONArray("translations") ?: return null
        if (arr.length() != expectedCount) return null
        val translated = ArrayList<String>(expectedCount)
        for (i in 0 until arr.length()) {
            val item = arr.opt(i)
            val text = when (item) {
                is JSONObject -> item.optString("text", item.optString("translation", ""))
                else -> arr.optString(i, "")
            }.trim()
            if (text.isEmpty()) return null
            translated.add(text)
        }
        val src = root.optString("sourceLanguage").takeIf { it.isNotBlank() && it != "null" }
        AiParsed(translated, src)
    }.getOrNull()

    // ── Disk cache (`cacheDir/lyrics_tr_v2/`) ────────────────────────────────────────────────

    @Volatile
    private var cacheWrites = 0

    private fun defaultCacheDir(): File? =
        if (Graph.isInitialized) runCatching { Graph.app.cacheDir }.getOrNull() else null

    private fun currentAiConfigSafe(): AiConfig? =
        if (Graph.isInitialized) runCatching { AiConfigStore.current() }.getOrNull() else null

    internal fun buildTrackCacheKey(
        targetLang: String,
        title: String,
        artist: String,
        lines: List<String>,
        humanEnabled: Boolean,
        useAi: Boolean,
        aiModelId: String?,
    ): String {
        val normTitle = title.trim().lowercase()
        val normArtist = artist.trim().lowercase()
        val normLang = translatorTag(targetLang)
        val mode = "h=${if (humanEnabled) 1 else 0}|a=${if (useAi) aiModelId.orEmpty().trim() else "off"}"
        return "$normLang|$mode|$normTitle|$normArtist\n${lines.joinToString("\n")}"
    }

    private fun cacheFile(baseCacheDir: File, cacheKey: String): File {
        val dir = File(baseCacheDir, CACHE_DIR_NAME).apply { mkdirs() }
        val sha = MessageDigest.getInstance("SHA-256").digest(cacheKey.toByteArray(Charsets.UTF_8))
        val hex = sha.joinToString("") { "%02x".format(it) }
        return File(dir, "$hex.json")
    }

    internal fun readTrackCache(
        baseCacheDir: File?,
        cacheKey: String,
        expectedLineCount: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Result? {
        if (baseCacheDir == null) return null
        return runCatching {
            val file = cacheFile(baseCacheDir, cacheKey)
            if (!file.exists()) return null
            val obj = JSONObject(file.readText(Charsets.UTF_8))
            if (obj.optString("key") != cacheKey) return null
            val writtenAt = obj.optLong("at", 0L)
            if (nowMs - writtenAt > CACHE_MAX_AGE_MS) {
                file.delete()
                return null
            }
            val arr = obj.optJSONArray("lines") ?: return null
            if (arr.length() != expectedLineCount) return null
            val lines = List(arr.length()) { i -> arr.optString(i, "") }
            val tier = runCatching {
                TranslationTier.valueOf(obj.optString("tier", TranslationTier.MACHINE.name))
            }.getOrDefault(TranslationTier.MACHINE)
            val provider = obj.optString("provider").takeIf { it.isNotBlank() && it != "null" }
            val src = obj.optString("sourceLanguage").takeIf { it.isNotBlank() && it != "null" }
            file.setLastModified(nowMs)
            Result(lines = lines, sourceLanguage = src, provider = provider, tier = tier)
        }.getOrNull()
    }

    internal fun writeTrackCache(
        baseCacheDir: File?,
        cacheKey: String,
        result: Result,
        nowMs: Long = System.currentTimeMillis(),
    ) {
        if (baseCacheDir == null) return
        runCatching {
            val file = cacheFile(baseCacheDir, cacheKey)
            val obj = JSONObject()
                .put("key", cacheKey)
                .put("at", nowMs)
                .put("tier", result.tier.name)
                .put("provider", result.provider ?: JSONObject.NULL)
                .put("sourceLanguage", result.sourceLanguage ?: JSONObject.NULL)
                .put("lines", JSONArray(result.lines))
            com.music.spotui.data.writeTextSafely(file, obj.toString(), sync = false)
            if (++cacheWrites % 20 == 0) {
                File(baseCacheDir, CACHE_DIR_NAME)
                    .listFiles { f -> f.name.endsWith(".json") }
                    ?.sortedByDescending { it.lastModified() }
                    ?.drop(CACHE_MAX_FILES)
                    ?.forEach { it.delete() }
            }
        }
    }

    /**
     * The target as the translator names it: the app's languages carry regions ("pt-BR", "fr-CA",
     * "zh-TW") it mostly does not take; only Chinese and Portuguese keep theirs.
     */
    internal fun translatorTag(tag: String): String {
        val t = tag.replace('_', '-')
        val lang = t.substringBefore('-').lowercase()
        val region = t.substringAfter('-', "").uppercase()
        return when (lang) {
            "zh" -> if (region == "TW" || region == "HK" || region == "HANT") "zh-TW" else "zh-CN"
            "pt" -> if (region == "PT") "pt-PT" else "pt"
            "in" -> "id"
            "iw" -> "he"
            else -> lang.ifBlank { "en" }
        }
    }

    internal fun yandexTag(tag: String): String {
        val base = translatorTag(tag)
        return when {
            base.startsWith("zh", ignoreCase = true) -> "zh"
            base.startsWith("pt", ignoreCase = true) -> "pt"
            else -> base.substringBefore('-').lowercase().ifBlank { "en" }
        }
    }

    internal fun bingTag(tag: String): String {
        val t = tag.replace('_', '-')
        val lang = t.substringBefore('-').lowercase()
        val region = t.substringAfter('-', "").uppercase()
        return when (lang) {
            "zh" -> if (region == "TW" || region == "HK" || region == "HANT") "zh-Hant" else "zh-Hans"
            "pt" -> if (region == "PT") "pt-pt" else "pt"
            "in" -> "id"
            "iw" -> "he"
            else -> lang.ifBlank { "en" }
        }
    }

    internal fun myMemoryTag(tag: String): String {
        val t = tag.replace('_', '-')
        val lang = t.substringBefore('-').lowercase()
        val region = t.substringAfter('-', "").uppercase()
        return when (lang) {
            "zh" -> if (region == "TW" || region == "HK" || region == "HANT") "zh-TW" else "zh-CN"
            "pt" -> if (region == "PT") "pt-PT" else "pt-BR"
            "in" -> "id"
            "iw" -> "he"
            else -> lang.ifBlank { "en" }
        }
    }

    internal fun chunkLines(lines: List<String>, maxChars: Int, maxLines: Int): List<List<String>> {
        if (lines.isEmpty()) return emptyList()
        val safeMaxChars = maxChars.coerceAtLeast(1)
        val safeMaxLines = maxLines.coerceAtLeast(1)
        val out = ArrayList<List<String>>()
        var current = ArrayList<String>()
        var chars = 0
        for (line in lines) {
            val addedChars = line.length + if (current.isEmpty()) 0 else 1
            if (current.isNotEmpty() && (current.size >= safeMaxLines || chars + addedChars > safeMaxChars)) {
                out.add(current)
                current = ArrayList()
                chars = 0
            }
            current.add(line)
            chars += line.length + if (current.size == 1) 0 else 1
        }
        if (current.isNotEmpty()) out.add(current)
        return out
    }

    internal fun translateLinesWithProviders(
        lines: List<String>,
        targetLang: String,
        providers: List<Provider>,
        cooldowns: MutableMap<String, Long> = ConcurrentHashMap(),
        nowMs: () -> Long = System::currentTimeMillis,
    ): Result? {
        if (lines.isEmpty()) return Result(emptyList(), null, null)

        val idx = ArrayList<Int>()
        val payload = ArrayList<String>()
        lines.forEachIndexed { i, line ->
            val t = line.trim()
            if (t.isNotEmpty() && t != "♪") {
                idx.add(i)
                payload.add(t)
            }
        }
        if (payload.isEmpty()) return Result(lines.map { "" }, null, null)
        if (providers.isEmpty()) return null

        val maxChunkChars = providers.maxOf { it.maxChunkChars }
        val maxChunkLines = providers.maxOf { it.maxChunkLines }
        val topChunks = chunkLines(payload, maxChunkChars, maxChunkLines)
        val translatedPayload = ArrayList<String>(payload.size)
        val usedProviders = LinkedHashSet<String>()
        var detectedLang: String? = null

        for (chunk in topChunks) {
            val chunkRes = translateChunkAcrossProviders(chunk, targetLang, providers, cooldowns, nowMs)
                ?: return null
            translatedPayload.addAll(chunkRes.lines)
            if (detectedLang == null && !chunkRes.sourceLanguage.isNullOrBlank()) {
                detectedLang = chunkRes.sourceLanguage
            }
            chunkRes.provider?.let(usedProviders::add)
        }

        val out = MutableList(lines.size) { "" }
        idx.forEachIndexed { j, lineIdx ->
            out[lineIdx] = translatedPayload.getOrElse(j) { payload[j] }.trim()
        }
        val providerLabel = usedProviders.takeIf { it.isNotEmpty() }?.joinToString(" + ")
        return Result(out, detectedLang, providerLabel)
    }

    private data class ChunkResult(
        val lines: List<String>,
        val sourceLanguage: String?,
        val provider: String?,
    )

    private fun translateChunkAcrossProviders(
        chunk: List<String>,
        targetLang: String,
        providers: List<Provider>,
        cooldowns: MutableMap<String, Long>,
        nowMs: () -> Long,
    ): ChunkResult? {
        val now = nowMs()
        val active = providers.filter { (cooldowns[it.name] ?: 0L) <= now }
        val ordered = if (active.isNotEmpty()) active else providers
        var fallbackMisaligned: ChunkResult? = null

        for (provider in ordered) {
            val subChunks = chunkLines(chunk, provider.maxChunkChars, provider.maxChunkLines)
            val collected = ArrayList<String>(chunk.size)
            var providerSrc: String? = null
            var failed = false
            var hadMisalignedSub = false

            for (sub in subChunks) {
                val attempt = try {
                    provider.translateChunk(sub, targetLang)
                } catch (t: Throwable) {
                    logWarn("${provider.name} threw: ${t.message}", t)
                    ChunkAttempt.Failure(cooldown = true, reason = t.javaClass.simpleName)
                }
                when (attempt) {
                    is ChunkAttempt.Failure -> {
                        if (attempt.cooldown) {
                            cooldowns[provider.name] = nowMs() + COOLDOWN_MS
                        }
                        if (attempt.reason.isNotBlank()) {
                            logInfo("${provider.name} failed (${attempt.reason}), trying fallback")
                        }
                        failed = true
                        break
                    }
                    is ChunkAttempt.Success -> {
                        val split = splitTranslatedLines(attempt.text, sub.size)
                        if (split.exactMatch) {
                            collected.addAll(split.lines)
                        } else {
                            hadMisalignedSub = true
                            collected.addAll(
                                sub.indices.map { j -> split.lines.getOrElse(j) { sub[j] }.trim() },
                            )
                        }
                        if (providerSrc == null && !attempt.sourceLanguage.isNullOrBlank()) {
                            providerSrc = attempt.sourceLanguage
                        }
                    }
                }
            }

            if (failed) continue
            val candidate = ChunkResult(collected, providerSrc, provider.name)
            if (!hadMisalignedSub && collected.size == chunk.size) {
                logInfo("translated ${chunk.size} lines via ${provider.name} (src=${providerSrc ?: "?"})")
                return candidate
            }
            if (fallbackMisaligned == null) {
                logInfo("${provider.name} line-count mismatch, keeping as last resort and trying next provider")
                fallbackMisaligned = candidate
            }
        }
        return fallbackMisaligned
    }

    internal data class SplitLines(val lines: List<String>, val exactMatch: Boolean)

    internal fun splitTranslatedLines(text: String, expectedCount: Int): SplitLines {
        val raw = text.replace("\r\n", "\n").replace('\r', '\n')
        val list = raw.split('\n').toMutableList()
        while (list.size > expectedCount && list.lastOrNull()?.isBlank() == true) {
            list.removeAt(list.lastIndex)
        }
        while (list.size > expectedCount && list.firstOrNull()?.isBlank() == true) {
            list.removeAt(0)
        }
        val cleaned = list.map { it.trim() }
        return SplitLines(cleaned, cleaned.size == expectedCount)
    }

    // ── Concrete providers ───────────────────────────────────────────────────────────────────

    private val googleGtxProvider = object : Provider {
        override val name = "Google Translate"
        override val maxChunkChars = 3500
        override val maxChunkLines = 90

        override fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt {
            val tl = URLEncoder.encode(translatorTag(targetLang), "UTF-8")
            val body = "q=" + URLEncoder.encode(lines.joinToString("\n"), "UTF-8")
            val res = httpPostForm(
                url = "https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=$tl&dt=t",
                formBody = body,
                timeoutMs = 10_000,
            )
            if (res.code !in 200..299) {
                return ChunkAttempt.Failure(cooldown = res.code in COOLDOWN_HTTP || res.code == 0, reason = "http ${res.code}")
            }
            val parsed = parseGoogleSingle(res.body)
                ?: return ChunkAttempt.Failure(cooldown = false, reason = "bad json")
            return ChunkAttempt.Success(parsed.text, parsed.sourceLanguage)
        }
    }

    private val googleClients5Provider = object : Provider {
        override val name = "Google Mirror"
        override val maxChunkChars = 3500
        override val maxChunkLines = 90

        override fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt {
            val tl = URLEncoder.encode(translatorTag(targetLang), "UTF-8")
            val body = "q=" + URLEncoder.encode(lines.joinToString("\n"), "UTF-8")
            val res = httpPostForm(
                url = "https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=$tl",
                formBody = body,
                timeoutMs = 10_000,
            )
            if (res.code !in 200..299) {
                return ChunkAttempt.Failure(cooldown = res.code in COOLDOWN_HTTP || res.code == 0, reason = "http ${res.code}")
            }
            val parsed = parseGoogleClients5(res.body)
                ?: return ChunkAttempt.Failure(cooldown = false, reason = "bad json")
            return ChunkAttempt.Success(parsed.text, parsed.sourceLanguage)
        }
    }

    private val yandexProvider = object : Provider {
        override val name = "Yandex Translate"
        override val maxChunkChars = 3500
        override val maxChunkLines = 90

        override fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt {
            val lang = URLEncoder.encode(yandexTag(targetLang), "UTF-8")
            val body = "text=" + URLEncoder.encode(lines.joinToString("\n"), "UTF-8")
            val res = httpPostForm(
                url = "https://translate.yandex.net/api/v1/tr.json/translate?srv=browser_video_translation&lang=$lang",
                formBody = body,
                timeoutMs = 10_000,
            )
            if (res.code !in 200..299) {
                return ChunkAttempt.Failure(cooldown = res.code in COOLDOWN_HTTP || res.code == 0, reason = "http ${res.code}")
            }
            val parsed = parseYandex(res.body)
                ?: return ChunkAttempt.Failure(cooldown = false, reason = "bad json")
            return ChunkAttempt.Success(parsed.text, parsed.sourceLanguage)
        }
    }

    private val bingProvider = object : Provider {
        override val name = "Bing Translator"
        override val maxChunkChars = 3200
        override val maxChunkLines = 80

        override fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt {
            val text = lines.joinToString("\n")
            val to = bingTag(targetLang)
            for (attempt in 0..1) {
                val auth = ensureBingAuth(forceRefresh = attempt == 1)
                    ?: return ChunkAttempt.Failure(cooldown = true, reason = "auth unavailable")
                val body = buildString {
                    append("fromLang=auto-detect")
                    append("&text=").append(URLEncoder.encode(text, "UTF-8"))
                    append("&to=").append(URLEncoder.encode(to, "UTF-8"))
                    append("&token=").append(URLEncoder.encode(auth.token, "UTF-8"))
                    append("&key=").append(URLEncoder.encode(auth.key, "UTF-8"))
                }
                val res = httpPostForm(
                    url = "https://www.bing.com/ttranslatev3?isVertical=1&IG=${URLEncoder.encode(auth.ig, "UTF-8")}&IID=translator.5028.1",
                    formBody = body,
                    timeoutMs = 10_000,
                    extraHeaders = mapOf("Referer" to "https://www.bing.com/translator"),
                )
                if (res.code == 401 || res.code == 403 || res.body.contains("ShowCaptcha", ignoreCase = true)) {
                    cachedBingAuth = null
                    if (attempt == 0) continue
                    return ChunkAttempt.Failure(cooldown = true, reason = "http ${res.code}")
                }
                if (res.code !in 200..299) {
                    return ChunkAttempt.Failure(cooldown = res.code in COOLDOWN_HTTP || res.code == 0, reason = "http ${res.code}")
                }
                val parsed = parseBing(res.body)
                if (parsed != null) {
                    return ChunkAttempt.Success(parsed.text, parsed.sourceLanguage)
                }
                cachedBingAuth = null
            }
            return ChunkAttempt.Failure(cooldown = false, reason = "bad json")
        }
    }

    private val myMemoryProvider = object : Provider {
        override val name = "MyMemory"
        override val maxChunkChars = 340
        override val maxChunkLines = 8

        override fun translateChunk(lines: List<String>, targetLang: String): ChunkAttempt {
            val q = URLEncoder.encode(lines.joinToString("\n"), "UTF-8")
            val tl = URLEncoder.encode(myMemoryTag(targetLang), "UTF-8")
            val res = httpGet(
                url = "https://api.mymemory.translated.net/get?q=$q&langpair=Autodetect|$tl",
                timeoutMs = 10_000,
            )
            if (res.code !in 200..299) {
                return ChunkAttempt.Failure(cooldown = res.code in COOLDOWN_HTTP || res.code == 0, reason = "http ${res.code}")
            }
            val parsed = parseMyMemory(res.body)
                ?: return ChunkAttempt.Failure(cooldown = true, reason = "bad/quota json")
            return ChunkAttempt.Success(parsed.text, parsed.sourceLanguage)
        }
    }

    private val defaultProviders: List<Provider> = listOf(
        googleGtxProvider,
        googleClients5Provider,
        yandexProvider,
        bingProvider,
        myMemoryProvider,
    )

    // ── Parsers (pure & unit-tested) ─────────────────────────────────────────────────────────

    internal fun parseGoogleSingle(body: String): ChunkResponse? = runCatching {
        val root = JSONArray(body)
        val chunks = root.optJSONArray(0) ?: return null
        val translated = buildString {
            for (i in 0 until chunks.length()) {
                val piece = chunks.optJSONArray(i)?.optString(0) ?: continue
                append(piece)
            }
        }.ifBlank { return null }
        val src = root.optString(2).ifBlank { null }
        ChunkResponse(translated, src)
    }.getOrNull()

    internal fun parseGoogleClients5(body: String): ChunkResponse? = runCatching {
        val root = JSONArray(body)
        if (root.length() == 0) return null
        val first = root.opt(0)
        when (first) {
            is JSONArray -> {
                val sb = StringBuilder()
                var src: String? = null
                for (i in 0 until root.length()) {
                    val item = root.optJSONArray(i) ?: continue
                    val piece = item.optString(0)
                    if (piece.isNotBlank()) sb.append(piece)
                    if (src == null) src = item.optString(1).ifBlank { null }
                }
                val text = sb.toString().ifBlank { return null }
                ChunkResponse(text, src)
            }
            is String -> {
                val sb = StringBuilder()
                for (i in 0 until root.length()) {
                    val piece = root.optString(i)
                    if (piece.isNotBlank()) sb.append(piece)
                }
                val text = sb.toString().ifBlank { return null }
                ChunkResponse(text, null)
            }
            else -> null
        }
    }.getOrNull()

    internal fun parseYandex(body: String): ChunkResponse? = runCatching {
        val root = JSONObject(body)
        if (root.optInt("code", -1) != 200) return null
        val arr = root.optJSONArray("text") ?: return null
        val text = buildString {
            for (i in 0 until arr.length()) {
                val s = arr.optString(i)
                if (s.isNotEmpty()) {
                    if (isNotEmpty()) append('\n')
                    append(s)
                }
            }
        }.ifBlank { return null }
        val pair = root.optString("lang")
        val src = pair.substringBefore('-', "").ifBlank { null }
        ChunkResponse(text, src)
    }.getOrNull()

    internal fun parseBing(body: String): ChunkResponse? = runCatching {
        val arr = JSONArray(body)
        val first = arr.optJSONObject(0) ?: return null
        val translations = first.optJSONArray("translations") ?: return null
        val tr = translations.optJSONObject(0) ?: return null
        val text = tr.optString("text").ifBlank { return null }
        val src = first.optJSONObject("detectedLanguage")?.optString("language")?.ifBlank { null }
        ChunkResponse(text, src)
    }.getOrNull()

    internal fun parseMyMemory(body: String): ChunkResponse? = runCatching {
        val root = JSONObject(body)
        if (root.optInt("responseStatus", 0) != 200) return null
        val data = root.optJSONObject("responseData") ?: return null
        val text = data.optString("translatedText").ifBlank { return null }
        if (text.startsWith("MYMEMORY WARNING:", ignoreCase = true) ||
            text.contains("QUERY LENGTH LIMIT EXCEEDED", ignoreCase = true) ||
            text.contains("INVALID LANGUAGE PAIR", ignoreCase = true)
        ) {
            return null
        }
        val src = data.optString("detectedLanguage").ifBlank { null }
        ChunkResponse(text, src)
    }.getOrNull()

    // ── Bing token & HTTP helpers ────────────────────────────────────────────────────────────

    private val BING_IG_REGEX = Regex("""IG\s*:\s*"([^"]+)"""")
    private val BING_PARAMS_REGEX = Regex("""params_AbusePreventionHelper\s*=\s*\[(\d+)\s*,\s*"([^"]+)"""")
    private val COOLDOWN_HTTP = setOf(401, 403, 429, 500, 502, 503, 504)

    private fun ensureBingAuth(forceRefresh: Boolean): BingAuth? {
        val now = System.currentTimeMillis()
        val cur = cachedBingAuth
        if (!forceRefresh && cur != null && now - cur.fetchedAtMs < BING_TOKEN_TTL_MS) {
            return cur
        }
        synchronized(bingLock) {
            val again = cachedBingAuth
            val reNow = System.currentTimeMillis()
            if (!forceRefresh && again != null && reNow - again.fetchedAtMs < BING_TOKEN_TTL_MS) {
                return again
            }
            val page = httpGet("https://www.bing.com/translator", timeoutMs = 8_000)
            if (page.code !in 200..299 || page.body.isBlank()) return null
            val ig = BING_IG_REGEX.find(page.body)?.groupValues?.getOrNull(1) ?: return null
            val match = BING_PARAMS_REGEX.find(page.body) ?: return null
            val key = match.groupValues.getOrNull(1) ?: return null
            val token = match.groupValues.getOrNull(2) ?: return null
            val fresh = BingAuth(ig = ig, key = key, token = token, fetchedAtMs = System.currentTimeMillis())
            cachedBingAuth = fresh
            return fresh
        }
    }

    private data class HttpRes(val code: Int, val body: String)

    private fun httpGet(url: String, timeoutMs: Int): HttpRes = runCatching {
        DataSaver.check()
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
        }
        readHttpRes(conn)
    }.getOrElse {
        logWarn("GET $url failed: ${it.message}", it)
        HttpRes(0, "")
    }

    private fun httpPostForm(
        url: String,
        formBody: String,
        timeoutMs: Int,
        extraHeaders: Map<String, String> = emptyMap(),
    ): HttpRes = runCatching {
        DataSaver.check()
        val bytes = formBody.toByteArray(Charsets.UTF_8)
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            extraHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
            setFixedLengthStreamingMode(bytes.size)
        }
        conn.outputStream.use { it.write(bytes) }
        readHttpRes(conn)
    }.getOrElse {
        logWarn("POST $url failed: ${it.message}", it)
        HttpRes(0, "")
    }

    private fun readHttpRes(conn: HttpURLConnection): HttpRes = try {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
        HttpRes(code, body)
    } finally {
        conn.disconnect()
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
        runCatching { app.myspoti.host.android.Logbook.log("translate: $msg") }
    }

    private fun logWarn(msg: String, t: Throwable? = null) {
        runCatching { if (t != null) Log.w(TAG, msg, t) else Log.w(TAG, msg) }
        runCatching { app.myspoti.host.android.Logbook.log("translate: $msg") }
    }
}
