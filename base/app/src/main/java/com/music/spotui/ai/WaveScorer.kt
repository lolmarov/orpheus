package com.music.spotui.ai

import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.TrackMatcher
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Familiarity bucket for free personal-flow selection (`dj-selection.js`).
 */
enum class DjFamiliarityBucket {
    FAMILIAR,
    NEAR,
    FAR,
}

/**
 * Immutable candidate row for deterministic selection ported from `docs/orpheus-plan/dj-selection.js`.
 */
data class DjSelectionRow(
    val id: String,
    val title: String,
    val artist: String,
    val key: String = id,
    val releaseId: String = "",
    val kind: TrackVersionKind = TrackVersionKind.ORIGINAL,
    val playable: Boolean = true,
    val affinity: Double = 0.0,
    val popularity: Double? = null,
    val focus: Double? = 0.5,
    val bucket: DjFamiliarityBucket = DjFamiliarityBucket.FAMILIAR,
    val disc: Int = 1,
    val pos: Int = 1,
    val background: Boolean = false,
    val liked: Boolean = false,
)

data class DjSkippedRow(
    val id: String,
    val reason: String,
)

data class DjSelectionOptions(
    val strict: Boolean = false,
    val full: Boolean = false,
    val releaseId: String = "",
    val mode: DjCharacterMode = DjCharacterMode.BALANCE,
    val seenKeys: Set<String> = emptySet(),
    val deniedIds: Set<String> = emptySet(),
    val limit: Int = Int.MAX_VALUE,
    val ambientPolicy: AmbientPolicy = AmbientPolicy.DEFAULT_SUPPRESS_BACKGROUND,
    val artistAvoidWindow: Int = 2,
)

data class DjSelectionResult(
    val picked: List<DjSelectionRow>,
    val skipped: List<DjSkippedRow>,
)

/**
 * Three-valued evaluator enforcing [SessionConstraints]:
 * [ConstraintMatch.UNKNOWN] NEVER passes strict requirements (`DJ.md` §3.4).
 */
