package com.music.spotui.di

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import app.myspoti.host.android.Logbook
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure output-device routing policy for [SpeakerKeepAlive]:
 * a silent speaker-keepalive track is only useful when audio goes to the phone's built-in
 * speaker/earpiece. Bluetooth, wired headsets, USB DACs, and HDMI maintain their own link/route
 * without shutting down an onboard speaker amp every track gap, and OEM power managers
 * (e.g. HyperOS/MIUI `isLongTimeZeroData`) mute long silent streams anyway.
 */
internal object SpeakerKeepAlivePolicy {
    private val EXTERNAL_OUTPUT_TYPES = setOf(
        3,  // AudioDeviceInfo.TYPE_WIRED_HEADSET
        4,  // AudioDeviceInfo.TYPE_WIRED_HEADPHONES
        5,  // AudioDeviceInfo.TYPE_LINE_ANALOG
        6,  // AudioDeviceInfo.TYPE_LINE_DIGITAL
        7,  // AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        8,  // AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        9,  // AudioDeviceInfo.TYPE_HDMI
        10, // AudioDeviceInfo.TYPE_HDMI_ARC
        11, // AudioDeviceInfo.TYPE_USB_DEVICE
        12, // AudioDeviceInfo.TYPE_USB_ACCESSORY
        19, // AudioDeviceInfo.TYPE_AUX_LINE
        21, // AudioDeviceInfo.TYPE_HDMI_EARC
        22, // AudioDeviceInfo.TYPE_USB_HEADSET
        23, // AudioDeviceInfo.TYPE_HEARING_AID
        26, // AudioDeviceInfo.TYPE_BLE_HEADSET
        27, // AudioDeviceInfo.TYPE_BLE_SPEAKER
        30, // AudioDeviceInfo.TYPE_BLE_BROADCAST
    )

    fun shouldUseSpeakerKeepAlive(outputDeviceTypes: Collection<Int>): Boolean =
        outputDeviceTypes.none { it in EXTERNAL_OUTPUT_TYPES }
}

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
 * Thread-safe session/generation coordinator for [SpeakerKeepAlive]:
 * tracks `generation`, `activeFeeders`, `writeStartedAtMs`, and failure/stall cooldowns
 * so rapid stop -> start cycles never spawn overlapping feeders or leak threads.
 */
