package com.music.spotui.video

import app.myspoti.host.android.Logbook
import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import app.myspoti.host.android.MyspotiRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolved clip state for a track. Pure Kotlin model with no Android or ExoPlayer types,
 * shared across [ClipResolver] and [PlayerMediaSession].
 */
sealed interface ClipState {
    data object Idle : ClipState
    data object Searching : ClipState
    data class Ready(
        val trackId: String,
        val videoUrl: String,
        val map: AudioAlign.TimeMap,
        val mapComplete: Boolean = false,
        val refinementToken: String? = null,
    ) : ClipState
    data object Unavailable : ClipState
}

/**
 * Testable seam isolating music-video discovery, [AudioAlign] timing alignment, and
 * time-map caching from [PlayerMediaSession] and ExoPlayer playback.
 */
interface ClipResolver {
    /** Fast in-memory cached result (or `null` if unknown / expired). */
    fun recentAnswer(trackId: String): ClipState?

    /**
     * Loads from disk cache or resolves the official clip & time map for [trackId].
     * Returns `null` on transient network/decoding errors (eligible for retry after cooldown).
     */
    suspend fun resolve(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        requestId: Long,
    ): ClipState?

    /**
     * Runs full-track audio alignment refinement for [ready] and persists the complete map.
     * Returns the refined [ClipState.Ready] or `null` if refinement could not improve the map.
     */
    suspend fun refine(
        ready: ClipState.Ready,
        title: String,
        artist: String,
        durationMs: Long,
    ): ClipState.Ready?

    /** Releases retained temporary audio files for cancelled or superseded lookups. */
    fun discardRetained(token: String? = null, requestId: Long? = null)

    /** Clears in-memory session answers (e.g. on sign-out). */
    fun clearMemory()

    /** Prunes expired cache and orphaned temp files on storage. */
    fun housekeeping() {}
}

/**
 * Production [ClipResolver] backed by [YouTubeSource], [AudioAlign], and disk JSON cache.
 */
