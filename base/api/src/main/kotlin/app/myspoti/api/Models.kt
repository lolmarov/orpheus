package app.myspoti.api

/** A Spotify-style uri such as `spotify:track:{id}`. Kept as a string so every kind fits. */
typealias Uri = String

data class Image(val url: String, val width: Int? = null, val height: Int? = null)

/** Picks the smallest image at least [minPx] wide, or the largest one. */
fun List<Image>.best(minPx: Int): Image? =
    filter { (it.width ?: 0) >= minPx }.minByOrNull { it.width ?: 0 } ?: maxByOrNull { it.width ?: 0 }

data class ArtistRef(val uri: Uri, val name: String)

data class AlbumRef(val uri: Uri, val name: String, val images: List<Image> = emptyList())

data class Track(
    val uri: Uri,
    val name: String,
    val durationMs: Long,
    val artists: List<ArtistRef>,
    val album: AlbumRef?,
    val explicit: Boolean = false,
    val playable: Boolean = true,
    /** Position in a playlist; needed to remove or move this exact row. */
    val uid: String? = null,
    /** When it was added to the playlist (ISO 8601), for playlist rows. */
    val addedAt: String? = null,
    /** Spotify knows a music video of it (its own "switch to video"), when the answer says. */
    val hasVideo: Boolean = false,
    /** Direct track artwork thumbnails (essential when a YT Music row omits album metadata). */
    val images: List<Image> = emptyList(),
)

private val YTM_VIDEO_ID_PATTERN = Regex("^[A-Za-z0-9_-]{11}$")
private val YTM_WATCH_V_PATTERN = Regex("[?&]v=([A-Za-z0-9_-]{11})")
private val GOOGLE_WH_PARAM_PATTERN = Regex("=w(\\d+)-h(\\d+)[^&?\\s]*")
private val GOOGLE_S_PARAM_PATTERN = Regex("=s(\\d+)[^&?\\s]*")
private val LEGACY_4_3_YTIMG_PATTERN = Regex(
    """https?://i\.ytimg\.com/vi(?:_webp)?/[A-Za-z0-9_-]+/(?:hqdefault|sddefault|default)\.(?:jpg|webp)(?:\?.*)?$""",
    RegexOption.IGNORE_CASE,
)
private val VIDEO_OR_CANVAS_EXT_PATTERN = Regex("""\.(?:mp4|m3u8|webm|mkv|mov|ts)(?:[?#]|$)""", RegexOption.IGNORE_CASE)

/** Version tag mixed into Glide disk cache keys for letterbox-trimmed legacy YouTube thumbnails. */
const val POSTER_CACHE_KEY_VERSION: String = "yt-trim-v3"

/** True when [url] refers to a video or Spotify Canvas asset that must never be processed as a thumbnail. */
fun isVideoOrCanvasMediaUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    val lower = trimmed.lowercase()
    return "canvaz.scdn.co" in lower ||
        "googlevideo.com" in lower ||
        "videoplayback" in lower ||
        "/canvas/" in lower ||
        VIDEO_OR_CANVAS_EXT_PATTERN.containsMatchIn(lower)
}

/**
 * True only for legacy 4:3 `i.ytimg.com` thumbnail URLs (`hqdefault`, `sddefault`, `default`)
 * that may contain baked-in black letterbox bars. Always false for video/Canvas, `maxresdefault`,
 * `hq720`, `mqdefault`, Google-hosted artwork, Spotify covers, and URLs with `sqp=`/`rs=`.
 */
fun isLegacyLetterboxedYtimgUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty() || isVideoOrCanvasMediaUrl(trimmed)) return false
    val lower = trimmed.lowercase()
    if ("sqp=" in lower || "rs=" in lower) return false
    return LEGACY_4_3_YTIMG_PATTERN.matches(trimmed)
}

/**
 * Unified poster representation shared by Audio, Clip-Loading, and Clip-Error states.
 * Wave 2 `PlayerScreen` reads this single model so image URL, aspect bounds, and cache version
 * stay consistent across playback mode transitions.
 */
