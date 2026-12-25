package com.music.spotui.video

import com.music.spotui.data.preferences.ClipQuality
import com.music.spotui.data.preferences.PreferredMediaMode

/**
 * Explicit user-facing display phase for the clip surface & poster state machine (§ 6.2).
 *
 * Wave 2 `PlayerScreen.kt` renders directly from [MediaSessionState.displayPhase] and its
 * paired read-only properties without duplicating readiness flags.
 */
enum class ClipDisplayPhase {
    AUDIO,
    FETCHING,
    WAITING_SURFACE,
    WAITING_FRAME,
    PLAYING,
    PAUSED,
    RECOVERING,
    ERROR,
}

/** Categorizes clip failures so Retry knows whether to re-search, refresh URLs, or recreate ExoPlayer. */
enum class ClipErrorKind {
    NONE,
    UNAVAILABLE,
    SIGN_IN_REQUIRED,
    RESOLVE_FAILED,
    STREAM_EXPIRED,
    DECODER,
    NETWORK,
    TIMEOUT,
    PLAYBACK,
}

/** Reason for the active monotonic wait/stall episode. */
enum class ClipWaitReason {
    FIRST_FRAME,
    SURFACE,
    BUFFERING,
    STALLED,
    RECOVERING,
}

/**
 * Immutable ownership tuple captured at registration time for every playback, surface, and
 * frame event. Any callback whose binding differs from the active session binding is dropped.
 */
data class ClipEventBinding(
    val transitionGen: Long = 0L,
    val trackKey: String = "",
    val clipAttemptGen: Long = 0L,
    val quality: ClipQuality = ClipQuality.AUTO,
    val surfaceGen: Long = 0L,
) {
    fun matches(
        current: ClipEventBinding,
        requireSurface: Boolean = true,
        expectedTransitionGen: Long? = transitionGen,
        expectedSurfaceGen: Long? = surfaceGen,
    ): Boolean {
        if (trackKey != current.trackKey) return false
        if (clipAttemptGen != current.clipAttemptGen) return false
        if (quality != current.quality) return false
        if (expectedTransitionGen != null && expectedTransitionGen != current.transitionGen) return false
        if (requireSurface) {
            if (current.surfaceGen > 0L) {
                if (expectedSurfaceGen == null || expectedSurfaceGen <= 0L || expectedSurfaceGen != current.surfaceGen) {
                    return false
                }
            } else if (expectedSurfaceGen != null && expectedSurfaceGen > 0L) {
                return false
            }
        }
        return true
    }
}

/** Exact ownership tuple of a rendered/ready clip frame (never reused across attempts, qualities, transitions or surfaces). */
data class ClipFrameReady(
    val trackKey: String,
    val attemptGen: Long,
    val videoUrl: String,
    val quality: ClipQuality,
    val transitionGen: Long,
    val surfaceGen: Long,
    val positionMs: Long = -1L,
) {
    fun matches(cur: MediaSessionState, expectedPositionMs: Long = -1L): Boolean {
        val ready = cur.clipState as? ClipState.Ready ?: return false
        val posOk = positionMs < 0L || expectedPositionMs < 0L ||
            kotlin.math.abs(positionMs - expectedPositionMs) <= 1_500L
        return posOk &&
            trackKey == cur.trackKey &&
            ready.trackId == trackKey &&
            videoUrl == ready.videoUrl &&
            attemptGen == cur.clipAttemptGen &&
            quality == cur.selectedQuality &&
            transitionGen == cur.transitionGen &&
            surfaceGen == cur.activeSurfaceGen
    }
}

/**
 * Single monotonic deadline tracker per wait/stall episode.
 *
 * Flipping `buffering -> ready -> buffering` without a real confirmed frame never resets or
 * extends [deadlineMs] as long as [episodeKey] matches the active episode.
 */
