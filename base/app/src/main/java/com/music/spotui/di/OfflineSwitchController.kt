package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.local.LocalTrack
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.offline.downloadKeyOf
import com.music.spotui.data.preferences.OfflineModePref
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.video.MusicVideoController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

internal const val RECOVERY_DEADLINE_MS = 20_000L

internal enum class PlaybackCatalog { SPOTIFY, YTM, LOCAL, MIXED_DJ }

internal data class RecoveryTrack(
    val trackId: String,
    val hasReadableLocalCopy: Boolean,
)

internal data class PlaybackRunSnapshot(
    val runId: Long,
    val accountKey: String = "default",
    val contextKey: String = "",
    val contextUri: String = "",
    val contextName: String = "",
    val catalog: PlaybackCatalog = PlaybackCatalog.SPOTIFY,
    val orderedTracks: List<RecoveryTrack> = emptyList(),
    val currentIndex: Int = -1,
    val positionMs: Long = 0L,
    val playIntent: Boolean = false,
    val repeatMode: Int = LocalRepeat.OFF,
    val shuffled: Boolean = false,
    val preferOffline: Boolean = false,
    val isAiDj: Boolean = false,
    val standaloneSearch: Boolean = false,
) {
    val contextKnown: Boolean
        get() = !standaloneSearch && contextKey.isNotBlank() && orderedTracks.isNotEmpty() && currentIndex in orderedTracks.indices
}

/** Explicit active playback owner record (§ 4). */
internal data class PlaybackOwner(
    val sessionId: Long = 0L,
    val catalog: PlaybackCatalog = PlaybackCatalog.SPOTIFY,
    val queueId: String = "",
    val queueGen: Long = 0L,
    val itemIndex: Int = -1,
    val trackKey: String = "",
    val transitionGen: Long = 0L,
    val playIntent: Boolean = false,
    val explicitPause: Boolean = false,
    val standaloneSearch: Boolean = false,
)

/** Outcome when a Spotify Web Player snapshot arrives while LocalPlayer is active (§ 4). */
internal enum class SpotifySnapshotDecision {
    /** Connect mirror handles its own state. */
    DELEGATE_MIRROR,
    /** Snapshot is paused or muted: never disturb local playback. */
    IGNORE_PAUSED_OR_MUTED,
    /** Within startup grace window right after local playback began. */
    IGNORE_GRACE,
    /** Leftover pre-local Spotify track was still playing: pause Spotify again once. */
    REPAUSE_LEFTOVER,
    /** Spotify started playing elsewhere without explicit transfer: leave local track & queue intact. */
    IGNORE_PASSIVE_OTHER_DEVICE,
    /** Verified explicit transfer to this device (or explicit Spotify pick): stop local first, then yield. */
    YIELD_TO_EXPLICIT_TRANSFER,
}

/** Exact plan for a transport command (Next / Previous / BT / System) executed from any ExoPlayer state (§ 4). */
internal data class IdleCommandPlan(
    val accepted: Boolean,
    val targetIndex: Int,
    val targetPositionMs: Long,
    val shouldPrepare: Boolean,
    val shouldPlay: Boolean,
    val reason: String,
)

/** Pure JVM-testable ownership & idle-command guard (§ 4). */
internal class PlaybackOwnershipGuard {
    private val lock = Any()
    private var owner = PlaybackOwner()

    fun current(): PlaybackOwner = synchronized(lock) { owner }

    fun claim(
        catalog: PlaybackCatalog,
        queueId: String,
        itemIndex: Int,
        trackKey: String,
        playIntent: Boolean,
        explicitPause: Boolean = false,
        standaloneSearch: Boolean = false,
    ): PlaybackOwner = synchronized(lock) {
        val queueChanged = owner.catalog != catalog || owner.queueId != queueId
        val nextSession = if (queueChanged || owner.sessionId == 0L) owner.sessionId + 1L else owner.sessionId
        val nextQueueGen = if (queueChanged || owner.queueGen == 0L) owner.queueGen + 1L else owner.queueGen
        owner = PlaybackOwner(
            sessionId = nextSession,
            catalog = catalog,
            queueId = queueId,
            queueGen = nextQueueGen,
            itemIndex = itemIndex,
            trackKey = trackKey,
            transitionGen = owner.transitionGen + 1L,
            playIntent = playIntent && !explicitPause,
            explicitPause = explicitPause,
            standaloneSearch = standaloneSearch,
        )
        owner
    }

    fun updateItem(
        expectedTransitionGen: Long,
        itemIndex: Int,
        trackKey: String,
        playIntent: Boolean? = null,
        explicitPause: Boolean? = null,
    ): Boolean = synchronized(lock) {
        if (expectedTransitionGen != owner.transitionGen) return@synchronized false
        val nextExplicitPause = explicitPause ?: owner.explicitPause
        val nextPlayIntent = (playIntent ?: owner.playIntent) && !nextExplicitPause
        owner = owner.copy(
            itemIndex = itemIndex,
            trackKey = trackKey,
            transitionGen = owner.transitionGen + 1L,
            playIntent = nextPlayIntent,
            explicitPause = nextExplicitPause,
        )
        true
    }

    fun setPlayIntent(playIntent: Boolean, explicitPause: Boolean): PlaybackOwner = synchronized(lock) {
        owner = owner.copy(
            playIntent = playIntent && !explicitPause,
            explicitPause = explicitPause,
        )
        owner
    }

    fun advanceCommandGen(): Long = synchronized(lock) {
        owner = owner.copy(transitionGen = owner.transitionGen + 1L)
        owner.transitionGen
    }

    fun isTransitionCurrent(expectedTransitionGen: Long): Boolean = synchronized(lock) {
        owner.transitionGen == expectedTransitionGen
    }

    fun clear() = synchronized(lock) {
        owner = PlaybackOwner(transitionGen = owner.transitionGen + 1L)
    }

    /**
     * Decides how to handle a Spotify Web Player snapshot while LocalPlayer owns playback.
     * Passive playback on another device MUST NEVER interrupt local YTM/file playback.
     */
    fun evaluateSpotifySnapshot(
        mirrorRunning: Boolean,
        isPaused: Boolean,
        isMuted: Boolean,
        isBuffering: Boolean,
        yieldAllowedByNetwork: Boolean,
        inLocalGraceWindow: Boolean,
        sameAsBeforeLocal: Boolean,
        alreadyRepaused: Boolean,
        explicitTransferToThisDevice: Boolean,
    ): SpotifySnapshotDecision = synchronized(lock) {
        if (mirrorRunning) return@synchronized SpotifySnapshotDecision.DELEGATE_MIRROR
        if (isPaused || isMuted) return@synchronized SpotifySnapshotDecision.IGNORE_PAUSED_OR_MUTED
        if (!yieldAllowedByNetwork && !explicitTransferToThisDevice) {
            return@synchronized SpotifySnapshotDecision.IGNORE_PASSIVE_OTHER_DEVICE
        }
        if (inLocalGraceWindow && !explicitTransferToThisDevice) {
            return@synchronized SpotifySnapshotDecision.IGNORE_GRACE
        }
        if (sameAsBeforeLocal && !alreadyRepaused && !explicitTransferToThisDevice) {
            return@synchronized SpotifySnapshotDecision.REPAUSE_LEFTOVER
        }
        if (isBuffering && !explicitTransferToThisDevice) {
            return@synchronized SpotifySnapshotDecision.IGNORE_PASSIVE_OTHER_DEVICE
        }
        if (!explicitTransferToThisDevice) {
            return@synchronized SpotifySnapshotDecision.IGNORE_PASSIVE_OTHER_DEVICE
        }
        SpotifySnapshotDecision.YIELD_TO_EXPLICIT_TRANSFER
    }

    companion object {
        /**
         * Plans a Next / Previous transport command for any ExoPlayer state (including STATE_IDLE after error).
         * Ensures the selected item is prepared AT MOST ONCE and respects play intent, explicit pause,
         * queue end, and repeat modes.
         */
        fun planTransportCommand(
            isIdle: Boolean,
            mediaItemCount: Int,
            currentIndex: Int,
            isNext: Boolean,
            repeatMode: Int,
            playIntent: Boolean,
            explicitPause: Boolean,
            currentPositionMs: Long = 0L,
            restartThresholdMs: Long = 3_000L,
        ): IdleCommandPlan {
            if (mediaItemCount <= 0) {
                return IdleCommandPlan(false, -1, 0L, false, false, "empty_queue")
            }
            val safeIdx = currentIndex.coerceIn(0, mediaItemCount - 1)
            val shouldPlay = playIntent && !explicitPause
            if (isNext) {
                val target = when {
                    safeIdx + 1 < mediaItemCount -> safeIdx + 1
                    repeatMode == LocalRepeat.ALL -> 0
                    else -> return IdleCommandPlan(false, safeIdx, currentPositionMs.coerceAtLeast(0L), false, false, "end_of_queue")
                }
                return IdleCommandPlan(
                    accepted = true,
                    targetIndex = target,
                    targetPositionMs = 0L,
                    shouldPrepare = isIdle,
                    shouldPlay = shouldPlay,
                    reason = if (isIdle) "next_from_idle" else "next",
                )
            }
            // Previous
            if (currentPositionMs >= restartThresholdMs) {
                return IdleCommandPlan(
                    accepted = true,
                    targetIndex = safeIdx,
                    targetPositionMs = 0L,
                    shouldPrepare = isIdle,
                    shouldPlay = shouldPlay,
                    reason = if (isIdle) "restart_from_idle" else "restart",
                )
            }
            val target = when {
                safeIdx > 0 -> safeIdx - 1
                repeatMode == LocalRepeat.ALL -> mediaItemCount - 1
                else -> 0
            }
            return IdleCommandPlan(
                accepted = true,
                targetIndex = target,
                targetPositionMs = 0L,
                shouldPrepare = isIdle,
                shouldPlay = shouldPlay,
                reason = if (isIdle) "prev_from_idle" else "prev",
            )
        }

        /** Matches ONLY an exact catalog/track ID — never a same-title foreign download (§ 4). */
        fun hasExactLocalCopy(targetTrackId: String, availableDownloadIds: Set<String>): Boolean =
            targetTrackId.isNotBlank() && targetTrackId in availableDownloadIds
    }
}

internal data class RecoveryEpisodeState(
    val runId: Long = 0L,
    val trackId: String = "",
    val currentIndex: Int = -1,
    val startedAtElapsedMs: Long? = null,
    val pausedWithResume: Boolean = false,
    val userResumedFromPause: Boolean = false,
)

internal enum class RecoveryPauseReason {
    NO_NETWORK,
    UNKNOWN_CONTEXT,
}

internal data class RecoverySnapshot(
    val run: PlaybackRunSnapshot,
    val currentTrackId: String,
    val currentTrackHasReadableLocalCopy: Boolean,
    val positionMs: Long,
    val networkAvailableForService: Boolean,
    val playbackStalledOnNetwork: Boolean,
    val episode: RecoveryEpisodeState,
)

internal sealed interface RecoveryDecision {
    data object Continue : RecoveryDecision
    data object Cancel : RecoveryDecision
    data class SwitchToSameTrackFile(val trackId: String, val positionMs: Long) : RecoveryDecision
    data class WaitForNetwork(
        val trackId: String,
        val positionMs: Long,
        val startedAtElapsedMs: Long,
        val remainingMs: Long,
    ) : RecoveryDecision
    data class AdvanceToDownloadedIndex(
        val index: Int,
        val trackId: String,
        val positionMs: Long = 0L,
    ) : RecoveryDecision
    data class PauseWithResume(
        val trackId: String,
        val positionMs: Long,
        val reason: RecoveryPauseReason,
    ) : RecoveryDecision
    data class StayPausedWithResume(
        val trackId: String,
        val positionMs: Long,
    ) : RecoveryDecision
}

