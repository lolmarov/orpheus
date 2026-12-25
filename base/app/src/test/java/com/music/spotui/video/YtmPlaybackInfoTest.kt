package com.music.spotui.video

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the fast player-response parser. A realistic adaptive-formats
 * response is synthesised with the common itags (140 AAC, 251 Opus, 136/137 H.264) and
 * parsed through [YtmPlaybackInfo.parse].
 */
class YtmPlaybackInfoTest {

    private val id = "dQw4w9WgXcQ"

    @Test fun directLinkMustCoverBothMetadataAndPlayerCacheWindows() {
        val link = "https://r1.googlevideo.com/videoplayback?itag=251&expire="
        val now = System.currentTimeMillis() / 1000
        assertEquals(null, YtmPlaybackInfo.directHttpsUrl(link + (now + 30 * 60)))
        val valid = link + (now + 60 * 60)
        assertEquals(valid, YtmPlaybackInfo.directHttpsUrl(valid))
    }

    @Test fun cachedVisitorDataReusesWithinTtlAndClearsOnAccountChange() {
        YtmPlaybackInfo.clearVisitorCache()
        var fetches = 0
        val v1 = YtmPlaybackInfo.cachedVisitorData("en|US", nowMs = 1_000L) { fetches++; "vis_1" }
        val v2 = YtmPlaybackInfo.cachedVisitorData("en|US", nowMs = 5_000L) { fetches++; "vis_2" }
        assertEquals("vis_1", v1)
        assertEquals("vis_1", v2)
        assertEquals(1, fetches)

        // Different locale fetches independently.
        val vFr = YtmPlaybackInfo.cachedVisitorData("fr|FR", nowMs = 5_000L) { fetches++; "vis_fr" }
        assertEquals("vis_fr", vFr)
        assertEquals(2, fetches)

        // Account/cache clear forces fresh fetch.
        YtmPlaybackInfo.clearVisitorCache()
        val v3 = YtmPlaybackInfo.cachedVisitorData("en|US", nowMs = 6_000L) { fetches++; "vis_3" }
        assertEquals("vis_3", v3)
        assertEquals(3, fetches)

        // Expired TTL forces fresh fetch.
        val v4 = YtmPlaybackInfo.cachedVisitorData("en|US", nowMs = 6_000L + 20 * 60_000L) { fetches++; "vis_4" }
        assertEquals("vis_4", v4)
        assertEquals(4, fetches)
        YtmPlaybackInfo.clearVisitorCache()
    }

