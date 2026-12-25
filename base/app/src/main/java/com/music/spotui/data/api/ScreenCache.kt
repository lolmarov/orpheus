package com.music.spotui.data.api

import android.util.AtomicFile
import android.util.Log
import com.music.spotui.data.entity.HomeFeedModel
import com.music.spotui.data.entity.LibraryEntry
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The last home feed, library and Liked Songs (and a few playlist and album pages), kept on disk: after a restart the screens
 * show them at once, while the hidden Web Player is still starting, then refresh.
 * Private app storage; cleared on logout ([clear]).
 */
object ScreenCache {
    private const val TAG = "ScreenCache"
    // Bumped when a cached model changes shape.
    private const val DIR = "screen_cache1"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    // One thread: writes and clear() run in call order, so a write already in
    // flight at logout cannot land after the clear and restore the old account.
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val pageLock = Any()
    private val dir: File by lazy { File(Graph.app.filesDir, DIR).also { it.mkdirs() } }

    val home = Entry("home", HomeFeedModel.serializer())
    val libraryRoot = Entry("library_root", ListSerializer(LibraryEntry.serializer()))
    val liked = Entry("liked", ListSerializer(SongsModel.serializer()))

    /**
     * When Liked Songs were last read in full from Spotify (not just their newest page): the list
     * on storage is trusted for a day after that, see Api.getLikedPage. Null when never.
     */
    fun likedFullAt(): Long? = runCatching { File(dir, "liked_full.stamp").takeIf { it.exists() }?.readText()?.trim()?.toLong() }.getOrNull()

    fun markLikedFull() { io.launch { runCatching { File(dir, "liked_full.stamp").writeText(System.currentTimeMillis().toString()) } } }

    /** An album page opened before, one file per album: it opens whole at once, the network refreshing it behind. */
    fun albumPage(id: String) = Entry("album_page_$id", com.music.spotui.data.entity.ContextPageModel.serializer())

    /** Keeps the [keep] most recent album pages on storage and deletes the others. */
    fun pruneAlbumPages(keep: Int) {
        io.launch {
            dir.listFiles { f -> f.name.startsWith("album_page_") && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
        }
    }

    /** A playlist page fetched ahead (see PagePrefetch), one file per playlist. */
    fun page(id: String) = Entry("page_$id", com.music.spotui.data.entity.ContextPageModel.serializer())

    /**
     * The page of a list downloaded as a whole (see OfflineCollections): cover, details and songs
     * in order, so it opens offline. Never pruned; gone with the list or at logout.
     */
    fun offlinePage(id: String) = Entry("offline_page_$id", com.music.spotui.data.entity.ContextPageModel.serializer())

    fun dropOfflinePage(id: String) { io.launch { File(dir, "offline_page_$id.json").delete() } }

    /** When the page of [id] was last saved; null when there is none. */
    fun pageSavedAt(id: String): Long? = File(dir, "page_$id.json").takeIf { it.exists() }?.lastModified()

    /** Keeps the [keep] most recent pages on storage and deletes the others. */
    fun prunePages(keep: Int) {
        io.launch {
            dir.listFiles { f -> f.name.startsWith("page_") && f.name.endsWith(".json") }
                ?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
        }
    }

    class Entry<T>(private val name: String, private val serializer: KSerializer<T>) {
        private val file get() = AtomicFile(File(dir, "$name.json"))

        /** Blocking read: call from a background thread. */
        fun read(): T? = runCatching {
            val bytes = synchronized(pageLock) {
                val f = file
                if (!f.baseFile.exists()) return null
                f.readFully()
            }
            json.decodeFromString(serializer, bytes.decodeToString())
        }.onFailure {
            // A newer page may have replaced the bad snapshot while it was decoding.
            Log.w(TAG, "ignore unreadable $name: ${it.javaClass.simpleName}")
        }.getOrNull()

        fun write(value: T) {
            io.launch {
                runCatching {
                    val bytes = json.encodeToString(serializer, value).encodeToByteArray()
                    synchronized(pageLock) {
                        val f = file
                        val out = f.startWrite()
                        try {
                            out.write(bytes)
                            f.finishWrite(out)
                        } catch (t: Throwable) { f.failWrite(out); throw t }
                    }
                }.onFailure { Log.w(TAG, "could not save $name: ${it.javaClass.simpleName}") }
            }
        }
    }

    /** Persisted map of trackId -> Spotify Canvas videoUrl for offline/cold-start playback. */
    fun readCanvasUrls(): Map<String, String> = runCatching {
        val f = AtomicFile(File(dir, "canvas_urls.json"))
        if (!f.baseFile.exists()) return emptyMap()
        val obj = org.json.JSONObject(f.readFully().decodeToString())
        buildMap {
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.optString(k)
                if (k.isNotBlank() && v.isNotBlank()) put(k, v)
            }
        }
    }.getOrDefault(emptyMap())

    fun saveCanvasUrl(trackId: String, url: String) {
        if (trackId.isBlank() || url.isBlank()) return
        io.launch {
            runCatching {
                val f = AtomicFile(File(dir, "canvas_urls.json"))
                val obj = if (f.baseFile.exists()) {
                    runCatching { org.json.JSONObject(f.readFully().decodeToString()) }.getOrElse { org.json.JSONObject() }
                } else org.json.JSONObject()
                if (obj.optString(trackId) == url) return@launch
                obj.put(trackId, url)
                val out = f.startWrite()
                try {
                    out.write(obj.toString().encodeToByteArray())
                    f.finishWrite(out)
                } catch (t: Throwable) { f.failWrite(out); throw t }
            }.onFailure { Log.w(TAG, "could not save canvas url: ${it.javaClass.simpleName}") }
        }
    }

    /** Removes any YouTube Music-specific cached page files while keeping Spotify caches intact. */
    fun clearYtm() {
        if (!Graph.isInitialized) return
        io.launch { clearYtmIn(dir) }
    }

    internal fun clearYtmIn(targetDir: File) {
        targetDir.listFiles { f ->
            val n = f.name
            (n.startsWith("page_ytmusic") || n.startsWith("album_page_ytmusic") || n.startsWith("ytm_")) &&
                !n.startsWith("offline_page_")
        }?.forEach { it.delete() }
    }

    /** Logout / account switch. */
    fun clear() { io.launch { dir.listFiles()?.forEach { it.delete() } } }
}
