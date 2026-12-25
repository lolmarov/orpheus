/* SPDX-License-Identifier: GPL-3.0-only
 *
 * The browse ids (FEmusic_liked_playlists, VLLM, FEmusic_history) are those InnerTune and Metrolist use
 * (https://github.com/z-huang/InnerTune, GPL-3.0, innertube/.../YouTube.kt).
 */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.Artist
import app.myspoti.api.ArtistPage
import app.myspoti.api.Catalog
import app.myspoti.api.Episode
import app.myspoti.api.MediaCard
import app.myspoti.api.Page
import app.myspoti.api.Playlist
import app.myspoti.api.Search
import app.myspoti.api.SearchResults
import app.myspoti.api.TopTrack
import app.myspoti.api.Track
import app.myspoti.api.Uri
import app.myspoti.api.account.AccountLibrary
import app.myspoti.api.account.SignedOut
import app.myspoti.ytmusic.YtmParse.Item
import app.myspoti.ytmusic.YtmParse.YtmExplorePage
import app.myspoti.ytmusic.YtmParse.YtmHomePage
import app.myspoti.ytmusic.YtmParse.YtmSampleItem
import app.myspoti.ytmusic.YtmParse.YtmSamplesPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.atomic.AtomicLong

data class YtmLibrarySnapshot(
    val playlists: List<Playlist> = emptyList(),
    val tracks: List<Track> = emptyList(),
    val albums: List<Album> = emptyList(),
    val artists: List<Artist> = emptyList(),
    val songsNextOffset: Int? = null,
)

