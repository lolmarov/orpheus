package com.music.spotui.ai

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LlmClientTest {

    private fun startServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit): HttpServer {
        return HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange -> handler(exchange) }
            start()
        }
    }

    private fun respondJson(exchange: com.sun.net.httpserver.HttpExchange, code: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(code, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    @Test
    fun `provider presets have expected official endpoints`() {
        assertEquals("https://api.deepseek.com/v1", AiProvider.DEEPSEEK.defaultBaseUrl)
        assertEquals("https://generativelanguage.googleapis.com/v1beta/openai", AiProvider.GEMINI.defaultBaseUrl)
        assertEquals("https://api.openai.com/v1", AiProvider.OPENAI.defaultBaseUrl)
        assertEquals("", AiProvider.CUSTOM.defaultBaseUrl)
    }

    @Test
    fun `fetchModels requests correct path and bearer auth across all 4 provider path shapes`() = runBlocking {
        val paths = mutableListOf<String>()
        val authHeaders = mutableListOf<String?>()
        val server = startServer { exchange ->
            paths += "${exchange.requestMethod} ${exchange.requestURI.path}"
            authHeaders += exchange.requestHeaders.getFirst("Authorization")
            respondJson(
                exchange,
                200,
                """{"object":"list","data":[{"id":"test-model","owned_by":"provider"}]}""",
            )
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val host = "http://127.0.0.1:${server.address.port}"
            val cases = listOf(
                "$host/v1" to "sk-deepseek-1", // DeepSeek shape
                "$host/v1beta/openai/" to "AIza-gemini-2", // Gemini OpenAI-compat shape with trailing slash
                "$host/v1" to "sk-openai-3", // OpenAI shape
                "$host/custom/proxy" to "sk-custom-4", // Custom URL shape
            )
            cases.forEach { (url, key) ->
                val result = client.fetchModels(url, key)
                assertTrue("Expected success for $url: ${result.exceptionOrNull()}", result.isSuccess)
                assertEquals(listOf("test-model"), result.getOrThrow().map { it.id })
            }
            assertEquals(
                listOf(
                    "GET /v1/models",
                    "GET /v1beta/openai/models",
                    "GET /v1/models",
                    "GET /custom/proxy/models",
                ),
                paths,
            )
            assertEquals(
                listOf(
                    "Bearer sk-deepseek-1",
                    "Bearer AIza-gemini-2",
                    "Bearer sk-openai-3",
                    "Bearer sk-custom-4",
                ),
                authHeaders,
            )
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `fetchModels normalizes gemini models prefix and deduplicates`() = runBlocking {
        val server = startServer { exchange ->
            respondJson(
                exchange,
                200,
                """
                {
                  "object": "list",
                  "data": [
                    { "id": "models/gemini-2.5-flash", "owned_by": "google" },
                    { "id": "models/gemini-2.5-pro", "owned_by": "google" },
                    { "id": "gemini-2.5-flash", "owned_by": "google" },
                    { "id": "deepseek-chat", "owned_by": "deepseek", "description": "DeepSeek Chat V3" }
                  ]
                }
                """.trimIndent(),
            )
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val res = client.fetchModels("http://127.0.0.1:${server.address.port}/v1beta/openai", "key").getOrThrow()
            assertEquals(listOf("gemini-2.5-flash", "gemini-2.5-pro", "deepseek-chat"), res.map { it.id })
            assertEquals("google", res[0].description)
            assertEquals("DeepSeek Chat V3", res[2].description)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `chatCompletionJson sends OpenAI payload with response_format and returns JSON`() = runBlocking {
        var capturedMethod = ""
        var capturedPath = ""
        var capturedAuth = ""
        var capturedBody = ""
        val server = startServer { exchange ->
            capturedMethod = exchange.requestMethod
            capturedPath = exchange.requestURI.path
            capturedAuth = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            capturedBody = exchange.requestBody.bufferedReader().readText()
            respondJson(
                exchange,
                200,
                """
                {
                  "id": "chatcmpl-1",
                  "choices": [
                    {
                      "index": 0,
                      "message": {
                        "role": "assistant",
                        "content": "{\"intentMode\":\"EXPLICIT_THEME\",\"djLine\":\"Аниме-хиты\"}"
                      }
                    }
                  ]
                }
                """.trimIndent(),
            )
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val config = AiConfig(
                provider = AiProvider.DEEPSEEK,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "sk-live-test",
                modelId = "deepseek-chat",
            )
            val result = client.chatCompletionJson(config, "sys", "ОСТ популярный из аниме")
            assertTrue(result.isSuccess)
            val parsed = Json.parseToJsonElement(result.getOrThrow()).jsonObject
            assertEquals("EXPLICIT_THEME", parsed["intentMode"]?.jsonPrimitive?.content)
            assertEquals("POST", capturedMethod)
            assertEquals("/v1/chat/completions", capturedPath)
            assertEquals("Bearer sk-live-test", capturedAuth)

            val reqJson = Json.parseToJsonElement(capturedBody).jsonObject
            assertEquals("deepseek-chat", reqJson["model"]?.jsonPrimitive?.content)
            assertEquals("json_object", reqJson["response_format"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
            assertEquals(2, reqJson["messages"]?.jsonArray?.size)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `chatCompletionJson unwraps markdown code block and retries without response_format on 400`() = runBlocking {
        val calls = AtomicInteger(0)
        val bodies = mutableListOf<String>()
        val server = startServer { exchange ->
            val count = calls.incrementAndGet()
            bodies += exchange.requestBody.bufferedReader().readText()
            if (count == 1) {
                respondJson(
                    exchange,
                    400,
                    """{"error":{"message":"Unsupported parameter: response_format json_object"}}""",
                )
            } else {
                respondJson(
                    exchange,
                    200,
                    """
                    {
                      "choices": [
                        {
                          "message": {
                            "role": "assistant",
                            "content": "Вот ваш план:\n```json\n{\"intentMode\": \"MOOD_ACTIVITY\", \"bpmMin\": 80}\n```\nПриятного прослушивания!"
                          }
                        }
                      ]
                    }
                    """.trimIndent(),
                )
            }
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val config = AiConfig(
                provider = AiProvider.CUSTOM,
                baseUrl = "http://127.0.0.1:${server.address.port}/v1",
                apiKey = "sk-proxy",
                modelId = "local-llama",
            )
            val jsonOut = client.chatCompletionJson(config, "system", "user").getOrThrow()
            assertEquals(2, calls.get())
            assertTrue("response_format" in bodies[0])
            assertFalse("response_format" in bodies[1])
            val parsed = Json.parseToJsonElement(jsonOut).jsonObject
            assertEquals("MOOD_ACTIVITY", parsed["intentMode"]?.jsonPrimitive?.content)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `fetchModels handles 401 unauthorized and 404 not found`() = runBlocking {
        val server = startServer { exchange ->
            when (exchange.requestURI.path) {
                "/unauth/models" -> respondJson(exchange, 401, """{"error":{"message":"Incorrect API key provided"}}""")
                else -> respondJson(exchange, 404, """{"error":{"message":"Not Found"}}""")
            }
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val r401 = client.fetchModels("$base/unauth", "bad-key")
            assertTrue(r401.isFailure)
            val ex401 = r401.exceptionOrNull() as? LlmHttpException
            assertNotNull(ex401)
            assertEquals(401, ex401?.statusCode)
            assertTrue(ex401!!.message.contains("Incorrect API key"))

            val r404 = client.fetchModels("$base/wrong", "ok-key")
            assertTrue(r404.isFailure)
            val ex404 = r404.exceptionOrNull() as? LlmHttpException
            assertNotNull(ex404)
            assertEquals(404, ex404?.statusCode)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `fetchModels fails with SocketTimeoutException on unresponsive server`() = runBlocking {
        val server = startServer { exchange ->
            Thread.sleep(600)
            respondJson(exchange, 200, """{"data":[{"id":"late"}]}""")
        }
        val http = OkHttpClient.Builder()
            .connectTimeout(150, TimeUnit.MILLISECONDS)
            .readTimeout(150, TimeUnit.MILLISECONDS)
            .build()
        val client = LlmClient(http)
        try {
            val result = client.fetchModels("http://127.0.0.1:${server.address.port}/v1", "sk-key")
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is SocketTimeoutException)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }

    @Test
    fun `filterModels searches id and description case-insensitively`() {
        val models = listOf(
            LlmModelInfo("deepseek-chat", "deepseek", "Fast general model"),
            LlmModelInfo("deepseek-reasoner", "deepseek", "Reasoning R1"),
            LlmModelInfo("gemini-2.5-flash", "google", "Multimodal fast"),
            LlmModelInfo("gpt-4o-mini", "openai", "Compact OpenAI"),
        )
        assertEquals(4, LlmClient.filterModels(models, "").size)
        assertEquals(listOf("gemini-2.5-flash"), LlmClient.filterModels(models, "FLASH google").map { it.id })
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), LlmClient.filterModels(models, "deep").map { it.id })
        assertTrue(LlmClient.filterModels(models, "claude").isEmpty())
    }

    @Test
    fun `extractJsonPayload handles direct JSON, fenced markdown, and prose fallback`() {
        assertEquals("""{"ok":true}""", LlmClient.extractJsonPayload("""{"ok":true}"""))
        assertEquals(
            """{"a":1}""",
            LlmClient.extractJsonPayload("Here is JSON:\n```json\n{\"a\":1}\n```"),
        )
        assertEquals(
            """{"b":2}""",
            LlmClient.extractJsonPayload("Result -> {\"b\":2} <- end"),
        )
        assertEquals(null, LlmClient.extractJsonPayload("no json here at all"))
    }

    @Test
    fun `fetchModels and chatCompletionJson rethrow CancellationException instead of wrapping failure`() = runBlocking {
        val server = startServer { exchange ->
            Thread.sleep(500)
            respondJson(exchange, 200, """{"data":[{"id":"m1"}]}""")
        }
        val http = OkHttpClient()
        val client = LlmClient(http)
        try {
            val base = "http://127.0.0.1:${server.address.port}/v1"
            val job1 = async { client.fetchModels(base, "sk-key") }
            delay(40)
            job1.cancel()
            var fetchCancelled = false
            try {
                job1.await()
            } catch (_: CancellationException) {
                fetchCancelled = true
            }
            assertTrue(fetchCancelled)

            val config = AiConfig(
                provider = AiProvider.OPENAI,
                baseUrl = base,
                apiKey = "sk-key",
                modelId = "gpt-4o-mini",
            )
            val job2 = async { client.chatCompletionJson(config, "sys", "usr") }
            delay(40)
            job2.cancel()
            var chatCancelled = false
            try {
                job2.await()
            } catch (_: CancellationException) {
                chatCancelled = true
            }
            assertTrue(chatCancelled)
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
        }
    }
}
