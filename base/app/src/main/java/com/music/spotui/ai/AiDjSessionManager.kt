package com.music.spotui.ai

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import app.myspoti.api.MediaKind
import com.music.spotui.data.api.Api
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.preferences.HiddenSongs
import com.music.spotui.data.repository.DualHomeRepository
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.data.repository.TrackMatcher
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmAudioResolver
import com.music.spotui.ui.navigation.PlayerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.MessageDigest
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.absoluteValue

/**
 * Explicit session lifecycle phases (`DJ.md` §1 "Непрерывность").
 */
enum class DjSessionPhase {
    IDLE,
    LOADING,
    STRICT_QUERY,
    FREE_FLOW,
    PAUSED,
    STOPPED,
}

/**
 * Guard key attached to every background wave/prefetch operation so stale jobs
 * from a previous profile, query revision, phase, or stopped session can NEVER inject tracks.
 */
data class SessionEpochKey(
    val epoch: Long,
    val profileId: String,
    val queryRevision: Int,
    val phase: DjSessionPhase,
    val waveNumber: Int,
)

/**
 * Daily personal idea surfaced on `AiDjScreen` (2 ideas: 1 taste + 1 discovery, or 2 general fallback).
 * Never auto-started; tapping executes [queryPrompt] / [planDirective] directly.
 */
data class DjIdea(
    val id: String,
    val title: String,
    val subtitle: String,
    val queryPrompt: String,
    val coverUri: String = "",
    val isDiscovery: Boolean = false,
    val topicId: String = id,
    val reason: String = "",
    val expiresAtMs: Long = Long.MAX_VALUE,
    val planDirective: DjDirective? = null,
)

/**
 * Album cover descriptor for the Variant C 3-cover Orbital Carousel (up to 9 fixed per profile/day;
 * empty list triggers Variant B waveform fallback).
 */
data class OrbitalAlbumArt(
    val albumKey: String,
    val title: String,
    val artist: String,
    val coverUri: String,
    val reason: String = "",
)

/**
 * Aggregated 7-day listening statistic per album used to compute [OrbitalAlbumArt]s.
 */
data class AlbumListeningStat(
    val albumKey: String,
    val title: String,
    val artist: String,
    val coverUri: String,
    val playedMs7d: Long,
    val trackId: String = "",
)

data class AiDjQueueEntry(
    val track: DualTrackItem,
    val waveNumber: Int,
    val djLine: String,
    val sessionTitle: String,
    val uid: String = "aidj-${UUID.randomUUID().toString().take(8)}",
    val isManual: Boolean = false,
    val phase: DjSessionPhase = DjSessionPhase.FREE_FLOW,
    val transitionNotice: String? = null,
)

data class AiDjSessionState(
    val active: Boolean = false,
    val isStaticMix: Boolean = false,
    val loading: Boolean = false,
    val shifting: Boolean = false,
    val prompt: String = "",
    val providerLabel: String = "",
    val sessionTitle: String = "Открытый поток",
    val djLine: String = "",
    val waveNumber: Int = 0,
    val islandRotationIndex: Int = 0,
    val currentIndex: Int = -1,
    val entries: List<AiDjQueueEntry> = emptyList(),
    val lastDirective: DjDirective? = null,
    val lastError: String? = null,
    val phase: DjSessionPhase = DjSessionPhase.IDLE,
    val isPlaying: Boolean = false,
    val characterMode: DjCharacterMode = DjCharacterMode.BALANCE,
    val statusNotice: String? = null,
    val modeAppliesAfterCurrentNote: String? = null,
    val personalIdeas: List<DjIdea> = emptyList(),
    val dailyOrbitalCovers: List<OrbitalAlbumArt> = emptyList(),
    val isStrictQuery: Boolean = false,
    val isFullOrderOst: Boolean = false,
    val profileId: String = "default",
    val starting: Boolean = false,
    val startupStage: String? = null,
    val startElapsedMs: Long = 0L,
    val canRetryStart: Boolean = false,
    val startCancelled: Boolean = false,
) {
    val isSlowStart: Boolean
        get() = starting && startElapsedMs >= AiDjSessionController.SLOW_START_THRESHOLD_MS
    val tracks: List<DualTrackItem> get() = entries.map { it.track }
    val currentEntry: AiDjQueueEntry? get() = entries.getOrNull(currentIndex)
    val currentTrack: DualTrackItem? get() = currentEntry?.track
    val upcomingEntries: List<AiDjQueueEntry>
        get() = if (currentIndex in entries.indices) entries.drop(currentIndex + 1) else emptyList()
    val remainingInCurrentWave: Int
        get() {
            if (!active || currentIndex !in entries.indices) return Int.MAX_VALUE
            val curWave = entries[currentIndex].waveNumber
            val lastInWave = entries.indexOfLast { it.waveNumber == curWave }
            return (lastInWave - currentIndex).coerceAtLeast(0)
        }

    /**
     * Orbital covers to render on `AiDjScreen`:
     * - Idle: fixed daily 0..9 covers for current profile (0 -> Variant B fallback).
     * - Active: current release in front + up to 8 next distinct releases with valid artwork (single-album OST -> 1 cover).
     */
    val activeOrbitalCovers: List<OrbitalAlbumArt>
        get() {
            val cur = currentTrack
            if (!active || cur == null) return dailyOrbitalCovers
            return buildActiveOrbitalCovers(cur, upcomingEntries.map { it.track })
        }

    companion object {
        const val MAX_ORBITAL_COVERS = 9
    }
}

/**
 * Single unified calculation for active AI DJ orbital covers.
 * Filters out blank cover URIs before deduplicating by normalized album+artist key,
 * capping at [maxCovers] (default [AiDjSessionState.MAX_ORBITAL_COVERS] = 9).
 */
fun buildActiveOrbitalCovers(
    currentTrack: DualTrackItem?,
    upcomingTracks: List<DualTrackItem>,
    maxCovers: Int = AiDjSessionState.MAX_ORBITAL_COVERS,
): List<OrbitalAlbumArt> {
    if (currentTrack == null || maxCovers <= 0) return emptyList()
    val ordered = buildList(1 + upcomingTracks.size) {
        add(currentTrack)
        addAll(upcomingTracks)
    }
    val distinct = LinkedHashMap<String, OrbitalAlbumArt>()
    for (t in ordered) {
        if (t.coverUri.isBlank()) continue
        val albName = t.album.ifBlank { t.title }
        val cleanAlbum = TrackMatcher.fold(albName)
        val cleanArtist = TrackMatcher.fold(t.artist.substringBefore(','))
        val key = if (cleanAlbum.isNotBlank()) {
            "$cleanAlbum|$cleanArtist"
        } else {
            TrackMatcher.fold(t.uri.ifBlank { t.id }).ifBlank { t.uri.ifBlank { t.id } }
        }
        if (key !in distinct) {
            distinct[key] = OrbitalAlbumArt(
                albumKey = key,
                title = albName,
                artist = t.artist,
                coverUri = t.coverUri,
            )
            if (distinct.size >= maxCovers) break
        }
    }
    return distinct.values.toList()
}

internal fun computeUpcomingYtmSlice(
    entries: List<AiDjQueueEntry>,
    currentIndex: Int,
): List<DualTrackItem> {
    if (currentIndex + 1 !in entries.indices) return emptyList()
    return entries.drop(currentIndex + 1)
        .takeWhile { it.track.service == ServiceSource.YTM }
        .map { it.track }
}

data class StartupAudioTiming(
    val epoch: Long,
    val trackId: String,
    val service: ServiceSource,
    val startedMonoMs: Long,
    val dispatchMs: Long,
    val firstAudioMs: Long? = null,
    val prompt: String = "",
    val wave: AiDjWave? = null,
)

/**
 * Abstraction bridging [AiDjSessionController] with the platform audio players and UI.
 */
interface AiDjPlaybackBridge {
    fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String)
    fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String)
    fun openPlayerUi()
    fun showMessage(message: String)
    fun setPlaying(playing: Boolean) {}
    fun stopPlayback() {}
}

/**
 * Stateful live-session controller for Orpheus AI DJ.
 *
 * Manages an ephemeral mixed Spotify + YouTube Music queue (no user playlists created),
 * keyless local mode + BYOK LLM, adaptive background refill, strict-to-personal transitions
 * with one-shot status notices, finite stop-after-limit sessions, manual queue preservation,
 * daily orbital covers, daily verified personal ideas, and strict profile isolation.
 */
