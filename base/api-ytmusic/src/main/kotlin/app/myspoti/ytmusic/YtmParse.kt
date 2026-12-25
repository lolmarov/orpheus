/* SPDX-License-Identifier: GPL-3.0-only */
package app.myspoti.ytmusic

import app.myspoti.api.Album
import app.myspoti.api.AlbumRef
import app.myspoti.api.Artist
import app.myspoti.api.ArtistRef
import app.myspoti.api.Image
import app.myspoti.api.Playlist
import app.myspoti.api.Track
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.math.BigDecimal

/**
 * Reads the web app's answers (browse, search, watch-next) into the app's models, leniently: the
 * answers are walked for the renderers that carry items (`musicResponsiveListItemRenderer` rows,
 * `musicTwoRowItemRenderer` cards, `playlistPanelVideoRenderer` queue rows), so a moved shelf or a new
 * wrapper does not break the read. Uris are the catalog's: `ytmusic:track:{videoId}`,
 * `ytmusic:album:{MPREb_…}`, `ytmusic:artist:{UC…}`, `ytmusic:playlist:{id}`.
 */
object YtmParse {
    sealed interface Item {
        data class Song(val track: Track) : Item
        data class Video(val video: YtmVideoCard) : Item
        data class AlbumItem(val album: Album) : Item
        data class ArtistItem(val artist: Artist) : Item
        data class PlaylistItem(val playlist: Playlist) : Item
    }

    enum class ShelfLayoutHint { CARDS, TRACKS_4ROW, VIDEOS_16_9, MIXED }

    // ── JSON helpers ──

