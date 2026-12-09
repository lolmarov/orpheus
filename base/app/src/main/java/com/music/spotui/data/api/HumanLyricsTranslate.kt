package com.music.spotui.data.api

import android.util.Log
import com.music.spotui.data.DataSaver
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.util.concurrent.ConcurrentHashMap

/**
 * Fetches and strictly aligns human (manual) lyric translations from:
 * 1. LyricsTranslate.com
 * 2. Genius Translations (e.g. Genius Russian Translations)
 * 3. Amalgama-lab (for Russian targets)
 *
 * Anti-bot / Cloudflare / CAPTCHA responses are never bypassed: any blocked provider is skipped
 * immediately (with cooldown) so playback falls through cleanly to the next human source,
 * contextual AI translation, or machine translation fallback.
 *
 * Line alignment is strictly enforced: if a human translation is poetically reshaped and does
 * not align 1:1 with the timed original lines, it is rejected rather than breaking karaoke sync.
 */
object HumanLyricsTranslate {
    private const val TAG = "HumanLyricsTranslate"
    private const val BLOCK_COOLDOWN_MS = 5 * 60_000L
    private const val BROWSER_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    data class HumanResult(
        val lines: List<String>,
        val provider: String,
        val sourceLanguage: String? = null,
        val matchedUrl: String? = null,
    )

    internal data class HttpResult(
        val code: Int,
        val body: String,
        val contentType: String = "",
    )

    internal interface HttpFetcher {
        fun get(url: String, timeoutMs: Int = 8_000): HttpResult
    }

    internal sealed interface SourceAttempt {
        data class Hit(val result: HumanResult) : SourceAttempt
        data class Blocked(val reason: String) : SourceAttempt
        object Miss : SourceAttempt
    }

    private val cooldowns = ConcurrentHashMap<String, Long>()