data class FullPosterModel(
    val primaryUrl: String,
    val fallbackUrl: String = "",
    val width: Int? = null,
    val height: Int? = null,
    val isLegacyLetterboxed: Boolean = false,
    val cacheKeyVersion: String = POSTER_CACHE_KEY_VERSION,
    val hasNoBetterVariant: Boolean = false,
) {
    val aspectRatio: Float?
        get() = if (width != null && height != null && width > 0 && height > 0) {
            width.toFloat() / height.toFloat()
        } else null
}

/**
 * Picks the best full uncropped, unletterboxed poster variant from [this], preferring non-legacy
 * variants over 4:3 `hqdefault`/`sddefault` even when the legacy frame reports slightly more pixels.
 * Preserves the original aspect ratio of the selected image.
 */
fun List<Image>.bestFullPoster(minPx: Int = 600): Image? {
    val valid = filter { it.url.isNotBlank() && !isVideoOrCanvasMediaUrl(it.url) }
    if (valid.isEmpty()) return null
    val nonLegacy = valid.filterNot { isLegacyLetterboxedYtimgUrl(it.url) }
    val pool = nonLegacy.ifEmpty { valid }
    return pool.best(minPx)
}

/**
 * Bounded, thread-safe in-memory catalog mapping YouTube video IDs to their parsed poster
 * [Image] candidates (LRU capacity [MAX_ENTRIES]). Populated by `YtmParse` whenever artwork
 * thumbnails are parsed for a known `videoId` so `PlayerScreen` can select the best full
 * uncropped/unletterboxed poster variant and a real fallback URL instead of an empty list.
 */
object YtmPosterCatalog {
    const val MAX_ENTRIES: Int = 512
    private const val MAX_IMAGES_PER_VIDEO: Int = 16

    private val lock = Any()
    private val cache = object : LinkedHashMap<String, List<Image>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Image>>?): Boolean =
            size > MAX_ENTRIES
    }

    private fun imageArea(img: Image): Long =
        (img.width ?: 0).coerceAtLeast(0).toLong() * (img.height ?: 0).coerceAtLeast(0).toLong()

    private fun imageTier(img: Image): Int = if (isLegacyLetterboxedYtimgUrl(img.url)) 0 else 1

    /** Records parsed [images] for [videoIdOrUri], merging with any existing non-legacy candidates. */
    fun record(videoIdOrUri: String?, images: List<Image>) {
        val videoId = extractYtmVideoId(videoIdOrUri) ?: return
        val filtered = images.filter { it.url.isNotBlank() && !isVideoOrCanvasMediaUrl(it.url) }
        if (filtered.isEmpty()) return
        synchronized(lock) {
            val merged = LinkedHashMap<String, Image>()
            for (img in cache[videoId].orEmpty() + filtered) {
                val url = cleanYtmThumbnailUrl(img.url)
                if (url.isBlank()) continue
                val normalized = if (url == img.url) img else img.copy(url = url)
                val prev = merged[url]
                if (prev == null || imageArea(normalized) > imageArea(prev)) {
                    merged[url] = normalized
                }
            }
            cache[videoId] = merged.values
                .sortedWith(compareByDescending<Image> { imageTier(it) }.thenByDescending { imageArea(it) })
                .take(MAX_IMAGES_PER_VIDEO)
        }
    }

    /** Returns an immutable snapshot of known poster candidates for [videoIdOrUri], or empty if unknown. */
    fun candidatesFor(videoIdOrUri: String?): List<Image> {
        val videoId = extractYtmVideoId(videoIdOrUri) ?: return emptyList()
        return synchronized(lock) { cache[videoId]?.toList().orEmpty() }
    }

    /** Current number of cached video entries (primarily for tests/diagnostics). */
    fun size(): Int = synchronized(lock) { cache.size }

    /** Clears all cached entries (for unit tests). */
    fun clear() {
        synchronized(lock) { cache.clear() }
    }
}

/**
 * Resolves a [FullPosterModel] for Audio, Clip-Loading, and Clip-Error display.
 * Prefers full uncropped/unletterboxed variants from [candidates], falls back to [fallbackCoverUri],
 * and finally falls back to `hqdefault.jpg` (marking [FullPosterModel.hasNoBetterVariant] = true)
 * when only a video id is known.
 */
