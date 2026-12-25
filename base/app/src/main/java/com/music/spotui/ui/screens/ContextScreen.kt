package com.music.spotui.ui.screens

import app.myspoti.api.bestCoverUrl
import com.music.spotui.ui.components.titleMarquee
import com.music.spotui.ui.components.wideClickable
import com.music.spotui.ui.theme.AppDestructive
import com.music.spotui.ui.theme.tone
import com.music.spotui.ui.theme.AppText
import com.music.spotui.ui.theme.headerTint

import com.music.spotui.ui.theme.AppMuted

import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.ui.res.stringResource

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import com.music.spotui.ui.components.SkeletonKind
import com.music.spotui.ui.components.animatedRow
import com.music.spotui.ui.components.pressable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Group
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavController
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.CrossFade
import com.bumptech.glide.integration.compose.GlideImage
import com.bumptech.glide.integration.compose.placeholder
import com.music.spotui.data.api.Api
import com.music.spotui.data.api.EditablePlaylists
import com.music.spotui.data.api.Response
import com.music.spotui.data.entity.ContextPageModel
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.di.CurrentSongState
import com.music.spotui.di.Graph
import com.music.spotui.di.Palette
import com.music.spotui.di.SongPlayer
import com.music.spotui.ui.components.Loader
import com.music.spotui.ui.components.applyCoverCropSpec
import com.music.spotui.ui.navigation.artistRoute
import app.myspoti.engine.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.withLock
import app.myspoti.host.android.MyspotiRuntime

private val SpotifyGreen: Color get() = com.music.spotui.ui.theme.AppAccent
private val PageBackground: Color get() = com.music.spotui.ui.theme.AppBackground

internal class SingleJobSlot {
    private var job: kotlinx.coroutines.Job? = null

    fun replace(launch: () -> kotlinx.coroutines.Job) {
        job?.cancel()
        job = launch()
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

internal object ContextPageLogic {
    fun filterUniqueRecommendations(
        candidates: List<SongsModel>,
        inListIds: Set<String>,
        seenIds: Set<String>,
    ): List<SongsModel> = candidates
        .filter { it.spotifyTrackId.isNotBlank() && it.spotifyTrackId !in inListIds && it.spotifyTrackId !in seenIds }
        .distinctBy { it.spotifyTrackId }

    suspend fun runRefreshableLoad(
        isYtm: Boolean,
        onYtm: suspend () -> Unit,
        onSpotify: suspend () -> Unit,
        onFinish: () -> Unit,
    ) {
        try {
            if (isYtm) onYtm() else onSpotify()
        } finally {
            onFinish()
        }
    }
}

/** Album / playlist page, loaded by Spotify id and laid out like the official app. */
class ContextViewModel(
    private val api: Api = Graph.api,
    private val state: CurrentSongState = Graph.currentSongState,
) : ViewModel() {
    companion object {
        // Last pages shown, process-wide (back / forward / reopen are instant).
        private val recent = object : java.util.LinkedHashMap<String, Response<ContextPageModel>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Response<ContextPageModel>>?) = size > 12
        }.let { java.util.Collections.synchronizedMap(it) }

        /** Signed out: the pages shown belong to the old account. */
        fun clearCache() { recent.clear(); inflight.values.forEach { it.cancel() }; inflight.clear() }

        /** Clears cached YouTube Music pages while leaving Spotify pages untouched. */
        fun clearYtmCache() {
            synchronized(recent) {
                val keysToRemove = recent.entries
                    .filter { (k, v) ->
                        k.startsWith("liked-ytm:") ||
                            k.contains("ytmusic:") ||
                            (v as? Response.Success)?.data?.uri?.startsWith("ytmusic:") == true
                    }
                    .map { it.key }
                keysToRemove.forEach { recent.remove(it) }
            }
            inflight.entries.forEach { (k, job) ->
                if (k.startsWith("liked-ytm:") || k.contains("ytmusic:")) {
                    job.cancel()
                    inflight.remove(k, job)
                }
            }
        }

        internal fun putCachedPageForTest(cacheKey: String, page: ContextPageModel) {
            recent[cacheKey] = Response.Success(page)
        }

        internal fun cachedPageForTest(cacheKey: String): ContextPageModel? =
            (recent[cacheKey] as? Response.Success)?.data

        // Look-ups started by a touch (see pressHint), joined by the page when it opens.
        private val inflight = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Unit>>()
        private val prefetchScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

        /** A playlist up to this long is prefetched whole, longer ones by their first page. */
        private const val WHOLE_PLAYLIST_MAX = 200

        /** Pages likely to be opened next (top of the library, home shortcuts), loaded quietly. */
        fun prefetchSoon(pages: List<Pair<String, String>>) {
            prefetchScope.launch {
                kotlinx.coroutines.delay(1_000)
                // One after the other: they must not slow down what is on screen.
                for ((type, id) in pages) {
                    prefetch(type, id)
                    inflight["$type:$id"]?.await()
                }
            }
        }

        /** Start loading a page the user is about to open (first page of tracks). */
        fun prefetch(type: String, id: String) {
            if (type == "liked-ytm" || id.startsWith("ytmusic:")) return
            if (id.isBlank() && type != "liked") return
            val key = "$type:$id"
            if (recent[key] is Response.Success || inflight.containsKey(key)) return
            inflight[key] = prefetchScope.async {
                try {
                    val api = Graph.api
                    val flow = when (type) {
                        "album" -> api.getAlbumPage(id)
                        "liked" -> api.getLikedPage()
                        else -> api.getPlaylistPage(id)
                    }
                    // The first page of tracks; a playlist of 200 songs or fewer is waited for whole (as
                    // PagePrefetch does), so it opens complete rather than cut after its first 100.
                    var first: Response<ContextPageModel>? = null
                    val settled = flow.first { r ->
                        if (r is Response.Loading) return@first false
                        if (first == null) first = r
                        r !is Response.Success || type != "playlist" || r.data.complete || r.data.tracks.size > WHOLE_PLAYLIST_MAX
                    }
                    val shown = (settled as? Response.Success)?.takeIf { it.data.complete } ?: first
                    if (shown is Response.Success) {
                        recent[key] = shown
                        // The hearts are known before the page opens.
                        val p = shown.data
                        if (p.type != "liked" && p.type != "liked-artist") SongPlayer.libraryContains(
                            p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri)
                        // The header's cover (the big one) is on storage before the page draws it.
                        val headerUrl = com.music.spotui.ui.components.resolveCoverCardUrl(p.coverUri, p.uri)
                        if (headerUrl.startsWith("http") && !com.music.spotui.data.DataSaver.metered)
                            runCatching { com.bumptech.glide.Glide.with(Graph.app).downloadOnly().load(headerUrl).submit() }
                    }
                } catch (t: kotlinx.coroutines.CancellationException) {
                    throw t
                } catch (_: Throwable) {
                } finally {
                    inflight.remove(key)
                }
            }
        }
    }
    private val _page = MutableStateFlow<Response<ContextPageModel>>(Response.Loading())
    val page: StateFlow<Response<ContextPageModel>> = _page
    val savedUris = mutableStateOf<Set<String>>(emptySet())
    val contextSaved = mutableStateOf(false)
    /** The page is a playlist the user may change: only there can a track be removed. */
    val editableContext = mutableStateOf(false)
    /** Who can change this playlist: more than one when it is collaborative (their faces in the header). */
    val members = mutableStateOf<List<app.myspoti.api.PlaylistMember>>(emptyList())
    /** On a collaborative playlist: who added each row (by row id, then by song). */
    val adders = mutableStateOf<Map<String, app.myspoti.api.PlaylistMember>>(emptyMap())
    /** Someone else's collaborative playlist this account was never invited to: it can't add to it. */
    val collabLocked = mutableStateOf(false)
    private var key: String? = null
    private val loadSlot = SingleJobSlot()
    @Volatile
    private var loadGen = 0L
    private val likedTapsSlot = SingleJobSlot()
    private val likedChangesSlot = SingleJobSlot()
    @Volatile
    private var savedChecked = 0
    private var refreshSavedJob: kotlinx.coroutines.Job? = null

    private var lastType = ""
    private var lastId = ""

    /** A pull-to-refresh is reading the page again. */
    val refreshing = mutableStateOf(false)

    /** "Recommended songs" under an own playlist; null until asked. */
    val recs = mutableStateOf<List<SongsModel>?>(null)
    /** Suggested already (shown, added or refreshed away): not suggested again on this page. */
    private val recsSeen = LinkedHashSet<String>()
    private var recsJob: kotlinx.coroutines.Job? = null

    /** Asks Spotify for songs that fit [p] (its name when it is empty), [refresh] for new ones. */
    fun loadRecs(p: ContextPageModel, refresh: Boolean = false) {
        if (recsJob?.isActive == true) return
        if (!refresh && recs.value != null) return
        recsJob = viewModelScope.launch(Dispatchers.IO) {
            val inList = p.tracks.mapTo(HashSet()) { it.spotifyTrackId }
            val skip = (inList + recsSeen).map { "spotify:track:$it" }
            val got = ContextPageLogic.filterUniqueRecommendations(
                candidates = runCatching { MyspotiRuntime.api.playlists.recommended(p.uri, limit = RECS_COUNT, skip = skip) }
                    .getOrDefault(emptyList()).map(api::songOf),
                inListIds = inList,
                seenIds = recsSeen,
            )
            got.forEach { recsSeen += it.spotifyTrackId }
            recs.value = got
        }
    }

    /** [song] added to the playlist: it leaves the suggestions at once, and one more is asked for when few remain. */
    fun takeRec(p: ContextPageModel, song: SongsModel) {
        val left = recs.value.orEmpty().filter { it.spotifyTrackId != song.spotifyTrackId }
        recs.value = left
        if (left.size < 3) loadRecs(p, refresh = true)
    }

    fun refresh() {
        if (refreshing.value || key == null) return
        refreshing.value = true
        reload()
    }

    /** Set by [reload]: the next load skips the short-lived caches (whole Liked list, playlist songs). */
    private var fresh = false

    /** After an edit (name, cover, description): the page from the server again. */
    fun reload() {
        val k = key ?: return
        recent.remove(k)
        key = null
        fresh = true
        // The likes, the members and who added each song are read again with the new list (a
        // song just added showed no face on a collaborative playlist).
        savedChecked = 0
        load(lastType, lastId)
    }

    private var warmedFor = ""

