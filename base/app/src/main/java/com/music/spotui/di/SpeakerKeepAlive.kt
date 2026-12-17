package com.music.spotui.di

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import app.myspoti.host.android.Logbook
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Feeder loop policy for [SpeakerKeepAlive]: tracks aggregated write metrics,
 * backs off on `written == 0` (`WOULD_BLOCK`) instead of busy-looping, and
 * aborts the stream on sustained stalls or negative write errors.
 */
internal object KeepAliveFeederPolicy {
    const val MAX_CONSECUTIVE_ZERO_WRITES = 8
    val ZERO_WRITE_BACKOFF_MS = longArrayOf(50L, 100L, 200L)

    class FeederStats {
        var totalWrites: Long = 0L
            private set
        var zeroWrites: Long = 0L
            private set
        var consecutiveZeroWrites: Int = 0
            private set
        var maxWriteMs: Long = 0L
            private set
        var failureReason: String? = null
            private set

        val stalled: Boolean
            get() = consecutiveZeroWrites >= MAX_CONSECUTIVE_ZERO_WRITES ||
                failureReason?.startsWith("not_playing") == true

        internal fun recordWrite(durationMs: Long) {
            totalWrites++
            if (durationMs > maxWriteMs) {
                maxWriteMs = durationMs
            }
        }

        internal fun recordZeroWrite(): Int {
            zeroWrites++
            consecutiveZeroWrites++
            return consecutiveZeroWrites
        }

        internal fun resetConsecutiveZeroWrites() {
            consecutiveZeroWrites = 0
        }

        internal fun markFailed(reason: String) {
            failureReason = reason
        }
    }

    data class StepResult(
        val shouldContinue: Boolean,
        val failed: Boolean,
        val sleepMs: Long,
        val reason: String? = null,
    )

    data class LoopResult(
        val failed: Boolean,
        val stalled: Boolean,
        val stats: FeederStats,
    )

    fun onWriteResult(
        stats: FeederStats,
        written: Int,
        writeDurationMs: Long,
        isActive: Boolean,
        isPlaying: Boolean = true,
    ): StepResult {
        if (!isActive) {
            return StepResult(
                shouldContinue = false,
                failed = false,
                sleepMs = 0L,
                reason = "cancelled",
            )
        }
        stats.recordWrite(writeDurationMs)
        if (written < 0) {
            val reason = "write_error($written)"
            stats.markFailed(reason)
            return StepResult(
                shouldContinue = false,
                failed = true,
                sleepMs = 0L,
                reason = reason,
            )
        }
        if (!isPlaying) {
            val reason = "not_playing"
            stats.markFailed(reason)
            return StepResult(
                shouldContinue = false,
                failed = true,
                sleepMs = 0L,
                reason = reason,
            )
        }
        if (written == 0) {
            val consecutive = stats.recordZeroWrite()
            if (consecutive >= MAX_CONSECUTIVE_ZERO_WRITES) {
                val reason = "stalled_zero_writes"
                stats.markFailed(reason)
                return StepResult(
                    shouldContinue = false,
                    failed = true,
                    sleepMs = 0L,
                    reason = reason,
                )
            }
            val backoffIdx = (consecutive - 1).coerceIn(0, ZERO_WRITE_BACKOFF_MS.lastIndex)
            return StepResult(
                shouldContinue = true,
                failed = false,
                sleepMs = ZERO_WRITE_BACKOFF_MS[backoffIdx],
            )
        }
        stats.resetConsecutiveZeroWrites()
        return StepResult(
            shouldContinue = true,
            failed = false,
            sleepMs = 0L,
        )
    }

    fun runLoop(
        isActive: () -> Boolean,
        isPlaying: () -> Boolean,
        write: () -> Int,
        nowMs: () -> Long,
        sleep: (Long) -> Unit,
    ): LoopResult {
        val stats = FeederStats()
        var failed = false
        while (isActive()) {
            if (!isPlaying()) {
                if (isActive()) {
                    stats.markFailed("not_playing")
                    failed = true
                }
                break
            }
            val startMs = nowMs()
            val written = write()
            val elapsedMs = (nowMs() - startMs).coerceAtLeast(0L)
            val step = onWriteResult(
                stats = stats,
                written = written,
                writeDurationMs = elapsedMs,
                isActive = isActive(),
                isPlaying = isPlaying(),
            )
            if (!step.shouldContinue) {
                failed = step.failed
                break
            }
            if (step.sleepMs > 0L) {
                if (!isActive()) break
                try {
                    sleep(step.sleepMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                if (!isActive()) break
            }
        }
        return LoopResult(
            failed = failed,
            stalled = failed && stats.stalled,
            stats = stats,
        )
    }
}

/**
 * The "bop" between two songs on the phone's speaker: the Web Player closes its audio
 * stream at the end of a song and opens a new one for the next, and the phone powers
 * its amplifier down and up again in between. A silent stream of our own, kept open
 * while the music plays here (and a little after it stops), keeps the output awake
 * across the change. It asks for no audio focus and plays nothing audible.
 */
object SpeakerKeepAlive {
    private const val RATE = 48_000
    /** Pauses and song changes shorter than this keep the stream (and the output) open. */
    private const val LINGER_MS = 15_000L
    /** A stream that failed is opened again after this long at the soonest. */
    private const val RETRY_MS = 10_000L
    /** Extended cooldown after a Doze/output stall so we do not thrash AudioTrack rebuilds. */
    private const val STALL_RETRY_MS = 30_000L
    /** Chunk size (~100 ms of mono 16-bit PCM at 48 kHz) so stop unblocks promptly without busy-looping. */
    private const val WRITE_CHUNK_BYTES = (RATE * 2) / 10
    /** Short join before releasing the track so the feeder is never mid-write on a released AudioTrack. */
    private const val FEEDER_JOIN_MS = 250L

    private val main = Handler(Looper.getMainLooper())
    private val controlExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "keepalive-control").apply { isDaemon = true }
    }
    private val stateLock = Any()
    private val generation = AtomicInteger(0)
    @Volatile private var track: AudioTrack? = null
    @Volatile private var feeder: Thread? = null
    @Volatile private var wanted = false
    private val release = Runnable { stop() }
    /** When the last stream failed (see [start]); 0: none. */
    @Volatile private var failedAt = 0L
    @Volatile private var retryDelayMs = RETRY_MS