object ConstraintEvaluator {
    private val OP_ED_TITLE_RE = Regex("""(?<!\p{L})(opening|ending|op\s*\d*|ed\s*\d*|опенинг|эндинг)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val INSTRUMENTAL_HINT_RE = Regex("""(?<!\p{L})(instrumental|инструментал|no\s+vocals?)(?!\p{L})""", RegexOption.IGNORE_CASE)
    private val AMBIGUOUS_ARTIST_CREDITS = setOf("", "unknown", "unknown artist", "various", "various artists")

    fun evaluate(
        candidate: CandidateTrack,
        constraints: SessionConstraints,
        confirmedReleaseIds: Set<String> = emptySet(),
    ): Pair<ConstraintMatch, String?> {
        if (!candidate.playable) return ConstraintMatch.NO to "unavailable"

        // 1. Version kind check (cover/live/remix/sped_up only when explicitly requested)
        val version = if (candidate.versionKind != TrackVersionKind.ORIGINAL) {
            candidate.versionKind
        } else {
            DefaultCatalogGateway.inferVersionKind(candidate.title, candidate.album)
        }
        when (version) {
            TrackVersionKind.KARAOKE -> return ConstraintMatch.NO to "karaoke"
            TrackVersionKind.COVER -> if (!constraints.allowCovers) return ConstraintMatch.NO to "cover"
            TrackVersionKind.LIVE -> if (!constraints.allowLive) return ConstraintMatch.NO to "live"
            TrackVersionKind.REMIX -> if (!constraints.allowRemixes) return ConstraintMatch.NO to "remix"
            TrackVersionKind.SPED_UP, TrackVersionKind.SLOWED -> if (!constraints.allowSpedUp) return ConstraintMatch.NO to "sped_up"
            TrackVersionKind.UNKNOWN -> if (constraints.isStrictBoundary) return ConstraintMatch.UNKNOWN to "unknown_version"
            TrackVersionKind.ORIGINAL -> Unit
        }

        // 2. Excluded artists (including featured credits in artist & title; ambiguous credit skipped)
        if (constraints.excludedArtists.isNotEmpty()) {
            val rawArtistFold = TrackMatcher.fold(candidate.artist).trim()
            if (rawArtistFold in AMBIGUOUS_ARTIST_CREDITS) {
                return ConstraintMatch.UNKNOWN to "ambiguous_artist_credit"
            }
            val artistTokens = TrackMatcher.normalizeArtists(candidate.artist) +
                listOf(rawArtistFold, TrackMatcher.fold(candidate.title))
            for (excluded in constraints.excludedArtists) {
                val exFold = TrackMatcher.fold(excluded).trim()
                if (exFold.length < 2) continue
                val exRe = Regex("""(?<!\p{L})${Regex.escape(exFold)}(?!\p{L})""")
                if (artistTokens.any { token -> exRe.containsMatchIn(token) }) {
                    return ConstraintMatch.NO to "excluded_artist"
                }
            }
        }

        // 3. Required artists (e.g. "Только 3 трека M83")
        if (constraints.requiredArtists.isNotEmpty()) {
            val candArtists = TrackMatcher.normalizeArtists(candidate.artist)
            val matched = constraints.requiredArtists.any { req ->
                val r = TrackMatcher.fold(req).trim()
                candArtists.any { ca -> ca == r || r in ca || ca in r }
            }
            if (!matched) return ConstraintMatch.NO to "wrong_artist"
        }

        // 4. Excluded works (e.g. "Как Гачиакута по вайбу, только без самого OST")
        if (constraints.excludedWorks.isNotEmpty()) {
            val haystack = TrackMatcher.fold("${candidate.title} ${candidate.album} ${candidate.releaseId} ${candidate.tags.joinToString(" ")}")
            if (constraints.excludedWorks.any { alias -> alias.length >= 2 && TrackMatcher.fold(alias) in haystack }) {
                return ConstraintMatch.NO to "excluded_work"
            }
        }

        // 5. OST scope rules
        when (constraints.ostScope) {
            OstScope.OFFICIAL_SCORE -> {
                if (candidate.isOpeningOrEnding && !candidate.isConfirmedOfficialRelease) {
                    return ConstraintMatch.NO to "op_ed_outside_album"
                }
                val effectiveReleases = confirmedReleaseIds + constraints.confirmedReleaseIds
                if (effectiveReleases.isNotEmpty()) {
                    val inRelease = candidate.releaseId in effectiveReleases || candidate.isConfirmedOfficialRelease
                    if (!inRelease) return ConstraintMatch.NO to "unconfirmed_release"
                }
            }
            OstScope.OPENINGS_ENDINGS -> {
                val haystack = "${candidate.title} ${candidate.album} ${candidate.tags.joinToString(" ")}"
                if (!candidate.isOpeningOrEnding && !OP_ED_TITLE_RE.containsMatchIn(haystack)) {
                    return ConstraintMatch.NO to "not_opening_ending"
                }
            }
            OstScope.SIMILAR_VIBE_EXCLUDE_OST, null -> Unit
        }

        // 6. Original release year range (checks originalReleaseYear ONLY, never reissueYear; UNKNOWN never passes)
        constraints.originalYearRange?.let { range ->
            val origYear = candidate.originalReleaseYear
                ?: return ConstraintMatch.UNKNOWN to "year_unknown"
            if (!range.contains(origYear)) return ConstraintMatch.NO to "year_out_of_range"
        }

        // 7. Strict instrumental / vocal-free check (UNKNOWN vocal status NEVER passes!)
        if (constraints.requireInstrumental) {
            when (candidate.hasVocals) {
                true -> return ConstraintMatch.NO to "has_vocals"
                false -> Unit
                null -> {
                    val profile = candidate.audioProfile
                    val text = "${candidate.title} ${candidate.tags.joinToString(" ")}"
                    when {
                        profile != null && profile.meanVocalRisk <= 0.25f -> Unit
                        profile != null && profile.meanVocalRisk >= 0.45f -> return ConstraintMatch.NO to "has_vocals"
                        INSTRUMENTAL_HINT_RE.containsMatchIn(text) -> Unit
                        else -> return ConstraintMatch.UNKNOWN to "vocal_unconfirmed"
                    }
                }
            }
        }

        // 8. Tempo bound when strict calm/instrumental constraint is set
        constraints.maxBpm?.let { maxBpm ->
            val bpm = candidate.audioProfile?.bpm
            if (bpm != null && bpm > maxBpm) {
                return ConstraintMatch.NO to "bpm_too_high"
            }
        }

        // 9. Explicit ambient exclusion ("без эмбиента")
        if (constraints.ambientPolicy == AmbientPolicy.EXCLUDE_AMBIENT && candidate.isBackgroundCue == true) {
            return ConstraintMatch.NO to "ambient_excluded"
        }

        return ConstraintMatch.YES to null
    }
}

/**
 * Deterministic Stage 3 & Stage 4 wave scorer and sequencer.
 *
 * Implements:
 * - Exact `dj-selection.js` selector (`selectDj`) for strict OST and 4 character modes
 * - Three-valued [ConstraintEvaluator] enforcement (taste/popularity NEVER override hard constraints)
 * - Position-independent OST ranking with ~2 standout : 1 deeper pacing & background cue suppression
 * - Anti-slop filtering, 7-day [AntiRepeatHistory], fast-skip suppression, and artist diversity window
 */
object WaveScorer {
    const val DEFAULT_WAVE_SIZE = 9
    const val MIN_WAVE_SIZE = 8
    const val MAX_WAVE_SIZE = 10
    const val ARTIST_WINDOW_SIZE = 6
    const val MAINSTREAM_POPULARITY_FLOOR = 0.35

    private val CHARACTER_PATTERNS = arrayOf(
        "ffnffnffnf", // FAMILIAR (0): 7 familiar, 3 near, 0 far
        "fnnfxnfnfx", // BALANCE  (1): 4 familiar, 4 near, 2 far
        "nnxnnfxnnx", // DISCOVERY(2): 1 familiar, 6 near, 3 far
    )

    private val HARD_SLOP_PATTERNS: List<Regex> = listOf(
        Regex("""\bkaraok[eé]\b"""),
        Regex("""\binstrumental\s+cover\b"""),
        Regex("""\bpiano\s+cover\b"""),
        Regex("""\bguitar\s+cover\b"""),
        Regex("""\bacoustic\s+cover\b"""),
        Regex("""\bcover(?:ed|s)?\b"""),
        Regex("""\btribute\b"""),
        Regex("""\b8d(?:\s*audio)?\b"""),
        Regex("""\bnightcore\b"""),
        Regex("""\bslowed\b"""),
        Regex("""\breverb\b"""),
        Regex("""\bsped\s*up\b"""),
        Regex("""\bchipmunk\b"""),
        Regex("""\bbass\s*boosted\b"""),
        Regex("""\blullaby\s+version\b"""),
        Regex("""\bringtone\b"""),
        Regex("""\bparody\b"""),
        Regex("""(?<!\p{L})кавер(?!\p{L})"""),
        Regex("""(?<!\p{L})караоке(?!\p{L})"""),
    )

    private val SINGLE_ARTIST_OR_ALBUM_RE = Regex(
        """(?<!\p{L})(альбом\w*|album\w*|композитор\w*|composer\w*|дискографи\w*|discography)(?!\p{L})""",
        RegexOption.IGNORE_CASE,
    )

    /**
     * Pure deterministic selector faithfully ported from `docs/orpheus-plan/dj-selection.js`.
     * Never mutates input rows.
     */
    fun selectDj(
        rows: List<DjSelectionRow>,
        opts: DjSelectionOptions = DjSelectionOptions(),
    ): DjSelectionResult {
        val picked = ArrayList<DjSelectionRow>()
        val skipped = ArrayList<DjSkippedRow>()
        val pool = ArrayList<DjSelectionRow>(rows.size)

        for (r in rows) {
            if (!r.playable) {
                skipped += DjSkippedRow(r.id, "unavailable")
                continue
            }
            if (r.key in opts.seenKeys) {
                skipped += DjSkippedRow(r.id, "played")
                continue
            }
            if (r.id in opts.deniedIds || r.key in opts.deniedIds) {
                skipped += DjSkippedRow(r.id, "rejected")
                continue
            }
            if (opts.strict) {
                if (r.releaseId != opts.releaseId || r.releaseId.isBlank() || opts.releaseId.isBlank() ||
                    r.kind != TrackVersionKind.ORIGINAL || r.disc <= 0 || r.pos <= 0
                ) {
                    skipped += DjSkippedRow(r.id, "unconfirmed")
                    continue
                }
            }
            pool += r
        }

        val seenKeys = HashSet<String>()
        val passed = ArrayList<DjSelectionRow>(pool.size)
        for (r in pool) {
            if (!seenKeys.add(r.key)) {
                skipped += DjSkippedRow(r.id, "duplicate")
                continue
            }
            passed += r
        }

        val lim = opts.limit.coerceAtLeast(0)

        fun isSuppressedBackground(r: DjSelectionRow): Boolean {
            if (!opts.strict || opts.full) return false
            return when (opts.ambientPolicy) {
                AmbientPolicy.EXCLUDE_AMBIENT -> r.background
                AmbientPolicy.ONLY_AMBIENT -> false
                AmbientPolicy.DEFAULT_SUPPRESS_BACKGROUND ->
                    r.background && !r.liked && (r.popularity ?: 0.5) < 0.7
            }
        }

        if (opts.strict) {
            fun strictScore(r: DjSelectionRow): Double =
                (r.popularity ?: 0.5) * 0.55 + (r.focus ?: 0.5) * 0.30 + r.affinity * 0.15

            val eligible = if (opts.full) passed.toMutableList() else passed.filterNot(::isSuppressedBackground).toMutableList()
            if (opts.full) {
                eligible.sortWith(compareBy<DjSelectionRow> { it.disc }.thenBy { it.pos })
                picked.addAll(eligible.take(lim))
            } else {
                eligible.sortWith(compareByDescending<DjSelectionRow> { strictScore(it) })
                // ~2 standout themes per 1 good deeper track when both buckets are populated (always starting with #1 strongest)
                val paced = paceStandoutAndDeeper(eligible, ::strictScore)
                picked.addAll(paced.take(lim))
            }
        } else {
            val avail = passed.toMutableList()
            val pat = if (opts.mode.id in 0..2) CHARACTER_PATTERNS[opts.mode.id] else null
            val window = opts.artistAvoidWindow.coerceAtLeast(1)

            while (avail.isNotEmpty() && picked.size < lim) {
                val recent = picked.takeLast(window).mapTo(HashSet()) { it.artist }
                val fresh = avail.filter { it.artist !in recent }
                val cands = if (fresh.isNotEmpty()) fresh else avail
                var best: DjSelectionRow? = null

                if (opts.mode == DjCharacterMode.POPULAR) {
                    fun popScore(r: DjSelectionRow): Double = 0.6 * (r.popularity ?: 0.5) + 0.4 * r.affinity
                    for (r in cands) {
                        if (best == null || popScore(r) > popScore(best)) best = r
                    }
                } else {
                    val bucketChar = pat!![picked.size % pat.length]
                    val targetBucket = when (bucketChar) {
                        'f' -> DjFamiliarityBucket.FAMILIAR
                        'n' -> DjFamiliarityBucket.NEAR
                        else -> DjFamiliarityBucket.FAR
                    }
                    val inBucket = cands.filter { it.bucket == targetBucket }
                    val src = if (inBucket.isNotEmpty()) inBucket else cands
                    for (r in src) {
                        if (best == null || r.affinity > best.affinity) best = r
                    }
                }
                if (best == null) break
                picked += best
                avail.remove(best)
            }
        }

        val pickedSet = picked.toHashSet()
        for (r in passed) {
            if (r !in pickedSet) {
                val reason = if (isSuppressedBackground(r)) "background" else "reserve"
                skipped += DjSkippedRow(r.id, reason)
            }
        }

        return DjSelectionResult(picked = picked, skipped = skipped)
    }

    /**
     * Paces non-full OST picks at ~2 standout themes (`pop >= 0.7`) per 1 good deeper track
     * while guaranteeing the single strongest theme always opens first.
     */
    private fun paceStandoutAndDeeper(
        sortedEligible: List<DjSelectionRow>,
        scoreFn: (DjSelectionRow) -> Double,
    ): List<DjSelectionRow> {
        val standouts = ArrayDeque(sortedEligible.filter { (it.popularity ?: 0.5) >= 0.70 })
        val deeper = ArrayDeque(sortedEligible.filter { (it.popularity ?: 0.5) < 0.70 })
        if (standouts.size < 2 || deeper.isEmpty()) return sortedEligible

        val out = ArrayList<DjSelectionRow>(sortedEligible.size)
        var slot = 0
        while (standouts.isNotEmpty() || deeper.isNotEmpty()) {
            val wantDeeper = (slot % 3 == 2) && deeper.isNotEmpty()
            val next = if (wantDeeper) {
                deeper.removeFirst()
            } else if (standouts.isNotEmpty()) {
                standouts.removeFirst()
            } else {
                deeper.removeFirst()
            }
            out += next
            slot++
        }
        return out
    }

    fun shouldEnforceArtistWindow(directive: DjDirective, prompt: String = ""): Boolean {
        if (directive.intentMode == DjIntentMode.FRANCHISE_OST) return false
        if (directive.intentMode == DjIntentMode.ARTIST_SEED) return false
        if (directive.constraints.requiredArtists.isNotEmpty()) return false
        if (SINGLE_ARTIST_OR_ALBUM_RE.containsMatchIn(prompt)) return false
        return true
    }

    data class PreparedWavePool(
        val scored: List<Pair<CandidateTrack, Double>>,
        val enforceArtistWindow: Boolean,
        val targetCount: Int,
        val characterMode: DjCharacterMode = DjCharacterMode.BALANCE,
    )

    private val AMATEUR_REMIX_RE = Regex("""\b(remix|bootleg|flip|mashup|edit)\b""")
    private val AGGRESSIVE_VOCAL_HINTS = listOf(
        "screamo", "deathcore", "metalcore", "hardcore", "phonk", "drill", "trap metal",
        "gangsta", "diss", "scream", "heavy metal", "death metal", "rage", "hardstyle",
    )
    private val SOFT_OR_INSTRUMENTAL_HINTS = listOf(
        "instrumental", "lofi", "lo-fi", "ambient", "acoustic", "piano", "chill",
        "soft", "study", "focus", "calm", "jazz", "strings",
    )

    fun isSlopTrack(
        candidate: CandidateTrack,
        prompt: String = "",
        anchors: List<AnchorPick> = emptyList(),
    ): Boolean {
        val candText = TrackMatcher.fold("${candidate.title} ${candidate.artist} ${candidate.album}")
        val allowedContext = TrackMatcher.fold(
            buildString {
                append(prompt)
                anchors.forEach { append(' ').append(it.title).append(' ').append(it.artist) }
            },
        )
        return HARD_SLOP_PATTERNS.any { pattern ->
            pattern.containsMatchIn(candText) && !pattern.containsMatchIn(allowedContext)
        }
    }

    fun passesPopularityFloor(
        candidate: CandidateTrack,
        tier: PopularityTier,
        prompt: String = "",
    ): Boolean {
        if (tier != PopularityTier.MAINSTREAM_HITS) return true
        val candText = TrackMatcher.fold("${candidate.title} ${candidate.album}")
        val promptFold = TrackMatcher.fold(prompt)
        if (AMATEUR_REMIX_RE.containsMatchIn(candText) &&
            !AMATEUR_REMIX_RE.containsMatchIn(promptFold) &&
            candidate.popularityScore < 0.50
        ) {
            return false
        }
        val floor = if (candidate.isResolvedAnchor) 0.30 else MAINSTREAM_POPULARITY_FLOOR
        return candidate.popularityScore >= floor
    }

    fun isExplicitSongRequest(candidate: CandidateTrack, prompt: String): Boolean {
        val cleanPrompt = TrackMatcher.normalizeTitle(prompt)
        if (cleanPrompt.length < 3) return false
        val normTitle = TrackMatcher.normalizeTitle(candidate.title)
        if (normTitle.length < 3) return false
        return normTitle == cleanPrompt || (normTitle.length >= 5 && normTitle in cleanPrompt)
    }

    internal fun estimatedVocalIntensity(candidate: CandidateTrack): Float {
        candidate.audioProfile?.let { return it.meanVocalRisk.coerceIn(0f, 1f) }
        if (candidate.hasVocals == false) return 0.05f
        if (candidate.hasVocals == true) return 0.75f
        val text = TrackMatcher.fold("${candidate.title} ${candidate.artist} ${candidate.album} ${candidate.tags.joinToString(" ")}")
        if (AGGRESSIVE_VOCAL_HINTS.any { it in text }) return 0.90f
        if (SOFT_OR_INSTRUMENTAL_HINTS.any { it in text }) return 0.18f
        return 0.45f
    }

    internal fun estimatedBpm(candidate: CandidateTrack): Double? {
        candidate.audioProfile?.bpm?.takeIf { it > 20.0 }?.let { return it }
        return null
    }

    internal fun estimatedEnergy(candidate: CandidateTrack): Double {
        val profile = candidate.audioProfile
        if (profile != null) {
            val bpmNorm = ((profile.bpm - 60.0) / 120.0).coerceIn(0.0, 1.0)
            val loudNorm = ((profile.loudnessDb + 24.0) / 20.0).coerceIn(0.0, 1.0)
            return 0.65 * bpmNorm + 0.35 * loudNorm
        }
        val text = TrackMatcher.fold("${candidate.title} ${candidate.tags.joinToString(" ")}")
        return when {
            AGGRESSIVE_VOCAL_HINTS.any { it in text } || "drive" in text || "workout" in text -> 0.82
            SOFT_OR_INSTRUMENTAL_HINTS.any { it in text } -> 0.25
            else -> 0.50
        }
    }

    fun scoreCandidate(
        candidate: CandidateTrack,
        directive: DjDirective,
        tasteMemory: TasteMemory,
        activeIsland: TasteIsland?,
        timeBucket: TimeBucket,
        prompt: String,
        nowMs: Long,
        hasLowVocalAlternatives: Boolean,
        characterMode: DjCharacterMode = DjCharacterMode.BALANCE,
    ): Double {
        var score = 0.0

        // 1. Source provenance & anchor alignment (ALBUM_MINED is strictly independent of track index/position!)
        score += when (candidate.sourceKind) {
            CandidateSource.ANCHOR_RESOLVED -> 28.0
            CandidateSource.ALBUM_MINED -> 26.0
            CandidateSource.CHART_MINED -> 20.0
            CandidateSource.PLAYLIST_MINED -> 18.0 - ((candidate.playlistPosition ?: 0).coerceAtMost(20) * 0.4)
            CandidateSource.RECOMMENDED -> 14.0
            CandidateSource.RELATED_ARTIST -> 13.0
            CandidateSource.RADIO -> 13.0
            CandidateSource.YTM_SUPERMIX -> 12.0
            CandidateSource.YTM_UP_NEXT -> 12.0
            CandidateSource.TASTE_ISLAND_SEED -> 11.0
            CandidateSource.SEARCH_TRACK -> 8.0 - ((candidate.playlistPosition ?: 0).coerceAtMost(10) * 0.5)
        }

        // 2. Popularity alignment (absent popularitySignal uses neutral 0.5 — never penalized as 0)
        val popVal = candidate.popularitySignal ?: candidate.popularityScore
        val popBoost = if (directive.intentMode == DjIntentMode.OPEN_FLOW && characterMode == DjCharacterMode.POPULAR) {
            popVal * 34.0
        } else when (directive.popularityTier) {
            PopularityTier.MAINSTREAM_HITS -> popVal * 32.0
            PopularityTier.BALANCED -> popVal * 16.0
            PopularityTier.DEEP_CUTS -> (1.0 - popVal * 0.5) * 14.0
        }
        score += popBoost

        // 3. Query / theme token relevance
        val queryTokens = (directive.retrievalQueries + listOf(prompt))
            .flatMap { TrackMatcher.normalizeTitle(it).split(' ') }
            .filter { it.length >= 3 }
            .distinct()
        if (queryTokens.isNotEmpty()) {
            val candText = TrackMatcher.fold("${candidate.title} ${candidate.artist} ${candidate.album} ${candidate.tags.joinToString(" ")}")
            val hits = queryTokens.count { it in candText }
            score += min(12.0, hits * 2.5)
        }

        // 4. Energy Arc & :automix profile scoring
        val arc = directive.energyArc
        val bpm = estimatedBpm(candidate)
        if (bpm != null) {
            val dist = when {
                bpm < arc.bpmMin -> arc.bpmMin - bpm
                bpm > arc.bpmMax -> bpm - arc.bpmMax
                else -> 0.0
            }
            if (dist == 0.0) {
                score += 18.0
            } else {
                score -= min(28.0, dist * 0.65)
            }
        }

        val vocal = estimatedVocalIntensity(candidate)
        when (arc.vocalPolicy) {
            VocalPolicy.INSTRUMENTAL_PREFERRED -> {
                if (vocal <= 0.30f) score += 16.0
                else if (vocal >= 0.65f) score -= if (hasLowVocalAlternatives) 45.0 else 18.0
                else score -= vocal * 8.0
            }
            VocalPolicy.SOFT_VOCALS -> {
                if (vocal <= 0.50f) score += 12.0
                else if (vocal >= 0.70f) score -= if (hasLowVocalAlternatives) 40.0 else 15.0
            }
            VocalPolicy.ANY -> Unit
        }

        if (arc.dynamicsCurve == DynamicsCurve.STEADY_FOCUS) {
            val profile = candidate.audioProfile
            if (profile != null) {
                if (profile.steady) score += 6.0
                if (profile.loudnessDb > -6.0) score -= 8.0
            }
        } else if (arc.dynamicsCurve == DynamicsCurve.RAMP_UP) {
            score += estimatedEnergy(candidate) * 10.0
        }

        // 5. Passive TasteMemory & TasteIsland blend scaled strictly by tasteBlend (0 for strict OST)
        val blend = if (directive.intentMode == DjIntentMode.FRANCHISE_OST || directive.constraints.strictOnly) 0.0
        else directive.tasteBlend.coerceIn(0f, 1f).toDouble()
        val allowIslandBoost = directive.intentMode == DjIntentMode.OPEN_FLOW ||
            CandidateRetriever.hasExplicitPersonalBlendCue(prompt)
        if (blend > 0.0) {
            val artistAff = tasteMemory.artistAffinity(candidate.artist, timeBucket, nowMs)
            val trackAff = tasteMemory.trackAffinity(candidate.id, candidate.artist, candidate.title, nowMs)
            val tagAff = tasteMemory.tagAffinity(candidate.tags)
            val islandBoost = if (allowIslandBoost && activeIsland != null && activeIsland.topArtists.any { ia ->
                    val normIa = TrackMatcher.normalizeArtists(ia).firstOrNull().orEmpty()
                    val candArtists = TrackMatcher.normalizeArtists(candidate.artist)
                    normIa.isNotEmpty() && candArtists.any { it == normIa }
                }
            ) 10.0 else 0.0
            score += blend * (artistAff * 18.0 + trackAff * 10.0 + tagAff * 8.0 + islandBoost)
        }

        return score
    }

    /**
     * Filters, evaluates hard constraints, deduplicates, and scores a candidate pool.
     */
    fun prepareCandidates(
        candidates: List<CandidateTrack>,
        directive: DjDirective,
        tasteMemory: TasteMemory,
        activeIsland: TasteIsland? = null,
        timeBucket: TimeBucket = TimeBucket.current(),
        prompt: String = "",
        excludeTrackKeys: Set<String> = emptySet(),
        waveSize: Int = DEFAULT_WAVE_SIZE,
        nowMs: Long = System.currentTimeMillis(),
        characterMode: DjCharacterMode = DjCharacterMode.BALANCE,
        confirmedReleaseIds: Set<String> = emptySet(),
        rejectedTrackKeys: Set<String> = emptySet(),
    ): PreparedWavePool {
        val constraints = directive.constraints
        val finiteLimit = constraints.finiteLimit
        val targetCount = when {
            finiteLimit != null && finiteLimit > 0 -> finiteLimit
            constraints.fullOrder -> candidates.size.coerceAtLeast(1)
            else -> waveSize.coerceIn(MIN_WAVE_SIZE, MAX_WAVE_SIZE)
        }
        val enforceArtistWindow = shouldEnforceArtistWindow(directive, prompt)

        // Stage 3A: Hard filters & three-valued ConstraintEvaluator (UNKNOWN never passes!)
        val eligible = candidates.filter { cand ->
            if (cand.id.isBlank() || cand.title.isBlank()) return@filter false
            if (!cand.playable) return@filter false
            if (isSlopTrack(cand, prompt, directive.anchorPicks)) return@filter false

            val (match, _) = ConstraintEvaluator.evaluate(cand, constraints, confirmedReleaseIds)
            if (match != ConstraintMatch.YES) return@filter false

            val explicitRequest = isExplicitSongRequest(cand, prompt)
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
            val keys = buildList {
                add(cand.id.trim())
                add(cand.uri.trim())
                if (canonical.isNotEmpty()) add(canonical)
                addAll(cand.alternativeIds)
            }.filter { it.isNotEmpty() }

            if (keys.any { it in rejectedTrackKeys }) return@filter false
            if (keys.any { it in excludeTrackKeys }) return@filter false
            if (!explicitRequest && tasteMemory.isRecentlyPlayed(cand.id.trim(), cand.artist, cand.title, nowMs)) {
                return@filter false
            }
            if (!explicitRequest && tasteMemory.isSuppressed(cand.id.trim(), cand.artist, cand.title, nowMs)) {
                return@filter false
            }
            if (!passesPopularityFloor(cand, directive.popularityTier, prompt)) {
                return@filter false
            }
            true
        }

        if (eligible.isEmpty()) {
            return PreparedWavePool(
                scored = emptyList(),
                enforceArtistWindow = enforceArtistWindow,
                targetCount = targetCount,
                characterMode = characterMode,
            )
        }

        // Strict official OST: delegate ordering to position-independent OST logic (full vs curated standout/deeper)
        if (constraints.ostScope == OstScope.OFFICIAL_SCORE) {
            val dedupedOst = deduplicateByCanonical(eligible)
            val ostRows = dedupedOst.mapIndexed { idx, cand ->
                DjSelectionRow(
                    id = cand.id,
                    title = cand.title,
                    artist = cand.artist,
                    key = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title).ifEmpty { cand.id },
                    releaseId = cand.releaseId.ifBlank { "confirmed" },
                    kind = cand.versionKind,
                    playable = cand.playable,
                    affinity = if (cand.liked) 1.0 else 0.0,
                    popularity = cand.popularitySignal ?: cand.popularityScore,
                    focus = cand.focusScore ?: 0.5,
                    disc = cand.discNumber ?: 1,
                    pos = cand.trackPosition ?: (idx + 1),
                    background = cand.isBackgroundCue == true,
                    liked = cand.liked,
                )
            }
            // Group all confirmed official tracks under one shared release sentinel if multi-edition/service
            val normalizedRows = ostRows.map { it.copy(releaseId = "confirmed_ost") }
            val selectedIds = selectDj(
                rows = normalizedRows,
                opts = DjSelectionOptions(
                    strict = true,
                    full = constraints.fullOrder,
                    releaseId = "confirmed_ost",
                    limit = dedupedOst.size,
                    ambientPolicy = constraints.ambientPolicy,
                ),
            ).picked.map { it.id }

            val byId = dedupedOst.associateBy { it.id }
            val ordered = selectedIds.mapIndexedNotNull { idx, id ->
                byId[id]?.let { it to (selectedIds.size - idx).toDouble() }
            }
            return PreparedWavePool(
                scored = ordered,
                enforceArtistWindow = false,
                targetCount = targetCount,
                characterMode = characterMode,
            )
        }

        // Vocal policy filter when softer/instrumental alternatives exist
        val softPool = when (directive.energyArc.vocalPolicy) {
            VocalPolicy.INSTRUMENTAL_PREFERRED -> eligible.filter { estimatedVocalIntensity(it) < 0.65f }
            VocalPolicy.SOFT_VOCALS -> eligible.filter { estimatedVocalIntensity(it) < 0.70f }
            VocalPolicy.ANY -> eligible
        }
        val hasLowVocalAlternatives = softPool.size >= minOf(targetCount, 4)
        val filteredPool = if (hasLowVocalAlternatives && directive.energyArc.vocalPolicy != VocalPolicy.ANY) {
            softPool
        } else {
            eligible
        }

        val deduped = deduplicateByCanonical(filteredPool)

        val scored = deduped.map { cand ->
            cand to scoreCandidate(
                candidate = cand,
                directive = directive,
                tasteMemory = tasteMemory,
                activeIsland = activeIsland,
                timeBucket = timeBucket,
                prompt = prompt,
                nowMs = nowMs,
                hasLowVocalAlternatives = hasLowVocalAlternatives,
                characterMode = characterMode,
            )
        }.sortedByDescending { it.second }

        return PreparedWavePool(
            scored = scored,
            enforceArtistWindow = enforceArtistWindow,
            targetCount = targetCount,
            characterMode = characterMode,
        )
    }

    private fun deduplicateByCanonical(list: List<CandidateTrack>): List<CandidateTrack> {
        val deduped = LinkedHashMap<String, CandidateTrack>()
        for (cand in list) {
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
                .ifEmpty { "${cand.service.name}:${cand.id}" }
            val existing = deduped[canonical]
            if (existing == null || (cand.popularitySignal ?: cand.popularityScore) > (existing.popularitySignal ?: existing.popularityScore)) {
                deduped[canonical] = cand
            }
        }
        return deduped.values.toList()
    }

    fun finalizeDeterministicWave(
        prepared: PreparedWavePool,
        directive: DjDirective,
        tasteMemory: TasteMemory? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DualTrackItem> {
        if (prepared.scored.isEmpty()) return emptyList()
        // For strict official OST, preserve exact order determined by selectDj (disc/pos for full, standout/deeper for curated)
        if (directive.constraints.ostScope == OstScope.OFFICIAL_SCORE) {
            return prepared.scored.take(prepared.targetCount).map { it.first.toDualTrackItem() }
        }
        // For free personal flow with character mode and taste memory, apply character mode pattern + artist window
        if (directive.intentMode == DjIntentMode.OPEN_FLOW && tasteMemory != null) {
            val chosen = selectFreeFlowWithCharacterMode(prepared, tasteMemory, nowMs)
            val sequenced = sequenceAlongDynamics(chosen, directive.energyArc.dynamicsCurve, prepared.enforceArtistWindow)
            return sequenced.map { it.toDualTrackItem() }
        }
        val chosen = pickTopDiverse(prepared.scored, prepared.targetCount, prepared.enforceArtistWindow)
        val sequenced = sequenceAlongDynamics(chosen, directive.energyArc.dynamicsCurve, prepared.enforceArtistWindow)
        return sequenced.map { it.toDualTrackItem() }
    }

    private fun selectFreeFlowWithCharacterMode(
        prepared: PreparedWavePool,
        tasteMemory: TasteMemory,
        nowMs: Long,
    ): List<CandidateTrack> {
        val byId = prepared.scored.associate { it.first.id to it.first }
        val rows = prepared.scored.map { (cand, baseScore) ->
            val artistAff = tasteMemory.artistAffinity(cand.artist, nowMs = nowMs).coerceIn(0.0, 1.0)
            val trackAff = tasteMemory.trackAffinity(cand.id, cand.artist, cand.title, nowMs).coerceIn(0.0, 1.0)
            val combinedAff = max(artistAff, trackAff).let { if (cand.liked) max(it, 0.85) else it }
            val bucket = when {
                cand.liked || combinedAff >= 0.55 -> DjFamiliarityBucket.FAMILIAR
                combinedAff >= 0.15 || cand.sourceKind in setOf(
                    CandidateSource.RECOMMENDED,
                    CandidateSource.RELATED_ARTIST,
                    CandidateSource.YTM_SUPERMIX,
                    CandidateSource.YTM_UP_NEXT,
                ) -> DjFamiliarityBucket.NEAR
                else -> DjFamiliarityBucket.FAR
            }
            val normScore = ((baseScore + 20.0) / 100.0).coerceIn(0.0, 1.0)
            DjSelectionRow(
                id = cand.id,
                title = cand.title,
                artist = primaryArtistKey(cand).ifBlank { cand.artist },
                key = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title).ifEmpty { cand.id },
                playable = cand.playable,
                affinity = if (combinedAff > 0.0) combinedAff * 0.7 + normScore * 0.3 else normScore * 0.5,
                popularity = cand.popularitySignal ?: cand.popularityScore,
                bucket = bucket,
                liked = cand.liked,
            )
        }
        val selected = selectDj(
            rows = rows,
            opts = DjSelectionOptions(
                strict = false,
                mode = prepared.characterMode,
                limit = prepared.targetCount,
                artistAvoidWindow = if (prepared.enforceArtistWindow) ARTIST_WINDOW_SIZE - 1 else 1,
            ),
        ).picked
        return selected.mapNotNull { byId[it.id] }
    }

    fun finalizeVerifiedWave(
        verified: List<CandidateTrack>,
        directive: DjDirective,
        prompt: String = "",
        waveSize: Int = DEFAULT_WAVE_SIZE,
    ): List<DualTrackItem> {
        if (verified.isEmpty()) return emptyList()
        val finite = directive.constraints.finiteLimit
        val targetCount = if (finite != null && finite > 0) finite else waveSize.coerceIn(MIN_WAVE_SIZE, MAX_WAVE_SIZE)
        val enforceArtistWindow = shouldEnforceArtistWindow(directive, prompt)
        val ranked = verified.mapIndexed { idx, cand -> cand to (verified.size - idx).toDouble() }
        val chosen = pickTopDiverse(ranked, targetCount, enforceArtistWindow)
        return chosen.map { it.toDualTrackItem() }
    }

    fun selectWave(
        candidates: List<CandidateTrack>,
        directive: DjDirective,
        tasteMemory: TasteMemory,
        activeIsland: TasteIsland? = null,
        timeBucket: TimeBucket = TimeBucket.current(),
        prompt: String = "",
        excludeTrackKeys: Set<String> = emptySet(),
        waveSize: Int = DEFAULT_WAVE_SIZE,
        nowMs: Long = System.currentTimeMillis(),
        characterMode: DjCharacterMode = DjCharacterMode.BALANCE,
        confirmedReleaseIds: Set<String> = emptySet(),
        rejectedTrackKeys: Set<String> = emptySet(),
    ): List<DualTrackItem> {
        val prepared = prepareCandidates(
            candidates = candidates,
            directive = directive,
            tasteMemory = tasteMemory,
            activeIsland = activeIsland,
            timeBucket = timeBucket,
            prompt = prompt,
            excludeTrackKeys = excludeTrackKeys,
            waveSize = waveSize,
            nowMs = nowMs,
            characterMode = characterMode,
            confirmedReleaseIds = confirmedReleaseIds,
            rejectedTrackKeys = rejectedTrackKeys,
        )
        return finalizeDeterministicWave(prepared, directive, tasteMemory, nowMs)
    }

    private fun primaryArtistKey(candidate: CandidateTrack): String =
        TrackMatcher.normalizeArtists(candidate.artist).firstOrNull()
            ?: candidate.artist.trim().lowercase(Locale.ROOT)

    private fun pickTopDiverse(
        scored: List<Pair<CandidateTrack, Double>>,
        targetCount: Int,
        enforceArtistWindow: Boolean = true,
    ): List<CandidateTrack> {
        if (!enforceArtistWindow) {
            return scored.take(targetCount).map { it.first }
        }
        val pool = scored.toMutableList()
        val selected = ArrayList<CandidateTrack>(targetCount)
        while (selected.size < targetCount && pool.isNotEmpty()) {
            val windowStart = max(0, selected.size - (ARTIST_WINDOW_SIZE - 1))
            val recentArtists = selected.subList(windowStart, selected.size)
                .mapTo(HashSet()) { primaryArtistKey(it) }

            val idx = pool.indexOfFirst { (cand, _) ->
                val aKey = primaryArtistKey(cand)
                aKey.isEmpty() || aKey !in recentArtists
            }
            if (idx < 0) break // Strictly enforce max 1 artist / 6 tracks
            selected += pool.removeAt(idx).first
        }
        return selected
    }

    private fun sequenceAlongDynamics(
        chosen: List<CandidateTrack>,
        curve: DynamicsCurve,
        enforceArtistWindow: Boolean = true,
    ): List<CandidateTrack> {
        if (chosen.size <= 2) return chosen
        val remaining = chosen.toMutableList()
        val ordered = ArrayList<CandidateTrack>(chosen.size)

        fun allowedAtNextPosition(cand: CandidateTrack): Boolean {
            if (!enforceArtistWindow) return true
            val windowStart = max(0, ordered.size - (ARTIST_WINDOW_SIZE - 1))
            val aKey = primaryArtistKey(cand)
            if (aKey.isEmpty()) return true
            for (i in windowStart until ordered.size) {
                if (primaryArtistKey(ordered[i]) == aKey) return false
            }
            return true
        }

        when (curve) {
            DynamicsCurve.RAMP_UP -> {
                while (remaining.isNotEmpty()) {
                    val allowed = remaining.filter(::allowedAtNextPosition)
                    val pick = allowed.minByOrNull { c ->
                        val bpm = estimatedBpm(c) ?: (60.0 + estimatedEnergy(c) * 120.0)
                        bpm + estimatedEnergy(c) * 15.0
                    } ?: break
                    ordered += pick
                    remaining.remove(pick)
                }
            }
            DynamicsCurve.STEADY_FOCUS -> {
                val sortedByEnergy = remaining.sortedBy { estimatedEnergy(it) }
                val first = sortedByEnergy[sortedByEnergy.size / 2]
                ordered += first
                remaining.remove(first)
                while (remaining.isNotEmpty()) {
                    val prev = ordered.last()
                    val prevBpm = estimatedBpm(prev)
                    val prevEnergy = estimatedEnergy(prev)
                    val allowed = remaining.filter(::allowedAtNextPosition)
                    val pick = allowed.minByOrNull { c ->
                        val curBpm = estimatedBpm(c)
                        val bpmJump = if (prevBpm != null && curBpm != null) abs(prevBpm - curBpm) / 60.0 else 0.0
                        val energyJump = abs(prevEnergy - estimatedEnergy(c))
                        bpmJump + energyJump * 1.5
                    } ?: break
                    ordered += pick
                    remaining.remove(pick)
                }
            }
            DynamicsCurve.WAVE_PEAKS -> {
                val n = remaining.size
                val targets = doubleArrayOf(0.45, 0.65, 0.85, 0.95, 0.55, 0.70, 0.88, 1.0, 0.72, 0.60)
                while (remaining.isNotEmpty()) {
                    val pos = ordered.size
                    val target = targets[pos.coerceAtMost(targets.lastIndex)]
                    val allowed = remaining.filter(::allowedAtNextPosition)
                    val pick = allowed.minByOrNull { c ->
                        abs(estimatedEnergy(c) - target)
                    } ?: break
                    ordered += pick
                    remaining.remove(pick)
                    if (ordered.size >= n) break
                }
            }
        }
        return if (ordered.size == chosen.size) ordered else chosen
    }
}
