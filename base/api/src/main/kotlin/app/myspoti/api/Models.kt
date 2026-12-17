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