class AiDjSessionController(
    private val engine: AiDjEngine = AiDjEngine.shared,
    private val configProvider: () -> AiConfig = { AiConfigStore.current() },
    private val playbackBridge: AiDjPlaybackBridge,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeZone: TimeZone = TimeZone.getDefault(),
    private val profileIdProvider: () -> String = { "default" },
    private val albumListeningProvider: () -> List<AlbumListeningStat> = { defaultAlbumListeningStats() },
    private val likedAlbumsProvider: () -> List<OrbitalAlbumArt> = { emptyList() },
    private val hiddenTrackIdsProvider: () -> Set<String> = { emptySet() },
    private val startStageTickMs: Long = 1_000L,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class StartRequestSpec(
        val prompt: String,
        val lockedDirective: DjDirective? = null,
        val idea: DjIdea? = null,
    )

    private val mutableState = MutableStateFlow(AiDjSessionState(profileId = profileIdProvider()))
    val state: StateFlow<AiDjSessionState> = mutableState.asStateFlow()

    private val opMutex = Mutex()
    private val startLock = Any()
    private var activeOperationJob: Job? = null
    private var startupTimerJob: Job? = null
    private var inFlightStartSpec: StartRequestSpec? = null
    private var lastStartSpec: StartRequestSpec? = null
    private var prefetchJob: Job? = null
    private var prefetchTargetWave: Int = -1
    private val sessionEpoch = AtomicLong(0L)
    private val queryRevision = AtomicInteger(0)

    // Persistent session-scoped tracking (never cleared on exhaustion!)
    private val allSessionTrackKeys = LinkedHashSet<String>()
    private val sessionRejectedTrackKeys = LinkedHashSet<String>()
    private var sessionCursorState = RetrievalCursorState()
    private var sessionConfirmedReleases = LinkedHashSet<String>()
    private var strictExhaustedTransitioned = false
    private var strictTransientRetries = 0
    private var lastMeasuredLatencyMs = 0L
    private var consecutiveFreeEarlySkips = 0
    private var phaseBeforePause: DjSessionPhase = DjSessionPhase.FREE_FLOW

    // Daily caches scoped by (profileId, localDate)
    private var cachedCoversKey: String = ""
    private var cachedCovers: List<OrbitalAlbumArt> = emptyList()
    private var cachedIdeasKey: String = ""
    private var ideaJob: Job? = null
    private var generatedFor = ""
    private var dailyIdeaSetIndex: Int = 0
    private var dailyIdeaDateKey: String = ""

    @Volatile
    var isSwitchingTrack: Boolean = false
        private set

    fun isActiveSession(): Boolean = mutableState.value.active

    fun hasUpcomingTrack(): Boolean {
        val cur = mutableState.value
        if (!cur.active) return false
        if (cur.currentIndex + 1 in cur.entries.indices) return true
        if (cur.isStaticMix) return false
        val stopFinite = cur.lastDirective?.constraints?.let { it.stopAfterLimit && it.finiteLimit != null } == true
        if (stopFinite) return false
        return !cur.shifting
    }

    /**
     * Non-destructive entry point when opening `AiDjScreen` from Home or Player (`DJ.md` §1).
     * Loads fixed daily covers & daily ideas for the active profile/interval without ever
     * starting, restarting, or clearing playback/queue!
     */
    fun openDjViewOnly() {
        val now = clock()
        val profileId = profileIdProvider()
        val cur = mutableState.value
        if (cur.profileId != profileId) {
            onProfileChanged(profileId)
        }
        val covers = dailyOrbitalAlbumArts(now)
        val ideas = loadOrBuildDailyIdeas(now, forceNextSet = false)
        mutableState.value = mutableState.value.copy(
            profileId = profileId,
            dailyOrbitalCovers = covers,
            personalIdeas = ideas,
        )
        refineIdeas(ideas)
    }

    private fun refineIdeas(seeds: List<DjIdea>) {
        val key = cachedIdeasKey
        if (key.isEmpty() || generatedFor == key || seeds.isEmpty() || ListenHistory.privateSession) return
        val config = configProvider()
        if (!config.isConfigured) return
        generatedFor = key
        ideaJob?.cancel()
        ideaJob = scope.launch {
            val result = try {
                withContext(ioDispatcher) {
                    kotlinx.coroutines.withTimeoutOrNull(12_000L) { engine.writeIdeas(seeds, config) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (result.isNullOrEmpty() || key != cachedIdeasKey || ListenHistory.privateSession) return@launch
            val current = mutableState.value
            if (current.profileId != profileIdProvider() || current.personalIdeas != seeds) return@launch
            val byId = result.associateBy { it.id }
            mutableState.value = current.copy(personalIdeas = seeds.map { byId[it.id] ?: it })
        }
    }

    /**
     * Changes the 4-way character mode for FUTURE automatic waves only.
     * Never interrupts the current track and never overrides strict query constraints.
     */
    fun setCharacterMode(mode: DjCharacterMode) {
        val cur = mutableState.value
        if (cur.characterMode == mode) return
        val note = if (cur.active && cur.isStrictQuery) {
            "Режим «${mode.label}» применится к волне после текущего запроса"
        } else {
            null
        }
        mutableState.value = cur.copy(
            characterMode = mode,
            modeAppliesAfterCurrentNote = note,
        )
        // Only drop unconsumed prefetched wave if we are in FREE_FLOW so next refill reflects the new character mode
        if (cur.active && !cur.isStrictQuery && !cur.isStaticMix) {
            prefetchJob?.cancel()
            prefetchJob = null
            prefetchTargetWave = -1
            engine.invalidatePrefetch()
        }
    }

    /**
     * Toggles play/pause on `AiDjScreen`:
     * - When idle / stopped: starts personal flow immediately.
     * - When active: pauses or resumes without resetting track or queue.
     */
    fun togglePlayPause() {
        val cur = mutableState.value
        if (!cur.active || cur.currentTrack == null) {
            if (cur.starting || cur.loading || isStartInFlight()) return
            launchSwitchToPersonalFlow()
            return
        }
        val nextPlaying = !cur.isPlaying
        val nextPhase = if (nextPlaying) {
            if (cur.phase == DjSessionPhase.PAUSED) phaseBeforePause else cur.phase
        } else {
            if (cur.phase != DjSessionPhase.PAUSED) phaseBeforePause = cur.phase
            DjSessionPhase.PAUSED
        }
        mutableState.value = cur.copy(
            isPlaying = nextPlaying,
            phase = nextPhase,
        )
        playbackBridge.setPlaying(nextPlaying)
    }

    fun setPlaybackPlaying(playing: Boolean) {
        val cur = mutableState.value
        if (!cur.active) return
        val nextPhase = if (playing) {
            if (cur.phase == DjSessionPhase.PAUSED) phaseBeforePause else cur.phase
        } else {
            if (cur.phase != DjSessionPhase.PAUSED) phaseBeforePause = cur.phase
            DjSessionPhase.PAUSED
        }
        mutableState.value = cur.copy(isPlaying = playing, phase = nextPhase)
    }

    private fun isStartInFlight(): Boolean = synchronized(startLock) {
        activeOperationJob?.isActive == true && inFlightStartSpec != null
    }

    private fun launchStartOperation(
        spec: StartRequestSpec,
        allowSamePromptRestart: Boolean = false,
        block: suspend () -> Unit,
    ): Boolean {
        val prevJob: Job?
        val newJob: Job
        synchronized(startLock) {
            val currentJob = activeOperationJob
            val currentSpec = inFlightStartSpec
            if (!allowSamePromptRestart &&
                currentJob != null &&
                currentJob.isActive &&
                currentSpec != null &&
                currentSpec.prompt == spec.prompt &&
                currentSpec.lockedDirective == spec.lockedDirective &&
                currentSpec.idea?.id == spec.idea?.id
            ) {
                return false
            }
            prevJob = currentJob
            if (prevJob != null && prevJob.isActive) {
                sessionEpoch.incrementAndGet()
                queryRevision.incrementAndGet()
            }
            startupTimerJob?.cancel()
            startupTimerJob = null
            inFlightStartSpec = spec
            lastStartSpec = spec
            newJob = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } finally {
                    synchronized(startLock) {
                        if (activeOperationJob === coroutineContext[Job]) {
                            inFlightStartSpec = null
                            activeOperationJob = null
                        }
                    }
                }
            }
            activeOperationJob = newJob
        }
        prevJob?.cancel(CancellationException("Startup superseded"))
        newJob.start()
        return true
    }

    /**
     * Cancels an in-flight DJ session startup without blocking user navigation or stopping
     * unrelated playback. Increments epoch and revision so any late response from the
     * cancelled startup can never mutate the queue or invoke [dispatchPlayAt].
     */
    fun cancelStart() {
        val jobToCancel: Job?
        synchronized(startLock) {
            val cur = mutableState.value
            val isStartingNow = cur.starting || cur.loading || cur.phase == DjSessionPhase.LOADING || inFlightStartSpec != null
            if (!isStartingNow) return
            sessionEpoch.incrementAndGet()
            queryRevision.incrementAndGet()
            jobToCancel = activeOperationJob
            activeOperationJob = null
            inFlightStartSpec = null
            startupTimerJob?.cancel()
            startupTimerJob = null
        }
        jobToCancel?.cancel(CancellationException("Startup cancelled by user"))
        val cur = mutableState.value
        val restoredPhase = when {
            !cur.active -> DjSessionPhase.IDLE
            cur.isPlaying -> if (cur.isStrictQuery) DjSessionPhase.STRICT_QUERY else DjSessionPhase.FREE_FLOW
            else -> DjSessionPhase.PAUSED
        }
        mutableState.value = cur.copy(
            loading = false,
            starting = false,
            shifting = false,
            phase = restoredPhase,
            startupStage = null,
            startElapsedMs = 0L,
            startCancelled = true,
            canRetryStart = true,
            lastError = null,
            statusNotice = "Запуск отменён",
        )
    }

    /**
     * Retries the most recent DJ startup request (cancelling any hung in-flight start first).
     */
    fun retryStart() {
        val spec = synchronized(startLock) {
            lastStartSpec ?: StartRequestSpec(prompt = mutableState.value.prompt.trim())
        }
        val idea = spec.idea
        if (idea != null) {
            launchStartOperation(spec, allowSamePromptRestart = true) { startIdea(idea) }
        } else {
            launchStartOperation(spec, allowSamePromptRestart = true) {
                if (spec.prompt.isEmpty()) {
                    startOpenFlowSession()
                } else {
                    startPromptSession(spec.prompt, lockedDirective = spec.lockedDirective)
                }
            }
        }
    }

    suspend fun switchToPersonalFlow(): Result<AiDjWave> = startOpenFlowSession()

    fun launchSwitchToPersonalFlow() {
        val spec = StartRequestSpec(prompt = "")
        launchStartOperation(spec) { switchToPersonalFlow() }
    }

    suspend fun submitPrompt(prompt: String): Result<AiDjWave> {
        val clean = prompt.trim()
        if (clean.isEmpty()) return switchToPersonalFlow()
        return if (mutableState.value.active && !mutableState.value.isStaticMix) {
            redirectSession(clean)
        } else {
            startPromptSession(clean)
        }
    }

    fun launchSubmitPrompt(prompt: String) {
        val clean = prompt.trim()
        val cur = mutableState.value
        val isStartup = !cur.active || cur.isStaticMix || clean.isEmpty()
        if (isStartup) {
            val spec = StartRequestSpec(prompt = clean)
            launchStartOperation(spec) {
                if (clean.isEmpty()) switchToPersonalFlow() else startPromptSession(clean)
            }
        } else {
            activeOperationJob?.cancel()
            activeOperationJob = scope.launch { redirectSession(clean) }
        }
    }

    suspend fun startIdea(idea: DjIdea): Result<AiDjWave> {
        val prompt = idea.queryPrompt.trim()
        if (idea.expiresAtMs <= clock()) {
            val available = withContext(ioDispatcher) {
                kotlinx.coroutines.withTimeoutOrNull(4000L) {
                    engine.verifyIdeaAvailable(idea.planDirective?.retrievalQueries?.firstOrNull() ?: prompt)
                } == true
            }
            if (!available) {
                refreshIdeas()
                playbackBridge.showMessage("Подборка недоступна. Обновил идеи DJ")
                return Result.failure(IllegalStateException("Idea unavailable"))
            }
        }
        return if (prompt.isEmpty()) {
            switchToPersonalFlow()
        } else if (mutableState.value.active && !mutableState.value.isStaticMix) {
            redirectSession(prompt, lockedDirective = idea.planDirective)
        } else {
            startPromptSession(prompt, lockedDirective = idea.planDirective)
        }
    }

    fun launchStartIdea(idea: DjIdea) {
        val clean = idea.queryPrompt.trim()
        val cur = mutableState.value
        val isStartup = !cur.active || cur.isStaticMix || clean.isEmpty()
        if (isStartup) {
            val spec = StartRequestSpec(prompt = clean, lockedDirective = idea.planDirective, idea = idea)
            launchStartOperation(spec) { startIdea(idea) }
        } else {
            activeOperationJob?.cancel()
            activeOperationJob = scope.launch { startIdea(idea) }
        }
    }

    /**
     * Cycles/refreshes daily personal ideas (capped at 3 sets per profile per local day).
     */
    fun refreshIdeas() {
        val ideas = loadOrBuildDailyIdeas(clock(), forceNextSet = true)
        mutableState.value = mutableState.value.copy(personalIdeas = ideas)
        refineIdeas(ideas)
    }

    /**
     * Dismisses an uninteresting idea by downweighting its topic (without blocking any artist)
     * and filling the slot with the next non-dismissed idea.
     */
    fun dismissIdea(ideaId: String) {
        val cur = mutableState.value
        val target = cur.personalIdeas.firstOrNull { it.id == ideaId } ?: return
        engine.activeTasteMemory().dismissIdeaTopic(target.topicId)
        val refreshed = buildDailyIdeasPool(clock(), dailyIdeaSetIndex)
            .filterNot { it.id == ideaId || engine.activeTasteMemory().isTopicDismissed(it.topicId) }
            .take(2)
        mutableState.value = cur.copy(personalIdeas = refreshed)
    }

    /**
     * Explicit `"Сначала"` reset: stops playback & returns to idle view while keeping daily covers & ideas.
     */
    fun resetSession() {
        val profileId = profileIdProvider()
        val mode = mutableState.value.characterMode
        val jobToCancel: Job?
        synchronized(startLock) {
            sessionEpoch.incrementAndGet()
            queryRevision.incrementAndGet()
            jobToCancel = activeOperationJob
            activeOperationJob = null
            inFlightStartSpec = null
            lastStartSpec = null
            startupTimerJob?.cancel()
            startupTimerJob = null
        }
        jobToCancel?.cancel()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        engine.invalidatePrefetch()
        clearSessionTracking()
        playbackBridge.stopPlayback()
        val now = clock()
        mutableState.value = AiDjSessionState(
            phase = DjSessionPhase.IDLE,
            characterMode = mode,
            profileId = profileId,
            dailyOrbitalCovers = dailyOrbitalAlbumArts(now),
            personalIdeas = loadOrBuildDailyIdeas(now, forceNextSet = false),
        )
    }

    /**
     * Profile switch boundary (`DJ.md` §6): clears active session, daily covers cache, and ideas cache
     * with zero cross-profile leaks!
     */
    fun onProfileChanged(newProfileId: String) {
        val cleanProfile = newProfileId.trim().ifEmpty { "default" }
        val jobToCancel: Job?
        synchronized(startLock) {
            sessionEpoch.incrementAndGet()
            queryRevision.incrementAndGet()
            jobToCancel = activeOperationJob
            activeOperationJob = null
            inFlightStartSpec = null
            lastStartSpec = null
            startupTimerJob?.cancel()
            startupTimerJob = null
        }
        jobToCancel?.cancel()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        engine.invalidatePrefetch()
        clearSessionTracking()
        cachedCoversKey = ""
        cachedCovers = emptyList()
        cachedIdeasKey = ""
        generatedFor = ""
        ideaJob?.cancel()
        dailyIdeaSetIndex = 0
        dailyIdeaDateKey = ""
        mutableState.value = AiDjSessionState(
            phase = DjSessionPhase.IDLE,
            profileId = cleanProfile,
        )
    }

    /**
     * Records a conscious early manual skip (<15s) in FREE_FLOW (`DJ.md` §5):
     * after 2 consecutive early skips, rotates direction for future auto-refill
     * without aborting an explicit strict query.
     */
    fun onEarlyManualSkip() {
        val cur = mutableState.value
        if (!cur.active || cur.isStaticMix || cur.isStrictQuery) return
        consecutiveFreeEarlySkips++
        if (consecutiveFreeEarlySkips >= 2) {
            consecutiveFreeEarlySkips = 0
            engine.invalidatePrefetch()
            mutableState.value = cur.copy(islandRotationIndex = cur.islandRotationIndex + 1)
        }
    }

    fun resetEarlySkipStreak() {
        consecutiveFreeEarlySkips = 0
    }

    /**
     * Computes fixed daily Orbital Album Arts (`DJ.md` §1 "Какие обложки показывает C"):
     * - Top 6 distinct albums by 7-day listening time
     * - Plus 3 deterministically shuffled liked albums (seeded by `profileId + localDate`)
     * - Deduplicates cross-service repeats & excludes hidden tracks
     * - Fills gaps from remaining likes & history up to 9
     * - Empty profile -> returns empty list (triggers Variant B fallback!)
     */
    fun dailyOrbitalAlbumArts(nowMs: Long = clock()): List<OrbitalAlbumArt> {
        val profileId = profileIdProvider()
        val dateKey = TimeBucket.localDateKey(nowMs, timeZone)
        val cacheKey = "$profileId|$dateKey"
        if (cachedCoversKey == cacheKey) return cachedCovers

        val hiddenIds = hiddenTrackIdsProvider()
        val listens7d = runCatching { albumListeningProvider() }.getOrDefault(emptyList())
        val likedAlbums = runCatching { likedAlbumsProvider() }.getOrDefault(emptyList())

        // Aggregate 7-day listening time per normalized album key (excluding hidden tracks and non-positive durations)
        val aggMs = LinkedHashMap<String, Long>()
        val aggArt = LinkedHashMap<String, OrbitalAlbumArt>()
        for (stat in listens7d) {
            if (stat.playedMs7d <= 0L) continue
            if (stat.trackId.isNotBlank() && stat.trackId in hiddenIds) continue
            val normKey = normalizeAlbumKey(stat.title, stat.artist, stat.albumKey)
            if (normKey.isEmpty()) continue
            aggMs[normKey] = (aggMs[normKey] ?: 0L) + stat.playedMs7d
            if (normKey !in aggArt) {
                aggArt[normKey] = OrbitalAlbumArt(
                    albumKey = stat.albumKey.ifBlank { normKey },
                    title = stat.title,
                    artist = stat.artist,
                    coverUri = stat.coverUri,
                    reason = "${(stat.playedMs7d / 60_000L).coerceAtLeast(1)} мин за неделю",
                )
            }
        }

        val sortedRecentKeys = aggMs.entries
            .sortedByDescending { it.value }
            .map { it.key }
        val top6Keys = sortedRecentKeys.take(6)
        val top6Set = top6Keys.toHashSet()

        // Deduplicated liked albums excluding hidden & top 6
        val uniqueLiked = LinkedHashMap<String, OrbitalAlbumArt>()
        for (alb in likedAlbums) {
            if (alb.albumKey in hiddenIds) continue
            val normKey = normalizeAlbumKey(alb.title, alb.artist, alb.albumKey)
            if (normKey.isEmpty() || normKey in top6Set || normKey in uniqueLiked) continue
            uniqueLiked[normKey] = alb.copy(reason = alb.reason.ifBlank { "Из любимых" })
        }

        val shuffledLikedKeys = deterministicShuffle(uniqueLiked.keys.toList(), cacheKey)
        val selected = ArrayList<OrbitalAlbumArt>(9)
        val pickedNormKeys = HashSet<String>()

        fun addByKey(normKey: String, art: OrbitalAlbumArt?) {
            if (art == null || selected.size >= 9) return
            if (pickedNormKeys.add(normKey)) selected += art
        }

        // 1. Top 6 by 7d listening time
        for (k in top6Keys) addByKey(k, aggArt[k])
        // 2. 3 random liked albums
        for (k in shuffledLikedKeys.take(3)) addByKey(k, uniqueLiked[k])
        // 3. Fill any gaps from remaining liked, then remaining 7d history
        for (k in shuffledLikedKeys.drop(3)) addByKey(k, uniqueLiked[k])
        for (k in sortedRecentKeys.drop(6)) addByKey(k, aggArt[k])

        cachedCoversKey = cacheKey
        cachedCovers = selected.toList()
        return cachedCovers
    }

    fun startStaticMixSession(title: String, tracks: List<DualTrackItem>): Boolean {
        if (tracks.isEmpty()) return false
        val epoch: Long
        val jobToCancel: Job?
        synchronized(startLock) {
            epoch = sessionEpoch.incrementAndGet()
            queryRevision.incrementAndGet()
            jobToCancel = activeOperationJob
            activeOperationJob = null
            inFlightStartSpec = null
            startupTimerJob?.cancel()
            startupTimerJob = null
        }
        jobToCancel?.cancel()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        clearSessionTracking()

        val entries = tracks.map { track ->
            AiDjQueueEntry(
                track = track,
                waveNumber = 1,
                djLine = "",
                sessionTitle = title,
                phase = DjSessionPhase.FREE_FLOW,
            )
        }
        if (epoch != sessionEpoch.get()) return false
        mutableState.value = mutableState.value.copy(
            active = true,
            isStaticMix = true,
            loading = false,
            starting = false,
            shifting = false,
            sessionTitle = title,
            waveNumber = 1,
            currentIndex = 0,
            entries = entries,
            phase = DjSessionPhase.FREE_FLOW,
            isPlaying = true,
            statusNotice = null,
            modeAppliesAfterCurrentNote = null,
            isStrictQuery = false,
            isFullOrderOst = false,
            startupStage = null,
            startElapsedMs = 0L,
            canRetryStart = false,
            startCancelled = false,
        )
        dispatchPlayAt(entries, 0, title)
        playbackBridge.openPlayerUi()
        return true
    }

    fun enqueueTrack(track: DualTrackItem, next: Boolean): Boolean {
        val cur = mutableState.value
        if (!cur.active || cur.currentIndex !in cur.entries.indices) return false
        val insertAt = if (next) cur.currentIndex + 1 else cur.entries.size
        val entry = AiDjQueueEntry(
            track = track,
            waveNumber = cur.currentEntry?.waveNumber ?: cur.waveNumber,
            djLine = cur.djLine,
            sessionTitle = cur.sessionTitle,
            isManual = true,
            phase = cur.phase,
        )
        val updated = cur.entries.toMutableList().apply { add(insertAt, entry) }
        mutableState.value = cur.copy(entries = updated)
        playbackBridge.syncQueue(updated, cur.currentIndex, cur.sessionTitle)
        return true
    }

    suspend fun startOpenFlowSession(): Result<AiDjWave> = startPromptSession("")

    private fun startupStageText(prompt: String, aiConfigured: Boolean, elapsedMs: Long): String {
        val elapsedSec = (elapsedMs / 1000L).coerceAtLeast(1L)
        return when {
            elapsedMs >= SLOW_START_THRESHOLD_MS -> {
                if (aiConfigured) {
                    "Ждём ответ модели и каталогов · $elapsedSec с"
                } else {
                    "Ждём ответ каталогов · $elapsedSec с"
                }
            }
            prompt.isNotBlank() -> "Подбираем треки по запросу…"
            aiConfigured -> "Готовим ваш поток…"
            else -> "Подбираем поток…"
        }
    }

    suspend fun startPromptSession(
        prompt: String,
        lockedDirective: DjDirective? = null,
    ): Result<AiDjWave> {
        val cleanPrompt = prompt.trim()
        val config = configProvider()
        val profileId = profileIdProvider()
        val epoch = sessionEpoch.incrementAndGet()
        val rev = queryRevision.incrementAndGet()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        clearSessionTracking()
        synchronized(startLock) {
            val currentLast = lastStartSpec
            if (currentLast == null ||
                currentLast.prompt != cleanPrompt ||
                currentLast.lockedDirective != lockedDirective
            ) {
                lastStartSpec = StartRequestSpec(prompt = cleanPrompt, lockedDirective = lockedDirective)
            }
        }

        val providerLabel = if (config.isConfigured) config.provider.displayName.uppercase() else "ЛОКАЛЬНО"
        val pendingTitle = deriveSessionTitle(cleanPrompt, wave = null)
        val characterMode = mutableState.value.characterMode
        val startedAtMs = clock()
        val startedMonoMs = monotonicClockMs()
        val initialStage = startupStageText(cleanPrompt, config.isConfigured, elapsedMs = 0L)

        withContext(mainDispatcher) {
            if (epoch == sessionEpoch.get() && rev == queryRevision.get() && profileId == profileIdProvider()) {
                mutableState.value = mutableState.value.copy(
                    loading = true,
                    starting = true,
                    shifting = false,
                    phase = DjSessionPhase.LOADING,
                    prompt = cleanPrompt,
                    providerLabel = providerLabel,
                    sessionTitle = pendingTitle,
                    startupStage = initialStage,
                    startElapsedMs = 0L,
                    canRetryStart = false,
                    startCancelled = false,
                    lastError = null,
                    statusNotice = null,
                    modeAppliesAfterCurrentNote = null,
                    profileId = profileId,
                )
            }
        }

        if (epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
            return Result.failure(CancellationException("Session superseded"))
        }

        val timerJob = if (startStageTickMs > 0L) {
            scope.launch {
                while (true) {
                    delay(startStageTickMs)
                    if (epoch != sessionEpoch.get() || rev != queryRevision.get()) break
                    val elapsed = (clock() - startedAtMs).coerceAtLeast(0L)
                    val stage = startupStageText(cleanPrompt, config.isConfigured, elapsed)
                    withContext(mainDispatcher) {
                        val cur = mutableState.value
                        if (cur.starting && epoch == sessionEpoch.get() && rev == queryRevision.get()) {
                            mutableState.value = cur.copy(
                                startElapsedMs = elapsed,
                                startupStage = stage,
                            )
                        }
                    }
                }
            }
        } else {
            null
        }
        synchronized(startLock) {
            startupTimerJob?.cancel()
            startupTimerJob = timerJob
        }

        return try {
            val res = withContext(ioDispatcher) {
                engine.startWave(
                    prompt = cleanPrompt,
                    waveSize = waveSize,
                    characterMode = characterMode,
                    lockedDirective = lockedDirective,
                )
            }

            opMutex.withLock {
                if (epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
                    return@withLock Result.failure(CancellationException("Session superseded"))
                }

                val wave = res.getOrNull()
                if (wave == null || wave.tracks.isEmpty()) {
                    val msg = res.exceptionOrNull()?.message ?: noMatchMessageFor(cleanPrompt, wave?.directive)
                    var applied = false
                    withContext(mainDispatcher) {
                        if (epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
                            return@withContext
                        }
                        val cur = mutableState.value
                        mutableState.value = cur.copy(
                            loading = false,
                            starting = false,
                            shifting = false,
                            phase = if (cur.active) cur.phase else DjSessionPhase.IDLE,
                            startupStage = null,
                            startElapsedMs = 0L,
                            startCancelled = false,
                            canRetryStart = true,
                            lastError = msg,
                        )
                        playbackBridge.showMessage(msg)
                        applied = true
                    }
                    if (!applied) return@withLock Result.failure(CancellationException("Session superseded"))
                    return@withLock res.takeIf { it.isFailure } ?: Result.failure(IllegalStateException(msg))
                }

                recordWaveSessionMetadata(wave)
                val isStrict = wave.directive.constraints.isStrictBoundary
                val phase = if (isStrict) DjSessionPhase.STRICT_QUERY else DjSessionPhase.FREE_FLOW
                val title = deriveSessionTitle(cleanPrompt, wave)
                val entries = wave.tracks.map { track ->
                    AiDjQueueEntry(
                        track = track,
                        waveNumber = 1,
                        djLine = wave.djLine,
                        sessionTitle = title,
                        phase = phase,
                    )
                }
                val transientNotice = if (wave.hadTransientError) "Часть треков недоступна" else null

                var committed = false
                withContext(mainDispatcher) {
                    if (epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
                        return@withContext
                    }
                    mutableState.value = mutableState.value.copy(
                        active = true,
                        isStaticMix = false,
                        loading = false,
                        starting = false,
                        shifting = false,
                        prompt = cleanPrompt,
                        providerLabel = providerLabel,
                        sessionTitle = title,
                        djLine = wave.djLine,
                        waveNumber = 1,
                        islandRotationIndex = 0,
                        currentIndex = 0,
                        entries = entries,
                        lastDirective = wave.directive,
                        lastError = null,
                        phase = phase,
                        isPlaying = true,
                        statusNotice = transientNotice,
                        modeAppliesAfterCurrentNote = null,
                        isStrictQuery = isStrict,
                        isFullOrderOst = wave.directive.constraints.fullOrder,
                        profileId = profileId,
                        startupStage = null,
                        startElapsedMs = 0L,
                        canRetryStart = false,
                        startCancelled = false,
                    )
                    dispatchPlayAt(entries, 0, title)
                    val dispatchMs = (monotonicClockMs() - startedMonoMs).coerceAtLeast(0L)
                    val firstTrack = entries.firstOrNull()?.track
                    val pending = if (firstTrack != null) {
                        StartupAudioTiming(
                            epoch = epoch,
                            trackId = firstTrack.id,
                            service = firstTrack.service,
                            startedMonoMs = startedMonoMs,
                            dispatchMs = dispatchMs,
                            firstAudioMs = null,
                            prompt = cleanPrompt,
                            wave = wave,
                        )
                    } else null
                    pendingFirstAudio = pending
                    lastTiming = pending
                    logCommandDispatched(cleanPrompt, wave, dispatchMs)
                    playbackBridge.openPlayerUi()
                    val forceNextWavePrefetch = wave.usedFastLocalStart
                    maybePrefetchNextWaveLocked(currentEpochKey(phase, 1), force = forceNextWavePrefetch)
                    committed = true
                }
                if (committed) Result.success(wave) else Result.failure(CancellationException("Session superseded"))
            }
        } finally {
            timerJob?.cancel()
            synchronized(startLock) {
                if (startupTimerJob === timerJob) {
                    startupTimerJob = null
                }
            }
            withContext(NonCancellable + mainDispatcher) {
                val cur = mutableState.value
                if ((cur.loading || cur.starting) &&
                    epoch == sessionEpoch.get() &&
                    rev == queryRevision.get() &&
                    profileId == profileIdProvider()
                ) {
                    val restoredPhase = when {
                        !cur.active -> DjSessionPhase.IDLE
                        cur.isPlaying -> if (cur.isStrictQuery) DjSessionPhase.STRICT_QUERY else DjSessionPhase.FREE_FLOW
                        else -> DjSessionPhase.PAUSED
                    }
                    mutableState.value = cur.copy(
                        loading = false,
                        starting = false,
                        shifting = false,
                        phase = restoredPhase,
                        startupStage = null,
                        startElapsedMs = 0L,
                        canRetryStart = !cur.active,
                    )
                }
            }
        }
    }

    suspend fun shiftWave(): Result<AiDjWave> {
        val cur = mutableState.value
        if (!cur.active) return startOpenFlowSession()
        val config = configProvider()
        val profileId = cur.profileId
        val epoch = sessionEpoch.get()
        val rev = queryRevision.incrementAndGet()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        return opMutex.withLock {
            val snapshot = mutableState.value
            if (!snapshot.active || epoch != sessionEpoch.get() || profileId != profileIdProvider()) {
                return@withLock Result.failure(CancellationException("Session ended"))
            }

            withContext(mainDispatcher) {
                mutableState.value = mutableState.value.copy(shifting = true, lastError = null)
            }
            try {
                val ctx = buildSessionContext(snapshot)
                val res = withContext(ioDispatcher) {
                    engine.shiftWave(ctx, waveSize = waveSize)
                }

                if (epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
                    return@withLock Result.failure(CancellationException("Session superseded"))
                }

                val wave = res.getOrNull()
                if (wave == null || wave.tracks.isEmpty()) {
                    val msg = res.exceptionOrNull()?.message ?: "Не удалось переключить волну"
                    withContext(mainDispatcher) {
                        mutableState.value = mutableState.value.copy(shifting = false, lastError = msg)
                        playbackBridge.showMessage(msg)
                    }
                    return@withLock res.takeIf { it.isFailure } ?: Result.failure(IllegalStateException(msg))
                }

                recordWaveSessionMetadata(wave)
                withContext(mainDispatcher) {
                    val latest = mutableState.value
                    if (!latest.active ||
                        epoch != sessionEpoch.get() ||
                        rev != queryRevision.get() ||
                        profileId != profileIdProvider()
                    ) {
                        return@withContext Result.failure<AiDjWave>(CancellationException("Session superseded"))
                    }
                    val latestCurrentUid = latest.currentEntry?.uid
                    val startCurrentUid = snapshot.currentEntry?.uid
                    val userMovedDuringShift =
                        latestCurrentUid != startCurrentUid || latest.currentIndex != snapshot.currentIndex
                    val paused = !latest.isPlaying || latest.phase == DjSessionPhase.PAUSED
                    val autoPlay = !paused && !userMovedDuringShift

                    val nextWaveNum = latest.waveNumber + 1
                    val nextIslandIdx = latest.islandRotationIndex + 1
                    val title = deriveSessionTitle(latest.prompt, wave)
                    val phase = if (wave.directive.constraints.isStrictBoundary) DjSessionPhase.STRICT_QUERY else DjSessionPhase.FREE_FLOW
                    val newEntries = wave.tracks.map { track ->
                        AiDjQueueEntry(
                            track = track,
                            waveNumber = nextWaveNum,
                            djLine = wave.djLine,
                            sessionTitle = title,
                            phase = phase,
                        )
                    }

                    val manualPreserved = latest.upcomingEntries.filter { it.isManual }
                    val historyPrefix = if (latest.currentIndex >= 0) {
                        latest.entries.take(latest.currentIndex + 1).takeLast(MAX_HISTORY_TAIL)
                    } else {
                        emptyList()
                    }
                    val merged = historyPrefix + newEntries.take(1) + manualPreserved + newEntries.drop(1)
                    // When the user paused or moved to another track while the wave was loading, keep that
                    // selection as the current entry and place the new wave right after it (no auto-play).
                    val targetIdx = if (autoPlay) {
                        historyPrefix.size
                    } else if (historyPrefix.isNotEmpty()) {
                        historyPrefix.lastIndex
                    } else {
                        0
                    }
                    val providerLabel = if (config.isConfigured) config.provider.displayName.uppercase() else "ЛОКАЛЬНО"

                    mutableState.value = latest.copy(
                        active = true,
                        loading = false,
                        shifting = false,
                        providerLabel = providerLabel,
                        sessionTitle = title,
                        djLine = wave.djLine,
                        waveNumber = nextWaveNum,
                        islandRotationIndex = nextIslandIdx,
                        currentIndex = targetIdx,
                        entries = merged,
                        lastDirective = wave.directive,
                        lastError = null,
                        phase = if (autoPlay) phase else if (paused) DjSessionPhase.PAUSED else latest.phase,
                        isPlaying = if (autoPlay) true else (!paused && latest.isPlaying),
                        statusNotice = if (autoPlay) null else latest.statusNotice,
                        isStrictQuery = if (autoPlay) phase == DjSessionPhase.STRICT_QUERY else latest.isStrictQuery,
                        isFullOrderOst = if (autoPlay) wave.directive.constraints.fullOrder else latest.isFullOrderOst,
                    )
                    if (autoPlay) {
                        dispatchPlayAt(merged, targetIdx, title)
                        playbackBridge.showMessage("ИИ DJ переключил волну")
                        maybePrefetchNextWaveLocked(currentEpochKey(phase, nextWaveNum))
                    } else {
                        playbackBridge.syncQueue(merged, targetIdx, title)
                    }
                    Result.success(wave)
                }
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    if (epoch == sessionEpoch.get()) {
                        mutableState.value = mutableState.value.copy(shifting = false)
                    }
                }
            }
        }
    }

    suspend fun redirectSession(
        newPrompt: String,
        lockedDirective: DjDirective? = null,
    ): Result<AiDjWave> {
        val cleanPrompt = newPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            return mutableState.value.currentEntry?.let {
                Result.failure(IllegalArgumentException("Пустой запрос"))
            } ?: startOpenFlowSession()
        }

        val cur = mutableState.value
        if (!cur.active) return startPromptSession(cleanPrompt, lockedDirective)
        val config = configProvider()
        val profileId = cur.profileId
        val epoch = sessionEpoch.get()
        val rev = queryRevision.incrementAndGet()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        val snapshotBefore = mutableState.value
        if (!snapshotBefore.active || epoch != sessionEpoch.get() || profileId != profileIdProvider()) {
            return Result.failure(CancellationException("Session ended"))
        }

        withContext(mainDispatcher) {
            if (epoch == sessionEpoch.get() && rev == queryRevision.get()) {
                mutableState.value = mutableState.value.copy(shifting = true, lastError = null)
            }
        }
        try {
            val res = withContext(ioDispatcher) {
                engine.startWave(
                    prompt = cleanPrompt,
                    waveSize = waveSize,
                    characterMode = snapshotBefore.characterMode,
                    lockedDirective = lockedDirective,
                )
            }

            return opMutex.withLock {
                val snapshot = mutableState.value
                if (!snapshot.active || epoch != sessionEpoch.get() || rev != queryRevision.get() || profileId != profileIdProvider()) {
                    return@withLock Result.failure(CancellationException("Session superseded"))
                }

                val wave = res.getOrNull()
                if (wave == null || wave.tracks.isEmpty()) {
                    // Preserve old active flow on error (`DJ.md` §1 "не потерять старый поток при ошибке")!
                    val msg = res.exceptionOrNull()?.message ?: noMatchMessageFor(cleanPrompt, wave?.directive)
                    withContext(mainDispatcher) {
                        mutableState.value = mutableState.value.copy(shifting = false, lastError = msg)
                        playbackBridge.showMessage(msg)
                    }
                    return@withLock res.takeIf { it.isFailure } ?: Result.failure(IllegalStateException(msg))
                }

                // Reset strict cursor for new theme while preserving manual queue insertions!
                clearSessionTracking()
                recordWaveSessionMetadata(wave)

                val nextWaveNum = snapshot.waveNumber + 1
                val isStrict = wave.directive.constraints.isStrictBoundary
                val phase = if (isStrict) DjSessionPhase.STRICT_QUERY else DjSessionPhase.FREE_FLOW
                val title = deriveSessionTitle(cleanPrompt, wave)
                val newEntries = wave.tracks.map { track ->
                    AiDjQueueEntry(
                        track = track,
                        waveNumber = nextWaveNum,
                        djLine = wave.djLine,
                        sessionTitle = title,
                        phase = phase,
                    )
                }

                val manualPreserved = snapshot.upcomingEntries.filter { it.isManual }
                val historyPrefix = if (snapshot.currentIndex >= 0) {
                    snapshot.entries.take(snapshot.currentIndex + 1).takeLast(MAX_HISTORY_TAIL)
                } else {
                    emptyList()
                }
                val merged = historyPrefix + newEntries.take(1) + manualPreserved + newEntries.drop(1)
                val targetIdx = historyPrefix.size
                val providerLabel = if (config.isConfigured) config.provider.displayName.uppercase() else "ЛОКАЛЬНО"

                withContext(mainDispatcher) {
                    mutableState.value = mutableState.value.copy(
                        active = true,
                        loading = false,
                        shifting = false,
                        prompt = cleanPrompt,
                        providerLabel = providerLabel,
                        sessionTitle = title,
                        djLine = wave.djLine,
                        waveNumber = nextWaveNum,
                        islandRotationIndex = 0,
                        currentIndex = targetIdx,
                        entries = merged,
                        lastDirective = wave.directive,
                        lastError = null,
                        phase = phase,
                        isPlaying = true,
                        statusNotice = if (wave.hadTransientError) "Часть треков недоступна" else null,
                        modeAppliesAfterCurrentNote = null,
                        isStrictQuery = isStrict,
                        isFullOrderOst = wave.directive.constraints.fullOrder,
                    )
                    dispatchPlayAt(merged, targetIdx, title)
                    playbackBridge.showMessage("ИИ DJ перестроил поток (Spotify + YT Music)")
                    maybePrefetchNextWaveLocked(currentEpochKey(phase, nextWaveNum))
                }
                Result.success(wave)
            }
        } finally {
            withContext(NonCancellable + mainDispatcher) {
                if (epoch == sessionEpoch.get() && rev == queryRevision.get()) {
                    mutableState.value = mutableState.value.copy(shifting = false)
                }
            }
        }
    }

    fun launchStartPrompt(prompt: String, onFinished: (Result<AiDjWave>) -> Unit = {}) {
        val clean = prompt.trim()
        val spec = StartRequestSpec(prompt = clean)
        launchStartOperation(spec) {
            val res = startPromptSession(clean)
            onFinished(res)
        }
    }

    fun launchShiftWave() {
        activeOperationJob?.cancel()
        activeOperationJob = scope.launch { shiftWave() }
    }

    fun launchRedirect(newPrompt: String) {
        if (newPrompt.isBlank()) return
        activeOperationJob?.cancel()
        activeOperationJob = scope.launch { redirectSession(newPrompt) }
    }

    fun playNext() {
        val cur = mutableState.value
        if (!cur.active) return
        val nextIdx = cur.currentIndex + 1
        if (nextIdx in cur.entries.indices) {
            moveToIndex(nextIdx)
            return
        }
        if (cur.isStaticMix) {
            if (cur.entries.size > 1) moveToIndex(0)
            return
        }
        val stopFinite = cur.lastDirective?.constraints?.let { it.stopAfterLimit && it.finiteLimit != null } == true
        if (stopFinite) {
            // Finite limit + "потом выключи" reached end -> stop cleanly with ZERO auto-continuation!
            sessionEpoch.incrementAndGet()
            prefetchJob?.cancel()
            prefetchJob = null
            playbackBridge.stopPlayback()
            mutableState.value = cur.copy(
                active = false,
                isPlaying = false,
                phase = DjSessionPhase.STOPPED,
                statusNotice = null,
            )
            return
        }
        if (!cur.shifting && !cur.loading) {
            val key = currentEpochKey(cur.phase, cur.waveNumber)
            activeOperationJob?.cancel()
            activeOperationJob = scope.launch {
                ensureAndAdvanceAtEnd(key)
            }
        }
    }

    fun playPrevious() {
        val cur = mutableState.value
        if (!cur.active || cur.entries.isEmpty()) return
        val prevIdx = (cur.currentIndex - 1).coerceAtLeast(0)
        moveToIndex(prevIdx)
    }

    fun skipToIndex(index: Int) {
        val cur = mutableState.value
        if (!cur.active || index !in cur.entries.indices) return
        moveToIndex(index)
    }

    fun skipToUid(uid: String): Boolean {
        val cur = mutableState.value
        if (!cur.active) return false
        val idx = cur.entries.indexOfFirst { it.uid == uid }
        if (idx < 0) return false
        moveToIndex(idx)
        return true
    }

    data class RemovedEntry(val entry: AiDjQueueEntry, val index: Int)

    fun removeByUidWithUndo(uid: String): RemovedEntry? {
        val cur = mutableState.value
        if (!cur.active) return null
        val idx = cur.entries.indexOfFirst { it.uid == uid }
        if (idx < 0 || idx == cur.currentIndex) return null
        val removed = cur.entries[idx]
        val updated = cur.entries.toMutableList().apply { removeAt(idx) }
        val newCurrent = if (idx < cur.currentIndex) cur.currentIndex - 1 else cur.currentIndex
        mutableState.value = cur.copy(entries = updated, currentIndex = newCurrent)
        playbackBridge.syncQueue(updated, newCurrent, cur.sessionTitle)
        maybePrefetchNextWaveLocked(currentEpochKey(cur.phase, cur.waveNumber))
        return RemovedEntry(removed, idx)
    }

    fun restoreEntry(removed: RemovedEntry): Boolean {
        val cur = mutableState.value
        if (!cur.active) return false
        val insertAt = removed.index.coerceIn((cur.currentIndex + 1).coerceAtMost(cur.entries.size), cur.entries.size)
        val updated = cur.entries.toMutableList().apply { add(insertAt, removed.entry) }
        mutableState.value = cur.copy(entries = updated)
        playbackBridge.syncQueue(updated, cur.currentIndex, cur.sessionTitle)
        return true
    }

    fun removeByUid(uid: String): Boolean = removeByUidWithUndo(uid) != null

    fun reorderByUid(fromUid: String, targetUid: String, after: Boolean): Boolean {
        val cur = mutableState.value
        if (!cur.active || fromUid == targetUid) return false
        val fromIdx = cur.entries.indexOfFirst { it.uid == fromUid }
        val targetIdx = cur.entries.indexOfFirst { it.uid == targetUid }
        if (fromIdx <= cur.currentIndex || targetIdx <= cur.currentIndex) return false
        val list = cur.entries.toMutableList()
        val moved = list.removeAt(fromIdx)
        val newTargetIdx = list.indexOfFirst { it.uid == targetUid }
        if (newTargetIdx < 0) return false
        val insertAt = if (after) newTargetIdx + 1 else newTargetIdx
        list.add(insertAt.coerceIn(cur.currentIndex + 1, list.size), moved)
        mutableState.value = cur.copy(entries = list)
        playbackBridge.syncQueue(list, cur.currentIndex, cur.sessionTitle)
        return true
    }

    fun clearUpcoming() {
        val cur = mutableState.value
        if (!cur.active || cur.currentIndex !in cur.entries.indices) return
        val kept = cur.entries.take(cur.currentIndex + 1)
        mutableState.value = cur.copy(entries = kept)
        playbackBridge.syncQueue(kept, cur.currentIndex, cur.sessionTitle)
        maybePrefetchNextWaveLocked(currentEpochKey(cur.phase, cur.waveNumber))
    }

    fun onLocalAutoAdvanced(videoIdOrSpotifyId: String): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack || videoIdOrSpotifyId.isBlank()) return false
        val currentEntry = cur.currentEntry
        if (currentEntry != null && currentEntry.track.id == videoIdOrSpotifyId) return false
        val nextIdx = (cur.currentIndex + 1 until cur.entries.size).firstOrNull {
            cur.entries[it].track.id == videoIdOrSpotifyId
        } ?: return false
        resetEarlySkipStreak()
        val target = cur.entries[nextIdx]
        val nextStrict = target.phase == DjSessionPhase.STRICT_QUERY
        mutableState.value = cur.copy(
            currentIndex = nextIdx,
            djLine = target.djLine,
            sessionTitle = target.sessionTitle,
            phase = target.phase,
            isStrictQuery = nextStrict,
            statusNotice = target.transitionNotice,
            modeAppliesAfterCurrentNote = if (!nextStrict) null else cur.modeAppliesAfterCurrentNote,
        )
        playbackBridge.syncQueue(cur.entries, nextIdx, target.sessionTitle)
        maybePrefetchNextWaveLocked(currentEpochKey(target.phase, target.waveNumber))
        return true
    }

    fun onLocalSliceEnded(): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack) return false
        resetEarlySkipStreak()
        playNext()
        return true
    }

    fun onSpotifyTrackEnded(trackId: String): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack) return false
        val curTrack = cur.currentTrack ?: return false
        if (curTrack.service != ServiceSource.SPOTIFY) return false
        if (trackId.isNotBlank() && curTrack.id != trackId) return false
        resetEarlySkipStreak()
        playNext()
        return true
    }

    fun deactivate() {
        val cur = mutableState.value
        pendingFirstAudio = null
        if (!cur.active && !cur.loading && !cur.starting && !isStartInFlight()) return
        val profileId = cur.profileId
        val mode = cur.characterMode
        val jobToCancel: Job?
        synchronized(startLock) {
            sessionEpoch.incrementAndGet()
            queryRevision.incrementAndGet()
            jobToCancel = activeOperationJob
            activeOperationJob = null
            inFlightStartSpec = null
            startupTimerJob?.cancel()
            startupTimerJob = null
        }
        jobToCancel?.cancel()
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        engine.invalidatePrefetch()
        clearSessionTracking()
        mutableState.value = AiDjSessionState(
            phase = DjSessionPhase.IDLE,
            characterMode = mode,
            profileId = profileId,
            dailyOrbitalCovers = cachedCovers,
        )
    }

    private fun moveToIndex(index: Int) {
        val cur = mutableState.value
        if (!cur.active || index !in cur.entries.indices) return
        val target = cur.entries[index]
        val nextStrict = target.phase == DjSessionPhase.STRICT_QUERY
        mutableState.value = cur.copy(
            currentIndex = index,
            djLine = target.djLine,
            sessionTitle = target.sessionTitle,
            phase = target.phase,
            isPlaying = true,
            isStrictQuery = nextStrict,
            statusNotice = target.transitionNotice,
            modeAppliesAfterCurrentNote = if (!nextStrict) null else cur.modeAppliesAfterCurrentNote,
        )
        dispatchPlayAt(cur.entries, index, target.sessionTitle)
        maybePrefetchNextWaveLocked(currentEpochKey(target.phase, target.waveNumber))
    }

    private fun dispatchPlayAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
        isSwitchingTrack = true
        try {
            playbackBridge.playTrackAt(entries, index, sessionTitle)
            playbackBridge.syncQueue(entries, index, sessionTitle)
        } finally {
            isSwitchingTrack = false
        }
    }

    private fun effectivePrefetchThreshold(cur: AiDjSessionState): Int {
        val remainingDurationMs = cur.upcomingEntries.sumOf { it.track.durationMs.coerceAtLeast(30_000L) }
        return when {
            lastMeasuredLatencyMs >= 4_000L -> 4
            lastMeasuredLatencyMs >= 2_500L || (remainingDurationMs in 1L..90_000L && lastMeasuredLatencyMs >= 1_500L) -> 3
            else -> AiDjEngine.PREFETCH_THRESHOLD_TRACKS
        }
    }

    @Volatile private var pendingFirstAudio: StartupAudioTiming? = null
    @Volatile private var lastTiming: StartupAudioTiming? = null

    fun lastStartupTiming(): StartupAudioTiming? = lastTiming

    fun onPlaybackOutputConfirmed(trackId: String, service: ServiceSource): Boolean {
        val p = pendingFirstAudio ?: return false
        if (p.epoch != sessionEpoch.get()) {
            pendingFirstAudio = null
            return false
        }
        if (p.trackId != trackId || p.service != service) return false
        val firstAudioMs = (monotonicClockMs() - p.startedMonoMs).coerceAtLeast(0L)
        val confirmed = p.copy(firstAudioMs = firstAudioMs)
        pendingFirstAudio = null
        lastTiming = confirmed
        p.wave?.let { logFirstAudio(p.prompt, it, confirmed.dispatchMs, firstAudioMs) }
        return true
    }

    fun onPlaybackStartFailed(trackId: String, service: ServiceSource) {
        val p = pendingFirstAudio ?: return
        if (p.trackId == trackId && p.service == service) {
            pendingFirstAudio = null
        }
    }

    private fun logCommandDispatched(prompt: String, wave: AiDjWave, dispatchMs: Long) {
        val t = wave.stageTimings
        runCatching {
            Log.i(
                STARTUP_TAG,
                "dispatch kind=${if (prompt.isBlank()) "open_flow" else "prompt"} " +
                    "fastLocal=${wave.usedFastLocalStart} tracks=${wave.tracks.size} " +
                    "librarySyncMs=${t.librarySyncMs} directiveMs=${t.directiveMs} " +
                    "retrievalMs=${t.retrievalMs} verifyMs=${t.verifyMs} dispatchMs=$dispatchMs",
            )
        }
    }

    private fun logFirstAudio(prompt: String, wave: AiDjWave, dispatchMs: Long, firstAudioMs: Long) {
        val t = wave.stageTimings
        runCatching {
            Log.i(
                STARTUP_TAG,
                "firstAudio kind=${if (prompt.isBlank()) "open_flow" else "prompt"} " +
                    "fastLocal=${wave.usedFastLocalStart} tracks=${wave.tracks.size} " +
                    "librarySyncMs=${t.librarySyncMs} directiveMs=${t.directiveMs} " +
                    "retrievalMs=${t.retrievalMs} verifyMs=${t.verifyMs} dispatchMs=$dispatchMs firstAudioMs=$firstAudioMs",
            )
        }
    }

    private fun maybePrefetchNextWaveLocked(key: SessionEpochKey, force: Boolean = false) {
        val cur = mutableState.value
        if (!cur.active || cur.isStaticMix || cur.loading || cur.shifting) return
        val stopFinite = cur.lastDirective?.constraints?.let { it.stopAfterLimit && it.finiteLimit != null } == true
        if (stopFinite) return

        val curEntry = cur.currentEntry ?: return
        val curWave = curEntry.waveNumber
        val latestWave = cur.entries.lastOrNull()?.waveNumber ?: curWave
        if (latestWave > curWave) return

        val remaining = cur.remainingInCurrentWave
        val threshold = effectivePrefetchThreshold(cur)
        if (!force && remaining > threshold) return

        val targetWave = curWave + 1
        if (prefetchTargetWave == targetWave && prefetchJob?.isActive == true) return

        prefetchTargetWave = targetWave
        val ctx = buildSessionContext(cur, waveNumOverride = curWave)
        val snapshotExhausted = strictExhaustedTransitioned
        val snapshotRetries = strictTransientRetries

        prefetchJob = scope.launch {
            val fetched = withContext(ioDispatcher) {
                fetchNextOrPersonalFallback(
                    cur = cur,
                    ctx = ctx,
                    alreadyExhaustedTransitioned = snapshotExhausted,
                    currentTransientRetries = snapshotRetries,
                    remaining = remaining,
                    threshold = threshold,
                    force = force,
                )
            } ?: return@launch

            withContext(mainDispatcher) {
                val latest = mutableState.value
                if (!latest.active || !isEpochValid(key)) return@withContext
                applyFetchResultDeltaOnMain(fetched)
                val wave = fetched.wave ?: return@withContext
                if (wave.tracks.isEmpty()) return@withContext
                if ((latest.entries.lastOrNull()?.waveNumber ?: 0) >= targetWave) return@withContext

                val nextPhase = fetched.nextPhase
                val transitionNotice = fetched.transitionNotice
                val existingKeys = buildSet {
                    addAll(allSessionTrackKeys)
                    latest.entries.forEach {
                        add(it.track.uri)
                        add(it.track.id)
                    }
                }
                val freshTracks = wave.tracks.filter { it.uri !in existingKeys && it.id !in existingKeys }
                if (freshTracks.isEmpty()) return@withContext

                recordWaveSessionMetadata(wave)
                val nextIslandIdx = if (nextPhase == DjSessionPhase.FREE_FLOW) {
                    latest.islandRotationIndex + 1
                } else {
                    latest.islandRotationIndex
                }
                val title = if (nextPhase == DjSessionPhase.FREE_FLOW && latest.isStrictQuery) {
                    deriveSessionTitle("", wave)
                } else {
                    deriveSessionTitle(latest.prompt, wave)
                }

                val appended = freshTracks.mapIndexed { idx, track ->
                    AiDjQueueEntry(
                        track = track,
                        waveNumber = targetWave,
                        djLine = wave.djLine,
                        sessionTitle = title,
                        phase = nextPhase,
                        transitionNotice = if (idx == 0) transitionNotice else null,
                    )
                }
                val merged = latest.entries + appended
                mutableState.value = latest.copy(
                    waveNumber = targetWave,
                    islandRotationIndex = nextIslandIdx,
                    entries = merged,
                    lastDirective = wave.directive,
                )
                playbackBridge.syncQueue(merged, latest.currentIndex, latest.sessionTitle)
            }
        }
    }

    private suspend fun ensureAndAdvanceAtEnd(key: SessionEpochKey) {
        opMutex.withLock {
            val cur = mutableState.value
            if (!cur.active || cur.isStaticMix || !isEpochValid(key)) return@withLock
            val nextExisting = cur.currentIndex + 1
            if (nextExisting in cur.entries.indices) {
                withContext(mainDispatcher) {
                    if (isEpochValid(key) && mutableState.value.active) {
                        moveToIndex(nextExisting)
                    }
                }
                return@withLock
            }
            val curWave = cur.currentEntry?.waveNumber ?: cur.waveNumber
            val targetWave = curWave + 1

            try {
                val activePrefetch = withContext(mainDispatcher) {
                    if (isEpochValid(key)) {
                        mutableState.value = mutableState.value.copy(shifting = true)
                    }
                    prefetchJob?.takeIf { it.isActive && prefetchTargetWave == targetWave }
                }
                activePrefetch?.join()
                if (!isEpochValid(key)) return@withLock

                val postPrefetch = mutableState.value
                if (!postPrefetch.active) return@withLock
                val readyIdx = postPrefetch.currentIndex + 1
                if (readyIdx in postPrefetch.entries.indices) {
                    withContext(mainDispatcher) {
                        if (isEpochValid(key) && mutableState.value.active) {
                            moveToIndex(readyIdx)
                        }
                    }
                    return@withLock
                }
                if ((postPrefetch.entries.lastOrNull()?.waveNumber ?: 0) >= targetWave) {
                    return@withLock
                }

                val (latestCur, ctx, snapshotExhausted, snapshotRetries) = withContext(mainDispatcher) {
                    val snapshot = mutableState.value
                    val postWave = snapshot.currentEntry?.waveNumber ?: snapshot.waveNumber
                    QuadSnapshot(
                        cur = snapshot,
                        ctx = buildSessionContext(snapshot, waveNumOverride = postWave),
                        exhausted = strictExhaustedTransitioned,
                        retries = strictTransientRetries,
                    )
                }

                val fetched = withContext(ioDispatcher) {
                    fetchNextOrPersonalFallback(
                        cur = latestCur,
                        ctx = ctx,
                        alreadyExhaustedTransitioned = snapshotExhausted,
                        currentTransientRetries = snapshotRetries,
                        remaining = 0,
                        threshold = 0,
                        force = true,
                    )
                }
                if (!isEpochValid(key)) return@withLock

                withContext(mainDispatcher) {
                    val latest = mutableState.value
                    if (!latest.active || !isEpochValid(key)) return@withContext
                    val alreadyNext = latest.currentIndex + 1
                    if (alreadyNext in latest.entries.indices) {
                        moveToIndex(alreadyNext)
                        return@withContext
                    }
                    if ((latest.entries.lastOrNull()?.waveNumber ?: 0) >= targetWave) {
                        return@withContext
                    }
                    if (fetched != null) {
                        applyFetchResultDeltaOnMain(fetched)
                    }
                    val wave = fetched?.wave
                    if (wave == null || wave.tracks.isEmpty()) {
                        mutableState.value = latest.copy(
                            shifting = false,
                            isPlaying = false,
                            phase = DjSessionPhase.PAUSED,
                            statusNotice = "Подходящие треки закончились · нажмите Play, чтобы продолжить",
                        )
                        return@withContext
                    }
                    val nextPhase = fetched.nextPhase
                    val transitionNotice = fetched.transitionNotice
                    recordWaveSessionMetadata(wave)
                    val title = if (nextPhase == DjSessionPhase.FREE_FLOW && latest.isStrictQuery) {
                        deriveSessionTitle("", wave)
                    } else {
                        deriveSessionTitle(latest.prompt, wave)
                    }
                    val appended = wave.tracks.mapIndexed { idx, track ->
                        AiDjQueueEntry(
                            track = track,
                            waveNumber = targetWave,
                            djLine = wave.djLine,
                            sessionTitle = title,
                            phase = nextPhase,
                            transitionNotice = if (idx == 0) transitionNotice else null,
                        )
                    }
                    val merged = latest.entries + appended
                    val nextIdx = latest.entries.size
                    val nextStrict = nextPhase == DjSessionPhase.STRICT_QUERY
                    mutableState.value = latest.copy(
                        shifting = false,
                        waveNumber = targetWave,
                        entries = merged,
                        lastDirective = wave.directive,
                        djLine = wave.djLine,
                        sessionTitle = title,
                        currentIndex = nextIdx,
                        phase = nextPhase,
                        isPlaying = true,
                        isStrictQuery = nextStrict,
                        statusNotice = transitionNotice,
                        modeAppliesAfterCurrentNote = if (!nextStrict) null else latest.modeAppliesAfterCurrentNote,
                    )
                    dispatchPlayAt(merged, nextIdx, title)
                    maybePrefetchNextWaveLocked(currentEpochKey(nextPhase, targetWave))
                }
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    if (key.epoch == sessionEpoch.get()) {
                        mutableState.value = mutableState.value.copy(shifting = false)
                    }
                }
            }
        }
    }

    private data class QuadSnapshot(
        val cur: AiDjSessionState,
        val ctx: AiDjSessionContext,
        val exhausted: Boolean,
        val retries: Int,
    )

    private data class NextWaveFetchResult(
        val wave: AiDjWave?,
        val nextPhase: DjSessionPhase,
        val transitionNotice: String?,
        val measuredLatencyMs: Long = 0L,
        val incrementTransientRetries: Boolean = false,
        val markStrictExhausted: Boolean = false,
    )

    private fun applyFetchResultDeltaOnMain(result: NextWaveFetchResult) {
        if (result.incrementTransientRetries) strictTransientRetries++
        if (result.markStrictExhausted) strictExhaustedTransitioned = true
        if (result.measuredLatencyMs > 0L) lastMeasuredLatencyMs = result.measuredLatencyMs
    }

    /**
     * Pure IO wave fetcher: reads only immutable [cur]/[ctx] snapshots and returns state deltas
     * to be applied on Main ONLY after [isEpochValid] is confirmed.
     */
    private suspend fun fetchNextOrPersonalFallback(
        cur: AiDjSessionState,
        ctx: AiDjSessionContext,
        alreadyExhaustedTransitioned: Boolean,
        currentTransientRetries: Int,
        remaining: Int,
        threshold: Int,
        force: Boolean,
    ): NextWaveFetchResult? {
        val targetWave = ctx.waveNumber + 1
        val isStrictActive = cur.isStrictQuery && !alreadyExhaustedTransitioned

        if (isStrictActive) {
            engine.prepareNextWave(
                session = ctx,
                remainingTracksInWave = remaining,
                force = force,
                waveSize = waveSize,
                prefetchThreshold = threshold,
            )
            val strictWave = engine.consumePrefetchedWave(expectedWaveNumber = targetWave)

            if (strictWave != null && strictWave.tracks.isNotEmpty()) {
                return NextWaveFetchResult(
                    wave = strictWave,
                    nextPhase = DjSessionPhase.STRICT_QUERY,
                    transitionNotice = null,
                    measuredLatencyMs = strictWave.latencyMs,
                )
            }

            val hadTransient = strictWave?.hadTransientError == true
            var incrementedRetries = false
            if (hadTransient && currentTransientRetries < MAX_TRANSIENT_RETRIES) {
                incrementedRetries = true
                // Bounded retry once before giving up on unreachable service
                val retryWave = engine.generateWave(
                    prompt = ctx.prompt,
                    islandRotationIndex = ctx.islandRotationIndex,
                    excludeTrackKeys = ctx.trackKeys(),
                    rejectedTrackKeys = ctx.rejectedTrackKeys,
                    waveSize = waveSize,
                    recordInAntiRepeat = false,
                    cursorState = ctx.cursorState,
                    characterMode = cur.characterMode,
                    lockedDirective = cur.lastDirective,
                    confirmedReleaseIds = ctx.confirmedReleaseIds,
                ).getOrNull()
                if (retryWave != null && retryWave.tracks.isNotEmpty()) {
                    return NextWaveFetchResult(
                        wave = retryWave,
                        nextPhase = DjSessionPhase.STRICT_QUERY,
                        transitionNotice = "Часть треков недоступна",
                        measuredLatencyMs = retryWave.latencyMs,
                        incrementTransientRetries = true,
                    )
                }
            }

            // Strict source exhausted (or remained unavailable after bounded retry) -> pre-prepare personal flow!
            val personalWave = engine.generateWave(
                prompt = "",
                islandRotationIndex = cur.islandRotationIndex,
                excludeTrackKeys = ctx.allSessionTrackKeys,
                rejectedTrackKeys = ctx.rejectedTrackKeys,
                waveSize = waveSize,
                recordInAntiRepeat = false,
                characterMode = cur.characterMode,
            ).getOrNull()
            val notice = if (hadTransient) {
                "Другие треки пока недоступны · дальше ваша волна"
            } else {
                "Дальше — музыка для вас"
            }
            return NextWaveFetchResult(
                wave = personalWave,
                nextPhase = DjSessionPhase.FREE_FLOW,
                transitionNotice = notice,
                measuredLatencyMs = personalWave?.latencyMs ?: 0L,
                incrementTransientRetries = incrementedRetries,
                markStrictExhausted = true,
            )
        }

        engine.prepareNextWave(
            session = ctx.copy(prompt = if (alreadyExhaustedTransitioned) "" else ctx.prompt),
            remainingTracksInWave = remaining,
            force = force,
            waveSize = waveSize,
            prefetchThreshold = threshold,
        )
        val wave = engine.consumePrefetchedWave(expectedWaveNumber = targetWave)
        if (wave != null && wave.tracks.isNotEmpty()) {
            return NextWaveFetchResult(
                wave = wave,
                nextPhase = DjSessionPhase.FREE_FLOW,
                transitionNotice = null,
                measuredLatencyMs = wave.latencyMs,
            )
        }

        // Non-strict vibe/theme prompt exhausted its candidates -> seamlessly continue with personal wave (`DJ.md` §4)!
        if (cur.prompt.isNotBlank() && !alreadyExhaustedTransitioned) {
            val personalWave = engine.generateWave(
                prompt = "",
                islandRotationIndex = cur.islandRotationIndex + 1,
                excludeTrackKeys = ctx.allSessionTrackKeys,
                rejectedTrackKeys = ctx.rejectedTrackKeys,
                waveSize = waveSize,
                recordInAntiRepeat = false,
                characterMode = cur.characterMode,
            ).getOrNull()
            return NextWaveFetchResult(
                wave = personalWave,
                nextPhase = DjSessionPhase.FREE_FLOW,
                transitionNotice = "Дальше — музыка для вас",
                measuredLatencyMs = personalWave?.latencyMs ?: 0L,
                markStrictExhausted = true,
            )
        }
        return null
    }

    private fun buildSessionContext(cur: AiDjSessionState, waveNumOverride: Int = cur.waveNumber): AiDjSessionContext =
        AiDjSessionContext(
            prompt = if (strictExhaustedTransitioned) "" else cur.prompt,
            lastDirective = if (strictExhaustedTransitioned) null else cur.lastDirective,
            lastWaveTracks = cur.entries.filter { it.waveNumber == waveNumOverride }.map { it.track }
                .ifEmpty { cur.tracks.takeLast(waveSize.coerceAtLeast(8)) },
            islandRotationIndex = cur.islandRotationIndex,
            waveNumber = waveNumOverride,
            allSessionTrackKeys = allSessionTrackKeys.toSet(),
            rejectedTrackKeys = sessionRejectedTrackKeys.toSet(),
            cursorState = sessionCursorState,
            characterMode = cur.characterMode,
            confirmedReleaseIds = sessionConfirmedReleases.toSet(),
        )

    private fun recordWaveSessionMetadata(wave: AiDjWave) {
        lastMeasuredLatencyMs = wave.latencyMs
        sessionCursorState = wave.cursorState
        sessionConfirmedReleases.addAll(wave.confirmedReleaseIds)
        sessionRejectedTrackKeys.addAll(wave.rejectedTrackKeys)
        for (t in wave.tracks) {
            if (t.id.isNotBlank()) allSessionTrackKeys += t.id
            if (t.uri.isNotBlank()) allSessionTrackKeys += t.uri
            val canonical = AntiRepeatHistory.canonicalTrackKey(t.artist, t.title)
            if (canonical.isNotBlank()) allSessionTrackKeys += canonical
        }
    }

    private fun clearSessionTracking() {
        allSessionTrackKeys.clear()
        sessionRejectedTrackKeys.clear()
        sessionCursorState = RetrievalCursorState()
        sessionConfirmedReleases.clear()
        strictExhaustedTransitioned = false
        strictTransientRetries = 0
        consecutiveFreeEarlySkips = 0
    }

    private fun currentEpochKey(phase: DjSessionPhase, waveNumber: Int): SessionEpochKey =
        SessionEpochKey(
            epoch = sessionEpoch.get(),
            profileId = profileIdProvider(),
            queryRevision = queryRevision.get(),
            phase = phase,
            waveNumber = waveNumber,
        )

    private fun isEpochValid(key: SessionEpochKey): Boolean =
        key.epoch == sessionEpoch.get() &&
            key.queryRevision == queryRevision.get() &&
            key.profileId == profileIdProvider()

    private fun loadOrBuildDailyIdeas(nowMs: Long, forceNextSet: Boolean): List<DjIdea> {
        val profileId = profileIdProvider()
        val dateKey = TimeBucket.localDateKey(nowMs, timeZone)
        val bucket = TimeBucket.current(nowMs, timeZone)
        val slot = bucket.dailyIdeaSlot()

        if (dailyIdeaDateKey != dateKey) {
            dailyIdeaDateKey = dateKey
            dailyIdeaSetIndex = 0
        }
        if (forceNextSet) {
            dailyIdeaSetIndex = (dailyIdeaSetIndex + 1) % MAX_DAILY_IDEA_SETS
        }
        val cacheKey = "$profileId|$dateKey|$slot|$dailyIdeaSetIndex"
        if (!forceNextSet && cachedIdeasKey == cacheKey && mutableState.value.personalIdeas.size == 2) {
            return mutableState.value.personalIdeas
        }

        val ideas = buildDailyIdeasPool(nowMs, slot + dailyIdeaSetIndex)
            .filterNot { engine.activeTasteMemory().isTopicDismissed(it.topicId) }
            .take(2)
        cachedIdeasKey = cacheKey
        return ideas
    }

    private fun buildDailyIdeasPool(nowMs: Long, seedOffset: Int): List<DjIdea> {
        val bucket = TimeBucket.current(nowMs, timeZone)
        val mem = engine.activeTasteMemory()
        val ctx = mem.buildPromptContext(timeBucket = bucket, islandRotationIndex = seedOffset, nowMs = nowMs)
        val expiresAt = nowMs + 8L * 60L * 60L * 1000L
        val covers = dailyOrbitalAlbumArts(nowMs)

        val tasteCandidates = ArrayList<DjIdea>()
        ctx.allIslands.forEachIndexed { idx, island ->
            val topArt = island.topArtists.firstOrNull().orEmpty()
            val subtitle = if (topArt.isNotBlank()) "В духе $topArt" else "По вашим прослушиваниям"
            val matchedCover = matchCoverForArtists(island.topArtists, covers)
            tasteCandidates += DjIdea(
                id = "taste_${island.id}_$idx",
                title = island.label,
                subtitle = subtitle,
                queryPrompt = if (topArt.isNotBlank()) "${island.label} в духе $topArt" else island.label,
                coverUri = matchedCover,
                isDiscovery = false,
                topicId = "topic_${island.id}",
                reason = "taste_island",
                expiresAtMs = expiresAt,
            )
        }

        val discoveryPool = listOf(
            DjIdea(
                id = "disc_focus_inst",
                title = "Электроника без вокала",
                subtitle = "Спокойный фокус · откройте новое",
                queryPrompt = "Спокойная электроника для работы без вокала",
                coverUri = "",
                isDiscovery = true,
                topicId = "topic_discovery_electronic_instrumental",
                reason = "discovery",
                expiresAtMs = expiresAt,
            ),
            DjIdea(
                id = "disc_night_synth",
                title = "Ночной синтвейв",
                subtitle = "Попробуйте новое звучание",
                queryPrompt = "Ночной синтвейв и электроника",
                coverUri = "",
                isDiscovery = true,
                topicId = "topic_discovery_synthwave",
                reason = "discovery",
                expiresAtMs = expiresAt,
            ),
            DjIdea(
                id = "disc_indie_groove",
                title = "Лёгкий инди и грув",
                subtitle = "Свежие имена и ритм",
                queryPrompt = "Лёгкий инди грув и альтернатива",
                coverUri = "",
                isDiscovery = true,
                topicId = "topic_discovery_indie_groove",
                reason = "discovery",
                expiresAtMs = expiresAt,
            ),
            DjIdea(
                id = "disc_acoustic_warm",
                title = "Тёплая акустика",
                subtitle = "Мягкий ритм без перегруза",
                queryPrompt = "Тёплая спокойная акустика и фортепиано",
                coverUri = "",
                isDiscovery = true,
                topicId = "topic_discovery_acoustic",
                reason = "discovery",
                expiresAtMs = expiresAt,
            ),
        )

        val generalPool = listOf(
            DjIdea(
                id = "gen_focus",
                title = "Спокойная электроника",
                subtitle = "Под работу и концентрацию",
                queryPrompt = "Спокойная электроника для работы",
                isDiscovery = false,
                topicId = "topic_general_focus",
                reason = "general_empty_profile",
                expiresAtMs = expiresAt,
            ),
            DjIdea(
                id = "gen_hits",
                title = "Свежий ритм дня",
                subtitle = "Подборка из доступного каталога",
                queryPrompt = bucket.fallbackQuery,
                isDiscovery = true,
                topicId = "topic_general_hits",
                reason = "general_empty_profile",
                expiresAtMs = expiresAt,
            ),
            DjIdea(
                id = "gen_drive",
                title = "Энергия и драйв",
                subtitle = "Динамичный темп",
                queryPrompt = "Драйв музыка",
                isDiscovery = true,
                topicId = "topic_general_drive",
                reason = "general_empty_profile",
                expiresAtMs = expiresAt,
            ),
        )

        val out = ArrayList<DjIdea>(6)
        val nonDismissedTaste = tasteCandidates.filterNot { mem.isTopicDismissed(it.topicId) }
        val nonDismissedDisc = discoveryPool.filterNot { mem.isTopicDismissed(it.topicId) }

        if (nonDismissedTaste.isNotEmpty()) {
            val tIdx = Math.floorMod(seedOffset, nonDismissedTaste.size)
            out += nonDismissedTaste[tIdx]
            if (nonDismissedDisc.isNotEmpty()) {
                val dIdx = Math.floorMod(seedOffset, nonDismissedDisc.size)
                out += nonDismissedDisc[dIdx]
            }
            out += nonDismissedTaste.filterIndexed { i, _ -> i != tIdx }
            out += nonDismissedDisc
        } else {
            val nonDismissedGen = generalPool.filterNot { mem.isTopicDismissed(it.topicId) }
            val rotated = if (nonDismissedGen.isNotEmpty()) {
                val shift = Math.floorMod(seedOffset, nonDismissedGen.size)
                nonDismissedGen.drop(shift) + nonDismissedGen.take(shift)
            } else {
                emptyList()
            }
            out += rotated
            out += nonDismissedDisc
        }
        return out.distinctBy { it.topicId }
    }

    private fun noMatchMessageFor(prompt: String, directive: DjDirective?): String {
        val scope = directive?.constraints?.ostScope ?: PromptConstraintParser.parse(prompt).ostScope
        return when (scope) {
            OstScope.OFFICIAL_SCORE -> "Не нашёл этот саундтрек"
            OstScope.OPENINGS_ENDINGS -> "Не нашёл официальные опенинги и эндинги"
            else -> "ИИ DJ не нашёл подходящих треков"
        }
    }

    private fun deriveSessionTitle(prompt: String, wave: AiDjWave?): String {
        val clean = prompt.trim()
        if (clean.isNotEmpty()) {
            return if (clean.length <= 36) clean else clean.take(35).trimEnd() + "…"
        }
        wave?.island?.label?.takeIf { it.isNotBlank() }?.let { return it }
        return "${TimeBucket.current(clock(), timeZone).ruLabel} · Поток"
    }

    private fun normalizeAlbumKey(title: String, artist: String, fallbackKey: String): String {
        val normTitle = TrackMatcher.normalizeTitle(title)
        val normArtist = TrackMatcher.normalizeArtists(artist).firstOrNull().orEmpty()
        return if (normTitle.isNotBlank() || normArtist.isNotBlank()) {
            "$normArtist|$normTitle"
        } else {
            fallbackKey.trim().lowercase(Locale.ROOT)
        }
    }

    private fun <T> deterministicShuffle(items: List<T>, seedKey: String): List<T> {
        if (items.size <= 1) return items
        val md = MessageDigest.getInstance("SHA-256")
        return items.sortedBy { item ->
            val digest = md.digest("$seedKey|$item".toByteArray(Charsets.UTF_8))
            digest.take(8).fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFFL) }
        }
    }

    companion object {
        private const val STARTUP_TAG = "AiDjStartup"
        const val SLOW_START_THRESHOLD_MS = 8_000L
        internal fun matchCoverForArtists(
            artists: List<String>,
            covers: List<OrbitalAlbumArt>,
        ): String {
            if (artists.isEmpty() || covers.isEmpty()) return ""
            val needles = artists.mapNotNull { it.trim().takeIf(String::isNotBlank) }
            for (artistName in needles) {
                val foldedNeedle = TrackMatcher.fold(artistName)
                if (foldedNeedle.isBlank()) continue
                val exactOrContains = covers.firstOrNull { art ->
                    val foldedArtist = TrackMatcher.fold(art.artist)
                    foldedArtist.contains(foldedNeedle) || foldedNeedle.contains(foldedArtist)
                }
                if (exactOrContains != null && exactOrContains.coverUri.isNotBlank()) {
                    return exactOrContains.coverUri
                }
            }
            return ""
        }

        private const val MAX_HISTORY_TAIL = 6
        private const val MAX_TRANSIENT_RETRIES = 1
        private const val MAX_DAILY_IDEA_SETS = 3
        private const val SEVEN_DAYS_MS = 7L * 24L * 60L * 60L * 1000L

        internal fun defaultLikedAlbums(): List<OrbitalAlbumArt> {
            val out = LinkedHashMap<String, OrbitalAlbumArt>()
            fun add(albumKey: String, title: String, artist: String, coverUri: String) {
                val cleanTitle = title.trim()
                val cleanCover = coverUri.trim()
                if (cleanTitle.isBlank() || cleanCover.isBlank()) return
                val normTitle = TrackMatcher.normalizeTitle(cleanTitle)
                val normArtist = TrackMatcher.normalizeArtists(artist).firstOrNull().orEmpty()
                val key = if (normTitle.isNotBlank() || normArtist.isNotBlank()) {
                    "$normArtist|$normTitle"
                } else {
                    albumKey.trim().lowercase(Locale.ROOT)
                }
                if (key.isBlank() || key in out) return
                out[key] = OrbitalAlbumArt(
                    albumKey = albumKey.ifBlank { key },
                    title = cleanTitle,
                    artist = artist.trim(),
                    coverUri = cleanCover,
                    reason = "Из любимых",
                )
            }

            runCatching {
                Api.HomeCache.albums.orEmpty().forEach { a ->
                    add(a.spotifyId, a.name, a.artists, a.coverUri)
                }
                (Api.HomeCache.libraryRoot.orEmpty() + Api.HomeCache.library.orEmpty())
                    .filter { !it.isPlaylist && !it.isFolder }
                    .forEach { e ->
                        add(e.spotifyId.ifBlank { e.uri }, e.name, e.artists.ifBlank { e.subtitle }, e.coverUri)
                    }
            }

            runCatching {
                val home = DualHomeRepository.homeState.value
                val cards = home.ytmListenAgain +
                    home.ytmShelf +
                    home.ytmShelves.flatMap { it.cards } +
                    home.spotifyShelf +
                    home.spotifySections.flatMap { it.cards }
                cards.filter { it.kind == MediaKind.ALBUM }.forEach { c ->
                    add(c.uri.ifBlank { c.id }, c.title, c.artist.ifBlank { c.subtitle }, c.coverUri)
                }
            }

            runCatching {
                Api.LikedCache.tracks.orEmpty().forEach { t ->
                    add("", t.album, t.singer, t.coverUri)
                }
            }

            return out.values.toList()
        }

        internal fun defaultAlbumListeningStats(nowMs: Long = System.currentTimeMillis()): List<AlbumListeningStat> {
            val cutoff = nowMs - SEVEN_DAYS_MS
            return runCatching {
                val all = ListenHistory.all()
                all.asSequence()
                    .filter { it.atMs >= cutoff && it.playedMs > 0L && it.album.isNotBlank() }
                    .map { l ->
                        AlbumListeningStat(
                            albumKey = "${l.artist.substringBefore(',').trim()}|${l.album.trim()}".lowercase(Locale.ROOT),
                            title = l.album,
                            artist = l.artist,
                            coverUri = l.cover,
                            playedMs7d = l.playedMs,
                            trackId = l.key,
                        )
                    }
                    .toList()
            }.getOrDefault(emptyList())
        }
    }
}

