package com.music.spotui.extensions

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import app.myspoti.extensions.ExtensionMediaHttp
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.net.InetSocketAddress
import java.util.Collections

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class MediaDataSourceContinuationTest {

    private val client = OkHttpClient.Builder().followRedirects(false).build()

    private fun payload(size: Int): ByteArray = ByteArray(size) { i -> ((i * 31 + 17) and 0xFF).toByte() }

    private fun withServer(
        handler: (HttpExchange) -> Unit,
        block: (baseUrl: String) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            try {
                handler(ex)
            } finally {
                ex.close()
            }
        }
        server.start()
        try {
            block("http://127.0.0.1:${server.address.port}")
        } finally {
            server.stop(0)
        }
    }

    private fun localOpener(
        url: String,
        headers: Map<String, String>,
        fixed: Map<String, String>,
        @Suppress("UNUSED_PARAMETER") timeoutMs: Int,
    ): ExtensionMediaHttp.Opened {
        val reqBuilder = Request.Builder().url(url)
        headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        fixed.forEach { (k, v) -> reqBuilder.header(k, v) }
        val req = reqBuilder.build()
        val resp = client.newCall(req).execute()
        return ExtensionMediaHttp.Opened(resp, req.url, 0, 1L)
    }

    private fun readAll(ds: MediaDataSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val n = ds.read(buf, 0, buf.size)
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @Test
    fun `contentRangeBounds parses numeric bounds without raw strings`() {
        assertEquals(Triple(0L, 524_287L, 2_097_152L), contentRangeBounds("bytes 0-524287/2097152"))
        assertEquals(Triple(524_288L, 1_000_000L, null), contentRangeBounds("bytes 524288-1000000/*"))
        assertNull(contentRangeBounds("invalid"))
        assertNull(contentRangeBounds(null))
    }

    @Test
    fun `variant A refreshes 403 continuation once without retrying dead URL and matches byte for byte`() {
        val data = payload(2 * 1024 * 1024 + 123)
        val seenRequests = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        withServer(handler = { ex ->
            val path = ex.requestURI.path
            val range = ex.requestHeaders.getFirst("Range")
            seenRequests += path to range
            when {
                path == "/old" && range == "bytes=0-524287" -> {
                    ex.responseHeaders.add("Content-Range", "bytes 0-524287/${data.size}")
                    ex.sendResponseHeaders(206, 524_288L)
                    ex.responseBody.write(data, 0, 524_288)
                }
                path == "/old" -> {
                    ex.sendResponseHeaders(403, 0)
                }
                path == "/fresh" && range == "bytes=524288-" -> {
                    val rem = data.size - 524_288
                    ex.responseHeaders.add("Content-Range", "bytes 524288-${data.size - 1}/${data.size}")
                    ex.sendResponseHeaders(206, rem.toLong())
                    ex.responseBody.write(data, 524_288, rem)
                }
                else -> ex.sendResponseHeaders(400, 0)
            }
        }) { base ->
            val refreshPositions = mutableListOf<Pair<Long, Int>>()
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = true
                splitAudioContinuations = false
                onContinuationRefused = { pos, code ->
                    refreshPositions += pos to code
                    DataSpec.Builder()
                        .setUri(Uri.parse("$base/fresh?clen=${data.size}"))
                        .setPosition(pos)
                        .setLength(C.LENGTH_UNSET.toLong())
                        .build()
                }
            }
            try {
                ds.open(DataSpec(Uri.parse("$base/old?clen=${data.size}")))
                val actual = readAll(ds)
                assertArrayEquals(data, actual)
                assertEquals(listOf(524_288L to 403), refreshPositions)
                // Boundary bytes around 512 KiB
                assertEquals(data[524_287], actual[524_287])
                assertEquals(data[524_288], actual[524_288])
                assertEquals(data[524_289], actual[524_289])
                // Dead URL /old continuation must be hit ONCE only (no duplicate retry before refresh).
                assertEquals(1, seenRequests.count { it.first == "/old" && it.second == "bytes=524288-" })
                assertEquals(1, seenRequests.count { it.first == "/fresh" })
            } finally {
                ds.close()
            }
        }
    }

    @Test
    fun `variant B opens continuous stream without artificial 512KiB split while preserving bounded reads and seeks`() {
        val data = payload(1_200_000)
        val seenRanges = Collections.synchronizedList(mutableListOf<String?>())
        withServer(handler = { ex ->
            val range = ex.requestHeaders.getFirst("Range")
            seenRanges += range
            when (range) {
                null -> {
                    ex.sendResponseHeaders(200, data.size.toLong())
                    ex.responseBody.write(data)
                }
                "bytes=100-199" -> {
                    ex.responseHeaders.add("Content-Range", "bytes 100-199/${data.size}")
                    ex.sendResponseHeaders(206, 100)
                    ex.responseBody.write(data, 100, 100)
                }
                "bytes=600000-" -> {
                    val rem = data.size - 600_000
                    ex.responseHeaders.add("Content-Range", "bytes 600000-${data.size - 1}/${data.size}")
                    ex.sendResponseHeaders(206, rem.toLong())
                    ex.responseBody.write(data, 600_000, rem)
                }
                else -> ex.sendResponseHeaders(400, 0)
            }
        }) { base ->
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = false
            }
            try {
                ds.open(DataSpec(Uri.parse("$base/audio?clen=${data.size}")))
                assertArrayEquals(data, readAll(ds))
                ds.close()

                // Bounded cache gap read keeps Range.
                ds.open(DataSpec.Builder().setUri(Uri.parse("$base/audio?clen=${data.size}")).setPosition(100).setLength(100).build())
                assertArrayEquals(data.copyOfRange(100, 200), readAll(ds))
                ds.close()

                // Seek keeps Range from requested offset.
                ds.open(DataSpec.Builder().setUri(Uri.parse("$base/audio?clen=${data.size}")).setPosition(600_000).setLength(C.LENGTH_UNSET.toLong()).build())
                assertArrayEquals(data.copyOfRange(600_000, data.size), readAll(ds))
            } finally {
                ds.close()
            }
        }
        assertEquals(listOf(null, "bytes=100-199", "bytes=600000-"), seenRanges)
    }

    @Test
    fun `repeated 403 on refreshed continuation stops without looping`() {
        val data = payload(600_000)
        var refreshes = 0
        withServer(handler = { ex ->
            val path = ex.requestURI.path
            val range = ex.requestHeaders.getFirst("Range")
            if (path == "/old" && range == "bytes=0-524287") {
                ex.responseHeaders.add("Content-Range", "bytes 0-524287/${data.size}")
                ex.sendResponseHeaders(206, 524_288L)
                ex.responseBody.write(data, 0, 524_288)
            } else {
                ex.sendResponseHeaders(403, 0)
            }
        }) { base ->
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = true
                splitAudioContinuations = false
                onContinuationRefused = { pos, _ ->
                    refreshes++
                    DataSpec.Builder().setUri(Uri.parse("$base/fresh?clen=${data.size}")).setPosition(pos).build()
                }
            }
            val err = runCatching {
                ds.open(DataSpec(Uri.parse("$base/old?clen=${data.size}")))
                readAll(ds)
            }.exceptionOrNull()
            ds.close()
            assertTrue(err is HttpDataSource.InvalidResponseCodeException && err.responseCode == 403)
            assertEquals(1, refreshes)
        }
    }

    @Test
    fun `http 200 ignoring range skips accurately and wrong 206 start fails without splicing`() {
        val data = payload(20_000)
        withServer(handler = { ex ->
            when (ex.requestURI.path) {
                "/ok200" -> {
                    ex.sendResponseHeaders(200, data.size.toLong())
                    ex.responseBody.write(data)
                }
                "/wrong206" -> {
                    ex.responseHeaders.add("Content-Range", "bytes 0-${data.size - 1}/${data.size}")
                    ex.sendResponseHeaders(206, data.size.toLong())
                    ex.responseBody.write(data)
                }
                "/eof416" -> {
                    ex.responseHeaders.add("Content-Range", "bytes */${data.size}")
                    ex.sendResponseHeaders(416, 0)
                }
                "/mid416" -> {
                    ex.responseHeaders.add("Content-Range", "bytes */${data.size}")
                    ex.sendResponseHeaders(416, 0)
                }
                "/trunc" -> {
                    ex.sendResponseHeaders(200, data.size.toLong())
                    ex.responseBody.write(data, 0, 1000)
                }
                else -> ex.sendResponseHeaders(404, 0)
            }
        }) { base ->
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = false
            }
            try {
                // 200 ignoring Range skips bytes accurately
                ds.open(DataSpec.Builder().setUri(Uri.parse("$base/ok200")).setPosition(5_000).build())
                assertArrayEquals(data.copyOfRange(5_000, data.size), readAll(ds))
                ds.close()

                // Wrong 206 start offset fails instead of splicing wrong bytes
                val bad = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/wrong206")).setPosition(5_000).build())
                }.exceptionOrNull()
                assertTrue("Expected HttpDataSourceException for wrong 206 start, got $bad", bad is HttpDataSource.HttpDataSourceException)
                ds.close()

                // 416 at exact EOF returns 0 cleanly
                assertEquals(0L, ds.open(DataSpec.Builder().setUri(Uri.parse("$base/eof416")).setPosition(data.size.toLong()).build()))
                ds.close()

                // 416 mid-file fails cleanly
                val mid = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/mid416")).setPosition(5_000).build())
                }.exceptionOrNull()
                assertTrue(mid is HttpDataSource.InvalidResponseCodeException && mid.responseCode == 416)
                ds.close()

                // Truncated response throws EOFException
                val trunc = runCatching {
                    ds.open(DataSpec(Uri.parse("$base/trunc")))
                    readAll(ds)
                }.exceptionOrNull()
                assertTrue(
                    "Expected EOFException/HttpDataSourceException on truncated body, got $trunc",
                    trunc is EOFException || trunc is HttpDataSource.HttpDataSourceException,
                )
            } finally {
                ds.close()
            }
        }
    }

    @Test
    fun `bounded continuation refresh preserves remaining DataSpec length without over-reading`() {
        val data = payload(900_000)
        val requestedTotal = 700_000L
        val seenFreshRanges = Collections.synchronizedList(mutableListOf<String?>())
        withServer(handler = { ex ->
            val path = ex.requestURI.path
            val range = ex.requestHeaders.getFirst("Range")
            when {
                path == "/old" && range == "bytes=0-524287" -> {
                    ex.responseHeaders.add("Content-Range", "bytes 0-524287/${data.size}")
                    ex.sendResponseHeaders(206, 524_288L)
                    ex.responseBody.write(data, 0, 524_288)
                }
                path == "/old" -> ex.sendResponseHeaders(403, 0)
                path == "/fresh" -> {
                    seenFreshRanges += range
                    val expectedEnd = requestedTotal - 1
                    val expectedLen = (requestedTotal - 524_288L).toInt()
                    ex.responseHeaders.add("Content-Range", "bytes 524288-$expectedEnd/${data.size}")
                    ex.sendResponseHeaders(206, expectedLen.toLong())
                    ex.responseBody.write(data, 524_288, expectedLen)
                }
                else -> ex.sendResponseHeaders(400, 0)
            }
        }) { base ->
            val originalSpec = DataSpec.Builder()
                .setUri(Uri.parse("$base/old?clen=${data.size}"))
                .setPosition(0L)
                .setLength(C.LENGTH_UNSET.toLong())
                .build()
            var computedRemaining = -1L
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = true
                splitAudioContinuations = false
                onContinuationRefused = { pos, _ ->
                    val remainingLength = (requestedTotal - pos).coerceAtLeast(0L)
                    computedRemaining = remainingLength
                    originalSpec.buildUpon()
                        .setUri(Uri.parse("$base/fresh?clen=${data.size}"))
                        .setPosition(pos)
                        .setLength(remainingLength)
                        .build()
                }
            }
            try {
                ds.open(originalSpec)
                val actual = readAll(ds)
                assertEquals(requestedTotal - 524_288L, computedRemaining)
                assertEquals(requestedTotal.toInt(), actual.size)
                assertArrayEquals(data.copyOfRange(0, requestedTotal.toInt()), actual)
                assertEquals(listOf("bytes=524288-699999"), seenFreshRanges)
            } finally {
                ds.close()
            }
        }
    }

    @Test
    fun `rejects 206 with missing malformed or mismatched Content-Range and non-200 non-206 2xx on ranged read`() {
        val data = payload(10_000)
        withServer(handler = { ex ->
            when (ex.requestURI.path) {
                "/no-cr" -> {
                    ex.sendResponseHeaders(206, 1_000L)
                    ex.responseBody.write(data, 0, 1_000)
                }
                "/bad-cr" -> {
                    ex.responseHeaders.add("Content-Range", "bytes */${data.size}")
                    ex.sendResponseHeaders(206, 1_000L)
                    ex.responseBody.write(data, 0, 1_000)
                }
                "/zero-wrong-start" -> {
                    ex.responseHeaders.add("Content-Range", "bytes 100-999/${data.size}")
                    ex.sendResponseHeaders(206, 900L)
                    ex.responseBody.write(data, 100, 900)
                }
                "/ranged-204" -> {
                    ex.sendResponseHeaders(204, -1L)
                }
                else -> ex.sendResponseHeaders(404, 0)
            }
        }) { base ->
            val ds = MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                splitAudioFirstPart = false
            }
            try {
                // 1) 206 at pos=524288 with missing Content-Range
                val noCr = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/no-cr")).setPosition(524_288L).build())
                }.exceptionOrNull()
                assertTrue("Expected HttpDataSourceException for 206 without Content-Range, got $noCr", noCr is HttpDataSource.HttpDataSourceException)
                ds.close()

                // 2) 206 at pos=524288 with malformed Content-Range ("bytes */N")
                val badCr = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/bad-cr")).setPosition(524_288L).build())
                }.exceptionOrNull()
                assertTrue("Expected HttpDataSourceException for 206 with malformed Content-Range, got $badCr", badCr is HttpDataSource.HttpDataSourceException)
                ds.close()

                // 3) 206 at pos=0 with wrong start offset
                val zeroWrong = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/zero-wrong-start")).setPosition(0L).build())
                }.exceptionOrNull()
                assertTrue("Expected HttpDataSourceException for 206 at pos=0 with wrong start, got $zeroWrong", zeroWrong is HttpDataSource.HttpDataSourceException)
                ds.close()

                // 4) 204 on ranged position > 0
                val ranged204 = runCatching {
                    ds.open(DataSpec.Builder().setUri(Uri.parse("$base/ranged-204")).setPosition(5_000L).build())
                }.exceptionOrNull()
                assertTrue("Expected HttpDataSourceException for 204 on ranged read, got $ranged204", ranged204 is HttpDataSource.HttpDataSourceException)
            } finally {
                ds.close()
            }
        }
    }

    @Test
    fun `production default bounds every native audio and video chunk including tails and small files`() {
        assertTrue(MediaRangePolicy.splitAudioFirstPart)
        assertTrue(MediaRangePolicy.splitAudioContinuations)
        assertTrue(MediaRangePolicy.splitVideoParts)

        val audioData = payload(1_200_000)
        val smallData = payload(300_000)
        val videoData = payload(2_500_000)
        val seen = Collections.synchronizedList(mutableListOf<Pair<String, String?>>())
        var failedOnce = false
        var refreshes = 0

        fun serveSlice(ex: com.sun.net.httpserver.HttpExchange, data: ByteArray, range: String?) {
            val m = Regex("""bytes=(\d+)-(\d+)""").matchEntire(range.orEmpty())
            if (m == null) {
                ex.sendResponseHeaders(400, 0)
                return
            }
            val start = m.groupValues[1].toInt()
            val end = m.groupValues[2].toInt()
            val len = end - start + 1
            ex.responseHeaders.add("Content-Range", "bytes $start-$end/${data.size}")
            ex.sendResponseHeaders(206, len.toLong())
            ex.responseBody.write(data, start, len)
        }

        withServer(handler = { ex ->
            val path = ex.requestURI.path
            val range = ex.requestHeaders.getFirst("Range")
            seen += path to range
            when (path) {
                "/audio" -> serveSlice(ex, audioData, range)
                "/small" -> serveSlice(ex, smallData, range)
                "/audio-refuse-old" -> {
                    if (range == "bytes=524288-1048575" && !failedOnce) {
                        failedOnce = true
                        ex.sendResponseHeaders(403, 0)
                    } else {
                        serveSlice(ex, audioData, range)
                    }
                }
                "/audio-refuse-fresh" -> serveSlice(ex, audioData, range)
                "/video" -> serveSlice(ex, videoData, range)
                else -> ex.sendResponseHeaders(404, 0)
            }
        }) { base ->
            // 1) 1.2 MB native audio -> one bounded request, no forced reconnect at 512 KiB
            MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
            }.let { ds ->
                try {
                    ds.open(DataSpec(Uri.parse("$base/audio?clen=${audioData.size}")))
                    assertArrayEquals(audioData, readAll(ds))
                } finally { ds.close() }
            }
            // 2) Small 300 KB native audio -> single bounded 0..299999 Range (never HTTP 200)
            MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
            }.let { ds ->
                try {
                    ds.open(DataSpec(Uri.parse("$base/small?clen=${smallData.size}")))
                    assertArrayEquals(smallData, readAll(ds))
                } finally { ds.close() }
            }
            // 3) 403 on chunk 2 refreshes once and keeps bounding chunk 3
            MediaDataSource(nativeVideo = false, httpOpener = ::localOpener, clockMs = { 100L }).apply {
                nativeYtm = true
                audioPartBytes = 524_288L // exercise three continuations with a small fixture
                onContinuationRefused = { pos, code ->
                    assertEquals(524_288L, pos)
                    assertEquals(403, code)
                    refreshes++
                    DataSpec.Builder().setUri(Uri.parse("$base/audio-refuse-fresh?clen=${audioData.size}")).setPosition(pos).build()
                }
            }.let { ds ->
                try {
                    ds.open(DataSpec(Uri.parse("$base/audio-refuse-old?clen=${audioData.size}")))
                    assertArrayEquals(audioData, readAll(ds))
                } finally { ds.close() }
            }
            // 4) 2.5 MB video bounds its tail chunk too
            MediaDataSource(nativeVideo = true, httpOpener = ::localOpener, clockMs = { 100L }).let { ds ->
                try {
                    ds.open(DataSpec(Uri.parse("$base/video?clen=${videoData.size}")))
                    assertArrayEquals(videoData, readAll(ds))
                } finally { ds.close() }
            }
        }

        assertEquals(1, refreshes)
        assertEquals(
            listOf("bytes=0-1199999"),
            seen.filter { it.first == "/audio" }.map { it.second },
        )
        assertEquals(listOf("bytes=0-299999"), seen.filter { it.first == "/small" }.map { it.second })
        assertEquals(
            listOf("bytes=0-524287", "bytes=524288-1048575"),
            seen.filter { it.first == "/audio-refuse-old" }.map { it.second },
        )
        assertEquals(
            listOf("bytes=524288-1048575", "bytes=1048576-1199999"),
            seen.filter { it.first == "/audio-refuse-fresh" }.map { it.second },
        )
        assertEquals(
            listOf("bytes=0-2097151", "bytes=2097152-2499999"),
            seen.filter { it.first == "/video" }.map { it.second },
        )
    }
}
