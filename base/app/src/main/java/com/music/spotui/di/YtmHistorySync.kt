package com.music.spotui.di

import android.os.SystemClock
import app.myspoti.api.account.SignedOut
import app.myspoti.host.android.Logbook
import app.myspoti.ytmusic.InnerTube
import app.myspoti.ytmusic.Ytm
import com.music.spotui.data.DataSaver
import com.music.spotui.data.local.ListenHistory
import com.music.spotui.data.local.ListeningCatalog
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.preferences.YtmHistorySyncPref
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Locale

/**
 * Pure session & watch-interval rules for reporting real YouTube Music playback
 * (`stats/playback` and `stats/watchtime`) without double counting or fabricating time.
 */
internal class YtmHistoryRules(
    private val cpnFactory: () -> String = { randomCpn() },
) {
    sealed interface Action {
        data class StartPlayback(val videoId: String, val cpn: String, val positionSec: Double) : Action
        data class Watchtime(
            val videoId: String,
            val cpn: String,
            val startSec: Double,
            val endSec: Double,
            val currentSec: Double,
            val isFinal: Boolean,
        ) : Action
        data object Reset : Action
    }

    private var videoId: String = ""
    private var cpn: String = ""
    private var playbackCreated = false
    private var segmentStartMs: Long? = null
    private var lastPosMs: Long = 0L
    private var lastElapsedMs: Long = 0L
    private var wasPlaying = false
    private var lastReportedMs: Long = 0L
    private var explicitSeekPending = false

    fun onTick(
        catalog: ListeningCatalog,
        rawVideoId: String,
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
        syncEnabled: Boolean,
        privateSession: Boolean,
        dataSaver: Boolean,
        online: Boolean,
        elapsedNowMs: Long,
    ): List<Action> = onActualProgress(
        catalog = catalog,
        rawVideoId = rawVideoId,
        actuallyPlaying = isPlaying,
        isBuffering = isBuffering,
        audioSuppressed = false,
        positionMs = positionMs,
        durationMs = durationMs,
        syncEnabled = syncEnabled,
        privateSession = privateSession,
        dataSaver = dataSaver,
        online = online,
        elapsedNowMs = elapsedNowMs,
    )

    fun onActualProgress(
        catalog: ListeningCatalog,
        rawVideoId: String,
        actuallyPlaying: Boolean,
        isBuffering: Boolean,
        audioSuppressed: Boolean,
        positionMs: Long,
        durationMs: Long,
        syncEnabled: Boolean,
        privateSession: Boolean,
        dataSaver: Boolean,
        online: Boolean,
        elapsedNowMs: Long,
    ): List<Action> {
        val canSend = syncEnabled && !privateSession && !dataSaver && online
        val isYtmTrack = catalog == ListeningCatalog.YTM && Ytm.isVideoId(rawVideoId)
        if (!canSend) {
            return if (videoId.isNotEmpty()) {
                reset()
                listOf(Action.Reset)
            } else {
                emptyList()
            }
        }
        if (!isYtmTrack) {
            return if (videoId.isNotEmpty()) {
                val out = flush(final = true)
                reset()
                // Reset only the local cursor. Action.Reset cancels even the queued final ping.
                out
            } else {
                emptyList()
            }
        }

        val actions = ArrayList<Action>(2)
        val pos = positionMs.coerceAtLeast(0L).let { if (durationMs > 0L) it.coerceAtMost(durationMs) else it }
        val isRealRepeat = rawVideoId == videoId &&
            playbackCreated &&
            !explicitSeekPending &&
            durationMs > 10_000L &&
            lastPosMs > durationMs / 2L &&
            pos < 3_000L &&
            actuallyPlaying &&
            !isBuffering &&
            !audioSuppressed

        if (rawVideoId != videoId || isRealRepeat) {
            actions += flush(final = true)
            videoId = rawVideoId
            cpn = cpnFactory()
            playbackCreated = false
            segmentStartMs = null
            lastPosMs = pos
            lastElapsedMs = elapsedNowMs
            wasPlaying = false
            lastReportedMs = pos
            explicitSeekPending = false
        }

        val activelyAudible = actuallyPlaying && !isBuffering && !audioSuppressed
        if (!activelyAudible) {
            if (wasPlaying && segmentStartMs != null) {
                val wallDelta = (elapsedNowMs - lastElapsedMs).coerceAtLeast(0L)
                if (pos > lastPosMs && pos - lastPosMs <= wallDelta + MAX_CLOCK_SLACK_MS) {
                    lastPosMs = pos
                }
                actions += flush(final = false)
            }
            wasPlaying = false
            segmentStartMs = null
            lastPosMs = pos
            lastElapsedMs = elapsedNowMs
            return actions
        }

        if (explicitSeekPending) {
            explicitSeekPending = false
            segmentStartMs = pos
            lastReportedMs = pos
        } else if (wasPlaying && segmentStartMs != null) {
            // Detect forward/backward seek (> 5s delta beyond elapsed wall time) and close prior segment without counting jumped time.
            val wallDelta = (elapsedNowMs - lastElapsedMs).coerceAtLeast(0L)
            val posDelta = pos - lastPosMs
            if (posDelta < -2_000L || posDelta > wallDelta + MAX_CLOCK_SLACK_MS) {
                actions += flush(final = false)
                segmentStartMs = pos
            }
        }

        if (!playbackCreated) {
            playbackCreated = true
            actions += Action.StartPlayback(videoId, cpn, fmtSecVal(pos))
        }
        if (segmentStartMs == null) {
            segmentStartMs = pos
        }
        lastPosMs = pos
        lastElapsedMs = elapsedNowMs
        wasPlaying = true

        // Periodic watchtime heartbeat every 30s of real continuous playback.
        val segStart = segmentStartMs ?: pos
        if (pos - segStart >= HEARTBEAT_MS && pos > lastReportedMs) {
            actions += Action.Watchtime(
                videoId = videoId,
                cpn = cpn,
                startSec = fmtSecVal(segStart),
                endSec = fmtSecVal(pos),
                currentSec = fmtSecVal(pos),
                isFinal = false,
            )
            segmentStartMs = pos
            lastReportedMs = pos
        }
        return actions
    }

    /**
     * Reports outgoing track A's real measured position right before leaving A (transition A -> B,
     * stop, queue end, or pre-seek with [isFinal] = false). Never fabricates duration from wall clock alone.
     */
    fun onTrackLeaving(
        catalog: ListeningCatalog,
        rawVideoId: String,
        finalPositionMs: Long,
        durationMs: Long,
        wasActuallyPlaying: Boolean,
        syncEnabled: Boolean,
        privateSession: Boolean,
        dataSaver: Boolean,
        online: Boolean,
        elapsedNowMs: Long,
        isFinal: Boolean = true,
    ): List<Action> {
        val canSend = syncEnabled && !privateSession && !dataSaver && online
        if (!canSend) {
            return if (videoId.isNotEmpty()) {
                reset()
                listOf(Action.Reset)
            } else {
                emptyList()
            }
        }
        if (catalog != ListeningCatalog.YTM || !Ytm.isVideoId(rawVideoId) || rawVideoId != videoId) {
            return emptyList()
        }
        val measuredPos = finalPositionMs.coerceAtLeast(0L).let {
            if (durationMs > 0L) it.coerceAtMost(durationMs) else it
        }
        if (wasActuallyPlaying && wasPlaying && segmentStartMs != null) {
            val wallDelta = (elapsedNowMs - lastElapsedMs).coerceAtLeast(0L)
            if (measuredPos > lastPosMs && measuredPos - lastPosMs <= wallDelta + MAX_CLOCK_SLACK_MS) {
                lastPosMs = measuredPos
            }
        }
        val out = flush(final = isFinal)
        if (isFinal) {
            reset()
        } else {
            wasPlaying = false
            segmentStartMs = null
            lastPosMs = measuredPos
            lastElapsedMs = elapsedNowMs
            explicitSeekPending = true
        }
        return out
    }

    fun flush(final: Boolean): List<Action> {
        val segStart = segmentStartMs
        if (videoId.isBlank() || !playbackCreated || segStart == null || lastPosMs <= segStart + MIN_FLUSH_DELTA_MS) {
            if (final) segmentStartMs = null
            return emptyList()
        }
        val act = Action.Watchtime(
            videoId = videoId,
            cpn = cpn,
            startSec = fmtSecVal(segStart),
            endSec = fmtSecVal(lastPosMs),
            currentSec = fmtSecVal(lastPosMs),
            isFinal = final,
        )
        segmentStartMs = if (final) null else lastPosMs
        lastReportedMs = lastPosMs
        return listOf(act)
    }

    fun reset() {
        videoId = ""
        cpn = ""
        playbackCreated = false
        segmentStartMs = null
        lastPosMs = 0L
        lastElapsedMs = 0L
        wasPlaying = false
        lastReportedMs = 0L
        explicitSeekPending = false
    }

    companion object {
        internal const val HEARTBEAT_MS = 30_000L
        internal const val MIN_FLUSH_DELTA_MS = 1_000L
        internal const val MAX_CLOCK_SLACK_MS = 5_000L

        private val CPN_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        private val rng = SecureRandom()

        fun randomCpn(): String = buildString(16) {
            repeat(16) { append(CPN_CHARS[rng.nextInt(CPN_CHARS.length)]) }
        }

        private fun fmtSecVal(ms: Long): Double = ms.coerceAtLeast(0L) / 1000.0
        fun fmtSec(sec: Double): String = String.format(Locale.US, "%.1f", sec.coerceAtLeast(0.0))
    }
}