fun resolveYtmFullPoster(
    candidates: List<Image>,
    fallbackCoverUri: String?,
    uriOrUrl: String?,
    minPx: Int = 600,
): FullPosterModel {
    val bestCandidate = candidates.bestFullPoster(minPx)
    if (bestCandidate != null) {
        val url = resolveYtmCoverUri(bestCandidate.url, uriOrUrl, minPx)
        val isLegacy = isLegacyLetterboxedYtimgUrl(url)
        val secondaryCandidate = candidates
            .asSequence()
            .filter { it.url.isNotBlank() && !isVideoOrCanvasMediaUrl(it.url) }
            .map { resolveYtmCoverUri(it.url, uriOrUrl, minPx) }
            .firstOrNull { it.isNotBlank() && it != url }
        val resolvedCoverFallback = resolveYtmCoverUri(fallbackCoverUri, uriOrUrl, minPx)
            .takeIf { it.isNotBlank() && it != url }
        val defaultHqFallback = extractYtmVideoId(uriOrUrl)
            ?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" }
            ?.takeIf { it != url }
        val fallback = secondaryCandidate
            ?: resolvedCoverFallback
            ?: if (isLegacy) "" else defaultHqFallback.orEmpty()
        return FullPosterModel(
            primaryUrl = url,
            fallbackUrl = if (fallback == url) "" else fallback,
            width = bestCandidate.width,
            height = bestCandidate.height,
            isLegacyLetterboxed = isLegacy,
            cacheKeyVersion = POSTER_CACHE_KEY_VERSION,
            hasNoBetterVariant = isLegacy && candidates.all { isLegacyLetterboxedYtimgUrl(it.url) },
        )
    }

    val resolvedFallback = resolveYtmCoverUri(fallbackCoverUri, uriOrUrl, minPx)
    if (resolvedFallback.isBlank()) {
        return FullPosterModel(
            primaryUrl = "",
            fallbackUrl = "",
            hasNoBetterVariant = true,
        )
    }
    val isLegacy = isLegacyLetterboxedYtimgUrl(resolvedFallback)
    val inferredDims = when {
        resolvedFallback.contains("/maxresdefault.", ignoreCase = true) -> 1280 to 720
        resolvedFallback.contains("/hq720.", ignoreCase = true) -> 1280 to 720
        resolvedFallback.contains("/sddefault.", ignoreCase = true) -> 640 to 480
        resolvedFallback.contains("/hqdefault.", ignoreCase = true) -> 480 to 360
        resolvedFallback.contains("/mqdefault.", ignoreCase = true) -> 320 to 180
        else -> null
    }
    return FullPosterModel(
        primaryUrl = resolvedFallback,
        fallbackUrl = "",
        width = inferredDims?.first,
        height = inferredDims?.second,
        isLegacyLetterboxed = isLegacy,
        cacheKeyVersion = POSTER_CACHE_KEY_VERSION,
        hasNoBetterVariant = isLegacy,
    )
}

/** Extracts an 11-character YouTube video id from a YTM URI, `ytm:` key, watch URL, or bare id. */
fun extractYtmVideoId(uriOrUrl: String?): String? {
    val raw = uriOrUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val candidate = when {
        raw.startsWith("ytmusic://track/") ->
            raw.removePrefix("ytmusic://track/").substringBefore('?').substringBefore('/').substringBefore('|')
        raw.startsWith("ytmusic:track:") ->
            raw.removePrefix("ytmusic:track:").substringBefore('?').substringBefore('|')
        raw.startsWith("ytm:") ->
            raw.removePrefix("ytm:").substringBefore('?').substringBefore('|')
        raw.startsWith("spotify:") || raw.startsWith("episode:") || raw.startsWith("local:") ->
            return null
        raw.contains("youtube.com/watch") || raw.contains("youtu.be/") -> {
            val fromQuery = YTM_WATCH_V_PATTERN.find(raw)?.groupValues?.getOrNull(1)
            fromQuery ?: raw.substringAfter("youtu.be/", "").substringBefore('?').substringBefore('/')
        }
        else -> raw
    }
    return candidate.takeIf { YTM_VIDEO_ID_PATTERN.matches(it) }
}

