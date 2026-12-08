package com.music.spotui.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.util.Locale

/**
 * Prompt builder for Stage 3.5 LLM Candidate Verifier / Reranker.
 */
object VerifierPrompt {
    fun systemPrompt(directive: DjDirective): String = buildString {
        appendLine("Ты — строгий верификатор и ранжировщик кандидатов (Stage 3.5) для Orpheus ИИ DJ 2.1.")
        appendLine("Твоя задача — оценить собранный список реальных треков СТРОГО относительно текстового запроса пользователя и вернуть ТОЛЬКО валидный JSON.")
        appendLine()
        appendLine("Формат ответа (строгий JSON без markdown и лишнего текста):")
        appendLine("""{ "verifiedIds": ["точный id лучшего трека", "id второго трека", ...] }""")
        appendLine()
        appendLine("Правила фильтрации и ранжирования:")
        when (directive.intentMode) {
            DjIntentMode.FRANCHISE_OST -> {
                appendLine("1. Режим FRANCHISE_OST: оставляй ТОЛЬКО треки, которые реально относятся к запрошенному произведению, саундтреку, композитору этого OST или его официальным опенингам/эндингам/альбомам.")
                appendLine("2. Жёстко ОТБРАСЫВАЙ треки из других аниме, игр, фильмов или случайных чартов, даже если они популярны.")
                appendLine("3. Если в списке нашлось меньше 8–10 подлинных треков этого произведения (например, 3–7), верни ТОЛЬКО их id — НИКОГДА не добивай список посторонними треками ради длины волны.")
            }
            DjIntentMode.MOOD_ACTIVITY -> {
                appendLine("1. Режим MOOD_ACTIVITY: строго проверяй соответствие заявленному настроению, энергии и стилю (title, artist, album, bpm/vocal подсказки).")
                appendLine("2. Для спокойного/лёгкого/фокусного вайба жёстко удаляй агрессивные, тяжёлые, кричащие, клубные, фонк/рэп или несочетаемые треки.")
                appendLine("3. Отсортируй оставленные треки от максимально точного попадания и плавного старта к завершению.")
            }
            DjIntentMode.EXPLICIT_THEME -> {
                appendLine("1. Режим EXPLICIT_THEME: оставляй только треки, точно попадающие в запрошенную тему/жанр/эпоху; отбрасывай случайный мейнстрим и нетематические треки.")
            }
            DjIntentMode.ARTIST_SEED -> {
                appendLine("1. Режим ARTIST_SEED: оставляй треки целевого артиста/композитора и действительно близкой сцены; удаляй несовместимых по стилю артистов.")
            }
            DjIntentMode.OPEN_FLOW -> {
                appendLine("1. Режим OPEN_FLOW: оставь лучшие, цельно звучащие вместе треки и отбрось явный мусор.")
            }
        }
        append("4. Используй ТОЛЬКО точные строки \"id\" из входного списка, не выдумывай новые id.")
    }

    fun userPrompt(
        originalPrompt: String,
        directive: DjDirective,
        candidates: List<CandidateTrack>,
    ): String {
        val candidatesJson = buildJsonArray {
            for ((index, cand) in candidates.withIndex()) {
                add(
                    buildJsonObject {
                        put("n", index + 1)
                        put("id", cand.id)
                        put("title", cand.title)
                        put("artist", cand.artist)
                        if (cand.album.isNotBlank()) {
                            put("album", cand.album)
                        }
                        put("src", compactSourceLabel(cand.sourceKind))
                        cand.audioProfile?.let { profile ->
                            put("bpm", profile.bpm.toInt())
                            put("vocal", "%.2f".format(Locale.ROOT, profile.meanVocalRisk))
                        }
                    },
                )
            }
        }
        return buildString {
            appendLine("Запрос пользователя: \"${originalPrompt.trim()}\"")
            appendLine(
                "Параметры волны: mode=${directive.intentMode.name}, " +
                    "vocalPolicy=${directive.energyArc.vocalPolicy.name}, " +
                    "bpm=${directive.energyArc.bpmMin}..${directive.energyArc.bpmMax}, " +
                    "dynamics=${directive.energyArc.dynamicsCurve.name}",
            )
            appendLine("Кандидаты (${candidates.size}):")
            appendLine(candidatesJson.toString())
            append("Верни JSON {\"verifiedIds\": [...]} с отфильтрованными и отранжированными id.")
        }
    }

