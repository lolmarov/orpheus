package com.music.spotui.data.offline

import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.video.InterruptibleHttp
import com.music.spotui.video.YouTubeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import com.music.spotui.extensions.MediaHttp
import java.util.concurrent.ConcurrentHashMap

/** Download keys of YouTube Music tracks ("ytm:<videoId>"): never a Spotify track id. */
internal const val YTM_PREFIX = "ytm:"

internal fun isYtmKey(id: String): Boolean = id.startsWith(YTM_PREFIX)

internal fun ytmKeyOf(song: SongsModel): String? =
    song.url.takeIf { it.startsWith("ytmusic:track:") }
        ?.removePrefix("ytmusic:track:")
        ?.substringBefore('|')
        ?.takeIf { it.isNotBlank() }
        ?.let { "$YTM_PREFIX$it" }
        ?: song.spotifyTrackId.takeIf { isYtmKey(it) }

/** Unified offline download key: episode key, `ytm:<videoId>`, or Spotify track id. */
internal fun downloadKeyOf(song: SongsModel): String =
    episodeKeyOf(song) ?: ytmKeyOf(song) ?: song.spotifyTrackId

/** Visible P1 alert categories for mass FLAC misses/failures. */
enum class FlacAlertKind {
    AUTH_REQUIRED,
    MASS_TECHNICAL_FAILURE,
    TEN_CONSECUTIVE_WITHOUT_FLAC,
}

data class FlacAlert(
    val kind: FlacAlertKind,
    val headline: String,
    val detail: String,
    val dominantReason: FlacMissReason,
    val affectedTrackIds: Set<String>,
    val strictMode: Boolean = false,
)

data class FlacSessionSummary(
    val flacCount: Int = 0,
    val compressedCount: Int = 0,
    val compressedByCodec: Map<String, Int> = emptyMap(),
    val unavailableCount: Int = 0,
    val affectedTrackIds: Set<String> = emptySet(),
    val skippedTrackIds: Set<String> = emptySet(),
    val alert: FlacAlert? = null,
    val dismissed: Boolean = false,
    val restored: Boolean = false,
    val lastCheckMessage: String? = null,
) {
    val hasAnyActivity: Boolean get() = flacCount > 0 || compressedCount > 0 || unavailableCount > 0 || alert != null
    val visibleAlert: FlacAlert? get() = if (dismissed) null else alert
}

data class FlacMonitorUpdate(
    val summary: FlacSessionSummary,
    val alert: FlacAlert?,
    val shouldPostNotification: Boolean,
)

/** Decision when FLAC was not obtained for a track download. */
enum class FlacFallbackDecision {
    ALLOW_LOSSY_FALLBACK,
    SKIP_STRICT,
    PARK_FOR_OUTAGE,
}

/** Consolidated batch alert state for tracks whose FLAC availability could not be verified due to an outage. */
data class FlacOutageBatch(
    val parkedTrackIds: Set<String>,
    val dominantReason: FlacMissReason,
    val strictMode: Boolean,
    val updatedAtMs: Long,
) {
    val count: Int get() = parkedTrackIds.size
    val canDownloadLossy: Boolean get() = !strictMode && parkedTrackIds.isNotEmpty()
    val bannerMessage: String
        get() = "Не удалось проверить FLAC для $count треков. Остальные продолжают скачиваться"
}

/**
 * Pure, thread-safe coordinator for tracks parked during a FLAC check outage.
 * Guarantees ONE consolidated alert state instead of silent AAC downgrades or per-track alert spam.
 */
class FlacOutageBatchTracker {
    private val lock = Any()
    private val parked = LinkedHashMap<String, OfflineDownloader.Request>()
    private val reasons = LinkedHashMap<String, FlacMissReason>()
    private val retryOnRecovery = LinkedHashMap<String, OfflineDownloader.Request>()
    private var strictMode: Boolean = false
    private val _state = MutableStateFlow<FlacOutageBatch?>(null)
    val state: StateFlow<FlacOutageBatch?> = _state.asStateFlow()

    fun park(
        request: OfflineDownloader.Request,
        reason: FlacMissReason,
        strictMode: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): FlacOutageBatch = synchronized(lock) {
        this.strictMode = strictMode
        parked[request.trackId] = request.copy(allowLossyOverride = false)
        reasons[request.trackId] = reason
        retryOnRecovery.remove(request.trackId)
        publishLocked(nowMs)!!
    }

    fun onTrackSucceeded(trackId: String, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        val removedParked = parked.remove(trackId) != null
        reasons.remove(trackId)
        retryOnRecovery.remove(trackId)
        if (removedParked) publishLocked(nowMs)
    }

    fun remove(trackId: String, nowMs: Long = System.currentTimeMillis()) = synchronized(lock) {
        val removedParked = parked.remove(trackId) != null
        reasons.remove(trackId)
        retryOnRecovery.remove(trackId)
        if (removedParked) publishLocked(nowMs)
    }

    /** Moves currently parked tracks into the recovery-retry set and dismisses the banner. */
    fun scheduleRetryLater(): Int = synchronized(lock) {
        if (parked.isEmpty()) return 0
        val count = parked.size
        retryOnRecovery.putAll(parked)
        parked.clear()
        reasons.clear()
        _state.value = null
        count
    }

    /** Drains tracks queued for retry once FLAC recovers. */
    fun drainRetryOnRecovery(): List<OfflineDownloader.Request> = synchronized(lock) {
        if (retryOnRecovery.isEmpty()) return emptyList()
        val list = retryOnRecovery.values.toList()
        retryOnRecovery.clear()
        list
    }

    fun deferredRetryCount(): Int = synchronized(lock) { retryOnRecovery.size }

    /** Drains currently parked tracks for immediate FLAC retry. */
    fun drainParkedForFlacRetry(): List<OfflineDownloader.Request> = synchronized(lock) {
        if (parked.isEmpty()) return emptyList()
        val list = parked.values.toList()
        parked.clear()
        reasons.clear()
        _state.value = null
        list
    }

    /**
     * Explicitly converts parked tracks to lossy AAC/Opus fallback ONLY when NOT in strict FLAC-only mode.
     * In strict mode, returns empty list and leaves state untouched.
     */
    fun takeParkedForLossyFallback(currentStrictMode: Boolean): List<OfflineDownloader.Request> = synchronized(lock) {
        if (currentStrictMode || strictMode || parked.isEmpty()) return emptyList()
        val list = parked.values.map {
            it.copy(
                allowLossyOverride = true,
                originReason = OfflineOriginReason.RETRY.name,
            )
        }
        parked.clear()
        reasons.clear()
        _state.value = null
        list
    }

    fun dismiss() = synchronized(lock) {
        _state.value = null
    }

    fun clear() = synchronized(lock) {
        parked.clear()
        reasons.clear()
        retryOnRecovery.clear()
        strictMode = false
        _state.value = null
    }

    private fun publishLocked(nowMs: Long): FlacOutageBatch? {
        if (parked.isEmpty()) {
            _state.value = null
            return null
        }
        val dominant = reasons.values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            ?: FlacMissReason.SERVER_DOWN
        val batch = FlacOutageBatch(
            parkedTrackIds = parked.keys.toSet(),
            dominantReason = dominant,
            strictMode = strictMode,
            updatedAtMs = nowMs,
        )
        _state.value = batch
        return batch
    }
}

/**
 * Pure, thread-safe P1 FLAC failure & batch summary state machine:
 * - 3 consecutive technical failures across DISTINCT tracks on working network -> alert ONCE
 * - Same-track retries do NOT increment failure streak
 * - All providers requiring auth -> immediate alert
 * - 10 consecutive distinct tracks with 0 FLAC and no confirmed technical cause -> cautious warning
 * - Recovery on verified FLAC clears warning while keeping affected tracks upgradeable
 */
class FlacHealthMonitor(
    private val windowMs: Long = 15 * 60_000L,
) {
    private data class TrackOutcome(
        val savedFile: Boolean,
        val isFlac: Boolean,
        val codecLabel: String?,
        val missReason: FlacMissReason,
    )

    private val lock = Any()
    private val outcomes = LinkedHashMap<String, TrackOutcome>()
    private val consecutiveTechFailIds = LinkedHashSet<String>()
    private val consecutiveNoFlacIds = LinkedHashSet<String>()
    private val techReasons = LinkedHashMap<String, FlacMissReason>()
    private var lastOutcomeAtMs: Long = 0L
    private var activeAlert: FlacAlert? = null
    private var dismissed: Boolean = false
    private var restored: Boolean = false
    private var notifiedAlertKind: FlacAlertKind? = null
    private var lastCheckMessage: String? = null

    fun record(
        trackId: String,
        savedFile: Boolean,
        isFlac: Boolean,
        codecLabel: String?,
        missReason: FlacMissReason,
        allProvidersRequireAuth: Boolean = false,
        networkWorking: Boolean = true,
        strictMode: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): FlacMonitorUpdate = synchronized(lock) {
        val normalizedCodec = codecLabel?.trim()?.uppercase()?.takeIf { it.isNotBlank() }
        outcomes[trackId] = TrackOutcome(
            savedFile = savedFile,
            isFlac = isFlac,
            codecLabel = normalizedCodec,
            missReason = if (isFlac) FlacMissReason.NONE else missReason,
        )

        if (isFlac) {
            consecutiveTechFailIds.clear()
            consecutiveNoFlacIds.clear()
            techReasons.clear()
            lastOutcomeAtMs = nowMs
            if (activeAlert != null) {
                activeAlert = null
                dismissed = false
                restored = true
                notifiedAlertKind = null
            }
            val snap = buildSummaryLocked()
            return FlacMonitorUpdate(snap, snap.visibleAlert, shouldPostNotification = false)
        }

        if (!networkWorking || missReason == FlacMissReason.OFFLINE) {
            val snap = buildSummaryLocked()
            return FlacMonitorUpdate(snap, snap.visibleAlert, shouldPostNotification = false)
        }

        if (lastOutcomeAtMs > 0L && nowMs - lastOutcomeAtMs > windowMs) {
            consecutiveTechFailIds.clear()
            consecutiveNoFlacIds.clear()
            techReasons.clear()
        }
        lastOutcomeAtMs = nowMs

        consecutiveNoFlacIds += trackId
        if (missReason.isTechnicalFailure) {
            consecutiveTechFailIds += trackId
            techReasons[trackId] = missReason
        }

        val affected = outcomes.filterValues { !it.isFlac }.keys.toSet()
        val candidateAlert: FlacAlert? = when {
            allProvidersRequireAuth -> FlacAlert(
                kind = FlacAlertKind.AUTH_REQUIRED,
                headline = "Требуется вход в источник FLAC",
                detail = if (strictMode) "Треки без FLAC пропущены. Проверьте вход в расширении."
                else "Сжатые копии доступны без сети. Проверьте вход в расширении.",
                dominantReason = FlacMissReason.AUTH_REQUIRED,
                affectedTrackIds = affected,
                strictMode = strictMode,
            )
            consecutiveTechFailIds.size >= 3 -> {
                val dominant = techReasons.values.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: missReason
                FlacAlert(
                    kind = FlacAlertKind.MASS_TECHNICAL_FAILURE,
                    headline = "Источник FLAC не отвечает",
                    detail = if (strictMode) "Несколько треков не получили FLAC и были пропущены."
                    else "Несколько запросов FLAC завершились с ошибкой. Сохранены сжатые копии.",
                    dominantReason = dominant,
                    affectedTrackIds = affected,
                    strictMode = strictMode,
                )
            }
            consecutiveNoFlacIds.size >= 10 && activeAlert == null -> FlacAlert(
                kind = FlacAlertKind.TEN_CONSECUTIVE_WITHOUT_FLAC,
                headline = "Последние 10 треков сохранены без FLAC",
                detail = if (strictMode) "Причина не подтверждена. Проверьте источник перед повтором."
                else "Причина не подтверждена. Можно проверить источник или оставить сжатые копии.",
                dominantReason = missReason,
                affectedTrackIds = affected,
                strictMode = strictMode,
            )
            else -> activeAlert?.copy(affectedTrackIds = affected, strictMode = strictMode)
        }

        var shouldNotify = false
        if (candidateAlert != null) {
            val escalated = activeAlert == null || candidateAlert.kind.ordinal < activeAlert!!.kind.ordinal
            if (escalated) {
                dismissed = false
                restored = false
            }
            activeAlert = candidateAlert
            if (!dismissed && notifiedAlertKind != candidateAlert.kind) {
                notifiedAlertKind = candidateAlert.kind
                shouldNotify = true
            }
        }
        val snap = buildSummaryLocked()
        FlacMonitorUpdate(snap, snap.visibleAlert, shouldPostNotification = shouldNotify)
    }

    fun dismissAlert(): FlacSessionSummary = synchronized(lock) {
        dismissed = true
        buildSummaryLocked()
    }

    fun setCheckMessage(message: String?): FlacSessionSummary = synchronized(lock) {
        lastCheckMessage = message
        buildSummaryLocked()
    }

    fun clear(): FlacSessionSummary = synchronized(lock) {
        outcomes.clear()
        consecutiveTechFailIds.clear()
        consecutiveNoFlacIds.clear()
        techReasons.clear()
        lastOutcomeAtMs = 0L
        activeAlert = null
        dismissed = false
        restored = false
        notifiedAlertKind = null
        lastCheckMessage = null
        buildSummaryLocked()
    }

    fun state(): FlacSessionSummary = synchronized(lock) { buildSummaryLocked() }

    private fun buildSummaryLocked(): FlacSessionSummary {
        var flac = 0
        var compressed = 0
        var unavailable = 0
        val codecs = LinkedHashMap<String, Int>()
        val affected = LinkedHashSet<String>()
        val skipped = LinkedHashSet<String>()
        for ((id, o) in outcomes) {
            when {
                o.isFlac -> flac++
                o.savedFile -> {
                    compressed++
                    affected += id
                    val label = o.codecLabel ?: "AUDIO"
                    codecs[label] = (codecs[label] ?: 0) + 1
                }
                else -> {
                    unavailable++
                    affected += id
                    skipped += id
                }
            }
        }
        return FlacSessionSummary(
            flacCount = flac,
            compressedCount = compressed,
            compressedByCodec = codecs.toMap(),
            unavailableCount = unavailable,
            affectedTrackIds = affected.toSet(),
            skippedTrackIds = skipped.toSet(),
            alert = activeAlert,
            dismissed = dismissed,
            restored = restored,
            lastCheckMessage = lastCheckMessage,
        )
    }
}

/**
 * Downloads songs for offline listening. Spotify only gives the track (title, artist,
 * duration, ISRC); where the audio file is, and that it is the right recording, is the job
 * of a `download-source` extension (docs/extensions/API.md §3), which answers the files it
 * has, best first. Orpheus then:
 *
 * 1. fetches the first file that works (a FLAC, a DASH manifest of FLAC frames joined
 *    into one FLAC, or an M4A / MP3);
 * 2. checks what any file must pass, whoever sent it: real, decodable audio whose length
 *    is the song's (Spotify's duration), so a preview or another cut is refused;
 * 3. keeps it encrypted ([OfflineCrypto]), with its cover, in the Downloaded list.
 *
 * No extension giving download files: downloads say to install one. Nothing that fails the
 * check is kept: the song is marked unavailable instead.
 */
object OfflineDownloader {
    private const val TAG = "Offline"
    private const val WORKERS = 2
    private const val MAX_COOLDOWN_WAITS = 5
    private const val RECENT_NET_FAIL_WINDOW_MS = 6_000L
    /**
     * A file may be this much shorter than the song (seconds): more is a preview or a cut. Measured:
     * the same master runs 284 s on YouTube and 290 s on Spotify, because the trims differ, and one
     * recording is 304 s on one compilation and 348 s on the soundtrack it came from — a narrow
     * window refused real copies of the song the user asked for.
     */
    private const val SHORTER_MAX = 6
    /** And this much longer (a longer intro, an outro tag): more is another version. */
    private const val LONGER_MAX = 45

    data class Request(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val albumId: String,
        val durationMs: Long,
        val coverUrl: String,
        /** The quality chosen for this download ([DownloadQuality.name]); empty = the setting. */
        val quality: String = "",
        val flacUpgrade: Boolean = false,
        val originReason: String = "",
        val ownerKey: String = "",
        val allowLossyOverride: Boolean = false,
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", trackId).put("title", title).put("artist", artist)
            .put("album", album).put("albumId", albumId).put("duration", durationMs).put("cover", coverUrl)
            .put("quality", quality)
            .apply { if (flacUpgrade) put("flacUpgrade", true) }
            .apply { if (originReason.isNotBlank()) put("originReason", originReason) }
            .apply { if (ownerKey.isNotBlank()) put("ownerKey", ownerKey) }
            .apply { if (allowLossyOverride) put("allowLossyOverride", true) }

        companion object {
            fun of(s: SongsModel) = Request(
                trackId = downloadKeyOf(s), title = s.title, artist = s.singer, album = s.album,
                albumId = s.albumId, durationMs = s.durationMs.toLong(), coverUrl = app.myspoti.api.resolveYtmCoverUri(s.coverUri, s.url),
            )
            fun fromJson(o: JSONObject) = Request(
                o.getString("id"), o.optString("title"), o.optString("artist"), o.optString("album"),
                o.optString("albumId"), o.optLong("duration"), o.optString("cover"), o.optString("quality"),
                o.optBoolean("flacUpgrade", false),
                o.optString("originReason"),
                o.optString("ownerKey"),
                o.optBoolean("allowLossyOverride", false),
            )
        }
    }

    data class RemoveAllOutcome(
        val storeResult: OfflineStore.RemoveAllResult,
        val collectionsCleared: Boolean,
        val musicQueueEmpty: Boolean,
        val podcastQueueEmpty: Boolean,
        val success: Boolean,
    )

    internal class WriteFailedException(message: String, cause: Throwable? = null) : IOException(message, cause)

    internal class RejectedMediaException(message: String) : IOException(message)

    internal class GatewayUnauthorizedException(message: String) : IOException(message)

    internal class FlacOutageException(
        message: String,
        val missReason: FlacMissReason,
        val sources: List<String> = emptyList(),
        val allAuthRequired: Boolean = false,
    ) : IOException(message)