    /** [playingHere]: music plays on this phone (not on a Connect device). */
    fun set(playingHere: Boolean) = main.post {
        wanted = playingHere
        if (playingHere) {
            main.removeCallbacks(release)
            start()
        } else if (track != null) {
            main.removeCallbacks(release)
            main.postDelayed(release, LINGER_MS)
        }
    }

    private fun start() {
        val gen: Int
        val size: Int
        val t: AudioTrack
        synchronized(stateLock) {
            if (!wanted || track != null) return
            // A stream that just failed or stalled is not rebuilt on every state the page reports.
            if (failedAt != 0L && SystemClock.elapsedRealtime() - failedAt < retryDelayMs) return
            // A second of buffer so the stream never underruns during brief CPU stalls.
            size = maxOf(AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2)
            t = runCatching {
                AudioTrack.Builder()
                    .setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build())
                    .setAudioFormat(AudioFormat.Builder()
                        .setSampleRate(RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                    .setBufferSizeInBytes(size)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            }.getOrNull() ?: return
            if (t.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { t.release() }
                retryDelayMs = RETRY_MS
                failedAt = SystemClock.elapsedRealtime()
                return
            }
            // Pre-fill silence before play() so the first hardware frame is guaranteed zeroed.
            val chunkBytes = minOf(size, WRITE_CHUNK_BYTES)
            val prefill = ByteArray(chunkBytes)
            val prefillOk = runCatching {
                t.write(prefill, 0, prefill.size, AudioTrack.WRITE_NON_BLOCKING) >= 0
            }.getOrDefault(false)
            val played = prefillOk && runCatching { t.play() }.isSuccess
            if (!played) {
                runCatching { t.release() }
                retryDelayMs = RETRY_MS
                failedAt = SystemClock.elapsedRealtime()
                return
            }
            failedAt = 0L
            retryDelayMs = RETRY_MS
            gen = generation.incrementAndGet()
            track = t
            val thread = Thread({
                val zeros = ByteArray(chunkBytes)
                var result: KeepAliveFeederPolicy.LoopResult? = null
                try {
                    result = KeepAliveFeederPolicy.runLoop(
                        isActive = {
                            generation.get() == gen && track === t && !Thread.currentThread().isInterrupted
                        },
                        isPlaying = {
                            runCatching { t.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
                        },
                        write = {
                            runCatching { t.write(zeros, 0, zeros.size) }.getOrElse { -1 }
                        },
                        nowMs = { SystemClock.elapsedRealtime() },
                        sleep = { ms -> Thread.sleep(ms) },
                    )
                } finally {
                    val failed = result?.failed == true
                    val stalled = result?.stalled == true
                    // Wait until stop() either took ownership or this feeder exited due to a stream failure/stall.
                    val ownsRelease = synchronized(stateLock) {
                        if (track === t && generation.get() == gen) {
                            track = null
                            feeder = null
                            if (failed) {
                                retryDelayMs = if (stalled) STALL_RETRY_MS else RETRY_MS
                                failedAt = SystemClock.elapsedRealtime()
                            }
                            true
                        } else {
                            false
                        }
                    }
                    if (ownsRelease) {
                        if (failed && result != null) {
                            val s = result.stats
                            Logbook.log(
                                "speaker-keepalive: stopped (${s.failureReason ?: "unknown"}); " +
                                    "writes=${s.totalWrites}, zeroWrites=${s.zeroWrites}, " +
                                    "consecutiveZero=${s.consecutiveZeroWrites}, maxWriteMs=${s.maxWriteMs}"
                            )
                        }
                        // Stream failed or stalled (Doze / audio server restarted / output went away): release off UI thread.
                        runCatching { t.pause(); t.flush(); t.stop() }
                        runCatching { t.release() }
                    }
                }
            }, "speaker-keepalive").apply { isDaemon = true }
            feeder = thread
            thread.start()
        }
    }

    private fun stop() {
        val t: AudioTrack
        val f: Thread?
        synchronized(stateLock) {
            if (wanted) return
            t = track ?: return
            f = feeder
            generation.incrementAndGet()
            track = null
            feeder = null
        }
        // Offload blocking pause/flush/join/stop/release onto keepalive-control so main never stalls.
        controlExecutor.execute {
            runCatching { t.pause() }
            runCatching { t.flush() }
            f?.interrupt()
            if (f != null && f !== Thread.currentThread()) {
                runCatching { f.join(FEEDER_JOIN_MS) }
            }
            runCatching { t.stop() }
            runCatching { t.release() }
        }
    }
}
