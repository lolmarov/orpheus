package com.music.spotui.data.offline

import java.io.IOException
import com.music.spotui.extensions.MediaHttp
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/**
 * An MPEG-DASH manifest of FLAC in fragmented MP4 (an `audio-source` answer),
 * played live as one file: the init segment, a `sidx` index written here from the manifest's
 * segment durations and sizes (so the player can seek), then the media segments in order. Only a
 * segment being read is fetched; nothing is kept on disk.
 */
internal class DashLive(
    private val head: ByteArray,
    private val segmentUrls: List<String>,
    private val segmentSizes: LongArray,
    /** Each segment fetched: its index, its length and how long it took (the debug log). */
    private val fetched: (index: Int, bytes: Int, ms: Long) -> Unit = { _, _, _ -> },
    private val fetch: (url: String) -> ByteArray,
) {
    /** The whole virtual file's length. */
    val length: Long = head.size + segmentSizes.sum()

    private val starts = LongArray(segmentSizes.size).also { s ->
        var at = head.size.toLong()
        for (i in segmentSizes.indices) { s[i] = at; at += segmentSizes[i] }
    }
    /** Guards [cached] and [loading]; never held during a fetch. */
    private val lock = Any()
    /**
     * The last segments read, for readers at different places: with only one kept, the player and the
     * song's analysis took it from each other and fetched the same segments again and again (seen: 381
     * fetches, 253 of them repeats, 155 MB in the first minute, while the page was trying to load).
     */
    private val cached = object : LinkedHashMap<Int, ByteArray>(KEPT_SEGMENTS + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>?) = size > KEPT_SEGMENTS
    }
    /** The segments being fetched: a read of one waits for that fetch instead of starting another. */
    private val loading = HashMap<Int, FutureTask<ByteArray>>()

    /** Fetches the first non-empty segment ahead, so the song starts without waiting for it. */
    fun warm() {
        val first = segmentSizes.indexOfFirst { it > 0L }
        if (first >= 0 && synchronized(lock) { cached.isEmpty() }) segment(first)
    }

    /**
     * Segment [i]'s bytes: from memory, else fetched (outside the lock, so a read is never held
     * behind another segment's fetch, the next song's warm-up included), shared with a
     * concurrent ask for the same segment.
     */
    private fun segment(i: Int): ByteArray {
        val task = synchronized(lock) {
            cached[i]?.let { return it }
            loading.getOrPut(i) { FutureTask { fetchChecked(i) } }
        }
        task.run() // nothing when another thread runs or ran it: then only waits for it below
        val bytes = try {
            task.get()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw java.io.InterruptedIOException("segment ${i + 1} interrupted")
        } catch (e: java.util.concurrent.ExecutionException) {
            synchronized(lock) { loading.remove(i, task) }
            throw (e.cause as? IOException) ?: IOException(e.cause)
        }
        synchronized(lock) {
            loading.remove(i, task)
            cached[i] = bytes
        }
        return bytes
    }

    private fun fetchChecked(i: Int): ByteArray {
        val t0 = System.nanoTime()
        val bytes = fetch(segmentUrls[i])
        fetched(i, bytes.size, (System.nanoTime() - t0) / 1_000_000)
        if (bytes.size.toLong() != segmentSizes[i]) throw IOException("segment ${i + 1} changed size")
        return bytes
    }

    /** Copies up to [length] bytes from [position] into [buffer]; -1 at the end. */
    fun read(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length <= 0) return 0
        if (position >= this.length) return -1
        if (position < head.size) {
            val n = minOf(length.toLong(), head.size - position).toInt()
            System.arraycopy(head, position.toInt(), buffer, offset, n)
            return n
        }
        var i = starts.binarySearch(position).let { if (it >= 0) it else -it - 2 }
        if (i < 0) i = 0
        // Skip 0-byte segments (duplicate start offsets) so read never returns 0 bytes before EOF.
        while (i < segmentSizes.size && (segmentSizes[i] <= 0L || position >= starts[i] + segmentSizes[i])) i++
        if (i >= segmentSizes.size) return -1
        val seg = segment(i)
        val inSeg = (position - starts[i]).toInt()
        val n = minOf(length, seg.size - inSeg)
        System.arraycopy(seg, inSeg, buffer, offset, n)
        return n
    }

    /** What the manifest says: where the init and the segments are, and each segment's length. */
    data class Plan(val initUrl: String, val segmentUrls: List<String>, val timescale: Long, val durations: LongArray)

    companion object {
        /** Segments kept per song: two readers, each with the one it is on and the one before. */
        private const val KEPT_SEGMENTS = 4
        // Segment sizes are asked all at once (same CDN host, kept-alive connections): ~4 rounds for a song.
        private const val PARALLEL = 16
        private val cache = object : LinkedHashMap<String, Pair<Long, DashLive>>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, DashLive>>?) = size > 4
        }
        private const val KEEP_MS = 10 * 60_000L
        private const val LOG = app.myspoti.host.android.WebPlayerHost.LOG

        /** The live file of [manifestB64] (kept a few minutes: the player opens it again on every seek). */
        fun open(manifestB64: String, headers: Map<String, String>, userAgent: String): DashLive {
            synchronized(cache) {
                cache[manifestB64]?.takeIf { System.currentTimeMillis() - it.first < KEEP_MS }?.let { return it.second }
            }
            val mpd = String(java.util.Base64.getMimeDecoder().decode(manifestB64))
            val plan = parse(mpd) ?: throw IOException("not a segmented DASH manifest")
            val get = { url: String -> httpBytes(url, headers, userAgent) }
            val pool = Executors.newFixedThreadPool(PARALLEL)
            val live = try {
                val init = pool.submit(Callable { get(plan.initUrl) })
                val sizes = plan.segmentUrls.map { u -> pool.submit(Callable { size(u, headers, userAgent) }) }
                val initBytes = init.get()
                val segmentSizes = LongArray(sizes.size) { sizes[it].get() }
                DashLive(initBytes + sidx(plan.timescale, plan.durations, segmentSizes), plan.segmentUrls, segmentSizes, fetched = { i, n, ms ->
                    android.util.Log.d(LOG, "dash: segment ${i + 1}/${plan.segmentUrls.size} fetched, $n bytes in $ms ms")
                }, fetch = get)
            } catch (e: java.util.concurrent.ExecutionException) {
                throw (e.cause as? IOException) ?: IOException(e.cause)
            } finally {
                pool.shutdownNow()
            }
            synchronized(cache) { cache[manifestB64] = System.currentTimeMillis() to live }
            android.util.Log.d(LOG, "dash: opened, ${live.length} bytes in ${plan.segmentUrls.size} segments")
            return live
        }

        /** A SegmentTemplate with a SegmentTimeline (`<S d= r=/>`, r repeats), absolute addresses. */
        fun parse(mpd: String): Plan? {
            // Pick one representation. Never combine one template's addresses
            // with another representation's timeline.
            val startTag = Regex("<SegmentTemplate\\b[^>]*>").find(mpd) ?: return null
            val end = mpd.indexOf("</SegmentTemplate>", startTag.range.last)
            if (end < 0 || startTag.value.endsWith("/>")) return null
            val body = mpd.substring(startTag.range.last + 1, end)
            fun attr(name: String, tag: String = startTag.value) =
                Regex("\\b$name\\s*=\\s*[\"']([^\"']+)[\"']").find(tag)?.groupValues?.get(1)?.replace("&amp;", "&")
            val init = attr("initialization") ?: return null
            val media = attr("media") ?: return null
            if (listOf(init, media).any { !it.startsWith("https://") && !it.startsWith("http://") }) return null
            val number = Regex("\\\$Number(?:%0([1-9])d)?\\\$").find(media) ?: return null
            val width = number.groupValues[1].toIntOrNull() ?: 1
            val timescale = (attr("timescale") ?: "1").toLongOrNull()?.takeIf { it > 0 } ?: return null
            val start = (attr("startNumber") ?: "1").toIntOrNull()?.takeIf { it >= 0 } ?: return null
            val durations = ArrayList<Long>()
            for (m in Regex("<S\\b[^>]*>").findAll(body)) {
                val d = attr("d", m.value)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
                val r = (attr("r", m.value) ?: "0").toIntOrNull() ?: return null
                if (r !in 0 until (65535 - durations.size)) return null
                repeat(r + 1) { durations += d }
            }
            if (durations.isEmpty()) return null
            val urls = durations.indices.map { media.replace(number.value, (start.toLong() + it).toString().padStart(width, '0')) }
            return Plan(init, urls, timescale, durations.toLongArray())
        }

        /** An ISO-BMFF `sidx` (version 0): one reference per segment, each starting with a sync sample. */
        fun sidx(timescale: Long, durations: LongArray, sizes: LongArray): ByteArray {
            val n = sizes.size
            val out = java.nio.ByteBuffer.allocate(32 + 12 * n)
            out.putInt(32 + 12 * n).put("sidx".toByteArray()).putInt(0) // size, type, version 0 + flags
            out.putInt(1).putInt(timescale.toInt()).putInt(0).putInt(0) // reference_ID, timescale, earliest time, first offset
            out.putShort(0).putShort(n.toShort())
            for (i in 0 until n) {
                out.putInt((sizes[i] and 0x7FFFFFFF).toInt()) // reference_type 0 (media) + size
                out.putInt(durations[i].toInt())
                out.putInt(0x90000000.toInt()) // starts_with_SAP, SAP type 1
            }
            return out.array()
        }

        /** Through the safe client (see [MediaHttp]): the extension's headers go to its own host only, the app's User-Agent and Range anywhere. */
        private fun connect(url: String, method: String, headers: Map<String, String>, userAgent: String, range: String? = null) =
            MediaHttp.open(url, method, headers, buildMap { put("User-Agent", userAgent); range?.let { put("Range", it) } })

        private fun httpBytes(url: String, headers: Map<String, String>, userAgent: String): ByteArray =
            connect(url, "GET", headers, userAgent).use { c ->
                if (c.response.code !in 200..299) throw IOException("segment HTTP ${c.response.code}")
                c.response.body.bytes()
            }

        /** A segment's length: HEAD, else the total of a one-byte range. */
        internal fun size(
            url: String,
            headers: Map<String, String>,
            userAgent: String,
            open: (method: String, range: String?) -> app.myspoti.extensions.ExtensionMediaHttp.Opened = { method, range ->
                connect(url, method, headers, userAgent, range)
            },
        ): Long {
            open("HEAD", null).use { h ->
                val n = h.response.header("Content-Length")?.toLongOrNull() ?: -1L
                if (h.response.code == 200 && n >= 0 && !h.response.header("Content-Type").orEmpty().startsWith("text/", true)) return n
            }
            open("GET", "bytes=0-0").use { r ->
                val contentType = r.response.header("Content-Type").orEmpty()
                if (contentType.startsWith("text/", true)) throw IOException("invalid segment range")
                val range = r.response.header("Content-Range").orEmpty()
                if (r.response.code == 416 && range.trim() == "bytes */0") return 0L
                if (r.response.code == 200 && r.response.header("Content-Length")?.toLongOrNull() == 0L) return 0L
                if (r.response.code != 206 || !range.startsWith("bytes 0-0/")) throw IOException("invalid segment range")
                return range.substringAfter('/').toLongOrNull()?.takeIf { it > 0 }
                    ?: throw IOException("segment size unknown")
            }
        }
    }
}
