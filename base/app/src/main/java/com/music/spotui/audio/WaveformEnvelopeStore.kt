package com.music.spotui.audio

import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.TrackDecoder
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Collections
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Computes, caches (memory + disk), and serves 96-bar loudness envelopes (`0.14f..1.0f`)
 * for the Orpheus Hub waveform scrubber across Spotify, YouTube Music, extensions, downloads, and local files.
 *
 * Sources in priority order:
 * 1. Disk/memory cache (`cacheDir/waveform96/<sha256>.bin`, magic `WF97`)
 * 2. `:automix` [app.myspoti.automix.TrackAnalysis.barDb] when already analysed
 * 3. Already computed `:automix` [TrackAnalysis.barDb] when the playback URI is already analysed
 * 4. Full-track decode via [TrackDecoder] only for local/offline playback (never HTTP(S) streaming)
 *
 * Returns null when no cached envelope or analysis is available yet; drawing never opens an
 * extra network stream just to render a waveform.
 */
object WaveformEnvelopeStore {
    const val BAR_COUNT = 96
    const val MIN_BAR_LEVEL = 0.14f
    const val MAX_BAR_LEVEL = 1.0f
    internal const val MAGIC = 0x57463937 // "WF97"
    private const val MAX_MEMORY_ENTRIES = 128
    private val DIRECT_PLAYBACK_SCHEMES = setOf("file", "content", "ytmusic", "myspoti-ext")

    enum class FallbackReason {
        CACHE_HIT_MEM,
        CACHE_HIT_DISK,
        AUTOMIX_BAR_DB,
        LOCAL_DECODE,
        ONLINE_NO_LOCAL_ANALYSIS,
        EMPTY_KEY,
    }

    private data class Request(
        val trackKey: String,
        val trackUri: String,
        val playbackUri: Uri?,
        val spotifyTrackId: String?,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val memoryLock = Any()
    private val memory = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }
    private val reasons = object : LinkedHashMap<String, FallbackReason>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FallbackReason>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val pending: MutableMap<String, Request> = Collections.synchronizedMap(HashMap())

    /** Increments whenever a background envelope decode finishes so Hub scrubbers recompose immediately. */
    var revision by mutableIntStateOf(0)
        private set

    /** Returns the last non-secret envelope resolution/fallback reason for [trackKey], if known. */
    fun lastReason(trackKey: String): FallbackReason? {
        val key = trackKey.trim()
        if (key.isEmpty()) return FallbackReason.EMPTY_KEY
        synchronized(memoryLock) {
            return reasons[key]
        }
    }

    internal fun recordReason(trackKey: String, reason: FallbackReason) {
        val key = trackKey.trim()
        if (key.isEmpty()) return
        synchronized(memoryLock) {
            reasons[key] = reason
        }
    }

    private fun cacheDir(): File = File(Graph.app.cacheDir, "waveform96").apply { mkdirs() }

    private fun cacheFileFor(trackKey: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(trackKey.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(cacheDir(), "$digest.bin")
    }

    /**
     * Remembers and returns a 96-bar loudness envelope for [trackUri] in Compose, launching
     * asynchronous extraction/analysis once per track if not yet cached.
     */
    @Composable
    fun rememberEnvelope(
        trackUri: String,
        playbackUri: Uri? = null,
        spotifyTrackId: String? = null,
    ): FloatArray? {
        val normalizedKey = remember(trackUri, spotifyTrackId) {
            normalizeTrackKey(trackUri, spotifyTrackId)
        }
        val rev = revision
        val autoMixOn = AutoMix.on
        var resumeTick by remember { mutableIntStateOf(0) }
        // Only the in-memory map is read while composing: a disk read here would stall the
        // frame (the cache directory is shared storage). Disk hits land by way of publish().
        val cached = remember(normalizedKey, rev) {
            memoryEnvelope(normalizedKey)?.also {
                recordReason(normalizedKey, FallbackReason.CACHE_HIT_MEM)
            }
        }
        // Re-check WF97 cache / AutoMix analysis when returning from background without
        // opening a second network stream or resetting the scrubber's position/gesture.
        LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
            if (normalizedKey.isNotBlank() && memoryEnvelope(normalizedKey) == null) {
                resumeTick++
            }
        }
        LaunchedEffect(normalizedKey, playbackUri, spotifyTrackId, autoMixOn, resumeTick) {
            // requestAsync re-reads the disk on the IO dispatcher and de-dupes in-flight work.
            // A late playbackUri or AutoMix toggle/analysisReady update is queued and retried.
            if (normalizedKey.isBlank()) {
                recordReason(normalizedKey, FallbackReason.EMPTY_KEY)
                return@LaunchedEffect
            }
            if (memoryEnvelope(normalizedKey) != null) {
                recordReason(normalizedKey, FallbackReason.CACHE_HIT_MEM)
                return@LaunchedEffect
            }
            if (!autoMixOn) {
                requestAsync(normalizedKey, trackUri, playbackUri, spotifyTrackId)
                return@LaunchedEffect
            }
            val candidates = candidateAnalysisUris(trackUri, playbackUri, spotifyTrackId)
            if (candidates.isEmpty()) {
                requestAsync(normalizedKey, trackUri, playbackUri, spotifyTrackId)
                return@LaunchedEffect
            }
            // Subscribe before the first check so we catch analysisReady even >30s later
            // (e.g., slow track or returning from background); ignore prefetched neighbours.
            observeAnalysisReady(
                candidates = candidates,
                analysisReady = AutoMix.analysisReady,
                onSubscribed = { requestAsync(normalizedKey, trackUri, playbackUri, spotifyTrackId) },
                onMatched = {
                    if (memoryEnvelope(normalizedKey) == null) {
                        requestAsync(normalizedKey, trackUri, playbackUri, spotifyTrackId)
                    }
                },
            )
        }
        return cached
    }

