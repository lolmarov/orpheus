package com.music.spotui.data.offline

import android.util.Log
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.preferences.isDownloadsEnabled
import com.music.spotui.di.Graph
import com.music.spotui.extensions.MediaHttp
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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Download keys of podcast episodes ("episode:<id>"): never a Spotify track id. */
internal const val EPISODE_PREFIX = "episode:"

internal fun isEpisodeKey(id: String) = id.startsWith(EPISODE_PREFIX)

/** The download key of an episode row, or null for a music track. */
internal fun episodeKeyOf(song: SongsModel) = song.url.takeIf { isEpisodeKey(it) }

/**
 * Downloads podcast episodes for offline listening — a separate path from
 * [OfflineDownloader], which is the songs' one (download-source extensions).
 *
 * Spotify never hands out an episode's audio in GraphQL: the Web Player asks
 * `soundfinder/v1/unauth/episode/<id>/com.widevine.alpha`, which returns either the
 * publisher's own clear file (`passthroughUrl`, an MP3/M4A behind podtrac/radiofrance
 * redirects) or only a Widevine-encrypted MP4. Only the clear file is usable here, so:
 *
 * - the URL is resolved right before the GET (the links are signed and expire),
 * - `passthrough = NONE` (Spotify-exclusive shows) is refused, with a message, and no
 *   DRM is ever attempted,
 * - the file is fetched with the same byte-range loop as music downloads, then checked
 *   (content type, magic bytes, size) before it is kept,
 * - it is encrypted in place and indexed with [OfflineTrack.KIND_PODCAST], in the same
 *   store as the songs, under an `episode:<id>` key.
 *
 * One worker only: episodes run 10–150 MB and three downloads starved the player.
 */
object PodcastDownloader {
    private const val TAG = "PodcastDl"
    /** Below this, what came back is an error page or a stub, not an episode. */
    internal const val MIN_BYTES = 100_000L

    data class Request(
        val trackId: String,
        val title: String,
        val artist: String,
        val album: String,
        val coverUrl: String,
        val durationMs: Long,
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", trackId).put("title", title)
            .put("artist", artist).put("album", album).put("duration", durationMs).put("cover", coverUrl)

        companion object {
            fun of(s: SongsModel) = Request(
                trackId = s.url, title = s.title, artist = s.singer, album = s.album,
                coverUrl = s.coverUri, durationMs = s.durationMs.toLong(),
            )
            fun fromJson(o: JSONObject) = Request(
                o.getString("id"), o.optString("title"), o.optString("artist"), o.optString("album"),
                o.optString("cover"), o.optLong("duration"),
            )
        }
    }

    /** A refusal worth telling the user about; [messageRes] is the localized text. */
    internal class Unavailable(val messageRes: Int, why: String) : Exception(why)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Episode keys queued, downloading, or whose last attempt was refused. */
    val requests: SnapshotStateMap<String, Request> = mutableStateMapOf()
    private val queue = Channel<Request>(Channel.UNLIMITED)
    /** Waiting requests, in order (persisted in podcasts-pending.json: a restart resumes them). */
    private val pending = LinkedHashMap<String, Request>()
    private val pendingWriteLock = Any()
    private var pendingRevision = 0L
    private var lastWrittenRevision = -1L
    private var restoreGeneration = 0L
    private var restoreJob: Job? = null
    private val retryStoreLock = Any()
    private val running = ConcurrentHashMap<String, Job>()
    private val queuedIds = ConcurrentHashMap<String, Request>()
    private val activeIds = ConcurrentHashMap<String, Request>()
    @Volatile private var started = false
    @Volatile private var networkPaused = false
    internal var downloadForTests: (suspend (Request) -> OfflineTrack)? = null
    internal var beforeApplyRestoreForTests: (suspend () -> Unit)? = null
    internal var beforeWritePendingForTests: ((revision: Long, items: List<Request>) -> Unit)? = null

    private data class PendingSnapshot(
        val revision: Long,
        val targetFile: File?,
        val items: List<Request>,
    )