internal class YouTubeClipResolver(
    private val appContext: Context,
    private val ioScope: CoroutineScope,
) : ClipResolver {

    private data class Retained(val requestId: Long, val files: RefinementFiles)
    private class Recent(val state: ClipState, val at: Long)

    private val cacheLock = Any()
    private val inFlightResolves = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<ClipState?>>()
    private val refineLock = Mutex()
    private val retained = ConcurrentHashMap<String, Retained>()

    private val cacheDir: File by lazy {
        appContext.filesDir.listFiles { f ->
            f.isDirectory && f.name.startsWith("music_videos") && f.name != CACHE_DIR
        }?.forEach { it.deleteRecursively() }
        File(appContext.filesDir, CACHE_DIR)
    }

    private fun cacheFile(trackId: String) =
        File(cacheDir, "${trackId.replace(':', '_')}.json").also { it.parentFile?.mkdirs() }

    private val recent = object : LinkedHashMap<String, Recent>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Recent>) = size > RECENT_MAX
    }

    override fun recentAnswer(trackId: String): ClipState? = synchronized(cacheLock) {
        val r = recent[trackId] ?: return@synchronized null
        if (r.state is ClipState.Unavailable && System.currentTimeMillis() - r.at >= NONE_TTL_MS) {
            recent.remove(trackId)
            null
        } else {
            r.state
        }
    }

    private fun remember(trackId: String, s: ClipState, at: Long = System.currentTimeMillis()) {
        if (s !is ClipState.Ready && s !is ClipState.Unavailable) return
        synchronized(cacheLock) {
            recent[trackId] = Recent(if (s is ClipState.Ready) s.copy(refinementToken = null) else s, at)
        }
    }

    // Older YTM entries can point to an unrelated title-search result. Version 5 also
    // replaces cached partial maps with provider segment maps where they are safe.
    private fun matchRules(trackId: String) = if (trackId.startsWith("ytm:")) 5 else MATCH_RULES

    private fun readCache(trackId: String): ClipState? = synchronized(cacheLock) {
        recentAnswer(trackId)?.let { return@synchronized it }
        runCatching {
            val f = cacheFile(trackId)
            if (!f.exists()) return@runCatching null
            val o = JSONObject(f.readText())
            if (System.currentTimeMillis() - f.lastModified() > 86_400_000L) {
                f.setLastModified(System.currentTimeMillis())
            }
            if (o.optBoolean("none")) {
                return@runCatching if (o.optInt("rules") >= matchRules(trackId) &&
                    System.currentTimeMillis() - o.optLong("at") < NONE_TTL_MS
                ) {
                    ClipState.Unavailable.also { remember(trackId, it, o.optLong("at")) }
                } else {
                    null
                }
            }
            if (o.optInt("rules") < matchRules(trackId)) return@runCatching null
            val score = o.getDouble("score")
            require(score.isFinite() && score >= MIN_SCORE)
            val jsonSegments = o.getJSONArray("segments")
            val segments = (0 until jsonSegments.length()).map { i ->
                val s = jsonSegments.getJSONObject(i)
                AudioAlign.Segment(s.getLong("from"), s.getLong("to"), s.getLong("offset"))
            }
            require(segments.isNotEmpty())
            require(segments.all { it.songStartMs >= 0 && it.songEndMs > it.songStartMs })
            require(segments.zipWithNext().all { (a, b) -> a.songEndMs <= b.songStartMs })
            ClipState.Ready(
                trackId = trackId,
                videoUrl = o.getString("video"),
                map = AudioAlign.TimeMap(segments, score),
                mapComplete = o.optBoolean("complete"),
            ).also { remember(trackId, it) }
        }.getOrElse {
            Log.w(TAG, "Ignoring invalid music video cache: ${it.javaClass.simpleName}")
            null
        }
    }

    private fun writeCache(trackId: String, s: ClipState) {
        synchronized(cacheLock) {
            val o = JSONObject()
            when (s) {
                is ClipState.Ready -> {
                    o.put("video", s.videoUrl)
                        .put("score", s.map.score)
                        .put("complete", s.mapComplete)
                        .put("rules", matchRules(trackId))
                    o.put("segments", JSONArray().apply {
                        s.map.segments.forEach {
                            put(JSONObject().put("from", it.songStartMs).put("to", it.songEndMs).put("offset", it.offsetMs))
                        }
                    })
                }
                else -> o.put("none", true).put("at", System.currentTimeMillis()).put("rules", matchRules(trackId))
            }
            runCatching {
                val file = AtomicFile(cacheFile(trackId))
                val stream = file.startWrite()
                try {
                    stream.write(o.toString().toByteArray(Charsets.UTF_8))
                    file.finishWrite(stream)
                } catch (t: Throwable) {
                    file.failWrite(stream)
                    throw t
                }
            }
            remember(trackId, s)
        }
    }

    override fun housekeeping() {
        val now = System.currentTimeMillis()
        appContext.cacheDir.listFiles { f ->
            f.isFile &&
                (f.name.startsWith("mv_ref_") || f.name.startsWith("mv_cand_") || f.name.startsWith("mv_full_")) &&
                now - f.lastModified() > TMP_MAX_AGE_MS
        }?.forEach { it.delete() }
        synchronized(cacheLock) {
            val kept = (cacheDir.listFiles() ?: return).filter { f ->
                val expired = !f.isFile || now - f.lastModified() > KEEP_MS || (f.name.endsWith(".json") && runCatching {
                    JSONObject(f.readText()).let { it.optBoolean("none") && now - it.optLong("at") >= NONE_TTL_MS }
                }.getOrDefault(false))
                if (expired && f.isFile) f.delete()
                !expired
            }
            kept.sortedByDescending { it.lastModified() }.drop(KEEP_FILES).forEach { it.delete() }
        }
    }

    override suspend fun resolve(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        requestId: Long,
    ): ClipState? {
        readCache(trackId)?.let { return it }
        // Coalesce duplicate lookups per trackId without blocking active tracks behind unrelated prefetches.
        while (true) {
            inFlightResolves[trackId]?.let { existing ->
                val result = runCatching { existing.await() }.getOrNull()
                if (result != null || readCache(trackId) != null) return result ?: readCache(trackId)
                if (!existing.isActive) inFlightResolves.remove(trackId, existing) else return null
            }
            val created = kotlinx.coroutines.CompletableDeferred<ClipState?>()
            if (inFlightResolves.putIfAbsent(trackId, created) == null) {
                try {
                    val resolved = recentAnswer(trackId) ?: run {
                        val out = if (trackId.startsWith("ytm:")) {
                            try {
                                resolveYtm(trackId.removePrefix("ytm:"), trackId, title, artist, durationMs, requestId)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                currentCoroutineContext().ensureActive()
                                Logbook.log("clip: resolution failed ${e.javaClass.simpleName}")
                                null
                            }
                        } else {
                            resolveSpotify(trackId, title, artist, durationMs, requestId)
                        }
                        if (out != null && !(trackId.startsWith("ytm:") && out is ClipState.Unavailable)) {
                            writeCache(trackId, out)
                        }
                        out
                    }
                    created.complete(resolved)
                    return resolved
                } catch (t: Throwable) {
                    created.completeExceptionally(t)
                    throw t
                } finally {
                    inFlightResolves.remove(trackId, created)
                }
            }
        }
    }

    private suspend fun resolveYtm(
        videoId: String,
        trackKey: String,
        title: String,
        artist: String,
        durationMs: Long,
        requestId: Long,
    ): ClipState? {
        val url = "https://www.youtube.com/watch?v=$videoId"
        fun direct(): ClipState.Ready {
            val map = AudioAlign.TimeMap(listOf(AudioAlign.Segment(0L, Long.MAX_VALUE, 0L)), 1.0)
            return ClipState.Ready(trackKey, url, map, mapComplete = true)
        }

        // A video row already identifies the media. No title search, storyboard
        // download or audio analysis is needed to play its own picture.
        val known = app.myspoti.ytmusic.YtmParse.knownVideoType(videoId)
        val type = known ?: withTimeoutOrNull(1_500L) {
            runInterruptible(Dispatchers.IO) { YouTubeSource.musicVideoType(url) }
        }
        when (type) {
            "MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC" -> {
                Logbook.log("clip: metadata=video fromPlaylist=${known != null}")
                return direct()
            }
            "MUSIC_VIDEO_TYPE_ATV" -> Unit
            else -> {
                // Older saved rows can have no type at all. Use full info() so previewFrames is available for isStatic().
                val info = runInterruptible(Dispatchers.IO) { YouTubeSource.info(url) }
                if (info.videoOnlyStreams.isEmpty()) return ClipState.Unavailable
                val still = withTimeoutOrNull(1_200L) {
                    runInterruptible(Dispatchers.IO) { YouTubeSource.isStatic(info) }
                }
                return when (still) {
                    false -> direct()
                    true -> ClipState.Unavailable
                    null -> null
                }
            }
        }
        // Only a provider-linked alternate is allowed first for an audio-only row.
        val panel = withTimeoutOrNull(6_000L) {
            runCatching { com.music.spotui.di.YtmSessionManager.api.next(videoId) }.getOrNull()
        }
        val paired = panel?.let { app.myspoti.ytmusic.YtmParse.linkedClip(videoId, it, durationMs) }
        Logbook.log("clip: metadata=audio paired=${paired != null} segments=${paired?.segments?.size ?: 0}")
        if (paired == null) {
            // When YTM has no counterpart link (e.g. standalone ATV tracks), fall back to verified clip search.
            if (title.isNotBlank() && artist.isNotBlank()) {
                return resolveYtmFallbackClip(trackKey, url, title, artist, durationMs, requestId)
            }
            return if (panel == null) null else ClipState.Unavailable
        }
        val companionUrl = "https://www.youtube.com/watch?v=${paired.videoId}"
        // The provider map is authoritative and needs no audio downloads; only an absent or
        // unsafe map falls through to the existing pairwise alignment.
        ytmProviderReady(trackKey, companionUrl, paired.segments)?.let { ready ->
            Logbook.log("clip: provider map segments=${ready.map.segments.size}")
            return ready
        }
        // No safe provider map: keep the existing pairwise alignment. It decodes bounded
        // prefixes, but its range downloader still reads whole streams (left unchanged).
        // Different edits can have different intros. Align only this one pair.
        val files = RefinementFiles.empty(appContext.cacheDir)
        var retainedForRefinement = false
        try {
            val map = coroutineScope {
                suspend fun features(source: String, file: File, seconds: Int) = withContext(Dispatchers.IO) {
                    downloadAudioFile(source, file, nativeYtm = true)
                    runInterruptible { AudioAlign.features(AudioAlign.decode(file, seconds)) }
                }
                val reference = async { features(url, files.reference, 45) }
                val candidate = features(companionUrl, files.candidate, 100)
                withContext(Dispatchers.Default) { AudioAlign.align(reference.await(), candidate) }
            }
            if (map.score < MIN_SCORE || map.segments.isEmpty()) return ClipState.Unavailable
            val id = files.reference.name
            retained[id] = Retained(requestId, files)
            retainedForRefinement = true
            return ClipState.Ready(trackKey, companionUrl, map, refinementToken = id)
        } finally {
            if (!retainedForRefinement) files.close()
        }
    }

    private suspend fun resolveYtmFallbackClip(
        trackKey: String,
        referenceUrl: String,
        title: String,
        artist: String,
        durationMs: Long,
        requestId: Long,
    ): ClipState? = coroutineScope {
        val token = UUID.randomUUID().toString()
        val refFile = File(appContext.cacheDir, "mv_ref_${trackKey.replace(':', '_')}_$token")
        val candidateFiles = mutableListOf<File>()
        try {
            val candidates = withContext(Dispatchers.IO) {
                runCatching { YouTubeSource.videoCandidates(title, artist, durationMs) }.getOrDefault(emptyList())
            }.filter { it.url != referenceUrl }.take(5)
            if (candidates.isEmpty()) return@coroutineScope ClipState.Unavailable
            val referenceFeatures = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                downloadAudioFile(referenceUrl, refFile, nativeYtm = true)
                runInterruptible { AudioAlign.features(AudioAlign.decode(refFile, 45)) }
            }
            val result = firstVerifiedClip(
                candidates,
                accepts = { it == "MUSIC_VIDEO_TYPE_OMV" || it == "MUSIC_VIDEO_TYPE_UGC" },
                classify = { c -> withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.musicVideoType(c.url) } } },
                verify = { c ->
                    val candFile = File(appContext.cacheDir, "mv_cand_${trackKey.replace(':', '_')}_${candidateFiles.size}_$token")
                    candidateFiles.add(candFile)
                    try {
                        // Use full info() so isUploaderVerified (isTrustedClip) and previewFrames (isStatic) are populated.
                        val info = withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.info(c.url) } }
                        val trusted = YouTubeSource.isTrustedClip(info, artist, spotifyHasVideo = false)
                        val still = if (trusted) withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.isStatic(info) } } else false
                        when {
                            !trusted -> ClipVerification<ClipState>()
                            still == true -> ClipVerification<ClipState>()
                            still == null -> ClipVerification<ClipState>(failed = true)
                            else -> {
                                referenceFeatures.start()
                                downloadAudioFile(c.url, candFile, nativeYtm = true)
                                val candidate = withContext(Dispatchers.Default) {
                                    runInterruptible { AudioAlign.features(AudioAlign.decode(candFile, 100)) }
                                }
                                val reference = referenceFeatures.await()
                                val map = withContext(Dispatchers.Default) {
                                    AudioAlign.align(reference, candidate)
                                }
                                if (map.score >= MIN_SCORE && map.segments.isNotEmpty()) {
                                    val files = RefinementFiles.retain(refFile, candFile, appContext.cacheDir)
                                    val id = files?.reference?.name
                                    if (files != null && id != null) retained[id] = Retained(requestId, files)
                                    Logbook.log("clip: ytm_fallback_matched score=${"%.2f".format(map.score)}")
                                    ClipVerification(ClipState.Ready(trackKey, c.url, map, refinementToken = id))
                                } else {
                                    ClipVerification<ClipState>()
                                }
                            }
                        }
                    } catch (t: CancellationException) {
                        throw t
                    } catch (_: Throwable) {
                        currentCoroutineContext().ensureActive()
                        ClipVerification<ClipState>(failed = true)
                    } finally {
                        candFile.delete()
                    }
                },
            )
            referenceFeatures.cancel()
            result.value ?: if (result.failed) null else ClipState.Unavailable
        } finally {
            refFile.delete()
            candidateFiles.forEach { it.delete() }
        }
    }

    private suspend fun resolveSpotify(
        trackId: String,
        title: String,
        artist: String,
        durationMs: Long,
        requestId: Long,
    ): ClipState? = coroutineScope {
        val t0 = SystemClock.elapsedRealtime()
        val token = UUID.randomUUID().toString()
        val refFile = File(appContext.cacheDir, "mv_ref_${trackId}_$token")
        val candidateFiles = mutableListOf<File>()
        try {
            coroutineScope {
                val song = async(Dispatchers.IO) {
                    runInterruptible { YouTubeSource.findSong(title, artist, durationMs) ?: YouTubeSource.findAudio(title, artist, durationMs) }
                }
                val spotifyHasVideo = async(Dispatchers.IO) {
                    withTimeoutOrNull(4_000) {
                        runCatching { MyspotiRuntime.api.catalog.track("spotify:track:$trackId").hasVideo }.getOrNull()
                    } ?: false
                }
                val candidates = withContext(Dispatchers.IO) {
                    YouTubeSource.videoCandidates(title, artist, durationMs)
                }.take(6)
                val referenceFeatures = async(Dispatchers.Default, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    val reference = song.await() ?: error("No reference audio")
                    downloadAudioFile(reference.url, refFile)
                    runInterruptible { AudioAlign.features(AudioAlign.decode(refFile, 45)) }
                }
                // Start classification immediately and await the Spotify flag only when needed.
                val result = firstVerifiedClip(
                    candidates,
                    accepts = { it == "MUSIC_VIDEO_TYPE_OMV" || (it == "MUSIC_VIDEO_TYPE_UGC" && spotifyHasVideo.await()) },
                    classify = { c -> withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.musicVideoType(c.url) } } },
                    verify = { c ->
                        val candFile = File(appContext.cacheDir, "mv_cand_${trackId}_${candidateFiles.size}_$token")
                        candidateFiles.add(candFile)
                        try {
                            // Use full info() so isUploaderVerified (isTrustedClip) and previewFrames (isStatic) are populated.
                            val info = withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.info(c.url) } }
                            val trusted = YouTubeSource.isTrustedClip(info, artist, spotifyHasVideo.await())
                            if (!trusted) Log.i(TAG, "candidate ${info.name} (${info.uploaderName}, verified=${info.isUploaderVerified}): not the artist's clip")
                            val still = if (trusted) withContext(Dispatchers.IO) { runInterruptible { YouTubeSource.isStatic(info) } } else false
                            when {
                                !trusted -> ClipVerification<ClipState>()
                                still == null -> ClipVerification<ClipState>(failed = true)
                                still == true -> ClipVerification<ClipState>()
                                song.await() == null -> ClipVerification(ClipState.Unavailable)
                                song.await()?.url == c.url -> ClipVerification<ClipState>()
                                else -> {
                                    referenceFeatures.start()
                                    downloadAudioFile(c.url, candFile)
                                    val candidate = withContext(Dispatchers.Default) {
                                        runInterruptible { AudioAlign.features(AudioAlign.decode(candFile, 100)) }
                                    }
                                    val reference = referenceFeatures.await()
                                    val map = withContext(Dispatchers.Default) {
                                        AudioAlign.align(reference, candidate)
                                    }
                                    Log.i(TAG, "candidate ${c.name} (${c.uploader}): score ${"%.2f".format(map.score)}")
                                    if (map.score >= MIN_SCORE && map.segments.isNotEmpty()) {
                                        val files = RefinementFiles.retain(refFile, candFile, appContext.cacheDir)
                                        val id = files?.reference?.name
                                        if (files != null && id != null) retained[id] = Retained(requestId, files)
                                        ClipVerification(ClipState.Ready(trackId, c.url, map, refinementToken = id))
                                    } else {
                                        ClipVerification<ClipState>()
                                    }
                                }
                            }
                        } catch (t: CancellationException) {
                            throw t
                        } catch (t: Throwable) {
                            currentCoroutineContext().ensureActive()
                            Log.w(TAG, "candidate failed: ${t.javaClass.simpleName}")
                            ClipVerification<ClipState>(failed = true)
                        } finally {
                            candFile.delete()
                        }
                    },
                )
                referenceFeatures.cancel()
                song.cancel()
                Log.i(TAG, "$title: clip lookup ${SystemClock.elapsedRealtime() - t0} ms, found=${result.value is ClipState.Ready}")
                result.value ?: if (result.failed) null else ClipState.Unavailable
            }
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            Log.w(TAG, "Video resolution failed: ${t.javaClass.simpleName}${if (t is LinkageError) ": ${t.message}" else ""}")
            null
        } finally {
            refFile.delete()
            candidateFiles.forEach { it.delete() }
        }
    }

    override suspend fun refine(
        ready: ClipState.Ready,
        title: String,
        artist: String,
        durationMs: Long,
    ): ClipState.Ready? {
        var files = ready.refinementToken?.let { retained.remove(it)?.files }
        return try {
            if (files == null) {
                val target = RefinementFiles.empty(appContext.cacheDir)
                files = target
                withContext(Dispatchers.IO) {
                    val refUrl = if (ready.trackId.startsWith("ytm:")) {
                        "https://www.youtube.com/watch?v=${ready.trackId.removePrefix("ytm:")}"
                    } else {
                        runInterruptible {
                            YouTubeSource.findSong(title, artist, durationMs)
                                ?: YouTubeSource.findAudio(title, artist, durationMs)
                        }?.url ?: error("No reference audio for refinement")
                    }
                    coroutineScope {
                        val nativeYtm = ready.trackId.startsWith("ytm:")
                        val reference = async { downloadAudioFile(refUrl, target.reference, nativeYtm) }
                        val candidate = async { downloadAudioFile(ready.videoUrl, target.candidate, nativeYtm) }
                        reference.await()
                        candidate.await()
                    }
                }
            }
            val target = files
            val full = refineLock.withLock {
                coroutineScope {
                    val reference = async(Dispatchers.Default) {
                        runInterruptible { AudioAlign.features(AudioAlign.decode(target.reference)) }
                    }
                    val candidate = async(Dispatchers.Default) {
                        runInterruptible { AudioAlign.features(AudioAlign.decode(target.candidate)) }
                    }
                    AudioAlign.align(reference.await(), candidate.await())
                }
            }
            currentCoroutineContext().ensureActive()
            if (full.score < MIN_SCORE || full.segments.isEmpty()) return null
            val result = ready.copy(map = full, mapComplete = true, refinementToken = null)
            withContext(Dispatchers.IO) { writeCache(ready.trackId, result) }
            Log.i(TAG, "Full map ready: ${full.segments.size} segments, score ${full.score}")
            result
        } catch (t: CancellationException) {
            throw t
        } catch (t: Throwable) {
            Log.w(TAG, "Full alignment failed: ${t.javaClass.simpleName}")
            null
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { files?.close() }
        }
    }

    override fun discardRetained(token: String?, requestId: Long?) {
        val keys = if (token != null) listOf(token) else retained.entries
            .filter { requestId == null || it.value.requestId == requestId }.map { it.key }
        val files = keys.mapNotNull { retained.remove(it)?.files }
        if (files.isNotEmpty()) ioScope.launch(Dispatchers.IO) { files.forEach { it.close() } }
    }

    override fun clearMemory() {
        synchronized(cacheLock) { recent.clear() }
    }

    private suspend fun downloadAudioFile(url: String, out: File, nativeYtm: Boolean = false): File {
        suspend fun streams(fresh: Boolean) = runInterruptible(Dispatchers.IO) {
            YouTubeSource.playbackInfo(url, fresh, requireVideo = false)
        }
        return try {
            downloadAudioFileOnce(url, out, streams(false))
        } catch (t: Throwable) {
            currentCoroutineContext().ensureActive()
            if (t.message?.contains("403") != true) throw t
            downloadAudioFileOnce(url, out, streams(true))
        }
    }

    private suspend fun downloadAudioFileOnce(url: String, out: File, info: StreamInfo): File {
        val streams = info.audioStreams
            .filter { it.format == MediaFormat.WEBMA_OPUS || it.format == MediaFormat.M4A }
            .sortedWith(
                compareBy(
                    { if (it.format == MediaFormat.M4A) 0 else 1 },
                    { if (it.averageBitrate > 0) it.averageBitrate else Int.MAX_VALUE },
                )
            )
        if (streams.isEmpty()) error("no audio stream")
        var last: Throwable? = null
        for (a in streams.take(3)) {
            try {
                fetchRanged(a.content, out)
                val expected = if (a.averageBitrate > 0 && info.duration > 0) a.averageBitrate * 1000L / 8 * info.duration else 0L
                if (out.length() < 50_000 || (expected > 0 && out.length() < expected * 0.6)) {
                    error("${out.length() / 1024} KB, expected ~${expected / 1024} KB")
                }
                return out
            } catch (t: Throwable) {
                currentCoroutineContext().ensureActive()
                last = t
            }
        }
        throw last ?: IllegalStateException("no usable audio")
    }

    private suspend fun fetchRanged(url: String, out: File) {
        RangeAudioDownload.fetch(YouTubeSource.http, url, out, streamHeaders(url))
    }

    companion object {
        private const val TAG = "MusicVideo"
        private const val MIN_SCORE = 0.4
        private const val CACHE_DIR = "music_videos18"
        private const val RECENT_MAX = 20
        private const val NONE_TTL_MS = 7 * 86_400_000L
        private const val MATCH_RULES = 3
        private const val KEEP_FILES = 300
        private const val KEEP_MS = 60 * 86_400_000L
        private const val TMP_MAX_AGE_MS = 3 * 3_600_000L

        /** Headers googlevideo expects for the client the URL was made for (else 403). */
        fun streamHeaders(url: String): Map<String, String> {
            val loc = Localization.DEFAULT
            return when {
                url.contains("c=ANDROID_VR") -> mapOf("User-Agent" to YtmPlaybackInfo.ANDROID_VR_USER_AGENT)
                url.contains("c=TVHTML5") -> mapOf(
                    "User-Agent" to app.myspoti.ytmusic.InnerTube.TVHTML5_USER_AGENT,
                    "Origin" to "https://www.youtube.com",
                    "Referer" to "https://www.youtube.com/tv",
                )
                url.contains("c=WEB_REMIX") -> mapOf(
                    "User-Agent" to app.myspoti.ytmusic.InnerTube.WEB_REMIX_POTOKEN_USER_AGENT,
                    "Origin" to "https://music.youtube.com",
                    "Referer" to "https://music.youtube.com/",
                )
                YoutubeParsingHelper.isAndroidStreamingUrl(url) -> mapOf("User-Agent" to YoutubeParsingHelper.getAndroidUserAgent(loc))
                YoutubeParsingHelper.isIosStreamingUrl(url) -> mapOf("User-Agent" to YoutubeParsingHelper.getIosUserAgent(loc))
                YoutubeParsingHelper.isVisionOsStreamingUrl(url) -> mapOf("User-Agent" to YoutubeParsingHelper.getVisionOsUserAgent(loc))
                else -> emptyMap()
            }
        }
    }
}

