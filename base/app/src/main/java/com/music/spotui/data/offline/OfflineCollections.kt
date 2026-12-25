package com.music.spotui.data.offline

import android.content.Context
import android.util.Log
import app.myspoti.api.bestCoverUrl
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateMap
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Immutable offline availability summary for a collection (PLAN.MD §1.1); computed strictly in memory with zero disk I/O. */
data class CollectionOfflineSummary(
    val tracked: Boolean,
    val uniquePlayableCount: Int,
    val downloadedUniqueCount: Int,
    val isCompleteSnapshot: Boolean,
    val hasAnyFiles: Boolean,
    val isFullyDownloaded: Boolean,
    val stopped: Boolean = false,
)

/** Verified post-disk result of deleting a playlist's offline downloads (PLAN.MD §1.2). */
data class PlaylistRemovalOutcome(
    val deletedCount: Int,
    val keptCount: Int,
    val keptReasons: List<String>,
    val failedCount: Int,
)

/** State of a two-snapshot safe playlist update (PLAN.MD §5). */
enum class SnapshotUpdateStatus {
    IDLE,
    IN_PROGRESS,
    PAUSED_NETWORK,
    PAUSED_STORAGE,
    CANCELLED,
    INCOMPLETE_UNAVAILABLE,
    REJECTED_EMPTY;

    companion object {
        fun of(name: String?): SnapshotUpdateStatus =
            entries.firstOrNull { it.name == name } ?: IDLE
    }
}

/** Staged target snapshot kept alongside the last working offline snapshot until verified/switched. */
data class PendingCollectionSnapshot(
    val name: String,
    val trackIds: Set<String>,
    val completeSnapshot: Boolean,
    val status: SnapshotUpdateStatus,
    val totalBatches: Int = 1,
    val queuedBatchEnd: Int = 0,
    val unavailableTrackIds: Set<String> = emptySet(),
    val updatedAt: Long = System.currentTimeMillis(),
)

/** A playlist, album or Liked Songs the user downloaded as a whole. */
data class OfflineCollection(
    val uri: String,
    val type: String,
    val name: String,
    /** Last working offline snapshot: stays intact and playable until a new snapshot is verified/downloaded. */
    val trackIds: Set<String>,
    val syncedAt: Long,
    /** The quality chosen when the list was first downloaded; its new songs follow it. */
    val quality: String = "",
    /** Whether [trackIds] came from a complete snapshot (partial/unknown pagination cannot claim full completion). */
    val completeSnapshot: Boolean = true,
    /** Pending new snapshot while a playlist update is downloading or paused/incomplete. */
    val pendingSnapshot: PendingCollectionSnapshot? = null,
    /** True when an incomplete initial download was explicitly stopped: keeps finished files linked without auto-resuming. */
    val stopped: Boolean = false,
)

/**
 * Lists downloaded as a whole stay in step with Spotify, like the official app: songs
 * added to them are downloaded, songs that left them (a Blend renewed, a song removed)
 * are deleted. A file stays on the phone as long as a downloaded list holds it or it was
 * downloaded on its own (from a song's menu).
 */
object OfflineCollections {
    private const val TAG = "OfflineLists"
    private const val SYNC_EVERY_MS = 6 * 3_600_000L
    private lateinit var file: File
    private val lock = Any()
    private val saveWriteLock = Any()
    // A refresh that fails (no network, a page that cannot be read) is logged, never a crash of the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "refresh failed: ${e.javaClass.simpleName}: ${e.message}") })

    val collections: SnapshotStateMap<String, OfflineCollection> = mutableStateMapOf()

    /**
     * Lists whose catch-up pass is running: opening the screen again must not start a second one.
     * The auto-download bug was `sync` re-queueing the whole list on every visit.
     */
    private val syncing = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** A catch-up pass queues at most this many new songs per batch; larger rotations continue in subsequent batches. */
    internal const val NEW_SONGS_MAX = 20
    private const val MIN_FREE_STORAGE_BYTES = 50L * 1024L * 1024L
    private val ACCEPTABLE_INCOMPLETE_STATUSES = setOf(
        SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE,
        SnapshotUpdateStatus.PAUSED_NETWORK,
        SnapshotUpdateStatus.PAUSED_STORAGE,
        SnapshotUpdateStatus.IN_PROGRESS,
    )
    /** Songs downloaded on their own, kept whatever the lists do. */
    private val singles = HashSet<String>()
    internal var snapshotSaveForTests: (() -> Boolean)? = null
    internal var beforeAcceptCommitForTests: (() -> Unit)? = null
    /** Staged full page & song metadata for pending two-snapshot updates. */
    private val stagedPages = java.util.concurrent.ConcurrentHashMap<String, ContextPageModel>()
    private val stagedSongs = java.util.concurrent.ConcurrentHashMap<String, List<SongsModel>>()
    /** Track IDs currently in flight for a pending batch per collection URI. */
    private val activeBatchIds = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()
    private val refreshJobs = java.util.Collections.synchronizedSet(mutableSetOf<kotlinx.coroutines.Job>())
    private var collectionGeneration = 0L // guarded by lock

