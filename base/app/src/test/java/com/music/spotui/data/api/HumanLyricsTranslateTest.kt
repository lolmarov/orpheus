package com.music.spotui.data.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class HumanLyricsTranslateTest {

    @Test
    fun parseLyricsTranslateSearchAndPageExtractsAlignedLines() {
        val searchHtml = """
            <div class="search-results">
              <a href="/en/some-other-artist-track-russian">Other Artist - Track</a>
              <a href="/en/linkin-park-numb-russian">Linkin Park - Numb (Russian translation)</a>
            </div>
        """.trimIndent()
        val urls = HumanLyricsTranslate.parseLyricsTranslateSearch(
            html = searchHtml,
            title = "Numb",
            artist = "Linkin Park",
            targetLangName = "russian",
        )
        assertEquals(listOf("https://lyricstranslate.com/en/linkin-park-numb-russian"), urls)

        val pageHtml = """
            <div class="ltf">
              <div class="par">
                <div class="ll-0">[Куплет 1]</div>
                <div class="ll-1">Я устал быть тем, кого ты ждёшь</div>
                <div class="ll-2">Сбился с пути под давлением</div>
              </div>
            </div>
        """.trimIndent()
        val parsed = HumanLyricsTranslate.parseLyricsTranslatePage(pageHtml)
        assertNotNull(parsed)
        val aligned = HumanLyricsTranslate.alignHumanLines(
            originalLines = listOf("I'm tired of being what you want me to be", "", "Feeling so faithless, lost under the surface"),
            translatedLines = parsed!!,
        )
        assertEquals(
            listOf("Я устал быть тем, кого ты ждёшь", "", "Сбился с пути под давлением"),
            aligned,
        )
    }

    @Test
    fun parseGeniusTranslationCandidatesAndHtmlRejectsRomanizationsAndHeaders() {
        val json = """
            {
              "response": {
                "sections": [
                  {
                    "hits": [
                      {
                        "result": {
                          "title": "Linkin Park - Numb (Romanized)",
                          "artist_names": "Genius Romanizations",
                          "primary_artist": { "name": "Genius Romanizations" },
                          "url": "https://genius.com/Genius-romanizations-numb-lyrics"
                        }
                      },
                      {
                        "result": {
                          "title": "Linkin Park - Numb (Русский перевод)",
                          "artist_names": "Genius Russian Translations (Русский перевод)",
                          "primary_artist": { "name": "Genius Russian Translations (Русский перевод)" },
                          "url": "https://genius.com/Genius-russian-translations-linkin-park-numb-lyrics"
                        }
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val urls = HumanLyricsTranslate.parseGeniusTranslationCandidates(json, "Numb", "Linkin Park", "ru")
        assertEquals(
            listOf("https://genius.com/Genius-russian-translations-linkin-park-numb-lyrics"),
            urls,
        )

        val html = """
            <div data-lyrics-container="true" class="Lyrics__Container">
              <div data-exclude-from-selection="true">Перевод на русский</div>
              [Куплет 1]<br/>
              Я так устал быть тем,<br/>
              Кем ты хочешь меня видеть
            </div>
        """.trimIndent()
        val lines = HumanLyricsTranslate.parseGeniusLyricsHtml(html)
        assertNotNull(lines)
        val cleaned = HumanLyricsTranslate.cleanTranslatedLines(lines!!)
        assertEquals(listOf("Я так устал быть тем,", "Кем ты хочешь меня видеть"), cleaned)
    }

    @Test
    fun amalgamaCandidateUrlsAndWindows1251ParsingWork() {
        val urls = HumanLyricsTranslate.amalgamaCandidateUrls("Blinding Lights (Remastered)", "The Weeknd")
        assertTrue(urls.contains("https://www.amalgama-lab.com/songs/t/the_weeknd/blinding_lights.html"))
        assertTrue(urls.contains("https://www.amalgama-lab.com/songs/w/weeknd/blinding_lights.html"))

        val html = """
            <html><head><meta charset="windows-1251"></head><body>
            <div class="string_container">
              <div class="original">I've been tryna call</div>
              <div class="translate">Я пытался позвонить</div>
            </div>
            <div class="string_container">
              <div class="original">I've been on my own for long enough</div>
              <div class="translate">Я был один слишком долго</div>
            </div>
            </body></html>
        """.trimIndent()
        val cp1251 = Charset.forName("windows-1251")
        val decoded = HumanLyricsTranslate.decodeResponseBytes(html.toByteArray(cp1251), "text/html")
        val pairs = HumanLyricsTranslate.parseAmalgamaPage(decoded)
        assertEquals(2, pairs.size)
        val aligned = HumanLyricsTranslate.alignPairedLines(
            originalLines = listOf("I've been tryna call", "♪", "I've been on my own for long enough"),
            pairs = pairs,
        )
        assertEquals(listOf("Я пытался позвонить", "", "Я был один слишком долго"), aligned)
    }

    @Test
    fun poeticMismatchWithDifferentLineCountIsRejectedWithoutBreakingSync() {
        val original = listOf("Line one", "Line two", "Line three", "Line four")
        val poeticShort = listOf("Первая и вторая строки объединены", "Третья и четвёртая тоже")
        assertNull(HumanLyricsTranslate.alignHumanLines(original, poeticShort))

        val poeticLong = listOf("Раз", "Два", "Три", "Четыре", "Лишняя строка")
        assertNull(HumanLyricsTranslate.alignHumanLines(original, poeticLong))
    }

    @Test
    fun identicalUntranslatedLinesAreRejected() {
        val original = listOf("Hello darkness my old friend", "I've come to talk with you again", "Because a vision softly creeping", "Left its seeds while I was sleeping")
        assertNull(HumanLyricsTranslate.alignHumanLines(original, original))
    }

    @Test
    fun cloudflareBlockedAndMisalignedSourcesFallThroughToAmalgama() {
        val original = listOf("I've been tryna call", "I've been on my own")
        val fetcher = object : HumanLyricsTranslate.HttpFetcher {
            override fun get(url: String, timeoutMs: Int): HumanLyricsTranslate.HttpResult = when {
                "lyricstranslate.com" in url -> HumanLyricsTranslate.HttpResult(
                    code = 403,
                    body = "<html><title>Just a moment...</title><div class=\"cf-browser-verification\"></div></html>",
                )
                "genius.com/api/search" in url -> HumanLyricsTranslate.HttpResult(
                    code = 200,
                    body = """
                        {"response":{"sections":[{"hits":[{"result":{
                          "title":"The Weeknd - Blinding Lights (Русский перевод)",
                          "artist_names":"Genius Russian Translations",
                          "primary_artist":{"name":"Genius Russian Translations"},
                          "url":"https://genius.com/ru-blinding-lights"
                        }}]}]}}
                    """.trimIndent(),
                )
                "genius.com/ru-blinding-lights" in url -> HumanLyricsTranslate.HttpResult(
                    code = 200,
                    // 3 lines instead of 2 -> poetic mismatch, must be skipped!
                    body = """<div data-lyrics-container="true">Строка 1<br/>Строка 2<br/>Лишняя строка</div>""",
                )
                "amalgama-lab.com" in url -> HumanLyricsTranslate.HttpResult(
                    code = 200,
                    body = """
                        <div class="string_container"><div class="original">I've been tryna call</div><div class="translate">Я пытался позвонить</div></div>
                        <div class="string_container"><div class="original">I've been on my own</div><div class="translate">Я был один</div></div>
                    """.trimIndent(),
                )
                else -> HumanLyricsTranslate.HttpResult(404, "")
            }
        }
        val cooldowns = mutableMapOf<String, Long>()
        var now = 1_000L
        val res = HumanLyricsTranslate.translateInternal(
            originalLines = original,
            title = "Blinding Lights",
            artist = "The Weeknd",
            targetLang = "ru",
            fetcher = fetcher,
            cooldowns = cooldowns,
            nowMs = { now },
        )
        assertNotNull(res)
        assertEquals("Amalgama-lab", res!!.provider)
        assertEquals(listOf("Я пытался позвонить", "Я был один"), res.lines)
        assertTrue((cooldowns["LyricsTranslate"] ?: 0L) > now)
        assertFalse(HumanLyricsTranslate.isBlockedResponse(200, "<html>OK</html>"))
        assertTrue(HumanLyricsTranslate.isBlockedResponse(429, ""))
    }

    @Test
    fun decodeHtmlEntitiesDecodesAmpersandLastWithoutDoubleUnescaping() {
        assertEquals("&lt;tag&gt; &amp; &quot;quoted&quot;", HumanLyricsTranslate.decodeHtmlEntities("&amp;lt;tag&amp;gt; &amp;amp; &amp;quot;quoted&amp;quot;"))
        assertEquals("<b>You & I's \"test\"</b>", HumanLyricsTranslate.decodeHtmlEntities("&lt;b&gt;You &amp; I&#39;s &quot;test&quot;&lt;/b&gt;"))
    }
}
