package com.music.spotui.ai

import com.music.spotui.data.repository.TrackMatcher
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
 * High-level musical intent classified by Stage 1 LLM Music Director or deterministic fallback.
 */
enum class DjIntentMode {
    FRANCHISE_OST,
    EXPLICIT_THEME,
    MOOD_ACTIVITY,
    ARTIST_SEED,
    OPEN_FLOW,
    ;

    companion object {
        fun parse(raw: String?): DjIntentMode? {
            val norm = raw?.trim()?.uppercase(Locale.ROOT)?.replace('-', '_')?.replace(' ', '_') ?: return null
            return when (norm) {
                "FRANCHISE_OST", "OST", "SOUNDTRACK", "FRANCHISE", "ALBUM", "ANIME_OST", "GAME_OST" -> FRANCHISE_OST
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
 * Four user-facing DJ character modes matching `dj-selection.js` and `dj-variants.html`.
 */
enum class DjCharacterMode(
    val id: Int,
    val label: String,
    val subtitle: String,
) {
    FAMILIAR(0, "Знакомое", "Больше любимых"),
    BALANCE(1, "Баланс", "Знакомое и новое"),
    DISCOVERY(2, "Открытия", "Больше открытий"),
    POPULAR(3, "Популярное", "Хиты в вашем вкусе"),
    ;

    companion object {
        fun fromId(id: Int): DjCharacterMode = entries.firstOrNull { it.id == id } ?: BALANCE
    }
}

/**
 * Three-valued constraint evaluation result: [UNKNOWN] never passes strict requirements.
 */
enum class ConstraintMatch {
    YES,
    NO,
    UNKNOWN,
}

/**
 * Recording version classification used to enforce original-only vs requested cover/live/remix.
 */
enum class TrackVersionKind {
    ORIGINAL,
    COVER,
    LIVE,
    REMIX,
    SPED_UP,
    SLOWED,
    KARAOKE,
    UNKNOWN,
}

/**
 * Scope of a work/OST query so official OST, OP/ED, and vibe-without-OST never collide.
 */
enum class OstScope {
    OFFICIAL_SCORE,
    OPENINGS_ENDINGS,
    SIMILAR_VIBE_EXCLUDE_OST,
}

/**
 * Policy for background/ambient cues inside OST or thematic requests.
 */
enum class AmbientPolicy {
    DEFAULT_SUPPRESS_BACKGROUND,
    EXCLUDE_AMBIENT,
    ONLY_AMBIENT,
}

data class YearRange(
    val minYear: Int,
    val maxYear: Int,
) {
    fun contains(year: Int): Boolean = year in minYear..maxYear
}

/**
 * Hard session constraints parsed deterministically from the raw user prompt and preserved across waves.
 * Taste memory and popularity NEVER override these constraints.
 */
data class SessionConstraints(
    val rawPrompt: String = "",
    val strictOnly: Boolean = false,
    val fullOrder: Boolean = false,
    val stopAfterLimit: Boolean = false,
    val finiteLimit: Int? = null,
    val excludedArtists: List<String> = emptyList(),
    val requiredArtists: List<String> = emptyList(),
    val excludedWorks: List<String> = emptyList(),
    val originalYearRange: YearRange? = null,
    val requireInstrumental: Boolean = false,
    val allowCovers: Boolean = false,
    val allowLive: Boolean = false,
    val allowRemixes: Boolean = false,
    val allowSpedUp: Boolean = false,
    val ambientPolicy: AmbientPolicy = AmbientPolicy.DEFAULT_SUPPRESS_BACKGROUND,
    val ostScope: OstScope? = null,
    val workSubject: String? = null,
    val workAliases: Set<String> = emptySet(),
    val confirmedReleaseIds: Set<String> = emptySet(),
    val noRepeats: Boolean = true,
    val maxBpm: Int? = null,
    val minBpm: Int? = null,
) {
    val isStrictBoundary: Boolean
        get() = strictOnly ||
            ostScope == OstScope.OFFICIAL_SCORE ||
            ostScope == OstScope.OPENINGS_ENDINGS ||
            finiteLimit != null ||
            requiredArtists.isNotEmpty()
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
 * Structured session plan produced by Stage 1 LLM Music Director + local deterministic constraint rules.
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
    val constraints: SessionConstraints = SessionConstraints(),
)

/**
 * Deterministic local parser for hard constraints: negations, year ranges, finite limits,
 * stop-after-limit, instrumental-only, ambient policy, full-order OST, and multilingual work aliases.
 */
object PromptConstraintParser {
    private val STRICT_ONLY_RE = Regex("""(?<!\p{L})(только|строго|исключительно|only|strictly|just)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val FULL_ORDER_RE = Regex("""(?<!\p{L})(целиком|по\s+порядку|полностью|весь\s+(?:ост|ost|саундтрек|альбом)|полный\s+(?:ост|ost|саундтрек)|full\s+(?:ost|soundtrack|album)|in\s+order)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val STOP_AFTER_RE = Regex("""(?<!\p{L})(?:потом|затем|и\s+потом|и)?\s*(выключи\p{L}*|останови\p{L}*|стоп|выруби|stop\s+after|then\s+stop)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val FINITE_LIMIT_RE = Regex("""(?:только|ровно|лишь|just|only|exactly)?\s*(\d{1,2})\s*(?:трек\p{L}*|пес\p{L}*|композиц\p{L}*|tracks?|songs?)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val EXACT_COUNT_RE = Regex("""(?<!\p{L})(?:ровно|exactly)\s+(\d{1,2})(?!\p{N})""", RegexOption.IGNORE_CASE)
    private val NO_VOCALS_RE = Regex("""(?<!\p{L})(без\s+вокал\p{L}*|без\s+слов|инструментал\p{L}*|no\s+vocals?|without\s+vocals?|instrumental\s+only)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val NO_AMBIENT_RE = Regex("""(?<!\p{L})(без\s+эмбиент\p{L}*|без\s+фон\p{L}*|no\s+ambient|without\s+ambient)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val ONLY_AMBIENT_RE = Regex("""(?<!\p{L})(именно\s+эмбиент\p{L}*|только\s+эмбиент\p{L}*|хочу\s+эмбиент\p{L}*|only\s+ambient)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val OP_ED_RE = Regex("""(?<!\p{L})(опенинг\p{L}*|эндинг\p{L}*|заставк\p{L}*|opening\p{L}*|ending\p{L}*|op\s*/\s*ed)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val VIBE_LIKE_RE = Regex("""(?<!\p{L})(по\s+вайбу|в\s+духе|как\s+.+?\s+по\s+вайбу|like\s+.+?\s+vibe|similar\s+to)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val EXCLUDE_SELF_OST_RE = Regex("""(?<!\p{L})(без\s+(?:самого\s+)?(?:ост\p{L}*|ost|саундтрек\p{L}*)|without\s+(?:the\s+)?(?:ost|soundtrack))(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val OST_HINT_RE = Regex("""(?<!\p{L})(ost|ост|осты|саундтрек\p{L}*|soundtrack\p{L}*|альбом\p{L}*|album\p{L}*|музыка\s+из|треки\s+из|песни\s+из)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val CALM_WORK_RE = Regex("""(?<!\p{L})(спокойн\p{L}*|для\s+работы|под\s+работу|фокус\p{L}*|лёгк\p{L}*|легк\p{L}*|calm|focus|study|work)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val EXCLUDE_CLAUSE_RE = Regex("""(?<!\p{L})(?:без|кроме|without|exclude)\s+([^,.;!?]+)""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_YEAR_RANGE_RE = Regex("""\b(19\d{2}|20\d{2})\s*[-–—..]+\s*(19\d{2}|20\d{2})\b""")
    private val ALLOW_COVER_RE = Regex("""(?<!\p{L})(кавер\p{L}*|cover\p{L}*)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val ALLOW_LIVE_RE = Regex("""(?<!\p{L})(концерт\p{L}*|лайв\p{L}*|live)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val ALLOW_REMIX_RE = Regex("""(?<!\p{L})(ремикс\p{L}*|remix\p{L}*)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val ALLOW_SPED_RE = Regex("""(?<!\p{L})(sped\s*up|ускорен\p{L}*|nightcore)(?!\p{L})""", RegexOption.IGNORE_CASE)

    private val NON_ARTIST_EXCLUSIONS = setOf(
        "вокал", "вокала", "слов", "эмбиент", "эмбиента", "фона", "фоновой",
        "повторов", "повтора", "самого", "ост", "оста", "ost", "саундтрека",
        "саундтрек", "soundtrack", "vocals", "vocal", "ambient", "repeats",
    )

    private data class KnownWork(
        val canonical: String,
        val displayTitle: String,
        val aliases: Set<String>,
        val queries: List<String>,
    )

    private val KNOWN_WORKS = listOf(
        KnownWork(
            canonical = "gachiakuta",
            displayTitle = "Gachiakuta",
            aliases = setOf("gachiakuta", "гачиакута", "гачиакуты", "гачиакуте", "гачиакуту", "гачиакут", "ガチアクタ"),
            queries = listOf("Gachiakuta Original Soundtrack", "Gachiakuta OST", "ガチアクタ OST"),
        ),
    )

    private val GENERIC_SUBJECT_WORDS = setOf(
        "только", "строго", "исключительно", "only", "strictly", "just",
        "целиком", "по", "порядку", "полностью", "весь", "полный", "full", "order",
        "ost", "ост", "осты", "оста", "саундтрек", "саундтреки", "саундтреков", "саундтрека",
        "soundtrack", "soundtracks", "альбом", "альбомы", "album", "музыка", "музыку",
        "треки", "трек", "трека", "треков", "песни", "песня", "песен", "tracks", "track", "songs",
        "из", "к", "для", "от", "как", "без", "самого", "вайбу", "вайб", "по", "в", "духе",
        "from", "the", "of", "for", "and", "и", "или", "потом", "затем", "выключи", "остановись",
        "аниме", "anime", "игры", "игр", "игра", "game", "games", "фильма", "фильм", "movie",
        "сериала", "сериал", "series", "популярный", "популярные", "популярных", "лучшие",
        "лучший", "топ", "top", "best", "hits", "хиты",
        "опенинг", "опенинги", "opening", "openings", "эндинг", "эндинги", "ending", "endings",
        "заставки", "заставка", "эмбиент", "эмбиента", "именно", "вокала", "вокал",
    )

    fun parse(rawPrompt: String): SessionConstraints {
        val clean = rawPrompt.trim()
        if (clean.isEmpty()) return SessionConstraints(rawPrompt = "")

        val lower = clean.lowercase(Locale.ROOT)
        val strictOnly = STRICT_ONLY_RE.containsMatchIn(clean)
        val fullOrder = FULL_ORDER_RE.containsMatchIn(clean)
        val stopAfterLimit = STOP_AFTER_RE.containsMatchIn(clean)

        val finiteLimit = FINITE_LIMIT_RE.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()
            ?: EXACT_COUNT_RE.find(clean)?.groupValues?.getOrNull(1)?.toIntOrNull()

        val requireInstrumental = NO_VOCALS_RE.containsMatchIn(clean)
        val ambientPolicy = when {
            NO_AMBIENT_RE.containsMatchIn(clean) -> AmbientPolicy.EXCLUDE_AMBIENT
            ONLY_AMBIENT_RE.containsMatchIn(clean) -> AmbientPolicy.ONLY_AMBIENT
            else -> AmbientPolicy.DEFAULT_SUPPRESS_BACKGROUND
        }

        val yearRange = parseYearRange(lower)
        val excludedArtists = parseExcludedArtists(clean)

        val isOpEd = OP_ED_RE.containsMatchIn(clean)
        val isVibeLike = VIBE_LIKE_RE.containsMatchIn(clean)
        val excludesSelfOst = EXCLUDE_SELF_OST_RE.containsMatchIn(clean)
        val hasOstHint = OST_HINT_RE.containsMatchIn(clean)

        val (workSubject, workAliases) = resolveWorkSubject(clean, hasOstHint || isOpEd || (isVibeLike && excludesSelfOst))

        val ostScope = when {
            workSubject != null && (excludesSelfOst || (isVibeLike && !hasOstHint)) -> OstScope.SIMILAR_VIBE_EXCLUDE_OST
            workSubject != null && isOpEd -> OstScope.OPENINGS_ENDINGS
            workSubject != null && hasOstHint -> OstScope.OFFICIAL_SCORE
            else -> null
        }

        val excludedWorks = if (ostScope == OstScope.SIMILAR_VIBE_EXCLUDE_OST && workAliases.isNotEmpty()) {
            workAliases.toList()
        } else {
            emptyList()
        }

        val requiredArtists = if (ostScope == null) {
            extractRequiredArtists(clean, finiteLimit, strictOnly)
        } else {
            emptyList()
        }

        val maxBpm = if (CALM_WORK_RE.containsMatchIn(clean)) 124 else null

        return SessionConstraints(
            rawPrompt = clean,
            strictOnly = strictOnly || ostScope == OstScope.OFFICIAL_SCORE || ostScope == OstScope.OPENINGS_ENDINGS,
            fullOrder = fullOrder,
            stopAfterLimit = stopAfterLimit,
            finiteLimit = finiteLimit,
            excludedArtists = excludedArtists,
            requiredArtists = requiredArtists,
            excludedWorks = excludedWorks,
            originalYearRange = yearRange,
            requireInstrumental = requireInstrumental,
            allowCovers = ALLOW_COVER_RE.containsMatchIn(clean),
            allowLive = ALLOW_LIVE_RE.containsMatchIn(clean),
            allowRemixes = ALLOW_REMIX_RE.containsMatchIn(clean),
            allowSpedUp = ALLOW_SPED_RE.containsMatchIn(clean),
            ambientPolicy = ambientPolicy,
            ostScope = ostScope,
            workSubject = workSubject,
            workAliases = workAliases,
            noRepeats = true,
            maxBpm = maxBpm,
        )
    }

    fun workQueriesFor(subject: String?, ostScope: OstScope?): List<String> {
        if (subject.isNullOrBlank()) return emptyList()
        val known = KNOWN_WORKS.firstOrNull { it.canonical == subject }
        val baseTitle = known?.displayTitle ?: subject
        return when (ostScope) {
            OstScope.OPENINGS_ENDINGS -> listOf(
                "$baseTitle Opening",
                "$baseTitle Ending",
                "$baseTitle OP ED",
            )
            OstScope.SIMILAR_VIBE_EXCLUDE_OST -> listOf(
                "Music similar to $baseTitle OST",
                "Anime soundtrack like $baseTitle",
                "Dark energetic anime battle soundtrack",
            )
            OstScope.OFFICIAL_SCORE, null -> (known?.queries ?: listOf(
                "$baseTitle Original Soundtrack",
                "$baseTitle OST",
                "$baseTitle soundtrack",
            ))
        }
    }

    private fun resolveWorkSubject(clean: String, allowHeuristicExtraction: Boolean): Pair<String?, Set<String>> {
        val lower = clean.lowercase(Locale.ROOT)
        for (known in KNOWN_WORKS) {
            if (known.aliases.any { it in lower }) {
                return known.canonical to known.aliases
            }
        }
        if (!allowHeuristicExtraction) return null to emptySet()

        val cleanedClause = clean
            .replace(STOP_AFTER_RE, " ")
            .replace(EXCLUDE_SELF_OST_RE, " ")
            .replace(NO_AMBIENT_RE, " ")
            .replace(ONLY_AMBIENT_RE, " ")
            .replace(NO_VOCALS_RE, " ")
        val tokens = cleanedClause
            .split(Regex("""[^\p{L}\p{N}:-]+"""))
            .map { it.trim() }
            .filter { it.length >= 2 && it.lowercase(Locale.ROOT) !in GENERIC_SUBJECT_WORDS }
        if (tokens.isEmpty()) return null to emptySet()

        val rawSubject = tokens.joinToString(" ").trim()
        val lowerSubject = rawSubject.lowercase(Locale.ROOT)
        val stem = stripRussianCaseEnding(lowerSubject)
        val translit = transliterateCyrillicToLatin(stem)
        val aliases = linkedSetOf(lowerSubject, stem, translit).filter { it.length >= 2 }.toSet()
        val canonical = translit.ifBlank { stem }.ifBlank { lowerSubject }
        return canonical to aliases
    }

    private fun extractRequiredArtists(clean: String, finiteLimit: Int?, strictOnly: Boolean): List<String> {
        if (finiteLimit == null && !strictOnly) return emptyList()
        // Remove stop-after clause, exclusions, counts, and generic words
        var stripped = clean
            .replace(STOP_AFTER_RE, " ")
            .replace(EXCLUDE_CLAUSE_RE, " ")
            .replace(FINITE_LIMIT_RE, " ")
            .replace(EXACT_COUNT_RE, " ")
            .replace(STRICT_ONLY_RE, " ")
            .replace(FULL_ORDER_RE, " ")
            .replace(NO_VOCALS_RE, " ")
            .replace(NO_AMBIENT_RE, " ")
            .replace(ONLY_AMBIENT_RE, " ")
            .replace(Regex("""[,.;!?]+"""), " ")
            .trim()
        if (stripped.isBlank()) return emptyList()

        // If stripped is just generic genre/mood words, it's not a specific artist
        val genreWords = setOf(
            "рэп", "rap", "рок", "rock", "поп", "pop", "электроника", "electronic",
            "джаз", "jazz", "метал", "metal", "инди", "indie", "синтвейв", "synthwave",
            "фонк", "phonk", "лоуфай", "lofi", "эмбиент", "ambient", "аниме", "anime",
            "драйв", "вайб", "спокойная", "популярный", "хиты", "музыка", "треки",
        )
        val words = stripped.split(Regex("""\s+""")).filter { it.isNotBlank() }
        if (words.isEmpty() || words.size > 4) return emptyList()
        if (words.all { it.lowercase(Locale.ROOT) in genreWords || it.lowercase(Locale.ROOT) in GENERIC_SUBJECT_WORDS }) {
            return emptyList()
        }
        val normalized = TrackMatcher.normalizeArtists(stripped).firstOrNull()?.takeIf { it.length >= 2 }
            ?: return emptyList()
        return listOf(normalized)
    }

    private fun parseExcludedArtists(clean: String): List<String> {
        val out = LinkedHashSet<String>()
        for (match in EXCLUDE_CLAUSE_RE.findAll(clean)) {
            val clause = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (clause.isEmpty()) continue
            val parts = clause.split(Regex("""\s+(?:и|или|and|or)\s+|/""", RegexOption.IGNORE_CASE))
            for (part in parts) {
                val trimmed = part.trim().trimEnd('.', ',', ';', '!', '?')
                val low = trimmed.lowercase(Locale.ROOT)
                if (low.length < 2) continue
                val firstWord = low.substringBefore(' ')
                if (firstWord in NON_ARTIST_EXCLUSIONS || low in NON_ARTIST_EXCLUSIONS) continue
                if ("вокал" in low || "эмбиент" in low || "повтор" in low || "саундтрек" in low || "ost" in low || "ост" in low) continue
                val stem = stripRussianCaseEnding(low)
                out += stem
                val translit = transliterateCyrillicToLatin(stem)
                if (translit.length >= 2) out += translit
                // Also add raw folded artist
                val folded = TrackMatcher.fold(trimmed).trim()
                if (folded.length >= 2) out += folded
            }
        }
        return out.toList()
    }

    private fun parseYearRange(lower: String): YearRange? {
        EXPLICIT_YEAR_RANGE_RE.find(lower)?.let { m ->
            val a = m.groupValues[1].toIntOrNull()
            val b = m.groupValues[2].toIntOrNull()
            if (a != null && b != null) return YearRange(minOf(a, b), maxOf(a, b))
        }
        val decades = ArrayList<YearRange>()
        if (Regex("""(?<!\d)(70-?[хx]|70s|семидесят\p{L}*)""").containsMatchIn(lower)) decades += YearRange(1970, 1979)
        if (Regex("""(?<!\d)(80-?[хx]|80s|восьмидесят\p{L}*)""").containsMatchIn(lower)) decades += YearRange(1980, 1989)
        if (Regex("""(?<!\d)(90-?[хx]|90s|девяност\p{L}*)""").containsMatchIn(lower)) decades += YearRange(1990, 1999)
        if (Regex("""(?<!\d)(2000-?[хx]|00-?[хx]|2000s|00s|нулев\p{L}*)""").containsMatchIn(lower)) decades += YearRange(2000, 2009)
        if (Regex("""(?<!\d)(2010-?[хx]|10-?[хx]|2010s|десят\p{L}*)""").containsMatchIn(lower)) decades += YearRange(2010, 2019)
        if (Regex("""(?<!\d)(2020-?[хx]|2020s)""").containsMatchIn(lower)) decades += YearRange(2020, 2029)
        if (decades.isEmpty()) return null
        return YearRange(decades.minOf { it.minYear }, decades.maxOf { it.maxYear })
    }

    internal fun stripRussianCaseEnding(word: String): String {
        val w = word.trim().lowercase(Locale.ROOT)
        if (w.length < 4 || !w.any { it in 'а'..'я' || it == 'ё' }) return w
        // Strip single-letter Russian genitive/dative/accusative endings (e.g. "эминема" -> "эминем", "гачиакуты" -> "гачиакут")
        val last = w.last()
        return if (last in charArrayOf('а', 'я', 'у', 'ю', 'ы', 'и', 'е')) w.dropLast(1) else w
    }

    internal fun transliterateCyrillicToLatin(text: String): String {
        if (!text.any { it in 'а'..'я' || it == 'ё' }) return text.lowercase(Locale.ROOT)
        val map = mapOf(
            'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e", 'ё' to "e",
            'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k", 'л' to "l", 'м' to "m",
            'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r", 'с' to "s", 'т' to "t", 'у' to "u",
            'ф' to "f", 'х' to "kh", 'ц' to "ts", 'ч' to "ch", 'ш' to "sh", 'щ' to "shch",
            'ъ' to "", 'ы' to "y", 'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
        )
        return buildString(text.length) {
            for (ch in text.lowercase(Locale.ROOT)) {
                append(map[ch] ?: ch)
            }
        }
    }

    /**
     * Merges locally verified hard constraints onto an LLM-produced directive without letting
     * the LLM weaken negations, year bounds, finite limits, or strict OST boundaries.
     */
    fun enforceOnDirective(directive: DjDirective, rawPrompt: String): DjDirective {
        val constraints = parse(rawPrompt)
        var mode = directive.intentMode
        var tasteBlend = directive.tasteBlend
        var vocalPolicy = directive.energyArc.vocalPolicy
        var dynamics = directive.energyArc.dynamicsCurve
        var queries = directive.retrievalQueries

        when (constraints.ostScope) {
            OstScope.OFFICIAL_SCORE -> {
                mode = DjIntentMode.FRANCHISE_OST
                tasteBlend = 0.0f
                val workQueries = workQueriesFor(constraints.workSubject, OstScope.OFFICIAL_SCORE)
                if (workQueries.isNotEmpty() && queries.none { q -> constraints.workAliases.any { a -> a in q.lowercase(Locale.ROOT) } }) {
                    queries = (workQueries + queries).distinct().take(5)
                }
            }
            OstScope.OPENINGS_ENDINGS -> {
                mode = DjIntentMode.FRANCHISE_OST
                tasteBlend = 0.0f
            }
            OstScope.SIMILAR_VIBE_EXCLUDE_OST -> {
                if (mode == DjIntentMode.FRANCHISE_OST) mode = DjIntentMode.EXPLICIT_THEME
                tasteBlend = minOf(tasteBlend, 0.15f)
            }
            null -> Unit
        }
        if (constraints.requiredArtists.isNotEmpty() && constraints.strictOnly) {
            mode = DjIntentMode.ARTIST_SEED
            tasteBlend = 0.0f
        }
        if (constraints.requireInstrumental) {
            vocalPolicy = VocalPolicy.INSTRUMENTAL_PREFERRED
            if (constraints.maxBpm != null) dynamics = DynamicsCurve.STEADY_FOCUS
        }
        val bpmMax = constraints.maxBpm?.let { minOf(directive.energyArc.bpmMax, it) } ?: directive.energyArc.bpmMax
        val bpmMin = minOf(directive.energyArc.bpmMin, bpmMax)

        return directive.copy(
            intentMode = mode,
            tasteBlend = tasteBlend,
            energyArc = directive.energyArc.copy(
                bpmMin = bpmMin,
                bpmMax = bpmMax,
                vocalPolicy = vocalPolicy,
                dynamicsCurve = dynamics,
            ),
            retrievalQueries = queries,
            constraints = constraints,
        )
    }
}

/**
 * Prompt builder for Stage 1 LLM Music Director and its single strict-schema retry.
 */
object DirectorPrompt {
    fun systemPrompt(): String = """
Ты — музыкальный директор Orpheus ИИ DJ 2.1.
Твоя задача — перевести запрос слушателя и контекст вкуса в СТРОГИЙ JSON формата DjDirective (без markdown-комментариев и без лишнего текста).

Схема JSON:
{
  "intentMode": "FRANCHISE_OST | EXPLICIT_THEME | MOOD_ACTIVITY | ARTIST_SEED | OPEN_FLOW",
  "tasteBlend": 0.0..1.0,
  "popularityTier": "MAINSTREAM_HITS | BALANCED | DEEP_CUTS",
  "energyArc": {
    "bpmMin": 60..200,
    "bpmMax": 60..200,
    "vocalPolicy": "INSTRUMENTAL_PREFERRED | SOFT_VOCALS | ANY",
    "dynamicsCurve": "STEADY_FOCUS | RAMP_UP | WAVE_PEAKS"
  },
  "retrievalQueries": ["3-5 точных поисковых запросов для альбомов, плейлистов и треков Spotify и YouTube Music"],
  "anchorPicks": [
    { "artist": "Имя артиста", "title": "Точное название известного трека" }
  ],
  "djLine": "Короткая живая подводка на русском языке (1-2 предложения, без шаблонных клише).",
  "sessionTitle": "Короткое название сессии (2-4 слова)"
}

Правила дирижирования:
1. FRANCHISE_OST (конкретное произведение — аниме, игра, фильм, сериал, конкретный OST/саундтрек или альбом, например "ОСТ Гачиакута", "саундтрек Cyberpunk 2077", "музыка из NieR:Automata"):
   - tasteBlend ДОЛЖЕН быть строго 0.0: НЕ подмешивай личные лайки и треки из других произведений.
   - popularityTier по умолчанию "BALANCED" (чтобы не отсеивать официальные альбомные треки), если пользователь не просит только главные хиты.
   - retrievalQueries: 3-5 точных запросов строго с названием этого произведения (на английском/ромадзи/оригинале + русском + имени композитора, если известно) и словами "Original Soundtrack" / "OST". НИКОГДА не подставляй названия других произведений или общие подборки.
   - anchorPicks: только реально существующие треки ИМЕННО этого произведения/альбома (1-4 трека). Если не уверен в точных названиях треков этого тайтла, оставь anchorPicks пустым [] и дай точные retrievalQueries — не выдумывай и не подменяй другими тайтлами.
2. EXPLICIT_THEME (широкий жанр, эпоха или общая тема без привязки к одному произведению):
   - tasteBlend ДОЛЖЕН быть низким (0.0..0.15): НЕ подмешивай сторонние личные лайки в тематический запрос.
   - Если в запросе есть "популярный", "хиты", "топ", "известные" -> popularityTier = "MAINSTREAM_HITS".
3. MOOD_ACTIVITY (например, "спокойный вайб", "лёгкая музыка под работу", "Драйв музыка", "Ночной чилл"):
   - Если пользователь НЕ просил смешивать со своим вкусом, держи tasteBlend низким/умеренным (0.15..0.35).
   - Для лёгкой/спокойной/рабочей/фокусной музыки: dynamicsCurve = "STEADY_FOCUS", vocalPolicy = "SOFT_VOCALS" или "INSTRUMENTAL_PREFERRED", bpmMin = 68..85, bpmMax = 106..118.
   - Для драйва/тренировки/энергии: dynamicsCurve = "RAMP_UP" или "WAVE_PEAKS", vocalPolicy = "ANY", bpmMin = 125..138, bpmMax = 165..180.
4. ARTIST_SEED: если пользователь назвал конкретного артиста, композитора или трек -> tasteBlend = 0.15..0.35 (или 0.0 при слове "только").
5. OPEN_FLOW (пустой запрос или "в моём духе", "новая волна", "под мой вкус"): tasteBlend = 0.80..0.95, опирайся на активный Остров вкуса и время суток.
6. retrievalQueries: 3-5 сильных запросов на языке каталога (английском/японском/русском), без посторонних шаблонных тайтлов.
7. anchorPicks: для общих тем/настроений 4-6 реально существующих оригинальных треков (никаких караоке, каверов, 8D, nightcore, slowed+reverb).
""".trimIndent()

    fun userPrompt(
        userPrompt: String,
        tasteContext: TastePromptContext,
        timeBucket: TimeBucket,
        previousWaveSummary: String? = null,
        islandRotationIndex: Int = 0,
    ): String = buildString {
        val cleanPrompt = userPrompt.trim()
        val constraints = PromptConstraintParser.parse(cleanPrompt)
        appendLine("Запрос пользователя: ${if (cleanPrompt.isEmpty()) "<OPEN_FLOW: свободная персональная волна>" else "\"$cleanPrompt\""}")
        appendLine("Время суток: ${timeBucket.ruLabel}")
        appendLine("Индекс ротации Острова вкуса: $islandRotationIndex")

        // Do NOT leak favorite artists into strict OST parsing (DJ.md §3.1)
        val allowTasteInPrompt = constraints.ostScope == null && !constraints.strictOnly
        if (allowTasteInPrompt) {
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
- "intentMode": одно из FRANCHISE_OST, EXPLICIT_THEME, MOOD_ACTIVITY, ARTIST_SEED, OPEN_FLOW
- "tasteBlend": число от 0.0 до 1.0
- "popularityTier": одно из MAINSTREAM_HITS, BALANCED, DEEP_CUTS
- "energyArc": { "bpmMin": int, "bpmMax": int, "vocalPolicy": "INSTRUMENTAL_PREFERRED|SOFT_VOCALS|ANY", "dynamicsCurve": "STEADY_FOCUS|RAMP_UP|WAVE_PEAKS" }
- "retrievalQueries": непустой массив из 3-5 строк для поиска альбомов и плейлистов
- "anchorPicks": массив из 4-6 объектов { "artist": "...", "title": "..." } (для FRANCHISE_OST допускается [], если нет уверенности в точных треках)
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

    fun parse(
        rawResponse: String,
        requireAnchors: Boolean = true,
        rawPrompt: String = "",
    ): DjDirective? {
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

        val allowZeroAnchorsForFranchise = intentMode == DjIntentMode.FRANCHISE_OST && retrievalQueries.isNotEmpty()
        if (requireAnchors && anchorPicks.isEmpty() && !allowZeroAnchorsForFranchise) return null
        if (anchorPicks.isEmpty() && retrievalQueries.isEmpty()) return null

        val djLine = obj.str("djLine")?.trim()?.takeIf { it.isNotBlank() }
            ?: defaultDjLine(intentMode)
        val sessionTitle = obj.str("sessionTitle")?.trim().orEmpty()

        val parsed = DjDirective(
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
        return if (rawPrompt.isNotBlank()) PromptConstraintParser.enforceOnDirective(parsed, rawPrompt) else parsed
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
        DjIntentMode.FRANCHISE_OST -> 0.0f
        DjIntentMode.EXPLICIT_THEME -> 0.15f
        DjIntentMode.ARTIST_SEED -> 0.30f
        DjIntentMode.MOOD_ACTIVITY -> 0.35f
        DjIntentMode.OPEN_FLOW -> 0.85f
    }

    private fun defaultDjLine(mode: DjIntentMode): String = when (mode) {
        DjIntentMode.FRANCHISE_OST -> "Собрал официальные треки и саундтреки строго по запрошенному произведению."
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
 * Deterministic safe fallback when LLM is unconfigured (keyless mode) or returns invalid JSON.
 * Always enforces [PromptConstraintParser] hard rules.
 */
object DirectorFallback {
    private val OST_HINT_RE = Regex("""(?<!\p{L})(ost|ост|осты|саундтрек\p{L}*|soundtrack\p{L}*|альбом\p{L}*|album\p{L}*|музыка\s+из|треки\s+из|песни\s+из)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val ANIME_RE = Regex("""(?<!\p{L})(аниме|anime|ost|ост|опенинг\p{L}*|opening|эндинг\p{L}*|j-?pop|j-?rock)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val POPULAR_RE = Regex("""(?<!\p{L})(популярн\p{L}*|хит\p{L}*|топ\p{L}*|лучш\p{L}*|известн\p{L}*|mainstream|top|hits)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val FOCUS_RE = Regex("""(?<!\p{L})(работ\p{L}*|фокус\p{L}*|учёб\p{L}*|учеб\p{L}*|лёгк\p{L}*|легк\p{L}*|вайб\p{L}*|спокойн\p{L}*|чилл\p{L}*|chill|lofi|lo-fi|focus|work|study|ambient)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val DRIVE_RE = Regex("""(?<!\p{L})(драйв\p{L}*|энерги\p{L}*|трениров\p{L}*|спорт\p{L}*|бег\p{L}*|кач\p{L}*|мощн\p{L}*|drive|workout|phonk|gym|hype)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val GENERIC_OST_WORDS = setOf(
        "ost", "ост", "осты", "саундтрек", "саундтреки", "саундтреков", "soundtrack", "soundtracks",
        "альбом", "альбомы", "album", "музыка", "музыку", "треки", "трек", "песни", "песня",
        "из", "к", "для", "по", "от", "from", "the", "of", "for", "только", "строго", "целиком", "порядку",
        "аниме", "anime", "игры", "игр", "игра", "game", "games", "фильма", "фильм", "movie", "сериала", "сериал", "series",
        "популярный", "популярные", "популярных", "лучшие", "лучший", "топ", "top", "best", "hits", "хиты",
        "опенинг", "опенинги", "opening", "openings", "эндинг", "эндинги", "ending", "endings",
    )

    internal fun extractFranchiseSubject(cleanPrompt: String): String? {
        val parsed = PromptConstraintParser.parse(cleanPrompt)
        if (parsed.ostScope == OstScope.OFFICIAL_SCORE || parsed.ostScope == OstScope.OPENINGS_ENDINGS) {
            return parsed.workSubject
        }
        if (!OST_HINT_RE.containsMatchIn(cleanPrompt)) return null
        val remaining = cleanPrompt
            .split(Regex("""[^\p{L}\p{N}:-]+"""))
            .map { it.trim() }
            .filter { it.isNotBlank() && it.lowercase(Locale.ROOT) !in GENERIC_OST_WORDS }
        val subject = remaining.joinToString(" ").trim()
        return subject.takeIf { it.length >= 2 }
    }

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
                constraints = SessionConstraints(),
            )
        }

        val constraints = PromptConstraintParser.parse(clean)
        val isFranchiseOst = constraints.ostScope == OstScope.OFFICIAL_SCORE ||
            constraints.ostScope == OstScope.OPENINGS_ENDINGS
        val isVibeExcludeOst = constraints.ostScope == OstScope.SIMILAR_VIBE_EXCLUDE_OST
        val isArtistStrict = constraints.requiredArtists.isNotEmpty()
        val isAnime = !isFranchiseOst && !isVibeExcludeOst && ANIME_RE.containsMatchIn(clean)
        val isPopular = POPULAR_RE.containsMatchIn(clean)
        val isFocus = FOCUS_RE.containsMatchIn(clean)
        val isDrive = DRIVE_RE.containsMatchIn(clean)

        val intentMode = when {
            isFranchiseOst -> DjIntentMode.FRANCHISE_OST
            isArtistStrict -> DjIntentMode.ARTIST_SEED
            isVibeExcludeOst -> DjIntentMode.EXPLICIT_THEME
            isAnime -> DjIntentMode.EXPLICIT_THEME
            isFocus || isDrive -> DjIntentMode.MOOD_ACTIVITY
            else -> partialDirective?.intentMode ?: DjIntentMode.EXPLICIT_THEME
        }

        val popularityTier = when {
            isFranchiseOst -> if (isPopular) PopularityTier.MAINSTREAM_HITS else PopularityTier.BALANCED
            isPopular || isAnime -> PopularityTier.MAINSTREAM_HITS
            else -> partialDirective?.popularityTier ?: PopularityTier.BALANCED
        }

        val tasteBlend = when (intentMode) {
            DjIntentMode.FRANCHISE_OST -> 0.0f
            DjIntentMode.ARTIST_SEED -> if (constraints.strictOnly) 0.0f else 0.30f
            DjIntentMode.EXPLICIT_THEME -> 0.10f
            DjIntentMode.MOOD_ACTIVITY -> 0.35f
            DjIntentMode.OPEN_FLOW -> 0.85f
        }

        val energyArc = when {
            constraints.requireInstrumental -> EnergyArc(
                bpmMin = 70,
                bpmMax = constraints.maxBpm ?: 118,
                vocalPolicy = VocalPolicy.INSTRUMENTAL_PREFERRED,
                dynamicsCurve = DynamicsCurve.STEADY_FOCUS,
            )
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
            isFranchiseOst || isAnime -> EnergyArc(
                bpmMin = 75,
                bpmMax = 170,
                vocalPolicy = VocalPolicy.ANY,
                dynamicsCurve = DynamicsCurve.WAVE_PEAKS,
            )
            else -> partialDirective?.energyArc ?: timeBucket.defaultEnergyArc()
        }

        val queries = partialDirective?.retrievalQueries?.ifEmpty { null }
            ?: when {
                constraints.workSubject != null && constraints.ostScope != null -> {
                    val baseQueries = PromptConstraintParser.workQueriesFor(constraints.workSubject, constraints.ostScope)
                    if (constraints.ostScope == OstScope.SIMILAR_VIBE_EXCLUDE_OST) baseQueries else (baseQueries + clean)
                }
                constraints.requiredArtists.isNotEmpty() -> {
                    val artist = constraints.requiredArtists.first()
                    listOf(artist, "$artist top tracks", "$artist album")
                }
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
                constraints.ostScope == OstScope.OFFICIAL_SCORE ->
                    if (constraints.fullOrder) "Официальный саундтрек по порядку дисков."
                    else "Собрал лучшие композиции официального саундтрека."
                constraints.ostScope == OstScope.OPENINGS_ENDINGS ->
                    "Официальные опенинги и эндинги по вашему запросу."
                constraints.ostScope == OstScope.SIMILAR_VIBE_EXCLUDE_OST ->
                    "Похожее по атмосфере звучание без исходного саундтрека."
                constraints.requiredArtists.isNotEmpty() ->
                    "Собрал треки ${constraints.requiredArtists.first()}."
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
            constraints = constraints,
        )
    }

    private fun TimeBucket.defaultEnergyArc(): EnergyArc = when (this) {
        TimeBucket.MORNING -> EnergyArc(90, 128, VocalPolicy.ANY, DynamicsCurve.RAMP_UP)
        TimeBucket.DAY -> EnergyArc(92, 134, VocalPolicy.SOFT_VOCALS, DynamicsCurve.WAVE_PEAKS)
        TimeBucket.EVENING -> EnergyArc(82, 125, VocalPolicy.SOFT_VOCALS, DynamicsCurve.WAVE_PEAKS)
        TimeBucket.NIGHT -> EnergyArc(72, 115, VocalPolicy.SOFT_VOCALS, DynamicsCurve.STEADY_FOCUS)
    }
}