internal class ClipWaitDeadline {
    var active: Boolean = false
        private set
    var episodeKey: String = ""
        private set
    var startedAtMs: Long = 0L
        private set
    var deadlineMs: Long = 0L
        private set
    var reason: ClipWaitReason = ClipWaitReason.FIRST_FRAME
        private set

    fun startOrKeep(nowMs: Long, timeoutMs: Long, episodeKey: String, reason: ClipWaitReason): Boolean {
        if (active && this.episodeKey == episodeKey) {
            this.reason = reason
            return false
        }
        active = true
        this.episodeKey = episodeKey
        startedAtMs = nowMs
        deadlineMs = nowMs + timeoutMs.coerceAtLeast(0L)
        this.reason = reason
        return true
    }

    fun elapsedSinceStartMs(nowMs: Long): Long =
        if (!active) 0L else (nowMs - startedAtMs).coerceAtLeast(0L)

    fun remainingMs(nowMs: Long): Long =
        if (!active) 0L else (deadlineMs - nowMs).coerceAtLeast(0L)

    fun isExpired(nowMs: Long): Boolean =
        active && nowMs >= deadlineMs

    fun clear() {
        active = false
        episodeKey = ""
        startedAtMs = 0L
        deadlineMs = 0L
    }
}

/** True when a warmed pre-surface ExoPlayer attempt can be bound to the real surface without re-preparing. */
internal fun canAdoptWarmedAttempt(existing: ClipEventBinding?, target: ClipEventBinding): Boolean =
    existing != null &&
        target.surfaceGen > 0L &&
        existing.surfaceGen == 0L &&
        existing.transitionGen == target.transitionGen &&
        existing.trackKey == target.trackKey &&
        existing.clipAttemptGen == target.clipAttemptGen &&
        existing.quality == target.quality

/** True when an already-prepared warm ExoPlayer for the same track/attempt/quality can rebind a newer surface without re-preparing. */
internal fun canRebindWarmSurface(existing: ClipEventBinding?, target: ClipEventBinding): Boolean =
    existing != null &&
        existing.surfaceGen > 0L &&
        target.surfaceGen > existing.surfaceGen &&
        existing.transitionGen == target.transitionGen &&
        existing.trackKey == target.trackKey &&
        existing.clipAttemptGen == target.clipAttemptGen &&
        existing.quality == target.quality

/** Pure derivation of [ClipDisplayPhase] from [MediaSessionState]. */
internal fun deriveClipDisplayPhase(state: MediaSessionState): ClipDisplayPhase {
    if (state.preferredMode != PreferredMediaMode.CLIP ||
        !state.musicVideoEnabled ||
        state.dataSaverActive ||
        state.hasRemoteDevice
    ) {
        return ClipDisplayPhase.AUDIO
    }
    if (state.clipFailed || state.clipTimeoutPrompt) {
        return ClipDisplayPhase.ERROR
    }
    return when (val clip = state.clipState) {
        is ClipState.Unavailable -> ClipDisplayPhase.AUDIO
        is ClipState.Searching -> if (state.clipRetrying) ClipDisplayPhase.RECOVERING else ClipDisplayPhase.FETCHING
        is ClipState.Idle -> if (state.clipResolveFailed) ClipDisplayPhase.ERROR else ClipDisplayPhase.AUDIO
        is ClipState.Ready -> {
            if (!state.videoMatchesTrack) {
                ClipDisplayPhase.FETCHING
            } else if (!state.playing) {
                ClipDisplayPhase.PAUSED
            } else if (state.surfaces <= 0 || !state.activeSurfaceAvailable) {
                ClipDisplayPhase.WAITING_SURFACE
            } else if (state.clipRetrying) {
                ClipDisplayPhase.RECOVERING
            } else if (!state.isFrameConfirmedForCurrentSurface) {
                ClipDisplayPhase.WAITING_FRAME
            } else if (state.clipBuffering || state.clipStalled) {
                ClipDisplayPhase.RECOVERING
            } else {
                ClipDisplayPhase.PLAYING
            }
        }
    }
}
