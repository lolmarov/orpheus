package com.music.spotui.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.util.Locale

/**
 * High-level musical intent classified by Stage 1 LLM Music Director.
 */
enum class DjIntentMode {
    EXPLICIT_THEME,
    MOOD_ACTIVITY,
    ARTIST_SEED,
    OPEN_FLOW,
    ;

    companion object {
        fun parse(raw: String?): DjIntentMode? {
            val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (norm) {
                "EXPLICIT_THEME", "THEME", "GENRE_THEME" -> EXPLICIT_THEME
                "MOOD_ACTIVITY", "MOOD", "ACTIVITY" -> MOOD_ACTIVITY
                "ARTIST_SEED", "ARTIST", "SEED" -> ARTIST_SEED
                "OPEN_FLOW", "FLOW", "PERSONAL", "AUTO" -> OPEN_FLOW
                else -> null
            }
        }
    }
}

/**
 * Target obscurity/popularity band enforced during Stage 2 & Stage 3 filtering.
 */
enum class PopularityTier {
    MAINSTREAM_HITS,
    BALANCED,
    DEEP_CUTS,
    ;

    companion object {
        fun parse(raw: String?): PopularityTier? {
            val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (norm) {
                "MAINSTREAM_HITS", "MAINSTREAM", "HITS", "POPULAR" -> MAINSTREAM_HITS
                "BALANCED", "MEDIUM", "MIXED" -> BALANCED
                "DEEP_CUTS", "DEEP", "NICHE", "UNDERGROUND" -> DEEP_CUTS
                else -> null
            }
        }
    }
}

/**
 * Vocal prominence policy for the wave.
 */
enum class VocalPolicy {
    INSTRUMENTAL_PREFERRED,
    SOFT_VOCALS,
    ANY,
    ;

    companion object {
        fun parse(raw: String?): VocalPolicy? {
            val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (norm) {
                "INSTRUMENTAL_PREFERRED", "INSTRUMENTAL", "NO_VOCALS" -> INSTRUMENTAL_PREFERRED
                "SOFT_VOCALS", "SOFT", "LOW_VOCALS", "CHILL_VOCALS" -> SOFT_VOCALS
                "ANY", "ALL", "VOCALS" -> ANY
                else -> null
            }
        }
    }
}

/**
 * Energy & tempo contour across the 8–10 tracks of a wave.
 */
enum class DynamicsCurve {
    STEADY_FOCUS,
    RAMP_UP,
    WAVE_PEAKS,
    ;

    companion object {
        fun parse(raw: String?): DynamicsCurve? {
            val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (norm) {
                "STEADY_FOCUS", "STEADY", "FOCUS", "FLAT" -> STEADY_FOCUS
                "RAMP_UP", "RAMP", "RISING", "BUILD_UP" -> RAMP_UP
                "WAVE_PEAKS", "WAVE", "PEAKS", "DYNAMIC" -> WAVE_PEAKS
                else -> null
            }
        }
    }
}

/**
 * Target BPM range, vocal policy, and transition curve for a wave.
 */
data class EnergyArc(
    val bpmMin: Int = 80,
    val bpmMax: Int = 140,
    val vocalPolicy: VocalPolicy = VocalPolicy.ANY,
    val dynamicsCurve: DynamicsCurve = DynamicsCurve.WAVE_PEAKS,
)

/**
 * Concrete seed track proposed by Stage 1 to anchor real catalog retrieval in Stage 2.
 */
data class AnchorPick(
    val artist: String,
    val title: String,
)

/**
 * Structured output of Stage 1 LLM Music Director.
 */
data class DjDirective(
    val intentMode: DjIntentMode,
    val tasteBlend: Float,
    val popularityTier: PopularityTier,
    val energyArc: EnergyArc,
    val retrievalQueries: List<String>,
    val anchorPicks: List<AnchorPick>,
    val djLine: String,
    val sessionTitle: String = "",
)

/**
 * Prompt builder for Stage 1 LLM Music Director and its single strict-schema retry.
 */