/**
 * Converts a validated provider map to the song→video offsets [AudioAlign] uses. The provider's
 * paired start minus the original start is the clip offset, so no audio has to be downloaded.
 */
internal fun ytmProviderMap(
    segments: List<app.myspoti.ytmusic.YtmParse.CounterpartSegment>,
): AudioAlign.TimeMap? {
    if (segments.isEmpty()) return null
    val out = ArrayList<AudioAlign.Segment>(segments.size)
    var primaryEnd = 0L
    var counterpartEnd = 0L
    for (segment in segments) {
        if (segment.primaryStartMs < 0L || segment.counterpartStartMs < 0L || segment.durationMs <= 0L) return null
        if (segment.primaryStartMs > Long.MAX_VALUE - segment.durationMs) return null
        if (segment.counterpartStartMs > Long.MAX_VALUE - segment.durationMs) return null
        if (segment.primaryStartMs < primaryEnd || segment.counterpartStartMs < counterpartEnd) return null
        primaryEnd = segment.primaryStartMs + segment.durationMs
        counterpartEnd = segment.counterpartStartMs + segment.durationMs
        out += AudioAlign.Segment(
            segment.primaryStartMs,
            primaryEnd,
            segment.counterpartStartMs - segment.primaryStartMs,
        )
    }
    return AudioAlign.TimeMap(out, 1.0)
}

/** The fully mapped YTM clip state, available before either audio file is fetched. */
internal fun ytmProviderReady(
    trackKey: String,
    videoUrl: String,
    segments: List<app.myspoti.ytmusic.YtmParse.CounterpartSegment>,
): ClipState.Ready? {
    val map = ytmProviderMap(segments) ?: return null
    return ClipState.Ready(trackKey, videoUrl, map, mapComplete = true)
}
