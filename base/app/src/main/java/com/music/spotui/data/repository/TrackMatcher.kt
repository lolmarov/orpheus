package com.music.spotui.data.repository

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs

/**
 * Lightweight service-agnostic track descriptor used by [TrackMatcher] for cross-catalog matching
 * between Spotify and YouTube Music.
 */
data class MatchableTrack(
    val id: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationMs: Long = 0L,
)

/**
 * Pure Kotlin track matching engine between Spotify and YouTube Music.
 *
 * Normalizes titles and artist names (stripping `feat.` / `ft.`, parenthetical edition tags,
 * diacritics, and `- Topic` / `VEVO` channel suffixes), enforces a `±12s` duration tolerance when
 * both durations are known, and strictly rejects karaoke/cover/tribute/8D/nightcore/slowed/reverb
 * variants unless those terms appeared in the source track.
 */
object TrackMatcher {
    const val DURATION_TOLERANCE_MS = 12_000L

    private val VARIANT_PATTERNS: List<Regex> = listOf(
        Regex("""\bkaraok[eé]\b"""),
        Regex("""\binstrumental\s+cover\b"""),
        Regex("""\bcover(?:ed|s)?\b"""),
        Regex("""\binstrumental(?:e|s)?\b"""),
        Regex("""\btribute\b"""),
        Regex("""\b8d(?:\s*audio)?\b"""),
        Regex("""\bnightcore\b"""),
        Regex("""\bslowed(?:\s+down)?\b"""),
        Regex("""\breverb(?:ed)?\b"""),
        Regex("""\bsped[\s-]*up\b"""),
        Regex("""\bspeed[\s-]*up\b"""),
        Regex("""\bremix(?:es|ed)?\b"""),
        Regex("""\brmx\b"""),
        Regex("""\blive\b"""),
        Regex("""\bacoustic\b"""),
        Regex("""\bunplugged\b"""),
        Regex("""\bdemo\b"""),
        Regex("""\bvip\b"""),
        Regex("""\bextended\b"""),
        Regex("""\ba\s*capp?ella\b"""),
        Regex("""\bmash[\s-]*up\b"""),
        Regex("""\brework\b"""),
        Regex("""\bbootleg\b"""),
        Regex("""\b(?:club|dub|dance|dj)\s+mix\b"""),
        Regex("""\bкараоке\b"""),
        Regex("""\bкавер\b"""),
        Regex("""\bремикс\b"""),
        Regex("""\bминус(?:овка)?\b"""),
        Regex("""\bакустик[а]?\b"""),
    )

