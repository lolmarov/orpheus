package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.music.spotui.data.DataSaver
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.offline.YTM_PREFIX
import com.music.spotui.data.offline.downloadKeyOf
import com.music.spotui.data.preferences.OfflineModePref
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.video.MusicVideoController
import java.util.concurrent.ConcurrentHashMap

/** Pure state decisions for offline/online switching, covered by unit tests. */
internal object OfflineSwitchLogic {
    enum class HybridSource { LOCAL_FILE, ONLINE_STREAM, UNAVAILABLE_OFFLINE }

    fun resolveTrackSource(
        online: Boolean,
        preferOffline: Boolean,
        isDownloaded: Boolean,
    ): HybridSource = when {
        !online -> if (isDownloaded) HybridSource.LOCAL_FILE else HybridSource.UNAVAILABLE_OFFLINE
        preferOffline && isDownloaded -> HybridSource.LOCAL_FILE
        else -> HybridSource.ONLINE_STREAM
    }

    fun shouldYieldLocalToEngine(
        isAutoOffline: Boolean,
        isEffectivelyOnline: Boolean,
        isEngineBuffering: Boolean,
    ): Boolean = !isAutoOffline && isEffectivelyOnline && !isEngineBuffering

    fun effectiveSwitchPositionMs(currentPositionMs: Long, seekTargetMs: Long?): Long =
        (seekTargetMs ?: currentPositionMs).coerceAtLeast(0L)

    fun shouldRestoreOnlineAfterTrack(isPreferOffline: Boolean, isOnline: Boolean): Boolean =
        !isPreferOffline && isOnline

    /**
     * Resolves a stable non-blank context name across online <-> local transitions, never falling back
     * to generic "Добавленные файлы" or overwriting a known collection/playlist name when a real context URI exists.
     */
    fun resolveContextName(
        explicitName: String?,
        contextUri: String,
        knownContextName: (String) -> String,
    ): String {
        val cleanExplicit = explicitName?.trim().orEmpty()
        if (cleanExplicit.isNotBlank()) return cleanExplicit
        val cleanUri = contextUri.trim()
        if (cleanUri.isBlank()) return ""
        val known = knownContextName(cleanUri).trim()
        if (known.isNotBlank()) return known
        return when {
            cleanUri == "ytmusic:collection:liked" ||
                cleanUri == "ytmusic:liked" ||
                cleanUri.endsWith(":playlist:LM") ||
                cleanUri.endsWith(":playlist:VLLM") -> "Любимые треки · YT Music"
            cleanUri.startsWith("spotify:") && cleanUri.contains(":collection") -> "Любимые треки"
            else -> ""
        }
    }

    /**
     * Computes the target hybrid index for Next/Previous in a mixed online/local playlist.
     * Returns -1 if no previous/next index exists (e.g. at index 0 with repeat off).
     */
    fun nextHybridIndex(currentIndex: Int, size: Int, repeatAll: Boolean): Int {
        if (size <= 0 || currentIndex !in 0 until size) return -1
        return if (currentIndex < size - 1) currentIndex + 1 else if (repeatAll) 0 else -1
    }

    fun previousHybridIndex(currentIndex: Int, size: Int, repeatAll: Boolean): Int {
        if (size <= 0 || currentIndex !in 0 until size) return -1
        return if (currentIndex > 0) currentIndex - 1 else if (repeatAll) size - 1 else -1
    }

    /**
     * Searches for the nearest downloaded track index in [direction] (+1 forward, -1 backward)
     * starting strictly after/before [currentIndex], wrapping once if [repeatAll] is true.
     * Returns null when [direction] == 0 (direct user selection), bounds are invalid, or none exist.
     */
    fun findDownloadedInDirection(
        size: Int,
        currentIndex: Int,
        direction: Int,
        repeatAll: Boolean,
        isDownloaded: (Int) -> Boolean,
    ): Int? {
        if (size <= 0 || currentIndex !in 0 until size || direction == 0) return null
        if (direction > 0) {
            for (i in currentIndex + 1 until size) {
                if (isDownloaded(i)) return i
            }
            if (repeatAll) {
                for (i in 0 until currentIndex) {
                    if (isDownloaded(i)) return i
                }
            }
        } else {
            for (i in currentIndex - 1 downTo 0) {
                if (isDownloaded(i)) return i
            }
            if (repeatAll) {
                for (i in size - 1 downTo currentIndex + 1) {
                    if (isDownloaded(i)) return i
                }
            }
        }
        return null
    }

    /**
     * Contexts whose items (local files + online ytmusic/ext streams) already live in a single
     * [LocalPlayer] queue managed by the host (e.g. AI DJ), so auto-advancing between local and
     * online items must stay in [LocalPlayer] instead of resetting the queue via online handoff.
     */
    fun isSelfManagedMixedQueueContext(contextUri: String): Boolean =
        contextUri.trim().equals(com.music.spotui.ai.AiDjSessionManager.AI_DJ_CONTEXT_URI, ignoreCase = true)

    /**
     * Whether switching to the next/previous/picked track from LocalPlayer should return to
     * Spotify Online playback. True for downloaded tracks played in an Online-mode playlist
     * or via network-loss fallback; false for pure Local Files, Downloads screen, Offline playlists,
     * or mixed self-managed queues like AI DJ (`orpheus:aidj:live`).
     */
    fun shouldRestoreOnlineOnTrackSwitch(
        isLocalDownloadedTrack: Boolean,
        isAutoOffline: Boolean,
        contextUri: String,
        isPreferOffline: Boolean,
        isOnline: Boolean,
    ): Boolean {
        if (!isLocalDownloadedTrack || !isOnline) return false
        if (isPreferOffline || isSelfManagedMixedQueueContext(contextUri)) return false
        return isAutoOffline || contextUri.isNotBlank()
    }
}

