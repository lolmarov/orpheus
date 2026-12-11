package com.music.spotui.ai

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.repository.DualTrackItem
import com.music.spotui.data.repository.ServiceSource
import com.music.spotui.di.Graph
import com.music.spotui.di.LocalPlayer
import com.music.spotui.di.SongPlayer
import com.music.spotui.di.YtmAudioResolver
import com.music.spotui.ui.navigation.PlayerSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.absoluteValue

data class AiDjQueueEntry(
    val track: DualTrackItem,
    val waveNumber: Int,
    val djLine: String,
    val sessionTitle: String,
    val uid: String = "aidj-${UUID.randomUUID().toString().take(8)}",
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
) {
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
}

/**
 * Abstraction bridging [AiDjSessionController] with the platform audio players and UI.
 */
interface AiDjPlaybackBridge {
    fun playTrackAt(entries: List<AiDjQueueEntry>, index: Int, sessionTitle: String)
    fun syncQueue(entries: List<AiDjQueueEntry>, currentIndex: Int, sessionTitle: String)
    fun openPlayerUi()
    fun showMessage(message: String)
}

/**
 * Stateful live-session controller for Orpheus AI DJ 2.0.
 *
 * Manages an ephemeral mixed Spotify + YouTube Music queue (no static playlists created),
 * seamless background wave prefetching 2 tracks ahead, `↻ Новая волна` island rotation,
 * and inline `Направить ИИ…` redirection.
 */