internal class KeepAliveCoordinator(
    private val retryMs: Long = 10_000L,
    private val stallRetryMs: Long = 30_000L,
    private val maxStallRetryMs: Long = 120_000L,
    private val lock: Any = Any(),
) {
    private val generation = AtomicInteger(0)
    private val activeFeeders = AtomicInteger(0)
    @Volatile var writeStartedAtMs: Long = 0L
        private set
    @Volatile var wanted: Boolean = false
        private set
    @Volatile private var failedAtMs: Long = 0L
    @Volatile private var retryDelayMs: Long = retryMs
    @Volatile private var consecutiveStalls: Int = 0

    fun setWanted(value: Boolean) {
        wanted = value
    }

    fun resetStallBackoff() = synchronized(lock) {
        consecutiveStalls = 0
        retryDelayMs = retryMs
        failedAtMs = 0L
    }

    fun currentGeneration(): Int = generation.get()

    fun activeFeederCount(): Int = activeFeeders.get()

    fun isWriteInFlight(nowMs: Long, minDurationMs: Long = 0L): Boolean {
        val started = writeStartedAtMs
        return started != 0L && (nowMs - started) >= minDurationMs
    }

    fun canStart(nowMs: Long, hasTrack: Boolean): Boolean = synchronized(lock) {
        if (!wanted || hasTrack) return false
        if (activeFeeders.get() > 0) return false
        if (failedAtMs != 0L && nowMs - failedAtMs < retryDelayMs) return false
        true
    }

    private fun computeDelayMs(stalled: Boolean): Long {
        if (!stalled) {
            consecutiveStalls = 0
            return retryMs
        }
        val factor = 1L shl consecutiveStalls.coerceAtMost(2)
        consecutiveStalls++
        return (stallRetryMs * factor).coerceAtMost(maxStallRetryMs)
    }

    fun recordStartFailure(nowMs: Long, stalled: Boolean = false) = synchronized(lock) {
        retryDelayMs = computeDelayMs(stalled)
        failedAtMs = nowMs
    }

    fun nextGenerationForStart(): Int = synchronized(lock) {
        failedAtMs = 0L
        retryDelayMs = retryMs
        activeFeeders.incrementAndGet()
        generation.incrementAndGet()
    }

    fun cancelStartReservation() {
        activeFeeders.decrementAndGet()
    }

    fun bumpGenerationOnStop(): Int = synchronized(lock) {
        generation.incrementAndGet()
    }

    fun onWriteBegin(nowMs: Long) {
        writeStartedAtMs = nowMs
    }

    fun onWriteEnd() {
        writeStartedAtMs = 0L
    }

    fun onFeederFinished(
        gen: Int,
        sameTrack: Boolean,
        failed: Boolean,
        stalled: Boolean,
        nowMs: Long,
        onOwnedClear: () -> Unit,
    ): Boolean {
        writeStartedAtMs = 0L
        val ownsRelease = synchronized(lock) {
            if (sameTrack && generation.get() == gen) {
                onOwnedClear()
                if (failed) {
                    retryDelayMs = computeDelayMs(stalled)
                    failedAtMs = nowMs
                } else {
                    consecutiveStalls = 0
                }
                true
            } else {
                false
            }
        }
        activeFeeders.decrementAndGet()
        return ownsRelease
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
    private val deviceBound = AtomicBoolean(false)
    @Volatile private var audioManager: AudioManager? = null
    @Volatile private var externalOutputActive = false
    @Volatile private var playbackWanted = false
    private val stateLock = Any()
    private val coordinator = KeepAliveCoordinator(
        retryMs = RETRY_MS,
        stallRetryMs = STALL_RETRY_MS,
        lock = stateLock,
    )
    @Volatile private var track: AudioTrack? = null
    @Volatile private var feeder: Thread? = null
    private val release = Runnable { controlExecutor.execute { stop() } }

    /** Registers a standard Android output-route observer so external audio outputs skip keepalive. */
    fun bind(context: Context) {
        if (!deviceBound.compareAndSet(false, true)) return
        val am = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        audioManager = am
        val deviceThread = HandlerThread("keepalive-device-watch").apply { isDaemon = true; start() }
        val deviceHandler = Handler(deviceThread.looper)
        fun refreshRoute() {
            val useSpeaker = runCatching {
                SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(
                    am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type },
                )
            }.getOrDefault(true)
            val extNow = !useSpeaker
            val prevExt = externalOutputActive
            externalOutputActive = extNow
            if (extNow) {
                coordinator.setWanted(false)
                if (!prevExt || track != null) {
                    main.removeCallbacks(release)
                    controlExecutor.execute { stop() }
                }
            } else if (playbackWanted) {
                coordinator.setWanted(true)
                main.removeCallbacks(release)
                controlExecutor.execute { start() }
            }
        }
        refreshRoute()
        runCatching {
            am.registerAudioDeviceCallback(
                object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
                    override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) = refreshRoute()
                },
                deviceHandler,
            )
        }
    }

    /** [playingHere]: music plays on this phone (not on a Connect device). Never blocks the caller thread. */
    fun set(playingHere: Boolean) {
        val wasPlaybackWanted = playbackWanted
        playbackWanted = playingHere
        if (playingHere && !wasPlaybackWanted) {
            coordinator.resetStallBackoff()
        }
        val effectiveWanted = playingHere && !externalOutputActive
        coordinator.setWanted(effectiveWanted)
        main.post {
            main.removeCallbacks(release)
            if (effectiveWanted) {
                controlExecutor.execute { start() }
            } else if (track != null) {
                if (externalOutputActive) {
                    controlExecutor.execute { stop() }
                } else {
                    main.postDelayed(release, LINGER_MS)
                }
            }
        }
    }

    private fun start() {
        val gen: Int
        val size: Int
        val t: AudioTrack
        synchronized(stateLock) {
            if (externalOutputActive) return
            audioManager?.let { am ->
                val useSpeaker = runCatching {
                    SpeakerKeepAlivePolicy.shouldUseSpeakerKeepAlive(
                        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).map { it.type },
                    )
                }.getOrDefault(true)
                if (!useSpeaker) {
                    externalOutputActive = true
                    coordinator.setWanted(false)
                    return
                }
            }
            if (!coordinator.canStart(SystemClock.elapsedRealtime(), track != null)) return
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
                coordinator.recordStartFailure(SystemClock.elapsedRealtime())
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
                coordinator.recordStartFailure(SystemClock.elapsedRealtime())
                return
            }
            gen = coordinator.nextGenerationForStart()
            track = t
            val thread = Thread({
                val zeros = ByteArray(chunkBytes)
                var result: KeepAliveFeederPolicy.LoopResult? = null
                try {
                    result = KeepAliveFeederPolicy.runLoop(
                        isActive = {
                            coordinator.currentGeneration() == gen && track === t && !Thread.currentThread().isInterrupted
                        },
                        isPlaying = {
                            runCatching { t.playState == AudioTrack.PLAYSTATE_PLAYING }.getOrDefault(false)
                        },
                        write = {
                            coordinator.onWriteBegin(SystemClock.elapsedRealtime())
                            try {
                                runCatching { t.write(zeros, 0, zeros.size) }.getOrElse { -1 }
                            } finally {
                                coordinator.onWriteEnd()
                            }
                        },
                        nowMs = { SystemClock.elapsedRealtime() },
                        sleep = { ms -> Thread.sleep(ms) },
                    )
                } finally {
                    val failed = result?.failed == true
                    val stalled = result?.stalled == true
                    // Wait until stop() either took ownership or this feeder exited due to a stream failure/stall.
                    val ownsRelease = synchronized(stateLock) {
                        coordinator.onFeederFinished(
                            gen = gen,
                            sameTrack = track === t,
                            failed = failed,
                            stalled = stalled,
                            nowMs = SystemClock.elapsedRealtime(),
                        ) {
                            track = null
                            feeder = null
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
                    if (!stalled && coordinator.wanted && !externalOutputActive && track == null && coordinator.activeFeederCount() == 0) {
                        controlExecutor.execute { start() }
                    }
                }
            }, "speaker-keepalive").apply { isDaemon = true }
            feeder = thread
            val started = runCatching { thread.start() }.isSuccess
            if (!started) {
                track = null
                feeder = null
                coordinator.cancelStartReservation()
                runCatching { t.release() }
            }
        }
    }

    private fun stop() {
        main.removeCallbacks(release)
        val t: AudioTrack
        val f: Thread?
        synchronized(stateLock) {
            if (coordinator.wanted) return
            t = track ?: return
            f = feeder
            coordinator.bumpGenerationOnStop()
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
            if (coordinator.wanted && !externalOutputActive && track == null && coordinator.activeFeederCount() == 0) {
                controlExecutor.execute { start() }
            }
        }
    }
}
