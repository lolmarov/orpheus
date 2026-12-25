package com.music.spotui.video

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.services.youtube.ItagItem
import org.schabi.newpipe.extractor.services.youtube.YoutubeJavaScriptPlayerManager
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.IOException
import java.net.URI
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * Fast playback metadata: one public player response per cold key, parsed into
 * native [StreamInfo] streams instead of the full [StreamInfo.getInfo] extraction.
 *
 * Only a successful, matching, non-live public recording whose adaptive formats carry
 * direct HTTPS googlevideo URLs is accepted. Everything else (and every failure that is
 * not a cancellation) falls back once to the existing full [YouTubeSource.info], which
 * keeps the current behaviour for restricted, live, cipher-only or unexpected answers.
 *
 * The result is shared read-only through a [SingleFlightCache] owned by [YouTubeSource],
 * keyed by the caller's canonical id + locale key: one request per key, never mutated.
 */
internal object YtmPlaybackInfo {

    const val ANDROID_VR_CLIENT_VERSION = "1.65.10"
    const val ANDROID_VR_USER_AGENT =
        "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip"

    /** The fast answer cannot represent this recording; the caller must use full info. */
    class FastUnavailable(val reason: String) : IOException("Fast playback metadata unavailable: $reason")

    // ---- Fetch -------------------------------------------------------------------------

    private const val VISITOR_TTL_MS = 20 * 60_000L
    private const val GAPIS_V1_URL = "https://youtubei.googleapis.com/youtubei/v1/"
    private const val YOUTUBEI_V1_URL = "https://www.youtube.com/youtubei/v1/"
    private data class CachedVisitor(val value: String, val atMs: Long)
    private val visitorCache = java.util.concurrent.ConcurrentHashMap<String, CachedVisitor>()

    internal fun clearVisitorCache() {
        visitorCache.clear()
    }

    internal fun cachedVisitorData(
        localeKey: String,
        nowMs: Long = System.nanoTime() / 1_000_000L,
        fetch: () -> String,
    ): String {
        val hit = visitorCache[localeKey]
        if (hit != null && nowMs - hit.atMs in 0L until VISITOR_TTL_MS) return hit.value
        val fresh = fetch()
        if (fresh.isNotBlank()) {
            visitorCache[localeKey] = CachedVisitor(fresh, nowMs)
        }
        return fresh
    }

    /**
     * Fetches the VisionOS player response reusing cached `visitorData` on the same
     * `youtubei.googleapis.com` host (avoiding a second cold TLS handshake and repeat `visitor_id`
     * round-trips). When [strict] is false, accepts non-Opus251 or audio-only direct responses
     * without falling back to full extraction. Retries once with a fresh `visitorData` if
     * playability is non-OK.
     */
    fun fetch(videoId: String, locale: Locale, requireVideo: Boolean = false, strict: Boolean = true): StreamInfo {
        val country = ContentCountry(locale.country.ifBlank { "US" })
        val localization = Localization(locale.language, locale.country.ifBlank { null })
        val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
        val localeKey = "${localization.languageCode}|${country.countryCode}"
        val clientInfo = org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo.ofVisionOsClient()
        val ua = YoutubeParsingHelper.getVisionOsUserAgent(localization)
        val headers = mapOf(
            "User-Agent" to listOf(ua),
            "X-Goog-Api-Format-Version" to listOf("2"),
        )
        fun requestWithVisitor(visitor: String): String {
            clientInfo.clientInfo.visitorData = visitor
            val builder = YoutubeParsingHelper.prepareJsonBuilder(localization, country, clientInfo, null)
                .value("videoId", videoId)
                .value("cpn", cpn)
                .value("contentCheckOk", true)
                .value("racyCheckOk", true)
            val body = com.grack.nanojson.JsonWriter.string(builder.done()).toByteArray(Charsets.UTF_8)
            val t = YoutubeParsingHelper.generateTParameter()
            val url = "${GAPIS_V1_URL}player?t=$t&id=$videoId&prettyPrint=false"
            val resp = org.schabi.newpipe.extractor.NewPipe.getDownloader()
                .postWithContentTypeJson(url, headers, body, localization)
            return YoutubeParsingHelper.getValidJsonResponseBody(resp)
        }
        fun parseResponse(raw: String): StreamInfo =
            if (strict) parse(videoId, raw) else parseDirect(videoId, raw, requireVideo = requireVideo)
        val visitor = cachedVisitorData(localeKey) {
            YoutubeParsingHelper.getVisitorDataFromInnertube(
                clientInfo, localization, country, headers, YOUTUBEI_V1_URL, null, false,
            )
        }
        val text = requestWithVisitor(visitor)
        return try {
            parseResponse(text)
        } catch (e: FastUnavailable) {
            if (e.reason != "playability" && e.reason != "playability_login_required") throw e
            visitorCache.remove(localeKey)
            val refreshedVisitor = cachedVisitorData(localeKey) {
                YoutubeParsingHelper.getVisitorDataFromInnertube(
                    clientInfo, localization, country, headers, YOUTUBEI_V1_URL, null, false,
                )
            }
            parseResponse(requestWithVisitor(refreshedVisitor))
        }
    }