    /** In-memory track compositions seen by ContextScreen, used to keep HubLibrary aligned with ContextHeader. */
    private val knownCompositions = java.util.concurrent.ConcurrentHashMap<String, com.music.spotui.data.local.CollectionCompositionInput>()

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "offline/collections.json")
        // Songs downloaded before lists existed belong to nothing: they stay until a list
        // that held them is downloaded again and drops them (e.g. a renewed Blend).
        runCatching { read(file.readText()) }
    }

    /** Reads the downloaded lists again (main thread): another account's downloads were put in place. */
    fun reopen() {
        synchronized(lock) {
            collectionGeneration++
            collections.clear()
            singles.clear()
            stagedPages.clear()
            stagedSongs.clear()
            activeBatchIds.clear()
            syncing.clear()
            knownCompositions.clear()
        }
        runCatching { read(file.readText()) }
    }

    fun clearInMemoryState() {
        synchronized(lock) {
            collectionGeneration++
            collections.clear()
            singles.clear()
            stagedPages.clear()
            stagedSongs.clear()
            activeBatchIds.clear()
            syncing.clear()
            knownCompositions.clear()
        }
    }

    internal fun resetForTests() {
        snapshotSaveForTests = null
        beforeAcceptCommitForTests = null
        clearInMemoryState()
    }

    internal fun seedCollectionForTests(col: OfflineCollection) {
        val key = canonicalUri(col.uri)
        synchronized(lock) { collections[key] = col.copy(uri = key) }
    }

    internal fun seedSingleForTests(trackId: String) {
        if (trackId.isBlank()) return
        synchronized(lock) { singles += trackId }
    }

    internal fun hasStagedStateForTests(uri: String): Boolean {
        val key = canonicalUri(uri)
        return stagedPages.containsKey(key) || stagedSongs.containsKey(key) || activeBatchIds.containsKey(key)
    }

    internal fun clearStagedStateForTests() {
        stagedPages.clear()
        stagedSongs.clear()
        activeBatchIds.clear()
    }

    internal fun canonicalUri(rawUri: String): String {
        val trimmed = rawUri.trim()
        return when {
            trimmed == "spotify:collection" || (trimmed.startsWith("spotify:") && trimmed.contains(":collection")) -> "spotify:collection:tracks"
            trimmed.startsWith("spotify:playlist:") -> "spotify:playlist:" + trimmed.removePrefix("spotify:playlist:").substringBefore('?')
            trimmed.startsWith("spotify:album:") -> "spotify:album:" + trimmed.removePrefix("spotify:album:").substringBefore('?')
            trimmed == "ytmusic:collection:liked" || trimmed == "ytmusic:playlist:LM" || trimmed == "ytmusic:playlist:VLLM" -> "ytmusic:collection:liked"
            trimmed.startsWith("ytmusic:playlist:") -> "ytmusic:playlist:" + trimmed.removePrefix("ytmusic:playlist:").removePrefix("VL")
            trimmed.startsWith("ytmusic:album:") -> "ytmusic:album:" + trimmed.removePrefix("ytmusic:album:")
            else -> trimmed
        }
    }

    fun isDownloaded(uri: String): Boolean {
        val key = canonicalUri(uri)
        if (key.isBlank()) return false
        return synchronized(lock) { collections[key]?.let { !it.stopped } == true }
    }

    internal fun isSingle(trackId: String): Boolean = synchronized(lock) {
        OfflineStore.canonicalTrackKey(trackId) in singles
    }

    /**
     * Returns `(downloadedCount, totalCount)` for [uri] from in-memory [collections] and [OfflineStore],
     * or `0 to 0` if the collection is not tracked offline. Performs no disk or network I/O.
     */
    fun downloadProgress(uri: String): Pair<Int, Int> {
        val s = summary(uri)
        if (!s.tracked || s.uniquePlayableCount <= 0) return 0 to 0
        return s.downloadedUniqueCount to s.uniquePlayableCount
    }

    /** Deduplicates playable non-episode music tracks from [tracks] in order. */
    fun uniquePlayableKeys(tracks: List<SongsModel>): Set<String> {
        val out = LinkedHashSet<String>()
        for (song in tracks) {
            if (!song.playable || song.isEpisode) continue
            val key = downloadKeyOf(song)
            if (key.isNotBlank() && !isEpisodeKey(key)) out += key
        }
        return out
    }

    internal fun registerContextComposition(
        uri: String,
        tracks: List<SongsModel>,
        completeSnapshot: Boolean,
    ) {
        val canonical = canonicalUri(uri)
        if (canonical.isBlank()) return
        val keys = uniquePlayableKeys(tracks)
        if (knownCompositions.size > 128 && !knownCompositions.containsKey(canonical)) {
            knownCompositions.clear()
        }
        knownCompositions[canonical] = com.music.spotui.data.local.CollectionCompositionInput(
            canonicalUri = canonical,
            trackIds = keys,
            isCompleteSnapshot = completeSnapshot,
            tracked = isDownloaded(canonical),
        )
    }

    internal fun knownCompositionsSnapshot(): Map<String, com.music.spotui.data.local.CollectionCompositionInput> =
        HashMap(knownCompositions)

    /**
     * Immutable offline summary for [uri] based strictly on in-memory [collections] and [OfflineStore]
     * (zero disk I/O during UI draw). Preserves [isDownloaded] semantics for sync while separating
     * tracked vs hasAnyFiles vs isFullyDownloaded.
     */
    fun summary(uri: String): CollectionOfflineSummary {
        val key = canonicalUri(uri)
        if (key.isBlank()) {
            return CollectionOfflineSummary(
                tracked = false,
                uniquePlayableCount = 0,
                downloadedUniqueCount = 0,
                isCompleteSnapshot = false,
                hasAnyFiles = false,
                isFullyDownloaded = false,
            )
        }
        val col = synchronized(lock) { collections[key] } ?: return CollectionOfflineSummary(
            tracked = false,
            uniquePlayableCount = 0,
            downloadedUniqueCount = 0,
            isCompleteSnapshot = false,
            hasAnyFiles = false,
            isFullyDownloaded = false,
        )
        val pending = col.pendingSnapshot?.takeIf { it.status != SnapshotUpdateStatus.REJECTED_EMPTY }
        if (pending != null) {
            val targetKeys = pending.trackIds
                .map(OfflineStore::canonicalTrackKey)
                .filter { it.isNotBlank() && !isEpisodeKey(it) }
                .toSet()
            val downloadedNew = targetKeys.count { OfflineStore.isDownloadedOrCrossCatalog(it) }
            val workingHasAny = col.trackIds.any {
                val ck = OfflineStore.canonicalTrackKey(it)
                ck.isNotBlank() && !isEpisodeKey(ck) && OfflineStore.isDownloadedOrCrossCatalog(ck)
            }
            return CollectionOfflineSummary(
                tracked = !col.stopped,
                uniquePlayableCount = targetKeys.size,
                downloadedUniqueCount = downloadedNew,
                isCompleteSnapshot = pending.completeSnapshot,
                hasAnyFiles = downloadedNew > 0 || workingHasAny,
                // Pending update has not switched yet: never show full green checkmark for the new snapshot.
                isFullyDownloaded = false,
                stopped = col.stopped,
            )
        }
        val keys = col.trackIds
            .map(OfflineStore::canonicalTrackKey)
            .filter { it.isNotBlank() && !isEpisodeKey(it) }
            .toSet()
        val downloaded = keys.count { OfflineStore.isDownloadedOrCrossCatalog(it) }
        val isFull = !col.stopped && col.completeSnapshot && keys.isNotEmpty() && downloaded >= keys.size
        return CollectionOfflineSummary(
            tracked = !col.stopped,
            uniquePlayableCount = keys.size,
            downloadedUniqueCount = downloaded,
            isCompleteSnapshot = col.completeSnapshot,
            hasAnyFiles = downloaded > 0,
            isFullyDownloaded = isFull,
            stopped = col.stopped,
        )
    }

    /**
     * Immutable offline summary for [uri] against a known list of [knownTracks] and pagination completeness
     * ([completeSnapshot]). Supports single-track downloads in untracked lists, deduplicates repeated tracks,
     * excludes episodes/unplayable rows, and clears [CollectionOfflineSummary.isFullyDownloaded] if a new
     * track was added or pagination is partial/unknown. Zero disk I/O.
     */
    fun summary(
        uri: String,
        knownTracks: List<SongsModel>,
        completeSnapshot: Boolean,
    ): CollectionOfflineSummary {
        val key = canonicalUri(uri)
        val col = if (key.isBlank()) null else synchronized(lock) { collections[key] }
        val tracked = col != null && !col.stopped
        val uniqueSongs = ArrayList<SongsModel>(knownTracks.size)
        val seenKeys = LinkedHashSet<String>(knownTracks.size)
        for (song in knownTracks) {
            if (!song.playable || song.isEpisode) continue
            val k = downloadKeyOf(song)
            if (k.isNotBlank() && !isEpisodeKey(k) && seenKeys.add(k)) {
                uniqueSongs += song
            }
        }
        val downloaded = uniqueSongs.count { OfflineStore.isDownloaded(it) }
        val workingHasAny = col?.trackIds?.any {
            val ck = OfflineStore.canonicalTrackKey(it)
            ck.isNotBlank() && !isEpisodeKey(ck) && OfflineStore.isDownloadedOrCrossCatalog(ck)
        } == true
        val hasPendingIncomplete = col?.pendingSnapshot != null && col.pendingSnapshot.status != SnapshotUpdateStatus.REJECTED_EMPTY
        val isFull = completeSnapshot && col?.stopped != true && !hasPendingIncomplete && uniqueSongs.isNotEmpty() && downloaded >= uniqueSongs.size
        return CollectionOfflineSummary(
            tracked = tracked,
            uniquePlayableCount = uniqueSongs.size,
            downloadedUniqueCount = downloaded,
            isCompleteSnapshot = completeSnapshot,
            hasAnyFiles = downloaded > 0 || workingHasAny,
            isFullyDownloaded = isFull,
            stopped = col?.stopped == true,
        )
    }

    /** A song still has a reason to stay on the phone (standalone single, active snapshot, or staged pending snapshot, including cross-catalog aliases). */
    fun isKept(trackId: String): Boolean = synchronized(lock) {
        val canon = OfflineStore.canonicalTrackKey(trackId)
        val keysToCheck = buildSet {
            if (trackId.isNotBlank()) add(trackId)
            if (canon.isNotBlank()) add(canon)
            OfflineStore.crossCatalogAliasFor(trackId)?.let { add(it) }
            addAll(OfflineStore.reverseAliasesFor(trackId))
        }
        keysToCheck.any { k ->
            k in singles || collections.values.any {
                k in it.trackIds || k in (it.pendingSnapshot?.trackIds ?: emptySet())
            }
        }
    }

    /** What the toast says when [trackId] stays on the phone: the downloaded lists (albums, playlists, Liked Songs) that hold it. */
    fun keptMessage(context: Context, trackId: String): String {
        val names = synchronized(lock) {
            collections.values.filter { trackId in it.trackIds }.mapNotNull { it.name.takeIf(String::isNotBlank) }
        }
        if (names.isEmpty()) return context.getString(app.myspoti.engine.R.string.download_kept_by_list)
        return context.getString(app.myspoti.engine.R.string.download_kept_by_named, names.take(3).joinToString(", ") + if (names.size > 3) "…" else "")
    }

    @Volatile private var wifiPending = false

    /** Automatic downloads were held back for Wi-Fi: the next Wi-Fi brings every list up to date. */
    fun waitForWifi() { wifiPending = true }

    /** The phone is on Wi-Fi (or another unmetered network) again. */
    fun onUnmetered(context: Context) {
        if (!wifiPending) return
        wifiPending = false
        refreshAll(context, force = true)
    }

    /** Download a song on its own. */
    fun downloadSong(song: SongsModel, quality: com.music.spotui.data.preferences.DownloadQuality? = null) {
        // Episodes have no track id and their own downloader (PodcastDownloader): sending one
        // here would only be dropped, or worse, hit the track download path.
        val key = downloadKeyOf(song)
        if (key.isBlank() || episodeKeyOf(song) != null) return
        // Kept only when the download can start: otherwise it would show as downloaded with no file.
        if (!OfflineDownloader.ready(needsExtension = !isYtmKey(key))) return
        synchronized(lock) { singles += key }
        save()
        OfflineDownloader.enqueue(
            songs = listOf(song),
            quality = quality,
            originReason = OfflineOriginReason.SINGLE,
            ownerKey = "single",
        )
    }

    /**
     * Remove a song downloaded on its own. Returns false when a downloaded list still
     * holds it (the file stays).
     */
    fun removeSong(trackId: String): Boolean {
        synchronized(lock) { singles -= trackId }
        save()
        if (isKept(trackId)) return false
        OfflineDownloader.remove(trackId)
        return true
    }

    /** Download a list as a whole, and keep it in step from now on. */
    fun download(page: ContextPageModel, quality: com.music.spotui.data.preferences.DownloadQuality? = null) {
        val uri = canonicalUri(page.uri)
        val canonicalPage = if (uri == page.uri) page else page.copy(uri = uri)
        // An episode or unplayable track in a list is excluded from the music snapshot.
        val ids = uniquePlayableKeys(canonicalPage.tracks)
        val needsExt = ids.any { !isYtmKey(it) }
        // Marked downloaded only when the download can start (downloads on, a download extension when needed).
        if (!OfflineDownloader.ready(needsExtension = needsExt)) return
        synchronized(lock) {
            collections[uri] = OfflineCollection(
                uri = uri,
                type = canonicalPage.type,
                name = canonicalPage.name,
                trackIds = ids,
                syncedAt = System.currentTimeMillis(),
                quality = quality?.name.orEmpty(),
                completeSnapshot = canonicalPage.complete,
                pendingSnapshot = null,
                stopped = false,
            )
        }
        save()
        keepPage(canonicalPage)
        OfflineDownloader.enqueue(
            songs = canonicalPage.tracks.filter { it.playable && !it.isEpisode },
            quality = quality,
            originReason = OfflineOriginReason.PLAYLIST,
            ownerKey = uri,
        )
    }

    /** Stop keeping a list: its songs go, unless another reason keeps them. */
    fun remove(uri: String) {
        removeWithHook(uri) { id -> OfflineDownloader.remove(id) }
    }

    internal fun removeWithHook(
        uri: String,
        removeFile: (String) -> Unit,
    ): Int = removePageWithHook(uri, emptyList(), removeFile)

    /**
     * Forget a list and delete its songs' files, without needing a record of the list.
     *
     * The record is missing more often than it looks: songs downloaded by an older build, by a
     * download of "Liked songs" that was never written as a collection, or by a page whose record
     * failed to save. Taking the page's own song ids is what makes the button do what it says.
     * A song another downloaded list still holds stays. Returns how many files were really there.
     */
    fun removePage(uri: String, trackIds: Collection<String>): Int =
        removePageWithHook(uri, trackIds) { id -> scope.launch { OfflineDownloader.remove(id) } }

    /**
     * Explicit list removal that preserves standalone saved tracks ([singles]) and tracks kept by
     * any other downloaded collection (active or pending snapshot).
     */
    internal fun removePageWithHook(
        uri: String,
        trackIds: Collection<String>,
        removeFile: (String) -> Unit,
    ): Int {
        val canonical = canonicalUri(uri)
        syncing.remove(canonical)
        stagedPages.remove(canonical)
        stagedSongs.remove(canonical)
        activeBatchIds.remove(canonical)
        knownCompositions.remove(canonical)
        val c: OfflineCollection?
        val keptElsewhere: HashSet<String>
        val storedIds: Set<String>
        val ids: Set<String>
        synchronized(lock) {
            c = collections.remove(canonical)
            storedIds = (c?.trackIds.orEmpty() + c?.pendingSnapshot?.trackIds.orEmpty())
                .map(OfflineStore::canonicalTrackKey)
                .filter { it.isNotBlank() && !isEpisodeKey(it) }
                .toSet()
            ids = (storedIds + trackIds
                .map(OfflineStore::canonicalTrackKey)
                .filter { it.isNotBlank() && !isEpisodeKey(it) })
                .toSet()
            if (ids.isEmpty() && c == null) {
                runCatching { app.myspoti.host.android.Logbook.log("offline: nothing to remove for $canonical, and the page has no songs yet") }
                return 0
            }
            // Standalone saved tracks (`singles`) MUST NEVER be deleted when removing a playlist!
            keptElsewhere = ids.filterTo(HashSet()) { id ->
                id in singles || collections.values.any {
                    id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet())
                }
            }
        }
        val gone = ids - keptElsewhere
        val files = gone.count { OfflineStore.isExactDownloaded(it) }
        runCatching {
            app.myspoti.host.android.Logbook.log(
                "offline: deleting ${c?.name ?: canonical}: ${ids.size} song(s), ${gone.size} to delete, $files with a file" +
                    if (keptElsewhere.isEmpty()) "" else ", ${keptElsewhere.size} kept by another list or single save",
            )
        }
        save {
            runCatching { com.music.spotui.data.api.ScreenCache.dropOfflinePage(canonical.substringAfterLast(':')) }
            val stillOrphaned = synchronized(lock) {
                gone.filterNot { id ->
                    id in singles || collections.values.any {
                        id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet())
                    }
                }
            }
            stillOrphaned.filter { it in storedIds || OfflineStore.isExactDownloaded(it) }.forEach(removeFile)
        }
        return files
    }

    /**
     * Deletes a playlist's unshared downloads synchronously on IO and returns the verified
     * post-disk outcome (deleted count, kept count with reasons, failed count).
     */
    suspend fun removePageVerified(
        uri: String,
        trackIds: Collection<String>,
        cancelDownload: (String) -> Unit = { OfflineDownloader.cancel(it) },
        removeFile: suspend (String) -> Boolean = { id ->
            cancelDownload(id)
            OfflineStore.removeVerified(id)
        },
    ): PlaylistRemovalOutcome = withContext(Dispatchers.IO) {
        val canonical = canonicalUri(uri)
        syncing.remove(canonical)
        stagedPages.remove(canonical)
        stagedSongs.remove(canonical)
        activeBatchIds.remove(canonical)
        knownCompositions.remove(canonical)
        val c: OfflineCollection?
        val ids: Set<String>
        val keptBySingle = LinkedHashSet<String>()
        val keptByOtherLists = LinkedHashMap<String, List<String>>()
        synchronized(lock) {
            c = collections.remove(canonical)
            ids = (c?.trackIds.orEmpty() + c?.pendingSnapshot?.trackIds.orEmpty() + trackIds)
                .map(OfflineStore::canonicalTrackKey)
                .filter { it.isNotBlank() && !isEpisodeKey(it) }
                .toSet()
            if (ids.isEmpty() && c == null) {
                return@withContext PlaylistRemovalOutcome(0, 0, emptyList(), 0)
            }
            for (id in ids) {
                val otherNames = collections.values
                    .filter { id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet()) }
                    .mapNotNull { it.name.takeIf(String::isNotBlank) ?: it.uri }
                if (id in singles) keptBySingle += id
                if (otherNames.isNotEmpty()) keptByOtherLists[id] = otherNames
            }
        }

        // Cancel any active/pending queue items for tracks we are deleting (never touch kept ones).
        val keptSet = keptBySingle + keptByOtherLists.keys
        val gone = ids - keptSet
        gone.forEach(cancelDownload)

        val savedOk = saveSync()
        runCatching { com.music.spotui.data.api.ScreenCache.dropOfflinePage(canonical.substringAfterLast(':')) }
        if (!savedOk && ::file.isInitialized) {
            // Re-check disk only after collection state persisted; if save failed, do not delete blindly.
            val present = ids.count { OfflineStore.isExactDownloaded(it) }
            return@withContext PlaylistRemovalOutcome(0, 0, emptyList(), present)
        }

        val keptReasons = LinkedHashSet<String>()
        var keptCount = 0
        for (id in keptSet) {
            if (OfflineStore.isExactDownloaded(id)) {
                keptCount++
                if (id in keptBySingle) keptReasons += "отдельно сохранённый трек"
                keptByOtherLists[id]?.forEach { listName -> keptReasons += "в списке «$listName»" }
            }
        }

        var deletedCount = 0
        var failedCount = 0
        val stillOrphaned = synchronized(lock) {
            gone.filterNot { id ->
                id in singles || collections.values.any {
                    id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet())
                }
            }
        }
        for (id in stillOrphaned) {
            val hadFile = OfflineStore.isExactDownloaded(id)
            if (!hadFile) continue
            if (removeFile(id)) deletedCount++ else failedCount++
        }

        OfflineStore.recordEvent(
            action = "delete_list",
            trackId = canonical,
            originReason = OfflineOriginReason.PLAYLIST,
            ownerKey = canonical,
            result = "del=$deletedCount,kept=$keptCount,fail=$failedCount",
        )
        PlaylistRemovalOutcome(
            deletedCount = deletedCount,
            keptCount = keptCount,
            keptReasons = keptReasons.toList(),
            failedCount = failedCount,
        )
    }

    fun removeAll() {
        syncing.clear()
        stagedPages.clear()
        stagedSongs.clear()
        activeBatchIds.clear()
        knownCompositions.clear()
        wifiPending = false
        synchronized(lock) {
            collectionGeneration++
            collections.clear()
            singles.clear()
        }
        save()
    }

    suspend fun removeAllVerified(): Boolean = withContext(Dispatchers.IO) {
        val jobs: List<kotlinx.coroutines.Job>
        val uris: List<String>
        synchronized(lock) {
            collectionGeneration++
            wifiPending = false
            uris = collections.keys.toList()
            collections.clear()
            singles.clear()
        }
        synchronized(refreshJobs) {
            jobs = refreshJobs.toList()
            refreshJobs.clear()
        }
        jobs.forEach { it.cancel() }
        kotlinx.coroutines.withTimeoutOrNull(5_000) { jobs.forEach { it.join() } }
        syncing.clear()
        stagedPages.clear()
        stagedSongs.clear()
        activeBatchIds.clear()
        knownCompositions.clear()
        uris.forEach { uri ->
            runCatching { com.music.spotui.data.api.ScreenCache.dropOfflinePage(uri.substringAfterLast(':')) }
        }
        saveSync()
    }

    private fun hasSufficientStorage(): Boolean = runCatching {
        val dir = if (::file.isInitialized) file.parentFile ?: file else OfflineStore.audioDir
        val usable = dir.usableSpace
        usable <= 0L || usable >= MIN_FREE_STORAGE_BYTES
    }.getOrDefault(true)

    /**
     * Brings an opted-in downloaded list back in step with the catalogue using Two-Snapshot Safe Sync:
     * keeps the last working offline snapshot playable until the new snapshot is verified/downloaded,
     * queues partial (2/30) and full (30/30) rotations in batches within [NEW_SONGS_MAX], rejects
     * suspicious empty responses, and deletes unreferenced orphans ONLY after atomic switch.
     */
    fun sync(page: ContextPageModel, force: Boolean = false) {
        val allowNet = runCatching {
            OfflineStore.isOnline(Graph.app) && !OfflineDownloader.isDownloadBlockedByNetworkPolicy()
        }.getOrDefault(false)
        val uri = canonicalUri(page.uri)
        syncWithHooks(
            page = page,
            allowNetwork = allowNet,
            hasStorageSpace = hasSufficientStorage(),
            enqueueBatch = { batch, quality ->
                OfflineDownloader.enqueue(
                    songs = batch,
                    quality = quality,
                    auto = true,
                    originReason = OfflineOriginReason.REFRESH,
                    ownerKey = uri,
                )
            },
            removeFile = { id -> OfflineDownloader.remove(id) },
            force = force,
        )
    }

    internal fun syncWithHooks(
        page: ContextPageModel,
        allowNetwork: Boolean,
        hasStorageSpace: Boolean,
        enqueueBatch: (List<SongsModel>, com.music.spotui.data.preferences.DownloadQuality?) -> Boolean,
        removeFile: (String) -> Unit,
        force: Boolean = false,
    ) {
        val uri = canonicalUri(page.uri)
        val canonicalPage = if (uri == page.uri) page else page.copy(uri = uri)
        val c = synchronized(lock) { collections[uri] } ?: return
        if (!canonicalPage.complete) return
        if (!force && (c.stopped || c.pendingSnapshot?.status == SnapshotUpdateStatus.CANCELLED)) return

        // Deduplicate playable non-episode tracks preserving playlist order.
        val uniqueSongs = ArrayList<SongsModel>()
        val seenKeys = LinkedHashSet<String>()
        for (song in canonicalPage.tracks) {
            if (!song.playable || song.isEpisode) continue
            val k = downloadKeyOf(song)
            if (k.isNotBlank() && !isEpisodeKey(k) && seenKeys.add(k)) {
                uniqueSongs += song
            }
        }
        val newIds: Set<String> = seenKeys

        // Never treat an empty response for a non-empty working snapshot as full deletion!
        if (c.trackIds.isNotEmpty() && newIds.isEmpty()) {
            syncing.remove(uri)
            activeBatchIds.remove(uri)
            stagedPages.remove(uri)
            stagedSongs.remove(uri)
            synchronized(lock) {
                val cur = collections[uri] ?: return@synchronized
                collections[uri] = cur.copy(
                    pendingSnapshot = PendingCollectionSnapshot(
                        name = canonicalPage.name,
                        trackIds = emptySet(),
                        completeSnapshot = false,
                        status = SnapshotUpdateStatus.REJECTED_EMPTY,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            save()
            runCatching { Log.w(TAG, "${canonicalPage.name}: ignored empty sync response, working snapshot preserved") }
            return
        }

        // Unchanged composition -> refresh metadata and clear any stale pending state.
        if (newIds == c.trackIds && c.pendingSnapshot == null) {
            synchronized(lock) {
                collections[uri] = c.copy(
                    name = canonicalPage.name,
                    syncedAt = System.currentTimeMillis(),
                    completeSnapshot = true,
                    pendingSnapshot = null,
                )
            }
            save()
            keepPage(canonicalPage)
            return
        }

        val missing = uniqueSongs.filter { !OfflineStore.isDownloaded(it) }
        if (missing.isEmpty()) {
            commitSnapshotSwitchLockedOrSafe(uri, canonicalPage, newIds, removeFile)
            return
        }

        // Two-snapshot protection: keep `c.trackIds` intact while staging the new snapshot.
        stagedPages[uri] = canonicalPage
        stagedSongs[uri] = uniqueSongs
        val totalBatches = ((missing.size + NEW_SONGS_MAX - 1) / NEW_SONGS_MAX).coerceAtLeast(1)

        if (!hasStorageSpace) {
            synchronized(lock) {
                collections[uri] = c.copy(
                    pendingSnapshot = PendingCollectionSnapshot(
                        name = canonicalPage.name,
                        trackIds = newIds,
                        completeSnapshot = true,
                        status = SnapshotUpdateStatus.PAUSED_STORAGE,
                        totalBatches = totalBatches,
                        queuedBatchEnd = 0,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            save()
            return
        }

        if (!allowNetwork) {
            waitForWifi()
            synchronized(lock) {
                collections[uri] = c.copy(
                    pendingSnapshot = PendingCollectionSnapshot(
                        name = canonicalPage.name,
                        trackIds = newIds,
                        completeSnapshot = true,
                        status = SnapshotUpdateStatus.PAUSED_NETWORK,
                        totalBatches = totalBatches,
                        queuedBatchEnd = 0,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            save()
            return
        }

        val batch = missing.take(NEW_SONGS_MAX)
        val batchKeys = batch.map(::downloadKeyOf).toMutableSet()
        activeBatchIds[uri] = batchKeys
        syncing += uri
        synchronized(lock) {
            collections[uri] = c.copy(
                pendingSnapshot = PendingCollectionSnapshot(
                    name = canonicalPage.name,
                    trackIds = newIds,
                    completeSnapshot = true,
                    status = SnapshotUpdateStatus.IN_PROGRESS,
                    totalBatches = totalBatches,
                    queuedBatchEnd = batch.size,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        save()
        val quality = com.music.spotui.data.preferences.DownloadQuality.saved(c.quality)
        val started = enqueueBatch(batch, quality)
        if (!started) {
            markEnqueueAborted(uri, allowNetwork)
        }
    }

    private fun commitSnapshotSwitchLockedOrSafe(
        uri: String,
        page: ContextPageModel?,
        newIds: Set<String>,
        removeFile: (String) -> Unit,
        expectedPending: PendingCollectionSnapshot? = null,
        completeSnapshot: Boolean = true,
    ) {
        val orphans: List<String>
        synchronized(lock) {
            val cur = collections[uri] ?: return
            if (expectedPending != null) {
                val curPending = cur.pendingSnapshot ?: return
                if (
                    curPending !== expectedPending ||
                    !curPending.completeSnapshot ||
                    curPending.status !in ACCEPTABLE_INCOMPLETE_STATUSES
                ) {
                    return
                }
            }
            val oldIds = cur.trackIds
            collections[uri] = cur.copy(
                name = page?.name ?: cur.pendingSnapshot?.name ?: cur.name,
                trackIds = newIds,
                syncedAt = System.currentTimeMillis(),
                completeSnapshot = completeSnapshot,
                pendingSnapshot = null,
            )
            orphans = (oldIds - newIds).filterNot { id ->
                isEpisodeKey(id) || id in singles || collections.values.any {
                    id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet())
                }
            }
        }
        syncing.remove(uri)
        activeBatchIds.remove(uri)
        stagedPages.remove(uri)
        stagedSongs.remove(uri)
        if (page != null) keepPage(page)
        save {
            val stillOrphaned = synchronized(lock) {
                orphans.filterNot { id -> id in singles || collections.values.any {
                    id in it.trackIds || id in (it.pendingSnapshot?.trackIds ?: emptySet())
                } }
            }
            stillOrphaned.forEach(removeFile)
        }
    }

    /**
     * Called when a track download finishes or fails/becomes unavailable:
     * advances batched two-snapshot updates, commits atomic switch when all tracks are ready,
     * or marks the update incomplete without wiping the old working snapshot.
     */
    fun onTrackDownloadSettled(
        trackId: String,
        succeeded: Boolean,
        unavailable: Boolean,
        allowNetwork: Boolean = runCatching { OfflineStore.isOnline(Graph.app) && !com.music.spotui.data.DataSaver.metered }.getOrDefault(true),
        hasStorageSpace: Boolean = hasSufficientStorage(),
        enqueueBatch: (List<SongsModel>, com.music.spotui.data.preferences.DownloadQuality?) -> Boolean = { batch, q ->
            OfflineDownloader.enqueue(
                songs = batch,
                quality = q,
                auto = true,
                originReason = OfflineOriginReason.REFRESH,
            )
        },
        removeFile: (String) -> Unit = { id -> OfflineDownloader.remove(id) },
        refreshMissing: (String) -> Boolean = { uri ->
            runCatching {
                val app = Graph.app
                if (!OfflineStore.isOnline(app) || com.music.spotui.data.DataSaver.metered) {
                    false
                } else {
                    refreshOne(app, uri)
                    true
                }
            }.getOrDefault(false)
        },
    ) {
        val affected = synchronized(lock) {
            collections.values.filter { it.pendingSnapshot?.trackIds?.contains(trackId) == true }.map { it.uri }
        }
        for (uri in affected) {
            activeBatchIds[uri]?.remove(trackId)
            val col = synchronized(lock) { collections[uri] } ?: continue
            val pending = col.pendingSnapshot ?: continue
            if (pending.status == SnapshotUpdateStatus.CANCELLED || pending.status == SnapshotUpdateStatus.REJECTED_EMPTY) continue

            val unavailableSet = if (unavailable) pending.unavailableTrackIds + trackId else pending.unavailableTrackIds - trackId
            val remainingMissing = pending.trackIds.filter { !OfflineStore.isExactDownloaded(it) }
            if (remainingMissing.isEmpty()) {
                commitSnapshotSwitchLockedOrSafe(uri, stagedPages[uri], pending.trackIds, removeFile)
                continue
            }

            val downloadableRemaining = remainingMissing.filter { it !in unavailableSet }
            if (downloadableRemaining.isEmpty()) {
                syncing.remove(uri)
                activeBatchIds.remove(uri)
                synchronized(lock) {
                    val latest = collections[uri] ?: return@synchronized
                    collections[uri] = latest.copy(
                        pendingSnapshot = pending.copy(
                            status = SnapshotUpdateStatus.INCOMPLETE_UNAVAILABLE,
                            unavailableTrackIds = unavailableSet,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                save()
                continue
            }

            // Still waiting on tracks in the current batch?
            val stillInBatch = activeBatchIds[uri]?.isNotEmpty() == true || downloadableRemaining.any { id ->
                OfflineStore.status[id].let { it == OfflineStatus.Queued || it is OfflineStatus.Downloading }
            }
            if (stillInBatch) {
                if (unavailableSet != pending.unavailableTrackIds) {
                    synchronized(lock) {
                        val latest = collections[uri] ?: return@synchronized
                        collections[uri] = latest.copy(pendingSnapshot = pending.copy(unavailableTrackIds = unavailableSet))
                    }
                    save()
                }
                continue
            }

            // Current batch finished -> queue next batch if network & storage allow.
            if (!hasStorageSpace) {
                syncing.remove(uri)
                synchronized(lock) {
                    val latest = collections[uri] ?: return@synchronized
                    collections[uri] = latest.copy(
                        pendingSnapshot = pending.copy(
                            status = SnapshotUpdateStatus.PAUSED_STORAGE,
                            unavailableTrackIds = unavailableSet,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                save()
                continue
            }
            if (!allowNetwork) {
                waitForWifi()
                syncing.remove(uri)
                synchronized(lock) {
                    val latest = collections[uri] ?: return@synchronized
                    collections[uri] = latest.copy(
                        pendingSnapshot = pending.copy(
                            status = SnapshotUpdateStatus.PAUSED_NETWORK,
                            unavailableTrackIds = unavailableSet,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                save()
                continue
            }

            val songsByKey = stagedSongs[uri]?.associateBy(::downloadKeyOf).orEmpty()
            val nextBatch = downloadableRemaining.mapNotNull { songsByKey[it] }.take(NEW_SONGS_MAX)
            if (nextBatch.isNotEmpty()) {
                activeBatchIds[uri] = nextBatch.map(::downloadKeyOf).toMutableSet()
                syncing += uri
                synchronized(lock) {
                    val latest = collections[uri] ?: return@synchronized
                    collections[uri] = latest.copy(
                        pendingSnapshot = pending.copy(
                            status = SnapshotUpdateStatus.IN_PROGRESS,
                            queuedBatchEnd = pending.queuedBatchEnd + nextBatch.size,
                            unavailableTrackIds = unavailableSet,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
                save()
                val started = enqueueBatch(nextBatch, com.music.spotui.data.preferences.DownloadQuality.saved(col.quality))
                if (!started) {
                    markEnqueueAborted(uri, allowNetwork)
                }
            } else {
                // Staged song metadata was lost (e.g., after a process restart): re-fetch the
                // collection so >20-track batch rotation recovers instead of stalling IN_PROGRESS.
                syncing.remove(uri)
                activeBatchIds.remove(uri)
                val refreshed = refreshMissing(uri)
                if (!refreshed) {
                    waitForWifi()
                    synchronized(lock) {
                        val latest = collections[uri] ?: return@synchronized
                        collections[uri] = latest.copy(
                            pendingSnapshot = pending.copy(
                                status = SnapshotUpdateStatus.PAUSED_NETWORK,
                                unavailableTrackIds = unavailableSet,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                    save()
                } else if (unavailableSet != pending.unavailableTrackIds) {
                    synchronized(lock) {
                        val latest = collections[uri] ?: return@synchronized
                        collections[uri] = latest.copy(
                            pendingSnapshot = pending.copy(
                                unavailableTrackIds = unavailableSet,
                                updatedAt = System.currentTimeMillis(),
                            ),
                        )
                    }
                    save()
                }
            }
        }
    }

    private fun markEnqueueAborted(uri: String, allowNetwork: Boolean) {
        syncing.remove(uri)
        activeBatchIds.remove(uri)
        val offlineOrMetered = !allowNetwork || runCatching {
            !OfflineStore.isOnline(Graph.app) || com.music.spotui.data.DataSaver.metered
        }.getOrDefault(false)
        val nextStatus = if (offlineOrMetered) SnapshotUpdateStatus.PAUSED_NETWORK else SnapshotUpdateStatus.CANCELLED
        if (nextStatus == SnapshotUpdateStatus.PAUSED_NETWORK) waitForWifi()
        synchronized(lock) {
            val latest = collections[uri] ?: return@synchronized
            val pending = latest.pendingSnapshot ?: return@synchronized
            collections[uri] = latest.copy(
                pendingSnapshot = pending.copy(
                    status = nextStatus,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        save()
    }

    /** Marks a pending collection update as cancelled while keeping the old working copy playable. */
    fun markPendingCancelled(uri: String) {
        val canonical = canonicalUri(uri)
        syncing.remove(canonical)
        activeBatchIds.remove(canonical)
        synchronized(lock) {
            val c = collections[canonical] ?: return
            val p = c.pendingSnapshot ?: return
            collections[canonical] = c.copy(
                pendingSnapshot = p.copy(status = SnapshotUpdateStatus.CANCELLED, updatedAt = System.currentTimeMillis()),
            )
        }
        save()
    }

    /** Notified by [OfflineDownloader] when downloads are stopped/cancelled. */
    internal fun onDownloadsCancelled(trackIds: Collection<String>) {
        if (trackIds.isEmpty()) return
        val cancelledSet = trackIds.map(OfflineStore::canonicalTrackKey).filter { it.isNotBlank() }.toSet()
        if (cancelledSet.isEmpty()) return
        val pendingUris = mutableListOf<String>()
        val emptyAbortedUris = mutableListOf<String>()
        val stoppedInitialUris = mutableListOf<String>()
        synchronized(lock) {
            collections.values.toList().forEach { c ->
                val p = c.pendingSnapshot
                when {
                    p != null && p.status == SnapshotUpdateStatus.IN_PROGRESS && p.trackIds.any { it in cancelledSet } -> {
                        pendingUris += c.uri
                    }
                    p == null && c.trackIds.any { it in cancelledSet } && c.trackIds.any { !OfflineStore.isExactDownloaded(it) } -> {
                        val finishedIds = c.trackIds.filter { OfflineStore.isExactDownloaded(it) }.toSet()
                        if (finishedIds.isEmpty()) {
                            emptyAbortedUris += c.uri
                            collections.remove(c.uri)
                        } else {
                            stoppedInitialUris += c.uri
                            collections[c.uri] = c.copy(
                                trackIds = finishedIds,
                                completeSnapshot = false,
                                stopped = true,
                            )
                        }
                        syncing.remove(c.uri)
                        activeBatchIds.remove(c.uri)
                        stagedPages.remove(c.uri)
                        stagedSongs.remove(c.uri)
                    }
                }
            }
        }
        pendingUris.forEach(::markPendingCancelled)
        stoppedInitialUris.forEach { uri ->
            OfflineStore.recordEvent(
                action = "stop",
                trackId = uri,
                originReason = OfflineOriginReason.PLAYLIST,
                ownerKey = uri,
                result = "stopped_kept_finished",
            )
        }
        if (emptyAbortedUris.isNotEmpty() || stoppedInitialUris.isNotEmpty()) {
            save {
                emptyAbortedUris.forEach { uri ->
                    runCatching { com.music.spotui.data.api.ScreenCache.dropOfflinePage(uri.substringAfterLast(':')) }
                }
            }
        }
    }

    /** Notified by [OfflineDownloader] on network loss: pauses in-flight playlist updates safely. */
    internal fun onNetworkLost() {
        var changed = false
        synchronized(lock) {
            collections.values.toList().forEach { c ->
                val p = c.pendingSnapshot
                if (p != null && p.status == SnapshotUpdateStatus.IN_PROGRESS) {
                    collections[c.uri] = c.copy(
                        pendingSnapshot = p.copy(status = SnapshotUpdateStatus.PAUSED_NETWORK, updatedAt = System.currentTimeMillis()),
                    )
                    syncing.remove(c.uri)
                    activeBatchIds.remove(c.uri)
                    changed = true
                }
            }
        }
        if (changed) {
            waitForWifi()
            save()
        }
    }

    /** Explicitly accepts an incomplete update (switches to available tracks, cleans up only unreferenced orphans). */
    fun acceptIncompleteUpdate(
        uri: String,
        removeFile: (String) -> Unit = { id -> OfflineDownloader.remove(id) },
    ) {
        val canonical = canonicalUri(uri)
        val c = synchronized(lock) { collections[canonical] } ?: return
        val p = c.pendingSnapshot ?: return
        if (!p.completeSnapshot || p.status !in ACCEPTABLE_INCOMPLETE_STATUSES) return
        val targetKeys = p.trackIds.filter { it.isNotBlank() && !isEpisodeKey(it) }
        val availableIds = targetKeys.filter { OfflineStore.isExactDownloaded(it) }.toSet()
        if (availableIds.isEmpty()) return
        val allTracksAvailable = targetKeys.all { it in availableIds }
        val stagedPage = stagedPages[canonical]
        beforeAcceptCommitForTests?.invoke()
        commitSnapshotSwitchLockedOrSafe(
            uri = canonical,
            page = stagedPage,
            newIds = availableIds,
            removeFile = removeFile,
            expectedPending = p,
            completeSnapshot = allTracksAvailable,
        )
    }

    /** Retries a paused, cancelled, or incomplete snapshot update for [uri]. */
    fun retryPendingUpdate(context: Context, uri: String) {
        val canonical = canonicalUri(uri)
        val staged = stagedPages[canonical]
        if (staged != null) {
            sync(staged, force = true)
        } else {
            refreshOne(context, canonical, force = true)
        }
    }

    /** Returns collections that currently have a visible pending/incomplete update notice. */
    fun pendingUpdates(): List<OfflineCollection> = synchronized(lock) {
        collections.values.filter { it.pendingSnapshot != null }
    }

    /** The list's page as it is now, for opening it offline ([offlinePage]). */
    private fun keepPage(page: ContextPageModel) {
        val uri = canonicalUri(page.uri)
        if (page.complete) runCatching {
            com.music.spotui.data.api.ScreenCache.offlinePage(uri.substringAfterLast(':')).write(if (uri == page.uri) page else page.copy(uri = uri))
        }
    }

    /**
     * The downloaded list at [uri] as a page, for offline: the one kept when it was downloaded or
     * last synced, else (a list downloaded before pages were kept) its downloaded songs. Blocks.
     */
    fun offlinePage(uri: String): ContextPageModel? {
        val canonical = canonicalUri(uri)
        val c = synchronized(lock) { collections[canonical] } ?: return null
        com.music.spotui.data.api.ScreenCache.offlinePage(canonical.substringAfterLast(':')).read()?.let {
            return normalizeOfflinePageCovers(it)
        }
        val songs = c.trackIds.mapNotNull { id -> OfflineStore.tracks[id]?.takeIf { OfflineStore.isExactDownloaded(id) }?.let(OfflineStore::toSong) }
        if (songs.isEmpty()) return null
        return normalizeOfflinePageCovers(
            ContextPageModel(
                uri = canonical,
                type = c.type,
                name = c.name,
                coverUri = songs.first().coverUri,
                tracks = songs,
                metaLine = "Показаны только скачанные",
                complete = false,
            ),
        )
    }

    internal fun normalizeOfflinePageCovers(page: ContextPageModel): ContextPageModel {
        val fixedTracks = page.tracks.map { s ->
            val resolved = app.myspoti.api.resolveYtmCoverUri(s.coverUri, s.url)
            if (resolved == s.coverUri) s else s.copy(coverUri = resolved)
        }
        val firstTrackWithCover = fixedTracks.firstOrNull { it.coverUri.isNotBlank() }
        val resolvedPageCover = app.myspoti.api.resolveYtmCoverUri(
            page.coverUri,
            firstTrackWithCover?.url ?: fixedTracks.firstOrNull()?.url,
        ).ifBlank { firstTrackWithCover?.coverUri.orEmpty() }
        return if (fixedTracks == page.tracks && resolvedPageCover == page.coverUri) page
        else page.copy(coverUri = resolvedPageCover, tracks = fixedTracks)
    }

    /** Brings every downloaded list up to date (at start, at most every 6 hours, online only). */
    fun refreshAll(context: Context, force: Boolean = false) {
        val gen = synchronized(lock) { collectionGeneration }
        val job = scope.launch {
            delay(15_000)
            if (synchronized(lock) { collectionGeneration != gen }) return@launch
            if (!OfflineStore.isOnline(context)) return@launch
            // On mobile data the lists are not even read: the sync waits for Wi-Fi.
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val due = synchronized(lock) {
                if (collectionGeneration != gen) emptyList()
                else collections.values.filter {
                    !it.stopped &&
                        it.pendingSnapshot?.status != SnapshotUpdateStatus.CANCELLED &&
                        (force || System.currentTimeMillis() - it.syncedAt > SYNC_EVERY_MS)
                }
            }
            for (c in due) {
                if (synchronized(lock) { collectionGeneration != gen }) return@launch
                // One list that fails does not stop the others.
                try {
                    val page = withTimeoutOrNull(60_000) { loadComplete(c) } ?: continue
                    withContext(Dispatchers.Main) {
                        if (synchronized(lock) { collectionGeneration == gen }) sync(page)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "${c.name} not refreshed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
        refreshJobs.add(job)
        job.invokeOnCompletion { refreshJobs.remove(job) }
    }

    /**
     * One downloaded list changed from the app (a song added to it): read again and synced at
     * once, so the new song is on the phone without opening the list (Wi-Fi rule as above).
     */
    fun refreshOne(context: Context, uri: String, force: Boolean = false) {
        val canonical = canonicalUri(uri)
        val (gen, c) = synchronized(lock) { collectionGeneration to collections[canonical] }
        if (c == null || (!force && c.stopped)) return
        val job = scope.launch {
            delay(1_500) // Spotify's own copy of the list catches up first.
            if (synchronized(lock) { collectionGeneration != gen }) return@launch
            if (!OfflineStore.isOnline(context)) return@launch
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val page = withTimeoutOrNull(60_000) { loadComplete(c) } ?: return@launch
            withContext(Dispatchers.Main) {
                if (synchronized(lock) { collectionGeneration == gen }) sync(page, force = force)
            }
        }
        refreshJobs.add(job)
        job.invokeOnCompletion { refreshJobs.remove(job) }
    }

    internal suspend fun loadCompleteYtmCollection(
        c: OfflineCollection,
        maxTracks: Int = 2_000,
        pageSize: Int = 100,
        fetchPage: suspend (offset: Int, limit: Int) -> app.myspoti.api.Page<app.myspoti.api.Track>,
    ): ContextPageModel {
        val tracks = ArrayList<app.myspoti.api.Track>()
        val seenUris = LinkedHashSet<String>()
        var offset = 0
        var nextOffset: Int? = 0
        var capped = false
        var guard = 0
        while (nextOffset != null && tracks.size < maxTracks && guard < 100) {
            guard++
            val limit = minOf(pageSize, maxTracks - tracks.size)
            val page = fetchPage(offset, limit)
            var added = 0
            for (t in page.items) {
                if (seenUris.add(t.uri)) {
                    tracks += t
                    added++
                    if (tracks.size >= maxTracks) break
                }
            }
            val candidateNext = page.nextOffset
            if (candidateNext == null) {
                nextOffset = null
                break
            }
            if (tracks.size >= maxTracks || candidateNext <= offset || (page.items.isEmpty() && added == 0)) {
                capped = true
                nextOffset = candidateNext
                break
            }
            offset = candidateNext
            nextOffset = candidateNext
        }
        val songs = tracks.map { t ->
            val vid = t.uri.substringAfterLast(':')
            SongsModel(
                id = "ytm:$vid".hashCode() and 0x7fffffff,
                title = t.name,
                album = t.album?.name.orEmpty(),
                singer = t.artists.joinToString(", ") { it.name },
                coverUri = t.bestCoverUrl(),
                url = "ytmusic:track:$vid",
                spotifyTrackId = "",
                explicit = t.explicit,
                durationMs = t.durationMs.toInt(),
                playable = t.playable,
                rowUid = t.uid.orEmpty(),
            )
        }
        return ContextPageModel(
            uri = c.uri,
            type = c.type,
            name = c.name,
            coverUri = songs.firstOrNull()?.coverUri.orEmpty(),
            tracks = songs,
            complete = nextOffset == null && !capped,
        )
    }

    private suspend fun loadComplete(c: OfflineCollection): ContextPageModel? {
        if (c.uri.startsWith("ytmusic:")) {
            val lib = com.music.spotui.di.YtmSessionManager.library
            val meta = com.music.spotui.di.YtmSessionManager.metadata
            return loadCompleteYtmCollection(c) { offset, limit ->
                when {
                    c.uri == "ytmusic:collection:liked" -> lib.likedTracks(offset, limit)
                    c.uri.startsWith("ytmusic:album:") -> meta.albumTracks(c.uri, offset, limit)
                    else -> lib.playlistTracks(c.uri, offset, limit)
                }
            }
        }
        val api = Graph.api
        val id = c.uri.substringAfterLast(":")
        val flow = when (c.type) {
            "album" -> api.getAlbumPage(id, stored = false)
            "liked" -> api.getLikedPage()
            else -> api.getPlaylistPage(id)
        }
        // A flow that ends without a complete page (the player never ready) is no page, not an error.
        return (flow.firstOrNull { it is Response.Error || (it is Response.Success && it.data.complete) } as? Response.Success)?.data
    }

    private fun serializeCollectionsLocked(): String {
        val lists = JSONArray()
        collections.values.forEach { c ->
            val obj = JSONObject()
                .put("uri", c.uri)
                .put("type", c.type)
                .put("name", c.name)
                .put("synced", c.syncedAt)
                .put("tracks", JSONArray(c.trackIds.toList()))
                .put("quality", c.quality)
                .put("complete", c.completeSnapshot)
            if (c.stopped) obj.put("stopped", true)
            c.pendingSnapshot?.let { p ->
                obj.put(
                    "pending",
                    JSONObject()
                        .put("name", p.name)
                        .put("tracks", JSONArray(p.trackIds.toList()))
                        .put("complete", p.completeSnapshot)
                        .put("status", p.status.name)
                        .put("totalBatches", p.totalBatches)
                        .put("queuedBatchEnd", p.queuedBatchEnd)
                        .put("unavailable", JSONArray(p.unavailableTrackIds.toList()))
                        .put("updatedAt", p.updatedAt),
                )
            }
            lists.put(obj)
        }
        return JSONObject().put("version", 2).put("lists", lists).put("singles", JSONArray(singles.toList())).toString()
    }

    private fun saveSync(): Boolean {
        val testSave = snapshotSaveForTests
        if (testSave != null) return testSave()
        if (!::file.isInitialized) return true
        return synchronized(saveWriteLock) {
            val text = synchronized(lock) { serializeCollectionsLocked() }
            runCatching { com.music.spotui.data.writeTextSafely(file, text) }
                .onFailure { app.myspoti.host.android.Logbook.log("offline: downloaded lists not saved: ${it.message}") }
                .isSuccess
        }
    }

    private fun save(onSaved: () -> Unit = {}) {
        val testSave = snapshotSaveForTests
        if (testSave != null) {
            if (testSave()) onSaved()
            return
        }
        if (!::file.isInitialized) { onSaved(); return }
        scope.launch {
            val saved = saveSync()
            if (saved) onSaved()
        }
    }

    private fun read(text: String) {
        val o = JSONObject(text)
        val lists = o.optJSONArray("lists") ?: JSONArray()
        val parsed = ArrayList<Pair<String, OfflineCollection>>()
        for (i in 0 until lists.length()) {
            val c = lists.getJSONObject(i)
            val tracks = c.optJSONArray("tracks") ?: JSONArray()
            val uri = canonicalUri(c.getString("uri"))
            val pendingObj = c.optJSONObject("pending")
            val pending = pendingObj?.let { p ->
                val pTracks = p.optJSONArray("tracks") ?: JSONArray()
                val pUnavail = p.optJSONArray("unavailable") ?: JSONArray()
                PendingCollectionSnapshot(
                    name = p.optString("name"),
                    trackIds = (0 until pTracks.length()).map { pTracks.getString(it) }.toSet(),
                    completeSnapshot = p.optBoolean("complete", true),
                    status = SnapshotUpdateStatus.of(p.optString("status")),
                    totalBatches = p.optInt("totalBatches", 1).coerceAtLeast(1),
                    queuedBatchEnd = p.optInt("queuedBatchEnd", 0).coerceAtLeast(0),
                    unavailableTrackIds = (0 until pUnavail.length()).map { pUnavail.getString(it) }.toSet(),
                    updatedAt = p.optLong("updatedAt", 0L),
                )
            }
            val col = OfflineCollection(
                uri = uri,
                type = c.optString("type"),
                name = c.optString("name"),
                trackIds = (0 until tracks.length()).map { tracks.getString(it) }.toSet(),
                syncedAt = c.optLong("synced"),
                quality = c.optString("quality"),
                completeSnapshot = c.optBoolean("complete", true),
                pendingSnapshot = pending,
                stopped = c.optBoolean("stopped", false),
            )
            parsed += col.uri to col
        }
        val s = o.optJSONArray("singles") ?: JSONArray()
        synchronized(lock) {
            parsed.forEach { (k, v) -> collections[k] = v }
            (0 until s.length()).forEach { singles += s.getString(it) }
        }
    }
}