object DirectorPrompt {
    fun systemPrompt(): String = """
Ты — музыкальный директор Orpheus ИИ DJ 2.0.
Твоя задача — перевести запрос слушателя и контекст вкуса в СТРОГИЙ JSON формата DjDirective (без markdown-комментариев и без лишнего текста).

Схема JSON:
{
  "intentMode": "EXPLICIT_THEME | MOOD_ACTIVITY | ARTIST_SEED | OPEN_FLOW",
  "tasteBlend": 0.0..1.0,
  "popularityTier": "MAINSTREAM_HITS | BALANCED | DEEP_CUTS",
  "energyArc": {
    "bpmMin": 60..200,
    "bpmMax": 60..200,
    "vocalPolicy": "INSTRUMENTAL_PREFERRED | SOFT_VOCALS | ANY",
    "dynamicsCurve": "STEADY_FOCUS | RAMP_UP | WAVE_PEAKS"
  },
  "retrievalQueries": ["3-5 поисковых запросов для плейлистов и чартов Spotify и YouTube Music"],
  "anchorPicks": [
    { "artist": "Имя артиста", "title": "Точное название известного трека" }
  ],
  "djLine": "Короткая живая подводка на русском языке (1-2 предложения, без шаблонных клише).",
  "sessionTitle": "Короткое название сессии (2-4 слова)"
}

Правила дирижирования:
1. EXPLICIT_THEME (например, "ОСТ популярный из аниме", "саундтреки к играм", "синтвейв 80-х"):
   - tasteBlend ДОЛЖЕН быть низким (0.0..0.20): НЕ подмешивай сторонние личные лайки поп/рэп артистов в anime/game/тематический запрос.
   - Если в запросе есть "популярный", "хиты", "топ", "известные" -> popularityTier = "MAINSTREAM_HITS".
2. MOOD_ACTIVITY (например, "Вайбовая лёгкая музыка под работу", "Драйв музыка", "Ночной чилл"):
   - Для лёгкой/рабочей/фокусной музыки: dynamicsCurve = "STEADY_FOCUS", vocalPolicy = "SOFT_VOCALS" или "INSTRUMENTAL_PREFERRED", bpmMin = 70..85, bpmMax = 108..120, tasteBlend = 0.50..0.75.
   - Для драйва/тренировки/энергии: dynamicsCurve = "RAMP_UP" или "WAVE_PEAKS", vocalPolicy = "ANY", bpmMin = 125..138, bpmMax = 165..180.
3. ARTIST_SEED: если пользователь назвал конкретного артиста или трек -> tasteBlend = 0.25..0.45, развивай сцену вокруг него.
4. OPEN_FLOW (пустой запрос или "в моём духе", "новая волна"): tasteBlend = 0.80..0.95, опирайся на активный Остров вкуса и время суток.
5. retrievalQueries: 3-5 сильных англоязычных и/или локальных фраз для поиска реальных плейлистов и чартов (например, "Top Anime Openings Spotify", "Demon Slayer Jujutsu Kaisen Attack on Titan OST").
6. anchorPicks: 4-6 реально существующих, узнаваемых оригинальных треков (никаких караоке, каверов, 8D, nightcore, slowed+reverb).
""".trimIndent()

    fun userPrompt(
        userPrompt: String,
        tasteContext: TastePromptContext,
        timeBucket: TimeBucket,
        previousWaveSummary: String? = null,
        islandRotationIndex: Int = 0,
    ): String = buildString {
        val cleanPrompt = userPrompt.trim()
        appendLine("Запрос пользователя: ${if (cleanPrompt.isEmpty()) "<OPEN_FLOW: свободная персональная волна>" else "\"$cleanPrompt\""}")
        appendLine("Время суток: ${timeBucket.ruLabel}")
        appendLine("Индекс ротации Острова вкуса: $islandRotationIndex")

        tasteContext.activeIsland?.let { island ->
            appendLine("Активный Остров вкуса: ${island.label}")
            if (island.topArtists.isNotEmpty()) {
                appendLine("Ключевые артисты Острова: ${island.topArtists.take(6).joinToString(", ")}")
            }
            if (island.keywords.isNotEmpty()) {
                appendLine("Ключевые слова Острова: ${island.keywords.take(6).joinToString(", ")}")
            }
        }
        if (tasteContext.topArtists.isNotEmpty()) {
            appendLine("Долгосрочный профиль слушателя (использовать пропорционально tasteBlend): ${tasteContext.topArtists.take(8).joinToString(", ")}")
        }
        if (tasteContext.recentAvoidList.isNotEmpty()) {
            appendLine("Недавние треки (НЕ повторять): ${tasteContext.recentAvoidList.take(15).joinToString("; ")}")
        }
        if (!previousWaveSummary.isNullOrBlank()) {
            appendLine("Предыдущая волна (плавно развивай или переключи вектор при ротации): $previousWaveSummary")
        }
        append("Верни только валидный JSON по схеме DjDirective.")
    }

