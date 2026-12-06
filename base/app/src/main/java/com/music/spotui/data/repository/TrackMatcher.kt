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

    private val SLOP_PATTERNS: List<Regex> = listOf(
        Regex("""\bkaraok[eé]\b"""),
        Regex("""\binstrumental\s+cover\b"""),
        Regex("""\bcover(?:ed|s)?\b"""),
        Regex("""\binstrumental(?:e)?\b"""),
        Regex("""\btribute\b"""),
        Regex("""\b8d(?:\s*audio)?\b"""),
        Regex("""\bnightcore\b"""),
        Regex("""\bslowed\b"""),
        Regex("""\breverb\b"""),
        Regex("""\bsped\s*up\b"""),
    )

    private val FEAT_TAIL_RE = Regex("""\s*(?:[\(\[\{]?\b(?:feat|ft|featuring)\.?\b.*|[\(\[\{]\s*(?:with|prod\.?)\b[^)\]\}]*[\)\]\}])""", RegexOption.IGNORE_CASE)
    private val BRACKETS_RE = Regex("""\([^)]*\)|\[[^\]]*\]|\{[^}]*\}""")
    private val EDITION_NOISE_RE = Regex("""\b(?:official|music|video|audio|lyric(?:s)?|explicit|clean|remaster(?:ed)?|hd|hq|4k|version|edit|mono|stereo)\b""", RegexOption.IGNORE_CASE)
    private val ARTIST_SPLIT_RE = Regex("""\s*(?:,|;|&|×|\bx\b|\bfeat\.?\b|\bft\.?\b|\bfeaturing\b|•|·|/)\s*""", RegexOption.IGNORE_CASE)
    private val CHANNEL_SUFFIX_RE = Regex("""\s*-\s*topic$|(?<=.)vevo$""", RegexOption.IGNORE_CASE)

    internal fun fold(raw: String): String =
        Normalizer.normalize(raw.replace('$', 's').replace('’', '\'').replace('‘', '\''), Normalizer.Form.NFD)
            .replace(Regex("""\p{M}+"""), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("""(?<=\p{L})'(?=\p{L})"""), "")

    internal fun normalizeTitle(raw: String): String {
        val noFeat = fold(raw).replace(FEAT_TAIL_RE, " ")
        val noBrackets = noFeat.replace(BRACKETS_RE, " ")
        val cleaned = noBrackets.replace(EDITION_NOISE_RE, " ")
        return cleaned.split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.isNotBlank() }
            .joinToString(" ")
    }

    internal fun normalizeArtists(raw: String): List<String> =
        fold(raw)
            .replace(CHANNEL_SUFFIX_RE, "")
            .split(ARTIST_SPLIT_RE)
            .map { part ->
                part.replace(BRACKETS_RE, " ")
                    .split(Regex("""[^\p{L}\p{N}]+"""))
                    .filter { it.isNotBlank() }
                    .joinToString(" ")
            }
            .filter { it.isNotBlank() }
            .distinct()

    internal fun hasDisallowedVariant(source: MatchableTrack, candidate: MatchableTrack): Boolean {
        val srcText = fold("${source.title} ${source.artist} ${source.album}")
        val candText = fold("${candidate.title} ${candidate.artist} ${candidate.album}")
        return SLOP_PATTERNS.any { pattern ->
            pattern.containsMatchIn(candText) && !pattern.containsMatchIn(srcText)
        }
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