/**
 * Android playback bridge wiring [AiDjSessionController] into [SongPlayer], [LocalPlayer],
 * [PlayerSheet], and [Graph.currentSongState].
 */
internal object AndroidAiDjPlaybackBridge : AiDjPlaybackBridge {

    override fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String) {
        val entry = entries.getOrNull(index) ?: return
        val track = entry.track

        if (track.service == ServiceSource.YTM) {
            val ytmSlice = listOf(track) + computeUpcomingYtmSlice(entries, index)
            val localTracks = ytmSlice.map(::toLocalYtmTrack)
            if (localTracks.isEmpty()) return

            Graph.currentSongState.updateSongState(
                coverUri = track.coverUri,
                title = track.title,
                singer = track.artist,
                playingState = true,
                songId = -(track.id.hashCode().absoluteValue.coerceAtLeast(1)),
                songIndex = 0,
                album = track.album,
            )
            LocalPlayer.play(
                list = localTracks,
                index = 0,
                shuffle = false,
                context = sessionTitle,
                contextUri = AiDjSessionManager.AI_DJ_CONTEXT_URI,
            )
            return
        }

        val songModel = track.toSongsModel()
        val playKey = track.playUrl.ifBlank { "spotify:track:${track.id}" }
        SongPlayer.playSong(
            song = playKey,
            alone = true,
            songs = listOf(songModel),
            fromAiDj = true,
        )
    }

    override fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String) {
        SongPlayer.updateAiDjQueue(entries, currentIndex)
        val cur = entries.getOrNull(currentIndex)
        if (cur?.track?.service == ServiceSource.YTM &&
            LocalPlayer.active.value &&
            LocalPlayer.contextUri == AiDjSessionManager.AI_DJ_CONTEXT_URI
        ) {
            val upcomingLocal = computeUpcomingYtmSlice(entries, currentIndex).map(::toLocalYtmTrack)
            LocalPlayer.syncAiDjUpcoming(upcomingLocal, sessionTitle)
        }
        val djSongs = entries.map { it.track.toSongsModel() }
        if (djSongs.isNotEmpty() && currentIndex in djSongs.indices) {
            com.music.spotui.di.OfflineSwitchController.updateActiveRunQueue(djSongs, currentIndex)
        }
    }

    override fun openPlayerUi() {
        PlayerSheet.show()
    }

    override fun setPlaying(playing: Boolean) {
        runCatching {
            if (LocalPlayer.active.value) {
                if (playing) LocalPlayer.resume() else LocalPlayer.pause()
            } else {
                if (playing) SongPlayer.play(by = "ai_dj") else SongPlayer.pause(by = "ai_dj")
            }
        }
    }

    override fun stopPlayback() {
        runCatching {
            if (LocalPlayer.active.value) LocalPlayer.pause()
            else SongPlayer.pause(by = "ai_dj")
        }
    }

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    override fun showMessage(message: String) {
        if (message.isBlank()) return
        val show = {
            runCatching { Toast.makeText(Graph.app, message, Toast.LENGTH_SHORT).show() }
            Unit
        }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else mainHandler.post(show)
    }

    internal fun DualTrackItem.toSongsModel(): SongsModel {
        val isYtm = service == ServiceSource.YTM
        val modelId = if (isYtm) {
            -(id.hashCode().absoluteValue.coerceAtLeast(1))
        } else {
            uri.hashCode() and 0x7fffffff
        }
        val resolvedCover = if (isYtm) app.myspoti.api.resolveYtmCoverUri(coverUri, "ytmusic:track:$id") else coverUri
        return SongsModel(
            id = modelId,
            title = title,
            album = album,
            singer = artist,
            coverUri = resolvedCover,
            url = if (isYtm) "ytmusic:track:$id" else playUrl.ifBlank { "spotify:track:$id" },
            spotifyTrackId = if (isYtm) "" else id,
            explicit = explicit,
            durationMs = durationMs.toInt(),
        )
    }

    private fun toLocalYtmTrack(item: DualTrackItem): LocalTrack {
        val videoId = item.id.removePrefix("ytmusic:track:").substringBefore('|').trim()
        val offlineKey = "$YTM_PREFIX$videoId"
        val downloaded = OfflineStore.tracks[offlineKey]?.takeIf { OfflineStore.audioFile(it).isFile }
        val resolvedCover = app.myspoti.api.resolveYtmCoverUri(item.coverUri, "ytmusic:track:$videoId")
        val uri = downloaded?.let { Uri.fromFile(OfflineStore.audioFile(it)) } ?: YtmAudioResolver.uri(
            videoId = videoId,
            title = item.title,
            artist = item.artist,
            album = item.album,
            durationMs = item.durationMs,
            cover = resolvedCover,
        )
        val artUri = downloaded?.let { OfflineStore.coverFile(it)?.let(Uri::fromFile) } ?: Uri.parse(resolvedCover)
        return LocalTrack(
            id = OfflineStore.localIdOf(offlineKey),
            uri = uri,
            title = item.title,
            artist = item.artist.ifBlank { "YouTube Music" },
            album = item.album,
            durationMs = item.durationMs,
            artUri = artUri,
            trackNo = 0,
        )
    }
}

