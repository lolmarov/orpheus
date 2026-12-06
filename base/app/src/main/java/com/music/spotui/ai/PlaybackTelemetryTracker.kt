package com.music.spotui.ai

import android.os.SystemClock

/**
 * Tracks real playback progress across Spotify, YouTube Music, downloads, and local files,
 * feeding passive signals (`>= 80%` completion, replays/seek-backs, `< 15s` early skips)
 * into [TasteMemory].
 */
class PlaybackTelemetryTracker(
    private val tasteMemoryProvider: () -> TasteMemory,
    private val elapsedClock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    private var currentKey: String = ""
    private var trackId: String = ""
    private var artist: String = ""
    private var title: String = ""
    private var durationMs: Long = 0L
    private var playedMs: Long = 0L
    private var lastElapsedMs: Long = 0L
    private var wasPlaying: Boolean = false
    private var lastPositionMs: Long = 0L
    private var maxPositionMs: Long = 0L
    private var replayCount: Int = 0
    private var explicitlySkipped: Boolean = false
    private var committedCompletion: Boolean = false

    fun onPlaybackTick(
        trackKey: String,
        trackId: String,
        artist: String,
        title: String,
        durationMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
        isEpisode: Boolean = false,
    ) {
        if (isEpisode || trackKey.startsWith("spotify:episode:")) {
            synchronized(lock) {
                if (currentKey.isNotEmpty()) {
                    flushLocked(wallClock())
                }
            }
            return
        }
        val cleanTitle = title.trim()
        val cleanArtist = artist.trim()
        if (trackKey.isBlank() || (cleanTitle.isEmpty() && cleanArtist.isEmpty())) return

        val nowElapsed = elapsedClock()
        val nowWall = wallClock()

        synchronized(lock) {
            if (trackKey != currentKey) {
                if (currentKey.isNotEmpty()) {
                    accumulateLocked(nowElapsed)
                    flushLocked(nowWall)
                }
                startNewLocked(
                    trackKey = trackKey,
                    trackId = trackId,
                    artist = cleanArtist,
                    title = cleanTitle,
                    durationMs = durationMs,
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    nowElapsed = nowElapsed,
                )
                return
            }

            accumulateLocked(nowElapsed)
            if (durationMs > 0L) this.durationMs = durationMs
            if (cleanTitle.isNotEmpty()) this.title = cleanTitle
            if (cleanArtist.isNotEmpty()) this.artist = cleanArtist

            // Detect implicit restart/replay (e.g. Repeat-1 or tapping Previous after > 15s)
            if (lastPositionMs >= REPLAY_MIN_FROM_MS &&
                positionMs in 0L until REPLAY_RESTART_CEILING_MS &&
                this.durationMs >= MIN_TRACK_FOR_REPLAY_MS
            ) {
                replayCount++
            }

            lastPositionMs = positionMs.coerceAtLeast(0L)
            maxPositionMs = maxOf(maxPositionMs, lastPositionMs)
            wasPlaying = isPlaying

            checkImmediateCompletionLocked(nowWall)
        }
    }

    fun onUserSkip(trackKey: String? = null) {
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        synchronized(lock) {
            if (currentKey.isEmpty()) return
            if (!trackKey.isNullOrBlank() && trackKey != currentKey) return
            accumulateLocked(nowElapsed)
            explicitlySkipped = true
            flushLocked(nowWall)
        }
    }

    fun onSeek(trackKey: String? = null, fromPositionMs: Long, toPositionMs: Long) {
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        synchronized(lock) {
            if (currentKey.isEmpty()) return
            if (!trackKey.isNullOrBlank() && trackKey != currentKey) return
            accumulateLocked(nowElapsed)
            if (fromPositionMs - toPositionMs >= REPLAY_SEEK_BACK_MS) {
                replayCount++
            }
            lastPositionMs = toPositionMs.coerceAtLeast(0L)
            maxPositionMs = maxOf(maxPositionMs, lastPositionMs)
            checkImmediateCompletionLocked(nowWall)
        }
    }

    fun onTrackRepeated(trackKey: String? = null) {
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        synchronized(lock) {
            if (currentKey.isEmpty()) return
            if (!trackKey.isNullOrBlank() && trackKey != currentKey) return
            accumulateLocked(nowElapsed)
            replayCount++
            checkImmediateCompletionLocked(nowWall)
        }
    }

    fun onExplicitLike(
        trackId: String,
        artist: String,
        title: String,
        liked: Boolean,
    ) {
        if (artist.isBlank() && title.isBlank()) return
        tasteMemoryProvider().recordExplicitLike(
            trackId = trackId,
            artist = artist,
            title = title,
            liked = liked,
            atMs = wallClock(),
        )
    }

    fun flush() {
        val nowElapsed = elapsedClock()
        val nowWall = wallClock()
        synchronized(lock) {
            if (currentKey.isEmpty()) return
            accumulateLocked(nowElapsed)
            flushLocked(nowWall)
        }
    }

    private fun startNewLocked(
        trackKey: String,
        trackId: String,
        artist: String,
        title: String,
        durationMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
        nowElapsed: Long,
    ) {
        currentKey = trackKey
        this.trackId = trackId
        this.artist = artist
        this.title = title
        this.durationMs = durationMs.coerceAtLeast(0L)
        playedMs = 0L
        lastElapsedMs = nowElapsed
        wasPlaying = isPlaying
        lastPositionMs = positionMs.coerceAtLeast(0L)
        maxPositionMs = lastPositionMs
        replayCount = 0
        explicitlySkipped = false
        committedCompletion = false
    }

    private fun accumulateLocked(nowElapsed: Long) {
        if (wasPlaying && lastElapsedMs > 0L && nowElapsed > lastElapsedMs) {
            playedMs += (nowElapsed - lastElapsedMs)
        }
        lastElapsedMs = nowElapsed
    }

    private fun checkImmediateCompletionLocked(nowWall: Long) {
        if (committedCompletion || durationMs <= 0L) return
        val ratio = playedMs.toDouble() / durationMs.toDouble()
        if (ratio >= TasteMemory.COMPLETION_RATIO_THRESHOLD) {
            tasteMemoryProvider().recordPlayback(
                trackId = trackId.ifBlank { currentKey },
                artist = artist,
                title = title,
                playedMs = playedMs,
                durationMs = durationMs,
                replayCount = replayCount,
                explicitlySkipped = false,
                atMs = nowWall,
            )
            committedCompletion = true
            replayCount = 0
        }
    }

    private fun flushLocked(nowWall: Long) {
        if (currentKey.isEmpty()) return
        val hasSignificantPlay = playedMs >= MIN_OBSERVABLE_MS || (explicitlySkipped && playedMs > 0L)
        if (!committedCompletion && hasSignificantPlay) {
            tasteMemoryProvider().recordPlayback(
                trackId = trackId.ifBlank { currentKey },
                artist = artist,
                title = title,
                playedMs = playedMs,
                durationMs = durationMs,
                replayCount = replayCount,
                explicitlySkipped = explicitlySkipped,
                atMs = nowWall,
            )
        } else if (committedCompletion && replayCount > 0) {
            tasteMemoryProvider().recordPlayback(
                trackId = trackId.ifBlank { currentKey },
                artist = artist,
                title = title,
                playedMs = playedMs,
                durationMs = durationMs,
                replayCount = replayCount,
                explicitlySkipped = false,
                atMs = nowWall,
            )
        }
        resetLocked()
    }

    private fun resetLocked() {
        currentKey = ""
        trackId = ""
        artist = ""
        title = ""
        durationMs = 0L
        playedMs = 0L
        lastElapsedMs = 0L
        wasPlaying = false
        lastPositionMs = 0L
        maxPositionMs = 0L
        replayCount = 0
        explicitlySkipped = false
        committedCompletion = false
    }

    companion object {
        private const val MIN_OBSERVABLE_MS = 1_000L
        private const val REPLAY_SEEK_BACK_MS = 15_000L
        private const val REPLAY_MIN_FROM_MS = 15_000L
        private const val REPLAY_RESTART_CEILING_MS = 3_000L
        private const val MIN_TRACK_FOR_REPLAY_MS = 30_000L
    }
}