    fun load(type: String, id: String) {
        lastType = type; lastId = id
        val cacheKey = "$type:$id"
        if (key == cacheKey) return
        key = cacheKey
        val myGen = ++loadGen
        savedChecked = 0
        refreshSavedJob?.cancel()
        loadSlot.cancel()
        likedTapsSlot.cancel()
        likedChangesSlot.cancel()
        // A page seen recently is on screen from the first frame (no blank, then pop,
        // in the middle of the slide); the network still refreshes it behind.
        recent[cacheKey]?.let { _page.value = it }
        val pending = inflight[cacheKey]
        loadSlot.replace {
            viewModelScope.launch(Dispatchers.IO) {
                if (type == "downloads") {
                    val tracks = com.music.spotui.data.offline.OfflineStore.snapshotTracks()
                        .filter { com.music.spotui.data.offline.OfflineStore.isFileReadable(it) }
                        .sortedByDescending { it.addedAt }
                        .distinctBy { it.file.ifBlank { it.trackId } }
                    val songs = tracks.map { t ->
                        val base = com.music.spotui.data.offline.OfflineStore.toSong(t)
                        val codecTag = t.actualCodecLabel.takeIf { it.isNotBlank() }
                        val svcTag = if (com.music.spotui.data.offline.isYtmKey(t.trackId)) "YT Music" else "Spotify"
                        val artistWithMeta = listOfNotNull(
                            base.singer.takeIf { it.isNotBlank() },
                            codecTag,
                            svcTag,
                        ).joinToString(" · ")
                        base.copy(singer = artistWithMeta)
                    }
                    val page = ContextPageModel(
                        uri = com.music.spotui.data.local.DOWNLOADS_COLLECTION_URI,
                        type = "downloads",
                        name = "Скачанное",
                        coverUri = "",
                        ownerName = "На устройстве",
                        metaLine = com.music.spotui.ui.components.formatRuTrackCount(songs.size),
                        tracks = songs,
                        complete = true,
                    )
                    _page.value = Response.Success(page)
                    recent[cacheKey] = Response.Success(page)
                    com.music.spotui.data.local.HubRecentOpenedStore.recordOpened(page.uri)
                    return@launch
                }
                var fromDisk = false
                ContextPageLogic.runRefreshableLoad(
                    isYtm = type == "liked-ytm" || id.startsWith("ytmusic:"),
                    onYtm = ytmLoad@{
                        val ytmEpoch = com.music.spotui.di.YtmSessionManager.sessionEpoch
                        // Touched a moment ago: join that look-up instead of sending a second one.
                        if (pending != null && _page.value !is Response.Success) {
                            runCatching { pending.await() }
                            if (!com.music.spotui.di.YtmSessionManager.isCurrentEpoch(ytmEpoch)) return@ytmLoad
                            recent[cacheKey]?.let { _page.value = it }
                        }
                        val offlineUri = when (type) {
                            "album", "playlist" -> if (id.startsWith("ytmusic:")) id else "spotify:$type:$id"
                            "liked-ytm" -> "ytmusic:collection:liked"
                            else -> null
                        }
                        if (_page.value !is Response.Success && offlineUri != null)
                            com.music.spotui.data.offline.OfflineCollections.offlinePage(offlineUri)?.let { rawPage ->
                                fromDisk = true
                                val initialPage = if (!rawPage.complete && rawPage.metaLine.contains("только скачанные", ignoreCase = true)) {
                                    rawPage.copy(metaLine = "обновляем список")
                                } else rawPage
                                _page.value = Response.Success(initialPage)
                                if (initialPage.complete) {
                                    com.music.spotui.di.OfflineSwitchController.registerContextTracks(initialPage.uri, initialPage.tracks)
                                }
                            }
                        fresh = false
                        val ytmResult = runCatching {
                            loadYtmContextPage(type, id, ytmEpoch)
                        }
                        if (!com.music.spotui.di.YtmSessionManager.isCurrentEpoch(ytmEpoch)) return@ytmLoad
                        ytmResult.fold(
                            onSuccess = { page ->
                                _page.value = Response.Success(page)
                                recent[cacheKey] = Response.Success(page)
                                com.music.spotui.data.local.HubRecentOpenedStore.recordOpened(page.uri)
                            },
                            onFailure = { err ->
                                if (err is kotlinx.coroutines.CancellationException) throw err
                                if (!fromDisk) {
                                    _page.value = Response.Error(err.message ?: "error")
                                } else {
                                    val cur = (_page.value as? Response.Success)?.data
                                    if (cur != null && !cur.complete && cur.metaLine.contains("обновляем список", ignoreCase = true)) {
                                        _page.value = Response.Success(cur.copy(metaLine = "Показаны только скачанные"))
                                    }
                                }
                            },
                        )
                    },
                    onSpotify = {
                        // Touched a moment ago: join that look-up instead of sending a second one.
                        if (pending != null && _page.value !is Response.Success) {
                            runCatching { pending.await() }
                            recent[cacheKey]?.let { _page.value = it }
                        }
                        val offlineUri = when (type) {
                            "album", "playlist" -> "spotify:$type:$id"
                            "liked" -> "spotify:collection:tracks"
                            else -> null
                        }
                        if (_page.value !is Response.Success && offlineUri != null)
                            com.music.spotui.data.offline.OfflineCollections.offlinePage(offlineUri)?.let {
                                fromDisk = true
                                _page.value = Response.Success(it)
                                com.music.spotui.di.OfflineSwitchController.registerContextTracks(it.uri, it.tracks)
                            }
                        if (_page.value !is Response.Success && type == "playlist")
                            com.music.spotui.data.api.ScreenCache.page(id).read()?.let {
                                fromDisk = true
                                _page.value = Response.Success(it)
                                com.music.spotui.di.OfflineSwitchController.registerContextTracks(it.uri, it.tracks)
                            }
                        val force = fresh.also { fresh = false }
                        val flow = when (type) {
                            "album" -> api.getAlbumPage(id)
                            "liked" -> api.getLikedPage(full = force)
                            // id: "<artist id>|<artist name>"
                            "liked-artist" -> api.getLikedByArtistPage(id.substringBefore('|'), id.substringAfter('|', ""))
                            else -> api.getPlaylistPage(id, force = force)
                        }
                        // Liked Songs: a like or unlike anywhere puts the list right at once.
                        if (type == "liked") {
                            fun show(songs: List<SongsModel>) {
                                val current = (_page.value as? Response.Success)?.data ?: return
                                val updated = Response.Success(current.copy(
                                    tracks = songs,
                                    metaLine = Graph.app.resources.getQuantityString(R.plurals.liked_songs_header_metadata_text, songs.size, songs.size),
                                ))
                                _page.value = updated
                                recent[cacheKey] = updated
                            }
                            // An unlike leaves the list on the tap, before Spotify has answered (reported: slow).
                            likedTapsSlot.replace {
                                viewModelScope.launch(Dispatchers.IO) {
                                    SongPlayer.likedTaps.collect { (id, liked) ->
                                        if (liked) return@collect
                                        val current = (_page.value as? Response.Success)?.data ?: return@collect
                                        if (current.tracks.any { it.spotifyTrackId == id }) show(current.tracks.filterNot { it.spotifyTrackId == id })
                                    }
                                }
                            }
                            // Once Spotify took it, the newest songs are read again: at once, then once more
                            // in case the first read still had the old list.
                            likedChangesSlot.replace {
                                viewModelScope.launch(Dispatchers.IO) {
                                    SongPlayer.likedChanges.drop(1).collectLatest {
                                        api.mergeLikedHead()?.let(::show)
                                        kotlinx.coroutines.delay(2_500)
                                        api.mergeLikedHead()?.let(::show)
                                    }
                                }
                            }
                        }
                        flow.collect { r ->
                            if (r is Response.Loading && _page.value is Response.Success) return@collect
                            // Offline or refused: the page already on screen stays rather than an error.
                            if (r is Response.Error && fromDisk && _page.value is Response.Success) return@collect
                            // A refresh keeps the full list on screen until the new one is complete: the first
                            // page alone would cut a long playlist short and lose the place in it.
                            if ((refreshing.value || fromDisk) && r is Response.Success && !r.data.complete &&
                                (_page.value as? Response.Success)?.data?.let { it.uri == r.data.uri && it.tracks.size > r.data.tracks.size } == true) return@collect
                            _page.value = r
                            if (r is Response.Success) {
                                recent[cacheKey] = r
                                val p = r.data
                                com.music.spotui.di.OfflineSwitchController.registerContextTracks(p.uri, p.tracks)
                                // Its first songs are made ready, so a tap plays at once (an audio-source extension).
                                if (warmedFor != p.uri) { warmedFor = p.uri; viewModelScope.launch { runCatching { com.music.spotui.extensions.ExtensionAudio.warm(p.tracks) } } }
                                if (type == "playlist" && p.complete) com.music.spotui.data.api.PagePrefetch.refreshed(id, p)
                                com.music.spotui.data.local.HubRecentOpenedStore.recordOpened(p.uri)
                                // Check saved state on the first page and again once complete.
                                if ((savedChecked == 0 && p.tracks.isNotEmpty()) || (p.complete && savedChecked < 2)) {
                                    savedChecked = if (p.complete) 2 else 1
                                    refreshSavedJob?.cancel()
                                    refreshSavedJob = refreshSaved(p, myGen)
                                }
                            }
                        }
                    },
                    onFinish = {
                        if (loadGen == myGen) refreshing.value = false
                    },
                )
            }
        }
    }

    private suspend fun loadYtmContextPage(
        type: String,
        id: String,
        ytmEpoch: Long = com.music.spotui.di.YtmSessionManager.sessionEpoch,
    ): ContextPageModel {
        val lib = com.music.spotui.di.YtmSessionManager.library
        val meta = com.music.spotui.di.YtmSessionManager.metadata
        fun ytmSongsOf(list: List<app.myspoti.api.Track>, fallbackCover: String = ""): List<SongsModel> =
            list.map { t ->
                val vid = t.uri.substringAfterLast(':')
                val trackUri = "ytmusic:track:$vid"
                val singer = t.artists.joinToString(", ") { it.name }
                val cover = t.bestCoverUrl().ifBlank { app.myspoti.api.resolveYtmCoverUri(fallbackCover, trackUri) }
                SongsModel(
                    id = "ytm:$vid".hashCode() and 0x7fffffff,
                    title = t.name,
                    album = t.album?.name.orEmpty(),
                    singer = singer,
                    coverUri = cover,
                    url = trackUri,
                    spotifyTrackId = "",
                    explicit = t.explicit,
                    durationMs = t.durationMs.toInt(),
                    playable = t.playable,
                    rowUid = t.uid.orEmpty(),
                )
            }

        return when {
            type == "liked-ytm" -> {
                val likedResult = loadAllYtmLikedTracks(lib)
                val tracks = likedResult.tracks
                val totalCount = likedResult.totalCount
                val songs = ytmSongsOf(tracks)
                val likedUris = songs.mapNotNull { s ->
                    val vid = s.url.removePrefix("ytmusic:track:")
                    if (vid.isNotBlank()) "ytmusic:track:$vid" else null
                }
                com.music.spotui.di.YtmSessionManager.markYtmTracksLikedIfCurrent(ytmEpoch, likedUris)
                ContextPageModel(
                    uri = "ytmusic:collection:liked",
                    type = "liked",
                    name = "Любимые треки · YT Music",
                    coverUri = songs.firstOrNull()?.coverUri.orEmpty(),
                    ownerName = com.music.spotui.di.YtmSessionManager.userName.value.orEmpty(),
                    metaLine = ytmLikedHeaderMetaLine(
                        loadedCount = songs.size,
                        totalCount = maxOf(totalCount, likedResult.expectedCount ?: 0),
                        complete = likedResult.complete,
                        exhausted = likedResult.exhausted,
                    ),
                    tracks = songs,
                    complete = likedResult.complete,
                )
            }
            type == "album" || id.startsWith("ytmusic:album:") -> {
                val cleanUri = if (id.startsWith("ytmusic:album:")) id else "ytmusic:album:$id"
                val album = meta.album(cleanUri)
                val tracks = meta.albumTracks(cleanUri, 0, 100).items
                val cover = app.myspoti.api.resolveYtmCoverUri(album.images.maxByOrNull { it.width ?: 0 }?.url.orEmpty(), null)
                val songs = ytmSongsOf(tracks, cover)
                ContextPageModel(
                    uri = cleanUri,
                    type = "album",
                    name = album.name,
                    coverUri = cover,
                    ownerName = album.artists.joinToString(", ") { it.name },
                    metaLine = listOfNotNull(album.type.replaceFirstChar { it.uppercase() }, album.releaseDate).joinToString(" • "),
                    tracks = songs,
                    complete = true,
                )
            }
            else -> {
                val cleanId = id.removePrefix("ytmusic:playlist:").removePrefix("VL")
                val cleanUri = "ytmusic:playlist:$cleanId"
                val info = runCatching { lib.playlistInfo(cleanUri) }.getOrNull()
                val tracks = lib.playlistTracks(cleanUri, 0, 100).items
                val cover = app.myspoti.api.resolveYtmCoverUri(info?.images?.maxByOrNull { it.width ?: 0 }?.url.orEmpty(), null)
                val songs = ytmSongsOf(tracks, cover)
                ContextPageModel(
                    uri = cleanUri,
                    type = "playlist",
                    name = info?.name?.takeIf { it.isNotBlank() } ?: "Плейлист YT Music",
                    coverUri = cover.ifBlank { songs.firstOrNull()?.coverUri.orEmpty() },
                    description = info?.description.orEmpty(),
                    ownerName = info?.owner.orEmpty().ifBlank { "YouTube Music" },
                    metaLine = "${songs.size} треков",
                    tracks = songs,
                    complete = true,
                )
            }
        }
    }