/**
 * Process-wide AI DJ live session manager used across Home, AiDjScreen, Player, Queue, [SongPlayer], and [LocalPlayer].
 */
object AiDjSessionManager {
    const val AI_DJ_CONTEXT_URI = "orpheus:aidj:live"
    const val AI_DJ_PROVIDER = "aidj"

    private val controller by lazy {
        AiDjSessionController(
            engine = AiDjEngine.shared,
            configProvider = { AiConfigStore.current() },
            playbackBridge = AndroidAiDjPlaybackBridge,
            profileIdProvider = { runCatching { ListenHistory.currentProfileId() }.getOrDefault("default") },
            likedAlbumsProvider = { AiDjSessionController.defaultLikedAlbums() },
            hiddenTrackIdsProvider = { runCatching { HiddenSongs.songs.map { it.id }.toSet() }.getOrDefault(emptySet()) },
        )
    }

    val state: StateFlow<AiDjSessionState> get() = controller.state
    val isSwitchingTrack: Boolean get() = controller.isSwitchingTrack

    fun isActiveSession(): Boolean = controller.isActiveSession()

    fun hasUpcomingTrack(): Boolean = controller.hasUpcomingTrack()

    fun hasNextSpotifyTrack(): Boolean {
        val cur = state.value
        if (!cur.active) return false
        return cur.entries.getOrNull(cur.currentIndex + 1)?.track?.service == ServiceSource.SPOTIFY
    }