    private fun currentOwnerContext(): Pair<File?, String?> {
        val dir = runCatching { OfflineStore.audioDir.parentFile }.getOrNull()
        val owner = dir?.let { File(it, "owner") }?.takeIf { it.isFile }?.let { f ->
            runCatching { f.readText().trim().ifBlank { null } }.getOrNull()
        }
        return dir to owner
    }

    private fun capturePendingSnapshotLocked(): PendingSnapshot {
        val rev = ++pendingRevision
        val target = runCatching { OfflineStore.podcastPendingFile }.getOrNull()
        return PendingSnapshot(rev, target, pending.values.toList())
    }

    private fun writePendingSnapshot(snapshot: PendingSnapshot) {
        beforeWritePendingForTests?.invoke(snapshot.revision, snapshot.items)
        val target = snapshot.targetFile ?: return
        synchronized(pendingWriteLock) {
            if (snapshot.revision <= lastWrittenRevision) return
            val latestRev = synchronized(pending) { pendingRevision }
            if (snapshot.revision < latestRev) return
            val currentTarget = runCatching { OfflineStore.podcastPendingFile }.getOrNull()
            if (currentTarget != null && currentTarget != target) return
            lastWrittenRevision = snapshot.revision
            runCatching {
                val a = JSONArray()
                snapshot.items.forEach { a.put(it.toJson()) }
                com.music.spotui.data.writeTextSafely(target, a.toString())
            }
        }
    }

    private fun hasNetworkNow(): Boolean = runCatching { OfflineStore.hasNetwork(Graph.app) }.getOrDefault(true)

    private fun isOnlineNow(): Boolean = runCatching { OfflineStore.isOnline(Graph.app) }.getOrDefault(true)

    fun activeSummary(): OfflineDownloader.ActiveSummary = synchronized(pending) {
        val current = running.keys.firstNotNullOfOrNull { pending[it]?.title }
            ?: pending.values.firstOrNull()?.title
        OfflineDownloader.ActiveSummary(pending.size, current)
    }

    private fun syncService() {
        runCatching { OfflineDownloadService.sync(Graph.app) }
    }