enum class PlaybackRecoveryPhase {
    IDLE,
    WAITING_FOR_NETWORK,
    PAUSED_WITH_RESUME,
}

data class PlaybackRecoveryUiState(
    val phase: PlaybackRecoveryPhase = PlaybackRecoveryPhase.IDLE,
    val runId: Long = 0L,
    val trackId: String = "",
    val contextUri: String = "",
    val positionMs: Long = 0L,
    val statusMessage: String = "",
    val reasonMessage: String = "",
    val actionLabel: String = "",
    val canResume: Boolean = false,
    val deadlineElapsedMs: Long = 0L,
)

internal fun decideRecovery(snapshot: RecoverySnapshot, nowMs: Long): RecoveryDecision {
    val pos = snapshot.positionMs.coerceAtLeast(0L)
    if (!snapshot.run.playIntent) {
        return RecoveryDecision.Cancel
    }
    if (snapshot.episode.pausedWithResume && !snapshot.episode.userResumedFromPause) {
        return RecoveryDecision.StayPausedWithResume(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
        )
    }
    if (!snapshot.playbackStalledOnNetwork) {
        return RecoveryDecision.Continue
    }
    if (snapshot.currentTrackHasReadableLocalCopy && !snapshot.networkAvailableForService && snapshot.currentTrackId.isNotBlank()) {
        return RecoveryDecision.SwitchToSameTrackFile(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
        )
    }
    // If service network is available and no wait episode was active (or retry is not yet stalled),
    // continue normal playback; if an episode already started, failed retries / Wi-Fi->LTE never extend it.
    if (snapshot.networkAvailableForService && snapshot.episode.startedAtElapsedMs == null) {
        return RecoveryDecision.Continue
    }

    val startedAt = snapshot.episode.startedAtElapsedMs ?: nowMs
    val elapsedMs = (nowMs - startedAt).coerceAtLeast(0L)
    if (elapsedMs < RECOVERY_DEADLINE_MS) {
        return RecoveryDecision.WaitForNetwork(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
            startedAtElapsedMs = startedAt,
            remainingMs = RECOVERY_DEADLINE_MS - elapsedMs,
        )
    }

    val run = snapshot.run
    if (!run.contextKnown) {
        return RecoveryDecision.PauseWithResume(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
            reason = RecoveryPauseReason.UNKNOWN_CONTEXT,
        )
    }
    if (run.repeatMode == LocalRepeat.ONE || run.repeatMode == LocalRepeat.ONCE) {
        return RecoveryDecision.PauseWithResume(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
            reason = RecoveryPauseReason.NO_NETWORK,
        )
    }
    val nextIdx = OfflineSwitchLogic.findDownloadedInDirection(
        size = run.orderedTracks.size,
        currentIndex = run.currentIndex,
        direction = +1,
        repeatAll = run.repeatMode == LocalRepeat.ALL,
        isDownloaded = { idx -> run.orderedTracks[idx].hasReadableLocalCopy },
    )
    return if (nextIdx != null) {
        RecoveryDecision.AdvanceToDownloadedIndex(
            index = nextIdx,
            trackId = run.orderedTracks[nextIdx].trackId,
            positionMs = 0L,
        )
    } else {
        RecoveryDecision.PauseWithResume(
            trackId = snapshot.currentTrackId,
            positionMs = pos,
            reason = RecoveryPauseReason.NO_NETWORK,
        )
    }
}

/**
 * Pure state machine managing active playback run snapshots and 20,000 ms recovery episodes.
 * Every state transition is synchronized and bound by [runId] so late callbacks from superseded
 * queues or cancelled episodes cannot mutate active playback.
 */
internal class PlaybackRecoveryEngine {
    sealed interface RestoreAction {
        data object NoneKeepCurrent : RestoreAction
        data object NoneKeepPaused : RestoreAction
        data class ResumeCurrentTrack(val trackId: String, val positionMs: Long) : RestoreAction
    }

    data class ResumeTarget(val trackId: String, val positionMs: Long)

    private val lock = Any()
    private val nextRunId = AtomicLong(0L)
    private var run: PlaybackRunSnapshot? = null
    private var episode = RecoveryEpisodeState()
    private var switchedAwayFromStalledTrack = false

    fun activeRun(): PlaybackRunSnapshot? = synchronized(lock) { run }
    fun currentEpisode(): RecoveryEpisodeState = synchronized(lock) { episode }
    fun isRunCurrent(runId: Long): Boolean = synchronized(lock) { run?.runId == runId }

    fun startRun(
        accountKey: String,
        contextKey: String,
        contextUri: String,
        contextName: String,
        catalog: PlaybackCatalog,
        orderedTracks: List<RecoveryTrack>,
        currentIndex: Int,
        positionMs: Long,
        playIntent: Boolean,
        repeatMode: Int,
        shuffled: Boolean = false,
        preferOffline: Boolean = false,
        isAiDj: Boolean = false,
        standaloneSearch: Boolean = false,
    ): PlaybackRunSnapshot = synchronized(lock) {
        val id = nextRunId.incrementAndGet()
        val snap = PlaybackRunSnapshot(
            runId = id,
            accountKey = accountKey,
            contextKey = contextKey,
            contextUri = contextUri,
            contextName = contextName,
            catalog = catalog,
            orderedTracks = orderedTracks,
            currentIndex = currentIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            playIntent = playIntent,
            repeatMode = repeatMode,
            shuffled = shuffled,
            preferOffline = preferOffline,
            isAiDj = isAiDj,
            standaloneSearch = standaloneSearch,
        )
        run = snap
        episode = RecoveryEpisodeState(
            runId = id,
            trackId = orderedTracks.getOrNull(currentIndex)?.trackId.orEmpty(),
            currentIndex = currentIndex,
        )
        switchedAwayFromStalledTrack = false
        snap
    }

    fun updateDeliberateQueueEdit(
        orderedTracks: List<RecoveryTrack>,
        currentIndex: Int,
        repeatMode: Int? = null,
        shuffled: Boolean? = null,
    ) = synchronized(lock) {
        val cur = run ?: return@synchronized
        val updated = cur.copy(
            orderedTracks = orderedTracks,
            currentIndex = currentIndex,
            repeatMode = repeatMode ?: cur.repeatMode,
            shuffled = shuffled ?: cur.shuffled,
        )
        run = updated
        if (currentIndex != episode.currentIndex) {
            episode = RecoveryEpisodeState(
                runId = updated.runId,
                trackId = orderedTracks.getOrNull(currentIndex)?.trackId.orEmpty(),
                currentIndex = currentIndex,
            )
            switchedAwayFromStalledTrack = false
        }
    }

    fun updateCurrentTrackInRun(
        currentIndex: Int,
        trackId: String,
        positionMs: Long = 0L,
        playIntent: Boolean? = null,
        repeatMode: Int? = null,
    ) = synchronized(lock) {
        val cur = run ?: return@synchronized
        val updated = cur.copy(
            currentIndex = currentIndex,
            positionMs = positionMs.coerceAtLeast(0L),
            playIntent = playIntent ?: cur.playIntent,
            repeatMode = repeatMode ?: cur.repeatMode,
        )
        run = updated
        if (episode.currentIndex != currentIndex || episode.trackId != trackId) {
            episode = RecoveryEpisodeState(
                runId = updated.runId,
                trackId = trackId,
                currentIndex = currentIndex,
            )
        }
    }

    fun updateRepeatMode(repeatMode: Int) = synchronized(lock) {
        val cur = run ?: return@synchronized
        run = cur.copy(repeatMode = repeatMode)
    }

    fun updatePosition(positionMs: Long) = synchronized(lock) {
        val cur = run ?: return@synchronized
        run = cur.copy(positionMs = positionMs.coerceAtLeast(0L))
    }

    fun onUserSeek(targetMs: Long) = synchronized(lock) {
        val cur = run ?: return@synchronized
        // Seek updates target position WITHOUT resetting the 20s episode deadline.
        run = cur.copy(positionMs = targetMs.coerceAtLeast(0L))
    }

    fun onUserPause() = synchronized(lock) {
        val cur = run ?: return@synchronized
        run = cur.copy(playIntent = false)
        episode = episode.copy(
            startedAtElapsedMs = null,
            pausedWithResume = false,
            userResumedFromPause = false,
        )
    }

    fun onUserPlayIntent() = synchronized(lock) {
        val cur = run ?: return@synchronized
        run = cur.copy(playIntent = true)
        if (episode.pausedWithResume) {
            episode = episode.copy(
                userResumedFromPause = true,
                pausedWithResume = false,
                startedAtElapsedMs = null,
            )
        }
    }

    fun onPlaybackResumedAudio() = synchronized(lock) {
        episode = episode.copy(
            startedAtElapsedMs = null,
            pausedWithResume = false,
            userResumedFromPause = false,
        )
        switchedAwayFromStalledTrack = false
    }

    fun clear() = synchronized(lock) {
        run = null
        episode = RecoveryEpisodeState()
        switchedAwayFromStalledTrack = false
    }

    fun evaluateAt(
        nowMs: Long,
        networkAvailable: Boolean,
        playbackStalled: Boolean,
        currentTrackIdOverride: String? = null,
        currentCopyOverride: Boolean? = null,
    ): RecoveryDecision = synchronized(lock) {
        val cur = run ?: return@synchronized RecoveryDecision.Cancel
        val trackId = currentTrackIdOverride?.takeIf { it.isNotBlank() }
            ?: cur.orderedTracks.getOrNull(cur.currentIndex)?.trackId.orEmpty()
        val hasCopy = currentCopyOverride
            ?: (cur.orderedTracks.getOrNull(cur.currentIndex)?.hasReadableLocalCopy == true)
        if (episode.runId != cur.runId || episode.currentIndex != cur.currentIndex || episode.trackId != trackId) {
            episode = RecoveryEpisodeState(
                runId = cur.runId,
                trackId = trackId,
                currentIndex = cur.currentIndex,
                pausedWithResume = episode.pausedWithResume && episode.runId == cur.runId,
                userResumedFromPause = episode.userResumedFromPause && episode.runId == cur.runId,
            )
        }
        val decision = decideRecovery(
            RecoverySnapshot(
                run = cur,
                currentTrackId = trackId,
                currentTrackHasReadableLocalCopy = hasCopy,
                positionMs = cur.positionMs,
                networkAvailableForService = networkAvailable,
                playbackStalledOnNetwork = playbackStalled,
                episode = episode,
            ),
            nowMs = nowMs,
        )
        when (decision) {
            is RecoveryDecision.WaitForNetwork -> {
                if (episode.startedAtElapsedMs == null) {
                    episode = episode.copy(startedAtElapsedMs = decision.startedAtElapsedMs)
                }
            }
            RecoveryDecision.Continue -> {
                if (!playbackStalled) {
                    episode = episode.copy(
                        startedAtElapsedMs = null,
                        pausedWithResume = false,
                        userResumedFromPause = false,
                    )
                }
            }
            RecoveryDecision.Cancel -> {
                episode = episode.copy(
                    startedAtElapsedMs = null,
                    pausedWithResume = false,
                    userResumedFromPause = false,
                )
            }
            else -> Unit
        }
        decision
    }

    fun markAdvancedTo(newIndex: Int, nowMs: Long) = synchronized(lock) {
        val cur = run ?: return@synchronized
        val newTrackId = cur.orderedTracks.getOrNull(newIndex)?.trackId.orEmpty()
        run = cur.copy(currentIndex = newIndex, positionMs = 0L)
        episode = RecoveryEpisodeState(
            runId = cur.runId,
            trackId = newTrackId,
            currentIndex = newIndex,
            startedAtElapsedMs = null,
            pausedWithResume = false,
            userResumedFromPause = false,
        )
        switchedAwayFromStalledTrack = true
    }