    fun strictRetrySystemPrompt(): String = """
Предыдущий ответ не прошёл строгую валидацию схемы DjDirective.
Верни ТОЛЬКО чистый JSON-объект без markdown-блоков и пояснений.
ОБЯЗАТЕЛЬНО заполни:
- "intentMode": одно из EXPLICIT_THEME, MOOD_ACTIVITY, ARTIST_SEED, OPEN_FLOW
- "tasteBlend": число от 0.0 до 1.0
- "popularityTier": одно из MAINSTREAM_HITS, BALANCED, DEEP_CUTS
- "energyArc": { "bpmMin": int, "bpmMax": int, "vocalPolicy": "INSTRUMENTAL_PREFERRED|SOFT_VOCALS|ANY", "dynamicsCurve": "STEADY_FOCUS|RAMP_UP|WAVE_PEAKS" }
- "retrievalQueries": непустой массив из 3-5 строк для поиска плейлистов
- "anchorPicks": непустой массив из 4-6 объектов { "artist": "...", "title": "..." }
- "djLine": 1-2 предложения на русском
""".trimIndent()

    fun strictRetryUserPrompt(originalUserPrompt: String, rawBadOutput: String?): String = buildString {
        val clean = originalUserPrompt.trim().ifEmpty { "Персональная волна OPEN_FLOW" }
        appendLine("Повтори генерацию валидного DjDirective JSON для запроса: \"$clean\".")
        if (!rawBadOutput.isNullOrBlank()) {
            appendLine("Проблема: предыдущий ответ был невалидным или не содержал anchorPicks (${rawBadOutput.take(180)}).")
        }
        append("Обязательно верни 4-6 конкретных треков в anchorPicks и 3-5 фраз в retrievalQueries.")
    }
}

/**
 * Tolerant, crash-safe parser for Stage 1 `DjDirective` JSON replies.
 */
object DjDirectiveParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parse(rawResponse: String, requireAnchors: Boolean = true): DjDirective? {
        val payload = LlmClient.extractJsonPayload(rawResponse) ?: return null
        val rootObj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
        val obj = (rootObj["directive"] as? JsonObject) ?: rootObj

        val intentMode = DjIntentMode.parse(obj.str("intentMode")) ?: return null
        val tasteBlend = (obj.float("tasteBlend") ?: defaultTasteBlend(intentMode)).coerceIn(0f, 1f)
        val popularityTier = PopularityTier.parse(obj.str("popularityTier")) ?: PopularityTier.BALANCED

        val arcObj = obj["energyArc"] as? JsonObject
        val rawMin = (arcObj?.int("bpmMin") ?: 80).coerceIn(45, 210)
        val rawMax = (arcObj?.int("bpmMax") ?: 140).coerceIn(45, 220)
        val bpmMin = minOf(rawMin, rawMax)
        val bpmMax = maxOf(rawMin, rawMax).coerceAtLeast(bpmMin + 10)
        val vocalPolicy = VocalPolicy.parse(arcObj?.str("vocalPolicy")) ?: VocalPolicy.ANY
        val dynamicsCurve = DynamicsCurve.parse(arcObj?.str("dynamicsCurve")) ?: DynamicsCurve.WAVE_PEAKS

        val retrievalQueries = parseStringList(obj["retrievalQueries"]).distinct().take(6)
        val anchorPicks = parseAnchors(obj["anchorPicks"])

        if (requireAnchors && anchorPicks.isEmpty()) return null
        if (anchorPicks.isEmpty() && retrievalQueries.isEmpty()) return null

        val djLine = obj.str("djLine")?.trim()?.takeIf { it.isNotBlank() }
            ?: defaultDjLine(intentMode)
        val sessionTitle = obj.str("sessionTitle")?.trim().orEmpty()