    private fun start() {
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
            scope.launch {
                for (r in queue) {
                    synchronized(pending) { queuedIds.remove(r.trackId, r) }
                    activeIds[r.trackId] = r
                    try {
                        work(r)
                    } catch (e: CancellationException) {
                        if (!currentCoroutineContext().isActive) throw e
                    } catch (t: Throwable) {
                        Log.w(TAG, "podcast worker error on ${r.title}", t)
                    } finally {
                        activeIds.remove(r.trackId, r)
                        maybeResumeAfterWork(r.trackId)
                        syncService()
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
        if (networkPaused || !isOnlineNow()) return
        val r = synchronized(pending) { pending[trackId] } ?: return
        if (running.containsKey(trackId) || activeIds.containsKey(trackId) || queuedIds.containsKey(trackId)) return
        start()
        queueRequest(r)
        syncService()
    }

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

    private fun loadPersistedRetries(): List<Pair<Request, OfflineStatus?>> =
        synchronized(retryStoreLock) {
            OfflineRetryStore.read(OfflineRetryStore.podcastFile()).mapNotNull { o ->
                runCatching {
                    val req = Request.fromJson(o)
                    val status = storedOutcome(o.optString("_status").takeIf { it.isNotBlank() })
                    req to status
                }.getOrNull()
            }
        }

    private fun persistedRetryRequest(trackId: String): Request? =
        loadPersistedRetries().firstOrNull { it.first.trackId == trackId }?.first

    private fun persistRetryRequest(r: Request, status: OfflineStatus) {
        val statusKey = outcomeStorageKey(status) ?: return
        synchronized(retryStoreLock) {
            val file = OfflineRetryStore.podcastFile() ?: return
            val entries = OfflineRetryStore.read(file).associateBy { it.optString("id") }.toMutableMap()
            entries[r.trackId] = r.toJson().put("_status", statusKey)
            OfflineRetryStore.write(file, entries.values.toList())
        }
    }

    private fun forgetPersistedRetry(trackId: String) {
        synchronized(retryStoreLock) {
            val file = OfflineRetryStore.podcastFile() ?: return
            val entries = OfflineRetryStore.read(file).associateBy { it.optString("id") }.toMutableMap()
            if (entries.remove(trackId) != null) OfflineRetryStore.write(file, entries.values.toList())
        }
    }

    private fun clearPersistedRetries() {
        synchronized(retryStoreLock) { OfflineRetryStore.clear(OfflineRetryStore.podcastFile()) }
    }

    /** Loads the episodes that were waiting when the app last stopped and starts once online. */
    fun resumePending() {
        val expectedOwnerCtx = currentOwnerContext()
        val generation: Long
        val job: Job
        synchronized(pending) {
            restoreJob?.cancel()
            generation = ++restoreGeneration
            job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                val saved = runCatching {
                    val a = JSONArray(OfflineStore.podcastPendingFile.readText())
                    (0 until a.length()).map { Request.fromJson(a.getJSONObject(it)) }
                }.getOrDefault(emptyList())
                val failed = loadPersistedRetries()
                beforeApplyRestoreForTests?.invoke()
                currentCoroutineContext().ensureActive()
                suspend fun isStillValidRestore(): Boolean =
                    currentCoroutineContext().isActive &&
                        synchronized(pending) { generation == restoreGeneration } &&
                        currentOwnerContext() == expectedOwnerCtx
                if (!isStillValidRestore()) return@launch
                if (failed.isNotEmpty()) {
                    scope.launch(Dispatchers.Main) {
                        if (synchronized(pending) { generation != restoreGeneration } || currentOwnerContext() != expectedOwnerCtx) {
                            return@launch
                        }
                        failed.forEach { (r, status) ->
                            if (!OfflineStore.isDownloaded(r.trackId) &&
                                synchronized(pending) { generation == restoreGeneration && !pending.containsKey(r.trackId) } &&
                                requests[r.trackId] == null
                            ) {
                                requests[r.trackId] = r
                                if (status != null) OfflineStore.status[r.trackId] = status
                            }
                        }
                    }
                }
                if (saved.isEmpty()) return@launch
                var snapToWrite: PendingSnapshot? = null
                val added = synchronized(pending) {
                    if (generation != restoreGeneration || currentOwnerContext() != expectedOwnerCtx) return@launch
                    val kept = saved.filter { r ->
                        isEpisodeKey(r.trackId) && !OfflineStore.isDownloaded(r.trackId) &&
                            pending.putIfAbsent(r.trackId, r) == null
                    }
                    if (kept.isNotEmpty()) {
                        snapToWrite = capturePendingSnapshotLocked()
                    }
                    kept
                }
                if (added.isEmpty()) return@launch
                snapToWrite?.let(::writePendingSnapshot)
                if (!isStillValidRestore()) return@launch
                scope.launch(Dispatchers.Main) {
                    if (synchronized(pending) { generation != restoreGeneration } || currentOwnerContext() != expectedOwnerCtx) {
                        return@launch
                    }
                    added.forEach {
                        if (synchronized(pending) { generation == restoreGeneration && pending.containsKey(it.trackId) }) {
                            requests[it.trackId] = it
                            OfflineStore.status[it.trackId] = OfflineStatus.Queued
                        }
                    }
                }
                if (isOnlineNow() && isStillValidRestore()) {
                    networkPaused = false
                    start()
                    added.forEach(::queueRequest)
                    syncService()
                }
            }
            restoreJob = job
        }
        job.start()
    }

    /** Downloads [song], which must be an episode row (`url = "episode:<id>"`). */
    fun enqueue(song: SongsModel) {
        if (!isOnlineNow()) return
        // A track row has no episode url: it belongs to OfflineDownloader, never here.
        if (episodeKeyOf(song) == null) return
        val req = Request.of(song)
        // "Downloads" off in Settings means no downloads at all, podcasts included.
        if (!isDownloadsEnabled(Graph.app)) {
            toast(app.myspoti.engine.R.string.downloads_off_toast)
            return
        }
        // Spotify itself marks some episodes unplayable (region, removed, paywall).
        if (!song.playable) {
            toast(app.myspoti.engine.R.string.podcast_download_unavailable)
            return
        }
        if (com.music.spotui.data.DataSaver.metered) toast(app.myspoti.engine.R.string.download_on_mobile_data)
        enqueueAll(listOf(req))
    }

    private fun enqueueAll(list: List<Request>): Boolean {
        var alreadyActive = false
        var snapshot: PendingSnapshot? = null
        val added = synchronized(pending) {
            val out = ArrayList<Request>()
            for (r in list) {
                if (!isEpisodeKey(r.trackId) || OfflineStore.isDownloaded(r.trackId)) continue
                if (pending.containsKey(r.trackId) || running.containsKey(r.trackId)) {
                    alreadyActive = true
                    continue
                }
                pending[r.trackId] = r
                out += r
            }
            if (out.isNotEmpty()) snapshot = capturePendingSnapshotLocked()
            out
        }
        if (added.isEmpty()) return alreadyActive
        snapshot?.let { snap -> scope.launch { writePendingSnapshot(snap) } }
        scope.launch(Dispatchers.Main) {
            added.forEach {
                if (synchronized(pending) { pending.containsKey(it.trackId) }) {
                    requests[it.trackId] = it
                    OfflineStore.status[it.trackId] = OfflineStatus.Queued
                }
            }
        }
        networkPaused = false
        start()
        added.forEach(::queueRequest)
        syncService()
        return true
    }

    /** Stops a queued or running download (and forgets a refused one). */
    /**
     * The account's downloads are put away (sign-out, another account signing in): the queue is
     * dropped from memory only (its file goes with the account's folder) and the running downloads
     * stop, waited for a moment so none finishes into the next account's folder.
     */
    internal suspend fun forgetSession() {
        networkPaused = false
        drainQueue()
        val pendingRestore: Job?
        val rev: Long
        synchronized(pending) {
            restoreGeneration++
            pendingRestore = restoreJob
            restoreJob = null
            pending.clear()
            rev = ++pendingRevision
        }
        pendingRestore?.cancel()
        kotlinx.coroutines.withTimeoutOrNull(2_000) { pendingRestore?.join() }
        synchronized(pendingWriteLock) {
            if (rev > lastWrittenRevision) lastWrittenRevision = rev
        }
        val jobs = running.values.toList()
        running.clear()
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        clearPersistedRetries()
        withContext(Dispatchers.Main) { requests.clear() }
        syncService()
    }

    fun cancel(trackId: String) {
        val snap = synchronized(pending) {
            if (pending.remove(trackId) != null) capturePendingSnapshotLocked() else null
        }
        snap?.let(::writePendingSnapshot)
        running.remove(trackId)?.cancel()
        forgetPersistedRetry(trackId)
        scope.launch(Dispatchers.Main) { OfflineStore.status.remove(trackId); requests.remove(trackId) }
        syncService()
    }

    /** Stops every queued and running episode download permanently (does not resume later). */
    fun stopAll() {
        networkPaused = false
        drainQueue()
        val pendingRestore: Job?
        val snap: PendingSnapshot
        val pendingIds = synchronized(pending) {
            restoreGeneration++
            pendingRestore = restoreJob
            restoreJob = null
            pending.keys.toList().also {
                pending.clear()
                snap = capturePendingSnapshotLocked()
            }
        }
        pendingRestore?.cancel()
        writePendingSnapshot(snap)
        val runningIds = running.keys.toList()
        val ids = (pendingIds + runningIds).distinct()
        running.values.forEach { it.cancel() }
        running.clear()
        ids.forEach(::forgetPersistedRetry)
        syncService()
        if (ids.isEmpty()) return
        scope.launch(Dispatchers.Main) {
            ids.forEach {
                OfflineStore.status.remove(it)
                requests.remove(it)
            }
        }
    }

    /** Pauses active podcast downloads when network drops without clearing pending. */
    fun pauseOnNetworkLoss() {
        networkPaused = true
        drainQueue()
        val pendingIds = synchronized(pending) { pending.keys.toList() }
        val jobs = running.values.toList()
        jobs.forEach { it.cancel() }
        if (pendingIds.isNotEmpty()) {
            scope.launch(Dispatchers.Main) {
                pendingIds.forEach { id ->
                    if (synchronized(pending) { pending.containsKey(id) }) {
                        OfflineStore.status[id] = OfflineStatus.Queued
                    }
                }
            }
        }
        syncService()
    }

    /** Resumes paused podcast downloads once connectivity returns. */
    fun resumeOnNetworkRestored() {
        networkPaused = false
        if (!isOnlineNow()) return
        drainQueue()
        val toRun = synchronized(pending) {
            pending.values.filter {
                !OfflineStore.isDownloaded(it.trackId) &&
                    !running.containsKey(it.trackId) &&
                    !activeIds.containsKey(it.trackId) &&
                    !queuedIds.containsKey(it.trackId)
            }
        }
        if (toRun.isEmpty()) return
        start()
        syncService()
        toRun.forEach(::queueRequest)
    }

    /** Deletes a downloaded episode (or stops its download). */
    fun remove(trackId: String) {
        cancel(trackId)
        scope.launch { OfflineStore.remove(trackId) }
    }

    /** Tries a refused or failed episode again (rebuilding persisted metadata after restart). */
    fun retry(trackId: String): Boolean {
        val r = requests[trackId] ?: persistedRetryRequest(trackId)
        if (r == null) {
            notifyNoRetryRequest()
            return false
        }
        return enqueueAll(listOf(r))
    }

    private fun notifyNoRetryRequest() {
        scope.launch(Dispatchers.Main) {
            runCatching {
                android.widget.Toast.makeText(Graph.app, "No download request to retry", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun discardUncommittedEpisode(trackId: String, track: OfflineTrack) {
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

    private fun savePending() {
        val snapshot = synchronized(pending) { capturePendingSnapshotLocked() }
        writePendingSnapshot(snapshot)
    }

    private suspend fun setStatus(id: String, s: OfflineStatus?) = withContext(Dispatchers.Main) {
        if ((s == OfflineStatus.Queued || s is OfflineStatus.Downloading) && synchronized(pending) { !pending.containsKey(id) }) {
            return@withContext
        }
        if (s == null) OfflineStore.status.remove(id) else OfflineStore.status[id] = s
    }

    private fun toast(res: Int) = scope.launch(Dispatchers.Main) {
        runCatching { android.widget.Toast.makeText(Graph.app, res, android.widget.Toast.LENGTH_LONG).show() }
    }

    private suspend fun work(r: Request) {
        // Cancelled while it waited in the queue.
        if (synchronized(pending) { pending[r.trackId] !== r }) return
        if (!hasNetworkNow()) {
            pauseOnNetworkLoss()
            return
        }
        // Data saver on mobile data: like music downloads, wait for Wi-Fi rather than spend data.
        while (com.music.spotui.data.DataSaver.active) {
            delay(5_000)
            if (synchronized(pending) { pending[r.trackId] !== r }) return
            if (!hasNetworkNow()) {
                pauseOnNetworkLoss()
                return
            }
        }
        val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var cancelledOnLoss = false
            var completed = false
            val outcome: OfflineStatus? = try {
                if (!isOnlineNow()) {
                    pauseOnNetworkLoss()
                    cancelledOnLoss = true
                    null
                } else {
                    setStatus(r.trackId, OfflineStatus.Downloading(-1f))
                    syncService()
                    val t = downloadForTests?.invoke(r) ?: download(r)
                    val abortedBeforeCommit = !currentCoroutineContext().isActive
                    var cancelledBeforeCommit = false
                    withContext(NonCancellable) {
                        val stillValid = !abortedBeforeCommit && synchronized(pending) { pending[r.trackId] === r }
                        if (!stillValid) {
                            discardUncommittedEpisode(r.trackId, t)
                            cancelledBeforeCommit = true
                            return@withContext
                        }
                        OfflineStore.add(t)
                        val snap = synchronized(pending) {
                            if (pending.remove(r.trackId) != null) capturePendingSnapshotLocked() else null
                        }
                        snap?.let(::writePendingSnapshot)
                        forgetPersistedRetry(r.trackId)
                        withContext(Dispatchers.Main) { requests.remove(r.trackId) }
                    }
                    if (cancelledBeforeCommit) {
                        cancelledOnLoss = true
                    } else {
                        completed = true
                    }
                    null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Unavailable) {
                Log.i(TAG, "${r.title}: ${e.message}")
                toast(e.messageRes)
                OfflineStatus.Unavailable
            } catch (t: Throwable) {
                if (!isOnlineNow()) {
                    pauseOnNetworkLoss()
                    cancelledOnLoss = true
                    null
                } else {
                    Log.w(TAG, "${r.title} failed", t)
                    toast(app.myspoti.engine.R.string.podcast_download_failed)
                    OfflineStatus.Failed
                }
            }
            if (cancelledOnLoss || completed) return@launch
            val snap = synchronized(pending) {
                if (pending.remove(r.trackId) != null) capturePendingSnapshotLocked() else null
            }
            snap?.let(::writePendingSnapshot)
            if (snap == null) return@launch
            if (outcome != null) {
                persistRetryRequest(r, outcome)
                setStatus(r.trackId, outcome)
            }
        }
        if (running.putIfAbsent(r.trackId, job) != null) {
            job.cancel()
            return
        }
        if (synchronized(pending) { !pending.containsKey(r.trackId) }) {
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

    private suspend fun download(r: Request): OfflineTrack {
        val episodeId = r.trackId.removePrefix(EPISODE_PREFIX)
        // Resolved here and not at queue time: a signed publisher URL is only good for hours.
        val audio = app.myspoti.host.android.MyspotiRuntime.api.podcasts.audioUrl("spotify:episode:$episodeId")
        if (audio.passthrough.equals("NONE", ignoreCase = true)) {
            // Spotify-exclusive show: its only copy is Widevine-encrypted. Refuse, never try DRM.
            throw Unavailable(app.myspoti.engine.R.string.podcast_download_protected, "no publisher file (passthrough NONE, ${audio.format})")
        }
        val url = audio.url?.takeIf { it.startsWith("http") }
            ?: throw Unavailable(app.myspoti.engine.R.string.podcast_download_unavailable, "passthrough ${audio.passthrough} without a url")
        Log.i(TAG, "${r.title}: publisher file (passthrough ${audio.passthrough}, ${audio.format})")

        // What the server says it is before a byte is fetched: an expired link answers with a
        // login page or an error page, and that must not end up in the index as an episode.
        val probe = probe(url)
        if (!contentTypeOk(probe.type)) {
            throw Unavailable(app.myspoti.engine.R.string.podcast_download_unavailable, "the server sent ${probe.type}, not audio")
        }

        val base = safeName(r.trackId)
        val tmp = File(OfflineStore.tmpDir, "$base.part")
        val ext: String
        try {
            val total = probe.bytes
            val watcher = if (total > 0) scope.launch {
                while (isActive) {
                    setStatus(r.trackId, OfflineStatus.Downloading((tmp.length().toFloat() / total).coerceIn(0f, 1f)))
                    delay(400)
                }
            } else null
            try {
                runInterruptible(Dispatchers.IO) { OfflineDownloader.rangedDownload(url, tmp, total) }
            } finally {
                watcher?.cancel()
                if (currentCoroutineContext().isActive) {
                    setStatus(r.trackId, OfflineStatus.Downloading(-1f))
                }
            }
            currentCoroutineContext().ensureActive()

            if (tmp.length() <= MIN_BYTES) throw Unavailable(app.myspoti.engine.R.string.podcast_download_failed, "only ${tmp.length()} bytes")
            val head = readHead(tmp)
            if (!audioMagicOk(head)) {
                throw Unavailable(app.myspoti.engine.R.string.podcast_download_failed, "not an audio file (starts with ${hex(head, 4)})")
            }
            ext = audioExtension(url, head)

            // Encrypt in tmpDir first so a failure never leaks an unencrypted file in audioDir.
            return withContext(NonCancellable) {
                runInterruptible(Dispatchers.IO) { OfflineCrypto.encryptInPlace(Graph.app, tmp) }
                val out = File(OfflineStore.audioDir, "$base.$ext")
                if (out.exists()) out.delete()
                if (!tmp.renameTo(out)) throw IOException("could not move the file")
                val cover = runCatching {
                    val c = File(OfflineStore.coverDir, "$base.jpg")
                    fetchCover(r.coverUrl, c)
                    c.name
                }.getOrDefault("")
                OfflineTrack(
                    trackId = r.trackId, title = r.title, artist = r.artist, album = r.album,
                    albumId = "", durationMs = r.durationMs, coverUrl = r.coverUrl,
                    file = out.name, cover = cover, source = "podcast", verified = false,
                    bytes = out.length(), addedAt = System.currentTimeMillis(),
                    kind = OfflineTrack.KIND_PODCAST,
                )
            }
        } finally {
            tmp.delete()
            OfflineDownloader.partMetaFile(tmp).delete()
        }
    }

    private class Probe(val bytes: Long, val type: String)

    /** HEAD with redirects followed via MediaHttp: content type and size, or -1 / "" on non-2xx. */
    private fun probe(url: String): Probe = runCatching {
        MediaHttp.open(
            url,
            method = "HEAD",
            fixed = mapOf("User-Agent" to OfflineDownloader.DownloadUa, "Accept" to "*/*"),
            timeoutMs = 20_000,
        ).use { conn ->
            if (conn.response.code !in 200..299) {
                Log.w(TAG, "HEAD ${conn.response.code}")
                return@runCatching Probe(-1L, "")
            }
            val len = conn.response.header("Content-Length")?.trim()?.toLongOrNull()?.takeIf { it > 0 } ?: -1L
            val type = conn.response.header("Content-Type").orEmpty()
            Probe(len, type)
        }
    }.onFailure { Log.w(TAG, "HEAD failed: ${it.message}") }.getOrDefault(Probe(-1L, ""))

    /** The cover, when the publisher has one; a missing cover must not fail the download. */
    private fun fetchCover(url: String, out: File) {
        if (!url.startsWith("http")) return
        MediaHttp.open(
            url,
            fixed = mapOf("User-Agent" to OfflineDownloader.DownloadUa),
            timeoutMs = 30_000,
        ).use { conn ->
            if (conn.response.code !in 200..299) return
            conn.response.body.byteStream().use { input -> out.outputStream().use { input.copyTo(it) } }
        }
    }

    private fun readHead(file: File): ByteArray {
        val head = ByteArray(12)
        file.inputStream().use { s ->
            var off = 0
            while (off < head.size) {
                val n = s.read(head, off, head.size - off)
                if (n < 0) break
                off += n
            }
        }
        return head
    }

    private fun hex(bytes: ByteArray, n: Int) =
        bytes.take(n).joinToString(" ") { "%02x".format(it) }

    // ── Pure helpers (unit-tested) ──

    /**
     * A publisher file is any `audio` type, an opaque `…octet-stream`, or an MP4 container; anything
     * else (an HTML or JSON error page served with 200) is a broken link, not an episode.
     * An unknown type is left to the magic-byte check.
     */
    internal fun contentTypeOk(type: String): Boolean {
        val t = type.substringBefore(';').trim().lowercase()
        return t.isEmpty() || t.startsWith("audio/") || t.endsWith("octet-stream") ||
            t == "application/mp4" || t == "video/mp4"
    }

    /**
     * An MP3 with an ID3 tag, a bare MPEG frame sync (`0xFF 0xE?`: 0xFB/0xF3/0xF2…), or an
     * ISO base media file (`ftyp`, an M4A/AAC episode).
     */
    internal fun audioMagicOk(head: ByteArray): Boolean {
        if (head.size >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) return true
        if (head.size >= 2 && (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xE0) == 0xE0) return true
        return head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp"
    }

    /** The container decides the extension first: a `.mp3` URL can serve an MP4 (and vice versa). */
    internal fun audioExtension(url: String, head: ByteArray): String {
        if (head.size >= 8 && String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp") return "m4a"
        val fromUrl = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase()
        return fromUrl.takeIf { it == "mp3" || it == "m4a" || it == "aac" } ?: "mp3"
    }

    /** "episode:abc" → "episode_abc": a colon is legal in the index key, not in a file name. */
    internal fun safeName(trackId: String) = trackId.replace(Regex("[^A-Za-z0-9._-]"), "_")
}
