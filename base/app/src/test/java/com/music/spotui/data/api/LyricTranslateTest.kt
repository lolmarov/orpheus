package com.music.spotui.data.api

import com.music.spotui.ai.AiConfig
import com.music.spotui.ai.AiProvider
import com.music.spotui.ai.LlmClient
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class LyricTranslateTest {

    @Test
    fun parseGoogleSingleExtractsChunksAndSourceLanguage() {
        val raw = """[[["Первая строка\n","First line\n",null,null,10],["Вторая строка","Second line",null,null,10]],null,"en"]"""
        val parsed = LyricTranslate.parseGoogleSingle(raw)
        assertNotNull(parsed)
        assertEquals("Первая строка\nВторая строка", parsed!!.text)
        assertEquals("en", parsed.sourceLanguage)
    }

    @Test
    fun parseGoogleClients5ExtractsArrayPairs() {
        val raw = """[["Первая строка\nВторая строка","en"]]"""
        val parsed = LyricTranslate.parseGoogleClients5(raw)
        assertNotNull(parsed)
        assertEquals("Первая строка\nВторая строка", parsed!!.text)
        assertEquals("en", parsed.sourceLanguage)
    }

    @Test
    fun parseYandexExtractsTranslatedLinesAndSourceLang() {
        val raw = """{"code":200,"lang":"en-ru","nmt_code":200,"text":["Цветок в урагане\nТанцует под дождём"]}"""
        val parsed = LyricTranslate.parseYandex(raw)
        assertNotNull(parsed)
        assertEquals("Цветок в урагане\nТанцует под дождём", parsed!!.text)
        assertEquals("en", parsed.sourceLanguage)
    }

    @Test
    fun parseYandexRejectsNon200Code() {
        val raw = """{"code":403,"message":"Session is invalid"}"""
        assertNull(LyricTranslate.parseYandex(raw))
    }

    @Test
    fun parseBingExtractsTranslationAndDetectedLanguage() {
        val raw = """[{"detectedLanguage":{"language":"en","score":1.0},"translations":[{"text":"Строка 1\nСтрока 2","to":"ru"}]}]"""
        val parsed = LyricTranslate.parseBing(raw)
        assertNotNull(parsed)
        assertEquals("Строка 1\nСтрока 2", parsed!!.text)
        assertEquals("en", parsed.sourceLanguage)
    }

    @Test
    fun parseMyMemoryRejectsQuotaWarningAndParsesValidResponse() {
        val warn = """{"responseStatus":200,"responseData":{"translatedText":"MYMEMORY WARNING: YOU USED ALL AVAILABLE FREE TRANSLATIONS FOR TODAY."}}"""
        assertNull(LyricTranslate.parseMyMemory(warn))

        val ok = """{"responseStatus":200,"responseData":{"translatedText":"Привет\nМир","detectedLanguage":"en"}}"""
        val parsed = LyricTranslate.parseMyMemory(ok)
        assertNotNull(parsed)
        assertEquals("Привет\nМир", parsed!!.text)
        assertEquals("en", parsed.sourceLanguage)
    }

    @Test
    fun chunkLinesRespectsCharAndLineCaps() {
        val lines = List(25) { idx -> "Line $idx with some sample lyrics words" }
        val chunks = LyricTranslate.chunkLines(lines, maxChars = 150, maxLines = 10)
        assertTrue(chunks.size >= 3)
        assertEquals(lines, chunks.flatten())
        chunks.forEach { ch ->
            assertTrue(ch.size <= 10)
            assertTrue(ch.joinToString("\n").length <= 150)
        }
    }

    @Test
    fun providerFallbackCascadeHandlesBlankAndMusicalNoteLines() {
        val input = listOf("", "First line", "♪", "Second line", "   ")
        val p1 = object : LyricTranslate.Provider {
            override val name = "Google"
            override val maxChunkChars = 1000
            override val maxChunkLines = 50
            override fun translateChunk(lines: List<String>, targetLang: String) =
                LyricTranslate.ChunkAttempt.Failure(cooldown = true, reason = "http 429")
        }
        val p2 = object : LyricTranslate.Provider {
            override val name = "Yandex"
            override val maxChunkChars = 1000
            override val maxChunkLines = 50
            override fun translateChunk(lines: List<String>, targetLang: String): LyricTranslate.ChunkAttempt {
                assertEquals(listOf("First line", "Second line"), lines)
                return LyricTranslate.ChunkAttempt.Success("Первая строка\nВторая строка\n", "en")
            }
        }
        val cooldowns = mutableMapOf<String, Long>()
        var clock = 10_000L
        val res = LyricTranslate.translateLinesWithProviders(
            lines = input,
            targetLang = "ru",
            providers = listOf(p1, p2),
            cooldowns = cooldowns,
            nowMs = { clock },
        )
        assertNotNull(res)
        assertEquals(listOf("", "Первая строка", "", "Вторая строка", ""), res!!.lines)
        assertEquals("en", res.sourceLanguage)
        assertEquals("Yandex", res.provider)
        assertTrue((cooldowns["Google"] ?: 0L) > clock)
    }

    @Test
    fun misalignedProviderFallsBackToNextProviderWithExactLineCount() {
        val input = listOf("Line one", "Line two", "Line three")
        val merged = object : LyricTranslate.Provider {
            override val name = "MergedProvider"
            override val maxChunkChars = 1000
            override val maxChunkLines = 50
            override fun translateChunk(lines: List<String>, targetLang: String) =
                LyricTranslate.ChunkAttempt.Success("Строка один строка два строка три", "en")
        }
        val exact = object : LyricTranslate.Provider {
            override val name = "Bing"
            override val maxChunkChars = 1000
            override val maxChunkLines = 50
            override fun translateChunk(lines: List<String>, targetLang: String) =
                LyricTranslate.ChunkAttempt.Success("Строка 1\nСтрока 2\nСтрока 3", "en")
        }

        val res = LyricTranslate.translateLinesWithProviders(
            lines = input,
            targetLang = "ru",
            providers = listOf(merged, exact),
            cooldowns = mutableMapOf(),
        )
        assertNotNull(res)
        assertEquals("Bing", res!!.provider)
        assertEquals(listOf("Строка 1", "Строка 2", "Строка 3"), res.lines)
    }

    @Test
    fun returnsNullOnlyWhenAllProvidersFail() {
        val failing = object : LyricTranslate.Provider {
            override val name = "Down"
            override val maxChunkChars = 500
            override val maxChunkLines = 10
            override fun translateChunk(lines: List<String>, targetLang: String) =
                LyricTranslate.ChunkAttempt.Failure(cooldown = true, reason = "network")
        }
        assertNull(
            LyricTranslate.translateLinesWithProviders(
                lines = listOf("Flower in a hurricane"),
                targetLang = "ru",
                providers = listOf(failing),
                cooldowns = mutableMapOf(),
            ),
        )
    }

    @Test
    fun languageTagMappingsHandleChinesePortugueseIndonesianAndHebrew() {
        assertEquals("zh-CN", LyricTranslate.translatorTag("zh"))
        assertEquals("zh-TW", LyricTranslate.translatorTag("zh_TW"))
        assertEquals("zh-Hans", LyricTranslate.bingTag("zh-CN"))
        assertEquals("zh-Hant", LyricTranslate.bingTag("zh-HK"))
        assertEquals("zh", LyricTranslate.yandexTag("zh-TW"))
        assertEquals("pt-pt", LyricTranslate.bingTag("pt-PT"))
        assertEquals("pt-BR", LyricTranslate.myMemoryTag("pt"))
        assertEquals("id", LyricTranslate.translatorTag("in"))
        assertEquals("he", LyricTranslate.yandexTag("iw"))
    }

    @Test
    fun translateTrackLyricsPrefersHumanThenAiThenMachineAndCachesInLyricsTrV2() = runBlocking {
        val tempCache = Files.createTempDirectory("lyrics_tr_v2_test").toFile()
        try {
            val lines = listOf("I miss you", "♪", "Hold me close")
            val humanCalls = AtomicInteger(0)
            val machineCalls = AtomicInteger(0)

            // 1. Human hit wins immediately and writes to cacheDir/lyrics_tr_v2/.
            val humanRes = LyricTranslate.translateTrackLyrics(
                lines = lines,
                targetLang = "ru",
                title = "Test Song",
                artist = "Test Artist",
                humanEnabled = true,
                aiEnabled = true,
                aiConfig = AiConfig(),
                cacheDir = tempCache,
                humanTranslator = { l, _, _, _ ->
                    humanCalls.incrementAndGet()
                    assertEquals(lines, l)
                    HumanLyricsTranslate.HumanResult(
                        lines = listOf("Я скучаю по тебе", "", "Обними меня крепче"),
                        provider = "Genius",
                        sourceLanguage = "en",
                    )
                },
                machineTranslator = { _, _ ->
                    machineCalls.incrementAndGet()
                    null
                },
            )
            assertNotNull(humanRes)
            assertEquals(LyricTranslate.TranslationTier.HUMAN, humanRes!!.tier)
            assertEquals("Genius", humanRes.provider)
            assertEquals(listOf("Я скучаю по тебе", "", "Обними меня крепче"), humanRes.lines)
            assertEquals(1, humanCalls.get())
            assertEquals(0, machineCalls.get())
            assertTrue(File(tempCache, "lyrics_tr_v2").listFiles()?.isNotEmpty() == true)

            // 2. Second call hits disk cache without calling human/machine translators.
            val cachedRes = LyricTranslate.translateTrackLyrics(
                lines = lines,
                targetLang = "ru",
                title = "Test Song",
                artist = "Test Artist",
                humanEnabled = true,
                aiEnabled = true,
                aiConfig = AiConfig(),
                cacheDir = tempCache,
                humanTranslator = { _, _, _, _ ->
                    humanCalls.incrementAndGet()
                    null
                },
                machineTranslator = { _, _ ->
                    machineCalls.incrementAndGet()
                    null
                },
            )
            assertNotNull(cachedRes)
            assertEquals(LyricTranslate.TranslationTier.HUMAN, cachedRes!!.tier)
            assertEquals(1, humanCalls.get())
            assertEquals(0, machineCalls.get())
        } finally {
            tempCache.deleteRecursively()
        }
    }

    @Test
    fun contextualAiTranslatesSingleRequestAndFallsBackToMachineOnLineMismatch() = runBlocking {
        val tempCache = Files.createTempDirectory("lyrics_ai_test").toFile()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/v1/chat/completions") { exchange ->
                val reqBody = exchange.requestBody.bufferedReader().readText()
                val contentJson = if (reqBody.contains("BadCountSong")) {
                    // Returns only 1 line when 2 were requested -> must fall back to machine.
                    """{"sourceLanguage":"en","lines":["Только одна строка"]}"""
                } else {
                    """{"sourceLanguage":"en","lines":["Ты не одна","Сквозь тёмную ночь"]}"""
                }
                val payload = """
                    {"id":"chatcmpl-tr","choices":[{"index":0,"message":{"role":"assistant","content":${org.json.JSONObject.quote(contentJson)}}}]}
                """.trimIndent().toByteArray(Charsets.UTF_8)
                exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { it.write(payload) }
            }
            start()
        }
        val http = OkHttpClient()
        val llmClient = LlmClient(http)
        val aiCfg = AiConfig(
            provider = AiProvider.CUSTOM,
            baseUrl = "http://127.0.0.1:${server.address.port}/v1",
            apiKey = "sk-test",
            modelId = "deepseek-chat",
        )
        try {
            val lines = listOf("You are not alone", "", "Through the dark night")

            // Exact N -> N AI translation succeeds when human has no match.
            val aiRes = LyricTranslate.translateTrackLyrics(
                lines = lines,
                targetLang = "ru",
                title = "GoodSong",
                artist = "Artist",
                humanEnabled = true,
                aiEnabled = true,
                aiConfig = aiCfg,
                llmClient = llmClient,
                cacheDir = tempCache,
                humanTranslator = { _, _, _, _ -> null },
                machineTranslator = { _, _ ->
                    LyricTranslate.Result(listOf("m1", "", "m2"), "en", "Google Translate", LyricTranslate.TranslationTier.MACHINE)
                },
            )
            assertNotNull(aiRes)
            assertEquals(LyricTranslate.TranslationTier.AI, aiRes!!.tier)
            assertEquals("deepseek-chat", aiRes.provider)
            assertEquals("en", aiRes.sourceLanguage)
            assertEquals(listOf("Ты не одна", "", "Сквозь тёмную ночь"), aiRes.lines)

            // Line-count mismatch from LLM falls back cleanly to Machine.
            val fallbackRes = LyricTranslate.translateTrackLyrics(
                lines = lines,
                targetLang = "ru",
                title = "BadCountSong",
                artist = "Artist",
                humanEnabled = false,
                aiEnabled = true,
                aiConfig = aiCfg,
                llmClient = llmClient,
                cacheDir = tempCache,
                humanTranslator = { _, _, _, _ -> null },
                machineTranslator = { _, _ ->
                    LyricTranslate.Result(listOf("Вы не одни", "", "Сквозь ночь"), "en", "Google Translate", LyricTranslate.TranslationTier.MACHINE)
                },
            )
            assertNotNull(fallbackRes)
            assertEquals(LyricTranslate.TranslationTier.MACHINE, fallbackRes!!.tier)
            assertEquals("Google Translate", fallbackRes.provider)
            assertEquals(listOf("Вы не одни", "", "Сквозь ночь"), fallbackRes.lines)
            assertFalse(LyricTranslate.buildAiSystemPrompt("ru").isBlank())
        } finally {
            server.stop(0)
            http.dispatcher.executorService.shutdownNow()
            http.connectionPool.evictAll()
            tempCache.deleteRecursively()
        }
    }
}