    internal suspend fun <T> observeAnalysisReady(
        candidates: List<T>,
        analysisReady: SharedFlow<T>,
        onSubscribed: () -> Unit,
        onMatched: () -> Unit,
    ) {
        if (candidates.isEmpty()) {
            onSubscribed()
            return
        }
        analysisReady.onSubscription {
            onSubscribed()
        }.first { readyUri -> readyUri in candidates }
        onMatched()
    }

    private fun memoryEnvelope(trackKey: String): FloatArray? {
        if (trackKey.isBlank()) return null
        synchronized(memoryLock) {
            memory[trackKey]?.let { return it }
        }
        return null
    }

    /**
     * The cached envelope for [trackKey], memory first and then the disk cache. Blocking: call it
     * off the main thread (composition reads [memoryEnvelope] only).
     */
    fun cachedEnvelope(trackKey: String): FloatArray? {
        if (trackKey.isBlank()) {
            recordReason(trackKey, FallbackReason.EMPTY_KEY)
            return null
        }
        memoryEnvelope(trackKey)?.let {
            recordReason(trackKey, FallbackReason.CACHE_HIT_MEM)
            return it
        }
        val disk = readFromDisk(trackKey) ?: return null
        synchronized(memoryLock) {
            memory[trackKey] = disk
            reasons[trackKey] = FallbackReason.CACHE_HIT_DISK
        }
        return disk
    }

    private fun requestAsync(
        trackKey: String,
        trackUri: String,
        playbackUri: Uri?,
        spotifyTrackId: String?,
    ) {
        if (trackKey.isBlank()) {
            recordReason(trackKey, FallbackReason.EMPTY_KEY)
            return
        }
        val request = Request(trackKey, trackUri, playbackUri, spotifyTrackId)
        synchronized(pending) {
            if (!inFlight.add(trackKey)) {
                // Keep only the latest request (for example a late playbackUri) and run it after
                // the current decode finishes.
                pending[trackKey] = request
                return
            }
        }
        scope.launch {
            try {
                process(request)
            } finally {
                val next = synchronized(pending) {
                    inFlight.remove(trackKey)
                    pending.remove(trackKey)
                }
                if (next != null && memoryEnvelope(next.trackKey) == null) {
                    requestAsync(next.trackKey, next.trackUri, next.playbackUri, next.spotifyTrackId)
                }
            }
        }
    }

    private suspend fun process(request: Request) {
        val trackKey = request.trackKey
        val resolved = resolveEnvelopeCore(
            trackKey = trackKey,
            readDisk = ::readFromDisk,
            findAutoMixBarDb = {
                val candidates = candidateAnalysisUris(
                    request.trackUri,
                    request.playbackUri,
                    request.spotifyTrackId,
                )
                candidates.firstNotNullOfOrNull { candidate ->
                    AutoMix.analysis(candidate)?.takeIf { it.barDb.isNotEmpty() }?.let { analysis ->
                        normalizeBarDb(
                            barDb = analysis.barDb,
                            barStarts = analysis.barStarts,
                            durationSec = analysis.duration,
                        )
                    }
                }
            },
            decodeLocalPcm = {
                val resolvedLocalUri = resolveLocalPlaybackUri(
                    request.trackUri,
                    request.playbackUri,
                    request.spotifyTrackId,
                )
                if (resolvedLocalUri != null && isLocalDecodableScheme(resolvedLocalUri.scheme)) {
                    runCatching {
                        val pcm = TrackDecoder.decode(resolvedLocalUri) { false }
                        fromPcm(pcm.mid, pcm.mid.size)
                    }.getOrNull()
                } else {
                    null
                }
            },
            writeDisk = ::writeToDisk,
        )
        if (resolved != null) {
            publish(trackKey, resolved.first, resolved.second)
        }
    }