    private class Unavailable(
        message: String,
        val missReason: FlacMissReason = FlacMissReason.NO_OFFER,
        val allAuthRequired: Boolean = false,
    ) : Exception(message)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Songs queued, downloading, or whose download did not succeed (for the Downloaded list). */
    val requests: SnapshotStateMap<String, Request> = mutableStateMapOf()
    /** Visible P1 FLAC summary & alert state (persisted in-memory across downloads, accessible even if OS notifications are denied). */
    val flacSummary = androidx.compose.runtime.mutableStateOf(FlacSessionSummary())
    private val healthMonitor = FlacHealthMonitor()
    internal val outageTracker = FlacOutageBatchTracker()
    /** Consolidated banner state for tracks parked during a FLAC check outage (never silently downgraded to AAC). */
    val outageBatch: StateFlow<FlacOutageBatch?> = outageTracker.state
    /** Last known request per track id so affected/skipped tracks can be retried or upgraded selectively. */
    private val retryHistory = ConcurrentHashMap<String, Request>()
    /** Tracks explicitly queued for FLAC quality upgrade while keeping their existing compressed file intact. */
    private val flacUpgradeTargets = ConcurrentHashMap<String, Boolean>()
    /** Tracks already attempted for automatic Wi-Fi FLAC upgrade in this session (avoids endless loops on AAC-only releases). */
    private val attemptedFlacUpgradeIds = ConcurrentHashMap.newKeySet<String>()
    internal var wifiUpgradeMeteredOverrideForTests: Boolean? = null
    private val queue = Channel<Request>(Channel.UNLIMITED)
    /** Requests not finished yet, in order (persisted: a restart resumes them). */
    private val pending = LinkedHashMap<String, Request>()
    // Invalidate in-flight reads of a previous queue on stop, account switch or removal.
    private var restoreGeneration = 0L // guarded by pending
    private val running = ConcurrentHashMap<String, Job>()
    /** Requests sitting in [queue] / currently handled by a worker (kept with the pending lock). */
    private val queuedIds = ConcurrentHashMap<String, Request>()
    private val activeIds = ConcurrentHashMap<String, Request>()
    private val recentNetworkFailures = ConcurrentHashMap<String, Pair<Long, Request>>()
    @Volatile private var started = false
    private var workerCount = 0
    @Volatile private var networkPaused = false
    internal var downloadForTests: (suspend (Request) -> OfflineTrack)? = null
    internal var beforeCommitForTests: (suspend () -> Unit)? = null
    /**
     * The user paused the downloads ("Приостановить"): no worker runs, but the queue stays — in
     * memory, in pending.json, and with its FLAC upgrade flags — until [resumeManually] (or the
     * next launch) picks it up. A network change must never clear it.
     */
    internal val pausedState = androidx.compose.runtime.mutableStateOf(false)
    /** Whether the Downloads screen shows "Продолжить" instead of "Приостановить". */
    val isPaused: Boolean get() = pausedState.value

    internal fun isDownloadBlockedByNetworkPolicy(): Boolean {
        if (com.music.spotui.data.DataSaver.active) return true
        val metered = wifiUpgradeMeteredOverrideForTests ?: com.music.spotui.data.DataSaver.metered
        if (!metered) return false
        return runCatching { com.music.spotui.data.preferences.isDownloadWifiOnly(Graph.app) }.getOrDefault(false)
    }

    /** Called when the user switches «Сеть для скачивания» between Any and Wi-Fi only. */
    fun onDownloadNetworkModeChanged() {
        if (pausedState.value || !isOnlineNow() || isDownloadBlockedByNetworkPolicy()) return
        resumePendingQueue()
        maybeSweepWifiFlacUpgrades(trigger = "network_mode")
    }

    private fun hasNetworkNow(): Boolean = runCatching { OfflineStore.hasNetwork(Graph.app) }.getOrDefault(true)

    private fun isOnlineNow(): Boolean = runCatching { OfflineStore.isOnline(Graph.app) }.getOrDefault(true)

    data class ActiveSummary(val remaining: Int, val currentTitle: String?)

    internal fun hasActiveDownloads(): Boolean = synchronized(pending) { pending.isNotEmpty() } || running.isNotEmpty()

    fun activeSummary(): ActiveSummary = synchronized(pending) {
        val current = running.keys.firstNotNullOfOrNull { pending[it]?.title }
            ?: pending.values.firstOrNull()?.title
        ActiveSummary(pending.size, current)
    }

    private fun syncService() {
        runCatching { OfflineDownloadService.sync(Graph.app) }
    }

    private fun start() {
        synchronized(this) {
            if (started && workerCount > 0) return
            started = true
            workerCount = WORKERS
            repeat(WORKERS) {
                scope.launch {
                    try {
                        for (r in queue) {
                            synchronized(pending) { queuedIds.remove(r.trackId, r) }
                            activeIds[r.trackId] = r
                            try {
                                work(r)
                            } catch (e: CancellationException) {
                                if (!currentCoroutineContext().isActive) throw e
                            } catch (t: Throwable) {
                                Log.w(TAG, "worker error on ${r.title}", t)
                            } finally {
                                activeIds.remove(r.trackId, r)
                                maybeResumeAfterWork(r.trackId)
                                syncService()
                            }
                        }
                    } finally {
                        synchronized(this@OfflineDownloader) {
                            workerCount--
                            if (workerCount <= 0) started = false
                        }
                    }
                }
            }
        }
    }

    private fun queueRequest(r: Request) {
        if (queuedIds.putIfAbsent(r.trackId, r) != null) return
        if (queue.trySend(r).isFailure) queuedIds.remove(r.trackId, r)
    }

    private fun drainQueue() {
        while (true) {
            val res = queue.tryReceive()
            if (!res.isSuccess) break
            val r = res.getOrThrow()
            queuedIds.remove(r.trackId, r)
        }
    }

    private fun maybeResumeAfterWork(trackId: String) {
        if (pausedState.value || networkPaused || !isOnlineNow()) return
        val r = synchronized(pending) { pending[trackId] } ?: return
        if (running.containsKey(trackId) || activeIds.containsKey(trackId) || queuedIds.containsKey(trackId)) return
        start()
        queueRequest(r)
        syncService()
    }

    internal fun needsDownload(trackId: String): Boolean =
        !OfflineStore.isDownloaded(trackId) ||
            (flacUpgradeTargets.containsKey(trackId) && OfflineStore.tracks[trackId]?.isFlac != true)

