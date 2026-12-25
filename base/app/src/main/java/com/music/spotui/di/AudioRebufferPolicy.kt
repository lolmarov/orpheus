package com.music.spotui.di

/** Audio quality selection mode for streaming playback. */
enum class AudioQualityMode {
    /** Choose the best available audio on open, respecting an explicit URI cap. */
    AUTO,
    /** User-selected quality takes precedence over a legacy cap. */
    MANUAL,
}

/** Result of simulating a playback episode under a rebuffer policy. */
internal data class RebufferSimulationResult(
    val stallCount: Int,
    val totalSilenceMs: Long,
    val longestStallMs: Long,
    val startupDelayMs: Long,
    val playedMs: Long,
    val timedOut: Boolean,
    val finalRebufferThresholdMs: Int,
)

/**
 * Pure JVM-testable adaptive rebuffer and prefetch-throttling policy (§ 3.1).
 *
 * Design invariants:
 * - Fast initial start is never delayed ([initialStartBufferMs] stays fixed at 1,200 ms).
 * - First/isolated stall recovers quickly at [baseRebufferMs] (2,500 ms).
 * - Repeated stalls within [stallWindowMs] step up the rebuffer threshold up to [maxRebufferMs]
 *   so a slow steady link (e.g. 5.9s audio per 10s real time from § 2.1) batches refills instead of
 *   stalling every few seconds.
 * - After [healthyRecoveryMs] of uninterrupted healthy playback, the threshold steps back down.
 * - Prefetch pauses when buffer is low or shrinking and resumes once stably recovered.
 * - The policy only decides how much audio must be buffered before resuming playback; it never
 *   changes bitrate, delivery rate, or audio quality.
 */