    internal inline fun resolveEnvelopeCore(
        trackKey: String,
        readDisk: (String) -> FloatArray?,
        findAutoMixBarDb: () -> FloatArray?,
        decodeLocalPcm: () -> FloatArray?,
        writeDisk: (String, FloatArray) -> Unit,
    ): Pair<FloatArray, FallbackReason>? {
        if (trackKey.isBlank()) {
            recordReason(trackKey, FallbackReason.EMPTY_KEY)
            return null
        }
        readDisk(trackKey)?.let { loaded ->
            recordReason(trackKey, FallbackReason.CACHE_HIT_DISK)
            return loaded to FallbackReason.CACHE_HIT_DISK
        }
        findAutoMixBarDb()?.let { env ->
            writeDisk(trackKey, env)
            recordReason(trackKey, FallbackReason.AUTOMIX_BAR_DB)
            return env to FallbackReason.AUTOMIX_BAR_DB
        }
        decodeLocalPcm()?.let { decoded ->
            writeDisk(trackKey, decoded)
            recordReason(trackKey, FallbackReason.LOCAL_DECODE)
            return decoded to FallbackReason.LOCAL_DECODE
        }
        recordReason(trackKey, FallbackReason.ONLINE_NO_LOCAL_ANALYSIS)
        return null
    }

    internal fun candidateAnalysisUris(
        trackUri: String,
        playbackUri: Uri?,
        spotifyTrackId: String?,
    ): List<Uri> {
        val out = ArrayList<Uri>(3)
        fun addUnique(uri: Uri?) {
            if (uri != null && uri !in out) out.add(uri)
        }
        addUnique(playbackUri)
        addUnique(OfflineStore.offlineUriForTrack(trackUri, spotifyTrackId))
        val parsedTrackUri = trackUri.trim().takeIf { it.isNotEmpty() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
            ?.takeIf { !it.scheme.isNullOrBlank() }
        addUnique(parsedTrackUri)
        return out
    }

    internal fun isLocalDecodableScheme(scheme: String?): Boolean =
        scheme.equals("file", true) || scheme.equals("content", true)

    internal fun resolveLocalPlaybackUri(
        trackUri: String,
        playbackUri: Uri?,
        spotifyTrackId: String?,
    ): Uri? {
        if (playbackUri != null && isLocalDecodableScheme(playbackUri.scheme)) return playbackUri
        OfflineStore.offlineUriForTrack(trackUri, spotifyTrackId)?.let { return it }
        if (playbackUri != null) return playbackUri
        val parsed = trackUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        return parsed?.takeIf { it.scheme in DIRECT_PLAYBACK_SCHEMES }
    }

    private suspend fun publish(trackKey: String, envelope: FloatArray, reason: FallbackReason) {
        synchronized(memoryLock) {
            memory[trackKey] = envelope
            reasons[trackKey] = reason
        }
        withContext(Dispatchers.Main.immediate) {
            revision++
        }
    }

    internal fun readEnvelopeFromStream(input: InputStream): FloatArray? = runCatching {
        DataInputStream(input.buffered()).use { stream ->
            if (stream.readInt() != MAGIC) return@runCatching null
            val count = stream.readInt()
            if (count != BAR_COUNT) return@runCatching null
            FloatArray(count) { stream.readFloat().coerceIn(MIN_BAR_LEVEL, MAX_BAR_LEVEL) }
        }
    }.getOrNull()

    internal fun writeEnvelopeToStream(output: OutputStream, envelope: FloatArray) {
        DataOutputStream(output.buffered()).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(envelope.size)
            envelope.forEach { out.writeFloat(it.coerceIn(MIN_BAR_LEVEL, MAX_BAR_LEVEL)) }
        }
    }

    private fun readFromDisk(trackKey: String): FloatArray? = runCatching {
        val file = cacheFileFor(trackKey)
        if (!file.isFile || file.length() < 8L) return null
        readEnvelopeFromStream(file.inputStream())
    }.getOrNull()