class AiDjSessionController(
    private val engine: AiDjEngine = AiDjEngine.shared,
    private val configProvider: () -> AiConfig = { AiConfigStore.current() },
    private val playbackBridge: AiDjPlaybackBridge,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val waveSize: Int = WaveScorer.DEFAULT_WAVE_SIZE,
) {
    private val mutableState = MutableStateFlow(AiDjSessionState())
    val state: StateFlow<AiDjSessionState> = mutableState.asStateFlow()

    private val opMutex = Mutex()
    private var activeOperationJob: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchTargetWave: Int = -1
    private var sessionEpoch: Long = 0L

    @Volatile
    var isSwitchingTrack: Boolean = false
        private set

    fun isActiveSession(): Boolean = mutableState.value.active

    fun hasUpcomingTrack(): Boolean {
        val cur = mutableState.value
        if (!cur.active) return false
        return cur.currentIndex + 1 in cur.entries.indices || (!cur.isStaticMix && !cur.shifting)
    }

    fun startStaticMixSession(title: String, tracks: List<DualTrackItem>): Boolean {
        if (tracks.isEmpty()) return false
        val epoch = ++sessionEpoch
        activeOperationJob?.cancel()
        activeOperationJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        val entries = tracks.map { track ->
            AiDjQueueEntry(
                track = track,
                waveNumber = 1,
                djLine = "",
                sessionTitle = title,
            )
        }
        if (epoch != sessionEpoch) return false
        mutableState.value = AiDjSessionState(
            active = true,
            isStaticMix = true,
            loading = false,
            shifting = false,
            sessionTitle = title,
            waveNumber = 1,
            currentIndex = 0,
            entries = entries,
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
        )
        val updated = cur.entries.toMutableList().apply { add(insertAt, entry) }
        mutableState.value = cur.copy(entries = updated)
        playbackBridge.syncQueue(updated, cur.currentIndex, cur.sessionTitle)
        return true
    }

    suspend fun startOpenFlowSession(): Result<AiDjWave> = startPromptSession("")

    suspend fun startPromptSession(prompt: String): Result<AiDjWave> {
        val cleanPrompt = prompt.trim()
        val config = configProvider()
        if (!config.isConfigured) {
            return Result.failure(AiNotConfiguredException())
        }

        val epoch = ++sessionEpoch
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        val providerLabel = config.provider.displayName.uppercase()
        val pendingTitle = deriveSessionTitle(cleanPrompt, wave = null)

        return opMutex.withLock {
            withContext(mainDispatcher) {
                mutableState.value = mutableState.value.copy(
                    loading = true,
                    shifting = false,
                    prompt = cleanPrompt,
                    providerLabel = providerLabel,
                    sessionTitle = pendingTitle,
                    lastError = null,
                )
            }

            val res = withContext(ioDispatcher) {
                engine.startWave(prompt = cleanPrompt, waveSize = waveSize)
            }

            if (epoch != sessionEpoch) {
                return@withLock Result.failure(CancellationException("Session superseded"))
            }

            val wave = res.getOrNull()
            if (wave == null || wave.tracks.isEmpty()) {
                val msg = res.exceptionOrNull()?.message ?: "ИИ DJ не нашёл подходящих треков"
                withContext(mainDispatcher) {
                    mutableState.value = mutableState.value.copy(
                        loading = false,
                        shifting = false,
                        lastError = msg,
                    )
                    playbackBridge.showMessage(msg)
                }
                return@withLock res.takeIf { it.isFailure } ?: Result.failure(IllegalStateException(msg))
            }

            val title = deriveSessionTitle(cleanPrompt, wave)
            val entries = wave.tracks.map { track ->
                AiDjQueueEntry(
                    track = track,
                    waveNumber = 1,
                    djLine = wave.djLine,
                    sessionTitle = title,
                )
            }

            withContext(mainDispatcher) {
                mutableState.value = AiDjSessionState(
                    active = true,
                    loading = false,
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
                )
                dispatchPlayAt(entries, 0, title)
                playbackBridge.openPlayerUi()
                maybePrefetchNextWaveLocked(epoch)
            }
            Result.success(wave)
        }
    }

    suspend fun shiftWave(): Result<AiDjWave> {
        val cur = mutableState.value
        if (!cur.active) return startOpenFlowSession()
        val config = configProvider()
        if (!config.isConfigured) return Result.failure(AiNotConfiguredException())

        val epoch = sessionEpoch
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        return opMutex.withLock {
            val snapshot = mutableState.value
            if (!snapshot.active || epoch != sessionEpoch) {
                return@withLock Result.failure(CancellationException("Session ended"))
            }

            withContext(mainDispatcher) {
                mutableState.value = snapshot.copy(shifting = true, lastError = null)
            }
            try {
                val ctx = AiDjSessionContext(
                    prompt = snapshot.prompt,
                    lastDirective = snapshot.lastDirective,
                    lastWaveTracks = snapshot.tracks.takeLast(waveSize.coerceAtLeast(8)),
                    islandRotationIndex = snapshot.islandRotationIndex,
                    waveNumber = snapshot.waveNumber,
                )

                val res = withContext(ioDispatcher) {
                    engine.shiftWave(ctx, waveSize = waveSize)
                }

                if (epoch != sessionEpoch) {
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

                val nextWaveNum = snapshot.waveNumber + 1
                val nextIslandIdx = snapshot.islandRotationIndex + 1
                val title = deriveSessionTitle(snapshot.prompt, wave)
                val newEntries = wave.tracks.map { track ->
                    AiDjQueueEntry(
                        track = track,
                        waveNumber = nextWaveNum,
                        djLine = wave.djLine,
                        sessionTitle = title,
                    )
                }

                val historyPrefix = if (snapshot.currentIndex >= 0) {
                    snapshot.entries.take(snapshot.currentIndex + 1).takeLast(MAX_HISTORY_TAIL)
                } else {
                    emptyList()
                }
                val merged = historyPrefix + newEntries
                val targetIdx = historyPrefix.size

                withContext(mainDispatcher) {
                    mutableState.value = mutableState.value.copy(
                        active = true,
                        loading = false,
                        shifting = false,
                        providerLabel = config.provider.displayName.uppercase(),
                        sessionTitle = title,
                        djLine = wave.djLine,
                        waveNumber = nextWaveNum,
                        islandRotationIndex = nextIslandIdx,
                        currentIndex = targetIdx,
                        entries = merged,
                        lastDirective = wave.directive,
                        lastError = null,
                    )
                    dispatchPlayAt(merged, targetIdx, title)
                    playbackBridge.showMessage("ИИ DJ переключил волну")
                    maybePrefetchNextWaveLocked(epoch)
                }
                Result.success(wave)
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    if (epoch == sessionEpoch) {
                        mutableState.value = mutableState.value.copy(shifting = false)
                    }
                }
            }
        }
    }

    suspend fun redirectSession(newPrompt: String): Result<AiDjWave> {
        val cleanPrompt = newPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            return mutableState.value.currentEntry?.let {
                Result.failure(IllegalArgumentException("Пустой запрос"))
            } ?: startOpenFlowSession()
        }

        val cur = mutableState.value
        if (!cur.active) return startPromptSession(cleanPrompt)
        val config = configProvider()
        if (!config.isConfigured) return Result.failure(AiNotConfiguredException())

        val epoch = sessionEpoch
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1

        return opMutex.withLock {
            val snapshot = mutableState.value
            if (!snapshot.active || epoch != sessionEpoch) {
                return@withLock Result.failure(CancellationException("Session ended"))
            }

            withContext(mainDispatcher) {
                mutableState.value = snapshot.copy(shifting = true, lastError = null)
            }
            try {
                val res = withContext(ioDispatcher) {
                    engine.startWave(prompt = cleanPrompt, waveSize = waveSize)
                }

                if (epoch != sessionEpoch) {
                    return@withLock Result.failure(CancellationException("Session superseded"))
                }

                val wave = res.getOrNull()
                if (wave == null || wave.tracks.isEmpty()) {
                    val msg = res.exceptionOrNull()?.message ?: "Не удалось перестроить поток"
                    withContext(mainDispatcher) {
                        mutableState.value = mutableState.value.copy(shifting = false, lastError = msg)
                        playbackBridge.showMessage(msg)
                    }
                    return@withLock res.takeIf { it.isFailure } ?: Result.failure(IllegalStateException(msg))
                }

                val nextWaveNum = snapshot.waveNumber + 1
                val title = deriveSessionTitle(cleanPrompt, wave)
                val newEntries = wave.tracks.map { track ->
                    AiDjQueueEntry(
                        track = track,
                        waveNumber = nextWaveNum,
                        djLine = wave.djLine,
                        sessionTitle = title,
                    )
                }

                val historyPrefix = if (snapshot.currentIndex >= 0) {
                    snapshot.entries.take(snapshot.currentIndex + 1).takeLast(MAX_HISTORY_TAIL)
                } else {
                    emptyList()
                }
                val merged = historyPrefix + newEntries
                val targetIdx = historyPrefix.size

                withContext(mainDispatcher) {
                    mutableState.value = mutableState.value.copy(
                        active = true,
                        loading = false,
                        shifting = false,
                        prompt = cleanPrompt,
                        providerLabel = config.provider.displayName.uppercase(),
                        sessionTitle = title,
                        djLine = wave.djLine,
                        waveNumber = nextWaveNum,
                        islandRotationIndex = 0,
                        currentIndex = targetIdx,
                        entries = merged,
                        lastDirective = wave.directive,
                        lastError = null,
                    )
                    dispatchPlayAt(merged, targetIdx, title)
                    playbackBridge.showMessage("ИИ DJ перестроил поток (Spotify + YT Music)")
                    maybePrefetchNextWaveLocked(epoch)
                }
                Result.success(wave)
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    if (epoch == sessionEpoch) {
                        mutableState.value = mutableState.value.copy(shifting = false)
                    }
                }
            }
        }
    }

    fun launchStartPrompt(prompt: String, onFinished: (Result<AiDjWave>) -> Unit = {}) {
        activeOperationJob?.cancel()
        activeOperationJob = scope.launch {
            val res = startPromptSession(prompt)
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
        // User or playback reached the end before prefetch finished: force fetch next wave now.
        if (!cur.shifting && !cur.loading) {
            val epoch = sessionEpoch
            activeOperationJob?.cancel()
            activeOperationJob = scope.launch {
                ensureAndAdvanceAtEnd(epoch)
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
        maybePrefetchNextWaveLocked(sessionEpoch)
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
        maybePrefetchNextWaveLocked(sessionEpoch)
    }

    fun onLocalAutoAdvanced(videoIdOrSpotifyId: String): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack || videoIdOrSpotifyId.isBlank()) return false
        val currentEntry = cur.currentEntry
        if (currentEntry != null && currentEntry.track.id == videoIdOrSpotifyId) return false
        val nextIdx = (cur.currentIndex + 1 until cur.entries.size).firstOrNull {
            cur.entries[it].track.id == videoIdOrSpotifyId
        } ?: return false
        val target = cur.entries[nextIdx]
        mutableState.value = cur.copy(
            currentIndex = nextIdx,
            djLine = target.djLine,
            sessionTitle = target.sessionTitle,
        )
        playbackBridge.syncQueue(cur.entries, nextIdx, target.sessionTitle)
        maybePrefetchNextWaveLocked(sessionEpoch)
        return true
    }

    fun onLocalSliceEnded(): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack) return false
        playNext()
        return true
    }

    fun onSpotifyTrackEnded(trackId: String): Boolean {
        val cur = mutableState.value
        if (!cur.active || isSwitchingTrack) return false
        val curTrack = cur.currentTrack ?: return false
        if (curTrack.service != ServiceSource.SPOTIFY) return false
        if (trackId.isNotBlank() && curTrack.id != trackId) return false
        playNext()
        return true
    }

    fun deactivate() {
        if (!mutableState.value.active && !mutableState.value.loading) return
        sessionEpoch++
        activeOperationJob?.cancel()
        activeOperationJob = null
        prefetchJob?.cancel()
        prefetchJob = null
        prefetchTargetWave = -1
        engine.invalidatePrefetch()
        mutableState.value = AiDjSessionState()
    }

    private fun moveToIndex(index: Int) {
        val cur = mutableState.value
        if (!cur.active || index !in cur.entries.indices) return
        val target = cur.entries[index]
        mutableState.value = cur.copy(
            currentIndex = index,
            djLine = target.djLine,
            sessionTitle = target.sessionTitle,
        )
        dispatchPlayAt(cur.entries, index, target.sessionTitle)
        maybePrefetchNextWaveLocked(sessionEpoch)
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

    private fun maybePrefetchNextWaveLocked(epoch: Long) {
        val cur = mutableState.value
        if (!cur.active || cur.isStaticMix || cur.loading || cur.shifting) return
        val curEntry = cur.currentEntry ?: return
        val curWave = curEntry.waveNumber
        val latestWave = cur.entries.lastOrNull()?.waveNumber ?: curWave
        if (latestWave > curWave) return

        val remaining = cur.remainingInCurrentWave
        if (remaining > AiDjEngine.PREFETCH_THRESHOLD_TRACKS) return

        val targetWave = curWave + 1
        if (prefetchTargetWave == targetWave && prefetchJob?.isActive == true) return

        prefetchTargetWave = targetWave
        val ctx = AiDjSessionContext(
            prompt = cur.prompt,
            lastDirective = cur.lastDirective,
            lastWaveTracks = cur.entries.filter { it.waveNumber == curWave }.map { it.track },
            islandRotationIndex = cur.islandRotationIndex,
            waveNumber = curWave,
        )

        prefetchJob = scope.launch {
            val result = withContext(ioDispatcher) {
                engine.prepareNextWave(ctx, remainingTracksInWave = remaining, waveSize = waveSize)
            } ?: return@launch

            if (epoch != sessionEpoch) return@launch

            val wave = engine.consumePrefetchedWave(expectedWaveNumber = targetWave)
                ?: result.getOrNull()?.also {
                    TasteMemoryStoreSafe.recordEmittedIfPossible(it.tracks)
                }
                ?: return@launch
            if (wave.tracks.isEmpty()) return@launch

            withContext(mainDispatcher) {
                val latest = mutableState.value
                if (!latest.active || epoch != sessionEpoch) return@withContext
                if ((latest.entries.lastOrNull()?.waveNumber ?: 0) >= targetWave) return@withContext

                val nextIslandIdx = if (latest.lastDirective?.intentMode == DjIntentMode.OPEN_FLOW) {
                    latest.islandRotationIndex + 1
                } else {
                    latest.islandRotationIndex
                }
                val title = deriveSessionTitle(latest.prompt, wave)
                val existingKeys = latest.entries.drop(latest.currentIndex.coerceAtLeast(0))
                    .map { it.track.uri }
                    .toSet()
                val appended = wave.tracks
                    .filter { it.uri !in existingKeys }
                    .ifEmpty { wave.tracks }
                    .map { track ->
                        AiDjQueueEntry(
                            track = track,
                            waveNumber = targetWave,
                            djLine = wave.djLine,
                            sessionTitle = title,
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

    private suspend fun ensureAndAdvanceAtEnd(epoch: Long) {
        opMutex.withLock {
            val cur = mutableState.value
            if (!cur.active || cur.isStaticMix || epoch != sessionEpoch) return@withLock
            val nextExisting = cur.currentIndex + 1
            if (nextExisting in cur.entries.indices) {
                withContext(mainDispatcher) {
                    if (epoch == sessionEpoch && mutableState.value.active) {
                        moveToIndex(nextExisting)
                    }
                }
                return@withLock
            }
            val curWave = cur.currentEntry?.waveNumber ?: cur.waveNumber
            val targetWave = curWave + 1

            withContext(mainDispatcher) {
                if (epoch == sessionEpoch) {
                    mutableState.value = mutableState.value.copy(shifting = true)
                }
            }
            try {
                val ctx = AiDjSessionContext(
                    prompt = cur.prompt,
                    lastDirective = cur.lastDirective,
                    lastWaveTracks = cur.tracks.takeLast(waveSize.coerceAtLeast(8)),
                    islandRotationIndex = cur.islandRotationIndex,
                    waveNumber = curWave,
                )

                val res = withContext(ioDispatcher) {
                    engine.prepareNextWave(ctx, remainingTracksInWave = 0, force = true, waveSize = waveSize)
                }

                if (epoch != sessionEpoch) return@withLock
                val wave = engine.consumePrefetchedWave(expectedWaveNumber = targetWave)
                    ?: res?.getOrNull()

                withContext(mainDispatcher) {
                    val latest = mutableState.value
                    if (!latest.active || epoch != sessionEpoch) return@withContext
                    if (wave == null || wave.tracks.isEmpty()) {
                        mutableState.value = latest.copy(shifting = false)
                        playbackBridge.showMessage("Не удалось загрузить следующую волну")
                        return@withContext
                    }
                    val title = deriveSessionTitle(latest.prompt, wave)
                    val appended = wave.tracks.map { track ->
                        AiDjQueueEntry(
                            track = track,
                            waveNumber = targetWave,
                            djLine = wave.djLine,
                            sessionTitle = title,
                        )
                    }
                    val merged = latest.entries + appended
                    val nextIdx = latest.entries.size
                    mutableState.value = latest.copy(
                        shifting = false,
                        waveNumber = targetWave,
                        entries = merged,
                        lastDirective = wave.directive,
                        djLine = wave.djLine,
                        sessionTitle = title,
                        currentIndex = nextIdx,
                    )
                    dispatchPlayAt(merged, nextIdx, title)
                    maybePrefetchNextWaveLocked(epoch)
                }
            } finally {
                withContext(NonCancellable + mainDispatcher) {
                    if (epoch == sessionEpoch) {
                        mutableState.value = mutableState.value.copy(shifting = false)
                    }
                }
            }
        }
    }

    private fun deriveSessionTitle(prompt: String, wave: AiDjWave?): String {
        val clean = prompt.trim()
        if (clean.isNotEmpty()) {
            return if (clean.length <= 36) clean else clean.take(35).trimEnd() + "…"
        }
        wave?.island?.label?.takeIf { it.isNotBlank() }?.let { return it }
        return "${TimeBucket.current().ruLabel} · Поток"
    }

    companion object {
        private const val MAX_HISTORY_TAIL = 6
    }
}

private object TasteMemoryStoreSafe {
    fun recordEmittedIfPossible(tracks: List<DualTrackItem>) {
        runCatching { TasteMemoryStore.get().recordWaveEmitted(tracks) }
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
            val ytmSlice = entries.drop(index).takeWhile { it.track.service == ServiceSource.YTM }.map { it.track }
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
    }

    override fun openPlayerUi() {
        PlayerSheet.show()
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
 * Process-wide AI DJ live session manager used across Home, Player, Queue, [SongPlayer], and [LocalPlayer].
 */
object AiDjSessionManager {
    const val AI_DJ_CONTEXT_URI = "orpheus:aidj:live"
    const val AI_DJ_PROVIDER = "aidj"

    private val controller by lazy {
        AiDjSessionController(
            engine = AiDjEngine.shared,
            configProvider = { AiConfigStore.current() },
            playbackBridge = AndroidAiDjPlaybackBridge,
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

    fun deactivate() = controller.deactivate()
}
