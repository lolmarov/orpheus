package com.music.spotui.ai

import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.TrackMatcher
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic Stage 3 & Stage 4 wave scorer and sequencer.
 *
 * Enforces:
 * - Anti-slop filtering (karaoke, covers, tribute, 8D, nightcore, slowed/reverb, sped up)
 * - 7-day [AntiRepeatHistory] exclusion (unless user explicitly requested that song)
 * - Fast-skip `<15s` suppression
 * - Popularity floor for [PopularityTier.MAINSTREAM_HITS]
 * - `:automix` BPM / loudness / [VocalRisk] alignment (`STEADY_FOCUS` vs `RAMP_UP` vs `WAVE_PEAKS`)
 * - Strictly at most **1 track per artist in any sliding window of 6 consecutive tracks**
 */
object WaveScorer {
    const val DEFAULT_WAVE_SIZE = 9
    const val MIN_WAVE_SIZE = 8
    const val MAX_WAVE_SIZE = 10
    const val ARTIST_WINDOW_SIZE = 6
    const val MAINSTREAM_POPULARITY_FLOOR = 0.35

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

    fun shouldEnforceArtistWindow(directive: DjDirective, prompt: String = ""): Boolean {
        if (directive.intentMode == DjIntentMode.FRANCHISE_OST) return false
        if (directive.intentMode == DjIntentMode.ARTIST_SEED) return false
        if (SINGLE_ARTIST_OR_ALBUM_RE.containsMatchIn(prompt)) return false
        return true
    }

    data class PreparedWavePool(
        val scored: List<Pair<CandidateTrack, Double>>,
        val enforceArtistWindow: Boolean,
        val targetCount: Int,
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

    /**
     * Estimates vocal prominence `0.0..1.0` from cached `:automix` `barVocalRisk` or metadata hints.
     */
    internal fun estimatedVocalIntensity(candidate: CandidateTrack): Float {
        candidate.audioProfile?.let { return it.meanVocalRisk.coerceIn(0f, 1f) }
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
    ): Double {
        var score = 0.0

        // 1. Source provenance & anchor alignment
        score += when (candidate.sourceKind) {
            CandidateSource.ANCHOR_RESOLVED -> 28.0
            CandidateSource.ALBUM_MINED -> 26.0 - ((candidate.playlistPosition ?: 0).coerceAtMost(30) * 0.15)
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

        // 2. Popularity alignment
        score += when (directive.popularityTier) {
            PopularityTier.MAINSTREAM_HITS -> candidate.popularityScore * 32.0
            PopularityTier.BALANCED -> candidate.popularityScore * 16.0
            PopularityTier.DEEP_CUTS -> (1.0 - candidate.popularityScore * 0.5) * 14.0
        }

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

        // 5. Passive TasteMemory & TasteIsland blend scaled strictly by tasteBlend
        val blend = if (directive.intentMode == DjIntentMode.FRANCHISE_OST) 0.0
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
     * Filters, scores, deduplicates, and sequences a wave of `8–10` tracks
     * respecting all hard constraints (anti-slop, 7-day anti-repeat, popularity floor,
     * vocal policy, and max 1 artist per 6-track window).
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
    ): PreparedWavePool {
        val targetCount = waveSize.coerceIn(MIN_WAVE_SIZE, MAX_WAVE_SIZE)
        val enforceArtistWindow = shouldEnforceArtistWindow(directive, prompt)

        // Stage 3A: Hard filters
        val eligible = candidates.filter { cand ->
            if (cand.id.isBlank() || cand.title.isBlank()) return@filter false
            if (isSlopTrack(cand, prompt, directive.anchorPicks)) return@filter false

            val explicitRequest = isExplicitSongRequest(cand, prompt)
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
            val idKey = cand.id.trim()
            val uriKey = cand.uri.trim()
            if (idKey in excludeTrackKeys || uriKey in excludeTrackKeys ||
                (canonical.isNotEmpty() && canonical in excludeTrackKeys)
            ) {
                return@filter false
            }
            if (!explicitRequest && tasteMemory.isRecentlyPlayed(idKey, cand.artist, cand.title, nowMs)) {
                return@filter false
            }
            if (!explicitRequest && tasteMemory.isSuppressed(idKey, cand.artist, cand.title, nowMs)) {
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

        // Deduplicate by canonical (artist, title)
        val deduped = LinkedHashMap<String, CandidateTrack>()
        for (cand in filteredPool) {
            val canonical = AntiRepeatHistory.canonicalTrackKey(cand.artist, cand.title)
                .ifEmpty { "${cand.service.name}:${cand.id}" }
            val existing = deduped[canonical]
            if (existing == null || cand.popularityScore > existing.popularityScore) {
                deduped[canonical] = cand
            }
        }

        val scored = deduped.values.map { cand ->
            cand to scoreCandidate(
                candidate = cand,
                directive = directive,
                tasteMemory = tasteMemory,
                activeIsland = activeIsland,
                timeBucket = timeBucket,
                prompt = prompt,
                nowMs = nowMs,
                hasLowVocalAlternatives = hasLowVocalAlternatives,
            )
        }.sortedByDescending { it.second }

        return PreparedWavePool(
            scored = scored,
            enforceArtistWindow = enforceArtistWindow,
            targetCount = targetCount,
        )
    }

    fun finalizeDeterministicWave(
        prepared: PreparedWavePool,
        directive: DjDirective,
    ): List<DualTrackItem> {
        if (prepared.scored.isEmpty()) return emptyList()
        val chosen = pickTopDiverse(prepared.scored, prepared.targetCount, prepared.enforceArtistWindow)
        val sequenced = sequenceAlongDynamics(chosen, directive.energyArc.dynamicsCurve, prepared.enforceArtistWindow)
        return sequenced.map { it.toDualTrackItem() }
    }

    fun finalizeVerifiedWave(
        verified: List<CandidateTrack>,
        directive: DjDirective,
        prompt: String = "",
        waveSize: Int = DEFAULT_WAVE_SIZE,
    ): List<DualTrackItem> {
        if (verified.isEmpty()) return emptyList()
        val targetCount = waveSize.coerceIn(MIN_WAVE_SIZE, MAX_WAVE_SIZE)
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
        )
        return finalizeDeterministicWave(prepared, directive)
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
                // Start with median-energy track and step smoothly to minimize BPM/loudness jumps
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