    private val defaultFetcher = object : HttpFetcher {
        override fun get(url: String, timeoutMs: Int): HttpResult = runCatching {
            DataSaver.check()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", BROWSER_UA)
                setRequestProperty("Accept", "text/html,application/json;q=0.9,*/*;q=0.8")
                setRequestProperty("Accept-Language", "ru,en;q=0.9")
            }
            try {
                val code = conn.responseCode
                val contentType = conn.contentType.orEmpty()
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
                HttpResult(code, decodeResponseBytes(bytes, contentType), contentType)
            } finally {
                conn.disconnect()
            }
        }.getOrElse {
            logWarn("GET $url failed: ${it.message}")
            HttpResult(0, "")
        }
    }

    fun translate(
        originalLines: List<String>,
        title: String,
        artist: String,
        targetLang: String,
    ): HumanResult? = translateInternal(
        originalLines = originalLines,
        title = title,
        artist = artist,
        targetLang = targetLang,
        fetcher = defaultFetcher,
        cooldowns = cooldowns,
    )

    internal fun translateInternal(
        originalLines: List<String>,
        title: String,
        artist: String,
        targetLang: String,
        fetcher: HttpFetcher,
        cooldowns: MutableMap<String, Long> = ConcurrentHashMap(),
        nowMs: () -> Long = System::currentTimeMillis,
    ): HumanResult? {
        if (title.isBlank() || originalLines.isEmpty()) return null
        val payload = extractPayload(originalLines)
        if (payload.isEmpty()) return null

        val lang = baseLang(targetLang)
        val now = nowMs()

        val steps: List<Pair<String, () -> SourceAttempt>> = listOf(
            "LyricsTranslate" to { fetchFromLyricsTranslate(originalLines, title, artist, lang, fetcher) },
            "Genius" to { fetchFromGeniusTranslations(originalLines, title, artist, lang, fetcher) },
            "Amalgama-lab" to { fetchFromAmalgama(originalLines, title, artist, lang, fetcher) },
        )

        for ((name, call) in steps) {
            if ((cooldowns[name] ?: 0L) > now) continue
            when (val attempt = runCatching { call() }.getOrElse { SourceAttempt.Miss }) {
                is SourceAttempt.Hit -> {
                    logInfo("human translation hit via $name for '$title'")
                    return attempt.result
                }
                is SourceAttempt.Blocked -> {
                    cooldowns[name] = nowMs() + BLOCK_COOLDOWN_MS
                    logInfo("$name blocked (${attempt.reason}), skipping gracefully")
                }
                is SourceAttempt.Miss -> Unit
            }
        }
        return null
    }

    // ── 1. LyricsTranslate.com ───────────────────────────────────────────────────────────────

    private val ltSearchLinkRegex = Regex(
        """<a\b[^>]*href\s*=\s*["'](/(?:en|ru)/[^"'#?\s]+)["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val ltContainerRegex = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*\b(?:ltf|translate-node-text)\b[^"']*["'][^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val ltLineDivRegex = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*\bll-\d+[^"']*["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private fun fetchFromLyricsTranslate(
        originalLines: List<String>,
        title: String,
        artist: String,
        baseLang: String,
        fetcher: HttpFetcher,
    ): SourceAttempt {
        val langName = lyricsTranslateLangName(baseLang) ?: return SourceAttempt.Miss
        val q = URLEncoder.encode("${cleanSearchTitle(title)} ${primaryArtist(artist)}".trim(), "UTF-8")
        val searchUrl = "https://lyricstranslate.com/en/site-search?query=$q"
        val searchRes = fetcher.get(searchUrl, timeoutMs = 7_000)
        if (isBlockedResponse(searchRes.code, searchRes.body)) {
            return SourceAttempt.Blocked("http ${searchRes.code}")
        }
        if (searchRes.code !in 200..299 || searchRes.body.isBlank()) return SourceAttempt.Miss

        val candidates = parseLyricsTranslateSearch(searchRes.body, title, artist, langName)
        for (url in candidates.take(3)) {
            val pageRes = fetcher.get(url, timeoutMs = 8_000)
            if (isBlockedResponse(pageRes.code, pageRes.body)) {
                return SourceAttempt.Blocked("page http ${pageRes.code}")
            }
            if (pageRes.code !in 200..299 || pageRes.body.isBlank()) continue
            val parsedLines = parseLyricsTranslatePage(pageRes.body) ?: continue
            val aligned = alignHumanLines(originalLines, parsedLines) ?: continue
            return SourceAttempt.Hit(
                HumanResult(
                    lines = aligned,
                    provider = "LyricsTranslate",
                    matchedUrl = url,
                ),
            )
        }
        return SourceAttempt.Miss
    }

    internal fun parseLyricsTranslateSearch(
        html: String,
        title: String,
        artist: String,
        targetLangName: String,
    ): List<String> {
        val titleKey = LyricsMatch.key(cleanSearchTitle(title))
        val artistKey = LyricsMatch.key(primaryArtist(artist))
        if (titleKey.isEmpty()) return emptyList()

        val ranked = ArrayList<Pair<Int, String>>()
        for (match in ltSearchLinkRegex.findAll(html)) {
            val path = match.groupValues[1]
            if (path.contains("/site-search") || path.contains("/language/") ||
                path.contains("/translator/") || path.contains("/user/") ||
                path.contains("/artists/") || path.contains("/node/")
            ) {
                continue
            }
            val linkText = stripTags(match.groupValues[2])
            val combined = LyricsMatch.key("$path $linkText")
            if (!combined.contains(titleKey)) continue
            if (artistKey.isNotEmpty() && !combined.contains(artistKey)) continue

            val pathLower = path.lowercase()
            val textLower = linkText.lowercase()
            val langHit = pathLower.contains(targetLangName) ||
                textLower.contains(targetLangName) ||
                (targetLangName == "russian" && (textLower.contains("русск") || pathLower.startsWith("/ru/")))
            if (!langHit) continue

            val score = (if (pathLower.contains("translation") || pathLower.contains("perevod")) 2 else 0) +
                (if (pathLower.contains(targetLangName)) 2 else 0)
            val fullUrl = "https://lyricstranslate.com$path"
            ranked.add(score to fullUrl)
        }
        return ranked.sortedByDescending { it.first }.map { it.second }.distinct()
    }

    internal fun parseLyricsTranslatePage(html: String): List<String>? {
        val block = extractBalancedDiv(html, ltContainerRegex) ?: return null
        val divLines = ltLineDivRegex.findAll(block)
            .map { stripTags(it.groupValues[1]) }
            .toList()
        if (divLines.isNotEmpty()) return divLines
        return htmlBlockToLines(block).takeIf { it.isNotEmpty() }
    }

    // ── 2. Genius Translations ───────────────────────────────────────────────────────────────

    private val geniusContainer = Regex("<div[^>]*data-lyrics-container=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    private val geniusExcludeHeader = Regex("<div[^>]*data-exclude-from-selection=\"true\"[^>]*>", RegexOption.IGNORE_CASE)
    private val translationSuffix = Regex(
        """\s*[\(\[](?:русский\s+перевод|russian\s+translation|english\s+translation|traduction[^)\]]*|traducción[^)\]]*|übersetzung[^)\]]*|traduzione[^)\]]*|tradução[^)\]]*|перевод[^)\]]*)[\)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val artistSplitRegex = Regex("""\s+[—–-]\s+""")

    private fun fetchFromGeniusTranslations(
        originalLines: List<String>,
        title: String,
        artist: String,
        baseLang: String,
        fetcher: HttpFetcher,
    ): SourceAttempt {
        val hint = geniusSearchHint(baseLang) ?: return SourceAttempt.Miss
        val q = URLEncoder.encode("${cleanSearchTitle(title)} ${primaryArtist(artist)} $hint", "UTF-8")
        val searchRes = fetcher.get("https://genius.com/api/search/song?per_page=10&q=$q", timeoutMs = 6_500)
        if (isBlockedResponse(searchRes.code, searchRes.body)) {
            return SourceAttempt.Blocked("api http ${searchRes.code}")
        }
        if (searchRes.code !in 200..299 || searchRes.body.isBlank()) return SourceAttempt.Miss

        val candidates = parseGeniusTranslationCandidates(searchRes.body, title, artist, baseLang)
        for (url in candidates.take(3)) {
            val pageRes = fetcher.get(url, timeoutMs = 8_000)
            if (isBlockedResponse(pageRes.code, pageRes.body)) {
                return SourceAttempt.Blocked("page http ${pageRes.code}")
            }
            if (pageRes.code !in 200..299 || pageRes.body.isBlank()) continue
            val lines = parseGeniusLyricsHtml(pageRes.body) ?: continue
            val aligned = alignHumanLines(originalLines, lines) ?: continue
            return SourceAttempt.Hit(
                HumanResult(
                    lines = aligned,
                    provider = "Genius",
                    matchedUrl = url,
                ),
            )
        }
        return SourceAttempt.Miss
    }

    internal fun parseGeniusTranslationCandidates(
        jsonBody: String,
        title: String,
        artist: String,
        targetLang: String,
    ): List<String> {
        val root = runCatching { JSONObject(jsonBody) }.getOrNull() ?: return emptyList()
        val hits = root.optJSONObject("response")
            ?.optJSONArray("sections")
            ?.optJSONObject(0)
            ?.optJSONArray("hits")
            ?: return emptyList()

        val urls = ArrayList<String>()
        for (i in 0 until hits.length()) {
            val result = hits.optJSONObject(i)?.optJSONObject("result") ?: continue
            val candTitle = result.optString("title")
            val artistNames = result.optString("artist_names")
            val primary = result.optJSONObject("primary_artist")?.optString("name").orEmpty()
            val url = result.optString("url")
            if (url.isBlank()) continue
            if (isGeniusTranslationMatch(candTitle, artistNames, primary, title, artist, targetLang)) {
                urls.add(url)
            }
        }
        return urls.distinct()
    }

    internal fun isGeniusTranslationMatch(
        candTitle: String,
        artistNames: String,
        primaryArtist: String,
        title: String,
        artist: String,
        targetLang: String,
    ): Boolean {
        val combinedMeta = "$candTitle $artistNames $primaryArtist".lowercase()
        if (combinedMeta.contains("romaniz") || combinedMeta.contains("транскрип") || combinedMeta.contains("кириллиз")) {
            return false
        }
        if (!matchesGeniusTargetLanguage(combinedMeta, baseLang(targetLang))) return false

        val strippedTitle = candTitle.replace(translationSuffix, "").trim()
        val splitParts = artistSplitRegex.split(strippedTitle, limit = 2)
        val candTrackTitle: String
        val artistMatches: Boolean

        if (splitParts.size == 2) {
            val titleArtist = splitParts[0].trim()
            candTrackTitle = splitParts[1].trim()
            artistMatches = artistMatchesAny(artist, listOf(titleArtist, artistNames))
        } else {
            candTrackTitle = strippedTitle
            artistMatches = artistMatchesAny(artist, listOf(artistNames, primaryArtist))
        }
        if (!artistMatches) return false

        val wantKey = LyricsMatch.key(cleanSearchTitle(title))
        val gotKey = LyricsMatch.key(cleanSearchTitle(candTrackTitle))
        if (wantKey.isEmpty() || gotKey.isEmpty()) return false
        return gotKey == wantKey ||
            (wantKey.length >= 4 && gotKey.startsWith(wantKey)) ||
            (gotKey.length >= 4 && wantKey.startsWith(gotKey))
    }

    internal fun parseGeniusLyricsHtml(html: String): List<String>? {
        val parts = geniusContainer.findAll(html).mapNotNull { m ->
            val start = m.range.last + 1
            val end = divEnd(html, start)
            if (end >= 0) withoutGeniusHeaders(html.substring(start, end)) else null
        }.toList()
        if (parts.isEmpty()) return null
        val lines = parts.flatMap { htmlBlockToLines(it) }
        return lines.takeIf { it.isNotEmpty() }
    }

    private fun withoutGeniusHeaders(part: String): String {
        var out = part
        while (true) {
            val m = geniusExcludeHeader.find(out) ?: return out
            val end = divEnd(out, m.range.last + 1).takeIf { it >= 0 } ?: return out
            val close = out.indexOf('>', end).takeIf { it >= 0 } ?: return out
            out = out.removeRange(m.range.first, close + 1)
        }
    }

    // ── 3. Amalgama-lab (Russian only) ───────────────────────────────────────────────────────

    private val amalgamaPairRegex = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*\boriginal\b[^"']*["'][^>]*>(.*?)</div>\s*<div\b[^>]*class\s*=\s*["'][^"']*\btranslate\b[^"']*["'][^>]*>(.*?)</div>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private fun fetchFromAmalgama(
        originalLines: List<String>,
        title: String,
        artist: String,
        baseLang: String,
        fetcher: HttpFetcher,
    ): SourceAttempt {
        if (baseLang != "ru") return SourceAttempt.Miss
        val urls = amalgamaCandidateUrls(title, artist)
        for (url in urls) {
            val res = fetcher.get(url, timeoutMs = 7_500)
            if (isBlockedResponse(res.code, res.body)) {
                return SourceAttempt.Blocked("http ${res.code}")
            }
            if (res.code !in 200..299 || res.body.isBlank()) continue
            val pairs = parseAmalgamaPage(res.body)
            if (pairs.isEmpty()) continue
            val aligned = alignPairedLines(originalLines, pairs) ?: continue
            return SourceAttempt.Hit(
                HumanResult(
                    lines = aligned,
                    provider = "Amalgama-lab",
                    matchedUrl = url,
                ),
            )
        }
        return SourceAttempt.Miss
    }

    internal fun amalgamaCandidateUrls(title: String, artist: String): List<String> {
        val cleanTitle = cleanSearchTitle(title)
        val cleanArtist = primaryArtist(artist)
        val titleSlugs = amalgamaSlugVariants(cleanTitle)
        val artistSlugs = amalgamaSlugVariants(cleanArtist).flatMap { s ->
            if (s.startsWith("the_") && s.length > 4) listOf(s, s.removePrefix("the_")) else listOf(s)
        }.distinct()

        val urls = LinkedHashSet<String>()
        for (a in artistSlugs) {
            val first = a.firstOrNull() ?: continue
            val dir = if (first in 'a'..'z') first.toString() else "0-9"
            for (t in titleSlugs) {
                urls.add("https://www.amalgama-lab.com/songs/$dir/$a/$t.html")
                if (urls.size >= 4) return urls.toList()
            }
        }
        return urls.toList()
    }

    private fun amalgamaSlugVariants(raw: String): List<String> {
        val folded = LyricsMatch.fold(raw)
        val underscored = folded
            .replace("'", "_")
            .replace("’", "_")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        val joinedApostrophe = folded
            .replace("'", "")
            .replace("’", "")
            .replace(Regex("[^a-z0-9]+"), "_")
            .trim('_')
        return listOf(underscored, joinedApostrophe).filter { it.isNotEmpty() }.distinct()
    }

    internal fun parseAmalgamaPage(html: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for (m in amalgamaPairRegex.findAll(html)) {
            val orig = stripTags(m.groupValues[1]).replace(Regex("\\s+"), " ").trim()
            val tr = stripTags(m.groupValues[2]).replace(Regex("\\s+"), " ").trim()
            if (orig.isNotEmpty() || tr.isNotEmpty()) {
                out.add(orig to tr)
            }
        }
        return out
    }

    // ── Strict Line Alignment ────────────────────────────────────────────────────────────────

    private val sectionHeaderRegex = Regex("""^\[[^\]]{1,64}\]$""")
    private val multiSpaceRegex = Regex("""\s+""")

    internal fun alignHumanLines(
        originalLines: List<String>,
        translatedLines: List<String>,
    ): List<String>? {
        val idx = ArrayList<Int>()
        val payload = ArrayList<String>()
        originalLines.forEachIndexed { i, line ->
            val t = line.trim()
            if (t.isNotEmpty() && t != "♪") {
                idx.add(i)
                payload.add(t)
            }
        }
        if (payload.isEmpty()) return null

        val cleaned = cleanTranslatedLines(translatedLines)
        if (cleaned.size != payload.size) return null

        val changedCount = payload.indices.count { i ->
            val a = LyricsMatch.key(payload[i])
            val b = LyricsMatch.key(cleaned[i])
            cleaned[i].isNotBlank() && a != b
        }
        val minChanged = if (payload.size >= 4) (payload.size + 3) / 4 else 1
        if (changedCount < minChanged) return null

        val out = MutableList(originalLines.size) { "" }
        idx.forEachIndexed { j, lineIdx ->
            out[lineIdx] = cleaned[j]
        }
        return out
    }

    internal fun alignPairedLines(
        originalLines: List<String>,
        pairs: List<Pair<String, String>>,
    ): List<String>? {
        val cleanPairs = pairs.mapNotNull { (rawOrig, rawTr) ->
            val orig = rawOrig.replace(multiSpaceRegex, " ").trim()
            val tr = rawTr.replace(multiSpaceRegex, " ").trim()
            if (tr.isEmpty() || tr == "♪" || sectionHeaderRegex.matches(tr)) return@mapNotNull null
            if (isMetadataCreditLine(tr)) return@mapNotNull null
            orig to tr
        }
        if (cleanPairs.isEmpty()) return null

        val payload = extractPayload(originalLines)
        if (payload.isEmpty()) return null

        // Strategy A: exact 1:1 count match with plausibility check against paired originals.
        if (cleanPairs.size == payload.size) {
            val withOrig = cleanPairs.indices.filter { LyricsMatch.key(cleanPairs[it].first).isNotEmpty() }
            if (withOrig.isNotEmpty()) {
                val matchedOrig = withOrig.count { i ->
                    val pk = LyricsMatch.key(cleanPairs[i].first)
                    val ok = LyricsMatch.key(payload[i])
                    pk == ok || (pk.length >= 6 && ok.contains(pk)) || (ok.length >= 6 && pk.contains(ok))
                }
                if (matchedOrig * 5 < withOrig.size * 2) return null
            }
            return alignHumanLines(originalLines, cleanPairs.map { it.second })
        }

        // Strategy B: exact 100% key coverage for tracks where source omits/repeats chorus pairs.
        val pairByKey = HashMap<String, String>(cleanPairs.size)
        for ((orig, tr) in cleanPairs) {
            val k = LyricsMatch.key(orig)
            if (k.isNotEmpty() && !pairByKey.containsKey(k)) {
                pairByKey[k] = tr
            }
        }
        val keyedLines = payload.count { LyricsMatch.key(it).isNotEmpty() }
        if (keyedLines * 5 < payload.size * 4) return null
        val mapped = ArrayList<String>(payload.size)
        for (line in payload) {
            val k = LyricsMatch.key(line)
            val tr = if (k.isEmpty()) return null else pairByKey[k] ?: return null
            mapped.add(tr)
        }
        return alignHumanLines(originalLines, mapped)
    }

    internal fun cleanTranslatedLines(rawLines: List<String>): List<String> {
        val out = ArrayList<String>(rawLines.size)
        for (raw in rawLines) {
            val line = raw.replace('\u00A0', ' ').replace(multiSpaceRegex, " ").trim()
            if (line.isEmpty() || line == "♪" || line == "*" || line == "—" || line == "---") continue
            if (sectionHeaderRegex.matches(line)) continue
            if (isMetadataCreditLine(line)) continue
            out.add(line)
        }
        return out
    }

    private fun isMetadataCreditLine(line: String): Boolean {
        val l = line.lowercase()
        return l.startsWith("перевод:") ||
            l.startsWith("автор перевода:") ||
            l.startsWith("источник:") ||
            l.startsWith("submitted by ") ||
            l.startsWith("translation by ")
    }

    private fun extractPayload(lines: List<String>): List<String> =
        lines.map { it.trim() }.filter { it.isNotEmpty() && it != "♪" }

    // ── Anti-bot detection (skip gracefully, never bypass) ───────────────────────────────────

    internal fun isBlockedResponse(code: Int, body: String): Boolean {
        if (code == 403 || code == 429 || code == 503) return true
        if (body.isBlank()) return false
        val low = body.lowercase()
        return low.contains("cf-browser-verification") ||
            low.contains("challenge-platform") ||
            low.contains("/cdn-cgi/challenge") ||
            low.contains("just a moment...") ||
            low.contains("attention required! | cloudflare") ||
            low.contains("g-recaptcha") ||
            low.contains("hcaptcha") ||
            low.contains("showcaptcha")
    }

    // ── HTML & Language Utilities ──────────────────────────────────────────────────────────────

    private val metaCharsetRegex = Regex("""charset\s*=\s*["']?([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE)
    private val scriptStyleRegex = Regex("""<(script|style)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val breakTagRegex = Regex("""<(?:br\s*/?|/p\s*|/div\s*|/li\s*)>""", RegexOption.IGNORE_CASE)
    private val anyTagRegex = Regex("""<[^>]+>""")
    private val numericEntityRegex = Regex("""&#(x?[0-9A-Fa-f]+);""")

    internal fun decodeResponseBytes(bytes: ByteArray, contentType: String): String {
        if (bytes.isEmpty()) return ""
        val headerCharset = metaCharsetRegex.find(contentType)?.groupValues?.getOrNull(1)
        val headProbe = String(bytes, 0, minOf(bytes.size, 2048), Charsets.ISO_8859_1)
        val metaCharset = metaCharsetRegex.find(headProbe)?.groupValues?.getOrNull(1)
        val charsetName = (headerCharset ?: metaCharset ?: "UTF-8").trim()
        val charset = runCatching { Charset.forName(charsetName) }.getOrDefault(Charsets.UTF_8)
        return String(bytes, charset)
    }

    internal fun htmlBlockToLines(htmlFragment: String): List<String> {
        val noScripts = scriptStyleRegex.replace(htmlFragment, "")
        val withBreaks = breakTagRegex.replace(noScripts, "\n")
        val plain = decodeHtmlEntities(anyTagRegex.replace(withBreaks, ""))
        return plain.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }

    internal fun stripTags(htmlFragment: String): String {
        val noScripts = scriptStyleRegex.replace(htmlFragment, "")
        val withBreaks = breakTagRegex.replace(noScripts, " ")
        return decodeHtmlEntities(anyTagRegex.replace(withBreaks, ""))
    }

    internal fun decodeHtmlEntities(input: String): String {
        if ('&' !in input) return input
        var out = input
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&#039;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
            .replace("&mdash;", "—")
            .replace("&ndash;", "–")
            .replace("&laquo;", "«")
            .replace("&raquo;", "»")
            .replace("&hellip;", "…")
        out = numericEntityRegex.replace(out) { m ->
            val raw = m.groupValues[1]
            val code = if (raw.startsWith("x", ignoreCase = true)) {
                raw.drop(1).toIntOrNull(16)
            } else {
                raw.toIntOrNull(10)
            }
            if (code != null && code in 1..0x10FFFF) String(Character.toChars(code)) else m.value
        }
        return out
    }

    private fun extractBalancedDiv(html: String, openRegex: Regex): String? {
        val m = openRegex.find(html) ?: return null
        val start = m.range.last + 1
        val end = divEnd(html, start)
        return if (end >= 0) html.substring(start, end) else null
    }

    private fun divEnd(html: String, from: Int): Int {
        var depth = 1
        var i = from
        while (i < html.length) {
            when {
                html.startsWith("<div", i, ignoreCase = true) -> depth++
                html.startsWith("</div", i, ignoreCase = true) -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    private val featTitleRegex = Regex(
        """\s*[\(\[](?:feat\.?|ft\.?|with\s+|\d{4}\s+remaster|remaster(?:ed)?|radio\s+edit|album\s+version|single\s+version|deluxe|explicit|live|acoustic|mono|stereo)[^)\]]*[\)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val remasterRegex = Regex("""\s+[-–—]\s+(?:remaster(?:ed)?|radio\s+edit|live|acoustic|mono|stereo).*$""", RegexOption.IGNORE_CASE)

    private fun cleanSearchTitle(title: String): String =
        title.replace(featTitleRegex, "").replace(remasterRegex, "").trim()

    private fun primaryArtist(artist: String): String =
        artist.split(',', '&', '/').firstOrNull()?.trim().orEmpty()

    private fun artistMatchesAny(wantArtist: String, candidates: List<String>): Boolean {
        val wantParts = wantArtist.split(',', '&', '/').map { it.trim() }.filter { it.isNotEmpty() }
        if (wantParts.isEmpty()) return false
        val candParts = candidates.flatMap { it.split(',', '&', '/') }
            .map { it.replace(Regex("""\s*\([^)]*\)"""), "").trim() }
            .filter { it.isNotEmpty() }
        return wantParts.any { w ->
            val wk = LyricsMatch.key(w)
            wk.isNotEmpty() && candParts.any { c ->
                LyricsMatch.sameArtist(c, w) || LyricsMatch.key(c).contains(wk)
            }
        }
    }

    private fun baseLang(tag: String): String =
        tag.replace('_', '-').substringBefore('-').lowercase().ifBlank { "en" }

    private fun lyricsTranslateLangName(base: String): String? = when (base) {
        "ru" -> "russian"
        "en" -> "english"
        "es" -> "spanish"
        "de" -> "german"
        "fr" -> "french"
        "it" -> "italian"
        "pt" -> "portuguese"
        "uk" -> "ukrainian"
        "pl" -> "polish"
        "tr" -> "turkish"
        "ja" -> "japanese"
        "ko" -> "korean"
        "zh" -> "chinese"
        else -> null
    }

    private fun geniusSearchHint(base: String): String? = when (base) {
        "ru" -> "перевод"
        "en" -> "english translation"
        "es" -> "traducción"
        "fr" -> "traduction"
        "de" -> "übersetzung"
        "it" -> "traduzione"
        "pt" -> "tradução"
        "uk" -> "переклад"
        else -> null
    }

    private fun matchesGeniusTargetLanguage(combinedLower: String, base: String): Boolean = when (base) {
        "ru" -> combinedLower.contains("перевод") || combinedLower.contains("russian translation") || combinedLower.contains("genius russian")
        "en" -> combinedLower.contains("english translation") || combinedLower.contains("genius english translation")
        "es" -> combinedLower.contains("traducción") || combinedLower.contains("spanish translation")
        "fr" -> combinedLower.contains("traduction") || combinedLower.contains("french translation")
        "de" -> combinedLower.contains("übersetzung") || combinedLower.contains("german translation")
        "it" -> combinedLower.contains("traduzione") || combinedLower.contains("italian translation")
        "pt" -> combinedLower.contains("tradução") || combinedLower.contains("portuguese translation")
        "uk" -> combinedLower.contains("переклад") || combinedLower.contains("ukrainian translation")
        else -> false
    }

    private fun logInfo(msg: String) {
        runCatching { Log.i(TAG, msg) }
        runCatching { app.myspoti.host.android.Logbook.log("human-translate: $msg") }
    }

    private fun logWarn(msg: String) {
        runCatching { Log.w(TAG, msg) }
        runCatching { app.myspoti.host.android.Logbook.log("human-translate: $msg") }
    }
}