/**
 * Strips low-res crop/resize query parameters (`sqp`, `rs`) from YouTube image CDN URLs (`i.ytimg.com`)
 * so full-resolution artwork loads cleanly (baked 4:3 letterbox bars are trimmed on decode by Glide),
 * and normalizes protocol-relative URLs to `https:`.
 */
fun cleanYtmThumbnailUrl(rawUrl: String): String {
    val normalized = rawUrl.trim().let { if (it.startsWith("//")) "https:$it" else it }
    if (!normalized.contains("ytimg.com", ignoreCase = true) || !normalized.contains('?')) {
        return normalized
    }
    val hashIdx = normalized.indexOf('#')
    val withoutFragment = if (hashIdx >= 0) normalized.substring(0, hashIdx) else normalized
    val fragment = if (hashIdx >= 0) normalized.substring(hashIdx) else ""
    val qIdx = withoutFragment.indexOf('?')
    if (qIdx < 0) return normalized
    val base = withoutFragment.substring(0, qIdx)
    val query = withoutFragment.substring(qIdx + 1)
    val kept = query.split('&').filter { param ->
        val key = param.substringBefore('=').lowercase()
        param.isNotBlank() && key != "sqp" && key != "rs"
    }
    return if (kept.isEmpty()) base + fragment else "$base?${kept.joinToString("&")}$fragment"
}

/**
 * Resolves and upscales YouTube Music artwork:
 * - Strips `?sqp=...&rs=...` crop parameters on `i.ytimg.com`.
 * - Upgrades Google / YTM thumbnail URLs (`googleusercontent.com` / `ggpht.com`) to at least [minPx]
 *   (e.g. `=w600-h600-l90-rj`, preserving 16:9 wide aspect as `=w640-h360-l90-rj`).
 * - Falls back to `https://i.ytimg.com/vi/<11-char-vid>/hqdefault.jpg` when [coverUri] is blank
 *   and [uriOrUrl] yields a valid 11-character YouTube video id.
 */
fun resolveYtmCoverUri(coverUri: String?, uriOrUrl: String?, minPx: Int = 600): String {
    val rawCover = coverUri?.trim().orEmpty()
    if (rawCover.isNotEmpty()) {
        val normalized = cleanYtmThumbnailUrl(rawCover)
        if (!normalized.contains("googleusercontent.com", ignoreCase = true) &&
            !normalized.contains("ggpht.com", ignoreCase = true)
        ) {
            return normalized
        }
        val targetPx = minPx.coerceAtLeast(1)
        val wh = GOOGLE_WH_PARAM_PATTERN.find(normalized)
        if (wh != null) {
            val w = wh.groupValues[1].toIntOrNull() ?: 0
            val h = wh.groupValues[2].toIntOrNull() ?: 0
            val isWide = w > 0 && h > 0 && w.toFloat() / h.toFloat() >= 1.3f
            return if (isWide) {
                val targetW = maxOf(targetPx, 640)
                val targetH = (targetW * 9) / 16
                if (w >= targetW) normalized else normalized.replaceRange(wh.range, "=w$targetW-h$targetH-l90-rj")
            } else {
                if (w >= targetPx && h >= targetPx) normalized else normalized.replaceRange(wh.range, "=w$targetPx-h$targetPx-l90-rj")
            }
        }
        val sMatch = GOOGLE_S_PARAM_PATTERN.find(normalized)
        if (sMatch != null) {
            val s = sMatch.groupValues[1].toIntOrNull() ?: 0
            return if (s >= targetPx) normalized else normalized.replaceRange(sMatch.range, "=w$targetPx-h$targetPx-l90-rj")
        }
        return normalized
    }
    val vid = extractYtmVideoId(uriOrUrl) ?: return ""
    return "https://i.ytimg.com/vi/$vid/hqdefault.jpg"
}