    fun openDjViewOnly() = controller.openDjViewOnly()

    fun setCharacterMode(mode: DjCharacterMode) = controller.setCharacterMode(mode)

    fun togglePlayPause() = controller.togglePlayPause()

    fun setPlaybackPlaying(playing: Boolean) = controller.setPlaybackPlaying(playing)

    suspend fun switchToPersonalFlow(): Result<AiDjWave> = controller.switchToPersonalFlow()

    fun launchSwitchToPersonalFlow() = controller.launchSwitchToPersonalFlow()

    suspend fun submitPrompt(prompt: String): Result<AiDjWave> = controller.submitPrompt(prompt)

    fun launchSubmitPrompt(prompt: String) = controller.launchSubmitPrompt(prompt)

    suspend fun startIdea(idea: DjIdea): Result<AiDjWave> = controller.startIdea(idea)

    fun launchStartIdea(idea: DjIdea) = controller.launchStartIdea(idea)

    fun cancelStart() = controller.cancelStart()

    fun retryStart() = controller.retryStart()

    fun refreshIdeas() = controller.refreshIdeas()

    fun dismissIdea(ideaId: String) = controller.dismissIdea(ideaId)

    fun resetSession() = controller.resetSession()

    fun dailyOrbitalAlbumArts(nowMs: Long = System.currentTimeMillis()): List<OrbitalAlbumArt> =
        controller.dailyOrbitalAlbumArts(nowMs)