    fun markPausedWithResume(positionMs: Long) = synchronized(lock) {
        val cur = run ?: return@synchronized
        run = cur.copy(positionMs = positionMs.coerceAtLeast(0L))
        episode = episode.copy(
            startedAtElapsedMs = null,
            pausedWithResume = true,
            userResumedFromPause = false,
        )
    }

    fun onNetworkRestored(nowMs: Long): RestoreAction = synchronized(lock) {
        val cur = run ?: return@synchronized RestoreAction.NoneKeepCurrent
        if (episode.pausedWithResume && !episode.userResumedFromPause) {
            return@synchronized RestoreAction.NoneKeepPaused
        }
        if (switchedAwayFromStalledTrack) {
            return@synchronized RestoreAction.NoneKeepCurrent
        }
        val started = episode.startedAtElapsedMs ?: return@synchronized RestoreAction.NoneKeepCurrent
        if (!cur.playIntent) return@synchronized RestoreAction.NoneKeepCurrent
        if ((nowMs - started).coerceAtLeast(0L) < RECOVERY_DEADLINE_MS) {
            episode = episode.copy(startedAtElapsedMs = null)
            val tid = cur.orderedTracks.getOrNull(cur.currentIndex)?.trackId ?: episode.trackId
            return@synchronized RestoreAction.ResumeCurrentTrack(tid, cur.positionMs)
        }
        RestoreAction.NoneKeepCurrent
    }

    fun onUserResume(): ResumeTarget? = synchronized(lock) {
        val cur = run ?: return@synchronized null
        val tid = cur.orderedTracks.getOrNull(cur.currentIndex)?.trackId ?: episode.trackId
        run = cur.copy(playIntent = true)
        episode = episode.copy(
            startedAtElapsedMs = null,
            pausedWithResume = false,
            userResumedFromPause = true,
        )
        switchedAwayFromStalledTrack = false
        ResumeTarget(tid, cur.positionMs)
    }
}

/** Pure state decisions for offline/online switching, covered by unit tests. */
internal object OfflineSwitchLogic {
    enum class HybridSource { LOCAL_FILE, ONLINE_STREAM, UNAVAILABLE_OFFLINE }

    /** Media3 error codes that mean the network failed (a stall to recover from), never a skip. */
    fun isNetworkPlaybackErrorCode(errorCode: Int): Boolean = when (errorCode) {
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        androidx.media3.common.PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT -> true
        else -> false
    }

    fun isReadableAudioFile(file: File?): Boolean =
        file != null && file.isFile && file.canRead() && file.length() > 0L

    fun resolveTrackSource(
        online: Boolean,
        preferOffline: Boolean,
        isDownloaded: Boolean,
    ): HybridSource = when {
        !online -> if (isDownloaded) HybridSource.LOCAL_FILE else HybridSource.UNAVAILABLE_OFFLINE
        preferOffline && isDownloaded -> HybridSource.LOCAL_FILE
        else -> HybridSource.ONLINE_STREAM
    }

    fun shouldYieldLocalToEngine(
        isAutoOffline: Boolean,
        isEffectivelyOnline: Boolean,
        isEngineBuffering: Boolean,
    ): Boolean = !isAutoOffline && isEffectivelyOnline && !isEngineBuffering

    fun effectiveSwitchPositionMs(currentPositionMs: Long, seekTargetMs: Long?): Long =
        (seekTargetMs ?: currentPositionMs).coerceAtLeast(0L)

    fun shouldRestoreOnlineAfterTrack(isPreferOffline: Boolean, isOnline: Boolean): Boolean =
        !isPreferOffline && isOnline

    /**
     * Resolves a stable non-blank context name across online <-> local transitions, never falling back
     * to generic "Добавленные файлы" or overwriting a known collection/playlist name when a real context URI exists.
     */
    fun resolveContextName(
        explicitName: String?,
        contextUri: String,
        knownContextName: (String) -> String,
    ): String {
        val cleanExplicit = explicitName?.trim().orEmpty()
        if (cleanExplicit.isNotBlank()) return cleanExplicit
        val cleanUri = contextUri.trim()
        if (cleanUri.isBlank()) return ""
        val known = knownContextName(cleanUri).trim()
        if (known.isNotBlank()) return known
        return when {
            cleanUri == "ytmusic:collection:liked" ||
                cleanUri == "ytmusic:liked" ||
                cleanUri.endsWith(":playlist:LM") ||
                cleanUri.endsWith(":playlist:VLLM") -> "Любимые треки · YT Music"
            cleanUri.startsWith("spotify:") && cleanUri.contains(":collection") -> "Любимые треки"
            else -> ""
        }
    }

    /**
     * Computes the target hybrid index for Next/Previous in a mixed online/local playlist.
     * Returns -1 if no previous/next index exists (e.g. at index 0 with repeat off).
     */
    fun nextHybridIndex(currentIndex: Int, size: Int, repeatAll: Boolean): Int {
        if (size <= 0 || currentIndex !in 0 until size) return -1
        return if (currentIndex < size - 1) currentIndex + 1 else if (repeatAll) 0 else -1
    }

    fun previousHybridIndex(currentIndex: Int, size: Int, repeatAll: Boolean): Int {
        if (size <= 0 || currentIndex !in 0 until size) return -1
        return if (currentIndex > 0) currentIndex - 1 else if (repeatAll) size - 1 else -1
    }

    /**
     * Searches for the nearest downloaded track index in [direction] (+1 forward, -1 backward)
     * starting strictly after/before [currentIndex], wrapping once if [repeatAll] is true.
     * Returns null when [direction] == 0 (direct user selection), bounds are invalid, or none exist.
     */
    fun findDownloadedInDirection(
        size: Int,
        currentIndex: Int,
        direction: Int,
        repeatAll: Boolean,
        isDownloaded: (Int) -> Boolean,
    ): Int? {
        if (size <= 0 || currentIndex !in 0 until size || direction == 0) return null
        if (direction > 0) {
            for (i in currentIndex + 1 until size) {
                if (isDownloaded(i)) return i
            }
            if (repeatAll) {
                for (i in 0 until currentIndex) {
                    if (isDownloaded(i)) return i
                }
            }
        } else {
            for (i in currentIndex - 1 downTo 0) {
                if (isDownloaded(i)) return i
            }
            if (repeatAll) {
                for (i in size - 1 downTo currentIndex + 1) {
                    if (isDownloaded(i)) return i
                }
            }
        }
        return null
    }

    /**
     * Contexts whose items (local files + online ytmusic/ext streams) already live in a single
     * [LocalPlayer] queue managed by the host (e.g. AI DJ), so auto-advancing between local and
     * online items must stay in [LocalPlayer] instead of resetting the queue via online handoff.
     */
    fun isSelfManagedMixedQueueContext(contextUri: String): Boolean =
        contextUri.trim().equals(com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI, ignoreCase = true)

    /**
     * Whether switching to the next/previous/picked track from LocalPlayer should return to
     * Spotify Online playback. True for downloaded tracks played in an Online-mode playlist
     * or via network-loss fallback; false for pure Local Files, Downloads screen, Offline playlists,
     * or mixed self-managed queues like AI DJ (`orpheus:aidj:live`).
     */
    fun shouldRestoreOnlineOnTrackSwitch(
        isLocalDownloadedTrack: Boolean,
        isAutoOffline: Boolean,
        contextUri: String,
        isPreferOffline: Boolean,
        isOnline: Boolean,
    ): Boolean {
        if (!isLocalDownloadedTrack || !isOnline) return false
        if (isPreferOffline || isSelfManagedMixedQueueContext(contextUri)) return false
        return isAutoOffline || contextUri.isNotBlank()
    }
}

/**
 * Single source of truth for switching playback between Spotify/extensions and downloaded files:
 * - Network loss auto-offline (keeping position, seek target, Canvas & lyrics)
 * - Smooth online recovery on track completion
 * - Per-playlist Online / Offline segmented pill mode (hybrid queue)
 * - Buffering / seek / play failure watchdogs against stuck WebView tracks
 * - Music Video online-audio switching
 */
object OfflineSwitchController {
    private const val TAG = "offline-switch"
    private const val STALL_PROBE_MS = 3_500L
    private const val MAX_CONTEXT_TRACKS_ENTRIES = 64