/** Best artwork URL across direct [Track.images], [Track.album] images, or YT Music video thumbnail fallback. */
fun Track.bestCoverUrl(minPx: Int = 600): String {
    val raw = images.best(minPx)?.url?.takeIf { it.isNotBlank() }
        ?: album?.images?.best(minPx)?.url?.takeIf { it.isNotBlank() }
    return resolveYtmCoverUri(raw, uri, minPx)
}

data class Album(
    val uri: Uri,
    val name: String,
    val artists: List<ArtistRef>,
    val images: List<Image>,
    val type: String,
    val releaseDate: String?,
    val trackCount: Int,
    val label: String? = null,
)

data class Artist(
    val uri: Uri,
    val name: String,
    val images: List<Image>,
    val followers: Long? = null,
    val monthlyListeners: Long? = null,
    val verified: Boolean = false,
)

data class Playlist(
    val uri: Uri,
    val name: String,
    val description: String?,
    val owner: String?,
    val images: List<Image>,
    val trackCount: Int,
    val editable: Boolean = false,
    val ownerUri: Uri? = null,
    val ownerImages: List<Image> = emptyList(),
    val followers: Long? = null,
    /** A Spotify Blend (a playlist shared by taste between people). */
    val isBlend: Boolean = false,
    /** This account is a member (not the owner) and may leave: `currentUserCapabilities.canCancelMembership`. */
    val canLeave: Boolean = false,
)

/**
 * A playlist's base permission, as the Web Player sets it: anyone may view it (public),
 * nobody but the owner (private, "BLOCKED"), or anyone may add and remove tracks.
 */
enum class PlaylistAccess(val permission: String) {
    PUBLIC("VIEWER"), PRIVATE("BLOCKED"), COLLABORATIVE("CONTRIBUTOR");
    companion object { fun of(permission: String?) = entries.firstOrNull { it.permission == permission } ?: PUBLIC }
}

/** Client-side orders for a playlist's rows. [CUSTOM] is the playlist's own order. */
enum class PlaylistSort { CUSTOM, TITLE, ARTIST, ALBUM, ADDED_AT, DURATION }

/**
 * Sorts playlist rows the way the Web Player's sort menu does. The server has no sort
 * parameter, so this runs on rows already loaded. Ties keep the playlist's own order.
 */
fun List<Track>.sortedFor(sort: PlaylistSort, descending: Boolean = false): List<Track> {
    val order: Comparator<Track> = when (sort) {
        PlaylistSort.CUSTOM -> return if (descending) asReversed() else this
        PlaylistSort.TITLE -> compareBy<Track> { it.name.lowercase() }
        PlaylistSort.ARTIST -> compareBy<Track> { it.artists.firstOrNull()?.name?.lowercase() ?: "" }
        PlaylistSort.ALBUM -> compareBy<Track> { it.album?.name?.lowercase() ?: "" }
        PlaylistSort.ADDED_AT -> compareBy<Track> { it.addedAt ?: "" }
        PlaylistSort.DURATION -> compareBy<Track> { it.durationMs }
    }
    return sortedWith(if (descending) order.reversed() else order)
}

/** One page of a longer list. [nextOffset] is null on the last page. */
data class Page<T>(val items: List<T>, val offset: Int, val total: Int, val nextOffset: Int?)

data class SearchResults(
    val tracks: Page<Track>,
    val artists: Page<Artist>,
    val albums: Page<Album>,
    val playlists: Page<Playlist>,
)

enum class Repeat { OFF, CONTEXT, TRACK }

enum class ItemKind { TRACK, EPISODE, AD }

/** What the player is on now. Ads never reach the UI as the current item. */
data class NowPlaying(
    val kind: ItemKind,
    val uri: Uri,
    val uid: String?,
    val name: String,
    val artists: List<ArtistRef>,
    val album: AlbumRef?,
    val imageUrl: String?,
    val durationMs: Long,
    val explicit: Boolean = false,
    /** Where the player took this item from ("context", "queue", "autoplay"...), when it says. */
    val provider: String? = null,
    /**
     * The item's media kind as the page reports it ("audio", "video"). A **video** ad never
     * reports a position or a speed the way an audio one does, so the recovery has to treat it as
     * playing (see the ad branch of the stall watcher) instead of waiting for a state that never
     * comes.
     */
    val mediaType: String? = null,
)