    /** Convenience direct VisionOS fetch that accepts audio-only / AAC / VP9 / H.264 tiers. */
    fun fetchVisionOs(videoId: String, locale: Locale, requireVideo: Boolean = false): StreamInfo =
        fetch(videoId, locale, requireVideo = requireVideo, strict = false)

    /**
     * Fast direct playback via `ANDROID_VR` client (direct HTTPS googlevideo URLs, no `base.js`,
     * no `signatureCipher`/`n`-param deobfuscation, no `poToken`).
     */
    fun fetchAndroidVr(videoId: String, locale: Locale, requireVideo: Boolean = false): StreamInfo {
        val cpn = YoutubeParsingHelper.generateContentPlaybackNonce()
        val gl = app.myspoti.ytmusic.InnerTube.sanitizeCountry(locale.country)
        val localization = Localization("en", gl)
        val headers = mapOf(
            "User-Agent" to listOf(ANDROID_VR_USER_AGENT),
            "X-YouTube-Client-Name" to listOf("28"),
            "X-YouTube-Client-Version" to listOf(ANDROID_VR_CLIENT_VERSION),
            "X-Goog-Api-Format-Version" to listOf("2"),
        )
        val body = """{"context":{"client":{"clientName":"ANDROID_VR","clientVersion":"$ANDROID_VR_CLIENT_VERSION","deviceMake":"Oculus","deviceModel":"Quest 3","osName":"Android","osVersion":"12L","androidSdkVersion":32,"hl":"en","gl":"$gl"}},"videoId":"$videoId","cpn":"$cpn","contentCheckOk":true,"racyCheckOk":true}"""
            .toByteArray(Charsets.UTF_8)
        val url = "${GAPIS_V1_URL}player?prettyPrint=false"
        val resp = org.schabi.newpipe.extractor.NewPipe.getDownloader()
            .postWithContentTypeJson(url, headers, body, localization)
        val text = YoutubeParsingHelper.getValidJsonResponseBody(resp)
        val info = parseDirect(videoId, text, requireVideo = requireVideo)
        app.myspoti.host.android.Logbook.log(
            "ytm-vr: resolved ref=${app.myspoti.host.android.Logbook.aliasFor(videoId)} audio=${info.audioStreams.size} video=${info.videoOnlyStreams.size}",
        )
        return info
    }