    private fun refreshSaved(p: ContextPageModel, expectedGen: Long) = viewModelScope.launch {
        if (p.uri.startsWith("ytmusic:")) return@launch
        fun isStale(): Boolean =
            loadGen != expectedGen || (_page.value as? Response.Success)?.data?.uri?.let { it != p.uri } == true
        if (isStale()) return@launch
        if (p.type == "liked" || p.type == "liked-artist") {
            // Everything here is liked by definition.
            savedUris.value = p.tracks.map { "spotify:track:${it.spotifyTrackId}" }.toSet()
            return@launch
        }
        val uris = p.tracks.mapNotNull { s -> s.spotifyTrackId.takeIf { it.isNotBlank() }?.let { "spotify:track:$it" } } + p.uri
        // Apart from what follows: the hearts of a 6000-song list are 120 requests one after the
        // other, and the page's own controls (add songs, members, who added what) waited behind
        // all of them.
        launch {
            val saved = SongPlayer.libraryContains(uris)
            if (isStale()) return@launch
            savedUris.value = saved
            contextSaved.value = p.uri in saved
            // Reported: a playlist in the Library with an empty heart, nothing to take it out with,
            // until a pull-to-refresh of the Library. The list catches up by itself.
            if (p.type == "playlist") {
                val listed = withContext(Dispatchers.IO) { com.music.spotui.data.preferences.getCachedLibraryEntries(Graph.app) }
                if (isStale()) return@launch
                if (com.music.spotui.data.api.LibraryEdits.listedButNotSaved(p.uri, saved, listed)) {
                    app.myspoti.host.android.Logbook.log("library: ${p.uri} listed but not saved, the list is read again")
                    com.music.spotui.data.api.LibraryEdits.reloadSoon()
                }
            }
        }
        // A11: Spotify refuses an edit to a list the user cannot change, so the entry is only
        // offered where it would work (own and collaborative playlists, as Spotify itself).
        if (p.type == "playlist") {
            val editable = withContext(Dispatchers.IO) {
                runCatching { EditablePlaylists.load().any { it.id == p.uri.substringAfterLast(':') } }.getOrDefault(false)
            }
            if (isStale()) return@launch
            editableContext.value = editable
        }
        if (p.type == "playlist" && !p.isBlend) {
            val loadedMembers = withContext(Dispatchers.IO) {
                runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(emptyList())
            }
            if (isStale()) return@launch
            members.value = loadedMembers
        }
        // Collaborative: each song shows who added it (the official app's small face on the row).
        val crew = members.value.associateBy { it.username }
        val loadedAdders = if (crew.size < 2) emptyMap() else withContext(Dispatchers.IO) {
            runCatching {
                val out = HashMap<String, app.myspoti.api.PlaylistMember>()
                MyspotiRuntime.api.playlists.addedBy(p.uri).forEach { r ->
                    val m = crew[r.username] ?: return@forEach
                    if (r.rowUid.isNotBlank()) out["row:" + r.rowUid] = m
                    out.putIfAbsent("song:" + r.trackUri.substringAfterLast(':'), m)
                }
                out
            }.getOrDefault(emptyMap())
        }
        if (isStale()) return@launch
        adders.value = loadedAdders
        // Collaborative yet not editable here: only an invitation link lets this account add songs.
        // Said on the page instead of leaving the user wondering where the + went.
        val locked = p.type == "playlist" && !p.isBlend && !editableContext.value && withContext(Dispatchers.IO) {
            runCatching { MyspotiRuntime.api.playlists.access(p.uri) == app.myspoti.api.PlaylistAccess.COLLABORATIVE }.getOrDefault(false)
        }
        if (isStale()) return@launch
        collabLocked.value = locked
    }

