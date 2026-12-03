package com.music.spotui.di

import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.music.spotui.data.entity.SongsModel
import com.music.spotui.data.offline.NetworkMonitor
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.data.offline.OfflineTrack
import com.music.spotui.data.preferences.OfflineModePref
import com.music.spotui.extensions.ExtensionAudio
import com.music.spotui.video.MusicVideoController
import java.util.concurrent.ConcurrentHashMap

/** Pure state decisions for offline/online switching, covered by unit tests. */
internal object OfflineSwitchLogic {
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
     * Whether switching to the next/previous/picked track from LocalPlayer should return to
     * Spotify Online playback. True for downloaded tracks played in an Online-mode playlist
     * or via network-loss fallback; false for pure Local Files, Downloads screen, or Offline playlists.
     */
    fun shouldRestoreOnlineOnTrackSwitch(
        isLocalDownloadedTrack: Boolean,
        isAutoOffline: Boolean,
        contextUri: String,
        isPreferOffline: Boolean,
        isOnline: Boolean,
    ): Boolean {
        if (!isLocalDownloadedTrack || !isOnline) return false
        if (isPreferOffline) return false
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

    private val main = Handler(Looper.getMainLooper())
    private val contextTracksMap = ConcurrentHashMap<String, List<SongsModel>>()

    @Volatile private var hybridTracks: List<SongsModel> = emptyList()
    @Volatile private var hybridContextUri: String = ""
    @Volatile private var hybridContextName: String = ""
    @Volatile var autoOfflineFallback: Boolean = false
        private set
    @Volatile private var videoSwitchedFromLocal = false
    @Volatile private var stuckTrackId: String = ""

    private fun log(msg: String) = app.myspoti.host.android.Logbook.log("$TAG: $msg")

    private val probeOnStall = Runnable {
        if (!LocalPlayer.active.value && SongPlayer.isPlayingStateOrBuffering()) {
            NetworkMonitor.probeSpotifyNow(force = true)
        }
    }

    private val fallbackOnStall = Runnable {
        if (LocalPlayer.active.value) return@Runnable
        val curId = stuckTrackId
        if (curId.isBlank() || !OfflineStore.isDownloaded(curId)) return@Runnable
        if (!NetworkMonitor.online.value || SongPlayer.isPlayingStateOrBuffering()) {
            log("track $curId stuck buffering/stalled, switching to downloaded file")
            enterAutoOffline(curId, SongPlayer.currentSeekTargetOrPosition())
        }
    }

    fun registerContextTracks(contextUri: String, tracks: List<SongsModel>) {
        if (contextUri.isBlank() || tracks.isEmpty()) return
        contextTracksMap[OfflineModePref.canonicalKey(contextUri)] = tracks
    }

    fun clearHybridState() {
        hybridTracks = emptyList()
        hybridContextUri = ""
        hybridContextName = ""
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
    }

    fun markAutoOffline() {
        autoOfflineFallback = true
    }

    fun onLocalStopped() {
        autoOfflineFallback = false
    }

    fun startHybridPlaylist(
        ordered: List<SongsModel>,
        picked: SongsModel,
        contextName: String,
        contextUri: String,
        shuffle: Boolean = false,
        startMs: Long = 0L,
    ) {
        val list = if (shuffle && ordered.size > 1) {
            listOf(picked) + ordered.filter { it.spotifyTrackId != picked.spotifyTrackId }.shuffled()
        } else ordered
        hybridTracks = list
        hybridContextUri = contextUri
        hybridContextName = contextName
        autoOfflineFallback = false
        videoSwitchedFromLocal = false
        cancelStallWatchdog()
        val idx = list.indexOfFirst { it.spotifyTrackId == picked.spotifyTrackId }.coerceAtLeast(0)
        startHybridAt(idx, startMs = startMs)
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
            if (curLocal.uri.scheme == ExtensionAudio.SCHEME) {
                val curId = SongPlayer.trackIdForLocalTrack(curLocal)
                if (curId.isNotBlank() && OfflineStore.isDownloaded(curId)) {
                    autoOfflineFallback = true
                    val pos = SongPlayer.getCurrentPosition()
                    log("connectivity lost during ext stream -> local FLAC $curId at $pos ms")
                    startOfflinePlaylistAround(curId, LocalPlayer.contextName, LocalPlayer.contextUri, pos, paused = !SongPlayer.isPlaying())
                }
            }
            return
        }
        val curId = SongPlayer.currentTrackIdOrUri()
        if (!SongPlayer.isPlayingStateOrBuffering() && curId.isBlank()) return
        val ctx = SongPlayer.currentContextUriValue()
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        if (curId.isNotBlank() && OfflineStore.isDownloaded(curId)) {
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
        if (SongPlayer.isBuffering || !SongPlayer.isPlaying()) {
            autoOfflineFallback = true
            log("connectivity lost on undownloaded $curId -> next download ${candidate.trackId}")
            startOfflinePlaylistAround(candidate.trackId, name, ctx, 0L, paused = false)
        }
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
        if (LocalPlayer.active.value || !playing || !bufferingOrStalled || trackId.isBlank()) {
            cancelStallWatchdog()
            return
        }
        if (stuckTrackId == trackId) return
        cancelStallWatchdog()
        stuckTrackId = trackId
        main.postDelayed(probeOnStall, STALL_PROBE_MS)
        if (OfflineStore.isDownloaded(trackId)) {
            main.postDelayed(fallbackOnStall, STALL_FALLBACK_MS)
        }
    }

    /** Intercepts seek while offline so WebView doesn't hang; returns true if handled locally. */
    fun onSeekAttempt(targetMs: Long): Boolean {
        if (LocalPlayer.active.value || OfflineStore.isOnline(Graph.app)) return false
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !OfflineStore.isDownloaded(curId)) return false
        log("seek $targetMs ms while offline -> switching $curId to local player")
        enterAutoOffline(curId, targetMs)
        return true
    }

