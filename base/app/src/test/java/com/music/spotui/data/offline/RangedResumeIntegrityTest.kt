package com.music.spotui.data.offline

import app.myspoti.extensions.ExtensionMediaHttp
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class RangedResumeIntegrityTest {
    private lateinit var tempDir: File
    private val mediaUrl = "https://cdn.example.com/tracks/demo.flac"

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("ranged-resume-test").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    private fun sampleFlacBytes(size: Int = 2048, fill: Byte = 0x5A): ByteArray {
        val bytes = ByteArray(size) { fill }
        bytes[0] = 'f'.code.toByte()
        bytes[1] = 'L'.code.toByte()
        bytes[2] = 'a'.code.toByte()
        bytes[3] = 'C'.code.toByte()
        return bytes
    }

    private fun openedResponse(
        url: String = mediaUrl,
        code: Int,
        body: ByteArray,
        contentType: String? = "audio/flac",
        headers: Map<String, String> = emptyMap(),
    ): ExtensionMediaHttp.Opened {
        val httpUrl = url.toHttpUrl()
        val req = Request.Builder().url(httpUrl).build()
        val builder = Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody(contentType?.toMediaType()))
        if (contentType != null) builder.header("Content-Type", contentType)
        headers.forEach { (k, v) -> builder.header(k, v) }
        return ExtensionMediaHttp.Opened(builder.build(), httpUrl, 0, 1L)
    }

    @Test
    fun resumesFromPersistedPartWithIfRangeAndStitchesCleanFlac() {
        val full = sampleFlacBytes(4096, fill = 0x22)
        val part = File(tempDir, "track1.part")
        // Seed first 1000 bytes + matching .meta with ETag
        part.writeBytes(full.copyOfRange(0, 1000))
        OfflineDownloader.partMetaFile(part).writeText(
            """{"url":"$mediaUrl","etag":"\"sha-v1\"","total":${full.size}}""",
        )

        val seenHeaders = mutableListOf<Map<String, String>>()
        val ok = OfflineDownloader.rangedDownload(
            url = mediaUrl,
            out = part,
            knownTotal = -1L,
            verifyMagic = true,
            openHttp = { _, _, fixed, _ ->
                seenHeaders += fixed
                val range = fixed["Range"]!!
                assertEquals("bytes=1000-4095", range)
                assertEquals("\"sha-v1\"", fixed["If-Range"])
                openedResponse(
                    code = 206,
                    body = full.copyOfRange(1000, full.size),
                    headers = mapOf(
                        "ETag" to "\"sha-v1\"",
                        "Content-Range" to "bytes 1000-4095/${full.size}",
                    ),
                )
            },
        )

        assertTrue(ok)
        assertEquals(1, seenHeaders.size)
        assertArrayEquals(full, part.readBytes())
        assertFalse("Sidecar .meta must be cleaned up after completion", OfflineDownloader.partMetaFile(part).exists())
    }

    @Test
    fun serverReturning200OnResumeTruncatesFromByteZeroInsteadOfAppending() {
        val oldPartial = sampleFlacBytes(1024, fill = 0x11)
        val newFull = sampleFlacBytes(2048, fill = 0x77)
        val part = File(tempDir, "track2.part")
        part.writeBytes(oldPartial)
        OfflineDownloader.partMetaFile(part).writeText(
            """{"url":"$mediaUrl","etag":"\"old-etag\"","total":2048}""",
        )

        val ok = OfflineDownloader.rangedDownload(
            url = mediaUrl,
            out = part,
            knownTotal = -1L,
            verifyMagic = true,
            openHttp = { _, _, fixed, _ ->
                assertEquals("\"old-etag\"", fixed["If-Range"])
                // If-Range failed -> server sends 200 OK with full replacement file
                openedResponse(
                    code = 200,
                    body = newFull,
                    headers = mapOf(
                        "ETag" to "\"new-etag\"",
                        "Content-Length" to newFull.size.toString(),
                    ),
                )
            },
        )

        assertTrue(ok)
        assertArrayEquals("Must replace from byte 0, never append to stale partial", newFull, part.readBytes())
    }

    @Test
    fun mismatchedEtagOn206AndHttp416ResetFromByteZeroCleanly() {
        val replacement = sampleFlacBytes(2048, fill = 0x33)

        // Case 1: 206 with mismatched ETag -> truncates & restarts from byte 0
        val partEtag = File(tempDir, "track_etag.part")
        partEtag.writeBytes(sampleFlacBytes(512, fill = 0x09))
        OfflineDownloader.partMetaFile(partEtag).writeText(
            """{"url":"$mediaUrl","etag":"\"etag-A\"","total":2048}""",
        )
        var callsEtag = 0
        assertTrue(
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = partEtag,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, fixed, _ ->
                    callsEtag++
                    if (callsEtag == 1) {
                        assertEquals("bytes=512-2047", fixed["Range"])
                        openedResponse(
                            code = 206,
                            body = replacement.copyOfRange(512, replacement.size),
                            headers = mapOf(
                                "ETag" to "\"etag-B\"",
                                "Content-Range" to "bytes 512-2047/${replacement.size}",
                            ),
                        )
                    } else {
                        assertTrue(fixed["Range"]!!.startsWith("bytes=0-"))
                        openedResponse(
                            code = 206,
                            body = replacement,
                            headers = mapOf(
                                "ETag" to "\"etag-B\"",
                                "Content-Range" to "bytes 0-${replacement.size - 1}/${replacement.size}",
                            ),
                        )
                    }
                },
            ),
        )
        assertEquals(2, callsEtag)
        assertArrayEquals(replacement, partEtag.readBytes())

        // Case 2: 416 on stale oversized partial -> truncates & restarts from byte 0
        val part416 = File(tempDir, "track_416.part")
        part416.writeBytes(sampleFlacBytes(3000, fill = 0x09))
        OfflineDownloader.partMetaFile(part416).writeText(
            """{"url":"$mediaUrl","etag":"\"etag-old\"","total":4000}""",
        )
        var calls416 = 0
        assertTrue(
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = part416,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, fixed, _ ->
                    calls416++
                    if (calls416 == 1) {
                        openedResponse(
                            code = 416,
                            body = ByteArray(0),
                            contentType = "text/plain",
                            headers = mapOf("Content-Range" to "bytes */${replacement.size}"),
                        )
                    } else {
                        assertTrue(fixed["Range"]!!.startsWith("bytes=0-"))
                        openedResponse(
                            code = 200,
                            body = replacement,
                            headers = mapOf(
                                "ETag" to "\"etag-new\"",
                                "Content-Length" to replacement.size.toString(),
                            ),
                        )
                    }
                },
            ),
        )
        assertEquals(2, calls416)
        assertArrayEquals(replacement, part416.readBytes())
    }

    @Test
    fun rejectsHtmlContentTypeBeforeWritingBytesAndRejectsInvalidAudioMagic() {
        val part = File(tempDir, "html.part")
        try {
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = part,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, _, _ ->
                    openedResponse(
                        code = 200,
                        body = "<html><body>502 Bad Gateway</body></html>".toByteArray(),
                        contentType = "text/html; charset=utf-8",
                    )
                },
            )
            fail("Expected RejectedMediaException for text/html response")
        } catch (_: OfflineDownloader.RejectedMediaException) {
            // Expected
        }
        assertEquals("No HTML bytes may be written to .part", 0L, part.length())

        // Magic header validation: valid formats accepted, garbage/HTML rejected
        assertTrue(OfflineDownloader.hasValidAudioMagic("fLaC\u0000\u0000\u0000\u0022".toByteArray()))
        assertTrue(OfflineDownloader.hasValidAudioMagic(byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte())))
        assertTrue(OfflineDownloader.hasValidAudioMagic("OggS\u0000\u0002".toByteArray()))
        assertTrue(OfflineDownloader.hasValidAudioMagic("ID3\u0003\u0000".toByteArray()))
        assertTrue(OfflineDownloader.hasValidAudioMagic(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00)))
        assertFalse(OfflineDownloader.hasValidAudioMagic("<html>error</html>".toByteArray()))
        assertFalse(OfflineDownloader.hasValidAudioMagic("{\"error\":\"not_found\"}".toByteArray()))
        assertFalse(OfflineDownloader.hasValidAudioMagic(ByteArray(0)))

        // Audio Content-Type with corrupted/HTML body must fail magic check when verifyMagic=true
        val badMagicPart = File(tempDir, "badmagic.part")
        try {
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = badMagicPart,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, _, _ ->
                    openedResponse(
                        code = 200,
                        body = "NOT_AN_AUDIO_FILE_AT_ALL_12345".toByteArray(),
                        contentType = "application/octet-stream",
                    )
                },
            )
            fail("Expected RejectedMediaException for non-audio magic bytes")
        } catch (_: OfflineDownloader.RejectedMediaException) {
            // Expected
        }
    }

    @Test
    fun enospcMapsToDiskErrorAndExistingWorkingFileIsPreservedOnFailure() {
        val enospc = IOException("write failed: ENOSPC (No space left on device)")
        val miss = OfflineDownloader.classifyThrowableMissReason(enospc, online = true)
        assertEquals(FlacMissReason.DISK_ERROR, miss)
        assertEquals(
            DownloadErrorReason.DISK_ERROR,
            OfflineDownloader.inferErrorReason(enospc, miss, OfflineStatus.Failed),
        )

        // Existing working offline file must never be overwritten when replacement is rejected/failed
        val existing = File(tempDir, "existing.flac").apply { writeBytes(sampleFlacBytes(512, fill = 0x44)) }
        val staged = File(tempDir, "staged.part").apply { writeBytes("<html>oops</html>".toByteArray()) }
        assertFalse(OfflineDownloader.installDownloadedFile(staged, existing, previous = existing, accepted = true))
        assertFalse(OfflineDownloader.installDownloadedFile(staged, File(tempDir, "new.flac"), previous = existing, accepted = false))
        assertArrayEquals(sampleFlacBytes(512, fill = 0x44), existing.readBytes())
    }

    @Test
    fun weakEtagFallsBackToLastModifiedInIfRangeAnd416WithoutContentRangeRestartsFromZero() {
        val full = sampleFlacBytes(3072, fill = 0x61)

        // 1. Weak ETag + Last-Modified: If-Range MUST send Last-Modified, NEVER W/"..."
        val partWeak = File(tempDir, "weak.part")
        partWeak.writeBytes(full.copyOfRange(0, 1024))
        val lastMod = "Wed, 21 Oct 2026 07:28:00 GMT"
        OfflineDownloader.partMetaFile(partWeak).writeText(
            """{"url":"$mediaUrl","etag":"W/\"weak-etag-1\"","lastModified":"$lastMod","total":${full.size}}""",
        )
        assertTrue(
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = partWeak,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, fixed, _ ->
                    assertEquals(lastMod, fixed["If-Range"])
                    openedResponse(
                        code = 206,
                        body = full.copyOfRange(1024, full.size),
                        headers = mapOf(
                            "ETag" to "W/\"weak-etag-1\"",
                            "Last-Modified" to lastMod,
                            "Content-Range" to "bytes 1024-${full.size - 1}/${full.size}",
                        ),
                    )
                },
            ),
        )
        assertArrayEquals(full, partWeak.readBytes())

        // 2. 416 with missing Content-Range MUST NOT mark partial file complete -> restarts cleanly from byte 0
        val part416NoCr = File(tempDir, "no_cr_416.part")
        part416NoCr.writeBytes(full.copyOfRange(0, 512))
        OfflineDownloader.partMetaFile(part416NoCr).writeText(
            """{"url":"$mediaUrl","etag":"\"strong-1\"","total":-1}""",
        )
        var calls = 0
        assertTrue(
            OfflineDownloader.rangedDownload(
                url = mediaUrl,
                out = part416NoCr,
                knownTotal = -1L,
                verifyMagic = true,
                openHttp = { _, _, fixed, _ ->
                    calls++
                    if (calls == 1) {
                        openedResponse(code = 416, body = ByteArray(0), contentType = "text/plain")
                    } else {
                        assertTrue(fixed["Range"]!!.startsWith("bytes=0-"))
                        openedResponse(
                            code = 200,
                            body = full,
                            headers = mapOf("Content-Length" to full.size.toString()),
                        )
                    }
                },
            ),
        )
        assertEquals(2, calls)
        assertArrayEquals(full, part416NoCr.readBytes())
    }

    @Test
    fun rejectsProblemJsonLdJsonJavascriptAndSurfacesGrant401Immediately() {
        assertTrue(OfflineDownloader.isRejectedMediaContentType("application/problem+json"))
        assertTrue(OfflineDownloader.isRejectedMediaContentType("application/ld+json; charset=utf-8"))
        assertTrue(OfflineDownloader.isRejectedMediaContentType("application/javascript"))
        assertFalse(OfflineDownloader.isRejectedMediaContentType("audio/flac"))
        assertFalse(OfflineDownloader.isRejectedMediaContentType("application/octet-stream"))

        val part401 = File(tempDir, "grant401.part")
        var attempts = 0
        try {
            OfflineDownloader.rangedDownload(
                url = "https://sources.example.com/v1/grants/g_expired",
                out = part401,
                knownTotal = -1L,
                openHttp = { _, _, _, _ ->
                    attempts++
                    openedResponse(
                        url = "https://sources.example.com/v1/grants/g_expired",
                        code = 401,
                        body = """{"error":"session_expired"}""".toByteArray(),
                        contentType = "application/json",
                    )
                },
            )
            fail("Expected GatewayUnauthorizedException on grant 401")
        } catch (_: OfflineDownloader.GatewayUnauthorizedException) {
            // Expected
        }
        assertEquals("Grant 401 must fail fast for token refresh without 3x blind retries", 1, attempts)
    }
}