    /**
     * Owner, from the "Shared with" list: a member becomes a collaborator or a listener, or leaves
     * the playlist ([collaborator] null). The list answers at once; a refusal puts back what Spotify has.
     */
    fun changeMember(p: ContextPageModel, m: app.myspoti.api.PlaylistMember, collaborator: Boolean?, onDone: (Boolean) -> Unit) {
        val before = members.value
        members.value = if (collaborator == null) before.filter { it.username != m.username }
        else before.map { if (it.username == m.username) it.copy(isCollaborator = collaborator) else it }
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    if (collaborator == null) MyspotiRuntime.api.playlists.removeMember(p.uri, m.username)
                    else MyspotiRuntime.api.playlists.setMemberCollaborator(p.uri, m.username, collaborator)
                }.isSuccess
            }
            if (!ok) members.value = withContext(Dispatchers.IO) {
                runCatching { MyspotiRuntime.api.playlists.members(p.uri) }.getOrDefault(before)
            }
            onDone(ok)
        }
    }

    fun toggleContextSaved(p: ContextPageModel) {
        val on = !(SongPlayer.library[p.uri] ?: contextSaved.value)
        com.music.spotui.di.Haptics.toggle(on)
        contextSaved.value = on
        SongPlayer.setSaved(p.uri, on)
    }

    /**
     * The track left this page's playlist: its row goes at once, so the list answers the tap
     * without waiting for Spotify (the write reads every page of the playlist first). A
     * failure puts the page back from the server.
     */
    fun dropTrack(song: SongsModel) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        // The row, not the song: the same song twice in a playlist has the same id twice.
        val at = if (song.rowUid.isNotBlank()) current.tracks.indexOfFirst { it.rowUid == song.rowUid }
            else current.tracks.indexOfFirst { it.id == song.id }
        if (at < 0) return
        val updated = Response.Success(current.copy(tracks = current.tracks.toMutableList().apply { removeAt(at) }))
        _page.value = updated
        recent[k] = updated
    }

    // Moves are written one at a time, in the order they were made.
    private val moveWrites = kotlinx.coroutines.sync.Mutex()

    /**
     * A row of this page's playlist moved by hand: the list takes its new order at once, then
     * Spotify is told. A refusal puts the order back as it was and [onDone] gets false. Returns
     * false when the page could not take the move (its rows changed under the drag).
     */
    fun moveRow(move: PlaylistReorder.RowMove, onDone: (Boolean) -> Unit): Boolean {
        val k = key ?: return false
        val current = (_page.value as? Response.Success)?.data ?: return false
        val tracks = PlaylistReorder.applied(current.tracks, move) { it.rowUid } ?: return false
        val updated = Response.Success(current.copy(tracks = tracks))
        _page.value = updated
        recent[k] = updated
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                moveWrites.withLock {
                    runCatching { MyspotiRuntime.api.playlists.moveTracks(current.uri, listOf(move.uid), move.beforeUid) }.isSuccess
                }
            }
            val id = current.uri.substringAfterLast(':')
            if (ok) withContext(Dispatchers.IO) {
                // The songs kept for this playlist (same count, so reused as they were) are read again,
                // and its copies on storage take the new order.
                Api.invalidatePlaylist(id)
                val now = (_page.value as? Response.Success)?.data?.takeIf { it.uri == current.uri } ?: return@withContext
                com.music.spotui.data.api.PagePrefetch.refreshed(id, now)
                com.music.spotui.data.offline.OfflineCollections.sync(now)
            } else if (_page.value === updated) {
                _page.value = Response.Success(current)
                recent[k] = Response.Success(current)
            } else reload()
            onDone(ok)
        }
        return true
    }

    /** A name or description just saved shows in the header at once; the page is read again behind it. */
    fun showDetails(name: String, description: String) {
        val k = key ?: return
        val current = (_page.value as? Response.Success)?.data ?: return
        val updated = Response.Success(current.copy(name = name, description = description))
        _page.value = updated
        recent[k] = updated
    }

    /**
     * Smart shuffle (Spotify keeps its own for Premium): the playlist shuffled, with one of
     * Spotify's recommendations for it after every [SmartShuffle.EVERY] songs.
     */
    fun playSmart(p: ContextPageModel, first: SongsModel?) {
        viewModelScope.launch { SmartShuffle.start(p, first) }
    }

    fun play(p: ContextPageModel, song: SongsModel, sort: TrackOrder = TrackOrder()) {
        com.music.spotui.data.local.HubRecentOpenedStore.recordOpened(p.uri)
        if (p.type == "downloads") {
            val ordered = sort.apply(p.tracks)
            val store = com.music.spotui.data.offline.OfflineStore
            val localTracks = ordered.mapNotNull { s -> store.lookupDownloaded(s, verifyReadable = true)?.track?.let(store::toLocalTrack) }
            if (localTracks.isEmpty()) return
            val targetId = store.lookupDownloaded(song, verifyReadable = true)?.track?.let(store::toLocalTrack)?.id
            val idx = localTracks.indexOfFirst { it.id == targetId }.coerceAtLeast(0)
            com.music.spotui.di.OfflineSwitchController.clearHybridState()
            SongPlayer.registerContextName(p.uri, p.name)
            com.music.spotui.di.LocalPlayer.play(localTracks, idx, context = p.name, contextUri = p.uri)
            return
        }
        if (p.uri.startsWith("ytmusic:") || song.url.startsWith("ytmusic:track:")) {
            val ordered = sort.apply(p.tracks)
            val app = Graph.app
            val store = com.music.spotui.data.offline.OfflineStore
            SongPlayer.registerContextName(p.uri, p.name)
            com.music.spotui.di.OfflineSwitchController.registerContextTracks(p.uri, ordered)
            val offline = !store.isOnline(app) || com.music.spotui.data.DataSaver.active
            val preferOffline = com.music.spotui.data.preferences.OfflineModePref.isPreferOffline(p.uri)
            if (offline) {
                val queue = com.music.spotui.data.offline.LocalPlayPlan.ytmQueue(ordered, true) {
                    store.isDownloaded(it)
                }
                val idx = queue.indexOfFirst { it === song }.takeIf { it >= 0 }
                    ?: queue.indexOfFirst { it.url == song.url }
                if (idx < 0) {
                    android.widget.Toast.makeText(app, app.getString(R.string.offline_track_not_downloaded), android.widget.Toast.LENGTH_SHORT).show()
                    return
                }
                com.music.spotui.di.YtmPlayback.playYtmSongs(queue, idx, p.name, p.uri, preferOffline = true)
                return
            }
            val idx = ordered.indexOfFirst { it === song }.takeIf { it >= 0 }
                ?: ordered.indexOfFirst { it.url == song.url }
            if (idx < 0) return
            if (preferOffline) {
                com.music.spotui.di.OfflineSwitchController.startHybridPlaylist(ordered, ordered[idx], p.name, p.uri, shuffle = false)
            } else {
                com.music.spotui.di.YtmPlayback.playYtmSongs(ordered, idx, p.name, p.uri, preferOffline = false)
            }
            return
        }
        // Local files of the playlist (Spotify holds their tags only): one found on this device
        // plays from there, with the other such files of the list; one not found cannot play,
        // the next song that can does.
        with(com.music.spotui.data.local.LocalFileMatch) {
            val sorted = sort.apply(p.tracks)
            if (song.isUnmatchedLocal) {
                val after = sorted.drop(sorted.indexOfFirst { it.id == song.id && it.rowUid == song.rowUid } + 1)
                val next = (after + sorted).firstOrNull { !it.isUnmatchedLocal } ?: return
                return play(p, next, sort)
            }
            if (song.isDeviceFile) {
                viewModelScope.launch {
                    val files = com.music.spotui.data.local.LocalMusic.tracks(Graph.app).associateBy { key(it) }
                    val list = sorted.mapNotNull { files[it.url] }
                    val at = list.indexOfFirst { key(it) == song.url }.coerceAtLeast(0)
                    if (list.isNotEmpty()) com.music.spotui.di.LocalPlayer.play(list, at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
                }
                return
            }
        }
        // No connection (the Web Player cannot stream), or the data saver on mobile data:
        // the page's downloaded songs play from the phone. Online, a downloaded song also plays
        // from its file when the whole list is downloaded (it used to stream anyway).
        val app = Graph.app
        val store = com.music.spotui.data.offline.OfflineStore
        val ordered = sort.apply(p.tracks)
        SongPlayer.registerContextName(p.uri, p.name)
        com.music.spotui.di.OfflineSwitchController.registerContextTracks(p.uri, ordered)
        val offline = !store.isOnline(app)
        val dataSaver = com.music.spotui.data.DataSaver.active
        val preferOffline = com.music.spotui.data.preferences.OfflineModePref.isPreferOffline(p.uri)
        // Online and hybrid routes resolve their own downloads off the selection path.
        val dlBySong = if (offline || dataSaver) {
            ordered.associate { s -> s.spotifyTrackId to store.forPlayback(s) }
        } else emptyMap()
        when (val outcome = com.music.spotui.data.offline.LocalPlayPlan.planForToggle(
            ordered = ordered.map { it.spotifyTrackId },
            picked = song.spotifyTrackId,
            offline = offline,
            dataSaver = dataSaver,
            preferOffline = preferOffline,
            isDownloaded = { id -> id.isNotBlank() && dlBySong[id] != null },
        )) {
            com.music.spotui.data.offline.LocalPlayPlan.ToggleOutcome.UnavailableOffline -> {
                android.widget.Toast.makeText(app, app.getString(R.string.offline_track_not_downloaded), android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            is com.music.spotui.data.offline.LocalPlayPlan.ToggleOutcome.OfflineOnly -> {
                val local = outcome.downloadedIds.mapNotNull { dlBySong[it] }
                val pickedTrackId = dlBySong[song.spotifyTrackId]?.playbackKey ?: song.spotifyTrackId
                val at = local.indexOfFirst { it.playbackKey == pickedTrackId }.coerceAtLeast(0)
                com.music.spotui.di.OfflineSwitchController.markAutoOffline()
                com.music.spotui.di.LocalPlayer.play(local.map(store::toLocalTrack), at, shuffle = state.shuffle.value, context = p.name, contextUri = p.uri)
                return
            }
            com.music.spotui.data.offline.LocalPlayPlan.ToggleOutcome.HybridOfflinePreferred -> {
                com.music.spotui.di.OfflineSwitchController.startHybridPlaylist(ordered, song, p.name, p.uri, shuffle = state.shuffle.value)
                return
            }
            com.music.spotui.data.offline.LocalPlayPlan.ToggleOutcome.OnlineStream -> {
                val limited = dataSaver || offline
                if (!limited && com.music.spotui.extensions.Extensions.hasAudioSource()) {
                    val shuffle = state.shuffle.value
                    SongPlayer.playThroughExtensions(song.spotifyTrackId, song, p.name, { playOnSpotify(p, song, sort) }) { isLatest, _ ->
                        com.music.spotui.extensions.ExtensionAudio.playList(ordered, song, p.name, shuffle, p.uri, isLatest)
                    }
                    return
                }
                playOnSpotify(p, song, sort)
            }
        }
    }

    private fun playOnSpotify(p: ContextPageModel, song: SongsModel, sort: TrackOrder) {
        state.updateQueue(p.tracks)
        // B26: keep the list's own name — the player header falls back to it when Spotify's
        // context label comes back blank (it then showed the album's name).
        SongPlayer.registerContextName(p.uri, p.name)
        if (p.type == "liked" || p.type == "liked-artist") SongPlayer.registerLikedSongs(p.tracks.map { it.url })
        // Sorted by the user: Spotify plays the list in that order, not the playlist's. An
        // artist's liked songs are a part of Liked Songs: always given, so only they play.
        val order = if (sort.isCustom && p.type != "liked-artist") null else sort.apply(p.tracks).filter { it.spotifyTrackId.isNotBlank() }.map { "spotify:track:${it.spotifyTrackId}" }
        // Orpheus's shuffle (an option): with shuffle on, every song of the list once, in an order of its own.
        if (com.music.spotui.di.AppShuffle.play(p, song, order)) {
            state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
            return
        }
        if (order != null) state.updateQueue(sort.apply(p.tracks))
        // The audio-source extensions were asked already (or the phone is offline): Spotify plays.
        SongPlayer.playSong(song.url, contextUri = p.uri, order = order, songs = p.tracks, askExtensions = false)
        state.updateSongState(song.coverUri, song.title, song.singer, true, song.id, 0, song.album)
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
fun ContextScreen(navController: NavController, type: String, id: String) {
    val vm: ContextViewModel = viewModel(key = "$type:$id")
    // During composition, so a cached page is there for the very first frame.
    remember(type, id) { vm.load(type, id); true }
    if (type == "downloads") {
        val dlTracksVer = com.music.spotui.data.offline.OfflineStore.tracksVersion
        LaunchedEffect(dlTracksVer) {
            vm.load(type, id)
        }
    }
    val resp by vm.page.collectAsState()
    // The page fades in over its placeholder instead of replacing it in one frame.
    com.music.spotui.ui.components.LoadedFade(resp is Response.Loading, Modifier.fillMaxSize().background(PageBackground)) { loading ->
        Box(modifier = Modifier.fillMaxSize()) {
            // The placeholder fading out stays the placeholder, whatever the response is now.
            if (loading) Loader(SkeletonKind.Header)
            else when (val r = resp) {
                is Response.Error -> com.music.spotui.ui.components.ErrorRetry(
                    stringResource(R.string.page_load_failed),
                    Modifier.align(Alignment.Center),
                ) { vm.reload() }
                is Response.Success -> ContextContent(navController, vm, r.data)
                is Response.Loading -> Loader(SkeletonKind.Header)
            }
        }
    }
}

@OptIn(ExperimentalGlideComposeApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun ContextContent(navController: NavController, vm: ContextViewModel, p: ContextPageModel) {
    val context = LocalContext.current
    val playerVm: com.music.spotui.ui.viewmodel.PlayerViewModel = viewModel()
    val currentSongId = playerVm.currentSongId.value
    val playing = playerVm.currentSongPlayingState.value
    val shuffle = playerVm.shuffleState.value
    val np by SongPlayer.nowPlaying
    val isThisContext = np.contextUri == p.uri ||
        (p.uri.startsWith("spotify:") && (p.type == "liked" || p.type == "liked-artist") && np.contextUri.contains(":collection"))
    val saved by vm.savedUris
    val contextSaved by vm.contextSaved

    var tintTarget by remember { mutableStateOf(Palette.cachedSecond(p.coverUri) ?: tone(0xFF3A3A3A)) }
    LaunchedEffect(p.coverUri) {
        if (p.coverUri.isNotBlank()) Palette().extractSecondColorFromCoverUrl(context, p.coverUri) { tintTarget = it }
    }
    val tint by androidx.compose.animation.animateColorAsState(tintTarget, androidx.compose.animation.core.tween(350), label = "tint")
    var menuSong by remember { mutableStateOf<SongsModel?>(null) }
    // "Find in Liked Songs / in playlist".
    var find by remember { mutableStateOf("") }
    // A song tapped in the found rows puts the keyboard away; the search and the list stay as they are.
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val dismissKeyboard = { keyboard?.hide(); focusManager.clearFocus() }
    // "Sort by" for the list, kept per list (also after leaving it or restarting the app).
    val ctx = LocalContext.current
    var sort by remember(p.uri) { mutableStateOf(TrackOrder.load(ctx, p.uri)) }
    var askRemoveDownloads by remember { mutableStateOf(false) }
    var playlistMenu by remember { mutableStateOf(false) }
    var albumMenu by remember { mutableStateOf(false) }
    var addingSongs by remember { mutableStateOf(false) }
    var leaveAsk by remember { mutableStateOf(false) }
    var showMembers by remember { mutableStateOf(false) }
    // The profile id comes once per session (and is no Compose state): `name` is set just before it,
    // so reading it here redraws the page when the id is there.
    LaunchedEffect(Unit) { com.music.spotui.data.api.ProfileCache.ensure(context) }
    val ownPlaylist = com.music.spotui.data.api.ProfileCache.let { cache ->
        cache.name
        cache.id?.let { id -> p.ownerUri == "spotify:user:$id" } == true
    }
    // A11: confirmations (and their Undo) float above the list, not inside a menu that closes.
    val snackbar = remember { androidx.compose.material3.SnackbarHostState() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    // A11: the row goes at once, then the removal is written to Spotify. The snackbar keeps
    // the mistake reversible: Undo adds the track back and the page is read again.
    fun removeFromThisPlaylist(song: SongsModel) {
        val playlistId = p.uri.substringAfterLast(':')
        vm.dropTrack(song)
        com.music.spotui.data.api.SpotifySync.removeRowFromPlaylist(context, playlistId, song.spotifyTrackId, song.rowUid) { ok ->
            if (!ok) {
                vm.reload()
                android.widget.Toast.makeText(context, context.getString(R.string.playlist_change_refused), android.widget.Toast.LENGTH_SHORT).show()
            } else scope.launch {
                val chosen = snackbar.showSnackbar(
                    message = context.getString(R.string.removed_from, p.name),
                    actionLabel = context.getString(R.string.undo),
                    withDismissAction = false,
                    // Long: the write has just gone through, the mistake deserves time to be undone.
                    duration = androidx.compose.material3.SnackbarDuration.Long,
                )
                if (chosen == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    com.music.spotui.data.api.SpotifySync.addTrackToPlaylist(context, playlistId, song.spotifyTrackId) { back ->
                        if (back) vm.reload()
                        else android.widget.Toast.makeText(context, context.getString(R.string.playlist_change_refused), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    if (leaveAsk) androidx.compose.material3.AlertDialog(
        onDismissRequest = { leaveAsk = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.playlist_leave), color = AppText) },
        text = { Text(stringResource(R.string.playlist_leave_confirm, p.name), color = AppMuted) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                leaveAsk = false
                // As from the playlist menu: the page closes now; a refusal says so and the library is read again.
                com.music.spotui.data.api.LibraryEdits.run(context, null,
                    write = { MyspotiRuntime.api.playlists.leave(p.uri) },
                    onDone = { ok -> if (ok) com.music.spotui.data.api.LibraryEdits.reloadSoon() })
                navController.navigateUp()
            }) { Text(stringResource(R.string.playlist_leave_button), color = AppDestructive) }
        },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { leaveAsk = false }) { Text(stringResource(R.string.cancel), color = AppText) } },
    )
    if (addingSongs) com.music.spotui.ui.components.AddSongsScreen(p) { added -> addingSongs = false; if (added) vm.reload() }
    if (showMembers) MembersSheet(
        members = vm.members.value,
        navController = navController,
        ownPlaylist = ownPlaylist,
        me = com.music.spotui.data.api.ProfileCache.id,
        canLeave = p.canLeave,
        onChange = { m, collaborator ->
            vm.changeMember(p, m, collaborator) { ok ->
                if (!ok) android.widget.Toast.makeText(context, R.string.playlist_change_refused, android.widget.Toast.LENGTH_SHORT).show()
            }
        },
        onLeave = { showMembers = false; leaveAsk = true },
    ) { showMembers = false }
    if (albumMenu) com.music.spotui.ui.components.AlbumOptionsSheet(p.uri, p.name, known = p) { albumMenu = false }
    if (playlistMenu) com.music.spotui.ui.components.PlaylistOptionsSheet(
        page = p,
        onAddSongs = if (p.type == "playlist" && vm.editableContext.value && !p.isBlend) ({ addingSongs = true }) else null,
        onDismiss = { playlistMenu = false },
        onChanged = { vm.reload() },
        onEdited = { name, description -> vm.showDetails(name, description) },
        onDeleted = { navController.navigateUp() },
        onProfile = { navController.navigate(com.music.spotui.ui.navigation.profileRoute(it, p.ownerName)) },
    )
    val removeDownloadsScope = androidx.compose.runtime.rememberCoroutineScope()
    if (askRemoveDownloads) androidx.compose.material3.AlertDialog(
        onDismissRequest = { askRemoveDownloads = false },
        containerColor = tone(0xFF282828),
        title = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_title), color = AppText) },
        text = { Text(stringResource(R.string.playlist_entity_remove_download_dialog_description), color = AppMuted) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = {
                askRemoveDownloads = false
                if (!p.complete && (p.metaLine.contains("обновляем список", ignoreCase = true) || p.metaLine.contains("только скачанные", ignoreCase = true))) {
                    android.widget.Toast.makeText(context, "Подождите обновления списка", android.widget.Toast.LENGTH_SHORT).show()
                    return@TextButton
                }
                removeDownloadsScope.launch {
                    val outcome = com.music.spotui.data.offline.OfflineCollections.removePageVerified(
                        p.uri,
                        p.tracks.map { com.music.spotui.data.offline.downloadKeyOf(it) }.filter { it.isNotBlank() },
                    )
                    val msg = if (outcome.deletedCount == 0 && outcome.keptCount == 0 && outcome.failedCount == 0) {
                        context.getString(R.string.toast_undownload_none)
                    } else {
                        buildString {
                            append("Удалено: ${outcome.deletedCount}")
                            if (outcome.keptCount > 0) {
                                append(" · Оставлено: ${outcome.keptCount}")
                                val why = outcome.keptReasons.take(2).joinToString(", ")
                                if (why.isNotBlank()) append(" ($why)")
                            }
                            if (outcome.failedCount > 0) append(" · Ошибок удаления: ${outcome.failedCount}")
                        }
                    }
                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                }
            }) { Text(stringResource(R.string.playlist_entity_remove_download_dialog_positive_button), color = SpotifyGreen) }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(onClick = { askRemoveDownloads = false }) {
                Text(stringResource(R.string.add_to_playlist_button_cancel), color = AppText)
            }
        },
    )
    menuSong?.let { sel ->
        val inPlaylist = p.type == "playlist"
        val canRemove = inPlaylist && vm.editableContext.value
        com.music.spotui.ui.components.SongOptionsSheet(
            song = sel,
            navController = navController,
            context = context,
            onDismiss = { menuSong = null },
            // The removal entry only exists on a playlist page the user may change: nowhere else
            // is there a list to take the track out of.
            onRemoveFromPlaylist = if (canRemove) ({ removeFromThisPlaylist(sel) }) else null,
            currentPlaylistId = if (inPlaylist) p.uri.substringAfterLast(':') else null,
        )
    }

    // Liked Songs: a track unliked anywhere leaves the list right away. Derived state:
    // recomputed when the page, the search, the sort or a like changes, while a recomposition
    // of the screen with nothing new in them re-sorts nothing (a 900-track list is real work).
    val findable = p.type == "liked" || p.type == "playlist" || p.type == "downloads"
    val all by remember(p) {
        derivedStateOf {
            if (p.type == "liked" || p.type == "liked-artist") {
                p.tracks.filter { s ->
                    if (s.url.startsWith("ytmusic:track:")) SongPlayer.library[s.url] != false
                    else SongPlayer.library["spotify:track:${s.spotifyTrackId}"] != false
                }
            } else p.tracks
        }
    }
    // An own playlist in its own order: its songs can be moved by hand, a handle on each while
    // "Move" is on (asked on Discord).
    var moving by remember(p.uri) { mutableStateOf(false) }
    val canMove = remember(p, vm.editableContext.value, sort, find) {
        PlaylistReorder.allowed(p.type, vm.editableContext.value, p.isBlend, sort.isCustom, p.complete, find, p.tracks.map { it.rowUid })
    }
    val reordering = moving && canMove
    // Unique and stable for a given list: a playlist can hold the same song twice (the id alone
    // is not unique) and the index changes at every sort (which would lose every item). Made with
    // the rows in one derived state: the list re-reads its rows outside composition (a like, a
    // search letter), and keys remembered apart from them could be one list behind (a crash).
    // Rows that move are keyed by their own id, which goes with them wherever they are put.
    val shown by remember(p, find, sort, reordering) {
        derivedStateOf {
            val found = if (findable) all.filter { com.music.spotui.ui.components.matchesFind(find, it.title, it.singer, it.album) } else all
            com.music.spotui.ui.components.withRowKeys(if (findable) sort.apply(found) else found) { if (reordering) PlaylistReorder.key(it) else it.id.toString() }
        }
    }
    val rows = shown.first

    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val drag = rememberPlaylistDrag(listState)
    drag.rows = rows
    drag.onDrop = { move ->
        vm.moveRow(move) { ok ->
            if (!ok) android.widget.Toast.makeText(context, context.getString(R.string.playlist_change_refused), android.widget.Toast.LENGTH_SHORT).show()
        }
    }
    // The page has the new order (or had it put back): its own rows are shown again.
    LaunchedEffect(p, reordering) { drag.settle() }
    val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    val refreshing by vm.refreshing
    // Search opens strictly via the 🔍 button (no overscroll auto-reveal).
    val hasExtras = (findable && all.isNotEmpty()) || p.isBlend
    var extrasShown by remember(p.uri) { mutableStateOf(false) }
    // The search typed now, not the one when the page opened (always empty): read stale, the field
    // folded away under the user's fingers while typing, keyboard open (reported freezes and crashes).
    val findNow by androidx.compose.runtime.rememberUpdatedState(find)
    LaunchedEffect(p.uri, listState) {
        androidx.compose.runtime.snapshotFlow { listState.firstVisibleItemIndex }.collect { first ->
            if (first > 3 && findNow.isBlank()) extrasShown = false
        }
    }
    Box(Modifier.fillMaxSize()) {
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = { vm.refresh() },
        state = pullState,
        modifier = Modifier.fillMaxSize(),
        // Below the status bar: the page's header runs under it.
        indicator = {
            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                state = pullState, isRefreshing = refreshing,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding(),
                containerColor = tone(0xFF282828), color = SpotifyGreen,
            )
        },
    ) {
    val tracksVersion = com.music.spotui.data.offline.OfflineStore.tracksVersion
    val statusVersion = com.music.spotui.data.offline.OfflineStore.statusVersion
    val uniqueDownloadable = remember(p.uri, p.tracks) {
        com.music.spotui.ui.components.ContextHeaderState.uniqueDownloadableTracks(p.tracks)
    }
    val listKept = com.music.spotui.data.offline.OfflineCollections.isDownloaded(p.uri)
    LaunchedEffect(p.uri, uniqueDownloadable, p.complete) {
        withContext(Dispatchers.IO) {
            com.music.spotui.data.offline.OfflineCollections.registerContextComposition(
                uri = p.uri,
                tracks = p.tracks,
                completeSnapshot = p.complete,
            )
        }
    }
    LaunchedEffect(listKept, p.uri, p.complete, p.tracks.size) {
        if (listKept && p.complete) com.music.spotui.data.offline.OfflineCollections.sync(p)
    }
    var downloadAggregation by remember(p.uri) {
        mutableStateOf(
            com.music.spotui.ui.components.ContextHeaderState.Companion.DownloadAggregation(
                downloadKeys = uniqueDownloadable.map { com.music.spotui.data.offline.downloadKeyOf(it) },
                totalDownloadable = uniqueDownloadable.size,
            ),
        )
    }
    var downloadedTrackKeys by remember(p.uri) { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(p.uri, uniqueDownloadable, tracksVersion, statusVersion, listKept) {
        val targetUri = p.uri
        val snapshotSongs = uniqueDownloadable
        val (computed, resolvedKeys) = withContext(Dispatchers.IO) {
            val keys = ArrayList<String>(snapshotSongs.size)
            val downloadedSet = HashSet<String>(snapshotSongs.size)
            var downloaded = 0
            var unavailable = 0
            var busy = false
            for (song in snapshotSongs) {
                val key = com.music.spotui.data.offline.downloadKeyOf(song)
                val canonicalKey = com.music.spotui.data.offline.OfflineStore.canonicalTrackKey(key)
                keys += key
                val exact = com.music.spotui.data.offline.OfflineStore.lookupDownloaded(song, verifyReadable = true)?.track
                val status = com.music.spotui.data.offline.OfflineStore.status[canonicalKey]
                    ?: com.music.spotui.data.offline.OfflineStore.status[key]
                if (exact != null) {
                    downloaded++
                    downloadedSet += canonicalKey
                    downloadedSet += key
                } else if (status == com.music.spotui.data.offline.OfflineStatus.Unavailable) {
                    unavailable++
                }
                if (!busy && (status == com.music.spotui.data.offline.OfflineStatus.Queued || status is com.music.spotui.data.offline.OfflineStatus.Downloading)) {
                    busy = true
                }
            }
            com.music.spotui.ui.components.ContextHeaderState.Companion.DownloadAggregation(
                downloadKeys = keys,
                downloadedCount = downloaded,
                unavailableCount = unavailable,
                totalDownloadable = keys.size,
                downloadBusy = busy,
            ) to downloadedSet
        }
        if (p.uri == targetUri) {
            downloadAggregation = computed
            downloadedTrackKeys = resolvedKeys
        }
    }

    // While a song is moved: the rows in the order under the finger. Read here, out of the list's
    // content, so the covers can be warmed for exactly the rows it will show.
    val (listed, keys) = drag.order?.takeIf { reordering }?.let { o -> o to o.map(PlaylistReorder::key) } ?: shown
    val onlineAvailable = com.music.spotui.data.offline.NetworkMonitor.online.value && !com.music.spotui.data.DataSaver.active
    WarmContextCovers(list = listState, listed = listed, keys = keys, contextCoverUri = p.coverUri)

    val outageBatch by com.music.spotui.data.offline.OfflineDownloader.outageBatch.collectAsState()
    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
        item {
            val activeOutage = outageBatch
            if (activeOutage != null && activeOutage.count > 0) {
                val liveStrict = runCatching {
                    com.music.spotui.data.preferences.getFlacFallbackMode(context) == com.music.spotui.data.preferences.FlacFallbackMode.SKIP_STRICT
                }.getOrDefault(activeOutage.strictMode)
                FlacOutageBatchBanner(
                    batch = activeOutage,
                    strictMode = liveStrict,
                    modifier = Modifier.statusBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            val appMode = com.music.spotui.data.preferences.AppModePref.mode
            val isHubMode = appMode == com.music.spotui.data.preferences.AppMode.HUB
            val headerState = com.music.spotui.ui.components.ContextHeaderState.build(
                page = p,
                appMode = appMode,
                visibleTrackCount = all.size,
                editableContext = vm.editableContext.value,
                ownPlaylist = ownPlaylist,
                isSaved = SongPlayer.library[p.uri] ?: contextSaved,
                preferOffline = com.music.spotui.data.preferences.OfflineModePref.isPreferOffline(p.uri),
                onlineAvailable = com.music.spotui.data.offline.NetworkMonitor.online.value && !com.music.spotui.data.DataSaver.active,
                playingThisContext = isThisContext && playing,
                searchActive = extrasShown,
                canMove = canMove,
                moving = moving,
                shuffleActive = shuffle,
                smartShuffleActive = SmartShuffle.on.value == p.uri,
                sort = sort,
                members = vm.members.value,
                listKeptOffline = listKept,
                tint = tint,
                uniqueDownloadable = uniqueDownloadable,
                precomputedAggregation = downloadAggregation,
            )
            val headerActions = com.music.spotui.ui.components.ContextHeaderActions(
                onBack = { navController.navigateUp() },
                onToggleOffline = { nextOffline ->
                    com.music.spotui.di.Haptics.click()
                    com.music.spotui.data.preferences.OfflineModePref.setPreferOffline(p.uri, nextOffline)
                    com.music.spotui.di.OfflineSwitchController.onPlaylistModeToggled(p.uri, p.name, sort.apply(p.tracks), nextOffline)
                },
                onPlayPause = {
                    when {
                        isThisContext && playing -> SongPlayer.pause()
                        isThisContext -> SongPlayer.play()
                        !isHubMode && SmartShuffle.on.value == p.uri && p.tracks.isNotEmpty() -> vm.playSmart(p, null)
                        p.tracks.isNotEmpty() -> {
                            val first = if (!isHubMode && shuffle) p.tracks.random() else sort.apply(p.tracks).first()
                            vm.play(p, first, sort)
                        }
                    }
                },
                onDownloadClick = {
                    if (!p.complete && (p.metaLine.contains("обновляем список", ignoreCase = true) || p.metaLine.contains("только скачанные", ignoreCase = true))) {
                        android.widget.Toast.makeText(context, "Подождите обновления списка", android.widget.Toast.LENGTH_SHORT).show()
                        return@ContextHeaderActions
                    }
                    if (headerState.downloadBusy) {
                        com.music.spotui.data.offline.OfflineDownloader.cancelMany(headerState.downloadKeys)
                        android.widget.Toast.makeText(context, context.getString(R.string.download_cancelled), android.widget.Toast.LENGTH_SHORT).show()
                    } else {
                        com.music.spotui.ui.components.DownloadAsk.start(context) { q ->
                            com.music.spotui.di.Haptics.confirm()
                            com.music.spotui.data.offline.OfflineCollections.download(p, q)
                            android.widget.Toast.makeText(context, context.getString(R.string.download_notification_downloading), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onDeleteDownloadsClick = { askRemoveDownloads = true },
                onSearchClick = { extrasShown = !extrasShown },
                onAddSongsClick = { addingSongs = true },
                onSaveClick = { vm.toggleContextSaved(p) },
                onMoreClick = { if (p.type == "playlist") playlistMenu = true else albumMenu = true },
                onShuffleClick = {
                    val smart = SmartShuffle.on.value == p.uri
                    when {
                        smart -> { SmartShuffle.on.value = null; playerVm.updateShuffleState(false) }
                        p.type == "downloads" && p.tracks.isNotEmpty() -> {
                            val shuffled = p.tracks.shuffled()
                            val store = com.music.spotui.data.offline.OfflineStore
                            val localTracks = shuffled.mapNotNull { s -> store.lookupDownloaded(s, verifyReadable = true)?.track?.let(store::toLocalTrack) }
                            if (localTracks.isNotEmpty()) {
                                com.music.spotui.di.OfflineSwitchController.clearHybridState()
                                SongPlayer.registerContextName(p.uri, p.name)
                                com.music.spotui.di.LocalPlayer.play(localTracks, 0, context = p.name, contextUri = p.uri)
                            }
                        }
                        shuffle && (p.type == "playlist" || p.type == "liked") -> {
                            SmartShuffle.on.value = p.uri
                            android.widget.Toast.makeText(context, context.getString(R.string.smart_shuffle_on), android.widget.Toast.LENGTH_SHORT).show()
                            if (isThisContext) vm.playSmart(p, p.tracks.firstOrNull { it.id == currentSongId })
                        }
                        else -> playerVm.updateShuffleState(!shuffle)
                    }
                },
                onSortChange = { sort = it; TrackOrder.save(ctx, p.uri, it) },
                onToggleMove = { moving = !moving },
                onMembersClick = { showMembers = true },
                onOwnerClick = {
                    if (p.ownerUri.startsWith("spotify:artist:")) {
                        navController.navigate(artistRoute(p.ownerName.substringBefore(",").trim(), p.ownerUri.substringAfterLast(":")))
                    } else if (p.ownerUri.startsWith("spotify:user:")) {
                        navController.navigate(com.music.spotui.ui.navigation.profileRoute(p.ownerUri.substringAfterLast(":"), p.ownerName))
                    }
                },
            )
            com.music.spotui.ui.components.ContextHeader(state = headerState, actions = headerActions)
        }
        // Liked Songs: a track unliked anywhere leaves the list right away.
        // A Blend: its taste-match card and its members, as on the official Blend page.
        if (vm.collabLocked.value && !vm.editableContext.value) item(key = "collab-locked") {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp)).background(AppText.copy(alpha = 0.06f)).padding(12.dp),
            ) {
                Icon(Icons.Outlined.Group, contentDescription = null, tint = AppMuted, modifier = Modifier.size(20.dp))
                Text(stringResource(R.string.playlist_collab_locked, p.ownerName.ifBlank { stringResource(R.string.playlist_collab_owner) }),
                    color = AppMuted, fontSize = 13.sp, modifier = Modifier.padding(start = 10.dp))
            }
        }
        if (p.isBlend) item(key = "blend") {
            androidx.compose.animation.AnimatedVisibility(extrasShown, enter = UnfoldIn, exit = FoldOut) {
                com.music.spotui.ui.components.BlendPanel(p.uri)
            }
        }
        if (findable && all.isNotEmpty()) item(key = "find") {
            androidx.compose.animation.AnimatedVisibility(extrasShown || find.isNotBlank(), enter = UnfoldIn, exit = FoldOut) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 8.dp)) {
                com.music.spotui.ui.components.FindInListField(
                    find, { find = it },
                    stringResource(if (p.type == "liked") R.string.find_in_context_edit_text_liked_songs_hint else R.string.find_in_context_edit_text_playlist_hint),
                    Modifier.weight(1f),
                )
            }
            }
        }
        if (shown.first.isEmpty() && find.isNotBlank()) item(key = "find-empty") {
            com.music.spotui.ui.components.FindInListEmpty(stringResource(R.string.assisted_curation_search_empty_view_no_result_title, find.trim()))
        }
        if (reordering) item(key = "reorder-hint") {
            Text(stringResource(R.string.playlist_reorder_hint), color = AppMuted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
        }
        // While a song is moved: the rows in the order under the finger (read above the list).
        itemsIndexed(listed, key = { i, _ -> keys[i] }) { _, song ->
            val dlKey = com.music.spotui.data.offline.downloadKeyOf(song)
            val canonDlKey = com.music.spotui.data.offline.OfflineStore.canonicalTrackKey(dlKey)
            val isRowDownloaded = canonDlKey.isNotBlank() && canonDlKey in downloadedTrackKeys
            val dimOffline = !onlineAvailable && dlKey.isNotBlank() && !isRowDownloaded
            val isYtmRow = song.url.startsWith("ytmusic:track:")
            val rowService = if (isYtmRow) com.music.spotui.data.repository.ServiceSource.YTM else com.music.spotui.data.repository.ServiceSource.SPOTIFY
            val rowTrackId = if (isYtmRow) song.url.removePrefix("ytmusic:track:").substringBefore('|') else song.spotifyTrackId
            val rowSaved: Boolean? = when {
                p.type == "liked" || p.type == "liked-artist" -> {
                    if (isYtmRow) SongPlayer.library[song.url] != false
                    else SongPlayer.library["spotify:track:${song.spotifyTrackId}"] != false
                }
                isYtmRow -> SongPlayer.library[song.url]
                else -> {
                    val spUri = "spotify:track:${song.spotifyTrackId}"
                    when {
                        SongPlayer.library.containsKey(spUri) -> SongPlayer.library[spUri]
                        spUri in saved -> true
                        else -> null
                    }
                }
            }
            com.music.spotui.ui.components.SwipeToQueue(song, if (reordering) movableRow(drag, song, tone(0xFF2A2A2A)) else animatedRow()) { TrackRow(
                song = song,
                showCover = true,
                fallbackCoverUri = p.coverUri,
                isCurrent = song.id == currentSongId,
                saved = rowSaved,
                showLikeButton = rowTrackId.isNotBlank(),
                offline = if (isRowDownloaded) com.music.spotui.data.offline.OfflineStatus.Done else dlKey.takeIf { it.isNotBlank() }?.let { com.music.spotui.data.offline.OfflineStore.status[it] },
                addedBy = vm.adders.value.let { a -> a["row:" + song.rowUid] ?: a["song:" + song.spotifyTrackId] },
                onClick = { dismissKeyboard(); if (SmartShuffle.on.value == p.uri) vm.playSmart(p, song) else vm.play(p, song, sort) },
                onMore = { menuSong = song },
                onToggleLike = {
                    val targetLiked = !(rowSaved ?: false)
                    com.music.spotui.data.repository.DualCatalogService.toggleSingleLike(
                        service = rowService,
                        id = rowTrackId,
                        title = song.title,
                        artist = song.singer,
                        durationMs = song.durationMs.toLong(),
                        liked = targetLiked,
                    )
                },
                doubleLikeRequestProvider = {
                    rowTrackId.takeIf { it.isNotBlank() }?.let { tid ->
                        com.music.spotui.data.repository.DoubleLikeRequest(
                            service = rowService,
                            trackId = tid,
                            title = song.title,
                            artist = song.singer,
                            album = song.album,
                            durationMs = song.durationMs.toLong(),
                            currentlyLiked = rowSaved ?: false,
                        )
                    }
                },
                handle = if (reordering) drag.handle(song.rowUid) else null,
                dimOffline = dimOffline,
            ) }
        }
        // "Recommended songs", as under an own playlist in the official apps (an empty one too).
        if (p.type == "playlist" && vm.editableContext.value && find.isBlank() && !p.isBlend) recommendedItems(vm, p, ctx, currentSongId)
        // Phone files added to this Spotify playlist on this phone (Spotify can't hold them).
        if (p.type == "playlist") {
            val playlistId = p.uri.substringAfterLast(":")
            val additions = com.music.spotui.data.local.LocalPlaylists.additions[playlistId].orEmpty()
            if (additions.isNotEmpty()) {
                item {
                    Text(stringResource(R.string.local_added_section), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(16.dp, 20.dp, 16.dp, 4.dp))
                }
                localItems(additions, p.name) { com.music.spotui.data.local.LocalPlaylists.removeFromSpotify(playlistId, it.key) }
            }
        }
        // An album: Spotify's "More like this", albums close to its first song.
        if (p.type == "album") item(key = "similar") { SimilarAlbums(navController, p.tracks.firstOrNull()?.spotifyTrackId.orEmpty(), p.uri) }
        item { Spacer(Modifier.height(com.music.spotui.ui.components.bottomBarsSpace())) }
    }
    }
    com.music.spotui.ui.components.FastScrollbar(listState, Modifier.align(Alignment.CenterEnd))
    // Status-bar backdrop scrim: fades in as soon as the list begins to scroll so the large
    // header title never collides with the system clock or status-bar icons before the collapsed
    // top bar takes over.
    val statusScrimAlpha = remember(listState) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f else {
                val h = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: return@derivedStateOf 0f
                if (listState.firstVisibleItemScrollOffset <= 0) 0f
                else (listState.firstVisibleItemScrollOffset / (h * 0.12f).coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
        }
    }
    val statusScrimShown by remember(listState) { derivedStateOf { statusScrimAlpha.value > 0f } }
    if (statusScrimShown) {
        val scrimTop = headerTint(tint, 0.55f)
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .graphicsLayer { alpha = statusScrimAlpha.value }
                .background(
                    Brush.verticalGradient(
                        listOf(scrimTop, scrimTop.copy(alpha = 0.88f)),
                    ),
                ),
        )
    }
    // As in the official app: once the header has mostly scrolled away, a bar in the page's colour
    // fades in at the top with the back arrow and the name; the list no longer runs bare under the
    // status bar. Its opacity follows the scroll in the draw phase (no recomposition per frame).
    val barAlpha = remember(listState) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f else {
                val h = listState.layoutInfo.visibleItemsInfo.firstOrNull()?.size?.toFloat() ?: return@derivedStateOf 0f
                ((listState.firstVisibleItemScrollOffset - h * 0.10f) / (h * 0.16f).coerceAtLeast(1f)).coerceIn(0f, 1f)
            }
        }
    }
    val barShown by remember(listState) { derivedStateOf { barAlpha.value > 0f } }
    if (barShown) Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .graphicsLayer { alpha = barAlpha.value }
            .background(headerTint(tint, 0.45f))
            .statusBarsPadding()
            .height(56.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp).wideClickable(horizontal = 8.dp, vertical = 8.dp) { navController.navigateUp() }.size(40.dp),
        ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.accessibility_navigate_back), tint = AppText)
        }
        // Centred, as on the artist page.
        Text(p.name, color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f).padding(end = 56.dp).titleMarquee(iterations = 3))
    }
    // Opened from a collaborative-playlist invitation (…?pt=): the playlist is joined from here.
    val invite by com.music.spotui.data.api.InviteLinks.pending.collectAsState()
    var joining by remember { mutableStateOf(false) }
    val offered = invite?.takeIf { p.type == "playlist" && it.uri == p.uri && !vm.editableContext.value }
    if (offered != null) Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .padding(start = 16.dp, end = 16.dp, bottom = com.music.spotui.ui.components.bottomBarsSpace())
            .clip(RoundedCornerShape(12.dp))
            .background(tone(0xFF282828))
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Text(stringResource(R.string.playlist_invite_banner), color = AppText, fontSize = 14.sp, modifier = Modifier.weight(1f).padding(end = 12.dp))
        androidx.compose.material3.Button(
            enabled = !joining,
            colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = Color.Black),
            onClick = {
                joining = true
                com.music.spotui.data.api.InviteLinks.join(context, offered, p) { ok ->
                    joining = false
                    if (ok) {
                        vm.editableContext.value = true
                        vm.contextSaved.value = true
                        SongPlayer.library[p.uri] = true
                        vm.reload()
                        android.widget.Toast.makeText(context, context.getString(R.string.playlist_invite_joined), android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            },
        ) { Text(stringResource(R.string.playlist_invite_join), fontWeight = FontWeight.Bold) }
    }
    androidx.compose.material3.SnackbarHost(
        hostState = snackbar,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = com.music.spotui.ui.components.bottomBarsSpace()),
    ) { data ->
        androidx.compose.material3.Snackbar(
            snackbarData = data,
            containerColor = tone(0xFF282828),
            contentColor = AppText,
            actionContentColor = SpotifyGreen,
        )
    }
    }
}