    /** Called when an online seek fails to land in WebView. */
    fun onSeekUnlanded(targetMs: Long) {
        if (LocalPlayer.active.value) return
        NetworkMonitor.probeSpotifyNow(force = true)
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isNotBlank() && OfflineStore.isDownloaded(curId) && !OfflineStore.isOnline(Graph.app)) {
            log("online seek unlanded on $curId -> local fallback at $targetMs ms")
            enterAutoOffline(curId, targetMs)
        }
    }

    fun onOnlinePlayFailed(trackId: String) {
        NetworkMonitor.probeSpotifyNow(force = true)
        if (trackId.isBlank() || !OfflineStore.isDownloaded(trackId)) return
        log("online play of $trackId failed -> falling back to downloaded file")
        enterAutoOffline(trackId, 0L)
    }

    fun onOnlineTrackChanged(trackId: String, contextUri: String, playing: Boolean): Boolean {
        if (!playing || trackId.isBlank() || !OfflineStore.isDownloaded(trackId)) return false
        val hybKey = OfflineModePref.canonicalKey(hybridContextUri)
        val nowKey = OfflineModePref.canonicalKey(contextUri)
        val useHybrid = hybridTracks.isNotEmpty() && hybKey.isNotBlank() && hybKey == nowKey &&
            !MusicVideoController.on.value &&
            (OfflineModePref.isPreferOffline(contextUri) || !OfflineStore.isOnline(Graph.app))
        if (!useHybrid) return false
        val idx = hybridTracks.indexOfFirst { it.spotifyTrackId == trackId }
        if (idx < 0) return false
        main.post { startHybridSliceAt(idx, startMs = 0L) }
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
        if (targetId.isBlank()) return false
        val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
        val picked = tracks.firstOrNull { it.spotifyTrackId == targetId }
        LocalPlayer.pause()
        autoOfflineFallback = false
        log("restoring Online mode ($reason) -> $targetId in '$ctx' (knownTracks=${tracks.size})")
        main.post {
            if (picked != null) SongPlayer.playListItemOnline(picked, ctx, tracks)
            else SongPlayer.playTrackIdOnline(targetId, ctx, tracks)
        }
        return true
    }

    fun onLocalNext(currentId: String, localNextId: String): Boolean {
        val online = OfflineStore.isOnline(Graph.app)
        if (!online) {
            NetworkMonitor.probeSpotifyNow(force = true)
            return false
        }
        val ctx = LocalPlayer.contextUri
        if (canRestoreOnlineNow()) {
            val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
            val idx = tracks.indexOfFirst { it.spotifyTrackId == currentId }
            val fromCtx = if (idx >= 0) {
                tracks.getOrNull(idx + 1) ?: if (SongPlayer.repeatMode.value == LocalRepeat.ALL) tracks.firstOrNull() else null
            } else null
            val targetId = fromCtx?.spotifyTrackId?.takeIf(String::isNotBlank) ?: localNextId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "next")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridTracks.indexOfFirst { it.spotifyTrackId == currentId }
            if (idx >= 0) {
                val nextIdx = if (idx < hybridTracks.lastIndex) idx + 1 else if (SongPlayer.repeatMode.value == LocalRepeat.ALL) 0 else -1
                if (nextIdx >= 0) {
                    val nextTrack = hybridTracks[nextIdx]
                    if (localNextId.isBlank() ||
                        localNextId != nextTrack.spotifyTrackId ||
                        !OfflineStore.isDownloaded(nextTrack.spotifyTrackId) ||
                        MusicVideoController.on.value
                    ) {
                        main.post { startHybridAt(nextIdx) }
                        return true
                    }
                }
            }
        }
        return false
    }

    fun onLocalPrevious(currentId: String, localPrevId: String): Boolean {
        val online = OfflineStore.isOnline(Graph.app)
        if (!online) {
            NetworkMonitor.probeSpotifyNow(force = true)
            return false
        }
        val ctx = LocalPlayer.contextUri
        if (canRestoreOnlineNow()) {
            val tracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
            val idx = tracks.indexOfFirst { it.spotifyTrackId == currentId }
            val fromCtx = if (idx > 0) tracks.getOrNull(idx - 1) else null
            val targetId = fromCtx?.spotifyTrackId?.takeIf(String::isNotBlank) ?: localPrevId
            if (targetId.isNotBlank()) return restoreOnlineOnTrack(targetId, ctx, "previous")
        }
        if (hybridTracks.isNotEmpty() && OfflineModePref.canonicalKey(ctx) == OfflineModePref.canonicalKey(hybridContextUri)) {
            val idx = hybridTracks.indexOfFirst { it.spotifyTrackId == currentId }
            if (idx > 0) {
                val prevTrack = hybridTracks[idx - 1]
                if (localPrevId.isBlank() ||
                    localPrevId != prevTrack.spotifyTrackId ||
                    !OfflineStore.isDownloaded(prevTrack.spotifyTrackId) ||
                    MusicVideoController.on.value
                ) {
                    main.post { startHybridAt(idx - 1) }
                    return true
                }
            }
        }
        return false
    }

    fun onLocalTrackSelected(pickedTrackId: String): Boolean {
        if (pickedTrackId.isBlank()) return false
        if (!OfflineStore.isOnline(Graph.app)) {
            NetworkMonitor.probeSpotifyNow(force = true)
            return false
        }
        if (canRestoreOnlineNow()) {
            return restoreOnlineOnTrack(pickedTrackId, LocalPlayer.contextUri, "queue-select")
        }
        return false
    }

    fun onLocalAutoAdvanced(newTrackId: String): Boolean {
        if (newTrackId.isBlank()) return false
        if (!OfflineStore.isOnline(Graph.app)) {
            NetworkMonitor.probeSpotifyNow(force = true)
            return false
        }
        if (canRestoreOnlineNow()) {
            return restoreOnlineOnTrack(newTrackId, LocalPlayer.contextUri, "auto-advance")
        }
        return false
    }

    fun onLocalFinished(endedTrackId: String): Boolean = onLocalNext(endedTrackId, localNextId = "")

    fun onPlaylistModeToggled(contextUri: String, contextName: String, orderedTracks: List<SongsModel>, preferOffline: Boolean) {
        registerContextTracks(contextUri, orderedTracks)
        val curCtx = OfflineModePref.canonicalKey(LocalPlayer.contextUri.ifBlank { SongPlayer.currentContextUriValue() })
        if (curCtx != OfflineModePref.canonicalKey(contextUri)) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val wasPlaying = SongPlayer.isPlaying()
        if (preferOffline) {
            hybridTracks = orderedTracks
            hybridContextUri = contextUri
            hybridContextName = contextName
            if (!MusicVideoController.on.value && !LocalPlayer.active.value && OfflineStore.isDownloaded(curId)) {
                val idx = orderedTracks.indexOfFirst { it.spotifyTrackId == curId }.coerceAtLeast(0)
                startHybridSliceAt(idx, startMs = pos, paused = !wasPlaying)
            }
        } else {
            clearHybridState()
            if (LocalPlayer.active.value) {
                val song = orderedTracks.firstOrNull { it.spotifyTrackId == curId } ?: return
                SongPlayer.playListItemOnline(song, contextUri, orderedTracks, startMs = pos)
            }
        }
    }

    fun switchToOnlineForVideo() {
        if (!LocalPlayer.active.value || !OfflineStore.isOnline(Graph.app)) return
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank()) return
        val pos = SongPlayer.getCurrentPosition()
        val ctx = LocalPlayer.contextUri.ifBlank { hybridContextUri }
        videoSwitchedFromLocal = true
        val songs = hybridTracks.ifEmpty { contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty() }
        SongPlayer.playUriOnlineForHybrid(curId, ctx, songs, pos)
    }

    fun returnFromVideo() {
        if (!videoSwitchedFromLocal) return
        videoSwitchedFromLocal = false
        val curId = SongPlayer.currentTrackIdOrUri()
        if (curId.isBlank() || !OfflineStore.isDownloaded(curId)) return
        val ctx = SongPlayer.currentContextUriValue().ifBlank { hybridContextUri }
        if (!OfflineModePref.isPreferOffline(ctx) && OfflineStore.isOnline(Graph.app)) return
        val pos = SongPlayer.getCurrentPosition()
        val paused = !SongPlayer.isPlaying()
        val idx = hybridTracks.indexOfFirst { it.spotifyTrackId == curId }
        if (idx >= 0) startHybridSliceAt(idx, startMs = pos, paused = paused)
        else startOfflinePlaylistAround(curId, SongPlayer.nowPlaying.value.contextName, ctx, pos, paused = paused)
    }

    fun playDownloadedFallbackForPausedTrack(): Boolean {
        val qSongs = SongPlayer.queueSongsSnapshot()
        val curId = SongPlayer.currentTrackIdOrUri().ifBlank { qSongs.firstOrNull()?.spotifyTrackId.orEmpty() }
        val ctx = SongPlayer.currentContextUriValue().ifBlank { SongPlayer.nowPlaying.value.contextUri }
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        val startId = if (curId.isNotBlank() && OfflineStore.isDownloaded(curId)) curId
            else findDownloadedTracksForContext(ctx).firstOrNull()?.trackId
            ?: qSongs.firstOrNull { OfflineStore.isDownloaded(it.spotifyTrackId) }?.spotifyTrackId
            ?: return false
        val startMs = if (startId == curId) SongPlayer.getCurrentPosition() else 0L
        autoOfflineFallback = true
        startOfflinePlaylistAround(startId, name, ctx, startMs, paused = false)
        return true
    }

    private fun enterAutoOffline(trackId: String, posMs: Long) {
        autoOfflineFallback = true
        cancelStallWatchdog()
        val ctx = SongPlayer.currentContextUriValue()
        val name = SongPlayer.nowPlaying.value.contextName.ifBlank { SongPlayer.knownContextName(ctx) }
        startOfflinePlaylistAround(trackId, name, ctx, posMs.coerceAtLeast(0L), paused = false)
    }

    private fun cancelStallWatchdog() {
        stuckTrackId = ""
        main.removeCallbacks(probeOnStall)
        main.removeCallbacks(fallbackOnStall)
    }

    private fun startHybridAt(index: Int, startMs: Long = 0L, paused: Boolean = false) {
        val list = hybridTracks
        val target = list.getOrNull(index) ?: return
        val id = target.spotifyTrackId
        val videoActive = MusicVideoController.on.value
        val online = OfflineStore.isOnline(Graph.app)
        if (!videoActive && id.isNotBlank() && OfflineStore.isDownloaded(id)) {
            startHybridSliceAt(index, startMs = startMs, paused = paused)
            return
        }
        if (!online) {
            val dl = list.indices.firstOrNull { OfflineStore.isDownloaded(list[it].spotifyTrackId) }
            if (dl != null) startHybridSliceAt(dl, startMs = 0L, paused = paused)
            else Toast.makeText(Graph.app, app.myspoti.engine.R.string.offline_track_not_downloaded, Toast.LENGTH_SHORT).show()
            return
        }
        SongPlayer.playListItemOnline(target, hybridContextUri, list, startMs = startMs, keepHybrid = true)
    }

    private fun startHybridSliceAt(index: Int, startMs: Long = 0L, paused: Boolean = false) {
        val list = hybridTracks
        var from = index
        while (from > 0 && OfflineStore.isDownloaded(list[from - 1].spotifyTrackId)) from--
        var to = index
        while (to < list.lastIndex && OfflineStore.isDownloaded(list[to + 1].spotifyTrackId)) to++
        val slice = list.subList(from, to + 1).mapNotNull { OfflineStore.tracks[it.spotifyTrackId] }.map(OfflineStore::toLocalTrack)
        if (slice.isEmpty()) return
        val at = (index - from).coerceIn(0, slice.lastIndex)
        LocalPlayer.play(slice, at, shuffle = false, context = hybridContextName, contextUri = hybridContextUri, startMs = startMs, paused = paused)
    }

    private fun findDownloadedTracksForContext(ctx: String): List<OfflineTrack> {
        val ctxTracks = contextTracksMap[OfflineModePref.canonicalKey(ctx)].orEmpty()
        if (ctxTracks.isNotEmpty()) {
            val fromCtx = ctxTracks.mapNotNull { OfflineStore.tracks[it.spotifyTrackId] }
            if (fromCtx.isNotEmpty()) return fromCtx
        }
        val qTracks = SongPlayer.queueSongsSnapshot().mapNotNull { OfflineStore.tracks[it.spotifyTrackId] }
        return if (qTracks.isNotEmpty()) qTracks else OfflineStore.list()
    }

    private fun startOfflinePlaylistAround(trackId: String, contextName: String?, contextUri: String, startMs: Long, paused: Boolean) {
        val base = findDownloadedTracksForContext(contextUri).toMutableList()
        val chosen = OfflineStore.tracks[trackId]
        if (chosen != null && base.none { it.trackId == trackId }) base.add(0, chosen)
        if (base.isEmpty()) return
        val at = base.indexOfFirst { it.trackId == trackId }.coerceAtLeast(0)
        LocalPlayer.play(base.map(OfflineStore::toLocalTrack), at, context = contextName?.ifBlank { null }, contextUri = contextUri, startMs = startMs, paused = paused)
    }
}