    private fun pruneSatisfiedPendingLocked(): Boolean {
        var pruned = false
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val id = it.next().key
            if (isEpisodeKey(id) || !needsDownload(id)) {
                it.remove()
                flacUpgradeTargets.remove(id)
                pruned = true
            }
        }
        if (pruned) scheduleSavePending()
        return pruned
    }

    private val retryStoreLock = Any()

    private fun outcomeStorageKey(status: OfflineStatus): String? = when (status) {
        OfflineStatus.Failed -> "FAILED"
        OfflineStatus.Unavailable -> "UNAVAILABLE"
        else -> null
    }

    private fun storedOutcome(name: String?): OfflineStatus? = when (name) {
        "FAILED" -> OfflineStatus.Failed
        "UNAVAILABLE" -> OfflineStatus.Unavailable
        else -> null
    }

    private data class PersistedRetryEntry(
        val request: Request,
        val status: OfflineStatus?,
        val missReason: FlacMissReason,
        val notAnswering: String,
        val errorReason: DownloadErrorReason?,
    )

    private fun loadPersistedRetries(): List<PersistedRetryEntry> =
        synchronized(retryStoreLock) {
            OfflineRetryStore.read(OfflineRetryStore.musicFile()).mapNotNull { o ->
                runCatching {
                    val req = Request.fromJson(o)
                    val status = storedOutcome(o.optString("_status").takeIf { it.isNotBlank() })
                    val reason = FlacMissReason.of(o.optString("_reason").takeIf { it.isNotBlank() })
                    val notAnswering = o.optString("_notAnswering").trim()
                    val errorReason = DownloadErrorReason.of(o.optString("_error").takeIf { it.isNotBlank() })
                        ?: inferErrorReason(null, reason, status)
                    PersistedRetryEntry(req, status, reason, notAnswering, errorReason)
                }.getOrNull()
            }
        }

    private fun persistedRetryRequest(trackId: String): Request? =
        loadPersistedRetries().firstOrNull { it.request.trackId == trackId }?.request

    private fun persistRetryRequest(
        r: Request,
        status: OfflineStatus,
        reason: FlacMissReason,
        notAnsweringSources: List<String> = emptyList(),
        errorReason: DownloadErrorReason? = null,
    ) {
        val statusKey = outcomeStorageKey(status) ?: return
        val resolvedError = errorReason ?: inferErrorReason(null, reason, status)
        synchronized(retryStoreLock) {
            val file = OfflineRetryStore.musicFile() ?: return
            val entries = OfflineRetryStore.read(file).associateBy { it.optString("id") }.toMutableMap()
            val obj = r.toJson()
                .put("_status", statusKey)
                .put("_reason", reason.name)
                .put("_error", resolvedError.wireName)
            if (notAnsweringSources.isNotEmpty()) {
                obj.put("_notAnswering", notAnsweringSources.joinToString(", "))
            }
            entries[r.trackId] = obj
            OfflineRetryStore.write(file, entries.values.toList())
        }
    }

    internal fun persistRetryForTests(
        request: Request,
        status: OfflineStatus,
        reason: FlacMissReason,
        notAnswering: List<String> = emptyList(),
        errorReason: DownloadErrorReason,
    ) {
        persistRetryRequest(request, status, reason, notAnswering, errorReason)
    }

    private fun forgetPersistedRetry(trackId: String) {
        synchronized(retryStoreLock) {
            val file = OfflineRetryStore.musicFile() ?: return
            val entries = OfflineRetryStore.read(file).associateBy { it.optString("id") }.toMutableMap()
            if (entries.remove(trackId) != null) OfflineRetryStore.write(file, entries.values.toList())
        }
    }

    private fun clearPersistedRetries() {
        synchronized(retryStoreLock) { OfflineRetryStore.clear(OfflineRetryStore.musicFile()) }
    }

    /** Loads what was waiting when the app last stopped and starts workers once online. */
    fun resumePending() {
        val generation = synchronized(pending) { ++restoreGeneration }
        // Read off the main thread (the app is already drawing): the queue fills a moment later.
        scope.launch {
            val saved = runCatching {
                val a = JSONArray(OfflineStore.pendingFile.readText())
                (0 until a.length()).map { Request.fromJson(a.getJSONObject(it)) }
            }.getOrDefault(emptyList())
            val failed = loadPersistedRetries()
            if (failed.isNotEmpty()) {
                scope.launch(Dispatchers.Main) {
                    failed.forEach { entry ->
                        val r = entry.request
                        if (!OfflineStore.isDownloaded(r.trackId) &&
                            synchronized(pending) { generation == restoreGeneration && !pending.containsKey(r.trackId) } &&
                            requests[r.trackId] == null
                        ) {
                            requests[r.trackId] = r
                            if (entry.status != null) OfflineStore.status[r.trackId] = entry.status
                            if (entry.missReason != FlacMissReason.NONE) OfflineStore.missReasons[r.trackId] = entry.missReason
                            if (entry.notAnswering.isNotBlank()) OfflineStore.notAnswering[r.trackId] = entry.notAnswering
                            if (entry.errorReason != null) OfflineStore.errorReasons[r.trackId] = entry.errorReason
                        }
                    }
                }
            }
            if (saved.isEmpty()) return@launch
            var shouldSyncEmpty = false
            val added = synchronized(pending) {
                if (generation != restoreGeneration) return@launch
                saved.forEach { r ->
                    if (r.flacUpgrade && OfflineStore.tracks[r.trackId]?.isFlac != true) {
                        flacUpgradeTargets[r.trackId] = true
                    }
                }
                val kept = saved.map { r ->
                    val reason = if (r.flacUpgrade) OfflineOriginReason.QUALITY_UPGRADE.name else OfflineOriginReason.RESTORE.name
                    if (r.originReason == reason) r else r.copy(originReason = reason)
                }.filter { r ->
                    !isEpisodeKey(r.trackId) && needsDownload(r.trackId) &&
                        pending.putIfAbsent(r.trackId, r) == null
                }
                val pruned = pruneSatisfiedPendingLocked()
                if (kept.isNotEmpty() || kept.size < saved.size || pruned) scheduleSavePending()
                shouldSyncEmpty = pending.isEmpty()
                kept
            }
            if (added.isEmpty()) {
                if (shouldSyncEmpty) syncService()
                return@launch
            }
            markQueuedOnMain(added)
            if (isOnlineNow() && !pausedState.value) {
                networkPaused = false
                start()
                added.forEach(::queueRequest)
                syncService()
            }
        }
    }

    /**
     * Downloads [songs] in [quality] (asked when the setting is "ask each time"), else in
     * the quality chosen in Settings.
     */
    /**
     * Whether a download can start now, said in a toast when not: downloads switched off in
     * Settings (instead of a list of failed songs), or no extension giving download files (where to
     * get one, for a download the user asked for). A list is only marked downloaded when this holds.
     */
    fun ready(auto: Boolean = false, needsExtension: Boolean = true): Boolean {
        if (!auto && !isOnlineNow()) return false
        if (!isDownloadsEnabled(Graph.app)) {
            scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.downloads_off_toast, android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        if (needsExtension && !com.music.spotui.extensions.Extensions.hasDownloadSource()) {
            if (!auto) scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.downloads_need_source, android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        return true
    }

    fun enqueue(
        songs: List<SongsModel>,
        quality: com.music.spotui.data.preferences.DownloadQuality? = null,
        /** Started by the app (a downloaded list keeping in step), not by a tap. */
        auto: Boolean = false,
        originReason: OfflineOriginReason = if (auto) OfflineOriginReason.REFRESH else OfflineOriginReason.SINGLE,
        ownerKey: String = if (originReason == OfflineOriginReason.SINGLE) "single" else "",
    ): Boolean {
        val q = quality?.let { com.music.spotui.data.preferences.DownloadQuality.saved(it.name) }?.name.orEmpty()
        // Episodes go to PodcastDownloader: their id is no track id, so the download-source lookup
        // would 404 (or worse, match an unrelated recording by title).
        val reqs = songs.mapNotNull { s ->
            val key = downloadKeyOf(s)
            if (key.isBlank() || isEpisodeKey(key)) null else Request.of(s).copy(
                trackId = key,
                quality = q,
                originReason = originReason.name,
                ownerKey = ownerKey,
            )
        }
        if (reqs.isEmpty()) return false
        val needsExt = reqs.any { !isYtmKey(it.trackId) }
        if (!ready(auto, needsExtension = needsExt)) return false
        if (auto) {
            if (isDownloadBlockedByNetworkPolicy() || !OfflineStore.isOnline(Graph.app)) {
                OfflineCollections.waitForWifi()
                return false
            }
        } else if (isDownloadBlockedByNetworkPolicy()) {
            if (!com.music.spotui.data.DataSaver.active) {
                scope.launch(Dispatchers.Main) {
                    android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.download_waiting_wifi_toast, android.widget.Toast.LENGTH_LONG).show()
                }
            }
        } else if (com.music.spotui.data.DataSaver.metered) {
            // Asked for by the user on mobile data: it goes ahead, but they are told.
            scope.launch(Dispatchers.Main) {
                android.widget.Toast.makeText(Graph.app, app.myspoti.engine.R.string.download_on_mobile_data, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        val accepted = enqueueAll(reqs)
        val upgraded = if (quality == null || quality == com.music.spotui.data.preferences.DownloadQuality.FLAC) {
            maybeSweepWifiFlacUpgrades(trigger = "download")
        } else 0
        return accepted || upgraded > 0
    }

    private fun enqueueAll(list: List<Request>, allowUpgradeExisting: Boolean = false): Boolean {
        var alreadyActive = false
        val added = synchronized(pending) {
            val out = ArrayList<Request>()
            for (r in list) {
                if (isEpisodeKey(r.trackId)) continue
                val alreadyHave = OfflineStore.isDownloaded(r.trackId)
                val upgradeOk = allowUpgradeExisting && OfflineStore.tracks[r.trackId]?.isFlac == false
                if (alreadyHave && !upgradeOk) continue
                val req = if (upgradeOk) r.copy(flacUpgrade = true) else r
                if (pending.containsKey(req.trackId) || running.containsKey(req.trackId)) {
                    alreadyActive = true
                    continue
                }
                recentNetworkFailures.remove(req.trackId)
                pending[req.trackId] = req
                retryHistory[req.trackId] = req
                if (upgradeOk) {
                    flacUpgradeTargets[req.trackId] = true
                }
                out += req
            }
            if (out.isNotEmpty()) scheduleSavePending()
            out
        }
        if (added.isEmpty()) return alreadyActive
        markQueuedOnMain(added)
        // Paused by the user: it joins the saved queue and waits for "Продолжить", like the rest.
        if (pausedState.value) {
            syncService()
            return true
        }
        networkPaused = false
        start()
        added.forEach(::queueRequest)
        syncService()
        return true
    }

    private fun markQueuedOnMain(added: List<Request>) {
        scope.launch(Dispatchers.Main) {
            added.forEach {
                if (synchronized(pending) { pending[it.trackId] === it }) {
                    requests[it.trackId] = it
                    val cur = OfflineStore.statusOf(it.trackId)
                    if (cur !is OfflineStatus.Downloading && cur != OfflineStatus.Done) {
                        OfflineStore.status[it.trackId] = OfflineStatus.Queued
                    }
                }
            }
        }
    }

    /**
     * The account's downloads are put away (sign-out, another account signing in): the queue is
     * dropped from memory only (its file goes with the account's folder) and the running downloads
     * stop, waited for a moment so none finishes into the next account's folder.
     */
    internal suspend fun forgetSession() {
        synchronized(saveLock) { saveJob?.cancel(); saveJob = null }
        pausedState.value = false
        networkPaused = false
        drainQueue()
        synchronized(pending) {
            restoreGeneration++
            pending.clear()
            recentNetworkFailures.clear()
        }
        val jobs = running.values.toList()
        running.clear()
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        retryHistory.clear()
        flacUpgradeTargets.clear()
        attemptedFlacUpgradeIds.clear()
        outageTracker.clear()
        clearPersistedRetries()
        val cleared = healthMonitor.clear()
        withContext(Dispatchers.Main) {
            OfflineStore.errorReasons.clear()
            requests.clear()
            flacSummary.value = cleared
        }
        syncService()
    }

    /** Stops a queued or running download (and forgets a failed one). */
    fun cancel(trackId: String) {
        val removed = synchronized(pending) {
            recentNetworkFailures.remove(trackId)
            flacUpgradeTargets.remove(trackId)
            pending.remove(trackId) != null
        }
        if (removed) flushPending()
        running.remove(trackId)?.cancel()
        outageTracker.remove(trackId)
        forgetPersistedRetry(trackId)
        scope.launch(Dispatchers.Main) {
            OfflineStore.status.remove(trackId)
            OfflineStore.notAnswering.remove(trackId)
            OfflineStore.errorReasons.remove(trackId)
            requests.remove(trackId)
        }
        syncService()
    }

    /**
     * Stops every running and queued download and empties the queue. Unlike [removeAll], it
     * deletes nothing: finished songs stay in [OfflineStore.tracks] and in the index, and a
     * cancelled download only drops its own partial file in the temp folder.
     */
    fun stopAll() {
        // A real stop is not a pause: the button on the screen follows the queue, not a state.
        pausedState.value = false
        networkPaused = false
        // The queue survives a restart through pending.json: clearing it here is what makes the
        // stop stick, instead of the downloads resuming at the next launch.
        drainQueue()
        val pendingIds = synchronized(pending) {
            val ids = pending.keys.toList()
            restoreGeneration++
            pending.clear()
            recentNetworkFailures.clear()
            flushPending()
            ids
        }
        // Running jobs may not all be in `pending` any more; cancel them by their own handle.
        val runningIds = running.keys.toList()
        val ids = (pendingIds + runningIds).distinct()
        running.values.forEach { it.cancel() }
        running.clear()
        outageTracker.clear()
        ids.forEach { flacUpgradeTargets.remove(it); forgetPersistedRetry(it) }
        OfflineCollections.onDownloadsCancelled(ids)
        if (ids.isEmpty()) {
            syncService()
            return
        }
        // Snapshot state: the badges and the list are read from the UI, so write them there.
        scope.launch(Dispatchers.Main) {
            ids.forEach {
                OfflineStore.status.remove(it)
                OfflineStore.notAnswering.remove(it)
                OfflineStore.errorReasons.remove(it)
                requests.remove(it)
            }
        }
        syncService()
    }

    /**
     * Stops the workers at once, leaving `pending` — and its file — as it is: a pause, where
     * [stopAll] would drop the queue for good.
     */
    private fun haltWorkersKeepingQueue() {
        drainQueue()
        val jobs = running.values.toList()
        jobs.forEach { it.cancel() }
    }

    /** Marks the kept [ids] as `Queued` on the main thread so their rows and the badge still offer a resume. */
    private fun markQueued(ids: List<String>) {
        if (ids.isEmpty()) return
        if (runCatching { android.os.Looper.getMainLooper() }.getOrNull() == null) return
        scope.launch(Dispatchers.Main) {
            ids.forEach { id ->
                if (synchronized(pending) { pending.containsKey(id) }) {
                    OfflineStore.notAnswering.remove(id)
                    OfflineStore.status[id] = OfflineStatus.Queued
                }
            }
        }
    }

    /**
     * Pauses active downloads when connectivity drops without wiping the pending queue:
     * recently failed tracks are put back into `pending`, workers are cancelled so sockets
     * don't hang, and items remain `Queued` so [resumeOnNetworkRestored] can continue them.
     */
    fun pauseOnNetworkLoss() {
        networkPaused = true
        var requeued = false
        val pendingIds = synchronized(pending) {
            val cutoff = (System.nanoTime() / 1_000_000L) - RECENT_NET_FAIL_WINDOW_MS
            val recentRequests = ArrayList<Request>()
            val it = recentNetworkFailures.entries.iterator()
            while (it.hasNext()) {
                val e = it.next()
                if (e.value.first >= cutoff) recentRequests += e.value.second
                it.remove()
            }
            recentRequests.forEach { req ->
                if (req.flacUpgrade && OfflineStore.tracks[req.trackId]?.isFlac != true) {
                    flacUpgradeTargets[req.trackId] = true
                }
                if (!isEpisodeKey(req.trackId) && needsDownload(req.trackId) && !pending.containsKey(req.trackId)) {
                    pending[req.trackId] = req
                    requeued = true
                }
            }
            pruneSatisfiedPendingLocked()
            if (requeued) scheduleSavePending()
            pending.keys.toList()
        }
        haltWorkersKeepingQueue()
        if (pendingIds.isNotEmpty()) {
            OfflineCollections.onNetworkLost()
            runCatching { app.myspoti.host.android.Logbook.log("offline: network lost -> paused ${pendingIds.size} download(s)") }
            markQueued(pendingIds)
        }
        syncService()
    }

    /**
     * "Приостановить" in Downloads: the user asked the downloads to wait, so they do — but this is
     * not a stop. The queue stays (in memory and in pending.json, with its FLAC upgrade flags and
     * its queued snapshot updates), and [resumeManually] or the next launch continues it, where
     * [stopAll] would have thrown it away.
     */
    fun pauseManually() {
        if (pausedState.value) return
        pausedState.value = true
        val pendingIds = synchronized(pending) {
            pruneSatisfiedPendingLocked()
            pending.keys.toList()
        }
        haltWorkersKeepingQueue()
        runCatching {
            app.myspoti.host.android.Logbook.log("offline: downloads paused by user, ${pendingIds.size} download(s) kept")
        }
        markQueued(pendingIds)
        syncService()
    }

    /** "Продолжить": ends the pause of [pauseManually] and sends its queue back to the workers. */
    fun resumeManually() {
        pausedState.value = false
        networkPaused = false
        resumePendingQueue()
    }

    /** Sends the kept queue to the workers, dropping only what got satisfied while it waited. */
    private fun resumePendingQueue() {
        networkPaused = false
        if (!isOnlineNow()) return
        drainQueue()
        var pendingEmpty = false
        val toRun = synchronized(pending) {
            pruneSatisfiedPendingLocked()
            pendingEmpty = pending.isEmpty()
            pending.values.filter {
                needsDownload(it.trackId) &&
                    !running.containsKey(it.trackId) &&
                    !activeIds.containsKey(it.trackId) &&
                    !queuedIds.containsKey(it.trackId)
            }
        }
        if (toRun.isEmpty()) {
            if (pendingEmpty) syncService()
            return
        }
        runCatching { app.myspoti.host.android.Logbook.log("offline: resuming ${toRun.size} download(s)") }
        start()
        syncService()
        toRun.forEach(::queueRequest)
    }

    /** Resumes pending downloads left paused by [pauseOnNetworkLoss] once connectivity returns. */
    fun resumeOnNetworkRestored() {
        // A pause asked for by the user is theirs to end: connectivity must not undo it.
        if (pausedState.value) return
        resumePendingQueue()
        onFlacSourcesRecovered()
        maybeSweepWifiFlacUpgrades(trigger = "wifi")
    }

    internal fun seedPendingForTests(request: Request, flacUpgrade: Boolean = request.flacUpgrade) {
        synchronized(pending) {
            val req = if (flacUpgrade) request.copy(flacUpgrade = true) else request
            pending[req.trackId] = req
            if (flacUpgrade) flacUpgradeTargets[req.trackId] = true
        }
    }

    internal fun pendingKeysForTests(): Set<String> = synchronized(pending) { pending.keys.toSet() }

    internal fun clearQueueStateForTests() {
        pausedState.value = false
        networkPaused = false
        drainQueue()
        synchronized(pending) {
            restoreGeneration++
            pending.clear()
            recentNetworkFailures.clear()
        }
        flacUpgradeTargets.clear()
        attemptedFlacUpgradeIds.clear()
        wifiUpgradeMeteredOverrideForTests = null
        outageTracker.clear()
    }

    /**
     * Stops every queued and running download permanently when internet connectivity drops
     * (never paused to auto-resume later), and cleans up transient network-error badges
     * recorded immediately before disconnect was detected.
     */
    fun stopOnNetworkLoss() {
        val cutoff = (System.nanoTime() / 1_000_000L) - RECENT_NET_FAIL_WINDOW_MS
        val recentIds = ArrayList<String>()
        val it = recentNetworkFailures.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (e.value.first >= cutoff) recentIds += e.key
            it.remove()
        }
        val active = hasActiveDownloads()
        if (!active && recentIds.isEmpty()) return
        runCatching { app.myspoti.host.android.Logbook.log("offline: network lost -> stopping downloads") }
        stopAll()
        if (recentIds.isNotEmpty()) {
            scope.launch(Dispatchers.Main) {
                recentIds.forEach { id ->
                    OfflineStore.status.remove(id)
                    OfflineStore.notAnswering.remove(id)
                    requests.remove(id)
                }
            }
        }
    }

    /** Tries a failed song again. Rebuilds the request from persisted metadata after a restart. */
    fun retry(trackId: String): Boolean {
        val raw = requests[trackId] ?: retryHistory[trackId] ?: requestFromPersistedMetadata(trackId)
        if (raw == null) {
            showNoRetryRequest()
            return false
        }
        val r = raw.copy(
            originReason = if (raw.flacUpgrade) OfflineOriginReason.QUALITY_UPGRADE.name else OfflineOriginReason.RETRY.name,
        )
        val accepted = enqueueAll(listOf(r), allowUpgradeExisting = r.flacUpgrade)
        if (!accepted) showNoRetryRequest()
        return accepted
    }

    private fun requestFromPersistedMetadata(trackId: String): Request? {
        persistedRetryRequest(trackId)?.let { return it }
        val t = OfflineStore.tracks[trackId] ?: return null
        if (t.isFlac) return null
        return Request(
            trackId = t.trackId, title = t.title, artist = t.artist, album = t.album,
            albumId = t.albumId, durationMs = t.durationMs, coverUrl = t.coverUrl,
            quality = com.music.spotui.data.preferences.DownloadQuality.FLAC.name,
            flacUpgrade = true,
        )
    }

    private fun showNoRetryRequest() {
        scope.launch(Dispatchers.Main) {
            runCatching {
                android.widget.Toast.makeText(Graph.app, "No download request to retry", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Manually probes FLAC download sources ("Проверить" in Downloads). */
    fun checkFlacSources() {
        runCatching { com.music.spotui.extensions.Extensions.probeDownloadSources() }
        val online = isOnlineNow()
        val hasSrc = runCatching { com.music.spotui.extensions.Extensions.hasDownloadSource() }.getOrDefault(false)
        val signIns = runCatching { com.music.spotui.extensions.Extensions.signIns.value }.getOrDefault(emptyMap())
        val msg = when {
            !online -> "Нет подключения к интернету"
            !hasSrc -> "Нет активного источника загрузок"
            signIns.isNotEmpty() -> "Требуется вход в расширении: ${signIns.keys.joinToString()}"
            else -> "Проверка источников запущена. Можно повторить загрузку."
        }
        publishSummary(healthMonitor.setCheckMessage(msg))
        if (online && hasSrc && signIns.isEmpty()) {
            onFlacSourcesRecovered()
        }
    }

    fun dismissFlacAlert() {
        publishSummary(healthMonitor.dismissAlert())
    }

    fun clearFlacSummary() {
        publishSummary(healthMonitor.clear())
    }

    @Volatile
    private var deferredRecoveryJob: Job? = null

    /** Clears the per-session dedupe set so Wi-Fi FLAC upgrade can re-check compressed tracks. */
    fun resetWifiFlacUpgradeAttempts() {
        attemptedFlacUpgradeIds.clear()
    }

    /**
     * Drains tracks parked via «Повторить позже» and re-enqueues them for FLAC once sources recover
     * (works even when the main download queue is empty), then sweeps eligible compressed tracks
     * if Wi-Fi FLAC upgrade is enabled.
     */
    fun onFlacSourcesRecovered(): Int {
        if (pausedState.value || !isOnlineNow()) return 0
        attemptedFlacUpgradeIds.clear()
        val deferred = outageTracker.drainRetryOnRecovery()
        if (deferred.isNotEmpty()) {
            enqueueAll(deferred.map { it.copy(allowLossyOverride = false, originReason = OfflineOriginReason.RETRY.name) })
        }
        val upgraded = maybeSweepWifiFlacUpgrades(trigger = "recovery")
        return deferred.size + upgraded
    }

    /** User tapped «Повторить позже» on the consolidated FLAC outage banner. */
    fun retryOutageBatchLater(): Int {
        val count = outageTracker.scheduleRetryLater()
        if (count > 0) {
            runCatching { com.music.spotui.extensions.Extensions.probeDownloadSources() }
            deferredRecoveryJob?.cancel()
            deferredRecoveryJob = scope.launch {
                delay(60_000L)
                if (isOnlineNow() && !pausedState.value && outageTracker.deferredRetryCount() > 0) {
                    runCatching { com.music.spotui.extensions.Extensions.probeDownloadSources() }
                    onFlacSourcesRecovered()
                }
            }
        }
        return count
    }

    /** Immediately retries parked outage tracks for FLAC. */
    fun retryOutageBatchNow(): Int {
        val reqs = outageTracker.drainParkedForFlacRetry()
        if (reqs.isEmpty()) return 0
        enqueueAll(reqs.map { it.copy(allowLossyOverride = false, originReason = OfflineOriginReason.RETRY.name) })
        return reqs.size
    }

    /**
     * User explicitly tapped «Скачать в AAC/Opus» on the consolidated FLAC outage banner.
     * Strictly refused when [FlacFallbackMode.SKIP_STRICT] is enabled.
     */
    fun downloadOutageBatchAsLossy(): Int {
        val strict = fallbackModeOf() == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
        val reqs = outageTracker.takeParkedForLossyFallback(currentStrictMode = strict)
        if (reqs.isEmpty()) return 0
        enqueueAll(reqs)
        return reqs.size
    }

    fun dismissOutageBatch() {
        outageTracker.dismiss()
    }

    /**
     * Retries/upgrades ONLY the affected tracks (missed FLAC or skipped).
     * When [wifiOnly] is true, requires FLAC quality, unmetered network and opt-in preference.
     * Existing compressed copies remain intact until a verified FLAC replaces them.
     */
    fun retryAffectedFlacTracks(wifiOnly: Boolean = false): Int {
        if (wifiOnly) {
            val optIn = runCatching { com.music.spotui.data.preferences.isWifiFlacUpgradeEnabled(Graph.app) }.getOrDefault(false)
            val qualityFlac = runCatching { com.music.spotui.data.preferences.getDownloadQuality(Graph.app) }.getOrNull() ==
                com.music.spotui.data.preferences.DownloadQuality.FLAC
            if (!optIn || !qualityFlac || isDownloadBlockedByNetworkPolicy() || !isOnlineNow()) return 0
        }
        val ids = healthMonitor.state().affectedTrackIds
        return requeueTracksForFlac(ids)
    }

    /**
     * Sweeps downloaded non-FLAC music tracks (plus affected track IDs) and queues them for a
     * safe FLAC upgrade when:
     * - downloads are active and online,
     * - network is unmetered (Wi-Fi),
     * - selected download quality is [DownloadQuality.FLAC],
     * - the user opted in via the Wi-Fi upgrade toggle.
     *
     * Each track is attempted at most once per session until [resetWifiFlacUpgradeAttempts] or
     * [onFlacSourcesRecovered] runs.
     */
    fun maybeSweepWifiFlacUpgrades(trigger: String = "auto"): Int {
        if (pausedState.value || networkPaused || !isOnlineNow()) return 0
        if (isDownloadBlockedByNetworkPolicy()) return 0
        val quality = runCatching { com.music.spotui.data.preferences.getDownloadQuality(Graph.app) }.getOrNull()
        if (quality != com.music.spotui.data.preferences.DownloadQuality.FLAC) return 0
        val optIn = runCatching { com.music.spotui.data.preferences.isWifiFlacUpgradeEnabled(Graph.app) }.getOrDefault(false)
        if (!optIn) return 0

        val busyIds = HashSet<String>()
        synchronized(pending) { busyIds.addAll(pending.keys) }
        busyIds.addAll(running.keys)
        busyIds.addAll(queuedIds.keys)
        busyIds.addAll(activeIds.keys)

        val candidates = LinkedHashSet<String>()
        for (track in OfflineStore.tracks.values) {
            if (!track.isEpisode && !track.isFlac && !isEpisodeKey(track.trackId)) {
                candidates.add(track.trackId)
            }
        }
        for (id in healthMonitor.state().affectedTrackIds) {
            val t = OfflineStore.tracks[id]
            if (t != null && !t.isEpisode && !t.isFlac && !isEpisodeKey(t.trackId)) {
                candidates.add(id)
            }
        }
        candidates.removeAll(busyIds)
        candidates.removeAll(attemptedFlacUpgradeIds)
        if (candidates.isEmpty()) return 0

        attemptedFlacUpgradeIds.addAll(candidates)
        val queued = requeueTracksForFlac(candidates)
        if (queued > 0) {
            runCatching {
                app.myspoti.host.android.Logbook.log("offline: FLAC upgrade ($trigger): queued $queued compressed track(s)")
            }
        }
        return queued
    }

    /** Retries ONLY tracks that were skipped/unavailable (e.g. in strict mode). */
    fun retrySkippedTracks(): Int {
        val ids = healthMonitor.state().skippedTrackIds
        return requeueTracksForFlac(ids)
    }

    private fun requeueTracksForFlac(ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        val reqs = ids.mapNotNull { id ->
            val existing = retryHistory[id] ?: requests[id]
            when {
                existing != null -> existing.copy(
                    quality = com.music.spotui.data.preferences.DownloadQuality.FLAC.name,
                    flacUpgrade = true,
                    allowLossyOverride = false,
                    originReason = OfflineOriginReason.QUALITY_UPGRADE.name,
                    ownerKey = existing.ownerKey.ifBlank { "upgrade" },
                )
                else -> OfflineStore.tracks[id]?.takeIf { !it.isFlac && !it.isEpisode }?.let { t ->
                    Request(
                        trackId = t.trackId,
                        title = t.title,
                        artist = t.artist,
                        album = t.album,
                        albumId = t.albumId,
                        durationMs = t.durationMs,
                        coverUrl = t.coverUrl,
                        quality = com.music.spotui.data.preferences.DownloadQuality.FLAC.name,
                        originReason = OfflineOriginReason.QUALITY_UPGRADE.name,
                        ownerKey = t.originOwnerKey.ifBlank { "upgrade" },
                        flacUpgrade = true,
                        allowLossyOverride = false,
                    )
                }
            }
        }
        if (reqs.isEmpty()) return 0
        enqueueAll(reqs, allowUpgradeExisting = true)
        return reqs.size
    }

    private fun publishSummary(summary: FlacSessionSummary) {
        runCatching {
            val looper = android.os.Looper.getMainLooper()
            if (looper != null) {
                android.os.Handler(looper).post { flacSummary.value = summary }
            } else {
                flacSummary.value = summary
            }
        }.onFailure {
            flacSummary.value = summary
        }
    }

    /**
     * Updates the existing downloads notification ONCE on P1 alert (silent, no per-track spam).
     * If OS notifications are denied, fails silently while DownloadsScreen keeps the visible banner.
     */
    private fun postFlacAlertNotificationOnce(alert: FlacAlert, summary: FlacSessionSummary) {
        runCatching {
            val ctx = Graph.app
            val nm = ctx.getSystemService(android.app.NotificationManager::class.java) ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N && !nm.areNotificationsEnabled()) return
            val channelId = "orpheus_downloads"
            val openIntent = android.content.Intent(ctx, app.myspoti.MainActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pi = android.app.PendingIntent.getActivity(
                ctx,
                4103,
                openIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
            )
            val counts = buildString {
                append("${summary.flacCount} FLAC")
                if (summary.compressedCount > 0) {
                    val codecs = summary.compressedByCodec.entries.joinToString(", ") { "${it.value} ${it.key}" }
                    append(" · $codecs")
                }
                if (summary.unavailableCount > 0) append(" · ${summary.unavailableCount} недоступно")
            }
            val notif = androidx.core.app.NotificationCompat.Builder(ctx, channelId)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentTitle(alert.headline)
                .setContentText(counts)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText("${alert.detail}\n$counts"))
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(4103, notif)
        }
    }

    /**
     * Stops the downloads of [trackIds] that are queued or running, and nothing else: songs already
     * downloaded stay on disk. This is what the list's button does while a list is arriving, so that
     * stopping does not throw away what is already there.
     */
    fun cancelMany(trackIds: Collection<String>) {
        val hit = synchronized(pending) {
            trackIds.forEach { recentNetworkFailures.remove(it) }
            trackIds.filter { pending.remove(it) != null }
        }
        if (hit.isNotEmpty()) flushPending()
        trackIds.forEach {
            flacUpgradeTargets.remove(it)
            forgetPersistedRetry(it)
            running.remove(it)?.cancel()
        }
        OfflineCollections.onDownloadsCancelled(trackIds)
        // Snapshot state, so the badges and the list are read from the UI, so write them there.
        scope.launch(Dispatchers.Main) {
            trackIds.forEach {
                OfflineStore.status.remove(it)
                OfflineStore.notAnswering.remove(it)
                OfflineStore.errorReasons.remove(it)
                requests.remove(it)
            }
        }
        syncService()
    }

    /** Removes the song: the file if downloaded, else its download. */
    fun remove(trackId: String) {
        cancel(trackId)
        // File deletion on the IO scope, not the (UI) caller's thread.
        scope.launch { OfflineStore.remove(trackId) }
    }

    fun removeAll() {
        synchronized(saveLock) { saveJob?.cancel(); saveJob = null }
        pausedState.value = false
        networkPaused = false
        drainQueue()
        synchronized(pending) {
            restoreGeneration++
            pending.clear()
            recentNetworkFailures.clear()
            flacUpgradeTargets.clear()
            flushPending()
        }
        val jobs = running.values.toList()
        running.clear()
        jobs.forEach { it.cancel() }
        retryHistory.clear()
        outageTracker.clear()
        clearPersistedRetries()
        PodcastDownloader.stopAll()
        val cleared = healthMonitor.clear()
        scope.launch(Dispatchers.Main) {
            OfflineStore.status.clear()
            OfflineStore.notAnswering.clear()
            OfflineStore.missReasons.clear()
            OfflineStore.errorReasons.clear()
            requests.clear()
            flacSummary.value = cleared
        }
        syncService()
        scope.launch { removeAllVerified() }
    }

    /**
     * Scopes removal strictly to the active profile (`OfflineStore.root`), stops and awaits BOTH
     * music & podcast download queues + collection refreshes, rejects late commits via generation,
     * clears retry history/jobs/owners/files, and verifies disk & index before reporting success.
     */
    suspend fun removeAllVerified(deleteFileHook: ((File) -> Boolean)? = null): RemoveAllOutcome =
        withContext(Dispatchers.IO) {
            synchronized(saveLock) { saveJob?.cancel(); saveJob = null }
            pausedState.value = false
            networkPaused = false
            drainQueue()
            synchronized(pending) {
                restoreGeneration++
                pending.clear()
                recentNetworkFailures.clear()
                flacUpgradeTargets.clear()
                flushPending()
            }
            val jobs = running.values.toList()
            running.clear()
            jobs.forEach { it.cancel() }
            kotlinx.coroutines.withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
            retryHistory.clear()
            outageTracker.clear()
            clearPersistedRetries()

            // Stop and await podcast downloads + clear podcast pending/retry files for active profile.
            PodcastDownloader.stopAll()
            PodcastDownloader.forgetSession()
            runCatching {
                com.music.spotui.data.writeTextSafely(OfflineStore.podcastPendingFile, "[]")
            }
            OfflineRetryStore.clear(OfflineRetryStore.podcastFile())

            // Stop and await any in-flight collection refreshes and clear collections.
            val collectionsCleared = OfflineCollections.removeAllVerified()
            val clearedSummary = healthMonitor.clear()

            withContext(Dispatchers.Main) {
                OfflineStore.status.clear()
                OfflineStore.notAnswering.clear()
                OfflineStore.missReasons.clear()
                OfflineStore.errorReasons.clear()
                requests.clear()
                flacSummary.value = clearedSummary
            }

            val storeResult = OfflineStore.removeAllVerified(deleteFileHook)
            val musicQueueEmpty = synchronized(pending) { pending.isEmpty() } &&
                running.isEmpty() &&
                runCatching { !OfflineStore.pendingFile.isFile || JSONArray(OfflineStore.pendingFile.readText()).length() == 0 }.getOrDefault(false)
            val podcastQueueEmpty = PodcastDownloader.requests.isEmpty() &&
                runCatching { !OfflineStore.podcastPendingFile.isFile || JSONArray(OfflineStore.podcastPendingFile.readText()).length() == 0 }.getOrDefault(false)

            syncService()
            RemoveAllOutcome(
                storeResult = storeResult,
                collectionsCleared = collectionsCleared,
                musicQueueEmpty = musicQueueEmpty,
                podcastQueueEmpty = podcastQueueEmpty,
                success = storeResult.success && collectionsCleared && musicQueueEmpty && podcastQueueEmpty,
            )
        }

    private val saveLock = Any()
    private val pendingWriteLock = Any()
    private var saveJob: Job? = null

    private fun scheduleSavePending() {
        synchronized(saveLock) {
            saveJob?.cancel()
            saveJob = scope.launch {
                delay(300)
                writePendingNow()
            }
        }
    }

    /**
     * Writes the current pending queue synchronously, cancelling any debounce. Used for terminal
     * changes (stop/cancel/remove) so a kill right after the call cannot resurrect old items.
     */
    private fun flushPending() {
        synchronized(saveLock) {
            saveJob?.cancel()
            saveJob = null
        }
        writePendingNow()
    }

    /**
     * Always writes the latest in-memory pending list while holding the pending lock, and holds
     * [pendingWriteLock] for the write itself: an older debounced write can never overwrite a
     * newer queue, and terminal writes are complete before the caller returns.
     */
    private fun writePendingNow() {
        synchronized(pending) {
            synchronized(pendingWriteLock) {
                runCatching {
                    val a = JSONArray()
                    pending.values.forEach { a.put(it.toJson()) }
                    com.music.spotui.data.writeTextSafely(OfflineStore.pendingFile, a.toString())
                }
            }
        }
    }

    private fun discardUncommittedTrack(trackId: String, track: OfflineTrack) {
        val previous = OfflineStore.tracks[trackId]
        if (previous?.file != track.file) {
            runCatching { File(OfflineStore.audioDir, track.file).delete() }
        }
        if (track.cover.isNotBlank() && previous?.cover != track.cover &&
            OfflineStore.tracks.values.none { it.cover == track.cover }
        ) {
            runCatching { File(OfflineStore.coverDir, track.cover).delete() }
        }
    }

    /** [by]: the download sources a failure waits for (Extensions.NotAnswering), shown on its row. */
    private suspend fun setStatus(id: String, s: OfflineStatus?, by: List<String> = emptyList()) = withContext(Dispatchers.Main) {
        if ((s == OfflineStatus.Queued || s is OfflineStatus.Downloading) && synchronized(pending) { !pending.containsKey(id) }) {
            return@withContext
        }
        if (by.isEmpty()) OfflineStore.notAnswering.remove(id) else OfflineStore.notAnswering[id] = by.joinToString(", ")
        if (s == null) OfflineStore.status.remove(id) else OfflineStore.status[id] = s
    }

    /**
     * Publishes a failed/unavailable outcome on the main thread.
     * When [isUpgradeAttempt] is true or [trackId] is already downloaded in [OfflineStore.tracks],
     * preserves the existing playable copy's state instead of overwriting [OfflineStore.status]
     * with [OfflineStatus.Unavailable] / [OfflineStatus.Failed], clearing any transient
     * Queued/Downloading status left by the upgrade attempt.
     * Returns true when an existing downloaded copy's state was preserved.
     */
    internal fun applyFailedOutcomeOnMain(
        trackId: String,
        outcome: OfflineStatus,
        by: List<String> = emptyList(),
        missReason: FlacMissReason = FlacMissReason.UNKNOWN,
        isUpgradeAttempt: Boolean = false,
        errorReason: DownloadErrorReason? = null,
    ): Boolean {
        OfflineStore.missReasons[trackId] = missReason
        if (isUpgradeAttempt || OfflineStore.tracks[trackId] != null) {
            OfflineStore.notAnswering.remove(trackId)
            OfflineStore.errorReasons.remove(trackId)
            val current = OfflineStore.status[trackId]
            if (current != null && current != OfflineStatus.Done) {
                OfflineStore.status.remove(trackId)
            }
            requests.remove(trackId)
            return true
        }
        if (by.isEmpty()) OfflineStore.notAnswering.remove(trackId) else OfflineStore.notAnswering[trackId] = by.joinToString(", ")
        if (errorReason != null) OfflineStore.errorReasons[trackId] = errorReason else OfflineStore.errorReasons.remove(trackId)
        OfflineStore.status[trackId] = outcome
        return false
    }

    private suspend fun work(r: Request) {
        // Cancelled while it waited in the queue.
        val myGen = synchronized(pending) {
            if (pending[r.trackId] !== r) return
            restoreGeneration
        }
        // Taken from the queue just as the user paused: it stays pending for "Продолжить".
        if (pausedState.value) return
        if (!hasNetworkNow()) {
            pauseOnNetworkLoss()
            return
        }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            // Wait while blocked by data saver or «Только по Wi-Fi» download network policy.
            while (isDownloadBlockedByNetworkPolicy()) {
                kotlinx.coroutines.delay(5_000)
                if (synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }) return@launch
                if (!hasNetworkNow()) {
                    pauseOnNetworkLoss()
                    return@launch
                }
            }
            var by = emptyList<String>()
            var waits = 0
            var transientRetries = 0
            var cancelledWhileWaiting = false
            var completed = false
            var outcome: OfflineStatus? = null
            var lastMissReason = FlacMissReason.UNKNOWN
            var lastErrorReason: DownloadErrorReason? = null
            var lastAllAuth = false
            var parkedForOutage = false
            val strictMode = fallbackModeOf() == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
            val isUpgradeAttempt = flacUpgradeTargets.containsKey(r.trackId)
            while (true) {
                outcome = try {
                    if (!isOnlineNow()) {
                        pauseOnNetworkLoss()
                        cancelledWhileWaiting = true
                        null
                    } else {
                        setStatus(r.trackId, OfflineStatus.Downloading(-1f))
                        syncService()
                        val t = downloadForTests?.invoke(r) ?: download(r)
                        beforeCommitForTests?.invoke()
                        val abortedBeforeCommit = !currentCoroutineContext().isActive
                        var cancelledBeforeCommit = false
                        // Commit completion non-cancellably so a concurrent pause/cancel/removeAll never leaves a downloaded song stuck in pending.
                        withContext(NonCancellable) {
                            val stillValid = !abortedBeforeCommit && synchronized(pending) {
                                restoreGeneration == myGen && pending[r.trackId] === r
                            }
                            if (!stillValid) {
                                discardUncommittedTrack(r.trackId, t)
                                cancelledBeforeCommit = true
                                return@withContext
                            }
                            val originReason = OfflineOriginReason.of(r.originReason).let {
                                when {
                                    it != OfflineOriginReason.UNKNOWN -> it
                                    isUpgradeAttempt || r.flacUpgrade -> OfflineOriginReason.QUALITY_UPGRADE
                                    else -> OfflineOriginReason.SINGLE
                                }
                            }
                            val ownerKey = r.ownerKey.ifBlank {
                                if (originReason == OfflineOriginReason.SINGLE) "single" else ""
                            }
                            val stamped = t.copy(
                                originReason = originReason,
                                originOwnerKey = ownerKey,
                                originResult = t.originResult.ifBlank { "saved:${t.actualCodecLabel}" },
                            )
                            OfflineStore.add(stamped)
                            flacUpgradeTargets.remove(r.trackId)
                            outageTracker.onTrackSucceeded(r.trackId)
                            if (stamped.isFlac) {
                                val deferred = outageTracker.drainRetryOnRecovery()
                                if (deferred.isNotEmpty()) {
                                    enqueueAll(deferred.map { it.copy(allowLossyOverride = false, originReason = OfflineOriginReason.RETRY.name) })
                                }
                            }
                            synchronized(pending) {
                                if (restoreGeneration == myGen && pending[r.trackId] === r) {
                                    recentNetworkFailures.remove(r.trackId)
                                    pending.remove(r.trackId)
                                    scheduleSavePending()
                                }
                            }
                            forgetPersistedRetry(r.trackId)
                            withContext(Dispatchers.Main) {
                                OfflineStore.notAnswering.remove(r.trackId)
                                OfflineStore.errorReasons.remove(r.trackId)
                                requests.remove(r.trackId)
                            }
                            if (qualityOf(r) == com.music.spotui.data.preferences.DownloadQuality.FLAC) {
                                val update = healthMonitor.record(
                                    trackId = r.trackId,
                                    savedFile = true,
                                    isFlac = stamped.isFlac,
                                    codecLabel = stamped.actualCodecLabel,
                                    missReason = stamped.flacMissReason,
                                    networkWorking = isOnlineNow(),
                                    strictMode = strictMode,
                                )
                                publishSummary(update.summary)
                                if (update.shouldPostNotification && update.alert != null) {
                                    postFlacAlertNotificationOnce(update.alert, update.summary)
                                }
                            }
                            OfflineCollections.onTrackDownloadSettled(r.trackId, succeeded = true, unavailable = false)
                        }
                        if (cancelledBeforeCommit) {
                            cancelledWhileWaiting = true
                        } else {
                            completed = true
                            // Its lyrics kept with it, for playing offline (looked up behind, one song at a time).
                            if (com.music.spotui.data.preferences.LyricsOfflinePref.on) com.music.spotui.data.api.LyricsApi.keepForOffline(
                                com.music.spotui.data.api.LyricsApi.Track(r.trackId, r.title, r.artist, r.album, r.durationMs, r.coverUrl))
                            val energy = app.myspoti.power.EnergySettings.state.value
                            if (energy.canvasEnabled && !com.music.spotui.data.offline.isYtmKey(r.trackId) && !com.music.spotui.data.DataSaver.active &&
                                !(com.music.spotui.data.DataSaver.metered && com.music.spotui.data.preferences.isCanvasWifiOnly(Graph.app))) {
                                scope.launch {
                                    runCatching {
                                        val url = com.music.spotui.di.Graph.api.getCanvasUrl(r.trackId)
                                        if (!url.isNullOrBlank()) {
                                            val savedFile = com.music.spotui.data.offline.OfflineStore.canvasFile(r.trackId)
                                            val persisted = savedFile != null &&
                                                com.music.spotui.ui.components.CanvasPlayer.saveForOffline(url, savedFile)
                                            if (!persisted) com.music.spotui.ui.components.CanvasPlayer.warm(Graph.app, url)
                                        }
                                    }
                                }
                            }
                        }
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Unavailable) {
                    logOffline("${r.title}: unavailable (${e.missReason.wireCode}): ${e.message}")
                    lastMissReason = e.missReason
                    lastErrorReason = inferErrorReason(e, e.missReason, OfflineStatus.Unavailable)
                    lastAllAuth = e.allAuthRequired
                    OfflineStatus.Unavailable
                } catch (e: FlacOutageException) {
                    if (!isOnlineNow()) {
                        pauseOnNetworkLoss()
                        cancelledWhileWaiting = true
                        null
                    } else {
                        lastMissReason = e.missReason
                        lastErrorReason = inferErrorReason(e, e.missReason, OfflineStatus.Failed)
                        lastAllAuth = e.allAuthRequired
                        by = e.sources
                        if (qualityOf(r) == com.music.spotui.data.preferences.DownloadQuality.FLAC && !r.allowLossyOverride) {
                            parkedForOutage = true
                        }
                        logOffline("${r.title}: FLAC outage parked (${e.missReason.wireCode}): ${e.message}")
                        OfflineStatus.Failed
                    }
                } catch (e: com.music.spotui.extensions.Extensions.NotAnswering) {
                    if (!isOnlineNow()) {
                        pauseOnNetworkLoss()
                        cancelledWhileWaiting = true
                        null
                    } else {
                        lastMissReason = e.missReason
                        lastErrorReason = inferErrorReason(e, e.missReason, OfflineStatus.Failed)
                        lastAllAuth = e.allAuthRequired
                        val isFlacOutage = qualityOf(r) == com.music.spotui.data.preferences.DownloadQuality.FLAC &&
                            !r.allowLossyOverride &&
                            e.missReason.isOutage
                        if (isFlacOutage) {
                            // Never stall a 500-track batch with per-track backoff sleeps or silently downgrade to AAC.
                            parkedForOutage = true
                            logOffline("${r.title}: FLAC check outage parked (${e.missReason.wireCode}): ${e.message}")
                            by = e.sources
                            OfflineStatus.Failed
                        } else {
                            val waitMs = e.retryAfterMs
                            if (waitMs != null && waitMs > 0 && waits < MAX_COOLDOWN_WAITS) {
                                waits++
                                logOffline("${r.title}: waiting ${waitMs / 1000}s (${e.message})")
                                setStatus(r.trackId, OfflineStatus.Queued)
                                delay(waitMs)
                                if (synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }) {
                                    cancelledWhileWaiting = true
                                    break
                                }
                                if (!isOnlineNow()) {
                                    pauseOnNetworkLoss()
                                    cancelledWhileWaiting = true
                                    break
                                }
                                continue
                            }
                            val cancelledNow = synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }
                            if (shouldRetryTransient(e.missReason, transientRetries, networkWorking = isOnlineNow(), cancelled = cancelledNow)) {
                                transientRetries++
                                setStatus(r.trackId, OfflineStatus.Queued)
                                delay(1_500L)
                                if (synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }) {
                                    cancelledWhileWaiting = true
                                    break
                                }
                                continue
                            }
                            if (waitMs == null) {
                                synchronized(pending) {
                                    if (restoreGeneration == myGen && pending[r.trackId] === r) {
                                        recentNetworkFailures[r.trackId] = (System.nanoTime() / 1_000_000L) to r
                                    }
                                }
                                NetworkMonitor.probeSpotifyNow(force = true)
                            }
                            // Failed, not unavailable: a source could not answer or was not asked (inactive, still starting),
                            // so a tap on the song tries it again.
                            logOffline("${r.title}: download source not answering: ${e.message}")
                            by = e.sources
                            OfflineStatus.Failed
                        }
                    }
                } catch (t: Throwable) {
                    if (!isOnlineNow()) {
                        pauseOnNetworkLoss()
                        cancelledWhileWaiting = true
                        null
                    } else {
                        lastMissReason = classifyThrowableMissReason(t, online = true)
                        lastErrorReason = inferErrorReason(t, lastMissReason, OfflineStatus.Failed)
                        val cancelledNow = synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }
                        if (shouldRetryTransient(lastMissReason, transientRetries, networkWorking = isOnlineNow(), cancelled = cancelledNow)) {
                            transientRetries++
                            setStatus(r.trackId, OfflineStatus.Queued)
                            delay(1_500L)
                            if (synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }) {
                                cancelledWhileWaiting = true
                                break
                            }
                            continue
                        }
                        if (t is IOException && t !is WriteFailedException) {
                            synchronized(pending) {
                                if (restoreGeneration == myGen && pending[r.trackId] === r) {
                                    recentNetworkFailures[r.trackId] = (System.nanoTime() / 1_000_000L) to r
                                }
                            }
                            NetworkMonitor.probeSpotifyNow(force = true)
                        }
                        Log.w(TAG, "${r.title} failed", t)
                        runCatching { app.myspoti.host.android.Logbook.log("offline: ${r.title}: failed (${lastMissReason.wireCode}): ${t.javaClass.simpleName}: ${t.message}") }
                        OfflineStatus.Failed
                    }
                }
                break
            }
            if (cancelledWhileWaiting || completed) return@launch
            val stillPending = synchronized(pending) {
                if (restoreGeneration != myGen || pending[r.trackId] !== r) {
                    false
                } else {
                    pending.remove(r.trackId)
                    scheduleSavePending()
                    true
                }
            }
            if (!stillPending) return@launch
            flacUpgradeTargets.remove(r.trackId)
            if (outcome != null) {
                val resolvedError = lastErrorReason ?: inferErrorReason(null, lastMissReason, outcome)
                val preservedExisting = withContext(Dispatchers.Main) {
                    applyFailedOutcomeOnMain(
                        trackId = r.trackId,
                        outcome = outcome,
                        by = by,
                        missReason = lastMissReason,
                        isUpgradeAttempt = isUpgradeAttempt,
                        errorReason = resolvedError,
                    )
                }
                // Exclude parked outage tracks and silent background upgrade attempts from MASS_TECHNICAL_FAILURE
                // so the user does not see overlapping downgrade alerts when existing AAC copies stay intact.
                if (!parkedForOutage && !isUpgradeAttempt && qualityOf(r) == com.music.spotui.data.preferences.DownloadQuality.FLAC) {
                    val existingCompressed = OfflineStore.tracks[r.trackId]?.takeIf { !it.isFlac }
                    val update = healthMonitor.record(
                        trackId = r.trackId,
                        savedFile = existingCompressed != null,
                        isFlac = false,
                        codecLabel = existingCompressed?.actualCodecLabel,
                        missReason = lastMissReason,
                        allProvidersRequireAuth = lastAllAuth,
                        networkWorking = isOnlineNow(),
                        strictMode = strictMode,
                    )
                    publishSummary(update.summary)
                    if (update.shouldPostNotification && update.alert != null) {
                        postFlacAlertNotificationOnce(update.alert, update.summary)
                    }
                }
                if (isUpgradeAttempt && preservedExisting) {
                    runCatching {
                        app.myspoti.host.android.Logbook.log("offline: ${r.title}: FLAC upgrade unavailable (keeping existing compressed copy)")
                    }
                }
                if (preservedExisting) {
                    forgetPersistedRetry(r.trackId)
                } else {
                    persistRetryRequest(r, outcome, lastMissReason, by, resolvedError)
                    OfflineStore.recordEvent(
                        action = "fail",
                        trackId = r.trackId,
                        originReason = OfflineOriginReason.of(r.originReason),
                        ownerKey = r.ownerKey,
                        result = "failed:${resolvedError.wireName}",
                    )
                    OfflineCollections.onTrackDownloadSettled(
                        trackId = r.trackId,
                        succeeded = false,
                        unavailable = outcome == OfflineStatus.Unavailable,
                    )
                }
                // Park AFTER pending.remove(r.trackId) and running.remove so an immediate tap on
                // «Скачать в AAC/Opus» or «Повторить позже» can re-enqueue cleanly without racing!
                if (parkedForOutage) {
                    running.remove(r.trackId)
                    outageTracker.park(r, lastMissReason, strictMode)
                }
            }
        }
        if (running.putIfAbsent(r.trackId, job) != null) {
            job.cancel()
            return
        }
        if (pausedState.value || networkPaused || synchronized(pending) { restoreGeneration != myGen || pending[r.trackId] !== r }) {
            running.remove(r.trackId, job)
            job.cancel()
            syncService()
            return
        }
        try {
            job.start()
            job.join()
        } finally {
            running.remove(r.trackId, job)
            syncService()
        }
    }

    internal fun installDownloadedFile(staged: File, out: File, previous: File?, accepted: Boolean): Boolean {
        if (!accepted || out == previous || out.exists()) return false
        return staged.renameTo(out)
    }

    private fun unusedAudioFile(name: String): File {
        val original = File(OfflineStore.audioDir, name)
        if (!original.exists()) return original
        val ext = original.extension
        return File(OfflineStore.audioDir, "${original.nameWithoutExtension}-${java.util.UUID.randomUUID()}.$ext")
    }

    private suspend fun download(r: Request): OfflineTrack {
        if (!isDownloadsEnabled(Graph.app)) throw Unavailable("downloads are off", FlacMissReason.UNKNOWN)
        if (isYtmKey(r.trackId)) return downloadYtm(r)
        val quality = qualityOf(r)
        val fallbackMode = fallbackModeOf()
        val effectiveQuality = if (r.allowLossyOverride && fallbackMode != com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT) {
            com.music.spotui.data.preferences.DownloadQuality.LOSSY
        } else {
            quality
        }
        val tmp = OfflineStore.tmpDir
        val audioTmp = File(tmp, "${r.trackId}.part")
        try {
            val meta = spotifyMeta(r)
            Log.i(TAG, "${meta.title}: isrc=${meta.isrc ?: "-"}")

            // ── The files the download-source extensions give, tried in their order; each one
            // is checked (real audio, the song's length) before it is taken.
            val file = try {
                resolveAndFetch(r, meta, audioTmp, effectiveQuality, fallbackMode)
            } catch (e: GatewayUnauthorizedException) {
                if (com.music.spotui.extensions.GatewayAuthManager.refreshOnUnauthorized()) {
                    resolveAndFetch(r, meta, audioTmp, effectiveQuality, fallbackMode)
                } else {
                    throw FlacOutageException(e.message ?: "gateway grant 401", FlacMissReason.SESSION_EXPIRED)
                }
            } catch (e: com.music.spotui.extensions.Extensions.NotAnswering) {
                if ((e.missReason == FlacMissReason.SESSION_EXPIRED || e.missReason == FlacMissReason.AUTH_REQUIRED) &&
                    com.music.spotui.extensions.GatewayAuthManager.refreshOnUnauthorized()
                ) {
                    resolveAndFetch(r, meta, audioTmp, effectiveQuality, fallbackMode)
                } else {
                    throw e
                }
            }
            currentCoroutineContext().ensureActive()
            if (audioTmp.length() <= 0L || !hasValidAudioMagic(audioTmp)) {
                throw RejectedMediaException("downloaded audio failed magic header check")
            }

            // Encrypt in tmpDir first so a failure never leaks an unencrypted file in audioDir.
            return withContext(NonCancellable) {
                // Kept encrypted: the file only plays in Orpheus, on this phone.
                try {
                    runInterruptible(Dispatchers.IO) { OfflineCrypto.encryptInPlace(Graph.app, audioTmp) }
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    throw WriteFailedException("could not encrypt downloaded file: ${e.message}", e)
                }
                val out = if (file.lossy != null) {
                    // A lossy file as the source served it (M4A, MP3, OPUS...): kept as it is, never fake FLAC.
                    unusedAudioFile("${r.trackId}.${file.lossy}")
                } else {
                    unusedAudioFile("${r.trackId}.flac")
                }
                val previousFile = OfflineStore.tracks[r.trackId]?.file?.let { File(OfflineStore.audioDir, it) }
                if (flacUpgradeTargets.containsKey(r.trackId) && file.lossy != null) {
                    throw Unavailable("FLAC upgrade unavailable", file.flacMissReason.takeIf { it != FlacMissReason.NONE } ?: FlacMissReason.NO_OFFER)
                }
                if (!installDownloadedFile(audioTmp, out, previousFile, accepted = true)) throw WriteFailedException("could not move the file")
                val cover = runCatching {
                    val c = File(OfflineStore.coverDir, "${r.trackId}.jpg")
                    httpGet(app.myspoti.host.android.Covers.large(meta.coverUrl), c); c.name
                }.getOrDefault("")
                OfflineTrack(
                    trackId = r.trackId, title = meta.title, artist = meta.artist, album = meta.album,
                    albumId = meta.albumId, durationMs = meta.durationMs, coverUrl = meta.coverUrl,
                    file = out.name, cover = cover,
                    source = file.provider,
                    verified = file.isrcMatched,
                    bytes = out.length(), addedAt = System.currentTimeMillis(), providerId = file.extensionId,
                    extensionQuality = com.music.spotui.extensions.Extensions.qualityLine(file.extensionId, app.myspoti.extensions.SettingSection.DOWNLOADS),
                    bitDepth = file.bitDepth,
                    sampleRate = file.sampleRate,
                    bitrateKbps = file.bitrateKbps,
                    formatLabel = file.formatLabel,
                    flacMissReason = if (quality == com.music.spotui.data.preferences.DownloadQuality.FLAC && file.lossy != null) {
                        file.flacMissReason
                    } else {
                        FlacMissReason.NONE
                    },
                )
            }
        } finally {
            audioTmp.delete()
            partMetaFile(audioTmp).delete()
        }
    }

    private suspend fun downloadYtm(r: Request): OfflineTrack {
        val videoId = r.trackId.removePrefix(YTM_PREFIX)
        val fileBase = PodcastDownloader.safeName(r.trackId)
        val audioTmp = File(OfflineStore.tmpDir, "$fileBase.part")
        val quality = qualityOf(r)
        val fallbackMode = fallbackModeOf()
        val sourceMode = if (
            quality == com.music.spotui.data.preferences.DownloadQuality.FLAC ||
            quality == com.music.spotui.data.preferences.DownloadQuality.MEDIUM
        ) {
            com.music.spotui.data.preferences.getFlacDownloadSource(Graph.app)
        } else {
            com.music.spotui.data.preferences.FlacDownloadSource.AUTO
        }
        val explicitLossyOverride = r.allowLossyOverride && fallbackMode != com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
        val directYtmLossy = quality == com.music.spotui.data.preferences.DownloadQuality.LOSSY
        try {
            // 1. Try installed download-source extensions first for FLAC (bypass completely for direct AAC/Opus).
            var extMissReason = FlacMissReason.NO_OFFER
            var extAllAuth = false
            var extNotAnswering: com.music.spotui.extensions.Extensions.NotAnswering? = null
            var extOutage: FlacOutageException? = null
            var extFailure: Throwable? = null
            val extFetched = if (!directYtmLossy && !explicitLossyOverride && r.title.isNotBlank() && com.music.spotui.extensions.Extensions.hasDownloadSource()) {
                val extMeta = Meta(
                    title = r.title,
                    artist = r.artist.ifBlank { "YouTube Music" },
                    album = r.album,
                    albumId = r.albumId,
                    durationMs = r.durationMs,
                    coverUrl = r.coverUrl,
                    isrc = null,
                )
                suspend fun attemptExtension(): Fetched? = try {
                    resolveAndFetch(r, extMeta, audioTmp, quality, fallbackMode)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: WriteFailedException) {
                    // Full disk / write error MUST NOT fall back to lossy YTM AAC!
                    throw e
                } catch (e: GatewayUnauthorizedException) {
                    audioTmp.delete(); partMetaFile(audioTmp).delete()
                    extOutage = FlacOutageException(e.message ?: "gateway grant 401", FlacMissReason.SESSION_EXPIRED)
                    extMissReason = FlacMissReason.SESSION_EXPIRED
                    null
                } catch (e: FlacOutageException) {
                    audioTmp.delete(); partMetaFile(audioTmp).delete()
                    extOutage = e
                    extMissReason = e.missReason
                    extAllAuth = e.allAuthRequired
                    null
                } catch (e: com.music.spotui.extensions.Extensions.NotAnswering) {
                    audioTmp.delete(); partMetaFile(audioTmp).delete()
                    extNotAnswering = e
                    extMissReason = e.missReason
                    extAllAuth = e.allAuthRequired
                    null
                } catch (e: Unavailable) {
                    audioTmp.delete(); partMetaFile(audioTmp).delete()
                    extFailure = e
                    extMissReason = e.missReason
                    extAllAuth = e.allAuthRequired
                    null
                } catch (t: Throwable) {
                    if (isDiskFullException(t)) throw WriteFailedException("ENOSPC: ${t.message}", t)
                    audioTmp.delete(); partMetaFile(audioTmp).delete()
                    extFailure = t
                    extMissReason = classifyThrowableMissReason(t, online = isOnlineNow())
                    null
                }

                var first = attemptExtension()
                if (first == null &&
                    (extMissReason == FlacMissReason.SESSION_EXPIRED || extMissReason == FlacMissReason.AUTH_REQUIRED) &&
                    com.music.spotui.extensions.GatewayAuthManager.refreshOnUnauthorized()
                ) {
                    extNotAnswering = null; extOutage = null; extFailure = null
                    first = attemptExtension()
                }
                first
            } else {
                extMissReason = FlacMissReason.NO_OFFER
                null
            }

            if (extFetched != null) {
                currentCoroutineContext().ensureActive()
                if (audioTmp.length() <= 0L || !hasValidAudioMagic(audioTmp)) {
                    throw RejectedMediaException("downloaded audio failed magic header check")
                }
                val extOut = if (extFetched.lossy != null) "${fileBase}.${extFetched.lossy}" else "${fileBase}.flac"
                return commitOfflineTrack(
                    trackId = r.trackId,
                    fileBase = fileBase,
                    audioTmp = audioTmp,
                    outName = extOut,
                    title = r.title,
                    artist = r.artist.ifBlank { "YouTube Music" },
                    album = r.album,
                    albumId = r.albumId,
                    durationMs = r.durationMs,
                    coverUrl = r.coverUrl,
                    source = extFetched.provider,
                    verified = extFetched.isrcMatched,
                    providerId = extFetched.extensionId,
                    extensionQuality = com.music.spotui.extensions.Extensions.qualityLine(
                        extFetched.extensionId,
                        app.myspoti.extensions.SettingSection.DOWNLOADS,
                    ),
                    bitDepth = extFetched.bitDepth,
                    sampleRate = extFetched.sampleRate,
                    bitrateKbps = extFetched.bitrateKbps,
                    formatLabel = extFetched.formatLabel,
                    flacMissReason = if (quality == com.music.spotui.data.preferences.DownloadQuality.FLAC && extFetched.lossy != null) {
                        extFetched.flacMissReason
                    } else {
                        FlacMissReason.NONE
                    },
                )
            }

            // Decide whether AAC/Opus fallback is allowed:
            // - Explicit LOSSY (AAC) mode -> direct YouTube Music download
            // - SERVER_ONLY FLAC mode -> NEVER fall back to phone/YTM on outage, unconfigured server, or miss
            // - Confirmed FLAC absence (normal mode) -> allow YTM AAC/Opus fallback
            // - Strict mode -> skip cleanly
            // - FLAC check outage -> NEVER silently downgrade to AAC/Opus! Park track for batch banner.
            if (!directYtmLossy && !explicitLossyOverride && sourceMode == com.music.spotui.data.preferences.FlacDownloadSource.SERVER_ONLY) {
                extOutage?.let { throw it }
                extNotAnswering?.let { throw it }
                throw FlacOutageException(
                    message = extFailure?.message ?: "server_only: ${extMissReason.wireCode}",
                    missReason = extMissReason,
                    allAuthRequired = extAllAuth,
                )
            }
            val decision = decideFlacFallback(
                quality = quality,
                fallbackMode = fallbackMode,
                missReason = extMissReason,
                hadOutageSignal = (extNotAnswering != null || extOutage != null),
                allowLossyOverride = explicitLossyOverride,
            )
            when (decision) {
                FlacFallbackDecision.PARK_FOR_OUTAGE -> {
                    extOutage?.let { throw it }
                    extNotAnswering?.let { throw it }
                    throw FlacOutageException(
                        message = extFailure?.message ?: "FLAC check outage (${extMissReason.wireCode})",
                        missReason = extMissReason,
                        allAuthRequired = extAllAuth,
                    )
                }
                FlacFallbackDecision.SKIP_STRICT -> {
                    extNotAnswering?.let { throw it }
                    (extFailure as? IOException)?.let { throw it }
                    throw Unavailable("strict FLAC mode: no verified FLAC for YouTube Music track", extMissReason, extAllAuth)
                }
                FlacFallbackDecision.ALLOW_LOSSY_FALLBACK -> Unit
            }

            // 2. Fallback to native YouTube Music audio stream via YouTubeSource (never transcoded to fake FLAC).
            val info = runInterruptible(Dispatchers.IO) {
                YouTubeSource.info("https://www.youtube.com/watch?v=$videoId", fresh = true)
            }
            val candidates = info.audioStreams
                .filter { it.content.isNotBlank() }
            val pickedIdx = pickYtmStreamIndex(
                bitrates = candidates.map { it.averageBitrate },
                lossy = quality == com.music.spotui.data.preferences.DownloadQuality.LOSSY,
            )
            val stream = pickedIdx?.let { candidates[it] }
                ?: throw Unavailable("no YouTube Music audio stream", extMissReason, extAllAuth)
            val ext = stream.format?.suffix?.lowercase()
                ?.let { if (it == "mp4") "m4a" else it }
                ?.takeIf { it in setOf("m4a", "webm", "opus", "ogg", "mp3") }
                ?: "m4a"
            val title = r.title.ifBlank { info.name.orEmpty() }
            val artist = r.artist.ifBlank { info.uploaderName.orEmpty().ifBlank { "YouTube Music" } }
            val durationMs = r.durationMs.takeIf { it > 0 } ?: (info.duration * 1000L).coerceAtLeast(0L)
            val coverUrl = app.myspoti.api.resolveYtmCoverUri(
                r.coverUrl.ifBlank { info.thumbnails.maxByOrNull { it.width }?.url.orEmpty() },
                r.trackId,
            )
            val meta = Meta(title, artist, r.album, r.albumId, durationMs, coverUrl, isrc = null)

            val ok = fetchWithProgress(r.trackId, stream.content, audioTmp, verifyMagic = true)
            if (!ok || audioTmp.length() < 10_000L) throw IOException("YouTube Music download incomplete")
            currentCoroutineContext().ensureActive()

            val lossyInfo = runCatching { checkAudio(audioTmp, meta) }
                .onFailure { if (it is Unavailable) throw it }
                .getOrNull()
            val realCodec = OfflineStore.codecLabelFor(ext, lossyInfo?.mimeType ?: stream.format?.mimeType)

            return commitOfflineTrack(
                trackId = r.trackId,
                fileBase = fileBase,
                audioTmp = audioTmp,
                outName = "$fileBase.$ext",
                title = title,
                artist = artist,
                album = r.album,
                albumId = r.albumId,
                durationMs = durationMs,
                coverUrl = coverUrl,
                source = "YouTube Music",
                verified = true,
                providerId = "ytmusic",
                extensionQuality = null,
                bitDepth = null,
                sampleRate = lossyInfo?.sampleRate,
                bitrateKbps = lossyInfo?.bitrateKbps ?: stream.averageBitrate.takeIf { it > 0 },
                formatLabel = realCodec,
                flacMissReason = if (quality == com.music.spotui.data.preferences.DownloadQuality.FLAC) extMissReason else FlacMissReason.NONE,
            )
        } finally {
            audioTmp.delete()
            partMetaFile(audioTmp).delete()
        }
    }

    private suspend fun commitOfflineTrack(
        trackId: String,
        fileBase: String,
        audioTmp: File,
        outName: String,
        title: String,
        artist: String,
        album: String,
        albumId: String,
        durationMs: Long,
        coverUrl: String,
        source: String,
        verified: Boolean,
        providerId: String?,
        extensionQuality: String?,
        bitDepth: Int?,
        sampleRate: Int?,
        bitrateKbps: Int?,
        formatLabel: String? = null,
        flacMissReason: FlacMissReason = FlacMissReason.NONE,
    ): OfflineTrack = withContext(NonCancellable) {
        try {
            runInterruptible(Dispatchers.IO) { OfflineCrypto.encryptInPlace(Graph.app, audioTmp) }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            throw WriteFailedException("could not encrypt downloaded file: ${e.message}", e)
        }
        val out = unusedAudioFile(outName)
        val previousFile = OfflineStore.tracks[trackId]?.file?.let { File(OfflineStore.audioDir, it) }
        if (flacUpgradeTargets.containsKey(trackId) && !outName.endsWith(".flac", ignoreCase = true)) {
            throw Unavailable("FLAC upgrade unavailable", flacMissReason.takeIf { it != FlacMissReason.NONE } ?: FlacMissReason.NO_OFFER)
        }
        if (!installDownloadedFile(audioTmp, out, previousFile, accepted = true)) throw WriteFailedException("could not move the file")
        val cover = runCatching {
            val c = File(OfflineStore.coverDir, "$fileBase.jpg")
            if (coverUrl.startsWith("http")) httpGet(app.myspoti.host.android.Covers.large(coverUrl), c)
            if (c.isFile && c.length() > 0) c.name else ""
        }.getOrDefault("")
        OfflineTrack(
            trackId = trackId,
            title = title,
            artist = artist,
            album = album,
            albumId = albumId,
            durationMs = durationMs,
            coverUrl = coverUrl,
            file = out.name,
            cover = cover,
            source = source,
            verified = verified,
            bytes = out.length(),
            addedAt = System.currentTimeMillis(),
            providerId = providerId,
            extensionQuality = extensionQuality,
            bitDepth = bitDepth,
            sampleRate = sampleRate,
            bitrateKbps = bitrateKbps,
            formatLabel = formatLabel,
            flacMissReason = flacMissReason,
        )
    }

    private class Fetched(
        val provider: String,
        val isrcMatched: Boolean,
        /** The id of the download-source extension that supplied it. */
        val extensionId: String,
        /** The extension of a lossy file kept as served (m4a, mp3); null for a FLAC. */
        val lossy: String? = null,
        /** Source name before the measured quality is appended (encoding may change it). */
        val providerName: String = provider,
        val bitDepth: Int? = null,
        val sampleRate: Int? = null,
        val bitrateKbps: Int? = null,
        val formatLabel: String? = null,
        val flacMissReason: FlacMissReason = FlacMissReason.NONE,
    )

    private fun fallbackModeOf(): com.music.spotui.data.preferences.FlacFallbackMode =
        runCatching { com.music.spotui.data.preferences.getFlacFallbackMode(Graph.app) }
            .getOrDefault(com.music.spotui.data.preferences.FlacFallbackMode.COMPRESS_FALLBACK)

    internal fun inferErrorReason(t: Throwable?, missReason: FlacMissReason, outcome: OfflineStatus?): DownloadErrorReason {
        val msg = t?.message.orEmpty().lowercase()
        return when {
            missReason == FlacMissReason.DISK_ERROR ||
                msg.contains("enospc") ||
                msg.contains("no space") -> DownloadErrorReason.DISK_ERROR
            t is WriteFailedException ||
                msg.contains("could not move") ||
                msg.contains("could not encrypt") ||
                msg.contains("read-only") ||
                msg.contains("permission denied") -> DownloadErrorReason.DISK_ERROR
            missReason == FlacMissReason.DEVICE_REVOKED -> DownloadErrorReason.DEVICE_REVOKED
            missReason == FlacMissReason.SESSION_EXPIRED || missReason == FlacMissReason.AUTH_REQUIRED -> DownloadErrorReason.SESSION_EXPIRED
            missReason == FlacMissReason.DOWNLOAD_FORBIDDEN -> DownloadErrorReason.DOWNLOAD_FORBIDDEN
            missReason == FlacMissReason.VERSION_MISMATCH -> DownloadErrorReason.VERSION_MISMATCH
            missReason == FlacMissReason.FILE_REJECTED || t is RejectedMediaException -> DownloadErrorReason.MISMATCH
            missReason == FlacMissReason.RATE_LIMITED -> DownloadErrorReason.RATE_LIMITED
            missReason == FlacMissReason.SERVER_DOWN -> DownloadErrorReason.SERVER_DOWN
            missReason == FlacMissReason.NETWORK_ERROR || missReason == FlacMissReason.OFFLINE -> DownloadErrorReason.NETWORK_ERROR
            missReason == FlacMissReason.TIMEOUT ||
                t is java.net.SocketTimeoutException ||
                msg.contains("timeout") ||
                msg.contains("timed out") -> DownloadErrorReason.TIMEOUT
            missReason == FlacMissReason.NOT_FOUND -> DownloadErrorReason.NOT_FOUND
            outcome == OfflineStatus.Unavailable -> DownloadErrorReason.UNAVAILABLE
            else -> DownloadErrorReason.UNAVAILABLE
        }
    }

    internal fun classifyThrowableMissReason(t: Throwable, online: Boolean): FlacMissReason {
        if (!online) return FlacMissReason.OFFLINE
        val msg = t.message.orEmpty().lowercase()
        return when {
            t is FlacOutageException -> t.missReason
            t is com.music.spotui.extensions.Extensions.NotAnswering -> t.missReason
            t is Unavailable -> t.missReason
            t is RejectedMediaException -> FlacMissReason.FILE_REJECTED
            t is WriteFailedException || msg.contains("enospc") || msg.contains("no space") -> FlacMissReason.DISK_ERROR
            msg.contains("device_revoked") -> FlacMissReason.DEVICE_REVOKED
            msg.contains("session_expired") -> FlacMissReason.SESSION_EXPIRED
            msg.contains("download_forbidden") -> FlacMissReason.DOWNLOAD_FORBIDDEN
            msg.contains("401") || msg.contains("403") || msg.contains("auth") || msg.contains("sign") -> FlacMissReason.AUTH_REQUIRED
            msg.contains("429") || msg.contains("rate") -> FlacMissReason.RATE_LIMITED
            msg.contains("500") || msg.contains("502") || msg.contains("503") || msg.contains("504") || msg.contains("service_unavailable") ->
                FlacMissReason.SERVER_DOWN
            t is java.net.SocketTimeoutException || msg.contains("timeout") || msg.contains("timed out") -> FlacMissReason.TIMEOUT
            t is IOException -> FlacMissReason.NETWORK_ERROR
            else -> FlacMissReason.UNKNOWN
        }
    }

    /** This download's quality: the one chosen when it started, else the one in Settings (FLAC). */
    private fun qualityOf(r: Request): com.music.spotui.data.preferences.DownloadQuality =
        com.music.spotui.data.preferences.DownloadQuality.saved(r.quality)
            ?: com.music.spotui.data.preferences.DownloadQuality.saved(com.music.spotui.data.preferences.getDownloadQuality(Graph.app).name)
            ?: com.music.spotui.data.preferences.DownloadQuality.FLAC

    /**
     * The quality as a download-source extension is asked for it:
     * - [DownloadQuality.FLAC] asks for `cd` (lossless CD first, Hi-Res fallback on the server/Qobuz).
     * - [DownloadQuality.MEDIUM] asks for `medium` (320 kbps MP3/AAC, mapped to `aac320` on the server).
     * - [DownloadQuality.LOSSY] asks for `small` (YouTube Music directly).
     */
    internal fun queryQuality(q: com.music.spotui.data.preferences.DownloadQuality): String = when (q) {
        com.music.spotui.data.preferences.DownloadQuality.FLAC -> "cd"
        com.music.spotui.data.preferences.DownloadQuality.MEDIUM -> "medium"
        com.music.spotui.data.preferences.DownloadQuality.LOSSY -> "small"
        com.music.spotui.data.preferences.DownloadQuality.OFF -> "cd"
    }

    /**
     * Asks the download-source extensions for [meta]'s files and saves the first one that works
     * into [out]: all of them are asked at once, and their files are tried best fit to [quality]
     * first ([downloadFit]; ties: the exact recording, then the user's order, then the order the
     * extension gave). When none of a round's files can be used, the extensions that answered
     * meanwhile are tried. Unavailable when no extension has a file, or none of them could be used.
     */
    private suspend fun resolveAndFetch(
        r: Request,
        meta: Meta,
        out: File,
        quality: com.music.spotui.data.preferences.DownloadQuality,
        fallbackMode: com.music.spotui.data.preferences.FlacFallbackMode = com.music.spotui.data.preferences.FlacFallbackMode.COMPRESS_FALLBACK,
    ): Fetched {
        val track = com.music.spotui.extensions.Extensions.trackInfo(r.trackId, meta.title, meta.artist, meta.album, meta.durationMs, meta.coverUrl)
            .copy(isrc = meta.isrc)
        val seen = mutableListOf<String>()
        var tried = 0
        var sawLosslessOffer = false
        var flacRejected = false
        var flacFetchError: Exception? = null
        // The last error of a file that could not be fetched (not refused or failed a check): the song is then
        // a download that failed and can be tried again, not a recording that was not found.
        var fetchError: Exception? = null
        var diagnostics: com.music.spotui.extensions.Extensions.DownloadDiagnostics? = null
        val sourceMode = if (
            quality == com.music.spotui.data.preferences.DownloadQuality.FLAC ||
            quality == com.music.spotui.data.preferences.DownloadQuality.MEDIUM
        ) {
            com.music.spotui.data.preferences.getFlacDownloadSource(Graph.app).key
        } else {
            null
        }
        val fetched = com.music.spotui.extensions.Extensions.download(
            track, queryQuality(quality),
            fit = { files -> files.maxOfOrNull { downloadFit(quality, it, fallbackMode) } ?: 0 },
            bestFit = BEST_FIT,
            graceMs = { best -> if (best >= BEST_FIT) GRACE_BEST_MS else GRACE_MS },
            sourceMode = sourceMode,
            onDiagnostics = { diagnostics = it },
        ) { offers ->
            seen += offers.map { it.name }
            if (offers.any { o -> o.files.any { it.lossless } }) sawLosslessOffer = true
            val files = downloadOrder(quality, offers.map { it.files }, fallbackMode)
            Log.i(TAG, "${meta.title}: trying ${files.size} files from ${offers.joinToString { it.name }}")
            files.firstNotNullOfOrNull { (i, file) ->
                tried++
                var rejectedThis = false
                var errThis: Exception? = null
                val res = fetchOne(
                    r, meta, out, file, offers[i].extensionId, offers[i].name,
                    onFetchError = { errThis = it; fetchError = it },
                    onRejected = { rejectedThis = true },
                )
                if (res == null && file.lossless) {
                    if (errThis != null) flacFetchError = errThis
                    else if (rejectedThis) flacRejected = true
                }
                res
            }
        }
        if (fetched != null) {
            com.music.spotui.extensions.Extensions.downloaded(fetched.extensionId, meta.title)
            if (fetched.lossy != null && quality == com.music.spotui.data.preferences.DownloadQuality.FLAC) {
                val miss = when {
                    flacFetchError != null -> classifyThrowableMissReason(flacFetchError, online = isOnlineNow())
                    flacRejected -> FlacMissReason.FILE_REJECTED
                    !sawLosslessOffer -> FlacMissReason.NO_OFFER
                    else -> FlacMissReason.UNKNOWN
                }
                if (!r.allowLossyOverride && miss.isOutage) {
                    throw FlacOutageException(
                        message = flacFetchError?.message ?: "FLAC fetch outage (${miss.wireCode})",
                        missReason = miss,
                    )
                }
                return Fetched(
                    provider = fetched.provider,
                    isrcMatched = fetched.isrcMatched,
                    extensionId = fetched.extensionId,
                    lossy = fetched.lossy,
                    providerName = fetched.providerName,
                    bitDepth = fetched.bitDepth,
                    sampleRate = fetched.sampleRate,
                    bitrateKbps = fetched.bitrateKbps,
                    formatLabel = fetched.formatLabel,
                    flacMissReason = miss,
                )
            }
            return fetched
        }
        if (seen.isEmpty()) {
            val reason = diagnostics?.missReason ?: FlacMissReason.NO_OFFER
            throw Unavailable("no download source has this song", reason, diagnostics?.allProvidersRequireAuth == true)
        }
        fetchError?.let { throw IOException("none of the $tried files from ${seen.joinToString()} could be fetched: ${it.message}", it) }
        val finalReason = when {
            flacRejected || tried > 0 -> FlacMissReason.FILE_REJECTED
            !sawLosslessOffer -> FlacMissReason.NO_OFFER
            else -> diagnostics?.missReason ?: FlacMissReason.FILE_REJECTED
        }
        throw Unavailable("none of the $tried files from ${seen.joinToString()} could be used", finalReason)
    }

    /**
     * [file] saved into [out] and checked, or null when it could not be fetched or is not the song
     * ([onFetchError] hears of a failure that is not a refusal).
     */
    private fun logOffline(message: String) {
        Log.i(TAG, message)
        runCatching { app.myspoti.host.android.Logbook.log("offline: $message") }
    }

    private fun downloadRouteTag(file: app.myspoti.extensions.DownloadFile): String {
        if (file.format == "dash-flac") return "dash"
        if (file.headers.keys.any { it.equals("Authorization", ignoreCase = true) }) return "server-proxy"
        val host = file.url?.let { raw ->
            runCatching { java.net.URI(raw).host.orEmpty().lowercase(java.util.Locale.US) }.getOrDefault("")
        }.orEmpty()
        return when {
            host.endsWith(".qobuz.com") || host.endsWith(".akamaized.net") -> "direct-cdn"
            host.endsWith(".googlevideo.com") || host.endsWith(".youtube.com") -> "youtube-cdn"
            else -> "http"
        }
    }

    private fun formatSizeMb(bytes: Long): String =
        if (bytes >= 1024 * 1024) String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
        else "${bytes / 1024} KB"

    private suspend fun fetchOne(
        r: Request, meta: Meta, out: File, file: app.myspoti.extensions.DownloadFile, extensionId: String, extension: String,
        onFetchError: (Exception) -> Unit,
        onRejected: () -> Unit = {},
    ): Fetched? {
        currentCoroutineContext().ensureActive()
        setStatus(r.trackId, OfflineStatus.Downloading(-1f))
        val provider = file.provider ?: extension
        var label = provider
        val routeTag = downloadRouteTag(file)
        val startedAt = System.currentTimeMillis()
        var loggedFailure = false
        logOffline("${meta.title}: start [$provider, ${file.format}, $routeTag]")
        val ok = try {
            when {
                file.format == "dash-flac" -> runInterruptible(Dispatchers.IO) {
                    DashFlacRemux.download("data:application/dash+xml;base64,${file.manifest}", out, file.headers)
                }
                else -> fetchWithProgress(r.trackId, file.url!!, out, file.headers, verifyMagic = (file.transform == null))
            } && out.length() >= 10_000 && runInterruptible(Dispatchers.IO) {
                file.transform?.let { spec ->
                    val staged = File.createTempFile("download-transform-", ".partial", out.parentFile)
                    try {
                        out.inputStream().use { input -> staged.outputStream().use { output ->
                            app.myspoti.extensions.PatternedBlowfish.transform(input, output, spec)
                        } }
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("transform cancelled")
                        java.nio.file.Files.move(staged.toPath(), out.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally { staged.delete() }
                }
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: WriteFailedException) {
            throw e
        } catch (e: GatewayUnauthorizedException) {
            logOffline("${meta.title}: auth failed [$provider, $routeTag, ${System.currentTimeMillis() - startedAt}ms]: ${e.message}")
            throw e
        } catch (e: Exception) {
            loggedFailure = true
            Log.w(TAG, "${meta.title}: $label ${file.format}: ${e.message}")
            runCatching {
                app.myspoti.host.android.Logbook.log(
                    "offline: ${meta.title}: fetch failed [$label, ${file.format}, $routeTag, ${System.currentTimeMillis() - startedAt}ms]: ${e.javaClass.simpleName}: ${e.message}"
                )
            }
            if (e !is RejectedMediaException && e !is app.myspoti.extensions.ExtensionMediaHttp.Refused && !app.myspoti.extensions.SafeNet.isRefusal(e)) onFetchError(e)
            else onRejected()
            false
        }
        if (!ok) {
            if (!loggedFailure) {
                logOffline("${meta.title}: empty/short file [$label, ${file.format}, $routeTag, ${out.length()}B, ${System.currentTimeMillis() - startedAt}ms]")
            }
            return null
        }
        var flacInfo: FlacStreamInfo? = null
        var lossyInfo: LossyAudioInfo? = null
        val refused = runCatching {
            if (file.lossless) {
                val actual = checkFlacHeader(out, meta)
                flacInfo = actual
                label = downloadSourceLabel(provider, actual)
                if (file.bitDepth != null && file.bitDepth != actual.bitDepth)
                    Log.i(TAG, "${meta.title}: source labelled ${file.bitDepth}-bit, file is ${actual.bitDepth}-bit")
            } else {
                lossyInfo = checkAudio(out, meta)
            }
        }.exceptionOrNull()
        if (refused != null) {
            onRejected()
            logOffline("${meta.title}: rejected [$label, ${file.format}, $routeTag, ${formatSizeMb(out.length())}]: ${refused.message}")
            return null
        }
        if (!file.lossless) {
            val realCodec = OfflineStore.codecLabelFor(file.format, lossyInfo?.mimeType)
            val kbps = lossyInfo?.bitrateKbps ?: 0
            logOffline("${meta.title}: saved $realCodec [$label, $routeTag, ${kbps}kbps, ${formatSizeMb(out.length())}, ${System.currentTimeMillis() - startedAt}ms]")
            return Fetched(
                label, file.isrcMatched, extensionId, lossy = file.format,
                sampleRate = lossyInfo?.sampleRate, bitrateKbps = lossyInfo?.bitrateKbps,
                formatLabel = realCodec,
            )
        }
        logOffline("${meta.title}: saved FLAC [$label, $routeTag, ${flacInfo?.bitDepth ?: 0}-bit/${flacInfo?.sampleRate ?: 0}Hz, ${formatSizeMb(out.length())}, ${System.currentTimeMillis() - startedAt}ms, isrc=${if (file.isrcMatched) "yes" else "no"}]")
        return Fetched(
            label, file.isrcMatched, extensionId, providerName = provider,
            bitDepth = flacInfo?.bitDepth, sampleRate = flacInfo?.sampleRate,
            formatLabel = "FLAC",
        )
    }

    private data class LossyAudioInfo(val sampleRate: Int? = null, val bitrateKbps: Int? = null, val mimeType: String? = null)

    /**
     * A STREAMINFO read on the saved file: anything that is not a FLAC file (an encrypted or
     * AAC stream) is refused, a preview or another cut is caught (the header states the real
     * length). Bit depth and sample rate come from the file, not the extension's label.
     */
    private fun checkFlacHeader(file: File, meta: Meta): FlacStreamInfo {
        val actual = runCatching {
            file.inputStream().use { s ->
                val head = ByteArray(42); var off = 0
                while (off < head.size) { val n = s.read(head, off, head.size - off); if (n < 0) break; off += n }
                flacStreamInfo(head.copyOf(off))
            }
        }.getOrNull() ?: throw Unavailable("the source did not send a FLAC file", FlacMissReason.FILE_REJECTED)
        checkLength(actual.durationSeconds, meta)
        Log.d(TAG, "${meta.title}: FLAC ${actual.durationSeconds}s, ${actual.bitDepth}-bit, ${actual.sampleRate} Hz")
        return actual
    }

    /** An M4A / MP3 as served: the phone's own extractor must find an audio track of the song's length. */
    private fun checkAudio(file: File, meta: Meta): LossyAudioInfo {
        val extractor = android.media.MediaExtractor()
        var extractedRate: Int? = null
        var extractedBitrateKbps: Int? = null
        var extractedMime: String? = null
        val seconds = try {
            extractor.setDataSource(file.path)
            val format = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
                .firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw Unavailable("the source did not send an audio file", FlacMissReason.FILE_REJECTED)
            extractedMime = format.getString(android.media.MediaFormat.KEY_MIME)
            if (format.containsKey(android.media.MediaFormat.KEY_SAMPLE_RATE)) {
                extractedRate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE).takeIf { it > 0 }
            }
            if (format.containsKey(android.media.MediaFormat.KEY_BIT_RATE)) {
                extractedBitrateKbps = (format.getInteger(android.media.MediaFormat.KEY_BIT_RATE) / 1000).takeIf { it > 0 }
            }
            if (format.containsKey(android.media.MediaFormat.KEY_DURATION)) format.getLong(android.media.MediaFormat.KEY_DURATION) / 1_000_000 else -1L
        } catch (e: IOException) {
            throw Unavailable("the file could not be read: ${e.message}", FlacMissReason.FILE_REJECTED)
        } finally {
            extractor.release()
        }
        // No length in the track's header (some MP3 streams): the file's own metadata is asked next.
        val known = seconds.takeIf { it > 0 } ?: runCatching {
            android.media.MediaMetadataRetriever().let { r ->
                try {
                    r.setDataSource(file.path)
                    if (extractedBitrateKbps == null) {
                        extractedBitrateKbps = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE)
                            ?.toIntOrNull()?.div(1000)?.takeIf { it > 0 }
                    }
                    r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000)
                } finally { r.release() }
            }
        }.getOrNull()?.takeIf { it > 0 }
        if (known != null) checkLength(known, meta)
        else Log.w(TAG, "${meta.title}: length of the file unknown, not compared with the song's")
        val resolvedKbps = extractedBitrateKbps ?: known?.takeIf { it > 0 }?.let { sec ->
            ((file.length() * 8) / (sec * 1000L)).toInt().takeIf { it in 16..2000 }
        }
        return LossyAudioInfo(sampleRate = extractedRate, bitrateKbps = resolvedKbps, mimeType = extractedMime)
    }

    private fun checkLength(seconds: Long, meta: Meta) {
        lengthMismatch(seconds, meta.durationMs)?.let { throw Unavailable("backed out: $it", FlacMissReason.FILE_REJECTED) }
    }

    private data class Meta(
        val title: String, val artist: String, val album: String, val albumId: String,
        val durationMs: Long, val coverUrl: String, val isrc: String?,
    )

    /** The request, completed by Spotify's track (ISRC, and anything the list lacked). */
    private suspend fun spotifyMeta(r: Request): Meta {
        val api = app.myspoti.host.android.MyspotiRuntime.api
        val uri = "spotify:track:${r.trackId}"
        val t = runCatching { api.catalog.track(uri) }.onFailure { Log.w(TAG, "${r.title}: Spotify track: $it") }.getOrNull()
        val isrc = runCatching { api.catalog.isrc(uri) }.onFailure { Log.w(TAG, "${r.title}: ISRC: $it") }.getOrNull()
        val cover = r.coverUrl.ifBlank { t?.album?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty() }
        return Meta(
            title = r.title.ifBlank { t?.name.orEmpty() },
            artist = r.artist.ifBlank { t?.artists?.joinToString(", ") { it.name }.orEmpty() },
            album = r.album.ifBlank { t?.album?.name.orEmpty() },
            albumId = r.albumId.ifBlank { t?.album?.uri?.substringAfterLast(':').orEmpty() },
            durationMs = r.durationMs.takeIf { it > 0 } ?: t?.durationMs ?: 0L,
            coverUrl = cover,
            isrc = isrc?.let(::normalizeIsrc),
        ).also { if (it.title.isBlank() || it.artist.isBlank()) throw Unavailable("no track metadata") }
    }

    private suspend fun httpGet(url: String, out: File) = runInterruptible {
        InterruptibleHttp.read(YouTubeSource.http.newCall(okhttp3.Request.Builder().url(url).build())) { res ->
            if (!res.isSuccessful) throw IOException("HTTP ${res.code}")
            val body = res.body ?: throw IOException("empty body")
            out.outputStream().use { body.byteStream().copyTo(it) }
        }
    }

    /**
     * Downloads the file URL into [out] with HTTP **Range** requests in chunks,
     * reporting progress: a plain streaming GET with a browser User-Agent and the
     * extension's headers, retried per chunk on resets.
     */
    private suspend fun fetchWithProgress(
        trackId: String,
        url: String,
        out: File,
        headers: Map<String, String> = emptyMap(),
        verifyMagic: Boolean = false,
    ): Boolean {
        val total = java.util.concurrent.atomic.AtomicLong(-1L)
        val watcher = scope.launch {
            while (isActive) {
                val t = total.get()
                if (t > 0) setStatus(trackId, OfflineStatus.Downloading((out.length().toFloat() / t).coerceIn(0f, 1f)))
                delay(400)
            }
        }
        try {
            return runInterruptible(Dispatchers.IO) {
                rangedDownload(url, out, -1L, headers, verifyMagic = verifyMagic) { total.set(it) }
            }
        } finally {
            watcher.cancel()
            if (currentCoroutineContext().isActive) {
                setStatus(trackId, OfflineStatus.Downloading(-1f))
            }
        }
    }

    internal data class PartResumeMeta(
        val url: String,
        val etag: String? = null,
        val lastModified: String? = null,
        val total: Long = -1L,
    )

    internal fun partMetaFile(partFile: File): File = File(partFile.parentFile, "${partFile.name}.meta")

    private fun readPartMeta(partFile: File): PartResumeMeta? {
        val metaFile = partMetaFile(partFile)
        if (!metaFile.isFile) return null
        return runCatching {
            val o = JSONObject(metaFile.readText())
            PartResumeMeta(
                url = o.optString("url"),
                etag = o.optString("etag").takeIf { it.isNotBlank() },
                lastModified = o.optString("lastModified").takeIf { it.isNotBlank() },
                total = o.optLong("total", -1L),
            )
        }.getOrNull()
    }

    private fun writePartMeta(partFile: File, meta: PartResumeMeta) {
        runCatching {
            val o = JSONObject()
                .put("url", meta.url)
                .put("total", meta.total)
                .apply { meta.etag?.let { put("etag", it) } }
                .apply { meta.lastModified?.let { put("lastModified", it) } }
            partMetaFile(partFile).writeText(o.toString())
        }
    }

    /** Rejects HTML error pages, JSON payloads, scripts, images, etc. before writing a single byte to disk. */
    internal fun isRejectedMediaContentType(contentType: String?): Boolean {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        if (mime.isEmpty()) return false
        if (mime.startsWith("audio/") || mime == "application/octet-stream" || mime == "binary/octet-stream" ||
            mime == "video/mp4" || mime == "video/webm" || mime == "application/ogg" || mime == "application/x-flac"
        ) {
            return false
        }
        return mime.startsWith("text/") || mime.startsWith("image/") ||
            mime == "application/json" || mime == "application/xml" || mime == "application/xhtml+xml" ||
            mime.endsWith("+json") || mime.endsWith("+xml") ||
            mime == "application/javascript" || mime == "application/ecmascript" ||
            mime.startsWith("multipart/")
    }

    /** RFC 9110 §13.1.5: only strong ETags (never `W/"..."`) are valid in `If-Range`. */
    internal fun isStrongEtag(etag: String?): Boolean =
        !etag.isNullOrBlank() && !etag.trim().startsWith("W/", ignoreCase = true)

    /** Checks standard audio container magic headers (`fLaC`, `ftyp`/M4A, `OggS`, WebM EBML, `ID3`, MPEG/ADTS sync, `RIFF`). */
    internal fun hasValidAudioMagic(head: ByteArray): Boolean {
        if (head.size < 4) return false
        val b0 = head[0].toInt() and 0xFF
        val b1 = head[1].toInt() and 0xFF
        val b2 = head[2].toInt() and 0xFF
        val b3 = head[3].toInt() and 0xFF
        // fLaC
        if (b0 == 0x66 && b1 == 0x4C && b2 == 0x61 && b3 == 0x43) return true
        // OggS
        if (b0 == 0x4F && b1 == 0x67 && b2 == 0x67 && b3 == 0x53) return true
        // ID3 (MP3)
        if (b0 == 0x49 && b1 == 0x44 && b2 == 0x33) return true
        // Raw MP3 / ADTS AAC frame sync (0xFF 0xE0..0xFF, e.g. 0xFF 0xFB / 0xFF 0xF3 / 0xFF 0xF1)
        if (b0 == 0xFF && (b1 and 0xE0) == 0xE0 && (b1 and 0x06) != 0x00 || (b0 == 0xFF && (b1 == 0xF1 || b1 == 0xF9))) return true
        // WebM / Matroska EBML header (0x1A 0x45 0xDF 0xA3)
        if (b0 == 0x1A && b1 == 0x45 && b2 == 0xDF && b3 == 0xA3) return true
        // RIFF / WAV
        if (b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46) return true
        // ISO BMFF / MP4 / M4A: bytes 4..7 == "ftyp"
        if (head.size >= 8 &&
            head[4] == 0x66.toByte() && head[5] == 0x74.toByte() &&
            head[6] == 0x79.toByte() && head[7] == 0x70.toByte()
        ) return true
        return false
    }

    internal fun hasValidAudioMagic(file: File): Boolean {
        if (!file.isFile || file.length() <= 0L) return false
        return runCatching {
            file.inputStream().use { s ->
                val head = ByteArray(16)
                var off = 0
                while (off < head.size) {
                    val n = s.read(head, off, head.size - off)
                    if (n < 0) break
                    off += n
                }
                hasValidAudioMagic(head.copyOf(off))
            }
        }.getOrDefault(false)
    }

    private fun isDiskFullException(e: Throwable): Boolean {
        val msg = e.message.orEmpty().lowercase()
        return msg.contains("enospc") || msg.contains("no space left") || msg.contains("disk full")
    }

    /**
     * The byte range loop, shared with [PodcastDownloader]: a publisher's MP3 is fetched the
     * same way (follows the 302s to podtrac/radiofrance/simplecast, validates ETag/If-Range on
     * resume, rejects non-audio Content-Type before writing bytes, restarts cleanly from byte 0
     * on 200 OK / 416 / mismatched ETag, retries each chunk three times).
     */
    internal fun rangedDownload(
        url: String,
        out: File,
        knownTotal: Long,
        headers: Map<String, String> = emptyMap(),
        verifyMagic: Boolean = false,
        openHttp: (url: String, headers: Map<String, String>, fixed: Map<String, String>, timeoutMs: Int) -> app.myspoti.extensions.ExtensionMediaHttp.Opened =
            { u, h, f, t -> MediaHttp.open(u, headers = h, fixed = f, timeoutMs = t) },
        onTotal: ((Long) -> Unit)? = null,
    ): Boolean {
        val chunk = 16L * 1024 * 1024 // 16 MB: fewer Range requests for large FLAC files
        var total = knownTotal
        var savedEtag: String? = null
        var savedLastModified: String? = null
        var restarts = 0

        val existingMeta = if (out.isFile && out.length() > 0L) readPartMeta(out) else null
        val canResume = existingMeta != null &&
            existingMeta.url == url &&
            (isStrongEtag(existingMeta.etag) || !existingMeta.lastModified.isNullOrBlank()) &&
            (knownTotal <= 0L || out.length() < knownTotal) &&
            (existingMeta.total <= 0L || out.length() <= existingMeta.total)

        if (canResume) {
            savedEtag = existingMeta!!.etag
            savedLastModified = existingMeta.lastModified
            if (total <= 0L && existingMeta.total > 0L) total = existingMeta.total
        } else {
            partMetaFile(out).delete()
        }
        if (total > 0) onTotal?.invoke(total)

        java.io.RandomAccessFile(out, "rw").use { output ->
            if (!canResume) {
                output.setLength(0)
            }
            while (true) {
                if (total in 1..output.length()) break
                // A chunk is [start, end]; a retry resumes where the bytes stopped, never re-appends.
                val end = if (total > 0) minOf(output.length() + chunk - 1, total - 1) else output.length() + chunk - 1
                var done = false
                var restartFromZero = false
                var attempt = 0
                yieldToPlayer()
                while (true) {
                    attempt++
                    val position = output.length()
                    var retryDelayMs = 1_000L * attempt
                    val reqFixed = LinkedHashMap<String, String>().apply {
                        put("User-Agent", DownloadUa)
                        put("Range", "bytes=$position-$end")
                        if (position > 0L) {
                            // RFC 9110 §13.1.5: send ONLY strong ETags in If-Range, else fall back to Last-Modified.
                            val validator = savedEtag?.takeIf(::isStrongEtag) ?: savedLastModified
                            if (!validator.isNullOrBlank()) put("If-Range", validator)
                        }
                    }
                    // The safe client (see MediaHttp): redirects followed by hand and re-checked, the headers kept on their own host only.
                    try {
                        openHttp(url, headers, reqFixed, 60_000).use { conn ->
                            val code = conn.response.code
                            if (code == 416) {
                                val rangeTotal = contentRangeTotal(conn.response.header("Content-Range"))
                                if (position > 0L && rangeTotal != null && rangeTotal == position) {
                                    done = true
                                    return@use
                                }
                                if (position > 0L && restarts < 2) {
                                    restarts++
                                    output.setLength(0)
                                    savedEtag = null
                                    savedLastModified = null
                                    total = knownTotal
                                    partMetaFile(out).delete()
                                    restartFromZero = true
                                    return@use
                                }
                                throw IOException("stream HTTP 416")
                            }
                            if (code == 401 && (com.music.spotui.extensions.GatewayAuthManager.matchesGatewayOrigin(url) || url.contains("/v1/grants/"))) {
                                throw GatewayUnauthorizedException("stream HTTP 401")
                            }
                            if (code == 429 || code == 503) {
                                val retryAfter = conn.response.header("Retry-After")?.trim()?.toLongOrNull()
                                retryDelayMs = retryAfter?.let { (it * 1_000L).coerceIn(2_000L, 15_000L) } ?: (3_000L * attempt)
                                throw IOException("stream HTTP $code")
                            }
                            if (code !in 200..299) throw IOException("stream HTTP $code")

                            // Reject HTML error pages / non-audio payloads BEFORE writing any bytes to disk.
                            val contentType = conn.response.header("Content-Type")
                            if (isRejectedMediaContentType(contentType)) {
                                throw RejectedMediaException("rejected non-audio Content-Type: $contentType")
                            }

                            val respEtag = conn.response.header("ETag")?.trim()?.takeIf { it.isNotBlank() }
                            val respLastMod = conn.response.header("Last-Modified")?.trim()?.takeIf { it.isNotBlank() }
                            val full = code != 206 // server returned 200 OK (ignored Range or If-Range failed) → truncate and write from byte 0
                            if (full) {
                                output.setLength(0)
                                savedEtag = respEtag
                                savedLastModified = respLastMod
                                total = conn.response.header("Content-Length")?.toLongOrNull()?.takeIf { it > 0 } ?: knownTotal
                                if (total > 0) onTotal?.invoke(total)
                                if (savedEtag != null || savedLastModified != null) {
                                    writePartMeta(out, PartResumeMeta(url, savedEtag, savedLastModified, total))
                                } else {
                                    partMetaFile(out).delete()
                                }
                            } else {
                                // Validate ETag / Last-Modified consistency when resuming past byte 0.
                                val etagMismatch = position > 0L && savedEtag != null && respEtag != null && savedEtag != respEtag
                                val lastModMismatch = position > 0L && savedEtag == null && savedLastModified != null && respLastMod != null && savedLastModified != respLastMod
                                if (etagMismatch || lastModMismatch) {
                                    if (restarts < 2) {
                                        restarts++
                                        output.setLength(0)
                                        savedEtag = null
                                        savedLastModified = null
                                        total = knownTotal
                                        partMetaFile(out).delete()
                                        restartFromZero = true
                                        return@use
                                    }
                                    throw IOException("mismatched ETag/Last-Modified on resume")
                                }
                                // A part must be the one asked for: bytes from elsewhere in the file would be
                                // written at the wrong place and make a file that plays wrong.
                                val span = contentRangeSpan(conn.response.header("Content-Range"))
                                if (span == null || span.first != position || span.last > end)
                                    throw IOException("stream sent ${conn.response.header("Content-Range") ?: "no Content-Range"} for bytes $position-$end")
                                if (total <= 0) {
                                    contentRangeTotal(conn.response.header("Content-Range"))?.let {
                                        total = it
                                        onTotal?.invoke(total)
                                    }
                                }
                                if (savedEtag == null && respEtag != null) savedEtag = respEtag
                                if (savedLastModified == null && respLastMod != null) savedLastModified = respLastMod
                                if (savedEtag != null || savedLastModified != null) {
                                    writePartMeta(out, PartResumeMeta(url, savedEtag, savedLastModified, total))
                                }
                            }
                            output.seek(output.length())
                            val expected = if (full) -1L else end - position + 1
                            var got = 0L
                            conn.response.body.byteStream().use { input ->
                                val buf = ByteArray(256 * 1024)
                                while (true) {
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    // Never more than the part asked for, whatever the server sends after it.
                                    val keep = if (expected >= 0) minOf(n.toLong(), expected - got).toInt() else n
                                    try {
                                        output.write(buf, 0, keep)
                                    } catch (we: IOException) {
                                        if (isDiskFullException(we)) throw WriteFailedException("ENOSPC: ${we.message}", we)
                                        throw we
                                    }
                                    got += keep
                                    if (expected in 0..got) break
                                }
                            }
                            if (full) {
                                if (total > 0 && got != total) throw IOException("truncated $got of $total bytes")
                                done = true
                            } else {
                                if (got == 0L) throw IOException("empty 206 chunk at $position")
                            }
                        }
                        break
                    } catch (e: IOException) {
                        if (e is RejectedMediaException || e is WriteFailedException || e is GatewayUnauthorizedException || isDiskFullException(e)) throw e
                        if (attempt >= 3 || !isOnlineNow() || e is app.myspoti.extensions.ExtensionMediaHttp.Refused || app.myspoti.extensions.SafeNet.isRefusal(e)) throw e
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("cancelled")
                        Log.w(TAG, "chunk at ${output.length()} failed (attempt $attempt): ${e.message}")
                        runCatching { app.myspoti.host.android.Logbook.log("offline: chunk retry #$attempt at ${output.length() / 1024}KB: ${e.message}") }
                        try {
                            Thread.sleep(retryDelayMs)
                        } catch (ie: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw java.io.InterruptedIOException("cancelled")
                        }
                    }
                }
                if (restartFromZero) continue
                if (done) break
                if (total in 1..output.length()) break
            }
        }
        if (out.length() <= 0L) {
            partMetaFile(out).delete()
            throw RejectedMediaException("downloaded file is empty")
        }
        if (verifyMagic && !hasValidAudioMagic(out)) {
            partMetaFile(out).delete()
            throw RejectedMediaException("downloaded file has invalid audio magic header")
        }
        partMetaFile(out).delete()
        return true
    }

    /**
     * The song playing here is loading: downloads wait (up to 30 s) so they do not starve
     * it, or the player's stall watchdog would take it for stuck and skip it.
     */
    private fun yieldToPlayer() {
        var waited = 0
        while (waited < 30_000 && playerStarving()) {
            Thread.sleep(500); waited += 500
        }
    }

    private fun playerStarving(): Boolean = runCatching {
        com.music.spotui.di.SongPlayer.isPlaying() && com.music.spotui.di.SongPlayer.isBuffering &&
            com.music.spotui.di.SongPlayer.activeDevice.value == null && !com.music.spotui.di.LocalPlayer.active.value
    }.getOrDefault(false)

    // ── Pure helpers (unit-tested) ──

    /** File hosts expect a browser-ish User-Agent on downloads. */
    internal const val DownloadUa =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

    internal data class FlacStreamInfo(val sampleRate: Int, val bitDepth: Int, val channels: Int, val totalSamples: Long) {
        val durationSeconds: Long get() = totalSamples / sampleRate
    }

    /** The first metadata block must be the complete, 34-byte FLAC STREAMINFO block. */
    internal fun flacStreamInfo(head: ByteArray): FlacStreamInfo? {
        if (head.size < 42 || String(head, 0, 4, Charsets.US_ASCII) != "fLaC") return null
        if ((head[4].toInt() and 0x7F) != 0 || head[5] != 0.toByte() || head[6] != 0.toByte() || head[7] != 34.toByte()) return null
        // Bytes 18..25: sample rate (20 bits), channels (3), bits/sample (5), total samples (36).
        var bits = 0L
        for (i in 18..25) bits = (bits shl 8) or (head[i].toLong() and 0xFF)
        val sampleRate = (bits ushr 44).toInt()
        val channels = ((bits ushr 41) and 7).toInt() + 1
        val bitDepth = ((bits ushr 36) and 31).toInt() + 1
        val totalSamples = bits and 0xFFFFFFFFFL
        if (sampleRate !in 1..768_000 || bitDepth !in 4..32 || totalSamples <= 0) return null
        return FlacStreamInfo(sampleRate, bitDepth, channels, totalSamples)
    }

    /** Length from a checked FLAC STREAMINFO header. */
    internal fun flacDurationSec(head: ByteArray): Int? = flacStreamInfo(head)?.durationSeconds?.toInt()

    /** Strip descriptive quality suffixes before appending what the file actually contains. */
    internal fun providerWithoutQuality(provider: String): String = provider.trim()
        .replace(Regex("(?i)(?:\\s+(?:\\d{1,2}\\s*-?\\s*bit|hi[- ]?res))+$"), "").trim()

    internal fun downloadSourceLabel(provider: String, actual: FlacStreamInfo): String {
        val rate = if (actual.sampleRate % 1000 == 0) (actual.sampleRate / 1000).toString()
            else "%.1f".format(java.util.Locale.ROOT, actual.sampleRate / 1000.0)
        return "${providerWithoutQuality(provider)} ${actual.bitDepth}-bit · $rate kHz"
    }

    /** The best [downloadFit]. */
    internal const val BEST_FIT = 3
    /** How long the best fit waits for the extensions above it, once it is in. */
    private const val GRACE_BEST_MS = 2_000L
    /** How long a lesser fit waits for a better one from a slower extension. */
    private const val GRACE_MS = 8_000L

    /**
     * How well [file] fits [quality], up to [BEST_FIT]. Mirrors the extension's own ladder, because
     * this ordering is applied after the files arrive and can otherwise overrule what was asked for:
     *
     * FLAC wants the best master — 24-bit before 16-bit, a lossy copy last but still kept.
     * LOSSY wants the best rate inside 96–320: the higher the rate the better, and a FLAC only when
     * no lossy copy of the song exists at all (it is last, since this setting did not ask for it).
     */
    internal fun downloadFit(
        quality: com.music.spotui.data.preferences.DownloadQuality,
        file: app.myspoti.extensions.DownloadFile,
        fallbackMode: com.music.spotui.data.preferences.FlacFallbackMode = com.music.spotui.data.preferences.FlacFallbackMode.COMPRESS_FALLBACK,
    ): Int = when (quality) {
        com.music.spotui.data.preferences.DownloadQuality.MEDIUM,
        com.music.spotui.data.preferences.DownloadQuality.LOSSY -> when {
            !file.lossless -> 3
            else -> 1
        }
        else -> when {
            !file.lossless -> if (fallbackMode == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT) 0 else 1
            (file.bitDepth ?: 16) > 16 -> 3
            else -> 2
        }
    }

    /** Whether native lossy YTM fallback is allowed under [quality] and [fallbackMode]. */
    internal fun allowsDirectYtmFallback(
        quality: com.music.spotui.data.preferences.DownloadQuality,
        fallbackMode: com.music.spotui.data.preferences.FlacFallbackMode,
    ): Boolean = quality != com.music.spotui.data.preferences.DownloadQuality.FLAC ||
        fallbackMode != com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT

    /**
     * Unified fallback policy when FLAC was not obtained:
     * - Confirmed FLAC absence -> normal mode falls back to AAC/Opus; strict mode skips.
     * - FLAC check outage -> NEVER silently downgrade a batch to AAC/Opus; park for consolidated alert.
     * - Explicit user lossy override (ONLY outside strict mode) -> allows AAC/Opus download.
     */
    internal fun decideFlacFallback(
        quality: com.music.spotui.data.preferences.DownloadQuality,
        fallbackMode: com.music.spotui.data.preferences.FlacFallbackMode,
        missReason: FlacMissReason,
        hadOutageSignal: Boolean,
        allowLossyOverride: Boolean = false,
    ): FlacFallbackDecision {
        if (quality != com.music.spotui.data.preferences.DownloadQuality.FLAC) {
            return FlacFallbackDecision.ALLOW_LOSSY_FALLBACK
        }
        if (allowLossyOverride && fallbackMode != com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT) {
            return FlacFallbackDecision.ALLOW_LOSSY_FALLBACK
        }
        if (hadOutageSignal || missReason.isOutage) {
            return FlacFallbackDecision.PARK_FOR_OUTAGE
        }
        return if (fallbackMode == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT) {
            FlacFallbackDecision.SKIP_STRICT
        } else {
            FlacFallbackDecision.ALLOW_LOSSY_FALLBACK
        }
    }

    /** Limited 1 transient retry on working network; never queues retries when cancelled or offline. */
    internal fun shouldRetryTransient(
        reason: FlacMissReason,
        priorRetries: Int,
        networkWorking: Boolean,
        cancelled: Boolean,
    ): Boolean = !cancelled && networkWorking && priorRetries < 1 &&
        (reason == FlacMissReason.TIMEOUT || reason == FlacMissReason.RATE_LIMITED)

    /** A compressed copy is never marked as an upgraded FLAC (especially in strict mode). */
    internal fun canMarkAsUpgradedFlac(savedIsFlac: Boolean, @Suppress("UNUSED_PARAMETER") strictMode: Boolean): Boolean =
        savedIsFlac

    /**
     * The files of a round's [offers] (best first, as [Extensions.download] gave them) in the
     * order they are tried, each with its offer's index: best fit, then the exact recording
     * (found by ISRC), then the offers' order, then each extension's own order.
     * In strict FLAC mode, lossy files (fit <= 0) are excluded.
     */
    internal fun downloadOrder(
        quality: com.music.spotui.data.preferences.DownloadQuality,
        offers: List<List<app.myspoti.extensions.DownloadFile>>,
        fallbackMode: com.music.spotui.data.preferences.FlacFallbackMode = com.music.spotui.data.preferences.FlacFallbackMode.COMPRESS_FALLBACK,
    ): List<Pair<Int, app.myspoti.extensions.DownloadFile>> =
        offers.flatMapIndexed { i, files -> files.map { i to it } }
            .filter { downloadFit(quality, it.second, fallbackMode) > 0 }
            .sortedWith(compareByDescending<Pair<Int, app.myspoti.extensions.DownloadFile>> { downloadFit(quality, it.second, fallbackMode) }.thenByDescending { it.second.isrcMatched })

    /** Why a file of [seconds] is not the song of [durationMs], or null when it is (or the song's length is unknown). */
    internal fun lengthMismatch(seconds: Long, durationMs: Long): String? {
        val expected = durationMs / 1000
        return when {
            expected <= 0 -> null
            seconds < expected - SHORTER_MAX -> "the file is ${seconds}s, the song ${expected}s (a preview)"
            seconds > expected + LONGER_MAX -> "the file is ${seconds}s, the song ${expected}s (another version)"
            else -> null
        }
    }

    /**
     * Picks the best YTM fallback audio stream index by bitrate: lowest positive bitrate for
     * [lossy], highest positive bitrate otherwise; ignores unknown (<= 0) bitrates when any
     * positive entry exists.
     */
    internal fun pickYtmStreamIndex(bitrates: List<Int>, lossy: Boolean): Int? {
        if (bitrates.isEmpty()) return null
        val valid = bitrates.indices.filter { bitrates[it] > 0 }
        val pool = if (valid.isNotEmpty()) valid else bitrates.indices.toList()
        return if (lossy) pool.minByOrNull { bitrates[it] } else pool.maxByOrNull { bitrates[it] }
    }

    /** "bytes 0-99/1234" → 1234; null when absent or "*". */
    /** "bytes 100-199/1234" → 100..199; null when absent or not that shape. */
    fun contentRangeSpan(header: String?): LongRange? {
        val m = Regex("""^\s*bytes\s+(\d+)-(\d+)/(\d+|\*)\s*$""", RegexOption.IGNORE_CASE).find(header ?: return null) ?: return null
        val first = m.groupValues[1].toLongOrNull() ?: return null
        val last = m.groupValues[2].toLongOrNull() ?: return null
        return if (last >= first) first..last else null
    }

    fun contentRangeTotal(header: String?): Long? =
        header?.substringAfterLast('/', "")?.trim()?.toLongOrNull()?.takeIf { it > 0 }

    /** "US-UM7-17-03861" / "usum71703861" → "USUM71703861"; null when not an ISRC. */
    fun normalizeIsrc(raw: String): String? =
        raw.uppercase().filter { it.isLetterOrDigit() }.takeIf { Regex("[A-Z]{2}[A-Z0-9]{3}\\d{7}").matches(it) }
}