    private fun compactSourceLabel(source: CandidateSource): String = when (source) {
        CandidateSource.ALBUM_MINED -> "ALBUM"
        CandidateSource.ANCHOR_RESOLVED -> "ANCHOR"
        CandidateSource.PLAYLIST_MINED -> "PLAYLIST"
        CandidateSource.SEARCH_TRACK -> "SEARCH"
        CandidateSource.CHART_MINED -> "CHART"
        CandidateSource.RECOMMENDED -> "REC"
        CandidateSource.RELATED_ARTIST -> "RELATED"
        CandidateSource.RADIO -> "RADIO"
        CandidateSource.YTM_SUPERMIX -> "SUPERMIX"
        CandidateSource.YTM_UP_NEXT -> "UP_NEXT"
        CandidateSource.TASTE_ISLAND_SEED -> "ISLAND"
    }
}

/**
 * Crash-safe parser for Stage 3.5 LLM verifier responses.
 * Returns `null` when the payload is invalid or resolves zero candidates so callers fall back safely.
 */
object CandidateVerifierParser {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val ARRAY_KEYS = listOf(
        "verifiedIds",
        "verified_ids",
        "verified",
        "selectedIds",
        "selected_ids",
        "rankedIds",
        "ranked_ids",
        "ids",
        "tracks",
    )

    fun parseVerifiedTracks(
        rawResponse: String,
        candidates: List<CandidateTrack>,
    ): List<CandidateTrack>? {
        if (candidates.isEmpty()) return null
        val payload = LlmClient.extractJsonPayload(rawResponse) ?: return null
        val root = runCatching { json.parseToJsonElement(payload) }.getOrNull() ?: return null

        val array: JsonArray = when (root) {
            is JsonArray -> root
            is JsonObject -> {
                val container = (root["verification"] as? JsonObject)
                    ?: (root["result"] as? JsonObject)
                    ?: root
                ARRAY_KEYS.firstNotNullOfOrNull { key -> container[key] as? JsonArray }
                    ?: return null
            }
            else -> return null
        }

        val byId = candidates.associateBy { it.id }
        val byUri = candidates.associateBy { it.uri }
        val seenIds = LinkedHashSet<String>()
        val resolved = ArrayList<CandidateTrack>(array.size)

        for (el in array) {
            val cand = resolveElement(el, byId, byUri, candidates) ?: continue
            if (seenIds.add(cand.id)) {
                resolved += cand
            }
        }
        return resolved.takeIf { it.isNotEmpty() }
    }

    private fun resolveElement(
        el: JsonElement,
        byId: Map<String, CandidateTrack>,
        byUri: Map<String, CandidateTrack>,
        candidates: List<CandidateTrack>,
    ): CandidateTrack? = when (el) {
        is JsonPrimitive -> {
            val raw = el.contentOrNull?.trim().orEmpty()
            byId[raw] ?: byUri[raw] ?: el.intOrNull?.let { n ->
                if (n in 1..candidates.size) candidates[n - 1] else null
            } ?: raw.toIntOrNull()?.let { n ->
                if (n in 1..candidates.size) candidates[n - 1] else null
            }
        }
        is JsonObject -> {
            val key = listOf("id", "trackId", "uri")
                .firstNotNullOfOrNull { k -> (el[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotBlank() } }
            val byKey = key?.let { byId[it] ?: byUri[it] }
            byKey ?: listOf("n", "index")
                .firstNotNullOfOrNull { k -> (el[k] as? JsonPrimitive)?.intOrNull }
                ?.let { n -> if (n in 1..candidates.size) candidates[n - 1] else null }
        }
        else -> null
    }
}

/**
 * Stage 3.5 LLM Candidate Verifier & Reranker.
 * Evaluates top candidates strictly against the user prompt via a fast second LLM call,
 * returning verified & ordered candidates or `null` to trigger deterministic fallback.
 */
class CandidateVerifier(
    private val llmClient: LlmClient,
) {
    suspend fun verifyAndRerank(
        config: AiConfig,
        userPrompt: String,
        directive: DjDirective,
        candidates: List<CandidateTrack>,
        maxCandidates: Int = DEFAULT_MAX_CANDIDATES,
    ): List<CandidateTrack>? {
        val cleanPrompt = userPrompt.trim()
        if (cleanPrompt.isEmpty() || candidates.isEmpty()) return null

        val shortlist = candidates.take(maxCandidates.coerceIn(1, MAX_CANDIDATES_LIMIT))
        val sys = VerifierPrompt.systemPrompt(directive)
        val usr = VerifierPrompt.userPrompt(cleanPrompt, directive, shortlist)

        val result = llmClient.chatCompletionJson(config, sys, usr)
        val raw = result.getOrNull() ?: return null
        return CandidateVerifierParser.parseVerifiedTracks(raw, shortlist)
    }

    companion object {
        const val DEFAULT_MAX_CANDIDATES = 32
        const val MAX_CANDIDATES_LIMIT = 40
    }
}