    fun onProfileChanged(newProfileId: String) = controller.onProfileChanged(newProfileId)

    fun onEarlyManualSkip() = controller.onEarlyManualSkip()

    fun resetEarlySkipStreak() = controller.resetEarlySkipStreak()

    suspend fun startPromptSession(prompt: String): Result<AiDjWave> =
        controller.startPromptSession(prompt)

    suspend fun startOpenFlowSession(): Result<AiDjWave> =
        controller.startOpenFlowSession()

    suspend fun shiftWave(): Result<AiDjWave> =
        controller.shiftWave()

    suspend fun redirectSession(newPrompt: String): Result<AiDjWave> =
        controller.redirectSession(newPrompt)

    fun launchShiftWave() = controller.launchShiftWave()

    fun launchRedirect(newPrompt: String) = controller.launchRedirect(newPrompt)

    fun playNext() = controller.playNext()

    fun playPrevious() = controller.playPrevious()

    fun skipToUid(uid: String): Boolean = controller.skipToUid(uid)

    fun startStaticMixSession(title: String, tracks: List<DualTrackItem>): Boolean =
        controller.startStaticMixSession(title, tracks)

    fun enqueueTrack(track: DualTrackItem, next: Boolean): Boolean =
        controller.enqueueTrack(track, next)