        return DjDirective(
            intentMode = intentMode,
            tasteBlend = tasteBlend,
            popularityTier = popularityTier,
            energyArc = EnergyArc(
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                vocalPolicy = vocalPolicy,
                dynamicsCurve = dynamicsCurve,
            ),
            retrievalQueries = retrievalQueries,
            anchorPicks = anchorPicks,
            djLine = djLine,
            sessionTitle = sessionTitle,
        )
    }

    private fun parseStringList(el: JsonElement?): List<String> {
        val arr = el as? JsonArray ?: return emptyList()
        return arr.mapNotNull { item ->
            (item as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
        }
    }

    private fun parseAnchors(el: JsonElement?): List<AnchorPick> {
        val arr = el as? JsonArray ?: return emptyList()
        val out = ArrayList<AnchorPick>(arr.size)
        val seen = HashSet<String>()
        for (item in arr) {
            when (item) {
                is JsonObject -> {
                    val artist = item.str("artist")?.trim().orEmpty()
                    val title = (item.str("title") ?: item.str("track") ?: item.str("name"))?.trim().orEmpty()
                    if (artist.isNotBlank() && title.isNotBlank()) {
                        val key = "${artist.lowercase(Locale.ROOT)}|${title.lowercase(Locale.ROOT)}"
                        if (seen.add(key)) out += AnchorPick(artist, title)
                    }
                }
                is JsonPrimitive -> {
                    val raw = item.contentOrNull?.trim().orEmpty()
                    val sep = listOf(" - ", " — ", " – ").firstOrNull { it in raw }
                    if (sep != null) {
                        val artist = raw.substringBefore(sep).trim()
                        val title = raw.substringAfter(sep).trim()
                        if (artist.isNotBlank() && title.isNotBlank()) {
                            val key = "${artist.lowercase(Locale.ROOT)}|${title.lowercase(Locale.ROOT)}"
                            if (seen.add(key)) out += AnchorPick(artist, title)
                        }
                    }
                }
                else -> Unit
            }
        }
        return out.take(8)
    }

    private fun defaultTasteBlend(mode: DjIntentMode): Float = when (mode) {
        DjIntentMode.EXPLICIT_THEME -> 0.15f
        DjIntentMode.ARTIST_SEED -> 0.35f
        DjIntentMode.MOOD_ACTIVITY -> 0.60f
        DjIntentMode.OPEN_FLOW -> 0.85f
    }

    private fun defaultDjLine(mode: DjIntentMode): String = when (mode) {
        DjIntentMode.EXPLICIT_THEME -> "Собрал свежую волну точно по вашему запросу."
        DjIntentMode.MOOD_ACTIVITY -> "Настроил ровный поток под выбранное настроение."
        DjIntentMode.ARTIST_SEED -> "Стартуем от вашего ориентира и двигаемся по смежной сцене."
        DjIntentMode.OPEN_FLOW -> "Открываю персональную волну на основе вашего вкуса и времени суток."
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.float(key: String): Float? =
        (this[key] as? JsonPrimitive)?.floatOrNull ?: str(key)?.toFloatOrNull()

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull ?: str(key)?.toIntOrNull()
}

/**
 * Deterministic safe fallback when LLM returns invalid JSON or zero anchors even after retry.
 * Preserves any partial `retrievalQueries` or synthesizes clean queries from prompt / TasteIsland.
 */
object DirectorFallback {
    private val ANIME_RE = Regex("""(?<!\p{L})(аниме|anime|ost|ост|опенинг\w*|opening|эндинг\w*|j-?pop|j-?rock)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val POPULAR_RE = Regex("""(?<!\p{L})(популярн\w*|хит\w*|топ\w*|лучш\w*|известн\w*|mainstream|top|hits)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val FOCUS_RE = Regex("""(?<!\p{L})(работ\w*|фокус\w*|учёб\w*|учеб\w*|лёгк\w*|легк\w*|вайб\w*|спокойн\w*|чилл\w*|chill|lofi|lo-fi|focus|work|study|ambient)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val DRIVE_RE = Regex("""(?<!\p{L})(драйв\w*|энерги\w*|трениров\w*|спорт\w*|бег\w*|кач\w*|мощн\w*|drive|workout|phonk|gym|hype)(?!\p{L})""", RegexOption.IGNORE_CASE)

    fun build(
        userPrompt: String,
        tasteContext: TastePromptContext,
        timeBucket: TimeBucket,
        partialDirective: DjDirective? = null,
    ): DjDirective {
        val clean = userPrompt.trim()
        if (clean.isEmpty()) {
            val island = tasteContext.activeIsland
            val queries = partialDirective?.retrievalQueries?.ifEmpty { null }
                ?: buildList {
                    island?.let { isl ->
                        isl.keywords.take(2).forEach { add("$it playlist") }
                        isl.topArtists.take(2).forEach { add("$it mix") }
                    }
                    if (isEmpty()) {
                        tasteContext.topArtists.take(3).forEach { add("$it top tracks playlist") }
                    }
                    if (isEmpty()) {
                        add(timeBucket.fallbackQuery)
                        add("Top Hits Global")
                        add("Mood booster mix")
                    }
                }.distinct().take(5)

            val anchors = partialDirective?.anchorPicks?.ifEmpty { null }
                ?: island?.seedTracks?.take(5).orEmpty()

            return DjDirective(
                intentMode = DjIntentMode.OPEN_FLOW,
                tasteBlend = 0.85f,
                popularityTier = PopularityTier.BALANCED,
                energyArc = partialDirective?.energyArc ?: timeBucket.defaultEnergyArc(),
                retrievalQueries = queries,
                anchorPicks = anchors,
                djLine = partialDirective?.djLine?.takeIf { it.isNotBlank() }
                    ?: island?.let { "Переключаемся на остров «${it.label}» — свежая волна под ${timeBucket.ruLabel.lowercase(Locale.ROOT)}." }
                    ?: "Подобрал свободную волну под ваш вкус и текущее время суток.",
                sessionTitle = island?.label ?: "Свободный поток",
            )
        }

        val isAnime = ANIME_RE.containsMatchIn(clean)
        val isPopular = POPULAR_RE.containsMatchIn(clean)
        val isFocus = FOCUS_RE.containsMatchIn(clean)
        val isDrive = DRIVE_RE.containsMatchIn(clean)

        val intentMode = when {
            isAnime -> DjIntentMode.EXPLICIT_THEME
            isFocus || isDrive -> DjIntentMode.MOOD_ACTIVITY
            else -> partialDirective?.intentMode ?: DjIntentMode.EXPLICIT_THEME
        }

        val popularityTier = when {
            isPopular || isAnime -> PopularityTier.MAINSTREAM_HITS
            else -> partialDirective?.popularityTier ?: PopularityTier.BALANCED
        }

        val tasteBlend = when (intentMode) {
            DjIntentMode.EXPLICIT_THEME -> 0.10f
            DjIntentMode.ARTIST_SEED -> 0.35f
            DjIntentMode.MOOD_ACTIVITY -> if (isFocus) 0.60f else 0.50f
            DjIntentMode.OPEN_FLOW -> 0.85f
        }

        val energyArc = when {
            isDrive -> EnergyArc(
                bpmMin = 128,
                bpmMax = 175,
                vocalPolicy = VocalPolicy.ANY,
                dynamicsCurve = DynamicsCurve.RAMP_UP,
            )
            isFocus -> EnergyArc(
                bpmMin = 72,
                bpmMax = 114,
                vocalPolicy = VocalPolicy.SOFT_VOCALS,
                dynamicsCurve = DynamicsCurve.STEADY_FOCUS,
            )
            isAnime -> EnergyArc(
                bpmMin = 95,
                bpmMax = 170,
                vocalPolicy = VocalPolicy.ANY,
                dynamicsCurve = DynamicsCurve.WAVE_PEAKS,
            )
            else -> partialDirective?.energyArc ?: timeBucket.defaultEnergyArc()
        }

        val queries = partialDirective?.retrievalQueries?.ifEmpty { null }
            ?: when {
                isAnime -> listOf(
                    "Top Anime Openings Hits",
                    "Popular Anime OST Spotify",
                    "Anime Soundtrack Hits YouTube Music",
                    clean,
                )
                isFocus -> listOf(
                    "Chill Lo-Fi Beats Work Focus",
                    "Soft Indie Electronic Study Vibes",
                    "Calm Background Focus Music",
                    clean,
                )
                isDrive -> listOf(
                    "High Energy Drive Phonk Electronic",
                    "Workout Adrenaline Hits",
                    "Night Drive Synth Bass",
                    clean,
                )
                else -> listOf(
                    clean,
                    "$clean playlist",
                    "$clean top hits",
                )
            }.distinct().take(5)

        val anchors = partialDirective?.anchorPicks.orEmpty()
        val djLine = partialDirective?.djLine?.takeIf { it.isNotBlank() }
            ?: when {
                isAnime -> "Собрал узнаваемые хиты и главные темы из популярных аниме без случайного шума."
                isFocus -> "Ровный и мягкий поток для работы — без резких перепадов и агрессивного вокала."
                isDrive -> "Заряжаю динамичную волну с нарастающим темпом и плотным драйвом."
                else -> "Подобрал волну по запросу «$clean»."
            }

        return DjDirective(
            intentMode = intentMode,
            tasteBlend = tasteBlend,
            popularityTier = popularityTier,
            energyArc = energyArc,
            retrievalQueries = queries,
            anchorPicks = anchors,
            djLine = djLine,
            sessionTitle = clean.take(28),
        )
    }

    private fun TimeBucket.defaultEnergyArc(): EnergyArc = when (this) {
        TimeBucket.MORNING -> EnergyArc(90, 128, VocalPolicy.ANY, DynamicsCurve.RAMP_UP)
        TimeBucket.DAY -> EnergyArc(92, 134, VocalPolicy.SOFT_VOCALS, DynamicsCurve.WAVE_PEAKS)
        TimeBucket.EVENING -> EnergyArc(82, 125, VocalPolicy.SOFT_VOCALS, DynamicsCurve.WAVE_PEAKS)
        TimeBucket.NIGHT -> EnergyArc(72, 115, VocalPolicy.SOFT_VOCALS, DynamicsCurve.STEADY_FOCUS)
    }
}