    private fun writeToDisk(trackKey: String, envelope: FloatArray) {
        runCatching {
            val file = cacheFileFor(trackKey)
            val tmp = File(file.parentFile, "${file.name}.tmp")
            writeEnvelopeToStream(tmp.outputStream(), envelope)
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    internal fun normalizeTrackKey(trackUri: String, spotifyTrackId: String?): String {
        val raw = trackUri.trim()
        if (raw.isNotEmpty()) return raw
        val sp = spotifyTrackId?.trim().orEmpty()
        return if (sp.isNotEmpty()) "spotify:track:$sp" else ""
    }

    /**
     * Resamples `:automix` [TrackAnalysis.barDb] (in dB) to [targetBars] normalized visual amplitudes
     * in `[MIN_BAR_LEVEL..MAX_BAR_LEVEL]` so quiet intros and loud choruses stay distinct.
     */
    fun normalizeBarDb(
        barDb: FloatArray,
        barStarts: DoubleArray = DoubleArray(0),
        durationSec: Double = 0.0,
        targetBars: Int = BAR_COUNT,
    ): FloatArray {
        val count = targetBars.coerceAtLeast(1)
        if (barDb.isEmpty()) return FloatArray(count) { MIN_BAR_LEVEL }

        val resampledDb = FloatArray(count)
        val useTimeline = barStarts.size == barDb.size && durationSec > 0.0
        for (i in 0 until count) {
            val db = if (useTimeline) {
                val t = ((i + 0.5) / count.toDouble()) * durationSec
                sampleByTimeline(barDb, barStarts, t)
            } else {
                sampleLinear(barDb, i, count)
            }
            resampledDb[i] = if (db.isFinite()) db else -60f
        }

        val sorted = resampledDb.sortedArray()
        val p10 = sorted[(sorted.size * 0.10).toInt().coerceIn(0, sorted.lastIndex)]
        val p95 = sorted[(sorted.size * 0.95).toInt().coerceIn(0, sorted.lastIndex)]
        val low = min(p10, p95 - 10f).coerceAtLeast(-54f)
        val high = max(p95, low + 10f).coerceAtMost(0f)
        val span = (high - low).coerceAtLeast(10f)

        return FloatArray(count) { i ->
            val norm = ((resampledDb[i] - low) / span).coerceIn(0f, 1f)
            val shaped = norm.toDouble().pow(0.85).toFloat()
            (MIN_BAR_LEVEL + shaped * (MAX_BAR_LEVEL - MIN_BAR_LEVEL)).coerceIn(MIN_BAR_LEVEL, MAX_BAR_LEVEL)
        }
    }

    /**
     * Computes a [targetBars] normalized loudness envelope directly from mono/mid PCM samples.
     */
    fun fromPcm(samples: FloatArray, count: Int = samples.size, targetBars: Int = BAR_COUNT): FloatArray {
        val bars = targetBars.coerceAtLeast(1)
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return FloatArray(bars) { MIN_BAR_LEVEL }

        val rawDb = FloatArray(bars)
        for (b in 0 until bars) {
            val start = ((b.toLong() * n) / bars).toInt().coerceIn(0, n - 1)
            val end = (((b + 1).toLong() * n) / bars).toInt().coerceIn(start + 1, n)
            var sumSq = 0.0
            for (idx in start until end) {
                val s = samples[idx].let { if (it.isFinite()) it.toDouble() else 0.0 }
                sumSq += s * s
            }
            val rms = sqrt(sumSq / (end - start).coerceAtLeast(1)).coerceAtLeast(1e-5)
            rawDb[b] = (20.0 * ln(rms) / ln(10.0)).toFloat()
        }
        return normalizeBarDb(rawDb, targetBars = bars)
    }

    private fun sampleByTimeline(barDb: FloatArray, barStarts: DoubleArray, t: Double): Float {
        var lo = 0
        var hi = barStarts.lastIndex
        var idx = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (barStarts[mid] <= t) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        return barDb[idx.coerceIn(0, barDb.lastIndex)]
    }

    private fun sampleLinear(barDb: FloatArray, index: Int, targetBars: Int): Float {
        if (barDb.size == 1 || targetBars <= 1) return barDb[0]
        val pos = (index.toFloat() / (targetBars - 1)) * (barDb.size - 1)
        val i0 = pos.toInt().coerceIn(0, barDb.lastIndex)
        val i1 = (i0 + 1).coerceIn(0, barDb.lastIndex)
        val frac = pos - i0
        val a = if (barDb[i0].isFinite()) barDb[i0] else -60f
        val b = if (barDb[i1].isFinite()) barDb[i1] else a
        return a + (b - a) * frac
    }
}
