package com.music.spotui.ai

import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thrown when AI DJ is invoked before the user has configured a BYOK LLM provider/model/key.
 */
class AiNotConfiguredException(
    message: String = "ИИ API не настроен: укажите Base URL, ключ и модель в настройках",
) : IllegalStateException(message)

/**
 * Result of the 4-stage AI DJ pipeline: 8–10 real verified tracks + live host intro + directive.
 */
data class AiDjWave(
    val waveId: String,
    val tracks: List<DualTrackItem>,
    val djLine: String,
    val directive: DjDirective,
    val island: TasteIsland? = null,
    val usedFallback: Boolean = false,
    val usedVerifier: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis(),
)

/**
 * Lightweight session state passed into [AiDjEngine.shiftWave] and [AiDjEngine.prepareNextWave].
 */
data class AiDjSessionContext(
    val prompt: String = "",
    val lastDirective: DjDirective? = null,
    val lastWaveTracks: List<DualTrackItem> = emptyList(),
    val islandRotationIndex: Int = 0,
    val waveNumber: Int = 0,
) {
    fun trackKeys(): Set<String> = buildSet {
        for (t in lastWaveTracks) {
            if (t.id.isNotBlank()) add(t.id)
            if (t.uri.isNotBlank()) add(t.uri)
            val canonical = AntiRepeatHistory.canonicalTrackKey(t.artist, t.title)
            if (canonical.isNotBlank()) add(canonical)
        }
    }

    fun summary(): String? {
        if (lastWaveTracks.isEmpty() && lastDirective == null) return null
        val artists = lastWaveTracks.map { it.artist.substringBefore(',').trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .take(5)
            .joinToString(", ")
        val mode = lastDirective?.intentMode?.name ?: "FLOW"
        return "$mode: $artists"
    }
}

/**
 * 4-stage Orpheus AI DJ 2.0 orchestrator (no TTS voice):
 * 1. Stage 1: LLM Music Director (`DjDirective` JSON) with 1 strict-schema retry & safe fallback.
 * 2. Stage 2: Global multi-source retrieval (`CandidateRetriever`, 40–80 real candidates).
 * 3. Stage 3: Passive `TasteMemory` + `TasteIsland` clustering + deterministic `WaveScorer`.
 * 4. Stage 4: 8–10 track wave sequencing + background `prepareNextWave` prefetch 2 tracks ahead.
 */
class AiDjEngine(
    private val llmClient: LlmClient = LlmClient.shared,
    private val configProvider: () -> AiConfig = { AiConfigStore.current() },
    private val catalogGateway: CatalogGateway = DefaultCatalogGateway(),
    private val tasteMemory: TasteMemory = TasteMemoryStore.get(),
    private val analysisLookup: (String) -> TrackAudioProfile? = CandidateRetriever.DefaultAnalysisLookup,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val prefetchScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    private val retriever = CandidateRetriever(catalogGateway, analysisLookup)
    private val verifier = CandidateVerifier(llmClient)
    private val waveCounter = AtomicInteger(0)

    private val prefetchLock = Any()
    private var prefetchedForWaveNumber: Int = -1
    private var prefetchedWave: AiDjWave? = null
    private var inFlightPrefetch: Deferred<Result<AiDjWave>>? = null

    @Volatile
    private var lastLibrarySyncMs: Long = 0L

    suspend fun startWave(
        prompt: String = "",
        waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
    ): Result<AiDjWave> {
        invalidatePrefetch()
        return generateWave(
            prompt = prompt,
            islandRotationIndex = 0,
            excludeTrackKeys = emptySet(),
            previousWaveSummary = null,
            waveSize = waveSize,
            recordInAntiRepeat = true,
        )
    }

    /**
     * Generates a fresh wave when the user taps `↻ Новая волна` (rotates [TasteIsland] in open/mood flow).
     */
    suspend fun shiftWave(
        session: AiDjSessionContext,
        waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
    ): Result<AiDjWave> {
        invalidatePrefetch()
        return generateWave(
            prompt = session.prompt,
            islandRotationIndex = session.islandRotationIndex + 1,
            excludeTrackKeys = session.trackKeys(),
            previousWaveSummary = session.summary(),
            waveSize = waveSize,
            recordInAntiRepeat = true,
        )
    }

    /**
     * Background prefetch invoked 2 tracks before the current wave ends (`remainingTracksInWave <= 2`),
     * or explicitly when preparing the next wave. Deduplicates concurrent calls for the same next wave.
     */
    suspend fun prepareNextWave(
        session: AiDjSessionContext,
        remainingTracksInWave: Int,
        force: Boolean = false,
        waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
    ): Result<AiDjWave>? {
        if (!force && remainingTracksInWave > PREFETCH_THRESHOLD_TRACKS) return null
        val targetWaveNumber = session.waveNumber + 1

        val existingDeferred: Deferred<Result<AiDjWave>>?
        val createdDeferred: CompletableDeferred<Result<AiDjWave>>?
        synchronized(prefetchLock) {
            if (prefetchedForWaveNumber == targetWaveNumber && prefetchedWave != null) {
                return Result.success(prefetchedWave!!)
            }
            val running = inFlightPrefetch
            if (prefetchedForWaveNumber == targetWaveNumber && running != null && running.isActive) {
                existingDeferred = running
                createdDeferred = null
            } else {
                inFlightPrefetch?.cancel()
                val nextIslandIndex = if (session.lastDirective?.intentMode == DjIntentMode.OPEN_FLOW) {
                    session.islandRotationIndex + 1
                } else {
                    session.islandRotationIndex
                }
                val deferred = CompletableDeferred<Result<AiDjWave>>()
                prefetchedForWaveNumber = targetWaveNumber
                prefetchedWave = null
                inFlightPrefetch = deferred
                existingDeferred = null
                createdDeferred = deferred

                prefetchScope.async {
                    val res = generateWave(
                        prompt = session.prompt,
                        islandRotationIndex = nextIslandIndex,
                        excludeTrackKeys = session.trackKeys(),
                        previousWaveSummary = session.summary(),
                        waveSize = waveSize,
                        recordInAntiRepeat = false,
                    )
                    synchronized(prefetchLock) {
                        if (prefetchedForWaveNumber == targetWaveNumber) {
                            res.onSuccess { prefetchedWave = it }
                            if (inFlightPrefetch === deferred) inFlightPrefetch = null
                        }
                    }
                    deferred.complete(res)
                }
            }
        }
        return existingDeferred?.await() ?: createdDeferred!!.await()
    }

    /**
     * Consumes a previously prefetched wave and commits its tracks to the 7-day [AntiRepeatHistory].
     */
    fun consumePrefetchedWave(expectedWaveNumber: Int): AiDjWave? = synchronized(prefetchLock) {
        if (prefetchedForWaveNumber != expectedWaveNumber) return@synchronized null
        val wave = prefetchedWave ?: return@synchronized null
        prefetchedWave = null
        prefetchedForWaveNumber = -1
        tasteMemory.recordWaveEmitted(wave.tracks, clock())
        wave
    }

    fun invalidatePrefetch() = synchronized(prefetchLock) {
        prefetchedForWaveNumber = -1
        prefetchedWave = null
        inFlightPrefetch?.cancel()
        inFlightPrefetch = null
    }

    suspend fun generateWave(
        prompt: String = "",
        islandRotationIndex: Int = 0,
        excludeTrackKeys: Set<String> = emptySet(),
        previousWaveSummary: String? = null,
        waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
        recordInAntiRepeat: Boolean = true,
        syncLibraryIfNeeded: Boolean = true,
    ): Result<AiDjWave> = runCatching {
        val config = configProvider()
        if (!config.isConfigured) {
            throw AiNotConfiguredException()
        }

        val nowMs = clock()
        if (syncLibraryIfNeeded && nowMs - lastLibrarySyncMs > LIBRARY_SYNC_TTL_MS) {
            val snapshot = runCatching { catalogGateway.readLibrarySnapshot() }.getOrNull()
            if (snapshot != null && (
                    snapshot.spotifyLikedTracks.isNotEmpty() ||
                        snapshot.ytmLikedTracks.isNotEmpty() ||
                        snapshot.topArtists.isNotEmpty() ||
                        snapshot.recentTracks.isNotEmpty()
                    )
            ) {
                tasteMemory.syncLibrarySnapshot(snapshot, nowMs)
            }
            lastLibrarySyncMs = nowMs
        }

        val timeBucket = TimeBucket.current(nowMs, timeZone)
        val tasteContext = tasteMemory.buildPromptContext(
            timeBucket = timeBucket,
            islandRotationIndex = islandRotationIndex,
            nowMs = nowMs,
        )

        // Stage 1: LLM Music Director with 1 soft retry & safe fallback
        val (directive, usedFallback) = resolveDirective(
            config = config,
            userPrompt = prompt,
            tasteContext = tasteContext,
            timeBucket = timeBucket,
            previousWaveSummary = previousWaveSummary,
            islandRotationIndex = islandRotationIndex,
        )

        // Stage 2: Global Multi-Source Retrieval (40–80 candidates)
        var retrieval = retriever.retrieve(directive, tasteContext, userPrompt = prompt)
        var effectiveDirective = directive
        var effectiveFallback = usedFallback

        // If 0 anchors resolved AND 0 candidates came back, retry retrieval with safe fallback queries.
        if (retrieval.candidates.isEmpty()) {
            val fallbackDirective = DirectorFallback.build(prompt, tasteContext, timeBucket, directive)
            retrieval = retriever.retrieve(fallbackDirective, tasteContext, userPrompt = prompt)
            effectiveDirective = fallbackDirective
            effectiveFallback = true
        }

        // Stage 3: Deterministic hard filtering, deduplication & preliminary scoring
        var prepared = WaveScorer.prepareCandidates(
            candidates = retrieval.candidates,
            directive = effectiveDirective,
            tasteMemory = tasteMemory,
            activeIsland = tasteContext.activeIsland,
            timeBucket = timeBucket,
            prompt = prompt,
            excludeTrackKeys = excludeTrackKeys,
            waveSize = waveSize,
            nowMs = nowMs,
        )

        // Last-resort relaxation if excludeTrackKeys or strict cooldown emptied the entire pool
        if (prepared.scored.isEmpty() && retrieval.candidates.isNotEmpty()) {
            val relaxedDirective = effectiveDirective.copy(popularityTier = PopularityTier.BALANCED)
            prepared = WaveScorer.prepareCandidates(
                candidates = retrieval.candidates,
                directive = relaxedDirective,
                tasteMemory = tasteMemory,
                activeIsland = tasteContext.activeIsland,
                timeBucket = timeBucket,
                prompt = prompt,
                excludeTrackKeys = emptySet(),
                waveSize = waveSize,
                nowMs = nowMs,
            )
        }

        // Stage 3.5: Fast second LLM verification & reranking when Stage 1 LLM succeeded and prompt is non-blank
        val verifiedCandidates = if (!usedFallback && prompt.isNotBlank() && prepared.scored.isNotEmpty()) {
            verifier.verifyAndRerank(
                config = config,
                userPrompt = prompt,
                directive = effectiveDirective,
                candidates = prepared.scored.map { it.first },
            )
        } else null

        val usedVerifier = verifiedCandidates != null
        val selected = if (verifiedCandidates != null) {
            WaveScorer.finalizeVerifiedWave(
                verified = verifiedCandidates,
                directive = effectiveDirective,
                prompt = prompt,
                waveSize = waveSize,
            )
        } else {
            WaveScorer.finalizeDeterministicWave(prepared, effectiveDirective)
        }

        if (recordInAntiRepeat && selected.isNotEmpty()) {
            tasteMemory.recordWaveEmitted(selected, nowMs)
        }

        AiDjWave(
            waveId = "wave-${waveCounter.incrementAndGet()}-${UUID.randomUUID().toString().take(8)}",
            tracks = selected,
            djLine = effectiveDirective.djLine,
            directive = effectiveDirective,
            island = tasteContext.activeIsland,
            usedFallback = effectiveFallback,
            usedVerifier = usedVerifier,
            createdAtMs = nowMs,
        )
    }

    private suspend fun resolveDirective(
        config: AiConfig,
        userPrompt: String,
        tasteContext: TastePromptContext,
        timeBucket: TimeBucket,
        previousWaveSummary: String?,
        islandRotationIndex: Int,
    ): Pair<DjDirective, Boolean> {
        val sys = DirectorPrompt.systemPrompt()
        val usr = DirectorPrompt.userPrompt(
            userPrompt = userPrompt,
            tasteContext = tasteContext,
            timeBucket = timeBucket,
            previousWaveSummary = previousWaveSummary,
            islandRotationIndex = islandRotationIndex,
        )

        val firstRes = llmClient.chatCompletionJson(config, sys, usr)
        firstRes.exceptionOrNull()?.let { err ->
            if (err is LlmHttpException && (err.statusCode == 401 || err.statusCode == 403)) {
                throw err
            }
            if (err is IllegalArgumentException) {
                throw err
            }
        }

        val firstRaw = firstRes.getOrNull()
        val firstParsed = firstRaw?.let { DjDirectiveParser.parse(it, requireAnchors = true) }
        if (firstParsed != null) {
            return firstParsed to false
        }

        // Soft 1 retry with strict JSON schema
        val retryRes = llmClient.chatCompletionJson(
            config = config,
            systemPrompt = DirectorPrompt.strictRetrySystemPrompt(),
            userPrompt = DirectorPrompt.strictRetryUserPrompt(userPrompt, firstRaw ?: firstRes.exceptionOrNull()?.message),
        )
        val retryRaw = retryRes.getOrNull()
        val retryParsedStrict = retryRaw?.let { DjDirectiveParser.parse(it, requireAnchors = true) }
        if (retryParsedStrict != null) {
            return retryParsedStrict to false
        }

        // Safe fallback preserving any partial retrievalQueries parsed from either attempt
        val partial = retryRaw?.let { DjDirectiveParser.parse(it, requireAnchors = false) }
            ?: firstRaw?.let { DjDirectiveParser.parse(it, requireAnchors = false) }
        val fallback = DirectorFallback.build(
            userPrompt = userPrompt,
            tasteContext = tasteContext,
            timeBucket = timeBucket,
            partialDirective = partial,
        )
        return fallback to true
    }

    companion object {
        const val PREFETCH_THRESHOLD_TRACKS = 2
        private const val LIBRARY_SYNC_TTL_MS = 30 * 60_000L

        val shared: AiDjEngine by lazy { AiDjEngine() }
    }
}