private val UnfoldIn = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(280, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220, delayMillis = 60))
private val FoldOut = androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(220)) +
    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120))

/**
 * The pull that unfolds a page's folded parts (search, Blend line). It sits between the list and
 * the pull-to-refresh: a drag past the top goes here first, and the whole gesture is kept from
 * the refresh, so unfolding never also reloads the page.
 */
private class ExtrasReveal : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
    var enabled = false
    var onReveal: () -> Unit = {}
    /** This drag unfolded them: the rest of it is not a refresh pull. */
    private var swallowing = false

    override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset,
                              source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
        if (source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput || available.y <= 0f) return androidx.compose.ui.geometry.Offset.Zero
        if (enabled && !swallowing) { swallowing = true; onReveal() }
        return if (swallowing) available else androidx.compose.ui.geometry.Offset.Zero
    }

    override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
        if (!swallowing) return androidx.compose.ui.unit.Velocity.Zero
        swallowing = false
        return available
    }
}

private const val RECS_COUNT = 10

/** The suggestions under an own playlist: tap to listen, "+" to add, "Refresh" for others. */
private fun androidx.compose.foundation.lazy.LazyListScope.recommendedItems(vm: ContextViewModel, p: ContextPageModel, context: android.content.Context, currentSongId: Int) {
    item(key = "recs-title") {
        LaunchedEffect(p.uri) { vm.loadRecs(p) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(16.dp, 28.dp, 8.dp, 4.dp)) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.recommended_songs), color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(if (p.tracks.isEmpty()) R.string.recommended_songs_from_name else R.string.recommended_songs_from_songs),
                    color = AppMuted, fontSize = 13.sp)
            }
            androidx.compose.material3.TextButton(onClick = { vm.loadRecs(p, refresh = true) }) {
                Text(stringResource(R.string.recommended_songs_refresh), color = AppText, fontWeight = FontWeight.Bold)
            }
        }
    }
    val recs = vm.recs.value
    if (recs == null) item(key = "recs-loading") { com.music.spotui.ui.components.SkeletonList(count = 3) }
    else items(recs, key = { "rec-" + it.spotifyTrackId }) { song ->
        RecommendedRow(
            song,
            isCurrent = song.id == currentSongId,
            onPlay = { SongPlayer.playSong(song.url, context, songs = listOf(song)) },
            onAdd = {
                vm.takeRec(p, song)
                com.music.spotui.data.api.SpotifySync.addTrackToPlaylist(context, p.uri.substringAfterLast(':'), song.spotifyTrackId) { ok ->
                    if (ok) vm.reload()
                    else android.widget.Toast.makeText(context, context.getString(R.string.playlist_change_refused), android.widget.Toast.LENGTH_SHORT).show()
                }
            },
            modifier = Modifier.animateItem(),
        )
    }
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun RecommendedRow(song: SongsModel, isCurrent: Boolean, onPlay: () -> Unit, onAdd: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.fillMaxWidth().clickable(onClick = onPlay).padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
    ) {
        GlideImage(model = song.coverUri, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.size(48.dp).clip(RoundedCornerShape(4.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            // The song playing is green, as in the playlist above.
            Text(song.title, color = if (isCurrent) SpotifyGreen else AppText, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.singer, color = AppMuted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.material3.IconButton(onClick = onAdd) {
            Icon(androidx.compose.material.icons.Icons.Outlined.AddCircleOutline, contentDescription = stringResource(R.string.recommended_songs_add), tint = AppText)
        }
    }
}

/** The people of a collaborative playlist: owner first, then collaborators; a tap opens a profile. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun MembersSheet(
    members: List<app.myspoti.api.PlaylistMember>,
    navController: NavController,
    ownPlaylist: Boolean,
    me: String?,
    canLeave: Boolean,
    /** Owner: [collaborator] true/false changes the member's level, null removes the member. */
    onChange: (app.myspoti.api.PlaylistMember, Boolean?) -> Unit,
    onLeave: () -> Unit,
    onDismiss: () -> Unit,
) {
    com.music.spotui.ui.components.LookSheet(onDismissRequest = onDismiss, containerColor = tone(0xFF282828)) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(stringResource(R.string.playlist_members_title), color = AppText, fontSize = 18.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(20.dp, 0.dp, 20.dp, 12.dp))
            members.forEach { m ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().clickable {
                        onDismiss(); navController.navigate(com.music.spotui.ui.navigation.profileRoute(m.username, m.name))
                    }.padding(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    com.music.spotui.ui.components.ProfileAvatar(m.imageUrl, m.name, 44.dp)
                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                        Text(m.name, color = AppText, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(when {
                            m.isOwner -> R.string.playlist_member_owner
                            m.isCollaborator -> R.string.playlist_member_collab
                            else -> R.string.playlist_member_listener
                        }), color = AppMuted, fontSize = 13.sp)
                    }
                    // As the Web Player's "Shared with": the owner's menu per member, "Leave playlist" on a guest's own row.
                    val ownRow = canLeave && me != null && m.username == me
                    if (!m.isOwner && (ownPlaylist || ownRow)) {
                        var open by remember { mutableStateOf(false) }
                        Box {
                            Icon(Icons.Default.MoreVert, contentDescription = null, tint = AppText,
                                modifier = Modifier.size(40.dp).clip(CircleShape).clickable { open = true }.padding(8.dp))
                            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = tone(0xFF282828)) {
                                @Composable fun item(label: Int, action: () -> Unit) = androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(label), color = AppText) },
                                    onClick = { open = false; action() })
                                if (ownPlaylist) {
                                    if (m.isCollaborator) item(R.string.playlist_member_remove_collab) { onChange(m, false) }
                                    else item(R.string.playlist_member_make_collab) { onChange(m, true) }
                                    item(R.string.playlist_member_remove) { onChange(m, null) }
                                } else item(R.string.playlist_leave) { onLeave() }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** How long a greyed track is given to start before the app says why it did not. */
private const val UNAVAILABLE_CHECK_MS = 4_000L

internal fun resolveTrackRowCoverUri(
    songCoverUri: String,
    songUrl: String,
    contextCoverUri: String,
    minPx: Int = 600,
): String {
    val raw = songCoverUri.trim().ifBlank { contextCoverUri.trim() }
    val spotifyResolved = com.music.spotui.ui.components.spotifyImageUrl(raw).orEmpty()
    return app.myspoti.api.resolveYtmCoverUri(spotifyResolved, songUrl, minPx = minPx)
}

@OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun TrackRow(
    song: SongsModel,
    showCover: Boolean,
    fallbackCoverUri: String = "",
    isCurrent: Boolean,
    saved: Boolean?,
    showLikeButton: Boolean,
    offline: com.music.spotui.data.offline.OfflineStatus?,
    onClick: () -> Unit,
    onMore: () -> Unit,
    /** Short tap on ♥: native-service like/unlike; hold: Double Like. */
    onToggleLike: () -> Unit = {},
    doubleLikeRequestProvider: () -> com.music.spotui.data.repository.DoubleLikeRequest? = { null },
    addedBy: app.myspoti.api.PlaylistMember? = null,
    /** The song can be moved: a drag on this handle carries it. */
    handle: Modifier? = null,
    dimOffline: Boolean = false,
) {
    // A greyed row is still tried (see the click): the tap is followed by a check, not a refusal.
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val appContext = androidx.compose.ui.platform.LocalContext.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
        modifier = Modifier
            .fillMaxWidth()
            // A song marked "Not interested" or unavailable offline is dimmed cleanly.
            .then(if (song.playable && !com.music.spotui.data.preferences.HiddenSongs.isHidden(song.spotifyTrackId) && !dimOffline) Modifier else Modifier.alpha(0.4f))
            .clickable {
                onClick()
                // Spotify's playability flag is per market and can be wrong (testers heard greyed
                // "region" tracks play in the official app), so a greyed row is still tried. If the
                // player has not moved to it a few seconds later, the reason is said — a tap that
                // appears to do nothing is what makes the app look broken.
                if (!song.playable) scope.launch {
                    kotlinx.coroutines.delay(UNAVAILABLE_CHECK_MS)
                    val playing = SongPlayer.nowPlaying.value.uri
                    if (song.spotifyTrackId.isNotBlank() && !playing.endsWith(song.spotifyTrackId)) {
                        android.widget.Toast.makeText(
                            appContext,
                            app.myspoti.engine.R.string.track_unavailable_region,
                            android.widget.Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        if (showCover) {
            val rowCoverSizePx = with(androidx.compose.ui.platform.LocalDensity.current) { TRACK_ROW_COVER_SIZE.roundToPx() }
            val rowCoverUrl = resolveTrackRowCoverUri(
                song.coverUri,
                song.url,
                fallbackCoverUri,
                minPx = com.music.spotui.ui.components.COVER_TILE_MIN_PX,
            )
            val online by com.music.spotui.data.offline.NetworkMonitor.online
            val saverActive = com.music.spotui.data.DataSaver.active
            val retryPolicy = androidx.compose.runtime.remember { com.music.spotui.ui.components.CoverRetryPolicy(maxAutoRetries = 1) }
            var retryNonce by androidx.compose.runtime.remember(song.id, rowCoverUrl) { androidx.compose.runtime.mutableIntStateOf(0) }
            var pendingRetry by androidx.compose.runtime.remember(song.id, rowCoverUrl) { androidx.compose.runtime.mutableStateOf(false) }
            var lastFailed by androidx.compose.runtime.remember(song.id, rowCoverUrl) { androidx.compose.runtime.mutableStateOf(false) }
            val attachAtMs = androidx.compose.runtime.remember(song.id, rowCoverUrl, retryNonce) { android.os.SystemClock.elapsedRealtime() }
            androidx.compose.runtime.LaunchedEffect(pendingRetry, song.id, rowCoverUrl) {
                if (pendingRetry) {
                    kotlinx.coroutines.delay(900L)
                    pendingRetry = false
                    lastFailed = false
                    retryNonce++
                }
            }
            androidx.compose.runtime.LaunchedEffect(online, saverActive) {
                if (lastFailed && online && !saverActive && retryPolicy.shouldRetry("${song.id}|$rowCoverUrl", transient = true)) {
                    lastFailed = false
                    retryNonce++
                }
            }
            androidx.compose.runtime.key(song.id, rowCoverUrl, retryNonce) {
                GlideImage(
                    transition = CrossFade,
                    model = rowCoverUrl,
                    contentDescription = "",
                    contentScale = ContentScale.Crop,
                    failure = placeholder(R.drawable.placeholder),
                    loading = placeholder(R.drawable.placeholder),
                    modifier = Modifier.size(TRACK_ROW_COVER_SIZE),
                    requestBuilderTransform = { req ->
                        req.applyCoverCropSpec(rowCoverSizePx)
                            .listener(object : com.bumptech.glide.request.RequestListener<android.graphics.drawable.Drawable> {
                                override fun onLoadFailed(
                                    e: com.bumptech.glide.load.engine.GlideException?,
                                    model: Any?,
                                    target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>,
                                    isFirstResource: Boolean,
                                ): Boolean {
                                    lastFailed = true
                                    if (com.music.spotui.ui.components.CoverTelemetry.isTransientFailure(e) &&
                                        retryPolicy.shouldRetry("${song.id}|$rowCoverUrl", transient = true)
                                    ) {
                                        pendingRetry = true
                                    }
                                    return false
                                }

                                override fun onResourceReady(
                                    resource: android.graphics.drawable.Drawable,
                                    model: Any,
                                    target: com.bumptech.glide.request.target.Target<android.graphics.drawable.Drawable>?,
                                    dataSource: com.bumptech.glide.load.DataSource,
                                    isFirstResource: Boolean,
                                ): Boolean {
                                    lastFailed = false
                                    pendingRetry = false
                                    com.music.spotui.ui.components.CoverTelemetry.onRowDrawn(
                                        screen = "context",
                                        url = rowCoverUrl,
                                        sizePx = rowCoverSizePx,
                                        source = dataSource.name,
                                        dtFromAttachMs = (android.os.SystemClock.elapsedRealtime() - attachAtMs).coerceAtLeast(0L),
                                    )
                                    return false
                                }
                            })
                    },
                )
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                song.title,
                color = if (isCurrent) SpotifyGreen else AppText,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                if (offline != null) {
                    com.music.spotui.ui.components.DownloadBadge(offline, size = 14.dp)
                    Spacer(Modifier.width(6.dp))
                }
                if (song.explicit) {
                    ExplicitBadge()
                    Spacer(Modifier.width(6.dp))
                }
                Text(song.singer, color = AppText.copy(alpha = 0.7f), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // Collaborative playlist: who added this song.
        addedBy?.let { m ->
            com.music.spotui.ui.components.ProfileAvatar(m.imageUrl, m.name, 20.dp)
            Spacer(Modifier.width(14.dp))
        }
        if (showLikeButton && saved != null) {
            com.music.spotui.ui.components.DoubleLikeHeartButton(
                liked = saved,
                requestProvider = doubleLikeRequestProvider,
                onSingleTap = onToggleLike,
                hitSize = 40.dp,
                heartSize = 15.dp,
                likedTint = com.music.spotui.ui.theme.OrpheusColors.AccentCoral,
                unlikedTint = com.music.spotui.ui.theme.OrpheusColors.TextMuted,
            )
            Spacer(Modifier.width(4.dp))
        }
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(R.string.content_description_context_menu),
            tint = AppText.copy(alpha = 0.7f),
            modifier = Modifier.pressable(0.96f) { onMore() }
                .size(24.dp)
                ,
        )
        handle?.let { h ->
            Spacer(Modifier.width(12.dp))
            Icon(
                Icons.Default.DragHandle,
                contentDescription = stringResource(R.string.edit_playlist_items_move_chip),
                tint = AppText.copy(alpha = 0.7f),
                modifier = h.size(28.dp),
            )
        }
    }
}

/** Smart shuffle, per playlist (uri), for this session. */
object SmartShuffle {
    const val EVERY = 3
    val on = androidx.compose.runtime.mutableStateOf<String?>(null)
    /** The recommendations mixed into the playing list. */
    val recommended = androidx.compose.runtime.mutableStateOf<Set<String>>(emptySet())

    private val keepScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    /** [trackId] was mixed in by smart shuffle: it is not in the playlist (yet). */
    fun isRecommendation(trackId: String): Boolean = on.value != null && trackId.isNotBlank() && trackId in recommended.value

    /**
     * The + of a recommendation, as in the official app: the song joins the playlist it was mixed
     * into (Liked Songs: it is liked), and is no longer marked as a recommendation.
     */
    fun keep(context: android.content.Context, song: SongsModel) {
        val list = on.value ?: return
        val id = song.spotifyTrackId
        recommended.value = recommended.value - id
        if (!list.startsWith("spotify:playlist:")) {
            if (SongPlayer.currentTrackId == id) SongPlayer.setLiked(true)
            else keepScope.launch { runCatching { MyspotiRuntime.api.library.add(listOf("spotify:track:$id")) } }
            android.widget.Toast.makeText(context, context.getString(R.string.snackbar_added_to_liked_songs), android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        com.music.spotui.data.api.SpotifySync.addTrackToPlaylist(context, list.substringAfterLast(':'), id) { ok ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!ok) recommended.value = recommended.value + id
                val name = SongPlayer.knownContextName(list)
                android.widget.Toast.makeText(context,
                    if (ok) context.getString(R.string.local_added_to, name.ifBlank { context.getString(R.string.smart_shuffle_title) })
                    else context.getString(R.string.playlist_change_refused),
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Smart shuffle can play [contextUri]: a playlist or Liked Songs. */
    fun canPlay(contextUri: String): Boolean = contextUri.startsWith("spotify:playlist:") || contextUri.contains(":collection")

    /**
     * Smart shuffle (Spotify keeps its own for Premium): the playlist shuffled, with one of
     * Spotify's recommendations for it after every [EVERY] songs.
     */
    suspend fun start(p: ContextPageModel, first: SongsModel?, fromPositionMs: Long? = null) {
        val api = Graph.api
        val state = Graph.currentSongState
        on.value = p.uri
        val inList = p.tracks.map { it.spotifyTrackId }.toSet()
        val recs = withContext(Dispatchers.IO) {
            if (p.type == "liked") {
                // Spotify's playlist extender refuses Liked Songs: the radios of a few liked songs instead.
                p.tracks.shuffled().take(3).flatMap { api.getRecommendations(listOf(it.spotifyTrackId)).take(8) }
            } else runCatching { MyspotiRuntime.api.playlists.recommended(p.uri, limit = 20) }.getOrDefault(emptyList()).map(api::songOf)
                // Spotify's extender gives nothing for some playlists: the radios of a few of its songs.
                .ifEmpty { p.tracks.shuffled().take(3).flatMap { runCatching { api.getRecommendations(listOf(it.spotifyTrackId)).take(8) }.getOrDefault(emptyList()) } }
        }.filter { it.spotifyTrackId !in inList }.distinctBy { it.spotifyTrackId }.shuffled()
        val shuffled = p.tracks.shuffled().let { list -> first?.let { f -> listOf(f) + list.filter { it.spotifyTrackId != f.spotifyTrackId } } ?: list }
        if (shuffled.isEmpty()) return
        val mixed = ArrayList<SongsModel>()
        val more = recs.iterator()
        shuffled.forEachIndexed { i, s ->
            mixed += s
            if ((i + 1) % EVERY == 0 && more.hasNext()) mixed += more.next()
        }
        recommended.value = recs.map { it.spotifyTrackId }.toSet()
        // Spotify's shuffle would mix the given order again.
        SongPlayer.setShuffle(false); state.shuffle.value = false
        state.updateQueue(mixed)
        val startSong = mixed.first()
        // Turned on from the player: the song playing goes on where it is, not from its start.
        val position = fromPositionMs?.takeIf { first != null && it > 0 }
        // The song playing going on where it is stays on Spotify; a new play asks the audio-source extensions first.
        SongPlayer.playSong(startSong.url, contextUri = p.uri, order = mixed.map { "spotify:track:${it.spotifyTrackId}" }, positionMs = position,
            songs = mixed, askExtensions = position == null)
        state.updateSongState(startSong.coverUri, startSong.title, startSong.singer, true, startSong.id, 0, startSong.album)
    }

    /** From the player: loads the playing list, then smart-shuffles it, the current song first. */
    suspend fun startFor(contextUri: String, currentTrackId: String): Boolean {
        val api = Graph.api
        val flow = when {
            contextUri.contains(":collection") -> api.getLikedPage()
            contextUri.startsWith("spotify:playlist:") -> api.getPlaylistPage(contextUri.substringAfterLast(':'))
            else -> return false
        }
        val page = (withContext(Dispatchers.IO) { flow.first { it !is Response.Loading } } as? Response.Success)?.data ?: return false
        // Reported: turning it on from the player skipped the song. A long list's page holds only
        // its first tracks, so the song playing was often not found and a random one started
        // instead; the song playing now always stays first.
        val current = page.tracks.firstOrNull { it.spotifyTrackId == currentTrackId }
            ?: SongPlayer.engineQueue.value.current?.takeIf { it.spotifyTrackId == currentTrackId }
        start(page, current, SongPlayer.getCurrentPosition())
        return true
    }
}

/** Text order for sorting (accents ignored): one collator per thread, none is thread-safe. */
private val textOrder = ThreadLocal.withInitial {
    java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
}

enum class TrackSort(val label: Int) {
    CUSTOM(R.string.your_library_sort_order_custom),
    TITLE(R.string.track_sort_title),
    ARTIST(R.string.track_sort_artist),
    ALBUM(R.string.track_sort_album),
    DURATION(R.string.track_sort_duration),
    ADDED(R.string.track_sort_added);

    internal fun natural(songs: List<SongsModel>): List<SongsModel> {
        // One collator per thread: sorting runs at every sort change, not at every recomposition.
        val text = textOrder.get() ?: java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }
        return when (this) {
            CUSTOM -> songs
            TITLE -> songs.sortedWith { a, b -> text.compare(a.title, b.title) }
            ARTIST -> songs.sortedWith { a, b -> text.compare(a.singer, b.singer).takeIf { it != 0 } ?: text.compare(a.album, b.album) }
            ALBUM -> songs.sortedWith { a, b -> text.compare(a.album, b.album).takeIf { it != 0 } ?: text.compare(a.title, b.title) }
            DURATION -> songs.sortedBy { it.durationMs }
            // Newest first; ISO 8601 dates sort as text.
            ADDED -> songs.sortedByDescending { it.addedAt }
        }
    }
}

/**
 * A sort and its direction. [reversed] flips the sort's natural order (A to Z, shortest
 * first, newest first for date added); for [TrackSort.CUSTOM], the playlist from its end.
 */
data class TrackOrder(val sort: TrackSort = TrackSort.CUSTOM, val reversed: Boolean = false) {
    val isCustom get() = sort == TrackSort.CUSTOM && !reversed

    fun apply(songs: List<SongsModel>): List<SongsModel> = sort.natural(songs).let { if (reversed) it.asReversed() else it }

    companion object {
        private const val PREFS = "track_sort"

        fun load(context: android.content.Context, uri: String): TrackOrder {
            val v = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).getString(uri, null) ?: return TrackOrder()
            val sort = TrackSort.entries.firstOrNull { it.name == v.substringBefore(':') } ?: return TrackOrder()
            return TrackOrder(sort, v.endsWith(":reversed"))
        }

        fun save(context: android.content.Context, uri: String, order: TrackOrder) {
            context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE).edit().apply {
                if (order == TrackOrder()) remove(uri) else putString(uri, order.sort.name + if (order.reversed) ":reversed" else "")
            }.apply()
        }
    }
}

internal data class YtmLikedLoadResult(
    val tracks: List<app.myspoti.api.Track>,
    val totalCount: Int,
    val complete: Boolean,
    /** Header-declared total of the same snapshot when it exceeds what the rows actually provide. */
    val expectedCount: Int? = null,
    val exhausted: Boolean = false,
)

internal fun ytmLikedTotalCount(loadedCount: Int, pageTotal: Int, hasMore: Boolean): Int =
    if (!hasMore) loadedCount
    else if (pageTotal > loadedCount + 1) pageTotal
    else loadedCount

internal fun ytmLikedDisplayComplete(loadedCount: Int, rowComplete: Boolean, headerCount: Int?): Boolean =
    rowComplete && (headerCount == null || headerCount <= loadedCount)

internal fun ytmLikedHeaderMetaLine(
    loadedCount: Int,
    totalCount: Int,
    complete: Boolean,
    exhausted: Boolean = false,
): String {
    if (complete) {
        return Graph.app.resources.getQuantityString(R.plurals.liked_songs_header_metadata_text, totalCount, totalCount)
    }
    return when {
        exhausted -> com.music.spotui.ui.components.formatRuTrackCount(loadedCount)
        totalCount > loadedCount -> "Загружено $loadedCount из $totalCount"
        else -> "Загружено $loadedCount+ треков (список загружен не полностью)"
    }
}

internal suspend fun loadAllYtmLikedTracks(
    lib: app.myspoti.api.account.AccountLibrary,
    maxTracks: Int = 2000,
): YtmLikedLoadResult {
    val initialSession = if (lib is app.myspoti.ytmusic.YtmLibrary)
        com.music.spotui.di.YtmSessionManager.accountKey.value else null
    val collected = ArrayList<app.myspoti.api.Track>()
    val seenUris = HashSet<String>()
    var offset = 0
    var pageTotal = 0
    var hasMore = false
    var stoppedIncomplete = false
    while (collected.size < maxTracks) {
        val remaining = maxTracks - collected.size
        val page = lib.likedTracks(offset, remaining)
        pageTotal = maxOf(pageTotal, page.total)
        hasMore = page.nextOffset != null
        val added = page.items.count { t ->
            if (seenUris.add(t.uri)) {
                collected += t
                true
            } else {
                false
            }
        }
        val next = page.nextOffset
        if (next == null) {
            hasMore = false
            break
        }
        if (next <= offset || added == 0) {
            stoppedIncomplete = true
            break
        }
        offset = next
    }
    if (hasMore && collected.size >= maxTracks) {
        stoppedIncomplete = true
    }
    val complete = !hasMore && !stoppedIncomplete
    val ytmLib = lib as? app.myspoti.ytmusic.YtmLibrary
    ytmLib?.lastLikedPageDiagnostic()?.let { app.myspoti.host.android.Logbook.log(it) }
    val headerCount = ytmLib?.lastLikedPageHeaderCount()
    val totalCount = ytmLikedTotalCount(
        loadedCount = collected.size,
        pageTotal = pageTotal,
        hasMore = hasMore || stoppedIncomplete,
    )
    if (ytmLib != null) {
        val account = com.music.spotui.data.repository.AccountRepository.status.value
        val sessionKey = com.music.spotui.di.YtmSessionManager.accountKey.value
        if (account.ytmConnected && initialSession != null && initialSession == sessionKey && account.ytmAccountKey == sessionKey) {
            com.music.spotui.data.repository.HubLibraryStore.updateYtmLikedAvailableCount(
                accountKey = com.music.spotui.data.repository.buildLibraryIdentityKey(account),
                ytmAccountKey = sessionKey,
                count = if (complete) collected.size else (headerCount ?: collected.size),
                declaredCount = headerCount,
                exhausted = complete,
            )
        }
    }
    return YtmLikedLoadResult(
        tracks = collected,
        totalCount = totalCount,
        complete = ytmLikedDisplayComplete(collected.size, complete, headerCount),
        expectedCount = headerCount?.takeIf { it > collected.size },
        exhausted = complete,
    )
}

/** "More like this" under an album: Spotify's similar albums, from its first song. */
@OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)
@Composable
private fun SimilarAlbums(navController: NavController, firstTrackId: String, albumUri: String) {
    val albums by androidx.compose.runtime.produceState(emptyList<app.myspoti.api.Album>(), firstTrackId) {
        if (firstTrackId.isBlank()) return@produceState
        value = runCatching { app.myspoti.host.android.MyspotiRuntime.api.catalog.similarAlbums("spotify:track:$firstTrackId", 12) }
            .getOrDefault(emptyList()).filter { it.uri != albumUri }
    }
    if (albums.isEmpty()) return
    Column(Modifier.padding(top = 24.dp)) {
        Text(stringResource(R.string.more_like_this), color = AppText, fontSize = 20.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        androidx.compose.foundation.lazy.LazyRow(
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(albums.size) { i ->
                val a = albums[i]
                val artists = a.artists.joinToString(", ") { it.name }
                Column(Modifier.width(140.dp).pressable(0.96f) {
                    navController.navigate(com.music.spotui.ui.navigation.albumRoute(a.name, artists, a.uri.substringAfterLast(':')))
                }) {
                    GlideImage(transition = CrossFade, model = a.images.maxByOrNull { it.width ?: 0 }?.url, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.size(140.dp).clip(RoundedCornerShape(4.dp)))
                    Text(a.name, color = AppText, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                    Text(artists, color = AppMuted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