    /** Parses a direct-URL player response (e.g. `ANDROID_VR`) without requiring Opus 251 or H.264<=720p. */
    internal fun parseDirect(videoId: String, response: String, requireVideo: Boolean = false): StreamInfo {
        val root = runCatching { Json.parseToJsonElement(response) as? JsonObject }.getOrNull()
            ?: throw FastUnavailable("malformed")
        val status = root.obj("playabilityStatus")?.str("status")
        if (status != "OK") throw FastUnavailable("playability_${status.orEmpty().lowercase(Locale.US)}")
        val details = root.obj("videoDetails") ?: throw FastUnavailable("details")
        if (details.str("videoId") != videoId) throw FastUnavailable("videoId")
        if (details.bool("isLive") == true || details.bool("isLiveContent") == true ||
            details.bool("isLiveNow") == true
        ) throw FastUnavailable("live")
        val streamingData = root.obj("streamingData") ?: throw FastUnavailable("formats")
        val adaptiveObjects = streamingData.arr("adaptiveFormats")?.mapNotNull { it as? JsonObject }.orEmpty()
        val progressiveObjects = streamingData.arr("formats")?.mapNotNull { it as? JsonObject }.orEmpty()
        var audio = adaptiveObjects.mapNotNull { format -> audioStream(format)?.let { it to format } }
        if (audio.isEmpty() && progressiveObjects.isNotEmpty()) {
            audio = progressiveObjects.mapNotNull { format -> audioStream(format)?.let { it to format } }
        }
        val videos = adaptiveObjects.mapNotNull { format -> videoStream(format)?.let { it to format } }
        if (audio.isEmpty()) throw FastUnavailable("noAudio")
        if (requireVideo && videos.isEmpty()) throw FastUnavailable("noVideo")
        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val info = StreamInfo(
            ServiceList.YouTube.serviceId, watchUrl, watchUrl, StreamType.VIDEO_STREAM,
            videoId, details.str("title").orEmpty(), 0,
        )
        details.str("lengthSeconds")?.toLongOrNull()?.let { info.setDuration(it) }
        details.str("author")?.let { info.setUploaderName(it) }
        info.setAudioStreams(audio.map { it.first })
        info.setVideoOnlyStreams(videos.map { it.first })
        return info
    }

    // ---- Parse (pure, fed by fake data in tests) ---------------------------------------

    /**
     * Parses a player response into one native [StreamInfo] that keeps every usable direct
     * audio and video-only tier, so the player can still choose a quality. The short path is
     * only served when the original high Opus track (itag 251) and at least one H.264/MP4
     * video tier at 720p or below are present; anything else throws [FastUnavailable].
     */
    fun parse(videoId: String, response: String): StreamInfo {
        val root = runCatching { Json.parseToJsonElement(response) as? JsonObject }.getOrNull()
            ?: throw FastUnavailable("malformed")

        val status = root.obj("playabilityStatus")?.str("status")
        if (status != "OK") throw FastUnavailable("playability")
        val details = root.obj("videoDetails") ?: throw FastUnavailable("details")
        if (details.str("videoId") != videoId) throw FastUnavailable("videoId")
        if (details.bool("isLive") == true || details.bool("isLiveContent") == true ||
            details.bool("isLiveNow") == true
        ) throw FastUnavailable("live")

        val formats = root.obj("streamingData")?.arr("adaptiveFormats") ?: throw FastUnavailable("formats")
        val objects = formats.mapNotNull { it as? JsonObject }

        val audio = objects.mapNotNull { format -> audioStream(format)?.let { it to format } }
        val videos = objects.mapNotNull { format -> videoStream(format)?.let { it to format } }

        if (audio.isEmpty()) throw FastUnavailable("noAudio")
        if (audio.none { (stream, format) -> isOpusHigh(stream, format) }) {
            throw FastUnavailable("noOpus251")
        }
        if (videos.none { (_, format) -> isAvc1Mp4AtMost720(format) }) {
            throw FastUnavailable("noVideo")
        }

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val info = StreamInfo(
            ServiceList.YouTube.serviceId, watchUrl, watchUrl, StreamType.VIDEO_STREAM,
            videoId, details.str("title").orEmpty(), 0,
        )
        details.str("lengthSeconds")?.toLongOrNull()?.let { info.setDuration(it) }
        details.str("author")?.let { info.setUploaderName(it) }
        info.setAudioStreams(audio.map { it.first })
        info.setVideoOnlyStreams(videos.map { it.first })
        return info
    }

