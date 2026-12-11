package com.music.spotui.audio

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.music.spotui.automix.AutoMix
import com.music.spotui.automix.TrackDecoder
import com.music.spotui.data.offline.OfflineStore
import com.music.spotui.di.Graph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.Collections
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Computes, caches (memory + disk), and serves 96-bar loudness envelopes (`0.14f..1.0f`)
 * for the Orpheus Hub waveform scrubber across Spotify, YouTube Music, extensions, downloads, and local files.
 *
 * Sources in priority order:
 * 1. Disk/memory cache (`cacheDir/waveform96/<sha256>.bin`, magic `WF97`)
 * 2. `:automix` [app.myspoti.automix.TrackAnalysis.barDb] when already analysed
 * 3. Full-track decode via [TrackDecoder] (YTM, extension streams, decrypted offline files, local files)
 *    or [decodeRemoteAudioToEnvelope] for direct HTTP/HTTPS audio URLs
 * 4. Calm loading contour (`0.26f..0.34f`) while decoding or when no audio stream is accessible
 */
object WaveformEnvelopeStore {
    const val BAR_COUNT = 96
    const val MIN_BAR_LEVEL = 0.14f
    const val MAX_BAR_LEVEL = 1.0f
    internal const val MAGIC = 0x57463937 // "WF97"
    private const val MAX_MEMORY_ENTRIES = 128
    private val DIRECT_PLAYBACK_SCHEMES = setOf("file", "content", "http", "https", "ytmusic", "myspoti-ext")
    private val HTTP_SCHEMES = setOf("http", "https")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val memoryLock = Any()
    private val memory = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?): Boolean =
            size > MAX_MEMORY_ENTRIES
    }
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(HashSet())

    /** Increments whenever a background envelope decode finishes so Hub scrubbers recompose immediately. */
    var revision by mutableIntStateOf(0)
        private set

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
    ): FloatArray {
        val normalizedKey = remember(trackUri, spotifyTrackId) {
            normalizeTrackKey(trackUri, spotifyTrackId)
        }
        val rev = revision
        // Only the in-memory map is read while composing: a disk read here would stall the
        // frame (the cache directory is shared storage). Disk hits land by way of publish().
        val cached = remember(normalizedKey, rev) {
            memoryEnvelope(normalizedKey)
        }
        LaunchedEffect(normalizedKey, playbackUri, spotifyTrackId) {
            // requestAsync re-reads the disk on the IO dispatcher and de-dupes in-flight work.
            if (memoryEnvelope(normalizedKey) == null) {
                requestAsync(normalizedKey, trackUri, playbackUri, spotifyTrackId)
            }
        }
        return cached ?: remember(normalizedKey) { deterministicFallback(normalizedKey) }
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
        memoryEnvelope(trackKey)?.let { return it }
        if (trackKey.isBlank()) return null
        val disk = readFromDisk(trackKey) ?: return null
        synchronized(memoryLock) {
            memory[trackKey] = disk
        }
        return disk
    }

    private fun requestAsync(
        trackKey: String,
        trackUri: String,
        playbackUri: Uri?,
        spotifyTrackId: String?,
    ) {
        if (trackKey.isBlank() || !inFlight.add(trackKey)) return
        scope.launch {
            try {
                // 1. Check disk cache first
                readFromDisk(trackKey)?.let { loaded ->
                    publish(trackKey, loaded)
                    return@launch
                }

                // 2. Resolve real playback URI (from LocalPlayer, OfflineStore, or direct playable URI)
                val resolvedLocalUri = resolveLocalPlaybackUri(trackUri, playbackUri, spotifyTrackId)

                // 3. Check :automix TrackAnalysis.barDb if available for playbackUri
                if (resolvedLocalUri != null) {
                    AutoMix.analysis(resolvedLocalUri)?.let { analysis ->
                        if (analysis.barDb.isNotEmpty()) {
                            val env = normalizeBarDb(
                                barDb = analysis.barDb,
                                barStarts = analysis.barStarts,
                                durationSec = analysis.duration,
                            )
                            writeToDisk(trackKey, env)
                            publish(trackKey, env)
                            return@launch
                        }
                    }
                }

                // 4. Full-track audio decode (local / offline / YTM / extension / HTTP stream)
                if (resolvedLocalUri != null) {
                    val decoded = if (resolvedLocalUri.scheme in HTTP_SCHEMES) {
                        runCatching { decodeRemoteAudioToEnvelope(resolvedLocalUri.toString()) }.getOrNull()
                            ?: runCatching {
                                val pcm = TrackDecoder.decode(resolvedLocalUri) { false }
                                fromPcm(pcm.mid, pcm.mid.size)
                            }.getOrNull()
                    } else {
                        runCatching {
                            val pcm = TrackDecoder.decode(resolvedLocalUri) { false }
                            fromPcm(pcm.mid, pcm.mid.size)
                        }.getOrNull()
                    }
                    if (decoded != null) {
                        writeToDisk(trackKey, decoded)
                        publish(trackKey, decoded)
                        return@launch
                    }
                }
            } finally {
                inFlight.remove(trackKey)
            }
        }
    }

    internal fun resolveLocalPlaybackUri(
        trackUri: String,
        playbackUri: Uri?,
        spotifyTrackId: String?,
    ): Uri? {
        if (playbackUri != null) return playbackUri
        OfflineStore.offlineUriForTrack(trackUri, spotifyTrackId)?.let { return it }
        val parsed = trackUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
        return parsed?.takeIf { it.scheme in DIRECT_PLAYBACK_SCHEMES }
    }

    private suspend fun publish(trackKey: String, envelope: FloatArray) {
        synchronized(memoryLock) {
            memory[trackKey] = envelope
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

    /**
     * Decodes a full remote audio URL into a 96-bar loudness envelope without retaining full PCM in memory.
     */
    private suspend fun decodeRemoteAudioToEnvelope(url: String): FloatArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(url, emptyMap())
            val trackIdx = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIdx)
            val format = extractor.getTrackFormat(trackIdx)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var currentSampleRate = if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) format.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000) else 44_100
            val channels = if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) else 2
            val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else -1L
            val knownDuration = durationUs > 0L
            var estFrames = if (knownDuration) {
                ((durationUs / 1_000_000.0) * currentSampleRate).toLong().coerceAtLeast(BAR_COUNT.toLong())
            } else 0L

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val bucketSumSq = DoubleArray(BAR_COUNT)
            val bucketCount = LongArray(BAR_COUNT)
            val chunkDb = if (!knownDuration) ArrayList<Float>(1024) else null
            var chunkSumSq = 0.0
            var chunkSamples = 0L
            var chunkTargetSamples = (currentSampleRate / 4).coerceAtLeast(1024).toLong()
            var seenFrames = 0L
            var currentEncoding = if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            } else {
                AudioFormat.ENCODING_PCM_16BIT
            }
            var currentChannels = channels.coerceAtLeast(1)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var idleIterations = 0
            val maxIdleIterations = 500

            while (!outputDone) {
                currentCoroutineContext().ensureActive()
                var madeProgress = false
                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(10_000)
                    if (inIdx >= 0) {
                        madeProgress = true
                        val buf = codec.getInputBuffer(inIdx)!!
                        val sampleSize = extractor.readSampleData(buf, 0)
                        if (sampleSize < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        madeProgress = true
                        val outFmt = codec.outputFormat
                        if (outFmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
                            currentSampleRate = outFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE).coerceAtLeast(8000)
                            chunkTargetSamples = (currentSampleRate / 4).coerceAtLeast(1024).toLong()
                            if (knownDuration) {
                                estFrames = ((durationUs / 1_000_000.0) * currentSampleRate).toLong().coerceAtLeast(BAR_COUNT.toLong())
                            }
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
                            currentChannels = outFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        }
                        if (outFmt.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            currentEncoding = outFmt.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        }
                    }
                    outIdx == MediaCodec.INFO_OUTPUT_BUFFERS_CHANGED -> {
                        madeProgress = true
                    }
                    outIdx >= 0 -> {
                        madeProgress = true
                        val bytesPerSample = when (currentEncoding) {
                            AudioFormat.ENCODING_PCM_8BIT -> 1
                            AudioFormat.ENCODING_PCM_16BIT -> 2
                            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                            AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 4
                            else -> {
                                codec.releaseOutputBuffer(outIdx, false)
                                return null
                            }
                        }
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val slice = outBuf.slice().order(ByteOrder.LITTLE_ENDIAN)
                            val totalSamples = slice.remaining() / bytesPerSample
                            val frames = totalSamples / currentChannels
                            for (f in 0 until frames) {
                                var mono = 0.0
                                for (c in 0 until currentChannels) {
                                    val v = when (currentEncoding) {
                                        AudioFormat.ENCODING_PCM_8BIT -> ((slice.get().toInt() and 0xFF) - 128) / 128.0
                                        AudioFormat.ENCODING_PCM_16BIT -> slice.short.toDouble() / 32768.0
                                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
                                            val b0 = slice.get().toInt() and 0xFF
                                            val b1 = slice.get().toInt() and 0xFF
                                            val b2 = slice.get().toInt()
                                            ((b2 shl 16) or (b1 shl 8) or b0) / 8388608.0
                                        }
                                        AudioFormat.ENCODING_PCM_32BIT -> slice.int.toDouble() / 2147483648.0
                                        AudioFormat.ENCODING_PCM_FLOAT -> slice.float.let { if (it.isFinite()) it.toDouble() else 0.0 }
                                        else -> 0.0
                                    }
                                    mono += v
                                }
                                mono /= currentChannels
                                if (knownDuration) {
                                    val b = (((seenFrames + f) * BAR_COUNT) / estFrames.coerceAtLeast(1L)).toInt().coerceIn(0, BAR_COUNT - 1)
                                    bucketSumSq[b] += mono * mono
                                    bucketCount[b] += 1L
                                } else {
                                    chunkSumSq += mono * mono
                                    chunkSamples += 1L
                                    if (chunkSamples >= chunkTargetSamples) {
                                        val rms = sqrt(chunkSumSq / chunkSamples).coerceAtLeast(1e-5)
                                        chunkDb?.add((20.0 * ln(rms) / ln(10.0)).toFloat())
                                        chunkSumSq = 0.0
                                        chunkSamples = 0L
                                    }
                                }
                            }
                            seenFrames += frames
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }
                if (madeProgress) {
                    idleIterations = 0
                } else if (++idleIterations >= maxIdleIterations) {
                    return null
                }
            }
            if (seenFrames == 0L) return null
            if (!knownDuration) {
                if (chunkSamples > 0L) {
                    val rms = sqrt(chunkSumSq / chunkSamples).coerceAtLeast(1e-5)
                    chunkDb?.add((20.0 * ln(rms) / ln(10.0)).toFloat())
                }
                val raw = chunkDb?.toFloatArray() ?: return null
                return if (raw.isEmpty()) null else normalizeBarDb(raw, targetBars = BAR_COUNT)
            }
            val rmsDb = FloatArray(BAR_COUNT) { i ->
                val cnt = bucketCount[i]
                if (cnt <= 0L) -60f
                else {
                    val rms = sqrt(bucketSumSq[i] / cnt).coerceAtLeast(1e-5)
                    (20.0 * ln(rms) / ln(10.0)).toFloat()
                }
            }
            return normalizeBarDb(rmsDb, targetBars = BAR_COUNT)
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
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

    /**
     * Calm, neutral loading profile (`0.26f..0.34f`) displayed while the full track is decoding
     * or when no audio stream is accessible (for example, Spotify WebView without local/offline audio).
     */
    @Suppress("UNUSED_PARAMETER")
    fun deterministicFallback(trackKey: String, targetBars: Int = BAR_COUNT): FloatArray {
        val bars = targetBars.coerceAtLeast(1)
        return FloatArray(bars) { i ->
            val t = i.toDouble() / max(1, bars - 1)
            (0.30 + 0.04 * sin(t * Math.PI * 2.0)).toFloat().coerceIn(0.26f, 0.34f)
        }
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
