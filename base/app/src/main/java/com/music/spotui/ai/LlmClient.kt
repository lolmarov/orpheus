package com.music.spotui.ai

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Supported OpenAI-compatible LLM provider presets for Orpheus AI DJ (BYOK).
 */
enum class AiProvider(
    val id: String,
    val displayName: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
) {
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
    ),
    GEMINI(
        id = "gemini",
        displayName = "Gemini",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        defaultModel = "gemini-2.5-flash",
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
    ),
    CUSTOM(
        id = "custom",
        displayName = "Custom URL",
        defaultBaseUrl = "",
        defaultModel = "",
    );

    companion object {
        fun fromId(id: String?): AiProvider =
            entries.firstOrNull { it.id.equals(id?.trim(), ignoreCase = true) } ?: DEEPSEEK
    }
}

/**
 * Model entry returned by `GET /models` (or offline fallback hint when network is unavailable).
 */
@Immutable
data class LlmModelInfo(
    val id: String,
    val ownedBy: String = "",
    val description: String = "",
)

/**
 * Runtime & persisted configuration for [LlmClient].
 */
@Immutable
data class AiConfig(
    val provider: AiProvider = AiProvider.DEEPSEEK,
    val baseUrl: String = AiProvider.DEEPSEEK.defaultBaseUrl,
    val apiKey: String = "",
    val modelId: String = AiProvider.DEEPSEEK.defaultModel,
) {
    val isConfigured: Boolean
        get() = baseUrl.isNotBlank() && modelId.isNotBlank() &&
            (apiKey.isNotBlank() || provider == AiProvider.CUSTOM)
}

/**
 * HTTP failure from an OpenAI-compatible endpoint.
 */
class LlmHttpException(
    val statusCode: Int,
    override val message: String,
) : IOException(message)

/**
 * Universal OpenAI-compatible HTTP client supporting DeepSeek, Gemini OpenAI-compat,
 * OpenAI, and arbitrary custom proxies/local servers (`/models` and `/chat/completions`).
 */