    @Test
    fun keepsEveryDirectAudioAndVideoTier() {
        val info = YtmPlaybackInfo.parse(
            id,
            response(id, listOf(audio140(), audio251(), video136(), video137())),
        )

        assertEquals(setOf("140", "251"), info.audioStreams.map { it.id }.toSet())
        // Both the 720p and the 1080p tier must survive so the player can choose.
        assertEquals(setOf("136", "137"), info.videoOnlyStreams.map { it.id }.toSet())
        assertEquals(160, info.audioStreams.single { it.id == "251" }.averageBitrate)
        assertEquals("opus", info.audioStreams.single { it.id == "251" }.codec)
        assertEquals(720, info.videoOnlyStreams.single { it.id == "136" }.height)
        assertEquals(1080, info.videoOnlyStreams.single { it.id == "137" }.height)
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun neverSelectsAnAlreadyExpiredLinkFromAnOtherwiseCompleteResponse() {
        val dead = "https://r1.googlevideo.com/videoplayback?expire=1&itag=251"
        YtmPlaybackInfo.parse(id, response(id, listOf(format(251, OPUS, dead), video136())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun malformedPathIsNotAMediaLink() {
        val invalid = "https://r1.googlevideo.com/notmedia?itag=251"
        YtmPlaybackInfo.parse(id, response(id, listOf(format(251, OPUS, invalid), video136())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsAMismatchedVideoId() {
        YtmPlaybackInfo.parse(
            id,
            response("someOtherId", listOf(audio140(), audio251(), video136())),
        )
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsWhenThereIsNoUsableVideo() {
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), audio251())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsWhenThereIsNoUsableAudio() {
        YtmPlaybackInfo.parse(id, response(id, listOf(video136())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsWhenOpus251IsMissing() {
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), video136())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsWhenOnlyVideoTiersAbove720Exist() {
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), audio251(), video137())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun rejectsAnOpus251WithAMalformedUrl() {
        val bad = format(251, OPUS, url = "http://rr1---sn-abc.googlevideo.com/videoplayback")
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), bad, video136())))
    }

    @Test
    fun dropsACipherOnlyVideoTier() {
        val cipher = format(137, AVC1_1080, url = null, width = 1920, height = 1080, fps = 30)
        val info = YtmPlaybackInfo.parse(
            id,
            response(id, listOf(audio140(), audio251(), video136(), cipher)),
        )

        assertEquals(setOf("136"), info.videoOnlyStreams.map { it.id }.toSet())
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun ignoresTheDrcAudioAlternative() {
        val drc = format(251, OPUS, drc = true)
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), drc, video136())))
    }

    @Test(expected = YtmPlaybackInfo.FastUnavailable::class)
    fun ignoresANonDefaultLanguageDub() {
        val dub = format(251, OPUS, audioIsDefault = false)
        YtmPlaybackInfo.parse(id, response(id, listOf(audio140(), dub, video136())))
    }

    @Test
    fun parseAuthenticatedAcceptsAudioOnlyAndPremiumAac256() {
        val aac256 = format(141, AAC)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(
            response(id, listOf(aac256)),
        ) as JsonObject
        val info = YtmPlaybackInfo.parseAuthenticated(
            videoId = id,
            root = root,
            resolveFormatUrl = { f -> YtmPlaybackInfo.directHttpsUrl((f["url"] as? kotlinx.serialization.json.JsonPrimitive)?.content) },
        )
        assertEquals(listOf("141"), info.audioStreams.map { it.id })
        assertTrue(info.videoOnlyStreams.isEmpty())
    }

    @Test
    fun resolveAuthenticatedFormatUrlDecodesSignatureCipherAndThrottle() {
        val cipherFormat = format(251, OPUS, url = null)
        val resolved = YtmPlaybackInfo.resolveAuthenticatedFormatUrl(
            videoId = id,
            format = cipherFormat,
            deobfuscateSig = { _, s -> "DEC_$s" },
            deobfuscateThrottle = { _, u -> "$u&n=unthrottled" },
        )
        assertEquals(
            "https://rr1---sn-abc.googlevideo.com/videoplayback?sig=DEC_ABCDEF&n=unthrottled",
            resolved,
        )
    }

    @Test
    fun parseAuthenticatedThrowsNoAudioWhenSignatureDeobfuscationFails() {
        val cipherAudio = format(251, OPUS, url = null)
        val root = kotlinx.serialization.json.Json.parseToJsonElement(
            response(id, listOf(cipherAudio)),
        ) as JsonObject
        val err = runCatching {
            YtmPlaybackInfo.parseAuthenticated(
                videoId = id,
                root = root,
                resolveFormatUrl = { f ->
                    YtmPlaybackInfo.resolveAuthenticatedFormatUrl(
                        videoId = id,
                        format = f,
                        deobfuscateSig = { _, _ -> throw IllegalStateException("sig_boom") },
                        deobfuscateThrottle = { _, u -> u },
                    )
                },
            )
        }.exceptionOrNull()
        assertTrue("Expected FastUnavailable(noAudio), got $err", err is YtmPlaybackInfo.FastUnavailable && err.reason == "noAudio")
    }

    @Test
    fun resolveAuthenticatedFormatUrlRejectsForeignHost() {
        val bad = format(251, OPUS, url = "https://evil.example/videoplayback?itag=251")
        val resolved = YtmPlaybackInfo.resolveAuthenticatedFormatUrl(
            videoId = id,
            format = bad,
            deobfuscateSig = { _, s -> s },
            deobfuscateThrottle = { _, u -> u },
        )
        assertEquals(null, resolved)
    }

    // ---- Fixtures ----------------------------------------------------------------------

    private fun audio140() = format(140, AAC)

    private fun audio251() = format(251, OPUS)

    private fun video136() = format(136, AVC1_720, width = 1280, height = 720, fps = 30)

    private fun video137() = format(137, AVC1_1080, width = 1920, height = 1080, fps = 30)

    private fun format(
        itag: Int,
        mime: String,
        url: String? = "https://rr1---sn-abc.googlevideo.com/videoplayback?itag=$itag",
        width: Int = 0,
        height: Int = 0,
        fps: Int = 0,
        drc: Boolean? = null,
        audioIsDefault: Boolean? = null,
    ): JsonObject = buildJsonObject {
        put("itag", itag)
        put("mimeType", mime)
        if (url != null) {
            put("url", url)
        } else {
            put("signatureCipher", "s=ABCDEF&url=https%3A%2F%2Frr1---sn-abc.googlevideo.com%2Fvideoplayback")
        }
        put("bitrate", 128000)
        put("averageBitrate", 128000)
        if (height > 0) {
            put("width", width)
            put("height", height)
        }
        if (fps > 0) put("fps", fps)
        drc?.let { put("isDrc", it) }
        audioIsDefault?.let {
            put(
                "audioTrack",
                buildJsonObject {
                    put("id", "en.4")
                    put("audioIsDefault", it)
                },
            )
        }
    }

    private fun response(
        videoId: String,
        formats: List<JsonObject>,
        status: String = "OK",
    ): String = buildJsonObject {
        put("playabilityStatus", buildJsonObject { put("status", status) })
        put(
            "videoDetails",
            buildJsonObject {
                put("videoId", videoId)
                put("title", "Test Video")
                put("lengthSeconds", "210")
                put("author", "Uploader")
            },
        )
        put("streamingData", buildJsonObject { put("adaptiveFormats", JsonArray(formats)) })
    }.toString()

    @Test
    fun parseDirectFiltersDrmAndEnforcesRequireVideo() {
        val raw = response(
            videoId = "dQw4w9WgXcQ",
            formats = listOf(
                buildJsonObject {
                    put("itag", 140)
                    put("mimeType", AAC)
                    put("url", "https://rr1.googlevideo.com/videoplayback?itag=140&c=ANDROID_VR")
                },
                buildJsonObject {
                    put("itag", 136)
                    put("mimeType", AVC1_720)
                    put("height", 720)
                    put("drmFamilies", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("WIDEVINE"))))
                    put("url", "https://rr1.googlevideo.com/videoplayback?itag=136&c=ANDROID_VR")
                },
            ),
        )
        val audioOnly = YtmPlaybackInfo.parseDirect("dQw4w9WgXcQ", raw, requireVideo = false)
        assertEquals(1, audioOnly.audioStreams.size)
        assertEquals(0, audioOnly.videoOnlyStreams.size)

        val ex = try {
            YtmPlaybackInfo.parseDirect("dQw4w9WgXcQ", raw, requireVideo = true)
            null
        } catch (e: YtmPlaybackInfo.FastUnavailable) {
            e
        }
        assertEquals("noVideo", ex?.reason)

        val authRoot = kotlinx.serialization.json.Json.parseToJsonElement(raw) as JsonObject
        val authEx = try {
            YtmPlaybackInfo.parseAuthenticated("dQw4w9WgXcQ", authRoot, resolveFormatUrl = { (it["url"] as? kotlinx.serialization.json.JsonPrimitive)?.content }, requireVideo = true)
            null
        } catch (e: YtmPlaybackInfo.FastUnavailable) {
            e
        }
        assertEquals("noVideo", authEx?.reason)
    }

    private companion object {
        const val AAC = "audio/mp4; codecs=\"mp4a.40.2\""
        const val OPUS = "audio/webm; codecs=\"opus\""
        const val AVC1_720 = "video/mp4; codecs=\"avc1.64001F\""
        const val AVC1_1080 = "video/mp4; codecs=\"avc1.640028\""
    }
}