/** Explicit dispatch lifecycle state so created != sent != acked. */
internal enum class DispatchState {
    CREATED,
    SENT,
    ACKED,
    REJECTED,
    UNKNOWN,
}

internal enum class DispatchKind {
    START_PLAYBACK,
    WATCHTIME,
}

internal data class DispatchRecord(
    val cpn: String,
    val videoId: String,
    val kind: DispatchKind,
    val state: DispatchState,
    val httpCode: Int = 0,
    val detail: String = "",
    val authUser: String = "0",
    val stage: String = "dispatch",
)

internal data class PermissionSnapshot(
    val signedIn: Boolean,
    val online: Boolean,
    val syncEnabled: Boolean,
    val privateSession: Boolean,
    val dataSaver: Boolean,
    val epoch: Long,
    val accountKey: String,
    val authUser: String = "0",
) {
    val allowed: Boolean
        get() = signedIn && online && syncEnabled && !privateSession && !dataSaver
}

internal interface YtmTrackingTransport {
    suspend fun playbackTracking(videoId: String, cpn: String, authUser: String): InnerTube.PlaybackTracking?

    /**
     * Default keeps older callers/fakes working: a full safe pair, otherwise a plain rejection.
     * Implementations that need the concrete reason override this.
     */
    suspend fun resolvePlaybackTracking(
        videoId: String,
        cpn: String,
        authUser: String,
    ): InnerTube.PlaybackTrackingResolution =
        playbackTracking(videoId, cpn, authUser)?.let { tracking ->
            InnerTube.PlaybackTrackingResolution(
                status = InnerTube.PlayerTrackingStatus.OK,
                playbackUrl = tracking.playbackUrl,
                watchtimeUrl = tracking.watchtimeUrl,
            )
        } ?: InnerTube.PlaybackTrackingResolution(InnerTube.PlayerTrackingStatus.NO_TRACKING)