/**
 * Single source of truth for switching playback between Spotify/extensions and downloaded files:
 * - Network loss auto-offline (keeping position, seek target, Canvas & lyrics)
 * - Smooth online recovery on track completion
 * - Per-playlist Online / Offline segmented pill mode (hybrid queue)
 * - Buffering / seek / play failure watchdogs against stuck WebView tracks
 * - Music Video online-audio switching
 */
object OfflineSwitchController {
    private const val TAG = "offline-switch"
    private const val STALL_PROBE_MS = 3_500L
    private const val STALL_FALLBACK_MS = 5_000L
    private const val MAX_CONTEXT_TRACKS_ENTRIES = 64

    private val main = Handler(Looper.getMainLooper())
    private val contextTracksLock = Any()
    private val contextTracksMap = object : LinkedHashMap<String, List<SongsModel>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<SongsModel>>?): Boolean =
            size > MAX_CONTEXT_TRACKS_ENTRIES
    }

    @Volatile private var hybridTracks: List<SongsModel> = emptyList()
    @Volatile private var hybridContextUri: String = ""
    @Volatile private var hybridContextName: String = ""
    @Volatile private var hybridRange: IntRange = IntRange.EMPTY
    @Volatile private var hybridCurrentIndex: Int = -1
    @Volatile private var switchPending = false
    @Volatile var autoOfflineFallback: Boolean = false
        private set
    @Volatile private var videoSwitchedFromLocal = false
    @Volatile private var stuckTrackId: String = ""

    private fun log(msg: String) = app.myspoti.host.android.Logbook.log("$TAG: $msg")

    internal fun isPartialHybridSlice(): Boolean =
        hybridTracks.isNotEmpty() && hybridRange != IntRange.EMPTY &&
            (hybridRange.first > 0 || hybridRange.last < hybridTracks.lastIndex)

    private fun songKey(song: SongsModel): String = downloadKeyOf(song)

    private fun isYtm(trackIdOrUri: String): Boolean =
        trackIdOrUri.startsWith(YTM_PREFIX) || trackIdOrUri.startsWith("ytmusic:")

    private fun trackIdForOfflineLookup(trackId: String): OfflineTrack? {
        if (trackId.isBlank()) return null
        OfflineStore.tracks[trackId]?.let { return it }
        val song = hybridTracks.firstOrNull { songKey(it) == trackId }
            ?: synchronized(contextTracksLock) {
                contextTracksMap.values.asSequence().flatten().firstOrNull { songKey(it) == trackId }
            }
            ?: SongPlayer.queueSongsSnapshot().firstOrNull { songKey(it) == trackId }
        return song?.let { OfflineStore.forPlayback(it) }
    }

    private fun offlineTrackForSong(song: SongsModel): OfflineTrack? = OfflineStore.forPlayback(song)
    private fun isSongDownloaded(song: SongsModel): Boolean = OfflineStore.isDownloaded(song)
    private fun isTrackIdDownloaded(trackId: String): Boolean = trackIdForOfflineLookup(trackId) != null

    private fun hybridIndexFor(trackId: String): Int =
        if (hybridCurrentIndex in hybridTracks.indices && songKey(hybridTracks[hybridCurrentIndex]) == trackId) hybridCurrentIndex
        else hybridTracks.indexOfFirst { songKey(it) == trackId }.let { idx ->
            if (idx >= 0) idx else LocalPlayer.current()?.let { cur ->
                hybridTracks.indexOfFirst { OfflineStore.findDownloaded(it)?.let { dl -> OfflineStore.localIdOf(dl.trackId) == cur.id } == true }
            } ?: -1
        }

    private val probeOnStall = Runnable {
        if (!LocalPlayer.active.value && !SongPlayer.adPlaying && !MusicVideoController.on.value && SongPlayer.isPlayingStateOrBuffering()) {
            NetworkMonitor.probeSpotifyNow(force = true)
        }
    }

    private val fallbackOnStall = Runnable {
        if (LocalPlayer.active.value || SongPlayer.adPlaying || MusicVideoController.on.value) return@Runnable
        val curId = stuckTrackId
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return@Runnable
        if (!NetworkMonitor.online.value || SongPlayer.isPlayingStateOrBuffering()) {
            log("track $curId stuck buffering/stalled, switching to downloaded file")
            enterAutoOffline(curId, SongPlayer.currentSeekTargetOrPosition(), paused = !SongPlayer.isPlaying())
        }
    }

    fun registerContextTracks(contextUri: String, tracks: List<SongsModel>) {
        if (contextUri.isBlank() || tracks.isEmpty()) return
        synchronized(contextTracksLock) {
            contextTracksMap[OfflineModePref.canonicalKey(contextUri)] = tracks
        }
    }

    fun clearSession() {
        synchronized(contextTracksLock) {
            contextTracksMap.clear()
        }
        clearHybridState()
    }

    fun clearHybridState() {
        hybridTracks = emptyList()
        hybridContextUri = ""
        hybridContextName = ""
        hybridRange = IntRange.EMPTY
        hybridCurrentIndex = -1
        switchPending = false
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
    }

    fun markAutoOffline() {
        autoOfflineFallback = true
    }

    fun onLocalStopped() {
        autoOfflineFallback = false
        switchPending = false
        hybridRange = IntRange.EMPTY
    }

    fun startHybridPlaylist(
        ordered: List<SongsModel>,
        picked: SongsModel,
        contextName: String,
        contextUri: String,
        shuffle: Boolean = false,
        startMs: Long = 0L,
    ) {
        registerContextTracks(contextUri, ordered)
        val pickedKey = songKey(picked)
        val list = if (shuffle && ordered.size > 1) {
            listOf(picked) + ordered.filter { songKey(it) != pickedKey }.shuffled()
        } else ordered
        hybridTracks = list
        hybridContextUri = contextUri
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = contextName,
            contextUri = contextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        hybridContextName = resolvedName
        if (contextUri.isNotBlank() && resolvedName.isNotBlank()) {
            SongPlayer.registerContextName(contextUri, resolvedName)
        }
        hybridRange = IntRange.EMPTY
        switchPending = false
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
        val idx = list.indexOfFirst { songKey(it) == pickedKey }.coerceAtLeast(0)
        hybridCurrentIndex = idx
        if (isYtm(contextUri) || isYtm(pickedKey)) {
            startYtmHybridAt(idx, startMs = startMs)
        } else {
            startHybridAt(idx, startMs = startMs)
        }
    }

    fun onConnectivityChanged(nowOnline: Boolean) = main.post {
        if (!nowOnline) {
            handleWentOffline()
        } else {
            handleCameOnline()
        }
    }

    private fun handleWentOffline() {
        cancelStallWatchdog()
        val curLocal = if (LocalPlayer.active.value) LocalPlayer.current() else null
        if (LocalPlayer.active.value && curLocal != null) {
            if (curLocal.uri.scheme == YtmAudioResolver.SCHEME) {
                val ytmKey = LocalPlayer.ytmVideoIdOf(curLocal)?.let { "$YTM_PREFIX$it" }.orEmpty()
                if (ytmKey.isNotBlank() && isTrackIdDownloaded(ytmKey)) {
                    autoOfflineFallback = true
                    val pos = LocalPlayer.position()
                    log("connectivity lost during YTM stream -> local download $ytmKey at $pos ms")
                    startOfflinePlaylistAround(ytmKey, LocalPlayer.contextName, LocalPlayer.contextUri, pos, paused = !LocalPlayer.playWhenReady())
                }
            } else if (curLocal.uri.scheme == ExtensionAudio.SCHEME) {
                val curId = SongPlayer.trackIdForLocalTrack(curLocal)
                if (curId.isNotBlank() && isTrackIdDownloaded(curId)) {
                    autoOfflineFallback = true
                    val pos = SongPlayer.getCurrentPosition()
                    log("connectivity lost during ext stream -> local FLAC $curId at $pos ms")
                    startOfflinePlaylistAround(curId, LocalPlayer.contextName, LocalPlayer.contextUri, pos, paused = !SongPlayer.isPlaying())
                }
            } else if (curLocal.uri.scheme == "file" && isPartialHybridSlice()) {
                val curId = SongPlayer.trackIdForLocalTrack(curLocal)
                val pos = SongPlayer.getCurrentPosition()
                val paused = !SongPlayer.isPlaying()
                val ctx = LocalPlayer.contextUri
                val name = LocalPlayer.contextName
                hybridRange = IntRange.EMPTY
                if (curId.isNotBlank()) {
                    log("connectivity lost during hybrid slice -> expanding to all downloaded tracks in list")
                    startOfflinePlaylistAround(curId, name, ctx, pos, paused = paused)
                }
            }
            return
        }
        val curId = SongPlayer.currentTrackIdOrUri()
        if (!SongPlayer.isPlayingStateOrBuffering()) return
        val ctx = SongPlayer.currentContextUriValue()
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        if (curId.isNotBlank() && isTrackIdDownloaded(curId)) {
            val targetPos = OfflineSwitchLogic.effectiveSwitchPositionMs(
                SongPlayer.getCurrentPosition(),
                SongPlayer.activeSeekTargetMs(),
            )
            autoOfflineFallback = true
            log("connectivity lost -> local download $curId at $targetPos ms")
            startOfflinePlaylistAround(curId, name, ctx, targetPos, paused = false)
            return
        }
        val candidate = findDownloadedTracksForContext(ctx).firstOrNull() ?: return
        autoOfflineFallback = true
        log("connectivity lost on undownloaded $curId -> next download ${candidate.trackId}")
        startOfflinePlaylistAround(candidate.playbackKey, name, ctx, 0L, paused = false)
    }

    private fun handleCameOnline() {
        if (!LocalPlayer.active.value) {
            autoOfflineFallback = false
            return
        }
        if (canRestoreOnlineNow()) {
            log("connectivity restored while playing local track -> will restore Online mode on next track switch")
        }
    }

    /** Unified stall/buffering watchdog for WebView playback. */
    fun onOnlineBufferingChanged(playing: Boolean, bufferingOrStalled: Boolean, trackId: String) {
        if (LocalPlayer.active.value || SongPlayer.adPlaying || MusicVideoController.on.value || !playing || !bufferingOrStalled || trackId.isBlank()) {
            cancelStallWatchdog()
            return
        }
        if (stuckTrackId == trackId) return
        cancelStallWatchdog()
        stuckTrackId = trackId
        main.postDelayed(probeOnStall, STALL_PROBE_MS)
        if (isTrackIdDownloaded(trackId)) {
            main.postDelayed(fallbackOnStall, STALL_FALLBACK_MS)
        }
    }

    /** Intercepts seek while offline so WebView doesn't hang; returns true if handled locally. */
    fun onSeekAttempt(targetMs: Long): Boolean {
        if (LocalPlayer.active.value || OfflineStore.isOnline(Graph.app)) return false
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return false
        log("seek $targetMs ms while offline -> switching $curId to local player")
        enterAutoOffline(curId, targetMs, paused = !SongPlayer.isPlaying())
        return true
    }

    /** Called when an online seek fails to land in WebView. */
    fun onSeekUnlanded(targetMs: Long) {
        if (LocalPlayer.active.value) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isNotBlank() && isTrackIdDownloaded(curId) && !OfflineStore.isOnline(Graph.app)) {
            log("online seek unlanded on $curId -> local fallback at $targetMs ms")
            enterAutoOffline(curId, targetMs, paused = !SongPlayer.isPlaying())
            return
        }
        NetworkMonitor.probeSpotifyNow(force = true)
    }

    fun onOnlinePlayFailed(trackId: String, startMs: Long = 0L) {
        NetworkMonitor.probeSpotifyNow(force = true)
        if (trackId.isBlank() || !isTrackIdDownloaded(trackId)) return
        log("online play of $trackId failed -> falling back to downloaded file")
        enterAutoOffline(trackId, startMs)
    }

    fun onOnlineTrackChanged(trackId: String, contextUri: String): Boolean {
        if (trackId.isBlank() || !isTrackIdDownloaded(trackId)) return false
        val hybKey = OfflineModePref.canonicalKey(hybridContextUri)
        val nowKey = OfflineModePref.canonicalKey(contextUri)
        val useHybrid = hybridTracks.isNotEmpty() && hybKey.isNotBlank() &&
            (hybKey == nowKey || nowKey.isBlank()) &&
            !MusicVideoController.on.value &&
            (OfflineModePref.isPreferOffline(hybridContextUri) || !OfflineStore.isOnline(Graph.app))
        if (!useHybrid) return false
        val idx = hybridIndexFor(trackId)
        if (idx < 0) return false
        hybridCurrentIndex = idx
        val selectedList = hybridTracks
        main.post {
            val curNowKey = OfflineModePref.canonicalKey(SongPlayer.currentContextUriValue())
            // The engine can advance, pause or seek before this handoff runs.
            if (selectedList !== hybridTracks || idx != hybridCurrentIndex ||
                SongPlayer.currentTrackIdOrUri() != trackId || MusicVideoController.on.value ||
                (curNowKey.isNotBlank() && curNowKey != hybKey) ||
                LocalPlayer.active.value || !isTrackIdDownloaded(trackId)
            ) return@post
            startHybridSliceAt(idx, startMs = SongPlayer.currentSeekTargetOrPosition(), paused = !SongPlayer.isPlaying())
        }
        return true
    }

    internal fun activeHybridContextUri(): String = hybridContextUri
    internal fun activeHybridContextName(): String = hybridContextName
    internal fun isHybridActiveFor(contextUri: String): Boolean {
        if (hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        val hybKey = OfflineModePref.canonicalKey(hybridContextUri)
        val curKey = OfflineModePref.canonicalKey(contextUri)
        return curKey.isBlank() || curKey == hybKey
    }

    /**
     * Handles Previous from online Spotify playback when an Offline-mode hybrid playlist is active
     * and the previous track is downloaded locally (or differs from Spotify's ephemeral order).
     */
    fun onOnlinePrevious(currentId: String, contextUri: String): Boolean {
        if (currentId.isBlank() || hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        if (!isHybridActiveFor(contextUri) || MusicVideoController.on.value) return false
        if (!OfflineModePref.isPreferOffline(hybridContextUri) && OfflineStore.isOnline(Graph.app)) return false
        val idx = hybridIndexFor(currentId)
        val prevIdx = OfflineSwitchLogic.previousHybridIndex(
            currentIndex = idx,
            size = hybridTracks.size,
            repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
        )
        if (prevIdx < 0) return false
        val prevTrack = hybridTracks[prevIdx]
        if (!isSongDownloaded(prevTrack) && OfflineStore.isOnline(Graph.app)) {
            // Next/prev online track: keep hybrid index in sync and let Spotify handle or play directly with context preserved.
            hybridCurrentIndex = prevIdx
            if (switchPending) return true
            switchPending = true
            main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
            return true
        }
        if (switchPending) return true
        switchPending = true
        hybridCurrentIndex = prevIdx
        main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
        return true
    }

    fun onOnlineNext(currentId: String, contextUri: String): Boolean {
        if (currentId.isBlank() || hybridTracks.isEmpty() || hybridContextUri.isBlank()) return false
        if (!isHybridActiveFor(contextUri) || MusicVideoController.on.value) return false
        if (!OfflineModePref.isPreferOffline(hybridContextUri) && OfflineStore.isOnline(Graph.app)) return false
        val idx = hybridIndexFor(currentId)
        val nextIdx = OfflineSwitchLogic.nextHybridIndex(
            currentIndex = idx,
            size = hybridTracks.size,
            repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
        )
        if (nextIdx < 0) return false
        val nextTrack = hybridTracks[nextIdx]
        if (!isSongDownloaded(nextTrack) && OfflineStore.isOnline(Graph.app)) {
            hybridCurrentIndex = nextIdx
            if (switchPending) return true
            switchPending = true
            main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
            return true
        }
        if (switchPending) return true
        switchPending = true
        hybridCurrentIndex = nextIdx
        main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
        return true
    }

    fun shouldYieldLocalToEngine(isEngineBuffering: Boolean): Boolean =
        OfflineSwitchLogic.shouldYieldLocalToEngine(
            isAutoOffline = autoOfflineFallback,
            isEffectivelyOnline = OfflineStore.isOnline(Graph.app),
            isEngineBuffering = isEngineBuffering,
        )

    private fun isPlayingLocalDownloadedTrack(): Boolean =
        LocalPlayer.current()?.let {
            it.uri.scheme == "file" && !it.isRadio && OfflineStore.byLocalId(it.id) != null
        } == true

    private fun canRestoreOnlineNow(): Boolean {
        val ctx = LocalPlayer.contextUri
        return OfflineSwitchLogic.shouldRestoreOnlineOnTrackSwitch(
            isLocalDownloadedTrack = isPlayingLocalDownloadedTrack(),
            isAutoOffline = autoOfflineFallback,
            contextUri = ctx,
            isPreferOffline = OfflineModePref.isPreferOffline(ctx),
            isOnline = OfflineStore.isOnline(Graph.app),
        )
    }

    private fun restoreOnlineOnTrack(targetId: String, ctx: String, reason: String): Boolean {
        if (targetId.isBlank() || switchPending) return false
        if (OfflineSwitchLogic.isSelfManagedMixedQueueContext(ctx)) return false
        switchPending = true
        val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
        if (isYtm(targetId) || isYtm(ctx)) {
            val idx = tracks.indexOfFirst { songKey(it) == targetId }
            val name = LocalPlayer.contextName.ifBlank { SongPlayer.knownContextName(ctx) }.ifBlank { "YouTube Music" }
            val wasPlaying = LocalPlayer.playWhenReady()
            autoOfflineFallback = false
            log("restoring Online YTM mode ($reason) -> $targetId in '$ctx' (knownTracks=${tracks.size})")
            main.post {
                switchPending = false
                if (idx >= 0) {
                    YtmPlayback.playYtmSongs(tracks, idx, name, ctx, preferOffline = false, paused = !wasPlaying)
                } else {
                    val song = OfflineStore.tracks[targetId]?.let(OfflineStore::toSong) ?: LocalPlayer.current()?.let { cur ->
                        val vid = targetId.removePrefix(YTM_PREFIX)
                        SongsModel(
                            id = targetId.hashCode() and 0x7fffffff,
                            title = cur.title,
                            album = cur.album,
                            singer = cur.artist,
                            coverUri = cur.artUri.toString(),
                            url = "ytmusic:track:$vid",
                            durationMs = cur.durationMs.toInt(),
                        )
                    }
                    if (song != null) YtmPlayback.playYtmSongs(listOf(song), 0, name, ctx, preferOffline = false, paused = !wasPlaying)
                }
            }
            return true
        }
        val picked = tracks.firstOrNull { it.spotifyTrackId == targetId }
        LocalPlayer.pause()
        autoOfflineFallback = false
        log("restoring Online mode ($reason) -> $targetId in '$ctx' (knownTracks=${tracks.size})")
        main.post {
            switchPending = false
            if (picked != null) SongPlayer.playListItemOnline(picked, ctx, tracks)
            else SongPlayer.playTrackIdOnline(targetId, ctx, tracks)
        }
        return true
    }

    fun onLocalNext(currentId: String, localNextId: String): Boolean {
        val online = OfflineStore.isOnline(Graph.app) && !DataSaver.active
        val ctx = LocalPlayer.contextUri
        val ytmContext = isYtm(currentId) || isYtm(ctx)
        if (!online) {
            NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
                val idx = hybridIndexFor(currentId)
                if (idx >= 0) {
                    val repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL
                    val total = hybridTracks.size
                    val nextDlIdx = (1..total).mapNotNull { offset ->
                        val cand = idx + offset
                        when {
                            cand in hybridTracks.indices -> cand
                            repeatAll -> cand % total
                            else -> null
                        }
                    }.firstOrNull { isSongDownloaded(hybridTracks[it]) }
                    if (nextDlIdx != null) {
                        val nextTrack = hybridTracks[nextDlIdx]
                        val nextKey = songKey(nextTrack)
                        val nextIsFile = LocalPlayer.upcoming().firstOrNull()?.second?.uri?.scheme == "file"
                        if (localNextId.isBlank() || localNextId != nextKey || (ytmContext && !nextIsFile)) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = nextDlIdx
                            main.post {
                                switchPending = false
                                if (ytmContext) startYtmHybridAt(nextDlIdx, skipToDownloadedIfOffline = true) else startHybridAt(nextDlIdx, direction = +1)
                            }
                            return true
                        }
                    } else if (ytmContext) {
                        Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                        return true
                    }
                }
            }
            if (ytmContext && localNextId.isNotBlank() && !isTrackIdDownloaded(localNextId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
            val idx = tracks.indexOfFirst { songKey(it) == currentId }
            val fromCtx = if (idx >= 0) {
                tracks.getOrNull(idx + 1) ?: if (SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.firstOrNull() else null
            } else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: localNextId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "next")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridIndexFor(currentId)
            if (idx >= 0) {
                val nextIdx = if (idx < hybridTracks.lastIndex) idx + 1 else if (SongPlayer.repeatMode.value == LocalRepeat.ALL) 0 else -1
                if (nextIdx >= 0) {
                    val nextTrack = hybridTracks[nextIdx]
                    val nextKey = songKey(nextTrack)
                    if (ytmContext) {
                        val nextLocalScheme = LocalPlayer.upcoming().firstOrNull()?.second?.uri?.scheme
                        val needsFile = isSongDownloaded(nextTrack)
                        if (localNextId.isBlank() || localNextId != nextKey || (needsFile != (nextLocalScheme == "file"))) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = nextIdx
                            main.post { switchPending = false; startYtmHybridAt(nextIdx) }
                            return true
                        }
                        hybridCurrentIndex = nextIdx
                        return false
                    }
                    if (localNextId.isBlank() ||
                        localNextId != nextKey ||
                        !isSongDownloaded(nextTrack) ||
                        MusicVideoController.on.value
                    ) {
                        if (switchPending) return true
                        switchPending = true
                        hybridCurrentIndex = nextIdx
                        main.post { switchPending = false; startHybridAt(nextIdx, direction = +1) }
                        return true
                    } else {
                        hybridCurrentIndex = nextIdx
                    }
                }
            }
        }
        return false
    }

    fun onLocalPrevious(currentId: String, localPrevId: String): Boolean {
        val online = OfflineStore.isOnline(Graph.app) && !DataSaver.active
        val ctx = LocalPlayer.contextUri
        val ytmContext = isYtm(currentId) || isYtm(ctx)
        if (!online) {
            NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
                val idx = hybridIndexFor(currentId)
                if (idx >= 0) {
                    val repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL
                    val total = hybridTracks.size
                    val prevDlIdx = (1..total).mapNotNull { offset ->
                        val cand = idx - offset
                        when {
                            cand >= 0 -> cand
                            repeatAll -> (cand % total + total) % total
                            else -> null
                        }
                    }.firstOrNull { isSongDownloaded(hybridTracks[it]) }
                    if (prevDlIdx != null) {
                        val prevTrack = hybridTracks[prevDlIdx]
                        val prevKey = songKey(prevTrack)
                        if (localPrevId.isBlank() || localPrevId != prevKey) {
                            if (switchPending) return true
                            switchPending = true
                            hybridCurrentIndex = prevDlIdx
                            main.post {
                                switchPending = false
                                if (ytmContext) startYtmHybridAt(prevDlIdx, skipToDownloadedIfOffline = true) else startHybridAt(prevDlIdx, direction = -1)
                            }
                            return true
                        }
                    } else if (ytmContext) {
                        Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                        return true
                    }
                }
            }
            if (ytmContext && localPrevId.isNotBlank() && !isTrackIdDownloaded(localPrevId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
            val idx = tracks.indexOfFirst { songKey(it) == currentId }
            val fromCtx = if (idx > 0) tracks.getOrNull(idx - 1) else if (idx == 0 && SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.lastOrNull() else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: localPrevId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "previous")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridIndexFor(currentId)
            val prevIdx = if (idx > 0) idx - 1 else if (idx == 0 && SongPlayer.repeatMode.value == LocalRepeat.ALL) hybridTracks.lastIndex else -1
            if (prevIdx >= 0) {
                val prevTrack = hybridTracks[prevIdx]
                val prevKey = songKey(prevTrack)
                if (ytmContext) {
                    if (localPrevId.isBlank() || localPrevId != prevKey) {
                        if (switchPending) return true
                        switchPending = true
                        hybridCurrentIndex = prevIdx
                        main.post { switchPending = false; startYtmHybridAt(prevIdx) }
                        return true
                    }
                    hybridCurrentIndex = prevIdx
                    return false
                }
                if (localPrevId.isBlank() ||
                    localPrevId != prevKey ||
                    !isSongDownloaded(prevTrack) ||
                    MusicVideoController.on.value
                ) {
                    if (switchPending) return true
                    switchPending = true
                    hybridCurrentIndex = prevIdx
                    main.post { switchPending = false; startHybridAt(prevIdx, direction = -1) }
                    return true
                } else {
                    hybridCurrentIndex = prevIdx
                }
            }
        }
        return false
    }

    fun onLocalTrackSelected(pickedTrackId: String): Boolean {
        if (pickedTrackId.isBlank()) return false
        if (!OfflineStore.isOnline(Graph.app) || DataSaver.active) {
            NetworkMonitor.probeSpotifyNow(force = true)
            if (isYtm(pickedTrackId) && !isTrackIdDownloaded(pickedTrackId)) {
                Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
                return true
            }
            return false
        }
        if (canRestoreOnlineNow()) {
            return restoreOnlineOnTrack(pickedTrackId, LocalPlayer.contextUri, "queue-select")
        }
        return false
    }

    fun onLocalAutoAdvanced(prevTrackId: String, newTrackId: String): Boolean {
        if (newTrackId.isBlank()) return false
        if (!OfflineStore.isOnline(Graph.app) || DataSaver.active) {
            NetworkMonitor.probeSpotifyNow(force = true)
            if (hybridTracks.isNotEmpty()) hybridCurrentIndex = hybridIndexFor(newTrackId)
            return false
        }
        if (canRestoreOnlineNow()) {
            val ctx = LocalPlayer.contextUri
            val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
            val prevIdx = if (prevTrackId.isNotBlank()) tracks.indexOfFirst { songKey(it) == prevTrackId } else -1
            val fromCtx = if (prevIdx >= 0) {
                tracks.getOrNull(prevIdx + 1) ?: if (SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.firstOrNull() else null
            } else null
            val targetId = fromCtx?.let(::songKey)?.takeIf(String::isNotBlank) ?: newTrackId
            return restoreOnlineOnTrack(targetId, ctx, "auto-advance")
        }
        if (hybridTracks.isNotEmpty()) hybridCurrentIndex = hybridIndexFor(newTrackId)
        return false
    }

    fun onLocalFinished(endedTrackId: String): Boolean = onLocalNext(endedTrackId, localNextId = "")

    fun onPlaylistModeToggled(contextUri: String, contextName: String, orderedTracks: List<SongsModel>, preferOffline: Boolean) {
        registerContextTracks(contextUri, orderedTracks)
        if (contextUri.startsWith("ytmusic:")) {
            val curCtx = OfflineModePref.canonicalKey(if (LocalPlayer.active.value) LocalPlayer.contextUri else "")
            if (curCtx != OfflineModePref.canonicalKey(contextUri)) return
            val curTrack = LocalPlayer.current() ?: return
            val curVid = LocalPlayer.ytmVideoIdOf(curTrack) ?: return
            val curKey = "$YTM_PREFIX$curVid"
            if (!OfflineStore.isOnline(Graph.app) || DataSaver.active) return
            val pos = LocalPlayer.position()
            val wasPlaying = LocalPlayer.playWhenReady()
            val shuffleOn = LocalPlayer.shuffled
            val idx = orderedTracks.indexOfFirst { songKey(it) == curKey }
            if (idx < 0) return
            if (preferOffline) {
                val list = if (shuffleOn && orderedTracks.size > 1) {
                    val picked = orderedTracks[idx]
                    listOf(picked) + orderedTracks.filterIndexed { i, _ -> i != idx }.shuffled()
                } else orderedTracks
                val resolvedName = OfflineSwitchLogic.resolveContextName(
                    explicitName = contextName,
                    contextUri = contextUri,
                    knownContextName = SongPlayer::knownContextName,
                )
                hybridTracks = list
                hybridContextUri = contextUri
                hybridContextName = resolvedName
                if (contextUri.isNotBlank() && resolvedName.isNotBlank()) SongPlayer.registerContextName(contextUri, resolvedName)
                hybridRange = IntRange.EMPTY
                hybridCurrentIndex = list.indexOfFirst { songKey(it) == curKey }.coerceAtLeast(0)
                if (isTrackIdDownloaded(curKey) && curTrack.uri.scheme != "file") {
                    YtmPlayback.playYtmSongs(list, hybridCurrentIndex, resolvedName, contextUri, preferOffline = true, startMs = pos, paused = !wasPlaying)
                }
            } else {
                val resolvedName = OfflineSwitchLogic.resolveContextName(
                    explicitName = contextName,
                    contextUri = contextUri,
                    knownContextName = SongPlayer::knownContextName,
                )
                clearHybridState()
                if (curTrack.uri.scheme == "file") {
                    YtmPlayback.playYtmSongs(orderedTracks, idx, resolvedName, contextUri, preferOffline = false, startMs = pos, paused = !wasPlaying, shuffle = shuffleOn)
                }
            }
            return
        }
        val curCtx = OfflineModePref.canonicalKey(if (LocalPlayer.active.value) LocalPlayer.contextUri else SongPlayer.currentContextUriValue())
        if (curCtx != OfflineModePref.canonicalKey(contextUri)) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val wasPlaying = SongPlayer.isPlaying()
        if (preferOffline) {
            if (ConnectMirror.running) ConnectMirror.stop("offline mode is on for this list")
            val shuffleOn = SongPlayer.isShuffleOn()
            val idx = orderedTracks.indexOfFirst { it.spotifyTrackId == curId }
            if (idx < 0) return
            val list = if (shuffleOn && orderedTracks.size > 1 && idx in orderedTracks.indices) {
                val picked = orderedTracks[idx]
                listOf(picked) + orderedTracks.filterIndexed { i, _ -> i != idx }.shuffled()
            } else orderedTracks
            val resolvedName = OfflineSwitchLogic.resolveContextName(
                explicitName = contextName,
                contextUri = contextUri,
                knownContextName = SongPlayer::knownContextName,
            )
            hybridTracks = list
            hybridContextUri = contextUri
            hybridContextName = resolvedName
            if (contextUri.isNotBlank() && resolvedName.isNotBlank()) SongPlayer.registerContextName(contextUri, resolvedName)
            hybridRange = IntRange.EMPTY
            hybridCurrentIndex = list.indexOfFirst { it.spotifyTrackId == curId }.coerceAtLeast(0)
            if (!MusicVideoController.on.value && isTrackIdDownloaded(curId) &&
                (!LocalPlayer.active.value || !isPlayingLocalDownloadedTrack())
            ) {
                startHybridSliceAt(hybridCurrentIndex, startMs = pos, paused = !wasPlaying)
            }
        } else {
            val song = orderedTracks.firstOrNull { it.spotifyTrackId == curId }
            clearHybridState()
            if (song != null && LocalPlayer.active.value) {
                SongPlayer.playListItemOnline(song, contextUri, orderedTracks, startMs = pos, paused = !wasPlaying)
            } else if (LocalPlayer.active.value) {
                LocalPlayer.stop()
            }
        }
    }

    fun switchToOnlineForVideo() {
        if (!LocalPlayer.active.value || !OfflineStore.isOnline(Graph.app)) return
        if (LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) != null) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank()) return
        val pos = SongPlayer.getCurrentPosition()
        val paused = !SongPlayer.isPlaying()
        val ctx = LocalPlayer.contextUri.ifBlank { hybridContextUri }
        val name = OfflineSwitchLogic.resolveContextName(
            explicitName = LocalPlayer.contextName.ifBlank { hybridContextName },
            contextUri = ctx,
            knownContextName = SongPlayer::knownContextName,
        )
        if (ctx.isNotBlank() && name.isNotBlank()) {
            SongPlayer.registerContextName(ctx, name)
        }
        videoSwitchedFromLocal = true
        val songs = hybridTracks.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
        SongPlayer.playUriOnlineForHybrid(curId, ctx, songs, pos, paused = paused)
    }

    fun returnFromVideo() {
        if (!videoSwitchedFromLocal) return
        videoSwitchedFromLocal = false
        if (LocalPlayer.ytmVideoIdOf(LocalPlayer.current()) != null) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !isTrackIdDownloaded(curId)) return
        val ctx = SongPlayer.currentContextUriValue().ifBlank { hybridContextUri }
        if (!OfflineModePref.isPreferOffline(ctx) && OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val paused = !SongPlayer.isPlaying()
        val idx = hybridIndexFor(curId)
        if (idx >= 0) {
            hybridCurrentIndex = idx
            startHybridSliceAt(idx, startMs = pos, paused = paused)
        } else {
            startOfflinePlaylistAround(curId, SongPlayer.nowPlaying.value.contextName, ctx, pos, paused = paused)
        }
    }

    fun playDownloadedFallbackForPausedTrack(): Boolean {
        val qSongs = SongPlayer.queueSongsSnapshot()
        val curId = SongPlayer.currentTrackIdOrUri().ifBlank { qSongs.firstOrNull()?.spotifyTrackId.orEmpty() }
        val ctx = SongPlayer.currentContextUriValue().ifBlank { SongPlayer.nowPlaying.value.contextUri }
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        val startId = if (curId.isNotBlank() && isTrackIdDownloaded(curId)) curId
            else findDownloadedTracksForContext(ctx).firstOrNull()?.playbackKey
            ?: qSongs.firstOrNull { isSongDownloaded(it) }?.let { offlineTrackForSong(it)?.playbackKey ?: it.spotifyTrackId }
            ?: return false
        val startMs = if (startId == curId) SongPlayer.getCurrentPosition() else 0L
        autoOfflineFallback = true
        startOfflinePlaylistAround(startId, name, ctx, startMs, paused = false)
        return true
    }

    private fun enterAutoOffline(trackId: String, posMs: Long, paused: Boolean = false) {
        autoOfflineFallback = true
        cancelStallWatchdog()
        val ctx = SongPlayer.currentContextUriValue()
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        startOfflinePlaylistAround(trackId, name, ctx, posMs.coerceAtLeast(0L), paused = paused)
    }

    private fun cancelStallWatchdog() {
        stuckTrackId = ""
        main.removeCallbacks(probeOnStall)
        main.removeCallbacks(fallbackOnStall)
    }

    private fun startYtmHybridAt(
        index: Int,
        startMs: Long = 0L,
        paused: Boolean = false,
        skipToDownloadedIfOffline: Boolean = false,
    ) {
        val list = hybridTracks
        val target = list.getOrNull(index) ?: return
        val online = OfflineStore.isOnline(Graph.app) && !DataSaver.active
        val preferOffline = OfflineModePref.isPreferOffline(hybridContextUri)
        val resolvedIndex = if (!online && skipToDownloadedIfOffline && !isSongDownloaded(target)) {
            list.indices.firstOrNull { isSongDownloaded(list[it]) } ?: index
        } else index
        hybridCurrentIndex = resolvedIndex
        // YtmPlayback filters offline entries and translates the selected index exactly once.
        YtmPlayback.playYtmSongs(
            songs = list,
            startIndex = resolvedIndex,
            contextName = hybridContextName,
            contextUri = hybridContextUri,
            preferOffline = preferOffline,
            startMs = if (resolvedIndex == index) startMs else 0L,
            paused = paused,
        )
    }

    private fun startHybridAt(
        index: Int,
        startMs: Long = 0L,
        paused: Boolean = false,
        direction: Int = 0,
    ) {
        val list = hybridTracks
        val target = list.getOrNull(index) ?: return
        hybridCurrentIndex = index
        val id = target.spotifyTrackId
        val videoActive = MusicVideoController.on.value
        val online = OfflineStore.isOnline(Graph.app)
        val source = OfflineSwitchLogic.resolveTrackSource(
            online, preferOffline = !videoActive,
            isDownloaded = (!online || !videoActive) && id.isNotBlank() && isSongDownloaded(target),
        )
        if (source == OfflineSwitchLogic.HybridSource.LOCAL_FILE) {
            startHybridSliceAt(index, startMs = startMs, paused = paused)
            return
        }
        if (source == OfflineSwitchLogic.HybridSource.UNAVAILABLE_OFFLINE) {
            val dl = OfflineSwitchLogic.findDownloadedInDirection(
                size = list.size,
                currentIndex = index,
                direction = direction,
                repeatAll = SongPlayer.repeatMode.value == LocalRepeat.ALL,
                isDownloaded = { isSongDownloaded(list[it]) },
            )
            if (dl != null) startHybridSliceAt(dl, startMs = 0L, paused = paused)
            else Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
            return
        }
        hybridRange = IntRange.EMPTY
        SongPlayer.playListItemOnline(target, hybridContextUri, list, startMs = startMs, keepHybrid = true, paused = paused)
    }

    private fun startHybridSliceAt(index: Int, startMs: Long = 0L, paused: Boolean = false) {
        val list = hybridTracks
        hybridCurrentIndex = index
        var from = index
        while (from > 0 && isSongDownloaded(list[from - 1])) from--
        var to = index
        while (to < list.lastIndex && isSongDownloaded(list[to + 1])) to++
        hybridRange = from..to
        val slice = list.subList(from, to + 1).mapNotNull { offlineTrackForSong(it) }.map(OfflineStore::toLocalTrack)
        if (slice.isEmpty()) return
        val at = (index - from).coerceIn(0, slice.lastIndex)
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = hybridContextName,
            contextUri = hybridContextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        LocalPlayer.play(
            slice,
            at,
            shuffle = false,
            context = resolvedName.ifBlank { null },
            contextUri = hybridContextUri,
            startMs = startMs,
            paused = paused,
        )
    }

    private fun findDownloadedTracksForContext(ctx: String): List<OfflineTrack> {
        val key = OfflineModePref.canonicalKey(ctx)
        val ctxTracks = synchronized(contextTracksLock) { contextTracksMap[key] }.orEmpty()
        if (ctxTracks.isNotEmpty()) {
            val fromCtx = ctxTracks.mapNotNull { offlineTrackForSong(it) }
            if (fromCtx.isNotEmpty()) return fromCtx
        }
        val qTracks = SongPlayer.queueSongsSnapshot().mapNotNull { offlineTrackForSong(it) }
        return if (qTracks.isNotEmpty()) qTracks else OfflineStore.list().filter { !it.isEpisode }
    }

    private fun startOfflinePlaylistAround(trackId: String, contextName: String?, contextUri: String, startMs: Long, paused: Boolean) {
        val base = findDownloadedTracksForContext(contextUri).toMutableList()
        val chosen = trackIdForOfflineLookup(trackId)
        val chosenKey = chosen?.playbackKey ?: trackId
        if (chosen != null && base.none { it.playbackKey == chosenKey }) base.add(0, chosen)
        if (base.isEmpty()) return
        val at = base.indexOfFirst { it.playbackKey == chosenKey }.coerceAtLeast(0)
        val resolvedName = OfflineSwitchLogic.resolveContextName(
            explicitName = contextName,
            contextUri = contextUri,
            knownContextName = SongPlayer::knownContextName,
        )
        LocalPlayer.play(
            base.map(OfflineStore::toLocalTrack),
            at,
            shuffle = SongPlayer.isShuffleOn(),
            context = resolvedName.ifBlank { null },
            contextUri = contextUri,
            startMs = startMs,
            paused = paused,
        )
    }
}