data class PlayerRestrictions(
    val canPause: Boolean = true,
    val canResume: Boolean = true,
    val canSeek: Boolean = true,
    val canSkipNext: Boolean = true,
    val canSkipPrevious: Boolean = true,
)

data class PlayerState(
    val item: NowPlaying?,
    val contextUri: Uri?,
    /** "Liked Songs", the playlist or album name... */
    val contextName: String? = null,
    val previous: NowPlaying? = null,
    val next: NowPlaying? = null,
    val isPaused: Boolean,
    val isBuffering: Boolean,
    /** Position at [timestampMs] (epoch). Use [positionAt] for a live value. */
    val positionMs: Long,
    val timestampMs: Long,
    val speed: Double,
    val shuffle: Boolean,
    val repeat: Repeat,
    val restrictions: PlayerRestrictions,
) {
    fun positionAt(nowMs: Long): Long =
        if (isPaused || item == null) positionMs
        else (positionMs + (nowMs - timestampMs) * speed).toLong().coerceIn(0, item.durationMs)
}

data class Queue(val current: NowPlaying?, val queued: List<NowPlaying>, val nextUp: List<NowPlaying>)

data class TopTrack(val track: Track, val playcount: Long?)

/** Everything the artist screen shows, in one call. */
data class ArtistPage(
    val artist: Artist,
    val biography: String?,
    val headerImages: List<Image>,
    val topTracks: List<TopTrack>,
    val popularReleases: List<Album>,
    val appearsOn: List<Album>,
    val related: List<Artist>,
)

/** A Blend invitation just made: [link] is what to send, [id] what the link carries. */
data class BlendInvite(val id: String, val link: String)

data class BlendMember(val username: String, val name: String, val imageUrl: String?)

/** Who put a row in a playlist ([rowUid]: the row; [trackUri]: its song). */
data class RowAdder(val rowUid: String, val trackUri: String, val username: String)

/** Someone who can change a playlist: its owner, or a collaborator who joined it. */
data class PlaylistMember(
    val username: String, val name: String, val imageUrl: String?, val isOwner: Boolean,
    /** Permission level CONTRIBUTOR (adds and removes songs); otherwise a listener (VIEWER). */
    val isCollaborator: Boolean = !isOwner,
)

/** Where an invitation stands for the signed-in account. */
enum class BlendInvitationState {
    /** Made by this account, nobody has joined yet. */
    WAITING,
    /** Someone else's invitation, open to join. */
    JOINABLE,
    /** The Blend is full. */
    FULL,
    /** This account is in the Blend already ([BlendInvitation.playlist] opens it). */
    JOINED,
    /** The invitation or the Blend was deleted. */
    DELETED,
    UNKNOWN,
}

/** Who is in a Blend, as its page lists them, and the link that invites more people. */
data class BlendGroup(
    /** Spotify's heading for the list ("Other Blend members (2)"), translated. */
    val title: String?,
    /** Spotify's words for the invite button, translated. */
    val inviteLabel: String?,
    val link: String?,
    val members: List<BlendMember>,
)

/** The Blend's taste-match card: how close the members' tastes are, in Spotify's words and colours. */
data class BlendStory(
    val title: String,
    val subtitle: String?,
    /** The song that brings the members together, as Spotify says it. */
    val detail: String?,
    /** "#RRGGBB" colours, as Spotify gives them. */
    val background: String?,
    val titleColor: String?,
    val textColor: String?,
    val image: String?,
)

data class BlendInvitation(
    val state: BlendInvitationState,
    val title: String?,
    val subtitle: String?,
    /** Who made the invitation. */
    val inviter: BlendMember?,
    /** Who is in the Blend already. */
    val members: List<BlendMember>,
    /** The Blend playlist, once there is one. */
    val playlist: Uri?,
)