/** The account's library on YouTube Music, read on the user's session ([api]): Liked music, its playlists, its history. */
class YtmLibrary(
    private val api: InnerTube,
    private val maxPages: Int = 100,
    private val diagnostics: (String) -> Unit = {},
) : AccountLibrary {
    override val provider: String get() = Ytm.PROVIDER

    enum class StopReason {
        TARGET_REACHED,
        EXHAUSTED,
        LOOP_TOKEN,
        MAX_PAGES,
        EMPTY_TAIL,
    }

    data class LikedReadSummary(
        val available: Int,
        val declared: Int?,
        val exhausted: Boolean,
        val stopReason: StopReason,
        val pagesFetched: Int,
        val duplicateRows: Int,
        val nonSongRows: Int,
        val unparsedRows: Int,
    )

    internal data class SongPageStats(
        val browseId: String,
        val pagesFetched: Int,
        val uniqueSongs: Int,
        val duplicateRows: Int,
        val nonSongRows: Int,
        val headerCount: Int?,
        val hasMore: Boolean,
        val unparsedRows: Int = 0,
        val stopReason: StopReason = if (hasMore) StopReason.TARGET_REACHED else StopReason.EXHAUSTED,
    ) {
        /** Safe for logs: totals and continuation only, never browse ids, tokens, video ids or names. */
        internal fun safeDiagnostic(): String =
            "ytm-songs headerCount=${headerCount ?: "unknown"} uniqueSongs=$uniqueSongs " +
                "duplicateRows=$duplicateRows nonSongRows=$nonSongRows unparsedRows=$unparsedRows " +
                "pages=$pagesFetched stop=$stopReason continuation=$hasMore"
    }

    private data class SongPages(
        val tracks: List<Track>,
        val hasMore: Boolean,
        val headerCount: Int?,
    )

    private class SongCursor(
        val browseId: String,
        val tracks: MutableList<Track> = ArrayList(),
        val seenUris: MutableSet<String> = HashSet(),
        val seenTokens: MutableSet<String> = HashSet(),
        var continuation: String? = null,
        var headerCount: Int? = null,
        var pagesFetched: Int = 0,
        var duplicateRows: Int = 0,
        var nonSongRows: Int = 0,
        var unparsedRows: Int = 0,
        var stopReason: StopReason = StopReason.TARGET_REACHED,
        var createdAtMs: Long = System.currentTimeMillis(),
    )

    private val cursorLock = Any()
    private val songCursors = HashMap<String, SongCursor>()
    private val browseMutexes = HashMap<String, Mutex>()
    private val invalidationGen = AtomicLong(0L)
    @Volatile
    internal var lastSongPageStats: SongPageStats? = null
        private set
    @Volatile
    private var lastLikedStats: SongPageStats? = null

    /** Safe, identity-free diagnostic of the last song page read, or null before one. */
    internal fun songPageDiagnostic(): String? = lastSongPageStats?.safeDiagnostic()

    /** Safe, identity-free diagnostic of the last liked-music page read, for app logs. */
    fun lastLikedPageDiagnostic(): String? =
        lastLikedStats?.safeDiagnostic()

    /** Header count of the last liked-music page read, or null when absent. */
    fun lastLikedPageHeaderCount(): Int? =
        lastLikedStats?.headerCount

    /** Structured summary of the last liked-music read, or null before one. */
    fun lastLikedSummary(): LikedReadSummary? = lastLikedStats?.let { s ->
        LikedReadSummary(
            available = s.uniqueSongs,
            declared = s.headerCount,
            exhausted = !s.hasMore,
            stopReason = s.stopReason,
            pagesFetched = s.pagesFetched,
            duplicateRows = s.duplicateRows,
            nonSongRows = s.nonSongRows,
            unparsedRows = s.unparsedRows,
        )
    }

    private fun mutexFor(browseId: String): Mutex =
        synchronized(cursorLock) { browseMutexes.getOrPut(browseId) { Mutex() } }

    private fun ingestParsed(
        cursor: SongCursor,
        parsed: YtmParse.ParsedRowPage,
        nextContinuation: String?,
    ): Int {
        var nonSong = 0
        var dupes = 0
        var added = 0
        parsed.items.forEach { item ->
            if (item is Item.Song) {
                if (cursor.seenUris.add(item.track.uri)) {
                    cursor.tracks += item.track
                    added++
                } else {
                    dupes++
                }
            } else {
                nonSong++
            }
        }
        cursor.duplicateRows += dupes
        cursor.nonSongRows += nonSong
        cursor.unparsedRows += parsed.unparsedRows
        cursor.continuation = nextContinuation
        diagnostics(
            "ytm-songs-page page=${cursor.pagesFetched} rawRows=${parsed.rawRows} added=$added " +
                "dupes=$dupes nonSong=$nonSong unparsed=${parsed.unparsedRows} hasToken=${nextContinuation != null}",
        )
        return added
    }

    private fun ingestAnswer(cursor: SongCursor, answer: JsonObject): Int =
        ingestParsed(cursor, YtmParse.parseRowsDetailed(answer), YtmParse.rowContainerContinuation(answer))

    /**
     * Reads songs of [browseId] until [needed] unique tracks are collected (or the list ends / [maxPages] is hit).
     * When [resumeFromOffset] > 0 and an active sequential session cursor exists for [browseId], continuation resumes
     * from the cached cursor instead of re-fetching from page 1.
     */
    private suspend fun songs(
        browseId: String,
        needed: Int,
        firstAnswer: JsonObject? = null,
        resumeFromOffset: Int = 0,
    ): SongPages = mutexFor(browseId).withLock {
        val startGen = invalidationGen.get()
        val now = System.currentTimeMillis()
        val cachedCursor = if (firstAnswer == null && resumeFromOffset > 0) {
            synchronized(cursorLock) {
                songCursors[browseId]?.takeIf {
                    now - it.createdAtMs <= CURSOR_TTL_MS && resumeFromOffset <= it.tracks.size
                }
            }
        } else null

        val cursor = if (cachedCursor != null) {
            cachedCursor
        } else {
            if (browseId == LIKED_MUSIC) lastLikedStats = null
            val answer = firstAnswer ?: api.browse(browseId)
            SongCursor(
                browseId = browseId,
                headerCount = YtmParse.headerCount(answer),
                pagesFetched = 1,
                createdAtMs = now,
            ).also { fresh ->
                ingestAnswer(fresh, answer)
            }
        }

        // Advance from the current cursor until we have enough items or run out of continuation/page budget.
        // Each call can advance up to `maxPages` pages; sequential calls share the cursor, so a small
        // per-call budget does not stall at page 1 (the total guard still stops runaway lists).
        var pagesThisCall = if (cachedCursor == null) 1 else 0
        val sessionPageCap = maxOf(maxPages, 1000)
        var emptyTailRun = 0
        var stopReason = if (cursor.continuation == null) StopReason.EXHAUSTED else StopReason.TARGET_REACHED
        while (cursor.tracks.size < needed || (resumeFromOffset >= cursor.tracks.size && cursor.continuation != null)) {
            val token = cursor.continuation ?: run {
                stopReason = StopReason.EXHAUSTED
                break
            }
            if (pagesThisCall >= maxPages || cursor.pagesFetched >= sessionPageCap) {
                stopReason = StopReason.MAX_PAGES
                break
            }
            if (token in cursor.seenTokens) {
                cursor.continuation = null
                stopReason = StopReason.LOOP_TOKEN
                break
            }
            val answer = api.browseMore(token)
            val parsed = YtmParse.parseRowsDetailed(answer)
            val nextContinuation = YtmParse.rowContainerContinuation(answer)
            cursor.seenTokens.add(token)
            cursor.pagesFetched++
            pagesThisCall++
            val added = ingestParsed(cursor, parsed, nextContinuation)
            if (parsed.rawRows == 0 && added == 0 && nextContinuation != null) {
                emptyTailRun++
                if (emptyTailRun >= 3) {
                    cursor.continuation = null
                    stopReason = StopReason.EMPTY_TAIL
                    break
                }
            } else {
                emptyTailRun = 0
            }
        }
        if (cursor.continuation == null && stopReason != StopReason.LOOP_TOKEN && stopReason != StopReason.EMPTY_TAIL) {
            stopReason = StopReason.EXHAUSTED
        }
        cursor.stopReason = stopReason

        val snapshotTracks = ArrayList(cursor.tracks)
        val hasMore = cursor.continuation != null
        val headerCount = cursor.headerCount
        val stats = SongPageStats(
            browseId = browseId,
            pagesFetched = cursor.pagesFetched,
            uniqueSongs = snapshotTracks.size,
            duplicateRows = cursor.duplicateRows,
            nonSongRows = cursor.nonSongRows,
            headerCount = headerCount,
            hasMore = hasMore,
            unparsedRows = cursor.unparsedRows,
            stopReason = stopReason,
        )
        synchronized(cursorLock) {
            if (invalidationGen.get() == startGen) {
                songCursors[browseId] = cursor
                if (browseId == LIKED_MUSIC) lastLikedStats = stats
                lastSongPageStats = stats
            }
        }
        diagnostics(stats.safeDiagnostic())
        SongPages(snapshotTracks, hasMore, headerCount)
    }

    private suspend fun page(browseId: String, offset: Int, limit: Int): Page<Track> {
        val safeOffset = offset.coerceAtLeast(0)
        val safeLimit = limit.coerceAtLeast(1)
        val (all, more, headerCount) = songs(
            browseId = browseId,
            needed = safeOffset + safeLimit,
            resumeFromOffset = safeOffset,
        )
        val items = all.drop(safeOffset).take(safeLimit)
        val hasNext = all.size > safeOffset + safeLimit || more
        val total = if (more) maxOf(all.size + 1, headerCount ?: 0) else all.size
        // Never report the same offset again on an empty page; a continuation-only tail is
        // reachable by requesting a larger limit, but has no advancing offset.
        val nextOffset = if (items.isNotEmpty() && hasNext) safeOffset + items.size else null
        return Page(items, safeOffset, total, nextOffset)
    }

    override suspend fun likedTracks(offset: Int, limit: Int): Page<Track> = page(LIKED_MUSIC, offset, limit)

    suspend fun likedCount(): Int {
        lastLikedStats?.takeUnless { it.hasMore }?.let { return it.uniqueSongs }
        val first = api.browse(LIKED_MUSIC)
        val fromHeader = YtmParse.headerCount(first)
        if (fromHeader != null && fromHeader > 0) return fromHeader
        return songs(LIKED_MUSIC, 2000, firstAnswer = first).tracks.size
    }

    /**
     * Streams paged browse results page-by-page so cold-start UI can render page 1 immediately
     * without waiting for all continuation pages. Merges items stably by [keyOf].
     */
    private suspend fun <T> pagedBrowseProgressive(
        browseId: String,
        keyOf: (T) -> String,
        extract: (JsonObject) -> List<T>,
        onPage: suspend (items: List<T>, isComplete: Boolean) -> Unit,
    ): List<T> {
        val merged = LinkedHashMap<String, T>()
        var answer: JsonObject = api.browse(browseId)
        var pages = 1
        while (true) {
            for (item in extract(answer)) {
                val key = keyOf(item)
                if (key.isNotBlank() && !merged.containsKey(key)) merged[key] = item
            }
            val token = YtmParse.continuation(answer)
            val complete = token == null || pages >= maxPages
            onPage(merged.values.toList(), complete)
            if (complete) return merged.values.toList()
            answer = api.browseMore(token)
            pages++
        }
    }

    suspend fun playlistsProgressive(
        onPage: suspend (items: List<Playlist>, isComplete: Boolean) -> Unit,
    ): List<Playlist> = pagedBrowseProgressive(
        browseId = LIKED_PLAYLISTS,
        keyOf = { it.uri },
        extract = { answer -> YtmParse.cards(answer).filterIsInstance<Item.PlaylistItem>().map { it.playlist } },
        onPage = onPage,
    )

    suspend fun albumsProgressive(
        onPage: suspend (items: List<Album>, isComplete: Boolean) -> Unit,
    ): List<Album> = pagedBrowseProgressive(
        browseId = LIKED_ALBUMS,
        keyOf = { it.uri },
        extract = { answer -> YtmParse.libraryAlbums(answer) },
        onPage = onPage,
    )

    suspend fun subscribedArtistsProgressive(
        onPage: suspend (items: List<Artist>, isComplete: Boolean) -> Unit,
    ): List<Artist> = pagedBrowseProgressive(
        browseId = SUBSCRIBED_ARTISTS,
        keyOf = { it.uri },
        extract = { answer -> YtmParse.libraryArtists(answer) },
        onPage = onPage,
    )

    private suspend fun <T> pagedBrowse(browseId: String, extract: (JsonObject) -> List<T>): List<T> {
        val out = ArrayList<T>()
        var answer: JsonObject = api.browse(browseId)
        var pages = 1
        while (true) {
            out += extract(answer)
            val token = YtmParse.continuation(answer)
            if (token == null || pages >= maxPages) return out
            answer = api.browseMore(token)
            pages++
        }
    }

    override suspend fun playlists(): List<Playlist> =
        pagedBrowse(LIKED_PLAYLISTS) { answer ->
            YtmParse.cards(answer).filterIsInstance<Item.PlaylistItem>().map { it.playlist }
        }.distinctBy { it.uri }

    suspend fun albums(): List<Album> =
        pagedBrowse(LIKED_ALBUMS) { answer -> YtmParse.libraryAlbums(answer) }.distinctBy { it.uri }

    /** Explicitly subscribed artists only (`FEmusic_library_corpus_artists`), not artists inferred from liked tracks. */
    suspend fun subscribedArtists(): List<Artist> =
        pagedBrowse(SUBSCRIBED_ARTISTS) { answer -> YtmParse.libraryArtists(answer) }
            .distinctBy { it.uri }

    suspend fun librarySnapshot(songsLimit: Int = 60): YtmLibrarySnapshot = coroutineScope {
        val playlistsDef = async { runCatching { playlists() }.getOrDefault(emptyList()) }
        val songsDef = async { runCatching { likedTracks(0, songsLimit) }.getOrNull() }
        val albumsDef = async { runCatching { albums() }.getOrDefault(emptyList()) }
        val artistsDef = async { runCatching { subscribedArtists() }.getOrDefault(emptyList()) }
        val songs = songsDef.await()
        YtmLibrarySnapshot(
            playlists = playlistsDef.await(),
            tracks = songs?.items.orEmpty(),
            albums = albumsDef.await(),
            artists = artistsDef.await(),
            songsNextOffset = songs?.nextOffset,
        )
    }

    suspend fun playlistInfo(uri: Uri): Playlist {
        val id = idOf(uri, "playlist")
        val browseId = if (id.startsWith("VL")) id else "VL$id"
        return YtmParse.playlistHeader(browseId, api.browse(browseId))
            ?: Playlist(YtmParse.playlistUri(browseId), "", null, null, emptyList(), 0)
    }

    override suspend fun playlistTracks(uri: Uri, offset: Int, limit: Int): Page<Track> {
        val id = idOf(uri, "playlist")
        val browseId = if (id.startsWith("VL")) id else "VL$id"
        return page(browseId, offset, limit)
    }

    override suspend fun history(limit: Int): List<Track> {
        val out = ArrayList<Track>()
        val seen = HashSet<String>()
        var answer = api.browse(HISTORY)
        var pages = 1
        while (true) {
            YtmParse.rows(answer).filterIsInstance<Item.Song>().forEach { item ->
                if (out.size < limit && seen.add(item.track.uri)) out += item.track
            }
            val token = YtmParse.continuation(answer)
            if (token == null || out.size >= limit || pages >= maxPages) return out
            answer = api.browseMore(token)
            pages++
        }
    }

    suspend fun home(params: String? = null): YtmHomePage = YtmParse.homePage(api.browse(HOME, params))

    suspend fun homeMore(continuation: String): YtmHomePage = YtmParse.homePage(api.browseMore(continuation))

    suspend fun mixedForYou(): YtmParse.YtmShelf = YtmParse.mixedForYou(api.browse(MIXED_FOR_YOU))

    suspend fun browseSection(browseId: String, params: String? = null): YtmHomePage =
        YtmParse.homePage(api.browse(browseId, params))

    suspend fun samples(continuation: String? = null): YtmSamplesPage {
        if (!continuation.isNullOrBlank()) {
            return YtmParse.samplesPage(api.browseMore(continuation))
        }
        val primary = runCatching { YtmParse.samplesPage(api.browse(SAMPLES)) }
            .getOrElse { e ->
                if (e is SignedOut) throw e
                YtmSamplesPage()
            }
        if (primary.items.isNotEmpty()) return primary

        val collected = ArrayList<YtmSampleItem>()
        val homePage = runCatching { home() }.getOrElse { e ->
            if (e is SignedOut) throw e
            null
        }
        homePage?.videos.orEmpty().forEach { v ->
            collected += YtmSampleItem(
                videoId = v.videoId,
                title = v.title,
                artist = v.subtitle,
                thumbnailUrl = v.thumbnailUrl,
                durationText = v.durationText,
            )
        }
        val seedVideoId = homePage?.videos?.firstOrNull()?.videoId
            ?: homePage?.quickPicks?.firstOrNull()?.uri?.substringAfterLast(':')
            ?: runCatching { history(1).firstOrNull()?.uri?.substringAfterLast(':') }.getOrNull()
        if (!seedVideoId.isNullOrBlank() && collected.size < 10) {
            val nextItems = runCatching { YtmParse.samplesPage(api.next(seedVideoId)).items }
                .getOrElse { e ->
                    if (e is SignedOut) throw e
                    emptyList()
                }
            collected += nextItems
        }
        if (collected.isEmpty()) {
            val expVideos = runCatching { explore().videos }.getOrDefault(emptyList())
            expVideos.forEach { v ->
                collected += YtmSampleItem(
                    videoId = v.videoId,
                    title = v.title,
                    artist = v.subtitle,
                    thumbnailUrl = v.thumbnailUrl,
                    durationText = v.durationText,
                )
            }
        }
        return YtmSamplesPage(
            items = collected.distinctBy { it.videoId },
            continuation = null,
            isFallback = true,
        )
    }

    suspend fun explore(): YtmExplorePage = coroutineScope {
        val exploreDef = async { runCatching { api.browse(EXPLORE) }.getOrNull() }
        val chartsDef = async { runCatching { api.browse(CHARTS) }.getOrNull() }
        val moodsDef = async { runCatching { api.browse(MOODS) }.getOrNull() }
        val newReleasesDef = async { runCatching { api.browse(NEW_RELEASES) }.getOrNull() }
        val exp = exploreDef.await()
        val chartsJson = chartsDef.await()
        val moodsJson = moodsDef.await()
        val newReleasesJson = newReleasesDef.await()
        if (exp == null && chartsJson == null && moodsJson == null && newReleasesJson == null) {
            return@coroutineScope YtmExplorePage()
        }
        val page = YtmParse.explorePage(
            exploreAnswer = exp ?: JsonObject(emptyMap()),
            chartsAnswer = chartsJson,
            moodsAnswer = moodsJson,
            newReleasesAnswer = newReleasesJson,
        )
        if (page.charts.size >= 5 || chartsJson == null) {
            return@coroutineScope page
        }
        val candidates = YtmParse.chartPlaylists(chartsJson).take(2)
        for (pl in candidates) {
            val browseId = idOf(pl.uri, "playlist").let { if (it.startsWith("VL")) it else "VL$it" }
            val extra = try {
                songs(browseId, 20).tracks
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                emptyList()
            }
            if (extra.isNotEmpty()) {
                return@coroutineScope page.copy(charts = (page.charts + extra).distinctBy { it.uri })
            }
        }
        page
    }

    suspend fun like(videoId: String) {
        api.like(videoId)
        invalidateSongCursor(LIKED_MUSIC)
    }

    suspend fun removeLike(videoId: String) {
        api.removeLike(videoId)
        invalidateSongCursor(LIKED_MUSIC)
    }

    suspend fun createPlaylist(
        title: String,
        privacyStatus: String = "PRIVATE",
        videoIds: List<String> = emptyList(),
    ): String = api.createPlaylist(title, privacyStatus, videoIds)

    suspend fun addToPlaylist(playlistId: String, videoId: String) {
        api.addToPlaylist(playlistId, videoId)
        invalidateSongCursor(if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
    }

    suspend fun addTracksToPlaylist(playlistId: String, videoIds: List<String>) {
        videoIds.filter { it.isNotBlank() }.chunked(50).forEach { chunk ->
            api.addTracksToPlaylist(playlistId, chunk)
        }
        invalidateSongCursor(if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
    }

    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String) {
        api.removeFromPlaylist(playlistId, videoId, setVideoId)
        invalidateSongCursor(if (playlistId.startsWith("VL")) playlistId else "VL$playlistId")
    }

    fun invalidateCursors() {
        invalidateSongCursor(null)
    }

    internal fun invalidateSongCursor(browseId: String? = null) {
        synchronized(cursorLock) {
            invalidationGen.incrementAndGet()
            if (browseId == null || browseId == LIKED_MUSIC) lastLikedStats = null
            if (browseId == null) songCursors.clear() else songCursors.remove(browseId)
        }
    }

    suspend fun searchVideos(query: String): List<YtmParse.YtmVideoCard> =
        dualSearchPages(api, query, YtmSearchFilter.VIDEOS, assumeVideo = true).videos

    companion object {
        private const val CURSOR_TTL_MS = 2 * 60_000L
        const val HOME = "FEmusic_home"
        const val MIXED_FOR_YOU = "FEmusic_mixed_for_you"
        const val SAMPLES = "FEmusic_immersive"
        const val EXPLORE = "FEmusic_explore"
        const val NEW_RELEASES = "FEmusic_new_releases"
        const val CHARTS = "FEmusic_charts"
        const val MOODS = "FEmusic_moods_and_genres"
        const val LIKED_MUSIC = "VLLM"
        const val LIKED_PLAYLISTS = "FEmusic_liked_playlists"
        const val LIKED_ALBUMS = "FEmusic_liked_albums"
        const val SUBSCRIBED_ARTISTS = "FEmusic_library_corpus_artists"
        const val HISTORY = "FEmusic_history"

        /** The id of a `ytmusic:{kind}:{id}` uri (or the bare id). */
        fun idOf(uri: Uri, kind: String): String {
            val prefix = "${Ytm.PROVIDER}:$kind:"
            require(!uri.contains(':') || uri.startsWith(prefix)) { "not a YouTube Music $kind: $uri" }
            return uri.removePrefix(prefix)
        }

        internal suspend fun dualSearchPages(
            api: InnerTube,
            query: String,
            filter: YtmSearchFilter,
            assumeVideo: Boolean = filter == YtmSearchFilter.VIDEOS,
        ): YtmParse.YtmSearchPage = coroutineScope {
            val anonDef = async {
                try {
                    Result.success(
                        YtmParse.searchAll(
                            api.search(query, filter, InnerTubeClient.WEB_REMIX, sendAuth = false),
                            assumeVideo = assumeVideo,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            val authDef = async {
                try {
                    Result.success(
                        YtmParse.searchAll(
                            api.search(query, filter, InnerTubeClient.WEB_REMIX, sendAuth = true),
                            assumeVideo = assumeVideo,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            val anonRes = anonDef.await()
            val authRes = authDef.await()
            if (anonRes.isFailure && authRes.isFailure) {
                throw anonRes.exceptionOrNull()!!
            }
            YtmParse.mergeSearchPages(
                query = query,
                primary = anonRes.getOrDefault(YtmParse.YtmSearchPage()),
                secondary = authRes.getOrDefault(YtmParse.YtmSearchPage()),
            )
        }

        data class YtmSearchProgress(
            val page: YtmParse.YtmSearchPage,
            val isComplete: Boolean,
            val branch: String,
            val anonDone: Boolean,
            val authDone: Boolean,
            val anonFailed: Boolean,
            val authFailed: Boolean,
        )

        /**
         * Progressive dual-branch search: emits the first non-empty branch immediately with
         * `isComplete = false`, holds empty/failed first responses until the sibling finishes, and
         * merges late results via [YtmParse.mergeSearchPagesIncremental] without re-sorting visible rows.
         */
        fun dualSearchPagesFlow(
            api: InnerTube,
            query: String,
            filter: YtmSearchFilter,
            assumeVideo: Boolean = filter == YtmSearchFilter.VIDEOS,
            onTiming: ((stage: String, elapsedMs: Long, ok: Boolean, items: Int, videos: Int) -> Unit)? = null,
        ): kotlinx.coroutines.flow.Flow<YtmSearchProgress> = kotlinx.coroutines.flow.channelFlow {
            val hasAuth = runCatching { api.hasAuthCookies() }.getOrDefault(false)
            if (!hasAuth) {
                val t0 = System.nanoTime()
                val res = try {
                    Result.success(
                        YtmParse.searchAll(
                            api.search(query, filter, InnerTubeClient.WEB_REMIX, sendAuth = false),
                            assumeVideo = assumeVideo,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                val dt = (System.nanoTime() - t0) / 1_000_000L
                val page = res.getOrElse { throw it }
                val ordered = YtmParse.mergeSearchPages(query, page, YtmParse.YtmSearchPage())
                onTiming?.invoke("ytm_anon", dt, true, ordered.items.size, ordered.videos.size)
                send(YtmSearchProgress(ordered, true, "anon", anonDone = true, authDone = true, anonFailed = false, authFailed = false))
                return@channelFlow
            }
            val channel = kotlinx.coroutines.channels.Channel<Triple<String, Result<YtmParse.YtmSearchPage>, Long>>(capacity = 2)
            val anonJob = launch {
                val t0 = System.nanoTime()
                val r = try {
                    Result.success(
                        YtmParse.searchAll(
                            api.search(query, filter, InnerTubeClient.WEB_REMIX, sendAuth = false),
                            assumeVideo = assumeVideo,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                channel.send(Triple("anon", r, (System.nanoTime() - t0) / 1_000_000L))
            }
            val authJob = launch {
                val t0 = System.nanoTime()
                val r = try {
                    Result.success(
                        YtmParse.searchAll(
                            api.search(query, filter, InnerTubeClient.WEB_REMIX, sendAuth = true),
                            assumeVideo = assumeVideo,
                        ),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                channel.send(Triple("auth", r, (System.nanoTime() - t0) / 1_000_000L))
            }
            try {
                var emittedPage: YtmParse.YtmSearchPage? = null
                var anonDone = false
                var authDone = false
                var anonFailed = false
                var authFailed = false
                var anonError: Throwable? = null
                var authError: Throwable? = null
                repeat(2) { step ->
                    val (branch, res, dt) = channel.receive()
                    val ok = res.isSuccess
                    val p = res.getOrNull()
                    if (branch == "anon") {
                        anonDone = true; anonFailed = !ok; anonError = res.exceptionOrNull()
                    } else {
                        authDone = true; authFailed = !ok; authError = res.exceptionOrNull()
                    }
                    onTiming?.invoke("ytm_$branch", dt, ok, p?.items?.size ?: 0, p?.videos?.size ?: 0)
                    val isLast = step == 1
                    if (!isLast) {
                        if (p != null && (p.items.isNotEmpty() || p.videos.isNotEmpty())) {
                            val firstOrdered = YtmParse.mergeSearchPages(query, p, YtmParse.YtmSearchPage())
                            emittedPage = firstOrdered
                            send(YtmSearchProgress(firstOrdered, false, branch, anonDone, authDone, anonFailed, authFailed))
                        }
                    } else {
                        if (anonFailed && authFailed) {
                            throw (anonError ?: authError ?: IllegalStateException("YTM search failed"))
                        }
                        val base = emittedPage
                        val finalPage = if (base != null && p != null) {
                            YtmParse.mergeSearchPagesIncremental(query, base, p)
                        } else if (base != null) {
                            base
                        } else {
                            YtmParse.mergeSearchPages(query, p ?: YtmParse.YtmSearchPage(), YtmParse.YtmSearchPage())
                        }
                        send(YtmSearchProgress(finalPage, true, branch, anonDone, authDone, anonFailed, authFailed))
                    }
                }
            } finally {
                anonJob.cancel()
                authJob.cancel()
                channel.close()
            }
        }
    }
}

data class YtmSearchBundleProgress(
    val bundle: YtmSearchBundle,
    val isComplete: Boolean,
    val branch: String,
)

data class YtmSearchBundle(
    val results: SearchResults,
    val videos: List<YtmParse.YtmVideoCard>,
)

/**
 * YouTube Music's metadata on the user's session, through the app's contract (the catalog's
 * [app.myspoti.catalog.ApiProvider] wraps it): searches, songs, albums and artists. YouTube Music
 * gives no ISRC; kinds it does not have (shows, audiobooks, users, genres) answer empty. One page per
 * search: a later page is empty.
 */
class YtmMetadata(private val api: InnerTube) : Search, Catalog {
    private fun <T> one(items: List<T>, offset: Int, limit: Int) =
        if (offset > 0) Page(emptyList<T>(), offset, items.size, null) else Page(items.take(limit), 0, items.size, null)

    private suspend fun found(query: String, filter: YtmSearchFilter) =
        YtmLibrary.dualSearchPages(api, query, filter, assumeVideo = filter == YtmSearchFilter.VIDEOS).items

    /** Dual-session (`WEB_REMIX` anonymous + authenticated) search returning catalog [SearchResults] and [YtmParse.YtmVideoCard]s. */
    suspend fun searchAll(
        query: String,
        limit: Int = 15,
        filter: YtmSearchFilter = YtmSearchFilter.ALL,
    ): YtmSearchBundle {
        val page = YtmLibrary.dualSearchPages(
            api = api,
            query = query,
            filter = filter,
            assumeVideo = filter == YtmSearchFilter.VIDEOS,
        )
        val items = page.items
        val results = SearchResults(
            one(items.filterIsInstance<Item.Song>().map { it.track }, 0, limit),
            one(items.filterIsInstance<Item.ArtistItem>().map { it.artist }, 0, limit),
            one(items.filterIsInstance<Item.AlbumItem>().map { it.album }, 0, limit),
            one(items.filterIsInstance<Item.PlaylistItem>().map { it.playlist }, 0, limit),
        )
        return YtmSearchBundle(results = results, videos = page.videos.take(limit))
    }

    /** Progressive dual-branch search emitting the first useful response before waiting for the slower branch. */
    fun searchAllFlow(
        query: String,
        limit: Int = 15,
        filter: YtmSearchFilter = YtmSearchFilter.ALL,
        onTiming: ((stage: String, elapsedMs: Long, ok: Boolean, items: Int, videos: Int) -> Unit)? = null,
    ): kotlinx.coroutines.flow.Flow<YtmSearchBundleProgress> = kotlinx.coroutines.flow.flow {
        YtmLibrary.dualSearchPagesFlow(
            api = api,
            query = query,
            filter = filter,
            assumeVideo = filter == YtmSearchFilter.VIDEOS,
            onTiming = onTiming,
        ).collect { progress ->
            val items = progress.page.items
            val results = SearchResults(
                one(items.filterIsInstance<Item.Song>().map { it.track }, 0, limit),
                one(items.filterIsInstance<Item.ArtistItem>().map { it.artist }, 0, limit),
                one(items.filterIsInstance<Item.AlbumItem>().map { it.album }, 0, limit),
                one(items.filterIsInstance<Item.PlaylistItem>().map { it.playlist }, 0, limit),
            )
            emit(
                YtmSearchBundleProgress(
                    bundle = YtmSearchBundle(results = results, videos = progress.page.videos.take(limit)),
                    isComplete = progress.isComplete,
                    branch = progress.branch,
                ),
            )
        }
    }

    override suspend fun all(query: String, limit: Int): SearchResults = searchAll(query, limit).results

    override suspend fun tracks(query: String, offset: Int, limit: Int): Page<Track> {
        if (offset > 0) return Page(emptyList(), offset, 0, null)
        val songFiltered = found(query, YtmSearchFilter.SONGS).filterIsInstance<Item.Song>().map { it.track }
        val resolved = songFiltered.ifEmpty {
            found(query, YtmSearchFilter.ALL).filterIsInstance<Item.Song>().map { it.track }
        }
        return one(resolved, offset, limit)
    }

    override suspend fun artists(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query, YtmSearchFilter.ARTISTS).filterIsInstance<Item.ArtistItem>().map { it.artist }, offset, limit)

    override suspend fun albums(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query, YtmSearchFilter.ALBUMS).filterIsInstance<Item.AlbumItem>().map { it.album }, offset, limit)

    override suspend fun playlists(query: String, offset: Int, limit: Int) =
        one(if (offset > 0) emptyList() else found(query, YtmSearchFilter.PLAYLISTS).filterIsInstance<Item.PlaylistItem>().map { it.playlist }, offset, limit)
    override suspend fun shows(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun episodes(query: String, offset: Int, limit: Int) = Page(emptyList<Episode>(), offset, 0, null)
    override suspend fun audiobooks(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun users(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun genres(query: String, offset: Int, limit: Int) = Page(emptyList<MediaCard>(), offset, 0, null)
    override suspend fun suggestions(query: String, limit: Int): List<String> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        return YtmParse.searchSuggestions(api.searchSuggestions(q)).take(limit)
    }
    override suspend fun recent(): List<MediaCard> = emptyList()
    override suspend fun clearRecent() {}

    override suspend fun track(uri: Uri): Track {
        val id = YtmLibrary.idOf(uri, "track")
        return YtmParse.watchNextTrack(id, api.next(id)) ?: throw NoSuchElementException("${Ytm.PROVIDER} has no track $id")
    }

    private suspend fun albumPage(uri: Uri) = YtmLibrary.idOf(uri, "album").let { YtmParse.album(it, api.browse(it)) }
    private suspend fun artistOf(uri: Uri) = YtmLibrary.idOf(uri, "artist").let { YtmParse.artist(it, api.browse(it)) }

    override suspend fun album(uri: Uri): Album = albumPage(uri).first
    override suspend fun albumTracks(uri: Uri, offset: Int, limit: Int): Page<Track> {
        val songs = albumPage(uri).second
        return Page(songs.drop(offset).take(limit), offset, songs.size, (offset + limit).takeIf { it < songs.size })
    }
    override suspend fun artist(uri: Uri): Artist = artistOf(uri).artist
    override suspend fun artistTopTracks(uri: Uri): List<Track> = artistOf(uri).songs
    override suspend fun artistPage(uri: Uri): ArtistPage {
        val p = artistOf(uri)
        return ArtistPage(p.artist, p.about, p.artist.images, p.songs.map { TopTrack(it, null) }, p.albums, emptyList(), p.related)
    }
    override suspend fun isrc(trackUri: Uri): String? = null
    override suspend fun discography(uri: Uri, offset: Int, limit: Int): Page<Album> {
        val albums = artistOf(uri).albums
        return Page(albums.drop(offset).take(limit), offset, albums.size, (offset + limit).takeIf { it < albums.size })
    }
    override suspend fun relatedArtists(uri: Uri): List<Artist> = artistOf(uri).related
    override suspend fun appearsOn(uri: Uri): List<Album> = emptyList()
    override suspend fun similarAlbums(trackUri: Uri, limit: Int): List<Album> = emptyList()
}