    suspend fun sendTrackingPing(
        baseUrl: String,
        params: Map<String, String>,
        authUser: String,
    ): InnerTube.TrackingPingResult
}

/**
 * Serializes `playbackTracking` -> `stats/playback` -> `stats/watchtime` per `cpn` session so
 * watchtime intervals are never dropped while waiting for the start URLs, never blindly retried
 * on ambiguous responses, and always cancelled immediately on permission/account loss.
 */
internal class YtmHistoryDispatcher(
    private val transportProvider: () -> YtmTrackingTransport?,
    private val permissionsProvider: () -> PermissionSnapshot,
    private val scope: CoroutineScope,
    private val trackingTimeoutMs: Long = DEFAULT_TRACKING_TIMEOUT_MS,
    private val pingTimeoutMs: Long = DEFAULT_PING_TIMEOUT_MS,
    private val maxPendingPerSession: Int = DEFAULT_MAX_PENDING_PER_SESSION,
    private val maxActiveSessions: Int = DEFAULT_MAX_ACTIVE_SESSIONS,
    private val maxRecords: Int = DEFAULT_MAX_RECORDS,
    private val onTerminalEvent: (kind: DispatchKind, state: DispatchState, httpCode: Int, reason: String) -> Unit = { _, _, _, _ -> },
    private val onTerminalDetail: ((stage: String, kind: DispatchKind, state: DispatchState, httpCode: Int, reason: String, videoId: String) -> Unit)? = null,
) {
    private data class SessionContext(
        val epoch: Long,
        val accountKey: String,
        val authUser: String,
    )

    private class SessionState(
        val cpn: String,
        val videoId: String,
        val context: SessionContext,
    ) {
        val queue = ArrayDeque<YtmHistoryRules.Action>()
        var tracking: InnerTube.PlaybackTracking? = null
        var worker: Job? = null
        var terminated = false
        var startSettled = false
        var watchtimeMissing = false
    }

    private val lock = Any()
    private val sessions = LinkedHashMap<String, SessionState>()
    private val records = ArrayDeque<DispatchRecord>()

    fun dispatch(actions: List<YtmHistoryRules.Action>) {
        if (actions.isEmpty()) return
        for (a in actions) {
            when (a) {
                YtmHistoryRules.Action.Reset -> cancelAll()
                is YtmHistoryRules.Action.StartPlayback -> enqueueStart(a)
                is YtmHistoryRules.Action.Watchtime -> enqueueWatchtime(a)
            }
        }
    }

    fun cancelAll() {
        val jobs = synchronized(lock) {
            val copy = sessions.values.mapNotNull { it.worker }
            sessions.values.forEach {
                it.terminated = true
                it.queue.clear()
            }
            sessions.clear()
            copy
        }
        jobs.forEach { it.cancel() }
    }

    suspend fun awaitIdle(timeoutMs: Long = 1_500L) {
        val jobs = synchronized(lock) { sessions.values.mapNotNull { it.worker } }
        if (jobs.isEmpty()) return
        withTimeoutOrNull(timeoutMs) {
            jobs.forEach { it.join() }
        }
    }

    fun activeSessionCount(): Int = synchronized(lock) { sessions.size }

    fun snapshotRecords(): List<DispatchRecord> = synchronized(lock) { records.toList() }

    fun clearRecords() = synchronized(lock) { records.clear() }

    private fun record(entry: DispatchRecord) {
        synchronized(lock) {
            records.addLast(entry)
            while (records.size > maxRecords) records.removeFirst()
        }
        if (entry.state == DispatchState.ACKED ||
            entry.state == DispatchState.REJECTED ||
            entry.state == DispatchState.UNKNOWN
        ) {
            val cleanReason = sanitizeDispatchTelemetryReason(entry.detail)
            onTerminalEvent(
                entry.kind,
                entry.state,
                entry.httpCode,
                cleanReason,
            )
            onTerminalDetail?.invoke(
                entry.stage,
                entry.kind,
                entry.state,
                entry.httpCode,
                cleanReason,
                entry.videoId,
            )
        }
    }

    private fun enqueueStart(action: YtmHistoryRules.Action.StartPlayback) {
        val perm = permissionsProvider()
        if (!perm.allowed) {
            cancelAll()
            return
        }
        val authUser = InnerTube.sanitizeAuthUser(perm.authUser)
        val ctx = SessionContext(perm.epoch, perm.accountKey, authUser)
        val evicted: Job?
        val toStart: SessionState
        synchronized(lock) {
            // Evict oldest active session if bounded capacity is exceeded.
            evicted = if (sessions.size >= maxActiveSessions && !sessions.containsKey(action.cpn)) {
                val oldestKey = sessions.keys.firstOrNull()
                oldestKey?.let { key ->
                    sessions.remove(key)?.also {
                        it.terminated = true
                        it.queue.clear()
                    }?.worker
                }
            } else null

            val existing = sessions[action.cpn]
            if (existing != null) {
                toStart = existing
            } else {
                toStart = SessionState(action.cpn, action.videoId, ctx)
                sessions[action.cpn] = toStart
            }
            if (!toStart.terminated && !toStart.startSettled) {
                toStart.queue.addLast(action)
                record(DispatchRecord(action.cpn, action.videoId, DispatchKind.START_PLAYBACK, DispatchState.CREATED, authUser = authUser))
                ensureWorkerLocked(toStart)
            }
        }
        evicted?.cancel()
    }

    private fun enqueueWatchtime(action: YtmHistoryRules.Action.Watchtime) {
        val perm = permissionsProvider()
        if (!perm.allowed) {
            cancelAll()
            return
        }
        synchronized(lock) {
            val session = sessions[action.cpn] ?: return
            if (session.terminated) return
            if (session.context.epoch != perm.epoch ||
                session.context.accountKey != perm.accountKey ||
                session.context.authUser != InnerTube.sanitizeAuthUser(perm.authUser)
            ) {
                removeAndTerminateLocked(action.cpn)?.cancel()
                return
            }
            // Keep pending queue bounded while preferring to retain StartPlayback and final watchtime.
            while (session.queue.size >= maxPendingPerSession) {
                val dropIdx = session.queue.indexOfFirst { it is YtmHistoryRules.Action.Watchtime && !it.isFinal }
                if (dropIdx >= 0) {
                    val tmp = ArrayList(session.queue)
                    tmp.removeAt(dropIdx)
                    session.queue.clear()
                    tmp.forEach(session.queue::addLast)
                } else {
                    break
                }
            }
            if (session.queue.size < maxPendingPerSession || action.isFinal) {
                session.queue.addLast(action)
                record(
                    DispatchRecord(
                        cpn = action.cpn,
                        videoId = action.videoId,
                        kind = DispatchKind.WATCHTIME,
                        state = DispatchState.CREATED,
                        authUser = session.context.authUser,
                    ),
                )
                ensureWorkerLocked(session)
            }
        }
    }

    private fun ensureWorkerLocked(session: SessionState) {
        if (session.worker?.isActive == true || session.terminated) return
        session.worker = scope.launch {
            drainSession(session)
        }
    }

    private fun removeAndTerminateLocked(cpn: String): Job? {
        val s = sessions.remove(cpn) ?: return null
        s.terminated = true
        s.queue.clear()
        return s.worker
    }

    private fun stillAllowed(ctx: SessionContext): Boolean {
        val perm = permissionsProvider()
        return perm.allowed &&
            perm.epoch == ctx.epoch &&
            perm.accountKey == ctx.accountKey &&
            InnerTube.sanitizeAuthUser(perm.authUser) == ctx.authUser
    }

    private suspend fun drainSession(session: SessionState) {
        while (true) {
            val next = synchronized(lock) {
                if (session.terminated || session.queue.isEmpty()) {
                    session.worker = null
                    return@synchronized null
                }
                session.queue.removeFirst()
            } ?: return

            if (!stillAllowed(session.context)) {
                synchronized(lock) { removeAndTerminateLocked(session.cpn) }
                return
            }

            try {
                when (next) {
                    is YtmHistoryRules.Action.StartPlayback -> processStart(session, next)
                    is YtmHistoryRules.Action.Watchtime -> processWatchtime(session, next)
                    YtmHistoryRules.Action.Reset -> {
                        synchronized(lock) { removeAndTerminateLocked(session.cpn) }
                        return
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignedOut) {
                val kind = if (next is YtmHistoryRules.Action.StartPlayback) DispatchKind.START_PLAYBACK else DispatchKind.WATCHTIME
                record(DispatchRecord(session.cpn, session.videoId, kind, DispatchState.REJECTED, 401, "signed_out", session.context.authUser))
                synchronized(lock) { removeAndTerminateLocked(session.cpn) }
                return
            } catch (e: IOException) {
                val kind = if (next is YtmHistoryRules.Action.StartPlayback) DispatchKind.START_PLAYBACK else DispatchKind.WATCHTIME
                record(DispatchRecord(session.cpn, session.videoId, kind, DispatchState.UNKNOWN, 0, e.javaClass.simpleName, session.context.authUser))
                // Never blindly retry ambiguous IO errors; terminate only if start URL resolution failed.
                if (next is YtmHistoryRules.Action.StartPlayback && session.tracking == null) {
                    synchronized(lock) { removeAndTerminateLocked(session.cpn) }
                    return
                }
            } catch (t: Throwable) {
                val kind = if (next is YtmHistoryRules.Action.StartPlayback) DispatchKind.START_PLAYBACK else DispatchKind.WATCHTIME
                record(DispatchRecord(session.cpn, session.videoId, kind, DispatchState.REJECTED, 0, t.javaClass.simpleName, session.context.authUser))
                if (next is YtmHistoryRules.Action.StartPlayback) {
                    synchronized(lock) { removeAndTerminateLocked(session.cpn) }
                    return
                }
            }
        }
    }

    private suspend fun processStart(session: SessionState, action: YtmHistoryRules.Action.StartPlayback) {
        val transport = transportProvider()
        if (transport == null) {
            record(DispatchRecord(action.cpn, action.videoId, DispatchKind.START_PLAYBACK, DispatchState.REJECTED, 0, "no_transport", session.context.authUser))
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        record(DispatchRecord(action.cpn, action.videoId, DispatchKind.START_PLAYBACK, DispatchState.SENT, authUser = session.context.authUser))

        val resolution = withTimeoutOrNull(trackingTimeoutMs) {
            transport.resolvePlaybackTracking(action.videoId, action.cpn, session.context.authUser)
        }
        if (resolution == null) {
            // A slow player answer is a timeout, not a missing tracking block: drop pending
            // watchtime cleanly and never blindly retry.
            record(DispatchRecord(action.cpn, action.videoId, DispatchKind.START_PLAYBACK, DispatchState.REJECTED, 0, "timeout", session.context.authUser, stage = "resolve"))
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        if (!stillAllowed(session.context)) {
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        val tracking = resolution.tracking
        if (tracking == null && !resolution.isPartial) {
            // Concrete reason (invalid id, empty cpn, playability, no tracking, missing/unsafe URL).
            val baseReason = InnerTube.playerTrackingReason(resolution)
            val fullReason = if (resolution.playabilityReason.isNotBlank()) "${baseReason}_${resolution.playabilityReason}" else baseReason
            record(
                DispatchRecord(
                    action.cpn,
                    action.videoId,
                    DispatchKind.START_PLAYBACK,
                    DispatchState.REJECTED,
                    resolution.httpCode,
                    fullReason,
                    session.context.authUser,
                    stage = "resolve",
                ),
            )
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        synchronized(lock) {
            if (session.terminated) return
            session.tracking = tracking
            session.watchtimeMissing = tracking == null
            session.startSettled = true
        }

        val res = withTimeoutOrNull(pingTimeoutMs) {
            transport.sendTrackingPing(
                baseUrl = if (tracking != null) tracking.playbackUrl else requireNotNull(resolution.playbackUrl),
                params = mapOf(
                    "cpn" to action.cpn,
                    "docid" to action.videoId,
                    "ver" to "2",
                    "ns" to "yt",
                    "c" to "WEB_REMIX",
                    "cmt" to YtmHistoryRules.fmtSec(action.positionSec),
                ),
                authUser = session.context.authUser,
            )
        } ?: InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.NETWORK_UNKNOWN, 0, "timeout")

        // Partial answer: one real playback ping, the absent watchtime is stated (never faked),
        // and the session closes safely instead of waiting for intervals it cannot report.
        applyPingResult(
            session = session,
            kind = DispatchKind.START_PLAYBACK,
            res = res,
            isFinal = false,
            reasonOverride = if (tracking == null) "watchtime_missing" else null,
            closeSession = tracking == null,
        )
    }

    private suspend fun processWatchtime(session: SessionState, action: YtmHistoryRules.Action.Watchtime) {
        if (synchronized(lock) { session.watchtimeMissing }) {
            record(DispatchRecord(action.cpn, action.videoId, DispatchKind.WATCHTIME, DispatchState.REJECTED, 0, "watchtime_missing", session.context.authUser))
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        val tr = synchronized(lock) { session.tracking }
        if (tr == null) {
            record(DispatchRecord(action.cpn, action.videoId, DispatchKind.WATCHTIME, DispatchState.REJECTED, 0, "missing_tracking", session.context.authUser))
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        val transport = transportProvider()
        if (transport == null) {
            record(DispatchRecord(action.cpn, action.videoId, DispatchKind.WATCHTIME, DispatchState.REJECTED, 0, "no_transport", session.context.authUser))
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
            return
        }
        record(DispatchRecord(action.cpn, action.videoId, DispatchKind.WATCHTIME, DispatchState.SENT, authUser = session.context.authUser))

        val res = withTimeoutOrNull(pingTimeoutMs) {
            transport.sendTrackingPing(
                baseUrl = tr.watchtimeUrl,
                params = buildMap {
                    put("cpn", action.cpn)
                    put("docid", action.videoId)
                    put("ver", "2")
                    put("ns", "yt")
                    put("c", "WEB_REMIX")
                    put("st", YtmHistoryRules.fmtSec(action.startSec))
                    put("et", YtmHistoryRules.fmtSec(action.endSec))
                    put("cmt", YtmHistoryRules.fmtSec(action.currentSec))
                    if (action.isFinal) put("final", "1")
                },
                authUser = session.context.authUser,
            )
        } ?: InnerTube.TrackingPingResult(InnerTube.TrackingPingStatus.NETWORK_UNKNOWN, 0, "timeout")

        applyPingResult(session, DispatchKind.WATCHTIME, res, isFinal = action.isFinal)
    }

    private fun applyPingResult(
        session: SessionState,
        kind: DispatchKind,
        res: InnerTube.TrackingPingResult,
        isFinal: Boolean,
        reasonOverride: String? = null,
        closeSession: Boolean = false,
    ) {
        val state = when (res.status) {
            InnerTube.TrackingPingStatus.ACKED -> DispatchState.ACKED
            InnerTube.TrackingPingStatus.AUTH_REJECTED,
            InnerTube.TrackingPingStatus.RATE_LIMITED,
            InnerTube.TrackingPingStatus.CLIENT_REJECTED,
            InnerTube.TrackingPingStatus.INVALID_URL,
            -> DispatchState.REJECTED
            InnerTube.TrackingPingStatus.SERVER_UNKNOWN,
            InnerTube.TrackingPingStatus.NETWORK_UNKNOWN,
            -> DispatchState.UNKNOWN
        }
        record(
            DispatchRecord(
                session.cpn,
                session.videoId,
                kind,
                state,
                res.httpCode,
                reasonOverride ?: res.detail,
                session.context.authUser,
            ),
        )

        // On explicit rejection (401/403/429/4xx/invalid URL), after final watchtime, or when a
        // partial (playback-only) answer was the last thing this session could report: clean up.
        // Ambiguous 5xx/timeout/network errors are NEVER blindly retried.
        val shouldTerminate = closeSession || isFinal || state == DispatchState.REJECTED
        if (shouldTerminate) {
            synchronized(lock) { removeAndTerminateLocked(session.cpn) }
        }
    }

    companion object {
        internal const val DEFAULT_TRACKING_TIMEOUT_MS = 10_000L
        internal const val DEFAULT_PING_TIMEOUT_MS = 10_000L
        internal const val DEFAULT_MAX_PENDING_PER_SESSION = 32
        internal const val DEFAULT_MAX_ACTIVE_SESSIONS = 4
        internal const val DEFAULT_MAX_RECORDS = 64
    }
}

/**
 * Sanitizes a dispatch failure/outcome reason into a short anonymized token with zero URLs,
 * query strings, hosts, or account/track identifiers.
 */
internal fun sanitizeDispatchTelemetryReason(raw: String): String {
    if (raw.isBlank()) return ""
    val lower = raw.trim().lowercase(Locale.US)
    if (lower.contains("://") || lower.contains("youtube.com") || lower.contains("google") || lower.contains("?")) {
        return "redacted"
    }
    return lower.replace(Regex("[^a-z0-9_]"), "_").take(40).trim('_')
}

/**
 * Reports real YouTube Music playback to the signed-in account's Watch History when allowed.
 * - Covers online YTM audio streams, YTM clips, and downloaded YTM files while online.
 * - Never replays offline/airplane-mode backlogs and never sends Spotify tracks to YouTube.
 * - Does not claim to know YouTube's server-side Watch History pause state (no client signal exists).
 */
object YtmHistorySync {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val rules = YtmHistoryRules()
    @Volatile private var activeAccountKey: String = ""

    private val dispatcher = YtmHistoryDispatcher(
        transportProvider = {
            val yt = runCatching { YtmSessionManager.api }.getOrNull() ?: return@YtmHistoryDispatcher null
            object : YtmTrackingTransport {
                override suspend fun playbackTracking(
                    videoId: String,
                    cpn: String,
                    authUser: String,
                ): InnerTube.PlaybackTracking? = yt.playbackTracking(videoId, cpn, authUser)

                override suspend fun resolvePlaybackTracking(
                    videoId: String,
                    cpn: String,
                    authUser: String,
                ): InnerTube.PlaybackTrackingResolution = yt.resolvePlaybackTracking(videoId, cpn, authUser)

                override suspend fun sendTrackingPing(
                    baseUrl: String,
                    params: Map<String, String>,
                    authUser: String,
                ): InnerTube.TrackingPingResult = yt.sendTrackingPingResult(baseUrl, params, authUser)
            }
        },
        permissionsProvider = ::readPermissions,
        scope = scope,
        onTerminalDetail = { stage, kind, state, httpCode, reason, videoId ->
            runCatching {
                Logbook.event(
                    category = "history",
                    stage = stage,
                    catalog = "ytm",
                    trackIdOrAlias = videoId,
                    decision = state.name.lowercase(Locale.US),
                    reason = reason,
                    metrics = mapOf(
                        "kind" to kind.name.lowercase(Locale.US),
                        "http" to httpCode.toString(),
                    ),
                )
            }
        },
    )

    internal var onlineProviderForTests: (() -> Boolean)? = null

    internal fun readPermissions(): PermissionSnapshot {
        val signedIn = runCatching { YtmSessionManager.signedIn.value }.getOrDefault(false)
        val accountKey = runCatching { YtmSessionManager.accountKey.value.orEmpty() }.getOrDefault("")
        val epoch = runCatching { YtmSessionManager.sessionEpoch }.getOrDefault(0L)
        val authUser = runCatching { InnerTube.sanitizeAuthUser(YtmSessionManager.authUser.value) }.getOrDefault("0")
        val online = onlineProviderForTests?.invoke() ?: if (NetworkMonitor.isInitialized) {
            NetworkMonitor.isYtmEffectivelyOnline
        } else {
            runCatching { OfflineStore.isOnline(Graph.app) }.getOrDefault(false)
        }
        return PermissionSnapshot(
            signedIn = signedIn,
            online = online,
            syncEnabled = runCatching { YtmHistorySyncPref.on }.getOrDefault(true),
            privateSession = ListenHistory.privateSession,
            dataSaver = runCatching { DataSaver.active }.getOrDefault(false),
            epoch = epoch,
            accountKey = accountKey,
            authUser = authUser,
        )
    }

    private fun extractVideoId(catalog: ListeningCatalog, trackKey: String): String =
        if (catalog == ListeningCatalog.YTM) {
            trackKey.removePrefix("ytmusic:track:").substringBefore('|').trim()
        } else ""

    private fun checkAccountBoundary(perm: PermissionSnapshot) {
        val compositeKey = "${perm.epoch}:${perm.accountKey}:${perm.authUser}"
        if (compositeKey != activeAccountKey) {
            activeAccountKey = compositeKey
            reset()
        }
    }

    /**
     * Backward-compatible tick entrypoint (prefer [onActualProgress] from the lightweight player ticker
     * with real `exo.isPlaying`, not `playWhenReady`).
     */
    fun onTick(
        catalog: ListeningCatalog,
        trackKey: String,
        isPlaying: Boolean,
        isBuffering: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) = onActualProgress(
        catalog = catalog,
        trackKey = trackKey,
        actuallyPlaying = isPlaying,
        isBuffering = isBuffering,
        audioSuppressed = false,
        positionMs = positionMs,
        durationMs = durationMs,
    )

    /**
     * Lightweight actual-progress tick for the active session, driven by the player's
     * playback ticker (works when minimized, decoupled from UI recomposition and video).
     * Pass [actuallyPlaying] = real audible playback (e.g. `exo.isPlaying`, NOT `playWhenReady`).
     */
    fun onActualProgress(
        catalog: ListeningCatalog,
        trackKey: String,
        actuallyPlaying: Boolean,
        isBuffering: Boolean,
        audioSuppressed: Boolean = false,
        positionMs: Long,
        durationMs: Long,
    ) {
        val perm = readPermissions()
        checkAccountBoundary(perm)
        val rawVid = extractVideoId(catalog, trackKey)
        val actions = synchronized(lock) {
            rules.onActualProgress(
                catalog = catalog,
                rawVideoId = rawVid,
                actuallyPlaying = actuallyPlaying,
                isBuffering = isBuffering,
                audioSuppressed = audioSuppressed,
                positionMs = positionMs,
                durationMs = durationMs,
                syncEnabled = perm.syncEnabled,
                privateSession = perm.privateSession,
                dataSaver = perm.dataSaver,
                online = perm.signedIn && perm.online,
                elapsedNowMs = SystemClock.elapsedRealtime(),
            )
        }
        dispatcher.dispatch(actions)
    }

    /**
     * Reports outgoing track A's actual final position right before switching to B
     * (or on queue end / stop / seek-before-switch with [isFinal] = false).
     * Uses the real measured position from the player transition event, never wall-clock guesswork.
     */
    fun onTrackLeaving(
        catalog: ListeningCatalog,
        trackKey: String,
        finalPositionMs: Long,
        durationMs: Long,
        wasActuallyPlaying: Boolean,
        isFinal: Boolean = true,
    ) {
        val perm = readPermissions()
        checkAccountBoundary(perm)
        val rawVid = extractVideoId(catalog, trackKey)
        val actions = synchronized(lock) {
            rules.onTrackLeaving(
                catalog = catalog,
                rawVideoId = rawVid,
                finalPositionMs = finalPositionMs,
                durationMs = durationMs,
                wasActuallyPlaying = wasActuallyPlaying,
                syncEnabled = perm.syncEnabled,
                privateSession = perm.privateSession,
                dataSaver = perm.dataSaver,
                online = perm.signedIn && perm.online,
                elapsedNowMs = SystemClock.elapsedRealtime(),
                isFinal = isFinal,
            )
        }
        dispatcher.dispatch(actions)
    }

    fun flush() {
        val perm = readPermissions()
        checkAccountBoundary(perm)
        if (!perm.allowed) {
            reset()
            return
        }
        val actions = synchronized(lock) { rules.flush(final = true).also { rules.reset() } }
        dispatcher.dispatch(actions)
    }

    suspend fun flushAndWait(timeoutMs: Long = 1_500L) {
        flush()
        dispatcher.awaitIdle(timeoutMs)
    }

    fun reset() {
        synchronized(lock) {
            rules.reset()
        }
        dispatcher.cancelAll()
    }
}