    private val FEAT_BRACKET_RE = Regex("""\s*[\(\[\{]\s*(?:feat|ft|featuring|with|prod\.?)\b[^)\]\}]*[\)\]\}]""", RegexOption.IGNORE_CASE)
    private val FEAT_TAIL_RE = Regex("""\s*\b(?:feat|ft|featuring)\.?\b.*""", RegexOption.IGNORE_CASE)
    private val BRACKETS_RE = Regex("""\([^()]*\)|\[[^\[\]]*\]|\{[^{}]*\}""")
    private val BRACKET_EDITION_NOISE_RE = Regex(
        """\b(?:official|music|video|audio|lyric(?:s)?|explicit|clean|remaster(?:ed)?|hd|hq|4k|version|edit|mono|stereo|single|album|radio|deluxe|expanded|special|anniversary|bonus|track|original\s+mix|original\s+(?:motion\s+picture\s+)?soundtrack|ost|topic|(?:19|20)\d{2})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val EDITION_NOISE_RE = Regex(
        """\b(?:official|music|video|audio|lyric(?:s)?|explicit|clean|remaster(?:ed)?|hd|hq|4k|version|edit|mono|stereo|(?:19|20)\d{2}\s+(?=remaster(?:ed)?)|(?<=remaster(?:ed)?\s)(?:19|20)\d{2})\b""",
        RegexOption.IGNORE_CASE,
    )
    private val ARTIST_SPLIT_RE = Regex("""\s*(?:,|;|&|×|\bx\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|•|·|/)\s*""", RegexOption.IGNORE_CASE)
    private val CHANNEL_SUFFIX_RE = Regex("""\s*-\s*topic$|(?<=.)vevo$""", RegexOption.IGNORE_CASE)
    private val COMBINING_MARKS_RE = Regex("""\p{M}+""")
    private val INNER_APOSTROPHE_RE = Regex("""(?<=\p{L})'(?=\p{L})""")
    private val NON_ALNUM_RE = Regex("""[^\p{L}\p{N}]+""")
    private val INSTALLMENT_RE = Regex("""\b(part|pt|vol(?:ume)?|chapter|ch|disc|cd|act|side)\.?\s*([0-9]+|[ivx]+)\b""")

    internal fun fold(raw: String): String =
        Normalizer.normalize(raw.replace('$', 's').replace('’', '\'').replace('‘', '\''), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS_RE, "")
            .lowercase(Locale.ROOT)
            .replace(INNER_APOSTROPHE_RE, "")

    private fun stripNoiseInsideBrackets(text: String): String {
        var cur = text
        var prev: String
        do {
            prev = cur
            cur = BRACKETS_RE.replace(cur) { match ->
                val inner = match.value.substring(1, match.value.length - 1)
                val cleanedInner = inner.replace(BRACKET_EDITION_NOISE_RE, " ")
                    .split(NON_ALNUM_RE)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
                if (cleanedInner.isBlank()) " " else " $cleanedInner "
            }
        } while (cur != prev)
        return cur
    }

    internal fun normalizeTitle(raw: String): String {
        val noFeatBrackets = fold(raw).replace(FEAT_BRACKET_RE, " ")
        val noFeat = noFeatBrackets.replace(FEAT_TAIL_RE, " ")
        val normalizedBrackets = stripNoiseInsideBrackets(noFeat)
        val cleaned = normalizedBrackets.replace(EDITION_NOISE_RE, " ")
        return cleaned.split(NON_ALNUM_RE)
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    internal fun normalizeArtists(raw: String): List<String> =
        fold(raw)
            .replace(CHANNEL_SUFFIX_RE, "")
            .split(ARTIST_SPLIT_RE)
            .map { part ->
                var cur = part
                var prev: String
                do {
                    prev = cur
                    cur = cur.replace(BRACKETS_RE, " ")
                } while (cur != prev)
                cur.split(NON_ALNUM_RE)
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
            }
            .filter { it.isNotBlank() }
            .distinct()

    internal fun variantBitmask(foldedText: String): Long {
        var mask = 0L
        for (i in VARIANT_PATTERNS.indices) {
            if (VARIANT_PATTERNS[i].containsMatchIn(foldedText)) {
                mask = mask or (1L shl i)
            }
        }
        return mask
    }

    internal fun extractInstallments(folded: String): Set<Pair<String, String>> =
        INSTALLMENT_RE.findAll(folded).map { m ->
            val kind = when (val rawKind = m.groupValues[1]) {
                "pt", "part" -> "part"
                "vol", "volume" -> "vol"
                "ch", "chapter" -> "ch"
                else -> rawKind
            }
            kind to m.groupValues[2]
        }.toSet()

    internal fun hasDisallowedVariant(source: MatchableTrack, candidate: MatchableTrack): Boolean {
        val srcText = fold("${source.title} ${source.artist} ${source.album}")
        val candText = fold("${candidate.title} ${candidate.artist} ${candidate.album}")
        if (VARIANT_PATTERNS.any { pattern -> pattern.containsMatchIn(candText) != pattern.containsMatchIn(srcText) }) {
            return true
        }
        return extractInstallments(srcText) != extractInstallments(candText)
    }

    internal fun durationCompatible(sourceMs: Long, candidateMs: Long): Boolean {
        if (sourceMs <= 0L || candidateMs <= 0L) return true
        return abs(sourceMs - candidateMs) <= DURATION_TOLERANCE_MS
    }

    internal fun artistMatches(source: MatchableTrack, candidate: MatchableTrack): Boolean {
        val srcArtists = normalizeArtists(source.artist)
        if (srcArtists.isEmpty()) return false
        val candArtists = normalizeArtists(candidate.artist)
        val candTitleFolded = normalizeTitle(candidate.title)

        // Exact / token-level match among parsed artist entries
        for (sa in srcArtists) {
            val sTokens = sa.split(' ').filter { it.isNotBlank() }
            if (sTokens.isEmpty()) continue
            if (candArtists.any { ca -> ca == sa || ca.split(' ').containsAll(sTokens) || sa.split(' ').containsAll(ca.split(' ')) && ca.isNotBlank() }) {
                return true
            }
            // YouTube sometimes places "Artist - Track" inside title when uploader is generic
            if (candTitleFolded.contains(sa)) return true
        }
        return false
    }

    internal fun titleMatches(source: MatchableTrack, candidate: MatchableTrack): Boolean {
        val srcNorm = normalizeTitle(source.title)
        val candNorm = normalizeTitle(candidate.title)
        if (srcNorm.isBlank() || candNorm.isBlank()) return false
        if (srcNorm == candNorm) return true

        val srcTokens = srcNorm.split(' ').filter { it.isNotBlank() }
        val candTokens = candNorm.split(' ').filter { it.isNotBlank() }
        if (srcTokens.isEmpty() || candTokens.isEmpty()) return false

        val srcSet = srcTokens.toSet()
        val candSet = candTokens.toSet()
        val intersection = srcSet.count { it in candSet }
        val union = (srcSet + candSet).size
        val jaccard = intersection.toDouble() / union.toDouble()
        val recall = intersection.toDouble() / srcSet.size.toDouble()
        return recall >= 0.85 && jaccard >= 0.65
    }

    /**
     * Scores [candidate] against [source], returning `null` if it fails any hard requirement
     * (anti-slop filter, `±12s` duration tolerance, artist match, or title match).
     */
    fun scoreMatch(source: MatchableTrack, candidate: MatchableTrack): Int? {
        if (candidate.id.isBlank()) return null
        if (hasDisallowedVariant(source, candidate)) return null
        if (!durationCompatible(source.durationMs, candidate.durationMs)) return null
        if (!artistMatches(source, candidate)) return null
        if (!titleMatches(source, candidate)) return null

        var score = 0
        val srcNorm = normalizeTitle(source.title)
        val candNorm = normalizeTitle(candidate.title)
        if (srcNorm == candNorm) score += 100 else score += 50

        val srcArtists = normalizeArtists(source.artist)
        val candArtists = normalizeArtists(candidate.artist)
        if (srcArtists.firstOrNull() != null && srcArtists.first() in candArtists) score += 30

        if (source.durationMs > 0L && candidate.durationMs > 0L) {
            val diff = abs(source.durationMs - candidate.durationMs)
            score += when {
                diff <= 2_000L -> 25
                diff <= 5_000L -> 15
                else -> 5
            }
        }
        return score
    }

    /** Returns the highest-scoring matching candidate for [source], or `null` when none passes. */
    fun findBestMatch(source: MatchableTrack, candidates: List<MatchableTrack>): MatchableTrack? =
        candidates.mapNotNull { c -> scoreMatch(source, c)?.let { s -> c to s } }
            .maxByOrNull { it.second }
            ?.first
}