    /**
     * Resolves a direct or `signatureCipher`/`cipher` format URL from an authenticated WebView
     * `/player` answer, locally deobfuscating signature and throttling (`n`) parameters.
     */
    internal fun resolveAuthenticatedFormatUrl(
        videoId: String,
        format: JsonObject,
        deobfuscateSig: (String, String) -> String = YoutubeJavaScriptPlayerManager::deobfuscateSignature,
        deobfuscateThrottle: (String, String) -> String = YoutubeJavaScriptPlayerManager::getUrlWithThrottlingParameterDeobfuscated,
    ): String? = resolveAuthenticatedFormatUrlDiag(videoId, format, deobfuscateSig, deobfuscateThrottle)

    private fun resolveAuthenticatedFormatUrlDiag(
        videoId: String,
        format: JsonObject,
        deobfuscateSig: (String, String) -> String = YoutubeJavaScriptPlayerManager::deobfuscateSignature,
        deobfuscateThrottle: (String, String) -> String = YoutubeJavaScriptPlayerManager::getUrlWithThrottlingParameterDeobfuscated,
        allowSignatureCipher: Boolean = true,
        onSigError: ((String) -> Unit)? = null,
    ): String? {
        fun unthrottleOrNull(targetUrl: String): String? {
            val hasNParam = Regex("""[?&]n=""").containsMatchIn(targetUrl)
            return try {
                deobfuscateThrottle(videoId, targetUrl)
            } catch (t: Throwable) {
                onSigError?.invoke("n_${t.javaClass.simpleName}")
                if (hasNParam) null else targetUrl
            }
        }
        val rawUrl = format.str("url")?.takeIf { it.isNotBlank() }
        if (rawUrl != null) {
            val unthrottled = unthrottleOrNull(rawUrl) ?: return null
            return directHttpsUrl(unthrottled)
        }
        if (!allowSignatureCipher) return null
        val cipher = (format.str("signatureCipher") ?: format.str("cipher"))?.takeIf { it.isNotBlank() } ?: return null
        val params = cipher.split('&').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) return@mapNotNull null
            val k = runCatching { java.net.URLDecoder.decode(part.substring(0, idx), "UTF-8") }.getOrNull() ?: return@mapNotNull null
            val v = runCatching { java.net.URLDecoder.decode(part.substring(idx + 1), "UTF-8") }.getOrNull() ?: return@mapNotNull null
            k to v
        }.toMap()
        val baseUrl = params["url"]?.takeIf { it.isNotBlank() } ?: return null
        val s = params["s"]?.takeIf { it.isNotBlank() }
        val sp = params["sp"]?.takeIf { it.isNotBlank() } ?: "sig"
        val signedUrl = if (s != null) {
            val decodedSig = runCatching { deobfuscateSig(videoId, s) }
                .onFailure { onSigError?.invoke(it.javaClass.simpleName) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            val sep = if ('?' in baseUrl) '&' else '?'
            "$baseUrl$sep$sp=${java.net.URLEncoder.encode(decodedSig, "UTF-8")}"
        } else {
            baseUrl
        }
        val unthrottled = unthrottleOrNull(signedUrl) ?: return null
        return directHttpsUrl(unthrottled)
    }

    /**
     * Parses a sanitized authenticated WebView `/player` response into [StreamInfo].
     * Unlike [parse], accepts audio-only tracks and Premium 256kbps AAC (`itag 141`) without
     * requiring Opus 251 or H.264 video tiers.
     */
    internal fun parseAuthenticated(
        videoId: String,
        root: JsonObject,
        resolveFormatUrl: ((JsonObject) -> String?)? = null,
        requireVideo: Boolean = false,
        streamingPoToken: String? = null,
        allowSignatureCipher: Boolean = true,
    ): StreamInfo {
        val status = root.obj("playabilityStatus")?.str("status")
        val client = root.str("client") ?: "unk"
        if (status != "OK") {
            val reason = app.myspoti.ytmusic.InnerTube.classifyPlayabilityReason(root.obj("playabilityStatus")?.str("reason"))
            throw FastUnavailable("playability_${status.orEmpty().lowercase(Locale.US)}_${reason}_$client")
        }
        val details = root.obj("videoDetails") ?: throw FastUnavailable("details")
        if (details.str("videoId") != videoId) throw FastUnavailable("videoId")
        if (details.bool("isLive") == true || details.bool("isLiveContent") == true ||
            details.bool("isLiveNow") == true
        ) throw FastUnavailable("live")

        val streamingData = root.obj("streamingData") ?: throw FastUnavailable("formats")
        val adaptiveObjects = streamingData.arr("adaptiveFormats")?.mapNotNull { it as? JsonObject }.orEmpty()
        val progressiveObjects = streamingData.arr("formats")?.mapNotNull { it as? JsonObject }.orEmpty()
        var firstSigErr = "none"
        val baseResolver: (JsonObject) -> String? = resolveFormatUrl ?: { fmt ->
            resolveAuthenticatedFormatUrlDiag(
                videoId = videoId,
                format = fmt,
                allowSignatureCipher = allowSignatureCipher,
                onSigError = { err ->
                    if (firstSigErr == "none") firstSigErr = err
                },
            )
        }
        val needsPot = !streamingPoToken.isNullOrBlank() &&
            (client.equals("WEB_REMIX", true) || client.equals("WEB", true) || client.equals("MWEB", true))
        val effectiveResolver: (JsonObject) -> String? = if (needsPot) {
            { fmt -> baseResolver(fmt)?.let { PoTokenCodec.appendPotParam(it, streamingPoToken) } }
        } else {
            baseResolver
        }

        var audio = adaptiveObjects.mapNotNull { format -> audioStream(format, effectiveResolver)?.let { it to format } }
        if (audio.isEmpty() && progressiveObjects.isNotEmpty()) {
            audio = progressiveObjects.mapNotNull { format -> audioStream(format, effectiveResolver)?.let { it to format } }
        }
        val videos = adaptiveObjects.mapNotNull { format -> videoStream(format, effectiveResolver)?.let { it to format } }
        if (audio.isEmpty()) {
            var audMime = 0; var drc = 0; var drm = 0; var nonDef = 0
            var rawUrl = 0; var cipher = 0; var urlNull = 0; var itagMiss = 0; var mimeMiss = 0
            for (fmt in adaptiveObjects + progressiveObjects) {
                val mime = fmt.str("mimeType") ?: continue
                if (!mime.startsWith("audio/")) continue
                audMime++
                if (fmt.bool("isDrc") == true) { drc++; continue }
                if (fmt.arr("drmFamilies")?.isNotEmpty() == true) { drm++; continue }
                if (fmt.obj("audioTrack")?.bool("audioIsDefault") == false) { nonDef++; continue }
                if (!fmt.str("url").isNullOrBlank()) rawUrl++
                if (!(fmt.str("signatureCipher") ?: fmt.str("cipher")).isNullOrBlank()) cipher++
                val u = effectiveResolver(fmt)
                if (u == null) { urlNull++; continue }
                val itag = fmt.number("itag")
                val item = itag?.let { itagItem(it, ItagItem.ItagType.AUDIO) }
                if (item == null) { itagMiss++; continue }
                if (!sameContainer(item.mediaFormat, mime)) { mimeMiss++; continue }
            }
            runCatching {
                app.myspoti.host.android.Logbook.log(
                    "ytm-auth-diag: ref=${app.myspoti.host.android.Logbook.aliasFor(videoId)} client=$client " +
                        "tot=${adaptiveObjects.size} prog=${progressiveObjects.size} audMime=$audMime " +
                        "drc=$drc drm=$drm nonDef=$nonDef rawUrl=$rawUrl cipher=$cipher sigErr=$firstSigErr " +
                        "urlNull=$urlNull itagMiss=$itagMiss mimeMiss=$mimeMiss",
                )
            }
            if (resolveFormatUrl == null &&
                (firstSigErr == "ParsingException" || firstSigErr.startsWith("n_")) &&
                (rawUrl == 0 && cipher > 0 || firstSigErr.startsWith("n_"))
            ) {
                throw FastUnavailable("sig_cipher_parse")
            }
            throw FastUnavailable("noAudio")
        }
        if (requireVideo && videos.isEmpty()) throw FastUnavailable("noVideo")

        val watchUrl = "https://www.youtube.com/watch?v=$videoId"
        val info = StreamInfo(
            ServiceList.YouTube.serviceId, watchUrl, watchUrl, StreamType.VIDEO_STREAM,
            videoId, details.str("title").orEmpty(), 0,
        )
        details.str("lengthSeconds")?.toLongOrNull()?.let { info.setDuration(it) }
        details.str("author")?.let { info.setUploaderName(it) }
        info.setAudioStreams(audio.map { it.first })
        info.setVideoOnlyStreams(videos.map { it.first })
        return info
    }

    /** The original high Opus tier (itag 251) that the short path insists on. */
    private fun isOpusHigh(stream: AudioStream, format: JsonObject): Boolean =
        stream.id == "251" && format.str("mimeType")?.contains("opus", ignoreCase = true) == true

    /** A usable H.264/MP4 video-only tier no taller than 720p. */
    private fun isAvc1Mp4AtMost720(format: JsonObject): Boolean {
        val mime = format.str("mimeType") ?: return false
        if (!mime.startsWith("video/mp4")) return false
        if (codecOf(mime)?.startsWith("avc1", ignoreCase = true) != true) return false
        val height = format.number("height") ?: return false
        return height in 1..720
    }

    private fun audioStream(
        format: JsonObject,
        resolveUrl: (JsonObject) -> String? = { directHttpsUrl(it.str("url")) },
    ): AudioStream? {
        val mime = format.str("mimeType") ?: return null
        if (!mime.startsWith("audio/")) return null
        if (format.bool("isDrc") == true) return null
        if (format.arr("drmFamilies")?.isNotEmpty() == true) return null
        // Skip dubbed language tracks; the short path serves the original/default audio.
        format.obj("audioTrack")?.bool("audioIsDefault")?.let { if (!it) return null }
        val url = resolveUrl(format) ?: return null
        val itag = format.number("itag") ?: return null
        val item = itagItem(itag, ItagItem.ItagType.AUDIO) ?: return null
        if (!sameContainer(item.mediaFormat, mime)) return null
        fill(item, format, mime)
        format.obj("audioTrack")?.str("id")?.takeIf { it.isNotEmpty() }?.let { trackId ->
            item.setAudioTrackId(trackId)
            YoutubeParsingHelper.extractAudioTrackType(trackId)?.let { item.setAudioTrackType(it) }
            val languageTag = trackId.substringBefore('.')
            if (languageTag.length >= 2 && languageTag[0].isLetter() && languageTag[1].isLetter()) {
                item.setAudioLocale(Locale.forLanguageTag(languageTag))
            }
        }
        val builder = AudioStream.Builder()
            .setId(itag.toString())
            .setContent(url, true)
            .setMediaFormat(item.mediaFormat)
            .setAverageBitrate(item.averageBitrate)
            .setItagItem(item)
        item.audioTrackId?.let { builder.setAudioTrackId(it) }
        item.audioTrackName?.let { builder.setAudioTrackName(it) }
        item.audioLocale?.let { builder.setAudioLocale(it) }
        item.audioTrackType?.let { builder.setAudioTrackType(it) }
        return builder.build()
    }

    private fun videoStream(
        format: JsonObject,
        resolveUrl: (JsonObject) -> String? = { directHttpsUrl(it.str("url")) },
    ): VideoStream? {
        val mime = format.str("mimeType") ?: return null
        if (!mime.startsWith("video/")) return null
        if (format.arr("drmFamilies")?.isNotEmpty() == true) return null
        val url = resolveUrl(format) ?: return null
        val itag = format.number("itag") ?: return null
        val item = itagItem(itag, ItagItem.ItagType.VIDEO_ONLY) ?: return null
        if (!sameContainer(item.mediaFormat, mime)) return null
        fill(item, format, mime)
        return VideoStream.Builder()
            .setId(itag.toString())
            .setContent(url, true)
            .setMediaFormat(item.mediaFormat)
            .setIsVideoOnly(true)
            .setResolution(item.resolutionString.orEmpty())
            .setItagItem(item)
            .build()
    }

    /** Copies the response fields onto the native itag description, as the extractor does. */
    private fun fill(item: ItagItem, format: JsonObject, mime: String) {
        format.number("bitrate")?.let { item.setBitrate(it) }
        format.number("width")?.let { item.setWidth(it) }
        format.number("height")?.let { item.setHeight(it) }
        format.number("fps")?.let { item.setFps(it) }
        format.str("quality")?.let { item.setQuality(it) }
        item.setCodec(codecOf(mime).orEmpty())
        format.bool("isDrc")?.let { item.setIsDrc(it) }
        format.number("lastModified")?.let { item.setLastModified(it.toLong()) }
        format.str("xtags")?.let { item.setXtags(it) }
        format.obj("initRange")?.let {
            item.setInitStart(it.number("start") ?: -1)
            item.setInitEnd(it.number("end") ?: -1)
        }
        format.obj("indexRange")?.let {
            item.setIndexStart(it.number("start") ?: -1)
            item.setIndexEnd(it.number("end") ?: -1)
        }
        format.number("audioSampleRate")?.let { item.setSampleRate(it) }
        format.number("audioChannels")?.let { item.setAudioChannels(it) }
    }

    /** A native itag description of the requested kind; unsupported itags are skipped. */
    private fun itagItem(itag: Int, type: ItagItem.ItagType): ItagItem? = try {
        ItagItem.getItag(itag).takeIf { it.itagType == type }
    } catch (_: org.schabi.newpipe.extractor.exceptions.ParsingException) {
        null
    }

    private fun sameContainer(format: MediaFormat?, mime: String): Boolean =
        format != null && format.mimeType.equals(mime.substringBefore(';').trim(), ignoreCase = true)

    private fun codecOf(mime: String): String? {
        val at = mime.indexOf("codecs=\"")
        if (at < 0) return null
        return mime.substring(at + 8).substringBefore('"').takeIf { it.isNotBlank() }
    }

    /**
     * A direct HTTPS media URL on googlevideo only, returned unchanged: cipher-only or
     * manifest formats are never deobfuscated, rewritten or upgraded here.
     */
    fun directHttpsUrl(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!"https".equals(uri.scheme, ignoreCase = true)) return null
        if (uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        if (host != "googlevideo.com" && !host.endsWith(".googlevideo.com")) return null
        if (uri.port != -1 && uri.port != 443) return null
        if (uri.rawPath != "/videoplayback") return null
        if (uri.rawFragment != null) return null
        val expire = uri.rawQuery
            ?.split('&')
            ?.firstOrNull { it == "expire" || it.startsWith("expire=") }
        if (expire != null) {
            val seconds = expire.substringAfter('=', "").toLongOrNull() ?: return null
            // A stream can enter the player's 20 min cache just as the metadata expires.
            if (seconds <= System.currentTimeMillis() / 1000L + 41L * 60L) return null
        }
        return raw
    }

    private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
    private fun JsonObject.arr(key: String): kotlinx.serialization.json.JsonArray? =
        this[key] as? kotlinx.serialization.json.JsonArray
    private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive
    private fun JsonObject.str(key: String): String? = primitive(key)?.contentOrNull
    private fun JsonObject.bool(key: String): Boolean? = primitive(key)?.booleanOrNull
    private fun JsonObject.number(key: String): Int? =
        primitive(key)?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() }

    // ---- Shared orchestration ----------------------------------------------------------

    /**
     * One fast load per key, at most one fallback per call, and `fresh` drops the shared
     * fast answer then serves full info. Cancellations are rethrown, never converted to a
     * fallback. The cache is caller-owned so all callers of a key share one request.
     */
    fun playback(
        videoId: String?,
        cacheKey: String,
        fresh: Boolean,
        ref: String,
        op: Long,
        cache: SingleFlightCache<String, StreamInfo>,
        fast: (String) -> StreamInfo,
        full: (Boolean) -> StreamInfo,
        account: ((String) -> StreamInfo?)? = null,
        emit: (String) -> Unit = YtMetadataTrace::emit,
    ): StreamInfo {
        val startNs = System.nanoTime()
        if (videoId == null) {
            val elapsed = YtMetadataTrace.elapsedMs(startNs, System.nanoTime())
            emit(fastLine(ref, op, elapsed, "noId", false, 0, 0))
            emit(fallbackLine(ref, op, elapsed, "noId", false))
            return full(fresh)
        }
        var owner = false
        var route = "shared"
        val info = cache.get(cacheKey, fresh = fresh, retryAbandoned = true) {
            owner = true
            // An explicit account challenge must propagate, even on forced refresh.
            account?.invoke(videoId)?.let {
                route = "account"
                return@get it
            }
            if (fresh) {
                route = "refresh"
                full(true)
            } else try {
                route = "direct"
                YtMetadataTrace.scopedHttp(ref, op) { fast(videoId) }
            } catch (failure: Exception) {
                rethrowCancellation(failure)
                route = "fallback"
                val reason = (failure as? FastUnavailable)?.reason ?: failure.javaClass.simpleName
                emit(fallbackLine(ref, op, YtMetadataTrace.elapsedMs(startNs, System.nanoTime()), reason, true))
                // Include fallback in the same flight. Otherwise a late video consumer
                // repeats the failed probe after audio has already loaded full metadata.
                full(false)
            }
        }
        emit(fastLine(ref, op, YtMetadataTrace.elapsedMs(startNs, System.nanoTime()), route,
            owner, info.audioStreams.size, info.videoOnlyStreams.size))
        return info
    }

    private fun rethrowCancellation(t: Throwable) {
        if (t is CancellationException) throw t
        if (t is InterruptedException) {
            Thread.currentThread().interrupt()
            throw t
        }
        if (Thread.currentThread().isInterrupted) {
            Thread.currentThread().interrupt()
            throw InterruptedException("YouTube playback metadata interrupted").apply { initCause(t) }
        }
    }

    // ---- Anonymised trace: alias, counts and class names only ---------------------------

    fun fastLine(
        ref: String, op: Long, elapsedMs: Long, result: String,
        owner: Boolean, audio: Int, videoOnly: Int,
    ): String = buildString {
        append(YtMetadataTrace.PREFIX).append(" ref=").append(ref)
        append(" stage=playback_fast")
        append(" op=").append(op)
        append(" elapsedMs=").append(elapsedMs)
        append(" result=").append(result)
        append(" owner=").append(owner)
        append(" audio=").append(audio)
        append(" videoOnly=").append(videoOnly)
    }

    fun fallbackLine(
        ref: String, op: Long, elapsedMs: Long, reason: String, owner: Boolean,
    ): String = buildString {
        append(YtMetadataTrace.PREFIX).append(" ref=").append(ref)
        append(" stage=playback_fallback")
        append(" op=").append(op)
        append(" elapsedMs=").append(elapsedMs)
        append(" result=").append(reason)
        append(" owner=").append(owner)
    }
}
