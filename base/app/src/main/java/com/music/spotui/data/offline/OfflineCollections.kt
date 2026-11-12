package com.music.spotui.data.offline

import android.content.Context
import android.util.Log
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
    /**
     * Songs the user deleted by hand while the list stays downloaded. The list syncs with Spotify
     * and would download them again on the next refresh: this is what keeps a deleted song deleted.
     */
    val dropped: Set<String> = emptySet(),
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
    // A refresh that fails (no network, a page that cannot be read) is logged, never a crash of the app.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "refresh failed: ${e.javaClass.simpleName}: ${e.message}") })

    val collections: SnapshotStateMap<String, OfflineCollection> = mutableStateMapOf()
    /** Songs downloaded on their own, kept whatever the lists do. */
    private val singles = HashSet<String>()

    fun init(context: Context) {
        if (::file.isInitialized) return
        file = File(context.filesDir, "offline/collections.json")
        // Songs downloaded before lists existed belong to nothing: they stay until a list
        // that held them is downloaded again and drops them (e.g. a renewed Blend).
        if (!file.isFile) {
            app.myspoti.host.android.Logbook.log("offline: no downloaded-list file yet (${file.path})")
            return
        }
        runCatching { read(file.readText()) }
            .onFailure { app.myspoti.host.android.Logbook.log("offline: downloaded lists not read: ${it.message}") }
        app.myspoti.host.android.Logbook.log(
            "offline: ${collections.size} downloaded list(s), ${collections.values.sumOf { it.trackIds.size }} song(s), " +
                "${synchronized(lock) { singles.size }} downloaded on their own",
        )
    }

    /** Reads the downloaded lists again (main thread): another account's downloads were put in place. */
    fun reopen() {
        synchronized(lock) { collections.clear(); singles.clear() }
        runCatching { read(file.readText()) }
            .onFailure { app.myspoti.host.android.Logbook.log("offline: downloaded lists not read: ${it.message}") }
    }

    fun isDownloaded(uri: String) = collections.containsKey(uri)

    /** A song still has a reason to stay on the phone. */
    fun isKept(trackId: String): Boolean = synchronized(lock) { trackId in singles } ||
        collections.values.any { trackId in it.trackIds }

    /** What the toast says when [trackId] stays on the phone: the downloaded lists (albums, playlists, Liked Songs) that hold it. */
    fun keptMessage(context: Context, trackId: String): String {
        val names = collections.values.filter { trackId in it.trackIds }.mapNotNull { it.name.takeIf(String::isNotBlank) }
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
        if (song.spotifyTrackId.isBlank() || episodeKeyOf(song) != null) return
        // Kept only when the download can start: otherwise it would show as downloaded with no file.
        if (!OfflineDownloader.ready()) return
        synchronized(lock) { singles += song.spotifyTrackId }
        save()
        OfflineDownloader.enqueue(listOf(song), quality)
    }

    /**
     * Remove a song downloaded on its own — or one the user deleted from the "Downloaded" screen.
     * A list that holds it no longer keeps it: the song is taken out of its lists too and marked
     * as deleted there, so the next sync with Spotify does not download it again. Without that the
     * delete button on "Downloaded" returned false for every song that came from a list, which is
     * every song of a downloaded playlist — it looked like the button did nothing at all.
     */
    fun removeSong(trackId: String): Boolean {
        synchronized(lock) { singles -= trackId }
        val lists = collections.filter { trackId in it.value.trackIds }.keys.toList()
        for (uri in lists) {
            val c = collections[uri] ?: continue
            collections[uri] = c.copy(
                trackIds = c.trackIds - trackId,
                dropped = c.dropped + trackId,
                syncedAt = System.currentTimeMillis(),
            )
        }
        save()
        OfflineDownloader.remove(trackId)
        app.myspoti.host.android.Logbook.log(
            "offline: song $trackId deleted" + if (lists.isEmpty()) "" else ", taken out of ${lists.size} list(s)",
        )
        return true
    }

    /** Download a list as a whole, and keep it in step from now on. */
    fun download(page: ContextPageModel, quality: com.music.spotui.data.preferences.DownloadQuality? = null) {
        // An episode in a list is not a track: it stays out of the collection, and the
        // list download never enqueues it (its own menu row is the way to download an episode).
        val ids = page.tracks.map { it.spotifyTrackId }.filter { it.isNotBlank() && !isEpisodeKey(it) }.toSet()
        // Marked downloaded only when the download can start (downloads on, a download extension).
        if (!OfflineDownloader.ready()) return
        collections[page.uri] = OfflineCollection(page.uri, page.type, page.name, ids, System.currentTimeMillis(), quality?.name.orEmpty())
        save()
        keepPage(page)
        OfflineDownloader.enqueue(page.tracks, quality)
    }

    /**
     * Stops a list's download: what already arrived stays on the phone, the rest of the queue is
     * dropped and the list stops being marked as kept, so the arrow starts it again where it left
     * off (a downloaded song is never fetched twice).
     */
    fun cancel(uri: String) {
        val c = collections.remove(uri) ?: return
        save()
        // One call per song on a list of a thousand: off the caller's thread, or the UI jams.
        scope.launch { c.trackIds.forEach { com.music.spotui.data.offline.OfflineDownloader.cancel(it) } }
    }

    /**
     * Stop keeping a list: its songs go, unless another downloaded list still holds them.
     *
     * The songs come from the page as well as from the collection record, because the record is
     * not always there: a list downloaded by an older build has the files and the statuses but no
     * record, and the delete button used to look only at the record — it found nothing, deleted
     * nothing, and the screen still said "deleted" (seen in a report: `nothing to remove for
     * spotify:collection:tracks` with 1120 songs on the phone). Returns how many files were there.
     */
    fun removePage(uri: String, trackIds: Collection<String>): Int {
        val c = collections.remove(uri)
        val ids = (c?.trackIds.orEmpty() + trackIds).filter { it.isNotBlank() }.toSet()
        if (ids.isEmpty() && c == null) {
            app.myspoti.host.android.Logbook.log("offline: nothing to remove for $uri, and the page has no songs yet")
            return 0
        }
        val keptElsewhere = ids.filterTo(HashSet()) { id -> collections.values.any { id in it.trackIds } }
        // A song downloaded on its own loses that mark too: the user asked for this list's
        // downloads to go, and keeping the file because of an older single download would leave
        // exactly the songs they were deleting.
        synchronized(lock) { singles.removeAll((ids - keptElsewhere).toSet()) }
        save()
        com.music.spotui.data.api.ScreenCache.dropOfflinePage(uri.substringAfterLast(':'))
        val gone = ids - keptElsewhere
        val files = gone.count { OfflineStore.isDownloaded(it) }
        app.myspoti.host.android.Logbook.log(
            "offline: deleting ${c?.name ?: uri}: ${ids.size} song(s), ${gone.size} to delete, $files with a file" +
                if (keptElsewhere.isEmpty()) "" else ", ${keptElsewhere.size} kept by another list",
        )
        scope.launch { gone.forEach { OfflineDownloader.remove(it) } }
        return files
    }

    fun removeAll() {
        collections.clear()
        synchronized(lock) { singles.clear() }
        save()
    }

    /**
     * The list's current songs (from a complete page): new ones are downloaded, those
     * that left it are deleted unless something else keeps them.
     */
    fun sync(page: ContextPageModel) {
        val c = collections[page.uri] ?: return
        if (!page.complete) return
        // Episodes are never part of a downloaded list: they have their own queue and their
        // downloaded copies are kept by their own key, not by the list that shows them.
        val songs = page.tracks.filter { it.spotifyTrackId.isNotBlank() && !isEpisodeKey(it.spotifyTrackId) }
        // Songs the user deleted by hand stay out, whatever the list says now. The mark is kept
        // only while the song is still in the list: one that left it and came back is a new
        // download, not a deleted one.
        val onPage = songs.map { it.spotifyTrackId }.toSet()
        val ids = onPage.filterNot { it in c.dropped }.toSet()
        val gone = c.trackIds - ids
        collections[page.uri] = c.copy(
            name = page.name,
            trackIds = ids,
            syncedAt = System.currentTimeMillis(),
            dropped = c.dropped.intersect(onPage),
        )
        save()
        keepPage(page)
        val missing = songs.filter {
            it.spotifyTrackId !in c.dropped &&
                !OfflineStore.isDownloaded(it.spotifyTrackId) && OfflineStore.status[it.spotifyTrackId] == null
        }
        if (missing.isNotEmpty()) OfflineDownloader.enqueue(missing, com.music.spotui.data.preferences.DownloadQuality.saved(c.quality), auto = true)
        gone.filterNot { isKept(it) || isEpisodeKey(it) }.forEach { OfflineDownloader.remove(it) }
        if (missing.isNotEmpty() || gone.isNotEmpty()) Log.i(TAG, "${page.name}: +${missing.size} -${gone.size}")
    }

    /** The list's page as it is now, for opening it offline ([offlinePage]). */
    private fun keepPage(page: ContextPageModel) {
        if (page.complete) com.music.spotui.data.api.ScreenCache.offlinePage(page.uri.substringAfterLast(':')).write(page)
    }

    /**
     * The downloaded list at [uri] as a page, for offline: the one kept when it was downloaded or
     * last synced, else (a list downloaded before pages were kept) its downloaded songs. Blocks.
     */
    fun offlinePage(uri: String): ContextPageModel? {
        val c = collections[uri] ?: return null
        com.music.spotui.data.api.ScreenCache.offlinePage(uri.substringAfterLast(':')).read()?.let { return it }
        val songs = c.trackIds.mapNotNull { id -> OfflineStore.tracks[id]?.takeIf { OfflineStore.isDownloaded(id) }?.let(OfflineStore::toSong) }
        if (songs.isEmpty()) return null
        return ContextPageModel(uri = uri, type = c.type, name = c.name, coverUri = songs.first().coverUri, tracks = songs)
    }

    /** Brings every downloaded list up to date (at start, at most every 6 hours, online only). */
    fun refreshAll(context: Context, force: Boolean = false) {
        scope.launch {
            delay(15_000)
            if (!OfflineStore.isOnline(context)) return@launch
            // On mobile data the lists are not even read: the sync waits for Wi-Fi.
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val due = collections.values.filter { force || System.currentTimeMillis() - it.syncedAt > SYNC_EVERY_MS }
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
        val c = collections[uri] ?: return
        scope.launch {
            delay(1_500) // Spotify's own copy of the list catches up first.
            if (!OfflineStore.isOnline(context)) return@launch
            if (com.music.spotui.data.DataSaver.metered) { waitForWifi(); return@launch }
            val page = withTimeoutOrNull(60_000) { loadComplete(c) } ?: return@launch
            withContext(Dispatchers.Main) { sync(page) }
        }
    }

    private suspend fun loadComplete(c: OfflineCollection): ContextPageModel? {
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
                    .put("synced", c.syncedAt).put("tracks", JSONArray(c.trackIds.toList())).put("quality", c.quality)
                    .put("dropped", JSONArray(c.dropped.toList())))
            }
            JSONObject().put("version", 1).put("lists", lists).put("singles", JSONArray(singles.toList())).toString()
        }
        // The file is written off the caller's thread: this is called from list buttons, and a
        // write with a flush to the disk on the main thread is what froze the app once already.
        scope.launch {
            runCatching { com.music.spotui.data.writeTextSafely(file, text) }
                .onFailure { app.myspoti.host.android.Logbook.log("offline: downloaded lists not saved: ${it.message}") }
        }
    }

    private fun read(text: String) {
        val o = JSONObject(text)
        val lists = o.optJSONArray("lists") ?: JSONArray()
        for (i in 0 until lists.length()) {
            // One unreadable record must not take the others with it: the whole loop used to sit
            // inside a single runCatching, so a single bad entry left every downloaded list
            // unknown — 1120 songs on the phone, and a delete button that found nothing to remove.
            val c = runCatching { lists.getJSONObject(i) }.getOrNull() ?: continue
            val uri = c.optString("uri").takeIf { it.isNotBlank() } ?: continue
            runCatching {
                val tracks = c.optJSONArray("tracks") ?: JSONArray()
                val dropped = c.optJSONArray("dropped") ?: JSONArray()
                collections[uri] = OfflineCollection(
                    uri, c.optString("type"), c.optString("name"),
                    (0 until tracks.length()).map { tracks.getString(it) }.toSet(), c.optLong("synced"), c.optString("quality"),
                    (0 until dropped.length()).map { dropped.getString(it) }.toSet(),
                )
            }.onFailure {
                app.myspoti.host.android.Logbook.log("offline: list $uri not read: ${it.message}")
            }
        }
        val s = o.optJSONArray("singles") ?: JSONArray()
        synchronized(lock) { (0 until s.length()).forEach { runCatching { singles += s.getString(it) } } }
    }
}