/**
 * Process-wide playback telemetry bridge feeding all Spotify, YT Music, download,
 * local, and AI DJ listens into [TasteMemoryStore].
 */
object PlaybackTelemetry {
    private val tracker = PlaybackTelemetryTracker(
        tasteMemoryProvider = { TasteMemoryStore.get() },
    )

    fun onPlaybackTick(
        trackKey: String,
        trackId: String,
        artist: String,
        title: String,
        durationMs: Long,
        isPlaying: Boolean,
        positionMs: Long,
        isEpisode: Boolean = false,
    ) = tracker.onPlaybackTick(
        trackKey = trackKey,
        trackId = trackId,
        artist = artist,
        title = title,
        durationMs = durationMs,
        isPlaying = isPlaying,
        positionMs = positionMs,
        isEpisode = isEpisode,
    )

    fun onUserSkip(trackKey: String? = null) = tracker.onUserSkip(trackKey)

    fun onSeek(trackKey: String? = null, fromPositionMs: Long, toPositionMs: Long) =
        tracker.onSeek(trackKey, fromPositionMs, toPositionMs)

    fun onTrackRepeated(trackKey: String? = null) = tracker.onTrackRepeated(trackKey)

    fun onExplicitLike(trackId: String, artist: String, title: String, liked: Boolean) =
        tracker.onExplicitLike(trackId, artist, title, liked)

    fun flush() = tracker.flush()
}