internal class AudioRebufferPolicy(
    val initialStartBufferMs: Int = 1_200,
    val baseRebufferMs: Int = 2_500,
    val stepIncrementMs: Int = 500,
    val maxRebufferMs: Int = 3_500,
    val stallWindowMs: Long = 60_000L,
    val healthyRecoveryMs: Long = 30_000L,
    val prefetchMinBufferMs: Long = 8_000L,
    val prefetchResumeBufferMs: Long = 12_000L,
    val shrinkingTrendThresholdMsPerSec: Long = -500L,
    val noDataWaitCapMs: Long = 12_000L,
) {
    private val lock = Any()
    private val stallTimestamps = ArrayDeque<Long>()
    private var lastStallEndMs: Long = 0L
    private var activeStallStartMs: Long = 0L
    private var activeStallLastProgressMs: Long = 0L
    private var activeStallLastBufferedMs: Long = -1L
    private var currentThresholdMs: Int = baseRebufferMs
    private var lastSampleTimeMs: Long = 0L
    private var lastSampleBufferedMs: Long = -1L
    private var smoothedTrendMsPerSec: Long = 0L
    private var prefetchPausedForPressure: Boolean = false

    fun currentRebufferThresholdMs(): Int = synchronized(lock) { currentThresholdMs }

    fun recentStallCount(nowMs: Long): Int = synchronized(lock) {
        pruneStalls(nowMs)
        stallTimestamps.size
    }

    fun isPrefetchThrottled(): Boolean = synchronized(lock) { prefetchPausedForPressure }

    fun smoothedBufferTrendMsPerSec(): Long = synchronized(lock) { smoothedTrendMsPerSec }

    fun reset() = synchronized(lock) {
        stallTimestamps.clear()
        lastStallEndMs = 0L
        activeStallStartMs = 0L
        activeStallLastProgressMs = 0L
        activeStallLastBufferedMs = -1L
        currentThresholdMs = baseRebufferMs
        lastSampleTimeMs = 0L
        lastSampleBufferedMs = -1L
        smoothedTrendMsPerSec = 0L
        prefetchPausedForPressure = false
    }

    /** Records a playback stall (rebuffer) while audio is expected to play. Returns new threshold. */
    fun onStallStarted(nowMs: Long, bufferedMs: Long): Int = synchronized(lock) {
        if (activeStallStartMs == 0L) {
            activeStallStartMs = nowMs
            activeStallLastProgressMs = nowMs
            activeStallLastBufferedMs = bufferedMs.coerceAtLeast(0L)
            pruneStalls(nowMs)
            stallTimestamps.addLast(nowMs)
            currentThresholdMs = thresholdForStallCount(stallTimestamps.size)
            prefetchPausedForPressure = true
        }
        currentThresholdMs
    }

    /** Updates progress during an active stall. Returns true if zero bytes arrived past [noDataWaitCapMs]. */
    fun onStallProgress(nowMs: Long, bufferedMs: Long): Boolean = synchronized(lock) {
        if (activeStallStartMs == 0L) return@synchronized false
        val safeBuf = bufferedMs.coerceAtLeast(0L)
        if (safeBuf > activeStallLastBufferedMs) {
            activeStallLastBufferedMs = safeBuf
            activeStallLastProgressMs = nowMs
        }
        (nowMs - activeStallLastProgressMs) >= noDataWaitCapMs
    }

    /** Marks the end of a stall when playback resumes. */
    fun onStallEnded(nowMs: Long) = synchronized(lock) {
        if (activeStallStartMs != 0L) {
            activeStallStartMs = 0L
            activeStallLastProgressMs = 0L
            activeStallLastBufferedMs = -1L
            lastStallEndMs = nowMs
        }
    }

    /** Samples current buffer level while playing to track trend and healthy recovery. */
    fun onBufferSample(nowMs: Long, bufferedMs: Long, isPlaying: Boolean) = synchronized(lock) {
        val safeBuf = bufferedMs.coerceAtLeast(0L)
        if (lastSampleTimeMs > 0L && nowMs > lastSampleTimeMs && lastSampleBufferedMs >= 0L) {
            val dtMs = nowMs - lastSampleTimeMs
            val instTrend = ((safeBuf - lastSampleBufferedMs) * 1_000L) / dtMs
            smoothedTrendMsPerSec = (smoothedTrendMsPerSec * 2L + instTrend) / 3L
        }
        lastSampleTimeMs = nowMs
        lastSampleBufferedMs = safeBuf

        if (!isPlaying) return@synchronized
        pruneStalls(nowMs)

        // Step back down once playback has stayed healthy and buffered well above threshold.
        val healthySince = if (lastStallEndMs > 0L) nowMs - lastStallEndMs else nowMs
        if (activeStallStartMs == 0L && healthySince >= healthyRecoveryMs && safeBuf >= prefetchResumeBufferMs) {
            currentThresholdMs = baseRebufferMs
            prefetchPausedForPressure = false
        } else if (prefetchPausedForPressure && activeStallStartMs == 0L &&
            safeBuf >= prefetchResumeBufferMs && smoothedTrendMsPerSec >= 0L && stallTimestamps.isEmpty()
        ) {
            prefetchPausedForPressure = false
        } else if (safeBuf < prefetchMinBufferMs ||
            (safeBuf < prefetchResumeBufferMs && smoothedTrendMsPerSec < shrinkingTrendThresholdMsPerSec)
        ) {
            prefetchPausedForPressure = true
        }
    }

    /** Whether optional prefetch (next URL, 256 KiB head, next+2) may run right now. */
    fun shouldAllowPrefetch(
        bufferedMs: Long,
        dataSaverActive: Boolean,
        isPlaying: Boolean,
        nowMs: Long,
    ): Boolean = synchronized(lock) {
        if (dataSaverActive || !isPlaying || activeStallStartMs != 0L) return@synchronized false
        pruneStalls(nowMs)
        val safeBuf = bufferedMs.coerceAtLeast(0L)
        if (safeBuf < prefetchMinBufferMs) {
            prefetchPausedForPressure = true
            return@synchronized false
        }
        if (prefetchPausedForPressure) {
            val recovered = safeBuf >= prefetchResumeBufferMs && smoothedTrendMsPerSec >= 0L &&
                (stallTimestamps.isEmpty() || (lastStallEndMs > 0L && nowMs - lastStallEndMs >= healthyRecoveryMs / 2L))
            if (!recovered) return@synchronized false
            prefetchPausedForPressure = false
        }
        if (safeBuf < prefetchResumeBufferMs && smoothedTrendMsPerSec < shrinkingTrendThresholdMsPerSec) {
            prefetchPausedForPressure = true
            return@synchronized false
        }
        true
    }

    fun thresholdForStallCount(stallCountInWindow: Int): Int =
        (baseRebufferMs + (stallCountInWindow - 1).coerceAtLeast(0) * stepIncrementMs)
            .coerceIn(baseRebufferMs, maxRebufferMs)

    private fun pruneStalls(nowMs: Long) {
        while (stallTimestamps.isNotEmpty() && nowMs - stallTimestamps.first() > stallWindowMs) {
            stallTimestamps.removeFirst()
        }
    }

    companion object {
        /**
         * Deterministic simulator comparing fixed vs adaptive rebuffer thresholds against
         * a delivery rate function (ms of audio delivered per 1,000 ms real time).
         * Preserves the exact 8-arg JVM signature used by external probes (`Probe60.java`).
         *
         * [deliveryRatioAt] is the only source of audio: stalls never synthesize extra bandwidth,
         * so [adaptive] can change how often playback pauses but never how fast audio arrives.
         */
        fun simulatePlayback(
            initialBufferMs: Long,
            targetPlayedMs: Long,
            tickMs: Long = 100L,
            deliveryRatioAt: (elapsedMs: Long) -> Double,
            adaptive: Boolean,
            policy: AudioRebufferPolicy = AudioRebufferPolicy(),
            stallResumeOverheadMs: Long = 0L,
            maxWallMs: Long = 600_000L,
        ): RebufferSimulationResult {
            policy.reset()
            var elapsedMs = 0L
            var playedMs = 0L
            var bufferMs = initialBufferMs.toDouble()
            var buffering = bufferMs < policy.initialStartBufferMs
            var startupDelayMs = 0L
            var started = !buffering
            var stallCount = 0
            var totalSilenceMs = 0L
            var longestStallMs = 0L
            var currentStallMs = 0L
            var currentTargetMs = if (buffering) policy.initialStartBufferMs.toDouble() else policy.baseRebufferMs.toDouble()
            var timedOut = false

            while (playedMs < targetPlayedMs && elapsedMs < maxWallMs) {
                val ratio = deliveryRatioAt(elapsedMs).coerceAtLeast(0.0)
                val deliveredMs = ratio * tickMs
                elapsedMs += tickMs
                bufferMs += deliveredMs

                if (buffering) {
                    if (!started) {
                        startupDelayMs += tickMs
                    } else {
                        currentStallMs += tickMs
                        totalSilenceMs += tickMs
                        if (policy.onStallProgress(elapsedMs, bufferMs.toLong())) {
                            timedOut = true
                            longestStallMs = maxOf(longestStallMs, currentStallMs)
                            break
                        }
                    }
                    if (bufferMs >= currentTargetMs) {
                        buffering = false
                        if (!started) {
                            started = true
                        } else {
                            longestStallMs = maxOf(longestStallMs, currentStallMs)
                            currentStallMs = 0L
                            policy.onStallEnded(elapsedMs)
                        }
                    }
                } else {
                    val remainingToPlay = (targetPlayedMs - playedMs).toDouble()
                    val consume = minOf(tickMs.toDouble(), remainingToPlay)
                    if (bufferMs >= consume) {
                        bufferMs -= consume
                        playedMs += consume.toLong()
                        policy.onBufferSample(elapsedMs, bufferMs.toLong(), isPlaying = true)
                    } else {
                        playedMs += bufferMs.toLong()
                        bufferMs = 0.0
                        buffering = true
                        stallCount++
                        val nextThreshold = policy.onStallStarted(elapsedMs, 0L)
                        val remainingToPlayMs = (targetPlayedMs - playedMs).coerceAtLeast(policy.initialStartBufferMs.toLong())
                        val rawTarget = (if (adaptive) nextThreshold else policy.baseRebufferMs).toLong()
                        // Like ExoPlayer at end-of-stream, never refill past what remains to play.
                        currentTargetMs = minOf(rawTarget, remainingToPlayMs).toDouble()
                        currentStallMs = stallResumeOverheadMs
                        totalSilenceMs += stallResumeOverheadMs
                    }
                }
            }
            if (currentStallMs > 0L) longestStallMs = maxOf(longestStallMs, currentStallMs)
            return RebufferSimulationResult(
                stallCount = stallCount,
                totalSilenceMs = totalSilenceMs,
                longestStallMs = longestStallMs,
                startupDelayMs = startupDelayMs,
                playedMs = playedMs,
                timedOut = timedOut,
                finalRebufferThresholdMs = if (adaptive) policy.currentRebufferThresholdMs() else policy.baseRebufferMs,
            )
        }
    }
}
