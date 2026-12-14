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

/** A playlist, album or Liked Songs the user downloaded as a whole. */
data class OfflineCollection(
    val uri: String,
    val type: String,
    val name: String,
    val trackIds: Set<String>,
    val syncedAt: Long,
    /** The quality chosen when the list was first downloaded; its new songs follow it. */
    val quality: String = "",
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

    /** A catch-up pass queues at most this many new songs; more means the list is not on the phone. */
    private const val NEW_SONGS_MAX = 20
    /** Songs downloaded on their own, kept whatever the lists do. */
    private val singles = HashSet<String>()

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "offline/collections.json")
        // Songs downloaded before lists existed belong to nothing: they stay until a list
        // that held them is downloaded again and drops them (e.g. a renewed Blend).
        runCatching { read(file.readText()) }
    }

    /** Reads the downloaded lists again (main thread): another account's downloads were put in place. */
    fun reopen() {
        synchronized(lock) { collections.clear(); singles.clear() }
        runCatching { read(file.readText()) }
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
        return synchronized(lock) { collections.containsKey(key) }
    }

    /**
     * Returns `(downloadedCount, totalCount)` for [uri] from in-memory [collections] and [OfflineStore],
     * or `0 to 0` if the collection is not tracked offline. Performs no disk or network I/O.
     */
    fun downloadProgress(uri: String): Pair<Int, Int> {
        val key = canonicalUri(uri)
        if (key.isBlank()) return 0 to 0
        val trackIds = synchronized(lock) { collections[key]?.trackIds } ?: return 0 to 0
        if (trackIds.isEmpty()) return 0 to 0
        val downloaded = trackIds.count { OfflineStore.isDownloaded(it) }
        return downloaded to trackIds.size
    }

    /** A song still has a reason to stay on the phone. */
    fun isKept(trackId: String): Boolean = synchronized(lock) {
        trackId in singles || collections.values.any { trackId in it.trackIds }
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
        OfflineDownloader.enqueue(listOf(song), quality)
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
        // An episode in a list is not a track: it stays out of the collection, and the
        // list download never enqueues it (its own menu row is the way to download an episode).
        val ids = canonicalPage.tracks.map(::downloadKeyOf).filter { it.isNotBlank() && !isEpisodeKey(it) }.toSet()
        val needsExt = ids.any { !isYtmKey(it) }
        // Marked downloaded only when the download can start (downloads on, a download extension when needed).
        if (!OfflineDownloader.ready(needsExtension = needsExt)) return
        synchronized(lock) {
            collections[uri] = OfflineCollection(uri, canonicalPage.type, canonicalPage.name, ids, System.currentTimeMillis(), quality?.name.orEmpty())
        }
        save()
        keepPage(canonicalPage)
        OfflineDownloader.enqueue(canonicalPage.tracks, quality)
    }

    /** Stop keeping a list: its songs go, unless another reason keeps them. */
    fun remove(uri: String) {
        val canonical = canonicalUri(uri)
        syncing.remove(canonical)
        val c = synchronized(lock) { collections.remove(canonical) } ?: return
        save()
        com.music.spotui.data.api.ScreenCache.dropOfflinePage(canonical.substringAfterLast(':'))
        c.trackIds.filterNot { isKept(it) }.forEach { OfflineDownloader.remove(it) }
    }

    /**
     * Forget a list and delete its songs' files, without needing a record of the list.
     *
     * The record is missing more often than it looks: songs downloaded by an older build, by a
     * download of "Liked songs" that was never written as a collection, or by a page whose record
     * failed to save. Taking the page's own song ids is what makes the button do what it says.
     * A song another downloaded list still holds stays. Returns how many files were really there.
     */
    fun removePage(uri: String, trackIds: Collection<String>): Int {
        val canonical = canonicalUri(uri)
        syncing.remove(canonical)
        val c: OfflineCollection?
        val keptElsewhere: HashSet<String>
        val ids: Set<String>
        synchronized(lock) {
            c = collections.remove(canonical)
            ids = (c?.trackIds.orEmpty() + trackIds).filter { it.isNotBlank() }.toSet()
            if (ids.isEmpty() && c == null) {
                app.myspoti.host.android.Logbook.log("offline: nothing to remove for $canonical, and the page has no songs yet")
                return 0
            }
            keptElsewhere = ids.filterTo(HashSet()) { id -> collections.values.any { id in it.trackIds } }
            // A song downloaded on its own loses that mark too: the user asked for this list's
            // downloads to go, and keeping the file because of an older single download would leave
            // exactly the songs they were deleting.
            singles.removeAll((ids - keptElsewhere).toSet())
        }
        save()
        com.music.spotui.data.api.ScreenCache.dropOfflinePage(canonical.substringAfterLast(':'))
        val gone = ids - keptElsewhere
        val files = gone.count { OfflineStore.isDownloaded(it) }
        app.myspoti.host.android.Logbook.log(
            "offline: deleting ${c?.name ?: canonical}: ${ids.size} song(s), ${gone.size} to delete, $files with a file" +
                if (keptElsewhere.isEmpty()) "" else ", ${keptElsewhere.size} kept by another list",
        )
        scope.launch { gone.forEach { OfflineDownloader.remove(it) } }
        return files
    }

    fun removeAll() {
        syncing.clear()
        synchronized(lock) {
            collections.clear()
            singles.clear()
        }
        save()
    }

    /**
     * The list's current songs (from a complete page): new ones are downloaded, those
     * that left it are deleted unless something else keeps them.
     */
    /**
     * Brings a downloaded list back in step with the catalogue: songs added to it are queued, songs
     * taken out are removed.
     *
     * Only for a list the user asked to keep — and only when a pass is not already running for it.
     * Opening the list must not start downloads by itself: a list that had been downloaded once and
     * then lost its files (a wipe, a reinstall, a cancel) would otherwise re-queue the whole thing
     * every single time the screen opens, which is exactly what happened.
     */
    fun sync(page: ContextPageModel) {
        val uri = canonicalUri(page.uri)
        val canonicalPage = if (uri == page.uri) page else page.copy(uri = uri)
        val c = synchronized(lock) { collections[uri] } ?: return
        if (!canonicalPage.complete) return
        if (syncing.contains(uri)) {
            val stillBusy = c.trackIds.any { id ->
                OfflineStore.status[id].let { it == OfflineStatus.Queued || it is OfflineStatus.Downloading }
            }
            if (stillBusy) return
            syncing.remove(uri)
        }
        // Episodes are never part of a downloaded list: they have their own queue and their
        // downloaded copies are kept by their own key, not by the list that shows them.
        val songs = canonicalPage.tracks.filter {
            val k = downloadKeyOf(it)
            k.isNotBlank() && !isEpisodeKey(k)
        }
        val ids = songs.map(::downloadKeyOf).toSet()
        val gone = c.trackIds - ids
        synchronized(lock) {
            collections[uri] = c.copy(name = canonicalPage.name, trackIds = ids, syncedAt = System.currentTimeMillis())
        }
        save()
        keepPage(canonicalPage)
        // Nothing is queued from here: a pass runs only when the user asks for one, or when the whole
        // list is already on the phone and a new song joined it.
        val missing = songs.filter {
            val k = downloadKeyOf(it)
            !OfflineStore.isDownloaded(k) && OfflineStore.status[k] == null
        }
        val existingInList = c.trackIds.filter { it in ids }
        val started = missing.isNotEmpty() && existingInList.isNotEmpty() && existingInList.all { OfflineStore.isDownloaded(it) } && missing.size <= NEW_SONGS_MAX
        if (started) {
            syncing += uri
            OfflineDownloader.enqueue(missing, com.music.spotui.data.preferences.DownloadQuality.saved(c.quality), auto = true)
            Log.i(TAG, "${canonicalPage.name}: +${missing.size} new song(s) queued")
        } else if (missing.isNotEmpty()) {
            // The list is not on the phone as a whole: say so, do not silently download it.
            Log.i(TAG, "${canonicalPage.name}: ${missing.size} song(s) not downloaded, waited for the user")
        }
        gone.filterNot { isKept(it) || isEpisodeKey(it) }.forEach { OfflineDownloader.remove(it) }
        if (gone.isNotEmpty()) Log.i(TAG, "${canonicalPage.name}: -${gone.size} gone")
    }

    /** The list's page as it is now, for opening it offline ([offlinePage]). */
    private fun keepPage(page: ContextPageModel) {
        val uri = canonicalUri(page.uri)
        if (page.complete) com.music.spotui.data.api.ScreenCache.offlinePage(uri.substringAfterLast(':')).write(if (uri == page.uri) page else page.copy(uri = uri))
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
        val songs = c.trackIds.mapNotNull { id -> OfflineStore.tracks[id]?.takeIf { OfflineStore.isDownloaded(id) }?.let(OfflineStore::toSong) }
        if (songs.isEmpty()) return null
        return normalizeOfflinePageCovers(
            ContextPageModel(uri = canonical, type = c.type, name = c.name, coverUri = songs.first().coverUri, tracks = songs),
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
        scope.launch {
            delay(15_000)
            if (!OfflineStore.isOnline(context)) return@launch
            // On mobile data the lists are not even read: the sync waits for Wi-Fi.
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val due = synchronized(lock) {
                collections.values.filter { force || System.currentTimeMillis() - it.syncedAt > SYNC_EVERY_MS }
            }
            for (c in due) {
                // One list that fails does not stop the others.
                try {
                    val page = withTimeoutOrNull(60_000) { loadComplete(c) } ?: continue
                    withContext(Dispatchers.Main) { sync(page) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "${c.name} not refreshed: ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        }
    }

    /**
     * One downloaded list changed from the app (a song added to it): read again and synced at
     * once, so the new song is on the phone without opening the list (Wi-Fi rule as above).
     */
    fun refreshOne(context: Context, uri: String) {
        val canonical = canonicalUri(uri)
        val c = synchronized(lock) { collections[canonical] } ?: return
        scope.launch {
            delay(1_500) // Spotify's own copy of the list catches up first.
            if (!OfflineStore.isOnline(context)) return@launch
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val page = withTimeoutOrNull(60_000) { loadComplete(c) } ?: return@launch
            withContext(Dispatchers.Main) { sync(page) }
        }
    }

    private suspend fun loadComplete(c: OfflineCollection): ContextPageModel? {
        if (c.uri.startsWith("ytmusic:")) {
            val lib = com.music.spotui.di.YtmSessionManager.library
            val meta = com.music.spotui.di.YtmSessionManager.metadata
            val tracks = when {
                c.uri == "ytmusic:collection:liked" -> lib.likedTracks(0, 100).items
                c.uri.startsWith("ytmusic:album:") -> meta.albumTracks(c.uri, 0, 100).items
                else -> lib.playlistTracks(c.uri, 0, 100).items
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
                complete = true,
            )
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

    private fun save() {
        if (!::file.isInitialized) return
        val text = synchronized(lock) {
            val lists = JSONArray()
            collections.values.forEach { c ->
                lists.put(JSONObject().put("uri", c.uri).put("type", c.type).put("name", c.name)
                    .put("synced", c.syncedAt).put("tracks", JSONArray(c.trackIds.toList())).put("quality", c.quality))
            }
            JSONObject().put("version", 1).put("lists", lists).put("singles", JSONArray(singles.toList())).toString()
        }
        scope.launch {
            synchronized(saveWriteLock) {
                runCatching { com.music.spotui.data.writeTextSafely(file, text) }
                    .onFailure { app.myspoti.host.android.Logbook.log("offline: downloaded lists not saved: ${it.message}") }
            }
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
            val col = OfflineCollection(
                uri, c.optString("type"), c.optString("name"),
                (0 until tracks.length()).map { tracks.getString(it) }.toSet(), c.optLong("synced"), c.optString("quality"),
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