open class LlmClient(
    private val http: OkHttpClient = defaultHttpClient(),
) {
    /**
     * Loads available models from `GET ${baseUrl.trimEnd('/')}/models` with Bearer auth.
     * Normalizes `models/...` prefixes (e.g. Gemini) and deduplicates entries.
     */
    open suspend fun fetchModels(baseUrl: String, apiKey: String): Result<List<LlmModelInfo>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val cleanBase = normalizeBaseUrl(baseUrl)
                require(cleanBase.startsWith("http://") || cleanBase.startsWith("https://")) {
                    "Некорректный Base URL: укажите http:// или https://"
                }
                val request = Request.Builder()
                    .url("$cleanBase/models")
                    .get()
                    .header("Accept", "application/json")
                    .apply {
                        val cleanKey = apiKey.trim()
                        if (cleanKey.isNotEmpty()) {
                            header("Authorization", "Bearer $cleanKey")
                        }
                    }
                    .build()

                val (code, body) = execute(request)
                if (code !in 200..299) {
                    throw LlmHttpException(code, formatHttpError(code, body))
                }
                val models = parseModelsResponse(body)
                if (models.isEmpty()) {
                    throw IllegalStateException("Сервер вернул пустой список моделей")
                }
                models
            }.onFailure { if (it is CancellationException) throw it }
        }

    /**
     * Executes `POST ${config.baseUrl.trimEnd('/')}/chat/completions` requesting JSON output.
     * Falls back to retrying without `response_format` if a custom proxy rejects it (HTTP 400),
     * and extracts JSON from markdown code blocks if the model wraps its reply.
     */
    open suspend fun chatCompletionJson(
        config: AiConfig,
        systemPrompt: String,
        userPrompt: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanBase = normalizeBaseUrl(config.baseUrl)
            require(cleanBase.startsWith("http://") || cleanBase.startsWith("https://")) {
                "Некорректный Base URL: укажите http:// или https://"
            }
            val model = config.modelId.trim()
            require(model.isNotEmpty()) { "Не выбрана модель ИИ" }

            val firstResponse = postChatCompletion(
                url = "$cleanBase/chat/completions",
                apiKey = config.apiKey,
                model = model,
                systemPrompt = systemPrompt,
                userPrompt = userPrompt,
                includeResponseFormat = true,
            )

            val responseBody = if (
                firstResponse.first == 400 &&
                shouldRetryWithoutResponseFormat(firstResponse.second)
            ) {
                val retry = postChatCompletion(
                    url = "$cleanBase/chat/completions",
                    apiKey = config.apiKey,
                    model = model,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    includeResponseFormat = false,
                )
                if (retry.first !in 200..299) {
                    throw LlmHttpException(retry.first, formatHttpError(retry.first, retry.second))
                }
                retry.second
            } else {
                if (firstResponse.first !in 200..299) {
                    throw LlmHttpException(
                        firstResponse.first,
                        formatHttpError(firstResponse.first, firstResponse.second),
                    )
                }
                firstResponse.second
            }

            val rawContent = extractAssistantContent(responseBody)
                ?: throw IllegalStateException("Пустой ответ от модели")
            extractJsonPayload(rawContent)
                ?: throw IllegalStateException("Ответ модели не содержит корректный JSON")
        }.onFailure { if (it is CancellationException) throw it }
    }

    private suspend fun postChatCompletion(
        url: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        includeResponseFormat: Boolean,
    ): Pair<Int, String> {
        val payload = buildJsonObject {
            put("model", model)
            put("temperature", 0.4)
            put(
                "messages",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("role", "system")
                            put("content", systemPrompt)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("role", "user")
                            put("content", userPrompt)
                        },
                    )
                },
            )
            if (includeResponseFormat) {
                put(
                    "response_format",
                    buildJsonObject {
                        put("type", "json_object")
                    },
                )
            }
        }

        val request = Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
            .header("Content-Type", "application/json")
            .apply {
                val cleanKey = apiKey.trim()
                if (cleanKey.isNotEmpty()) {
                    header("Authorization", "Bearer $cleanKey")
                }
            }
            .build()

        return execute(request)
    }

    private suspend fun execute(request: Request): Pair<Int, String> =
        suspendCancellableCoroutine { cont ->
            val call = http.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        if (cont.isActive) cont.resumeWithException(e)
                    }

                    override fun onResponse(call: Call, response: Response) {
                        response.use { res ->
                            val body = runCatching { res.body.string() }.getOrDefault("")
                            if (cont.isActive) cont.resume(res.code to body)
                        }
                    }
                },
            )
        }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val FENCE_REGEX = Regex("```(?:json|JSON)?\\s*([\\s\\S]*?)\\s*```")
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        val shared: LlmClient by lazy { LlmClient() }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()

        fun normalizeBaseUrl(raw: String): String =
            raw.trim().trimEnd('/')

        fun normalizeModelId(raw: String): String =
            raw.trim().removePrefix("models/").trim()

        /**
         * Parses OpenAI `GET /models` response (`data[].id`), plus `models[]` or top-level array
         * variants used by some OpenAI-compatible proxies.
         */
        fun parseModelsResponse(body: String): List<LlmModelInfo> {
            val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
            val array: JsonArray = when (root) {
                is JsonArray -> root
                is JsonObject -> root["data"] as? JsonArray
                    ?: root["models"] as? JsonArray
                    ?: return emptyList()
                else -> return emptyList()
            }
            val parsed = ArrayList<LlmModelInfo>(array.size)
            for (el in array) {
                when (el) {
                    is JsonPrimitive -> {
                        val id = normalizeModelId(el.contentOrNull.orEmpty())
                        if (id.isNotEmpty()) parsed += LlmModelInfo(id = id)
                    }
                    is JsonObject -> {
                        val rawId = el["id"]?.jsonPrimitive?.contentOrNull
                            ?: el["name"]?.jsonPrimitive?.contentOrNull
                            ?: continue
                        val id = normalizeModelId(rawId)
                        if (id.isEmpty()) continue
                        val ownedBy = el["owned_by"]?.jsonPrimitive?.contentOrNull.orEmpty().trim()
                        val desc = el["description"]?.jsonPrimitive?.contentOrNull?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: ownedBy
                        parsed += LlmModelInfo(id = id, ownedBy = ownedBy, description = desc)
                    }
                    else -> Unit
                }
            }
            return parsed.distinctBy { it.id }
        }

        /**
         * Extracts `choices[0].message.content` (string or multi-part text array).
         */
        fun extractAssistantContent(body: String): String? {
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            val choices = root["choices"] as? JsonArray ?: return null
            val first = choices.firstOrNull() as? JsonObject ?: return null
            val message = first["message"] as? JsonObject ?: return null
            val content = message["content"] ?: return null
            return when (content) {
                is JsonPrimitive -> content.contentOrNull
                is JsonArray -> content.mapNotNull { part ->
                    (part as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull
                }.joinToString("\n").takeIf { it.isNotBlank() }
                else -> null
            }
        }

        /**
         * Validates raw JSON or falls back to stripping markdown code fences / surrounding prose.
         */
        fun extractJsonPayload(raw: String): String? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null

            if ((trimmed.startsWith("{") || trimmed.startsWith("[")) && isValidJsonContainer(trimmed)) {
                return trimmed
            }

            FENCE_REGEX.findAll(trimmed).forEach { match ->
                val inner = match.groupValues[1].trim()
                if (isValidJsonContainer(inner)) return inner
            }

            val objStart = trimmed.indexOf('{')
            val objEnd = trimmed.lastIndexOf('}')
            if (objStart >= 0 && objEnd > objStart) {
                val slice = trimmed.substring(objStart, objEnd + 1)
                if (isValidJsonContainer(slice)) return slice
            }

            val arrStart = trimmed.indexOf('[')
            val arrEnd = trimmed.lastIndexOf(']')
            if (arrStart >= 0 && arrEnd > arrStart) {
                val slice = trimmed.substring(arrStart, arrEnd + 1)
                if (isValidJsonContainer(slice)) return slice
            }

            return null
        }

        private fun isValidJsonContainer(text: String): Boolean {
            val trimmed = text.trim()
            if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return false
            val element = runCatching { json.parseToJsonElement(trimmed) }.getOrNull() ?: return false
            return element is JsonObject || element is JsonArray
        }

        /**
         * Real-time search filter for the model picker screen (`09`).
         */
        fun filterModels(models: List<LlmModelInfo>, query: String): List<LlmModelInfo> {
            val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return models
            return models.filter { model ->
                val haystack = "${model.id} ${model.ownedBy} ${model.description}".lowercase()
                words.all { it in haystack }
            }
        }

        /**
         * Explicit offline-only fallback hints when the user has no network connectivity.
         * Never returned by [fetchModels].
         */
        fun offlineFallbackHints(provider: AiProvider): List<LlmModelInfo> = when (provider) {
            AiProvider.DEEPSEEK -> listOf(
                LlmModelInfo("deepseek-chat", "deepseek", "Офлайн-подсказка · DeepSeek Chat"),
                LlmModelInfo("deepseek-reasoner", "deepseek", "Офлайн-подсказка · DeepSeek Reasoner"),
            )
            AiProvider.GEMINI -> listOf(
                LlmModelInfo("gemini-2.5-flash", "google", "Офлайн-подсказка · Gemini Flash"),
                LlmModelInfo("gemini-2.5-pro", "google", "Офлайн-подсказка · Gemini Pro"),
            )
            AiProvider.OPENAI -> listOf(
                LlmModelInfo("gpt-4o-mini", "openai", "Офлайн-подсказка · GPT-4o Mini"),
                LlmModelInfo("gpt-4.1-mini", "openai", "Офлайн-подсказка · GPT-4.1 Mini"),
            )
            AiProvider.CUSTOM -> emptyList()
        }

        private fun shouldRetryWithoutResponseFormat(errorBody: String): Boolean {
            val lower = errorBody.lowercase()
            return "response_format" in lower || "json_object" in lower
        }

        internal fun formatHttpError(code: Int, body: String): String {
            val apiMsg = runCatching {
                json.parseToJsonElement(body).jsonObject["error"]
                    ?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
            }.getOrNull()?.takeIf { it.isNotBlank() }

            return when (code) {
                401, 403 -> apiMsg?.let { "Ошибка авторизации ($code): $it" }
                    ?: "Ошибка авторизации ($code): проверьте API-ключ"
                404 -> apiMsg?.let { "Эндпоинт не найден (404): $it" }
                    ?: "Эндпоинт не найден (404): проверьте Base URL"
                429 -> apiMsg?.let { "Лимит запросов (429): $it" }
                    ?: "Превышен лимит запросов (429)"
                else -> apiMsg?.let { "Ошибка сервера ($code): $it" }
                    ?: "Ошибка сервера ($code)"
            }
        }
    }
}