    fun removeByUidWithUndo(uid: String): AiDjSessionController.RemovedEntry? =
        controller.removeByUidWithUndo(uid)

    fun restoreEntry(removed: AiDjSessionController.RemovedEntry): Boolean =
        controller.restoreEntry(removed)

    fun removeByUid(uid: String): Boolean = controller.removeByUid(uid)

    fun reorderByUid(fromUid: String, targetUid: String, after: Boolean): Boolean =
        controller.reorderByUid(fromUid, targetUid, after)

    fun clearUpcoming() = controller.clearUpcoming()

    fun onLocalAutoAdvanced(trackIdOrVideoId: String): Boolean =
        controller.onLocalAutoAdvanced(trackIdOrVideoId)

    fun onLocalSliceEnded(): Boolean = controller.onLocalSliceEnded()

    fun onSpotifyTrackEnded(trackId: String): Boolean = controller.onSpotifyTrackEnded(trackId)

    fun onPlaybackOutputConfirmed(trackId: String, service: ServiceSource): Boolean =
        controller.onPlaybackOutputConfirmed(trackId, service)

    fun onPlaybackStartFailed(trackId: String, service: ServiceSource) =
        controller.onPlaybackStartFailed(trackId, service)

    fun lastStartupTiming(): StartupAudioTiming? = controller.lastStartupTiming()

    fun deactivate() = controller.deactivate()
}
