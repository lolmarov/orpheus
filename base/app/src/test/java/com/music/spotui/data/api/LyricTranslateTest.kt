package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