    private fun JsonElement?.o(): JsonObject? = this as? JsonObject
    private fun JsonObject.o(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.a(k: String): JsonArray? = this[k] as? JsonArray
    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull

    /** Every object found under [key], anywhere in [e], in document order. */
    fun deep(e: JsonElement?, key: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> for ((k, v) in x) { if (k == key && v is JsonObject) out += v; walk(v) }
                is JsonArray -> x.forEach(::walk)
                else -> {}
            }
        }
        walk(e)
        return out
    }

    private fun runs(o: JsonObject?): List<JsonObject> = o?.a("runs")?.mapNotNull { it.o() }.orEmpty()

    private fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    /** The text of a `{runs: [...]}` or `{simpleText}` field. */
    fun text(o: JsonObject?): String? = o?.s("simpleText") ?: runs(o).joinToString("") { it.s("text").orEmpty() }.takeIf { it.isNotEmpty() }

    private fun browseEndpoint(o: JsonObject?): JsonObject? =
        o?.o("navigationEndpoint")?.o("browseEndpoint")
            ?: o?.o("onTap")?.o("innertubeCommand")?.o("browseEndpoint")
            ?: o?.o("onTap")?.o("browseEndpoint")

    private fun inferPageType(browseId: String): String? = when {
        browseId.startsWith("MPREb_") -> ALBUM
        browseId.startsWith("MPLAUC") || browseId.startsWith("UC") -> ARTIST
        browseId.startsWith("VL") -> PLAYLIST
        else -> null
    }

    private fun browseOf(o: JsonObject?): Pair<String, String?>? {
        val b = browseEndpoint(o) ?: return null
        val id = b.s("browseId") ?: return null
        val type = b.o("browseEndpointContextSupportedConfigs")?.o("browseEndpointContextMusicConfig")?.s("pageType")
            ?: inferPageType(id)
        return id to type
    }

    private fun watchOf(o: JsonObject?): JsonObject? = o?.o("navigationEndpoint")?.o("watchEndpoint")

    /** videoId → MUSIC_VIDEO_TYPE_OMV/_ATV/_UGC, learned from parsed answers; bounded, LRU. */
    private val videoTypeCache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > 512
    }

    private fun videoType(watch: JsonObject?): String? {
        if (watch == null) return null
        val type = watch.o("watchEndpointMusicSupportedConfigs")?.o("watchEndpointMusicConfig")?.s("musicVideoType")
            ?: return null
        // Only the clip marks, and only for the id carried by this very watchEndpoint.
        if (type == OMV || type == "MUSIC_VIDEO_TYPE_ATV" || type == UGC) {
            watch.s("videoId")?.takeIf { it.isNotBlank() }?.let { id ->
                synchronized(videoTypeCache) { videoTypeCache[id] = type }
            }
        }
        return type
    }

    /** The clip mark already seen in a parsed answer for [videoId], or null if it is unknown. */
    fun knownVideoType(videoId: String): String? =
        if (videoId.isBlank()) null else synchronized(videoTypeCache) { videoTypeCache[videoId] }

    private val W_H_PARAM = Regex("""=w(\d+)-h(\d+)[^&?\s]*""")
    private val S_PARAM = Regex("""=s(\d+)[^&?\s]*""")

    /**
     * Strips `?sqp=...&rs=...` crop parameters on `i.ytimg.com` and upgrades Google / YTM
     * artwork URLs (`yt3.googleusercontent.com`, `lh3.googleusercontent.com`, `ggpht.com`)
     * to `=w600-h600-l90-rj` (`=w640-h360-l90-rj` for 16:9).
     */
    fun upgradeThumbnailUrl(rawUrl: String, isWide: Boolean = false): String {
        val normalized = app.myspoti.api.cleanYtmThumbnailUrl(rawUrl)
        if (!normalized.contains("googleusercontent.com", ignoreCase = true) &&
            !normalized.contains("ggpht.com", ignoreCase = true)
        ) {
            return normalized
        }
        val targetW = if (isWide) 640 else 600
        val targetH = if (isWide) 360 else 600
        val targetWh = "=w$targetW-h$targetH-l90-rj"
        val wh = W_H_PARAM.find(normalized)
        if (wh != null) {
            val w = wh.groupValues[1].toIntOrNull() ?: 0
            val h = wh.groupValues[2].toIntOrNull() ?: 0
            return if (w >= targetW && h >= targetH) normalized else normalized.replaceRange(wh.range, targetWh)
        }
        val sMatch = S_PARAM.find(normalized)
        if (sMatch != null) {
            val s = sMatch.groupValues[1].toIntOrNull() ?: 0
            return if (s >= targetW) normalized else normalized.replaceRange(sMatch.range, targetWh)
        }
        return normalized
    }

    private fun fallbackVideoThumb(videoId: String): Image =
        Image("https://i.ytimg.com/vi/$videoId/hqdefault.jpg", 480, 360)

    private fun inferYtimgDimensions(url: String): Pair<Int, Int>? = when {
        url.contains("/maxresdefault.", ignoreCase = true) -> 1280 to 720
        url.contains("/hq720.", ignoreCase = true) -> 1280 to 720
        url.contains("/sddefault.", ignoreCase = true) -> 640 to 480
        url.contains("/hqdefault.", ignoreCase = true) -> 480 to 360
        url.contains("/mqdefault.", ignoreCase = true) -> 320 to 180
        else -> null
    }

    /**
     * Preference tier for sorting parsed thumbnails:
     * 2 = full uncropped/unletterboxed variant (`maxresdefault`, `hq720`, Google-hosted, non-legacy),
     * 1 = legacy 4:3 `i.ytimg.com` (`sddefault`, `hqdefault`, `default`) which may have baked bars,
     * 0 = video/Canvas URL (never preferred as a poster).
     */
    private fun thumbnailPreferenceTier(img: Image): Int = when {
        app.myspoti.api.isVideoOrCanvasMediaUrl(img.url) -> 0
        app.myspoti.api.isLegacyLetterboxedYtimgUrl(img.url) -> 1
        else -> 2
    }

    fun images(o: JsonObject?): List<Image> {
        val list = o?.let { deep(it, "thumbnail").firstNotNullOfOrNull { t -> t.a("thumbnails") } ?: it.a("thumbnails") }
        return list?.mapNotNull { it.o() }?.mapNotNull { t ->
            val raw = t.s("url")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val rawW = (t["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            val rawH = (t["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
            val isWide = rawW != null && rawH != null && rawH > 0 && rawW.toFloat() / rawH.toFloat() >= 1.3f
            val upgraded = upgradeThumbnailUrl(raw, isWide)
            val whMatch = W_H_PARAM.find(upgraded)
            val (outW, outH) = when {
                whMatch != null -> {
                    val uw = whMatch.groupValues[1].toIntOrNull()
                    val uh = whMatch.groupValues[2].toIntOrNull()
                    (uw ?: rawW) to (uh ?: rawH)
                }
                upgraded != raw.trim().let { if (it.startsWith("//")) "https:$it" else it } &&
                    upgraded.contains("ytimg.com", ignoreCase = true) -> {
                    val inferred = inferYtimgDimensions(upgraded)
                    if (inferred != null && (rawW == null || rawH == null || rawW > rawH)) {
                        maxOf(rawW ?: 0, inferred.first) to maxOf(rawH ?: 0, inferred.second)
                    } else {
                        rawW to rawH
                    }
                }
                else -> rawW to rawH
            }
            Image(upgraded, outW, outH)
        }?.sortedWith(
            compareByDescending<Image> { thumbnailPreferenceTier(it) }
                .thenByDescending { (it.width ?: 0) * (it.height ?: 0) },
        ).orEmpty()
    }

    /** "3:45" or "1:02:03" in ms; null when it is not a length. */
    fun lengthMs(s: String?): Long? {
        val parts = s?.trim()?.takeIf { LENGTH.matches(it) }?.split(':')?.map { it.toLong() } ?: return null
        return parts.fold(0L) { acc, p -> acc * 60 + p } * 1000
    }

    private val LENGTH = Regex("""\d{1,2}(:\d{2}){1,2}""")
    private val YEAR = Regex("""(19|20)\d{2}""")

    private const val ALBUM = "MUSIC_PAGE_TYPE_ALBUM"
    private const val ARTIST = "MUSIC_PAGE_TYPE_ARTIST"
    private const val LIBRARY_ARTIST = "MUSIC_PAGE_TYPE_LIBRARY_ARTIST"
    private const val CHANNEL = "MUSIC_PAGE_TYPE_USER_CHANNEL"
    private const val PLAYLIST = "MUSIC_PAGE_TYPE_PLAYLIST"
    private const val EPISODE = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
    private val CONTAINER_PAGE_TYPES = setOf(ALBUM, ARTIST, LIBRARY_ARTIST, CHANNEL, PLAYLIST)

    private fun uri(kind: String, id: String) = "${Ytm.PROVIDER}:$kind:$id"
    fun playlistUri(browseId: String) = uri("playlist", browseId.removePrefix("VL"))

    private fun isArtistType(type: String?, id: String): Boolean =
        type == ARTIST || type == CHANNEL || type == LIBRARY_ARTIST || id.startsWith("MPLAUC")

    private fun artistId(id: String): String = id.removePrefix("MPLA")

    private fun artistsIn(rs: List<JsonObject>): List<ArtistRef> = rs.mapNotNull { r ->
        val (id, type) = browseOf(r) ?: return@mapNotNull null
        if (isArtistType(type, id)) ArtistRef(uri("artist", artistId(id)), r.s("text").orEmpty()) else null
    }

    private fun albumIn(rs: List<JsonObject>, images: List<Image> = emptyList()): AlbumRef? = rs.firstNotNullOfOrNull { r ->
        val (id, type) = browseOf(r) ?: return@firstNotNullOfOrNull null
        if (type == ALBUM) AlbumRef(uri("album", id), r.s("text").orEmpty(), images) else null
    }

    private fun explicit(o: JsonObject): Boolean = deep(o, "musicInlineBadgeRenderer").any { b ->
        b.o("icon")?.s("iconType") == "MUSIC_EXPLICIT_BADGE"
    }

    // ── RendererReader ──

    /**
     * Unified internal reader for YouTube Music JSON item renderers (`musicResponsiveListItemRenderer`,
     * `musicTwoRowItemRenderer`, `musicCardShelfRenderer`, `playlistPanelVideoRenderer`, and immersive
     * sample renderers). Centralizes endpoint, thumbnail, runs, and podcast-episode extraction.
     */
    private object RendererReader {
        fun watchEndpoint(o: JsonObject?, checkOverlay: Boolean = false): JsonObject? {
            val direct = o?.o("navigationEndpoint")?.o("watchEndpoint")
                ?: o?.o("playbackEndpoint")?.o("watchEndpoint")
                ?: o?.o("onTap")?.o("innertubeCommand")?.o("watchEndpoint")
                ?: o?.o("onTap")?.o("watchEndpoint")
            if (direct != null) return direct
            if (!checkOverlay) return null
            return o?.o("overlay")?.let { deep(it, "playNavigationEndpoint").firstOrNull()?.o("watchEndpoint") }
                ?: o?.o("thumbnailOverlay")?.let { deep(it, "watchEndpoint").firstOrNull() }
                ?: o?.o("thumbnail")?.o("thumbnailOverlay")?.let { deep(it, "watchEndpoint").firstOrNull() }
        }

        fun reelEndpoint(o: JsonObject?): JsonObject? =
            o?.o("navigationEndpoint")?.o("reelWatchEndpoint")
                ?: o?.o("onTap")?.o("innertubeCommand")?.o("reelWatchEndpoint")

        fun isPodcastVideo(watch: JsonObject?): Boolean = videoType(watch) == EPISODE

        fun splitWords(rs: List<JsonObject>): List<String> =
            rs.mapNotNull { it.s("text")?.trim() }.filter { it.isNotEmpty() && it != "•" }

        fun durationFrom(words: List<String>, explicitText: String? = null): String? =
            words.firstOrNull { LENGTH.matches(it) } ?: explicitText?.trim()?.takeIf { LENGTH.matches(it) }

        fun subtitleWithoutDuration(words: List<String>): String =
            words.filterNot { LENGTH.matches(it) }.joinToString(" · ")

        fun isWideCard(imgs: List<Image>, container: JsonObject? = null): Boolean {
            val aspect = container?.s("aspectRatio")
                ?: container?.o("thumbnailRenderer")?.o("musicThumbnailRenderer")?.s("aspectRatio")
            if (aspect?.contains("16_9") == true) return true
            if (aspect?.contains("SQUARE", ignoreCase = true) == true) return false
            val crop = container?.o("thumbnailRenderer")?.o("musicThumbnailRenderer")?.s("thumbnailCrop")
            return imgs.any { (it.width ?: 0) > (it.height ?: 0) && (it.height ?: 0) > 0 } ||
                crop == "MUSIC_THUMBNAIL_CROP_UNSPECIFIED"
        }

        fun resolvedImages(imgs: List<Image>, videoId: String): List<Image> {
            val resolved = imgs.ifEmpty { listOf(fallbackVideoThumb(videoId)) }
            app.myspoti.api.YtmPosterCatalog.record(videoId, resolved)
            return resolved
        }

        fun bestThumbUrl(imgs: List<Image>, videoId: String? = null): String {
            if (videoId != null && imgs.isNotEmpty()) {
                app.myspoti.api.YtmPosterCatalog.record(videoId, imgs)
            }
            return imgs.sortedWith(
                compareByDescending<Image> { thumbnailPreferenceTier(it) }
                    .thenByDescending { (it.width ?: 0) * (it.height ?: 0) },
            ).firstOrNull { it.url.isNotBlank() && !app.myspoti.api.isVideoOrCanvasMediaUrl(it.url) }?.url
                ?: videoId?.let { fallbackVideoThumb(it).url }.orEmpty()
        }

        fun readCard(title: String, id: String, type: String?, sub: List<JsonObject>, imgs: List<Image>): Item? {
            val words = splitWords(sub)
            return when {
                type == ALBUM -> Item.AlbumItem(
                    Album(
                        uri("album", id), title, artistsIn(sub), imgs,
                        type = words.firstOrNull()?.lowercase()?.takeIf { it in ALBUM_KINDS } ?: "album",
                        releaseDate = words.firstOrNull { YEAR.matches(it) }, trackCount = 0,
                    ),
                )
                isArtistType(type, id) -> Item.ArtistItem(Artist(uri("artist", artistId(id)), title, imgs))
                type == PLAYLIST || id.startsWith("VL") -> Item.PlaylistItem(
                    Playlist(
                        playlistUri(id), title, description = null,
                        owner = words.firstOrNull { !it.equals("Playlist", ignoreCase = true) && countOf(it) == null },
                        images = imgs, trackCount = words.firstNotNullOfOrNull(::countOf) ?: 0,
                    ),
                )
                else -> null
            }
        }

        private val KIND_LABELS = setOf(
            "song", "video", "music video", "single", "ep", "album", "playlist", "artist", "podcast", "episode", "audiobook",
            "песня", "видео", "видеоклип", "клип", "сингл", "альбом", "плейлист", "исполнитель", "подкаст", "эпизод",
        )
        private val VIDEO_KIND_LABELS = setOf("video", "music video", "видео", "видеоклип", "клип")
        private val METRIC_LABEL = Regex(""".*(\bviews?\b|\bplays?\b|\blisteners?\b|\bsongs?\b|\btracks?\b|\bsubscribers?\b|просмотр|слушател|трек|пес[еи]н|подписчик).*""", RegexOption.IGNORE_CASE)

        fun isVideoKindLabel(word: String?): Boolean = word?.trim()?.lowercase() in VIDEO_KIND_LABELS

        fun fallbackArtistsFromRuns(rs: List<JsonObject>): List<ArtistRef> {
            val candidate = splitWords(rs).firstOrNull { w ->
                val low = w.lowercase()
                low !in KIND_LABELS &&
                    lengthMs(w) == null &&
                    !YEAR.matches(w) &&
                    !METRIC_LABEL.matches(w)
            } ?: return emptyList()
            return listOf(ArtistRef("", candidate))
        }

        private fun watchFromButtons(o: JsonObject): JsonObject? =
            o.a("buttons")?.firstNotNullOfOrNull { deep(it, "watchEndpoint").firstOrNull() }

        private fun browseFromButtons(o: JsonObject): Pair<String, String?>? =
            o.a("buttons")?.firstNotNullOfOrNull { btn ->
                deep(btn, "browseEndpoint").firstOrNull()?.let { b ->
                    val id = b.s("browseId") ?: return@let null
                    val type = b.o("browseEndpointContextSupportedConfigs")?.o("browseEndpointContextMusicConfig")?.s("pageType")
                        ?: inferPageType(id)
                    id to type
                }
            }

        fun readRow(
            r: JsonObject,
            forceVideo: Boolean = false,
            allowVideoTypeAsVideo: Boolean = false,
        ): Item? {
            val flex = r.a("flexColumns")?.mapNotNull { it.o()?.o("musicResponsiveListItemFlexColumnRenderer")?.o("text") }.orEmpty()
            val fixed = r.a("fixedColumns")?.mapNotNull { it.o()?.o("musicResponsiveListItemFixedColumnRenderer")?.o("text") }.orEmpty()
            val titleRuns = runs(flex.getOrNull(0))
            val title = text(flex.getOrNull(0)) ?: titleRuns.firstOrNull()?.s("text") ?: return null
            val rest = flex.drop(1).flatMap(::runs)
            val imgs = images(r.o("thumbnail"))
            val directWatch = titleRuns.firstNotNullOfOrNull { watchEndpoint(it) } ?: watchEndpoint(r, checkOverlay = false)
            val overlayWatch = watchEndpoint(r, checkOverlay = true)
            val watch = directWatch ?: overlayWatch
            val playlistVideoId = r.o("playlistItemData")?.s("videoId")
            val videoId = playlistVideoId ?: watch?.s("videoId")
            val topBrowse = browseOf(r)
            val browse = topBrowse ?: titleRuns.firstNotNullOfOrNull(::browseOf)
            val isExplicitContainerRow =
                directWatch == null &&
                    playlistVideoId == null &&
                    topBrowse != null &&
                    topBrowse.second in CONTAINER_PAGE_TYPES
            if (videoId != null && !isExplicitContainerRow) {
                if (isPodcastVideo(watch)) return null
                val vType = videoType(watch)
                val words = splitWords(rest)
                val asVideo = forceVideo || (allowVideoTypeAsVideo && (vType == OMV || vType == UGC || isWideCard(imgs, r) || isVideoKindLabel(words.firstOrNull())))
                if (asVideo) {
                    val dur = durationFrom(words, fixed.firstNotNullOfOrNull(::text))
                    return Item.Video(YtmVideoCard(videoId, title, subtitleWithoutDuration(words), bestThumbUrl(imgs, videoId), dur))
                }
                val resolvedImgs = resolvedImages(imgs, videoId)
                val length = (fixed.mapNotNull(::text) + rest.mapNotNull { it.s("text") }).firstNotNullOfOrNull(::lengthMs) ?: 0L
                val artists = artistsIn(rest).ifEmpty { fallbackArtistsFromRuns(rest) }
                val greyed = r.s("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"
                return Item.Song(
                    Track(
                        uri("track", videoId), title, length, artists, albumIn(rest, resolvedImgs),
                        explicit(r), playable = !greyed, uid = r.o("playlistItemData")?.s("playlistSetVideoId"),
                        images = resolvedImgs,
                    ),
                )
            }
            val (id, type) = browse ?: return null
            return readCard(title, id, type, rest, imgs)
        }

        fun readTwoRow(
            c: JsonObject,
            isVideoShelf: Boolean = false,
            allowVideoTypeAsVideo: Boolean = false,
        ): Item? {
            val titleRuns = runs(c.o("title"))
            val title = text(c.o("title")) ?: return null
            val sub = runs(c.o("subtitle"))
            val imgs = images(c.o("thumbnailRenderer") ?: c.o("thumbnail"))
            val directWatch = titleRuns.firstNotNullOfOrNull { watchEndpoint(it) } ?: watchEndpoint(c, checkOverlay = false)
            val browse = browseOf(c)
            if (directWatch == null && browse != null && browse.second in CONTAINER_PAGE_TYPES) {
                return readCard(title, browse.first, browse.second, sub, imgs)
            }
            val watch = directWatch ?: watchEndpoint(c, checkOverlay = true)
            if (watch != null) {
                val videoId = watch.s("videoId") ?: return null
                if (isPodcastVideo(watch)) return null
                val vType = videoType(watch)
                val asVideo = isWideCard(imgs, c) || isVideoShelf || (allowVideoTypeAsVideo && (vType == OMV || vType == UGC))
                if (asVideo) {
                    val words = splitWords(sub)
                    val duration = durationFrom(words)
                    return Item.Video(YtmVideoCard(videoId, title, subtitleWithoutDuration(words), bestThumbUrl(imgs, videoId), duration))
                }
                val resolvedImgs = resolvedImages(imgs, videoId)
                return Item.Song(
                    Track(
                        uri("track", videoId), title, 0, artistsIn(sub).ifEmpty { fallbackArtistsFromRuns(sub) },
                        albumIn(sub, resolvedImgs) ?: AlbumRef("", "", resolvedImgs), explicit(c),
                        images = resolvedImgs,
                    ),
                )
            }
            val (id, type) = browse ?: return null
            return readCard(title, id, type, sub, imgs)
        }

        fun readTopResult(
            c: JsonObject,
            forceVideo: Boolean = false,
            allowVideoTypeAsVideo: Boolean = false,
        ): Item? {
            val titleRuns = runs(c.o("title"))
            val title = text(c.o("title")) ?: return null
            val sub = runs(c.o("subtitle")).ifEmpty { runs(c.o("strapline")) }
            val imgs = images(c.o("thumbnail") ?: c.o("thumbnailRenderer"))
            val directWatch = titleRuns.firstNotNullOfOrNull(::watchEndpoint) ?: watchEndpoint(c, checkOverlay = false)
            val directBrowse = browseOf(c) ?: titleRuns.firstNotNullOfOrNull(::browseOf)
            if (directWatch == null && directBrowse != null && directBrowse.second in CONTAINER_PAGE_TYPES) {
                return readCard(title, directBrowse.first, directBrowse.second, sub, imgs)
            }
            val watch = directWatch
                ?: watchEndpoint(c, checkOverlay = true)
                ?: watchFromButtons(c)
            if (watch != null) {
                if (isPodcastVideo(watch)) return null
                val videoId = watch.s("videoId") ?: return null
                val words = splitWords(sub)
                val vType = videoType(watch)
                val isVideo = forceVideo || (allowVideoTypeAsVideo && (vType == OMV || vType == UGC || isWideCard(imgs, c) || isVideoKindLabel(words.firstOrNull())))
                if (isVideo) {
                    return Item.Video(YtmVideoCard(videoId, title, subtitleWithoutDuration(words), bestThumbUrl(imgs, videoId), durationFrom(words)))
                }
                val resolvedImgs = resolvedImages(imgs, videoId)
                return Item.Song(
                    Track(
                        uri("track", videoId), title, words.firstNotNullOfOrNull(::lengthMs) ?: 0L,
                        artistsIn(sub).ifEmpty { fallbackArtistsFromRuns(sub) },
                        albumIn(sub, resolvedImgs), explicit(c), images = resolvedImgs,
                    ),
                )
            }
            if (directBrowse != null) {
                return readCard(title, directBrowse.first, directBrowse.second, sub, imgs)
            }
            val fallbackBrowse = browseFromButtons(c) ?: return null
            return readCard(title, fallbackBrowse.first, fallbackBrowse.second, sub, imgs)
        }

        fun readWatchNextTrack(videoId: String, answer: JsonElement): Track? {
            val r = deep(answer, "playlistPanelVideoRenderer").firstOrNull { it.s("videoId") == videoId } ?: return null
            val byline = runs(r.o("longBylineText"))
            val imgs = resolvedImages(images(r.o("thumbnail")), videoId)
            return Track(
                uri("track", videoId), text(r.o("title")).orEmpty(), lengthMs(text(r.o("lengthText"))) ?: 0L,
                artistsIn(byline).ifEmpty { byline.firstOrNull()?.s("text")?.let { listOf(ArtistRef("", it)) }.orEmpty() },
                albumIn(byline, imgs), explicit(r), images = imgs,
            )
        }

        private fun timeValueMs(obj: JsonObject?, key: String, seconds: Boolean): Long? {
            val raw = (obj?.get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            if (raw.length > 32 || raw.any { !it.isDigit() && it != '.' }) return null
            val dec = raw.toBigDecimalOrNull() ?: return null
            if (dec.signum() < 0) return null
            val ms = if (seconds) dec.movePointRight(3) else dec
            if (ms > BigDecimal.valueOf(Long.MAX_VALUE)) return null
            return ms.toLong()
        }

        private fun timeBoundMs(objs: List<JsonObject?>, keyMs: String, keySeconds: String): Long? {
            for (obj in objs) {
                timeValueMs(obj, keyMs, seconds = false)?.let { return it }
                timeValueMs(obj, keySeconds, seconds = true)?.let { return it }
            }
            return null
        }

        /** Explicit preview bounds from watch/reel endpoints or the card itself, in milliseconds. */
        fun sampleBounds(o: JsonObject?, watch: JsonObject?, reel: JsonObject?): Pair<Long?, Long?> {
            val objs = listOf(watch, reel, o)
            val start = timeBoundMs(objs, "startTimeMs", "startTimeSeconds")
            val end = timeBoundMs(objs, "endTimeMs", "endTimeSeconds")
            return start to end
        }

        fun readSample(o: JsonObject): YtmSampleItem? {
            val watch = watchEndpoint(o, checkOverlay = true) ?: deep(o, "watchEndpoint").firstOrNull()
            val reel = reelEndpoint(o) ?: deep(o, "reelWatchEndpoint").firstOrNull()
            val videoId = o.s("videoId") ?: watch?.s("videoId") ?: reel?.s("videoId") ?: return null
            if (isPodcastVideo(watch)) return null
            val title = text(o.o("title"))
                ?: text(o.o("songTitle"))
                ?: o.o("overlayMetadata")?.o("primaryText")?.s("content")
                ?: return null
            val subRuns = runs(o.o("subtitle")) + runs(o.o("longBylineText")) + runs(o.o("shortBylineText"))
            val words = splitWords(subRuns)
            val duration = durationFrom(words, text(o.o("lengthText")))
            val artist = artistsIn(subRuns).joinToString(", ") { it.name }.ifBlank {
                words.firstOrNull { !LENGTH.matches(it) }
                    ?: o.o("overlayMetadata")?.o("secondaryText")?.s("content")
                    ?: ""
            }
            val albumTitle = albumIn(subRuns)?.name.orEmpty()
            val sampleImgs = images(o.o("thumbnailRenderer") ?: o.o("thumbnail") ?: o)
            val thumb = bestThumbUrl(sampleImgs, videoId)
                .ifBlank {
                    o.o("thumbnail")?.a("sources")?.firstOrNull()?.o()?.s("url").orEmpty().also { src ->
                        if (src.isNotBlank()) app.myspoti.api.YtmPosterCatalog.record(videoId, listOf(Image(src)))
                    }
                }
            val (startMs, endMs) = sampleBounds(o, watch, reel)
            return YtmSampleItem(
                videoId = videoId,
                title = title,
                artist = artist,
                albumTitle = albumTitle,
                thumbnailUrl = thumb,
                durationText = duration,
                playlistId = watch?.s("playlistId") ?: reel?.s("playlistId"),
                startTimeMs = startMs,
                endTimeMs = endMs,
            )
        }
    }

    // ── Rows & Cards ──

    /** One `musicResponsiveListItemRenderer`: a song, or an album, artist or playlist row (search, library). */
    fun row(r: JsonObject): Item? = RendererReader.readRow(r)

    /** One `musicTwoRowItemRenderer`: an album, artist, playlist, song or 16:9 video card (carousels, grids). */
    fun twoRow(c: JsonObject): Item? = RendererReader.readTwoRow(c)

    private val ALBUM_KINDS = setOf("album", "single", "ep")
    private val COUNT = Regex(
        """(?iu)(\d[\d,.\s\u00A0\u2009\u202F]*)[\s\u00A0\u2009\u202F]+(songs?|tracks?|titres?|chansons?|трек(?:а|ов)?|композиц(?:ия|ии|ий)?|пес(?:ня|ни|ен)?)(?![\p{L}\p{N}])""",
    )
    internal fun countOf(s: String): Int? = COUNT.find(s)?.groupValues?.get(1)?.filter(Char::isDigit)?.toIntOrNull()

    // ── Whole answers ──

    private val ROW_CONTAINERS = listOf(
        "musicPlaylistShelfRenderer", "musicShelfRenderer", "musicPlaylistShelfContinuation", "musicShelfContinuation",
        "appendContinuationItemsAction",
    )

    data class ParsedRowPage(
        val items: List<Item>,
        val rawRows: Int,
        val unparsedRows: Int,
    )

    /** The rows of an answer's lists (not those of its carousels of suggestions), in order, once each. */
    fun parseRowsDetailed(answer: JsonElement): ParsedRowPage {
        val containers = ROW_CONTAINERS.flatMap { deep(answer, it) }
        val found = ArrayList<JsonObject>()
        // Nested containers hold the same rows: identity keeps each row once without collapsing
        // structurally identical stub/unavailable rows.
        val seen = java.util.IdentityHashMap<JsonObject, Boolean>()
        for (c in containers) for (r in deep(c, "musicResponsiveListItemRenderer")) if (seen.put(r, true) == null) found += r
        val items = ArrayList<Item>(found.size)
        var unparsed = 0
        for (r in found) {
            val parsed = row(r)
            if (parsed != null) items += parsed else unparsed++
        }
        return ParsedRowPage(items = items, rawRows = found.size, unparsedRows = unparsed)
    }

    /** The rows of an answer's lists (not those of its carousels of suggestions), in order, once each. */
    fun rows(answer: JsonElement): List<Item> = parseRowsDetailed(answer).items

    /** Every card of an answer (grids and carousels), in order. */
    fun cards(answer: JsonElement): List<Item> = deep(answer, "musicTwoRowItemRenderer").mapNotNull(::twoRow)

    /**
     * Prefers continuation tokens owned by the playlist/song row container so an outer
     * `sectionListRenderer.nextContinuationData` cannot hijack `musicPlaylistShelfRenderer` paging.
     */
    fun rowContainerContinuation(answer: JsonElement): String? {
        val containers = ROW_CONTAINERS.flatMap { deep(answer, it) }
        for (c in containers) {
            val tok = deep(c, "continuationCommand").firstNotNullOfOrNull { it.s("token") }
                ?: deep(c, "nextContinuationData").firstNotNullOfOrNull { it.s("continuation") }
            if (!tok.isNullOrBlank()) return tok
        }
        return continuation(answer)
    }

    /** The token of the answer's next page, when there is one. */
    fun continuation(answer: JsonElement): String? =
        deep(answer, "nextContinuationData").firstNotNullOfOrNull { it.s("continuation") }
            ?: deep(answer, "continuationCommand").firstNotNullOfOrNull { it.s("token") }

    data class YtmSearchPage(
        val items: List<Item> = emptyList(),
        val videos: List<YtmVideoCard> = emptyList(),
        val topResultKeys: Set<String> = emptySet(),
        val topResultVideoIds: Set<String> = emptySet(),
    )

    private fun isVideoSearchShelf(title: String): Boolean =
        title.contains("video", ignoreCase = true) ||
            title.contains("видео", ignoreCase = true) ||
            title.contains("клип", ignoreCase = true)

    /**
     * Single-pass search response parser supporting classic `musicShelfRenderer`,
     * 2026 `itemSectionRenderer` wrappers, and `musicCardShelfRenderer` (both top card and nested `contents`),
     * returning canonical [items] and video clips without duplicate passes.
     */
    fun searchAll(answer: JsonElement, assumeVideo: Boolean = false): YtmSearchPage {
        val items = ArrayList<Item>()
        val videos = ArrayList<YtmVideoCard>()
        val topResultKeys = LinkedHashSet<String>()
        val topResultVideoIds = LinkedHashSet<String>()
        val seen = java.util.IdentityHashMap<JsonObject, Boolean>()

        fun walkSearch(node: JsonElement?, inVideoShelf: Boolean) {
            when (node) {
                is JsonArray -> node.forEach { walkSearch(it, inVideoShelf) }
                is JsonObject -> for ((k, v) in node) {
                    when {
                        k == "musicCardShelfRenderer" && v is JsonObject -> {
                            if (seen.put(v, true) == null) {
                                RendererReader.readTopResult(v, forceVideo = inVideoShelf, allowVideoTypeAsVideo = false)?.let {
                                    items += it
                                    topResultKeys += key(it)
                                    when (it) {
                                        is Item.Song -> it.track.uri.substringAfterLast(':').takeIf { id -> id.isNotBlank() }?.let(topResultVideoIds::add)
                                        is Item.Video -> topResultVideoIds += it.video.videoId
                                        else -> {}
                                    }
                                }
                                (RendererReader.readTopResult(v, forceVideo = inVideoShelf, allowVideoTypeAsVideo = true) as? Item.Video)?.let {
                                    videos += it.video
                                    topResultKeys += key(it)
                                    topResultVideoIds += it.video.videoId
                                }
                                v.a("contents")?.let { walkSearch(it, inVideoShelf) }
                            }
                        }
                        (k == "musicShelfRenderer" || k == "musicShelfContinuation" ||
                            k == "musicCarouselShelfRenderer" || k == "musicGridRenderer" || k == "gridRenderer") && v is JsonObject -> {
                            val shelfVideo = inVideoShelf || isVideoSearchShelf(shelfTitle(v))
                            v.a("contents")?.let { walkSearch(it, shelfVideo) }
                            v.a("items")?.let { walkSearch(it, shelfVideo) }
                        }
                        (k == "itemSectionRenderer" || k == "itemSectionContinuation") && v is JsonObject -> {
                            v.a("contents")?.let { walkSearch(it, inVideoShelf) }
                        }
                        k == "musicResponsiveListItemRenderer" && v is JsonObject -> {
                            if (seen.put(v, true) == null) {
                                val parsed = RendererReader.readRow(v, forceVideo = inVideoShelf, allowVideoTypeAsVideo = false)
                                if (parsed != null) items += parsed
                                val video = if (parsed is Item.Video) parsed.video
                                else (RendererReader.readRow(v, forceVideo = inVideoShelf, allowVideoTypeAsVideo = true) as? Item.Video)?.video
                                if (video != null) videos += video
                            }
                        }
                        k == "musicTwoRowItemRenderer" && v is JsonObject -> {
                            if (seen.put(v, true) == null) {
                                val parsed = RendererReader.readTwoRow(v, isVideoShelf = inVideoShelf, allowVideoTypeAsVideo = false)
                                if (parsed != null) items += parsed
                                val video = if (parsed is Item.Video) parsed.video
                                else (RendererReader.readTwoRow(v, isVideoShelf = inVideoShelf, allowVideoTypeAsVideo = true) as? Item.Video)?.video
                                if (video != null) videos += video
                            }
                        }
                        else -> walkSearch(v, inVideoShelf)
                    }
                }
                else -> {}
            }
        }

        walkSearch(answer, assumeVideo)
        return YtmSearchPage(
            items = items.distinctBy(::key),
            videos = videos.distinctBy { it.videoId },
            topResultKeys = topResultKeys,
            topResultVideoIds = topResultVideoIds,
        )
    }

    /** A search answer: its top result, nested card items, `itemSectionRenderer` / shelf rows and cards, each item once. */
    fun search(answer: JsonElement): List<Item> = searchAll(answer).items

    private fun normalizeSearchText(raw: String): String =
        raw.trim().lowercase().replace(Regex("""\s+"""), " ")

    private fun itemTitle(item: Item): String = when (item) {
        is Item.Song -> item.track.name
        is Item.Video -> item.video.title
        is Item.AlbumItem -> item.album.name
        is Item.ArtistItem -> item.artist.name
        is Item.PlaylistItem -> item.playlist.name
    }

    private fun itemSubtitle(item: Item): String = when (item) {
        is Item.Song -> item.track.artists.joinToString(" ") { it.name }
        is Item.Video -> item.video.subtitle
        is Item.AlbumItem -> item.album.artists.joinToString(" ") { it.name }
        is Item.ArtistItem -> item.artist.name
        is Item.PlaylistItem -> item.playlist.owner.orEmpty()
    }

    private val QUERY_TOKEN_REGEX = Regex("""[\p{L}\p{N}]+""")
    private val NON_ORIGINAL_MARKERS = listOf(
        Regex("""\bcover\b""", RegexOption.IGNORE_CASE),
        Regex("""\bкавер\b""", RegexOption.IGNORE_CASE),
        Regex("""\bamv\b""", RegexOption.IGNORE_CASE),
        Regex("""\bsub\.?\s*espa[ñn]ol\b""", RegexOption.IGNORE_CASE),
        Regex("""\bfrench\s+ver\.?\b""", RegexOption.IGNORE_CASE),
        Regex("""\bpiano\s+version\b""", RegexOption.IGNORE_CASE),
        Regex("""\ba?\s*cap+el+a\b""", RegexOption.IGNORE_CASE),
        Regex("""\blive\s+performance\b""", RegexOption.IGNORE_CASE),
        Regex("""\bmusical\s+performance\b""", RegexOption.IGNORE_CASE),
        Regex("""\bbut\s+alan\s+ruins\b""", RegexOption.IGNORE_CASE),
    )
    private val OFFICIAL_MARKER = Regex("""\b(official|music\s+video|официальн)\b""", RegexOption.IGNORE_CASE)
    private val HAS_ALNUM_REGEX = Regex("""[\p{L}\p{N}]""")
    private val LEADING_ARTIST_DASH_REGEX = Regex("""^.+?\s+[—–-]\s+""")
    private val TRAILING_DASH_REGEX = Regex("""\s+[—–-]\s*$""")
    private val TRAILING_PAREN_TAG_REGEX = Regex(
        """\s*[\(\[]\s*(?:official\b[^\)\]]*|music\s+video|from\b[^\)\]]*|feat\.?\b[^\)\]]*|ft\.?\b[^\)\]]*|официальн[^\)\]]*)\s*[\)\]]\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val TRAILING_OFFICIAL_VIDEO_REGEX = Regex(
        """\s+\bofficial(?:\s+[\p{L}\p{N}._-]+){0,4}\s+(?:music\s+)?video\s*$""",
        RegexOption.IGNORE_CASE,
    )

    private data class MatchScore(val tier: Int, val subTier: Int)

    internal fun extractCoreTitle(normTitle: String): String {
        var s = normTitle.trim()
        if (s.isBlank()) return s
        if (NON_ORIGINAL_MARKERS.any { it.containsMatchIn(s) }) return s

        fun stripTrailingTags(input: String): String {
            var cur = input.trim()
            while (true) {
                val stripped = cur
                    .replace(TRAILING_PAREN_TAG_REGEX, "")
                    .replace(TRAILING_OFFICIAL_VIDEO_REGEX, "")
                    .replace(TRAILING_DASH_REGEX, "")
                    .trim()
                if (stripped == cur || stripped.isBlank()) break
                cur = stripped
            }
            return cur
        }

        s = stripTrailingTags(s)
        val dashMatch = LEADING_ARTIST_DASH_REGEX.find(s)
        if (dashMatch != null) {
            val after = s.substring(dashMatch.range.last + 1).trim()
            if (HAS_ALNUM_REGEX.containsMatchIn(after)) {
                s = stripTrailingTags(after)
            }
        }
        return s
    }

    private fun queryTokens(normQuery: String): List<String> {
        val words = QUERY_TOKEN_REGEX.findAll(normQuery).map { it.value }.toList()
        return words.filter { it.length >= 3 }.ifEmpty { words }
    }

    private fun isRelevantTopResult(
        qTokens: List<String>,
        title: String,
        subtitle: String,
    ): Boolean {
        if (qTokens.isEmpty()) return false
        val combined = "${normalizeSearchText(title)} ${normalizeSearchText(subtitle)}"
        return qTokens.any { tok -> combined.contains(tok) }
    }

    private fun matchScore(normQuery: String, title: String, subtitle: String): MatchScore {
        if (normQuery.isBlank()) return MatchScore(4, 1)
        val normTitle = normalizeSearchText(title)
        if (normTitle.isBlank()) return MatchScore(4, 1)
        val normSub = normalizeSearchText(subtitle)
        val isNonOriginal = NON_ORIGINAL_MARKERS.any { it.containsMatchIn(normTitle) && !it.containsMatchIn(normQuery) }
        val qTokens = queryTokens(normQuery)
        val allWordsInTitle = qTokens.isNotEmpty() && qTokens.all { normTitle.contains(it) }
        val allWordsInTitleOrSub = qTokens.isNotEmpty() && qTokens.all { normTitle.contains(it) || normSub.contains(it) }
        val isOfficial = OFFICIAL_MARKER.containsMatchIn(normTitle)
        val subTier = if (isOfficial) 0 else 1

        if (isNonOriginal) {
            val tier = if (allWordsInTitle || normTitle.contains(normQuery)) 3 else 4
            return MatchScore(tier, subTier)
        }
        val coreTitle = extractCoreTitle(normTitle)
        if (normTitle == normQuery || coreTitle == normQuery) {
            return MatchScore(0, subTier)
        }
        if (normTitle.length >= 3 && normQuery.contains(normTitle) && normSub.isNotBlank() &&
            normSub.split(' ', ',', '·', '•').any { tok -> tok.length >= 3 && normQuery.contains(tok) }
        ) {
            return MatchScore(0, subTier)
        }
        if (normTitle.startsWith(normQuery) || coreTitle.startsWith(normQuery) || (allWordsInTitle && isOfficial)) {
            return MatchScore(1, subTier)
        }
        if (normTitle.contains(normQuery) || allWordsInTitle || (normTitle.length >= 4 && normQuery.contains(normTitle)) || allWordsInTitleOrSub) {
            return MatchScore(2, subTier)
        }
        return MatchScore(4, subTier)
    }

    private fun mergeTrackMetadata(first: Track, second: Track): Track {
        val mergedArtists = first.artists.ifEmpty { second.artists }
        val mergedAlbum = first.album ?: second.album
        val mergedDuration = if (first.durationMs > 0L) first.durationMs else second.durationMs
        val mergedImages = first.images.ifEmpty { second.images }
        return first.copy(
            durationMs = mergedDuration,
            artists = mergedArtists,
            album = mergedAlbum,
            images = mergedImages,
            explicit = first.explicit || second.explicit,
        )
    }

    /**
     * Merges and deduplicates [primary] (anonymous `WEB_REMIX`) and [secondary] (authenticated `WEB_REMIX`)
     * search pages by `videoId`/URI while preserving order, keeping relevant Top Results first, and
     * ranking official/original matches ahead of covers, AMVs, and live performances.
     */
    fun mergeSearchPages(
        query: String,
        primary: YtmSearchPage,
        secondary: YtmSearchPage,
    ): YtmSearchPage {
        val normQuery = normalizeSearchText(query)
        val qTokens = queryTokens(normQuery)
        val mergedTopKeys = primary.topResultKeys + secondary.topResultKeys
        val mergedTopVideoIds = primary.topResultVideoIds + secondary.topResultVideoIds

        val mergedItems = LinkedHashMap<String, Item>()
        for (item in primary.items + secondary.items) {
            val k = key(item)
            val prev = mergedItems[k]
            mergedItems[k] = if (prev is Item.Song && item is Item.Song) {
                Item.Song(mergeTrackMetadata(prev.track, item.track))
            } else {
                prev ?: item
            }
        }
        val orderedItems = if (normQuery.isBlank()) {
            mergedItems.values.toList()
        } else {
            mergedItems.values
                .withIndex()
                .map { (idx, item) ->
                    val title = itemTitle(item)
                    val subtitle = itemSubtitle(item)
                    val isTop = key(item) in mergedTopKeys ||
                        (item is Item.Song && item.track.uri.substringAfterLast(':') in mergedTopVideoIds) ||
                        (item is Item.Video && item.video.videoId in mergedTopVideoIds)
                    val score = if (isTop && isRelevantTopResult(qTokens, title, subtitle)) {
                        MatchScore(-1, 0)
                    } else {
                        matchScore(normQuery, title, subtitle)
                    }
                    Triple(score, idx, item)
                }
                .sortedWith(compareBy({ it.first.tier }, { it.first.subTier }, { it.second }))
                .map { it.third }
        }

        val mergedVideos = LinkedHashMap<String, YtmVideoCard>()
        for (v in primary.videos + secondary.videos) {
            val prev = mergedVideos[v.videoId]
            mergedVideos[v.videoId] = if (prev == null) {
                v
            } else {
                prev.copy(
                    subtitle = prev.subtitle.ifBlank { v.subtitle },
                    thumbnailUrl = prev.thumbnailUrl.ifBlank { v.thumbnailUrl },
                    durationText = prev.durationText ?: v.durationText,
                )
            }
        }
        val orderedVideos = if (normQuery.isBlank()) {
            mergedVideos.values.toList()
        } else {
            mergedVideos.values
                .withIndex()
                .map { (idx, v) ->
                    val isTop = v.videoId in mergedTopVideoIds || "ytmusic:video:${v.videoId}" in mergedTopKeys
                    val score = if (isTop && isRelevantTopResult(qTokens, v.title, v.subtitle)) {
                        MatchScore(-1, 0)
                    } else {
                        matchScore(normQuery, v.title, v.subtitle)
                    }
                    Triple(score, idx, v)
                }
                .sortedWith(compareBy({ it.first.tier }, { it.first.subTier }, { it.second }))
                .map { it.third }
        }

        return YtmSearchPage(
            items = orderedItems,
            videos = orderedVideos,
            topResultKeys = mergedTopKeys,
            topResultVideoIds = mergedTopVideoIds,
        )
    }

    /**
     * Order-preserving incremental merge for progressive search UI: keeps every already-displayed
     * item/video in [base] at its exact index (enriching blank metadata fields in-place when matched
     * by key/videoId), ranks new unique entries from [late] among themselves, and appends them.
     */
    fun mergeSearchPagesIncremental(
        query: String,
        base: YtmSearchPage,
        late: YtmSearchPage,
    ): YtmSearchPage {
        val normQuery = normalizeSearchText(query)
        val qTokens = queryTokens(normQuery)
        val mergedTopKeys = base.topResultKeys + late.topResultKeys
        val mergedTopVideoIds = base.topResultVideoIds + late.topResultVideoIds

        val baseItems = LinkedHashMap<String, Item>()
        for (item in base.items) baseItems[key(item)] = item
        val newItems = LinkedHashMap<String, Item>()
        for (item in late.items) {
            val k = key(item)
            val prev = baseItems[k]
            if (prev != null) {
                if (prev is Item.Song && item is Item.Song) {
                    baseItems[k] = Item.Song(mergeTrackMetadata(prev.track, item.track))
                }
            } else {
                val pNew = newItems[k]
                newItems[k] = if (pNew is Item.Song && item is Item.Song) {
                    Item.Song(mergeTrackMetadata(pNew.track, item.track))
                } else {
                    pNew ?: item
                }
            }
        }
        val appendedItems = if (normQuery.isBlank()) {
            newItems.values.toList()
        } else {
            newItems.values.withIndex()
                .map { (idx, item) ->
                    val title = itemTitle(item)
                    val subtitle = itemSubtitle(item)
                    val isTop = key(item) in mergedTopKeys ||
                        (item is Item.Song && item.track.uri.substringAfterLast(':') in mergedTopVideoIds) ||
                        (item is Item.Video && item.video.videoId in mergedTopVideoIds)
                    val score = if (isTop && isRelevantTopResult(qTokens, title, subtitle)) {
                        MatchScore(-1, 0)
                    } else {
                        matchScore(normQuery, title, subtitle)
                    }
                    Triple(score, idx, item)
                }
                .sortedWith(compareBy({ it.first.tier }, { it.first.subTier }, { it.second }))
                .map { it.third }
        }

        val baseVideos = LinkedHashMap<String, YtmVideoCard>()
        for (v in base.videos) baseVideos[v.videoId] = v
        val newVideos = LinkedHashMap<String, YtmVideoCard>()
        for (v in late.videos) {
            val prev = baseVideos[v.videoId]
            if (prev != null) {
                baseVideos[v.videoId] = prev.copy(
                    subtitle = prev.subtitle.ifBlank { v.subtitle },
                    thumbnailUrl = prev.thumbnailUrl.ifBlank { v.thumbnailUrl },
                    durationText = prev.durationText ?: v.durationText,
                )
            } else {
                newVideos.putIfAbsent(v.videoId, v)
            }
        }
        val appendedVideos = if (normQuery.isBlank()) {
            newVideos.values.toList()
        } else {
            newVideos.values.withIndex()
                .map { (idx, v) ->
                    val isTop = v.videoId in mergedTopVideoIds || "ytmusic:video:${v.videoId}" in mergedTopKeys
                    val score = if (isTop && isRelevantTopResult(qTokens, v.title, v.subtitle)) {
                        MatchScore(-1, 0)
                    } else {
                        matchScore(normQuery, v.title, v.subtitle)
                    }
                    Triple(score, idx, v)
                }
                .sortedWith(compareBy({ it.first.tier }, { it.first.subTier }, { it.second }))
                .map { it.third }
        }

        return YtmSearchPage(
            items = baseItems.values.toList() + appendedItems,
            videos = baseVideos.values.toList() + appendedVideos,
            topResultKeys = mergedTopKeys,
            topResultVideoIds = mergedTopVideoIds,
        )
    }

    /** Parses query autocomplete strings from `music/get_search_suggestions` in response order. */
    fun searchSuggestions(answer: JsonElement): List<String> {
        val ordered = ArrayList<String>()
        fun walk(e: JsonElement?) {
            when (e) {
                is JsonArray -> e.forEach(::walk)
                is JsonObject -> for ((k, v) in e) {
                    if ((k == "searchSuggestionRenderer" || k == "historySuggestionRenderer") && v is JsonObject) {
                        val q = (v.o("navigationEndpoint")?.o("searchEndpoint")?.s("query") ?: text(v.o("suggestion")))
                            ?.trim()
                            ?.takeIf { it.isNotBlank() }
                        if (q != null) ordered += q
                    } else {
                        walk(v)
                    }
                }
                else -> {}
            }
        }
        walk(answer)
        if (ordered.isNotEmpty()) return ordered.distinctBy { it.lowercase() }
        return deep(answer, "searchSuggestionsSectionRenderer")
            .flatMap { deep(it, "musicResponsiveListItemRenderer") }
            .mapNotNull { row ->
                val flex = row.a("flexColumns")?.firstOrNull()?.o()?.o("musicResponsiveListItemFlexColumnRenderer")?.o("text")
                text(flex)?.trim()?.takeIf { it.isNotBlank() }
            }
            .distinctBy { it.lowercase() }
    }

    private fun key(i: Item) = when (i) {
        is Item.Song -> i.track.uri
        is Item.Video -> "ytmusic:video:${i.video.videoId}"
        is Item.AlbumItem -> i.album.uri
        is Item.ArtistItem -> i.artist.uri
        is Item.PlaylistItem -> i.playlist.uri
    }

    /** A page's header (album, artist, playlist): its title, its subtitle and strapline runs, its images. */
    class Header(val title: String?, val subtitle: List<String>, val artists: List<ArtistRef>, val images: List<Image>, val description: String?)

    fun header(answer: JsonElement): Header? {
        val h = HEADERS.firstNotNullOfOrNull { deep(answer, it).firstOrNull() } ?: return null
        val sub = runs(h.o("subtitle")) + runs(h.o("secondSubtitle"))
        val strap = runs(h.o("straplineTextOne"))
        val desc = h.o("description")?.let { d -> text(d) ?: deep(d, "description").firstNotNullOfOrNull(::text) }
        return Header(
            text(h.o("title")),
            sub.mapNotNull { it.s("text")?.trim() }.filter { it.isNotEmpty() && it != "•" },
            artistsIn(strap).ifEmpty { artistsIn(sub) },
            images(h.o("thumbnail") ?: h.o("foregroundThumbnail")),
            desc,
        )
    }

    private val HEADERS = listOf(
        "musicResponsiveHeaderRenderer", "musicDetailHeaderRenderer", "musicImmersiveHeaderRenderer", "musicVisualHeaderRenderer", "musicEditablePlaylistDetailHeaderRenderer",
    )

    /** An album page: the album and its songs (their album and cover are the page's). */
    fun album(browseId: String, answer: JsonElement): Pair<Album, List<Track>> {
        val h = header(answer)
        val name = h?.title.orEmpty()
        val images = h?.images.orEmpty()
        val ref = AlbumRef(uri("album", browseId), name, images)
        val artists = h?.artists.orEmpty()
        val songs = rows(answer).filterIsInstance<Item.Song>().map { s ->
            val t = s.track
            t.copy(album = t.album ?: ref, artists = t.artists.filter { it.uri.isNotEmpty() }.ifEmpty { artists.ifEmpty { t.artists } })
        }
        val words = h?.subtitle.orEmpty()
        val album = Album(
            ref.uri, name, artists, images,
            type = words.firstOrNull()?.lowercase()?.takeIf { it in ALBUM_KINDS } ?: "album",
            releaseDate = words.firstOrNull { YEAR.matches(it) }, trackCount = songs.size,
        )
        return album to songs
    }

    /** An artist page: the artist, its top songs, its releases and the artists like it. */
    class ArtistPage(val artist: Artist, val songs: List<Track>, val albums: List<Album>, val related: List<Artist>, val about: String?)

    fun artist(channelId: String, answer: JsonElement): ArtistPage {
        val h = header(answer)
        val artist = Artist(uri("artist", channelId), h?.title.orEmpty(), h?.images.orEmpty())
        val songs = deep(answer, "musicShelfRenderer").firstOrNull()?.let { s -> deep(s, "musicResponsiveListItemRenderer").mapNotNull(::row) }
            .orEmpty().filterIsInstance<Item.Song>().map { it.track }
        val cards = cards(answer)
        return ArtistPage(
            artist, songs,
            cards.filterIsInstance<Item.AlbumItem>().map { a -> a.album.copy(artists = a.album.artists.ifEmpty { listOf(ArtistRef(artist.uri, artist.name)) }) },
            cards.filterIsInstance<Item.ArtistItem>().map { it.artist }.filter { it.uri != artist.uri },
            h?.description,
        )
    }

    /** One provider segment: the song position [primaryStartMs] pairs with the clip position. */
    data class CounterpartSegment(
        val primaryStartMs: Long,
        val counterpartStartMs: Long,
        val durationMs: Long,
    )

    /** The linked clip and, only when it passed validation, its provider time map. */
    data class LinkedClip(
        val videoId: String,
        val segments: List<CounterpartSegment> = emptyList(),
    )

    private data class CounterpartPair(val id: String, val entry: JsonObject)

    private val COUNTERPART_VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private const val MAX_COUNTERPART_SEGMENTS = 512
    private const val COVERAGE_ROUNDING_MS = 1_500L

    /** Call only for an audio track. Never use a recommendation from another row as its video. */
    fun linkedClipId(videoId: String, answer: JsonElement): String? = linkedCounterpart(videoId, answer)?.id

    /**
     * The provider's counterpart clip and segment map for [videoId], when the map is safe to use.
     *
     * A map is accepted only as a whole: every segment must carry non-negative starts and a
     * positive duration, stay on one monotone non-overlapping path on both axes, cover
     * [songDurationMs] apart from tiny rounding, and fit in [MAX_COUNTERPART_SEGMENTS].
     * An accepted id without segments means "use the existing audio alignment fallback".
     */
    fun linkedClip(videoId: String, answer: JsonElement, songDurationMs: Long): LinkedClip? {
        val pair = linkedCounterpart(videoId, answer) ?: return null
        return LinkedClip(pair.id, counterpartSegments(pair.entry, songDurationMs))
    }

    /** True only when [answer] contains a playlist panel row referencing [videoId]. */
    fun hasPanelRowForVideo(videoId: String, answer: JsonElement): Boolean {
        if (videoId.isBlank()) return false
        for (row in deep(answer, "playlistPanelVideoRenderer")) {
            val id = row.s("videoId") ?: watchOf(row)?.s("videoId")
            if (id == videoId) return true
        }
        return false
    }

    private fun linkedCounterpart(videoId: String, answer: JsonElement): CounterpartPair? {
        if (videoId.isBlank()) return null
        for (wrapper in deep(answer, "playlistPanelVideoWrapperRenderer")) {
            val main = wrapper.o("primaryRenderer")?.o("playlistPanelVideoRenderer")
            val mainId = main?.s("videoId") ?: main?.let { watchOf(it)?.s("videoId") }
            if (mainId == videoId) {
                for (entry in wrapper.a("counterpart").orEmpty()) {
                    val obj = entry.o() ?: continue
                    val row = obj.o("counterpartRenderer")?.o("playlistPanelVideoRenderer") ?: continue
                    val id = row.s("videoId") ?: watchOf(row)?.s("videoId") ?: continue
                    if (id == videoId || !id.matches(COUNTERPART_VIDEO_ID)) continue
                    val watch = watchOf(row)
                    if (watch?.s("videoId")?.let { it != id } == true) continue
                    if (videoType(watch) == "MUSIC_VIDEO_TYPE_ATV") continue
                    return CounterpartPair(id, obj)
                }
            } else if (main != null && mainId != null && mainId.matches(COUNTERPART_VIDEO_ID)) {
                val mainType = videoType(watchOf(main))
                if (mainType == "MUSIC_VIDEO_TYPE_OMV" || mainType == "MUSIC_VIDEO_TYPE_UGC") {
                    val matchedCounterpart = wrapper.a("counterpart").orEmpty().any { entry ->
                        val row = entry.o()?.o("counterpartRenderer")?.o("playlistPanelVideoRenderer")
                        val cId = row?.s("videoId") ?: row?.let { watchOf(it)?.s("videoId") }
                        cId == videoId
                    }
                    if (matchedCounterpart) {
                        // Reverse wrapper orientation (explicit OMV/UGC primary, ATV counterpart): let pairwise align map timestamps.
                        return CounterpartPair(mainId, JsonObject(emptyMap()))
                    }
                }
            }
        }
        return null
    }

    /** No real provider timestamp is a week long; keeps start + duration and playback seeks safe. */
    private const val MAX_COUNTERPART_TIMESTAMP_MS = 7L * 24 * 60 * 60 * 1_000

    /** All-or-nothing parse of `segmentMap.segment` in the matched counterpart entry. */
    private fun counterpartSegments(entry: JsonObject, songDurationMs: Long): List<CounterpartSegment> {
        if (songDurationMs <= 0L || songDurationMs > MAX_COUNTERPART_TIMESTAMP_MS) return emptyList()
        val array = entry.o("segmentMap")?.a("segment") ?: return emptyList()
        if (array.isEmpty() || array.size > MAX_COUNTERPART_SEGMENTS) return emptyList()
        val parsed = ArrayList<CounterpartSegment>(array.size)
        for (element in array) {
            val segment = element as? JsonObject ?: return emptyList()
            val primary = segment.millis("primaryVideoStartTimeMilliseconds") ?: return emptyList()
            val counterpart = segment.millis("counterpartVideoStartTimeMilliseconds") ?: return emptyList()
            val duration = segment.millis("durationMilliseconds") ?: return emptyList()
            if (duration <= 0L) return emptyList()
            if (primary >= songDurationMs) return emptyList()
            if (primary > MAX_COUNTERPART_TIMESTAMP_MS - duration ||
                counterpart > MAX_COUNTERPART_TIMESTAMP_MS - duration
            ) {
                return emptyList()
            }
            parsed += CounterpartSegment(primary, counterpart, duration)
        }
        parsed.sortBy { it.primaryStartMs }
        var primaryEnd = 0L
        var counterpartEnd = 0L
        for (segment in parsed) {
            if (segment.primaryStartMs < primaryEnd || segment.counterpartStartMs < counterpartEnd) return emptyList()
            primaryEnd = segment.primaryStartMs + segment.durationMs
            counterpartEnd = segment.counterpartStartMs + segment.durationMs
        }
        val tolerance = minOf(COVERAGE_ROUNDING_MS, songDurationMs / 100)
        var covered = 0L
        for (segment in parsed) {
            val from = segment.primaryStartMs.coerceAtMost(songDurationMs)
            val to = (segment.primaryStartMs + segment.durationMs).coerceAtMost(songDurationMs)
            if (to > from) covered += to - from
        }
        if (covered < songDurationMs - tolerance) return emptyList()
        return parsed
    }

    /** A provider millisecond field: a JSON number or a numeric string, truncated like the API's. */
    private fun JsonObject.millis(key: String): Long? {
        val raw = (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (raw.length > 32 || raw.any { !it.isDigit() && it != '.' }) return null
        val dec = raw.toBigDecimalOrNull() ?: return null
        if (dec.signum() < 0 || dec > BigDecimal.valueOf(MAX_COUNTERPART_TIMESTAMP_MS)) return null
        return dec.toLong()
    }

    /** A song's own row in its watch-next list (`playlistPanelVideoRenderer`), or null. */
    fun watchNextTrack(videoId: String, answer: JsonElement): Track? =
        RendererReader.readWatchNextTrack(videoId, answer)

    // ── Home, Explore, Charts & Playlist headers ──

    data class YtmChip(val title: String, val browseId: String, val params: String?, val selected: Boolean)
    data class YtmMoodTile(val title: String, val browseId: String, val params: String?, val stripeColorArgb: Long?)
    data class YtmVideoCard(val videoId: String, val title: String, val subtitle: String, val thumbnailUrl: String, val durationText: String? = null)
    data class YtmSampleItem(
        val videoId: String,
        val title: String,
        val artist: String,
        val albumTitle: String = "",
        val thumbnailUrl: String = "",
        val durationText: String? = null,
        val playlistId: String? = null,
        val startTimeMs: Long? = null,
        val endTimeMs: Long? = null,
    )
    data class YtmSamplesPage(
        val items: List<YtmSampleItem> = emptyList(),
        val continuation: String? = null,
        val isFallback: Boolean = false,
    )
    data class YtmShelf(
        val title: String,
        val items: List<Item> = emptyList(),
        val layoutHint: ShelfLayoutHint = ShelfLayoutHint.CARDS,
        val isListenAgain: Boolean = false,
        val isQuickPicks: Boolean = false,
    )
    data class YtmHomePage(
        val chips: List<YtmChip> = emptyList(),
        val quickPicks: List<Track> = emptyList(),
        val shelves: List<YtmShelf> = emptyList(),
        val videos: List<YtmVideoCard> = emptyList(),
        val continuation: String? = null,
        val listenAgain: YtmShelf? = shelves.firstOrNull { it.isListenAgain },
    )
    data class YtmExplorePage(
        val newReleases: List<Album> = emptyList(),
        val moods: List<YtmMoodTile> = emptyList(),
        val charts: List<Track> = emptyList(),
        val videos: List<YtmVideoCard> = emptyList(),
        val sections: List<YtmShelf> = emptyList(),
        val navButtons: List<YtmMoodTile> = emptyList(),
    )

    private const val OMV = "MUSIC_VIDEO_TYPE_OMV"
    private const val UGC = "MUSIC_VIDEO_TYPE_UGC"
    private val SHELF_KEYS = setOf("musicShelfRenderer", "musicCarouselShelfRenderer", "musicGridRenderer", "gridRenderer")
    private val EXPLORE_TOP_BROWSE_IDS = setOf("FEmusic_new_releases", "FEmusic_charts", "FEmusic_moods_and_genres")

    private fun collectShelvesInOrder(e: JsonElement?): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> for ((k, v) in x) {
                    if (k in SHELF_KEYS && v is JsonObject) {
                        out += v
                    } else {
                        walk(v)
                    }
                }
                is JsonArray -> x.forEach(::walk)
                else -> {}
            }
        }
        walk(e)
        return out
    }

    private fun sectionContinuation(answer: JsonElement): String? {
        val section = deep(answer, "sectionListContinuation").firstOrNull()
            ?: deep(answer, "sectionListRenderer").firstOrNull()
        return section?.a("continuations")?.let(::continuation) ?: continuation(answer)
    }

    private fun shelfTitle(shelf: JsonObject): String =
        text(shelf.o("header")?.o("musicCarouselShelfBasicHeaderRenderer")?.o("title"))
            ?: text(shelf.o("header")?.o("musicShelfRenderer")?.o("title"))
            ?: text(shelf.o("header")?.o("musicShelfHeaderRenderer")?.o("title"))
            ?: text(shelf.o("header")?.o("musicCardShelfHeaderBasicRenderer")?.o("title"))
            ?: text(shelf.o("header")?.o("gridHeaderRenderer")?.o("title"))
            ?: text(shelf.o("title"))
            ?: text(shelf.o("header")?.o("musicCarouselShelfBasicHeaderRenderer")?.o("strapline"))
            ?: ""

    private fun isListenAgainTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return "listen again" in t || "послушайте снова" in t || "послушать ещё раз" in t ||
            "послушать еще раз" in t || "слушать снова" in t || "повторить" in t
    }

    private fun isQuickPicksTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return "quick picks" in t || "быстрый выбор" in t
    }

    private fun isPodcastChipOrShelf(title: String): Boolean {
        val t = title.trim().lowercase()
        return "подкаст" in t || "podcast" in t || "эпизод" in t || "episode" in t ||
            "любимых шоу" in t || "аудиокниг" in t || "audiobook" in t
    }

    private fun isVideoShelfTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return "видеоклип" in t || "music video" in t || "клип" in t ||
            "живые выступления" in t || "live" in t || "слушать вместе" in t
    }

    private fun classifyLayoutHint(
        items: List<Item>,
        videoTitle: Boolean,
        listenAgain: Boolean,
    ): ShelfLayoutHint {
        var cardContainers = 0
        var songs = 0
        var videos = 0
        for (item in items) {
            when (item) {
                is Item.PlaylistItem, is Item.AlbumItem, is Item.ArtistItem -> cardContainers++
                is Item.Song -> songs++
                is Item.Video -> videos++
            }
        }
        val hasCards = cardContainers > 0
        val hasSongs = songs > 0
        val hasVideos = videos > 0
        val looksVideoShelf = hasVideos && (videoTitle || (!hasCards && songs <= videos))
        return when {
            looksVideoShelf -> ShelfLayoutHint.VIDEOS_16_9
            !hasCards && !hasVideos && hasSongs && !listenAgain -> ShelfLayoutHint.TRACKS_4ROW
            hasCards && (hasVideos || (hasSongs && !listenAgain)) -> ShelfLayoutHint.MIXED
            else -> ShelfLayoutHint.CARDS
        }
    }

    /** Single-pass shelf parser producing canonical typed [YtmShelf.items] and [YtmShelf.layoutHint]. */
    private fun parseShelf(s: JsonObject, quickPicksFound: Boolean): YtmShelf? {
        val title = shelfTitle(s)
        if (isPodcastChipOrShelf(title)) return null
        val videoTitle = isVideoShelfTitle(title)
        val rawItems = ArrayList<Item>()
        var hasRowSong = false

        fun walk(x: JsonElement?) {
            when (x) {
                is JsonObject -> for ((k, v) in x) {
                    when {
                        k == "musicResponsiveListItemRenderer" && v is JsonObject -> {
                            RendererReader.readRow(v)?.let { item ->
                                if (item is Item.Song) hasRowSong = true
                                rawItems += item
                            }
                        }
                        k == "musicTwoRowItemRenderer" && v is JsonObject -> {
                            RendererReader.readTwoRow(v, isVideoShelf = videoTitle)?.let { rawItems += it }
                        }
                        else -> walk(v)
                    }
                }
                is JsonArray -> x.forEach(::walk)
                else -> {}
            }
        }
        walk(s)

        val items = rawItems.distinctBy(::key)
        if (items.isEmpty()) return null

        val listenAgain = isListenAgainTitle(title)
        val quickPicks = hasRowSong && (isQuickPicksTitle(title) || (!quickPicksFound && !listenAgain))
        return YtmShelf(
            title = title,
            items = items,
            layoutHint = classifyLayoutHint(items, videoTitle = videoTitle, listenAgain = listenAgain),
            isListenAgain = listenAgain,
            isQuickPicks = quickPicks,
        )
    }

    private fun chips(answer: JsonElement): List<YtmChip> = deep(answer, "chipCloudChipRenderer").mapNotNull { chip ->
        val label = text(chip.o("text"))?.takeIf { it.isNotBlank() && !isPodcastChipOrShelf(it) } ?: return@mapNotNull null
        val ep = chip.o("navigationEndpoint")?.o("browseEndpoint") ?: return@mapNotNull null
        val id = ep.s("browseId") ?: return@mapNotNull null
        YtmChip(label, id, ep.s("params"), chip.b("isSelected") == true)
    }

    /** Parses `FEmusic_mixed_for_you` ("Миксы для вас"): Мой супермикс, Мой микс 1..6, и mood supermixes without duplicating `LM`. */
    fun mixedForYou(answer: JsonElement): YtmShelf {
        val title = header(answer)?.title?.takeIf { it.isNotBlank() }
            ?: collectShelvesInOrder(answer).firstNotNullOfOrNull { shelfTitle(it).takeIf(String::isNotBlank) }
            ?: "Миксы для вас"
        val items = cards(answer)
            .filterIsInstance<Item.PlaylistItem>()
            .filter { pl ->
                val rawId = pl.playlist.uri.substringAfterLast(':').uppercase()
                rawId != "LM" && rawId != "VLLM"
            }
            .distinctBy { it.playlist.uri }
        return YtmShelf(
            title = title,
            items = items,
            layoutHint = ShelfLayoutHint.CARDS,
        )
    }

    /** Parses `FEmusic_home` (and its `continuation` pages): chips, Quick Picks, Listen Again, ordered shelves, 16:9 videos, and continuation token. */
    fun homePage(answer: JsonElement): YtmHomePage {
        val chipList = chips(answer)
        val shelvesOut = ArrayList<YtmShelf>()
        val quickPicks = ArrayList<Track>()
        val allVideos = ArrayList<YtmVideoCard>()

        val shelfRenderers = collectShelvesInOrder(answer)
        val seenShelves = java.util.IdentityHashMap<JsonObject, Boolean>()
        for (s in shelfRenderers) {
            if (seenShelves.put(s, true) != null) continue
            val shelf = parseShelf(s, quickPicksFound = quickPicks.isNotEmpty()) ?: continue
            if (shelf.isQuickPicks && quickPicks.isEmpty()) {
                quickPicks += shelf.items.filterIsInstance<Item.Song>().map { it.track }
            }
            allVideos += shelf.items.filterIsInstance<Item.Video>().map { it.video }
            shelvesOut += shelf
        }
        return YtmHomePage(
            chips = chipList,
            quickPicks = quickPicks.distinctBy { it.uri },
            shelves = shelvesOut,
            videos = allVideos.distinctBy { it.videoId },
            continuation = sectionContinuation(answer),
            listenAgain = shelvesOut.firstOrNull { it.isListenAgain },
        )
    }

    private fun moodButtons(e: JsonElement): List<YtmMoodTile> =
        deep(e, "musicNavigationButtonRenderer").mapNotNull { btn ->
            val title = text(btn.o("buttonText"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val ep = btn.o("clickCommand")?.o("browseEndpoint") ?: return@mapNotNull null
            val id = ep.s("browseId") ?: return@mapNotNull null
            val stripe = (btn.o("solid")?.get("leftStripeColor") as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
            YtmMoodTile(title, id, ep.s("params"), stripe)
        }

    /** Parses `FEmusic_explore` + optional `FEmusic_charts`, `FEmusic_moods_and_genres`, and `FEmusic_new_releases`. */
    fun explorePage(
        exploreAnswer: JsonElement,
        chartsAnswer: JsonElement? = null,
        moodsAnswer: JsonElement? = null,
        newReleasesAnswer: JsonElement? = null,
    ): YtmExplorePage {
        val exploreShelves = collectShelvesInOrder(exploreAnswer).mapNotNull { parseShelf(it, quickPicksFound = true) }
        val chartShelves = chartsAnswer?.let { collectShelvesInOrder(it).mapNotNull { s -> parseShelf(s, quickPicksFound = true) } }.orEmpty()
        val newReleaseShelves = newReleasesAnswer?.let { collectShelvesInOrder(it).mapNotNull { s -> parseShelf(s, quickPicksFound = true) } }.orEmpty()
        val sections = (exploreShelves + chartShelves + newReleaseShelves).distinctBy {
            "${it.title.trim().lowercase()}:${it.items.size}:${it.layoutHint}"
        }

        val albums = (
            cards(exploreAnswer).filterIsInstance<Item.AlbumItem>().map { it.album } +
                newReleasesAnswer?.let { cards(it).filterIsInstance<Item.AlbumItem>().map { a -> a.album } }.orEmpty() +
                sections.flatMap { it.items }.filterIsInstance<Item.AlbumItem>().map { it.album }
            ).distinctBy { it.uri }

        val exploreButtons = moodButtons(exploreAnswer)
        val navButtons = exploreButtons.filter { it.browseId in EXPLORE_TOP_BROWSE_IDS }.distinctBy { it.browseId }
        val moodButtonsFromMoods = moodsAnswer?.let(::moodButtons).orEmpty()
        val moods = (
            moodButtonsFromMoods +
                exploreButtons.filterNot { moodButtonsFromMoods.isNotEmpty() && it.browseId in EXPLORE_TOP_BROWSE_IDS }
            ).distinctBy { it.title.lowercase() }

        val directChartSongs = chartsAnswer?.let { c ->
            (rows(c).filterIsInstance<Item.Song>() + cards(c).filterIsInstance<Item.Song>()).map { it.track }
        }.orEmpty().distinctBy { it.uri }

        val chartVideoFallbackTracks = if (chartsAnswer != null && directChartSongs.size < 5) {
            val fromShelves = chartShelves.flatMap { it.items }.filterIsInstance<Item.Video>().map { it.video }
            val fromCards = deep(chartsAnswer, "musicTwoRowItemRenderer")
                .mapNotNull { (RendererReader.readTwoRow(it, allowVideoTypeAsVideo = true) as? Item.Video)?.video }
            val fromRows = deep(chartsAnswer, "musicResponsiveListItemRenderer")
                .mapNotNull { (RendererReader.readRow(it, allowVideoTypeAsVideo = true) as? Item.Video)?.video }
            (fromShelves + fromCards + fromRows)
                .distinctBy { it.videoId }
                .map(::videoCardToTrack)
        } else {
            emptyList()
        }

        val chartTracks = (directChartSongs + chartVideoFallbackTracks)
            .distinctBy { it.uri }
            .ifEmpty {
                rows(exploreAnswer).filterIsInstance<Item.Song>().map { it.track }.distinctBy { it.uri }
            }

        val videos = (
            sections.flatMap { it.items }.filterIsInstance<Item.Video>().map { it.video } +
                deep(exploreAnswer, "musicTwoRowItemRenderer")
                    .mapNotNull { (RendererReader.readTwoRow(it, allowVideoTypeAsVideo = true) as? Item.Video)?.video } +
                chartsAnswer?.let {
                    deep(it, "musicTwoRowItemRenderer")
                        .mapNotNull { c -> (RendererReader.readTwoRow(c, allowVideoTypeAsVideo = true) as? Item.Video)?.video }
                }.orEmpty() +
                newReleasesAnswer?.let {
                    deep(it, "musicTwoRowItemRenderer")
                        .mapNotNull { c -> (RendererReader.readTwoRow(c, allowVideoTypeAsVideo = true) as? Item.Video)?.video }
                }.orEmpty()
            ).distinctBy { it.videoId }

        return YtmExplorePage(
            newReleases = albums,
            moods = moods,
            charts = chartTracks,
            videos = videos,
            sections = sections,
            navButtons = navButtons,
        )
    }

    private fun videoCardToTrack(v: YtmVideoCard): Track {
        val artist = v.subtitle.split("·", "•")
            .map { it.trim() }
            .firstOrNull { part ->
                part.isNotBlank() &&
                    !RendererReader.isVideoKindLabel(part) &&
                    lengthMs(part) == null &&
                    !YEAR.matches(part)
            }
        val imgs = if (v.thumbnailUrl.isNotBlank()) listOf(Image(v.thumbnailUrl, 480, 360)) else emptyList()
        return Track(
            uri = uri("track", v.videoId),
            name = v.title,
            durationMs = lengthMs(v.durationText) ?: 0L,
            artists = artist?.let { listOf(ArtistRef("", it)) }.orEmpty(),
            album = if (imgs.isNotEmpty()) AlbumRef("", "", imgs) else null,
            images = imgs,
        )
    }

    private fun isPriorityChartPlaylistTitle(title: String): Boolean {
        val t = title.trim().lowercase()
        return "топ" in t || "top" in t || "трек" in t || "song" in t ||
            "trending" in t || "тренд" in t || "чарт" in t || "chart" in t
    }

    /** Extracts chart playlists from `FEmusic_charts`, prioritizing Top Songs / Trending playlists. */
    fun chartPlaylists(chartsAnswer: JsonElement): List<Playlist> {
        val all = (cards(chartsAnswer) + rows(chartsAnswer))
            .filterIsInstance<Item.PlaylistItem>()
            .map { it.playlist }
            .distinctBy { it.uri }
        val preferred = all.filter { isPriorityChartPlaylistTitle(it.name) }
        val rest = all.filterNot { isPriorityChartPlaylistTitle(it.name) }
        return preferred + rest
    }

    /** Parses `FEmusic_immersive` (Samples) and its `continuation` / `watch-next` fallback responses. */
    fun samplesPage(answer: JsonElement): YtmSamplesPage {
        val out = ArrayList<YtmSampleItem>()
        val dedicated = listOf(
            "musicImmersiveItemRenderer",
            "musicSamplesItemRenderer",
            "musicMultiSelectVideoItemRenderer",
            "shortsLockupViewModel",
            "playlistPanelVideoRenderer",
        ).flatMap { deep(answer, it) }
        for (obj in dedicated) {
            RendererReader.readSample(obj)?.let { out += it }
        }
        for (c in deep(answer, "musicTwoRowItemRenderer")) {
            when (val item = RendererReader.readTwoRow(c, allowVideoTypeAsVideo = true)) {
                is Item.Video -> {
                    val v = item.video
                    val watch = RendererReader.watchEndpoint(c, checkOverlay = true)
                    val (startMs, endMs) = RendererReader.sampleBounds(c, watch, RendererReader.reelEndpoint(c))
                    out += YtmSampleItem(
                        videoId = v.videoId,
                        title = v.title,
                        artist = v.subtitle,
                        thumbnailUrl = v.thumbnailUrl,
                        durationText = v.durationText,
                        playlistId = watch?.s("playlistId"),
                        startTimeMs = startMs,
                        endTimeMs = endMs,
                    )
                }
                else -> RendererReader.readSample(c)?.let { out += it }
            }
        }
        for (r in deep(answer, "musicResponsiveListItemRenderer")) {
            val item = RendererReader.readRow(r)
            if (item is Item.Song) {
                val t = item.track
                val vid = t.uri.substringAfterLast(':')
                val thumb = RendererReader.bestThumbUrl(t.album?.images.orEmpty().ifEmpty { t.images }, vid)
                val watch = RendererReader.watchEndpoint(r, checkOverlay = true)
                val (startMs, endMs) = RendererReader.sampleBounds(r, watch, RendererReader.reelEndpoint(r))
                out += YtmSampleItem(
                    videoId = vid,
                    title = t.name,
                    artist = t.artists.joinToString(", ") { it.name },
                    albumTitle = t.album?.name.orEmpty(),
                    thumbnailUrl = thumb,
                    startTimeMs = startMs,
                    endTimeMs = endMs,
                )
            }
        }
        return YtmSamplesPage(
            items = out.distinctBy { it.videoId },
            continuation = sectionContinuation(answer),
            isFallback = false,
        )
    }

    /** Parses saved/liked albums from `FEmusic_liked_albums`. */
    fun libraryAlbums(answer: JsonElement): List<Album> =
        (cards(answer) + rows(answer)).filterIsInstance<Item.AlbumItem>().map { it.album }.distinctBy { it.uri }

    /** Parses saved/subscribed artists from `FEmusic_library_corpus_track_artists` or `FEmusic_library_corpus_artists`. */
    fun libraryArtists(answer: JsonElement): List<Artist> =
        (cards(answer) + rows(answer)).filterIsInstance<Item.ArtistItem>().map { it.artist }.distinctBy { it.uri }

    /** Header metadata for a YouTube Music playlist page. */
    fun playlistHeader(browseId: String, answer: JsonElement): Playlist? {
        val h = header(answer) ?: return null
        val words = h.subtitle
        val count = words.firstNotNullOfOrNull(::countOf) ?: 0
        val owner = words.firstOrNull { !it.equals("Playlist", ignoreCase = true) && countOf(it) == null }
        return Playlist(
            uri = playlistUri(browseId),
            name = h.title.orEmpty(),
            description = h.description,
            owner = owner,
            images = h.images,
            trackCount = count,
        )
    }

    /** Extracts video / music-video items from a search response (`OMV`/`UGC` rows, video shelves, and 16:9 cards). */
    fun searchVideos(answer: JsonElement): List<YtmVideoCard> = searchAll(answer).videos

    /** Track count parsed from the page header subtitle when present. */
    internal fun headerCount(answer: JsonElement): Int? =
        header(answer)?.subtitle?.firstNotNullOfOrNull(::countOf)

    /** Count of liked tracks from `VLLM` header subtitle when available, else parsed row count. */
    fun likedCount(answer: JsonElement): Int? {
        val fromHeader = headerCount(answer)
        if (fromHeader != null && fromHeader > 0) return fromHeader
        val r = rows(answer).size
        return r.takeIf { it > 0 }
    }
}