    private val main = Handler(Looper.getMainLooper())
    private val contextTracksLock = Any()
    private val contextTracksMap = object : LinkedHashMap<String, List<SongsModel>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SongsModel>>?): Boolean =
            size > MAX_CONTEXT_TRACKS_ENTRIES
    }

    private val recoveryEngine = PlaybackRecoveryEngine()
    internal val ownership = PlaybackOwnershipGuard()
    private val _recoveryState = MutableStateFlow(PlaybackRecoveryUiState())
    val recoveryState: StateFlow<PlaybackRecoveryUiState> = _recoveryState.asStateFlow()

    @Volatile private var activeRunSongs: List<SongsModel> = emptyList()
    @Volatile private var hybridTracks: List<SongsModel> = emptyList()
    @Volatile private var hybridContextUri: String = ""
    @Volatile private var hybridContextName: String = ""
    @Volatile private var hybridRange: IntRange = IntRange.EMPTY
    @Volatile private var hybridCurrentIndex: Int = -1
    @Volatile private var switchPending = false
    @Volatile var autoOfflineFallback: Boolean = false
        private set
    @Volatile private var videoSwitchedFromLocal = false
    @Volatile private var stuckTrackId: String = ""
    @Volatile private var activeOnlineStreamStalled = false
    @Volatile private var activeLocalStreamStalled = false
    @Volatile private var scheduledRecoveryRunId: Long = 0L
    @Volatile private var lastDeviceOnline = true
    @Volatile private var lastSpotifyOnline = true
    @Volatile private var lastYtmOnline = true

    private fun log(msg: String) = app.myspoti.host.android.Logbook.log("$TAG: $msg")

    private fun strRes(resName: String, fallback: String): String = runCatching {
        val ctx = Graph.app
        val id = ctx.resources.getIdentifier(resName, "string", ctx.packageName)
        if (id != 0) ctx.getString(id) else fallback
    }.getOrDefault(fallback)

    internal fun isPartialHybridSlice(): Boolean =
        hybridTracks.isNotEmpty() && hybridRange != IntRange.EMPTY &&
            (hybridRange.first > 0 || hybridRange.last < hybridTracks.lastIndex)

    private fun songKey(song: SongsModel): String = downloadKeyOf(song)

    private fun isYtm(trackIdOrUri: String): Boolean =
        trackIdOrUri.startsWith(YTM_PREFIX) || trackIdOrUri.startsWith("ytmusic:")

    private fun isReadableOfflineTrack(track: OfflineTrack?): Boolean =
        track != null && OfflineSwitchLogic.isReadableAudioFile(OfflineStore.audioFile(track))

    private fun trackIdForOfflineLookup(trackId: String): OfflineTrack? {
        if (trackId.isBlank()) return null
        OfflineStore.tracks[trackId]?.takeIf(::isReadableOfflineTrack)?.let { return it }
        val song = activeRunSongs.firstOrNull { songKey(it) == trackId }
            ?: hybridTracks.firstOrNull { songKey(it) == trackId }
            ?: synchronized(contextTracksLock) {
                contextTracksMap.values.asSequence().flatten().firstOrNull { songKey(it) == trackId }
            }
            ?: SongPlayer.queueSongsSnapshot().firstOrNull { songKey(it) == trackId }
        return song?.let { OfflineStore.forPlayback(it)?.takeIf(::isReadableOfflineTrack) }
    }

    private fun offlineTrackForSong(song: SongsModel): OfflineTrack? =
        OfflineStore.forPlayback(song)?.takeIf(::isReadableOfflineTrack)

    private fun isSongDownloaded(song: SongsModel): Boolean = offlineTrackForSong(song) != null
    private fun isTrackIdDownloaded(trackId: String): Boolean = trackIdForOfflineLookup(trackId) != null

    private fun isServiceOnlineForRun(run: PlaybackRunSnapshot?): Boolean {
        if (DataSaver.active) return false
        if (!NetworkMonitor.isInitialized) return true
        return when (run?.catalog) {
            PlaybackCatalog.YTM -> NetworkMonitor.isYtmEffectivelyOnline
            PlaybackCatalog.SPOTIFY -> NetworkMonitor.isSpotifyEffectivelyOnline
            PlaybackCatalog.LOCAL -> NetworkMonitor.isEffectivelyOnline
            PlaybackCatalog.MIXED_DJ -> {
                val curTrackId = run.orderedTracks.getOrNull(run.currentIndex)?.trackId.orEmpty()
                if (isYtm(curTrackId)) NetworkMonitor.isYtmEffectivelyOnline else NetworkMonitor.isSpotifyEffectivelyOnline
            }
            null -> NetworkMonitor.isSpotifyEffectivelyOnline
        }
    }

    private fun currentAccountKey(): String = runCatching {
        com.music.spotui.data.local.ListenHistory.currentProfileId()
    }.getOrDefault("default")

    private fun hybridIndexFor(trackId: String): Int =
        if (hybridCurrentIndex in hybridTracks.indices && songKey(hybridTracks[hybridCurrentIndex]) == trackId) hybridCurrentIndex
        else hybridTracks.indexOfFirst { songKey(it) == trackId }.let { idx ->
            if (idx >= 0) idx else LocalPlayer.current()?.let { cur ->
                hybridTracks.indexOfFirst { OfflineStore.findDownloaded(it)?.let { dl -> OfflineStore.localIdOf(dl.trackId) == cur.id } == true }
            } ?: -1
        }

    private val probeOnStall = Runnable {
        if (!LocalPlayer.active.value && !SongPlayer.adPlaying && !MusicVideoController.on.value && SongPlayer.isPlayingStateOrBuffering()) {
            NetworkMonitor.probeSpotifyNow(force = true)
        }
    }

    private val recoveryDeadlineTick = Runnable {
        val expectedRunId = scheduledRecoveryRunId
        scheduledRecoveryRunId = 0L
        if (expectedRunId == 0L || !recoveryEngine.isRunCurrent(expectedRunId)) return@Runnable
        evaluateAndApplyRecovery()
    }

    private fun cancelRecoveryTimer() {
        scheduledRecoveryRunId = 0L
        main.removeCallbacks(recoveryDeadlineTick)
    }

    private fun resetRecoveryUi() {
        cancelRecoveryTimer()
        _recoveryState.value = PlaybackRecoveryUiState()
    }

    internal fun bindActiveRun(
        contextUri: String,
        contextName: String,
        catalog: PlaybackCatalog,
        orderedSongs: List<SongsModel>,
        currentIndex: Int,
        positionMs: Long = 0L,
        playIntent: Boolean = true,
        repeatMode: Int = SongPlayer.repeatMode.value,
        shuffled: Boolean = false,
        preferOffline: Boolean = OfflineModePref.isPreferOffline(contextUri),
        isAiDj: Boolean = false,
        accountKey: String = currentAccountKey(),
    ): Long {
        cancelRecoveryTimer()
        cancelStallWatchdog()
        activeOnlineStreamStalled = false
        activeLocalStreamStalled = false
        _recoveryState.value = PlaybackRecoveryUiState()
        val copyList = orderedSongs.toList()
        activeRunSongs = copyList
        val recoveryTracks = copyList.map { s ->
            RecoveryTrack(
                trackId = songKey(s),
                hasReadableLocalCopy = isSongDownloaded(s),
            )
        }
        val safeIndex = if (currentIndex in recoveryTracks.indices) currentIndex else -1
        val snap = recoveryEngine.startRun(
            accountKey = accountKey,
            contextKey = OfflineModePref.canonicalKey(contextUri),
            contextUri = contextUri,
            contextName = contextName,
            catalog = catalog,
            orderedTracks = recoveryTracks,
            currentIndex = safeIndex,
            positionMs = positionMs,
            playIntent = playIntent,
            repeatMode = repeatMode,
            shuffled = shuffled,
            preferOffline = preferOffline,
            isAiDj = isAiDj,
        )
        return snap.runId
    }

    fun updateActiveRunQueue(
        orderedSongs: List<SongsModel>,
        currentIndex: Int,
        repeatMode: Int? = null,
        shuffled: Boolean? = null,
    ) {
        val copyList = orderedSongs.toList()
        activeRunSongs = copyList
        val recoveryTracks = copyList.map { s ->
            RecoveryTrack(
                trackId = songKey(s),
                hasReadableLocalCopy = isSongDownloaded(s),
            )
        }
        val safeIndex = if (currentIndex in recoveryTracks.indices) currentIndex else -1
        recoveryEngine.updateDeliberateQueueEdit(
            orderedTracks = recoveryTracks,
            currentIndex = safeIndex,
            repeatMode = repeatMode,
            shuffled = shuffled,
        )
    }

    fun updateActiveRunTrack(trackId: String, contextUri: String, positionMs: Long = 0L, playIntent: Boolean? = null) {
        val run = recoveryEngine.activeRun() ?: return
        if (contextUri.isNotBlank() && OfflineModePref.canonicalKey(contextUri) != run.contextKey) return
        val curIdx = run.currentIndex
        val nextIdx = when {
            curIdx in run.orderedTracks.indices && run.orderedTracks[curIdx].trackId == trackId -> curIdx
            curIdx + 1 in run.orderedTracks.indices && run.orderedTracks[curIdx + 1].trackId == trackId -> curIdx + 1
            curIdx - 1 in run.orderedTracks.indices && run.orderedTracks[curIdx - 1].trackId == trackId -> curIdx - 1
            else -> run.orderedTracks.indexOfFirst { it.trackId == trackId }
        }
        recoveryEngine.updateCurrentTrackInRun(
            currentIndex = nextIdx,
            trackId = trackId,
            positionMs = positionMs,
            playIntent = playIntent,
            repeatMode = SongPlayer.repeatMode.value,
        )
    }

    fun onRepeatModeChanged(repeatMode: Int) {
        recoveryEngine.updateRepeatMode(repeatMode)
    }

    fun onUserSeek(targetMs: Long) {
        recoveryEngine.onUserSeek(targetMs)
        val curUi = _recoveryState.value
        if (curUi.phase != PlaybackRecoveryPhase.IDLE) {
            _recoveryState.value = curUi.copy(positionMs = targetMs.coerceAtLeast(0L))
        }
    }

    fun onUserPaused() {
        cancelStallWatchdog()
        activeOnlineStreamStalled = false
        activeLocalStreamStalled = false
        recoveryEngine.onUserPause()
        resetRecoveryUi()
    }

    fun onUserTransportChange(reason: String) {
        cancelStallWatchdog()
        activeOnlineStreamStalled = false
        activeLocalStreamStalled = false
        recoveryEngine.onPlaybackResumedAudio()
        resetRecoveryUi()
        log("recovery cancelled on user transport ($reason)")
    }

    fun onPlaybackResumedAudio(trackId: String = "") {
        activeOnlineStreamStalled = false
        activeLocalStreamStalled = false
        val run = recoveryEngine.activeRun()
        val expectedId = run?.orderedTracks?.getOrNull(run.currentIndex)?.trackId.orEmpty()
        if (trackId.isBlank() || expectedId.isBlank() || trackId == expectedId) {
            recoveryEngine.onPlaybackResumedAudio()
            resetRecoveryUi()
        }
    }

    fun onUserResume(): Boolean {
        val ui = _recoveryState.value
        val ep = recoveryEngine.currentEpisode()
        if (ui.phase != PlaybackRecoveryPhase.PAUSED_WITH_RESUME && !ep.pausedWithResume) return false
        val target = recoveryEngine.onUserResume() ?: return false
        resetRecoveryUi()
        val pos = target.positionMs.coerceAtLeast(0L)
        val trackId = target.trackId
        if (trackId.isNotBlank() && isTrackIdDownloaded(trackId) && !isServiceOnlineForRun(recoveryEngine.activeRun())) {
            log("manual resume from paused recovery -> local copy $trackId at $pos ms")
            autoOfflineFallback = true
            switchCurrentTrackToLocalFile(trackId, pos, paused = false)
            return true
        }
        if (LocalPlayer.active.value) {
            val cur = LocalPlayer.current()
            if (cur != null) {
                log("manual resume from paused recovery in LocalPlayer at $pos ms")
                LocalPlayer.resumeFromRecovery(pos)
                return true
            }
        }
        log("manual resume from paused recovery on Spotify at $pos ms")
        SongPlayer.resumeFromRecovery(pos)
        return true
    }

    fun registerContextTracks(contextUri: String, tracks: List<SongsModel>) {
        if (contextUri.isBlank() || tracks.isEmpty()) return
        // Page browsing updates context lookup cache ONLY; never mutates an already playing run snapshot.
        synchronized(contextTracksLock) {
            contextTracksMap[OfflineModePref.canonicalKey(contextUri)] = tracks
        }
    }

    /** Clears all run/recovery/ownership state when the user switches accounts (§ 4). */
    fun onAccountChanged(newAccountKey: String) {
        val curRun = recoveryEngine.activeRun()
        if (curRun != null && curRun.accountKey == newAccountKey) return
        cancelRecoveryTimer()
        cancelStallWatchdog()
        activeOnlineStreamStalled = false
        activeLocalStreamStalled = false
        clearSession()
        ownership.clear()
        log("account changed -> cleared recovery & ownership state")
    }

    fun clearSession() {
        synchronized(contextTracksLock) {
            contextTracksMap.clear()
        }
        activeRunSongs = emptyList()
        recoveryEngine.clear()
        ownership.clear()
        resetRecoveryUi()
        clearHybridState()
    }

    fun clearHybridState() {
        hybridTracks = emptyList()
        hybridContextUri = ""
        hybridContextName = ""
        hybridRange = IntRange.EMPTY
        hybridCurrentIndex = -1
        switchPending = false
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
    }

    fun markAutoOffline() {
        autoOfflineFallback = true
    }

    fun onLocalStopped() {
        autoOfflineFallback = false
        switchPending = false
        hybridRange = IntRange.EMPTY
    }

    fun startHybridPlaylist(
        ordered: List<SongsModel>,
        picked: SongsModel,
        contextName: String,
        contextUri: String,
        shuffle: Boolean = false,
        startMs: Long = 0L,
    ) {
        registerContextTracks(contextUri, ordered)
        val pickedKey = songKey(picked)
        val list = if (shuffle && ordered.size > 1) {
            listOf(picked) + ordered.filter { songKey(it) != pickedKey }.shuffled()
        } else ordered
        hybridTracks = list
        hybridContextUri = contextUri
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = contextName,
            contextUri = contextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        hybridContextName = resolvedName
        if (contextUri.isNotBlank() && resolvedName.isNotBlank()) {
            SongPlayer.registerContextName(contextUri, resolvedName)
        }
        hybridRange = IntRange.EMPTY
        switchPending = false
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
        val idx = list.indexOfFirst { songKey(it) == pickedKey }.coerceAtLeast(0)
        hybridCurrentIndex = idx
        val isYtmList = isYtm(contextUri) || isYtm(pickedKey)
        bindActiveRun(
            contextUri = contextUri,
            contextName = resolvedName,
            catalog = if (isYtmList) PlaybackCatalog.YTM else PlaybackCatalog.SPOTIFY,
            orderedSongs = list,
            currentIndex = idx,
            positionMs = startMs,
            playIntent = true,
            shuffled = shuffle,
        )
        if (isYtmList) {
            startYtmHybridAt(idx, startMs = startMs)
        } else {
            startHybridAt(idx, startMs = startMs)
        }
    }

    fun onConnectivityChanged(nowOnline: Boolean) {
        onServiceConnectivityChanged(deviceOnline = nowOnline, spotifyOnline = nowOnline, ytmOnline = nowOnline)
    }

    fun onServiceConnectivityChanged(deviceOnline: Boolean, spotifyOnline: Boolean, ytmOnline: Boolean) = main.post {
        lastDeviceOnline = deviceOnline
        lastSpotifyOnline = spotifyOnline
        lastYtmOnline = ytmOnline

        val run = recoveryEngine.activeRun()
        val serviceOnline = isServiceOnlineForRun(run)
        if (!serviceOnline) {
            handleWentOffline(run)
        } else {
            handleCameOnline(run)
        }
    }

    private fun handleWentOffline(run: PlaybackRunSnapshot?) {
        cancelStallWatchdog()
        // Never interrupt a live playing buffer just because connectivity dropped!
        // Recovery deadline only starts on actual playback stall, or when LocalPlayer needs to
        // replace an unbuffered stream or partial slice.
        if (_recoveryState.value.phase == PlaybackRecoveryPhase.PAUSED_WITH_RESUME) return
        val curLocal = if (LocalPlayer.active.value) LocalPlayer.current() else null
        if (LocalPlayer.active.value && curLocal != null) {
            when (curLocal.uri.scheme) {
                YtmAudioResolver.SCHEME -> {
                    val ytmKey = LocalPlayer.ytmVideoIdOf(curLocal)?.let { "$YTM_PREFIX$it" }.orEmpty()
                    if (activeLocalStreamStalled || LocalPlayer.isBuffering()) {
                        onLocalStreamNetworkStall(curLocal, LocalPlayer.position(), isYtm = true, playWhenReady = LocalPlayer.playWhenReady())
                    } else if (ytmKey.isNotBlank()) {
                        // Stream buffer is still playing; do not interrupt or start 20s deadline yet.
                        log("YTM network lost while buffer plays ($ytmKey) -> keeping audio until actual stall")
                    }
                }
                ExtensionAudio.SCHEME -> {
                    if (activeLocalStreamStalled || LocalPlayer.isBuffering()) {
                        onLocalStreamNetworkStall(curLocal, SongPlayer.getCurrentPosition(), isYtm = false, playWhenReady = SongPlayer.isPlaying())
                    } else {
                        log("ext network lost while buffer plays -> keeping audio until actual stall")
                    }
                }
                "file" -> {
                    // Never interrupt a healthy local file on transport/connectivity change!
                    if (isPartialHybridSlice()) {
                        hybridRange = IntRange.EMPTY
                    }
                }
            }
            return
        }

        if (SongPlayer.isPlayingStateOrBuffering() && (activeOnlineStreamStalled || SongPlayer.isBuffering)) {
            evaluateAndApplyRecovery()
        } else if (SongPlayer.isPlayingStateOrBuffering()) {
            log("Spotify network lost while buffer plays -> waiting for actual stream stall before recovery timer")
        }
    }

    private fun handleCameOnline(run: PlaybackRunSnapshot?) {
        val action = recoveryEngine.onNetworkRestored(SystemClock.elapsedRealtime())
        when (action) {
            PlaybackRecoveryEngine.RestoreAction.NoneKeepPaused -> {
                log("network restored while paused with resume -> staying silent until user Play")
                return
            }
            PlaybackRecoveryEngine.RestoreAction.NoneKeepCurrent -> {
                if (!LocalPlayer.active.value) {
                    autoOfflineFallback = false
                    return
                }
                if (canRestoreOnlineNow()) {
                    log("connectivity restored while playing local track -> will restore Online mode on next track switch")
                }
            }
            is PlaybackRecoveryEngine.RestoreAction.ResumeCurrentTrack -> {
                resetRecoveryUi()
                activeOnlineStreamStalled = false
                activeLocalStreamStalled = false
                if (LocalPlayer.active.value) {
                    log("network restored within 20s -> resuming ${action.trackId} in LocalPlayer at ${action.positionMs} ms")
                    LocalPlayer.resumeFromRecovery(action.positionMs)
                } else {
                    log("network restored within 20s -> resuming ${action.trackId} on Spotify at ${action.positionMs} ms")
                    SongPlayer.resumeFromRecovery(action.positionMs)
                }
            }
        }
    }

    /** Unified stall/buffering watchdog for WebView playback. */
    fun onOnlineBufferingChanged(playing: Boolean, bufferingOrStalled: Boolean, trackId: String) {
        if (LocalPlayer.active.value || SongPlayer.adPlaying || MusicVideoController.on.value || trackId.isBlank()) {
            activeOnlineStreamStalled = false
            cancelStallWatchdog()
            return
        }
        if (!playing) {
            activeOnlineStreamStalled = false
            cancelStallWatchdog()
            return
        }
        if (!bufferingOrStalled) {
            activeOnlineStreamStalled = false
            cancelStallWatchdog()
            onPlaybackResumedAudio(trackId)
            return
        }
        activeOnlineStreamStalled = true
        ensureActiveSpotifyRunIfNeeded(trackId)
        recoveryEngine.updatePosition(SongPlayer.currentSeekTargetOrPosition())
        if (stuckTrackId != trackId) {
            stuckTrackId = trackId
            main.removeCallbacks(probeOnStall)
            main.postDelayed(probeOnStall, STALL_PROBE_MS)
        }
        if (!NetworkMonitor.isSpotifyEffectivelyOnline || DataSaver.active ||
            recoveryEngine.currentEpisode().startedAtElapsedMs != null
        ) {
            evaluateAndApplyRecovery()
        }
    }

    fun onLocalStreamNetworkStall(track: LocalTrack, positionMs: Long, isYtm: Boolean, playWhenReady: Boolean) {
        if (track.uri.scheme == "file" || track.isRadio) return
        val key = if (isYtm) {
            LocalPlayer.ytmVideoIdOf(track)?.let { "$YTM_PREFIX$it" }.orEmpty()
        } else {
            SongPlayer.trackIdForLocalTrack(track)
        }
        if (!playWhenReady) return
        activeLocalStreamStalled = true
        ensureActiveLocalRunIfNeeded(track, key, isYtm, positionMs, playWhenReady)
        recoveryEngine.updatePosition(positionMs)
        evaluateAndApplyRecovery()
    }

    private fun ensureActiveSpotifyRunIfNeeded(trackId: String) {
        val cur = recoveryEngine.activeRun()
        val ctx = SongPlayer.currentContextUriValue()
        val canKey = OfflineModePref.canonicalKey(ctx)
        if (cur != null && (cur.contextKey == canKey || cur.orderedTracks.any { it.trackId == trackId })) {
            val idx = cur.orderedTracks.indexOfFirst { it.trackId == trackId }
            if (idx >= 0 && cur.currentIndex != idx) {
                recoveryEngine.updateCurrentTrackInRun(idx, trackId, SongPlayer.currentSeekTargetOrPosition(), playIntent = true)
            }
            return
        }
        val qSongs = SongPlayer.queueSongsSnapshot()
        val idx = qSongs.indexOfFirst { songKey(it) == trackId }
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        if (idx >= 0 && ctx.isNotBlank()) {
            bindActiveRun(
                contextUri = ctx,
                contextName = name,
                catalog = PlaybackCatalog.SPOTIFY,
                orderedSongs = qSongs,
                currentIndex = idx,
                positionMs = SongPlayer.currentSeekTargetOrPosition(),
                playIntent = SongPlayer.isPlayingStateOrBuffering(),
            )
        } else {
            // Unknown context or empty index: bind unknown-context run so recovery pauses rather than jumping to foreign tracks.
            val single = qSongs.firstOrNull { songKey(it) == trackId }
            val list = if (single != null) listOf(single) else emptyList()
            bindActiveRun(
                contextUri = "",
                contextName = name,
                catalog = PlaybackCatalog.SPOTIFY,
                orderedSongs = list,
                currentIndex = -1,
                positionMs = SongPlayer.currentSeekTargetOrPosition(),
                playIntent = SongPlayer.isPlayingStateOrBuffering(),
            )
        }
    }

    private fun ensureActiveLocalRunIfNeeded(track: LocalTrack, key: String, isYtm: Boolean, posMs: Long, playWhenReady: Boolean) {
        val cur = recoveryEngine.activeRun()
        if (cur != null) {
            if (cur.isAiDj) {
                val djEntries = com.music.spotui.ai.AiDjSessionManager.state.value.entries
                val djCur = com.music.spotui.ai.AiDjSessionManager.state.value.currentIndex
                val djSongs = djEntries.map {
                    with(com.music.spotui.ai.AndroidAiDjPlaybackBridge) { it.track.toSongsModel() }
                }
                if (djSongs.isNotEmpty()) {
                    updateActiveRunQueue(djSongs, djCur)
                }
            }
            recoveryEngine.updatePosition(posMs)
            return
        }
        val ctx = LocalPlayer.contextUri
        val name = LocalPlayer.contextName
        val tracks = LocalPlayer.allTracksSnapshot()
        val curIdx = LocalPlayer.currentIndexInQueue()
        val songs = tracks.map { t ->
            val vid = LocalPlayer.ytmVideoIdOf(t)
            if (vid != null) {
                SongsModel(
                    id = t.id.toInt(),
                    title = t.title,
                    album = t.album,
                    singer = t.artist,
                    coverUri = t.artUri.toString(),
                    url = "ytmusic:track:$vid",
                    durationMs = t.durationMs.toInt(),
                )
            } else {
                val sid = LocalPlayer.spotifyIdOf(t)
                SongsModel(
                    id = t.id.toInt(),
                    title = t.title,
                    album = t.album,
                    singer = t.artist,
                    coverUri = t.artUri.toString(),
                    url = "spotify:track:$sid",
                    spotifyTrackId = sid,
                    durationMs = t.durationMs.toInt(),
                )
            }
        }
        bindActiveRun(
            contextUri = ctx,
            contextName = name,
            catalog = if (ctx == com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI) PlaybackCatalog.MIXED_DJ else if (isYtm) PlaybackCatalog.YTM else PlaybackCatalog.LOCAL,
            orderedSongs = songs,
            currentIndex = curIdx,
            positionMs = posMs,
            playIntent = playWhenReady,
            isAiDj = ctx == com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI,
        )
    }

    private fun evaluateAndApplyRecovery() {
        val run = recoveryEngine.activeRun() ?: return
        val expectedRunId = run.runId
        val nowMs = SystemClock.elapsedRealtime()
        val curTrackId = when {
            LocalPlayer.active.value -> LocalPlayer.current()?.let { cur ->
                LocalPlayer.ytmVideoIdOf(cur)?.let { "$YTM_PREFIX$it" } ?: SongPlayer.trackIdForLocalTrack(cur)
            }.orEmpty()
            else -> SongPlayer.currentTrackIdOrUri()
        }.ifBlank { run.orderedTracks.getOrNull(run.currentIndex)?.trackId.orEmpty() }
        val hasReadableCopy = curTrackId.isNotBlank() && isTrackIdDownloaded(curTrackId)
        val serviceOnline = isServiceOnlineForRun(run)
        val stalled = if (LocalPlayer.active.value) activeLocalStreamStalled || LocalPlayer.isBuffering() else activeOnlineStreamStalled || SongPlayer.isBuffering
        val decision = recoveryEngine.evaluateAt(
            nowMs = nowMs,
            networkAvailable = serviceOnline,
            playbackStalled = stalled,
            currentTrackIdOverride = curTrackId,
            currentCopyOverride = hasReadableCopy,
        )
        if (!recoveryEngine.isRunCurrent(expectedRunId)) return

        when (decision) {
            RecoveryDecision.Continue -> {
                resetRecoveryUi()
            }
            RecoveryDecision.Cancel -> {
                resetRecoveryUi()
            }
            is RecoveryDecision.SwitchToSameTrackFile -> {
                resetRecoveryUi()
                autoOfflineFallback = true
                log("recovery -> switching same track ${decision.trackId} to verified local file at ${decision.positionMs} ms")
                switchCurrentTrackToLocalFile(decision.trackId, decision.positionMs, paused = !run.playIntent)
            }
            is RecoveryDecision.WaitForNetwork -> {
                val waitMsg = strRes("recovery_waiting_network", "Ждём сеть…")
                _recoveryState.value = PlaybackRecoveryUiState(
                    phase = PlaybackRecoveryPhase.WAITING_FOR_NETWORK,
                    runId = expectedRunId,
                    trackId = decision.trackId,
                    contextUri = run.contextUri,
                    positionMs = decision.positionMs,
                    statusMessage = waitMsg,
                    deadlineElapsedMs = decision.startedAtElapsedMs + RECOVERY_DEADLINE_MS,
                )
                scheduledRecoveryRunId = expectedRunId
                main.removeCallbacks(recoveryDeadlineTick)
                main.postDelayed(recoveryDeadlineTick, decision.remainingMs.coerceAtLeast(1L))
            }
            is RecoveryDecision.AdvanceToDownloadedIndex -> {
                resetRecoveryUi()
                recoveryEngine.markAdvancedTo(decision.index, nowMs)
                autoOfflineFallback = true
                log("recovery 20s elapsed -> advancing within playlist snapshot to index=${decision.index} (${decision.trackId})")
                advanceToDownloadedInRun(run, decision.index, decision.trackId)
            }
            is RecoveryDecision.PauseWithResume -> {
                cancelRecoveryTimer()
                recoveryEngine.markPausedWithResume(decision.positionMs)
                if (LocalPlayer.active.value) LocalPlayer.pause() else SongPlayer.pauseForRecovery(decision.positionMs)
                val waitReason = strRes("recovery_paused_reason", "Нет сети · воспроизведение на паузе")
                val resumeLabel = strRes("recovery_resume_action", "Продолжить")
                _recoveryState.value = PlaybackRecoveryUiState(
                    phase = PlaybackRecoveryPhase.PAUSED_WITH_RESUME,
                    runId = expectedRunId,
                    trackId = decision.trackId,
                    contextUri = run.contextUri,
                    positionMs = decision.positionMs,
                    statusMessage = waitReason,
                    reasonMessage = waitReason,
                    actionLabel = resumeLabel,
                    canResume = true,
                )
                log("recovery 20s elapsed (no candidate) -> paused at ${decision.positionMs} ms with resume button")
            }
            is RecoveryDecision.StayPausedWithResume -> Unit
        }
    }

    private fun switchCurrentTrackToLocalFile(trackId: String, posMs: Long, paused: Boolean) {
        val dl = trackIdForOfflineLookup(trackId) ?: return
        if (LocalPlayer.active.value) {
            val replacement = OfflineStore.toLocalTrack(dl.forPlayback(trackId))
            if (LocalPlayer.replaceCurrentWithLocalFile(replacement, posMs, playWhenReady = !paused)) {
                return
            }
        }
        val run = recoveryEngine.activeRun()
        val ctx = run?.contextUri ?: SongPlayer.currentContextUriValue()
        val name = run?.contextName?.ifBlank { SongPlayer.knownContextName(ctx) }
            ?: SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        val localTrack = OfflineStore.toLocalTrack(dl.forPlayback(trackId))
        LocalPlayer.play(
            list = listOf(localTrack),
            index = 0,
            shuffle = false,
            context = name.ifBlank { null },
            contextUri = ctx,
            startMs = posMs.coerceAtLeast(0L),
            paused = paused,
        )
    }

    private fun advanceToDownloadedInRun(run: PlaybackRunSnapshot, targetIndex: Int, targetTrackId: String) {
        if (run.isAiDj) {
            val djEntries = com.music.spotui.ai.AiDjSessionManager.state.value.entries
            val targetEntry = djEntries.getOrNull(targetIndex)
            if (targetEntry != null) {
                com.music.spotui.ai.AiDjSessionManager.skipToUid(targetEntry.uid)
                return
            }
        }
        val songs = activeRunSongs
        val downloadedIndexed = songs.mapIndexedNotNull { i, s ->
            offlineTrackForSong(s)?.let { i to OfflineStore.toLocalTrack(it.forPlayback(songKey(s))) }
        }
        val chosenPairIdx = downloadedIndexed.indexOfFirst { it.first == targetIndex }
        if (chosenPairIdx >= 0) {
            val localList = downloadedIndexed.map { it.second }
            val resolvedName = OfflineSwitchLogic.resolveContextName(
                explicitName = run.contextName,
                contextUri = run.contextUri,
                knownContextName = SongPlayer::knownContextName,
            )
            // Preserve the exact active run order (already shuffled if shuffle was enabled); do NOT re-shuffle!
            LocalPlayer.play(
                list = localList,
                index = chosenPairIdx,
                shuffle = false,
                context = resolvedName.ifBlank { null },
                contextUri = run.contextUri,
                startMs = 0L,
                paused = false,
            )
            return
        }
        val fallbackDl = trackIdForOfflineLookup(targetTrackId) ?: return
        LocalPlayer.play(
            list = listOf(OfflineStore.toLocalTrack(fallbackDl.forPlayback(targetTrackId))),
            index = 0,
            shuffle = false,
            context = run.contextName.ifBlank { null },
            contextUri = run.contextUri,
            startMs = 0L,
            paused = false,
        )
    }

    /** Intercepts seek while offline so WebView doesn't hang; returns true if handled locally. */
    fun onSeekAttempt(targetMs: Long): Boolean {
        onUserSeek(targetMs)
        if (LocalPlayer.active.value || NetworkMonitor.isSpotifyEffectivelyOnline) return false
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return false
        log("seek $targetMs ms while offline -> switching $curId to local player")
        enterAutoOffline(curId, targetMs, paused = !SongPlayer.isPlaying())
        return true
    }

    /** Called when an online seek fails to land in WebView. */
    fun onSeekUnlanded(targetMs: Long) {
        if (LocalPlayer.active.value) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isNotBlank() && isTrackIdDownloaded(curId) && !NetworkMonitor.isSpotifyEffectivelyOnline) {
            log("online seek unlanded on $curId -> local fallback at $targetMs ms")
            enterAutoOffline(curId, targetMs, paused = !SongPlayer.isPlaying())
            return
        }
        NetworkMonitor.probeSpotifyNow(force = true)
    }

    fun onOnlinePlayFailed(trackId: String, startMs: Long = 0L) {
        NetworkMonitor.probeSpotifyNow(force = true)
        if (trackId.isBlank()) return
        if (isTrackIdDownloaded(trackId)) {
            log("online play of $trackId failed -> falling back to downloaded file")
            enterAutoOffline(trackId, startMs)
            return
        }
        activeOnlineStreamStalled = true
        ensureActiveSpotifyRunIfNeeded(trackId)
        recoveryEngine.updatePosition(startMs)
        evaluateAndApplyRecovery()
    }

    fun onOnlineTrackChanged(trackId: String, contextUri: String): Boolean {
        if (trackId.isBlank() || !isTrackIdDownloaded(trackId)) return false
        val hybKey = OfflineModePref.canonicalKey(hybridContextUri)
        val nowKey = OfflineModePref.canonicalKey(contextUri)
        val useHybrid = hybridTracks.isNotEmpty() && hybKey.isNotBlank() &&
            (hybKey == nowKey || nowKey.isBlank()) &&
            !MusicVideoController.on.value &&
            (OfflineModePref.isPreferOffline(hybridContextUri) || !OfflineStore.isOnline(Graph.app))
        if (!useHybrid) return false
        val idx = hybridIndexFor(trackId)
        if (idx < 0) return false
        hybridCurrentIndex = idx
        val selectedList = hybridTracks
        main.post {
            val curNowKey = OfflineModePref.canonicalKey(SongPlayer.currentContextUriValue())
            // The engine can advance, pause or seek before this handoff runs.
            if (selectedList !== hybridTracks || idx != hybridCurrentIndex ||
                SongPlayer.currentTrackIdOrUri() != trackId || MusicVideoController.on.value ||
                (curNowKey.isNotBlank() && curNowKey != hybKey) ||
                LocalPlayer.active.value || !isTrackIdDownloaded(trackId)
            ) return@post
            startHybridSliceAt(idx, startMs = SongPlayer.currentSeekTargetOrPosition(), paused = !SongPlayer.isPlaying())
        }
        return true
    }

    internal fun activeHybridContextUri(): String = hybridContextUri
    internal fun activeHybridContextName(): String = hybridContextName
    internal fun isHybridActiveFor(contextUri: String): Boolean {
        if (hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        val hybKey = OfflineModePref.canonicalKey(hybridContextUri)
        val curKey = OfflineModePref.canonicalKey(contextUri)
        return curKey.isBlank() || curKey == hybKey
    }

    /**
     * Handles Previous from online Spotify playback when an Offline-mode hybrid playlist is active
     * and the previous track is downloaded locally (or differs from Spotify's ephemeral order).
     */
    fun onOnlinePrevious(currentId: String, contextUri: String): Boolean {
        if (currentId.isBlank() || hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        if (!isHybridActiveFor(contextUri) || MusicVideoController.on.value) return false
        if (!OfflineModePref.isPreferOffline(hybridContextUri) && OfflineStore.isOnline(Graph.app)) return false
        val idx = hybridIndexFor(currentId)
        val prevIdx = OfflineSwitchLogic.previousHybridIndex(
            currentIndex = idx,
            size = hybridTracks.size,
            repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
        )
        if (prevIdx < 0) return false
        val prevTrack = hybridTracks[prevIdx]
        if (!isSongDownloaded(prevTrack) && OfflineStore.isOnline(Graph.app)) {
            // Next/prev online track: keep hybrid index in sync and let Spotify handle or play directly with context preserved.
            hybridCurrentIndex = prevIdx
            if (switchPending) return true
            switchPending = true
            main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
            return true
        }
        if (switchPending) return true
        switchPending = true
        hybridCurrentIndex = prevIdx
        main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
        return true
    }

    fun onOnlineNext(currentId: String, contextUri: String): Boolean {
        if (currentId.isBlank() || hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        if (!isHybridActiveFor(contextUri) || MusicVideoController.on.value) return false
        if (!OfflineModePref.isPreferOffline(hybridContextUri) && OfflineStore.isOnline(Graph.app)) return false
        val idx = hybridIndexFor(currentId)
        val nextIdx = OfflineSwitchLogic.nextHybridIndex(
            currentIndex = idx,
            size = hybridTracks.size,
            repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
        )
        if (nextIdx < 0) return false
        val nextTrack = hybridTracks[nextIdx]
        if (!isSongDownloaded(nextTrack) && OfflineStore.isOnline(Graph.app)) {
            hybridCurrentIndex = nextIdx
            if (switchPending) return true
            switchPending = true
            main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
            return true
        }
        if (switchPending) return true
        switchPending = true
        hybridCurrentIndex = nextIdx
        main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
        return true
    }

    internal fun evaluateSpotifySnapshotWhileLocal(
        mirrorRunning: Boolean,
        isPaused: Boolean,
        isMuted: Boolean,
        isBuffering: Boolean,
        inLocalGraceWindow: Boolean,
        sameAsBeforeLocal: Boolean,
        alreadyRepaused: Boolean,
        explicitTransferToThisDevice: Boolean,
    ): SpotifySnapshotDecision = ownership.evaluateSpotifySnapshot(
        mirrorRunning = mirrorRunning,
        isPaused = isPaused,
        isMuted = isMuted,
        isBuffering = isBuffering,
        yieldAllowedByNetwork = shouldYieldLocalToEngine(isBuffering),
        inLocalGraceWindow = inLocalGraceWindow,
        sameAsBeforeLocal = sameAsBeforeLocal,
        alreadyRepaused = alreadyRepaused,
        explicitTransferToThisDevice = explicitTransferToThisDevice,
    )

    fun shouldYieldLocalToEngine(isEngineBuffering: Boolean): Boolean =
        OfflineSwitchLogic.shouldYieldLocalToEngine(
            isAutoOffline = autoOfflineFallback || _recoveryState.value.phase != PlaybackRecoveryPhase.IDLE,
            isEffectivelyOnline = isServiceOnline(ytmContext = false),
            isEngineBuffering = isEngineBuffering,
        )

    private fun isPlayingLocalDownloadedTrack(): Boolean =
        LocalPlayer.current()?.let {
            it.uri.scheme == "file" && !it.isRadio && OfflineStore.byLocalId(it.id) != null
        } == true

    private fun canRestoreOnlineNow(): Boolean {
        val ctx = LocalPlayer.contextUri
        val cur = LocalPlayer.current()
        val ytmContext = isYtm(ctx) || (cur != null && LocalPlayer.ytmVideoIdOf(cur) != null)
        return OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
            isLocalDownloadedTrack = isPlayingLocalDownloadedTrack(),
            isAutoOffline = autoOfflineFallback,
            contextUri = ctx,
            isPreferOffline = OfflineModePref.isPreferOffline(ctx),
            isOnline = isServiceOnline(ytmContext = ytmContext),
        )
    }

    private fun restoreOnlineOnTrack(targetId: String, ctx: String, reason: String): Boolean {
        if (targetId.isBlank() || switchPending) return false
        if (OfflineSwitchLogic.isSelfManagedMixedQueueContext(ctx)) return false
        switchPending = true
        val run = recoveryEngine.activeRun()
        val tracks = if (run != null && run.contextKey == OfflineModePref.canonicalKey(ctx) && activeRunSongs.isNotEmpty()) {
            activeRunSongs
        } else {
            contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
        }
        if (isYtm(targetId) || isYtm(ctx)) {
            val idx = tracks.indexOfFirst { songKey(it) == targetId }
            val name = LocalPlayer.contextName.ifBlank { SongPlayer.knownContextName(ctx) }.ifBlank { "YouTube Music" }
            val wasPlaying = LocalPlayer.playWhenReady()
            autoOfflineFallback = false
            log("restoring Online YTM mode ($reason) -> $targetId in '$ctx' (knownTracks=${tracks.size})")
            main.post {
                switchPending = false
                if (idx >= 0) {
                    YtmPlayback.playYtmSongs(tracks, idx, name, ctx, preferOffline = false, paused = !wasPlaying)
                } else {
                    val song = OfflineStore.tracks[targetId]?.let(OfflineStore::toSong) ?: LocalPlayer.current()?.let { cur ->
                        val vid = targetId.removePrefix(YTM_PREFIX)
                        SongsModel(
                            id = targetId.hashCode() and 0x7fffffff,
                            title = cur.title,
                            album = cur.album,
                            singer = cur.artist,
                            coverUri = cur.artUri.toString(),
                            url = "ytmusic:track:$vid",
                            durationMs = cur.durationMs.toInt(),
                        )
                    }
                    if (song != null) YtmPlayback.playYtmSongs(listOf(song), 0, name, ctx, preferOffline = false, paused = !wasPlaying)
                }
            }
            return true
        }
        val picked = tracks.firstOrNull { it.spotifyTrackId == targetId }
        LocalPlayer.pause()
        autoOfflineFallback = false
        log("restoring Online mode ($reason) -> $targetId in '$ctx' (knownTracks=${tracks.size})")
        main.post {
            switchPending = false
            if (picked != null) SongPlayer.playListItemOnline(picked, ctx, tracks)
            else SongPlayer.playTrackIdOnline(targetId, ctx, tracks)
        }
        return true
    }

    private fun isServiceOnline(ytmContext: Boolean): Boolean {
        if (DataSaver.active) return false
        if (!NetworkMonitor.isInitialized) return OfflineStore.isOnline(Graph.app)
        return NetworkMonitor.isServiceEffectivelyOnline(isYtm = ytmContext)
    }

    fun onLocalNext(currentId: String, localNextId: String): Boolean {
        val ctx = LocalPlayer.contextUri
        val ytmContext = isYtm(currentId) || isYtm(ctx)
        val online = isServiceOnline(ytmContext)
        if (!online) {
            if (!ytmContext) NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
                val idx = hybridIndexFor(currentId)
                if (idx >= 0) {
                    val nextDlIdx = OfflineSwitchLogic.findDownloadedInDirection(
                        size = hybridTracks.size,
                        currentIndex = idx,
                        direction = +1,
                        repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
                        isDownloaded = { isSongDownloaded(hybridTracks[it]) },
                    )
                    if (nextDlIdx != null) {
                        val nextTrack = hybridTracks[nextDlIdx]
                        val nextKey = songKey(nextTrack)
                        val nextIsFile = LocalPlayer.upcoming().firstOrNull()?.second?.uri?.scheme == "file"
                        if (localNextId.isBlank() || localNextId != nextKey || (ytmContext && !nextIsFile)) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = nextDlIdx
                            main.post {
                                switchPending = false
                                if (ytmContext) startYtmHybridAt(nextDlIdx, skipToDownloadedIfOffline = true, direction = +1)
                                else startHybridAt(nextDlIdx, direction = +1)
                            }
                            return true
                        }
                    } else if (ytmContext) {
                        Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                        return true
                    }
                }
            }
            if (ytmContext && localNextId.isNotBlank() && !isTrackIdDownloaded(localNextId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            val tracks = activeRunSongs.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
            val idx = tracks.indexOfFirst { songKey(it) == currentId }
            val fromCtx = if (idx >= 0) {
                tracks.getOrNull(idx + 1) ?: if (SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.firstOrNull() else null
            } else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: localNextId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "next")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridIndexFor(currentId)
            if (idx >= 0) {
                val nextIdx = if (idx < hybridTracks.lastIndex) idx + 1 else if (SongPlayer.repeatMode.value == LocalRepeat.ALL) 0 else -1
                if (nextIdx >= 0) {
                    val nextTrack = hybridTracks[nextIdx]
                    val nextKey = songKey(nextTrack)
                    if (ytmContext) {
                        val nextLocalScheme = LocalPlayer.upcoming().firstOrNull()?.second?.uri?.scheme
                        val needsFile = isSongDownloaded(nextTrack)
                        if (localNextId.isBlank() || localNextId != nextKey || (needsFile != (nextLocalScheme == "file"))) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = nextIdx
                            main.post { switchPending = false; startYtmHybridAt(nextIdx) }
                            return true
                        }
                        hybridCurrentIndex = nextIdx
                        return false
                    }
                    if (localNextId.isBlank() ||
                        localNextId != nextKey ||
                        !isSongDownloaded(nextTrack) ||
                        MusicVideoController.on.value
                    ) {
                        if (switchPending) return true
                        switchPending = true
                        hybridCurrentIndex = nextIdx
                        main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
                        return true
                    } else {
                        hybridCurrentIndex = nextIdx
                    }
                }
            }
        }
        return false
    }

    fun onLocalPrevious(currentId: String, localPrevId: String): Boolean {
        val ctx = LocalPlayer.contextUri
        val ytmContext = isYtm(currentId) || isYtm(ctx)
        val online = isServiceOnline(ytmContext)
        if (!online) {
            if (!ytmContext) NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
                val idx = hybridIndexFor(currentId)
                if (idx >= 0) {
                    val prevDlIdx = OfflineSwitchLogic.findDownloadedInDirection(
                        size = hybridTracks.size,
                        currentIndex = idx,
                        direction = -1,
                        repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
                        isDownloaded = { isSongDownloaded(hybridTracks[it]) },
                    )
                    if (prevDlIdx != null) {
                        val prevTrack = hybridTracks[prevDlIdx]
                        val prevKey = songKey(prevTrack)
                        if (localPrevId.isBlank() || localPrevId != prevKey) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = prevDlIdx
                            main.post {
                                switchPending = false
                                if (ytmContext) startYtmHybridAt(prevDlIdx, skipToDownloadedIfOffline = true, direction = -1)
                                else startHybridAt(prevDlIdx, direction = -1)
                            }
                            return true
                        }
                    } else if (ytmContext) {
                        Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                        return true
                    }
                }
            }
            if (ytmContext && localPrevId.isNotBlank() && !isTrackIdDownloaded(localPrevId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            val tracks = activeRunSongs.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
            val idx = tracks.indexOfFirst { songKey(it) == currentId }
            val fromCtx = if (idx > 0) tracks.getOrNull(idx - 1) else if (idx == 0 && SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.lastOrNull() else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: localPrevId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "previous")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridIndexFor(currentId)
            val prevIdx = if (idx > 0) idx - 1 else if (idx == 0 && SongPlayer.repeatMode.value == LocalRepeat.ALL) hybridTracks.lastIndex else -1
            if (prevIdx >= 0) {
                val prevTrack = hybridTracks[prevIdx]
                val prevKey = songKey(prevTrack)
                if (ytmContext) {
                    if (localPrevId.isBlank() || localPrevId != prevKey) {
                        if (switchPending) return true
                        switchPending = true
                        hybridCurrentIndex = prevIdx
                        main.post { switchPending = false; startYtmHybridAt(prevIdx) }
                        return true
                    }
                    hybridCurrentIndex = prevIdx
                    return false
                }
                if (localPrevId.isBlank() ||
                    localPrevId != prevKey ||
                    !isSongDownloaded(prevTrack) ||
                    MusicVideoController.on.value
                ) {
                    if (switchPending) return true
                    switchPending = true
                    hybridCurrentIndex = prevIdx
                    main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
                    return true
                } else {
                    hybridCurrentIndex = prevIdx
                }
            }
        }
        return false
    }

    fun onLocalTrackSelected(pickedTrackId: String): Boolean {
        if (pickedTrackId.isBlank()) return false
        val ytmContext = isYtm(pickedTrackId) || isYtm(LocalPlayer.contextUri)
        if (!isServiceOnline(ytmContext)) {
            if (!ytmContext) NetworkMonitor.probeSpotifyNow(force = true)
            if (ytmContext && !isTrackIdDownloaded(pickedTrackId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            return restoreOnlineOnTrack(pickedTrackId, LocalPlayer.contextUri, "queue-select")
        }
        return false
    }

    fun onLocalAutoAdvanced(prevTrackId: String, newTrackId: String): Boolean {
        if (newTrackId.isBlank()) return false
        val ytmContext = isYtm(newTrackId) || isYtm(LocalPlayer.contextUri)
        if (!isServiceOnline(ytmContext)) {
            if (!ytmContext) NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty()) hybridCurrentIndex = hybridIndexFor(newTrackId)
            updateActiveRunTrack(newTrackId, LocalPlayer.contextUri, positionMs = 0L)
            return false
        }
        if (canRestoreOnlineNow()) {
            val ctx = LocalPlayer.contextUri
            val tracks = activeRunSongs.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
            val prevIdx = if (prevTrackId.isNotBlank()) tracks.indexOfFirst { songKey(it) == prevTrackId } else -1
            val fromCtx = if (prevIdx >= 0) {
                tracks.getOrNull(prevIdx + 1) ?: if (SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.firstOrNull() else null
            } else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: newTrackId
            return restoreOnlineOnTrack(targetId, ctx, "auto-advance")
        }
        if (hybridTracks.isNotEmpty()) hybridCurrentIndex = hybridIndexFor(newTrackId)
        updateActiveRunTrack(newTrackId, LocalPlayer.contextUri, positionMs = 0L)
        return false
    }

    fun onLocalFinished(endedTrackId: String): Boolean = onLocalNext(endedTrackId, localNextId = "")

    fun onPlaylistModeToggled(contextUri: String, contextName: String, orderedTracks: List<SongsModel>, preferOffline: Boolean) {
        registerContextTracks(contextUri, orderedTracks)
        if (contextUri.startsWith("ytmusic:")) {
            val curCtx = OfflineModePref.canonicalKey(if (LocalPlayer.active.value) LocalPlayer.contextUri else "")
            if (curCtx != OfflineModePref.canonicalKey(contextUri)) return
            val curTrack = LocalPlayer.current() ?: return
            val curVid = LocalPlayer.ytmVideoIdOf(curTrack) ?: return
            val curKey = "$YTM_PREFIX$curVid"
            if (!OfflineStore.isOnline(Graph.app) || DataSaver.active) return
            val pos = LocalPlayer.position()
            val wasPlaying = LocalPlayer.playWhenReady()
            val shuffleOn = LocalPlayer.shuffled
            val idx = orderedTracks.indexOfFirst { songKey(it) == curKey }
            if (idx < 0) return
            if (preferOffline) {
                val list = if (shuffleOn && orderedTracks.size > 1) {
                    val picked = orderedTracks[idx]
                    listOf(picked) + orderedTracks.filterIndexed { i, _ -> i != idx }.shuffled()
                } else orderedTracks
                val resolvedName = OfflineSwitchLogic.resolveContextName(
                    explicitName = contextName,
                    contextUri = contextUri,
                    knownContextName = SongPlayer::knownContextName,
                )
                hybridTracks = list
                hybridContextUri = contextUri
                hybridContextName = resolvedName
                if (contextUri.isNotBlank() && resolvedName.isNotBlank()) SongPlayer.registerContextName(contextUri, resolvedName)
                hybridRange = IntRange.EMPTY
                hybridCurrentIndex = list.indexOfFirst { songKey(it) == curKey }.coerceAtLeast(0)
                if (isTrackIdDownloaded(curKey) && curTrack.uri.scheme != "file") {
                    YtmPlayback.playYtmSongs(list, hybridCurrentIndex, resolvedName, contextUri, preferOffline = true, startMs = pos, paused = !wasPlaying)
                }
            } else {
                val resolvedName = OfflineSwitchLogic.resolveContextName(
                    explicitName = contextName,
                    contextUri = contextUri,
                    knownContextName = SongPlayer::knownContextName,
                )
                clearHybridState()
                if (curTrack.uri.scheme == "file") {
                    YtmPlayback.playYtmSongs(orderedTracks, idx, resolvedName, contextUri, preferOffline = false, startMs = pos, paused = !wasPlaying, shuffle = shuffleOn)
                }
            }
            return
        }
        val curCtx = OfflineModePref.canonicalKey(if (LocalPlayer.active.value) LocalPlayer.contextUri else SongPlayer.currentContextUriValue())
        if (curCtx != OfflineModePref.canonicalKey(contextUri)) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val wasPlaying = SongPlayer.isPlaying()
        if (preferOffline) {
            if (ConnectMirror.running) ConnectMirror.stop("offline mode is on for this list")
            val shuffleOn = SongPlayer.isShuffleOn()
            val idx = orderedTracks.indexOfFirst { it.spotifyTrackId == curId }
            if (idx < 0) return
            val list = if (shuffleOn && orderedTracks.size > 1 && idx in orderedTracks.indices) {
                val picked = orderedTracks[idx]
                listOf(picked) + orderedTracks.filterIndexed { i, _ -> i != idx }.shuffled()
            } else orderedTracks
            val resolvedName = OfflineSwitchLogic.resolveContextName(
                explicitName = contextName,
                contextUri = contextUri,
                knownContextName = SongPlayer::knownContextName,
            )
            hybridTracks = list
            hybridContextUri = contextUri
            hybridContextName = resolvedName
            if (contextUri.isNotBlank() && resolvedName.isNotBlank()) SongPlayer.registerContextName(contextUri, resolvedName)
            hybridRange = IntRange.EMPTY
            hybridCurrentIndex = list.indexOfFirst { it.spotifyTrackId == curId }.coerceAtLeast(0)
            if (!MusicVideoController.on.value && isTrackIdDownloaded(curId) &&
                (!LocalPlayer.active.value || !isPlayingLocalDownloadedTrack())
            ) {
                startHybridSliceAt(hybridCurrentIndex, startMs = pos, paused = !wasPlaying)
            }
        } else {
            val song = orderedTracks.firstOrNull { it.spotifyTrackId == curId }
            clearHybridState()
            if (song != null && LocalPlayer.active.value) {
                SongPlayer.playListItemOnline(song, contextUri, orderedTracks, startMs = pos, paused = !wasPlaying)
            } else if (LocalPlayer.active.value) {
                LocalPlayer.stop()
            }
        }
    }

    fun switchToOnlineForVideo() {
        if (!LocalPlayer.active.value || !OfflineStore.isOnline(Graph.app)) return
        if (LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) != null) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank()) return
        val pos = SongPlayer.getCurrentPosition()
        val paused = !SongPlayer.isPlaying()
        val ctx = LocalPlayer.contextUri.ifBlank { hybridContextUri }
        val name = OfflineSwitchLogic.resolveContextName(
            explicitName = LocalPlayer.contextName.ifBlank { hybridContextName },
            contextUri = ctx,
            knownContextName = SongPlayer::knownContextName,
        )
        if (ctx.isNotBlank() && name.isNotBlank()) {
            SongPlayer.registerContextName(ctx, name)
        }
        videoSwitchedFromLocal = true
        val songs = hybridTracks.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
        SongPlayer.playUriOnlineForHybrid(curId, ctx, songs, pos, paused = paused)
    }

    fun returnFromVideo() {
        if (!videoSwitchedFromLocal) return
        videoSwitchedFromLocal = false
        if (LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) != null) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return
        val ctx = SongPlayer.currentContextUriValue().ifBlank { hybridContextUri }
        if (!OfflineModePref.isPreferOffline(ctx) && OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val paused = !SongPlayer.isPlaying()
        val idx = hybridIndexFor(curId)
        if (idx >= 0) {
            hybridCurrentIndex = idx
            startHybridSliceAt(idx, startMs = pos, paused = paused)
        } else {
            startOfflinePlaylistAround(curId, SongPlayer.nowPlaying.value.contextName, ctx, pos, paused = paused)
        }
    }

    fun playDownloadedFallbackForPausedTrack(): Boolean {
        if (onUserResume()) return true
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return false
        val startMs = SongPlayer.getCurrentPosition()
        autoOfflineFallback = true
        switchCurrentTrackToLocalFile(curId, startMs, paused = false)
        return true
    }

    private fun enterAutoOffline(trackId: String, posMs: Long, paused: Boolean = false) {
        autoOfflineFallback = true
        cancelStallWatchdog()
        switchCurrentTrackToLocalFile(trackId, posMs.coerceAtLeast(0L), paused = paused)
    }

    private fun cancelStallWatchdog() {
        stuckTrackId = ""
        main.removeCallbacks(probeOnStall)
    }

    private fun startYtmHybridAt(
        index: Int,
        startMs: Long = 0L,
        paused: Boolean = false,
        skipToDownloadedIfOffline: Boolean = false,
        direction: Int = +1,
    ) {
        val list = hybridTracks
        val target = list.getOrNull(index) ?: return
        val online = isServiceOnline(ytmContext = true)
        val preferOffline = OfflineModePref.isPreferOffline(hybridContextUri)
        val resolvedIndex = if (!online && skipToDownloadedIfOffline && !isSongDownloaded(target)) {
            OfflineSwitchLogic.findDownloadedInDirection(
                size = list.size,
                currentIndex = index,
                direction = direction,
                repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
                isDownloaded = { isSongDownloaded(list[it]) },
            ) ?: index
        } else index
        hybridCurrentIndex = resolvedIndex
        // YtmPlayback filters offline entries and translates the selected index exactly once.
        YtmPlayback.playYtmSongs(
            songs = list,
            startIndex = resolvedIndex,
            contextName = hybridContextName,
            contextUri = hybridContextUri,
            preferOffline = preferOffline,
            startMs = if (resolvedIndex == index) startMs else 0L,
            paused = paused,
        )
    }

    private fun startHybridAt(
        index: Int,
        startMs: Long = 0L,
        paused: Boolean = false,
        direction: Int = 0,
    ) {
        val list = hybridTracks
        val target = list.getOrNull(index) ?: return
        hybridCurrentIndex = index
        val id = target.spotifyTrackId
        val videoActive = MusicVideoController.on.value
        val online = OfflineStore.isOnline(Graph.app)
        val source = OfflineSwitchLogic.resolveTrackSource(
            online, preferOffline = !videoActive,
            isDownloaded = (!online || !videoActive) && id.isNotBlank() && isSongDownloaded(target),
        )
        if (source == OfflineSwitchLogic.HybridSource.LOCAL_FILE) {
            startHybridSliceAt(index, startMs = startMs, paused = paused)
            return
        }
        if (source == OfflineSwitchLogic.HybridSource.UNAVAILABLE_OFFLINE) {
            val dl = OfflineSwitchLogic.findDownloadedInDirection(
                size = list.size,
                currentIndex = index,
                direction = direction,
                repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
                isDownloaded = { isSongDownloaded(list[it]) },
            )
            if (dl != null) startHybridSliceAt(dl, startMs = 0L, paused = paused)
            else Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
            return
        }
        hybridRange = IntRange.EMPTY
        SongPlayer.playListItemOnline(target, hybridContextUri, list, startMs = startMs, keepHybrid = true, paused = paused)
    }

    private fun startHybridSliceAt(index: Int, startMs: Long = 0L, paused: Boolean = false) {
        val list = hybridTracks
        hybridCurrentIndex = index
        var from = index
        while (from > 0 && isSongDownloaded(list[from - 1])) from--
        var to = index
        while (to < list.lastIndex && isSongDownloaded(list[to + 1])) to++
        hybridRange = from..to
        val slice = list.subList(from, to + 1).mapNotNull { offlineTrackForSong(it) }.map(OfflineStore::toLocalTrack)
        if (slice.isEmpty()) return
        val at = (index - from).coerceIn(0, slice.lastIndex)
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = hybridContextName,
            contextUri = hybridContextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        LocalPlayer.play(
            slice,
            at,
            shuffle = false,
            context = resolvedName.ifBlank { null },
            contextUri = hybridContextUri,
            startMs = startMs,
            paused = paused,
        )
    }

    private fun findDownloadedTracksForContext(ctx: String): List<OfflineTrack> {
        val run = recoveryEngine.activeRun()
        val key = OfflineModePref.canonicalKey(ctx)
        if (run != null && run.contextKey == key && activeRunSongs.isNotEmpty()) {
            return activeRunSongs.mapNotNull { offlineTrackForSong(it) }
        }
        val ctxTracks = synchronized(contextTracksLock) { contextTracksMap[key] }.orEmpty()
        if (ctxTracks.isNotEmpty()) {
            return ctxTracks.mapNotNull { offlineTrackForSong(it) }
        }
        return SongPlayer.queueSongsSnapshot().mapNotNull { offlineTrackForSong(it) }
    }

    private fun startOfflinePlaylistAround(trackId: String, contextName: String?, contextUri: String, startMs: Long, paused: Boolean) {
        val run = recoveryEngine.activeRun()
        val key = OfflineModePref.canonicalKey(contextUri)
        val usingOrderedSnapshot = run != null && run.contextKey == key && activeRunSongs.isNotEmpty()
        val base = findDownloadedTracksForContext(contextUri).toMutableList()
        val chosen = trackIdForOfflineLookup(trackId)
        val chosenKey = chosen?.playbackKey ?: trackId
        if (chosen != null && base.none { it.playbackKey == chosenKey }) base.add(0, chosen)
        if (base.isEmpty()) return
        val at = base.indexOfFirst { it.playbackKey == chosenKey }.coerceAtLeast(0)
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = contextName,
            contextUri = contextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        LocalPlayer.play(
            base.map(OfflineStore::toLocalTrack),
            at,
            shuffle = if (usingOrderedSnapshot) false else SongPlayer.isShuffleOn(),
            context = resolvedName.ifBlank { null },
            contextUri = contextUri,
            startMs = startMs,
            paused = paused,
        )
    }
}
